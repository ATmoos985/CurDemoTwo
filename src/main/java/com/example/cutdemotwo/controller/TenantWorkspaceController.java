package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.TenantAuthModels;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * SaaS 多租户工作区管理控制器：
 * 提供当前工作区概览（/current）、我的工作区列表（/mine）、新建企业/厂区工作区（POST /）、
 * 成员列表（/members，管理员专属）与邀请链接签发（/invites，管理员专属）。
 */
@RestController
@RequestMapping("/api/v2/tenants")
public class TenantWorkspaceController {
    private final AuthService authService;
    private final OperationAuditService auditService;

    public record CreateTenantRequest(String name, String industryPackId) {}

    public record CreateInviteRequest(String role, String emailHint, Long ttlHours) {}

    public TenantWorkspaceController(AuthService authService) {
        this(authService, null);
    }

    @Autowired
    public TenantWorkspaceController(AuthService authService, OperationAuditService auditService) {
        this.authService = authService;
        this.auditService = auditService;
    }

    @GetMapping("/current")
    public TenantAuthModels.TenantCurrentView currentTenant() {
        AuthContext.Principal principal = currentOrLocal();
        return authService.getCurrentTenant(resolveActiveTenantId(principal), principal.username(), principal.role());
    }

    @GetMapping("/mine")
    public List<AuthService.TenantSummary> myTenants() {
        AuthContext.Principal principal = currentOrLocal();
        return authService.listUserTenants(principal.username());
    }

    @PostMapping
    public ResponseEntity<TenantAuthModels.CreateTenantResult> createTenant(
            @RequestBody(required = false) CreateTenantRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = AuthContext.current();
        if (principal == null || !principal.authenticated() || principal.isAgent()
                || principal.isPureDemo()
                || AuthService.GUEST_USERNAME.equalsIgnoreCase(principal.username())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅正式非演示企业账号可新建工作区");
        }
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        TenantAuthModels.CreateTenantResult result;
        try {
            result = authService.createAdditionalTenant(principal.username(), request.name(), request.industryPackId());
        } catch (SecurityException denied) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, denied.getMessage());
        }
        if (auditService != null) {
            auditService.record(
                    principal,
                    "TENANT_CREATE",
                    "TENANT",
                    result.tenant().id(),
                    "POST",
                    "/api/v2/tenants",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("tenantId", result.tenant().id(), "name", result.tenant().name())
            );
        }
        if (result.login() != null && result.login().refreshToken() != null && !result.login().refreshToken().isBlank()) {
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, AuthController.buildRefreshCookie(
                            result.login().refreshToken(), authService.getRefreshTokenTtlSeconds()).toString())
                    .body(result);
        }
        return ResponseEntity.ok(result);
    }

    @GetMapping("/members")
    public List<TenantAuthModels.TenantMemberView> listMembers() {
        AuthContext.Principal principal = currentOrLocal();
        requireTenantAdmin(principal);
        return authService.listTenantMembers(resolveActiveTenantId(principal));
    }

    @PostMapping("/invites")
    public TenantAuthModels.TenantInviteCreated createInvite(
            @RequestBody(required = false) CreateInviteRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = currentOrLocal();
        requireTenantAdmin(principal);
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        long ttlHours = request.ttlHours() == null ? 72L : request.ttlHours();
        TenantAuthModels.TenantInviteCreated created = authService.createTenantInvite(
                resolveActiveTenantId(principal),
                request.role(),
                principal.username(),
                request.emailHint(),
                ttlHours
        );
        if (auditService != null) {
            auditService.record(
                    principal,
                    "TENANT_INVITE_CREATE",
                    "TENANT_INVITE",
                    created.inviteCode(),
                    "POST",
                    "/api/v2/tenants/invites",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    Map.of("tenantId", created.tenantId(), "role", created.role())
            );
        }
        return created;
    }

    private String resolveActiveTenantId(AuthContext.Principal principal) {
        return authService.isEnabled() ? principal.tenantId() : TenantContext.currentTenantId();
    }

    private AuthContext.Principal currentOrLocal() {
        AuthContext.Principal principal = AuthContext.current();
        if (principal != null) {
            return principal;
        }
        if (!authService.isEnabled()) {
            return AuthContext.LOCAL_PRINCIPAL;
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录或访问令牌已失效");
    }

    private void requireTenantAdmin(AuthContext.Principal principal) {
        if (!authService.isEnabled()) {
            return;
        }
        boolean allowed = principal != null
                && !principal.isAgent()
                && (principal.superAdmin()
                || AuthContext.ROLE_ADMIN.equals(principal.role())
                || principal.hasPermission(AuthContext.PERM_ADMIN_SECURITY));
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅当前工作区管理员可执行此操作");
        }
    }
}
