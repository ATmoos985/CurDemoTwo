package com.example.cutdemotwo.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M1 纯单元测试：覆盖 JB-B3（注册/入驻原子性与零成员防回落 default）、
 * JB-B4（多租户成员在 default 内降权/改权即时生效）与 JB-P4（Agent lastUsedAt 60s 节流防抖）。
 */
class M1AuthTenantGovernanceTests {
    private static final String TEST_SECRET = "m1-auth-tenant-governance-secret-2026";

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceMillis(long millis) {
            this.current = this.current.plusMillis(millis);
        }

        void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    @Test
    void orphanedNonSuperAdminUsersCannotFallbackToDefaultInPrimaryAuthVerifyOrSwitch() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T01:00:00Z"));
        InMemorySecurityCredentialStore store = new InMemorySecurityCredentialStore();
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, store, false);

        // 模拟异常/孤立非超管用户（role=ADMIN, superAdmin=false, memberships 为空）
        long nowMs = clock.millis();
        store.createUser(new SecurityCredentialStore.UserRecord(
                "orphan_admin", "孤立管理员", AuthContext.ROLE_ADMIN,
                PasswordHasher.hash("OrphanPass123"), true, 1L,
                nowMs, nowMs, nowMs, nowMs,
                false, List.of(AuthContext.ROLE_ADMIN), null, null, null, false
        ));

        // 1. 严禁在登录时自动加入 default
        assertTrue(authService.authenticate("orphan_admin", "OrphanPass123").isEmpty(),
                "零成员非超管账号严禁登录并自动加入 default");
        assertTrue(store.listUserMemberships("orphan_admin").isEmpty(),
                "登录探测不得为孤立账号补写 default 成员关系");
        assertTrue(store.findTenantMembership(AuthContext.DEFAULT_TENANT_ID, "orphan_admin").isEmpty());

        // 2. 严禁切换工作区到 default，listUserTenants 不得返回 default
        assertThrows(SecurityException.class, () -> authService.switchTenant("orphan_admin", "default"));
        assertTrue(authService.listUserTenants("orphan_admin").isEmpty());

        // 3. 即使持有无 tid 或 tid=default 的已签名令牌，也不得通过 allowLegacyDefaultFallback 进入 default
        String forgedDefaultToken = signRawUserToken(
                "orphan_admin", AuthContext.ROLE_ADMIN, AuthContext.DEFAULT_TENANT_ID,
                1L, clock.instant().plusSeconds(3600).getEpochSecond());
        String forgedLegacyToken = signRawUserToken(
                "orphan_admin", AuthContext.ROLE_ADMIN, null,
                1L, clock.instant().plusSeconds(3600).getEpochSecond());
        assertTrue(authService.verifyToken(forgedDefaultToken).isEmpty());
        assertTrue(authService.verifyToken(forgedLegacyToken).isEmpty());
    }

    @Test
    void fileStoreAtomicRollbackOnMidPersistenceFailureAndLegacyOnlyBackfill(@TempDir Path tempDir) throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T02:00:00Z"));
        Path secDir = tempDir.resolve("sec-atomic");
        FileSecurityCredentialStore fileStore = new FileSecurityCredentialStore(secDir.toString());
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, fileStore, false);

        var reg = authService.registerTenantAndOwner("星河工厂", "curtain", "galaxy_admin", "刘厂长", "Galaxy123");
        var invite = authService.createTenantInvite(reg.tenantId(), AuthContext.ROLE_PLANNER, "galaxy_admin", null, 24L);

        // 模拟写入 tenants.json / users.json 后持久化失败：将目标文件替换为同名目录触发 IOException
        Path tenantsFile = secDir.resolve("tenants.json");
        byte[] backupTenants = Files.readAllBytes(tenantsFile);
        Files.delete(tenantsFile);
        Files.createDirectory(tenantsFile);
        try {
            assertThrows(UncheckedIOException.class, () ->
                    authService.registerTenantAndOwner("失败工厂", "board", "failed_owner", "败", "FailPass123"));
            // 内存态与磁盘 reloaded 态均不应残留 failed_owner
            assertTrue(fileStore.findUser("failed_owner").isEmpty());
            assertTrue(fileStore.listUserMemberships("failed_owner").isEmpty());
        } finally {
            Files.deleteIfExists(tenantsFile);
            Files.write(tenantsFile, backupTenants);
        }

        // 验证已有正常用户与邀请码未受破坏
        FileSecurityCredentialStore reloaded = new FileSecurityCredentialStore(secDir.toString());
        assertTrue(reloaded.findUser("failed_owner").isEmpty());
        assertTrue(reloaded.findTenantInvite(invite.inviteCode()).orElseThrow().isUsableAt(clock.millis()));

        // 验证已存在 tenant-memberships.json 时，重启不会把孤立无成员账号自动补录进 default
        reloaded.createUser(new SecurityCredentialStore.UserRecord(
                "post_migration_orphan", "后迁移孤儿", AuthContext.ROLE_ADMIN,
                PasswordHasher.hash("Orphan123"), true, 1L,
                clock.millis(), clock.millis(), clock.millis(), clock.millis(),
                false, List.of(AuthContext.ROLE_ADMIN), null, null, null, false
        ));
        FileSecurityCredentialStore reloadedAgain = new FileSecurityCredentialStore(secDir.toString());
        assertTrue(reloadedAgain.findTenantMembership(AuthContext.DEFAULT_TENANT_ID, "post_migration_orphan").isEmpty(),
                "已存在 tenant-memberships.json 后重启不得把无成员账号自动补入 default");
    }

    @Test
    void multiTenantUserDowngradedInDefaultReflectsMembershipRoleAndPermissionsImmediately() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        InMemorySecurityCredentialStore store = new InMemorySecurityCredentialStore();
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, store, false);
        SecurityAdminService adminService = new SecurityAdminService(store, authService, clock);

        // 创建 default 租户内的非超管管理员 default_mgr，以及租户 A 的管理员 alice_a
        var platformAdmin = authService.authenticate("admin", "admin123").orElseThrow();
        AuthContext.set(authService.verifyToken(platformAdmin.token()).orElseThrow());
        adminService.createUser("default_mgr", "默认区管理员", AuthContext.ROLE_ADMIN, "MgrPass123");

        var tenantALogin = authService.registerTenantAndOwner("晨曦布艺", "curtain", "alice_a", "张厂", "AlicePass123");
        var invite = authService.createTenantInvite(tenantALogin.tenantId(), AuthContext.ROLE_OPERATOR, "alice_a", null, 24L);
        // 让 default 的 planner 加入租户 A，成为跨多租户成员
        authService.acceptTenantInvite(invite.inviteCode(), "planner", null, null, null);

        var oldPlannerLogin = authService.authenticate("planner", "planner123").orElseThrow();
        assertEquals(AuthContext.DEFAULT_TENANT_ID, oldPlannerLogin.tenantId());
        assertEquals(AuthContext.ROLE_PLANNER, oldPlannerLogin.role());

        // 以 default 非超管管理员身份将 planner 在 default 降级为 DEMO（仅保留 READ_ONLY）
        var mgrLogin = authService.authenticate("default_mgr", "MgrPass123").orElseThrow();
        AuthContext.set(authService.verifyToken(mgrLogin.token()).orElseThrow());
        var downgradedView = adminService.updateUserGovernance(
                "planner", "排程计划员", AuthContext.ROLE_DEMO, List.of(AuthContext.ROLE_DEMO), null, false, null, null
        );
        assertEquals(AuthContext.ROLE_DEMO, downgradedView.role());
        assertEquals(List.of(AuthContext.PERM_READ_ONLY), downgradedView.effectivePermissions());

        // 旧访问令牌与旧刷新令牌必须已因 tokenVersion 递增而失效
        assertTrue(authService.verifyToken(oldPlannerLogin.token()).isEmpty());
        assertTrue(authService.refreshSession(oldPlannerLogin.refreshToken()).isEmpty());

        // 重新登录 default、校验 JWT、切换工作区及租户列表视图，必须全部反映 DEMO 与 READ_ONLY
        var newPlannerLogin = authService.authenticate("planner", "planner123").orElseThrow();
        assertEquals(AuthContext.DEFAULT_TENANT_ID, newPlannerLogin.tenantId());
        assertEquals(AuthContext.ROLE_DEMO, newPlannerLogin.role());
        assertEquals(List.of(AuthContext.ROLE_DEMO), newPlannerLogin.roles());
        assertEquals(List.of(AuthContext.PERM_READ_ONLY), newPlannerLogin.permissions());
        assertFalse(newPlannerLogin.superAdmin());

        var verified = authService.verifyToken(newPlannerLogin.token()).orElseThrow();
        assertEquals(AuthContext.ROLE_DEMO, verified.role());
        assertEquals(List.of(AuthContext.PERM_READ_ONLY), verified.permissions());

        var defaultSummary = newPlannerLogin.tenants().stream()
                .filter(t -> AuthContext.DEFAULT_TENANT_ID.equals(t.id()))
                .findFirst().orElseThrow();
        assertEquals(AuthContext.ROLE_DEMO, defaultSummary.role());

        // 切换到租户 A 仍保持 OPERATOR，切回 default 仍为 DEMO
        var inTenantA = authService.switchTenant("planner", tenantALogin.tenantId());
        assertEquals(AuthContext.ROLE_OPERATOR, inTenantA.role());
        var backToDefault = authService.switchTenant("planner", AuthContext.DEFAULT_TENANT_ID);
        assertEquals(AuthContext.ROLE_DEMO, backToDefault.role());
        assertEquals(List.of(AuthContext.PERM_READ_ONLY), backToDefault.permissions());

        // 超级管理员 admin 在 default 仍保有超管全部权限
        var adminVerified = authService.verifyToken(platformAdmin.token()).orElseThrow();
        assertTrue(adminVerified.superAdmin());
        assertEquals(AuthContext.ALL_PERMISSIONS, adminVerified.permissions());
    }

    @Test
    void agentLastUsedTouchIsThrottledWithin60SecondsAcrossInMemoryAndFileStores(@TempDir Path tempDir) {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T04:00:00Z"));
        InMemorySecurityCredentialStore backing = new InMemorySecurityCredentialStore();
        AtomicInteger touchCalls = new AtomicInteger(0);
        SecurityCredentialStore countingStore = new DelegatingCountingStore(backing, touchCalls);

        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, countingStore, false);
        SecurityAdminService adminService = new SecurityAdminService(countingStore, authService, clock);

        var issued = adminService.issueAgent("节流测试Agent", List.of(AuthContext.SCOPE_DEMAND_READ), "perf", 24L, "admin");
        String token = issued.token();

        // 连续 100 次鉴权（间隔每次 500ms，总跨度 49.5s < 60s）仅触发 1 次 touchAgentLastUsed
        long initialTimestamp = clock.millis();
        for (int i = 0; i < 100; i++) {
            assertTrue(authService.verifyToken(token).isPresent());
            if (i < 99) {
                clock.advanceMillis(500L);
            }
        }
        assertEquals(1, touchCalls.get(), "60 秒窗口内 100 次 Agent 请求只能持久化 1 次 last_used_at");
        assertEquals(initialTimestamp, backing.findAgent(issued.agent().agentId()).orElseThrow().lastUsedAt());

        // 再推进到 59.999s 仍不触发
        clock.advanceMillis(initialTimestamp + 59_999L - clock.millis());
        assertTrue(authService.verifyToken(token).isPresent());
        assertEquals(1, touchCalls.get());

        // 推进至 >= 60s 触发第 2 次更新
        clock.advanceMillis(1L);
        long secondTimestamp = clock.millis();
        assertTrue(authService.verifyToken(token).isPresent());
        assertEquals(2, touchCalls.get(), "达到 >=60s 间隔后必须再次更新 last_used_at");
        assertEquals(secondTimestamp, backing.findAgent(issued.agent().agentId()).orElseThrow().lastUsedAt());

        // 同步验证 FileSecurityCredentialStore 配合 AuthService 的磁盘写入也受节流保护
        FileSecurityCredentialStore fileStore = new FileSecurityCredentialStore(tempDir.resolve("file-throttle").toString());
        AuthService fileAuth = new AuthService(true, TEST_SECRET, "", 4, 14, clock, fileStore, false);
        SecurityAdminService fileAdmin = new SecurityAdminService(fileStore, fileAuth, clock);
        var fileAgent = fileAdmin.issueAgent("文件节流Agent", List.of(AuthContext.SCOPE_DEMAND_READ), "perf", 24L, "admin");
        long t0 = clock.millis();
        for (int i = 0; i < 50; i++) {
            assertTrue(fileAuth.verifyToken(fileAgent.token()).isPresent());
            clock.advanceSeconds(1L);
        }
        assertEquals(t0, fileStore.findAgent(fileAgent.agent().agentId()).orElseThrow().lastUsedAt(),
                "50 秒内文件存储上的 lastUsedAt 不应被频繁重写");
    }

    private String signRawUserToken(String sub, String role, String tid, long ver, long expSec) throws Exception {
        String headerB64 = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String tidPart = tid == null ? "" : (",\"tid\":\"" + tid + "\"");
        String payload = "{\"sub\":\"" + sub + "\",\"name\":\"" + sub + "\",\"actorType\":\"USER\",\"role\":\""
                + role + "\"" + tidPart + ",\"ver\":" + ver + ",\"exp\":" + expSec + "}";
        String payloadB64 = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sigB64 = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
        return signingInput + "." + sigB64;
    }

    private static final class DelegatingCountingStore implements SecurityCredentialStore {
        private final SecurityCredentialStore delegate;
        private final AtomicInteger touchCalls;

        DelegatingCountingStore(SecurityCredentialStore delegate, AtomicInteger touchCalls) {
            this.delegate = delegate;
            this.touchCalls = touchCalls;
        }

        @Override
        public void touchAgentLastUsed(String agentId, long usedAt) {
            touchCalls.incrementAndGet();
            delegate.touchAgentLastUsed(agentId, usedAt);
        }

        @Override public long countUsers() { return delegate.countUsers(); }
        @Override public Optional<UserRecord> findUser(String username) { return delegate.findUser(username); }
        @Override public List<UserRecord> listUsers() { return delegate.listUsers(); }
        @Override public void createUserIfAbsent(UserRecord user) { delegate.createUserIfAbsent(user); }
        @Override public UserRecord createUser(UserRecord user) { return delegate.createUser(user); }
        @Override public UserRecord updateUserGovernance(String u, String d, String r, List<String> rs, List<String> cp, String dept, String ph, long ts) { return delegate.updateUserGovernance(u, d, r, rs, cp, dept, ph, ts); }
        @Override public UserRecord updateUserStatus(String u, boolean e, long ts) { return delegate.updateUserStatus(u, e, ts); }
        @Override public UserRecord updatePassword(String u, String h, boolean m, long ts) { return delegate.updatePassword(u, h, m, ts); }
        @Override public UserRecord bumpTokenVersion(String u, long ts) { return delegate.bumpTokenVersion(u, ts); }
        @Override public void deleteUser(String u) { delegate.deleteUser(u); }
        @Override public void ensureSuperAdminFlag(String u, long ts) { delegate.ensureSuperAdminFlag(u, ts); }
        @Override public void touchUserLastLogin(String u, long ts) { delegate.touchUserLastLogin(u, ts); }
        @Override public void revokeToken(TokenRevocationRecord r) { delegate.revokeToken(r); }
        @Override public boolean isTokenRevoked(String jti) { return delegate.isTokenRevoked(jti); }
        @Override public int purgeExpiredRevocations(long nowEpochMs) { return delegate.purgeExpiredRevocations(nowEpochMs); }
        @Override public Optional<AgentRecord> findAgent(String id) { return delegate.findAgent(id); }
        @Override public List<AgentRecord> listAgents() { return delegate.listAgents(); }
        @Override public List<AgentRecord> listAgentsByTenant(String t) { return delegate.listAgentsByTenant(t); }
        @Override public AgentRecord createAgent(AgentRecord a) { return delegate.createAgent(a); }
        @Override public AgentRecord revokeAgent(String id, long ts) { return delegate.revokeAgent(id, ts); }
        @Override public Optional<TenantRecord> findTenant(String id) { return delegate.findTenant(id); }
        @Override public List<TenantRecord> listTenants() { return delegate.listTenants(); }
        @Override public TenantRecord createTenant(TenantRecord t) { return delegate.createTenant(t); }
        @Override public void createTenantIfAbsent(TenantRecord t) { delegate.createTenantIfAbsent(t); }
        @Override public Optional<TenantMembershipRecord> findTenantMembership(String t, String u) { return delegate.findTenantMembership(t, u); }
        @Override public List<TenantMembershipRecord> listUserMemberships(String u) { return delegate.listUserMemberships(u); }
        @Override public List<TenantMembershipRecord> listTenantMemberships(String t) { return delegate.listTenantMemberships(t); }
        @Override public TenantMembershipRecord upsertTenantMembership(TenantMembershipRecord m) { return delegate.upsertTenantMembership(m); }
        @Override public void ensureTenantMembership(TenantMembershipRecord m) { delegate.ensureTenantMembership(m); }
        @Override public TenantInviteRecord createTenantInvite(TenantInviteRecord i) { return delegate.createTenantInvite(i); }
        @Override public Optional<TenantInviteRecord> findTenantInvite(String c) { return delegate.findTenantInvite(c); }
        @Override public List<TenantInviteRecord> listTenantInvites(String t) { return delegate.listTenantInvites(t); }
        @Override public TenantInviteRecord consumeTenantInvite(String c, String u, long ts) { return delegate.consumeTenantInvite(c, u, ts); }
        @Override public TenantRegistrationResult registerTenantAndOwner(UserRecord u, TenantRecord t, TenantMembershipRecord m) { return delegate.registerTenantAndOwner(u, t, m); }
        @Override public TenantInviteAcceptanceResult acceptTenantInviteForExistingUser(String c, String u, long ts) { return delegate.acceptTenantInviteForExistingUser(c, u, ts); }
        @Override public TenantInviteAcceptanceResult acceptTenantInviteForNewUser(String c, String u, String d, String h, long ts) { return delegate.acceptTenantInviteForNewUser(c, u, d, h, ts); }
        @Override public TenantRecord createTenantWithMembership(TenantRecord t, TenantMembershipRecord m) { return delegate.createTenantWithMembership(t, m); }
        @Override public UserRecord createUserWithMembership(UserRecord u, TenantMembershipRecord m) { return delegate.createUserWithMembership(u, m); }
        @Override public RefreshTokenRecord createRefreshToken(RefreshTokenRecord r) { return delegate.createRefreshToken(r); }
        @Override public Optional<RefreshTokenRecord> findRefreshToken(String h) { return delegate.findRefreshToken(h); }
        @Override public RefreshRotationOutcome rotateRefreshToken(String o, RefreshTokenRecord r, long ts) { return delegate.rotateRefreshToken(o, r, ts); }
        @Override public int revokeRefreshToken(String h, long ts) { return delegate.revokeRefreshToken(h, ts); }
        @Override public int revokeAllRefreshTokensForUser(String u, long ts) { return delegate.revokeAllRefreshTokensForUser(u, ts); }
        @Override public int purgeExpiredRefreshTokens(long ts) { return delegate.purgeExpiredRefreshTokens(ts); }
    }
}
