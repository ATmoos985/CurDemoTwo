package changyang.cut.apsmodule.generator.NewSolver.pattern;

import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 紧凑原始数组形式的全量合法花型空间（CSR 稀疏列存储）。
 *
 * <p>在 30,000~50,000 列规模下总堆占用不足 2MB，避免海量 {@link PatternCandidate}
 * 及其 {@code TreeMap}/{@code String} 在低内存容器（384MB/768MB）中引发 GC 抖动，
 * 同时为 GLOP/CLP 全空间 LP 下界证明与 IR-L1 稀疏发现提供极速扫描访问。</p>
 */
public final class CompactPatternSpace {

    private final int[] widths;
    private final int[] demands;
    private final int[] maxAllowed;
    private final boolean[] allowOverMask;
    private final int maxRollWidth;
    private final int totalWidth;
    private final int patternCount;
    private final boolean complete;

    private final int[] rollWidths;
    private final int[] patternWidths;
    private final int[] realWastes;
    private final int[] extraWastes;
    private final int[] distinctCounts;
    private final int[] upperBounds;
    private final int[] rowOffsets;
    private final short[] widthIndices;
    private final short[] counts;

    CompactPatternSpace(
            int[] widths,
            int[] demands,
            int[] maxAllowed,
            boolean[] allowOverMask,
            int maxRollWidth,
            int totalWidth,
            int patternCount,
            boolean complete,
            int[] rollWidths,
            int[] patternWidths,
            int[] realWastes,
            int[] extraWastes,
            int[] distinctCounts,
            int[] upperBounds,
            int[] rowOffsets,
            short[] widthIndices,
            short[] counts) {
        this.widths = widths;
        this.demands = demands;
        this.maxAllowed = maxAllowed;
        this.allowOverMask = allowOverMask;
        this.maxRollWidth = maxRollWidth;
        this.totalWidth = totalWidth;
        this.patternCount = patternCount;
        this.complete = complete;
        this.rollWidths = rollWidths;
        this.patternWidths = patternWidths;
        this.realWastes = realWastes;
        this.extraWastes = extraWastes;
        this.distinctCounts = distinctCounts;
        this.upperBounds = upperBounds;
        this.rowOffsets = rowOffsets;
        this.widthIndices = widthIndices;
        this.counts = counts;
    }

    public static CompactPatternSpace empty(int maxRollWidth, int totalWidth) {
        return new CompactPatternSpace(
                new int[0], new int[0], new int[0], new boolean[0],
                maxRollWidth, totalWidth, 0, true,
                new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
                new int[] {0}, new short[0], new short[0]);
    }

    public int widthCount() {
        return widths.length;
    }

    public int patternCount() {
        return patternCount;
    }

    public boolean isComplete() {
        return complete;
    }

    public int widthAt(int wIdx) {
        return widths[wIdx];
    }

    public int demandAt(int wIdx) {
        return demands[wIdx];
    }

    public int maxAllowedAt(int wIdx) {
        return maxAllowed[wIdx];
    }

    public boolean isAllowOver(int wIdx) {
        return allowOverMask[wIdx];
    }

    public int maxRollWidth() {
        return maxRollWidth;
    }

    public int totalWidth() {
        return totalWidth;
    }

    public int rollWidth(int p) {
        return rollWidths[p];
    }

    public int patternWidth(int p) {
        return patternWidths[p];
    }

    public int realWaste(int p) {
        return realWastes[p];
    }

    /** 相对 maxRollWidth 的额外边料 s_p = max(0, maxRollWidth - patternWidth_p)。 */
    public int extraWaste(int p) {
        return extraWastes[p];
    }

    public int distinctCount(int p) {
        return distinctCounts[p];
    }

    /** 仅基于单宽幅需求上限的列上界 min_i floor(maxAllowed_i / a_{i,p})。 */
    public int upperBound(int p) {
        return upperBounds[p];
    }

    public int rowStart(int p) {
        return rowOffsets[p];
    }

    public int rowEnd(int p) {
        return rowOffsets[p + 1];
    }

    public int widthIndexAtOffset(int offset) {
        return widthIndices[offset];
    }

    public int countAtOffset(int offset) {
        return counts[offset];
    }

    /**
     * 双向紧化后的单列整数上界（零超产或锁定总废边时结合额外废边预算 S_total / s_p）。
     *
     * @param p                列索引
     * @param maxRollsCap      总车数上界 Z*
     * @param extraWasteBudget 额外废边总预算 S_total（负值表示不启用额外废边紧化）
     */
    public int tightUpperBound(int p, int maxRollsCap, long extraWasteBudget) {
        int ub = Math.min(upperBounds[p], Math.max(0, maxRollsCap));
        if (ub <= 0) {
            return 0;
        }
        if (extraWasteBudget >= 0L) {
            int s = extraWastes[p];
            if (s > 0) {
                long wasteUb = extraWasteBudget / s;
                if (wasteUb < ub) {
                    ub = (int) Math.max(0L, wasteUb);
                }
            }
        }
        return ub;
    }

    /** 计算全需求总宽幅和 sum(w_i * d_i)。 */
    public long totalDemandWidthSum() {
        long sum = 0L;
        for (int i = 0; i < widths.length; i++) {
            sum += (long) widths[i] * demands[i];
        }
        return sum;
    }

    /**
     * 零超产且车数锁定为 Z* 时，全解共享的额外废边精确预算：
     * S_total = Z* * maxRollWidth - sum(w_i * d_i)。
     */
    public long zeroOverExtraWasteBudget(int totalRolls) {
        return (long) totalRolls * maxRollWidth - totalDemandWidthSum();
    }

    /** 按需把单列转换为 {@link PatternCandidate}。 */
    public PatternCandidate toPatternCandidate(int p) {
        int start = rowOffsets[p];
        int end = rowOffsets[p + 1];
        Map<Integer, Integer> map = new LinkedHashMap<>((end - start) * 2);
        for (int off = start; off < end; off++) {
            map.put(widths[widthIndices[off]], (int) counts[off]);
        }
        return new PatternCandidate(map, rollWidths[p]);
    }

    /** 全量转换为 {@link PatternCandidate} 列表（仅建议用于中小规模如 |P| <= 2,000）。 */
    public List<PatternCandidate> toPatternCandidates() {
        List<PatternCandidate> list = new ArrayList<>(patternCount);
        for (int p = 0; p < patternCount; p++) {
            list.add(toPatternCandidate(p));
        }
        return list;
    }

    /** 按给定有序索引列表提取 {@link PatternCandidate}。 */
    public List<PatternCandidate> extractCandidates(int[] indices) {
        List<PatternCandidate> list = new ArrayList<>(indices.length);
        for (int idx : indices) {
            if (idx >= 0 && idx < patternCount) {
                list.add(toPatternCandidate(idx));
            }
        }
        return list;
    }

    /**
     * 构建紧凑空间构建器，按需自动扩容原始数组，结束后精确裁剪至实际大小。
     */
    static final class Builder {
        private final int[] widths;
        private final int[] demands;
        private final int[] maxAllowed;
        private final boolean[] allowOverMask;
        private final int maxRollWidth;
        private final int totalWidth;

        private int patternCount = 0;
        private int nnz = 0;
        private int[] rollWidths;
        private int[] patternWidths;
        private int[] realWastes;
        private int[] extraWastes;
        private int[] distinctCounts;
        private int[] upperBounds;
        private int[] rowOffsets;
        private short[] widthIndices;
        private short[] counts;

        Builder(int[] widths, int[] demands, int[] maxAllowed, boolean[] allowOverMask,
                int maxRollWidth, int totalWidth, int initialPatternCap) {
            this.widths = widths;
            this.demands = demands;
            this.maxAllowed = maxAllowed;
            this.allowOverMask = allowOverMask;
            this.maxRollWidth = maxRollWidth;
            this.totalWidth = totalWidth;
            int pCap = Math.max(64, initialPatternCap);
            int nnzCap = pCap * 4;
            this.rollWidths = new int[pCap];
            this.patternWidths = new int[pCap];
            this.realWastes = new int[pCap];
            this.extraWastes = new int[pCap];
            this.distinctCounts = new int[pCap];
            this.upperBounds = new int[pCap];
            this.rowOffsets = new int[pCap + 1];
            this.widthIndices = new short[nnzCap];
            this.counts = new short[nnzCap];
        }

        int size() {
            return patternCount;
        }

        void addPattern(int rollWidth, int patternWidth, int[] activeIndices, int[] activeCounts, int distinct) {
            ensurePatternCapacity(patternCount + 1);
            ensureNnzCapacity(nnz + distinct);

            int ub = Integer.MAX_VALUE;
            for (int k = 0; k < distinct; k++) {
                int wIdx = activeIndices[k];
                int cnt = activeCounts[k];
                widthIndices[nnz] = (short) wIdx;
                counts[nnz] = (short) cnt;
                nnz++;
                int widthUb = maxAllowed[wIdx] / cnt;
                if (widthUb < ub) {
                    ub = widthUb;
                }
            }
            rollWidths[patternCount] = rollWidth;
            patternWidths[patternCount] = patternWidth;
            realWastes[patternCount] = totalWidth - patternWidth;
            extraWastes[patternCount] = Math.max(0, maxRollWidth - patternWidth);
            distinctCounts[patternCount] = distinct;
            upperBounds[patternCount] = ub == Integer.MAX_VALUE ? 0 : ub;
            patternCount++;
            rowOffsets[patternCount] = nnz;
        }

        CompactPatternSpace build(boolean complete) {
            return new CompactPatternSpace(
                    widths, demands, maxAllowed, allowOverMask,
                    maxRollWidth, totalWidth, patternCount, complete,
                    Arrays.copyOf(rollWidths, patternCount),
                    Arrays.copyOf(patternWidths, patternCount),
                    Arrays.copyOf(realWastes, patternCount),
                    Arrays.copyOf(extraWastes, patternCount),
                    Arrays.copyOf(distinctCounts, patternCount),
                    Arrays.copyOf(upperBounds, patternCount),
                    Arrays.copyOf(rowOffsets, patternCount + 1),
                    Arrays.copyOf(widthIndices, nnz),
                    Arrays.copyOf(counts, nnz));
        }

        private void ensurePatternCapacity(int required) {
            if (required <= rollWidths.length) {
                return;
            }
            int next = Math.max(required, rollWidths.length * 2);
            rollWidths = Arrays.copyOf(rollWidths, next);
            patternWidths = Arrays.copyOf(patternWidths, next);
            realWastes = Arrays.copyOf(realWastes, next);
            extraWastes = Arrays.copyOf(extraWastes, next);
            distinctCounts = Arrays.copyOf(distinctCounts, next);
            upperBounds = Arrays.copyOf(upperBounds, next);
            rowOffsets = Arrays.copyOf(rowOffsets, next + 1);
        }

        private void ensureNnzCapacity(int required) {
            if (required <= widthIndices.length) {
                return;
            }
            int next = Math.max(required, widthIndices.length * 2);
            widthIndices = Arrays.copyOf(widthIndices, next);
            counts = Arrays.copyOf(counts, next);
        }
    }
}
