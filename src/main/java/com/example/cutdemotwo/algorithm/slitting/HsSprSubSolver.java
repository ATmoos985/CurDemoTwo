package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code HS-SPR v4} 序号组优化器共享稀疏规划求解器抽象接口（零 Spring/业务依赖）。
 * <p>
 * 支持两种引擎后端实现：
 * <ul>
 *   <li>{@code OrToolsHsSprSubSolver}：纯 Java OR-Tools GLOP + SCIP 9.10（单线程、节点受限、支持热启）；</li>
 *   <li>{@code HighsHsSprSubSolver}：原生 HiGHS 二进制或温热常驻 SciPy HiGHS Worker。</li>
 * </ul>
 */
interface HsSprSubSolver {
    enum RowSense {
        EQ, LE, GE
    }

    record LpModel(
            int numVars,
            int numRows,
            double[] obj,
            double[] lb,
            double[] ub,
            RowSense[] rowSense,
            double[] rhs,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal
    ) {}

    record LpResult(
            boolean optimal,
            boolean feasible,
            double objective,
            double[] values
    ) {}

    record MipModel(
            int numVars,
            int numRows,
            double[] obj,
            double[] lb,
            double[] ub,
            boolean[] integerVar,
            RowSense[] rowSense,
            double[] rhs,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            double[] warmStartValues,
            int nodeLimit,
            long timeLimitMs
    ) {}

    record MipResult(
            boolean optimal,
            boolean feasible,
            double objective,
            double[] values
    ) {}

    default double roundScale() {
        return 1.0;
    }

    LpResult solveLp(LpModel model, long deadlineNanos);

    default List<LpResult> solveLpBatch(List<LpModel> models, long deadlineNanos) {
        List<LpResult> out = new ArrayList<>(models.size());
        for (LpModel m : models) {
            out.add(solveLp(m, deadlineNanos));
        }
        return out;
    }

    MipResult solveMip(MipModel model, long deadlineNanos);
}
