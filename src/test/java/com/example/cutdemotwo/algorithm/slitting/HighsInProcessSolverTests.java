package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link HighsInProcessSolver} 进程内 GLOP/CLP LP（单次 LP、同构批量 LP 热启与边界条件）及
 * {@link HighsProcessBridge} {@code AUTO} 模式纯 LP 零 Python 子进程加速单元测试（零 Spring 依赖）。
 */
class HighsInProcessSolverTests {

    @Test
    void inProcessLpAndBatchMatchExactOptimaAndRejectMip() {
        assertTrue(HighsInProcessSolver.isAvailable(), "OR-Tools 内置进程内 GLOP 求解器应可用");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);

        // 1. 单次 LP
        var lpReq = new HighsProcessBridge.GenericSolveRequest(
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
        assertTrue(HighsInProcessSolver.canHandleGeneric(lpReq));
        var lpSol = HighsInProcessSolver.solveLp(lpReq, deadline);
        assertTrue(lpSol.optimal());
        assertEquals("OPTIMAL", lpSol.status());
        assertEquals(8.0, lpSol.objective(), 1e-6);
        assertEquals(4.0, lpSol.values()[0], 1e-6);
        assertEquals(0.0, lpSol.values()[1], 1e-6);

        // 2. 批量同构 LP（原地更新目标系数与变量边界热启复用）
        var lpReq2 = new HighsProcessBridge.GenericSolveRequest(
                false, 2, 1,
                new double[]{5.0, 1.0},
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
        var lpReq3 = new HighsProcessBridge.GenericSolveRequest(
                false, 2, 1,
                new double[]{5.0, 1.0},
                new double[]{2.0, 0.0},
                new double[]{10.0, 10.0},
                new boolean[]{false, false},
                new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                new double[]{4.0},
                new int[]{0, 1, 2},
                new int[]{0, 0},
                new double[]{1.0, 1.0},
                0, 2.0
        );
        var batch = HighsInProcessSolver.solveLpBatch(List.of(lpReq, lpReq2, lpReq3), deadline);
        assertEquals(3, batch.size());
        assertTrue(batch.get(0).optimal());
        assertEquals(8.0, batch.get(0).objective(), 1e-6);
        assertTrue(batch.get(1).optimal());
        assertEquals(4.0, batch.get(1).objective(), 1e-6);
        assertEquals(0.0, batch.get(1).values()[0], 1e-6);
        assertEquals(4.0, batch.get(1).values()[1], 1e-6);
        assertTrue(batch.get(2).optimal());
        assertEquals(12.0, batch.get(2).objective(), 1e-6);
        assertEquals(2.0, batch.get(2).values()[0], 1e-6);
        assertEquals(2.0, batch.get(2).values()[1], 1e-6);

        // 3. 奇异不可行 LP
        var infeasible = new HighsProcessBridge.GenericSolveRequest(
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
        var infSol = HighsInProcessSolver.solveLp(infeasible, deadline);
        assertFalse(infSol.optimal());
        assertFalse(infSol.feasible());
        assertEquals("INFEASIBLE", infSol.status());

        // 4. 零行约束（有界最优 vs 无界）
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
        var zbSol = HighsInProcessSolver.solveLp(zeroRowBounded, deadline);
        assertTrue(zbSol.optimal());
        assertEquals(-10.0, zbSol.objective(), 1e-6);
        assertEquals(5.0, zbSol.values()[0], 1e-6);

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
        var zuSol = HighsInProcessSolver.solveLp(zeroRowUnbounded, deadline);
        assertFalse(zuSol.optimal());
        assertFalse(zuSol.feasible());

        // 5. 所有 MIP 均严格保留给真实 HiGHS（不走进程内 LP 通道）
        var unboundedMip = new HighsProcessBridge.GenericSolveRequest(
                true, 2, 1,
                new double[]{1.0, 1.0},
                new double[]{0.0, 0.0},
                new double[]{10.0, 10.0},
                new boolean[]{true, true},
                new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.EQ},
                new double[]{5.0},
                new int[]{0, 1, 2},
                new int[]{0, 0},
                new double[]{1.0, 2.0},
                0, 2.0
        );
        assertFalse(HighsInProcessSolver.canHandleGeneric(unboundedMip));

        var nodeLimitedMip = new HighsProcessBridge.GenericSolveRequest(
                true, 2, 1,
                new double[]{1.0, 1.0},
                new double[]{0.0, 0.0},
                new double[]{10.0, 10.0},
                new boolean[]{true, true},
                new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.EQ},
                new double[]{5.0},
                new int[]{0, 1, 2},
                new int[]{0, 0},
                new double[]{1.0, 2.0},
                50, 2.0
        );
        assertFalse(HighsInProcessSolver.canHandleGeneric(nodeLimitedMip));
    }

    @Test
    void autoModeRoutesPureLpAndBatchLpInProcessWithoutSpawningPython(@TempDir Path tempDir) {
        try (HighsProcessBridge defaultBridge = new HighsProcessBridge()) {
            assertFalse(defaultBridge.isInProcessLpEnabled(), "默认主求解桥接器应保持原生 HiGHS 语义不启用 GLOP 旁路");
        }
        try (HighsProcessBridge probeBridge = HighsProcessBridge.forRangeProbe()) {
            assertTrue(probeBridge.isInProcessLpEnabled(), "幅宽探测桥接器应启用进程内 LP 极速通道");
        }

        // 传入不存在的假 Python 命令且统计探测次数：开启进程内 LP 时绝不应触发 Python 探测或拉起子进程
        AtomicInteger pythonProbes = new AtomicInteger(0);
        try (HighsProcessBridge bridge = new HighsProcessBridge(
                null, "definitely-not-a-python-cmd-12345", true, HighsProcessBridge.BackendMode.AUTO, tempDir,
                TimeUnit.SECONDS.toNanos(60),
                cmd -> {
                    pythonProbes.incrementAndGet();
                    return true;
                },
                true
        )) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            var req1 = new HighsProcessBridge.GenericSolveRequest(
                    false, 1, 1,
                    new double[]{1.0},
                    new double[]{0.0},
                    new double[]{10.0},
                    new boolean[]{false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                    new double[]{3.0},
                    new int[]{0, 1},
                    new int[]{0},
                    new double[]{1.0},
                    0, 2.0
            );
            var req2 = new HighsProcessBridge.GenericSolveRequest(
                    false, 1, 1,
                    new double[]{2.0},
                    new double[]{0.0},
                    new double[]{10.0},
                    new boolean[]{false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                    new double[]{3.0},
                    new int[]{0, 1},
                    new int[]{0},
                    new double[]{1.0},
                    0, 2.0
            );

            var sol = bridge.solveGeneric(req1, deadline);
            assertTrue(sol.optimal());
            assertEquals(3.0, sol.objective(), 1e-6);

            var batch = bridge.solveLpBatch(List.of(req1, req2), deadline);
            assertEquals(2, batch.size());
            assertEquals(3.0, batch.get(0).objective(), 1e-6);
            assertEquals(6.0, batch.get(1).objective(), 1e-6);
            assertEquals(0, pythonProbes.get(), "幅宽探测进程内 LP 通道绝不应触发 Python 探测");
        }

        try (SlittingWidthRangeProber prober = new SlittingWidthRangeProber()) {
            assertDoesNotThrow(prober::warmUp);
        }
    }

    @Test
    void timeoutAndCancellationShortCircuitWithoutTriggeringPythonProbe(@TempDir Path tempDir) {
        AtomicInteger pythonProbes = new AtomicInteger(0);
        try (HighsProcessBridge bridge = new HighsProcessBridge(
                null, "definitely-not-a-python-cmd-12345", true, HighsProcessBridge.BackendMode.AUTO, tempDir,
                TimeUnit.SECONDS.toNanos(60),
                cmd -> {
                    pythonProbes.incrementAndGet();
                    return false;
                },
                true
        )) {
            var req1 = new HighsProcessBridge.GenericSolveRequest(
                    false, 1, 1,
                    new double[]{1.0},
                    new double[]{0.0},
                    new double[]{10.0},
                    new boolean[]{false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                    new double[]{3.0},
                    new int[]{0, 1},
                    new int[]{0},
                    new double[]{1.0},
                    0, 2.0
            );
            var req2 = new HighsProcessBridge.GenericSolveRequest(
                    false, 1, 1,
                    new double[]{2.0},
                    new double[]{0.0},
                    new double[]{10.0},
                    new boolean[]{false},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                    new double[]{3.0},
                    new int[]{0, 1},
                    new int[]{0},
                    new double[]{1.0},
                    0, 2.0
            );

            long expiredDeadline = System.nanoTime() - 1_000_000L;
            assertThrows(ComputationTimeout.class, () -> bridge.solveGeneric(req1, expiredDeadline));
            assertThrows(ComputationTimeout.class, () -> bridge.solveLpBatch(List.of(req1, req2), expiredDeadline));

            long validDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try {
                Thread.currentThread().interrupt();
                assertThrows(CancellationException.class, () -> bridge.solveGeneric(req1, validDeadline));
                assertThrows(CancellationException.class, () -> bridge.solveLpBatch(List.of(req1, req2), validDeadline));
            } finally {
                Thread.interrupted();
            }

            assertEquals(0, pythonProbes.get(), "进程内 LP 超时或取消必须立即重抛，绝不应回退触发 Python 探测");
        }
    }

    @Test
    void batchLpHandlesNonIsomorphicConstraintsAccurately() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        var req1 = new HighsProcessBridge.GenericSolveRequest(
                false, 2, 1,
                new double[]{1.0, 2.0},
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
        // 相同维度但 rhs 不同（若未检测同构性将错误沿用 req1 的 rhs=4.0）
        var reqDifferentRhs = new HighsProcessBridge.GenericSolveRequest(
                false, 2, 1,
                new double[]{1.0, 2.0},
                new double[]{0.0, 0.0},
                new double[]{10.0, 10.0},
                new boolean[]{false, false},
                new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                new double[]{7.0},
                new int[]{0, 1, 2},
                new int[]{0, 0},
                new double[]{1.0, 1.0},
                0, 2.0
        );
        // 与模板同构，验证仍可正常复用原模板求解
        var reqSameMatrix = new HighsProcessBridge.GenericSolveRequest(
                false, 2, 1,
                new double[]{3.0, 1.0},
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

        var batch = HighsInProcessSolver.solveLpBatch(List.of(req1, reqDifferentRhs, reqSameMatrix), deadline);
        assertEquals(3, batch.size());
        assertEquals(4.0, batch.get(0).objective(), 1e-6);
        assertEquals(7.0, batch.get(1).objective(), 1e-6);
        assertEquals(4.0, batch.get(2).objective(), 1e-6);
        assertEquals(0.0, batch.get(2).values()[0], 1e-6);
        assertEquals(4.0, batch.get(2).values()[1], 1e-6);
    }
}
