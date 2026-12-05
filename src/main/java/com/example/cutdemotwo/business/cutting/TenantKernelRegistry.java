package com.example.cutdemotwo.business.cutting;

import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.HotColdModels;
import com.example.cutdemotwo.persistence.InventorySnapshot;
import com.example.cutdemotwo.persistence.InventoryStore;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.DoubleSupplier;

/**
 * 多租户 {@link InventoryStateKernel} 注册表：
 * <ul>
 *   <li>每个租户拥有独立的 {@link InventoryStateKernel} 与独立读写锁，彻底消除跨租户内存串扰与锁争用；</li>
 *   <li>{@code "default"} 租户常驻固定（永不淘汰）且仅为其注册 Micrometer 热池 Gauge，避免高基数租户标签膨胀；</li>
 *   <li>非默认租户按访问顺序（access-order）受有界 LRU 缓存管理（默认上限 64 含 {@code default}），首次访问时在
 *       {@link TenantContext#withTenant} 作用域下按需从底层 {@link InventoryStore} 懒加载。</li>
 * </ul>
 */
final class TenantKernelRegistry {
    static final int DEFAULT_MAX_CAPACITY = 64;

    private final InventoryStore store;
    private final InventoryTelemetryRecorder tenantTelemetry;
    private final InventoryStateKernel defaultKernel;
    private final boolean defaultBootstrapped;
    private final int maxNonDefaultTenants;
    private final ReentrantLock registryLock = new ReentrantLock();
    private final LinkedHashMap<String, InventoryStateKernel> lruKernels;
    private final Map<String, CompletableFuture<InventoryStateKernel>> inFlightLoads = new HashMap<>();

    TenantKernelRegistry(InventoryStore store, InventoryTelemetryRecorder telemetry) {
        this(store, telemetry, DEFAULT_MAX_CAPACITY);
    }

    TenantKernelRegistry(InventoryStore store, InventoryTelemetryRecorder telemetry, int maxCapacity) {
        this.store = Objects.requireNonNull(store, "store");
        InventoryTelemetryRecorder safeTelemetry = telemetry == null ? InventoryTelemetryRecorder.NOOP : telemetry;
        this.tenantTelemetry = writeOnlyTelemetry(safeTelemetry);
        int boundedCapacity = Math.max(2, maxCapacity);
        this.maxNonDefaultTenants = boundedCapacity - 1;
        this.lruKernels = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, InventoryStateKernel> eldest) {
                return size() > maxNonDefaultTenants;
            }
        };
        this.defaultKernel = new InventoryStateKernel(store, safeTelemetry);
        this.defaultBootstrapped = TenantContext.withTenant(
                TenantContext.DEFAULT_TENANT_ID,
                () -> bootstrapKernel(this.defaultKernel)
        );
    }

    boolean isDefaultBootstrapped() {
        return defaultBootstrapped;
    }

    InventoryStateKernel defaultKernel() {
        return defaultKernel;
    }

    InventoryStateKernel current() {
        return forTenant(TenantContext.currentTenantId());
    }

    InventoryStateKernel forTenant(String rawTenantId) {
        String tenantId = TenantContext.normalizeTenantId(rawTenantId);
        if (TenantContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            return defaultKernel;
        }
        CompletableFuture<InventoryStateKernel> future;
        boolean creator = false;
        registryLock.lock();
        try {
            InventoryStateKernel existing = lruKernels.get(tenantId);
            if (existing != null) {
                return existing;
            }
            future = inFlightLoads.get(tenantId);
            if (future == null) {
                future = new CompletableFuture<>();
                inFlightLoads.put(tenantId, future);
                creator = true;
            }
        } finally {
            registryLock.unlock();
        }
        if (!creator) {
            try {
                return future.join();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) throw re;
                if (cause instanceof Error err) throw err;
                throw new RuntimeException(cause);
            }
        }
        try {
            InventoryStateKernel created = new InventoryStateKernel(store, tenantTelemetry);
            TenantContext.withTenant(tenantId, () -> bootstrapKernel(created));
            registryLock.lock();
            try {
                if (inFlightLoads.get(tenantId) == future) {
                    inFlightLoads.remove(tenantId);
                    lruKernels.put(tenantId, created);
                }
            } finally {
                registryLock.unlock();
            }
            future.complete(created);
            return created;
        } catch (Throwable t) {
            registryLock.lock();
            try {
                if (inFlightLoads.get(tenantId) == future) {
                    inFlightLoads.remove(tenantId);
                }
            } finally {
                registryLock.unlock();
            }
            future.completeExceptionally(t);
            if (t instanceof RuntimeException re) throw re;
            if (t instanceof Error err) throw err;
            throw new RuntimeException(t);
        }
    }

    int cachedTenantCount() {
        registryLock.lock();
        try {
            return 1 + lruKernels.size();
        } finally {
            registryLock.unlock();
        }
    }

    boolean isCached(String rawTenantId) {
        String tenantId = TenantContext.normalizeTenantId(rawTenantId);
        if (TenantContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            return true;
        }
        registryLock.lock();
        try {
            return lruKernels.containsKey(tenantId);
        } finally {
            registryLock.unlock();
        }
    }

    void evict(String rawTenantId) {
        String tenantId = TenantContext.normalizeTenantId(rawTenantId);
        if (TenantContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            return;
        }
        registryLock.lock();
        try {
            lruKernels.remove(tenantId);
            inFlightLoads.remove(tenantId);
        } finally {
            registryLock.unlock();
        }
    }

    private boolean bootstrapKernel(InventoryStateKernel kernel) {
        if (store.supportsHotColdLoading()) {
            HotColdModels.HotInventoryBootstrap hot = store.loadHotSnapshot();
            if (hot != null) {
                kernel.restoreHot(hot);
                return true;
            }
            return false;
        }
        InventorySnapshot loaded = store.load();
        if (loaded != null) {
            kernel.restore(loaded);
            return true;
        }
        return false;
    }

    private static InventoryTelemetryRecorder writeOnlyTelemetry(InventoryTelemetryRecorder delegate) {
        if (delegate == null || delegate == InventoryTelemetryRecorder.NOOP) {
            return InventoryTelemetryRecorder.NOOP;
        }
        return new InventoryTelemetryRecorder() {
            @Override
            public void recordWriteMutation(String eventType, long lockWaitNanos, long holdNanos, String outcome) {
                delegate.recordWriteMutation(eventType, lockWaitNanos, holdNanos, outcome);
            }

            @Override
            public void registerHotPoolGauge(String pool, DoubleSupplier sizeSupplier) {
                // 非 default 租户不注册独立热池 Gauge，防止 Micrometer 产生无界高基数指标
            }
        };
    }
}
