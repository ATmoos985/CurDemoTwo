package com.example.cutdemotwo;

import com.example.cutdemotwo.business.cutting.InventoryPoolMetricsBinder;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.DemandTemplate;
import com.example.cutdemotwo.business.model.InventoryCount;
import com.example.cutdemotwo.business.model.InventoryTransfer;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.RemnantStock;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.FileConstraintPackStore;
import com.example.cutdemotwo.persistence.FileInventoryStore;
import com.example.cutdemotwo.persistence.JdbcConstraintPackStore;
import com.example.cutdemotwo.persistence.JdbcInventoryStore;
import com.example.cutdemotwo.persistence.OptimizationTestDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SaaS Phase 1 多租户库存、单据、契约包与 TenantKernelRegistry 强隔离集成测试。
 */
@Tag("mysql-integration")
class MultiTenantInventoryIsolationTests {

    @TempDir
    Path tempDir;

    @AfterEach
    void cleanupContext() {
        TenantContext.clear();
    }

    @Test
    void tenantContextNormalizesValidatesAndRestoresNestedScopes() {
        assertEquals("default", TenantContext.currentTenantId());
        assertEquals("default", TenantContext.normalizeTenantId(null));
        assertEquals("default", TenantContext.normalizeTenantId("   "));
        assertEquals("tenant_a-01", TenantContext.normalizeTenantId("  Tenant_A-01 "));

        assertThrows(IllegalArgumentException.class, () -> TenantContext.normalizeTenantId("../evil"));
        assertThrows(IllegalArgumentException.class, () -> TenantContext.normalizeTenantId("-leading-dash"));
        assertThrows(IllegalArgumentException.class, () -> TenantContext.normalizeTenantId("_leading_under"));
        assertThrows(IllegalArgumentException.class, () -> TenantContext.normalizeTenantId("a/b"));
        assertThrows(IllegalArgumentException.class, () -> TenantContext.normalizeTenantId("a".repeat(64)));

        String nested = TenantContext.withTenant("tenant-outer", () -> {
            assertEquals("tenant-outer", TenantContext.currentTenantId());
            String inner = TenantContext.withTenant("Tenant-Inner", () -> {
                assertEquals("tenant-inner", TenantContext.currentTenantId());
                return "ok";
            });
            assertEquals("tenant-outer", TenantContext.currentTenantId());
            return inner;
        });
        assertEquals("ok", nested);
        assertEquals("default", TenantContext.currentTenantId());

        assertThrows(IllegalStateException.class, () -> TenantContext.runWithTenant("tenant-err", () -> {
            assertEquals("tenant-err", TenantContext.currentTenantId());
            throw new IllegalStateException("boom");
        }));
        assertEquals("default", TenantContext.currentTenantId());
    }

    @Test
    void jdbcStoreIsolatesInventoryDocumentsLedgerOutboxAndSchemesAcrossTenants() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        InventoryPoolMetricsBinder metrics = new InventoryPoolMetricsBinder(meterRegistry);
        JdbcInventoryStore store = new JdbcInventoryStore(ds);
        RemnantService service = new RemnantService(store, false, metrics);

        // 1. default 租户继续沿用 cutdemo_revision(id = 1)
        service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-SHARED-001", "DEFAULT-MAT", 2000.0, 50000.0, 0, 0.0));
        Long defaultRevBefore = jdbc.queryForObject("SELECT revision FROM cutdemo_revision WHERE id = 1", Long.class);
        assertNotNull(defaultRevBefore);
        assertTrue(defaultRevBefore >= 1L);

        // 2. tenant-a 与 tenant-b 在同一张库表中使用完全相同的业务主键、幂等键与序列号 1
        TenantContext.runWithTenant("tenant-a", () -> {
            assertTrue(service.getMotherRolls().isEmpty(), "新租户 tenant-a 不得看见 default 母卷");
            MotherRollInfo rollA = new MotherRollInfo("ROLL-SHARED-001", "MAT-A", 1800.0, 40000.0, 0, 0.0);
            rollA.setStorageLocation("A区-01");
            rollA.setInspectionStatus("PASSED");
            service.saveOrUpdateMotherRoll(rollA);

            RemnantStock remA = new RemnantStock("REM-SHARED-001", 800.0, 1200.0, "A料头架", "MAT-A", "AVAILABLE", "ROLL-SHARED-001", false, "A余料");
            service.registerRemnant(remA);
            RemnantStock autoA = service.autoRegisterCutRemnant("ROLL-SHARED-001", null, 500.0, 900.0, false, "A自动料头");
            assertNotNull(autoA.getId());

            CuttingTask taskA = service.saveTask(new CuttingTask(
                    null, "租户A任务", "MAT-A", "EXT-SHARED-001", 0L,
                    List.of(new CuttingTask.Line(1, "A片", 400.0, 600.0, 5, true)),
                    null, null, null, null, null, null, null, null, null, null, null, null, null,
                    "REPLENISH-SHARED-001"
            ));
            service.saveTemplateIndependent(new DemandTemplate(
                    "TPL-SHARED-001", "CODE-A", "A模板", "CAT", "RECT_2D", "desc",
                    1800.0, 2000.0, "MAT-A", List.of("M"), Map.of("M", 1), true, List.of(), "2026-12-05T00:00:00"
            ));

            long revA = ((Number) service.healthStatus().get("revision")).longValue();
            service.transferInventory("XFER-SHARED-001", new InventoryTransfer.Command(
                    revA, "A区-02", "A移库", "操作员A",
                    List.of(new InventoryTransfer.Material("roll", "ROLL-SHARED-001"))
            ));
            long revAfterXferA = ((Number) service.healthStatus().get("revision")).longValue();
            service.countInventory("COUNT-SHARED-001", new InventoryCount.Command(
                    revAfterXferA, "A盘点", "盘点员A",
                    List.of(new InventoryCount.Observation("roll", "ROLL-SHARED-001", true, 1800.0, 39500.0))
            ));

            service.inWrite("SCHEME_SAVE", "SCH-SHARED-001", "planner-a", tx -> {
                tx.putScheme(buildScheme("SCH-SHARED-001", "SCHEME-IDEM-001", "MES-SHARED-001", taskA.id(), "ROLL-SHARED-001", "MAT-A", "PLAN-SHARED-001"));
                return null;
            });
        });

        TenantContext.runWithTenant("tenant-b", () -> {
            assertTrue(service.getMotherRolls().isEmpty(), "新租户 tenant-b 不得看见 default 或 tenant-a 母卷");
            assertTrue(service.listTasks().isEmpty());
            assertTrue(service.listTemplatesIndependent().isEmpty());
            assertEquals(0L, service.outboxCount());

            MotherRollInfo rollB = new MotherRollInfo("ROLL-SHARED-001", "MAT-B", 2200.0, 60000.0, 0, 0.0);
            rollB.setStorageLocation("B区-01");
            rollB.setInspectionStatus("PASSED");
            service.saveOrUpdateMotherRoll(rollB);

            RemnantStock remB = new RemnantStock("REM-SHARED-001", 900.0, 1500.0, "B料头架", "MAT-B", "AVAILABLE", "ROLL-SHARED-001", false, "B余料");
            service.registerRemnant(remB);
            RemnantStock autoB = service.autoRegisterCutRemnant("ROLL-SHARED-001", null, 600.0, 1000.0, false, "B自动料头");
            assertNotNull(autoB.getId());

            CuttingTask taskB = service.saveTask(new CuttingTask(
                    null, "租户B任务", "MAT-B", "EXT-SHARED-001", 0L,
                    List.of(new CuttingTask.Line(1, "B片", 500.0, 700.0, 8, true)),
                    null, null, null, null, null, null, null, null, null, null, null, null, null,
                    "REPLENISH-SHARED-001"
            ));
            service.saveTemplateIndependent(new DemandTemplate(
                    "TPL-SHARED-001", "CODE-B", "B模板", "CAT", "RECT_2D", "desc",
                    2200.0, 2000.0, "MAT-B", List.of("L"), Map.of("L", 1), true, List.of(), "2026-12-05T00:00:00"
            ));

            long revB = ((Number) service.healthStatus().get("revision")).longValue();
            service.transferInventory("XFER-SHARED-001", new InventoryTransfer.Command(
                    revB, "B区-02", "B移库", "操作员B",
                    List.of(new InventoryTransfer.Material("roll", "ROLL-SHARED-001"))
            ));
            long revAfterXferB = ((Number) service.healthStatus().get("revision")).longValue();
            service.countInventory("COUNT-SHARED-001", new InventoryCount.Command(
                    revAfterXferB, "B盘点", "盘点员B",
                    List.of(new InventoryCount.Observation("roll", "ROLL-SHARED-001", true, 2200.0, 59000.0))
            ));

            service.inWrite("SCHEME_SAVE", "SCH-SHARED-001", "planner-b", tx -> {
                tx.putScheme(buildScheme("SCH-SHARED-001", "SCHEME-IDEM-001", "MES-SHARED-001", taskB.id(), "ROLL-SHARED-001", "MAT-B", "PLAN-SHARED-001"));
                return null;
            });
        });

        // 3. 验证 cutdemo_revision 未被非 default 租户污染，且 saas_tenant_revision 分别推进
        assertEquals(defaultRevBefore, jdbc.queryForObject("SELECT revision FROM cutdemo_revision WHERE id = 1", Long.class));
        assertTrue(jdbc.queryForObject("SELECT revision FROM saas_tenant_revision WHERE tenant_id = 'tenant-a'", Long.class) > 0L);
        assertTrue(jdbc.queryForObject("SELECT revision FROM saas_tenant_revision WHERE tenant_id = 'tenant-b'", Long.class) > 0L);

        // 4. 在全新实例上冷启动验证三租户完全隔离、索引查询零串扰且各自对账 BALANCED
        JdbcInventoryStore reopenedStore = new JdbcInventoryStore(ds);
        RemnantService reopened = new RemnantService(reopenedStore, false);

        assertEquals("DEFAULT-MAT", reopened.getMotherRoll("ROLL-SHARED-001").getRollModel());
        assertEquals("BALANCED", reopened.reconcileInventory().get("status"));

        TenantContext.runWithTenant("tenant-a", () -> {
            assertEquals("MAT-A", reopened.getMotherRoll("ROLL-SHARED-001").getRollModel());
            assertEquals(39500.0, reopened.getMotherRoll("ROLL-SHARED-001").getCurrentRemainingLength(), 1e-6);
            assertEquals("A区-02", reopened.getMotherRoll("ROLL-SHARED-001").getStorageLocation());
            assertEquals(1, reopened.listTasks().size());
            assertEquals("租户A任务", reopened.listTasks().get(0).name());
            assertEquals("A模板", reopened.listTemplatesIndependent().get(0).name());
            assertEquals("MAT-A", reopenedStore.findTaskByExternalRef("EXT-SHARED-001").orElseThrow().value().materialModel());
            assertEquals("MAT-A", reopenedStore.findTaskByReplenishKey("REPLENISH-SHARED-001").orElseThrow().value().materialModel());
            assertEquals("MAT-A", reopenedStore.findSchemeByIdempotencyKey("SCHEME-IDEM-001").orElseThrow().materialModel());
            assertEquals("MAT-A", reopenedStore.findSchemeByMesReceiptNo("MES-SHARED-001").orElseThrow().materialModel());
            assertEquals(1, reopenedStore.findActiveSchemesByPlanId("PLAN-SHARED-001").size());
            assertEquals("MAT-A", reopenedStore.findActiveSchemesByPlanId("PLAN-SHARED-001").get(0).materialModel());
            assertEquals(1, reopenedStore.findSchemesForPlanIds(Set.of("PLAN-SHARED-001"), Set.of()).size());
            assertEquals(1, reopened.inventoryTransfers().size());
            assertEquals("A区-02", reopened.inventoryTransfers().get(0).command().destination());
            assertEquals(1, reopened.inventoryCounts().size());
            assertTrue(reopened.outboxCount() > 0L);
            assertTrue(reopened.outboxFirstEventId().isPresent());
            assertEquals("BALANCED", reopened.reconcileInventory().get("status"));
        });

        TenantContext.runWithTenant("tenant-b", () -> {
            assertEquals("MAT-B", reopened.getMotherRoll("ROLL-SHARED-001").getRollModel());
            assertEquals(59000.0, reopened.getMotherRoll("ROLL-SHARED-001").getCurrentRemainingLength(), 1e-6);
            assertEquals("B区-02", reopened.getMotherRoll("ROLL-SHARED-001").getStorageLocation());
            assertEquals(1, reopened.listTasks().size());
            assertEquals("租户B任务", reopened.listTasks().get(0).name());
            assertEquals("B模板", reopened.listTemplatesIndependent().get(0).name());
            assertEquals("MAT-B", reopenedStore.findTaskByExternalRef("EXT-SHARED-001").orElseThrow().value().materialModel());
            assertEquals("MAT-B", reopenedStore.findSchemeByIdempotencyKey("SCHEME-IDEM-001").orElseThrow().materialModel());
            assertEquals("MAT-B", reopenedStore.findActiveSchemesByPlanId("PLAN-SHARED-001").get(0).materialModel());
            assertEquals(1, reopened.inventoryTransfers().size());
            assertEquals("B区-02", reopened.inventoryTransfers().get(0).command().destination());
            assertEquals(1, reopened.inventoryCounts().size());
            assertEquals("BALANCED", reopened.reconcileInventory().get("status"));
        });

        // 5. 验证 Micrometer 仅注册 default 热池 Gauge（不按租户产生高基数 Gauge）
        assertEquals(6, meterRegistry.find("cutplan.inventory.hot_pool.size").gauges().size());
        assertEquals(1.0, meterRegistry.get("cutplan.inventory.hot_pool.size").tag("pool", "mother_rolls").gauge().value());
    }

    @Test
    void jdbcAndFileConstraintPackStoresIsolateIdenticalPackIdsPerTenant() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();

        JdbcConstraintPackStore jdbcStore = new JdbcConstraintPackStore(ds);
        verifyConstraintPackIsolation(jdbcStore);

        Path fileDir = tempDir.resolve("packs");
        FileConstraintPackStore fileStore = new FileConstraintPackStore(fileDir);
        verifyConstraintPackIsolation(fileStore);

        assertTrue(Files.exists(fileDir.resolve("shared-laser.json")), "default 租户契约包路径必须保持原状");
        assertTrue(Files.exists(fileDir.resolve("tenants").resolve("tenant-b").resolve("shared-laser.json")));
    }

    @Test
    void fileInventoryStoreIsolatesTenantPathsAndSurvivesLruReload() {
        Path baseFile = tempDir.resolve("cutdemo-state.json");
        FileInventoryStore store = new FileInventoryStore(baseFile.toString());
        RemnantService service = new RemnantService(store, false);

        service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-01", "DEFAULT-FILE-MAT", 1500.0, 20000.0, 0, 0.0));
        TenantContext.runWithTenant("tenant-a", () ->
                service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-01", "FILE-MAT-A", 1600.0, 30000.0, 0, 0.0)));
        TenantContext.runWithTenant("tenant-b", () ->
                service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-01", "FILE-MAT-B", 1700.0, 40000.0, 0, 0.0)));

        assertTrue(Files.exists(baseFile), "default 租户文件路径不得改变");
        assertTrue(Files.exists(tempDir.resolve("tenants").resolve("tenant-a").resolve("cutdemo-state.json")));
        assertTrue(Files.exists(tempDir.resolve("tenants").resolve("tenant-b").resolve("cutdemo-state.json")));

        // 触发超过默认 64 租户 LRU 上限的访问，验证被淘汰的 tenant-a 再次访问时能无损从磁盘重载
        for (int i = 1; i <= 66; i++) {
            String tid = "tenant-lru-" + i;
            TenantContext.runWithTenant(tid, () ->
                    service.saveOrUpdateMotherRoll(new MotherRollInfo("ROLL-LRU", "MAT-" + tid, 1200.0, 10000.0, 0, 0.0)));
        }

        assertEquals("DEFAULT-FILE-MAT", service.getMotherRoll("ROLL-01").getRollModel());
        TenantContext.runWithTenant("tenant-a", () -> {
            assertEquals("FILE-MAT-A", service.getMotherRoll("ROLL-01").getRollModel());
            assertEquals("BALANCED", service.reconcileInventory().get("status"));
        });
        TenantContext.runWithTenant("tenant-b", () -> {
            assertEquals("FILE-MAT-B", service.getMotherRoll("ROLL-01").getRollModel());
            assertEquals("BALANCED", service.reconcileInventory().get("status"));
        });

        // 全新 RemnantService 重开校验持久化状态与 per-tenant revision 缓存
        RemnantService reopened = new RemnantService(new FileInventoryStore(baseFile.toString()), false);
        assertEquals("DEFAULT-FILE-MAT", reopened.getMotherRoll("ROLL-01").getRollModel());
        TenantContext.runWithTenant("tenant-a", () ->
                assertEquals("FILE-MAT-A", reopened.getMotherRoll("ROLL-01").getRollModel()));
        TenantContext.runWithTenant("tenant-b", () ->
                assertEquals("FILE-MAT-B", reopened.getMotherRoll("ROLL-01").getRollModel()));
    }

    private static void verifyConstraintPackIsolation(com.example.cutdemotwo.persistence.ConstraintPackStore store) {
        ConstraintPackDescriptor defPack = customPack("shared-laser", "默认激光包", 5.0);
        ConstraintPackDescriptor packA = customPack("shared-laser", "租户A激光包", 8.0);
        ConstraintPackDescriptor packB = customPack("shared-laser", "租户B激光包", 12.0);

        store.save(defPack, "admin");
        TenantContext.runWithTenant("tenant-a", () -> store.save(packA, "user-a"));
        TenantContext.runWithTenant("tenant-b", () -> store.save(packB, "user-b"));

        assertEquals("默认激光包", store.find("shared-laser").orElseThrow().name());
        assertEquals(1, store.listAll().size());

        TenantContext.runWithTenant("tenant-a", () -> {
            assertEquals("租户A激光包", store.find("shared-laser").orElseThrow().name());
            assertEquals(8.0, store.find("shared-laser").orElseThrow().pack().trimLeftMm(), 1e-6);
            assertEquals(1, store.listAll().size());
            assertTrue(store.delete("shared-laser"));
            assertTrue(store.find("shared-laser").isEmpty());
        });

        // 删除 tenant-a 后，default 与 tenant-b 毫发无损
        assertEquals("默认激光包", store.find("shared-laser").orElseThrow().name());
        TenantContext.runWithTenant("tenant-b", () -> {
            assertEquals("租户B激光包", store.find("shared-laser").orElseThrow().name());
            assertEquals(12.0, store.find("shared-laser").orElseThrow().pack().trimLeftMm(), 1e-6);
        });
    }

    private static ConstraintPackDescriptor customPack(String id, String name, double trimLeft) {
        ConstraintPack pack = new ConstraintPack(
                id, name, trimLeft, 5.0, 5.0, 5.0, 2.0, 1000L,
                false, 3.0, 40.0, false, 0.0, 20.0
        );
        return new ConstraintPackDescriptor(id, name, "multi-tenant test", List.of("CONTOUR", "ORTHOGONAL"), pack, Boolean.FALSE);
    }

    private static SchedulingScheme buildScheme(
            String schemeId, String idemKey, String mesReceipt, String taskId,
            String rollId, String materialModel, String planId
    ) {
        return new SchedulingScheme(
                schemeId, idemKey, "方案-" + materialModel, "RECT_2D", "SHORTEN", "S1", "策略",
                taskId, "任务-" + materialModel, "EXT-SHARED-001", "STOCK_ROLL", rollId, null, materialModel,
                1800.0, 1000.0, 0.0, 400.0, 0.0, 0.0, 72.0, 0.48,
                4, 5, 0, false, Map.of("1", 4), List.of(planId), null,
                SchedulingScheme.STATE_READY_TO_CUT, null, null, null, null,
                "2026-12-05T00:00:00", null, null, null, null, List.of(), mesReceipt
        );
    }
}
