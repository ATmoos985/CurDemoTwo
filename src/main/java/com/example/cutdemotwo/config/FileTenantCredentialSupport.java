package com.example.cutdemotwo.config;

import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshRotationOutcome;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshRotationStatus;
import com.example.cutdemotwo.config.SecurityCredentialStore.RefreshTokenRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantInviteRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantMembershipRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.TenantRecord;
import com.example.cutdemotwo.config.SecurityCredentialStore.UserRecord;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * File 模式租户、成员关系、邀请码与刷新令牌的持久化辅助类，保持 {@link FileSecurityCredentialStore} 精简可控。
 */
final class FileTenantCredentialSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path directory;
    private final Path tenantsFile;
    private final Path membershipsFile;
    private final Path invitesFile;
    private final Path refreshTokensFile;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, TenantRecord> tenants = new LinkedHashMap<>();
    private final Map<String, TenantMembershipRecord> memberships = new LinkedHashMap<>();
    private final Map<String, TenantInviteRecord> invites = new LinkedHashMap<>();
    private final Map<String, RefreshTokenRecord> refreshTokens = new LinkedHashMap<>();

    FileTenantCredentialSupport(Path directory, Collection<UserRecord> existingUsers) {
        this.directory = directory;
        this.tenantsFile = directory.resolve("tenants.json");
        this.membershipsFile = directory.resolve("tenant-memberships.json");
        this.invitesFile = directory.resolve("tenant-invites.json");
        this.refreshTokensFile = directory.resolve("refresh-tokens.json");
        loadAll(existingUsers);
    }

    Optional<TenantRecord> findTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return Optional.empty();
        String id = AuthContext.normalizeTenantId(tenantId);
        lock.readLock().lock();
        try {
            return Optional.ofNullable(tenants.get(id));
        } finally {
            lock.readLock().unlock();
        }
    }

    List<TenantRecord> listTenants() {
        lock.readLock().lock();
        try {
            return tenants.values().stream()
                    .sorted(Comparator.comparing(TenantRecord::createdAt).thenComparing(TenantRecord::id))
                    .toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    TenantRecord createTenant(TenantRecord tenant) {
        lock.writeLock().lock();
        try {
            if (tenants.containsKey(tenant.id())) {
                throw new IllegalStateException("租户工作区标识已存在：" + tenant.id());
            }
            tenants.put(tenant.id(), tenant);
            persistTenantsLocked();
            return tenant;
        } finally {
            lock.writeLock().unlock();
        }
    }

    void createTenantIfAbsent(TenantRecord tenant) {
        lock.writeLock().lock();
        try {
            if (!tenants.containsKey(tenant.id())) {
                tenants.put(tenant.id(), tenant);
                persistTenantsLocked();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    Optional<TenantMembershipRecord> findTenantMembership(String tenantId, String username) {
        if (tenantId == null || username == null || username.isBlank()) return Optional.empty();
        String key = membershipKey(AuthContext.normalizeTenantId(tenantId), username.trim());
        lock.readLock().lock();
        try {
            return Optional.ofNullable(memberships.get(key));
        } finally {
            lock.readLock().unlock();
        }
    }

    List<TenantMembershipRecord> listUserMemberships(String username) {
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

    List<TenantMembershipRecord> listTenantMemberships(String tenantId) {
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

    TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord membership) {
        lock.writeLock().lock();
        try {
            memberships.put(membershipKey(membership.tenantId(), membership.username()), membership);
            persistMembershipsLocked();
            return membership;
        } finally {
            lock.writeLock().unlock();
        }
    }

    void ensureTenantMembership(TenantMembershipRecord membership) {
        lock.writeLock().lock();
        try {
            String key = membershipKey(membership.tenantId(), membership.username());
            if (!memberships.containsKey(key)) {
                memberships.put(key, membership);
                persistMembershipsLocked();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    TenantInviteRecord createTenantInvite(TenantInviteRecord invite) {
        lock.writeLock().lock();
        try {
            if (invites.containsKey(invite.inviteCode())) {
                throw new IllegalStateException("邀请码已存在：" + invite.inviteCode());
            }
            invites.put(invite.inviteCode(), invite);
            persistInvitesLocked();
            return invite;
        } finally {
            lock.writeLock().unlock();
        }
    }

    Optional<TenantInviteRecord> findTenantInvite(String inviteCode) {
        if (inviteCode == null || inviteCode.isBlank()) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(invites.get(inviteCode.trim()));
        } finally {
            lock.readLock().unlock();
        }
    }

    List<TenantInviteRecord> listTenantInvites(String tenantId) {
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

    TenantInviteRecord consumeTenantInvite(String inviteCode, String usedBy, long nowEpochMs) {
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
            persistInvitesLocked();
            return consumed;
        } finally {
            lock.writeLock().unlock();
        }
    }

    RefreshTokenRecord createRefreshToken(RefreshTokenRecord token) {
        lock.writeLock().lock();
        try {
            refreshTokens.put(token.tokenHash(), token);
            persistRefreshTokensLocked();
            return token;
        } finally {
            lock.writeLock().unlock();
        }
    }

    Optional<RefreshTokenRecord> findRefreshToken(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(refreshTokens.get(tokenHash));
        } finally {
            lock.readLock().unlock();
        }
    }

    RefreshRotationOutcome rotateRefreshToken(String oldTokenHash, RefreshTokenRecord replacement, long nowEpochMs) {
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
                persistRefreshTokensLocked();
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
            persistRefreshTokensLocked();
            return new RefreshRotationOutcome(RefreshRotationStatus.ROTATED, revokedOld, replacement);
        } finally {
            lock.writeLock().unlock();
        }
    }

    int revokeRefreshToken(String tokenHash, long revokedAt) {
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
            persistRefreshTokensLocked();
            return 1;
        } finally {
            lock.writeLock().unlock();
        }
    }

    int revokeAllRefreshTokensForUser(String username, long revokedAt) {
        if (username == null || username.isBlank()) return 0;
        lock.writeLock().lock();
        try {
            int count = revokeAllActiveForUserLocked(username.trim(), revokedAt);
            if (count > 0) {
                persistRefreshTokensLocked();
            }
            return count;
        } finally {
            lock.writeLock().unlock();
        }
    }

    int purgeExpiredRefreshTokens(long nowEpochMs) {
        lock.writeLock().lock();
        try {
            List<String> expired = new ArrayList<>();
            for (var entry : refreshTokens.entrySet()) {
                if (entry.getValue().expiresAt() <= nowEpochMs) {
                    expired.add(entry.getKey());
                }
            }
            if (expired.isEmpty()) return 0;
            expired.forEach(refreshTokens::remove);
            persistRefreshTokensLocked();
            return expired.size();
        } finally {
            lock.writeLock().unlock();
        }
    }

    void deleteUserArtifacts(String username) {
        if (username == null || username.isBlank()) return;
        String clean = username.trim();
        lock.writeLock().lock();
        try {
            boolean mChanged = memberships.entrySet().removeIf(e -> clean.equals(e.getValue().username()));
            if (mChanged) {
                persistMembershipsLocked();
            }
            boolean rChanged = refreshTokens.entrySet().removeIf(e -> clean.equals(e.getValue().username()));
            if (rChanged) {
                persistRefreshTokensLocked();
            }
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

    private void loadAll(Collection<UserRecord> existingUsers) {
        lock.writeLock().lock();
        try {
            Files.createDirectories(directory);
            if (Files.exists(tenantsFile)) {
                TenantRecord[] loaded = JSON.readValue(Files.readAllBytes(tenantsFile), TenantRecord[].class);
                if (loaded != null) {
                    for (TenantRecord item : loaded) {
                        if (item != null && item.id() != null) {
                            tenants.put(item.id(), item);
                        }
                    }
                }
            }
            if (!tenants.containsKey(AuthContext.DEFAULT_TENANT_ID)) {
                tenants.put(AuthContext.DEFAULT_TENANT_ID, new TenantRecord(
                        AuthContext.DEFAULT_TENANT_ID, "默认工作区", null, "ENTERPRISE", "ACTIVE", 0L, 0L
                ));
            }
            if (Files.exists(membershipsFile)) {
                TenantMembershipRecord[] loaded = JSON.readValue(Files.readAllBytes(membershipsFile), TenantMembershipRecord[].class);
                if (loaded != null) {
                    for (TenantMembershipRecord item : loaded) {
                        if (item != null && item.username() != null) {
                            memberships.put(membershipKey(item.tenantId(), item.username()), item);
                        }
                    }
                }
            }
            if (existingUsers != null && !existingUsers.isEmpty()) {
                boolean backfilled = false;
                for (UserRecord user : existingUsers) {
                    boolean hasAny = memberships.values().stream().anyMatch(m -> user.username().equals(m.username()));
                    if (!hasAny) {
                        TenantMembershipRecord def = new TenantMembershipRecord(
                                AuthContext.DEFAULT_TENANT_ID,
                                user.username(),
                                user.role(),
                                user.roles(),
                                user.customPermissions(),
                                user.createdAt()
                        );
                        memberships.put(membershipKey(def.tenantId(), def.username()), def);
                        backfilled = true;
                    }
                }
                if (backfilled) {
                    persistMembershipsLocked();
                }
            }
            if (Files.exists(invitesFile)) {
                TenantInviteRecord[] loaded = JSON.readValue(Files.readAllBytes(invitesFile), TenantInviteRecord[].class);
                if (loaded != null) {
                    for (TenantInviteRecord item : loaded) {
                        if (item != null && item.inviteCode() != null) {
                            invites.put(item.inviteCode(), item);
                        }
                    }
                }
            }
            if (Files.exists(refreshTokensFile)) {
                RefreshTokenRecord[] loaded = JSON.readValue(Files.readAllBytes(refreshTokensFile), RefreshTokenRecord[].class);
                if (loaded != null) {
                    for (RefreshTokenRecord item : loaded) {
                        if (item != null && item.tokenHash() != null) {
                            refreshTokens.put(item.tokenHash(), item);
                        }
                    }
                }
            }
        } catch (IOException error) {
            throw new UncheckedIOException("读取本地租户安全凭据目录失败：" + directory, error);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static String membershipKey(String tenantId, String username) {
        return tenantId + "|" + username;
    }

    private void persistTenantsLocked() {
        writeAtomically(tenantsFile, new ArrayList<>(tenants.values()));
    }

    private void persistMembershipsLocked() {
        writeAtomically(membershipsFile, new ArrayList<>(memberships.values()));
    }

    private void persistInvitesLocked() {
        writeAtomically(invitesFile, new ArrayList<>(invites.values()));
    }

    private void persistRefreshTokensLocked() {
        writeAtomically(refreshTokensFile, new ArrayList<>(refreshTokens.values()));
    }

    private void writeAtomically(Path target, Object payload) {
        try {
            Files.createDirectories(directory);
            Path tmp = Files.createTempFile(directory, target.getFileName().toString(), ".tmp");
            Files.write(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(payload));
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            throw new UncheckedIOException("写入本地租户安全凭据文件失败：" + target, error);
        }
    }
}
