package changyang.cut.apsmodule.generator.NewSolver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.colgen.ColumnGenerationSolver;
import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.mip.MultiStageMIPSolver;
import changyang.cut.apsmodule.generator.NewSolver.mip.OrToolsV2FullSpaceEnhancer;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolveDiagnostics;
import changyang.cut.apsmodule.generator.NewSolver.model.SolverResult;
import changyang.cut.apsmodule.generator.NewSolver.output.InstructionConverter;
import changyang.cut.apsmodule.generator.NewSolver.pattern.PatternGenerator;
import changyang.cut.apsmodule.generator.NewSolver.report.SolveReportWriter;
import changyang.cut.apsmodule.service.CuttingInstruction;
import changyang.cut.apsmodule.service.SolverConfig;
import changyang.cut.apsmodule.service.SolverOrderItem;
import changyang.cut.apsmodule.solver.CuttingSolverAlgorithm;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * OR-Tools 一维分切核心统一入口（列生成基线 + v2 全空间 L1/小池精确/IR-L1 + 确定性订单分配）。
 */
public class CuttingSolver implements CuttingSolverAlgorithm {

    private static final Logger log = LoggerFactory.getLogger(CuttingSolver.class);

    private final SolverParameters baseParams;
    private final ALayerSearchCoordinator aLayerCoordinator = new ALayerSearchCoordinator();
    private volatile SolveDiagnostics lastSolveDiagnostics = SolveDiagnostics.none("NONE", 0L);

    public CuttingSolver() {
        this(SolverParameters.createDefault());
    }

    public CuttingSolver(SolverParameters params) {
        this.baseParams = (params == null ? SolverParameters.createDefault() : params.copy());
        this.baseParams.sanitize();
        OrToolsNativeLoader.ensureLoaded();
    }

    @Override
    public boolean supports(SolverConfig config) {
        return config.isUseNewSolver();
    }

    @Override
    public List<CuttingInstruction> solve(List<SolverOrderItem> items, SolverConfig config) {
        log.info("\n========== NewSolver START ==========");
        long startTime = System.currentTimeMillis();

        SolverParameters params = baseParams.copy();
        params.mergeFrom(config);
        log.debug("Params: {}", params);

        PatternGenerator patternGenerator = new PatternGenerator(params);
        ColumnGenerationSolver colGenSolver = new ColumnGenerationSolver(params);
        InstructionConverter instructionConverter = new InstructionConverter(params);

        Map<String, List<SolverOrderItem>> groups = items.stream()
                .collect(Collectors.groupingBy(
                        SolverOrderItem::getGroupKey,
                        TreeMap::new,
                        Collectors.toList()));
        long fastBudget = fastBudgetMs();
        long fastDeadlineMs = fastPreviewMode() ? startTime + fastBudget : Long.MAX_VALUE;
        long qualityBudget = qualityBudgetMs();
        long qualityDeadlineMs = qualityMode() && qualityBudget > 0L
                ? startTime + qualityBudget
                : Long.MAX_VALUE;

        log.info("Group count: {}", groups.size());

        List<CuttingInstruction> allInstructions = new ArrayList<>();
        List<SolveDiagnostics> groupDiagnostics = new ArrayList<>(groups.size());
        boolean anyGroupFailed = false;

        try (SolveReportWriter report = SolveReportWriter.create()) {
            if (!"disabled".equals(report.getFilePath())) {
                log.info("Solve report: {}", report.getFilePath());
            }

            int totalGroups = groups.size();
            int groupIndex = 0;
            for (Map.Entry<String, List<SolverOrderItem>> group : groups.entrySet()) {
                String groupKey = group.getKey();
                List<SolverOrderItem> groupItems = group.getValue();
                long groupStart = System.currentTimeMillis();
                int groupsRemaining = Math.max(1, totalGroups - groupIndex++);
                long groupDeadlineMs = fastPreviewMode()
                        ? allocateGroupDeadline(fastDeadlineMs, groupsRemaining)
                        : allocateGroupDeadline(qualityDeadlineMs, groupsRemaining);
                long aLayerDeadlineMs = fastPreviewMode()
                        ? groupDeadlineMs
                        : allocateQualityALayerDeadline(groupDeadlineMs);

                log.info("--- Processing group: {} ({} items) ---", groupKey, groupItems.size());

                Map<Integer, Integer> demands = new TreeMap<>();
                for (SolverOrderItem item : groupItems) {
                    demands.merge(item.getWidth(), item.getDemand(), Integer::sum);
                }

                Set<Integer> allowOverSet = aLayerCoordinator.buildAllowOverSet(demands, params);
                report.beginGroup(groupKey, groupItems, demands, allowOverSet, totalGroups);

                long colGenStart = System.currentTimeMillis();
                long colGenElapsedMs = 0L;
                long[] baselineElapsed = new long[1];
                long[] fallbackElapsed = new long[1];
                SolveDiagnostics[] groupDiagHolder = new SolveDiagnostics[1];
                List<MultiStageMIPSolver.SolveCandidate> solveCandidates;
                if (params.getMinPatternUsage() > 1) {
                    long minUsageBudget = aLayerDeadlineMs == Long.MAX_VALUE
                            ? Math.max(5_000L, params.getTimeoutMs())
                            : Math.max(2_000L, aLayerDeadlineMs - System.currentTimeMillis());
                    SolverParameters regParams = params.copy();
                    regParams.setALayerScipSeed(ALayerSearchCoordinator.DEFAULT_SCIP_SEED);
                    OrToolsV2FullSpaceEnhancer.EnhancementOutcome regOut =
                            OrToolsV2FullSpaceEnhancer.solveWithMinPatternUsage(
                                    regParams, demands, allowOverSet,
                                    params.getTotalOverCap(), 0, minUsageBudget);
                    groupDiagHolder[0] = regOut.diagnostics();
                    if (regOut.solution() != null && !regOut.solution().isEmpty()) {
                        Map<PatternCandidate, Integer> sol = regOut.solution();
                        int rolls = sol.values().stream().mapToInt(Integer::intValue).sum();
                        int waste = sol.entrySet().stream()
                                .mapToInt(e -> e.getKey().getRealWaste(params.getTotalWidth()) * e.getValue())
                                .sum();
                        int over = calculateTotalOver(sol, demands);
                        solveCandidates = List.of(new MultiStageMIPSolver.SolveCandidate(
                                "v2-min-usage",
                                new SolverResult(sol, rolls, waste, over, regOut.diagnostics().elapsedMs()),
                                true));
                    } else {
                        solveCandidates = List.of();
                    }
                } else {
                    List<PatternCandidate> patterns = patternGenerator.generate(demands);
                    patterns = colGenSolver.solve(patterns, demands, allowOverSet);
                    colGenElapsedMs = System.currentTimeMillis() - colGenStart;
                    solveCandidates = aLayerCoordinator.searchCandidates(
                            patterns, demands, allowOverSet,
                            params, aLayerDeadlineMs, fastBudget,
                            fastPreviewMode(), qualityMode(),
                            baselineElapsed, fallbackElapsed, groupDiagHolder);
                }
                if (solveCandidates.isEmpty()) {
                    log.warn("Solve failed for group: {}", groupKey);
                    anyGroupFailed = true;
                    report.writeGroupFailure(groupKey, "pattern selection returned no candidates",
                            System.currentTimeMillis() - groupStart);
                    continue;
                }

                long assignStart = System.currentTimeMillis();
                MultiStageMIPSolver.SolveCandidate bestCandidate = null;
                List<CuttingInstruction> bestInstructions = List.of();
                List<MultiStageMIPSolver.SolveCandidate> ranked = rankCandidates(solveCandidates);
                for (MultiStageMIPSolver.SolveCandidate candidate : ranked) {
                    List<CuttingInstruction> converted = instructionConverter.convert(
                            candidate.result().getSolution(), groupKey, groupItems, demands);
                    if (!converted.isEmpty()) {
                        bestCandidate = candidate;
                        bestInstructions = converted;
                        break;
                    }
                }
                long assignElapsedMs = System.currentTimeMillis() - assignStart;
                log.info("Group {} stage timings: colGen={}ms, aLayerBaseline={}ms, fallback={}ms, assign={}ms, candidates={}",
                        groupKey, colGenElapsedMs, baselineElapsed[0], fallbackElapsed[0],
                        assignElapsedMs, solveCandidates.size());

                if (bestCandidate == null) {
                    log.warn("No usable instruction plan produced for group: {}", groupKey);
                    anyGroupFailed = true;
                    report.writeGroupFailure(groupKey, "instruction conversion produced no usable plan",
                            System.currentTimeMillis() - groupStart);
                    continue;
                }
                if (groupDiagHolder[0] != null) {
                    groupDiagnostics.add(groupDiagHolder[0]);
                }

                SolverResult res = bestCandidate.result();
                log.info("Selected candidate for group {}: {} (rolls={}, patterns={}, waste={}mm, over={})",
                        groupKey, bestCandidate.name(), res.getTotalRolls(),
                        res.getPatternCount(), res.getTotalWaste(), res.getTotalOverProduction());
                report.writeGroupResult(bestCandidate.name(), res, params.getTotalWidth(),
                        System.currentTimeMillis() - groupStart);
                allInstructions.addAll(bestInstructions);
            }

            report.writeSummary(allInstructions.size());
        }

        long totalTime = System.currentTimeMillis() - startTime;
        this.lastSolveDiagnostics = aggregateDiagnostics(
                groupDiagnostics, anyGroupFailed || allInstructions.isEmpty(), totalTime);
        log.info("NewSolver DONE: elapsed={}ms, instructions={}, channel={}, backend={}, rollsLB={} (L1={}), patternsLB={} (L2={})",
                totalTime, allInstructions.size(),
                lastSolveDiagnostics.channel(), lastSolveDiagnostics.backend(),
                lastSolveDiagnostics.rollsLowerBound(), lastSolveDiagnostics.l1RollsOptimalProven(),
                lastSolveDiagnostics.patternsLowerBound(), lastSolveDiagnostics.l2PatternsOptimalProven());
        return allInstructions;
    }

    public SolveDiagnostics getLastSolveDiagnostics() {
        return lastSolveDiagnostics;
    }

    public SolverParameters getParameters() {
        return baseParams.copy();
    }

    public static boolean qualityMode() {
        return SolverRuntimeProperties.isQualityMode();
    }

    public static boolean fastPreviewMode() {
        return SolverRuntimeProperties.getBoolean("cutting.fast.preview", false);
    }

    static List<MultiStageMIPSolver.SolveCandidate> pruneDominatedCandidates(
            List<MultiStageMIPSolver.SolveCandidate> candidates) {
        if (candidates == null || candidates.size() <= 1) {
            return candidates == null ? List.of() : List.copyOf(candidates);
        }
        int minOver = Integer.MAX_VALUE;
        int minRolls = Integer.MAX_VALUE;
        for (MultiStageMIPSolver.SolveCandidate candidate : candidates) {
            SolverResult res = candidate.result();
            if (res.getTotalOverProduction() < minOver
                    || (res.getTotalOverProduction() == minOver && res.getTotalRolls() < minRolls)) {
                minOver = res.getTotalOverProduction();
                minRolls = res.getTotalRolls();
            }
        }
        final int targetOver = minOver;
        final int targetRolls = minRolls;
        List<MultiStageMIPSolver.SolveCandidate> kept = new ArrayList<>(candidates.size());
        for (MultiStageMIPSolver.SolveCandidate candidate : candidates) {
            SolverResult res = candidate.result();
            if (res.getTotalOverProduction() == targetOver && res.getTotalRolls() == targetRolls) {
                kept.add(candidate);
            }
        }
        return kept;
    }

    private static List<MultiStageMIPSolver.SolveCandidate> rankCandidates(
            List<MultiStageMIPSolver.SolveCandidate> candidates) {
        List<MultiStageMIPSolver.SolveCandidate> sorted = new ArrayList<>(candidates);
        sorted.sort((a, b) -> {
            SolverResult ra = a.result();
            SolverResult rb = b.result();
            if (ALayerSearchCoordinator.isStrictlyBetterCandidate(ra, rb)) {
                return -1;
            }
            if (ALayerSearchCoordinator.isStrictlyBetterCandidate(rb, ra)) {
                return 1;
            }
            return 0;
        });
        return sorted;
    }

    private static SolveDiagnostics aggregateDiagnostics(
            List<SolveDiagnostics> groupDiagnostics,
            boolean failed,
            long totalElapsedMs) {
        if (failed || groupDiagnostics.isEmpty()) {
            return SolveDiagnostics.none("NONE", totalElapsedMs);
        }
        int rollsLb = 0;
        int patternsLb = 0;
        int fullPatterns = 0;
        boolean allL1 = true;
        boolean allL2 = true;
        boolean allComplete = true;
        LinkedHashSet<String> channels = new LinkedHashSet<>();
        LinkedHashSet<String> backends = new LinkedHashSet<>();
        for (SolveDiagnostics d : groupDiagnostics) {
            rollsLb += d.rollsLowerBound();
            patternsLb += d.patternsLowerBound();
            fullPatterns += d.fullSpacePatternCount();
            allL1 &= d.l1RollsOptimalProven();
            allL2 &= d.l2PatternsOptimalProven();
            allComplete &= d.fullSpaceComplete();
            if (d.channel() != null && !d.channel().isBlank()) {
                channels.add(d.channel());
            }
            if (d.backend() != null && !d.backend().isBlank()) {
                backends.add(d.backend());
            }
        }
        return new SolveDiagnostics(
                rollsLb,
                allL1,
                patternsLb,
                allL2,
                channels.isEmpty() ? "NONE" : String.join("+", channels),
                backends.isEmpty() ? "SCIP" : String.join("+", backends),
                fullPatterns,
                allComplete,
                totalElapsedMs);
    }

    private static long fastBudgetMs() {
        return Math.max(1_000L, SolverRuntimeProperties.getLong("cutting.fast.budgetMs", 10_000L));
    }

    private static long qualityBudgetMs() {
        return SolverRuntimeProperties.getLong("cutting.quality.budgetMs", 0L);
    }

    private static long allocateGroupDeadline(long totalDeadlineMs, int groupsRemaining) {
        if (totalDeadlineMs == Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        long now = System.currentTimeMillis();
        long remainingMs = Math.max(1_000L, totalDeadlineMs - now);
        return now + Math.max(1_000L, remainingMs / Math.max(1, groupsRemaining));
    }

    private static long allocateQualityALayerDeadline(long groupDeadlineMs) {
        if (groupDeadlineMs == Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        long now = System.currentTimeMillis();
        long remainingMs = Math.max(1_000L, groupDeadlineMs - now);
        // B 层仅为毫秒级确定性订单分配，将绝大部分时间预算留给 A 层全空间精确证明与 IR-L1 压组。
        long assignReserve = remainingMs <= 6_000L
                ? Math.min(300L, Math.max(150L, remainingMs / 12))
                : Math.min(2_000L, Math.max(600L, remainingMs / 12));
        return now + Math.max(1_500L, remainingMs - assignReserve);
    }

    private static int calculateTotalOver(Map<PatternCandidate, Integer> solution, Map<Integer, Integer> demands) {
        Map<Integer, Integer> produced = new TreeMap<>();
        for (Map.Entry<PatternCandidate, Integer> entry : solution.entrySet()) {
            int usage = entry.getValue() == null ? 0 : entry.getValue();
            if (usage <= 0) {
                continue;
            }
            for (Map.Entry<Integer, Integer> piece : entry.getKey().getPattern().entrySet()) {
                produced.merge(piece.getKey(), piece.getValue() * usage, Integer::sum);
            }
        }
        int totalOver = 0;
        for (Map.Entry<Integer, Integer> demand : demands.entrySet()) {
            int over = produced.getOrDefault(demand.getKey(), 0) - demand.getValue();
            if (over > 0) {
                totalOver += over;
            }
        }
        return totalOver;
    }
}
