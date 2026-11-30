package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 跨平台 HiGHS 双通道求解适配器。
 * <p>
 * 1. 优先通道（{@link Backend#NATIVE_HIGHS}，面向生产裸跑 Ubuntu）：探测
 *    {@code cutdemo.slitting.highs-path} / {@code HIGHS_PATH} / {@code /opt/solver/highs}，
 *    通过标准 Free MPS 文件与 {@code --solution_file} 直接调用独立原生 {@code highs} 二进制，零 Python 依赖；
 * 2. 本机桥接通道（{@link Backend#SCIPY_HIGHS}，Windows 开发机立即可用）：探测本机 Python 与
 *    {@code scipy.optimize.milp/linprog}（底层为原生 C++ HiGHS），维护单连接温热常驻子进程复用，
 *    彻底消除反复冷启动开销（~2.2s -> ~几十 ms），空闲 120s 自动回收；
 * 3. 全程严格响应 {@link ComputationCancellation} 与硬超时强杀。
 */
final class HighsProcessBridge implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(HighsProcessBridge.class);

    static final String PROP_HIGHS_PATH = "cutdemo.slitting.highs-path";
    static final String ENV_HIGHS_PATH = "HIGHS_PATH";
    static final String DEFAULT_UNIX_HIGHS_PATH = "/opt/solver/highs";
    static final String DEFAULT_LOCAL_HIGHS_PATH = "data/solver/highs";
    static final String DEFAULT_LOCAL_HIGHS_EXE_PATH = "data/solver/highs.exe";
    static final String PROP_PYTHON_PATH = "cutdemo.slitting.python-path";
    static final String ENV_PYTHON_PATH = "HIGHS_PYTHON_PATH";

    private static final long PROBE_TIMEOUT_MS = 8_000L;
    private static final long KILL_GRACE_MS = 2_000L;
    private static final long WARM_READY_TIMEOUT_MS = 12_000L;
    private static final long WARM_IDLE_TTL_NANOS = TimeUnit.SECONDS.toNanos(120L);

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

    /** 单工艺组批跑请求（用于 SciPy HiGHS 温热进程通道）。 */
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
            double timeLimitSec,
            int minRepetitions,
            int maxExtraRolls,
            int maxTotalRollsCap,
            boolean lpOnly
    ) {
        /** 向后兼容 14 参构造器：标准精确求解模式（最小重复 1 车、允许额外车数 0、无绝对车数上界覆盖）。 */
        GroupSolveRequest(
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
        ) {
            this(widths, demands, rollWidths, pieceWidths, distinctCounts, totalStrips,
                    colPtr, rowIdx, rowVal, maxWidthMm, overCap, profile, channelAThreshold, timeLimitSec,
                    1, 0, 0, false);
        }

        GroupSolveRequest withTimeLimitSec(double effectiveSec) {
            return new GroupSolveRequest(
                    widths, demands, rollWidths, pieceWidths, distinctCounts, totalStrips,
                    colPtr, rowIdx, rowVal, maxWidthMm, overCap, profile, channelAThreshold, effectiveSec,
                    minRepetitions, maxExtraRolls, maxTotalRollsCap, lpOnly);
        }
    }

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

    /** 通用稀疏 LP / 节点受限 MIP 请求（用于双引擎共享 HS-SPR v4 后端）。 */
    record GenericSolveRequest(
            boolean mip,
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
            int nodeLimit,
            double timeLimitSec
    ) {
        GenericSolveRequest withTimeLimitSec(double effectiveSec) {
            return new GenericSolveRequest(
                    mip, numVars, numRows, obj, lb, ub, integerVar, rowSense, rhs,
                    colPtr, rowIdx, rowVal, nodeLimit, effectiveSec);
        }
    }

    private static final class WarmWorker {
        final Process process;
        final Path workDir;
        final Path logFile;
        final BufferedWriter writer;
        final BufferedReader reader;
        volatile long lastUsedNanos;

        WarmWorker(Process process, Path workDir, Path logFile, BufferedWriter writer, BufferedReader reader) {
            this.process = process;
            this.workDir = workDir;
            this.logFile = logFile;
            this.writer = writer;
            this.reader = reader;
            this.lastUsedNanos = System.nanoTime();
        }

        boolean isAliveAndFresh(long nowNanos) {
            return process.isAlive() && (nowNanos - lastUsedNanos) < WARM_IDLE_TTL_NANOS;
        }

        void destroyQuietly(boolean force) {
            try {
                if (!force && process.isAlive()) {
                    try {
                        writer.write("__QUIT__\n");
                        writer.flush();
                    } catch (IOException ignored) {
                    }
                    try {
                        writer.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        process.waitFor(800L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            } finally {
                // 必须在关闭 reader 前先终止子进程，避免与 readExecutor 阻塞读在 BufferedReader.lock 上死锁
                if (process.isAlive()) {
                    process.destroyForcibly();
                    try {
                        process.waitFor(1_000L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    writer.close();
                } catch (IOException ignored) {
                }
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
                deleteWorkDirWithRetry(workDir);
            }
        }

        private static void deleteWorkDirWithRetry(Path workDir) {
            if (workDir == null) {
                return;
            }
            for (int attempt = 0; attempt < 3; attempt++) {
                if (!Files.exists(workDir)) {
                    return;
                }
                IsolatedProcessRunner.deleteTempDirectory(workDir);
                if (!Files.exists(workDir)) {
                    return;
                }
                try {
                    Thread.sleep(30L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static final int MAX_ACTIVE_WORKERS = 2;

    private final String explicitHighsPath;
    private final String explicitPythonPath;
    private final boolean allowPythonFallback;
    private final Semaphore workerPermits = new Semaphore(MAX_ACTIVE_WORKERS, true);
    private final ConcurrentLinkedDeque<WarmWorker> idleWorkers = new ConcurrentLinkedDeque<>();
    private final Set<WarmWorker> activeWorkers = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger readerThreadSeq = new AtomicInteger(0);
    private final ExecutorService readExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "highs-warm-reader-" + readerThreadSeq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    private final Thread shutdownHook;

    private volatile String cachedPythonCmd;
    private volatile boolean pythonProbed;

    HighsProcessBridge() {
        this(null, null, true);
    }

    HighsProcessBridge(String explicitHighsPath, String explicitPythonPath, boolean allowPythonFallback) {
        this.explicitHighsPath = explicitHighsPath;
        this.explicitPythonPath = explicitPythonPath;
        this.allowPythonFallback = allowPythonFallback;
        this.shutdownHook = registerShutdownCleanup(this);
    }

    private static Thread registerShutdownCleanup(HighsProcessBridge bridge) {
        WeakReference<HighsProcessBridge> ref = new WeakReference<>(bridge);
        Thread hook = new Thread(() -> {
            HighsProcessBridge target = ref.get();
            if (target != null) {
                target.close();
            }
        }, "highs-bridge-shutdown");
        try {
            Runtime.getRuntime().addShutdownHook(hook);
            return hook;
        } catch (IllegalStateException ignored) {
            // JVM already shutting down
            return null;
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (shutdownHook != null && Thread.currentThread() != shutdownHook) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // JVM already shutting down
            }
        }
        evictAllWorkers();
        readExecutor.shutdownNow();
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
        if (explicitHighsPath != null && !explicitHighsPath.isBlank()) {
            Path p = Path.of(explicitHighsPath.trim()).toAbsolutePath().normalize();
            return isExecutableFile(p) ? Optional.of(p) : Optional.empty();
        }
        Optional<Path> configured = resolveNativeBinary(
                null,
                System.getProperty(PROP_HIGHS_PATH),
                System.getenv(ENV_HIGHS_PATH),
                Path.of(DEFAULT_UNIX_HIGHS_PATH)
        );
        if (configured.isPresent()) {
            return configured;
        }
        for (String fallbackPath : new String[]{
                DEFAULT_LOCAL_HIGHS_PATH,
                DEFAULT_LOCAL_HIGHS_EXE_PATH,
                "/opt/homebrew/bin/highs",
                "/usr/local/bin/highs"
        }) {
            Path p = Path.of(fallbackPath).toAbsolutePath().normalize();
            if (isExecutableFile(p)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    static Optional<Path> resolveNativeBinary(
            String explicitPath,
            String sysPropPath,
            String envPath,
            Path defaultPath
    ) {
        for (String candidate : new String[]{explicitPath, sysPropPath, envPath}) {
            if (candidate != null && !candidate.isBlank()) {
                Path p = Path.of(candidate.trim()).toAbsolutePath().normalize();
                if (isExecutableFile(p)) {
                    return Optional.of(p);
                }
            }
        }
        if (defaultPath != null) {
            Path p = defaultPath.toAbsolutePath().normalize();
            if (isExecutableFile(p)) {
                return Optional.of(p);
            }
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
        return buildNativeCommand(binary, mpsFile, solFile, timeLimitSec, (Path) null);
    }

    /** 构造独立原生 highs 二进制标准命令行（MIP 选项通过 {@code --options_file} 传递）。 */
    static List<String> buildNativeCommand(
            Path binary,
            Path mpsFile,
            Path solFile,
            double timeLimitSec,
            Path optionsFile
    ) {
        double safeSec = Math.max(0.05, timeLimitSec);
        List<String> cmd = new ArrayList<>(14);
        cmd.add(binary.toString());
        cmd.add(mpsFile.toString());
        cmd.add("--time_limit");
        cmd.add(String.format(Locale.ROOT, "%.3f", safeSec));
        cmd.add("--random_seed=0");
        cmd.add("--threads=1");
        cmd.add("--presolve=on");
        if (optionsFile != null) {
            cmd.add("--options_file");
            cmd.add(optionsFile.toString());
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
                } else if (isInt) {
                    w.write(" PL BND       ");
                    w.write(col);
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
    NativeSolution solveMpsNative(MpsModel model, long deadlineNanos) { return solveMpsNative(model, deadlineNanos, 0); }

    NativeSolution solveMpsNative(MpsModel model, long deadlineNanos, int nodeLimit) {
        Path binary = resolveNativeBinary()
                .orElseThrow(() -> new IllegalStateException("未检测到可用的原生 highs 可执行文件"));
        ComputationCancellation.check();
        long remainingMs = remainingMillis(deadlineNanos);
        Path dir = null;
        try {
            dir = Files.createTempDirectory("cutdemo-highs-native-");
            Path mps = dir.resolve("model.mps");
            Path sol = dir.resolve("model.sol");
            Path logFile = dir.resolve("highs.log");
            writeMps(mps, model);
            Path optFile = writeNativeOptionsFile(dir, model.mip(), nodeLimit);
            double solverSec = Math.max(0.05, (remainingMs - flushReserveMs(remainingMs)) / 1000.0);
            List<String> cmd = buildNativeCommand(binary, mps, sol, solverSec, optFile);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(logFile.toFile());
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, remainingMs + KILL_GRACE_MS, 50L, true);
            if (run.timedOut()) {
                throw new ComputationTimeout();
            }
            if (!Files.isRegularFile(sol)) {
                log.warn("Native HiGHS solveMpsNative produced no solution file (exitCode={}): {}",
                        run.exitCode(), readTail(logFile));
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

    private static Path writeNativeOptionsFile(Path dir, boolean mip, int nodeLimit) throws IOException {
        if (!mip) {
            return null;
        }
        StringBuilder sb = new StringBuilder("mip_rel_gap = 0.0\n");
        if (nodeLimit > 0) {
            sb.append("mip_max_nodes = ").append(nodeLimit).append('\n');
        }
        Path optFile = dir.resolve("highs.opt");
        Files.writeString(optFile, sb.toString(), StandardCharsets.UTF_8);
        return optFile;
    }

    /** 通过双并发温热常驻 SciPy HiGHS Worker 池完成单个工艺组求解（支持硬超时强杀与动态预算刷新）。 */
    GroupSolveResponse solveGroupViaSciPy(GroupSolveRequest request, long deadlineNanos) {
        return executeWithWarmWorker(deadlineNanos, "cutdemo-highs-req-", (reqFile, remAfterAcquireMs) -> {
            long safetyMarginMs = Math.min(2_500L, remAfterAcquireMs / 6);
            double effectiveSec = Math.min(
                    request.timeLimitSec(),
                    Math.max(0.5, (remAfterAcquireMs - safetyMarginMs) / 1000.0));
            Files.write(reqFile, SlittingInternalJson.writeHighsRequest(request.withTimeLimitSec(effectiveSec)));
        }, respFile -> SlittingInternalJson.readHighsResponse(Files.readAllBytes(respFile)), "SciPy HiGHS 温热求解失败");
    }

    /** 通用稀疏 LP / 节点受限 MIP 求解：优先走原生 highs 二进制，否则复用双并发温热 SciPy Worker 池。 */
    NativeSolution solveGeneric(GenericSolveRequest request, long deadlineNanos) {
        Backend backend = detectBackend();
        if (backend == Backend.NATIVE_HIGHS) {
            return solveGenericNative(request, deadlineNanos);
        }
        if (backend != Backend.SCIPY_HIGHS) {
            throw new IllegalStateException("未检测到可用 HiGHS 后端");
        }
        return executeWithWarmWorker(deadlineNanos, "cutdemo-highs-gen-", (reqFile, remAfterAcquireMs) -> {
            double effectiveSec = Math.min(
                    request.timeLimitSec(),
                    Math.max(0.05, remAfterAcquireMs / 1000.0));
            Files.write(reqFile, SlittingInternalJson.writeGenericHighsRequest(request.withTimeLimitSec(effectiveSec)));
        }, respFile -> SlittingInternalJson.readGenericHighsResponse(Files.readAllBytes(respFile), request.numVars()), "SciPy HiGHS 通用求解失败");
    }

    @FunctionalInterface
    private interface WarmRequestWriter {
        void write(Path reqFile, long remAfterAcquireMs) throws IOException;
    }

    @FunctionalInterface
    private interface WarmResponseReader<T> {
        T read(Path respFile) throws IOException;
    }

    private <T> T executeWithWarmWorker(
            long deadlineNanos,
            String tempPrefix,
            WarmRequestWriter reqWriter,
            WarmResponseReader<T> respReader,
            String failurePrefix
    ) {
        if (closed.get()) {
            throw new IllegalStateException("HiGHS 桥接器已关闭");
        }
        String pythonCmd = resolvePythonExecutable()
                .orElseThrow(() -> new IllegalStateException("未检测到可用的 Python + SciPy(HiGHS) 运行环境"));
        ComputationCancellation.check();
        long remWaitMs = remainingMillis(deadlineNanos);
        boolean acquired;
        try {
            acquired = workerPermits.tryAcquire(remWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("计算收到停止请求");
        }
        if (!acquired) {
            throw new ComputationTimeout();
        }
        Path reqDir = null;
        WarmWorker worker = null;
        boolean healthy = false;
        try {
            ComputationCancellation.check();
            if (closed.get()) {
                throw new IllegalStateException("HiGHS 桥接器已关闭");
            }
            worker = acquireWarmWorker(pythonCmd, deadlineNanos);
            long remAfterAcquireMs = remainingMillis(deadlineNanos);
            reqDir = Files.createTempDirectory(tempPrefix);
            Path reqFile = reqDir.resolve("request.json");
            Path respFile = reqDir.resolve("response.json");
            reqWriter.write(reqFile, remAfterAcquireMs);

            worker.writer.write(reqFile.toAbsolutePath() + "\t" + respFile.toAbsolutePath() + "\n");
            worker.writer.flush();

            String ack = awaitLineWithDeadline(worker.reader, deadlineNanos);
            if (!"OK".equals(ack) || !Files.isRegularFile(respFile)) {
                String errTail = readTail(worker.logFile);
                throw new IllegalStateException(failurePrefix + " ack=" + ack + ", log=" + errTail);
            }
            worker.lastUsedNanos = System.nanoTime();
            T result = respReader.read(respFile);
            healthy = true;
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("SciPy HiGHS 温热桥接进程通信失败", error);
        } finally {
            IsolatedProcessRunner.deleteTempDirectory(reqDir);
            releaseWarmWorker(worker, healthy);
            workerPermits.release();
        }
    }

    private NativeSolution solveGenericNative(GenericSolveRequest request, long deadlineNanos) {
        Path binary = resolveNativeBinary()
                .orElseThrow(() -> new IllegalStateException("未检测到可用的原生 highs 可执行文件"));
        ComputationCancellation.check();
        long remainingMs = remainingMillis(deadlineNanos);
        Path dir = null;
        try {
            dir = Files.createTempDirectory("cutdemo-highs-native-gen-");
            Path mps = dir.resolve("model.mps");
            Path sol = dir.resolve("model.sol");
            Path logFile = dir.resolve("highs.log");
            MpsModel model = new MpsModel(
                    "HS_SPR",
                    request.numVars(),
                    request.numRows(),
                    request.obj(),
                    request.lb(),
                    request.ub(),
                    request.integerVar(),
                    request.rowSense(),
                    request.rhs(),
                    request.colPtr(),
                    request.rowIdx(),
                    request.rowVal(),
                    request.mip()
            );
            writeMps(mps, model);
            double solverSec = Math.max(0.05, Math.min(request.timeLimitSec(), (remainingMs - flushReserveMs(remainingMs)) / 1000.0));
            Path optFile = writeNativeOptionsFile(dir, request.mip(), request.nodeLimit());
            List<String> cmd = buildNativeCommand(binary, mps, sol, solverSec, optFile);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(logFile.toFile());
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, remainingMs + KILL_GRACE_MS, 50L, true);
            if (run.timedOut()) {
                throw new ComputationTimeout();
            }
            if (!Files.isRegularFile(sol)) {
                log.warn("Native HiGHS solveGenericNative produced no solution file (exitCode={}): {}",
                        run.exitCode(), readTail(logFile));
                return new NativeSolution("ERROR", false, false, Double.NaN, new double[request.numVars()]);
            }
            return parseHighsSolution(Files.readString(sol, StandardCharsets.UTF_8), request.numVars());
        } catch (IOException error) {
            throw new IllegalStateException("原生 HiGHS 通用调用或读写失败", error);
        } finally {
            IsolatedProcessRunner.deleteTempDirectory(dir);
        }
    }

    private WarmWorker acquireWarmWorker(String pythonCmd, long deadlineNanos) throws IOException {
        long now = System.nanoTime();
        WarmWorker idle;
        while ((idle = idleWorkers.pollFirst()) != null) {
            if (idle.isAliveAndFresh(now)) {
                activeWorkers.add(idle);
                return idle;
            }
            idle.destroyQuietly(false);
        }
        WarmWorker spawned = spawnWarmWorker(pythonCmd, deadlineNanos);
        activeWorkers.add(spawned);
        return spawned;
    }

    private void releaseWarmWorker(WarmWorker worker, boolean healthy) {
        if (worker == null) {
            return;
        }
        activeWorkers.remove(worker);
        if (!healthy || closed.get() || !worker.isAliveAndFresh(System.nanoTime())
                || idleWorkers.size() >= MAX_ACTIVE_WORKERS) {
            worker.destroyQuietly(!healthy);
            return;
        }
        idleWorkers.offerFirst(worker);
        if (closed.get()) {
            WarmWorker drained;
            while ((drained = idleWorkers.pollFirst()) != null) {
                drained.destroyQuietly(false);
            }
        }
    }

    private WarmWorker spawnWarmWorker(String pythonCmd, long deadlineNanos) throws IOException {
        Path dir = Files.createTempDirectory("cutdemo-highs-warm-");
        Path script = dir.resolve("highs_worker.py");
        Path errLog = dir.resolve("worker.err.log");
        Files.writeString(script, HighsSciPyScript.WORKER_SCRIPT, StandardCharsets.UTF_8);

        ProcessBuilder pb = new ProcessBuilder(pythonCmd, "-u", script.toString(), "--warm");
        if (dir.getParent() != null) {
            pb.directory(dir.getParent().toFile());
        }
        pb.redirectError(errLog.toFile());

        Process proc = pb.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
        WarmWorker candidate = new WarmWorker(proc, dir, errLog, writer, reader);

        long readyDeadline = Math.min(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WARM_READY_TIMEOUT_MS));
        try {
            String readyLine = awaitLineWithDeadline(reader, readyDeadline);
            if (!"READY".equals(readyLine)) {
                String tail = readTail(errLog);
                candidate.destroyQuietly(true);
                throw new IllegalStateException("SciPy HiGHS 温热进程握手失败: " + readyLine + ", log=" + tail);
            }
            if (closed.get()) {
                candidate.destroyQuietly(true);
                throw new IllegalStateException("HiGHS 桥接器已关闭");
            }
            return candidate;
        } catch (RuntimeException ex) {
            candidate.destroyQuietly(true);
            throw ex;
        }
    }

    private void evictAllWorkers() {
        WarmWorker idle;
        while ((idle = idleWorkers.pollFirst()) != null) {
            idle.destroyQuietly(false);
        }
        for (WarmWorker active : List.copyOf(activeWorkers)) {
            active.destroyQuietly(true);
        }
        activeWorkers.clear();
    }

    private String awaitLineWithDeadline(BufferedReader reader, long deadlineNanos) {
        ComputationCancellation.check();
        if (System.nanoTime() >= deadlineNanos) {
            throw new ComputationTimeout();
        }
        Future<String> future = readExecutor.submit(reader::readLine);
        try {
            while (true) {
                ComputationCancellation.check();
                long remNanos = deadlineNanos - System.nanoTime();
                if (remNanos <= 0L) {
                    future.cancel(true);
                    throw new ComputationTimeout();
                }
                long waitMs = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNanos)));
                try {
                    return future.get(waitMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // continue polling cancellation and deadline
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new CancellationException("计算收到停止请求");
        } catch (ExecutionException e) {
            throw new IllegalStateException("读取 HiGHS Worker 输出失败", e.getCause());
        }
    }

    private static String readTail(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return "";
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.length() > 600 ? text.substring(text.length() - 600) : text;
        } catch (IOException ignored) {
            return "";
        }
    }

    private static long flushReserveMs(long remMs) { return remMs > 1_800L ? Math.min(1_200L, remMs / 6) : 0L; }

    static long remainingMillis(long deadlineNanos) {
        long rem = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (rem <= 0L) throw new ComputationTimeout();
        return rem;
    }
}
