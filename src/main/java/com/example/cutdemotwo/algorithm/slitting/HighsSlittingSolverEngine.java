package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * 基于 HiGHS 的第一性原理规模自适应一维搭切求解引擎（{@code highs-1d}，零 Spring 依赖）。
 * <p>
 * 遵循 SPI 契约 {@link ISlittingSolverEngine}，主工程通过独立配置类装配并确保默认主引擎仍为 {@code ortools-1d}。
 * 当输入包含多规格母卷宽幅池、物理刀架硬约束或超过全量枚举安全上限时，自动安全委托
 * {@link ConstrainedSlittingSolver} 兜底，确保任意合法 {@link SlittingProblem} 均严格通过
 * {@link SlittingValidation#validateResult} 独立验真。
 */
public class HighsSlittingSolverEngine implements ISlittingSolverEngine, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(HighsSlittingSolverEngine.class);
    public static final String ENGINE_TYPE = "highs-1d";

    /** 内部求解诊断信息：真实暴露 L1 车数下界证明与中小规模 L2 刀组全球最优证明。 */
    public record Diagnostics(
            int rollsLowerBound,
            boolean l1RollsOptimalProven,
            int patternsLowerBound,
            boolean l2PatternsOptimalProven,
            String channel,
            String backend,
            long elapsedMs,
            int enumeratedPatterns,
            int lpCalls,
            int selectedPatterns
    ) {}

    /** 带数学最优性证明诊断的完整求解返回。 */
    public record SolveOutcome(SlittingResult result, Diagnostics diagnostics) {}

    private final HighsProcessBridge bridge;

    public HighsSlittingSolverEngine() {
        this(new HighsProcessBridge());
    }

    /** 显式指定原生 {@code highs} 二进制路径（面向裸跑 Ubuntu，不依赖全局系统属性）。 */
    public HighsSlittingSolverEngine(Path highsBinaryPath) {
        this(new HighsProcessBridge(highsBinaryPath == null ? null : highsBinaryPath.toString(), null, true));
    }

    HighsSlittingSolverEngine(HighsProcessBridge bridge) {
        this.bridge = bridge;
    }

    @Override
    public String getEngineType() {
        return ENGINE_TYPE;
    }

    @Override
    public boolean isAvailable() {
        return bridge.isAvailable();
    }

    String detectedBackend() {
        return bridge.detectBackend().label();
    }

    @Override
    public void close() {
        bridge.close();
    }

    @Override
    public SlittingResult solve(SlittingProblem problem) {
        return solveWithDiagnostics(problem).result();
    }

    /** 执行求解并返回符合全站契约的 {@link SlittingResult} 及完整数学证明诊断 {@link Diagnostics}。 */
    public SolveOutcome solveWithDiagnostics(SlittingProblem problem) {
        SlittingValidation.validateProblem(problem);
        ComputationCancellation.check();

        long startedNanos = System.nanoTime();
        long totalMs = Math.max(1_000L, problem.timeLimitSeconds() * 1000L);
        long deadlineNanos = startedNanos + TimeUnit.MILLISECONDS.toNanos(totalMs);

        if (SoftFloorSlittingPlanner.needsCountedEnumeration(problem)) {
            return delegateToConstrainedFallback(problem, startedNanos, deadlineNanos, "高刀数工单转入按规格计数枚举");
        }
        if (requiresPhysicalOrMultiRollFallback(problem)) {
            return delegateToConstrainedFallback(problem, startedNanos, deadlineNanos, "多宽母卷或物理刀架硬约束");
        }

        if (!bridge.isAvailable()) {
            throw new IllegalStateException("HiGHS 求解后端不可用（未检测到可执行 highs 二进制或 Python+SciPy 环境）");
        }

        HighsExactSlittingPlanner.PlanOutcome outcome =
                HighsExactSlittingPlanner.plan(problem, bridge, startedNanos, deadlineNanos);
        if (!outcome.fallbackRecommended() && outcome.result() != null) {
            return new SolveOutcome(outcome.result(), outcome.diagnostics());
        }

        return delegateToConstrainedFallback(
                problem, startedNanos, deadlineNanos,
                outcome.fallbackReason() != null ? outcome.fallbackReason() : "精确空间回退兜底");
    }

    static boolean requiresPhysicalOrMultiRollFallback(SlittingProblem problem) {
        return problem.hasCandidateRollWidths()
                || problem.maxKnives() != null
                || problem.minBladeSpacingMm() != null
                || problem.hasForbiddenNarrowEdge()
                || problem.effectiveKerfMm() > 0;
    }

    private SolveOutcome delegateToConstrainedFallback(
            SlittingProblem problem,
            long startedNanos,
            long deadlineNanos,
            String reason
    ) {
        long remMs = Math.max(500L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
        log.info("HiGHS engine falling back to ConstrainedSlittingSolver: reason={}, remainingMs={}", reason, remMs);
        SlittingProblem strict = problem.softMinWidthMm() == null ? problem : problem.withSoftFloor(null, null);
        SlittingResult raw = ConstrainedSlittingSolver.solve(strict, remMs);
        SlittingResult.BatchRegularizationSummary regFallback = problem.isBatchRegularizationEnabled()
                ? SlittingBatchRegularizationPlanner.buildFallbackSummary(
                        problem, raw.patterns(), reason + "，已自动回退标准约束求解")
                : null;
        SlittingResult tagged = new SlittingResult(
                raw.schemaVersion(),
                raw.unit(),
                ENGINE_TYPE,
                "highs-fallback-constrained",
                raw.status(),
                false,
                raw.patterns(),
                raw.fulfillment(),
                raw.pieceAreaMm2(),
                raw.motherAreaMm2(),
                raw.usableAreaMm2(),
                raw.totalOverproduced(),
                raw.estimatedKnifeChanges(),
                raw.knifeChangesSaved(),
                regFallback,
                raw.sequenceGroupSummary()
        );
        tagged = SoftFloorSlittingPlanner.summarize(problem, tagged, java.util.List.of());
        SlittingValidation.validateResult(problem, tagged);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        int cars = tagged.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
        var diag = new Diagnostics(
                cars,
                false,
                tagged.patterns().size(),
                false,
                "FALLBACK_CONSTRAINED",
                "fallback-ortools",
                elapsedMs,
                0,
                0,
                tagged.patterns().size()
        );
        return new SolveOutcome(tagged, diag);
    }
}
