package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link SlittingWorkerProcessPool} / {@link LinearSlittingSolverEngine} {@code SOLVE_INLINE} 边界（8 MiB 回退、零残留临时文件）
 * 与 {@link HighsProcessBridge} {@code INLINE} / {@code batch_lp} 边界（空批、单条、奇异、无界、零行、超时、>8 MiB 文件回退）回归测试。
 */
class InlineIpcAndBatchLpBoundaryTests {

    @TempDir
    Path tempDir;

    /** 最小模拟常驻 Worker：覆盖 READY、SOLVE_INLINE（含 >8 MiB 与 TOO_LARGE）、SOLVE 与 QUIT 协议。 */
    public static final class EchoProbeWorker {
        public static void main(String[] args) throws Exception {
            PrintStream out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
            out.println("READY");
            out.flush();
            var decoder = Base64.getDecoder();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    if ("QUIT".equals(line)) {
                        break;
                    }
                    if (line.startsWith("SOLVE_INLINE ")) {
                        int sp = line.indexOf(' ', "SOLVE_INLINE ".length());
                        String payload = line.substring(sp + 1);
                        if (payload.contains("\"forceTooLarge\":true")) {
                            out.println("{\"status\":\"TOO_LARGE\"}");
                        } else {
                            out.println("{\"status\":\"OK\",\"length\":" + payload.length() + "}");
                        }
                        out.flush();
                    } else if (line.startsWith("SOLVE ")) {
                        String[] parts = line.split(" ");
                        Path inPath = Path.of(new String(decoder.decode(parts[1]), StandardCharsets.UTF_8));
                        Path outPath = Path.of(new String(decoder.decode(parts[2]), StandardCharsets.UTF_8));
                        String payload = Files.readString(inPath, StandardCharsets.UTF_8);
                        Files.writeString(outPath, "{\"status\":\"OK\",\"length\":" + payload.length() + "}", StandardCharsets.UTF_8);
                        out.println("OK");
                        out.flush();
                    } else {
                        out.println("ERROR");
                        out.flush();
                    }
                }
            }
        }
    }

    @Test
    void linearSlittingInlineModeMatchesInProcessAndCreatesZeroTempDirs() throws Exception {
        SlittingProblem problem = new SlittingProblem(
                "1", "mm", 1360, 20, 20, 1200, 1320, 10, 0, "FAST",
                List.of(
                        new SlittingProblem.Order("O1", 430, 6_000_000L, 6, "素色"),
                        new SlittingProblem.Order("O2", 440, 6_000_000L, 6, "素色")
                ),
                15
        );
        byte[] encodedProblem = SlittingInternalJson.writeProblem(problem);
        assertTrue(encodedProblem.length <= SlittingWorkerProcessPool.INLINE_IPC_LIMIT_BYTES);

        SlittingResult inProcess = SlittingSolverFacade.solveInProcess(problem).result();
        Set<String> beforeDirs = listTempDirsWithPrefix("cutdemo-slitting-");

        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            var detailed = engine.solveWithDiagnostics(problem);
            SlittingResult inlineResult = detailed.result();
            assertEquals(inProcess.status(), inlineResult.status());
            assertEquals(inProcess.patterns(), inlineResult.patterns());
            assertEquals(inProcess.fulfillment(), inlineResult.fulfillment());
            assertEquals(inProcess.pieceAreaMm2(), inlineResult.pieceAreaMm2());
            assertEquals(inProcess.motherAreaMm2(), inlineResult.motherAreaMm2());
            assertEquals(inProcess.totalOverproduced(), inlineResult.totalOverproduced());
            assertNotNull(detailed.diagnostics());
        }

        Set<String> afterDirs = listTempDirsWithPrefix("cutdemo-slitting-");
        assertEquals(beforeDirs, afterDirs, "SOLVE_INLINE 模式下不得遗留 cutdemo-slitting-* 临时目录");
    }

    @Test
    void slittingWorkerPoolHandlesTooLargeAndOver8MiBFallbackWithIdenticalSemantics() throws Exception {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String launcher = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String javaExe = Path.of(System.getProperty("java.home"), "bin", launcher).toString();

        try (SlittingWorkerProcessPool pool = new SlittingWorkerProcessPool(
                1, 60L, 1,
                parentPid -> List.of(javaExe, "-cp", cp, EchoProbeWorker.class.getName()),
                () -> true)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);

            // 1. 常规内联请求
            String okResp = pool.executeInlineOnWarmWorker("{\"hello\":\"world\"}", deadline);
            assertEquals("{\"status\":\"OK\",\"length\":17}", okResp);
            assertEquals(1, pool.idleWorkerCount());

            // 2. TOO_LARGE 响应保留温热 Worker 并透明转文件模式 SOLVE
            String tooLargeResp = pool.executeInlineOnWarmWorker("{\"forceTooLarge\":true}", deadline);
            assertEquals("{\"status\":\"TOO_LARGE\"}", tooLargeResp);
            assertEquals(1, pool.idleWorkerCount(), "TOO_LARGE 不得销毁温热 Worker");

            // 3. > 8 MiB 载荷走文件模式 SOLVE 与内联等价，且清理后零临时文件残留
            String bigJson = "{\"pad\":\"" + "x".repeat(SlittingWorkerProcessPool.INLINE_IPC_LIMIT_BYTES + 128) + "\"}";
            assertTrue(bigJson.getBytes(StandardCharsets.UTF_8).length > SlittingWorkerProcessPool.INLINE_IPC_LIMIT_BYTES);

            Path runDir = Files.createTempDirectory(tempDir, "fallback-run-");
            Path inFile = runDir.resolve("input.json");
            Path outFile = runDir.resolve("output.json");
            Files.writeString(inFile, bigJson, StandardCharsets.UTF_8);
            String fileStatus = pool.executeOnWarmWorker(inFile, outFile, deadline);
            assertEquals("OK", fileStatus);
            String fileResp = Files.readString(outFile, StandardCharsets.UTF_8);
            assertEquals("{\"status\":\"OK\",\"length\":" + bigJson.length() + "}", fileResp);

            // 对比 >8 MiB 直接内联通道（EchoProbeWorker 支持任意单行长度）与文件模式语义完全一致
            String bigInlineResp = pool.executeInlineOnWarmWorker(bigJson, deadline);
            assertEquals(fileResp, bigInlineResp);
        }
    }

    @Test
    void highsBatchLpEdgeCasesAndOver8MiBFallbackSemantics() throws Exception {
        Set<String> beforeBatchDirs = listTempDirsWithPrefix("cutdemo-highs-batch-");
        Set<String> beforeWarmDirs = listTempDirsWithPrefix("cutdemo-highs-warm-");

        try (HighsProcessBridge bridge = new HighsProcessBridge(
                null, null, true, HighsProcessBridge.BackendMode.SCIPY, Path.of(""))) {
            if (!bridge.isAvailable()) {
                return;
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);

            // 1. 空批返回空列表
            assertTrue(bridge.solveLpBatch(List.of(), deadline).isEmpty());

            // 2. 单条批与 solveGeneric 语义一致
            var single = new HighsProcessBridge.GenericSolveRequest(
                    false, 2, 1,
                    new double[]{2.0, 3.0},
                    new double[]{0.0, 0.0},
                    new double[]{10.0, 10.0},
                    new boolean[]{false, false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                    new double[]{4.0},
                    new int[]{0, 1, 2},
                    new int[]{0, 0},
                    new double[]{1.0, 1.0},
                    0, 2.0
            );
            var singleBatch = bridge.solveLpBatch(List.of(single), deadline);
            var singleDirect = bridge.solveGeneric(single, deadline);
            assertEquals(1, singleBatch.size());
            assertEquals(singleDirect.status(), singleBatch.get(0).status());
            assertEquals(singleDirect.objective(), singleBatch.get(0).objective(), 1e-6);

            // 3. 奇异/线性相关约束（相容：x0+x1=4 与 2x0+2x1=8）与矛盾奇异（2x0+2x1=9 -> INFEASIBLE）
            var singularConsistent = new HighsProcessBridge.GenericSolveRequest(
                    false, 2, 2,
                    new double[]{1.0, 3.0},
                    new double[]{0.0, 0.0},
                    new double[]{10.0, 10.0},
                    new boolean[]{false, false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.EQ, HighsProcessBridge.MpsSense.EQ},
                    new double[]{4.0, 8.0},
                    new int[]{0, 2, 4},
                    new int[]{0, 1, 0, 1},
                    new double[]{1.0, 2.0, 1.0, 2.0},
                    0, 2.0
            );
            var singularInconsistent = new HighsProcessBridge.GenericSolveRequest(
                    false, 2, 2,
                    new double[]{1.0, 3.0},
                    new double[]{0.0, 0.0},
                    new double[]{10.0, 10.0},
                    new boolean[]{false, false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.EQ, HighsProcessBridge.MpsSense.EQ},
                    new double[]{4.0, 9.0},
                    new int[]{0, 2, 4},
                    new int[]{0, 1, 0, 1},
                    new double[]{1.0, 2.0, 1.0, 2.0},
                    0, 2.0
            );
            var singularRes = bridge.solveLpBatch(List.of(singularConsistent, singularConsistent), deadline);
            assertEquals(2, singularRes.size());
            assertTrue(singularRes.get(0).optimal());
            assertEquals(4.0, singularRes.get(0).objective(), 1e-6);

            var infeasibleRes = bridge.solveLpBatch(List.of(singularInconsistent, singularInconsistent), deadline);
            assertFalse(infeasibleRes.get(0).optimal());
            assertFalse(infeasibleRes.get(0).feasible());
            assertEquals("INFEASIBLE", infeasibleRes.get(0).status());

            // 4. 零行约束边界（有界箱约束最优 vs 无界 LP）
            var zeroRowBounded = new HighsProcessBridge.GenericSolveRequest(
                    false, 1, 0,
                    new double[]{-2.0},
                    new double[]{0.0},
                    new double[]{5.0},
                    new boolean[]{false},
                    new HighsProcessBridge.MpsSense[0],
                    new double[0],
                    new int[]{0, 0},
                    new int[0],
                    new double[0],
                    0, 2.0
            );
            var zeroRowUnbounded = new HighsProcessBridge.GenericSolveRequest(
                    false, 1, 0,
                    new double[]{-2.0},
                    new double[]{0.0},
                    new double[]{Double.POSITIVE_INFINITY},
                    new boolean[]{false},
                    new HighsProcessBridge.MpsSense[0],
                    new double[0],
                    new int[]{0, 0},
                    new int[0],
                    new double[0],
                    0, 2.0
            );
            var zeroRowBoundedBatch = bridge.solveLpBatch(List.of(zeroRowBounded, zeroRowBounded), deadline);
            assertTrue(zeroRowBoundedBatch.get(0).optimal());
            assertEquals(-10.0, zeroRowBoundedBatch.get(0).objective(), 1e-6);
            assertEquals(5.0, zeroRowBoundedBatch.get(0).values()[0], 1e-6);

            var unboundedBatch = bridge.solveLpBatch(List.of(zeroRowUnbounded, zeroRowUnbounded), deadline);
            assertFalse(unboundedBatch.get(0).optimal());
            assertFalse(unboundedBatch.get(0).feasible());

            // 5. > 8 MiB batch_lp 载荷强制触发临时文件回退，验证与 INLINE 语义一致且零临时目录残留
            int bigVars = 4000;
            int bigItems = 450;
            double[] lb = new double[bigVars];
            double[] ub = new double[bigVars];
            Arrays.fill(ub, 1.0);
            int[] colPtr = new int[bigVars + 1];
            int[] rowIdx = new int[bigVars];
            double[] rowVal = new double[bigVars];
            for (int j = 0; j < bigVars; j++) {
                colPtr[j] = j;
                rowIdx[j] = 0;
                rowVal[j] = 1.0;
            }
            colPtr[bigVars] = bigVars;

            double[] objFirst = new double[bigVars];
            Arrays.fill(objFirst, 1.25);
            objFirst[0] = -10.5;
            double[] objLast = new double[bigVars];
            Arrays.fill(objLast, 1.25);
            objLast[bigVars - 1] = -25.5;

            var bigTemplate = new HighsProcessBridge.GenericSolveRequest(
                    false, bigVars, 1, objFirst, lb, ub, new boolean[bigVars],
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.LE},
                    new double[]{1.0}, colPtr, rowIdx, rowVal, 0, 5.0
            );
            List<HighsProcessBridge.GenericSolveRequest> bigBatchReqs = new ArrayList<>(bigItems);
            for (int k = 0; k < bigItems; k++) {
                double[] objK = (k == bigItems - 1) ? objLast : objFirst;
                bigBatchReqs.add(new HighsProcessBridge.GenericSolveRequest(
                        false, bigVars, 1, objK, lb, ub, new boolean[bigVars],
                        new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.LE},
                        new double[]{1.0}, colPtr, rowIdx, rowVal, 0, 5.0
                ));
            }
            byte[] batchJson = SlittingInternalJson.writeGenericHighsBatchLpRequest(bigTemplate, bigBatchReqs, 10.0);
            assertTrue(batchJson.length > HighsProcessBridge.INLINE_IPC_LIMIT_BYTES,
                    "测试载荷必须超过 8 MiB 以强制触发临时文件回退，实际=" + batchJson.length);

            List<HighsProcessBridge.NativeSolution> inlinePair = bridge.solveLpBatch(
                    List.of(bigBatchReqs.get(0), bigBatchReqs.get(bigItems - 1)),
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(15));
            List<HighsProcessBridge.NativeSolution> fallbackAll = bridge.solveLpBatch(
                    bigBatchReqs, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));

            assertEquals(bigItems, fallbackAll.size());
            assertTrue(fallbackAll.get(0).optimal());
            assertEquals(inlinePair.get(0).objective(), fallbackAll.get(0).objective(), 1e-6);
            assertArrayEquals(inlinePair.get(0).values(), fallbackAll.get(0).values(), 1e-6);
            assertTrue(fallbackAll.get(bigItems - 1).optimal());
            assertEquals(inlinePair.get(1).objective(), fallbackAll.get(bigItems - 1).objective(), 1e-6);
            assertArrayEquals(inlinePair.get(1).values(), fallbackAll.get(bigItems - 1).values(), 1e-6);

            // 6. 极短截止时间超时边界：batch_lp 不得挂起或遗留临时目录
            long tightDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(60);
            List<HighsProcessBridge.GenericSolveRequest> timeoutReqs = bigBatchReqs.subList(0, 80);
            try {
                List<HighsProcessBridge.NativeSolution> timedRes = bridge.solveLpBatch(timeoutReqs, tightDeadline);
                assertEquals(80, timedRes.size());
            } catch (ComputationTimeout | IllegalStateException expectedTimeoutOrPipeClose) {
                // 超时强杀同样合法
            }
        }

        assertEquals(beforeBatchDirs, listTempDirsWithPrefix("cutdemo-highs-batch-"),
                "batch_lp 执行与超时后不得遗留 cutdemo-highs-batch-* 临时目录");
        assertEquals(beforeWarmDirs, listTempDirsWithPrefix("cutdemo-highs-warm-"),
                "HighsProcessBridge.close() 后不得遗留 cutdemo-highs-warm-* 临时目录");
    }

    private static Set<String> listTempDirsWithPrefix(String prefix) throws Exception {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        if (!Files.isDirectory(tmp)) {
            return Set.of();
        }
        Set<String> names = new HashSet<>();
        try (Stream<Path> stream = Files.list(tmp)) {
            stream.filter(p -> p.getFileName().toString().startsWith(prefix))
                    .forEach(p -> names.add(p.getFileName().toString()));
        }
        return names;
    }
}
