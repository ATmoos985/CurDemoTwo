package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompletePatternEnumerator;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import com.google.ortools.linearsolver.MPSolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OR-Tools 1D 大规模工业算例性能与端到端回归测试：
 * <ul>
 *   <li>27 单 {@code T61 EST150}（母卷 3580，有效幅宽 3300~3380，overCap=30）；</li>
 *   <li>110 单 {@code T29 DJY188}（母卷 4600，有效幅宽 4300~4400，overCap=30，maxD=4/5）；</li>
 *   <li>验证冷启动 {@code FAST (15s)} 零超时且 0 超产、{@code QUALITY (60s)} 走 {@code HS_SPR_V4} 零退化与确定性、
 *       以及 {@link CompletePatternEnumerator#DEFAULT_MAX_PATTERNS_LIMIT} 与 {@code 100_000} 全量枚举对齐。</li>
 * </ul>
 */
class OrToolsLargeScalePerfTests {

    @Test
    void completePatternEnumeratorLimitAlignedTo100kAndCoversT29110D5WithoutTruncation() {
        assertEquals(100_000, CompletePatternEnumerator.DEFAULT_MAX_PATTERNS_LIMIT,
                "CompletePatternEnumerator 默认全量枚举上限应与 HighsPatternEnumerator 对齐为 100_000");

        Map<Integer, Integer> demandsByWidth = new LinkedHashMap<>();
        for (SlittingProblem.Order o : t29Orders110()) {
            demandsByWidth.merge(o.widthMm(), o.quantity(), Integer::sum);
        }
        SolverParameters params = SolverParameters.createDefault();
        params.setMinRollWidth(4300);
        params.setMaxRollWidth(4400);
        params.setStepSize(10);
        params.setTotalWidth(4600);
        params.setTotalOverCap(0);
        params.setMaxDistinctWidths(5);
        params.sanitize();

        CompactPatternSpace space = new CompletePatternEnumerator(params, 5)
                .enumerateCompact(demandsByWidth, Set.of(), 0, CompletePatternEnumerator.DEFAULT_MAX_PATTERNS_LIMIT);
        assertTrue(space.isComplete(), "110 单 d5 严禁在 100_000 上限内被截断");
        assertTrue(space.patternCount() > 50_000, "110 单 d5 全量严格花型数应大于 50_000，实际=" + space.patternCount());
    }

    @Test
    void t61Dataset27OrdersFastAndQualityValidateAndRemainDeterministic() {
        SlittingProblem fast = buildT61Problem("FAST", 15, 4);
        SlittingProblem qualityD4 = buildT61Problem("QUALITY", 60, 4);
        SlittingProblem qualityD5 = buildT61Problem("QUALITY", 60, 5);

        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            var rFast = engine.solveWithDiagnostics(fast);
            SlittingValidation.validateResult(fast, rFast.result());
            assertEquals("FEASIBLE", rFast.result().status());
            assertEquals(80, totalCars(rFast.result()));
            assertEquals(0, rFast.result().totalOverproduced());

            var rQ4a = engine.solveWithDiagnostics(qualityD4);
            var rQ4b = engine.solveWithDiagnostics(qualityD4);
            SlittingValidation.validateResult(qualityD4, rQ4a.result());
            assertEquals(rQ4a.result(), rQ4b.result(), "T61-27 d4 QUALITY 必须 100% 确定性一致");
            assertEquals("HS_SPR_V4", rQ4a.diagnostics().channel());
            assertEquals(80, totalCars(rQ4a.result()));
            assertEquals(0, rQ4a.result().totalOverproduced());
            assertTrue(rQ4a.result().sequenceGroupSummary().totalSequenceGroups() <= 17);
            assertTrue(rQ4a.result().sequenceGroupSummary().oddCarGroups() <= 2);
            assertTrue(rQ4a.result().sequenceGroupSummary().oneCarGroups() <= 1);

            var rQ5 = engine.solveWithDiagnostics(qualityD5);
            SlittingValidation.validateResult(qualityD5, rQ5.result());
            assertEquals("HS_SPR_V4", rQ5.diagnostics().channel());
            assertEquals(80, totalCars(rQ5.result()));
            assertEquals(0, rQ5.result().totalOverproduced());
        }
    }

    @Test
    void t29Dataset110OrdersColdStartFast15sD4AndD5NeverTimeoutAndReturn788RollsZeroOver() {
        for (int maxD : new int[]{4, 5}) {
            SlittingProblem fastProblem = buildT29Problem("FAST", 15, maxD);
            try (LinearSlittingSolverEngine coldEngine = new LinearSlittingSolverEngine()) {
                long t0 = System.nanoTime();
                var detailed = coldEngine.solveWithDiagnostics(fastProblem);
                long e2eMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                SlittingResult res = detailed.result();
                SlittingValidation.validateResult(fastProblem, res);

                int cars = totalCars(res);
                System.out.printf(Locale.ROOT,
                        "T29-110 FAST COLD (d=%d, 15s): e2e=%d ms, kern=%d ms, ch=%s, cars=%d, over=%d, pats=%d%n",
                        maxD, e2eMs, detailed.diagnostics().elapsedMs(), detailed.diagnostics().channel(),
                        cars, res.totalOverproduced(), res.patterns().size());

                assertEquals("FEASIBLE", res.status());
                assertEquals(788, cars, "T29-110 FAST d=" + maxD + " 必须求得理论最优 788 车");
                assertEquals(0, res.totalOverproduced(), "T29-110 FAST d=" + maxD + " 必须严格 0 超产");
                assertTrue(e2eMs < 15_000L, "T29-110 FAST 冷启动不得超时，实际=" + e2eMs + "ms");
            }
        }
    }

    @Test
    void t29Dataset110OrdersQuality60sD4AndD5SolveViaHsSprWithoutTimeoutOrFallback() {
        SlittingProblem qD4 = buildT29Problem("QUALITY", 60, 4);
        SlittingProblem qD5 = buildT29Problem("QUALITY", 60, 5);

        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            long t4 = System.nanoTime();
            var out4a = engine.solveWithDiagnostics(qD4);
            long ms4 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t4);
            var out4b = engine.solveWithDiagnostics(qD4);
            SlittingValidation.validateResult(qD4, out4a.result());
            assertEquals(out4a.result(), out4b.result(), "T29-110 QUALITY d4 必须 100% 确定性一致");
            assertEquals("HS_SPR_V4", out4a.diagnostics().channel());
            assertEquals(788, totalCars(out4a.result()));
            assertEquals(0, out4a.result().totalOverproduced());
            var sg4 = out4a.result().sequenceGroupSummary();
            assertTrue(sg4.totalSequenceGroups() <= 68, "d4 序号组应 <= 68，实际=" + sg4.totalSequenceGroups());
            assertTrue(sg4.oddCarGroups() <= 2, "d4 奇数车组应 <= 2，实际=" + sg4.oddCarGroups());
            assertEquals(0, sg4.oneCarGroups(), "d4 1 车组必须为 0");
            assertTrue(ms4 < 45_000L, "d4 QUALITY 耗时应显著低于 45s，实际=" + ms4 + "ms");

            long t5 = System.nanoTime();
            var out5 = engine.solveWithDiagnostics(qD5);
            long ms5 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t5);
            SlittingValidation.validateResult(qD5, out5.result());
            assertEquals("HS_SPR_V4", out5.diagnostics().channel());
            assertEquals(788, totalCars(out5.result()));
            assertEquals(0, out5.result().totalOverproduced());
            var sg5 = out5.result().sequenceGroupSummary();
            assertTrue(sg5.oddCarGroups() <= 2, "d5 奇数车组应 <= 2，实际=" + sg5.oddCarGroups());
            assertEquals(0, sg5.oneCarGroups(), "d5 1 车组必须为 0");
            assertTrue(ms5 < 45_000L, "d5 QUALITY 耗时应显著低于 45s，实际=" + ms5 + "ms");

            System.out.printf(Locale.ROOT,
                    "T29-110 QUALITY: d4=%dms (seq=%d, odd=%d, 1cr=%d, <4cr=%d) | d5=%dms (seq=%d, odd=%d, 1cr=%d, <4cr=%d)%n",
                    ms4, sg4.totalSequenceGroups(), sg4.oddCarGroups(), sg4.oneCarGroups(), sg4.smallCarGroups(),
                    ms5, sg5.totalSequenceGroups(), sg5.oddCarGroups(), sg5.oneCarGroups(), sg5.smallCarGroups());
        }
    }

    @Test
    void scipDeterministicParamProfilesAreAcceptedByScip910() {
        OrToolsNativeLoader.ensureLoaded();
        List<String> profiles = List.of(
                OrToolsHsSprSubSolver.SCIP_DET_HEADER,
                OrToolsHsSprSubSolver.SCIP_FAST_NOCUTS_DIVE_PARAMS,
                OrToolsHsSprSubSolver.SCIP_ULTRAFAST_SEED_PARAMS,
                OrToolsHsSprSubSolver.SCIP_WARM_POLISH_PARAMS,
                OrToolsHsSprSubSolver.SCIP_WARM_LNS_PARAMS,
                OrToolsHsSprSubSolver.SCIP_MIDHIGH_WARM_PARAMS,
                OrToolsHsSprSubSolver.SCIP_MIDHIGH_POLISH_PARAMS
        );
        List<String> requiredTokens = List.of(
                "randomization/randomseedshift = 0",
                "randomization/lpseed = 0",
                "randomization/permutationseed = 0",
                "timing/clocktype = 1",
                "parallel/maxnthreads = 1",
                "lp/threads = 1",
                "separating/gomory/freq = -1",
                "separating/strongcg/freq = -1",
                "heuristics/alns/freq = -1"
        );
        for (String profile : profiles) {
            for (String token : requiredTokens) {
                assertTrue(profile.contains(token), "SCIP 确定性参数模板缺失关键项: " + token);
            }
            MPSolver solver = MPSolver.createSolver("SCIP");
            assertNotNull(solver, "必须能创建 SCIP 求解器");
            try {
                assertTrue(solver.setSolverSpecificParametersAsString(profile),
                        "SCIP 9.10 必须完整接受参数模板:\n" + profile);
            } finally {
                solver.delete();
            }
        }
    }

    @Test
    void t29Dataset53OrdersWarmWorkerDefault6IsBitExactDeterministic() {
        SlittingProblem p53 = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4300, 4400, 5, 30, "QUALITY",
                t29Djx188Orders53(), 60,
                null, null, null, null, null, null, null, null, null, null);
        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            var run1 = engine.solveWithDiagnostics(p53);
            var run2 = engine.solveWithDiagnostics(p53);
            SlittingResult r1 = run1.result();
            SlittingValidation.validateResult(p53, r1);
            SlittingValidation.validateResult(p53, run2.result());
            assertEquals(r1, run2.result(), "53-T29_DJX188 在 WarmWorker 冷启+复用下必须 100% 比特级一致");
            assertEquals("HS_SPR_V4", run1.diagnostics().channel());
            assertEquals(169, totalCars(r1), "53-T29_DJX188 必须达到理论最优 169 车");
            assertEquals(0, r1.totalOverproduced(), "53-T29_DJX188 必须严格 0 超产");
            assertTrue(r1.patterns().size() <= 24, "物理刀型应 <= 24，实际=" + r1.patterns().size());
            var sg = r1.sequenceGroupSummary();
            assertNotNull(sg);
            assertTrue(sg.totalSequenceGroups() <= 26, "序号组应 <= 26，实际=" + sg.totalSequenceGroups());
            assertEquals(1, sg.oddCarGroups(), "奇数车组应为 1");
            assertEquals(0, sg.oneCarGroups(), "1 车组必须为 0");
            assertTrue(sg.smallCarGroups() <= 5, "<4 车组应 <= 5，实际=" + sg.smallCarGroups());
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "runOrToolsPerfProfile", matches = "true")
    void fullDeterminismAndMatrixReport() {
        try (LinearSlittingSolverEngine engine = new LinearSlittingSolverEngine()) {
            for (int maxD : new int[]{4, 5}) {
                SlittingProblem p27 = buildT61Problem("QUALITY", 60, maxD);
                SlittingProblem p27f = buildT61Problem("FAST", 15, maxD);
                SlittingProblem p110f = buildT29Problem("FAST", 15, maxD);
                SlittingProblem p110q = buildT29Problem("QUALITY", 60, maxD);

                printRow("T61-27 FAST(d" + maxD + ",15s)", engine, p27f, false);
                printRow("T61-27 QUAL(d" + maxD + ",60s)", engine, p27, true);
                printRow("T29-110 FAST(d" + maxD + ",15s)", engine, p110f, false);
                printRow("T29-110 QUAL(d" + maxD + ",60s)", engine, p110q, true);
            }
        }
    }

    private static void printRow(String label, LinearSlittingSolverEngine engine, SlittingProblem p, boolean checkDet) {
        long t0 = System.nanoTime();
        var d1 = engine.solveWithDiagnostics(p);
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        SlittingValidation.validateResult(p, d1.result());
        String det = "-";
        if (checkDet) {
            var d2 = engine.solveWithDiagnostics(p);
            det = d1.result().equals(d2.result()) ? "MATCH" : "DRIFT";
            assertEquals(d1.result(), d2.result(), label + " 必须 100% 确定性一致");
        }
        SlittingResult r = d1.result();
        int cars = totalCars(r);
        double util = r.motherAreaMm2() > 0 ? 100.0 * r.pieceAreaMm2() / r.motherAreaMm2() : 0.0;
        var sg = r.sequenceGroupSummary();
        System.out.printf(Locale.ROOT,
                "%-24s | %6d ms (kern=%5dms) | ch=%-12s | cars=%d | util=%.2f%% | over=%d | phys=%d | seq=%d | odd=%d | 1cr=%d | <4cr=%d | det=%s%n",
                label, ms, d1.diagnostics().elapsedMs(), d1.diagnostics().channel(), cars, util,
                r.totalOverproduced(), r.patterns().size(),
                sg.totalSequenceGroups(), sg.oddCarGroups(), sg.oneCarGroups(), sg.smallCarGroups(), det);
    }

    private static int totalCars(SlittingResult r) {
        return r.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
    }

    static SlittingProblem buildT61Problem(String profile, int timeLimitSec, int maxD) {
        return new SlittingProblem(
                "1", "mm", 3580, 100, 100, 3300, 3380, 10, 30, profile,
                t61Orders27(), timeLimitSec,
                null, null, null, maxD, null, null, null, null, null, null);
    }

    static SlittingProblem buildT29Problem(String profile, int timeLimitSec, int maxD) {
        return new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4300, 4400, 10, 30, profile,
                t29Orders110(), timeLimitSec,
                null, null, null, maxD, null, null, null, null, null, null);
    }

    static List<SlittingProblem.Order> t61Orders27() {
        return List.of(
                new SlittingProblem.Order("1", 380, 1000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("2", 1000, 1000000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("3", 1100, 1000000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("4", 380, 2000000L, 13, "不电晕/不涂布"),
                new SlittingProblem.Order("5", 700, 2000000L, 14, "不电晕/不涂布"),
                new SlittingProblem.Order("6", 740, 2000000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("7", 750, 2000000L, 14, "不电晕/不涂布"),
                new SlittingProblem.Order("8", 770, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("9", 820, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("10", 860, 2000000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("11", 880, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("12", 880, 2000000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("13", 1000, 2000000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("14", 1000, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("15", 1000, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("16", 1000, 2000000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("17", 1000, 2000000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("18", 1050, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("19", 1060, 2000000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("20", 1100, 2000000L, 1, "不电晕/不涂布"),
                new SlittingProblem.Order("21", 1100, 2000000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("22", 1100, 2000000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("23", 1150, 2000000L, 24, "不电晕/不涂布"),
                new SlittingProblem.Order("24", 1220, 2000000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("25", 1260, 2000000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("26", 1270, 2000000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("27", 1300, 2000000L, 10, "不电晕/不涂布")
        );
    }

    static List<SlittingProblem.Order> t29Orders110() {
        return List.of(
                new SlittingProblem.Order("1", 710, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("2", 730, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("3", 730, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("4", 730, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("5", 740, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("6", 740, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("7", 750, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("8", 750, 1350000L, 190, "不电晕/不涂布"),
                new SlittingProblem.Order("9", 750, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("10", 760, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("11", 760, 1350000L, 60, "不电晕/不涂布"),
                new SlittingProblem.Order("12", 790, 1350000L, 18, "不电晕/不涂布"),
                new SlittingProblem.Order("13", 830, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("14", 840, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("15", 840, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("16", 840, 1350000L, 22, "不电晕/不涂布"),
                new SlittingProblem.Order("17", 850, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("18", 850, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("19", 850, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("20", 850, 1350000L, 26, "不电晕/不涂布"),
                new SlittingProblem.Order("21", 860, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("22", 870, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("23", 890, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("24", 900, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("25", 900, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("26", 900, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("27", 910, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("28", 920, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("29", 920, 1350000L, 56, "不电晕/不涂布"),
                new SlittingProblem.Order("30", 920, 1350000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("31", 930, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("32", 930, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("33", 930, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("34", 940, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("35", 940, 1350000L, 26, "不电晕/不涂布"),
                new SlittingProblem.Order("36", 940, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("37", 950, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("38", 960, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("39", 960, 1350000L, 5, "不电晕/不涂布"),
                new SlittingProblem.Order("40", 970, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("41", 970, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("42", 970, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("43", 970, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("44", 970, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("45", 980, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("46", 980, 1350000L, 24, "不电晕/不涂布"),
                new SlittingProblem.Order("47", 980, 1350000L, 146, "不电晕/不涂布"),
                new SlittingProblem.Order("48", 980, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("49", 990, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("50", 990, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("51", 990, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("52", 990, 1350000L, 90, "不电晕/不涂布"),
                new SlittingProblem.Order("53", 990, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("54", 1000, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("55", 1000, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("56", 1020, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("57", 1030, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("58", 1080, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("59", 1090, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("60", 1090, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("61", 1100, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("62", 1110, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("63", 1130, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("64", 1130, 1350000L, 5, "不电晕/不涂布"),
                new SlittingProblem.Order("65", 1130, 1350000L, 48, "不电晕/不涂布"),
                new SlittingProblem.Order("66", 1140, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("67", 1140, 1350000L, 80, "不电晕/不涂布"),
                new SlittingProblem.Order("68", 1140, 1350000L, 60, "不电晕/不涂布"),
                new SlittingProblem.Order("69", 1140, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("70", 1140, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("71", 1140, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("72", 1150, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("73", 1150, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("74", 1150, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("75", 1150, 1350000L, 14, "不电晕/不涂布"),
                new SlittingProblem.Order("76", 1150, 1350000L, 33, "不电晕/不涂布"),
                new SlittingProblem.Order("77", 1150, 1350000L, 54, "不电晕/不涂布"),
                new SlittingProblem.Order("78", 1150, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("79", 1150, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("80", 1160, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("81", 1220, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("82", 1230, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("83", 1240, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("84", 1250, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("85", 1250, 1350000L, 100, "不电晕/不涂布"),
                new SlittingProblem.Order("86", 1250, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("87", 1250, 1350000L, 18, "不电晕/不涂布"),
                new SlittingProblem.Order("88", 1250, 1350000L, 60, "不电晕/不涂布"),
                new SlittingProblem.Order("89", 1250, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("90", 1260, 1350000L, 50, "不电晕/不涂布"),
                new SlittingProblem.Order("91", 1260, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("92", 1260, 1350000L, 90, "不电晕/不涂布"),
                new SlittingProblem.Order("93", 1260, 1350000L, 36, "不电晕/不涂布"),
                new SlittingProblem.Order("94", 1260, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("95", 1270, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("96", 1270, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("97", 1270, 1350000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("98", 1270, 1350000L, 32, "不电晕/不涂布"),
                new SlittingProblem.Order("99", 1270, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("100", 1280, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("101", 1280, 1350000L, 164, "不电晕/不涂布"),
                new SlittingProblem.Order("102", 1280, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("103", 1290, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("104", 1300, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("105", 1310, 1350000L, 12, "不电晕/不涂布"),
                new SlittingProblem.Order("106", 1470, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("107", 1470, 1350000L, 228, "不电晕/不涂布"),
                new SlittingProblem.Order("108", 1470, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("109", 1480, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("110", 1480, 1350000L, 40, "不电晕/不涂布")
        );
    }

    static List<SlittingProblem.Order> t29Djx188Orders53() {
        return List.of(
                new SlittingProblem.Order("#1 南京翰邦商贸有限公司 (30018545)", 665, 1350000L, 2, "不电晕/不涂布"),
                new SlittingProblem.Order("#2 东莞市启星光电子有限公司 (30012956)", 730, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#3 深圳市美景光学有限公司 (30012956)", 730, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#4 青岛卓英社科技股份有限公司 (30012919)", 760, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#5 Samsung International Inc. (30016047)", 760, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#6 Samsung International Inc. (30016047)", 760, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#7 青岛卓英社科技股份有限公司 (30022199)", 770, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#8 青岛卓英社科技股份有限公司 (30013435)", 790, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#9 广州市利辉电子有限公司 (30012920)", 830, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#10 深圳市美景光学有限公司 (30012920)", 830, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#11 惠州骏通新材料有限公司 (30012920)", 830, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#12 珠海市创伟电子科技有限公司 (30012921)", 840, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#13 江苏南锦电子材料有限公司 (30012921)", 840, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#14 广州市利辉电子有限公司 (30012921)", 840, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#15 江苏南锦电子材料有限公司、青岛卓英社科技股份有限公司 (30012922)", 890, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#16 青岛卓英社科技股份有限公司 (30012963)", 920, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#17 广州市利辉电子有限公司 (30012966)", 970, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#18 广州市利辉电子有限公司 (30012967)", 980, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#19 深圳市德丰光电有限公司 (30012928)", 1000, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#20 南京翰邦商贸有限公司 (30012928)", 1000, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#21 青岛卓英社科技股份有限公司 (30012928)", 1000, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#22 LIS Solution Co., Ltd. (30012610)", 1040, 1350000L, 52, "不电晕/不涂布"),
                new SlittingProblem.Order("#23 青岛卓英社科技股份有限公司 (30013305)", 1060, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#24 青岛卓英社科技股份有限公司 (30012942)", 1080, 1350000L, 6, "不电晕/不涂布"),
                new SlittingProblem.Order("#25 深圳市美景光学有限公司 (30012942)", 1080, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#26 福清轩朗光电科技有限公司 (30012942)", 1080, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#27 南京翰邦商贸有限公司 (30012942)", 1080, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#28 福清轩朗光电科技有限公司 (30012930)", 1090, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#29 东莞市启星光电子有限公司 (30012930)", 1090, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#30 南京翰邦商贸有限公司 (30012930)", 1090, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#31 青岛卓英社科技股份有限公司 (30012931)", 1100, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#32 东莞市汇祺电子科技有限公司 (30012931)", 1100, 1350000L, 16, "不电晕/不涂布"),
                new SlittingProblem.Order("#33  (30012931)", 1100, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#34 广州市利辉电子有限公司 (30012946)", 1130, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#35  (30011817)", 1140, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#36  (30011818)", 1150, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#37 兆泰（厦门）科技股份有限公司 (30011818)", 1150, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#38 青岛卓英社科技股份有限公司 (30012933)", 1160, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#39 深圳市长实旺光电材料 (30012950)", 1200, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#40 兆泰（厦门）科技股份有限公司 (30011821)", 1200, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#41 南京翰邦商贸有限公司 (30012025)", 1210, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#42 深圳市长实旺光电材料 (30013225)", 1220, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#43 深圳市德丰光电有限公司 (30012951)", 1240, 1350000L, 20, "不电晕/不涂布"),
                new SlittingProblem.Order("#44 广州市利辉电子有限公司 (30012951)", 1240, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#45 LIS Solution Co., Ltd. (30013260)", 1240, 1350000L, 48, "不电晕/不涂布"),
                new SlittingProblem.Order("#46 南京翰邦商贸有限公司 (30012935)", 1250, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#47 青岛卓英社科技股份有限公司 (30012935)", 1250, 1350000L, 10, "不电晕/不涂布"),
                new SlittingProblem.Order("#48  (30012936)", 1260, 1350000L, 40, "不电晕/不涂布"),
                new SlittingProblem.Order("#49 深圳市美景光学有限公司 (30012936)", 1260, 1350000L, 8, "不电晕/不涂布"),
                new SlittingProblem.Order("#50 深圳市长实旺光电材料 (30012936)", 1260, 1350000L, 4, "不电晕/不涂布"),
                new SlittingProblem.Order("#51 深圳市德丰光电有限公司 (30012936)", 1260, 1350000L, 30, "不电晕/不涂布"),
                new SlittingProblem.Order("#52 SKYVIEW Co.,LTD (30012955)", 1280, 1350000L, 3, "不电晕/不涂布"),
                new SlittingProblem.Order("#53 江苏南锦电子材料有限公司 (30013431)", 1480, 1350000L, 10, "不电晕/不涂布")
        );
    }
}
