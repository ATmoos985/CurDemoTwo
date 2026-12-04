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
    static final int DEFAULT_MAX_DISTINCT_WIDTHS = 6;

    private HighsExactSlittingPlanner() {}

    record GroupKey(long lengthMm, String surfaceTreatment) implements Comparable<GroupKey> {
        @Override
        public int compareTo(GroupKey other) {
            int cmp = Long.compare(this.lengthMm, other.lengthMm);
            return cmp != 0 ? cmp : this.surfaceTreatment.compareTo(other.surfaceTreatment);
        }
    }

    /** 单组内部求解产物（统一表达标准精确解、批量规整解与无损序号块解）。 */
    private record SolvedGroup(
            GroupKey key,
            List<SlittingProblem.Order> orders,
            List<SlittingBatchRegularizationPlanner.PatternUsage> patterns,
            List<SlittingResult.Pattern> explicitPatterns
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

        if (problem.softMinWidthMm() != null) {
            var solver = new HighsHsSprSubSolver(bridge);
            var plan = SoftFloorSlittingPlanner.solve(problem, solver, deadlineNanos);
            if (plan == null || !plan.usesTail()) {
                var strict = plan(problem.withSoftFloor(null, null), bridge, startedNanos, deadlineNanos);
                if (strict.result() == null) return strict;
                return new PlanOutcome(SoftFloorSlittingPlanner.summarize(problem, strict.result(),
                        plan == null ? List.of() : plan.bottlenecks()),
                        strict.diagnostics(), false, null);
            }
            List<SolvedGroup> solved = new ArrayList<>();
            for (var patterns : plan.patterns()) {
                var first = patterns.get(0);
                solved.add(new SolvedGroup(new GroupKey(first.lengthMm(), first.surfaceTreatment()),
                        List.of(), List.of(), patterns));
            }
            boolean even = SlittingProblem.BATCH_REG_EVEN_HALFSPACE.equals(problem.effectiveBatchRegularizationMode());
            var result = assembleVerifiedResult(problem, solved, backend, plan.rollsLowerBound(),
                    even ? SlittingProblem.BATCH_REG_OFF : problem.effectiveBatchRegularizationMode(),
                    even, even ? "软收尾方案按零超产与车数优先处理" : null);
            result = SoftFloorSlittingPlanner.summarize(problem, result, plan.bottlenecks());
            var diagnostics = new HighsSlittingSolverEngine.Diagnostics(plan.rollsLowerBound(), plan.proven(), 0,
                    false, "SOFT_FLOOR", backend.label(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos),
                    plan.columns(), solver.lpCalls(), result.patterns().size());
            return new PlanOutcome(result, diagnostics, false, null);
        }

        TreeMap<GroupKey, List<SlittingProblem.Order>> groups = new TreeMap<>();
        for (SlittingProblem.Order order : problem.orders()) {
            groups.computeIfAbsent(new GroupKey(order.lengthMm(), order.surfaceTreatment()), k -> new ArrayList<>())
                    .add(order);
        }

        int maxDistinct = problem.maxDistinctWidths() != null
                ? problem.maxDistinctWidths() : DEFAULT_MAX_DISTINCT_WIDTHS;
        boolean regEnabled = problem.isBatchRegularizationEnabled();
        boolean fastProfile = "FAST".equals(problem.profile());
        boolean effectiveRegEnabled = regEnabled && !fastProfile;
        int remainingOverCap = problem.totalOverCap();
        List<SolvedGroup> solvedGroups = new ArrayList<>(groups.size());
        int groupRemaining = groups.size();

        int totalRollsLb = 0;
        int totalOrigRollsLb = 0;
        boolean allL1Proven = true;
        int totalPatternsLb = 0;
        boolean allL2Proven = true;
        int totalEnumerated = 0;
        int totalLpCalls = 0;
        boolean anyRegFallback = regEnabled && fastProfile;
        boolean anyRegApplied = false;
        String firstRegFallbackReason = (regEnabled && fastProfile)
                ? "快捷预览模式已跳过批量规整，专注验证能否搭切与是否需超产；请使用精确解执行最终优化"
                : null;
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

            boolean isEvenHalfspaceMode = effectiveRegEnabled
                    && SlittingProblem.BATCH_REG_EVEN_HALFSPACE.equals(problem.effectiveBatchRegularizationMode());

            // 精确解非微超产（OFF / ZERO_OVER_EVEN）：优先尝试双引擎共享的 HS-SPR v4（订单级 GF(2) + 半空间序号组优化）
            if (!fastProfile && !isEvenHalfspaceMode && strictEnum.patternCount() > 0
                    && groupOrders.size() >= 2 && HighsProcessBridge.remainingMillis(groupDeadline) >= 3_000L) {
                HsSprSequenceOptimizer.GroupOutcome hsOut = HsSprSequenceOptimizer.optimizeGroup(
                        problem, gk.lengthMm(), gk.surfaceTreatment(), groupOrders,
                        strictEnum, new HighsHsSprSubSolver(bridge), groupDeadline);
                if (hsOut.feasible() && !hsOut.patterns().isEmpty()) {
                    anyRegApplied |= effectiveRegEnabled;
                    totalOrigRollsLb += hsOut.rollsLowerBound();
                    totalRollsLb += hsOut.rollsLowerBound();
                    allL1Proven &= hsOut.l1Proven();
                    totalPatternsLb += hsOut.patterns().size();
                    allL2Proven = false;
                    totalEnumerated += hsOut.enumeratedPatterns();
                    totalLpCalls++;
                    usedChannels.add(hsOut.channel());
                    solvedGroups.add(new SolvedGroup(gk, groupOrders, List.of(), hsOut.patterns()));
                    continue;
                }
            }

            // 若启用可配置批量规整（EVEN_HALFSPACE 或 ZERO_OVER_EVEN 回退兜底；仅精确解执行，FAST 快捷解跳过）
            if (effectiveRegEnabled && strictEnum.patternCount() > 0) {
                int origRollsLb = estimateGroupL1LowerBound(
                        strictEnum, problem.maxWidthMm(), remainingOverCap, problem.profile(), bridge, backend, groupDeadline);
                totalLpCalls++;
                long regDeadline = Math.min(groupDeadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(
                        Math.max(1_000L, HighsProcessBridge.remainingMillis(groupDeadline) * 75 / 100)));
                SlittingBatchRegularizationPlanner.GroupPlanOutcome regOut = SlittingBatchRegularizationPlanner.planGroup(
                        problem, widths, demands, remainingOverCap, maxDistinct, strictEnum, origRollsLb,
                        req -> solveSubProblemForRegularization(req, bridge, backend), regDeadline
                );
                totalLpCalls += regOut.lpCalls();
                if (regOut.regularized() && !regOut.patterns().isEmpty()) {
                    remainingOverCap -= Math.max(0, regOut.totalOverproduced());
                    if (remainingOverCap < 0) {
                        return new PlanOutcome(null, null, true, "多工艺组总超产超出全局上限");
                    }
                    anyRegApplied = true;
                    totalOrigRollsLb += regOut.origRollsLowerBound();
                    totalRollsLb += regOut.rollsLowerBound();
                    allL1Proven &= regOut.l1Proven();
                    totalPatternsLb += regOut.patternsLowerBound();
                    allL2Proven &= regOut.l2Proven();
                    totalEnumerated += regOut.enumeratedPatterns();
                    usedChannels.add(regOut.channel());
                    solvedGroups.add(new SolvedGroup(gk, groupOrders, regOut.patterns(), null));
                    continue;
                }
                anyRegFallback = true;
                if (firstRegFallbackReason == null) {
                    firstRegFallbackReason = regOut.fallbackReason();
                }
            } else if (effectiveRegEnabled) {
                anyRegFallback = true;
                if (firstRegFallbackReason == null) {
                    firstRegFallbackReason = "严格区间无合法全量花型，已自动回退标准精确解";
                }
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

            totalOrigRollsLb += resp.rollsLowerBound();
            totalRollsLb += resp.rollsLowerBound();
            allL1Proven &= resp.l1RollsOptimalProven();
            totalPatternsLb += resp.patternsLowerBound();
            allL2Proven &= resp.l2PatternsOptimalProven();
            totalEnumerated += chosenEnum.patternCount();
            totalLpCalls += resp.lpCalls();
            usedChannels.add(resp.channel());
            solvedGroups.add(new SolvedGroup(gk, groupOrders, extractPatternUsages(chosenEnum, resp), null));
        }

        String appliedRegMode = !regEnabled ? SlittingProblem.BATCH_REG_OFF
                : (anyRegApplied && !anyRegFallback ? problem.effectiveBatchRegularizationMode()
                : (anyRegApplied ? problem.effectiveBatchRegularizationMode() : SlittingProblem.BATCH_REG_OFF));
        SlittingResult result = assembleVerifiedResult(
                problem, solvedGroups, backend, totalOrigRollsLb, appliedRegMode, anyRegFallback, firstRegFallbackReason);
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
        return solveGroup(ep, maxWidthMm, overCap, profile, bridge, backend, deadlineNanos, 1, 0, 0);
    }

    static HighsProcessBridge.GroupSolveResponse solveGroup(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int overCap,
            String profile,
            HighsProcessBridge bridge,
            HighsProcessBridge.Backend backend,
            long deadlineNanos,
            int minRepetitions,
            int maxExtraRolls,
            int maxTotalRollsCap
    ) {
        long remMs = HighsProcessBridge.remainingMillis(deadlineNanos);
        // 预留 IPC/JSON 优雅收尾缓冲，避免 Python 刚好踩穿 Java 硬超时线被误杀
        long safetyMarginMs = Math.min(2_500L, remMs / 6);
        double timeLimitSec = Math.max(0.5, (remMs - safetyMarginMs) / 1000.0);
        if (backend == HighsProcessBridge.Backend.SCIPY_HIGHS) {
            var req = new HighsProcessBridge.GroupSolveRequest(
                    ep.widths(), ep.demands(), ep.rollWidths(), ep.pieceWidths(),
                    ep.distinctCounts(), ep.totalStrips(), ep.colPtr(), ep.rowIdx(), ep.rowVal(),
                    maxWidthMm, overCap, profile, CHANNEL_A_THRESHOLD, timeLimitSec,
                    Math.max(1, minRepetitions), Math.max(0, maxExtraRolls), Math.max(0, maxTotalRollsCap), false
            );
            return bridge.solveGroupViaSciPy(req, deadlineNanos);
        }
        return HighsNativeMpsSolver.solveGroup(ep, maxWidthMm, overCap, profile, bridge, deadlineNanos,
                CHANNEL_A_THRESHOLD, Math.max(1, minRepetitions), Math.max(0, maxExtraRolls), Math.max(0, maxTotalRollsCap));
    }

    private static int estimateGroupL1LowerBound(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int overCap,
            String profile,
            HighsProcessBridge bridge,
            HighsProcessBridge.Backend backend,
            long deadlineNanos
    ) {
        if (ep.patternCount() == 0) return 0;
        if (backend == HighsProcessBridge.Backend.SCIPY_HIGHS) {
            var req = new HighsProcessBridge.GroupSolveRequest(
                    ep.widths(), ep.demands(), ep.rollWidths(), ep.pieceWidths(),
                    ep.distinctCounts(), ep.totalStrips(), ep.colPtr(), ep.rowIdx(), ep.rowVal(),
                    maxWidthMm, overCap, profile, CHANNEL_A_THRESHOLD,
                    Math.min(2.0, Math.max(0.3, HighsProcessBridge.remainingMillis(deadlineNanos) / 1000.0)),
                    1, 0, 0, true
            );
            var resp = bridge.solveGroupViaSciPy(req, deadlineNanos);
            return resp != null && resp.rollsLowerBound() > 0 ? resp.rollsLowerBound() : 0;
        }
        return HighsNativeMpsSolver.estimateL1LowerBound(ep, bridge, deadlineNanos);
    }

    private static SlittingBatchRegularizationPlanner.SubProblemSolution solveSubProblemForRegularization(
            SlittingBatchRegularizationPlanner.SubProblemRequest req,
            HighsProcessBridge bridge,
            HighsProcessBridge.Backend backend
    ) {
        var ep = HighsPatternEnumerator.enumerate(
                req.widths(), req.demands(), req.minWidthMm(), req.maxWidthMm(), req.widthStepMm(),
                req.maxDistinctWidths(), 0, false, MAX_ENUMERATED_PATTERNS, req.deadlineNanos());
        if (ep.truncated() || ep.timedOut() || ep.patternCount() == 0) {
            return SlittingBatchRegularizationPlanner.SubProblemSolution.infeasible(0);
        }
        var resp = solveGroup(ep, req.maxWidthMm(), req.overCap(), req.profile(), bridge, backend,
                req.deadlineNanos(), req.minRepetitions(), req.maxExtraRolls(), req.maxTotalRollsCap());
        if (resp == null || !isFeasibleStatus(resp.status()) || resp.selectedIndices().length == 0) {
            return SlittingBatchRegularizationPlanner.SubProblemSolution.infeasible(resp != null ? resp.lpCalls() : 0);
        }
        return new SlittingBatchRegularizationPlanner.SubProblemSolution(
                true, extractPatternUsages(ep, resp), resp.totalRolls(), resp.totalOverproduced(),
                resp.rollsLowerBound(), resp.l1RollsOptimalProven(),
                resp.patternsLowerBound(), resp.l2PatternsOptimalProven(),
                resp.channel(), ep.patternCount(), resp.lpCalls());
    }

    private static List<SlittingBatchRegularizationPlanner.PatternUsage> extractPatternUsages(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            HighsProcessBridge.GroupSolveResponse resp
    ) {
        int[] selIdx = resp.selectedIndices();
        int[] selRep = resp.selectedRepetitions();
        List<SlittingBatchRegularizationPlanner.PatternUsage> list = new ArrayList<>(selIdx.length);
        for (int k = 0; k < selIdx.length; k++) {
            int col = selIdx[k], reps = selRep[k];
            if (reps <= 0) continue;
            int s = ep.colPtr()[col], e = ep.colPtr()[col + 1], len = e - s;
            int[] sw = new int[len], sc = new int[len];
            for (int i = 0; i < len; i++) {
                sw[i] = ep.widths()[ep.rowIdx()[s + i]];
                sc[i] = ep.rowVal()[s + i];
            }
            list.add(new SlittingBatchRegularizationPlanner.PatternUsage(
                    ep.rollWidths()[col], ep.pieceWidths()[col], sw, sc, reps));
        }
        return list;
    }

    /** 确定性订单分配、换刀 TSP 排序、重编号并通过 {@link SlittingValidation} 独立验真。 */
    private static SlittingResult assembleVerifiedResult(
            SlittingProblem problem,
            List<SolvedGroup> solvedGroups,
            HighsProcessBridge.Backend backend,
            int totalOrigRollsLb,
            String appliedRegMode,
            boolean anyRegFallback,
            String firstRegFallbackReason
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
                problem, appliedRegMode, orderedPatterns, totalOrigRollsLb, anyRegFallback, firstRegFallbackReason);
        SlittingResult.SequenceGroupSummary seqSummary = SlittingSequenceGroupSupport.computeSummary(
                problem, orderedPatterns, fulfillment);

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
                knifeOptimized.knifeChangesSaved(),
                regSummary,
                seqSummary
        ).withKnifeSequenceSummary(knifeOptimized.knifeSequenceSummary());
        SlittingValidation.validateResult(problem, result);
        return result;
    }
}
