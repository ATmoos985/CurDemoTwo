package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.SecurityAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 管理员安全管理控制器：提供用户账户（/api/v2/users/**）、AI Agent 凭证（/api/v2/agents/**）
 * 以及个人 AI Agent 自助管理（/api/v2/auth/my-agents/**）全生命周期管理。
 */
@RestController
@RequestMapping("/api/v2")
public class SecurityManagementController {
    private final SecurityAdminService adminService;
    private final OperationAuditService auditService;

    public record CreateUserRequest(String username, String displayName, String role, String password) {}

    public record UpdateUserRequest(String displayName, String role) {}

    public record UserStatusRequest(Boolean enabled) {}

    public record ResetPasswordRequest(String newPassword) {}

    public record CreateAgentRequest(String name, List<String> scopes, String description, Long ttlHours) {}

    public record RevokeAgentRequest(String reason) {}

    public SecurityManagementController(SecurityAdminService adminService, OperationAuditService auditService) {
        this.adminService = adminService;
        this.auditService = auditService;
    }

    @GetMapping("/users")
    public Map<String, Object> listUsers() {
        return Map.of("items", adminService.listUsers());
    }

    @PostMapping("/users")
    public ResponseEntity<SecurityAdminService.UserAccountView> createUser(
            @RequestBody(required = false) CreateUserRequest request,
            HttpServletRequest httpRequest
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求正文不能为空");
        }
        SecurityAdminService.UserAccountView created = adminService.createUser(
                request.username(), request.displayName(), request.role(), request.password()
        );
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
                Map.of("username", created.username(), "role", created.role())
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
        SecurityAdminService.UserAccountView updated = adminService.updateUser(
                username, request.displayName(), request.role()
        );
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
                Map.of("role", updated.role(), "displayName", updated.displayName())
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
        long tokenVersion = adminService.resetUserPassword(username, request.newPassword());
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
                Map.of("tokenVersion", tokenVersion)
        );
        return Map.of("updated", true, "tokenVersion", tokenVersion);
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

    private static AuthContext.Principal requireMyAgentPrincipal() {
        AuthContext.Principal principal = AuthContext.current();
        if (principal == null || principal.isAgent()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅允许人工 ADMIN 或 PLANNER 管理个人 AI Agent 凭证");
        }
        String role = principal.role();
        if (!AuthContext.ROLE_ADMIN.equals(role) && !AuthContext.ROLE_PLANNER.equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅允许 ADMIN 或 PLANNER 管理个人 AI Agent 凭证");
        }
        if (principal.username() == null || principal.username().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无法识别当前操作账号");
        }
        return principal;
    }
}
