package com.example.cutdemotwo.business.cutting;

import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.JavaGuillotineSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.business.model.CutReport;
import com.example.cutdemotwo.business.model.CuttingPlan;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.ExecutionOrder;
import com.example.cutdemotwo.business.model.InventoryEvent;
import com.example.cutdemotwo.business.model.InventoryLedgerEntry;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.PieceDemand;
import com.example.cutdemotwo.business.model.RemnantStock;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.business.model.SolveRequest;
import com.example.cutdemotwo.business.model.SolveResponse;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.FileInventoryStore;
import com.example.cutdemotwo.persistence.HotColdModels;
import com.example.cutdemotwo.persistence.InventoryConflictException;
import com.example.cutdemotwo.persistence.InventoryDelta;
import com.example.cutdemotwo.persistence.InventorySnapshot;
import com.example.cutdemotwo.persistence.InventoryStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class M3CuttingKernelAndPerfTests {

    @TempDir
    Path tempDir;

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private static SolverFactory solver() {
        return new SolverFactory(List.of(new CrossCutSolverService(), new JavaGuillotineSolverEngine()));
    }

    @Test
    void jbB8_reportBatchInHotColdModeMergesUncommittedKernelReceiptsInSkippedCoverage() {
        HotColdInMemorySpyStore store = new HotColdInMemorySpyStore();
        RemnantService service = new RemnantService(store, false);
        CuttingWorkflowService workflow = new CuttingWorkflowService(solver(), service, new ToolpathOptimizerService());

        MotherRollInfo roll = new MotherRollInfo("ROLL-B8-01", "TC-B8", 2000, 5000, 0, 0);
        roll.setInspectionStatus("PASSED");
        service.saveOrUpdateMotherRoll(roll);

        CuttingTask task = service.saveTask(new CuttingTask(
                null, "跳过区间同批报工", "TC-B8", null, 0,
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
        assertTrue(plan1.isSuccess());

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
        assertTrue(plan2.isSuccess());

        List<Map<String, Object>> batchResults = service.reportBatch(List.of(
                new CutReport(plan1.getPlanId(), 2000, 1, List.of(), "A1"),
                new CutReport(plan2.getPlanId(), 2000, 1, List.of(), "A1")
        ), false);
        assertEquals(2, batchResults.size());

        MotherRollInfo updatedRoll = service.getMotherRoll(roll.getRollId());
        assertEquals(5000.0, updatedRoll.getUsedLength(), 0.001);
        assertEquals(0.0, updatedRoll.getCurrentRemainingLength(), 0.001);
        assertEquals(Map.of("1", 2), service.completedQuantities(task.id()));
    }

    @Test
    void jbB9_confirmSchemeChecksIdempotencyFingerprintAndSurvivesBindRoll() {
        RemnantService inv = new RemnantService(new FileInventoryStore(tempDir.resolve("b9.json").toString()), true);
        SchedulingStudioService studio = new SchedulingStudioService(inv, solver());

        var fam = studio.saveOrMergeDemandFamily(new SchedulingStudioService.SaveDemandFamilyCommand(
                null, null, "B9幂等任务", "TC涤棉-B2026", null, "RECT_2D",
                3000.0, 0.0, 10.0, null, null, null, null, null, null,
                List.of(new SchedulingStudioService.DemandLineInput(1, "主片", 800, 1000, 2, false, null, null, null, null, null))
        ));
        String taskId = (String) fam.get("id");

        SchedulingScheme.Layout2DPayload layout = new SchedulingScheme.Layout2DPayload(
                List.of(new SchedulingScheme.PlacementItem(1, 1, "主片", 0, 0, 800, 1000, 0, false, null)),
                List.of(), List.of()
        );
        SchedulingStudioService.ConfirmSchemeCommand cmd = new SchedulingStudioService.ConfirmSchemeCommand(
                "IDEM-B9-CHECK-01", "虚拟方案", "RECT_2D", "DEFAULT", "JAVA_FAST", "直刀",
                taskId, null, null, "VIRTUAL_ROLL", null, null, "TC涤棉-B2026",
                2000, 1200, null, 1000, 0, 10, 40.0, 0.8, false, null, layout, null
        );
        Map<String, Object> created = studio.confirmScheme(cmd);
        SchedulingScheme scheme = (SchedulingScheme) created.get("scheme");
        assertNotNull(scheme.confirmFingerprint());

        // 同幂等键 + 相同参数 -> 幂等重放成功
        Map<String, Object> replay1 = studio.confirmScheme(cmd);
        assertEquals(scheme.id(), ((SchedulingScheme) replay1.get("scheme")).id());

        // 同幂等键 + 不同参数（修改 pieceGapMm / widthMm）-> 抛 409 InventoryConflictException
        SchedulingStudioService.ConfirmSchemeCommand alteredBeforeBind = new SchedulingStudioService.ConfirmSchemeCommand(
                "IDEM-B9-CHECK-01", "虚拟方案", "RECT_2D", "DEFAULT", "JAVA_FAST", "直刀",
                taskId, null, null, "VIRTUAL_ROLL", null, null, "TC涤棉-B2026",
                2000, 1200, null, 1000, 0, 20, 40.0, 0.8, false, null, layout, null
        );
        assertThrows(InventoryConflictException.class, () -> studio.confirmScheme(alteredBeforeBind));

        // bindRollInTx 会通过 42 参构造器清除 confirmFingerprint 并修改 materialMode/rollId/state
        Map<String, Object> bound = studio.bindRollToScheme(scheme.id(),
                new SchedulingStudioService.BindRollCommand("ROLL-2026-0920", false, null, null, null));
        SchedulingScheme boundScheme = (SchedulingScheme) bound.get("scheme");
        assertEquals(SchedulingScheme.STATE_READY_TO_CUT, boundScheme.state());
        assertNull(boundScheme.confirmFingerprint());

        // bindRoll 后原 cmd 重放必须继续成功（回退比对不可变确认期属性）
        Map<String, Object> replayAfterBind = studio.confirmScheme(cmd);
        assertEquals(scheme.id(), ((SchedulingScheme) replayAfterBind.get("scheme")).id());

        // bindRoll 后若篡改不可变确认期属性（pieceGapMm / placedCount / trimStartMm / allocatedDemands）-> 仍抛 409
        SchedulingStudioService.ConfirmSchemeCommand alteredGapAfterBind = new SchedulingStudioService.ConfirmSchemeCommand(
                "IDEM-B9-CHECK-01", "虚拟方案", "RECT_2D", "DEFAULT", "JAVA_FAST", "直刀",
                taskId, null, null, "VIRTUAL_ROLL", null, null, "TC涤棉-B2026",
                2000, 1200, null, 1000, 0, 25, 40.0, 0.8, false, null, layout, null
        );
        assertThrows(InventoryConflictException.class, () -> studio.confirmScheme(alteredGapAfterBind));

        SchedulingScheme.Layout2DPayload layout2 = new SchedulingScheme.Layout2DPayload(
                List.of(
                        new SchedulingScheme.PlacementItem(1, 1, "主片", 0, 0, 800, 1000, 0, false, null),
                        new SchedulingScheme.PlacementItem(2, 1, "主片", 810, 0, 800, 1000, 0, false, null)
                ),
                List.of(), List.of()
        );
        SchedulingStudioService.ConfirmSchemeCommand alteredPlacedAfterBind = new SchedulingStudioService.ConfirmSchemeCommand(
                "IDEM-B9-CHECK-01", "虚拟方案", "RECT_2D", "DEFAULT", "JAVA_FAST", "直刀",
                taskId, null, null, "VIRTUAL_ROLL", null, null, "TC涤棉-B2026",
                2000, 1200, null, 1000, 0, 10, 80.0, 1.6, false, null, layout2, null
        );
        assertThrows(InventoryConflictException.class, () -> studio.confirmScheme(alteredPlacedAfterBind));
    }

    @Test
    void jbB12_healthStatusProtectedByReadLockUnderConcurrentWritesAndStorageFailure() throws Exception {
        FileInventoryStore fileStore = new FileInventoryStore(tempDir.resolve("b12.json").toString());
        AtomicReference<String> injectedErr = new AtomicReference<>(null);
        InventoryStore store = new InventoryStore() {
            @Override public InventorySnapshot load() { return fileStore.load(); }
            @Override public long save(InventorySnapshot snapshot) { return fileStore.save(snapshot); }
            @Override public String healthCheckError() {
                return injectedErr.get() != null ? injectedErr.get() : fileStore.healthCheckError();
            }
        };
        RemnantService inv = new RemnantService(store, true);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < 2; w++) {
                final int worker = w;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 30; i++) {
                        String id = "REM-B12-" + worker + "-" + i;
                        inv.registerRemnant(new RemnantStock(id, 500, 800, "A-01", "TC涤棉-B2026", "AVAILABLE", "ROLL-2026-0920", false, "并发"));
                        if (i % 2 == 0) inv.scrapRemnant(id, "test");
                    }
                    return null;
                }));
            }
            for (int r = 0; r < 2; r++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 200; i++) {
                        Map<String, Object> status = inv.healthStatus();
                        assertEquals(Boolean.TRUE, status.get("storageHealthy"));
                        assertTrue(((Number) status.get("remnantsInStock")).intValue() >= 0);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        injectedErr.set("disk offline");
        Map<String, Object> failed = inv.healthStatus();
        assertEquals(Boolean.FALSE, failed.get("storageHealthy"));
        assertEquals("disk offline", failed.get("storageError"));
    }

    @Test
    void jbP5_tenantKernelRegistryDoesNotBlockOtherTenantsDuringColdBootstrap() throws Exception {
        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        AtomicInteger slowLoads = new AtomicInteger();

        InventoryStore slowStore = new InventoryStore() {
            @Override public InventorySnapshot load() {
                String tid = TenantContext.currentTenantId();
                if ("tenant-slow".equals(tid)) {
                    slowLoads.incrementAndGet();
                    slowEntered.countDown();
                    try {
                        assertTrue(releaseSlow.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                }
                return null;
            }

            @Override public long save(InventorySnapshot snapshot) {
                return snapshot.revision() + 1;
            }
        };

        TenantKernelRegistry registry = new TenantKernelRegistry(slowStore, InventoryTelemetryRecorder.NOOP);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<InventoryStateKernel> slowA = pool.submit(() -> registry.forTenant("tenant-slow"));
            assertTrue(slowEntered.await(5, TimeUnit.SECONDS), "tenant-slow 应进入冷加载");

            // 同租户第二个请求会阻塞等待同一 CompletableFuture，而另一租户 tenant-fast 绝不能被阻塞
            Future<InventoryStateKernel> slowB = pool.submit(() -> registry.forTenant("tenant-slow"));
            Future<InventoryStateKernel> fast = pool.submit(() -> registry.forTenant("tenant-fast"));

            InventoryStateKernel fastKernel = fast.get(1, TimeUnit.SECONDS);
            assertNotNull(fastKernel);
            assertTrue(registry.isCached("tenant-fast"));

            releaseSlow.countDown();
            InventoryStateKernel kA = slowA.get(5, TimeUnit.SECONDS);
            InventoryStateKernel kB = slowB.get(5, TimeUnit.SECONDS);
            assertSame(kA, kB, "同租户并发冷加载必须复用同一初始化内核");
            assertEquals(1, slowLoads.get(), "同租户并发冷加载仅允许执行 1 次 bootstrapKernel");
        } finally {
            releaseSlow.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void jbP5_fileInventoryStoreCachesSnapshotAndInvalidatesOnExternalChange() throws Exception {
        Path statePath = tempDir.resolve("file-cache.json");
        FileInventoryStore store = new FileInventoryStore(statePath.toString());
        RemnantService inv = new RemnantService(store, true);

        // 连续多次保存：在 (mtime, size) 一致时直接命中缓存并保持账本只增校验
        for (int i = 0; i < 20; i++) {
            inv.registerRemnant(new RemnantStock("REM-FC-" + i, 500, 600, "A1", "TC涤棉-B2026", "AVAILABLE", "ROLL-2026-0920", false, "cache"));
        }
        InventorySnapshot before = store.load();
        assertNotNull(before);
        long revBefore = store.currentRevision();
        assertEquals(before.revision(), revBefore);

        // 外部修改文件：追加 1 条 outbox 且修改 mtime + size，校验 save() 必须失活重读磁盘而拦截落后快照
        InventoryEvent extraEvent = new InventoryEvent(
                UUID.randomUUID().toString(),
                before.outbox().size() + 1L,
                "1",
                "INTERNAL",
                "EXTERNAL_EDIT",
                "EXT-1",
                System.currentTimeMillis(),
                before.revision() + 1L,
                List.of()
        );
        List<InventoryEvent> grownOutbox = new ArrayList<>(before.outbox());
        grownOutbox.add(extraEvent);
        InventorySnapshot externalSnapshot = new InventorySnapshot(
                before.rolls(), before.remnants(), before.receipts(), before.remnantSeq(), before.defectSeq(),
                before.tasks(), before.plans(), before.revision() + 1, before.executions(),
                before.ledger(), before.transfers(), grownOutbox, before.counts(), before.templates(),
                before.schemes(), before.qualityReleases(), before.inventoryReceipts(), before.materialIssues(),
                before.batchImports()
        );
        new tools.jackson.databind.ObjectMapper().writeValue(statePath.toFile(), externalSnapshot);
        Files.setLastModifiedTime(statePath, FileTime.from(Instant.now().plusSeconds(5)));

        // 旧 snapshot 不含 extraEvent，若未失活重读会误放行；失活重读后 requireAppendOnly 必抛出 IllegalStateException
        assertThrows(IllegalStateException.class, () -> store.save(before));
    }

    private static final class HotColdInMemorySpyStore implements InventoryStore {
        private long revision = 0L;
        private int remnantSeq = 10;
        private int defectSeq = 20;
        private long ledgerSize = 0L;
        private long outboxSize = 0L;
        private String outboxHeadId = null;
        private final Map<String, MotherRollInfo> rolls = new LinkedHashMap<>();
        private final Map<String, RemnantStock> remnants = new LinkedHashMap<>();
        private final Map<String, CuttingTask> tasks = new LinkedHashMap<>();
        private final Map<String, CuttingPlan> plans = new LinkedHashMap<>();
        private final Map<String, ExecutionOrder> executions = new LinkedHashMap<>();
        private final Map<String, SchedulingScheme> schemes = new LinkedHashMap<>();
        private final Map<String, Map<String, Object>> receipts = new LinkedHashMap<>();
        private final List<InventoryLedgerEntry> ledger = new ArrayList<>();
        private final List<InventoryEvent> outbox = new ArrayList<>();

        @Override public boolean supportsHotColdLoading() { return true; }
        @Override public Long currentRevision() { return revision; }

        @Override public InventorySnapshot load() {
            if (revision == 0L) return null;
            return new InventorySnapshot(
                    new ArrayList<>(rolls.values()), new ArrayList<>(remnants.values()), receipts,
                    remnantSeq, defectSeq, tasks, plans, revision, executions, ledger, Map.of(), outbox, Map.of()
            );
        }

        @Override public long save(InventorySnapshot snapshot) {
            throw new UnsupportedOperationException("应走 saveDelta");
        }

        @Override public HotColdModels.HotInventoryBootstrap loadHotSnapshot() {
            if (revision == 0L) return null;
            return new HotColdModels.HotInventoryBootstrap(
                    revision, remnantSeq, defectSeq, ledgerSize, outboxSize, outboxHeadId,
                    rolls.entrySet().stream().map(e -> new HotColdModels.OrderedEntry<>(e.getKey(), 0L, e.getValue())).toList(),
                    remnants.entrySet().stream().map(e -> new HotColdModels.OrderedEntry<>(e.getKey(), 0L, e.getValue())).toList(),
                    tasks.entrySet().stream().map(e -> new HotColdModels.OrderedEntry<>(e.getKey(), 0L, e.getValue())).toList(),
                    plans.entrySet().stream().map(e -> new HotColdModels.OrderedEntry<>(e.getKey(), 0L, e.getValue())).toList(),
                    executions.entrySet().stream().map(e -> new HotColdModels.OrderedEntry<>(e.getKey(), 0L, e.getValue())).toList(),
                    schemes.entrySet().stream().map(e -> new HotColdModels.OrderedEntry<>(e.getKey(), 0L, e.getValue())).toList(),
                    Map.of(), rolls.size(), remnants.size(), tasks.size(), plans.size(), receipts.size(), executions.size(), schemes.size()
            );
        }

        @Override public long saveDelta(InventoryDelta delta, Supplier<InventorySnapshot> fullSnapshotSupplier) {
            if (delta.expectedRevision() != revision) throw new InventoryConflictException();
            if (delta.upsertedRolls() != null) delta.upsertedRolls().forEach(i -> rolls.put(i.id(), i.value()));
            if (delta.upsertedRemnants() != null) delta.upsertedRemnants().forEach(i -> remnants.put(i.id(), i.value()));
            if (delta.upsertedTasks() != null) delta.upsertedTasks().forEach(i -> tasks.put(i.id(), i.value()));
            if (delta.upsertedPlans() != null) delta.upsertedPlans().forEach(i -> plans.put(i.id(), i.value()));
            if (delta.upsertedExecutions() != null) delta.upsertedExecutions().forEach(i -> executions.put(i.id(), i.value()));
            if (delta.upsertedSchemes() != null) delta.upsertedSchemes().forEach(i -> schemes.put(i.id(), i.value()));
            if (delta.upsertedReceipts() != null) delta.upsertedReceipts().forEach(i -> receipts.put(i.id(), i.value()));
            if (delta.appendedLedger() != null) {
                ledger.addAll(delta.appendedLedger());
                ledgerSize = ledger.size();
            }
            if (delta.appendedOutbox() != null) {
                outbox.addAll(delta.appendedOutbox());
                outboxSize = outbox.size();
                if (outboxHeadId == null && !outbox.isEmpty()) outboxHeadId = outbox.get(0).id();
            }
            remnantSeq = delta.remnantSeq();
            defectSeq = delta.defectSeq();
            revision = delta.expectedRevision() + 1;
            return revision;
        }

        @Override public Optional<HotColdModels.OrderedEntry<MotherRollInfo>> findMotherRoll(String rollId) {
            MotherRollInfo r = rolls.get(rollId);
            return r == null ? Optional.empty() : Optional.of(new HotColdModels.OrderedEntry<>(rollId, 0L, r));
        }

        @Override public Optional<HotColdModels.OrderedEntry<CuttingTask>> findCuttingTask(String id) {
            CuttingTask t = tasks.get(id);
            return t == null ? Optional.empty() : Optional.of(new HotColdModels.OrderedEntry<>(id, 0L, t));
        }

        @Override public Optional<HotColdModels.OrderedEntry<CuttingPlan>> findCuttingPlan(String id) {
            CuttingPlan p = plans.get(id);
            return p == null ? Optional.empty() : Optional.of(new HotColdModels.OrderedEntry<>(id, 0L, p));
        }

        @Override public Optional<HotColdModels.OrderedEntry<Map<String, Object>>> findCutReport(String planId) {
            Map<String, Object> rec = receipts.get(planId);
            return rec == null ? Optional.empty() : Optional.of(new HotColdModels.OrderedEntry<>(planId, 0L, rec));
        }

        @Override public List<Map<String, Object>> findCutReportsByRollId(String rollId) {
            return receipts.values().stream().filter(r -> rollId.equals(r.get("rollId"))).toList();
        }

        @Override public List<Map<String, Object>> findCutReportsByTaskId(String taskId) {
            return receipts.values().stream().filter(r -> InventoryJournal.receiptTaskIds(r).contains(taskId)).toList();
        }

        @Override public Optional<String> findLatestAggregateAfterJson(String aggregateType, String aggregateId) {
            for (int i = ledger.size() - 1; i >= 0; i--) {
                InventoryLedgerEntry entry = ledger.get(i);
                if (aggregateType.equals(entry.aggregateType()) && aggregateId.equals(entry.aggregateId())) {
                    return Optional.ofNullable(entry.afterJson());
                }
            }
            return Optional.empty();
        }
    }
}
