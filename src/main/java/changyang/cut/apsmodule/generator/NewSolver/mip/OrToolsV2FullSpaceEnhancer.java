package changyang.cut.apsmodule.generator.NewSolver.mip;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolveDiagnostics;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompletePatternEnumerator;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OR-Tools 1D v2 全空间理论增强协调器（零新增外部依赖，100% 确定性）。
 *
 * <p>基于单组紧凑全量合法花型空间 {@link CompactPatternSpace} 执行三通道自适应增强：
 * <ol>
 *   <li><b>L1 全局下界证明</b>：GLOP/CLP 求解无截断等式/覆盖 LP，得到 {@code Z_LB = ceil(z_LP - 1e-7)}；</li>
 *   <li><b>通道 A（中小规模 {@code |P| <= 2,000}）</b>：全量池双向紧化 + SCIP 精确证明 &amp; 递减基数探测；</li>
 *   <li><b>通道 B（中大规模 {@code |P| in (2000, maxFullPatterns]}）</b>：GLOP/CLP Full-Space IR-L1 稀疏发现
 *       筛选 200~350 条精英列 + SCIP 强化 Stage4 压组 + 残差碎花型归并。</li>
 * </ol>
 */
public final class OrToolsV2FullSpaceEnhancer {

    private static final Logger log = LoggerFactory.getLogger(OrToolsV2FullSpaceEnhancer.class);

    public static final int DEFAULT_MAX_FULL_SPACE_PATTERNS = 50_000;
    private static final int DEFAULT_IR_L1_TARGET_POOL_SIZE = 300;

    public record EnhancementOutcome(
            Map<PatternCandidate, Integer> solution,
            boolean improved,
            SolveDiagnostics diagnostics) {
    }

    private OrToolsV2FullSpaceEnhancer() {
    }

    /**
     * 预构建紧凑全量花型空间，供协调层在几毫秒内判断是否可直接走全空间 v2 通道（避免重复运行旧大池 Phase4C）。
     */
    public static CompactPatternSpace enumerateForBaseline(
            SolverParameters params,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> currentBest) {
        if (currentBest == null || currentBest.isEmpty() || demands == null || demands.isEmpty()) {
            return CompactPatternSpace.empty(params.getMaxRollWidth(), params.getTotalWidth());
        }
        int maxFullLimit = SolverRuntimeProperties.getInt(
                "cutting.fullSpace.maxPatterns", DEFAULT_MAX_FULL_SPACE_PATTERNS);
        int actualOver = LegacyPatternMipSupport.calculateTotalOver(currentBest, demands);
        Set<Integer> effectiveAllowOver = buildEffectiveAllowOver(params, demands, allowOverSet, currentBest, actualOver);
        return new CompletePatternEnumerator(params, params.getMaxDistinctWidths())
                .enumerateCompact(demands, effectiveAllowOver, actualOver, maxFullLimit);
    }

    public static EnhancementOutcome enhance(
            SolverParameters params,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> currentBest,
            long budgetMs) {
        return enhance(params, demands, allowOverSet, currentBest, null, budgetMs);
    }

    public static EnhancementOutcome enhance(
            SolverParameters params,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> currentBest,
            CompactPatternSpace prebuiltSpace,
            long budgetMs) {
        long startedAt = System.currentTimeMillis();
        if (params != null && params.getMinPatternUsage() > 1) {
            int rollsCap = currentBest != null && !currentBest.isEmpty()
                    ? currentBest.values().stream().mapToInt(Integer::intValue).sum() + params.getMaxExtraRolls()
                    : 0;
            return solveWithMinPatternUsage(
                    params, demands, allowOverSet, Math.max(0, params.getTotalOverCap()), rollsCap, budgetMs);
        }
        if (currentBest == null || currentBest.isEmpty() || demands == null || demands.isEmpty()) {
            return new EnhancementOutcome(currentBest, false, SolveDiagnostics.none("COLGEN_ONLY", 0L));
        }

        int maxFullLimit = SolverRuntimeProperties.getInt(
                "cutting.fullSpace.maxPatterns", DEFAULT_MAX_FULL_SPACE_PATTERNS);
        int actualOver = LegacyPatternMipSupport.calculateTotalOver(currentBest, demands);
        int actualRolls = currentBest.values().stream().mapToInt(Integer::intValue).sum();
        int actualWaste = LegacyPatternMipSupport.calculateTotalWaste(currentBest, params.getTotalWidth());

        // 构造实际有效超产集合（若当前解已实现零超产，严格在零超产全量空间证明，避免冗余超需求列）
        Set<Integer> effectiveAllowOver = buildEffectiveAllowOver(params, demands, allowOverSet, currentBest, actualOver);

        CompletePatternEnumerator enumerator = new CompletePatternEnumerator(params, params.getMaxDistinctWidths());
        CompactPatternSpace space = prebuiltSpace != null
                ? prebuiltSpace
                : enumerator.enumerateCompact(demands, effectiveAllowOver, actualOver, maxFullLimit);
        if (!space.isComplete() || space.patternCount() == 0) {
            long elapsed = System.currentTimeMillis() - startedAt;
            log.info("OR-Tools v2 full-space skipped (complete={}, patterns={}, limit={}); keeping colgen baseline",
                    space.isComplete(), space.patternCount(), maxFullLimit);
            return new EnhancementOutcome(
                    currentBest, false,
                    new SolveDiagnostics(0, false, 0, false, "COLGEN_PROGRESSIVE", "SCIP",
                            space.patternCount(), space.isComplete(), elapsed));
        }

        long deadlineMs = startedAt + Math.max(2_500L, budgetMs);

        Map<PatternCandidate, Integer> best = currentBest;
        int bestRolls = actualRolls;
        int bestWaste = actualWaste;
        boolean improved = false;

        // 0. 极速基线内线性消元（仅在 currentBest 的几十列内，耗时数十~数百 ms，短时限亦保底执行防止劣于 FAST）
        if (best.size() > 2) {
            List<PatternCandidate> baselineCols = new ArrayList<>(best.keySet());
            final Map<PatternCandidate, Integer> warm0 = best;
            long pruneLimit = Math.min(2_000L, Math.max(1_500L, (deadlineMs - System.currentTimeMillis()) / 2));
            Map<PatternCandidate, Integer> pruned = SolverRuntimeProperties.withOverrides(
                    Map.of(
                            "cutting.aLayerPrimaryStage4NodeLimit", "200",
                            "cutting.aLayerStage4StallNodes", "80"),
                    () -> LegacyPatternStage4Mip.solveMIPStage4(
                            params, baselineCols, demands, effectiveAllowOver,
                            actualOver, actualRolls, actualWaste, pruneLimit, warm0));
            if (isNonDegradingImprovement(pruned, best, demands,
                    actualOver, bestRolls, bestWaste, params.getTotalWidth())) {
                log.info("OR-Tools v2 baseline prune reduced patterns: {} -> {}", best.size(), pruned.size());
                best = pruned;
                improved = true;
            }
        }

        // 1. 全空间 L1 最小车数精确下界证明
        long l1Budget = Math.min(3_000L, Math.max(800L, (deadlineMs - System.currentTimeMillis()) / 4));
        FullSpaceL1LowerBoundProver.L1BoundResult l1 =
                FullSpaceL1LowerBoundProver.computeLowerBound(space, actualOver, l1Budget);

        // 严谨性校验：当 actualOver > 0 时，需证明当前超产层已达全空间全局下界，才可宣称词典序 L1 最优
        boolean overTierOptimal = actualOver == 0;
        if (!overTierOptimal && space.patternCount() <= SmallPoolExactCardinalityProver.MAX_SMALL_POOL_SIZE) {
            int minOverLb = FullSpaceL1LowerBoundProver.computeMinOverLowerBound(
                    space, Math.max(actualOver, params.getTotalOverCap()), 1_000L);
            if (minOverLb >= 0 && actualOver <= minOverLb) {
                overTierOptimal = true;
            }
        }

        // 小池兜底与整数性间隙补证：当 LP 存在整数性间隙（|P| <= 500）时，用全量小池 SCIP 精确证明最小超产与最小车数
        boolean l1MipExactProven = false;
        if (space.patternCount() <= 500) {
            boolean needExactOverOrRollsCheck = !overTierOptimal
                    || !l1.proven()
                    || l1.rollsLowerBound() < bestRolls;
            if (needExactOverOrRollsCheck) {
                List<PatternCandidate> smallFullCols = space.toPatternCandidates();
                long exactCheckBudget = Math.min(2_000L, Math.max(800L, deadlineMs - System.currentTimeMillis()));
                if (actualOver == 0) {
                    LegacyPatternMipSupport.Stage1Result fullRolls =
                            LegacyPatternStage1To3Mip.solveMIPStage2DirectZeroOver(
                                    params, smallFullCols, demands, exactCheckBudget);
                    if (fullRolls != null && LegacyPatternMipSupport.isFeasible(fullRolls.solution(), demands)) {
                        int candRolls = fullRolls.solution().values().stream().mapToInt(Integer::intValue).sum();
                        if (candRolls < bestRolls) {
                            log.info("Small-pool full-space L1 reduced rolls: {} -> {}", bestRolls, candRolls);
                            best = fullRolls.solution();
                            bestRolls = candRolls;
                            bestWaste = LegacyPatternMipSupport.calculateTotalWaste(best, params.getTotalWidth());
                            improved = true;
                        }
                        if (fullRolls.optimal() && bestRolls <= candRolls) {
                            l1MipExactProven = true;
                        }
                    }
                } else {
                    LegacyPatternMipSupport.Stage1Result s1 = LegacyPatternStage1To3Mip.solveMIPStage1(
                            params, smallFullCols, demands, effectiveAllowOver, exactCheckBudget);
                    if (s1 != null && s1.optimal() && s1.totalUnder() == 0 && actualOver <= s1.totalOver()) {
                        overTierOptimal = true;
                        LegacyPatternMipSupport.StageSolution s2 = LegacyPatternStage1To3Mip.solveMIPStage2(
                                params, smallFullCols, demands, effectiveAllowOver, 0, actualOver,
                                best, exactCheckBudget);
                        if (s2 != null && LegacyPatternMipSupport.isFeasible(s2.solution(), demands)) {
                            int candRolls = s2.solution().values().stream().mapToInt(Integer::intValue).sum();
                            if (candRolls < bestRolls) {
                                best = s2.solution();
                                bestRolls = candRolls;
                                bestWaste = LegacyPatternMipSupport.calculateTotalWaste(best, params.getTotalWidth());
                                improved = true;
                            }
                            if (s2.optimal() && bestRolls <= candRolls) {
                                l1MipExactProven = true;
                            }
                        }
                    }
                }
            }
        } else if (space.patternCount() <= SmallPoolExactCardinalityProver.MAX_SMALL_POOL_SIZE
                && l1.proven() && l1.rollsLowerBound() < bestRolls && actualOver == 0) {
            long repairBudget = Math.min(3_000L, Math.max(1_000L, deadlineMs - System.currentTimeMillis()));
            LegacyPatternMipSupport.Stage1Result fullRolls =
                    LegacyPatternStage1To3Mip.solveMIPStage2DirectZeroOver(
                            params, space.toPatternCandidates(), demands, repairBudget);
            if (fullRolls != null && LegacyPatternMipSupport.isFeasible(fullRolls.solution(), demands)) {
                int candRolls = fullRolls.solution().values().stream().mapToInt(Integer::intValue).sum();
                if (candRolls < bestRolls) {
                    log.info("Small-pool full-space L1 reduced rolls: {} -> {} (Z_LB={})",
                            bestRolls, candRolls, l1.rollsLowerBound());
                    best = fullRolls.solution();
                    bestRolls = candRolls;
                    bestWaste = LegacyPatternMipSupport.calculateTotalWaste(best, params.getTotalWidth());
                    improved = true;
                }
            }
        }

        boolean l1Proven = overTierOptimal && ((l1.proven() && bestRolls == l1.rollsLowerBound()) || l1MipExactProven);
        int rollsLb = l1Proven ? bestRolls : (l1.proven() ? l1.rollsLowerBound() : 0);
        String lpBackend = l1.proven() ? l1.backend() : "NONE";
        int maxDistinctPerPattern = Math.max(1,
                params.getMaxDistinctWidths() > 0 ? params.getMaxDistinctWidths() : space.widthCount());
        int l2CardinalityLowerBound = Math.max(1,
                (space.widthCount() + maxDistinctPerPattern - 1) / maxDistinctPerPattern);
        boolean provenOptimalAlready = l1Proven && actualOver == 0 && best.size() <= l2CardinalityLowerBound;

        // 2. 通道 A：中小规模 |P| <= 2,000 直达全局绝对最优与数学证明
        if (space.patternCount() <= SmallPoolExactCardinalityProver.MAX_SMALL_POOL_SIZE) {
            if (provenOptimalAlready) {
                long elapsed = System.currentTimeMillis() - startedAt;
                String backendTag = "NONE".equals(lpBackend) ? "SCIP" : lpBackend + "+SCIP";
                return new EnhancementOutcome(
                        best, improved,
                        new SolveDiagnostics(rollsLb, true, best.size(), true,
                                "SMALL_EXACT", backendTag, space.patternCount(), true, elapsed));
            }
            long smallBudget = Math.max(2_000L, deadlineMs - System.currentTimeMillis());
            SmallPoolExactCardinalityProver.ExactCardinalityResult exact =
                    SmallPoolExactCardinalityProver.solveAndProve(
                            params, space, demands, effectiveAllowOver, best,
                            actualOver, bestRolls, bestWaste, l1Proven, smallBudget);
            if (isNonDegradingImprovement(exact.solution(), best, demands,
                    actualOver, bestRolls, bestWaste, params.getTotalWidth())) {
                log.info("OR-Tools v2 SMALL_EXACT reduced patterns: {} -> {} (rolls={}, proven={})",
                        best.size(), exact.solution().size(), bestRolls, exact.cardinalityProven());
                best = exact.solution();
                improved = true;
            }
            boolean l2Proven = l1Proven && exact.cardinalityProven();
            int patternsLb = l2Proven ? best.size() : exact.patternsLowerBound();
            long elapsed = System.currentTimeMillis() - startedAt;
            String backendTag = "NONE".equals(lpBackend) ? "SCIP" : lpBackend + "+SCIP";
            log.info("OR-Tools v2 group summary [SMALL_EXACT]: fullPatterns={}, rolls={} (LB={}, L1Proven={}), "
                            + "patterns={} (LB={}, L2Proven={}), backend={}, elapsedMs={}",
                    space.patternCount(), bestRolls, rollsLb, l1Proven,
                    best.size(), patternsLb, l2Proven, backendTag, elapsed);
            return new EnhancementOutcome(
                    best, improved,
                    new SolveDiagnostics(rollsLb, l1Proven, patternsLb, l2Proven,
                            "SMALL_EXACT", backendTag, space.patternCount(), true, elapsed));
        }

        // 3. 通道 B：中大规模 |P| in (2000, maxFullPatterns] — Full-Space IR-L1 + SCIP 强化 Stage4 + 残差归并
        if (provenOptimalAlready) {
            long elapsed = System.currentTimeMillis() - startedAt;
            return new EnhancementOutcome(
                    best, improved,
                    new SolveDiagnostics(rollsLb, true, best.size(), true,
                            "FULL_SPACE_IR_L1", lpBackend + "+SCIP", space.patternCount(), true, elapsed));
        }
        long remMs = deadlineMs - System.currentTimeMillis();
        if (remMs < 2_200L) {
            long elapsed = System.currentTimeMillis() - startedAt;
            return new EnhancementOutcome(
                    best, improved,
                    new SolveDiagnostics(rollsLb, l1Proven, 0, false,
                            "FULL_SPACE_L1_ONLY", lpBackend + "+SCIP", space.patternCount(), true, elapsed));
        }

        int targetPoolSize = SolverRuntimeProperties.getInt(
                "cutting.fullSpace.irL1PoolSize", DEFAULT_IR_L1_TARGET_POOL_SIZE);
        // 给固定 6 起点 × 4 轮充裕的安全墙钟上限（正常 0.5~5s 自然完成），保证多核/单线程/低内存下 100% 确定性一致
        long irL1Budget = Math.min(12_000L, Math.max(2_000L, remMs * 35 / 100));
        FullSpaceIrL1ColumnSelector.IrL1SelectionResult irResult =
                FullSpaceIrL1ColumnSelector.selectEliteColumns(
                        space, best, actualOver, bestRolls, bestWaste, l1Proven,
                        targetPoolSize, 6, 0, irL1Budget);

        String combinedBackend = (!"NONE".equals(irResult.backend()) ? irResult.backend() : lpBackend) + "+SCIP";
        List<PatternCandidate> purePool = irResult.pureIrL1Pool();
        List<PatternCandidate> skeletonPool = irResult.coreSkeletonPool();
        List<PatternCandidate> elitePool = irResult.selectedPool();

        // Pass 1A（无旧解盆地束缚的纯 IR-L1 自由探索池 100~200 列）：
        // 以确定性节点/停滞上限控制退出（安全墙钟远高于实际耗时），确保 100% 确定性且在数秒内直达极低组数。
        long remForMip = Math.max(2_000L, deadlineMs - System.currentTimeMillis());
        long pureMipBudget = Math.min(20_000L, Math.max(2_500L, remForMip * 70 / 100));
        boolean pass1AImproved = false;
        if (purePool.size() >= space.widthCount()) {
            final int finalBestRolls = bestRolls;
            final int finalBestWaste = bestWaste;
            Map<PatternCandidate, Integer> pureSolved = SolverRuntimeProperties.withOverrides(
                    Map.of(
                            "cutting.aLayerPrimaryStage4NodeLimit",
                            Integer.toString(SolverRuntimeProperties.getInt("cutting.fullSpace.stage4NodeLimit", 450)),
                            "cutting.aLayerStage4StallNodes",
                            Integer.toString(SolverRuntimeProperties.getInt("cutting.fullSpace.stage4StallNodes", 160))),
                    () -> LegacyPatternStage4Mip.solveMIPStage4(
                            params, purePool, demands, effectiveAllowOver,
                            actualOver, finalBestRolls, finalBestWaste, pureMipBudget,
                            java.util.Collections.emptyMap()));
            if (isNonDegradingImprovement(pureSolved, best, demands,
                    actualOver, bestRolls, bestWaste, params.getTotalWidth())) {
                log.info("OR-Tools v2 FULL_SPACE_IR_L1 Pass1A (pureFree={}) broke baseline: {} -> {}",
                        purePool.size(), best.size(), pureSolved.size());
                best = pureSolved;
                improved = true;
                pass1AImproved = true;
            }
        }

        boolean pass1AOptimalStop = l1Proven && actualOver == 0 && best.size() <= l2CardinalityLowerBound;

        // Pass 1B（保底融合压组）：仅当 Pass 1A 未改进（例如纯 IR-L1 池整数不可行或持平）时启用，
        // 将基线列与骨架列合并做确定性节点压组，确保 100% 有解且零劣化。
        long remForPass1B = deadlineMs - System.currentTimeMillis();
        if (!pass1AImproved && !pass1AOptimalStop && remForPass1B >= 2_500L) {
            List<PatternCandidate> fallbackPool = skeletonPool.size() > best.size() ? skeletonPool : elitePool;
            long pass1BMipBudget = Math.min(15_000L, Math.max(2_000L, remForPass1B * 65 / 100));
            if (fallbackPool.size() > best.size()) {
                final Map<PatternCandidate, Integer> warmBest = best;
                final int finalBestRolls = bestRolls;
                final int finalBestWaste = bestWaste;
                Map<PatternCandidate, Integer> skeletonSolved = SolverRuntimeProperties.withOverrides(
                        Map.of(
                                "cutting.aLayerPrimaryStage4NodeLimit", "400",
                                "cutting.aLayerStage4StallNodes", "140"),
                        () -> LegacyPatternStage4Mip.solveMIPStage4(
                                params, fallbackPool, demands, effectiveAllowOver,
                                actualOver, finalBestRolls, finalBestWaste, pass1BMipBudget, warmBest));
                if (isNonDegradingImprovement(skeletonSolved, best, demands,
                        actualOver, bestRolls, bestWaste, params.getTotalWidth())) {
                    log.info("OR-Tools v2 FULL_SPACE_IR_L1 Pass1B (fallbackPool={}) reduced patterns: {} -> {}",
                            fallbackPool.size(), best.size(), skeletonSolved.size());
                    best = skeletonSolved;
                    improved = true;
                }
            }
        }

        // Pass 3：基于最新解做定向残差归并（从全量紧凑空间吸纳残差可行替换列，收尾压组）
        long remForResidual = deadlineMs - System.currentTimeMillis();
        boolean postPass1Optimal = l1Proven && actualOver == 0 && best.size() <= l2CardinalityLowerBound;
        if (!postPass1Optimal && remForResidual >= 1_500L && best.size() >= 14) {
            Map<PatternCandidate, Integer> afterResidual = runFullSpaceResidualPolish(
                    params, space, best, demands, effectiveAllowOver,
                    actualOver, bestRolls, bestWaste, l1Proven, Math.min(remForResidual, 3_500L));
            if (isNonDegradingImprovement(afterResidual, best, demands,
                    actualOver, bestRolls, bestWaste, params.getTotalWidth())) {
                log.info("OR-Tools v2 FULL_SPACE residual polish reduced patterns: {} -> {}",
                        best.size(), afterResidual.size());
                best = afterResidual;
                improved = true;
            }
        }

        long elapsed = System.currentTimeMillis() - startedAt;
        log.info("OR-Tools v2 group summary [FULL_SPACE_IR_L1]: fullPatterns={}, elitePool={}, "
                        + "rolls={} (LB={}, L1Proven={}), patterns={}, backend={}, elapsedMs={}",
                space.patternCount(), elitePool.size(), bestRolls, rollsLb, l1Proven,
                best.size(), combinedBackend, elapsed);
        return new EnhancementOutcome(
                best, improved,
                new SolveDiagnostics(rollsLb, l1Proven, 0, false,
                        "FULL_SPACE_IR_L1", combinedBackend, space.patternCount(), true, elapsed));
    }

    /**
     * 在全量紧凑空间上执行最多 3 轮确定性残差归并：
     * 冻结高车次核心花型，仅对低车次碎花型（或宽幅耦合簇）从全量紧凑空间精确筛选满足残差上界 U_p > 0 的替换列，
     * 求解极紧凑子 MIP（通常仅 60~140 列），把 IR-L1 之后残存的碎花型再压掉 1~3 组。
     */
    private static Map<PatternCandidate, Integer> runFullSpaceResidualPolish(
            SolverParameters params,
            CompactPatternSpace space,
            Map<PatternCandidate, Integer> initialBest,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            long budgetMs) {
        long deadlineMs = System.currentTimeMillis() + budgetMs;
        Map<PatternCandidate, Integer> best = initialBest;
        int[] widthToIndex = buildWidthIndexMap(space);

        for (int round = 0; round < 3; round++) {
            long remMs = deadlineMs - System.currentTimeMillis();
            if (remMs < 1_000L || best.size() < 12) {
                break;
            }
            boolean widthCoupled = (round % 2 == 1);
            Map<PatternCandidate, Integer> next = tryCompactResidualRound(
                    params, space, widthToIndex, best, demands, allowOverSet,
                    maxTotalOver, maxTotalRolls, maxTotalWaste, rollsLockedExact,
                    Math.min(remMs, 2_000L), widthCoupled, round);
            if (next != null && next.size() < best.size()) {
                best = next;
            } else if (round >= 1) {
                break;
            }
        }
        return best;
    }

    private static Map<PatternCandidate, Integer> tryCompactResidualRound(
            SolverParameters params,
            CompactPatternSpace space,
            int[] widthToIndex,
            Map<PatternCandidate, Integer> currentBest,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            long roundBudgetMs,
            boolean widthCoupled,
            int roundIdx) {
        List<Map.Entry<PatternCandidate, Integer>> sorted = currentBest.entrySet().stream()
                .sorted((a, b) -> {
                    int cmp = Integer.compare(a.getValue(), b.getValue());
                    return cmp != 0 ? cmp : a.getKey().signature().compareTo(b.getKey().signature());
                })
                .toList();

        int destroyTarget = Math.min(sorted.size() - 1, Math.max(10, Math.min(18, sorted.size() * 50 / 100)));
        if (destroyTarget < 4) {
            return null;
        }

        Set<String> destroySigs = new HashSet<>();
        if (!widthCoupled) {
            int offset = roundIdx == 2 ? Math.min(2, sorted.size() - destroyTarget) : 0;
            for (int i = offset; i < offset + destroyTarget && i < sorted.size(); i++) {
                destroySigs.add(sorted.get(i).getKey().signature());
            }
        } else {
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
                    int hits = 0;
                    for (int w : e.getKey().getPattern().keySet()) {
                        if (seedWidths.contains(w)) {
                            hits++;
                        }
                    }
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
        int[] remAllowedByIdx = new int[space.widthCount()];
        boolean[] activeRemMask = new boolean[space.widthCount()];
        int fixedOver = 0;
        long remDemandWidthSum = 0L;
        for (int wIdx = 0; wIdx < space.widthCount(); wIdx++) {
            int w = space.widthAt(wIdx);
            int d = demands.getOrDefault(w, 0);
            int fp = fixedProd.getOrDefault(w, 0);
            int remD;
            if (fp >= d) {
                remD = 0;
                fixedOver += fp - d;
            } else {
                remD = d - fp;
            }
            remDemands.put(w, remD);
            remDemandWidthSum += (long) w * remD;
            if (remD > 0) {
                activeRemMask[wIdx] = true;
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
        for (int wIdx = 0; wIdx < space.widthCount(); wIdx++) {
            int w = space.widthAt(wIdx);
            remAllowedByIdx[wIdx] = remDemands.getOrDefault(w, 0)
                    + (remMaxOver > 0 && allowOverSet.contains(w) ? remMaxOver : 0);
        }

        long remExtraWasteBudget = remMaxOver == 0
                ? Math.max(0L, (long) remMaxRolls * space.maxRollWidth() - remDemandWidthSum)
                : -1L;

        Map<String, PatternCandidate> poolMap = new LinkedHashMap<>();
        for (PatternCandidate p : destroyPart.keySet()) {
            poolMap.putIfAbsent(p.signature(), p);
        }
        // 优先吸纳已激活的 fixedPart 花型（复用现有花型，合并后可白省 1 组）
        for (PatternCandidate p : fixedPart.keySet()) {
            if (LegacyPatternMipSupport.tightPatternUpperBound(
                    p, remDemands, allowOverSet, remMaxOver, remMaxRolls) > 0) {
                poolMap.putIfAbsent(p.signature(), p);
            }
        }

        // 在全量紧凑空间高速扫描满足残差约束的候选列并评分
        int totalP = space.patternCount();
        int[] candIdx = new int[Math.min(totalP, 2048)];
        int[] candScore = new int[candIdx.length];
        int candCount = 0;

        for (int p = 0; p < totalP; p++) {
            if (remExtraWasteBudget >= 0L && space.extraWaste(p) > remExtraWasteBudget) {
                continue;
            }
            int start = space.rowStart(p);
            int end = space.rowEnd(p);
            int ub = remMaxRolls;
            int activeHits = 0;
            int exactHits = 0;
            boolean ok = true;
            for (int off = start; off < end; off++) {
                int wIdx = space.widthIndexAtOffset(off);
                int cnt = space.countAtOffset(off);
                int allowed = remAllowedByIdx[wIdx];
                if (allowed < cnt) {
                    ok = false;
                    break;
                }
                int wUb = allowed / cnt;
                if (wUb < ub) {
                    ub = wUb;
                }
                if (activeRemMask[wIdx]) {
                    activeHits++;
                }
            }
            if (!ok || ub <= 0 || activeHits == 0) {
                continue;
            }
            for (int off = start; off < end; off++) {
                int wIdx = space.widthIndexAtOffset(off);
                int cnt = space.countAtOffset(off);
                if (activeRemMask[wIdx] && ub * cnt == remAllowedByIdx[wIdx]) {
                    exactHits++;
                }
            }
            int score = activeHits * 1000 + exactHits * 400 + Math.min(ub, 50) * 10 - space.extraWaste(p);
            if (candCount == candIdx.length) {
                int nextCap = candIdx.length * 2;
                candIdx = java.util.Arrays.copyOf(candIdx, nextCap);
                candScore = java.util.Arrays.copyOf(candScore, nextCap);
            }
            candIdx[candCount] = p;
            candScore[candCount] = score;
            candCount++;
        }

        Integer[] order = new Integer[candCount];
        for (int i = 0; i < candCount; i++) {
            order[i] = i;
        }
        final int[] scoresRef = candScore;
        final int[] idxRef = candIdx;
        java.util.Arrays.sort(order, (a, b) -> {
            int cmp = Integer.compare(scoresRef[b], scoresRef[a]);
            return cmp != 0 ? cmp : Integer.compare(idxRef[a], idxRef[b]);
        });

        int poolCap = Math.min(destroyPart.size() + 80, 120);
        for (int idxPos : order) {
            if (poolMap.size() >= poolCap) {
                break;
            }
            PatternCandidate pc = space.toPatternCandidate(candIdx[idxPos]);
            poolMap.putIfAbsent(pc.signature(), pc);
        }
        if (poolMap.size() <= destroyPart.size()) {
            return null;
        }

        List<PatternCandidate> residualPool = new ArrayList<>(poolMap.values());
        Map<PatternCandidate, Integer> subSolved = SolverRuntimeProperties.withOverrides(
                Map.of(
                        "cutting.aLayerPrimaryStage4NodeLimit", "220",
                        "cutting.aLayerStage4StallNodes", "60"),
                () -> LegacyPatternStage4Mip.solveMIPStage4(
                        params, residualPool, remDemands, allowOverSet,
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
        return isNonDegradingImprovement(merged, currentBest, demands,
                maxTotalOver, maxTotalRolls, maxTotalWaste, params.getTotalWidth())
                ? merged
                : null;
    }

    private static Set<Integer> buildEffectiveAllowOver(
            SolverParameters params,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> currentBest,
            int actualOver) {
        Set<Integer> effectiveAllowOver = new HashSet<>();
        if (actualOver > 0) {
            effectiveAllowOver.addAll(LegacyPatternMipSupport.mergeForcedAllowOverWidths(allowOverSet, params));
            Map<Integer, Integer> prod = LegacyPatternMipSupport.calculateProduction(currentBest);
            for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
                if (prod.getOrDefault(d.getKey(), 0) > d.getValue()) {
                    effectiveAllowOver.add(d.getKey());
                }
            }
        }
        return effectiveAllowOver;
    }

    private static int[] buildWidthIndexMap(CompactPatternSpace space) {
        int[] map = new int[space.widthCount()];
        for (int i = 0; i < map.length; i++) {
            map[i] = space.widthAt(i);
        }
        return map;
    }

    private static boolean isNonDegradingImprovement(
            Map<PatternCandidate, Integer> candidate,
            Map<PatternCandidate, Integer> currentBest,
            Map<Integer, Integer> demands,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            int totalWidth) {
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
            int waste = LegacyPatternMipSupport.calculateTotalWaste(candidate, totalWidth);
            if (waste > maxTotalWaste) {
                return false;
            }
        }
        return true;
    }

    /**
     * 面向批量规整偶数半空间的 OR-Tools v2 原生最小使用次数求解入口（支持通道 A 小池精确与通道 B IR-L1 稀疏发现）：
     * <ul>
     *   <li>严格强制 {@code x_p >= minPatternUsage * y_p} 并预过滤 {@code ub < minPatternUsage} 的列；</li>
     *   <li>从 L1 全局车数下界 {@code zLb} 起在 {@code maxExtraRolls} / {@code maxTotalRollsCap} 范围内递进求解。</li>
     * </ul>
     */
    public static EnhancementOutcome solveWithMinPatternUsage(
            SolverParameters params,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRollsCap,
            long budgetMs) {
        long startedAt = System.currentTimeMillis();
        if (params == null || demands == null || demands.isEmpty()) {
            return new EnhancementOutcome(Map.of(), false, SolveDiagnostics.none("MIN_USAGE_EMPTY", 0L));
        }
        int minUsage = Math.max(1, params.getMinPatternUsage());
        int safeOver = Math.max(0, maxTotalOver);
        Set<Integer> effectiveAllowOver = safeOver > 0
                ? (allowOverSet == null || allowOverSet.isEmpty() ? new HashSet<>(demands.keySet()) : new HashSet<>(allowOverSet))
                : Set.of();

        int maxFullLimit = Math.max(100_000, SolverRuntimeProperties.getInt(
                "cutting.fullSpace.maxPatterns", DEFAULT_MAX_FULL_SPACE_PATTERNS));
        CompletePatternEnumerator enumerator = new CompletePatternEnumerator(params, params.getMaxDistinctWidths());
        CompactPatternSpace space = enumerator.enumerateCompact(demands, effectiveAllowOver, safeOver, maxFullLimit);
        if (!space.isComplete() || space.patternCount() == 0) {
            long elapsed = System.currentTimeMillis() - startedAt;
            return new EnhancementOutcome(Map.of(), false,
                    new SolveDiagnostics(0, false, 0, false, "MIN_USAGE_INCOMPLETE", "SCIP",
                            space.patternCount(), space.isComplete(), elapsed));
        }

        long deadlineMs = startedAt + Math.max(2_000L, budgetMs);
        long l1Budget = Math.min(3_000L, Math.max(600L, (deadlineMs - System.currentTimeMillis()) / 5));
        FullSpaceL1LowerBoundProver.L1BoundResult l1 =
                FullSpaceL1LowerBoundProver.computeLowerBound(space, safeOver, l1Budget);
        if (l1.infeasible()) {
            long elapsed = System.currentTimeMillis() - startedAt;
            return new EnhancementOutcome(Map.of(), false,
                    new SolveDiagnostics(0, false, 0, false, "MIN_USAGE_L1_INFEASIBLE", l1.backend(),
                            space.patternCount(), true, elapsed));
        }

        long totalArea = space.totalDemandWidthSum();
        int areaLb = params.getMaxRollWidth() > 0
                ? (int) ((totalArea + params.getMaxRollWidth() - 1L) / params.getMaxRollWidth())
                : 1;
        int zLb = l1.proven() ? Math.max(areaLb, l1.rollsLowerBound()) : areaLb;
        int extraAllowance = Math.max(0, params.getMaxExtraRolls());
        int zEnd = maxTotalRollsCap > 0 ? maxTotalRollsCap : (zLb + extraAllowance);
        if (zEnd < zLb) {
            long elapsed = System.currentTimeMillis() - startedAt;
            return new EnhancementOutcome(Map.of(), false,
                    new SolveDiagnostics(zLb, l1.proven(), 0, false, "MIN_USAGE_CAP_EXCEEDED", l1.backend(),
                            space.patternCount(), true, elapsed));
        }
        int maxSteps = Math.min(zEnd - zLb + 1, 6);
        String lpBackend = l1.proven() ? l1.backend() : "GLOP";

        for (int step = 0; step < maxSteps; step++) {
            int zTry = zLb + step;
            long tryStart = System.currentTimeMillis();
            long remMs = deadlineMs - tryStart;
            if (remMs < 800L) {
                break;
            }
            int remainingTries = maxSteps - step;
            long tryBudget = step + 1 < maxSteps
                    ? (step == 0
                            ? Math.max(2_500L, Math.min(remMs, remMs * 60 / 100))
                            : Math.max(1_500L, Math.min(remMs, remMs * 65 / 100 / Math.max(1, Math.min(remainingTries, 2)))))
                    : remMs;

            Map<PatternCandidate, Integer> solved = null;
            int patternsLb = 0;
            boolean l2Proven = false;
            String channel;

            if (space.patternCount() <= SmallPoolExactCardinalityProver.MAX_SMALL_POOL_SIZE) {
                channel = "MIN_USAGE_SMALL_EXACT";
                SmallPoolExactCardinalityProver.ExactCardinalityResult exact =
                        SmallPoolExactCardinalityProver.solveAndProve(
                                params, space, demands, effectiveAllowOver, null,
                                safeOver, zTry, Integer.MAX_VALUE, false, tryBudget);
                if (exact != null && isValidMinUsageSolution(exact.solution(), demands, safeOver, zTry, minUsage)) {
                    solved = exact.solution();
                    patternsLb = exact.patternsLowerBound();
                    l2Proven = exact.cardinalityProven();
                }
            } else {
                channel = "MIN_USAGE_IR_L1";
                long irBudget = Math.min(8_000L, Math.max(1_200L, tryBudget * 35 / 100));
                FullSpaceIrL1ColumnSelector.IrL1SelectionResult irResult =
                        FullSpaceIrL1ColumnSelector.selectEliteColumns(
                                space, Map.of(), safeOver, zTry, Integer.MAX_VALUE, false,
                                minUsage, 340, 6, step, irBudget);
                long mipRem = Math.max(1_200L, tryBudget - (System.currentTimeMillis() - tryStart));
                List<PatternCandidate> primaryPool = irResult.pureIrL1Pool().size() >= space.widthCount()
                        ? irResult.pureIrL1Pool()
                        : irResult.selectedPool();
                if (primaryPool.size() >= space.widthCount()) {
                    long p1Budget = Math.max(1_200L, mipRem * 65 / 100);
                    Map<PatternCandidate, Integer> cand = SolverRuntimeProperties.withOverrides(
                            Map.of(
                                    "cutting.aLayerPrimaryStage4NodeLimit", "900",
                                    "cutting.aLayerStage4StallNodes", "280"),
                            () -> LegacyPatternStage4Mip.solveMIPStage4(
                                    params, primaryPool, demands, effectiveAllowOver,
                                    safeOver, zTry, Integer.MAX_VALUE, p1Budget, Map.of()));
                    if (isValidMinUsageSolution(cand, demands, safeOver, zTry, minUsage)) {
                        solved = cand;
                    }
                }
                if (solved == null && irResult.selectedPool().size() > primaryPool.size()) {
                    long p2Budget = Math.max(1_200L, Math.min(mipRem, deadlineMs - System.currentTimeMillis()));
                    if (p2Budget >= 1_000L) {
                        Map<PatternCandidate, Integer> cand2 = SolverRuntimeProperties.withOverrides(
                                Map.of(
                                        "cutting.aLayerPrimaryStage4NodeLimit", "900",
                                        "cutting.aLayerStage4StallNodes", "280"),
                                () -> LegacyPatternStage4Mip.solveMIPStage4(
                                        params, irResult.selectedPool(), demands, effectiveAllowOver,
                                        safeOver, zTry, Integer.MAX_VALUE, p2Budget, Map.of()));
                        if (isValidMinUsageSolution(cand2, demands, safeOver, zTry, minUsage)) {
                            solved = cand2;
                        }
                    }
                }
                if (solved != null && solved.size() > 20) {
                    long polishRem = Math.min(4_500L, deadlineMs - System.currentTimeMillis());
                    if (polishRem >= 1_500L && irResult.selectedPool().size() > solved.size()) {
                        final Map<PatternCandidate, Integer> warmSolved = solved;
                        Map<PatternCandidate, Integer> refined = SolverRuntimeProperties.withOverrides(
                                Map.of(
                                        "cutting.aLayerPrimaryStage4NodeLimit", "500",
                                        "cutting.aLayerStage4StallNodes", "150"),
                                () -> LegacyPatternStage4Mip.solveMIPStage4(
                                        params, irResult.selectedPool(), demands, effectiveAllowOver,
                                        safeOver, zTry, Integer.MAX_VALUE, polishRem, warmSolved));
                        if (isValidMinUsageSolution(refined, demands, safeOver, zTry, minUsage)
                                && refined.size() < solved.size()) {
                            solved = refined;
                        }
                    }
                }
            }

            if (solved != null) {
                int actualRolls = solved.values().stream().mapToInt(Integer::intValue).sum();
                boolean l1ProvenHere = l1.proven() && actualRolls == zLb;
                long elapsed = System.currentTimeMillis() - startedAt;
                log.info("OR-Tools v2 minUsage={} solved [{}]: fullPatterns={}, zTry={}/{}, rolls={}, patterns={}, elapsedMs={}",
                        minUsage, channel, space.patternCount(), zTry, zEnd, actualRolls, solved.size(), elapsed);
                return new EnhancementOutcome(
                        solved, true,
                        new SolveDiagnostics(zLb, l1ProvenHere, patternsLb, l1ProvenHere && l2Proven,
                                channel, lpBackend + "+SCIP", space.patternCount(), true, elapsed));
            }
        }

        long elapsed = System.currentTimeMillis() - startedAt;
        return new EnhancementOutcome(
                Map.of(), false,
                new SolveDiagnostics(zLb, false, 0, false, "MIN_USAGE_NO_SOLUTION",
                        lpBackend + "+SCIP", space.patternCount(), true, elapsed));
    }

    private static boolean isValidMinUsageSolution(
            Map<PatternCandidate, Integer> sol,
            Map<Integer, Integer> demands,
            int maxTotalOver,
            int maxTotalRolls,
            int minUsage) {
        if (!LegacyPatternMipSupport.isFeasible(sol, demands)) {
            return false;
        }
        int rolls = 0;
        for (Integer u : sol.values()) {
            if (u == null || u <= 0) {
                continue;
            }
            if (u < minUsage) {
                return false;
            }
            rolls += u;
        }
        if (rolls > maxTotalRolls) {
            return false;
        }
        return LegacyPatternMipSupport.calculateTotalOver(sol, demands) <= maxTotalOver;
    }
}
