package com.example.cutdemotwo.contracts.nesting;

import java.util.List;

/**
 * 多板/多卷联合排料求解结果契约（全链路不可变，坐标单位 mm / mm²）。
 */
public record MultiBinResult(
        String status,
        boolean feasible,
        String engine,
        long elapsedMs,
        int totalPlaced,
        int totalRequested,
        int binsUsed,
        double totalCost,
        double overallUtilizationPct,
        List<BinAllocation> allocations,
        String message
) {
    public MultiBinResult {
        allocations = allocations == null ? List.of() : List.copyOf(allocations);
    }

    public static MultiBinResult failure(String status, String message, String engine, long elapsedMs) {
        return new MultiBinResult(
                status,
                false,
                engine,
                elapsedMs,
                0,
                0,
                0,
                0.0,
                0.0,
                List.of(),
                message
        );
    }

    /** 单张开板或单段余料卷的排料分配结果（不可变）。 */
    public record BinAllocation(
            String binId,
            int copyIndex,
            double width,
            double height,
            double usedHeight,
            double unitCost,
            boolean isRemnant,
            double utilizationPct,
            List<NestingResult.Placement> placements,
            List<CutStep> cuts,
            List<RemnantPiece> remnants
    ) {
        public BinAllocation {
            placements = placements == null ? List.of() : List.copyOf(placements);
            cuts = cuts == null ? List.of() : List.copyOf(cuts);
            remnants = remnants == null ? List.of() : List.copyOf(remnants);
        }
    }

    /** 多板结果中的单步不可变裁切线段。 */
    public record CutStep(
            int step,
            String type,
            double pos,
            double start,
            double end,
            String desc,
            Double startX,
            Double startY,
            Double endX,
            Double endY,
            Double airDistance,
            Integer stage
    ) {
        public CutStep(int step, String type, double pos, double start, double end, String desc, Integer stage) {
            this(
                    step,
                    type,
                    pos,
                    start,
                    end,
                    desc,
                    "横切".equals(type) ? Math.min(start, end) : pos,
                    "横切".equals(type) ? pos : Math.min(start, end),
                    "横切".equals(type) ? Math.max(start, end) : pos,
                    "横切".equals(type) ? pos : Math.max(start, end),
                    null,
                    stage
            );
        }
    }

    /** 多板结果中的不可变计划余料条目。 */
    public record RemnantPiece(
            String id,
            String status,
            double x,
            double y,
            double w,
            double l,
            double area,
            boolean hasDefect
    ) {}
}
