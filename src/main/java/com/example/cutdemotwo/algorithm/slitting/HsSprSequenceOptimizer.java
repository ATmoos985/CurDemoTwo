package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;

import java.util.*;
import java.util.concurrent.TimeUnit;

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
    private static final double EPS = 1e-7;
    private static final int GF2_NODE_LIMIT = 300;
    private static final int PHYS_SEED_POOL_CAP = 800;
    private static final long SAFE_FINALIZE_RESERVE_MS = 850L;

    @FunctionalInterface
    interface StageProfiler {
        void onEvent(String stage, long elapsedMs, String detail);
    }

    private static final ThreadLocal<StageProfiler> STAGE_PROFILER = new ThreadLocal<>();

    static void withStageProfiler(StageProfiler profiler, Runnable action) {
        StageProfiler prev = STAGE_PROFILER.get();
        STAGE_PROFILER.set(profiler);
        try {
            action.run();
        } finally {
            if (prev == null) {
                STAGE_PROFILER.remove();
            } else {
                STAGE_PROFILER.set(prev);
            }
        }
    }

    private static void emitProfile(String stage, long startNanos, String detail) {
        StageProfiler p = STAGE_PROFILER.get();
        if (p != null) {
            p.onEvent(stage, (System.nanoTime() - startNanos) / 1_000_000L, detail);
        }
    }

    private static boolean hasProfiler() {
        return STAGE_PROFILER.get() != null;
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

    private record PhysPat(int[] wIdx, int[] cnts, long[] bitmask, int totalWidth, int rollWidth, String sig) {}

    /** 规范有序序号花型（内部按 orderIdx 升序唯一标识）。 */
    private static final class SeqKey implements Comparable<SeqKey> {
        final int[] oids;
        final int[] widths;
        final int[] counts;
        final int totalWidth;
        final int rollWidth;
        final boolean mixed;
        final String physSig;
        final int[] physWIdx;
        final int[] physCnts;
        private final int hash;

        SeqKey(
                int[] oids,
                int[] widths,
                int[] counts,
                int totalWidth,
                int rollWidth,
                boolean mixed,
                int[] physWIdx,
                int[] physCnts,
                String physSig
        ) {
            this.oids = oids;
            this.widths = widths;
            this.counts = counts;
            this.totalWidth = totalWidth;
            this.rollWidth = rollWidth;
            this.mixed = mixed;
            this.physWIdx = physWIdx;
            this.physCnts = physCnts;
            this.physSig = physSig;
            this.hash = Arrays.hashCode(oids) * 31 + Arrays.hashCode(counts);
        }

        int cap(int[] demands, int upperBound) {
            int cap = upperBound;
            for (int i = 0; i < oids.length; i++) {
                int d = demands[oids[i]];
                if (d < counts[i]) {
                    return 0;
                }
                cap = Math.min(cap, d / counts[i]);
            }
            return cap;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof SeqKey other)) return false;
            return Arrays.equals(oids, other.oids) && Arrays.equals(counts, other.counts);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public int compareTo(SeqKey o) {
            int len = Math.min(oids.length, o.oids.length);
            for (int i = 0; i < len; i++) {
                int c = Integer.compare(oids[i], o.oids[i]);
                if (c != 0) return c;
                c = Integer.compare(counts[i], o.counts[i]);
                if (c != 0) return c;
            }
            return Integer.compare(oids.length, o.oids.length);
        }
    }

    private record ScoreTuple(
            int oneCar,
            int seqGroups,
            int oddCar,
            int lt4Car,
            int le5Car,
            int mixedGroups,
            int physCount
    ) implements Comparable<ScoreTuple> {
        @Override
        public int compareTo(ScoreTuple o) {
            int c = Integer.compare(oneCar, o.oneCar);
            if (c != 0) return c;
            c = Integer.compare(seqGroups, o.seqGroups);
            if (c != 0) return c;
            c = Integer.compare(oddCar, o.oddCar);
            if (c != 0) return c;
            c = Integer.compare(lt4Car, o.lt4Car);
            if (c != 0) return c;
            c = Integer.compare(le5Car, o.le5Car);
            if (c != 0) return c;
            c = Integer.compare(mixedGroups, o.mixedGroups);
            if (c != 0) return c;
            return Integer.compare(physCount, o.physCount);
        }
    }

    private record SeqUse(SeqKey key, int count) {}

    private record InitCandidate(
            ScoreTuple rankScore,
            List<SeqUse> oddUses,
            int[] halfDemands,
            int halfCars,
            Map<SeqKey, Integer> halfSeq,
            Set<SeqKey> archive,
            boolean useLe4Pool
    ) {}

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
        List<PhysPat> physSorted = buildSortedPhysPats(ep);
        int zLb = computePhysicalLpBound(ep, subSolver, deadlineNanos);
        emitProfile("1.物理LP下界", tLp, "nOrd=" + nOrd + ",physPats=" + ep.patternCount() + ",zLb=" + zLb);
        if (zLb <= 0) {
            return GroupOutcome.fallback("严格 0 超产区间连续 LP 不可行", ep.patternCount());
        }
        if (zLb < 6 || totalOrderQty < 16) {
            return GroupOutcome.fallback("极小批量算例保持标准精确通道", ep.patternCount());
        }

        // 2. 订单级 GF(2) 奇数基求解
        long tGf2 = System.nanoTime();
        List<List<SeqKey>> oddBases = findOddBases(
                nOrd, orderWidths, orderDemands, orderWIdx, widths,
                physSorted, zLb, problem.minWidthMm(), problem.maxWidthMm(),
                subSolver, deadlineNanos);
        emitProfile("2.奇数核枚举与GF2", tGf2, "bases=" + oddBases.size());
        boolean allOrdersEvenAndEvenLb = (zLb % 2 == 0) && Arrays.stream(orderDemands).allMatch(d -> (d & 1) == 0);
        if (oddBases.isEmpty() && !allOrdersEvenAndEvenLb) {
            return GroupOutcome.fallback("无法在 0 超产前提下构造满足总车数奇偶的订单级 GF(2) 基", ep.patternCount());
        }

        // 3. 多基初筛与零单车优先择优（中小规模及 OR-Tools 评估最多 2 个基；HiGHS 大规模优先 1 个高质量 Tier-1 基，失败顺延）
        boolean fastHintSolver = subSolver.roundScale() < 0.99;
        boolean smallSymmetric = nOrd <= 28;
        int evalBasesLimit = (smallSymmetric || fastHintSolver) ? 2 : 1;
        long tInit = System.nanoTime();
        InitCandidate bestInit = screenCandidateBases(
                nOrd, orderWidths, orderDemands, orderWIdx, widths, ep.demands(),
                physSorted, zLb, problem.maxWidthMm(), problem.timeLimitSeconds(), allOrdersEvenAndEvenLb,
                oddBases, evalBasesLimit, smallSymmetric && !fastHintSolver, subSolver, deadlineNanos);
        if (bestInit == null) {
            emitProfile("3.初筛候选总计", tInit, "feasible=false");
            return GroupOutcome.fallback("半空间奇偶中和方案不可行，已回退标准精确解", ep.patternCount());
        }
        emitProfile("3.初筛候选总计", tInit, "initScore=" + bestInit.rankScore()
                + ",oddUses=" + bestInit.oddUses().size() + ",useLe4Pool=" + bestInit.useLe4Pool());

        List<PhysPat> lnsPhysPool = physSorted;
        if (bestInit.useLe4Pool()) {
            List<PhysPat> filteredLe4 = physSorted.stream().filter(p -> p.wIdx.length <= 4).toList();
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
        Set<SeqKey> archive = new TreeSet<>(bestInit.archive());
        List<SeqUse> curOddUses = new ArrayList<>(bestInit.oddUses());
        Set<SeqKey> oddKeySet = new TreeSet<>();
        for (SeqUse ou : curOddUses) {
            oddKeySet.add(ou.key());
            archive.add(ou.key());
        }

        Map<SeqKey, Integer> curHalfSeq = new TreeMap<>(bestInit.halfSeq());
        ScoreTuple curScore = evaluateLifted(curOddUses, curHalfSeq);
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
            if (remainingMs(deadlineNanos) <= SAFE_FINALIZE_RESERVE_MS + 450L) {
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
            List<SeqUse> curList = sortedEntries(curHalfSeq);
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
            List<SeqUse> subItems = null;
            if (fastHintSolver) {
                selIndices = selectLnsSubset(curList, rnd, kTarget, use3var, true, rng);
                subItems = new ArrayList<>(selIndices.size());
                for (int idx : selIndices) subItems.add(curList.get(idx));
            } else {
                for (int attempt = 0; attempt < 4; attempt++) {
                    List<Integer> candIdx = selectLnsSubset(curList, rnd + attempt, kTarget, use3var, false, rng);
                    List<SeqUse> candItems = new ArrayList<>(candIdx.size());
                    for (int idx : candIdx) candItems.add(curList.get(idx));
                    String sig = subsetSignature(use3var, candItems);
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
            for (SeqUse su : subItems) {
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
            List<SeqKey> localCands = buildLocalCandidates(
                    subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                    lnsPhysPool, archive, oddKeySet, problem.minWidthMm(), maxLocalCols);
            lnsBuildMs += (System.nanoTime() - tBuild) / 1_000_000L;

            Set<String> outsidePhys = new HashSet<>();
            for (int i = 0; i < n; i++) {
                if (!selSet.contains(i)) {
                    outsidePhys.add(curList.get(i).key().physSig);
                }
            }
            for (SeqUse ou : curOddUses) {
                outsidePhys.add(ou.key().physSig);
            }

            long tMip = System.nanoTime();
            long subDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, 9_500L);
            Map<SeqKey, Integer> newSub = null;
            try {
                newSub = solveHalfSpaceMip(
                        subDemand, subCars, localCands, outsidePhys, subItems,
                        use3var, use3var ? nodeLim3v : nodeLim2v, 8_500L,
                        subItems.size(), 30.0, 0.25, subSolver, subDl);
            } catch (RuntimeException ex) {
                ComputationCancellation.check();
                if (isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                    lnsMipMs += (System.nanoTime() - tMip) / 1_000_000L;
                    break;
                }
                throw ex;
            }
            lnsMipMs += (System.nanoTime() - tMip) / 1_000_000L;
            if (newSub == null || newSub.isEmpty()) {
                noImproveStreak++;
                if (hasProfiler()) {
                    emitProfile("4.LNS轮次明细", tMip, "rnd=" + rnd + ",3var=" + use3var + ",k=" + kTarget + ",cols=" + localCands.size() + ",status=FAIL");
                }
                continue;
            }
            archive.addAll(newSub.keySet());

            Map<SeqKey, Integer> candHalf = new TreeMap<>();
            for (int i = 0; i < n; i++) {
                if (!selSet.contains(i)) {
                    candHalf.merge(curList.get(i).key(), curList.get(i).count(), Integer::sum);
                }
            }
            for (var e : newSub.entrySet()) {
                candHalf.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            ScoreTuple candScore = evaluateLifted(curOddUses, candHalf);
            boolean improved = candScore.compareTo(curScore) < 0;
            if (improved) {
                curHalfSeq = candHalf;
                curScore = candScore;
                lnsImproved++;
                noImproveStreak = 0;
            } else {
                noImproveStreak++;
            }
            if (hasProfiler() && (improved || rnd <= 3 || rnd == rounds2v + 1 || rnd == totalRounds)) {
                emitProfile("4.LNS轮次明细", tMip, "rnd=" + rnd + ",3var=" + use3var + ",k=" + kTarget + ",cols=" + localCands.size() + ",improved=" + improved + ",score=" + curScore);
            }
        }
        emitProfile("4.LNS破坏修复总计", tLns, "rounds=" + lnsExecuted + "/" + totalRounds + ",buildMs=" + lnsBuildMs + ",mipMs=" + lnsMipMs + ",improved=" + lnsImproved + ",score=" + curScore);

        // 4.5 奇偶联合微邻域 LNS（允许奇数基打破 Step 3 静态锁定并融入大批量或消除冗余奇数组）
        long tOddLns = System.nanoTime();
        boolean alreadyCleanCompact = curScore.lt4Car == 0 && curScore.oddCar <= 2 && curScore.mixedGroups == 0;
        int oddLnsRounds = fastHintSolver ? 0 : (smallSymmetric ? (alreadyCleanCompact ? 1 : 3) : 2);
        int oddLnsImproved = 0;
        for (int ornd = 1; ornd <= oddLnsRounds; ornd++) {
            if (remainingMs(deadlineNanos) <= SAFE_FINALIZE_RESERVE_MS + 650L) {
                break;
            }
            ComputationCancellation.check();
            Map<SeqKey, Integer> curFull = liftHalfSpace(curOddUses, curHalfSeq);
            if (curFull.size() <= 2) {
                break;
            }
            int kTarget = Math.min(curFull.size(), smallSymmetric ? 8 : 7);
            OddLnsStepResult stepRes = runOddInclusiveNeighborhood(
                    curFull, curScore, ornd, kTarget, smallSymmetric ? 210 : 160,
                    smallSymmetric ? 12 : 8, smallSymmetric ? 5_000L : 7_000L, orderWidths, orderWIdx, m, bitWords,
                    lnsPhysPool, archive, oddKeySet, problem.minWidthMm(),
                    subSolver, deadlineNanos, rng);
            if (stepRes.timedOut()) {
                break;
            }
            if (stepRes.improved()) {
                Map<SeqKey, Integer> nextFull = stepRes.newFull();
                splitFullToOddAndHalf(nextFull, curOddUses, curHalfSeq);
                for (SeqUse ou : curOddUses) oddKeySet.add(ou.key());
                archive.addAll(nextFull.keySet());
                curScore = evaluateLifted(curOddUses, curHalfSeq);
                oddLnsImproved++;
            }
        }
        emitProfile("4b.奇偶联合LNS", tOddLns, "rounds=" + oddLnsRounds + ",improved=" + oddLnsImproved + ",score=" + curScore);

        // 5. 定向大邻域 / 全局 Polish（OR-Tools 与中小规模先走全局半空间 3-var Polish，若仍残余碎组/混排再补奇偶 Tail Polish；HiGHS 大规模聚焦碎组并紧致全局 Polish）
        long tPolish = System.nanoTime();
        boolean polishImproved = false;
        int polishPoolSize = 0;
        if (remainingMs(deadlineNanos) > SAFE_FINALIZE_RESERVE_MS + 900L) {
            if (fastHintSolver || smallSymmetric) {
                if (remainingMs(deadlineNanos) > SAFE_FINALIZE_RESERVE_MS + 1_500L) {
                    int[] curHalfDem = computeHalfDemands(curHalfSeq, nOrd);
                    int curHalfCars = sumValues(curHalfSeq);
                    List<SeqKey> polishPool = buildGlobalPolishPool(
                            curHalfSeq, oddKeySet, archive, curHalfDem, 300);
                    polishPoolSize = Math.max(polishPoolSize, polishPool.size());
                    Set<String> curPhys = new HashSet<>();
                    for (SeqKey k : curHalfSeq.keySet()) curPhys.add(k.physSig);
                    for (SeqUse ou : curOddUses) curPhys.add(ou.key().physSig);
                    long subDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, 12_000L);
                    try {
                        Map<SeqKey, Integer> polished = solveHalfSpaceMip(
                                curHalfDem, curHalfCars, polishPool, curPhys, sortedEntries(curHalfSeq),
                                true, 18, 12_000L, curHalfSeq.size(), 30.0, 0.25, subSolver, subDl);
                        if (polished != null && !polished.isEmpty()) {
                            ScoreTuple ps = evaluateLifted(curOddUses, polished);
                            if (ps.compareTo(curScore) < 0) {
                                curHalfSeq = polished;
                                curScore = ps;
                                archive.addAll(polished.keySet());
                                polishImproved = true;
                            }
                        }
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (!isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            throw ex;
                        }
                    }
                }
                if (!fastHintSolver && (curScore.lt4Car > 0 || curScore.oddCar > 2 || curScore.mixedGroups > 0)) {
                    Map<SeqKey, Integer> curFull = liftHalfSpace(curOddUses, curHalfSeq);
                    if (curFull.size() <= 18 && remainingMs(deadlineNanos) > SAFE_FINALIZE_RESERVE_MS + 1_500L) {
                        OddLnsStepResult polRes = runSmallScaleTailOddPolish(
                                curFull, curScore, 260, 18, 2_200L,
                                orderWidths, orderWIdx, m, bitWords,
                                lnsPhysPool, archive, oddKeySet, problem.minWidthMm(),
                                subSolver, deadlineNanos);
                        polishPoolSize = Math.max(polishPoolSize, polRes.poolSize());
                        if (polRes.improved()) {
                            Map<SeqKey, Integer> nextFull = polRes.newFull();
                            splitFullToOddAndHalf(nextFull, curOddUses, curHalfSeq);
                            for (SeqUse ou : curOddUses) oddKeySet.add(ou.key());
                            curScore = evaluateLifted(curOddUses, curHalfSeq);
                            polishImproved = true;
                        }
                    }
                }
            } else {
                // 大规模 5b：2 轮均匀覆盖全图碎组簇的定向 3-var Polish（消减 <4车 碎组与混排组）
                for (int pr = 1; pr <= 2; pr++) {
                    if (remainingMs(deadlineNanos) <= SAFE_FINALIZE_RESERVE_MS + 900L) {
                        break;
                    }
                    List<SeqUse> curList = sortedEntries(curHalfSeq);
                    if (curList.size() <= 2) break;
                    boolean polish3var = true;
                    int kTarget = Math.min(curList.size(), 7);
                    List<Integer> selIndices = selectPolishSubset(curList, pr * 2 - 1, 4, kTarget);
                    List<SeqUse> subItems = new ArrayList<>(selIndices.size());
                    for (int idx : selIndices) subItems.add(curList.get(idx));
                    if (!triedSubsets.add("P|" + subsetSignature(polish3var, subItems))) {
                        continue;
                    }
                    int[] subDemand = new int[nOrd];
                    int[] subDemByW = new int[m];
                    int subCars = 0;
                    Set<Integer> selSet = new HashSet<>(selIndices);
                    for (SeqUse su : subItems) {
                        subCars += su.count();
                        for (int t = 0; t < su.key().oids.length; t++) {
                            int oid = su.key().oids[t];
                            int q = su.key().counts[t] * su.count();
                            subDemand[oid] += q;
                            subDemByW[orderWIdx[oid]] += q;
                        }
                    }
                    List<SeqKey> localCands = buildLocalCandidates(
                            subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                            lnsPhysPool, archive, oddKeySet, problem.minWidthMm(), 160);
                    polishPoolSize = Math.max(polishPoolSize, localCands.size());
                    Set<String> outsidePhys = new HashSet<>();
                    for (int i = 0; i < curList.size(); i++) {
                        if (!selSet.contains(i)) outsidePhys.add(curList.get(i).key().physSig);
                    }
                    for (SeqUse ou : curOddUses) outsidePhys.add(ou.key().physSig);

                    long subDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, 8_500L);
                    Map<SeqKey, Integer> newSub = null;
                    try {
                        newSub = solveHalfSpaceMip(
                                subDemand, subCars, localCands, outsidePhys, subItems,
                                polish3var, 8, 7_500L, subItems.size(), 30.0, 0.25, subSolver, subDl);
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            break;
                        }
                        throw ex;
                    }
                    if (newSub != null && !newSub.isEmpty()) {
                        archive.addAll(newSub.keySet());
                        Map<SeqKey, Integer> candHalf = new TreeMap<>();
                        for (int i = 0; i < curList.size(); i++) {
                            if (!selSet.contains(i)) candHalf.merge(curList.get(i).key(), curList.get(i).count(), Integer::sum);
                        }
                        for (var e : newSub.entrySet()) candHalf.merge(e.getKey(), e.getValue(), Integer::sum);
                        ScoreTuple cs = evaluateLifted(curOddUses, candHalf);
                        if (cs.compareTo(curScore) < 0) {
                            curHalfSeq = candHalf;
                            curScore = cs;
                            polishImproved = true;
                        }
                    }
                }
                // 大规模 5c：纯紧致全局 3-var Polish（高分 archive 池无碎列噪音，nodeLimit=18 跨全图联合压组与 <4车）
                if (remainingMs(deadlineNanos) > SAFE_FINALIZE_RESERVE_MS + 3_200L) {
                    boolean ortoolsMode = subSolver.roundScale() < 0.99;
                    int[] curHalfDem = computeHalfDemands(curHalfSeq, nOrd);
                    int curHalfCars = sumValues(curHalfSeq);
                    List<SeqUse> curListAll = sortedEntries(curHalfSeq);
                    List<SeqKey> polishPool = buildGlobalPolishPool(
                            curHalfSeq, oddKeySet, archive, curHalfDem, ortoolsMode ? 240 : 175);
                    polishPoolSize = Math.max(polishPoolSize, polishPool.size());
                    Set<String> curPhys = new HashSet<>();
                    for (SeqKey k : curHalfSeq.keySet()) curPhys.add(k.physSig);
                    for (SeqUse ou : curOddUses) curPhys.add(ou.key().physSig);
                    long subDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, 9_500L);
                    try {
                        Map<SeqKey, Integer> polished = solveHalfSpaceMip(
                                curHalfDem, curHalfCars, polishPool, curPhys, curListAll,
                                true, ortoolsMode ? 16 : 18, 8_500L, curHalfSeq.size(), 30.0, 0.25, subSolver, subDl);
                        if (polished != null && !polished.isEmpty()) {
                            ScoreTuple ps = evaluateLifted(curOddUses, polished);
                            if (ps.compareTo(curScore) < 0) {
                                curHalfSeq = polished;
                                curScore = ps;
                                archive.addAll(polished.keySet());
                                polishImproved = true;
                            }
                        }
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (!isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            throw ex;
                        }
                    }
                }
                // 大规模 5d：全局后遍扫剩余 <4车 碎组簇（3-var 收口，最多执行 4 个未重复簇，专消残余单双车组）
                int tailRan = 0;
                for (int pr2 = 1; pr2 <= 6 && tailRan < 4; pr2++) {
                    if (curScore.lt4Car <= 0 || remainingMs(deadlineNanos) <= SAFE_FINALIZE_RESERVE_MS + 1_200L) {
                        break;
                    }
                    List<SeqUse> curList = sortedEntries(curHalfSeq);
                    if (curList.size() <= 4) break;
                    int kTarget = Math.min(curList.size(), 6);
                    List<Integer> selIndices = selectPolishSubset(curList, pr2, 6, kTarget);
                    List<SeqUse> subItems = new ArrayList<>(selIndices.size());
                    for (int idx : selIndices) subItems.add(curList.get(idx));
                    if (!triedSubsets.add("P|" + subsetSignature(true, subItems))) {
                        continue;
                    }
                    tailRan++;
                    int[] subDemand = new int[nOrd];
                    int[] subDemByW = new int[m];
                    int subCars = 0;
                    Set<Integer> selSet = new HashSet<>(selIndices);
                    for (SeqUse su : subItems) {
                        subCars += su.count();
                        for (int t = 0; t < su.key().oids.length; t++) {
                            int oid = su.key().oids[t];
                            int q = su.key().counts[t] * su.count();
                            subDemand[oid] += q;
                            subDemByW[orderWIdx[oid]] += q;
                        }
                    }
                    List<SeqKey> localCands = buildLocalCandidates(
                            subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                            lnsPhysPool, archive, oddKeySet, problem.minWidthMm(), 155);
                    polishPoolSize = Math.max(polishPoolSize, localCands.size());
                    Set<String> outsidePhys = new HashSet<>();
                    for (int i = 0; i < curList.size(); i++) {
                        if (!selSet.contains(i)) outsidePhys.add(curList.get(i).key().physSig);
                    }
                    for (SeqUse ou : curOddUses) outsidePhys.add(ou.key().physSig);
                    long subDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, 7_500L);
                    try {
                        Map<SeqKey, Integer> newSub = solveHalfSpaceMip(
                                subDemand, subCars, localCands, outsidePhys, subItems,
                                true, 10, 6_500L, subItems.size(), 30.0, 0.25, subSolver, subDl);
                        if (newSub != null && !newSub.isEmpty()) {
                            archive.addAll(newSub.keySet());
                            Map<SeqKey, Integer> candHalf = new TreeMap<>();
                            for (int i = 0; i < curList.size(); i++) {
                                if (!selSet.contains(i)) candHalf.merge(curList.get(i).key(), curList.get(i).count(), Integer::sum);
                            }
                            for (var e : newSub.entrySet()) candHalf.merge(e.getKey(), e.getValue(), Integer::sum);
                            ScoreTuple cs = evaluateLifted(curOddUses, candHalf);
                            if (cs.compareTo(curScore) < 0) {
                                curHalfSeq = candHalf;
                                curScore = cs;
                                polishImproved = true;
                            }
                        }
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                            break;
                        }
                        throw ex;
                    }
                }
            }
            emitProfile("5.全局Polish", tPolish, "pool=" + polishPoolSize + ",improved=" + polishImproved + ",score=" + curScore);
        } else {
            emitProfile("5.全局Polish", tPolish, "skipped=deadline");
        }

        // 6. 抬升、验证并按物理刀型聚类输出显式 SequenceBlocks
        long tLift = System.nanoTime();
        Map<SeqKey, Integer> lifted = liftHalfSpace(curOddUses, curHalfSeq);
        GroupOutcome outcome = assembleGroupOutcome(
                problem, lengthMm, surfaceTreatment, groupOrders,
                orderDemands, zLb, ep.patternCount(), lifted);
        emitProfile("6.抬升与组装", tLift, "finalScore=" + curScore + ",feasible=" + outcome.feasible());
        emitProfile("0.工艺组总计", tGroupStart, "lengthMm=" + lengthMm + ",nOrd=" + nOrd + ",zLb=" + zLb);
        return outcome;
    }

    /** Fixed orders and car count, so a saved tail roll dominates every sequence score. */
    private record TailLimit(int mainMin, int available) {
        HsSprSubSolver.MipModel apply(HsSprSubSolver.MipModel model, List<SeqKey> keys, boolean unified) {
            int q = keys.size(), n = model.numVars(), r = model.numRows();
            int[] ptr = new int[n + 1];
            int[] index = Arrays.copyOf(model.rowIdx(), model.rowIdx().length + 2 * q);
            double[] value = Arrays.copyOf(model.rowVal(), index.length);
            double[] objective = model.obj().clone();
            double priority = 1;
            for (int j = 0; j < n; j++) priority += Math.abs(objective[j]) * model.ub()[j];
            int pos = 0;
            for (int j = 0; j < n; j++) {
                ptr[j] = pos;
                int len = model.colPtr()[j + 1] - model.colPtr()[j];
                System.arraycopy(model.rowIdx(), model.colPtr()[j], index, pos, len);
                System.arraycopy(model.rowVal(), model.colPtr()[j], value, pos, len);
                pos += len;
                // Unified x = 2*u + odd. Half-space x already counts pairs (available is in pairs).
                int coefficient = j < q ? (unified ? 2 : 1) : (unified && j / q == 2 ? 1 : 0);
                if (coefficient > 0 && keys.get(j % q).rollWidth < mainMin) {
                    index[pos] = r;
                    value[pos++] = coefficient;
                    objective[j] += priority * coefficient;
                }
            }
            ptr[n] = pos;
            var senses = Arrays.copyOf(model.rowSense(), r + 1);
            senses[r] = HsSprSubSolver.RowSense.LE;
            double[] rhs = Arrays.copyOf(model.rhs(), r + 1);
            rhs[r] = available;
            return new HsSprSubSolver.MipModel(n, r + 1, objective, model.lb(), model.ub(), model.integerVar(),
                    senses, rhs, ptr, Arrays.copyOf(index, pos), Arrays.copyOf(value, pos),
                    model.warmStartValues(), model.nodeLimit(), model.timeLimitMs());
        }
    }

    private static int tailUsage(Map<SeqKey, Integer> selected, int mainMin) {
        return selected.entrySet().stream().filter(e -> e.getKey().rollWidth < mainMin)
                .mapToInt(Map.Entry::getValue).sum();
    }

    static List<SlittingResult.Pattern> sequenceSoftFloorSeed(
            SlittingProblem p, List<SlittingProblem.Order> orders, HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] repetitions, HsSprSubSolver solver, long deadline) {
        int[] widths = orders.stream().mapToInt(SlittingProblem.Order::widthMm).toArray();
        int[] demands = orders.stream().mapToInt(SlittingProblem.Order::quantity).toArray();
        int[] indices = Arrays.stream(widths).map(w -> Arrays.binarySearch(ep.widths(), w)).toArray();
        var phys = buildPhysPats(ep);
        var selected = new LinkedHashMap<PhysPat, Integer>();
        for (int j = 0; j < repetitions.length; j++) {
            if (repetitions[j] > 0) selected.put(phys.get(j), repetitions[j]);
        }
        int cars = Arrays.stream(repetitions).sum(), m = ep.widthCount();
        var full = greedyAssignPhys(orders.size(), widths, demands, indices, demands, m, selected);
        try {
            full = polishSoftFloorSeed(p, widths, indices, m, phys, full, solver, deadline);
        } catch (ComputationTimeout timeout) {
            ComputationCancellation.check();
            // The exact physical seed remains publishable when optional sequence polishing times out.
        }
        var first = orders.get(0);
        var result = assembleGroupOutcome(p, first.lengthMm(), first.surfaceTreatment(), orders,
                demands, cars, ep.patternCount(), full);
        if (!result.feasible()) throw new IllegalStateException(result.fallbackReason());
        return result.patterns();
    }

    private static Map<SeqKey, Integer> polishSoftFloorSeed(
            SlittingProblem p, int[] widths, int[] indices, int m, List<PhysPat> phys,
            Map<SeqKey, Integer> full, HsSprSubSolver solver, long deadline) {
        List<SeqUse> odd = new ArrayList<>();
        Map<SeqKey, Integer> half = new TreeMap<>();
        splitFullToOddAndHalf(full, odd, half);
        if (!half.isEmpty() && remainingMs(deadline) > SAFE_FINALIZE_RESERVE_MS) {
            int[] halfDem = computeHalfDemands(half, widths.length);
            int[] halfWidths = new int[m];
            for (int i = 0; i < indices.length; i++) halfWidths[indices[i]] += halfDem[i];
            var warm = sortedEntries(half);
            var candidates = buildLocalCandidates(warm, halfDem, halfWidths, widths, indices, m, (m + 63) / 64,
                    phys, full.keySet(), Set.of(), p.minWidthMm(), 200);
            var polished = solveHalfSpaceMip(halfDem, sumValues(half), candidates, Set.of(), warm,
                    true, 14, 1500L, half.size(), 30, 0.25, solver, deadline,
                    new TailLimit(p.minWidthMm(), tailUsage(half, p.minWidthMm())));
            if (polished != null) full = betterSoftSequence(full, liftHalfSpace(odd, polished), p.minWidthMm());
        }
        if (full.size() > 1 && remainingMs(deadline) > SAFE_FINALIZE_RESERVE_MS) {
            // Release a deterministic neighborhood; all orders and tail rolls outside it remain fixed.
            var local = new TreeMap<SeqKey, Integer>();
            for (var item : sortedEntries(full).stream().limit(12).toList()) local.put(item.key(), item.count());
            int[] localDem = computeHalfDemands(local, widths.length);
            int[] localWidths = new int[m];
            for (int i = 0; i < indices.length; i++) localWidths[indices[i]] += localDem[i];
            var warm = sortedEntries(local);
            var candidates = buildLocalCandidates(warm, localDem, localWidths, widths, indices, m, (m + 63) / 64,
                    phys, full.keySet(), Set.of(), p.minWidthMm(), 160);
            var score = evaluateFullMap(local);
            var repair = solveUnifiedOddMip(localDem, sumValues(local), candidates, Set.of(), warm,
                    local.size(), score.oddCar, score.oneCar, 12, 1500L, 0.25, solver, deadline,
                    new TailLimit(p.minWidthMm(), tailUsage(local, p.minWidthMm())));
            if (repair != null) {
                var rebuilt = new TreeMap<>(full);
                local.keySet().forEach(rebuilt::remove);
                repair.forEach((key, count) -> rebuilt.merge(key, count, Math::addExact));
                full = betterSoftSequence(full, rebuilt, p.minWidthMm());
            }
        }
        return full;
    }

    private static Map<SeqKey, Integer> betterSoftSequence(Map<SeqKey, Integer> incumbent,
                                                            Map<SeqKey, Integer> candidate, int mainMin) {
        int tail = Integer.compare(tailUsage(candidate, mainMin), tailUsage(incumbent, mainMin));
        return tail < 0 || (tail == 0 && evaluateFullMap(candidate).compareTo(evaluateFullMap(incumbent)) < 0)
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

    private static List<PhysPat> buildSortedPhysPats(HighsPatternEnumerator.EnumeratedPatterns ep) {
        List<PhysPat> list = buildPhysPats(ep);
        list.sort((a, b) -> {
            int cmp = Integer.compare(b.totalWidth, a.totalWidth);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.wIdx.length, b.wIdx.length);
            if (cmp != 0) return cmp;
            return a.sig.compareTo(b.sig);
        });
        return list;
    }

    private static List<PhysPat> buildPhysPats(HighsPatternEnumerator.EnumeratedPatterns ep) {
        int m = ep.widths().length;
        int words = (m + 63) / 64;
        int pCount = ep.patternCount();
        List<PhysPat> list = new ArrayList<>(pCount);
        for (int col = 0; col < pCount; col++) {
            int s = ep.colPtr()[col];
            int e = ep.colPtr()[col + 1];
            int len = e - s;
            int[] wIdx = new int[len];
            int[] cnts = new int[len];
            long[] mask = new long[words];
            StringBuilder sig = new StringBuilder(len * 8);
            for (int i = 0; i < len; i++) {
                int wi = ep.rowIdx()[s + i];
                int c = ep.rowVal()[s + i];
                wIdx[i] = wi;
                cnts[i] = c;
                mask[wi >>> 6] |= 1L << (wi & 63);
                if (i > 0) sig.append(',');
                sig.append(ep.widths()[wi]).append('x').append(c);
            }
            list.add(new PhysPat(wIdx, cnts, mask, ep.pieceWidths()[col], ep.rollWidths()[col], sig.toString()));
        }
        return list;
    }

    private static int computePhysicalLpBound(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int m = ep.widths().length;
        int n = ep.patternCount();
        double[] obj = new double[n];
        double[] lb = new double[n];
        double[] ub = new double[n];
        Arrays.fill(obj, 1.0);
        for (int col = 0; col < n; col++) {
            int cap = Integer.MAX_VALUE;
            for (int e = ep.colPtr()[col]; e < ep.colPtr()[col + 1]; e++) {
                cap = Math.min(cap, ep.demands()[ep.rowIdx()[e]] / ep.rowVal()[e]);
            }
            ub[col] = cap;
        }
        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[m];
        Arrays.fill(sense, HsSprSubSolver.RowSense.EQ);
        double[] rhs = new double[m];
        for (int i = 0; i < m; i++) rhs[i] = ep.demands()[i];
        double[] rowVal = new double[ep.rowVal().length];
        for (int i = 0; i < ep.rowVal().length; i++) rowVal[i] = ep.rowVal()[i];

        HsSprSubSolver.LpResult lp = subSolver.solveLp(
                new HsSprSubSolver.LpModel(n, m, obj, lb, ub, sense, rhs, ep.colPtr(), ep.rowIdx(), rowVal),
                deadlineNanos);
        if (!lp.feasible() || Double.isNaN(lp.objective())) {
            return -1;
        }
        return (int) Math.ceil(lp.objective() - EPS);
    }

    private static SeqKey buildSeqKey(
            Map<Integer, Integer> orderCounts,
            int[] orderWidths,
            int[] orderWIdx,
            int totalWidth,
            int rollWidth
    ) {
        int size = 0;
        for (int v : orderCounts.values()) {
            if (v > 0) size++;
        }
        int[] oids = new int[size];
        int[] ws = new int[size];
        int[] cs = new int[size];
        int pos = 0;
        List<Integer> sortedKeys = new ArrayList<>(orderCounts.keySet());
        Collections.sort(sortedKeys);

        TreeMap<Integer, Integer> physMap = new TreeMap<>();
        boolean mixed = false;
        for (int oid : sortedKeys) {
            int c = orderCounts.get(oid);
            if (c <= 0) continue;
            oids[pos] = oid;
            ws[pos] = orderWidths[oid];
            cs[pos] = c;
            pos++;
            int wi = orderWIdx[oid];
            if (physMap.containsKey(wi)) {
                mixed = true;
            }
            physMap.merge(wi, c, Integer::sum);
        }
        int[] pWi = new int[physMap.size()];
        int[] pCnt = new int[physMap.size()];
        StringBuilder sig = new StringBuilder(physMap.size() * 8);
        int pi = 0;
        for (var e : physMap.entrySet()) {
            pWi[pi] = e.getKey();
            pCnt[pi] = e.getValue();
            if (pi > 0) sig.append(',');
            sig.append(orderWidths[findOrderOfWIdx(oids, orderWIdx, e.getKey())]).append('x').append(e.getValue());
            pi++;
        }
        return new SeqKey(oids, ws, cs, totalWidth, rollWidth, mixed, pWi, pCnt, sig.toString());
    }

    private static int findOrderOfWIdx(int[] oids, int[] orderWIdx, int targetWIdx) {
        for (int oid : oids) {
            if (orderWIdx[oid] == targetWIdx) return oid;
        }
        return oids[0];
    }

    private record OddColMeta(SeqKey key, int oddHits, int totalWidth, int cap) {}

    private static List<List<SeqKey>> findOddBases(
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            List<PhysPat> physSorted,
            int zLb,
            int minW,
            int maxW,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int m = widths.length;
        List<Integer> oddOids = new ArrayList<>();
        Set<Integer> oddSet = new HashSet<>();
        for (int i = 0; i < nOrd; i++) {
            if ((orderDemands[i] & 1) == 1) {
                oddOids.add(i);
                oddSet.add(i);
            }
        }
        @SuppressWarnings("unchecked")
        List<Integer>[] ordersByWi = new List[m];
        @SuppressWarnings("unchecked")
        List<Integer>[] oddByWi = new List[m];
        for (int i = 0; i < m; i++) {
            ordersByWi[i] = new ArrayList<>();
            oddByWi[i] = new ArrayList<>();
        }
        for (int i = 0; i < nOrd; i++) {
            ordersByWi[orderWIdx[i]].add(i);
            if (oddSet.contains(i)) {
                oddByWi[orderWIdx[i]].add(i);
            }
        }
        for (int i = 0; i < m; i++) {
            Comparator<Integer> cmp = (a, b) -> {
                int c = Integer.compare(orderDemands[b], orderDemands[a]);
                return c != 0 ? c : Integer.compare(a, b);
            };
            ordersByWi[i].sort(cmp);
            oddByWi[i].sort(cmp);
        }

        int widthFloor = Math.max(minW, maxW - (int) ((maxW - minW) * 0.65));
        Map<SeqKey, OddColMeta> uniq = new LinkedHashMap<>();
        int[] oddCoverCnt = new int[nOrd];

        int scanLimit = Math.min(physSorted.size(), 5_000);
        for (int pIdx = 0; pIdx < scanLimit; pIdx++) {
            PhysPat pat = physSorted.get(pIdx);
            if (pat.totalWidth < widthFloor) {
                continue;
            }
            // 纯单候选
            List<List<Integer>> perWOpts = new ArrayList<>(pat.wIdx.length);
            boolean ok = true;
            for (int k = 0; k < pat.wIdx.length; k++) {
                int wi = pat.wIdx[k];
                int c = pat.cnts[k];
                List<Integer> elig = new ArrayList<>();
                for (int oid : ordersByWi[wi]) {
                    if (orderDemands[oid] >= c) elig.add(oid);
                }
                if (elig.isEmpty()) {
                    ok = false;
                    break;
                }
                if ((c & 1) == 1) {
                    List<Integer> oc = new ArrayList<>();
                    for (int oid : oddByWi[wi]) {
                        if (orderDemands[oid] >= c) oc.add(oid);
                    }
                    if (!oc.isEmpty()) {
                        oc.sort((a, b) -> {
                            int r = Integer.compare(oddCoverCnt[a], oddCoverCnt[b]);
                            if (r != 0) return r;
                            r = Integer.compare(orderDemands[b], orderDemands[a]);
                            return r != 0 ? r : Integer.compare(a, b);
                        });
                        perWOpts.add(oc.subList(0, Math.min(4, oc.size())));
                    } else {
                        perWOpts.add(List.of(elig.get(0)));
                    }
                } else {
                    perWOpts.add(List.of(elig.get(0)));
                }
            }
            if (!ok) continue;

            List<Map<Integer, Integer>> gen = new ArrayList<>(8);
            enumerateOddCombos(pat, perWOpts, 0, new HashMap<>(), gen, 8);
            for (Map<Integer, Integer> kd : gen) {
                int hits = countOddHits(kd, oddSet);
                if (hits > 0) {
                    SeqKey sk = buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth);
                    if (addOddCol(uniq, sk, hits, pat.totalWidth, orderDemands)) {
                        incrementOddCover(kd, oddSet, oddCoverCnt);
                    }
                }
            }

            // 同宽多奇数订单全对混切（修补 >=3 笔同宽奇数订单只覆盖前 2 笔的漏洞）
            for (int pos = 0; pos < pat.wIdx.length; pos++) {
                int wiS = pat.wIdx[pos];
                int cS = pat.cnts[pos];
                if (cS < 2 || oddByWi[wiS].size() < 2) continue;
                Map<Integer, Integer> base = new HashMap<>();
                boolean baseOk = true;
                for (int p2 = 0; p2 < pat.wIdx.length; p2++) {
                    if (p2 == pos) continue;
                    int wi2 = pat.wIdx[p2];
                    int c2 = pat.cnts[p2];
                    int pick = -1;
                    if ((c2 & 1) == 1) {
                        for (int oid : oddByWi[wi2]) {
                            if (orderDemands[oid] >= c2) { pick = oid; break; }
                        }
                    }
                    if (pick < 0) {
                        for (int oid : ordersByWi[wi2]) {
                            if (orderDemands[oid] >= c2) { pick = oid; break; }
                        }
                    }
                    if (pick < 0) { baseOk = false; break; }
                    base.put(pick, c2);
                }
                if (!baseOk) continue;

                List<Integer> ocSorted = new ArrayList<>(oddByWi[wiS]);
                ocSorted.sort((a, b) -> {
                    int r = Integer.compare(oddCoverCnt[a], oddCoverCnt[b]);
                    if (r != 0) return r;
                    r = Integer.compare(orderDemands[b], orderDemands[a]);
                    return r != 0 ? r : Integer.compare(a, b);
                });
                int pairBound = Math.min(6, ocSorted.size());
                int remC = cS - 2;
                for (int a = 0; a < pairBound; a++) {
                    for (int b = a + 1; b < pairBound; b++) {
                        int o1 = ocSorted.get(a);
                        int o2 = ocSorted.get(b);
                        if (remC == 0) {
                            Map<Integer, Integer> kd = new HashMap<>(base);
                            kd.put(o1, 1);
                            kd.put(o2, 1);
                            SeqKey sk = buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth);
                            if (addOddCol(uniq, sk, countOddHits(kd, oddSet), pat.totalWidth, orderDemands)) {
                                incrementOddCover(kd, oddSet, oddCoverCnt);
                            }
                        } else if ((remC & 1) == 0 && orderDemands[o1] >= 1 + remC) {
                            Map<Integer, Integer> kd = new HashMap<>(base);
                            kd.put(o1, 1 + remC);
                            kd.put(o2, 1);
                            SeqKey sk = buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth);
                            if (addOddCol(uniq, sk, countOddHits(kd, oddSet), pat.totalWidth, orderDemands)) {
                                incrementOddCover(kd, oddSet, oddCoverCnt);
                            }
                        }
                    }
                }
            }
        }

        // 保底全幅覆盖：若有奇数订单仍未被任何列覆盖（如窄幅或极低需求）
        for (int targetO : oddOids) {
            if (oddCoverCnt[targetO] > 0) continue;
            int targetWi = orderWIdx[targetO];
            for (PhysPat pat : physSorted) {
                boolean match = false;
                for (int k = 0; k < pat.wIdx.length; k++) {
                    if (pat.wIdx[k] == targetWi && (pat.cnts[k] & 1) == 1 && orderDemands[targetO] >= pat.cnts[k]) {
                        match = true;
                        break;
                    }
                }
                if (!match) continue;
                Map<Integer, Integer> kd = new HashMap<>();
                boolean ok = true;
                for (int k = 0; k < pat.wIdx.length; k++) {
                    int wi = pat.wIdx[k];
                    int c = pat.cnts[k];
                    if (wi == targetWi) {
                        kd.put(targetO, c);
                    } else {
                        int pick = -1;
                        for (int oid : ordersByWi[wi]) {
                            if (orderDemands[oid] >= c) { pick = oid; break; }
                        }
                        if (pick < 0) { ok = false; break; }
                        kd.put(pick, c);
                    }
                }
                if (ok) {
                    SeqKey sk = buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth);
                    if (addOddCol(uniq, sk, countOddHits(kd, oddSet), pat.totalWidth, orderDemands)) {
                        oddCoverCnt[targetO]++;
                    }
                }
            }
        }

        // 精简挑选 GF(2) 列池 + 补充全偶调节列（应对全偶或总车数奇偶调节）
        Map<SeqKey, OddColMeta> chosenPool = new TreeMap<>();
        Map<Integer, List<OddColMeta>> byOdd = new HashMap<>();
        for (OddColMeta meta : uniq.values()) {
            for (int i = 0; i < meta.key.oids.length; i++) {
                int oid = meta.key.oids[i];
                if (oddSet.contains(oid) && (meta.key.counts[i] & 1) == 1) {
                    byOdd.computeIfAbsent(oid, k -> new ArrayList<>()).add(meta);
                }
            }
        }
        Comparator<OddColMeta> oddRankCmp = (a, b) -> {
            int c = Integer.compare(b.cap >= 3 ? 1 : 0, a.cap >= 3 ? 1 : 0);
            if (c != 0) return c;
            c = Integer.compare(b.oddHits, a.oddHits);
            if (c != 0) return c;
            c = Integer.compare(b.totalWidth, a.totalWidth);
            if (c != 0) return c;
            c = Integer.compare(b.cap, a.cap);
            return c != 0 ? c : a.key.compareTo(b.key);
        };
        for (int oid : oddOids) {
            List<OddColMeta> lst = byOdd.get(oid);
            if (lst == null) continue;
            lst.sort(oddRankCmp);
            for (int i = 0; i < Math.min(55, lst.size()); i++) {
                chosenPool.put(lst.get(i).key, lst.get(i));
            }
        }
        List<OddColMeta> allMetas = new ArrayList<>(uniq.values());
        allMetas.sort(oddRankCmp);
        for (int i = 0; i < Math.min(260, allMetas.size()); i++) {
            chosenPool.put(allMetas.get(i).key, allMetas.get(i));
        }

        int evenAdded = 0;
        int evenScan = Math.min(physSorted.size(), 2_000);
        for (int pIdx = 0; pIdx < evenScan && evenAdded < 90; pIdx++) {
            PhysPat pat = physSorted.get(pIdx);
            if (pat.totalWidth < widthFloor) continue;
            Map<Integer, Integer> kd = new HashMap<>();
            boolean ok = true;
            for (int k = 0; k < pat.wIdx.length; k++) {
                int wi = pat.wIdx[k];
                int c = pat.cnts[k];
                int pick = -1;
                for (int oid : ordersByWi[wi]) {
                    if (orderDemands[oid] >= c && (!oddSet.contains(oid) || (c & 1) == 0)) {
                        pick = oid;
                        break;
                    }
                }
                if (pick < 0) { ok = false; break; }
                kd.put(pick, c);
            }
            if (ok) {
                SeqKey sk = buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth);
                if (!chosenPool.containsKey(sk)) {
                    int cap = sk.cap(orderDemands, zLb);
                    if (cap >= 3) {
                        chosenPool.put(sk, new OddColMeta(sk, 0, pat.totalWidth, cap));
                        evenAdded++;
                    }
                }
            }
        }

        int maxTry = nOrd <= 28 ? 4 : 3;
        List<OddColMeta> tier1Items = new ArrayList<>();
        List<OddColMeta> allPoolItems = new ArrayList<>(chosenPool.values());
        for (OddColMeta om : allPoolItems) {
            if (om.cap >= 3) tier1Items.add(om);
        }

        List<List<SeqKey>> bases = new ArrayList<>(
                solveGf2Bases(tier1Items, nOrd, orderDemands, zLb, maxW, maxTry, subSolver, deadlineNanos));
        int minNeedBeforeTier2 = nOrd <= 28 ? 3 : 2;
        if (bases.size() < minNeedBeforeTier2) {
            Set<String> seenSigs = new HashSet<>();
            for (List<SeqKey> b : bases) seenSigs.add(baseSignature(b));
            List<List<SeqKey>> t2Bases = solveGf2Bases(allPoolItems, nOrd, orderDemands, zLb, maxW, maxTry - bases.size(), subSolver, deadlineNanos);
            for (List<SeqKey> b : t2Bases) {
                if (seenSigs.add(baseSignature(b))) {
                    bases.add(b);
                }
            }
        }
        return bases;
    }

    private static List<List<SeqKey>> solveGf2Bases(
            List<OddColMeta> items,
            int nOrd,
            int[] orderDemands,
            int zLb,
            int maxW,
            int limit,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int q = items.size();
        if (q == 0 || limit <= 0) return List.of();
        int nVars = q + nOrd + 1;
        int baseRows = nOrd + 1;

        List<List<Integer>> orderCovCols = new ArrayList<>(nOrd);
        for (int i = 0; i < nOrd; i++) orderCovCols.add(new ArrayList<>());
        for (int j = 0; j < q; j++) {
            SeqKey sk = items.get(j).key;
            for (int oid : sk.oids) orderCovCols.get(oid).add(j);
        }
        int extraUbRows = 0;
        for (int i = 0; i < nOrd; i++) {
            if (!orderCovCols.get(i).isEmpty()) extraUbRows++;
        }

        List<List<SeqKey>> out = new ArrayList<>();
        List<List<Integer>> cuts = new ArrayList<>();

        for (int iter = 0; iter < limit; iter++) {
            if (remainingMs(deadlineNanos) < 300L) break;
            int totalRows = baseRows + extraUbRows + cuts.size();
            HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[totalRows];
            double[] rhs = new double[totalRows];
            for (int i = 0; i < nOrd; i++) {
                sense[i] = HsSprSubSolver.RowSense.EQ;
                rhs[i] = orderDemands[i] & 1;
            }
            sense[nOrd] = HsSprSubSolver.RowSense.EQ;
            rhs[nOrd] = zLb & 1;
            int rc = baseRows;
            int[] orderRowIdx = new int[nOrd];
            Arrays.fill(orderRowIdx, -1);
            for (int i = 0; i < nOrd; i++) {
                if (!orderCovCols.get(i).isEmpty()) {
                    sense[rc] = HsSprSubSolver.RowSense.LE;
                    rhs[rc] = orderDemands[i];
                    orderRowIdx[i] = rc++;
                }
            }
            int cutBaseRow = rc;
            for (List<Integer> cut : cuts) {
                sense[rc] = HsSprSubSolver.RowSense.LE;
                rhs[rc] = cut.size() - 1;
                rc++;
            }

            // Build CSC columns
            @SuppressWarnings("unchecked")
            List<int[]>[] colEntries = new List[nVars];
            @SuppressWarnings("unchecked")
            List<Double>[] colVals = new List[nVars];
            for (int v = 0; v < nVars; v++) {
                colEntries[v] = new ArrayList<>(4);
                colVals[v] = new ArrayList<>(4);
            }
            for (int j = 0; j < q; j++) {
                SeqKey sk = items.get(j).key;
                for (int t = 0; t < sk.oids.length; t++) {
                    int oid = sk.oids[t];
                    int cnt = sk.counts[t];
                    if ((cnt & 1) == 1) {
                        colEntries[j].add(new int[]{oid});
                        colVals[j].add(1.0);
                    }
                    if (orderRowIdx[oid] >= 0) {
                        colEntries[j].add(new int[]{orderRowIdx[oid]});
                        colVals[j].add((double) cnt);
                    }
                }
                colEntries[j].add(new int[]{nOrd});
                colVals[j].add(1.0);
            }
            for (int ci = 0; ci < cuts.size(); ci++) {
                for (int j : cuts.get(ci)) {
                    colEntries[j].add(new int[]{cutBaseRow + ci});
                    colVals[j].add(1.0);
                }
            }
            for (int i = 0; i < nOrd; i++) {
                colEntries[q + i].add(new int[]{i});
                colVals[q + i].add(-2.0);
            }
            colEntries[q + nOrd].add(new int[]{nOrd});
            colVals[q + nOrd].add(-2.0);

            int nnz = 0;
            for (int v = 0; v < nVars; v++) nnz += colEntries[v].size();
            int[] colPtr = new int[nVars + 1];
            int[] rowIdx = new int[nnz];
            double[] rowVal = new double[nnz];
            int ptr = 0;
            for (int v = 0; v < nVars; v++) {
                colPtr[v] = ptr;
                for (int k = 0; k < colEntries[v].size(); k++) {
                    rowIdx[ptr] = colEntries[v].get(k)[0];
                    rowVal[ptr] = colVals[v].get(k);
                    ptr++;
                }
            }
            colPtr[nVars] = ptr;

            double[] obj = new double[nVars];
            double[] lb = new double[nVars];
            double[] ub = new double[nVars];
            boolean[] integ = new boolean[nVars];
            Arrays.fill(integ, true);
            for (int j = 0; j < q; j++) {
                OddColMeta om = items.get(j);
                obj[j] = 100.0 + (maxW - om.totalWidth) * 0.25 + (om.cap < 3 ? 500.0 : (om.cap < 5 ? 15.0 : 0.0));
                ub[j] = 1.0;
            }
            for (int v = q; v < nVars; v++) ub[v] = 20.0;

            HsSprSubSolver.MipResult res = subSolver.solveMip(
                    new HsSprSubSolver.MipModel(nVars, totalRows, obj, lb, ub, integ, sense, rhs,
                            colPtr, rowIdx, rowVal, null, GF2_NODE_LIMIT, 10_000L),
                    deadlineNanos);
            if (!res.feasible()) break;
            List<Integer> chosenJ = new ArrayList<>();
            List<SeqKey> chosenKeys = new ArrayList<>();
            for (int j = 0; j < q; j++) {
                if (res.values()[j] > 0.5) {
                    chosenJ.add(j);
                    chosenKeys.add(items.get(j).key);
                }
            }
            if (chosenJ.isEmpty()) break;
            Collections.sort(chosenKeys);
            out.add(chosenKeys);
            cuts.add(chosenJ);
        }
        return out;
    }

    private static InitCandidate screenCandidateBases(
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            int[] origDemByW,
            List<PhysPat> physPool,
            int zLb,
            int maxWidthMm,
            int timeLimitSeconds,
            boolean allowZeroOddBase,
            List<List<SeqKey>> oddBases,
            int evalBasesLimit,
            boolean smallSymmetric,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<InitCandidate> candidates = new ArrayList<>();
        if (allowZeroOddBase) {
            InitCandidate zeroCand = buildSingleBaseCandidate(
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
            for (List<SeqKey> base : oddBases) {
                long remBudget = remainingMs(deadlineNanos);
                if (candidates.size() >= evalBasesLimit) break;
                if (remBudget < (candidates.isEmpty() ? 1_500L : 4_000L)) break;

                List<SeqKey> baseOrdered = new ArrayList<>(base);
                baseOrdered.sort((a, b) -> {
                    int ca = a.cap(orderDemands, zLb);
                    int cb = b.cap(orderDemands, zLb);
                    int r = Integer.compare(ca, cb);
                    return r != 0 ? r : a.compareTo(b);
                });
                for (int pref : prefSchedule) {
                    int[] rem = orderDemands.clone();
                    List<SeqUse> oddUses = new ArrayList<>(baseOrdered.size());
                    int totOddCars = 0;
                    boolean ok = true;
                    for (SeqKey sk : baseOrdered) {
                        int cap = sk.cap(rem, zLb);
                        if (cap < minTakeReq) { ok = false; break; }
                        int take = Math.min(pref, cap);
                        if ((take & 1) == 0) take--;
                        if (take < minTakeReq) { ok = false; break; }
                        oddUses.add(new SeqUse(sk, take));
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
                            : subDeadline(deadlineNanos, 2_000L, 10_000L);
                    InitCandidate cand = null;
                    try {
                        cand = buildSingleBaseCandidate(
                                oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                                physPool, zLb, maxWidthMm, timeLimitSeconds, totOddCars, candidates.isEmpty(), subSolver, subDl);
                    } catch (RuntimeException ex) {
                        ComputationCancellation.check();
                        if (!candidates.isEmpty() && isTimeoutOrBudgetExhausted(ex, deadlineNanos, 1_800L)) {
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
        candidates.sort(Comparator.comparing(c -> c.rankScore));
        return candidates.get(0);
    }

    private static InitCandidate buildSingleBaseCandidate(
            List<SeqUse> oddUses,
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            List<PhysPat> physSorted,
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
        for (SeqUse ou : oddUses) {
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

        List<PhysPat> halfPhys = new ArrayList<>();
        for (PhysPat p : physSorted) {
            boolean fits = true;
            for (int k = 0; k < p.wIdx.length; k++) {
                if (halfDemByW[p.wIdx[k]] < p.cnts[k]) { fits = false; break; }
            }
            if (fits) halfPhys.add(p);
        }
        if (halfPhys.isEmpty()) return null;

        InitCandidate fullCand = solveCandidateForHalfPhys(
                oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                halfDemands, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm, timeLimitSeconds,
                halfPhys, false, subSolver, deadlineNanos);
        if (fullCand == null) {
            return null;
        }
        boolean skipLe4OnLargeFastHint = subSolver.roundScale() < 0.99 && nOrd > 28;
        boolean skipLe4OnHugeHighs = subSolver.roundScale() >= 0.99 && halfPhys.size() > 15_000;
        if (!tryCompactLe4Seed || skipLe4OnLargeFastHint || skipLe4OnHugeHighs
                || remainingMs(deadlineNanos) <= SAFE_FINALIZE_RESERVE_MS + 5_000L) {
            return fullCand;
        }

        List<PhysPat> halfPhysLe4 = new ArrayList<>(halfPhys.size());
        for (PhysPat p : halfPhys) {
            if (p.wIdx.length <= 4) {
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
        long le4Dl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 1_500L, 12_000L);
        InitCandidate le4Cand = null;
        try {
            le4Cand = solveCandidateForHalfPhys(
                    oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                    halfDemands, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm, timeLimitSeconds,
                    halfPhysLe4, true, subSolver, le4Dl);
        } catch (RuntimeException ex) {
            ComputationCancellation.check();
            if (!isTimeoutOrBudgetExhausted(ex, le4Dl, 0L)
                    && !isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                throw ex;
            }
        }
        if (le4Cand == null) {
            emitProfile("3d.简洁子池融合PK", tPkStart, "le4=infeasible_or_timeout,winner=full");
            return fullCand;
        }

        boolean pickLe4;
        if (subSolver.roundScale() >= 0.99 && nOrd > 28) {
            ScoreTuple fs = fullCand.rankScore();
            ScoreTuple ls = le4Cand.rankScore();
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
        InitCandidate winner = pickLe4 ? le4Cand : fullCand;
        emitProfile("3d.简洁子池分池PK", tPkStart,
                "fullScore=" + fullCand.rankScore() + ",le4Score=" + le4Cand.rankScore()
                        + ",winner=" + (pickLe4 ? "le4" : "full") + ",cands=" + winner.archive().size());
        return winner;
    }

    private static InitCandidate solveCandidateForHalfPhys(
            List<SeqUse> oddUses,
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
            List<PhysPat> halfPhys,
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
        for (SeqUse ou : oddUses) oddPhysSigs.add(ou.key().physSig);
        Map<PhysPat, Integer> physSeedSol;
        Map<SeqKey, Integer> halfGreedy;
        Set<SeqKey> altGreedyKeys = new TreeSet<>();
        long tInitGen;
        if (fastHintSolver || (nOrd <= 28 && !smallTightHighs)) {
            physSeedSol = solveHalfSpacePhysSeed(halfPhys, halfDemByW, halfCars, m, subSolver, deadlineNanos);
            if (physSeedSol == null || physSeedSol.isEmpty()) return null;
            tInitGen = System.nanoTime();
            halfGreedy = greedyAssignPhys(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);
        } else if (moderateHighs || smallTightHighs) {
            // 中等宽幅区间（ma <= 32, |P| <= 15,000）：多起点紧致池 + set-cover 紧 MIP（实测 53 单 21/24、86 单 phys=21、T29-50=25）
            physSeedSol = solveHalfSpacePhysSeedTightHighs(
                    halfPhys, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm,
                    m, timeLimitSeconds, subSolver, deadlineNanos);
            if (physSeedSol == null || physSeedSol.isEmpty()) return null;
            tInitGen = System.nanoTime();
            Map<SeqKey, Integer> gAligned = greedyAssignPhysAligned(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);
            if (nOrd >= 70) {
                Map<SeqKey, Integer> gOrig = greedyAssignPhys(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);
                ScoreTuple sAligned = evaluateLifted(oddUses, gAligned);
                ScoreTuple sOrig = evaluateLifted(oddUses, gOrig);
                halfGreedy = sOrig.compareTo(sAligned) < 0 ? gOrig : gAligned;
                altGreedyKeys.addAll(gOrig.keySet());
                altGreedyKeys.addAll(gAligned.keySet());
            } else {
                halfGreedy = gAligned;
            }
        } else {
            // 小规模（nOrd <= 28）或高维大空间（|P| > 15,000）：轻量化单/双物理种子（100% 确定性，110 单 38/63、T29-85(d5) 29 组）
            List<Map<PhysPat, Integer>> physSeeds = solveHalfSpacePhysSeedsLeanHighs(
                    halfPhys, halfDemByW, halfCars, totalHalfWidthArea, maxWidthMm,
                    m, nOrd, timeLimitSeconds, oddPhysSigs, subSolver, deadlineNanos);
            if (physSeeds.isEmpty()) return null;
            tInitGen = System.nanoTime();
            physSeedSol = null;
            halfGreedy = null;
            long bestSeedRank = Long.MAX_VALUE;
            ScoreTuple bestSeedScore = null;
            for (Map<PhysPat, Integer> seed : physSeeds) {
                Map<SeqKey, Integer> gOrig = greedyAssignPhys(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, seed);
                Map<SeqKey, Integer> gAligned = greedyAssignPhysAligned(nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, seed);
                ScoreTuple sOrig = evaluateLifted(oddUses, gOrig);
                ScoreTuple sAligned = evaluateLifted(oddUses, gAligned);
                Map<SeqKey, Integer> gBest = sAligned.compareTo(sOrig) < 0 ? gAligned : gOrig;
                ScoreTuple sBest = sAligned.compareTo(sOrig) < 0 ? sAligned : sOrig;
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

        Set<SeqKey> cands = new TreeSet<>(halfGreedy.keySet());
        cands.addAll(altGreedyKeys);
        Set<SeqKey> mixedArchiveExtras = new TreeSet<>();
        for (SeqUse ou : oddUses) {
            if (ou.key().cap(halfDemands, halfCars) >= 1) cands.add(ou.key());
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] hByW = new List[m];
        for (int i = 0; i < m; i++) hByW[i] = new ArrayList<>();
        for (int i = 0; i < nOrd; i++) {
            if (halfDemands[i] > 0) hByW[orderWIdx[i]].add(i);
        }
        for (PhysPat pat : physSeedSol.keySet()) {
            List<List<Integer>> perW = new ArrayList<>(pat.wIdx.length);
            boolean pok = true;
            for (int k = 0; k < pat.wIdx.length; k++) {
                int wi = pat.wIdx[k], c = pat.cnts[k];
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
                List<SeqKey> generated = new ArrayList<>();
                enumerateSeqCombos(pat, perW, 0, new HashMap<>(), generated, orderWidths, orderWIdx, 100);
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
                addBatchAlignedInitCands(pat, hByW, halfDemands, halfCars, orderWidths, orderWIdx,
                        cands, pureInitOnly ? mixedArchiveExtras : cands);
            }
        }

        int initMaxCols = fastHintSolver
                ? 340
                : (moderateHighs ? (nOrd >= 70 ? 190 : 320) : (massiveHighs ? 230 : 260));
        List<SeqKey> candList = (fastHintSolver || nOrd <= 28)
                ? trimInitCands(cands, halfGreedy.keySet(), oddUses, halfDemands, halfCars, initMaxCols)
                : trimInitCandsHighs(cands, halfGreedy.keySet(), oddUses, halfDemands, halfCars, initMaxCols);
        long initSubDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, moderateHighs ? 12_500L : 8_500L);
        int initNodeLim = (fastHintSolver || nOrd <= 28)
                ? 10
                : (timeLimitSeconds <= 15 ? 6 : (moderateHighs ? (nOrd >= 70 ? 10 : 16) : 6));
        Map<SeqKey, Integer> half2Var = null;
        try {
            half2Var = solveHalfSpaceMip(
                    halfDemands, halfCars, candList, Set.of(), sortedEntries(halfGreedy),
                    false, initNodeLim,
                    moderateHighs ? 12_000L : (fastHintSolver ? 8_000L : 6_500L), halfGreedy.size(), 30.0, 0.0, subSolver, initSubDl);
        } catch (RuntimeException ex) {
            ComputationCancellation.check();
            if (!isTimeoutOrBudgetExhausted(ex, initSubDl, 0L)
                    && !isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                throw ex;
            }
        }
        Map<SeqKey, Integer> chosenHalf = (half2Var != null && !half2Var.isEmpty() && half2Var.size() <= halfGreedy.size())
                ? half2Var : halfGreedy;
        cands.addAll(mixedArchiveExtras);

        ScoreTuple score = evaluateLifted(oddUses, chosenHalf);
        emitProfile("3c.初始候选生成", tInitGen, "greedyGrp=" + halfGreedy.size() + ",cands=" + candList.size()
                + ",mipGrp=" + (half2Var == null ? -1 : half2Var.size()) + ",score=" + score + ",candTotalMs=" + ((System.nanoTime() - tCandStart) / 1_000_000L));
        return new InitCandidate(score, oddUses, halfDemands, halfCars, chosenHalf, cands, useLe4Pool);
    }

    private static Map<PhysPat, Integer> solveHalfSpacePhysSeed(
            List<PhysPat> halfPhys,
            int[] halfDemByW,
            int halfCars,
            int m,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int nFull = halfPhys.size();
        // Compact LP matrix on active widths
        List<Integer> activeW = new ArrayList<>();
        int[] wiToRow = new int[m];
        Arrays.fill(wiToRow, -1);
        for (int i = 0; i < m; i++) {
            if (halfDemByW[i] > 0) {
                wiToRow[i] = activeW.size();
                activeW.add(i);
            }
        }
        int ma = activeW.size();
        int[] caps = new int[nFull];
        int nnz = 0;
        for (int j = 0; j < nFull; j++) {
            PhysPat p = halfPhys.get(j);
            int cap = halfCars;
            for (int k = 0; k < p.wIdx.length; k++) {
                cap = Math.min(cap, halfDemByW[p.wIdx[k]] / p.cnts[k]);
                nnz++;
            }
            caps[j] = cap;
        }
        int[] colPtr = new int[nFull + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int ptr = 0;
        for (int j = 0; j < nFull; j++) {
            colPtr[j] = ptr;
            PhysPat p = halfPhys.get(j);
            for (int k = 0; k < p.wIdx.length; k++) {
                rowIdx[ptr] = wiToRow[p.wIdx[k]];
                rowVal[ptr] = p.cnts[k];
                ptr++;
            }
        }
        colPtr[nFull] = ptr;

        HsSprSubSolver.RowSense[] lpSense = new HsSprSubSolver.RowSense[ma];
        Arrays.fill(lpSense, HsSprSubSolver.RowSense.EQ);
        double[] lpRhs = new double[ma];
        for (int r = 0; r < ma; r++) lpRhs[r] = halfDemByW[activeW.get(r)];
        double[] ones = new double[nFull];
        Arrays.fill(ones, 1.0);
        double[] lb = new double[nFull];
        double[] ub = new double[nFull];
        for (int j = 0; j < nFull; j++) ub[j] = caps[j];

        long tIrl1 = System.nanoTime();
        HsSprSubSolver.LpResult lp0 = subSolver.solveLp(
                new HsSprSubSolver.LpModel(nFull, ma, ones, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                deadlineNanos);
        if (!lp0.feasible() || Math.ceil(lp0.objective() - EPS) > halfCars) {
            emitProfile("3a.IR-L1稀疏列选取", tIrl1, "feasible=false,nFull=" + nFull);
            return null;
        }

        List<Integer> poolIndices;
        if (nFull <= PHYS_SEED_POOL_CAP) {
            poolIndices = new ArrayList<>(nFull);
            for (int j = 0; j < nFull; j++) poolIndices.add(j);
        } else {
            Set<Integer> chosen = new TreeSet<>();
            for (int j = 0; j < nFull; j++) {
                if (lp0.values()[j] > 1e-6) chosen.add(j);
            }
            double[] xPrev = lp0.values();
            SplittableRandom rng = new SplittableRandom(99L);
            for (int rnd = 0; rnd < 3; rnd++) {
                double[] weights = new double[nFull];
                for (int j = 0; j < nFull; j++) {
                    weights[j] = rnd < 2
                            ? (1.0 / (xPrev[j] + 0.3)) / (caps[j] + 1.0)
                            : (1.0 + 0.15 * rng.nextDouble()) / Math.pow(Math.max(caps[j], 1.0), 0.3);
                }
                HsSprSubSolver.LpResult rl = subSolver.solveLp(
                        new HsSprSubSolver.LpModel(nFull, ma, weights, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                        deadlineNanos);
                if (rl.feasible()) {
                    xPrev = rl.values();
                    for (int j = 0; j < nFull; j++) {
                        if (xPrev[j] > 1e-6) chosen.add(j);
                    }
                }
            }
            if (chosen.size() < PHYS_SEED_POOL_CAP) {
                List<int[]> extras = new ArrayList<>();
                for (int j = 0; j < nFull; j++) {
                    if (!chosen.contains(j)) {
                        int sc = halfPhys.get(j).totalWidth + Math.min(caps[j], 30) * 5;
                        extras.add(new int[]{sc, j});
                    }
                }
                extras.sort((a, b) -> Integer.compare(b[0], a[0]));
                int need = Math.min(extras.size(), PHYS_SEED_POOL_CAP - chosen.size());
                for (int i = 0; i < need; i++) chosen.add(extras.get(i)[1]);
            }
            poolIndices = new ArrayList<>(chosen);
        }
        emitProfile("3a.IR-L1稀疏列选取", tIrl1, "nFull=" + nFull + ",pool=" + poolIndices.size());

        // 解物理种子 min sum y_p
        long tSeedMip = System.nanoTime();
        int k = poolIndices.size();
        int nVars = 2 * k;
        int nRows = ma + 1 + k;
        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[nRows];
        double[] rhs = new double[nRows];
        for (int r = 0; r < ma; r++) {
            sense[r] = HsSprSubSolver.RowSense.EQ;
            rhs[r] = lpRhs[r];
        }
        sense[ma] = HsSprSubSolver.RowSense.EQ;
        rhs[ma] = halfCars;
        for (int j = 0; j < k; j++) {
            sense[ma + 1 + j] = HsSprSubSolver.RowSense.LE;
            rhs[ma + 1 + j] = 0.0;
        }

        int mNnz = 2 * k; // x_j + x_j<=cap*y_j
        for (int j = 0; j < k; j++) {
            int orig = poolIndices.get(j);
            mNnz += (colPtr[orig + 1] - colPtr[orig]) + 1;
        }
        int[] mColPtr = new int[nVars + 1];
        int[] mRowIdx = new int[mNnz];
        double[] mRowVal = new double[mNnz];
        int mPtr = 0;
        for (int j = 0; j < k; j++) {
            mColPtr[j] = mPtr;
            int orig = poolIndices.get(j);
            for (int e = colPtr[orig]; e < colPtr[orig + 1]; e++) {
                mRowIdx[mPtr] = rowIdx[e];
                mRowVal[mPtr] = rowVal[e];
                mPtr++;
            }
            mRowIdx[mPtr] = ma;
            mRowVal[mPtr] = 1.0;
            mPtr++;
            mRowIdx[mPtr] = ma + 1 + j;
            mRowVal[mPtr] = 1.0;
            mPtr++;
        }
        for (int j = 0; j < k; j++) {
            mColPtr[k + j] = mPtr;
            mRowIdx[mPtr] = ma + 1 + j;
            mRowVal[mPtr] = -caps[poolIndices.get(j)];
            mPtr++;
        }
        mColPtr[nVars] = mPtr;

        double[] mObj = new double[nVars];
        double[] mLb = new double[nVars];
        double[] mUb = new double[nVars];
        boolean[] mInteg = new boolean[nVars];
        Arrays.fill(mInteg, true);
        double tieStep = (subSolver.roundScale() < 0.99 && ma >= 25 && ma < 35 && k > 0)
                ? Math.min(5e-6, 0.25 / (Math.max(1.0, Math.min(halfCars, 80)) * k))
                : 0.0;
        for (int j = 0; j < k; j++) {
            mUb[j] = caps[poolIndices.get(j)];
            mObj[k + j] = 1.0 + j * tieStep;
            mUb[k + j] = 1.0;
        }

        int seedNodeLim = 8;
        HsSprSubSolver.MipResult res = subSolver.solveMip(
                new HsSprSubSolver.MipModel(nVars, nRows, mObj, mLb, mUb, mInteg, sense, rhs,
                        mColPtr, mRowIdx, mRowVal, null, seedNodeLim, 9_000L),
                deadlineNanos);
        if (!res.feasible()) {
            emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=false,k=" + k);
            return null;
        }
        Map<PhysPat, Integer> sol = new LinkedHashMap<>();
        for (int j = 0; j < k; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) {
                sol.put(halfPhys.get(poolIndices.get(j)), val);
            }
        }
        emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=true,k=" + k + ",physPats=" + sol.size());
        return sol;
    }

    /**
     * HiGHS 中等宽幅区间（{@code |P| <= 15,000}）紧致物理种子求解器（100% 确定性）：
     * 施加精确余量上界 {@code u_slk} + 含 {@code sum(x)==halfCars} 多起点 IR-L1 紧致池（{@code k <= 260}）
     * + {@code x_j >= y_j} 与宽幅集合覆盖割平面（{@code nl=60}，{@code timeLimit=15s} 保证节点上限终止）。
     */
    private static Map<PhysPat, Integer> solveHalfSpacePhysSeedTightHighs(
            List<PhysPat> halfPhys,
            int[] halfDemByW,
            int halfCars,
            long totalHalfWidthArea,
            int maxWidthMm,
            int m,
            int timeLimitSeconds,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<Integer> activeW = new ArrayList<>();
        int[] wiToRow = new int[m];
        Arrays.fill(wiToRow, -1);
        for (int i = 0; i < m; i++) {
            if (halfDemByW[i] > 0) {
                wiToRow[i] = activeW.size();
                activeW.add(i);
            }
        }
        int ma = activeW.size();
        int maxPatW = maxWidthMm;
        for (PhysPat p : halfPhys) {
            if (p.totalWidth > maxPatW) maxPatW = p.totalWidth;
        }
        long sHalf = (long) halfCars * maxPatW - totalHalfWidthArea;
        if (sHalf < 0L) return null;

        List<PhysPat> validPhys = new ArrayList<>(halfPhys.size());
        int[] rawCaps = new int[halfPhys.size()];
        int validNnz = 0;
        for (PhysPat p : halfPhys) {
            int cap = halfCars;
            for (int k = 0; k < p.wIdx.length; k++) {
                cap = Math.min(cap, halfDemByW[p.wIdx[k]] / p.cnts[k]);
            }
            int sp = maxPatW - p.totalWidth;
            if (sp > 0) {
                long uSlk = sHalf / sp;
                if (uSlk < cap) cap = (int) uSlk;
            }
            if (cap >= 1) {
                rawCaps[validPhys.size()] = cap;
                validPhys.add(p);
                validNnz += p.wIdx.length + 1;
            }
        }
        int nValid = validPhys.size();
        if (nValid == 0) return null;
        int[] caps = Arrays.copyOf(rawCaps, nValid);

        int[] colPtr = new int[nValid + 1];
        int[] rowIdx = new int[validNnz];
        double[] rowVal = new double[validNnz];
        int ptr = 0;
        for (int j = 0; j < nValid; j++) {
            colPtr[j] = ptr;
            PhysPat p = validPhys.get(j);
            for (int k = 0; k < p.wIdx.length; k++) {
                rowIdx[ptr] = wiToRow[p.wIdx[k]];
                rowVal[ptr] = p.cnts[k];
                ptr++;
            }
            rowIdx[ptr] = ma;
            rowVal[ptr] = 1.0;
            ptr++;
        }
        colPtr[nValid] = ptr;

        int lpRows = ma + 1;
        HsSprSubSolver.RowSense[] lpSense = new HsSprSubSolver.RowSense[lpRows];
        Arrays.fill(lpSense, HsSprSubSolver.RowSense.EQ);
        double[] lpRhs = new double[lpRows];
        for (int r = 0; r < ma; r++) lpRhs[r] = halfDemByW[activeW.get(r)];
        lpRhs[ma] = halfCars;
        double[] lb = new double[nValid];
        double[] ub = new double[nValid];
        double[] invU = new double[nValid];
        double[] slackPen = new double[nValid];
        double[] distinct = new double[nValid];
        double[] exactHits = new double[nValid];
        double[] maxRatio = new double[nValid];
        double avgSlack = Math.max(1.0, (double) sHalf / Math.max(1, halfCars));
        for (int j = 0; j < nValid; j++) {
            PhysPat p = validPhys.get(j);
            int u = caps[j];
            ub[j] = u;
            invU[j] = 1.0 / u;
            int sp = maxPatW - p.totalWidth;
            slackPen[j] = 1.0 + sp / (avgSlack * 4.0 + 10.0);
            distinct[j] = p.wIdx.length;
            int hits = 0;
            double ratio = 0.0;
            for (int k = 0; k < p.wIdx.length; k++) {
                int dem = halfDemByW[p.wIdx[k]];
                int prod = p.cnts[k] * u;
                if (prod == dem) hits++;
                ratio += (double) prod / Math.max(1, dem);
            }
            exactHits[j] = hits;
            maxRatio[j] = ratio;
        }

        long tIrl1 = System.nanoTime();
        HsSprSubSolver.LpResult lp0 = subSolver.solveLp(
                new HsSprSubSolver.LpModel(nValid, lpRows, invU, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                deadlineNanos);
        if (!lp0.feasible()) {
            emitProfile("3a.IR-L1稀疏列选取", tIrl1, "feasible=false,nValid=" + nValid);
            return null;
        }

        int targetPoolCap = nValid <= 400 ? nValid : 260;
        List<Integer> poolIndices;
        double[] colScore = new double[nValid];
        int[] colHits = new int[nValid];
        Set<Integer> finalSupp = new HashSet<>();
        Set<Integer> allSupp = new HashSet<>();
        if (nValid <= targetPoolCap) {
            poolIndices = rangeList(nValid);
        } else {
            double[] x0 = lp0.values();
            for (int j = 0; j < nValid; j++) {
                if (x0[j] > 1e-6) {
                    allSupp.add(j);
                    finalSupp.add(j);
                    colHits[j]++;
                    colScore[j] += 3.0 + 2.0 * (x0[j] / caps[j]);
                }
            }
            SplittableRandom rng = new SplittableRandom(20260417L);
            boolean tightBudget = timeLimitSeconds <= 15;
            int numStarts = tightBudget ? 1 : 3;
            double[] epsList = new double[]{0.4, 0.05};
            {
                double[] w = new double[nValid];
                for (int j = 0; j < nValid; j++) w[j] = 1.0 / (x0[j] + 0.08);
                HsSprSubSolver.LpResult rl = subSolver.solveLp(
                        new HsSprSubSolver.LpModel(nValid, lpRows, w, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                        deadlineNanos);
                if (rl.feasible()) {
                    double[] x = rl.values();
                    for (int j = 0; j < nValid; j++) {
                        if (x[j] > 1e-6) {
                            allSupp.add(j);
                            finalSupp.add(j);
                            colHits[j]++;
                            colScore[j] += 3.0 + 2.0 * (x[j] / caps[j]);
                        }
                    }
                }
            }
            for (int st = 0; st < numStarts; st++) {
                double[] w = new double[nValid];
                for (int j = 0; j < nValid; j++) {
                    if (st == 0) {
                        w[j] = slackPen[j] / (caps[j] * (1.0 + 0.45 * distinct[j]));
                    } else if (st == 1) {
                        w[j] = 1.0 / (caps[j] * (1.0 + 0.6 * exactHits[j] + 0.35 * maxRatio[j]));
                    } else {
                        w[j] = (1.0 / Math.pow(caps[j], 0.75)) / (1.0 + 0.35 * distinct[j] + 0.2 * rng.nextDouble());
                    }
                }
                double[] prevX = null;
                for (int ei = 0; ei < epsList.length; ei++) {
                    HsSprSubSolver.LpResult rl = subSolver.solveLp(
                            new HsSprSubSolver.LpModel(nValid, lpRows, w, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                            deadlineNanos);
                    if (!rl.feasible()) break;
                    double[] x = rl.values();
                    boolean isLast = (ei == epsList.length - 1);
                    double maxDiff = 0.0;
                    for (int j = 0; j < nValid; j++) {
                        if (x[j] > 1e-6) {
                            allSupp.add(j);
                            colHits[j]++;
                            colScore[j] += (isLast ? 3.0 : 1.0) + 2.0 * (x[j] / caps[j]);
                            if (isLast) finalSupp.add(j);
                        }
                        if (prevX != null) {
                            double d = Math.abs(x[j] - prevX[j]);
                            if (d > maxDiff) maxDiff = d;
                        }
                    }
                    if (prevX != null && maxDiff < 1e-5) {
                        for (int j = 0; j < nValid; j++) {
                            if (x[j] > 1e-6) finalSupp.add(j);
                        }
                        break;
                    }
                    prevX = x;
                    double eps = epsList[ei];
                    for (int j = 0; j < nValid; j++) w[j] = 1.0 / (x[j] + eps);
                }
            }
            if (!tightBudget) {
                double[] wDiv = new double[nValid];
                for (int j = 0; j < nValid; j++) {
                    wDiv[j] = invU[j] * (1.0 + 2.0 * colHits[j]) * (1.0 + 0.25 * rng.nextDouble());
                }
                for (int ds = 0; ds < 2; ds++) {
                    HsSprSubSolver.LpResult rl = subSolver.solveLp(
                            new HsSprSubSolver.LpModel(nValid, lpRows, wDiv, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                            deadlineNanos);
                    if (!rl.feasible()) break;
                    double[] x = rl.values();
                    for (int j = 0; j < nValid; j++) {
                        if (x[j] > 1e-6) {
                            allSupp.add(j);
                            finalSupp.add(j);
                            colHits[j]++;
                            colScore[j] += 2.0 + (x[j] / caps[j]);
                        }
                    }
                    for (int j = 0; j < nValid; j++) wDiv[j] = 1.0 / (x[j] + 0.1);
                }
            }
            poolIndices = pickTightPhysPool(nValid, targetPoolCap, finalSupp, allSupp, colScore, caps, exactHits, maxRatio, distinct, slackPen);
        }
        emitProfile("3a.IR-L1稀疏列选取", tIrl1, "nFull=" + halfPhys.size() + ",nValid=" + nValid + ",supp=" + allSupp.size() + ",pool=" + poolIndices.size());

        int seedNodeLim = timeLimitSeconds <= 15 ? 15 : 60;
        Map<PhysPat, Integer> sol = solveTightPhysSeedMip(
                validPhys, poolIndices, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                seedNodeLim, 15_000L, subSolver, deadlineNanos);
        if (sol == null && nValid > poolIndices.size()) {
            List<Integer> wider = pickTightPhysPool(
                    nValid, Math.min(nValid, 550), finalSupp, allSupp, colScore, caps, exactHits, maxRatio, distinct, slackPen);
            sol = solveTightPhysSeedMip(
                    validPhys, wider, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                    20, 15_000L, subSolver, deadlineNanos);
        }
        return sol;
    }

    private static List<Integer> pickTightPhysPool(
            int nValid,
            int poolLimit,
            Set<Integer> finalSupp,
            Set<Integer> allSupp,
            double[] colScore,
            int[] caps,
            double[] exactHits,
            double[] maxRatio,
            double[] distinct,
            double[] slackPen
    ) {
        Set<Integer> sel = new TreeSet<>();
        List<Integer> suppList = new ArrayList<>(allSupp);
        suppList.sort((a, b) -> {
            int c = Integer.compare(finalSupp.contains(b) ? 1 : 0, finalSupp.contains(a) ? 1 : 0);
            if (c != 0) return c;
            c = Double.compare(colScore[b], colScore[a]);
            if (c != 0) return c;
            c = Integer.compare(caps[b], caps[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        for (int idx : suppList) {
            if (sel.size() >= poolLimit) break;
            sel.add(idx);
        }
        if (sel.size() < poolLimit) {
            record RemItem(double score, int idx) {}
            List<RemItem> rem = new ArrayList<>(nValid - sel.size());
            for (int j = 0; j < nValid; j++) {
                if (!sel.contains(j)) {
                    double sc = (2.0 * exactHits[j] + maxRatio[j] + 0.2 * distinct[j]) / slackPen[j];
                    rem.add(new RemItem(sc, j));
                }
            }
            rem.sort((a, b) -> {
                int c = Double.compare(b.score, a.score);
                return c != 0 ? c : Integer.compare(a.idx, b.idx);
            });
            int need = Math.min(rem.size(), poolLimit - sel.size());
            for (int i = 0; i < need; i++) sel.add(rem.get(i).idx);
        }
        return new ArrayList<>(sel);
    }

    private static Map<PhysPat, Integer> solveTightPhysSeedMip(
            List<PhysPat> validPhys,
            List<Integer> poolIndices,
            int[] caps,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            double[] lpRhs,
            int ma,
            int halfCars,
            int seedNodeLim,
            long timeLimitMs,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        long tSeedMip = System.nanoTime();
        int k = poolIndices.size();
        int nVars = 2 * k;
        int nRows = ma + 1 + 2 * k + ma;
        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[nRows];
        double[] rhs = new double[nRows];
        for (int r = 0; r < ma; r++) {
            sense[r] = HsSprSubSolver.RowSense.EQ;
            rhs[r] = lpRhs[r];
        }
        sense[ma] = HsSprSubSolver.RowSense.EQ;
        rhs[ma] = halfCars;
        int linkBase = ma + 1;
        for (int j = 0; j < k; j++) {
            sense[linkBase + 2 * j] = HsSprSubSolver.RowSense.LE;
            rhs[linkBase + 2 * j] = 0.0;
            sense[linkBase + 2 * j + 1] = HsSprSubSolver.RowSense.GE;
            rhs[linkBase + 2 * j + 1] = 0.0;
        }
        int covBase = linkBase + 2 * k;
        for (int r = 0; r < ma; r++) {
            sense[covBase + r] = HsSprSubSolver.RowSense.GE;
            rhs[covBase + r] = 1.0;
        }

        int mNnz = 0;
        for (int j = 0; j < k; j++) {
            int orig = poolIndices.get(j);
            int wCount = (colPtr[orig + 1] - colPtr[orig]) - 1;
            mNnz += 2 * wCount + 5;
        }
        int[] mColPtr = new int[nVars + 1];
        int[] mRowIdx = new int[mNnz];
        double[] mRowVal = new double[mNnz];
        int mPtr = 0;
        for (int j = 0; j < k; j++) {
            mColPtr[j] = mPtr;
            int orig = poolIndices.get(j);
            for (int e = colPtr[orig]; e < colPtr[orig + 1]; e++) {
                mRowIdx[mPtr] = rowIdx[e];
                mRowVal[mPtr] = rowVal[e];
                mPtr++;
            }
            mRowIdx[mPtr] = linkBase + 2 * j;
            mRowVal[mPtr] = 1.0;
            mPtr++;
            mRowIdx[mPtr] = linkBase + 2 * j + 1;
            mRowVal[mPtr] = 1.0;
            mPtr++;
        }
        for (int j = 0; j < k; j++) {
            mColPtr[k + j] = mPtr;
            int orig = poolIndices.get(j);
            mRowIdx[mPtr] = linkBase + 2 * j;
            mRowVal[mPtr] = -caps[orig];
            mPtr++;
            mRowIdx[mPtr] = linkBase + 2 * j + 1;
            mRowVal[mPtr] = -1.0;
            mPtr++;
            for (int e = colPtr[orig]; e < colPtr[orig + 1] - 1; e++) {
                mRowIdx[mPtr] = covBase + rowIdx[e];
                mRowVal[mPtr] = 1.0;
                mPtr++;
            }
        }
        mColPtr[nVars] = mPtr;

        double[] mObj = new double[nVars];
        double[] mLb = new double[nVars];
        double[] mUb = new double[nVars];
        boolean[] mInteg = new boolean[nVars];
        Arrays.fill(mInteg, true);
        for (int j = 0; j < k; j++) {
            mUb[j] = caps[poolIndices.get(j)];
            mObj[k + j] = 1.0 + j * 1e-7;
            mUb[k + j] = 1.0;
        }

        HsSprSubSolver.MipResult res = subSolver.solveMip(
                new HsSprSubSolver.MipModel(nVars, nRows, mObj, mLb, mUb, mInteg, sense, rhs,
                        mColPtr, mRowIdx, mRowVal, null, seedNodeLim, timeLimitMs),
                deadlineNanos);
        if (!res.feasible()) {
            emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=false,k=" + k + ",nl=" + seedNodeLim);
            return null;
        }
        Map<PhysPat, Integer> sol = new LinkedHashMap<>();
        for (int j = 0; j < k; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) {
                sol.put(validPhys.get(poolIndices.get(j)), val);
            }
        }
        emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=true,k=" + k + ",nl=" + seedNodeLim + ",physPats=" + sol.size());
        return sol;
    }

    /**
     * HiGHS 小规模（{@code nOrd <= 28}）及高维大空间（{@code |P| > 15,000}）轻量多物理种子求解器（100% 确定性）：
     * 仅 5 次含 {@code sum(x) == halfCars} 的 IR-L1 稀疏发现 + 2 组互补轻量化 MIP 种子（紧致池+奇数基复用 vs 宽均衡池+纯单位权重）。
     */
    private static List<Map<PhysPat, Integer>> solveHalfSpacePhysSeedsLeanHighs(
            List<PhysPat> halfPhys,
            int[] halfDemByW,
            int halfCars,
            long totalHalfWidthArea,
            int maxWidthMm,
            int m,
            int nOrd,
            int timeLimitSeconds,
            Set<String> oddPhysSigs,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<Integer> activeW = new ArrayList<>();
        int[] wiToRow = new int[m];
        Arrays.fill(wiToRow, -1);
        for (int i = 0; i < m; i++) {
            if (halfDemByW[i] > 0) {
                wiToRow[i] = activeW.size();
                activeW.add(i);
            }
        }
        int ma = activeW.size();
        int maxPatW = maxWidthMm;
        for (PhysPat p : halfPhys) {
            if (p.totalWidth > maxPatW) maxPatW = p.totalWidth;
        }
        long sHalf = (long) halfCars * maxPatW - totalHalfWidthArea;
        if (sHalf < 0L) return List.of();

        List<PhysPat> validPhys = new ArrayList<>(halfPhys.size());
        int[] rawCaps = new int[halfPhys.size()];
        int validNnz = 0;
        for (PhysPat p : halfPhys) {
            int cap = halfCars;
            for (int k = 0; k < p.wIdx.length; k++) {
                cap = Math.min(cap, halfDemByW[p.wIdx[k]] / p.cnts[k]);
            }
            int sp = maxPatW - p.totalWidth;
            if (sp > 0) {
                long uSlk = sHalf / sp;
                if (uSlk < cap) cap = (int) uSlk;
            }
            if (cap >= 1) {
                rawCaps[validPhys.size()] = cap;
                validPhys.add(p);
                validNnz += p.wIdx.length + 1;
            }
        }
        int nValid = validPhys.size();
        if (nValid == 0) return List.of();
        int[] caps = Arrays.copyOf(rawCaps, nValid);

        int[] colPtr = new int[nValid + 1];
        int[] rowIdx = new int[validNnz];
        double[] rowVal = new double[validNnz];
        int ptr = 0;
        for (int j = 0; j < nValid; j++) {
            colPtr[j] = ptr;
            PhysPat p = validPhys.get(j);
            for (int k = 0; k < p.wIdx.length; k++) {
                rowIdx[ptr] = wiToRow[p.wIdx[k]];
                rowVal[ptr] = p.cnts[k];
                ptr++;
            }
            rowIdx[ptr] = ma;
            rowVal[ptr] = 1.0;
            ptr++;
        }
        colPtr[nValid] = ptr;

        int lpRows = ma + 1;
        HsSprSubSolver.RowSense[] lpSense = new HsSprSubSolver.RowSense[lpRows];
        Arrays.fill(lpSense, HsSprSubSolver.RowSense.EQ);
        double[] lpRhs = new double[lpRows];
        for (int r = 0; r < ma; r++) lpRhs[r] = halfDemByW[activeW.get(r)];
        lpRhs[ma] = halfCars;
        double[] lb = new double[nValid];
        double[] ub = new double[nValid];
        double[] invU = new double[nValid];
        double[] slackPen = new double[nValid];
        double[] distinct = new double[nValid];
        Set<Integer> mandatoryIdx = new TreeSet<>();
        double avgSlack = Math.max(1.0, (double) sHalf / Math.max(1, halfCars));
        for (int j = 0; j < nValid; j++) {
            PhysPat p = validPhys.get(j);
            int u = caps[j];
            ub[j] = u;
            invU[j] = 1.0 / (u + 1.0);
            if (oddPhysSigs.contains(p.sig)) {
                mandatoryIdx.add(j);
            }
            int sp = maxPatW - p.totalWidth;
            slackPen[j] = 1.0 + sp / (avgSlack * 4.0 + 10.0);
            distinct[j] = p.wIdx.length;
        }

        long tIrl1 = System.nanoTime();
        HsSprSubSolver.LpResult lp0 = subSolver.solveLp(
                new HsSprSubSolver.LpModel(nValid, lpRows, invU, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                deadlineNanos);
        if (!lp0.feasible()) {
            emitProfile("3a.IR-L1稀疏列选取", tIrl1, "feasible=false,nValid=" + nValid);
            return List.of();
        }

        boolean tightBudget = timeLimitSeconds <= 15;
        double[] colScore = new double[nValid];
        int[] colHits = new int[nValid];
        Set<Integer> finalSupp = new HashSet<>();
        Set<Integer> allSupp = new HashSet<>();
        if (nValid > 400) {
            double[] x0 = lp0.values();
            for (int j = 0; j < nValid; j++) {
                if (x0[j] > 1e-6) {
                    allSupp.add(j);
                    finalSupp.add(j);
                    colHits[j]++;
                    colScore[j] += 3.0 + 2.0 * (x0[j] / caps[j]);
                }
            }
            SplittableRandom rng = new SplittableRandom(20260417L);
            {
                double[] w = new double[nValid];
                for (int j = 0; j < nValid; j++) w[j] = (1.0 / (x0[j] + 0.3)) / (caps[j] + 1.0);
                HsSprSubSolver.LpResult rl = subSolver.solveLp(
                        new HsSprSubSolver.LpModel(nValid, lpRows, w, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                        deadlineNanos);
                if (rl.feasible()) {
                    double[] x = rl.values();
                    for (int j = 0; j < nValid; j++) {
                        if (x[j] > 1e-6) {
                            allSupp.add(j);
                            finalSupp.add(j);
                            colHits[j]++;
                            colScore[j] += 3.0 + 2.0 * (x[j] / caps[j]);
                        }
                    }
                }
            }
            {
                double[] w = new double[nValid];
                for (int j = 0; j < nValid; j++) w[j] = slackPen[j] / (caps[j] * (1.0 + 0.45 * distinct[j]));
                HsSprSubSolver.LpResult rl2 = subSolver.solveLp(
                        new HsSprSubSolver.LpModel(nValid, lpRows, w, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                        deadlineNanos);
                if (rl2.feasible()) {
                    double[] x2 = rl2.values();
                    for (int j = 0; j < nValid; j++) {
                        if (x2[j] > 1e-6) {
                            allSupp.add(j);
                            colHits[j]++;
                            colScore[j] += 1.5 + 2.0 * (x2[j] / caps[j]);
                        }
                    }
                    if (!tightBudget) {
                        for (int j = 0; j < nValid; j++) w[j] = 1.0 / (x2[j] + 0.08);
                        HsSprSubSolver.LpResult rl3 = subSolver.solveLp(
                                new HsSprSubSolver.LpModel(nValid, lpRows, w, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                                deadlineNanos);
                        if (rl3.feasible()) {
                            double[] x3 = rl3.values();
                            for (int j = 0; j < nValid; j++) {
                                if (x3[j] > 1e-6) {
                                    allSupp.add(j);
                                    finalSupp.add(j);
                                    colHits[j]++;
                                    colScore[j] += 3.0 + 2.0 * (x3[j] / caps[j]);
                                }
                            }
                        }
                    }
                }
            }
            if (!tightBudget) {
                double[] wDiv = new double[nValid];
                for (int j = 0; j < nValid; j++) {
                    wDiv[j] = invU[j] * (1.0 + 2.0 * colHits[j]) * (1.0 + 0.25 * rng.nextDouble());
                }
                HsSprSubSolver.LpResult rl4 = subSolver.solveLp(
                        new HsSprSubSolver.LpModel(nValid, lpRows, wDiv, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                        deadlineNanos);
                if (rl4.feasible()) {
                    double[] x4 = rl4.values();
                    for (int j = 0; j < nValid; j++) {
                        if (x4[j] > 1e-6) {
                            allSupp.add(j);
                            finalSupp.add(j);
                            colHits[j]++;
                            colScore[j] += 2.5 + (x4[j] / caps[j]);
                        }
                    }
                }
            }
        }

        int k1Cap = nValid <= 400 ? nValid : Math.min(nValid, Math.max(240, Math.min(360, ma * 9)));
        List<Integer> pool1 = nValid <= 400
                ? rangeList(nValid)
                : pickHighsPhysPool(validPhys, ma, wiToRow, nValid, k1Cap, mandatoryIdx, finalSupp, allSupp, colScore, caps);
        emitProfile("3a.IR-L1稀疏列选取", tIrl1, "nFull=" + halfPhys.size() + ",nValid=" + nValid + ",supp=" + allSupp.size() + ",pool1=" + pool1.size());

        List<Map<PhysPat, Integer>> seeds = new ArrayList<>(2);
        int nl1 = tightBudget ? 8 : (nOrd <= 28 ? 8 : 14);
        double wOdd1 = (nOrd > 28 && oddPhysSigs.size() >= 2) ? 0.25 : 1.0;
        Map<PhysPat, Integer> s1 = solveLeanPhysSeedMip(
                validPhys, pool1, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                oddPhysSigs, wOdd1, nl1, 15_000L, subSolver, deadlineNanos);
        if (s1 != null && !s1.isEmpty()) {
            seeds.add(s1);
        }

        if (!tightBudget && nOrd > 28 && nValid > 400) {
            int k2Cap = Math.min(nValid, Math.max(460, Math.min(680, ma * 15)));
            List<Integer> pool2 = pickHighsPhysPool(
                    validPhys, ma, wiToRow, nValid, k2Cap, mandatoryIdx, finalSupp, allSupp, colScore, caps);
            Map<PhysPat, Integer> s2 = solveLeanPhysSeedMip(
                    validPhys, pool2, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                    oddPhysSigs, 1.0, 10, 15_000L, subSolver, deadlineNanos);
            if (s2 != null && !s2.isEmpty()) {
                seeds.add(s2);
            }
        }
        if (seeds.isEmpty() && nValid > pool1.size()) {
            List<Integer> wider = pickHighsPhysPool(
                    validPhys, ma, wiToRow, nValid, Math.min(nValid, 800), mandatoryIdx, finalSupp, allSupp, colScore, caps);
            Map<PhysPat, Integer> sFb = solveLeanPhysSeedMip(
                    validPhys, wider, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                    oddPhysSigs, 1.0, 8, 15_000L, subSolver, deadlineNanos);
            if (sFb != null && !sFb.isEmpty()) {
                seeds.add(sFb);
            }
        }
        return seeds;
    }

    private static List<Integer> rangeList(int n) {
        List<Integer> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(i);
        return out;
    }

    private static List<Integer> pickHighsPhysPool(
            List<PhysPat> validPhys,
            int ma,
            int[] wiToRow,
            int nValid,
            int poolLimit,
            Set<Integer> mandatoryIdx,
            Set<Integer> finalSupp,
            Set<Integer> allSupp,
            double[] colScore,
            int[] caps
    ) {
        Set<Integer> sel = new TreeSet<>(mandatoryIdx);
        List<Integer> suppList = new ArrayList<>(allSupp);
        suppList.sort((a, b) -> {
            int c = Integer.compare(finalSupp.contains(b) ? 1 : 0, finalSupp.contains(a) ? 1 : 0);
            if (c != 0) return c;
            c = Double.compare(colScore[b], colScore[a]);
            if (c != 0) return c;
            c = Integer.compare(caps[b], caps[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        for (int idx : suppList) {
            if (sel.size() >= poolLimit) break;
            sel.add(idx);
        }
        if (sel.size() < poolLimit) {
            int[] widthCov = new int[ma];
            for (int idx : sel) {
                PhysPat p = validPhys.get(idx);
                for (int wi : p.wIdx) {
                    int r = wiToRow[wi];
                    if (r >= 0) widthCov[r]++;
                }
            }
            record RemItem(int score, int idx) {}
            List<RemItem> rem = new ArrayList<>(nValid - sel.size());
            for (int j = 0; j < nValid; j++) {
                if (!sel.contains(j)) {
                    PhysPat p = validPhys.get(j);
                    int sc = p.totalWidth + Math.min(caps[j], 30) * 6;
                    rem.add(new RemItem(sc, j));
                }
            }
            rem.sort((a, b) -> {
                int c = Integer.compare(b.score, a.score);
                return c != 0 ? c : Integer.compare(a.idx, b.idx);
            });
            for (RemItem it : rem) {
                if (sel.size() >= poolLimit) break;
                PhysPat p = validPhys.get(it.idx);
                boolean helpsStarved = false;
                for (int wi : p.wIdx) {
                    int r = wiToRow[wi];
                    if (r >= 0 && widthCov[r] < 4) {
                        helpsStarved = true;
                        break;
                    }
                }
                if (helpsStarved && sel.add(it.idx)) {
                    for (int wi : p.wIdx) {
                        int r = wiToRow[wi];
                        if (r >= 0) widthCov[r]++;
                    }
                }
            }
            for (RemItem it : rem) {
                if (sel.size() >= poolLimit) break;
                sel.add(it.idx);
            }
        }
        return new ArrayList<>(sel);
    }

    private static Map<PhysPat, Integer> solveLeanPhysSeedMip(
            List<PhysPat> validPhys,
            List<Integer> poolIndices,
            int[] caps,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            double[] lpRhs,
            int ma,
            int halfCars,
            Set<String> oddPhysSigs,
            double oddReuseWeight,
            int seedNodeLim,
            long timeLimitMs,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        long tSeedMip = System.nanoTime();
        int k = poolIndices.size();
        int nVars = 2 * k;
        int nRows = ma + 1 + k;
        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[nRows];
        double[] rhs = new double[nRows];
        for (int r = 0; r < ma; r++) {
            sense[r] = HsSprSubSolver.RowSense.EQ;
            rhs[r] = lpRhs[r];
        }
        sense[ma] = HsSprSubSolver.RowSense.EQ;
        rhs[ma] = halfCars;
        int linkBase = ma + 1;
        for (int j = 0; j < k; j++) {
            sense[linkBase + j] = HsSprSubSolver.RowSense.LE;
            rhs[linkBase + j] = 0.0;
        }

        int mNnz = 2 * k;
        for (int j = 0; j < k; j++) {
            int orig = poolIndices.get(j);
            mNnz += (colPtr[orig + 1] - colPtr[orig]);
        }
        int[] mColPtr = new int[nVars + 1];
        int[] mRowIdx = new int[mNnz];
        double[] mRowVal = new double[mNnz];
        int mPtr = 0;
        for (int j = 0; j < k; j++) {
            mColPtr[j] = mPtr;
            int orig = poolIndices.get(j);
            for (int e = colPtr[orig]; e < colPtr[orig + 1]; e++) {
                mRowIdx[mPtr] = rowIdx[e];
                mRowVal[mPtr] = rowVal[e];
                mPtr++;
            }
            mRowIdx[mPtr] = linkBase + j;
            mRowVal[mPtr] = 1.0;
            mPtr++;
        }
        for (int j = 0; j < k; j++) {
            mColPtr[k + j] = mPtr;
            int orig = poolIndices.get(j);
            mRowIdx[mPtr] = linkBase + j;
            mRowVal[mPtr] = -caps[orig];
            mPtr++;
        }
        mColPtr[nVars] = mPtr;

        double[] mObj = new double[nVars];
        double[] mLb = new double[nVars];
        double[] mUb = new double[nVars];
        boolean[] mInteg = new boolean[nVars];
        Arrays.fill(mInteg, true);
        for (int j = 0; j < k; j++) {
            int orig = poolIndices.get(j);
            PhysPat pat = validPhys.get(orig);
            mUb[j] = caps[orig];
            boolean reusedOddPhys = oddReuseWeight < 0.99 && oddPhysSigs.contains(pat.sig);
            mObj[k + j] = (reusedOddPhys ? oddReuseWeight : 1.0) + j * 1e-7;
            mUb[k + j] = 1.0;
        }

        HsSprSubSolver.MipResult res = subSolver.solveMip(
                new HsSprSubSolver.MipModel(nVars, nRows, mObj, mLb, mUb, mInteg, sense, rhs,
                        mColPtr, mRowIdx, mRowVal, null, seedNodeLim, timeLimitMs),
                deadlineNanos);
        if (!res.feasible()) {
            emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=false,k=" + k + ",nl=" + seedNodeLim);
            return null;
        }
        Map<PhysPat, Integer> sol = new LinkedHashMap<>();
        for (int j = 0; j < k; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) {
                sol.put(validPhys.get(poolIndices.get(j)), val);
            }
        }
        emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=true,k=" + k + ",nl=" + seedNodeLim + ",wOdd=" + oddReuseWeight + ",physPats=" + sol.size());
        return sol;
    }

    private static Map<SeqKey, Integer> greedyAssignPhys(
            int nOrd,
            int[] orderWidths,
            int[] origOrderDemands,
            int[] orderWIdx,
            int[] demands,
            int m,
            Map<PhysPat, Integer> physSol
    ) {
        int[] rem = demands.clone();
        @SuppressWarnings("unchecked")
        List<Integer>[] byWi = new List[m];
        for (int i = 0; i < m; i++) byWi[i] = new ArrayList<>();
        for (int i = 0; i < nOrd; i++) byWi[orderWIdx[i]].add(i);

        List<Map.Entry<PhysPat, Integer>> pats = new ArrayList<>(physSol.entrySet());
        pats.sort((a, b) -> {
            int r = Integer.compare(b.getValue(), a.getValue());
            return r != 0 ? r : a.getKey().sig.compareTo(b.getKey().sig);
        });

        Map<SeqKey, Integer> seqCounts = new TreeMap<>();
        for (var entry : pats) {
            PhysPat pat = entry.getKey();
            int remCars = entry.getValue();
            while (remCars > 0) {
                int[] chosen = new int[pat.wIdx.length];
                int maxBatch = remCars;
                boolean pureOk = true;
                for (int k = 0; k < pat.wIdx.length; k++) {
                    int wi = pat.wIdx[k], c = pat.cnts[k];
                    int bestO = -1;
                    for (int oid : byWi[wi]) {
                        if (rem[oid] < c) continue;
                        if (bestO < 0 || compareGreedyBatch(oid, bestO, rem, c, remCars) > 0) {
                            bestO = oid;
                        }
                    }
                    if (bestO < 0) { pureOk = false; break; }
                    chosen[k] = bestO;
                    maxBatch = Math.min(maxBatch, rem[bestO] / c);
                }
                if (pureOk && maxBatch >= 1) {
                    Map<Integer, Integer> kd = new HashMap<>();
                    for (int k = 0; k < pat.wIdx.length; k++) {
                        kd.put(chosen[k], pat.cnts[k]);
                        rem[chosen[k]] -= pat.cnts[k] * maxBatch;
                    }
                    seqCounts.merge(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth), maxBatch, Integer::sum);
                    remCars -= maxBatch;
                } else {
                    Map<Integer, Integer> kd = new HashMap<>();
                    for (int k = 0; k < pat.wIdx.length; k++) {
                        int wi = pat.wIdx[k], need = pat.cnts[k];
                        List<Integer> cands = new ArrayList<>();
                        int bestGe = -1;
                        for (int oid : byWi[wi]) {
                            if (rem[oid] > 0) {
                                cands.add(oid);
                                if (rem[oid] >= need && (bestGe < 0 || rem[oid] > rem[bestGe])) {
                                    bestGe = oid;
                                }
                            }
                        }
                        if (bestGe >= 0) {
                            kd.merge(bestGe, need, Integer::sum);
                            rem[bestGe] -= need;
                        } else {
                            cands.sort((a, b) -> {
                                int r = Integer.compare(rem[b], rem[a]);
                                return r != 0 ? r : Integer.compare(a, b);
                            });
                            for (int oid : cands) {
                                if (need == 0) break;
                                int give = Math.min(need, rem[oid]);
                                kd.merge(oid, give, Integer::sum);
                                rem[oid] -= give;
                                need -= give;
                            }
                        }
                    }
                    seqCounts.merge(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth), 1, Integer::sum);
                    remCars--;
                }
            }
        }
        return seqCounts;
    }

    private static int compareGreedyBatch(int a, int b, int[] rem, int c, int remCars) {
        int exA = (rem[a] == c * remCars) ? 1 : 0;
        int exB = (rem[b] == c * remCars) ? 1 : 0;
        if (exA != exB) return Integer.compare(exA, exB);
        int bA = Math.min(rem[a] / c, remCars);
        int bB = Math.min(rem[b] / c, remCars);
        if (bA != bB) return Integer.compare(bA, bB);
        if (rem[a] != rem[b]) return Integer.compare(rem[a], rem[b]);
        return Integer.compare(b, a);
    }

    /**
     * HiGHS 专用批量对齐物理→序号指派：
     * 优先寻找跨宽幅同步精确清零多个订单的共同批量 {@code b}（消除大批量订单吃掉小批量导致碎片化），
     * 并在混切回退时一次性按最大可行批量扣除，防止逐车拆分产生大量 1 车碎组。
     */
    private static Map<SeqKey, Integer> greedyAssignPhysAligned(
            int nOrd,
            int[] orderWidths,
            int[] origOrderDemands,
            int[] orderWIdx,
            int[] demands,
            int m,
            Map<PhysPat, Integer> physSol
    ) {
        int[] rem = demands.clone();
        @SuppressWarnings("unchecked")
        List<Integer>[] byWi = new List[m];
        for (int i = 0; i < m; i++) byWi[i] = new ArrayList<>();
        for (int i = 0; i < nOrd; i++) byWi[orderWIdx[i]].add(i);

        List<Map.Entry<PhysPat, Integer>> pats = new ArrayList<>(physSol.entrySet());
        pats.sort((a, b) -> {
            int r = Integer.compare(b.getValue(), a.getValue());
            return r != 0 ? r : a.getKey().sig.compareTo(b.getKey().sig);
        });

        Map<SeqKey, Integer> seqCounts = new TreeMap<>();
        for (var entry : pats) {
            PhysPat pat = entry.getKey();
            int remCars = entry.getValue();
            while (remCars > 0) {
                int L = pat.wIdx.length;
                TreeSet<Integer> candBatches = new TreeSet<>(Collections.reverseOrder());
                candBatches.add(remCars);
                for (int k = 0; k < L; k++) {
                    int wi = pat.wIdx[k], c = pat.cnts[k];
                    for (int oid : byWi[wi]) {
                        int b = rem[oid] / c;
                        if (b >= 1) candBatches.add(Math.min(remCars, b));
                    }
                }

                int bestBatch = 0;
                int[] bestChosen = null;
                long bestScore = Long.MIN_VALUE;

                for (int b : candBatches) {
                    int[] chosen = new int[L];
                    boolean ok = true;
                    int exactClears = 0;
                    int noTinyRem = 0;
                    for (int k = 0; k < L; k++) {
                        int wi = pat.wIdx[k], c = pat.cnts[k];
                        int need = c * b;
                        int pick = -1;
                        int pickTier = -1;
                        for (int oid : byWi[wi]) {
                            int r = rem[oid];
                            if (r < need) continue;
                            int remAfter = r - need;
                            int tier = (remAfter == 0) ? 3
                                    : ((remAfter >= 2 * c && remAfter % c == 0) ? 2
                                    : (remAfter >= 2 * c ? 1 : 0));
                            if (pick < 0 || tier > pickTier
                                    || (tier == pickTier && r > rem[pick])
                                    || (tier == pickTier && r == rem[pick] && oid < pick)) {
                                pick = oid;
                                pickTier = tier;
                            }
                        }
                        if (pick < 0) { ok = false; break; }
                        chosen[k] = pick;
                        if (rem[pick] == need) exactClears++;
                        if (rem[pick] == need || rem[pick] - need >= 2 * c) noTinyRem++;
                    }
                    if (!ok) continue;
                    long sc = exactClears * 10_000L
                            + (b == remCars ? 3_500L : 0L)
                            + (b >= 2 ? 1_800L : 0L)
                            + noTinyRem * 300L
                            + b * 20L;
                    if (sc > bestScore) {
                        bestScore = sc;
                        bestBatch = b;
                        bestChosen = chosen;
                    }
                }

                if (bestChosen != null && bestBatch >= 1) {
                    Map<Integer, Integer> kd = new HashMap<>();
                    for (int k = 0; k < L; k++) {
                        kd.put(bestChosen[k], pat.cnts[k]);
                        rem[bestChosen[k]] -= pat.cnts[k] * bestBatch;
                    }
                    seqCounts.merge(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth), bestBatch, Integer::sum);
                    remCars -= bestBatch;
                } else {
                    Map<Integer, Integer> kd = new HashMap<>();
                    for (int k = 0; k < L; k++) {
                        int wi = pat.wIdx[k], need = pat.cnts[k];
                        List<Integer> cands = new ArrayList<>();
                        int bestGe = -1;
                        for (int oid : byWi[wi]) {
                            if (rem[oid] > 0) {
                                cands.add(oid);
                                if (rem[oid] >= need && (bestGe < 0 || rem[oid] > rem[bestGe] || (rem[oid] == rem[bestGe] && oid < bestGe))) {
                                    bestGe = oid;
                                }
                            }
                        }
                        if (bestGe >= 0) {
                            kd.merge(bestGe, need, Integer::sum);
                        } else {
                            cands.sort((a, b) -> {
                                int r = Integer.compare(rem[b], rem[a]);
                                return r != 0 ? r : Integer.compare(a, b);
                            });
                            for (int oid : cands) {
                                if (need == 0) break;
                                int give = Math.min(need, rem[oid]);
                                kd.merge(oid, give, Integer::sum);
                                need -= give;
                            }
                        }
                    }
                    int mb = remCars;
                    for (var ke : kd.entrySet()) {
                        mb = Math.min(mb, rem[ke.getKey()] / ke.getValue());
                    }
                    mb = Math.max(1, mb);
                    for (var ke : kd.entrySet()) {
                        rem[ke.getKey()] -= ke.getValue() * mb;
                    }
                    seqCounts.merge(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth), mb, Integer::sum);
                    remCars -= mb;
                }
            }
        }
        return seqCounts;
    }

    /**
     * 为 HiGHS 初始 2-var MIP 补充跨全订单的精确清零纯单与双单混切候选列（突破 top-4 订单截断盲区）。
     */
    private static void addBatchAlignedInitCands(
            PhysPat pat,
            List<Integer>[] hByW,
            int[] halfDemands,
            int halfCars,
            int[] orderWidths,
            int[] orderWIdx,
            Set<SeqKey> pureCands,
            Set<SeqKey> mixedExtras
    ) {
        int L = pat.wIdx.length;
        TreeSet<Integer> batches = new TreeSet<>(Collections.reverseOrder());
        for (int k = 0; k < L; k++) {
            int wi = pat.wIdx[k], c = pat.cnts[k];
            for (int oid : hByW[wi]) {
                int d = halfDemands[oid];
                if (d >= c && d % c == 0) {
                    int b = d / c;
                    if (b >= 1 && b <= halfCars) batches.add(b);
                }
            }
        }
        int addedBatches = 0;
        for (int b : batches) {
            if (addedBatches >= 24) break;
            List<List<Integer>> perW = new ArrayList<>(L);
            boolean ok = true;
            int exactSlots = 0;
            for (int k = 0; k < L; k++) {
                int wi = pat.wIdx[k], c = pat.cnts[k];
                int need = c * b;
                List<Integer> exacts = new ArrayList<>();
                List<Integer> others = new ArrayList<>();
                for (int oid : hByW[wi]) {
                    int d = halfDemands[oid];
                    if (d == need) exacts.add(oid);
                    else if (d > need) others.add(oid);
                }
                if (!exacts.isEmpty()) {
                    exactSlots++;
                    perW.add(exacts.subList(0, Math.min(2, exacts.size())));
                } else if (!others.isEmpty()) {
                    others.sort((x, y) -> {
                        int rx = halfDemands[x] % c == 0 ? 1 : 0;
                        int ry = halfDemands[y] % c == 0 ? 1 : 0;
                        int cmp = Integer.compare(ry, rx);
                        if (cmp != 0) return cmp;
                        cmp = Integer.compare(halfDemands[y], halfDemands[x]);
                        return cmp != 0 ? cmp : Integer.compare(x, y);
                    });
                    perW.add(others.subList(0, 1));
                } else {
                    ok = false;
                    break;
                }
            }
            if (!ok || exactSlots == 0) continue;
            List<SeqKey> gen = new ArrayList<>(4);
            enumerateSeqCombos(pat, perW, 0, new HashMap<>(), gen, orderWidths, orderWIdx, 4);
            pureCands.addAll(gen);
            addedBatches++;
        }

        // 同宽多条（c >= 2）的等批量双单混切对齐候选进入 archive 供 LNS 局部子问题使用（不增加 3c 全局 2-var 难度）
        for (int splitPos = 0; splitPos < L; splitPos++) {
            int wiS = pat.wIdx[splitPos], cS = pat.cnts[splitPos];
            if (cS < 2 || hByW[wiS].size() < 2) continue;
            Map<Integer, List<Integer>> byDem = new TreeMap<>(Collections.reverseOrder());
            for (int oid : hByW[wiS]) {
                byDem.computeIfAbsent(halfDemands[oid], k -> new ArrayList<>()).add(oid);
            }
            int pairAdded = 0;
            for (var de : byDem.entrySet()) {
                if (pairAdded >= 8) break;
                int b = de.getKey();
                List<Integer> same = de.getValue();
                if (b < 1 || b > halfCars || same.size() < 2) continue;
                if (cS == 2) {
                    Map<Integer, Integer> kd = new HashMap<>();
                    kd.put(same.get(0), 1);
                    kd.put(same.get(1), 1);
                    if (fillOtherWidthsForBatch(pat, splitPos, b, hByW, halfDemands, kd)) {
                        mixedExtras.add(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth));
                        pairAdded++;
                    }
                } else if (cS >= 3 && same.size() >= 2) {
                    if (cS == 4 && same.size() >= 4) {
                        Map<Integer, Integer> kd = new HashMap<>();
                        for (int t = 0; t < 4; t++) kd.put(same.get(t), 1);
                        if (fillOtherWidthsForBatch(pat, splitPos, b, hByW, halfDemands, kd)) {
                            mixedExtras.add(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth));
                            pairAdded++;
                        }
                    } else if (cS == 4 && b % 2 == 0) {
                        Map<Integer, Integer> kd = new HashMap<>();
                        kd.put(same.get(0), 2);
                        kd.put(same.get(1), 2);
                        if (fillOtherWidthsForBatch(pat, splitPos, b / 2, hByW, halfDemands, kd)) {
                            mixedExtras.add(buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth));
                            pairAdded++;
                        }
                    }
                }
            }
        }
    }

    private static boolean fillOtherWidthsForBatch(
            PhysPat pat,
            int skipPos,
            int batch,
            List<Integer>[] hByW,
            int[] halfDemands,
            Map<Integer, Integer> kd
    ) {
        for (int k = 0; k < pat.wIdx.length; k++) {
            if (k == skipPos) continue;
            int wi = pat.wIdx[k], c = pat.cnts[k];
            int need = c * batch;
            int pick = -1;
            int pickTier = -1;
            for (int oid : hByW[wi]) {
                int d = halfDemands[oid];
                if (d < need) continue;
                int tier = (d == need) ? 2 : (d % c == 0 ? 1 : 0);
                if (pick < 0 || tier > pickTier || (tier == pickTier && d > halfDemands[pick])
                        || (tier == pickTier && d == halfDemands[pick] && oid < pick)) {
                    pick = oid;
                    pickTier = tier;
                }
            }
            if (pick < 0) return false;
            kd.put(pick, c);
        }
        return true;
    }

    private static Map<SeqKey, Integer> solveHalfSpaceMip(
            int[] demands,
            int exactCars,
            List<SeqKey> candList,
            Set<String> existingPhys,
            List<SeqUse> warmStartItems,
            boolean use3var,
            int nodeLimit,
            long timeLimitMs,
            int maxGroups,
            double penU1,
            double physBonus,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        return solveHalfSpaceMip(demands, exactCars, candList, existingPhys, warmStartItems, use3var, nodeLimit, timeLimitMs,
                maxGroups, penU1, physBonus, subSolver, deadlineNanos, null);
    }

    private static Map<SeqKey, Integer> solveHalfSpaceMip(
            int[] demands,
            int exactCars,
            List<SeqKey> candList,
            Set<String> existingPhys,
            List<SeqUse> warmStartItems,
            boolean use3var,
            int nodeLimit,
            long timeLimitMs,
            int maxGroups,
            double penU1,
            double physBonus,
            HsSprSubSolver subSolver,
            long deadlineNanos,
            TailLimit tailLimit
    ) {
        List<Integer> activeOids = new ArrayList<>();
        int[] oidToRow = new int[demands.length];
        Arrays.fill(oidToRow, -1);
        for (int i = 0; i < demands.length; i++) {
            if (demands[i] > 0) {
                oidToRow[i] = activeOids.size();
                activeOids.add(i);
            }
        }
        int nAct = activeOids.size();
        List<SeqKey> colsClean = new ArrayList<>(candList.size());
        List<Integer> capList = new ArrayList<>(candList.size());
        for (SeqKey sk : candList) {
            int cap = sk.cap(demands, exactCars);
            if (cap >= 1) {
                colsClean.add(sk);
                capList.add(cap);
            }
        }
        int q = colsClean.size();
        if (q == 0) return null;

        int nVars = use3var ? (3 * q) : (2 * q);
        boolean hasMaxGrp = maxGroups > 0;
        int nRows = nAct + 1 + (hasMaxGrp ? 1 : 0) + (use3var ? 3 * q : 2 * q);

        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[nRows];
        double[] rhs = new double[nRows];
        for (int r = 0; r < nAct; r++) {
            sense[r] = HsSprSubSolver.RowSense.EQ;
            rhs[r] = demands[activeOids.get(r)];
        }
        sense[nAct] = HsSprSubSolver.RowSense.EQ;
        rhs[nAct] = exactCars;
        int rc = nAct + 1;
        int grpRow = -1;
        if (hasMaxGrp) {
            grpRow = rc++;
            sense[grpRow] = HsSprSubSolver.RowSense.LE;
            rhs[grpRow] = maxGroups;
        }
        int linkBase = rc;
        int stride = use3var ? 3 : 2;
        for (int j = 0; j < q; j++) {
            int rBase = linkBase + j * stride;
            sense[rBase] = HsSprSubSolver.RowSense.LE;
            rhs[rBase] = 0.0;
            sense[rBase + 1] = HsSprSubSolver.RowSense.GE;
            rhs[rBase + 1] = 0.0;
            if (use3var) {
                sense[rBase + 2] = HsSprSubSolver.RowSense.GE;
                rhs[rBase + 2] = 0.0;
            }
        }

        int nnz = 0;
        for (SeqKey sk : colsClean) nnz += sk.oids.length;
        // u_j: sum(dem) + sum(x) + 2 (or 3 for 3var)
        // y_j: (hasMaxGrp?1:0) + 2 (or 3 for 3var)
        // z1_j: 1
        nnz += q * (1 + (use3var ? 3 : 2)) + q * ((hasMaxGrp ? 1 : 0) + (use3var ? 3 : 2)) + (use3var ? q : 0);

        int[] colPtr = new int[nVars + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int ptr = 0;
        // 1) u_0 .. u_{q-1}
        for (int j = 0; j < q; j++) {
            colPtr[j] = ptr;
            SeqKey sk = colsClean.get(j);
            for (int t = 0; t < sk.oids.length; t++) {
                rowIdx[ptr] = oidToRow[sk.oids[t]];
                rowVal[ptr] = sk.counts[t];
                ptr++;
            }
            rowIdx[ptr] = nAct;
            rowVal[ptr] = 1.0;
            ptr++;
            int rBase = linkBase + j * stride;
            rowIdx[ptr] = rBase;
            rowVal[ptr] = 1.0;
            ptr++;
            rowIdx[ptr] = rBase + 1;
            rowVal[ptr] = 1.0;
            ptr++;
            if (use3var) {
                rowIdx[ptr] = rBase + 2;
                rowVal[ptr] = 1.0;
                ptr++;
            }
        }
        // 2) y_0 .. y_{q-1}
        for (int j = 0; j < q; j++) {
            colPtr[q + j] = ptr;
            if (hasMaxGrp) {
                rowIdx[ptr] = grpRow;
                rowVal[ptr] = 1.0;
                ptr++;
            }
            int rBase = linkBase + j * stride;
            rowIdx[ptr] = rBase;
            rowVal[ptr] = -capList.get(j);
            ptr++;
            rowIdx[ptr] = rBase + 1;
            rowVal[ptr] = -1.0;
            ptr++;
            if (use3var) {
                rowIdx[ptr] = rBase + 2;
                rowVal[ptr] = -2.0;
                ptr++;
            }
        }
        // 3) z1_0 .. z1_{q-1}
        if (use3var) {
            for (int j = 0; j < q; j++) {
                colPtr[2 * q + j] = ptr;
                rowIdx[ptr] = linkBase + j * stride + 2;
                rowVal[ptr] = 1.0;
                ptr++;
            }
        }
        colPtr[nVars] = ptr;

        double[] obj = new double[nVars];
        double[] lb = new double[nVars];
        double[] ub = new double[nVars];
        boolean[] integ = new boolean[nVars];
        Arrays.fill(integ, true);
        for (int j = 0; j < q; j++) {
            SeqKey sk = colsClean.get(j);
            ub[j] = capList.get(j);
            double newPhysPen = existingPhys.contains(sk.physSig) ? 0.0 : physBonus;
            obj[q + j] = 1000.0 + (sk.mixed ? 0.5 : 0.0) + newPhysPen;
            ub[q + j] = 1.0;
            if (use3var) {
                obj[2 * q + j] = penU1;
                ub[2 * q + j] = 1.0;
            }
        }

        double[] warm = null;
        if (warmStartItems != null && !warmStartItems.isEmpty()) {
            Map<SeqKey, Integer> wMap = new HashMap<>();
            for (SeqUse su : warmStartItems) wMap.put(su.key(), su.count());
            warm = new double[nVars];
            boolean matchedAll = true;
            for (int j = 0; j < q; j++) {
                int v = wMap.getOrDefault(colsClean.get(j), 0);
                if (v > 0) {
                    warm[j] = v;
                    warm[q + j] = 1.0;
                    if (use3var) warm[2 * q + j] = (v == 1) ? 1.0 : 0.0;
                }
            }
            // Ensure hint matches warmStart sum
            int hintSum = 0;
            for (int j = 0; j < q; j++) hintSum += (int) warm[j];
            if (hintSum != exactCars) {
                warm = null;
            }
        }

        var model = new HsSprSubSolver.MipModel(nVars, nRows, obj, lb, ub, integ, sense, rhs,
                colPtr, rowIdx, rowVal, warm, nodeLimit, timeLimitMs);
        if (tailLimit != null) model = tailLimit.apply(model, colsClean, false);
        HsSprSubSolver.MipResult res = subSolver.solveMip(model, deadlineNanos);
        if (!res.feasible()) return null;
        Map<SeqKey, Integer> out = new TreeMap<>();
        for (int j = 0; j < q; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) out.put(colsClean.get(j), val);
        }
        return out;
    }

    private static List<Integer> selectLnsSubset(
            List<SeqUse> curList,
            int rnd,
            int kTarget,
            boolean focusSmall,
            boolean baselineCountPenalty,
            SplittableRandom rng
    ) {
        int n = curList.size();
        Set<Integer> selected = new LinkedHashSet<>();
        @SuppressWarnings("unchecked")
        Set<Integer>[] itemOids = new Set[n];
        @SuppressWarnings("unchecked")
        Set<Integer>[] itemWs = new Set[n];
        for (int i = 0; i < n; i++) {
            itemOids[i] = new HashSet<>();
            itemWs[i] = new HashSet<>();
            SeqKey sk = curList.get(i).key();
            for (int oid : sk.oids) itemOids[i].add(oid);
            for (int w : sk.widths) itemWs[i].add(w);
        }

        int strat = rnd % 3;
        if (strat == 0) {
            List<Integer> ranked = new ArrayList<>(n);
            for (int i = 0; i < n; i++) ranked.add(i);
            ranked.sort((a, b) -> {
                int r = Boolean.compare(curList.get(a).count() >= 2, curList.get(b).count() >= 2);
                if (r != 0) return r;
                r = Integer.compare(curList.get(a).count(), curList.get(b).count());
                return r != 0 ? r : curList.get(a).key().compareTo(curList.get(b).key());
            });
            selected.add(ranked.get(rng.nextInt(Math.min(3, n))));
        } else if (strat == 1) {
            Map<Integer, List<Integer>> og = new TreeMap<>();
            for (int i = 0; i < n; i++) {
                for (int o : itemOids[i]) og.computeIfAbsent(o, k -> new ArrayList<>()).add(i);
            }
            List<List<Integer>> multis = new ArrayList<>();
            for (var gs : og.values()) {
                if (gs.size() >= 2) multis.add(gs);
            }
            if (!multis.isEmpty()) {
                List<Integer> pick = multis.get(rng.nextInt(multis.size()));
                for (int i = 0; i < Math.min(3, pick.size()); i++) selected.add(pick.get(i));
            } else {
                selected.add(rng.nextInt(n));
            }
        } else {
            selected.add(rng.nextInt(n));
        }

        while (selected.size() < kTarget) {
            Set<Integer> selO = new HashSet<>();
            Set<Integer> selW = new HashSet<>();
            for (int idx : selected) {
                selO.addAll(itemOids[idx]);
                selW.addAll(itemWs[idx]);
            }
            int bestJ = -1;
            double bestScore = -1e18;
            for (int j = 0; j < n; j++) {
                if (selected.contains(j)) continue;
                int overlapO = countOverlap(selO, itemOids[j]);
                int overlapW = countOverlap(selW, itemWs[j]);
                double smallBonus = baselineCountPenalty
                        ? (curList.get(j).count() == 1 ? 20.0 : 0.0)
                        : ((curList.get(j).count() == 1 ? (focusSmall ? 45.0 : 20.0) : (curList.get(j).count() == 2 ? 12.0 : 0.0))
                                + (focusSmall && curList.get(j).key().mixed ? 15.0 : 0.0));
                double countPenalty = baselineCountPenalty ? 0.5 : 1.5;
                double sc = (overlapO * 5 + overlapW * 2) * 100.0
                        + smallBonus
                        - curList.get(j).count() * countPenalty
                        - j * 1e-4;
                if (sc > bestScore) {
                    bestScore = sc;
                    bestJ = j;
                }
            }
            if (bestJ < 0) break;
            selected.add(bestJ);
        }
        List<Integer> sorted = new ArrayList<>(selected);
        Collections.sort(sorted);
        return sorted;
    }

    private static List<SeqKey> buildLocalCandidates(
            List<SeqUse> subItems,
            int[] subDemand,
            int[] subDemByW,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<PhysPat> physSorted,
            Set<SeqKey> archive,
            Set<SeqKey> oddKeys,
            int minW,
            int maxTotal
    ) {
        Set<SeqKey> candSet = new TreeSet<>();
        for (SeqUse su : subItems) candSet.add(su.key());

        long[] invActive = new long[bitWords];
        Arrays.fill(invActive, ~0L);
        for (int wi = 0; wi < m; wi++) {
            if (subDemByW[wi] > 0) {
                invActive[wi >>> 6] &= ~(1L << (wi & 63));
            }
        }

        for (SeqKey ak : archive) {
            if (fitsDemands(ak, subDemand)) candSet.add(ak);
        }
        for (SeqKey ok : oddKeys) {
            if (fitsDemands(ok, subDemand)) candSet.add(ok);
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] localByWi = new List[m];
        for (int i = 0; i < m; i++) localByWi[i] = new ArrayList<>();
        for (int i = 0; i < subDemand.length; i++) {
            if (subDemand[i] > 0) localByWi[orderWIdx[i]].add(i);
        }
        for (int i = 0; i < m; i++) {
            localByWi[i].sort((a, b) -> {
                int r = Integer.compare(subDemand[b], subDemand[a]);
                return r != 0 ? r : Integer.compare(a, b);
            });
        }

        List<PhysPat> localPhys = new ArrayList<>();
        for (PhysPat p : physSorted) {
            boolean maskOk = true;
            for (int w = 0; w < bitWords; w++) {
                if ((p.bitmask[w] & invActive[w]) != 0L) { maskOk = false; break; }
            }
            if (!maskOk) continue;
            boolean capOk = true;
            for (int k = 0; k < p.wIdx.length; k++) {
                if (subDemByW[p.wIdx[k]] < p.cnts[k]) { capOk = false; break; }
            }
            if (capOk) localPhys.add(p);
        }

        record ScoredSeq(double score, SeqKey key) {}
        List<ScoredSeq> scoredPures = new ArrayList<>();
        int purePhysLimit = Math.min(localPhys.size(), 280);
        for (int pIdx = 0; pIdx < purePhysLimit; pIdx++) {
            PhysPat pat = localPhys.get(pIdx);
            List<List<Integer>> perW = new ArrayList<>(pat.wIdx.length);
            boolean possible = true;
            for (int k = 0; k < pat.wIdx.length; k++) {
                int wi = pat.wIdx[k], c = pat.cnts[k];
                List<Integer> fulls = new ArrayList<>();
                for (int oid : localByWi[wi]) {
                    if (subDemand[oid] >= c) fulls.add(oid);
                }
                if (fulls.isEmpty()) { possible = false; break; }
                fulls.sort((a, b) -> {
                    int r = Integer.compare(subDemand[b] % c == 0 ? 1 : 0, subDemand[a] % c == 0 ? 1 : 0);
                    if (r != 0) return r;
                    r = Integer.compare(subDemand[b] / c, subDemand[a] / c);
                    return r != 0 ? r : Integer.compare(a, b);
                });
                perW.add(fulls.subList(0, Math.min(3, fulls.size())));
            }
            if (!possible) continue;
            List<SeqKey> gen = new ArrayList<>();
            enumerateSeqCombos(pat, perW, 0, new HashMap<>(), gen, orderWidths, orderWIdx, 120);
            for (SeqKey sk : gen) {
                if (candSet.contains(sk)) continue;
                int minRatio = Integer.MAX_VALUE, maxRatio = 0, exactClear = 0, remZero = 0, oddMatch = 0;
                for (int t = 0; t < sk.oids.length; t++) {
                    int d = subDemand[sk.oids[t]], c = sk.counts[t];
                    int r = d / c;
                    if (r < minRatio) minRatio = r;
                    if (r > maxRatio) maxRatio = r;
                    if (d % c == 0) remZero++;
                    if ((d & 1) == 1 && (c & 1) == 1) oddMatch++;
                }
                for (int t = 0; t < sk.oids.length; t++) {
                    if (subDemand[sk.oids[t]] == sk.counts[t] * minRatio) exactClear++;
                }
                double sc = exactClear * 3000.0 + oddMatch * 800.0 + remZero * 500.0
                        + ((minRatio & 1) == 0 ? 300.0 : 0.0)
                        + Math.min(minRatio, 25) * 40.0
                        - (maxRatio - minRatio) * 5.0
                        + (pat.totalWidth - minW) * 2.0;
                scoredPures.add(new ScoredSeq(sc, sk));
            }
        }
        scoredPures.sort((a, b) -> {
            int c = Double.compare(b.score, a.score);
            return c != 0 ? c : a.key.compareTo(b.key);
        });
        int pureCap = Math.max(60, maxTotal - candSet.size() - 80);
        for (int i = 0; i < Math.min(pureCap, scoredPures.size()); i++) {
            candSet.add(scoredPures.get(i).key);
        }

        List<ScoredSeq> scoredMixed = new ArrayList<>();
        int mixPhysLimit = Math.min(localPhys.size(), 140);
        for (int pIdx = 0; pIdx < mixPhysLimit; pIdx++) {
            PhysPat pat = localPhys.get(pIdx);
            for (int splitPos = 0; splitPos < pat.wIdx.length; splitPos++) {
                int wiS = pat.wIdx[splitPos], cS = pat.cnts[splitPos];
                if (cS < 2 || localByWi[wiS].size() < 2) continue;
                Map<Integer, Integer> base = new HashMap<>();
                boolean baseOk = true;
                for (int pos = 0; pos < pat.wIdx.length; pos++) {
                    if (pos == splitPos) continue;
                    int wi = pat.wIdx[pos], c = pat.cnts[pos];
                    int bestO = -1;
                    for (int oid : localByWi[wi]) {
                        if (subDemand[oid] < c) continue;
                        if (bestO < 0
                                || (subDemand[oid] % c == 0 && subDemand[bestO] % c != 0)
                                || ((subDemand[oid] % c == 0) == (subDemand[bestO] % c == 0) && subDemand[oid] / c > subDemand[bestO] / c)) {
                            bestO = oid;
                        }
                    }
                    if (bestO < 0) { baseOk = false; break; }
                    base.put(bestO, c);
                }
                if (!baseOk) continue;
                List<Integer> osW = localByWi[wiS];
                int lim1 = Math.min(4, osW.size());
                int lim2 = Math.min(5, osW.size());
                for (int i1 = 0; i1 < lim1; i1++) {
                    int o1 = osW.get(i1);
                    for (int i2 = i1 + 1; i2 < lim2; i2++) {
                        int o2 = osW.get(i2);
                        for (int g1 = 1; g1 < cS; g1++) {
                            int g2 = cS - g1;
                            if (subDemand[o1] < g1 || subDemand[o2] < g2) continue;
                            Map<Integer, Integer> kd = new HashMap<>(base);
                            kd.put(o1, g1);
                            kd.put(o2, g2);
                            SeqKey sk = buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth);
                            if (candSet.contains(sk)) continue;
                            int cap = sk.cap(subDemand, Integer.MAX_VALUE);
                            int cl = 0, om = 0;
                            for (int t = 0; t < sk.oids.length; t++) {
                                if (subDemand[sk.oids[t]] == sk.counts[t] * cap) cl++;
                                if ((subDemand[sk.oids[t]] & 1) == 1 && (sk.counts[t] & 1) == 1) om++;
                            }
                            double sc = cl * 1200.0 + om * 500.0 + Math.min(cap, 15) * 30.0 + (pat.totalWidth - minW);
                            scoredMixed.add(new ScoredSeq(sc, sk));
                        }
                    }
                }
            }
        }
        scoredMixed.sort((a, b) -> {
            int c = Double.compare(b.score, a.score);
            return c != 0 ? c : a.key.compareTo(b.key);
        });
        int mixCap = Math.max(0, maxTotal - candSet.size());
        for (int i = 0; i < Math.min(mixCap, scoredMixed.size()); i++) {
            candSet.add(scoredMixed.get(i).key);
        }
        return new ArrayList<>(candSet);
    }

    private static List<SeqKey> buildGlobalPolishPool(
            Map<SeqKey, Integer> curHalfSeq,
            Set<SeqKey> oddKeys,
            Set<SeqKey> archive,
            int[] halfDemands,
            int extraCap
    ) {
        Set<SeqKey> keep = new TreeSet<>(curHalfSeq.keySet());
        for (SeqKey ok : oddKeys) {
            if (fitsDemands(ok, halfDemands)) keep.add(ok);
        }
        record Scored(int score, SeqKey key) {}
        List<Scored> extras = new ArrayList<>();
        for (SeqKey ak : archive) {
            if (keep.contains(ak) || !fitsDemands(ak, halfDemands)) continue;
            int cap = ak.cap(halfDemands, Integer.MAX_VALUE);
            extras.add(new Scored(Math.min(cap, 20) * 30 + ak.totalWidth, ak));
        }
        extras.sort((a, b) -> {
            int c = Integer.compare(b.score, a.score);
            return c != 0 ? c : a.key.compareTo(b.key);
        });
        for (int i = 0; i < Math.min(extraCap, extras.size()); i++) {
            keep.add(extras.get(i).key);
        }
        return new ArrayList<>(keep);
    }

    private static List<SeqKey> trimInitCands(
            Set<SeqKey> cands,
            Set<SeqKey> mustKeys,
            List<SeqUse> oddUses,
            int[] halfDemands,
            int halfCars,
            int maxCols
    ) {
        if (cands.size() <= maxCols) return new ArrayList<>(cands);
        Set<SeqKey> keep = new TreeSet<>(mustKeys);
        for (SeqUse ou : oddUses) {
            if (cands.contains(ou.key())) keep.add(ou.key());
        }
        List<SeqKey> extras = new ArrayList<>();
        for (SeqKey sk : cands) {
            if (!keep.contains(sk)) extras.add(sk);
        }
        extras.sort((a, b) -> {
            int c = Integer.compare(b.cap(halfDemands, halfCars), a.cap(halfDemands, halfCars));
            if (c != 0) return c;
            c = Integer.compare(b.totalWidth, a.totalWidth);
            return c != 0 ? c : a.compareTo(b);
        });
        int remain = Math.max(0, maxCols - keep.size());
        for (int i = 0; i < Math.min(remain, extras.size()); i++) {
            keep.add(extras.get(i));
        }
        return new ArrayList<>(keep);
    }

    private static List<SeqKey> trimInitCandsHighs(
            Set<SeqKey> cands,
            Set<SeqKey> mustKeys,
            List<SeqUse> oddUses,
            int[] halfDemands,
            int halfCars,
            int maxCols
    ) {
        if (cands.size() <= maxCols) return new ArrayList<>(cands);
        Set<SeqKey> keep = new TreeSet<>(mustKeys);
        for (SeqUse ou : oddUses) {
            if (cands.contains(ou.key())) keep.add(ou.key());
        }
        record ScoredInit(double score, SeqKey key) {}
        List<ScoredInit> extras = new ArrayList<>();
        for (SeqKey sk : cands) {
            if (keep.contains(sk)) continue;
            int cap = sk.cap(halfDemands, halfCars);
            if (cap < 1) continue;
            int exactClear = 0, remZero = 0;
            for (int t = 0; t < sk.oids.length; t++) {
                int d = halfDemands[sk.oids[t]], c = sk.counts[t];
                if (d == c * cap) exactClear++;
                if (d % c == 0) remZero++;
            }
            double sc = exactClear * 3000.0 + remZero * 400.0 + (cap >= 2 ? 350.0 : 0.0)
                    + Math.min(cap, 25) * 40.0 + sk.totalWidth * 0.25 - (sk.mixed ? 150.0 : 0.0);
            extras.add(new ScoredInit(sc, sk));
        }
        extras.sort((a, b) -> {
            int c = Double.compare(b.score, a.score);
            return c != 0 ? c : a.key.compareTo(b.key);
        });
        int remain = Math.max(0, maxCols - keep.size());
        for (int i = 0; i < Math.min(remain, extras.size()); i++) {
            keep.add(extras.get(i).key);
        }
        return new ArrayList<>(keep);
    }

    private static Map<SeqKey, Integer> liftHalfSpace(List<SeqUse> oddUses, Map<SeqKey, Integer> halfSeq) {
        Map<SeqKey, Integer> agg = new TreeMap<>();
        for (SeqUse ou : oddUses) {
            agg.merge(ou.key(), ou.count(), Integer::sum);
        }
        for (var e : halfSeq.entrySet()) {
            if (e.getValue() > 0) {
                agg.merge(e.getKey(), e.getValue() * 2, Integer::sum);
            }
        }
        return agg;
    }

    private static ScoreTuple evaluateLifted(List<SeqUse> oddUses, Map<SeqKey, Integer> halfSeq) {
        return evaluateFullMap(liftHalfSpace(oddUses, halfSeq));
    }

    private static ScoreTuple evaluateFullMap(Map<SeqKey, Integer> full) {
        int odd = 0, one = 0, lt4 = 0, le5 = 0, mix = 0;
        Set<String> phys = new HashSet<>();
        for (var e : full.entrySet()) {
            int cars = e.getValue();
            if (cars <= 0) continue;
            if ((cars & 1) == 1) odd++;
            if (cars == 1) one++;
            if (cars < 4) lt4++;
            if (cars <= 5) le5++;
            if (e.getKey().mixed) mix++;
            phys.add(e.getKey().physSig);
        }
        return new ScoreTuple(one, full.size(), odd, lt4, le5, mix, phys.size());
    }

    private static GroupOutcome assembleGroupOutcome(
            SlittingProblem problem,
            long lengthMm,
            String surfaceTreatment,
            List<SlittingProblem.Order> groupOrders,
            int[] orderDemands,
            int zLb,
            int enumeratedCount,
            Map<SeqKey, Integer> lifted
    ) {
        // 校验逐单完全 0 缺口 0 超产且总车数 == zLb
        int[] produced = new int[groupOrders.size()];
        int totalCars = 0;
        for (var e : lifted.entrySet()) {
            int cars = e.getValue();
            if (cars <= 0) continue;
            totalCars += cars;
            SeqKey sk = e.getKey();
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
        List<Map.Entry<SeqKey, Integer>> sortedSeqs = new ArrayList<>(lifted.entrySet());
        sortedSeqs.sort((a, b) -> {
            int c = Integer.compare(b.getValue(), a.getValue());
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });

        for (var entry : sortedSeqs) {
            SeqKey sk = entry.getKey();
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

    private static void enumerateOddCombos(
            PhysPat pat,
            List<List<Integer>> perWOpts,
            int idx,
            Map<Integer, Integer> cur,
            List<Map<Integer, Integer>> out,
            int maxGen
    ) {
        if (out.size() >= maxGen) return;
        if (idx == perWOpts.size()) {
            out.add(new HashMap<>(cur));
            return;
        }
        int c = pat.cnts[idx];
        for (int oid : perWOpts.get(idx)) {
            cur.put(oid, c);
            enumerateOddCombos(pat, perWOpts, idx + 1, cur, out, maxGen);
            cur.remove(oid);
        }
    }

    private static void enumerateSeqCombos(
            PhysPat pat,
            List<List<Integer>> perW,
            int idx,
            Map<Integer, Integer> cur,
            List<SeqKey> out,
            int[] orderWidths,
            int[] orderWIdx,
            int maxGen
    ) {
        if (out.size() >= maxGen) return;
        if (idx == perW.size()) {
            out.add(buildSeqKey(cur, orderWidths, orderWIdx, pat.totalWidth, pat.rollWidth));
            return;
        }
        int c = pat.cnts[idx];
        for (int oid : perW.get(idx)) {
            cur.put(oid, c);
            enumerateSeqCombos(pat, perW, idx + 1, cur, out, orderWidths, orderWIdx, maxGen);
            cur.remove(oid);
        }
    }

    private static int countOddHits(Map<Integer, Integer> kd, Set<Integer> oddSet) {
        int hits = 0;
        for (var e : kd.entrySet()) {
            if (oddSet.contains(e.getKey()) && (e.getValue() & 1) == 1) hits++;
        }
        return hits;
    }

    private static boolean addOddCol(
            Map<SeqKey, OddColMeta> uniq,
            SeqKey sk,
            int oddHits,
            int tw,
            int[] orderDemands
    ) {
        if (uniq.containsKey(sk)) return false;
        int cap = sk.cap(orderDemands, Integer.MAX_VALUE);
        if (cap < 1) return false;
        uniq.put(sk, new OddColMeta(sk, oddHits, tw, cap));
        return true;
    }

    private static void incrementOddCover(Map<Integer, Integer> kd, Set<Integer> oddSet, int[] oddCoverCnt) {
        for (var e : kd.entrySet()) {
            if (oddSet.contains(e.getKey()) && (e.getValue() & 1) == 1) {
                oddCoverCnt[e.getKey()]++;
            }
        }
    }

    private static String baseSignature(List<SeqKey> base) {
        StringBuilder sb = new StringBuilder();
        for (SeqKey k : base) {
            sb.append(Arrays.toString(k.oids)).append(':').append(Arrays.toString(k.counts)).append(';');
        }
        return sb.toString();
    }

    private static boolean fitsDemands(SeqKey sk, int[] demands) {
        for (int t = 0; t < sk.oids.length; t++) {
            if (demands[sk.oids[t]] < sk.counts[t]) return false;
        }
        return true;
    }

    private static List<SeqUse> sortedEntries(Map<SeqKey, Integer> map) {
        List<SeqUse> out = new ArrayList<>(map.size());
        for (var e : map.entrySet()) {
            if (e.getValue() > 0) out.add(new SeqUse(e.getKey(), e.getValue()));
        }
        return out;
    }

    private static int countOverlap(Set<Integer> a, Set<Integer> b) {
        int c = 0;
        for (int x : b) if (a.contains(x)) c++;
        return c;
    }

    private record OddLnsStepResult(
            boolean improved,
            boolean timedOut,
            int poolSize,
            Map<SeqKey, Integer> newFull
    ) {}

    private static OddLnsStepResult runOddInclusiveNeighborhood(
            Map<SeqKey, Integer> curFull,
            ScoreTuple curScore,
            int ornd,
            int kTarget,
            int maxLocalCols,
            int nodeLimit,
            long mipTimeLimitMs,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<PhysPat> physSorted,
            Set<SeqKey> archive,
            Set<SeqKey> oddKeySet,
            int minW,
            HsSprSubSolver subSolver,
            long deadlineNanos,
            SplittableRandom rng
    ) {
        List<SeqUse> fullList = sortedEntries(curFull);
        int n = fullList.size();
        if (n <= 2) {
            return new OddLnsStepResult(false, false, 0, null);
        }

        List<Integer> oddIdx = new ArrayList<>();
        List<Integer> smallIdx = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int c = fullList.get(i).count();
            if ((c & 1) == 1) oddIdx.add(i);
            else if (c < 4) smallIdx.add(i);
        }
        Set<Integer> selected = new LinkedHashSet<>();
        if (!oddIdx.isEmpty()) {
            selected.add(oddIdx.get((ornd - 1) % oddIdx.size()));
            if (oddIdx.size() >= 2 && (ornd & 1) == 1) {
                selected.add(oddIdx.get(ornd % oddIdx.size()));
            }
        } else if (!smallIdx.isEmpty()) {
            selected.add(smallIdx.get((ornd - 1) % smallIdx.size()));
        } else {
            selected.add(rng.nextInt(n));
        }

        expandSubsetByOverlap(fullList, selected, Math.min(n, kTarget), true);
        List<Integer> selIndices = new ArrayList<>(selected);
        Collections.sort(selIndices);
        return optimizeUnifiedOddSubset(
                fullList, selIndices, curScore, maxLocalCols, nodeLimit, mipTimeLimitMs,
                orderWidths, orderWIdx, m, bitWords, physSorted, archive, oddKeySet, minW,
                subSolver, deadlineNanos);
    }

    private static OddLnsStepResult runSmallScaleTailOddPolish(
            Map<SeqKey, Integer> curFull,
            ScoreTuple curScore,
            int maxLocalCols,
            int nodeLimit,
            long mipTimeLimitMs,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<PhysPat> physSorted,
            Set<SeqKey> archive,
            Set<SeqKey> oddKeySet,
            int minW,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<SeqUse> fullList = sortedEntries(curFull);
        int n = fullList.size();
        if (n <= 2) {
            return new OddLnsStepResult(false, false, 0, null);
        }
        List<Integer> ranked = new ArrayList<>(n);
        for (int i = 0; i < n; i++) ranked.add(i);
        ranked.sort((a, b) -> {
            int ca = fullList.get(a).count();
            int cb = fullList.get(b).count();
            int pa = (ca & 1) == 1 ? 0 : (ca < 4 ? 1 : (fullList.get(a).key().mixed ? 2 : 3));
            int pb = (cb & 1) == 1 ? 0 : (cb < 4 ? 1 : (fullList.get(b).key().mixed ? 2 : 3));
            int r = Integer.compare(pa, pb);
            if (r != 0) return r;
            r = Integer.compare(ca, cb);
            return r != 0 ? r : fullList.get(a).key().compareTo(fullList.get(b).key());
        });
        int k = Math.min(n, 10);
        List<Integer> selIndices = new ArrayList<>(ranked.subList(0, k));
        Collections.sort(selIndices);
        return optimizeUnifiedOddSubset(
                fullList, selIndices, curScore, maxLocalCols, nodeLimit, mipTimeLimitMs,
                orderWidths, orderWIdx, m, bitWords, physSorted, archive, oddKeySet, minW,
                subSolver, deadlineNanos);
    }

    private static OddLnsStepResult optimizeUnifiedOddSubset(
            List<SeqUse> fullList,
            List<Integer> selIndices,
            ScoreTuple curScore,
            int maxLocalCols,
            int nodeLimit,
            long mipTimeLimitMs,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<PhysPat> physSorted,
            Set<SeqKey> archive,
            Set<SeqKey> oddKeySet,
            int minW,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        int nOrd = orderWidths.length;
        int n = fullList.size();
        int[] subDemand = new int[nOrd];
        int[] subDemByW = new int[m];
        int subCars = 0;
        int subOddCap = 0;
        int subOneCap = 0;
        List<SeqUse> subItems = new ArrayList<>(selIndices.size());
        Set<Integer> selSet = new HashSet<>(selIndices);
        for (int idx : selIndices) {
            SeqUse su = fullList.get(idx);
            subItems.add(su);
            int c = su.count();
            subCars += c;
            if ((c & 1) == 1) subOddCap++;
            if (c == 1) subOneCap++;
            for (int t = 0; t < su.key().oids.length; t++) {
                int oid = su.key().oids[t];
                int q = su.key().counts[t] * c;
                subDemand[oid] += q;
                subDemByW[orderWIdx[oid]] += q;
            }
        }

        List<SeqKey> localCands = buildLocalCandidates(
                subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                physSorted, archive, oddKeySet, minW, maxLocalCols);

        Set<String> outsidePhys = new HashSet<>();
        for (int i = 0; i < n; i++) {
            if (!selSet.contains(i)) {
                outsidePhys.add(fullList.get(i).key().physSig);
            }
        }

        long subDl = subDeadline(deadlineNanos, SAFE_FINALIZE_RESERVE_MS, mipTimeLimitMs + 400L);
        Map<SeqKey, Integer> newSub;
        try {
            newSub = solveUnifiedOddMip(
                    subDemand, subCars, localCands, outsidePhys, subItems,
                    subItems.size(), subOddCap, subOneCap, nodeLimit, mipTimeLimitMs, 0.25,
                    subSolver, subDl);
        } catch (RuntimeException ex) {
            ComputationCancellation.check();
            if (isTimeoutOrBudgetExhausted(ex, deadlineNanos, SAFE_FINALIZE_RESERVE_MS + 350L)) {
                return new OddLnsStepResult(false, true, localCands.size(), null);
            }
            throw ex;
        }
        if (newSub == null || newSub.isEmpty()) {
            return new OddLnsStepResult(false, false, localCands.size(), null);
        }

        Map<SeqKey, Integer> candFull = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            if (!selSet.contains(i)) {
                candFull.merge(fullList.get(i).key(), fullList.get(i).count(), Integer::sum);
            }
        }
        for (var e : newSub.entrySet()) {
            candFull.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        ScoreTuple candScore = evaluateFullMap(candFull);
        boolean improved = candScore.oneCar <= curScore.oneCar
                && candScore.oddCar <= Math.max(2, curScore.oddCar)
                && candScore.compareTo(curScore) < 0;
        return new OddLnsStepResult(improved, false, localCands.size(), improved ? candFull : null);
    }

    private static Map<SeqKey, Integer> solveUnifiedOddMip(
            int[] demands,
            int exactCars,
            List<SeqKey> candList,
            Set<String> existingPhys,
            List<SeqUse> warmStartItems,
            int maxGroups,
            int maxOdd,
            int maxOne,
            int nodeLimit,
            long timeLimitMs,
            double physBonus,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        return solveUnifiedOddMip(demands, exactCars, candList, existingPhys, warmStartItems, maxGroups, maxOdd, maxOne,
                nodeLimit, timeLimitMs, physBonus, subSolver, deadlineNanos, null);
    }

    private static Map<SeqKey, Integer> solveUnifiedOddMip(
            int[] demands,
            int exactCars,
            List<SeqKey> candList,
            Set<String> existingPhys,
            List<SeqUse> warmStartItems,
            int maxGroups,
            int maxOdd,
            int maxOne,
            int nodeLimit,
            long timeLimitMs,
            double physBonus,
            HsSprSubSolver subSolver,
            long deadlineNanos,
            TailLimit tailLimit
    ) {
        List<Integer> activeOids = new ArrayList<>();
        int[] oidToRow = new int[demands.length];
        Arrays.fill(oidToRow, -1);
        for (int i = 0; i < demands.length; i++) {
            if (demands[i] > 0) {
                oidToRow[i] = activeOids.size();
                activeOids.add(i);
            }
        }
        int nAct = activeOids.size();
        List<SeqKey> colsClean = new ArrayList<>(candList.size());
        List<Integer> capList = new ArrayList<>(candList.size());
        for (SeqKey sk : candList) {
            int cap = sk.cap(demands, exactCars);
            if (cap >= 1) {
                colsClean.add(sk);
                capList.add(cap);
            }
        }
        int q = colsClean.size();
        if (q == 0) return null;

        // 变量：u_0..u_{q-1} (偶数半车数), y_0..y_{q-1} (激活), odd_0..odd_{q-1} (奇车), one_0..one_{q-1} (1车)
        // 真实车数 x_j = 2 * u_j + odd_j
        int nVars = 4 * q;
        int nRows = nAct + 1 + 3 + 4 * q;
        HsSprSubSolver.RowSense[] sense = new HsSprSubSolver.RowSense[nRows];
        double[] rhs = new double[nRows];
        for (int r = 0; r < nAct; r++) {
            sense[r] = HsSprSubSolver.RowSense.EQ;
            rhs[r] = demands[activeOids.get(r)];
        }
        sense[nAct] = HsSprSubSolver.RowSense.EQ;
        rhs[nAct] = exactCars;
        int grpRow = nAct + 1;
        int oddRow = nAct + 2;
        int oneRow = nAct + 3;
        sense[grpRow] = HsSprSubSolver.RowSense.LE;
        rhs[grpRow] = maxGroups;
        sense[oddRow] = HsSprSubSolver.RowSense.LE;
        rhs[oddRow] = maxOdd;
        sense[oneRow] = HsSprSubSolver.RowSense.LE;
        rhs[oneRow] = maxOne;

        int linkBase = nAct + 4;
        for (int j = 0; j < q; j++) {
            int rBase = linkBase + j * 4;
            sense[rBase] = HsSprSubSolver.RowSense.LE;     // 2u + odd - cap*y <= 0
            sense[rBase + 1] = HsSprSubSolver.RowSense.GE; // 2u + odd - y >= 0
            sense[rBase + 2] = HsSprSubSolver.RowSense.GE; // 2u + odd - 2y + one >= 0
            sense[rBase + 3] = HsSprSubSolver.RowSense.LE; // odd - y <= 0
        }

        int demNnz = 0;
        for (SeqKey sk : colsClean) demNnz += sk.oids.length;
        int nnz = (demNnz + q * 4) // u_j
                + (q * 5)          // y_j
                + (demNnz + q * 6) // odd_j
                + (q * 2);         // one_j
        int[] colPtr = new int[nVars + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int ptr = 0;

        // 1) u_j
        for (int j = 0; j < q; j++) {
            colPtr[j] = ptr;
            SeqKey sk = colsClean.get(j);
            for (int t = 0; t < sk.oids.length; t++) {
                rowIdx[ptr] = oidToRow[sk.oids[t]];
                rowVal[ptr] = 2.0 * sk.counts[t];
                ptr++;
            }
            rowIdx[ptr] = nAct;
            rowVal[ptr] = 2.0;
            ptr++;
            int rBase = linkBase + j * 4;
            rowIdx[ptr] = rBase;
            rowVal[ptr] = 2.0;
            ptr++;
            rowIdx[ptr] = rBase + 1;
            rowVal[ptr] = 2.0;
            ptr++;
            rowIdx[ptr] = rBase + 2;
            rowVal[ptr] = 2.0;
            ptr++;
        }
        // 2) y_j
        for (int j = 0; j < q; j++) {
            colPtr[q + j] = ptr;
            rowIdx[ptr] = grpRow;
            rowVal[ptr] = 1.0;
            ptr++;
            int rBase = linkBase + j * 4;
            rowIdx[ptr] = rBase;
            rowVal[ptr] = -capList.get(j);
            ptr++;
            rowIdx[ptr] = rBase + 1;
            rowVal[ptr] = -1.0;
            ptr++;
            rowIdx[ptr] = rBase + 2;
            rowVal[ptr] = -2.0;
            ptr++;
            rowIdx[ptr] = rBase + 3;
            rowVal[ptr] = -1.0;
            ptr++;
        }
        // 3) odd_j
        for (int j = 0; j < q; j++) {
            colPtr[2 * q + j] = ptr;
            SeqKey sk = colsClean.get(j);
            for (int t = 0; t < sk.oids.length; t++) {
                rowIdx[ptr] = oidToRow[sk.oids[t]];
                rowVal[ptr] = sk.counts[t];
                ptr++;
            }
            rowIdx[ptr] = nAct;
            rowVal[ptr] = 1.0;
            ptr++;
            rowIdx[ptr] = oddRow;
            rowVal[ptr] = 1.0;
            ptr++;
            int rBase = linkBase + j * 4;
            rowIdx[ptr] = rBase;
            rowVal[ptr] = 1.0;
            ptr++;
            rowIdx[ptr] = rBase + 1;
            rowVal[ptr] = 1.0;
            ptr++;
            rowIdx[ptr] = rBase + 2;
            rowVal[ptr] = 1.0;
            ptr++;
            rowIdx[ptr] = rBase + 3;
            rowVal[ptr] = 1.0;
            ptr++;
        }
        // 4) one_j
        for (int j = 0; j < q; j++) {
            colPtr[3 * q + j] = ptr;
            rowIdx[ptr] = oneRow;
            rowVal[ptr] = 1.0;
            ptr++;
            rowIdx[ptr] = linkBase + j * 4 + 2;
            rowVal[ptr] = 1.0;
            ptr++;
        }
        colPtr[nVars] = ptr;

        double[] obj = new double[nVars];
        double[] lb = new double[nVars];
        double[] ub = new double[nVars];
        boolean[] integ = new boolean[nVars];
        Arrays.fill(integ, true);
        for (int j = 0; j < q; j++) {
            SeqKey sk = colsClean.get(j);
            ub[j] = capList.get(j) / 2;
            double newPhysPen = existingPhys.contains(sk.physSig) ? 0.0 : physBonus;
            obj[q + j] = 1000.0 + (sk.mixed ? 0.5 : 0.0) + newPhysPen;
            ub[q + j] = 1.0;
            obj[2 * q + j] = 2.0;
            ub[2 * q + j] = 1.0;
            obj[3 * q + j] = 30.0;
            ub[3 * q + j] = 1.0;
        }

        double[] warm = null;
        if (warmStartItems != null && !warmStartItems.isEmpty()) {
            Map<SeqKey, Integer> wMap = new HashMap<>();
            for (SeqUse su : warmStartItems) wMap.put(su.key(), su.count());
            warm = new double[nVars];
            int hintSum = 0;
            for (int j = 0; j < q; j++) {
                int v = wMap.getOrDefault(colsClean.get(j), 0);
                if (v > 0) {
                    warm[j] = v / 2;
                    warm[q + j] = 1.0;
                    warm[2 * q + j] = (v & 1);
                    warm[3 * q + j] = (v == 1) ? 1.0 : 0.0;
                    hintSum += v;
                }
            }
            if (hintSum != exactCars) {
                warm = null;
            }
        }

        var model = new HsSprSubSolver.MipModel(nVars, nRows, obj, lb, ub, integ, sense, rhs,
                colPtr, rowIdx, rowVal, warm, nodeLimit, timeLimitMs);
        if (tailLimit != null) model = tailLimit.apply(model, colsClean, true);
        HsSprSubSolver.MipResult res = subSolver.solveMip(model, deadlineNanos);
        if (!res.feasible()) return null;
        Map<SeqKey, Integer> out = new TreeMap<>();
        for (int j = 0; j < q; j++) {
            int u = (int) Math.round(res.values()[j]);
            int odd = (int) Math.round(res.values()[2 * q + j]);
            int val = u * 2 + odd;
            if (val > 0) out.put(colsClean.get(j), val);
        }
        return out;
    }

    private static List<Integer> selectPolishSubset(List<SeqUse> curList, int pr, int slices, int kTarget) {
        int n = curList.size();
        Set<Integer> selected = new LinkedHashSet<>();
        List<Integer> frags = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (curList.get(i).count() <= 1 || curList.get(i).key().mixed) {
                frags.add(i);
            }
        }
        if (frags.isEmpty()) {
            for (int i = 0; i < n; i++) {
                if (curList.get(i).count() <= 2) frags.add(i);
            }
        }
        if (!frags.isEmpty()) {
            int pos = ((pr - 1) * frags.size()) / Math.max(1, slices);
            selected.add(frags.get(Math.min(frags.size() - 1, Math.max(0, pos))));
        } else {
            selected.add(Math.min(n - 1, Math.max(0, pr - 1)));
        }
        expandSubsetByOverlap(curList, selected, Math.min(n, kTarget), true);
        List<Integer> sorted = new ArrayList<>(selected);
        Collections.sort(sorted);
        return sorted;
    }

    private static void expandSubsetByOverlap(
            List<SeqUse> list,
            Set<Integer> selected,
            int kTarget,
            boolean preferSmall
    ) {
        int n = list.size();
        @SuppressWarnings("unchecked")
        Set<Integer>[] itemOids = new Set[n];
        @SuppressWarnings("unchecked")
        Set<Integer>[] itemWs = new Set[n];
        for (int i = 0; i < n; i++) {
            itemOids[i] = new HashSet<>();
            itemWs[i] = new HashSet<>();
            SeqKey sk = list.get(i).key();
            for (int oid : sk.oids) itemOids[i].add(oid);
            for (int w : sk.widths) itemWs[i].add(w);
        }
        while (selected.size() < kTarget) {
            Set<Integer> selO = new HashSet<>();
            Set<Integer> selW = new HashSet<>();
            for (int idx : selected) {
                selO.addAll(itemOids[idx]);
                selW.addAll(itemWs[idx]);
            }
            int bestJ = -1;
            double bestScore = -1e18;
            for (int j = 0; j < n; j++) {
                if (selected.contains(j)) continue;
                int overlapO = countOverlap(selO, itemOids[j]);
                int overlapW = countOverlap(selW, itemWs[j]);
                int cnt = list.get(j).count();
                double smallBonus = preferSmall && cnt < 4 ? 35.0 : 0.0;
                double sc = (overlapO * 5 + overlapW * 2) * 100.0 + smallBonus - cnt * 0.5 - j * 1e-4;
                if (sc > bestScore) {
                    bestScore = sc;
                    bestJ = j;
                }
            }
            if (bestJ < 0) break;
            selected.add(bestJ);
        }
    }

    private static void splitFullToOddAndHalf(
            Map<SeqKey, Integer> full,
            List<SeqUse> outOdd,
            Map<SeqKey, Integer> outHalf
    ) {
        outOdd.clear();
        outHalf.clear();
        for (var e : full.entrySet()) {
            int cars = e.getValue();
            if (cars <= 0) continue;
            if ((cars & 1) == 1) {
                outOdd.add(new SeqUse(e.getKey(), cars));
            } else {
                outHalf.put(e.getKey(), cars / 2);
            }
        }
    }

    private static int[] computeHalfDemands(Map<SeqKey, Integer> halfSeq, int nOrd) {
        int[] dem = new int[nOrd];
        for (var e : halfSeq.entrySet()) {
            int cars = e.getValue();
            if (cars <= 0) continue;
            SeqKey sk = e.getKey();
            for (int t = 0; t < sk.oids.length; t++) {
                dem[sk.oids[t]] += sk.counts[t] * cars;
            }
        }
        return dem;
    }

    private static int sumValues(Map<SeqKey, Integer> map) {
        int sum = 0;
        for (int v : map.values()) sum += v;
        return sum;
    }

    private static long subDeadline(long parentDeadlineNanos, long reserveMs, long budgetMs) {
        long now = System.nanoTime();
        long target = now + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        if (parentDeadlineNanos <= 0L) {
            return target;
        }
        long safe = parentDeadlineNanos - TimeUnit.MILLISECONDS.toNanos(reserveMs);
        return Math.min(safe, target);
    }

    private static boolean isTimeoutOrBudgetExhausted(RuntimeException ex, long parentDeadlineNanos, long reserveMs) {
        if (ex instanceof ComputationTimeout) {
            return true;
        }
        return remainingMs(parentDeadlineNanos) <= reserveMs;
    }

    private static String subsetSignature(boolean use3var, List<SeqUse> items) {
        StringBuilder sb = new StringBuilder(items.size() * 16);
        sb.append(use3var ? '3' : '2').append('|');
        for (SeqUse su : items) {
            sb.append(Arrays.toString(su.key().oids))
                    .append(':')
                    .append(Arrays.toString(su.key().counts))
                    .append('x')
                    .append(su.count())
                    .append(';');
        }
        return sb.toString();
    }

    private static long remainingMs(long deadlineNanos) {
        if (deadlineNanos <= 0L) return 30_000L;
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }
}
