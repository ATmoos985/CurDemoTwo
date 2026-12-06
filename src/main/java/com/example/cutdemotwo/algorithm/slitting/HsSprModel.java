package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ComputationTimeout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * {@link HsSprSequenceOptimizer} 共享数据模型、性能探针与无状态几何/计数工具层（Layer 0 叶子）。
 */
final class HsSprModel {
    static final double EPS = 1e-7;
    static final int GF2_NODE_LIMIT = 300;
    static final int PHYS_SEED_POOL_CAP = 800;
    static final long SAFE_FINALIZE_RESERVE_MS = 850L;

    private HsSprModel() {}

    @FunctionalInterface
    interface StageProfilerSink {
        void onEvent(String stage, long elapsedMs, String detail);
    }

    private static final ThreadLocal<StageProfilerSink> STAGE_PROFILER = new ThreadLocal<>();

    static void withStageProfiler(StageProfilerSink profiler, Runnable action) {
        StageProfilerSink prev = STAGE_PROFILER.get();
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

    static void emitProfile(String stage, long startNanos, String detail) {
        StageProfilerSink p = STAGE_PROFILER.get();
        if (p != null) {
            p.onEvent(stage, (System.nanoTime() - startNanos) / 1_000_000L, detail);
        }
    }

    static boolean hasProfiler() {
        return STAGE_PROFILER.get() != null;
    }

    record PhysPat(int[] wIdx, int[] cnts, long[] bitmask, int totalWidth, int rollWidth, String sig) {}

    /** 规范有序序号花型（内部按 orderIdx 升序唯一标识）。 */
    static final class SeqKey implements Comparable<SeqKey> {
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

    record ScoreTuple(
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

    record SeqUse(SeqKey key, int count) {}

    record InitCandidate(
            ScoreTuple rankScore,
            List<SeqUse> oddUses,
            int[] halfDemands,
            int halfCars,
            Map<SeqKey, Integer> halfSeq,
            Set<SeqKey> archive,
            boolean useLe4Pool
    ) {}

    /** Fixed orders and car count, so a saved tail roll dominates every sequence score. */
    record TailLimit(int mainMin, int available) {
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

    record OddColMeta(SeqKey key, int oddHits, int totalWidth, int cap) {}

    record OddLnsStepResult(
            boolean improved,
            boolean timedOut,
            int poolSize,
            Map<SeqKey, Integer> newFull
    ) {}

    static int tailUsage(Map<SeqKey, Integer> selected, int mainMin) {
        return selected.entrySet().stream().filter(e -> e.getKey().rollWidth < mainMin)
                .mapToInt(Map.Entry::getValue).sum();
    }

    static List<PhysPat> buildSortedPhysPats(HighsPatternEnumerator.EnumeratedPatterns ep) {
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

    static List<PhysPat> buildPhysPats(HighsPatternEnumerator.EnumeratedPatterns ep) {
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

    static int computePhysicalLpBound(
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

    static SeqKey buildSeqKey(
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

    static int findOrderOfWIdx(int[] oids, int[] orderWIdx, int targetWIdx) {
        for (int oid : oids) {
            if (orderWIdx[oid] == targetWIdx) return oid;
        }
        return oids[0];
    }

    static List<Integer> rangeList(int n) {
        List<Integer> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(i);
        return out;
    }

    static Map<SeqKey, Integer> liftHalfSpace(List<SeqUse> oddUses, Map<SeqKey, Integer> halfSeq) {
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

    static ScoreTuple evaluateLifted(List<SeqUse> oddUses, Map<SeqKey, Integer> halfSeq) {
        return evaluateFullMap(liftHalfSpace(oddUses, halfSeq));
    }

    static ScoreTuple evaluateFullMap(Map<SeqKey, Integer> full) {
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

    static void enumerateSeqCombos(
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

    static String baseSignature(List<SeqKey> base) {
        StringBuilder sb = new StringBuilder();
        for (SeqKey k : base) {
            sb.append(Arrays.toString(k.oids)).append(':').append(Arrays.toString(k.counts)).append(';');
        }
        return sb.toString();
    }

    static boolean fitsDemands(SeqKey sk, int[] demands) {
        for (int t = 0; t < sk.oids.length; t++) {
            if (demands[sk.oids[t]] < sk.counts[t]) return false;
        }
        return true;
    }

    static List<SeqUse> sortedEntries(Map<SeqKey, Integer> map) {
        List<SeqUse> out = new ArrayList<>(map.size());
        for (var e : map.entrySet()) {
            if (e.getValue() > 0) out.add(new SeqUse(e.getKey(), e.getValue()));
        }
        return out;
    }

    static int countOverlap(Set<Integer> a, Set<Integer> b) {
        int c = 0;
        for (int x : b) if (a.contains(x)) c++;
        return c;
    }

    static void splitFullToOddAndHalf(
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

    static int[] computeHalfDemands(Map<SeqKey, Integer> halfSeq, int nOrd) {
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

    static int sumValues(Map<SeqKey, Integer> map) {
        int sum = 0;
        for (int v : map.values()) sum += v;
        return sum;
    }

    static long subDeadline(long parentDeadlineNanos, long reserveMs, long budgetMs) {
        long now = System.nanoTime();
        long target = now + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        if (parentDeadlineNanos <= 0L) {
            return target;
        }
        long safe = parentDeadlineNanos - TimeUnit.MILLISECONDS.toNanos(reserveMs);
        return Math.min(safe, target);
    }

    static boolean isTimeoutOrBudgetExhausted(RuntimeException ex, long parentDeadlineNanos, long reserveMs) {
        if (ex instanceof ComputationTimeout) {
            return true;
        }
        return remainingMs(parentDeadlineNanos) <= reserveMs;
    }

    static String subsetSignature(boolean use3var, List<SeqUse> items) {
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

    static long remainingMs(long deadlineNanos) {
        if (deadlineNanos <= 0L) return 30_000L;
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    record ActiveWidthCscMatrix(
            List<Integer> activeW,
            int[] wiToRow,
            int ma,
            List<PhysPat> patterns,
            int[] caps,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            HsSprSubSolver.RowSense[] lpSense,
            double[] lpRhs,
            double[] lb,
            double[] ub
    ) {}

    static ActiveWidthCscMatrix buildActiveWidthCscMatrix(
            List<PhysPat> halfPhys,
            int[] halfDemByW,
            int halfCars,
            int m,
            int maxPatW,
            long sHalf,
            boolean filterAndAppendRollRow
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
        List<PhysPat> chosen = filterAndAppendRollRow ? new ArrayList<>(halfPhys.size()) : halfPhys;
        int[] rawCaps = new int[halfPhys.size()];
        int nnz = 0;
        for (int j = 0; j < halfPhys.size(); j++) {
            PhysPat p = halfPhys.get(j);
            int cap = halfCars;
            for (int k = 0; k < p.wIdx().length; k++) {
                cap = Math.min(cap, halfDemByW[p.wIdx()[k]] / p.cnts()[k]);
            }
            if (filterAndAppendRollRow) {
                int sp = maxPatW - p.totalWidth();
                if (sp > 0) {
                    long uSlk = sHalf / sp;
                    if (uSlk < cap) cap = (int) uSlk;
                }
                if (cap < 1) continue;
                rawCaps[chosen.size()] = cap;
                chosen.add(p);
                nnz += p.wIdx().length + 1;
            } else {
                rawCaps[j] = cap;
                nnz += p.wIdx().length;
            }
        }
        int nCols = chosen.size();
        int[] caps = filterAndAppendRollRow ? Arrays.copyOf(rawCaps, nCols) : rawCaps;
        int[] colPtr = new int[nCols + 1];
        int[] rowIdx = new int[nnz];
        double[] rowVal = new double[nnz];
        int ptr = 0;
        for (int j = 0; j < nCols; j++) {
            colPtr[j] = ptr;
            PhysPat p = chosen.get(j);
            for (int k = 0; k < p.wIdx().length; k++) {
                rowIdx[ptr] = wiToRow[p.wIdx()[k]];
                rowVal[ptr] = p.cnts()[k];
                ptr++;
            }
            if (filterAndAppendRollRow) {
                rowIdx[ptr] = ma;
                rowVal[ptr] = 1.0;
                ptr++;
            }
        }
        colPtr[nCols] = ptr;

        int lpRows = filterAndAppendRollRow ? (ma + 1) : ma;
        HsSprSubSolver.RowSense[] lpSense = new HsSprSubSolver.RowSense[lpRows];
        Arrays.fill(lpSense, HsSprSubSolver.RowSense.EQ);
        double[] lpRhs = new double[lpRows];
        for (int r = 0; r < ma; r++) lpRhs[r] = halfDemByW[activeW.get(r)];
        if (filterAndAppendRollRow) lpRhs[ma] = halfCars;
        double[] lb = new double[nCols];
        double[] ub = new double[nCols];
        for (int j = 0; j < nCols; j++) ub[j] = caps[j];
        return new ActiveWidthCscMatrix(activeW, wiToRow, ma, chosen, caps, colPtr, rowIdx, rowVal, lpSense, lpRhs, lb, ub);
    }
}
