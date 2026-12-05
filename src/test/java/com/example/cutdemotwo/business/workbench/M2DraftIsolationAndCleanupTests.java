package com.example.cutdemotwo.business.workbench;

import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.EngineResult;
import com.example.cutdemotwo.algorithm.nesting.ICutSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.JavaGuillotineSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.JavaOrthogonalSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.algorithm.slitting.LinearSlittingSolverEngine;
import com.example.cutdemotwo.business.cutting.GlobalPlanningService;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.cutting.SchedulingStudioService;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.business.optimization.OptimizationService;
import com.example.cutdemotwo.contracts.jobs.OptimizationFailure;
import com.example.cutdemotwo.contracts.jobs.OptimizationJob;
import com.example.cutdemotwo.contracts.jobs.OptimizationRequest;
import com.example.cutdemotwo.contracts.jobs.WorkbenchSchemeDraft;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.FileInventoryStore;
import com.example.cutdemotwo.persistence.FileOptimizationJobStore;
import com.example.cutdemotwo.persistence.FileWorkbenchDraftStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class M2DraftIsolationAndCleanupTests {

    @TempDir
    Path temp;

    private RemnantService inventory;
    private SolverFactory solvers;
    private OptimizationService optimizationService;
    private FileWorkbenchDraftStore draftStore;
    private MutableClock clock;
    private WorkbenchDraftService draftService;
    private GlobalPlanningService globalPlanningService;
    private MultiMaterialDraftOrchestrationService orchestrationService;

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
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

    @BeforeEach
    void setup() {
        TenantContext.clear();
        inventory = new RemnantService(new FileInventoryStore(temp.resolve("inventory.json").toString()), false);
        ICutSolverEngine unavailablePackingSolverStub = new ICutSolverEngine() {
            @Override public String getEngineType() { return "packingsolver"; }
            @Override public boolean isAvailable() { return false; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("packingsolver", "1", List.of("RECTANGLE"), List.of("GUILLOTINE"),
                        List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem problem) {
                throw new UnsupportedOperationException("stub falls back to javaguillotine");
            }
        };
        solvers = new SolverFactory(List.of(
                new CrossCutSolverService(),
                new JavaGuillotineSolverEngine(),
                new JavaOrthogonalSolverEngine(),
                unavailablePackingSolverStub
        ));
        optimizationService = new OptimizationService(
                solvers,
                new LinearSlittingSolverEngine(),
                new FileOptimizationJobStore(temp.resolve("jobs")),
                2, 16, 200
        );
        draftStore = new FileWorkbenchDraftStore(temp.resolve("drafts"));
        clock = new MutableClock(Instant.parse("2026-12-05T10:00:00Z"));
        draftService = new WorkbenchDraftService(inventory, optimizationService, draftStore, clock);
        globalPlanningService = new GlobalPlanningService(inventory, solvers);
        orchestrationService = new MultiMaterialDraftOrchestrationService(
                inventory, globalPlanningService, optimizationService, draftService
        );
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        if (optimizationService != null) {
            optimizationService.close();
        }
        if (draftStore != null) {
            draftStore.close();
        }
    }

    private void seedRollAndTask(String tenantId, String model, double rollWidth, double pieceW, double pieceH, int qty) {
        TenantContext.runWithTenant(tenantId, () -> {
            MotherRollInfo roll = new MotherRollInfo("ROLL-" + tenantId, model, rollWidth, 8000, 0, 0);
            roll.setInspectionStatus("PASSED");
            inventory.saveOrUpdateMotherRoll(roll);
            inventory.saveTask(new CuttingTask(
                    null, "Task-" + tenantId, model, null, 0,
                    List.of(new CuttingTask.Line(1, "Piece-" + tenantId, pieceW, pieceH, qty, true))
            ));
        });
    }

    private String submit2DResult(String tenantId, String key) throws Exception {
        return TenantContext.withTenant(tenantId, () -> {
            NestingProblem problem = new NestingProblem(
                    "1", "mm",
                    new NestingProblem.Material("M-" + tenantId, NestingProblem.Shape.rectangle(2000, 3000), List.of(), false),
                    List.of(new NestingProblem.Part(1, "P1", NestingProblem.Shape.rectangle(2000, 1000), 2, false)),
                    new NestingProblem.Process("CROSSCUT", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "INPUT_ORDER"),
                    "crosscut", 5
            );
            OptimizationJob job = optimizationService.submit(
                    key,
                    new OptimizationRequest("2.0", "NESTING_2D", "cli-" + tenantId, problem, false, true)
            );
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                OptimizationJob cur = optimizationService.get(job.id());
                if (cur.terminal()) {
                    assertEquals("SUCCEEDED", cur.state());
                    return cur.id();
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ie);
                }
            }
            throw new AssertionError("Job timed out: " + job.id());
        });
    }

    @Test
    void sameIdempotencyKeyAcrossTenantsCreatesIsolatedDraftBatchesAndNeverLeaksPlanResult() throws Exception {
        seedRollAndTask("default", "MOD-DEF", 1500, 300, 300, 1);
        seedRollAndTask("tenant-a", "MOD-A", 1600, 400, 400, 2);
        seedRollAndTask("tenant-b", "MOD-B", 1800, 500, 500, 3);

        String sharedIdemKey = "same-mmb-key-20261205";

        var reqDef = new MultiMaterialDraftOrchestrationService.MultiMaterialDraftBatchRequest(
                null, "MOD-DEF", null, null, false, null, null, null, null, null,
                List.of(new GlobalPlanningService.DemandItem(1, "DefPiece", 300, 300, 1, true, null, null)),
                true, "default batch", 1800L
        );
        var reqA = new MultiMaterialDraftOrchestrationService.MultiMaterialDraftBatchRequest(
                null, "MOD-A", null, null, false, null, null, null, null, null,
                List.of(new GlobalPlanningService.DemandItem(1, "APiece", 400, 400, 2, true, null, null)),
                true, "tenant-a batch", 1800L
        );
        var reqB = new MultiMaterialDraftOrchestrationService.MultiMaterialDraftBatchRequest(
                null, "MOD-B", null, null, false, null, null, null, null, null,
                List.of(new GlobalPlanningService.DemandItem(1, "BPiece", 500, 500, 3, true, null, null)),
                true, "tenant-b batch", 1800L
        );

        var resDef = orchestrationService.createMultiMaterialDrafts(reqDef, sharedIdemKey, "op-def");
        var resA = TenantContext.withTenant("tenant-a",
                () -> orchestrationService.createMultiMaterialDrafts(reqA, sharedIdemKey, "op-a"));
        var resB = TenantContext.withTenant("tenant-b",
                () -> orchestrationService.createMultiMaterialDrafts(reqB, sharedIdemKey, "op-b"));

        // default 租户保持向后兼容的 batchGroupId 派生格式
        byte[] legacyDigest = MessageDigest.getInstance("SHA-256")
                .digest(("mmb-group\0" + sharedIdemKey).getBytes(StandardCharsets.UTF_8));
        String expectedDefaultGroupId = "MMB-" + HexFormat.of().formatHex(legacyDigest)
                .substring(0, 12).toUpperCase(Locale.ROOT);
        assertEquals(expectedDefaultGroupId, resDef.batchGroupId());

        // 非 default 租户各自派生独立 batchGroupId，零重叠
        assertNotEquals(resDef.batchGroupId(), resA.batchGroupId());
        assertNotEquals(resDef.batchGroupId(), resB.batchGroupId());
        assertNotEquals(resA.batchGroupId(), resB.batchGroupId());

        assertEquals(1, resDef.planResult().totalRequestedPieces());
        assertEquals(2, resA.planResult().totalRequestedPieces());
        assertEquals(3, resB.planResult().totalRequestedPieces());

        // 租户 A 重放同幂等键必须命中自身缓存与草案，绝不返回租户 B 的 planResult 或误报 409
        var replayA = TenantContext.withTenant("tenant-a",
                () -> orchestrationService.createMultiMaterialDrafts(reqA, sharedIdemKey, "op-a"));
        assertEquals(resA.batchGroupId(), replayA.batchGroupId());
        assertEquals(2, replayA.planResult().totalRequestedPieces());
        assertEquals("MOD-A", replayA.planResult().materialModel());

        // 租户 A 使用同幂等键但篡改参数必须返回 409
        var modifiedA = new MultiMaterialDraftOrchestrationService.MultiMaterialDraftBatchRequest(
                null, "MOD-A", null, null, false, null, null, null, null, null,
                List.of(new GlobalPlanningService.DemandItem(1, "APiece", 400, 400, 2, true, null, null)),
                true, "tampered note", 1800L
        );
        OptimizationFailure conflictA = assertThrows(OptimizationFailure.class,
                () -> TenantContext.withTenant("tenant-a",
                        () -> orchestrationService.createMultiMaterialDrafts(modifiedA, sharedIdemKey, "op-a")));
        assertEquals(409, conflictA.status);
        assertEquals("IDEMPOTENCY_CONFLICT", conflictA.code);

        // 冷重启实例（无 idempotencyCache，且禁止重新规划）跨租户重放依然严格隔离
        GlobalPlanningService forbidReplan = new GlobalPlanningService(inventory, solvers) {
            @Override
            public MultiMaterialPlanResult planMultiMaterial(MultiMaterialPlanRequest request) {
                throw new AssertionError("冷重放不得触发实时规划");
            }
        };
        var coldService = new MultiMaterialDraftOrchestrationService(
                inventory, forbidReplan, optimizationService, draftService
        );
        var coldReplayA = TenantContext.withTenant("tenant-a",
                () -> coldService.createMultiMaterialDrafts(reqA, sharedIdemKey, "op-a"));
        var coldReplayB = TenantContext.withTenant("tenant-b",
                () -> coldService.createMultiMaterialDrafts(reqB, sharedIdemKey, "op-b"));
        assertEquals(resA.batchGroupId(), coldReplayA.batchGroupId());
        assertEquals(2, coldReplayA.planResult().placedByRoll());
        assertEquals(resB.batchGroupId(), coldReplayB.batchGroupId());
        assertEquals(3, coldReplayB.planResult().placedByRoll());
    }

    @Test
    void scheduledCleanupExpiredDraftsCleansAllTenantsAndPreservesTenantContext() throws Exception {
        String resDef = submit2DResult("default", "cleanup-res-def");
        String resA = submit2DResult("tenant-a", "cleanup-res-a");
        String resB = submit2DResult("tenant-b", "cleanup-res-b");

        // 创建各租户草案：分别含已过期（保留期内/超保留期）与未过期条目
        WorkbenchSchemeDraft defExpiredPurge = draftService.createDraft(
                new WorkbenchDraftService.CreateDraftRequest(resDef, null, "C-DEF-1", "FREE_CANVAS", "def exp", 10L));
        WorkbenchSchemeDraft defActive = draftService.createDraft(
                new WorkbenchDraftService.CreateDraftRequest(resDef, null, "C-DEF-2", "FREE_CANVAS", "def act", 86_400L));

        WorkbenchSchemeDraft aExpiredMark = TenantContext.withTenant("tenant-a", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resA, null, "C-A-1", "FREE_CANVAS", "a exp", 10L)));
        WorkbenchSchemeDraft aDiscardedPurge = TenantContext.withTenant("tenant-a", () -> {
            WorkbenchSchemeDraft d = draftService.createDraft(
                    new WorkbenchDraftService.CreateDraftRequest(resA, null, "C-A-2", "FREE_CANVAS", "a disc", 86_400L));
            return draftService.discardDraft(d.draftId(), new WorkbenchDraftService.DiscardDraftRequest("obsolete", "op-a"), "op-a");
        });
        WorkbenchSchemeDraft aActive = TenantContext.withTenant("tenant-a", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resA, null, "C-A-3", "FREE_CANVAS", "a act", 86_400L)));

        WorkbenchSchemeDraft bExpiredMark = TenantContext.withTenant("tenant-b", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resB, null, "C-B-1", "FREE_CANVAS", "b exp", 10L)));
        WorkbenchSchemeDraft bActive = TenantContext.withTenant("tenant-b", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resB, null, "C-B-2", "FREE_CANVAS", "b act", 86_400L)));

        // 推进 30 秒：TTL=10s 的草案均已过期，但尚未超过 168h 保留期；先用 retention=168h 清理应标态 EXPIRED
        clock.advanceSeconds(30);
        TenantContext.clear();
        draftService.scheduledCleanupExpiredDrafts();
        assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId(), "定时清理不得泄漏 ThreadLocal 租户上下文");

        assertEquals(WorkbenchSchemeDraft.STATUS_EXPIRED,
                draftStore.find(defExpiredPurge.draftId()).orElseThrow().status());
        assertEquals(WorkbenchSchemeDraft.STATUS_EXPIRED,
                TenantContext.withTenant("tenant-a", () -> draftStore.find(aExpiredMark.draftId()).orElseThrow().status()));
        assertEquals(WorkbenchSchemeDraft.STATUS_EXPIRED,
                TenantContext.withTenant("tenant-b", () -> draftStore.find(bExpiredMark.draftId()).orElseThrow().status()));

        // 再推进 195 小时（超过 24h TTL + 168h 保留期）：过期与作废草案应跨租户全部物理清除
        clock.advanceSeconds(195L * 3600L);
        // 让 active 草案保持未过期，重设一个新建的 active 草案对比
        WorkbenchSchemeDraft bFreshActive = TenantContext.withTenant("tenant-b", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resB, null, "C-B-FRESH", "FREE_CANVAS", "b fresh", 86_400L)));

        draftService.scheduledCleanupExpiredDrafts();
        assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId());

        assertTrue(draftStore.find(defExpiredPurge.draftId()).isEmpty());
        assertTrue(draftStore.find(defActive.draftId()).isEmpty()); // 86400s=24h < 170h, purged cleanly
        assertTrue(TenantContext.withTenant("tenant-a", () -> draftStore.find(aExpiredMark.draftId()).isEmpty()));
        assertTrue(TenantContext.withTenant("tenant-a", () -> draftStore.find(aDiscardedPurge.draftId()).isEmpty()));
        assertTrue(TenantContext.withTenant("tenant-a", () -> draftStore.find(aActive.draftId()).isEmpty()));
        assertTrue(TenantContext.withTenant("tenant-b", () -> draftStore.find(bExpiredMark.draftId()).isEmpty()));
        assertTrue(TenantContext.withTenant("tenant-b", () -> draftStore.find(bActive.draftId()).isEmpty()));
        assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                TenantContext.withTenant("tenant-b", () -> draftStore.find(bFreshActive.draftId()).orElseThrow().status()));
    }

    @Test
    void scheduledCleanupSkipsStrayAndInvalidTenantDirectoriesWithoutAbortingValidCleanup() throws Exception {
        String resDef = submit2DResult("default", "stray-res-def");
        String resA = submit2DResult("tenant-a", "stray-res-a");

        WorkbenchSchemeDraft defExpired = draftService.createDraft(
                new WorkbenchDraftService.CreateDraftRequest(resDef, null, "STRAY-DEF", "FREE_CANVAS", "def exp", 10L));
        WorkbenchSchemeDraft aExpired = TenantContext.withTenant("tenant-a", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resA, null, "STRAY-A-1", "FREE_CANVAS", "a exp", 10L)));

        // 在 drafts/tenants/ 下注入各类异常/杂散子目录，验证不会中断默认与合法租户清理
        Path tenantsRoot = temp.resolve("drafts").resolve("tenants");
        Files.createDirectories(tenantsRoot.resolve(".tmp"));
        Files.createDirectories(tenantsRoot.resolve("_bak"));
        Files.createDirectories(tenantsRoot.resolve("invalid.dir"));
        Files.createDirectories(tenantsRoot.resolve("TenantMixed"));
        Files.createDirectories(tenantsRoot.resolve("default"));

        assertEquals(List.of("default", "tenant-a"), draftStore.cleanupCandidateTenants());

        clock.advanceSeconds(170L * 3600L);
        WorkbenchSchemeDraft aActive = TenantContext.withTenant("tenant-a", () ->
                draftService.createDraft(new WorkbenchDraftService.CreateDraftRequest(resA, null, "STRAY-A-2", "FREE_CANVAS", "a act", 86_400L)));
        TenantContext.clear();
        assertDoesNotThrow(() -> draftService.scheduledCleanupExpiredDrafts());
        assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId());

        assertTrue(draftStore.find(defExpired.draftId()).isEmpty(), "default 租户过期草案应正常清除");
        assertTrue(TenantContext.withTenant("tenant-a", () -> draftStore.find(aExpired.draftId()).isEmpty()),
                "tenant-a 过期草案应正常清除");
        assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                TenantContext.withTenant("tenant-a", () -> draftStore.find(aActive.draftId()).orElseThrow().status()));
    }

    @Test
    void draftLocksAreScopedByTenantIdSoSameDraftIdNeverContendsAcrossTenants() throws Exception {
        String sharedDraftId = "DFT-SAME-LOCK-01";
        String issued = clock.instant().toString();
        String expires = clock.instant().plusSeconds(1800).toString();
        WorkbenchSchemeDraft draftA = new WorkbenchSchemeDraft(
                sharedDraftId, sharedDraftId, WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                "APR-A", "0".repeat(64), issued, expires, 1800L, true, false, false, List.of(),
                new WorkbenchSchemeDraft.Target("RES-A", "TASK-A", "ROLL-A", "FREE_CANVAS"),
                List.of(), "#/wb", "next", "A", 1L, 1L
        );
        WorkbenchSchemeDraft draftB = new WorkbenchSchemeDraft(
                sharedDraftId, sharedDraftId, WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                "APR-B", "1".repeat(64), issued, expires, 1800L, true, false, false, List.of(),
                new WorkbenchSchemeDraft.Target("RES-B", "TASK-B", "ROLL-B", "FREE_CANVAS"),
                List.of(), "#/wb", "next", "B", 1L, 1L
        );
        TenantContext.runWithTenant("tenant-a", () -> draftStore.save(draftA));
        TenantContext.runWithTenant("tenant-b", () -> draftStore.save(draftB));

        CuttingTask taskA = TenantContext.withTenant("tenant-a", () -> inventory.saveTask(new CuttingTask(
                null, "Task-Lock-A", "TC-LOCK", null, 0,
                List.of(new CuttingTask.Line(1, "P", 500, 500, 2, true))
        )));

        CountDownLatch tenantAHoldingLock = new CountDownLatch(1);
        CountDownLatch releaseTenantA = new CountDownLatch(1);
        SchedulingStudioService blockingStudioA = new SchedulingStudioService(inventory, solvers) {
            @Override
            public Map<String, Object> confirmScheme(ConfirmSchemeCommand cmd) {
                tenantAHoldingLock.countDown();
                try {
                    releaseTenantA.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return super.confirmScheme(cmd);
            }
        };

        var cmdA = new SchedulingStudioService.ConfirmSchemeCommand(
                "idem-lock-a-" + UUID.randomUUID(), "Scheme-A", "RECT_2D", "SHORTEN_KIT", "S", "S",
                taskA.id(), taskA.name(), null, "VIRTUAL_ROLL", null, null, taskA.materialModel(),
                1500.0, 1000.0, 0.0, 1000.0, 0.0, 0.0, 33.33, 0.5, true,
                List.of(new SchedulingStudioService.DemandLineInput(1, "P", 500, 500, 2, true, null, null, null, null, null)),
                new SchedulingScheme.Layout2DPayload(
                        List.of(
                                new SchedulingScheme.PlacementItem(1, 1, "P", 0, 0, 500, 500, 0, false, null),
                                new SchedulingScheme.PlacementItem(2, 1, "P", 500, 0, 500, 500, 0, false, null)
                        ),
                        List.of(), List.of()
                ),
                null, null, sharedDraftId
        );

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Map<String, Object>> futureA = pool.submit(() -> TenantContext.withTenant("tenant-a",
                    () -> draftService.confirmSchemeWithDraft(cmdA, blockingStudioA, "op-a")));
            assertTrue(tenantAHoldingLock.await(3, TimeUnit.SECONDS));

            // 租户 A 仍持锁阻塞在 confirmSchemeWithDraft 中，租户 B 对同 draftId 确认必须瞬时完成！
            long t0 = System.nanoTime();
            WorkbenchSchemeDraft confirmedB = TenantContext.withTenant("tenant-b", () ->
                    draftService.confirmDraft(sharedDraftId,
                            new WorkbenchDraftService.ConfirmDraftRequest("SCH-B-01", "op-b"), "op-b"));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertEquals(WorkbenchSchemeDraft.STATUS_CONFIRMED, confirmedB.status());
            assertTrue(elapsedMs < 1_000L, "不同租户同 draftId 锁不得相互阻塞，实际耗时=" + elapsedMs + "ms");

            releaseTenantA.countDown();
            Map<String, Object> outA = futureA.get(5, TimeUnit.SECONDS);
            assertEquals(WorkbenchSchemeDraft.STATUS_CONFIRMED, ((WorkbenchSchemeDraft) outA.get("draft")).status());
        } finally {
            releaseTenantA.countDown();
            pool.shutdownNow();
        }
    }
}
