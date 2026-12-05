package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.RangeProbeResult;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M4 回归测试（零 Spring/Jakarta/Jackson 依赖）：
 * 覆盖 JB-B11（WarmWorker 孙进程强杀、resolvePythonExecutable 双重检查锁、ShutdownHook 注销）
 * 与 JB-B13（SlittingWidthRangeProber corePoolSize=2 + allowCoreThreadTimeOut + 有界队列 8）。
 */
class M4SlittingBridgeTests {
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("windows");

    @TempDir
    Path tempDir;

    @Test
    void warmWorkerDestroyQuietlyDestroysDescendantsBeforeParentAndHandlesErrors(@TempDir Path dir) throws Exception {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        Path workDir = Files.createDirectory(dir.resolve("worker-tmp"));
        Path logFile = workDir.resolve("worker.err.log");

        ProcessHandle fakeDescendant = new StubProcessHandle(1002L, () -> events.add("descendant-destroy"));
        ProcessHandle throwingDescendant = new StubProcessHandle(1003L, () -> {
            events.add("descendant-throw");
            throw new SecurityException("simulated");
        });
        Process stubProcess = new StubProcess(events, Stream.of(fakeDescendant, throwingDescendant));

        HighsProcessBridge.WarmWorker worker = new HighsProcessBridge.WarmWorker(
                stubProcess,
                workDir,
                logFile,
                new BufferedWriter(new OutputStreamWriter(OutputStream.nullOutputStream(), StandardCharsets.UTF_8)),
                new BufferedReader(new InputStreamReader(InputStream.nullInputStream(), StandardCharsets.UTF_8))
        );
        worker.destroyQuietly(true);

        assertEquals(List.of("descendant-destroy", "descendant-throw", "parent-destroy"), events);
        assertFalse(Files.exists(workDir), "destroyQuietly 应清理临时目录");
    }

    @Test
    void warmWorkerDestroyQuietlyKillsRealDescendantSubprocessTree() throws Exception {
        Process process;
        if (IS_WINDOWS) {
            process = new ProcessBuilder(
                    "powershell", "-NoProfile", "-Command",
                    "$c = Start-Process -FilePath powershell -ArgumentList '-NoProfile','-Command','Start-Sleep -Seconds 30' -WindowStyle Hidden -PassThru; "
                            + "Write-Output $c.Id; [Console]::Out.Flush(); Start-Sleep -Seconds 30"
            ).start();
        } else {
            process = new ProcessBuilder(
                    "/bin/sh", "-c",
                    "sleep 30 & echo $!; wait"
            ).start();
        }

        BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        String childPidLine = reader.readLine();
        assertNotNull(childPidLine, "必须先拿到孙进程 PID");
        long childPid = Long.parseLong(childPidLine.trim());
        assertTrue(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false));

        Path workDir = Files.createDirectory(tempDir.resolve("real-worker"));
        HighsProcessBridge.WarmWorker worker = new HighsProcessBridge.WarmWorker(
                process,
                workDir,
                workDir.resolve("worker.err.log"),
                new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)),
                reader
        );
        worker.destroyQuietly(true);

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline
                && (process.isAlive() || ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false))) {
            Thread.sleep(30L);
        }
        assertFalse(process.isAlive(), "父进程必须已被终止");
        assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false),
                "孙进程必须已被一并强杀，不能残留孤儿进程");
    }

    @Test
    void resolvePythonExecutableProbesOnlyOnceUnderConcurrentColdStart() throws Exception {
        AtomicInteger probeCount = new AtomicInteger(0);
        CountDownLatch startGate = new CountDownLatch(1);

        ExecutorService exec = Executors.newFixedThreadPool(8);
        try (HighsProcessBridge bridge = new HighsProcessBridge(
                null,
                "mock-python",
                true,
                HighsProcessBridge.BackendMode.SCIPY,
                tempDir,
                TimeUnit.SECONDS.toNanos(60),
                cmd -> {
                    probeCount.incrementAndGet();
                    try {
                        Thread.sleep(60L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "mock-python".equals(cmd);
                }
        )) {
            List<Future<Optional<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(exec.submit(() -> {
                    startGate.await();
                    return bridge.resolvePythonExecutable();
                }));
            }
            startGate.countDown();
            for (Future<Optional<String>> future : futures) {
                assertEquals(Optional.of("mock-python"), future.get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, probeCount.get(), "并发冷启动时双重检查锁必须确保只探测一次");
            assertEquals(Optional.of("mock-python"), bridge.resolvePythonExecutable());
            assertEquals(1, probeCount.get());
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void slittingWorkerProcessPoolRemovesShutdownHookOnClose() {
        SlittingWorkerProcessPool pool = new SlittingWorkerProcessPool(
                1, 30, 1, pid -> List.of("echo"), () -> false);
        Thread hook = pool.shutdownHookForTest();
        assertNotNull(hook, "应记录注册到 Runtime 的 ShutdownHook 线程引用");
        pool.close();
        assertFalse(Runtime.getRuntime().removeShutdownHook(hook),
                "close() 后 ShutdownHook 必须已从 JVM Runtime 注销");
        assertDoesNotThrow(pool::close, "重复 close() 必须保持幂等");
    }

    @Test
    void slittingWidthRangeProberConfiguresCorePool2AllowCoreTimeoutAndQueue8() {
        try (SlittingWidthRangeProber prober = new SlittingWidthRangeProber()) {
            ThreadPoolExecutor pool = prober.workersForTest();
            assertEquals(2, pool.getCorePoolSize(), "corePoolSize 必须为 2 才能保证 2 路并行");
            assertEquals(2, pool.getMaximumPoolSize());
            assertTrue(pool.allowsCoreThreadTimeOut(), "必须启用 allowCoreThreadTimeOut");
            assertTrue(pool.getQueue() instanceof ArrayBlockingQueue<?>);
            assertEquals(8, pool.getQueue().remainingCapacity(), "有界队列容量必须为 8");
        }
    }

    @Test
    void slittingWidthRangeProberRunsThreeConcurrentProbesWithTwoWayParallelismWithoutSilentUnknown() throws Exception {
        SlittingProblem problem = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4350, 4400, 5, 30, "QUALITY",
                List.of(
                        new SlittingProblem.Order("tail", 4200, 1000, 1, "A"),
                        new SlittingProblem.Order("main", 4350, 1000, 9, "A")
                ),
                60
        ).withEngine(SlittingProblem.ENGINE_ORTOOLS);

        // 预热一次 OR-Tools JNI，避免冷加载耗时影响 3 路并发预算判定
        try (SlittingWidthRangeProber warmup = new SlittingWidthRangeProber()) {
            warmup.probe(problem, 4150);
        }

        ExecutorService exec = Executors.newFixedThreadPool(3);
        try (SlittingWidthRangeProber prober = new SlittingWidthRangeProber()) {
            CountDownLatch startGate = new CountDownLatch(1);
            List<Future<RangeProbeResult>> futures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                futures.add(exec.submit(() -> {
                    startGate.await();
                    return prober.probe(problem, 4150);
                }));
            }
            startGate.countDown();
            for (Future<RangeProbeResult> f : futures) {
                RangeProbeResult res = f.get(10, TimeUnit.SECONDS);
                assertEquals(Boolean.FALSE, res.currentMinWidthFeasible(), "第 3 路排队后仍应正常求解而非静默 UNKNOWN");
                assertEquals(4200, res.zeroOverMinWidthMm());
                assertTrue(res.complete());
            }
            assertEquals(2, prober.workersForTest().getLargestPoolSize(), "应实际达到 2 路并行而非退化为单线程");
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void slittingWidthRangeProberFallsBackToUnknownOnQueueFullAndOnTimeout() throws Exception {
        SlittingProblem problem = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4350, 4400, 5, 30, "QUALITY",
                List.of(
                        new SlittingProblem.Order("tail", 4200, 1000, 1, "A"),
                        new SlittingProblem.Order("main", 4350, 1000, 9, "A")
                ),
                60
        ).withEngine(SlittingProblem.ENGINE_ORTOOLS);

        try (SlittingWidthRangeProber prober = new SlittingWidthRangeProber()) {
            ThreadPoolExecutor workers = prober.workersForTest();
            CountDownLatch twoWorkersBusy = new CountDownLatch(2);
            CountDownLatch releaseHold = new CountDownLatch(1);
            List<Future<?>> blockers = new ArrayList<>();
            // 2 个运行中 + 8 个队列满
            for (int i = 0; i < 10; i++) {
                blockers.add(workers.submit(() -> {
                    twoWorkersBusy.countDown();
                    try {
                        releaseHold.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            assertTrue(twoWorkersBusy.await(2, TimeUnit.SECONDS));
            assertEquals(8, workers.getQueue().size());

            RangeProbeResult queueFullResult = prober.probe(problem, 4150);
            assertNull(queueFullResult.currentMinWidthFeasible());
            assertNull(queueFullResult.zeroOverMinWidthMm());
            assertFalse(queueFullResult.complete());

            releaseHold.countDown();
            for (Future<?> blocker : blockers) {
                blocker.get(5, TimeUnit.SECONDS);
            }
        }

        try (SlittingWidthRangeProber shortProber = new SlittingWidthRangeProber(TimeUnit.MILLISECONDS.toNanos(40))) {
            ThreadPoolExecutor workers = shortProber.workersForTest();
            CountDownLatch twoWorkersBusy = new CountDownLatch(2);
            CountDownLatch releaseHold = new CountDownLatch(1);
            Future<?> f1 = workers.submit(() -> {
                twoWorkersBusy.countDown();
                try { releaseHold.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            });
            Future<?> f2 = workers.submit(() -> {
                twoWorkersBusy.countDown();
                try { releaseHold.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            });
            assertTrue(twoWorkersBusy.await(2, TimeUnit.SECONDS));

            RangeProbeResult timeoutResult = shortProber.probe(problem, 4150);
            assertNull(timeoutResult.currentMinWidthFeasible());
            assertNull(timeoutResult.zeroOverMinWidthMm());
            assertFalse(timeoutResult.complete());

            releaseHold.countDown();
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
        }
    }

    private static final class StubProcess extends Process {
        private final List<String> events;
        private final Stream<ProcessHandle> descendants;
        private volatile boolean alive = true;

        StubProcess(List<String> events, Stream<ProcessHandle> descendants) {
            this.events = events;
            this.descendants = descendants;
        }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() { alive = false; return 0; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return !alive; }
        @Override public int exitValue() { return 0; }
        @Override public boolean isAlive() { return alive; }
        @Override public void destroy() { destroyForcibly(); }

        @Override
        public Process destroyForcibly() {
            events.add("parent-destroy");
            alive = false;
            return this;
        }

        @Override
        public Stream<ProcessHandle> descendants() {
            return descendants;
        }
    }

    private static final class StubProcessHandle implements ProcessHandle {
        private final long pid;
        private final Runnable onDestroy;

        StubProcessHandle(long pid, Runnable onDestroy) {
            this.pid = pid;
            this.onDestroy = onDestroy;
        }

        @Override public long pid() { return pid; }
        @Override public Optional<ProcessHandle> parent() { return Optional.empty(); }
        @Override public Stream<ProcessHandle> children() { return Stream.empty(); }
        @Override public Stream<ProcessHandle> descendants() { return Stream.empty(); }
        @Override public Info info() {
            return new Info() {
                @Override public Optional<String> command() { return Optional.empty(); }
                @Override public Optional<String> commandLine() { return Optional.empty(); }
                @Override public Optional<String[]> arguments() { return Optional.empty(); }
                @Override public Optional<Instant> startInstant() { return Optional.empty(); }
                @Override public Optional<Duration> totalCpuDuration() { return Optional.empty(); }
                @Override public Optional<String> user() { return Optional.empty(); }
            };
        }
        @Override public CompletableFuture<ProcessHandle> onExit() { return CompletableFuture.completedFuture(this); }
        @Override public boolean supportsNormalTermination() { return false; }
        @Override public boolean destroy() { return destroyForcibly(); }
        @Override public boolean destroyForcibly() { onDestroy.run(); return true; }
        @Override public boolean isAlive() { return false; }
        @Override public int compareTo(ProcessHandle other) { return Long.compare(pid, other.pid()); }
    }
}
