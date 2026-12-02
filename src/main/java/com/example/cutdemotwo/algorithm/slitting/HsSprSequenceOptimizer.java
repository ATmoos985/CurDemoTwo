package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;

import java.util.*;

/**
 * 确定性新一代一维序号组优化内核（{@code HS-SPR v4}，零 Spring/业务依赖）。
 * <p>
 * 核心机理：
 * <ol>
 *   <li>订单级 {@code GF(2)} 奇偶中和（分层 Tier-1 {@code cap >= 3} 优先，全偶订单直接跳过或仅调总奇偶）；</li>
 *   <li>原生偶数半空间精确降维 {@code c_k = v_k + 2 u_k}，在代数结构上消除 98%+ 产能的奇偶与 1 车耦合；</li>
 *   <li>多基择优 + 固定步数确定性 2-var/3-var 半空间微邻域 LNS + 奇偶联合微邻域重优化；</li>
 *   <li>按物理刀型聚类并无损输出显式 {@link SlittingResult.SequenceBlock}，彻底规避输出端压扁退化。</li>
 * </ol>
 */
final class HsSprSequenceOptimizer {
    @FunctionalInterface
    interface StageProfiler {
        void onEvent(String stage, long elapsedMs, String detail);
    }

    static void withStageProfiler(StageProfiler profiler, Runnable action) {
        HsSprModel.StageProfilerSink sink = profiler == null ? null : profiler::onEvent;
        HsSprModel.withStageProfiler(sink, action);
    }

    private HsSprSequenceOptimizer() {}

    record GroupOutcome(
            boolean feasible,
            List<SlittingResult.Pattern> patterns,
            Map<String, Integer> producedByOrderId,
            int totalRolls,
            int rollsLowerBound,
            boolean l1Proven,
            int enumeratedPatterns,
            String channel,
            String fallbackReason
    ) {
        static GroupOutcome fallback(String reason, int enumerated) {
            return new GroupOutcome(false, List.of(), Map.of(), 0, 0, false, enumerated, "FALLBACK", reason);
        }
    }

    static GroupOutcome optimizeGroup(
            SlittingProblem problem,
            long lengthMm,
            String surfaceTreatment,
            List<SlittingProblem.Order> groupOrders,
            HighsPatternEnumerator.EnumeratedPatterns ep,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        ComputationCancellation.check();
        int nOrd = groupOrders.size();
        if (nOrd < 2 || ep == null || ep.patternCount() == 0) {
            return GroupOutcome.fallback("单订单或无严格可行物理花型", ep == null ? 0 : ep.patternCount());
        }

        int[] orderWidths = new int[nOrd];
        int[] orderDemands = new int[nOrd];
        int[] orderWIdx = new int[nOrd];
        int[] widths = ep.widths();
        int m = widths.length;
        Map<Integer, Integer> wToIdx = new HashMap<>(m * 2);
        for (int i = 0; i < m; i++) {
            wToIdx.put(widths[i], i);
        }
        int totalOrderQty = 0;
        for (int i = 0; i < nOrd; i++) {
            SlittingProblem.Order o = groupOrders.get(i);
            orderWidths[i] = o.widthMm();
            orderDemands[i] = o.quantity();
            orderWIdx[i] = wToIdx.get(o.widthMm());
            totalOrderQty += o.quantity();
        }
        if (totalOrderQty < 4) {
            return GroupOutcome.fallback("订单总条数过小", ep.patternCount());
        }

        long tGroupStart = System.nanoTime();
        // 1. 物理连续松弛下界 Z_LB
        long tLp = System.nanoTime();
        List<HsSprModel.PhysPat> physSorted = HsSprModel.buildSortedPhysPats(ep);
        int zLb = HsSprModel.computePhysicalLpBound(ep, subSolver, deadlineNanos);
        HsSprModel.emitProfile("1.物理LP下界", tLp, "nOrd=" + nOrd + ",physPats=" + ep.patternCount() + ",zLb=" + zLb);
        if (zLb <= 0) {
            return GroupOutcome.fallback("严格 0 超产区间连续 LP 不可行", ep.patternCount());
        }
        if (zLb < 6 || totalOrderQty < 16) {
            return GroupOutcome.fallback("极小批量算例保持标准精确通道", ep.patternCount());
        }

        // 2. 订单级 GF(2) 奇数基求解
        long tGf2 = System.nanoTime();
        List<List<HsSprModel.SeqKey>> oddBases = HsSprOddBasisFinder.findOddBases(
                nOrd, orderWidths, orderDemands, orderWIdx, widths,
                physSorted, zLb, problem.minWidthMm(), problem.maxWidthMm(),
                subSolver, deadlineNanos);
        HsSprModel.emitProfile("2.奇数核枚举与GF2", tGf2, "bases=" + oddBases.size());
        boolean allOrdersEvenAndEvenLb = (zLb % 2 == 0) && Arrays.stream(orderDemands).allMatch(d -> (d & 1) == 0);
        if (oddBases.isEmpty() && !allOrdersEvenAndEvenLb) {
            return GroupOutcome.fallback("无法在 0 超产前提下构造满足总车数奇偶的订单级 GF(2) 基", ep.patternCount());
        }

        // 3. 多基初筛与零单车优先择优（中小规模及 OR-Tools 评估最多 2 个基；HiGHS 大规模优先 1 个高质量 Tier-1 基，失败顺延）
        boolean fastHintSolver = subSolver.roundScale() < 0.99;
        boolean smallSymmetric = nOrd <= 28;
        int evalBasesLimit = (smallSymmetric || fastHintSolver) ? 2 : 1;
        long tInit = System.nanoTime();
        HsSprModel.InitCandidate bestInit = HsSprBaseScreener.screenCandidateBases(
                nOrd, orderWidths, orderDemands, orderWIdx, widths, ep.demands(),
                physSorted, zLb, problem.maxWidthMm(), problem.timeLimitSeconds(), allOrdersEvenAndEvenLb,
                oddBases, evalBasesLimit, smallSymmetric && !fastHintSolver, subSolver, deadlineNanos);
        if (bestInit == null) {
            HsSprModel.emitProfile("3.初筛候选总计", tInit, "feasible=false");
            return GroupOutcome.fallback("半空间奇偶中和方案不可行，已回退标准精确解", ep.patternCount());
        }
        HsSprModel.emitProfile("3.初筛候选总计", tInit, "initScore=" + bestInit.rankScore()
                + ",oddUses=" + bestInit.oddUses().size() + ",useLe4Pool=" + bestInit.useLe4Pool());

        List<HsSprModel.PhysPat> lnsPhysPool = physSorted;
        if (bestInit.useLe4Pool()) {
            List<HsSprModel.PhysPat> filteredLe4 = physSorted.stream().filter(p -> p.wIdx().length <= 4).toList();
            if (!filteredLe4.isEmpty() && (fastHintSolver || filteredLe4.size() * 100L >= physSorted.size() * 85L)) {
                lnsPhysPool = filteredLe4;
            }
        }

        // 4. 固定步数确定性 2-var / 3-var 半空间微邻域 LNS（持有了合法 incumbent，任何子阶段超时绝不丢失解）
        int[] roundsCfg = resolveDeterministicRounds(nOrd, physSorted.size(), problem.timeLimitSeconds(), subSolver.roundScale());
        int rounds2v = roundsCfg[0];
        int rounds3v = roundsCfg[1];
        int nodeLim2v = roundsCfg[2];
        int nodeLim3v = roundsCfg[3];

        int bitWords = (m + 63) / 64;
        Set<HsSprModel.SeqKey> archive = new TreeSet<>(bestInit.archive());
        List<HsSprModel.SeqUse> curOddUses = new ArrayList<>(bestInit.oddUses());
        Set<HsSprModel.SeqKey> oddKeySet = new TreeSet<>();
        for (HsSprModel.SeqUse ou : curOddUses) {
            oddKeySet.add(ou.key());
            archive.add(ou.key());
        }

        Map<HsSprModel.SeqKey, Integer> curHalfSeq = new TreeMap<>(bestInit.halfSeq());
        HsSprModel.ScoreTuple curScore = HsSprModel.evaluateLifted(curOddUses, curHalfSeq);
        SplittableRandom rng = new SplittableRandom(202705L);

        long tLns = System.nanoTime();
        long lnsBuildMs = 0L;
        long lnsMipMs = 0L;
        int lnsExecuted = 0;
        int lnsImproved = 0;
        int noImproveStreak = 0;
        Set<String> triedSubsets = new HashSet<>();
        int totalRounds = rounds2v + rounds3v;
        for (int rnd = 1; rnd <= totalRounds; rnd++) {
            if (HsSprModel.remainingMs(deadlineNanos) <= HsSprModel.SAFE_FINALIZE_RESERVE_MS + 450L) {
                break;
            }
            ComputationCancellation.check();
            boolean use3var = rnd > rounds2v;
            if (rnd == rounds2v + 1) {
                noImproveStreak = 0;
            }
            boolean denseModHighs = !fastHintSolver && nOrd >= 70 && physSorted.size() <= 15_000;
            if (denseModHighs && !use3var && rnd > 28 && noImproveStreak >= 12) {
                rnd = rounds2v;
                continue;
            }
            if (!fastHintSolver && !smallSymmetric && use3var && (rnd - rounds2v) >= 8 && noImproveStreak >= 10) {
                break;
            }
            List<HsSprModel.SeqUse> curList = HsSprModel.sortedEntries(curHalfSeq);
            int n = curList.size();
            if (n <= 1) {
                break;
            }
            int kTarget = fastHintSolver
                    ? (nOrd <= 25 ? Math.min(n, 5) : Math.min(n, 6 + (rnd % 3)))
                    : (smallSymmetric
                            ? Math.min(n, 5)
                            : (denseModHighs
                                    ? (use3var ? Math.min(n, 6 + (rnd % 3)) : Math.min(n, 7 + (rnd % 3)))
                                    : (use3var ? Math.min(n, 5 + (rnd % 2)) : Math.min(n, (rnd % 3 == 0) ? 7 : (5 + (rnd % 2))))));
            List<Integer> selIndices = null;
            List<HsSprModel.SeqUse> subItems = null;
            if (fastHintSolver) {
                selIndices = HsSprMipNeighborhoodSolver.selectLnsSubset(curList, rnd, kTarget, use3var, true, rng);
                subItems = new ArrayList<>(selIndices.size());
                for (int idx : selIndices) subItems.add(curList.get(idx));
            } else {
                for (int attempt = 0; attempt < 4; attempt++) {
                    List<Integer> candIdx = HsSprMipNeighborhoodSolver.selectLnsSubset(curList, rnd + attempt, kTarget, use3var, false, rng);
                    List<HsSprModel.SeqUse> candItems = new ArrayList<>(candIdx.size());
                    for (int idx : candIdx) candItems.add(curList.get(idx));
                    String sig = HsSprModel.subsetSignature(use3var, candItems);
                    if (triedSubsets.add(sig)) {
                        selIndices = candIdx;
                        subItems = candItems;
                        break;
                    }
                }
            }
            if (selIndices == null) {
                noImproveStreak++;
                continue;
            }
            lnsExecuted++;

            int[] subDemand = new int[nOrd];
            int[] subDemByW = new int[m];
            int subCars = 0;
            Set<Integer> selSet = new HashSet<>(selIndices);
            for (HsSprModel.SeqUse su : subItems) {
                subCars += su.count();
                for (int t = 0; t < su.key().oids.length; t++) {
                    int oid = su.key().oids[t];
                    int q = su.key().counts[t] * su.count();
                    subDemand[oid] += q;
                    subDemByW[orderWIdx[oid]] += q;
                }
            }

            int maxLocalCols = fastHintSolver
                    ? (use3var ? 240 : 300)
                    : (smallSymmetric ? (use3var ? 200 : 240)
                            : (physSorted.size() > 15_000 ? (use3var ? 155 : 185)
                                    : (nOrd >= 70 ? (use3var ? 170 : 200) : (use3var ? 170 : 200))));
            long tBuild = System.nanoTime();
            List<HsSprModel.SeqKey> localCands = HsSprGreedyAndCandidates.buildLocalCandidates(
                    subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                    lnsPhysPool, archive, oddKeySet, problem.minWidthMm(), maxLocalCols);
            lnsBuildMs += (System.nanoTime() - tBuild) / 1_000_000L;

            Set<String> outsidePhys = new HashSet<>();
            for (int i = 0; i < n; i++) {
                if (!selSet.contains(i)) {
                    outsidePhys.add(curList.get(i).key().physSig);
                }
            }
            for (HsSprModel.SeqUse ou : curOddUses) {
                outsidePhys.add(ou.key().physSig);
            }

            long tMip = System.nanoTime();
            long subDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, 9_500L);
            Map<HsSprModel.SeqKey, Integer> newSub = null;
            try {
                newSub = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(
                        subDemand, subCars, localCands, outsidePhys, subItems,
                        use3var, use3var ? nodeLim3v : nodeLim2v, 8_500L,
                        subItems.size(), 30.0, 0.25, subSolver, subDl);
            } catch (RuntimeException ex) {
                ComputationCancellation.check();
                if (HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                    lnsMipMs += (System.nanoTime() - tMip) / 1_000_000L;
                    break;
                }
                throw ex;
            }
            lnsMipMs += (System.nanoTime() - tMip) / 1_000_000L;
            if (newSub == null || newSub.isEmpty()) {
                noImproveStreak++;
                if (HsSprModel.hasProfiler()) {
                    HsSprModel.emitProfile("4.LNS轮次明细", tMip, "rnd=" + rnd + ",3var=" + use3var + ",k=" + kTarget + ",cols=" + localCands.size() + ",status=FAIL");
                }
                continue;
            }
            archive.addAll(newSub.keySet());

            Map<HsSprModel.SeqKey, Integer> candHalf = new TreeMap<>();
            for (int i = 0; i < n; i++) {
                if (!selSet.contains(i)) {
                    candHalf.merge(curList.get(i).key(), curList.get(i).count(), Integer::sum);
                }
            }
            for (var e : newSub.entrySet()) {
                candHalf.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            HsSprModel.ScoreTuple candScore = HsSprModel.evaluateLifted(curOddUses, candHalf);
            boolean improved = candScore.compareTo(curScore) < 0;
            if (improved) {
                curHalfSeq = candHalf;
                curScore = candScore;
                lnsImproved++;
                noImproveStreak = 0;
            } else {
                noImproveStreak++;
            }
            if (HsSprModel.hasProfiler() && (improved || rnd <= 3 || rnd == rounds2v + 1 || rnd == totalRounds)) {
                HsSprModel.emitProfile("4.LNS轮次明细", tMip, "rnd=" + rnd + ",3var=" + use3var + ",k=" + kTarget + ",cols=" + localCands.size() + ",improved=" + improved + ",score=" + curScore);
            }
        }
        HsSprModel.emitProfile("4.LNS破坏修复总计", tLns, "rounds=" + lnsExecuted + "/" + totalRounds + ",buildMs=" + lnsBuildMs + ",mipMs=" + lnsMipMs + ",improved=" + lnsImproved + ",score=" + curScore);

        // 4.5 奇偶联合微邻域 LNS（允许奇数基打破 Step 3 静态锁定并融入大批量或消除冗余奇数组）
        long tOddLns = System.nanoTime();
        boolean alreadyCleanCompact = curScore.lt4Car() == 0 && curScore.oddCar() <= 2 && curScore.mixedGroups() == 0;
        int oddLnsRounds = fastHintSolver ? 0 : (smallSymmetric ? (alreadyCleanCompact ? 1 : 3) : 2);
        int oddLnsImproved = 0;
        for (int ornd = 1; ornd <= oddLnsRounds; ornd++) {
            if (HsSprModel.remainingMs(deadlineNanos) <= HsSprModel.SAFE_FINALIZE_RESERVE_MS + 650L) {
                break;
            }
            ComputationCancellation.check();
            Map<HsSprModel.SeqKey, Integer> curFull = HsSprModel.liftHalfSpace(curOddUses, curHalfSeq);
            if (curFull.size() <= 2) {
                break;
            }
            int kTarget = Math.min(curFull.size(), smallSymmetric ? 8 : 7);
            HsSprModel.OddLnsStepResult stepRes = HsSprMipNeighborhoodSolver.runOddInclusiveNeighborhood(
                    curFull, curScore, ornd, kTarget, smallSymmetric ? 210 : 160,
                    smallSymmetric ? 12 : 8, smallSymmetric ? 5_000L : 7_000L, orderWidths, orderWIdx, m, bitWords,
                    lnsPhysPool, archive, oddKeySet, problem.minWidthMm(),
                    subSolver, deadlineNanos, rng);
            if (stepRes.timedOut()) {
                break;
            }
            if (stepRes.improved()) {
                Map<HsSprModel.SeqKey, Integer> nextFull = stepRes.newFull();
                HsSprModel.splitFullToOddAndHalf(nextFull, curOddUses, curHalfSeq);
                for (HsSprModel.SeqUse ou : curOddUses) oddKeySet.add(ou.key());
                archive.addAll(nextFull.keySet());
                curScore = HsSprModel.evaluateLifted(curOddUses, curHalfSeq);
                oddLnsImproved++;
            }
        }
        HsSprModel.emitProfile("4b.奇偶联合LNS", tOddLns, "rounds=" + oddLnsRounds + ",improved=" + oddLnsImproved + ",score=" + curScore);

        // 5. 定向大邻域 / 全局 Polish（OR-Tools 与中小规模先走全局半空间 3-var Polish，若仍残余碎组/混排再补奇偶 Tail Polish；HiGHS 大规模聚焦碎组并紧致全局 Polish）
        long tPolish = System.nanoTime();
        boolean polishImproved = false;
        int polishPoolSize = 0;
        if (HsSprModel.remainingMs(deadlineNanos) > HsSprModel.SAFE_FINALIZE_RESERVE_MS + 900L) {
            if (fastHintSolver || smallSymmetric) {
                if (HsSprModel.remainingMs(deadlineNanos) > HsSprModel.SAFE_FINALIZE_RESERVE_MS + 1_500L) {
                    int[] curHalfDem = HsSprModel.computeHalfDemands(curHalfSeq, nOrd);
                    int curHalfCars = HsSprModel.sumValues(curHalfSeq);
                    List<HsSprModel.SeqKey> polishPool = HsSprGreedyAndCandidates.buildGlobalPolishPool(
                            curHalfSeq, oddKeySet, archive, curHalfDem, 300);
                    polishPoolSize = Math.max(polishPoolSize, polishPool.size());
                    Set<String> curPhys = new HashSet<>();
                    for (HsSprModel.SeqKey k : curHalfSeq.keySet()) curPhys.add(k.physSig);
                    for (HsSprModel.SeqUse ou : curOddUses) curPhys.add(ou.key().physSig);
                    long subDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, 12_000L);
                    try {
                        Map<HsSprModel.SeqKey, Integer> polished = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(
                                curHalfDem, curHalfCars, polishPool, curPhys, HsSprModel.sortedEntries(curHalfSeq),
                                true, 18, 12_000L, curHalfSeq.size(), 30.0, 0.25, subSolver, subDl);
                        if (polished != null && !polished.isEmpty()) {
                            HsSprModel.ScoreTuple ps = HsSprModel.evaluateLifted(curOddUses, polished);
                            if (ps.compareTo(curScore) < 0) {
                                curHalfSeq = polished;
                                curScore = ps;
                                archive.addAll(polished.keySet());
                                polishImproved = true;
                            }
                        }
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (!HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            throw ex;
                        }
                    }
                }
                if (!fastHintSolver && (curScore.lt4Car() > 0 || curScore.oddCar() > 2 || curScore.mixedGroups() > 0)) {
                    Map<HsSprModel.SeqKey, Integer> curFull = HsSprModel.liftHalfSpace(curOddUses, curHalfSeq);
                    if (curFull.size() <= 18 && HsSprModel.remainingMs(deadlineNanos) > HsSprModel.SAFE_FINALIZE_RESERVE_MS + 1_500L) {
                        HsSprModel.OddLnsStepResult polRes = HsSprMipNeighborhoodSolver.runSmallScaleTailOddPolish(
                                curFull, curScore, 260, 18, 2_200L,
                                orderWidths, orderWIdx, m, bitWords,
                                lnsPhysPool, archive, oddKeySet, problem.minWidthMm(),
                                subSolver, deadlineNanos);
                        polishPoolSize = Math.max(polishPoolSize, polRes.poolSize());
                        if (polRes.improved()) {
                            Map<HsSprModel.SeqKey, Integer> nextFull = polRes.newFull();
                            HsSprModel.splitFullToOddAndHalf(nextFull, curOddUses, curHalfSeq);
                            for (HsSprModel.SeqUse ou : curOddUses) oddKeySet.add(ou.key());
                            curScore = HsSprModel.evaluateLifted(curOddUses, curHalfSeq);
                            polishImproved = true;
                        }
                    }
                }
            } else {
                // 大规模 5b：2 轮均匀覆盖全图碎组簇的定向 3-var Polish（消减 <4车 碎组与混排组）
                for (int pr = 1; pr <= 2; pr++) {
                    if (HsSprModel.remainingMs(deadlineNanos) <= HsSprModel.SAFE_FINALIZE_RESERVE_MS + 900L) {
                        break;
                    }
                    List<HsSprModel.SeqUse> curList = HsSprModel.sortedEntries(curHalfSeq);
                    if (curList.size() <= 2) break;
                    boolean polish3var = true;
                    int kTarget = Math.min(curList.size(), 7);
                    List<Integer> selIndices = HsSprMipNeighborhoodSolver.selectPolishSubset(curList, pr * 2 - 1, 4, kTarget);
                    List<HsSprModel.SeqUse> subItems = new ArrayList<>(selIndices.size());
                    for (int idx : selIndices) subItems.add(curList.get(idx));
                    if (!triedSubsets.add("P|" + HsSprModel.subsetSignature(polish3var, subItems))) {
                        continue;
                    }
                    int[] subDemand = new int[nOrd];
                    int[] subDemByW = new int[m];
                    int subCars = 0;
                    Set<Integer> selSet = new HashSet<>(selIndices);
                    for (HsSprModel.SeqUse su : subItems) {
                        subCars += su.count();
                        for (int t = 0; t < su.key().oids.length; t++) {
                            int oid = su.key().oids[t];
                            int q = su.key().counts[t] * su.count();
                            subDemand[oid] += q;
                            subDemByW[orderWIdx[oid]] += q;
                        }
                    }
                    List<HsSprModel.SeqKey> localCands = HsSprGreedyAndCandidates.buildLocalCandidates(
                            subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                            lnsPhysPool, archive, oddKeySet, problem.minWidthMm(), 160);
                    polishPoolSize = Math.max(polishPoolSize, localCands.size());
                    Set<String> outsidePhys = new HashSet<>();
                    for (int i = 0; i < curList.size(); i++) {
                        if (!selSet.contains(i)) outsidePhys.add(curList.get(i).key().physSig);
                    }
                    for (HsSprModel.SeqUse ou : curOddUses) outsidePhys.add(ou.key().physSig);

                    long subDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, 8_500L);
                    Map<HsSprModel.SeqKey, Integer> newSub = null;
                    try {
                        newSub = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(
                                subDemand, subCars, localCands, outsidePhys, subItems,
                                polish3var, 8, 7_500L, subItems.size(), 30.0, 0.25, subSolver, subDl);
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            break;
                        }
                        throw ex;
                    }
                    if (newSub != null && !newSub.isEmpty()) {
                        archive.addAll(newSub.keySet());
                        Map<HsSprModel.SeqKey, Integer> candHalf = new TreeMap<>();
                        for (int i = 0; i < curList.size(); i++) {
                            if (!selSet.contains(i)) candHalf.merge(curList.get(i).key(), curList.get(i).count(), Integer::sum);
                        }
                        for (var e : newSub.entrySet()) candHalf.merge(e.getKey(), e.getValue(), Integer::sum);
                        HsSprModel.ScoreTuple cs = HsSprModel.evaluateLifted(curOddUses, candHalf);
                        if (cs.compareTo(curScore) < 0) {
                            curHalfSeq = candHalf;
                            curScore = cs;
                            polishImproved = true;
                        }
                    }
                }
                // 大规模 5c：纯紧致全局 3-var Polish（高分 archive 池无碎列噪音，nodeLimit=18 跨全图联合压组与 <4车）
                if (HsSprModel.remainingMs(deadlineNanos) > HsSprModel.SAFE_FINALIZE_RESERVE_MS + 3_200L) {
                    boolean ortoolsMode = subSolver.roundScale() < 0.99;
                    int[] curHalfDem = HsSprModel.computeHalfDemands(curHalfSeq, nOrd);
                    int curHalfCars = HsSprModel.sumValues(curHalfSeq);
                    List<HsSprModel.SeqUse> curListAll = HsSprModel.sortedEntries(curHalfSeq);
                    List<HsSprModel.SeqKey> polishPool = HsSprGreedyAndCandidates.buildGlobalPolishPool(
                            curHalfSeq, oddKeySet, archive, curHalfDem, ortoolsMode ? 240 : 175);
                    polishPoolSize = Math.max(polishPoolSize, polishPool.size());
                    Set<String> curPhys = new HashSet<>();
                    for (HsSprModel.SeqKey k : curHalfSeq.keySet()) curPhys.add(k.physSig);
                    for (HsSprModel.SeqUse ou : curOddUses) curPhys.add(ou.key().physSig);
                    long subDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, 9_500L);
                    try {
                        Map<HsSprModel.SeqKey, Integer> polished = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(
                                curHalfDem, curHalfCars, polishPool, curPhys, curListAll,
                                true, ortoolsMode ? 16 : 18, 8_500L, curHalfSeq.size(), 30.0, 0.25, subSolver, subDl);
                        if (polished != null && !polished.isEmpty()) {
                            HsSprModel.ScoreTuple ps = HsSprModel.evaluateLifted(curOddUses, polished);
                            if (ps.compareTo(curScore) < 0) {
                                curHalfSeq = polished;
                                curScore = ps;
                                archive.addAll(polished.keySet());
                                polishImproved = true;
                            }
                        }
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (!HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            throw ex;
                        }
                    }
                }
                // 大规模 5d：全局后遍扫剩余 <4车 碎组簇（3-var 收口，最多执行 4 个未重复簇，专消残余单双车组）
                int tailRan = 0;
                for (int pr2 = 1; pr2 <= 6 && tailRan < 4; pr2++) {
                    if (curScore.lt4Car() <= 0 || HsSprModel.remainingMs(deadlineNanos) <= HsSprModel.SAFE_FINALIZE_RESERVE_MS + 1_200L) {
                        break;
                    }
                    List<HsSprModel.SeqUse> curList = HsSprModel.sortedEntries(curHalfSeq);
                    if (curList.size() <= 4) break;
                    int kTarget = Math.min(curList.size(), 6);
                    List<Integer> selIndices = HsSprMipNeighborhoodSolver.selectPolishSubset(curList, pr2, 6, kTarget);
                    List<HsSprModel.SeqUse> subItems = new ArrayList<>(selIndices.size());
                    for (int idx : selIndices) subItems.add(curList.get(idx));
                    if (!triedSubsets.add("P|" + HsSprModel.subsetSignature(true, subItems))) {
                        continue;
                    }
                    tailRan++;
                    int[] subDemand = new int[nOrd];
                    int[] subDemByW = new int[m];
                    int subCars = 0;
                    Set<Integer> selSet = new HashSet<>(selIndices);
                    for (HsSprModel.SeqUse su : subItems) {
                        subCars += su.count();
                        for (int t = 0; t < su.key().oids.length; t++) {
                            int oid = su.key().oids[t];
                            int q = su.key().counts[t] * su.count();
                            subDemand[oid] += q;
                            subDemByW[orderWIdx[oid]] += q;
                        }
                    }
                    List<HsSprModel.SeqKey> localCands = HsSprGreedyAndCandidates.buildLocalCandidates(
                            subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                            lnsPhysPool, archive, oddKeySet, problem.minWidthMm(), 155);
                    polishPoolSize = Math.max(polishPoolSize, localCands.size());
                    Set<String> outsidePhys = new HashSet<>();
                    for (int i = 0; i < curList.size(); i++) {
                        if (!selSet.contains(i)) outsidePhys.add(curList.get(i).key().physSig);
                    }
                    for (HsSprModel.SeqUse ou : curOddUses) outsidePhys.add(ou.key().physSig);
                    long subDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, 7_500L);
                    try {
                        Map<HsSprModel.SeqKey, Integer> newSub = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(
                                subDemand, subCars, localCands, outsidePhys, subItems,
                                true, 10, 6_500L, subItems.size(), 30.0, 0.25, subSolver, subDl);
                        if (newSub != null && !newSub.isEmpty()) {
                            archive.addAll(newSub.keySet());
                            Map<HsSprModel.SeqKey, Integer> candHalf = new TreeMap<>();
                            for (int i = 0; i < curList.size(); i++) {
                                if (!selSet.contains(i)) candHalf.merge(curList.get(i).key(), curList.get(i).count(), Integer::sum);
                            }
                            for (var e : newSub.entrySet()) candHalf.merge(e.getKey(), e.getValue(), Integer::sum);
                            HsSprModel.ScoreTuple cs = HsSprModel.evaluateLifted(curOddUses, candHalf);
                            if (cs.compareTo(curScore) < 0) {
                                curHalfSeq = candHalf;
                                curScore = cs;
                                polishImproved = true;
                            }
                        }
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            break;
                        }
                        throw ex;
                    }
                }
            }
            HsSprModel.emitProfile("5.全局Polish", tPolish, "pool=" + polishPoolSize + ",improved=" + polishImproved + ",score=" + curScore);
        } else {
            HsSprModel.emitProfile("5.全局Polish", tPolish, "skipped=deadline");
        }

        // 6. 抬升、验证并按物理刀型聚类输出显式 SequenceBlocks
        long tLift = System.nanoTime();
        Map<HsSprModel.SeqKey, Integer> lifted = HsSprModel.liftHalfSpace(curOddUses, curHalfSeq);
        GroupOutcome outcome = assembleGroupOutcome(
                problem, lengthMm, surfaceTreatment, groupOrders,
                orderDemands, zLb, ep.patternCount(), lifted);
        HsSprModel.emitProfile("6.抬升与组装", tLift, "finalScore=" + curScore + ",feasible=" + outcome.feasible());
        HsSprModel.emitProfile("0.工艺组总计", tGroupStart, "lengthMm=" + lengthMm + ",nOrd=" + nOrd + ",zLb=" + zLb);
        return outcome;
    }

    static List<SlittingResult.Pattern> sequenceSoftFloorSeed(
            SlittingProblem p, List<SlittingProblem.Order> orders, HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] repetitions, HsSprSubSolver solver, long deadline) {
        int[] widths = orders.stream().mapToInt(SlittingProblem.Order::widthMm).toArray();
        int[] demands = orders.stream().mapToInt(SlittingProblem.Order::quantity).toArray();
        int[] indices = Arrays.stream(widths).map(w -> Arrays.binarySearch(ep.widths(), w)).toArray();
        var phys = HsSprModel.buildPhysPats(ep);
        var selected = new LinkedHashMap<HsSprModel.PhysPat, Integer>();
        for (int j = 0; j < repetitions.length; j++) {
            if (repetitions[j] > 0) selected.put(phys.get(j), repetitions[j]);
        }
        int cars = Arrays.stream(repetitions).sum(), m = ep.widthCount();
        var full = HsSprGreedyAndCandidates.greedyAssignPhys(orders.size(), widths, demands, indices, demands, m, selected);
        try {
            full = polishSoftFloorSeed(p, widths, indices, m, phys, full, solver, deadline);
        } catch (com.example.cutdemotwo.algorithm.api.ComputationTimeout timeout) {
            ComputationCancellation.check();
            // The exact physical seed remains publishable when optional sequence polishing times out.
        }
        var first = orders.get(0);
        var result = assembleGroupOutcome(p, first.lengthMm(), first.surfaceTreatment(), orders,
                demands, cars, ep.patternCount(), full);
        if (!result.feasible()) throw new IllegalStateException(result.fallbackReason());
        return result.patterns();
    }

    private static Map<HsSprModel.SeqKey, Integer> polishSoftFloorSeed(
            SlittingProblem p, int[] widths, int[] indices, int m, List<HsSprModel.PhysPat> phys,
            Map<HsSprModel.SeqKey, Integer> full, HsSprSubSolver solver, long deadline) {
        List<HsSprModel.SeqUse> odd = new ArrayList<>();
        Map<HsSprModel.SeqKey, Integer> half = new TreeMap<>();
        HsSprModel.splitFullToOddAndHalf(full, odd, half);
        if (!half.isEmpty() && HsSprModel.remainingMs(deadline) > HsSprModel.SAFE_FINALIZE_RESERVE_MS) {
            int[] halfDem = HsSprModel.computeHalfDemands(half, widths.length);
            int[] halfWidths = new int[m];
            for (int i = 0; i < indices.length; i++) halfWidths[indices[i]] += halfDem[i];
            var warm = HsSprModel.sortedEntries(half);
            var candidates = HsSprGreedyAndCandidates.buildLocalCandidates(warm, halfDem, halfWidths, widths, indices, m, (m + 63) / 64,
                    phys, full.keySet(), Set.of(), p.minWidthMm(), 200);
            var polished = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(halfDem, HsSprModel.sumValues(half), candidates, Set.of(), warm,
                    true, 14, 1500L, half.size(), 30, 0.25, solver, deadline,
                    new HsSprModel.TailLimit(p.minWidthMm(), HsSprModel.tailUsage(half, p.minWidthMm())));
            if (polished != null) full = betterSoftSequence(full, HsSprModel.liftHalfSpace(odd, polished), p.minWidthMm());
        }
        if (full.size() > 1 && HsSprModel.remainingMs(deadline) > HsSprModel.SAFE_FINALIZE_RESERVE_MS) {
            // Release a deterministic neighborhood; all orders and tail rolls outside it remain fixed.
            var local = new TreeMap<HsSprModel.SeqKey, Integer>();
            for (var item : HsSprModel.sortedEntries(full).stream().limit(12).toList()) local.put(item.key(), item.count());
            int[] localDem = HsSprModel.computeHalfDemands(local, widths.length);
            int[] localWidths = new int[m];
            for (int i = 0; i < indices.length; i++) localWidths[indices[i]] += localDem[i];
            var warm = HsSprModel.sortedEntries(local);
            var candidates = HsSprGreedyAndCandidates.buildLocalCandidates(warm, localDem, localWidths, widths, indices, m, (m + 63) / 64,
                    phys, full.keySet(), Set.of(), p.minWidthMm(), 160);
            var score = HsSprModel.evaluateFullMap(local);
            var repair = HsSprMipNeighborhoodSolver.solveUnifiedOddMip(localDem, HsSprModel.sumValues(local), candidates, Set.of(), warm,
                    local.size(), score.oddCar(), score.oneCar(), 12, 1500L, 0.25, solver, deadline,
                    new HsSprModel.TailLimit(p.minWidthMm(), HsSprModel.tailUsage(local, p.minWidthMm())));
            if (repair != null) {
                var rebuilt = new TreeMap<>(full);
                local.keySet().forEach(rebuilt::remove);
                repair.forEach((key, count) -> rebuilt.merge(key, count, Math::addExact));
                full = betterSoftSequence(full, rebuilt, p.minWidthMm());
            }
        }
        return full;
    }

    private static Map<HsSprModel.SeqKey, Integer> betterSoftSequence(Map<HsSprModel.SeqKey, Integer> incumbent,
                                                                      Map<HsSprModel.SeqKey, Integer> candidate, int mainMin) {
        int tail = Integer.compare(HsSprModel.tailUsage(candidate, mainMin), HsSprModel.tailUsage(incumbent, mainMin));
        return tail < 0 || (tail == 0 && HsSprModel.evaluateFullMap(candidate).compareTo(HsSprModel.evaluateFullMap(incumbent)) < 0)
                ? candidate : incumbent;
    }

    private static int[] resolveDeterministicRounds(int numOrders, int physCount, int timeLimitSeconds, double roundScale) {
        double timeScale = timeLimitSeconds >= 45 ? 1.0 : Math.max(0.25, timeLimitSeconds / 50.0);
        double combinedScale = timeScale * Math.max(0.3, Math.min(1.0, roundScale));
        boolean fastHintSolver = roundScale < 0.99;
        if (numOrders <= 15) {
            int r2 = Math.max(4, (int) Math.round(10 * combinedScale));
            int r3 = Math.max(3, (int) Math.round(6 * combinedScale));
            return new int[]{r2, r3, 15, 12};
        }
        if (numOrders <= 20 || (fastHintSolver && numOrders <= 25)) {
            int r2 = Math.max(5, (int) Math.round(14 * combinedScale));
            int r3 = Math.max(4, (int) Math.round(10 * combinedScale));
            return new int[]{r2, r3, 18, 14};
        }
        if (!fastHintSolver && numOrders <= 28) {
            int r2 = Math.max(5, (int) Math.round(16 * combinedScale));
            int r3 = Math.max(4, (int) Math.round(8 * combinedScale));
            return new int[]{r2, r3, 16, 14};
        }
        if (fastHintSolver) {
            int r2 = Math.max(5, (int) Math.round(26 * combinedScale));
            int r3 = Math.max(3, (int) Math.round(16 * combinedScale));
            return new int[]{r2, r3, 16, 14};
        }
        if (!fastHintSolver && numOrders >= 70 && physCount <= 15_000) {
            int r2 = Math.max(5, (int) Math.round(42 * combinedScale));
            int r3 = Math.max(3, (int) Math.round(12 * combinedScale));
            return new int[]{r2, r3, 12, 10};
        }
        if (!fastHintSolver && numOrders >= 70) {
            int r2 = Math.max(5, (int) Math.round(28 * combinedScale));
            int r3 = Math.max(3, (int) Math.round(18 * combinedScale));
            return new int[]{r2, r3, 10, 10};
        }
        int r2 = Math.max(5, (int) Math.round(20 * combinedScale));
        int r3 = Math.max(3, (int) Math.round(14 * combinedScale));
        return new int[]{r2, r3, 10, 7};
    }

    private static GroupOutcome assembleGroupOutcome(
            SlittingProblem problem,
            long lengthMm,
            String surfaceTreatment,
            List<SlittingProblem.Order> groupOrders,
            int[] orderDemands,
            int zLb,
            int enumeratedCount,
            Map<HsSprModel.SeqKey, Integer> lifted
    ) {
        // 校验逐单完全 0 缺口 0 超产且总车数 == zLb
        int[] produced = new int[groupOrders.size()];
        int totalCars = 0;
        for (var e : lifted.entrySet()) {
            int cars = e.getValue();
            if (cars <= 0) continue;
            totalCars += cars;
            HsSprModel.SeqKey sk = e.getKey();
            for (int t = 0; t < sk.oids.length; t++) {
                produced[sk.oids[t]] += sk.counts[t] * cars;
            }
        }
        if (totalCars != zLb) {
            return GroupOutcome.fallback("HS-SPR 抬升总车数偏离 Z_LB", enumeratedCount);
        }
        for (int i = 0; i < groupOrders.size(); i++) {
            if (produced[i] != orderDemands[i]) {
                return GroupOutcome.fallback("HS-SPR 抬升产出未精确闭合", enumeratedCount);
            }
        }

        // 按物理刀型聚类，保持各刀型内的序号块按车数降序排列
        record PhysGroupAcc(
                int rollWidth,
                int pieceWidth,
                List<SlittingResult.Station> stations,
                int[] totalReps,
                LinkedHashMap<String, Integer> allocs,
                List<SlittingResult.SequenceBlock> blocks
        ) {}
        LinkedHashMap<String, PhysGroupAcc> byPhys = new LinkedHashMap<>();
        List<Map.Entry<HsSprModel.SeqKey, Integer>> sortedSeqs = new ArrayList<>(lifted.entrySet());
        sortedSeqs.sort((a, b) -> {
            int c = Integer.compare(b.getValue(), a.getValue());
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });

        for (var entry : sortedSeqs) {
            HsSprModel.SeqKey sk = entry.getKey();
            int cars = entry.getValue();
            if (cars <= 0) continue;

            PhysGroupAcc acc = byPhys.computeIfAbsent(sk.physSig, sig -> {
                TreeMap<Integer, Integer> physWMap = new TreeMap<>();
                for (int t = 0; t < sk.oids.length; t++) {
                    physWMap.merge(sk.widths[t], sk.counts[t], Integer::sum);
                }
                List<SlittingResult.Station> stList = new ArrayList<>(physWMap.size());
                for (var we : physWMap.entrySet()) {
                    stList.add(new SlittingResult.Station(we.getKey(), we.getValue()));
                }
                return new PhysGroupAcc(sk.rollWidth, sk.totalWidth, stList, new int[]{0}, new LinkedHashMap<>(), new ArrayList<>());
            });
            acc.totalReps()[0] += cars;

            List<SlittingResult.Allocation> perRoll = new ArrayList<>(sk.oids.length);
            for (int t = 0; t < sk.oids.length; t++) {
                String oid = groupOrders.get(sk.oids[t]).id();
                int c = sk.counts[t];
                perRoll.add(new SlittingResult.Allocation(oid, c));
                acc.allocs().merge(oid, c * cars, Math::addExact);
            }
            acc.blocks().add(new SlittingResult.SequenceBlock(cars, perRoll));
        }

        List<SlittingResult.Pattern> patterns = new ArrayList<>(byPhys.size());
        for (PhysGroupAcc acc : byPhys.values()) {
            List<SlittingResult.Allocation> allocList = acc.allocs().entrySet().stream()
                    .map(e -> new SlittingResult.Allocation(e.getKey(), e.getValue()))
                    .toList();
            patterns.add(new SlittingResult.Pattern(
                    "PAT-" + (patterns.size() + 1),
                    acc.rollWidth(),
                    acc.pieceWidth(),
                    lengthMm,
                    surfaceTreatment,
                    acc.totalReps()[0],
                    acc.stations(),
                    allocList,
                    null,
                    acc.blocks()
            ));
        }

        Map<String, Integer> producedByOrderId = new LinkedHashMap<>();
        for (int i = 0; i < groupOrders.size(); i++) {
            producedByOrderId.put(groupOrders.get(i).id(), produced[i]);
        }
        return new GroupOutcome(
                true, patterns, producedByOrderId, totalCars, zLb, true, enumeratedCount, "HS_SPR_V4", null);
    }
}
