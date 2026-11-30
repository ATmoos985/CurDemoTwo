package com.example.cutdemotwo;

import com.example.cutdemotwo.business.cutting.SchedulingStudioService;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.config.OperationAuditStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 数字大屏只读聚合（GET /api/v2/overview/summary）与个人 AI Agent 自助凭证管理（/api/v2/auth/my-agents/**）集成测试。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OverviewAndMyAgentsTests {
    private static final String TEST_SECRET = "wave1-overview-my-agents-secret-2026";

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("cutdemo.state.path", () -> temp.resolve("wave1-state.json").toString());
        registry.add("cutdemo.seed-demo-data", () -> false);
        registry.add("cutdemo.auth.enabled", () -> true);
        registry.add("cutdemo.auth.secret", () -> TEST_SECRET);
        registry.add("cutdemo.auth.token-ttl-hours", () -> 4);
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    OperationAuditStore auditStore;

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    private HttpResponse<String> send(String method, String path, Object body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String loginToken(String username, String password) throws Exception {
        var res = send("POST", "/api/v2/auth/login", Map.of("username", username, "password", password), null);
        assertEquals(200, res.statusCode(), res.body());
        return json.readTree(res.body()).get("token").asString();
    }

    @Test
    void overviewSummaryAggregatesReadOnlyForAllFiveRolesAndRejectsAnonymous() throws Exception {
        String adminToken = loginToken("admin", "admin123");
        String plannerToken = loginToken("planner", "planner123");
        String operatorToken = loginToken("operator", "operator123");
        String inspectorToken = loginToken("inspector", "inspector123");
        String warehouseToken = loginToken("warehouse", "warehouse123");

        // 1. 匿名未登录访问 /api/v2/overview/summary 返回 401
        assertEquals(401, send("GET", "/api/v2/overview/summary", null, null).statusCode());

        // 2. 准备业务数据：1 个加急需求族、1 卷 PASSED 母卷、1 卷 PENDING 待检母卷、1 块料头、1 套虚拟卷方案、1 份待审草案
        var taskRes = send("POST", "/api/v2/demand-pool", Map.of(
                "name", "大屏加急订单",
                "materialModel", "TC-OV-01",
                "dimension", "RECT_2D",
                "priority", "URGENT",
                "dueDate", "2026-12-01",
                "demands", List.of(Map.of("id", 1, "name", "前片", "width", 500, "length", 800, "quantity", 4))
        ), plannerToken);
        assertEquals(200, taskRes.statusCode(), taskRes.body());
        String taskId = json.readTree(taskRes.body()).get("id").asString();

        assertEquals(200, send("POST", "/api/v2/rolls", Map.of(
                "rollId", "ROLL-OV-PASSED",
                "rollModel", "TC-OV-01",
                "width", 1800.0,
                "totalLength", 50000.0,
                "usedLength", 0.0,
                "currentRemainingLength", 50000.0,
                "inspectionStatus", "PASSED"
        ), warehouseToken).statusCode());

        assertEquals(200, send("POST", "/api/v2/inspection/rolls", Map.of(
                "rollId", "ROLL-OV-PENDING",
                "rollModel", "TC-OV-01",
                "width", 1800.0,
                "totalLength", 30000.0,
                "usedLength", 0.0,
                "currentRemainingLength", 30000.0,
                "inspectionStatus", "PENDING"
        ), inspectorToken).statusCode());

        assertEquals(200, send("POST", "/api/v2/remnants/register", Map.of(
                "id", "REM-OV-1",
                "width", 800.0,
                "length", 1500.0,
                "location", "A-01",
                "materialBatch", "TC-OV-01",
                "status", "AVAILABLE",
                "sourceRollId", "ROLL-OV-PASSED"
        ), warehouseToken).statusCode());

        var confirmCmd = new SchedulingStudioService.ConfirmSchemeCommand(
                "idem-ov-scheme-1",
                "虚拟卷测试方案",
                "RECT_2D",
                null,
                "s1",
                "紧凑排料",
                taskId,
                "大屏加急订单",
                null,
                "VIRTUAL_ROLL",
                null,
                null,
                "TC-OV-01",
                1800.0,
                2000.0,
                0.0,
                900.0,
                0.0,
                0.0,
                75.0,
                0.8,
                false,
                List.of(new SchedulingStudioService.DemandLineInput(1, "前片", 500, 800, 2, false, null, null, null, null, null)),
                new SchedulingScheme.Layout2DPayload(
                        List.of(
                                new SchedulingScheme.PlacementItem(1, 1, "前片", 0, 0, 500, 800, 0, false, null),
                                new SchedulingScheme.PlacementItem(2, 1, "前片", 500, 0, 500, 800, 0, false, null)
                        ),
                        List.of(), List.of()
                ),
                null
        );
        var confirmRes = send("POST", "/api/v2/schemes/confirm", confirmCmd, plannerToken);
        assertEquals(200, confirmRes.statusCode(), confirmRes.body());

        // 提交工作台试排作业并创建 1 份持久化待审草案
        var jobRes = send("POST", "/api/v2/workbench/tasks/" + taskId + "/plan-jobs", Map.of(
                "materialType", "FREE_CANVAS",
                "widthMm", 1800.0,
                "lengthMm", 3000.0,
                "timeLimitSeconds", 2
        ), plannerToken);
        assertTrue(jobRes.statusCode() == 200 || jobRes.statusCode() == 202, jobRes.body());
        String jobId = json.readTree(jobRes.body()).get("job").get("id").asString();
        String resultId = waitForSucceededResultId(jobId, plannerToken);

        var draftRes = send("POST", "/api/v2/workbench/drafts", Map.of(
                "resultId", resultId,
                "taskId", taskId,
                "materialType", "FREE_CANVAS",
                "note", "大屏待审草案"
        ), plannerToken);
        assertEquals(201, draftRes.statusCode(), draftRes.body());

        // 记录只读接口调用前库存 revision
        long revisionBefore = json.readTree(send("GET", "/api/v2/health", null, null).body()).get("revision").asLong();

        // 3. 5 个已认证角色均可读取 GET /api/v2/overview/summary
        for (String token : List.of(adminToken, plannerToken, operatorToken, inspectorToken, warehouseToken)) {
            var res = send("GET", "/api/v2/overview/summary", null, token);
            assertEquals(200, res.statusCode(), res.body());
            JsonNode body = json.readTree(res.body());
            JsonNode kpis = body.get("kpis");
            assertEquals(1, kpis.get("openTasksCount").asInt());
            assertEquals(2, kpis.get("openOrderPieces").asInt());
            assertEquals(1, kpis.get("urgentTasksCount").asInt());
            assertEquals(1, kpis.get("availableRollsCount").asInt());
            assertEquals(50.0, kpis.get("availableRollLengthM").asDouble(), 0.01);
            assertEquals(1, kpis.get("pendingInspectionRollsCount").asInt());
            assertEquals(1, kpis.get("availableRemnantsCount").asInt());
            assertEquals(1, kpis.get("pendingDraftsCount").asLong());
            assertEquals(1, kpis.get("awaitingRollSchemesCount").asInt());
            assertEquals(1, kpis.get("activeSchemesCount").asInt());
            assertEquals("BALANCED", kpis.get("reconciliationStatus").asString());

            JsonNode workflow = body.get("workflowCounts");
            assertEquals(1, workflow.get("step1OpenTasks").asInt());
            assertEquals(1, workflow.get("step2PendingDrafts").asLong());
            assertEquals(1, workflow.get("step3DeliverableSchemes").asInt());
            assertEquals(1, workflow.get("step4PendingInspectionRolls").asInt());

            JsonNode todo = body.get("todo");
            assertEquals(1, todo.get("openTasksTop10").size());
            assertEquals(taskId, todo.get("openTasksTop10").get(0).get("id").asString());
            assertEquals(1, todo.get("pendingDraftsTop10").size());
            assertEquals(1, todo.get("pendingRollsTop10").size());
            assertEquals("ROLL-OV-PENDING", todo.get("pendingRollsTop10").get(0).get("rollId").asString());
            assertEquals(1, todo.get("activeSchemesTop10").size());

            JsonNode health = body.get("health");
            assertEquals("UP", health.get("storageStatus").asString());
            assertTrue(health.get("available2DEnginesCount").asInt() >= 1);
            assertTrue(health.get("workers").asInt() > 0);
        }

        long revisionAfter = json.readTree(send("GET", "/api/v2/health", null, null).body()).get("revision").asLong();
        assertEquals(revisionBefore, revisionAfter, "GET /api/v2/overview/summary 绝不能修改库存 revision");
    }

    @Test
    void plannerSelfServiceMyAgentsEnforcesOwnershipScopeAuditAndRoleGuards() throws Exception {
        String adminToken = loginToken("admin", "admin123");
        String plannerToken = loginToken("planner", "planner123");
        String operatorToken = loginToken("operator", "operator123");
        String inspectorToken = loginToken("inspector", "inspector123");
        String warehouseToken = loginToken("warehouse", "warehouse123");
        String demoToken = loginToken("demo", "demo123");

        // 创建第二位排产计划员，用于验证跨人隔离与跨人吊销 403
        var createPlanner2 = send("POST", "/api/v2/users", Map.of(
                "username", "planner2",
                "displayName", "二号计划员",
                "role", "PLANNER",
                "password", "planner2pass"
        ), adminToken);
        assertEquals(201, createPlanner2.statusCode(), createPlanner2.body());
        String planner2Token = loginToken("planner2", "planner2pass");

        // 1. 管理员在 /api/v2/agents 签发 admin 归属 Agent；非 ADMIN 访问 /api/v2/agents 仍返回 403
        assertEquals(403, send("GET", "/api/v2/agents", null, plannerToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/agents", Map.of("name", "x", "scopes", List.of("DEMAND_READ")), plannerToken).statusCode());

        var adminIssuedRes = send("POST", "/api/v2/agents", Map.of(
                "name", "管理员全局Agent",
                "scopes", List.of("DEMAND_READ", "INVENTORY_READ"),
                "description", "属于admin"
        ), adminToken);
        assertEquals(201, adminIssuedRes.statusCode(), adminIssuedRes.body());
        String adminAgentId = json.readTree(adminIssuedRes.body()).get("agent").get("agentId").asString();

        // 2. 匿名 401；非 ADMIN/PLANNER（OPERATOR/INSPECTOR/WAREHOUSE/DEMO）访问 /api/v2/auth/my-agents 全部返回 403
        assertEquals(401, send("GET", "/api/v2/auth/my-agents", null, null).statusCode());
        assertEquals(401, send("POST", "/api/v2/auth/my-agents", Map.of("name", "a", "scopes", List.of("DEMAND_READ")), null).statusCode());
        for (String forbiddenToken : List.of(operatorToken, inspectorToken, warehouseToken, demoToken)) {
            assertEquals(403, send("GET", "/api/v2/auth/my-agents", null, forbiddenToken).statusCode());
            assertEquals(403, send("POST", "/api/v2/auth/my-agents",
                    Map.of("name", "越权Agent", "scopes", List.of("DEMAND_READ")), forbiddenToken).statusCode());
            assertEquals(403, send("POST", "/api/v2/auth/my-agents/" + adminAgentId + "/revoke",
                    Map.of("reason", "越权吊销"), forbiddenToken).statusCode());
        }

        // 3. PLANNER 自助签发非允许作用域返回 400（严禁越出只读/计算/草案/建单集合）
        var badScopeRes = send("POST", "/api/v2/auth/my-agents", Map.of(
                "name", "非法作用域Agent",
                "scopes", List.of("INVENTORY_WRITE")
        ), plannerToken);
        assertEquals(400, badScopeRes.statusCode(), badScopeRes.body());

        // 4. PLANNER 自助签发合法个人 Agent
        var plannerIssueRes = send("POST", "/api/v2/auth/my-agents", Map.of(
                "name", "我的排产副驾驶",
                "scopes", List.of("DEMAND_READ", "DEMAND_WRITE", "INVENTORY_READ", "PLAN_COMPUTE", "DRAFT_WRITE"),
                "description", "planner自助签发",
                "ttlHours", 24
        ), plannerToken);
        assertEquals(201, plannerIssueRes.statusCode(), plannerIssueRes.body());
        JsonNode issuedJson = json.readTree(plannerIssueRes.body());
        String plannerAgentId = issuedJson.get("agent").get("agentId").asString();
        String plannerAgentToken = issuedJson.get("token").asString();
        assertEquals("planner", issuedJson.get("agent").get("ownerUsername").asString());
        assertFalse(plannerAgentToken.isBlank());

        // 5. GET /api/v2/auth/my-agents 仅见本人凭证，且不泄露明文 token
        var plannerListRes = send("GET", "/api/v2/auth/my-agents", null, plannerToken);
        assertEquals(200, plannerListRes.statusCode(), plannerListRes.body());
        assertFalse(plannerListRes.body().contains(plannerAgentToken));
        JsonNode plannerItems = json.readTree(plannerListRes.body()).get("items");
        assertEquals(1, plannerItems.size());
        assertEquals(plannerAgentId, plannerItems.get(0).get("agentId").asString());

        var planner2ListRes = send("GET", "/api/v2/auth/my-agents", null, planner2Token);
        assertEquals(200, planner2ListRes.statusCode());
        assertEquals(0, json.readTree(planner2ListRes.body()).get("items").size());

        var adminMyListRes = send("GET", "/api/v2/auth/my-agents", null, adminToken);
        assertEquals(200, adminMyListRes.statusCode());
        JsonNode adminMyItems = json.readTree(adminMyListRes.body()).get("items");
        assertEquals(1, adminMyItems.size());
        assertEquals(adminAgentId, adminMyItems.get(0).get("agentId").asString());

        // 6. 跨人吊销必须返回 403（包括 planner2 吊销 planner 的、planner 吊销 admin 的、admin 走 my-agents 吊销 planner 的）
        assertEquals(403, send("POST", "/api/v2/auth/my-agents/" + plannerAgentId + "/revoke",
                Map.of("reason", "跨人吊销"), planner2Token).statusCode());
        assertEquals(403, send("POST", "/api/v2/auth/my-agents/" + adminAgentId + "/revoke",
                Map.of("reason", "跨人吊销admin"), plannerToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/auth/my-agents/" + plannerAgentId + "/revoke",
                Map.of("reason", "my-agents禁止跨人"), adminToken).statusCode());

        // 7. AI Agent 自身调用 /api/v2/auth/my-agents 返回 403，且仍被硬拦截不可写库存/报工/质检
        assertEquals(403, send("GET", "/api/v2/auth/my-agents", null, plannerAgentToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/auth/my-agents",
                Map.of("name", "自复制", "scopes", List.of("DEMAND_READ")), plannerAgentToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/auth/my-agents/" + plannerAgentId + "/revoke",
                Map.of(), plannerAgentToken).statusCode());
        assertEquals(200, send("GET", "/api/v2/demand-pool", null, plannerAgentToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/schemes/confirm", Map.of(), plannerAgentToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/inventory-receipts", Map.of(), plannerAgentToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/cutting/report-confirm", Map.of(), plannerAgentToken).statusCode());
        assertEquals(403, send("POST", "/api/v2/quality/remnants/REM-1/release", Map.of(), plannerAgentToken).statusCode());

        // 8. 本人自助吊销成功且令牌立即失效（401）
        var selfRevokeRes = send("POST", "/api/v2/auth/my-agents/" + plannerAgentId + "/revoke",
                Map.of("reason", "轮换吊销"), plannerToken);
        assertEquals(200, selfRevokeRes.statusCode(), selfRevokeRes.body());
        JsonNode revokedJson = json.readTree(selfRevokeRes.body());
        assertFalse(revokedJson.get("enabled").asBoolean());
        assertFalse(revokedJson.get("revokedAt").isNull());
        assertEquals(401, send("GET", "/api/v2/demand-pool", null, plannerAgentToken).statusCode());

        // 9. 审计落库验证：签发、跨人拦截、本人吊销均落库且不泄露明文 token
        var issueAudits = auditStore.query(new OperationAuditStore.AuditQuery(
                "planner", null, "MY_AGENT_ISSUE", null, plannerAgentId, "SUCCESS", null, null, 0, 10));
        assertEquals(1L, issueAudits.total());

        var badScopeAudits = auditStore.query(new OperationAuditStore.AuditQuery(
                "planner", null, "MY_AGENT_ISSUE", null, null, "FAILED", null, null, 0, 10));
        assertTrue(badScopeAudits.total() >= 1L);

        var crossDenyAudits = auditStore.query(new OperationAuditStore.AuditQuery(
                "planner2", null, "MY_AGENT_REVOKE", null, plannerAgentId, "FAILED", null, null, 0, 10));
        assertEquals(1L, crossDenyAudits.total());
        assertEquals(403, crossDenyAudits.items().get(0).httpStatus());

        var revokeAudits = auditStore.query(new OperationAuditStore.AuditQuery(
                "planner", null, "MY_AGENT_REVOKE", null, plannerAgentId, "SUCCESS", null, null, 0, 10));
        assertEquals(1L, revokeAudits.total());

        var allAudits = auditStore.query(new OperationAuditStore.AuditQuery(
                null, null, null, null, null, null, null, null, 0, 200));
        assertFalse(json.writeValueAsString(allAudits).contains(plannerAgentToken), "审计日志绝不能泄露 Agent 明文令牌");
    }

    private String waitForSucceededResultId(String jobId, String token) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            var res = send("GET", "/api/v2/optimization-jobs/" + jobId, null, token);
            assertEquals(200, res.statusCode(), res.body());
            JsonNode job = json.readTree(res.body());
            String state = job.get("state").asString();
            if ("SUCCEEDED".equals(state)) {
                String ref = job.get("resultRef").asString();
                int idx = ref.lastIndexOf('/');
                return idx >= 0 ? ref.substring(idx + 1) : ref;
            }
            if ("FAILED".equals(state) || "TIMED_OUT".equals(state) || "CANCELLED".equals(state)) {
                fail("优化作业意外失败: " + res.body());
            }
            Thread.sleep(100L);
        }
        fail("等待优化作业超时: " + jobId);
        return null;
    }
}
