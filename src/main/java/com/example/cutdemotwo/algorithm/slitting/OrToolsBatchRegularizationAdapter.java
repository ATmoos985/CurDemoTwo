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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * OR-Tools 1D v2 可配置批量规整适配器：
 * 复用 {@link SlittingBatchRegularizationPlanner} 共享奇偶分解/半空间规划器，
 * 回调 {@link OrToolsV2FullSpaceEnhancer#solveWithMinPatternUsage} 原生求解带最小批量硬下界的半空间子问题。
 */
final class OrToolsBatchRegularizationAdapter {
    private static final Logger log = LoggerFactory.getLogger(OrToolsBatchRegularizationAdapter.class);
    private static final int DEFAULT_MAX_DISTINCT_WIDTHS = 4;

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
        OrToolsHsSprSubSolver subSolver = new OrToolsHsSprSubSolver();

        List<SolvedGroup> solvedGroups = new ArrayList<>(groups.size());
        int totalOrigRollsLb = 0;
        int totalRollsLb = 0;
        int totalPatternsLb = 0;
        int totalEnumerated = 0;
        boolean allL1Proven = true;
        int remainingGroups = groups.size();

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
        SlittingResult.BatchRegularizationSummary regSummary = SlittingBatchRegularizationPlanner.buildSummary(
                problem, appliedMode, orderedPatterns, totalOrigRollsLb, false, null);
        SlittingResult.SequenceGroupSummary seqSummary = SlittingSequenceGroupSupport.computeSummary(
                problem, orderedPatterns, fulfillment);

        SlittingResult result = new SlittingResult(
                "1", "mm", "ortools-1d", "newsolver-ortools-9.10",
                orderedPatterns.isEmpty() ? "NO_SOLUTION_FOUND" : "FEASIBLE",
                false, orderedPatterns, fulfillment, pieceArea, motherArea, usableArea, totalOver,
                knifeOptimized.estimatedKnifeChanges(), knifeOptimized.knifeChangesSaved(), regSummary, seqSummary);
        SlittingValidation.validateResult(problem, result);
        return result;
    }
}
