package com.example.cutdemotwo.config;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * JDBC 模式安全凭据存储（MySQL 8.4 与 H2 MySQL 模式双兼容，读写 {@code sys_user}、{@code sys_token_revocation}、{@code sys_agent_credential}）。
 */
public final class JdbcSecurityCredentialStore implements SecurityCredentialStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String USER_COLUMNS =
            "username, display_name, role, password_hash, enabled, token_version, created_at, updated_at, "
                    + "last_login_at, password_updated_at, is_super_admin, roles_json, permissions_json, "
                    + "department, phone, must_change_password";
    private static final String AGENT_COLUMNS =
            "agent_id, name, owner_username, scopes_json, enabled, token_version, description, created_at, "
                    + "updated_at, expires_at, revoked_at, last_used_at, tenant_id";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final JdbcTenantCredentialSupport tenantSupport;

    public JdbcSecurityCredentialStore(DataSource source) {
        Objects.requireNonNull(source, "数据源不能为空");
        this.jdbc = new JdbcTemplate(source);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.transaction.setTimeout(5);
        this.tenantSupport = new JdbcTenantCredentialSupport(this.jdbc, this.transaction);
    }

    @Override
    public long countUsers() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user", Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public Optional<UserRecord> findUser(String username) {
        if (username == null) return Optional.empty();
        List<UserRecord> rows = jdbc.query(
                "SELECT " + USER_COLUMNS + " FROM sys_user WHERE username = ?",
                (rs, idx) -> mapUser(rs),
                username
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<UserRecord> listUsers() {
        return jdbc.query(
                "SELECT " + USER_COLUMNS + " FROM sys_user ORDER BY is_super_admin DESC, created_at ASC, username ASC",
                (rs, idx) -> mapUser(rs)
        );
    }

    @Override
    public void createUserIfAbsent(UserRecord user) {
        transaction.executeWithoutResult(status -> {
            if (findUser(user.username()).isPresent()) {
                return;
            }
            try {
                insertUser(user);
            } catch (DuplicateKeyException ignored) {
                // 多实例并发首启时允许其余节点跳过
            }
        });
    }

    @Override
    public UserRecord createUser(UserRecord user) {
        return transaction.execute(status -> {
            if (findUser(user.username()).isPresent()) {
                throw new IllegalStateException("用户名已存在：" + user.username());
            }
            try {
                insertUser(user);
            } catch (DuplicateKeyException duplicate) {
                throw new IllegalStateException("用户名已存在：" + user.username(), duplicate);
            }
            return findUser(user.username()).orElse(user);
        });
    }

    @Override
    public UserRecord updateUserGovernance(
            String username,
            String displayName,
            String role,
            List<String> roles,
            List<String> customPermissions,
            String department,
            String phone,
            long updatedAt
    ) {
        return transaction.execute(status -> {
            long activeAdmins = lockAndCountActiveAdmins();
            UserRecord existing = findUserForUpdate(username)
                    .orElseThrow(() -> new IllegalArgumentException("用户不存在：" + username));
            List<String> nextRoles = AuthContext.normalizeRoles(role, roles);
            if (existing.superAdmin()) {
                if (!AuthContext.ROLE_ADMIN.equals(role) || !nextRoles.contains(AuthContext.ROLE_ADMIN)) {
                    throw new IllegalStateException("不能降级超级管理员账号（不能降级最后一个活跃管理员账号）");
                }
                jdbc.update(
                        "UPDATE sys_user SET display_name = ?, role = ?, roles_json = ?, permissions_json = NULL, "
                                + "department = ?, phone = ?, updated_at = ? WHERE username = ?",
                        displayName,
                        AuthContext.ROLE_ADMIN,
                        writeJsonList(List.of(AuthContext.ROLE_ADMIN)),
                        blankToNull(department),
                        blankToNull(phone),
                        updatedAt,
                        username
                );
                return findUser(username).orElseThrow();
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
            jdbc.update(
                    "UPDATE sys_user SET display_name = ?, role = ?, roles_json = ?, permissions_json = ?, "
                            + "department = ?, phone = ?, token_version = ?, updated_at = ? WHERE username = ?",
                    displayName,
                    role,
                    writeJsonList(nextRoles),
                    sanitizedCustom == null ? null : writeJsonList(sanitizedCustom),
                    blankToNull(department),
                    blankToNull(phone),
                    nextVer,
                    updatedAt,
                    username
            );
            return findUser(username).orElseThrow();
        });
    }

    @Override
    public UserRecord updateUserStatus(String username, boolean enabled, long updatedAt) {
        return transaction.execute(status -> {
            long activeAdmins = lockAndCountActiveAdmins();
            UserRecord existing = findUserForUpdate(username)
                    .orElseThrow(() -> new IllegalArgumentException("用户不存在：" + username));
            if (!enabled && existing.superAdmin()) {
                throw new IllegalStateException("不能禁用超级管理员账号（不能禁用最后一个活跃管理员账号）");
            }
            if (!enabled && existing.hasAdminPrivilege() && existing.enabled() && activeAdmins <= 1) {
                throw new IllegalStateException("不能禁用最后一个活跃管理员账号");
            }
            long nextVer = existing.enabled() != enabled ? existing.tokenVersion() + 1 : existing.tokenVersion();
            jdbc.update(
                    "UPDATE sys_user SET enabled = ?, token_version = ?, updated_at = ? WHERE username = ?",
                    enabled, nextVer, updatedAt, username
            );
            return findUser(username).orElseThrow();
        });
    }

    @Override
    public UserRecord updatePassword(String username, String newPasswordHash, boolean mustChangePassword, long updatedAt) {
        return transaction.execute(status -> {
            UserRecord existing = findUserForUpdate(username)
                    .orElseThrow(() -> new IllegalArgumentException("用户不存在：" + username));
            long nextVer = existing.tokenVersion() + 1;
            jdbc.update(
                    "UPDATE sys_user SET password_hash = ?, must_change_password = ?, token_version = ?, updated_at = ?, password_updated_at = ? WHERE username = ?",
                    newPasswordHash, mustChangePassword, nextVer, updatedAt, updatedAt, username
            );
            return findUser(username).orElseThrow();
        });
    }

    @Override
    public UserRecord bumpTokenVersion(String username, long updatedAt) {
        return transaction.execute(status -> {
            UserRecord existing = findUserForUpdate(username)
                    .orElseThrow(() -> new IllegalArgumentException("用户不存在：" + username));
            jdbc.update(
                    "UPDATE sys_user SET token_version = ?, updated_at = ? WHERE username = ?",
                    existing.tokenVersion() + 1, updatedAt, username
            );
            return findUser(username).orElseThrow();
        });
    }

    @Override
    public void deleteUser(String username) {
        transaction.executeWithoutResult(status -> {
            long activeAdmins = lockAndCountActiveAdmins();
            UserRecord existing = findUserForUpdate(username)
                    .orElseThrow(() -> new IllegalArgumentException("用户不存在：" + username));
            if (existing.superAdmin()) {
                throw new IllegalStateException("不能删除超级管理员账号");
            }
            if (existing.hasAdminPrivilege() && existing.enabled() && activeAdmins <= 1) {
                throw new IllegalStateException("不能删除最后一个活跃管理员账号");
            }
            jdbc.update("DELETE FROM sys_user WHERE username = ?", username);
            tenantSupport.deleteUserArtifacts(username);
        });
    }

    @Override
    public void ensureSuperAdminFlag(String username, long updatedAt) {
        transaction.executeWithoutResult(status -> {
            Optional<UserRecord> found = findUserForUpdate(username);
            if (found.isEmpty()) {
                return;
            }
            UserRecord existing = found.get();
            if (!existing.superAdmin() || !AuthContext.ROLE_ADMIN.equals(existing.role()) || !existing.enabled()) {
                jdbc.update(
                        "UPDATE sys_user SET is_super_admin = TRUE, role = ?, roles_json = ?, permissions_json = NULL, enabled = TRUE, updated_at = ? WHERE username = ?",
                        AuthContext.ROLE_ADMIN,
                        writeJsonList(List.of(AuthContext.ROLE_ADMIN)),
                        updatedAt,
                        username
                );
            }
        });
    }

    @Override
    public void touchUserLastLogin(String username, long loginAt) {
        jdbc.update("UPDATE sys_user SET last_login_at = ? WHERE username = ?", loginAt, username);
    }

    @Override
    public void revokeToken(TokenRevocationRecord revocation) {
        transaction.executeWithoutResult(status -> {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sys_token_revocation WHERE jti = ?",
                    Integer.class,
                    revocation.jti()
            );
            if (exists != null && exists > 0) {
                return;
            }
            try {
                jdbc.update(
                        "INSERT INTO sys_token_revocation(jti, actor_type, subject_id, reason, revoked_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
                        revocation.jti(),
                        revocation.actorType(),
                        revocation.subjectId(),
                        revocation.reason(),
                        revocation.revokedAt(),
                        revocation.expiresAt()
                );
            } catch (DuplicateKeyException ignored) {
                // 幂等忽略重复吊销
            }
        });
    }

    @Override
    public boolean isTokenRevoked(String jti) {
        if (jti == null || jti.isBlank()) return false;
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_token_revocation WHERE jti = ?",
                Integer.class,
                jti
        );
        return count != null && count > 0;
    }

    @Override
    public int purgeExpiredRevocations(long nowEpochMs) {
        return jdbc.update("DELETE FROM sys_token_revocation WHERE expires_at <= ?", nowEpochMs);
    }

    @Override
    public Optional<AgentRecord> findAgent(String agentId) {
        if (agentId == null) return Optional.empty();
        List<AgentRecord> rows = jdbc.query(
                "SELECT " + AGENT_COLUMNS + " FROM sys_agent_credential WHERE agent_id = ?",
                (rs, idx) -> mapAgent(rs),
                agentId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<AgentRecord> listAgents() {
        return jdbc.query(
                "SELECT " + AGENT_COLUMNS + " FROM sys_agent_credential ORDER BY created_at DESC, agent_id ASC",
                (rs, idx) -> mapAgent(rs)
        );
    }

    @Override
    public List<AgentRecord> listAgentsByTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return List.of();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        return jdbc.query(
                "SELECT " + AGENT_COLUMNS + " FROM sys_agent_credential WHERE tenant_id = ? ORDER BY created_at DESC, agent_id ASC",
                (rs, idx) -> mapAgent(rs),
                cleanTenant
        );
    }

    @Override
    public AgentRecord createAgent(AgentRecord agent) {
        return transaction.execute(status -> {
            if (findAgent(agent.agentId()).isPresent()) {
                throw new IllegalStateException("Agent ID 已存在：" + agent.agentId());
            }
            jdbc.update(
                    "INSERT INTO sys_agent_credential(" + AGENT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    agent.agentId(),
                    agent.name(),
                    agent.ownerUsername(),
                    JSON.writeValueAsString(agent.scopes()),
                    agent.enabled(),
                    agent.tokenVersion(),
                    agent.description(),
                    agent.createdAt(),
                    agent.updatedAt(),
                    agent.expiresAt(),
                    agent.revokedAt(),
                    agent.lastUsedAt(),
                    AuthContext.normalizeTenantId(agent.tenantId())
            );
            return agent;
        });
    }

    @Override
    public AgentRecord revokeAgent(String agentId, long revokedAt) {
        return transaction.execute(status -> {
            List<AgentRecord> rows = jdbc.query(
                    "SELECT " + AGENT_COLUMNS + " FROM sys_agent_credential WHERE agent_id = ? FOR UPDATE",
                    (rs, idx) -> mapAgent(rs),
                    agentId
            );
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("Agent 不存在：" + agentId);
            }
            AgentRecord existing = rows.get(0);
            long effectiveRevokedAt = existing.revokedAt() != null ? existing.revokedAt() : revokedAt;
            jdbc.update(
                    "UPDATE sys_agent_credential SET enabled = ?, token_version = ?, updated_at = ?, revoked_at = ? WHERE agent_id = ?",
                    false,
                    existing.tokenVersion() + 1,
                    revokedAt,
                    effectiveRevokedAt,
                    agentId
            );
            return findAgent(agentId).orElseThrow();
        });
    }

    @Override
    public void touchAgentLastUsed(String agentId, long usedAt) {
        jdbc.update("UPDATE sys_agent_credential SET last_used_at = ? WHERE agent_id = ?", usedAt, agentId);
    }

    @Override
    public Optional<TenantRecord> findTenant(String tenantId) {
        return tenantSupport.findTenant(tenantId);
    }

    @Override
    public List<TenantRecord> listTenants() {
        return tenantSupport.listTenants();
    }

    @Override
    public TenantRecord createTenant(TenantRecord tenant) {
        return tenantSupport.createTenant(tenant);
    }

    @Override
    public void createTenantIfAbsent(TenantRecord tenant) {
        tenantSupport.createTenantIfAbsent(tenant);
    }

    @Override
    public Optional<TenantMembershipRecord> findTenantMembership(String tenantId, String username) {
        return tenantSupport.findTenantMembership(tenantId, username);
    }

    @Override
    public List<TenantMembershipRecord> listUserMemberships(String username) {
        return tenantSupport.listUserMemberships(username);
    }

    @Override
    public List<TenantMembershipRecord> listTenantMemberships(String tenantId) {
        return tenantSupport.listTenantMemberships(tenantId);
    }

    @Override
    public TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord membership) {
        return tenantSupport.upsertTenantMembership(membership);
    }

    @Override
    public void ensureTenantMembership(TenantMembershipRecord membership) {
        tenantSupport.ensureTenantMembership(membership);
    }

    @Override
    public TenantInviteRecord createTenantInvite(TenantInviteRecord invite) {
        return tenantSupport.createTenantInvite(invite);
    }

    @Override
    public Optional<TenantInviteRecord> findTenantInvite(String inviteCode) {
        return tenantSupport.findTenantInvite(inviteCode);
    }

    @Override
    public List<TenantInviteRecord> listTenantInvites(String tenantId) {
        return tenantSupport.listTenantInvites(tenantId);
    }

    @Override
    public TenantInviteRecord consumeTenantInvite(String inviteCode, String usedBy, long nowEpochMs) {
        return tenantSupport.consumeTenantInvite(inviteCode, usedBy, nowEpochMs);
    }

    @Override
    public TenantRegistrationResult registerTenantAndOwner(
            UserRecord user,
            TenantRecord tenant,
            TenantMembershipRecord membership
    ) {
        return transaction.execute(status -> {
            if (findUserForUpdate(user.username()).isPresent()) {
                throw new IllegalStateException("用户名已存在：" + user.username());
            }
            if (tenantSupport.findTenant(tenant.id()).isPresent()) {
                throw new IllegalStateException("租户工作区标识已存在：" + tenant.id());
            }
            try {
                insertUser(user);
            } catch (DuplicateKeyException duplicate) {
                throw new IllegalStateException("用户名已存在：" + user.username(), duplicate);
            }
            TenantRecord savedTenant = tenantSupport.createTenantInTx(tenant);
            TenantMembershipRecord savedMembership = tenantSupport.upsertMembershipInTx(membership);
            UserRecord savedUser = findUser(user.username()).orElse(user);
            return new TenantRegistrationResult(savedUser, savedTenant, savedMembership);
        });
    }

    @Override
    public TenantInviteAcceptanceResult acceptTenantInviteForExistingUser(
            String inviteCode,
            String username,
            long nowEpochMs
    ) {
        return transaction.execute(status -> {
            TenantInviteRecord existing = tenantSupport.lockAndValidateInviteInTx(inviteCode, nowEpochMs);
            TenantRecord tenant = tenantSupport.requireActiveTenantInTx(existing.tenantId());
            String cleanUser = username == null ? "" : username.trim();
            UserRecord user = findUserForUpdate(cleanUser)
                    .orElseThrow(() -> new IllegalArgumentException("当前登录账号不存在"));
            if (!user.enabled()) {
                throw new IllegalStateException("当前账号已被禁用");
            }
            if (tenantSupport.findTenantMembershipForUpdate(existing.tenantId(), user.username()).isPresent()) {
                throw new IllegalStateException("您已是该工作区成员，无需重复加入");
            }
            TenantInviteRecord consumed = tenantSupport.markInviteConsumedInTx(existing, user.username(), nowEpochMs);
            TenantMembershipRecord membership = tenantSupport.upsertMembershipInTx(new TenantMembershipRecord(
                    consumed.tenantId(),
                    user.username(),
                    consumed.role(),
                    List.of(consumed.role()),
                    null,
                    nowEpochMs
            ));
            return new TenantInviteAcceptanceResult(consumed, tenant, user, membership);
        });
    }

    @Override
    public TenantInviteAcceptanceResult acceptTenantInviteForNewUser(
            String inviteCode,
            String username,
            String displayName,
            String passwordHash,
            long nowEpochMs
    ) {
        return transaction.execute(status -> {
            TenantInviteRecord existing = tenantSupport.lockAndValidateInviteInTx(inviteCode, nowEpochMs);
            TenantRecord tenant = tenantSupport.requireActiveTenantInTx(existing.tenantId());
            if (findUserForUpdate(username).isPresent()) {
                throw new IllegalStateException("用户名已存在，请先登录后再接受邀请：" + username);
            }
            TenantInviteRecord consumed = tenantSupport.markInviteConsumedInTx(existing, username, nowEpochMs);
            UserRecord newUser = new UserRecord(
                    username,
                    displayName,
                    consumed.role(),
                    passwordHash,
                    true,
                    1L,
                    nowEpochMs,
                    nowEpochMs,
                    nowEpochMs,
                    nowEpochMs,
                    false,
                    List.of(consumed.role()),
                    null,
                    null,
                    null,
                    false
            );
            try {
                insertUser(newUser);
            } catch (DuplicateKeyException duplicate) {
                throw new IllegalStateException("用户名已存在，请先登录后再接受邀请：" + username, duplicate);
            }
            TenantMembershipRecord membership = tenantSupport.upsertMembershipInTx(new TenantMembershipRecord(
                    consumed.tenantId(),
                    newUser.username(),
                    consumed.role(),
                    List.of(consumed.role()),
                    null,
                    nowEpochMs
            ));
            UserRecord savedUser = findUser(newUser.username()).orElse(newUser);
            return new TenantInviteAcceptanceResult(consumed, tenant, savedUser, membership);
        });
    }

    @Override
    public TenantRecord createTenantWithMembership(TenantRecord tenant, TenantMembershipRecord membership) {
        return transaction.execute(status -> {
            TenantRecord created = tenantSupport.createTenantInTx(tenant);
            tenantSupport.upsertMembershipInTx(membership);
            return created;
        });
    }

    @Override
    public UserRecord createUserWithMembership(UserRecord user, TenantMembershipRecord membership) {
        return transaction.execute(status -> {
            if (findUserForUpdate(user.username()).isPresent()) {
                throw new IllegalStateException("用户名已存在：" + user.username());
            }
            try {
                insertUser(user);
            } catch (DuplicateKeyException duplicate) {
                throw new IllegalStateException("用户名已存在：" + user.username(), duplicate);
            }
            tenantSupport.ensureMembershipInTx(membership);
            return findUser(user.username()).orElse(user);
        });
    }

    @Override
    public RefreshTokenRecord createRefreshToken(RefreshTokenRecord token) {
        return tenantSupport.createRefreshToken(token);
    }

    @Override
    public Optional<RefreshTokenRecord> findRefreshToken(String tokenHash) {
        return tenantSupport.findRefreshToken(tokenHash);
    }

    @Override
    public RefreshRotationOutcome rotateRefreshToken(String oldTokenHash, RefreshTokenRecord replacement, long nowEpochMs) {
        return tenantSupport.rotateRefreshToken(oldTokenHash, replacement, nowEpochMs);
    }

    @Override
    public int revokeRefreshToken(String tokenHash, long revokedAt) {
        return tenantSupport.revokeRefreshToken(tokenHash, revokedAt);
    }

    @Override
    public int revokeAllRefreshTokensForUser(String username, long revokedAt) {
        return tenantSupport.revokeAllRefreshTokensForUser(username, revokedAt);
    }

    @Override
    public int purgeExpiredRefreshTokens(long nowEpochMs) {
        return tenantSupport.purgeExpiredRefreshTokens(nowEpochMs);
    }

    private Optional<UserRecord> findUserForUpdate(String username) {
        List<UserRecord> rows = jdbc.query(
                "SELECT " + USER_COLUMNS + " FROM sys_user WHERE username = ? FOR UPDATE",
                (rs, idx) -> mapUser(rs),
                username
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private long lockAndCountActiveAdmins() {
        jdbc.queryForObject("SELECT lock_name FROM jdbc_write_lock WHERE lock_name = 'admin_membership' FOR UPDATE",
                String.class);
        List<UserRecord> admins = jdbc.query(
                "SELECT " + USER_COLUMNS + " FROM sys_user WHERE enabled = ? ORDER BY username ASC FOR UPDATE",
                (rs, idx) -> mapUser(rs),
                Boolean.TRUE
        );
        return admins.stream().filter(UserRecord::hasAdminPrivilege).count();
    }

    private void insertUser(UserRecord user) {
        jdbc.update(
                "INSERT INTO sys_user(username, display_name, role, password_hash, enabled, token_version, created_at, updated_at, last_login_at, password_updated_at, is_super_admin, roles_json, permissions_json, department, phone, must_change_password) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                user.username(),
                user.displayName(),
                user.role(),
                user.passwordHash(),
                user.enabled(),
                user.tokenVersion(),
                user.createdAt(),
                user.updatedAt(),
                user.lastLoginAt(),
                user.passwordUpdatedAt(),
                user.superAdmin(),
                writeJsonList(user.roles()),
                user.customPermissions() == null ? null : writeJsonList(user.customPermissions()),
                blankToNull(user.department()),
                blankToNull(user.phone()),
                user.mustChangePassword()
        );
    }

    private static UserRecord mapUser(ResultSet rs) throws SQLException {
        String primaryRole = rs.getString("role");
        List<String> roles = readJsonList(rs.getString("roles_json"));
        List<String> customPerms = readNullableJsonList(rs.getString("permissions_json"));
        return new UserRecord(
                rs.getString("username"),
                rs.getString("display_name"),
                primaryRole,
                rs.getString("password_hash"),
                rs.getBoolean("enabled"),
                rs.getLong("token_version"),
                rs.getLong("created_at"),
                rs.getLong("updated_at"),
                rs.getObject("last_login_at") == null ? null : rs.getLong("last_login_at"),
                rs.getObject("password_updated_at") == null ? null : rs.getLong("password_updated_at"),
                rs.getBoolean("is_super_admin"),
                AuthContext.normalizeRoles(primaryRole, roles),
                customPerms,
                rs.getString("department"),
                rs.getString("phone"),
                rs.getBoolean("must_change_password")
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

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static AgentRecord mapAgent(ResultSet rs) throws SQLException {
        String scopesJson = rs.getString("scopes_json");
        List<String> scopes = List.of();
        if (scopesJson != null && !scopesJson.isBlank()) {
            String[] parsed = JSON.readValue(scopesJson, String[].class);
            scopes = parsed == null ? List.of() : Arrays.asList(parsed);
        }
        return new AgentRecord(
                rs.getString("agent_id"),
                rs.getString("name"),
                rs.getString("owner_username"),
                scopes,
                rs.getBoolean("enabled"),
                rs.getLong("token_version"),
                rs.getString("description"),
                rs.getLong("created_at"),
                rs.getLong("updated_at"),
                rs.getObject("expires_at") == null ? null : rs.getLong("expires_at"),
                rs.getObject("revoked_at") == null ? null : rs.getLong("revoked_at"),
                rs.getObject("last_used_at") == null ? null : rs.getLong("last_used_at"),
                rs.getString("tenant_id")
        );
    }
}
