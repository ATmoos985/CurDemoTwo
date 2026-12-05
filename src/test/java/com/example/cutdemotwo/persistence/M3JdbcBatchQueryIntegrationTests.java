package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.business.cutting.CuttingWorkflowService;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.integration.IntegrationService;
import com.example.cutdemotwo.business.model.CutReport;
import com.example.cutdemotwo.business.model.CuttingPlan;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.ExecutionOrder;
import com.example.cutdemotwo.business.model.IntegrationProgress;
import com.example.cutdemotwo.business.model.InventoryEvent;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.PieceDemand;
import com.example.cutdemotwo.business.model.SolveRequest;
import com.example.cutdemotwo.business.model.SolveResponse;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class M3JdbcBatchQueryIntegrationTests {

    @AfterEach
    void cleanupTenant() {
        TenantContext.clear();
    }

    @Test
    void jbB8_jdbcReportBatchSkippedCoverageConservesRollLength() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();

        RemnantService service = new RemnantService(new JdbcInventoryStore(ds), false);
        CuttingWorkflowService workflow = new CuttingWorkflowService(
                new SolverFactory(List.of(new CrossCutSolverService())), service, new ToolpathOptimizerService());

        MotherRollInfo roll = new MotherRollInfo("ROLL-JDBC-B8", "TC-B8", 2000, 5000, 0, 0);
        roll.setInspectionStatus("PASSED");
        service.saveOrUpdateMotherRoll(roll);

        CuttingTask task = service.saveTask(new CuttingTask(
                null, "JDBC同批跳过区间报工", "TC-B8", null, 0,
                List.of(new CuttingTask.Line(1, "裁片", 2000, 2000, 2, false))
        ));

        SolveRequest req1 = new SolveRequest();
        req1.setTaskId(task.id());
        req1.setTaskRevision(task.revision());
        req1.setRollId(roll.getRollId());
        req1.setRollModel("TC-B8");
        req1.setRollW(2000);
        req1.setRollL(2000);
        req1.setTotalRollL(5000);
        req1.setWindowStartY(3000);
        req1.setAllowLongitudinal(false);
        req1.setDemands(List.of(new PieceDemand(1, "裁片", 2000, 2000, 1, false)));
        SolveResponse plan1 = workflow.solve(req1);

        SolveRequest req2 = new SolveRequest();
        req2.setTaskId(task.id());
        req2.setTaskRevision(task.revision());
        req2.setRollId(roll.getRollId());
        req2.setRollModel("TC-B8");
        req2.setRollW(2000);
        req2.setRollL(2000);
        req2.setTotalRollL(5000);
        req2.setWindowStartY(0);
        req2.setAllowLongitudinal(false);
        req2.setDemands(List.of(new PieceDemand(1, "裁片", 2000, 2000, 1, false)));
        SolveResponse plan2 = workflow.solve(req2);

        List<Map<String, Object>> batch = service.reportBatch(List.of(
                new CutReport(plan1.getPlanId(), 2000, 1, List.of(), "A1"),
                new CutReport(plan2.getPlanId(), 2000, 1, List.of(), "A1")
        ), false);
        assertEquals(2, batch.size());

        MotherRollInfo after = service.getMotherRoll(roll.getRollId());
        assertEquals(0.0, after.getCurrentRemainingLength(), 0.001);
        assertEquals(5000.0, after.getUsedLength(), 0.001);
        assertEquals("BALANCED", service.reconcileInventory().get("status"));
    }

    @Test
    void jbP2_taskSummaries50TasksExecutesBatchSqlUnder10Queries() {
        DataSource rawDs = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(rawDs).cleanDisabled(true).load().migrate();

        RemnantService writer = new RemnantService(new JdbcInventoryStore(rawDs), false);
        CuttingWorkflowService workflow = new CuttingWorkflowService(
                new SolverFactory(List.of(new CrossCutSolverService())), writer, new ToolpathOptimizerService());

        MotherRollInfo roll = new MotherRollInfo("ROLL-P2-50", "TC-P2", 2000, 200000, 0, 0);
        roll.setInspectionStatus("PASSED");
        writer.saveOrUpdateMotherRoll(roll);

        List<CuttingTask> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            CuttingTask t = writer.saveTask(new CuttingTask(
                    null, "批量汇总任务-" + i, "TC-P2", "EXT-P2-" + i, 0,
                    List.of(new CuttingTask.Line(1, "主片", 2000, 1000, 3, false))
            ));
            tasks.add(t);
        }

        // 为部分任务创建计划、执行单和已报工记录，确保 4 类表均有冷/热关联数据
        for (int i = 0; i < 10; i++) {
            CuttingTask t = tasks.get(i);
            String targetRollId = roll.getRollId();
            double startY = i * 1000.0;
            double totalRollLen = 200000.0;
            if (i >= 5) {
                targetRollId = "ROLL-P2-EXEC-" + i;
                MotherRollInfo execRoll = new MotherRollInfo(targetRollId, "TC-P2", 2000, 20000, 0, 0);
                execRoll.setInspectionStatus("PASSED");
                writer.saveOrUpdateMotherRoll(execRoll);
                startY = 0.0;
                totalRollLen = 20000.0;
            }
            SolveRequest req = new SolveRequest();
            req.setTaskId(t.id());
            req.setTaskRevision(t.revision());
            req.setRollId(targetRollId);
            req.setRollModel("TC-P2");
            req.setRollW(2000);
            req.setRollL(1000);
            req.setTotalRollL(totalRollLen);
            req.setWindowStartY(startY);
            req.setAllowLongitudinal(false);
            req.setDemands(List.of(new PieceDemand(1, "主片", 2000, 1000, 1, false)));
            SolveResponse plan = workflow.solve(req);
            if (i < 5) {
                workflow.confirm(new CutReport(plan.getPlanId(), 1000, 1, List.of(), "A1"));
            } else {
                ExecutionOrder exec = writer.createExecution(UUID.randomUUID().toString(),
                        new ExecutionOrder.Create(plan.getPlanId(), "工位-01"));
                writer.changeExecution(exec.id(), "release",
                        new ExecutionOrder.Command(UUID.randomUUID().toString(), exec.version(), 600, "下达"));
            }
        }

        List<String> capturedSql = Collections.synchronizedList(new ArrayList<>());
        DataSource spyDs = sqlRecordingDataSource(rawDs, capturedSql);
        RemnantService reader = new RemnantService(new JdbcInventoryStore(spyDs), false);
        capturedSql.clear();

        List<Map<String, Object>> summaries = reader.taskSummaries();
        List<String> summarySql = new ArrayList<>(capturedSql);

        assertEquals(50, summaries.size());
        assertTrue(summarySql.size() <= 10,
                "50 个任务 taskSummaries() SQL 次数必须 <= 10，实际为 " + summarySql.size() + ": " + summarySql);
        for (int i = 0; i < 10; i++) {
            String tid = tasks.get(i).id();
            Map<String, Object> row = summaries.stream()
                    .filter(m -> tid.equals(((CuttingTask) m.get("task")).id()))
                    .findFirst().orElseThrow();
            if (i < 5) {
                assertEquals(1, row.get("completed"));
                assertEquals(1L, row.get("reportCount"));
            } else {
                assertEquals(1, row.get("reserved"));
                assertEquals(2, row.get("availableToPlan"));
            }
        }
    }

    @Test
    void jbP3_validateStreamSummaryBatchLoads100AttemptsInSingleSqlWithTenantIsolation() {
        DataSource rawDs = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(rawDs).cleanDisabled(true).load().migrate();

        JdbcInventoryStore rawStore = new JdbcInventoryStore(rawDs);
        RemnantService service = new RemnantService(rawStore, false);

        // 为 tenant-a 与 tenant-b 分别生成 100 条 outbox 事件（相同 sequence 1..100，不同 eventId）
        TenantContext.runWithTenant("tenant-a", () -> {
            for (int i = 0; i < 100; i++) {
                service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-A-" + i, "MAT-A", 2000, 10000, 0, 0));
            }
        });
        TenantContext.runWithTenant("tenant-b", () -> {
            for (int i = 0; i < 100; i++) {
                service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-B-" + i, "MAT-B", 2000, 10000, 0, 0));
            }
        });

        List<InventoryEvent> eventsA = TenantContext.withTenant("tenant-a", () -> service.outboxPage(0L, 100));
        assertEquals(100, eventsA.size());

        // 构造包含 100 条 attempt 的 IntegrationProgress 并写入 tenant-a 的 delivery store
        JdbcIntegrationDeliveryStore deliveryStore = new JdbcIntegrationDeliveryStore(rawDs);
        List<IntegrationProgress.Attempt> attempts = new ArrayList<>(100);
        for (InventoryEvent ev : eventsA) {
            attempts.add(new IntegrationProgress.Attempt(
                    "req-" + ev.sequence(), null, ev.id(), ev.sequence(), 1,
                    UUID.randomUUID().toString(), System.currentTimeMillis() + 60_000L,
                    "ACKNOWLEDGED", "WMS-" + ev.sequence(), null
            ));
        }
        TenantContext.runWithTenant("tenant-a", () -> deliveryStore.update("wms", cur ->
                new IntegrationDeliveryStore.Change<>(
                        new IntegrationProgress(cur.version(), eventsA.get(0).id(), 100L, attempts),
                        null
                )
        ));

        List<String> capturedSql = Collections.synchronizedList(new ArrayList<>());
        DataSource spyDs = sqlRecordingDataSource(rawDs, capturedSql);
        JdbcInventoryStore spyStore = new JdbcInventoryStore(spyDs);
        RemnantService readerService = new RemnantService(spyStore, false);
        IntegrationService integrationService = new IntegrationService(
                readerService, deliveryStore, spyStore, true, "wms",
                "test-only-integration-token-0123456789", 60
        );

        capturedSql.clear();
        IntegrationService.Page page = TenantContext.withTenant("tenant-a", () -> integrationService.list(0L, 10));
        assertEquals(10, page.items().size());
        assertEquals(100L, page.acknowledgedThrough());

        // 统计 validateStreamSummary 内部对 inventory_outbox 按 sequence IN 查询次数（排除 page 查询的 event_sequence >）
        long batchOutboxQueries = capturedSql.stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> s.contains("from inventory_outbox") && s.contains("event_sequence in"))
                .count();
        long pointOutboxQueries = capturedSql.stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> s.contains("from inventory_outbox") && s.contains("event_sequence = ?"))
                .count();
        assertEquals(1L, batchOutboxQueries, "100 条 attempt 的 validateStreamSummary 必须合并为 1 次 IN (...) 查询: " + capturedSql);
        assertEquals(0L, pointOutboxQueries, "禁止退化为逐条 event_sequence = ? 点查: " + capturedSql);

        // 验证多租户 SQL 隔离：tenant-b 读取到的 seq=1,2 必须是 tenant-b 自己的事件 ID
        List<InventoryEvent> eventsB = TenantContext.withTenant("tenant-b", () -> service.outboxPage(0L, 2));
        Map<Long, InventoryEvent> queriedB = TenantContext.withTenant("tenant-b",
                () -> rawStore.outboxBySequences(List.of(1L, 2L)));
        assertEquals(eventsB.get(0).id(), queriedB.get(1L).id());
        assertNotEquals(eventsA.get(0).id(), queriedB.get(1L).id());
    }

    private static DataSource sqlRecordingDataSource(DataSource delegate, List<String> sqlLog) {
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        Connection conn = (Connection) method.invoke(delegate, args);
                        return wrapConnection(conn, sqlLog);
                    }
                    return method.invoke(delegate, args);
                }
        );
    }

    private static Connection wrapConnection(Connection delegate, List<String> sqlLog) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName()) && args != null && args.length > 0 && args[0] instanceof String sql) {
                        sqlLog.add(sql);
                        return method.invoke(delegate, args);
                    }
                    if ("createStatement".equals(method.getName())) {
                        Statement stmt = (Statement) method.invoke(delegate, args);
                        return Proxy.newProxyInstance(
                                Statement.class.getClassLoader(),
                                new Class<?>[]{Statement.class},
                                (sp, sm, sa) -> {
                                    if (sm.getName().startsWith("execute") && sa != null && sa.length > 0 && sa[0] instanceof String sql) {
                                        sqlLog.add(sql);
                                    }
                                    return sm.invoke(stmt, sa);
                                }
                        );
                    }
                    return method.invoke(delegate, args);
                }
        );
    }
}
