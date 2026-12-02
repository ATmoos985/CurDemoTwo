package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * 半空间 2-var/3-var MIP、奇偶联合微邻域 LNS 与局部 Polish 求解器（Layer 2A，仅依赖 {@link HsSprModel}、{@link HsSprSubSolver} 与 {@link HsSprGreedyAndCandidates}）。
 */
final class HsSprMipNeighborhoodSolver {
    private HsSprMipNeighborhoodSolver() {}

    static Map<HsSprModel.SeqKey, Integer> solveHalfSpaceMip(
            int[] demands,
            int exactCars,
            List<HsSprModel.SeqKey> candList,
            Set<String> existingPhys,
            List<HsSprModel.SeqUse> warmStartItems,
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

    static Map<HsSprModel.SeqKey, Integer> solveHalfSpaceMip(
            int[] demands,
            int exactCars,
            List<HsSprModel.SeqKey> candList,
            Set<String> existingPhys,
            List<HsSprModel.SeqUse> warmStartItems,
            boolean use3var,
            int nodeLimit,
            long timeLimitMs,
            int maxGroups,
            double penU1,
            double physBonus,
            HsSprSubSolver subSolver,
            long deadlineNanos,
            HsSprModel.TailLimit tailLimit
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
        List<HsSprModel.SeqKey> colsClean = new ArrayList<>(candList.size());
        List<Integer> capList = new ArrayList<>(candList.size());
        for (HsSprModel.SeqKey sk : candList) {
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
        for (HsSprModel.SeqKey sk : colsClean) nnz += sk.oids.length;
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
            HsSprModel.SeqKey sk = colsClean.get(j);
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
            HsSprModel.SeqKey sk = colsClean.get(j);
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
            Map<HsSprModel.SeqKey, Integer> wMap = new HashMap<>();
            for (HsSprModel.SeqUse su : warmStartItems) wMap.put(su.key(), su.count());
            warm = new double[nVars];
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
        Map<HsSprModel.SeqKey, Integer> out = new TreeMap<>();
        for (int j = 0; j < q; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) out.put(colsClean.get(j), val);
        }
        return out;
    }

    static List<Integer> selectLnsSubset(
            List<HsSprModel.SeqUse> curList,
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
            HsSprModel.SeqKey sk = curList.get(i).key();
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
                int overlapO = HsSprModel.countOverlap(selO, itemOids[j]);
                int overlapW = HsSprModel.countOverlap(selW, itemWs[j]);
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

    static HsSprModel.OddLnsStepResult runOddInclusiveNeighborhood(
            Map<HsSprModel.SeqKey, Integer> curFull,
            HsSprModel.ScoreTuple curScore,
            int ornd,
            int kTarget,
            int maxLocalCols,
            int nodeLimit,
            long mipTimeLimitMs,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<HsSprModel.PhysPat> physSorted,
            Set<HsSprModel.SeqKey> archive,
            Set<HsSprModel.SeqKey> oddKeySet,
            int minW,
            HsSprSubSolver subSolver,
            long deadlineNanos,
            SplittableRandom rng
    ) {
        List<HsSprModel.SeqUse> fullList = HsSprModel.sortedEntries(curFull);
        int n = fullList.size();
        if (n <= 2) {
            return new HsSprModel.OddLnsStepResult(false, false, 0, null);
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

    static HsSprModel.OddLnsStepResult runSmallScaleTailOddPolish(
            Map<HsSprModel.SeqKey, Integer> curFull,
            HsSprModel.ScoreTuple curScore,
            int maxLocalCols,
            int nodeLimit,
            long mipTimeLimitMs,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<HsSprModel.PhysPat> physSorted,
            Set<HsSprModel.SeqKey> archive,
            Set<HsSprModel.SeqKey> oddKeySet,
            int minW,
            HsSprSubSolver subSolver,
            long deadlineNanos
    ) {
        List<HsSprModel.SeqUse> fullList = HsSprModel.sortedEntries(curFull);
        int n = fullList.size();
        if (n <= 2) {
            return new HsSprModel.OddLnsStepResult(false, false, 0, null);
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

    private static HsSprModel.OddLnsStepResult optimizeUnifiedOddSubset(
            List<HsSprModel.SeqUse> fullList,
            List<Integer> selIndices,
            HsSprModel.ScoreTuple curScore,
            int maxLocalCols,
            int nodeLimit,
            long mipTimeLimitMs,
            int[] orderWidths,
            int[] orderWIdx,
            int m,
            int bitWords,
            List<HsSprModel.PhysPat> physSorted,
            Set<HsSprModel.SeqKey> archive,
            Set<HsSprModel.SeqKey> oddKeySet,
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
        List<HsSprModel.SeqUse> subItems = new ArrayList<>(selIndices.size());
        Set<Integer> selSet = new HashSet<>(selIndices);
        for (int idx : selIndices) {
            HsSprModel.SeqUse su = fullList.get(idx);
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

        List<HsSprModel.SeqKey> localCands = HsSprGreedyAndCandidates.buildLocalCandidates(
                subItems, subDemand, subDemByW, orderWidths, orderWIdx, m, bitWords,
                physSorted, archive, oddKeySet, minW, maxLocalCols);

        Set<String> outsidePhys = new HashSet<>();
        for (int i = 0; i < n; i++) {
            if (!selSet.contains(i)) {
                outsidePhys.add(fullList.get(i).key().physSig);
            }
        }

        long subDl = HsSprModel.subDeadline(deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS, mipTimeLimitMs + 400L);
        Map<HsSprModel.SeqKey, Integer> newSub;
        try {
            newSub = solveUnifiedOddMip(
                    subDemand, subCars, localCands, outsidePhys, subItems,
                    subItems.size(), subOddCap, subOneCap, nodeLimit, mipTimeLimitMs, 0.25,
                    subSolver, subDl);
        } catch (RuntimeException ex) {
            ComputationCancellation.check();
            if (HsSprModel.isTimeoutOrBudgetExhausted(ex, deadlineNanos, HsSprModel.SAFE_FINALIZE_RESERVE_MS + 350L)) {
                return new HsSprModel.OddLnsStepResult(false, true, localCands.size(), null);
            }
            throw ex;
        }
        if (newSub == null || newSub.isEmpty()) {
            return new HsSprModel.OddLnsStepResult(false, false, localCands.size(), null);
        }

        Map<HsSprModel.SeqKey, Integer> candFull = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            if (!selSet.contains(i)) {
                candFull.merge(fullList.get(i).key(), fullList.get(i).count(), Integer::sum);
            }
        }
        for (var e : newSub.entrySet()) {
            candFull.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        HsSprModel.ScoreTuple candScore = HsSprModel.evaluateFullMap(candFull);
        boolean improved = candScore.oneCar() <= curScore.oneCar()
                && candScore.oddCar() <= Math.max(2, curScore.oddCar())
                && candScore.compareTo(curScore) < 0;
        return new HsSprModel.OddLnsStepResult(improved, false, localCands.size(), improved ? candFull : null);
    }

    static Map<HsSprModel.SeqKey, Integer> solveUnifiedOddMip(
            int[] demands,
            int exactCars,
            List<HsSprModel.SeqKey> candList,
            Set<String> existingPhys,
            List<HsSprModel.SeqUse> warmStartItems,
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

    static Map<HsSprModel.SeqKey, Integer> solveUnifiedOddMip(
            int[] demands,
            int exactCars,
            List<HsSprModel.SeqKey> candList,
            Set<String> existingPhys,
            List<HsSprModel.SeqUse> warmStartItems,
            int maxGroups,
            int maxOdd,
            int maxOne,
            int nodeLimit,
            long timeLimitMs,
            double physBonus,
            HsSprSubSolver subSolver,
            long deadlineNanos,
            HsSprModel.TailLimit tailLimit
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
        List<HsSprModel.SeqKey> colsClean = new ArrayList<>(candList.size());
        List<Integer> capList = new ArrayList<>(candList.size());
        for (HsSprModel.SeqKey sk : candList) {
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
        for (HsSprModel.SeqKey sk : colsClean) demNnz += sk.oids.length;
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
            HsSprModel.SeqKey sk = colsClean.get(j);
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
            HsSprModel.SeqKey sk = colsClean.get(j);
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
            HsSprModel.SeqKey sk = colsClean.get(j);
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
            Map<HsSprModel.SeqKey, Integer> wMap = new HashMap<>();
            for (HsSprModel.SeqUse su : warmStartItems) wMap.put(su.key(), su.count());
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
        Map<HsSprModel.SeqKey, Integer> out = new TreeMap<>();
        for (int j = 0; j < q; j++) {
            int u = (int) Math.round(res.values()[j]);
            int odd = (int) Math.round(res.values()[2 * q + j]);
            int val = u * 2 + odd;
            if (val > 0) out.put(colsClean.get(j), val);
        }
        return out;
    }

    static List<Integer> selectPolishSubset(List<HsSprModel.SeqUse> curList, int pr, int slices, int kTarget) {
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
            List<HsSprModel.SeqUse> list,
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
            HsSprModel.SeqKey sk = list.get(i).key();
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
                int overlapO = HsSprModel.countOverlap(selO, itemOids[j]);
                int overlapW = HsSprModel.countOverlap(selW, itemWs[j]);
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
}
