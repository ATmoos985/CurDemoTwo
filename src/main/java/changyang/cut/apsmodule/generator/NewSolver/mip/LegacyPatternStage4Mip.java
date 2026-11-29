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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯整数基数最小化（min sum(y_i)）Stage 4 压组 MIP 求解器，供 v2 IR-L1 精英池/残差归并与超大池列生成兜底复用。
 */
final class LegacyPatternStage4Mip {

    private static final Logger log = LoggerFactory.getLogger(LegacyPatternStage4Mip.class);
    private static final long DEFAULT_QUALITY_PRIMARY_STAGE4_NODE_LIMIT = 300L;
    private static final long DEFAULT_QUALITY_STAGE4_STALL_NODES = 120L;
    private static final long DEFAULT_STAGE4_WALL_CAP_MS = 20_000L;
    private static final long DEFAULT_STAGE4_SAFETY_TIME_LIMIT_MS = 120_000L;

    private LegacyPatternStage4Mip() {
    }

    static long effectiveStage4NodeLimit() {
        long defaultValue = SolverRuntimeProperties.isQualityMode()
                ? DEFAULT_QUALITY_PRIMARY_STAGE4_NODE_LIMIT
                : 0L;
        return SolverRuntimeProperties.getLong("cutting.aLayerPrimaryStage4NodeLimit", defaultValue);
    }

    static long stage4WallLimitMs(long remainingTimeMs, long effectiveNodeLimit) {
        long configuredCap = effectiveNodeLimit > 0
                ? SolverRuntimeProperties.getLong(
                        "cutting.aLayerStage4SafetyTimeLimitMs",
                        DEFAULT_STAGE4_SAFETY_TIME_LIMIT_MS)
                : SolverRuntimeProperties.getLong(
                        "cutting.aLayerStage4CapMs",
                        DEFAULT_STAGE4_WALL_CAP_MS);
        return Math.min(remainingTimeMs, configuredCap);
    }

    static Map<PatternCandidate, Integer> solveMIPStage4(
            SolverParameters params,
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            long timeLimitMs) {
        return solveMIPStage4(params, patterns, demands, allowOverSet,
                maxTotalOver, maxTotalRolls, maxTotalWaste, timeLimitMs, Collections.emptyMap());
    }

    static Map<PatternCandidate, Integer> solveMIPStage4(
            SolverParameters params,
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

            // 若持有有效 warmStart 且其中某些宽幅因回退放宽产生合法超产，自动将其并入有效 allowOverSet，
            // 避免 warmStart 自身在 Stage4 模型中因 overVars/tightUpperBound 过窄而误判不可行。
            Set<Integer> effectiveAllowOverSet = new HashSet<>(allowOverSet);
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

            int minUsage = Math.max(1, params.getMinPatternUsage());
            boolean enforceWasteCap = maxTotalOver > 0 && maxTotalWaste > 0 && maxTotalWaste < Integer.MAX_VALUE;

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
                if (warmUsage >= minUsage && warmUsage > ub && warmUsage <= maxTotalRolls) {
                    ub = warmUsage;
                }
                if (ub < minUsage) {
                    patternUpperBounds[i] = 0;
                    xVars.add(null);
                    yVars.add(null);
                    continue;
                }
                patternUpperBounds[i] = ub;
                xVars.add(solver.makeIntVar(0, ub, "x_" + i));
                yVars.add(solver.makeBoolVar("y_" + i));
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

            if (enforceWasteCap) {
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
                int ub = Math.max(minUsage, patternUpperBounds[i]);
                MPConstraint link = solver.makeConstraint(-MPSolver.infinity(), 0, "link_" + i);
                link.setCoefficient(xVars.get(i), 1);
                link.setCoefficient(yVars.get(i), -ub);
                if (minUsage > 1) {
                    MPConstraint minLink = solver.makeConstraint(0, MPSolver.infinity(), "minLink_" + i);
                    minLink.setCoefficient(xVars.get(i), 1);
                    minLink.setCoefficient(yVars.get(i), -minUsage);
                }
            }

            boolean warmStartFeasible = warmStart != null && !warmStart.isEmpty()
                    && canRepresentWarmStart(
                            patterns, patternUpperBounds, demands, effectiveAllowOverSet,
                            maxTotalOver, maxTotalRolls, maxTotalWaste, enforceWasteCap,
                            minUsage, params.getTotalWidth(), warmStart);
            if (warmStartFeasible) {
                MPConstraint patternCap = solver.makeConstraint(0, warmStart.size(), "patternCap");
                for (MPVariable yVar : yVars) {
                    if (yVar != null) {
                        patternCap.setCoefficient(yVar, 1.0);
                    }
                }
            }

            // 纯整数基数最小化目标 min sum(y_i)，允许 SCIP 激活整数目标取整剪枝。
            MPObjective objective = solver.objective();
            for (int i = 0; i < patterns.size(); i++) {
                if (yVars.get(i) != null) {
                    objective.setCoefficient(yVars.get(i), 1.0);
                }
            }
            objective.setMinimization();

            long nodeLimit = effectiveStage4NodeLimit();
            long stallNodes = SolverRuntimeProperties.getLong(
                    "cutting.aLayerStage4StallNodes", DEFAULT_QUALITY_STAGE4_STALL_NODES);
            if (solver.solverVersion().toUpperCase().contains("SCIP")) {
                StringBuilder scipSpec = new StringBuilder(LegacyPatternMipSupport.scipParams(params));
                if (nodeLimit > 0) {
                    scipSpec.append("limits/nodes = ").append(nodeLimit).append('\n');
                }
                if (stallNodes > 0) {
                    scipSpec.append("limits/stallnodes = ").append(stallNodes).append('\n');
                }
                if (warmStartFeasible) {
                    scipSpec.append("heuristics/rins/freq = 5\n");
                    scipSpec.append("heuristics/rens/freq = 5\n");
                    scipSpec.append("heuristics/feaspump/freq = 5\n");
                }
                solver.setSolverSpecificParametersAsString(scipSpec.toString());
            }
            long stage4TimeLimit = stage4WallLimitMs(timeLimitMs, nodeLimit);
            if (warmStartFeasible) {
                applyStage4WarmStart(solver, patterns, demands, warmStart, xVars, yVars, overVars);
            }
            solver.setTimeLimit(stage4TimeLimit);

            long stage4StartedAt = System.currentTimeMillis();
            MPSolver.ResultStatus status = solver.solve();
            long stage4ElapsedMs = System.currentTimeMillis() - stage4StartedAt;
            long stage4Nodes = LegacyPatternMipSupport.safeNodes(solver);
            log.info("Stage4 solve: status={}, elapsedMs={}, nodes={}/{}, wallLimitMs={}",
                    status, stage4ElapsedMs, stage4Nodes, nodeLimit, stage4TimeLimit);
            if (status != MPSolver.ResultStatus.OPTIMAL && status != MPSolver.ResultStatus.FEASIBLE) {
                log.warn("Stage4 returned {}", status);
                return null;
            }

            return extractNonNullSolution(patterns, xVars);
        } catch (Exception e) {
            log.error("Stage4 failed", e);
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
            boolean enforceWasteCap,
            int minUsage,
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
            if (usage < minUsage) {
                return false;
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
        if (enforceWasteCap && LegacyPatternMipSupport.calculateTotalWaste(warmStart, totalWidth) > maxTotalWaste) {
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
        log.info("Stage4 warm start applied: baselinePatterns={}, hintedVars={}",
                warmStart.size(), hintVars.size());
    }
}
