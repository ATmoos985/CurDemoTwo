package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.mip.FullSpaceL1LowerBoundProver;
import changyang.cut.apsmodule.generator.NewSolver.mip.OrToolsV2FullSpaceEnhancer;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompletePatternEnumerator;
import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * OR-Tools 1D v2 可配置批量规整适配器：
 * 复用 {@link SlittingBatchRegularizationPlanner} 共享奇偶分解/半空间规划器，
 * 回调 {@link OrToolsV2FullSpaceEnhancer#solveWithMinPatternUsage} 原生求解带最小批量硬下界的半空间子问题。
 */
final class OrToolsBatchRegularizationAdapter {
    private static final Logger log = LoggerFactory.getLogger(OrToolsBatchRegularizationAdapter.class);
    private static final int DEFAULT_MAX_DISTINCT_WIDTHS = 6;
    private static final int FAST_LARGE_POOL_THRESHOLD = 2_000;
    private static final int FAST_IR_L1_POOL_CAP = 300;
    private static final double LP_EPS = 1e-7;

    private OrToolsBatchRegularizationAdapter() {}

    record AttemptOutcome(OrToolsSlittingDiagnostics.DetailedResult detailed, String fallbackReason) {}

    private record GroupKey(long lengthMm, String surfaceTreatment) implements Comparable<GroupKey> {
        @Override
        public int compareTo(GroupKey other) {
            int cmp = Long.compare(this.lengthMm, other.lengthMm);
            return cmp != 0 ? cmp : this.surfaceTreatment.compareTo(other.surfaceTreatment);
        }
    }

    private record SolvedGroup(
            GroupKey key,
            List<SlittingProblem.Order> orders,
            List<SlittingBatchRegularizationPlanner.PatternUsage> patterns,
            List<SlittingResult.Pattern> explicitPatterns
    ) {}

    static OrToolsSlittingDiagnostics.DetailedResult assembleSoftFloorResult(
            SlittingProblem problem, long started, SoftFloorSlittingPlanner.Solution plan) {
        List<SolvedGroup> groups = new ArrayList<>();
        for (var patterns : plan.patterns()) {
            var first = patterns.get(0);
            groups.add(new SolvedGroup(new GroupKey(first.lengthMm(), first.surfaceTreatment()),
                    List.of(), List.of(), patterns));
        }
        boolean even = SlittingProblem.BATCH_REG_EVEN_HALFSPACE.equals(problem.effectiveBatchRegularizationMode());
        String mode = even ? SlittingProblem.BATCH_REG_OFF : problem.effectiveBatchRegularizationMode();
        var result = assembleVerifiedResult(problem, groups, plan.rollsLowerBound(), mode);
        if (even) result = withFallbackSummary(problem, result, "软收尾方案按零超产与车数优先处理");
        result = SoftFloorSlittingPlanner.summarize(problem, result, plan.bottlenecks());
        var diag = new OrToolsSlittingDiagnostics(plan.rollsLowerBound(), plan.proven(), 0, false,
                "SOFT_FLOOR", "GLOP+SCIP", plan.columns(), false, System.currentTimeMillis() - started);
        return new OrToolsSlittingDiagnostics.DetailedResult(result, diag);
    }

    /**
     * 精确解路径调度共享 {@link HsSprSequenceOptimizer}（GLOP + SCIP 9.10 单线程节点受限确定性子求解器）。
     * 任一工艺组无严格 0 超产可行解或超出安全枚举上限时，返回带原因的空结果由主引擎回退至 CuttingSolver。
     */
    static AttemptOutcome trySolveHsSpr(SlittingProblem problem, long internalBudgetMs, long kernelStartedAt) {
        if (problem.orders().size() < 2 || internalBudgetMs < 3_000L) {
            return new AttemptOutcome(null, null);
        }
        ComputationCancellation.check();

        TreeMap<GroupKey, List<SlittingProblem.Order>> groups = new TreeMap<>();
        for (SlittingProblem.Order order : problem.orders()) {
            groups.computeIfAbsent(new GroupKey(order.lengthMm(), order.surfaceTreatment()), k -> new ArrayList<>())
                    .add(order);
        }
        int maxDistinct = problem.maxDistinctWidths() != null
                ? problem.maxDistinctWidths() : DEFAULT_MAX_DISTINCT_WIDTHS;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(internalBudgetMs);

        List<SolvedGroup> solvedGroups = new ArrayList<>(groups.size());
        int totalOrigRollsLb = 0;
        int totalRollsLb = 0;
        int totalPatternsLb = 0;
        int totalEnumerated = 0;
        boolean allL1Proven = true;
        int remainingGroups = groups.size();

        try (OrToolsHsSprSubSolver subSolver = new OrToolsHsSprSubSolver()) {
            for (Map.Entry<GroupKey, List<SlittingProblem.Order>> entry : groups.entrySet()) {
                ComputationCancellation.check();
                GroupKey gk = entry.getKey();
                List<SlittingProblem.Order> groupOrders = entry.getValue();
                long remMs = Math.max(500L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                long groupBudgetMs = Math.max(1_000L, remMs / Math.max(1, remainingGroups));
                long groupDeadline = Math.min(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(groupBudgetMs));
                remainingGroups--;

                if (groupOrders.size() < 2) {
                    return new AttemptOutcome(null, "存在单订单工艺组，转由标准精确求解器处理");
                }
                TreeMap<Integer, Integer> demandByWidth = new TreeMap<>();
                for (SlittingProblem.Order o : groupOrders) {
                    demandByWidth.merge(o.widthMm(), o.quantity(), Integer::sum);
                }
                int m = demandByWidth.size();
                int[] widths = new int[m];
                int[] demands = new int[m];
                int wi = 0;
                for (Map.Entry<Integer, Integer> de : demandByWidth.entrySet()) {
                    widths[wi] = de.getKey();
                    demands[wi] = de.getValue();
                    wi++;
                }

                HighsPatternEnumerator.EnumeratedPatterns strictEnum = HighsPatternEnumerator.enumerate(
                        widths, demands,
                        problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                        maxDistinct, 0, false, HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, groupDeadline);
                if (strictEnum.truncated() || strictEnum.timedOut() || strictEnum.patternCount() == 0) {
                    return new AttemptOutcome(null, "严格区间物理枚举为空或超过安全上限");
                }

                HsSprSequenceOptimizer.GroupOutcome hsOut = HsSprSequenceOptimizer.optimizeGroup(
                        problem, gk.lengthMm(), gk.surfaceTreatment(), groupOrders, strictEnum, subSolver, groupDeadline);
                if (!hsOut.feasible() || hsOut.patterns().isEmpty()) {
                    return new AttemptOutcome(null, hsOut.fallbackReason());
                }
                totalOrigRollsLb += hsOut.rollsLowerBound();
                totalRollsLb += hsOut.rollsLowerBound();
                totalPatternsLb += hsOut.patterns().size();
                totalEnumerated += hsOut.enumeratedPatterns();
                allL1Proven &= hsOut.l1Proven();
                solvedGroups.add(new SolvedGroup(gk, groupOrders, List.of(), hsOut.patterns()));
            }
        }

        String appliedMode = problem.isBatchRegularizationEnabled()
                ? problem.effectiveBatchRegularizationMode()
                : SlittingProblem.BATCH_REG_OFF;
        SlittingResult result = assembleVerifiedResult(problem, solvedGroups, totalOrigRollsLb, appliedMode);
        long elapsedMs = System.currentTimeMillis() - kernelStartedAt;
        OrToolsSlittingDiagnostics diag = new OrToolsSlittingDiagnostics(
                totalRollsLb, allL1Proven, totalPatternsLb, false,
                "HS_SPR_V4", "GLOP+SCIP", totalEnumerated, true, elapsedMs);
        return new AttemptOutcome(new OrToolsSlittingDiagnostics.DetailedResult(result, diag), null);
    }

    /**
     * 快捷预览（FAST）中大规模全空间零超产快速通道：
     * 对全量合法空间 {@code |P| > 2,000}（如 85/110 单 d4/d5）直接复用 GLOP 热启 IR-L1 稀疏发现 + 纯车数最小化 SCIP MIP，
     * 在数秒内稳定返回理论最小车数且严格零超产解，规避小池 ColGen 在短时限下的误报超产与超时；
     * 若中小池、零超产不可行、截断或超出预算，立即安全返回空结果交由标准通道兜底。
     */
    static AttemptOutcome trySolveFastPreview(
            SlittingProblem problem,
            long internalBudgetMs,
            long kernelStartedAt,
            String batchRegFallbackReason
    ) {
        if (problem.orders().size() < 12 || internalBudgetMs < 2_500L) {
            return new AttemptOutcome(null, null);
        }
        ComputationCancellation.check();

        TreeMap<GroupKey, List<SlittingProblem.Order>> groups = new TreeMap<>();
        for (SlittingProblem.Order order : problem.orders()) {
            groups.computeIfAbsent(new GroupKey(order.lengthMm(), order.surfaceTreatment()), k -> new ArrayList<>())
                    .add(order);
        }
        if (groups.size() > 6) {
            return new AttemptOutcome(null, null);
        }

        int maxDistinct = problem.maxDistinctWidths() != null
                ? problem.maxDistinctWidths() : DEFAULT_MAX_DISTINCT_WIDTHS;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(internalBudgetMs);
        List<SolvedGroup> solvedGroups = new ArrayList<>(groups.size());
        int totalOrigRollsLb = 0;
        int totalEnumerated = 0;
        boolean anyLargePool = false;
        int remainingGroups = groups.size();

        try (OrToolsHsSprSubSolver subSolver = new OrToolsHsSprSubSolver()) {
            for (Map.Entry<GroupKey, List<SlittingProblem.Order>> entry : groups.entrySet()) {
                ComputationCancellation.check();
                GroupKey gk = entry.getKey();
                List<SlittingProblem.Order> groupOrders = entry.getValue();
                long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remMs < 1_500L) {
                    return new AttemptOutcome(null, null);
                }
                long groupBudgetMs = Math.max(1_000L, remMs / Math.max(1, remainingGroups));
                long groupDeadline = Math.min(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(groupBudgetMs));
                remainingGroups--;

                TreeMap<Integer, Integer> demandByWidth = new TreeMap<>();
                for (SlittingProblem.Order o : groupOrders) {
                    demandByWidth.merge(o.widthMm(), o.quantity(), Integer::sum);
                }
                int m = demandByWidth.size();
                int[] widths = new int[m];
                int[] demands = new int[m];
                int wi = 0;
                for (Map.Entry<Integer, Integer> de : demandByWidth.entrySet()) {
                    widths[wi] = de.getKey();
                    demands[wi] = de.getValue();
                    wi++;
                }

                HighsPatternEnumerator.EnumeratedPatterns ep = HighsPatternEnumerator.enumerate(
                        widths, demands,
                        problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                        maxDistinct, 0, false, HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, groupDeadline);
                if (ep.truncated() || ep.timedOut() || ep.patternCount() == 0) {
                    return new AttemptOutcome(null, null);
                }
                if (ep.patternCount() <= FAST_LARGE_POOL_THRESHOLD) {
                    if (groups.size() == 1) {
                        return new AttemptOutcome(null, null);
                    }
                    // 多组时若仅靠小池则最后若全部都是小池仍回退，保持小池行为一致
                } else {
                    anyLargePool = true;
                }

                List<SlittingBatchRegularizationPlanner.PatternUsage> usages = solveFastZeroOverGroup(
                        ep, problem.maxWidthMm(), subSolver, groupDeadline);
                if (usages == null || usages.isEmpty()) {
                    return new AttemptOutcome(null, null);
                }
                int groupRolls = usages.stream().mapToInt(SlittingBatchRegularizationPlanner.PatternUsage::repetitions).sum();
                totalOrigRollsLb += groupRolls;
                totalEnumerated += ep.patternCount();
                solvedGroups.add(new SolvedGroup(gk, groupOrders, usages, null));
            }
        }

        if (!anyLargePool) {
            return new AttemptOutcome(null, null);
        }
        SlittingResult result = assembleVerifiedResult(
                problem, solvedGroups, totalOrigRollsLb, SlittingProblem.BATCH_REG_OFF);
        result = withFallbackSummary(problem, result, batchRegFallbackReason);
        long elapsedMs = System.currentTimeMillis() - kernelStartedAt;
        OrToolsSlittingDiagnostics diag = new OrToolsSlittingDiagnostics(
                totalOrigRollsLb, true, result.patterns().size(), false,
                "FAST_PREVIEW", "GLOP+SCIP", totalEnumerated, true, elapsedMs);
        return new AttemptOutcome(new OrToolsSlittingDiagnostics.DetailedResult(result, diag), null);
    }

    private static List<SlittingBatchRegularizationPlanner.PatternUsage> solveFastZeroOverGroup(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            OrToolsHsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int m = ep.widths().length;
        int n = ep.patternCount();
        int[] caps = new int[n];
        double[] lb = new double[n];
        double[] ub = new double[n];
        double[] obj0 = new double[n];
        for (int col = 0; col < n; col++) {
            int cap = Integer.MAX_VALUE;
            for (int e = ep.colPtr()[col]; e < ep.colPtr()[col + 1]; e++) {
                cap = Math.min(cap, ep.demands()[ep.rowIdx()[e]] / ep.rowVal()[e]);
            }
            caps[col] = cap;
            ub[col] = cap;
            obj0[col] = 1.0 + 1e-6 * (maxWidthMm - ep.pieceWidths()[col]);
        }
        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[m];
        Arrays.fill(sense, HsSprSubSolver.RowSense.EQ);
        double[] rhs = new double[m];
        long demandWidthSum = 0L;
        for (int i = 0; i < m; i++) {
            rhs[i] = ep.demands()[i];
            demandWidthSum += (long) ep.widths()[i] * ep.demands()[i];
        }
        double[] rowVal = new double[ep.rowVal().length];
        for (int i = 0; i < ep.rowVal().length; i++) {
            rowVal[i] = ep.rowVal()[i];
        }

        HsSprSubSolver.LpResult lp0 = subSolver.solveLp(
                new HsSprSubSolver.LpModel(n, m, obj0, lb, ub, sense, rhs, ep.colPtr(), ep.rowIdx(), rowVal),
                deadlineNanos);
        if (!lp0.feasible() || Double.isNaN(lp0.objective())) {
            return null;
        }
        int zLb = Math.max(1, (int) Math.ceil(lp0.objective() - LP_EPS));

        TreeSet<Integer> chosen = new TreeSet<>();
        double[] xPrev = lp0.values();
        for (int j = 0; j < n; j++) {
            if (xPrev[j] > 1e-6 && caps[j] >= 1) {
                chosen.add(j);
            }
        }

        if (n > FAST_IR_L1_POOL_CAP) {
            SplittableRandom rng = new SplittableRandom(99L);
            for (int rnd = 0; rnd < 3; rnd++) {
                if (TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()) < 1_000L) {
                    break;
                }
                double[] weights = new double[n];
                for (int j = 0; j < n; j++) {
                    weights[j] = rnd < 2
                            ? (1.0 / (xPrev[j] + 0.3)) / (caps[j] + 1.0)
                            : (1.0 + 0.15 * rng.nextDouble()) / Math.pow(Math.max(caps[j], 1.0), 0.3);
                }
                HsSprSubSolver.LpResult rl = subSolver.solveLp(
                        new HsSprSubSolver.LpModel(n, m, weights, lb, ub, sense, rhs, ep.colPtr(), ep.rowIdx(), rowVal),
                        deadlineNanos);
                if (rl.feasible()) {
                    xPrev = rl.values();
                    for (int j = 0; j < n; j++) {
                        if (xPrev[j] > 1e-6 && caps[j] >= 1) {
                            chosen.add(j);
                        }
                    }
                }
            }
        } else {
            for (int j = 0; j < n; j++) {
                if (caps[j] >= 1) {
                    chosen.add(j);
                }
            }
        }

        // 先以精确 L1 下界 zLb 双向紧化（几百 ms 级）；若因整数性间隙不可行，自动放宽至 zLb + 2 再尝试一次
        for (int extraCars : new int[]{0, 2}) {
            long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remMs < 600L) {
                break;
            }
            int zCap = zLb + extraCars;
            long extraWasteBudget = Math.max(0L, (long) zCap * maxWidthMm - demandWidthSum);
            TreeSet<Integer> pool = new TreeSet<>(chosen);
            if (n > FAST_IR_L1_POOL_CAP && pool.size() < FAST_IR_L1_POOL_CAP) {
                List<int[]> extras = new ArrayList<>(n);
                for (int j = 0; j < n; j++) {
                    int ew = Math.max(0, maxWidthMm - ep.pieceWidths()[j]);
                    if (!pool.contains(j) && caps[j] >= 1 && ew <= extraWasteBudget) {
                        int score = ep.pieceWidths()[j] + Math.min(caps[j], 30) * 5;
                        extras.add(new int[]{score, j});
                    }
                }
                extras.sort((a, b) -> {
                    int c = Integer.compare(b[0], a[0]);
                    return c != 0 ? c : Integer.compare(a[1], b[1]);
                });
                int[] widthAdded = new int[m];
                int perWidthQuota = Math.max(2, Math.min(8, (FAST_IR_L1_POOL_CAP - pool.size()) / Math.max(1, m)));
                for (int[] item : extras) {
                    if (pool.size() >= FAST_IR_L1_POOL_CAP) break;
                    int j = item[1];
                    boolean needed = false;
                    for (int e = ep.colPtr()[j]; e < ep.colPtr()[j + 1]; e++) {
                        if (widthAdded[ep.rowIdx()[e]] < perWidthQuota) {
                            needed = true;
                            break;
                        }
                    }
                    if (needed && pool.add(j)) {
                        for (int e = ep.colPtr()[j]; e < ep.colPtr()[j + 1]; e++) {
                            widthAdded[ep.rowIdx()[e]]++;
                        }
                    }
                }
                for (int[] item : extras) {
                    if (pool.size() >= FAST_IR_L1_POOL_CAP) break;
                    pool.add(item[1]);
                }
            }

            List<SlittingBatchRegularizationPlanner.PatternUsage> usages = solveTightMinRollsPool(
                    ep, maxWidthMm, caps, pool, zLb, zCap, extraWasteBudget, extraCars == 0, subSolver, deadlineNanos);
            if (usages != null && !usages.isEmpty()) {
                return usages;
            }
        }
        return null;
    }

    private static List<SlittingBatchRegularizationPlanner.PatternUsage> solveTightMinRollsPool(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int[] caps,
            TreeSet<Integer> pool,
            int zLb,
            int zCap,
            long extraWasteBudget,
            boolean exactRollsEquality,
            OrToolsHsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int m = ep.widths().length;
        int k = pool.size();
        if (k == 0) {
            return null;
        }
        int[] cols = new int[k];
        int ci = 0;
        int mNnz = 0;
        for (int orig : pool) {
            cols[ci++] = orig;
            mNnz += ep.colPtr()[orig + 1] - ep.colPtr()[orig];
        }
        // 附加 2 行紧化约束：行 m 为车数界（= zLb 或 <= zCap），行 m+1 为额外废边总预算 sum(ew_j * x_j) <= S_total
        int nRows = m + 2;
        int extraRowsNnz = k * 2;
        int[] mColPtr = new int[k + 1];
        int[] mRowIdx = new int[mNnz + extraRowsNnz];
        double[] mRowVal = new double[mNnz + extraRowsNnz];
        double[] mObj = new double[k];
        double[] mLb = new double[k];
        double[] mUb = new double[k];
        boolean[] mInt = new boolean[k];
        Arrays.fill(mInt, true);

        int ptr = 0;
        for (int j = 0; j < k; j++) {
            int orig = cols[j];
            mColPtr[j] = ptr;
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                mRowIdx[ptr] = ep.rowIdx()[e];
                mRowVal[ptr] = ep.rowVal()[e];
                ptr++;
            }
            mRowIdx[ptr] = m;
            mRowVal[ptr] = 1.0;
            ptr++;
            int ew = Math.max(0, maxWidthMm - ep.pieceWidths()[orig]);
            if (ew > 0) {
                mRowIdx[ptr] = m + 1;
                mRowVal[ptr] = ew;
                ptr++;
            }
            int tightUb = ew > 0 ? (int) Math.min(caps[orig], extraWasteBudget / ew) : caps[orig];
            mUb[j] = Math.min(zCap, Math.max(0, tightUb));
            mObj[j] = 1.0;
        }
        mColPtr[k] = ptr;

        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[nRows];
        double[] rhs = new double[nRows];
        for (int i = 0; i < m; i++) {
            sense[i] = HsSprSubSolver.RowSense.EQ;
            rhs[i] = ep.demands()[i];
        }
        sense[m] = exactRollsEquality ? HsSprSubSolver.RowSense.EQ : HsSprSubSolver.RowSense.LE;
        rhs[m] = zCap;
        sense[m + 1] = HsSprSubSolver.RowSense.LE;
        rhs[m + 1] = extraWasteBudget;

        long remMipMs = Math.max(400L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()) - 300L);
        long mipCapMs = exactRollsEquality ? Math.min(3_500L, remMipMs) : Math.min(4_000L, remMipMs);
        HsSprSubSolver.MipResult mipRes = subSolver.solvePureMinRollsMip(
                new HsSprSubSolver.MipModel(
                        k, nRows, mObj, mLb, mUb, mInt, sense, rhs,
                        mColPtr, mRowIdx, mRowVal, null, 0, mipCapMs),
                deadlineNanos);
        if (!mipRes.feasible()) {
            return null;
        }

        int totalCars = 0;
        List<SlittingBatchRegularizationPlanner.PatternUsage> usages = new ArrayList<>();
        for (int j = 0; j < k; j++) {
            int reps = (int) Math.round(mipRes.values()[j]);
            if (reps <= 0) {
                continue;
            }
            totalCars += reps;
            int orig = cols[j];
            int s = ep.colPtr()[orig];
            int e = ep.colPtr()[orig + 1];
            int len = e - s;
            int[] sw = new int[len];
            int[] sc = new int[len];
            for (int t = 0; t < len; t++) {
                sw[t] = ep.widths()[ep.rowIdx()[s + t]];
                sc[t] = ep.rowVal()[s + t];
            }
            usages.add(new SlittingBatchRegularizationPlanner.PatternUsage(
                    ep.rollWidths()[orig], ep.pieceWidths()[orig], sw, sc, reps));
        }
        if (totalCars < zLb || totalCars > zCap) {
            return null;
        }
        return usages;
    }

    static AttemptOutcome trySolve(SlittingProblem problem, long internalBudgetMs, long kernelStartedAt) {
        if (!problem.isBatchRegularizationEnabled()) {
            return new AttemptOutcome(null, null);
        }
        ComputationCancellation.check();

        TreeMap<GroupKey, List<SlittingProblem.Order>> groups = new TreeMap<>();
        for (SlittingProblem.Order order : problem.orders()) {
            groups.computeIfAbsent(new GroupKey(order.lengthMm(), order.surfaceTreatment()), k -> new ArrayList<>())
                    .add(order);
        }

        int maxDistinct = problem.maxDistinctWidths() != null
                ? problem.maxDistinctWidths() : DEFAULT_MAX_DISTINCT_WIDTHS;
        long regBudgetMs = Math.max(2_000L, internalBudgetMs * 80 / 100);
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(regBudgetMs);

        int remainingOverCap = problem.totalOverCap();
        int remainingGroups = groups.size();
        List<SolvedGroup> solvedGroups = new ArrayList<>(groups.size());
        int totalOrigRollsLb = 0;
        int totalRollsLb = 0;
        int totalPatternsLb = 0;
        int totalEnumerated = 0;
        boolean allL1Proven = true;
        boolean allL2Proven = true;
        Set<String> usedChannels = new LinkedHashSet<>();

        for (Map.Entry<GroupKey, List<SlittingProblem.Order>> entry : groups.entrySet()) {
            ComputationCancellation.check();
            GroupKey gk = entry.getKey();
            List<SlittingProblem.Order> groupOrders = entry.getValue();

            long remMs = Math.max(500L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            long groupBudgetMs = Math.max(1_000L, remMs / Math.max(1, remainingGroups));
            long groupDeadline = Math.min(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(groupBudgetMs));
            remainingGroups--;

            TreeMap<Integer, Integer> demandByWidth = new TreeMap<>();
            for (SlittingProblem.Order o : groupOrders) {
                demandByWidth.merge(o.widthMm(), o.quantity(), Integer::sum);
            }
            int m = demandByWidth.size();
            int[] widths = new int[m];
            int[] demands = new int[m];
            int idx = 0;
            for (Map.Entry<Integer, Integer> de : demandByWidth.entrySet()) {
                widths[idx] = de.getKey();
                demands[idx] = de.getValue();
                idx++;
            }

            int origRollsLb = estimateOriginalL1LowerBound(
                    problem, demandByWidth, maxDistinct, remainingOverCap, Math.min(2_500L, groupBudgetMs / 4));

            SlittingBatchRegularizationPlanner.GroupPlanOutcome regOut = SlittingBatchRegularizationPlanner.planGroup(
                    problem, widths, demands, remainingOverCap, maxDistinct, null, origRollsLb,
                    req -> solveHalfSpaceSubProblem(problem, req), groupDeadline);

            if (!regOut.regularized() || regOut.patterns().isEmpty()) {
                log.info("OR-Tools batch regularization falling back on group {}: {}",
                        gk, regOut.fallbackReason());
                return new AttemptOutcome(null, regOut.fallbackReason());
            }

            remainingOverCap -= Math.max(0, regOut.totalOverproduced());
            if (remainingOverCap < 0) {
                return new AttemptOutcome(null, "多工艺组总超产超出全局上限，已自动回退标准精确解");
            }
            totalOrigRollsLb += regOut.origRollsLowerBound();
            totalRollsLb += regOut.rollsLowerBound();
            totalPatternsLb += regOut.patternsLowerBound();
            totalEnumerated += regOut.enumeratedPatterns();
            allL1Proven &= regOut.l1Proven();
            allL2Proven &= regOut.l2Proven();
            usedChannels.add(regOut.channel());
            solvedGroups.add(new SolvedGroup(gk, groupOrders, regOut.patterns(), null));
        }

        SlittingResult result = assembleVerifiedResult(
                problem, solvedGroups, totalOrigRollsLb, problem.effectiveBatchRegularizationMode());
        long elapsedMs = System.currentTimeMillis() - kernelStartedAt;
        OrToolsSlittingDiagnostics diag = new OrToolsSlittingDiagnostics(
                totalRollsLb, allL1Proven, totalPatternsLb, allL2Proven,
                String.join("+", usedChannels), "GLOP+SCIP", totalEnumerated, true, elapsedMs);
        return new AttemptOutcome(new OrToolsSlittingDiagnostics.DetailedResult(result, diag), null);
    }

    static SlittingResult withFallbackSummary(SlittingProblem problem, SlittingResult base, String fallbackReason) {
        if (!problem.isBatchRegularizationEnabled()) {
            return base;
        }
        String reason = (fallbackReason != null && !fallbackReason.isBlank())
                ? fallbackReason
                : "批量规整未能在当前预算与约束内找到可行解，已自动回退标准精确解";
        SlittingResult.BatchRegularizationSummary summary =
                SlittingBatchRegularizationPlanner.buildFallbackSummary(problem, base.patterns(), reason);
        SlittingResult wrapped = new SlittingResult(
                base.schemaVersion(),
                base.unit(),
                base.engine(),
                base.engineVersion(),
                base.status(),
                base.optimalityProven(),
                base.patterns(),
                base.fulfillment(),
                base.pieceAreaMm2(),
                base.motherAreaMm2(),
                base.usableAreaMm2(),
                base.totalOverproduced(),
                base.estimatedKnifeChanges(),
                base.knifeChangesSaved(),
                summary,
                base.sequenceGroupSummary()
        );
        SlittingValidation.validateResult(problem, wrapped);
        return wrapped;
    }

    private static int estimateOriginalL1LowerBound(
            SlittingProblem problem,
            Map<Integer, Integer> demandByWidth,
            int maxDistinct,
            int overCap,
            long budgetMs) {
        SolverParameters p = SolverParameters.createDefault();
        p.setMinRollWidth(problem.minWidthMm());
        p.setMaxRollWidth(problem.maxWidthMm());
        p.setStepSize(problem.widthStepMm());
        p.setTotalWidth(problem.motherWidthMm());
        p.setMaxDistinctWidths(maxDistinct);
        p.setTotalOverCap(Math.max(0, overCap));
        p.sanitize();
        Set<Integer> allowOver = overCap > 0 ? demandByWidth.keySet() : Set.of();
        CompactPatternSpace space = new CompletePatternEnumerator(p, maxDistinct)
                .enumerateCompact(demandByWidth, allowOver, Math.max(0, overCap), 100_000);
        if (!space.isComplete() || space.patternCount() == 0) {
            return 0;
        }
        FullSpaceL1LowerBoundProver.L1BoundResult l1 =
                FullSpaceL1LowerBoundProver.computeLowerBound(space, Math.max(0, overCap), Math.max(500L, budgetMs));
        return l1.proven() && l1.rollsLowerBound() > 0 ? l1.rollsLowerBound() : 0;
    }

    private static SlittingBatchRegularizationPlanner.SubProblemSolution solveHalfSpaceSubProblem(
            SlittingProblem rootProblem,
            SlittingBatchRegularizationPlanner.SubProblemRequest req) {
        ComputationCancellation.check();
        long remMs = TimeUnit.NANOSECONDS.toMillis(req.deadlineNanos() - System.nanoTime());
        if (remMs < 600L) {
            return SlittingBatchRegularizationPlanner.SubProblemSolution.infeasible(0);
        }

        Map<Integer, Integer> subDemands = new TreeMap<>();
        for (int i = 0; i < req.widths().length; i++) {
            subDemands.put(req.widths()[i], req.demands()[i]);
        }

        SolverParameters params = SolverParameters.createDefault();
        params.setMinRollWidth(req.minWidthMm());
        params.setMaxRollWidth(req.maxWidthMm());
        params.setStepSize(req.widthStepMm());
        params.setTotalWidth(rootProblem.motherWidthMm());
        params.setTotalOverCap(req.overCap());
        params.setMaxDistinctWidths(req.maxDistinctWidths());
        params.setMinPatternUsage(req.minRepetitions());
        params.setMaxExtraRolls(req.maxExtraRolls());
        params.setALayerScipSeed(1);
        params.setTimeoutMs(remMs);
        params.setStage4TimeLimit(Math.max(1_500L, remMs));
        params.sanitize();

        Set<Integer> allowOver = req.overCap() > 0 ? subDemands.keySet() : Set.of();
        OrToolsV2FullSpaceEnhancer.EnhancementOutcome outcome =
                OrToolsV2FullSpaceEnhancer.solveWithMinPatternUsage(
                        params, subDemands, allowOver, req.overCap(), req.maxTotalRollsCap(), remMs);
        if (outcome == null || outcome.solution() == null || outcome.solution().isEmpty()) {
            return SlittingBatchRegularizationPlanner.SubProblemSolution.infeasible(1);
        }

        List<SlittingBatchRegularizationPlanner.PatternUsage> usages = new ArrayList<>(outcome.solution().size());
        int totalRolls = 0;
        Map<Integer, Long> produced = new LinkedHashMap<>();
        for (Map.Entry<PatternCandidate, Integer> e : outcome.solution().entrySet()) {
            int reps = e.getValue() == null ? 0 : e.getValue();
            if (reps <= 0) continue;
            PatternCandidate pc = e.getKey();
            Map<Integer, Integer> sortedPieces = new TreeMap<>(pc.getPattern());
            int[] sw = new int[sortedPieces.size()];
            int[] sc = new int[sortedPieces.size()];
            int k = 0;
            int pieceWidth = 0;
            for (Map.Entry<Integer, Integer> pe : sortedPieces.entrySet()) {
                sw[k] = pe.getKey();
                sc[k] = pe.getValue();
                pieceWidth += pe.getKey() * pe.getValue();
                produced.merge(pe.getKey(), (long) pe.getValue() * reps, Long::sum);
                k++;
            }
            usages.add(new SlittingBatchRegularizationPlanner.PatternUsage(
                    pc.getRollWidth(), pieceWidth, sw, sc, reps));
            totalRolls += reps;
        }
        int totalOver = 0;
        for (Map.Entry<Integer, Integer> d : subDemands.entrySet()) {
            long prod = produced.getOrDefault(d.getKey(), 0L);
            if (prod < d.getValue()) {
                return SlittingBatchRegularizationPlanner.SubProblemSolution.infeasible(1);
            }
            totalOver += (int) (prod - d.getValue());
        }
        var diag = outcome.diagnostics();
        return new SlittingBatchRegularizationPlanner.SubProblemSolution(
                true, usages, totalRolls, totalOver,
                diag.rollsLowerBound(), diag.l1RollsOptimalProven(),
                diag.patternsLowerBound(), diag.l2PatternsOptimalProven(),
                diag.channel(), diag.fullSpacePatternCount(), 1);
    }

    private static SlittingResult assembleVerifiedResult(
            SlittingProblem problem,
            List<SolvedGroup> solvedGroups,
            int totalOrigRollsLb,
            String appliedMode) {
        Map<String, Integer> remainingByOrderId = new LinkedHashMap<>();
        Map<String, Integer> producedByOrderId = new LinkedHashMap<>();
        for (SlittingProblem.Order o : problem.orders()) {
            remainingByOrderId.put(o.id(), o.quantity());
            producedByOrderId.put(o.id(), 0);
        }

        List<SlittingResult.Pattern> rawPatterns = new ArrayList<>();
        long pieceArea = 0L;
        long motherArea = 0L;
        long usableArea = 0L;
        int motherWidth = problem.motherWidthMm();
        int usableWidth = motherWidth - problem.leftTrimMm() - problem.rightTrimMm();

        for (SolvedGroup sg : solvedGroups) {
            if (sg.explicitPatterns() != null && !sg.explicitPatterns().isEmpty()) {
                for (SlittingResult.Pattern epPat : sg.explicitPatterns()) {
                    int reps = epPat.repetitions();
                    if (reps <= 0) continue;
                    rawPatterns.add(epPat);
                    for (SlittingResult.Allocation alloc : epPat.allocations()) {
                        producedByOrderId.merge(alloc.orderId(), alloc.quantity(), Math::addExact);
                        remainingByOrderId.computeIfPresent(alloc.orderId(), (k, rem) -> Math.max(0, rem - alloc.quantity()));
                    }
                    long repeatedLength = Math.multiplyExact(epPat.lengthMm(), reps);
                    pieceArea = Math.addExact(pieceArea, Math.multiplyExact((long) epPat.patternWidthMm(), repeatedLength));
                    motherArea = Math.addExact(motherArea, Math.multiplyExact((long) motherWidth, repeatedLength));
                    usableArea = Math.addExact(usableArea, Math.multiplyExact((long) usableWidth, repeatedLength));
                }
                continue;
            }
            Map<Integer, List<SlittingProblem.Order>> ordersByWidth = new LinkedHashMap<>();
            for (SlittingProblem.Order o : sg.orders()) {
                ordersByWidth.computeIfAbsent(o.widthMm(), k -> new ArrayList<>()).add(o);
            }
            for (SlittingBatchRegularizationPlanner.PatternUsage pu : sg.patterns()) {
                int reps = pu.repetitions();
                if (reps <= 0) continue;
                List<SlittingResult.Station> stations = new ArrayList<>(pu.stationWidths().length);
                Map<String, Integer> allocations = new LinkedHashMap<>();
                for (int i = 0; i < pu.stationWidths().length; i++) {
                    int w = pu.stationWidths()[i];
                    int cnt = pu.stationCounts()[i];
                    stations.add(new SlittingResult.Station(w, cnt));
                    int toAssign = Math.multiplyExact(cnt, reps);
                    List<SlittingProblem.Order> bucket = ordersByWidth.get(w);
                    for (SlittingProblem.Order o : bucket) {
                        if (toAssign <= 0) break;
                        int rem = remainingByOrderId.getOrDefault(o.id(), 0);
                        if (rem > 0) {
                            int give = Math.min(rem, toAssign);
                            allocations.merge(o.id(), give, Math::addExact);
                            producedByOrderId.merge(o.id(), give, Math::addExact);
                            remainingByOrderId.put(o.id(), rem - give);
                            toAssign -= give;
                        }
                    }
                    if (toAssign > 0) {
                        SlittingProblem.Order target = bucket.get(0);
                        allocations.merge(target.id(), toAssign, Math::addExact);
                        producedByOrderId.merge(target.id(), toAssign, Math::addExact);
                    }
                }
                List<SlittingResult.Allocation> allocList = allocations.entrySet().stream()
                        .map(e -> new SlittingResult.Allocation(e.getKey(), e.getValue()))
                        .toList();
                rawPatterns.add(new SlittingResult.Pattern(
                        "PAT-" + (rawPatterns.size() + 1),
                        pu.rollWidthMm(),
                        pu.pieceWidthMm(),
                        sg.key().lengthMm(),
                        sg.key().surfaceTreatment(),
                        reps,
                        stations,
                        allocList
                ));
                long repeatedLength = Math.multiplyExact(sg.key().lengthMm(), reps);
                pieceArea = Math.addExact(pieceArea, Math.multiplyExact((long) pu.pieceWidthMm(), repeatedLength));
                motherArea = Math.addExact(motherArea, Math.multiplyExact((long) motherWidth, repeatedLength));
                usableArea = Math.addExact(usableArea, Math.multiplyExact((long) usableWidth, repeatedLength));
            }
        }

        var knifeOptimized = KnifeSetupSequenceOptimizer.optimizeForProblem(problem, rawPatterns);
        List<SlittingResult.Pattern> orderedPatterns =
                ConstrainedSlittingSolver.renumberPatterns(knifeOptimized.orderedPatterns());
        List<SlittingResult.Fulfillment> fulfillment = problem.orders().stream().map(o -> {
            int produced = producedByOrderId.getOrDefault(o.id(), 0);
            return new SlittingResult.Fulfillment(
                    o.id(), o.quantity(), produced,
                    Math.max(0, o.quantity() - produced),
                    Math.max(0, produced - o.quantity())
            );
        }).toList();
        int totalOver = fulfillment.stream().mapToInt(SlittingResult.Fulfillment::overproduced).sum();
        SlittingResult.BatchRegularizationSummary regSummary = SlittingBatchRegularizationPlanner.buildSummary(
                problem, appliedMode, orderedPatterns, totalOrigRollsLb, false, null);
        SlittingResult.SequenceGroupSummary seqSummary = SlittingSequenceGroupSupport.computeSummary(
                problem, orderedPatterns, fulfillment);

        SlittingResult result = new SlittingResult(
                "1", "mm", "ortools-1d", "newsolver-ortools-9.10",
                orderedPatterns.isEmpty() ? "NO_SOLUTION_FOUND" : "FEASIBLE",
                false, orderedPatterns, fulfillment, pieceArea, motherArea, usableArea, totalOver,
                knifeOptimized.estimatedKnifeChanges(), knifeOptimized.knifeChangesSaved(), regSummary, seqSummary)
                .withKnifeSequenceSummary(knifeOptimized.knifeSequenceSummary());
        SlittingValidation.validateResult(problem, result);
        return result;
    }
}
