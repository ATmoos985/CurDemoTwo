package com.example.cutdemotwo.config;

import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshRotationOutcome;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshRotationStatus;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshTokenRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantInviteRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantMembershipRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantRecord;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * JDBC 模式租户、成员关系、邀请码与刷新令牌的持久化辅助类（MySQL 8.4 与 H2 MySQL 模式双兼容）。
 */
final class JdbcTenantCredentialSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    JdbcTenantCredentialSupport(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    Optional<TenantRecord> findTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return Optional.empty();
        String id = AuthContext.normalizeTenantId(tenantId);
        List<TenantRecord> rows = jdbc.query(
                "SELECT id, name, industry_pack_id, plan_tier, status, created_at, updated_at FROM saas_tenant WHERE id = ?",
                (rs, idx) -> mapTenant(rs),
                id
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    List<TenantRecord> listTenants() {
        return jdbc.query(
                "SELECT id, name, industry_pack_id, plan_tier, status, created_at, updated_at FROM saas_tenant ORDER BY created_at ASC, id ASC",
                (rs, idx) -> mapTenant(rs)
        );
    }

    TenantRecord createTenant(TenantRecord tenant) {
        return transaction.execute(status -> createTenantInTx(tenant));
    }

    TenantRecord createTenantInTx(TenantRecord tenant) {
        if (findTenant(tenant.id()).isPresent()) {
            throw new IllegalStateException("租户工作区标识已存在：" + tenant.id());
        }
        try {
            insertTenant(tenant);
        } catch (DuplicateKeyException duplicate) {
            throw new IllegalStateException("租户工作区标识已存在：" + tenant.id(), duplicate);
        }
        return findTenant(tenant.id()).orElse(tenant);
    }

    void createTenantIfAbsent(TenantRecord tenant) {
        transaction.executeWithoutResult(status -> {
            if (findTenant(tenant.id()).isPresent()) {
                return;
            }
            try {
                insertTenant(tenant);
            } catch (DuplicateKeyException ignored) {
                // 并发首启时允许其余节点幂等跳过
            }
        });
    }

    Optional<TenantMembershipRecord> findTenantMembership(String tenantId, String username) {
        if (tenantId == null || username == null || username.isBlank()) return Optional.empty();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        List<TenantMembershipRecord> rows = jdbc.query(
                "SELECT tenant_id, username, role, roles_json, permissions_json, joined_at "
                        + "FROM saas_tenant_membership WHERE tenant_id = ? AND username = ?",
                (rs, idx) -> mapMembership(rs),
                cleanTenant,
                username.trim()
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    List<TenantMembershipRecord> listUserMemberships(String username) {
        if (username == null || username.isBlank()) return List.of();
        return jdbc.query(
                "SELECT tenant_id, username, role, roles_json, permissions_json, joined_at "
                        + "FROM saas_tenant_membership WHERE username = ? ORDER BY joined_at ASC, tenant_id ASC",
                (rs, idx) -> mapMembership(rs),
                username.trim()
        );
    }

    List<TenantMembershipRecord> listTenantMemberships(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return List.of();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        return jdbc.query(
                "SELECT tenant_id, username, role, roles_json, permissions_json, joined_at "
                        + "FROM saas_tenant_membership WHERE tenant_id = ? ORDER BY joined_at ASC, username ASC",
                (rs, idx) -> mapMembership(rs),
                cleanTenant
        );
    }

    TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord membership) {
        return transaction.execute(status -> upsertMembershipInTx(membership));
    }

    TenantMembershipRecord upsertMembershipInTx(TenantMembershipRecord membership) {
        Optional<TenantMembershipRecord> existing = findTenantMembershipForUpdate(membership.tenantId(), membership.username());
        if (existing.isEmpty()) {
            insertMembership(membership);
        } else {
            jdbc.update(
                    "UPDATE saas_tenant_membership SET role = ?, roles_json = ?, permissions_json = ? "
                            + "WHERE tenant_id = ? AND username = ?",
                    membership.role(),
                    writeJsonList(membership.roles()),
                    membership.customPermissions() == null ? null : writeJsonList(membership.customPermissions()),
                    membership.tenantId(),
                    membership.username()
            );
        }
        return findTenantMembership(membership.tenantId(), membership.username()).orElse(membership);
    }

    Optional<TenantMembershipRecord> findTenantMembershipForUpdate(String tenantId, String username) {
        if (tenantId == null || username == null || username.isBlank()) return Optional.empty();
        List<TenantMembershipRecord> rows = jdbc.query(
                "SELECT tenant_id, username, role, roles_json, permissions_json, joined_at "
                        + "FROM saas_tenant_membership WHERE tenant_id = ? AND username = ? FOR UPDATE",
                (rs, idx) -> mapMembership(rs),
                AuthContext.normalizeTenantId(tenantId),
                username.trim()
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    void ensureTenantMembership(TenantMembershipRecord membership) {
        transaction.executeWithoutResult(status -> ensureMembershipInTx(membership));
    }

    void ensureMembershipInTx(TenantMembershipRecord membership) {
        if (findTenantMembership(membership.tenantId(), membership.username()).isPresent()) {
            return;
        }
        try {
            insertMembership(membership);
        } catch (DuplicateKeyException ignored) {
            // 幂等忽略并发写入
        }
    }

    TenantInviteRecord createTenantInvite(TenantInviteRecord invite) {
        return transaction.execute(status -> {
            try {
                jdbc.update(
                        "INSERT INTO saas_tenant_invite(invite_code, tenant_id, role, invited_by, email_hint, expires_at, used_by, used_at, created_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        invite.inviteCode(),
                        invite.tenantId(),
                        invite.role(),
                        invite.invitedBy(),
                        invite.emailHint(),
                        invite.expiresAt(),
                        invite.usedBy(),
                        invite.usedAt(),
                        invite.createdAt()
                );
            } catch (DuplicateKeyException duplicate) {
                throw new IllegalStateException("邀请码已存在：" + invite.inviteCode(), duplicate);
            }
            return invite;
        });
    }

    Optional<TenantInviteRecord> findTenantInvite(String inviteCode) {
        if (inviteCode == null || inviteCode.isBlank()) return Optional.empty();
        List<TenantInviteRecord> rows = jdbc.query(
                "SELECT invite_code, tenant_id, role, invited_by, email_hint, expires_at, used_by, used_at, created_at "
                        + "FROM saas_tenant_invite WHERE invite_code = ?",
                (rs, idx) -> mapInvite(rs),
                inviteCode.trim()
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    List<TenantInviteRecord> listTenantInvites(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return List.of();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        return jdbc.query(
                "SELECT invite_code, tenant_id, role, invited_by, email_hint, expires_at, used_by, used_at, created_at "
                        + "FROM saas_tenant_invite WHERE tenant_id = ? ORDER BY created_at DESC, invite_code ASC",
                (rs, idx) -> mapInvite(rs),
                cleanTenant
        );
    }

    TenantInviteRecord consumeTenantInvite(String inviteCode, String usedBy, long nowEpochMs) {
        return transaction.execute(status -> {
            TenantInviteRecord existing = lockAndValidateInviteInTx(inviteCode, nowEpochMs);
            return markInviteConsumedInTx(existing, usedBy, nowEpochMs);
        });
    }

    TenantInviteRecord lockAndValidateInviteInTx(String inviteCode, long nowEpochMs) {
        if (inviteCode == null || inviteCode.isBlank()) {
            throw new IllegalArgumentException("邀请码不能为空");
        }
        String code = inviteCode.trim();
        List<TenantInviteRecord> rows = jdbc.query(
                "SELECT invite_code, tenant_id, role, invited_by, email_hint, expires_at, used_by, used_at, created_at "
                        + "FROM saas_tenant_invite WHERE invite_code = ? FOR UPDATE",
                (rs, idx) -> mapInvite(rs),
                code
        );
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("邀请链接不存在或无效");
        }
        TenantInviteRecord existing = rows.get(0);
        if (existing.usedBy() != null || existing.usedAt() != null) {
            throw new IllegalStateException("该邀请链接已被使用");
        }
        if (existing.expiresAt() <= nowEpochMs) {
            throw new IllegalStateException("该邀请链接已过期");
        }
        return existing;
    }

    TenantRecord requireActiveTenantInTx(String tenantId) {
        TenantRecord tenant = findTenant(tenantId)
                .orElseThrow(() -> new IllegalStateException("目标工作区不存在"));
        if (!"ACTIVE".equalsIgnoreCase(tenant.status())) {
            throw new IllegalStateException("目标工作区未启用");
        }
        return tenant;
    }

    TenantInviteRecord markInviteConsumedInTx(TenantInviteRecord existing, String usedBy, long nowEpochMs) {
        int updated = jdbc.update(
                "UPDATE saas_tenant_invite SET used_by = ?, used_at = ? WHERE invite_code = ? AND used_by IS NULL AND used_at IS NULL",
                usedBy,
                nowEpochMs,
                existing.inviteCode()
        );
        if (updated == 0) {
            throw new IllegalStateException("该邀请链接已被使用");
        }
        return new TenantInviteRecord(
                existing.inviteCode(),
                existing.tenantId(),
                existing.role(),
                existing.invitedBy(),
                existing.emailHint(),
                existing.expiresAt(),
                usedBy,
                nowEpochMs,
                existing.createdAt()
        );
    }

    RefreshTokenRecord createRefreshToken(RefreshTokenRecord token) {
        jdbc.update(
                "INSERT INTO sys_refresh_token(token_hash, jti, username, tenant_id, token_version, issued_at, expires_at, revoked_at, replaced_by_hash) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                token.tokenHash(),
                token.jti(),
                token.username(),
                token.tenantId(),
                token.tokenVersion(),
                token.issuedAt(),
                token.expiresAt(),
                token.revokedAt(),
                token.replacedByHash()
        );
        return token;
    }

    Optional<RefreshTokenRecord> findRefreshToken(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) return Optional.empty();
        List<RefreshTokenRecord> rows = jdbc.query(
                "SELECT token_hash, jti, username, tenant_id, token_version, issued_at, expires_at, revoked_at, replaced_by_hash "
                        + "FROM sys_refresh_token WHERE token_hash = ?",
                (rs, idx) -> mapRefreshToken(rs),
                tokenHash
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    RefreshRotationOutcome rotateRefreshToken(String oldTokenHash, RefreshTokenRecord replacement, long nowEpochMs) {
        if (oldTokenHash == null || oldTokenHash.isBlank()) {
            return new RefreshRotationOutcome(RefreshRotationStatus.NOT_FOUND, null, null);
        }
        return transaction.execute(status -> {
            List<RefreshTokenRecord> rows = jdbc.query(
                    "SELECT token_hash, jti, username, tenant_id, token_version, issued_at, expires_at, revoked_at, replaced_by_hash "
                            + "FROM sys_refresh_token WHERE token_hash = ? FOR UPDATE",
                    (rs, idx) -> mapRefreshToken(rs),
                    oldTokenHash
            );
            if (rows.isEmpty()) {
                return new RefreshRotationOutcome(RefreshRotationStatus.NOT_FOUND, null, null);
            }
            RefreshTokenRecord existing = rows.get(0);
            if (existing.isRevoked()) {
                jdbc.update(
                        "UPDATE sys_refresh_token SET revoked_at = ? WHERE username = ? AND revoked_at IS NULL",
                        nowEpochMs,
                        existing.username()
                );
                return new RefreshRotationOutcome(RefreshRotationStatus.REPLAY_REVOKED, existing, null);
            }
            if (existing.expiresAt() <= nowEpochMs) {
                return new RefreshRotationOutcome(RefreshRotationStatus.EXPIRED, existing, null);
            }
            jdbc.update(
                    "UPDATE sys_refresh_token SET revoked_at = ?, replaced_by_hash = ? WHERE token_hash = ? AND revoked_at IS NULL",
                    nowEpochMs,
                    replacement.tokenHash(),
                    oldTokenHash
            );
            createRefreshToken(replacement);
            RefreshTokenRecord revokedOld = new RefreshTokenRecord(
                    existing.tokenHash(),
                    existing.jti(),
                    existing.username(),
                    existing.tenantId(),
                    existing.tokenVersion(),
                    existing.issuedAt(),
                    existing.expiresAt(),
                    nowEpochMs,
                    replacement.tokenHash()
            );
            return new RefreshRotationOutcome(RefreshRotationStatus.ROTATED, revokedOld, replacement);
        });
    }

    int revokeRefreshToken(String tokenHash, long revokedAt) {
        if (tokenHash == null || tokenHash.isBlank()) return 0;
        return jdbc.update(
                "UPDATE sys_refresh_token SET revoked_at = ? WHERE token_hash = ? AND revoked_at IS NULL",
                revokedAt,
                tokenHash
        );
    }

    int revokeAllRefreshTokensForUser(String username, long revokedAt) {
        if (username == null || username.isBlank()) return 0;
        return jdbc.update(
                "UPDATE sys_refresh_token SET revoked_at = ? WHERE username = ? AND revoked_at IS NULL",
                revokedAt,
                username.trim()
        );
    }

    int purgeExpiredRefreshTokens(long nowEpochMs) {
        return jdbc.update("DELETE FROM sys_refresh_token WHERE expires_at <= ?", nowEpochMs);
    }

    void deleteUserArtifacts(String username) {
        if (username == null || username.isBlank()) return;
        String clean = username.trim();
        jdbc.update("DELETE FROM saas_tenant_membership WHERE username = ?", clean);
        jdbc.update("DELETE FROM sys_refresh_token WHERE username = ?", clean);
    }

    private void insertTenant(TenantRecord tenant) {
        jdbc.update(
                "INSERT INTO saas_tenant(id, name, industry_pack_id, plan_tier, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                tenant.id(),
                tenant.name(),
                tenant.industryPackId(),
                tenant.planTier(),
                tenant.status(),
                tenant.createdAt(),
                tenant.updatedAt()
        );
    }

    private void insertMembership(TenantMembershipRecord membership) {
        jdbc.update(
                "INSERT INTO saas_tenant_membership(tenant_id, username, role, roles_json, permissions_json, joined_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                membership.tenantId(),
                membership.username(),
                membership.role(),
                writeJsonList(membership.roles()),
                membership.customPermissions() == null ? null : writeJsonList(membership.customPermissions()),
                membership.joinedAt()
        );
    }

    private static TenantRecord mapTenant(ResultSet rs) throws SQLException {
        return new TenantRecord(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("industry_pack_id"),
                rs.getString("plan_tier"),
                rs.getString("status"),
                rs.getLong("created_at"),
                rs.getLong("updated_at")
        );
    }

    private static TenantMembershipRecord mapMembership(ResultSet rs) throws SQLException {
        String primaryRole = rs.getString("role");
        List<String> roles = readJsonList(rs.getString("roles_json"));
        List<String> customPerms = readNullableJsonList(rs.getString("permissions_json"));
        return new TenantMembershipRecord(
                rs.getString("tenant_id"),
                rs.getString("username"),
                primaryRole,
                AuthContext.normalizeRoles(primaryRole, roles),
                customPerms,
                rs.getLong("joined_at")
        );
    }

    private static TenantInviteRecord mapInvite(ResultSet rs) throws SQLException {
        return new TenantInviteRecord(
                rs.getString("invite_code"),
                rs.getString("tenant_id"),
                rs.getString("role"),
                rs.getString("invited_by"),
                rs.getString("email_hint"),
                rs.getLong("expires_at"),
                rs.getString("used_by"),
                rs.getObject("used_at") == null ? null : rs.getLong("used_at"),
                rs.getLong("created_at")
        );
    }

    private static RefreshTokenRecord mapRefreshToken(ResultSet rs) throws SQLException {
        return new RefreshTokenRecord(
                rs.getString("token_hash"),
                rs.getString("jti"),
                rs.getString("username"),
                rs.getString("tenant_id"),
                rs.getLong("token_version"),
                rs.getLong("issued_at"),
                rs.getLong("expires_at"),
                rs.getObject("revoked_at") == null ? null : rs.getLong("revoked_at"),
                rs.getString("replaced_by_hash")
        );
    }

    private static String writeJsonList(List<String> values) {
        return JSON.writeValueAsString(values == null ? List.of() : values);
    }

    private static List<String> readJsonList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parsed = JSON.readValue(raw, String[].class);
        return parsed == null ? List.of() : Arrays.asList(parsed);
    }

    private static List<String> readNullableJsonList(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parsed = JSON.readValue(raw, String[].class);
        return parsed == null ? List.of() : Arrays.asList(parsed);
    }
}
