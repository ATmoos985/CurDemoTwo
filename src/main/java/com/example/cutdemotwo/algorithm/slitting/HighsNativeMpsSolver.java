package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 独立原生 {@code highs} 二进制 MPS 通道求解器（零 Python 依赖，面向生产裸跑 Ubuntu）。
 * 与 {@link HighsSciPyScript} 保持数学同构：策略 A 单遍自动超产 L1 LP/MIP ->
 * 通道 A 全量 {@code min sum(y)} / 通道 B IR-L1 稀疏发现，并支持最小批量下界与微涨车数预算。
 */
final class HighsNativeMpsSolver {
    private HighsNativeMpsSolver() {}

    static int estimateL1LowerBound(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            HighsProcessBridge bridge,
            long deadlineNanos
    ) {
        int m = ep.widthCount();
        int n0 = ep.patternCount();
        if (n0 == 0) return 0;
        double[] d = new double[m];
        for (int i = 0; i < m; i++) d[i] = ep.demands()[i];
        double[] ones = new double[n0];
        double[] zeros = new double[n0];
        double[] infUb = new double[n0];
        Arrays.fill(ones, 1.0);
        Arrays.fill(infUb, Double.POSITIVE_INFINITY);
        HighsProcessBridge.MpsSense[] eq = new HighsProcessBridge.MpsSense[m];
        Arrays.fill(eq, HighsProcessBridge.MpsSense.EQ);
        var sol = bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                "L1LP", n0, m, ones, zeros, infUb, null, eq, d,
                ep.colPtr(), ep.rowIdx(), toDoubleArray(ep.rowVal()), false), deadlineNanos);
        return sol.feasible() && Double.isFinite(sol.objective()) ? (int) Math.ceil(sol.objective() - 1e-7) : 0;
    }

    static HighsProcessBridge.GroupSolveResponse solveGroup(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            int overCap,
            String profile,
            HighsProcessBridge bridge,
            long deadlineNanos,
            int channelAThreshold,
            int minRepetitions,
            int maxExtraRolls,
            int maxTotalRollsCap
    ) {
        int m = ep.widthCount();
        int n0 = ep.patternCount();
        if (n0 == 0) {
            return infeasibleResponse(0);
        }
        long totalWidthDemand = 0L;
        long totalDemandStrips = 0L;
        double[] d = new double[m];
        for (int i = 0; i < m; i++) {
            d[i] = ep.demands()[i];
            totalDemandStrips += ep.demands()[i];
            totalWidthDemand += (long) ep.widths()[i] * ep.demands()[i];
        }

        double[] ones = new double[n0];
        Arrays.fill(ones, 1.0);
        double[] zeros = new double[n0];
        double[] infUb = new double[n0];
        Arrays.fill(infUb, Double.POSITIVE_INFINITY);
        HighsProcessBridge.MpsSense[] eqSenses = new HighsProcessBridge.MpsSense[m];
        Arrays.fill(eqSenses, HighsProcessBridge.MpsSense.EQ);
        double[] rowValD = toDoubleArray(ep.rowVal());

        int lpCalls = 1;
        boolean zeroOverLpFeasible = false;
        boolean ovLpFeasible = false;
        int zLb = 0;
        double mOver = Math.max(10_000.0, totalDemandStrips * 10.0 + 1_000.0);

        if (overCap <= 0) {
            var lpSol = bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                    "L1LP", n0, m, ones, zeros, infUb, null, eqSenses, d,
                    ep.colPtr(), ep.rowIdx(), rowValD, false), deadlineNanos);
            if (lpSol.feasible() && Double.isFinite(lpSol.objective())) {
                zeroOverLpFeasible = true;
                zLb = (int) Math.ceil(lpSol.objective() - 1e-7);
            }
        } else {
            HighsProcessBridge.MpsModel ovLp = buildNativeOvercapModel(
                    "L1OVLP", ep, d, totalDemandStrips, overCap, mOver, false);
            var lpOv = bridge.solveMpsNative(ovLp, deadlineNanos);
            if (lpOv.feasible()) {
                ovLpFeasible = true;
                double producedStrips = 0.0;
                double sumX = 0.0;
                for (int j = 0; j < n0; j++) {
                    producedStrips += ep.totalStrips()[j] * lpOv.values()[j];
                    sumX += lpOv.values()[j];
                }
                if (producedStrips - totalDemandStrips <= 1e-6) {
                    zeroOverLpFeasible = true;
                    zLb = (int) Math.ceil(sumX - 1e-7);
                }
            }
        }

        if (zeroOverLpFeasible) {
            var zeroResp = solveNativeFixedOver(
                    ep, maxWidthMm, totalWidthDemand, totalDemandStrips, d, ones, zeros, infUb, eqSenses, rowValD,
                    zLb, 0, zLb, true, null, profile, bridge, deadlineNanos, lpCalls,
                    channelAThreshold, minRepetitions, maxExtraRolls, maxTotalRollsCap);
            if (zeroResp != null && isFeasibleStatus(zeroResp.status())) {
                return zeroResp;
            }
        }

        if (overCap > 0 && ovLpFeasible) {
            HighsProcessBridge.MpsModel ovMip = buildNativeOvercapModel(
                    "OVMIP", ep, d, totalDemandStrips, overCap, mOver, true);
            var resOv = bridge.solveMpsNative(ovMip, deadlineNanos);
            if (resOv.feasible()) {
                int zStar = 0;
                long produced = 0L;
                List<Integer> mandatoryCols = new ArrayList<>();
                for (int j = 0; j < n0; j++) {
                    int rep = (int) Math.rint(resOv.values()[j]);
                    if (rep > 0) {
                        zStar += rep;
                        produced += (long) ep.totalStrips()[j] * rep;
                        mandatoryCols.add(j);
                    }
                }
                int overStar = (int) Math.max(0L, produced - totalDemandStrips);
                var ovResp = solveNativeFixedOver(
                        ep, maxWidthMm, totalWidthDemand, totalDemandStrips, d, ones, zeros, infUb, eqSenses, rowValD,
                        zStar, overStar, zStar, resOv.optimal(), mandatoryCols, profile, bridge, deadlineNanos, lpCalls,
                        channelAThreshold, minRepetitions, maxExtraRolls, maxTotalRollsCap);
                if (ovResp != null && isFeasibleStatus(ovResp.status())) {
                    return ovResp;
                }
            }
        }
        return infeasibleResponse(lpCalls);
    }

    private static HighsProcessBridge.GroupSolveResponse solveNativeFixedOver(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int maxWidthMm,
            long totalWidthDemand,
            long totalDemandStrips,
            double[] d,
            double[] ones,
            double[] zeros,
            double[] infUb,
            HighsProcessBridge.MpsSense[] eqSenses,
            double[] rowValD,
            int zHintOrStar,
            int overStar,
            int zLb,
            boolean l1ProvenHint,
            List<Integer> mandatoryCols,
            String profile,
            HighsProcessBridge bridge,
            long deadlineNanos,
            int lpCalls,
            int channelAThreshold,
            int minRepetitions,
            int maxExtraRolls,
            int maxTotalRollsCap
    ) {
        int n0 = ep.patternCount();
        if (n0 <= channelAThreshold) {
            int zStar = zHintOrStar;
            boolean l1Proven = l1ProvenHint;
            if (overStar == 0) {
                boolean[] allInt = new boolean[n0];
                Arrays.fill(allInt, true);
                var zSol = bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                        "ZMIP", n0, ep.widthCount(), ones, zeros, infUb, allInt, eqSenses, d,
                        ep.colPtr(), ep.rowIdx(), rowValD, true), deadlineNanos);
                if (!zSol.feasible()) {
                    return null;
                }
                zStar = (int) Math.rint(zSol.objective());
                l1Proven = (zStar == zLb) || zSol.optimal();
            }
            int zCap = resolveZCap(zStar, maxExtraRolls, maxTotalRollsCap);
            for (int zTry = zStar; zTry <= zCap; zTry++) {
                int[] uAll = computeTightUpperBounds(ep, maxWidthMm, zTry, overStar, totalWidthDemand);
                int[] keep = indicesAtLeast(uAll, minRepetitions);
                var ySol = solveNativeYMip(ep, keep, uAll, zTry, zTry, minRepetitions, overStar, totalDemandStrips, bridge, deadlineNanos);
                if (ySol != null && ySol.feasible()) {
                    return buildNativeYResponse(
                            keep, ySol, zLb, l1Proven && minRepetitions == 1 && zTry == zStar,
                            overStar > 0 ? "CHANNEL_A_OVERCAP" : "CHANNEL_A",
                            overStar, lpCalls, keep.length);
                }
            }
            return null;
        }

        int zStar = zHintOrStar;
        int zCap = resolveZCap(zStar, maxExtraRolls, maxTotalRollsCap);
        for (int zTry = zStar; zTry <= zCap; zTry++) {
            int[] uAll = computeTightUpperBounds(ep, maxWidthMm, zTry, overStar, totalWidthDemand);
            int[] keep = indicesAtLeast(uAll, minRepetitions);
            int nk = keep.length;
            if (nk == 0) continue;
            Set<Integer> support = new LinkedHashSet<>();
            if (mandatoryCols != null && zTry == zStar) {
                for (int col : mandatoryCols) {
                    if (uAll[col] >= minRepetitions) support.add(col);
                }
            }
            double[] uKeep = new double[nk];
            for (int k = 0; k < nk; k++) uKeep[k] = uAll[keep[k]];
            double[][] initWeights = new double[3][nk];
            for (int k = 0; k < nk; k++) {
                int orig = keep[k];
                initWeights[0][k] = 1.0 / uKeep[k];
                initWeights[1][k] = 1.0 / (uKeep[k] * (1.0 + 0.5 * ep.distinctCounts()[orig]));
                int slack = maxWidthMm - ep.pieceWidths()[orig];
                initWeights[2][k] = (1.0 + 0.005 * slack) / uKeep[k];
            }
            int rounds = "FAST".equals(profile) ? 2 : 3;
            double[] epsSeq = {0.5, 0.1, 0.02};
            for (double[] w0 : initWeights) {
                double[] w = w0.clone();
                for (int r = 0; r < rounds; r++) {
                    var subSol = solveNativeIrL1Step(
                            ep, keep, uKeep, w, zTry, zTry, overStar, totalDemandStrips, bridge, deadlineNanos);
                    lpCalls++;
                    if (!subSol.feasible()) break;
                    for (int k = 0; k < nk; k++) {
                        if (subSol.values()[k] > 1e-6) support.add(keep[k]);
                    }
                    double eps = epsSeq[Math.min(r, epsSeq.length - 1)];
                    for (int k = 0; k < nk; k++) w[k] = 1.0 / (subSol.values()[k] + eps);
                }
            }
            int[] pool = support.stream().limit(240).mapToInt(Integer::intValue).toArray();
            if (pool.length == 0) continue;
            var ySol = solveNativeYMip(ep, pool, uAll, zTry, zTry, minRepetitions, overStar, totalDemandStrips, bridge, deadlineNanos);
            if (ySol != null && ySol.feasible()) {
                return buildNativeYResponse(
                        pool, ySol, zLb, l1ProvenHint && minRepetitions == 1 && zTry == zStar,
                        overStar > 0 ? "CHANNEL_B_OVERCAP" : "CHANNEL_B",
                        overStar, lpCalls, pool.length);
            }
        }
        return null;
    }

    private static int resolveZCap(int zBase, int maxExtraRolls, int maxTotalRollsCap) {
        int cap = zBase + Math.max(0, maxExtraRolls);
        return maxTotalRollsCap > 0 ? Math.min(cap, maxTotalRollsCap) : cap;
    }

    private static HighsProcessBridge.MpsModel buildNativeOvercapModel(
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

    private static HighsProcessBridge.NativeSolution solveNativeIrL1Step(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] keep,
            double[] uKeep,
            double[] weights,
            int zStar,
            int zCap,
            int overStar,
            long totalDemandStrips,
            HighsProcessBridge bridge,
            long deadlineNanos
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
        return bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                "IRL1", nk, numRows, weights, new double[nk], uKeep, null, senses, rhs,
                colPtr, rowIdx, rowVal, false), deadlineNanos);
    }

    private static HighsProcessBridge.NativeSolution solveNativeYMip(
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
        return bridge.solveMpsNative(new HighsProcessBridge.MpsModel(
                "YMIP", numVars, numRows, obj, lb, ub, intVar, senses, rhs,
                colPtr, rowIdx, rowVal, true), deadlineNanos);
    }

    private static HighsProcessBridge.GroupSolveResponse buildNativeYResponse(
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

    private static int[] computeTightUpperBounds(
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

    private static int[] indicesAtLeast(int[] values, int threshold) {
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

    private static double[] toDoubleArray(int[] arr) {
        double[] out = new double[arr.length];
        for (int i = 0; i < arr.length; i++) out[i] = arr[i];
        return out;
    }

    private static boolean isFeasibleStatus(String status) {
        return "OPTIMAL".equals(status) || "FEASIBLE".equals(status);
    }

    private static HighsProcessBridge.GroupSolveResponse infeasibleResponse(int lpCalls) {
        return new HighsProcessBridge.GroupSolveResponse(
                "INFEASIBLE", "NONE", 0, false, 0, false, 0, 0, lpCalls, 0, new int[0], new int[0]);
    }
}
