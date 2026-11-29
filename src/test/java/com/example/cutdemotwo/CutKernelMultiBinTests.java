package com.example.cutdemotwo;

import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.nesting.CutKernelDaemonPool;
import com.example.cutdemotwo.algorithm.nesting.CutKernelGuillotineEngine;
import com.example.cutdemotwo.algorithm.nesting.CutKernelIrregularEngine;
import com.example.cutdemotwo.algorithm.nesting.JavaGuillotineSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem.BinInput;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Exclusion;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.FabricRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Material;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.PartRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Point;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Process;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 2 多板联合求解、板材深度原语（顺纹锁定/封边留量）及激光深度原语端到端桥接测试。
 */
class CutKernelMultiBinTests {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static CutKernelGuillotineEngine guillotineWithStubPool(CutKernelDaemonPool pool) {
        return new CutKernelGuillotineEngine(
                new ToolpathOptimizerService(), new CutBoundaryCompletionService(), pool) {
            @Override
            public boolean isAvailable() {
                return true;
            }
        };
    }

    private static CutKernelIrregularEngine irregularWithStubPool(CutKernelDaemonPool pool) {
        return new CutKernelIrregularEngine(pool) {
            @Override
            public boolean isAvailable() {
                return true;
            }
        };
    }

    @Test
    void solverFactoryDelegatesMultiBinValidatesBoundsAndGuardsEngineSelection() throws Exception {
        AtomicReference<String> capturedJson = new AtomicReference<>();
        CutKernelDaemonPool stubPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                capturedJson.set(request.requestJson());
                return """
                        {
                          "schemaVersion": "1",
                          "status": "FEASIBLE",
                          "elapsedMs": 35,
                          "totalPlaced": 3,
                          "totalRequested": 3,
                          "binsUsed": 2,
                          "totalCost": 180.0,
                          "totalAreaMm2": 1840000.0,
                          "overallUtilizationPct": 78.26,
                          "message": "multi-bin ok",
                          "allocations": [
                            {
                              "binId": "REM-1",
                              "copyIndex": 1,
                              "width": 10000,
                              "height": 8000,
                              "usedHeight": 4200,
                              "unitCost": 40.0,
                              "isRemnant": true,
                              "utilizationPct": 60.0,
                              "pieces": [
                                {"typeId": 0, "x": 100, "y": 100, "w": 6000, "h": 4000, "rotated": false}
                              ],
                              "cuts": [
                                {"horizontal": true, "pos": 4100, "start": 0, "end": 10000, "stage": 1}
                              ],
                              "remnants": [
                                {"x": 0, "y": 4200, "w": 10000, "h": 3800}
                              ]
                            },
                            {
                              "binId": "BOARD-STD",
                              "copyIndex": 1,
                              "width": 12200,
                              "height": 24400,
                              "usedHeight": 8200,
                              "unitCost": 140.0,
                              "isRemnant": false,
                              "utilizationPct": 45.5,
                              "pieces": [
                                {"typeId": 0, "x": 100, "y": 100, "w": 6000, "h": 4000, "rotated": false},
                                {"typeId": 1, "x": 100, "y": 4150, "w": 5000, "h": 3000, "rotated": false}
                              ],
                              "cuts": [],
                              "remnants": []
                            }
                          ]
                        }
                        """;
            }
        };

        CutKernelGuillotineEngine engine = guillotineWithStubPool(stubPool);
        SolverFactory factory = new SolverFactory(List.of(engine, new JavaGuillotineSolverEngine()));

        List<BinInput> bins = List.of(
                new BinInput("REM-1", 1000, 800, 1, 40.0, true, 10, false,
                        List.of(new Exclusion(1, 800, 600, Shape.rectangle(100, 100), 10.0)),
                        new FabricRule(5.0, 5.0, false, null, null)),
                new BinInput("BOARD-STD", 1220, 2440, 2, 140.0, false, 1, false, List.of(), null)
        );
        List<Part> parts = List.of(
                new Part(101, "门板", Shape.rectangle(600, 400), 2, true),
                new Part(102, "侧板", Shape.rectangle(500, 300), 1, false)
        );
        Process proc = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 200, 200, 3.0, "MAXIMIZE_PIECE_AREA", 4.0, 3);
        MultiBinProblem mbProblem = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_MIN_COST, bins, parts, proc, "auto", 4, ConstraintPack.board());

        // 注意：ConstraintPack.board() 含 1.0mm 封边留量，送入多板协议应扩大 +2.0mm（20 units）
        // 下面测试先验证无封边留量（自定义 pack，edge=0）与零重叠多板映射
        ConstraintPack zeroEdgeBoard = new ConstraintPack(
                "board-no-edge", "无封边板材", 10, 10, 10, 10, 1.0, 1200L, true, 0, 0, true, 0.0);
        MultiBinProblem noEdgeProblem = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_MIN_COST, bins, parts, proc, "auto", 4, zeroEdgeBoard);

        Optional<MultiBinResult> resOpt = factory.solveMultiBin(noEdgeProblem);
        assertTrue(resOpt.isPresent());
        MultiBinResult res = resOpt.get();
        assertTrue(res.feasible(), res.message());
        assertEquals("FEASIBLE", res.status());
        assertEquals(2, res.binsUsed());
        assertEquals(3, res.totalPlaced());
        assertEquals(3, res.totalRequested());
        assertEquals(180.0, res.totalCost(), 1e-6);
        assertEquals(78.26, res.overallUtilizationPct(), 1e-6);

        // 验证发往 C++ 的多板协议 JSON
        JsonNode sent = JSON.readTree(capturedJson.get());
        assertTrue(sent.get("multiBin").asBoolean());
        assertEquals("MIN_COST", sent.get("strategy").asText());
        assertEquals(30L, sent.get("kerf").asLong());
        assertEquals(40L, sent.get("pieceGap").asLong());
        assertEquals(100L, sent.get("bins").get(0).get("trimLeft").asLong());
        assertEquals(1, sent.get("bins").get(0).get("defects").size());
        assertFalse(sent.get("itemTypes").get(0).get("allowRotation").asBoolean(),
                "board 契约 enforceWoodGrain=true 时应锁定顺纹禁止旋转");

        // 验证多板结果中的 Placements、CutStep 与 RemnantPiece（面积单位 mm²）
        MultiBinResult.BinAllocation firstAlloc = res.allocations().get(0);
        assertEquals("REM-1", firstAlloc.binId());
        assertEquals(1, firstAlloc.placements().size());
        assertEquals(101, firstAlloc.placements().get(0).demandId());
        assertEquals(1, firstAlloc.cuts().size());
        assertEquals("横切", firstAlloc.cuts().get(0).type());
        assertEquals(410.0, firstAlloc.cuts().get(0).pos(), 1e-6);
        assertEquals(1, firstAlloc.remnants().size());
        assertEquals(1000.0 * 380.0, firstAlloc.remnants().get(0).area(), 1e-3);

        // 非兼容请求或非自研引擎应返回 Optional.empty()
        MultiBinProblem javaEngineReq = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_REMNANT_FIRST, bins, parts, proc, "javaguillotine", 4);
        assertEquals(Optional.empty(), factory.solveMultiBin(javaEngineReq));

        // 若多板结果越界或重叠，SolverFactory 校验必须拦截为 INVALID_RESULT
        CutKernelDaemonPool badPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                return """
                        {
                          "schemaVersion": "1",
                          "status": "FEASIBLE",
                          "elapsedMs": 10,
                          "totalPlaced": 2,
                          "totalRequested": 3,
                          "binsUsed": 1,
                          "totalCost": 40.0,
                          "overallUtilizationPct": 50.0,
                          "allocations": [
                            {
                              "binId": "REM-1",
                              "copyIndex": 1,
                              "width": 10000,
                              "height": 8000,
                              "usedHeight": 4000,
                              "unitCost": 40.0,
                              "isRemnant": true,
                              "utilizationPct": 50.0,
                              "pieces": [
                                {"typeId": 0, "x": 0, "y": 0, "w": 6000, "h": 4000, "rotated": false},
                                {"typeId": 0, "x": 3000, "y": 0, "w": 6000, "h": 4000, "rotated": false}
                              ],
                              "cuts": [],
                              "remnants": []
                            }
                          ]
                        }
                        """;
            }
        };
        SolverFactory badFactory = new SolverFactory(List.of(guillotineWithStubPool(badPool)));
        Optional<MultiBinResult> badRes = badFactory.solveMultiBin(noEdgeProblem);
        assertTrue(badRes.isPresent());
        assertFalse(badRes.get().feasible());
        assertEquals("INVALID_RESULT", badRes.get().status());
        assertNotNull(mbProblem);
    }

    @Test
    void boardContractPackAppliesGrainLockAndEdgeBandingWithExactNetDimensions() throws Exception {
        List<String> sentJsons = new ArrayList<>();
        CutKernelDaemonPool stubPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                sentJsons.add(request.requestJson());
                // 返回按扩边尺寸（402x302 与 305x205）排布的局部矩形，验证 parseResponse 严格还原净尺寸与内缩坐标
                return """
                        {
                          "schemaVersion": "1",
                          "status": "FEASIBLE",
                          "elapsedMs": 20,
                          "exploredNodes": 12,
                          "beamWidthReached": 4,
                          "message": "ok",
                          "pieces": [
                            {"typeId": 0, "x": 100, "y": 100, "w": 4020, "h": 3020, "rotated": false},
                            {"typeId": 1, "x": 4120, "y": 100, "w": 3050, "h": 2050, "rotated": false}
                          ],
                          "cuts": [
                            {"horizontal": true, "pos": 3120, "start": 0, "end": 12000, "stage": 1},
                            {"horizontal": false, "pos": 4120, "start": 0, "end": 3120, "stage": 2}
                          ],
                          "remnants": [
                            {"x": 0, "y": 3120, "w": 12000, "h": 4880}
                          ]
                        }
                        """;
            }
        };

        SolverFactory factory = new SolverFactory(List.of(guillotineWithStubPool(stubPool)));
        Material mat = new Material("board-1", Shape.rectangle(1200, 800), List.of(), false);
        Part doorPanel = new Part(1, "顺纹封边门板", Shape.rectangle(400, 300), 1, true);
        Part customEdgePanel = new Part(2, "加厚封边侧板", Shape.rectangle(300, 200), 1, true, null,
                new PartRule("MAIN", null, null, null, null, null, null, null, null, false, 2.5));
        Process proc = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 0.0, "MAXIMIZE_PIECE_AREA");

        // ConstraintPack.board(): enforceWoodGrain=true, edgeBandingAllowanceMm=1.0
        NestingProblem prob = new NestingProblem(
                "1", "mm", mat, List.of(doorPanel, customEdgePanel), proc, "cutkernel-guillotine", 4, ConstraintPack.board());

        NestingResult result = factory.solve(prob);
        assertEquals("FEASIBLE", result.status(), result.message());
        assertEquals(2, result.placements().size());

        JsonNode reqNode = JSON.readTree(sentJsons.get(0));
        JsonNode item0 = reqNode.get("itemTypes").get(0);
        assertFalse(item0.get("allowRotation").asBoolean(), "board 顺纹启用且件级未覆盖时必须锁定旋转");
        assertEquals(4020L, item0.get("w").asLong(), "默认 1.0mm 封边应在输入宽高各增加 2.0mm");
        assertEquals(3020L, item0.get("h").asLong());

        JsonNode item1 = reqNode.get("itemTypes").get(1);
        assertTrue(item1.get("allowRotation").asBoolean(), "件级 grainLocked=false 应覆盖全局顺纹锁定");
        assertEquals(3050L, item1.get("w").asLong(), "件级 2.5mm 封边应在输入宽高各增加 5.0mm");
        assertEquals(2050L, item1.get("h").asLong());

        // 还原后净尺寸与内缩坐标校验（且已通过 SolverFactory 内置 RectangularResultValidator）
        NestingResult.Placement p0 = result.placements().get(0);
        assertEquals(400.0, p0.shape().width(), 1e-6);
        assertEquals(300.0, p0.shape().height(), 1e-6);
        assertEquals(11.0, p0.x(), 1e-6);
        assertEquals(11.0, p0.y(), 1e-6);

        NestingResult.Placement p1 = result.placements().get(1);
        assertEquals(300.0, p1.shape().width(), 1e-6);
        assertEquals(200.0, p1.shape().height(), 1e-6);
        assertEquals(414.5, p1.x(), 1e-6);
        assertEquals(12.5, p1.y(), 1e-6);
        // 相邻两件净距离 = 414.5 - (11.0 + 400.0) = 3.5mm = 1.0 + 2.5，严格保护双方封边留量
        assertTrue(p1.x() - (p0.x() + p0.shape().width()) >= 3.5 - 1e-6);
    }

    @Test
    void irregularEngineSerializesLaserPrimitivesAndParsesLaserMetrics() throws Exception {
        AtomicReference<String> capturedJson = new AtomicReference<>();
        CutKernelDaemonPool stubPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                capturedJson.set(request.requestJson());
                return """
                        {
                          "schemaVersion": "1",
                          "status": "FEASIBLE",
                          "elapsedMs": 45,
                          "exploredStates": 64,
                          "sanitizedPartsCount": 0,
                          "usedLengthMm": 420.0,
                          "leadInValidCount": 2,
                          "leadInBlockedCount": 0,
                          "thermalHotspotCount": 1,
                          "message": "ok",
                          "placements": [
                            {"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 0}
                          ]
                        }
                        """;
            }
        };

        SolverFactory factory = new SolverFactory(List.of(irregularWithStubPool(stubPool)));
        Shape tri = new Shape("POLYGON", 200, 150, List.of(
                new Point(0, 0), new Point(200, 0), new Point(100, 150)));
        NestingProblem sheetMetalProb = new NestingProblem(
                "1", "mm",
                new Material("steel-1", Shape.rectangle(1000, 800), List.of(), false),
                List.of(new Part(1, "三角件", tri, 1, true)),
                new Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0.5, "MAXIMIZE_PIECE_AREA", 3.0),
                "cutkernel-irregular",
                4,
                ConstraintPack.sheetMetal()
        );

        NestingResult result = factory.solve(sheetMetalProb);
        assertEquals("FEASIBLE", result.status(), result.message());
        assertTrue(result.message().contains("引入线有效=2"), result.message());
        assertTrue(result.message().contains("热聚簇=1"), result.message());

        JsonNode reqNode = JSON.readTree(capturedJson.get());
        assertEquals(3.0, reqNode.get("leadInMm").asDouble(), 1e-6);
        assertEquals(40.0, reqNode.get("thermalSpreadRadiusMm").asDouble(), 1e-6);
        assertEquals(1.0, reqNode.get("thermalPenaltyWeight").asDouble(), 1e-6);
        assertEquals(0.0, reqNode.get("microJointMinEdgeMm").asDouble(), 1e-6);
    }

    @Test
    void realNativeMultiBinBoardAndSheetMetalEndToEndViaDaemonPool() {
        Path gExe = Path.of("data/solver/cutkernel_guillotine.exe");
        Path iExe = Path.of("data/solver/cutkernel_irregular.exe");
        Assumptions.assumeTrue(Files.isExecutable(gExe) && Files.isExecutable(iExe),
                "跳过真机多板与激光联动测试：原生可执行文件未就绪");

        CutKernelDaemonPool pool = new CutKernelDaemonPool();
        try {
            CutKernelGuillotineEngine gEngine = new CutKernelGuillotineEngine(
                    new ToolpathOptimizerService(), new CutBoundaryCompletionService(), pool);
            ReflectionTestUtils.setField(gEngine, "solverPath", gExe.toString());

            CutKernelIrregularEngine iEngine = new CutKernelIrregularEngine(pool);
            ReflectionTestUtils.setField(iEngine, "solverPath", iExe.toString());

            SolverFactory factory = new SolverFactory(List.of(gEngine, iEngine));

            // 1. 真实原生多板 MIN_COST + board 契约包（顺纹锁定 + 1.0mm 封边留量）
            MultiBinProblem mb = new MultiBinProblem(
                    "1",
                    MultiBinProblem.STRATEGY_MIN_COST,
                    List.of(
                            new BinInput("REM-SMALL", 700, 500, 1, 15.0, true, 10, false, List.of(), null),
                            new BinInput("BOARD-MAIN", 1220, 2440, 2, 120.0, false, 1, false, List.of(), null)
                    ),
                    List.of(
                            new Part(1, "顺纹窄板", Shape.rectangle(600, 400), 2, true),
                            new Part(2, "顺纹竖板", Shape.rectangle(300, 500), 2, true)
                    ),
                    new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 3.0, "MAXIMIZE_PIECE_AREA", 0.0, 3),
                    "cutkernel-guillotine",
                    4,
                    ConstraintPack.board()
            );
            Optional<MultiBinResult> mbOpt = factory.solveMultiBin(mb);
            assertTrue(mbOpt.isPresent());
            MultiBinResult mbRes = mbOpt.get();
            assertTrue(mbRes.feasible(), mbRes.message());
            assertEquals(4, mbRes.totalPlaced());
            for (MultiBinResult.BinAllocation alloc : mbRes.allocations()) {
                for (NestingResult.Placement p : alloc.placements()) {
                    assertEquals(0, p.rotationDegrees(), "board 顺纹锁定后原生内核必须保持 0° 不旋转");
                }
            }

            // 2. 真实原生异形 + sheetMetal 激光原语（引入线 + 热影响分散）
            Shape tri = new Shape("POLYGON", 240, 180, List.of(
                    new Point(0, 0), new Point(240, 0), new Point(120, 180)));
            NestingProblem laserProb = new NestingProblem(
                    "1", "mm",
                    new Material("steel-plate", Shape.rectangle(1000, 800), List.of(), false),
                    List.of(new Part(1, "三角件", tri, 4, true)),
                    new Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0.5, "MAXIMIZE_PIECE_AREA", 3.0),
                    "cutkernel-irregular",
                    3,
                    ConstraintPack.sheetMetal()
            );
            NestingResult laserRes = factory.solve(laserProb);
            assertEquals("FEASIBLE", laserRes.status(), laserRes.message());
            assertEquals(4, laserRes.placements().size());
            assertTrue(laserRes.message() != null && laserRes.message().contains("激光原语"), laserRes.message());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void irregularMultiBinSerializesContourOrientationsHolesAndEnforcesCrossBinValidation() throws Exception {
        AtomicReference<String> capturedJson = new AtomicReference<>();
        CutKernelDaemonPool stubPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                capturedJson.set(request.requestJson());
                return """
                        {
                          "schemaVersion": "1",
                          "status": "FEASIBLE",
                          "elapsedMs": 28,
                          "totalPlaced": 3,
                          "totalRequested": 3,
                          "binsUsed": 2,
                          "totalCost": 160.0,
                          "totalAreaMm2": 1800000.0,
                          "overallUtilizationPct": 62.5,
                          "message": "contour multi-bin ok",
                          "allocations": [
                            {
                              "binId": "REM-POLY-1",
                              "copyIndex": 1,
                              "width": 1000.0,
                              "height": 800.0,
                              "usedLengthMm": 320.0,
                              "unitCost": 40.0,
                              "isRemnant": true,
                              "utilizationPct": 50.0,
                              "leadInValidCount": 1,
                              "leadInBlockedCount": 0,
                              "thermalHotspotCount": 0,
                              "placements": [
                                {"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 90}
                              ]
                            },
                            {
                              "binId": "SHEET-MAIN",
                              "copyIndex": 1,
                              "width": 1200.0,
                              "height": 1000.0,
                              "usedLengthMm": 520.0,
                              "unitCost": 120.0,
                              "isRemnant": false,
                              "utilizationPct": 70.0,
                              "leadInValidCount": 2,
                              "leadInBlockedCount": 0,
                              "thermalHotspotCount": 1,
                              "placements": [
                                {"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 0},
                                {"typeId": 1, "x": 400.0, "y": 10.0, "angleDeg": 180}
                              ]
                            }
                          ]
                        }
                        """;
            }
        };

        SolverFactory factory = new SolverFactory(List.of(irregularWithStubPool(stubPool)));
        Shape lShapeWithHole = new Shape(
                "POLYGON", 300, 240,
                List.of(
                        new Point(0, 0), new Point(300, 0), new Point(300, 120),
                        new Point(140, 120), new Point(140, 240), new Point(0, 240)
                ),
                List.of(List.of(
                        new Point(30, 30), new Point(90, 30), new Point(90, 80), new Point(30, 80)
                ))
        );
        Shape triShape = new Shape("POLYGON", 200, 150, List.of(
                new Point(0, 0), new Point(200, 0), new Point(100, 150)));
        List<BinInput> bins = List.of(
                new BinInput("REM-POLY-1", 1000, 800, 1, 40.0, true, 10, false,
                        List.of(new Exclusion(1, 800, 600, Shape.rectangle(100, 100), 10.0)), null),
                new BinInput("SHEET-MAIN", 1200, 1000, 2, 120.0, false, 1, false, List.of(), null)
        );
        List<Part> parts = List.of(
                new Part(101, "带孔L件", lShapeWithHole, 2, true, true,
                        new PartRule("MAIN", false, null, null, null, null, null, "KIT_A", 2)),
                new Part(102, "三角辅件", triShape, 1, true, true,
                        new PartRule("AUXILIARY", false, null, null, null, null, null, "KIT_A", 1))
        );
        Process proc = new Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0.5, "MAXIMIZE_PIECE_AREA", 4.0);
        MultiBinProblem mbProblem = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_MIN_COST, bins, parts, proc, "auto", 4, ConstraintPack.sheetMetal());

        Optional<MultiBinResult> resOpt = factory.solveMultiBin(mbProblem);
        assertTrue(resOpt.isPresent());
        MultiBinResult res = resOpt.get();
        assertTrue(res.feasible(), res.message());
        assertEquals("FEASIBLE", res.status());
        assertEquals("cutkernel-irregular", res.engine());
        assertEquals(2, res.binsUsed());
        assertEquals(3, res.totalPlaced());
        assertEquals(3, res.totalRequested());
        assertEquals(160.0, res.totalCost(), 1e-6);
        assertTrue(res.message().contains("引入线有效=3"), res.message());

        // 验证旋转多边形输出与内孔保留
        NestingResult.Placement rotatedL = res.allocations().get(0).placements().get(0);
        assertEquals(101, rotatedL.demandId());
        assertEquals(90, rotatedL.rotationDegrees());
        assertEquals(240.0, rotatedL.shape().width(), 1e-6);
        assertEquals(300.0, rotatedL.shape().height(), 1e-6);
        assertEquals(1, rotatedL.shape().holes().size(), "旋转输出必须完整保留内孔");

        // 验证发往 C++ 的多板异形 JSON 协议字段
        JsonNode sent = JSON.readTree(capturedJson.get());
        assertTrue(sent.get("multiBin").asBoolean());
        assertEquals("CONTOUR", sent.get("mode").asText());
        assertEquals("MIN_COST", sent.get("strategy").asText());
        assertEquals(4.0, sent.get("pieceGap").asDouble(), 1e-6);
        assertEquals(0.5, sent.get("kerf").asDouble(), 1e-6);
        assertEquals(2.5, sent.get("commonEdgeBonus").asDouble(), 1e-6);
        assertEquals(3.0, sent.get("leadInMm").asDouble(), 1e-6);
        assertEquals(40.0, sent.get("thermalSpreadRadiusMm").asDouble(), 1e-6);
        assertEquals(1.0, sent.get("thermalPenaltyWeight").asDouble(), 1e-6);
        assertEquals(0.0, sent.get("microJointMinEdgeMm").asDouble(), 1e-6);
        assertEquals(4, sent.get("bins").get(0).get("materialOuter").size());
        assertEquals(5.0, sent.get("bins").get(0).get("trimLeft").asDouble(), 1e-6);
        assertEquals(1, sent.get("bins").get(0).get("exclusions").size());
        assertEquals(790.0, sent.get("bins").get(0).get("exclusions").get(0).get("outer").get(0).get("x").asDouble(), 1e-6);
        assertEquals("KIT_A", sent.get("itemTypes").get(0).get("kitGroupId").asText());
        assertEquals(2, sent.get("itemTypes").get(0).get("kitRatio").asInt());
        assertEquals(4, sent.get("itemTypes").get(0).get("orientations").size());
        assertEquals(1, sent.get("itemTypes").get(0).get("orientations").get(1).get("holes").size());

        // 非兼容引擎请求应返回 empty
        MultiBinProblem deepnestReq = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_REMNANT_FIRST, bins, parts, proc, "deepnest", 4);
        assertEquals(Optional.empty(), factory.solveMultiBin(deepnestReq));

        // 跨板超排必须被 SolverFactory 拦截为 INVALID_RESULT
        CutKernelDaemonPool overPlacedPool = new CutKernelDaemonPool() {
            @Override
            public String execute(DaemonRequest request, IncumbentStreamContext.IncumbentListener listener) {
                return """
                        {
                          "schemaVersion": "1",
                          "status": "FEASIBLE",
                          "elapsedMs": 12,
                          "totalPlaced": 3,
                          "totalRequested": 3,
                          "binsUsed": 2,
                          "totalCost": 160.0,
                          "overallUtilizationPct": 60.0,
                          "allocations": [
                            {
                              "binId": "REM-POLY-1",
                              "copyIndex": 1,
                              "width": 1000.0,
                              "height": 800.0,
                              "usedLengthMm": 320.0,
                              "unitCost": 40.0,
                              "isRemnant": true,
                              "utilizationPct": 40.0,
                              "placements": [
                                {"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 0},
                                {"typeId": 0, "x": 350.0, "y": 10.0, "angleDeg": 0}
                              ]
                            },
                            {
                              "binId": "SHEET-MAIN",
                              "copyIndex": 1,
                              "width": 1200.0,
                              "height": 1000.0,
                              "usedLengthMm": 300.0,
                              "unitCost": 120.0,
                              "isRemnant": false,
                              "utilizationPct": 20.0,
                              "placements": [
                                {"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 0}
                              ]
                            }
                          ]
                        }
                        """;
            }
        };
        SolverFactory badFactory = new SolverFactory(List.of(irregularWithStubPool(overPlacedPool)));
        Optional<MultiBinResult> badRes = badFactory.solveMultiBin(mbProblem);
        assertTrue(badRes.isPresent());
        assertFalse(badRes.get().feasible());
        assertEquals("INVALID_RESULT", badRes.get().status());
    }

    @Test
    void realNativeIrregularMultiBinSmokeTestIfPresent() {
        Path iExe = Path.of("data/solver/cutkernel_irregular.exe");
        Assumptions.assumeTrue(Files.isRegularFile(iExe) && Files.isExecutable(iExe),
                "跳过异形多板真机烟测：data/solver/cutkernel_irregular.exe 未就绪");

        CutKernelDaemonPool pool = new CutKernelDaemonPool();
        try {
            CutKernelIrregularEngine iEngine = new CutKernelIrregularEngine(pool);
            ReflectionTestUtils.setField(iEngine, "solverPath", iExe.toString());
            SolverFactory factory = new SolverFactory(List.of(iEngine));

            Shape tri = new Shape("POLYGON", 240, 180, List.of(
                    new Point(0, 0), new Point(240, 0), new Point(120, 180)));
            MultiBinProblem mb = new MultiBinProblem(
                    "1",
                    MultiBinProblem.STRATEGY_REMNANT_FIRST,
                    List.of(
                            new BinInput("REM-I1", 600, 400, 1, 20.0, true, 10, false, List.of(), null),
                            new BinInput("SHEET-I2", 1000, 800, 1, 100.0, false, 1, false, List.of(), null)
                    ),
                    List.of(new Part(1, "三角件", tri, 4, true)),
                    new Process("CONTOUR", "SHEET", "left-top", "none", 0, 0, 0, 0.5, "MAXIMIZE_PIECE_AREA", 3.0),
                    "cutkernel-irregular",
                    4,
                    ConstraintPack.sheetMetal()
            );
            Optional<MultiBinResult> opt = factory.solveMultiBin(mb);
            assertTrue(opt.isPresent());
            MultiBinResult res = opt.get();
            assertTrue(res.feasible(), res.message());
            assertEquals(4, res.totalPlaced());
        } finally {
            pool.shutdown();
        }
    }
}
