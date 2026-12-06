package com.example.cutdemotwo.business.cutting;

import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.JavaGuillotineSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.business.model.CutReport;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.InventoryLedgerEntry;
import com.example.cutdemotwo.business.model.PieceDemand;
import com.example.cutdemotwo.business.model.QualityDisposition;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.business.model.SolveRequest;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import com.example.cutdemotwo.controller.NestingController;
import com.example.cutdemotwo.controller.StudioWorkflowController;
import com.example.cutdemotwo.persistence.FileInventoryStore;
import com.example.cutdemotwo.persistence.InventoryStore;
import com.example.cutdemotwo.persistence.JdbcInventoryStore;
import com.example.cutdemotwo.persistence.OptimizationTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 复检处置账本守恒、双存储等价性（File vs JDBC H2 MySQL 模式）及纯计算接口零 revision 副作用不变量门禁。
 */
@Tag("mysql-integration")
class ReinspectionDispositionInvariantTests {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();

    private record StoreHarness(InventoryStore store, RemnantService inventory, boolean jdbc) {}

    private StoreHarness createFileHarness() {
        var store = new FileInventoryStore(tempDir.resolve("stock.json").toString());
        var inventory = new RemnantService(store, true);
        return new StoreHarness(store, inventory, false);
    }

    private StoreHarness createJdbcHarness() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).load().migrate();
        var store = new JdbcInventoryStore(ds);
        var inventory = new RemnantService(store, true);
        return new StoreHarness(store, inventory, true);
    }

    private List<InventoryLedgerEntry> readAllLedger(StoreHarness harness) {
        if (!harness.jdbc()) {
            var snapshot = harness.store().load();
            return snapshot == null ? List.of() : snapshot.ledger();
        }
        var entries = new ArrayList<InventoryLedgerEntry>();
        harness.store().streamLedgerEntries(500, entries::addAll);
        return entries;
    }

    private Map<String, Object> runReinspectionScenario(StoreHarness harness) {
        RemnantService inv = harness.inventory();
        inv.voidDefect("ROLL-2026-0920", 3, "跳过工位内预设疵点以聚焦复检账本测试");
        inv.voidDefect("ROLL-2026-0920", 4, "跳过工位内预设疵点以聚焦复检账本测试");

        CuttingTask task = inv.saveTask(new CuttingTask(
                null, "复检账本守恒", "TC涤棉-B2026", "", 0,
                List.of(new CuttingTask.Line(1, "裁片", 2000, 1000, 10, false))
        ));

        var req = new SolveRequest();
        req.setTaskId(task.id());
        req.setTaskRevision(task.revision());
        req.setAllowLongitudinal(false);
        req.setRollL(10000);
        req.setWindowStartY(5000);
        req.setDemands(List.of(new PieceDemand(1, "裁片", 2000, 1000, 10, false)));

        var workflow = new CuttingWorkflowService(
                new SolverFactory(List.of(new CrossCutSolverService())),
                inv,
                new ToolpathOptimizerService()
        );
        var solveResult = workflow.solve(req);
        String planId = solveResult.getPlanId();
        workflow.confirm(new CutReport(planId, 10000, 10, List.of(), "A"));

        int ledgerCountBeforeReinspection = readAllLedger(harness).size();

        // 1. 复检第 1 片转为可用料头，第 2 片直接报废
        QualityDisposition remEvent = inv.disposeQuality(planId, new QualityDisposition.Command(
                "op-rem-" + UUID.randomUUID(), 0, 1, "REMNANT", "破损回收余料", "质检甲",
                new QualityDisposition.Recovery(100, 100, 500, 500, "B-01", "RECOVERABLE")
        ));
        QualityDisposition scrapEvent = inv.disposeQuality(planId, new QualityDisposition.Command(
                "op-scr-" + UUID.randomUUID(), 1, 2, "SCRAP", "严重污损报废", "质检乙", null
        ));

        // 2. 校验库存账本完整性与面积守恒（File 使用全量 reconcile，JDBC 使用流式 reconcileStreaming）
        Map<String, Object> recon = harness.jdbc()
                ? InventoryJournal.reconcileStreaming(harness.store(), harness.store().currentRevision())
                : InventoryJournal.reconcile(harness.store().load());
        assertEquals("BALANCED", recon.get("status"), () -> "对账异常: " + recon);
        assertEquals(List.of(), recon.get("issues"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> areaChecks = (List<Map<String, Object>>) recon.get("areas");
        Map<String, Object> reportArea = areaChecks.stream()
                .filter(a -> planId.equals(a.get("reportId")))
                .findFirst()
                .orElseThrow();
        assertEquals(20.0, ((Number) reportArea.get("consumed")).doubleValue(), 1e-6);
        assertEquals(16.0, ((Number) reportArea.get("qualified")).doubleValue(), 1e-6);
        assertEquals(0.25, ((Number) reportArea.get("recovered")).doubleValue(), 1e-6);
        assertEquals(3.75, ((Number) reportArea.get("otherWasteAndLoss")).doubleValue(), 1e-6);
        assertEquals(0.0, ((Number) reportArea.get("difference")).doubleValue(), 1e-6);

        // 3. 校验增量流水：复检只写 REPORT / DEMAND / REMNANT，严禁生成任何 ROLL 变更流水
        List<InventoryLedgerEntry> allLedger = readAllLedger(harness);
        List<InventoryLedgerEntry> postEntries = allLedger.subList(ledgerCountBeforeReinspection, allLedger.size());
        assertFalse(postEntries.isEmpty());
        assertTrue(postEntries.stream().allMatch(e -> "QUALITY_DISPOSITION".equals(e.eventType())));
        assertTrue(postEntries.stream().noneMatch(e -> "ROLL".equals(e.aggregateType())),
                "复检处置严禁触动 ROLL 聚合账本流水");
        assertTrue(postEntries.stream().anyMatch(e -> "REMNANT".equals(e.aggregateType())
                && remEvent.remnantId().equals(e.aggregateId()) && e.beforeJson() == null));
        assertTrue(postEntries.stream().anyMatch(e -> "REPORT".equals(e.aggregateType())
                && planId.equals(e.aggregateId())));
        assertTrue(postEntries.stream().anyMatch(e -> "DEMAND".equals(e.aggregateType())
                && e.aggregateId().startsWith(task.id() + "/")));

        // 校验序号严格连续
        for (int i = 0; i < allLedger.size(); i++) {
            assertEquals(i + 1L, allLedger.get(i).sequence());
        }

        // 4. 校验撤销料头处置后账本依然 BALANCED，且恢复后净良品增回 1（合计 9 件）
        inv.revokeQualityDisposition(planId, remEvent.id(),
                new RemnantService.RevokeDispositionCommand("revoke-op-" + UUID.randomUUID(), "主管丙", "误判撤销"));
        Map<String, Object> reconAfterRevoke = inv.reconcileInventory();
        assertEquals("BALANCED", reconAfterRevoke.get("status"), () -> "撤销后对账异常: " + reconAfterRevoke);
        assertEquals(List.of(), reconAfterRevoke.get("issues"));

        List<InventoryLedgerEntry> ledgerAfterRevoke = readAllLedger(harness);
        assertTrue(ledgerAfterRevoke.stream().anyMatch(e ->
                "QUALITY_DISPOSITION_REVOKE".equals(e.eventType())
                        && "REMNANT".equals(e.aggregateType())
                        && remEvent.remnantId().equals(e.aggregateId())
                        && !e.reverses().isEmpty()));

        var receiptAfter = inv.getReceipt(planId);
        return Map.of(
                "netFinishedAfterDispose", 8,
                "netFinishedAfterRevoke", receiptAfter.get("netFinishedPieceCount"),
                "netPieceAreaAfterRevoke", receiptAfter.get("netPieceArea"),
                "netRemAreaAfterRevoke", receiptAfter.get("netRemArea"),
                "netWasteAreaAfterRevoke", receiptAfter.get("netWasteArea"),
                "qualityDispositionEventsOnScrap", scrapEvent.command().disposition(),
                "completedQtyAfterRevoke", inv.completedQuantities(task.id()).get("1"),
                "reconcileStatus", reconAfterRevoke.get("status")
        );
    }

    @Test
    void reinspectionConservesLedgerAndMatchesBetweenFileAndJdbcStores() {
        Map<String, Object> fileOutcome = runReinspectionScenario(createFileHarness());
        Map<String, Object> jdbcOutcome = runReinspectionScenario(createJdbcHarness());

        assertEquals(fileOutcome, jdbcOutcome, "File 与 JDBC(H2 MySQL模式) 复检台账与净产出投影必须完全等价");
        assertEquals(9, jdbcOutcome.get("netFinishedAfterRevoke"));
        assertEquals(0.0, ((Number) jdbcOutcome.get("netRemAreaAfterRevoke")).doubleValue(), 1e-6);
        assertEquals(2.0, ((Number) jdbcOutcome.get("netWasteAreaAfterRevoke")).doubleValue(), 1e-6);
        assertEquals(9, jdbcOutcome.get("completedQtyAfterRevoke"));
    }

    @Test
    void solveAndValidateLayoutLeaveInventoryRevisionStrictlyUnchanged() {
        for (StoreHarness harness : List.of(createFileHarness(), createJdbcHarness())) {
            SolverFactory solvers = new SolverFactory(List.of(new CrossCutSolverService(), new JavaGuillotineSolverEngine()));
            var nestingController = new NestingController(solvers);
            var studioService = new SchedulingStudioService(harness.inventory(), solvers, new ToolpathOptimizerService());
            var studioController = new StudioWorkflowController(studioService);

            Long revBefore = harness.store().currentRevision();
            assertNotNull(revBefore);
            int ledgerBefore = readAllLedger(harness).size();

            // 1. 调用 /api/v2/nesting/solve 预览求解
            var problem = new NestingProblem(
                    "1",
                    "mm",
                    new NestingProblem.Material(
                            "PREVIEW-MAT-01",
                            NestingProblem.Shape.rectangle(2000, 3000),
                            List.of(),
                            false
                    ),
                    List.of(new NestingProblem.Part(1, "预览件", NestingProblem.Shape.rectangle(500, 600), 2, false)),
                    new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 0, "MAXIMIZE_PIECE_AREA"),
                    "javaguillotine",
                    5
            );
            ResponseEntity<NestingResult> solveResp = nestingController.solve(json.writeValueAsString(problem));
            assertEquals(200, solveResp.getStatusCode().value());
            assertEquals("FEASIBLE", solveResp.getBody().status());

            // 2. 调用 /api/v2/schemes/validate-layout 纯计算手调校验
            var validateReq = new SchedulingStudioService.ValidateLayoutRequest(
                    2000, 3000, 0, 0, false,
                    "ROLL-2026-0920", null, 0.0, List.of(),
                    List.of(new SchedulingScheme.PlacementItem(
                            1, 1, "手调件", 0, 0, 500, 600, 0, false,
                            NestingProblem.Shape.rectangle(500, 600)
                    )),
                    List.of(new SchedulingStudioService.DemandLineInput(
                            1, "手调件", 500, 600, 1, false, null, null, null, null, null))
            );
            Map<String, Object> validated = studioController.validateLayout(validateReq);
            assertEquals(true, validated.get("feasible"), () -> "合法手调应校验通过: " + validated);

            assertEquals(revBefore, harness.store().currentRevision(),
                    "预览求解与 validate-layout 严禁递增 InventoryStore.currentRevision()");
            assertEquals(ledgerBefore, readAllLedger(harness).size(),
                    "预览求解与 validate-layout 严禁写入任何库存账本流水");
        }
    }
}
