package com.example.cutdemotwo.algorithm.slitting;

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
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * 第一性原理三通道 HiGHS 精确一维搭切求解器核心。
 * <p>
 * 流程：
 * 1. 按 {@code (lengthMm, surfaceTreatment)} 确定性分组；
 * 2. 对每组按需枚举紧凑 CSC 稀疏合法花型，前置 L1 全局精确 LP 下界 {@code Z_LB = ceil(z_LP - 1e-7)}；
 * 3. 通道 A（{@code |P| <= 2,000}）：带数学紧上界 {@code U_p} 的全量精确 {@code min sum(y)}，可数学证明全球绝对最优；
 * 4. 通道 B（{@code |P| in (2000, 100000]}）：全空间多起点 IR-L1 稀疏发现浓缩核心列池 + HiGHS 精确 {@code min sum(y)}；
 * 5. 确定性订单分配 {@link SlittingResult.Allocation}、刀架换刀 TSP 排序、重编 PAT-1..PAT-N 与 {@link SlittingValidation} 独立验真。
 */
final class HighsExactSlittingPlanner {
    private static final Logger log = LoggerFactory.getLogger(HighsExactSlittingPlanner.class);

    static final int CHANNEL_A_THRESHOLD = 2_000;
    static final int MAX_ENUMERATED_PATTERNS = HighsPatternEnumerator.DEFAULT_MAX_PATTERNS;
    static final int LOW_WIDTH_FALLBACK_LIMIT = 50_000;
    static final int DEFAULT_MAX_DISTINCT_WIDTHS = 4;

    private HighsExactSlittingPlanner() {}

    record GroupKey(long lengthMm, String surfaceTreatment) implements Comparable<GroupKey> {
        @Override
        public int compareTo(GroupKey other) {
            int cmp = Long.compare(this.lengthMm, other.lengthMm);
            return cmp != 0 ? cmp : this.surfaceTreatment.compareTo(other.surfaceTreatment);
        }
    }

    /** 单组内部求解产物。 */
    private record SolvedGroup(
            GroupKey key,
            List<SlittingProblem.Order> orders,
            HighsPatternEnumerator.EnumeratedPatterns enumerated,
            HighsProcessBridge.GroupSolveResponse response
    ) {}

    /** 求解结果封装（null result 表示需由上层安全回退兜底求解器）。 */
    record PlanOutcome(
            SlittingResult result,
            HighsSlittingSolverEngine.Diagnostics diagnostics,
            boolean fallbackRecommended,
            String fallbackReason
    ) {}

    static PlanOutcome plan(
            SlittingProblem problem,
            HighsProcessBridge bridge,
            long startedNanos,
            long deadlineNanos
    ) {
        HighsProcessBridge.Backend backend = bridge.detectBackend();
        if (backend == HighsProcessBridge.Backend.UNAVAILABLE) {
            return new PlanOutcome(null, null, true, "HiGHS 后端不可用");
        }

        TreeMap<GroupKey, List<SlittingProblem.Order>> groups = new TreeMap<>();
        for (SlittingProblem.Order order : problem.orders()) {
            groups.computeIfAbsent(new GroupKey(order.lengthMm(), order.surfaceTreatment()), k -> new ArrayList<>())
                    .add(order);
        }

        int maxDistinct = problem.maxDistinctWidths() != null
                ? problem.maxDistinctWidths() : DEFAULT_MAX_DISTINCT_WIDTHS;
        int remainingOverCap = problem.totalOverCap();
        List<SolvedGroup> solvedGroups = new ArrayList<>(groups.size());
        int groupRemaining = groups.size();

        int totalRollsLb = 0;
        boolean allL1Proven = true;
        int totalPatternsLb = 0;
        boolean allL2Proven = true;
        int totalEnumerated = 0;
        int totalLpCalls = 0;
        Set<String> usedChannels = new LinkedHashSet<>();

        for (var entry : groups.entrySet()) {
            ComputationCancellation.check();
            GroupKey gk = entry.getKey();
            List<SlittingProblem.Order> groupOrders = entry.getValue();

            long remMs = HighsProcessBridge.remainingMillis(deadlineNanos);
            long groupBudgetMs = Math.max(500L, remMs / Math.max(1, groupRemaining));
            long groupDeadline = Math.min(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(groupBudgetMs));
            groupRemaining--;

            TreeMap<Integer, Integer> demandByWidth = new TreeMap<>();
            for (SlittingProblem.Order o : groupOrders) {
                demandByWidth.merge(o.widthMm(), o.quantity(), Integer::sum);
            }
            int m = demandByWidth.size();
            int[] widths = new int[m];
            int[] demands = new int[m];
            int wi = 0;
            for (var de : demandByWidth.entrySet()) {
                widths[wi] = de.getKey();
                demands[wi] = de.getValue();
                wi++;
            }

            // 1. 统一单遍枚举与自动超产模型（策略 A：零超产绝对优先，仅万不得已时同一进程内直接得出最少超产）
            var strictEnum = HighsPatternEnumerator.enumerate(
                    widths, demands,
                    problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                    maxDistinct, 0, false, MAX_ENUMERATED_PATTERNS, groupDeadline
            );
            if (strictEnum.truncated() || strictEnum.timedOut()) {
                return new PlanOutcome(null, null, true,
                        "全量花型数超过安全上限 " + MAX_ENUMERATED_PATTERNS + " 或枚举超时");
            }

            HighsPatternEnumerator.EnumeratedPatterns chosenEnum = strictEnum;
            HighsProcessBridge.GroupSolveResponse resp = null;
            if (strictEnum.patternCount() > 0) {
                resp = solveGroup(
                        strictEnum, problem.maxWidthMm(), remainingOverCap, problem.profile(), bridge, backend, groupDeadline);
            }

            // 2. 仅当严格区间无解，或中小规模下严格区间被迫产生超产（可通过合法低宽收尾实现 0 超产）时，
            //    在温热进程上毫秒级补充低宽收尾空间（以及必要时的单列超产枚举）并按策略 A 词典序择优。
            boolean needLowWidthCheck = resp == null || !isFeasibleStatus(resp.status())
                    || (resp.totalOverproduced() > 0 && (m <= 16 || strictEnum.patternCount() <= CHANNEL_A_THRESHOLD));
            if (needLowWidthCheck) {
                int extraColCap = (resp == null || !isFeasibleStatus(resp.status())) ? remainingOverCap : 0;
                var lowEnum = HighsPatternEnumerator.enumerate(
                        widths, demands,
                        problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                        maxDistinct, extraColCap, true, LOW_WIDTH_FALLBACK_LIMIT, groupDeadline
                );
                if (!lowEnum.truncated() && !lowEnum.timedOut() && lowEnum.patternCount() > 0) {
                    var lowResp = solveGroup(
                            lowEnum, problem.maxWidthMm(), remainingOverCap, problem.profile(), bridge, backend, groupDeadline);
                    if (isBetterStrategyAResponse(lowResp, resp)) {
                        chosenEnum = lowEnum;
                        resp = lowResp;
                    }
                }
            }

            if (resp == null || !isFeasibleStatus(resp.status()) || resp.selectedIndices().length == 0) {
                return new PlanOutcome(null, null, true, "工艺组 " + gk + " 未能在精确空间找到可行解");
            }

            remainingOverCap -= Math.max(0, resp.totalOverproduced());
            if (remainingOverCap < 0) {
                return new PlanOutcome(null, null, true, "多工艺组总超产超出全局上限");
            }

            totalRollsLb += resp.rollsLowerBound();
            allL1Proven &= resp.l1RollsOptimalProven();
            totalPatternsLb += resp.patternsLowerBound();
            allL2Proven &= resp.l2PatternsOptimalProven();
            totalEnumerated += chosenEnum.patternCount();
            totalLpCalls += resp.lpCalls();
            usedChannels.add(resp.channel());
            solvedGroups.add(new SolvedGroup(gk, groupOrders, chosenEnum, resp));
        }

        SlittingResult result = assembleVerifiedResult(problem, solvedGroups, backend);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        String channelLabel = usedChannels.size() == 1 ? usedChannels.iterator().next() : String.join("+", usedChannels);
        int totalSelectedPatterns = result.patterns().size();
        int totalCars = result.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();

        var diagnostics = new HighsSlittingSolverEngine.Diagnostics(
                totalRollsLb,
                allL1Proven,
                totalPatternsLb,
                allL2Proven,
                channelLabel,
                backend.label(),
                elapsedMs,
                totalEnumerated,
                totalLpCalls,
                totalSelectedPatterns
        );
        log.info("HiGHS slitting solved: backend={}, channel={}, cars={}, rollsLB={}, l1Proven={}, "
                        + "patterns={}, patternsLB={}, l2Proven={}, over={}, enumerated={}, lpCalls={}, elapsedMs={}",
                backend.label(), channelLabel, totalCars, totalRollsLb, allL1Proven,
                totalSelectedPatterns, totalPatternsLb, allL2Proven, result.totalOverproduced(),
                totalEnumerated, totalLpCalls, elapsedMs);
        return new PlanOutcome(result, diagnostics, false, null);
    }

    private static boolean isFeasibleStatus(String status) {
        return "OPTIMAL".equals(status) || "FEASIBLE".equals(status);
    }

    private static boolean isBetterStrategyAResponse(
            HighsProcessBridge.GroupSolveResponse cand,
            HighsProcessBridge.GroupSolveResponse best
    ) {
        if (cand == null || !isFeasibleStatus(cand.status()) || cand.selectedIndices().length == 0) {
            return false;
        }
        if (best == null || !isFeasibleStatus(best.status()) || best.selectedIndices().length == 0) {
            return true;
        }
        if (cand.totalOverproduced() != best.totalOverproduced()) {
            return cand.totalOverproduced() < best.totalOverproduced();
        }
        if (cand.totalRolls() != best.totalRolls()) {
            return cand.totalRolls() < best.totalRolls();
        }
        return cand.selectedIndices().length < best.selectedIndices().length;
    }

    static HighsProcessBridge.GroupSolveResponse solveGroup(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int overCap,
            String profile,
            HighsProcessBridge bridge,
            HighsProcessBridge.Backend backend,
            long deadlineNanos
    ) {
        long remMs = HighsProcessBridge.remainingMillis(deadlineNanos);
        double timeLimitSec = Math.max(0.5, remMs / 1000.0);
        if (backend == HighsProcessBridge.Backend.SCIPY_HIGHS) {
            var req = new HighsProcessBridge.GroupSolveRequest(
                    ep.widths(),
                    ep.demands(),
                    ep.rollWidths(),
                    ep.pieceWidths(),
                    ep.distinctCounts(),
                    ep.totalStrips(),
                    ep.colPtr(),
                    ep.rowIdx(),
                    ep.rowVal(),
                    maxWidthMm,
                    overCap,
                    profile,
                    CHANNEL_A_THRESHOLD,
                    timeLimitSec
            );
            return bridge.solveGroupViaSciPy(req, deadlineNanos);
        }
        return solveGroupViaNative(ep, maxWidthMm, overCap, profile, bridge, deadlineNanos);
    }

    /**
     * 独立原生 {@code highs} 二进制通道（零 Python 依赖，面向对象部署裸跑 Ubuntu）。
     * 与 SciPy 通道保持数学同构：策略 A 单遍自动超产 L1 LP/MIP -> 通道 A 全量 {@code min sum(y)} / 通道 B IR-L1 稀疏发现。
     */
    private static HighsProcessBridge.GroupSolveResponse solveGroupViaNative(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int overCap,
            String profile,
            HighsProcessBridge bridge,
            long deadlineNanos
    ) {
        int m = ep.widthCount();
        int n0 = ep.patternCount();
        if (n0 == 0) {
            return infeasibleResponse(0);
        }
        long totalWidthDemand = 0L;
        long totalDemandStrips = 0L;
        double[] d = new double[m];
        for (int i = 0; i < m; i++) {
            d[i] = ep.demands()[i];
            totalDemandStrips += ep.demands()[i];
            totalWidthDemand += (long) ep.widths()[i] * ep.demands()[i];
        }

        double[] ones = new double[n0];
        Arrays.fill(ones, 1.0);
        double[] zeros = new double[n0];
        double[] infUb = new double[n0];
        Arrays.fill(infUb, Double.POSITIVE_INFINITY);
        HighsProcessBridge.MpsSense[] eqSenses = new HighsProcessBridge.MpsSense[m];
        Arrays.fill(eqSenses, HighsProcessBridge.MpsSense.EQ);
        double[] rowValD = toDoubleArray(ep.rowVal());

        int lpCalls = 1;
        boolean zeroOverLpFeasible = false;
        boolean ovLpFeasible = false;
        int zLb = 0;
        double mOver = Math.max(10_000.0, totalDemandStrips * 10.0 + 1_000.0);

        if (overCap <= 0) {
            var lpSol = bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                    "L1LP", n0, m, ones, zeros, infUb, null, eqSenses, d,
                    ep.colPtr(), ep.rowIdx(), rowValD, false), deadlineNanos);
            if (lpSol.feasible() && Double.isFinite(lpSol.objective())) {
                zeroOverLpFeasible = true;
                zLb = (int) Math.ceil(lpSol.objective() - 1e-7);
            }
        } else {
            HighsProcessBridge.MpsModel ovLp = buildNativeOvercapModel(
                    "L1OVLP", ep, d, totalDemandStrips, overCap, mOver, false);
            var lpOv = bridge.solveMpsNative(ovLp, deadlineNanos);
            if (lpOv.feasible()) {
                ovLpFeasible = true;
                double producedStrips = 0.0;
                double sumX = 0.0;
                for (int j = 0; j < n0; j++) {
                    producedStrips += ep.totalStrips()[j] * lpOv.values()[j];
                    sumX += lpOv.values()[j];
                }
                if (producedStrips - totalDemandStrips <= 1e-6) {
                    zeroOverLpFeasible = true;
                    zLb = (int) Math.ceil(sumX - 1e-7);
                }
            }
        }

        // 1. 零超产连续 LP 可行时优先走零超产通道 A / 通道 B
        if (zeroOverLpFeasible) {
            var zeroResp = solveNativeFixedOver(
                    ep, maxWidthMm, totalWidthDemand, totalDemandStrips, d, ones, zeros, infUb, eqSenses, rowValD,
                    zLb, 0, zLb, true, null, profile, bridge, deadlineNanos, lpCalls);
            if (zeroResp != null && isFeasibleStatus(zeroResp.status())) {
                return zeroResp;
            }
        }

        // 2. 必须超产或零超产整数不可行时，自动用策略 A 覆盖整数规划求 (overStar, zStar) 并压组
        if (overCap > 0 && ovLpFeasible) {
            HighsProcessBridge.MpsModel ovMip = buildNativeOvercapModel(
                    "OVMIP", ep, d, totalDemandStrips, overCap, mOver, true);
            var resOv = bridge.solveMpsNative(ovMip, deadlineNanos);
            if (resOv.feasible()) {
                int zStar = 0;
                long produced = 0L;
                List<Integer> mandatoryCols = new ArrayList<>();
                for (int j = 0; j < n0; j++) {
                    int rep = (int) Math.rint(resOv.values()[j]);
                    if (rep > 0) {
                        zStar += rep;
                        produced += (long) ep.totalStrips()[j] * rep;
                        mandatoryCols.add(j);
                    }
                }
                int overStar = (int) Math.max(0L, produced - totalDemandStrips);
                var ovResp = solveNativeFixedOver(
                        ep, maxWidthMm, totalWidthDemand, totalDemandStrips, d, ones, zeros, infUb, eqSenses, rowValD,
                        zStar, overStar, zStar, resOv.optimal(), mandatoryCols, profile, bridge, deadlineNanos, lpCalls);
                if (ovResp != null && isFeasibleStatus(ovResp.status())) {
                    return ovResp;
                }
            }
        }
        return infeasibleResponse(lpCalls);
    }

    private static HighsProcessBridge.GroupSolveResponse solveNativeFixedOver(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            long totalWidthDemand,
            long totalDemandStrips,
            double[] d,
            double[] ones,
            double[] zeros,
            double[] infUb,
            HighsProcessBridge.MpsSense[] eqSenses,
            double[] rowValD,
            int zHintOrStar,
            int overStar,
            int zLb,
            boolean l1ProvenHint,
            List<Integer> mandatoryCols,
            String profile,
            HighsProcessBridge bridge,
            long deadlineNanos,
            int lpCalls
    ) {
        int n0 = ep.patternCount();
        if (n0 <= CHANNEL_A_THRESHOLD) {
            int zStar = zHintOrStar;
            boolean l1Proven = l1ProvenHint;
            if (overStar == 0) {
                boolean[] allInt = new boolean[n0];
                Arrays.fill(allInt, true);
                var zSol = bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                        "ZMIP", n0, ep.widthCount(), ones, zeros, infUb, allInt, eqSenses, d,
                        ep.colPtr(), ep.rowIdx(), rowValD, true), deadlineNanos);
                if (!zSol.feasible()) {
                    return null;
                }
                zStar = (int) Math.rint(zSol.objective());
                l1Proven = (zStar == zLb) || zSol.optimal();
            }
            int[] uAll = computeTightUpperBounds(ep, maxWidthMm, zStar, overStar, totalWidthDemand);
            int[] keep = positiveIndices(uAll);
            var ySol = solveNativeYMip(ep, keep, uAll, zStar, overStar, totalDemandStrips, bridge, deadlineNanos);
            if (ySol != null && ySol.feasible()) {
                return buildNativeYResponse(
                        keep, ySol, zLb, l1Proven, overStar > 0 ? "CHANNEL_A_OVERCAP" : "CHANNEL_A",
                        overStar, lpCalls, keep.length);
            }
            return null;
        }

        int zStar = zHintOrStar;
        int[] uAll = computeTightUpperBounds(ep, maxWidthMm, zStar, overStar, totalWidthDemand);
        int[] keep = positiveIndices(uAll);
        int nk = keep.length;
        if (nk == 0) {
            return null;
        }
        Set<Integer> support = new LinkedHashSet<>();
        if (mandatoryCols != null) {
            for (int col : mandatoryCols) {
                if (uAll[col] > 0) {
                    support.add(col);
                }
            }
        }
        double[] uKeep = new double[nk];
        for (int k = 0; k < nk; k++) {
            uKeep[k] = uAll[keep[k]];
        }
        double[][] initWeights = new double[3][nk];
        for (int k = 0; k < nk; k++) {
            int orig = keep[k];
            initWeights[0][k] = 1.0 / uKeep[k];
            initWeights[1][k] = 1.0 / (uKeep[k] * (1.0 + 0.5 * ep.distinctCounts()[orig]));
            int slack = maxWidthMm - ep.pieceWidths()[orig];
            initWeights[2][k] = (1.0 + 0.005 * slack) / uKeep[k];
        }
        int rounds = "FAST".equals(profile) ? 2 : 3;
        double[] epsSeq = {0.5, 0.1, 0.02};
        for (double[] w0 : initWeights) {
            double[] w = w0.clone();
            for (int r = 0; r < rounds; r++) {
                var subSol = solveNativeIrL1Step(
                        ep, keep, uKeep, w, zStar, overStar, totalDemandStrips, bridge, deadlineNanos);
                lpCalls++;
                if (!subSol.feasible()) {
                    break;
                }
                for (int k = 0; k < nk; k++) {
                    if (subSol.values()[k] > 1e-6) {
                        support.add(keep[k]);
                    }
                }
                double eps = epsSeq[Math.min(r, epsSeq.length - 1)];
                for (int k = 0; k < nk; k++) {
                    w[k] = 1.0 / (subSol.values()[k] + eps);
                }
            }
        }
        int[] pool = support.stream().limit(240).mapToInt(Integer::intValue).toArray();
        if (pool.length == 0) {
            return null;
        }
        var ySol = solveNativeYMip(ep, pool, uAll, zStar, overStar, totalDemandStrips, bridge, deadlineNanos);
        if (ySol != null && ySol.feasible()) {
            return buildNativeYResponse(
                    pool, ySol, zLb, l1ProvenHint, overStar > 0 ? "CHANNEL_B_OVERCAP" : "CHANNEL_B",
                    overStar, lpCalls, pool.length);
        }
        return null;
    }

    private static HighsProcessBridge.MpsModel buildNativeOvercapModel(
            String name,
            HighsPatternEnumerator.EnumeratedPatterns ep,
            double[] d,
            long totalDemandStrips,
            int overCap,
            double mOver,
            boolean mip
    ) {
        int m = ep.widthCount();
        int n0 = ep.patternCount();
        int numRows = m + 1;
        double[] obj = new double[n0];
        for (int j = 0; j < n0; j++) {
            obj[j] = mOver * ep.totalStrips()[j] + 1.0;
        }
        double[] lb = new double[n0];
        double[] ub = new double[n0];
        Arrays.fill(ub, Double.POSITIVE_INFINITY);
        boolean[] intVar = null;
        if (mip) {
            intVar = new boolean[n0];
            Arrays.fill(intVar, true);
        }
        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        Arrays.fill(senses, 0, m, HighsProcessBridge.MpsSense.GE);
        senses[m] = HighsProcessBridge.MpsSense.LE;
        double[] rhs = new double[numRows];
        System.arraycopy(d, 0, rhs, 0, m);
        rhs[m] = (double) (totalDemandStrips + overCap);

        int[] colPtr = new int[n0 + 1];
        int nnz = ep.nnz() + n0;
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int pos = 0;
        for (int j = 0; j < n0; j++) {
            for (int e = ep.colPtr()[j]; e < ep.colPtr()[j + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            rowIdx[pos] = m;
            rowVal[pos] = ep.totalStrips()[j];
            pos++;
            colPtr[j + 1] = pos;
        }
        return new HighsProcessBridge.MpsModel(
                name, n0, numRows, obj, lb, ub, intVar, senses, rhs, colPtr, rowIdx, rowVal, mip);
    }

    private static HighsProcessBridge.NativeSolution solveNativeIrL1Step(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] keep,
            double[] uKeep,
            double[] weights,
            int zStar,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long deadlineNanos
    ) {
        int m = ep.widthCount();
        int nk = keep.length;
        boolean hasOver = overStar > 0;
        int numRows = m + 1 + (hasOver ? 1 : 0);
        int[] colPtr = new int[nk + 1];
        int totalNnz = 0;
        for (int k = 0; k < nk; k++) {
            int orig = keep[k];
            totalNnz += (ep.colPtr()[orig + 1] - ep.colPtr()[orig]) + (hasOver ? 2 : 1);
        }
        int[] rowIdx = new int[totalNnz];
        double[] rowVal = new double[totalNnz];
        int pos = 0;
        for (int k = 0; k < nk; k++) {
            int orig = keep[k];
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            rowIdx[pos] = m;
            rowVal[pos] = 1.0;
            pos++;
            if (hasOver) {
                rowIdx[pos] = m + 1;
                rowVal[pos] = ep.totalStrips()[orig];
                pos++;
            }
            colPtr[k + 1] = pos;
        }
        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        Arrays.fill(senses, 0, m, hasOver ? HighsProcessBridge.MpsSense.GE : HighsProcessBridge.MpsSense.EQ);
        senses[m] = HighsProcessBridge.MpsSense.EQ;
        if (hasOver) {
            senses[m + 1] = HighsProcessBridge.MpsSense.EQ;
        }
        double[] rhs = new double[numRows];
        for (int i = 0; i < m; i++) {
            rhs[i] = ep.demands()[i];
        }
        rhs[m] = zStar;
        if (hasOver) {
            rhs[m + 1] = (double) (totalDemandStrips + overStar);
        }
        return bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                "IRL1", nk, numRows, weights, new double[nk], uKeep, null, senses, rhs,
                colPtr, rowIdx, rowVal, false), deadlineNanos);
    }

    private static HighsProcessBridge.NativeSolution solveNativeYMip(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] pool,
            int[] uAll,
            int zStar,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long deadlineNanos
    ) {
        int m = ep.widthCount();
        int ns = pool.length;
        if (ns == 0) {
            return null;
        }
        boolean hasOver = overStar > 0;
        int numVars = 2 * ns;
        int baseRows = m + 1 + (hasOver ? 1 : 0);
        int numRows = baseRows + 2 * ns + m;
        double[] obj = new double[numVars];
        double[] lb = new double[numVars];
        double[] ub = new double[numVars];
        boolean[] intVar = new boolean[numVars];
        Arrays.fill(intVar, true);
        for (int k = 0; k < ns; k++) {
            ub[k] = uAll[pool[k]];
            obj[ns + k] = 1.0;
            ub[ns + k] = 1.0;
        }

        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        double[] rhs = new double[numRows];
        for (int i = 0; i < m; i++) {
            senses[i] = hasOver ? HighsProcessBridge.MpsSense.GE : HighsProcessBridge.MpsSense.EQ;
            rhs[i] = ep.demands()[i];
        }
        senses[m] = HighsProcessBridge.MpsSense.EQ;
        rhs[m] = zStar;
        if (hasOver) {
            senses[m + 1] = HighsProcessBridge.MpsSense.EQ;
            rhs[m + 1] = (double) (totalDemandStrips + overStar);
        }
        int rowUbStart = baseRows;
        int rowLbStart = rowUbStart + ns;
        int rowCovStart = rowLbStart + ns;
        for (int k = 0; k < ns; k++) {
            senses[rowUbStart + k] = HighsProcessBridge.MpsSense.LE;
            senses[rowLbStart + k] = HighsProcessBridge.MpsSense.GE;
        }
        for (int i = 0; i < m; i++) {
            senses[rowCovStart + i] = HighsProcessBridge.MpsSense.GE;
            rhs[rowCovStart + i] = 1.0;
        }

        int nnz = 0;
        for (int orig : pool) {
            int deg = ep.colPtr()[orig + 1] - ep.colPtr()[orig];
            nnz += (deg + (hasOver ? 4 : 3)) + (deg + 2);
        }
        int[] colPtr = new int[numVars + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int pos = 0;
        for (int k = 0; k < ns; k++) {
            int orig = pool[k];
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            rowIdx[pos] = m;
            rowVal[pos] = 1.0;
            pos++;
            if (hasOver) {
                rowIdx[pos] = m + 1;
                rowVal[pos] = ep.totalStrips()[orig];
                pos++;
            }
            rowIdx[pos] = rowUbStart + k;
            rowVal[pos] = 1.0;
            pos++;
            rowIdx[pos] = rowLbStart + k;
            rowVal[pos] = 1.0;
            pos++;
            colPtr[k + 1] = pos;
        }
        for (int k = 0; k < ns; k++) {
            int orig = pool[k];
            rowIdx[pos] = rowUbStart + k;
            rowVal[pos] = -uAll[orig];
            pos++;
            rowIdx[pos] = rowLbStart + k;
            rowVal[pos] = -1.0;
            pos++;
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = rowCovStart + ep.rowIdx()[e];
                rowVal[pos] = 1.0;
                pos++;
            }
            colPtr[ns + k + 1] = pos;
        }
        return bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                "YMIP", numVars, numRows, obj, lb, ub, intVar, senses, rhs,
                colPtr, rowIdx, rowVal, true), deadlineNanos);
    }

    private static HighsProcessBridge.GroupSolveResponse buildNativeYResponse(
            int[] pool,
            HighsProcessBridge.NativeSolution ySol,
            int zLb,
            boolean l1ProvenHint,
            String channel,
            int overStar,
            int lpCalls,
            int poolSize
    ) {
        int ns = pool.length;
        List<Integer> idxList = new ArrayList<>();
        List<Integer> repList = new ArrayList<>();
        int totalRolls = 0;
        for (int k = 0; k < ns; k++) {
            int rep = (int) Math.rint(ySol.values()[k]);
            if (rep > 0) {
                idxList.add(pool[k]);
                repList.add(rep);
                totalRolls += rep;
            }
        }
        boolean l1Proven = l1ProvenHint || (totalRolls == zLb);
        boolean l2Proven = ("CHANNEL_A".equals(channel) || "CHANNEL_A_OVERCAP".equals(channel))
                && l1Proven && ySol.optimal();
        int patCount = idxList.size();
        return new HighsProcessBridge.GroupSolveResponse(
                l2Proven ? "OPTIMAL" : "FEASIBLE",
                channel,
                zLb,
                l1Proven,
                l2Proven ? patCount : 1,
                l2Proven,
                totalRolls,
                overStar,
                lpCalls,
                poolSize,
                idxList.stream().mapToInt(Integer::intValue).toArray(),
                repList.stream().mapToInt(Integer::intValue).toArray()
        );
    }

    private static int[] computeTightUpperBounds(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int zStar,
            int overStar,
            long totalWidthDemand
    ) {
        int n = ep.patternCount();
        long sTotal = Math.max(0L, (long) zStar * maxWidthMm - totalWidthDemand);
        int[] u = new int[n];
        for (int j = 0; j < n; j++) {
            int uDem = zStar;
            for (int e = ep.colPtr()[j]; e < ep.colPtr()[j + 1]; e++) {
                int wIdx = ep.rowIdx()[e];
                int cnt = ep.rowVal()[e];
                uDem = Math.min(uDem, (ep.demands()[wIdx] + overStar) / cnt);
            }
            int sp = maxWidthMm - ep.pieceWidths()[j];
            int uSlack = (overStar == 0 && sp > 0) ? (int) Math.min(zStar, sTotal / sp) : zStar;
            u[j] = Math.max(0, Math.min(uDem, Math.min(uSlack, zStar)));
        }
        return u;
    }

    private static int[] positiveIndices(int[] values) {
        int count = 0;
        for (int v : values) {
            if (v > 0) count++;
        }
        int[] out = new int[count];
        int p = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] > 0) out[p++] = i;
        }
        return out;
    }

    private static double[] toDoubleArray(int[] arr) {
        double[] out = new double[arr.length];
        for (int i = 0; i < arr.length; i++) {
            out[i] = arr[i];
        }
        return out;
    }

    private static HighsProcessBridge.GroupSolveResponse infeasibleResponse(int lpCalls) {
        return new HighsProcessBridge.GroupSolveResponse(
                "INFEASIBLE", "NONE", 0, false, 0, false, 0, 0, lpCalls, 0, new int[0], new int[0]);
    }

    /** 确定性订单分配、换刀 TSP 排序、重编号并通过 {@link SlittingValidation} 独立验真。 */
    private static SlittingResult assembleVerifiedResult(
            SlittingProblem problem,
            List<SolvedGroup> solvedGroups,
            HighsProcessBridge.Backend backend
    ) {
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
            Map<Integer, List<SlittingProblem.Order>> ordersByWidth = new LinkedHashMap<>();
            for (SlittingProblem.Order o : sg.orders()) {
                ordersByWidth.computeIfAbsent(o.widthMm(), k -> new ArrayList<>()).add(o);
            }

            var ep = sg.enumerated();
            var resp = sg.response();
            int[] selIdx = resp.selectedIndices();
            int[] selRep = resp.selectedRepetitions();

            for (int k = 0; k < selIdx.length; k++) {
                int col = selIdx[k];
                int reps = selRep[k];
                if (reps <= 0) {
                    continue;
                }
                List<SlittingResult.Station> stations = new ArrayList<>();
                Map<String, Integer> allocations = new LinkedHashMap<>();

                for (int e = ep.colPtr()[col]; e < ep.colPtr()[col + 1]; e++) {
                    int w = ep.widths()[ep.rowIdx()[e]];
                    int cnt = ep.rowVal()[e];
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

                int rollWidth = ep.rollWidths()[col];
                int pieceWidth = ep.pieceWidths()[col];
                rawPatterns.add(new SlittingResult.Pattern(
                        "PAT-" + (rawPatterns.size() + 1),
                        rollWidth,
                        pieceWidth,
                        sg.key().lengthMm(),
                        sg.key().surfaceTreatment(),
                        reps,
                        stations,
                        allocList
                ));

                long repeatedLength = Math.multiplyExact(sg.key().lengthMm(), reps);
                pieceArea = Math.addExact(pieceArea, Math.multiplyExact((long) pieceWidth, repeatedLength));
                motherArea = Math.addExact(motherArea, Math.multiplyExact((long) motherWidth, repeatedLength));
                usableArea = Math.addExact(usableArea, Math.multiplyExact((long) usableWidth, repeatedLength));
            }
        }

        var knifeOptimized = KnifeSetupSequenceOptimizer.optimize(
                rawPatterns, problem.leftTrimMm(), problem.effectiveKerfMm());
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

        // 对外 SlittingResult 100% 遵循全站固定契约（status="FEASIBLE", optimalityProven=false）；
        // 数学最优性证明结论通过 Diagnostics 与日志完整暴露。
        SlittingResult result = new SlittingResult(
                "1",
                "mm",
                HighsSlittingSolverEngine.ENGINE_TYPE,
                "highs-exact-v2-" + backend.label(),
                orderedPatterns.isEmpty() ? "NO_SOLUTION_FOUND" : "FEASIBLE",
                false,
                orderedPatterns,
                fulfillment,
                pieceArea,
                motherArea,
                usableArea,
                totalOver,
                knifeOptimized.estimatedKnifeChanges(),
                knifeOptimized.knifeChangesSaved()
        );
        SlittingValidation.validateResult(problem, result);
        return result;
    }
}
