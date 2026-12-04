package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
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
import java.util.List;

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
        ConstraintPack pack = req.constraintPack();
        double trimLeft = pack != null ? Math.max(0.0, pack.trimLeftMm()) : 0.0;
        double trimRight = pack != null ? Math.max(0.0, pack.trimRightMm()) : 0.0;
        double trimTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double trimBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;
        double usableX0 = frame.isRightOrigin() ? trimRight : trimLeft;
        double usableX1 = Math.max(usableX0, frame.width() - (frame.isRightOrigin() ? trimLeft : trimRight));
        double usableY0 = frame.isMirrorY() ? trimBottom : trimTop;
        double usableY1 = Math.max(usableY0, frame.activeLength() - (frame.isMirrorY() ? trimTop : trimBottom));

        double kerf = Math.max(0.0, req.process().kerf());
        double effGap = Math.max(kerf, Math.max(0.0, req.process().pieceGap()));
        List<Rect> freeRects = new ArrayList<>();
        if (usableX1 > usableX0 && usableY1 > usableY0) {
            freeRects.add(new Rect(usableX0, usableY0, usableX1 - usableX0, usableY1 - usableY0));
        }

        List<Defect> defects = EngineGeometry.defects(req);
        for (Defect d : defects) {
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
        int pieceId = 0;
        for (NestingProblem.Part part : expanded) {
            ComputationCancellation.check();
            boolean allowRot = part.allowRotation() && !CutKernelGuillotineEngine.isGrainLocked(pack, part);
            double bestScore = Double.POSITIVE_INFINITY;
            double bestX = 0, bestY = 0, bestW = 0, bestH = 0;
            boolean bestRot = false;
            boolean found = false;

            for (int rot = 0; rot < 2; rot++) {
                if (rot == 1 && (!allowRot || Math.abs(part.shape().width() - part.shape().height()) < EPS)) continue;
                double pw = rot == 1 ? part.shape().height() : part.shape().width();
                double ph = rot == 1 ? part.shape().width() : part.shape().height();
                for (Rect fr : freeRects) {
                    if (fr.w + EPS < pw || fr.h + EPS < ph) continue;
                    double s = Math.min(fr.w - pw, fr.h - ph);
                    if (s < bestScore - EPS) {
                        bestScore = s;
                        bestX = fr.x;
                        bestY = fr.y;
                        bestW = pw;
                        bestH = ph;
                        bestRot = (rot == 1);
                        found = true;
                    }
                }
            }
            if (found) {
                placed.add(new PlacedPiece(pieceId++, part.name(),
                        frame.toPhysicalX(bestX, bestW), frame.toPhysicalY(bestY, bestH),
                        bestW, bestH, bestRot, part.id()));
                splitFreeRects(freeRects, new Rect(bestX - effGap, bestY - effGap, bestW + 2 * effGap, bestH + 2 * effGap));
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
