package com.example.cutdemotwo.config;

import com.example.cutdemotwo.config.AuthService.LoginResult;
import com.example.cutdemotwo.config.AuthService.TenantSummary;
import com.example.cutdemotwo.config.AuthService.UserAccount;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshRotationOutcome;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshRotationStatus;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshTokenRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantInviteRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantMembershipRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.UserRecord;
import com.example.cutdemotwo.config.TenantAuthModels.CreateTenantResult;
import com.example.cutdemotwo.config.TenantAuthModels.IssuedRefreshToken;
import com.example.cutdemotwo.config.TenantAuthModels.TenantCurrentView;
import com.example.cutdemotwo.config.TenantAuthModels.TenantInviteCreated;
import com.example.cutdemotwo.config.TenantAuthModels.TenantInvitePreview;
import com.example.cutdemotwo.config.TenantAuthModels.TenantMemberView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 多租户注册、工作区切换、成员邀请与刷新令牌轮转（含重放攻击全量吊销）核心编排支撑类，
 * 保持 {@link AuthService} 行数与职责精简清晰。
 */
final class TenantAuthServiceSupport {
    static final String DEFAULT_TENANT_NAME = "默认工作区";
    private static final String DEFAULT_USERS = String.join(";",
            "admin:admin123:ADMIN:超级管理员",
            "planner:planner123:PLANNER:排程计划员",
            "operator:operator123:OPERATOR:裁床操作员",
            "inspector:inspector123:INSPECTOR:质检员",
            "warehouse:warehouse123:WAREHOUSE:仓管员",
            "demo:demo123:DEMO:演示专员"
    );
    private static final Logger log = LoggerFactory.getLogger(TenantAuthServiceSupport.class);
    private static final Pattern VALID_USERNAME = Pattern.compile("^[A-Za-z0-9._-]{2,64}$");
    private static final Set<String> RESERVED_USERNAMES = Set.of("guest", "local", "anonymous", "system");
    private static final SecureRandom RANDOM = new SecureRandom();

    record ResolvedTenantAuthority(
            String tenantId,
            String tenantName,
            String role,
            List<String> roles,
            List<String> permissions,
            boolean superAdmin
    ) {}

    private final SecurityCredentialStore store;
    private final Clock clock;
    private final long refreshTokenTtlSeconds;
    private final AuthService owner;

    TenantAuthServiceSupport(
            SecurityCredentialStore store,
            Clock clock,
            long refreshTokenTtlSeconds,
            AuthService owner
    ) {
        this.store = store;
        this.clock = clock;
        this.refreshTokenTtlSeconds = refreshTokenTtlSeconds;
        this.owner = owner;
    }

    void seedInitialUsersIfEmpty(String usersConfig) {
        long nowMs = clock.millis();
        ensureDefaultTenantExists();
        if (store.countUsers() > 0) {
            if ((usersConfig == null || usersConfig.isBlank()) && store.findUser("demo").isEmpty()) {
                UserRecord demo = new UserRecord(
                        "demo", "演示专员", AuthContext.ROLE_DEMO,
                        PasswordHasher.hash("demo123"), true, 1L, nowMs, nowMs, null, nowMs
                );
                store.createUserIfAbsent(demo);
                ensureUserDefaultMembershipIfNone(demo);
            }
            store.ensureSuperAdminFlag(AuthService.SUPER_ADMIN_USERNAME, nowMs);
            return;
        }
        for (UserAccount account : parseUsers(usersConfig)) {
            boolean isSuper = AuthService.SUPER_ADMIN_USERNAME.equals(account.username())
                    && AuthContext.ROLE_ADMIN.equals(account.role());
            UserRecord seeded = new UserRecord(
                    account.username(), account.displayName(), account.role(),
                    PasswordHasher.hash(account.password()), true, 1L, nowMs, nowMs, null, nowMs,
                    isSuper, List.of(account.role()), null, null, null, false
            );
            store.createUserIfAbsent(seeded);
            store.ensureTenantMembership(new TenantMembershipRecord(
                    AuthContext.DEFAULT_TENANT_ID, seeded.username(), seeded.role(),
                    seeded.roles(), seeded.customPermissions(), nowMs
            ));
        }
    }

    private static List<UserAccount> parseUsers(String raw) {
        String source = (raw == null || raw.isBlank()) ? DEFAULT_USERS : raw;
        Map<String, UserAccount> map = new LinkedHashMap<>();
        for (String entry : source.split("[;,\r\n]+")) {
            String item = entry.trim();
            if (item.isEmpty()) continue;
            String[] parts = item.split(":", 4);
            if (parts.length < 3) {
                log.warn("忽略格式无效的认证用户配置项（需 username:password:role[:displayName]）");
                continue;
            }
            String username = parts[0].trim();
            String password = parts[1];
            String role = parts[2].trim().toUpperCase(Locale.ROOT);
            String displayName = parts.length >= 4 && !parts[3].trim().isEmpty() ? parts[3].trim() : username;
            if (username.isEmpty() || password.isEmpty() || !AuthContext.ALL_ROLES.contains(role)) {
                log.warn("忽略非法角色或空凭据的认证用户配置：username={}, role={}", username, role);
                continue;
            }
            map.put(username, new UserAccount(username, password, role, displayName));
        }
        return List.copyOf(map.values());
    }

    void ensureDefaultTenantExists() {
        store.createTenantIfAbsent(new TenantRecord(
                AuthContext.DEFAULT_TENANT_ID,
                DEFAULT_TENANT_NAME,
                null,
                "ENTERPRISE",
                "ACTIVE",
                0L,
                0L
        ));
    }

    void ensureUserDefaultMembershipIfNone(UserRecord user) {
        ensureDefaultTenantExists();
        if (store.listUserMemberships(user.username()).isEmpty()) {
            store.ensureTenantMembership(new TenantMembershipRecord(
                    AuthContext.DEFAULT_TENANT_ID,
                    user.username(),
                    user.role(),
                    user.roles(),
                    user.customPermissions(),
                    user.createdAt()
            ));
        }
    }

    Optional<ResolvedTenantAuthority> resolvePrimaryAuthority(UserRecord user) {
        ensureUserDefaultMembershipIfNone(user);
        List<TenantMembershipRecord> memberships = store.listUserMemberships(user.username());
        for (TenantMembershipRecord m : memberships) {
            if (AuthContext.DEFAULT_TENANT_ID.equals(m.tenantId())) {
                Optional<ResolvedTenantAuthority> auth = resolveAuthorityForTenant(user, m.tenantId(), false);
                if (auth.isPresent()) {
                    return auth;
                }
            }
        }
        for (TenantMembershipRecord m : memberships) {
            Optional<ResolvedTenantAuthority> auth = resolveAuthorityForTenant(user, m.tenantId(), false);
            if (auth.isPresent()) {
                return auth;
            }
        }
        return Optional.empty();
    }

    Optional<ResolvedTenantAuthority> resolveAuthorityForTenant(
            UserRecord user,
            String rawTenantId,
            boolean allowLegacyDefaultFallback
    ) {
        String tenantId;
        try {
            tenantId = AuthContext.normalizeTenantId(rawTenantId);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
        Optional<TenantRecord> tenantOpt = store.findTenant(tenantId);
        if (AuthContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            if (tenantOpt.isPresent() && !"ACTIVE".equalsIgnoreCase(tenantOpt.get().status())) {
                return Optional.empty();
            }
            Optional<TenantMembershipRecord> membership = store.findTenantMembership(tenantId, user.username());
            if (membership.isEmpty()) {
                if (!allowLegacyDefaultFallback || !store.listUserMemberships(user.username()).isEmpty()) {
                    return Optional.empty();
                }
            }
            String tenantName = tenantOpt.map(TenantRecord::name).orElse(DEFAULT_TENANT_NAME);
            return Optional.of(new ResolvedTenantAuthority(
                    tenantId,
                    tenantName,
                    user.role(),
                    user.roles(),
                    user.effectivePermissions(),
                    user.superAdmin()
            ));
        }
        if (tenantOpt.isEmpty() || !"ACTIVE".equalsIgnoreCase(tenantOpt.get().status())) {
            return Optional.empty();
        }
        Optional<TenantMembershipRecord> membershipOpt = store.findTenantMembership(tenantId, user.username());
        if (membershipOpt.isEmpty()) {
            return Optional.empty();
        }
        TenantMembershipRecord m = membershipOpt.get();
        return Optional.of(new ResolvedTenantAuthority(
                tenantId,
                tenantOpt.get().name(),
                m.role(),
                m.roles(),
                m.effectivePermissions(false),
                false
        ));
    }

    LoginResult registerTenantAndOwner(
            String tenantName,
            String industryPackId,
            String username,
            String displayName,
            String password
    ) {
        String cleanTenantName = requireValidTenantName(tenantName);
        String cleanIndustryPack = sanitizeIndustryPackId(industryPackId);
        String cleanUsername = requireValidUsername(username);
        String cleanDisplay = (displayName == null || displayName.isBlank()) ? cleanUsername : displayName.trim();
        requireValidPassword(password);

        if (store.findUser(cleanUsername).isPresent()) {
            throw new IllegalStateException("用户名已存在：" + cleanUsername);
        }
        long nowMs = clock.millis();
        String tenantId = generateUniqueTenantSlug(cleanTenantName);

        UserRecord user = store.createUser(new UserRecord(
                cleanUsername,
                cleanDisplay,
                AuthContext.ROLE_ADMIN,
                PasswordHasher.hash(password),
                true,
                1L,
                nowMs,
                nowMs,
                nowMs,
                nowMs,
                false,
                List.of(AuthContext.ROLE_ADMIN),
                null,
                null,
                null,
                false
        ));
        TenantRecord tenant = store.createTenant(new TenantRecord(
                tenantId,
                cleanTenantName,
                cleanIndustryPack,
                "FREE",
                "ACTIVE",
                nowMs,
                nowMs
        ));
        store.upsertTenantMembership(new TenantMembershipRecord(
                tenant.id(),
                user.username(),
                AuthContext.ROLE_ADMIN,
                List.of(AuthContext.ROLE_ADMIN),
                null,
                nowMs
        ));
        ResolvedTenantAuthority authority = new ResolvedTenantAuthority(
                tenant.id(),
                tenant.name(),
                AuthContext.ROLE_ADMIN,
                List.of(AuthContext.ROLE_ADMIN),
                AuthContext.ALL_PERMISSIONS,
                false
        );
        return issueLoginWithNewRefresh(user, authority);
    }

    IssuedRefreshToken issueRefreshToken(String username, String tenantId, long tokenVersion) {
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(refreshTokenTtlSeconds);
        String rawToken = generateOpaqueToken("rt_");
        String hash = sha256Hex(rawToken);
        RefreshTokenRecord record = new RefreshTokenRecord(
                hash,
                UUID.randomUUID().toString(),
                username,
                AuthContext.normalizeTenantId(tenantId),
                tokenVersion,
                now.toEpochMilli(),
                expiresAt.toEpochMilli(),
                null,
                null
        );
        store.createRefreshToken(record);
        return new IssuedRefreshToken(rawToken, hash, expiresAt.toString(), refreshTokenTtlSeconds);
    }

    Optional<LoginResult> refreshSession(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return Optional.empty();
        }
        String oldHash = sha256Hex(rawRefreshToken.trim());
        Optional<RefreshTokenRecord> foundOpt = store.findRefreshToken(oldHash);
        if (foundOpt.isEmpty()) {
            return Optional.empty();
        }
        RefreshTokenRecord existing = foundOpt.get();
        long nowMs = clock.millis();
        if (existing.isRevoked()) {
            store.revokeAllRefreshTokensForUser(existing.username(), nowMs);
            log.warn("检测到已吊销刷新令牌重放，已全量吊销该用户活跃刷新令牌: username={}, tenantId={}",
                    existing.username(), existing.tenantId());
            return Optional.empty();
        }
        if (existing.expiresAt() <= nowMs) {
            return Optional.empty();
        }
        Optional<UserRecord> userOpt = store.findUser(existing.username());
        if (userOpt.isEmpty()) {
            return Optional.empty();
        }
        UserRecord user = userOpt.get();
        if (!user.enabled() || user.tokenVersion() != existing.tokenVersion() || !AuthContext.ALL_ROLES.contains(user.role())) {
            return Optional.empty();
        }
        Optional<ResolvedTenantAuthority> authorityOpt = resolveAuthorityForTenant(user, existing.tenantId(), true);
        if (authorityOpt.isEmpty()) {
            return Optional.empty();
        }

        Instant now = Instant.ofEpochMilli(nowMs);
        Instant nextRefreshExpiry = now.plusSeconds(refreshTokenTtlSeconds);
        String nextRawToken = generateOpaqueToken("rt_");
        String nextHash = sha256Hex(nextRawToken);
        RefreshTokenRecord replacement = new RefreshTokenRecord(
                nextHash,
                UUID.randomUUID().toString(),
                user.username(),
                authorityOpt.get().tenantId(),
                user.tokenVersion(),
                nowMs,
                nextRefreshExpiry.toEpochMilli(),
                null,
                null
        );
        RefreshRotationOutcome outcome = store.rotateRefreshToken(oldHash, replacement, nowMs);
        if (outcome.status() != RefreshRotationStatus.ROTATED) {
            if (outcome.status() == RefreshRotationStatus.REPLAY_REVOKED) {
                log.warn("并发刷新检测到重放攻击，已全量吊销该用户活跃刷新令牌: username={}", user.username());
            }
            return Optional.empty();
        }
        IssuedRefreshToken rotated = new IssuedRefreshToken(
                nextRawToken, nextHash, nextRefreshExpiry.toString(), refreshTokenTtlSeconds
        );
        return Optional.of(owner.buildLoginResult(user, authorityOpt.get(), rotated, listUserTenants(user.username())));
    }

    void revokeRefreshToken(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        store.revokeRefreshToken(sha256Hex(rawRefreshToken.trim()), clock.millis());
    }

    LoginResult switchTenant(String username, String targetTenantId) {
        if (username == null || username.isBlank()
                || AuthContext.LOCAL_PRINCIPAL.username().equals(username)
                || AuthService.GUEST_USERNAME.equalsIgnoreCase(username.trim())) {
            throw new SecurityException("当前会话不支持切换企业工作区");
        }
        String normalizedTenant = AuthContext.normalizeTenantId(targetTenantId);
        UserRecord user = store.findUser(username.trim())
                .orElseThrow(() -> new SecurityException("用户不存在"));
        if (!user.enabled()) {
            throw new SecurityException("账号已被禁用");
        }
        ResolvedTenantAuthority authority = resolveAuthorityForTenant(user, normalizedTenant, true)
                .orElseThrow(() -> new SecurityException("您不是目标工作区 " + normalizedTenant + " 的成员，无权切换"));
        return issueLoginWithNewRefresh(user, authority);
    }

    TenantInviteCreated createTenantInvite(
            String tenantId,
            String role,
            String invitedBy,
            String emailHint,
            long ttlHours
    ) {
        String cleanTenantId = AuthContext.normalizeTenantId(tenantId);
        ensureDefaultTenantExists();
        TenantRecord tenant = store.findTenant(cleanTenantId)
                .orElseThrow(() -> new IllegalArgumentException("目标工作区不存在：" + cleanTenantId));
        if (!"ACTIVE".equalsIgnoreCase(tenant.status())) {
            throw new IllegalStateException("工作区未处于启用状态，无法创建邀请");
        }
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("必须指定邀请角色");
        }
        String cleanRole = role.trim().toUpperCase(Locale.ROOT);
        if (!AuthContext.ALL_ROLES.contains(cleanRole)) {
            throw new IllegalArgumentException("不支持的用户角色：" + role);
        }
        String cleanInviter = (invitedBy == null || invitedBy.isBlank()) ? "ADMIN" : invitedBy.trim();
        String cleanHint = (emailHint == null || emailHint.isBlank()) ? null : emailHint.trim();
        if (cleanHint != null && cleanHint.length() > 128) {
            throw new IllegalArgumentException("受邀人备注/邮箱长度不能超过 128 字符");
        }
        long effectiveHours = ttlHours <= 0 ? 72L : Math.min(ttlHours, 720L);
        long nowMs = clock.millis();
        long expiresAtMs = nowMs + effectiveHours * 3600_000L;
        String inviteCode = generateOpaqueToken("inv_");
        TenantInviteRecord record = store.createTenantInvite(new TenantInviteRecord(
                inviteCode,
                cleanTenantId,
                cleanRole,
                cleanInviter,
                cleanHint,
                expiresAtMs,
                null,
                null,
                nowMs
        ));
        return new TenantInviteCreated(
                record.inviteCode(),
                record.tenantId(),
                record.role(),
                Instant.ofEpochMilli(record.expiresAt()).toString(),
                "#/login?invite=" + record.inviteCode()
        );
    }

    TenantInvitePreview previewInvite(String inviteCode) {
        if (inviteCode == null || inviteCode.isBlank()) {
            return new TenantInvitePreview("", null, null, null, null, false);
        }
        String cleanCode = inviteCode.trim();
        Optional<TenantInviteRecord> found = store.findTenantInvite(cleanCode);
        if (found.isEmpty()) {
            return new TenantInvitePreview(cleanCode, null, null, null, null, false);
        }
        TenantInviteRecord invite = found.get();
        Optional<TenantRecord> tenantOpt = store.findTenant(invite.tenantId());
        boolean tenantActive = tenantOpt.isPresent() && "ACTIVE".equalsIgnoreCase(tenantOpt.get().status());
        boolean valid = tenantActive && invite.isUsableAt(clock.millis());
        return new TenantInvitePreview(
                invite.inviteCode(),
                invite.tenantId(),
                tenantOpt.map(TenantRecord::name).orElse(invite.tenantId()),
                invite.role(),
                Instant.ofEpochMilli(invite.expiresAt()).toString(),
                valid
        );
    }

    LoginResult acceptTenantInvite(
            String inviteCode,
            String authenticatedUsername,
            String newUsername,
            String displayName,
            String password
    ) {
        if (inviteCode == null || inviteCode.isBlank()) {
            throw new IllegalArgumentException("邀请码不能为空");
        }
        String cleanCode = inviteCode.trim();
        long nowMs = clock.millis();
        TenantInviteRecord preview = store.findTenantInvite(cleanCode)
                .orElseThrow(() -> new IllegalArgumentException("邀请链接不存在或无效"));
        TenantRecord tenant = store.findTenant(preview.tenantId())
                .orElseThrow(() -> new IllegalStateException("目标工作区不存在"));
        if (!"ACTIVE".equalsIgnoreCase(tenant.status())) {
            throw new IllegalStateException("目标工作区未启用");
        }
        if (preview.usedBy() != null || preview.usedAt() != null) {
            throw new IllegalStateException("该邀请链接已被使用");
        }
        if (preview.expiresAt() <= nowMs) {
            throw new IllegalStateException("该邀请链接已过期");
        }

        boolean existingUserFlow = authenticatedUsername != null
                && !authenticatedUsername.isBlank()
                && !AuthContext.LOCAL_PRINCIPAL.username().equals(authenticatedUsername)
                && !AuthService.GUEST_USERNAME.equalsIgnoreCase(authenticatedUsername.trim());

        if (existingUserFlow) {
            String cleanAuthUser = authenticatedUsername.trim();
            UserRecord existingUser = store.findUser(cleanAuthUser)
                    .orElseThrow(() -> new IllegalArgumentException("当前登录账号不存在"));
            if (!existingUser.enabled()) {
                throw new IllegalStateException("当前账号已被禁用");
            }
            if (store.findTenantMembership(preview.tenantId(), existingUser.username()).isPresent()) {
                throw new IllegalStateException("您已是该工作区成员，无需重复加入");
            }
            TenantInviteRecord consumed = store.consumeTenantInvite(cleanCode, existingUser.username(), nowMs);
            store.upsertTenantMembership(new TenantMembershipRecord(
                    consumed.tenantId(),
                    existingUser.username(),
                    consumed.role(),
                    List.of(consumed.role()),
                    null,
                    nowMs
            ));
            ResolvedTenantAuthority authority = resolveAuthorityForTenant(existingUser, consumed.tenantId(), false)
                    .orElseThrow(() -> new IllegalStateException("工作区成员权限初始化失败"));
            return issueLoginWithNewRefresh(existingUser, authority);
        }

        String cleanUsername = requireValidUsername(newUsername);
        String cleanDisplay = (displayName == null || displayName.isBlank()) ? cleanUsername : displayName.trim();
        requireValidPassword(password);
        if (store.findUser(cleanUsername).isPresent()) {
            throw new IllegalStateException("用户名已存在，请先登录后再接受邀请：" + cleanUsername);
        }
        TenantInviteRecord consumed = store.consumeTenantInvite(cleanCode, cleanUsername, nowMs);
        UserRecord createdUser = store.createUser(new UserRecord(
                cleanUsername,
                cleanDisplay,
                consumed.role(),
                PasswordHasher.hash(password),
                true,
                1L,
                nowMs,
                nowMs,
                nowMs,
                nowMs,
                false,
                List.of(consumed.role()),
                null,
                null,
                null,
                false
        ));
        store.upsertTenantMembership(new TenantMembershipRecord(
                consumed.tenantId(),
                createdUser.username(),
                consumed.role(),
                List.of(consumed.role()),
                null,
                nowMs
        ));
        ResolvedTenantAuthority authority = resolveAuthorityForTenant(createdUser, consumed.tenantId(), false)
                .orElseThrow(() -> new IllegalStateException("工作区成员权限初始化失败"));
        return issueLoginWithNewRefresh(createdUser, authority);
    }

    CreateTenantResult createAdditionalTenant(String username, String tenantName, String industryPackId) {
        if (username == null || username.isBlank()
                || AuthContext.LOCAL_PRINCIPAL.username().equals(username)
                || AuthService.GUEST_USERNAME.equalsIgnoreCase(username.trim())) {
            throw new SecurityException("仅已登录企业账号可新建工作区");
        }
        String cleanTenantName = requireValidTenantName(tenantName);
        String cleanIndustryPack = sanitizeIndustryPackId(industryPackId);
        UserRecord user = store.findUser(username.trim())
                .orElseThrow(() -> new SecurityException("用户不存在"));
        if (!user.enabled()) {
            throw new SecurityException("账号已被禁用");
        }
        long nowMs = clock.millis();
        String tenantId = generateUniqueTenantSlug(cleanTenantName);
        TenantRecord created = store.createTenant(new TenantRecord(
                tenantId,
                cleanTenantName,
                cleanIndustryPack,
                "FREE",
                "ACTIVE",
                nowMs,
                nowMs
        ));
        store.upsertTenantMembership(new TenantMembershipRecord(
                created.id(),
                user.username(),
                AuthContext.ROLE_ADMIN,
                List.of(AuthContext.ROLE_ADMIN),
                null,
                nowMs
        ));
        ResolvedTenantAuthority authority = new ResolvedTenantAuthority(
                created.id(),
                created.name(),
                AuthContext.ROLE_ADMIN,
                List.of(AuthContext.ROLE_ADMIN),
                AuthContext.ALL_PERMISSIONS,
                false
        );
        LoginResult login = issueLoginWithNewRefresh(user, authority);
        TenantSummary summary = new TenantSummary(
                created.id(), created.name(), AuthContext.ROLE_ADMIN, created.industryPackId(), created.planTier()
        );
        return new CreateTenantResult(summary, login);
    }

    List<TenantSummary> listUserTenants(String username) {
        if (username == null || username.isBlank() || AuthService.GUEST_USERNAME.equalsIgnoreCase(username.trim())) {
            return List.of();
        }
        if (AuthContext.LOCAL_PRINCIPAL.username().equals(username)) {
            return List.of(defaultTenantSummary(AuthContext.ROLE_ADMIN));
        }
        Optional<UserRecord> userOpt = store.findUser(username.trim());
        if (userOpt.isEmpty()) {
            return List.of();
        }
        UserRecord user = userOpt.get();
        List<TenantMembershipRecord> memberships = store.listUserMemberships(user.username());
        if (memberships.isEmpty()) {
            return List.of(defaultTenantSummary(user.role()));
        }
        List<TenantSummary> result = new ArrayList<>();
        for (TenantMembershipRecord m : memberships) {
            Optional<TenantRecord> tenantOpt = store.findTenant(m.tenantId());
            if (tenantOpt.isPresent()) {
                TenantRecord t = tenantOpt.get();
                if (!"ACTIVE".equalsIgnoreCase(t.status())) {
                    continue;
                }
                String effectiveRole = AuthContext.DEFAULT_TENANT_ID.equals(t.id()) ? user.role() : m.role();
                result.add(new TenantSummary(t.id(), t.name(), effectiveRole, t.industryPackId(), t.planTier()));
            } else if (AuthContext.DEFAULT_TENANT_ID.equals(m.tenantId())) {
                result.add(defaultTenantSummary(user.role()));
            }
        }
        return List.copyOf(result);
    }

    TenantCurrentView getCurrentTenant(String tenantId, String username, String fallbackRole) {
        String normalized = AuthContext.normalizeTenantId(tenantId);
        Optional<TenantRecord> tenantOpt = store.findTenant(normalized);
        String name = tenantOpt.map(TenantRecord::name)
                .orElse(AuthContext.DEFAULT_TENANT_ID.equals(normalized) ? DEFAULT_TENANT_NAME : normalized);
        String industryPackId = tenantOpt.map(TenantRecord::industryPackId).orElse(null);
        String planTier = tenantOpt.map(TenantRecord::planTier)
                .orElse(AuthContext.DEFAULT_TENANT_ID.equals(normalized) ? "ENTERPRISE" : "FREE");
        String role = fallbackRole;
        if (username != null && !username.isBlank()
                && !AuthContext.LOCAL_PRINCIPAL.username().equals(username)
                && !AuthService.GUEST_USERNAME.equalsIgnoreCase(username.trim())) {
            Optional<TenantMembershipRecord> m = store.findTenantMembership(normalized, username.trim());
            if (m.isPresent()) {
                role = m.get().role();
            }
        }
        int memberCount = listTenantMembers(normalized).size();
        return new TenantCurrentView(normalized, name, role, industryPackId, planTier, memberCount);
    }

    List<TenantMemberView> listTenantMembers(String tenantId) {
        String normalized = AuthContext.normalizeTenantId(tenantId);
        List<TenantMembershipRecord> memberships = store.listTenantMemberships(normalized);
        List<TenantMemberView> views = new ArrayList<>();
        for (TenantMembershipRecord m : memberships) {
            Optional<UserRecord> userOpt = store.findUser(m.username());
            if (userOpt.isEmpty()) {
                continue;
            }
            UserRecord u = userOpt.get();
            String effectiveRole = AuthContext.DEFAULT_TENANT_ID.equals(normalized) ? u.role() : m.role();
            List<String> effectiveRoles = AuthContext.DEFAULT_TENANT_ID.equals(normalized) ? u.roles() : m.roles();
            views.add(new TenantMemberView(
                    normalized,
                    u.username(),
                    u.displayName(),
                    effectiveRole,
                    effectiveRoles,
                    u.enabled(),
                    u.department(),
                    m.joinedAt()
            ));
        }
        return List.copyOf(views);
    }

    String resolveTenantName(String tenantId) {
        String normalized = AuthContext.normalizeTenantId(tenantId);
        return store.findTenant(normalized)
                .map(TenantRecord::name)
                .orElse(AuthContext.DEFAULT_TENANT_ID.equals(normalized) ? DEFAULT_TENANT_NAME : normalized);
    }

    TenantSummary defaultTenantSummary(String role) {
        Optional<TenantRecord> def = store.findTenant(AuthContext.DEFAULT_TENANT_ID);
        return new TenantSummary(
                AuthContext.DEFAULT_TENANT_ID,
                def.map(TenantRecord::name).orElse(DEFAULT_TENANT_NAME),
                role,
                def.map(TenantRecord::industryPackId).orElse(null),
                def.map(TenantRecord::planTier).orElse("ENTERPRISE")
        );
    }

    private LoginResult issueLoginWithNewRefresh(UserRecord user, ResolvedTenantAuthority authority) {
        IssuedRefreshToken refresh = issueRefreshToken(user.username(), authority.tenantId(), user.tokenVersion());
        return owner.buildLoginResult(user, authority, refresh, listUserTenants(user.username()));
    }

    private String generateUniqueTenantSlug(String tenantName) {
        String ascii = tenantName.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s_]+", "-")
                .replaceAll("[^a-z0-9-]", "")
                .replaceAll("-{2,}", "-")
                .replaceAll("^-+|-+$", "");
        String prefix = ascii.isEmpty() ? "ws" : ascii.substring(0, Math.min(ascii.length(), 40));
        if (!Character.isLetterOrDigit(prefix.charAt(0))) {
            prefix = "ws-" + prefix;
        }
        if (!AuthContext.DEFAULT_TENANT_ID.equals(prefix)
                && !ascii.isEmpty()
                && prefix.length() >= 3
                && store.findTenant(prefix).isEmpty()) {
            return AuthContext.normalizeTenantId(prefix);
        }
        for (int attempt = 0; attempt < 16; attempt++) {
            String suffix = randomHex(8);
            String candidate = (prefix.length() > 50 ? prefix.substring(0, 50) : prefix) + "-" + suffix;
            candidate = candidate.replaceAll("-{2,}", "-");
            if (!AuthContext.DEFAULT_TENANT_ID.equals(candidate) && store.findTenant(candidate).isEmpty()) {
                return AuthContext.normalizeTenantId(candidate);
            }
        }
        return AuthContext.normalizeTenantId("ws-" + randomHex(12));
    }

    private static String requireValidTenantName(String tenantName) {
        if (tenantName == null || tenantName.isBlank()) {
            throw new IllegalArgumentException("企业/工作区名称不能为空");
        }
        String trimmed = tenantName.trim();
        if (trimmed.length() < 2 || trimmed.length() > 128) {
            throw new IllegalArgumentException("企业/工作区名称长度需在 2 到 128 个字符之间");
        }
        return trimmed;
    }

    private static String sanitizeIndustryPackId(String industryPackId) {
        if (industryPackId == null || industryPackId.isBlank()) {
            return null;
        }
        String trimmed = industryPackId.trim();
        if (trimmed.length() > 64) {
            throw new IllegalArgumentException("行业模板标识长度不能超过 64 字符");
        }
        return trimmed;
    }

    private static String requireValidUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        String trimmed = username.trim();
        if (!VALID_USERNAME.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("用户名仅支持 2-64 位字母、数字及 . _ -");
        }
        if (RESERVED_USERNAMES.contains(trimmed.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("该用户名为系统保留标识，请更换用户名");
        }
        return trimmed;
    }

    private static void requireValidPassword(String password) {
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("密码长度不能少于 6 位");
        }
    }

    private static String generateOpaqueToken(String prefix) {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String randomHex(int chars) {
        byte[] bytes = new byte[(chars + 1) / 2];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes).substring(0, chars);
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 算法不可用", error);
        }
    }
}
