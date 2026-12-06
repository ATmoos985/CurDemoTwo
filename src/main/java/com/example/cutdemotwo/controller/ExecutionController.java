package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.model.CutReport;
import com.example.cutdemotwo.business.model.ExecutionOrder;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.persistence.InventoryConflictException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.InputStream;
import java.util.Map;

/** HTTP adapter; execution, reservations and inventory share one business transaction. */
@RestController
@RequestMapping("/api/v2/execution-orders")
public class ExecutionController {
    private final RemnantService inventory;

    public ExecutionController(RemnantService inventory) { this.inventory = inventory; }

    @GetMapping public Object list(@RequestParam(required = false) String taskId) { return inventory.executionOrders(taskId); }
    @GetMapping("/{id}") public Object get(@PathVariable String id) { return inventory.executionOrder(id); }

    @PostMapping public Object create(@RequestHeader(value = "Idempotency-Key", required = false) String key, InputStream body) {
        return inventory.createExecution(key, decode(body, ExecutionOrder.Create.class));
    }

    @PostMapping("/{id}/release") public Object release(@PathVariable String id, InputStream body) { return change(id, "release", body); }
    @PostMapping("/{id}/start") public Object start(@PathVariable String id, InputStream body) { return change(id, "start", body); }
    @PostMapping("/{id}/cancel") public Object cancel(@PathVariable String id, InputStream body) { return change(id, "cancel", body); }

    @PostMapping("/{id}/reports") public Object report(@PathVariable String id, InputStream body) {
        return inventory.reportExecution(id, decode(body, CutReport.class));
    }

    private Object change(String id, String action, InputStream body) {
        return inventory.changeExecution(id, action, decode(body, ExecutionOrder.Command.class));
    }

    private static <T> T decode(InputStream body, Class<T> type) {
        return ControllerSupport.decodeStream(
                JsonMapperSupport.STRICT_API, body, 262144, type,
                "请求正文最多 262144 字节", "JSON 字段或类型无效，请核对执行单契约"
        );
    }

    @ExceptionHandler(InventoryConflictException.class) public ResponseEntity<?> conflict(InventoryConflictException e) {
        return ResponseEntity.status(409).body(Map.of("code", "EXECUTION_CONFLICT", "message", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT", "message", e.getMessage()));
    }
}
