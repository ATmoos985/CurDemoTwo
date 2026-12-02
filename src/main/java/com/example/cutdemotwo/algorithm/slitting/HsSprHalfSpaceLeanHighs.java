package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeSet;

/**
 * HiGHS 小规模与高维大空间轻量多物理种子求解器（Layer 1，仅依赖 {@link HsSprModel} 与 {@link HsSprSubSolver}）。
 */
final class HsSprHalfSpaceLeanHighs {
    private HsSprHalfSpaceLeanHighs() {}

    /**
     * HiGHS 小规模（{@code nOrd <= 28}）及高维大空间（{@code |P| > 15,000}）轻量多物理种子求解器（100% 确定性）：
     * 仅 5 次含 {@code sum(x) == halfCars} 的 IR-L1 稀疏发现 + 2 组互补轻量化 MIP 种子（紧致池+奇数基复用 vs 宽均衡池+纯单位权重）。
     */
    static List<Map<HsSprModel.PhysPat, Integer>> solveHalfSpacePhysSeedsLeanHighs(
            List<HsSprModel.PhysPat> halfPhys,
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
        for (HsSprModel.PhysPat p : halfPhys) {
            if (p.totalWidth() > maxPatW) maxPatW = p.totalWidth();
        }
        long sHalf = (long) halfCars * maxPatW - totalHalfWidthArea;
        if (sHalf < 0L) return List.of();

        List<HsSprModel.PhysPat> validPhys = new ArrayList<>(halfPhys.size());
        int[] rawCaps = new int[halfPhys.size()];
        int validNnz = 0;
        for (HsSprModel.PhysPat p : halfPhys) {
            int cap = halfCars;
            for (int k = 0; k < p.wIdx().length; k++) {
                cap = Math.min(cap, halfDemByW[p.wIdx()[k]] / p.cnts()[k]);
            }
            int sp = maxPatW - p.totalWidth();
            if (sp > 0) {
                long uSlk = sHalf / sp;
                if (uSlk < cap) cap = (int) uSlk;
            }
            if (cap >= 1) {
                rawCaps[validPhys.size()] = cap;
                validPhys.add(p);
                validNnz += p.wIdx().length + 1;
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
            HsSprModel.PhysPat p = validPhys.get(j);
            for (int k = 0; k < p.wIdx().length; k++) {
                rowIdx[ptr] = wiToRow[p.wIdx()[k]];
                rowVal[ptr] = p.cnts()[k];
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
            HsSprModel.PhysPat p = validPhys.get(j);
            int u = caps[j];
            ub[j] = u;
            invU[j] = 1.0 / (u + 1.0);
            if (oddPhysSigs.contains(p.sig())) {
                mandatoryIdx.add(j);
            }
            int sp = maxPatW - p.totalWidth();
            slackPen[j] = 1.0 + sp / (avgSlack * 4.0 + 10.0);
            distinct[j] = p.wIdx().length;
        }

        long tIrl1 = System.nanoTime();
        HsSprSubSolver.LpResult lp0 = subSolver.solveLp(
                new HsSprSubSolver.LpModel(nValid, lpRows, invU, lb, ub, lpSense, lpRhs, colPtr, rowIdx, rowVal),
                deadlineNanos);
        if (!lp0.feasible()) {
            HsSprModel.emitProfile("3a.IR-L1稀疏列选取", tIrl1, "feasible=false,nValid=" + nValid);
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
                ? HsSprModel.rangeList(nValid)
                : pickHighsPhysPool(validPhys, ma, wiToRow, nValid, k1Cap, mandatoryIdx, finalSupp, allSupp, colScore, caps);
        HsSprModel.emitProfile("3a.IR-L1稀疏列选取", tIrl1, "nFull=" + halfPhys.size() + ",nValid=" + nValid + ",supp=" + allSupp.size() + ",pool1=" + pool1.size());

        List<Map<HsSprModel.PhysPat, Integer>> seeds = new ArrayList<>(2);
        int nl1 = tightBudget ? 8 : (nOrd <= 28 ? 8 : 14);
        double wOdd1 = (nOrd > 28 && oddPhysSigs.size() >= 2) ? 0.25 : 1.0;
        Map<HsSprModel.PhysPat, Integer> s1 = solveLeanPhysSeedMip(
                validPhys, pool1, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                oddPhysSigs, wOdd1, nl1, 15_000L, subSolver, deadlineNanos);
        if (s1 != null && !s1.isEmpty()) {
            seeds.add(s1);
        }

        if (!tightBudget && nOrd > 28 && nValid > 400) {
            int k2Cap = Math.min(nValid, Math.max(460, Math.min(680, ma * 15)));
            List<Integer> pool2 = pickHighsPhysPool(
                    validPhys, ma, wiToRow, nValid, k2Cap, mandatoryIdx, finalSupp, allSupp, colScore, caps);
            Map<HsSprModel.PhysPat, Integer> s2 = solveLeanPhysSeedMip(
                    validPhys, pool2, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                    oddPhysSigs, 1.0, 10, 15_000L, subSolver, deadlineNanos);
            if (s2 != null && !s2.isEmpty()) {
                seeds.add(s2);
            }
        }
        if (seeds.isEmpty() && nValid > pool1.size()) {
            List<Integer> wider = pickHighsPhysPool(
                    validPhys, ma, wiToRow, nValid, Math.min(nValid, 800), mandatoryIdx, finalSupp, allSupp, colScore, caps);
            Map<HsSprModel.PhysPat, Integer> sFb = solveLeanPhysSeedMip(
                    validPhys, wider, caps, colPtr, rowIdx, rowVal, lpRhs, ma, halfCars,
                    oddPhysSigs, 1.0, 8, 15_000L, subSolver, deadlineNanos);
            if (sFb != null && !sFb.isEmpty()) {
                seeds.add(sFb);
            }
        }
        return seeds;
    }

    private static List<Integer> pickHighsPhysPool(
            List<HsSprModel.PhysPat> validPhys,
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
                HsSprModel.PhysPat p = validPhys.get(idx);
                for (int wi : p.wIdx()) {
                    int r = wiToRow[wi];
                    if (r >= 0) widthCov[r]++;
                }
            }
            record RemItem(int score, int idx) {}
            List<RemItem> rem = new ArrayList<>(nValid - sel.size());
            for (int j = 0; j < nValid; j++) {
                if (!sel.contains(j)) {
                    HsSprModel.PhysPat p = validPhys.get(j);
                    int sc = p.totalWidth() + Math.min(caps[j], 30) * 6;
                    rem.add(new RemItem(sc, j));
                }
            }
            rem.sort((a, b) -> {
                int c = Integer.compare(b.score, a.score);
                return c != 0 ? c : Integer.compare(a.idx, b.idx);
            });
            for (RemItem it : rem) {
                if (sel.size() >= poolLimit) break;
                HsSprModel.PhysPat p = validPhys.get(it.idx);
                boolean helpsStarved = false;
                for (int wi : p.wIdx()) {
                    int r = wiToRow[wi];
                    if (r >= 0 && widthCov[r] < 4) {
                        helpsStarved = true;
                        break;
                    }
                }
                if (helpsStarved && sel.add(it.idx)) {
                    for (int wi : p.wIdx()) {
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

    private static Map<HsSprModel.PhysPat, Integer> solveLeanPhysSeedMip(
            List<HsSprModel.PhysPat> validPhys,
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
            HsSprModel.PhysPat pat = validPhys.get(orig);
            mUb[j] = caps[orig];
            boolean reusedOddPhys = oddReuseWeight < 0.99 && oddPhysSigs.contains(pat.sig());
            mObj[k + j] = (reusedOddPhys ? oddReuseWeight : 1.0) + j * 1e-7;
            mUb[k + j] = 1.0;
        }

        HsSprSubSolver.MipResult res = subSolver.solveMip(
                new HsSprSubSolver.MipModel(nVars, nRows, mObj, mLb, mUb, mInteg, sense, rhs,
                        mColPtr, mRowIdx, mRowVal, null, seedNodeLim, timeLimitMs),
                deadlineNanos);
        if (!res.feasible()) {
            HsSprModel.emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=false,k=" + k + ",nl=" + seedNodeLim);
            return null;
        }
        Map<HsSprModel.PhysPat, Integer> sol = new LinkedHashMap<>();
        for (int j = 0; j < k; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) {
                sol.put(validPhys.get(poolIndices.get(j)), val);
            }
        }
        HsSprModel.emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=true,k=" + k + ",nl=" + seedNodeLim + ",wOdd=" + oddReuseWeight + ",physPats=" + sol.size());
        return sol;
    }
}
