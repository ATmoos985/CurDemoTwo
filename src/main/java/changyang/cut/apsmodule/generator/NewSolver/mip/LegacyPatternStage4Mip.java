package changyang.cut.apsmodule.generator.NewSolver.mip;

import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LegacyOrderPatternSelectionSolver 的 Stage 4 花型数/奇偶/对齐精炼 MIP 求解器与预算策略。
 */
final class LegacyPatternStage4Mip {

    private static final Logger log = LoggerFactory.getLogger(LegacyPatternStage4Mip.class);
    private static final long DEFAULT_QUALITY_PRIMARY_STAGE4_NODE_LIMIT = 300L;
    private static final long DEFAULT_QUALITY_STAGE4_STALL_NODES = 120L;
    private static final long DEFAULT_QUALITY_STAGE4_NODE_LIMIT = 150L;
    private static final long DEFAULT_STAGE4_WALL_CAP_MS = 20_000L;
    private static final long DEFAULT_STAGE4_SAFETY_TIME_LIMIT_MS = 120_000L;
    private static final double LEGACY_SEQ_GROUP_ALPHA = 1.0;
    private static final double LEGACY_SEQ_GROUP_BETA = 0.0;

    private LegacyPatternStage4Mip() {
    }

    /**
     * Stage4 奇偶 tie-break 权重。默认 0（关闭）。实验开关：-Dcutting.aLayerParityPenalty=0.02。
     */
    static double parityPenalty() {
        return SolverRuntimeProperties.getDouble("cutting.aLayerParityPenalty", 0.0);
    }

    static long longProperty(String key, long defaultValue) {
        return SolverRuntimeProperties.getLong(key, defaultValue);
    }

    static long stage4NodeLimit() {
        long defaultValue = SolverRuntimeProperties.isQualityMode()
                ? DEFAULT_QUALITY_STAGE4_NODE_LIMIT
                : 0L;
        return longProperty("cutting.aLayerStage4NodeLimit", defaultValue);
    }

    static long stage4WallLimitMs(long remainingTimeMs) {
        return stage4WallLimitMs(remainingTimeMs, stage4NodeLimit());
    }

    static long stage4WallLimitMs(long remainingTimeMs, long effectiveNodeLimit) {
        long configuredCap = effectiveNodeLimit > 0
                ? longProperty("cutting.aLayerStage4SafetyTimeLimitMs",
                        DEFAULT_STAGE4_SAFETY_TIME_LIMIT_MS)
                : longProperty("cutting.aLayerStage4CapMs", DEFAULT_STAGE4_WALL_CAP_MS);
        return Math.min(remainingTimeMs, configuredCap);
    }

    static long effectiveStage4NodeLimit(double parityPenalty, double alignmentLambda) {
        if (parityPenalty > 0.0 || alignmentLambda > 0.0) {
            return stage4NodeLimit();
        }
        long defaultValue = SolverRuntimeProperties.isQualityMode()
                ? DEFAULT_QUALITY_PRIMARY_STAGE4_NODE_LIMIT
                : 0L;
        return longProperty("cutting.aLayerPrimaryStage4NodeLimit", defaultValue);
    }

    static Map<PatternCandidate, Integer> solveMIPStage4(
            SolverParameters params,
            PatternAlignmentScorer alignmentScorer,
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long timeLimitMs) {
        return solveMIPStage4(params, alignmentScorer, patterns, demands, allowOverSet,
                maxTotalOver, maxTotalRolls, maxTotalWaste, timeLimitMs, Collections.emptyMap());
    }

    static Map<PatternCandidate, Integer> solveMIPStage4(
            SolverParameters params,
            PatternAlignmentScorer alignmentScorer,
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long timeLimitMs,
            Map<PatternCandidate, Integer> warmStart) {
        MPSolver solver = null;
        try {
            solver = LegacyPatternMipSupport.createMIPSolver(params);
            if (solver == null) {
                return null;
            }

            double parityPenalty = parityPenalty();
            double alignmentLambda = params.getALayerAlignmentLambda();
            // 当无对齐/奇偶小数惩罚时，保持目标函数为纯整数 sum(y_i)：
            // SCIP 可激活整数目标取整剪枝（bestBound > incumbent - 1 立即证明最优），速度提升 10~50 倍。
            boolean pureIntegerCardinalityObjective = parityPenalty <= 0.0 && alignmentLambda <= 0.0;

            // 若持有有效 warmStart 且其中某些宽幅因回退放宽产生合法超产，自动将其并入有效 allowOverSet，
            // 避免 warmStart 自身在 Stage4 模型中因 overVars/tightUpperBound 过窄而误判不可行。
            Set<Integer> effectiveAllowOverSet = new java.util.HashSet<>(allowOverSet);
            Map<String, Integer> warmBySig = new LinkedHashMap<>();
            if (warmStart != null && !warmStart.isEmpty()) {
                for (Map.Entry<PatternCandidate, Integer> e : warmStart.entrySet()) {
                    if (e.getValue() != null && e.getValue() > 0) {
                        warmBySig.merge(e.getKey().signature(), e.getValue(), Integer::sum);
                    }
                }
                if (maxTotalOver > 0) {
                    Map<Integer, Integer> warmProd = LegacyPatternMipSupport.calculateProduction(warmStart);
                    for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
                        if (warmProd.getOrDefault(d.getKey(), 0) > d.getValue()) {
                            effectiveAllowOverSet.add(d.getKey());
                        }
                    }
                }
            }

            // 零超产时计算额外废边精确预算 S_total = maxTotalRolls * maxRollWidth - sum(w_i * d_i)，
            // 执行双向紧化（U_p <= floor(S_total / s_p)）并添加额外废边背包约束，大幅压缩 LP 松弛间隙。
            long extraWasteBudget = -1L;
            int maxRollWidth = params.getMaxRollWidth();
            if (maxTotalOver == 0) {
                long demandWidthSum = 0L;
                for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
                    demandWidthSum += (long) d.getKey() * d.getValue();
                }
                extraWasteBudget = Math.max(0L, (long) maxTotalRolls * maxRollWidth - demandWidthSum);
            }

            int[] patternUpperBounds = new int[patterns.size()];
            int[] patternExtraWastes = new int[patterns.size()];
            List<MPVariable> xVars = new ArrayList<>(patterns.size());
            List<MPVariable> yVars = new ArrayList<>(patterns.size());
            List<MPVariable> sVars = new ArrayList<>(pureIntegerCardinalityObjective ? 0 : patterns.size());
            for (int i = 0; i < patterns.size(); i++) {
                PatternCandidate candidate = patterns.get(i);
                int ub = LegacyPatternMipSupport.tightPatternUpperBound(
                        candidate, demands, effectiveAllowOverSet, maxTotalOver, maxTotalRolls);
                int extraWaste = Math.max(0, maxRollWidth - candidate.getPatternWidth());
                patternExtraWastes[i] = extraWaste;
                if (extraWasteBudget >= 0L && extraWaste > 0 && ub > 0) {
                    long wasteUb = extraWasteBudget / extraWaste;
                    if (wasteUb < ub) {
                        ub = (int) Math.max(0L, wasteUb);
                    }
                }
                int warmUsage = warmBySig.getOrDefault(candidate.signature(), 0);
                if (warmUsage > ub && warmUsage <= maxTotalRolls) {
                    ub = warmUsage;
                }
                patternUpperBounds[i] = ub;
                if (ub <= 0) {
                    xVars.add(null);
                    yVars.add(null);
                    if (!pureIntegerCardinalityObjective) {
                        sVars.add(null);
                    }
                    continue;
                }
                xVars.add(solver.makeIntVar(0, ub, "x_" + i));
                yVars.add(solver.makeBoolVar("y_" + i));
                if (!pureIntegerCardinalityObjective) {
                    sVars.add(solver.makeNumVar(0, LegacyPatternMipSupport.MIN_USAGE_THRESHOLD, "s_" + i));
                }
            }

            Map<Integer, MPVariable> overVars = new LinkedHashMap<>();
            if (maxTotalOver > 0) {
                for (int width : demands.keySet()) {
                    if (effectiveAllowOverSet.contains(width)) {
                        overVars.put(width, solver.makeIntVar(0, maxTotalOver, "over_" + width));
                    }
                }
            }

            for (Map.Entry<Integer, Integer> demandEntry : demands.entrySet()) {
                int width = demandEntry.getKey();
                int demand = demandEntry.getValue();
                MPConstraint constraint = solver.makeConstraint(demand, demand, "demand_" + width);

                for (int i = 0; i < patterns.size(); i++) {
                    if (xVars.get(i) == null) {
                        continue;
                    }
                    int count = patterns.get(i).getPattern().getOrDefault(width, 0);
                    if (count > 0) {
                        constraint.setCoefficient(xVars.get(i), count);
                    }
                }
                MPVariable overVar = overVars.get(width);
                if (overVar != null) {
                    constraint.setCoefficient(overVar, -1);
                }
            }

            if (!overVars.isEmpty()) {
                MPConstraint overCap = solver.makeConstraint(0, maxTotalOver, "overCap");
                for (MPVariable overVar : overVars.values()) {
                    overCap.setCoefficient(overVar, 1);
                }
            }

            MPConstraint rollsCap = solver.makeConstraint(0, maxTotalRolls, "rollsCap");
            for (MPVariable xVar : xVars) {
                if (xVar != null) {
                    rollsCap.setCoefficient(xVar, 1);
                }
            }

            // 严格零利用率劣化：当 maxTotalOver==0 且总车数受限时，总废边由 rolls 唯一决定，
            // 显式加入额外废边背包约束 sum(s_p * x_p) <= S_total 以触发 SCIP 背包覆盖割平面；
            // 当 maxTotalOver>0 时严格锁定 waste <= maxTotalWaste，避免以牺牲利用率换花型数。
            if (maxTotalOver > 0) {
                MPConstraint wasteCap = solver.makeConstraint(0, maxTotalWaste, "wasteCap");
                for (int i = 0; i < patterns.size(); i++) {
                    if (xVars.get(i) != null) {
                        wasteCap.setCoefficient(xVars.get(i), patterns.get(i).getRealWaste(params.getTotalWidth()));
                    }
                }
            } else if (extraWasteBudget >= 0L) {
                MPConstraint extraWasteCap = solver.makeConstraint(0, extraWasteBudget, "extraWasteCap");
                boolean hasPositive = false;
                for (int i = 0; i < patterns.size(); i++) {
                    if (xVars.get(i) != null && patternExtraWastes[i] > 0) {
                        extraWasteCap.setCoefficient(xVars.get(i), patternExtraWastes[i]);
                        hasPositive = true;
                    }
                }
                if (!hasPositive) {
                    extraWasteCap.setBounds(-MPSolver.infinity(), MPSolver.infinity());
                }
            }

            for (int i = 0; i < patterns.size(); i++) {
                if (xVars.get(i) == null) {
                    continue;
                }
                int ub = Math.max(1, patternUpperBounds[i]);
                MPConstraint link = solver.makeConstraint(-MPSolver.infinity(), 0, "link_" + i);
                link.setCoefficient(xVars.get(i), 1);
                link.setCoefficient(yVars.get(i), -ub);
            }

            if (!pureIntegerCardinalityObjective) {
                for (int i = 0; i < patterns.size(); i++) {
                    if (xVars.get(i) == null) {
                        continue;
                    }
                    MPConstraint minUse = solver.makeConstraint(0, MPSolver.infinity(), "minuse_" + i);
                    minUse.setCoefficient(sVars.get(i), 1.0);
                    minUse.setCoefficient(xVars.get(i), 1.0);
                    minUse.setCoefficient(yVars.get(i), -LegacyPatternMipSupport.MIN_USAGE_THRESHOLD);
                }
            }

            boolean warmStartFeasible = warmStart != null && !warmStart.isEmpty()
                    && canRepresentWarmStart(
                            patterns, patternUpperBounds, demands, effectiveAllowOverSet,
                            maxTotalOver, maxTotalRolls, maxTotalWaste, params.getTotalWidth(), warmStart);
            // 仅对经严格可行性校验的热启动施加花型数上界剪枝，确保 Stage4 组数绝不劣于基线且不会误杀可行域。
            if (warmStartFeasible) {
                MPConstraint patternCap = solver.makeConstraint(0, warmStart.size(), "patternCap");
                for (MPVariable yVar : yVars) {
                    if (yVar != null) {
                        patternCap.setCoefficient(yVar, 1.0);
                    }
                }
            }

            List<MPVariable> hVars = new ArrayList<>();
            List<MPVariable> oVars = new ArrayList<>();
            if (parityPenalty > 0.0) {
                for (int i = 0; i < patterns.size(); i++) {
                    if (xVars.get(i) == null) {
                        hVars.add(null);
                        oVars.add(null);
                        continue;
                    }
                    MPVariable hVar = solver.makeIntVar(0, patternUpperBounds[i] / 2, "h_" + i);
                    MPVariable oVar = solver.makeBoolVar("o_" + i);
                    MPConstraint parity = solver.makeConstraint(0, 0, "parity_" + i);
                    parity.setCoefficient(xVars.get(i), 1);
                    parity.setCoefficient(hVar, -2);
                    parity.setCoefficient(oVar, -1);
                    hVars.add(hVar);
                    oVars.add(oVar);
                }
            }

            int maxWidthCount = patterns.stream()
                    .mapToInt(PatternCandidate::getWidthCount)
                    .max()
                    .orElse(1);

            MPObjective objective = solver.objective();
            double alignmentCostSum = 0.0;
            double alignmentCostMax = 0.0;
            for (int i = 0; i < patterns.size(); i++) {
                if (xVars.get(i) == null) {
                    continue;
                }
                double alignmentCost = alignmentLambda > 0.0
                        ? alignmentScorer.cost(patterns.get(i))
                        : 0.0;
                alignmentCostSum += alignmentCost;
                alignmentCostMax = Math.max(alignmentCostMax, alignmentCost);
                objective.setCoefficient(yVars.get(i),
                        LEGACY_SEQ_GROUP_ALPHA + alignmentLambda * alignmentCost);
                if (!pureIntegerCardinalityObjective) {
                    double groupCost = (double) patterns.get(i).getWidthCount() / maxWidthCount;
                    objective.setCoefficient(xVars.get(i), LEGACY_SEQ_GROUP_BETA * groupCost);
                    objective.setCoefficient(sVars.get(i), LegacyPatternMipSupport.SMALL_USAGE_PENALTY);
                }
            }
            for (MPVariable oVar : oVars) {
                if (oVar != null) {
                    objective.setCoefficient(oVar, parityPenalty);
                }
            }
            objective.setMinimization();
            if (alignmentLambda > 0.0 && !patterns.isEmpty()) {
                log.info("Legacy Stage4 alignment: lambda={}, avgCost={}, maxCost={}",
                        alignmentLambda,
                        alignmentCostSum / patterns.size(),
                        alignmentCostMax);
            }

            long nodeLimit = effectiveStage4NodeLimit(parityPenalty, alignmentLambda);
            long stallNodes = longProperty("cutting.aLayerStage4StallNodes", DEFAULT_QUALITY_STAGE4_STALL_NODES);
            if (solver.solverVersion().toUpperCase().contains("SCIP")) {
                StringBuilder scipSpec = new StringBuilder(LegacyPatternMipSupport.scipParams(params));
                if (nodeLimit > 0) {
                    scipSpec.append("limits/nodes = ").append(nodeLimit).append('\n');
                }
                if (stallNodes > 0) {
                    scipSpec.append("limits/stallnodes = ").append(stallNodes).append('\n');
                }
                if (pureIntegerCardinalityObjective && warmStartFeasible) {
                    // 强化 RINS/RENS/Feasibility Pump 局部搜索，在 150~280 列精英池中高效挖出极低基数整数解
                    scipSpec.append("heuristics/rins/freq = 5\n");
                    scipSpec.append("heuristics/rens/freq = 5\n");
                    scipSpec.append("heuristics/feaspump/freq = 5\n");
                }
                solver.setSolverSpecificParametersAsString(scipSpec.toString());
            }
            long stage4TimeLimit = stage4WallLimitMs(timeLimitMs, nodeLimit);
            if (warmStartFeasible) {
                applyStage4WarmStart(
                        solver, patterns, demands, warmStart,
                        xVars, yVars, sVars, hVars, oVars, overVars);
            }
            solver.setTimeLimit(stage4TimeLimit);

            long stage4StartedAt = System.currentTimeMillis();
            MPSolver.ResultStatus status = solver.solve();
            long stage4ElapsedMs = System.currentTimeMillis() - stage4StartedAt;
            long stage4Nodes = LegacyPatternMipSupport.safeNodes(solver);
            log.info("Legacy Stage4 solve: status={}, elapsedMs={}, nodes={}/{}, wallLimitMs={}",
                    status, stage4ElapsedMs, stage4Nodes, nodeLimit, stage4TimeLimit);
            if (status != MPSolver.ResultStatus.OPTIMAL && status != MPSolver.ResultStatus.FEASIBLE) {
                log.warn("Legacy-order Stage4 returned {}", status);
                return null;
            }

            Map<PatternCandidate, Integer> solution = extractNonNullSolution(patterns, xVars);
            if (parityPenalty > 0.0) {
                long oddUsageFamilies = solution.values().stream().filter(u -> u % 2 != 0).count();
                log.info("Legacy Stage4 parity: penalty={}, oddUsageFamilies={} (odd 序号组下界), status={}",
                        parityPenalty, oddUsageFamilies, status);
            }
            return solution;
        } catch (Exception e) {
            log.error("Legacy-order Stage4 failed", e);
            return null;
        } finally {
            if (solver != null) {
                solver.delete();
            }
        }
    }

    private static Map<PatternCandidate, Integer> extractNonNullSolution(
            List<PatternCandidate> patterns, List<MPVariable> xVars) {
        Map<PatternCandidate, Integer> solution = new LinkedHashMap<>();
        for (int i = 0; i < patterns.size(); i++) {
            MPVariable xVar = xVars.get(i);
            if (xVar == null) {
                continue;
            }
            int usage = (int) Math.round(xVar.solutionValue());
            if (usage > 0) {
                solution.put(patterns.get(i), usage);
            }
        }
        return solution;
    }

    private static boolean canRepresentWarmStart(
            List<PatternCandidate> patterns,
            int[] patternUpperBounds,
            Map<Integer, Integer> demands,
            Set<Integer> effectiveAllowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            int totalWidth,
            Map<PatternCandidate, Integer> warmStart) {
        Map<String, Integer> poolUbBySig = new LinkedHashMap<>(patterns.size() * 2);
        for (int i = 0; i < patterns.size(); i++) {
            poolUbBySig.merge(patterns.get(i).signature(), patternUpperBounds[i], Math::max);
        }
        int totalRolls = 0;
        for (Map.Entry<PatternCandidate, Integer> e : warmStart.entrySet()) {
            int usage = e.getValue() == null ? 0 : e.getValue();
            if (usage <= 0) {
                continue;
            }
            Integer ub = poolUbBySig.get(e.getKey().signature());
            if (ub == null || usage > ub) {
                return false;
            }
            totalRolls += usage;
        }
        if (totalRolls > maxTotalRolls) {
            return false;
        }
        Map<Integer, Integer> prod = LegacyPatternMipSupport.calculateProduction(warmStart);
        int totalOver = 0;
        for (Map.Entry<Integer, Integer> d : demands.entrySet()) {
            int produced = prod.getOrDefault(d.getKey(), 0);
            if (produced < d.getValue()) {
                return false;
            }
            int over = produced - d.getValue();
            if (over > 0 && !effectiveAllowOverSet.contains(d.getKey())) {
                return false;
            }
            totalOver += over;
        }
        if (totalOver > maxTotalOver) {
            return false;
        }
        if (maxTotalOver > 0 && LegacyPatternMipSupport.calculateTotalWaste(warmStart, totalWidth) > maxTotalWaste) {
            return false;
        }
        return true;
    }

    private static void applyStage4WarmStart(
            MPSolver solver,
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Map<PatternCandidate, Integer> warmStart,
            List<MPVariable> xVars,
            List<MPVariable> yVars,
            List<MPVariable> sVars,
            List<MPVariable> hVars,
            List<MPVariable> oVars,
            Map<Integer, MPVariable> overVars) {
        if (warmStart == null || warmStart.isEmpty()) {
            return;
        }
        Map<String, Integer> warmBySig = new LinkedHashMap<>();
        for (Map.Entry<PatternCandidate, Integer> e : warmStart.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0) {
                warmBySig.merge(e.getKey().signature(), e.getValue(), Integer::sum);
            }
        }
        List<MPVariable> hintVars = new ArrayList<>();
        List<Double> hintValues = new ArrayList<>();
        for (int i = 0; i < patterns.size(); i++) {
            if (xVars.get(i) == null) {
                continue;
            }
            int usage = warmBySig.getOrDefault(patterns.get(i).signature(), 0);
            hintVars.add(xVars.get(i));
            hintValues.add((double) usage);
            hintVars.add(yVars.get(i));
            hintValues.add(usage > 0 ? 1.0 : 0.0);
            if (!sVars.isEmpty() && sVars.get(i) != null) {
                hintVars.add(sVars.get(i));
                hintValues.add(usage > 0
                        ? (double) Math.max(0, LegacyPatternMipSupport.MIN_USAGE_THRESHOLD - usage)
                        : 0.0);
            }
            if (!oVars.isEmpty() && oVars.get(i) != null) {
                hintVars.add(hVars.get(i));
                hintValues.add((double) (usage / 2));
                hintVars.add(oVars.get(i));
                hintValues.add((double) (usage & 1));
            }
        }
        Map<Integer, Integer> production = LegacyPatternMipSupport.calculateProduction(warmStart);
        for (Map.Entry<Integer, MPVariable> entry : overVars.entrySet()) {
            int over = Math.max(0,
                    production.getOrDefault(entry.getKey(), 0)
                            - demands.getOrDefault(entry.getKey(), 0));
            hintVars.add(entry.getValue());
            hintValues.add((double) over);
        }
        double[] values = hintValues.stream().mapToDouble(Double::doubleValue).toArray();
        solver.setHint(hintVars.toArray(MPVariable[]::new), values);
        log.info("Legacy Stage4 warm start applied: baselinePatterns={}, hintedVars={}",
                warmStart.size(), hintVars.size());
    }
}
