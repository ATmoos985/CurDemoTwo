package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 可配置批量规整（去奇数车/去零碎车）端到端测试套件：
 * 覆盖 T29-85(d5) 双模式实测达标、4 类安全回退场景及默认 OFF 零退化验证。
 */
class SlittingBatchRegularizationTests {

    @Test
    void t2985d5ZeroOverEvenAndEvenHalfspaceMeetStrictQualityTargets() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
        assertTrue(engine.isAvailable(), "本机应具备可用 HiGHS 后端");

        // 0. 默认 OFF 基线（零退化基准）
        SlittingProblem baseProblem = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2985Orders(), 60,
                null, null, null, 5, null, null, null, null, null, null);
        long tBase = System.nanoTime();
        var baseOut = engine.solveWithDiagnostics(baseProblem);
        long baseMs = (System.nanoTime() - tBase) / 1_000_000L;
        SlittingResult baseRes = baseOut.result();
        SlittingValidation.validateResult(baseProblem, baseRes);
        assertNull(baseRes.batchRegularization(), "默认 OFF 时 batchRegularization 必须为 null");
        assertEquals(585, totalCars(baseRes), "默认 OFF 基线必须保持 585 车");
        assertEquals(0, baseRes.totalOverproduced(), "默认 OFF 基线必须 0 超产");

        // 0b. 开启 ZERO_OVER_EVEN 但不传 maxExtraRolls -> 默认 0 涨车，严格死守 585 车最高利用率
        SlittingProblem mode1StrictProblem = baseProblem.withBatchRegularization(
                SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, null, null);
        assertEquals(0, mode1StrictProblem.effectiveMaxExtraRolls(), "批量规整默认 maxExtraRolls 必须为 0");
        long t0b = System.nanoTime();
        SlittingResult res0b = engine.solve(mode1StrictProblem);
        long ms0b = (System.nanoTime() - t0b) / 1_000_000L;
        SlittingValidation.validateResult(mode1StrictProblem, res0b);
        printReport("T29-85(d5) ZERO_STRICT(0)", res0b, ms0b);
        assertNotNull(res0b.batchRegularization());
        assertEquals("ZERO_OVER_EVEN", res0b.batchRegularization().appliedMode());
        assertFalse(res0b.batchRegularization().fallbackTriggered());
        assertEquals(585, totalCars(res0b), "默认 maxExtraRolls=0 必须严格保持 585 车满分利用率");
        assertEquals(0, res0b.totalOverproduced());
        assertEquals(0, countRepEquals(res0b, 1), "严格 0 涨车也必须 0 个 1 车");
        assertEquals(0, countRepEquals(res0b, 3), "严格 0 涨车也必须 0 个 3 车");

        // 1. 模式 1：ZERO_OVER_EVEN（0 超产 GF(2) 奇偶分解 + 偶数半空间）
        SlittingProblem mode1Problem = baseProblem.withBatchRegularization(
                SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, 4, 4);
        long t1 = System.nanoTime();
        var out1 = engine.solveWithDiagnostics(mode1Problem);
        long ms1 = (System.nanoTime() - t1) / 1_000_000L;
        SlittingResult res1 = out1.result();
        SlittingValidation.validateResult(mode1Problem, res1);
        printReport("T29-85(d5) OFF", baseRes, baseMs);
        printReport("T29-85(d5) ZERO_OVER_EVEN", res1, ms1);

        assertNotNull(res1.batchRegularization());
        assertEquals("ZERO_OVER_EVEN", res1.batchRegularization().requestedMode());
        assertEquals("ZERO_OVER_EVEN", res1.batchRegularization().appliedMode());
        assertFalse(res1.batchRegularization().fallbackTriggered(),
                "模式 1 不应回退，reason=" + res1.batchRegularization().fallbackReason());
        assertEquals(0, res1.totalOverproduced(), "模式 1 必须严格 0 超产");
        assertEquals(585, totalCars(res1), "模式 1 在 HS-SPR v4 下必须保持最优 585 车最高利用率");
        assertEquals(0, countRepEquals(res1, 1), "模式 1 必须 0 个 1 车");
        assertEquals(0, countRepEquals(res1, 3), "模式 1 必须 0 个 3 车");
        assertNotNull(res1.sequenceGroupSummary());
        assertEquals(0, res1.sequenceGroupSummary().oneCarGroups(), "模式 1 不得产生 1 车序号组");
        assertTrue(res1.sequenceGroupSummary().totalSequenceGroups() <= 58,
                "模式 1 序号组应 <= 58，实际=" + res1.sequenceGroupSummary().totalSequenceGroups());
        assertTrue(res1.batchRegularization().oddPatternCount() <= 3,
                "模式 1 奇数车应 <= 3 组，实际=" + res1.batchRegularization().oddPatternCount());
        for (SlittingResult.Pattern p : res1.patterns()) {
            if (p.sequenceBlocks() != null && !p.sequenceBlocks().isEmpty()) {
                for (SlittingResult.SequenceBlock blk : p.sequenceBlocks()) {
                    if ((blk.repetitions() & 1) != 0) {
                        assertTrue(blk.repetitions() >= 5,
                                "模式 1 奇数序号块必须为 >=5 车大批量，实际=" + blk.repetitions());
                    }
                }
            } else if ((p.repetitions() & 1) != 0) {
                assertTrue(p.repetitions() >= 5,
                        "模式 1 奇数车必须为 >=5 车大批量，实际=" + p.repetitions());
            }
        }

        // 2. 模式 2：EVEN_HALFSPACE（微超产全偶数半空间）
        SlittingProblem mode2Problem = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 20, "QUALITY",
                SlittingQualityBenchmarkTest.t2985Orders(), 60,
                null, null, null, 5, null, null, null, null, null, null)
                .withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 4);
        long t2 = System.nanoTime();
        var out2 = engine.solveWithDiagnostics(mode2Problem);
        long ms2 = (System.nanoTime() - t2) / 1_000_000L;
        SlittingResult res2 = out2.result();
        SlittingValidation.validateResult(mode2Problem, res2);
        printReport("T29-85(d5) EVEN_HALFSPACE", res2, ms2);

        assertNotNull(res2.batchRegularization());
        assertEquals("EVEN_HALFSPACE", res2.batchRegularization().requestedMode());
        assertEquals("EVEN_HALFSPACE", res2.batchRegularization().appliedMode());
        assertFalse(res2.batchRegularization().fallbackTriggered(),
                "模式 2 不应回退，reason=" + res2.batchRegularization().fallbackReason());
        assertEquals(0, res2.batchRegularization().oddPatternCount(), "模式 2 必须 0 奇数车");
        assertEquals(0, res2.batchRegularization().smallPatternCount(), "模式 2 必须 0 个 1~3 车零碎组");
        assertTrue(res2.batchRegularization().minRepetitionsObserved() >= 4, "模式 2 最小单组车数必须 >= 4");
        assertTrue(totalCars(res2) <= 589, "模式 2 总车数应 <= 589，实际=" + totalCars(res2));
        assertTrue(res2.patterns().size() <= 31, "模式 2 刀组数应 <= 31，实际=" + res2.patterns().size());
        assertTrue(res2.totalOverproduced() <= 20, "模式 2 总超产不得超出上限 20");
        }
    }

    @Test
    void fourSafeFallbackScenariosAlwaysReturnValidFeasibleSolution() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
        assertTrue(engine.isAvailable());

        // 回退 1：小单保护（理论车数 < 2 * minReps）
        SlittingProblem smallOrder = new SlittingProblem(
                "1", "mm", 1200, 10, 10, 1000, 1180, 10, 10, "FAST",
                List.of(
                        new SlittingProblem.Order("S1", 500, 3000L, 3, "素色"),
                        new SlittingProblem.Order("S2", 600, 3000L, 3, "素色")
                ), 15).withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 4);
        SlittingResult smallRes = engine.solve(smallOrder);
        SlittingValidation.validateResult(smallOrder, smallRes);
        assertEquals("FEASIBLE", smallRes.status());
        assertNotNull(smallRes.batchRegularization());
        assertTrue(smallRes.batchRegularization().fallbackTriggered(), "小单必须触发安全回退");
        assertEquals("OFF", smallRes.batchRegularization().appliedMode());
        assertNotNull(smallRes.batchRegularization().fallbackReason());

        // 回退 2：EVEN_HALFSPACE 但 totalOverCap 不足以覆盖最小凑偶超产
        SlittingProblem insufficientOver = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "FAST",
                List.of(
                        new SlittingProblem.Order("O1", 1100, 1_000_000L, 17, "素色"),
                        new SlittingProblem.Order("O2", 1200, 1_000_000L, 19, "素色"),
                        new SlittingProblem.Order("O3", 1000, 1_000_000L, 21, "素色")
                ), 15).withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 4);
        SlittingResult overRes = engine.solve(insufficientOver);
        SlittingValidation.validateResult(insufficientOver, overRes);
        assertEquals("FEASIBLE", overRes.status());
        assertNotNull(overRes.batchRegularization());
        assertTrue(overRes.batchRegularization().fallbackTriggered(), "超产预算不足必须安全回退");
        assertEquals(0, overRes.totalOverproduced(), "回退后须严格遵守 totalOverCap=0");

        // 回退 3：maxExtraRolls=0 导致全偶半空间理论车数超上限 -> 安全回退
        SlittingProblem zeroExtra = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4400, 4400, 10, 10, "FAST",
                List.of(
                        new SlittingProblem.Order("Z1", 1100, 1_000_000L, 35, "素色"),
                        new SlittingProblem.Order("Z2", 2200, 1_000_000L, 1, "素色")
                ), 15).withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 0);
        SlittingResult zeroExtraRes = engine.solve(zeroExtra);
        SlittingValidation.validateResult(zeroExtra, zeroExtraRes);
        assertEquals("FEASIBLE", zeroExtraRes.status());
        assertNotNull(zeroExtraRes.batchRegularization());
        assertTrue(zeroExtraRes.batchRegularization().fallbackTriggered(), "允许额外车数=0 且超限时必须安全回退");

        // 回退 4：含物理刀架硬约束（maxKnives）-> 委托 ConstrainedSlittingSolver 并如实记录回退摘要
        SlittingProblem physical = new SlittingProblem(
                "1", "mm", 2800, 20, 20, 2660, 2760, 10, 10, "FAST",
                List.of(
                        new SlittingProblem.Order("P1", 900, 50_000L, 20, "涂层"),
                        new SlittingProblem.Order("P2", 1200, 50_000L, 16, "涂层")
                ), 15,
                null, null, null, null, null, null, null, null, null, null,
                4, null, null, null, null, null,
                SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, 4, 4);
        SlittingResult physRes = engine.solve(physical);
        SlittingValidation.validateResult(physical, physRes);
        assertEquals("FEASIBLE", physRes.status());
        assertNotNull(physRes.batchRegularization());
        assertTrue(physRes.batchRegularization().fallbackTriggered(), "物理刀架硬约束应安全回退标准约束求解");
        assertEquals("OFF", physRes.batchRegularization().appliedMode());
        }
    }

    @Test
    void orToolsV2T2985d5ZeroOverEvenAndEvenHalfspaceMeetStrictQualityTargets() {
        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            assertTrue(engine.isAvailable(), "本机应具备可用 OR-Tools 引擎");

            // 1. 模式 1：ZERO_OVER_EVEN（0 超产 GF(2) 奇偶分解 + 偶数半空间）
            SlittingProblem baseProblem = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                    SlittingQualityBenchmarkTest.t2985Orders(), 60,
                    null, null, null, 5, null, null, null, null, null, null);
            SlittingProblem mode1Problem = baseProblem.withBatchRegularization(
                    SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, 4, 4);
            long t1 = System.nanoTime();
            var out1 = engine.solveWithDiagnostics(mode1Problem);
            long ms1 = (System.nanoTime() - t1) / 1_000_000L;
            SlittingResult res1 = out1.result();
            SlittingValidation.validateResult(mode1Problem, res1);
            printReport("OR-Tools ZERO_OVER_EVEN", res1, ms1);

            assertNotNull(res1.batchRegularization());
            assertEquals("ZERO_OVER_EVEN", res1.batchRegularization().requestedMode());
            assertEquals("ZERO_OVER_EVEN", res1.batchRegularization().appliedMode());
            assertFalse(res1.batchRegularization().fallbackTriggered(),
                    "OR-Tools 模式 1 不应回退，reason=" + res1.batchRegularization().fallbackReason());
            assertEquals(0, res1.totalOverproduced(), "OR-Tools 模式 1 必须严格 0 超产");
            assertEquals(585, totalCars(res1), "OR-Tools 模式 1 必须严格保持 585 车最优利用率");
            assertEquals(0, countRepEquals(res1, 1), "OR-Tools 模式 1 必须 0 个 1 车");
            assertEquals(0, countRepEquals(res1, 3), "OR-Tools 模式 1 必须 0 个 3 车");
            assertNotNull(res1.sequenceGroupSummary());
            assertEquals(0, res1.sequenceGroupSummary().oneCarGroups(), "OR-Tools 模式 1 不得产生 1 车序号组");
            assertTrue(res1.sequenceGroupSummary().totalSequenceGroups() <= 58,
                    "OR-Tools 模式 1 序号组应 <= 58，实际=" + res1.sequenceGroupSummary().totalSequenceGroups());
            for (SlittingResult.Pattern p : res1.patterns()) {
                if (p.sequenceBlocks() != null && !p.sequenceBlocks().isEmpty()) {
                    for (SlittingResult.SequenceBlock blk : p.sequenceBlocks()) {
                        if ((blk.repetitions() & 1) != 0) {
                            assertTrue(blk.repetitions() >= 5,
                                    "OR-Tools 模式 1 奇数序号块必须为 >=5 车大批量，实际=" + blk.repetitions());
                        }
                    }
                } else if ((p.repetitions() & 1) != 0) {
                    assertTrue(p.repetitions() >= 5,
                            "OR-Tools 模式 1 奇数车必须为 >=5 车大批量，实际=" + p.repetitions());
                }
            }

            // 2. 模式 2：EVEN_HALFSPACE（微超产全偶数半空间）
            SlittingProblem mode2Problem = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 20, "QUALITY",
                    SlittingQualityBenchmarkTest.t2985Orders(), 60,
                    null, null, null, 5, null, null, null, null, null, null)
                    .withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 4);
            long t2 = System.nanoTime();
            var out2 = engine.solveWithDiagnostics(mode2Problem);
            long ms2 = (System.nanoTime() - t2) / 1_000_000L;
            SlittingResult res2 = out2.result();
            SlittingValidation.validateResult(mode2Problem, res2);
            printReport("OR-Tools EVEN_HALFSPACE", res2, ms2);

            assertNotNull(res2.batchRegularization());
            assertEquals("EVEN_HALFSPACE", res2.batchRegularization().requestedMode());
            assertEquals("EVEN_HALFSPACE", res2.batchRegularization().appliedMode());
            assertFalse(res2.batchRegularization().fallbackTriggered(),
                    "OR-Tools 模式 2 不应回退，reason=" + res2.batchRegularization().fallbackReason());
            assertEquals(0, res2.batchRegularization().oddPatternCount(), "OR-Tools 模式 2 必须 0 奇数车");
            assertEquals(0, res2.batchRegularization().smallPatternCount(), "OR-Tools 模式 2 必须 0 个 1~3 车零碎组");
            assertTrue(res2.batchRegularization().minRepetitionsObserved() >= 4, "OR-Tools 模式 2 最小单组车数必须 >= 4");
            assertTrue(totalCars(res2) <= 589, "OR-Tools 模式 2 总车数应 <= 589，实际=" + totalCars(res2));
            assertTrue(res2.totalOverproduced() <= 20, "OR-Tools 模式 2 总超产不得超出上限 20");
        }
    }

    @Test
    void orToolsV2SafeFallbackScenariosAlwaysReturnValidFeasibleSolution() {
        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            // 回退 1：小单保护
            SlittingProblem smallOrder = new SlittingProblem(
                    "1", "mm", 1200, 10, 10, 1000, 1180, 10, 10, "FAST",
                    List.of(
                            new SlittingProblem.Order("S1", 500, 3000L, 3, "素色"),
                            new SlittingProblem.Order("S2", 600, 3000L, 3, "素色")
                    ), 15).withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 4);
            SlittingResult smallRes = engine.solve(smallOrder);
            SlittingValidation.validateResult(smallOrder, smallRes);
            assertEquals("FEASIBLE", smallRes.status());
            assertNotNull(smallRes.batchRegularization());
            assertTrue(smallRes.batchRegularization().fallbackTriggered());
            assertEquals("OFF", smallRes.batchRegularization().appliedMode());

            // 回退 2：超产预算不足（严格区间内存在 14 车 0 超产精确解，但 EVEN_HALFSPACE 至少需 2 卷凑偶超产 > totalOverCap=0）
            SlittingProblem insufficientOver = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "FAST",
                    List.of(
                            new SlittingProblem.Order("O1", 1100, 1_000_000L, 19, "素色"),
                            new SlittingProblem.Order("O2", 1200, 1_000_000L, 15, "素色"),
                            new SlittingProblem.Order("O3", 1000, 1_000_000L, 22, "素色")
                    ), 15).withBatchRegularization(SlittingProblem.BATCH_REG_EVEN_HALFSPACE, 4, 4);
            SlittingResult overRes = engine.solve(insufficientOver);
            SlittingValidation.validateResult(insufficientOver, overRes);
            assertEquals("FEASIBLE", overRes.status());
            assertNotNull(overRes.batchRegularization());
            assertTrue(overRes.batchRegularization().fallbackTriggered());
            assertEquals(0, overRes.totalOverproduced());

            // 回退 3：物理刀架硬约束
            SlittingProblem physical = new SlittingProblem(
                    "1", "mm", 2800, 20, 20, 2660, 2760, 10, 10, "FAST",
                    List.of(
                            new SlittingProblem.Order("P1", 900, 50_000L, 20, "涂层"),
                            new SlittingProblem.Order("P2", 1200, 50_000L, 16, "涂层")
                    ), 15,
                    null, null, null, null, null, null, null, null, null, null,
                    4, null, null, null, null, null,
                    SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, 4, 4);
            SlittingResult physRes = engine.solve(physical);
            SlittingValidation.validateResult(physical, physRes);
            assertEquals("FEASIBLE", physRes.status());
            assertNotNull(physRes.batchRegularization());
            assertTrue(physRes.batchRegularization().fallbackTriggered());
            assertEquals("OFF", physRes.batchRegularization().appliedMode());
        }
    }

    @Test
    void fastPreviewProfileSkipsBatchRegularizationOnBothEngines() {
        SlittingProblem fastWithReg = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "FAST",
                SlittingQualityBenchmarkTest.t2985Orders(), 45,
                null, null, null, 5, null, null, null, null, null, null)
                .withBatchRegularization(SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, 4, 0);

        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            if (highs.isAvailable()) {
                SlittingResult highsRes = highs.solve(fastWithReg);
                SlittingValidation.validateResult(fastWithReg, highsRes);
                assertNotNull(highsRes.batchRegularization());
                assertTrue(highsRes.batchRegularization().fallbackTriggered());
                assertEquals("OFF", highsRes.batchRegularization().appliedMode());
                assertTrue(highsRes.batchRegularization().fallbackReason() != null
                        && highsRes.batchRegularization().fallbackReason().contains("快捷预览"));
            }
        }

        try (LinearSlittingSolverEngine ortools = new LinearSlittingSolverEngine()) {
            SlittingResult ortRes = ortools.solve(fastWithReg);
            SlittingValidation.validateResult(fastWithReg, ortRes);
            assertNotNull(ortRes.batchRegularization());
            assertTrue(ortRes.batchRegularization().fallbackTriggered());
            assertEquals("OFF", ortRes.batchRegularization().appliedMode());
            assertTrue(ortRes.batchRegularization().fallbackReason() != null
                    && ortRes.batchRegularization().fallbackReason().contains("快捷预览"));
        }
    }

    private static int totalCars(SlittingResult r) {
        return r.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
    }

    private static int countRepEquals(SlittingResult r, int target) {
        int c = 0;
        for (SlittingResult.Pattern p : r.patterns()) {
            if (p.repetitions() == target) c++;
        }
        return c;
    }

    private static void printReport(String label, SlittingResult r, long elapsedMs) {
        int odd = 0, c1 = 0, c2 = 0, c3 = 0, minRep = Integer.MAX_VALUE;
        for (SlittingResult.Pattern p : r.patterns()) {
            int reps = p.repetitions();
            if ((reps & 1) != 0) odd++;
            if (reps == 1) c1++;
            if (reps == 2) c2++;
            if (reps == 3) c3++;
            if (reps < minRep) minRep = reps;
        }
        System.out.printf(Locale.ROOT,
                "[%-26s] cars=%d | over=%d | pats=%d | odd=%d | rep1=%d rep2=%d rep3=%d | minRep=%d | %dms | reg=%s%n",
                label, totalCars(r), r.totalOverproduced(), r.patterns().size(),
                odd, c1, c2, c3, minRep == Integer.MAX_VALUE ? 0 : minRep, elapsedMs, r.batchRegularization());
    }
}
