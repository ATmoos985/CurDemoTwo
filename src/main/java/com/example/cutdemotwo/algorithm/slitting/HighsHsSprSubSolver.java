package com.example.cutdemotwo.algorithm.slitting;

import java.util.concurrent.TimeUnit;

/**
 * HiGHS（原生二进制 / 温热 SciPy Worker）通用稀疏规划子问题求解适配器。
 */
final class HighsHsSprSubSolver implements HsSprSubSolver {
    private final HighsProcessBridge bridge;

    HighsHsSprSubSolver(HighsProcessBridge bridge) {
        this.bridge = bridge;
    }

    @Override
    public LpResult solveLp(LpModel model, long deadlineNanos) {
        long remMs = Math.max(100L, Math.min(15_000L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())));
        double sec = Math.max(0.1, remMs / 1000.0);
        HighsProcessBridge.GenericSolveRequest req = new HighsProcessBridge.GenericSolveRequest(
                false,
                model.numVars(),
                model.numRows(),
                model.obj(),
                model.lb(),
                model.ub(),
                new boolean[model.numVars()],
                toMpsSense(model.rowSense()),
                model.rhs(),
                model.colPtr(),
                model.rowIdx(),
                model.rowVal(),
                0,
                sec
        );
        HighsProcessBridge.NativeSolution sol = bridge.solveGeneric(req, deadlineNanos);
        return new LpResult(sol.optimal(), sol.feasible(), sol.objective(), sol.values());
    }

    @Override
    public MipResult solveMip(MipModel model, long deadlineNanos) {
        long remMs = Math.max(100L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
        long targetMs = model.timeLimitMs() > 0 ? Math.min(model.timeLimitMs(), remMs) : remMs;
        double sec = Math.max(0.1, targetMs / 1000.0);
        HighsProcessBridge.GenericSolveRequest req = new HighsProcessBridge.GenericSolveRequest(
                true,
                model.numVars(),
                model.numRows(),
                model.obj(),
                model.lb(),
                model.ub(),
                model.integerVar(),
                toMpsSense(model.rowSense()),
                model.rhs(),
                model.colPtr(),
                model.rowIdx(),
                model.rowVal(),
                model.nodeLimit(),
                sec
        );
        HighsProcessBridge.NativeSolution sol = bridge.solveGeneric(req, deadlineNanos);
        return new MipResult(sol.optimal(), sol.feasible(), sol.objective(), sol.values());
    }

    private static HighsProcessBridge.MpsSense[] toMpsSense(RowSense[] senses) {
        HighsProcessBridge.MpsSense[] out = new HighsProcessBridge.MpsSense[senses.length];
        for (int i = 0; i < senses.length; i++) {
            out[i] = switch (senses[i]) {
                case EQ -> HighsProcessBridge.MpsSense.EQ;
                case LE -> HighsProcessBridge.MpsSense.LE;
                case GE -> HighsProcessBridge.MpsSense.GE;
            };
        }
        return out;
    }
}
