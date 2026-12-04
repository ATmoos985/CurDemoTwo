package com.example.cutdemotwo.config;

import java.util.List;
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
            Long lastUsedAt
    ) {
        public AgentRecord {
            scopes = scopes == null ? List.of() : List.copyOf(scopes);
        }
    }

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

    AgentRecord createAgent(AgentRecord agent);

    AgentRecord revokeAgent(String agentId, long revokedAt);

    void touchAgentLastUsed(String agentId, long usedAt);
}
