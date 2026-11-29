package changyang.cut.apsmodule.generator.NewSolver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.CuttingSolver.ALayerTask;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.mip.MultiStageMIPSolver;
import changyang.cut.apsmodule.generator.NewSolver.mip.OrToolsV2FullSpaceEnhancer;
import changyang.cut.apsmodule.generator.NewSolver.mip.PatternAlignmentContext;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolveDiagnostics;
import changyang.cut.apsmodule.generator.NewSolver.model.SolverResult;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompletePatternEnumerator;
import changyang.cut.apsmodule.solver.kernel.execution.SolverTaskExecutor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * CuttingSolver 的 A 层多起始花型筛选任务构造与并行协调器。
 */
final class ALayerSearchCoordinator {

    private static final Logger log = LoggerFactory.getLogger(ALayerSearchCoordinator.class);
    static final int[] A_LAYER_SEEDS = {1};

    private final BLayerCandidateEvaluator bLayerEvaluator;

    ALayerSearchCoordinator(BLayerCandidateEvaluator bLayerEvaluator) {
        this.bLayerEvaluator = bLayerEvaluator;
    }

    List<MultiStageMIPSolver.SolveCandidate> searchCandidates(
            List<PatternCandidate> patterns,
            List<PatternCandidate> qualityPatterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            PatternAlignmentContext alignmentContext,
            SolverParameters params,
            long aLayerDeadlineMs,
            long fastBudgetMs,
            boolean fastPreview,
            boolean quality,
            long[] baselineElapsedOut,
            long[] aLayerTasksElapsedOut,
            SolveDiagnostics[] groupDiagnosticsOut) {
        List<Map<Integer, Integer>> demandOrders = buildDemandOrders(demands);
        List<ALayerTask> aLayerTasks = buildALayerTasks(
                patterns, demandOrders, allowOverSet, alignmentContext, params, fastPreview);

        List<MultiStageMIPSolver.SolveCandidate> rawCandidates = new ArrayList<>();
        ALayerTask baselineTask = null;
        MultiStageMIPSolver.SolveCandidate baseline = null;
        long baselineStart = System.currentTimeMillis();
        if (fastPreview || quality) {
            baselineTask = new ALayerTask(
                    "fast-baseline-", patterns, demandOrders.get(0), allowOverSet,
                    A_LAYER_SEEDS[0], 0.0, 0.0, alignmentContext, true);
            baseline = solveALayerTask(baselineTask, params, aLayerDeadlineMs, fastBudgetMs);
            if (baseline != null) {
                rawCandidates.add(baseline);
                log.info("FAST baseline established before quality search: {}", baseline.name());
            } else {
                log.warn("FAST baseline could not be established; quality candidates continue");
            }
        }
        baselineElapsedOut[0] = System.currentTimeMillis() - baselineStart;

        // 若处于默认 QUALITY 路径且全量合法花型空间可控（<= 50,000 列），直接交由 OR-Tools v2 全空间增强通道
        // （内置极速基线消元 + L1 精确证明 + 小池证最优 / 全空间 IR-L1），跳过冗余的旧列生成大池 Phase4B/4C 以节省 5~14s。
        CompactPatternSpace prebuiltFullSpace = null;
        boolean skipLegacyALayerTasks = false;
        if (quality && !fastPreview && fullSpaceV2Enabled() && baseline != null
                && isDefaultSingleUnpenalizedTask(aLayerTasks)) {
            prebuiltFullSpace = OrToolsV2FullSpaceEnhancer.enumerateForBaseline(
                    params, demands, allowOverSet, baseline.result().getSolution());
            if (prebuiltFullSpace.isComplete() && prebuiltFullSpace.patternCount() > 0) {
                skipLegacyALayerTasks = true;
                log.info("Full-space v2 covers all {} legal patterns; skipping redundant legacy Phase4B/4C",
                        prebuiltFullSpace.patternCount());
            }
        }

        long aLayerTasksStart = System.currentTimeMillis();
        if (!aLayerTasks.isEmpty() && !skipLegacyALayerTasks) {
            try (SolverTaskExecutor executor = bLayerEvaluator.createTaskExecutor(
                    "a-layer", "cutting.parallel.aLayer.enabled",
                    "cutting.parallel.aLayer.threads", aLayerTasks.size())) {
                bLayerEvaluator.logParallelStage("A-layer quality search", executor, aLayerTasks.size());
                final ALayerTask establishedBaselineTask = baselineTask;
                final MultiStageMIPSolver.SolveCandidate establishedBaseline = baseline;
                final boolean hasBaseline = establishedBaseline != null;
                final ALayerTask firstTask = aLayerTasks.get(0);
                rawCandidates.addAll(executor.mapOrdered(aLayerTasks,
                                task -> {
                                    boolean budgetExhausted = hasBaseline && aLayerDeadlineMs != Long.MAX_VALUE
                                            && System.currentTimeMillis() >= aLayerDeadlineMs;
                                    if (budgetExhausted) {
                                        // 首条 QUALITY 任务允许保底完成一次快速 Stage4 基线消元，防止短时限下 QUALITY 跳过消元导致组数劣于 FAST
                                        if (task == firstTask && quality && establishedBaseline.result().getPatternCount() > 2) {
                                            long fallbackDeadline = System.currentTimeMillis() + 1_500L;
                                            return solveALayerStage4FromBaseline(
                                                    task, establishedBaseline, params, fallbackDeadline);
                                        }
                                        log.info("Skipping A-layer task {} because A-layer budget is exhausted",
                                                task.namePrefix());
                                        return null;
                                    }
                                    if (hasBaseline && canReuseBaselineStage3(
                                            task, establishedBaselineTask, establishedBaseline)) {
                                        return solveALayerStage4FromBaseline(
                                                task, establishedBaseline, params, aLayerDeadlineMs);
                                    }
                                    return solveALayerTask(task, params, aLayerDeadlineMs, fastBudgetMs);
                                }).stream()
                        .filter(Objects::nonNull)
                        .toList());
            }
        }
        aLayerTasksElapsedOut[0] = System.currentTimeMillis() - aLayerTasksStart;
        if (completePatternQualityEnabled() && baseline != null) {
            MultiStageMIPSolver.SolveCandidate completeRefinement =
                    solveCompletePatternRefinement(
                            qualityPatterns,
                            demands,
                            allowOverSet,
                            baseline,
                            params,
                            alignmentContext);
            if (completeRefinement != null) {
                rawCandidates.add(completeRefinement);
            } else {
                log.warn("Complete-pattern Stage4 refinement unavailable; keeping baseline candidates");
            }
        }

        // OR-Tools 1D v2 全空间理论增强：L1 全局最小车数下界证明 + 中小规模精确证最优 + 中大规模 IR-L1 稀疏发现
        if (quality && !fastPreview && fullSpaceV2Enabled() && !rawCandidates.isEmpty()) {
            MultiStageMIPSolver.SolveCandidate currentBest = pickBestCandidate(rawCandidates);
            if (currentBest != null) {
                long rawRemaining = aLayerDeadlineMs == Long.MAX_VALUE
                        ? Math.max(8_000L, Math.min(20_000L, params.getTimeoutMs() / 2))
                        : (aLayerDeadlineMs - System.currentTimeMillis());
                // 若跳过了老 Phase4A/B/C，即使短时限紧张也必须保底执行基线内消元与 L1 证明，防止 QUALITY 组数劣于 FAST
                if (skipLegacyALayerTasks || aLayerDeadlineMs == Long.MAX_VALUE || rawRemaining >= 1_200L) {
                    long remainingForV2 = Math.max(1_500L, rawRemaining);
                    SolverParameters v2Params = params.copy();
                    v2Params.setALayerScipSeed(A_LAYER_SEEDS[0]);
                    v2Params.setALayerAlignmentLambda(0.0);
                    v2Params.sanitize();
                    OrToolsV2FullSpaceEnhancer.EnhancementOutcome outcome = OrToolsV2FullSpaceEnhancer.enhance(
                            v2Params, alignmentContext, demands, allowOverSet,
                            currentBest.result().getSolution(), prebuiltFullSpace, remainingForV2);
                    if (groupDiagnosticsOut != null && groupDiagnosticsOut.length > 0) {
                        groupDiagnosticsOut[0] = outcome.diagnostics();
                    }
                    if (outcome.improved() && outcome.solution() != null && !outcome.solution().isEmpty()) {
                        Map<PatternCandidate, Integer> sol = outcome.solution();
                        int rolls = sol.values().stream().mapToInt(Integer::intValue).sum();
                        int waste = sol.entrySet().stream()
                                .mapToInt(e -> e.getKey().getRealWaste(params.getTotalWidth()) * e.getValue())
                                .sum();
                        int over = calculateTotalOver(sol, demands);
                        rawCandidates.add(new MultiStageMIPSolver.SolveCandidate(
                                "v2-" + outcome.diagnostics().channel().toLowerCase(),
                                new SolverResult(sol, rolls, waste, over, outcome.diagnostics().elapsedMs()),
                                true));
                    }
                }
            }
        } else if (groupDiagnosticsOut != null && groupDiagnosticsOut.length > 0) {
            groupDiagnosticsOut[0] = SolveDiagnostics.none(fastPreview ? "FAST_PREVIEW" : "COLGEN_ONLY", 0L);
        }

        List<MultiStageMIPSolver.SolveCandidate> solveCandidates = new ArrayList<>();
        Set<String> seenCandidateSigs = new HashSet<>();
        for (MultiStageMIPSolver.SolveCandidate candidate : rawCandidates) {
            String sig = solutionSignature(candidate.result().getSolution());
            if (seenCandidateSigs.add(sig)) {
                solveCandidates.add(candidate);
            }
        }
        return solveCandidates;
    }

    static boolean fullSpaceV2Enabled() {
        return SolverRuntimeProperties.getBoolean("cutting.fullSpace.enabled", true);
    }

    private static boolean isDefaultSingleUnpenalizedTask(List<ALayerTask> tasks) {
        if (tasks == null || tasks.size() != 1) {
            return false;
        }
        ALayerTask only = tasks.get(0);
        return only.parityPenalty() <= 0.0 && only.alignmentLambda() <= 0.0;
    }

    private static MultiStageMIPSolver.SolveCandidate pickBestCandidate(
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

    private static boolean isStrictlyBetterCandidate(SolverResult a, SolverResult b) {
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

    private List<ALayerTask> buildALayerTasks(
            List<PatternCandidate> patterns,
            List<Map<Integer, Integer>> demandOrders,
            Set<Integer> allowOverSet,
            PatternAlignmentContext alignmentContext,
            SolverParameters params,
            boolean fastPreview) {
        List<ALayerTask> aLayerTasks = new ArrayList<>();
        if (fastPreview) {
            return aLayerTasks;
        }
        double[] alignmentLambdas = aLayerAlignmentLambdas();
        int nestedWidthCap = nestedWidthCandidateCap(params);
        for (int orderIdx = 0; orderIdx < demandOrders.size(); orderIdx++) {
            Map<Integer, Integer> orderedDemands = demandOrders.get(orderIdx);
            List<ALayerTask> orderTasks = new ArrayList<>();
            double[] parityPenalties = aLayerParityPenalties();
            for (int seed : A_LAYER_SEEDS) {
                for (double alignmentLambda : alignmentLambdas) {
                    for (double parityPenalty : parityPenalties) {
                        orderTasks.add(new ALayerTask(
                                "o" + orderIdx + "-s" + seed + "-a"
                                        + formatLambda(alignmentLambda)
                                        + "-p" + formatLambda(parityPenalty) + "-",
                                patterns,
                                orderedDemands,
                                allowOverSet,
                                seed,
                                alignmentLambda,
                                parityPenalty,
                                alignmentContext,
                                false));
                    }
                }
            }
            aLayerTasks.addAll(orderTasks);
        }
        if (nestedWidthCap >= params.getMinRollWidth()) {
            List<PatternCandidate> nestedPatterns = patterns.stream()
                    .filter(pattern -> pattern.getRollWidth() <= nestedWidthCap)
                    .toList();
            if (!nestedPatterns.isEmpty()) {
                double[] parityPenalties = aLayerParityPenalties();
                double nestedParity = parityPenalties[parityPenalties.length - 1];
                aLayerTasks.add(new ALayerTask(
                        "nested-w" + nestedWidthCap + "-p"
                                + formatLambda(nestedParity) + "-",
                        nestedPatterns,
                        demandOrders.get(0),
                        allowOverSet,
                        A_LAYER_SEEDS[0],
                        0.0,
                        nestedParity,
                        alignmentContext,
                        false));
            }
        }
        return aLayerTasks;
    }

    static boolean canReuseBaselineStage3(
            ALayerTask task,
            ALayerTask baselineTask,
            MultiStageMIPSolver.SolveCandidate baseline) {
        if (task == null || baselineTask == null || baseline == null
                || task.fastBaselineCandidate() || !baseline.stage3Optimal()) {
            return false;
        }
        return task.seed() == baselineTask.seed()
                && task.patterns().equals(baselineTask.patterns())
                && task.demands().equals(baselineTask.demands())
                && new ArrayList<>(task.demands().keySet())
                        .equals(new ArrayList<>(baselineTask.demands().keySet()))
                && task.allowOverWidths().equals(baselineTask.allowOverWidths());
    }

    private MultiStageMIPSolver.SolveCandidate solveALayerStage4FromBaseline(
            ALayerTask task,
            MultiStageMIPSolver.SolveCandidate baseline,
            SolverParameters params,
            long deadlineMs) {
        try {
            SolverParameters taskParams = params.copy();
            if (deadlineMs != Long.MAX_VALUE) {
                long remainingMs = Math.max(500L, deadlineMs - System.currentTimeMillis());
                taskParams.setTimeoutMs(Math.min(taskParams.getTimeoutMs(), remainingMs));
            }
            Map<String, String> taskOverrides = new HashMap<>();
            taskOverrides.put("cutting.aLayerParityPenalty",
                    Double.toString(task.parityPenalty()));
            MultiStageMIPSolver.SolveCandidate refined = SolverRuntimeProperties.withOverrides(
                    taskOverrides,
                    () -> new MultiStageMIPSolver(taskParams).refineStage4FromStage3Baseline(
                            new ArrayList<>(task.patterns()),
                            task.demands(),
                            task.allowOverWidths(),
                            baseline.result().getSolution(),
                            task.seed(),
                            task.alignmentLambda(),
                            task.alignmentContext()));
            return refined == null
                    ? null
                    : new MultiStageMIPSolver.SolveCandidate(
                            task.namePrefix() + refined.name(), refined.result());
        } catch (RuntimeException e) {
            log.warn("A-layer Stage4-from-baseline task {} failed; remaining candidates continue",
                    task.namePrefix(), e);
            return null;
        }
    }

    private MultiStageMIPSolver.SolveCandidate solveALayerTask(
            ALayerTask task, SolverParameters params, long deadlineMs, long fastBudgetMs) {
        try {
            SolverParameters taskParams = params.copy();
            if (deadlineMs != Long.MAX_VALUE) {
                long remainingMs = Math.max(500L, deadlineMs - System.currentTimeMillis());
                taskParams.setTimeoutMs(Math.min(taskParams.getTimeoutMs(), remainingMs));
            }
            if (task.fastBaselineCandidate()) {
                taskParams.setTimeoutMs(Math.min(taskParams.getTimeoutMs(), fastBudgetMs));
            }
            Map<String, String> taskOverrides = new HashMap<>();
            taskOverrides.put("cutting.aLayerParityPenalty",
                    Double.toString(task.parityPenalty()));
            if (task.fastBaselineCandidate()) {
                taskOverrides.put("cutting.fast.preview", "true");
            }
            MultiStageMIPSolver.SolveCandidate primary = SolverRuntimeProperties.withOverrides(
                    taskOverrides,
                    () -> new MultiStageMIPSolver(taskParams).solvePrimaryOnly(
                            new ArrayList<>(task.patterns()),
                            task.demands(),
                            task.allowOverWidths(),
                            task.seed(),
                            task.alignmentLambda(),
                            task.alignmentContext()));
            return primary == null
                    ? null
                    : new MultiStageMIPSolver.SolveCandidate(
                            task.namePrefix() + primary.name(),
                            primary.result(),
                            primary.stage3Optimal());
        } catch (RuntimeException e) {
            log.warn("A-layer task {} failed; remaining candidates continue",
                    task.namePrefix(), e);
            return null;
        }
    }

    private MultiStageMIPSolver.SolveCandidate solveCompletePatternRefinement(
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            MultiStageMIPSolver.SolveCandidate baseline,
            SolverParameters params,
            PatternAlignmentContext alignmentContext) {
        try {
            SolverParameters taskParams = params.copy();
            double[] parityPenalties = aLayerParityPenalties();
            double parityPenalty = parityPenalties[parityPenalties.length - 1];
            return SolverRuntimeProperties.withOverrides(
                    Map.of("cutting.aLayerParityPenalty", Double.toString(parityPenalty)),
                    () -> new MultiStageMIPSolver(taskParams).refinePrimaryWithPatterns(
                            new ArrayList<>(patterns),
                            demands,
                            allowOverSet,
                            baseline.result().getSolution(),
                            A_LAYER_SEEDS[0],
                            0.0,
                            alignmentContext));
        } catch (RuntimeException e) {
            log.warn("Complete-pattern Stage4 refinement failed; keeping baseline candidates", e);
            return null;
        }
    }

    Set<Integer> buildAllowOverSet(Map<Integer, Integer> demands, SolverParameters params) {
        List<Map.Entry<Integer, Integer>> sorted = demands.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .collect(Collectors.toList());

        Set<Integer> allowOverSet = new HashSet<>();
        for (int i = 0; i < Math.min(params.getTopK(), sorted.size()); i++) {
            allowOverSet.add(sorted.get(i).getKey());
        }
        allowOverSet.addAll(params.getForceAllowOverWidths());
        return allowOverSet;
    }

    private List<Map<Integer, Integer>> buildDemandOrders(Map<Integer, Integer> demands) {
        List<Map.Entry<Integer, Integer>> entries = new ArrayList<>(demands.entrySet());
        List<Map<Integer, Integer>> orders = new ArrayList<>();
        orders.add(toOrderedMap(entries, Comparator.comparingInt(Map.Entry::getKey)));
        if (candidateOrderCount() <= 1) {
            return orders;
        }
        orders.add(toOrderedMap(entries, Comparator
                .comparingInt((Map.Entry<Integer, Integer> e) -> e.getValue()).reversed()
                .thenComparingInt(Map.Entry::getKey)));
        orders.add(toOrderedMap(entries, Comparator
                .comparingInt((Map.Entry<Integer, Integer> e) -> e.getKey()).reversed()));
        orders.add(toOrderedMap(entries, Comparator
                .comparingInt((Map.Entry<Integer, Integer> e) -> e.getValue())
                .thenComparingInt(Map.Entry::getKey)));
        int wanted = Math.min(candidateOrderCount(), orders.size());
        return new ArrayList<>(orders.subList(0, wanted));
    }

    private int candidateOrderCount() {
        String raw = SolverRuntimeProperties.get("cutting.candidateOrders");
        if (raw != null && !raw.isBlank()) {
            try {
                return Math.max(1, Integer.parseInt(raw.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return 1;
    }

    static boolean completePatternQualityEnabled() {
        return SolverRuntimeProperties.isQualityMode()
                && SolverRuntimeProperties.getBoolean("cutting.completePatterns.enabled", false);
    }

    static int completePatternMaxDistinctWidths() {
        return Math.max(1, SolverRuntimeProperties.getInt(
                "cutting.completePatterns.maxDistinctWidths", 5));
    }

    List<PatternCandidate> buildQualityPatternPool(
            List<PatternCandidate> baselinePatterns,
            Map<Integer, Integer> demands,
            SolverParameters params) {
        if (!completePatternQualityEnabled()) {
            return baselinePatterns;
        }

        long startedAt = System.currentTimeMillis();
        List<PatternCandidate> completePatterns = new CompletePatternEnumerator(
                params, completePatternMaxDistinctWidths()).generate(demands);
        Map<String, PatternCandidate> merged = new TreeMap<>();
        for (PatternCandidate pattern : baselinePatterns) {
            merged.putIfAbsent(pattern.signature(), pattern);
        }
        for (PatternCandidate pattern : completePatterns) {
            merged.putIfAbsent(pattern.signature(), pattern);
        }
        List<PatternCandidate> qualityPatterns = new ArrayList<>(merged.values());
        log.info("Complete-pattern quality pool enabled: baseline={}, complete={}, merged={}, elapsedMs={}",
                baselinePatterns.size(),
                completePatterns.size(),
                qualityPatterns.size(),
                System.currentTimeMillis() - startedAt);
        return qualityPatterns;
    }

    static int nestedWidthCandidateCap(SolverParameters params) {
        String configuredSteps = SolverRuntimeProperties.get("cutting.nestedWidthCandidateSteps");
        int stepSize = Math.max(1, params.getStepSize());
        int defaultSteps = SolverRuntimeProperties.isQualityMode()
                && Math.floorMod(params.getMaxRollWidth(), 100) == stepSize
                ? 1
                : 0;
        int steps = configuredSteps == null || configuredSteps.isBlank()
                ? defaultSteps
                : Math.max(0, SolverRuntimeProperties.getInt(
                        "cutting.nestedWidthCandidateSteps", defaultSteps));
        return steps == 0
                ? -1
                : params.getMaxRollWidth() - steps * stepSize;
    }

    static double[] aLayerParityPenalties() {
        String raw = SolverRuntimeProperties.get("cutting.aLayerParityPenalties");
        if (raw == null || raw.isBlank()) {
            return SolverRuntimeProperties.isQualityMode()
                    ? new double[] {0.0, 0.1}
                    : new double[] {0.0};
        }
        LinkedHashSet<Double> values = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                double value = Double.parseDouble(trimmed);
                if (!Double.isNaN(value) && value >= 0.0) {
                    values.add(value);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (values.isEmpty()) {
            values.add(0.0);
        }
        double[] result = new double[values.size()];
        int i = 0;
        for (double value : values) {
            result[i++] = value;
        }
        return result;
    }

    private double[] aLayerAlignmentLambdas() {
        String raw = SolverRuntimeProperties.get("cutting.aLayerAlignmentLambdas", "0");
        LinkedHashSet<Double> values = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                double value = Double.parseDouble(trimmed);
                if (!Double.isNaN(value) && value >= 0.0) {
                    values.add(value);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (values.isEmpty()) {
            values.add(0.0);
        }
        double[] result = new double[values.size()];
        int i = 0;
        for (double value : values) {
            result[i++] = value;
        }
        return result;
    }

    private String formatLambda(double value) {
        if (Math.rint(value) == value) {
            return Long.toString(Math.round(value));
        }
        return Double.toString(value).replace('.', 'p');
    }

    private Map<Integer, Integer> toOrderedMap(List<Map.Entry<Integer, Integer>> entries,
            Comparator<Map.Entry<Integer, Integer>> comparator) {
        Map<Integer, Integer> ordered = new LinkedHashMap<>();
        entries.stream().sorted(comparator).forEach(e -> ordered.put(e.getKey(), e.getValue()));
        return ordered;
    }

    private String solutionSignature(Map<PatternCandidate, Integer> solution) {
        return solution.entrySet().stream()
                .map(e -> e.getKey().signature() + "x" + e.getValue())
                .sorted()
                .collect(Collectors.joining("|"));
    }
}
