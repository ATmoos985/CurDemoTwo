package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 二维非通切正交矩形内核 {@code cutkernel-orthogonal} 与 {@code javaorthogonal} 端到端测试。
 */
class CutKernelOrthogonalEngineTests {

    private static SolverFactory buildFactory() {
        CutKernelDaemonPool pool = new CutKernelDaemonPool();
        ToolpathOptimizerService toolpath = new ToolpathOptimizerService();
        CutBoundaryCompletionService boundary = new CutBoundaryCompletionService();
        return new SolverFactory(List.of(
                new CutKernelGuillotineEngine(toolpath, boundary, pool),
                new CutKernelOrthogonalEngine(toolpath, pool),
                new JavaOrthogonalSolverEngine(toolpath)
        ), true);
    }

    private static double utilizationPct(NestingResult res) {
        return res.metrics().processingAreaMm2() > 0.0
                ? (res.metrics().pieceAreaMm2() / res.metrics().processingAreaMm2() * 100.0)
                : 0.0;
    }

    @Test
    void pinwheelNonGuillotineReaches100PctAndBeatsGuillotine() {
        SolverFactory factory = buildFactory();
        NestingProblem.Material mat = new NestingProblem.Material(
                "PINWHEEL-100", NestingProblem.Shape.rectangle(100.0, 100.0), List.of(), false, null);
        List<NestingProblem.Part> parts = List.of(
                new NestingProblem.Part(1, "Wing-60x40", NestingProblem.Shape.rectangle(60.0, 40.0), 4, true, false, null),
                new NestingProblem.Part(2, "Core-20x20", NestingProblem.Shape.rectangle(20.0, 20.0), 1, false, false, null)
        );
        NestingProblem orthoProblem = new NestingProblem(
                "1", "mm", mat, parts,
                new NestingProblem.Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA", 0),
                "cutkernel-orthogonal", 2, null);
        NestingProblem guilProblem = new NestingProblem(
                "1", "mm", mat, parts,
                new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA", 0),
                "cutkernel-guillotine", 2, null);

        NestingResult orthoRes = factory.solve(orthoProblem);
        NestingResult guilRes = factory.solve(guilProblem);

        assertTrue(orthoRes.feasible(), "非通切正交结果必须通过矩形几何校验: " + orthoRes.message());
        assertEquals("cutkernel-orthogonal", orthoRes.engine());
        assertEquals(5, orthoRes.placements().size(), "风车算例应排满全部 5 件");
        double orthoUtil = utilizationPct(orthoRes);
        double guilUtil = utilizationPct(guilRes);
        assertTrue(orthoUtil >= 99.9, "风车算例正交利用率应达到 100%，实际=" + orthoUtil);
        assertTrue(orthoUtil > guilUtil + 15.0,
                "非通切正交利用率应显著高于直刀通切: ortho=" + orthoUtil + "% vs guil=" + guilUtil + "%");
    }

    @Test
    void defectsKerfPieceGapAndTrimPassRectangularValidator() {
        SolverFactory factory = buildFactory();
        NestingProblem.Material mat = new NestingProblem.Material(
                "SHEET-2400",
                NestingProblem.Shape.rectangle(2400.0, 1200.0),
                List.of(new NestingProblem.Exclusion(1, 600.0, 300.0, NestingProblem.Shape.rectangle(150.0, 150.0), 0.0)),
                false,
                null
        );
        List<NestingProblem.Part> parts = List.of(
                new NestingProblem.Part(1, "Panel-A", NestingProblem.Shape.rectangle(500.0, 350.0), 4, true, false, null),
                new NestingProblem.Part(2, "Panel-B", NestingProblem.Shape.rectangle(400.0, 250.0), 6, true, false, null)
        );
        NestingProblem problem = new NestingProblem(
                "1", "mm", mat, parts,
                new NestingProblem.Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 200, 200, 3.0, "MAXIMIZE_PIECE_AREA", 5.0),
                "auto", 2, ConstraintPack.sheetMetal());

        NestingResult res = factory.solve(problem);
        assertTrue(res.feasible(), "带疵点/刀缝/间距/修边的正交排料必须通过校验: " + res.message());
        assertEquals("cutkernel-orthogonal", res.engine());
        assertTrue(res.placements().size() >= 8);
        assertFalse(res.cuts().isEmpty());
    }

    @Test
    void multiBinOrthogonalRoutesAndConservesQuantity() {
        SolverFactory factory = buildFactory();
        MultiBinProblem mb = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_REMNANT_FIRST,
                List.of(
                        new MultiBinProblem.BinInput("REM-1000", 1000.0, 1000.0, 1, 30.0, true, 10, false, List.of(), null),
                        new MultiBinProblem.BinInput("STD-2000", 2000.0, 1200.0, 3, 100.0, false, 0, false, List.of(), null)
                ),
                List.of(
                        new NestingProblem.Part(1, "Wing", NestingProblem.Shape.rectangle(600.0, 400.0), 4, true, false, null),
                        new NestingProblem.Part(2, "Core", NestingProblem.Shape.rectangle(200.0, 200.0), 1, false, false, null),
                        new NestingProblem.Part(3, "Side", NestingProblem.Shape.rectangle(500.0, 400.0), 4, true, false, null)
                ),
                new NestingProblem.Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA", 0),
                "auto", 3, null);

        Optional<MultiBinResult> opt = factory.solveMultiBin(mb);
        assertTrue(opt.isPresent(), "ORTHOGONAL 多板求解应返回结果");
        MultiBinResult res = opt.get();
        assertTrue(res.feasible(), "ORTHOGONAL 多板求解应可行: " + res.message());
        assertEquals("cutkernel-orthogonal", res.engine());
        assertEquals(9, res.totalPlaced());
        assertTrue(res.binsUsed() <= 2);
    }

    @Test
    void javaOrthogonalFallbackProducesValidResult() {
        SolverFactory factory = new SolverFactory(List.of(new JavaOrthogonalSolverEngine()), true);
        NestingProblem problem = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M1", NestingProblem.Shape.rectangle(1000.0, 800.0), List.of(), false, null),
                List.of(new NestingProblem.Part(1, "P1", NestingProblem.Shape.rectangle(300.0, 200.0), 6, true, false, null)),
                new NestingProblem.Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 0, 0, 2.0, "MAXIMIZE_PIECE_AREA", 4.0),
                "auto", 2, null);

        NestingResult res = factory.solve(problem);
        assertTrue(res.feasible(), res.message());
        assertEquals("javaorthogonal", res.engine());
        assertEquals(6, res.placements().size());
    }

    @Test
    void nativeTimeLimitMsReservesAdequateExitMargin() {
        int[] budgets = {1, 2, 3, 5, 8};
        for (int sec : budgets) {
            long gMs = CutKernelGuillotineEngine.nativeTimeLimitMs(sec);
            long iMs = CutKernelIrregularEngine.nativeTimeLimitMs(sec);
            assertEquals(gMs, iMs, "直刀与异形原生缓冲口径应保持一致");
            long margin = sec * 1000L - gMs;
            assertTrue(margin >= 350L, "总时限 " + sec + "s 至少应预留 350ms 退出缓冲，实际=" + margin);
            if (sec >= 3) {
                assertTrue(margin >= 550L, "总时限 " + sec + "s 至少应预留 550ms 退出缓冲，实际=" + margin);
            }
        }
    }

    @Test
    void scaleAwareNativeTimeLimitReservesPostProcessingMargin() {
        assertTrue(CutKernelGuillotineEngine.nativeTimeLimitMs(2, 10_000) <= 1050L,
                "10,000 件 2s 任务应为后处理预留足够时间");
        assertTrue(CutKernelGuillotineEngine.nativeTimeLimitMs(5, 2_000) <= 4250L,
                "2,000 件 5s 任务应扣减规模后处理缓冲");
        assertEquals(CutKernelGuillotineEngine.nativeTimeLimitMs(2),
                CutKernelGuillotineEngine.nativeTimeLimitMs(2, 100),
                "小批量任务不应触发大规模额外扣减");
    }

    @Test
    void daemonPoolDynamicBudgetSubtractsWaitTime() throws Exception {
        Path exe = Path.of("data/solver/cutkernel_guillotine.exe").toAbsolutePath();
        Assumptions.assumeTrue(Files.isRegularFile(exe), "cutkernel_guillotine.exe 不可用时跳过");
        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M1", NestingProblem.Shape.rectangle(1000.0, 800.0), List.of(), false, null),
                List.of(new NestingProblem.Part(1, "P1", NestingProblem.Shape.rectangle(300.0, 200.0), 4, true, false, null)),
                new NestingProblem.Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA", 0),
                "cutkernel-orthogonal", 2, null);
        long initialBudgetMs = 1500L;
        AtomicLong observedBudgetMs = new AtomicLong(-1L);
        try (CutKernelDaemonPool pool = new CutKernelDaemonPool()) {
            CutKernelDaemonPool.DaemonRequest req = new CutKernelDaemonPool.DaemonRequest(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE,
                    exe.toString(),
                    1024,
                    2,
                    2000L,
                    CutKernelOrthogonalEngine.buildProtocolJson(prob, prob.parts(), 1, initialBudgetMs),
                    initialBudgetMs,
                    false
            );
            String resp = pool.execute(req, budgetMs -> {
                observedBudgetMs.set(budgetMs);
                return CutKernelOrthogonalEngine.buildProtocolJson(prob, prob.parts(), 1, budgetMs);
            }, null);
            assertNotNull(resp);
            assertTrue(observedBudgetMs.get() >= 150L && observedBudgetMs.get() <= initialBudgetMs,
                    "动态预算应位于 [150, initialBudgetMs] 之间，实际=" + observedBudgetMs.get());
        }
    }
}
