package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;

import java.util.Arrays;

/**
 * 面向 HiGHS 精确搭切求解器的紧凑原生数组全量花型枚举器。
 * <p>
 * 特性：
 * 1. 全程使用原生 {@code int[]} 按 CSC 稀疏列格式存储，避免数万条花型带来海量小对象 GC 压力；
 * 2. 支持单列需求上限过滤（零超产下严格 {@code a_{ip} <= d_i}，允许超产时 {@code a_{ip} <= d_i + overCap}）；
 * 3. 严格遵守 {@code [minWidthMm, maxWidthMm]} 与 {@code widthStepMm} 对齐规则，并支持安全上限截断与协作取消；
 * 4. 宽度升序确定性 DFS 枚举，确保跨 JVM、跨平台、重复调用的列顺序 100% 一致。
 */
final class HighsPatternEnumerator {
    static final int DEFAULT_MAX_PATTERNS = 100_000;
    private static final int CANCEL_CHECK_MASK = 4095;

    private HighsPatternEnumerator() {}

    /** 紧凑 CSC 稀疏格式的全量枚举结果。 */
    record EnumeratedPatterns(
            int[] widths,
            int[] demands,
            int patternCount,
            int[] rollWidths,
            int[] pieceWidths,
            int[] distinctCounts,
            int[] totalStrips,
            int[] colPtr,
            int[] rowIdx,
            int[] rowVal,
            boolean truncated,
            boolean timedOut
    ) {
        int widthCount() {
            return widths.length;
        }

        int nnz() {
            return colPtr[patternCount];
        }
    }

    static EnumeratedPatterns enumerate(
            int[] sortedWidthsAsc,
            int[] demands,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int maxDistinctWidths,
            int extraPerWidthCap,
            boolean allowBelowMinWidth,
            int maxPatternsLimit,
            long deadlineNanos
    ) {
        int m = sortedWidthsAsc.length;
        if (m == 0 || maxWidthMm <= 0 || sortedWidthsAsc[0] > maxWidthMm) {
            return empty(sortedWidthsAsc, demands);
        }
        int effectiveLimit = Math.max(1, maxPatternsLimit);
        int effectiveDistinct = Math.max(1, Math.min(maxDistinctWidths, m));
        int maxStations = maxWidthMm / sortedWidthsAsc[0];
        if (maxStations <= 0) {
            return empty(sortedWidthsAsc, demands);
        }

        int[] upperPerWidth = new int[m];
        for (int i = 0; i < m; i++) {
            int maxByWidth = maxWidthMm / sortedWidthsAsc[i];
            long cap = (long) demands[i] + Math.max(0, extraPerWidthCap);
            upperPerWidth[i] = (int) Math.min(maxByWidth, cap);
        }

        Builder builder = new Builder(Math.min(1024, effectiveLimit));
        int[] stackIdx = new int[effectiveDistinct];
        int[] stackCnt = new int[effectiveDistinct];
        SearchState state = new SearchState(
                sortedWidthsAsc, upperPerWidth, minWidthMm, maxWidthMm, widthStepMm,
                effectiveDistinct, maxStations, allowBelowMinWidth, effectiveLimit, deadlineNanos,
                stackIdx, stackCnt, builder
        );
        dfs(state, 0, 0, 0, 0);
        return builder.build(sortedWidthsAsc, demands, state.truncated, state.timedOut);
    }

    record TailBand(EnumeratedPatterns patterns, boolean[] tailFlags) {}

    /**
     * Each tail branch starts with one bottleneck strip. A pattern belongs to its
     * smallest bottleneck, so the same combination never enters the pool twice.
     */
    static TailBand enumerateWithTailBand(EnumeratedPatterns main, Integer softMinWidthMm,
            int minWidthMm, int widthStepMm, int maxDistinctWidths, int extraPerWidthCap,
            java.util.Collection<Integer> bottleneckWidths, long deadlineNanos) {
        if (softMinWidthMm == null || softMinWidthMm >= minWidthMm || bottleneckWidths.isEmpty()) {
            return new TailBand(main, new boolean[main.patternCount()]);
        }
        int[] widths = main.widths();
        boolean[] bottleneck = new boolean[widths.length];
        for (int i = 0; i < widths.length; i++) bottleneck[i] = bottleneckWidths.contains(widths[i]);
        Builder tail = new Builder(128);
        TailSearch search = new TailSearch(main, softMinWidthMm, minWidthMm - widthStepMm,
                widthStepMm, maxDistinctWidths, extraPerWidthCap, bottleneck, deadlineNanos, tail);
        for (int i = 0; i < widths.length && !search.stopped(); i++) {
            if (!bottleneck[i] || widths[i] > search.ceiling) continue;
            search.counts[i] = 1;
            search.visit(i, 0, widths[i], 1, 1);
            search.counts[i] = 0;
        }
        if (tail.size == 0 && !search.timedOut) return new TailBand(main, new boolean[main.patternCount()]);
        int n = main.patternCount(), total = n + tail.size;
        int[] ptr = Arrays.copyOf(main.colPtr(), total + 1);
        for (int i = 1; i <= tail.size; i++) ptr[n + i] = main.nnz() + tail.colPtr[i];
        EnumeratedPatterns combined = new EnumeratedPatterns(widths, main.demands(), total,
                append(main.rollWidths(), tail.rollWidths, tail.size),
                append(main.pieceWidths(), tail.pieceWidths, tail.size),
                append(main.distinctCounts(), tail.distinctCounts, tail.size),
                append(main.totalStrips(), tail.totalStrips, tail.size), ptr,
                append(main.rowIdx(), tail.rowIdx, tail.nnz), append(main.rowVal(), tail.rowVal, tail.nnz),
                main.truncated(), main.timedOut() || search.timedOut);
        boolean[] flags = new boolean[total];
        Arrays.fill(flags, n, total, true);
        return new TailBand(combined, flags);
    }

    private static int[] append(int[] main, int[] tail, int size) {
        int[] out = Arrays.copyOf(main, main.length + size);
        System.arraycopy(tail, 0, out, main.length, size);
        return out;
    }

    private static final class TailSearch {
        final EnumeratedPatterns main;
        final int floor, ceiling, step, distinctLimit, extra;
        final boolean[] bottleneck;
        final long deadline;
        final Builder builder;
        final int[] counts, indices, values;
        boolean timedOut;
        int visited;

        TailSearch(EnumeratedPatterns main, int floor, int ceiling, int step, int distinctLimit,
                int extra, boolean[] bottleneck, long deadline, Builder builder) {
            this.main = main;
            this.floor = floor;
            this.ceiling = ceiling;
            this.step = step;
            this.distinctLimit = distinctLimit;
            this.extra = extra;
            this.bottleneck = bottleneck;
            this.deadline = deadline;
            this.builder = builder;
            counts = new int[main.widthCount()];
            indices = new int[Math.min(distinctLimit, counts.length)];
            values = new int[indices.length];
        }

        boolean stopped() { return timedOut || builder.size >= 5_000; }

        void visit(int anchor, int first, int used, int strips, int distinct) {
            if ((visited++ & 255) == 0) {
                ComputationCancellation.check();
                timedOut = deadline > 0 && System.nanoTime() >= deadline;
            }
            if (stopped()) return;
            int roll = alignRollWidth(used, floor, step);
            if (used >= floor && roll <= ceiling) {
                int pos = 0;
                for (int i = 0; i < counts.length; i++) {
                    if (counts[i] > 0) {
                        indices[pos] = i;
                        values[pos++] = counts[i];
                    }
                }
                builder.add(roll, used, distinct, strips, indices, values);
            }
            for (int i = first; i < counts.length && !stopped(); i++) {
                int width = main.widths()[i];
                if (width > ceiling - used) break;
                if (i < anchor && bottleneck[i]) continue;
                int nextDistinct = distinct + (i == anchor ? 0 : 1);
                if (nextDistinct > distinctLimit) continue;
                int initial = counts[i];
                int limit = (int) Math.min((ceiling - used) / width,
                        (long) main.demands()[i] + extra - initial);
                for (int k = 1; k <= limit && !stopped(); k++) {
                    counts[i] = initial + k;
                    visit(anchor, i + 1, used + k * width, strips + k, nextDistinct);
                }
                counts[i] = initial;
            }
        }
    }

    static int alignRollWidth(int pieceWidth, int minWidthMm, int stepMm) {
        if (pieceWidth <= minWidthMm) {
            return minWidthMm;
        }
        int offset = pieceWidth - minWidthMm;
        int rem = offset % stepMm;
        return rem == 0 ? pieceWidth : pieceWidth + (stepMm - rem);
    }

    private static void dfs(SearchState s, int startIdx, int depth, int pieceWidth, int stations) {
        if (s.stopped) {
            return;
        }
        if ((++s.visitedNodes & CANCEL_CHECK_MASK) == 0) {
            ComputationCancellation.check();
            if (s.deadlineNanos > 0L && System.nanoTime() >= s.deadlineNanos) {
                s.timedOut = true;
                s.stopped = true;
                return;
            }
        }

        if ((s.allowBelowMinWidth && pieceWidth > 0) || pieceWidth >= s.minWidthMm) {
            int rollWidth = alignRollWidth(pieceWidth, s.minWidthMm, s.stepMm);
            if (rollWidth <= s.maxWidthMm) {
                if (s.builder.size >= s.maxPatternsLimit) {
                    s.truncated = true;
                    s.stopped = true;
                    return;
                }
                s.builder.add(rollWidth, pieceWidth, depth, stations, s.stackIdx, s.stackCnt);
            }
        }

        if (stations >= s.maxStations) {
            return;
        }

        int m = s.widths.length;
        for (int i = startIdx; i < m; i++) {
            int w = s.widths[i];
            int nextWidth = pieceWidth + w;
            if (nextWidth > s.maxWidthMm) {
                break;
            }
            if (depth > 0 && s.stackIdx[depth - 1] == i) {
                int nextCnt = s.stackCnt[depth - 1] + 1;
                if (nextCnt > s.upperPerWidth[i]) {
                    continue;
                }
                s.stackCnt[depth - 1] = nextCnt;
                dfs(s, i, depth, nextWidth, stations + 1);
                s.stackCnt[depth - 1] = nextCnt - 1;
            } else {
                if (depth >= s.maxDistinct || s.upperPerWidth[i] < 1) {
                    continue;
                }
                s.stackIdx[depth] = i;
                s.stackCnt[depth] = 1;
                dfs(s, i, depth + 1, nextWidth, stations + 1);
            }
            if (s.stopped) {
                return;
            }
        }
    }

    private static EnumeratedPatterns empty(int[] widths, int[] demands) {
        return new EnumeratedPatterns(
                widths.clone(), demands.clone(), 0,
                new int[0], new int[0], new int[0], new int[0],
                new int[]{0}, new int[0], new int[0],
                false, false
        );
    }

    private static final class SearchState {
        final int[] widths;
        final int[] upperPerWidth;
        final int minWidthMm;
        final int maxWidthMm;
        final int stepMm;
        final int maxDistinct;
        final int maxStations;
        final boolean allowBelowMinWidth;
        final int maxPatternsLimit;
        final long deadlineNanos;
        final int[] stackIdx;
        final int[] stackCnt;
        final Builder builder;
        int visitedNodes;
        boolean truncated;
        boolean timedOut;
        boolean stopped;

        SearchState(
                int[] widths, int[] upperPerWidth, int minWidthMm, int maxWidthMm, int stepMm,
                int maxDistinct, int maxStations, boolean allowBelowMinWidth, int maxPatternsLimit,
                long deadlineNanos, int[] stackIdx, int[] stackCnt, Builder builder
        ) {
            this.widths = widths;
            this.upperPerWidth = upperPerWidth;
            this.minWidthMm = minWidthMm;
            this.maxWidthMm = maxWidthMm;
            this.stepMm = stepMm;
            this.maxDistinct = maxDistinct;
            this.maxStations = maxStations;
            this.allowBelowMinWidth = allowBelowMinWidth;
            this.maxPatternsLimit = maxPatternsLimit;
            this.deadlineNanos = deadlineNanos;
            this.stackIdx = stackIdx;
            this.stackCnt = stackCnt;
            this.builder = builder;
        }
    }

    private static final class Builder {
        int size;
        int nnz;
        int[] rollWidths;
        int[] pieceWidths;
        int[] distinctCounts;
        int[] totalStrips;
        int[] colPtr;
        int[] rowIdx;
        int[] rowVal;

        Builder(int initialCapacity) {
            int cap = Math.max(16, initialCapacity);
            this.rollWidths = new int[cap];
            this.pieceWidths = new int[cap];
            this.distinctCounts = new int[cap];
            this.totalStrips = new int[cap];
            this.colPtr = new int[cap + 1];
            this.rowIdx = new int[cap * 4];
            this.rowVal = new int[cap * 4];
        }

        void add(int rollWidth, int pieceWidth, int distinct, int strips, int[] idx, int[] cnt) {
            if (size == rollWidths.length) {
                int nextCap = rollWidths.length * 2;
                rollWidths = Arrays.copyOf(rollWidths, nextCap);
                pieceWidths = Arrays.copyOf(pieceWidths, nextCap);
                distinctCounts = Arrays.copyOf(distinctCounts, nextCap);
                totalStrips = Arrays.copyOf(totalStrips, nextCap);
                colPtr = Arrays.copyOf(colPtr, nextCap + 1);
            }
            if (nnz + distinct > rowIdx.length) {
                int nextNnzCap = Math.max(rowIdx.length * 2, nnz + distinct);
                rowIdx = Arrays.copyOf(rowIdx, nextNnzCap);
                rowVal = Arrays.copyOf(rowVal, nextNnzCap);
            }
            rollWidths[size] = rollWidth;
            pieceWidths[size] = pieceWidth;
            distinctCounts[size] = distinct;
            totalStrips[size] = strips;
            for (int k = 0; k < distinct; k++) {
                rowIdx[nnz] = idx[k];
                rowVal[nnz] = cnt[k];
                nnz++;
            }
            size++;
            colPtr[size] = nnz;
        }

        EnumeratedPatterns build(int[] widths, int[] demands, boolean truncated, boolean timedOut) {
            return new EnumeratedPatterns(
                    widths.clone(),
                    demands.clone(),
                    size,
                    Arrays.copyOf(rollWidths, size),
                    Arrays.copyOf(pieceWidths, size),
                    Arrays.copyOf(distinctCounts, size),
                    Arrays.copyOf(totalStrips, size),
                    Arrays.copyOf(colPtr, size + 1),
                    Arrays.copyOf(rowIdx, nnz),
                    Arrays.copyOf(rowVal, nnz),
                    truncated,
                    timedOut
            );
        }
    }
}
