package com.example.cutdemotwo;

import com.example.cutdemotwo.algorithm.api.NestingSolver;
import com.example.cutdemotwo.algorithm.geometry.NestingValidation;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPackRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.CurtainConstraintPack;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.jobs.OptimizationRequest;
import com.example.cutdemotwo.contracts.jobs.ProblemCheck;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IndustryConstraintPackTests {
    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("cutdemo.state.path", () -> temp.resolve("pack-state.json").toString());
        r.add("cutdemo.seed-demo-data", () -> false);
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    RemnantService inventory;

    private final JsonMapper strictJson = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void builtInFactoriesAndRegistryExposeFourStandardIndustryPacks() {
        assertEquals("curtain", ConstraintPack.curtain().packId());
        assertEquals("board", ConstraintPack.board().packId());
        assertEquals("garment", ConstraintPack.garment().packId());
        assertEquals("sheet-metal", ConstraintPack.sheetMetal().packId());

        List<ConstraintPackDescriptor> catalog = IndustryConstraintPackRegistry.listAll();
        assertEquals(4, catalog.size());
        assertEquals(List.of("curtain", "board", "garment", "sheet-metal"),
                catalog.stream().map(ConstraintPackDescriptor::packId).toList());

        for (ConstraintPackDescriptor descriptor : catalog) {
            assertFalse(descriptor.name().isBlank());
            assertFalse(descriptor.description().isBlank());
            assertFalse(descriptor.supportedModes().isEmpty());
            assertNotNull(descriptor.pack());
            assertEquals(descriptor.packId(), descriptor.pack().packId());
            assertDoesNotThrow(() -> IndustryConstraintPackRegistry.validate(descriptor.pack()));
        }

        assertTrue(IndustryConstraintPackRegistry.findById("sheet-metal").isPresent());
        assertTrue(IndustryConstraintPackRegistry.findById("unknown-pack").isEmpty());
    }

    @Test
    void nestingProblemAndPartRulePreserveBackwardCompatibilityAndRoundTripOptionalFields() throws Exception {
        var legacyMaterial = new Material("mat-1", Shape.rectangle(2000, 1200), List.of(), false);
        var legacyPartRule4 = new PartRule("MAIN", true, 10.0, 1.0);
        var legacyPartRule5 = new PartRule("MAIN", false, null, null, List.of(0, 180));
        var legacyPartRule7 = new PartRule("MAIN", true, 10.0, 1.0, List.of(0, 180), 5.0, "G1");
        assertNull(legacyPartRule4.kitGroupId());
        assertNull(legacyPartRule5.kitRatio());
        assertNull(legacyPartRule7.kitGroupId());

        var legacyProblem = new NestingProblem(
                "1", "mm", legacyMaterial,
                List.of(new Part(1, "p1", Shape.rectangle(500, 400), 2, false, false, legacyPartRule7)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "MAXIMIZE_PIECE_AREA"),
                "auto", 5
        );
        assertNull(legacyProblem.constraintPack());
        String legacyJson = strictJson.writeValueAsString(legacyProblem);
        assertFalse(legacyJson.contains("constraintPack"), "未设置 constraintPack 时应省略字段：" + legacyJson);
        assertFalse(legacyJson.contains("kitGroupId"), "未设置 kitGroupId 时应省略字段：" + legacyJson);
        assertFalse(legacyJson.contains("kitRatio"), "未设置 kitRatio 时应省略字段：" + legacyJson);

        var kitRule = new PartRule("MAIN", false, null, null, null, null, "G-NAP", "KIT-DOOR-1", 2);
        var packedProblem = new NestingProblem(
                "1", "mm", legacyMaterial,
                List.of(new Part(1, "门扇", Shape.rectangle(500, 400), 2, false, false, kitRule)),
                new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "MAXIMIZE_PIECE_AREA"),
                "auto", 5, ConstraintPack.board()
        );
        String packedJson = strictJson.writeValueAsString(packedProblem);
        NestingProblem restored = strictJson.readValue(packedJson, NestingProblem.class);
        assertEquals(ConstraintPack.board(), restored.constraintPack());
        assertEquals("KIT-DOOR-1", restored.parts().get(0).rule().kitGroupId());
        assertEquals(2, restored.parts().get(0).rule().kitRatio());
    }

    @Test
    void registryValidationRejectsInvalidPrimitivesAndKeepsCurtainPipelineAcyclic() {
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(null));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("", "空标识", 0, 0, 0, 0, 0, 0, false)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负左修边", -1, 0, 0, 0, 0, 0, false)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负右修边", 0, -0.5, 0, 0, 0, 0, false)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负上修边", 0, 0, -2, 0, 0, 0, false)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负下修边", 0, 0, 0, -2, 0, 0, false)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负共边激励", 0, 0, 0, 0, -0.1, 0, false)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负停滞时间", 0, 0, 0, 0, 0, -100L, false)));

        var zeroMat = new Material("mat-1", Shape.rectangle(1000, 800), List.of(), false);
        var process = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "MAXIMIZE_PIECE_AREA");
        var plainProblem = new NestingProblem(
                "1", "mm", zeroMat,
                List.of(new Part(1, "p1", Shape.rectangle(300, 300), 1, false)),
                process, "auto", 5
        );
        assertSame(ConstraintPipeline.NOOP, IndustryConstraintPackRegistry.forProblem(plainProblem));

        var invalidKitProblem = new NestingProblem(
                "1", "mm", zeroMat,
                List.of(new Part(1, "p1", Shape.rectangle(300, 300), 1, false, null,
                        new PartRule("MAIN", null, null, null, null, null, null, "", 2))),
                process, "auto", 5, ConstraintPack.board()
        );
        ConstraintPipeline kitPipeline = IndustryConstraintPackRegistry.forProblem(invalidKitProblem);
        assertFalse(kitPipeline.isNoop());
        assertThrows(NestingValidation.Rejected.class, () -> kitPipeline.checkProblem(invalidKitProblem));

        var curtainMat = new Material("mat-curtain", Shape.rectangle(1000, 800), List.of(), false,
                new FabricRule(20.0, 20.0, false, null, null));
        var curtainWithPack = new NestingProblem(
                "1", "mm", curtainMat,
                List.of(new Part(1, "超宽帘", Shape.rectangle(980, 300), 1, false)),
                process, "auto", 5, ConstraintPack.curtain()
        );
        assertFalse(CurtainConstraintPack.forProblem(curtainWithPack).isNoop());
        ConstraintPipeline combined = IndustryConstraintPackRegistry.forProblem(curtainWithPack);
        assertThrows(NestingValidation.Rejected.class, () -> combined.checkProblem(curtainWithPack));
    }

    @Test
    void constraintPacksEndpointReturnsPublicReadOnlyCatalogAndMatchesOpenApi() throws Exception {
        var response = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v2/nesting/constraint-packs"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, response.statusCode(), response.body());
        JsonNode array = strictJson.readTree(response.body());
        assertTrue(array.isArray());
        assertEquals(4, array.size());
        assertEquals("curtain", array.get(0).path("packId").asText());
        assertEquals("board", array.get(1).path("packId").asText());
        assertEquals("garment", array.get(2).path("packId").asText());
        assertEquals("sheet-metal", array.get(3).path("packId").asText());
        assertTrue(array.get(3).path("pack").path("commonEdgeBonus").asDouble() > 0.0);
        assertTrue(inventory.getMotherRolls().isEmpty());
        assertTrue(inventory.listTasks().isEmpty());

        JsonNode openApi = strictJson.readTree(Files.readString(Path.of("src/main/resources/static/api-v2/openapi.json")));
        assertTrue(openApi.path("paths").has("/api/v2/nesting/constraint-packs"));
        assertTrue(openApi.path("paths").path("/api/v2/nesting/constraint-packs").has("get"));
        JsonNode schemas = openApi.path("components").path("schemas");
        assertTrue(schemas.has("ConstraintPack"));
        assertTrue(schemas.has("ConstraintPackDescriptor"));
        assertTrue(schemas.path("NestingProblem").path("properties").has("constraintPack"));
        assertTrue(schemas.path("PartRule").path("properties").has("kitGroupId"));
        assertTrue(schemas.path("PartRule").path("properties").has("kitRatio"));
    }

    @Test
    void extendedConstraintPackPrimitivesAndLegacyConstructorsWorkAsExpected() {
        ConstraintPack curtain = ConstraintPack.curtain();
        assertEquals(0.0, curtain.leadInMm());
        assertEquals(0.0, curtain.thermalSpreadRadiusMm());
        assertFalse(curtain.enforceWoodGrain());
        assertEquals(0.0, curtain.edgeBandingAllowanceMm());

        ConstraintPack board = ConstraintPack.board();
        assertEquals(0.0, board.leadInMm());
        assertEquals(0.0, board.thermalSpreadRadiusMm());
        assertTrue(board.enforceWoodGrain());
        assertEquals(1.0, board.edgeBandingAllowanceMm());

        ConstraintPack garment = ConstraintPack.garment();
        assertEquals(0.0, garment.leadInMm());
        assertEquals(0.0, garment.thermalSpreadRadiusMm());
        assertFalse(garment.enforceWoodGrain());
        assertEquals(0.0, garment.edgeBandingAllowanceMm());

        ConstraintPack sheetMetal = ConstraintPack.sheetMetal();
        assertEquals(3.0, sheetMetal.leadInMm());
        assertEquals(40.0, sheetMetal.thermalSpreadRadiusMm());
        assertFalse(sheetMetal.enforceWoodGrain());
        assertEquals(0.0, sheetMetal.edgeBandingAllowanceMm());
        assertEquals(0.0, sheetMetal.microJointMinEdgeMm());

        ConstraintPack legacy9 = new ConstraintPack("custom", "兼容旧构造器", 5.0, 5.0, 0.0, 0.0, 1.0, 800L, true);
        assertEquals(0.0, legacy9.leadInMm());
        assertEquals(0.0, legacy9.thermalSpreadRadiusMm());
        assertFalse(legacy9.enforceWoodGrain());
        assertEquals(0.0, legacy9.edgeBandingAllowanceMm());
        assertEquals(0.0, legacy9.microJointMinEdgeMm());

        ConstraintPack legacy13 = new ConstraintPack(
                "custom-13", "兼容13参构造器", 5.0, 5.0, 4.0, 4.0, 2.0, 900L, false, 2.5, 35.0, true, 1.5);
        assertEquals(2.5, legacy13.leadInMm());
        assertEquals(35.0, legacy13.thermalSpreadRadiusMm());
        assertTrue(legacy13.enforceWoodGrain());
        assertEquals(1.5, legacy13.edgeBandingAllowanceMm());
        assertEquals(0.0, legacy13.microJointMinEdgeMm());

        ConstraintPackDescriptor boardDesc = IndustryConstraintPackRegistry.findById("board").orElseThrow();
        assertTrue(boardDesc.description().contains("顺纹"));
        assertTrue(boardDesc.description().contains("封边"));

        ConstraintPackDescriptor sheetMetalDesc = IndustryConstraintPackRegistry.findById("sheet-metal").orElseThrow();
        assertTrue(sheetMetalDesc.description().contains("引入线"));
        assertTrue(sheetMetalDesc.description().contains("热影响"));
    }

    @Test
    void partRuleNewFieldsValidateAndRoundTripWhilePreservingNineArgConstructor() throws Exception {
        var legacy9 = new PartRule("MAIN", false, null, null, List.of(0, 180), null, "G1", "KIT-1", 2);
        assertNull(legacy9.grainLocked());
        assertNull(legacy9.edgeBandingMm());
        String legacyJson = strictJson.writeValueAsString(legacy9);
        assertFalse(legacyJson.contains("grainLocked"), "未设置 grainLocked 时应省略：" + legacyJson);
        assertFalse(legacyJson.contains("edgeBandingMm"), "未设置 edgeBandingMm 时应省略：" + legacyJson);

        var extendedRule = new PartRule("MAIN", false, null, null, List.of(0), null, "G-WOOD", "KIT-CAB", 1, true, 1.5);
        String extendedJson = strictJson.writeValueAsString(extendedRule);
        PartRule restored = strictJson.readValue(extendedJson, PartRule.class);
        assertEquals(Boolean.TRUE, restored.grainLocked());
        assertEquals(1.5, restored.edgeBandingMm());

        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负引入线", 0, 0, 0, 0, 0, 0, false, -0.5, 0, false, 0)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "非有限热半径", 0, 0, 0, 0, 0, 0, false, 0, Double.NaN, false, 0)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负封边留量", 0, 0, 0, 0, 0, 0, false, 0, 0, true, -1.0)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "负微连接边长", 0, 0, 0, 0, 0, 0, false, 0, 0, false, 0, -0.5)));
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validate(
                        new ConstraintPack("bad", "非有限微连接边长", 0, 0, 0, 0, 0, 0, false, 0, 0, false, 0, Double.NaN)));

        ConstraintPack microPack = new ConstraintPack(
                "sheet-micro", "带微连接钣金", 5.0, 5.0, 5.0, 5.0, 2.5, 1500L, false, 3.0, 40.0, false, 0.0, 25.0);
        assertDoesNotThrow(() -> IndustryConstraintPackRegistry.validate(microPack));
        ConstraintPack microRestored = strictJson.readValue(strictJson.writeValueAsString(microPack), ConstraintPack.class);
        assertEquals(microPack, microRestored);
        assertEquals(25.0, microRestored.microJointMinEdgeMm());
        assertTrue(ConstraintPackRule.hasTrim(microPack));

        var mat = new Material("mat-board", Shape.rectangle(2440, 1220), List.of(), false);
        var process = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 200, 300, 4.0, "MAXIMIZE_PIECE_AREA");

        var negEdgeProblem = new NestingProblem(
                "1", "mm", mat,
                List.of(new Part(1, "门板", Shape.rectangle(600, 400), 1, false, false,
                        new PartRule("MAIN", null, null, null, null, null, null, null, null, true, -0.1))),
                process, "auto", 5
        );
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.forProblem(negEdgeProblem).checkProblem(negEdgeProblem));

        var overMaxEdgeProblem = new NestingProblem(
                "1", "mm", mat,
                List.of(new Part(1, "门板", Shape.rectangle(600, 400), 1, false, false,
                        new PartRule("MAIN", null, null, null, null, null, null, null, null, true, 100.1))),
                process, "auto", 5
        );
        assertThrows(NestingValidation.Rejected.class,
                () -> IndustryConstraintPackRegistry.validateProblem(overMaxEdgeProblem));

        var validBoundaryProblem = new NestingProblem(
                "1", "mm", mat,
                List.of(new Part(1, "门板", Shape.rectangle(600, 400), 1, false, false,
                        new PartRule("MAIN", null, null, null, null, null, null, null, null, true, 100.0))),
                process, "auto", 5, ConstraintPack.board()
        );
        assertDoesNotThrow(() -> IndustryConstraintPackRegistry.validateProblem(validBoundaryProblem));
    }

    @Test
    void multiBinContractsAreDeeplyImmutableAndSolverDefaultsToEmpty() throws Exception {
        var exclusions = new ArrayList<>(List.of(
                new Exclusion(1, 100.0, 100.0, Shape.rectangle(50.0, 50.0), 5.0)));
        var binInput = new MultiBinProblem.BinInput(
                "REM-001", 2440.0, 1220.0, 1, 120.0, true, 10, false, exclusions, null);
        var bins = new ArrayList<>(List.of(binInput));
        var parts = new ArrayList<>(List.of(
                new Part(1, "侧板", Shape.rectangle(800.0, 500.0), 2, true)));
        var process = new Process("GUILLOTINE", "SHEET", "left-top", "horizontal", 0, 200, 300, 4.0, "MAXIMIZE_PIECE_AREA");

        var problem = new MultiBinProblem(
                "1",
                MultiBinProblem.STRATEGY_REMNANT_FIRST,
                bins,
                parts,
                process,
                "auto",
                5,
                ConstraintPack.board()
        );

        exclusions.clear();
        bins.clear();
        parts.clear();
        assertEquals(1, problem.bins().size());
        assertEquals(1, problem.parts().size());
        assertEquals(1, problem.bins().get(0).exclusions().size());
        assertThrows(UnsupportedOperationException.class, () -> problem.bins().add(binInput));
        assertThrows(UnsupportedOperationException.class, () -> problem.parts().clear());
        assertThrows(UnsupportedOperationException.class, () -> problem.bins().get(0).exclusions().clear());

        String problemJson = strictJson.writeValueAsString(problem);
        MultiBinProblem restoredProblem = strictJson.readValue(problemJson, MultiBinProblem.class);
        assertEquals(problem, restoredProblem);

        var placements = new ArrayList<>(List.of(
                new NestingResult.Placement(1, 1, "侧板", 0.0, 0.0, Shape.rectangle(800.0, 500.0), 0)));
        var cuts = new ArrayList<>(List.of(
                new MultiBinResult.CutStep(1, "横切", 500.0, 0.0, 2440.0, "第 1 阶段横切", 1)));
        var remnants = new ArrayList<>(List.of(
                new MultiBinResult.RemnantPiece("REM-OUT-1", "可用料头", 0.0, 504.0, 2440.0, 716.0, 1747040.0, false)));
        var allocation = new MultiBinResult.BinAllocation(
                "REM-001", 1, 2440.0, 1220.0, 500.0, 120.0, true, 65.57, placements, cuts, remnants);
        var allocations = new ArrayList<>(List.of(allocation));

        var result = new MultiBinResult(
                "FEASIBLE", true, "cutkernel-guillotine", 42L, 2, 2, 1, 120.0, 65.57, allocations, "OK");

        placements.clear();
        cuts.clear();
        remnants.clear();
        allocations.clear();
        assertEquals(1, result.allocations().size());
        assertEquals(1, result.allocations().get(0).placements().size());
        assertEquals(1, result.allocations().get(0).cuts().size());
        assertEquals(1, result.allocations().get(0).remnants().size());
        assertThrows(UnsupportedOperationException.class, () -> result.allocations().add(allocation));
        assertThrows(UnsupportedOperationException.class, () -> result.allocations().get(0).placements().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.allocations().get(0).cuts().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.allocations().get(0).remnants().clear());

        String resultJson = strictJson.writeValueAsString(result);
        MultiBinResult restoredResult = strictJson.readValue(resultJson, MultiBinResult.class);
        assertEquals(result, restoredResult);

        NestingSolver minimalSolver = new NestingSolver() {
            @Override public List<EngineCapabilities> capabilities() { return List.of(); }
            @Override public String fallbackFor(String engine) { return engine; }
            @Override public ProblemCheck validateProblem(NestingProblem p, boolean allowFallback) { return null; }
            @Override public NestingResult solve(NestingProblem p, boolean allowFallback) { return null; }
            @Override public NestingResult validateMarkerSeed(NestingProblem p, List<OptimizationRequest.InitialPlacement> poses) { return null; }
            @Override public NestingResult validateAdjustment(NestingProblem p, List<PlacedPiece> pieces) { return null; }
            @Override public List<NestingResult.Placement> validateContourAdjustment(NestingProblem p, List<PlacedPiece> pieces) { return List.of(); }
        };
        assertEquals(Optional.empty(), minimalSolver.solveMultiBin(problem));
    }

    @Test
    void legacy9And13FieldConstraintPackJsonDeserializesSafelyWithoutMicroJointField() throws Exception {
        String legacy13Json = """
                {
                  "packId": "board",
                  "name": "板材开料",
                  "trimLeftMm": 10.0,
                  "trimRightMm": 10.0,
                  "trimTopMm": 10.0,
                  "trimBottomMm": 10.0,
                  "commonEdgeBonus": 1.0,
                  "stagnationMs": 1200,
                  "kitBindingEnabled": true,
                  "leadInMm": 0.0,
                  "thermalSpreadRadiusMm": 0.0,
                  "enforceWoodGrain": true,
                  "edgeBandingAllowanceMm": 1.0
                }
                """;
        ConstraintPack restored13 = strictJson.readValue(legacy13Json, ConstraintPack.class);
        assertEquals(ConstraintPack.board(), restored13);
        assertEquals(0.0, restored13.microJointMinEdgeMm());

        String legacy9Json = """
                {
                  "packId": "curtain",
                  "name": "窗帘 · 家纺",
                  "trimLeftMm": 20.0,
                  "trimRightMm": 20.0,
                  "trimTopMm": 0.0,
                  "trimBottomMm": 0.0,
                  "commonEdgeBonus": 0.0,
                  "stagnationMs": 1500,
                  "kitBindingEnabled": false
                }
                """;
        ConstraintPack restored9 = strictJson.readValue(legacy9Json, ConstraintPack.class);
        assertEquals(ConstraintPack.curtain(), restored9);
        assertEquals(0.0, restored9.microJointMinEdgeMm());
        assertFalse(restored9.enforceWoodGrain());
    }
}
