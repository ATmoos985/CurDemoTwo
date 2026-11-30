package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.mip.FullSpaceL1LowerBoundProver;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompletePatternEnumerator;
import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.business.optimization.SlittingEngineAutoConfiguration;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Primary;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OR-Tools 1D v2 增强算法专项测试（枚举需求过滤、L1 下界证明、中小规模绝对最优证明、IR-L1 稀疏压组、@Primary 契约）。
 */
class OrToolsV2SlittingTests {

    @Test
    void linearEngineCarriesPrimaryAnnotationForDualEngineCoexistence() throws Exception {
        assertFalse(LinearSlittingSolverEngine.class.isAnnotationPresent(Primary.class),
                "LinearSlittingSolverEngine 内核类本身须保持零 Spring 注解");
        var beanMethod = SlittingEngineAutoConfiguration.class.getMethod(
                "linearSlittingSolverEngine", String.class, String.class, int.class, long.class, int.class);
        assertTrue(beanMethod.isAnnotationPresent(Primary.class),
                "SlittingEngineAutoConfiguration.linearSlittingSolverEngine 必须标注 @Primary 以确保默认注入 ortools-1d");
        try (var ctx = new AnnotationConfigApplicationContext(SlittingEngineAutoConfiguration.class)) {
            assertEquals("ortools-1d", ctx.getBean(ISlittingSolverEngine.class).getEngineType());
        }
    }

    @Test
    void completePatternEnumeratorFiltersOverDemandColumnsStrictly() {
        SolverParameters params = SolverParameters.createDefault();
        params.setMinRollWidth(4200);
        params.setMaxRollWidth(4400);
        params.setStepSize(10);
        params.setTotalWidth(4600);
        params.setTotalOverCap(0);
        params.sanitize();

        // 790mm 需求仅 2 条、930mm 需求仅 1 条、1320mm 需求 4 条
        Map<Integer, Integer> demands = new LinkedHashMap<>();
        demands.put(790, 2);
        demands.put(930, 1);
        demands.put(1320, 4);

        CompletePatternEnumerator enumerator = new CompletePatternEnumerator(params, 4);
        List<PatternCandidate> zeroOverPatterns = enumerator.generate(demands, Set.of(), 0);
        assertFalse(zeroOverPatterns.isEmpty());
        for (PatternCandidate p : zeroOverPatterns) {
            for (Map.Entry<Integer, Integer> cut : p.getPattern().entrySet()) {
                assertTrue(cut.getValue() <= demands.get(cut.getKey()),
                        "零超产枚举不得产生超需求列: width=" + cut.getKey()
                                + ", count=" + cut.getValue() + ", demand=" + demands.get(cut.getKey()));
            }
        }

        // 当允许 790 超产 2 条时，应允许 790 最多出现 4 条，且 930 仍严格 <= 1
        List<PatternCandidate> allow790Patterns = enumerator.generate(demands, Set.of(790), 2);
        assertTrue(allow790Patterns.size() >= zeroOverPatterns.size());
        for (PatternCandidate p : allow790Patterns) {
            assertTrue(p.getPattern().getOrDefault(790, 0) <= 4);
            assertTrue(p.getPattern().getOrDefault(930, 0) <= 1);
        }

        // 验证紧凑枚举上限早停
        CompactPatternSpace truncated = enumerator.enumerateCompact(demands, Set.of(790), 2, 1);
        assertEquals(1, truncated.patternCount());
        assertFalse(truncated.isComplete(), "命中 maxPatternLimit 早停时必须标记 complete=false");
    }

    @Test
    void fullSpaceL1ProverCertifiesGlobalMinRollsOnRealCases() {
        SolverParameters params = SolverParameters.createDefault();
        params.setMinRollWidth(4200);
        params.setMaxRollWidth(4400);
        params.setStepSize(10);
        params.setTotalWidth(4600);
        params.setTotalOverCap(0);
        params.setMaxDistinctWidths(4);
        params.sanitize();

        CompletePatternEnumerator enumerator = new CompletePatternEnumerator(params, 4);

        Map<Integer, Integer> d1017 = aggregateDemands(SlittingQualityBenchmarkTest.t1017Orders());
        CompactPatternSpace s1017 = enumerator.enumerateCompact(d1017, Set.of(), 0, 50_000);
        assertTrue(s1017.isComplete());
        assertTrue(s1017.patternCount() <= 2_000, "T10-17 应落在中小规模精确通道，实际列数=" + s1017.patternCount());
        var lb1017 = FullSpaceL1LowerBoundProver.computeLowerBound(s1017, 0, 3_000L);
        assertTrue(lb1017.proven());
        assertEquals(150, lb1017.rollsLowerBound());

        Map<Integer, Integer> d2950 = aggregateDemands(SlittingQualityBenchmarkTest.t2950Orders());
        CompactPatternSpace s2950 = enumerator.enumerateCompact(d2950, Set.of(), 0, 50_000);
        assertTrue(s2950.isComplete());
        var lb2950 = FullSpaceL1LowerBoundProver.computeLowerBound(s2950, 0, 3_000L);
        assertTrue(lb2950.proven());
        assertEquals(696, lb2950.rollsLowerBound());

        Map<Integer, Integer> d2985 = aggregateDemands(SlittingQualityBenchmarkTest.t2985Orders());
        CompactPatternSpace s2985 = enumerator.enumerateCompact(d2985, Set.of(), 0, 50_000);
        assertTrue(s2985.isComplete());
        var lb2985 = FullSpaceL1LowerBoundProver.computeLowerBound(s2985, 0, 3_000L);
        assertTrue(lb2985.proven());
        assertEquals(585, lb2985.rollsLowerBound());

        System.out.printf(Locale.ROOT,
                "FullSpace L1 verified: T10-17(cols=%d, LB=%d, %dms), T29-50(cols=%d, LB=%d, %dms), T29-85(cols=%d, LB=%d, %dms)%n",
                s1017.patternCount(), lb1017.rollsLowerBound(), lb1017.elapsedMs(),
                s2950.patternCount(), lb2950.rollsLowerBound(), lb2950.elapsedMs(),
                s2985.patternCount(), lb2985.rollsLowerBound(), lb2985.elapsedMs());
    }

    @Test
    void smallPoolT1017ReachesAndProvesGlobalOptimum150Rolls9Patterns() {
        var problem = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t1017Orders(), 60);

        try (var engine = new LinearSlittingSolverEngine()) {
            long t0 = System.nanoTime();
            var detailed1 = engine.solveWithDiagnostics(problem);
            long ms1 = (System.nanoTime() - t0) / 1_000_000L;

            long t1 = System.nanoTime();
            var detailed2 = engine.solveWithDiagnostics(problem);
            long ms2 = (System.nanoTime() - t1) / 1_000_000L;

            SlittingResult res = detailed1.result();
            OrToolsSlittingDiagnostics diag = detailed1.diagnostics();
            SlittingValidation.validateResult(problem, res);

            int cars = res.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
            double utilPct = 100.0 * res.pieceAreaMm2() / res.motherAreaMm2();
            System.out.printf(Locale.ROOT,
                    "OR-Tools v2 T10-17: run1=%dms, run2=%dms, cars=%d (LB=%d, L1=%s), pats=%d (LB=%d, L2=%s), util=%.2f%%, channel=%s, backend=%s, fullCols=%d%n",
                    ms1, ms2, cars, diag.rollsLowerBound(), diag.l1RollsOptimalProven(),
                    res.patterns().size(), diag.patternsLowerBound(), diag.l2PatternsOptimalProven(),
                    utilPct, diag.channel(), diag.backend(), diag.fullSpacePatternCount());

            assertEquals("FEASIBLE", res.status(), "对外契约保持 FEASIBLE");
            assertFalse(res.optimalityProven(), "对外契约保持 optimalityProven=false");
            assertEquals(0, res.totalOverproduced());
            assertTrue(res.fulfillment().stream().allMatch(f -> f.missing() == 0));
            assertEquals(150, cars, "T10-17 必须求得全局最小 150 车");
            assertTrue(diag.l1RollsOptimalProven(), "T10-17 必须证明 L1 车数全局最优");
            assertEquals(150, diag.rollsLowerBound());
            var sg = res.sequenceGroupSummary();
            assertNotNull(sg);
            assertTrue(sg.totalSequenceGroups() <= 13, "T10-17 序号组应 <= 13，实际=" + sg.totalSequenceGroups());
            assertTrue(sg.oddCarGroups() <= 2, "T10-17 奇数车序号组应 <= 2，实际=" + sg.oddCarGroups());
            assertEquals(0, sg.oneCarGroups(), "T10-17 必须消除 1 车序号组");
            assertEquals(res, detailed2.result(), "连续两次 T10-17 求解必须 100% 确定性一致");
        }
    }

    @Test
    void mediumLargePoolIrL1CompressesT2950AndT2985WithZeroDegradationAndDeterminism() {
        var t2950 = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2950Orders(), 60,
                null, null, null, 4, null, null, null, null, null, null);
        var t2985d4 = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2985Orders(), 60,
                null, null, null, 4, null, null, null, null, null, null);
        var t2985d5 = new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2985Orders(), 60,
                null, null, null, 5, null, null, null, null, null, null);

        try (var engine = new LinearSlittingSolverEngine()) {
            // 预热子进程一次
            var r50a = engine.solveWithDiagnostics(t2950);
            long t50 = System.nanoTime();
            var r50b = engine.solveWithDiagnostics(t2950);
            long ms50 = (System.nanoTime() - t50) / 1_000_000L;

            long t85d4 = System.nanoTime();
            var r85d4 = engine.solveWithDiagnostics(t2985d4);
            long ms85d4 = (System.nanoTime() - t85d4) / 1_000_000L;

            long t85d5 = System.nanoTime();
            var r85d5 = engine.solveWithDiagnostics(t2985d5);
            long ms85d5 = (System.nanoTime() - t85d5) / 1_000_000L;

            printReport("T29-50 (maxD=4)", r50b, ms50);
            printReport("T29-85 (maxD=4)", r85d4, ms85d4);
            printReport("T29-85 (maxD=5)", r85d5, ms85d5);

            // T29-50 验收断言
            assertEquals(r50a.result(), r50b.result(), "T29-50 必须 100% 确定性一致");
            int cars50 = totalCars(r50b.result());
            assertEquals(696, cars50, "T29-50 必须保持理论最优 696 车");
            assertEquals(0, r50b.result().totalOverproduced());
            assertTrue(r50b.result().fulfillment().stream().allMatch(f -> f.missing() == 0));
            assertTrue(r50b.diagnostics().l1RollsOptimalProven(), "T29-50 必须证明 L1 车数最优");
            assertTrue(r50b.result().patterns().size() <= 28,
                    "T29-50 (maxD=4) 物理刀组应 <= 28 组，实际=" + r50b.result().patterns().size());
            var sg50 = r50b.result().sequenceGroupSummary();
            assertNotNull(sg50);
            assertTrue(sg50.totalSequenceGroups() <= 37,
                    "T29-50 (maxD=4) 序号组应 <= 37，实际=" + sg50.totalSequenceGroups());
            assertTrue(sg50.oddCarGroups() <= 2,
                    "T29-50 (maxD=4) 奇数车序号组应 <= 2，实际=" + sg50.oddCarGroups());
            assertEquals(0, sg50.oneCarGroups(), "T29-50 (maxD=4) 必须消除 1 车序号组");

            // T29-85 (maxD=4) 验收断言
            int cars85d4 = totalCars(r85d4.result());
            assertEquals(585, cars85d4, "T29-85 (maxD=4) 必须保持理论最优 585 车");
            assertEquals(0, r85d4.result().totalOverproduced());
            assertTrue(r85d4.result().fulfillment().stream().allMatch(f -> f.missing() == 0));
            assertTrue(r85d4.diagnostics().l1RollsOptimalProven(), "T29-85 (maxD=4) 必须证明 L1 车数最优");
            assertTrue(r85d4.result().patterns().size() <= 38,
                    "T29-85 (maxD=4) 应压至 <= 38 组，实际=" + r85d4.result().patterns().size());
            var sg85d4 = r85d4.result().sequenceGroupSummary();
            assertNotNull(sg85d4);
            assertTrue(sg85d4.totalSequenceGroups() <= 60,
                    "T29-85 (maxD=4) 序号组应 <= 60，实际=" + sg85d4.totalSequenceGroups());
            assertTrue(sg85d4.oddCarGroups() <= 3,
                    "T29-85 (maxD=4) 奇数车序号组应 <= 3，实际=" + sg85d4.oddCarGroups());
            assertEquals(0, sg85d4.oneCarGroups(), "T29-85 (maxD=4) 必须消除 1 车序号组");

            // T29-85 (maxD=5) 验收断言
            int cars85d5 = totalCars(r85d5.result());
            assertEquals(585, cars85d5, "T29-85 (maxD=5) 必须保持理论最优 585 车");
            assertEquals(0, r85d5.result().totalOverproduced());
            assertTrue(r85d5.result().fulfillment().stream().allMatch(f -> f.missing() == 0));
            var sg85d5 = r85d5.result().sequenceGroupSummary();
            assertNotNull(sg85d5);
            assertTrue(sg85d5.totalSequenceGroups() <= 58,
                    "T29-85 (maxD=5) 序号组应 <= 58，实际=" + sg85d5.totalSequenceGroups());
            assertTrue(sg85d5.oddCarGroups() <= 3,
                    "T29-85 (maxD=5) 奇数车序号组应 <= 3，实际=" + sg85d5.oddCarGroups());
            assertEquals(0, sg85d5.oneCarGroups(), "T29-85 (maxD=5) 必须消除 1 车序号组");
        }
    }

    @Test
    void smallScenariosProveOptimumAndDefaultSkipsRedundantBLayerLnsCleanly() {
        List<SlittingQualityBenchmarkTest.BenchmarkCase> smallCases = SlittingQualityBenchmarkTest.realCases().stream()
                .filter(c -> List.of("film", "curtain", "board").contains(c.name()))
                .toList();
        try (var engine = new LinearSlittingSolverEngine()) {
            for (var bc : smallCases) {
                long t0 = System.nanoTime();
                var detailed = engine.solveWithDiagnostics(bc.problem());
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                SlittingResult res = detailed.result();
                OrToolsSlittingDiagnostics diag = detailed.diagnostics();
                SlittingValidation.validateResult(bc.problem(), res);
                assertEquals("FEASIBLE", res.status());
                assertFalse(res.optimalityProven());
                assertTrue(res.fulfillment().stream().allMatch(f -> f.missing() == 0));
                assertEquals("SMALL_EXACT", diag.channel());
                assertTrue(diag.l1RollsOptimalProven(), bc.name() + " 应证明 L1 车数最优");
                assertTrue(diag.l2PatternsOptimalProven(), bc.name() + " 应证明 L2 组数最优");
                printReport(bc.name(), detailed, ms);
            }

            // 验证历史兼容字段 lnsEnabled=true（内核已彻底移除冗余 B 层 LNS，仅兼容反序列化）与默认(null) 返回完全一致的合法结果
            var curtainBase = smallCases.stream().filter(c -> "curtain".equals(c.name())).findFirst().orElseThrow().problem();
            var curtainWithExplicitLns = new SlittingProblem(
                    curtainBase.schemaVersion(), curtainBase.unit(),
                    curtainBase.motherWidthMm(), curtainBase.leftTrimMm(), curtainBase.rightTrimMm(),
                    curtainBase.minWidthMm(), curtainBase.maxWidthMm(), curtainBase.widthStepMm(),
                    curtainBase.totalOverCap(), "QUALITY", curtainBase.orders(), curtainBase.timeLimitSeconds(),
                    null, null, null, null, null, null, null, null, null, true);
            var resDefault = engine.solve(curtainBase);
            var resExplicitLns = engine.solve(curtainWithExplicitLns);
            assertEquals("FEASIBLE", resExplicitLns.status());
            assertEquals(resDefault, resExplicitLns,
                    "历史兼容字段 lnsEnabled=true 不应改变瘦身后的确定性求解结果");
        }
    }

    private static void printReport(String name, OrToolsSlittingDiagnostics.DetailedResult d, long e2eMs) {
        SlittingResult r = d.result();
        OrToolsSlittingDiagnostics diag = d.diagnostics();
        double util = 100.0 * r.pieceAreaMm2() / r.motherAreaMm2();
        System.out.printf(Locale.ROOT,
                "OR-Tools v2 %-16s | e2e=%5dms | kern=%5dms | cars=%d (LB=%d, L1=%s) | util=%.2f%% | over=%d | pats=%d (LB=%d, L2=%s) | ch=%s | be=%s | fullCols=%d%n",
                name, e2eMs, diag.elapsedMs(), totalCars(r), diag.rollsLowerBound(), diag.l1RollsOptimalProven(),
                util, r.totalOverproduced(), r.patterns().size(), diag.patternsLowerBound(), diag.l2PatternsOptimalProven(),
                diag.channel(), diag.backend(), diag.fullSpacePatternCount());
    }

    private static int totalCars(SlittingResult r) {
        return r.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
    }

    private static Map<Integer, Integer> aggregateDemands(List<SlittingProblem.Order> orders) {
        Map<Integer, Integer> demands = new LinkedHashMap<>();
        for (SlittingProblem.Order o : orders) {
            demands.merge(o.widthMm(), o.quantity(), Integer::sum);
        }
        return demands;
    }
}
