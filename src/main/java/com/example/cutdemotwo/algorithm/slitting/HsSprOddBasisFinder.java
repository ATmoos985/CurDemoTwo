package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 订单级 {@code GF(2)} 奇数基求解与覆盖枚举模块（Layer 1，仅依赖 {@link HsSprModel} 与 {@link HsSprSubSolver}）。
 */
final class HsSprOddBasisFinder {
    private HsSprOddBasisFinder() {}

    static List<List<HsSprModel.SeqKey>> findOddBases(
            int nOrd,
            int[] orderWidths,
            int[] orderDemands,
            int[] orderWIdx,
            int[] widths,
            List<HsSprModel.PhysPat> physSorted,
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
        Map<HsSprModel.SeqKey, HsSprModel.OddColMeta> uniq = new LinkedHashMap<>();
        int[] oddCoverCnt = new int[nOrd];

        int scanLimit = Math.min(physSorted.size(), 5_000);
        for (int pIdx = 0; pIdx < scanLimit; pIdx++) {
            HsSprModel.PhysPat pat = physSorted.get(pIdx);
            if (pat.totalWidth() < widthFloor) {
                continue;
            }
            // 纯单候选
            List<List<Integer>> perWOpts = new ArrayList<>(pat.wIdx().length);
            boolean ok = true;
            for (int k = 0; k < pat.wIdx().length; k++) {
                int wi = pat.wIdx()[k];
                int c = pat.cnts()[k];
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
                    HsSprModel.SeqKey sk = HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth());
                    if (addOddCol(uniq, sk, hits, pat.totalWidth(), orderDemands)) {
                        incrementOddCover(kd, oddSet, oddCoverCnt);
                    }
                }
            }

            // 同宽多奇数订单全对混切（修补 >=3 笔同宽奇数订单只覆盖前 2 笔的漏洞）
            for (int pos = 0; pos < pat.wIdx().length; pos++) {
                int wiS = pat.wIdx()[pos];
                int cS = pat.cnts()[pos];
                if (cS < 2 || oddByWi[wiS].size() < 2) continue;
                Map<Integer, Integer> base = new HashMap<>();
                boolean baseOk = true;
                for (int p2 = 0; p2 < pat.wIdx().length; p2++) {
                    if (p2 == pos) continue;
                    int wi2 = pat.wIdx()[p2];
                    int c2 = pat.cnts()[p2];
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
                            HsSprModel.SeqKey sk = HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth());
                            if (addOddCol(uniq, sk, countOddHits(kd, oddSet), pat.totalWidth(), orderDemands)) {
                                incrementOddCover(kd, oddSet, oddCoverCnt);
                            }
                        } else if ((remC & 1) == 0 && orderDemands[o1] >= 1 + remC) {
                            Map<Integer, Integer> kd = new HashMap<>(base);
                            kd.put(o1, 1 + remC);
                            kd.put(o2, 1);
                            HsSprModel.SeqKey sk = HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth());
                            if (addOddCol(uniq, sk, countOddHits(kd, oddSet), pat.totalWidth(), orderDemands)) {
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
            for (HsSprModel.PhysPat pat : physSorted) {
                boolean match = false;
                for (int k = 0; k < pat.wIdx().length; k++) {
                    if (pat.wIdx()[k] == targetWi && (pat.cnts()[k] & 1) == 1 && orderDemands[targetO] >= pat.cnts()[k]) {
                        match = true;
                        break;
                    }
                }
                if (!match) continue;
                Map<Integer, Integer> kd = new HashMap<>();
                boolean ok = true;
                for (int k = 0; k < pat.wIdx().length; k++) {
                    int wi = pat.wIdx()[k];
                    int c = pat.cnts()[k];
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
                    HsSprModel.SeqKey sk = HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth());
                    if (addOddCol(uniq, sk, countOddHits(kd, oddSet), pat.totalWidth(), orderDemands)) {
                        oddCoverCnt[targetO]++;
                    }
                }
            }
        }

        // 精简挑选 GF(2) 列池 + 补充全偶调节列（应对全偶或总车数奇偶调节）
        Map<HsSprModel.SeqKey, HsSprModel.OddColMeta> chosenPool = new TreeMap<>();
        Map<Integer, List<HsSprModel.OddColMeta>> byOdd = new HashMap<>();
        for (HsSprModel.OddColMeta meta : uniq.values()) {
            for (int i = 0; i < meta.key().oids.length; i++) {
                int oid = meta.key().oids[i];
                if (oddSet.contains(oid) && (meta.key().counts[i] & 1) == 1) {
                    byOdd.computeIfAbsent(oid, k -> new ArrayList<>()).add(meta);
                }
            }
        }
        Comparator<HsSprModel.OddColMeta> oddRankCmp = (a, b) -> {
            int c = Integer.compare(b.cap() >= 3 ? 1 : 0, a.cap() >= 3 ? 1 : 0);
            if (c != 0) return c;
            c = Integer.compare(b.oddHits(), a.oddHits());
            if (c != 0) return c;
            c = Integer.compare(b.totalWidth(), a.totalWidth());
            if (c != 0) return c;
            c = Integer.compare(b.cap(), a.cap());
            return c != 0 ? c : a.key().compareTo(b.key());
        };
        for (int oid : oddOids) {
            List<HsSprModel.OddColMeta> lst = byOdd.get(oid);
            if (lst == null) continue;
            lst.sort(oddRankCmp);
            for (int i = 0; i < Math.min(55, lst.size()); i++) {
                chosenPool.put(lst.get(i).key(), lst.get(i));
            }
        }
        List<HsSprModel.OddColMeta> allMetas = new ArrayList<>(uniq.values());
        allMetas.sort(oddRankCmp);
        for (int i = 0; i < Math.min(260, allMetas.size()); i++) {
            chosenPool.put(allMetas.get(i).key(), allMetas.get(i));
        }

        int evenAdded = 0;
        int evenScan = Math.min(physSorted.size(), 2_000);
        for (int pIdx = 0; pIdx < evenScan && evenAdded < 90; pIdx++) {
            HsSprModel.PhysPat pat = physSorted.get(pIdx);
            if (pat.totalWidth() < widthFloor) continue;
            Map<Integer, Integer> kd = new HashMap<>();
            boolean ok = true;
            for (int k = 0; k < pat.wIdx().length; k++) {
                int wi = pat.wIdx()[k];
                int c = pat.cnts()[k];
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
                HsSprModel.SeqKey sk = HsSprModel.buildSeqKey(kd, orderWidths, orderWIdx, pat.totalWidth(), pat.rollWidth());
                if (!chosenPool.containsKey(sk)) {
                    int cap = sk.cap(orderDemands, zLb);
                    if (cap >= 3) {
                        chosenPool.put(sk, new HsSprModel.OddColMeta(sk, 0, pat.totalWidth(), cap));
                        evenAdded++;
                    }
                }
            }
        }

        int maxTry = nOrd <= 28 ? 4 : 3;
        List<HsSprModel.OddColMeta> tier1Items = new ArrayList<>();
        List<HsSprModel.OddColMeta> allPoolItems = new ArrayList<>(chosenPool.values());
        for (HsSprModel.OddColMeta om : allPoolItems) {
            if (om.cap() >= 3) tier1Items.add(om);
        }

        List<List<HsSprModel.SeqKey>> bases = new ArrayList<>(
                solveGf2Bases(tier1Items, nOrd, orderDemands, zLb, maxW, maxTry, subSolver, deadlineNanos));
        int minNeedBeforeTier2 = nOrd <= 28 ? 3 : 2;
        if (bases.size() < minNeedBeforeTier2) {
            Set<String> seenSigs = new HashSet<>();
            for (List<HsSprModel.SeqKey> b : bases) seenSigs.add(HsSprModel.baseSignature(b));
            List<List<HsSprModel.SeqKey>> t2Bases = solveGf2Bases(allPoolItems, nOrd, orderDemands, zLb, maxW, maxTry - bases.size(), subSolver, deadlineNanos);
            for (List<HsSprModel.SeqKey> b : t2Bases) {
                if (seenSigs.add(HsSprModel.baseSignature(b))) {
                    bases.add(b);
                }
            }
        }
        return bases;
    }

    private static List<List<HsSprModel.SeqKey>> solveGf2Bases(
            List<HsSprModel.OddColMeta> items,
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
            HsSprModel.SeqKey sk = items.get(j).key();
            for (int oid : sk.oids) orderCovCols.get(oid).add(j);
        }
        int extraUbRows = 0;
        for (int i = 0; i < nOrd; i++) {
            if (!orderCovCols.get(i).isEmpty()) extraUbRows++;
        }

        List<List<HsSprModel.SeqKey>> out = new ArrayList<>();
        List<List<Integer>> cuts = new ArrayList<>();

        for (int iter = 0; iter < limit; iter++) {
            if (HsSprModel.remainingMs(deadlineNanos) < 300L) break;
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
                HsSprModel.SeqKey sk = items.get(j).key();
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
                HsSprModel.OddColMeta om = items.get(j);
                obj[j] = 100.0 + (maxW - om.totalWidth()) * 0.25 + (om.cap() < 3 ? 500.0 : (om.cap() < 5 ? 15.0 : 0.0));
                ub[j] = 1.0;
            }
            for (int v = q; v < nVars; v++) ub[v] = 20.0;

            HsSprSubSolver.MipResult res = subSolver.solveMip(
                    new HsSprSubSolver.MipModel(nVars, totalRows, obj, lb, ub, integ, sense, rhs,
                            colPtr, rowIdx, rowVal, null, HsSprModel.GF2_NODE_LIMIT, 10_000L),
                    deadlineNanos);
            if (!res.feasible()) break;
            List<Integer> chosenJ = new ArrayList<>();
            List<HsSprModel.SeqKey> chosenKeys = new ArrayList<>();
            for (int j = 0; j < q; j++) {
                if (res.values()[j] > 0.5) {
                    chosenJ.add(j);
                    chosenKeys.add(items.get(j).key());
                }
            }
            if (chosenJ.isEmpty()) break;
            Collections.sort(chosenKeys);
            out.add(chosenKeys);
            cuts.add(chosenJ);
        }
        return out;
    }

    private static void enumerateOddCombos(
            HsSprModel.PhysPat pat,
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
        int c = pat.cnts()[idx];
        for (int oid : perWOpts.get(idx)) {
            cur.put(oid, c);
            enumerateOddCombos(pat, perWOpts, idx + 1, cur, out, maxGen);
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
            Map<HsSprModel.SeqKey, HsSprModel.OddColMeta> uniq,
            HsSprModel.SeqKey sk,
            int oddHits,
            int tw,
            int[] orderDemands
    ) {
        if (uniq.containsKey(sk)) return false;
        int cap = sk.cap(orderDemands, Integer.MAX_VALUE);
        if (cap < 1) return false;
        uniq.put(sk, new HsSprModel.OddColMeta(sk, oddHits, tw, cap));
        return true;
    }

    private static void incrementOddCover(Map<Integer, Integer> kd, Set<Integer> oddSet, int[] oddCoverCnt) {
        for (var e : kd.entrySet()) {
            if (oddSet.contains(e.getKey()) && (e.getValue() & 1) == 1) {
                oddCoverCnt[e.getKey()]++;
            }
        }
    }
}
