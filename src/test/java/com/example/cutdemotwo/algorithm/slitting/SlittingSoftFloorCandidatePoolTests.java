package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SlittingSoftFloorCandidatePoolTests {
    @Test
    void ortoolsUsesPoolWidthsAndStockWithSoftFloor() {
        try (var engine = new LinearSlittingSolverEngine()) {
            verifyCandidatePool(engine);
        }
    }

    @Test
    void highsUsesPoolWidthsAndStockWithSoftFloor() {
        try (var engine = new HighsSlittingSolverEngine()) {
            verifyCandidatePool(engine);
        }
    }

    private static SlittingProblem poolProblem(int wideRolls) {
        return new SlittingProblem("1", "mm", 4600, 100, 100, 4350, 4400, 5, 0, "QUALITY",
                List.of(new SlittingProblem.Order("wide", 4502, 1000, 2, "A"),
                        new SlittingProblem.Order("narrow", 3703, 1000, 1, "A")), 30,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, List.of(new SlittingProblem.CandidateRollWidth(4702, wideRolls),
                        new SlittingProblem.CandidateRollWidth(3903, 1))).withSoftFloor(4200, 0);
    }

    private static void verifyCandidatePool(ISlittingSolverEngine engine) {
        var problem = poolProblem(2);
        var result = engine.solve(problem);
        SlittingValidation.validateResult(problem, result);
        assertEquals("FEASIBLE", result.status());
        assertTrue(result.fulfillment().stream().allMatch(f -> f.missing() == 0 && f.overproduced() == 0));
        var rollsByUsableWidth = result.patterns().stream().collect(Collectors.groupingBy(
                SlittingResult.Pattern::rollWidthMm, Collectors.summingInt(SlittingResult.Pattern::repetitions)));
        assertEquals(Map.of(4502, 2, 3703, 1), rollsByUsableWidth);
        var summary = result.rangeAdaptation();
        assertNotNull(summary);
        assertEquals(problem.minWidthMm(), summary.effectiveMinWidthMm());
        assertEquals(0, summary.tailRollCount());
        assertEquals(0, summary.tailPatternCount());

        var shortStock = assertThrows(SlittingValidation.ValidationException.class,
                () -> SlittingValidation.validateResult(poolProblem(1), result));
        assertTrue(shortStock.getMessage().contains("超过可用上限"));
    }
}
