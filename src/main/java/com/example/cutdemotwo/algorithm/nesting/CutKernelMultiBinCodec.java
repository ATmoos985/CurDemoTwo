package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.GrainGroupRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.PatternRepeatRule;
import com.example.cutdemotwo.contracts.geometry.CutStep;
import com.example.cutdemotwo.contracts.geometry.Defect;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.geometry.RemnantPiece;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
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
 * {@link CutKernelGuillotineEngine} 的多板联合排料协议编解码与共享直刀协议原语协作者。
 * 负责 MultiBin 请求过滤/序列化、响应反序列化及本地坐标系映射，同时向单板入口提供共用单位换算与碰撞校验原语。
 */
final class CutKernelMultiBinCodec {
    static final int UNITS_PER_MM = 10;
    static final ObjectMapper JSON = JsonMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();

    private CutKernelMultiBinCodec() {}

    static List<MultiBinProblem.BinInput> filterValidBins(MultiBinProblem problem) {
        return problem.bins().stream()
                .filter(b -> b != null && b.width() > 0 && b.height() > 0 && b.maxCopies() != 0)
                .toList();
    }

    static List<NestingProblem.Part> filterValidParts(MultiBinProblem problem) {
        return problem.parts().stream()
                .filter(p -> p != null && p.quantity() > 0 && p.shape() != null
                        && "RECTANGLE".equals(p.shape().type()) && !p.shape().hasHoles()
                        && p.shape().width() > 0 && p.shape().height() > 0)
                .toList();
    }

    static String buildProtocolJson(
            MultiBinProblem problem, List<MultiBinProblem.BinInput> bins,
            List<NestingProblem.Part> itemTypes, Integer threads) {
        return buildProtocolJson(problem, bins, itemTypes, threads, false);
    }

    static String buildProtocolJson(
            MultiBinProblem problem, List<MultiBinProblem.BinInput> bins,
            List<NestingProblem.Part> itemTypes, Integer threads, boolean nonGuillotine) {
        ConstraintPack pack = problem.constraintPack();
        double packLeft = pack != null ? Math.max(0.0, pack.trimLeftMm()) : 0.0;
        double packRight = pack != null ? Math.max(0.0, pack.trimRightMm()) : 0.0;
        double packTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double packBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;

        List<ProtocolBinSpec> binSpecs = new ArrayList<>(bins.size());
        for (MultiBinProblem.BinInput b : bins) {
            long bw = toUnitsRounded(b.width());
            long bh = toUnitsRounded(b.height());
            double selL = (b.fabricRule() != null && b.fabricRule().leftSelvedgeMm() != null)
                    ? Math.max(0.0, b.fabricRule().leftSelvedgeMm()) : 0.0;
            double selR = (b.fabricRule() != null && b.fabricRule().rightSelvedgeMm() != null)
                    ? Math.max(0.0, b.fabricRule().rightSelvedgeMm()) : 0.0;
            binSpecs.add(new ProtocolBinSpec(
                    b.binId(), bw, bh, b.maxCopies(), b.unitCost(), b.isRemnant(), b.priority(), b.continuesAfterRegion(),
                    toUnitsRounded(Math.max(packLeft, selL)), toUnitsRounded(Math.max(packRight, selR)),
                    toUnitsRounded(packTop), toUnitsRounded(packBottom),
                    buildLocalDefectBoxes(toDefectList(b), null, b.width(), b.height(), bw, bh)));
        }

        List<ProtocolItemType> itemSpecs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            NestingProblem.Part part = itemTypes.get(type);
            long edgeUnits = Math.max(0L, toUnitsRounded(resolveEdgeBandingMm(pack, part)));
            boolean allowRotation = resolveAllowRotation(pack, ConstraintPipeline.NOOP, part);
            if (allowRotation && GrainGroupRule.normalizedGroupId(part) != null) {
                allowRotation = false;
            }
            itemSpecs.add(new ProtocolItemType(
                    type, nativeUnits(part.shape().width()) + 2L * edgeUnits,
                    nativeUnits(part.shape().height()) + 2L * edgeUnits,
                    part.quantity(), allowRotation, 0L, 0L, false, List.of(),
                    false, false, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 10L,
                    grainGroupId(part), kitGroupId(part), kitRatio(part)));
        }

        NestingProblem.Process proc = problem.process();
        String strategy = (problem.strategy() != null && !problem.strategy().isBlank())
                ? problem.strategy().trim() : MultiBinProblem.STRATEGY_REMNANT_FIRST;
        boolean horizontalFirst = proc == null || !"vertical".equalsIgnoreCase(proc.firstStageOrientation());
        int timeLimitSec = problem.timeLimitSeconds() > 0 ? problem.timeLimitSeconds() : 3;
        ProtocolMultiBinRequest payload = new ProtocolMultiBinRequest(
                true, problem.schemaVersion() != null ? problem.schemaVersion() : "1",
                CutKernelGuillotineEngine.nativeTimeLimitMs(timeLimitSec), threads, strategy, horizontalFirst, nonGuillotine,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.kerf())) : 0L,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.pieceGap())) : 0L,
                pack != null ? Math.max(0.0, pack.commonEdgeBonus()) : 0.0,
                proc != null ? proc.maxStages() : null,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.minReusableWidth())) : 0L,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.minReusableHeight())) : 0L,
                binSpecs, itemSpecs);
        return JSON.writeValueAsString(payload);
    }

    static MultiBinResult parseResponse(
            String rawJson, MultiBinProblem problem,
            List<MultiBinProblem.BinInput> bins, List<NestingProblem.Part> itemTypes,
            String engineType) throws IOException {
        ProtocolMultiBinResponse resp = JSON.readValue(rawJson, ProtocolMultiBinResponse.class);
        if (resp == null) {
            throw new IOException("自主直刀多板内核返回空响应");
        }
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            String msg = resp.message() != null && !resp.message().isBlank() ? resp.message() : "未知多板内核状态: " + status;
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
        long[] edgeUnitsByType = edgeUnitsArray(problem.constraintPack(), itemTypes);
        double minRemW = problem.process() != null ? Math.max(0.0, problem.process().minReusableWidth()) : 0.0;
        double minRemH = problem.process() != null ? Math.max(0.0, problem.process().minReusableHeight()) : 0.0;
        double kerf = problem.process() != null ? Math.max(0.0, problem.process().kerf()) : 0.0;
        double pieceGap = problem.process() != null ? Math.max(0.0, problem.process().pieceGap()) : 0.0;

        List<MultiBinResult.BinAllocation> allocations = new ArrayList<>(resp.allocations().size());
        int totalPlaced = 0;
        int[] nextPlacementId = {1};
        for (ProtocolBinAllocationOut a : resp.allocations()) {
            if (a == null || a.pieces() == null || a.pieces().isEmpty()) {
                continue;
            }
            MultiBinResult.BinAllocation mapped = mapAllocation(
                    a, itemTypes, edgeUnitsByType, binById.get(a.binId()),
                    minRemW, minRemH, kerf, pieceGap, nextPlacementId);
            allocations.add(mapped);
            totalPlaced += mapped.placements().size();
        }
        boolean feasible = totalPlaced > 0 && !allocations.isEmpty();
        return new MultiBinResult(feasible ? "FEASIBLE" : "NO_SOLUTION", feasible, engineType,
                resp.elapsedMs(), totalPlaced, totalRequested, allocations.size(),
                resp.totalCost(), resp.overallUtilizationPct(), allocations, resp.message());
    }

    private static MultiBinResult.BinAllocation mapAllocation(
            ProtocolBinAllocationOut a,
            List<NestingProblem.Part> itemTypes,
            long[] edgeUnitsByType,
            MultiBinProblem.BinInput srcBin,
            double minRemW,
            double minRemH,
            double kerf,
            double pieceGap,
            int[] nextPlacementId) throws IOException {
        double bw = a.width() / (double) UNITS_PER_MM;
        double bh = a.height() / (double) UNITS_PER_MM;
        List<PlacedPiece> grossPieces = new ArrayList<>(a.pieces().size());
        List<NestingResult.Placement> placements = new ArrayList<>(a.pieces().size());
        double maxNetUsedH = 0.0;

        for (ProtocolPlacedPiece p : a.pieces()) {
            if (p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                throw new IOException("自主直刀多板内核返回未知裁片类型: " + p.typeId());
            }
            NestingProblem.Part part = itemTypes.get(p.typeId());
            double lx = p.x() / (double) UNITS_PER_MM;
            double ly = p.y() / (double) UNITS_PER_MM;
            double lw = p.w() / (double) UNITS_PER_MM;
            double lh = p.h() / (double) UNITS_PER_MM;
            double edgeMm = edgeUnitsByType[p.typeId()] / (double) UNITS_PER_MM;
            double netW = p.rotated() ? part.shape().height() : part.shape().width();
            double netL = p.rotated() ? part.shape().width() : part.shape().height();
            double netX = clampCoord(lx + edgeMm, 0.0, Math.max(0.0, bw - netW));
            double netY = clampCoord(ly + edgeMm, 0.0, Math.max(0.0, bh - netL));
            int pid = nextPlacementId[0]++;
            grossPieces.add(new PlacedPiece(pid, part.name(), lx, ly, lw, lh, p.rotated(), part.id()));
            placements.add(new NestingResult.Placement(pid, part.id(), part.name(),
                    netX, netY, NestingProblem.Shape.rectangle(netW, netL), p.rotated() ? 90 : 0));
            maxNetUsedH = Math.max(maxNetUsedH, netY + netL);
        }

        List<CutStep> rawCuts = new ArrayList<>();
        List<MultiBinResult.CutStep> cuts = new ArrayList<>();
        if (a.cuts() != null) {
            int stepIdx = 1;
            for (ProtocolCutLine c : a.cuts()) {
                double pos = c.pos() / (double) UNITS_PER_MM;
                double start = c.start() / (double) UNITS_PER_MM;
                double end = c.end() / (double) UNITS_PER_MM;
                String typeLabel = c.horizontal() ? "横切" : "纵切";
                int stage = Math.max(1, c.stage());
                String desc = String.format("第 %d 阶段%s", stage, typeLabel);
                CutStep cs = new CutStep(stepIdx, typeLabel, pos, start, end, desc);
                cs.setStage(stage);
                rawCuts.add(cs);
                cuts.add(new MultiBinResult.CutStep(stepIdx++, typeLabel, pos, start, end, desc, stage));
            }
        }

        List<Defect> binDefects = toDefectList(srcBin);
        List<RemnantPiece> existingRem = new ArrayList<>();
        List<MultiBinResult.RemnantPiece> remnants = new ArrayList<>();
        if (a.remnants() != null) {
            int remIdx = 1;
            for (ProtocolRemnant r : a.remnants()) {
                double rx = r.x() / (double) UNITS_PER_MM;
                double ry = r.y() / (double) UNITS_PER_MM;
                double rw = r.w() / (double) UNITS_PER_MM;
                double rh = r.h() / (double) UNITS_PER_MM;
                if (rw < minRemW - EngineGeometry.COORDINATE_EPS_MM || rh < minRemH - EngineGeometry.COORDINATE_EPS_MM) {
                    continue;
                }
                if (rw <= EngineGeometry.COORDINATE_EPS_MM || rh <= EngineGeometry.COORDINATE_EPS_MM) {
                    continue;
                }
                if (!isRemnantCollisionFree(rx, ry, rw, rh, bw, bh, grossPieces, existingRem, rawCuts, kerf, pieceGap)) {
                    continue;
                }
                boolean hasDef = GuillotinePostProcessor.hasDefectOverlap(rx, ry, rw, rh, binDefects);
                String rid = String.format("REM-MB-%s-%d-%02d", a.binId(), Math.max(1, a.copyIndex()), remIdx++);
                String statusLabel = hasDef ? "带疵料头" : "可用料头";
                existingRem.add(new RemnantPiece(rid, statusLabel, rx, ry, rw, rh, rw * rh / 1_000_000.0, hasDef));
                remnants.add(new MultiBinResult.RemnantPiece(rid, statusLabel, rx, ry, rw, rh, rw * rh, hasDef));
            }
        }

        double usedH = a.usedHeight() > 0 ? Math.max(maxNetUsedH, a.usedHeight() / (double) UNITS_PER_MM) : maxNetUsedH;
        return new MultiBinResult.BinAllocation(
                a.binId(), Math.max(1, a.copyIndex()), bw, bh, Math.min(bh, usedH),
                a.unitCost(), a.isRemnant(), a.utilizationPct(), placements, cuts, remnants);
    }

    static boolean isRemnantCollisionFree(
            double x, double y, double w, double h, double matW, double matH,
            List<PlacedPiece> pieces, List<RemnantPiece> existingRemnants,
            List<CutStep> rawCuts, double kerf, double pieceGap) {
        double eps = EngineGeometry.COORDINATE_EPS_MM;
        if (x < -eps || y < -eps || x + w > matW + eps || y + h > matH + eps) return false;
        for (PlacedPiece p : pieces) {
            if (rectsOverlap(x, y, w, h, p.getX(), p.getY(), p.getW(), p.getL(), eps)) return false;
        }
        for (RemnantPiece r : existingRemnants) {
            if (rectsOverlap(x, y, w, h, r.getX(), r.getY(), r.getW(), r.getL(), eps)) return false;
        }
        if (kerf > eps || pieceGap > eps) {
            double halfKerf = kerf * 0.5;
            for (CutStep c : rawCuts) {
                boolean horizontal = "横切".equals(c.getType());
                double s = Math.min(c.getStart(), c.getEnd());
                double e = Math.max(c.getStart(), c.getEnd());
                if (horizontal) {
                    if ((c.getPos() + halfKerf > y + eps) && (c.getPos() - halfKerf < y + h - eps)
                            && (e > x + eps) && (s < x + w - eps)) {
                        return false;
                    }
                } else if ((c.getPos() + halfKerf > x + eps) && (c.getPos() - halfKerf < x + w - eps)
                        && (e > y + eps) && (s < y + h - eps)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean rectsOverlap(
            double ax, double ay, double aw, double ah, double bx, double by, double bw, double bh, double eps) {
        return ax + aw > bx + eps && bx + bw > ax + eps && ay + ah > by + eps && by + bh > ay + eps;
    }

    static boolean isGrainLocked(ConstraintPack pack, NestingProblem.Part part) {
        Boolean partLock = (part != null && part.rule() != null) ? part.rule().grainLocked() : null;
        if (Boolean.TRUE.equals(partLock)) return true;
        return pack != null && pack.enforceWoodGrain() && !Boolean.FALSE.equals(partLock);
    }

    static double resolveEdgeBandingMm(ConstraintPack pack, NestingProblem.Part part) {
        if (part != null && part.rule() != null && part.rule().edgeBandingMm() != null) {
            double v = part.rule().edgeBandingMm();
            return Double.isFinite(v) ? Math.max(0.0, v) : 0.0;
        }
        return (pack != null && Double.isFinite(pack.edgeBandingAllowanceMm()))
                ? Math.max(0.0, pack.edgeBandingAllowanceMm()) : 0.0;
    }

    static long[] edgeUnitsArray(ConstraintPack pack, List<NestingProblem.Part> itemTypes) {
        long[] units = new long[itemTypes.size()];
        for (int i = 0; i < itemTypes.size(); i++) {
            units[i] = Math.max(0L, toUnitsRounded(resolveEdgeBandingMm(pack, itemTypes.get(i))));
        }
        return units;
    }

    static boolean hasPositive(long[] arr) {
        for (long v : arr) {
            if (v > 0L) return true;
        }
        return false;
    }

    static double clampCoord(double v, double min, double max) {
        return EngineGeometry.normalizeZero(Math.max(min, Math.min(max, v)));
    }

    static List<ProtocolDefect> buildLocalDefectBoxes(
            List<Defect> defects, CoordinateFrame frame, double matW, double matL, long wUnits, long hUnits) {
        List<ProtocolDefect> out = new ArrayList<>(defects.size());
        for (Defect d : defects) {
            double lx = frame != null ? frame.toLocalX(d.getSafeX(), d.getSafeW()) : d.getSafeX();
            double ly = frame != null ? frame.toLocalY(d.getSafeY(), d.getSafeH()) : d.getSafeY();
            double left = Math.max(0.0, lx);
            double top = Math.max(0.0, ly);
            double right = Math.min(matW, lx + d.getSafeW());
            double bottom = Math.min(matL, ly + d.getSafeH());
            if (right > left + EngineGeometry.COORDINATE_EPS_MM && bottom > top + EngineGeometry.COORDINATE_EPS_MM) {
                long x0 = Math.max(0L, (long) Math.floor(left * UNITS_PER_MM + 1e-6));
                long y0 = Math.max(0L, (long) Math.floor(top * UNITS_PER_MM + 1e-6));
                long x1 = Math.min(wUnits, (long) Math.ceil(right * UNITS_PER_MM - 1e-6));
                long y1 = Math.min(hUnits, (long) Math.ceil(bottom * UNITS_PER_MM - 1e-6));
                if (x1 > x0 && y1 > y0) {
                    out.add(new ProtocolDefect(d.getId(), x0, y0, x1 - x0, y1 - y0));
                }
            }
        }
        return out;
    }

    static List<Defect> toDefectList(MultiBinProblem.BinInput bin) {
        if (bin == null || bin.exclusions().isEmpty()) return List.of();
        List<Defect> out = new ArrayList<>(bin.exclusions().size());
        for (NestingProblem.Exclusion exc : bin.exclusions()) {
            if (exc == null || exc.shape() == null) continue;
            out.add(new Defect(exc.id(), exc.x(), exc.y(), exc.shape().width(), exc.shape().height(), exc.clearance()));
        }
        return out;
    }

    static boolean resolveAllowRotation(ConstraintPack pack, ConstraintPipeline pipeline, NestingProblem.Part part) {
        if (isGrainLocked(pack, part)) return false;
        boolean allowRotation = part.allowRotation();
        if (pipeline.isNoop()) return allowRotation;
        if (GrainGroupRule.normalizedGroupId(part) != null) return false;
        if (part.rule() != null && part.rule().allowedAnglesDeg() != null && !part.rule().allowedAnglesDeg().isEmpty()) {
            List<Integer> angles = part.contourAngles();
            return allowRotation && (angles.contains(90) || angles.contains(270));
        }
        return allowRotation;
    }

    static String grainGroupId(NestingProblem.Part part) {
        return (part.rule() != null && part.rule().grainGroupId() != null)
                ? part.rule().grainGroupId().trim() : "";
    }

    static String kitGroupId(NestingProblem.Part part) {
        return (part.rule() != null && part.rule().kitGroupId() != null)
                ? part.rule().kitGroupId().trim() : "";
    }

    static int kitRatio(NestingProblem.Part part) {
        return (part.rule() != null && part.rule().kitRatio() != null)
                ? Math.max(1, part.rule().kitRatio()) : 1;
    }

    static ProtocolItemType buildSingleItemSpec(
            NestingProblem req, CoordinateFrame frame, ConstraintPipeline pipeline,
            NestingProblem.FabricRule fabricRule, ConstraintPack pack, long rollWUnits,
            int type, NestingProblem.Part part) {
        boolean allowRotation = resolveAllowRotation(pack, pipeline, part);
        long minX = 0L;
        long maxX = rollWUnits;
        if (!pipeline.isNoop()) {
            double[] physBounds = pipeline.clipXBounds(req, part, 0.0, frame.width());
            double localMinX = frame.isRightOrigin() ? (frame.width() - physBounds[1]) : physBounds[0];
            double localMaxX = frame.isRightOrigin() ? (frame.width() - physBounds[0]) : physBounds[1];
            // 可行区间向内保守取整，避免舍入越过左右布边禁区
            minX = Math.max(0L, (long) Math.ceil(localMinX * UNITS_PER_MM - 1e-6));
            maxX = Math.min(rollWUnits, (long) Math.floor(localMaxX * UNITS_PER_MM + 1e-6));
        }
        boolean useExplicitHardDefects = !pipeline.isNoop();
        List<Integer> hardDefectIds = useExplicitHardDefects
                ? pipeline.hardExclusionsFor(req, part).stream().map(NestingProblem.Exclusion::id).toList()
                : List.of();

        boolean patternMatchX = !pipeline.isNoop() && PatternRepeatRule.requiresPatternMatchX(req, part);
        boolean patternMatchY = !pipeline.isNoop() && PatternRepeatRule.requiresPatternMatchY(req, part);
        long patternPeriodX = (patternMatchX && fabricRule != null && fabricRule.repeatXMm() != null)
                ? toUnitsRounded(fabricRule.repeatXMm()) : 0L;
        long patternPeriodY = (patternMatchY && fabricRule != null && fabricRule.repeatYMm() != null)
                ? toUnitsRounded(fabricRule.repeatYMm()) : 0L;
        long patternPhaseX = (patternMatchX && fabricRule != null && fabricRule.phaseXMm() != null)
                ? toUnitsRounded(fabricRule.phaseXMm()) : 0L;
        long patternPhaseY = (patternMatchY && fabricRule != null && fabricRule.phaseYMm() != null)
                ? toUnitsRounded(fabricRule.phaseYMm()) : 0L;

        long edgeUnits = Math.max(0L, toUnitsRounded(resolveEdgeBandingMm(pack, part)));
        double[] anchor0 = PatternRepeatRule.transformedAnchor(part, 0);
        double[] anchor90 = PatternRepeatRule.transformedAnchor(part, 90);
        boolean hasPattern = patternMatchX || patternMatchY;
        return new ProtocolItemType(
                type, nativeUnits(part.shape().width()) + 2L * edgeUnits,
                nativeUnits(part.shape().height()) + 2L * edgeUnits,
                part.quantity(), allowRotation, minX, maxX, useExplicitHardDefects, hardDefectIds,
                patternMatchX, patternMatchY, patternPeriodX, patternPeriodY, patternPhaseX, patternPhaseY,
                hasPattern ? toUnitsRounded(anchor0[0]) + edgeUnits : 0L,
                hasPattern ? toUnitsRounded(anchor0[1]) + edgeUnits : 0L,
                hasPattern ? toUnitsRounded(anchor90[0]) + edgeUnits : 0L,
                hasPattern ? toUnitsRounded(anchor90[1]) + edgeUnits : 0L,
                toUnitsRounded(PatternRepeatRule.toleranceMm(part)),
                grainGroupId(part), kitGroupId(part), kitRatio(part));
    }

    static long nativeUnits(double millimeters) {
        double scaled = millimeters * UNITS_PER_MM;
        long units = Math.round(scaled);
        if (!Double.isFinite(scaled) || Math.abs(scaled - units) > .000001) {
            throw new IllegalArgumentException("尺寸必须是 0.1 mm 的整数倍: " + millimeters);
        }
        return units;
    }

    static long toUnitsRounded(double millimeters) {
        return Double.isFinite(millimeters) ? Math.round(millimeters * UNITS_PER_MM) : 0L;
    }

    record ProtocolDefect(int id, long x, long y, long w, long h) {}

    record ProtocolItemType(
            int typeId, long w, long h, int qty, boolean allowRotation, long minX, long maxX,
            boolean useExplicitHardDefects, List<Integer> hardDefectIds,
            boolean patternMatchX, boolean patternMatchY, long patternPeriodX, long patternPeriodY,
            long patternPhaseX, long patternPhaseY, long patternAnchorX0, long patternAnchorY0,
            long patternAnchorX90, long patternAnchorY90, long patternTolerance,
            String orientationGroupId, String kitGroupId, int kitRatio) {}

    record ProtocolPlacedPiece(int typeId, long x, long y, long w, long h, boolean rotated) {}

    record ProtocolCutLine(boolean horizontal, long pos, long start, long end, int stage) {}

    record ProtocolRemnant(long x, long y, long w, long h) {}

    record ProtocolRequest(
            String schemaVersion, long timeLimitMs, Integer threads, boolean streamIncumbents, long stagnationMs,
            long rollW, long rollH, boolean horizontalFirst, boolean nonGuillotine, boolean continuesAfterRegion,
            boolean rightOrigin, boolean mirrorY, long trimStart, long physicalRollH,
            long trimLeft, long trimRight, long trimTop, long trimBottom,
            long kerf, long pieceGap, double commonEdgeBonus, Integer maxStages,
            long minReusableW, long minReusableH, List<ProtocolDefect> defects, List<ProtocolItemType> itemTypes) {
        ProtocolRequest(
                String schemaVersion, long timeLimitMs, Integer threads, boolean streamIncumbents, long stagnationMs,
                long rollW, long rollH, boolean horizontalFirst, boolean continuesAfterRegion,
                boolean rightOrigin, boolean mirrorY, long trimStart, long physicalRollH,
                long trimLeft, long trimRight, long trimTop, long trimBottom,
                long kerf, long pieceGap, double commonEdgeBonus, Integer maxStages,
                long minReusableW, long minReusableH, List<ProtocolDefect> defects, List<ProtocolItemType> itemTypes) {
            this(schemaVersion, timeLimitMs, threads, streamIncumbents, stagnationMs,
                    rollW, rollH, horizontalFirst, false, continuesAfterRegion,
                    rightOrigin, mirrorY, trimStart, physicalRollH,
                    trimLeft, trimRight, trimTop, trimBottom,
                    kerf, pieceGap, commonEdgeBonus, maxStages,
                    minReusableW, minReusableH, defects, itemTypes);
        }
    }

    record ProtocolResponse(
            String schemaVersion, String status, long elapsedMs, long exploredNodes, int beamWidthReached,
            String message, List<ProtocolPlacedPiece> pieces, List<ProtocolCutLine> cuts, List<ProtocolRemnant> remnants) {}

    private record ProtocolBinSpec(
            String binId, long width, long height, int maxCopies, double unitCost, boolean isRemnant,
            int priority, boolean continuesAfterRegion, long trimLeft, long trimRight, long trimTop, long trimBottom,
            List<ProtocolDefect> defects) {}

    private record ProtocolMultiBinRequest(
            boolean multiBin, String schemaVersion, long timeLimitMs, Integer threads, String strategy,
            boolean horizontalFirst, boolean nonGuillotine, long kerf, long pieceGap, double commonEdgeBonus, Integer maxStages,
            long minReusableW, long minReusableH, List<ProtocolBinSpec> bins, List<ProtocolItemType> itemTypes) {}

    private record ProtocolBinAllocationOut(
            String binId, int copyIndex, long width, long height, long usedHeight, double unitCost,
            boolean isRemnant, double utilizationPct, List<ProtocolPlacedPiece> pieces,
            List<ProtocolCutLine> cuts, List<ProtocolRemnant> remnants) {}

    private record ProtocolMultiBinResponse(
            String schemaVersion, String status, long elapsedMs, int totalPlaced, int totalRequested,
            int binsUsed, double totalCost, double totalAreaMm2, double overallUtilizationPct,
            String message, List<ProtocolBinAllocationOut> allocations) {}
}
