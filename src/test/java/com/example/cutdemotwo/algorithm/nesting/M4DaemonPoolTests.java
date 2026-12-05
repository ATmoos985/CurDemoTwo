package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Material;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M4 回归测试：覆盖 JB-B10（daemon 就绪握手超时/非法输出销毁槽位并抛 DaemonFallbackException）
 * 与 JB-B13（2D 原生引擎与 CutKernelDaemonPool 在获取并发许可后再统计 ACTIVE_PROCESSES 与 threads）。
 */
class M4DaemonPoolTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("windows");

    @TempDir
    Path tempDir;

    private static Process startShellCommand(String windowsCmd, String posixSh) throws IOException {
        if (IS_WINDOWS) {
            return new ProcessBuilder("cmd.exe", "/c", windowsCmd).start();
        }
        return new ProcessBuilder("/bin/sh", "-c", posixSh).start();
    }

    private Path createExecutableScript(String baseName, String windowsCmd, String posixSh) throws IOException {
        Path script = tempDir.resolve(IS_WINDOWS ? baseName + ".cmd" : baseName + ".sh");
        Files.writeString(script, IS_WINDOWS ? windowsCmd : posixSh, StandardCharsets.UTF_8);
        if (!IS_WINDOWS) {
            Files.setPosixFilePermissions(script, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
            ));
        }
        return script;
    }

    @Test
    void awaitReadyBannerThrowsDaemonFallbackAndDestroysProcessOnTimeout() throws Exception {
        Process process = startShellCommand("ping -n 10 127.0.0.1 >nul", "sleep 10");
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            assertThrows(CutKernelDaemonPool.DaemonFallbackException.class,
                    () -> pool.awaitReadyBannerForTest(CutKernelDaemonPool.KernelKind.GUILLOTINE, process, 150L));
            assertFalse(process.isAlive(), "就绪握手超时后必须销毁子进程");
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    @Test
    void awaitReadyBannerThrowsDaemonFallbackAndDestroysProcessOnNonJsonOutput() throws Exception {
        Process process = startShellCommand(
                "echo not-valid-json-banner & ping -n 10 127.0.0.1 >nul",
                "echo not-valid-json-banner; sleep 10"
        );
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            assertThrows(CutKernelDaemonPool.DaemonFallbackException.class,
                    () -> pool.awaitReadyBannerForTest(CutKernelDaemonPool.KernelKind.IRREGULAR, process, 2_000L));
            assertFalse(process.isAlive(), "输出非 JSON 握手行时必须销毁子进程");
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    @Test
    void awaitReadyBannerThrowsDaemonFallbackAndDestroysProcessOnNonReadyJson() throws Exception {
        Process process = startShellCommand(
                "echo {\"event\":\"error\",\"message\":\"bad\"} & ping -n 10 127.0.0.1 >nul",
                "printf '{\"event\":\"error\",\"message\":\"bad\"}\\n'; sleep 10"
        );
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            assertThrows(CutKernelDaemonPool.DaemonFallbackException.class,
                    () -> pool.awaitReadyBannerForTest(CutKernelDaemonPool.KernelKind.GUILLOTINE, process, 2_000L));
            assertFalse(process.isAlive(), "输出非 ready 事件 JSON 时必须销毁子进程");
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    @Test
    void awaitReadyBannerSkipsBlankLinesAndAcceptsReadyEvent() throws Exception {
        Process process = startShellCommand(
                "echo. & echo {\"event\":\"ready\"} & set /p done=",
                "printf '\\n{\"event\":\"ready\"}\\n'; read -r done"
        );
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            assertDoesNotThrow(() -> pool.awaitReadyBannerForTest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE, process, 2_000L));
            assertTrue(process.isAlive());
            assertEquals(1, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        }
        assertFalse(process.isAlive(), "close() 后合法常驻子进程应被正常回收");
    }

    @Test
    void queuedDaemonRequestsDoNotInflateActiveProcessesOrStarveThreads() throws Exception {
        String winScript = """
                @echo off
                :loop
                set "req="
                set /p req=
                if not defined req exit /b 0
                echo {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":5,"pieces":[],"cuts":[],"remnants":[]}
                goto loop
                """;
        String posixScript = """
                #!/bin/sh
                while IFS= read -r req; do
                  printf '{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":5,"pieces":[],"cuts":[],"remnants":[]}\\n'
                done
                """;
        Path script = createExecutableScript("mock-permit-daemon", winScript, posixScript);

        int baselineActive = CutKernelGuillotineEngine.activeProcessCount();
        List<Integer> observedActive = new CopyOnWriteArrayList<>();
        List<Integer> observedThreads = new CopyOnWriteArrayList<>();
        CountDownLatch firstInsidePermit = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger callSeq = new AtomicInteger(0);

        ExecutorService exec = Executors.newFixedThreadPool(4);
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(exec.submit(() -> pool.execute(
                        new CutKernelDaemonPool.DaemonRequest(
                                CutKernelDaemonPool.KernelKind.GUILLOTINE,
                                script.toString(),
                                256,
                                1,
                                5_000L,
                                "",
                                2_000L,
                                false
                        ),
                        remainingMs -> {
                            int seq = callSeq.incrementAndGet();
                            if (seq == 1) {
                                firstInsidePermit.countDown();
                                try {
                                    assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            int active = CutKernelGuillotineEngine.activeProcessCount() - baselineActive;
                            observedActive.add(active);
                            observedThreads.add(CutKernelGuillotineEngine.resolveThreads(Math.max(1, active), 8));
                            return "{}";
                        },
                        null
                )));
            }

            assertTrue(firstInsidePermit.await(5, TimeUnit.SECONDS));
            // 等待其余 3 个线程到达并发许可排队，验证 ACTIVE_PROCESSES 不会虚增到 4
            Thread.sleep(120L);
            assertEquals(1, CutKernelGuillotineEngine.activeProcessCount() - baselineActive,
                    "排队中的请求绝不能提前递增 ACTIVE_PROCESSES");
            releaseFirst.countDown();

            for (Future<String> future : futures) {
                assertEquals("FEASIBLE", JSON.readTree(future.get(10, TimeUnit.SECONDS)).path("status").asText());
            }
        } finally {
            exec.shutdownNow();
        }

        assertEquals(4, observedActive.size());
        assertTrue(observedActive.stream().allMatch(a -> a == 1),
                "maxPoolSize=1 时每次许可内活跃进程数必须为 1，实际=" + observedActive);
        assertTrue(observedThreads.stream().allMatch(t -> t == 6),
                "8 核下排队请求不得把运行中求解器压成单线程，实际=" + observedThreads);
        assertEquals(baselineActive, CutKernelGuillotineEngine.activeProcessCount());
    }

    @Test
    void allThree2DEnginesComputeThreadsAfterAcquiringDaemonPermit() throws Exception {
        String winScript = """
                @echo off
                :loop
                set "req="
                set /p req=
                if not defined req exit /b 0
                ping -n 2 127.0.0.1 >nul
                echo {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":10,"pieces":[],"cuts":[],"remnants":[]}
                goto loop
                """;
        String posixScript = """
                #!/bin/sh
                while IFS= read -r req; do
                  sleep 0.15
                  printf '{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":10,"pieces":[],"cuts":[],"remnants":[]}\\n'
                done
                """;
        Path script = createExecutableScript("mock-engine-threads", winScript, posixScript);
        int expectedSingleActiveThreads = CutKernelGuillotineEngine.resolveThreads(1);

        List<String> capturedJsons = new CopyOnWriteArrayList<>();
        try (CutKernelDaemonPool capturingPool = new CutKernelDaemonPool() {
            @Override
            public String execute(
                    DaemonRequest request,
                    LongFunction<String> requestJsonForBudgetMs,
                    IncumbentStreamContext.IncumbentListener listener
            ) throws DaemonFallbackException, DaemonTimeoutException, IOException {
                return super.execute(request, remainingMs -> {
                    String built = requestJsonForBudgetMs.apply(remainingMs);
                    capturedJsons.add(built);
                    return built;
                }, listener);
            }
        }) {
            CutKernelGuillotineEngine guillotine = new CutKernelGuillotineEngine(
                    new ToolpathOptimizerService(), new CutBoundaryCompletionService(), capturingPool);
            ReflectionTestUtils.setField(guillotine, "solverPath", script.toString());
            ReflectionTestUtils.setField(guillotine, "maxConcurrentProcesses", 1);

            CutKernelIrregularEngine irregular = new CutKernelIrregularEngine(capturingPool);
            ReflectionTestUtils.setField(irregular, "solverPath", script.toString());
            ReflectionTestUtils.setField(irregular, "maxConcurrentProcesses", 1);

            CutKernelOrthogonalEngine orthogonal = new CutKernelOrthogonalEngine(
                    new ToolpathOptimizerService(), capturingPool);
            ReflectionTestUtils.setField(orthogonal, "solverPath", script.toString());
            ReflectionTestUtils.setField(orthogonal, "maxConcurrentProcesses", 1);

            NestingProblem gProb = new NestingProblem(
                    "1", "mm",
                    new Material("m1", Shape.rectangle(1000, 600), List.of(), false),
                    List.of(new Part(1, "P1", Shape.rectangle(200, 150), 2, false)),
                    new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 0, "MAXIMIZE_PIECE_AREA"),
                    "cutkernel-guillotine", 5);
            NestingProblem iProb = new NestingProblem(
                    "1", "mm",
                    new Material("m2", Shape.rectangle(1000, 600), List.of(), false),
                    List.of(new Part(1, "P2", Shape.rectangle(200, 150), 2, false)),
                    new NestingProblem.Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA"),
                    "cutkernel-irregular", 5);
            NestingProblem oProb = new NestingProblem(
                    "1", "mm",
                    new Material("m3", Shape.rectangle(1000, 600), List.of(), false),
                    List.of(new Part(1, "P3", Shape.rectangle(100, 100), 25, false)),
                    new NestingProblem.Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA"),
                    "cutkernel-orthogonal", 5);

            verifyEngineConcurrentThreads(guillotine, gProb, capturedJsons, expectedSingleActiveThreads);
            verifyEngineConcurrentThreads(irregular, iProb, capturedJsons, expectedSingleActiveThreads);
            verifyEngineConcurrentThreads(orthogonal, oProb, capturedJsons, expectedSingleActiveThreads);
        }
        assertEquals(0, CutKernelGuillotineEngine.activeProcessCount());
    }

    private static void verifyEngineConcurrentThreads(
            ICutSolverEngine engine,
            NestingProblem problem,
            List<String> capturedJsons,
            int expectedThreads
    ) throws Exception {
        capturedJsons.clear();
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService exec = Executors.newFixedThreadPool(4);
        try {
            List<Future<EngineResult>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(exec.submit(() -> {
                    startGate.await();
                    return engine.solve(problem);
                }));
            }
            startGate.countDown();
            for (Future<EngineResult> f : futures) {
                EngineResult res = f.get(15, TimeUnit.SECONDS);
                assertTrue(res.isSuccess(), engine.getEngineType() + " 失败: " + res.getMessage());
            }
        } finally {
            exec.shutdownNow();
        }
        assertEquals(4, capturedJsons.size());
        for (String json : capturedJsons) {
            JsonNode node = JSON.readTree(json);
            assertEquals(expectedThreads, node.get("threads").asInt(),
                    engine.getEngineType() + " 并发排队时不应拉低 threads，实际 JSON=" + json);
        }
    }

    @Test
    void threeArgExecuteDelegatesToSubclassOverridingOnlyTwoArgExecute() throws Exception {
        int baselineActive = CutKernelGuillotineEngine.activeProcessCount();
        List<String> receivedJsons = new ArrayList<>();
        List<Integer> observedActiveDuringBuild = new ArrayList<>();
        try (CutKernelDaemonPool stubPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                receivedJsons.add(request.requestJson());
                return "{\"schemaVersion\":\"1\",\"status\":\"FEASIBLE\"}";
            }
        }) {
            CutKernelDaemonPool.DaemonRequest req = new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE,
                    "stub-non-existent-exe",
                    256,
                    1,
                    1_000L,
                    "",
                    1_500L,
                    false
            );
            String resp = stubPool.execute(req, budgetMs -> {
                observedActiveDuringBuild.add(CutKernelGuillotineEngine.activeProcessCount() - baselineActive);
                return "{\"budgetMs\":" + budgetMs + "}";
            }, null);
            assertEquals("{\"schemaVersion\":\"1\",\"status\":\"FEASIBLE\"}", resp);
        }
        assertEquals(List.of("{\"budgetMs\":1500}"), receivedJsons);
        assertEquals(List.of(1), observedActiveDuringBuild,
                "三参委托二参重写子类时，构建请求 JSON 期间活跃进程数应 >= 1");
        assertEquals(baselineActive, CutKernelGuillotineEngine.activeProcessCount());
    }
}
