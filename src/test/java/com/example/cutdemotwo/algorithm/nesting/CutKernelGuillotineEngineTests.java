package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Exclusion;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.FabricRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Material;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.PartRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Process;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CutKernelGuillotineEngineTests {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    private CutKernelGuillotineEngine missingEngine() {
        CutKernelGuillotineEngine engine = new CutKernelGuillotineEngine();
        ReflectionTestUtils.setField(engine, "solverPath", tempDir.resolve("missing-cutkernel.exe").toString());
        return engine;
    }

    @Test
    void missingExecutableReportsUnavailableAndDeclaredCapabilities() {
        CutKernelGuillotineEngine engine = missingEngine();
        assertEquals("cutkernel-guillotine", engine.getEngineType());
        assertFalse(engine.isAvailable());

        EngineCapabilities caps = engine.capabilities();
        assertEquals("cutkernel-guillotine", caps.id());
        assertEquals("1", caps.version());
        assertEquals(List.of("RECTANGLE"), caps.shapes());
        assertEquals(List.of("GUILLOTINE"), caps.modes());
        assertEquals(List.of("MAXIMIZE_PIECE_AREA"), caps.objectives());
        assertEquals(0.1, caps.coordinateResolutionMm(), 1e-9);
        assertFalse(caps.available());

        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 600), List.of(), false),
                List.of(new Part(1, "P1", Shape.rectangle(400, 300), 1, false)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 0, "MAXIMIZE_PIECE_AREA"),
                "cutkernel-guillotine",
                2
        );
        EngineResult res = engine.solve(prob);
        assertFalse(res.isSuccess());
        assertEquals("UNAVAILABLE", res.getFailureStatus());
    }

    @Test
    void buildProtocolJsonMapsOriginSelvedgeKerfDefectsAndPatternRepeat() throws Exception {
        FabricRule fabricRule = new FabricRule(30.0, 20.0, true, 400.0, 40.0, 250.0, 15.0);
        Material mat = new Material(
                "m-curtain",
                Shape.rectangle(1000, 800),
                List.of(
                        new Exclusion(10, 100.03, 120.0, Shape.rectangle(50.0, 40.0), 10.0, 1, "ALLOW_AUXILIARY"),
                        new Exclusion(20, 600.0, 300.0, Shape.rectangle(80.0, 60.0), 10.0, 3, "MUST_AVOID")
                ),
                false,
                fabricRule
        );
        Part mainPart = new Part(
                1, "主片", Shape.rectangle(300, 200), 2, true, null,
                new PartRule("MAIN", true, 20.0, 1.5, null, 10.0, "G1")
        );
        Part auxPart = new Part(
                2, "辅片", Shape.rectangle(150, 100), 3, true, null,
                new PartRule("AUXILIARY", false, null, null)
        );
        Process process = new Process(
                "GUILLOTINE", "SHEET", "right-bottom", "horizontal",
                25.0, 100.0, 150.0, 3.0, "MAXIMIZE_PIECE_AREA", 5.0, 3
        );
        NestingProblem req = new NestingProblem("1", "mm", mat, List.of(mainPart, auxPart), process, "cutkernel-guillotine", 5);

        String raw = CutKernelGuillotineEngine.buildProtocolJson(req, req.parts());
        JsonNode root = JSON.readTree(raw);

        assertEquals("1", root.get("schemaVersion").asText());
        assertEquals(4600L, root.get("timeLimitMs").asLong());
        assertEquals(CutKernelGuillotineEngine.nativeTimeLimitMs(5), root.get("timeLimitMs").asLong());
        int threads = root.get("threads").asInt();
        assertTrue(threads >= 1 && threads <= 6, "threads 应在 1..6 之间: " + threads);
        assertEquals(10000L, root.get("rollW").asLong());
        assertEquals(7750L, root.get("rollH").asLong());
        assertTrue(root.get("horizontalFirst").asBoolean());
        assertFalse(root.get("continuesAfterRegion").asBoolean());
        assertTrue(root.get("rightOrigin").asBoolean());
        assertTrue(root.get("mirrorY").asBoolean());
        assertEquals(250L, root.get("trimStart").asLong());
        assertEquals(8000L, root.get("physicalRollH").asLong());
        assertEquals(30L, root.get("kerf").asLong());
        assertEquals(50L, root.get("pieceGap").asLong());
        assertEquals(3, root.get("maxStages").asInt());
        assertEquals(1000L, root.get("minReusableW").asLong());
        assertEquals(1500L, root.get("minReusableH").asLong());

        // 瑕疵 10 物理 safeX=[90.03, 160.03], safeY=[110, 170]
        // right-bottom + trimStart=25: localX=[839.97, 909.97] -> 保守外扩 [8399, 9100] (w=701)
        // localY = 800 - 170 - 25 = 605 .. 665 -> [6050, 6650] (h=600)
        JsonNode d0 = root.get("defects").get(0);
        assertEquals(10, d0.get("id").asInt());
        assertEquals(8399L, d0.get("x").asLong());
        assertEquals(6050L, d0.get("y").asLong());
        assertEquals(701L, d0.get("w").asLong());
        assertEquals(600L, d0.get("h").asLong());

        JsonNode itMain = root.get("itemTypes").get(0);
        assertEquals(0, itMain.get("typeId").asInt());
        assertEquals(3000L, itMain.get("w").asLong());
        assertEquals(2000L, itMain.get("h").asLong());
        assertEquals(2, itMain.get("qty").asInt());
        assertFalse(itMain.get("allowRotation").asBoolean(), "同组倒顺毛直刀模式必须禁止 90° 旋转");
        // rightOrigin=true, physBounds=[30, 980] -> local [20, 970] -> [200, 9700]
        assertEquals(200L, itMain.get("minX").asLong());
        assertEquals(9700L, itMain.get("maxX").asLong());
        assertTrue(itMain.get("useExplicitHardDefects").asBoolean());
        assertEquals(2, itMain.get("hardDefectIds").size());
        assertTrue(itMain.get("patternMatchX").asBoolean());
        assertTrue(itMain.get("patternMatchY").asBoolean());
        assertEquals(2500L, itMain.get("patternPeriodX").asLong());
        assertEquals(4000L, itMain.get("patternPeriodY").asLong());
        assertEquals(150L, itMain.get("patternPhaseX").asLong());
        assertEquals(400L, itMain.get("patternPhaseY").asLong());
        assertEquals(100L, itMain.get("patternAnchorX0").asLong());
        assertEquals(200L, itMain.get("patternAnchorY0").asLong());
        // 90° 锚点：(h - ay, ax) = (200 - 20, 10) = (180, 10)
        assertEquals(1800L, itMain.get("patternAnchorX90").asLong());
        assertEquals(100L, itMain.get("patternAnchorY90").asLong());
        assertEquals(15L, itMain.get("patternTolerance").asLong());

        JsonNode itAux = root.get("itemTypes").get(1);
        assertTrue(itAux.get("allowRotation").asBoolean());
        assertEquals(0L, itAux.get("minX").asLong());
        assertEquals(10000L, itAux.get("maxX").asLong());
        assertTrue(itAux.get("useExplicitHardDefects").asBoolean());
        assertEquals(1, itAux.get("hardDefectIds").size());
        assertEquals(20, itAux.get("hardDefectIds").get(0).asInt());
    }

    @Test
    void parseResponseMapsPhysicalCoordinatesFiltersOverlappingRemnantAndPassesValidator() throws Exception {
        CutKernelGuillotineEngine engine = new CutKernelGuillotineEngine();
        Material mat = new Material("sheet-1", Shape.rectangle(1000, 620), List.of(), false);
        Part p1 = new Part(10, "帘身", Shape.rectangle(400, 300), 2, false);
        Process process = new Process(
                "GUILLOTINE", "SHEET", "right-bottom", "horizontal",
                20.0, 150.0, 150.0, 4.0, "MAXIMIZE_PIECE_AREA", 0.0, 3
        );
        NestingProblem req = new NestingProblem("1", "mm", mat, List.of(p1), process, "cutkernel-guillotine", 5);

        // activeL = 600mm (6000 units), right-bottom:
        // piece 0 at local (0, 0, 400, 300) -> physX = 1000 - 400 = 600, physY = 620 - 300 - 20 = 300
        // piece 1 at local (404, 0, 400, 300) -> physX = 1000 - 404 - 400 = 196, physY = 300 (gap = 4mm = kerf)
        // cut 1: horizontal at local y=302mm (3020 units, mid of kerf), stage=1 -> physY = 620 - 302 - 20 = 298
        // cut 2: vertical at local x=402mm (4020 units, mid of kerf), y=0..300mm, stage=2 -> physX = 1000 - 402 = 598
        // remnant 1 (valid): local (0, 304, 1000, 296) -> physX=0, physY=620 - 600 - 20 = 0, w=1000, h=296
        // remnant 2 (bad overlapping with piece 0): local (0, 0, 200, 200) -> must be filtered out!
        String responseJson = """
                {
                  "schemaVersion": "1",
                  "status": "FEASIBLE",
                  "elapsedMs": 120,
                  "exploredNodes": 64,
                  "beamWidthReached": 8,
                  "message": "ok",
                  "pieces": [
                    {"typeId": 0, "x": 0, "y": 0, "w": 4000, "h": 3000, "rotated": false},
                    {"typeId": 0, "x": 4040, "y": 0, "w": 4000, "h": 3000, "rotated": false}
                  ],
                  "cuts": [
                    {"horizontal": true, "pos": 3020, "start": 0, "end": 10000, "stage": 1},
                    {"horizontal": false, "pos": 4020, "start": 0, "end": 3000, "stage": 2}
                  ],
                  "remnants": [
                    {"x": 0, "y": 3040, "w": 10000, "h": 2960},
                    {"x": 0, "y": 0, "w": 2000, "h": 2000}
                  ]
                }
                """;

        EngineResult result = engine.parseResponse(responseJson, req, req.parts());
        assertTrue(result.isSuccess());
        assertEquals(2, result.getPieces().size());
        assertEquals(600.0, result.getPieces().get(0).getX(), 1e-6);
        assertEquals(300.0, result.getPieces().get(0).getY(), 1e-6);
        assertEquals(196.0, result.getPieces().get(1).getX(), 1e-6);
        assertEquals(300.0, result.getPieces().get(1).getY(), 1e-6);

        // TRIM-01 + valid REM-SUB-02（重叠坏料头必须被过滤掉）
        assertEquals(2, result.getRemnants().size());
        assertEquals("TRIM-01", result.getRemnants().get(0).getId());
        assertEquals("REM-SUB-02", result.getRemnants().get(1).getId());
        assertEquals(0.0, result.getRemnants().get(1).getY(), 1e-6);

        assertNull(RectangularResultValidator.validate(req, result), "映射后结果必须通过独立矩形几何与工艺校验");
    }

    @Test
    void solverFactoryPrefersCutKernelWhenAvailableAndFallsBackWhenMissing() {
        ICutSolverEngine javaGuillotine = new JavaGuillotineSolverEngine();

        // 1. cutkernel-guillotine 不可用时：auto 无约束走 packingsolver（再 fallback javaguillotine），有约束走 javaguillotine
        SolverFactory unavailableFactory = new SolverFactory(List.of(missingEngine(), javaGuillotine));
        assertEquals("javaguillotine", unavailableFactory.fallbackFor("cutkernel-guillotine"));

        NestingProblem plainProb = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 600), List.of(), false),
                List.of(new Part(1, "P1", Shape.rectangle(400, 300), 2, false)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 0, "MAXIMIZE_PIECE_AREA"),
                "cutkernel-guillotine", 2
        );
        NestingResult fallbackRes = unavailableFactory.solve(plainProb, true);
        assertEquals("FEASIBLE", fallbackRes.status());
        assertEquals("javaguillotine", fallbackRes.engine());
        assertNotNull(fallbackRes.fallbackReason());

        NestingResult strictUnavailable = unavailableFactory.solve(plainProb, false);
        assertEquals("UNAVAILABLE", strictUnavailable.status());

        // 2. cutkernel-guillotine 可用时：auto（无论常规还是带窗帘/刀缝/阶数约束）首选 cutkernel-guillotine
        AtomicInteger cutKernelCalls = new AtomicInteger();
        AtomicInteger nativePackingCalls = new AtomicInteger();
        ICutSolverEngine readyCutKernel = new ICutSolverEngine() {
            @Override public String getEngineType() { return "cutkernel-guillotine"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("cutkernel-guillotine", "1", List.of("RECTANGLE"),
                        List.of("GUILLOTINE"), List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                cutKernelCalls.incrementAndGet();
                return javaGuillotine.solve(p);
            }
        };
        ICutSolverEngine readyPackingSolver = new ICutSolverEngine() {
            @Override public String getEngineType() { return "packingsolver"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("packingsolver", "2", List.of("RECTANGLE"),
                        List.of("GUILLOTINE"), List.of("MAXIMIZE_PIECE_AREA"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                nativePackingCalls.incrementAndGet();
                return javaGuillotine.solve(p);
            }
        };

        SolverFactory readyFactory = new SolverFactory(List.of(readyCutKernel, readyPackingSolver, javaGuillotine));
        NestingProblem autoPlain = new NestingProblem(
                "1", "mm",
                plainProb.material(), plainProb.parts(), plainProb.process(), "auto", 2
        );
        NestingResult resPlain = readyFactory.solve(autoPlain);
        assertEquals("FEASIBLE", resPlain.status());
        assertEquals("cutkernel-guillotine", resPlain.engine());
        assertNull(resPlain.fallbackReason());

        Material curtainMat = new Material(
                "m-curtain", Shape.rectangle(1000, 800), List.of(), false,
                new FabricRule(30.0, 20.0, false, null, null)
        );
        NestingProblem autoCurtain = new NestingProblem(
                "1", "mm",
                curtainMat,
                List.of(new Part(1, "主片", Shape.rectangle(800, 300), 2, false)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 2.0, "MAXIMIZE_PIECE_AREA", 4.0, 3),
                "auto", 2
        );
        NestingResult resCurtain = readyFactory.solve(autoCurtain);
        assertEquals("FEASIBLE", resCurtain.status());
        assertEquals("cutkernel-guillotine", resCurtain.engine());
        assertNull(resCurtain.fallbackReason());

        // 显式请求 packingsolver 且带特殊约束时，优先跳过 packingsolver 并路由至就绪的 cutkernel-guillotine
        NestingProblem explicitPackingCurtain = new NestingProblem(
                "1", "mm", curtainMat, autoCurtain.parts(), autoCurtain.process(), "packingsolver", 2
        );
        NestingResult resExplicitSkip = readyFactory.solve(explicitPackingCurtain, true);
        assertEquals("FEASIBLE", resExplicitSkip.status());
        assertEquals("cutkernel-guillotine", resExplicitSkip.engine());
        assertEquals("packingsolver", resExplicitSkip.requestedEngine());
        assertNotNull(resExplicitSkip.fallbackReason());
        assertEquals(3, cutKernelCalls.get());
        assertEquals(0, nativePackingCalls.get());
    }

    @Test
    void realNativeExecutableSmokeTestIfPresent() {
        Path exe = Path.of("data/solver/cutkernel_guillotine.exe");
        Assumptions.assumeTrue(Files.isRegularFile(exe) && Files.isExecutable(exe),
                "跳过真机烟测：未检测到 data/solver/cutkernel_guillotine.exe");

        CutKernelGuillotineEngine engine = new CutKernelGuillotineEngine();
        ReflectionTestUtils.setField(engine, "solverPath", exe.toString());
        NestingProblem prob = new NestingProblem(
                "1", "mm",
                new Material("m1", Shape.rectangle(1000, 600), List.of(), false),
                List.of(new Part(1, "P1", Shape.rectangle(400, 300), 2, false)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 0, "MAXIMIZE_PIECE_AREA"),
                "cutkernel-guillotine", 2
        );
        EngineResult res = engine.solve(prob);
        assertTrue(res.isSuccess(), "真实原生可执行文件协议往返不得失败: " + res.getMessage());
    }

    @Test
    void nativeBudgetMemoryGuardConcurrencyPermitAndThreadScaling() throws Exception {
        assertEquals(820L, CutKernelGuillotineEngine.nativeTimeLimitMs(1));
        assertEquals(4600L, CutKernelGuillotineEngine.nativeTimeLimitMs(5));
        assertEquals(19550L, CutKernelGuillotineEngine.nativeTimeLimitMs(20));

        assertEquals(6, CutKernelGuillotineEngine.resolveThreads(1, 8));
        assertEquals(3, CutKernelGuillotineEngine.resolveThreads(2, 8));
        assertEquals(2, CutKernelGuillotineEngine.resolveThreads(3, 8));
        assertEquals(1, CutKernelGuillotineEngine.resolveThreads(5, 8));
        assertEquals(2, CutKernelGuillotineEngine.resolveThreads(1, 2));
        assertEquals(6, CutKernelGuillotineEngine.resolveThreads(1, 16));
        assertEquals(3, CutKernelGuillotineEngine.resolveThreads(4, 16));

        Path inFile = tempDir.resolve("in.json");
        Path outFile = tempDir.resolve("out.json");
        List<String> linuxCmd = CutKernelGuillotineEngine.buildNativeCommand(
                "data/solver/cutkernel_guillotine", inFile, outFile, 256, "Linux");
        assertEquals("/bin/sh", linuxCmd.get(0));
        assertTrue(linuxCmd.get(2).contains("ulimit -v \"$1\""));
        assertEquals(Long.toString(256L * 1024L), linuxCmd.get(4));

        List<String> clampedLow = CutKernelGuillotineEngine.buildNativeCommand(
                "data/solver/cutkernel_guillotine", inFile, outFile, 32, "Linux");
        assertEquals(Long.toString(128L * 1024L), clampedLow.get(4));

        List<String> winCmd = CutKernelGuillotineEngine.buildNativeCommand(
                "data/solver/cutkernel_guillotine.exe", inFile, outFile, 256, "Windows 11");
        assertEquals("--input", winCmd.get(1));

        var ref = new java.util.concurrent.atomic.AtomicReference<CutKernelGuillotineEngine.PermitPool>();
        var sem = CutKernelGuillotineEngine.resolvePermitSemaphore(1, ref);
        assertTrue(CutKernelGuillotineEngine.acquirePermit(sem, 200L));
        assertFalse(CutKernelGuillotineEngine.acquirePermit(sem, 100L), "并发上限为 1 时第二个许可必须阻塞超时");
        sem.release();
        assertTrue(CutKernelGuillotineEngine.acquirePermit(sem, 200L));
        sem.release();
    }

    @Test
    void buildProtocolJsonMapsConstraintPackAndKitPrimitivesAndMirrorsFourSideTrim() throws Exception {
        ConstraintPack pack = new ConstraintPack("board-custom", "定制板材", 12.0, 18.0, 15.0, 22.0, 1.75, 1350L, true);
        Material mat = new Material("m-board", Shape.rectangle(1200, 2400), List.of(), false);
        Part p1 = new Part(1, "门扇A", Shape.rectangle(400, 600), 2, false, null,
                new PartRule("MAIN", false, null, null, null, null, "G_NAP", "KIT_DOOR", 2));
        Part p2 = new Part(2, "普通件", Shape.rectangle(300, 400), 1, true, null, null);
        Process leftTopProc = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal",
                25.0, 100.0, 100.0, 2.0, "MAXIMIZE_PIECE_AREA", 0.0, 3);
        NestingProblem leftTopReq = new NestingProblem("1", "mm", mat, List.of(p1, p2),
                leftTopProc, "cutkernel-guillotine", 5, pack);

        JsonNode noStreamRoot;
        try (var scope = IncumbentStreamContext.bind((elapsed, placed, usedLen, util) -> {})) {
            JsonNode streamedRoot = JSON.readTree(CutKernelGuillotineEngine.buildProtocolJson(leftTopReq, leftTopReq.parts(), 2));
            assertTrue(streamedRoot.get("streamIncumbents").asBoolean());
            assertEquals(1350L, streamedRoot.get("stagnationMs").asLong());
            assertEquals(1.75, streamedRoot.get("commonEdgeBonus").asDouble(), 1e-6);
            assertEquals(120L, streamedRoot.get("trimLeft").asLong());
            assertEquals(180L, streamedRoot.get("trimRight").asLong());
            assertEquals(150L, streamedRoot.get("trimTop").asLong());
            assertEquals(220L, streamedRoot.get("trimBottom").asLong());
            assertEquals(250L, streamedRoot.get("trimStart").asLong());
            assertEquals(23750L, streamedRoot.get("rollH").asLong());

            JsonNode it0 = streamedRoot.get("itemTypes").get(0);
            assertEquals("G_NAP", it0.get("orientationGroupId").asText());
            assertEquals("KIT_DOOR", it0.get("kitGroupId").asText());
            assertEquals(2, it0.get("kitRatio").asInt());

            JsonNode it1 = streamedRoot.get("itemTypes").get(1);
            assertEquals("", it1.get("orientationGroupId").asText());
            assertEquals("", it1.get("kitGroupId").asText());
            assertEquals(1, it1.get("kitRatio").asInt());
        }
        noStreamRoot = JSON.readTree(CutKernelGuillotineEngine.buildProtocolJson(leftTopReq, leftTopReq.parts(), 2));
        assertFalse(noStreamRoot.get("streamIncumbents").asBoolean());

        // right-bottom 镜像下，局部四边修边必须对应反转
        Process rightBottomProc = new Process("GUILLOTINE", "SHEET", "right-bottom", "horizontal",
                25.0, 100.0, 100.0, 2.0, "MAXIMIZE_PIECE_AREA", 0.0, 3);
        NestingProblem rightBottomReq = new NestingProblem("1", "mm", mat, List.of(p1),
                rightBottomProc, "cutkernel-guillotine", 5, pack);
        JsonNode rbRoot = JSON.readTree(CutKernelGuillotineEngine.buildProtocolJson(rightBottomReq, rightBottomReq.parts(), 2));
        assertEquals(180L, rbRoot.get("trimLeft").asLong());
        assertEquals(120L, rbRoot.get("trimRight").asLong());
        assertEquals(220L, rbRoot.get("trimTop").asLong());
        assertEquals(150L, rbRoot.get("trimBottom").asLong());
    }

    @Test
    void edgeBandingRightBottomMirrorsAndPassesValidatorAndMultiBinProtocolMapsBins() throws Exception {
        CutKernelGuillotineEngine engine = new CutKernelGuillotineEngine();
        ConstraintPack boardPack = ConstraintPack.board(); // enforceWoodGrain=true, edgeBandingAllowanceMm=1.0
        Material mat = new Material("sheet-rb", Shape.rectangle(1000, 620), List.of(), false);
        Part p1 = new Part(1, "门板", Shape.rectangle(400, 300), 1, true);
        Process rightBottom = new Process(
                "GUILLOTINE", "SHEET", "right-bottom", "horizontal",
                20.0, 100.0, 100.0, 0.0, "MAXIMIZE_PIECE_AREA"
        );
        NestingProblem req = new NestingProblem("1", "mm", mat, List.of(p1), rightBottom, "cutkernel-guillotine", 3, boardPack);

        JsonNode built = JSON.readTree(CutKernelGuillotineEngine.buildProtocolJson(req, req.parts(), 1));
        assertFalse(built.get("itemTypes").get(0).get("allowRotation").asBoolean());
        assertEquals(4020L, built.get("itemTypes").get(0).get("w").asLong());
        assertEquals(3020L, built.get("itemTypes").get(0).get("h").asLong());

        // activeL=600mm, local (100,100,402,302) -> net local (101,101,400,300)
        // right-bottom: physX = 1000 - 101 - 400 = 499, physY = 620 - 101 - 300 - 20 = 199 (符合 board 四边 10mm 修边安全区)
        String respJson = """
                {
                  "schemaVersion": "1",
                  "status": "FEASIBLE",
                  "elapsedMs": 15,
                  "exploredNodes": 8,
                  "beamWidthReached": 2,
                  "message": "ok",
                  "pieces": [
                    {"typeId": 0, "x": 1000, "y": 1000, "w": 4020, "h": 3020, "rotated": false}
                  ],
                  "cuts": [
                    {"horizontal": true, "pos": 1000, "start": 0, "end": 10000, "stage": 1},
                    {"horizontal": true, "pos": 4020, "start": 0, "end": 10000, "stage": 1},
                    {"horizontal": false, "pos": 1000, "start": 1000, "end": 4020, "stage": 2},
                    {"horizontal": false, "pos": 5020, "start": 1000, "end": 4020, "stage": 2}
                  ],
                  "remnants": [
                    {"x": 0, "y": 4020, "w": 10000, "h": 1980}
                  ]
                }
                """;
        EngineResult result = engine.parseResponse(respJson, req, req.parts());
        assertTrue(result.isSuccess());
        assertEquals(1, result.getPieces().size());
        assertEquals(499.0, result.getPieces().get(0).getX(), 1e-6);
        assertEquals(199.0, result.getPieces().get(0).getY(), 1e-6);
        assertEquals(400.0, result.getPieces().get(0).getW(), 1e-6);
        assertEquals(300.0, result.getPieces().get(0).getL(), 1e-6);
        assertNull(RectangularResultValidator.validate(req, result));

        // 多板协议与响应转换测试（含布边与瑕疵裁剪、余料碰撞过滤）
        MultiBinProblem.BinInput b1 = new MultiBinProblem.BinInput(
                "REM-X", 1000, 800, 1, 20.0, true, 5, false,
                List.of(new Exclusion(1, 50, 500, Shape.rectangle(100, 100), 10.0)),
                new FabricRule(25.0, 15.0, false, null, null));
        MultiBinProblem mb = new MultiBinProblem(
                "1", MultiBinProblem.STRATEGY_REMNANT_FIRST, List.of(b1), List.of(p1),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 100, 100, 2.0, "MAXIMIZE_PIECE_AREA"),
                "cutkernel-guillotine", 3, boardPack);
        JsonNode mbBuilt = JSON.readTree(CutKernelGuillotineEngine.buildMultiBinProtocolJson(mb, mb.bins(), mb.parts(), 2));
        assertTrue(mbBuilt.get("multiBin").asBoolean());
        assertEquals(250L, mbBuilt.get("bins").get(0).get("trimLeft").asLong());
        assertEquals(150L, mbBuilt.get("bins").get(0).get("trimRight").asLong());
        assertEquals(100L, mbBuilt.get("bins").get(0).get("trimTop").asLong());
        assertEquals(4020L, mbBuilt.get("itemTypes").get(0).get("w").asLong());

        String mbRespJson = """
                {
                  "schemaVersion": "1",
                  "status": "FEASIBLE",
                  "elapsedMs": 18,
                  "totalPlaced": 1,
                  "totalRequested": 1,
                  "binsUsed": 1,
                  "totalCost": 20.0,
                  "overallUtilizationPct": 15.0,
                  "allocations": [
                    {
                      "binId": "REM-X",
                      "copyIndex": 1,
                      "width": 10000,
                      "height": 8000,
                      "usedHeight": 3270,
                      "unitCost": 20.0,
                      "isRemnant": true,
                      "utilizationPct": 15.0,
                      "pieces": [{"typeId": 0, "x": 250, "y": 100, "w": 4020, "h": 3020, "rotated": false}],
                      "cuts": [{"horizontal": true, "pos": 3120, "start": 0, "end": 10000, "stage": 1}],
                      "remnants": [
                        {"x": 0, "y": 3200, "w": 10000, "h": 4800},
                        {"x": 250, "y": 100, "w": 1500, "h": 1500}
                      ]
                    }
                  ]
                }
                """;
        MultiBinResult parsedMb = engine.parseMultiBinResponse(mbRespJson, mb, mb.bins(), mb.parts());
        assertTrue(parsedMb.feasible());
        assertEquals(1, parsedMb.allocations().size());
        assertEquals(26.0, parsedMb.allocations().get(0).placements().get(0).x(), 1e-6);
        assertEquals(11.0, parsedMb.allocations().get(0).placements().get(0).y(), 1e-6);
        assertEquals(1, parsedMb.allocations().get(0).remnants().size(), "与裁片重叠的坏余料必须被过滤");
        assertTrue(parsedMb.allocations().get(0).remnants().get(0).hasDefect());
    }
}
