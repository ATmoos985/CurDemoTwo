package com.example.cutdemotwo;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.business.model.IntegrationProgress;
import com.example.cutdemotwo.business.optimization.OptimizationService;
import com.example.cutdemotwo.contracts.jobs.OptimizationJob;
import com.example.cutdemotwo.contracts.jobs.OptimizationRequest;
import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import com.example.cutdemotwo.contracts.jobs.WorkbenchJobSource;
import com.example.cutdemotwo.contracts.jobs.WorkbenchSchemeDraft;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.FileIntegrationDeliveryStore;
import com.example.cutdemotwo.persistence.FileOptimizationJobStore;
import com.example.cutdemotwo.persistence.FileWorkbenchDraftStore;
import com.example.cutdemotwo.persistence.IntegrationDeliveryStore;
import com.example.cutdemotwo.persistence.JdbcIntegrationDeliveryStore;
import com.example.cutdemotwo.persistence.JdbcOptimizationJobStore;
import com.example.cutdemotwo.persistence.JdbcWorkbenchDraftStore;
import com.example.cutdemotwo.persistence.OptimizationTestDatabase;
import com.example.cutdemotwo.persistence.WorkbenchDraftStore;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SaaS Wave 2 剩余持久化存储多租户强隔离集成测试：
 * 覆盖 V22 迁移、WorkbenchDraftStore（JDBC/File）、OptimizationJobStore & OptimizationService（JDBC/File）
 * 以及 IntegrationDeliveryStore（JDBC/File）。
 */
@Tag("mysql-integration")
class MultiTenantClosureIsolationTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final ISlittingSolverEngine NOOP_SLITTING = new ISlittingSolverEngine() {
        @Override public String getEngineType() { return "noop-slitting"; }
        @Override public boolean isAvailable() { return false; }
        @Override public SlittingResult solve(SlittingProblem problem) {
            throw new UnsupportedOperationException("not used in 2D isolation test");
        }
    };

    @TempDir
    Path tempDir;

    @AfterEach
    void cleanupTenantContext() {
        TenantContext.clear();
    }

    @Test
    void v22MigrationAddsTenantColumnsAndCompositeKeysCleanly() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO operation_audit_log(id, occurred_at, actor, actor_type, action, outcome, tenant_id) "
                        + "VALUES (?,?,?,?,?,?,?)",
                "audit-a", now, "alice", "USER", "LOGIN", "SUCCESS", "tenant-a");
        jdbc.update(
                "INSERT INTO operation_audit_log(id, occurred_at, actor, actor_type, action, outcome, tenant_id) "
                        + "VALUES (?,?,?,?,?,?,?)",
                "audit-b", now, "bob", "USER", "LOGIN", "SUCCESS", "tenant-b");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM operation_audit_log WHERE tenant_id = ?", Integer.class, "tenant-a"));

        jdbc.update(
                "INSERT INTO sys_agent_credential(agent_id, name, owner_username, scopes_json, enabled, token_version, created_at, updated_at, tenant_id) "
                        + "VALUES (?,?,?,?,TRUE,1,?,?,?)",
                "agent-a", "A-Agent", "alice", "[\"read\"]", now, now, "tenant-a");
        assertEquals("tenant-a", jdbc.queryForObject(
                "SELECT tenant_id FROM sys_agent_credential WHERE agent_id = ?", String.class, "agent-a"));
    }

    @Test
    void workbenchDraftStoresIsolateIdenticalDraftAndTaskIdsAcrossTenants() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();

        JdbcWorkbenchDraftStore jdbcStore = new JdbcWorkbenchDraftStore(ds);
        verifyWorkbenchDraftIsolation(jdbcStore);

        Path fileDir = tempDir.resolve("drafts");
        try (FileWorkbenchDraftStore fileStore = new FileWorkbenchDraftStore(fileDir)) {
            verifyWorkbenchDraftIsolation(fileStore);
        }

        assertTrue(Files.exists(fileDir.resolve("DRAFT-SHARED-001.json")), "default 租户草案路径必须保持原状");
        assertTrue(Files.exists(fileDir.resolve("tenants").resolve("tenant-a").resolve("DRAFT-SHARED-001.json")));
        assertTrue(Files.exists(fileDir.resolve("tenants").resolve("tenant-b").resolve("DRAFT-SHARED-001.json")));
    }

    @Test
    void optimizationJobStoresAndServicesIsolateJobsAndIdempotencyAcrossTenants() throws Exception {
        // 1. JDBC 共享模式 + 跨租户后台集群调度
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();
        JdbcOptimizationJobStore jdbcStore = new JdbcOptimizationJobStore(ds);
        SolverFactory solvers = new SolverFactory(List.of(new CrossCutSolverService()));

        try (OptimizationService svc = new OptimizationService(solvers, NOOP_SLITTING, jdbcStore, 2, 16, 100)) {
            verifyOptimizationServiceIsolation(svc, jdbcStore, "shared-jdbc-idem-001");
        }

        // 2. File 模式 + 磁盘路径隔离 + 服务重启重载验证
        Path jobDir = tempDir.resolve("jobs");
        String defaultJobId;
        String jobAId;
        String jobBId;
        OptimizationRequest reqDefault = request(1);
        OptimizationRequest reqA = request(2);
        OptimizationRequest reqB = request(3);

        try (OptimizationService svc = new OptimizationService(
                solvers, NOOP_SLITTING, new FileOptimizationJobStore(jobDir), 2, 16, 100)) {
            OptimizationJob defJob = svc.submit("shared-file-idem-001", reqDefault);
            OptimizationJob jobA = TenantContext.withTenant("tenant-a", () ->
                    svc.submit("shared-file-idem-001", reqA, sampleSource("TASK-A", "ROLL-A")));
            OptimizationJob jobB = TenantContext.withTenant("tenant-b", () ->
                    svc.submit("shared-file-idem-001", reqB, sampleSource("TASK-B", "ROLL-B")));

            defaultJobId = defJob.id();
            jobAId = jobA.id();
            jobBId = jobB.id();

            assertNotEquals(defaultJobId, jobAId);
            assertNotEquals(defaultJobId, jobBId);
            assertNotEquals(jobAId, jobBId);

            assertEquals("SUCCEEDED", awaitTerminal(svc, "default", defaultJobId).state());
            assertEquals("SUCCEEDED", awaitTerminal(svc, "tenant-a", jobAId).state());
            assertEquals("SUCCEEDED", awaitTerminal(svc, "tenant-b", jobBId).state());

            assertCrossTenantAccessDenied(svc, "tenant-b", jobAId, jobBId);
            assertCrossTenantAccessDenied(svc, "tenant-a", jobBId, jobAId);
            assertCrossTenantAccessDenied(svc, "default", jobAId, defaultJobId);

            assertEquals(List.of(jobAId), TenantContext.withTenant("tenant-a",
                    () -> svc.list().stream().map(OptimizationJob::id).toList()));
            assertEquals(List.of(jobBId), TenantContext.withTenant("tenant-b",
                    () -> svc.list().stream().map(OptimizationJob::id).toList()));
        }

        assertTrue(Files.exists(jobDir.resolve(defaultJobId + ".json")), "default 租户作业文件路径必须保持原状");
        assertTrue(Files.exists(jobDir.resolve("tenants").resolve("tenant-a").resolve(jobAId + ".json")));
        assertTrue(Files.exists(jobDir.resolve("tenants").resolve("tenant-b").resolve(jobBId + ".json")));

        // 直接检查 FileOptimizationJobStore.load() 按租户隔离，且兼容历史无 tenantId 的 4 字段 JSON
        String legacyId = UUID.randomUUID().toString();
        OptimizationJob legacyJob = new OptimizationJob(
                legacyId, "2.0", "LEGACY-REQ", StoredOptimizationJob.inputHash(reqDefault),
                "SUCCEEDED", "STOPPED", "2026-12-01T00:00:00Z", "2026-12-01T00:00:01Z",
                "2026-12-01T00:00:02Z", 3, null, null, "ok"
        );
        String legacyJson = JSON.writeValueAsString(Map.of(
                "idempotencyKey", "legacy-default-key-001",
                "input", reqDefault,
                "job", legacyJob
        ));
        Files.writeString(jobDir.resolve(legacyId + ".json"), legacyJson);

        try (FileOptimizationJobStore directStore = new FileOptimizationJobStore(jobDir)) {
            List<StoredOptimizationJob> defDocs = directStore.load();
            assertEquals(2, defDocs.size());
            StoredOptimizationJob legacyLoaded = defDocs.stream()
                    .filter(d -> legacyId.equals(d.job().id())).findFirst().orElseThrow();
            assertNull(legacyLoaded.tenantId());
            assertEquals("default", legacyLoaded.effectiveTenantId());

            List<StoredOptimizationJob> aDocs = TenantContext.withTenant("tenant-a", directStore::load);
            assertEquals(1, aDocs.size());
            assertEquals(jobAId, aDocs.get(0).job().id());
            assertEquals("tenant-a", aDocs.get(0).effectiveTenantId());

            List<StoredOptimizationJob> bDocs = TenantContext.withTenant("tenant-b", directStore::load);
            assertEquals(1, bDocs.size());
            assertEquals(jobBId, bDocs.get(0).job().id());
        }

        // 重启 OptimizationService 后验证所有租户作业与幂等键完整恢复且隔离不退化
        try (OptimizationService reopened = new OptimizationService(
                solvers, NOOP_SLITTING, new FileOptimizationJobStore(jobDir), 2, 16, 100)) {
            assertEquals(defaultJobId, reopened.submit("shared-file-idem-001", reqDefault).id());
            assertEquals(legacyId, reopened.get(legacyId).id());
            assertEquals(jobAId, TenantContext.withTenant("tenant-a",
                    () -> reopened.submit("shared-file-idem-001", reqA, sampleSource("TASK-A", "ROLL-A")).id()));
            assertEquals(jobBId, TenantContext.withTenant("tenant-b",
                    () -> reopened.submit("shared-file-idem-001", reqB, sampleSource("TASK-B", "ROLL-B")).id()));
            assertCrossTenantAccessDenied(reopened, "tenant-b", jobAId, jobBId);
        }
    }

    @Test
    void integrationDeliveryStoresIsolateSameConsumerAcrossTenants() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();

        JdbcIntegrationDeliveryStore jdbcStore = new JdbcIntegrationDeliveryStore(ds);
        verifyIntegrationDeliveryIsolation(jdbcStore);

        Path dir = tempDir.resolve("deliveries");
        try (FileIntegrationDeliveryStore fileStore = new FileIntegrationDeliveryStore(dir)) {
            verifyIntegrationDeliveryIsolation(fileStore);
        }

        assertTrue(Files.exists(dir.resolve("wms.json")), "default 租户集成回执文件路径必须保持原状");
        assertTrue(Files.exists(dir.resolve("tenants").resolve("tenant-a").resolve("wms.json")));
        assertTrue(Files.exists(dir.resolve("tenants").resolve("tenant-b").resolve("wms.json")));
    }

    private static void verifyWorkbenchDraftIsolation(WorkbenchDraftStore store) {
        long nowMs = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli();
        String issuedIso = "2026-12-05T09:50:00Z";
        String validExpiresIso = "2026-12-05T11:00:00Z";
        String expiredIso = "2026-12-05T09:55:00Z";

        WorkbenchSchemeDraft defDraft = buildDraft("DRAFT-SHARED-001", "RES-DEF", "TASK-SHARED-001", issuedIso, validExpiresIso, "default-note");
        WorkbenchSchemeDraft draftA = buildDraft("DRAFT-SHARED-001", "RES-A", "TASK-SHARED-001", issuedIso, validExpiresIso, "tenant-a-note");
        WorkbenchSchemeDraft draftB = buildDraft("DRAFT-SHARED-001", "RES-B", "TASK-SHARED-001", issuedIso, validExpiresIso, "tenant-b-note");
        WorkbenchSchemeDraft onlyB = buildDraft("DRAFT-ONLY-B", "RES-ONLY-B", "TASK-SHARED-001", issuedIso, expiredIso, "only-b-expired");
        WorkbenchSchemeDraft expiredA = buildDraft("DRAFT-EXPIRED-A", "RES-EXP-A", "TASK-EXP", issuedIso, expiredIso, "expired-a");

        store.save(defDraft);
        TenantContext.runWithTenant("tenant-a", () -> {
            store.save(draftA);
            store.save(expiredA);
        });
        TenantContext.runWithTenant("tenant-b", () -> {
            store.save(draftB);
            store.save(onlyB);
        });

        // 1. find / listByTask / query 均严格按租户隔离
        assertEquals("default-note", store.find("DRAFT-SHARED-001").orElseThrow().note());
        assertEquals(1, store.listByTask("TASK-SHARED-001").size());
        WorkbenchDraftStore.DraftPage defPage = store.query(new WorkbenchDraftStore.DraftQuery("ALL", "TASK-SHARED-001", null, 0, 20), nowMs);
        assertEquals(1L, defPage.total());
        assertEquals(1L, defPage.pendingCount());

        TenantContext.runWithTenant("tenant-a", () -> {
            assertEquals("tenant-a-note", store.find("DRAFT-SHARED-001").orElseThrow().note());
            assertTrue(store.find("DRAFT-ONLY-B").isEmpty(), "tenant-a 不得看见 tenant-b 独有草案");
            assertEquals(1, store.listByTask("TASK-SHARED-001").size());
            WorkbenchDraftStore.DraftPage pageA = store.query(new WorkbenchDraftStore.DraftQuery("ALL", null, null, 0, 20), nowMs);
            assertEquals(2L, pageA.total());
            assertEquals(1L, pageA.pendingCount());

            // 跨租户状态跃迁被拒（返回 NOT_FOUND）
            var foreignTransition = store.transitionFromPending("DRAFT-ONLY-B", nowMs,
                    d -> d.withConfirmed("SCH-ILLEGAL", "attacker", "2026-12-05T10:00:00Z"));
            assertEquals(WorkbenchDraftStore.TransitionOutcome.NOT_FOUND, foreignTransition.outcome());

            // tenant-a 确认同名草案，不得影响 default 或 tenant-b
            var confirmedA = store.transitionFromPending("DRAFT-SHARED-001", nowMs,
                    d -> d.withConfirmed("SCH-A-001", "planner-a", "2026-12-05T10:00:00Z"));
            assertEquals(WorkbenchDraftStore.TransitionOutcome.UPDATED, confirmedA.outcome());
            assertEquals(WorkbenchSchemeDraft.STATUS_CONFIRMED, confirmedA.draft().status());

            // tenant-a 清理自身过期草案，不得伤及 tenant-b 的过期草案 DRAFT-ONLY-B
            List<String> cleanupA = store.listCleanupCandidateIds(nowMs, nowMs);
            assertEquals(List.of("DRAFT-EXPIRED-A"), cleanupA);
            assertEquals(0, store.expireOrPurgeSingle("DRAFT-ONLY-B", nowMs, nowMs));
            assertTrue(store.expireAndPurge(nowMs, nowMs) >= 1);
            assertTrue(store.find("DRAFT-EXPIRED-A").isEmpty());
        });

        // 2. 验证 default 仍为 PENDING，tenant-b 同名草案仍为 PENDING 且 DRAFT-ONLY-B 完好
        assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION, store.find("DRAFT-SHARED-001").orElseThrow().status());

        TenantContext.runWithTenant("tenant-b", () -> {
            assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION, store.find("DRAFT-SHARED-001").orElseThrow().status());
            assertEquals("tenant-b-note", store.find("DRAFT-SHARED-001").orElseThrow().note());
            assertTrue(store.find("DRAFT-ONLY-B").isPresent(), "tenant-a 清理不得删除 tenant-b 草案");
            assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION, store.find("DRAFT-ONLY-B").orElseThrow().status());

            var discardedB = store.transitionFromPending("DRAFT-SHARED-001", nowMs,
                    d -> d.withDiscarded("planner-b", "2026-12-05T10:00:01Z", "换版"));
            assertEquals(WorkbenchDraftStore.TransitionOutcome.UPDATED, discardedB.outcome());
            assertEquals(WorkbenchSchemeDraft.STATUS_DISCARDED, discardedB.draft().status());
        });

        assertEquals(WorkbenchSchemeDraft.STATUS_CONFIRMED, TenantContext.withTenant("tenant-a",
                () -> store.find("DRAFT-SHARED-001").orElseThrow().status()));
        assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION, store.find("DRAFT-SHARED-001").orElseThrow().status());
    }

    private static void verifyOptimizationServiceIsolation(
            OptimizationService svc,
            JdbcOptimizationJobStore jdbcStore,
            String sharedKey
    ) throws Exception {
        OptimizationRequest reqDef = request(1);
        OptimizationRequest reqA = request(2);
        OptimizationRequest reqB = request(3);

        OptimizationJob defJob = svc.submit(sharedKey, reqDef);
        OptimizationJob jobA = TenantContext.withTenant("tenant-a", () ->
                svc.submit(sharedKey, reqA, sampleSource("TASK-A", "ROLL-A")));
        OptimizationJob jobB = TenantContext.withTenant("tenant-b", () ->
                svc.submit(sharedKey, reqB, sampleSource("TASK-B", "ROLL-B")));

        assertNotEquals(defJob.id(), jobA.id());
        assertNotEquals(defJob.id(), jobB.id());
        assertNotEquals(jobA.id(), jobB.id());

        // 后台共享调度线程必须能够跨租户自动领取并完成全部三个租户的作业
        assertEquals("SUCCEEDED", awaitTerminal(svc, "default", defJob.id()).state());
        assertEquals("SUCCEEDED", awaitTerminal(svc, "tenant-a", jobA.id()).state());
        assertEquals("SUCCEEDED", awaitTerminal(svc, "tenant-b", jobB.id()).state());

        // 同租户重复幂等键准确命中自身作业
        assertEquals(defJob.id(), svc.submit(sharedKey, reqDef).id());
        assertEquals(jobA.id(), TenantContext.withTenant("tenant-a",
                () -> svc.submit(sharedKey, reqA, sampleSource("TASK-A", "ROLL-A")).id()));
        assertEquals(jobB.id(), TenantContext.withTenant("tenant-b",
                () -> svc.submit(sharedKey, reqB, sampleSource("TASK-B", "ROLL-B")).id()));

        // 跨租户探测全部 404 / null
        assertCrossTenantAccessDenied(svc, "tenant-b", jobA.id(), jobB.id());
        assertCrossTenantAccessDenied(svc, "tenant-a", jobB.id(), jobA.id());
        assertCrossTenantAccessDenied(svc, "default", jobA.id(), defJob.id());

        // 列表仅返回当前租户作业
        assertEquals(List.of(jobA.id()), TenantContext.withTenant("tenant-a",
                () -> svc.list().stream().map(OptimizationJob::id).toList()));
        assertEquals(List.of(jobB.id()), TenantContext.withTenant("tenant-b",
                () -> svc.list().stream().map(OptimizationJob::id).toList()));

        // 同步归档 2D 布局同样支持跨租户复用幂等键且完全隔离
        NestingResult layoutA = TenantContext.withTenant("tenant-a", () -> svc.result(jobA.id()).layout());
        NestingResult layoutB = TenantContext.withTenant("tenant-b", () -> svc.result(jobB.id()).layout());
        StoredOptimizationJob archivedA = TenantContext.withTenant("tenant-a", () ->
                svc.archiveCompleted2DResult("shared-archive-key-001", reqA, layoutA, sampleSource("TASK-A", "ROLL-A")));
        StoredOptimizationJob archivedB = TenantContext.withTenant("tenant-b", () ->
                svc.archiveCompleted2DResult("shared-archive-key-001", reqB, layoutB, sampleSource("TASK-B", "ROLL-B")));
        assertNotEquals(archivedA.job().id(), archivedB.job().id());
        assertNull(TenantContext.withTenant("tenant-b", () -> svc.findJobWithSource(archivedA.job().id())));

        // 直接 JDBC Store 层：tenant-b 的 find / findByKey / delete 不得触碰 tenant-a 数据
        TenantContext.runWithTenant("tenant-b", () -> {
            assertNull(jdbcStore.find(jobA.id()));
            assertEquals(jobB.id(), jdbcStore.findByKey(sharedKey).job().id());
            jdbcStore.delete(jobA.id());
        });
        assertNotNull(TenantContext.withTenant("tenant-a", () -> jdbcStore.find(jobA.id())),
                "tenant-b 调用 delete 不得删除 tenant-a 作业");
    }

    private static void assertCrossTenantAccessDenied(
            OptimizationService svc,
            String probingTenant,
            String foreignJobId,
            String ownJobId
    ) {
        TenantContext.runWithTenant(probingTenant, () -> {
            assertEquals(404, assertThrows(OptimizationService.Failure.class, () -> svc.get(foreignJobId)).status);
            assertEquals(404, assertThrows(OptimizationService.Failure.class, () -> svc.result(foreignJobId)).status);
            assertEquals(404, assertThrows(OptimizationService.Failure.class, () -> svc.input(foreignJobId)).status);
            assertEquals(404, assertThrows(OptimizationService.Failure.class, () -> svc.cancel(foreignJobId)).status);
            assertEquals(404, assertThrows(OptimizationService.Failure.class, () -> svc.subscribeEvents(foreignJobId)).status);
            assertEquals(404, assertThrows(OptimizationService.Failure.class, () -> svc.compare(ownJobId, foreignJobId)).status);
            assertNull(svc.findJobWithSource(foreignJobId));
        });
    }

    private static OptimizationJob awaitTerminal(OptimizationService svc, String tenantId, String jobId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            OptimizationJob current = TenantContext.withTenant(tenantId, () -> svc.get(jobId));
            if (current.terminal()) {
                return current;
            }
            Thread.sleep(25);
        }
        return TenantContext.withTenant(tenantId, () -> svc.get(jobId));
    }

    private static void verifyIntegrationDeliveryIsolation(IntegrationDeliveryStore store) {
        String consumer = "wms";

        // 1. 三个租户使用相同 consumerId 独立推进游标
        store.update(consumer, before -> {
            assertEquals(0L, before.acknowledgedThrough());
            IntegrationProgress next = new IntegrationProgress(before.version(), "stream-default", 1L, List.of());
            return new IntegrationDeliveryStore.Change<>(next, next);
        });
        TenantContext.runWithTenant("tenant-a", () -> {
            assertEquals(0L, store.read(consumer).acknowledgedThrough(), "新租户 tenant-a 不得继承 default 游标");
            store.update(consumer, before -> {
                IntegrationProgress next = new IntegrationProgress(before.version(), "stream-a", 5L, List.of());
                return new IntegrationDeliveryStore.Change<>(next, next);
            });
        });
        TenantContext.runWithTenant("tenant-b", () -> {
            assertEquals(0L, store.read(consumer).acknowledgedThrough(), "新租户 tenant-b 不得继承其他租户游标");
            store.update(consumer, before -> {
                IntegrationProgress next = new IntegrationProgress(before.version(), "stream-b", 9L, List.of());
                return new IntegrationDeliveryStore.Change<>(next, next);
            });
            store.update(consumer, before -> {
                IntegrationProgress next = new IntegrationProgress(before.version(), "stream-b", 12L, List.of());
                return new IntegrationDeliveryStore.Change<>(next, next);
            });
        });

        // 2. 分别回读确认版本号、streamId 与 acknowledgedThrough 零串扰
        IntegrationProgress defProgress = store.read(consumer);
        assertEquals("stream-default", defProgress.streamId());
        assertEquals(1L, defProgress.acknowledgedThrough());
        assertEquals(1L, defProgress.version());

        IntegrationProgress progressA = TenantContext.withTenant("tenant-a", () -> store.read(consumer));
        assertEquals("stream-a", progressA.streamId());
        assertEquals(5L, progressA.acknowledgedThrough());
        assertEquals(1L, progressA.version());

        IntegrationProgress progressB = TenantContext.withTenant("tenant-b", () -> store.read(consumer));
        assertEquals("stream-b", progressB.streamId());
        assertEquals(12L, progressB.acknowledgedThrough());
        assertEquals(2L, progressB.version());
    }

    private static OptimizationRequest request(int quantity) {
        NestingProblem problem = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M1", NestingProblem.Shape.rectangle(2000, 4000), List.of(), false),
                List.of(new NestingProblem.Part(1, "piece", NestingProblem.Shape.rectangle(2000, 1000), quantity, false)),
                new NestingProblem.Process("CROSSCUT", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "INPUT_ORDER"),
                "crosscut",
                5
        );
        return new OptimizationRequest("2.0", "NESTING_2D", "client-" + quantity, problem, false, false);
    }

    private static WorkbenchJobSource sampleSource(String taskId, String rollId) {
        return new WorkbenchJobSource(
                taskId, "planner", 1L, "STOCK_ROLL", rollId, 1L,
                2000.0, 0.0, 4000.0, 0.0, Map.of(1, 1),
                "RECT_2D", rollId, true, 0.0, 0.0
        );
    }

    private static WorkbenchSchemeDraft buildDraft(
            String draftId, String resultId, String taskId,
            String issuedIso, String expiresIso, String note
    ) {
        return new WorkbenchSchemeDraft(
                draftId,
                draftId,
                WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                "token-" + resultId,
                "hash-" + resultId,
                issuedIso,
                expiresIso,
                3600L,
                true,
                false,
                false,
                List.of(),
                new WorkbenchSchemeDraft.Target(resultId, taskId, "ROLL-01", "STOCK_ROLL"),
                List.of(),
                "/app/workbench?draft=" + draftId,
                "人工核对后确认",
                note,
                1L,
                1L
        );
    }
}
