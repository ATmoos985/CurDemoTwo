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
 * {@code HS-SPR v4} 双引擎（{@code ortools-1d} vs {@code highs-1d}）端到端序号组实测基准对照。
 * 运行命令：
 * .\mvnw.cmd -Dtest=HsSprDualEngineBenchmarkTests -DrunSlittingBenchmark=true test
 */
@EnabledIfSystemProperty(named = "runSlittingBenchmark", matches = "true")
class HsSprDualEngineBenchmarkTests {

    private record BenchSpec(
            String name,
            SlittingProblem problem,
            int expectedCars,
            int maxSeqGroups,
            int maxOddGroups
    ) {}

    @Test
    void dualEngineHsSprBenchmarkAndDeterminismCheck() {
        List<BenchSpec> specs = List.of(
                new BenchSpec("T10-17(d4)", mkProblem(SlittingQualityBenchmarkTest.t1017Orders(), 4), 150, 14, 2),
                new BenchSpec("T29-50(d4)", mkProblem(SlittingQualityBenchmarkTest.t2950Orders(), 4), 696, 36, 4),
                new BenchSpec("T29-85(d4)", mkProblem(SlittingQualityBenchmarkTest.t2985Orders(), 4), 585, 62, 5),
                new BenchSpec("T29-85(d5)", mkProblem(SlittingQualityBenchmarkTest.t2985Orders(), 5), 585, 58, 5),
                new BenchSpec("T10-17-MultiOdd", mkProblem(multiOddT1017(), 4), 150, 14, 2)
        );

        System.out.println("\n================ HS-SPR v4 DUAL-ENGINE BENCHMARK (overCap=0, 60s) ================");
        System.out.printf(Locale.ROOT,
                "%-16s | %-10s | %7s | %4s | %6s | %4s | %4s | %6s | %4s | %4s | %4s | %s%n",
                "Case", "Engine", "E2E(ms)", "Cars", "Util%", "Over", "Phys", "SeqGrp", "Odd", "1Cr", "<4Cr", "Det");
        System.out.println("-----------------------------------------------------------------------------------------------------");

        try (LinearSlittingSolverEngine ortools = new LinearSlittingSolverEngine();
             HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            assertTrue(ortools.isAvailable());
            assertTrue(highs.isAvailable());

            for (BenchSpec spec : specs) {
                runAndVerify(spec, "ortools-1d", ortools);
                runAndVerify(spec, "highs-1d", highs);
            }
        }
        System.out.println("=====================================================================================================\n");
    }

    private static void runAndVerify(
            BenchSpec spec,
            String engineLabel,
            com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine engine
    ) {
        long t0 = System.nanoTime();
        SlittingResult r1 = engine.solve(spec.problem());
        long ms1 = (System.nanoTime() - t0) / 1_000_000L;
        SlittingResult r2 = engine.solve(spec.problem());

        SlittingValidation.validateResult(spec.problem(), r1);
        assertEquals("FEASIBLE", r1.status());
        assertEquals(0, r1.totalOverproduced(), spec.name() + " " + engineLabel + " 必须严格 0 超产");
        assertTrue(r1.fulfillment().stream().allMatch(f -> f.missing() == 0), "必须 0 缺口");

        int cars = r1.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
        double util = r1.motherAreaMm2() > 0 ? (100.0 * r1.pieceAreaMm2() / r1.motherAreaMm2()) : 0.0;
        var sg = r1.sequenceGroupSummary();
        assertNotNull(sg, "sequenceGroupSummary 不得为 null");
        boolean detMatch = r1.equals(r2);

        System.out.printf(Locale.ROOT,
                "%-16s | %-10s | %7d | %4d | %5.2f%% | %4d | %4d | %6d | %4d | %4d | %4d | %s%n",
                spec.name(), engineLabel, ms1, cars, util, r1.totalOverproduced(),
                r1.patterns().size(), sg.totalSequenceGroups(), sg.oddCarGroups(),
                sg.oneCarGroups(), sg.smallCarGroups(), detMatch ? "MATCH" : "DRIFT");

        assertEquals(spec.expectedCars(), cars, spec.name() + " " + engineLabel + " 必须保持理论最优车数");
        assertTrue(detMatch, spec.name() + " " + engineLabel + " 连续两次求解必须 100% 确定性一致");
        assertEquals(0, sg.oneCarGroups(), spec.name() + " " + engineLabel + " 不应产生 1 车序号组");
        assertTrue(sg.totalSequenceGroups() <= spec.maxSeqGroups(),
                spec.name() + " " + engineLabel + " 序号组超出预期上限: " + sg.totalSequenceGroups());
        assertTrue(sg.oddCarGroups() <= spec.maxOddGroups(),
                spec.name() + " " + engineLabel + " 奇数车组超出预期上限: " + sg.oddCarGroups());
    }

    private static SlittingProblem mkProblem(List<SlittingProblem.Order> orders, int maxD) {
        return new SlittingProblem(
                "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                orders, 60, null, null, null, maxD, null, null, null, null, null, null);
    }

    private static List<SlittingProblem.Order> multiOddT1017() {
        List<SlittingProblem.Order> orig = SlittingQualityBenchmarkTest.t1017Orders();
        List<SlittingProblem.Order> out = new ArrayList<>(orig.size());
        for (int i = 0; i < orig.size(); i++) {
            SlittingProblem.Order o = orig.get(i);
            if (i == 0 && o.widthMm() == 860 && o.quantity() == 10) {
                out.add(new SlittingProblem.Order(o.id(), o.widthMm(), o.lengthMm(), 11, o.surfaceTreatment()));
            } else if (i == 1 && o.widthMm() == 860 && o.quantity() == 80) {
                out.add(new SlittingProblem.Order(o.id(), o.widthMm(), o.lengthMm(), 79, o.surfaceTreatment()));
            } else {
                out.add(o);
            }
        }
        return out;
    }
}
