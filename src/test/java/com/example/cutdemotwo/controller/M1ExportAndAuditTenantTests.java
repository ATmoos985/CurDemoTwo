package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthSecurityFilter;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.OperationAuditStore;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * M1 控制器层多租户隔离回归测试：
 * <ul>
 *   <li>JB-B1：MockMvc {@code asyncDispatch} 验证 {@code POST /api/v2/exports/batch-zip} 在 MvcAsync 线程恢复并清理 {@link TenantContext} 与 MDC；</li>
 *   <li>JB-B6：验证 {@code AuthController}（register / login / refresh / acceptInvite 及 login 失败锁定路径）审计流水精确归属目标 {@code tenantId}。</li>
 * </ul>
 */
@SpringBootTest
class M1ExportAndAuditTenantTests {
    private static final String SECRET = "m1-export-and-audit-tenant-secret-2026";

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("cutdemo.storage", () -> "file");
        registry.add("cutdemo.state.path", () -> tempDir.resolve("m1-export-audit-state.json").toString());
        registry.add("cutdemo.seed-demo-data", () -> false);
        registry.add("cutdemo.auth.enabled", () -> true);
        registry.add("cutdemo.auth.secret", () -> SECRET);
        registry.add("cutdemo.auth.token-ttl-hours", () -> 4);
    }

    @Autowired
    WebApplicationContext wac;

    @Autowired
    AuthSecurityFilter authSecurityFilter;

    @Autowired
    TenantContextBridgeFilter tenantContextBridgeFilter;

    @Autowired
    RemnantService remnantService;

    @Autowired
    AuthService authService;

    @Autowired
    OperationAuditService auditService;

    @Autowired
    OperationAuditStore auditStore;

    private MockMvc mockMvc;
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void setupMockMvc() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(wac)
                .addFilters(authSecurityFilter, tenantContextBridgeFilter)
                .build();
    }

    @AfterEach
    void cleanup() {
        AuthContext.clear();
        TenantContext.clear();
        MDC.clear();
    }

    @Test
    void batchZipAsyncDispatchIsolatesAndRestoresTenantContextWithoutCrossTenantLeak() throws Exception {
        var regA = authService.registerTenantAndOwner("导出租户A", "curtain", "exp_owner_a", "A主", "ExpPass123");
        var regB = authService.registerTenantAndOwner("导出租户B", "curtain", "exp_owner_b", "B主", "ExpPass123");
        String tenantA = regA.tenantId();
        String tenantB = regB.tenantId();

        // default 与 tenantA 分别存入同 ID 的方案 SCH-SHARED-001，以及仅属于 tenantA 的 SCH-ONLY-A
        TenantContext.runWithTenant(TenantContext.DEFAULT_TENANT_ID, () ->
                remnantService.inWrite("SEED_DEF", "SEED", "TEST", tx -> {
                    tx.putScheme(sample2DScheme("SCH-SHARED-001", "默认工作区方案", 1500.0, 2000.0));
                    return null;
                }));
        TenantContext.runWithTenant(tenantA, () ->
                remnantService.inWrite("SEED_A", "SEED", "TEST", tx -> {
                    tx.putScheme(sample2DScheme("SCH-SHARED-001", "租户A专属方案", 1888.0, 2666.0));
                    tx.putScheme(sample2DScheme("SCH-ONLY-A", "仅A可见方案", 1200.0, 1800.0));
                    return null;
                }));

        // 1. Tenant A 异步流式导出 SCH-SHARED-001 与 SCH-ONLY-A：在 MvcAsync 线程中必须读到 Tenant A 方案而非 404 或 default
        MvcResult asyncStart = mockMvc.perform(post("/api/v2/exports/batch-zip")
                        .header("Authorization", "Bearer " + regA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "schemeIds", List.of("SCH-SHARED-001", "SCH-ONLY-A"),
                                "formats", List.of("dxf_lwpolyline", "ticket_pdf")
                        ))))
                .andExpect(request().asyncStarted())
                .andReturn();

        MvcResult dispatched = mockMvc.perform(asyncDispatch(asyncStart))
                .andExpect(status().isOk())
                .andReturn();

        byte[] zipBytes = dispatched.getResponse().getContentAsByteArray();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }
        assertTrue(entries.containsKey("SCH-SHARED-001/SCH-SHARED-001-dxf_lwpolyline.dxf"));
        assertTrue(entries.containsKey("SCH-ONLY-A/SCH-ONLY-A-dxf_lwpolyline.dxf"));
        assertTrue(entries.containsKey("manifest.json"));
        String sharedDxf = new String(entries.get("SCH-SHARED-001/SCH-SHARED-001-dxf_lwpolyline.dxf"), StandardCharsets.UTF_8);
        assertTrue(sharedDxf.contains("1888") || sharedDxf.contains("2666"),
                "asyncDispatch 必须导出 Tenant A 的 1888x2666 方案，绝不可回落读取 default 的 1500x2000");

        // 2. Tenant B 请求仅存在于 Tenant A 的 SCH-ONLY-A 必须返回 404，绝不跨租户泄漏
        mockMvc.perform(post("/api/v2/exports/batch-zip")
                        .header("Authorization", "Bearer " + regB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "schemeIds", List.of("SCH-ONLY-A"),
                                "formats", List.of("ticket_pdf")
                        ))))
                .andExpect(status().isNotFound());

        assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId());
        assertNull(MDC.get(TenantContextBridgeFilter.MDC_TENANT_KEY));
    }

    @Test
    void authControllerRecordsRegisterInviteLoginRefreshAndLoginFailuresUnderTargetTenantId() throws Exception {
        // 1. 自助注册新租户 -> 审计记录归属新租户
        MvcResult regRes = mockMvc.perform(post("/api/v2/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "tenantName", "审计归属厂",
                                "industryPackId", "curtain",
                                "username", "audit_owner",
                                "displayName", "审计厂长",
                                "password", "AuditPass123"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode regJson = json.readTree(regRes.getResponse().getContentAsString());
        String targetTenantId = regJson.get("tenantId").asString();
        String ownerToken = regJson.get("token").asString();
        String ownerRefresh = regJson.get("refreshToken").asString();

        // 2. 邀请新成员入驻 -> 审计记录归属 targetTenantId
        var invite = authService.createTenantInvite(targetTenantId, AuthContext.ROLE_PLANNER, "audit_owner", null, 24L);
        mockMvc.perform(post("/api/v2/auth/invites/" + invite.inviteCode() + "/accept")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "username", "audit_planner",
                                "displayName", "审计计划员",
                                "password", "AuditPlan123"
                        ))))
                .andExpect(status().isOk());

        // 3. 登录成功、密码错误失败、刷新令牌 -> 审计记录全部归属 targetTenantId
        mockMvc.perform(post("/api/v2/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "audit_owner", "password", "AuditPass123"))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v2/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", "audit_owner", "password", "WrongPassword"))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v2/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("refreshToken", ownerRefresh))))
                .andExpect(status().isOk());

        // 校验这 5 条记录全部精确落入 targetTenantId，而绝不落入 default
        List<OperationAuditStore.AuditRecord> targetRecords = auditStore.query(
                new OperationAuditStore.AuditQuery(null, null, null, null, null, null, null, null, 0, 100, targetTenantId)
        ).items();
        assertTrue(targetRecords.stream().anyMatch(r -> "AUTH_REGISTER".equals(r.action()) && "audit_owner".equals(r.actor())));
        assertTrue(targetRecords.stream().anyMatch(r -> "TENANT_INVITE_ACCEPT".equals(r.action()) && "audit_planner".equals(r.actor())));
        assertTrue(targetRecords.stream().anyMatch(r -> "AUTH_LOGIN".equals(r.action()) && "SUCCESS".equals(r.outcome()) && "audit_owner".equals(r.actor())));
        assertTrue(targetRecords.stream().anyMatch(r -> "AUTH_LOGIN".equals(r.action()) && "FAILED".equals(r.outcome()) && "audit_owner".equals(r.actor())));
        assertTrue(targetRecords.stream().anyMatch(r -> "AUTH_REFRESH".equals(r.action()) && "audit_owner".equals(r.actor())));

        List<OperationAuditStore.AuditRecord> defaultRecords = auditStore.query(
                new OperationAuditStore.AuditQuery(null, null, null, null, null, null, null, null, 0, 100, AuthContext.DEFAULT_TENANT_ID)
        ).items();
        assertFalse(defaultRecords.stream().anyMatch(r ->
                "audit_owner".equals(r.actor()) || "audit_planner".equals(r.actor())),
                "非默认租户认证流水绝不可漏写入 default");

        // 租户管理员通过 OperationAuditService.query 也能完整检索到本租户登录/注册/刷新/入驻流水
        AuthContext.set(authService.verifyToken(ownerToken).orElseThrow());
        OperationAuditStore.AuditPage ownerPage = auditService.query(
                new OperationAuditStore.AuditQuery(null, null, null, null, null, null, null, null, 0, 100, null));
        assertTrue(ownerPage.total() >= 5L);
    }

    private static SchedulingScheme sample2DScheme(String id, String title, double widthMm, double bedLengthMm) {
        return new SchedulingScheme(
                id, "k-" + id, title, "NESTING_2D",
                "SC-1", "STR-1", "2D", "TASK-M1", "M1任务", "EXT-M1",
                "VIRTUAL_ROLL", null, null, "TC-M1",
                widthMm, bedLengthMm, 0.0, 800.0, 0.0, 0.0, 75.0, 0.5,
                1, 1, 0, true, Map.of("1", 1), List.of(), null,
                SchedulingScheme.STATE_READY_TO_CUT, null,
                new SchedulingScheme.Layout2DPayload(
                        List.of(new SchedulingScheme.PlacementItem(
                                1, 1, "P1", 10, 10, 200, 300, 0, false, Shape.rectangle(200, 300))),
                        List.of(), List.of()
                ),
                null, null, "2026-12-06 01:00:00", null, null, null, null
        );
    }
}
