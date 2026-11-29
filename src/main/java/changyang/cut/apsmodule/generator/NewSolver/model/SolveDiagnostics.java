package changyang.cut.apsmodule.generator.NewSolver.model;

/**
 * 单次或单分组 A 层求解的理论最优性证明与通道诊断摘要。
 */
public record SolveDiagnostics(
        int rollsLowerBound,
        boolean l1RollsOptimalProven,
        int patternsLowerBound,
        boolean l2PatternsOptimalProven,
        String channel,
        String backend,
        int fullSpacePatternCount,
        boolean fullSpaceComplete,
        long elapsedMs) {

    public static SolveDiagnostics none(String channel, long elapsedMs) {
        return new SolveDiagnostics(0, false, 0, false, channel, "SCIP", 0, false, elapsedMs);
    }
}
