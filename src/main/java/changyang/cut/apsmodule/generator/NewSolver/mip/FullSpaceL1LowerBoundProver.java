package changyang.cut.apsmodule.generator.NewSolver.mip;

import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;

/**
 * 基于全量合法花型空间的 L1 最小车数全局精确下界证明器（GLOP 优先，异常自动回退 CLP）。
 *
 * <p>在紧凑数组表示的完整无截断花型空间上求解无截断等式/覆盖 LP 松弛：
 * {@code Z_LB = ceil(z_LP - 1e-7)}。若整数解车数 {@code Z == Z_LB}，
 * 则从数学上严格证明当前车数已达该可行空间内的理论全局下界。</p>
 */
public final class FullSpaceL1LowerBoundProver {

    private static final Logger log = LoggerFactory.getLogger(FullSpaceL1LowerBoundProver.class);
    private static final double CEIL_EPSILON = 1e-7;

    public record L1BoundResult(
            boolean proven,
            boolean infeasible,
            double lpObjective,
            int rollsLowerBound,
            String backend,
            long elapsedMs) {

        public static L1BoundResult unavailable(long elapsedMs) {
            return new L1BoundResult(false, false, Double.NaN, 0, "NONE", elapsedMs);
        }
    }

    private FullSpaceL1LowerBoundProver() {
    }

    /**
     * 在完整紧凑花型空间上计算精确 LP 车数下界。
     *
     * @param space           完整合法花型空间（要求 {@code space.isComplete() == true}）
     * @param maxOverCap      允许的总超产上界（0 表示严格零超产等式 LP）
     * @param timeLimitMs     LP 求解时间上限（ms）
     * @return L1 下界证明结果
     */
    public static L1BoundResult computeLowerBound(
            CompactPatternSpace space,
            int maxOverCap,
            long timeLimitMs) {
        long startedAt = System.currentTimeMillis();
        if (space == null || !space.isComplete() || space.patternCount() <= 0 || space.widthCount() <= 0) {
            return L1BoundResult.unavailable(0L);
        }
        OrToolsNativeLoader.ensureLoaded();

        L1BoundResult glopResult = solveWithBackend("GLOP", space, maxOverCap, timeLimitMs, startedAt);
        if (glopResult.proven() || glopResult.infeasible()) {
            return glopResult;
        }
        long remainingMs = Math.max(500L, timeLimitMs - (System.currentTimeMillis() - startedAt));
        log.info("L1 lower-bound GLOP did not reach OPTIMAL (backend={}), falling back to CLP", glopResult.backend());
        return solveWithBackend("CLP", space, maxOverCap, remainingMs, startedAt);
    }

    /**
     * 在完整合法花型空间上求解最小总超产 LP 下界 {@code ceil(min sum(o_i) - 1e-7)}，
     * 用于在零超产不可行时严格证明当前超产层 {@code actualOver} 已达全局下界。
     */
    public static int computeMinOverLowerBound(
            CompactPatternSpace space,
            int maxOverCap,
            long timeLimitMs) {
        if (space == null || !space.isComplete() || space.patternCount() <= 0 || maxOverCap <= 0) {
            return 0;
        }
        OrToolsNativeLoader.ensureLoaded();
        for (String backend : new String[] {"GLOP", "CLP"}) {
            MPSolver solver = null;
            try {
                solver = MPSolver.createSolver(backend);
                if (solver == null) {
                    continue;
                }
                try {
                    solver.setNumThreads(1);
                } catch (Exception ignored) {
                }
                int widthCount = space.widthCount();
                MPConstraint[] demandConstraints = new MPConstraint[widthCount];
                for (int w = 0; w < widthCount; w++) {
                    int d = space.demandAt(w);
                    demandConstraints[w] = solver.makeConstraint(d, d, "d_" + w);
                }
                MPObjective objective = solver.objective();
                for (int w = 0; w < widthCount; w++) {
                    if (space.isAllowOver(w)) {
                        MPVariable ov = solver.makeNumVar(0.0, maxOverCap, "o_" + w);
                        demandConstraints[w].setCoefficient(ov, -1.0);
                        objective.setCoefficient(ov, 1.0);
                    }
                }
                for (int p = 0; p < space.patternCount(); p++) {
                    int ub = space.upperBound(p);
                    if (ub <= 0) {
                        continue;
                    }
                    MPVariable x = solver.makeNumVar(0.0, ub, "x_" + p);
                    for (int off = space.rowStart(p); off < space.rowEnd(p); off++) {
                        demandConstraints[space.widthIndexAtOffset(off)]
                                .setCoefficient(x, space.countAtOffset(off));
                    }
                }
                objective.setMinimization();
                solver.setTimeLimit(Math.max(500L, timeLimitMs));
                MPSolver.ResultStatus status = solver.solve();
                if (status == MPSolver.ResultStatus.OPTIMAL) {
                    return Math.max(0, (int) Math.ceil(objective.value() - CEIL_EPSILON));
                }
            } catch (Exception ignored) {
            } finally {
                if (solver != null) {
                    solver.delete();
                }
            }
        }
        return -1;
    }

    private static L1BoundResult solveWithBackend(
            String backend,
            CompactPatternSpace space,
            int maxOverCap,
            long timeLimitMs,
            long startedAt) {
        MPSolver solver = null;
        try {
            solver = MPSolver.createSolver(backend);
            if (solver == null) {
                return L1BoundResult.unavailable(System.currentTimeMillis() - startedAt);
            }
            try {
                solver.setNumThreads(1);
            } catch (Exception ignored) {
            }

            int widthCount = space.widthCount();
            int patternCount = space.patternCount();
            int safeOverCap = Math.max(0, maxOverCap);

            MPConstraint[] demandConstraints = new MPConstraint[widthCount];
            for (int w = 0; w < widthCount; w++) {
                int d = space.demandAt(w);
                demandConstraints[w] = solver.makeConstraint(d, d, "d_" + w);
            }

            MPConstraint overCapConstraint = null;
            if (safeOverCap > 0) {
                overCapConstraint = solver.makeConstraint(0.0, safeOverCap, "over_cap");
                for (int w = 0; w < widthCount; w++) {
                    if (space.isAllowOver(w)) {
                        MPVariable ov = solver.makeNumVar(0.0, safeOverCap, "o_" + w);
                        demandConstraints[w].setCoefficient(ov, -1.0);
                        overCapConstraint.setCoefficient(ov, 1.0);
                    }
                }
            }

            MPObjective objective = solver.objective();
            for (int p = 0; p < patternCount; p++) {
                int ub = space.upperBound(p);
                if (ub <= 0) {
                    continue;
                }
                MPVariable x = solver.makeNumVar(0.0, ub, "x_" + p);
                int start = space.rowStart(p);
                int end = space.rowEnd(p);
                for (int off = start; off < end; off++) {
                    demandConstraints[space.widthIndexAtOffset(off)]
                            .setCoefficient(x, space.countAtOffset(off));
                }
                objective.setCoefficient(x, 1.0);
            }
            objective.setMinimization();
            solver.setTimeLimit(Math.max(500L, timeLimitMs));

            MPSolver.ResultStatus status = solver.solve();
            long elapsed = System.currentTimeMillis() - startedAt;
            if (status == MPSolver.ResultStatus.OPTIMAL) {
                double lpObj = objective.value();
                int lb = Math.max(0, (int) Math.ceil(lpObj - CEIL_EPSILON));
                log.info("Full-space L1 LP proven: backend={}, patterns={}, overCap={}, lpObj={}, Z_LB={}, elapsedMs={}",
                        backend, patternCount, safeOverCap, String.format("%.6f", lpObj), lb, elapsed);
                return new L1BoundResult(true, false, lpObj, lb, backend, elapsed);
            }
            if (status == MPSolver.ResultStatus.INFEASIBLE) {
                log.info("Full-space L1 LP infeasible: backend={}, patterns={}, overCap={}, elapsedMs={}",
                        backend, patternCount, safeOverCap, elapsed);
                return new L1BoundResult(false, true, Double.POSITIVE_INFINITY, Integer.MAX_VALUE, backend, elapsed);
            }
            log.warn("Full-space L1 LP returned {} on backend={} (patterns={}, elapsedMs={})",
                    status, backend, patternCount, elapsed);
            return L1BoundResult.unavailable(elapsed);
        } catch (Exception e) {
            log.warn("Full-space L1 LP failed on backend={}: {}", backend, e.getMessage());
            return L1BoundResult.unavailable(System.currentTimeMillis() - startedAt);
        } finally {
            if (solver != null) {
                solver.delete();
            }
        }
    }
}
