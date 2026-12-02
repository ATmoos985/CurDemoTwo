package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * {@link HighsNativeMpsSolver} 的 MPS 模型构造、稀疏候选池筛选与响应装配辅助类。
 */
final class HighsNativeMpsModels {
    private HighsNativeMpsModels() {}

    static HighsProcessBridge.MpsModel buildNativeOvercapModel(
            String name,
            HighsPatternEnumerator.EnumeratedPatterns ep,
            double[] d,
            long totalDemandStrips,
            int overCap,
            double mOver,
            boolean mip
    ) {
        int m = ep.widthCount();
        int n0 = ep.patternCount();
        int numRows = m + 1;
        double[] obj = new double[n0];
        for (int j = 0; j < n0; j++) {
            obj[j] = mOver * ep.totalStrips()[j] + 1.0;
        }
        double[] lb = new double[n0];
        double[] ub = new double[n0];
        Arrays.fill(ub, Double.POSITIVE_INFINITY);
        boolean[] intVar = null;
        if (mip) {
            intVar = new boolean[n0];
            Arrays.fill(intVar, true);
        }
        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        Arrays.fill(senses, 0, m, HighsProcessBridge.MpsSense.GE);
        senses[m] = HighsProcessBridge.MpsSense.LE;
        double[] rhs = new double[numRows];
        System.arraycopy(d, 0, rhs, 0, m);
        rhs[m] = (double) (totalDemandStrips + overCap);

        int[] colPtr = new int[n0 + 1];
        int nnz = ep.nnz() + n0;
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int pos = 0;
        for (int j = 0; j < n0; j++) {
            for (int e = ep.colPtr()[j]; e < ep.colPtr()[j + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            rowIdx[pos] = m;
            rowVal[pos] = ep.totalStrips()[j];
            pos++;
            colPtr[j + 1] = pos;
        }
        return new HighsProcessBridge.MpsModel(
                name, n0, numRows, obj, lb, ub, intVar, senses, rhs, colPtr, rowIdx, rowVal, mip);
    }

    static HighsProcessBridge.NativeSolution solveNativeIrL1Step(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] keep,
            double[] uKeep,
            double[] weights,
            int zStar,
            int zCap,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long stageDeadlineNanos,
            long globalDeadlineNanos
    ) {
        int m = ep.widthCount();
        int nk = keep.length;
        boolean hasOver = overStar > 0;
        int numRows = m + 1 + (hasOver ? 1 : 0);
        int[] colPtr = new int[nk + 1];
        int totalNnz = 0;
        for (int k = 0; k < nk; k++) {
            int orig = keep[k];
            totalNnz += (ep.colPtr()[orig + 1] - ep.colPtr()[orig]) + (hasOver ? 2 : 1);
        }
        int[] rowIdx = new int[totalNnz];
        double[] rowVal = new double[totalNnz];
        int pos = 0;
        for (int k = 0; k < nk; k++) {
            int orig = keep[k];
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            rowIdx[pos] = m;
            rowVal[pos] = 1.0;
            pos++;
            if (hasOver) {
                rowIdx[pos] = m + 1;
                rowVal[pos] = ep.totalStrips()[orig];
                pos++;
            }
            colPtr[k + 1] = pos;
        }
        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        Arrays.fill(senses, 0, m, hasOver ? HighsProcessBridge.MpsSense.GE : HighsProcessBridge.MpsSense.EQ);
        senses[m] = zCap > zStar ? HighsProcessBridge.MpsSense.LE : HighsProcessBridge.MpsSense.EQ;
        if (hasOver) {
            senses[m + 1] = HighsProcessBridge.MpsSense.EQ;
        }
        double[] rhs = new double[numRows];
        for (int i = 0; i < m; i++) {
            rhs[i] = ep.demands()[i];
        }
        rhs[m] = Math.max(zStar, zCap);
        if (hasOver) {
            rhs[m + 1] = (double) (totalDemandStrips + overStar);
        }
        return trySolveMps(bridge, new HighsProcessBridge.MpsModel(
                "IRL1", nk, numRows, weights, new double[nk], uKeep, null, senses, rhs,
                colPtr, rowIdx, rowVal, false), stageDeadlineNanos, 0, globalDeadlineNanos);
    }

    static HighsProcessBridge.NativeSolution solveNativeYMip(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] pool,
            int[] uAll,
            int zStar,
            int zCap,
            int minRepetitions,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long deadlineNanos
    ) {
        return solveNativeYMip(ep, pool, uAll, zStar, zCap, minRepetitions, overStar, totalDemandStrips, bridge, deadlineNanos, 0, deadlineNanos);
    }

    static HighsProcessBridge.NativeSolution solveNativeYMip(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] pool,
            int[] uAll,
            int zStar,
            int zCap,
            int minRepetitions,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long stageDeadlineNanos,
            int nodeLimit,
            long globalDeadlineNanos
    ) {
        int m = ep.widthCount();
        int ns = pool.length;
        if (ns == 0) {
            return null;
        }
        boolean hasOver = overStar > 0;
        int numVars = 2 * ns;
        int baseRows = m + 1 + (hasOver ? 1 : 0);
        int numRows = baseRows + 2 * ns + m;
        double[] obj = new double[numVars];
        double[] lb = new double[numVars];
        double[] ub = new double[numVars];
        boolean[] intVar = new boolean[numVars];
        Arrays.fill(intVar, true);
        for (int k = 0; k < ns; k++) {
            ub[k] = uAll[pool[k]];
            obj[ns + k] = 1.0;
            ub[ns + k] = 1.0;
        }

        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        double[] rhs = new double[numRows];
        for (int i = 0; i < m; i++) {
            senses[i] = hasOver ? HighsProcessBridge.MpsSense.GE : HighsProcessBridge.MpsSense.EQ;
            rhs[i] = ep.demands()[i];
        }
        senses[m] = zCap > zStar ? HighsProcessBridge.MpsSense.LE : HighsProcessBridge.MpsSense.EQ;
        rhs[m] = Math.max(zStar, zCap);
        if (hasOver) {
            senses[m + 1] = HighsProcessBridge.MpsSense.EQ;
            rhs[m + 1] = (double) (totalDemandStrips + overStar);
        }
        int rowUbStart = baseRows;
        int rowLbStart = rowUbStart + ns;
        int rowCovStart = rowLbStart + ns;
        for (int k = 0; k < ns; k++) {
            senses[rowUbStart + k] = HighsProcessBridge.MpsSense.LE;
            senses[rowLbStart + k] = HighsProcessBridge.MpsSense.GE;
        }
        for (int i = 0; i < m; i++) {
            senses[rowCovStart + i] = HighsProcessBridge.MpsSense.GE;
            rhs[rowCovStart + i] = 1.0;
        }

        int nnz = 0;
        for (int orig : pool) {
            int deg = ep.colPtr()[orig + 1] - ep.colPtr()[orig];
            nnz += (deg + (hasOver ? 4 : 3)) + (deg + 2);
        }
        int[] colPtr = new int[numVars + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int pos = 0;
        for (int k = 0; k < ns; k++) {
            int orig = pool[k];
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            rowIdx[pos] = m;
            rowVal[pos] = 1.0;
            pos++;
            if (hasOver) {
                rowIdx[pos] = m + 1;
                rowVal[pos] = ep.totalStrips()[orig];
                pos++;
            }
            rowIdx[pos] = rowUbStart + k;
            rowVal[pos] = 1.0;
            pos++;
            rowIdx[pos] = rowLbStart + k;
            rowVal[pos] = 1.0;
            pos++;
            colPtr[k + 1] = pos;
        }
        for (int k = 0; k < ns; k++) {
            int orig = pool[k];
            rowIdx[pos] = rowUbStart + k;
            rowVal[pos] = -uAll[orig];
            pos++;
            rowIdx[pos] = rowLbStart + k;
            rowVal[pos] = -Math.max(1, minRepetitions);
            pos++;
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = rowCovStart + ep.rowIdx()[e];
                rowVal[pos] = 1.0;
                pos++;
            }
            colPtr[ns + k + 1] = pos;
        }
        return trySolveMps(bridge, new HighsProcessBridge.MpsModel(
                "YMIP", numVars, numRows, obj, lb, ub, intVar, senses, rhs,
                colPtr, rowIdx, rowVal, true), stageDeadlineNanos, nodeLimit, globalDeadlineNanos);
    }

    static int[] pickNativePool(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] keep,
            double[] uKeep,
            double[] slacks,
            int[] exactHits,
            double[] maxRatio,
            long avgSlack,
            List<Integer> mandatoryCols,
            boolean[] inAnySupport,
            boolean[] inFinalSupport,
            double[] colScore,
            int poolLimit,
            int minRepetitions
    ) {
        int nk = keep.length;
        Set<Integer> selected = new LinkedHashSet<>();
        if (mandatoryCols != null) {
            Set<Integer> keepSet = new LinkedHashSet<>();
            for (int orig : keep) keepSet.add(orig);
            for (int col : mandatoryCols) {
                if (keepSet.contains(col) && selected.size() < poolLimit) {
                    selected.add(col);
                }
            }
        }
        List<Integer> supportIndices = new ArrayList<>();
        for (int k = 0; k < nk; k++) {
            if (inAnySupport[k]) supportIndices.add(k);
        }
        supportIndices.sort((a, b) -> {
            int finCmp = Boolean.compare(inFinalSupport[b], inFinalSupport[a]);
            if (finCmp != 0) return finCmp;
            int scCmp = Double.compare(colScore[b], colScore[a]);
            if (scCmp != 0) return scCmp;
            int uCmp = Double.compare(uKeep[b], uKeep[a]);
            return uCmp != 0 ? uCmp : Integer.compare(keep[a], keep[b]);
        });
        for (int k : supportIndices) {
            if (selected.size() >= poolLimit) break;
            selected.add(keep[k]);
        }
        if (selected.size() < poolLimit) {
            double denomBase = avgSlack * 4.0 + 10.0;
            Integer[] remOrder = new Integer[nk];
            double[] remScore = new double[nk];
            for (int k = 0; k < nk; k++) {
                remOrder[k] = k;
                double slackPen = 1.0 + slacks[k] / denomBase;
                remScore[k] = (2.0 * exactHits[k] + maxRatio[k] + 0.2 * ep.distinctCounts()[keep[k]]) / slackPen;
            }
            Arrays.sort(remOrder, (a, b) -> {
                int cmp = Double.compare(remScore[b], remScore[a]);
                return cmp != 0 ? cmp : Integer.compare(keep[a], keep[b]);
            });
            for (int k : remOrder) {
                if (selected.size() >= poolLimit) break;
                selected.add(keep[k]);
            }
        }
        return selected.stream().sorted().mapToInt(Integer::intValue).toArray();
    }

    static HighsProcessBridge.NativeSolution solveNativeFallbackXMip(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] pool,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long stageDeadlineNanos,
            int nodeLimit,
            long globalDeadlineNanos
    ) {
        int m = ep.widthCount();
        int ns = pool.length;
        if (ns == 0) return null;
        boolean hasOver = overStar > 0;
        int numRows = m + (hasOver ? 1 : 0);
        double[] obj = new double[ns];
        double[] lb = new double[ns];
        double[] ub = new double[ns];
        boolean[] intVar = new boolean[ns];
        Arrays.fill(obj, 1.0);
        Arrays.fill(ub, Double.POSITIVE_INFINITY);
        Arrays.fill(intVar, true);

        HighsProcessBridge.MpsSense[] senses = new HighsProcessBridge.MpsSense[numRows];
        double[] rhs = new double[numRows];
        for (int i = 0; i < m; i++) {
            senses[i] = hasOver ? HighsProcessBridge.MpsSense.GE : HighsProcessBridge.MpsSense.EQ;
            rhs[i] = ep.demands()[i];
        }
        if (hasOver) {
            senses[m] = HighsProcessBridge.MpsSense.EQ;
            rhs[m] = (double) (totalDemandStrips + overStar);
        }

        int nnz = 0;
        for (int orig : pool) {
            nnz += (ep.colPtr()[orig + 1] - ep.colPtr()[orig]) + (hasOver ? 1 : 0);
        }
        int[] colPtr = new int[ns + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int pos = 0;
        for (int k = 0; k < ns; k++) {
            int orig = pool[k];
            for (int e = ep.colPtr()[orig]; e < ep.colPtr()[orig + 1]; e++) {
                rowIdx[pos] = ep.rowIdx()[e];
                rowVal[pos] = ep.rowVal()[e];
                pos++;
            }
            if (hasOver) {
                rowIdx[pos] = m;
                rowVal[pos] = ep.totalStrips()[orig];
                pos++;
            }
            colPtr[k + 1] = pos;
        }
        return trySolveMps(bridge, new HighsProcessBridge.MpsModel(
                "XMIP_FB", ns, numRows, obj, lb, ub, intVar, senses, rhs,
                colPtr, rowIdx, rowVal, true), stageDeadlineNanos, nodeLimit, globalDeadlineNanos);
    }

    static HighsProcessBridge.GroupSolveResponse buildNativeFallbackXResponse(
            int[] pool,
            HighsProcessBridge.NativeSolution xSol,
            int zLb,
            boolean l1ProvenHint,
            String channel,
            int overStar,
            int lpCalls,
            int poolSize
    ) {
        List<Integer> idxList = new ArrayList<>();
        List<Integer> repList = new ArrayList<>();
        int totalRolls = 0;
        for (int k = 0; k < pool.length; k++) {
            int rep = (int) Math.rint(xSol.values()[k]);
            if (rep > 0) {
                idxList.add(pool[k]);
                repList.add(rep);
                totalRolls += rep;
            }
        }
        boolean l1Proven = l1ProvenHint && totalRolls == zLb;
        return new HighsProcessBridge.GroupSolveResponse(
                "FEASIBLE",
                channel, zLb, l1Proven,
                1, false,
                totalRolls, overStar, lpCalls, poolSize,
                idxList.stream().mapToInt(Integer::intValue).toArray(),
                repList.stream().mapToInt(Integer::intValue).toArray()
        );
    }

    static long stageDeadline(long globalDeadlineNanos, double maxStageSec, double fraction) {
        long now = System.nanoTime();
        long rem = Math.max(1L, globalDeadlineNanos - now);
        long maxNanos = TimeUnit.MILLISECONDS.toNanos(Math.round(maxStageSec * 1000.0));
        long budget = Math.min((long) (rem * fraction), maxNanos);
        long minBudget = Math.min(rem, TimeUnit.MILLISECONDS.toNanos(500L));
        return Math.min(globalDeadlineNanos, now + Math.max(minBudget, budget));
    }

    static HighsProcessBridge.NativeSolution trySolveMps(
            HighsProcessBridge bridge,
            HighsProcessBridge.MpsModel model,
            long stageDeadlineNanos,
            int nodeLimit,
            long globalDeadlineNanos
    ) {
        ComputationCancellation.check();
        if (globalDeadlineNanos - System.nanoTime() <= 0L) {
            throw new ComputationTimeout();
        }
        try {
            return bridge.solveMpsNative(model, stageDeadlineNanos, nodeLimit);
        } catch (ComputationTimeout timeout) {
            if (stageDeadlineNanos < globalDeadlineNanos
                    && (globalDeadlineNanos - System.nanoTime()) > TimeUnit.MILLISECONDS.toNanos(1_500L)) {
                return null;
            }
            throw timeout;
        }
    }

    static HighsProcessBridge.GroupSolveResponse buildNativeYResponse(
            int[] pool,
            HighsProcessBridge.NativeSolution ySol,
            int zLb,
            boolean l1ProvenHint,
            String channel,
            int overStar,
            int lpCalls,
            int poolSize
    ) {
        int ns = pool.length;
        List<Integer> idxList = new ArrayList<>();
        List<Integer> repList = new ArrayList<>();
        int totalRolls = 0;
        for (int k = 0; k < ns; k++) {
            int rep = (int) Math.rint(ySol.values()[k]);
            if (rep > 0) {
                idxList.add(pool[k]);
                repList.add(rep);
                totalRolls += rep;
            }
        }
        boolean l1Proven = l1ProvenHint || (totalRolls == zLb);
        boolean l2Proven = ("CHANNEL_A".equals(channel) || "CHANNEL_A_OVERCAP".equals(channel))
                && l1Proven && ySol.optimal();
        int patCount = idxList.size();
        return new HighsProcessBridge.GroupSolveResponse(
                l2Proven ? "OPTIMAL" : "FEASIBLE",
                channel, zLb, l1Proven,
                l2Proven ? patCount : 1, l2Proven,
                totalRolls, overStar, lpCalls, poolSize,
                idxList.stream().mapToInt(Integer::intValue).toArray(),
                repList.stream().mapToInt(Integer::intValue).toArray()
        );
    }

    static int[] computeTightUpperBounds(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int zStar,
            int overStar,
            long totalWidthDemand
    ) {
        int n = ep.patternCount();
        long sTotal = Math.max(0L, (long) zStar * maxWidthMm - totalWidthDemand);
        int[] u = new int[n];
        for (int j = 0; j < n; j++) {
            int uDem = zStar;
            for (int e = ep.colPtr()[j]; e < ep.colPtr()[j + 1]; e++) {
                int wIdx = ep.rowIdx()[e];
                int cnt = ep.rowVal()[e];
                uDem = Math.min(uDem, (ep.demands()[wIdx] + overStar) / cnt);
            }
            int sp = maxWidthMm - ep.pieceWidths()[j];
            int uSlack = (overStar == 0 && sp > 0) ? (int) Math.min(zStar, sTotal / sp) : zStar;
            u[j] = Math.max(0, Math.min(uDem, Math.min(uSlack, zStar)));
        }
        return u;
    }

    static int[] indicesAtLeast(int[] values, int threshold) {
        int count = 0;
        for (int v : values) {
            if (v >= threshold) count++;
        }
        int[] out = new int[count];
        int p = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] >= threshold) out[p++] = i;
        }
        return out;
    }

    static double[] toDoubleArray(int[] arr) {
        double[] out = new double[arr.length];
        for (int i = 0; i < arr.length; i++) out[i] = arr[i];
        return out;
    }
}
