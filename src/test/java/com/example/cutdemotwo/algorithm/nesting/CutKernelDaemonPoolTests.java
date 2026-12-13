package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Material;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.PartRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Point;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Process;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import org.junit.jupiter.api.Assumptions;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link CutKernelDaemonPool} 常驻温热进程池专项测试：
 * 覆盖双内核真机连续复用、NDJSON incumbent+final 解析、异常输入不崩池、超时强杀自动重建、非 daemon 降级与优雅停机。
 */
class CutKernelDaemonPoolTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("windows");

    @TempDir
    Path tempDir;

    private static NestingProblem sampleGuillotineProblem() {
        return new NestingProblem(
                "1", "mm",
                new Material("m-rect", Shape.rectangle(1000, 600), List.of(), false),
                List.of(new Part(1, "P1", Shape.rectangle(400, 300), 2, true)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 2.0, "MAXIMIZE_PIECE_AREA"),
                "cutkernel-guillotine",
                2
        );
    }

    private static NestingProblem sampleIrregularProblem() {
        Shape lShape = new Shape("POLYGON", 300, 240, List.of(
                new Point(0, 0), new Point(300, 0), new Point(300, 120),
                new Point(140, 120), new Point(140, 240), new Point(0, 240)
        ));
        return new NestingProblem(
                "1", "mm",
                new Material("m-poly", Shape.rectangle(1000, 800), List.of(), false),
                List.of(new Part(1, "L1", lShape, 2, true)),
                new Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0.0, "MAXIMIZE_PIECE_AREA", 4.0),
                "cutkernel-irregular",
                2
        );
    }

    private static Path resolveExe(String unixName, String winName) {
        Path win = Path.of("data/solver", winName);
        if (Files.isRegularFile(win) && Files.isExecutable(win)) {
            return win;
        }
        Path unix = Path.of("data/solver", unixName);
        if (Files.isRegularFile(unix) && Files.isExecutable(unix)) {
            return unix;
        }
        return IS_WINDOWS ? win : unix;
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
    void realNativeDualDaemonPoolReusesSingleSlotAcrossMultipleRequestsAndCleansUpOnShutdown() {
        Path guillotineExe = resolveExe("cutkernel_guillotine", "cutkernel_guillotine.exe");
        Path irregularExe = resolveExe("cutkernel_irregular", "cutkernel_irregular.exe");
        Assumptions.assumeTrue(Files.isRegularFile(guillotineExe) && Files.isExecutable(guillotineExe)
                        && Files.isRegularFile(irregularExe) && Files.isExecutable(irregularExe),
                "跳过真机双 --daemon 复用测试：缺少原生可执行文件");

        CutKernelDaemonPool pool = new CutKernelDaemonPool();
        long gPid;
        long iPid;
        try {
            CutKernelGuillotineEngine gEngine = new CutKernelGuillotineEngine(
                    new com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService(),
                    new com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService(),
                    pool
            );
            ReflectionTestUtils.setField(gEngine, "solverPath", guillotineExe.toString());

            CutKernelIrregularEngine iEngine = new CutKernelIrregularEngine(pool);
            ReflectionTestUtils.setField(iEngine, "solverPath", irregularExe.toString());

            NestingProblem gProb = sampleGuillotineProblem();
            for (int k = 0; k < 3; k++) {
                EngineResult res = gEngine.solve(gProb);
                assertTrue(res.isSuccess(), "直刀 --daemon 第 " + (k + 1) + " 次请求失败: " + res.getMessage());
                assertNull(RectangularResultValidator.validate(gProb, res));
            }
            assertEquals(1, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertEquals(1L, pool.createdCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertEquals(2L, pool.reuseCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            gPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.GUILLOTINE);
            assertTrue(gPid > 0L);

            NestingProblem iProb = sampleIrregularProblem();
            for (int k = 0; k < 3; k++) {
                EngineResult res = iEngine.solve(iProb);
                assertTrue(res.isSuccess(), "异形 --daemon 第 " + (k + 1) + " 次请求失败: " + res.getMessage());
                assertNull(PolygonResultValidator.validate(iProb, res));
            }
            assertEquals(1, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
            assertEquals(1L, pool.createdCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
            assertEquals(2L, pool.reuseCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
            iPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.IRREGULAR);
            assertTrue(iPid > 0L);
            assertNotEquals(gPid, iPid);
        } finally {
            pool.shutdown();
        }

        assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
        assertFalse(ProcessHandle.of(gPid).map(ProcessHandle::isAlive).orElse(false),
                "shutdown 后直刀常驻子进程必须彻底退出");
        assertFalse(ProcessHandle.of(iPid).map(ProcessHandle::isAlive).orElse(false),
                "shutdown 后异形常驻子进程必须彻底退出");
    }

    @Test
    void ndjsonStreamParsesIncumbentAndFinalLinesAndStreamsToListener() throws Exception {
        String winScript = """
                @echo off
                set /p req1=
                echo {"event":"incumbent","elapsedMs":120,"placedCount":1,"usedLengthMm":520.5,"utilizationPct":64.2}
                echo {"event":"incumbent","elapsedMs":260,"placedCount":2,"usedLengthMm":480.0,"utilizationPct":79.8}
                echo {"event":"final","response":{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":280,"pieces":[],"cuts":[],"remnants":[]}}
                set /p req2=
                echo {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":15,"pieces":[],"cuts":[],"remnants":[]}
                exit /b 0
                """;
        String posixScript = """
                #!/bin/sh
                read -r req1 || exit 0
                printf '{"event":"incumbent","elapsedMs":120,"placedCount":1,"usedLengthMm":520.5,"utilizationPct":64.2}\\n'
                printf '{"event":"incumbent","elapsedMs":260,"placedCount":2,"usedLengthMm":480.0,"utilizationPct":79.8}\\n'
                printf '{"event":"final","response":{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":280,"pieces":[],"cuts":[],"remnants":[]}}\\n'
                read -r req2 || exit 0
                printf '{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":15,"pieces":[],"cuts":[],"remnants":[]}\\n'
                """;
        Path mockDaemon = createExecutableScript("mock-ndjson-daemon", winScript, posixScript);

        List<String> events = new CopyOnWriteArrayList<>();
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            String resp1 = pool.execute(
                    new CutKernelDaemonPool.DaemonRequest(
                            CutKernelDaemonPool.KernelKind.GUILLOTINE,
                            mockDaemon.toString(),
                            256,
                            1,
                            2000L,
                            "{\"streamIncumbents\":true}",
                            2000L,
                            1000L,
                            true
                    ),
                    (elapsedMs, placedCount, usedLengthMm, utilizationPct) ->
                            events.add(elapsedMs + "|" + placedCount + "|" + usedLengthMm + "|" + utilizationPct)
            );
            JsonNode j1 = JSON.readTree(resp1);
            assertEquals("FEASIBLE", j1.path("status").asText());
            assertEquals(280L, j1.path("elapsedMs").asLong());
            assertEquals(List.of("120|1|520.5|64.2", "260|2|480.0|79.8"), events);

            // 第二次复用同一槽位，无 streamIncumbents 包装直出响应
            String resp2 = pool.execute(
                    new CutKernelDaemonPool.DaemonRequest(
                            CutKernelDaemonPool.KernelKind.GUILLOTINE,
                            mockDaemon.toString(),
                            256,
                            1,
                            2000L,
                            "{\"streamIncumbents\":false}",
                            2000L,
                            1000L,
                            false
                    ),
                    null
            );
            assertEquals("FEASIBLE", JSON.readTree(resp2).path("status").asText());
            assertEquals(1L, pool.createdCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertEquals(1L, pool.reuseCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        }
    }

    @Test
    void malformedInputDoesNotCrashDaemonPoolAndSlotRemainsReusable() throws Exception {
        Path guillotineExe = resolveExe("cutkernel_guillotine", "cutkernel_guillotine.exe");
        Assumptions.assumeTrue(Files.isRegularFile(guillotineExe) && Files.isExecutable(guillotineExe),
                "跳过真机异常输入保活测试：缺少 cutkernel_guillotine");

        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            // 1. 先执行正常请求建立槽位
            String validJson = CutKernelGuillotineEngine.buildProtocolJson(
                    sampleGuillotineProblem(), sampleGuillotineProblem().parts(), 2);
            String ok1 = pool.execute(new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE, guillotineExe.toString(),
                    256, 1, 2000L, validJson, 2000L, false
            ), null);
            assertEquals("FEASIBLE", JSON.readTree(ok1).path("status").asText());
            long firstPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.GUILLOTINE);

            // 2. 发送非法 JSON 与非合法尺寸请求，不能崩池
            String badJsonResp = pool.execute(new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE, guillotineExe.toString(),
                    256, 1, 2000L, "{not-valid-json", 2000L, false
            ), null);
            JsonNode badNode = JSON.readTree(badJsonResp);
            assertEquals("NO_SOLUTION", badNode.path("status").asText());
            assertTrue(badNode.path("message").asText("").contains("Protocol error"));

            // 3. 发送带 streamIncumbents=true 的异常尺寸请求，同样返回 final 包装并保持同一 PID 存活
            String badDimsResp = pool.execute(new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE, guillotineExe.toString(),
                    256, 1, 2000L, "{\"rollW\":-10,\"rollH\":0,\"streamIncumbents\":true}", 2000L, true
            ), null);
            assertEquals("NO_SOLUTION", JSON.readTree(badDimsResp).path("status").asText());

            // 4. 再发正常请求，确认槽位 PID 未变且累计复用 3 次
            String ok2 = pool.execute(new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE, guillotineExe.toString(),
                    256, 1, 2000L, validJson, 2000L, false
            ), null);
            assertEquals("FEASIBLE", JSON.readTree(ok2).path("status").asText());
            assertEquals(firstPid, pool.lastSlotPid(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertEquals(1L, pool.createdCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertEquals(3L, pool.reuseCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        }
    }

    @Test
    void timeoutKillsHungDaemonSlotAndRebuildsFreshSlotForNextRequest() throws Exception {
        // 首次收到 "HANG" 时阻塞沉睡；正常请求立即响应
        String winScript = """
                @echo off
                set /p req=
                echo %req% | findstr /C:"HANG" >nul
                if not errorlevel 1 (
                  ping -n 15 127.0.0.1 >nul
                  exit /b 0
                )
                echo {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":10,"pieces":[],"cuts":[],"remnants":[]}
                set /p req2=
                exit /b 0
                """;
        String posixScript = """
                #!/bin/sh
                read -r req || exit 0
                case "$req" in
                  *HANG*)
                    sleep 15
                    exit 0
                    ;;
                esac
                printf '{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":10,"pieces":[],"cuts":[],"remnants":[]}\\n'
                read -r req2 || exit 0
                """;
        Path script = createExecutableScript("mock-timeout-daemon", winScript, posixScript);

        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            assertThrows(CutKernelDaemonPool.DaemonTimeoutException.class, () -> pool.execute(
                    new CutKernelDaemonPool.DaemonRequest(
                            CutKernelDaemonPool.KernelKind.IRREGULAR,
                            script.toString(),
                            256,
                            1,
                            2000L,
                            "{\"cmd\":\"HANG\"}",
                            150L,
                            200L,
                            false
                    ),
                    null
            ));
            long killedPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.IRREGULAR);
            assertEquals(1L, pool.timeoutDestroyCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
            assertFalse(ProcessHandle.of(killedPid).map(ProcessHandle::isAlive).orElse(false));

            String recovered = pool.execute(
                    new CutKernelDaemonPool.DaemonRequest(
                            CutKernelDaemonPool.KernelKind.IRREGULAR,
                            script.toString(),
                            256,
                            1,
                            2000L,
                            "{\"cmd\":\"OK\"}",
                            1000L,
                            500L,
                            false
                    ),
                    null
            );
            assertEquals("FEASIBLE", JSON.readTree(recovered).path("status").asText());
            long rebuiltPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.IRREGULAR);
            assertNotEquals(killedPid, rebuiltPid);
            assertEquals(2L, pool.createdCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
            assertEquals(1, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.IRREGULAR));
        }
    }

    @Test
    void nonDaemonExecutableSafelyFallsBackToOneShotInputOutputRunner() throws Exception {
        String winLegacy = """
                @echo off
                if "%~1"=="--daemon" (
                  echo Unknown flag --daemon 1>&2
                  exit /b 2
                )
                set OUT=
                :argloop
                if "%~1"=="" goto writeout
                if "%~1"=="--output" set OUT=%~2
                if "%~1"=="-o" set OUT=%~2
                shift
                goto argloop
                :writeout
                if "%OUT%"=="" exit /b 3
                > "%OUT%" echo {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":8,"exploredNodes":1,"beamWidthReached":1,"pieces":[{"typeId":0,"x":0,"y":0,"w":4000,"h":3000,"rotated":false},{"typeId":0,"x":4040,"y":0,"w":4000,"h":3000,"rotated":false}],"cuts":[{"horizontal":true,"pos":3020,"start":0,"end":10000,"stage":1},{"horizontal":false,"pos":4020,"start":0,"end":3000,"stage":2}],"remnants":[]}
                exit /b 0
                """;
        String posixLegacy = """
                #!/bin/sh
                if [ "$1" = "--daemon" ]; then
                  echo "Unknown flag --daemon" >&2
                  exit 2
                fi
                OUT=""
                while [ $# -gt 0 ]; do
                  case "$1" in
                    --output|-o) OUT="$2"; shift 2 ;;
                    *) shift ;;
                  esac
                done
                [ -z "$OUT" ] && exit 3
                cat > "$OUT" <<'EOF'
                {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":8,"exploredNodes":1,"beamWidthReached":1,"pieces":[{"typeId":0,"x":0,"y":0,"w":4000,"h":3000,"rotated":false},{"typeId":0,"x":4040,"y":0,"w":4000,"h":3000,"rotated":false}],"cuts":[{"horizontal":true,"pos":3020,"start":0,"end":10000,"stage":1},{"horizontal":false,"pos":4020,"start":0,"end":3000,"stage":2}],"remnants":[]}
                EOF
                """;
        Path legacyExe = createExecutableScript("legacy-non-daemon", winLegacy, posixLegacy);

        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            CutKernelGuillotineEngine engine = new CutKernelGuillotineEngine(
                    new com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService(),
                    new com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService(),
                    pool
            );
            ReflectionTestUtils.setField(engine, "solverPath", legacyExe.toString());

            NestingProblem prob = sampleGuillotineProblem();
            EngineResult res = engine.solve(prob);
            assertTrue(res.isSuccess(), "非 --daemon 可执行文件必须安全降级至 -i/-o 路径并成功返回: " + res.getMessage());
            assertEquals(2, res.getPieces().size());
            assertNull(RectangularResultValidator.validate(prob, res));
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        }
    }

    @Test
    void realNativeDaemonStreamsIncumbentsWithConstraintPackAndKitBinding() {
        Path irregularExe = resolveExe("cutkernel_irregular", "cutkernel_irregular.exe");
        Assumptions.assumeTrue(Files.isRegularFile(irregularExe) && Files.isExecutable(irregularExe),
                "跳过真机流式 incumbent 验证：缺少 cutkernel_irregular");

        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            CutKernelIrregularEngine engine = new CutKernelIrregularEngine(pool);
            ReflectionTestUtils.setField(engine, "solverPath", irregularExe.toString());

            Shape lShape = new Shape("POLYGON", 280, 220, List.of(
                    new Point(0, 0), new Point(280, 0), new Point(280, 110),
                    new Point(130, 110), new Point(130, 220), new Point(0, 220)
            ));
            NestingProblem prob = new NestingProblem(
                    "1", "mm",
                    new Material("m-kit", Shape.rectangle(1000, 1000), List.of(), false),
                    List.of(
                            new Part(1, "左片", lShape, 2, true, null,
                                    new PartRule("MAIN", null, null, null, null, null, "G1", "KIT-A", 1)),
                            new Part(2, "右片", Shape.rectangle(180, 160), 2, true, null,
                                    new PartRule("MAIN", null, null, null, null, null, "G1", "KIT-A", 1))
                    ),
                    new Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA", 4.0),
                    "cutkernel-irregular",
                    2,
                    new ConstraintPack("garment-test", "服装测试", 10.0, 10.0, 5.0, 5.0, 0.5, 400L, true)
            );

            List<Double> seenUtils = new ArrayList<>();
            EngineResult res;
            try (var scope = IncumbentStreamContext.bind((elapsedMs, placedCount, usedLengthMm, utilizationPct) -> {
                assertTrue(elapsedMs >= 0);
                assertTrue(placedCount > 0);
                assertTrue(usedLengthMm > 0);
                seenUtils.add(utilizationPct);
            })) {
                res = engine.solve(prob);
            }
            assertFalse(IncumbentStreamContext.hasListener());
            assertTrue(res.isSuccess(), res.getMessage());
            assertNull(PolygonResultValidator.validate(prob, res));
            assertFalse(seenUtils.isEmpty(), "开启 streamIncumbents 监听时应收到至少一条实时 incumbent 回调");
            for (var p : res.getPlacements()) {
                assertTrue(p.x() >= 10.0 - 1e-3);
                assertTrue(p.x() + p.shape().width() <= 990.0 + 1e-3);
                assertTrue(p.y() >= 5.0 - 1e-3);
                assertTrue(p.y() + p.shape().height() <= 995.0 + 1e-3);
            }
        }
    }

    @Test
    void idleSlotExceedingTtlIsEvictedAndDestroyed() throws Exception {
        Path guillotineExe = resolveExe("cutkernel_guillotine", "cutkernel_guillotine.exe");
        Assumptions.assumeTrue(Files.isRegularFile(guillotineExe) && Files.isExecutable(guillotineExe),
                "跳过空闲 TTL 回收测试：缺少 cutkernel_guillotine");

        long shortTtlNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(120L);
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool(
                com.example.cutdemotwo.algorithm.api.SolverTelemetryRecorder.NOOP, 4_000L, shortTtlNanos)) {
            CutKernelGuillotineEngine engine = new CutKernelGuillotineEngine(
                    new com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService(),
                    new com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService(),
                    pool
            );
            ReflectionTestUtils.setField(engine, "solverPath", guillotineExe.toString());

            NestingProblem prob = sampleGuillotineProblem();
            EngineResult r1 = engine.solve(prob);
            assertTrue(r1.isSuccess(), r1.getMessage());
            long firstPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.GUILLOTINE);
            assertTrue(firstPid > 0L);
            assertEquals(1, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));

            Thread.sleep(200L);
            assertEquals(0, pool.idleSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE),
                    "超过 idleTtlNanos 的空闲槽位查询 idleSlotCount 时也应一致触发回收");
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE),
                    "超过 idleTtlNanos 的空闲槽位应被自动回收销毁");
            assertFalse(ProcessHandle.of(firstPid).map(ProcessHandle::isAlive).orElse(false),
                    "被 TTL 回收的旧常驻子进程必须彻底退出");

            EngineResult r2 = engine.solve(prob);
            assertTrue(r2.isSuccess(), r2.getMessage());
            long secondPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.GUILLOTINE);
            assertNotEquals(firstPid, secondPid, "回收后再次求解应重建新子进程");
            assertEquals(2L, pool.createdCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        }
    }

    @Test
    void idleSlotCountEvictsExpiredMockSlotConsistentlyWithLiveSlotCount() throws Exception {
        String winScript = """
                @echo off
                :loop
                set "req="
                set /p req=
                if not defined req exit /b 0
                echo {"schemaVersion":"1","status":"FEASIBLE","elapsedMs":1,"pieces":[],"cuts":[],"remnants":[]}
                goto loop
                """;
        String posixScript = """
                #!/bin/sh
                while IFS= read -r req; do
                  [ -n "$req" ] || exit 0
                  printf '{"schemaVersion":"1","status":"FEASIBLE","elapsedMs":1,"pieces":[],"cuts":[],"remnants":[]}\\n'
                done
                """;
        Path script = createExecutableScript("mock-ttl-daemon", winScript, posixScript);

        long shortTtlNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(120L);
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool(
                com.example.cutdemotwo.algorithm.api.SolverTelemetryRecorder.NOOP, 4_000L, shortTtlNanos)) {
            String resp = pool.execute(new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE,
                    script.toString(),
                    128,
                    1,
                    2_000L,
                    "{\"cmd\":\"PING\"}",
                    1_000L,
                    500L,
                    false
            ), null);
            assertEquals("FEASIBLE", JSON.readTree(resp).path("status").asText());
            long firstPid = pool.lastSlotPid(CutKernelDaemonPool.KernelKind.GUILLOTINE);
            assertEquals(1, pool.idleSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));

            Thread.sleep(200L);
            assertEquals(0, pool.idleSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
            assertFalse(ProcessHandle.of(firstPid).map(ProcessHandle::isAlive).orElse(false));
        }
    }
}
