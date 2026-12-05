package com.example.cutdemotwo.config;

import java.util.List;

/**
 * 多租户工作区、邀请与刷新令牌的对外视图契约模型。
 */
public final class TenantAuthModels {
    private TenantAuthModels() {}

    public record TenantCurrentView(
            String id,
            String name,
            String role,
            String industryPackId,
            String planTier,
            int memberCount
    ) {}

    public record TenantMemberView(
            String tenantId,
            String username,
            String displayName,
            String role,
            List<String> roles,
            boolean enabled,
            String department,
            long joinedAt
    ) {}

    public record TenantInviteCreated(
            String inviteCode,
            String tenantId,
            String role,
            String expiresAt,
            String invitePath
    ) {}

    public record TenantInvitePreview(
            String inviteCode,
            String tenantId,
            String tenantName,
            String role,
            String expiresAt,
            boolean valid
    ) {}

    public record CreateTenantResult(AuthService.TenantSummary tenant, AuthService.LoginResult login) {}

    public record IssuedRefreshToken(String rawToken, String tokenHash, String expiresAt, long maxAgeSeconds) {}
}
