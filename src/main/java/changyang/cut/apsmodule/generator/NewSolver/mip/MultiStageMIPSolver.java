package changyang.cut.apsmodule.generator.NewSolver.mip;

import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolverResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A 层花型选择与超大组合池兜底压组的统一公开入口。
 */
public class MultiStageMIPSolver {

    private final SolverParameters params;

    public MultiStageMIPSolver(SolverParameters params) {
        this.params = params;
    }

    public SolveCandidate solvePrimaryOnly(List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet) {
        return solvePrimaryOnly(patterns, demands, allowOverSet, params.getALayerScipSeed());
    }

    public SolveCandidate solvePrimaryOnly(List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int seed) {
        SolverParameters seededParams = params.copy();
        seededParams.setALayerScipSeed(seed);
        seededParams.sanitize();
        LegacyOrderPatternSelectionSolver legacySolver = new LegacyOrderPatternSelectionSolver(seededParams);
        List<LegacyOrderPatternSelectionSolver.Result> results = legacySolver.solveCandidates(
                patterns, demands, allowOverSet);
        if (results.isEmpty()) {
            return null;
        }
        Map<PatternCandidate, Integer> sol = results.get(0).solution();
        return toSolveCandidate(results.get(0).name(), sol, demands, results.get(0).stage3Optimal());
    }

    /**
     * 在给定花型池上直接执行 Stage4 基数压组（严格保持 over/rolls/waste 不劣于 baseline）。
     */
    public SolveCandidate refineStage4OnPool(
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> baselineSolution,
            int seed) {
        SolverParameters seededParams = params.copy();
        seededParams.setALayerScipSeed(seed);
        seededParams.sanitize();
        LegacyOrderPatternSelectionSolver legacySolver = new LegacyOrderPatternSelectionSolver(seededParams);
        Map<PatternCandidate, Integer> solution = legacySolver.refineStage4OnPool(
                patterns,
                demands,
                allowOverSet,
                baselineSolution,
                System.currentTimeMillis() + seededParams.getTimeoutMs());
        if (solution == null || solution.isEmpty()) {
            return null;
        }
        return toSolveCandidate("stage4-pool", solution, demands, false);
    }

    /**
     * 复用同源 Stage3 基线，仅运行渐进式 Stage4 压组（供超大组合池 |P| > 50,000 兜底）。
     */
    public SolveCandidate refineStage4FromStage3Baseline(
            List<PatternCandidate> fullPatterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> stage3Baseline,
            int seed) {
        SolverParameters seededParams = params.copy();
        seededParams.setALayerScipSeed(seed);
        seededParams.sanitize();
        LegacyOrderPatternSelectionSolver legacySolver = new LegacyOrderPatternSelectionSolver(seededParams);
        Map<PatternCandidate, Integer> solution = legacySolver.refineStage4FromStage3Baseline(
                fullPatterns,
                demands,
                allowOverSet,
                stage3Baseline,
                System.currentTimeMillis() + seededParams.getTimeoutMs());
        if (solution == null || solution.isEmpty()) {
            return null;
        }
        return toSolveCandidate("colgen-stage4", solution, demands, false);
    }

    private SolveCandidate toSolveCandidate(
            String name,
            Map<PatternCandidate, Integer> solution,
            Map<Integer, Integer> demands,
            boolean stage3Optimal) {
        int rolls = solution.values().stream().mapToInt(Integer::intValue).sum();
        int waste = solution.entrySet().stream()
                .mapToInt(e -> e.getKey().getRealWaste(params.getTotalWidth()) * e.getValue())
                .sum();
        int over = calculateTotalOver(solution, demands);
        return new SolveCandidate(name, new SolverResult(solution, rolls, waste, over, 0L), stage3Optimal);
    }

    private int calculateTotalOver(Map<PatternCandidate, Integer> solution, Map<Integer, Integer> demands) {
        Map<Integer, Integer> produced = new HashMap<>();
        for (Map.Entry<PatternCandidate, Integer> entry : solution.entrySet()) {
            for (Map.Entry<Integer, Integer> cut : entry.getKey().getPattern().entrySet()) {
                produced.merge(cut.getKey(), cut.getValue() * entry.getValue(), Integer::sum);
            }
        }
        int totalOver = 0;
        for (Map.Entry<Integer, Integer> demandEntry : demands.entrySet()) {
            int producedCount = produced.getOrDefault(demandEntry.getKey(), 0);
            totalOver += Math.max(0, producedCount - demandEntry.getValue());
        }
        return totalOver;
    }

    public record SolveCandidate(
            String name,
            SolverResult result,
            boolean stage3Optimal) {

        public SolveCandidate(String name, SolverResult result) {
            this(name, result, false);
        }
    }
}
