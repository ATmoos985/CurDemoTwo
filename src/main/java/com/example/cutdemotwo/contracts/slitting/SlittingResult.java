package com.example.cutdemotwo.contracts.slitting;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** Independently verified, planned output; no inventory consumption or optimality claim. */
public record SlittingResult(
        String schemaVersion,
        String unit,
        String engine,
        String engineVersion,
        String status,
        boolean optimalityProven,
        List<Pattern> patterns,
        List<Fulfillment> fulfillment,
        long pieceAreaMm2,
        long motherAreaMm2,
        long usableAreaMm2,
        int totalOverproduced,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer estimatedKnifeChanges,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer knifeChangesSaved,
        @JsonInclude(JsonInclude.Include.NON_NULL) BatchRegularizationSummary batchRegularization,
        @JsonInclude(JsonInclude.Include.NON_NULL) SequenceGroupSummary sequenceGroupSummary,
        @JsonInclude(JsonInclude.Include.NON_NULL) RangeAdaptationSummary rangeAdaptation,
        @JsonInclude(JsonInclude.Include.NON_NULL) KnifeSequenceSummary knifeSequenceSummary
) {
    public SlittingResult {
        patterns = List.copyOf(patterns);
        fulfillment = List.copyOf(fulfillment);
    }

    /** 向后兼容 12 参构造器：未写入换刀统计摘要与批量规整摘要时保持原有字段语义。 */
    public SlittingResult(
            String schemaVersion,
            String unit,
            String engine,
            String engineVersion,
            String status,
            boolean optimalityProven,
            List<Pattern> patterns,
            List<Fulfillment> fulfillment,
            long pieceAreaMm2,
            long motherAreaMm2,
            long usableAreaMm2,
            int totalOverproduced
    ) {
        this(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                null, null, null, null);
    }

    /** 向后兼容 14 参构造器：保留原有换刀统计摘要调用方零修改兼容。 */
    public SlittingResult(
            String schemaVersion,
            String unit,
            String engine,
            String engineVersion,
            String status,
            boolean optimalityProven,
            List<Pattern> patterns,
            List<Fulfillment> fulfillment,
            long pieceAreaMm2,
            long motherAreaMm2,
            long usableAreaMm2,
            int totalOverproduced,
            Integer estimatedKnifeChanges,
            Integer knifeChangesSaved
    ) {
        this(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                estimatedKnifeChanges, knifeChangesSaved, null, null);
    }

    /** 向后兼容 15 参构造器：保留批量规整调用方兼容，sequenceGroupSummary 为 null 时不序列化。 */
    public SlittingResult(
            String schemaVersion,
            String unit,
            String engine,
            String engineVersion,
            String status,
            boolean optimalityProven,
            List<Pattern> patterns,
            List<Fulfillment> fulfillment,
            long pieceAreaMm2,
            long motherAreaMm2,
            long usableAreaMm2,
            int totalOverproduced,
            Integer estimatedKnifeChanges,
            Integer knifeChangesSaved,
            BatchRegularizationSummary batchRegularization
    ) {
        this(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                estimatedKnifeChanges, knifeChangesSaved, batchRegularization, null);
    }

    public SlittingResult(
            String schemaVersion,
            String unit,
            String engine,
            String engineVersion,
            String status,
            boolean optimalityProven,
            List<Pattern> patterns,
            List<Fulfillment> fulfillment,
            long pieceAreaMm2,
            long motherAreaMm2,
            long usableAreaMm2,
            int totalOverproduced,
            Integer estimatedKnifeChanges,
            Integer knifeChangesSaved,
            BatchRegularizationSummary batchRegularization,
            SequenceGroupSummary sequenceGroupSummary
    ) {
        this(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                estimatedKnifeChanges, knifeChangesSaved, batchRegularization, sequenceGroupSummary, null, null);
    }

    public SlittingResult(
            String schemaVersion,
            String unit,
            String engine,
            String engineVersion,
            String status,
            boolean optimalityProven,
            List<Pattern> patterns,
            List<Fulfillment> fulfillment,
            long pieceAreaMm2,
            long motherAreaMm2,
            long usableAreaMm2,
            int totalOverproduced,
            Integer estimatedKnifeChanges,
            Integer knifeChangesSaved,
            BatchRegularizationSummary batchRegularization,
            SequenceGroupSummary sequenceGroupSummary,
            RangeAdaptationSummary rangeAdaptation
    ) {
        this(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                estimatedKnifeChanges, knifeChangesSaved, batchRegularization, sequenceGroupSummary, rangeAdaptation, null);
    }

    public record KnifeSequenceSummary(
            String mode,
            int originalKnifeChanges,
            int estimatedKnifeChanges,
            int knifeChangesSaved,
            int stripReorderedPatterns,
            int maxOpenStacks,
            int baselineMaxOpenStacks,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxOpenStacksLimit,
            boolean openStackLimitSatisfied,
            int totalOpenStackSpan
    ) {}

    public record RangeAdaptationSummary(int requestedMinWidthMm, int effectiveMinWidthMm, Integer softMinWidthMm,
                                         int tailRollCount, int tailPatternCount, List<Integer> bottleneckWidths) {
        public RangeAdaptationSummary { bottleneckWidths = List.copyOf(bottleneckWidths); }
    }

    public SlittingResult withRangeAdaptation(RangeAdaptationSummary summary) {
        return new SlittingResult(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                estimatedKnifeChanges, knifeChangesSaved, batchRegularization, sequenceGroupSummary, summary, knifeSequenceSummary);
    }

    public SlittingResult withKnifeSequenceSummary(KnifeSequenceSummary summary) {
        if (summary == null) return this;
        return new SlittingResult(schemaVersion, unit, engine, engineVersion, status, optimalityProven,
                patterns, fulfillment, pieceAreaMm2, motherAreaMm2, usableAreaMm2, totalOverproduced,
                estimatedKnifeChanges, knifeChangesSaved, batchRegularization, sequenceGroupSummary, rangeAdaptation, summary);
    }

    /** 序号组（按逐车工位“幅宽 + 订单序号”连续合并）与订单序号分布统计摘要。 */
    public record SequenceGroupSummary(
            int totalSequenceGroups,
            int distinctOrderCount,
            int oddCarGroups,
            int oneCarGroups,
            int smallCarGroups
    ) {}

    /** 可选批量规整（去奇数车/去零碎车）执行摘要，仅在请求启用批量规整模式时返回。 */
    public record BatchRegularizationSummary(
            String requestedMode,
            String appliedMode,
            int oddPatternCount,
            int smallPatternCount,
            int minRepetitionsObserved,
            int extraRollsUsed,
            boolean fallbackTriggered,
            @JsonInclude(JsonInclude.Include.NON_NULL) String fallbackReason
    ) {}

    public record SequenceBlock(
            int repetitions,
            List<Allocation> perRollAllocations
    ) {
        public SequenceBlock {
            perRollAllocations = List.copyOf(perRollAllocations);
        }
    }

    public record Pattern(
            String id,
            int rollWidthMm,
            int patternWidthMm,
            long lengthMm,
            String surfaceTreatment,
            int repetitions,
            List<Station> stations,
            List<Allocation> allocations,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer motherWidthMm,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<SequenceBlock> sequenceBlocks,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Integer> stripOrderMm
    ) {
        public Pattern {
            stations = List.copyOf(stations);
            allocations = List.copyOf(allocations);
            sequenceBlocks = sequenceBlocks == null ? null : List.copyOf(sequenceBlocks);
            stripOrderMm = stripOrderMm == null ? null : List.copyOf(stripOrderMm);
        }

        /** 向后兼容 8 参构造器：单幅宽母卷场景下不输出额外 motherWidthMm、sequenceBlocks 与 stripOrderMm 字段。 */
        public Pattern(
                String id,
                int rollWidthMm,
                int patternWidthMm,
                long lengthMm,
                String surfaceTreatment,
                int repetitions,
                List<Station> stations,
                List<Allocation> allocations
        ) {
            this(id, rollWidthMm, patternWidthMm, lengthMm, surfaceTreatment, repetitions, stations, allocations, null, null, null);
        }

        /** 向后兼容 9 参构造器：保留显式母卷宽调用方，未传入显式序号块时为 null。 */
        public Pattern(
                String id,
                int rollWidthMm,
                int patternWidthMm,
                long lengthMm,
                String surfaceTreatment,
                int repetitions,
                List<Station> stations,
                List<Allocation> allocations,
                Integer motherWidthMm
        ) {
            this(id, rollWidthMm, patternWidthMm, lengthMm, surfaceTreatment, repetitions, stations, allocations, motherWidthMm, null, null);
        }

        /** 向后兼容 10 参构造器：保留显式序号块调用方，未启用条序优化时 stripOrderMm 为 null。 */
        public Pattern(
                String id,
                int rollWidthMm,
                int patternWidthMm,
                long lengthMm,
                String surfaceTreatment,
                int repetitions,
                List<Station> stations,
                List<Allocation> allocations,
                Integer motherWidthMm,
                List<SequenceBlock> sequenceBlocks
        ) {
            this(id, rollWidthMm, patternWidthMm, lengthMm, surfaceTreatment, repetitions, stations, allocations, motherWidthMm, sequenceBlocks, null);
        }

        public Pattern withStripOrderMm(List<Integer> orderMm) {
            return new Pattern(id, rollWidthMm, patternWidthMm, lengthMm, surfaceTreatment, repetitions,
                    stations, allocations, motherWidthMm, sequenceBlocks, orderMm);
        }
    }

    public record Station(int widthMm, int countPerRepetition) {}

    /** Counts already cover every repetition; never multiply these by repetitions again. */
    public record Allocation(String orderId, int quantity) {}

    public record Fulfillment(String orderId, int requested, int produced, int missing, int overproduced) {}
}
