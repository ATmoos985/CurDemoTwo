package com.example.cutdemotwo.contracts.nesting;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 多板/多卷联合排料求解输入契约（不可变快照，不含业务库存写状态）。
 */
public record MultiBinProblem(
        String schemaVersion,
        String strategy,
        List<BinInput> bins,
        List<NestingProblem.Part> parts,
        NestingProblem.Process process,
        String engine,
        int timeLimitSeconds,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        ConstraintPack constraintPack
) {
    public static final String STRATEGY_REMNANT_FIRST = "REMNANT_FIRST";
    public static final String STRATEGY_MIN_COST = "MIN_COST";
    public static final String STRATEGY_MIN_WASTE = "MIN_WASTE";

    public MultiBinProblem {
        bins = bins == null ? List.of() : List.copyOf(bins);
        parts = parts == null ? List.of() : List.copyOf(parts);
    }

    public MultiBinProblem(
            String schemaVersion,
            String strategy,
            List<BinInput> bins,
            List<NestingProblem.Part> parts,
            NestingProblem.Process process,
            String engine,
            int timeLimitSeconds
    ) {
        this(schemaVersion, strategy, bins, parts, process, engine, timeLimitSeconds, null);
    }

    /** 单一候选母板/余料卷规格输入条目（不可变）。 */
    public record BinInput(
            String binId,
            double width,
            double height,
            int maxCopies,
            double unitCost,
            boolean isRemnant,
            int priority,
            boolean continuesAfterRegion,
            List<NestingProblem.Exclusion> exclusions,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            NestingProblem.FabricRule fabricRule
    ) {
        public BinInput {
            exclusions = exclusions == null ? List.of() : List.copyOf(exclusions);
        }

        public BinInput(
                String binId,
                double width,
                double height,
                int maxCopies,
                double unitCost,
                boolean isRemnant,
                int priority,
                boolean continuesAfterRegion,
                List<NestingProblem.Exclusion> exclusions
        ) {
            this(binId, width, height, maxCopies, unitCost, isRemnant, priority, continuesAfterRegion, exclusions, null);
        }
    }
}
