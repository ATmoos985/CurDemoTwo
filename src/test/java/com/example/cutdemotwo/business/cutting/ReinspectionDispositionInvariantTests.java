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
import com.example.cutdemotwo.business.optimization.OptimizationService;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.jobs.OptimizationRequest;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import com.example.cutdemotwo.controller.NestingController;
import com.example.cutdemotwo.controller.StudioWorkflowController;
import com.example.cutdemotwo.persistence.FileInventoryStore;
import com.example.cutdemotwo.persistence.FileOptimizationJobStore;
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

            // 3. 额外校验 validateAdjustment 与 /api/v2/problem-validations（OptimizationService.validate）也不写库存/不改 revision
            var adjResult = solvers.validateAdjustment(problem, List.of(
                    new PlacedPiece(1, "预览件", 0, 0, 500, 600, false, 1)));
            assertEquals("FEASIBLE", adjResult.status());

            var jobStore = new FileOptimizationJobStore(tempDir.resolve("jobs-" + (harness.jdbc() ? "jdbc" : "file")));
            try (var optService = new OptimizationService(
                    solvers,
                    new com.example.cutdemotwo.algorithm.slitting.LinearSlittingSolverEngine(),
                    jobStore, 1, 8, 16)) {
                var check = optService.validate(new OptimizationRequest(
                        "2.0", "NESTING_2D", "PREVIEW-CHECK-01", problem, false, true));
                assertEquals("VALID", check.status());
            }

            assertEquals(revBefore, harness.store().currentRevision(),
                    "validateAdjustment 与 problem-validations 严禁递增 InventoryStore.currentRevision()");
            assertEquals(ledgerBefore, readAllLedger(harness).size(),
                    "validateAdjustment 与 problem-validations 严禁写入任何库存账本流水");
        }
    }

    private Map<String, Object> runPartialFailScrapScenario(StoreHarness harness) {
        RemnantService inv = harness.inventory();
        inv.voidDefect("ROLL-2026-0920", 3, "跳过工位内预设疵点以聚焦部分报工复检");
        inv.voidDefect("ROLL-2026-0920", 4, "跳过工位内预设疵点以聚焦部分报工复检");

        CuttingTask task = inv.saveTask(new CuttingTask(
                null, "部分报工混合判废", "TC涤棉-B2026", "", 0,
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

        // 仅部分实切 6000mm（6 片），其中第 1 片出厂即 REJECTED，第 2..6 片为 QUALIFIED，第 7..10 片为 UNCUT
        List<CutReport.PieceResult> partialRows = List.of(
                new CutReport.PieceResult(1, "REJECTED", "来料边部污损"),
                new CutReport.PieceResult(2, "QUALIFIED", ""),
                new CutReport.PieceResult(3, "QUALIFIED", ""),
                new CutReport.PieceResult(4, "QUALIFIED", ""),
                new CutReport.PieceResult(5, "QUALIFIED", ""),
                new CutReport.PieceResult(6, "QUALIFIED", ""),
                new CutReport.PieceResult(7, "UNCUT", ""),
                new CutReport.PieceResult(8, "UNCUT", ""),
                new CutReport.PieceResult(9, "UNCUT", ""),
                new CutReport.PieceResult(10, "UNCUT", "")
        );
        workflow.confirm(new CutReport(planId, 6000, 5, List.of(), "A", partialRows));

        double rollUsedBefore = inv.getMotherRoll("ROLL-2026-0920").getUsedLength();
        double rollRemBefore = inv.getMotherRoll("ROLL-2026-0920").getCurrentRemainingLength();
        int ledgerBefore = readAllLedger(harness).size();

        // 部分复检判废：第 2 片 QUALIFIED -> SCRAP；第 3 片 QUALIFIED -> REMNANT；第 1 片已 REJECTED -> SCRAP
        QualityDisposition scrapGood = inv.disposeQuality(planId, new QualityDisposition.Command(
                "op-p-scrap-" + UUID.randomUUID(), 0, 2, "SCRAP", "复检判废", "质检甲", null
        ));
        inv.disposeQuality(planId, new QualityDisposition.Command(
                "op-p-rem-" + UUID.randomUUID(), 1, 3, "REMNANT", "局部回收", "质检甲",
                new QualityDisposition.Recovery(100, 100, 500, 500, "B-02", "RECOVERABLE")
        ));
        inv.disposeQuality(planId, new QualityDisposition.Command(
                "op-p-rej-" + UUID.randomUUID(), 2, 1, "SCRAP", "确认原不良品报废", "质检甲", null
        ));

        // 已消耗母卷绝不恢复
        assertEquals(rollUsedBefore, inv.getMotherRoll("ROLL-2026-0920").getUsedLength(), 1e-6);
        assertEquals(rollRemBefore, inv.getMotherRoll("ROLL-2026-0920").getCurrentRemainingLength(), 1e-6);

        // 5 合格片中 2 片改判废/料头 -> 净合格 3 片（第 1 片原已 REJECTED，绝不可重复扣减）
        assertEquals(3, inv.completedQuantities(task.id()).get("1"));
        var receipt = inv.getReceipt(planId);
        assertEquals(3, receipt.get("netFinishedPieceCount"));
        assertEquals(6.0, ((Number) receipt.get("netPieceArea")).doubleValue(), 1e-6);
        assertEquals(0.25, ((Number) receipt.get("netRemArea")).doubleValue(), 1e-6);
        assertEquals(5.75, ((Number) receipt.get("netWasteArea")).doubleValue(), 1e-6);

        Map<String, Object> recon = harness.jdbc()
                ? InventoryJournal.reconcileStreaming(harness.store(), harness.store().currentRevision())
                : InventoryJournal.reconcile(harness.store().load());
        assertEquals("BALANCED", recon.get("status"), () -> "部分判废对账异常: " + recon);
        assertEquals(List.of(), recon.get("issues"));

        List<InventoryLedgerEntry> postEntries = readAllLedger(harness).subList(ledgerBefore, readAllLedger(harness).size());
        assertTrue(postEntries.stream().noneMatch(e -> "ROLL".equals(e.aggregateType())),
                "部分复检判废严禁触动 ROLL 台账");

        // 撤销第 2 片的 SCRAP 处置后净合格恢复为 4，ROLL 依然不变且账本持续 BALANCED
        inv.revokeQualityDisposition(planId, scrapGood.id(),
                new RemnantService.RevokeDispositionCommand("op-p-rev-" + UUID.randomUUID(), "主管乙", "复判合格"));
        assertEquals(4, inv.completedQuantities(task.id()).get("1"));
        assertEquals(rollUsedBefore, inv.getMotherRoll("ROLL-2026-0920").getUsedLength(), 1e-6);
        assertEquals(rollRemBefore, inv.getMotherRoll("ROLL-2026-0920").getCurrentRemainingLength(), 1e-6);

        Map<String, Object> reconAfterRevoke = inv.reconcileInventory();
        assertEquals("BALANCED", reconAfterRevoke.get("status"));
        assertEquals(List.of(), reconAfterRevoke.get("issues"));

        List<InventoryLedgerEntry> allLedger = readAllLedger(harness);
        for (int i = 0; i < allLedger.size(); i++) {
            assertEquals(i + 1L, allLedger.get(i).sequence());
        }

        return Map.of(
                "netFinishedAfterRevoke", inv.getReceipt(planId).get("netFinishedPieceCount"),
                "completedQtyAfterRevoke", inv.completedQuantities(task.id()).get("1"),
                "rollUsed", inv.getMotherRoll("ROLL-2026-0920").getUsedLength(),
                "rollRem", inv.getMotherRoll("ROLL-2026-0920").getCurrentRemainingLength(),
                "reconcileStatus", reconAfterRevoke.get("status")
        );
    }

    @Test
    void partialFailScrapPreservesConsumedRollAndLedgerConservationAcrossFileAndJdbc() {
        Map<String, Object> fileOutcome = runPartialFailScrapScenario(createFileHarness());
        Map<String, Object> jdbcOutcome = runPartialFailScrapScenario(createJdbcHarness());
        assertEquals(fileOutcome, jdbcOutcome, "部分判废在 File 与 JDBC(H2 MySQL模式) 下必须完全一致");
        assertEquals(4, jdbcOutcome.get("netFinishedAfterRevoke"));
        assertEquals(4, jdbcOutcome.get("completedQtyAfterRevoke"));
        assertEquals("BALANCED", jdbcOutcome.get("reconcileStatus"));
    }
}
