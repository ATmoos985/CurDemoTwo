package com.example.cutdemotwo.config;

import com.example.cutdemotwo.config.SecurityCredentialStore.AgentRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshTokenRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantInviteRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.UserRecord;

import java.util.List;
import java.util.Objects;

/**
 * {@code config} 层安全存储共用领域校验与不可变记录状态迁移规则（供 InMemory / File / JDBC 三存储复用）。
 */
final class SecurityStoreRules {
    private SecurityStoreRules() {}

    static UserRecord nextGovernanceUser(
            UserRecord existing,
            String displayName,
            String role,
            List<String> roles,
            List<String> customPermissions,
            String department,
            String phone,
            long updatedAt,
            long activeAdmins
    ) {
        List<String> nextRoles = AuthContext.normalizeRoles(role, roles);
        if (existing.superAdmin()) {
            if (!AuthContext.ROLE_ADMIN.equals(role) || !nextRoles.contains(AuthContext.ROLE_ADMIN)) {
                throw new IllegalStateException("不能降级超级管理员账号（不能降级最后一个活跃管理员账号）");
            }
            return new UserRecord(
                    existing.username(), displayName, AuthContext.ROLE_ADMIN, existing.passwordHash(), true,
                    existing.tokenVersion(), existing.createdAt(), updatedAt, existing.lastLoginAt(),
                    existing.passwordUpdatedAt(), true, List.of(AuthContext.ROLE_ADMIN), null,
                    department, phone, existing.mustChangePassword()
            );
        }
        boolean nextHasAdmin = nextRoles.contains(AuthContext.ROLE_ADMIN)
                || (customPermissions != null && customPermissions.contains(AuthContext.PERM_ADMIN_SECURITY));
        if (existing.hasAdminPrivilege() && existing.enabled() && !nextHasAdmin && activeAdmins <= 1) {
            throw new IllegalStateException("不能降级最后一个活跃管理员账号");
        }
        List<String> sanitizedCustom = AuthContext.sanitizeCustomPermissions(customPermissions);
        boolean authorityChanged = !existing.role().equals(role)
                || !existing.roles().equals(nextRoles)
                || !Objects.equals(existing.customPermissions(), sanitizedCustom);
        long nextVer = authorityChanged ? existing.tokenVersion() + 1 : existing.tokenVersion();
        return new UserRecord(
                existing.username(), displayName, role, existing.passwordHash(), existing.enabled(), nextVer,
                existing.createdAt(), updatedAt, existing.lastLoginAt(), existing.passwordUpdatedAt(), false,
                nextRoles, sanitizedCustom, department, phone, existing.mustChangePassword()
        );
    }

    static long nextStatusTokenVersion(UserRecord existing, boolean enabled, long activeAdmins) {
        if (!enabled && existing.superAdmin()) {
            throw new IllegalStateException("不能禁用超级管理员账号（不能禁用最后一个活跃管理员账号）");
        }
        if (!enabled && existing.hasAdminPrivilege() && existing.enabled() && activeAdmins <= 1) {
            throw new IllegalStateException("不能禁用最后一个活跃管理员账号");
        }
        return existing.enabled() != enabled ? existing.tokenVersion() + 1 : existing.tokenVersion();
    }

    static void validateDeleteUser(UserRecord existing, long activeAdmins) {
        if (existing.superAdmin()) {
            throw new IllegalStateException("不能删除超级管理员账号");
        }
        if (existing.hasAdminPrivilege() && existing.enabled() && activeAdmins <= 1) {
            throw new IllegalStateException("不能删除最后一个活跃管理员账号");
        }
    }

    static void validateInviteUsable(TenantInviteRecord existing, long nowEpochMs) {
        if (existing == null) {
            throw new IllegalArgumentException("邀请链接不存在或无效");
        }
        if (existing.usedBy() != null || existing.usedAt() != null) {
            throw new IllegalStateException("该邀请链接已被使用");
        }
        if (existing.expiresAt() <= nowEpochMs) {
            throw new IllegalStateException("该邀请链接已过期");
        }
    }

    static TenantRecord requireActiveTenant(TenantRecord tenant) {
        if (tenant == null) {
            throw new IllegalStateException("目标工作区不存在");
        }
        if (!"ACTIVE".equalsIgnoreCase(tenant.status())) {
            throw new IllegalStateException("目标工作区未启用");
        }
        return tenant;
    }

    static AgentRecord revokeAgent(AgentRecord existing, long revokedAt) {
        long effectiveRevoked = existing.revokedAt() != null ? existing.revokedAt() : revokedAt;
        return new AgentRecord(
                existing.agentId(), existing.name(), existing.ownerUsername(), existing.scopes(),
                false, existing.tokenVersion() + 1, existing.description(), existing.createdAt(),
                revokedAt, existing.expiresAt(), effectiveRevoked, existing.lastUsedAt(), existing.tenantId()
        );
    }

    static RefreshTokenRecord revokeRefreshToken(RefreshTokenRecord existing, long revokedAt, String replacedByHash) {
        return new RefreshTokenRecord(
                existing.tokenHash(), existing.jti(), existing.username(), existing.tenantId(),
                existing.tokenVersion(), existing.issuedAt(), existing.expiresAt(), revokedAt, replacedByHash
        );
    }

    static TenantInviteRecord markInviteConsumed(TenantInviteRecord existing, String usedBy, long nowEpochMs) {
        return new TenantInviteRecord(
                existing.inviteCode(), existing.tenantId(), existing.role(), existing.invitedBy(),
                existing.emailHint(), existing.expiresAt(), usedBy, nowEpochMs, existing.createdAt()
        );
    }
}
