package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.contracts.geometry.CutStep;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.geometry.RemnantPiece;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link RectangularResultValidator}（{@link AabbBvh} 加速）与独立 O(N^2) 暴力几何真值预言机的差分对账测试。
 */
class RectangularResultValidatorDifferentialTests {

    private static final double EPS = EngineGeometry.COORDINATE_EPS_MM;

    /** 独立 O(N^2) 暴力校验预言机（完全不依赖 AabbBvh）。 */
    private static String bruteForceValidate(NestingProblem input, EngineResult output) {
        Map<Integer, NestingProblem.Part> demands = new HashMap<>();
        input.parts().forEach(p -> demands.put(p.id(), p));
        Map<Integer, Integer> counts = new HashMap<>();
        Set<Integer> ids = new HashSet<>();
        var pieces = output.getPieces();
        int n = pieces.size();
        double minSep = Math.max(Math.max(0.0, input.process().pieceGap()), Math.max(0.0, input.process().kerf()));

        for (int i = 0; i < n; i++) {
            var p = pieces.get(i);
            var d = demands.get(p.getDemandId());
            if (d == null || !ids.add(p.getId())) return "求解结果的裁片标识或需求归属无效";
            if (counts.merge(d.id(), 1, Integer::sum) > d.quantity()) return "求解结果超过需求数量";
            double w = p.isRotated() ? d.shape().height() : d.shape().width();
            double h = p.isRotated() ? d.shape().width() : d.shape().height();
            if ((p.isRotated() && !d.allowRotation()) || Math.abs(p.getW() - w) > EPS || Math.abs(p.getL() - h) > EPS) {
                return "求解结果改变了裁片尺寸或违反旋转约束";
            }
            if (!Double.isFinite(p.getX()) || !Double.isFinite(p.getY())
                    || !Double.isFinite(p.getW()) || !Double.isFinite(p.getL())
                    || p.getX() < -EPS || p.getY() < -EPS || p.getW() <= 0 || p.getL() <= 0
                    || p.getX() + p.getW() > input.width() + EPS || p.getY() + p.getL() > input.height() + EPS) {
                return "求解结果裁片越界或重叠";
            }
            for (int j = 0; j < i; j++) {
                var q = pieces.get(j);
                if (rectOverlap(q.getX(), q.getY(), q.getX() + q.getW(), q.getY() + q.getL(),
                        p.getX(), p.getY(), p.getX() + p.getW(), p.getY() + p.getL())) {
                    return "求解结果裁片越界或重叠";
                }
            }
            if (minSep > EPS) {
                for (int j = 0; j < i; j++) {
                    var q = pieces.get(j);
                    if (violatesSpacing(q.getX(), q.getY(), q.getX() + q.getW(), q.getY() + q.getL(),
                            p.getX(), p.getY(), p.getX() + p.getW(), p.getY() + p.getL(), minSep)) {
                        return "求解结果未满足裁片间距或刀缝约束";
                    }
                }
            }
            for (var ex : input.material().exclusions()) {
                double ex0 = ex.x() - ex.clearance();
                double ey0 = ex.y() - ex.clearance();
                double ex1 = ex0 + ex.shape().width() + ex.clearance() * 2;
                double ey1 = ey0 + ex.shape().height() + ex.clearance() * 2;
                if (rectOverlap(p.getX(), p.getY(), p.getX() + p.getW(), p.getY() + p.getL(), ex0, ey0, ex1, ey1)) {
                    return "求解结果进入禁入区域";
                }
            }
        }

        Set<String> remnantIds = new HashSet<>();
        var remnants = output.getRemnants();
        for (int i = 0; i < remnants.size(); i++) {
            var r = remnants.get(i);
            if (r.getId() == null || r.getId().isBlank() || !remnantIds.add(r.getId())
                    || !Double.isFinite(r.getX()) || !Double.isFinite(r.getY())
                    || !Double.isFinite(r.getW()) || !Double.isFinite(r.getL())
                    || r.getX() < -EPS || r.getY() < -EPS || r.getW() <= 0 || r.getL() <= 0
                    || r.getX() + r.getW() > input.width() + EPS || r.getY() + r.getL() > input.height() + EPS) {
                return "求解结果余料越界、重叠或标识重复";
            }
            for (var p : pieces) {
                if (rectOverlap(p.getX(), p.getY(), p.getX() + p.getW(), p.getY() + p.getL(),
                        r.getX(), r.getY(), r.getX() + r.getW(), r.getY() + r.getL())) {
                    return "求解结果余料越界、重叠或标识重复";
                }
            }
            for (int j = 0; j < i; j++) {
                var q = remnants.get(j);
                if (rectOverlap(q.getX(), q.getY(), q.getX() + q.getW(), q.getY() + q.getL(),
                        r.getX(), r.getY(), r.getX() + r.getW(), r.getY() + r.getL())) {
                    return "求解结果余料越界、重叠或标识重复";
                }
            }
        }

        if (!Double.isFinite(output.getSuggestedFeedLength()) || output.getSuggestedFeedLength() < 0
                || output.getSuggestedFeedLength() > input.height() + EPS) {
            return "求解结果的进给长度无效";
        }

        double halfKerf = Math.max(0.0, input.process().kerf()) * 0.5;
        for (var c : output.getCuts()) {
            boolean horizontal = "横切".equals(c.getType());
            if (!horizontal && !"纵切".equals(c.getType())) return "求解结果包含未知刀路类型";
            double x1 = c.getStartX() == null ? (horizontal ? c.getStart() : c.getPos()) : c.getStartX();
            double y1 = c.getStartY() == null ? (horizontal ? c.getPos() : c.getStart()) : c.getStartY();
            double x2 = c.getEndX() == null ? (horizontal ? c.getEnd() : c.getPos()) : c.getEndX();
            double y2 = c.getEndY() == null ? (horizontal ? c.getPos() : c.getEnd()) : c.getEndY();
            if (!Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(x2) || !Double.isFinite(y2)
                    || x1 < -EPS || y1 < -EPS || x1 > input.width() + EPS || y1 > input.height() + EPS
                    || x2 < -EPS || y2 < -EPS || x2 > input.width() + EPS || y2 > input.height() + EPS
                    || (horizontal ? Math.abs(y1 - y2) > EPS : Math.abs(x1 - x2) > EPS)) {
                return "求解结果刀路越界或方向无效";
            }
            for (var p : pieces) {
                if (horizontal) {
                    double y = (y1 + y2) * 0.5;
                    double minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
                    if ((y + halfKerf > p.getY() + EPS) && (y - halfKerf < p.getY() + p.getL() - EPS)
                            && (maxX > p.getX() + EPS) && (minX < p.getX() + p.getW() - EPS)) {
                        return "求解结果直刀刀路劈穿裁片内部";
                    }
                } else {
                    double x = (x1 + x2) * 0.5;
                    double minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
                    if ((x + halfKerf > p.getX() + EPS) && (x - halfKerf < p.getX() + p.getW() - EPS)
                            && (maxY > p.getY() + EPS) && (minY < p.getY() + p.getL() - EPS)) {
                        return "求解结果直刀刀路劈穿裁片内部";
                    }
                }
            }
        }
        return null;
    }

    private static boolean rectOverlap(double ax0, double ay0, double ax1, double ay1,
                                       double bx0, double by0, double bx1, double by1) {
        return ax1 > bx0 + EPS && bx1 > ax0 + EPS && ay1 > by0 + EPS && by1 > ay0 + EPS;
    }

    private static boolean violatesSpacing(double ax0, double ay0, double ax1, double ay1,
                                           double bx0, double by0, double bx1, double by1, double minSep) {
        return ax1 + minSep > bx0 + EPS && bx1 + minSep > ax0 + EPS
                && ay1 + minSep > by0 + EPS && by1 + minSep > ay0 + EPS;
    }

    private static void assertMatchesOracle(NestingProblem problem, EngineResult result, String context) {
        String actual = RectangularResultValidator.validate(problem, result);
        String oracle = bruteForceValidate(problem, result);
        assertEquals(oracle, actual, () -> context + " -> BVH与O(N^2)预言机结论不一致: oracle=" + oracle + ", actual=" + actual);
    }

    @Test
    void dense600PiecesTouchingEdgeToleranceRotatedAndMultiExclusionsMatchOracle() {
        // 25 cols * 24 rows = 600 dense pieces + 12 exclusions (>8 triggers sharedHardExclBvh) + 12 remnants
        int cols = 25, rows = 24;
        double gap = 2.0;
        double pitchX = 30.0 + gap;
        double pitchY = 20.0 + gap;
        double sheetW = cols * pitchX + 100.0;
        double sheetH = rows * pitchY + 200.0;

        List<NestingProblem.Exclusion> exclusions = new ArrayList<>();
        for (int e = 0; e < 12; e++) {
            exclusions.add(new NestingProblem.Exclusion(
                    e + 1, 10.0 + e * 60.0, rows * pitchY + 50.0,
                    NestingProblem.Shape.rectangle(20.0, 20.0), 5.0));
        }

        List<NestingProblem.Part> parts = List.of(
                new NestingProblem.Part(1, "A", NestingProblem.Shape.rectangle(30.0, 20.0), 400, true),
                new NestingProblem.Part(2, "B", NestingProblem.Shape.rectangle(20.0, 30.0), 300, true)
        );
        NestingProblem problem = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M-600", NestingProblem.Shape.rectangle(sheetW, sheetH), exclusions, false),
                parts,
                new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0.0, 0.0, 0.0, 0.0, "MAXIMIZE_PIECE_AREA", gap),
                "javaguillotine", 5
        );

        // 1. 合法 600 件紧密排列（含旋转件 + 12 个余料 + 安全直刀线）
        List<PlacedPiece> validPieces = new ArrayList<>(cols * rows);
        int id = 1;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                boolean usePartB = (r + c) % 2 == 1;
                // Part B 原尺寸 20x30 旋转 90 度后变为 30x20，严格匹配网格槽位
                validPieces.add(new PlacedPiece(
                        id++, usePartB ? "B" : "A",
                        c * pitchX, r * pitchY, 30.0, 20.0, usePartB, usePartB ? 2 : 1));
            }
        }
        List<RemnantPiece> validRemnants = new ArrayList<>();
        for (int r = 0; r < 12; r++) {
            validRemnants.add(new RemnantPiece("REM-" + r, "AVAILABLE",
                    cols * pitchX + 10.0, r * 25.0, 40.0, 20.0, 800.0, false));
        }
        List<CutStep> validCuts = List.of(
                new CutStep(1, "横切", rows * pitchY - gap * 0.5, 0.0, cols * pitchX, "row-sep"),
                new CutStep(2, "纵切", cols * pitchX - gap * 0.5, 0.0, rows * pitchY, "col-sep")
        );
        EngineResult valid = new EngineResult();
        valid.setSuccess(true);
        valid.setPieces(validPieces);
        valid.setRemnants(validRemnants);
        valid.setCuts(validCuts);
        valid.setSuggestedFeedLength(rows * pitchY);
        assertNull(bruteForceValidate(problem, valid));
        assertMatchesOracle(problem, valid, "600件合法网格");

        // 2. 边界容差探针：间距刚好缩减 EPS * 0.5（应在容差内通过），缩减 EPS * 2.5（必须违规）
        List<PlacedPiece> withinEpsPieces = new ArrayList<>(validPieces);
        PlacedPiece target = withinEpsPieces.get(599);
        withinEpsPieces.set(599, new PlacedPiece(
                target.getId(), target.getName(),
                target.getX() - EPS * 0.5, target.getY(), target.getW(), target.getL(),
                target.isRotated(), target.getDemandId()));
        valid.setPieces(withinEpsPieces);
        assertMatchesOracle(problem, valid, "间距容差EPS*0.5");

        List<PlacedPiece> violateEpsPieces = new ArrayList<>(validPieces);
        violateEpsPieces.set(599, new PlacedPiece(
                target.getId(), target.getName(),
                target.getX() - EPS * 2.5, target.getY(), target.getW(), target.getL(),
                target.isRotated(), target.getDemandId()));
        valid.setPieces(violateEpsPieces);
        assertNotNull(bruteForceValidate(problem, valid));
        assertMatchesOracle(problem, valid, "间距违规EPS*2.5");

        // 3. 零间距紧贴（gap=0, kerf=0）600件，以及尾件微小边界重叠（EPS*2）
        NestingProblem zeroGapProblem = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M-TOUCH", NestingProblem.Shape.rectangle(cols * 30.0, rows * 20.0), List.of(), false),
                parts,
                new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0.0, 0.0, 0.0, 0.0, "MAXIMIZE_PIECE_AREA"),
                "javaguillotine", 5
        );
        List<PlacedPiece> touching = new ArrayList<>(600);
        id = 1;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                touching.add(new PlacedPiece(id++, "A", c * 30.0, r * 20.0, 30.0, 20.0, false, 1));
            }
        }
        // 只保留 400 个避免超出需求量
        List<PlacedPiece> touching400 = new ArrayList<>(touching.subList(0, 400));
        EngineResult touchRes = new EngineResult();
        touchRes.setSuccess(true);
        touchRes.setPieces(touching400);
        touchRes.setSuggestedFeedLength(rows * 20.0);
        assertNull(bruteForceValidate(zeroGapProblem, touchRes));
        assertMatchesOracle(zeroGapProblem, touchRes, "零间距紧贴400件");

        // 注入第 400 件与第 0 件重复坐标重叠
        touching400.set(399, new PlacedPiece(400, "A", 0.0, 0.0, 30.0, 20.0, false, 1));
        assertNotNull(bruteForceValidate(zeroGapProblem, touchRes));
        assertMatchesOracle(zeroGapProblem, touchRes, "重复坐标重叠");

        // 4. 刀路劈穿第 300 件裁片内部
        valid.setPieces(validPieces);
        valid.setCuts(List.of(new CutStep(1, "横切", 10.0, 0.0, cols * pitchX, "pierce")));
        assertNotNull(bruteForceValidate(problem, valid));
        assertMatchesOracle(problem, valid, "刀路劈穿裁片");
    }

    @Test
    void aabbBvhNegativeZeroWidthAndAllIdenticalCoordinatesMatchBruteForce() {
        int n = 550;
        double[] minX = new double[n];
        double[] minY = new double[n];
        double[] maxX = new double[n];
        double[] maxY = new double[n];
        Random rng = new Random(20261206L);

        // 混合负坐标、零宽线段、零高线段与常规盒子
        for (int i = 0; i < n; i++) {
            double x0 = -500.0 + rng.nextInt(1000);
            double y0 = -400.0 + rng.nextInt(800);
            double w = (i % 7 == 0) ? 0.0 : (1.0 + rng.nextInt(40));
            double h = (i % 11 == 0) ? 0.0 : (1.0 + rng.nextInt(40));
            minX[i] = x0;
            minY[i] = y0;
            maxX[i] = x0 + w;
            maxY[i] = y0 + h;
        }
        AabbBvh bvh = AabbBvh.build(minX, minY, maxX, maxY, n);
        assertEquals(n, bvh.size());

        for (int q = 0; q < 80; q++) {
            double qx0 = -550.0 + rng.nextInt(1100);
            double qy0 = -450.0 + rng.nextInt(900);
            double qx1 = qx0 + (q % 5 == 0 ? 0.0 : rng.nextInt(120));
            double qy1 = qy0 + (q % 6 == 0 ? 0.0 : rng.nextInt(120));
            double margin = (q % 3) * 3.5;

            BitSet expected = new BitSet(n);
            for (int i = 0; i < n; i++) {
                if (qx1 >= minX[i] - margin && qx0 <= maxX[i] + margin
                        && qy1 >= minY[i] - margin && qy0 <= maxY[i] + margin) {
                    expected.set(i);
                }
            }
            BitSet actual = new BitSet(n);
            bvh.queryExpanded(qx0, qy0, qx1, qy1, margin, actual::set);
            assertEquals(expected, actual, "AabbBvh queryExpanded 与暴力不匹配 q=" + q);

            boolean anyActual = bvh.queryAnyExpanded(qx0, qy0, qx1, qy1, margin, idx -> idx % 13 == 0);
            boolean anyExpected = false;
            for (int i = expected.nextSetBit(0); i >= 0; i = expected.nextSetBit(i + 1)) {
                if (i % 13 == 0) {
                    anyExpected = true;
                    break;
                }
            }
            assertEquals(anyExpected, anyActual, "AabbBvh queryAnyExpanded 早停不匹配 q=" + q);
        }

        // 500 个完全重合零宽坐标盒子：验证中位数划分不退化/不死循环
        double[] dupX0 = new double[500];
        double[] dupY0 = new double[500];
        double[] dupX1 = new double[500];
        double[] dupY1 = new double[500];
        for (int i = 0; i < 500; i++) {
            dupX0[i] = -12.5;
            dupY0[i] = -7.25;
            dupX1[i] = -12.5;
            dupY1[i] = -7.25;
        }
        AabbBvh dupBvh = AabbBvh.build(dupX0, dupY0, dupX1, dupY1, 500);
        BitSet hits = new BitSet(500);
        dupBvh.query(-12.5, -7.25, -12.5, -7.25, hits::set);
        assertEquals(500, hits.cardinality());

        // RectangularResultValidator 对负坐标容差(-EPS*0.5 vs -EPS*2)及零宽裁片校验与预言机一致
        NestingProblem tinyProb = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M-NEG", NestingProblem.Shape.rectangle(100, 100), List.of(), false),
                List.of(
                        new NestingProblem.Part(1, "P1", NestingProblem.Shape.rectangle(10, 10), 2, false),
                        new NestingProblem.Part(2, "P0", NestingProblem.Shape.rectangle(0.0, 10.0), 1, false)
                ),
                new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 0, 0, 0, "MAXIMIZE_PIECE_AREA"),
                "javaguillotine", 5
        );
        EngineResult negTolOk = new EngineResult();
        negTolOk.setPieces(List.of(new PlacedPiece(1, "P1", -EPS * 0.5, -EPS * 0.5, 10, 10, false, 1)));
        assertMatchesOracle(tinyProb, negTolOk, "负坐标容差-EPS*0.5");

        EngineResult negOut = new EngineResult();
        negOut.setPieces(List.of(new PlacedPiece(1, "P1", -EPS * 2.0, 0, 10, 10, false, 1)));
        assertMatchesOracle(tinyProb, negOut, "负坐标越界-EPS*2");

        EngineResult zeroWidth = new EngineResult();
        zeroWidth.setPieces(List.of(new PlacedPiece(1, "P0", 0, 0, 0.0, 10.0, false, 2)));
        assertMatchesOracle(tinyProb, zeroWidth, "零宽裁片");
    }

    @Test
    void randomized550PieceFuzzingMatchesBruteForceOracle() {
        Random rng = new Random(424242L);
        for (int trial = 0; trial < 30; trial++) {
            double gap = (trial % 3 == 0) ? 0.0 : 1.5;
            double kerf = (trial % 4 == 0) ? 2.0 : 0.0;
            double sheetW = 2000.0;
            double sheetH = 2000.0;
            List<NestingProblem.Exclusion> exclusions = new ArrayList<>();
            for (int e = 0; e < 10; e++) {
                exclusions.add(new NestingProblem.Exclusion(e + 1, 1800.0, 50.0 + e * 120.0,
                        NestingProblem.Shape.rectangle(30, 30), 2.0));
            }
            NestingProblem problem = new NestingProblem(
                    "1", "mm",
                    new NestingProblem.Material("M-FUZZ-" + trial, NestingProblem.Shape.rectangle(sheetW, sheetH), exclusions, false),
                    List.of(new NestingProblem.Part(1, "F", NestingProblem.Shape.rectangle(40, 30), 600, true)),
                    new NestingProblem.Process("GUILLOTINE", "SHEET", "left-top", "horizontal", kerf, gap, 0, 0, "MAXIMIZE_PIECE_AREA"),
                    "javaguillotine", 5
            );
            int count = 520 + rng.nextInt(50);
            List<PlacedPiece> pieces = new ArrayList<>(count);
            double stepX = 40.0 + Math.max(gap, kerf);
            double stepY = 30.0 + Math.max(gap, kerf);
            int cols = 30;
            for (int i = 0; i < count; i++) {
                int r = i / cols;
                int c = i % cols;
                double x = c * stepX;
                double y = r * stepY;
                pieces.add(new PlacedPiece(i + 1, "F", x, y, 40.0, 30.0, false, 1));
            }
            // 随机注入重叠、间距违规、禁入区侵入或越界
            int fault = trial % 5;
            if (fault == 1) {
                int idx = rng.nextInt(count - 1) + 1;
                var prev = pieces.get(idx - 1);
                pieces.set(idx, new PlacedPiece(idx + 1, "F", prev.getX() + 1.0, prev.getY(), 40.0, 30.0, false, 1));
            } else if (fault == 2 && Math.max(gap, kerf) > EPS) {
                int idx = 1;
                var p0 = pieces.get(0);
                pieces.set(idx, new PlacedPiece(2, "F", p0.getX() + 40.0 + Math.max(gap, kerf) * 0.5, p0.getY(), 40.0, 30.0, false, 1));
            } else if (fault == 3) {
                pieces.set(count - 1, new PlacedPiece(count, "F", 1805.0, 55.0, 40.0, 30.0, false, 1));
            } else if (fault == 4) {
                pieces.set(count - 1, new PlacedPiece(count, "F", sheetW - 10.0, 0.0, 40.0, 30.0, false, 1));
            }

            EngineResult res = new EngineResult();
            res.setSuccess(true);
            res.setPieces(pieces);
            res.setSuggestedFeedLength(1500.0);
            assertMatchesOracle(problem, res, "随机压测 trial=" + trial + " fault=" + fault);
        }
    }
}
