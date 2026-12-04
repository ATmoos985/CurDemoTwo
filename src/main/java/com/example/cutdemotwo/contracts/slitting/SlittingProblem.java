package com.example.cutdemotwo.contracts.slitting;

import com.example.cutdemotwo.contracts.common.OptimizationProblem;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** slitting-v1: widths and roll lengths are mm, quantity counts finished rolls. */
public record SlittingProblem(
        String schemaVersion,
        String unit,
        @JsonProperty(required = true) int motherWidthMm,
        @JsonProperty(required = true) int leftTrimMm,
        @JsonProperty(required = true) int rightTrimMm,
        @JsonProperty(required = true) int minWidthMm,
        @JsonProperty(required = true) int maxWidthMm,
        @JsonProperty(required = true) int widthStepMm,
        @JsonProperty(required = true) int totalOverCap,
        String profile,
        List<Order> orders,
        @JsonProperty(required = true) int timeLimitSeconds,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer topK,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxIterations,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxPatterns,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxDistinctWidths,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long stageTimeLimitMs,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean useOptimizedAssignment,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double underPenalty,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double seqGroupAlpha,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double seqGroupBeta,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean lnsEnabled,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxKnives,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer minBladeSpacingMm,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer forbiddenNarrowEdgeMinMm,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer forbiddenNarrowEdgeMaxMm,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer kerfMm,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<CandidateRollWidth> candidateRollWidths,
        @JsonInclude(JsonInclude.Include.NON_NULL) String batchRegularizationMode,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer minRepetitionsPerPattern,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxExtraRolls,
        @JsonInclude(JsonInclude.Include.NON_NULL) String engine,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer softMinWidthMm,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxTailRolls,
        @JsonInclude(JsonInclude.Include.NON_NULL) String knifeSequenceMode,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxOpenStacks
) implements OptimizationProblem {
    public static final String BATCH_REG_OFF = "OFF";
    public static final String BATCH_REG_ZERO_OVER_EVEN = "ZERO_OVER_EVEN";
    public static final String BATCH_REG_EVEN_HALFSPACE = "EVEN_HALFSPACE";
    public static final String ENGINE_ORTOOLS = "ortools-1d";
    public static final String ENGINE_HIGHS = "highs-1d";
    public static final String KNIFE_SEQ_LEGACY = "LEGACY";
    public static final String KNIFE_SEQ_JOINT_STRIP_MOSP = "JOINT_STRIP_MOSP";
    public static final int DEFAULT_MIN_REPETITIONS_PER_PATTERN = 4;
    public static final int DEFAULT_MAX_EXTRA_ROLLS = 0;

    public SlittingProblem {
        orders = orders == null ? List.of() : List.copyOf(orders);
        // 保持未传入时的 null 语义，避免影响历史请求的规范 JSON 序列化与幂等输入哈希。
        candidateRollWidths = candidateRollWidths == null ? null : List.copyOf(candidateRollWidths);
    }

    /** 向后兼容 12 参构造器：未显式传入高级求解参数与物理刀架扩展约束时采用默认值。 */
    public SlittingProblem(
            String schemaVersion,
            String unit,
            int motherWidthMm,
            int leftTrimMm,
            int rightTrimMm,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int totalOverCap,
            String profile,
            List<Order> orders,
            int timeLimitSeconds
    ) {
        this(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm, maxWidthMm, widthStepMm,
                totalOverCap, profile, orders, timeLimitSeconds,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 向后兼容 22 参构造器：保留原有高级求解参数调用方零修改兼容。 */
    public SlittingProblem(
            String schemaVersion,
            String unit,
            int motherWidthMm,
            int leftTrimMm,
            int rightTrimMm,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int totalOverCap,
            String profile,
            List<Order> orders,
            int timeLimitSeconds,
            Integer topK,
            Integer maxIterations,
            Integer maxPatterns,
            Integer maxDistinctWidths,
            Long stageTimeLimitMs,
            Boolean useOptimizedAssignment,
            Double underPenalty,
            Double seqGroupAlpha,
            Double seqGroupBeta,
            Boolean lnsEnabled
    ) {
        this(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm, maxWidthMm, widthStepMm,
                totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 向后兼容 28 参构造器：保留原有物理刀架约束与多宽母卷池调用方零修改兼容。 */
    public SlittingProblem(
            String schemaVersion,
            String unit,
            int motherWidthMm,
            int leftTrimMm,
            int rightTrimMm,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int totalOverCap,
            String profile,
            List<Order> orders,
            int timeLimitSeconds,
            Integer topK,
            Integer maxIterations,
            Integer maxPatterns,
            Integer maxDistinctWidths,
            Long stageTimeLimitMs,
            Boolean useOptimizedAssignment,
            Double underPenalty,
            Double seqGroupAlpha,
            Double seqGroupBeta,
            Boolean lnsEnabled,
            Integer maxKnives,
            Integer minBladeSpacingMm,
            Integer forbiddenNarrowEdgeMinMm,
            Integer forbiddenNarrowEdgeMaxMm,
            Integer kerfMm,
            List<CandidateRollWidth> candidateRollWidths
    ) {
        this(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm, maxWidthMm, widthStepMm,
                totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                null, null, null, null);
    }

    /** 向后兼容 31 参构造器：保留现有批量规整调用方零修改兼容，默认使用主引擎 ortools-1d。 */
    public SlittingProblem(
            String schemaVersion,
            String unit,
            int motherWidthMm,
            int leftTrimMm,
            int rightTrimMm,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int totalOverCap,
            String profile,
            List<Order> orders,
            int timeLimitSeconds,
            Integer topK,
            Integer maxIterations,
            Integer maxPatterns,
            Integer maxDistinctWidths,
            Long stageTimeLimitMs,
            Boolean useOptimizedAssignment,
            Double underPenalty,
            Double seqGroupAlpha,
            Double seqGroupBeta,
            Boolean lnsEnabled,
            Integer maxKnives,
            Integer minBladeSpacingMm,
            Integer forbiddenNarrowEdgeMinMm,
            Integer forbiddenNarrowEdgeMaxMm,
            Integer kerfMm,
            List<CandidateRollWidth> candidateRollWidths,
            String batchRegularizationMode,
            Integer minRepetitionsPerPattern,
            Integer maxExtraRolls
    ) {
        this(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm, maxWidthMm, widthStepMm,
                totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, null);
    }

    public SlittingProblem(
            String schemaVersion,
            String unit,
            int motherWidthMm,
            int leftTrimMm,
            int rightTrimMm,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int totalOverCap,
            String profile,
            List<Order> orders,
            int timeLimitSeconds,
            Integer topK,
            Integer maxIterations,
            Integer maxPatterns,
            Integer maxDistinctWidths,
            Long stageTimeLimitMs,
            Boolean useOptimizedAssignment,
            Double underPenalty,
            Double seqGroupAlpha,
            Double seqGroupBeta,
            Boolean lnsEnabled,
            Integer maxKnives,
            Integer minBladeSpacingMm,
            Integer forbiddenNarrowEdgeMinMm,
            Integer forbiddenNarrowEdgeMaxMm,
            Integer kerfMm,
            List<CandidateRollWidth> candidateRollWidths,
            String batchRegularizationMode,
            Integer minRepetitionsPerPattern,
            Integer maxExtraRolls,
            String engine
    ) {
        this(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm, maxWidthMm, widthStepMm,
                totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, engine, null, null, null, null);
    }

    /** 向后兼容 34 参构造器：未启用换刀条序与开放栈联合优化时保持 null 语义。 */
    public SlittingProblem(
            String schemaVersion,
            String unit,
            int motherWidthMm,
            int leftTrimMm,
            int rightTrimMm,
            int minWidthMm,
            int maxWidthMm,
            int widthStepMm,
            int totalOverCap,
            String profile,
            List<Order> orders,
            int timeLimitSeconds,
            Integer topK,
            Integer maxIterations,
            Integer maxPatterns,
            Integer maxDistinctWidths,
            Long stageTimeLimitMs,
            Boolean useOptimizedAssignment,
            Double underPenalty,
            Double seqGroupAlpha,
            Double seqGroupBeta,
            Boolean lnsEnabled,
            Integer maxKnives,
            Integer minBladeSpacingMm,
            Integer forbiddenNarrowEdgeMinMm,
            Integer forbiddenNarrowEdgeMaxMm,
            Integer kerfMm,
            List<CandidateRollWidth> candidateRollWidths,
            String batchRegularizationMode,
            Integer minRepetitionsPerPattern,
            Integer maxExtraRolls,
            String engine,
            Integer softMinWidthMm,
            Integer maxTailRolls
    ) {
        this(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm, maxWidthMm, widthStepMm,
                totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, engine, softMinWidthMm, maxTailRolls,
                null, null);
    }

    public SlittingProblem withTimeLimitSeconds(int seconds) {
        return new SlittingProblem(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm,
                maxWidthMm, widthStepMm, totalOverCap, profile, orders, seconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, engine, softMinWidthMm, maxTailRolls,
                knifeSequenceMode, maxOpenStacks);
    }

    public SlittingProblem withBatchRegularization(
            String mode,
            Integer minRepsPerPattern,
            Integer maxExtraRollsBudget
    ) {
        return new SlittingProblem(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm,
                maxWidthMm, widthStepMm, totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                mode, minRepsPerPattern, maxExtraRollsBudget, engine, softMinWidthMm, maxTailRolls,
                knifeSequenceMode, maxOpenStacks);
    }

    public SlittingProblem withEngine(String targetEngine) {
        return new SlittingProblem(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm,
                maxWidthMm, widthStepMm, totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, targetEngine, softMinWidthMm, maxTailRolls,
                knifeSequenceMode, maxOpenStacks);
    }

    public SlittingProblem withSoftFloor(Integer softMinWidthMm, Integer maxTailRolls) {
        return new SlittingProblem(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm,
                maxWidthMm, widthStepMm, totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, engine, softMinWidthMm, maxTailRolls,
                knifeSequenceMode, maxOpenStacks);
    }

    public SlittingProblem withKnifeSequence(String mode, Integer maxOpenStacksLimit) {
        return new SlittingProblem(schemaVersion, unit, motherWidthMm, leftTrimMm, rightTrimMm, minWidthMm,
                maxWidthMm, widthStepMm, totalOverCap, profile, orders, timeLimitSeconds,
                topK, maxIterations, maxPatterns, maxDistinctWidths, stageTimeLimitMs,
                useOptimizedAssignment, underPenalty, seqGroupAlpha, seqGroupBeta, lnsEnabled,
                maxKnives, minBladeSpacingMm, forbiddenNarrowEdgeMinMm, forbiddenNarrowEdgeMaxMm,
                kerfMm, candidateRollWidths,
                batchRegularizationMode, minRepetitionsPerPattern, maxExtraRolls, engine, softMinWidthMm, maxTailRolls,
                mode, maxOpenStacksLimit);
    }

    @JsonIgnore
    public boolean isJointKnifeSequenceEnabled() {
        return KNIFE_SEQ_JOINT_STRIP_MOSP.equalsIgnoreCase(knifeSequenceMode) || maxOpenStacks != null;
    }

    public int effectiveMaxTailRolls() {
        return maxTailRolls == null ? 2 : maxTailRolls;
    }

    public String effectiveBatchRegularizationMode() {
        return batchRegularizationMode == null ? BATCH_REG_OFF : batchRegularizationMode;
    }

    @JsonIgnore
    public boolean isBatchRegularizationEnabled() {
        return !BATCH_REG_OFF.equals(effectiveBatchRegularizationMode());
    }

    public int effectiveMinRepetitionsPerPattern() {
        return minRepetitionsPerPattern == null ? DEFAULT_MIN_REPETITIONS_PER_PATTERN : minRepetitionsPerPattern;
    }

    public int effectiveMaxExtraRolls() {
        return maxExtraRolls == null ? DEFAULT_MAX_EXTRA_ROLLS : maxExtraRolls;
    }

    public int effectiveKerfMm() {
        return kerfMm == null ? 0 : kerfMm;
    }

    public boolean hasCandidateRollWidths() {
        return candidateRollWidths != null && !candidateRollWidths.isEmpty();
    }

    public boolean hasForbiddenNarrowEdge() {
        return forbiddenNarrowEdgeMinMm != null && forbiddenNarrowEdgeMaxMm != null;
    }

    public record Order(
            String id,
            @JsonProperty(required = true) int widthMm,
            @JsonProperty(required = true) long lengthMm,
            @JsonProperty(required = true) int quantity,
            String surfaceTreatment
    ) {}

    /** 可选多规格母卷宽幅池条目：widthMm 为母卷总幅宽（mm），availableRolls 为可用卷数上限（null 表示不限）。 */
    public record CandidateRollWidth(
            @JsonProperty(required = true) int widthMm,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer availableRolls
    ) {
        public CandidateRollWidth(int widthMm) {
            this(widthMm, null);
        }
    }
}
