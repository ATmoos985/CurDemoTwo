package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.geometry.PolygonGeometry;
import com.example.cutdemotwo.algorithm.nesting.constraints.GrainGroupRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.PatternRepeatRule;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Point;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.nesting.NestingResult.Placement;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@link CutKernelIrregularEngine} 的多板联合排料协议编解码与共享异形协议原语协作者。
 */
final class CutKernelIrregularMultiBinCodec {
    static final ObjectMapper JSON = JsonMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();

    private CutKernelIrregularMultiBinCodec() {}

    static List<MultiBinProblem.BinInput> filterValidBins(MultiBinProblem problem) {
        return problem.bins().stream()
                .filter(b -> b != null && b.width() > 0 && b.height() > 0 && b.maxCopies() != 0)
                .toList();
    }

    static List<NestingProblem.Part> filterValidParts(MultiBinProblem problem) {
        return problem.parts().stream()
                .filter(p -> p != null && p.quantity() > 0 && p.shape() != null
                        && p.shape().width() > 0 && p.shape().height() > 0)
                .toList();
    }

    static String buildProtocolJson(
            MultiBinProblem problem,
            List<MultiBinProblem.BinInput> bins,
            List<NestingProblem.Part> itemTypes,
            Integer threads
    ) {
        ConstraintPack pack = problem.constraintPack();
        double packLeft = pack != null ? Math.max(0.0, pack.trimLeftMm()) : 0.0;
        double packRight = pack != null ? Math.max(0.0, pack.trimRightMm()) : 0.0;
        double packTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double packBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;

        List<ProtocolBinSpec> binSpecs = new ArrayList<>(bins.size());
        for (MultiBinProblem.BinInput b : bins) {
            double bw = b.width();
            double bh = b.height();
            double selL = (b.fabricRule() != null && b.fabricRule().leftSelvedgeMm() != null)
                    ? Math.max(0.0, b.fabricRule().leftSelvedgeMm()) : 0.0;
            double selR = (b.fabricRule() != null && b.fabricRule().rightSelvedgeMm() != null)
                    ? Math.max(0.0, b.fabricRule().rightSelvedgeMm()) : 0.0;
            List<ProtocolPoint> materialOuter = List.of(
                    new ProtocolPoint(0.0, 0.0), new ProtocolPoint(bw, 0.0),
                    new ProtocolPoint(bw, bh), new ProtocolPoint(0.0, bh));
            binSpecs.add(new ProtocolBinSpec(
                    b.binId(), bw, bh, b.maxCopies(), b.unitCost(), b.isRemnant(), b.priority(),
                    materialOuter, List.of(),
                    Math.max(packLeft, selL), Math.max(packRight, selR), packTop, packBottom,
                    buildExclusions(b.exclusions())));
        }

        List<ProtocolItemType> itemSpecs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            NestingProblem.Part part = itemTypes.get(type);
            List<Integer> allowedAngles = resolveAllowedAngles(pack, problem, part);
            itemSpecs.add(new ProtocolItemType(
                    type, part.quantity(), PolygonGeometry.area(part.shape()),
                    0.0, 0.0, false, List.of(), false, false,
                    0.0, 0.0, 0.0, 0.0, PatternRepeatRule.toleranceMm(part),
                    CutKernelMultiBinCodec.grainGroupId(part),
                    CutKernelMultiBinCodec.kitGroupId(part),
                    CutKernelMultiBinCodec.kitRatio(part),
                    buildOrientations(part, allowedAngles, false)));
        }

        NestingProblem.Process proc = problem.process();
        String mode = (proc != null && proc.mode() != null && !proc.mode().isBlank())
                ? proc.mode().trim() : "KNAPSACK";
        String strategy = (problem.strategy() != null && !problem.strategy().isBlank())
                ? problem.strategy().trim() : MultiBinProblem.STRATEGY_REMNANT_FIRST;
        int timeLimitSec = problem.timeLimitSeconds() > 0 ? problem.timeLimitSeconds() : 3;
        double pieceGap = proc != null ? Math.max(0.0, proc.pieceGap()) : 0.0;
        double kerf = proc != null ? Math.max(0.0, proc.kerf()) : 0.0;
        double commonEdgeBonus = pack != null ? Math.max(0.0, pack.commonEdgeBonus()) : 0.0;
        double leadInMm = pack != null && Double.isFinite(pack.leadInMm()) ? Math.max(0.0, pack.leadInMm()) : 0.0;
        double thermalSpreadRadiusMm = pack != null && Double.isFinite(pack.thermalSpreadRadiusMm())
                ? Math.max(0.0, pack.thermalSpreadRadiusMm()) : 0.0;
        double thermalPenaltyWeight = thermalSpreadRadiusMm > 0.0 ? 1.0 : 0.0;
        double microJointMinEdgeMm = pack != null && Double.isFinite(pack.microJointMinEdgeMm())
                ? Math.max(0.0, pack.microJointMinEdgeMm()) : 0.0;

        ProtocolMultiBinRequest payload = new ProtocolMultiBinRequest(
                true,
                problem.schemaVersion() != null && !problem.schemaVersion().isBlank() ? problem.schemaVersion() : "1",
                mode, strategy, CutKernelIrregularEngine.nativeTimeLimitMs(timeLimitSec), threads,
                pieceGap, kerf, commonEdgeBonus, leadInMm, thermalSpreadRadiusMm, thermalPenaltyWeight, microJointMinEdgeMm,
                binSpecs, itemSpecs);
        return JSON.writeValueAsString(payload);
    }

    static MultiBinResult parseResponse(
            String rawJson,
            MultiBinProblem problem,
            List<MultiBinProblem.BinInput> bins,
            List<NestingProblem.Part> itemTypes,
            String engineType
    ) throws IOException {
        ProtocolMultiBinResponse resp = JSON.readValue(rawJson, ProtocolMultiBinResponse.class);
        if (resp == null) {
            throw new IOException("自主异形多板内核返回空响应");
        }
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            String msg = resp.message() != null && !resp.message().isBlank()
                    ? resp.message()
                    : "未知异形多板内核状态: " + status;
            return MultiBinResult.failure("FAILED", msg, engineType, resp.elapsedMs());
        }
        if ("NO_SOLUTION".equals(status) && resp.message() != null && resp.message().startsWith("Protocol error")) {
            return MultiBinResult.failure("FAILED", resp.message(), engineType, resp.elapsedMs());
        }
        int totalRequested = itemTypes.stream().mapToInt(NestingProblem.Part::quantity).sum();
        if (!"FEASIBLE".equals(status) || resp.allocations() == null || resp.allocations().isEmpty()) {
            return new MultiBinResult("NO_SOLUTION", false, engineType, resp.elapsedMs(),
                    0, totalRequested, 0, 0.0, 0.0, List.of(), resp.message());
        }

        Map<String, MultiBinProblem.BinInput> binById = new HashMap<>();
        for (MultiBinProblem.BinInput b : bins) {
            binById.put(b.binId(), b);
        }
        Map<Long, Shape> rotatedCache = new HashMap<>();
        List<MultiBinResult.BinAllocation> allocations = new ArrayList<>(resp.allocations().size());
        int totalPlaced = 0;
        int[] nextPlacementId = {1};
        int sumLeadInValid = 0;
        int sumLeadInBlocked = 0;
        int sumThermalHotspots = 0;
        boolean hasLaserStats = false;

        for (ProtocolBinAllocationOut a : resp.allocations()) {
            if (a == null || a.placements() == null || a.placements().isEmpty()) {
                continue;
            }
            MultiBinProblem.BinInput srcBin = binById.get(a.binId());
            double bw = a.width() > 0.0 ? a.width() : (srcBin != null ? srcBin.width() : 0.0);
            double bh = a.height() > 0.0 ? a.height() : (srcBin != null ? srcBin.height() : 0.0);
            List<Placement> placements = new ArrayList<>(a.placements().size());
            double maxUsedY = 0.0;
            for (ProtocolPlacement p : a.placements()) {
                if (p == null || p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                    throw new IOException("自主异形多板内核返回未知裁片类型: " + (p == null ? "null" : p.typeId()));
                }
                if (!Double.isFinite(p.x()) || !Double.isFinite(p.y())) {
                    throw new IOException("自主异形多板内核返回无效坐标");
                }
                NestingProblem.Part part = itemTypes.get(p.typeId());
                int angleDeg = Math.floorMod(p.angleDeg(), 360);
                long cacheKey = (((long) p.typeId()) << 32) | (angleDeg & 0xFFFFFFFFL);
                Shape rotatedShape = rotatedCache.computeIfAbsent(
                        cacheKey, k -> PolygonGeometry.rotate(part.shape(), angleDeg));
                double px = (p.x() >= -1e-9 && p.x() < 0.0) ? 0.0 : p.x();
                double py = (p.y() >= -1e-9 && p.y() < 0.0) ? 0.0 : p.y();
                placements.add(new Placement(
                        nextPlacementId[0]++,
                        part.id(),
                        part.name(),
                        px,
                        py,
                        rotatedShape,
                        angleDeg
                ));
                maxUsedY = Math.max(maxUsedY, py + rotatedShape.height());
            }
            double usedH = (a.usedLengthMm() != null && Double.isFinite(a.usedLengthMm()) && a.usedLengthMm() > 0.0)
                    ? Math.max(maxUsedY, a.usedLengthMm()) : maxUsedY;
            if (bh > 0.0) {
                usedH = Math.min(bh, usedH);
            }
            if (a.leadInValidCount() != null || a.leadInBlockedCount() != null || a.thermalHotspotCount() != null) {
                hasLaserStats = true;
                sumLeadInValid += a.leadInValidCount() != null ? a.leadInValidCount() : 0;
                sumLeadInBlocked += a.leadInBlockedCount() != null ? a.leadInBlockedCount() : 0;
                sumThermalHotspots += a.thermalHotspotCount() != null ? a.thermalHotspotCount() : 0;
            }
            allocations.add(new MultiBinResult.BinAllocation(
                    a.binId(),
                    Math.max(1, a.copyIndex()),
                    bw,
                    bh,
                    usedH,
                    a.unitCost(),
                    a.isRemnant(),
                    a.utilizationPct(),
                    placements,
                    List.of(),
                    List.of()
            ));
            totalPlaced += placements.size();
        }

        boolean feasible = totalPlaced > 0 && !allocations.isEmpty();
        String message = formatLaserSummary(
                resp.message(), problem.constraintPack(), hasLaserStats,
                sumLeadInValid, sumLeadInBlocked, sumThermalHotspots);
        return new MultiBinResult(
                feasible ? "FEASIBLE" : "NO_SOLUTION",
                feasible,
                engineType,
                resp.elapsedMs(),
                totalPlaced,
                totalRequested,
                allocations.size(),
                resp.totalCost(),
                resp.overallUtilizationPct(),
                allocations,
                message
        );
    }

    static List<ProtocolExclusion> buildExclusions(List<NestingProblem.Exclusion> exclusions) {
        if (exclusions == null || exclusions.isEmpty()) {
            return List.of();
        }
        List<ProtocolExclusion> out = new ArrayList<>(exclusions.size());
        for (NestingProblem.Exclusion d : exclusions) {
            if (d == null || d.shape() == null) continue;
            var expanded = ContourGeometrySupport.expandExclusion(d);
            List<ProtocolPoint> outer = PolygonGeometry.vertices(expanded.shape()).stream()
                    .map(pt -> new ProtocolPoint(pt.x() + expanded.x(), pt.y() + expanded.y()))
                    .toList();
            out.add(new ProtocolExclusion(d.id(), outer));
        }
        return out;
    }

    static List<ProtocolOrientation> buildOrientations(
            NestingProblem.Part part,
            List<Integer> allowedAngles,
            boolean hasPattern
    ) {
        List<ProtocolOrientation> orientations = new ArrayList<>(allowedAngles.size());
        for (int rawAngle : allowedAngles) {
            int angleDeg = Math.floorMod(rawAngle, 360);
            Shape rotated = PolygonGeometry.rotate(part.shape(), angleDeg);
            double[] anchor = hasPattern
                    ? PatternRepeatRule.transformedAnchor(part, angleDeg)
                    : new double[]{0.0, 0.0};
            orientations.add(new ProtocolOrientation(
                    angleDeg,
                    rotated.width(),
                    rotated.height(),
                    toProtocolPoints(PolygonGeometry.vertices(rotated)),
                    toProtocolRings(rotated.holes()),
                    anchor[0],
                    anchor[1]
            ));
        }
        return orientations;
    }

    static List<ProtocolPoint> toProtocolPoints(List<Point> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        List<ProtocolPoint> out = new ArrayList<>(points.size());
        for (Point pt : points) {
            out.add(new ProtocolPoint(pt.x(), pt.y()));
        }
        return out;
    }

    static List<List<ProtocolPoint>> toProtocolRings(List<List<Point>> rings) {
        if (rings == null || rings.isEmpty()) {
            return List.of();
        }
        List<List<ProtocolPoint>> out = new ArrayList<>(rings.size());
        for (List<Point> ring : rings) {
            if (ring != null && !ring.isEmpty()) {
                out.add(toProtocolPoints(ring));
            }
        }
        return out;
    }

    static String formatLaserSummary(
            String rawMessage,
            ConstraintPack pack,
            boolean hasLaserStats,
            Integer leadInValidCount,
            Integer leadInBlockedCount,
            Integer thermalHotspotCount
    ) {
        boolean laserEnabled = pack != null && (pack.leadInMm() > 0.0 || pack.thermalSpreadRadiusMm() > 0.0);
        String base = rawMessage != null ? rawMessage.trim() : "";
        if (!laserEnabled || !hasLaserStats) {
            return rawMessage;
        }
        String laserSummary = String.format(
                "激光原语[引入线有效=%d, 受阻=%d, 热聚簇=%d]",
                leadInValidCount != null ? leadInValidCount : 0,
                leadInBlockedCount != null ? leadInBlockedCount : 0,
                thermalHotspotCount != null ? thermalHotspotCount : 0
        );
        return base.isEmpty() ? laserSummary : (base + "；" + laserSummary);
    }

    private static List<Integer> resolveAllowedAngles(
            ConstraintPack pack, MultiBinProblem problem, NestingProblem.Part part) {
        if (CutKernelMultiBinCodec.isGrainLocked(pack, part)) {
            return List.of(0);
        }
        String gid = GrainGroupRule.normalizedGroupId(part);
        if (gid == null) {
            return part.contourAngles();
        }
        boolean can0 = true;
        boolean can180 = true;
        for (NestingProblem.Part candidate : problem.parts()) {
            if (candidate == null || !gid.equals(GrainGroupRule.normalizedGroupId(candidate))) continue;
            List<Integer> angles = candidate.contourAngles();
            if (!angles.contains(0)) can0 = false;
            if (!angles.contains(180)) can180 = false;
        }
        List<Integer> result = new ArrayList<>(2);
        if (can0) result.add(0);
        if (can180) result.add(180);
        return result.isEmpty() ? part.contourAngles() : List.copyOf(result);
    }

    record ProtocolPoint(double x, double y) {}

    record ProtocolExclusion(int id, List<ProtocolPoint> outer) {}

    record ProtocolOrientation(
            int angleDeg, double width, double height,
            List<ProtocolPoint> outer, List<List<ProtocolPoint>> holes,
            double anchorX, double anchorY) {}

    record ProtocolItemType(
            int typeId, int qty, double netArea, double minX, double maxX,
            boolean useExplicitHardDefects, List<Integer> hardDefectIds,
            boolean patternMatchX, boolean patternMatchY,
            double patternPeriodX, double patternPeriodY,
            double patternPhaseX, double patternPhaseY, double patternTolerance,
            String orientationGroupId, String kitGroupId, int kitRatio,
            List<ProtocolOrientation> orientations) {}

    record ProtocolPlacement(int typeId, double x, double y, int angleDeg) {}

    private record ProtocolBinSpec(
            String binId, double width, double height, int maxCopies, double unitCost,
            boolean isRemnant, int priority,
            List<ProtocolPoint> materialOuter, List<List<ProtocolPoint>> materialHoles,
            double trimLeft, double trimRight, double trimTop, double trimBottom,
            List<ProtocolExclusion> exclusions) {}

    private record ProtocolMultiBinRequest(
            boolean multiBin, String schemaVersion, String mode, String strategy,
            long timeLimitMs, Integer threads, double pieceGap, double kerf, double commonEdgeBonus,
            double leadInMm, double thermalSpreadRadiusMm, double thermalPenaltyWeight, double microJointMinEdgeMm,
            List<ProtocolBinSpec> bins, List<ProtocolItemType> itemTypes) {}

    private record ProtocolBinAllocationOut(
            String binId, int copyIndex, double width, double height, Double usedLengthMm,
            double unitCost, boolean isRemnant, double utilizationPct,
            Integer leadInValidCount, Integer leadInBlockedCount, Integer thermalHotspotCount,
            List<ProtocolPlacement> placements) {}

    private record ProtocolMultiBinResponse(
            String schemaVersion, String status, long elapsedMs, int totalPlaced, int totalRequested,
            int binsUsed, double totalCost, double totalAreaMm2, double overallUtilizationPct,
            String message, List<ProtocolBinAllocationOut> allocations) {}
}
