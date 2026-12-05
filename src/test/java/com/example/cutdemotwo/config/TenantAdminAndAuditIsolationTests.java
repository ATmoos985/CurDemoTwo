package com.example.cutdemotwo.config;

import com.example.cutdemotwo.controller.AuditLogController;
import com.example.cutdemotwo.controller.SecurityManagementController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 纯单元测试：验证多租户管理员隔离（用户治理、多租户用户保护、AI Agent 凭证与令牌租户归属）、
 * 审计日志租户隔离（含防伪造 tenantId 查询参数与遗留无 tenantId JSONL 兼容）
 * 以及去重后的 {@link FileSecurityCredentialStore} 全 7 类实体重启重载兼容性。
 */
class TenantAdminAndAuditIsolationTests {
    private static final String TEST_SECRET = "tenant-admin-audit-isolation-test-secret-2026";

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    private static AuthContext.Principal verify(AuthService authService, String token) {
        return authService.verifyToken(token).orElseThrow();
    }

    private static void assertForbidden(Runnable action) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode(), ex.getMessage());
    }

    @Test
    void tenantAdminCannotAccessOrMutateOtherTenantUsersOrGlobalSuperAdmin() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T14:00:00Z"), ZoneOffset.UTC);
        InMemorySecurityCredentialStore store = new InMemorySecurityCredentialStore();
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, store, false);
        SecurityAdminService adminService = new SecurityAdminService(store, authService, clock);
        OperationAuditService auditService = new OperationAuditService(new InMemoryOperationAuditStore(), clock);
        SecurityManagementController controller = new SecurityManagementController(adminService, auditService);

        var platformAdminLogin = authService.authenticate("admin", "admin123").orElseThrow();
        var tenantALogin = authService.registerTenantAndOwner("星辰工坊A", "curtain", "alice_admin", "张厂长", "AlicePass123");
        var tenantBLogin = authService.registerTenantAndOwner("海风工坊B", "board", "bob_admin", "王厂长", "BobPass123");
        String tenantA = tenantALogin.tenantId();
        String tenantB = tenantBLogin.tenantId();

        AuthContext.Principal platformAdmin = verify(authService, platformAdminLogin.token());
        AuthContext.Principal alice = verify(authService, tenantALogin.token());
        AuthContext.Principal bob = verify(authService, tenantBLogin.token());

        // 1. Tenant A ADMIN 只能创建本租户普通操作员，禁止越权创建 ADMIN
        AuthContext.set(alice);
        assertForbidden(() -> controller.createUser(
                new SecurityManagementController.CreateUserRequest("alice_sub_admin", "子管理", "ADMIN", "SubPass123"),
                null
        ));
        var createdAliceStaff = controller.createUser(
                new SecurityManagementController.CreateUserRequest("alice_planner", "A排程员", "PLANNER", "StaffPass123"),
                null
        ).getBody();
        assertNotNull(createdAliceStaff);
        assertFalse(createdAliceStaff.superAdmin());
        assertTrue(store.findTenantMembership(tenantA, "alice_planner").isPresent());
        assertTrue(store.findTenantMembership(AuthContext.DEFAULT_TENANT_ID, "alice_planner").isEmpty());

        // 2. Tenant B ADMIN 创建本租户成员，且严格看不到/改不动 Tenant A 或 default 成员
        AuthContext.set(bob);
        controller.createUser(
                new SecurityManagementController.CreateUserRequest("bob_op", "B裁床员", "OPERATOR", "BobOpPass123"),
                null
        );

        List<String> bobVisibleUsers = adminService.listUsers().stream()
                .map(SecurityAdminService.UserAccountView::username)
                .toList();
        assertEquals(List.of("bob_admin", "bob_op"), bobVisibleUsers);
        assertTrue(adminService.findUser("alice_planner").isEmpty());
        assertTrue(adminService.findUser("admin").isEmpty());

        // 跨租户任何治理/改密/禁用/强退/删除一律 403
        assertForbidden(() -> adminService.updateUser("alice_planner", "篡改", "OPERATOR"));
        assertForbidden(() -> adminService.updateUserGovernance(
                "alice_planner", "篡改", "WAREHOUSE", List.of("WAREHOUSE"), null, false, null, null));
        assertForbidden(() -> adminService.updateUserStatus("alice_planner", false));
        assertForbidden(() -> adminService.resetUserPassword("alice_planner", "HackPass123", false));
        assertForbidden(() -> adminService.forceLogoutUser("alice_planner"));
        assertForbidden(() -> adminService.deleteUser("alice_planner", "bob_admin"));
        assertForbidden(() -> adminService.updateUserStatus("admin", false));
        assertForbidden(() -> adminService.resetUserPassword("admin", "HackPass123", false));
        assertForbidden(() -> adminService.deleteUser("admin", "bob_admin"));

        // 本租户单租户成员允许完整治理，且同步更新 Tenant B 成员角色（绝不污染 default）
        var updatedBobOp = adminService.updateUserGovernance(
                "bob_op", "B仓储兼裁床", "WAREHOUSE", List.of("WAREHOUSE", "OPERATOR"), null, false, "B车间", "13900002222"
        );
        assertEquals("WAREHOUSE", updatedBobOp.role());
        assertEquals(List.of("WAREHOUSE", "OPERATOR"), store.findTenantMembership(tenantB, "bob_op").orElseThrow().roles());
        assertTrue(store.findTenantMembership(AuthContext.DEFAULT_TENANT_ID, "bob_op").isEmpty());
        assertTrue(adminService.resetUserPassword("bob_op", "BobNewPass123", true) > 1L);
        assertFalse(adminService.updateUserStatus("bob_op", false).enabled());
        assertTrue(adminService.forceLogoutUser("bob_op").tokenVersion() >= 3L);
        adminService.deleteUser("bob_op", "bob_admin");
        assertTrue(store.findUser("bob_op").isEmpty());

        // 3. 多租户用户保护：default 的 planner 通过邀请加入 Tenant A（角色 OPERATOR）
        var invite = authService.createTenantInvite(tenantA, "OPERATOR", "alice_admin", null, 24L);
        authService.acceptTenantInvite(invite.inviteCode(), "planner", null, null, null);

        AuthContext.set(alice);
        var plannerInA = adminService.findUser("planner").orElseThrow();
        assertEquals("OPERATOR", plannerInA.role(), "Tenant A 视图必须展示该用户在 Tenant A 的成员角色");
        assertEquals(List.of(AuthContext.PERM_READ_ONLY, AuthContext.PERM_EXECUTION_WRITE), plannerInA.effectivePermissions());

        // Tenant A 管理员调整多租户用户在 Tenant A 的角色：只更新 Tenant A 成员关系，不破坏 default 角色
        var updatedPlannerInA = adminService.updateUserGovernance(
                "planner", "不应篡改全局昵称", "WAREHOUSE", List.of("WAREHOUSE"), null, false, null, null
        );
        assertEquals("WAREHOUSE", updatedPlannerInA.role());
        assertEquals("WAREHOUSE", store.findTenantMembership(tenantA, "planner").orElseThrow().role());
        assertEquals("PLANNER", store.findTenantMembership(AuthContext.DEFAULT_TENANT_ID, "planner").orElseThrow().role());
        assertEquals("PLANNER", store.findUser("planner").orElseThrow().role());

        // 对跨租户共享账号执行全局禁用/改密/强退/删除一律 403 拒绝
        assertForbidden(() -> adminService.updateUserStatus("planner", false));
        assertForbidden(() -> adminService.resetUserPassword("planner", "CrossHack123", false));
        assertForbidden(() -> adminService.forceLogoutUser("planner"));
        assertForbidden(() -> adminService.deleteUser("planner", "alice_admin"));

        // 4. 平台超级管理员在 default 下可见全平台用户；若切入 Tenant A，则降级为 Tenant A 租户视角
        AuthContext.set(platformAdmin);
        List<String> allUsernames = adminService.listUsers().stream()
                .map(SecurityAdminService.UserAccountView::username)
                .toList();
        assertTrue(allUsernames.containsAll(List.of("admin", "alice_admin", "alice_planner", "bob_admin")));

        var inviteAdminToA = authService.createTenantInvite(tenantA, "ADMIN", "alice_admin", null, 24L);
        var adminInALogin = authService.acceptTenantInvite(inviteAdminToA.inviteCode(), "admin", null, null, null);
        AuthContext.set(verify(authService, adminInALogin.token()));
        List<String> adminInAVisible = adminService.listUsers().stream()
                .map(SecurityAdminService.UserAccountView::username)
                .toList();
        assertTrue(adminInAVisible.contains("alice_admin"));
        assertFalse(adminInAVisible.contains("bob_admin"), "超管切入 Tenant A 后必须锁定在 Tenant A 视图");
    }

    @Test
    void tenantAdminAgentsAreStrictlyIsolatedAndAgentTokensCarryTenantId() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T14:30:00Z"), ZoneOffset.UTC);
        InMemorySecurityCredentialStore store = new InMemorySecurityCredentialStore();
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, store, false);
        SecurityAdminService adminService = new SecurityAdminService(store, authService, clock);
        OperationAuditService auditService = new OperationAuditService(new InMemoryOperationAuditStore(), clock);
        SecurityManagementController controller = new SecurityManagementController(adminService, auditService);

        var platformAdminLogin = authService.authenticate("admin", "admin123").orElseThrow();
        var tenantALogin = authService.registerTenantAndOwner("星辰工坊A", "curtain", "alice_a", "张厂长", "AlicePass123");
        var tenantBLogin = authService.registerTenantAndOwner("海风工坊B", "board", "bob_b", "王厂长", "BobPass123");
        String tenantA = tenantALogin.tenantId();
        String tenantB = tenantBLogin.tenantId();

        AuthContext.Principal platformAdmin = verify(authService, platformAdminLogin.token());
        AuthContext.Principal alice = verify(authService, tenantALogin.token());
        AuthContext.Principal bob = verify(authService, tenantBLogin.token());

        // Tenant A 签发 Agent -> 凭证与 JWT 均绑定 Tenant A
        AuthContext.set(alice);
        var aliceIssued = controller.issueAgent(
                new SecurityManagementController.CreateAgentRequest("A-Agent", List.of("DEMAND_READ", "PLAN_COMPUTE"), "A助手", 24L),
                null
        ).getBody();
        assertNotNull(aliceIssued);
        assertEquals(tenantA, aliceIssued.agent().tenantId());
        assertEquals(tenantA, verify(authService, aliceIssued.token()).tenantId());

        // Tenant B 签发 Agent -> 凭证与 JWT 均绑定 Tenant B
        AuthContext.set(bob);
        var bobIssued = controller.issueAgent(
                new SecurityManagementController.CreateAgentRequest("B-Agent", List.of("DEMAND_READ"), "B助手", 24L),
                null
        ).getBody();
        assertNotNull(bobIssued);
        assertEquals(tenantB, bobIssued.agent().tenantId());
        assertEquals(tenantB, verify(authService, bobIssued.token()).tenantId());

        // Tenant A 仅可见自身 Agent，禁止查看或吊销 Tenant B Agent
        AuthContext.set(alice);
        List<String> aliceAgents = adminService.listAgents().stream()
                .map(SecurityAdminService.AgentCredentialView::agentId)
                .toList();
        assertEquals(List.of(aliceIssued.agent().agentId()), aliceAgents);
        assertTrue(adminService.findAgent(bobIssued.agent().agentId()).isEmpty());
        assertForbidden(() -> adminService.revokeAgent(bobIssued.agent().agentId()));
        ResponseStatusException myRevokeNotFound = assertThrows(ResponseStatusException.class, () ->
                controller.revokeMyAgent(bobIssued.agent().agentId(), new SecurityManagementController.RevokeAgentRequest("跨租户"), null));
        assertEquals(HttpStatus.NOT_FOUND, myRevokeNotFound.getStatusCode());

        // Tenant A 可吊销自身 Agent 且令牌即时失效
        var revokedAlice = adminService.revokeAgent(aliceIssued.agent().agentId());
        assertFalse(revokedAlice.enabled());
        assertEquals(tenantA, revokedAlice.tenantId());
        assertTrue(authService.verifyToken(aliceIssued.token()).isEmpty());

        // 平台超管可见全平台 Agent 并可跨租户吊销
        AuthContext.set(platformAdmin);
        List<String> allAgents = adminService.listAgents().stream()
                .map(SecurityAdminService.AgentCredentialView::agentId)
                .toList();
        assertTrue(allAgents.containsAll(List.of(aliceIssued.agent().agentId(), bobIssued.agent().agentId())));
        assertFalse(adminService.revokeAgent(bobIssued.agent().agentId()).enabled());
    }

    @Test
    void auditLogsEnforceStrictTenantIsolationForInMemoryAndFileStoresAndIgnoreSpoofedQueryParam(@TempDir Path tempDir) throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T15:00:00Z"), ZoneOffset.UTC);
        InMemoryOperationAuditStore memStore = new InMemoryOperationAuditStore();
        FileOperationAuditStore fileStore = new FileOperationAuditStore(tempDir.resolve("audit").toString());

        // 写入一条不含 tenantId 字段的历史遗留 JSONL 记录，验证默认归属 default 且绝不泄漏给其他租户
        Path eventsFile = tempDir.resolve("audit").resolve("events.jsonl");
        String legacyLine = "{\"id\":\"AUD-LEGACY-1\",\"occurredAt\":1700000000000,\"actor\":\"admin\","
                + "\"actorType\":\"USER\",\"actorRole\":\"ADMIN\",\"agentId\":null,\"action\":\"LEGACY_OP\","
                + "\"targetType\":\"SYSTEM\",\"targetId\":\"OLD-1\",\"httpMethod\":\"POST\",\"requestPath\":\"/api/v2/rolls\","
                + "\"outcome\":\"SUCCESS\",\"httpStatus\":200,\"traceId\":\"t0\",\"clientIp\":\"127.0.0.1\",\"detailJson\":null}\n";
        Files.writeString(eventsFile, legacyLine, StandardCharsets.UTF_8);

        AuthContext.Principal superAdmin = new AuthContext.Principal(
                "admin", "超管", AuthContext.ROLE_ADMIN, List.of(AuthContext.ROLE_ADMIN), true,
                AuthContext.ACTOR_USER, null, List.of(), null, 1L, true, AuthContext.ALL_PERMISSIONS, AuthContext.DEFAULT_TENANT_ID
        );
        AuthContext.Principal aliceA = new AuthContext.Principal(
                "alice_a", "A管理员", AuthContext.ROLE_ADMIN, List.of(AuthContext.ROLE_ADMIN), true,
                AuthContext.ACTOR_USER, null, List.of(), null, 1L, false, AuthContext.ALL_PERMISSIONS, "tenant-alpha"
        );
        AuthContext.Principal bobB = new AuthContext.Principal(
                "bob_b", "B管理员", AuthContext.ROLE_ADMIN, List.of(AuthContext.ROLE_ADMIN), true,
                AuthContext.ACTOR_USER, null, List.of(), null, 1L, false, AuthContext.ALL_PERMISSIONS, "tenant-beta"
        );

        for (OperationAuditStore store : List.of(memStore, fileStore)) {
            OperationAuditService auditService = new OperationAuditService(store, clock);
            AuditLogController auditController = new AuditLogController(auditService);

            auditService.record(aliceA, "ROLL_SAVE", "MOTHER_ROLL", "ROLL-A-1", "POST", "/api/v2/rolls", "SUCCESS", 200, "10.0.0.1", Map.of("k", "a"));
            auditService.record(bobB, "ROLL_SAVE", "MOTHER_ROLL", "ROLL-B-1", "POST", "/api/v2/rolls", "SUCCESS", 200, "10.0.0.2", Map.of("k", "b"));
            auditService.record(superAdmin, "ROLL_SAVE", "MOTHER_ROLL", "ROLL-DEF-1", "POST", "/api/v2/rolls", "SUCCESS", 200, "10.0.0.3", Map.of("k", "d"));

            // Tenant A 即使伪造 tenantId=tenant-beta 或 tenantId=default，也只能查到 tenant-alpha
            AuthContext.set(aliceA);
            var spoofedB = auditController.query(null, null, null, null, null, null, null, null, 0, 50, "tenant-beta");
            assertEquals(1L, spoofedB.total());
            assertEquals("ROLL-A-1", spoofedB.items().get(0).targetId());
            assertEquals("tenant-alpha", spoofedB.items().get(0).tenantId());

            var spoofedDef = auditController.query(null, null, null, null, null, null, null, null, 0, 50, "default");
            assertEquals(1L, spoofedDef.total());
            assertEquals("tenant-alpha", spoofedDef.items().get(0).tenantId());

            var directServiceBypass = auditService.query(new OperationAuditStore.AuditQuery(
                    null, null, null, null, null, null, null, null, 0, 50, "tenant-beta"));
            assertEquals(1L, directServiceBypass.total());
            assertEquals("tenant-alpha", directServiceBypass.items().get(0).tenantId());

            // Tenant B 只能查到 tenant-beta
            AuthContext.set(bobB);
            var bobPage = auditController.query(null, null, null, null, null, null, null, null, 0, 50, "tenant-alpha");
            assertEquals(1L, bobPage.total());
            assertEquals("ROLL-B-1", bobPage.items().get(0).targetId());

            // 平台超管可全平台检索，也可按指定租户精确过滤
            AuthContext.set(superAdmin);
            var allPage = auditController.query(null, null, null, null, null, null, null, null, 0, 50, null);
            long expectedTotal = (store == fileStore) ? 4L : 3L;
            assertEquals(expectedTotal, allPage.total());

            var filteredDefault = auditController.query(null, null, null, null, null, null, null, null, 0, 50, "default");
            long expectedDefault = (store == fileStore) ? 2L : 1L;
            assertEquals(expectedDefault, filteredDefault.total());
            assertTrue(filteredDefault.items().stream().allMatch(r -> AuthContext.DEFAULT_TENANT_ID.equals(r.tenantId())));
        }
    }

    @Test
    void fileSecurityCredentialStoreReloadsAllSevenEntityTypesAndLegacyFormats(@TempDir Path tempDir) throws Exception {
        Path secDir = tempDir.resolve("sec");
        Files.createDirectories(secDir);

        // 预埋遗留格式 users.json（缺少 superAdmin/roles 字段）与 agents.json（缺少 tenantId 字段）
        Files.writeString(secDir.resolve("users.json"), """
                [
                  {
                    "username": "legacy_admin",
                    "displayName": "遗留管理员",
                    "role": "ADMIN",
                    "passwordHash": "pbkdf2_sha256$120000$salt$hash",
                    "enabled": true,
                    "tokenVersion": 1,
                    "createdAt": 1000,
                    "updatedAt": 1000
                  }
                ]
                """, StandardCharsets.UTF_8);
        Files.writeString(secDir.resolve("agents.json"), """
                [
                  {
                    "agentId": "AGT-LEGACY-01",
                    "name": "历史Agent",
                    "ownerUsername": "legacy_admin",
                    "scopes": ["DEMAND_READ"],
                    "enabled": true,
                    "tokenVersion": 1,
                    "description": "legacy",
                    "createdAt": 1000,
                    "updatedAt": 1000,
                    "expiresAt": 9999999999999,
                    "revokedAt": null,
                    "lastUsedAt": null
                  }
                ]
                """, StandardCharsets.UTF_8);

        FileSecurityCredentialStore store = new FileSecurityCredentialStore(secDir.toString());

        // 校验遗留加载与默认租户成员自动回填
        assertTrue(store.findUser("legacy_admin").isPresent());
        assertTrue(store.findTenantMembership(AuthContext.DEFAULT_TENANT_ID, "legacy_admin").isPresent());
        assertEquals(AuthContext.DEFAULT_TENANT_ID, store.findAgent("AGT-LEGACY-01").orElseThrow().tenantId());

        // 写入全部 7 类实体
        store.createTenant(new SecurityCredentialStore.TenantRecord(
                "tenant-reload", "重载验证厂", "curtain", "PRO", "ACTIVE", 2000L, 2000L));
        store.createUser(new SecurityCredentialStore.UserRecord(
                "reload_user", "重载员工", AuthContext.ROLE_PLANNER, PasswordHasher.hash("Reload123"),
                true, 1L, 2000L, 2000L, null, 2000L, false, List.of(AuthContext.ROLE_PLANNER), null, "一车间", "13800009999", false));
        store.upsertTenantMembership(new SecurityCredentialStore.TenantMembershipRecord(
                "tenant-reload", "reload_user", AuthContext.ROLE_PLANNER, List.of(AuthContext.ROLE_PLANNER), null, 2000L));
        store.revokeToken(new SecurityCredentialStore.TokenRevocationRecord(
                "jti-reload-1", AuthContext.ACTOR_USER, "reload_user", "LOGOUT", 2100L, 9999999999999L));
        store.createAgent(new SecurityCredentialStore.AgentRecord(
                "AGT-RELOAD-01", "租户Agent", "reload_user", List.of("DEMAND_READ", "PLAN_COMPUTE"),
                true, 1L, "desc", 2000L, 2000L, 9999999999999L, null, null, "tenant-reload"));
        store.touchAgentLastUsed("AGT-RELOAD-01", 2500L);
        store.createTenantInvite(new SecurityCredentialStore.TenantInviteRecord(
                "INV-RELOAD-01", "tenant-reload", AuthContext.ROLE_OPERATOR, "reload_user", "op@r.cn", 9999999999999L, null, null, 2000L));
        store.createRefreshToken(new SecurityCredentialStore.RefreshTokenRecord(
                "hash-reload-1", "rjti-1", "reload_user", "tenant-reload", 1L, 2000L, 9999999999999L, null, null));

        // 模拟进程重启：重新实例化并校验全部 7 类实体完整一致
        FileSecurityCredentialStore reloaded = new FileSecurityCredentialStore(secDir.toString());
        assertEquals(2L, reloaded.countUsers());
        assertTrue(reloaded.findTenant("tenant-reload").isPresent());
        assertEquals("重载验证厂", reloaded.findTenant("tenant-reload").orElseThrow().name());
        assertEquals(1, reloaded.listTenantMemberships("tenant-reload").size());
        assertTrue(reloaded.isTokenRevoked("jti-reload-1"));
        assertEquals(1, reloaded.listAgentsByTenant("tenant-reload").size());
        assertEquals(2500L, reloaded.findAgent("AGT-RELOAD-01").orElseThrow().lastUsedAt());
        assertEquals(1, reloaded.listAgentsByTenant(AuthContext.DEFAULT_TENANT_ID).size());
        assertTrue(reloaded.findTenantInvite("INV-RELOAD-01").isPresent());
        assertTrue(reloaded.findRefreshToken("hash-reload-1").isPresent());

        // 验证 revokeAgent 保留 tenantId 且 deleteUser 级联清理成员关系与刷新令牌并持久化
        var revoked = reloaded.revokeAgent("AGT-RELOAD-01", 3000L);
        assertEquals("tenant-reload", revoked.tenantId());
        assertFalse(revoked.enabled());
        reloaded.deleteUser("reload_user");

        FileSecurityCredentialStore reloadedAfterDelete = new FileSecurityCredentialStore(secDir.toString());
        assertTrue(reloadedAfterDelete.findUser("reload_user").isEmpty());
        assertTrue(reloadedAfterDelete.listUserMemberships("reload_user").isEmpty());
        assertTrue(reloadedAfterDelete.findRefreshToken("hash-reload-1").isEmpty());
        assertEquals("tenant-reload", reloadedAfterDelete.findAgent("AGT-RELOAD-01").orElseThrow().tenantId());
        assertFalse(reloadedAfterDelete.findAgent("AGT-RELOAD-01").orElseThrow().enabled());
    }
}
