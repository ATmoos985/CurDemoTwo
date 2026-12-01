package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.algorithm.api.SlittingRangeProbe;
import com.example.cutdemotwo.contracts.slitting.RangeProbeResult;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v2/slitting")
public class SlittingRangeController {
    private final SlittingRangeProbe prober;

    public SlittingRangeController(SlittingRangeProbe prober) {
        this.prober = prober;
    }

    public record ProbeRequest(SlittingProblem problem, Integer floorMinWidthMm, String engineKey) {}

    @PostMapping("/probe-range")
    public RangeProbeResult probe(@RequestBody ProbeRequest request) {
        var problem = request.problem();
        if (problem == null) throw new IllegalArgumentException("分切求解问题不能为空");
        if (request.engineKey() != null) problem = problem.withEngine(request.engineKey());
        return prober.probe(problem, request.floorMinWidthMm());
    }
}
