package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.api.SolverTelemetryRecorder;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongFunction;

/**
 * 自主可控 C++20 二维内核（直刀与异形 {@code --daemon}）常驻温热进程池。
 * <p>
 * 基于单行 NDJSON 协议复用常驻子进程，支持：
 * <ul>
 *   <li>每类内核独立的 {@link BlockingQueue} 空闲槽位租借与归还；</li>
 *   <li>{@code streamIncumbents=true} 时同步流式消费 {@code incumbent} 行并回调 {@link IncumbentStreamContext}；</li>
 *   <li>超时（{@code timeLimitMs + margin}）与协同取消（{@link ComputationCancellation#check()}）强杀并自动重建槽位；</li>
 *   <li>{@link PreDestroy} 与 JVM ShutdownHook 优雅停机（发送 {@code {"cmd":"shutdown"}} 后强杀兜底），绝不泄漏僵尸子进程；</li>
 *   <li>{@code --daemon} 握手失败/意外退出或环境不兼容时抛出 {@link DaemonFallbackException}，安全回退至 {@code -i/-o} 一次性运行路径。</li>
 * </ul>
 */
@Service
public class CutKernelDaemonPool implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(CutKernelDaemonPool.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long DEFAULT_TIMEOUT_MARGIN_MS = 5_000L;
    private static final long READY_HANDSHAKE_WAIT_MS = 4_000L;
    private static final long GRACEFUL_SHUTDOWN_WAIT_MS = 350L;
    private static final long FORCE_KILL_WAIT_MS = 1_500L;
    private static final long DEFAULT_IDLE_TTL_NANOS = TimeUnit.MINUTES.toNanos(5L);
    private static final int MAX_STDERR_CHARS = 4096;
    private static final Object EOF_SENTINEL = new Object();

    private static final CopyOnWriteArrayList<WeakReference<CutKernelDaemonPool>> LIVE_POOLS =
            new CopyOnWriteArrayList<>();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (WeakReference<CutKernelDaemonPool> ref : LIVE_POOLS) {
                CutKernelDaemonPool pool = ref.get();
                if (pool != null) {
                    try {
                        pool.shutdown();
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }, "cutkernel-daemon-pool-shutdown"));
    }

    public enum KernelKind {
        GUILLOTINE,
        IRREGULAR
    }

    public record DaemonRequest(
            KernelKind kind,
            String executablePath,
            int memoryLimitMb,
            int maxPoolSize,
            long acquireWaitMs,
            String requestJson,
            long timeLimitMs,
            long timeoutMarginMs,
            boolean streamIncumbents
    ) {
        public DaemonRequest(
                KernelKind kind,
                String executablePath,
                int memoryLimitMb,
                int maxPoolSize,
                long acquireWaitMs,
                String requestJson,
                long timeLimitMs,
                boolean streamIncumbents
        ) {
            this(kind, executablePath, memoryLimitMb, maxPoolSize, acquireWaitMs, requestJson,
                    timeLimitMs, DEFAULT_TIMEOUT_MARGIN_MS, streamIncumbents);
        }
    }

    /** 指示常驻模式不可用或握手失败，可安全回退至原有 {@code -i/-o} 一次性进程路径。 */
    public static final class DaemonFallbackException extends Exception {
        public DaemonFallbackException(String message) {
            super(message);
        }

        public DaemonFallbackException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 单次请求超时异常，调用方应终止本次求解并向上报错（不回退重试）。 */
    public static final class DaemonTimeoutException extends IOException {
        public DaemonTimeoutException(String message) {
            super(message);
        }
    }

    private record PermitPool(int limit, Semaphore semaphore) {}

    private static final class KindPool {
        final KernelKind kind;
        final BlockingQueue<DaemonSlot> idleSlots = new LinkedBlockingQueue<>();
        final Set<DaemonSlot> liveSlots = ConcurrentHashMap.newKeySet();
        final AtomicReference<PermitPool> permitPoolRef = new AtomicReference<>();
        final AtomicLong createdCount = new AtomicLong(0);
        final AtomicLong reuseCount = new AtomicLong(0);
        final AtomicLong timeoutDestroyCount = new AtomicLong(0);
        final AtomicLong lastPid = new AtomicLong(-1L);

        KindPool(KernelKind kind) {
            this.kind = kind;
        }
    }

    private static final class DaemonSlot {
        final KernelKind kind;
        final String executablePath;
        final int memoryLimitMb;
        final Process process;
        final BufferedWriter stdin;
        final BlockingQueue<Object> stdoutLines = new LinkedBlockingQueue<>();
        final StringBuilder stderrTail = new StringBuilder();
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AtomicInteger completedRequests = new AtomicInteger(0);
        volatile long lastUsedNanos;
        final Thread stdoutThread;
        final Thread stderrThread;

        DaemonSlot(KernelKind kind, String executablePath, int memoryLimitMb, Process process, long seq) {
            this.kind = kind;
            this.executablePath = executablePath;
            this.memoryLimitMb = memoryLimitMb;
            this.process = process;
            this.lastUsedNanos = System.nanoTime();
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            this.stdoutThread = new Thread(this::pumpStdout, "ck-daemon-out-" + kind.name().toLowerCase(Locale.ROOT) + "-" + seq);
            this.stdoutThread.setDaemon(true);
            this.stderrThread = new Thread(this::pumpStderr, "ck-daemon-err-" + kind.name().toLowerCase(Locale.ROOT) + "-" + seq);
            this.stderrThread.setDaemon(true);
            this.stdoutThread.start();
            this.stderrThread.start();
        }

        boolean matches(String targetPath, int targetMemoryMb) {
            return Objects.equals(executablePath, targetPath) && memoryLimitMb == targetMemoryMb;
        }

        boolean isHealthy() {
            return !closed.get() && process.isAlive();
        }

        boolean isExpired(long nowNanos, long ttlNanos) {
            return ttlNanos > 0L && (nowNanos - lastUsedNanos) >= ttlNanos;
        }

        String stderrSummary() {
            synchronized (stderrTail) {
                return stderrTail.toString().trim();
            }
        }

        private void pumpStdout() {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    stdoutLines.offer(line);
                }
            } catch (IOException ignored) {
            } finally {
                stdoutLines.offer(EOF_SENTINEL);
            }
        }

        private void pumpStderr() {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (stderrTail) {
                        if (!stderrTail.isEmpty()) {
                            stderrTail.append('\n');
                        }
                        stderrTail.append(line);
                        if (stderrTail.length() > MAX_STDERR_CHARS) {
                            stderrTail.delete(0, stderrTail.length() - MAX_STDERR_CHARS);
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }
    }

    private final KindPool guillotinePool = new KindPool(KernelKind.GUILLOTINE);
    private final KindPool irregularPool = new KindPool(KernelKind.IRREGULAR);
    private final AtomicLong slotSeq = new AtomicLong(1);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<Thread> prewarmThreads = new CopyOnWriteArrayList<>();
    private final SolverTelemetryRecorder telemetry;
    private final long readyHandshakeWaitMs;
    private final long idleTtlNanos;
    private final boolean delegatesThreeArgToTwoArgOverride;

    public CutKernelDaemonPool() {
        this(SolverTelemetryRecorder.NOOP);
    }

    @Autowired
    public CutKernelDaemonPool(ObjectProvider<SolverTelemetryRecorder> telemetryProvider) {
        this(telemetryProvider == null ? SolverTelemetryRecorder.NOOP : telemetryProvider.getIfAvailable(() -> SolverTelemetryRecorder.NOOP));
    }

    public CutKernelDaemonPool(SolverTelemetryRecorder telemetry) {
        this(telemetry, READY_HANDSHAKE_WAIT_MS, DEFAULT_IDLE_TTL_NANOS);
    }

    CutKernelDaemonPool(SolverTelemetryRecorder telemetry, long readyHandshakeWaitMs) {
        this(telemetry, readyHandshakeWaitMs, DEFAULT_IDLE_TTL_NANOS);
    }

    CutKernelDaemonPool(SolverTelemetryRecorder telemetry, long readyHandshakeWaitMs, long idleTtlNanos) {
        this.telemetry = telemetry == null ? SolverTelemetryRecorder.NOOP : telemetry;
        this.readyHandshakeWaitMs = Math.max(100L, readyHandshakeWaitMs);
        this.idleTtlNanos = Math.max(0L, idleTtlNanos);
        this.delegatesThreeArgToTwoArgOverride = computeDelegatesThreeArgToTwoArgOverride(getClass());
        LIVE_POOLS.add(new WeakReference<>(this));
        this.telemetry.registerDaemonPoolGauges("guillotine",
                () -> liveSlotCount(KernelKind.GUILLOTINE), () -> idleSlotCount(KernelKind.GUILLOTINE));
        this.telemetry.registerDaemonPoolGauges("irregular",
                () -> liveSlotCount(KernelKind.IRREGULAR), () -> idleSlotCount(KernelKind.IRREGULAR));
    }

    private static boolean computeDelegatesThreeArgToTwoArgOverride(Class<?> clazz) {
        if (clazz == CutKernelDaemonPool.class) {
            return false;
        }
        try {
            Method twoArg = clazz.getMethod("execute", DaemonRequest.class, IncumbentStreamContext.IncumbentListener.class);
            Method threeArg = clazz.getMethod("execute", DaemonRequest.class, LongFunction.class, IncumbentStreamContext.IncumbentListener.class);
            return twoArg.getDeclaringClass() != CutKernelDaemonPool.class
                    && threeArg.getDeclaringClass() == CutKernelDaemonPool.class;
        } catch (NoSuchMethodException unexpected) {
            return false;
        }
    }

    /**
     * 通过常驻进程池执行单次求解请求；若发生握手/启动不兼容则抛出 {@link DaemonFallbackException}。
     */
    public String execute(
            DaemonRequest request,
            IncumbentStreamContext.IncumbentListener listener
    ) throws DaemonFallbackException, DaemonTimeoutException, IOException {
        Objects.requireNonNull(request, "request");
        return executeCore(request, ignored -> request.requestJson(), listener);
    }

    /**
     * 通过常驻进程池执行单次求解请求，并在完成槽位排队与冷启动后按实际剩余时间动态重算请求 JSON 中的原生时限，
     * 避免高并发排队或冷启动开销导致原生进程超跑并被作业硬时限中断。
     */
    public String execute(
            DaemonRequest request,
            LongFunction<String> requestJsonForBudgetMs,
            IncumbentStreamContext.IncumbentListener listener
    ) throws DaemonFallbackException, DaemonTimeoutException, IOException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(requestJsonForBudgetMs, "requestJsonForBudgetMs");
        if (delegatesThreeArgToTwoArgOverride) {
            ComputationCancellation.check();
            CutKernelGuillotineEngine.incrementActiveProcesses();
            try {
                String effectiveJson = requestJsonForBudgetMs.apply(request.timeLimitMs());
                DaemonRequest effectiveRequest = new DaemonRequest(
                        request.kind(),
                        request.executablePath(),
                        request.memoryLimitMb(),
                        request.maxPoolSize(),
                        request.acquireWaitMs(),
                        effectiveJson,
                        request.timeLimitMs(),
                        request.timeoutMarginMs(),
                        request.streamIncumbents()
                );
                return this.execute(effectiveRequest, listener);
            } finally {
                CutKernelGuillotineEngine.decrementActiveProcesses();
            }
        }
        return executeCore(request, requestJsonForBudgetMs, listener);
    }

    private String executeCore(
            DaemonRequest request,
            LongFunction<String> requestJsonForBudgetMs,
            IncumbentStreamContext.IncumbentListener listener
    ) throws DaemonFallbackException, DaemonTimeoutException, IOException {
        ComputationCancellation.check();
        String kindTag = request.kind().name().toLowerCase(Locale.ROOT);
        if (closed.get()) {
            telemetry.recordDaemonFallback(kindTag);
            throw new DaemonFallbackException("常驻进程池已关闭，回退一次性进程模式");
        }
        if (request.executablePath() == null || request.executablePath().isBlank()) {
            throw new IOException("求解内核路径为空");
        }
        Path exe = Path.of(request.executablePath());
        if (!Files.isRegularFile(exe) || !Files.isExecutable(exe)) {
            throw new IOException("求解内核可执行文件不存在或不可执行: " + request.executablePath());
        }

        long entryNanos = System.nanoTime();
        KindPool pool = poolFor(request.kind());
        int poolLimit = Math.max(1, Math.min(16, request.maxPoolSize()));
        Semaphore semaphore = resolvePermitSemaphore(pool, poolLimit);
        acquirePermit(semaphore, request.acquireWaitMs());

        CutKernelGuillotineEngine.incrementActiveProcesses();
        DaemonSlot slot = null;
        boolean returnToPool = false;
        try {
            slot = borrowOrCreateSlot(pool, request.executablePath(), request.memoryLimitMb());
            long acquireWaitNanos = Math.max(0L, System.nanoTime() - entryNanos);
            long spentMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(acquireWaitNanos));
            long remainingBudgetMs = Math.max(150L, request.timeLimitMs() - spentMs);
            String effectiveJson = requestJsonForBudgetMs.apply(remainingBudgetMs);
            DaemonRequest effectiveRequest = new DaemonRequest(
                    request.kind(),
                    request.executablePath(),
                    request.memoryLimitMb(),
                    request.maxPoolSize(),
                    request.acquireWaitMs(),
                    effectiveJson,
                    remainingBudgetMs,
                    request.timeoutMarginMs(),
                    request.streamIncumbents()
            );
            String responseJson = sendAndAwaitResponse(slot, effectiveRequest, listener);
            slot.lastUsedNanos = System.nanoTime();
            boolean reused = slot.completedRequests.getAndIncrement() > 0;
            if (reused) {
                pool.reuseCount.incrementAndGet();
            }
            telemetry.recordDaemonAcquire(kindTag, acquireWaitNanos, reused);
            returnToPool = !closed.get() && slot.isHealthy() && pool.liveSlots.size() <= poolLimit;
            return responseJson;
        } catch (CancellationException cancelled) {
            returnToPool = false;
            throw cancelled;
        } catch (DaemonTimeoutException timeout) {
            returnToPool = false;
            pool.timeoutDestroyCount.incrementAndGet();
            telemetry.recordDaemonTimeout(kindTag);
            throw timeout;
        } catch (DaemonFallbackException fallback) {
            returnToPool = false;
            telemetry.recordDaemonFallback(kindTag);
            throw fallback;
        } finally {
            if (slot != null) {
                if (returnToPool) {
                    if (!pool.idleSlots.offer(slot)) {
                        destroySlot(pool, slot);
                    }
                } else {
                    destroySlot(pool, slot);
                }
            }
            CutKernelGuillotineEngine.decrementActiveProcesses();
            semaphore.release();
        }
    }

    /** 获取某类内核当前池中仍存活的子进程数量（供单测与监控核验）。 */
    public int liveSlotCount(KernelKind kind) {
        KindPool pool = poolFor(kind);
        evictExpiredIdleSlots(pool);
        pool.liveSlots.removeIf(slot -> !slot.isHealthy());
        return pool.liveSlots.size();
    }

    private void evictExpiredIdleSlots(KindPool pool) {
        if (idleTtlNanos <= 0L) {
            return;
        }
        long now = System.nanoTime();
        for (DaemonSlot slot : pool.idleSlots) {
            if (!slot.isHealthy() || slot.isExpired(now, idleTtlNanos)) {
                if (pool.idleSlots.remove(slot)) {
                    destroySlot(pool, slot);
                }
            }
        }
    }

    /** 获取某类内核当前处于空闲队列中的槽位数量。 */
    public int idleSlotCount(KernelKind kind) {
        KindPool pool = poolFor(kind);
        evictExpiredIdleSlots(pool);
        return pool.idleSlots.size();
    }

    /** 获取某类内核累计复用次数。 */
    public long reuseCount(KernelKind kind) {
        return poolFor(kind).reuseCount.get();
    }

    /** 获取某类内核累计创建（含重建）槽位次数。 */
    public long createdCount(KernelKind kind) {
        return poolFor(kind).createdCount.get();
    }

    /** 获取某类内核因超时强杀重建的累计次数。 */
    public long timeoutDestroyCount(KernelKind kind) {
        return poolFor(kind).timeoutDestroyCount.get();
    }

    /** 获取某类内核最近一次使用/创建的槽位进程 PID。 */
    public long lastSlotPid(KernelKind kind) {
        return poolFor(kind).lastPid.get();
    }

    /** 主动排空并关闭指定类型池中的全部空闲/存活槽位（用于配置变更或测试隔离）。 */
    public void drain(KernelKind kind) {
        drainPool(poolFor(kind));
    }

    /** 后台异步预热指定数量常驻子进程槽位，消除突发高并发时的 Windows 进程冷启动延迟。 */
    public void prewarmAsync(KernelKind kind, String executablePath, int memoryLimitMb, int count) {
        if (closed.get() || count <= 0 || executablePath == null || executablePath.isBlank()) {
            return;
        }
        Path exe = Path.of(executablePath);
        if (!Files.isRegularFile(exe) || !Files.isExecutable(exe)) {
            return;
        }
        int target = Math.min(count, 4);
        KindPool pool = poolFor(kind);
        Thread t = new Thread(() -> {
            try {
                for (int i = 0; i < target && !closed.get() && liveSlotCount(kind) < target; i++) {
                    DaemonSlot slot = createSlot(pool, executablePath, memoryLimitMb);
                    if (closed.get() || !pool.idleSlots.offer(slot)) {
                        destroySlot(pool, slot);
                        break;
                    }
                }
            } catch (DaemonFallbackException | RuntimeException ignored) {
            } finally {
                prewarmThreads.remove(Thread.currentThread());
            }
        }, "ck-daemon-prewarm-" + kind.name().toLowerCase(Locale.ROOT));
        t.setDaemon(true);
        prewarmThreads.add(t);
        t.start();
    }

    @PreDestroy
    public void shutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (Thread t : prewarmThreads) {
            t.interrupt();
        }
        prewarmThreads.clear();
        drainPool(guillotinePool);
        drainPool(irregularPool);
        LIVE_POOLS.removeIf(ref -> {
            CutKernelDaemonPool target = ref.get();
            return target == null || target == this;
        });
    }

    @Override
    public void close() {
        shutdown();
    }

    private KindPool poolFor(KernelKind kind) {
        return kind == KernelKind.IRREGULAR ? irregularPool : guillotinePool;
    }

    private static Semaphore resolvePermitSemaphore(KindPool pool, int targetLimit) {
        PermitPool current = pool.permitPoolRef.get();
        if (current != null && current.limit() == targetLimit) {
            return current.semaphore();
        }
        PermitPool created = new PermitPool(targetLimit, new Semaphore(targetLimit, true));
        if (pool.permitPoolRef.compareAndSet(current, created)) {
            return created.semaphore();
        }
        PermitPool updated = pool.permitPoolRef.get();
        return updated != null && updated.limit() == targetLimit ? updated.semaphore() : created.semaphore();
    }

    private static void acquirePermit(Semaphore semaphore, long waitMs) throws IOException {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(100L, waitMs));
        while (true) {
            ComputationCancellation.check();
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0L) {
                throw new IOException("自主内核常驻池并发队列繁忙，等待槽位超时");
            }
            long sliceMs = Math.min(IsolatedProcessRunner.DEFAULT_POLL_MILLIS, Math.max(1L, remainingMs));
            try {
                if (semaphore.tryAcquire(sliceMs, TimeUnit.MILLISECONDS)) {
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("计算收到停止请求");
            }
        }
    }

    private DaemonSlot borrowOrCreateSlot(
            KindPool pool,
            String executablePath,
            int memoryLimitMb
    ) throws DaemonFallbackException {
        long now = System.nanoTime();
        while (true) {
            DaemonSlot candidate = pool.idleSlots.poll();
            if (candidate == null) {
                break;
            }
            if (candidate.isHealthy()
                    && !candidate.isExpired(now, idleTtlNanos)
                    && candidate.matches(executablePath, memoryLimitMb)) {
                pool.lastPid.set(candidate.process.pid());
                return candidate;
            }
            destroySlot(pool, candidate);
        }
        return createSlot(pool, executablePath, memoryLimitMb);
    }

    private DaemonSlot createSlot(
            KindPool pool,
            String executablePath,
            int memoryLimitMb
    ) throws DaemonFallbackException {
        List<String> cmd = buildDaemonCommand(
                executablePath,
                memoryLimitMb,
                System.getProperty("os.name", "")
        );
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);
        try {
            Process process = pb.start();
            long seq = slotSeq.getAndIncrement();
            DaemonSlot slot = new DaemonSlot(pool.kind, executablePath, memoryLimitMb, process, seq);
            pool.liveSlots.add(slot);
            pool.createdCount.incrementAndGet();
            pool.lastPid.set(process.pid());
            if (!process.isAlive()) {
                int code = process.exitValue();
                String err = slot.stderrSummary();
                destroySlot(pool, slot);
                throw new DaemonFallbackException(
                        "--daemon 进程启动即退出 (exitCode=" + code + ")" + (err.isEmpty() ? "" : ": " + err));
            }
            if (!isScriptExecutable(executablePath)) {
                awaitReadyBanner(pool, slot, readyHandshakeWaitMs);
            }
            return slot;
        } catch (IOException startError) {
            throw new DaemonFallbackException("启动 --daemon 常驻进程失败，回退一次性进程模式", startError);
        }
    }

    void awaitReadyBannerForTest(KernelKind kind, Process process, long maxWaitMs) throws DaemonFallbackException {
        KindPool pool = poolFor(kind);
        DaemonSlot slot = new DaemonSlot(kind, "test-daemon", 256, process, slotSeq.getAndIncrement());
        pool.liveSlots.add(slot);
        pool.createdCount.incrementAndGet();
        pool.lastPid.set(process.pid());
        awaitReadyBanner(pool, slot, maxWaitMs);
    }

    private static boolean isScriptExecutable(String executablePath) {
        if (executablePath == null) {
            return false;
        }
        String lower = executablePath.toLowerCase(Locale.ROOT);
        return lower.endsWith(".cmd") || lower.endsWith(".bat") || lower.endsWith(".sh");
    }

    private void awaitReadyBanner(
            KindPool pool,
            DaemonSlot slot,
            long maxWaitMs
    ) throws DaemonFallbackException {
        long effectiveWaitMs = Math.max(100L, maxWaitMs);
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveWaitMs);
        try {
            while (true) {
                ComputationCancellation.check();
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    String err = slot.stderrSummary();
                    destroySlot(pool, slot);
                    throw new DaemonFallbackException(
                            "--daemon 就绪握手超时 (" + effectiveWaitMs + " ms)"
                                    + (err.isEmpty() ? "" : "，stderr=" + err));
                }
                long pollMs = Math.min(IsolatedProcessRunner.DEFAULT_POLL_MILLIS,
                        Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                Object item;
                try {
                    item = slot.stdoutLines.poll(pollMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("计算收到停止请求");
                }
                if (item == null) {
                    continue;
                }
                if (item == EOF_SENTINEL) {
                    int exitCode = awaitExitCodeBrief(slot.process);
                    String err = slot.stderrSummary();
                    destroySlot(pool, slot);
                    throw new DaemonFallbackException(
                            "--daemon 进程在就绪握手前退出 (exitCode=" + exitCode + ")"
                                    + (err.isEmpty() ? "" : "，stderr=" + err));
                }
                String line = ((String) item).trim();
                if (line.isEmpty()) {
                    continue;
                }
                String err = slot.stderrSummary();
                try {
                    JsonNode node = JSON.readTree(line);
                    if (node != null && node.isObject() && "ready".equals(node.path("event").asText(""))) {
                        return;
                    }
                    destroySlot(pool, slot);
                    throw new DaemonFallbackException(
                            "--daemon 就绪握手返回非 ready 协议行: " + abbreviate(line)
                                    + (err.isEmpty() ? "" : "，stderr=" + err));
                } catch (DaemonFallbackException fallback) {
                    throw fallback;
                } catch (Exception parseEx) {
                    destroySlot(pool, slot);
                    throw new DaemonFallbackException(
                            "--daemon 就绪握手输出非 JSON 协议行: " + abbreviate(line)
                                    + (err.isEmpty() ? "" : "，stderr=" + err),
                            parseEx);
                }
            }
        } catch (CancellationException cancelled) {
            destroySlot(pool, slot);
            throw cancelled;
        }
    }

    private String sendAndAwaitResponse(
            DaemonSlot slot,
            DaemonRequest request,
            IncumbentStreamContext.IncumbentListener listener
    ) throws DaemonFallbackException, DaemonTimeoutException, IOException {
        String compactLine = toSingleLineJson(request.requestJson());
        // 清空可能残留的空白干扰（正常协议不会残留）
        slot.stdoutLines.clear();
        try {
            slot.stdin.write(compactLine);
            slot.stdin.write('\n');
            slot.stdin.flush();
        } catch (IOException writeError) {
            String err = slot.stderrSummary();
            if (slot.completedRequests.get() == 0) {
                throw new DaemonFallbackException(
                        "--daemon 握手写入失败（可能为非 daemon 可执行文件或 ulimit -v 限制）"
                                + (err.isEmpty() ? "" : ": " + err),
                        writeError
                );
            }
            throw new IOException("写入常驻求解进程 stdin 失败" + (err.isEmpty() ? "" : ": " + err), writeError);
        }

        long effectiveLimitMs = Math.max(100L, request.timeLimitMs());
        long effectiveMarginMs = Math.max(200L, request.timeoutMarginMs());
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveLimitMs + effectiveMarginMs);

        while (true) {
            ComputationCancellation.check();
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                throw new DaemonTimeoutException(
                        "自主内核常驻进程求解超过时限（" + (effectiveLimitMs + effectiveMarginMs) + " ms），已强制终止并销毁槽位");
            }
            long pollMs = Math.min(IsolatedProcessRunner.DEFAULT_POLL_MILLIS,
                    Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            Object item;
            try {
                item = slot.stdoutLines.poll(pollMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("计算收到停止请求");
            }
            if (item == null) {
                continue;
            }
            if (item == EOF_SENTINEL) {
                int exitCode = awaitExitCodeBrief(slot.process);
                String err = slot.stderrSummary();
                if (slot.completedRequests.get() == 0) {
                    throw new DaemonFallbackException(
                            "--daemon 进程在首轮响应前退出 (exitCode=" + exitCode + ")"
                                    + (err.isEmpty() ? "" : "，stderr=" + err));
                }
                throw new IOException("常驻求解进程意外退出 (exitCode=" + exitCode + ")"
                        + (err.isEmpty() ? "" : "，stderr=" + err));
            }
            String line = ((String) item).trim();
            if (line.isEmpty()) {
                continue;
            }
            JsonNode node;
            try {
                node = JSON.readTree(line);
            } catch (Exception parseEx) {
                if (slot.completedRequests.get() == 0) {
                    throw new DaemonFallbackException(
                            "--daemon 进程输出非 JSON 协议行（可能为老版本可执行文件）: " + abbreviate(line), parseEx);
                }
                throw new IOException("常驻求解进程返回非法 JSON 行: " + abbreviate(line), parseEx);
            }
            if (node == null || !node.isObject()) {
                if (slot.completedRequests.get() == 0) {
                    throw new DaemonFallbackException("--daemon 进程返回非对象 JSON 响应");
                }
                throw new IOException("常驻求解进程返回非对象 JSON 响应");
            }
            if (node.has("event")) {
                String event = node.path("event").asText("");
                if ("ready".equals(event) || "pong".equals(event)) {
                    continue;
                }
                if ("incumbent".equals(event)) {
                    dispatchIncumbent(node, listener);
                    continue;
                }
                if ("final".equals(event) && node.has("response") && node.get("response").isObject()) {
                    return JSON.writeValueAsString(node.get("response"));
                }
            }
            if (node.has("status")) {
                return line;
            }
            if (slot.completedRequests.get() == 0) {
                throw new DaemonFallbackException("--daemon 进程返回未识别协议对象: " + abbreviate(line));
            }
            throw new IOException("常驻求解进程返回未识别协议对象: " + abbreviate(line));
        }
    }

    private static void dispatchIncumbent(JsonNode node, IncumbentStreamContext.IncumbentListener listener) {
        if (listener == null) {
            return;
        }
        long elapsedMs = node.path("elapsedMs").asLong(0L);
        int placedCount = node.path("placedCount").asInt(0);
        double usedLengthMm = node.path("usedLengthMm").asDouble(0.0);
        double utilizationPct = node.path("utilizationPct").asDouble(0.0);
        try {
            listener.onIncumbent(elapsedMs, placedCount, usedLengthMm, utilizationPct);
        } catch (RuntimeException callbackError) {
            log.warn("Incumbent stream listener threw exception: {}", callbackError.getMessage());
        }
    }

    private static void destroySlot(KindPool pool, DaemonSlot slot) {
        if (slot == null) {
            return;
        }
        slot.closed.set(true);
        pool.liveSlots.remove(slot);
        try {
            slot.stdin.close();
        } catch (IOException ignored) {
        }
        if (slot.process.isAlive()) {
            IsolatedProcessRunner.destroyProcessTree(slot.process, FORCE_KILL_WAIT_MS);
        }
    }

    private void drainPool(KindPool pool) {
        DaemonSlot idle;
        while ((idle = pool.idleSlots.poll()) != null) {
            gracefulShutdownSlot(pool, idle);
        }
        for (DaemonSlot live : List.copyOf(pool.liveSlots)) {
            gracefulShutdownSlot(pool, live);
        }
    }

    private static void gracefulShutdownSlot(KindPool pool, DaemonSlot slot) {
        if (slot == null) {
            return;
        }
        slot.closed.set(true);
        pool.liveSlots.remove(slot);
        if (slot.process.isAlive()) {
            try {
                slot.stdin.write("{\"cmd\":\"shutdown\"}\n");
                slot.stdin.flush();
                slot.stdin.close();
            } catch (IOException ignored) {
            }
            try {
                slot.process.waitFor(GRACEFUL_SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (slot.process.isAlive()) {
            IsolatedProcessRunner.destroyProcessTree(slot.process, FORCE_KILL_WAIT_MS);
        }
    }

    static List<String> buildDaemonCommand(String executablePath, int memoryLimitMb, String osName) {
        String exeAbs = Path.of(executablePath).toAbsolutePath().toString();
        boolean isLinux = osName != null && osName.toLowerCase(Locale.ROOT).contains("linux");
        if (isLinux) {
            long limitKb = CutKernelGuillotineEngine.clampMemoryLimitMb(memoryLimitMb) * 1024L;
            return List.of(
                    "/bin/sh",
                    "-c",
                    "ulimit -v \"$1\" && exec \"$2\" --daemon",
                    "cutkernel",
                    Long.toString(limitKb),
                    exeAbs
            );
        }
        return List.of(exeAbs, "--daemon");
    }

    private static String toSingleLineJson(String rawJson) {
        if (rawJson == null || rawJson.isEmpty()) {
            return "{}";
        }
        if (rawJson.indexOf('\n') < 0 && rawJson.indexOf('\r') < 0) {
            return rawJson;
        }
        StringBuilder sb = new StringBuilder(rawJson.length());
        for (int i = 0; i < rawJson.length(); i++) {
            char ch = rawJson.charAt(i);
            if (ch == '\r' || ch == '\n') {
                sb.append(' ');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static int awaitExitCodeBrief(Process process) {
        if (!process.isAlive()) {
            return process.exitValue();
        }
        try {
            if (process.waitFor(200L, TimeUnit.MILLISECONDS)) {
                return process.exitValue();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return -1;
    }

    private static String abbreviate(String text) {
        if (text == null || text.length() <= 160) {
            return text;
        }
        return text.substring(0, 160) + "...";
    }
}
