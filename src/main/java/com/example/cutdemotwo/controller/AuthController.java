package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.TenantAuthModels;
import com.example.cutdemotwo.config.TraceIdFilter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 企业认证接口控制器：提供登录态探测（/me）、口令签发令牌（/login）、游客模式（/guest）、主动登出吊销（/logout）与自助改密（/password）。
 */
@RestController
@RequestMapping("/api/v2/auth")
public class AuthController {
    public static final String REFRESH_COOKIE_NAME = "cutplan_refresh_token";
    public static final String REFRESH_COOKIE_PATH = "/api/v2/auth";

    private final AuthService authService;
    private final OperationAuditService auditService;

    public record LoginRequest(String username, String password) {}

    public record PasswordChangeRequest(String currentPassword, String newPassword) {}

    public record RegisterTenantRequest(
            String tenantName,
            String industryPackId,
            String username,
            String displayName,
            String password
    ) {}

    public record RefreshRequest(String refreshToken) {}

    public record SwitchTenantRequest(String tenantId) {}

    public record AcceptInviteRequest(String username, String displayName, String password) {}

    public AuthController(AuthService authService) {
        this(authService, null);
    }

    @Autowired
    public AuthController(AuthService authService, OperationAuditService auditService) {
        this.authService = authService;
        this.auditService = auditService;
    }

    @GetMapping("/me")
    public AuthService.MeResponse me(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return authService.me(authorization);
    }

    public ResponseEntity<?> login(LoginRequest request) {
        return login(request, null);
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody(required = false) LoginRequest request, HttpServletRequest httpRequest) {
        String ip = httpRequest == null ? null : httpRequest.getRemoteAddr();
        if (request == null || request.username() == null || request.password() == null) {
            return unauthorized("请输入用户名与密码");
        }
        String attemptedUser = request.username().trim();
        Optional<Long> lockedSeconds = authService.checkLoginLockout(attemptedUser, ip);
        if (lockedSeconds.isPresent()) {
            if (auditService != null) {
                auditService.recordRaw(
                        attemptedUser.isEmpty() ? "ANONYMOUS" : attemptedUser,
                        AuthContext.ACTOR_USER,
                        null,
                        null,
                        "AUTH_LOGIN",
                        "USER",
                        attemptedUser,
                        "POST",
                        "/api/v2/auth/login",
                        "DENIED",
                        429,
                        ip,
                        Map.of("reason", "LOGIN_LOCKED", "retryAfterSeconds", lockedSeconds.get()),
                        resolveAuditTenantForUser(attemptedUser)
                );
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", "LOGIN_LOCKED");
            body.put("message", "连续登录失败次数过多，请 " + Math.max(1L, lockedSeconds.get()) + " 秒后重试");
            body.put("traceId", currentTraceId());
            body.put("retryable", true);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", String.valueOf(Math.max(1L, lockedSeconds.get())))
                    .body(body);
        }

        Optional<AuthService.LoginResult> result = authService.authenticate(attemptedUser, request.password());
        if (result.isEmpty()) {
            authService.recordLoginFailure(attemptedUser, ip);
            if (auditService != null) {
                auditService.recordRaw(
                        attemptedUser.isEmpty() ? "ANONYMOUS" : attemptedUser,
                        AuthContext.ACTOR_USER,
                        null,
                        null,
                        "AUTH_LOGIN",
                        "USER",
                        attemptedUser,
                        "POST",
                        "/api/v2/auth/login",
                        "FAILED",
                        401,
                        ip,
                        Map.of("reason", "INVALID_CREDENTIALS_OR_DISABLED"),
                        resolveAuditTenantForUser(attemptedUser)
                );
            }
            return unauthorized("用户名、密码错误或账号已禁用");
        }
        authService.clearLoginFailures(attemptedUser, ip);
        AuthService.LoginResult login = result.get();
        if (auditService != null) {
            auditService.recordRaw(
                    login.username(),
                    AuthContext.ACTOR_USER,
                    login.role(),
                    null,
                    "AUTH_LOGIN",
                    "USER",
                    login.username(),
                    "POST",
                    "/api/v2/auth/login",
                    "SUCCESS",
                    200,
                    ip,
                    Map.of("role", login.role(), "superAdmin", login.superAdmin(), "tenantId", login.tenantId()),
                    login.tenantId()
            );
        }
        return okWithRefreshCookie(login);
    }

    @PostMapping("/register")
    public ResponseEntity<AuthService.LoginResult> register(
            @RequestBody(required = false) RegisterTenantRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        AuthService.LoginResult login = authService.registerTenantAndOwner(
                request.tenantName(),
                request.industryPackId(),
                request.username(),
                request.displayName(),
                request.password()
        );
        if (auditService != null) {
            auditService.recordRaw(
                    login.username(),
                    AuthContext.ACTOR_USER,
                    login.role(),
                    null,
                    "AUTH_REGISTER",
                    "TENANT",
                    login.tenantId(),
                    "POST",
                    "/api/v2/auth/register",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("tenantId", login.tenantId(), "tenantName", login.tenantName() == null ? "" : login.tenantName()),
                    login.tenantId()
            );
        }
        return okWithRefreshCookie(login);
    }

    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(
            @RequestBody(required = false) RefreshRequest request,
            HttpServletRequest httpRequest
    ) {
        String rawToken = (request != null && request.refreshToken() != null && !request.refreshToken().isBlank())
                ? request.refreshToken().trim()
                : extractRefreshCookie(httpRequest);
        Optional<AuthService.LoginResult> rotated = authService.refreshSession(rawToken);
        if (rotated.isEmpty()) {
            return unauthorizedWithClearedCookie("刷新令牌无效、已过期或已触发安全吊销，请重新登录");
        }
        AuthService.LoginResult login = rotated.get();
        if (auditService != null) {
            auditService.recordRaw(
                    login.username(),
                    AuthContext.ACTOR_USER,
                    login.role(),
                    null,
                    "AUTH_REFRESH",
                    "USER",
                    login.username(),
                    "POST",
                    "/api/v2/auth/refresh",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("tenantId", login.tenantId()),
                    login.tenantId()
            );
        }
        return okWithRefreshCookie(login);
    }

    @PostMapping("/switch-tenant")
    public ResponseEntity<AuthService.LoginResult> switchTenant(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) SwitchTenantRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = resolvePrincipal(authorization);
        if (principal == null || !principal.authenticated() || principal.isAgent()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录后再切换工作区");
        }
        if (request == null || request.tenantId() == null || request.tenantId().isBlank()) {
            throw new IllegalArgumentException("必须指定目标工作区 tenantId");
        }
        AuthService.LoginResult login;
        try {
            login = authService.switchTenant(principal.username(), request.tenantId());
        } catch (SecurityException denied) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, denied.getMessage());
        }
        String previousCookie = extractRefreshCookie(httpRequest);
        if (previousCookie != null && !previousCookie.isBlank()) {
            authService.revokeRefreshToken(previousCookie);
        }
        if (auditService != null) {
            auditService.record(
                    principal,
                    "AUTH_SWITCH_TENANT",
                    "TENANT",
                    login.tenantId(),
                    "POST",
                    "/api/v2/auth/switch-tenant",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("fromTenantId", principal.tenantId(), "toTenantId", login.tenantId())
            );
        }
        return okWithRefreshCookie(login);
    }

    @GetMapping("/invites/{inviteCode}")
    public TenantAuthModels.TenantInvitePreview previewInvite(@PathVariable("inviteCode") String inviteCode) {
        return authService.previewInvite(inviteCode);
    }

    @PostMapping("/invites/{inviteCode}/accept")
    public ResponseEntity<AuthService.LoginResult> acceptInvite(
            @PathVariable("inviteCode") String inviteCode,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) AcceptInviteRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = resolvePrincipal(authorization);
        String authenticatedUsername = (principal != null
                && principal.authenticated()
                && !principal.isAgent()
                && !AuthService.GUEST_USERNAME.equalsIgnoreCase(principal.username()))
                ? principal.username()
                : null;
        AuthService.LoginResult login = authService.acceptTenantInvite(
                inviteCode,
                authenticatedUsername,
                request == null ? null : request.username(),
                request == null ? null : request.displayName(),
                request == null ? null : request.password()
        );
        if (auditService != null) {
            auditService.recordRaw(
                    login.username(),
                    AuthContext.ACTOR_USER,
                    login.role(),
                    null,
                    "TENANT_INVITE_ACCEPT",
                    "TENANT",
                    login.tenantId(),
                    "POST",
                    "/api/v2/auth/invites/" + inviteCode + "/accept",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("tenantId", login.tenantId(), "role", login.role(), "existingUser", authenticatedUsername != null),
                    login.tenantId()
            );
        }
        return okWithRefreshCookie(login);
    }

    @PostMapping("/guest")
    public ResponseEntity<AuthService.LoginResult> guestLogin(HttpServletRequest httpRequest) {
        String ip = httpRequest == null ? null : httpRequest.getRemoteAddr();
        AuthService.LoginResult guest = authService.issueGuestSession();
        if (auditService != null) {
            auditService.recordRaw(
                    guest.username(),
                    AuthContext.ACTOR_USER,
                    guest.role(),
                    null,
                    "AUTH_GUEST_LOGIN",
                    "USER",
                    guest.username(),
                    "POST",
                    "/api/v2/auth/guest",
                    "SUCCESS",
                    200,
                    ip,
                    Map.of("role", guest.role(), "guest", true),
                    guest.tenantId()
            );
        }
        return ResponseEntity.ok(guest);
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest httpRequest
    ) {
        Optional<AuthContext.Principal> revoked = authService.revokeTokenByHeader(authorization, "LOGOUT");
        String cookieRefresh = extractRefreshCookie(httpRequest);
        if (cookieRefresh != null && !cookieRefresh.isBlank()) {
            authService.revokeRefreshToken(cookieRefresh);
        }
        AuthContext.Principal actor = revoked.orElse(AuthContext.current());
        if (auditService != null) {
            auditService.record(
                    actor,
                    "AUTH_LOGOUT",
                    "USER",
                    actor != null ? actor.username() : null,
                    "POST",
                    "/api/v2/auth/logout",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("revoked", true)
            );
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, buildClearedRefreshCookie().toString())
                .body(Map.of("revoked", true));
    }

    @PutMapping("/password")
    public ResponseEntity<Map<String, Object>> changePassword(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) PasswordChangeRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = AuthContext.current();
        if ((principal == null || !principal.authenticated()) && authorization != null) {
            principal = authService.verifyAuthorizationHeader(authorization).orElse(principal);
        }
        if (principal == null || !principal.authenticated() || principal.isAgent()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of(
                            "code", "INVALID_INPUT",
                            "message", "仅已登录用户主体可自助修改密码",
                            "traceId", currentTraceId(),
                            "retryable", false
                    ));
        }
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        String ip = httpRequest == null ? null : httpRequest.getRemoteAddr();
        try {
            authService.changePassword(principal.username(), request.currentPassword(), request.newPassword());
            authService.revokeTokenByHeader(authorization, "PASSWORD_CHANGED");
            if (auditService != null) {
                auditService.record(
                        principal,
                        "AUTH_PASSWORD_CHANGE",
                        "USER",
                        principal.username(),
                        "PUT",
                        "/api/v2/auth/password",
                        "SUCCESS",
                        200,
                        ip,
                        Map.of("username", principal.username())
                );
            }
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, buildClearedRefreshCookie().toString())
                    .body(Map.of("updated", true));
        } catch (RuntimeException error) {
            if (auditService != null) {
                auditService.record(
                        principal,
                        "AUTH_PASSWORD_CHANGE",
                        "USER",
                        principal.username(),
                        "PUT",
                        "/api/v2/auth/password",
                        "FAILED",
                        400,
                        ip,
                        Map.of("reason", error.getMessage() == null ? "FAILED" : error.getMessage())
                );
            }
            throw error;
        }
    }

    private String resolveAuditTenantForUser(String username) {
        if (username == null || username.isBlank()) {
            return AuthContext.DEFAULT_TENANT_ID;
        }
        List<AuthService.TenantSummary> tenants = authService.listUserTenants(username);
        if (tenants.isEmpty()) {
            return AuthContext.DEFAULT_TENANT_ID;
        }
        if (tenants.size() == 1) {
            return tenants.get(0).id();
        }
        for (AuthService.TenantSummary t : tenants) {
            if (AuthContext.DEFAULT_TENANT_ID.equals(t.id())) {
                return AuthContext.DEFAULT_TENANT_ID;
            }
        }
        return tenants.get(0).id();
    }

    private AuthContext.Principal resolvePrincipal(String authorization) {
        AuthContext.Principal principal = AuthContext.current();
        if ((principal == null || !principal.authenticated()) && authorization != null) {
            principal = authService.verifyAuthorizationHeader(authorization).orElse(principal);
        }
        return principal;
    }

    private ResponseEntity<AuthService.LoginResult> okWithRefreshCookie(AuthService.LoginResult login) {
        if (login.refreshToken() != null && !login.refreshToken().isBlank()) {
            ResponseCookie cookie = buildRefreshCookie(login.refreshToken(), authService.getRefreshTokenTtlSeconds());
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, cookie.toString())
                    .body(login);
        }
        return ResponseEntity.ok(login);
    }

    static ResponseCookie buildRefreshCookie(String rawRefreshToken, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, rawRefreshToken)
                .httpOnly(true)
                .sameSite("Lax")
                .path(REFRESH_COOKIE_PATH)
                .maxAge(Math.max(0L, maxAgeSeconds))
                .build();
    }

    static ResponseCookie buildClearedRefreshCookie() {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, "")
                .httpOnly(true)
                .sameSite("Lax")
                .path(REFRESH_COOKIE_PATH)
                .maxAge(0L)
                .build();
    }

    static String extractRefreshCookie(HttpServletRequest request) {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (cookie != null && REFRESH_COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static ResponseEntity<Map<String, Object>> unauthorizedWithClearedCookie(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "UNAUTHORIZED");
        body.put("message", message);
        body.put("traceId", currentTraceId());
        body.put("retryable", false);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header("WWW-Authenticate", "Bearer realm=\"cutdemo\"")
                .header(HttpHeaders.SET_COOKIE, buildClearedRefreshCookie().toString())
                .body(body);
    }

    private static ResponseEntity<Map<String, Object>> unauthorized(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "UNAUTHORIZED");
        body.put("message", message);
        body.put("traceId", currentTraceId());
        body.put("retryable", false);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header("WWW-Authenticate", "Bearer realm=\"cutdemo\"")
                .body(body);
    }

    private static String currentTraceId() {
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        if (traceId != null && !traceId.isBlank()) {
            return traceId;
        }
        return UUID.randomUUID().toString().replace("-", "");
    }
}
