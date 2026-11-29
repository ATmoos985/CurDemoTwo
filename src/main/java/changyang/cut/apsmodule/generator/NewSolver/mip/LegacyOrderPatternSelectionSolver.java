package changyang.cut.apsmodule.generator.NewSolver.mip;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.mip.LegacyPatternMipSupport.Stage1Result;
import changyang.cut.apsmodule.generator.NewSolver.mip.LegacyPatternMipSupport.StageSolution;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

class LegacyOrderPatternSelectionSolver {

    private static final Logger log = LoggerFactory.getLogger(LegacyOrderPatternSelectionSolver.class);
    private static final int MAX_REPAIR_ATTEMPTS = 3;
    private static final int DEFAULT_STAGE4_EXTRA_PATTERNS = 72;

    private final SolverParameters params;
    private final PatternAlignmentScorer alignmentScorer;

    LegacyOrderPatternSelectionSolver(SolverParameters params) {
        this(params, PatternAlignmentContext.empty());
    }

    LegacyOrderPatternSelectionSolver(SolverParameters params, PatternAlignmentContext alignmentContext) {
        this.params = params;
        this.alignmentScorer = new PatternAlignmentScorer(alignmentContext);
    }

    static long stage4NodeLimit() {
        return LegacyPatternStage4Mip.stage4NodeLimit();
    }

    static long stage4WallLimitMs(long remainingTimeMs) {
        return LegacyPatternStage4Mip.stage4WallLimitMs(remainingTimeMs);
    }

    static long effectiveStage4NodeLimit(double parityPenalty, double alignmentLambda) {
        return LegacyPatternStage4Mip.effectiveStage4NodeLimit(parityPenalty, alignmentLambda);
    }

    List<Result> solveCandidates(List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet) {
        return solveCandidates(patterns, demands, allowOverSet,
                System.currentTimeMillis() + params.getTimeoutMs());
    }

    List<Result> solveCandidates(List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            long deadlineMs) {
        Set<String> seen = patterns.stream()
                .map(PatternCandidate::signature)
                .collect(Collectors.toCollection(HashSet::new));
        Set<Integer> baseAllowOverSet = LegacyPatternMipSupport.mergeForcedAllowOverWidths(allowOverSet, params);
        Set<Integer> expandedAllowOverSet = LegacyPatternMipSupport.mergeForcedAllowOverWidths(
                expandAllowOverSet(demands, params.getTopK() + 2), params);
        Set<Integer> relaxedAllowOverSet = LegacyPatternMipSupport.mergeForcedAllowOverWidths(
                new HashSet<>(demands.keySet()), params);
        Set<Integer> workingAllowOverSet = LegacyPatternMipSupport.mergeForcedAllowOverWidths(allowOverSet, params);

        for (int attempt = 0; attempt <= MAX_REPAIR_ATTEMPTS; attempt++) {
            log.info("--- Legacy-order pattern selection attempt {}/{} ---",
                    attempt + 1, MAX_REPAIR_ATTEMPTS + 1);

            StageSolution solved = solveFinalMIP(
                    patterns,
                    demands,
                    workingAllowOverSet,
                    deadlineMs);

            if (solved != null && LegacyPatternMipSupport.isFeasible(solved.solution(), demands)) {
                boolean reusableStage3 = attempt == 0 && solved.optimal();
                return List.of(new Result("legacy-order", new LinkedHashMap<>(solved.solution()), reusableStage3));
            }

            if (attempt >= MAX_REPAIR_ATTEMPTS) {
                break;
            }

            int repaired = repairPatterns(patterns, seen, demands, workingAllowOverSet);
            log.info("Legacy-order repair added {} patterns", repaired);
            boolean movedToNextAllowOverTier = false;
            if (params.getTotalOverCap() > 0
                    && workingAllowOverSet.equals(baseAllowOverSet)
                    && !expandedAllowOverSet.equals(baseAllowOverSet)) {
                workingAllowOverSet = expandedAllowOverSet;
                movedToNextAllowOverTier = true;
                log.info("Legacy-order expanded allowOverSet to {}", workingAllowOverSet.size());
            } else if (params.getTotalOverCap() > 0
                    && workingAllowOverSet.equals(expandedAllowOverSet)
                    && !relaxedAllowOverSet.equals(expandedAllowOverSet)) {
                workingAllowOverSet = relaxedAllowOverSet;
                movedToNextAllowOverTier = true;
                log.warn("Legacy-order entering emergency relaxed-over fallback on all demand widths");
            }
            if (repaired == 0 && !movedToNextAllowOverTier) {
                break;
            }
        }

        return Collections.emptyList();
    }

    Map<PatternCandidate, Integer> refineStage4FromBaseline(
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> baseline,
            long deadlineMs) {
        if (!LegacyPatternMipSupport.isFeasible(baseline, demands)) {
            log.warn("Complete-pool Stage4 skipped: baseline is not demand-feasible");
            return null;
        }

        int maxTotalOver = LegacyPatternMipSupport.calculateTotalOver(baseline, demands);
        int maxTotalRolls = baseline.values().stream().mapToInt(Integer::intValue).sum();
        int maxTotalWaste = LegacyPatternMipSupport.calculateTotalWaste(baseline, params.getTotalWidth());
        long remainingMs = Math.max(2_000L, deadlineMs - System.currentTimeMillis());
        log.info("Complete-pool Stage4 baseline constraints: patterns={}, maxOver={}, "
                        + "maxRolls={}, maxWaste={}mm, remainingMs={}",
                patterns.size(), maxTotalOver, maxTotalRolls, maxTotalWaste, remainingMs);

        Map<PatternCandidate, Integer> refined = LegacyPatternStage4Mip.solveMIPStage4(
                params,
                alignmentScorer,
                patterns,
                demands,
                LegacyPatternMipSupport.mergeForcedAllowOverWidths(allowOverSet, params),
                maxTotalOver,
                maxTotalRolls,
                maxTotalWaste,
                remainingMs,
                baseline);
        if (!LegacyPatternMipSupport.isFeasible(refined, demands)) {
            log.warn("Complete-pool Stage4 returned no demand-feasible refinement");
            return null;
        }
        return refined;
    }

    /**
     * 复用同源 Stage3 基线直接进入 Stage4（跳过完全重复的 Stage1/2/3 主求解），
     * 严格约束 over/rolls/waste 不劣于基线，baseline 本身由上层保底，保证零劣化。
     */
    Map<PatternCandidate, Integer> refineStage4FromStage3Baseline(
            List<PatternCandidate> fullPatterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> stage3Baseline,
            long deadlineMs) {
        if (!LegacyPatternMipSupport.isFeasible(stage3Baseline, demands)) {
            log.warn("Stage3-baseline Stage4 skipped: baseline is not demand-feasible");
            return null;
        }

        int maxTotalOver = LegacyPatternMipSupport.calculateTotalOver(stage3Baseline, demands);
        int maxTotalRolls = stage3Baseline.values().stream().mapToInt(Integer::intValue).sum();
        int maxTotalWaste = LegacyPatternMipSupport.calculateTotalWaste(stage3Baseline, params.getTotalWidth());
        log.info("Legacy Stage4 (reused Stage3) constraints: maxRolls={}, maxWaste={}, baselinePatterns={}",
                maxTotalRolls, maxTotalWaste, stage3Baseline.size());

        long remainingMs = Math.max(2_000L, deadlineMs - System.currentTimeMillis());
        Set<Integer> mergedAllowOver = LegacyPatternMipSupport.mergeForcedAllowOverWidths(allowOverSet, params);
        Map<PatternCandidate, Integer> stage4Solution = solveProgressiveStage4(
                fullPatterns, demands, mergedAllowOver, stage3Baseline,
                maxTotalOver, maxTotalRolls, maxTotalWaste, remainingMs);
        if (!LegacyPatternMipSupport.isFeasible(stage4Solution, demands)) {
            log.info("Legacy Stage4 (reused Stage3) returned no improvement, keeping baseline");
            return null;
        }
        int stage4Rolls = stage4Solution.values().stream().mapToInt(Integer::intValue).sum();
        int stage4Patterns = stage4Solution.size();
        int stage4Waste = LegacyPatternMipSupport.calculateTotalWaste(stage4Solution, params.getTotalWidth());
        log.info("Legacy Stage4 (reused Stage3) completed: rolls={}, patterns={}, waste={}mm, sig#={}",
                stage4Rolls, stage4Patterns, stage4Waste,
                LegacyPatternMipSupport.solutionSignatureHash(stage4Solution));
        return stage4Solution;
    }

    /**
     * 三段式渐进 Stage4 花型压减（100% 确定性、零车数/超产/废边劣化）：
     * Phase 4A：仅在完整 stage3Baseline 内部做纯整数线性消元（30~50 列，数十~数百 ms，立减 10~30% 花型数）；
     * Phase 4B：确定性残差花型归并（冻结重车次核心花型，对低车次碎花型在全量花型池做超紧 big-M 子 MIP 替换）；
     * Phase 4C：围绕残余碎花型定向精选紧凑扩展池，做全局补充压组。
     */
    private Map<PatternCandidate, Integer> solveProgressiveStage4(
            List<PatternCandidate> fullPatterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> stage3Baseline,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long totalRemainingMs) {
        long startedAt = System.currentTimeMillis();
        Map<PatternCandidate, Integer> best = stage3Baseline;

        // Phase 4A: 完整基线花型内极速消元（避免大池子干扰先砍掉冗余线性相关列）
        List<PatternCandidate> baselinePool = new ArrayList<>(stage3Baseline.keySet());
        if (baselinePool.size() > 1) {
            long phase4aLimit = Math.max(1_500L, totalRemainingMs * 35 / 100);
            Map<PatternCandidate, Integer> phase4a = LegacyPatternStage4Mip.solveMIPStage4(
                    params, alignmentScorer, baselinePool, demands, allowOverSet,
                    maxTotalOver, maxTotalRolls, maxTotalWaste, phase4aLimit, stage3Baseline);
            if (isNonDegradingImprovement(phase4a, best, demands, maxTotalOver, maxTotalRolls, maxTotalWaste)) {
                log.info("Legacy Stage4 Phase4A (baseline prune) reduced patterns: {} -> {}",
                        best.size(), phase4a.size());
                best = phase4a;
            }
        }

        // Phase 4B: 确定性残差花型归并（仅对较大基线 >= 16 组启用，采用紧凑池与紧停滞上限，以毫秒级代价突破大池 big-M 瓶颈）
        long remainingAfter4a = totalRemainingMs - (System.currentTimeMillis() - startedAt);
        if (fullPatterns.size() > best.size() && remainingAfter4a >= 1_500L && best.size() >= 16) {
            best = runResidualPatternReductions(
                    fullPatterns, best, demands, allowOverSet,
                    maxTotalOver, maxTotalRolls, maxTotalWaste,
                    Math.min(3_500L, Math.max(1_500L, remainingAfter4a * 35 / 100)));
        }

        // Phase 4C: 围绕当前解碎花型定向精选紧凑扩展池，做全局补充压组
        long remainingAfter4b = totalRemainingMs - (System.currentTimeMillis() - startedAt);
        if (fullPatterns.size() > best.size() && remainingAfter4b >= 1_500L && best.size() > 1) {
            List<PatternCandidate> expandedPool = selectStage4ExpandedPool(
                    fullPatterns, best, demands, allowOverSet, maxTotalOver, maxTotalRolls);
            if (expandedPool.size() > best.size()) {
                log.info("Legacy Stage4 Phase4C uses targeted expanded pool: {}/{} patterns",
                        expandedPool.size(), fullPatterns.size());
                Map<PatternCandidate, Integer> phase4c = LegacyPatternStage4Mip.solveMIPStage4(
                        params, alignmentScorer, expandedPool, demands, allowOverSet,
                        maxTotalOver, maxTotalRolls, maxTotalWaste, remainingAfter4b, best);
                if (isNonDegradingImprovement(phase4c, best, demands, maxTotalOver, maxTotalRolls, maxTotalWaste)) {
                    log.info("Legacy Stage4 Phase4C (expanded pool) reduced patterns: {} -> {}",
                            best.size(), phase4c.size());
                    best = phase4c;
                }
            }
        }
        return best;
    }

    private boolean isNonDegradingImprovement(
            Map<PatternCandidate, Integer> candidate,
            Map<PatternCandidate, Integer> currentBest,
            Map<Integer, Integer> demands,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste) {
        if (!LegacyPatternMipSupport.isFeasible(candidate, demands) || candidate.size() >= currentBest.size()) {
            return false;
        }
        int rolls = candidate.values().stream().mapToInt(Integer::intValue).sum();
        if (rolls > maxTotalRolls) {
            return false;
        }
        int over = LegacyPatternMipSupport.calculateTotalOver(candidate, demands);
        if (over > maxTotalOver) {
            return false;
        }
        if (maxTotalOver > 0) {
            int waste = LegacyPatternMipSupport.calculateTotalWaste(candidate, params.getTotalWidth());
            if (waste > maxTotalWaste) {
                return false;
            }
        }
        return true;
    }

    /**
     * 确定性残差花型归并（最多 2 轮）：
     * 冻结高车次核心花型，仅对低车次碎花型（或宽幅耦合碎花型簇）在全量花型池上求解超紧 big-M 子 MIP，
     * 大幅压缩 LP 松弛间隙，快速挖掘大池中无法通过单次全局 MIP 搜到的更低组数解。
     */
    private Map<PatternCandidate, Integer> runResidualPatternReductions(
            List<PatternCandidate> fullPatterns,
            Map<PatternCandidate, Integer> initialBest,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long budgetMs) {
        long deadlineMs = System.currentTimeMillis() + budgetMs;
        Map<PatternCandidate, Integer> best = initialBest;
        int maxRounds = 2;
        for (int round = 0; round < maxRounds; round++) {
            long remMs = deadlineMs - System.currentTimeMillis();
            if (remMs < 1_000L || best.size() < 16) {
                break;
            }
            long roundStart = System.currentTimeMillis();
            boolean widthCoupledWindow = round == 1;
            Map<PatternCandidate, Integer> improved = tryResidualReductionRound(
                    fullPatterns, best, demands, allowOverSet,
                    maxTotalOver, maxTotalRolls, maxTotalWaste,
                    Math.min(remMs, 1_800L), widthCoupledWindow);
            long roundElapsed = System.currentTimeMillis() - roundStart;
            if (improved != null) {
                log.info("Legacy Stage4 Phase4B residual round {} reduced patterns: {} -> {} ({}ms)",
                        round + 1, best.size(), improved.size(), roundElapsed);
                best = improved;
            } else {
                // 首轮未见压减时不再空耗第 2 轮，直接把剩余预算交给全局 Phase 4C
                break;
            }
        }
        return best;
    }

    private Map<PatternCandidate, Integer> tryResidualReductionRound(
            List<PatternCandidate> fullPatterns,
            Map<PatternCandidate, Integer> currentBest,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long roundBudgetMs,
            boolean widthCoupledWindow) {
        List<Map.Entry<PatternCandidate, Integer>> sorted = currentBest.entrySet().stream()
                .sorted((a, b) -> {
                    int cmp = Integer.compare(a.getValue(), b.getValue());
                    return cmp != 0 ? cmp : a.getKey().signature().compareTo(b.getKey().signature());
                })
                .toList();

        int destroyTarget = Math.min(sorted.size() - 1, Math.max(10, Math.min(20, sorted.size() * 55 / 100)));
        if (destroyTarget < 4) {
            return null;
        }

        Set<String> destroySigs = new HashSet<>();
        if (!widthCoupledWindow) {
            for (int i = 0; i < destroyTarget; i++) {
                destroySigs.add(sorted.get(i).getKey().signature());
            }
        } else {
            // 第 2 轮：以车次最少的 3 个碎花型为种子，按共享宽幅贪心扩展销毁窗，打通跨宽幅替换链
            Set<Integer> seedWidths = new HashSet<>();
            int seedCount = Math.min(3, destroyTarget);
            for (int i = 0; i < seedCount; i++) {
                PatternCandidate p = sorted.get(i).getKey();
                destroySigs.add(p.signature());
                seedWidths.addAll(p.getPattern().keySet());
            }
            while (destroySigs.size() < destroyTarget) {
                Map.Entry<PatternCandidate, Integer> bestNext = null;
                int bestHits = -1;
                for (Map.Entry<PatternCandidate, Integer> e : sorted) {
                    if (destroySigs.contains(e.getKey().signature())) {
                        continue;
                    }
                    int hits = countSmallWidthHits(e.getKey(), seedWidths);
                    if (hits > bestHits) {
                        bestHits = hits;
                        bestNext = e;
                    }
                }
                if (bestNext == null) {
                    break;
                }
                destroySigs.add(bestNext.getKey().signature());
                seedWidths.addAll(bestNext.getKey().getPattern().keySet());
            }
        }

        Map<PatternCandidate, Integer> fixedPart = new LinkedHashMap<>();
        Map<PatternCandidate, Integer> destroyPart = new LinkedHashMap<>();
        for (Map.Entry<PatternCandidate, Integer> e : currentBest.entrySet()) {
            if (destroySigs.contains(e.getKey().signature())) {
                destroyPart.put(e.getKey(), e.getValue());
            } else {
                fixedPart.put(e.getKey(), e.getValue());
            }
        }
        if (fixedPart.isEmpty() || destroyPart.size() < 2) {
            return null;
        }

        Map<Integer, Integer> fixedProd = LegacyPatternMipSupport.calculateProduction(fixedPart);
        Map<Integer, Integer> remDemands = new LinkedHashMap<>();
        int fixedOver = 0;
        for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
            int fp = fixedProd.getOrDefault(d.getKey(), 0);
            if (fp >= d.getValue()) {
                remDemands.put(d.getKey(), 0);
                fixedOver += fp - d.getValue();
            } else {
                remDemands.put(d.getKey(), d.getValue() - fp);
            }
        }
        int fixedRolls = fixedPart.values().stream().mapToInt(Integer::intValue).sum();
        int fixedWaste = LegacyPatternMipSupport.calculateTotalWaste(fixedPart, params.getTotalWidth());
        int remMaxOver = maxTotalOver - fixedOver;
        int remMaxRolls = maxTotalRolls - fixedRolls;
        int remMaxWaste = maxTotalWaste - fixedWaste;
        if (remMaxOver < 0 || remMaxRolls <= 0 || (maxTotalOver > 0 && remMaxWaste < 0)) {
            return null;
        }

        // 从全量花型池筛选在残差需求下严格可行的候选列（绝大多数非相关花型自动因 ub==0 淘汰）
        Set<Integer> activeRemWidths = new HashSet<>();
        for (Map.Entry<Integer, Integer> rd : remDemands.entrySet()) {
            if (rd.getValue() > 0) {
                activeRemWidths.add(rd.getKey());
            }
        }
        Map<String, PatternCandidate> residualPoolMap = new LinkedHashMap<>();
        for (PatternCandidate p : destroyPart.keySet()) {
            residualPoolMap.putIfAbsent(p.signature(), p);
        }
        // 同时优先吸收已激活的 fixedPart 花型（若能复用现有花型，合并后可额外白省 1 组！）
        for (PatternCandidate p : fixedPart.keySet()) {
            if (LegacyPatternMipSupport.tightPatternUpperBound(
                    p, remDemands, allowOverSet, remMaxOver, remMaxRolls) > 0) {
                residualPoolMap.putIfAbsent(p.signature(), p);
            }
        }

        int totalWidth = params.getTotalWidth();
        List<PatternCandidate> feasibleExtras = fullPatterns.stream()
                .filter(p -> !residualPoolMap.containsKey(p.signature()))
                .filter(p -> LegacyPatternMipSupport.tightPatternUpperBound(
                        p, remDemands, allowOverSet, remMaxOver, remMaxRolls) > 0)
                .sorted((a, b) -> {
                    int hitsCmp = Integer.compare(
                            countSmallWidthHits(b, activeRemWidths),
                            countSmallWidthHits(a, activeRemWidths));
                    if (hitsCmp != 0) {
                        return hitsCmp;
                    }
                    int wasteCmp = Integer.compare(a.getRealWaste(totalWidth), b.getRealWaste(totalWidth));
                    if (wasteCmp != 0) {
                        return wasteCmp;
                    }
                    return a.signature().compareTo(b.signature());
                })
                .toList();

        int poolCap = Math.min(destroyPart.size() + 44, 72);
        for (PatternCandidate p : feasibleExtras) {
            if (residualPoolMap.size() >= poolCap) {
                break;
            }
            residualPoolMap.putIfAbsent(p.signature(), p);
        }
        if (residualPoolMap.size() <= destroyPart.size()) {
            return null;
        }

        List<PatternCandidate> residualPool = new ArrayList<>(residualPoolMap.values());
        Map<PatternCandidate, Integer> subSolved = SolverRuntimeProperties.withOverrides(
                Map.of(
                        "cutting.aLayerPrimaryStage4NodeLimit", "120",
                        "cutting.aLayerStage4StallNodes", "35"),
                () -> LegacyPatternStage4Mip.solveMIPStage4(
                        params, alignmentScorer, residualPool, remDemands, allowOverSet,
                        remMaxOver, remMaxRolls, remMaxWaste,
                        Math.max(1_000L, roundBudgetMs), destroyPart));
        if (subSolved == null || subSolved.isEmpty()) {
            return null;
        }

        Map<PatternCandidate, Integer> merged = new LinkedHashMap<>(fixedPart);
        for (Map.Entry<PatternCandidate, Integer> e : subSolved.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0) {
                merged.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        return isNonDegradingImprovement(merged, currentBest, demands, maxTotalOver, maxTotalRolls, maxTotalWaste)
                ? merged
                : null;
    }

    /**
     * 构造 Stage4 定向紧凑扩展花型池：
     * 1. 始终完整保留当前最优解 best（保证热启动 100% 可行）；
     * 2. 识别当前解中的低车次“碎花型”所含宽幅，优先纳入可吸收碎花型宽幅且低废边的替换列；
     * 3. 剩余名额按需求宽幅分层保底 + 最低废边补满至 best.size() + extraCap。
     */
    private List<PatternCandidate> selectStage4ExpandedPool(
            List<PatternCandidate> fullPatterns,
            Map<PatternCandidate, Integer> currentBest,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls) {
        int extraCap = Math.max(16, SolverRuntimeProperties.getInt(
                "cutting.aLayerStage4ExtraPatterns", DEFAULT_STAGE4_EXTRA_PATTERNS));
        int cap = currentBest.size() + extraCap;
        String legacyCapProp = SolverRuntimeProperties.get("cutting.aLayerStage4ParityPoolCap");
        if (legacyCapProp != null && !legacyCapProp.isBlank()) {
            cap = Math.max(currentBest.size(), SolverRuntimeProperties.getInt(
                    "cutting.aLayerStage4ParityPoolCap", cap));
        }

        Map<String, PatternCandidate> merged = new LinkedHashMap<>();
        for (PatternCandidate pattern : currentBest.keySet()) {
            merged.putIfAbsent(pattern.signature(), pattern);
        }
        // 中小规模花型池（|P| <= 2,000）严禁误截断（例如 T10-17 的 194 列不能被砍成 84 列），
        // 直接保留全部数学上界 U_p > 0 的合法列交给 SCIP 精确压组。
        boolean explicitCapOverride = legacyCapProp != null && !legacyCapProp.isBlank();
        if (fullPatterns.size() <= cap
                || (!explicitCapOverride && fullPatterns.size() <= SmallPoolExactCardinalityProver.MAX_SMALL_POOL_SIZE)) {
            for (PatternCandidate pattern : fullPatterns) {
                if (merged.containsKey(pattern.signature())
                        || LegacyPatternMipSupport.tightPatternUpperBound(
                                pattern, demands, allowOverSet, maxTotalOver, maxTotalRolls) > 0) {
                    merged.putIfAbsent(pattern.signature(), pattern);
                }
            }
            return new ArrayList<>(merged.values());
        }

        List<Integer> usages = currentBest.values().stream().sorted().toList();
        int smallThreshold = Math.max(4, usages.isEmpty() ? 4 : usages.get(usages.size() / 2));
        Set<Integer> smallUsageWidths = new HashSet<>();
        for (Map.Entry<PatternCandidate, Integer> entry : currentBest.entrySet()) {
            if (entry.getValue() <= smallThreshold) {
                smallUsageWidths.addAll(entry.getKey().getPattern().keySet());
            }
        }

        int totalWidth = params.getTotalWidth();
        boolean zeroOverConstantWaste = maxTotalOver == 0;
        List<PatternCandidate> rankedExtras = fullPatterns.stream()
                .filter(pattern -> !merged.containsKey(pattern.signature()))
                .filter(pattern -> LegacyPatternMipSupport.tightPatternUpperBound(
                        pattern, demands, allowOverSet, maxTotalOver, maxTotalRolls) > 0)
                .sorted((a, b) -> {
                    int smallHitsA = countSmallWidthHits(a, smallUsageWidths);
                    int smallHitsB = countSmallWidthHits(b, smallUsageWidths);
                    if (zeroOverConstantWaste) {
                        // 零超产时总废边由总车数唯一锁定，优先按碎花型宽幅覆盖度选列而非按单列废边截断
                        int hitsCmp = Integer.compare(smallHitsB, smallHitsA);
                        if (hitsCmp != 0) {
                            return hitsCmp;
                        }
                        int purityA = a.getWidthCount() == smallHitsA ? 1 : 0;
                        int purityB = b.getWidthCount() == smallHitsB ? 1 : 0;
                        if (purityA != purityB) {
                            return Integer.compare(purityB, purityA);
                        }
                        int wasteCmp = Integer.compare(a.getRealWaste(totalWidth), b.getRealWaste(totalWidth));
                        if (wasteCmp != 0) {
                            return wasteCmp;
                        }
                        return a.signature().compareTo(b.signature());
                    }
                    int wasteBucketCmp = Integer.compare(
                            a.getRealWaste(totalWidth) / 20, b.getRealWaste(totalWidth) / 20);
                    if (wasteBucketCmp != 0) {
                        return wasteBucketCmp;
                    }
                    int hitsCmp = Integer.compare(smallHitsB, smallHitsA);
                    if (hitsCmp != 0) {
                        return hitsCmp;
                    }
                    int wasteCmp = Integer.compare(a.getRealWaste(totalWidth), b.getRealWaste(totalWidth));
                    if (wasteCmp != 0) {
                        return wasteCmp;
                    }
                    return a.signature().compareTo(b.signature());
                })
                .toList();

        int widthCount = Math.max(1, demands.size());
        int perWidthQuota = Math.max(2, Math.min(5, (cap - merged.size()) / Math.max(1, widthCount)));
        Map<Integer, Integer> addedPerWidth = new java.util.HashMap<>();
        for (PatternCandidate candidate : rankedExtras) {
            if (merged.size() >= cap) {
                break;
            }
            boolean needed = false;
            for (int w : candidate.getPattern().keySet()) {
                if (demands.containsKey(w) && addedPerWidth.getOrDefault(w, 0) < perWidthQuota) {
                    needed = true;
                    break;
                }
            }
            if (needed && merged.putIfAbsent(candidate.signature(), candidate) == null) {
                for (int w : candidate.getPattern().keySet()) {
                    if (demands.containsKey(w)) {
                        addedPerWidth.merge(w, 1, Integer::sum);
                    }
                }
            }
        }
        for (PatternCandidate candidate : rankedExtras) {
            if (merged.size() >= cap) {
                break;
            }
            merged.putIfAbsent(candidate.signature(), candidate);
        }
        return new ArrayList<>(merged.values());
    }

    private static int countSmallWidthHits(PatternCandidate pattern, Set<Integer> smallUsageWidths) {
        int hits = 0;
        for (int w : pattern.getPattern().keySet()) {
            if (smallUsageWidths.contains(w)) {
                hits++;
            }
        }
        return hits;
    }

    private StageSolution solveFinalMIP(List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            long deadlineMs) {
        boolean fastPreview = SolverRuntimeProperties.getBoolean("cutting.fast.preview", false);
        long now = System.currentTimeMillis();
        long remaining = Math.max(fastPreview ? 500 : 5000, deadlineMs - now);

        boolean zeroOverAllowed = params.getTotalOverCap() <= 0 || allowOverSet.isEmpty();

        int optimalUnder = 0;
        int optimalOver = 0;
        boolean stage1Optimal = false;
        boolean stage2Optimal = false;
        Map<PatternCandidate, Integer> stage2Solution = null;

        // 无论是否允许超产，Stage1 的字典序第一/二目标均为 under=0、over=0（理论绝对下界 0）。
        // 先直通无 underVars/overVars/1e6 病态缩放的纯洁零超产最小车数 MIP：
        // 若可行则与经典 Stage1+Stage2 数学等价且快 5~15 倍；若不可行（需允许超产/欠产）毫秒级回退经典 Stage1+Stage2。
        long directTime = zeroOverAllowed
                ? (fastPreview ? Math.max(1000, remaining * 85 / 100) : Math.max(5000, remaining * 65 / 100))
                : (fastPreview ? Math.max(1000, remaining * 60 / 100) : Math.max(3000, remaining * 55 / 100));
        Stage1Result direct = LegacyPatternStage1To3Mip.solveMIPStage2DirectZeroOver(
                params, patterns, demands, directTime);
        if (direct != null && LegacyPatternMipSupport.isFeasible(direct.solution(), demands)) {
            optimalUnder = 0;
            optimalOver = 0;
            stage1Optimal = true;
            stage2Optimal = direct.optimal();
            stage2Solution = direct.solution();
        }

        if (stage2Solution == null) {
            remaining = Math.max(fastPreview ? 500 : 5000, deadlineMs - System.currentTimeMillis());
            long stage1Time = fastPreview
                    ? Math.max(500, remaining * 40 / 100)
                    : Math.max(5000, remaining / 6);
            Stage1Result stage1Result = LegacyPatternStage1To3Mip.solveMIPStage1(
                    params, patterns, demands, allowOverSet, stage1Time);
            if (stage1Result == null) {
                return new StageSolution(Collections.emptyMap(), false);
            }

            optimalUnder = stage1Result.totalUnder();
            optimalOver = stage1Result.totalOver();
            stage1Optimal = stage1Result.optimal();
            Map<PatternCandidate, Integer> completeBaseline = LegacyPatternMipSupport.isFeasible(
                    stage1Result.solution(), demands)
                    ? stage1Result.solution()
                    : Collections.emptyMap();
            log.info("Legacy Stage1 completed: under={}, over={}, completeBaseline={}, rolls={}",
                    optimalUnder, optimalOver, !completeBaseline.isEmpty(),
                    stage1Result.solution().values().stream().mapToInt(Integer::intValue).sum());
            remaining = Math.max(fastPreview ? 750 : 5000, deadlineMs - System.currentTimeMillis());
            long stage2Time = fastPreview
                    ? Math.max(750, remaining * 45 / 100)
                    : Math.max(5000, remaining * 55 / 100);
            StageSolution stage2Result = LegacyPatternStage1To3Mip.solveMIPStage2(
                    params, patterns, demands, allowOverSet, optimalUnder, optimalOver,
                    stage1Result.solution(), stage2Time);
            stage2Solution = stage2Result == null ? null : stage2Result.solution();
            stage2Optimal = stage2Result != null && stage2Result.optimal();
            if (!LegacyPatternMipSupport.isFeasible(stage2Solution, demands)) {
                if (!completeBaseline.isEmpty()) {
                    log.warn("Legacy Stage2 did not preserve complete demand coverage; using Stage1 baseline");
                    return new StageSolution(completeBaseline, false);
                }
                return new StageSolution(Collections.emptyMap(), false);
            }
        }

        int totalRolls = stage2Solution.values().stream().mapToInt(Integer::intValue).sum();
        int stage2Patterns = stage2Solution.size();
        int stage2Waste = LegacyPatternMipSupport.calculateTotalWaste(stage2Solution, params.getTotalWidth());
        log.info("Legacy Stage2 completed: rolls={}, patterns={}, waste={}mm, sig#={}",
                totalRolls, stage2Patterns, stage2Waste,
                LegacyPatternMipSupport.solutionSignatureHash(stage2Solution));

        if (fastPreview && System.currentTimeMillis() >= deadlineMs) {
            log.info("Fast preview A-layer budget reached after Stage2; using roll-optimal solution");
            return new StageSolution(stage2Solution, false);
        }

        Map<PatternCandidate, Integer> stage3Solution;
        boolean stage3Optimal;
        if (optimalOver == 0 && optimalUnder == 0) {
            // 数学恒等式：零超产且车数锁定时，totalWaste = totalWidth * totalRolls - sum(w * demand_w) 为常数，跳过冗余 Stage3。
            stage3Solution = stage2Solution;
            stage3Optimal = stage1Optimal && stage2Optimal;
            log.info("Legacy Stage3 skipped (zero-over invariant): rolls={}, patterns={}, waste={}mm",
                    totalRolls, stage2Patterns, stage2Waste);
        } else {
            remaining = Math.max(fastPreview ? 500 : 3000, deadlineMs - System.currentTimeMillis());
            long stage3Time = fastPreview
                    ? Math.max(500, remaining)
                    : Math.max(3000, remaining * 60 / 100);
            StageSolution stage3Result = LegacyPatternStage1To3Mip.solveMIPStage3(
                    params, patterns, demands, allowOverSet, optimalOver, totalRolls, stage2Solution, stage3Time);
            stage3Solution = stage3Result == null ? null : stage3Result.solution();
            stage3Optimal = stage1Optimal
                    && stage2Optimal
                    && stage3Result != null
                    && stage3Result.optimal();
            if (stage3Solution == null || stage3Solution.isEmpty()) {
                log.info("Legacy Stage3 failed, using Stage2 solution");
                stage3Solution = stage2Solution;
                stage3Optimal = false;
            }
        }

        int totalWaste = LegacyPatternMipSupport.calculateTotalWaste(stage3Solution, params.getTotalWidth());
        int stage3Rolls = stage3Solution.values().stream().mapToInt(Integer::intValue).sum();
        int stage3Patterns = stage3Solution.size();
        log.info("Legacy Stage3 completed: rolls={}, patterns={}, waste={}mm, sig#={}",
                stage3Rolls, stage3Patterns, totalWaste,
                LegacyPatternMipSupport.solutionSignatureHash(stage3Solution));

        if (fastPreview) {
            // 仅独立 FAST 请求在此执行极速基线消元（<= 120 节点、零扩展池）；
            // QUALITY 模式的 fast-baseline 完整保留 Stage3 全列交给后续 Phase 4A/4B/4C，避免重复消元与视野截断。
            boolean standaloneFast = !SolverRuntimeProperties.isQualityMode();
            long fastPruneRemaining = deadlineMs - System.currentTimeMillis();
            if (standaloneFast && stage3Solution.size() > 2 && fastPruneRemaining >= 800L) {
                final int finalOptimalOver = optimalOver;
                final Map<PatternCandidate, Integer> finalStage3Solution = stage3Solution;
                List<PatternCandidate> baselinePool = new ArrayList<>(finalStage3Solution.keySet());
                Map<PatternCandidate, Integer> pruned = SolverRuntimeProperties.withOverrides(
                        Map.of(
                                "cutting.aLayerPrimaryStage4NodeLimit", "120",
                                "cutting.aLayerStage4StallNodes", "40"),
                        () -> LegacyPatternStage4Mip.solveMIPStage4(
                                params, alignmentScorer, baselinePool, demands, allowOverSet,
                                finalOptimalOver, stage3Rolls, totalWaste,
                                Math.min(fastPruneRemaining, 1_500L), finalStage3Solution));
                if (isNonDegradingImprovement(pruned, finalStage3Solution, demands,
                        finalOptimalOver, stage3Rolls, totalWaste)) {
                    log.info("Fast preview baseline prune reduced patterns: {} -> {}",
                            finalStage3Solution.size(), pruned.size());
                    return new StageSolution(pruned, stage3Optimal);
                }
            }
            return new StageSolution(stage3Solution, stage3Optimal);
        }

        log.info("Legacy Stage4 constraints: maxRolls={}, maxWaste={}, baselinePatterns={}",
                stage3Rolls, totalWaste, stage3Patterns);

        remaining = Math.max(2000, deadlineMs - System.currentTimeMillis());
        Map<PatternCandidate, Integer> stage4Solution = solveProgressiveStage4(
                patterns, demands, allowOverSet, stage3Solution,
                optimalOver, stage3Rolls, totalWaste, remaining);
        if (stage4Solution == null || stage4Solution.isEmpty()) {
            log.info("Legacy Stage4 failed, using Stage3 solution");
            return new StageSolution(stage3Solution, stage3Optimal);
        }
        int stage4Rolls = stage4Solution.values().stream().mapToInt(Integer::intValue).sum();
        int stage4Patterns = stage4Solution.size();
        int stage4Waste = LegacyPatternMipSupport.calculateTotalWaste(stage4Solution, params.getTotalWidth());
        log.info("Legacy Stage4 completed: rolls={}, patterns={}, waste={}mm, sig#={}",
                stage4Rolls, stage4Patterns, stage4Waste,
                LegacyPatternMipSupport.solutionSignatureHash(stage4Solution));
        return new StageSolution(stage4Solution, stage3Optimal);
    }

    private Set<Integer> expandAllowOverSet(Map<Integer, Integer> demands, int newTopK) {
        List<Map.Entry<Integer, Integer>> sorted = demands.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .toList();

        Set<Integer> expandedSet = new HashSet<>();
        for (int i = 0; i < Math.min(newTopK, sorted.size()); i++) {
            expandedSet.add(sorted.get(i).getKey());
        }
        return expandedSet;
    }

    Map<PatternCandidate, Integer> solveMIPStage4(List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long timeLimitMs) {
        return LegacyPatternStage4Mip.solveMIPStage4(
                params, alignmentScorer, patterns, demands, allowOverSet,
                maxTotalOver, maxTotalRolls, maxTotalWaste, timeLimitMs);
    }

    private int repairPatterns(List<PatternCandidate> patterns,
            Set<String> seen,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet) {
        int repaired = 0;
        List<Integer> widths = new ArrayList<>(demands.keySet());
        widths.sort((a, b) -> Integer.compare(demands.get(b), demands.get(a)));

        for (int width : demands.keySet()) {
            List<Integer> coefficients = new ArrayList<>();
            for (PatternCandidate pattern : patterns) {
                int count = pattern.getPattern().getOrDefault(width, 0);
                if (count > 0) {
                    coefficients.add(count);
                }
            }

            boolean needsRepair = coefficients.isEmpty();
            if (!needsRepair) {
                int divisor = coefficients.get(0);
                for (int coefficient : coefficients) {
                    divisor = LegacyPatternMipSupport.gcd(divisor, coefficient);
                }
                int capForWidth = allowOverSet.contains(width) ? params.getTotalOverCap() : 0;
                boolean reachable = false;
                for (int extra = 0; extra <= capForWidth; extra++) {
                    if ((demands.get(width) + extra) % divisor == 0) {
                        reachable = true;
                        break;
                    }
                }
                needsRepair = !reachable;
            }

            if (!needsRepair) {
                continue;
            }

            boolean found = false;
            for (int fillWidth : widths) {
                if (fillWidth == width || found) {
                    continue;
                }
                for (int fillCount = 1; fillCount <= 5; fillCount++) {
                    int totalWidth = width + fillWidth * fillCount;
                    if (totalWidth < params.getMinRollWidth()) {
                        continue;
                    }
                    if (totalWidth > params.getMaxRollWidth()) {
                        break;
                    }

                    int rollWidth = LegacyPatternMipSupport.ceilToStep(totalWidth, params.getStepSize());
                    rollWidth = Math.max(rollWidth, params.getMinRollWidth());
                    rollWidth = Math.min(rollWidth, params.getMaxRollWidth());
                    if (totalWidth > rollWidth) {
                        continue;
                    }

                    Map<Integer, Integer> candidatePattern = new LinkedHashMap<>();
                    candidatePattern.put(width, 1);
                    candidatePattern.put(fillWidth, fillCount);
                    PatternCandidate candidate = new PatternCandidate(candidatePattern, rollWidth);
                    if (seen.add(candidate.signature())) {
                        patterns.add(candidate);
                        repaired++;
                        found = true;
                        break;
                    }
                }
            }
        }

        return repaired;
    }

    record Result(
            String name,
            Map<PatternCandidate, Integer> solution,
            boolean stage3Optimal) {
    }
}
