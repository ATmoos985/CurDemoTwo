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
 * <ol>
 *   <li>LP 求解：跳过海量变量/约束名 JNI 字符串构造，并对同构连续重加权 LP（IR-L1）复用底层 GLOP 实例做热启动单纯形；</li>
 *   <li>MIP 求解：显式锁定单线程、固定全部确定性随机种子及 CPU 时钟 {@code timing/clocktype=1}，
 *       关闭 OR-Tools SCIP+Glop 9.10 下存在单纯形基逆非确定性的 {@code gomory}/{@code strongcg} 割平面与时间敏感子 SCIP 启发式，
 *       按问题类型（无热启小节点物理种子 / GF(2) 离散基 / 带热启 LNS 邻域）分层调优 SCIP 割平面与快速启发式，并在小节点偶发无解时受控回退。</li>
 * </ol>
 */
final class OrToolsHsSprSubSolver implements HsSprSubSolver, AutoCloseable {

    static final String SCIP_DET_HEADER =
            "randomization/randomseedshift = 0\n"
          + "randomization/lpseed = 0\n"
          + "randomization/permutationseed = 0\n"
          + "timing/clocktype = 1\n"
          + "parallel/maxnthreads = 1\n"
          + "lp/threads = 1\n"
          + "separating/gomory/freq = -1\n"
          + "separating/strongcg/freq = -1\n"
          + "heuristics/alns/freq = -1\n"
          + "heuristics/dins/freq = -1\n"
          + "heuristics/gins/freq = -1\n"
          + "heuristics/localbranching/freq = -1\n"
          + "heuristics/undercover/freq = -1\n"
          + "heuristics/crossover/freq = -1\n"
          + "heuristics/mutation/freq = -1\n"
          + "heuristics/proximity/freq = -1\n"
          + "limits/gap = 0.0\n";

    /**
     * 无热启快速参数：关闭昂贵根节点割平面与重型启发式（rens/rins/dins/alns/undercover），
     * 强化快速潜行/舍入/Feasibility Pump，在 GF(2) 与物理种子上提速 3~15 倍。
     */
    static final String SCIP_FAST_NOCUTS_DIVE_PARAMS = SCIP_DET_HEADER
          + "separating/maxrounds = 0\n"
          + "separating/maxroundsroot = 0\n"
          + "presolving/maxrounds = 2\n"
          + "presolving/maxrestarts = 0\n"
          + "branching/relpscost/maxreliable = 1\n"
          + "heuristics/feaspump/freq = 1\n"
          + "heuristics/rounding/freq = 1\n"
          + "heuristics/simplerounding/freq = 1\n"
          + "heuristics/shifting/freq = 1\n"
          + "heuristics/coefdiving/freq = 1\n"
          + "heuristics/fracdiving/freq = 1\n"
          + "heuristics/linesearchdiving/freq = 1\n"
          + "heuristics/rens/freq = -1\n"
          + "heuristics/rins/freq = -1\n";

    /**
     * 极速根启发式参数：供超大规模高车数密度无热启小节点 MIP 第一阶段快速试探（约 350~450ms）。
     */
    static final String SCIP_ULTRAFAST_SEED_PARAMS = SCIP_DET_HEADER
          + "separating/maxrounds = 0\n"
          + "separating/maxroundsroot = 0\n"
          + "presolving/maxrounds = 1\n"
          + "presolving/maxrestarts = 0\n"
          + "branching/relpscost/maxreliable = 0\n"
          + "heuristics/feaspump/freq = 1\n"
          + "heuristics/rounding/freq = 1\n"
          + "heuristics/simplerounding/freq = 1\n"
          + "heuristics/shifting/freq = 1\n"
          + "heuristics/rens/freq = -1\n"
          + "heuristics/rins/freq = -1\n";

    /**
     * 全局 Polish 强化参数（长时限 >=10s 的带热启精修阶段）：沿用适度根割平面 + RINS/RENS 快速压减并限制 40 节点。
     */
    static final String SCIP_WARM_POLISH_PARAMS = SCIP_DET_HEADER
          + "limits/nodes = 40\n"
          + "limits/stallnodes = 20\n"
          + "separating/maxrounds = 0\n"
          + "separating/maxroundsroot = 2\n"
          + "separating/maxcutsroot = 60\n"
          + "presolving/maxrounds = 3\n"
          + "presolving/maxrestarts = 0\n"
          + "heuristics/rins/freq = 2\n"
          + "heuristics/rens/freq = 3\n"
          + "heuristics/rounding/freq = 1\n"
          + "heuristics/shifting/freq = 1\n";

    /**
     * 带热启局部 LNS / Polish 参数：保留 2 轮适度根割平面（60 条）与 RINS/RENS 快速压减，关闭重型子 SCIP 启发式。
     */
    static final String SCIP_WARM_LNS_PARAMS = SCIP_DET_HEADER
          + "separating/maxrounds = 0\n"
          + "separating/maxroundsroot = 2\n"
          + "separating/maxcutsroot = 60\n"
          + "presolving/maxrounds = 3\n"
          + "presolving/maxrestarts = 0\n"
          + "heuristics/rins/freq = 2\n"
          + "heuristics/rens/freq = 3\n"
          + "heuristics/rounding/freq = 1\n"
          + "heuristics/shifting/freq = 1\n";

    /**
     * 中高维（25..34 宽幅，如 53/86 单与 T29-50）统一确定性 LNS / 种子参数：
     * 限制 1 轮预处理与 1 轮根割平面，避免中小局部池退化为慢速无界割平面搜索，同时保障 100% 比特级确定性与稳定压组质量。
     */
    static final String SCIP_MIDHIGH_WARM_PARAMS = SCIP_DET_HEADER
          + "separating/maxrounds = 0\n"
          + "separating/maxroundsroot = 1\n"
          + "separating/maxcutsroot = 60\n"
          + "presolving/maxrounds = 1\n"
          + "presolving/maxrestarts = 0\n"
          + "heuristics/rins/freq = 2\n"
          + "heuristics/rens/freq = 3\n"
          + "heuristics/rounding/freq = 1\n"
          + "heuristics/shifting/freq = 1\n";

    /**
     * 中高维（25..34 宽幅）全局 Polish 强化参数：沿用 1 轮预处理与 1 轮根割平面并限制 40/20 节点。
     */
    static final String SCIP_MIDHIGH_POLISH_PARAMS = SCIP_MIDHIGH_WARM_PARAMS
          + "limits/nodes = 40\n"
          + "limits/stallnodes = 20\n";

    // 单线程同构 LP 复用状态（如 solveHalfSpacePhysSeed 连续 4 轮 IR-L1 LP，仅目标系数变化）
    private MPSolver cachedLpSolver;
    private MPVariable[] cachedLpVars;
    private MPObjective cachedLpObjective;
    private int cachedNumVars;
    private int cachedNumRows;
    private double[] cachedLb;
    private double[] cachedUb;
    private RowSense[] cachedRowSense;
    private double[] cachedRhs;
    private int[] cachedColPtr;
    private int[] cachedRowIdx;
    private double[] cachedRowVal;
    private int maxObservedLpRows;

    OrToolsHsSprSubSolver() {
        OrToolsNativeLoader.ensureLoaded();
    }

    @Override
    public double roundScale() {
        return 0.65;
    }

    @Override
    public void close() {
        clearCachedLpSolver();
    }

    private void clearCachedLpSolver() {
        if (cachedLpSolver != null) {
            try {
                cachedLpSolver.delete();
            } catch (Throwable ignored) {
                // ignore native cleanup errors
            } finally {
                cachedLpSolver = null;
                cachedLpVars = null;
                cachedLpObjective = null;
                cachedLb = null;
                cachedUb = null;
                cachedRowSense = null;
                cachedRhs = null;
                cachedColPtr = null;
                cachedRowIdx = null;
                cachedRowVal = null;
                cachedNumVars = 0;
                cachedNumRows = 0;
            }
        }
    }

    private boolean matchesCachedLpStructure(LpModel model) {
        return cachedLpSolver != null
                && cachedNumVars == model.numVars()
                && cachedNumRows == model.numRows()
                && cachedLb == model.lb()
                && cachedUb == model.ub()
                && cachedRowSense == model.rowSense()
                && cachedRhs == model.rhs()
                && cachedColPtr == model.colPtr()
                && cachedRowIdx == model.rowIdx()
                && cachedRowVal == model.rowVal();
    }

    @Override
    public LpResult solveLp(LpModel model, long deadlineNanos) {
        ComputationCancellation.check();
        if (model.numRows() > maxObservedLpRows) {
            maxObservedLpRows = model.numRows();
        }
        long remMs = Math.max(150L, Math.min(15_000L, remainingMs(deadlineNanos)));

        if (matchesCachedLpStructure(model)) {
            for (int j = 0; j < model.numVars(); j++) {
                cachedLpObjective.setCoefficient(cachedLpVars[j], model.obj()[j]);
            }
            cachedLpSolver.setTimeLimit(remMs);
            MPSolver.ResultStatus status = cachedLpSolver.solve();
            if (status == MPSolver.ResultStatus.OPTIMAL || status == MPSolver.ResultStatus.FEASIBLE) {
                double[] values = new double[model.numVars()];
                for (int j = 0; j < model.numVars(); j++) {
                    values[j] = cachedLpVars[j].solutionValue();
                }
                return new LpResult(status == MPSolver.ResultStatus.OPTIMAL, true, cachedLpObjective.value(), values);
            }
            if (status == MPSolver.ResultStatus.INFEASIBLE) {
                return new LpResult(false, false, Double.NaN, new double[model.numVars()]);
            }
            // 热启出现异常状态时销毁缓存并重建干净实例
            clearCachedLpSolver();
        }

        clearCachedLpSolver();
        MPSolver solver = MPSolver.createSolver("GLOP");
        if (solver == null) {
            throw new IllegalStateException("无法创建 OR-Tools GLOP LP 求解器");
        }
        boolean keepCached = false;
        try {
            trySetSingleThread(solver);
            solver.setTimeLimit(remMs);

            MPVariable[] vars = buildVars(solver, model.numVars(), model.lb(), model.ub(), null);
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

            MPSolver.ResultStatus status = solver.solve();
            boolean optimal = status == MPSolver.ResultStatus.OPTIMAL;
            boolean feasible = optimal || status == MPSolver.ResultStatus.FEASIBLE;
            if (!feasible && status != MPSolver.ResultStatus.INFEASIBLE) {
                // GLOP 超时或 ABNORMAL 时用 CLP 兜底一次
                LpResult clpFallback = solveLpWithFreshBackend("CLP", model, remMs);
                if (clpFallback != null) {
                    return clpFallback;
                }
            }

            double[] values = new double[model.numVars()];
            if (feasible) {
                for (int j = 0; j < model.numVars(); j++) {
                    values[j] = vars[j].solutionValue();
                }
                // 缓存大中规模 LP 以供同构重加权热启复用
                if (model.numVars() >= 500) {
                    this.cachedLpSolver = solver;
                    this.cachedLpVars = vars;
                    this.cachedLpObjective = objective;
                    this.cachedNumVars = model.numVars();
                    this.cachedNumRows = model.numRows();
                    this.cachedLb = model.lb();
                    this.cachedUb = model.ub();
                    this.cachedRowSense = model.rowSense();
                    this.cachedRhs = model.rhs();
                    this.cachedColPtr = model.colPtr();
                    this.cachedRowIdx = model.rowIdx();
                    this.cachedRowVal = model.rowVal();
                    keepCached = true;
                }
            }
            return new LpResult(optimal, feasible, feasible ? objective.value() : Double.NaN, values);
        } finally {
            if (!keepCached) {
                solver.delete();
            }
        }
    }

    private static LpResult solveLpWithFreshBackend(String backend, LpModel model, long timeLimitMs) {
        MPSolver solver = MPSolver.createSolver(backend);
        if (solver == null) {
            return null;
        }
        try {
            trySetSingleThread(solver);
            solver.setTimeLimit(Math.max(150L, timeLimitMs));
            MPVariable[] vars = buildVars(solver, model.numVars(), model.lb(), model.ub(), null);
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
        long remMs = remainingMs(deadlineNanos);
        long safeTl = Math.max(120L, Math.min(model.timeLimitMs() > 0 ? model.timeLimitMs() : 20_000L, remMs));
        boolean hasWarm = model.warmStartValues() != null && model.warmStartValues().length == model.numVars();
        boolean highDimProblem = maxObservedLpRows >= 40;
        boolean upperMidDim = maxObservedLpRows >= 35 && maxObservedLpRows < 40;
        boolean midHighDim = maxObservedLpRows >= 25 && maxObservedLpRows < 35;
        int warmLnsThreshold = (highDimProblem || upperMidDim || midHighDim) ? 0 : 1_200;
        int noWarmDiveThreshold = highDimProblem ? 250 : 600;
        boolean largeWarmPool = model.numVars() > warmLnsThreshold;
        boolean largeSeedModel = model.numVars() >= 1_200 && (highDimProblem || model.numRows() >= 839);
        boolean smallNoWarm = !hasWarm && model.nodeLimit() > 0 && model.nodeLimit() <= 20;

        if (smallNoWarm) {
            if (!largeSeedModel) {
                if ((midHighDim || upperMidDim) && model.numVars() >= 1_200) {
                    String seedProfile = midHighDim ? SCIP_MIDHIGH_WARM_PARAMS : SCIP_WARM_LNS_PARAMS;
                    MipResult detSeedRes = runScipMip(model, seedProfile, model.nodeLimit(), safeTl);
                    if (detSeedRes.feasible()) {
                        return detSeedRes;
                    }
                    long remAfterDet = remainingMs(deadlineNanos);
                    if (remAfterDet >= 400L) {
                        return runScipMip(model, SCIP_DET_HEADER, model.nodeLimit(), Math.min(safeTl, remAfterDet));
                    }
                    return detSeedRes;
                }
                // 中小规模或中低车数物理种子（如 T10-17 / 27 单）：保留完整 SCIP 割平面与启发式，兼顾速度与全局最优精度
                return runScipMip(model, SCIP_DET_HEADER, model.nodeLimit(), safeTl);
            }
            // 第一阶段：极速根启发式（在高密度超大规模实例上 ~350-450ms 直接出紧物理种子）
            long fastAttemptTl = Math.min(safeTl, Math.max(800L, safeTl / 2));
            MipResult fastRes = runScipMip(model, SCIP_ULTRAFAST_SEED_PARAMS, model.nodeLimit(), fastAttemptTl);
            if (fastRes.feasible()) {
                return fastRes;
            }
            // 第二阶段：若极速尝试未在极小节点内命中，依次尝试根割平面+RINS/RENS 与放宽节点潜行兜底，杜绝 ABNORMAL 回退
            ComputationCancellation.check();
            long remAfterFast = remainingMs(deadlineNanos);
            if (remAfterFast >= 400L) {
                long fallbackTl = Math.max(250L, Math.min(safeTl, remAfterFast));
                MipResult root2Res = runScipMip(model, SCIP_WARM_LNS_PARAMS, model.nodeLimit(), fallbackTl);
                if (root2Res.feasible()) {
                    return root2Res;
                }
                long remAfterRoot2 = remainingMs(deadlineNanos);
                if (remAfterRoot2 >= 400L) {
                    int relaxedNodes = Math.max(model.nodeLimit() * 3, 24);
                    return runScipMip(model, SCIP_FAST_NOCUTS_DIVE_PARAMS, relaxedNodes,
                            Math.max(250L, Math.min(safeTl, remAfterRoot2)));
                }
            }
            return fastRes;
        }

        String paramProfile;
        if (!hasWarm) {
            // 仅超维或大变量无热启模型（>=250/@>=600 变量）启用快速潜行去割平面；中小规模保留完整 SCIP
            paramProfile = model.numVars() >= noWarmDiveThreshold ? SCIP_FAST_NOCUTS_DIVE_PARAMS : SCIP_DET_HEADER;
        } else if (!largeWarmPool) {
            // 中小维度（<25 宽幅，<=1200 变量，如 T10-17 / 27 单）带热启局部 MIP：保留 SCIP_DET_HEADER（已锁定种子/时钟/单线程并关闭非确定割平面与子 SCIP 启发式）
            paramProfile = SCIP_DET_HEADER;
        } else if (model.timeLimitMs() >= 10_000L && remMs >= 6_000L) {
            paramProfile = midHighDim ? SCIP_MIDHIGH_POLISH_PARAMS : SCIP_WARM_POLISH_PARAMS;
            safeTl = Math.min(safeTl, 8_500L);
        } else {
            paramProfile = midHighDim ? SCIP_MIDHIGH_WARM_PARAMS : SCIP_WARM_LNS_PARAMS;
        }
        return runScipMip(model, paramProfile, model.nodeLimit(), safeTl);
    }

    /**
     * 供 FAST 快速零超产通道使用的纯车数整数规划求解：保留 SCIP 完整割平面与确定性参数，
     * 配合双向废边紧化在数百毫秒内证明并输出最小车数可行解。
     */
    MipResult solvePureMinRollsMip(MipModel model, long deadlineNanos) {
        ComputationCancellation.check();
        long remMs = remainingMs(deadlineNanos);
        long safeTl = Math.max(200L, Math.min(model.timeLimitMs() > 0 ? model.timeLimitMs() : 4_500L, remMs));
        return runScipMip(model, SCIP_DET_HEADER, model.nodeLimit(), safeTl);
    }

    private static MipResult runScipMip(MipModel model, String baseParams, int nodeLimit, long timeLimitMs) {
        MPSolver solver = MPSolver.createSolver("SCIP");
        if (solver == null) {
            throw new IllegalStateException("无法创建 OR-Tools SCIP MIP 求解器");
        }
        try {
            trySetSingleThread(solver);
            solver.setTimeLimit(Math.max(120L, timeLimitMs));

            StringBuilder params = new StringBuilder(baseParams.length() + 48);
            params.append(baseParams);
            if (nodeLimit > 0 && !baseParams.contains("limits/nodes")) {
                params.append("limits/nodes = ").append(nodeLimit).append('\n');
            }
            if (!solver.setSolverSpecificParametersAsString(params.toString())) {
                solver.setSolverSpecificParametersAsString(SCIP_DET_HEADER);
            }

            MPVariable[] vars = buildVars(solver, model.numVars(), model.lb(), model.ub(), model.integerVar());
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

    private static MPVariable[] buildVars(
            MPSolver solver,
            int numVars,
            double[] lbs,
            double[] ubs,
            boolean[] integerVar
    ) {
        MPVariable[] vars = new MPVariable[numVars];
        for (int j = 0; j < numVars; j++) {
            double lb = lbs == null ? 0.0 : lbs[j];
            double ub = ubs == null ? Double.POSITIVE_INFINITY : ubs[j];
            boolean isInt = integerVar != null && integerVar[j];
            if (isInt) {
                vars[j] = (lb == 0.0 && ub == 1.0)
                        ? solver.makeBoolVar("")
                        : solver.makeIntVar(lb, ub, "");
            } else {
                vars[j] = solver.makeNumVar(lb, ub, "");
            }
        }
        return vars;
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
                case EQ -> solver.makeConstraint(v, v, "");
                case LE -> solver.makeConstraint(Double.NEGATIVE_INFINITY, v, "");
                case GE -> solver.makeConstraint(v, Double.POSITIVE_INFINITY, "");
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
