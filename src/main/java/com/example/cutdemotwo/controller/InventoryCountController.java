package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.model.InventoryCount;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.persistence.InventoryConflictException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/inventory-counts")
public class InventoryCountController {
    private final RemnantService inventory;

    public InventoryCountController(RemnantService inventory) { this.inventory = inventory; }

    @GetMapping public Object list(
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return FactoryDocumentController.slicePage(inventory.inventoryCounts(), limit, offset);
    }

    @GetMapping("/options") public Object options() { return inventory.countOptions(); }

    @PostMapping public Object post(@RequestHeader(value = "Idempotency-Key", required = false) String key, InputStream body) {
        try {
            byte[] bytes = ControllerSupport.readBoundedBytes(body, 262144, "请求正文最多 262144 字节");
            var tree = JsonMapperSupport.STRICT_API_MISSING_CREATOR.readTree(bytes);
            if (tree == null || !tree.isObject() || !tree.path("reason").isString() || !tree.path("operator").isString()
                    || !tree.path("expectedRevision").isIntegralNumber() || !tree.path("materials").isArray()) {
                throw new IllegalArgumentException("盘点单需要整数版本、字符串原因/经办人和材料数组");
            }
            for (var line : tree.path("materials")) {
                if (!line.isObject() || !line.path("type").isString() || !line.path("id").isString()
                        || !line.path("present").isBoolean() || !line.path("width").isNumber() || !line.path("length").isNumber()) {
                    throw new IllegalArgumentException("材料需要字符串身份、布尔在场标记及数字实测尺寸");
                }
            }
            return inventory.countInventory(key, JsonMapperSupport.STRICT_API_MISSING_CREATOR.treeToValue(tree, InventoryCount.Command.class));
        } catch (IOException | JacksonException error) {
            throw new IllegalArgumentException("JSON 字段或类型无效，请核对盘点单契约");
        }
    }

    @ExceptionHandler(InventoryConflictException.class) public ResponseEntity<?> conflict(InventoryConflictException error) {
        return ResponseEntity.status(409).body(Map.of("code", "INVENTORY_CONFLICT", "message", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT", "message", error.getMessage()));
    }
}
