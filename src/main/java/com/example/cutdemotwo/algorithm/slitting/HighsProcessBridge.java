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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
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
import java.util.function.Predicate;

/**
 * 跨平台 HiGHS 双通道求解适配器。
 * <p>
 * 1. 支持通过 {@code cutdemo.slitting.highs-backend} / {@code HIGHS_BACKEND} 显式选择
 *    {@code auto}（默认）/ {@code scipy} / {@code native} 后端模式；
 * 2. {@code auto} 模式下：当显式配置了 {@code cutdemo.slitting.highs-path} / {@code HIGHS_PATH}
 *    或生产 Linux 存在 {@code /opt/solver/highs} 时优先走原生二进制（{@link Backend#NATIVE_HIGHS}）；
 *    否则优先走温热常驻 {@link Backend#SCIPY_HIGHS} 通道（优先命中项目校准环境 {@code .venv-solver}），
 *    避免开发机本地 {@code data/solver/highs.exe} 冷启动抢占与版本漂移；仅当 SciPy 不可用时再兜底本地二进制；
 * 3. 原生通道通过 {@code highs.opt} 关闭冗余 {@code HiGHS.log} 输出并在清理时带重试释放目录，消除 Windows 文件锁异常；
 * 4. 全程严格响应 {@link ComputationCancellation} 与硬超时强杀。
 */
final class HighsProcessBridge implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(HighsProcessBridge.class);

    static final String PROP_HIGHS_BACKEND = "cutdemo.slitting.highs-backend";
    static final String ENV_HIGHS_BACKEND = "HIGHS_BACKEND";
    static final String PROP_HIGHS_PATH = "cutdemo.slitting.highs-path";
    static final String ENV_HIGHS_PATH = "HIGHS_PATH";
    static final String DEFAULT_UNIX_HIGHS_PATH = "/opt/solver/highs";
    static final String DEFAULT_LOCAL_HIGHS_PATH = "data/solver/highs";
    static final String DEFAULT_LOCAL_HIGHS_EXE_PATH = "data/solver/highs.exe";
    static final String PROP_PYTHON_PATH = "cutdemo.slitting.python-path";
    static final String ENV_PYTHON_PATH = "HIGHS_PYTHON_PATH";
    static final String VENV_WINDOWS_PYTHON_REL = ".venv-solver/Scripts/python.exe";
    static final String VENV_UNIX_PYTHON_REL = ".venv-solver/bin/python";

    private static final long PROBE_TIMEOUT_MS = 8_000L;
    private static final long KILL_GRACE_MS = 2_000L;
    private static final long WARM_READY_TIMEOUT_MS = 12_000L;
    private static final long WARM_IDLE_TTL_NANOS = TimeUnit.SECONDS.toNanos(120L);
    static final int INLINE_IPC_LIMIT_BYTES = 8_388_608;

    enum BackendMode {
        AUTO("auto"),
        SCIPY("scipy"),
        NATIVE("native");

        private final String label;

        BackendMode(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }

        static BackendMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return AUTO;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "auto" -> AUTO;
                case "scipy", "highs-scipy" -> SCIPY;
                case "native", "highs-native" -> NATIVE;
                default -> {
                    log.warn("Unrecognized HiGHS backend mode '{}', falling back to auto", raw);
                    yield AUTO;
                }
            };
        }
    }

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

    static final class WarmWorker {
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

        boolean isAliveAndFresh(long nowNanos, long idleTtlNanos) {
            return process.isAlive() && (nowNanos - lastUsedNanos) < idleTtlNanos;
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
                // 必须在关闭 reader 前先终止子进程树（先孙进程再父进程），避免与 readExecutor 阻塞读在 BufferedReader.lock 上死锁及孙进程残留
                try {
                    process.descendants().forEach(descendant -> {
                        try {
                            descendant.destroyForcibly();
                        } catch (RuntimeException ignored) {
                        }
                    });
                } catch (RuntimeException ignored) {
                }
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
                deleteTempDirWithRetry(workDir);
            }
        }
    }

    private static final int MAX_ACTIVE_WORKERS = 2;

    private final String explicitHighsPath;
    private final String explicitPythonPath;
    private final boolean allowPythonFallback;
    private final BackendMode explicitBackendMode;
    private final Path projectRoot;
    private final long idleTtlNanos;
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
    private final Object pythonProbeLock = new Object();
    private final Predicate<String> pythonProbe;

    private volatile String cachedPythonCmd;
    private volatile boolean pythonProbed;

    HighsProcessBridge() {
        this(null, null, true, null, null);
    }

    HighsProcessBridge(String explicitHighsPath, String explicitPythonPath, boolean allowPythonFallback) {
        this(explicitHighsPath, explicitPythonPath, allowPythonFallback, null, null);
    }

    HighsProcessBridge(
            String explicitHighsPath,
            String explicitPythonPath,
            boolean allowPythonFallback,
            BackendMode explicitBackendMode,
            Path projectRoot
    ) {
        this(explicitHighsPath, explicitPythonPath, allowPythonFallback, explicitBackendMode, projectRoot,
                WARM_IDLE_TTL_NANOS);
    }

    static HighsProcessBridge forRangeProbe() {
        return new HighsProcessBridge(null, null, true, null, null, Long.MAX_VALUE);
    }

    private HighsProcessBridge(String explicitHighsPath, String explicitPythonPath, boolean allowPythonFallback,
            BackendMode explicitBackendMode, Path projectRoot, long idleTtlNanos) {
        this(explicitHighsPath, explicitPythonPath, allowPythonFallback, explicitBackendMode, projectRoot,
                idleTtlNanos, cmd -> HighsBackendLocator.probePythonSciPy(cmd, PROBE_TIMEOUT_MS));
    }

    HighsProcessBridge(String explicitHighsPath, String explicitPythonPath, boolean allowPythonFallback,
            BackendMode explicitBackendMode, Path projectRoot, long idleTtlNanos, Predicate<String> pythonProbe) {
        this.idleTtlNanos = idleTtlNanos;
        this.explicitHighsPath = explicitHighsPath;
        this.explicitPythonPath = explicitPythonPath;
        this.allowPythonFallback = allowPythonFallback;
        this.explicitBackendMode = explicitBackendMode;
        this.projectRoot = (projectRoot == null ? Path.of("") : projectRoot).toAbsolutePath().normalize();
        this.pythonProbe = Objects.requireNonNull(pythonProbe, "pythonProbe");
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

    static BackendMode resolveBackendMode(String sysProp, String envVal) {
        if (HighsBackendLocator.isNonBlank(sysProp)) {
            return BackendMode.parse(sysProp);
        }
        if (HighsBackendLocator.isNonBlank(envVal)) {
            return BackendMode.parse(envVal);
        }
        return BackendMode.AUTO;
    }

    BackendMode effectiveBackendMode() {
        if (explicitBackendMode != null) {
            return explicitBackendMode;
        }
        return resolveBackendMode(System.getProperty(PROP_HIGHS_BACKEND), System.getenv(ENV_HIGHS_BACKEND));
    }

    Backend detectBackend() {
        if (HighsBackendLocator.isNonBlank(explicitHighsPath)) {
            if (resolveRelativeOrAbsoluteExecutable(explicitHighsPath).isPresent()) {
                return Backend.NATIVE_HIGHS;
            }
            return (allowPythonFallback && resolvePythonExecutable().isPresent())
                    ? Backend.SCIPY_HIGHS : Backend.UNAVAILABLE;
        }

        BackendMode mode = effectiveBackendMode();
        if (mode == BackendMode.SCIPY) {
            return (allowPythonFallback && resolvePythonExecutable().isPresent())
                    ? Backend.SCIPY_HIGHS : Backend.UNAVAILABLE;
        }
        if (mode == BackendMode.NATIVE) {
            return resolveNativeBinary().isPresent() ? Backend.NATIVE_HIGHS : Backend.UNAVAILABLE;
        }

        String sysPath = System.getProperty(PROP_HIGHS_PATH);
        String envPath = System.getenv(ENV_HIGHS_PATH);
        if (HighsBackendLocator.isNonBlank(sysPath) || HighsBackendLocator.isNonBlank(envPath)) {
            String configured = HighsBackendLocator.isNonBlank(sysPath) ? sysPath : envPath;
            if (resolveRelativeOrAbsoluteExecutable(configured).isPresent()) {
                return Backend.NATIVE_HIGHS;
            }
            return (allowPythonFallback && resolvePythonExecutable().isPresent())
                    ? Backend.SCIPY_HIGHS : Backend.UNAVAILABLE;
        }
        if (HighsBackendLocator.resolvePathIfExecutable(Path.of(DEFAULT_UNIX_HIGHS_PATH)).isPresent()) {
            return Backend.NATIVE_HIGHS;
        }
        if (allowPythonFallback && resolvePythonExecutable().isPresent()) {
            return Backend.SCIPY_HIGHS;
        }
        if (resolveLocalFallbackNativeBinary().isPresent()) {
            return Backend.NATIVE_HIGHS;
        }
        return Backend.UNAVAILABLE;
    }

    boolean isAvailable() {
        return detectBackend() != Backend.UNAVAILABLE;
    }

    Optional<Path> resolveNativeBinary() {
        if (HighsBackendLocator.isNonBlank(explicitHighsPath)) {
            return resolveRelativeOrAbsoluteExecutable(explicitHighsPath);
        }
        if (effectiveBackendMode() == BackendMode.SCIPY) {
            return Optional.empty();
        }
        String sysPath = System.getProperty(PROP_HIGHS_PATH);
        if (HighsBackendLocator.isNonBlank(sysPath)) {
            return resolveRelativeOrAbsoluteExecutable(sysPath);
        }
        String envPath = System.getenv(ENV_HIGHS_PATH);
        if (HighsBackendLocator.isNonBlank(envPath)) {
            return resolveRelativeOrAbsoluteExecutable(envPath);
        }
        Optional<Path> unixProd = HighsBackendLocator.resolvePathIfExecutable(Path.of(DEFAULT_UNIX_HIGHS_PATH));
        if (unixProd.isPresent()) {
            return unixProd;
        }
        return resolveLocalFallbackNativeBinary();
    }

    private Optional<Path> resolveLocalFallbackNativeBinary() {
        for (String fallbackPath : new String[]{
                DEFAULT_LOCAL_HIGHS_PATH,
                DEFAULT_LOCAL_HIGHS_EXE_PATH,
                "/opt/homebrew/bin/highs",
                "/usr/local/bin/highs"
        }) {
            Optional<Path> found = resolveRelativeOrAbsoluteExecutable(fallbackPath);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private Optional<Path> resolveRelativeOrAbsoluteExecutable(String candidatePath) {
        if (!HighsBackendLocator.isNonBlank(candidatePath)) {
            return Optional.empty();
        }
        Path raw = Path.of(candidatePath.trim());
        Path resolved = raw.isAbsolute() ? raw.normalize() : projectRoot.resolve(raw).normalize();
        return HighsBackendLocator.resolvePathIfExecutable(resolved);
    }

    static Optional<Path> resolveNativeBinary(
            String explicitPath,
            String sysPropPath,
            String envPath,
            Path defaultPath
    ) {
        return HighsBackendLocator.resolveNativeBinary(explicitPath, sysPropPath, envPath, defaultPath);
    }

    Optional<String> resolvePythonExecutable() {
        if (!allowPythonFallback) {
            return Optional.empty();
        }
        if (pythonProbed) {
            return Optional.ofNullable(cachedPythonCmd);
        }
        synchronized (pythonProbeLock) {
            if (pythonProbed) {
                return Optional.ofNullable(cachedPythonCmd);
            }
            List<String> candidates = buildPythonCandidates(
                    explicitPythonPath,
                    System.getProperty(PROP_PYTHON_PATH),
                    System.getenv(ENV_PYTHON_PATH),
                    projectRoot,
                    HighsBackendLocator.isWindowsOs()
            );
            for (String cmd : candidates) {
                if (pythonProbe.test(cmd)) {
                    cachedPythonCmd = cmd;
                    pythonProbed = true;
                    return Optional.of(cmd);
                }
            }
            cachedPythonCmd = null;
            pythonProbed = true;
            return Optional.empty();
        }
    }

    static List<String> buildPythonCandidates(
            String explicitPythonPath, String sysPropPath, String envPath, Path baseDir, boolean windowsOs) {
        return HighsBackendLocator.buildPythonCandidates(
                explicitPythonPath, sysPropPath, envPath, baseDir, windowsOs,
                VENV_WINDOWS_PYTHON_REL, VENV_UNIX_PYTHON_REL);
    }

    static List<String> buildNativeCommand(
            Path binary, Path mpsFile, Path solFile, double timeLimitSec, boolean isMip) {
        return HighsMpsCodec.buildNativeCommand(binary, mpsFile, solFile, timeLimitSec, null);
    }

    static List<String> buildNativeCommand(
            Path binary, Path mpsFile, Path solFile, double timeLimitSec, Path optionsFile) {
        return HighsMpsCodec.buildNativeCommand(binary, mpsFile, solFile, timeLimitSec, optionsFile);
    }

    static void writeMps(Path mpsFile, MpsModel model) throws IOException {
        String[] senseCodes = new String[model.numRows()];
        for (int r = 0; r < model.numRows(); r++) senseCodes[r] = model.rowSense()[r].code;
        HighsMpsCodec.writeMps(mpsFile, model.name(), model.numVars(), model.numRows(),
                model.obj(), model.lb(), model.ub(), model.integerVar(), senseCodes,
                model.rhs(), model.colPtr(), model.rowIdx(), model.rowVal(), model.mip());
    }

    static NativeSolution parseHighsSolution(String content, int numVars) {
        HighsMpsCodec.ParsedSolution parsed = HighsMpsCodec.parseHighsSolution(content, numVars);
        return new NativeSolution(parsed.status(), parsed.optimal(), parsed.feasible(), parsed.objective(), parsed.values());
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
            Path processLog = dir.resolve("native-process.out");
            writeMps(mps, model);
            Path optFile = writeNativeOptionsFile(dir, model.mip(), nodeLimit);
            double solverSec = Math.max(0.05, (remainingMs - flushReserveMs(remainingMs)) / 1000.0);
            List<String> cmd = buildNativeCommand(binary, mps, sol, solverSec, optFile);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(processLog.toFile());
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, remainingMs + KILL_GRACE_MS, 50L, true);
            if (run.timedOut()) {
                throw new ComputationTimeout();
            }
            if (!Files.isRegularFile(sol)) {
                log.warn("Native HiGHS solveMpsNative produced no solution file (exitCode={}): {}",
                        run.exitCode(), HighsMpsCodec.readTail(processLog));
                return new NativeSolution("ERROR", false, false, Double.NaN, new double[model.numVars()]);
            }
            String content = Files.readString(sol, StandardCharsets.UTF_8);
            return parseHighsSolution(content, model.numVars());
        } catch (IOException error) {
            throw new IllegalStateException("原生 HiGHS 进程调用或文件读写失败", error);
        } finally {
            deleteTempDirWithRetry(dir);
        }
    }

    static Path writeNativeOptionsFile(Path dir, boolean mip, int nodeLimit) throws IOException {
        return HighsMpsCodec.writeNativeOptionsFile(dir, mip, nodeLimit);
    }

    /** 通过双并发温热常驻 SciPy HiGHS Worker 池完成单个工艺组求解（支持硬超时强杀与动态预算刷新）。 */
    GroupSolveResponse solveGroupViaSciPy(GroupSolveRequest request, long deadlineNanos) {
        return executeWithWarmWorker(deadlineNanos, "cutdemo-highs-req-", remAfterAcquireMs -> {
            long safetyMarginMs = Math.min(2_500L, remAfterAcquireMs / 6);
            double effectiveSec = Math.min(
                    request.timeLimitSec(),
                    Math.max(0.5, (remAfterAcquireMs - safetyMarginMs) / 1000.0));
            return SlittingInternalJson.writeHighsRequest(request.withTimeLimitSec(effectiveSec));
        }, SlittingInternalJson::readHighsResponse, "SciPy HiGHS 温热求解失败");
    }

    /** 通用稀疏 LP / 节点受限 MIP 求解：优先走原生 highs 二进制，否则复用双并发温热 SciPy Worker 池。 */
    NativeSolution solveGeneric(GenericSolveRequest request, long deadlineNanos) {
        return solveGeneric(request, deadlineNanos, false);
    }

    NativeSolution solveGeneric(GenericSolveRequest request, long deadlineNanos, boolean pricing) {
        Backend backend = detectBackend();
        if (backend == Backend.NATIVE_HIGHS) {
            return solveGenericNative(request, deadlineNanos, pricing);
        }
        if (backend != Backend.SCIPY_HIGHS) {
            throw new IllegalStateException("未检测到可用 HiGHS 后端");
        }
        return executeWithWarmWorker(deadlineNanos, "cutdemo-highs-gen-", remAfterAcquireMs -> {
            double effectiveSec = Math.min(
                    request.timeLimitSec(),
                    Math.max(0.05, remAfterAcquireMs / 1000.0));
            return SlittingInternalJson.writeGenericHighsRequest(request.withTimeLimitSec(effectiveSec));
        }, respBytes -> SlittingInternalJson.readGenericHighsResponse(respBytes, request.numVars()), "SciPy HiGHS 通用求解失败");
    }

    /** 同一稀疏矩阵下的多目标 LP 批量求解（单次 IPC 往返 + Python 侧总截止时间检查）。 */
    List<NativeSolution> solveLpBatch(List<GenericSolveRequest> requests, long deadlineNanos) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        if (requests.size() == 1) {
            return List.of(solveGeneric(requests.get(0), deadlineNanos, false));
        }
        Backend backend = detectBackend();
        if (backend == Backend.NATIVE_HIGHS) {
            List<NativeSolution> out = new java.util.ArrayList<>(requests.size());
            for (GenericSolveRequest req : requests) {
                ComputationCancellation.check();
                out.add(solveGenericNative(req, deadlineNanos, false));
            }
            return out;
        }
        if (backend != Backend.SCIPY_HIGHS) {
            throw new IllegalStateException("未检测到可用 HiGHS 后端");
        }
        GenericSolveRequest template = requests.get(0);
        return executeWithWarmWorker(deadlineNanos, "cutdemo-highs-batch-", remAfterAcquireMs -> {
            double totalSec = Math.max(0.05, remAfterAcquireMs / 1000.0);
            return SlittingInternalJson.writeGenericHighsBatchLpRequest(template, requests, totalSec);
        }, respBytes -> SlittingInternalJson.readGenericHighsBatchLpResponse(respBytes, template.numVars()),
                "SciPy HiGHS 批量 LP 求解失败");
    }

    @FunctionalInterface
    private interface WarmPayloadBuilder {
        byte[] build(long remAfterAcquireMs) throws IOException;
    }

    @FunctionalInterface
    private interface WarmResponseParser<T> {
        T parse(byte[] respBytes) throws IOException;
    }

    private <T> T executeWithWarmWorker(
            long deadlineNanos,
            String tempPrefix,
            WarmPayloadBuilder payloadBuilder,
            WarmResponseParser<T> respParser,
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
            byte[] reqBytes = payloadBuilder.build(remAfterAcquireMs);

            if (reqBytes.length <= INLINE_IPC_LIMIT_BYTES) {
                worker.writer.write("INLINE ");
                worker.writer.write(new String(reqBytes, StandardCharsets.UTF_8));
                worker.writer.write('\n');
                worker.writer.flush();

                String ack = awaitLineWithDeadline(worker.reader, deadlineNanos);
                if (ack != null && ack.startsWith("INLINE_OK ")) {
                    worker.lastUsedNanos = System.nanoTime();
                    T result = respParser.parse(ack.substring(10).getBytes(StandardCharsets.UTF_8));
                    healthy = true;
                    return result;
                }
                if (!"INLINE_TOO_LARGE".equals(ack)) {
                    String errTail = HighsMpsCodec.readTail(worker.logFile);
                    throw new IllegalStateException(failurePrefix + " ack=" + ack + ", log=" + errTail);
                }
            }

            reqDir = Files.createTempDirectory(tempPrefix);
            Path reqFile = reqDir.resolve("request.json");
            Path respFile = reqDir.resolve("response.json");
            Files.write(reqFile, reqBytes);

            worker.writer.write(reqFile.toAbsolutePath() + "\t" + respFile.toAbsolutePath() + "\n");
            worker.writer.flush();

            String ack = awaitLineWithDeadline(worker.reader, deadlineNanos);
            if (!"OK".equals(ack) || !Files.isRegularFile(respFile)) {
                String errTail = HighsMpsCodec.readTail(worker.logFile);
                throw new IllegalStateException(failurePrefix + " ack=" + ack + ", log=" + errTail);
            }
            worker.lastUsedNanos = System.nanoTime();
            T result = respParser.parse(Files.readAllBytes(respFile));
            healthy = true;
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("SciPy HiGHS 温热桥接进程通信失败", error);
        } finally {
            deleteTempDirWithRetry(reqDir);
            releaseWarmWorker(worker, healthy);
            workerPermits.release();
        }
    }

    private NativeSolution solveGenericNative(GenericSolveRequest request, long deadlineNanos, boolean pricing) {
        Path binary = resolveNativeBinary()
                .orElseThrow(() -> new IllegalStateException("未检测到可用的原生 highs 可执行文件"));
        ComputationCancellation.check();
        long remainingMs = remainingMillis(deadlineNanos);
        Path dir = null;
        try {
            dir = Files.createTempDirectory("cutdemo-highs-native-gen-");
            Path mps = dir.resolve("model.mps");
            Path sol = dir.resolve("model.sol");
            Path processLog = dir.resolve("native-process.out");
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
            pb.redirectOutput(processLog.toFile());
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, remainingMs + KILL_GRACE_MS, 50L, true);
            if (run.timedOut()) {
                throw new ComputationTimeout();
            }
            if (!Files.isRegularFile(sol)) {
                log.warn("Native HiGHS solveGenericNative produced no solution file (exitCode={}): {}",
                        run.exitCode(), HighsMpsCodec.readTail(processLog));
                return new NativeSolution("ERROR", false, false, Double.NaN, new double[request.numVars()]);
            }
            String output = Files.readString(sol, StandardCharsets.UTF_8);
            // The second Columns block contains reduced costs. Pricing needs primal values.
            int dualSection = pricing ? output.indexOf("# Dual solution values") : -1;
            return parseHighsSolution(dualSection < 0 ? output : output.substring(0, dualSection), request.numVars());
        } catch (IOException error) {
            throw new IllegalStateException("原生 HiGHS 通用调用或读写失败", error);
        } finally {
            deleteTempDirWithRetry(dir);
        }
    }

    private WarmWorker acquireWarmWorker(String pythonCmd, long deadlineNanos) throws IOException {
        long now = System.nanoTime();
        WarmWorker idle;
        while ((idle = idleWorkers.pollFirst()) != null) {
            if (idle.isAliveAndFresh(now, idleTtlNanos)) {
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
        if (!healthy || closed.get() || !worker.isAliveAndFresh(System.nanoTime(), idleTtlNanos)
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
                String tail = HighsMpsCodec.readTail(errLog);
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

    static void deleteTempDirWithRetry(Path dir) {
        HighsMpsCodec.deleteTempDirWithRetry(dir);
    }

    private static long flushReserveMs(long remMs) { return remMs > 1_800L ? Math.min(1_200L, remMs / 6) : 0L; }

    static long remainingMillis(long deadlineNanos) {
        long rem = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (rem <= 0L) throw new ComputationTimeout();
        return rem;
    }
}
