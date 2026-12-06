package changyang.cut.apsmodule.generator.NewSolver.mip;

import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * LegacyOrderPatternSelectionSolver 的共享 MIP 基础设施、度量化工具与阶段结果记录。
 */
final class LegacyPatternMipSupport {

    static final int MIN_USAGE_THRESHOLD = 4;
    static final double SMALL_USAGE_PENALTY = 0.02;

    /**
     * 固定 SCIP 随机化种子并使用 CPU 时钟（timing/clocktype=1）：
     * 1. 保证相同输入 -> 相同解；
     * 2. 在 Windows 上规避 wallclock(time(NULL)) 的 1 秒整数粒度导致的短时限整点暴毙问题。
     */
    static final String SCIP_DETERMINISTIC_PARAMS =
            "randomization/randomseedshift = 0\n"
          + "randomization/permutationseed = 0\n"
          + "randomization/lpseed = 0\n"
          + "timing/clocktype = 1\n";

    record Stage1Result(
            Map<PatternCandidate, Integer> solution,
            int totalUnder,
            int totalOver,
            boolean optimal) {

        Stage1Result {
            solution = Collections.unmodifiableMap(new LinkedHashMap<>(solution));
        }
    }

    record StageSolution(
            Map<PatternCandidate, Integer> solution,
            boolean optimal) {
    }

    private LegacyPatternMipSupport() {
    }

    static String scipParams(SolverParameters params) {
        int s = params.getALayerScipSeed();
        if (s == 0) {
            return SCIP_DETERMINISTIC_PARAMS;
        }
        return "randomization/randomseedshift = " + s + "\n"
             + "randomization/permutationseed = " + s + "\n"
             + "randomization/lpseed = " + s + "\n"
             + "timing/clocktype = 1\n";
    }

    static MPSolver createMIPSolver(SolverParameters params) {
        OrToolsNativeLoader.ensureLoaded();
        MPSolver solver = MPSolver.createSolver("SCIP");
        if (solver != null) {
            // 仅 SCIP 接受该参数串；CBC 回退路径不应用。
            solver.setSolverSpecificParametersAsString(scipParams(params));
            // 单线程：多线程 MIP 是非确定性的经典来源（线程竞争与种子无关）。
            try { solver.setNumThreads(1); } catch (Exception ignored) {}
            return solver;
        }
        return MPSolver.createSolver("CBC");
    }

    static Map<PatternCandidate, Integer> extractSolution(
            List<PatternCandidate> patterns, List<MPVariable> xVars) {
        Map<PatternCandidate, Integer> solution = new LinkedHashMap<>();
        for (int i = 0; i < patterns.size(); i++) {
            int usage = (int) Math.round(xVars.get(i).solutionValue());
            if (usage > 0) {
                solution.put(patterns.get(i), usage);
            }
        }
        return solution;
    }

    static long safeNodes(MPSolver solver) {
        try {
            return solver.nodes();
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    static boolean isFeasible(Map<PatternCandidate, Integer> solution, Map<Integer, Integer> demands) {
        if (solution == null || solution.isEmpty()) {
            return false;
        }
        Map<Integer, Integer> production = calculateProduction(solution);
        for (Map.Entry<Integer, Integer> demandEntry : demands.entrySet()) {
            if (production.getOrDefault(demandEntry.getKey(), 0) < demandEntry.getValue()) {
                return false;
            }
        }
        return true;
    }

    static int calculateTotalWaste(Map<PatternCandidate, Integer> solution, int totalWidth) {
        return solution.entrySet().stream()
                .mapToInt(entry -> entry.getKey().getRealWaste(totalWidth) * entry.getValue())
                .sum();
    }

    static int calculateTotalOver(Map<PatternCandidate, Integer> solution,
            Map<Integer, Integer> demands) {
        Map<Integer, Integer> production = calculateProduction(solution);
        return demands.entrySet().stream()
                .mapToInt(entry -> Math.max(
                        0, production.getOrDefault(entry.getKey(), 0) - entry.getValue()))
                .sum();
    }

    static Map<Integer, Integer> calculateProduction(Map<PatternCandidate, Integer> solution) {
        Map<Integer, Integer> produced = new LinkedHashMap<>();
        for (Map.Entry<PatternCandidate, Integer> entry : solution.entrySet()) {
            for (Map.Entry<Integer, Integer> cut : entry.getKey().getPattern().entrySet()) {
                produced.merge(cut.getKey(), cut.getValue() * entry.getValue(), Integer::sum);
            }
        }
        return produced;
    }

    static int solutionSignatureHash(Map<PatternCandidate, Integer> solution) {
        return solution.entrySet().stream()
                .map(entry -> entry.getKey().signature() + "x" + entry.getValue())
                .sorted()
                .collect(Collectors.joining("|"))
                .hashCode();
    }

    static Set<Integer> mergeForcedAllowOverWidths(Set<Integer> allowOverSet, SolverParameters params) {
        Set<Integer> merged = new HashSet<>(allowOverSet);
        merged.addAll(params.getForceAllowOverWidths());
        return merged;
    }

    static int gcd(int a, int b) {
        while (b != 0) {
            int temp = b;
            b = a % b;
            a = temp;
        }
        return a;
    }

    /**
     * 计算单花型使用次数的数学精确紧上界 U_i：
     * 任意可行解中，对花型包含的每个宽幅 w 均满足 a_{i,w} * x_i <= demand_w + overCap_w，
     * 收紧 x_i 上界与 Stage4 的 bigM (x_i <= U_i * y_i) 不损失任何合法解，但可显著强化 LP 松弛与 SCIP 剪枝。
     */
    static int tightPatternUpperBound(
            PatternCandidate pattern,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int maxOverCap,
            int maxTotalRollsCap) {
        int ub = Math.max(0, maxTotalRollsCap);
        int safeOverCap = Math.max(0, maxOverCap);
        for (Map.Entry<Integer, Integer> cut : pattern.getPattern().entrySet()) {
            int count = cut.getValue();
            if (count <= 0) {
                continue;
            }
            int width = cut.getKey();
            long allowed = (long) demands.getOrDefault(width, 0)
                    + (allowOverSet.contains(width) ? (long) safeOverCap : 0L);
            long widthUbLong = allowed <= 0L ? 0L : allowed / count;
            int widthUb = (int) Math.min(ub, widthUbLong);
            if (widthUb < ub) {
                ub = widthUb;
                if (ub == 0) {
                    return 0;
                }
            }
        }
        return ub;
    }

    static int ceilToStep(int value, int step) {
        return ((value + step - 1) / step) * step;
    }

    static void addDemandConstraints(
            MPSolver solver,
            List<PatternCandidate> patterns,
            Map<Integer, Integer> demands,
            List<MPVariable> xVars,
            Map<Integer, MPVariable> underVars,
            Map<Integer, MPVariable> overVars) {
        for (Map.Entry<Integer, Integer> demandEntry : demands.entrySet()) {
            int width = demandEntry.getKey();
            int demand = demandEntry.getValue();
            MPConstraint constraint = solver.makeConstraint(demand, demand, "demand_" + width);
            for (int i = 0; i < patterns.size(); i++) {
                int count = patterns.get(i).getPattern().getOrDefault(width, 0);
                if (count > 0) {
                    constraint.setCoefficient(xVars.get(i), count);
                }
            }
            if (underVars != null) {
                MPVariable u = underVars.get(width);
                if (u != null) constraint.setCoefficient(u, 1);
            }
            if (overVars != null) {
                MPVariable o = overVars.get(width);
                if (o != null) constraint.setCoefficient(o, -1);
            }
        }
    }

    static void applyWarmHint(
            MPSolver solver,
            List<PatternCandidate> patterns,
            List<MPVariable> xVars,
            Map<PatternCandidate, Integer> warmStart) {
        if (warmStart == null || warmStart.isEmpty()) {
            return;
        }
        Map<String, Integer> warmBySig = new LinkedHashMap<>();
        for (Map.Entry<PatternCandidate, Integer> entry : warmStart.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                warmBySig.merge(entry.getKey().signature(), entry.getValue(), Integer::sum);
            }
        }
        MPVariable[] hintVars = xVars.toArray(new MPVariable[0]);
        double[] hintValues = new double[hintVars.length];
        for (int i = 0; i < patterns.size(); i++) {
            hintValues[i] = warmBySig.getOrDefault(patterns.get(i).signature(), 0);
        }
        solver.setHint(hintVars, hintValues);
    }
}
