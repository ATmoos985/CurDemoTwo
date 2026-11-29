package changyang.cut.apsmodule.generator.NewSolver.mip;

import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 中小规模全量合法空间（|P| <= 2,000）的 SCIP 精确最小组数求解与数学证明器。
 *
 * <p>核心加速机制（零解空间损失、100% 确定性）：
 * <ol>
 *   <li>双向紧化上界 {@code U_p = min(min_i floor(allowed_i / a_{ip}), floor(S_total / s_p), Z*)}，
 *       自动淘汰 {@code U_p == 0} 的无效列并大幅收缩 big-M；</li>
 *   <li>显式加入额外废边背包约束 {@code sum(s_p * x_p) <= S_total} 激活 SCIP 覆盖割平面；</li>
 *   <li>纯整数目标 {@code min sum(y_p)} 激活整数目标取整剪枝；</li>
 *   <li>若主求解在时限内未直接证最优，则启动递减基数硬约束探测 {@code sum(y_p) <= K - 1}，
 *       返回 INFEASIBLE 即数学严格证明 {@code K} 为全局最小组数。</li>
 * </ol>
 */
public final class SmallPoolExactCardinalityProver {

    private static final Logger log = LoggerFactory.getLogger(SmallPoolExactCardinalityProver.class);
    public static final int MAX_SMALL_POOL_SIZE = 2_000;

    public record ExactCardinalityResult(
            Map<PatternCandidate, Integer> solution,
            int patternsLowerBound,
            boolean cardinalityProven,
            long elapsedMs) {
    }

    private SmallPoolExactCardinalityProver() {
    }

    public static ExactCardinalityResult solveAndProve(
            SolverParameters params,
            CompactPatternSpace space,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            Map<PatternCandidate, Integer> baseline,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            long budgetMs) {
        long startedAt = System.currentTimeMillis();
        int minUsage = Math.max(1, params.getMinPatternUsage());
        boolean hasValidBaseline = baseline != null && !baseline.isEmpty()
                && satisfiesMinUsage(baseline, minUsage);
        if (space == null || !space.isComplete() || space.patternCount() <= 0
                || space.patternCount() > MAX_SMALL_POOL_SIZE
                || (minUsage <= 1 && !hasValidBaseline)) {
            return new ExactCardinalityResult(baseline, 0, false, 0L);
        }

        // 计算安全的额外废边总预算（仅当零超产或车数已由下界严格锁死时启用额外废边紧化）
        boolean enforceWasteCap = maxTotalOver > 0 && maxTotalWaste > 0 && maxTotalWaste < Integer.MAX_VALUE;
        long extraWasteBudget = computeSafeExtraWasteBudget(
                space, maxTotalOver, maxTotalRolls, maxTotalWaste, rollsLockedExact && (maxTotalOver == 0 || enforceWasteCap));

        List<PatternCandidate> activePatterns = new ArrayList<>(space.patternCount());
        int[] activeUbs = new int[space.patternCount()];
        int[] activeExtraWastes = new int[space.patternCount()];
        int activeCount = 0;
        int maxDistinctInActive = 1;

        Map<String, Integer> baselineBySig = new LinkedHashMap<>();
        if (hasValidBaseline) {
            for (Map.Entry<PatternCandidate, Integer> entry : baseline.entrySet()) {
                if (entry.getValue() != null && entry.getValue() > 0) {
                    baselineBySig.merge(entry.getKey().signature(), entry.getValue(), Integer::sum);
                }
            }
        }

        for (int p = 0; p < space.patternCount(); p++) {
            int ub = computePatternUpperBound(
                    space, p, maxTotalOver, maxTotalRolls, maxTotalWaste, enforceWasteCap, extraWasteBudget);
            if (ub < minUsage) {
                continue;
            }
            PatternCandidate candidate = space.toPatternCandidate(p);
            int warmUsage = baselineBySig.getOrDefault(candidate.signature(), 0);
            if (warmUsage >= minUsage && warmUsage > ub && warmUsage <= maxTotalRolls) {
                ub = warmUsage;
            }
            activePatterns.add(candidate);
            activeUbs[activeCount] = ub;
            activeExtraWastes[activeCount] = space.extraWaste(p);
            maxDistinctInActive = Math.max(maxDistinctInActive, space.distinctCount(p));
            activeCount++;
        }

        if (activeCount == 0) {
            return new ExactCardinalityResult(hasValidBaseline ? baseline : null, 0, false,
                    System.currentTimeMillis() - startedAt);
        }

        int theoreticalMinPatterns = Math.max(1, (space.widthCount() + maxDistinctInActive - 1) / maxDistinctInActive);
        // 若车数已锁定精确下界，按 U_p 降序累加推出总产能最少花型下界
        if (rollsLockedExact) {
            int[] sortedUbs = java.util.Arrays.copyOf(activeUbs, activeCount);
            java.util.Arrays.sort(sortedUbs);
            long capSum = 0L;
            int minByCap = 0;
            for (int i = activeCount - 1; i >= 0 && capSum < maxTotalRolls; i--) {
                capSum += sortedUbs[i];
                minByCap++;
            }
            theoreticalMinPatterns = Math.max(theoreticalMinPatterns, minByCap);
        }
        Map<PatternCandidate, Integer> best = hasValidBaseline ? baseline : null;
        int bestLowerBound = theoreticalMinPatterns;
        if (best != null && best.size() <= bestLowerBound) {
            return new ExactCardinalityResult(best, best.size(), true, System.currentTimeMillis() - startedAt);
        }

        long safeBudget = Math.max(2_000L, budgetMs);
        long deadlineMs = startedAt + safeBudget;

        int primaryUpperCap = best != null
                ? best.size()
                : Math.max(bestLowerBound, Math.min(activeCount, Math.max(1, maxTotalRolls / minUsage)));

        // 阶段 A：完整小池纯整数 min sum(y_p) 精确主求解（不设低节点截断，直攻全局最优与证明）
        long primaryBudget = Math.max(1_500L, safeBudget * 65 / 100);
        ProbeOutcome primary = runCardinalityMip(
                params, activePatterns, activeUbs, activeExtraWastes, activeCount,
                demands, allowOverSet, maxTotalOver, maxTotalRolls, maxTotalWaste, enforceWasteCap,
                extraWasteBudget, rollsLockedExact, minUsage, best, primaryUpperCap, bestLowerBound,
                false, primaryBudget);

        if (primary != null) {
            bestLowerBound = Math.max(bestLowerBound, primary.dualLowerBound());
            if (isValidNonDegrading(primary.solution(), demands, maxTotalOver, maxTotalRolls, maxTotalWaste,
                    enforceWasteCap, minUsage, params.getTotalWidth())
                    && (best == null || primary.solution().size() < best.size())) {
                best = primary.solution();
            }
            if (best != null && (primary.provenOptimal() || bestLowerBound >= best.size())) {
                long elapsed = System.currentTimeMillis() - startedAt;
                log.info("Small-pool exact cardinality PROVEN in primary solve: activeCols={}/{}, "
                                + "rolls={}, patterns={} (LB={}), elapsedMs={}",
                        activeCount, space.patternCount(), maxTotalRolls, best.size(), best.size(), elapsed);
                return new ExactCardinalityResult(best, best.size(), true, elapsed);
            }
        }

        if (best == null) {
            long elapsed = System.currentTimeMillis() - startedAt;
            return new ExactCardinalityResult(null, bestLowerBound, false, elapsed);
        }

        // 阶段 B：递减基数硬约束探测 sum(y_p) <= K - 1
        while (best.size() > bestLowerBound) {
            long remMs = deadlineMs - System.currentTimeMillis();
            if (remMs < 1_000L) {
                break;
            }
            int targetK = best.size() - 1;
            long probeBudget = Math.min(remMs, Math.max(1_500L, remMs * 70 / 100));
            ProbeOutcome probe = runCardinalityMip(
                    params, activePatterns, activeUbs, activeExtraWastes, activeCount,
                    demands, allowOverSet, maxTotalOver, maxTotalRolls, maxTotalWaste, enforceWasteCap,
                    extraWasteBudget, rollsLockedExact, minUsage, null, targetK, bestLowerBound,
                    true, probeBudget);
            if (probe == null) {
                break;
            }
            if (probe.infeasible()) {
                long elapsed = System.currentTimeMillis() - startedAt;
                log.info("Small-pool exact cardinality PROVEN by K={} infeasibility probe: activeCols={}/{}, "
                                + "rolls={}, optimalPatterns={}, elapsedMs={}",
                        targetK, activeCount, space.patternCount(), maxTotalRolls, best.size(), elapsed);
                return new ExactCardinalityResult(best, best.size(), true, elapsed);
            }
            if (isValidNonDegrading(probe.solution(), demands, maxTotalOver, maxTotalRolls, maxTotalWaste,
                    enforceWasteCap, minUsage, params.getTotalWidth()) && probe.solution().size() < best.size()) {
                log.info("Small-pool decreasing-K probe found improved solution: {} -> {} patterns",
                        best.size(), probe.solution().size());
                best = probe.solution();
                if (probe.provenOptimal() && probe.dualLowerBound() >= best.size()) {
                    long elapsed = System.currentTimeMillis() - startedAt;
                    return new ExactCardinalityResult(best, best.size(), true, elapsed);
                }
            } else {
                // 未证不可行且未找到更优解（超时），停止探测
                break;
            }
        }

        long elapsed = System.currentTimeMillis() - startedAt;
        boolean proven = bestLowerBound >= best.size();
        log.info("Small-pool exact cardinality finished: activeCols={}/{}, rolls={}, patterns={}, "
                        + "LB={}, proven={}, elapsedMs={}",
                activeCount, space.patternCount(), maxTotalRolls, best.size(), bestLowerBound, proven, elapsed);
        return new ExactCardinalityResult(best, Math.min(bestLowerBound, best.size()), proven, elapsed);
    }

    private static long computeSafeExtraWasteBudget(
            CompactPatternSpace space,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact) {
        if (maxTotalOver == 0) {
            return Math.max(0L, space.zeroOverExtraWasteBudget(maxTotalRolls));
        }
        if (rollsLockedExact) {
            long minRealWastePerRoll = Math.max(0L, (long) space.totalWidth() - space.maxRollWidth());
            long budget = (long) maxTotalWaste - (long) maxTotalRolls * minRealWastePerRoll;
            return Math.max(0L, budget);
        }
        return -1L;
    }

    private static int computePatternUpperBound(
            CompactPatternSpace space,
            int p,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean enforceWasteCap,
            long extraWasteBudget) {
        int ub = space.tightUpperBound(p, maxTotalRolls, extraWasteBudget);
        if (ub <= 0) {
            return 0;
        }
        if (enforceWasteCap) {
            int rw = space.realWaste(p);
            if (rw > 0) {
                long wasteUb = (long) maxTotalWaste / rw;
                if (wasteUb < ub) {
                    ub = (int) Math.max(0L, wasteUb);
                }
            }
        }
        return ub;
    }

    private record ProbeOutcome(
            Map<PatternCandidate, Integer> solution,
            boolean provenOptimal,
            boolean infeasible,
            int dualLowerBound) {
    }

    private static ProbeOutcome runCardinalityMip(
            SolverParameters params,
            List<PatternCandidate> activePatterns,
            int[] activeUbs,
            int[] activeExtraWastes,
            int activeCount,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean enforceWasteCap,
            long extraWasteBudget,
            boolean rollsLockedExact,
            int minUsage,
            Map<PatternCandidate, Integer> warmStart,
            int cardinalityUpperCap,
            int cardinalityLowerCap,
            boolean feasibilityProbeMode,
            long timeLimitMs) {
        MPSolver solver = null;
        try {
            solver = LegacyPatternMipSupport.createMIPSolver(params);
            if (solver == null) {
                return null;
            }

            Set<Integer> effectiveAllowOver = new java.util.HashSet<>(allowOverSet);
            if (maxTotalOver > 0 && warmStart != null && !warmStart.isEmpty()) {
                Map<Integer, Integer> warmProd = LegacyPatternMipSupport.calculateProduction(warmStart);
                for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
                    if (warmProd.getOrDefault(d.getKey(), 0) > d.getValue()) {
                        effectiveAllowOver.add(d.getKey());
                    }
                }
            }

            MPVariable[] xVars = new MPVariable[activeCount];
            MPVariable[] yVars = new MPVariable[activeCount];
            for (int i = 0; i < activeCount; i++) {
                xVars[i] = solver.makeIntVar(0, activeUbs[i], "x_" + i);
                yVars[i] = solver.makeBoolVar("y_" + i);
                MPConstraint link = solver.makeConstraint(-MPSolver.infinity(), 0.0, "link_" + i);
                link.setCoefficient(xVars[i], 1.0);
                link.setCoefficient(yVars[i], -activeUbs[i]);
                if (minUsage > 1) {
                    MPConstraint minLink = solver.makeConstraint(0.0, MPSolver.infinity(), "minLink_" + i);
                    minLink.setCoefficient(xVars[i], 1.0);
                    minLink.setCoefficient(yVars[i], -minUsage);
                }
            }

            Map<Integer, MPVariable> overVars = new LinkedHashMap<>();
            if (maxTotalOver > 0) {
                for (int width : demands.keySet()) {
                    if (effectiveAllowOver.contains(width)) {
                        overVars.put(width, solver.makeIntVar(0, maxTotalOver, "over_" + width));
                    }
                }
            }

            for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
                int width = d.getKey();
                int demand = d.getValue();
                MPConstraint c = solver.makeConstraint(demand, demand, "dem_" + width);
                long[] maxWidthCaps = new long[activeCount];
                int coverCount = 0;
                int[] coverIndices = new int[activeCount];
                for (int i = 0; i < activeCount; i++) {
                    int cnt = activePatterns.get(i).getPattern().getOrDefault(width, 0);
                    if (cnt > 0) {
                        c.setCoefficient(xVars[i], cnt);
                        maxWidthCaps[coverCount] = (long) cnt * activeUbs[i];
                        coverIndices[coverCount] = i;
                        coverCount++;
                    }
                }
                MPVariable ov = overVars.get(width);
                if (ov != null) {
                    c.setCoefficient(ov, -1.0);
                }
                // 数学精确单宽幅覆盖下界：sum_{p: a_{w,p}>0} y_p >= k_w（零解空间损失，显著加强 LP 松弛）
                if (demand > 0 && coverCount > 0) {
                    java.util.Arrays.sort(maxWidthCaps, 0, coverCount);
                    long acc = 0L;
                    int minCovers = 0;
                    for (int j = coverCount - 1; j >= 0 && acc < demand; j--) {
                        acc += maxWidthCaps[j];
                        minCovers++;
                    }
                    if (minCovers >= 1) {
                        MPConstraint coverCut = solver.makeConstraint(minCovers, MPSolver.infinity(), "cov_" + width);
                        for (int j = 0; j < coverCount; j++) {
                            coverCut.setCoefficient(yVars[coverIndices[j]], 1.0);
                        }
                    }
                }
            }

            if (!overVars.isEmpty()) {
                MPConstraint overCap = solver.makeConstraint(0.0, maxTotalOver, "overCap");
                for (MPVariable ov : overVars.values()) {
                    overCap.setCoefficient(ov, 1.0);
                }
            }

            double rollsLb = rollsLockedExact ? maxTotalRolls : 0.0;
            MPConstraint rollsCap = solver.makeConstraint(rollsLb, maxTotalRolls, "rollsCap");
            for (int i = 0; i < activeCount; i++) {
                rollsCap.setCoefficient(xVars[i], 1.0);
            }

            if (enforceWasteCap) {
                MPConstraint wasteCap = solver.makeConstraint(0.0, maxTotalWaste, "wasteCap");
                int totalWidth = params.getTotalWidth();
                for (int i = 0; i < activeCount; i++) {
                    wasteCap.setCoefficient(xVars[i], activePatterns.get(i).getRealWaste(totalWidth));
                }
            }

            // 显式额外废边背包约束：激活 SCIP 背包覆盖割平面与强边界传播
            if (extraWasteBudget >= 0L) {
                MPConstraint extraWasteCap = solver.makeConstraint(0.0, extraWasteBudget, "extraWasteCap");
                boolean hasPositive = false;
                for (int i = 0; i < activeCount; i++) {
                    if (activeExtraWastes[i] > 0) {
                        extraWasteCap.setCoefficient(xVars[i], activeExtraWastes[i]);
                        hasPositive = true;
                    }
                }
                if (!hasPositive) {
                    extraWasteCap.setBounds(-MPSolver.infinity(), MPSolver.infinity());
                }
            }

            // 基数上下界约束
            double cardLb = Math.max(1, cardinalityLowerCap);
            double cardUb = Math.max(cardLb, cardinalityUpperCap);
            MPConstraint cardConstraint = solver.makeConstraint(cardLb, cardUb, "cardBounds");
            MPObjective objective = solver.objective();
            for (int i = 0; i < activeCount; i++) {
                cardConstraint.setCoefficient(yVars[i], 1.0);
                objective.setCoefficient(yVars[i], 1.0);
            }
            objective.setMinimization();

            if (solver.solverVersion().toUpperCase().contains("SCIP")) {
                StringBuilder scipSpec = new StringBuilder(LegacyPatternMipSupport.scipParams(params));
                if (feasibilityProbeMode) {
                    // 递减 K 探测：找到任意一个 <= targetK 的可行解立刻停止，或快速证不可行
                    scipSpec.append("limits/solutions = 1\n");
                    scipSpec.append("heuristics/feaspump/freq = 10\n");
                    scipSpec.append("heuristics/rins/freq = 15\n");
                    scipSpec.append("heuristics/rens/freq = -1\n");
                } else {
                    // 证明最优阶段关闭高频子 MIP 启发式（RENS/高频 RINS 会把单节点耗时拖慢 5~10x），
                    // 强化根节点割平面以更快抬升对偶下界证明全局最优。
                    scipSpec.append("heuristics/rens/freq = -1\n");
                    scipSpec.append("heuristics/rins/freq = 25\n");
                    scipSpec.append("heuristics/feaspump/freq = 20\n");
                    scipSpec.append("separating/maxroundsroot = 15\n");
                }
                solver.setSolverSpecificParametersAsString(scipSpec.toString());
            }

            if (warmStart != null && !warmStart.isEmpty()) {
                applyWarmStart(solver, activePatterns, activeCount, xVars, yVars, overVars, demands, warmStart);
            }

            solver.setTimeLimit(Math.max(1_000L, timeLimitMs));
            long t0 = System.currentTimeMillis();
            MPSolver.ResultStatus status = solver.solve();
            long elapsed = System.currentTimeMillis() - t0;
            log.info("Small-pool SCIP {}: status={}, activeCols={}, targetK<={}, nodes={}, elapsedMs={}",
                    feasibilityProbeMode ? "probe" : "primary",
                    status, activeCount, cardinalityUpperCap,
                    LegacyPatternMipSupport.safeNodes(solver), elapsed);

            if (status == MPSolver.ResultStatus.INFEASIBLE) {
                return new ProbeOutcome(null, false, true, cardinalityUpperCap + 1);
            }
            if (status != MPSolver.ResultStatus.OPTIMAL && status != MPSolver.ResultStatus.FEASIBLE) {
                int dualLb = cardinalityLowerCap;
                try {
                    double bb = objective.bestBound();
                    if (Double.isFinite(bb) && bb > 0.0) {
                        dualLb = Math.max(dualLb, (int) Math.ceil(bb - 1e-6));
                    }
                } catch (Throwable ignored) {
                }
                return new ProbeOutcome(null, false, false, dualLb);
            }

            Map<PatternCandidate, Integer> sol = new LinkedHashMap<>();
            for (int i = 0; i < activeCount; i++) {
                int usage = (int) Math.round(xVars[i].solutionValue());
                if (usage > 0) {
                    sol.put(activePatterns.get(i), usage);
                }
            }
            int dualLb = cardinalityLowerCap;
            if (status == MPSolver.ResultStatus.OPTIMAL) {
                dualLb = sol.size();
            } else {
                try {
                    double bb = objective.bestBound();
                    if (Double.isFinite(bb) && bb > 0.0) {
                        dualLb = Math.max(dualLb, (int) Math.ceil(bb - 1e-6));
                    }
                } catch (Throwable ignored) {
                }
            }
            return new ProbeOutcome(sol, status == MPSolver.ResultStatus.OPTIMAL, false, dualLb);
        } catch (Exception e) {
            log.warn("Small-pool cardinality MIP failed: {}", e.getMessage());
            return null;
        } finally {
            if (solver != null) {
                solver.delete();
            }
        }
    }

    private static void applyWarmStart(
            MPSolver solver,
            List<PatternCandidate> activePatterns,
            int activeCount,
            MPVariable[] xVars,
            MPVariable[] yVars,
            Map<Integer, MPVariable> overVars,
            Map<Integer, Integer> demands,
            Map<PatternCandidate, Integer> warmStart) {
        Map<String, Integer> warmBySig = new LinkedHashMap<>();
        for (Map.Entry<PatternCandidate, Integer> e : warmStart.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0) {
                warmBySig.merge(e.getKey().signature(), e.getValue(), Integer::sum);
            }
        }
        int matched = 0;
        for (int i = 0; i < activeCount; i++) {
            if (warmBySig.containsKey(activePatterns.get(i).signature())) {
                matched++;
            }
        }
        if (matched < warmBySig.size()) {
            return;
        }
        List<MPVariable> hintVars = new ArrayList<>(activeCount * 2 + overVars.size());
        List<Double> hintVals = new ArrayList<>(activeCount * 2 + overVars.size());
        for (int i = 0; i < activeCount; i++) {
            int usage = warmBySig.getOrDefault(activePatterns.get(i).signature(), 0);
            hintVars.add(xVars[i]);
            hintVals.add((double) usage);
            hintVars.add(yVars[i]);
            hintVals.add(usage > 0 ? 1.0 : 0.0);
        }
        if (!overVars.isEmpty()) {
            Map<Integer, Integer> prod = LegacyPatternMipSupport.calculateProduction(warmStart);
            for (Map.Entry<Integer, MPVariable> entry : overVars.entrySet()) {
                int over = Math.max(0,
                        prod.getOrDefault(entry.getKey(), 0) - demands.getOrDefault(entry.getKey(), 0));
                hintVars.add(entry.getValue());
                hintVals.add((double) over);
            }
        }
        double[] values = new double[hintVals.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = hintVals.get(i);
        }
        solver.setHint(hintVars.toArray(MPVariable[]::new), values);
    }

    private static boolean satisfiesMinUsage(Map<PatternCandidate, Integer> sol, int minUsage) {
        if (sol == null || sol.isEmpty()) {
            return false;
        }
        if (minUsage <= 1) {
            return true;
        }
        for (Integer v : sol.values()) {
            if (v != null && v > 0 && v < minUsage) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidNonDegrading(
            Map<PatternCandidate, Integer> sol,
            Map<Integer, Integer> demands,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean enforceWasteCap,
            int minUsage,
            int totalWidth) {
        if (!LegacyPatternMipSupport.isFeasible(sol, demands) || !satisfiesMinUsage(sol, minUsage)) {
            return false;
        }
        int rolls = sol.values().stream().mapToInt(Integer::intValue).sum();
        if (rolls > maxTotalRolls) {
            return false;
        }
        int over = LegacyPatternMipSupport.calculateTotalOver(sol, demands);
        if (over > maxTotalOver) {
            return false;
        }
        if (enforceWasteCap) {
            int waste = LegacyPatternMipSupport.calculateTotalWaste(sol, totalWidth);
            if (waste > maxTotalWaste) {
                return false;
            }
        }
        return true;
    }
}
