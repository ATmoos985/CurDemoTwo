package com.example.cutdemotwo.algorithm.api;

import com.example.cutdemotwo.contracts.slitting.RangeProbeResult;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;

public interface SlittingRangeProbe {
    RangeProbeResult probe(SlittingProblem problem, Integer floorMinWidthMm);

    default void warmUp() {
    }
}
