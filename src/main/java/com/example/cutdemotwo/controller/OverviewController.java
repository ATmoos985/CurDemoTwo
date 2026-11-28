package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.workbench.OverviewSummaryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数字大屏总览控制器：提供全站只读态势聚合接口 {@code GET /api/v2/overview/summary}。
 */
@RestController
@RequestMapping("/api/v2")
public class OverviewController {
    private final OverviewSummaryService overviewSummaryService;

    public OverviewController(OverviewSummaryService overviewSummaryService) {
        this.overviewSummaryService = overviewSummaryService;
    }

    @GetMapping("/overview/summary")
    public OverviewSummaryService.OverviewSummaryResult getOverviewSummary() {
        return overviewSummaryService.getSummary();
    }
}
