package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.model.InventoryTransfer;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.persistence.InventoryConflictException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.InputStream;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/inventory-transfers")
public class InventoryTransferController {
    private final RemnantService inventory;

    public InventoryTransferController(RemnantService inventory) { this.inventory = inventory; }

    @GetMapping public Object list(
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return FactoryDocumentController.slicePage(inventory.inventoryTransfers(), limit, offset);
    }

    @GetMapping("/options") public Object options() { return inventory.transferOptions(); }

    @PostMapping public Object post(@RequestHeader(value = "Idempotency-Key", required = false) String key, InputStream body) {
        return inventory.transferInventory(key, ControllerSupport.decodeStream(
                JsonMapperSupport.STRICT_API_MISSING_CREATOR, body, 262144, InventoryTransfer.Command.class,
                "请求正文最多 262144 字节", "JSON 字段或类型无效，请核对移库单契约"
        ));
    }

    @ExceptionHandler(InventoryConflictException.class) public ResponseEntity<?> conflict(InventoryConflictException error) {
        return ResponseEntity.status(409).body(Map.of("code", "INVENTORY_CONFLICT", "message", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT", "message", error.getMessage()));
    }
}
