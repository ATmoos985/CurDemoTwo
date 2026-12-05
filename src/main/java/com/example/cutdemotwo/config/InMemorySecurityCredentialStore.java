package com.example.cutdemotwo.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;

/**
 * 内存安全凭据存储（用于纯单元测试与未装配外部持久化时的默认兜底）。
 */
public final class InMemorySecurityCredentialStore implements SecurityCredentialStore {
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, UserRecord> users = new LinkedHashMap<>();
    private final Map<String, TokenRevocationRecord> revocations = new LinkedHashMap<>();
    private final Map<String, AgentRecord> agents = new LinkedHashMap<>();
    private final Map<String, TenantRecord> tenants = new LinkedHashMap<>();
    private final Map<String, TenantMembershipRecord> memberships = new LinkedHashMap<>();
    private final Map<String, TenantInviteRecord> invites = new LinkedHashMap<>();
    private final Map<String, RefreshTokenRecord> refreshTokens = new LinkedHashMap<>();

    public InMemorySecurityCredentialStore() {
        tenants.put(AuthContext.DEFAULT_TENANT_ID, new TenantRecord(
                AuthContext.DEFAULT_TENANT_ID, "默认工作区", null, "ENTERPRISE", "ACTIVE", 0L, 0L
        ));
    }

    @Override
    public long countUsers() {
        lock.readLock().lock();
        try {
            return users.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public Optional<UserRecord> findUser(String username) {
        if (username == null) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(users.get(username));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<UserRecord> listUsers() {
        lock.readLock().lock();
        try {
            return users.values().stream()
                    .sorted(Comparator.comparing(UserRecord::superAdmin).reversed()
                            .thenComparing(UserRecord::createdAt)
                            .thenComparing(UserRecord::username))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public void createUserIfAbsent(UserRecord user) {
        lock.writeLock().lock();
        try {
            users.putIfAbsent(user.username(), user);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public UserRecord createUser(UserRecord user) {
        lock.writeLock().lock();
        try {
            if (users.containsKey(user.username())) {
                throw new IllegalStateException("用户名已存在：" + user.username());
            }
            users.put(user.username(), user);
            return user;
        } finally {
            lock.writeLock().unlock();
        }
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
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing == null) {
                throw new IllegalArgumentException("用户不存在：" + username);
            }
            List<String> nextRoles = AuthContext.normalizeRoles(role, roles);
            if (existing.superAdmin()) {
                if (!AuthContext.ROLE_ADMIN.equals(role) || !nextRoles.contains(AuthContext.ROLE_ADMIN)) {
                    throw new IllegalStateException("不能降级超级管理员账号（不能降级最后一个活跃管理员账号）");
                }
                UserRecord updated = new UserRecord(
                        existing.username(),
                        displayName,
                        AuthContext.ROLE_ADMIN,
                        existing.passwordHash(),
                        true,
                        existing.tokenVersion(),
                        existing.createdAt(),
                        updatedAt,
                        existing.lastLoginAt(),
                        existing.passwordUpdatedAt(),
                        true,
                        List.of(AuthContext.ROLE_ADMIN),
                        null,
                        department,
                        phone,
                        existing.mustChangePassword()
                );
                users.put(username, updated);
                return updated;
            }
            boolean nextHasAdmin = nextRoles.contains(AuthContext.ROLE_ADMIN)
                    || (customPermissions != null && customPermissions.contains(AuthContext.PERM_ADMIN_SECURITY));
            if (existing.hasAdminPrivilege() && existing.enabled() && !nextHasAdmin && countActiveAdminsLocked() <= 1) {
                throw new IllegalStateException("不能降级最后一个活跃管理员账号");
            }
            List<String> sanitizedCustom = AuthContext.sanitizeCustomPermissions(customPermissions);
            boolean authorityChanged = !existing.role().equals(role)
                    || !existing.roles().equals(nextRoles)
                    || !Objects.equals(existing.customPermissions(), sanitizedCustom);
            long nextVer = authorityChanged ? existing.tokenVersion() + 1 : existing.tokenVersion();
            UserRecord updated = new UserRecord(
                    existing.username(),
                    displayName,
                    role,
                    existing.passwordHash(),
                    existing.enabled(),
                    nextVer,
                    existing.createdAt(),
                    updatedAt,
                    existing.lastLoginAt(),
                    existing.passwordUpdatedAt(),
                    false,
                    nextRoles,
                    sanitizedCustom,
                    department,
                    phone,
                    existing.mustChangePassword()
            );
            users.put(username, updated);
            return updated;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public UserRecord updateUserStatus(String username, boolean enabled, long updatedAt) {
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing == null) {
                throw new IllegalArgumentException("用户不存在：" + username);
            }
            if (!enabled && existing.superAdmin()) {
                throw new IllegalStateException("不能禁用超级管理员账号（不能禁用最后一个活跃管理员账号）");
            }
            if (!enabled && existing.hasAdminPrivilege() && existing.enabled() && countActiveAdminsLocked() <= 1) {
                throw new IllegalStateException("不能禁用最后一个活跃管理员账号");
            }
            long nextVer = existing.enabled() != enabled ? existing.tokenVersion() + 1 : existing.tokenVersion();
            UserRecord updated = new UserRecord(
                    existing.username(),
                    existing.displayName(),
                    existing.role(),
                    existing.passwordHash(),
                    enabled,
                    nextVer,
                    existing.createdAt(),
                    updatedAt,
                    existing.lastLoginAt(),
                    existing.passwordUpdatedAt(),
                    existing.superAdmin(),
                    existing.roles(),
                    existing.customPermissions(),
                    existing.department(),
                    existing.phone(),
                    existing.mustChangePassword()
            );
            users.put(username, updated);
            return updated;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public UserRecord updatePassword(String username, String newPasswordHash, boolean mustChangePassword, long updatedAt) {
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing == null) {
                throw new IllegalArgumentException("用户不存在：" + username);
            }
            UserRecord updated = new UserRecord(
                    existing.username(),
                    existing.displayName(),
                    existing.role(),
                    newPasswordHash,
                    existing.enabled(),
                    existing.tokenVersion() + 1,
                    existing.createdAt(),
                    updatedAt,
                    existing.lastLoginAt(),
                    updatedAt,
                    existing.superAdmin(),
                    existing.roles(),
                    existing.customPermissions(),
                    existing.department(),
                    existing.phone(),
                    mustChangePassword
            );
            users.put(username, updated);
            return updated;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public UserRecord bumpTokenVersion(String username, long updatedAt) {
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing == null) {
                throw new IllegalArgumentException("用户不存在：" + username);
            }
            UserRecord updated = new UserRecord(
                    existing.username(),
                    existing.displayName(),
                    existing.role(),
                    existing.passwordHash(),
                    existing.enabled(),
                    existing.tokenVersion() + 1,
                    existing.createdAt(),
                    updatedAt,
                    existing.lastLoginAt(),
                    existing.passwordUpdatedAt(),
                    existing.superAdmin(),
                    existing.roles(),
                    existing.customPermissions(),
                    existing.department(),
                    existing.phone(),
                    existing.mustChangePassword()
            );
            users.put(username, updated);
            return updated;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void deleteUser(String username) {
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing == null) {
                throw new IllegalArgumentException("用户不存在：" + username);
            }
            if (existing.superAdmin()) {
                throw new IllegalStateException("不能删除超级管理员账号");
            }
            if (existing.hasAdminPrivilege() && existing.enabled() && countActiveAdminsLocked() <= 1) {
                throw new IllegalStateException("不能删除最后一个活跃管理员账号");
            }
            users.remove(username);
            memberships.entrySet().removeIf(e -> username.equals(e.getValue().username()));
            refreshTokens.entrySet().removeIf(e -> username.equals(e.getValue().username()));
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void ensureSuperAdminFlag(String username, long updatedAt) {
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing == null) return;
            if (!existing.superAdmin() || !AuthContext.ROLE_ADMIN.equals(existing.role()) || !existing.enabled()) {
                users.put(username, new UserRecord(
                        existing.username(),
                        existing.displayName(),
                        AuthContext.ROLE_ADMIN,
                        existing.passwordHash(),
                        true,
                        existing.tokenVersion(),
                        existing.createdAt(),
                        updatedAt,
                        existing.lastLoginAt(),
                        existing.passwordUpdatedAt(),
                        true,
                        List.of(AuthContext.ROLE_ADMIN),
                        null,
                        existing.department(),
                        existing.phone(),
                        existing.mustChangePassword()
                ));
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void touchUserLastLogin(String username, long loginAt) {
        lock.writeLock().lock();
        try {
            UserRecord existing = users.get(username);
            if (existing != null) {
                users.put(username, new UserRecord(
                        existing.username(),
                        existing.displayName(),
                        existing.role(),
                        existing.passwordHash(),
                        existing.enabled(),
                        existing.tokenVersion(),
                        existing.createdAt(),
                        existing.updatedAt(),
                        loginAt,
                        existing.passwordUpdatedAt(),
                        existing.superAdmin(),
                        existing.roles(),
                        existing.customPermissions(),
                        existing.department(),
                        existing.phone(),
                        existing.mustChangePassword()
                ));
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void revokeToken(TokenRevocationRecord revocation) {
        lock.writeLock().lock();
        try {
            revocations.put(revocation.jti(), revocation);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean isTokenRevoked(String jti) {
        if (jti == null || jti.isBlank()) return false;
        lock.readLock().lock();
        try {
            return revocations.containsKey(jti);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public int purgeExpiredRevocations(long nowEpochMs) {
        lock.writeLock().lock();
        try {
            List<String> expired = new ArrayList<>();
            for (var entry : revocations.entrySet()) {
                if (entry.getValue().expiresAt() <= nowEpochMs) {
                    expired.add(entry.getKey());
                }
            }
            expired.forEach(revocations::remove);
            return expired.size();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public Optional<AgentRecord> findAgent(String agentId) {
        if (agentId == null) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(agents.get(agentId));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<AgentRecord> listAgents() {
        lock.readLock().lock();
        try {
            return agents.values().stream()
                    .sorted(Comparator.comparing(AgentRecord::createdAt).reversed().thenComparing(AgentRecord::agentId))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<AgentRecord> listAgentsByTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return List.of();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        lock.readLock().lock();
        try {
            return agents.values().stream()
                    .filter(a -> cleanTenant.equals(AuthContext.normalizeTenantId(a.tenantId())))
                    .sorted(Comparator.comparing(AgentRecord::createdAt).reversed().thenComparing(AgentRecord::agentId))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public AgentRecord createAgent(AgentRecord agent) {
        lock.writeLock().lock();
        try {
            if (agents.containsKey(agent.agentId())) {
                throw new IllegalStateException("Agent ID 已存在：" + agent.agentId());
            }
            agents.put(agent.agentId(), agent);
            return agent;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public AgentRecord revokeAgent(String agentId, long revokedAt) {
        lock.writeLock().lock();
        try {
            AgentRecord existing = agents.get(agentId);
            if (existing == null) {
                throw new IllegalArgumentException("Agent 不存在：" + agentId);
            }
            AgentRecord updated = new AgentRecord(
                    existing.agentId(),
                    existing.name(),
                    existing.ownerUsername(),
                    existing.scopes(),
                    false,
                    existing.tokenVersion() + 1,
                    existing.description(),
                    existing.createdAt(),
                    revokedAt,
                    existing.expiresAt(),
                    existing.revokedAt() != null ? existing.revokedAt() : revokedAt,
                    existing.lastUsedAt(),
                    existing.tenantId()
            );
            agents.put(agentId, updated);
            return updated;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void touchAgentLastUsed(String agentId, long usedAt) {
        lock.writeLock().lock();
        try {
            AgentRecord existing = agents.get(agentId);
            if (existing != null) {
                agents.put(agentId, new AgentRecord(
                        existing.agentId(),
                        existing.name(),
                        existing.ownerUsername(),
                        existing.scopes(),
                        existing.enabled(),
                        existing.tokenVersion(),
                        existing.description(),
                        existing.createdAt(),
                        existing.updatedAt(),
                        existing.expiresAt(),
                        existing.revokedAt(),
                        usedAt,
                        existing.tenantId()
                ));
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public Optional<TenantRecord> findTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return Optional.empty();
        String id = AuthContext.normalizeTenantId(tenantId);
        lock.readLock().lock();
        try {
            return Optional.ofNullable(tenants.get(id));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<TenantRecord> listTenants() {
        lock.readLock().lock();
        try {
            return tenants.values().stream()
                    .sorted(Comparator.comparing(TenantRecord::createdAt).thenComparing(TenantRecord::id))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public TenantRecord createTenant(TenantRecord tenant) {
        lock.writeLock().lock();
        try {
            if (tenants.containsKey(tenant.id())) {
                throw new IllegalStateException("租户工作区标识已存在：" + tenant.id());
            }
            tenants.put(tenant.id(), tenant);
            return tenant;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void createTenantIfAbsent(TenantRecord tenant) {
        lock.writeLock().lock();
        try {
            tenants.putIfAbsent(tenant.id(), tenant);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public Optional<TenantMembershipRecord> findTenantMembership(String tenantId, String username) {
        if (tenantId == null || username == null || username.isBlank()) return Optional.empty();
        String key = membershipKey(AuthContext.normalizeTenantId(tenantId), username.trim());
        lock.readLock().lock();
        try {
            return Optional.ofNullable(memberships.get(key));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<TenantMembershipRecord> listUserMemberships(String username) {
        if (username == null || username.isBlank()) return List.of();
        String cleanUser = username.trim();
        lock.readLock().lock();
        try {
            return memberships.values().stream()
                    .filter(m -> cleanUser.equals(m.username()))
                    .sorted(Comparator.comparing(TenantMembershipRecord::joinedAt)
                            .thenComparing(TenantMembershipRecord::tenantId))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<TenantMembershipRecord> listTenantMemberships(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return List.of();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        lock.readLock().lock();
        try {
            return memberships.values().stream()
                    .filter(m -> cleanTenant.equals(m.tenantId()))
                    .sorted(Comparator.comparing(TenantMembershipRecord::joinedAt)
                            .thenComparing(TenantMembershipRecord::username))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord membership) {
        lock.writeLock().lock();
        try {
            memberships.put(membershipKey(membership.tenantId(), membership.username()), membership);
            return membership;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void ensureTenantMembership(TenantMembershipRecord membership) {
        lock.writeLock().lock();
        try {
            memberships.putIfAbsent(membershipKey(membership.tenantId(), membership.username()), membership);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public TenantInviteRecord createTenantInvite(TenantInviteRecord invite) {
        lock.writeLock().lock();
        try {
            if (invites.containsKey(invite.inviteCode())) {
                throw new IllegalStateException("邀请码已存在：" + invite.inviteCode());
            }
            invites.put(invite.inviteCode(), invite);
            return invite;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public Optional<TenantInviteRecord> findTenantInvite(String inviteCode) {
        if (inviteCode == null || inviteCode.isBlank()) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(invites.get(inviteCode.trim()));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<TenantInviteRecord> listTenantInvites(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return List.of();
        String cleanTenant = AuthContext.normalizeTenantId(tenantId);
        lock.readLock().lock();
        try {
            return invites.values().stream()
                    .filter(i -> cleanTenant.equals(i.tenantId()))
                    .sorted(Comparator.comparing(TenantInviteRecord::createdAt).reversed()
                            .thenComparing(TenantInviteRecord::inviteCode))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public TenantInviteRecord consumeTenantInvite(String inviteCode, String usedBy, long nowEpochMs) {
        if (inviteCode == null || inviteCode.isBlank()) {
            throw new IllegalArgumentException("邀请码不能为空");
        }
        lock.writeLock().lock();
        try {
            String code = inviteCode.trim();
            TenantInviteRecord existing = invites.get(code);
            if (existing == null) {
                throw new IllegalArgumentException("邀请链接不存在或无效");
            }
            if (existing.usedBy() != null || existing.usedAt() != null) {
                throw new IllegalStateException("该邀请链接已被使用");
            }
            if (existing.expiresAt() <= nowEpochMs) {
                throw new IllegalStateException("该邀请链接已过期");
            }
            TenantInviteRecord consumed = new TenantInviteRecord(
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
            invites.put(code, consumed);
            return consumed;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public RefreshTokenRecord createRefreshToken(RefreshTokenRecord token) {
        lock.writeLock().lock();
        try {
            refreshTokens.put(token.tokenHash(), token);
            return token;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public Optional<RefreshTokenRecord> findRefreshToken(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(refreshTokens.get(tokenHash));
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public RefreshRotationOutcome rotateRefreshToken(String oldTokenHash, RefreshTokenRecord replacement, long nowEpochMs) {
        if (oldTokenHash == null || oldTokenHash.isBlank()) {
            return new RefreshRotationOutcome(RefreshRotationStatus.NOT_FOUND, null, null);
        }
        lock.writeLock().lock();
        try {
            RefreshTokenRecord existing = refreshTokens.get(oldTokenHash);
            if (existing == null) {
                return new RefreshRotationOutcome(RefreshRotationStatus.NOT_FOUND, null, null);
            }
            if (existing.isRevoked()) {
                revokeAllActiveForUserLocked(existing.username(), nowEpochMs);
                return new RefreshRotationOutcome(RefreshRotationStatus.REPLAY_REVOKED, existing, null);
            }
            if (existing.expiresAt() <= nowEpochMs) {
                return new RefreshRotationOutcome(RefreshRotationStatus.EXPIRED, existing, null);
            }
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
            refreshTokens.put(oldTokenHash, revokedOld);
            refreshTokens.put(replacement.tokenHash(), replacement);
            return new RefreshRotationOutcome(RefreshRotationStatus.ROTATED, revokedOld, replacement);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public int revokeRefreshToken(String tokenHash, long revokedAt) {
        if (tokenHash == null || tokenHash.isBlank()) return 0;
        lock.writeLock().lock();
        try {
            RefreshTokenRecord existing = refreshTokens.get(tokenHash);
            if (existing == null || existing.isRevoked()) {
                return 0;
            }
            refreshTokens.put(tokenHash, new RefreshTokenRecord(
                    existing.tokenHash(),
                    existing.jti(),
                    existing.username(),
                    existing.tenantId(),
                    existing.tokenVersion(),
                    existing.issuedAt(),
                    existing.expiresAt(),
                    revokedAt,
                    existing.replacedByHash()
            ));
            return 1;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public int revokeAllRefreshTokensForUser(String username, long revokedAt) {
        if (username == null || username.isBlank()) return 0;
        lock.writeLock().lock();
        try {
            return revokeAllActiveForUserLocked(username.trim(), revokedAt);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public int purgeExpiredRefreshTokens(long nowEpochMs) {
        lock.writeLock().lock();
        try {
            List<String> expired = new ArrayList<>();
            for (var entry : refreshTokens.entrySet()) {
                if (entry.getValue().expiresAt() <= nowEpochMs) {
                    expired.add(entry.getKey());
                }
            }
            expired.forEach(refreshTokens::remove);
            return expired.size();
        } finally {
            lock.writeLock().unlock();
        }
    }

    private int revokeAllActiveForUserLocked(String username, long revokedAt) {
        int count = 0;
        for (var entry : new ArrayList<>(refreshTokens.entrySet())) {
            RefreshTokenRecord token = entry.getValue();
            if (username.equals(token.username()) && !token.isRevoked()) {
                refreshTokens.put(entry.getKey(), new RefreshTokenRecord(
                        token.tokenHash(),
                        token.jti(),
                        token.username(),
                        token.tenantId(),
                        token.tokenVersion(),
                        token.issuedAt(),
                        token.expiresAt(),
                        revokedAt,
                        token.replacedByHash()
                ));
                count++;
            }
        }
        return count;
    }

    private static String membershipKey(String tenantId, String username) {
        return tenantId + "|" + username;
    }

    record StoreSnapshot(
            List<UserRecord> users,
            List<TokenRevocationRecord> revocations,
            List<AgentRecord> agents,
            List<TenantRecord> tenants,
            List<TenantMembershipRecord> memberships,
            List<TenantInviteRecord> invites,
            List<RefreshTokenRecord> refreshTokens
    ) {}

    void loadSnapshot(StoreSnapshot snapshot) {
        if (snapshot == null) return;
        lock.writeLock().lock();
        try {
            putAll(users, snapshot.users(), UserRecord::username);
            putAll(revocations, snapshot.revocations(), TokenRevocationRecord::jti);
            putAll(agents, snapshot.agents(), AgentRecord::agentId);
            putAll(tenants, snapshot.tenants(), TenantRecord::id);
            tenants.putIfAbsent(AuthContext.DEFAULT_TENANT_ID, new TenantRecord(
                    AuthContext.DEFAULT_TENANT_ID, "默认工作区", null, "ENTERPRISE", "ACTIVE", 0L, 0L
            ));
            putAll(memberships, snapshot.memberships(), m -> m.username() == null ? null : membershipKey(m.tenantId(), m.username()));
            putAll(invites, snapshot.invites(), TenantInviteRecord::inviteCode);
            putAll(refreshTokens, snapshot.refreshTokens(), RefreshTokenRecord::tokenHash);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static <T> void putAll(Map<String, T> target, List<T> items, Function<T, String> keyFn) {
        target.clear();
        if (items == null) return;
        for (T item : items) {
            if (item != null) {
                String key = keyFn.apply(item);
                if (key != null) target.put(key, item);
            }
        }
    }

    List<UserRecord> snapshotUsers() { return snapshotValues(users); }
    List<TokenRevocationRecord> snapshotRevocations() { return snapshotValues(revocations); }
    List<AgentRecord> snapshotAgents() { return snapshotValues(agents); }
    List<TenantRecord> snapshotTenants() { return snapshotValues(tenants); }
    List<TenantMembershipRecord> snapshotMemberships() { return snapshotValues(memberships); }
    List<TenantInviteRecord> snapshotInvites() { return snapshotValues(invites); }
    List<RefreshTokenRecord> snapshotRefreshTokens() { return snapshotValues(refreshTokens); }

    private <T> List<T> snapshotValues(Map<String, T> source) {
        lock.readLock().lock();
        try {
            return new ArrayList<>(source.values());
        } finally {
            lock.readLock().unlock();
        }
    }

    private long countActiveAdminsLocked() {
        return users.values().stream()
                .filter(u -> u.enabled() && u.hasAdminPrivilege())
                .count();
    }
}
