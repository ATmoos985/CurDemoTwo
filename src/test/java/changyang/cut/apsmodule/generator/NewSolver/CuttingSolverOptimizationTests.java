package changyang.cut.apsmodule.generator.NewSolver;

import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.mip.MultiStageMIPSolver;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolveDiagnostics;
import changyang.cut.apsmodule.generator.NewSolver.model.SolverResult;
import changyang.cut.apsmodule.service.CuttingInstruction;
import changyang.cut.apsmodule.service.SolverConfig;
import changyang.cut.apsmodule.service.SolverOrderItem;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CuttingSolverOptimizationTests {

    @Test
    void pruneDominatedCandidatesFiltersHigherOverAndHigherRollsWhilePreservingOrder() {
        PatternCandidate p1 = new PatternCandidate(Map.of(1000, 4), 4400);
        MultiStageMIPSolver.SolveCandidate c0 = new MultiStageMIPSolver.SolveCandidate(
                "high-over", new SolverResult(Map.of(p1, 10), 10, 4000, 2, 0L), true);
        MultiStageMIPSolver.SolveCandidate c1 = new MultiStageMIPSolver.SolveCandidate(
                "more-rolls", new SolverResult(Map.of(p1, 12), 12, 4800, 0, 0L), true);
        MultiStageMIPSolver.SolveCandidate c2 = new MultiStageMIPSolver.SolveCandidate(
                "opt-first", new SolverResult(Map.of(p1, 10), 10, 4000, 0, 0L), true);
        MultiStageMIPSolver.SolveCandidate c3 = new MultiStageMIPSolver.SolveCandidate(
                "fewer-rolls-but-over", new SolverResult(Map.of(p1, 9), 9, 3600, 1, 0L), true);
        MultiStageMIPSolver.SolveCandidate c4 = new MultiStageMIPSolver.SolveCandidate(
                "opt-second", new SolverResult(Map.of(p1, 10), 10, 4200, 0, 0L), true);

        List<MultiStageMIPSolver.SolveCandidate> kept = CuttingSolver.pruneDominatedCandidates(
                List.of(c0, c1, c2, c3, c4));

        assertEquals(2, kept.size());
        assertEquals("opt-first", kept.get(0).name());
        assertEquals("opt-second", kept.get(1).name());
    }

    @Test
    void qualityModePreservesFastBaselineMonotonicityAndDeterminismInProcess() {
        List<SolverOrderItem> items = List.of(
                item("O1", 860, 20),
                item("O2", 970, 24),
                item("O3", 1000, 18),
                item("O4", 1150, 22),
                item("O5", 1270, 16),
                item("O6", 1480, 14)
        );
        SolverConfig config = new SolverConfig(4200, 4400, 10, 4600);
        config.setMode("variable");
        config.setUseNewSolver(true);
        config.setTotalOverCap(0);
        config.setTimeoutMs(25_000L);
        config.setNewSolverStage4TimeLimit(12_000L);

        List<CuttingInstruction> fast = SolverRuntimeProperties.withOverrides(
                Map.of(
                        "cutting.fast.preview", "true",
                        "cutting.quality", "false",
                        "cutting.fast.budgetMs", "20000"),
                () -> new CuttingSolver().solve(items, config));

        Map<String, String> qualityProps = Map.of(
                "cutting.fast.preview", "false",
                "cutting.quality", "true",
                "cutting.fast.budgetMs", "20000",
                "cutting.quality.budgetMs", "55000");

        CuttingSolver solver1 = new CuttingSolver();
        List<CuttingInstruction> quality1 = SolverRuntimeProperties.withOverrides(
                qualityProps, () -> solver1.solve(items, config));
        CuttingSolver solver2 = new CuttingSolver();
        List<CuttingInstruction> quality2 = SolverRuntimeProperties.withOverrides(
                qualityProps, () -> solver2.solve(items, config));

        int fastRolls = fast.stream().mapToInt(CuttingInstruction::getUsageCount).sum();
        int qualityRolls = quality1.stream().mapToInt(CuttingInstruction::getUsageCount).sum();
        assertTrue(fastRolls > 0);
        assertTrue(qualityRolls <= fastRolls,
                "QUALITY 车数不应劣于 FAST: quality=" + qualityRolls + ", fast=" + fastRolls);
        assertEquals(qualityRolls, quality2.stream().mapToInt(CuttingInstruction::getUsageCount).sum());
        assertEquals(quality1.size(), quality2.size());

        SolveDiagnostics diag = solver1.getLastSolveDiagnostics();
        assertTrue(diag.l1RollsOptimalProven(), "小规模 6 宽算例应由 v2 证明 L1 车数最优");
        assertEquals("SMALL_EXACT", diag.channel());
    }

    @Test
    void deterministicPlanSelectorPrioritizesSequenceGroupsThenPatternsThenWaste() {
        var selector = new changyang.cut.apsmodule.solver.kernel.DeterministicPlanSelector();
        var lowerSeqHigherWaste = new changyang.cut.apsmodule.solver.kernel.SolverCandidate<>(
                "higher-waste", "higher-waste",
                new changyang.cut.apsmodule.solver.kernel.PlanQuality(0, 10, 5, 0, 0, 0, 5, 2000, 0));
        var higherSeqLowerWaste = new changyang.cut.apsmodule.solver.kernel.SolverCandidate<>(
                "lower-waste", "lower-waste",
                new changyang.cut.apsmodule.solver.kernel.PlanQuality(0, 10, 8, 2, 1, 2, 8, 1200, 1));
        assertEquals("higher-waste", selector.selectBest(List.of(higherSeqLowerWaste, lowerSeqHigherWaste))
                .orElseThrow().value(), "同超产同车数时先减少序号组");

        var fewerPatternsHigherSeq = new changyang.cut.apsmodule.solver.kernel.SolverCandidate<>(
                "fewer-patterns", "fewer-patterns",
                new changyang.cut.apsmodule.solver.kernel.PlanQuality(0, 10, 9, 2, 1, 2, 6, 1200, 1));
        var morePatternsLowerSeq = new changyang.cut.apsmodule.solver.kernel.SolverCandidate<>(
                "more-patterns", "more-patterns",
                new changyang.cut.apsmodule.solver.kernel.PlanQuality(0, 10, 7, 0, 0, 0, 7, 1200, 0));
        assertEquals("more-patterns", selector.selectBest(List.of(fewerPatternsHigherSeq, morePatternsLowerSeq))
                .orElseThrow().value(), "序号组优先于排刀花型数");
        var tiedGroups = new changyang.cut.apsmodule.solver.kernel.PlanQuality(0, 10, 7, 0, 0, 0, 6, 2000, 1);
        assertTrue(selector.isBetter(tiedGroups, morePatternsLowerSeq.quality()), "组数及车数组成相同时先减少刀型");
        assertTrue(selector.isBetter(new changyang.cut.apsmodule.solver.kernel.PlanQuality(0, 10, 7, 0, 0, 0, 6, 1200, 1),
                tiedGroups), "刀型数也相同时再减少废边");
    }

    private static SolverOrderItem item(String id, int width, int demand) {
        SolverOrderItem item = new SolverOrderItem();
        item.setMessageText(id);
        item.setWidth(width);
        item.setDemand(demand);
        item.setLength(1350);
        item.setSurfaceTreatment("不电晕/不涂布");
        item.setGroupKey("1350m+不电晕/不涂布");
        return item;
    }
}
