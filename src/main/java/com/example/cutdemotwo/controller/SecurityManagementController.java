package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.SecurityAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 管理员安全管理控制器：提供用户账户与细粒度权限治理（/api/v2/users/**、/api/v2/permissions/catalog）、
 * 全站 AI Agent 凭证（/api/v2/agents/**）以及个人 AI Agent 自助管理（/api/v2/auth/my-agents/**）。
 */
@RestController
@RequestMapping("/api/v2")
public class SecurityManagementController {
    private final SecurityAdminService adminService;
    private final OperationAuditService auditService;

    public record CreateUserRequest(
            String username,
            String displayName,
            String role,
            String password,
            List<String> roles,
            List<String> customPermissions,
            String department,
            String phone,
            Boolean mustChangePassword
    ) {
        public CreateUserRequest(String username, String displayName, String role, String password) {
            this(username, displayName, role, password, null, null, null, null, Boolean.FALSE);
        }
    }

    public record UpdateUserRequest(
            String displayName,
            String role,
            List<String> roles,
            List<String> customPermissions,
            Boolean resetPermissionsToDefault,
            String department,
            String phone
    ) {
        public UpdateUserRequest(String displayName, String role) {
            this(displayName, role, null, null, Boolean.FALSE, null, null);
        }
    }

    public record UserStatusRequest(Boolean enabled) {}

    public record ResetPasswordRequest(String newPassword, Boolean mustChangePassword) {
        public ResetPasswordRequest(String newPassword) {
            this(newPassword, Boolean.FALSE);
        }
    }

    public record CreateAgentRequest(String name, List<String> scopes, String description, Long ttlHours) {}

    public record RevokeAgentRequest(String reason) {}

    public SecurityManagementController(SecurityAdminService adminService, OperationAuditService auditService) {
        this.adminService = adminService;
        this.auditService = auditService;
    }

    @GetMapping("/users")
    public Map<String, Object> listUsers(
            @RequestParam(value = "q", required = false) String query,
            @RequestParam(value = "role", required = false) String role,
            @RequestParam(value = "enabled", required = false) Boolean enabled
    ) {
        return Map.of("items", adminService.listUsers(query, role, enabled));
    }

    @GetMapping("/permissions/catalog")
    public SecurityAdminService.PermissionCatalogResponse permissionCatalog() {
        return adminService.getPermissionCatalog();
    }

    @PostMapping("/users")
    public ResponseEntity<SecurityAdminService.UserAccountView> createUser(
            @RequestBody(required = false) CreateUserRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        boolean grantsAdmin = grantsAdminPrivilege(request.role(), request.roles(), request.customPermissions());
        if (grantsAdmin && !isCallerSuperAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可创建具备管理员权限的账号");
        }
        SecurityAdminService.UserAccountView created = adminService.createUser(
                request.username(),
                request.displayName(),
                request.role(),
                request.roles(),
                request.customPermissions(),
                request.password(),
                request.department(),
                request.phone(),
                Boolean.TRUE.equals(request.mustChangePassword())
        );
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", created.username());
        detail.put("role", created.role());
        detail.put("roles", created.roles());
        detail.put("effectivePermissions", created.effectivePermissions());
        auditService.record(
                AuthContext.current(),
                "USER_CREATE",
                "USER",
                created.username(),
                "POST",
                "/api/v2/users",
                "SUCCESS",
                201,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                detail
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/users/{username}")
    public SecurityAdminService.UserAccountView updateUser(
            @PathVariable("username") String username,
            @RequestBody(required = false) UpdateUserRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        SecurityAdminService.UserAccountView target = adminService.findUser(username).orElse(null);
        if ((adminService.isSuperAdmin(username) || (target != null && target.superAdmin())) && !isCallerSuperAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可变更超级管理员账户配置");
        }
        boolean touchesAdmin = (target != null && (AuthContext.ROLE_ADMIN.equals(target.role())
                || target.roles().contains(AuthContext.ROLE_ADMIN)
                || target.effectivePermissions().contains(AuthContext.PERM_ADMIN_SECURITY)))
                || grantsAdminPrivilege(request.role(), request.roles(), request.customPermissions());
        if (touchesAdmin && !isCallerSuperAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可授予或调整管理员权限");
        }

        SecurityAdminService.UserAccountView updated = adminService.updateUserGovernance(
                username,
                request.displayName(),
                request.role(),
                request.roles(),
                request.customPermissions(),
                Boolean.TRUE.equals(request.resetPermissionsToDefault()),
                request.department(),
                request.phone()
        );
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("role", updated.role());
        detail.put("roles", updated.roles());
        detail.put("displayName", updated.displayName());
        detail.put("effectivePermissions", updated.effectivePermissions());
        auditService.record(
                AuthContext.current(),
                "USER_UPDATE",
                "USER",
                updated.username(),
                "PUT",
                "/api/v2/users/" + updated.username(),
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                detail
        );
        return updated;
    }

    @PostMapping("/users/{username}/status")
    public SecurityAdminService.UserAccountView updateUserStatus(
            @PathVariable("username") String username,
            @RequestBody(required = false) UserStatusRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null || request.enabled() == null) {
            throw new IllegalArgumentException("必须指定 enabled 状态字段");
        }
        SecurityAdminService.UserAccountView updated = adminService.updateUserStatus(username, request.enabled());
        auditService.record(
                AuthContext.current(),
                "USER_STATUS_CHANGE",
                "USER",
                updated.username(),
                "POST",
                "/api/v2/users/" + updated.username() + "/status",
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                Map.of("enabled", updated.enabled(), "tokenVersion", updated.tokenVersion())
        );
        return updated;
    }

    @PostMapping("/users/{username}/reset-password")
    public Map<String, Object> resetPassword(
            @PathVariable("username") String username,
            @RequestBody(required = false) ResetPasswordRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        if (adminService.isSuperAdmin(username) && !isCallerSuperAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可重置超级管理员密码");
        }
        boolean mustChange = Boolean.TRUE.equals(request.mustChangePassword());
        long tokenVersion = adminService.resetUserPassword(username, request.newPassword(), mustChange);
        auditService.record(
                AuthContext.current(),
                "USER_PASSWORD_RESET",
                "USER",
                username,
                "POST",
                "/api/v2/users/" + username + "/reset-password",
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                Map.of("tokenVersion", tokenVersion, "mustChangePassword", mustChange)
        );
        return Map.of("updated", true, "tokenVersion", tokenVersion, "mustChangePassword", mustChange);
    }

    @PostMapping("/users/{username}/force-logout")
    public SecurityAdminService.UserAccountView forceLogout(
            @PathVariable("username") String username,
            HttpServletRequest httpRequest
    ) {
        if (adminService.isSuperAdmin(username) && !isCallerSuperAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可对超级管理员执行强制下线");
        }
        SecurityAdminService.UserAccountView updated = adminService.forceLogoutUser(username);
        auditService.record(
                AuthContext.current(),
                "USER_FORCE_LOGOUT",
                "USER",
                updated.username(),
                "POST",
                "/api/v2/users/" + updated.username() + "/force-logout",
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                Map.of("tokenVersion", updated.tokenVersion())
        );
        return updated;
    }

    @DeleteMapping("/users/{username}")
    public Map<String, Object> deleteUser(
            @PathVariable("username") String username,
            HttpServletRequest httpRequest
    ) {
        if (adminService.isSuperAdmin(username) && !isCallerSuperAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可操作超级管理员账户");
        }
        adminService.deleteUser(username, AuthContext.username());
        auditService.record(
                AuthContext.current(),
                "USER_DELETE",
                "USER",
                username,
                "DELETE",
                "/api/v2/users/" + username,
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                Map.of("deleted", true)
        );
        return Map.of("deleted", true, "username", username);
    }

    @GetMapping("/agents")
    public Map<String, Object> listAgents() {
        return Map.of("items", adminService.listAgents());
    }

    @PostMapping("/agents")
    public ResponseEntity<SecurityAdminService.IssueAgentResult> issueAgent(
            @RequestBody(required = false) CreateAgentRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        String owner = AuthContext.username() == null ? "ADMIN" : AuthContext.username();
        SecurityAdminService.IssueAgentResult issued = adminService.issueAgent(
                request.name(), request.scopes(), request.description(), request.ttlHours(), owner
        );
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", issued.agent().name());
        detail.put("scopes", issued.agent().scopes());
        auditService.record(
                AuthContext.current(),
                "AGENT_ISSUE",
                "AGENT",
                issued.agent().agentId(),
                "POST",
                "/api/v2/agents",
                "SUCCESS",
                201,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                detail
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(issued);
    }

    @PostMapping("/agents/{agentId}/revoke")
    public SecurityAdminService.AgentCredentialView revokeAgent(
            @PathVariable("agentId") String agentId,
            @RequestBody(required = false) RevokeAgentRequest request,
            HttpServletRequest httpRequest
    ) {
        SecurityAdminService.AgentCredentialView revoked = adminService.revokeAgent(agentId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("tokenVersion", revoked.tokenVersion());
        if (request != null && request.reason() != null && !request.reason().isBlank()) {
            detail.put("reason", request.reason().trim());
        }
        auditService.record(
                AuthContext.current(),
                "AGENT_REVOKE",
                "AGENT",
                revoked.agentId(),
                "POST",
                "/api/v2/agents/" + revoked.agentId() + "/revoke",
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                detail
        );
        return revoked;
    }

    @GetMapping("/auth/my-agents")
    public Map<String, Object> listMyAgents() {
        AuthContext.Principal principal = requireMyAgentPrincipal();
        return Map.of("items", adminService.listAgentsByOwner(principal.username()));
    }

    @PostMapping("/auth/my-agents")
    public ResponseEntity<SecurityAdminService.IssueAgentResult> issueMyAgent(
            @RequestBody(required = false) CreateAgentRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = requireMyAgentPrincipal();
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        String clientIp = httpRequest == null ? null : httpRequest.getRemoteAddr();
        try {
            SecurityAdminService.IssueAgentResult issued = adminService.issueAgent(
                    request.name(), request.scopes(), request.description(), request.ttlHours(), principal.username()
            );
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("name", issued.agent().name());
            detail.put("ownerUsername", issued.agent().ownerUsername());
            detail.put("scopes", issued.agent().scopes());
            auditService.record(
                    principal,
                    "MY_AGENT_ISSUE",
                    "AGENT",
                    issued.agent().agentId(),
                    "POST",
                    "/api/v2/auth/my-agents",
                    "SUCCESS",
                    201,
                    clientIp,
                    detail
            );
            return ResponseEntity.status(HttpStatus.CREATED).body(issued);
        } catch (IllegalArgumentException ex) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("ownerUsername", principal.username());
            detail.put("error", ex.getMessage());
            auditService.record(
                    principal,
                    "MY_AGENT_ISSUE",
                    "AGENT",
                    null,
                    "POST",
                    "/api/v2/auth/my-agents",
                    "FAILED",
                    400,
                    clientIp,
                    detail
            );
            throw ex;
        }
    }

    @PostMapping("/auth/my-agents/{agentId}/revoke")
    public SecurityAdminService.AgentCredentialView revokeMyAgent(
            @PathVariable("agentId") String agentId,
            @RequestBody(required = false) RevokeAgentRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthContext.Principal principal = requireMyAgentPrincipal();
        String cleanId = agentId == null ? "" : agentId.trim();
        if (cleanId.isEmpty()) {
            throw new IllegalArgumentException("agentId 不能为空");
        }
        String clientIp = httpRequest == null ? null : httpRequest.getRemoteAddr();
        SecurityAdminService.AgentCredentialView existing = adminService.findAgent(cleanId).orElse(null);
        if (existing == null) {
            auditService.record(
                    principal,
                    "MY_AGENT_REVOKE",
                    "AGENT",
                    cleanId,
                    "POST",
                    "/api/v2/auth/my-agents/" + cleanId + "/revoke",
                    "FAILED",
                    404,
                    clientIp,
                    Map.of("ownerUsername", principal.username(), "reason", "NOT_FOUND")
            );
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI Agent 凭证不存在：" + cleanId);
        }
        if (!Objects.equals(principal.username(), existing.ownerUsername())) {
            auditService.record(
                    principal,
                    "MY_AGENT_REVOKE",
                    "AGENT",
                    existing.agentId(),
                    "POST",
                    "/api/v2/auth/my-agents/" + existing.agentId() + "/revoke",
                    "FAILED",
                    403,
                    clientIp,
                    Map.of("ownerUsername", principal.username(), "targetOwnerUsername", existing.ownerUsername(),
                            "reason", "CROSS_OWNER_DENIED")
            );
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅允许吊销归属本人的 AI Agent 凭证");
        }
        SecurityAdminService.AgentCredentialView revoked = adminService.revokeAgent(cleanId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ownerUsername", principal.username());
        detail.put("tokenVersion", revoked.tokenVersion());
        if (request != null && request.reason() != null && !request.reason().isBlank()) {
            detail.put("reason", request.reason().trim());
        }
        auditService.record(
                principal,
                "MY_AGENT_REVOKE",
                "AGENT",
                revoked.agentId(),
                "POST",
                "/api/v2/auth/my-agents/" + revoked.agentId() + "/revoke",
                "SUCCESS",
                200,
                clientIp,
                detail
        );
        return revoked;
    }

    private static boolean isCallerSuperAdmin() {
        AuthContext.Principal principal = AuthContext.current();
        return principal == null || !principal.authenticated()
                || (principal.superAdmin() && AuthContext.DEFAULT_TENANT_ID.equals(principal.tenantId()));
    }

    private static boolean grantsAdminPrivilege(String role, List<String> roles, List<String> customPermissions) {
        if (role != null && AuthContext.ROLE_ADMIN.equalsIgnoreCase(role.trim())) {
            return true;
        }
        if (roles != null && roles.stream().anyMatch(r -> r != null && AuthContext.ROLE_ADMIN.equalsIgnoreCase(r.trim()))) {
            return true;
        }
        return customPermissions != null
                && customPermissions.stream().anyMatch(p -> p != null && AuthContext.PERM_ADMIN_SECURITY.equalsIgnoreCase(p.trim()));
    }

    private static AuthContext.Principal requireMyAgentPrincipal() {
        AuthContext.Principal principal = AuthContext.current();
        if (principal == null || principal.isAgent() || principal.isPureDemo()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅允许人工 ADMIN 或 PLANNER 管理个人 AI Agent 凭证");
        }
        if (!principal.hasPermission(AuthContext.PERM_ADMIN_SECURITY)
                && !principal.hasPermission(AuthContext.PERM_PLAN_WRITE)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅允许 ADMIN 或 PLANNER 管理个人 AI Agent 凭证");
        }
        if (principal.username() == null || principal.username().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无法识别当前操作账号");
        }
        return principal;
    }
}
