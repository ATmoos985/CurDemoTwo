package changyang.cut.apsmodule.generator.NewSolver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.mip.MultiStageMIPSolver;
import changyang.cut.apsmodule.generator.NewSolver.mip.OrToolsV2FullSpaceEnhancer;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolveDiagnostics;
import changyang.cut.apsmodule.generator.NewSolver.model.SolverResult;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A 层核心协调器：建立 FAST 基线 → 全空间可控时直走 OR-Tools v2 增强通道 → 超大组合池回退 ColGen 渐进压组。
 */
final class ALayerSearchCoordinator {

    private static final Logger log = LoggerFactory.getLogger(ALayerSearchCoordinator.class);
    static final int DEFAULT_SCIP_SEED = 1;

    ALayerSearchCoordinator() {
    }

    List<MultiStageMIPSolver.SolveCandidate> searchCandidates(
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            SolverParameters params,
            long aLayerDeadlineMs,
            long fastBudgetMs,
            boolean fastPreview,
            boolean quality,
            long[] baselineElapsedOut,
            long[] fallbackElapsedOut,
            SolveDiagnostics[] groupDiagnosticsOut) {
        Map<Integer, Integer> orderedDemands = new LinkedHashMap<>();
        demands.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> orderedDemands.put(e.getKey(), e.getValue()));

        List<MultiStageMIPSolver.SolveCandidate> rawCandidates = new ArrayList<>();
        long baselineStart = System.currentTimeMillis();
        MultiStageMIPSolver.SolveCandidate baseline = solveBaseline(
                patterns, orderedDemands, allowOverSet, params, aLayerDeadlineMs, fastBudgetMs, true);
        if (baseline != null) {
            rawCandidates.add(baseline);
            log.info("FAST baseline established: {}", baseline.name());
        } else {
            log.warn("FAST baseline could not be established");
        }
        baselineElapsedOut[0] = System.currentTimeMillis() - baselineStart;

        if (fastPreview || !quality) {
            setDiagnostics(groupDiagnosticsOut, SolveDiagnostics.none(fastPreview ? "FAST_PREVIEW" : "COLGEN_ONLY", 0L));
            return deduplicateCandidates(rawCandidates);
        }

        // 1. 预判全量合法花型空间是否在 v2 承载上限内（默认 <= 50,000 列）
        CompactPatternSpace prebuiltFullSpace = null;
        boolean fullSpaceCoversAll = false;
        if (fullSpaceV2Enabled() && baseline != null) {
            prebuiltFullSpace = OrToolsV2FullSpaceEnhancer.enumerateForBaseline(
                    params, orderedDemands, allowOverSet, baseline.result().getSolution());
            if (prebuiltFullSpace.isComplete() && prebuiltFullSpace.patternCount() > 0) {
                fullSpaceCoversAll = true;
                log.info("Full-space v2 covers all {} legal patterns; skipping legacy colgen Stage4",
                        prebuiltFullSpace.patternCount());
            }
        }

        // 2. 超大组合池（|P| > 50,000）或显式禁用 fullSpace 时，回退列生成渐进 Stage4 兜底
        long fallbackStart = System.currentTimeMillis();
        if (!fullSpaceCoversAll) {
            MultiStageMIPSolver.SolveCandidate colgenFallback = solveColgenQualityFallback(
                    patterns, orderedDemands, allowOverSet, baseline, params, aLayerDeadlineMs, fastBudgetMs);
            if (colgenFallback != null) {
                rawCandidates.add(colgenFallback);
            }
        }
        fallbackElapsedOut[0] = System.currentTimeMillis() - fallbackStart;

        // 3. OR-Tools v2 全空间增强：基线消元 + L1 全局车数下界证明 + 小池 SCIP 精确压组 / 中大池 IR-L1 稀疏压组
        if (fullSpaceV2Enabled() && !rawCandidates.isEmpty()) {
            MultiStageMIPSolver.SolveCandidate currentBest = pickBestCandidate(rawCandidates);
            if (currentBest != null) {
                long rawRemaining = aLayerDeadlineMs == Long.MAX_VALUE
                        ? Math.max(8_000L, Math.min(20_000L, params.getTimeoutMs() / 2))
                        : (aLayerDeadlineMs - System.currentTimeMillis());
                if (fullSpaceCoversAll || aLayerDeadlineMs == Long.MAX_VALUE || rawRemaining >= 1_200L) {
                    long remainingForV2 = Math.max(1_500L, rawRemaining);
                    SolverParameters v2Params = params.copy();
                    v2Params.setALayerScipSeed(DEFAULT_SCIP_SEED);
                    v2Params.sanitize();
                    OrToolsV2FullSpaceEnhancer.EnhancementOutcome outcome = OrToolsV2FullSpaceEnhancer.enhance(
                            v2Params, orderedDemands, allowOverSet,
                            currentBest.result().getSolution(), prebuiltFullSpace, remainingForV2);
                    setDiagnostics(groupDiagnosticsOut, outcome.diagnostics());
                    if (outcome.improved() && outcome.solution() != null && !outcome.solution().isEmpty()) {
                        Map<PatternCandidate, Integer> sol = outcome.solution();
                        int rolls = sol.values().stream().mapToInt(Integer::intValue).sum();
                        int waste = sol.entrySet().stream()
                                .mapToInt(e -> e.getKey().getRealWaste(params.getTotalWidth()) * e.getValue())
                                .sum();
                        int over = calculateTotalOver(sol, orderedDemands);
                        rawCandidates.add(new MultiStageMIPSolver.SolveCandidate(
                                "v2-" + outcome.diagnostics().channel().toLowerCase(),
                                new SolverResult(sol, rolls, waste, over, outcome.diagnostics().elapsedMs()),
                                true));
                    }
                }
            }
        } else {
            setDiagnostics(groupDiagnosticsOut, SolveDiagnostics.none("COLGEN_ONLY", 0L));
        }

        return deduplicateCandidates(rawCandidates);
    }

    static boolean fullSpaceV2Enabled() {
        return SolverRuntimeProperties.getBoolean("cutting.fullSpace.enabled", true);
    }

    Set<Integer> buildAllowOverSet(Map<Integer, Integer> demands, SolverParameters params) {
        List<Map.Entry<Integer, Integer>> sorted = demands.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .toList();
        Set<Integer> allowOverSet = new HashSet<>();
        for (int i = 0; i < Math.min(params.getTopK(), sorted.size()); i++) {
            allowOverSet.add(sorted.get(i).getKey());
        }
        allowOverSet.addAll(params.getForceAllowOverWidths());
        return allowOverSet;
    }

    private MultiStageMIPSolver.SolveCandidate solveBaseline(
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            SolverParameters params,
            long deadlineMs,
            long fastBudgetMs,
            boolean fastBaselineMode) {
        try {
            SolverParameters taskParams = params.copy();
            if (deadlineMs != Long.MAX_VALUE) {
                long remainingMs = Math.max(500L, deadlineMs - System.currentTimeMillis());
                taskParams.setTimeoutMs(Math.min(taskParams.getTimeoutMs(), remainingMs));
            }
            if (fastBaselineMode) {
                taskParams.setTimeoutMs(Math.min(taskParams.getTimeoutMs(), fastBudgetMs));
            }
            Map<String, String> overrides = fastBaselineMode
                    ? Map.of("cutting.fast.preview", "true")
                    : Map.of();
            MultiStageMIPSolver.SolveCandidate primary = SolverRuntimeProperties.withOverrides(
                    overrides,
                    () -> new MultiStageMIPSolver(taskParams).solvePrimaryOnly(
                            new ArrayList<>(patterns), demands, allowOverSet, DEFAULT_SCIP_SEED));
            if (primary == null) {
                return null;
            }
            String prefix = fastBaselineMode ? "fast-baseline-" : "colgen-";
            return new MultiStageMIPSolver.SolveCandidate(
                    prefix + primary.name(), primary.result(), primary.stage3Optimal());
        } catch (RuntimeException e) {
            log.warn("A-layer baseline solve failed", e);
            return null;
        }
    }

    private MultiStageMIPSolver.SolveCandidate solveColgenQualityFallback(
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            MultiStageMIPSolver.SolveCandidate baseline,
            SolverParameters params,
            long aLayerDeadlineMs,
            long fastBudgetMs) {
        if (baseline == null) {
            return solveBaseline(patterns, demands, allowOverSet, params, aLayerDeadlineMs, fastBudgetMs, false);
        }
        long effectiveDeadline = aLayerDeadlineMs;
        if (effectiveDeadline != Long.MAX_VALUE && System.currentTimeMillis() >= effectiveDeadline) {
            if (baseline.result().getPatternCount() <= 2) {
                return null;
            }
            effectiveDeadline = System.currentTimeMillis() + 1_500L;
        }
        if (baseline.stage3Optimal()) {
            try {
                SolverParameters taskParams = params.copy();
                if (effectiveDeadline != Long.MAX_VALUE) {
                    long remainingMs = Math.max(500L, effectiveDeadline - System.currentTimeMillis());
                    taskParams.setTimeoutMs(Math.min(taskParams.getTimeoutMs(), remainingMs));
                }
                return new MultiStageMIPSolver(taskParams).refineStage4FromStage3Baseline(
                        new ArrayList<>(patterns),
                        demands,
                        allowOverSet,
                        baseline.result().getSolution(),
                        DEFAULT_SCIP_SEED);
            } catch (RuntimeException e) {
                log.warn("ColGen Stage4-from-baseline fallback failed; keeping baseline", e);
                return null;
            }
        }
        return solveBaseline(patterns, demands, allowOverSet, params, effectiveDeadline, fastBudgetMs, false);
    }

    static MultiStageMIPSolver.SolveCandidate pickBestCandidate(
            List<MultiStageMIPSolver.SolveCandidate> candidates) {
        MultiStageMIPSolver.SolveCandidate best = null;
        for (MultiStageMIPSolver.SolveCandidate c : candidates) {
            if (c == null || c.result() == null || !c.result().isSuccess()) {
                continue;
            }
            if (best == null || isStrictlyBetterCandidate(c.result(), best.result())) {
                best = c;
            }
        }
        return best;
    }

    static boolean isStrictlyBetterCandidate(SolverResult a, SolverResult b) {
        if (a.getTotalOverProduction() != b.getTotalOverProduction()) {
            return a.getTotalOverProduction() < b.getTotalOverProduction();
        }
        if (a.getTotalRolls() != b.getTotalRolls()) {
            return a.getTotalRolls() < b.getTotalRolls();
        }
        if (a.getTotalWaste() != b.getTotalWaste()) {
            return a.getTotalWaste() < b.getTotalWaste();
        }
        return a.getPatternCount() < b.getPatternCount();
    }

    private static List<MultiStageMIPSolver.SolveCandidate> deduplicateCandidates(
            List<MultiStageMIPSolver.SolveCandidate> rawCandidates) {
        List<MultiStageMIPSolver.SolveCandidate> unique = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (MultiStageMIPSolver.SolveCandidate candidate : rawCandidates) {
            if (candidate == null || candidate.result() == null || !candidate.result().isSuccess()) {
                continue;
            }
            String sig = solutionSignature(candidate.result().getSolution());
            if (seen.add(sig)) {
                unique.add(candidate);
            }
        }
        return unique;
    }

    private static void setDiagnostics(SolveDiagnostics[] out, SolveDiagnostics value) {
        if (out != null && out.length > 0) {
            out[0] = value;
        }
    }

    private static int calculateTotalOver(Map<PatternCandidate, Integer> solution, Map<Integer, Integer> demands) {
        Map<Integer, Integer> produced = new HashMap<>();
        for (Map.Entry<PatternCandidate, Integer> entry : solution.entrySet()) {
            for (Map.Entry<Integer, Integer> cut : entry.getKey().getPattern().entrySet()) {
                produced.merge(cut.getKey(), cut.getValue() * entry.getValue(), Integer::sum);
            }
        }
        int totalOver = 0;
        for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
            totalOver += Math.max(0, produced.getOrDefault(d.getKey(), 0) - d.getValue());
        }
        return totalOver;
    }

    private static String solutionSignature(Map<PatternCandidate, Integer> solution) {
        return solution.entrySet().stream()
                .map(e -> e.getKey().signature() + "x" + e.getValue())
                .sorted()
                .collect(Collectors.joining("|"));
    }
}
