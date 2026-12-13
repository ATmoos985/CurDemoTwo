package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 进程内原生 C++ LP（通过已内置 OR-Tools GLOP + CLP 兜底）极速求解通道（零 Spring/Jakarta/Jackson、零 Python 子进程）。
 * <p>
 * 仅处理纯连续 LP（单次稀疏 LP 与同构矩阵批量 LP，单次建图 + 原地更新目标系数与边界做热启动复用）；
 * 全部 MIP 仍严格交由真实 HiGHS（温热 SciPy Worker / 原生 highs 二进制）求解。
 */
final class HighsInProcessSolver {
    private static volatile Boolean cachedAvailable;

    private HighsInProcessSolver() {}

    static boolean isAvailable() {
        Boolean cached = cachedAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (HighsInProcessSolver.class) {
            if (cachedAvailable != null) {
                return cachedAvailable;
            }
            boolean ok = false;
            try {
                OrToolsNativeLoader.ensureLoaded();
                MPSolver probe = MPSolver.createSolver("GLOP");
                if (probe != null) {
                    probe.delete();
                    ok = true;
                }
            } catch (Throwable ignored) {
                ok = false;
            }
            cachedAvailable = ok;
            return ok;
        }
    }

    static boolean canHandleGeneric(HighsProcessBridge.GenericSolveRequest req) {
        return req != null && !req.mip() && isAvailable();
    }

    static HighsProcessBridge.NativeSolution solveGeneric(
            HighsProcessBridge.GenericSolveRequest req,
            long deadlineNanos
    ) {
        if (req == null || req.mip()) {
            throw new IllegalArgumentException("进程内 LP 通道仅支持纯连续 LP 请求");
        }
        return solveLp(req, deadlineNanos);
    }

    static HighsProcessBridge.NativeSolution solveLp(
            HighsProcessBridge.GenericSolveRequest req,
            long deadlineNanos
    ) {
        ComputationCancellation.check();
        long remMs = HighsProcessBridge.remainingMillis(deadlineNanos);
        long budgetMs = resolveTimeLimitMs(req.timeLimitSec(), remMs, 50L);
        OrToolsNativeLoader.ensureLoaded();
        HighsProcessBridge.NativeSolution glop = solveLpWithBackend("GLOP", req, budgetMs);
        if (glop != null && (glop.feasible()
                || "INFEASIBLE".equals(glop.status())
                || "UNBOUNDED".equals(glop.status()))) {
            return glop;
        }
        long fallbackRemMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (fallbackRemMs > 30L) {
            HighsProcessBridge.NativeSolution clp = solveLpWithBackend(
                    "CLP", req, resolveTimeLimitMs(req.timeLimitSec(), fallbackRemMs, 30L));
            if (clp != null) {
                return clp;
            }
        }
        if (glop != null) {
            return glop;
        }
        throw new IllegalStateException("进程内 GLOP/CLP LP 求解器初始化失败");
    }

    private static HighsProcessBridge.NativeSolution solveLpWithBackend(
            String backend,
            HighsProcessBridge.GenericSolveRequest req,
            long budgetMs
    ) {
        MPSolver solver = MPSolver.createSolver(backend);
        if (solver == null) {
            return null;
        }
        try {
            trySetSingleThread(solver);
            int n = req.numVars();
            MPVariable[] vars = createVariables(solver, req);
            populateConstraints(solver, vars, req);
            MPObjective objective = solver.objective();
            objective.setMinimization();
            for (int j = 0; j < n; j++) {
                double c = req.obj()[j];
                if (c != 0.0) {
                    objective.setCoefficient(vars[j], c);
                }
            }
            solver.setTimeLimit(budgetMs);
            MPSolver.ResultStatus status = solver.solve();
            return toSolution(status, objective, vars);
        } finally {
            solver.delete();
        }
    }

    static List<HighsProcessBridge.NativeSolution> solveLpBatch(
            List<HighsProcessBridge.GenericSolveRequest> requests,
            long deadlineNanos
    ) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        if (requests.size() == 1) {
            return List.of(solveLp(requests.get(0), deadlineNanos));
        }
        ComputationCancellation.check();
        HighsProcessBridge.remainingMillis(deadlineNanos);
        OrToolsNativeLoader.ensureLoaded();
        MPSolver solver = MPSolver.createSolver("GLOP");
        if (solver == null) {
            throw new IllegalStateException("进程内 GLOP 批量 LP 初始化失败");
        }
        try {
            trySetSingleThread(solver);
            HighsProcessBridge.GenericSolveRequest template = requests.get(0);
            int n = template.numVars();
            MPVariable[] vars = createVariables(solver, template);
            populateConstraints(solver, vars, template);
            MPObjective objective = solver.objective();
            objective.setMinimization();

            List<HighsProcessBridge.NativeSolution> results = new ArrayList<>(requests.size());
            double inf = MPSolver.infinity();
            for (int idx = 0; idx < requests.size(); idx++) {
                ComputationCancellation.check();
                long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remMs <= 5L) {
                    for (int k = idx; k < requests.size(); k++) {
                        results.add(new HighsProcessBridge.NativeSolution(
                                "TIME_LIMIT", false, false, 0.0, new double[requests.get(k).numVars()]));
                    }
                    break;
                }
                HighsProcessBridge.GenericSolveRequest item = requests.get(idx);
                if (idx > 0 && !isIsomorphicConstraintSystem(template, item)) {
                    results.add(solveLp(item, deadlineNanos));
                    continue;
                }
                double[] obj = item.obj();
                double[] lb = item.lb();
                double[] ub = item.ub();
                for (int j = 0; j < n; j++) {
                    objective.setCoefficient(vars[j], obj[j]);
                    if (idx > 0) {
                        vars[j].setBounds(clampBound(lb[j], -inf, inf), clampBound(ub[j], -inf, inf));
                    }
                }
                long budgetMs = resolveTimeLimitMs(item.timeLimitSec(), remMs, 20L);
                solver.setTimeLimit(budgetMs);
                MPSolver.ResultStatus status = solver.solve();
                HighsProcessBridge.NativeSolution sol = toSolution(status, objective, vars);
                if (!sol.feasible()
                        && !"INFEASIBLE".equals(sol.status())
                        && !"UNBOUNDED".equals(sol.status())) {
                    sol = solveLp(item, deadlineNanos);
                }
                results.add(sol);
            }
            return results;
        } finally {
            solver.delete();
        }
    }

    private static boolean isIsomorphicConstraintSystem(
            HighsProcessBridge.GenericSolveRequest template,
            HighsProcessBridge.GenericSolveRequest candidate
    ) {
        if (template.numVars() != candidate.numVars() || template.numRows() != candidate.numRows()) {
            return false;
        }
        if (template.rowSense() != candidate.rowSense() && !Arrays.equals(template.rowSense(), candidate.rowSense())) {
            return false;
        }
        if (template.rhs() != candidate.rhs() && !Arrays.equals(template.rhs(), candidate.rhs())) {
            return false;
        }
        if (template.colPtr() != candidate.colPtr() && !Arrays.equals(template.colPtr(), candidate.colPtr())) {
            return false;
        }
        if (template.rowIdx() != candidate.rowIdx() && !Arrays.equals(template.rowIdx(), candidate.rowIdx())) {
            return false;
        }
        return template.rowVal() == candidate.rowVal() || Arrays.equals(template.rowVal(), candidate.rowVal());
    }

    private static void trySetSingleThread(MPSolver solver) {
        try {
            solver.setNumThreads(1);
        } catch (Throwable ignored) {
            // 部分线性后端不支持显式线程数设置，忽略即可
        }
    }

    private static MPVariable[] createVariables(
            MPSolver solver,
            HighsProcessBridge.GenericSolveRequest req
    ) {
        int n = req.numVars();
        double inf = MPSolver.infinity();
        MPVariable[] vars = new MPVariable[n];
        double[] lb = req.lb();
        double[] ub = req.ub();
        for (int j = 0; j < n; j++) {
            double lo = clampBound(lb[j], -inf, inf);
            double hi = clampBound(ub[j], -inf, inf);
            vars[j] = solver.makeNumVar(lo, hi, "");
        }
        return vars;
    }

    private static void populateConstraints(
            MPSolver solver,
            MPVariable[] vars,
            HighsProcessBridge.GenericSolveRequest req
    ) {
        int m = req.numRows();
        int n = req.numVars();
        double inf = MPSolver.infinity();
        MPConstraint[] rows = new MPConstraint[m];
        HighsProcessBridge.MpsSense[] senses = req.rowSense();
        double[] rhs = req.rhs();
        for (int r = 0; r < m; r++) {
            double lo = switch (senses[r]) {
                case EQ, GE -> rhs[r];
                case LE -> -inf;
            };
            double hi = switch (senses[r]) {
                case EQ, LE -> rhs[r];
                case GE -> inf;
            };
            rows[r] = solver.makeConstraint(lo, hi, "");
        }
        int[] colPtr = req.colPtr();
        int[] rowIdx = req.rowIdx();
        double[] rowVal = req.rowVal();
        for (int j = 0; j < n; j++) {
            int start = colPtr[j];
            int end = colPtr[j + 1];
            MPVariable v = vars[j];
            for (int k = start; k < end; k++) {
                double val = rowVal[k];
                if (val != 0.0) {
                    rows[rowIdx[k]].setCoefficient(v, val);
                }
            }
        }
    }

    private static HighsProcessBridge.NativeSolution toSolution(
            MPSolver.ResultStatus status,
            MPObjective objective,
            MPVariable[] vars
    ) {
        int n = vars.length;
        boolean optimal = status == MPSolver.ResultStatus.OPTIMAL;
        boolean feasible = optimal || status == MPSolver.ResultStatus.FEASIBLE;
        String label = switch (status) {
            case OPTIMAL -> "OPTIMAL";
            case FEASIBLE -> "FEASIBLE";
            case INFEASIBLE -> "INFEASIBLE";
            case UNBOUNDED -> "UNBOUNDED";
            default -> "UNKNOWN";
        };
        double[] values = new double[n];
        double objVal = 0.0;
        if (feasible) {
            double rawObj = objective.value();
            objVal = Double.isFinite(rawObj) ? rawObj : 0.0;
            for (int j = 0; j < n; j++) {
                values[j] = vars[j].solutionValue();
            }
        }
        return new HighsProcessBridge.NativeSolution(label, optimal, feasible, objVal, values);
    }

    private static double clampBound(double value, double negInf, double posInf) {
        if (Double.isNaN(value)) {
            return 0.0;
        }
        if (value == Double.NEGATIVE_INFINITY) {
            return negInf;
        }
        if (value == Double.POSITIVE_INFINITY) {
            return posInf;
        }
        return value;
    }

    private static long resolveTimeLimitMs(double reqSec, long remMs, long minMs) {
        long requestedMs = Double.isFinite(reqSec) && reqSec > 0.0
                ? Math.max(minMs, Math.round(reqSec * 1000.0))
                : remMs;
        return Math.max(minMs, Math.min(requestedMs, remMs));
    }
}
