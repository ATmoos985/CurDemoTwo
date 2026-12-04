package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.algorithm.api.NestingSolver;
import com.example.cutdemotwo.business.cutting.ConstraintPackCatalogService;
import com.example.cutdemotwo.business.cutting.ConstraintPackCatalogService.UpsertConstraintPackRequest;
import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.List;
import java.util.Map;

/** Pure computation endpoint + declarative ConstraintPack catalog & enterprise custom pack CRUD. */
@RestController
@RequestMapping("/api/v2/nesting")
public class NestingController {
    private final NestingSolver solvers;
    private final ConstraintPackCatalogService packCatalogService;
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(NestingController.class);

    @Autowired
    public NestingController(
            NestingSolver solvers,
            @Autowired(required = false) ConstraintPackCatalogService packCatalogService
    ) {
        this.solvers = solvers;
        this.packCatalogService = packCatalogService;
    }

    public NestingController(NestingSolver solvers) {
        this(solvers, null);
    }

    @GetMapping("/engines")
    public List<EngineCapabilities> engines() { return solvers.capabilities(); }

    /** 返回 4 套受保护内置标准契约包 + 已持久化的企业自定义契约包合并目录。 */
    @GetMapping("/constraint-packs")
    public List<ConstraintPackDescriptor> constraintPacks() {
        return packCatalogService != null
                ? packCatalogService.listCatalog()
                : ConstraintPackDescriptor.standardCatalog();
    }

    /** 创建企业自定义行业契约包（受 PERM_PLAN_WRITE 保护，严禁覆盖内置标准标识）。 */
    @PostMapping(value = "/constraint-packs", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ConstraintPackDescriptor> createConstraintPack(
            @RequestBody UpsertConstraintPackRequest req
    ) {
        ConstraintPackDescriptor created = requireCatalogService().createCustomPack(req, AuthContext.username());
        return ResponseEntity.created(URI.create("/api/v2/nesting/constraint-packs/" + created.packId()))
                .body(created);
    }

    /** 更新企业自定义行业契约包（内置标准包返回 409 只读保护）。 */
    @PutMapping(value = "/constraint-packs/{packId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ConstraintPackDescriptor updateConstraintPack(
            @PathVariable String packId,
            @RequestBody UpsertConstraintPackRequest req
    ) {
        return requireCatalogService().updateCustomPack(packId, req, AuthContext.username());
    }

    /** 删除企业自定义行业契约包（内置标准包返回 409 只读保护）。 */
    @DeleteMapping("/constraint-packs/{packId}")
    public Map<String, Object> deleteConstraintPack(@PathVariable String packId) {
        return requireCatalogService().deleteCustomPack(packId);
    }

    private ConstraintPackCatalogService requireCatalogService() {
        if (packCatalogService == null) {
            throw new IllegalStateException("自定义契约包目录服务未配置");
        }
        return packCatalogService;
    }

    @PostMapping(value = "/solve", consumes = "application/json")
    public ResponseEntity<NestingResult> solve(@RequestBody String body) {
        NestingProblem problem;
        try { problem = json.readValue(body, NestingProblem.class); }
        catch (RuntimeException invalid) {
            log.warn("反序列化 NestingProblem 失败: {}", invalid.getMessage());
            return ResponseEntity.badRequest().body(NestingResult.failure("INVALID_INPUT", "输入格式无效、存在未知字段或字段类型错误", null, 0));
        }
        NestingResult result = solvers.solve(problem);
        int status = switch (result.status()) {
            case "INVALID_INPUT" -> 400;
            case "UNSUPPORTED" -> 422;
            case "UNAVAILABLE" -> 503;
            case "FAILED", "INVALID_RESULT" -> 500;
            default -> 200;
        };
        return ResponseEntity.status(status).body(result);
    }
}
