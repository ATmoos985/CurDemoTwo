package com.example.cutdemotwo.config;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * File 模式安全凭据存储（独立目录 {@code *.security/}，与 {@code cutdemo-state.json} 解耦）：
 * 内部复用 {@link InMemorySecurityCredentialStore} 作为领域状态委托，通过 {@link ReentrantReadWriteLock}
 * 与临时文件原子替换落盘全部 7 类 JSON 文件（{@code users.json}、{@code revocations.json}、{@code agents.json}、
 * {@code tenants.json}、{@code tenant-memberships.json}、{@code tenant-invites.json}、{@code refresh-tokens.json}）。
 */
public final class FileSecurityCredentialStore implements SecurityCredentialStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path directory;
    private final Path usersFile;
    private final Path revocationsFile;
    private final Path agentsFile;
    private final Path tenantsFile;
    private final Path membershipsFile;
    private final Path invitesFile;
    private final Path refreshTokensFile;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final InMemorySecurityCredentialStore delegate = new InMemorySecurityCredentialStore();

    public FileSecurityCredentialStore(String directoryPath) {
        Objects.requireNonNull(directoryPath, "安全凭据目录不能为空");
        this.directory = Path.of(directoryPath);
        this.usersFile = this.directory.resolve("users.json");
        this.revocationsFile = this.directory.resolve("revocations.json");
        this.agentsFile = this.directory.resolve("agents.json");
        this.tenantsFile = this.directory.resolve("tenants.json");
        this.membershipsFile = this.directory.resolve("tenant-memberships.json");
        this.invitesFile = this.directory.resolve("tenant-invites.json");
        this.refreshTokensFile = this.directory.resolve("refresh-tokens.json");
        loadAll();
    }

    @Override
    public long countUsers() {
        return readLocked(delegate::countUsers);
    }

    @Override
    public Optional<UserRecord> findUser(String username) {
        return readLocked(() -> delegate.findUser(username));
    }

    @Override
    public List<UserRecord> listUsers() {
        return readLocked(delegate::listUsers);
    }

    @Override
    public void createUserIfAbsent(UserRecord user) {
        writeLocked(() -> {
            if (delegate.findUser(user.username()).isEmpty()) {
                delegate.createUserIfAbsent(user);
                persistUsersLocked();
            }
            return null;
        });
    }

    @Override
    public UserRecord createUser(UserRecord user) {
        return writeLocked(() -> {
            UserRecord created = delegate.createUser(user);
            persistUsersLocked();
            return created;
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
        return writeLocked(() -> {
            UserRecord updated = delegate.updateUserGovernance(
                    username, displayName, role, roles, customPermissions, department, phone, updatedAt
            );
            persistUsersLocked();
            return updated;
        });
    }

    @Override
    public UserRecord updateUserStatus(String username, boolean enabled, long updatedAt) {
        return writeLocked(() -> {
            UserRecord updated = delegate.updateUserStatus(username, enabled, updatedAt);
            persistUsersLocked();
            return updated;
        });
    }

    @Override
    public UserRecord updatePassword(String username, String newPasswordHash, boolean mustChangePassword, long updatedAt) {
        return writeLocked(() -> {
            UserRecord updated = delegate.updatePassword(username, newPasswordHash, mustChangePassword, updatedAt);
            persistUsersLocked();
            return updated;
        });
    }

    @Override
    public UserRecord bumpTokenVersion(String username, long updatedAt) {
        return writeLocked(() -> {
            UserRecord updated = delegate.bumpTokenVersion(username, updatedAt);
            persistUsersLocked();
            return updated;
        });
    }

    @Override
    public void deleteUser(String username) {
        writeLocked(() -> {
            boolean hadMemberships = !delegate.listUserMemberships(username).isEmpty();
            boolean hadRefresh = delegate.snapshotRefreshTokens().stream().anyMatch(t -> Objects.equals(username, t.username()));
            delegate.deleteUser(username);
            persistUsersLocked();
            if (hadMemberships) {
                persistMembershipsLocked();
            }
            if (hadRefresh) {
                persistRefreshTokensLocked();
            }
            return null;
        });
    }

    @Override
    public void ensureSuperAdminFlag(String username, long updatedAt) {
        writeLocked(() -> {
            Optional<UserRecord> before = delegate.findUser(username);
            delegate.ensureSuperAdminFlag(username, updatedAt);
            if (before.isPresent() && !before.equals(delegate.findUser(username))) {
                persistUsersLocked();
            }
            return null;
        });
    }

    @Override
    public void touchUserLastLogin(String username, long loginAt) {
        writeLocked(() -> {
            if (delegate.findUser(username).isPresent()) {
                delegate.touchUserLastLogin(username, loginAt);
                persistUsersLocked();
            }
            return null;
        });
    }

    @Override
    public void revokeToken(TokenRevocationRecord revocation) {
        writeLocked(() -> {
            delegate.revokeToken(revocation);
            persistRevocationsLocked();
            return null;
        });
    }

    @Override
    public boolean isTokenRevoked(String jti) {
        return readLocked(() -> delegate.isTokenRevoked(jti));
    }

    @Override
    public int purgeExpiredRevocations(long nowEpochMs) {
        return writeLocked(() -> {
            int removed = delegate.purgeExpiredRevocations(nowEpochMs);
            if (removed > 0) {
                persistRevocationsLocked();
            }
            return removed;
        });
    }

    @Override
    public Optional<AgentRecord> findAgent(String agentId) {
        return readLocked(() -> delegate.findAgent(agentId));
    }

    @Override
    public List<AgentRecord> listAgents() {
        return readLocked(delegate::listAgents);
    }

    @Override
    public List<AgentRecord> listAgentsByTenant(String tenantId) {
        return readLocked(() -> delegate.listAgentsByTenant(tenantId));
    }

    @Override
    public AgentRecord createAgent(AgentRecord agent) {
        return writeLocked(() -> {
            AgentRecord created = delegate.createAgent(agent);
            persistAgentsLocked();
            return created;
        });
    }

    @Override
    public AgentRecord revokeAgent(String agentId, long revokedAt) {
        return writeLocked(() -> {
            AgentRecord updated = delegate.revokeAgent(agentId, revokedAt);
            persistAgentsLocked();
            return updated;
        });
    }

    @Override
    public void touchAgentLastUsed(String agentId, long usedAt) {
        writeLocked(() -> {
            if (delegate.findAgent(agentId).isPresent()) {
                delegate.touchAgentLastUsed(agentId, usedAt);
                persistAgentsLocked();
            }
            return null;
        });
    }

    @Override
    public Optional<TenantRecord> findTenant(String tenantId) {
        return readLocked(() -> delegate.findTenant(tenantId));
    }

    @Override
    public List<TenantRecord> listTenants() {
        return readLocked(delegate::listTenants);
    }

    @Override
    public TenantRecord createTenant(TenantRecord tenant) {
        return writeLocked(() -> {
            TenantRecord created = delegate.createTenant(tenant);
            persistTenantsLocked();
            return created;
        });
    }

    @Override
    public void createTenantIfAbsent(TenantRecord tenant) {
        writeLocked(() -> {
            if (delegate.findTenant(tenant.id()).isEmpty()) {
                delegate.createTenantIfAbsent(tenant);
                persistTenantsLocked();
            }
            return null;
        });
    }

    @Override
    public Optional<TenantMembershipRecord> findTenantMembership(String tenantId, String username) {
        return readLocked(() -> delegate.findTenantMembership(tenantId, username));
    }

    @Override
    public List<TenantMembershipRecord> listUserMemberships(String username) {
        return readLocked(() -> delegate.listUserMemberships(username));
    }

    @Override
    public List<TenantMembershipRecord> listTenantMemberships(String tenantId) {
        return readLocked(() -> delegate.listTenantMemberships(tenantId));
    }

    @Override
    public TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord membership) {
        return writeLocked(() -> {
            TenantMembershipRecord saved = delegate.upsertTenantMembership(membership);
            persistMembershipsLocked();
            return saved;
        });
    }

    @Override
    public void ensureTenantMembership(TenantMembershipRecord membership) {
        writeLocked(() -> {
            if (delegate.findTenantMembership(membership.tenantId(), membership.username()).isEmpty()) {
                delegate.ensureTenantMembership(membership);
                persistMembershipsLocked();
            }
            return null;
        });
    }

    @Override
    public TenantInviteRecord createTenantInvite(TenantInviteRecord invite) {
        return writeLocked(() -> {
            TenantInviteRecord created = delegate.createTenantInvite(invite);
            persistInvitesLocked();
            return created;
        });
    }

    @Override
    public Optional<TenantInviteRecord> findTenantInvite(String inviteCode) {
        return readLocked(() -> delegate.findTenantInvite(inviteCode));
    }

    @Override
    public List<TenantInviteRecord> listTenantInvites(String tenantId) {
        return readLocked(() -> delegate.listTenantInvites(tenantId));
    }

    @Override
    public TenantInviteRecord consumeTenantInvite(String inviteCode, String usedBy, long nowEpochMs) {
        return writeLocked(() -> {
            TenantInviteRecord consumed = delegate.consumeTenantInvite(inviteCode, usedBy, nowEpochMs);
            persistInvitesLocked();
            return consumed;
        });
    }

    @Override
    public TenantRegistrationResult registerTenantAndOwner(
            UserRecord user, TenantRecord tenant, TenantMembershipRecord membership
    ) {
        return writeAtomicTransaction(() -> {
            TenantRegistrationResult result = delegate.registerTenantAndOwner(user, tenant, membership);
            persistBatchLocked(
                    PersistUnit.of(usersFile, delegate.snapshotUsers()),
                    PersistUnit.of(tenantsFile, delegate.snapshotTenants()),
                    PersistUnit.of(membershipsFile, delegate.snapshotMemberships())
            );
            return result;
        });
    }

    @Override
    public TenantInviteAcceptanceResult acceptTenantInviteForExistingUser(
            String inviteCode, String username, long nowEpochMs
    ) {
        return writeAtomicTransaction(() -> {
            TenantInviteAcceptanceResult result = delegate.acceptTenantInviteForExistingUser(inviteCode, username, nowEpochMs);
            persistBatchLocked(
                    PersistUnit.of(invitesFile, delegate.snapshotInvites()),
                    PersistUnit.of(membershipsFile, delegate.snapshotMemberships())
            );
            return result;
        });
    }

    @Override
    public TenantInviteAcceptanceResult acceptTenantInviteForNewUser(
            String inviteCode, String username, String displayName, String passwordHash, long nowEpochMs
    ) {
        return writeAtomicTransaction(() -> {
            TenantInviteAcceptanceResult result = delegate.acceptTenantInviteForNewUser(
                    inviteCode, username, displayName, passwordHash, nowEpochMs);
            persistBatchLocked(
                    PersistUnit.of(invitesFile, delegate.snapshotInvites()),
                    PersistUnit.of(usersFile, delegate.snapshotUsers()),
                    PersistUnit.of(membershipsFile, delegate.snapshotMemberships())
            );
            return result;
        });
    }

    @Override
    public TenantRecord createTenantWithMembership(TenantRecord tenant, TenantMembershipRecord membership) {
        return writeAtomicTransaction(() -> {
            TenantRecord created = delegate.createTenantWithMembership(tenant, membership);
            persistBatchLocked(
                    PersistUnit.of(tenantsFile, delegate.snapshotTenants()),
                    PersistUnit.of(membershipsFile, delegate.snapshotMemberships())
            );
            return created;
        });
    }

    @Override
    public UserRecord createUserWithMembership(UserRecord user, TenantMembershipRecord membership) {
        return writeAtomicTransaction(() -> {
            UserRecord created = delegate.createUserWithMembership(user, membership);
            persistBatchLocked(
                    PersistUnit.of(usersFile, delegate.snapshotUsers()),
                    PersistUnit.of(membershipsFile, delegate.snapshotMemberships())
            );
            return created;
        });
    }

    @Override
    public RefreshTokenRecord createRefreshToken(RefreshTokenRecord token) {
        return writeLocked(() -> {
            RefreshTokenRecord created = delegate.createRefreshToken(token);
            persistRefreshTokensLocked();
            return created;
        });
    }

    @Override
    public Optional<RefreshTokenRecord> findRefreshToken(String tokenHash) {
        return readLocked(() -> delegate.findRefreshToken(tokenHash));
    }

    @Override
    public RefreshRotationOutcome rotateRefreshToken(String oldTokenHash, RefreshTokenRecord replacement, long nowEpochMs) {
        return writeLocked(() -> {
            RefreshRotationOutcome outcome = delegate.rotateRefreshToken(oldTokenHash, replacement, nowEpochMs);
            if (outcome.status() == RefreshRotationStatus.ROTATED
                    || outcome.status() == RefreshRotationStatus.REPLAY_REVOKED) {
                persistRefreshTokensLocked();
            }
            return outcome;
        });
    }

    @Override
    public int revokeRefreshToken(String tokenHash, long revokedAt) {
        return writeLocked(() -> {
            int count = delegate.revokeRefreshToken(tokenHash, revokedAt);
            if (count > 0) {
                persistRefreshTokensLocked();
            }
            return count;
        });
    }

    @Override
    public int revokeAllRefreshTokensForUser(String username, long revokedAt) {
        return writeLocked(() -> {
            int count = delegate.revokeAllRefreshTokensForUser(username, revokedAt);
            if (count > 0) {
                persistRefreshTokensLocked();
            }
            return count;
        });
    }

    @Override
    public int purgeExpiredRefreshTokens(long nowEpochMs) {
        return writeLocked(() -> {
            int count = delegate.purgeExpiredRefreshTokens(nowEpochMs);
            if (count > 0) {
                persistRefreshTokensLocked();
            }
            return count;
        });
    }

    private <T> T readLocked(Supplier<T> action) {
        lock.readLock().lock();
        try {
            return action.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    private <T> T writeLocked(Supplier<T> action) {
        lock.writeLock().lock();
        try {
            return action.get();
        } finally {
            lock.writeLock().unlock();
        }
    }

    private <T> T writeAtomicTransaction(Supplier<T> action) {
        lock.writeLock().lock();
        try {
            InMemorySecurityCredentialStore.StoreSnapshot before = delegate.snapshotAll();
            try {
                return action.get();
            } catch (RuntimeException | Error ex) {
                delegate.loadSnapshot(before);
                throw ex;
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void loadAll() {
        lock.writeLock().lock();
        try {
            Files.createDirectories(directory);
            List<UserRecord> loadedUsers = loadLegacyCompatibleUsers();
            List<TokenRevocationRecord> loadedRevocations = readArrayFile(revocationsFile, TokenRevocationRecord[].class);
            List<AgentRecord> loadedAgents = readArrayFile(agentsFile, AgentRecord[].class);
            List<TenantRecord> loadedTenants = readArrayFile(tenantsFile, TenantRecord[].class);
            List<TenantMembershipRecord> loadedMemberships = new ArrayList<>(
                    readArrayFile(membershipsFile, TenantMembershipRecord[].class)
            );
            List<TenantInviteRecord> loadedInvites = readArrayFile(invitesFile, TenantInviteRecord[].class);
            List<RefreshTokenRecord> loadedRefreshTokens = readArrayFile(refreshTokensFile, RefreshTokenRecord[].class);

            boolean backfilledMemberships = !Files.exists(membershipsFile)
                    && backfillDefaultMemberships(loadedUsers, loadedMemberships);
            delegate.loadSnapshot(new InMemorySecurityCredentialStore.StoreSnapshot(
                    loadedUsers,
                    loadedRevocations,
                    loadedAgents,
                    loadedTenants,
                    loadedMemberships,
                    loadedInvites,
                    loadedRefreshTokens
            ));
            if (backfilledMemberships) {
                persistMembershipsLocked();
            }
        } catch (IOException error) {
            throw new UncheckedIOException("读取本地安全凭据目录失败：" + directory, error);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private List<UserRecord> loadLegacyCompatibleUsers() throws IOException {
        List<UserRecord> list = new ArrayList<>();
        if (!Files.exists(usersFile)) {
            return list;
        }
        JsonNode root = JSON.readTree(Files.readAllBytes(usersFile));
        if (root != null && root.isArray()) {
            for (JsonNode node : root) {
                UserRecord user = parseLegacyCompatibleUser(node);
                if (user != null) {
                    list.add(user);
                }
            }
        }
        return list;
    }

    private static boolean backfillDefaultMemberships(
            List<UserRecord> users,
            List<TenantMembershipRecord> memberships
    ) {
        if (users.isEmpty()) {
            return false;
        }
        Set<String> usersWithMembership = new HashSet<>();
        for (TenantMembershipRecord m : memberships) {
            if (m != null && m.username() != null) {
                usersWithMembership.add(m.username());
            }
        }
        boolean backfilled = false;
        for (UserRecord user : users) {
            if (!usersWithMembership.contains(user.username())) {
                memberships.add(new TenantMembershipRecord(
                        AuthContext.DEFAULT_TENANT_ID,
                        user.username(),
                        user.role(),
                        user.roles(),
                        user.customPermissions(),
                        user.createdAt()
                ));
                backfilled = true;
            }
        }
        return backfilled;
    }

    private <T> List<T> readArrayFile(Path file, Class<T[]> arrayType) throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        T[] loaded = JSON.readValue(Files.readAllBytes(file), arrayType);
        return loaded == null ? List.of() : Arrays.asList(loaded);
    }

    private static UserRecord parseLegacyCompatibleUser(JsonNode node) {
        if (node == null || !node.isObject()) return null;
        String username = node.path("username").asString("");
        if (username.isBlank()) return null;
        String displayName = node.path("displayName").asString(username);
        String role = node.path("role").asString(AuthContext.ROLE_OPERATOR);
        String passwordHash = node.path("passwordHash").asString("");
        boolean enabled = node.path("enabled").asBoolean(true);
        long tokenVersion = node.path("tokenVersion").asLong(1L);
        long createdAt = node.path("createdAt").asLong(0L);
        long updatedAt = node.path("updatedAt").asLong(createdAt);
        Long lastLoginAt = node.hasNonNull("lastLoginAt") ? node.get("lastLoginAt").asLong() : null;
        Long passwordUpdatedAt = node.hasNonNull("passwordUpdatedAt") ? node.get("passwordUpdatedAt").asLong() : null;
        boolean superAdmin = node.has("superAdmin") ? node.get("superAdmin").asBoolean(false) : "admin".equals(username);

        List<String> roles = new ArrayList<>();
        if (node.has("roles") && node.get("roles").isArray()) {
            for (JsonNode r : node.get("roles")) {
                if (r.isString()) roles.add(r.asString());
            }
        }
        List<String> customPermissions = null;
        if (node.has("customPermissions") && node.get("customPermissions").isArray()) {
            customPermissions = new ArrayList<>();
            for (JsonNode p : node.get("customPermissions")) {
                if (p.isString()) customPermissions.add(p.asString());
            }
        }
        String department = node.hasNonNull("department") ? node.get("department").asString() : null;
        String phone = node.hasNonNull("phone") ? node.get("phone").asString() : null;
        boolean mustChangePassword = node.path("mustChangePassword").asBoolean(false);

        return new UserRecord(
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
                superAdmin,
                AuthContext.normalizeRoles(role, roles),
                customPermissions,
                department,
                phone,
                mustChangePassword
        );
    }

    private void persistUsersLocked() { writeAtomically(usersFile, delegate.snapshotUsers()); }
    private void persistRevocationsLocked() { writeAtomically(revocationsFile, delegate.snapshotRevocations()); }
    private void persistAgentsLocked() { writeAtomically(agentsFile, delegate.snapshotAgents()); }
    private void persistTenantsLocked() { writeAtomically(tenantsFile, delegate.snapshotTenants()); }
    private void persistMembershipsLocked() { writeAtomically(membershipsFile, delegate.snapshotMemberships()); }
    private void persistInvitesLocked() { writeAtomically(invitesFile, delegate.snapshotInvites()); }
    private void persistRefreshTokensLocked() { writeAtomically(refreshTokensFile, delegate.snapshotRefreshTokens()); }

    private record PersistUnit(Path target, Object payload) {
        static PersistUnit of(Path target, Object payload) {
            return new PersistUnit(target, payload);
        }
    }

    private void persistBatchLocked(PersistUnit... units) {
        List<Path> stagedTemps = new ArrayList<>(units.length);
        List<Path> targets = new ArrayList<>(units.length);
        List<byte[]> backups = new ArrayList<>(units.length);
        List<Boolean> existedBefore = new ArrayList<>(units.length);
        int committedCount = 0;
        try {
            Files.createDirectories(directory);
            for (PersistUnit unit : units) {
                Path tmp = Files.createTempFile(directory, unit.target().getFileName().toString(), ".tmp");
                stagedTemps.add(tmp);
                Files.write(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(unit.payload()));
                boolean exists = Files.isRegularFile(unit.target());
                existedBefore.add(exists);
                backups.add(exists ? Files.readAllBytes(unit.target()) : null);
                targets.add(unit.target());
            }
            for (int i = 0; i < units.length; i++) {
                moveReplacing(stagedTemps.get(i), targets.get(i));
                committedCount++;
            }
        } catch (IOException | RuntimeException | Error error) {
            for (int i = committedCount - 1; i >= 0; i--) {
                try {
                    if (existedBefore.get(i)) {
                        writeAtomicallyBytes(targets.get(i), backups.get(i));
                    } else {
                        Files.deleteIfExists(targets.get(i));
                    }
                } catch (IOException ignored) {
                    // best-effort rollback
                }
            }
            for (Path tmp : stagedTemps) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // ignore temp cleanup failure
                }
            }
            if (error instanceof IOException ioError) {
                throw new UncheckedIOException("原子写入本地安全凭据目录失败：" + directory, ioError);
            }
            if (error instanceof RuntimeException re) throw re;
            throw (Error) error;
        }
    }

    private void writeAtomically(Path target, Object payload) {
        Path tmp = null;
        try {
            Files.createDirectories(directory);
            tmp = Files.createTempFile(directory, target.getFileName().toString(), ".tmp");
            Files.write(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(payload));
            moveReplacing(tmp, target);
            tmp = null;
        } catch (IOException error) {
            throw new UncheckedIOException("写入本地安全凭据文件失败：" + target, error);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // ignore temp cleanup failure
                }
            }
        }
    }

    private void writeAtomicallyBytes(Path target, byte[] bytes) throws IOException {
        Path tmp = null;
        try {
            tmp = Files.createTempFile(directory, target.getFileName().toString(), ".rollback.tmp");
            Files.write(tmp, bytes);
            moveReplacing(tmp, target);
            tmp = null;
        } finally {
            if (tmp != null) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
