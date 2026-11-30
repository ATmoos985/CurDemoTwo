package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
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
 *   <li>多基择优 + 固定步数确定性 2-var/3-var 半空间微邻域 LNS（叠加物理刀组复用权重 + 奇数基重入合并）；</li>
 *   <li>按物理刀型聚类并无损输出显式 {@link SlittingResult.SequenceBlock}，彻底规避输出端压扁退化。</li>
 * </ol>
 */
final class HsSprSequenceOptimizer {
    private static final double EPS = 1e-7;
    private static final int GF2_NODE_LIMIT = 300;
    private static final int PHYS_SEED_POOL_CAP = 800;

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
            Set<SeqKey> archive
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

        // 1. 物理连续松弛下界 Z_LB
        List<PhysPat> physSorted = buildSortedPhysPats(ep);
        int zLb = computePhysicalLpBound(ep, subSolver, deadlineNanos);
        if (zLb <= 0) {
            return GroupOutcome.fallback("严格 0 超产区间连续 LP 不可行", ep.patternCount());
        }
        if (zLb < 6 || totalOrderQty < 16) {
            return GroupOutcome.fallback("极小批量算例保持标准精确通道", ep.patternCount());
        }

        // 2. 订单级 GF(2) 奇数基求解
        List<List<SeqKey>> oddBases = findOddBases(
                nOrd, orderWidths, orderDemands, orderWIdx, widths,
                physSorted, zLb, problem.minWidthMm(), problem.maxWidthMm(),
                subSolver, deadlineNanos);
        boolean allOrdersEvenAndEvenLb = (zLb % 2 == 0) && Arrays.stream(orderDemands).allMatch(d -> (d & 1) == 0);
        if (oddBases.isEmpty() && !allOrdersEvenAndEvenLb) {
            return GroupOutcome.fallback("无法在 0 超产前提下构造满足总车数奇偶的订单级 GF(2) 基", ep.patternCount());
        }

        // 3. 多基初筛与零单车优先择优（eval_bases = 2）
        int evalBasesLimit = 2;
        InitCandidate bestInit = screenCandidateBases(
                nOrd, orderWidths, orderDemands, orderWIdx, widths, ep.demands(),
                physSorted, zLb, problem.maxWidthMm(), allOrdersEvenAndEvenLb,
                oddBases, evalBasesLimit, subSolver, deadlineNanos);
        if (bestInit == null) {
            return GroupOutcome.fallback("半空间奇偶中和方案不可行，已回退标准精确解", ep.patternCount());
        }

        // 4. 固定步数确定性 2-var / 3-var 半空间微邻域 LNS
        int[] roundsCfg = resolveDeterministicRounds(nOrd, problem.timeLimitSeconds(), subSolver.roundScale());
        int rounds2v = roundsCfg[0];
        int rounds3v = roundsCfg[1];
        int nodeLim2v = roundsCfg[2];
        int nodeLim3v = roundsCfg[3];
        boolean smallSymmetric = nOrd <= 25;

        int bitWords = (m + 63) / 64;
        Set<SeqKey> archive = new TreeSet<>(bestInit.archive());
        Set<SeqKey> oddKeySet = new TreeSet<>();
        for (SeqUse ou : bestInit.oddUses()) {
            oddKeySet.add(ou.key());
            archive.add(ou.key());
        }

        Map<SeqKey, Integer> curHalfSeq = new TreeMap<>(bestInit.halfSeq());
        ScoreTuple curScore = evaluateLifted(bestInit.oddUses(), curHalfSeq);
        SplittableRandom rng = new SplittableRandom(202705L);

        int totalRounds = rounds2v + rounds3v;
        for (int rnd = 1; rnd <= totalRounds; rnd++) {
            if (remainingMs(deadlineNanos) <= 1_200L) {
                break;
            }
            ComputationCancellation.check();
            boolean use3var = rnd > rounds2v;
            List<SeqUse> curList = sortedEntries(curHalfSeq);
            int n = curList.size();
            if (n <= 1) {
                break;
            }
            int kTarget = smallSymmetric
                    ? Math.min(n, 5)
                    : Math.min(n, 6 + (rnd % 3));
            List<Integer> selIndices = selectLnsSubset(curList, rnd, kTarget, rng);

            int[] subDemand = new int[nOrd];
            int[] subDemByW = new int[m];
            int subCars = 0;
            List<SeqUse> subItems = new ArrayList<>(selIndices.size());
            Set<Integer> selSet = new HashSet<>(selIndices);
            for (int idx : selIndices) {
                SeqUse su = curList.get(idx);
                subItems.add(su);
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
                    physSorted, archive, oddKeySet, problem.minWidthMm(), use3var ? 240 : 300);

            Set<String> outsidePhys = new HashSet<>();
            for (int i = 0; i < n; i++) {
                if (!selSet.contains(i)) {
                    outsidePhys.add(curList.get(i).key().physSig);
                }
            }
            for (SeqUse ou : bestInit.oddUses()) {
                outsidePhys.add(ou.key().physSig);
            }

            Map<SeqKey, Integer> newSub = solveHalfSpaceMip(
                    subDemand, subCars, localCands, outsidePhys, subItems,
                    use3var, use3var ? nodeLim3v : nodeLim2v, 2_500L,
                    subItems.size(), 30.0, 0.25, subSolver, deadlineNanos);
            if (newSub == null || newSub.isEmpty()) {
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
            ScoreTuple candScore = evaluateLifted(bestInit.oddUses(), candHalf);
            if (candScore.compareTo(curScore) < 0) {
                curHalfSeq = candHalf;
                curScore = candScore;
            }
        }

        // 5. 全局 3-var Polish（携带 curHalfSeq 暖启动）
        if (remainingMs(deadlineNanos) > 1_500L) {
            List<SeqKey> polishPool = buildGlobalPolishPool(
                    curHalfSeq, oddKeySet, archive, bestInit.halfDemands(), 300);
            Set<String> curPhys = new HashSet<>();
            for (SeqKey k : curHalfSeq.keySet()) curPhys.add(k.physSig);
            for (SeqUse ou : bestInit.oddUses()) curPhys.add(ou.key().physSig);
            Map<SeqKey, Integer> polished = solveHalfSpaceMip(
                    bestInit.halfDemands(), bestInit.halfCars(), polishPool, curPhys, sortedEntries(curHalfSeq),
                    true, 18, 12_000L, curHalfSeq.size(), 30.0, 0.25, subSolver, deadlineNanos);
            if (polished != null && !polished.isEmpty()
                    && evaluateLifted(bestInit.oddUses(), polished).compareTo(curScore) < 0) {
                curHalfSeq = polished;
            }
        }

        // 6. 抬升、验证并按物理刀型聚类输出显式 SequenceBlocks
        Map<SeqKey, Integer> lifted = liftHalfSpace(bestInit.oddUses(), curHalfSeq);
        return assembleGroupOutcome(
                problem, lengthMm, surfaceTreatment, groupOrders,
                orderDemands, zLb, ep.patternCount(), lifted);
    }

    private static int[] resolveDeterministicRounds(int numOrders, int timeLimitSeconds, double roundScale) {
        double timeScale = timeLimitSeconds >= 45 ? 1.0 : Math.max(0.25, timeLimitSeconds / 50.0);
        double combinedScale = timeScale * Math.max(0.3, Math.min(1.0, roundScale));
        if (numOrders <= 15) {
            int r2 = Math.max(4, (int) Math.round(10 * combinedScale));
            int r3 = Math.max(3, (int) Math.round(6 * combinedScale));
            return new int[]{r2, r3, 15, 12};
        }
        if (numOrders <= 25) {
            int r2 = Math.max(5, (int) Math.round(14 * combinedScale));
            int r3 = Math.max(4, (int) Math.round(10 * combinedScale));
            return new int[]{r2, r3, 18, 14};
        }
        int r2 = Math.max(5, (int) Math.round(26 * combinedScale));
        int r3 = Math.max(3, (int) Math.round(16 * combinedScale));
        return new int[]{r2, r3, 16, 14};
    }

    private static List<PhysPat> buildSortedPhysPats(HighsPatternEnumerator.EnumeratedPatterns ep) {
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
        list.sort((a, b) -> {
            int cmp = Integer.compare(b.totalWidth, a.totalWidth);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.wIdx.length, b.wIdx.length);
            if (cmp != 0) return cmp;
            return a.sig.compareTo(b.sig);
        });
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

        int maxTry = 6;
        List<OddColMeta> tier1Items = new ArrayList<>();
        List<OddColMeta> allPoolItems = new ArrayList<>(chosenPool.values());
        for (OddColMeta om : allPoolItems) {
            if (om.cap >= 3) tier1Items.add(om);
        }

        List<List<SeqKey>> bases = new ArrayList<>(
                solveGf2Bases(tier1Items, nOrd, orderDemands, zLb, maxW, maxTry, subSolver, deadlineNanos));
        if (bases.size() < maxTry) {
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
            List<PhysPat> physSorted,
            int zLb,
            int maxWidthMm,
            boolean allowZeroOddBase,
            List<List<SeqKey>> oddBases,
            int evalBasesLimit,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<InitCandidate> candidates = new ArrayList<>();
        if (allowZeroOddBase) {
            InitCandidate zeroCand = buildSingleBaseCandidate(
                    List.of(), nOrd, orderWidths, orderDemands, orderWIdx, widths,
                    physSorted, zLb, maxWidthMm, 0, subSolver, deadlineNanos);
            if (zeroCand != null) {
                candidates.add(zeroCand);
            }
        }

        int[] minTakeReqs = new int[]{3, 1};
        for (int minTakeReq : minTakeReqs) {
            if (!candidates.isEmpty()) break;
            int[] prefSchedule = minTakeReq >= 3 ? new int[]{5, 3, 7} : new int[]{5, 3, 7, 1};
            for (List<SeqKey> base : oddBases) {
                if (remainingMs(deadlineNanos) < 1_500L || candidates.size() >= evalBasesLimit) break;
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
                    InitCandidate cand = buildSingleBaseCandidate(
                            oddUses, nOrd, orderWidths, orderDemands, orderWIdx, widths,
                            physSorted, zLb, maxWidthMm, totOddCars, subSolver, deadlineNanos);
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
            int totOddCars,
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

        // 解紧凑物理种子 MIP
        Map<PhysPat, Integer> physSeedSol = solveHalfSpacePhysSeed(
                halfPhys, halfDemByW, halfCars, m, subSolver, deadlineNanos);
        if (physSeedSol == null || physSeedSol.isEmpty()) return null;

        Map<SeqKey, Integer> halfGreedy = greedyAssignPhys(
                nOrd, orderWidths, orderDemands, orderWIdx, halfDemands, m, physSeedSol);

        Set<SeqKey> cands = new TreeSet<>(halfGreedy.keySet());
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
            if (!pok) continue;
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

        List<SeqKey> candList = trimInitCands(cands, halfGreedy.keySet(), oddUses, halfDemands, halfCars, 340);
        Map<SeqKey, Integer> half2Var = solveHalfSpaceMip(
                halfDemands, halfCars, candList, Set.of(), sortedEntries(halfGreedy),
                false, 10, 8_000L, halfGreedy.size(), 30.0, 0.0, subSolver, deadlineNanos);
        Map<SeqKey, Integer> chosenHalf = (half2Var != null && !half2Var.isEmpty() && half2Var.size() <= halfGreedy.size())
                ? half2Var : halfGreedy;

        ScoreTuple score = evaluateLifted(oddUses, chosenHalf);
        return new InitCandidate(score, oddUses, halfDemands, halfCars, chosenHalf, cands);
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

        HsSprSubSolver.LpResult lp0 = subSolver.solveLp(
                new HsSprSubSolver.LpModel(nFull, ma, ones, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                deadlineNanos);
        if (!lp0.feasible() || Math.ceil(lp0.objective() - EPS) > halfCars) {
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

        // 解物理种子 min sum y_p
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
        for (int j = 0; j < k; j++) {
            mUb[j] = caps[poolIndices.get(j)];
            mObj[k + j] = 1.0;
            mUb[k + j] = 1.0;
        }

        HsSprSubSolver.MipResult res = subSolver.solveMip(
                new HsSprSubSolver.MipModel(nVars, nRows, mObj, mLb, mUb, mInteg, sense, rhs,
                        mColPtr, mRowIdx, mRowVal, null, 8, 12_000L),
                deadlineNanos);
        if (!res.feasible()) return null;
        Map<PhysPat, Integer> sol = new LinkedHashMap<>();
        for (int j = 0; j < k; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) {
                sol.put(halfPhys.get(poolIndices.get(j)), val);
            }
        }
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

        HsSprSubSolver.MipResult res = subSolver.solveMip(
                new HsSprSubSolver.MipModel(nVars, nRows, obj, lb, ub, integ, sense, rhs,
                        colPtr, rowIdx, rowVal, warm, nodeLimit, timeLimitMs),
                deadlineNanos);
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
                double sc = (overlapO * 5 + overlapW * 2) * 100.0
                        + (curList.get(j).count() == 1 ? 20.0 : 0.0)
                        - curList.get(j).count() * 0.5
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
        Map<SeqKey, Integer> full = liftHalfSpace(oddUses, halfSeq);
        int odd = 0, one = 0, lt4 = 0, le5 = 0, mix = 0;
        Set<String> phys = new HashSet<>();
        for (var e : full.entrySet()) {
            int cars = e.getValue();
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

    private static long remainingMs(long deadlineNanos) {
        if (deadlineNanos <= 0L) return 30_000L;
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }
}
