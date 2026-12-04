package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.geometry.PolygonGeometry;
import com.example.cutdemotwo.algorithm.nesting.constraints.PatternRepeatRule;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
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
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CutKernelIrregularEngineTests {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    private CutKernelIrregularEngine missingEngine() {
        CutKernelIrregularEngine engine = new CutKernelIrregularEngine();
        ReflectionTestUtils.setField(engine, "solverPath", tempDir.resolve("missing-cutkernel-irregular.exe").toString());
        return engine;
    }

    private static Process contourProcess(String corner, double pieceGap, double kerf) {
        return new Process("CONTOUR", "SHEET", corner, "none", 0, 0, 0, kerf, "MAXIMIZE_PIECE_AREA", pieceGap);
    }

    private static Shape lShapeWithHole() {
        List<Point> outer = List.of(
                new Point(0, 0), new Point(300, 0), new Point(300, 120),
                new Point(140, 120), new Point(140, 240), new Point(0, 240)
        );
        List<Point> hole = List.of(
                new Point(30, 30), new Point(90, 30), new Point(90, 80), new Point(30, 80)
        );
        return new Shape("POLYGON", 300, 240, outer, List.of(hole));
    }

    @Test
    void missingExecutableReportsUnavailableAndDeclaredCapabilities() {
        CutKernelIrregularEngine engine = missingEngine();
        assertEquals("cutkernel-irregular", engine.getEngineType());
        assertFalse(engine.isAvailable());

        EngineCapabilities caps = engine.capabilities();
        assertEquals("cutkernel-irregular", caps.id());
        assertEquals("1", caps.version());
        assertEquals(List.of("RECTANGLE", "POLYGON"), caps.shapes());
        assertEquals(List.of("CONTOUR"), caps.modes());
        assertEquals(List.of("MAXIMIZE_PIECE_AREA"), caps.objectives());
        assertEquals(0.1, caps.coordinateResolutionMm(), 1e-9);
        assertFalse(caps.available());

        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 800), List.of(), false),
                List.of(new Part(1, "P1", lShapeWithHole(), 1, false)),
                contourProcess("left-top", 0.0, 0.0),
                "cutkernel-irregular", 3
        );
        EngineResult res = engine.solve(prob);
        assertFalse(res.isSuccess());
        assertEquals("UNAVAILABLE", res.getFailureStatus());

        EngineResult stripRes = engine.solveStripCandidate(prob);
        assertFalse(stripRes.isSuccess());
        assertEquals("UNAVAILABLE", stripRes.getFailureStatus());
    }

    @Test
    void buildProtocolJsonMapsMaterialHolesExpandedDefectsAndCurtainConstraints() throws Exception {
        Shape matPoly = new Shape(
                "POLYGON", 1000, 900,
                List.of(new Point(0, 0), new Point(1000, 0), new Point(1000, 900), new Point(0, 900)),
                List.of(List.of(new Point(450, 400), new Point(550, 400), new Point(550, 500), new Point(450, 500)))
        );
        FabricRule fabricRule = new FabricRule(30.0, 20.0, true, 400.0, 40.0, 250.0, 15.0);
        Material mat = new Material(
                "m-curtain",
                matPoly,
                List.of(
                        new Exclusion(10, 100.0, 120.0, Shape.rectangle(50.0, 40.0), 10.0, 1, "ALLOW_AUXILIARY"),
                        new Exclusion(20, 700.0, 300.0, Shape.rectangle(80.0, 60.0), 5.0, 3, "MUST_AVOID")
                ),
                false,
                fabricRule
        );
        Part mainPart = new Part(
                1, "主帘", lShapeWithHole(), 2, false, true,
                new PartRule("MAIN", true, 20.0, 1.5, null, 10.0, "G1")
        );
        Part auxPart = new Part(
                2, "绑带", Shape.rectangle(120, 80), 3, true, null,
                new PartRule("AUXILIARY", false, null, null)
        );
        NestingProblem req = new NestingProblem(
                "1", "mm", mat, List.of(mainPart, auxPart),
                contourProcess("right-bottom", 5.0, 2.0),
                "cutkernel-irregular", 5
        );

        String knapsackJson = CutKernelIrregularEngine.buildProtocolJson(req, req.parts(), "KNAPSACK");
        JsonNode root = JSON.readTree(knapsackJson);

        assertEquals("1", root.get("schemaVersion").asText());
        assertEquals("KNAPSACK", root.get("mode").asText());
        assertEquals(CutKernelIrregularEngine.nativeTimeLimitMs(5), root.get("timeLimitMs").asLong());
        int threads = root.get("threads").asInt();
        assertTrue(threads >= 1 && threads <= 6, "threads 应在 1..6 之间: " + threads);
        assertEquals(1000.0, root.get("materialWidth").asDouble(), 1e-6);
        assertEquals(900.0, root.get("materialHeight").asDouble(), 1e-6);
        assertEquals(4, root.get("materialOuter").size());
        assertEquals(1, root.get("materialHoles").size());
        assertEquals(4, root.get("materialHoles").get(0).size());
        assertEquals(5.0, root.get("pieceGap").asDouble(), 1e-6);
        assertEquals(2.0, root.get("kerf").asDouble(), 1e-6);
        assertTrue(root.get("preferRight").asBoolean());
        assertTrue(root.get("preferBottom").asBoolean());

        // 疵点 10 外扩 clearance=10: [90, 110] .. [160, 170]
        JsonNode exc0 = root.get("exclusions").get(0);
        assertEquals(10, exc0.get("id").asInt());
        assertEquals(90.0, exc0.get("outer").get(0).get("x").asDouble(), 1e-6);
        assertEquals(110.0, exc0.get("outer").get(0).get("y").asDouble(), 1e-6);
        assertEquals(160.0, exc0.get("outer").get(2).get("x").asDouble(), 1e-6);
        assertEquals(170.0, exc0.get("outer").get(2).get("y").asDouble(), 1e-6);

        // 主片：同组倒顺毛仅允许 0 / 180，布边裁剪 [30, 980]，双向对花，硬疵点含全部 2 处
        JsonNode itMain = root.get("itemTypes").get(0);
        assertEquals(0, itMain.get("typeId").asInt());
        assertEquals(2, itMain.get("qty").asInt());
        assertEquals(PolygonGeometry.area(mainPart.shape()), itMain.get("netArea").asDouble(), 1e-6);
        assertEquals(30.0, itMain.get("minX").asDouble(), 1e-6);
        assertEquals(980.0, itMain.get("maxX").asDouble(), 1e-6);
        assertTrue(itMain.get("useExplicitHardDefects").asBoolean());
        assertEquals(2, itMain.get("hardDefectIds").size());
        assertTrue(itMain.get("patternMatchX").asBoolean());
        assertTrue(itMain.get("patternMatchY").asBoolean());
        assertEquals(250.0, itMain.get("patternPeriodX").asDouble(), 1e-6);
        assertEquals(400.0, itMain.get("patternPeriodY").asDouble(), 1e-6);
        assertEquals(15.0, itMain.get("patternPhaseX").asDouble(), 1e-6);
        assertEquals(40.0, itMain.get("patternPhaseY").asDouble(), 1e-6);
        assertEquals(1.5, itMain.get("patternTolerance").asDouble(), 1e-6);

        JsonNode mainOris = itMain.get("orientations");
        assertEquals(2, mainOris.size());
        assertEquals(0, mainOris.get(0).get("angleDeg").asInt());
        assertEquals(1, mainOris.get(0).get("holes").size());
        assertEquals(10.0, mainOris.get(0).get("anchorX").asDouble(), 1e-6);
        assertEquals(20.0, mainOris.get(0).get("anchorY").asDouble(), 1e-6);

        double[] expectedAnchor180 = PatternRepeatRule.transformedAnchor(mainPart, 180);
        assertEquals(180, mainOris.get(1).get("angleDeg").asInt());
        assertEquals(300.0, mainOris.get(1).get("width").asDouble(), 1e-6);
        assertEquals(240.0, mainOris.get(1).get("height").asDouble(), 1e-6);
        assertEquals(expectedAnchor180[0], mainOris.get(1).get("anchorX").asDouble(), 1e-6);
        assertEquals(expectedAnchor180[1], mainOris.get(1).get("anchorY").asDouble(), 1e-6);

        // 辅片：可进布边 [0, 1000]，仅避让严重疵点 20，允许 4 向旋转
        JsonNode itAux = root.get("itemTypes").get(1);
        assertEquals(0.0, itAux.get("minX").asDouble(), 1e-6);
        assertEquals(1000.0, itAux.get("maxX").asDouble(), 1e-6);
        assertEquals(1, itAux.get("hardDefectIds").size());
        assertEquals(20, itAux.get("hardDefectIds").get(0).asInt());
        assertEquals(4, itAux.get("orientations").size());

        // RECTANGLE 材料外框 + STRIP_COMPACT 模式（preferBottom 必须为 false）
        NestingProblem rectMatProb = new NestingProblem(
                "1", "mm",
                new Material("m-rect", Shape.rectangle(1000, 900), List.of(), false),
                List.of(auxPart),
                contourProcess("right-bottom", 0.0, 0.0),
                "cutkernel-irregular", 5
        );
        JsonNode stripRoot = JSON.readTree(
                CutKernelIrregularEngine.buildProtocolJson(rectMatProb, rectMatProb.parts(), "STRIP_COMPACT")
        );
        assertEquals("STRIP_COMPACT", stripRoot.get("mode").asText());
        assertTrue(stripRoot.get("preferRight").asBoolean());
        assertFalse(stripRoot.get("preferBottom").asBoolean());
        assertEquals(4, stripRoot.get("materialOuter").size());
        assertEquals(0.0, stripRoot.get("materialOuter").get(0).get("x").asDouble(), 1e-6);
        assertEquals(1000.0, stripRoot.get("materialOuter").get(2).get("x").asDouble(), 1e-6);
        assertEquals(900.0, stripRoot.get("materialOuter").get(2).get("y").asDouble(), 1e-6);
    }

    @Test
    void parseResponseReconstructsExactRotatedShapesWithHolesAndPassesValidator() throws Exception {
        CutKernelIrregularEngine engine = new CutKernelIrregularEngine();
        FabricRule rule = new FabricRule(30.0, 20.0, false, 400.0, 50.0);
        Material mat = new Material(
                "m-curtain", Shape.rectangle(1000, 1200),
                List.of(new Exclusion(1, 500, 0, Shape.rectangle(50, 50), 10)),
                false, rule
        );
        // anchorY=10, phaseY=50, repeatY=400 -> 0° 合法 Y=40, 440; 180° (h=240, anchorY'=230) 合法 Y=220, 620
        Part p1 = new Part(
                10, "异形帘", lShapeWithHole(), 2, false, true,
                new PartRule("MAIN", true, 10.0, 1.0, null, null, "G1")
        );
        NestingProblem prob = new NestingProblem(
                "1", "mm", mat, List.of(p1),
                contourProcess("left-top", 5.0, 0.0),
                "cutkernel-irregular", 5
        );

        String respJson = """
                {
                  "schemaVersion": "1",
                  "status": "FEASIBLE",
                  "elapsedMs": 42,
                  "exploredStates": 128,
                  "sanitizedPartsCount": 0,
                  "usedLengthMm": 680.0,
                  "message": "ok",
                  "placements": [
                    {"typeId": 0, "x": 30.0, "y": 40.0, "angleDeg": 0},
                    {"typeId": 0, "x": 30.0, "y": 440.0, "angleDeg": 0}
                  ]
                }
                """;
        EngineResult result = engine.parseResponse(respJson, prob, prob.parts());
        assertTrue(result.isSuccess());
        assertEquals(2, result.getPlacements().size());
        assertEquals(680.0, result.getSuggestedFeedLength(), 1e-6);
        assertEquals(1, result.getPlacements().get(0).shape().holes().size());
        assertNull(PolygonResultValidator.validate(prob, result), "映射后轮廓与孔洞必须通过独立终检");

        String protocolErr = """
                {"schemaVersion":"1","status":"NO_SOLUTION","message":"Protocol error: bad field","placements":[]}
                """;
        EngineResult errRes = engine.parseResponse(protocolErr, prob, prob.parts());
        assertFalse(errRes.isSuccess());
        assertEquals("FAILED", errRes.getFailureStatus());

        assertThrows(IOException.class, () -> engine.parseResponse(
                "{\"schemaVersion\":\"1\",\"status\":\"FEASIBLE\",\"placements\":[{\"typeId\":9,\"x\":0,\"y\":0,\"angleDeg\":0}]}",
                prob, prob.parts()));
    }

    @Test
    void stripSearchCapableRoutesViaSolverFactoryToSolveStripCandidate() {
        AtomicBoolean stripInvoked = new AtomicBoolean(false);
        CutKernelIrregularEngine readyStub = new CutKernelIrregularEngine() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public EngineResult solve(NestingProblem p) {
                EngineResult r = new EngineResult();
                r.setSuccess(true);
                r.setPlacements(List.of(new NestingResult.Placement(
                        1, p.parts().get(0).id(), p.parts().get(0).name(), 0, 0, p.parts().get(0).shape(), 0)));
                return r;
            }

            @Override
            public EngineResult solveStripCandidate(NestingProblem p) {
                stripInvoked.set(true);
                EngineResult r = new EngineResult();
                r.setSuccess(true);
                r.setPlacements(List.of(
                        new NestingResult.Placement(1, p.parts().get(0).id(), p.parts().get(0).name(), 0, 0, p.parts().get(0).shape(), 0),
                        new NestingResult.Placement(2, p.parts().get(0).id(), p.parts().get(0).name(), 310, 0, p.parts().get(0).shape(), 0)
                ));
                return r;
            }
        };

        SolverFactory factory = new SolverFactory(List.of(readyStub, new DeepnestSolverEngine()));
        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 800), List.of(), false),
                List.of(new Part(1, "L1", lShapeWithHole(), 2, false)),
                contourProcess("left-top", 0.0, 0.0),
                "auto", 5
        );
        var stripFn = factory.stripSearch(prob, true);
        assertTrue(stripFn.isPresent(), "cutkernel-irregular 必须通过 StripSearchCapable 暴露缩长入口");
        NestingResult stripResult = stripFn.get().apply(prob);
        assertTrue(stripInvoked.get());
        assertEquals("FEASIBLE", stripResult.status());
        assertEquals("cutkernel-irregular", stripResult.engine());
        assertEquals(2, stripResult.placements().size());
    }

    @Test
    void solverFactoryRoutingAndCapabilitiesHidesJavaIrregular() {
        ICutSolverEngine deepnest = new DeepnestSolverEngine();

        // 1. capabilities() 不得暴露已退役的 javairregular，但显式传入历史 javairregular 仍平滑路由至 deepnest
        SolverFactory hiddenCheckFactory = new SolverFactory(List.of(missingEngine(), deepnest));
        List<EngineCapabilities> caps = hiddenCheckFactory.capabilities();
        assertTrue(caps.stream().noneMatch(c -> "javairregular".equals(c.id())),
                "capabilities() 不得暴露已退役的 javairregular");
        assertTrue(caps.stream().anyMatch(c -> "cutkernel-irregular".equals(c.id())));
        assertTrue(caps.stream().anyMatch(c -> "deepnest".equals(c.id())));

        NestingProblem simpleProb = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 600), List.of(), false),
                List.of(new Part(1, "P1", Shape.rectangle(300, 200), 2, false)),
                contourProcess("left-top", 0.0, 0.0),
                "javairregular", 3
        );
        NestingResult explicitLegacy = hiddenCheckFactory.solve(simpleProb);
        assertEquals("FEASIBLE", explicitLegacy.status(), explicitLegacy.message());
        assertEquals("deepnest", explicitLegacy.engine());
        assertEquals("javairregular", explicitLegacy.requestedEngine());
        assertNotNull(explicitLegacy.fallbackReason());
        assertTrue(explicitLegacy.fallbackReason().contains("deepnest"), explicitLegacy.fallbackReason());

        // 2. cutkernel-irregular 未就绪时：auto 走 deepnest，显式 cutkernel-irregular 回退 deepnest
        assertEquals("deepnest", hiddenCheckFactory.fallbackFor("cutkernel-irregular"));
        NestingProblem autoProb = new NestingProblem(
                "1", "mm", simpleProb.material(), simpleProb.parts(), simpleProb.process(), "auto", 3
        );
        NestingResult autoUnavailableRes = hiddenCheckFactory.solve(autoProb);
        assertEquals("deepnest", autoUnavailableRes.engine());
        assertNull(autoUnavailableRes.fallbackReason());

        NestingProblem explicitCk = new NestingProblem(
                "1", "mm", simpleProb.material(), simpleProb.parts(), simpleProb.process(), "cutkernel-irregular", 3
        );
        NestingResult explicitFallback = hiddenCheckFactory.solve(explicitCk, true);
        assertEquals("FEASIBLE", explicitFallback.status());
        assertEquals("deepnest", explicitFallback.engine());
        assertEquals("cutkernel-irregular", explicitFallback.requestedEngine());
        assertNotNull(explicitFallback.fallbackReason());

        assertEquals("UNAVAILABLE", hiddenCheckFactory.solve(explicitCk, false).status());

        // 3. cutkernel-irregular 就绪时：auto（无论常规/内孔/刀缝/窗帘）与 packingsolver-irregular 遇特殊约束均首选 cutkernel-irregular
        AtomicInteger cutKernelCalls = new AtomicInteger();
        AtomicInteger packingIrregCalls = new AtomicInteger();
        ICutSolverEngine readyCutKernel = new ICutSolverEngine() {
            @Override public String getEngineType() { return "cutkernel-irregular"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("cutkernel-irregular", "1", List.of("RECTANGLE", "POLYGON"),
                        List.of("CONTOUR"), List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                cutKernelCalls.incrementAndGet();
                return deepnest.solve(p);
            }
        };
        ICutSolverEngine readyPackingIrreg = new ICutSolverEngine() {
            @Override public String getEngineType() { return "packingsolver-irregular"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("packingsolver-irregular", "1", List.of("RECTANGLE", "POLYGON"),
                        List.of("CONTOUR"), List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                packingIrregCalls.incrementAndGet();
                return deepnest.solve(p);
            }
        };

        SolverFactory readyFactory = new SolverFactory(List.of(readyCutKernel, readyPackingIrreg, deepnest));
        assertTrue(readyFactory.capabilities().stream().noneMatch(c -> "javairregular".equals(c.id())));

        NestingResult autoPlain = readyFactory.solve(autoProb);
        assertEquals("FEASIBLE", autoPlain.status());
        assertEquals("cutkernel-irregular", autoPlain.engine());
        assertNull(autoPlain.fallbackReason());

        Material curtainWithHolesMat = new Material(
                "m-curtain", Shape.rectangle(1000, 900), List.of(), false,
                new FabricRule(30.0, 20.0, false, null, null)
        );
        NestingProblem specialProb = new NestingProblem(
                "1", "mm", curtainWithHolesMat,
                List.of(new Part(1, "带孔件", lShapeWithHole(), 1, false)),
                contourProcess("left-top", 5.0, 2.0),
                "auto", 3
        );
        NestingResult autoSpecial = readyFactory.solve(specialProb);
        assertEquals("FEASIBLE", autoSpecial.status(), autoSpecial.message());
        assertEquals("cutkernel-irregular", autoSpecial.engine());
        assertNull(autoSpecial.fallbackReason());

        NestingProblem explicitPackingSpecial = new NestingProblem(
                "1", "mm", curtainWithHolesMat, specialProb.parts(), specialProb.process(),
                "packingsolver-irregular", 3
        );
        NestingResult explicitRerouted = readyFactory.solve(explicitPackingSpecial, true);
        assertEquals("FEASIBLE", explicitRerouted.status(), explicitRerouted.message());
        assertEquals("cutkernel-irregular", explicitRerouted.engine());
        assertEquals("packingsolver-irregular", explicitRerouted.requestedEngine());
        assertNotNull(explicitRerouted.fallbackReason());
        assertEquals(3, cutKernelCalls.get());
        assertEquals(0, packingIrregCalls.get());

        // 无特殊约束显式指定 packingsolver-irregular 仍照常命中
        NestingProblem explicitPackingPlain = new NestingProblem(
                "1", "mm", simpleProb.material(), simpleProb.parts(), simpleProb.process(),
                "packingsolver-irregular", 3
        );
        NestingResult plainPacking = readyFactory.solve(explicitPackingPlain, true);
        assertEquals("FEASIBLE", plainPacking.status());
        assertEquals("packingsolver-irregular", plainPacking.engine());
        assertEquals(1, packingIrregCalls.get());
    }

    @Test
    void realNativeExecutableSmokeTestIfPresent() {
        Path exe = Path.of("data/solver/cutkernel_irregular.exe");
        Assumptions.assumeTrue(Files.isRegularFile(exe) && Files.isExecutable(exe),
                "跳过真机烟测：未检测到 data/solver/cutkernel_irregular.exe");

        CutKernelIrregularEngine engine = new CutKernelIrregularEngine();
        ReflectionTestUtils.setField(engine, "solverPath", exe.toString());
        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 800), List.of(), false),
                List.of(new Part(1, "L1", lShapeWithHole(), 2, true)),
                contourProcess("left-top", 4.0, 0.0),
                "cutkernel-irregular", 3
        );
        EngineResult res = engine.solve(prob);
        assertTrue(res.isSuccess(), "真实原生异形内核协议往返不得失败: " + res.getMessage());
        assertNull(PolygonResultValidator.validate(prob, res), "真实原生异形内核输出必须通过独立终检");
    }

    @Test
    void protocolThreadsAndLinuxMemoryGuardFollowActiveConcurrency() {
        CutKernelIrregularEngine.buildProtocolJson(
                new NestingProblem("1", "mm",
                        new Material("m1", Shape.rectangle(1000, 800), List.of(), false),
                        List.of(new Part(1, "R1", Shape.rectangle(200, 200), 1, false)),
                        contourProcess("left-top", 0.0, 0.0), "cutkernel-irregular", 3),
                List.of(new Part(1, "R1", Shape.rectangle(200, 200), 1, false)),
                "KNAPSACK",
                2
        );
        String json2 = CutKernelIrregularEngine.buildProtocolJson(
                new NestingProblem("1", "mm",
                        new Material("m1", Shape.rectangle(1000, 800), List.of(), false),
                        List.of(new Part(1, "R1", Shape.rectangle(200, 200), 1, false)),
                        contourProcess("left-top", 0.0, 0.0), "cutkernel-irregular", 3),
                List.of(new Part(1, "R1", Shape.rectangle(200, 200), 1, false)),
                "STRIP_COMPACT",
                2
        );
        assertEquals(2, JSON.readTree(json2).get("threads").asInt());

        List<String> linuxCmd = CutKernelGuillotineEngine.buildNativeCommand(
                "data/solver/cutkernel_irregular", tempDir.resolve("in.json"), tempDir.resolve("out.json"), 512, "Linux");
        assertEquals("/bin/sh", linuxCmd.get(0));
        assertTrue(linuxCmd.get(2).contains("ulimit -v \"$1\""));
        assertEquals(Long.toString(512L * 1024L), linuxCmd.get(4));
    }

    @Test
    void buildProtocolJsonMapsConstraintPackAndKitPrimitives() throws Exception {
        ConstraintPack pack = new ConstraintPack("sheet-metal-custom", "钣金定制", 5.5, 6.5, 7.5, 8.5, 2.5, 1600L, true);
        Material mat = new Material("m-metal", Shape.rectangle(1500, 1200), List.of(), false);
        Part p1 = new Part(1, "L件", lShapeWithHole(), 2, false, true,
                new PartRule("MAIN", false, null, null, null, null, "G_VELVET", "KIT_PAIR", 2));
        Part p2 = new Part(2, "普通件", Shape.rectangle(200, 150), 1, true, null, null);
        NestingProblem prob = new NestingProblem(
                "1", "mm", mat, List.of(p1, p2),
                contourProcess("left-top", 3.0, 1.5),
                "cutkernel-irregular", 5, pack
        );

        try (var scope = IncumbentStreamContext.bind((elapsed, placed, usedLen, util) -> {})) {
            JsonNode streamedRoot = JSON.readTree(
                    CutKernelIrregularEngine.buildProtocolJson(prob, prob.parts(), "KNAPSACK", 2));
            assertTrue(streamedRoot.get("streamIncumbents").asBoolean());
            assertEquals(1600L, streamedRoot.get("stagnationMs").asLong());
            assertEquals(2.5, streamedRoot.get("commonEdgeBonus").asDouble(), 1e-6);
            assertEquals(5.5, streamedRoot.get("trimLeft").asDouble(), 1e-6);
            assertEquals(6.5, streamedRoot.get("trimRight").asDouble(), 1e-6);
            assertEquals(7.5, streamedRoot.get("trimTop").asDouble(), 1e-6);
            assertEquals(8.5, streamedRoot.get("trimBottom").asDouble(), 1e-6);

            JsonNode it0 = streamedRoot.get("itemTypes").get(0);
            assertEquals("G_VELVET", it0.get("orientationGroupId").asText());
            assertEquals("KIT_PAIR", it0.get("kitGroupId").asText());
            assertEquals(2, it0.get("kitRatio").asInt());

            JsonNode it1 = streamedRoot.get("itemTypes").get(1);
            assertEquals("", it1.get("orientationGroupId").asText());
            assertEquals("", it1.get("kitGroupId").asText());
            assertEquals(1, it1.get("kitRatio").asInt());
        }

        JsonNode noStreamRoot = JSON.readTree(
                CutKernelIrregularEngine.buildProtocolJson(prob, prob.parts(), "KNAPSACK", 2));
        assertFalse(noStreamRoot.get("streamIncumbents").asBoolean());
        assertEquals(0.0, noStreamRoot.get("leadInMm").asDouble(), 1e-6);
        assertEquals(0.0, noStreamRoot.get("thermalSpreadRadiusMm").asDouble(), 1e-6);
        assertEquals(0.0, noStreamRoot.get("thermalPenaltyWeight").asDouble(), 1e-6);
        assertEquals(0.0, noStreamRoot.get("microJointMinEdgeMm").asDouble(), 1e-6);

        NestingProblem sheetMetalProb = new NestingProblem(
                "1", "mm", mat, List.of(p2),
                contourProcess("left-top", 3.0, 1.5),
                "cutkernel-irregular", 5, ConstraintPack.sheetMetal()
        );
        JsonNode laserRoot = JSON.readTree(
                CutKernelIrregularEngine.buildProtocolJson(sheetMetalProb, sheetMetalProb.parts(), "KNAPSACK", 2));
        assertEquals(3.0, laserRoot.get("leadInMm").asDouble(), 1e-6);
        assertEquals(40.0, laserRoot.get("thermalSpreadRadiusMm").asDouble(), 1e-6);
        assertEquals(1.0, laserRoot.get("thermalPenaltyWeight").asDouble(), 1e-6);
        assertEquals(0.0, laserRoot.get("microJointMinEdgeMm").asDouble(), 1e-6);

        CutKernelIrregularEngine engine = new CutKernelIrregularEngine();
        String laserResp = """
                {
                  "schemaVersion": "1",
                  "status": "FEASIBLE",
                  "elapsedMs": 33,
                  "exploredStates": 21,
                  "sanitizedPartsCount": 0,
                  "usedLengthMm": 150.0,
                  "leadInValidCount": 1,
                  "leadInBlockedCount": 0,
                  "thermalHotspotCount": 0,
                  "message": "done",
                  "placements": [{"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 0}]
                }
                """;
        EngineResult parsedLaser = engine.parseResponse(laserResp, sheetMetalProb, sheetMetalProb.parts());
        assertTrue(parsedLaser.isSuccess());
        assertTrue(parsedLaser.getMessage().contains("done"));
        assertTrue(parsedLaser.getMessage().contains("引入线有效=1"));
        assertEquals(1, parsedLaser.getLeadInValidCount());
        assertEquals(0, parsedLaser.getLeadInBlockedCount());
        assertEquals(0, parsedLaser.getThermalHotspotCount());
        assertNull(PolygonResultValidator.validate(sheetMetalProb, parsedLaser));

        NestingProblem garmentProb = new NestingProblem(
                "1", "mm", mat, List.of(p2),
                contourProcess("left-top", 3.0, 1.5),
                "cutkernel-irregular", 5, ConstraintPack.garment()
        );
        String nonLaserResp = """
                {
                  "schemaVersion": "1",
                  "status": "FEASIBLE",
                  "elapsedMs": 18,
                  "exploredStates": 12,
                  "sanitizedPartsCount": 0,
                  "usedLengthMm": 150.0,
                  "leadInValidCount": 0,
                  "leadInBlockedCount": 0,
                  "thermalHotspotCount": 0,
                  "message": "done",
                  "placements": [{"typeId": 0, "x": 10.0, "y": 10.0, "angleDeg": 0}]
                }
                """;
        EngineResult parsedGarment = engine.parseResponse(nonLaserResp, garmentProb, garmentProb.parts());
        assertTrue(parsedGarment.isSuccess());
        assertNull(parsedGarment.getLeadInValidCount(), "非激光场景全0计数不应透传为激光统计");
        assertNull(parsedGarment.getLeadInBlockedCount());
        assertNull(parsedGarment.getThermalHotspotCount());
        assertFalse(parsedGarment.getMessage().contains("引入线"));
    }

    @Test
    void solverFactoryPropagatesProcessDiagnosticsAndOmitsWhenAbsent() throws Exception {
        Material mat = new Material("m-diag", Shape.rectangle(1500, 1200), List.of(), false);
        Part p1 = new Part(1, "激光件", Shape.rectangle(200, 150), 1, false);
        NestingProblem sheetMetalProb = new NestingProblem(
                "1", "mm", mat, List.of(p1),
                contourProcess("left-top", 3.0, 1.5),
                "cutkernel-irregular", 5, ConstraintPack.sheetMetal()
        );
        NestingProblem plainProb = new NestingProblem(
                "1", "mm", mat, List.of(p1),
                contourProcess("left-top", 3.0, 1.5),
                "cutkernel-irregular", 5
        );

        ICutSolverEngine stubEngine = new ICutSolverEngine() {
            @Override public String getEngineType() { return "cutkernel-irregular"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("cutkernel-irregular", "1", List.of("RECTANGLE", "POLYGON"),
                        List.of("CONTOUR"), List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                EngineResult r = new EngineResult();
                r.setSuccess(true);
                r.setMessage("ok");
                r.setPlacements(List.of(new NestingResult.Placement(
                        1, p.parts().get(0).id(), p.parts().get(0).name(), 10.0, 10.0, p.parts().get(0).shape(), 0)));
                if (p.constraintPack() != null && p.constraintPack().leadInMm() > 0.0) {
                    r.setLeadInValidCount(3);
                    r.setLeadInBlockedCount(1);
                    r.setThermalHotspotCount(2);
                }
                return r;
            }
        };

        SolverFactory factory = new SolverFactory(List.of(stubEngine));

        NestingResult laserResult = factory.solve(sheetMetalProb);
        assertEquals("FEASIBLE", laserResult.status());
        assertNotNull(laserResult.processDiagnostics());
        assertEquals(3, laserResult.processDiagnostics().leadInValidCount());
        assertEquals(1, laserResult.processDiagnostics().leadInBlockedCount());
        assertEquals(2, laserResult.processDiagnostics().thermalHotspotCount());
        JsonNode laserJson = JSON.readTree(JSON.writeValueAsString(laserResult));
        assertTrue(laserJson.has("processDiagnostics"));
        assertEquals(3, laserJson.get("processDiagnostics").get("leadInValidCount").asInt());
        assertEquals(1, laserJson.get("processDiagnostics").get("leadInBlockedCount").asInt());
        assertEquals(2, laserJson.get("processDiagnostics").get("thermalHotspotCount").asInt());

        NestingResult plainResult = factory.solve(plainProb);
        assertEquals("FEASIBLE", plainResult.status());
        assertNull(plainResult.processDiagnostics());
        JsonNode plainJson = JSON.readTree(JSON.writeValueAsString(plainResult));
        assertFalse(plainJson.has("processDiagnostics"), "无激光工艺统计时不应输出 processDiagnostics 字段");

        NestingResult failed = NestingResult.failure("FAILED", "err", "cutkernel-irregular", 12L);
        assertNull(failed.processDiagnostics());
    }

    @Test
    void freeRotation36TightHeight360PassesPolygonValidator() {
        CutKernelIrregularEngine engine = new CutKernelIrregularEngine();
        Assumptions.assumeTrue(engine.isAvailable(), "cutkernel_irregular.exe 不可用时跳过");
        List<Integer> angles36 = java.util.stream.IntStream.range(0, 36).map(i -> i * 10).boxed().toList();
        PartRule rule36 = new PartRule(null, null, null, null, angles36);
        Shape tri = new Shape("POLYGON", 220, 130,
                List.of(new Point(0, 0), new Point(220, 0), new Point(70, 130)), List.of());
        Shape lShape = new Shape("POLYGON", 180, 150,
                List.of(new Point(0, 0), new Point(180, 0), new Point(180, 60),
                        new Point(60, 60), new Point(60, 150), new Point(0, 150)), List.of());
        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new Material("FREE36-H360", Shape.rectangle(800, 360), List.of(), false),
                List.of(
                        new Part(1, "Tri", tri, 8, true, null, rule36),
                        new Part(2, "L-Shape", lShape, 6, true, null, rule36)
                ),
                contourProcess("left-top", 0.0, 0.0),
                "cutkernel-irregular", 3
        );
        SolverFactory factory = new SolverFactory(List.of(engine), true);
        NestingResult res = factory.solve(prob);
        assertTrue(res.feasible(), "36角自由旋转紧约束 800x360 必须通过 Java 多边形终检: " + res.message());
        assertEquals(14, res.placements().size(), "应排满全部 14 件异形裁片");
    }
}
