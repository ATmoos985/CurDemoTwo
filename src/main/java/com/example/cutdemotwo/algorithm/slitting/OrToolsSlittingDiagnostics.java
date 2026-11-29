package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.generator.NewSolver.model.SolveDiagnostics;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;

/**
 * OR-Tools 1D v2 内部求解最优性证明与通道诊断结构（不改变对外 {@link SlittingResult} 契约）。
 */
public record OrToolsSlittingDiagnostics(
        int rollsLowerBound,
        boolean l1RollsOptimalProven,
        int patternsLowerBound,
        boolean l2PatternsOptimalProven,
        String channel,
        String backend,
        int fullSpacePatternCount,
        boolean fullSpaceComplete,
        long elapsedMs) {

    public record DetailedResult(
            SlittingResult result,
            OrToolsSlittingDiagnostics diagnostics) {
    }

    public static OrToolsSlittingDiagnostics none(String channel, long elapsedMs) {
        return new OrToolsSlittingDiagnostics(0, false, 0, false, channel, "SCIP", 0, false, elapsedMs);
    }

    static OrToolsSlittingDiagnostics fromKernel(SolveDiagnostics diag, long fallbackElapsedMs) {
        if (diag == null) {
            return none("NONE", fallbackElapsedMs);
        }
        return new OrToolsSlittingDiagnostics(
                diag.rollsLowerBound(),
                diag.l1RollsOptimalProven(),
                diag.patternsLowerBound(),
                diag.l2PatternsOptimalProven(),
                diag.channel(),
                diag.backend(),
                diag.fullSpacePatternCount(),
                diag.fullSpaceComplete(),
                diag.elapsedMs() > 0L ? diag.elapsedMs() : fallbackElapsedMs);
    }
}
