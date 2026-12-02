package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 奇数基筛选、半空间物理子池 PK 与初始候选方案构建（Layer 2B）。
 */
final class HsSprBaseScreener {
    private HsSprBaseScreener() {}

    static HsSprModel.InitCandidate screenCandidateBases(
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            int[] origDemByW,
            List<HsSprModel.PhysPat> physPool,
            int zLb,
            int maxWidthMm,
            int timeLimitSeconds,
            boolean allowZeroOddBase,
            List<List<HsSprModel.SeqKey>> oddBases,
            int evalBasesLimit,
            boolean smallSymmetric,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<HsSprModel.InitCandidate> candidates = new ArrayList<>();
        if (allowZeroOddBase) {
            HsSprModel.InitCandidate zeroCand = buildSingleBaseCandidate(
                    List.of(), nOrd, orderWidths, orderDemands, orderWIdx, widths,
                    physPool, zLb, maxWidthMm, timeLimitSeconds, 0, true, subSolver, deadlineNanos);
            if (zeroCand != null) {
                candidates.add(zeroCand);
            }
        }

        int[] minTakeReqs = new int[]{3, 1};
        for (int minTakeReq : minTakeReqs) {
            if (!candidates.isEmpty()) break;
            int[] prefSchedule = (smallSymmetric && nOrd > 20)
                    ? (minTakeReq >= 3 ? new int[]{7, 5, 3} : new int[]{9, 7, 5, 3, 1})
                    : (minTakeReq >= 3 ? new int[]{5, 3, 7} : new int[]{5, 3, 7, 1});
            for (List<HsSprModel.SeqKey> base : oddBases) {
                long remBudget = HsSprModel.remainingMs(deadlineNanos);
                if (candidates.size() >= evalBasesLimit) break;
                if (remBudget < (candidates.isEmpty() ? 1_500L : 4_000L)) break;

                List<HsSprModel.SeqKey> baseOrdered = new ArrayList<>(base);
                baseOrdered.sort((a, b) -> {
                    int ca = a.cap(orderDemands, zLb);
                    int cb = b.cap(orderDemands, zLb);
                    int r = Integer.compare(ca, cb);
                    return r != 0 ? r : a.compareTo(b);
                });
                for (int pref : prefSchedule) {
                    int[] rem = orderDemands.clone();
                    List<HsSprModel.SeqUse> oddUses = new ArrayList<>(baseOrdered.size());
                    int totOddCars = 0;
                    boolean ok = true;
                    for (HsSprModel.SeqKey sk : baseOrdered) {
                        int cap = sk.cap(rem, zLb);
                        if (cap < minTakeReq) { ok = false; break; }
                        int take = Math.min(pref, cap);
                        if ((take & 1) == 0) take--;
                        if (take < minTakeReq) { ok = false; break; }
                        oddUses.add(new HsSprModel.SeqUse(sk, take));
                        totOddCars += take;
                        for (int t = 0; t < sk.oids.length; t++) {
                            rem[sk.oids[t]] -= sk.counts[t] * take;
                        }
                    }
                    if (!ok || ((zLb - totOddCars) & 1) != 0) continue;
                    boolean remValid = true;
                    for (int v : rem) {
                        if (v < 0 || (v & 1) != 0) { remValid = false; break; }
                    }
                    if (!remValid) continue;

                    long subDl = candidates.isEmpty()
                            ? deadlineNanos
                            : HsSprModel.subDeadline(deadlineNanos, 2_000L, 10_000L);
                    HsSprModel.InitCandidate cand = null;
                    try {
                        cand = buildSingleBaseCandidate(
                                oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                                physPool, zLb, maxWidthMm, timeLimitSeconds, totOddCars, candidates.isEmpty(), subSolver, subDl);
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (!candidates.isEmpty() && HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, 1_800L)) {
                            break;
                        }
                        throw ex;
                    }
                    if (cand != null) {
                        candidates.add(cand);
                        break;
                    }
                }
            }
        }
        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator.comparing(HsSprModel.InitCandidate::rankScore));
        return candidates.get(0);
    }

    private static HsSprModel.InitCandidate buildSingleBaseCandidate(
            List<HsSprModel.SeqUse> oddUses,
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            List<HsSprModel.PhysPat> physSorted,
            int zLb,
            int maxWidthMm,
            int timeLimitSeconds,
            int totOddCars,
            boolean tryCompactLe4Seed,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int halfCars = (zLb - totOddCars) / 2;
        if (halfCars <= 0) return null;

        int[] halfDemands = new int[nOrd];
        System.arraycopy(orderDemands, 0, halfDemands, 0, nOrd);
        for (HsSprModel.SeqUse ou : oddUses) {
            for (int t = 0; t < ou.key().oids.length; t++) {
                halfDemands[ou.key().oids[t]] -= ou.key().counts[t] * ou.count();
            }
        }
        for (int i = 0; i < nOrd; i++) {
            if (halfDemands[i] < 0 || (halfDemands[i] & 1) != 0) return null;
            halfDemands[i] /= 2;
        }

        int m = widths.length;
        int[] halfDemByW = new int[m];
        long totalHalfWidthArea = 0L;
        for (int i = 0; i < nOrd; i++) {
            halfDemByW[orderWIdx[i]] += halfDemands[i];
            totalHalfWidthArea += (long) orderWidths[i] * halfDemands[i];
        }
        long areaLb = (totalHalfWidthArea + maxWidthMm - 1L) / maxWidthMm;
        if (areaLb > halfCars) return null;

        List<HsSprModel.PhysPat> halfPhys = new ArrayList<>();
        for (HsSprModel.PhysPat p : physSorted) {
            boolean fits = true;
            for (int k = 0; k < p.wIdx().length; k++) {
                if (halfDemByW[p.wIdx()[k]] < p.cnts()[k]) { fits = false; break; }
            }
            if (fits) halfPhys.add(p);
        }
        if (halfPhys.isEmpty()) return null;

        HsSprModel.InitCandidate fullCand = solveCandidateForHalfPhys(
                oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                halfDemands, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm, timeLimitSeconds,
                halfPhys, false, subSolver, deadlineNanos);
        if (fullCand == null) {
            return null;
        }
        boolean skipLe4OnLargeFastHint = subSolver.roundScale() < 0.99 && nOrd > 28;
        boolean skipLe4OnHugeHighs = subSolver.roundScale() >= 0.99 && halfPhys.size() > 15_000;
        if (!tryCompactLe4Seed || skipLe4OnLargeFastHint || skipLe4OnHugeHighs
                || HsSprModel.remainingMs(deadlineNanos) <= HsSprModel.SAFE_FINALIZE_RESERVE_MS + 5_000L) {
            return fullCand;
        }

        List<HsSprModel.PhysPat> halfPhysLe4 = new ArrayList<>(halfPhys.size());
        for (HsSprModel.PhysPat p : halfPhys) {
            if (p.wIdx().length <= 4) {
                halfPhysLe4.add(p);
            }
        }
        if (halfPhysLe4.isEmpty() || halfPhysLe4.size() == halfPhys.size()) {
            return fullCand;
        }
        // HiGHS 中等规模（nOrd > 28）下仅当 le4 子池覆盖率 >= 85%（与后续 lnsPhysPool 切换门槛一致）时才执行 le4 分池 PK，避免低覆盖池空耗 10s
        if (subSolver.roundScale() >= 0.99 && nOrd > 28
                && halfPhysLe4.size() * 100L < halfPhys.size() * 85L) {
            return fullCand;
        }

        long tPkStart = System.nanoTime();
        long le4Dl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 1_500L, 12_000L);
        HsSprModel.InitCandidate le4Cand = null;
        try {
            le4Cand = solveCandidateForHalfPhys(
                    oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                    halfDemands, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm, timeLimitSeconds,
                    halfPhysLe4, true, subSolver, le4Dl);
        } catch (RuntimeException ex) {
            ComputationCancellation.check();
            if (!HsSprModel.isTimeoutOrBudgetExhausted(ex, le4Dl, 0L)
                    && !HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                throw ex;
            }
        }
        if (le4Cand == null) {
            HsSprModel.emitProfile("3d.简洁子池融合PK", tPkStart, "le4=infeasible_or_timeout,winner=full");
            return fullCand;
        }

        boolean pickLe4;
        if (subSolver.roundScale() >= 0.99 && nOrd > 28) {
            HsSprModel.ScoreTuple fs = fullCand.rankScore();
            HsSprModel.ScoreTuple ls = le4Cand.rankScore();
            long fRank = (long) fs.oneCar() * 100_000L
                    + (long) (fs.physCount() * 2 + fs.seqGroups()) * 1_000L
                    + (long) fs.lt4Car() * 10L
                    + fs.mixedGroups();
            long lRank = (long) ls.oneCar() * 100_000L
                    + (long) (ls.physCount() * 2 + ls.seqGroups()) * 1_000L
                    + (long) ls.lt4Car() * 10L
                    + ls.mixedGroups();
            pickLe4 = lRank < fRank || (lRank == fRank && ls.compareTo(fs) <= 0);
        } else {
            pickLe4 = le4Cand.rankScore().compareTo(fullCand.rankScore()) <= 0;
        }
        HsSprModel.InitCandidate winner = pickLe4 ? le4Cand : fullCand;
        HsSprModel.emitProfile("3d.简洁子池分池PK", tPkStart,
                "fullScore=" + fullCand.rankScore() + ",le4Score=" + le4Cand.rankScore()
                        + ",winner=" + (pickLe4 ? "le4" : "full") + ",cands=" + winner.archive().size());
        return winner;
    }

    private static HsSprModel.InitCandidate solveCandidateForHalfPhys(
            List<HsSprModel.SeqUse> oddUses,
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            int[] halfDemands,
            int[] halfDemByW,
            int halfCars,
            long totalHalfWidthArea,
            int maxWidthMm,
            int timeLimitSeconds,
            List<HsSprModel.PhysPat> halfPhys,
            boolean useLe4Pool,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int m = widths.length;
        boolean fastHintSolver = subSolver.roundScale() < 0.99;
        boolean smallTightHighs = !fastHintSolver && nOrd >= 10 && nOrd <= 20 && halfPhys.size() <= 500;
        boolean moderateHighs = !fastHintSolver && nOrd > 28 && halfPhys.size() <= 15_000;
        boolean massiveHighs = !fastHintSolver && nOrd > 28 && halfPhys.size() > 15_000;
        long tCandStart = System.nanoTime();
        Set<String> oddPhysSigs = new HashSet<>();
        for (HsSprModel.SeqUse ou : oddUses) oddPhysSigs.add(ou.key().physSig);
        Map<HsSprModel.PhysPat, Integer> physSeedSol;
        Map<HsSprModel.SeqKey, Integer> halfGreedy;
        Set<HsSprModel.SeqKey> altGreedyKeys = new TreeSet<>();
        long tInitGen;
        if (fastHintSolver || (nOrd <= 28 && !smallTightHighs)) {
            physSeedSol = HsSprHalfSpaceSeedSolver.solveHalfSpacePhysSeed(halfPhys, halfDemByW, halfCars, m, subSolver, deadlineNanos);
            if (physSeedSol == null || physSeedSol.isEmpty()) return null;
            tInitGen = System.nanoTime();
            halfGreedy = HsSprGreedyAndCandidates.greedyAssignPhys(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);
        } else if (moderateHighs || smallTightHighs) {
            // 中等宽幅区间（ma <= 32, |P| <= 15,000）：多起点紧致池 + set-cover 紧 MIP（实测 53 单 21/24、86 单 phys=21、T29-50=25）
            physSeedSol = HsSprHalfSpaceSeedSolver.solveHalfSpacePhysSeedTightHighs(
                    halfPhys, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm,
                    m, timeLimitSeconds, subSolver, deadlineNanos);
            if (physSeedSol == null || physSeedSol.isEmpty()) return null;
            tInitGen = System.nanoTime();
            Map<HsSprModel.SeqKey, Integer> gAligned = HsSprGreedyAndCandidates.greedyAssignPhysAligned(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);
            if (nOrd >= 70) {
                Map<HsSprModel.SeqKey, Integer> gOrig = HsSprGreedyAndCandidates.greedyAssignPhys(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);
                HsSprModel.ScoreTuple sAligned = HsSprModel.evaluateLifted(oddUses, gAligned);
                HsSprModel.ScoreTuple sOrig = HsSprModel.evaluateLifted(oddUses, gOrig);
                halfGreedy = sOrig.compareTo(sAligned) < 0 ? gOrig : gAligned;
                altGreedyKeys.addAll(gOrig.keySet());
                altGreedyKeys.addAll(gAligned.keySet());
            } else {
                halfGreedy = gAligned;
            }
        } else {
            // 小规模（nOrd <= 28）或高维大空间（|P| > 15,000）：轻量化单/双物理种子（100% 确定性，110 单 38/63、T29-85(d5) 29 组）
            List<Map<HsSprModel.PhysPat, Integer>> physSeeds = HsSprHalfSpaceLeanHighs.solveHalfSpacePhysSeedsLeanHighs(
                    halfPhys, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm,
                    m, nOrd, timeLimitSeconds, oddPhysSigs, subSolver, deadlineNanos);
            if (physSeeds.isEmpty()) return null;
            tInitGen = System.nanoTime();
            physSeedSol = null;
            halfGreedy = null;
            long bestSeedRank = Long.MAX_VALUE;
            HsSprModel.ScoreTuple bestSeedScore = null;
            for (Map<HsSprModel.PhysPat, Integer> seed : physSeeds) {
                Map<HsSprModel.SeqKey, Integer> gOrig = HsSprGreedyAndCandidates.greedyAssignPhys(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, seed);
                Map<HsSprModel.SeqKey, Integer> gAligned = HsSprGreedyAndCandidates.greedyAssignPhysAligned(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, seed);
                HsSprModel.ScoreTuple sOrig = HsSprModel.evaluateLifted(oddUses, gOrig);
                HsSprModel.ScoreTuple sAligned = HsSprModel.evaluateLifted(oddUses, gAligned);
                Map<HsSprModel.SeqKey, Integer> gBest = sAligned.compareTo(sOrig) < 0 ? gAligned : gOrig;
                HsSprModel.ScoreTuple sBest = sAligned.compareTo(sOrig) < 0 ? sAligned : sOrig;
                long rank = (long) sBest.oneCar() * 100_000L
                        + (long) (sBest.physCount() * 2 + sBest.seqGroups()) * 1_000L
                        + (long) sBest.lt4Car() * 10L
                        + sBest.mixedGroups();
                if (physSeedSol == null || rank < bestSeedRank
                        || (rank == bestSeedRank && sBest.compareTo(bestSeedScore) < 0)) {
                    physSeedSol = seed;
                    halfGreedy = gBest;
                    bestSeedRank = rank;
                    bestSeedScore = sBest;
                    altGreedyKeys.clear();
                    altGreedyKeys.addAll(gOrig.keySet());
                    altGreedyKeys.addAll(gAligned.keySet());
                }
            }
        }

        Set<HsSprModel.SeqKey> cands = new TreeSet<>(halfGreedy.keySet());
        cands.addAll(altGreedyKeys);
        Set<HsSprModel.SeqKey> mixedArchiveExtras = new TreeSet<>();
        for (HsSprModel.SeqUse ou : oddUses) {
            if (ou.key().cap(halfDemands, halfCars) >= 1) cands.add(ou.key());
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] hByW = new List[m];
        for (int i = 0; i < m; i++) hByW[i] = new ArrayList<>();
        for (int i = 0; i < nOrd; i++) {
            if (halfDemands[i] > 0) hByW[orderWIdx[i]].add(i);
        }
        for (HsSprModel.PhysPat pat : physSeedSol.keySet()) {
            List<List<Integer>> perW = new ArrayList<>(pat.wIdx().length);
            boolean pok = true;
            for (int k = 0; k < pat.wIdx().length; k++) {
                int wi = pat.wIdx()[k], c = pat.cnts()[k];
                List<Integer> fs = new ArrayList<>();
                for (int oid : hByW[wi]) {
                    if (halfDemands[oid] >= c) fs.add(oid);
                }
                if (fs.isEmpty()) { pok = false; break; }
                fs.sort((a, b) -> {
                    int r = Integer.compare((halfDemands[b] % c == 0) ? 1 : 0, (halfDemands[a] % c == 0) ? 1 : 0);
                    if (r != 0) return r;
                    r = Integer.compare(halfDemands[b] / c, halfDemands[a] / c);
                    return r != 0 ? r : Integer.compare(a, b);
                });
                perW.add(fs.subList(0, Math.min(4, fs.size())));
            }
            if (pok) {
                List<HsSprModel.SeqKey> generated = new ArrayList<>();
                HsSprModel.enumerateSeqCombos(pat, perW, 0, new HashMap<>(), generated, orderWidths, orderWIdx, 100);
                generated.sort((a, b) -> {
                    int r = Integer.compare(b.cap(halfDemands, halfCars), a.cap(halfDemands, halfCars));
                    return r != 0 ? r : a.compareTo(b);
                });
                for (int i = 0; i < Math.min(25, generated.size()); i++) {
                    cands.add(generated.get(i));
                }
            }
            if (!fastHintSolver && nOrd > 28) {
                boolean pureInitOnly = !moderateHighs || nOrd >= 70;
                HsSprGreedyAndCandidates.addBatchAlignedInitCands(pat, hByW, halfDemands, halfCars, orderWidths, orderWIdx,
                        cands, pureInitOnly ? mixedArchiveExtras : cands);
            }
        }

        int initMaxCols = fastHintSolver
                ? 340
                : (moderateHighs ? (nOrd >= 70 ? 190 : 320) : (massiveHighs ? 230 : 260));
        List<HsSprModel.SeqKey> candList = (fastHintSolver || nOrd <= 28)
                ? HsSprGreedyAndCandidates.trimInitCands(cands, halfGreedy.keySet(), oddUses, halfDemands, halfCars, initMaxCols)
                : HsSprGreedyAndCandidates.trimInitCandsHighs(cands, halfGreedy.keySet(), oddUses, halfDemands, halfCars, initMaxCols);
        long initSubDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, moderateHighs ? 12_500L : 8_500L);
        int initNodeLim = (fastHintSolver || nOrd <= 28)
                ? 10
                : (timeLimitSeconds <= 15 ? 6 : (moderateHighs ? (nOrd >= 70 ? 10 : 16) : 6));
        Map<HsSprModel.SeqKey, Integer> half2Var = null;
        try {
            half2Var = HsSprMipNeighborhoodSolver.solveHalfSpaceMip(
                    halfDemands, halfCars, candList, Set.of(), HsSprModel.sortedEntries(halfGreedy),
                    false, initNodeLim,
                    moderateHighs ? 12_000L : (fastHintSolver ? 8_000L : 6_500L), halfGreedy.size(), 30.0, 0.0, subSolver, initSubDl);
        } catch (RuntimeException ex) {
            ComputationCancellation.check();
            if (!HsSprModel.isTimeoutOrBudgetExhausted(ex, initSubDl, 0L)
                    && !HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                throw ex;
            }
        }
        Map<HsSprModel.SeqKey, Integer> chosenHalf = (half2Var != null && !half2Var.isEmpty() && half2Var.size() <= halfGreedy.size())
                ? half2Var : halfGreedy;
        cands.addAll(mixedArchiveExtras);

        HsSprModel.ScoreTuple score = HsSprModel.evaluateLifted(oddUses, chosenHalf);
        HsSprModel.emitProfile("3c.初始候选生成", tInitGen, "greedyGrp=" + halfGreedy.size() + ",cands=" + candList.size()
                + ",mipGrp=" + (half2Var == null ? -1 : half2Var.size()) + ",score=" + score + ",candTotalMs=" + ((System.nanoTime() - tCandStart) / 1_000_000L));
        return new HsSprModel.InitCandidate(score, oddUses, halfDemands, halfCars, chosenHalf, cands, useLe4Pool);
    }
}
