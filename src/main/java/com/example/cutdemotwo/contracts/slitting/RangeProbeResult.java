package com.example.cutdemotwo.contracts.slitting;

import java.util.List;

/** Continuous zero-overproduction relaxation. An unproved boundary is returned as null. */
public record RangeProbeResult(Boolean currentMinWidthFeasible, Integer zeroOverMinWidthMm,
        List<Recommendation> recommendations, List<Integer> bottleneckWidths, boolean complete) {

    public record Recommendation(int minWidthMm, int rollsLowerBound, double estimatedUtilizationPct,
            boolean zeroOverFeasible, int enumeratedPatterns) {}

    public RangeProbeResult {
        recommendations = List.copyOf(recommendations);
        bottleneckWidths = List.copyOf(bottleneckWidths);
    }
}
