package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SciPy HiGHS 温热常驻 Worker 进程池（纯 JDK，服务于 {@link HighsProcessBridge}）。
 */
final class HighsWarmWorkerPool {
    private static final int MAX_ACTIVE_WORKERS = 2;
    private static final long WARM_READY_TIMEOUT_MS = 12_000L;

    @FunctionalInterface
    interface PayloadBuilder {
        byte[] build(long remAfterAcquireMs) throws IOException;
    }

    @FunctionalInterface
    interface ResponseParser<T> {
        T parse(byte[] respBytes) throws IOException;
    }

    private final long idleTtlNanos;
    private final AtomicBoolean closed;
    private final Semaphore workerPermits = new Semaphore(MAX_ACTIVE_WORKERS, true);
    private final ConcurrentLinkedDeque<HighsProcessBridge.WarmWorker> idleWorkers = new ConcurrentLinkedDeque<>();
    private final Set<HighsProcessBridge.WarmWorker> activeWorkers = ConcurrentHashMap.newKeySet();
    private final AtomicInteger readerThreadSeq = new AtomicInteger(0);
    private final ExecutorService readExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "highs-warm-reader-" + readerThreadSeq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    HighsWarmWorkerPool(long idleTtlNanos, AtomicBoolean closed) {
        this.idleTtlNanos = idleTtlNanos;
        this.closed = closed;
    }

    <T> T execute(
            String pythonCmd,
            long deadlineNanos,
            String tempPrefix,
            PayloadBuilder payloadBuilder,
            ResponseParser<T> respParser,
            String failurePrefix
    ) {
        ComputationCancellation.check();
        long remWaitMs = HighsProcessBridge.remainingMillis(deadlineNanos);
        boolean acquired;
        try {
            acquired = workerPermits.tryAcquire(remWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("计算收到停止请求");
        }
        if (!acquired) {
            throw new ComputationTimeout();
        }
        Path reqDir = null;
        HighsProcessBridge.WarmWorker worker = null;
        boolean healthy = false;
        try {
            ComputationCancellation.check();
            if (closed.get()) {
                throw new IllegalStateException("HiGHS 桥接器已关闭");
            }
            worker = acquireWarmWorker(pythonCmd, deadlineNanos);
            long remAfterAcquireMs = HighsProcessBridge.remainingMillis(deadlineNanos);
            byte[] reqBytes = payloadBuilder.build(remAfterAcquireMs);

            if (reqBytes.length <= HighsProcessBridge.INLINE_IPC_LIMIT_BYTES) {
                worker.writer.write("INLINE ");
                worker.writer.write(new String(reqBytes, StandardCharsets.UTF_8));
                worker.writer.write('\n');
                worker.writer.flush();

                String ack = awaitLineWithDeadline(worker.reader, deadlineNanos);
                if (ack != null && ack.startsWith("INLINE_OK ")) {
                    worker.lastUsedNanos = System.nanoTime();
                    T result = respParser.parse(ack.substring(10).getBytes(StandardCharsets.UTF_8));
                    healthy = true;
                    return result;
                }
                if (!"INLINE_TOO_LARGE".equals(ack)) {
                    String errTail = HighsMpsCodec.readTail(worker.logFile);
                    throw new IllegalStateException(failurePrefix + " ack=" + ack + ", log=" + errTail);
                }
            }

            reqDir = Files.createTempDirectory(tempPrefix);
            Path reqFile = reqDir.resolve("request.json");
            Path respFile = reqDir.resolve("response.json");
            Files.write(reqFile, reqBytes);

            worker.writer.write(reqFile.toAbsolutePath() + "\t" + respFile.toAbsolutePath() + "\n");
            worker.writer.flush();

            String ack = awaitLineWithDeadline(worker.reader, deadlineNanos);
            if (!"OK".equals(ack) || !Files.isRegularFile(respFile)) {
                String errTail = HighsMpsCodec.readTail(worker.logFile);
                throw new IllegalStateException(failurePrefix + " ack=" + ack + ", log=" + errTail);
            }
            worker.lastUsedNanos = System.nanoTime();
            T result = respParser.parse(Files.readAllBytes(respFile));
            healthy = true;
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("SciPy HiGHS 温热桥接进程通信失败", error);
        } finally {
            HighsProcessBridge.deleteTempDirWithRetry(reqDir);
            releaseWarmWorker(worker, healthy);
            workerPermits.release();
        }
    }

    void closeAll() {
        HighsProcessBridge.WarmWorker idle;
        while ((idle = idleWorkers.pollFirst()) != null) {
            idle.destroyQuietly(false);
        }
        for (HighsProcessBridge.WarmWorker active : List.copyOf(activeWorkers)) {
            active.destroyQuietly(true);
        }
        activeWorkers.clear();
        readExecutor.shutdownNow();
    }

    private HighsProcessBridge.WarmWorker acquireWarmWorker(String pythonCmd, long deadlineNanos) throws IOException {
        long now = System.nanoTime();
        HighsProcessBridge.WarmWorker idle;
        while ((idle = idleWorkers.pollFirst()) != null) {
            if (idle.isAliveAndFresh(now, idleTtlNanos)) {
                activeWorkers.add(idle);
                return idle;
            }
            idle.destroyQuietly(false);
        }
        HighsProcessBridge.WarmWorker spawned = spawnWarmWorker(pythonCmd, deadlineNanos);
        activeWorkers.add(spawned);
        return spawned;
    }

    private void releaseWarmWorker(HighsProcessBridge.WarmWorker worker, boolean healthy) {
        if (worker == null) {
            return;
        }
        activeWorkers.remove(worker);
        if (!healthy || closed.get() || !worker.isAliveAndFresh(System.nanoTime(), idleTtlNanos)
                || idleWorkers.size() >= MAX_ACTIVE_WORKERS) {
            worker.destroyQuietly(!healthy);
            return;
        }
        idleWorkers.offerFirst(worker);
        if (closed.get()) {
            HighsProcessBridge.WarmWorker drained;
            while ((drained = idleWorkers.pollFirst()) != null) {
                drained.destroyQuietly(false);
            }
        }
    }

    private HighsProcessBridge.WarmWorker spawnWarmWorker(String pythonCmd, long deadlineNanos) throws IOException {
        Path dir = Files.createTempDirectory("cutdemo-highs-warm-");
        Path script = dir.resolve("highs_worker.py");
        Path errLog = dir.resolve("worker.err.log");
        Files.writeString(script, HighsSciPyScript.WORKER_SCRIPT, StandardCharsets.UTF_8);

        ProcessBuilder pb = new ProcessBuilder(pythonCmd, "-u", script.toString(), "--warm");
        if (dir.getParent() != null) {
            pb.directory(dir.getParent().toFile());
        }
        pb.redirectError(errLog.toFile());

        Process proc = pb.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
        HighsProcessBridge.WarmWorker candidate = new HighsProcessBridge.WarmWorker(proc, dir, errLog, writer, reader);

        long readyDeadline = Math.min(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WARM_READY_TIMEOUT_MS));
        try {
            String readyLine = awaitLineWithDeadline(reader, readyDeadline);
            if (!"READY".equals(readyLine)) {
                String tail = HighsMpsCodec.readTail(errLog);
                candidate.destroyQuietly(true);
                throw new IllegalStateException("SciPy HiGHS 温热进程握手失败: " + readyLine + ", log=" + tail);
            }
            if (closed.get()) {
                candidate.destroyQuietly(true);
                throw new IllegalStateException("HiGHS 桥接器已关闭");
            }
            return candidate;
        } catch (RuntimeException ex) {
            candidate.destroyQuietly(true);
            throw ex;
        }
    }

    private String awaitLineWithDeadline(BufferedReader reader, long deadlineNanos) {
        ComputationCancellation.check();
        if (System.nanoTime() >= deadlineNanos) {
            throw new ComputationTimeout();
        }
        Future<String> future = readExecutor.submit(reader::readLine);
        try {
            while (true) {
                ComputationCancellation.check();
                long remNanos = deadlineNanos - System.nanoTime();
                if (remNanos <= 0L) {
                    future.cancel(true);
                    throw new ComputationTimeout();
                }
                long waitMs = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNanos)));
                try {
                    return future.get(waitMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // continue polling cancellation and deadline
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new CancellationException("计算收到停止请求");
        } catch (ExecutionException e) {
            throw new IllegalStateException("读取 HiGHS Worker 输出失败", e.getCause());
        }
    }
}
