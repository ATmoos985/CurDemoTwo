package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 双引擎同台横向打擂对比测试（OR-Tools v2 vs HiGHS 1D）。
 * 运行方式：.\mvnw.cmd -Dtest=SlittingDualEngineComparisonTest "-DrunDualEngineComparison=true" test
 */
@EnabledIfSystemProperty(named = "runDualEngineComparison", matches = "true")
class SlittingDualEngineComparisonTest {

    record CaseSpec(String name, SlittingProblem problem, boolean zeroOverStrict) {}

    @Test
    void compareOrToolsV2AgainstHighsAcrossIndustrialBenchmarks() {
        List<CaseSpec> cases = buildCases();

        try (var ortools = new LinearSlittingSolverEngine();
             var highs = new HighsSlittingSolverEngine()) {
            assertTrue(ortools.isAvailable(), "ortools-1d 必须可用");
            assertTrue(highs.isAvailable(), "highs-1d 在测试环境必须可用");

            // 预热一次子进程（避免首单 JVM/Python 进程冷启动干扰中大规模计时）
            var warmup = cases.get(0).problem();
            ortools.solveWithDiagnostics(warmup);
            highs.solveWithDiagnostics(warmup);

            System.out.println("\n==================== 1D DUAL-ENGINE ARENA (OR-TOOLS v2 vs HIGHS 1D) ====================");
            System.out.printf(Locale.ROOT,
                    "%-18s | %-11s | %-14s | %8s | %4s | %7s | %-11s | %7s | %s%n",
                    "Case", "Engine", "Channel", "Cars(LB)", "Over", "Util%", "Pats(LB)", "E2E(ms)", "Proof");
            System.out.println("-------------------------------------------------------------------------------------------------------------");

            for (CaseSpec cs : cases) {
                long tOrStart = System.nanoTime();
                var orOut = ortools.solveWithDiagnostics(cs.problem());
                long orMs = (System.nanoTime() - tOrStart) / 1_000_000L;

                long tHiStart = System.nanoTime();
                var hiOut = highs.solveWithDiagnostics(cs.problem());
                long hiMs = (System.nanoTime() - tHiStart) / 1_000_000L;

                verifyCommon(cs, "ortools-1d", orOut.result());
                verifyCommon(cs, "highs-1d", hiOut.result());

                int orCars = totalCars(orOut.result());
                int hiCars = totalCars(hiOut.result());
                if (cs.zeroOverStrict()) {
                    assertEquals(orCars, hiCars, cs.name() + " 零超产下双引擎必须均求得相同最小车数");
                }

                printRow(cs.name(), "ortools-1d", orOut.diagnostics().channel(),
                        orCars, orOut.diagnostics().rollsLowerBound(), orOut.diagnostics().l1RollsOptimalProven(),
                        orOut.result(), orOut.diagnostics().patternsLowerBound(), orOut.diagnostics().l2PatternsOptimalProven(),
                        orMs);
                printRow(cs.name(), "highs-1d", hiOut.diagnostics().channel(),
                        hiCars, hiOut.diagnostics().rollsLowerBound(), hiOut.diagnostics().l1RollsOptimalProven(),
                        hiOut.result(), hiOut.diagnostics().patternsLowerBound(), hiOut.diagnostics().l2PatternsOptimalProven(),
                        hiMs);
            }
            System.out.println("=============================================================================================================\n");
        }
    }

    private static void verifyCommon(CaseSpec cs, String engineName, SlittingResult res) {
        SlittingValidation.validateResult(cs.problem(), res);
        assertEquals("FEASIBLE", res.status(), cs.name() + " [" + engineName + "] 必须返回 FEASIBLE 契约");
        assertFalse(res.optimalityProven(), cs.name() + " [" + engineName + "] 对外契约 optimalityProven 保持 false");
        assertTrue(res.fulfillment().stream().allMatch(f -> f.missing() == 0),
                cs.name() + " [" + engineName + "] 必须零欠产");
        if (cs.zeroOverStrict()) {
            assertEquals(0, res.totalOverproduced(), cs.name() + " [" + engineName + "] 必须零超产");
        }
    }

    private static void printRow(
            String caseName, String engine, String channel,
            int cars, int rollsLb, boolean l1Proven,
            SlittingResult res, int patsLb, boolean l2Proven,
            long ms) {
        double utilPct = res.motherAreaMm2() > 0 ? 100.0 * res.pieceAreaMm2() / res.motherAreaMm2() : 0.0;
        String carsStr = rollsLb > 0 ? String.format(Locale.ROOT, "%d(%d)", cars, rollsLb) : String.valueOf(cars);
        String patsStr = patsLb > 0 ? String.format(Locale.ROOT, "%d(%d)", res.patterns().size(), patsLb) : String.valueOf(res.patterns().size());
        String proof = l2Proven ? "L1+L2" : (l1Proven ? "L1" : "-");
        System.out.printf(Locale.ROOT,
                "%-18s | %-11s | %-14s | %8s | %4d | %6.2f%% | %-11s | %7d | %s%n",
                caseName, engine, channel, carsStr, res.totalOverproduced(), utilPct, patsStr, ms, proof);
    }

    private static int totalCars(SlittingResult res) {
        return res.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
    }

    private static List<CaseSpec> buildCases() {
        List<CaseSpec> list = new ArrayList<>();
        for (var bc : SlittingQualityBenchmarkTest.realCases()) {
            if (List.of("film", "curtain", "board").contains(bc.name())) {
                list.add(new CaseSpec(bc.name() + "(over30)", bc.problem(), false));
            }
        }
        list.add(new CaseSpec("T10-17(over0,d4)", new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t1017Orders(), 60), true));
        list.add(new CaseSpec("T29-50(over0,d4)", new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2950Orders(), 60), true));
        list.add(new CaseSpec("T29-85(over0,d4)", new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2985Orders(), 60), true));
        list.add(new CaseSpec("T29-85(over0,d5)", new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                SlittingQualityBenchmarkTest.t2985Orders(), 60,
                null, null, null, 5, null, null, null, null, null, null), true));
        return list;
    }
}
