package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * 一维分切引擎隔离常驻子进程池与有限 stderr 环形缓冲（纯 JDK 实现，零 Spring/Jakarta/Jackson 依赖）。
 * 负责并发准入信号量、空闲子进程复用、TTL 定时回收、异常诊断日志以及超时/取消时强杀子进程树。
 */
final class SlittingWorkerProcessPool implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(SlittingWorkerProcessPool.class);
    static final int STDERR_RING_CAPACITY_BYTES = 4096;
    private static final long WORKER_READY_TIMEOUT_MS = 25_000L;

    @FunctionalInterface
    interface WorkerCommandFactory {
        List<String> create(long parentPid) throws IOException;
    }

    private final int maxIdleWorkers;
    private final long idleTtlSeconds;
    private final long idleTtlNanos;
    private final int maxActiveWorkers;
    private final WorkerCommandFactory workerCommandFactory;
    private final BooleanSupplier availabilityCheck;
    private final Semaphore activeWorkerPermits;
    private final ScheduledExecutorService idleReaper;
    private final ConcurrentLinkedDeque<WarmWorker> idleWorkers = new ConcurrentLinkedDeque<>();
    private final Set<WarmWorker> activeWorkers = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread shutdownHook;
    private volatile Thread prewarmThread;

    SlittingWorkerProcessPool(int maxIdleWorkers, long idleTtlSeconds, int maxActiveWorkers,
                              WorkerCommandFactory workerCommandFactory, BooleanSupplier availabilityCheck) {
        this.maxIdleWorkers = maxIdleWorkers;
        this.idleTtlSeconds = idleTtlSeconds;
        this.idleTtlNanos = TimeUnit.SECONDS.toNanos(idleTtlSeconds);
        this.maxActiveWorkers = maxActiveWorkers;
        this.workerCommandFactory = workerCommandFactory;
        this.availabilityCheck = availabilityCheck;
        this.activeWorkerPermits = new Semaphore(maxActiveWorkers, true);
        this.idleReaper = createIdleReaper(maxIdleWorkers, idleTtlSeconds);
        this.shutdownHook = registerShutdownCleanup(this);
    }

    private ScheduledExecutorService createIdleReaper(int maxIdle, long ttlSeconds) {
        if (maxIdle <= 0) return null;
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "slitting-idle-reaper");
            t.setDaemon(true);
            return t;
        });
        long periodMs = Math.max(250L, Math.min(10_000L, TimeUnit.SECONDS.toMillis(ttlSeconds) / 2));
        scheduler.scheduleWithFixedDelay(this::evictExpiredIdleWorkers, periodMs, periodMs, TimeUnit.MILLISECONDS);
        return scheduler;
    }

    private static Thread registerShutdownCleanup(SlittingWorkerProcessPool pool) {
        WeakReference<SlittingWorkerProcessPool> ref = new WeakReference<>(pool);
        Thread hook = new Thread(() -> {
            SlittingWorkerProcessPool target = ref.get();
            if (target != null) target.close();
        }, "slitting-worker-pool-shutdown");
        try {
            Runtime.getRuntime().addShutdownHook(hook);
            return hook;
        } catch (IllegalStateException ignored) {
            return null;
        }
    }

    Thread shutdownHookForTest() { return shutdownHook; }

    int maxIdleWorkers() { return maxIdleWorkers; }
    long idleTtlSeconds() { return idleTtlSeconds; }
    int maxActiveWorkers() { return maxActiveWorkers; }
    boolean isClosed() { return closed.get(); }
    int idleWorkerCount() { return idleWorkers.size(); }

    void warmUpAsync() {
        int target = Math.min(maxIdleWorkers, maxActiveWorkers);
        if (closed.get() || target <= 0 || !availabilityCheck.getAsBoolean()) return;
        Thread t = new Thread(() -> {
            for (int i = 0; i < target && !closed.get() && idleWorkers.size() < target; i++) {
                try {
                    returnToPool(startWarmWorker(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WORKER_READY_TIMEOUT_MS)));
                } catch (RuntimeException | IOException ignored) {
                    break;
                }
            }
        }, "slitting-worker-prewarm");
        t.setDaemon(true);
        prewarmThread = t;
        t.start();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (shutdownHook != null && Thread.currentThread() != shutdownHook) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
            }
        }
        Thread pw = prewarmThread;
        if (pw != null) pw.interrupt();
        if (idleReaper != null) idleReaper.shutdownNow();
        WarmWorker idle;
        while ((idle = idleWorkers.poll()) != null) idle.shutdownQuietly();
        for (WarmWorker active : List.copyOf(activeWorkers)) active.destroyAndWait();
        activeWorkers.clear();
    }

    int evictExpiredIdleWorkers() {
        if (closed.get() || idleWorkers.isEmpty()) return 0;
        long now = System.nanoTime();
        int evicted = 0;
        for (WarmWorker w : idleWorkers) {
            if ((!w.isAlive() || now - w.lastReturnedNanos() >= idleTtlNanos) && idleWorkers.remove(w)) {
                w.shutdownQuietly();
                evicted++;
            }
        }
        return evicted;
    }

    static final int INLINE_IPC_LIMIT_BYTES = 8_388_608;

    @FunctionalInterface
    private interface WorkerCall {
        String invoke(WarmWorker worker) throws IOException;
    }

    String executeOnWarmWorker(Path input, Path output, long deadlineNanos) throws IOException {
        return executeWithWarmWorker(
                worker -> worker.solve(input, output, deadlineNanos),
                resp -> "OK".equals(resp) || "INVALID".equals(resp),
                deadlineNanos);
    }

    String executeInlineOnWarmWorker(String singleLineProblemJson, long deadlineNanos) throws IOException {
        return executeWithWarmWorker(
                worker -> worker.solveInline(singleLineProblemJson, deadlineNanos),
                resp -> resp != null && (resp.startsWith("{\"status\":\"OK\"")
                        || resp.startsWith("{\"status\":\"INVALID\"")
                        || resp.startsWith("{\"status\":\"TOO_LARGE\"")),
                deadlineNanos);
    }

    private String executeWithWarmWorker(
            WorkerCall call,
            java.util.function.Predicate<String> keepWarmPredicate,
            long deadlineNanos) throws IOException {
        acquireActivePermit(deadlineNanos);
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                boolean reused = false;
                WarmWorker worker = pollAliveIdleWorker();
                if (worker != null) {
                    reused = true;
                } else {
                    worker = startWarmWorker(deadlineNanos);
                }
                activeWorkers.add(worker);
                boolean keepWarm = false;
                boolean abnormalExit = false;
                String response = null;
                try {
                    response = call.invoke(worker);
                    boolean validProtocol = keepWarmPredicate.test(response);
                    keepWarm = validProtocol && worker.isAlive() && !closed.get();
                    if (!keepWarm && !validProtocol) {
                        abnormalExit = true;
                    }
                    return response;
                } catch (IOException ioError) {
                    abnormalExit = true;
                    if (reused && attempt == 0) {
                        // 空闲复用的子进程若在等待期间意外退出，立即销毁并冷启动一个新实例重试一次。
                        continue;
                    }
                    throw ioError;
                } catch (ComputationTimeout timeout) {
                    abnormalExit = true;
                    throw timeout;
                } catch (RuntimeException runtimeError) {
                    if (!(runtimeError instanceof CancellationException)) {
                        abnormalExit = true;
                    }
                    throw runtimeError;
                } finally {
                    activeWorkers.remove(worker);
                    if (keepWarm) {
                        returnToPool(worker);
                    } else {
                        // 超时、取消或异常退出时立即阻塞强杀子进程树，确保 native 求解线程彻底释放。
                        worker.destroyAndWait();
                        if (abnormalExit) {
                            logWorkerDiagnostic("一维求解子进程异常结束", worker, response);
                        }
                    }
                }
            }
            throw new IllegalStateException("一维温热子进程重试失败");
        } finally {
            activeWorkerPermits.release();
        }
    }

    private void acquireActivePermit(long deadlineNanos) {
        while (true) {
            ComputationCancellation.check();
            if (closed.get()) throw new IllegalStateException("一维计算引擎已关闭");
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) throw new ComputationTimeout();
            long waitMs = Math.min(
                    IsolatedProcessRunner.DEFAULT_POLL_MILLIS,
                    Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            try {
                if (activeWorkerPermits.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) {
                    if (closed.get()) {
                        activeWorkerPermits.release();
                        throw new IllegalStateException("一维计算引擎已关闭");
                    }
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("计算收到停止请求");
            }
        }
    }

    private WarmWorker pollAliveIdleWorker() {
        long now = System.nanoTime();
        WarmWorker worker;
        while ((worker = idleWorkers.pollFirst()) != null) {
            if (worker.isAlive() && (now - worker.lastReturnedNanos() < idleTtlNanos)) {
                return worker;
            }
            worker.shutdownQuietly();
        }
        return null;
    }

    private void returnToPool(WarmWorker worker) {
        if (closed.get() || maxIdleWorkers <= 0 || !worker.isAlive() || idleWorkers.size() >= maxIdleWorkers) {
            worker.shutdownQuietly();
            return;
        }
        worker.markReturned();
        idleWorkers.offerFirst(worker);
        while (idleWorkers.size() > maxIdleWorkers) {
            WarmWorker extra = idleWorkers.pollLast();
            if (extra != null) extra.shutdownQuietly();
        }
        if (closed.get()) {
            WarmWorker drained;
            while ((drained = idleWorkers.poll()) != null) drained.shutdownQuietly();
        }
    }

    private WarmWorker startWarmWorker(long requestDeadlineNanos) throws IOException {
        ComputationCancellation.check();
        var cmd = workerCommandFactory.create(ProcessHandle.current().pid());
        Process process = new ProcessBuilder(cmd).start();
        WarmWorker worker = new WarmWorker(process);
        long readyDeadlineNanos = Math.min(
                requestDeadlineNanos,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WORKER_READY_TIMEOUT_MS));
        try {
            String ready = worker.awaitLine(readyDeadlineNanos);
            if (!"READY".equals(ready)) {
                throw new IOException("一维常驻子进程握手失败: " + ready);
            }
            return worker;
        } catch (RuntimeException | IOException error) {
            worker.destroyAndWait();
            if (!(error instanceof CancellationException)) {
                logWorkerDiagnostic("一维常驻子进程启动/握手失败", worker, null);
            }
            throw error;
        }
    }

    private static void logWorkerDiagnostic(String reason, WarmWorker worker, String response) {
        String stderrTail = worker.stderrTail();
        int exitCode = worker.exitCodeOrMinusOne();
        if (!stderrTail.isEmpty()) {
            log.warn("{} (pid={}, exitCode={}, response={})，stderr 尾部 4KB：\n{}",
                    reason, worker.pid(), exitCode, response, stderrTail);
        } else {
            log.warn("{} (pid={}, exitCode={}, response={})，子进程无 stderr 输出",
                    reason, worker.pid(), exitCode, response);
        }
    }

    static long computeIoAndValidationMarginMs(long remainingMs) {
        return remainingMs <= 600L ? Math.max(80L, remainingMs / 4) : Math.min(1_200L, Math.max(400L, remainingMs / 15));
    }

    static class BoundedStderrBuffer {
        private final byte[] ring;
        private int writePos;
        private int count;

        BoundedStderrBuffer(int capacity) {
            this.ring = new byte[Math.max(64, capacity)];
        }

        synchronized void append(byte[] data, int offset, int length) {
            if (length <= 0) return;
            if (length >= ring.length) {
                System.arraycopy(data, offset + length - ring.length, ring, 0, ring.length);
                writePos = 0;
                count = ring.length;
                return;
            }
            int firstPart = Math.min(length, ring.length - writePos);
            System.arraycopy(data, offset, ring, writePos, firstPart);
            int remaining = length - firstPart;
            if (remaining > 0) System.arraycopy(data, offset + firstPart, ring, 0, remaining);
            writePos = (writePos + length) % ring.length;
            count = Math.min(ring.length, count + length);
        }

        synchronized void reset() {
            writePos = 0;
            count = 0;
        }

        synchronized String snapshotUtf8() {
            if (count == 0) return "";
            byte[] ordered = new byte[count];
            int start = (writePos - count + ring.length) % ring.length;
            int firstPart = Math.min(count, ring.length - start);
            System.arraycopy(ring, start, ordered, 0, firstPart);
            int remaining = count - firstPart;
            if (remaining > 0) System.arraycopy(ring, 0, ordered, firstPart, remaining);
            return new String(ordered, StandardCharsets.UTF_8).trim();
        }
    }

    static class WarmWorker {
        private final Process process;
        private final BufferedWriter stdin;
        private final BufferedReader stdout;
        private final InputStream stderr;
        private final ExecutorService readerExecutor;
        private final BoundedStderrBuffer stderrBuffer;
        private final Thread stderrDrainThread;
        private volatile long lastReturnedNanos = System.nanoTime();

        WarmWorker(Process process) {
            this.process = process;
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            this.stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            this.stderr = process.getErrorStream();
            this.stderrBuffer = new BoundedStderrBuffer(STDERR_RING_CAPACITY_BYTES);
            this.readerExecutor = Executors.newSingleThreadExecutor(runnable -> {
                Thread t = new Thread(runnable, "slitting-worker-io-" + process.pid());
                t.setDaemon(true);
                return t;
            });
            this.stderrDrainThread = new Thread(this::drainStderr, "slitting-worker-err-" + process.pid());
            this.stderrDrainThread.setDaemon(true);
            this.stderrDrainThread.start();
        }

        private void drainStderr() {
            byte[] chunk = new byte[1024];
            try {
                int n;
                while ((n = stderr.read(chunk)) != -1) stderrBuffer.append(chunk, 0, n);
            } catch (IOException ignored) {
                // 子进程退出关闭管道时自然结束读取。
            }
        }

        long pid() { return process.pid(); }
        int exitCodeOrMinusOne() { return process.isAlive() ? -1 : process.exitValue(); }
        String stderrTail() { return stderrBuffer.snapshotUtf8(); }
        void markReturned() { this.lastReturnedNanos = System.nanoTime(); }
        long lastReturnedNanos() { return lastReturnedNanos; }
        boolean isAlive() { return process.isAlive(); }

        String solve(Path input, Path output, long deadlineNanos) throws IOException {
            stderrBuffer.reset();
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0L) throw new ComputationTimeout();
            long workerBudgetMs = Math.max(250L, remainingMs - computeIoAndValidationMarginMs(remainingMs));
            var encoder = Base64.getEncoder();
            String commandLine = "SOLVE "
                    + encoder.encodeToString(input.toString().getBytes(StandardCharsets.UTF_8)) + " "
                    + encoder.encodeToString(output.toString().getBytes(StandardCharsets.UTF_8)) + " "
                    + workerBudgetMs + "ms";
            stdin.write(commandLine);
            stdin.newLine();
            stdin.flush();
            return awaitLine(deadlineNanos);
        }

        String solveInline(String singleLineProblemJson, long deadlineNanos) throws IOException {
            stderrBuffer.reset();
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0L) throw new ComputationTimeout();
            long workerBudgetMs = Math.max(250L, remainingMs - computeIoAndValidationMarginMs(remainingMs));
            stdin.write("SOLVE_INLINE ");
            stdin.write(Long.toString(workerBudgetMs));
            stdin.write("ms ");
            stdin.write(singleLineProblemJson);
            stdin.newLine();
            stdin.flush();
            return awaitLine(deadlineNanos);
        }

        String awaitLine(long deadlineNanos) throws IOException {
            Future<String> future = readerExecutor.submit(stdout::readLine);
            try {
                while (true) {
                    ComputationCancellation.check();
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0L) throw new ComputationTimeout();
                    long waitMs = Math.min(
                            IsolatedProcessRunner.DEFAULT_POLL_MILLIS,
                            Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                    try {
                        String line = future.get(waitMs, TimeUnit.MILLISECONDS);
                        if (line == null) {
                            int exit = process.isAlive() ? -1 : process.exitValue();
                            if (exit == 124) throw new ComputationTimeout();
                            throw new IOException("一维常驻子进程提前关闭，exit=" + exit);
                        }
                        return line;
                    } catch (TimeoutException ignored) {
                        if (!process.isAlive()) {
                            int exit = process.exitValue();
                            if (exit == 124) throw new ComputationTimeout();
                            throw new IOException("一维常驻子进程意外退出，exit=" + exit);
                        }
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("计算收到停止请求");
            } catch (ExecutionException execError) {
                if (execError.getCause() instanceof IOException io) throw io;
                throw new IOException("读取一维常驻子进程响应失败", execError.getCause());
            } finally {
                future.cancel(true);
            }
        }

        void shutdownQuietly() {
            try {
                if (process.isAlive()) {
                    stdin.write("QUIT");
                    stdin.newLine();
                    stdin.flush();
                    process.waitFor(500, TimeUnit.MILLISECONDS);
                }
            } catch (Exception ignored) {
            } finally {
                destroyAndWait();
            }
        }

        void destroyAndWait() {
            boolean interrupted = Thread.interrupted();
            try {
                // 先销毁子进程树切断 stdout/stderr 管道，使阻塞在 BufferedReader.readLine() 的读取线程立刻收到 EOF 释放内部锁，避免 close() 死锁。
                IsolatedProcessRunner.destroyProcessTree(process, -1L);
                readerExecutor.shutdownNow();
                try { readerExecutor.awaitTermination(1, TimeUnit.SECONDS); }
                catch (InterruptedException again) { interrupted = true; }
                try { stderrDrainThread.join(500L); }
                catch (InterruptedException again) { interrupted = true; }
                try { stdin.close(); } catch (Exception ignored) {}
                try { stdout.close(); } catch (Exception ignored) {}
                try { stderr.close(); } catch (Exception ignored) {}
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
