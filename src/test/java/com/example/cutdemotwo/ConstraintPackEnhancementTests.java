package com.example.cutdemotwo;

import com.example.cutdemotwo.algorithm.api.NestingSolver;
import com.example.cutdemotwo.algorithm.api.ToolpathOptimizer;
import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.EngineResult;
import com.example.cutdemotwo.algorithm.nesting.JavaOrthogonalSolverEngine;
import com.example.cutdemotwo.business.exports.CamExportOptions;
import com.example.cutdemotwo.business.exports.CamExportService;
import com.example.cutdemotwo.business.exports.ProductionReportService;
import com.example.cutdemotwo.contracts.geometry.ContourToolpathPlan;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 场景契约包四大支柱全链路集成验证：
 * 1. microJointMinEdgeMm 刀路择优与跳过 + CrossCut/JavaOrthogonal 契约包深度生效；
 * 2. SchedulingScheme 冻结快照 + G-Code 权威读取 + A4 随工单 PDF 输出；
 * 3. validate-layout 四边修边与顺纹锁角拦截；
 * 4. 企业自定义契约包 CRUD、内置包 409 保护及 plan-jobs 契约包透传。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConstraintPackEnhancementTests {
    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("cutdemo.state.path", () -> temp.resolve("cp-enhance-state.json").toString());
        r.add("cutdemo.seed-demo-data", () -> false);
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    ToolpathOptimizer toolpathOptimizer;

    @Autowired
    NestingSolver nestingSolver;

    @Autowired
    CamExportService camExportService;

    @Autowired
    ProductionReportService productionReportService;

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "application/json");
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void microJointMinEdgeMmSkipsShortLoopsAndSelectsQualifyingLongestEdge() {
        // 小件 15x15mm，要求微连接最小边长 25mm -> 应跳过微连接（actualJoint == 0）
        var tinyPart = new NestingResult.Placement(
                1, 1, "小垫片", 10.0, 10.0, Shape.rectangle(15.0, 15.0), 0
        );
        // 细长件 120x12mm，短边 12mm < 25mm，长边 120mm >= 25mm -> 应自动择优落到长边留出 2.0mm 微连接
        var stripPart = new NestingResult.Placement(
                2, 2, "长拉条", 40.0, 10.0, Shape.rectangle(120.0, 12.0), 0
        );

        ContourToolpathPlan plan = toolpathOptimizer.optimizeContourToolpath(
                List.of(tinyPart, stripPart),
                new ContourToolpathPlan.Options(0.0, 0.0, 0.0, 2.0, false, false, 0.05, 0.0, 25.0)
        );
        assertEquals(2, plan.loops().size());
        var tinyLoop = plan.loops().stream().filter(l -> l.placementId() == 1).findFirst().orElseThrow();
        var stripLoop = plan.loops().stream().filter(l -> l.placementId() == 2).findFirst().orElseThrow();
        assertEquals(0.0, tinyLoop.microJointWidthMm(), 1e-6, "所有边短于 microJointMinEdgeMm 时应跳过微连接");
        assertEquals(2.0, stripLoop.microJointWidthMm(), 1e-6, "存在达标长边时应自动择优留出 2.0mm 微连接");
    }

    @Test
    void crossCutAndJavaOrthogonalEnforceTrimEdgeBandingWoodGrainAndKitBinding() {
        // 1. CrossCut + Y 修边 + Y 封边留量 + 齐套防呆
        ConstraintPack crossPack = new ConstraintPack(
                "board-cross", "板材横切", 10.0, 10.0, 20.0, 30.0, 0.0, 0L, true, 0.0, 0.0, true, 5.0, 0.0
        );
        var crossProblem = new NestingProblem(
                "1", "mm",
                new Material("mat-cc", Shape.rectangle(1000, 600), List.of(), false),
                List.of(
                        new Part(1, "横切A", Shape.rectangle(1000, 200), 1, false, false,
                                new PartRule("MAIN", null, null, null, null, null, null, "KIT-A", 1)),
                        new Part(2, "横切B", Shape.rectangle(1000, 200), 1, false, false,
                                new PartRule("MAIN", null, null, null, null, null, null, "KIT-A", 1)),
                        // 断套组：只够排入 1 件，另 1 件放不下 -> 应整组回滚不产生断套
                        new Part(3, "断套C1", Shape.rectangle(1000, 100), 1, false, false,
                                new PartRule("MAIN", null, null, null, null, null, null, "KIT-BROKEN", 1)),
                        new Part(4, "断套C2", Shape.rectangle(1000, 300), 1, false, false,
                                new PartRule("MAIN", null, null, null, null, null, null, "KIT-BROKEN", 1))
                ),
                new Process("CROSSCUT", "SHEET", "left-top", "horizontal", 0, 100, 100, 0, "INPUT_ORDER"),
                "crosscut", 5, crossPack
        );
        NestingResult crossResult = nestingSolver.solve(crossProblem, false);
        assertEquals("FEASIBLE", crossResult.status(), crossResult.message());
        assertEquals(2, crossResult.placements().size(), "齐套组 KIT-A 应完整排入 2 件，断套组 KIT-BROKEN 应整组回滚");
        for (var p : crossResult.placements()) {
            assertTrue(p.y() >= 25.0 - 0.05, "首件净 Y 应 >= trimTop(20)+edgeBanding(5)");
            assertTrue(p.y() + p.shape().height() <= 600.0 - 35.0 + 0.05, "末件净底边应 <= H-trimBottom(30)-edgeBanding(5)");
        }

        // 2. JavaOrthogonal + 四边修边 + 封边毛坯留量 + 顺纹锁角 + FabricRule 左右布边
        JavaOrthogonalSolverEngine orthoEngine = new JavaOrthogonalSolverEngine();
        ConstraintPack boardPack = ConstraintPack.board();
        var orthoProblem = new NestingProblem(
                "1", "mm",
                new Material("mat-ortho", Shape.rectangle(1200, 1000), List.of(), false,
                        new FabricRule(20.0, 20.0, false, null, null)),
                List.of(
                        new Part(1, "顺纹门板", Shape.rectangle(500, 400), 2, true, false, null)
                ),
                new Process("ORTHOGONAL", "SHEET", "left-top", "none", 0, 200, 200, 0, "MAXIMIZE_PIECE_AREA"),
                "javaorthogonal", 5, boardPack
        );
        EngineResult orthoRes = orthoEngine.solve(orthoProblem);
        assertTrue(orthoRes.isSuccess());
        assertEquals(2, orthoRes.getPieces().size());
        for (var p : orthoRes.getPieces()) {
            assertFalse(p.isRotated(), "board 契约包 enforceWoodGrain=true 应锁定 0° 禁止旋转");
            assertTrue(p.getX() >= 21.0 - 0.05, "X 应同时满足 FabricRule(20mm) + edgeBanding(1mm)");
            assertTrue(p.getY() >= 11.0 - 0.05, "Y 应满足 trimTop(10mm) + edgeBanding(1mm)");
        }
        // 通过 NestingSolver 完整管线验证（包含 ConstraintPackRule.verify 终检）
        NestingResult fullOrtho = nestingSolver.solve(orthoProblem, false);
        assertEquals("FEASIBLE", fullOrtho.status(), fullOrtho.message());
    }

    @Test
    void schemeFreezesConstraintPackForGCodePdfAndValidateLayoutGuardrails() throws Exception {
        // 1. 先验证 validate-layout 拦截契约包四边修边越界与顺纹违规旋转
        var badLayoutReq = Map.of(
                "materialWidthMm", 1200,
                "materialLengthMm", 1000,
                "trimStartMm", 0,
                "pieceGapMm", 0,
                "avoidDefects", false,
                "placements", List.of(Map.of(
                        "id", 1, "demandId", 1, "name", "越界且旋转门板",
                        "x", 2.0, "y", 2.0, "w", 400.0, "l", 600.0, "rotationDegrees", 90
                )),
                "demands", List.of(Map.of(
                        "id", 1, "name", "越界且旋转门板", "width", 600, "length", 400,
                        "quantity", 1, "allowRotation", true
                )),
                "constraintPack", ConstraintPack.board()
        );
        var valRes = send("POST", "/api/v2/schemes/validate-layout", badLayoutReq);
        assertEquals(200, valRes.statusCode(), valRes.body());
        JsonNode valJson = json.readTree(valRes.body());
        assertFalse(valJson.path("feasible").asBoolean());
        String errs = valJson.path("errors").toString();
        assertTrue(errs.contains("四边修边"), "应拦截四边修边越界: " + errs);
        assertTrue(errs.contains("顺纹锁定"), "应拦截顺纹锁角违规旋转: " + errs);

        // 2. 确认落库带冻结契约包（标题特意含“钣金”，但契约包热分散设为 0 -> 验证 G-Code 以冻结契约包为权威而非猜词！）
        ConstraintPack customZeroThermal = new ConstraintPack(
                "laser-custom-test", "精密冷切专版", 5.0, 5.0, 5.0, 5.0, 2.0, 1200L, false,
                2.5, 0.0, false, 0.0, 30.0
        );
        var confirmReq = Map.ofEntries(
                Map.entry("idempotencyKey", "CP-SNAP-TEST-001"),
                Map.entry("title", "钣金激光测试方案"),
                Map.entry("dimension", "CONTOUR_2D"),
                Map.entry("scenarioId", "SHEET_METAL_LASER"),
                Map.entry("strategyId", "AUTO"),
                Map.entry("strategyName", "智能排料"),
                Map.entry("taskName", "契约包快照任务"),
                Map.entry("materialMode", "VIRTUAL_ROLL"),
                Map.entry("materialModel", "SUS304-2MM"),
                Map.entry("widthMm", 1500),
                Map.entry("canvasLengthMm", 2000),
                Map.entry("occupiedLengthMm", 600),
                Map.entry("trimStartMm", 0),
                Map.entry("pieceGapMm", 0),
                Map.entry("utilizationPct", 75.0),
                Map.entry("pieceAreaM2", 0.5),
                Map.entry("constraintPack", customZeroThermal),
                Map.entry("demands", List.of(Map.of(
                        "id", 1, "name", "法兰片", "width", 300, "length", 200, "quantity", 1, "allowRotation", false
                ))),
                Map.entry("layout2D", Map.of(
                        "placements", List.of(Map.of(
                                "id", 1, "demandId", 1, "name", "法兰片",
                                "x", 20, "y", 20, "w", 300, "l", 200, "rotationDegrees", 0, "gapFill", false
                        )),
                        "leftovers", List.of(),
                        "cuts", List.of()
                ))
        );
        var confirmRes = send("POST", "/api/v2/schemes/confirm", confirmReq);
        assertEquals(200, confirmRes.statusCode(), confirmRes.body());
        JsonNode confirmJson = json.readTree(confirmRes.body());
        JsonNode schemeNode = confirmJson.has("scheme") ? confirmJson.path("scheme") : confirmJson;
        String schemeId = schemeNode.path("id").asText();
        assertFalse(schemeId.isBlank(), confirmRes.body());
        assertEquals("laser-custom-test", schemeNode.path("constraintPack").path("packId").asText());
        assertEquals(30.0, schemeNode.path("constraintPack").path("microJointMinEdgeMm").asDouble(), 1e-6);

        // 3. 导出 G-Code：验证头部包含冻结契约包标识与 minEdge=30.0mm，且无 THERMAL SPREAD（因冻结契约包 thermalSpreadRadiusMm=0 压过标题“钣金”）
        var ncPayload = camExportService.exportCam(
                schemeId, "nc",
                new CamExportOptions(0.0, 2.5, 1.5, false, "T01", "T02", "T03", 0.0)
        );
        String gcode = new String(ncPayload.bytes(), StandardCharsets.UTF_8);
        assertTrue(gcode.contains("CONSTRAINT PACK: laser-custom-test"), "G-Code 头部应包含冻结契约包: " + gcode);
        assertTrue(gcode.contains("minEdge=30.0mm"), "G-Code 应自动回退取冻结契约包的 microJointMinEdgeMm: " + gcode);
        assertFalse(gcode.contains("THERMAL SPREAD"), "冻结契约包 thermalSpreadRadiusMm=0 应覆盖标题关键词猜词: " + gcode);

        // 4. 导出 A4 随工单 PDF：验证正常生成且非空合法 PDF
        var pdfPayload = productionReportService.exportTicketPdf(schemeId);
        assertTrue(pdfPayload.bytes().length > 500);
        assertEquals("%PDF-", new String(pdfPayload.bytes(), 0, 5, StandardCharsets.US_ASCII));
    }

    @Test
    void customConstraintPackCrudProtectsBuiltInsAndWorksInWorkbenchPlanJobs() throws Exception {
        // 1. 内置标准包受保护（PUT / DELETE 均返回 409）
        ConstraintPack forgedBoard = ConstraintPack.board();
        var putBuiltIn = send("PUT", "/api/v2/nesting/constraint-packs/board", Map.of(
                "packId", "board", "name", "篡改板材", "description", "不允许",
                "supportedModes", List.of("GUILLOTINE"), "pack", forgedBoard
        ));
        assertEquals(409, putBuiltIn.statusCode(), putBuiltIn.body());

        var delBuiltIn = send("DELETE", "/api/v2/nesting/constraint-packs/sheet-metal", null);
        assertEquals(409, delBuiltIn.statusCode(), delBuiltIn.body());

        // 2. 创建自定义企业契约包（201）
        ConstraintPack customPack = new ConstraintPack(
                "enterprise-glass-1", "幕墙玻璃专版", 15.0, 15.0, 12.0, 12.0, 1.5, 900L, false,
                0.0, 0.0, true, 2.0, 0.0
        );
        var createRes = send("POST", "/api/v2/nesting/constraint-packs", Map.of(
                "packId", "enterprise-glass-1",
                "name", "幕墙玻璃专版",
                "description", "四边留边 + 2mm 磨边留量",
                "supportedModes", List.of("GUILLOTINE", "ORTHOGONAL"),
                "pack", customPack
        ));
        assertEquals(201, createRes.statusCode(), createRes.body());
        JsonNode created = json.readTree(createRes.body());
        assertEquals("enterprise-glass-1", created.path("packId").asText());
        assertFalse(created.path("builtIn").asBoolean(true));

        // 重复创建 -> 409
        var dupRes = send("POST", "/api/v2/nesting/constraint-packs", Map.of(
                "packId", "enterprise-glass-1", "name", "重复", "description", "",
                "supportedModes", List.of("GUILLOTINE"), "pack", customPack
        ));
        assertEquals(409, dupRes.statusCode(), dupRes.body());

        // 3. GET 列表：前 4 条仍为内置标准包（builtIn=true），第 5 条为自定义包（builtIn=false）
        var listRes = send("GET", "/api/v2/nesting/constraint-packs", null);
        assertEquals(200, listRes.statusCode(), listRes.body());
        JsonNode catalog = json.readTree(listRes.body());
        assertEquals(5, catalog.size());
        assertTrue(catalog.get(0).path("builtIn").asBoolean());
        assertEquals("enterprise-glass-1", catalog.get(4).path("packId").asText());
        assertFalse(catalog.get(4).path("builtIn").asBoolean());

        // 4. PUT 更新自定义契约包（200）
        ConstraintPack updatedPack = new ConstraintPack(
                "enterprise-glass-1", "幕墙玻璃专版V2", 18.0, 18.0, 12.0, 12.0, 1.5, 900L, false,
                0.0, 0.0, true, 2.5, 0.0
        );
        var putRes = send("PUT", "/api/v2/nesting/constraint-packs/enterprise-glass-1", Map.of(
                "packId", "enterprise-glass-1",
                "name", "幕墙玻璃专版V2",
                "description", "更新后说明",
                "supportedModes", List.of("GUILLOTINE", "ORTHOGONAL"),
                "pack", updatedPack
        ));
        assertEquals(200, putRes.statusCode(), putRes.body());
        assertEquals(18.0, json.readTree(putRes.body()).path("pack").path("trimLeftMm").asDouble(), 1e-6);

        // 5. 创建任务并通过 /api/v2/workbench/tasks/{taskId}/plan-jobs 透传自定义 constraintPackId
        var taskRes = send("POST", "/api/v2/demand-pool", Map.of(
                "name", "玻璃试排任务",
                "materialModel", "GLASS-12MM",
                "dimension", "RECT_2D",
                "demands", List.of(Map.of(
                        "name", "玻璃A", "width", 500, "length", 400, "quantity", 2, "allowRotation", true
                ))
        ));
        assertEquals(200, taskRes.statusCode(), taskRes.body());
        String taskId = json.readTree(taskRes.body()).path("id").asText();

        var planJobRes = send("POST", "/api/v2/workbench/tasks/" + taskId + "/plan-jobs", Map.of(
                "materialType", "FREE_CANVAS",
                "widthMm", 1500,
                "windowLengthMm", 1200,
                "processMode", "GUILLOTINE",
                "timeLimitSeconds", 3,
                "constraintPackId", "enterprise-glass-1"
        ));
        assertEquals(202, planJobRes.statusCode(), planJobRes.body());

        // 6. DELETE 删除自定义契约包（200），再次删除返回 404
        var delRes = send("DELETE", "/api/v2/nesting/constraint-packs/enterprise-glass-1", null);
        assertEquals(200, delRes.statusCode(), delRes.body());
        assertTrue(json.readTree(delRes.body()).path("deleted").asBoolean());

        var delAgain = send("DELETE", "/api/v2/nesting/constraint-packs/enterprise-glass-1", null);
        assertEquals(404, delAgain.statusCode(), delAgain.body());
    }
}
