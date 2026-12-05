package com.example.cutdemotwo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 企业认证与 HMAC-SHA256 令牌服务：
 * <ul>
 *   <li>支持 {@code sys_user} / File PBKDF2WithHmacSHA256 加盐密码校验、首次启动空库平滑播种与超级管理员标识对齐；</li>
 *   <li>令牌携带 {@code jti}、{@code ver}、{@code actorType}、{@code agentId}、{@code scopes}，支持登出吊销、强制踢下线与改密/改权/禁用即时失效；</li>
 *   <li>支持登录防爆破短时锁定与 AI Agent {@code last_used_at} 安全追踪；默认 {@code cutdemo.auth.enabled=false}。</li>
 * </ul>
 */
@Service
public class AuthService {
    public static final String SUPER_ADMIN_USERNAME = "admin";
    public static final String GUEST_USERNAME = "guest";
    public static final String GUEST_DISPLAY_NAME = "游客";

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int MIN_EXPLICIT_SECRET_LENGTH = 16;
    private static final int MAX_FAILED_LOGIN_ATTEMPTS = 8;
    private static final long LOGIN_WINDOW_SECONDS = 900L;
    private static final long LOGIN_LOCK_SECONDS = 300L;
    private static final int MAX_LOGIN_LOCK_KEYS = 4096;
    public static final long AGENT_LAST_USED_THROTTLE_MS = 60_000L;
    private static final int MAX_AGENT_TOUCH_KEYS = 4096;
    public static final long DEFAULT_REFRESH_TOKEN_TTL_DAYS = 14L;

    private static final byte[] JWT_HEADER_BYTES =
            "{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8);
    private static final String JWT_HEADER_B64 = Base64.getUrlEncoder().withoutPadding().encodeToString(JWT_HEADER_BYTES);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record UserAccount(String username, String password, String role, String displayName) {}

    public record TenantSummary(String id, String name, String role, String industryPackId, String planTier) {}

    public record LoginResult(
            String token,
            String username,
            String displayName,
            String role,
            String expiresAt,
            List<String> roles,
            List<String> permissions,
            boolean superAdmin,
            String department,
            boolean mustChangePassword,
            String tenantId,
            String tenantName,
            List<TenantSummary> tenants,
            String refreshToken,
            String refreshExpiresAt
    ) {
        public LoginResult(String token, String username, String displayName, String role, String expiresAt) {
            this(
                    token,
                    username,
                    displayName,
                    role,
                    expiresAt,
                    AuthContext.normalizeRoles(role, null),
                    AuthContext.resolveEffectivePermissions(SUPER_ADMIN_USERNAME.equals(username), AuthContext.normalizeRoles(role, null), null),
                    SUPER_ADMIN_USERNAME.equals(username),
                    null,
                    false
            );
        }

        public LoginResult(
                String token,
                String username,
                String displayName,
                String role,
                String expiresAt,
                List<String> roles,
                List<String> permissions,
                boolean superAdmin,
                String department,
                boolean mustChangePassword
        ) {
            this(
                    token,
                    username,
                    displayName,
                    role,
                    expiresAt,
                    roles,
                    permissions,
                    superAdmin,
                    department,
                    mustChangePassword,
                    AuthContext.DEFAULT_TENANT_ID,
                    TenantAuthServiceSupport.DEFAULT_TENANT_NAME,
                    List.of(),
                    null,
                    null
            );
        }

        public LoginResult {
            roles = roles == null ? List.of() : List.copyOf(roles);
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
            tenantId = (tenantId == null || tenantId.isBlank()) ? AuthContext.DEFAULT_TENANT_ID : tenantId;
            tenants = tenants == null ? List.of() : List.copyOf(tenants);
        }
    }

    public record MeResponse(
            boolean enabled,
            boolean authenticated,
            String username,
            String displayName,
            String role,
            List<String> roles,
            String actorType,
            String agentId,
            List<String> scopes,
            String expiresAt,
            boolean superAdmin,
            List<String> permissions,
            String department,
            boolean mustChangePassword,
            String tenantId,
            String tenantName,
            List<TenantSummary> tenants
    ) {
        public MeResponse(boolean enabled, boolean authenticated, String username, String displayName, String role, List<String> roles) {
            this(
                    enabled, authenticated, username, displayName, role, roles,
                    AuthContext.ACTOR_USER, null, List.of(), null,
                    !enabled,
                    AuthContext.resolveEffectivePermissions(!enabled, roles, null),
                    null,
                    false
            );
        }

        public MeResponse(
                boolean enabled,
                boolean authenticated,
                String username,
                String displayName,
                String role,
                List<String> roles,
                String actorType,
                String agentId,
                List<String> scopes,
                String expiresAt
        ) {
            this(
                    enabled, authenticated, username, displayName, role, roles,
                    actorType, agentId, scopes, expiresAt,
                    !enabled,
                    AuthContext.resolveEffectivePermissions(!enabled, roles, null),
                    null,
                    false
            );
        }

        public MeResponse(
                boolean enabled,
                boolean authenticated,
                String username,
                String displayName,
                String role,
                List<String> roles,
                String actorType,
                String agentId,
                List<String> scopes,
                String expiresAt,
                boolean superAdmin,
                List<String> permissions,
                String department,
                boolean mustChangePassword
        ) {
            this(
                    enabled, authenticated, username, displayName, role, roles,
                    actorType, agentId, scopes, expiresAt,
                    superAdmin, permissions, department, mustChangePassword,
                    AuthContext.DEFAULT_TENANT_ID,
                    TenantAuthServiceSupport.DEFAULT_TENANT_NAME,
                    List.of()
            );
        }

        public MeResponse {
            roles = roles == null ? List.of() : List.copyOf(roles);
            scopes = scopes == null ? List.of() : List.copyOf(scopes);
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
            tenantId = (tenantId == null || tenantId.isBlank()) ? AuthContext.DEFAULT_TENANT_ID : tenantId;
            tenants = tenants == null ? List.of() : List.copyOf(tenants);
        }
    }

    private record VerifiedClaims(AuthContext.Principal principal, long expiresAtEpochSec) {}

    private record LoginAttemptState(long windowStartSec, int failures, long lockedUntilSec) {}

    private final boolean enabled;
    private final byte[] secretBytes;
    private final long tokenTtlSeconds;
    private final long refreshTokenTtlSeconds;
    private final SecurityCredentialStore credentialStore;
    private final Clock clock;
    private final TenantAuthServiceSupport tenantSupport;
    private final ConcurrentHashMap<String, LoginAttemptState> loginAttempts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> agentLastTouchMillis = new ConcurrentHashMap<>();

    @Autowired
    public AuthService(
            @Value("${cutdemo.auth.enabled:false}") boolean enabled,
            @Value("${cutdemo.auth.secret:}") String secret,
            @Value("${cutdemo.auth.users:}") String usersConfig,
            @Value("${cutdemo.auth.token-ttl-hours:12}") long tokenTtlHours,
            @Value("${cutdemo.auth.refresh-token-ttl-days:14}") long refreshTokenTtlDays,
            @Value("${cutdemo.auth.require-explicit-secret:false}") boolean requireExplicitSecret,
            SecurityCredentialStore credentialStore
    ) {
        this(enabled, secret, usersConfig, tokenTtlHours, refreshTokenTtlDays, Clock.systemUTC(), credentialStore, requireExplicitSecret);
    }

    public AuthService(boolean enabled, String secret, String usersConfig, long tokenTtlHours, Clock clock) {
        this(enabled, secret, usersConfig, tokenTtlHours, DEFAULT_REFRESH_TOKEN_TTL_DAYS, clock, new InMemorySecurityCredentialStore(), false);
    }

    public AuthService(
            boolean enabled,
            String secret,
            String usersConfig,
            long tokenTtlHours,
            Clock clock,
            SecurityCredentialStore credentialStore
    ) {
        this(enabled, secret, usersConfig, tokenTtlHours, DEFAULT_REFRESH_TOKEN_TTL_DAYS, clock, credentialStore, false);
    }

    public AuthService(
            boolean enabled,
            String secret,
            String usersConfig,
            long tokenTtlHours,
            Clock clock,
            SecurityCredentialStore credentialStore,
            boolean requireExplicitSecret
    ) {
        this(enabled, secret, usersConfig, tokenTtlHours, DEFAULT_REFRESH_TOKEN_TTL_DAYS, clock, credentialStore, requireExplicitSecret);
    }

    public AuthService(
            boolean enabled,
            String secret,
            String usersConfig,
            long tokenTtlHours,
            long refreshTokenTtlDays,
            Clock clock,
            SecurityCredentialStore credentialStore,
            boolean requireExplicitSecret
    ) {
        this.enabled = enabled;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.credentialStore = credentialStore == null ? new InMemorySecurityCredentialStore() : credentialStore;
        long ttlHours = tokenTtlHours < 1 ? 12 : tokenTtlHours;
        this.tokenTtlSeconds = ttlHours * 3600L;
        long refreshDays = refreshTokenTtlDays < 1 ? DEFAULT_REFRESH_TOKEN_TTL_DAYS : refreshTokenTtlDays;
        this.refreshTokenTtlSeconds = refreshDays * 86400L;
        String trimmedSecret = secret == null ? "" : secret.trim();
        if (enabled && requireExplicitSecret && trimmedSecret.length() < MIN_EXPLICIT_SECRET_LENGTH) {
            throw new IllegalStateException(
                    "cutdemo.auth.enabled=true 且已启用强密钥校验，必须显式配置不少于 "
                            + MIN_EXPLICIT_SECRET_LENGTH + " 字符的 cutdemo.auth.secret / CUTDEMO_AUTH_SECRET");
        }
        if (trimmedSecret.isEmpty()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secretBytes = random;
            if (enabled) {
                log.warn("cutdemo.auth.secret 未显式配置，已生成进程内随机签名密钥；服务重启后既有令牌将失效");
            }
        } else {
            this.secretBytes = trimmedSecret.getBytes(StandardCharsets.UTF_8);
        }
        this.tenantSupport = new TenantAuthServiceSupport(this.credentialStore, this.clock, this.refreshTokenTtlSeconds, this);
        this.tenantSupport.seedInitialUsersIfEmpty(usersConfig);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Clock getClock() {
        return clock;
    }

    public long getRefreshTokenTtlSeconds() {
        return refreshTokenTtlSeconds;
    }

    public Optional<Long> checkLoginLockout(String username, String clientIp) {
        String key = loginAttemptKey(username, clientIp);
        if (key == null) return Optional.empty();
        LoginAttemptState state = loginAttempts.get(key);
        if (state == null) return Optional.empty();
        long nowSec = clock.instant().getEpochSecond();
        if (state.lockedUntilSec() > nowSec) {
            return Optional.of(state.lockedUntilSec() - nowSec);
        }
        return Optional.empty();
    }

    public void recordLoginFailure(String username, String clientIp) {
        String key = loginAttemptKey(username, clientIp);
        if (key == null) return;
        long nowSec = clock.instant().getEpochSecond();
        if (loginAttempts.size() > MAX_LOGIN_LOCK_KEYS) {
            loginAttempts.entrySet().removeIf(e ->
                    e.getValue().lockedUntilSec() <= nowSec && (nowSec - e.getValue().windowStartSec()) > LOGIN_WINDOW_SECONDS);
        }
        loginAttempts.compute(key, (k, existing) -> {
            if (existing == null || (nowSec - existing.windowStartSec()) > LOGIN_WINDOW_SECONDS) {
                return new LoginAttemptState(nowSec, 1, 0L);
            }
            if (existing.lockedUntilSec() > nowSec) {
                return existing;
            }
            int nextFailures = existing.failures() + 1;
            long lockedUntil = nextFailures >= MAX_FAILED_LOGIN_ATTEMPTS ? nowSec + LOGIN_LOCK_SECONDS : 0L;
            return new LoginAttemptState(existing.windowStartSec(), nextFailures, lockedUntil);
        });
    }

    public void clearLoginFailures(String username, String clientIp) {
        String key = loginAttemptKey(username, clientIp);
        if (key != null) {
            loginAttempts.remove(key);
        }
    }

    private static String loginAttemptKey(String username, String clientIp) {
        if (username == null || username.isBlank()) return null;
        String ip = (clientIp == null || clientIp.isBlank()) ? "local" : clientIp.trim();
        return username.trim().toLowerCase(Locale.ROOT) + "|" + ip;
    }

    public Optional<LoginResult> authenticate(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            return Optional.empty();
        }
        String cleanUsername = username.trim();
        Optional<SecurityCredentialStore.UserRecord> found = credentialStore.findUser(cleanUsername);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SecurityCredentialStore.UserRecord user = found.get();
        if (!user.enabled() || !AuthContext.ALL_ROLES.contains(user.role())) {
            return Optional.empty();
        }
        if (!PasswordHasher.matches(password, user.passwordHash())) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Optional<TenantAuthServiceSupport.ResolvedTenantAuthority> authorityOpt = tenantSupport.resolvePrimaryAuthority(user);
        if (authorityOpt.isEmpty()) {
            return Optional.empty();
        }
        try {
            credentialStore.touchUserLastLogin(user.username(), now.toEpochMilli());
        } catch (RuntimeException ex) {
            log.warn("更新用户最近登录时间失败（不影响登录签发）: username={}", user.username(), ex);
        }
        TenantAuthServiceSupport.ResolvedTenantAuthority authority = authorityOpt.get();
        TenantAuthModels.IssuedRefreshToken refresh = tenantSupport.issueRefreshToken(
                user.username(), authority.tenantId(), user.tokenVersion());
        return Optional.of(buildLoginResult(user, authority, refresh, tenantSupport.listUserTenants(user.username())));
    }

    public LoginResult registerTenantAndOwner(
            String tenantName, String industryPackId, String username, String displayName, String password
    ) {
        return tenantSupport.registerTenantAndOwner(tenantName, industryPackId, username, displayName, password);
    }

    public TenantAuthModels.IssuedRefreshToken issueRefreshToken(String username, String tenantId, long tokenVersion) {
        return tenantSupport.issueRefreshToken(username, tenantId, tokenVersion);
    }

    public Optional<LoginResult> refreshSession(String rawRefreshToken) {
        return tenantSupport.refreshSession(rawRefreshToken);
    }

    public void revokeRefreshToken(String rawRefreshToken) {
        tenantSupport.revokeRefreshToken(rawRefreshToken);
    }

    public LoginResult switchTenant(String username, String targetTenantId) {
        return tenantSupport.switchTenant(username, targetTenantId);
    }

    public TenantAuthModels.TenantInviteCreated createTenantInvite(
            String tenantId, String role, String invitedBy, String emailHint, long ttlHours
    ) {
        return tenantSupport.createTenantInvite(tenantId, role, invitedBy, emailHint, ttlHours);
    }

    public TenantAuthModels.TenantInvitePreview previewInvite(String inviteCode) {
        return tenantSupport.previewInvite(inviteCode);
    }

    public LoginResult acceptTenantInvite(
            String inviteCode, String authenticatedUsername, String newUsername, String displayName, String password
    ) {
        return tenantSupport.acceptTenantInvite(inviteCode, authenticatedUsername, newUsername, displayName, password);
    }

    public List<TenantSummary> listUserTenants(String username) {
        return tenantSupport.listUserTenants(username);
    }

    public TenantAuthModels.TenantCurrentView getCurrentTenant(String tenantId, String username, String fallbackRole) {
        return tenantSupport.getCurrentTenant(tenantId, username, fallbackRole);
    }

    public List<TenantAuthModels.TenantMemberView> listTenantMembers(String tenantId) {
        return tenantSupport.listTenantMembers(tenantId);
    }

    public TenantAuthModels.CreateTenantResult createAdditionalTenant(
            String username, String tenantName, String industryPackId
    ) {
        return tenantSupport.createAdditionalTenant(username, tenantName, industryPackId);
    }

    LoginResult buildLoginResult(
            SecurityCredentialStore.UserRecord user,
            TenantAuthServiceSupport.ResolvedTenantAuthority authority,
            TenantAuthModels.IssuedRefreshToken refresh,
            List<TenantSummary> tenants
    ) {
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(tokenTtlSeconds);
        String token = signUserToken(
                user,
                authority.tenantId(),
                authority.role(),
                authority.roles(),
                authority.superAdmin(),
                now.getEpochSecond(),
                expiresAt.getEpochSecond()
        );
        return new LoginResult(
                token,
                user.username(),
                user.displayName(),
                authority.role(),
                expiresAt.toString(),
                authority.roles(),
                authority.permissions(),
                authority.superAdmin(),
                user.department(),
                user.mustChangePassword(),
                authority.tenantId(),
                authority.tenantName(),
                tenants,
                refresh == null ? null : refresh.rawToken(),
                refresh == null ? null : refresh.expiresAt()
        );
    }

    public LoginResult issueGuestSession() {
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(tokenTtlSeconds);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("sub", GUEST_USERNAME);
        claims.put("name", GUEST_DISPLAY_NAME);
        claims.put("actorType", AuthContext.ACTOR_USER);
        claims.put("role", AuthContext.ROLE_DEMO);
        claims.put("tid", AuthContext.DEFAULT_TENANT_ID);
        claims.put("guest", true);
        claims.put("ver", 1L);
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", expiresAt.getEpochSecond());
        return new LoginResult(
                encodeJwt(claims),
                GUEST_USERNAME,
                GUEST_DISPLAY_NAME,
                AuthContext.ROLE_DEMO,
                expiresAt.toString(),
                List.of(AuthContext.ROLE_DEMO),
                List.of(AuthContext.PERM_READ_ONLY),
                false,
                null,
                false,
                AuthContext.DEFAULT_TENANT_ID,
                tenantSupport.resolveTenantName(AuthContext.DEFAULT_TENANT_ID),
                List.of(),
                null,
                null
        );
    }

    public String issueAgentToken(SecurityCredentialStore.AgentRecord agent, long ttlSeconds) {
        Instant now = clock.instant();
        long effectiveTtl = ttlSeconds > 0 ? ttlSeconds : tokenTtlSeconds;
        long expSec = agent.expiresAt() != null
                ? Math.max(now.getEpochSecond() + 1, agent.expiresAt() / 1000L)
                : now.plusSeconds(effectiveTtl).getEpochSecond();
        return signAgentToken(agent, now.getEpochSecond(), expSec);
    }

    public Optional<AuthContext.Principal> verifyToken(String rawToken) {
        return verifyTokenWithExpiry(rawToken).map(VerifiedClaims::principal);
    }

    public Optional<AuthContext.Principal> verifyAuthorizationHeader(String authorizationHeader) {
        return extractBearerToken(authorizationHeader).flatMap(this::verifyToken);
    }

    public Optional<AuthContext.Principal> revokeTokenByHeader(String authorizationHeader, String reason) {
        Optional<String> tokenOpt = extractBearerToken(authorizationHeader);
        if (tokenOpt.isEmpty()) {
            return Optional.empty();
        }
        Optional<VerifiedClaims> verified = verifyTokenWithExpiry(tokenOpt.get());
        if (verified.isEmpty()) {
            return Optional.empty();
        }
        VerifiedClaims claims = verified.get();
        AuthContext.Principal p = claims.principal();
        if (p.jti() != null && !p.jti().isBlank()) {
            String subjectId = p.isAgent() ? p.agentId() : p.username();
            credentialStore.revokeToken(new SecurityCredentialStore.TokenRevocationRecord(
                    p.jti(),
                    p.actorType(),
                    subjectId,
                    reason == null ? "LOGOUT" : reason,
                    clock.millis(),
                    claims.expiresAtEpochSec() * 1000L
            ));
        }
        return Optional.of(p);
    }

    public void changePassword(String username, String currentPassword, String newPassword) {
        if (username == null || username.isBlank() || AuthContext.LOCAL_PRINCIPAL.username().equals(username)) {
            throw new IllegalArgumentException("当前会话未绑定可修改密码的用户");
        }
        if (GUEST_USERNAME.equalsIgnoreCase(username.trim())) {
            throw new IllegalArgumentException("游客会话不支持修改密码");
        }
        if (currentPassword == null || currentPassword.isEmpty()) {
            throw new IllegalArgumentException("请输入当前密码");
        }
        if (newPassword == null || newPassword.length() < 6) {
            throw new IllegalArgumentException("新密码长度不能少于 6 位");
        }
        SecurityCredentialStore.UserRecord user = credentialStore.findUser(username.trim())
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        if (!user.enabled()) {
            throw new IllegalStateException("账号已被禁用，无法修改密码");
        }
        if (!PasswordHasher.matches(currentPassword, user.passwordHash())) {
            throw new IllegalArgumentException("当前密码不正确");
        }
        credentialStore.updatePassword(user.username(), PasswordHasher.hash(newPassword), false, clock.millis());
        credentialStore.revokeAllRefreshTokensForUser(user.username(), clock.millis());
    }

    public MeResponse me(String authorizationHeader) {
        if (!enabled) {
            return new MeResponse(
                    false, false, "LOCAL", "本地免登模式",
                    AuthContext.ROLE_ADMIN, List.of(AuthContext.ROLE_ADMIN),
                    AuthContext.ACTOR_USER, null, List.of(), null,
                    true, AuthContext.ALL_PERMISSIONS, null, false,
                    AuthContext.DEFAULT_TENANT_ID,
                    tenantSupport.resolveTenantName(AuthContext.DEFAULT_TENANT_ID),
                    List.of(tenantSupport.defaultTenantSummary(AuthContext.ROLE_ADMIN))
            );
        }
        Optional<VerifiedClaims> verified = extractBearerToken(authorizationHeader).flatMap(this::verifyTokenWithExpiry);
        if (verified.isPresent()) {
            AuthContext.Principal p = verified.get().principal();
            String department = null;
            boolean mustChangePassword = false;
            List<TenantSummary> tenants = List.of();
            if (!p.isAgent() && !GUEST_USERNAME.equals(p.username())) {
                Optional<SecurityCredentialStore.UserRecord> userOpt = credentialStore.findUser(p.username());
                if (userOpt.isPresent()) {
                    department = userOpt.get().department();
                    mustChangePassword = userOpt.get().mustChangePassword();
                }
                tenants = tenantSupport.listUserTenants(p.username());
            }
            return new MeResponse(
                    true, true, p.username(), p.displayName(), p.role(), p.roles(),
                    p.actorType(), p.agentId(), p.scopes(),
                    Instant.ofEpochSecond(verified.get().expiresAtEpochSec()).toString(),
                    p.superAdmin(), p.permissions(), department, mustChangePassword,
                    p.tenantId(),
                    tenantSupport.resolveTenantName(p.tenantId()),
                    tenants
            );
        }
        return new MeResponse(
                true, false, "", "", "", List.of(), "", null, List.of(), null,
                false, List.of(), null, false,
                AuthContext.DEFAULT_TENANT_ID, null, List.of()
        );
    }

    public static Optional<String> extractBearerToken(String authorizationHeader) {
        if (authorizationHeader == null) {
            return Optional.empty();
        }
        String trimmed = authorizationHeader.trim();
        if (trimmed.length() <= 7 || !trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String token = trimmed.substring(7).trim();
        return token.isEmpty() ? Optional.empty() : Optional.of(token);
    }

    private Optional<VerifiedClaims> verifyTokenWithExpiry(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        String token = rawToken.trim();
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || !JWT_HEADER_B64.equals(parts[0]) || parts[1].isEmpty() || parts[2].isEmpty()) {
            return Optional.empty();
        }
        byte[] expectedSig = hmacSha256(parts[0] + "." + parts[1]);
        String expectedSigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(expectedSig);
        if (!MessageDigest.isEqual(
                expectedSigB64.getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        try {
            if (parts[1].indexOf('=') >= 0) {
                return Optional.empty();
            }
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes).equals(parts[1])) {
                return Optional.empty();
            }
            JsonNode payload = JSON.readTree(payloadBytes);
            if (payload == null || !payload.isObject()) {
                return Optional.empty();
            }
            String sub = payload.path("sub").asString("");
            String jti = payload.path("jti").asString("");
            String actorType = payload.path("actorType").asString(AuthContext.ACTOR_USER).toUpperCase(Locale.ROOT);
            long ver = payload.path("ver").asLong(1L);
            long exp = payload.path("exp").asLong(0L);
            if (sub.isBlank() || exp <= clock.instant().getEpochSecond()) {
                return Optional.empty();
            }
            if (!jti.isBlank() && credentialStore.isTokenRevoked(jti)) {
                return Optional.empty();
            }
            if (AuthContext.ACTOR_AGENT.equals(actorType)) {
                return verifyAgentClaims(sub, jti, ver, exp);
            }
            return verifyUserClaims(sub, payload, jti, ver, exp);
        } catch (RuntimeException invalidPayload) {
            return Optional.empty();
        }
    }

    private Optional<VerifiedClaims> verifyUserClaims(String sub, JsonNode payload, String jti, long ver, long exp) {
        String tokenRole = payload.path("role").asString("").toUpperCase(Locale.ROOT);
        if (!AuthContext.ALL_ROLES.contains(tokenRole)) {
            return Optional.empty();
        }
        if (GUEST_USERNAME.equals(sub) && AuthContext.ROLE_DEMO.equals(tokenRole) && payload.path("guest").asBoolean(false)) {
            if (ver != 1L) {
                return Optional.empty();
            }
            AuthContext.Principal guestPrincipal = new AuthContext.Principal(
                    GUEST_USERNAME,
                    GUEST_DISPLAY_NAME,
                    AuthContext.ROLE_DEMO,
                    List.of(AuthContext.ROLE_DEMO),
                    true,
                    AuthContext.ACTOR_USER,
                    null,
                    List.of(),
                    jti.isBlank() ? null : jti,
                    1L,
                    false,
                    List.of(AuthContext.PERM_READ_ONLY),
                    AuthContext.DEFAULT_TENANT_ID
            );
            return Optional.of(new VerifiedClaims(guestPrincipal, exp));
        }
        Optional<SecurityCredentialStore.UserRecord> found = credentialStore.findUser(sub);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SecurityCredentialStore.UserRecord user = found.get();
        if (!user.enabled() || user.tokenVersion() != ver || !AuthContext.ALL_ROLES.contains(user.role())) {
            return Optional.empty();
        }
        String rawTid = payload.path("tid").asString("");
        Optional<TenantAuthServiceSupport.ResolvedTenantAuthority> authorityOpt =
                tenantSupport.resolveAuthorityForTenant(user, rawTid, true);
        if (authorityOpt.isEmpty()) {
            return Optional.empty();
        }
        TenantAuthServiceSupport.ResolvedTenantAuthority authority = authorityOpt.get();
        AuthContext.Principal principal = new AuthContext.Principal(
                user.username(),
                user.displayName(),
                authority.role(),
                authority.roles(),
                true,
                AuthContext.ACTOR_USER,
                null,
                List.of(),
                jti.isBlank() ? null : jti,
                ver,
                authority.superAdmin(),
                authority.permissions(),
                authority.tenantId()
        );
        return Optional.of(new VerifiedClaims(principal, exp));
    }

    private Optional<VerifiedClaims> verifyAgentClaims(String sub, String jti, long ver, long exp) {
        Optional<SecurityCredentialStore.AgentRecord> found = credentialStore.findAgent(sub);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SecurityCredentialStore.AgentRecord agent = found.get();
        long nowMs = clock.millis();
        if (!agent.enabled() || agent.revokedAt() != null || agent.tokenVersion() != ver) {
            return Optional.empty();
        }
        if (agent.expiresAt() != null && agent.expiresAt() <= nowMs) {
            return Optional.empty();
        }
        if (tryAcquireAgentTouchSlot(agent.agentId(), nowMs)) {
            try {
                credentialStore.touchAgentLastUsed(agent.agentId(), nowMs);
            } catch (RuntimeException ex) {
                log.debug("更新 Agent 最近使用时间失败（不影响鉴权）: agentId={}", agent.agentId(), ex);
            }
        }
        List<String> effectiveScopes = agent.scopes().stream()
                .filter(AuthContext.AGENT_ALLOWED_SCOPES::contains)
                .distinct()
                .toList();
        AuthContext.Principal principal = new AuthContext.Principal(
                "agent:" + agent.agentId(),
                agent.name(),
                AuthContext.ROLE_AGENT,
                List.of(AuthContext.ROLE_AGENT),
                true,
                AuthContext.ACTOR_AGENT,
                agent.agentId(),
                effectiveScopes,
                jti.isBlank() ? null : jti,
                ver,
                false,
                List.of(),
                agent.tenantId()
        );
        return Optional.of(new VerifiedClaims(principal, exp));
    }

    private boolean tryAcquireAgentTouchSlot(String agentId, long nowMs) {
        if (agentId == null || agentId.isBlank()) {
            return false;
        }
        if (agentLastTouchMillis.size() > MAX_AGENT_TOUCH_KEYS) {
            agentLastTouchMillis.entrySet().removeIf(e -> (nowMs - e.getValue()) >= AGENT_LAST_USED_THROTTLE_MS);
            if (agentLastTouchMillis.size() > MAX_AGENT_TOUCH_KEYS) {
                agentLastTouchMillis.clear();
            }
        }
        boolean[] acquired = new boolean[1];
        agentLastTouchMillis.compute(agentId, (id, lastTouchMs) -> {
            if (lastTouchMs == null || (nowMs - lastTouchMs) >= AGENT_LAST_USED_THROTTLE_MS || nowMs < lastTouchMs) {
                acquired[0] = true;
                return nowMs;
            }
            return lastTouchMs;
        });
        return acquired[0];
    }

    private String signUserToken(
            SecurityCredentialStore.UserRecord user,
            String tenantId,
            String effectiveRole,
            List<String> effectiveRoles,
            boolean effectiveSuperAdmin,
            long issuedAtEpochSec,
            long expiresAtEpochSec
    ) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("sub", user.username());
        claims.put("name", user.displayName());
        claims.put("actorType", AuthContext.ACTOR_USER);
        claims.put("role", effectiveRole);
        claims.put("roles", effectiveRoles);
        claims.put("superAdmin", effectiveSuperAdmin);
        claims.put("tid", AuthContext.normalizeTenantId(tenantId));
        claims.put("ver", user.tokenVersion());
        claims.put("iat", issuedAtEpochSec);
        claims.put("exp", expiresAtEpochSec);
        return encodeJwt(claims);
    }

    private String signAgentToken(SecurityCredentialStore.AgentRecord agent, long issuedAtEpochSec, long expiresAtEpochSec) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("sub", agent.agentId());
        claims.put("name", agent.name());
        claims.put("actorType", AuthContext.ACTOR_AGENT);
        claims.put("role", AuthContext.ROLE_AGENT);
        claims.put("agentId", agent.agentId());
        claims.put("scopes", agent.scopes());
        claims.put("tid", AuthContext.normalizeTenantId(agent.tenantId()));
        claims.put("ver", agent.tokenVersion());
        claims.put("iat", issuedAtEpochSec);
        claims.put("exp", expiresAtEpochSec);
        return encodeJwt(claims);
    }

    private String encodeJwt(Map<String, Object> claims) {
        byte[] payloadBytes = JSON.writeValueAsBytes(claims);
        String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes);
        String signingInput = JWT_HEADER_B64 + "." + payloadB64;
        String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(hmacSha256(signingInput));
        return signingInput + "." + sigB64;
    }

    private byte[] hmacSha256(String content) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            return mac.doFinal(content.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("HMAC-SHA256 签名初始化失败", error);
        }
    }
}
