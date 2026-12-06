package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.business.model.IntegrationProgress;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 持久化兼容、{@link FileIntegrationDeliveryStore} 并发读写锁及 {@link JsonMapperSupport} 基本类型容错/严格性回归测试。
 */
class PersistenceAndMapperRegressionTests {

    @TempDir
    Path tempDir;

    @AfterEach
    void cleanupTenant() {
        TenantContext.clear();
    }

    record PrimitiveRecord(int count, long revision, boolean active, String label) {}

    @Test
    void legacyFileInventoryStoreMissingRevisionLoadsCleanlyAndSavesRoundTrip() throws Exception {
        // 1. 缺失 revision / remnantSeq / defectSeq 与新集合字段的历史精简 JSON（先探 revision 再 load）
        Path legacyPath = tempDir.resolve("legacy-missing-rev.json");
        String legacyJson = """
                {
                  "rolls": [
                    {
                      "rollId": "ROLL-LEGACY-01",
                      "model": "TC-100",
                      "width": 2000.0,
                      "totalLength": 10000.0,
                      "usedLength": 1000.0,
                      "currentRemainingLength": 9000.0,
                      "inspectionStatus": "PASSED"
                    }
                  ],
                  "remnants": [],
                  "receipts": {},
                  "tasks": {},
                  "plans": {}
                }
                """;
        Files.writeString(legacyPath, legacyJson, StandardCharsets.UTF_8);

        FileInventoryStore storeA = new FileInventoryStore(legacyPath.toString());
        assertEquals(0L, storeA.currentRevision());
        InventorySnapshot loadedA = storeA.load();
        assertNotNull(loadedA);
        assertEquals(0L, loadedA.revision());
        assertEquals(0, loadedA.remnantSeq());
        assertEquals(0, loadedA.defectSeq());
        assertEquals(1, loadedA.rolls().size());
        assertEquals("ROLL-LEGACY-01", loadedA.rolls().get(0).getRollId());
        assertEquals(0L, storeA.currentRevision());

        long nextRev = storeA.save(loadedA);
        assertEquals(1L, nextRev);
        assertEquals(1L, storeA.currentRevision());

        FileInventoryStore reopened = new FileInventoryStore(legacyPath.toString());
        assertEquals(1L, reopened.currentRevision());
        InventorySnapshot reloaded = reopened.load();
        assertNotNull(reloaded);
        assertEquals(1L, reloaded.revision());
        assertEquals(1, reloaded.rolls().size());
        assertEquals("ROLL-LEGACY-01", reloaded.rolls().get(0).getRollId());

        // 2. 显式包含 "revision": null（先 load 再 currentRevision，以及先 currentRevision 再 load）
        Path nullRevPath = tempDir.resolve("legacy-null-rev.json");
        String nullRevJson = """
                {
                  "rolls": [],
                  "remnants": [],
                  "receipts": {},
                  "remnantSeq": null,
                  "defectSeq": null,
                  "tasks": {},
                  "plans": {},
                  "revision": null
                }
                """;
        Files.writeString(nullRevPath, nullRevJson, StandardCharsets.UTF_8);

        FileInventoryStore storeB = new FileInventoryStore(nullRevPath.toString());
        InventorySnapshot loadedB = storeB.load();
        assertNotNull(loadedB);
        assertEquals(0L, loadedB.revision());
        assertEquals(0, loadedB.remnantSeq());
        assertEquals(0, loadedB.defectSeq());
        assertEquals(0L, storeB.currentRevision());

        // 冷实例先调 currentRevision() 探测 "revision": null
        FileInventoryStore storeBCold = new FileInventoryStore(nullRevPath.toString());
        assertEquals(0L, storeBCold.currentRevision());

        // 3. 多租户隔离目录下的缺失 revision 历史快照
        Path tenantBase = tempDir.resolve("tenant-stock.json");
        TenantContext.runWithTenant("tenant-legacy", () -> {
            try {
                Path tenantFile = tenantBase.getParent().resolve("tenants").resolve("tenant-legacy").resolve("tenant-stock.json");
                Files.createDirectories(tenantFile.getParent());
                Files.writeString(tenantFile, legacyJson, StandardCharsets.UTF_8);
                FileInventoryStore tenantStore = new FileInventoryStore(tenantBase.toString());
                InventorySnapshot snap = tenantStore.load();
                assertNotNull(snap);
                assertEquals(0L, snap.revision());
                assertEquals(1L, tenantStore.save(snap));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    @Test
    void fileIntegrationDeliveryStoreReentrantReadWriteLockConcurrencyStress() throws Exception {
        Path deliveryDir = tempDir.resolve("deliveries-stress");
        try (FileIntegrationDeliveryStore store = new FileIntegrationDeliveryStore(deliveryDir)) {
            int writerThreads = 6;
            int readerThreads = 4;
            int writesPerThread = 25;
            int readsPerThread = 80;
            ExecutorService pool = Executors.newFixedThreadPool(writerThreads + readerThreads);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger successfulUpdates = new AtomicInteger();
            AtomicLong maxObservedVersion = new AtomicLong(0L);
            List<Future<?>> futures = new ArrayList<>();

            try {
                for (int w = 0; w < writerThreads; w++) {
                    final int workerId = w;
                    futures.add(pool.submit((Callable<Void>) () -> {
                        start.await();
                        String consumer = (workerId % 2 == 0) ? "wms" : "erp";
                        for (int iter = 0; iter < writesPerThread; iter++) {
                            final int seq = iter;
                            String marker = "attempt-" + workerId + "-" + seq;
                            String status = (seq % 3 == 0) ? "ACKNOWLEDGED" : "LEASED";
                            store.update(consumer, before -> {
                                List<IntegrationProgress.Attempt> nextAttempts = new ArrayList<>(before.attempts());
                                nextAttempts.add(new IntegrationProgress.Attempt(
                                        marker,
                                        null,
                                        "evt-" + workerId + "-" + seq,
                                        seq + 1L,
                                        1,
                                        "tok-" + marker,
                                        2000L + seq,
                                        status,
                                        "ACKNOWLEDGED".equals(status) ? "WMS-" + marker : null,
                                        "REJECTED".equals(status) ? "reason-" + seq : null
                                ));
                                IntegrationProgress next = new IntegrationProgress(
                                        before.version(),
                                        "wms-stream",
                                        before.acknowledgedThrough() + ("ACKNOWLEDGED".equals(status) ? 1L : 0L),
                                        nextAttempts
                                );
                                return new IntegrationDeliveryStore.Change<>(next, marker);
                            });
                            successfulUpdates.incrementAndGet();
                        }
                        return null;
                    }));
                }

                for (int r = 0; r < readerThreads; r++) {
                    final int readerId = r;
                    futures.add(pool.submit((Callable<Void>) () -> {
                        start.await();
                        String consumer = (readerId % 2 == 0) ? "wms" : "erp";
                        long lastVersion = 0L;
                        for (int i = 0; i < readsPerThread; i++) {
                            IntegrationProgress progress = store.read(consumer);
                            assertNotNull(progress);
                            assertTrue(progress.version() >= lastVersion,
                                    "并发读回退：consumer=" + consumer + " prev=" + lastVersion + " cur=" + progress.version());
                            lastVersion = progress.version();
                            maxObservedVersion.accumulateAndGet(lastVersion, Math::max);
                            // 迭代 attempts 验证无并发修改异常且数据完整
                            for (var att : progress.attempts()) {
                                assertNotNull(att.requestId());
                                assertNotNull(att.state());
                            }
                        }
                        return null;
                    }));
                }

                start.countDown();
                for (Future<?> f : futures) {
                    f.get(30, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            assertEquals(writerThreads * writesPerThread, successfulUpdates.get());
            IntegrationProgress wmsFinal = store.read("wms");
            IntegrationProgress erpFinal = store.read("erp");
            int expectedPerConsumer = (writerThreads / 2) * writesPerThread;
            assertEquals(expectedPerConsumer, wmsFinal.version(), "wms 并发更新不得丢失");
            assertEquals(expectedPerConsumer, wmsFinal.attempts().size(), "wms attempts 不得丢失");
            assertEquals(expectedPerConsumer, erpFinal.version(), "erp 并发更新不得丢失");
            assertEquals(expectedPerConsumer, erpFinal.attempts().size(), "erp attempts 不得丢失");
            assertTrue(maxObservedVersion.get() > 0L);
        }
    }

    @Test
    void jsonMapperSupportNullPrimitivesAndStrictnessParity() throws Exception {
        String nullPrimitiveJson = """
                {"count": null, "revision": null, "active": null, "label": "ok"}
                """;
        String missingPrimitiveJson = """
                {"label": "ok"}
                """;

        // DEFAULT 关闭 FAIL_ON_NULL_FOR_PRIMITIVES，兼容 null 与缺失基本类型
        PrimitiveRecord fromNull = JsonMapperSupport.DEFAULT.readValue(nullPrimitiveJson, PrimitiveRecord.class);
        assertEquals(0, fromNull.count());
        assertEquals(0L, fromNull.revision());
        assertFalse(fromNull.active());
        assertEquals("ok", fromNull.label());

        PrimitiveRecord fromMissing = JsonMapperSupport.DEFAULT.readValue(missingPrimitiveJson, PrimitiveRecord.class);
        assertEquals(0, fromMissing.count());
        assertEquals(0L, fromMissing.revision());
        assertFalse(fromMissing.active());

        // STRICT_API / STRICT_API_MISSING_CREATOR / STRICT_QUALITY 必须严格拒绝 null 基本类型、浮点强转、未知字段与尾部垃圾
        for (var strictMapper : List.of(
                JsonMapperSupport.STRICT_API,
                JsonMapperSupport.STRICT_API_MISSING_CREATOR,
                JsonMapperSupport.STRICT_QUALITY)) {
            assertThrows(Exception.class, () -> strictMapper.readValue(nullPrimitiveJson, PrimitiveRecord.class));
            assertThrows(Exception.class, () -> strictMapper.readValue(
                    "{\"count\": 1.5, \"revision\": 1, \"active\": true, \"label\": \"x\"}", PrimitiveRecord.class));
            assertThrows(Exception.class, () -> strictMapper.readValue(
                    "{\"count\": 1, \"revision\": 1, \"active\": true, \"label\": \"x\", \"extra\": 1}", PrimitiveRecord.class));
            assertThrows(Exception.class, () -> strictMapper.readValue(
                    "{\"count\": 1, \"revision\": 1, \"active\": true, \"label\": \"x\"} {}", PrimitiveRecord.class));
        }

        // STRICT_API_MISSING_CREATOR 与 STRICT_QUALITY 额外拒绝缺失构造参数
        assertThrows(Exception.class, () -> JsonMapperSupport.STRICT_API_MISSING_CREATOR.readValue(
                missingPrimitiveJson, PrimitiveRecord.class));
        assertThrows(Exception.class, () -> JsonMapperSupport.STRICT_QUALITY.readValue(
                missingPrimitiveJson, PrimitiveRecord.class));

        // 探测 STRICT_NO_FLOAT_TO_INT（Jackson 3 默认 FAIL_ON_NULL_FOR_PRIMITIVES 行为与注释一致性）
        assertThrows(Exception.class, () -> JsonMapperSupport.STRICT_NO_FLOAT_TO_INT.readValue(
                nullPrimitiveJson, PrimitiveRecord.class));
    }
}
