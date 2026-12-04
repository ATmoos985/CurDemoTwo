package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPackRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.contracts.geometry.CutStep;
import com.example.cutdemotwo.contracts.geometry.Defect;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 Java 二维非通切正交矩形排料后备引擎 {@code javaorthogonal}。
 * 当原生 C++ {@code cutkernel-orthogonal} 不可用时提供确定性 MaxRects-BSSF 求解与共边去重刀路。
 */
@Service
public class JavaOrthogonalSolverEngine implements ICutSolverEngine {
    private static final double EPS = 1e-6;
    private final ToolpathOptimizerService toolpathOptimizerService;

    @Autowired
    public JavaOrthogonalSolverEngine(ToolpathOptimizerService toolpathOptimizerService) {
        this.toolpathOptimizerService = toolpathOptimizerService != null ? toolpathOptimizerService : new ToolpathOptimizerService();
    }

    public JavaOrthogonalSolverEngine() {
        this(new ToolpathOptimizerService());
    }

    @Override
    public String getEngineType() {
        return "javaorthogonal";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public EngineCapabilities capabilities() {
        return new EngineCapabilities(
                getEngineType(),
                "1",
                List.of("RECTANGLE"),
                List.of("ORTHOGONAL"),
                List.of("MAXIMIZE_PIECE_AREA"),
                0.1,
                true
        );
    }

    private record Rect(double x, double y, double w, double h) {
        double x2() { return x + w; }
        double y2() { return y + h; }
    }

    @Override
    public EngineResult solve(NestingProblem req) {
        ComputationCancellation.check();
        CoordinateFrame frame = CoordinateFrame.of(req);
        ConstraintPipeline pipeline = IndustryConstraintPackRegistry.forProblem(req);
        ConstraintPack pack = req.constraintPack();

        double[] baseX = pipeline.clipXBounds(req, null, 0.0, frame.width());
        double[] baseY = pipeline.clipYBounds(req, null, 0.0, frame.height());
        double trimLeft = Math.max(0.0, baseX[0]);
        double trimRight = Math.max(0.0, frame.width() - baseX[1]);
        double trimTop = Math.max(0.0, baseY[0]);
        double trimBottom = Math.max(0.0, frame.height() - baseY[1]);
        double usableX0 = frame.isRightOrigin() ? trimRight : trimLeft;
        double usableX1 = Math.max(usableX0, frame.width() - (frame.isRightOrigin() ? trimLeft : trimRight));
        double usableY0 = frame.isMirrorY()
                ? Math.max(0.0, trimBottom - frame.trimStart())
                : Math.max(0.0, trimTop - frame.trimStart());
        double usableY1 = Math.max(usableY0, frame.activeLength() - (frame.isMirrorY() ? trimTop : trimBottom));

        double kerf = Math.max(0.0, req.process().kerf());
        double effGap = Math.max(kerf, Math.max(0.0, req.process().pieceGap()));
        List<Rect> freeRects = new ArrayList<>();
        if (usableX1 > usableX0 && usableY1 > usableY0) {
            freeRects.add(new Rect(usableX0, usableY0, usableX1 - usableX0, usableY1 - usableY0));
        }

        List<Defect> allDefects = EngineGeometry.defects(req);
        for (Defect d : allDefects) {
            double lx = frame.toLocalX(d.getX(), d.getW());
            double ly = frame.toLocalY(d.getY(), d.getH());
            splitFreeRects(freeRects, new Rect(lx, ly, d.getW(), d.getH()));
        }

        List<NestingProblem.Part> expanded = new ArrayList<>();
        for (NestingProblem.Part part : req.parts()) {
            for (int q = 0; q < part.quantity(); q++) expanded.add(part);
        }
        expanded.sort(Comparator.comparingDouble((NestingProblem.Part p) -> p.shape().width() * p.shape().height()).reversed());

        List<PlacedPiece> placed = new ArrayList<>();
        List<Rect> occupiedGrossLocal = new ArrayList<>();
        int pieceId = 0;
        for (NestingProblem.Part part : expanded) {
            ComputationCancellation.check();
            boolean allowRot = isRotationAllowed(pack, part);
            double edgeMm = ConstraintPackRule.resolveEdgeBandingMm(pack, part);
            double[] partPhysX = pipeline.clipXBounds(req, part, 0.0, frame.width());
            double[] partPhysY = pipeline.clipYBounds(req, part, 0.0, frame.height());
            double pLeft = Math.max(0.0, partPhysX[0]);
            double pRight = Math.max(0.0, frame.width() - partPhysX[1]);
            double pTop = Math.max(0.0, partPhysY[0]);
            double pBottom = Math.max(0.0, frame.height() - partPhysY[1]);
            double partLocalX0 = frame.isRightOrigin() ? pRight : pLeft;
            double partLocalX1 = Math.max(partLocalX0, frame.width() - (frame.isRightOrigin() ? pLeft : pRight));
            double partLocalY0 = frame.isMirrorY()
                    ? Math.max(0.0, pBottom - frame.trimStart())
                    : Math.max(0.0, pTop - frame.trimStart());
            double partLocalY1 = Math.max(partLocalY0, frame.activeLength() - (frame.isMirrorY() ? pTop : pBottom));

            PlacementCandidate cand = findBestPlacement(
                    freeRects, part, allowRot, edgeMm, partLocalX0, partLocalX1, partLocalY0, partLocalY1);

            // 若全避疵无解且该件存在软疵点可穿透，则回退为仅避让硬疵点 + 已排件占用区
            if (cand == null && !pipeline.isNoop()) {
                List<NestingProblem.Exclusion> hardExcl = pipeline.hardExclusionsFor(req, part);
                if (hardExcl.size() < req.material().exclusions().size()) {
                    List<Rect> hardFree = new ArrayList<>();
                    if (partLocalX1 > partLocalX0 && partLocalY1 > partLocalY0) {
                        hardFree.add(new Rect(partLocalX0, partLocalY0, partLocalX1 - partLocalX0, partLocalY1 - partLocalY0));
                    }
                    for (NestingProblem.Exclusion ex : hardExcl) {
                        double sx = Math.max(0.0, ex.x() - ex.clearance());
                        double sy = Math.max(0.0, ex.y() - ex.clearance());
                        double sw = ex.shape().width() + 2.0 * ex.clearance();
                        double sh = ex.shape().height() + 2.0 * ex.clearance();
                        splitFreeRects(hardFree, new Rect(frame.toLocalX(sx, sw), frame.toLocalY(sy, sh), sw, sh));
                    }
                    for (Rect occ : occupiedGrossLocal) {
                        splitFreeRects(hardFree, new Rect(occ.x - effGap, occ.y - effGap, occ.w + 2 * effGap, occ.h + 2 * effGap));
                    }
                    cand = findBestPlacement(
                            hardFree, part, allowRot, edgeMm, partLocalX0, partLocalX1, partLocalY0, partLocalY1);
                }
            }

            if (cand != null) {
                double netLocalX = cand.grossX + edgeMm;
                double netLocalY = cand.grossY + edgeMm;
                placed.add(new PlacedPiece(pieceId++, part.name(),
                        frame.toPhysicalX(netLocalX, cand.netW), frame.toPhysicalY(netLocalY, cand.netH),
                        cand.netW, cand.netH, cand.rotated, part.id()));
                Rect grossRect = new Rect(cand.grossX, cand.grossY, cand.grossW, cand.grossH);
                occupiedGrossLocal.add(grossRect);
                splitFreeRects(freeRects, new Rect(
                        grossRect.x - effGap, grossRect.y - effGap,
                        grossRect.w + 2 * effGap, grossRect.h + 2 * effGap));
            }
        }

        // 成套齐套绑定防呆：剔除出现断套的残余分组件，保持与 ConstraintPackRule.verifyKitCompleteness 一致
        if (pack != null && pack.kitBindingEnabled() && !placed.isEmpty()) {
            Set<Integer> broken = CrossCutSolverService.findBrokenKitDemandIds(
                    req, placed.stream().map(PlacedPiece::getDemandId).toList());
            if (!broken.isEmpty()) {
                placed.removeIf(p -> broken.contains(p.getDemandId()));
            }
        }

        List<CutStep> rawCuts = new ArrayList<>();
        int stepIdx = 1;
        double hk = kerf / 2.0;
        for (PlacedPiece p : placed) {
            double x0 = Math.max(0.0, p.getX() - hk);
            double x1 = Math.min(frame.width(), p.getX() + p.getW() + hk);
            double y0 = Math.max(0.0, p.getY() - hk);
            double y1 = Math.min(frame.height(), p.getY() + p.getL() + hk);
            if (y0 > EPS && y0 < frame.height() - EPS && x1 > x0 + EPS) rawCuts.add(new CutStep(stepIdx++, "横切", y0, x0, x1, "正交轮廓横切"));
            if (y1 > EPS && y1 < frame.height() - EPS && x1 > x0 + EPS) rawCuts.add(new CutStep(stepIdx++, "横切", y1, x0, x1, "正交轮廓横切"));
            if (x0 > EPS && x0 < frame.width() - EPS && y1 > y0 + EPS) rawCuts.add(new CutStep(stepIdx++, "纵切", x0, y0, y1, "正交轮廓纵切"));
            if (x1 > EPS && x1 < frame.width() - EPS && y1 > y0 + EPS) rawCuts.add(new CutStep(stepIdx++, "纵切", x1, y0, y1, "正交轮廓纵切"));
        }
        List<CutStep> dedup = toolpathOptimizerService.deduplicateCommonEdges(rawCuts, 0.05);
        List<CutStep> chained = toolpathOptimizerService.optimizeAndChain(dedup, frame.homeX(), frame.homeY(), false);

        EngineResult res = new EngineResult();
        res.setSuccess(true);
        res.setPieces(placed);
        res.setCuts(chained);
        res.setRemnants(List.of());
        res.setSuggestedFeedLength(GuillotinePostProcessor.suggestedFeedLength(placed));
        return res;
    }

    private record PlacementCandidate(double grossX, double grossY, double grossW, double grossH,
                                      double netW, double netH, boolean rotated) {}

    private static boolean isRotationAllowed(ConstraintPack pack, NestingProblem.Part part) {
        if (!part.allowRotation() || ConstraintPackRule.isGrainLocked(pack, part)) {
            return false;
        }
        if (part.rule() != null && part.rule().allowedAnglesDeg() != null && !part.rule().allowedAnglesDeg().isEmpty()) {
            return part.rule().allowedAnglesDeg().stream().anyMatch(a -> a != null && (Math.floorMod(a, 180) == 90));
        }
        return true;
    }

    private static PlacementCandidate findBestPlacement(
            List<Rect> freeRects,
            NestingProblem.Part part,
            boolean allowRot,
            double edgeMm,
            double minX,
            double maxX,
            double minY,
            double maxY
    ) {
        double bestScore = Double.POSITIVE_INFINITY;
        PlacementCandidate best = null;
        for (int rot = 0; rot < 2; rot++) {
            if (rot == 1 && (!allowRot || Math.abs(part.shape().width() - part.shape().height()) < EPS)) continue;
            double netW = rot == 1 ? part.shape().height() : part.shape().width();
            double netH = rot == 1 ? part.shape().width() : part.shape().height();
            double grossW = netW + 2.0 * edgeMm;
            double grossH = netH + 2.0 * edgeMm;
            for (Rect fr : freeRects) {
                double rx0 = Math.max(fr.x, minX);
                double ry0 = Math.max(fr.y, minY);
                double rx1 = Math.min(fr.x2(), maxX);
                double ry1 = Math.min(fr.y2(), maxY);
                double rw = rx1 - rx0;
                double rh = ry1 - ry0;
                if (rw + EPS < grossW || rh + EPS < grossH) continue;
                double s = Math.min(rw - grossW, rh - grossH);
                if (s < bestScore - EPS) {
                    bestScore = s;
                    best = new PlacementCandidate(rx0, ry0, grossW, grossH, netW, netH, rot == 1);
                }
            }
        }
        return best;
    }

    private static void splitFreeRects(List<Rect> freeRects, Rect excl) {
        List<Rect> next = new ArrayList<>(freeRects.size() + 8);
        for (Rect r : freeRects) {
            if (r.x >= excl.x2() - EPS || excl.x >= r.x2() - EPS || r.y >= excl.y2() - EPS || excl.y >= r.y2() - EPS) {
                next.add(r);
                continue;
            }
            if (excl.x > r.x + EPS) next.add(new Rect(r.x, r.y, excl.x - r.x, r.h));
            if (excl.x2() < r.x2() - EPS) next.add(new Rect(excl.x2(), r.y, r.x2() - excl.x2(), r.h));
            if (excl.y > r.y + EPS) next.add(new Rect(r.x, r.y, r.w, excl.y - r.y));
            if (excl.y2() < r.y2() - EPS) next.add(new Rect(r.x, excl.y2(), r.w, r.y2() - excl.y2()));
        }
        boolean[] dead = new boolean[next.size()];
        for (int i = 0; i < next.size(); i++) {
            if (dead[i]) continue;
            Rect a = next.get(i);
            for (int j = i + 1; j < next.size(); j++) {
                if (dead[j]) continue;
                Rect b = next.get(j);
                if (contains(a, b)) dead[j] = true;
                else if (contains(b, a)) { dead[i] = true; break; }
            }
        }
        freeRects.clear();
        for (int i = 0; i < next.size(); i++) {
            if (!dead[i] && next.get(i).w > EPS && next.get(i).h > EPS) freeRects.add(next.get(i));
        }
    }

    private static boolean contains(Rect outer, Rect inner) {
        return inner.x >= outer.x - EPS && inner.y >= outer.y - EPS
                && inner.x2() <= outer.x2() + EPS && inner.y2() <= outer.y2() + EPS;
    }
}
