package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 双引擎共享的一维分切可配置批量规整（去奇数车/去零碎车）前置纯算法规划器。
 * <p>
 * 零 Spring/业务层依赖，通过纯数据回调接口 {@link HalfSpaceSubProblemSolver} 同时赋能
 * {@code highs-1d} 与 {@code ortools-1d}：
 * <ul>
 *   <li>{@code ZERO_OVER_EVEN}（模式 1）：严格 0 超产；极小偶数宽幅合切预打包 + GF(2) 异或最小基大批量奇数中和
 *       + 剩余全偶数需求半空间代换 {@code x_p = 2 u_p} 与硬下界 {@code u_p >= k y_p}；</li>
 *   <li>{@code EVEN_HALFSPACE}（模式 2）：在 {@code totalOverCap} 预算内将奇数需求 +1、极小需求补至最小批量后，
 *       全量进入偶数半空间代换 {@code x_p = 2 u_p} 与硬下界 {@code u_p >= k y_p}，实现 0 奇数车与 0 零碎车；</li>
 *   <li>任意不适用、不可行、超车数/超产预算或超时情况均安全返回回退信号，由调用引擎无缝切回标准精确解。</li>
 * </ul>
 */
public final class SlittingBatchRegularizationPlanner {
    private static final int MAX_GF2_CANDIDATES_TO_SOLVE = 2;

    private SlittingBatchRegularizationPlanner() {}

    /** 底层半空间/单工艺组求解回调（由 highs-1d 或 ortools-1d 各自提供实现）。 */
    @FunctionalInterface
    public interface HalfSpaceSubProblemSolver {
        SubProblemSolution solve(SubProblemRequest request);
    }

    /** 单工艺组纯算法子问题请求。 */
    public record SubProblemRequest(
            int[] widths,
            int[] demands,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int maxDistinctWidths,
            int overCap,
            int minRepetitions,
            int maxExtraRolls,
            int maxTotalRollsCap,
            String profile,
            long deadlineNanos
    ) {}

    /** 脱离特定求解器列索引的通用单花型用量表示。 */
    public record PatternUsage(
            int rollWidthMm,
            int pieceWidthMm,
            int[] stationWidths,
            int[] stationCounts,
            int repetitions
    ) {}

    /** 底层子求解器返回结果。 */
    public record SubProblemSolution(
            boolean feasible,
            List<PatternUsage> patterns,
            int totalRolls,
            int totalOverproduced,
            int rollsLowerBound,
            boolean l1Proven,
            int patternsLowerBound,
            boolean l2Proven,
            String channel,
            int enumeratedPatterns,
            int lpCalls
    ) {
        public static SubProblemSolution infeasible(int lpCalls) {
            return new SubProblemSolution(false, List.of(), 0, 0, 0, false, 0, false, "NONE", 0, lpCalls);
        }
    }

    /** 单工艺组批量规整规划结果；{@code regularized=false} 表示应安全回退标准精确解。 */
    public record GroupPlanOutcome(
            boolean regularized,
            String appliedMode,
            List<PatternUsage> patterns,
            int totalRolls,
            int totalOverproduced,
            int origRollsLowerBound,
            int rollsLowerBound,
            boolean l1Proven,
            int patternsLowerBound,
            boolean l2Proven,
            String channel,
            int enumeratedPatterns,
            int lpCalls,
            String fallbackReason
    ) {
        static GroupPlanOutcome fallback(int origRollsLb, int enumerated, int lpCalls, String reason) {
            return new GroupPlanOutcome(
                    false, SlittingProblem.BATCH_REG_OFF, List.of(), 0, 0,
                    origRollsLb, origRollsLb, false, 0, false, "FALLBACK",
                    enumerated, lpCalls, reason);
        }
    }

    /** 对单个工艺组执行可配置批量规整规划。 */
    public static GroupPlanOutcome planGroup(
            SlittingProblem problem,
            int[] widths,
            int[] demands,
            int remainingOverCap,
            int maxDistinctWidths,
            HighsPatternEnumerator.EnumeratedPatterns origEnum,
            int origRollsLowerBound,
            HalfSpaceSubProblemSolver subSolver,
            long deadlineNanos
    ) {
        ComputationCancellation.check();
        String mode = problem.effectiveBatchRegularizationMode();
        if (!problem.isBatchRegularizationEnabled()) {
            return GroupPlanOutcome.fallback(origRollsLowerBound, 0, 0, null);
        }
        int minReps = problem.effectiveMinRepetitionsPerPattern();
        int maxExtraRolls = problem.effectiveMaxExtraRolls();
        int origAreaLb = computeAreaLowerBound(widths, demands, problem.maxWidthMm());
        int origRollsLb = Math.max(origAreaLb, origRollsLowerBound);

        if (origRollsLb < 2 * minReps) {
            return GroupPlanOutcome.fallback(origRollsLb, 0, 0,
                    "订单理论车数(" + origRollsLb + " 车)小于最小批量规整门槛(" + (2 * minReps) + " 车)，已自动回退标准精确解");
        }

        if (SlittingProblem.BATCH_REG_EVEN_HALFSPACE.equals(mode)) {
            return planEvenHalfspace(
                    problem, widths, demands, remainingOverCap, maxDistinctWidths,
                    minReps, maxExtraRolls, origRollsLb, subSolver, deadlineNanos);
        }
        if (SlittingProblem.BATCH_REG_ZERO_OVER_EVEN.equals(mode)) {
            return planZeroOverEven(
                    problem, widths, demands, maxDistinctWidths,
                    minReps, maxExtraRolls, origEnum, origRollsLb, subSolver, deadlineNanos);
        }
        return GroupPlanOutcome.fallback(origRollsLb, 0, 0, "不支持的批量规整模式: " + mode);
    }

    /** 构建全请求批量规整摘要（严格对齐 {@link SlittingResult.BatchRegularizationSummary} 契约）。 */
    public static SlittingResult.BatchRegularizationSummary buildSummary(
            SlittingProblem problem,
            String appliedMode,
            List<SlittingResult.Pattern> patterns,
            int totalOrigRollsLowerBound,
            boolean fallbackTriggered,
            String fallbackReason
    ) {
        if (!problem.isBatchRegularizationEnabled()) {
            return null;
        }
        int threshold = problem.effectiveMinRepetitionsPerPattern();
        int oddCount = 0;
        int smallCount = 0;
        int minObserved = Integer.MAX_VALUE;
        int totalRolls = 0;
        for (SlittingResult.Pattern p : patterns) {
            totalRolls += p.repetitions();
            if (p.sequenceBlocks() != null && !p.sequenceBlocks().isEmpty()) {
                for (SlittingResult.SequenceBlock blk : p.sequenceBlocks()) {
                    int reps = blk.repetitions();
                    if ((reps & 1) != 0) oddCount++;
                    if (reps < threshold) smallCount++;
                    if (reps < minObserved) minObserved = reps;
                }
            } else {
                int reps = p.repetitions();
                if ((reps & 1) != 0) oddCount++;
                if (reps < threshold) smallCount++;
                if (reps < minObserved) minObserved = reps;
            }
        }
        if (patterns.isEmpty()) {
            minObserved = 0;
        }
        int extraRollsUsed = totalOrigRollsLowerBound > 0
                ? Math.max(0, totalRolls - totalOrigRollsLowerBound)
                : 0;
        return new SlittingResult.BatchRegularizationSummary(
                problem.effectiveBatchRegularizationMode(),
                appliedMode,
                oddCount,
                smallCount,
                minObserved,
                extraRollsUsed,
                fallbackTriggered,
                fallbackTriggered ? fallbackReason : null
        );
    }

    /** 快捷构建整单回退标准解时的摘要。 */
    public static SlittingResult.BatchRegularizationSummary buildFallbackSummary(
            SlittingProblem problem,
            List<SlittingResult.Pattern> patterns,
            String fallbackReason
    ) {
        return buildSummary(problem, SlittingProblem.BATCH_REG_OFF, patterns, 0, true, fallbackReason);
    }

    private static GroupPlanOutcome planEvenHalfspace(
            SlittingProblem problem,
            int[] widths,
            int[] demands,
            int remainingOverCap,
            int maxDistinctWidths,
            int minReps,
            int maxExtraRolls,
            int origRollsLb,
            HalfSpaceSubProblemSolver subSolver,
            long deadlineNanos
    ) {
        int m = widths.length;
        int[] halfDemands = new int[m];
        long neededOverLong = 0L;
        for (int i = 0; i < m; i++) {
            int evenUp = demands[i] + (demands[i] & 1);
            int target = Math.max(minReps, evenUp);
            halfDemands[i] = target / 2;
            neededOverLong += (target - demands[i]);
        }
        if (neededOverLong > remainingOverCap) {
            return GroupPlanOutcome.fallback(origRollsLb, 0, 0,
                    "凑偶与最小批量补齐至少需超产 " + neededOverLong + " 卷，超出可用超产上限 "
                            + remainingOverCap + " 卷，已自动回退标准精确解");
        }
        int neededOver = (int) neededOverLong;
        int totalRollsCap = origRollsLb + maxExtraRolls;
        int maxHalfRollsCap = totalRollsCap / 2;
        int halfAreaLb = computeAreaLowerBound(widths, halfDemands, problem.maxWidthMm());
        if (halfAreaLb > maxHalfRollsCap) {
            return GroupPlanOutcome.fallback(origRollsLb, 0, 0,
                    "全偶数半空间理论最少车数(" + (2 * halfAreaLb) + " 车)超出允许车数上限("
                            + totalRollsCap + " 车)，已自动回退标准精确解");
        }

        int k = Math.max(1, minReps / 2);
        int halfOverCap = Math.max(0, (remainingOverCap - neededOver) / 2);
        int halfExtraAllowance = Math.max(0, maxExtraRolls / 2);
        SubProblemRequest halfReq = new SubProblemRequest(
                widths, halfDemands,
                problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                maxDistinctWidths, halfOverCap, k, halfExtraAllowance, maxHalfRollsCap,
                problem.profile(), deadlineNanos
        );
        SubProblemSolution sol = subSolver.solve(halfReq);
        if (sol == null || !sol.feasible() || sol.patterns().isEmpty()) {
            return GroupPlanOutcome.fallback(origRollsLb,
                    sol != null ? sol.enumeratedPatterns() : 0,
                    sol != null ? sol.lpCalls() : 0,
                    "全偶数半空间在硬批量下界(>=" + minReps + " 车)与车数预算内未求得可行解，已自动回退标准精确解");
        }

        List<PatternUsage> doubled = doubleAndMergePatterns(sol.patterns());
        int finalRolls = sumRolls(doubled);
        int finalOver = verifyCoverageAndOverproduction(widths, demands, doubled, false);
        if (finalOver < 0 || finalOver > remainingOverCap || finalRolls > totalRollsCap) {
            return GroupPlanOutcome.fallback(origRollsLb, sol.enumeratedPatterns(), sol.lpCalls(),
                    "全偶数半空间还原结果超出车数或超产预算，已自动回退标准精确解");
        }
        for (PatternUsage pu : doubled) {
            if ((pu.repetitions() & 1) != 0 || pu.repetitions() < minReps) {
                return GroupPlanOutcome.fallback(origRollsLb, sol.enumeratedPatterns(), sol.lpCalls(),
                        "全偶数半空间还原结果不满足最小偶数批量约束，已自动回退标准精确解");
            }
        }
        return new GroupPlanOutcome(
                true, SlittingProblem.BATCH_REG_EVEN_HALFSPACE, doubled,
                finalRolls, finalOver, origRollsLb,
                Math.max(origRollsLb, sol.rollsLowerBound() * 2), false,
                sol.patternsLowerBound(), false,
                "REG_EVEN_HALFSPACE+" + sol.channel(),
                sol.enumeratedPatterns(), sol.lpCalls(), null
        );
    }

    private static GroupPlanOutcome planZeroOverEven(
            SlittingProblem problem,
            int[] widths,
            int[] demands,
            int maxDistinctWidths,
            int minReps,
            int maxExtraRolls,
            HighsPatternEnumerator.EnumeratedPatterns origEnum,
            int origRollsLb,
            HalfSpaceSubProblemSolver subSolver,
            long deadlineNanos
    ) {
        HighsPatternEnumerator.EnumeratedPatterns ep = origEnum != null ? origEnum : HighsPatternEnumerator.enumerate(
                widths, demands,
                problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                maxDistinctWidths, 0, false, HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, deadlineNanos
        );
        if (ep.truncated() || ep.timedOut() || ep.patternCount() == 0) {
            return GroupPlanOutcome.fallback(origRollsLb, ep.patternCount(), 0,
                    "全量花型枚举超限或为空，已自动回退标准精确解");
        }

        int m = widths.length;
        int[] rem = demands.clone();
        List<PatternUsage> prepacked = new ArrayList<>();

        if (!SlittingParityDecomposer.prepackSmallEvenDemands(ep, rem, minReps, problem.maxWidthMm(), prepacked)) {
            return GroupPlanOutcome.fallback(origRollsLb, ep.patternCount(), 0,
                    "极小偶数宽幅无法以零超产紧凑合切，已自动回退标准精确解");
        }

        int prepackedRolls = sumRolls(prepacked);
        int requiredOddParity = (maxExtraRolls == 0) ? ((origRollsLb - prepackedRolls) & 1) : -1;
        List<SlittingParityDecomposer.OddNeutralizationCandidate> candidates =
                SlittingParityDecomposer.findOddNeutralizationCandidates(
                        ep, rem, minReps, problem.maxWidthMm(), requiredOddParity);
        if (candidates.isEmpty()) {
            return GroupPlanOutcome.fallback(origRollsLb, ep.patternCount(), 0,
                    "未能在合法花型空间找到满足零超产的 GF(2) 奇偶中和基，已自动回退标准精确解");
        }

        int totalRollsCap = origRollsLb + maxExtraRolls;
        int k = Math.max(1, minReps / 2);
        int totalLpCalls = 0;
        GroupPlanOutcome bestOutcome = null;
        int maxTries = Math.min(MAX_GF2_CANDIDATES_TO_SOLVE, candidates.size());
        long remainingBudgetNanos = Math.max(1_000_000_000L, deadlineNanos - System.nanoTime());

        for (int ci = 0; ci < maxTries; ci++) {
            ComputationCancellation.check();
            if (System.nanoTime() >= deadlineNanos) break;
            var cand = candidates.get(ci);
            List<PatternUsage> prefixPatterns = new ArrayList<>(prepacked);
            prefixPatterns.addAll(cand.oddPatterns());
            int preRolls = sumRolls(prefixPatterns);
            int[] remAfterOdd = cand.remainingDemands();

            int nonZeroCount = 0;
            for (int v : remAfterOdd) {
                if (v > 0) nonZeroCount++;
            }
            if (nonZeroCount == 0) {
                List<PatternUsage> merged = mergePatterns(prefixPatterns);
                int rolls = sumRolls(merged);
                if (rolls <= totalRollsCap && verifyCoverageAndOverproduction(widths, demands, merged, true) == 0) {
                    return new GroupPlanOutcome(
                            true, SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, merged,
                            rolls, 0, origRollsLb, origRollsLb, rolls == origRollsLb,
                            merged.size(), false, "REG_ZERO_OVER_EVEN_DIRECT",
                            ep.patternCount(), totalLpCalls, null);
                }
                continue;
            }

            int[] subWidths = new int[nonZeroCount];
            int[] subHalfDemands = new int[nonZeroCount];
            int si = 0;
            boolean validEven = true;
            for (int i = 0; i < m; i++) {
                if (remAfterOdd[i] == 0) continue;
                if (remAfterOdd[i] < 0 || (remAfterOdd[i] & 1) != 0) {
                    validEven = false;
                    break;
                }
                subWidths[si] = widths[i];
                subHalfDemands[si] = remAfterOdd[i] / 2;
                si++;
            }
            if (!validEven) continue;

            int maxHalfRollsCap = (totalRollsCap - preRolls) / 2;
            int halfAreaLb = computeAreaLowerBound(subWidths, subHalfDemands, problem.maxWidthMm());
            if (maxHalfRollsCap <= 0 || halfAreaLb > maxHalfRollsCap) continue;

            long tryDeadline = (ci + 1 < maxTries)
                    ? Math.min(deadlineNanos, System.nanoTime() + (remainingBudgetNanos * 65 / 100))
                    : deadlineNanos;
            int halfExtraAllowance = Math.max(0, (maxExtraRolls + 1) / 2);
            SubProblemRequest halfReq = new SubProblemRequest(
                    subWidths, subHalfDemands,
                    problem.minWidthMm(), problem.maxWidthMm(), problem.widthStepMm(),
                    maxDistinctWidths, 0, k, halfExtraAllowance, maxHalfRollsCap,
                    problem.profile(), tryDeadline
            );
            SubProblemSolution sol = subSolver.solve(halfReq);
            if (sol != null) totalLpCalls += sol.lpCalls();
            if (sol == null || !sol.feasible() || sol.patterns().isEmpty()) continue;

            List<PatternUsage> combined = new ArrayList<>(prefixPatterns);
            for (PatternUsage pu : sol.patterns()) {
                combined.add(new PatternUsage(
                        pu.rollWidthMm(), pu.pieceWidthMm(),
                        pu.stationWidths(), pu.stationCounts(),
                        Math.multiplyExact(pu.repetitions(), 2)));
            }
            List<PatternUsage> merged = mergePatterns(combined);
            int finalRolls = sumRolls(merged);
            int over = verifyCoverageAndOverproduction(widths, demands, merged, true);
            if (over != 0 || finalRolls > totalRollsCap) continue;

            GroupPlanOutcome candidateOutcome = new GroupPlanOutcome(
                    true, SlittingProblem.BATCH_REG_ZERO_OVER_EVEN, merged,
                    finalRolls, 0, origRollsLb, origRollsLb, finalRolls == origRollsLb,
                    sol.patternsLowerBound(), false,
                    "REG_ZERO_OVER_EVEN+" + sol.channel(),
                    ep.patternCount() + sol.enumeratedPatterns(), totalLpCalls, null
            );
            if (isBetterZeroOverOutcome(candidateOutcome, bestOutcome)) {
                bestOutcome = candidateOutcome;
            }
            if (bestOutcome != null && bestOutcome.totalRolls() <= origRollsLb + 1) {
                break;
            }
        }

        if (bestOutcome != null) {
            return bestOutcome;
        }
        return GroupPlanOutcome.fallback(origRollsLb, ep.patternCount(), totalLpCalls,
                "零超产 GF(2) 奇偶分解与偶数半空间未能在允许车数上限(" + totalRollsCap + " 车)内出解，已自动回退标准精确解");
    }

    private static boolean isBetterZeroOverOutcome(GroupPlanOutcome cand, GroupPlanOutcome best) {
        if (best == null) return true;
        if (cand.totalRolls() != best.totalRolls()) {
            return cand.totalRolls() < best.totalRolls();
        }
        return cand.patterns().size() < best.patterns().size();
    }

    private static List<PatternUsage> doubleAndMergePatterns(List<PatternUsage> halfPatterns) {
        List<PatternUsage> doubled = new ArrayList<>(halfPatterns.size());
        for (PatternUsage p : halfPatterns) {
            doubled.add(new PatternUsage(
                    p.rollWidthMm(), p.pieceWidthMm(),
                    p.stationWidths(), p.stationCounts(),
                    Math.multiplyExact(p.repetitions(), 2)));
        }
        return mergePatterns(doubled);
    }

    private static List<PatternUsage> mergePatterns(List<PatternUsage> raw) {
        Map<String, PatternUsage> merged = new LinkedHashMap<>();
        for (PatternUsage p : raw) {
            if (p.repetitions() <= 0) continue;
            String key = patternKey(p);
            PatternUsage prev = merged.get(key);
            if (prev == null) {
                merged.put(key, p);
            } else {
                merged.put(key, new PatternUsage(
                        prev.rollWidthMm(), prev.pieceWidthMm(),
                        prev.stationWidths(), prev.stationCounts(),
                        Math.addExact(prev.repetitions(), p.repetitions())));
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static String patternKey(PatternUsage p) {
        StringBuilder sb = new StringBuilder();
        sb.append(p.rollWidthMm()).append(':');
        for (int i = 0; i < p.stationWidths().length; i++) {
            if (i > 0) sb.append(',');
            sb.append(p.stationWidths()[i]).append('x').append(p.stationCounts()[i]);
        }
        return sb.toString();
    }

    private static int sumRolls(List<PatternUsage> patterns) {
        int total = 0;
        for (PatternUsage p : patterns) {
            total = Math.addExact(total, p.repetitions());
        }
        return total;
    }

    private static int verifyCoverageAndOverproduction(
            int[] widths,
            int[] demands,
            List<PatternUsage> patterns,
            boolean exactZeroOver
    ) {
        Map<Integer, Long> produced = new HashMap<>(widths.length * 2);
        for (PatternUsage p : patterns) {
            for (int i = 0; i < p.stationWidths().length; i++) {
                produced.merge(p.stationWidths()[i], (long) p.stationCounts()[i] * p.repetitions(), Long::sum);
            }
        }
        long totalOver = 0L;
        for (int i = 0; i < widths.length; i++) {
            long prod = produced.getOrDefault(widths[i], 0L);
            if (prod < demands[i]) return -1;
            if (exactZeroOver && prod != demands[i]) return -1;
            totalOver += (prod - demands[i]);
        }
        return (int) totalOver;
    }

    static int computeAreaLowerBound(int[] widths, int[] demands, int maxWidthMm) {
        long totalArea = 0L;
        for (int i = 0; i < widths.length; i++) {
            totalArea += (long) widths[i] * demands[i];
        }
        if (totalArea <= 0L || maxWidthMm <= 0) return 0;
        return (int) ((totalArea + maxWidthMm - 1L) / maxWidthMm);
    }

    /** 共享已求解工艺组载体（供 {@code highs-1d} 与 {@code ortools-1d} 联合组装验证结果）。 */
    record AssembledGroup(
            long lengthMm,
            String surfaceTreatment,
            List<SlittingProblem.Order> orders,
            List<PatternUsage> patterns,
            List<SlittingResult.Pattern> explicitPatterns
    ) {}

    /** 双引擎共享的确定性订单分配、换刀 TSP 排序、重编号及 {@link SlittingValidation} 独立验真入口。 */
    static SlittingResult assembleVerifiedResult(
            SlittingProblem problem,
            List<AssembledGroup> solvedGroups,
            String engineType,
            String engineVersion,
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

        for (AssembledGroup sg : solvedGroups) {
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
            for (PatternUsage pu : sg.patterns()) {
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
                        sg.lengthMm(),
                        sg.surfaceTreatment(),
                        reps,
                        stations,
                        allocList
                ));
                long repeatedLength = Math.multiplyExact(sg.lengthMm(), reps);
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

        SlittingResult.BatchRegularizationSummary regSummary = buildSummary(
                problem, appliedRegMode, orderedPatterns, totalOrigRollsLb, anyRegFallback, firstRegFallbackReason);
        SlittingResult.SequenceGroupSummary seqSummary = SlittingSequenceGroupSupport.computeSummary(
                problem, orderedPatterns, fulfillment);

        SlittingResult result = new SlittingResult(
                "1",
                "mm",
                engineType,
                engineVersion,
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
