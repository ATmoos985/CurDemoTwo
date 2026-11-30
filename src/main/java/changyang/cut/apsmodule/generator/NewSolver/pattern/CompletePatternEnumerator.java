package changyang.cut.apsmodule.generator.NewSolver.pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 确定性全量合法花型枚举器。
 *
 * <p>在配置的母卷宽幅区间、步长、单卷不同宽幅上限 {@code maxDistinctWidths}
 * 以及单列需求合法上限 {@code a_{i,p} <= d_i + overCap_i} 约束下，完整枚举所有合法花型。
 * 同时提供紧凑原始数组表示 {@link CompactPatternSpace} 与枚举安全上限保护，
 * 避免大规模组合空间撑爆低内存容器堆。</p>
 */
public final class CompletePatternEnumerator {

    private static final Logger log = LoggerFactory.getLogger(CompletePatternEnumerator.class);

    public static final int DEFAULT_MAX_PATTERNS_LIMIT = 100_000;

    private final SolverParameters params;
    private final int maxDistinctWidths;

    public CompletePatternEnumerator(SolverParameters params, int maxDistinctWidths) {
        this.params = params.copy();
        this.params.sanitize();
        this.maxDistinctWidths = Math.max(1, maxDistinctWidths);
    }

    /**
     * 枚举全量合法花型并返回 {@link PatternCandidate} 列表（保留向后兼容签名）。
     *
     * <p>单列需求校验采用 {@code a_{i,p} <= d_i + totalOverCap}（零超产下严格满足
     * {@code a_{i,p} <= d_i}），避免冗余超需求列。</p>
     */
    public List<PatternCandidate> generate(Map<Integer, Integer> demands) {
        return generate(demands, demands == null ? Set.of() : demands.keySet(), params.getTotalOverCap());
    }

    /**
     * 在给定允许超产集合与超产上限下枚举全量合法花型。
     */
    public List<PatternCandidate> generate(
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int totalOverCap) {
        CompactPatternSpace space = enumerateCompact(
                demands, allowOverSet, totalOverCap, Integer.MAX_VALUE);
        return space.toPatternCandidates();
    }

    /**
     * 枚举紧凑格式的全量合法花型空间，并在超过 {@code maxPatternLimit} 时安全早停。
     *
     * @param demands         各宽幅需求（width -> demand）
     * @param allowOverSet    允许超产宽幅集合
     * @param totalOverCap    总超产上限（0 表示严格零超产，强制 {@code a_{i,p} <= d_i}）
     * @param maxPatternLimit 最大允许枚举列数（超过则早停并标记 {@code complete=false}）
     */
    public CompactPatternSpace enumerateCompact(
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int totalOverCap,
            int maxPatternLimit) {
        long startedAt = System.currentTimeMillis();
        if (demands == null || demands.isEmpty()) {
            return CompactPatternSpace.empty(params.getMaxRollWidth(), params.getTotalWidth());
        }

        TreeMap<Integer, Integer> sortedDemands = new TreeMap<>();
        for (Map.Entry<Integer, Integer> entry : demands.entrySet()) {
            if (entry.getKey() != null && entry.getKey() > 0
                    && entry.getValue() != null && entry.getValue() > 0) {
                sortedDemands.put(entry.getKey(), entry.getValue());
            }
        }
        if (sortedDemands.isEmpty()) {
            return CompactPatternSpace.empty(params.getMaxRollWidth(), params.getTotalWidth());
        }

        Set<Integer> safeAllowOver = allowOverSet == null ? Collections.emptySet() : allowOverSet;
        int safeOverCap = Math.max(0, totalOverCap);
        int widthCount = sortedDemands.size();
        int[] widths = new int[widthCount];
        int[] demandArr = new int[widthCount];
        int[] maxAllowed = new int[widthCount];
        boolean[] allowOverMask = new boolean[widthCount];

        int idx = 0;
        for (Map.Entry<Integer, Integer> entry : sortedDemands.entrySet()) {
            int w = entry.getKey();
            int d = entry.getValue();
            boolean allowOver = safeOverCap > 0 && safeAllowOver.contains(w);
            widths[idx] = w;
            demandArr[idx] = d;
            allowOverMask[idx] = allowOver;
            long allowedLong = (long) d + (allowOver ? safeOverCap : 0L);
            maxAllowed[idx] = (int) Math.min(Integer.MAX_VALUE, allowedLong);
            idx++;
        }

        int maxStations = params.getMaxRollWidth() / widths[0];
        int safeLimit = maxPatternLimit <= 0 ? DEFAULT_MAX_PATTERNS_LIMIT : maxPatternLimit;
        int initialCap = Math.min(safeLimit, 2048);
        CompactPatternSpace.Builder builder = new CompactPatternSpace.Builder(
                widths, demandArr, maxAllowed, allowOverMask,
                params.getMaxRollWidth(), params.getTotalWidth(), initialCap);

        int[] activeIndices = new int[Math.min(maxDistinctWidths, widthCount)];
        int[] activeCounts = new int[Math.min(maxDistinctWidths, widthCount)];
        boolean[] truncated = new boolean[] {false};

        enumerateDfs(
                widths,
                maxAllowed,
                0,
                0,
                0,
                maxStations,
                activeIndices,
                activeCounts,
                0,
                safeLimit,
                truncated,
                builder);

        CompactPatternSpace space = builder.build(!truncated[0]);
        log.info("Complete pattern enumeration: patterns={}, complete={}, elapsedMs={}, "
                        + "widths={}, maxStations={}, maxDistinct={}, overCap={}",
                space.patternCount(),
                space.isComplete(),
                System.currentTimeMillis() - startedAt,
                widthCount,
                maxStations,
                maxDistinctWidths,
                safeOverCap);
        return space;
    }

    private void enumerateDfs(
            int[] widths,
            int[] maxAllowed,
            int startIndex,
            int patternWidth,
            int stations,
            int maxStations,
            int[] activeIndices,
            int[] activeCounts,
            int distinctCount,
            int maxPatternLimit,
            boolean[] truncated,
            CompactPatternSpace.Builder builder) {
        if (truncated[0]) {
            return;
        }
        if (patternWidth >= params.getMinRollWidth()) {
            int rollWidth = ceilToStep(patternWidth, params.getStepSize());
            if (rollWidth < params.getMinRollWidth()) {
                rollWidth = params.getMinRollWidth();
            }
            if (rollWidth <= params.getMaxRollWidth()) {
                if (builder.size() >= maxPatternLimit) {
                    truncated[0] = true;
                    return;
                }
                builder.addPattern(rollWidth, patternWidth, activeIndices, activeCounts, distinctCount);
            }
        }
        if (stations >= maxStations) {
            return;
        }

        int maxRollWidth = params.getMaxRollWidth();
        for (int index = startIndex; index < widths.length; index++) {
            int width = widths[index];
            int nextPatternWidth = patternWidth + width;
            if (nextPatternWidth > maxRollWidth) {
                break;
            }

            boolean sameAsLast = distinctCount > 0 && activeIndices[distinctCount - 1] == index;
            if (sameAsLast) {
                int currentCount = activeCounts[distinctCount - 1];
                // 单列需求校验：a_{i,p} <= d_i + overCap_i，严禁生成单车即超需求上限的无效花型
                if (currentCount >= maxAllowed[index]) {
                    continue;
                }
                activeCounts[distinctCount - 1] = currentCount + 1;
                enumerateDfs(
                        widths, maxAllowed, index, nextPatternWidth, stations + 1, maxStations,
                        activeIndices, activeCounts, distinctCount, maxPatternLimit, truncated, builder);
                activeCounts[distinctCount - 1] = currentCount;
            } else {
                if (distinctCount >= maxDistinctWidths) {
                    continue;
                }
                if (maxAllowed[index] < 1) {
                    continue;
                }
                activeIndices[distinctCount] = index;
                activeCounts[distinctCount] = 1;
                enumerateDfs(
                        widths, maxAllowed, index, nextPatternWidth, stations + 1, maxStations,
                        activeIndices, activeCounts, distinctCount + 1, maxPatternLimit, truncated, builder);
            }
            if (truncated[0]) {
                return;
            }
        }
    }

    private int ceilToStep(int value, int step) {
        return ((value + step - 1) / step) * step;
    }
}
