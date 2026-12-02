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
 * 半空间物理种子求解器（标准 IR-L1 与 HiGHS 中等宽幅紧致池，Layer 1，仅依赖 {@link HsSprModel} 与 {@link HsSprSubSolver}）。
 */
final class HsSprHalfSpaceSeedSolver {
    private HsSprHalfSpaceSeedSolver() {}

    static Map<HsSprModel.PhysPat, Integer> solveHalfSpacePhysSeed(
            List<HsSprModel.PhysPat> halfPhys,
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
            HsSprModel.PhysPat p = halfPhys.get(j);
            int cap = halfCars;
            for (int k = 0; k < p.wIdx().length; k++) {
                cap = Math.min(cap, halfDemByW[p.wIdx()[k]] / p.cnts()[k]);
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
            HsSprModel.PhysPat p = halfPhys.get(j);
            for (int k = 0; k < p.wIdx().length; k++) {
                rowIdx[ptr] = wiToRow[p.wIdx()[k]];
                rowVal[ptr] = p.cnts()[k];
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
        if (!lp0.feasible() || Math.ceil(lp0.objective() - HsSprModel.EPS) > halfCars) {
            HsSprModel.emitProfile("3a.IR-L1稀疏列选取", tIrl1, "feasible=false,nFull=" + nFull);
            return null;
        }

        List<Integer> poolIndices;
        if (nFull <= HsSprModel.PHYS_SEED_POOL_CAP) {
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
            if (chosen.size() < HsSprModel.PHYS_SEED_POOL_CAP) {
                List<int[]> extras = new ArrayList<>();
                for (int j = 0; j < nFull; j++) {
                    if (!chosen.contains(j)) {
                        int sc = halfPhys.get(j).totalWidth() + Math.min(caps[j], 30) * 5;
                        extras.add(new int[]{sc, j});
                    }
                }
                extras.sort((a, b) -> Integer.compare(b[0], a[0]));
                int need = Math.min(extras.size(), HsSprModel.PHYS_SEED_POOL_CAP - chosen.size());
                for (int i = 0; i < need; i++) chosen.add(extras.get(i)[1]);
            }
            poolIndices = new ArrayList<>(chosen);
        }
        HsSprModel.emitProfile("3a.IR-L1稀疏列选取", tIrl1, "nFull=" + nFull + ",pool=" + poolIndices.size());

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
            HsSprModel.emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=false,k=" + k);
            return null;
        }
        Map<HsSprModel.PhysPat, Integer> sol = new LinkedHashMap<>();
        for (int j = 0; j < k; j++) {
            int val = (int) Math.round(res.values()[j]);
            if (val > 0) {
                sol.put(halfPhys.get(poolIndices.get(j)), val);
            }
        }
        HsSprModel.emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=true,k=" + k + ",physPats=" + sol.size());
        return sol;
    }

    /**
     * HiGHS 中等宽幅区间（{@code |P| <= 15,000}）紧致物理种子求解器（100% 确定性）：
     * 施加精确余量上界 {@code u_slk} + 含 {@code sum(x)==halfCars} 多起点 IR-L1 紧致池（{@code k <= 260}）
     * + {@code x_j >= y_j} 与宽幅集合覆盖割平面（{@code nl=60}，{@code timeLimit=15s} 保证节点上限终止）。
     */
    static Map<HsSprModel.PhysPat, Integer> solveHalfSpacePhysSeedTightHighs(
            List<HsSprModel.PhysPat> halfPhys,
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
        for (HsSprModel.PhysPat p : halfPhys) {
            if (p.totalWidth() > maxPatW) maxPatW = p.totalWidth();
        }
        long sHalf = (long) halfCars * maxPatW - totalHalfWidthArea;
        if (sHalf < 0L) return null;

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
        if (nValid == 0) return null;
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
        double[] exactHits = new double[nValid];
        double[] maxRatio = new double[nValid];
        double avgSlack = Math.max(1.0, (double) sHalf / Math.max(1, halfCars));
        for (int j = 0; j < nValid; j++) {
            HsSprModel.PhysPat p = validPhys.get(j);
            int u = caps[j];
            ub[j] = u;
            invU[j] = 1.0 / u;
            int sp = maxPatW - p.totalWidth();
            slackPen[j] = 1.0 + sp / (avgSlack * 4.0 + 10.0);
            distinct[j] = p.wIdx().length;
            int hits = 0;
            double ratio = 0.0;
            for (int k = 0; k < p.wIdx().length; k++) {
                int dem = halfDemByW[p.wIdx()[k]];
                int prod = p.cnts()[k] * u;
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
            HsSprModel.emitProfile("3a.IR-L1稀疏列选取", tIrl1, "feasible=false,nValid=" + nValid);
            return null;
        }

        int targetPoolCap = nValid <= 400 ? nValid : 260;
        List<Integer> poolIndices;
        double[] colScore = new double[nValid];
        int[] colHits = new int[nValid];
        Set<Integer> finalSupp = new HashSet<>();
        Set<Integer> allSupp = new HashSet<>();
        if (nValid <= targetPoolCap) {
            poolIndices = HsSprModel.rangeList(nValid);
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
        HsSprModel.emitProfile("3a.IR-L1稀疏列选取", tIrl1, "nFull=" + halfPhys.size() + ",nValid=" + nValid + ",supp=" + allSupp.size() + ",pool=" + poolIndices.size());

        int seedNodeLim = timeLimitSeconds <= 15 ? 15 : 60;
        Map<HsSprModel.PhysPat, Integer> sol = solveTightPhysSeedMip(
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

    private static Map<HsSprModel.PhysPat, Integer> solveTightPhysSeedMip(
            List<HsSprModel.PhysPat> validPhys,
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
        HsSprModel.emitProfile("3b.半空间物理种子MIP", tSeedMip, "feasible=true,k=" + k + ",nl=" + seedNodeLim + ",physPats=" + sol.size());
        return sol;
    }
}
