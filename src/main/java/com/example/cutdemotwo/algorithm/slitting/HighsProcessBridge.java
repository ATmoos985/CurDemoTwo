package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * 跨平台 HiGHS 双通道求解适配器。
 * <p>
 * 1. 优先通道（{@link Backend#NATIVE_HIGHS}，面向生产裸跑 Ubuntu）：探测
 *    {@code cutdemo.slitting.highs-path} / {@code HIGHS_PATH} / {@code /opt/solver/highs}，
 *    通过标准 Free MPS 文件与 {@code --solution_file} 直接调用独立原生 {@code highs} 二进制，零 Python 依赖；
 * 2. 本机桥接通道（{@link Backend#SCIPY_HIGHS}，Windows 开发机立即可用）：探测本机 Python 与
 *    {@code scipy.optimize.milp/linprog}（底层为原生 C++ HiGHS），单次进程批跑完成 L1 LP + IR-L1 + MIP，
 *    避免反复冷启动开销；
 * 3. 全程经 {@link IsolatedProcessRunner} 托管，严格响应 {@link ComputationCancellation} 与硬超时强杀。
 */
final class HighsProcessBridge {
    private static final Logger log = LoggerFactory.getLogger(HighsProcessBridge.class);

    static final String PROP_HIGHS_PATH = "cutdemo.slitting.highs-path";
    static final String ENV_HIGHS_PATH = "HIGHS_PATH";
    static final String DEFAULT_UNIX_HIGHS_PATH = "/opt/solver/highs";
    static final String PROP_PYTHON_PATH = "cutdemo.slitting.python-path";
    static final String ENV_PYTHON_PATH = "HIGHS_PYTHON_PATH";

    private static final long PROBE_TIMEOUT_MS = 8_000L;
    private static final long KILL_GRACE_MS = 2_000L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    enum Backend {
        NATIVE_HIGHS("highs-native"),
        SCIPY_HIGHS("highs-scipy"),
        UNAVAILABLE("unavailable");

        private final String label;

        Backend(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    enum MpsSense {
        EQ("E"), LE("L"), GE("G");

        final String code;

        MpsSense(String code) {
            this.code = code;
        }
    }

    /** 标准线性/混合整数规划稀疏模型（用于原生 highs 二进制 MPS 通道）。 */
    record MpsModel(
            String name,
            int numVars,
            int numRows,
            double[] obj,
            double[] lb,
            double[] ub,
            boolean[] integerVar,
            MpsSense[] rowSense,
            double[] rhs,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            boolean mip
    ) {}

    /** 原生 highs 求解输出。 */
    record NativeSolution(
            String status,
            boolean optimal,
            boolean feasible,
            double objective,
            double[] values
    ) {}

    /** 单工艺组批跑请求（用于 SciPy HiGHS 单进程批跑通道）。 */
    record GroupSolveRequest(
            int[] widths,
            int[] demands,
            int[] rollWidths,
            int[] pieceWidths,
            int[] distinctCounts,
            int[] totalStrips,
            int[] colPtr,
            int[] rowIdx,
            int[] rowVal,
            int maxWidthMm,
            int overCap,
            String profile,
            int channelAThreshold,
            double timeLimitSec
    ) {}

    /** 单工艺组求解响应。 */
    record GroupSolveResponse(
            String status,
            String channel,
            int rollsLowerBound,
            boolean l1RollsOptimalProven,
            int patternsLowerBound,
            boolean l2PatternsOptimalProven,
            int totalRolls,
            int totalOverproduced,
            int lpCalls,
            int poolSize,
            int[] selectedIndices,
            int[] selectedRepetitions
    ) {}

    private final String explicitHighsPath;
    private final String explicitPythonPath;
    private final boolean allowPythonFallback;
    private volatile String cachedPythonCmd;
    private volatile boolean pythonProbed;

    HighsProcessBridge() {
        this(null, null, true);
    }

    HighsProcessBridge(String explicitHighsPath, String explicitPythonPath, boolean allowPythonFallback) {
        this.explicitHighsPath = explicitHighsPath;
        this.explicitPythonPath = explicitPythonPath;
        this.allowPythonFallback = allowPythonFallback;
    }

    Backend detectBackend() {
        if (resolveNativeBinary().isPresent()) {
            return Backend.NATIVE_HIGHS;
        }
        if (allowPythonFallback && resolvePythonExecutable().isPresent()) {
            return Backend.SCIPY_HIGHS;
        }
        return Backend.UNAVAILABLE;
    }

    boolean isAvailable() {
        return detectBackend() != Backend.UNAVAILABLE;
    }

    Optional<Path> resolveNativeBinary() {
        return resolveNativeBinary(
                explicitHighsPath,
                System.getProperty(PROP_HIGHS_PATH),
                System.getenv(ENV_HIGHS_PATH),
                Path.of(DEFAULT_UNIX_HIGHS_PATH)
        );
    }

    static Optional<Path> resolveNativeBinary(
            String explicitPath,
            String sysPropPath,
            String envPath,
            Path defaultPath
    ) {
        for (String candidate : new String[]{explicitPath, sysPropPath, envPath}) {
            if (candidate != null && !candidate.isBlank()) {
                Path p = Path.of(candidate.trim());
                if (isExecutableFile(p)) {
                    return Optional.of(p);
                }
            }
        }
        if (defaultPath != null && isExecutableFile(defaultPath)) {
            return Optional.of(defaultPath);
        }
        return Optional.empty();
    }

    private static boolean isExecutableFile(Path path) {
        try {
            return Files.isRegularFile(path) && Files.isExecutable(path);
        } catch (SecurityException ignored) {
            return false;
        }
    }

    Optional<String> resolvePythonExecutable() {
        if (!allowPythonFallback) {
            return Optional.empty();
        }
        if (pythonProbed) {
            return Optional.ofNullable(cachedPythonCmd);
        }
        List<String> candidates = new ArrayList<>();
        if (explicitPythonPath != null && !explicitPythonPath.isBlank()) {
            candidates.add(explicitPythonPath.trim());
        } else {
            String prop = System.getProperty(PROP_PYTHON_PATH);
            if (prop != null && !prop.isBlank()) {
                candidates.add(prop.trim());
            }
            String env = System.getenv(ENV_PYTHON_PATH);
            if (env != null && !env.isBlank()) {
                candidates.add(env.trim());
            }
            candidates.add("python");
            candidates.add("python3");
        }
        for (String cmd : candidates) {
            if (probePythonSciPy(cmd)) {
                cachedPythonCmd = cmd;
                pythonProbed = true;
                return Optional.of(cmd);
            }
        }
        cachedPythonCmd = null;
        pythonProbed = true;
        return Optional.empty();
    }

    private static boolean probePythonSciPy(String pythonCmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    pythonCmd, "-c",
                    "import numpy; from scipy.optimize import linprog, milp; print('HIGHS_SCIPY_OK')"
            );
            pb.redirectErrorStream(true);
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, PROBE_TIMEOUT_MS, 25L, true);
            return !run.timedOut() && run.exitCode() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 构造独立原生 highs 二进制标准命令行（确定性单线程 + 固定随机种子）。 */
    static List<String> buildNativeCommand(
            Path binary,
            Path mpsFile,
            Path solFile,
            double timeLimitSec,
            boolean isMip
    ) {
        double safeSec = Math.max(0.05, timeLimitSec);
        List<String> cmd = new ArrayList<>(12);
        cmd.add(binary.toString());
        cmd.add(mpsFile.toString());
        cmd.add("--time_limit");
        cmd.add(String.format(Locale.ROOT, "%.3f", safeSec));
        cmd.add("--random_seed=0");
        cmd.add("--threads=1");
        cmd.add("--presolve=on");
        if (isMip) {
            cmd.add("--mip_rel_gap=0.0");
        }
        cmd.add("--solution_file");
        cmd.add(solFile.toString());
        return cmd;
    }

    /** 写出标准 Free MPS 文件（支持连续 LP 与含 INTORG/INTEND + BV/UP 界的 MIP）。 */
    static void writeMps(Path mpsFile, MpsModel model) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(mpsFile, StandardCharsets.UTF_8)) {
            w.write("NAME          ");
            w.write(model.name() == null || model.name().isBlank() ? "SLITTING" : model.name());
            w.newLine();

            w.write("ROWS");
            w.newLine();
            w.write(" N  OBJ");
            w.newLine();
            for (int r = 0; r < model.numRows(); r++) {
                w.write(' ');
                w.write(model.rowSense()[r].code);
                w.write("  R");
                w.write(Integer.toString(r));
                w.newLine();
            }

            w.write("COLUMNS");
            w.newLine();
            boolean inIntBlock = false;
            for (int j = 0; j < model.numVars(); j++) {
                boolean isInt = model.mip() && model.integerVar() != null && model.integerVar()[j];
                if (isInt && !inIntBlock) {
                    w.write("    INT00001  'MARKER'                 'INTORG'");
                    w.newLine();
                    inIntBlock = true;
                } else if (!isInt && inIntBlock) {
                    w.write("    INT00002  'MARKER'                 'INTEND'");
                    w.newLine();
                    inIntBlock = false;
                }
                String col = "X" + j;
                double c = model.obj()[j];
                if (c != 0.0) {
                    writeMpsEntry(w, col, "OBJ", c);
                }
                int start = model.colPtr()[j];
                int end = model.colPtr()[j + 1];
                for (int k = start; k < end; k++) {
                    double val = model.rowVal()[k];
                    if (val != 0.0) {
                        writeMpsEntry(w, col, "R" + model.rowIdx()[k], val);
                    }
                }
            }
            if (inIntBlock) {
                w.write("    INT00002  'MARKER'                 'INTEND'");
                w.newLine();
            }

            w.write("RHS");
            w.newLine();
            for (int r = 0; r < model.numRows(); r++) {
                double val = model.rhs()[r];
                if (val != 0.0) {
                    writeMpsEntry(w, "RHS1", "R" + r, val);
                }
            }

            w.write("BOUNDS");
            w.newLine();
            for (int j = 0; j < model.numVars(); j++) {
                String col = "X" + j;
                double lo = model.lb() == null ? 0.0 : model.lb()[j];
                double hi = model.ub() == null ? Double.POSITIVE_INFINITY : model.ub()[j];
                boolean isInt = model.mip() && model.integerVar() != null && model.integerVar()[j];
                if (isInt && lo == 0.0 && hi == 1.0) {
                    w.write(" BV BND       ");
                    w.write(col);
                    w.newLine();
                    continue;
                }
                if (lo != 0.0) {
                    w.write(" LO BND       ");
                    w.write(col);
                    w.write("  ");
                    w.write(formatDouble(lo));
                    w.newLine();
                }
                if (Double.isFinite(hi)) {
                    w.write(" UP BND       ");
                    w.write(col);
                    w.write("  ");
                    w.write(formatDouble(hi));
                    w.newLine();
                }
            }
            w.write("ENDATA");
            w.newLine();
        }
    }

    private static void writeMpsEntry(BufferedWriter w, String col, String row, double val) throws IOException {
        w.write("    ");
        w.write(col);
        w.write("  ");
        w.write(row);
        w.write("  ");
        w.write(formatDouble(val));
        w.newLine();
    }

    private static String formatDouble(double val) {
        if (val == Math.rint(val) && Math.abs(val) < 1e15) {
            return Long.toString((long) val);
        }
        return String.format(Locale.ROOT, "%.12g", val);
    }

    /** 解析 HiGHS {@code --solution_file} 标准解文件。 */
    static NativeSolution parseHighsSolution(String content, int numVars) {
        if (content == null || content.isBlank()) {
            return new NativeSolution("ERROR", false, false, Double.NaN, new double[numVars]);
        }
        String modelStatus = "UNKNOWN";
        String primalStatus = "None";
        double objective = Double.NaN;
        double[] values = new double[numVars];
        boolean expectModelStatus = false;
        boolean expectPrimalStatus = false;
        boolean inColumns = false;

        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equalsIgnoreCase("Model status")) {
                expectModelStatus = true;
                expectPrimalStatus = false;
                inColumns = false;
                continue;
            }
            if (expectModelStatus) {
                modelStatus = line;
                expectModelStatus = false;
                continue;
            }
            if (line.startsWith("# Primal solution values")) {
                expectPrimalStatus = true;
                inColumns = false;
                continue;
            }
            if (expectPrimalStatus && !line.startsWith("#")) {
                primalStatus = line;
                expectPrimalStatus = false;
                continue;
            }
            if (line.startsWith("Objective ")) {
                try {
                    objective = Double.parseDouble(line.substring("Objective ".length()).trim());
                } catch (NumberFormatException ignored) {
                    objective = Double.NaN;
                }
                continue;
            }
            if (line.startsWith("# Columns")) {
                inColumns = true;
                continue;
            }
            if (line.startsWith("# Rows") || line.startsWith("# Dual")) {
                inColumns = false;
                continue;
            }
            if (inColumns && !line.startsWith("#")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2 && (parts[0].startsWith("X") || parts[0].startsWith("x"))) {
                    try {
                        int idx = Integer.parseInt(parts[0].substring(1));
                        if (idx >= 0 && idx < numVars) {
                            values[idx] = Double.parseDouble(parts[1]);
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore non-indexed columns
                    }
                }
            }
        }

        boolean optimal = "Optimal".equalsIgnoreCase(modelStatus);
        boolean feasible = optimal || "Feasible".equalsIgnoreCase(primalStatus);
        String normalized = optimal ? "OPTIMAL"
                : feasible ? "FEASIBLE"
                : modelStatus.toLowerCase(Locale.ROOT).contains("infeasible") ? "INFEASIBLE"
                : "UNKNOWN";
        return new NativeSolution(normalized, optimal, feasible, objective, values);
    }

    /** 调用原生 highs 进程求解单个 MPS 模型，严格超时与中断强杀。 */
    NativeSolution solveMpsNative(MpsModel model, long deadlineNanos) {
        Path binary = resolveNativeBinary()
                .orElseThrow(() -> new IllegalStateException("未检测到可用的原生 highs 可执行文件"));
        ComputationCancellation.check();
        long remainingMs = remainingMillis(deadlineNanos);
        Path dir = null;
        try {
            dir = Files.createTempDirectory("cutdemo-highs-native-");
            Path mps = dir.resolve("model.mps");
            Path sol = dir.resolve("model.sol");
            writeMps(mps, model);
            double solverSec = Math.max(0.05, remainingMs / 1000.0);
            List<String> cmd = buildNativeCommand(binary, mps, sol, solverSec, model.mip());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(dir.resolve("highs.log").toFile());
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, remainingMs + KILL_GRACE_MS, 50L, true);
            if (run.timedOut()) {
                throw new ComputationTimeout();
            }
            if (!Files.isRegularFile(sol)) {
                return new NativeSolution("ERROR", false, false, Double.NaN, new double[model.numVars()]);
            }
            String content = Files.readString(sol, StandardCharsets.UTF_8);
            return parseHighsSolution(content, model.numVars());
        } catch (IOException error) {
            throw new IllegalStateException("原生 HiGHS 进程调用或文件读写失败", error);
        } finally {
            IsolatedProcessRunner.deleteTempDirectory(dir);
        }
    }

    /** 通过 SciPy HiGHS 单进程批跑完成单个工艺组的 L1 + 通道 A/B 求解。 */
    GroupSolveResponse solveGroupViaSciPy(GroupSolveRequest request, long deadlineNanos) {
        String pythonCmd = resolvePythonExecutable()
                .orElseThrow(() -> new IllegalStateException("未检测到可用的 Python + SciPy(HiGHS) 运行环境"));
        ComputationCancellation.check();
        long remainingMs = remainingMillis(deadlineNanos);
        Path dir = null;
        try {
            dir = Files.createTempDirectory("cutdemo-highs-scipy-");
            Path script = dir.resolve("highs_worker.py");
            Path reqFile = dir.resolve("request.json");
            Path respFile = dir.resolve("response.json");
            Path logFile = dir.resolve("worker.log");

            Files.writeString(script, SCIPY_WORKER_SCRIPT, StandardCharsets.UTF_8);
            Files.write(reqFile, JSON.writeValueAsBytes(request));

            ProcessBuilder pb = new ProcessBuilder(
                    pythonCmd, "-u", script.toString(), reqFile.toString(), respFile.toString());
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(logFile.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, remainingMs + KILL_GRACE_MS, 50L, true);
            if (run.timedOut()) {
                throw new ComputationTimeout();
            }
            if (run.exitCode() != 0 || !Files.isRegularFile(respFile)) {
                String workerLog = Files.isRegularFile(logFile)
                        ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
                log.warn("SciPy HiGHS worker failed: exitCode={}, log={}", run.exitCode(),
                        workerLog.length() > 800 ? workerLog.substring(0, 800) : workerLog);
                throw new IllegalStateException("SciPy HiGHS 桥接求解失败，exitCode=" + run.exitCode());
            }
            return JSON.readValue(Files.readAllBytes(respFile), GroupSolveResponse.class);
        } catch (IOException error) {
            throw new IllegalStateException("SciPy HiGHS 桥接进程调用或通信失败", error);
        } finally {
            IsolatedProcessRunner.deleteTempDirectory(dir);
        }
    }

    static long remainingMillis(long deadlineNanos) {
        long rem = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (rem <= 0L) {
            throw new ComputationTimeout();
        }
        return rem;
    }

    /** 内联 SciPy HiGHS 单进程批跑脚本（全部基于原生 C++ HiGHS，零额外冷启动，100% 确定性）。 */
    private static final String SCIPY_WORKER_SCRIPT = """
            import json
            import math
            import sys
            import time
            import numpy as np
            from scipy.sparse import csc_matrix, hstack, vstack, eye, diags
            from scipy.optimize import linprog, milp, Bounds, LinearConstraint

            def build_y_mip_constraints(A_s, U_s, d, z_star, over_star=0, strips_s=None):
                m, ns = A_s.shape
                zeros_my = csc_matrix((m, ns))
                row_A = hstack([A_s, zeros_my], format='csc')
                row_Z = hstack([csc_matrix(np.ones((1, ns))), csc_matrix((1, ns))], format='csc')
                I_ns = eye(ns, format='csc')
                row_ub = hstack([I_ns, -diags(U_s, format='csc')], format='csc')
                row_lb = hstack([I_ns, -I_ns], format='csc')
                A_bin = (A_s > 0).astype(np.float64)
                row_cov = hstack([csc_matrix((m, ns)), A_bin], format='csc')
                blocks = [row_A, row_Z, row_ub, row_lb, row_cov]
                if over_star == 0:
                    bl = [d, np.array([z_star]), np.full(ns, -np.inf), np.zeros(ns), np.ones(m)]
                    bu = [d, np.array([z_star]), np.zeros(ns), np.full(ns, np.inf), np.full(m, np.inf)]
                else:
                    total_target = float(np.sum(d) + over_star)
                    row_ov = hstack([csc_matrix(strips_s.reshape(1, -1)), csc_matrix((1, ns))], format='csc')
                    blocks.append(row_ov)
                    bl = [d, np.array([z_star]), np.full(ns, -np.inf), np.zeros(ns), np.ones(m), np.array([total_target])]
                    bu = [np.full(m, np.inf), np.array([z_star]), np.zeros(ns), np.full(ns, np.inf), np.full(m, np.inf), np.array([total_target])]
                M = vstack(blocks, format='csc')
                return M, np.concatenate(bl), np.concatenate(bu)

            def solve_y_mip(A_s, U_s, d, z_star, time_limit, over_star=0, strips_s=None):
                m, ns = A_s.shape
                if ns == 0 or time_limit <= 0.05:
                    return None, -1, -1, 0
                M, bl, bu = build_y_mip_constraints(A_s, U_s, d, z_star, over_star, strips_s)
                c_obj = np.concatenate([np.zeros(ns), np.ones(ns)])
                lb_v = np.zeros(2 * ns)
                ub_v = np.concatenate([U_s, np.ones(ns)])
                integ = np.ones(2 * ns)
                res = milp(c=c_obj, integrality=integ, bounds=Bounds(lb_v, ub_v),
                           constraints=LinearConstraint(M, bl, bu),
                           options={'time_limit': float(time_limit), 'mip_rel_gap': 0.0, 'presolve': True})
                if res.x is None:
                    return None, -1, int(res.status), 0
                x = np.rint(res.x[:ns]).astype(np.int64)
                pats = int(np.sum(x > 0))
                dual = int(math.ceil(res.mip_dual_bound - 1e-6)) if res.mip_dual_bound is not None and math.isfinite(res.mip_dual_bound) else 0
                return x, pats, int(res.status), max(0, dual)

            def run_irl1_family(A_eq, b_eq, bounds_lp, U, starts, pure_logsum, anti_overlap_rounds, rng, n, deadline):
                col_score = np.zeros(n, dtype=np.float64)
                col_hits = np.zeros(n, dtype=np.int32)
                final_supp = set()
                all_supp = set()
                rc_accum = np.full(n, np.inf)
                lp_calls = 0
                for w0, eps_list in starts:
                    if time.perf_counter() >= deadline:
                        break
                    w = w0.copy()
                    prev_x = None
                    for r_idx, eps in enumerate(eps_list):
                        rem = deadline - time.perf_counter()
                        if rem <= 0.1:
                            break
                        res = linprog(w, A_eq=A_eq, b_eq=b_eq, bounds=bounds_lp, method='highs',
                                      options={'time_limit': min(3.0, rem)})
                        lp_calls += 1
                        if not res.success or res.x is None:
                            break
                        x = res.x
                        supp = np.where(x > 1e-6)[0]
                        is_last = (r_idx == len(eps_list) - 1)
                        for idx in supp:
                            ii = int(idx)
                            all_supp.add(ii)
                            col_hits[ii] += 1
                            col_score[ii] += (3.0 if is_last else 1.0) + 2.0 * (x[ii] / U[ii])
                        if is_last:
                            for idx in supp:
                                final_supp.add(int(idx))
                        if hasattr(res, 'lower') and res.lower is not None and res.lower.marginals is not None:
                            rc_accum = np.minimum(rc_accum, res.lower.marginals)
                        if prev_x is not None and np.max(np.abs(x - prev_x)) < 1e-5:
                            for idx in supp:
                                final_supp.add(int(idx))
                            break
                        prev_x = x
                        w = (1.0 / (x + eps)) if pure_logsum else (w0 / (x + eps))
                for _ in range(anti_overlap_rounds):
                    if time.perf_counter() >= deadline:
                        break
                    w_div = (1.0 / U) * (1.0 + 2.0 * col_hits) * (1.0 + rng.uniform(0.0, 0.25, size=n))
                    for eps in (0.4, 0.08, 0.01):
                        rem = deadline - time.perf_counter()
                        if rem <= 0.1:
                            break
                        res = linprog(w_div, A_eq=A_eq, b_eq=b_eq, bounds=bounds_lp, method='highs',
                                      options={'time_limit': min(3.0, rem)})
                        lp_calls += 1
                        if not res.success or res.x is None:
                            break
                        x = res.x
                        supp = np.where(x > 1e-6)[0]
                        for idx in supp:
                            ii = int(idx)
                            all_supp.add(ii)
                            col_hits[ii] += 1
                            col_score[ii] += 2.0 + (x[ii] / U[ii])
                            final_supp.add(ii)
                        w_div = (1.0 / (x + eps)) if pure_logsum else ((1.0 / U) / (x + eps))
                return final_supp, all_supp, col_score, rc_accum, lp_calls

            def pick_pool(final_supp, all_supp, col_score, U, rem_rank, pool_limit, mandatory=()):
                sel = []
                sel_set = set()
                for idx in sorted(mandatory):
                    sel.append(int(idx))
                    sel_set.add(int(idx))
                cand = sorted(all_supp, key=lambda i: (-int(i in final_supp), -col_score[i], -U[i], i))
                for i in cand:
                    if len(sel) >= pool_limit:
                        break
                    if i not in sel_set:
                        sel.append(i)
                        sel_set.add(i)
                if len(sel) < pool_limit:
                    for idx in rem_rank:
                        i = int(idx)
                        if i not in sel_set:
                            sel.append(i)
                            sel_set.add(i)
                            if len(sel) >= pool_limit:
                                break
                return np.array(sorted(sel), dtype=np.int64)

            def main():
                with open(sys.argv[1], 'r', encoding='utf-8') as f:
                    req = json.load(f)
                t_start = time.perf_counter()
                deadline = t_start + max(0.5, float(req['timeLimitSec']))

                widths = np.array(req['widths'], dtype=np.int64)
                demands = np.array(req['demands'], dtype=np.int64)
                d = demands.astype(np.float64)
                m = len(widths)
                piece_w = np.array(req['pieceWidths'], dtype=np.int64)
                distinct_c = np.array(req['distinctCounts'], dtype=np.int64)
                total_strips = np.array(req['totalStrips'], dtype=np.int64)
                col_ptr = np.array(req['colPtr'], dtype=np.int64)
                row_idx = np.array(req['rowIdx'], dtype=np.int64)
                row_val = np.array(req['rowVal'], dtype=np.float64)
                n0 = len(piece_w)
                max_w = int(req['maxWidthMm'])
                over_cap = int(req['overCap'])
                is_fast = (req.get('profile', 'QUALITY') == 'FAST')
                ch_a_thresh = int(req.get('channelAThreshold', 2000))

                if n0 == 0:
                    out = dict(status='INFEASIBLE', channel='NONE', rollsLowerBound=0, l1RollsOptimalProven=False,
                               patternsLowerBound=0, l2PatternsOptimalProven=False, totalRolls=0, totalOverproduced=0,
                               lpCalls=0, poolSize=0, selectedIndices=[], selectedRepetitions=[])
                    with open(sys.argv[2], 'w', encoding='utf-8') as f:
                        json.dump(out, f)
                    return

                A0 = csc_matrix((row_val, row_idx, col_ptr), shape=(m, n0))
                total_w_demand = int(np.sum(widths * demands))
                lp_calls = 0

                # 1. Try zero-overproduction LP first
                lp_eq = linprog(np.ones(n0), A_eq=A0, b_eq=d, bounds=(0, None), method='highs',
                                options={'time_limit': max(0.2, deadline - time.perf_counter())})
                lp_calls += 1

                if lp_eq.success and lp_eq.fun is not None:
                    z_lb = int(math.ceil(lp_eq.fun - 1e-7))
                    # Channel A: exact full-space MIP
                    if n0 <= ch_a_thresh:
                        rem = max(0.2, deadline - time.perf_counter())
                        res_z = milp(c=np.ones(n0), integrality=np.ones(n0), bounds=Bounds(0, np.inf),
                                     constraints=LinearConstraint(A0, d, d),
                                     options={'time_limit': min(rem * 0.35, 8.0), 'mip_rel_gap': 0.0, 'presolve': True})
                        if res_z.x is not None:
                            z_star = int(round(res_z.fun))
                            l1_proven = (z_star == z_lb) or (res_z.status == 0)
                            S_total = z_star * max_w - total_w_demand
                            U0 = np.zeros(n0, dtype=np.int64)
                            for j in range(n0):
                                s, e = col_ptr[j], col_ptr[j + 1]
                                u_dem = z_star
                                for k in range(s, e):
                                    c_ij = int(row_val[k])
                                    u_dem = min(u_dem, int(demands[row_idx[k]]) // c_ij)
                                sp = max_w - int(piece_w[j])
                                u_slk = (S_total // sp) if sp > 0 else z_star
                                U0[j] = min(u_dem, u_slk, z_star)
                            keep = np.where(U0 >= 1)[0]
                            rem_y = max(0.2, deadline - time.perf_counter())
                            x_y, pats_y, st_y, dual_y = solve_y_mip(A0[:, keep], U0[keep].astype(np.float64), d, z_star, rem_y)
                            if x_y is not None:
                                nz = np.where(x_y > 0)[0]
                                orig_idx = [int(keep[i]) for i in nz]
                                orig_rep = [int(x_y[i]) for i in nz]
                                l2_proven = bool(l1_proven and st_y == 0)
                                out = dict(status='OPTIMAL' if l2_proven else 'FEASIBLE', channel='CHANNEL_A',
                                           rollsLowerBound=z_lb, l1RollsOptimalProven=bool(l1_proven),
                                           patternsLowerBound=int(pats_y if l2_proven else max(1, dual_y)),
                                           l2PatternsOptimalProven=l2_proven,
                                           totalRolls=int(sum(orig_rep)), totalOverproduced=0,
                                           lpCalls=lp_calls, poolSize=int(len(keep)),
                                           selectedIndices=orig_idx, selectedRepetitions=orig_rep)
                                with open(sys.argv[2], 'w', encoding='utf-8') as f:
                                    json.dump(out, f)
                                return

                    # Channel B: Full-Space IR-L1 sparse discovery + compact HiGHS MIP
                    z_star = z_lb
                    S_total = max(0, z_star * max_w - total_w_demand)
                    U0 = np.zeros(n0, dtype=np.int64)
                    slacks0 = np.zeros(n0, dtype=np.int64)
                    exact_hits0 = np.zeros(n0, dtype=np.int64)
                    max_ratio0 = np.zeros(n0, dtype=np.float64)
                    for j in range(n0):
                        sp = max_w - int(piece_w[j])
                        slacks0[j] = sp
                        s, e = col_ptr[j], col_ptr[j + 1]
                        u_dem = z_star
                        for k in range(s, e):
                            c_ij = int(row_val[k])
                            u_dem = min(u_dem, int(demands[row_idx[k]]) // c_ij)
                        u_slk = (S_total // sp) if sp > 0 else z_star
                        u = min(u_dem, u_slk, z_star)
                        U0[j] = u
                        if u > 0:
                            hits = 0
                            ratio = 0.0
                            for k in range(s, e):
                                r_i = int(row_idx[k])
                                c_ij = int(row_val[k])
                                if demands[r_i] == c_ij * u:
                                    hits += 1
                                ratio += (c_ij * u) / float(demands[r_i])
                            exact_hits0[j] = hits
                            max_ratio0[j] = ratio

                    keep = np.where(U0 >= 1)[0]
                    A = A0[:, keep]
                    U = U0[keep].astype(np.float64)
                    slacks = slacks0[keep].astype(np.float64)
                    distinct = distinct_c[keep].astype(np.float64)
                    exact_hits = exact_hits0[keep].astype(np.float64)
                    max_ratio = max_ratio0[keep]
                    n = len(keep)

                    A_eq = vstack([A, csc_matrix(np.ones((1, n)))], format='csc')
                    b_eq = np.append(d, float(z_star))
                    bounds_lp = list(zip(np.zeros(n), U))
                    rng = np.random.default_rng(20260417)
                    avg_slack = max(1.0, S_total / max(1, z_star))
                    slack_pen = 1.0 + slacks / (avg_slack * 4.0 + 10.0)

                    total_rem = max(1.0, deadline - time.perf_counter())
                    irl1_deadline = time.perf_counter() + min(total_rem * 0.35, 3.0 if is_fast else 10.0)

                    # Family A: unbiased log-sum IR-L1
                    starts_a = [
                        (1.0 / U,                                                            (0.5, 0.1, 0.02)),
                        (slack_pen / U,                                                      (0.5, 0.1, 0.02)),
                        (1.0 / (U * (1.0 + 0.5 * distinct)),                                 (0.5, 0.1, 0.02)),
                        (1.0 / (U * (1.0 + 0.8 * max_ratio)),                                (0.5, 0.1, 0.02)),
                        (1.0 / (U * (1.0 + 0.6 * exact_hits + 0.3 * distinct)),              (0.5, 0.1, 0.02)),
                        (1.0 / (np.power(U, 0.7) * (1.0 + 0.4 * distinct)),                  (0.5, 0.1, 0.02)),
                        (1.0 / (U * (1.0 + rng.uniform(0.0, 0.35, size=n))),                 (0.4, 0.08, 0.01)),
                        (slack_pen / (U * (1.0 + 0.5 * distinct + rng.uniform(0.0, 0.3, n))),(0.4, 0.08, 0.01)),
                        (1.0 / (U * (1.0 + 0.5 * max_ratio + rng.uniform(0.0, 0.4, n))),     (0.4, 0.08, 0.01)),
                    ]
                    if is_fast:
                        starts_a = starts_a[:4]
                    fin_a, all_a, sc_a, rc_a, calls_a = run_irl1_family(
                        A_eq, b_eq, bounds_lp, U, starts_a, True, 0 if is_fast else 3, rng, n, irl1_deadline)
                    lp_calls += calls_a
                    rem_rank_a = np.argsort(-((2.0 * exact_hits + max_ratio + 0.2 * distinct) / slack_pen))
                    pool_a = pick_pool(fin_a, all_a, sc_a, U, rem_rank_a, 220)

                    # Family B: structure-weighted IR-L1 (QUALITY mode with ample budget)
                    pool_b = None
                    if not is_fast and (deadline - time.perf_counter()) > 12.0:
                        irl1_b_deadline = time.perf_counter() + min((deadline - time.perf_counter()) * 0.32, 9.5)
                        starts_b = [
                            (1.0 / (U * np.power(distinct, 1.5)),                                (1.0, 0.2, 0.05)),
                            (1.0 / U,                                                            (1.0, 0.5, 0.2, 0.1, 0.05)),
                            (1.0 / (U * (1.0 + 0.35 * distinct)),                                (1.0, 0.3, 0.1, 0.05)),
                            (1.0 / (U * (1.0 + 0.5 * exact_hits + 0.2 * distinct)),              (1.0, 0.3, 0.1, 0.05)),
                            ((1.0 + 0.005 * slacks) / U,                                         (1.0, 0.3, 0.1, 0.05)),
                            (1.0 / np.sqrt(U),                                                   (2.0, 0.5, 0.1, 0.02)),
                        ]
                        fin_b, all_b, sc_b, rc_b, calls_b = run_irl1_family(
                            A_eq, b_eq, bounds_lp, U, starts_b, False, 0, rng, n, irl1_b_deadline)
                        lp_calls += calls_b
                        if fin_b and time.perf_counter() < irl1_b_deadline:
                            w_div = (1.0 / U).copy()
                            for idx in fin_b:
                                w_div[idx] *= 2.5
                            for eps in (1.0, 0.2, 0.05):
                                rem_d = irl1_b_deadline - time.perf_counter()
                                if rem_d <= 0.1:
                                    break
                                res = linprog(w_div, A_eq=A_eq, b_eq=b_eq, bounds=bounds_lp, method='highs',
                                              options={'time_limit': min(3.0, rem_d)})
                                lp_calls += 1
                                if not res.success or res.x is None:
                                    break
                                x = res.x
                                for idx in np.where(x > 1e-6)[0]:
                                    ii = int(idx)
                                    all_b.add(ii)
                                    sc_b[ii] += 1.5
                                w_div = (1.0 / U) / (x + eps)
                        rem_rank_b = np.argsort(rc_b)
                        pool_b = pick_pool(fin_b, all_b, sc_b, U, rem_rank_b, 320)

                    # Solve compact HiGHS MIP(s)
                    best_x, best_pool, best_pats, best_dual = None, None, 10**9, 0
                    rem_mip = max(0.5, deadline - time.perf_counter() - 0.5)
                    t_a = min(4.0, rem_mip) if is_fast else (min(11.0, rem_mip * 0.5) if pool_b is not None else min(16.0, rem_mip))
                    xa, pa, sta, da = solve_y_mip(A[:, pool_a], U[pool_a], d, z_star, t_a)
                    if xa is not None and pa > 0:
                        best_x, best_pool, best_pats, best_dual = xa, pool_a, pa, da

                    if pool_b is not None:
                        rem_b = max(0.0, deadline - time.perf_counter() - 0.5)
                        t_b = min(12.0, rem_b)
                        if t_b >= 2.0:
                            xb, pb, stb, db = solve_y_mip(A[:, pool_b], U[pool_b], d, z_star, t_b)
                            if xb is not None and pb > 0 and pb < best_pats:
                                best_x, best_pool, best_pats, best_dual = xb, pool_b, pb, max(best_dual, db)

                    # Safety fallback if Z* == z_lb had no integer solution on compact pool
                    if best_x is None:
                        merged = np.array(sorted(set(pool_a.tolist()) | (set(pool_b.tolist()) if pool_b is not None else set())), dtype=np.int64)
                        rem_fb = max(0.5, deadline - time.perf_counter() - 0.3)
                        res_fb = milp(c=np.ones(len(merged)), integrality=np.ones(len(merged)),
                                      bounds=Bounds(0, np.inf),
                                      constraints=LinearConstraint(A[:, merged], d, d),
                                      options={'time_limit': rem_fb, 'mip_rel_gap': 0.0, 'presolve': True})
                        if res_fb.x is not None:
                            xfb = np.rint(res_fb.x).astype(np.int64)
                            best_x, best_pool, best_pats = xfb, merged, int(np.sum(xfb > 0))
                            z_star = int(np.sum(xfb))

                    if best_x is not None:
                        nz = np.where(best_x > 0)[0]
                        orig_idx = [int(keep[best_pool[i]]) for i in nz]
                        orig_rep = [int(best_x[i]) for i in nz]
                        tot_rolls = int(sum(orig_rep))
                        out = dict(status='FEASIBLE', channel='CHANNEL_B',
                                   rollsLowerBound=z_lb, l1RollsOptimalProven=bool(tot_rolls == z_lb),
                                   patternsLowerBound=int(max(1, best_dual)), l2PatternsOptimalProven=False,
                                   totalRolls=tot_rolls, totalOverproduced=0,
                                   lpCalls=lp_calls, poolSize=int(len(best_pool)),
                                   selectedIndices=orig_idx, selectedRepetitions=orig_rep)
                        with open(sys.argv[2], 'w', encoding='utf-8') as f:
                            json.dump(out, f)
                        return

                # 2. Zero-overproduction infeasible -> try allowed overCap > 0 (lex: min over -> min rolls -> min patterns)
                if over_cap > 0 and n0 <= ch_a_thresh:
                    total_d = float(np.sum(d))
                    strips_f = total_strips.astype(np.float64)
                    A_ov = vstack([A0, csc_matrix(strips_f.reshape(1, -1))], format='csc')
                    bl_ov = np.append(d, total_d)
                    bu_ov = np.append(np.full(m, np.inf), total_d + over_cap)
                    M_ov = float(max(10000, int(total_d) * 10 + 1000))
                    c_lex = M_ov * strips_f + 1.0
                    rem = max(0.3, deadline - time.perf_counter())
                    res_ov = milp(c=c_lex, integrality=np.ones(n0), bounds=Bounds(0, np.inf),
                                  constraints=LinearConstraint(A_ov, bl_ov, bu_ov),
                                  options={'time_limit': min(rem * 0.45, 8.0), 'mip_rel_gap': 0.0, 'presolve': True})
                    if res_ov.x is not None:
                        x_ov = np.rint(res_ov.x).astype(np.int64)
                        z_star = int(np.sum(x_ov))
                        over_star = int(np.rint(strips_f @ x_ov - total_d))
                        l1_proven = (res_ov.status == 0)
                        U0 = np.full(n0, z_star, dtype=np.float64)
                        for j in range(n0):
                            s, e = col_ptr[j], col_ptr[j + 1]
                            u_dem = z_star
                            for k in range(s, e):
                                c_ij = int(row_val[k])
                                u_dem = min(u_dem, (int(demands[row_idx[k]]) + over_star) // c_ij)
                            U0[j] = float(max(0, min(u_dem, z_star)))
                        keep = np.where(U0 >= 1)[0]
                        rem_y = max(0.3, deadline - time.perf_counter())
                        x_y, pats_y, st_y, dual_y = solve_y_mip(
                            A0[:, keep], U0[keep], d, z_star, rem_y, over_star=over_star, strips_s=strips_f[keep])
                        if x_y is not None:
                            nz = np.where(x_y > 0)[0]
                            orig_idx = [int(keep[i]) for i in nz]
                            orig_rep = [int(x_y[i]) for i in nz]
                            l2_proven = bool(l1_proven and st_y == 0)
                            out = dict(status='OPTIMAL' if l2_proven else 'FEASIBLE', channel='CHANNEL_A_OVERCAP',
                                       rollsLowerBound=z_star, l1RollsOptimalProven=bool(l1_proven),
                                       patternsLowerBound=int(pats_y if l2_proven else max(1, dual_y)),
                                       l2PatternsOptimalProven=l2_proven,
                                       totalRolls=int(sum(orig_rep)), totalOverproduced=over_star,
                                       lpCalls=lp_calls, poolSize=int(len(keep)),
                                       selectedIndices=orig_idx, selectedRepetitions=orig_rep)
                            with open(sys.argv[2], 'w', encoding='utf-8') as f:
                                json.dump(out, f)
                            return

                out = dict(status='INFEASIBLE', channel='NONE', rollsLowerBound=0, l1RollsOptimalProven=False,
                           patternsLowerBound=0, l2PatternsOptimalProven=False, totalRolls=0, totalOverproduced=0,
                           lpCalls=lp_calls, poolSize=0, selectedIndices=[], selectedRepetitions=[])
                with open(sys.argv[2], 'w', encoding='utf-8') as f:
                    json.dump(out, f)

            if __name__ == '__main__':
                main()
            """;
}
