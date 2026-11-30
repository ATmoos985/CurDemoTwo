package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.slitting.ConstrainedSlittingSolver.FeasiblePattern;
import com.example.cutdemotwo.algorithm.slitting.ConstrainedSlittingSolver.GroupKey;
import com.example.cutdemotwo.algorithm.slitting.ConstrainedSlittingSolver.RollSpec;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;

import java.math.BigInteger;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * ConstrainedSlittingSolver 的统一整数规划求解器：
 * Stage1 最小化欠产、超产与母卷总耗用面积（使用逐列数学紧上界加速）；
 * Stage2（QUALITY 模式）在严格锁定 Stage1 最优指标的前提下，以纯整数目标最小化激活排刀组数 sum(y_i)。
 */
final class ConstrainedSlittingMipSolver {

    private ConstrainedSlittingMipSolver() {}

    static Map<Integer, Integer> solveUnifiedMip(
            SlittingProblem problem,
            Map<GroupKey, TreeMap<Integer, Integer>> groupDemands,
            List<RollSpec> rollSpecs,
            List<FeasiblePattern> allPatterns,
            long deadlineNanos
    ) {
        boolean qualityMode = "QUALITY".equals(problem.profile());
        long remainingTotalMs = Math.max(500L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
        long stage1LimitMs = qualityMode && remainingTotalMs >= 2_500L
                ? Math.max(1_500L, remainingTotalMs * 75 / 100)
                : remainingTotalMs;
        Map<Integer, Integer> stage1 = solveUnifiedMipStage1(
                problem, groupDemands, rollSpecs, allPatterns, stage1LimitMs);
        if (stage1.isEmpty() || !qualityMode || stage1.size() <= 1) {
            return stage1;
        }
        long stage2LimitMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (stage2LimitMs < 500L) {
            return stage1;
        }
        Map<Integer, Integer> stage2 = solveUnifiedMipStage2MinimizePatterns(
                problem, groupDemands, rollSpecs, allPatterns, stage1, stage2LimitMs);
        return stage2.isEmpty() ? stage1 : stage2;
    }

    private static int tightUpperBound(
            FeasiblePattern fp,
            Map<GroupKey, TreeMap<Integer, Integer>> groupDemands,
            int totalOverCap,
            RollSpec spec,
            int groupMaxRep
    ) {
        int ub = groupMaxRep;
        if (spec.availableRolls() != null) {
            ub = Math.min(ub, spec.availableRolls());
        }
        TreeMap<Integer, Integer> demands = groupDemands.get(fp.groupKey());
        if (demands != null) {
            long safeOverCap = Math.max(0L, totalOverCap);
            for (int j = 0; j < fp.widths().length; j++) {
                int cnt = fp.counts()[j];
                if (cnt > 0) {
                    long allowed = (long) demands.getOrDefault(fp.widths()[j], 0) + safeOverCap;
                    long widthUbLong = allowed <= 0L ? 0L : allowed / cnt;
                    int widthUb = (int) Math.min(ub, widthUbLong);
                    if (widthUb < ub) {
                        ub = widthUb;
                    }
                }
            }
        }
        return Math.max(0, ub);
    }

    private static Map<Integer, Integer> solveUnifiedMipStage1(
            SlittingProblem problem,
            Map<GroupKey, TreeMap<Integer, Integer>> groupDemands,
            List<RollSpec> rollSpecs,
            List<FeasiblePattern> allPatterns,
            long timeLimitMs
    ) {
        MPSolver mip = MPSolver.createSolver("SCIP");
        if (mip == null) {
            mip = MPSolver.createSolver("CBC");
        }
        if (mip == null) {
            throw new IllegalStateException("无法创建 OR-Tools 整数规划求解器（SCIP/CBC）");
        }
        try {
            mip.setTimeLimit(Math.max(500L, timeLimitMs));
            mip.setNumThreads(1);
            if (mip.solverVersion().toUpperCase().contains("SCIP")) {
                mip.setSolverSpecificParametersAsString(
                        "randomization/randomseedshift = 0\n"
                                + "randomization/permutationseed = 0\n"
                                + "randomization/lpseed = 0\n"
                                + "timing/clocktype = 1\n");
            }

            MPObjective objective = mip.objective();
            objective.setMinimization();

            double maxCarArea = 1.0;
            for (FeasiblePattern fp : allPatterns) {
                double area = (double) fp.motherWidthMm() * fp.groupKey().lengthMm();
                if (area > maxCarArea) {
                    maxCarArea = area;
                }
            }
            long totalDemandStrips = 0L;
            Map<GroupKey, Integer> groupMaxReps = new HashMap<>();
            for (var e : groupDemands.entrySet()) {
                int sumD = e.getValue().values().stream().mapToInt(Integer::intValue).sum();
                totalDemandStrips += sumD;
                groupMaxReps.put(e.getKey(), sumD + problem.totalOverCap());
            }
            double overWeight = Math.max(100.0, totalDemandStrips * 2.0 + 10.0);
            double minUnderForLex = Math.min(1e8, overWeight * (Math.max(1L, problem.totalOverCap()) + 10.0));
            double configuredUnder = problem.underPenalty() != null && problem.underPenalty() > 0.0
                    ? Math.max(10_000.0, problem.underPenalty())
                    : 100_000.0;
            double underWeight = Math.max(minUnderForLex, configuredUnder);

            MPVariable[] xVars = new MPVariable[allPatterns.size()];
            MPConstraint totalProducedConstraint = mip.makeConstraint(0.0, 100_000.0, "max_total_produced");
            Map<Integer, MPConstraint> rollCapConstraints = new HashMap<>();
            for (RollSpec spec : rollSpecs) {
                if (spec.availableRolls() != null) {
                    rollCapConstraints.put(spec.specIndex(),
                            mip.makeConstraint(0.0, spec.availableRolls(), "roll_cap_" + spec.motherWidthMm()));
                }
            }

            for (int i = 0; i < allPatterns.size(); i++) {
                FeasiblePattern fp = allPatterns.get(i);
                int ub = tightUpperBound(fp, groupDemands, problem.totalOverCap(),
                        rollSpecs.get(fp.specIndex()), groupMaxReps.getOrDefault(fp.groupKey(), 1));
                MPVariable x = mip.makeIntVar(0.0, ub, "x_" + i);
                xVars[i] = x;

                double normalizedMotherArea = ((double) fp.motherWidthMm() * fp.groupKey().lengthMm()) / maxCarArea;
                objective.setCoefficient(x, normalizedMotherArea + 1e-4 + (fp.tailEdgeMm() / (double) Math.max(1, fp.motherWidthMm())) * 1e-5);
                totalProducedConstraint.setCoefficient(x, fp.totalStrips());

                MPConstraint rollCap = rollCapConstraints.get(fp.specIndex());
                if (rollCap != null) {
                    rollCap.setCoefficient(x, 1.0);
                }
            }

            MPConstraint globalOverCap = mip.makeConstraint(0.0, problem.totalOverCap(), "global_over_cap");
            Map<String, MPConstraint> demandConstraints = new LinkedHashMap<>();

            for (var entry : groupDemands.entrySet()) {
                GroupKey gk = entry.getKey();
                for (var wd : entry.getValue().entrySet()) {
                    int width = wd.getKey();
                    int demand = wd.getValue();
                    String key = gk.lengthMm() + "|" + gk.surfaceTreatment() + "|" + width;
                    MPConstraint c = mip.makeConstraint(demand, demand, "dem_" + key);
                    MPVariable under = mip.makeIntVar(0.0, demand, "under_" + key);
                    MPVariable over = mip.makeIntVar(0.0, problem.totalOverCap(), "over_" + key);
                    c.setCoefficient(under, 1.0);
                    c.setCoefficient(over, -1.0);
                    objective.setCoefficient(under, underWeight);
                    objective.setCoefficient(over, overWeight);
                    globalOverCap.setCoefficient(over, 1.0);
                    demandConstraints.put(key, c);
                }
            }

            for (int i = 0; i < allPatterns.size(); i++) {
                FeasiblePattern fp = allPatterns.get(i);
                for (int j = 0; j < fp.widths().length; j++) {
                    if (fp.counts()[j] > 0) {
                        String key = fp.groupKey().lengthMm() + "|" + fp.groupKey().surfaceTreatment() + "|" + fp.widths()[j];
                        MPConstraint c = demandConstraints.get(key);
                        if (c != null) {
                            c.setCoefficient(xVars[i], fp.counts()[j]);
                        }
                    }
                }
            }

            MPSolver.ResultStatus status = mip.solve();
            if (status != MPSolver.ResultStatus.OPTIMAL && status != MPSolver.ResultStatus.FEASIBLE) {
                return Map.of();
            }

            Map<Integer, Integer> selected = new LinkedHashMap<>();
            for (int i = 0; i < xVars.length; i++) {
                int reps = (int) Math.round(xVars[i].solutionValue());
                if (reps > 0) {
                    selected.put(i, reps);
                }
            }
            return selected;
        } finally {
            mip.delete();
        }
    }

    private static Map<Integer, Integer> solveUnifiedMipStage2MinimizePatterns(
            SlittingProblem problem,
            Map<GroupKey, TreeMap<Integer, Integer>> groupDemands,
            List<RollSpec> rollSpecs,
            List<FeasiblePattern> allPatterns,
            Map<Integer, Integer> stage1,
            long timeLimitMs
    ) {
        Map<String, Integer> produced = new HashMap<>();
        BigInteger stage1MotherArea = BigInteger.ZERO;
        int stage1Cars = 0;
        for (var e : stage1.entrySet()) {
            FeasiblePattern fp = allPatterns.get(e.getKey());
            int reps = e.getValue();
            stage1Cars += reps;
            BigInteger patternArea = BigInteger.valueOf(fp.motherWidthMm())
                    .multiply(BigInteger.valueOf(fp.groupKey().lengthMm()))
                    .multiply(BigInteger.valueOf(reps));
            stage1MotherArea = stage1MotherArea.add(patternArea);
            for (int j = 0; j < fp.widths().length; j++) {
                if (fp.counts()[j] > 0) {
                    String key = fp.groupKey().lengthMm() + "|" + fp.groupKey().surfaceTreatment() + "|" + fp.widths()[j];
                    produced.merge(key, fp.counts()[j] * reps, Integer::sum);
                }
            }
        }
        int stage1Under = 0;
        int stage1Over = 0;
        for (var entry : groupDemands.entrySet()) {
            GroupKey gk = entry.getKey();
            for (var wd : entry.getValue().entrySet()) {
                String key = gk.lengthMm() + "|" + gk.surfaceTreatment() + "|" + wd.getKey();
                int p = produced.getOrDefault(key, 0);
                stage1Under += Math.max(0, wd.getValue() - p);
                stage1Over += Math.max(0, p - wd.getValue());
            }
        }
        if (stage1Under > 0) {
            return Map.of();
        }

        MPSolver mip = MPSolver.createSolver("SCIP");
        if (mip == null) {
            mip = MPSolver.createSolver("CBC");
        }
        if (mip == null) {
            return Map.of();
        }
        try {
            mip.setTimeLimit(Math.max(500L, Math.min(timeLimitMs, 15_000L)));
            mip.setNumThreads(1);
            if (mip.solverVersion().toUpperCase().contains("SCIP")) {
                mip.setSolverSpecificParametersAsString(
                        "randomization/randomseedshift = 0\n"
                                + "randomization/permutationseed = 0\n"
                                + "randomization/lpseed = 0\n"
                                + "timing/clocktype = 1\n"
                                + "limits/nodes = 400\n"
                                + "limits/stallnodes = 120\n"
                                + "heuristics/rins/freq = 5\n"
                                + "heuristics/feaspump/freq = 5\n");
            }

            MPObjective objective = mip.objective();
            objective.setMinimization();

            Map<GroupKey, Integer> groupMaxReps = new HashMap<>();
            for (var e : groupDemands.entrySet()) {
                int sumD = e.getValue().values().stream().mapToInt(Integer::intValue).sum();
                groupMaxReps.put(e.getKey(), Math.min(stage1Cars, sumD + stage1Over));
            }

            double maxCarArea = 1.0;
            for (FeasiblePattern fp : allPatterns) {
                double area = (double) fp.motherWidthMm() * fp.groupKey().lengthMm();
                if (area > maxCarArea) {
                    maxCarArea = area;
                }
            }
            double normalizedStage1Area = stage1MotherArea.doubleValue() / maxCarArea;
            double areaTolerance = Math.max(1e-6, normalizedStage1Area * 1e-9);

            MPVariable[] xVars = new MPVariable[allPatterns.size()];
            MPVariable[] yVars = new MPVariable[allPatterns.size()];
            MPConstraint totalProducedCap = mip.makeConstraint(0.0, 100_000.0, "max_total_produced");
            MPConstraint carsCap = mip.makeConstraint(0.0, stage1Cars, "cars_cap");
            MPConstraint areaCap = mip.makeConstraint(0.0, normalizedStage1Area + areaTolerance, "area_cap");
            MPConstraint patCap = mip.makeConstraint(0.0, stage1.size(), "pat_cap");
            Map<Integer, MPConstraint> rollCapConstraints = new HashMap<>();
            for (RollSpec spec : rollSpecs) {
                if (spec.availableRolls() != null) {
                    rollCapConstraints.put(spec.specIndex(),
                            mip.makeConstraint(0.0, spec.availableRolls(), "roll_cap_" + spec.motherWidthMm()));
                }
            }

            for (int i = 0; i < allPatterns.size(); i++) {
                FeasiblePattern fp = allPatterns.get(i);
                int ub = Math.max(
                        tightUpperBound(fp, groupDemands, stage1Over,
                                rollSpecs.get(fp.specIndex()), groupMaxReps.getOrDefault(fp.groupKey(), 1)),
                        stage1.getOrDefault(i, 0));
                MPVariable x = mip.makeIntVar(0.0, ub, "x_" + i);
                MPVariable y = mip.makeBoolVar("y_" + i);
                xVars[i] = x;
                yVars[i] = y;

                MPConstraint link = mip.makeConstraint(-MPSolver.infinity(), 0.0, "link_" + i);
                link.setCoefficient(x, 1.0);
                link.setCoefficient(y, -Math.max(1, ub));

                // 纯整数目标 sum(y_i) 激活 SCIP 整数目标取整剪枝
                objective.setCoefficient(y, 1.0);
                totalProducedCap.setCoefficient(x, fp.totalStrips());
                carsCap.setCoefficient(x, 1.0);
                areaCap.setCoefficient(x, ((double) fp.motherWidthMm() * fp.groupKey().lengthMm()) / maxCarArea);
                patCap.setCoefficient(y, 1.0);

                MPConstraint rollCap = rollCapConstraints.get(fp.specIndex());
                if (rollCap != null) {
                    rollCap.setCoefficient(x, 1.0);
                }
            }

            MPConstraint globalOverCap = stage1Over > 0
                    ? mip.makeConstraint(0.0, stage1Over, "global_over_cap")
                    : null;
            Map<String, MPConstraint> demandConstraints = new LinkedHashMap<>();
            Map<String, MPVariable> overVars = new LinkedHashMap<>();
            Map<String, Integer> demandByKey = new LinkedHashMap<>();
            for (var entry : groupDemands.entrySet()) {
                GroupKey gk = entry.getKey();
                for (var wd : entry.getValue().entrySet()) {
                    int demand = wd.getValue();
                    String key = gk.lengthMm() + "|" + gk.surfaceTreatment() + "|" + wd.getKey();
                    MPConstraint c = mip.makeConstraint(demand, demand, "dem_" + key);
                    demandByKey.put(key, demand);
                    if (stage1Over > 0) {
                        MPVariable over = mip.makeIntVar(0.0, stage1Over, "over_" + key);
                        c.setCoefficient(over, -1.0);
                        globalOverCap.setCoefficient(over, 1.0);
                        overVars.put(key, over);
                    }
                    demandConstraints.put(key, c);
                }
            }
            for (int i = 0; i < allPatterns.size(); i++) {
                FeasiblePattern fp = allPatterns.get(i);
                for (int j = 0; j < fp.widths().length; j++) {
                    if (fp.counts()[j] > 0) {
                        String key = fp.groupKey().lengthMm() + "|" + fp.groupKey().surfaceTreatment() + "|" + fp.widths()[j];
                        MPConstraint c = demandConstraints.get(key);
                        if (c != null) {
                            c.setCoefficient(xVars[i], fp.counts()[j]);
                        }
                    }
                }
            }

            // 完整热启动（含 x, y 及 stage1Over > 0 时的全部 over 变量），保证 SCIP 直接接收初始可行解
            int hintSize = allPatterns.size() * 2 + overVars.size();
            MPVariable[] hintVars = new MPVariable[hintSize];
            double[] hintVals = new double[hintSize];
            int hIdx = 0;
            for (int i = 0; i < allPatterns.size(); i++) {
                int reps = stage1.getOrDefault(i, 0);
                hintVars[hIdx] = xVars[i];
                hintVals[hIdx++] = reps;
                hintVars[hIdx] = yVars[i];
                hintVals[hIdx++] = reps > 0 ? 1.0 : 0.0;
            }
            for (var ov : overVars.entrySet()) {
                int p = produced.getOrDefault(ov.getKey(), 0);
                int d = demandByKey.getOrDefault(ov.getKey(), 0);
                hintVars[hIdx] = ov.getValue();
                hintVals[hIdx++] = Math.max(0, p - d);
            }
            mip.setHint(hintVars, hintVals);

            MPSolver.ResultStatus status = mip.solve();
            if (status != MPSolver.ResultStatus.OPTIMAL && status != MPSolver.ResultStatus.FEASIBLE) {
                return Map.of();
            }
            Map<Integer, Integer> selected = new LinkedHashMap<>();
            BigInteger selectedMotherArea = BigInteger.ZERO;
            int selectedCars = 0;
            Map<String, Integer> selectedProduced = new HashMap<>();
            for (int i = 0; i < xVars.length; i++) {
                int reps = (int) Math.round(xVars[i].solutionValue());
                if (reps > 0) {
                    selected.put(i, reps);
                    FeasiblePattern fp = allPatterns.get(i);
                    selectedCars += reps;
                    selectedMotherArea = selectedMotherArea.add(
                            BigInteger.valueOf(fp.motherWidthMm())
                                    .multiply(BigInteger.valueOf(fp.groupKey().lengthMm()))
                                    .multiply(BigInteger.valueOf(reps)));
                    for (int j = 0; j < fp.widths().length; j++) {
                        if (fp.counts()[j] > 0) {
                            String key = fp.groupKey().lengthMm() + "|" + fp.groupKey().surfaceTreatment() + "|" + fp.widths()[j];
                            selectedProduced.merge(key, fp.counts()[j] * reps, Integer::sum);
                        }
                    }
                }
            }
            if (selected.isEmpty() || selected.size() > stage1.size()
                    || selectedCars > stage1Cars || selectedMotherArea.compareTo(stage1MotherArea) > 0) {
                return Map.of();
            }
            int selectedOver = 0;
            for (var entry : groupDemands.entrySet()) {
                GroupKey gk = entry.getKey();
                for (var wd : entry.getValue().entrySet()) {
                    String key = gk.lengthMm() + "|" + gk.surfaceTreatment() + "|" + wd.getKey();
                    int p = selectedProduced.getOrDefault(key, 0);
                    if (p < wd.getValue()) {
                        return Map.of();
                    }
                    selectedOver += p - wd.getValue();
                }
            }
            return selectedOver <= stage1Over ? selected : Map.of();
        } finally {
            mip.delete();
        }
    }
}
