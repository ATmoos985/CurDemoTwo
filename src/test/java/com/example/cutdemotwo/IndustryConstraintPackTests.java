package com.example.cutdemotwo;

import com.example.cutdemotwo.algorithm.geometry.NestingValidation;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.CurtainConstraintPack;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.FabricRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Material;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.PartRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Process;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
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
import java.util.List;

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
}
