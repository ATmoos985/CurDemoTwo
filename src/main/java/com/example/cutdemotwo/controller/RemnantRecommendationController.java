package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.cutting.RemnantRecommendationService;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.persistence.InventoryConflictException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v2/cutting")
public class RemnantRecommendationController {
    private final RemnantRecommendationService service;

    public RemnantRecommendationController(RemnantRecommendationService service) { this.service = service; }

    @PostMapping(value = "/remnant-recommendations", consumes = "application/json")
    public RemnantRecommendationService.Analysis recommend(@RequestBody String body) {
        return service.recommend(ControllerSupport.decodeString(
                JsonMapperSupport.STRICT_NO_FLOAT_TO_INT, body, RemnantRecommendationService.Request.class,
                "推荐输入格式无效：请核对字段，需求编号和件数必须为整数"
        ));
    }

    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException e) { return Map.of("message", e.getMessage()); }
    @ExceptionHandler(InventoryConflictException.class) @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> conflict(InventoryConflictException e) { return Map.of("message", e.getMessage()); }
    @ExceptionHandler(RemnantRecommendationService.Busy.class) @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> busy(RemnantRecommendationService.Busy e) { return Map.of("message", e.getMessage()); }
}
