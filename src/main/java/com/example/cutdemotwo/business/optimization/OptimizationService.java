package com.example.cutdemotwo.business.optimization;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.api.NestingSolver;
import com.example.cutdemotwo.algorithm.api.SolverTelemetryRecorder;
import com.example.cutdemotwo.contracts.jobs.*;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.*;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/**
 * 统一计算作业应用层：
 * - 2D（nestingExecutor）与 1D（slittingExecutor）算力双池物理隔离，长耗时 1D 精修绝不阻塞 2D 实时排样；
 * - 消除全类 synchronized(this)，校验与只读查询零锁竞争，单作业状态迁移采用按 jobId 细粒度锁；
 * - 内置 SSE 实时进度与终态广播中心，支持超时/断连自动注销与零内存泄漏回收；
 * - 仅调度计算与归档验证结果，不改写任何业务库存。
 */
@Service
public class OptimizationService implements AutoCloseable {
    public static class Failure extends OptimizationFailure {
        public Failure(String code, String message, int status, boolean retryable) {
            super(code, message, status, retryable);
        }
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OptimizationService.class);
    private static final long CLEANUP_INTERVAL_MINUTES = 5L;
    private static final long DEFAULT_TERMINAL_RETENTION_HOURS = 168L;
    private static final String DEFAULT_SLITTING_CHILD_XMX = "768m";
    private static final int MAX_NESTING_TIME_LIMIT_SECONDS = 60;
    private static final int MAX_SLITTING_TIME_LIMIT_SECONDS = 180;

    private final NestingSolver solvers;
    private final ISlittingSolverEngine slitting;
    private final Map<String, ISlittingSolverEngine> slittingEngines;
    private final OptimizationJobStore store;
    private final LeasedOptimizationJobStore shared;

    private final int workers;
    private final int slittingWorkers;
    private final int queueCapacity;
    private final int maxStored;
    private final long terminalRetentionHours;
    private final long terminalRetentionMillis;
    private final int slittingMaxHeapMiB;

    private final OptimizationSseHub sseHub = new OptimizationSseHub();
    private final SolverTelemetryRecorder telemetry;
    private final OptimizationExecutionPool executionPool;

    /** 细粒度并发状态表（替代原全类 synchronized(this)） */
    private final ConcurrentHashMap<String, StoredOptimizationJob> documents = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> keys = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> jobLocks = new ConcurrentHashMap<>();

    /** 仅用于文件模式新作业准入与淘汰的短临界区锁（锁外完成几何校验与哈希，不阻塞只读查询） */
    private final Object fileAdmissionLock = new Object();
    private final ExecutorService slittingProbeExecutor;
    private final Map<String, CompletableFuture<Boolean>> slittingAvailabilityProbes;
    private volatile boolean closing;
    private volatile boolean storageFailed;

    public OptimizationService(NestingSolver solvers,
                               ISlittingSolverEngine slitting,
                               OptimizationJobStore store,
                               int workers, int queueCapacity, int maxStored) {
        this(solvers, slitting, store, workers, queueCapacity, maxStored,
                DEFAULT_TERMINAL_RETENTION_HOURS, DEFAULT_SLITTING_CHILD_XMX, 0);
    }

    public OptimizationService(NestingSolver solvers,
                               ISlittingSolverEngine slitting,
                               OptimizationJobStore store,
                               int workers, int queueCapacity, int maxStored,
                               long terminalRetentionHours, String slittingChildXmx) {
        this(solvers, slitting, store, workers, queueCapacity, maxStored,
                terminalRetentionHours, slittingChildXmx, 0);
    }

    public OptimizationService(NestingSolver solvers,
                               ISlittingSolverEngine slitting,
                               OptimizationJobStore store,
                               int workers, int queueCapacity, int maxStored,
                               long terminalRetentionHours, String slittingChildXmx,
                               int configuredSlittingWorkers) {
        this(solvers, slitting, store, workers, queueCapacity, maxStored,
                terminalRetentionHours, slittingChildXmx, configuredSlittingWorkers, List.of());
    }

    public OptimizationService(NestingSolver solvers,
                               ISlittingSolverEngine slitting,
                               OptimizationJobStore store,
                               int workers, int queueCapacity, int maxStored,
                               long terminalRetentionHours, String slittingChildXmx,
                               int configuredSlittingWorkers,
                               List<ISlittingSolverEngine> availableSlittingEngines) {
        this(solvers, slitting, store, workers, queueCapacity, maxStored,
                terminalRetentionHours, slittingChildXmx, configuredSlittingWorkers,
                availableSlittingEngines, SolverTelemetryRecorder.NOOP);
    }

    @Autowired
    public OptimizationService(NestingSolver solvers,
                               ISlittingSolverEngine slitting,
                               OptimizationJobStore store,
                               @Value("${cutdemo.jobs.workers:6}") int workers,
                               @Value("${cutdemo.jobs.queue-capacity:32}") int queueCapacity,
                               @Value("${cutdemo.jobs.max-stored:1000}") int maxStored,
                               @Value("${cutdemo.jobs.terminal-retention-hours:168}") long terminalRetentionHours,
                               @Value("${cutdemo.slitting.child-xmx:768m}") String slittingChildXmx,
                               @Value("${cutdemo.jobs.slitting-workers:0}") int configuredSlittingWorkers,
                               @Autowired(required = false) List<ISlittingSolverEngine> availableSlittingEngines,
                               @Autowired(required = false) SolverTelemetryRecorder telemetry) {
        this.solvers = solvers;
        this.slitting = slitting;
        this.slittingEngines = OptimizationResultSupport.buildSlittingEngineMap(slitting, availableSlittingEngines);
        this.store = store;
        this.workers = workers;
        this.queueCapacity = queueCapacity;
        this.maxStored = maxStored;
        this.shared = store instanceof LeasedOptimizationJobStore leased ? leased : null;
        this.telemetry = telemetry == null ? SolverTelemetryRecorder.NOOP : telemetry;

        if (workers < 1 || workers > 16 || queueCapacity < 1 || queueCapacity > 1000
                || maxStored < 1 || terminalRetentionHours < 0
                || configuredSlittingWorkers < 0 || configuredSlittingWorkers > 16) {
            store.close();
            throw new IllegalArgumentException("计算作业并发、排队、归档限额或保留时长配置无效");
        }
        this.slittingWorkers = configuredSlittingWorkers > 0
                ? configuredSlittingWorkers
                : Math.max(1, Math.min(2, workers));
        try {
            this.slittingMaxHeapMiB = parseHeapMiB(slittingChildXmx);
        } catch (IllegalArgumentException invalidXmx) {
            store.close();
            throw invalidXmx;
        }
        this.terminalRetentionHours = terminalRetentionHours;
        this.terminalRetentionMillis = TimeUnit.HOURS.toMillis(terminalRetentionHours);
        this.slittingProbeExecutor = startProbeExecutor(this.slittingEngines.size());
        this.slittingAvailabilityProbes = startSlittingAvailabilityProbes(this.slitting, this.slittingEngines, this.slittingProbeExecutor);
        this.executionPool = new OptimizationExecutionPool(
                solvers, slitting, this.slittingEngines, shared, sseHub, workers, this.slittingWorkers, queueCapacity, this.telemetry);

        try {
            if (shared != null) {
                shared.configure(workers, queueCapacity, maxStored);
                executionPool.scheduleSharedDispatch(200);
            } else {
                for (var document : store.loadAllTenants()) {
                    var job = document.job();
                    String scopedKey = scopedIdempotencyKey(document.effectiveTenantId(), document.idempotencyKey());
                    if (keys.putIfAbsent(scopedKey, job.id()) != null
                            || documents.putIfAbsent(job.id(), document) != null) {
                        throw new IllegalStateException("作业存储中存在重复身份或幂等键");
                    }
                    if (!job.terminal()) {
                        persist(OptimizationResultSupport.transition(document, "FAILED", "STOPPED", "PROCESS_RESTARTED",
                                "服务重启打断了作业；未自动重算，请使用新的幂等键重试", null));
                    }
                }
            }
            executionPool.scheduleCleanup(this::cleanupExpiredTerminalJobs, CLEANUP_INTERVAL_MINUTES);
        } catch (RuntimeException error) {
            this.slittingProbeExecutor.shutdownNow();
            executionPool.shutdownNowAndCloseStore(store);
            throw error;
        }
    }

    static int parseHeapMiB(String raw) {
        return OptimizationResultSupport.parseHeapMiB(raw);
    }

    private static ExecutorService startProbeExecutor(int engineCount) {
        int threads = Math.max(1, Math.min(4, engineCount));
        var seq = new java.util.concurrent.atomic.AtomicInteger(1);
        return Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "slitting-cap-probe-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    private static Map<String, CompletableFuture<Boolean>> startSlittingAvailabilityProbes(
            ISlittingSolverEngine primary,
            Map<String, ISlittingSolverEngine> engines,
            ExecutorService executor
    ) {
        Map<String, CompletableFuture<Boolean>> probes = new LinkedHashMap<>();
        for (var entry : engines.entrySet()) {
            ISlittingSolverEngine engine = entry.getValue();
            probes.put(entry.getKey(), CompletableFuture.supplyAsync(() -> safeIsAvailable(engine), executor));
        }
        if (primary != null && !probes.containsKey(primary.getEngineType())) {
            probes.put(primary.getEngineType(), CompletableFuture.supplyAsync(() -> safeIsAvailable(primary), executor));
        }
        return Collections.unmodifiableMap(probes);
    }

    private static boolean safeIsAvailable(ISlittingSolverEngine engine) {
        if (engine == null) return false;
        try {
            return engine.isAvailable();
        } catch (RuntimeException | Error ignored) {
            return false;
        }
    }

    private void awaitFastSlittingProbes(long maxWaitMillis) {
        List<CompletableFuture<Boolean>> pending = slittingAvailabilityProbes.values().stream()
                .filter(f -> !f.isDone())
                .toList();
        if (pending.isEmpty()) {
            return;
        }
        try {
            CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                    .get(maxWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException ignored) {
            // 超时时绝不阻塞调用线程，未完成探针返回 false 并由后台线程继续完成缓存
        }
    }

    boolean isSlittingEngineAvailableNonBlocking(ISlittingSolverEngine engine) {
        if (engine == null) return false;
        CompletableFuture<Boolean> probe = slittingAvailabilityProbes.get(engine.getEngineType());
        return probe != null && probe.getNow(false);
    }

    public boolean isAnySlittingEngineAvailableNonBlocking() {
        awaitFastSlittingProbes(30L);
        return slittingAvailabilityProbes.values().stream().anyMatch(f -> Boolean.TRUE.equals(f.getNow(false)));
    }

    public Map<String, Object> capabilities() {
        awaitFastSlittingProbes(30L);
        var slittingList = slittingEngines.values().stream()
                .map(engine -> Map.<String, Object>of(
                        "id", engine.getEngineType(),
                        "available", isSlittingEngineAvailableNonBlocking(engine),
                        "default", engine == slitting || Objects.equals(engine.getEngineType(), slitting.getEngineType()),
                        "cancellation", "isolated-process",
                        "maxOrders", 500,
                        "maxTotalProducedRolls", 100000,
                        "lengthResolutionMm", 1,
                        "maxTimeLimitSeconds", MAX_SLITTING_TIME_LIMIT_SECONDS))
                .toList();
        return Map.ofEntries(
                Map.entry("schemaVersion", "2.0"),
                Map.entry("problemTypes", List.of("NESTING_2D", "SLITTING_1D")),
                Map.entry("inputProfile", "nesting-v1"),
                Map.entry("inputProfiles", List.of("nesting-v1", "slitting-v1")),
                Map.entry("slittingEngine", Map.of(
                        "id", slitting.getEngineType(),
                        "available", isSlittingEngineAvailableNonBlocking(slitting),
                        "cancellation", "isolated-process",
                        "maxOrders", 500,
                        "maxTotalProducedRolls", 100000,
                        "lengthResolutionMm", 1,
                        "maxHeapMiB", slittingMaxHeapMiB,
                        "maxTimeLimitSeconds", MAX_SLITTING_TIME_LIMIT_SECONDS)),
                Map.entry("slittingEngines", slittingList),
                Map.entry("engines", solvers.capabilities()),
                Map.entry("limits", Map.ofEntries(
                        Map.entry("workers", workers),
                        Map.entry("nestingWorkers", workers),
                        Map.entry("slittingWorkers", slittingWorkers),
                        Map.entry("queueCapacity", queueCapacity),
                        Map.entry("maxStoredJobs", maxStored),
                        Map.entry("terminalRetentionHours", terminalRetentionHours),
                        Map.entry("maxRequestBytes", 262144),
                        Map.entry("maxPieces", 10000),
                        Map.entry("maxContourPieces", 200),
                        Map.entry("maxTimeLimitSeconds", MAX_NESTING_TIME_LIMIT_SECONDS),
                        Map.entry("maxNestingTimeLimitSeconds", MAX_NESTING_TIME_LIMIT_SECONDS),
                        Map.entry("maxSlittingTimeLimitSeconds", MAX_SLITTING_TIME_LIMIT_SECONDS))),
                Map.entry("features", Map.of(
                        "polling", true,
                        "cancellation", "cooperative-request",
                        "hardPreemption", false,
                        "progress", "sse-and-poll",
                        "storage", shared == null ? "single-dispatcher-local-files" : "jdbc-leases",
                        "distributedWorkers", shared != null,
                        "sse", true,
                        "inventoryWrites", false)),
                Map.entry("units", Map.of("length", "mm", "area", "mm2")),
                Map.entry("strategies", List.of(
                        Map.of("id", "marker-shortening", "version", "1", "maxTrials", 12),
                        Map.of("id", "marker-shortening", "version", "2", "maxTrials", 12))));
    }

    public ProblemCheck validate(OptimizationRequest request) {
        try {
            return OptimizationResultSupport.validateProblemRequest(request, solvers, slitting, slittingEngines);
        } catch (OptimizationFailure failure) {
            throw toFailure(failure);
        }
    }

    /**
     * 订阅指定作业的实时 SSE 事件流（契约：progress 阶段推送 + 终态 done 推送并自动优雅关闭）。
     * 作业不存在抛 404；已处于终态直接推送一次 done 并立即关闭，绝不泄漏监听器内存。
     */
    public SseEmitter subscribeEvents(String jobId) {
        var initial = required(jobId);
        String tenantId = TenantContext.currentTenantId();
        return sseHub.subscribe(
                initial,
                () -> TenantContext.withTenant(tenantId, () -> findForCurrentTenant(jobId)),
                () -> executionPool.resolveAttempt(jobId)
        );
    }

    /** 返回当前活跃 SSE 监听器总数（供运维监控与内存泄漏专项单测核验）。 */
    int activeEventSubscriberCount() {
        return sseHub.activeSubscriberCount();
    }

    private Object lockFor(String id) {
        return jobLocks.computeIfAbsent(id, k -> new Object());
    }

    public OptimizationJob submit(String key, OptimizationRequest input) {
        return submit(key, input, null);
    }

    /** 提交计算作业并可选归档不可变的工作台来源上下文（来源上下文不参与输入哈希计算）。 */
    public OptimizationJob submit(String key, OptimizationRequest input, WorkbenchJobSource workbenchSource) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}"))
            throw new Failure("INVALID_INPUT", "Idempotency-Key 必须为 8–128 个字母、数字或 . _ : -", 400, false);
        if (input == null)
            throw new Failure("INVALID_INPUT", "请求不能为空", 400, false);

        String inputHash = hash(input);
        String tenantId = TenantContext.currentTenantId();

        if (shared != null) {
            // 共享模式全程零应用层大锁：DB 事务保证租户内幂等与全局配额，几何校验在锁外完成。
            var existing = shared.findByKey(key);
            if (existing != null) {
                assertIdempotencyMatch(existing, inputHash, workbenchSource);
                return existing.job();
            }
            if (closing) throw new Failure("SERVICE_UNAVAILABLE", "作业服务正在关闭", 503, true);
            validate(input);
            String id = UUID.randomUUID().toString();
            var job = new OptimizationJob(id, "2.0", input.clientRequestId(), inputHash, "QUEUED", "QUEUED",
                    Instant.now().toString(), null, null, input.problem().timeLimitSeconds(), null, null, "已持久化，等待计算");
            try {
                var stored = shared.submitOrGet(new StoredOptimizationJob(key, input, job, null, workbenchSource, tenantId));
                assertIdempotencyMatch(stored, inputHash, workbenchSource);
                sseHub.publishJobEvent(stored, 1);
                return stored.job();
            } catch (OptimizationFailure failure) {
                throw toFailure(failure);
            }
        }

        // 文件模式快速无锁幂等热路径（按租户隔离幂等键命名空间）
        String scopedKey = scopedIdempotencyKey(tenantId, key);
        String existingId = keys.get(scopedKey);
        if (existingId != null) {
            var old = documents.get(existingId);
            if (old != null) {
                assertIdempotencyMatch(old, inputHash, workbenchSource);
                return old.job();
            }
        }

        if (closing || storageFailed)
            throw new Failure("SERVICE_UNAVAILABLE", "作业服务暂不可受理，请检查服务与持久化状态", 503, true);

        // 耗时几何校验严格在锁外执行，不阻塞任何其他作业的查询、取消或提交。
        validate(input);

        StoredOptimizationJob accepted;
        OptimizationExecutionPool.PendingEntry pendingEntry;
        synchronized (fileAdmissionLock) {
            String doubleCheckId = keys.get(scopedKey);
            if (doubleCheckId != null) {
                var old = documents.get(doubleCheckId);
                if (old != null) {
                    assertIdempotencyMatch(old, inputHash, workbenchSource);
                    return old.job();
                }
            }
            if (closing || storageFailed)
                throw new Failure("SERVICE_UNAVAILABLE", "作业服务暂不可受理，请检查服务与持久化状态", 503, true);
            if (executionPool.pendingSize() >= workers + queueCapacity)
                throw new Failure("QUOTA_EXCEEDED", "作业并发/排队限额已满；请稍后重试", 429, true);
            if (documents.size() >= maxStored) {
                evictTerminalJobsFileModeLocked(true);
            }
            if (documents.size() >= maxStored)
                throw new Failure("QUOTA_EXCEEDED", "作业归档限额已满且无终态作业可清理；请等待活跃作业完成后重试", 429, true);

            String id = UUID.randomUUID().toString();
            var job = new OptimizationJob(id, "2.0", input.clientRequestId(), inputHash, "QUEUED", "QUEUED",
                    Instant.now().toString(), null, null, input.problem().timeLimitSeconds(), null, null, "已持久化，等待计算");
            accepted = new StoredOptimizationJob(key, input, job, null, workbenchSource, tenantId);
            synchronized (lockFor(id)) {
                persist(accepted);
            }
            keys.put(scopedKey, id);
            pendingEntry = executionPool.registerPending(id, input.problemType(), () -> execute(id));
        }

        String id = accepted.job().id();
        try {
            executionPool.submitPending(pendingEntry);
        } catch (RejectedExecutionException rejected) {
            executionPool.removePending(id);
            StoredOptimizationJob current;
            boolean transitioned = false;
            synchronized (lockFor(id)) {
                current = documents.get(id);
                if (current != null && !current.job().terminal()) {
                    current = OptimizationResultSupport.transition(current, "FAILED", "STOPPED", "QUEUE_REJECTED",
                            "队列已关闭，请使用新的幂等键重试", null);
                    persist(current);
                    transitioned = true;
                }
            }
            if (transitioned) {
                sseHub.publishJobEvent(current, 1);
            }
            return (current != null ? current : accepted).job();
        }
        sseHub.publishJobEvent(accepted, 1);
        return documents.getOrDefault(id, accepted).job();
    }

    /** 直接同步归档已完成计算的 2D 排料布局（供多料联排协同跳过异步重算生成 {@code resultId}）。 */
    public StoredOptimizationJob archiveCompleted2DResult(
            String key,
            OptimizationRequest input,
            NestingResult layout,
            WorkbenchJobSource workbenchSource
    ) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}"))
            throw new Failure("INVALID_INPUT", "Idempotency-Key 必须为 8–128 个字母、数字或 . _ : -", 400, false);
        if (input == null || !"NESTING_2D".equals(input.problemType()))
            throw new Failure("INVALID_INPUT", "同步归档仅支持 NESTING_2D 计算请求", 400, false);

        String inputHash = hash(input);
        String tenantId = TenantContext.currentTenantId();
        if (shared != null) {
            var existing = shared.findByKey(key);
            if (existing != null) {
                assertIdempotencyMatch(existing, inputHash, workbenchSource);
                return existing;
            }
            if (closing) throw new Failure("SERVICE_UNAVAILABLE", "作业服务正在关闭", 503, true);
            validate(input);
            StoredOptimizationJob doc = OptimizationArchiveSupport.buildArchived2DDocument(
                    key, input, layout, workbenchSource, System.currentTimeMillis(), tenantId);
            try {
                var stored = shared.archiveCompletedOrGet(doc);
                assertIdempotencyMatch(stored, inputHash, workbenchSource);
                return stored;
            } catch (OptimizationFailure failure) {
                throw toFailure(failure);
            }
        }

        String scopedKey = scopedIdempotencyKey(tenantId, key);
        String existingId = keys.get(scopedKey);
        if (existingId != null) {
            var old = documents.get(existingId);
            if (old != null) {
                assertIdempotencyMatch(old, inputHash, workbenchSource);
                return old;
            }
        }
        if (closing || storageFailed)
            throw new Failure("SERVICE_UNAVAILABLE", "作业服务暂不可受理，请检查服务与持久化状态", 503, true);
        validate(input);
        StoredOptimizationJob doc = OptimizationArchiveSupport.buildArchived2DDocument(
                key, input, layout, workbenchSource, System.currentTimeMillis(), tenantId);
        synchronized (fileAdmissionLock) {
            String doubleCheckId = keys.get(scopedKey);
            if (doubleCheckId != null) {
                var old = documents.get(doubleCheckId);
                if (old != null) {
                    assertIdempotencyMatch(old, inputHash, workbenchSource);
                    return old;
                }
            }
            if (closing || storageFailed)
                throw new Failure("SERVICE_UNAVAILABLE", "作业服务暂不可受理，请检查服务与持久化状态", 503, true);
            if (documents.size() >= maxStored) {
                evictTerminalJobsFileModeLocked(true);
            }
            if (documents.size() >= maxStored)
                throw new Failure("QUOTA_EXCEEDED", "作业归档限额已满且无终态作业可清理；请等待活跃作业完成后重试", 429, true);
            synchronized (lockFor(doc.job().id())) {
                persist(doc);
            }
            keys.put(scopedKey, doc.job().id());
            return doc;
        }
    }

    /** 只读查询作业完整文档（含工作台来源元数据），不存在或非当前租户返回 null。调用方禁止对外暴露 idempotencyKey。 */
    public StoredOptimizationJob findJobWithSource(String resultId) {
        return findForCurrentTenant(resultId);
    }

    /** 列出当前租户可见的计算作业（按创建时间升序）。 */
    public List<OptimizationJob> list() {
        String tenantId = TenantContext.currentTenantId();
        if (shared != null) {
            return shared.load().stream()
                    .filter(doc -> tenantId.equals(doc.effectiveTenantId()))
                    .map(StoredOptimizationJob::job)
                    .toList();
        }
        return documents.values().stream()
                .filter(doc -> tenantId.equals(doc.effectiveTenantId()))
                .map(StoredOptimizationJob::job)
                .sorted(Comparator.comparing(OptimizationJob::createdAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(OptimizationJob::id, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    public OptimizationJob get(String id) { return required(id).job(); }

    public OptimizationRequest input(String id) { return required(id).input(); }

    public OptimizationResult result(String id) {
        var document = required(id);
        if (document.result() == null)
            throw new Failure("RESULT_NOT_AVAILABLE", "作业尚无已归档的验证结果，请查看作业状态", 409, !document.job().terminal());
        return document.result();
    }

    public ResultComparison compare(String leftId, String rightId) {
        if (leftId == null || leftId.isBlank() || rightId == null || rightId.isBlank())
            throw new Failure("INVALID_INPUT", "请提供两份已归档结果的编号", 400, false);
        return ResultComparisons.compare(input(leftId), result(leftId), input(rightId), result(rightId));
    }

    public OptimizationJob cancel(String id) {
        if (shared != null) {
            var document = shared.cancel(id);
            if (document == null) throw new Failure("NOT_FOUND", "计算作业或结果不存在", 404, false);
            if (!document.job().terminal()) {
                executionPool.interruptRunning(id);
            }
            sseHub.publishJobEvent(document, executionPool.resolveAttempt(id));
            return document.job();
        }
        if (findForCurrentTenant(id) == null) {
            throw new Failure("NOT_FOUND", "计算作业或结果不存在", 404, false);
        }
        StoredOptimizationJob updated;
        synchronized (lockFor(id)) {
            var document = required(id);
            if (document.job().terminal() || "CANCEL_REQUESTED".equals(document.job().state())) return document.job();
            boolean started = executionPool.isRunning(id);
            updated = OptimizationResultSupport.transition(document, started ? "CANCEL_REQUESTED" : "CANCELLED",
                    started ? "STOPPING" : "STOPPED", "CANCELLED", "调用方请求取消", null);
            persist(updated);
            if (started) {
                executionPool.interruptRunning(id);
            } else {
                executionPool.cancelPendingFileTask(id);
            }
        }
        sseHub.publishJobEvent(updated, 1);
        return updated.job();
    }

    int cleanupExpiredTerminalJobs() {
        try {
            if (shared != null) {
                if (closing) return 0;
                return store.purgeExpiredTerminal(terminalRetentionMillis);
            }
            synchronized (fileAdmissionLock) {
                if (closing || storageFailed) return 0;
                return evictTerminalJobsFileModeLocked(false);
            }
        } catch (RuntimeException error) {
            log.warn("定时清理过期终态作业失败", error);
            return 0;
        }
    }

    private StoredOptimizationJob findForCurrentTenant(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String tenantId = TenantContext.currentTenantId();
        StoredOptimizationJob document = shared == null ? documents.get(id) : shared.find(id);
        if (document == null || !tenantId.equals(document.effectiveTenantId())) {
            return null;
        }
        return document;
    }

    private StoredOptimizationJob required(String id) {
        var document = findForCurrentTenant(id);
        if (document == null) throw new Failure("NOT_FOUND", "计算作业或结果不存在", 404, false);
        return document;
    }

    private static String scopedIdempotencyKey(String tenantId, String key) {
        return TenantContext.normalizeTenantId(tenantId) + ":" + key;
    }

    private static void assertIdempotencyMatch(
            StoredOptimizationJob existing,
            String inputHash,
            WorkbenchJobSource incomingSource
    ) {
        try {
            OptimizationResultSupport.assertIdempotencyMatch(existing, inputHash, incomingSource);
        } catch (OptimizationFailure failure) {
            throw toFailure(failure);
        }
    }

    private static Failure toFailure(OptimizationFailure failure) {
        if (failure instanceof Failure typed) return typed;
        return new Failure(failure.code, failure.getMessage(), failure.status, failure.retryable);
    }

    private void deadline(String id) {
        StoredOptimizationJob updated = null;
        synchronized (lockFor(id)) {
            var document = documents.get(id);
            if (document == null || document.job().terminal() || "CANCEL_REQUESTED".equals(document.job().state())) return;
            try {
                updated = OptimizationResultSupport.transition(document, "CANCEL_REQUESTED", "STOPPING", "TIMED_OUT", "已到求解时限，等待计算退出", null);
                persist(updated);
            } catch (RuntimeException error) {
                storageFailed = true;
                log.error("Cannot persist optimization timeout", error);
            }
            executionPool.interruptRunning(id);
        }
        if (updated != null) {
            sseHub.publishJobEvent(updated, 1);
        }
    }

    private void execute(String id) {
        StoredOptimizationJob initial = documents.get(id);
        if (initial == null || initial.job().terminal()) {
            executionPool.clearExecutionTracking(id);
            return;
        }
        TenantContext.runWithTenant(initial.effectiveTenantId(), () -> executeInTenant(id));
    }

    private void executeInTenant(String id) {
        ScheduledFuture<?> timeout = null;
        long start = System.nanoTime();
        String problemType = "NESTING_2D";
        try {
            StoredOptimizationJob document;
            synchronized (lockFor(id)) {
                document = documents.get(id);
                if (document == null || document.job().terminal()) return;
                problemType = document.input().problemType();
                document = OptimizationResultSupport.transition(document, "RUNNING", "SOLVING", null, "正在计算并独立校验结果", null);
                persist(document);
                executionPool.registerRunning(id, Thread.currentThread());
                timeout = executionPool.scheduleTimeout(() -> deadline(id), document.input().problem().timeLimitSeconds());
            }
            sseHub.publishJobEvent(document, 1);

            start = System.nanoTime();
            if ("SLITTING_1D".equals(document.input().problemType())) {
                ISlittingSolverEngine engine = OptimizationResultSupport.resolveSlittingEngine(
                        document.input().slittingProblem(), slitting, slittingEngines,
                        Boolean.TRUE.equals(document.input().allowFallback()));
                if (engine == null) {
                    throw new IllegalStateException("未找到可用的 1D 求解引擎: " + document.input().slittingProblem().engine());
                }
                var slittingResult = engine.solve(document.input().slittingProblem());
                StoredOptimizationJob finalDoc;
                synchronized (lockFor(id)) {
                    document = documents.get(id);
                    if (document == null || document.job().terminal()) return;
                    boolean stop = "CANCEL_REQUESTED".equals(document.job().state());
                    boolean timed = "TIMED_OUT".equals(document.job().code())
                            || (!stop && System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(document.input().problem().timeLimitSeconds()));
                    Thread.interrupted();
                    boolean valid = Set.of("FEASIBLE", "NO_SOLUTION_FOUND").contains(slittingResult.status());
                    String state = timed ? "TIMED_OUT" : stop ? "CANCELLED" : valid ? "SUCCEEDED" : "FAILED";
                    var result = valid ? OptimizationResultSupport.resultSlitting(document, slittingResult, timed ? "TIME_LIMIT" : stop ? "CANCELLED" : "COMPLETED") : null;
                    finalDoc = OptimizationResultSupport.transition(document, state, "STOPPED",
                            timed ? "TIMED_OUT" : stop ? "CANCELLED" : valid ? null : slittingResult.status(),
                            timed ? "计算已退出，达到时限" : stop ? "计算已退出，取消完成" : valid ? "计算结束，履约状态请查看结果" : slittingResult.status(),
                            result);
                    persist(finalDoc);
                }
                sseHub.publishJobEvent(finalDoc, 1);
                telemetry.recordJobOutcome(problemType, finalDoc.job().state(), System.nanoTime() - start);
                return;
            }

            MarkerOptimization.Outcome outcome;
            try (var ignored = executionPool.bindIncumbentStream(id)) {
                outcome = document.input().strategy() == null
                        ? new MarkerOptimization.Outcome(solvers.solve(document.input().nestingProblem(), document.input().allowFallback()), null, null)
                        : MarkerOptimization.solve(document.input(), solvers, message -> progress(id, message));
            }
            NestingResult layout = outcome.layout();

            StoredOptimizationJob finalDoc;
            synchronized (lockFor(id)) {
                document = documents.get(id);
                if (document == null || document.job().terminal()) return;
                boolean stop = "CANCEL_REQUESTED".equals(document.job().state());
                boolean timed = "TIMED_OUT".equals(document.job().code())
                        || (!stop && System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(document.input().problem().timeLimitSeconds()));
                // Interrupts are execution signals, not permission to interrupt the final durable write.
                Thread.interrupted();
                boolean valid = Set.of("FEASIBLE", "NO_SOLUTION_FOUND").contains(layout.status());
                String state = timed ? "TIMED_OUT" : stop ? "CANCELLED" : valid && outcome.failureCode() == null ? "SUCCEEDED" : "FAILED";
                var result = valid ? OptimizationResultSupport.buildNestingResult(document, layout,
                        timed ? "TIME_LIMIT" : stop ? "CANCELLED" : outcome.failureCode() != null ? "ENGINE_ERROR" : "COMPLETED",
                        outcome.marker()) : null;
                finalDoc = OptimizationResultSupport.transition(document, state, "STOPPED",
                        timed ? "TIMED_OUT" : stop ? "CANCELLED" : outcome.failureCode() != null ? outcome.failureCode() : valid ? null : layout.status(),
                        timed ? "计算已退出，达到时限" : stop ? "计算已退出，取消完成"
                                : outcome.failureCode() != null ? "后续试排失败；此前已验证结果如有保留，请查看结果与试排记录"
                                : valid ? "计算结束，履约状态请查看结果" : layout.message(),
                        result);
                persist(finalDoc);
            }
            sseHub.publishJobEvent(finalDoc, 1);
            telemetry.recordJobOutcome(problemType, finalDoc.job().state(), System.nanoTime() - start);
        } catch (Throwable error) {
            StoredOptimizationJob failedDoc = null;
            synchronized (lockFor(id)) {
                Thread.interrupted();
                var document = documents.get(id);
                if (document != null && !document.job().terminal()) {
                    failedDoc = OptimizationResultSupport.executionFailure(document, error);
                    try {
                        persist(failedDoc);
                    } catch (RuntimeException storageError) {
                        storageFailed = true;
                        documents.put(id, failedDoc);
                        log.error("Optimization result could not be persisted", storageError);
                    }
                }
                log.error("Optimization job failed: {}", id, error);
            }
            if (failedDoc != null) {
                sseHub.publishJobEvent(failedDoc, 1);
                telemetry.recordJobOutcome(problemType, failedDoc.job().state(), System.nanoTime() - start);
            }
        } finally {
            if (timeout != null) timeout.cancel(false);
            executionPool.clearExecutionTracking(id);
            Thread.interrupted();
        }
    }

    private void progress(String id, String message) {
        StoredOptimizationJob updated = null;
        synchronized (lockFor(id)) {
            var document = documents.get(id);
            if (document == null || !"RUNNING".equals(document.job().state())) return;
            updated = OptimizationResultSupport.withMessage(document, message);
            persist(updated);
        }
        if (updated != null) {
            sseHub.publishJobEvent(updated, 1);
        }
    }

    private int evictTerminalJobsFileModeLocked(boolean enforceCapacity) {
        long cutoff = System.currentTimeMillis() - terminalRetentionMillis;
        var candidates = new ArrayList<StoredOptimizationJob>();
        for (var entry : documents.entrySet()) {
            String id = entry.getKey();
            var doc = entry.getValue();
            if (OptimizationResultSupport.isEvictableTerminal(doc) && !executionPool.isPendingOrRunning(id)) {
                candidates.add(doc);
            }
        }
        if (candidates.isEmpty()) return 0;
        candidates.sort(Comparator.comparingLong(OptimizationResultSupport::terminalTimestampMillis)
                .thenComparing(doc -> doc.job().id()));
        int removed = 0;
        for (var doc : candidates) {
            boolean expired = OptimizationResultSupport.terminalTimestampMillis(doc) <= cutoff;
            boolean needSpace = enforceCapacity && documents.size() >= maxStored;
            if (!expired && !needSpace) break;
            String id = doc.job().id();
            synchronized (lockFor(id)) {
                if (executionPool.isPendingOrRunning(id)) continue;
                var latest = documents.get(id);
                if (!OptimizationResultSupport.isEvictableTerminal(latest)) continue;
                TenantContext.runWithTenant(latest.effectiveTenantId(), () -> store.delete(id));
                documents.remove(id);
                keys.remove(scopedIdempotencyKey(latest.effectiveTenantId(), latest.idempotencyKey()), id);
                jobLocks.remove(id);
                removed++;
            }
        }
        return removed;
    }

    private void persist(StoredOptimizationJob document) {
        store.save(document);
        documents.put(document.job().id(), document);
    }

    private String hash(OptimizationRequest input) {
        return StoredOptimizationJob.inputHash(input);
    }

    @Override
    @PreDestroy
    public void close() {
        synchronized (fileAdmissionLock) {
            if (closing) return;
            closing = true;
            executionPool.markClosing();
        }
        // 关闭全部活跃 SSE 连接防止停机挂起与内存残留
        sseHub.closeAll();

        if (shared != null) {
            // Stop this process's attempts; leave durable queued jobs for surviving workers.
            executionPool.fenceAllLocalLeases();
        } else {
            for (String id : executionPool.pendingJobIdsSnapshot()) {
                try {
                    var doc = documents.get(id);
                    if (doc != null) {
                        TenantContext.runWithTenant(doc.effectiveTenantId(), () -> cancel(id));
                    }
                } catch (RuntimeException error) {
                    log.error("Cannot persist shutdown cancellation", error);
                }
            }
        }
        slittingProbeExecutor.shutdownNow();
        executionPool.shutdownAndCloseStore(store);
    }
}
