package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 物理→序号贪心指派与局部/全局候选池生成模块（Layer 1，仅依赖 {@link HsSprModel}）。
 */
final class HsSprGreedyAndCandidates {
    private HsSprGreedyAndCandidates() {}

    static Map<HsSprModel.SeqKey, Integer> greedyAssignPhys(
            int nOrd,
            int[] orderWidths,
            int[] origOrderDemands,
            int[] orderWIdx,
            int[] demands,
            int m,
            Map<HsSprModel.PhysPat, Integer> physSol
    ) {
        int[] rem = demands.clone();
        @SuppressWarnings("unchecked")
        List<Integer>[] byWi = new List[m];
        for (int i = 0; i < m; i++) byWi[i] = new ArrayList<>();
        for (int i = 0; i < nOrd; i++) byWi[orderWIdx[i]].add(i);

        List<Map.Entry<HsSprModel.PhysPat, Integer>> pats = new ArrayList<>(physSol.entrySet());
        pats.sort((a, b) -> {
            int r = Integer.compare(b.getValue(), a.getValue());
            return r != 0 ? r : a.getKey().sig().compareTo(b.getKey().sig());
        });

        Map<HsSprModel.SeqKey, Integer> seqCounts = new TreeMap<>();
        for (var entry : pats) {
            HsSprModel.PhysPat pat = entry.getKey();
            int remCars = entry.getValue();
            while (remCars > 0) {
                int[] chosen = new int[pat.wIdx().length];
                int maxBatch = remCars;
                boolean pureOk = true;
                for (int k = 0; k < pat.wIdx().length; k++) {
                    int wi = pat.wIdx()[k], c = pat.cnts()[k];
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
                    for (int k = 0; k < pat.wIdx().length; k++) {
                        kd.put(chosen[k], pat.cnts()[k]);
                        rem[chosen[k]] -= pat.cnts()[k] * maxBatch;
                    }
                    seqCounts.merge(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()), maxBatch, Integer::sum);
                    remCars -= maxBatch;
                } else {
                    Map<Integer, Integer> kd = new HashMap<>();
                    for (int k = 0; k < pat.wIdx().length; k++) {
                        int wi = pat.wIdx()[k], need = pat.cnts()[k];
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
                    seqCounts.merge(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()), 1, Integer::sum);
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
    static Map<HsSprModel.SeqKey, Integer> greedyAssignPhysAligned(
            int nOrd,
            int[] orderWidths,
            int[] origOrderDemands,
            int[] orderWIdx,
            int[] demands,
            int m,
            Map<HsSprModel.PhysPat, Integer> physSol
    ) {
        int[] rem = demands.clone();
        @SuppressWarnings("unchecked")
        List<Integer>[] byWi = new List[m];
        for (int i = 0; i < m; i++) byWi[i] = new ArrayList<>();
        for (int i = 0; i < nOrd; i++) byWi[orderWIdx[i]].add(i);

        List<Map.Entry<HsSprModel.PhysPat, Integer>> pats = new ArrayList<>(physSol.entrySet());
        pats.sort((a, b) -> {
            int r = Integer.compare(b.getValue(), a.getValue());
            return r != 0 ? r : a.getKey().sig().compareTo(b.getKey().sig());
        });

        Map<HsSprModel.SeqKey, Integer> seqCounts = new TreeMap<>();
        for (var entry : pats) {
            HsSprModel.PhysPat pat = entry.getKey();
            int remCars = entry.getValue();
            while (remCars > 0) {
                int L = pat.wIdx().length;
                TreeSet<Integer> candBatches = new TreeSet<>(Collections.reverseOrder());
                candBatches.add(remCars);
                for (int k = 0; k < L; k++) {
                    int wi = pat.wIdx()[k], c = pat.cnts()[k];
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
                        int wi = pat.wIdx()[k], c = pat.cnts()[k];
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
                        kd.put(bestChosen[k], pat.cnts()[k]);
                        rem[bestChosen[k]] -= pat.cnts()[k] * bestBatch;
                    }
                    seqCounts.merge(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()), bestBatch, Integer::sum);
                    remCars -= bestBatch;
                } else {
                    Map<Integer, Integer> kd = new HashMap<>();
                    for (int k = 0; k < L; k++) {
                        int wi = pat.wIdx()[k], need = pat.cnts()[k];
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
                    seqCounts.merge(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()), mb, Integer::sum);
                    remCars -= mb;
                }
            }
        }
        return seqCounts;
    }

    /**
     * 为 HiGHS 初始 2-var MIP 补充跨全订单的精确清零纯单与双单混切候选列（突破 top-4 订单截断盲区）。
     */
    static void addBatchAlignedInitCands(
            HsSprModel.PhysPat pat,
            List<Integer>[] hByW,
            int[] halfDemands,
            int halfCars,
            int[] orderWidths,
            int[] orderWIdx,
            Set<HsSprModel.SeqKey> pureCands,
            Set<HsSprModel.SeqKey> mixedExtras
    ) {
        int L = pat.wIdx().length;
        TreeSet<Integer> batches = new TreeSet<>(Collections.reverseOrder());
        for (int k = 0; k < L; k++) {
            int wi = pat.wIdx()[k], c = pat.cnts()[k];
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
                int wi = pat.wIdx()[k], c = pat.cnts()[k];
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
            List<HsSprModel.SeqKey> gen = new ArrayList<>(4);
            HsSprModel.enumerateSeqCombos(pat, perW, 0, new HashMap<>(), gen, orderWidths, orderWIdx, 4);
            pureCands.addAll(gen);
            addedBatches++;
        }

        // 同宽多条（c >= 2）的等批量双单混切对齐候选进入 archive 供 LNS 局部子问题使用（不增加 3c 全局 2-var 难度）
        for (int splitPos = 0; splitPos < L; splitPos++) {
            int wiS = pat.wIdx()[splitPos], cS = pat.cnts()[splitPos];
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
                        mixedExtras.add(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()));
                        pairAdded++;
                    }
                } else if (cS >= 3 && same.size() >= 2) {
                    if (cS == 4 && same.size() >= 4) {
                        Map<Integer, Integer> kd = new HashMap<>();
                        for (int t = 0; t < 4; t++) kd.put(same.get(t), 1);
                        if (fillOtherWidthsForBatch(pat, splitPos, b, hByW, halfDemands, kd)) {
                            mixedExtras.add(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()));
                            pairAdded++;
                        }
                    } else if (cS == 4 && b % 2 == 0) {
                        Map<Integer, Integer> kd = new HashMap<>();
                        kd.put(same.get(0), 2);
                        kd.put(same.get(1), 2);
                        if (fillOtherWidthsForBatch(pat, splitPos, b / 2, hByW, halfDemands, kd)) {
                            mixedExtras.add(HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth()));
                            pairAdded++;
                        }
                    }
                }
            }
        }
    }

    private static boolean fillOtherWidthsForBatch(
            HsSprModel.PhysPat pat,
            int skipPos,
            int batch,
            List<Integer>[] hByW,
            int[] halfDemands,
            Map<Integer, Integer> kd
    ) {
        for (int k = 0; k < pat.wIdx().length; k++) {
            if (k == skipPos) continue;
            int wi = pat.wIdx()[k], c = pat.cnts()[k];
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

    static List<HsSprModel.SeqKey> buildLocalCandidates(
            List<HsSprModel.SeqUse> subItems,
            int[] subDemand,
            int[] subDemByW,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<HsSprModel.PhysPat> physSorted,
            Set<HsSprModel.SeqKey> archive,
            Set<HsSprModel.SeqKey> oddKeys,
            int minW,
            int maxTotal
    ) {
        Set<HsSprModel.SeqKey> candSet = new TreeSet<>();
        for (HsSprModel.SeqUse su : subItems) candSet.add(su.key());

        long[] invActive = new long[bitWords];
        Arrays.fill(invActive, ~0L);
        for (int wi = 0; wi < m; wi++) {
            if (subDemByW[wi] > 0) {
                invActive[wi >>> 6] &= ~(1L << (wi & 63));
            }
        }

        for (HsSprModel.SeqKey ak : archive) {
            if (HsSprModel.fitsDemands(ak, subDemand)) candSet.add(ak);
        }
        for (HsSprModel.SeqKey ok : oddKeys) {
            if (HsSprModel.fitsDemands(ok, subDemand)) candSet.add(ok);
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

        List<HsSprModel.PhysPat> localPhys = new ArrayList<>();
        for (HsSprModel.PhysPat p : physSorted) {
            boolean maskOk = true;
            for (int w = 0; w < bitWords; w++) {
                if ((p.bitmask()[w] & invActive[w]) != 0L) { maskOk = false; break; }
            }
            if (!maskOk) continue;
            boolean capOk = true;
            for (int k = 0; k < p.wIdx().length; k++) {
                if (subDemByW[p.wIdx()[k]] < p.cnts()[k]) { capOk = false; break; }
            }
            if (capOk) localPhys.add(p);
        }

        record ScoredSeq(double score, HsSprModel.SeqKey key) {}
        List<ScoredSeq> scoredPures = new ArrayList<>();
        int purePhysLimit = Math.min(localPhys.size(), 280);
        for (int pIdx = 0; pIdx < purePhysLimit; pIdx++) {
            HsSprModel.PhysPat pat = localPhys.get(pIdx);
            List<List<Integer>> perW = new ArrayList<>(pat.wIdx().length);
            boolean possible = true;
            for (int k = 0; k < pat.wIdx().length; k++) {
                int wi = pat.wIdx()[k], c = pat.cnts()[k];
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
            List<HsSprModel.SeqKey> gen = new ArrayList<>();
            HsSprModel.enumerateSeqCombos(pat, perW, 0, new HashMap<>(), gen, orderWidths, orderWIdx, 120);
            for (HsSprModel.SeqKey sk : gen) {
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
                        + (pat.totalWidth() - minW) * 2.0;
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
            HsSprModel.PhysPat pat = localPhys.get(pIdx);
            for (int splitPos = 0; splitPos < pat.wIdx().length; splitPos++) {
                int wiS = pat.wIdx()[splitPos], cS = pat.cnts()[splitPos];
                if (cS < 2 || localByWi[wiS].size() < 2) continue;
                Map<Integer, Integer> base = new HashMap<>();
                boolean baseOk = true;
                for (int pos = 0; pos < pat.wIdx().length; pos++) {
                    if (pos == splitPos) continue;
                    int wi = pat.wIdx()[pos], c = pat.cnts()[pos];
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
                            HsSprModel.SeqKey sk = HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth());
                            if (candSet.contains(sk)) continue;
                            int cap = sk.cap(subDemand, Integer.MAX_VALUE);
                            int cl = 0, om = 0;
                            for (int t = 0; t < sk.oids.length; t++) {
                                if (subDemand[sk.oids[t]] == sk.counts[t] * cap) cl++;
                                if ((subDemand[sk.oids[t]] & 1) == 1 && (sk.counts[t] & 1) == 1) om++;
                            }
                            double sc = cl * 1200.0 + om * 500.0 + Math.min(cap, 15) * 30.0 + (pat.totalWidth() - minW);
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

    static List<HsSprModel.SeqKey> buildGlobalPolishPool(
            Map<HsSprModel.SeqKey, Integer> curHalfSeq,
            Set<HsSprModel.SeqKey> oddKeys,
            Set<HsSprModel.SeqKey> archive,
            int[] halfDemands,
            int extraCap
    ) {
        Set<HsSprModel.SeqKey> keep = new TreeSet<>(curHalfSeq.keySet());
        for (HsSprModel.SeqKey ok : oddKeys) {
            if (HsSprModel.fitsDemands(ok, halfDemands)) keep.add(ok);
        }
        record Scored(int score, HsSprModel.SeqKey key) {}
        List<Scored> extras = new ArrayList<>();
        for (HsSprModel.SeqKey ak : archive) {
            if (keep.contains(ak) || !HsSprModel.fitsDemands(ak, halfDemands)) continue;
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

    static List<HsSprModel.SeqKey> trimInitCands(
            Set<HsSprModel.SeqKey> cands,
            Set<HsSprModel.SeqKey> mustKeys,
            List<HsSprModel.SeqUse> oddUses,
            int[] halfDemands,
            int halfCars,
            int maxCols
    ) {
        if (cands.size() <= maxCols) return new ArrayList<>(cands);
        Set<HsSprModel.SeqKey> keep = new TreeSet<>(mustKeys);
        for (HsSprModel.SeqUse ou : oddUses) {
            if (cands.contains(ou.key())) keep.add(ou.key());
        }
        List<HsSprModel.SeqKey> extras = new ArrayList<>();
        for (HsSprModel.SeqKey sk : cands) {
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

    static List<HsSprModel.SeqKey> trimInitCandsHighs(
            Set<HsSprModel.SeqKey> cands,
            Set<HsSprModel.SeqKey> mustKeys,
            List<HsSprModel.SeqUse> oddUses,
            int[] halfDemands,
            int halfCars,
            int maxCols
    ) {
        if (cands.size() <= maxCols) return new ArrayList<>(cands);
        Set<HsSprModel.SeqKey> keep = new TreeSet<>(mustKeys);
        for (HsSprModel.SeqUse ou : oddUses) {
            if (cands.contains(ou.key())) keep.add(ou.key());
        }
        record ScoredInit(double score, HsSprModel.SeqKey key) {}
        List<ScoredInit> extras = new ArrayList<>();
        for (HsSprModel.SeqKey sk : cands) {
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
}
