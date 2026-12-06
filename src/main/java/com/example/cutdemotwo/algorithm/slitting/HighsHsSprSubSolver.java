package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * HiGHS（原生二进制 / 温热 SciPy Worker）通用稀疏规划子问题求解适配器。
 */
final class HighsHsSprSubSolver implements HsSprSubSolver {
    private final HighsProcessBridge bridge;
    private int lpCalls;

    int lpCalls() {
        return lpCalls;
    }

    HighsHsSprSubSolver(HighsProcessBridge bridge) {
        this.bridge = bridge;
    }

    @Override
    public LpResult solveLp(LpModel model, long deadlineNanos) {
        return solveLp(model, deadlineNanos, false);
    }

    LpResult solvePricingLp(LpModel model, long deadlineNanos) {
        return solveLp(model, deadlineNanos, true);
    }

    private HighsProcessBridge.GenericSolveRequest toLpRequest(LpModel model, double sec) {
        return new HighsProcessBridge.GenericSolveRequest(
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
    }

    private LpResult solveLp(LpModel model, long deadlineNanos, boolean pricing) {
        long remMs = remainingBudgetMs(deadlineNanos);
        if (remMs <= 80L) {
            return new LpResult(false, false, Double.NaN, new double[model.numVars()]);
        }
        long ipcMarginMs = Math.min(350L, Math.max(60L, remMs / 6));
        long solverMs = Math.max(40L, Math.min(15_000L, remMs - ipcMarginMs));
        double sec = Math.max(0.05, solverMs / 1000.0);
        HighsProcessBridge.GenericSolveRequest req = toLpRequest(model, sec);
        lpCalls++;
        HighsProcessBridge.NativeSolution sol = pricing
                ? bridge.solveGeneric(req, deadlineNanos, true) : bridge.solveGeneric(req, deadlineNanos);
        return new LpResult(sol.optimal(), sol.feasible(), sol.objective(), sol.values());
    }

    @Override
    public List<LpResult> solveLpBatch(List<LpModel> models, long deadlineNanos) {
        if (models == null || models.isEmpty()) {
            return List.of();
        }
        if (models.size() == 1) {
            return List.of(solveLp(models.get(0), deadlineNanos));
        }
        long remMs = remainingBudgetMs(deadlineNanos);
        if (remMs <= 80L) {
            List<LpResult> out = new ArrayList<>(models.size());
            for (LpModel m : models) {
                out.add(new LpResult(false, false, Double.NaN, new double[m.numVars()]));
            }
            return out;
        }
        long ipcMarginMs = Math.min(350L, Math.max(60L, remMs / 6));
        long solverMs = Math.max(40L, Math.min(15_000L, remMs - ipcMarginMs));
        double sec = Math.max(0.05, solverMs / 1000.0);
        List<HighsProcessBridge.GenericSolveRequest> reqs = new ArrayList<>(models.size());
        for (LpModel m : models) {
            reqs.add(toLpRequest(m, sec));
        }
        lpCalls += models.size();
        List<HighsProcessBridge.NativeSolution> sols = bridge.solveLpBatch(reqs, deadlineNanos);
        List<LpResult> out = new ArrayList<>(sols.size());
        for (HighsProcessBridge.NativeSolution sol : sols) {
            out.add(new LpResult(sol.optimal(), sol.feasible(), sol.objective(), sol.values()));
        }
        return out;
    }

    @Override
    public MipResult solveMip(MipModel model, long deadlineNanos) {
        long remMs = remainingBudgetMs(deadlineNanos);
        if (remMs <= 80L) {
            return new MipResult(false, false, Double.NaN, new double[model.numVars()]);
        }
        long ipcMarginMs = Math.min(350L, Math.max(60L, remMs / 6));
        long maxSafeMs = Math.max(40L, remMs - ipcMarginMs);
        long targetMs = model.timeLimitMs() > 0 ? Math.min(model.timeLimitMs(), maxSafeMs) : maxSafeMs;
        double sec = Math.max(0.05, targetMs / 1000.0);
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

    private static long remainingBudgetMs(long deadlineNanos) {
        if (deadlineNanos <= 0L) {
            return 20_000L;
        }
        return TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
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
