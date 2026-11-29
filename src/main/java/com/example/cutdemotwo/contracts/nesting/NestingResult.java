package com.example.cutdemotwo.contracts.nesting;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Geometry uses mm and mm² throughout; coordinates never include business station offsets.
 * {@code engine} is the engine that actually ran; {@code requestedEngine} is the one chosen by the request or
 * auto-dispatch, and {@code fallbackReason} is set only when another engine had to stand in for it.
 */
public record NestingResult(
        String schemaVersion, String unit, String coordinateSystem, String status, String message,
        String engine, String engineVersion, long elapsedMs, String materialId,
        NestingProblem.Shape processingRegion, List<Placement> placements, List<Leftover> leftovers,
        List<Cut> cuts, List<Fulfillment> fulfillment, Metrics metrics, List<Contour> contours,
        String requestedEngine, String fallbackReason,
        @JsonInclude(JsonInclude.Include.NON_NULL) ProcessDiagnostics processDiagnostics) {

    /** 兼容旧 18 参数构造器（无工艺诊断统计时回填 null）。 */
    public NestingResult(
            String schemaVersion, String unit, String coordinateSystem, String status, String message,
            String engine, String engineVersion, long elapsedMs, String materialId,
            NestingProblem.Shape processingRegion, List<Placement> placements, List<Leftover> leftovers,
            List<Cut> cuts, List<Fulfillment> fulfillment, Metrics metrics, List<Contour> contours,
            String requestedEngine, String fallbackReason) {
        this(schemaVersion, unit, coordinateSystem, status, message, engine, engineVersion, elapsedMs,
                materialId, processingRegion, placements, leftovers, cuts, fulfillment, metrics, contours,
                requestedEngine, fallbackReason, null);
    }

    public boolean feasible() { return "FEASIBLE".equals(status); }
    public record Placement(int id, int demandId, String name, double x, double y,
                            NestingProblem.Shape shape, int rotationDegrees) {}
    public record Leftover(String id, double x, double y, NestingProblem.Shape shape, boolean hasDefect) {}
    public record Cut(int sequence, String kind, double startX, double startY, double endX, double endY,
                      double airDistanceMm, String description, Integer stage) {
        public Cut(int sequence, String kind, double startX, double startY, double endX, double endY,
                   double airDistanceMm, String description) {
            this(sequence, kind, startX, startY, endX, endY, airDistanceMm, description, null);
        }
    }
    /** Closed part boundaries in source coordinates; not an executable or ordered machine toolpath. */
    public record Contour(int placementId, List<NestingProblem.Point> vertices, boolean closed) {}
    public record Fulfillment(int demandId, int requested, int placed, int unplaced, String reason) {}
    /** Unassigned area includes untouched material; it must not be treated as confirmed scrap. */
    public record Metrics(double processingAreaMm2, double pieceAreaMm2, double reusableAreaMm2,
                          double unassignedAreaMm2, double suggestedFeedLengthMm) {}
    /** 激光切割等高级工艺诊断统计（未启用或内核未返回时为 null）。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProcessDiagnostics(Integer leadInValidCount, Integer leadInBlockedCount, Integer thermalHotspotCount) {}

    public static NestingResult failure(String status, String message, String engine, long elapsedMs) {
        return failure(status, message, engine, engine, null, elapsedMs);
    }

    public static NestingResult failure(String status, String message, String engine, String requestedEngine,
                                        String fallbackReason, long elapsedMs) {
        return new NestingResult("1", "mm", "source-local-top-left", status, message, engine, "1", elapsedMs,
                null, null, List.of(), List.of(), List.of(), List.of(), null, List.of(), requestedEngine, fallbackReason);
    }
}
