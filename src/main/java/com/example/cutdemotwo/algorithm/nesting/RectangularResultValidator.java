package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;

import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Engine-independent checks before a candidate may be exposed or saved as a plan. */
final class RectangularResultValidator {
    private static final double EPS = EngineGeometry.COORDINATE_EPS_MM;
    static String validate(NestingProblem input, EngineResult output) {
        ComputationCancellation.check();
        ConstraintPipeline pipeline = IndustryConstraintPackRegistry.forProblem(input);
        Map<Integer, NestingProblem.Part> demands = new HashMap<>();
        input.parts().forEach(p -> demands.put(p.id(), p));
        Map<Integer, Integer> counts = new HashMap<>();
        Set<Integer> ids = new HashSet<>();
        var pieces = output.getPieces();
        int n = pieces.size();
        double[] px0 = new double[n];
        double[] py0 = new double[n];
        double[] px1 = new double[n];
        double[] py1 = new double[n];
        double[] pw = new double[n];
        double[] pl = new double[n];
        for (int i = 0; i < n; i++) {
            var p = pieces.get(i);
            px0[i] = Double.isFinite(p.getX()) ? p.getX() : 0.0;
            py0[i] = Double.isFinite(p.getY()) ? p.getY() : 0.0;
            pw[i] = Double.isFinite(p.getW()) && p.getW() > 0.0 ? p.getW() : 0.0;
            pl[i] = Double.isFinite(p.getL()) && p.getL() > 0.0 ? p.getL() : 0.0;
            px1[i] = px0[i] + pw[i];
            py1[i] = py0[i] + pl[i];
        }
        AabbBvh pieceBvh = n > 0 ? AabbBvh.build(px0, py0, px1, py1, n) : null;
        double minSeparation = Math.max(Math.max(0.0, input.process().pieceGap()), Math.max(0.0, input.process().kerf()));
        AabbBvh sharedHardExclBvh = null;
        double[] sharedExclX0 = null, sharedExclY0 = null, sharedExclX1 = null, sharedExclY1 = null;
        if (pipeline.isNoop() && input.material().exclusions().size() > 8) {
            var excls = input.material().exclusions();
            int en = excls.size();
            sharedExclX0 = new double[en];
            sharedExclY0 = new double[en];
            sharedExclX1 = new double[en];
            sharedExclY1 = new double[en];
            for (int ei = 0; ei < en; ei++) {
                var d = excls.get(ei);
                sharedExclX0[ei] = d.x() - d.clearance();
                sharedExclY0[ei] = d.y() - d.clearance();
                sharedExclX1[ei] = sharedExclX0[ei] + d.shape().width() + d.clearance() * 2;
                sharedExclY1[ei] = sharedExclY0[ei] + d.shape().height() + d.clearance() * 2;
            }
            sharedHardExclBvh = AabbBvh.build(sharedExclX0, sharedExclY0, sharedExclX1, sharedExclY1, en);
        }
        for (int i = 0; i < n; i++) {
            ComputationCancellation.check();
            var p = pieces.get(i);
            var demand = demands.get(p.getDemandId());
            if (demand == null || !ids.add(p.getId())) return "求解结果的裁片标识或需求归属无效";
            if (counts.merge(demand.id(), 1, Integer::sum) > demand.quantity()) return "求解结果超过需求数量";
            double w = p.isRotated() ? demand.shape().height() : demand.shape().width();
            double h = p.isRotated() ? demand.shape().width() : demand.shape().height();
            if ((p.isRotated() && !demand.allowRotation()) || Math.abs(p.getW() - w) > EPS || Math.abs(p.getL() - h) > EPS)
                return "求解结果改变了裁片尺寸或违反旋转约束";
            double x = p.getX(), y = p.getY(), rw = p.getW(), rl = p.getL();
            if (!inside(x, y, rw, rl, input)) return "求解结果裁片越界或重叠";
            final int curIdx = i;
            if (pieceBvh != null && pieceBvh.queryAny(px0[i], py0[i], px1[i], py1[i],
                    j -> j < curIdx && overlap(px0[j], py0[j], px1[j], py1[j], px0[curIdx], py0[curIdx], px1[curIdx], py1[curIdx]))) {
                return "求解结果裁片越界或重叠";
            }
            if (minSeparation > EPS && pieceBvh != null && pieceBvh.queryAnyExpanded(
                    px0[i], py0[i], px1[i], py1[i], minSeparation,
                    j -> j < curIdx && violatesSpacing(px0[j], py0[j], px1[j], py1[j], px0[curIdx], py0[curIdx], px1[curIdx], py1[curIdx], minSeparation))) {
                return "求解结果未满足裁片间距或刀缝约束";
            }
            if (sharedHardExclBvh != null) {
                final double[] ex0 = sharedExclX0, ey0 = sharedExclY0, ex1 = sharedExclX1, ey1 = sharedExclY1;
                if (sharedHardExclBvh.queryAny(px0[i], py0[i], px1[i], py1[i],
                        ei -> overlap(px0[curIdx], py0[curIdx], px1[curIdx], py1[curIdx], ex0[ei], ey0[ei], ex1[ei], ey1[ei]))) {
                    return "求解结果进入禁入区域";
                }
            } else {
                var hardExclusions = pipeline.isNoop() ? input.material().exclusions() : pipeline.hardExclusionsFor(input, demand);
                for (var d : hardExclusions) {
                    ComputationCancellation.check();
                    double ex0 = d.x() - d.clearance();
                    double ey0 = d.y() - d.clearance();
                    double ex1 = ex0 + d.shape().width() + d.clearance() * 2;
                    double ey1 = ey0 + d.shape().height() + d.clearance() * 2;
                    if (overlap(px0[i], py0[i], px1[i], py1[i], ex0, ey0, ex1, ey1)) return "求解结果进入禁入区域";
                }
            }
        }
        Set<String> leftovers = new HashSet<>();
        var remnants = output.getRemnants();
        int rn = remnants.size();
        double[] rx0 = new double[rn];
        double[] ry0 = new double[rn];
        double[] rx1 = new double[rn];
        double[] ry1 = new double[rn];
        for (int i = 0; i < rn; i++) {
            var r = remnants.get(i);
            rx0[i] = Double.isFinite(r.getX()) ? r.getX() : 0.0;
            ry0[i] = Double.isFinite(r.getY()) ? r.getY() : 0.0;
            rx1[i] = rx0[i] + (Double.isFinite(r.getW()) && r.getW() > 0.0 ? r.getW() : 0.0);
            ry1[i] = ry0[i] + (Double.isFinite(r.getL()) && r.getL() > 0.0 ? r.getL() : 0.0);
        }
        AabbBvh remnantBvh = rn > 0 ? AabbBvh.build(rx0, ry0, rx1, ry1, rn) : null;
        for (int i = 0; i < rn; i++) {
            ComputationCancellation.check();
            var r = remnants.get(i);
            if (r.getId() == null || r.getId().isBlank() || !leftovers.add(r.getId())
                    || !inside(r.getX(), r.getY(), r.getW(), r.getL(), input)) {
                return "求解结果余料越界、重叠或标识重复";
            }
            final int curIdx = i;
            if (pieceBvh != null && pieceBvh.queryAny(rx0[i], ry0[i], rx1[i], ry1[i],
                    j -> overlap(px0[j], py0[j], px1[j], py1[j], rx0[curIdx], ry0[curIdx], rx1[curIdx], ry1[curIdx]))) {
                return "求解结果余料越界、重叠或标识重复";
            }
            if (remnantBvh != null && remnantBvh.queryAny(rx0[i], ry0[i], rx1[i], ry1[i],
                    j -> j < curIdx && overlap(rx0[j], ry0[j], rx1[j], ry1[j], rx0[curIdx], ry0[curIdx], rx1[curIdx], ry1[curIdx]))) {
                return "求解结果余料越界、重叠或标识重复";
            }
        }
        if (!Double.isFinite(output.getSuggestedFeedLength()) || output.getSuggestedFeedLength() < 0
                || output.getSuggestedFeedLength() > input.height() + EPS) return "求解结果的进给长度无效";
        double halfKerf = Math.max(0.0, input.process().kerf()) * 0.5;
        Integer maxStages = input.process().maxStages();
        int allowedMaxStage = maxStages == null ? Integer.MAX_VALUE
                : (maxStages + (input.process().trimStart() > EPS ? 1 : 0));
        for (var c : output.getCuts()) {
            ComputationCancellation.check();
            boolean horizontal = "横切".equals(c.getType());
            if (!horizontal && !"纵切".equals(c.getType())) return "求解结果包含未知刀路类型";
            double x1 = c.getStartX() == null ? (horizontal ? c.getStart() : c.getPos()) : c.getStartX();
            double y1 = c.getStartY() == null ? (horizontal ? c.getPos() : c.getStart()) : c.getStartY();
            double x2 = c.getEndX() == null ? (horizontal ? c.getEnd() : c.getPos()) : c.getEndX();
            double y2 = c.getEndY() == null ? (horizontal ? c.getPos() : c.getEnd()) : c.getEndY();
            if (!pointInside(x1, y1, input) || !pointInside(x2, y2, input)
                    || (horizontal ? Math.abs(y1-y2) > EPS : Math.abs(x1-x2) > EPS)) return "求解结果刀路越界或方向无效";
            if (c.getStage() != null && c.getStage() > allowedMaxStage) {
                return "求解结果超出直刀最大通切阶数限制";
            }
            if (penetratesAnyPiece(horizontal, x1, y1, x2, y2, halfKerf, pieceBvh, px0, py0, px1, py1)) {
                return "求解结果直刀刀路劈穿裁片内部";
            }
        }
        if (!pipeline.isNoop()) {
            var placements = output.getPieces().stream().map(p -> new NestingResult.Placement(
                    p.getId(), p.getDemandId(), p.getName(), p.getX(), p.getY(),
                    NestingProblem.Shape.rectangle(p.getW(), p.getL()), p.isRotated() ? 90 : 0)).toList();
            var remnantList = output.getRemnants().stream().map(r -> new NestingResult.Leftover(
                    r.getId(), r.getX(), r.getY(),
                    NestingProblem.Shape.rectangle(r.getW(), r.getL()), r.isHasDefect())).toList();
            String constraintError = pipeline.validateResult(input, placements, remnantList);
            if (constraintError != null) return constraintError;
        }
        return null;
    }
    private static boolean pointInside(double x, double y, NestingProblem p) {
        return Double.isFinite(x) && Double.isFinite(y) && x >= -EPS && y >= -EPS && x <= p.width() + EPS && y <= p.height() + EPS;
    }
    private static boolean inside(double x, double y, double w, double h, NestingProblem p) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(w) && Double.isFinite(h)
                && x >= -EPS && y >= -EPS && w > 0 && h > 0
                && x + w <= p.width() + EPS && y + h <= p.height() + EPS;
    }
    private static boolean overlap(double ax0, double ay0, double ax1, double ay1,
                                   double bx0, double by0, double bx1, double by1) {
        return ax1 > bx0 + EPS && bx1 > ax0 + EPS && ay1 > by0 + EPS && by1 > ay0 + EPS;
    }
    private static boolean violatesSpacing(double ax0, double ay0, double ax1, double ay1,
                                           double bx0, double by0, double bx1, double by1, double minSep) {
        return ax1 + minSep > bx0 + EPS && bx1 + minSep > ax0 + EPS
                && ay1 + minSep > by0 + EPS && by1 + minSep > ay0 + EPS;
    }
    private static boolean penetratesAnyPiece(boolean horizontal, double x1, double y1, double x2, double y2,
                                              double halfKerf, AabbBvh pieceBvh,
                                              double[] px0, double[] py0, double[] px1, double[] py1) {
        if (pieceBvh == null) return false;
        if (horizontal) {
            double y = (y1 + y2) * 0.5;
            double minX = Math.min(x1, x2);
            double maxX = Math.max(x1, x2);
            return pieceBvh.queryAny(minX, y - halfKerf, maxX, y + halfKerf,
                    j -> (y + halfKerf > py0[j] + EPS) && (y - halfKerf < py1[j] - EPS)
                            && (maxX > px0[j] + EPS) && (minX < px1[j] - EPS));
        } else {
            double x = (x1 + x2) * 0.5;
            double minY = Math.min(y1, y2);
            double maxY = Math.max(y1, y2);
            return pieceBvh.queryAny(x - halfKerf, minY, x + halfKerf, maxY,
                    j -> (x + halfKerf > px0[j] + EPS) && (x - halfKerf < px1[j] - EPS)
                            && (maxY > py0[j] + EPS) && (minY < py1[j] - EPS));
        }
    }
}
