package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPackRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem.BinInput;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Material;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.PartRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Point;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Process;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import com.example.cutdemotwo.contracts.nesting.NestingResult.Placement;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 契约包原语（四边修边、顺纹锁角、封边留量、成套齐套、microJointMinEdgeMm）在纯 Java 降级引擎、
 * 独立几何校验器及协议编解码层的端到端闭环测试。
 */
class ConstraintPackFallbackEngineTests {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Shape lShape(double w, double h, double cw, double ch) {
        return new Shape("POLYGON", w, h, List.of(
                new Point(0, 0),
                new Point(w, 0),
                new Point(w, ch),
                new Point(cw, ch),
                new Point(cw, h),
                new Point(0, h)
        ));
    }

    @Test
    void javaGuillotineEnforcesFourSideTrimGrainLockEdgeBandingAndKitInterleaving() {
        JavaGuillotineSolverEngine engine = new JavaGuillotineSolverEngine();
        ConstraintPack pack = new ConstraintPack(
                "board-strict", "严格板材",
                20.0, 25.0, 15.0, 30.0,
                1.0, 1000L, true,
                0.0, 0.0, true, 2.0, 0.0
        );
        Material mat = new Material("board-mat", Shape.rectangle(1000, 800), List.of(), false);
        // 门板允许旋转，但受 enforceWoodGrain=true 锁为 0°；侧板显式 grainLocked=false 覆盖允许旋转
        Part door = new Part(1, "顺纹门板", Shape.rectangle(300, 200), 2, true, null,
                new PartRule("MAIN", null, null, null, null, null, null, "KIT-CAB", 1, null, null));
        Part side = new Part(2, "覆盖旋转侧板", Shape.rectangle(220, 120), 2, true, null,
                new PartRule("MAIN", null, null, null, null, null, null, "KIT-CAB", 1, false, 3.0));
        Process proc = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal",
                0.0, 100.0, 100.0, 0.0, "MAXIMIZE_PIECE_AREA", 0.0, 3);
        NestingProblem prob = new NestingProblem("1", "mm", mat, List.of(door, side), proc, "javaguillotine", 4, pack);

        EngineResult res = engine.solve(prob);
        assertTrue(res.isSuccess(), res.getMessage());
        assertEquals(4, res.getPieces().size());
        assertNull(RectangularResultValidator.validate(prob, res), "纯 Java 直刀契约包结果必须通过独立终检");

        for (PlacedPiece p : res.getPieces()) {
            assertTrue(p.getX() >= 20.0 - 1e-6 && p.getX() + p.getW() <= 975.0 + 1e-6);
            assertTrue(p.getY() >= 15.0 - 1e-6 && p.getY() + p.getL() <= 770.0 + 1e-6);
            if (p.getDemandId() == 1) {
                assertFalse(p.isRotated(), "受全局顺纹锁定的门板不得旋转");
                assertEquals(300.0, p.getW(), 1e-6);
                assertEquals(200.0, p.getL(), 1e-6);
            }
        }

        // 验证紧缩版长场景下成套交错排序保住完整齐套：仅够装 1 套（1门+1侧）时优先装齐套 0 轮
        Material tightMat = new Material("board-tight", Shape.rectangle(360, 420), List.of(), false);
        NestingProblem tightProb = new NestingProblem("1", "mm", tightMat, List.of(door, side), proc, "javaguillotine", 3, pack);
        EngineResult tightRes = engine.solve(tightProb);
        assertTrue(tightRes.isSuccess());
        assertNull(RectangularResultValidator.validate(tightProb, tightRes));
        long doorCount = tightRes.getPieces().stream().filter(p -> p.getDemandId() == 1).count();
        long sideCount = tightRes.getPieces().stream().filter(p -> p.getDemandId() == 2).count();
        assertTrue(doorCount >= 1 && sideCount >= 1, "紧缩板材下应至少排入 1 套完整齐套（实际 door=" + doorCount + ", side=" + sideCount + "）");
    }

    @Test
    void javaGuillotineMirrorsYBoundsWithTrimStartAndRightBottomOrigin() {
        JavaGuillotineSolverEngine engine = new JavaGuillotineSolverEngine();
        ConstraintPack pack = new ConstraintPack(
                "board-rb", "镜像板材",
                15.0, 25.0, 12.0, 18.0,
                1.0, 1000L, false,
                0.0, 0.0, true, 1.5, 0.0
        );
        Material mat = new Material("board-rb", Shape.rectangle(800, 620), List.of(), false);
        Part p1 = new Part(1, "门板", Shape.rectangle(350, 220), 2, true);
        Process proc = new Process("GUILLOTINE", "SHEET", "right-bottom", "horizontal",
                20.0, 100.0, 100.0, 0.0, "MAXIMIZE_PIECE_AREA");
        NestingProblem prob = new NestingProblem("1", "mm", mat, List.of(p1), proc, "javaguillotine", 3, pack);

        EngineResult res = engine.solve(prob);
        assertTrue(res.isSuccess(), res.getMessage());
        assertEquals(2, res.getPieces().size());
        assertNull(RectangularResultValidator.validate(prob, res));
        for (PlacedPiece p : res.getPieces()) {
            assertTrue(p.getX() - 1.5 >= 15.0 - 1e-6 && p.getX() + p.getW() + 1.5 <= 775.0 + 1e-6);
            assertTrue(p.getY() - 1.5 >= 12.0 - 1e-6 && p.getY() + p.getL() + 1.5 <= 600.0 + 1e-6);
        }
    }

    @Test
    void rectangularValidatorRejectsTrimEdgeBandingGrainAndBrokenKitViolations() {
        ConstraintPack pack = ConstraintPack.board(); // trim=10, kitBinding=true, grain=true, edge=1.0
        Material mat = new Material("m", Shape.rectangle(1000, 800), List.of(), false);
        Part p1 = new Part(1, "门板", Shape.rectangle(300, 200), 2, true, null,
                new PartRule("MAIN", null, null, null, null, null, null, "KIT-1", 1, null, null));
        Part p2 = new Part(2, "抽屉面", Shape.rectangle(200, 100), 2, true, null,
                new PartRule("MAIN", null, null, null, null, null, null, "KIT-1", 2, null, null));
        Process proc = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0.0, 100.0, 100.0, 0.0, "MAXIMIZE_PIECE_AREA");
        NestingProblem prob = new NestingProblem("1", "mm", mat, List.of(p1, p2), proc, "javaguillotine", 3, pack);

        // 1. 四边修边越界（y=5 < trimTop=10）
        EngineResult badTrim = new EngineResult();
        badTrim.setSuccess(true);
        badTrim.setPieces(List.of(
                new PlacedPiece(1, "门板", 20, 5, 300, 200, false, 1),
                new PlacedPiece(2, "抽屉面", 400, 20, 200, 100, false, 2),
                new PlacedPiece(3, "抽屉面", 650, 20, 200, 100, false, 2)
        ));
        badTrim.setSuggestedFeedLength(210);
        String trimErr = RectangularResultValidator.validate(prob, badTrim);
        assertNotNull(trimErr);
        assertTrue(trimErr.contains("修边"), trimErr);

        // 2. 顺纹锁角违规（rotated=true）
        EngineResult badGrain = new EngineResult();
        badGrain.setSuccess(true);
        badGrain.setPieces(List.of(
                new PlacedPiece(1, "门板", 20, 20, 200, 300, true, 1),
                new PlacedPiece(2, "抽屉面", 400, 20, 200, 100, false, 2),
                new PlacedPiece(3, "抽屉面", 650, 20, 200, 100, false, 2)
        ));
        badGrain.setSuggestedFeedLength(320);
        String grainErr = RectangularResultValidator.validate(prob, badGrain);
        assertNotNull(grainErr);
        assertTrue(grainErr.contains("顺纹"), grainErr);

        // 3. 封边毛坯外包盒重叠（净矩形贴靠 x=320，未预留 2*1.0mm 封边）
        EngineResult badEdgeOverlap = new EngineResult();
        badEdgeOverlap.setSuccess(true);
        badEdgeOverlap.setPieces(List.of(
                new PlacedPiece(1, "门板", 20, 20, 300, 200, false, 1),
                new PlacedPiece(2, "抽屉面", 320, 20, 200, 100, false, 2),
                new PlacedPiece(3, "抽屉面", 600, 20, 200, 100, false, 2)
        ));
        badEdgeOverlap.setSuggestedFeedLength(220);
        String edgeErr = RectangularResultValidator.validate(prob, badEdgeOverlap);
        assertNotNull(edgeErr);
        assertTrue(edgeErr.contains("封边"), edgeErr);

        // 4. 断套违规（门板 1 件已排入，抽屉面 kitRatio=2 但仅排入 1 件 -> 0 套完整齐套）
        EngineResult badKit = new EngineResult();
        badKit.setSuccess(true);
        badKit.setPieces(List.of(
                new PlacedPiece(1, "门板", 20, 20, 300, 200, false, 1),
                new PlacedPiece(2, "抽屉面", 400, 20, 200, 100, false, 2)
        ));
        badKit.setSuggestedFeedLength(220);
        String kitErr = RectangularResultValidator.validate(prob, badKit);
        assertNotNull(kitErr);
        assertTrue(kitErr.contains("齐套") || kitErr.contains("断套"), kitErr);
    }

    @Test
    void deepnestEnforcesFourSideTrimAndGrainLockAndPolygonValidatorCatchesViolations() {
        DeepnestSolverEngine deepnest = new DeepnestSolverEngine();
        ConstraintPack pack = new ConstraintPack(
                "contour-pack", "异形四边修边与锁角",
                20.0, 25.0, 15.0, 30.0,
                0.0, 800L, true,
                0.0, 0.0, true, 0.0, 12.0
        );
        Material mat = new Material("steel", Shape.rectangle(900, 700), List.of(), false);
        Part lockedPart = new Part(1, "顺纹L件", lShape(240, 180, 110, 90), 2, true, true,
                new PartRule("MAIN", null, null, null, null, null, null, "KIT-P", 1, true, null));
        Part freePart = new Part(2, "覆盖不锁件", Shape.rectangle(160, 120), 2, true, true,
                new PartRule("MAIN", null, null, null, null, null, null, "KIT-P", 1, false, null));
        Process proc = new Process("CONTOUR", "SHEET", "left-top", "none",
                0.0, 0.0, 0.0, 0.0, "MAXIMIZE_PIECE_AREA", 3.0);
        NestingProblem prob = new NestingProblem("1", "mm", mat, List.of(lockedPart, freePart), proc, "deepnest", 4, pack);

        EngineResult res = deepnest.solve(prob);
        assertTrue(res.isSuccess(), res.getMessage());
        assertEquals(4, res.getPlacements().size());
        assertNull(PolygonResultValidator.validate(prob, res), "Deepnest 结果必须严格通过四边修边、顺纹与齐套校验");

        for (Placement p : res.getPlacements()) {
            assertTrue(p.x() >= 20.0 - 1e-6 && p.x() + p.shape().width() <= 875.0 + 1e-6);
            assertTrue(p.y() >= 15.0 - 1e-6 && p.y() + p.shape().height() <= 670.0 + 1e-6);
            if (p.demandId() == 1) {
                assertEquals(0, p.rotationDegrees(), "顺纹锁角异形件必须保持 0°");
            }
        }

        // PolygonResultValidator 拦截 Y 越出下修边 + 顺纹违规 + 断套
        EngineResult badBottom = new EngineResult();
        badBottom.setSuccess(true);
        badBottom.setPlacements(List.of(
                new Placement(1, 1, "顺纹L件", 25, 500, lockedPart.shape(), 0),
                new Placement(2, 2, "覆盖不锁件", 400, 100, freePart.shape(), 0)
        ));
        String yErr = PolygonResultValidator.validate(prob, badBottom);
        assertNotNull(yErr);
        assertTrue(yErr.contains("修边"), yErr);

        EngineResult badKit = new EngineResult();
        badKit.setSuccess(true);
        badKit.setPlacements(List.of(
                new Placement(1, 1, "顺纹L件", 25, 25, lockedPart.shape(), 0)
        ));
        String kitErr = PolygonResultValidator.validate(prob, badKit);
        assertNotNull(kitErr);
        assertTrue(kitErr.contains("齐套") || kitErr.contains("断套"), kitErr);
    }

    @Test
    void protocolAndPipelineWireMicroJointGrainLockAndFallbackRouting() throws Exception {
        ConstraintPack microSheetPack = new ConstraintPack(
                "sheet-micro", "钣金微连接",
                12.0, 18.0, 10.0, 14.0,
                2.5, 1500L, false,
                3.0, 40.0, true, 0.0, 32.5
        );
        Material mat = new Material("steel-1", Shape.rectangle(1000, 800), List.of(), false);
        Part p1 = new Part(1, "支架", lShape(200, 140, 90, 70), 2, true);
        Process contour = new Process("CONTOUR", "SHEET", "left-top", "none",
                0.0, 0.0, 0.0, 0.0, "MAXIMIZE_PIECE_AREA", 2.0);
        NestingProblem prob = new NestingProblem("1", "mm", mat, List.of(p1), contour, "packingsolver-irregular", 3, microSheetPack);

        // 1. 单板与多板异形协议 JSON 透传 microJointMinEdgeMm 与顺纹 0° 锁定
        JsonNode singleJson = JSON.readTree(CutKernelIrregularEngine.buildProtocolJson(prob, prob.parts(), "KNAPSACK", 2));
        assertEquals(32.5, singleJson.get("microJointMinEdgeMm").asDouble(), 1e-6);
        assertEquals(12.0, singleJson.get("itemTypes").get(0).get("minX").asDouble(), 1e-6);
        assertEquals(982.0, singleJson.get("itemTypes").get(0).get("maxX").asDouble(), 1e-6);
        assertEquals(1, singleJson.get("itemTypes").get(0).get("orientations").size());
        assertEquals(0, singleJson.get("itemTypes").get(0).get("orientations").get(0).get("angleDeg").asInt());

        MultiBinProblem mb = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_REMNANT_FIRST,
                List.of(new BinInput("B1", 1000, 800, 1, 50.0, false, 1, false, List.of(), null)),
                List.of(p1), contour, "cutkernel-irregular", 3, microSheetPack
        );
        JsonNode mbJson = JSON.readTree(CutKernelIrregularMultiBinCodec.buildProtocolJson(mb, mb.bins(), mb.parts(), 2));
        assertEquals(32.5, mbJson.get("microJointMinEdgeMm").asDouble(), 1e-6);

        // 2. ConstraintPipeline Y 轴裁剪校验
        ConstraintPipeline pipeline = IndustryConstraintPackRegistry.forProblem(prob);
        assertFalse(pipeline.isNoop());
        double[] yBounds = pipeline.clipYBounds(prob, p1, 0.0, 800.0);
        assertEquals(10.0, yBounds[0], 1e-6);
        assertEquals(786.0, yBounds[1], 1e-6);
        assertTrue(ConstraintPackRule.isGrainLocked(microSheetPack, p1));

        // 3. SolverFactory 在仅存在约束包（无窗帘字段）时也跳过 packingsolver-irregular 并路由至 deepnest
        ICutSolverEngine fakeNativeIrreg = new ICutSolverEngine() {
            @Override public String getEngineType() { return "packingsolver-irregular"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("packingsolver-irregular", "1", List.of("RECTANGLE", "POLYGON"),
                        List.of("CONTOUR"), List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                throw new AssertionError("携带契约包时不应调用 packingsolver-irregular");
            }
        };
        SolverFactory factory = new SolverFactory(List.of(fakeNativeIrreg, new DeepnestSolverEngine()));
        NestingResult solved = factory.solve(prob, true);
        assertEquals("FEASIBLE", solved.status(), solved.message());
        assertEquals("deepnest", solved.engine());
        assertNotNull(solved.fallbackReason());
        assertEquals(2, solved.placements().size());
    }
}
