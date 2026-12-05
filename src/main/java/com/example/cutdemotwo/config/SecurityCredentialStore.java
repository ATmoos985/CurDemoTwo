package com.example.cutdemotwo.config;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 用户凭据、令牌吊销与 AI Agent 凭证的统一持久化抽象（支持 MySQL/H2 JDBC、File JSON 与内存三种后端）。
 */
public interface SecurityCredentialStore {

    record UserRecord(
            String username,
            String displayName,
            String role,
            String passwordHash,
            boolean enabled,
            long tokenVersion,
            long createdAt,
            long updatedAt,
            Long lastLoginAt,
            Long passwordUpdatedAt,
            boolean superAdmin,
            List<String> roles,
            List<String> customPermissions,
            String department,
            String phone,
            boolean mustChangePassword
    ) {
        public UserRecord(
                String username,
                String displayName,
                String role,
                String passwordHash,
                boolean enabled,
                long tokenVersion,
                long createdAt,
                long updatedAt,
                Long lastLoginAt,
                Long passwordUpdatedAt
        ) {
            this(
                    username,
                    displayName,
                    role,
                    passwordHash,
                    enabled,
                    tokenVersion,
                    createdAt,
                    updatedAt,
                    lastLoginAt,
                    passwordUpdatedAt,
                    "admin".equals(username),
                    AuthContext.normalizeRoles(role, null),
                    null,
                    null,
                    null,
                    false
            );
        }

        public UserRecord {
            roles = AuthContext.normalizeRoles(role, roles);
            if (customPermissions != null) {
                customPermissions = List.copyOf(customPermissions);
            }
            if (department != null && department.isBlank()) {
                department = null;
            }
            if (phone != null && phone.isBlank()) {
                phone = null;
            }
        }

        public boolean hasAdminPrivilege() {
            if (superAdmin) {
                return true;
            }
            if (AuthContext.ROLE_ADMIN.equals(role) || roles.contains(AuthContext.ROLE_ADMIN)) {
                return true;
            }
            return customPermissions != null && customPermissions.contains(AuthContext.PERM_ADMIN_SECURITY);
        }

        public List<String> effectivePermissions() {
            return AuthContext.resolveEffectivePermissions(superAdmin, roles, customPermissions);
        }
    }

    record TokenRevocationRecord(
            String jti,
            String actorType,
            String subjectId,
            String reason,
            long revokedAt,
            long expiresAt
    ) {}

    record AgentRecord(
            String agentId,
            String name,
            String ownerUsername,
            List<String> scopes,
            boolean enabled,
            long tokenVersion,
            String description,
            long createdAt,
            long updatedAt,
            Long expiresAt,
            Long revokedAt,
            Long lastUsedAt,
            String tenantId
    ) {
        public AgentRecord(
                String agentId,
                String name,
                String ownerUsername,
                List<String> scopes,
                boolean enabled,
                long tokenVersion,
                String description,
                long createdAt,
                long updatedAt,
                Long expiresAt,
                Long revokedAt,
                Long lastUsedAt
        ) {
            this(
                    agentId, name, ownerUsername, scopes, enabled, tokenVersion, description,
                    createdAt, updatedAt, expiresAt, revokedAt, lastUsedAt, AuthContext.DEFAULT_TENANT_ID
            );
        }

        public AgentRecord {
            scopes = scopes == null ? List.of() : List.copyOf(scopes);
            tenantId = AuthContext.normalizeTenantId(tenantId);
        }
    }

    record TenantRecord(
            String id,
            String name,
            String industryPackId,
            String planTier,
            String status,
            long createdAt,
            long updatedAt
    ) {
        public TenantRecord {
            id = AuthContext.normalizeTenantId(id);
            planTier = (planTier == null || planTier.isBlank()) ? "FREE" : planTier.trim().toUpperCase(Locale.ROOT);
            status = (status == null || status.isBlank()) ? "ACTIVE" : status.trim().toUpperCase(Locale.ROOT);
            if (industryPackId != null && industryPackId.isBlank()) {
                industryPackId = null;
            }
        }
    }

    record TenantMembershipRecord(
            String tenantId,
            String username,
            String role,
            List<String> roles,
            List<String> customPermissions,
            long joinedAt
    ) {
        public TenantMembershipRecord {
            tenantId = AuthContext.normalizeTenantId(tenantId);
            roles = AuthContext.normalizeRoles(role, roles);
            if (customPermissions != null) {
                customPermissions = List.copyOf(customPermissions);
            }
        }

        public List<String> effectivePermissions(boolean superAdmin) {
            return AuthContext.resolveEffectivePermissions(superAdmin, roles, customPermissions);
        }
    }

    record TenantInviteRecord(
            String inviteCode,
            String tenantId,
            String role,
            String invitedBy,
            String emailHint,
            long expiresAt,
            String usedBy,
            Long usedAt,
            long createdAt
    ) {
        public TenantInviteRecord {
            tenantId = AuthContext.normalizeTenantId(tenantId);
            if (emailHint != null && emailHint.isBlank()) {
                emailHint = null;
            }
            if (usedBy != null && usedBy.isBlank()) {
                usedBy = null;
            }
        }

        public boolean isUsableAt(long nowEpochMs) {
            return usedBy == null && usedAt == null && expiresAt > nowEpochMs;
        }
    }

    record RefreshTokenRecord(
            String tokenHash,
            String jti,
            String username,
            String tenantId,
            long tokenVersion,
            long issuedAt,
            long expiresAt,
            Long revokedAt,
            String replacedByHash
    ) {
        public RefreshTokenRecord {
            tenantId = AuthContext.normalizeTenantId(tenantId);
            if (replacedByHash != null && replacedByHash.isBlank()) {
                replacedByHash = null;
            }
        }

        public boolean isRevoked() {
            return revokedAt != null;
        }
    }

    enum RefreshRotationStatus {
        ROTATED,
        NOT_FOUND,
        EXPIRED,
        REPLAY_REVOKED
    }

    record RefreshRotationOutcome(
            RefreshRotationStatus status,
            RefreshTokenRecord previousToken,
            RefreshTokenRecord replacementToken
    ) {}

    record TenantRegistrationResult(
            UserRecord user,
            TenantRecord tenant,
            TenantMembershipRecord membership
    ) {}

    record TenantInviteAcceptanceResult(
            TenantInviteRecord invite,
            TenantRecord tenant,
            UserRecord user,
            TenantMembershipRecord membership
    ) {}

    long countUsers();

    Optional<UserRecord> findUser(String username);

    List<UserRecord> listUsers();

    void createUserIfAbsent(UserRecord user);

    UserRecord createUser(UserRecord user);

    default UserRecord updateUserProfile(String username, String displayName, String role, long updatedAt) {
        UserRecord existing = findUser(username).orElse(null);
        List<String> custom = existing == null ? null : existing.customPermissions();
        String dept = existing == null ? null : existing.department();
        String phone = existing == null ? null : existing.phone();
        return updateUserGovernance(
                username,
                displayName,
                role,
                AuthContext.normalizeRoles(role, null),
                custom,
                dept,
                phone,
                updatedAt
        );
    }

    UserRecord updateUserGovernance(
            String username,
            String displayName,
            String role,
            List<String> roles,
            List<String> customPermissions,
            String department,
            String phone,
            long updatedAt
    );

    UserRecord updateUserStatus(String username, boolean enabled, long updatedAt);

    default UserRecord updatePassword(String username, String newPasswordHash, long updatedAt) {
        return updatePassword(username, newPasswordHash, false, updatedAt);
    }

    UserRecord updatePassword(String username, String newPasswordHash, boolean mustChangePassword, long updatedAt);

    UserRecord bumpTokenVersion(String username, long updatedAt);

    void deleteUser(String username);

    void ensureSuperAdminFlag(String username, long updatedAt);

    void touchUserLastLogin(String username, long loginAt);

    void revokeToken(TokenRevocationRecord revocation);

    boolean isTokenRevoked(String jti);

    int purgeExpiredRevocations(long nowEpochMs);

    Optional<AgentRecord> findAgent(String agentId);

    List<AgentRecord> listAgents();

    default List<AgentRecord> listAgentsByTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return List.of();
        }
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        return listAgents().stream()
                .filter(a -> cleanTenant.equals(AuthContext.normalizeTenantId(a.tenantId())))
                .toList();
    }

    AgentRecord createAgent(AgentRecord agent);

    AgentRecord revokeAgent(String agentId, long revokedAt);

    void touchAgentLastUsed(String agentId, long usedAt);

    Optional<TenantRecord> findTenant(String tenantId);

    List<TenantRecord> listTenants();

    TenantRecord createTenant(TenantRecord tenant);

    void createTenantIfAbsent(TenantRecord tenant);

    Optional<TenantMembershipRecord> findTenantMembership(String tenantId, String username);

    List<TenantMembershipRecord> listUserMemberships(String username);

    List<TenantMembershipRecord> listTenantMemberships(String tenantId);

    TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord membership);

    void ensureTenantMembership(TenantMembershipRecord membership);

    TenantInviteRecord createTenantInvite(TenantInviteRecord invite);

    Optional<TenantInviteRecord> findTenantInvite(String inviteCode);

    List<TenantInviteRecord> listTenantInvites(String tenantId);

    TenantInviteRecord consumeTenantInvite(String inviteCode, String usedBy, long nowEpochMs);

    TenantRegistrationResult registerTenantAndOwner(
            UserRecord user,
            TenantRecord tenant,
            TenantMembershipRecord membership
    );

    TenantInviteAcceptanceResult acceptTenantInviteForExistingUser(
            String inviteCode,
            String username,
            long nowEpochMs
    );

    TenantInviteAcceptanceResult acceptTenantInviteForNewUser(
            String inviteCode,
            String username,
            String displayName,
            String passwordHash,
            long nowEpochMs
    );

    TenantRecord createTenantWithMembership(TenantRecord tenant, TenantMembershipRecord membership);

    UserRecord createUserWithMembership(UserRecord user, TenantMembershipRecord membership);

    RefreshTokenRecord createRefreshToken(RefreshTokenRecord token);

    Optional<RefreshTokenRecord> findRefreshToken(String tokenHash);

    RefreshRotationOutcome rotateRefreshToken(String oldTokenHash, RefreshTokenRecord replacement, long nowEpochMs);

    int revokeRefreshToken(String tokenHash, long revokedAt);

    int revokeAllRefreshTokensForUser(String username, long revokedAt);

    int purgeExpiredRefreshTokens(long nowEpochMs);
}
