package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;

import java.util.concurrent.TimeUnit;

/**
 * 纯 Java OR-Tools（GLOP + SCIP 9.10）子问题求解适配器：
 * 显式锁定单线程、固定随机种子 {@code randomseedshift=0}、节点受限 {@code limits/nodes} 及热启 {@code setHint}。
 */
final class OrToolsHsSprSubSolver implements HsSprSubSolver {

    OrToolsHsSprSubSolver() {
        OrToolsNativeLoader.ensureLoaded();
    }

    @Override
    public double roundScale() {
        return 0.65;
    }

    @Override
    public LpResult solveLp(LpModel model, long deadlineNanos) {
        ComputationCancellation.check();
        MPSolver solver = MPSolver.createSolver("GLOP");
        if (solver == null) {
            throw new IllegalStateException("无法创建 OR-Tools GLOP LP 求解器");
        }
        try {
            trySetSingleThread(solver);
            long remMs = Math.max(150L, Math.min(15_000L, remainingMs(deadlineNanos)));
            solver.setTimeLimit(remMs);

            MPVariable[] vars = new MPVariable[model.numVars()];
            for (int j = 0; j < model.numVars(); j++) {
                double lb = model.lb() == null ? 0.0 : model.lb()[j];
                double ub = model.ub() == null ? Double.POSITIVE_INFINITY : model.ub()[j];
                vars[j] = solver.makeNumVar(lb, ub, "x_" + j);
            }

            MPConstraint[] cons = buildConstraints(
                    solver, model.numVars(), model.numRows(), model.rowSense(), model.rhs(),
                    model.colPtr(), model.rowIdx(), model.rowVal(), vars);

            MPObjective objective = solver.objective();
            objective.setMinimization();
            for (int j = 0; j < model.numVars(); j++) {
                if (model.obj()[j] != 0.0) {
                    objective.setCoefficient(vars[j], model.obj()[j]);
                }
            }

            MPSolver.ResultStatus status = solver.solve();
            boolean optimal = status == MPSolver.ResultStatus.OPTIMAL;
            boolean feasible = optimal || status == MPSolver.ResultStatus.FEASIBLE;
            double[] values = new double[model.numVars()];
            if (feasible) {
                for (int j = 0; j < model.numVars(); j++) {
                    values[j] = vars[j].solutionValue();
                }
            }
            return new LpResult(optimal, feasible, feasible ? objective.value() : Double.NaN, values);
        } finally {
            solver.delete();
        }
    }

    @Override
    public MipResult solveMip(MipModel model, long deadlineNanos) {
        ComputationCancellation.check();
        MPSolver solver = MPSolver.createSolver("SCIP");
        if (solver == null) {
            throw new IllegalStateException("无法创建 OR-Tools SCIP MIP 求解器");
        }
        try {
            trySetSingleThread(solver);
            long remMs = remainingMs(deadlineNanos);
            long safeTl = Math.max(120L, Math.min(model.timeLimitMs() > 0 ? model.timeLimitMs() : 20_000L, remMs));
            solver.setTimeLimit(safeTl);

            StringBuilder params = new StringBuilder();
            params.append("randomization/randomseedshift = 0\n");
            params.append("limits/gap = 0.0\n");
            if (model.nodeLimit() > 0) {
                params.append("limits/nodes = ").append(model.nodeLimit()).append('\n');
            }
            solver.setSolverSpecificParametersAsString(params.toString());

            MPVariable[] vars = new MPVariable[model.numVars()];
            for (int j = 0; j < model.numVars(); j++) {
                double lb = model.lb() == null ? 0.0 : model.lb()[j];
                double ub = model.ub() == null ? Double.POSITIVE_INFINITY : model.ub()[j];
                boolean isInt = model.integerVar() != null && model.integerVar()[j];
                if (isInt) {
                    vars[j] = (lb == 0.0 && ub == 1.0)
                            ? solver.makeBoolVar("y_" + j)
                            : solver.makeIntVar(lb, ub, "i_" + j);
                } else {
                    vars[j] = solver.makeNumVar(lb, ub, "x_" + j);
                }
            }

            buildConstraints(
                    solver, model.numVars(), model.numRows(), model.rowSense(), model.rhs(),
                    model.colPtr(), model.rowIdx(), model.rowVal(), vars);

            MPObjective objective = solver.objective();
            objective.setMinimization();
            for (int j = 0; j < model.numVars(); j++) {
                if (model.obj()[j] != 0.0) {
                    objective.setCoefficient(vars[j], model.obj()[j]);
                }
            }

            if (model.warmStartValues() != null && model.warmStartValues().length == model.numVars()) {
                solver.setHint(vars, model.warmStartValues());
            }

            MPSolver.ResultStatus status = solver.solve();
            boolean optimal = status == MPSolver.ResultStatus.OPTIMAL;
            boolean feasible = optimal || status == MPSolver.ResultStatus.FEASIBLE;
            double[] values = new double[model.numVars()];
            if (feasible) {
                for (int j = 0; j < model.numVars(); j++) {
                    values[j] = vars[j].solutionValue();
                }
            }
            return new MipResult(optimal, feasible, feasible ? objective.value() : Double.NaN, values);
        } finally {
            solver.delete();
        }
    }

    private static MPConstraint[] buildConstraints(
            MPSolver solver,
            int numVars,
            int numRows,
            RowSense[] rowSense,
            double[] rhs,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            MPVariable[] vars
    ) {
        MPConstraint[] cons = new MPConstraint[numRows];
        for (int r = 0; r < numRows; r++) {
            double v = rhs[r];
            cons[r] = switch (rowSense[r]) {
                case EQ -> solver.makeConstraint(v, v, "c_" + r);
                case LE -> solver.makeConstraint(Double.NEGATIVE_INFINITY, v, "c_" + r);
                case GE -> solver.makeConstraint(v, Double.POSITIVE_INFINITY, "c_" + r);
            };
        }
        for (int j = 0; j < numVars; j++) {
            int start = colPtr[j];
            int end = colPtr[j + 1];
            MPVariable var = vars[j];
            for (int k = start; k < end; k++) {
                double coeff = rowVal[k];
                if (coeff != 0.0) {
                    cons[rowIdx[k]].setCoefficient(var, coeff);
                }
            }
        }
        return cons;
    }

    private static void trySetSingleThread(MPSolver solver) {
        try {
            solver.setNumThreads(1);
        } catch (Exception ignored) {
            // ignore on backends that fix thread count
        }
    }

    private static long remainingMs(long deadlineNanos) {
        if (deadlineNanos <= 0L) {
            return 20_000L;
        }
        return Math.max(100L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }
}
