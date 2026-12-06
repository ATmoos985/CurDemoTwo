package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;

import com.google.ortools.Loader;
import changyang.cut.apsmodule.generator.NewSolver.CuttingSolver;
import changyang.cut.apsmodule.service.*;
import changyang.cut.apsmodule.solver.kernel.*;
import changyang.cut.apsmodule.solver.kernel.execution.SolverExecutionContext;
import com.example.cutdemotwo.contracts.slitting.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Pure legacy-kernel adapter (zero Spring/Jackson dependencies). Reuses warm isolated JVMs while enforcing hard kill on timeout/cancel. */
public class LinearSlittingSolverEngine implements ISlittingSolverEngine, AutoCloseable {
    static final String DEFAULT_CHILD_XMX = "768m";
    static final int MAX_CHILD_THREADS = 8;
    static final int DEFAULT_MAX_IDLE_WORKERS = 2;
    static final long DEFAULT_IDLE_TTL_SECONDS = 120L;
    static final int DEFAULT_MAX_ACTIVE_WORKERS = 2;
    static final int STDERR_RING_CAPACITY_BYTES = SlittingWorkerProcessPool.STDERR_RING_CAPACITY_BYTES;
    private static final int MAX_WORKERS_LIMIT = 16;
    private static final String WORKER_FLAG = "--worker";
    private static final String WARM_WORKER_PROP = "cutdemo.slitting.warmWorker";

    private final String childXmx;
    private final int childThreads;
    private final SlittingWorkerProcessPool workerPool;

    public LinearSlittingSolverEngine() { this(DEFAULT_CHILD_XMX, defaultChildThreads(), DEFAULT_MAX_IDLE_WORKERS, DEFAULT_IDLE_TTL_SECONDS, DEFAULT_MAX_ACTIVE_WORKERS); }
    public LinearSlittingSolverEngine(String childXmx) { this(childXmx, defaultChildThreads(), DEFAULT_MAX_IDLE_WORKERS, DEFAULT_IDLE_TTL_SECONDS, DEFAULT_MAX_ACTIVE_WORKERS); }
    public LinearSlittingSolverEngine(String childXmx, int childThreads) { this(childXmx, childThreads, DEFAULT_MAX_IDLE_WORKERS, DEFAULT_IDLE_TTL_SECONDS, DEFAULT_MAX_ACTIVE_WORKERS); }

    public LinearSlittingSolverEngine(String childXmx, int childThreads, int maxIdleWorkers, long idleTtlSeconds, int maxActiveWorkers) {
        this.childXmx = normalizeChildXmx(childXmx);
        this.childThreads = normalizeChildThreads(childThreads);
        int normalizedMaxIdle = normalizeMaxIdleWorkers(maxIdleWorkers);
        long normalizedIdleTtl = normalizeIdleTtlSeconds(idleTtlSeconds);
        int normalizedMaxActive = normalizeMaxActiveWorkers(maxActiveWorkers);
        this.workerPool = new SlittingWorkerProcessPool(
                normalizedMaxIdle,
                normalizedIdleTtl,
                normalizedMaxActive,
                parentPid -> workerCommand(parentPid, this.childXmx, this.childThreads),
                this::isAvailable);
    }

    public LinearSlittingSolverEngine(String childXmx, String childThreads, int maxIdleWorkers, long idleTtlSeconds, int maxActiveWorkers) {
        this(childXmx, normalizeChildThreads(childThreads), maxIdleWorkers, idleTtlSeconds, maxActiveWorkers);
    }

    static int normalizeMaxIdleWorkers(int raw) {
        if (raw < 0 || raw > MAX_WORKERS_LIMIT) throw new IllegalArgumentException("无效的一维空闲子进程上限配置 cutdemo.slitting.max-idle-workers: " + raw);
        return raw;
    }

    static long normalizeIdleTtlSeconds(long raw) {
        if (raw < 1L || raw > 86_400L) throw new IllegalArgumentException("无效的一维空闲子进程存活时间配置 cutdemo.slitting.idle-ttl-seconds: " + raw);
        return raw;
    }

    static int normalizeMaxActiveWorkers(int raw) {
        if (raw < 1 || raw > MAX_WORKERS_LIMIT) throw new IllegalArgumentException("无效的一维并发活跃子进程上限配置 cutdemo.slitting.max-active-workers: " + raw);
        return raw;
    }

    int maxIdleWorkers() { return workerPool.maxIdleWorkers(); }
    long idleTtlSeconds() { return workerPool.idleTtlSeconds(); }
    int maxActiveWorkers() { return workerPool.maxActiveWorkers(); }
    static int defaultChildThreads() { return defaultChildThreads(Runtime.getRuntime().availableProcessors()); }
    static int defaultChildThreads(int availableProcessors) { return Math.max(1, Math.min(3, Math.max(1, availableProcessors) / 2)); }

    static int normalizeChildThreads(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || "auto".equalsIgnoreCase(value)) return defaultChildThreads();
        try {
            return normalizeChildThreads(Integer.parseInt(value));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("无效的一维子进程线程上限配置 cutdemo.slitting.child-threads: " + raw, error);
        }
    }

    static int normalizeChildThreads(int raw) {
        if (raw < 1 || raw > MAX_CHILD_THREADS) throw new IllegalArgumentException("无效的一维子进程线程上限配置 cutdemo.slitting.child-threads: " + raw);
        return raw;
    }

    static int resolveKernelParallelThreads() {
        String configured = System.getProperty("cutting.parallel.globalThreads");
        if (configured != null && !configured.isBlank()) {
            try { return Math.max(1, Math.min(MAX_CHILD_THREADS, Integer.parseInt(configured.trim()))); }
            catch (NumberFormatException ignored) {}
        }
        return defaultChildThreads();
    }

    int childThreads() { return childThreads; }

    static String normalizeChildXmx(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!value.matches("([1-9][0-9]{1,4}[mM]|[1-9][0-9]{0,1}[gG])")) throw new IllegalArgumentException("无效的一维子进程堆上限配置 cutdemo.slitting.child-xmx: " + raw);
        return value;
    }

    @Override public String getEngineType() { return "ortools-1d"; }
    @Override public boolean isAvailable() { return Files.isExecutable(javaExecutable()); }
    private static Path javaExecutable() {
        String launcher = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", launcher);
    }

    @Override public void warmUpAsync() { workerPool.warmUpAsync(); }
    @Override public void close() { workerPool.close(); }
    int idleWorkerCount() { return workerPool.idleWorkerCount(); }
    int evictExpiredIdleWorkers() { return workerPool.evictExpiredIdleWorkers(); }

    @Override public SlittingResult solve(SlittingProblem problem) {
        return solveWithDiagnostics(problem).result();
    }

    public OrToolsSlittingDiagnostics.DetailedResult solveWithDiagnostics(SlittingProblem problem) {
        SlittingValidation.validateProblem(problem);
        if (workerPool.isClosed()) {
            throw new IllegalStateException("一维计算引擎已关闭");
        }
        long startedAt = System.currentTimeMillis();
        Path directory = null;
        try {
            ComputationCancellation.check();
            byte[] problemBytes = SlittingInternalJson.writeProblem(problem);
            long totalTimeoutNanos = TimeUnit.SECONDS.toNanos(Math.max(1, problem.timeLimitSeconds()));
            long deadlineNanos = System.nanoTime() + totalTimeoutNanos;

            if (problemBytes.length <= SlittingWorkerProcessPool.INLINE_IPC_LIMIT_BYTES) {
                String respLine = workerPool.executeInlineOnWarmWorker(
                        new String(problemBytes, StandardCharsets.UTF_8), deadlineNanos);
                var payload = SlittingInternalJson.readInlineWorkerPayload(respLine);
                if ("INVALID".equals(payload.status())) {
                    throw new SlittingValidation.ValidationException("INVALID_RESULT", "内核候选结果未通过独立验收，未发布结果");
                }
                if ("OK".equals(payload.status())) {
                    SlittingValidation.validateResult(problem, payload.result());
                    OrToolsSlittingDiagnostics diag = payload.diagnostics() != null
                            ? payload.diagnostics()
                            : OrToolsSlittingDiagnostics.none("UNKNOWN", System.currentTimeMillis() - startedAt);
                    return new OrToolsSlittingDiagnostics.DetailedResult(payload.result(), diag);
                }
                if (!"TOO_LARGE".equals(payload.status())) {
                    throw new IllegalStateException("一维计算进程失败，status=" + payload.status());
                }
            }

            directory = Files.createTempDirectory("cutdemo-slitting-");
            Path input = directory.resolve("input.json"), output = directory.resolve("output.json");
            Path diagPath = directory.resolve("diagnostics.json");
            Files.write(input, problemBytes);

            String response = workerPool.executeOnWarmWorker(input, output, deadlineNanos);

            if ("INVALID".equals(response)) {
                throw new SlittingValidation.ValidationException("INVALID_RESULT", "内核候选结果未通过独立验收，未发布结果");
            }
            if (!"OK".equals(response) || !Files.isRegularFile(output) || Files.size(output) > SlittingWorkerProcessPool.INLINE_IPC_LIMIT_BYTES) {
                throw new IllegalStateException("一维计算进程失败或输出超限，response=" + response);
            }
            var result = SlittingInternalJson.readResult(Files.readAllBytes(output));
            SlittingValidation.validateResult(problem, result);
            OrToolsSlittingDiagnostics diag = Files.isRegularFile(diagPath)
                    ? SlittingInternalJson.readDiagnostics(Files.readAllBytes(diagPath))
                    : OrToolsSlittingDiagnostics.none("UNKNOWN", System.currentTimeMillis() - startedAt);
            return new OrToolsSlittingDiagnostics.DetailedResult(result, diag);
        } catch (IOException error) {
            throw new IllegalStateException("一维计算进程启动或结果读取失败", error);
        } finally {
            IsolatedProcessRunner.deleteTempDirectory(directory);
        }
    }

    static List<String> command(Path input, Path output, long parentPid) throws IOException {
        return command(input, output, parentPid, DEFAULT_CHILD_XMX, defaultChildThreads());
    }

    static List<String> command(Path input, Path output, long parentPid, String childXmx) throws IOException {
        return command(input, output, parentPid, childXmx, defaultChildThreads());
    }

    static List<String> command(Path input, Path output, long parentPid, String childXmx, int childThreads) throws IOException {
        var args = baseJvmCommand(childXmx, childThreads, false);
        args.addAll(List.of(input.toString(), output.toString(), Long.toString(parentPid)));
        return args;
    }

    static List<String> workerCommand(long parentPid, String childXmx) throws IOException {
        return workerCommand(parentPid, childXmx, defaultChildThreads());
    }

    static List<String> workerCommand(long parentPid, String childXmx, int childThreads) throws IOException {
        var args = baseJvmCommand(childXmx, childThreads, true);
        args.addAll(List.of(WORKER_FLAG, Long.toString(parentPid)));
        return args;
    }

    private static List<String> baseJvmCommand(String childXmx, int childThreads, boolean warmWorker) throws IOException {
        int normalizedThreads = normalizeChildThreads(childThreads);
        int activeProcessors = Math.max(2, normalizedThreads);
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var args = new ArrayList<>(List.of(
                javaExecutable().toString(),
                "-Xmx" + normalizeChildXmx(childXmx),
                "-XX:ActiveProcessorCount=" + activeProcessors,
                "-Dcutting.parallel.globalThreads=" + normalizedThreads));
        if (warmWorker) {
            args.add("-D" + WARM_WORKER_PROP + "=true");
        }
        boolean boot = false;
        if (!cp.contains(java.io.File.pathSeparator) && Files.isRegularFile(Path.of(cp))) {
            try (var jar = new java.util.zip.ZipFile(cp)) {
                boot = jar.getEntry("BOOT-INF/classes/") != null;
            }
        }
        if (boot) {
            args.add("-Dloader.main=" + LinearSlittingSolverEngine.class.getName());
        }
        args.addAll(List.of(
                "-cp",
                cp,
                boot ? "org.springframework.boot.loader.launch.PropertiesLauncher"
                        : LinearSlittingSolverEngine.class.getName()));
        return args;
    }

    /** Child entry point deliberately starts no HTTP server, inventory service or Spring context. */
    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && WORKER_FLAG.equals(args[0])) {
            runWorkerLoop(Long.parseLong(args[1]));
            return;
        }
        var p = SlittingInternalJson.readProblem(Files.readAllBytes(Path.of(args[0])));
        SlittingValidation.validateProblem(p);
        long parent = Long.parseLong(args[2]), deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(p.timeLimitSeconds());
        var watchdog = new Thread(() -> {
            for (;;) {
                if (System.nanoTime() >= deadline || ProcessHandle.of(parent).filter(ProcessHandle::isAlive).isEmpty()) {
                    Runtime.getRuntime().halt(124);
                }
                try { Thread.sleep(100); } catch (InterruptedException ignored) { return; }
            }
        }, "slitting-parent-watch");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            var result = solveKernel(p);
            Files.write(Path.of(args[1]), SlittingInternalJson.writeResult(result));
        } catch (SlittingValidation.ValidationException rejected) {
            System.exit(2);
        }
        System.exit(0);
    }

    private static void runWorkerLoop(long parentPid) throws Exception {
        // 保留原始 stdout 仅用于 UTF-8 协议通信，将常规 stdout 重定向到 stderr（已被父进程丢弃），防止日志与平台默认编码污染协议流。
        PrintStream protocolOut = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        System.setOut(System.err);

        AtomicLong requestDeadlineNanos = new AtomicLong(0L);
        Thread watchdog = new Thread(() -> {
            for (;;) {
                long deadline = requestDeadlineNanos.get();
                if ((deadline > 0L && System.nanoTime() >= deadline)
                        || ProcessHandle.of(parentPid).filter(ProcessHandle::isAlive).isEmpty()) {
                    Runtime.getRuntime().halt(124);
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
        }, "slitting-worker-watch");
        watchdog.setDaemon(true);
        watchdog.start();

        // 预先加载 OR-Tools native 库，消除首次求解冷启动延迟。
        Loader.loadNativeLibraries();
        protocolOut.println("READY");
        protocolOut.flush();

        var decoder = Base64.getDecoder();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if ("QUIT".equals(line)) {
                    break;
                }
                if (line.startsWith("SOLVE_INLINE ")) {
                    int spaceIdx = line.indexOf(' ', "SOLVE_INLINE ".length());
                    if (spaceIdx <= "SOLVE_INLINE ".length()) {
                        protocolOut.println("{\"status\":\"ERROR\"}");
                        protocolOut.flush();
                        continue;
                    }
                    long workerBudgetMs = parseWorkerBudgetMs(line.substring("SOLVE_INLINE ".length(), spaceIdx));
                    String jsonPayload = line.substring(spaceIdx + 1);
                    long watchdogMs = workerBudgetMs + 600L;
                    long internalBudgetOverrideMs = computeWorkerInternalBudgetMs(workerBudgetMs);
                    requestDeadlineNanos.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(watchdogMs));
                    try {
                        SlittingProblem problem = SlittingInternalJson.readProblem(jsonPayload.getBytes(StandardCharsets.UTF_8));
                        SlittingValidation.validateProblem(problem);
                        var detailed = solveKernelWithDiagnostics(problem, internalBudgetOverrideMs);
                        byte[] encoded = SlittingInternalJson.writeInlineWorkerSuccess(detailed.result(), detailed.diagnostics());
                        if (encoded.length <= SlittingWorkerProcessPool.INLINE_IPC_LIMIT_BYTES) {
                            protocolOut.println(new String(encoded, StandardCharsets.UTF_8));
                        } else {
                            protocolOut.println("{\"status\":\"TOO_LARGE\"}");
                        }
                    } catch (SlittingValidation.ValidationException rejected) {
                        protocolOut.println("{\"status\":\"INVALID\"}");
                    } catch (Throwable err) {
                        protocolOut.println("{\"status\":\"ERROR\"}");
                    } finally {
                        requestDeadlineNanos.set(0L);
                        protocolOut.flush();
                    }
                    continue;
                }
                if (!line.startsWith("SOLVE ")) {
                    protocolOut.println("ERROR");
                    protocolOut.flush();
                    continue;
                }
                String[] parts = line.split(" ");
                if (parts.length != 4) {
                    protocolOut.println("ERROR");
                    protocolOut.flush();
                    continue;
                }
                Path inputPath = Path.of(new String(decoder.decode(parts[1]), StandardCharsets.UTF_8));
                Path outputPath = Path.of(new String(decoder.decode(parts[2]), StandardCharsets.UTF_8));
                long workerBudgetMs = parseWorkerBudgetMs(parts[3]);
                long watchdogMs = workerBudgetMs + 600L;
                long internalBudgetOverrideMs = computeWorkerInternalBudgetMs(workerBudgetMs);
                requestDeadlineNanos.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(watchdogMs));
                try {
                    SlittingProblem problem = SlittingInternalJson.readProblem(Files.readAllBytes(inputPath));
                    SlittingValidation.validateProblem(problem);
                    var detailed = solveKernelWithDiagnostics(problem, internalBudgetOverrideMs);
                    Files.write(outputPath, SlittingInternalJson.writeResult(detailed.result()));
                    Files.write(outputPath.resolveSibling("diagnostics.json"),
                            SlittingInternalJson.writeDiagnostics(detailed.diagnostics()));
                    protocolOut.println("OK");
                } catch (SlittingValidation.ValidationException rejected) {
                    protocolOut.println("INVALID");
                } catch (Throwable err) {
                    protocolOut.println("ERROR");
                } finally {
                    requestDeadlineNanos.set(0L);
                    protocolOut.flush();
                }
            }
        }
        System.exit(0);
    }

    private static long parseWorkerBudgetMs(String rawBudget) {
        String trimmed = rawBudget == null ? "" : rawBudget.trim();
        return trimmed.endsWith("ms")
                ? Math.max(150L, Long.parseLong(trimmed.substring(0, trimmed.length() - 2)))
                : Math.max(1L, Long.parseLong(trimmed)) * 1000L;
    }

    private static long computeWorkerInternalBudgetMs(long workerBudgetMs) {
        long margin = workerBudgetMs <= 1_000L
                ? Math.min(200L, workerBudgetMs / 5)
                : Math.min(350L, Math.max(150L, workerBudgetMs / 20));
        return Math.max(150L, workerBudgetMs - margin);
    }

    static final class BoundedStderrBuffer extends SlittingWorkerProcessPool.BoundedStderrBuffer {
        BoundedStderrBuffer(int capacity) { super(capacity); }
    }

    static final class WarmWorker extends SlittingWorkerProcessPool.WarmWorker {
        WarmWorker(Process process) { super(process); }
    }

    static SlittingResult solveKernel(SlittingProblem p) { return solveKernelWithDiagnostics(p, -1L).result(); }
    static OrToolsSlittingDiagnostics.DetailedResult solveKernelWithDiagnostics(SlittingProblem p) { return solveKernelWithDiagnostics(p, -1L); }

    static OrToolsSlittingDiagnostics.DetailedResult solveKernelWithDiagnostics(SlittingProblem p, long overrideBudgetMs) {
        long kernelStartedAt = System.currentTimeMillis();
        SlittingValidation.validateProblem(p);
        long internalBudgetMs;
        if (overrideBudgetMs > 0L) {
            internalBudgetMs = Math.max(250L, overrideBudgetMs);
        } else {
            long totalMs = p.timeLimitSeconds() * 1000L;
            boolean warmWorker = Boolean.getBoolean(WARM_WORKER_PROP);
            long startupMarginMs = warmWorker
                    ? Math.min(3_000L, Math.max(1_000L, totalMs / 15))
                    : Math.min(4_500L, Math.max(1_500L, totalMs / 4));
            internalBudgetMs = Math.max(500L, totalMs - startupMarginMs);
        }

        // 当启用单车刀数上限、危险细边禁区、切缝损耗或多宽母卷池时，切换至严格物理约束与多宽联合求解器；
        // 未启用时完整保留原有高性能列生成 + v2 全空间增强内核，并在输出端统一执行换刀 TSP 排序。
        boolean requiresConstrainedSolver = p.maxKnives() != null
                || p.hasForbiddenNarrowEdge()
                || p.effectiveKerfMm() > 0
                || p.hasCandidateRollWidths();
        boolean guardedSoftFloor = p.softMinWidthMm() != null
                && (p.minBladeSpacingMm() != null || SoftFloorSlittingPlanner.needsCountedEnumeration(p));
        if (p.softMinWidthMm() != null && !requiresConstrainedSolver && !guardedSoftFloor) {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(internalBudgetMs);
            SoftFloorSlittingPlanner.Solution plan;
            try (var solver = new OrToolsHsSprSubSolver()) {
                plan = SoftFloorSlittingPlanner.solve(p, solver, end);
            }
            if (plan != null && plan.usesTail()) {
                return OrToolsBatchRegularizationAdapter.assembleSoftFloorResult(p, kernelStartedAt, plan);
            }
            long remaining = Math.max(1, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
            var strict = solveKernelWithDiagnostics(p.withSoftFloor(null, null), remaining);
            return new OrToolsSlittingDiagnostics.DetailedResult(
                    SoftFloorSlittingPlanner.summarize(p, strict.result(), plan == null ? List.of() : plan.bottlenecks()),
                    strict.diagnostics());
        }
        if (requiresConstrainedSolver || guardedSoftFloor) {
            SlittingProblem strict = p.softMinWidthMm() == null ? p : p.withSoftFloor(null, null);
            SlittingResult constrained = ConstrainedSlittingSolver.solve(strict, internalBudgetMs);
            constrained = OrToolsBatchRegularizationAdapter.withFallbackSummary(
                    p, constrained, guardedSoftFloor ? "工艺或刀数约束转入标准约束求解"
                            : "多宽母卷或物理刀架硬约束，已自动回退标准约束求解");
            if (p.softMinWidthMm() != null) constrained = SoftFloorSlittingPlanner.summarize(p, constrained, List.of());
            return new OrToolsSlittingDiagnostics.DetailedResult(
                    constrained, OrToolsSlittingDiagnostics.none("CONSTRAINED", System.currentTimeMillis() - kernelStartedAt));
        }

        boolean fast = "FAST".equals(p.profile());
        boolean evenHalfspaceMode = p.isBatchRegularizationEnabled()
                && SlittingProblem.BATCH_REG_EVEN_HALFSPACE.equals(p.effectiveBatchRegularizationMode());
        String batchRegFallbackReason = null;
        if (fast && p.isBatchRegularizationEnabled()) {
            batchRegFallbackReason = "快捷预览模式已跳过批量规整，专注验证能否搭切与是否需超产；请使用精确解执行最终优化";
        }
        if (fast) {
            OrToolsBatchRegularizationAdapter.AttemptOutcome fastOutcome =
                    OrToolsBatchRegularizationAdapter.trySolveFastPreview(
                            p, internalBudgetMs, kernelStartedAt, batchRegFallbackReason);
            if (fastOutcome.detailed() != null) {
                return fastOutcome.detailed();
            }
            long elapsedAfterFast = System.currentTimeMillis() - kernelStartedAt;
            internalBudgetMs = Math.max(500L, internalBudgetMs - elapsedAfterFast);
        } else if (!evenHalfspaceMode) {
            OrToolsBatchRegularizationAdapter.AttemptOutcome hsOutcome =
                    OrToolsBatchRegularizationAdapter.trySolveHsSpr(p, internalBudgetMs, kernelStartedAt);
            if (hsOutcome.detailed() != null) {
                return hsOutcome.detailed();
            }
            if (p.isBatchRegularizationEnabled()) {
                long elapsedAfterHs = System.currentTimeMillis() - kernelStartedAt;
                long remBudget = Math.max(1_000L, internalBudgetMs - elapsedAfterHs);
                OrToolsBatchRegularizationAdapter.AttemptOutcome regOutcome =
                        OrToolsBatchRegularizationAdapter.trySolve(p, remBudget, kernelStartedAt);
                if (regOutcome.detailed() != null) {
                    return regOutcome.detailed();
                }
                batchRegFallbackReason = regOutcome.fallbackReason() != null
                        ? regOutcome.fallbackReason() : hsOutcome.fallbackReason();
            }
            long elapsedSoFar = System.currentTimeMillis() - kernelStartedAt;
            internalBudgetMs = Math.max(1_000L, internalBudgetMs - elapsedSoFar);
        } else if (evenHalfspaceMode) {
            OrToolsBatchRegularizationAdapter.AttemptOutcome regOutcome =
                    OrToolsBatchRegularizationAdapter.trySolve(p, internalBudgetMs, kernelStartedAt);
            if (regOutcome.detailed() != null) {
                return regOutcome.detailed();
            }
            batchRegFallbackReason = regOutcome.fallbackReason();
            long elapsedSoFar = System.currentTimeMillis() - kernelStartedAt;
            internalBudgetMs = Math.max(1_000L, internalBudgetMs - elapsedSoFar);
        }

        var config = new SolverConfig(p.minWidthMm(), p.maxWidthMm(), p.widthStepMm(), p.motherWidthMm());
        config.setMode(p.minWidthMm() == p.maxWidthMm() ? "fixed" : "variable");

        long stageLimitMs = p.stageTimeLimitMs() != null ? p.stageTimeLimitMs() : 120_000L;
        // 隔离进程内多阶段串行共享总时限：精修模式须先保底不低于 FAST 强度的基线，
        // 再将剩余预算全部投入 A 层 v2 全空间证明 / IR-L1 压组或超大池 Stage4 兜底。
        long effectiveStageMs = fast
                ? Math.max(1_000L, Math.min(stageLimitMs, internalBudgetMs))
                : Math.max(2_000L, Math.min(stageLimitMs, Math.min(internalBudgetMs, Math.max(25_000L, internalBudgetMs * 80 / 100))));
        long effectiveStage4Ms = fast
                ? Math.max(1_000L, Math.min(30_000L, effectiveStageMs / 2))
                : Math.max(1_500L, Math.min(15_000L, effectiveStageMs / 2));
        long effectiveFastBudgetMs = fast
                ? internalBudgetMs
                : Math.min(internalBudgetMs, Math.max(effectiveStageMs, internalBudgetMs * 75 / 100));

        config.setTotalOverCap(p.totalOverCap());
        config.setTimeoutMs(effectiveStageMs);
        config.setNewSolverStage4TimeLimit(effectiveStage4Ms);
        config.setUseNewSolver(true);
        config.setNewSolverTopK(p.topK() != null ? p.topK() : 3);
        config.setMaxIterations(p.maxIterations() != null ? p.maxIterations() : 300);
        config.setNewSolverMaxPatterns(p.maxPatterns() != null ? p.maxPatterns() : 800);
        int requestedDistinct = p.maxDistinctWidths() != null ? p.maxDistinctWidths() : 6;
        // 保持 QUALITY 与 FAST 相同的列生成规格上限，避免擅自放大组合空间导致短时限内 SCIP 收敛劣化。
        config.setNewSolverMaxDistinctWidths(requestedDistinct);
        if (p.useOptimizedAssignment() != null) {
            config.setNewSolverUseOptimizedAssignment(p.useOptimizedAssignment());
        }
        if (p.underPenalty() != null) {
            config.setNewSolverUnderPenalty(p.underPenalty());
        }

        var items = new ArrayList<SolverOrderItem>();
        long lengthUnit = lengthUnitMm(p);
        for (var o : p.orders()) {
            var item = new SolverOrderItem();
            item.setMessageText(o.id());
            item.setWidth(o.widthMm());
            item.setDemand(o.quantity());
            item.setLength(Math.toIntExact(o.lengthMm() / lengthUnit));
            item.setSurfaceTreatment(o.surfaceTreatment());
            item.setGroupKey(item.getLength() + "m+" + o.surfaceTreatment());
            items.add(item);
        }

        // 注：SlittingProblem 中历史兼容字段（lnsEnabled/seqGroupAlpha/seqGroupBeta）保持向后兼容反序列化；
        // 内核已收敛为“列生成基线 + v2 全空间 L1/小池精确/IR-L1 + 确定性订单分配”，不再执行废弃 B 层 LNS/SPR。
        var options = new HashMap<String, String>();
        options.put("cutting.fast.preview", Boolean.toString(fast));
        options.put("cutting.quality", Boolean.toString(!fast));
        options.put("cutting.fast.budgetMs", Long.toString(effectiveFastBudgetMs));
        options.put("cutting.quality.budgetMs", Long.toString(internalBudgetMs));
        var cuttingSolver = new CuttingSolver();
        var raw = new CurrentNewSolverKernelAdapter(cuttingSolver)
                .solve(SolverKernelRequest.from(items, config, SolverExecutionContext.of(options)));
        if (!Set.of(SolverKernelStatus.SUCCEEDED, SolverKernelStatus.FEASIBLE, SolverKernelStatus.OPTIMAL).contains(raw.status()))
            throw new IllegalStateException("内核未返回候选结果：" + raw.status());
        SlittingResult result = convert(p, raw.instructions());
        result = OrToolsBatchRegularizationAdapter.withFallbackSummary(p, result, batchRegFallbackReason);
        OrToolsSlittingDiagnostics diag = OrToolsSlittingDiagnostics.fromKernel(
                cuttingSolver.getLastSolveDiagnostics(), System.currentTimeMillis() - kernelStartedAt);
        return new OrToolsSlittingDiagnostics.DetailedResult(result, diag);
    }
    // 内核按整数长度分组并透传；共用精确尺度，不改变整米请求原有编码，不舍入非整米长度。
    private static long lengthUnitMm(SlittingProblem p) {
        long unit=1000;
        for(var order:p.orders()) {
            long value=order.lengthMm();
            while(value!=0) {long remainder=unit%value;unit=value;value=remainder;}
        }
        return unit;
    }
    static SlittingResult convert(SlittingProblem p,List<CuttingInstruction> instructions) {
        var orders=new LinkedHashMap<String,SlittingProblem.Order>();p.orders().forEach(o->orders.put(o.id(),o));
        record MergedKey(int rollWidth,long length,String surface,List<SlittingResult.Station> stations){}
        record MergedAcc(int rollWidth,int width,long length,String surface,List<SlittingResult.Station> stations,int[] reps,LinkedHashMap<String,Integer> allocations,List<SlittingResult.SequenceBlock> sequenceBlocks,boolean[] blocksValid){}
        var merged=new LinkedHashMap<MergedKey,MergedAcc>();var counts=new HashMap<String,Integer>();
        long mother=0,usable=0,piece=0;long lengthUnit=lengthUnitMm(p);
        for(var i:instructions) {
            var stations=i.getSubRolls().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e->new SlittingResult.Station(e.getKey(),e.getValue())).toList();
            int width=Math.toIntExact(stations.stream().mapToLong(s->Math.multiplyExact((long)s.widthMm(),s.countPerRepetition())).sum());
            int stripsPerRoll=stations.stream().mapToInt(SlittingResult.Station::countPerRepetition).sum();
            long length=Math.multiplyExact((long)i.getLength(),lengthUnit);
            var key=new MergedKey(i.getRollWidth(),length,i.getSurfaceTreatment(),stations);
            var acc=merged.computeIfAbsent(key,k->new MergedAcc(k.rollWidth(),width,k.length(),k.surface(),k.stations(),new int[]{0},new LinkedHashMap<>(),new ArrayList<>(),new boolean[]{true}));
            acc.reps()[0]=Math.addExact(acc.reps()[0],i.getUsageCount());
            for(var a:i.getStationAssignments()) {
                var o=orders.get(a.getMessageText());
                if(o==null || a.getWidth()!=o.widthMm())throw new SlittingValidation.ValidationException("INVALID_RESULT","内核订单身份或工位宽度不匹配");
                acc.allocations().merge(o.id(),1,Math::addExact);counts.merge(o.id(),1,Math::addExact);
            }
            if(acc.blocksValid()[0] && i.getUsageCount()>0 && stripsPerRoll>0
                    && i.getStationAssignments().size()==Math.multiplyExact(i.getUsageCount(),stripsPerRoll)) {
                var assigns=i.getStationAssignments();
                for(int r=0;r<i.getUsageCount();r++) {
                    var perRoll=new TreeMap<String,Integer>();
                    int base=r*stripsPerRoll;
                    for(int k=0;k<stripsPerRoll;k++) {
                        perRoll.merge(assigns.get(base+k).getMessageText(),1,Math::addExact);
                    }
                    var perRollList=perRoll.entrySet().stream()
                            .map(e->new SlittingResult.Allocation(e.getKey(),e.getValue())).toList();
                    var seq=acc.sequenceBlocks();
                    if(!seq.isEmpty() && seq.get(seq.size()-1).perRollAllocations().equals(perRollList)) {
                        var last=seq.remove(seq.size()-1);
                        seq.add(new SlittingResult.SequenceBlock(last.repetitions()+1,perRollList));
                    } else {
                        seq.add(new SlittingResult.SequenceBlock(1,perRollList));
                    }
                }
            } else {
                acc.blocksValid()[0]=false;
            }
            long repeated=Math.multiplyExact(length,i.getUsageCount());
            mother=Math.addExact(mother,Math.multiplyExact((long)p.motherWidthMm(),repeated));
            usable=Math.addExact(usable,Math.multiplyExact((long)p.motherWidthMm()-p.leftTrimMm()-p.rightTrimMm(),repeated));
            piece=Math.addExact(piece,Math.multiplyExact((long)width,repeated));
        }
        var patterns=new ArrayList<SlittingResult.Pattern>(merged.size());
        for(var acc:merged.values()) {
            List<SlittingResult.SequenceBlock> explicitBlocks=acc.blocksValid()[0] && !acc.sequenceBlocks().isEmpty()
                    ? List.copyOf(acc.sequenceBlocks()) : null;
            patterns.add(new SlittingResult.Pattern("PAT-"+(patterns.size()+1),acc.rollWidth(),acc.width(),acc.length(),acc.surface(),acc.reps()[0],acc.stations(),
                    acc.allocations().entrySet().stream().map(e->new SlittingResult.Allocation(e.getKey(),e.getValue())).toList(),
                    null,explicitBlocks));
        }
        var knifeOptimized = KnifeSetupSequenceOptimizer.optimizeForProblem(p, patterns);
        var orderedPatterns = ConstrainedSlittingSolver.renumberPatterns(knifeOptimized.orderedPatterns());
        var fulfillment=p.orders().stream().map(o->{int n=counts.getOrDefault(o.id(),0);return new SlittingResult.Fulfillment(
                o.id(),o.quantity(),n,Math.max(0,o.quantity()-n),Math.max(0,n-o.quantity()));}).toList();
        var seqSummary = SlittingSequenceGroupSupport.computeSummary(p, orderedPatterns, fulfillment);
        var result=new SlittingResult("1","mm","ortools-1d","newsolver-ortools-9.10",orderedPatterns.isEmpty()?"NO_SOLUTION_FOUND":"FEASIBLE",false,
                orderedPatterns,fulfillment,piece,mother,usable,fulfillment.stream().mapToInt(SlittingResult.Fulfillment::overproduced).sum(),
                knifeOptimized.estimatedKnifeChanges(),knifeOptimized.knifeChangesSaved(),null,seqSummary).withKnifeSequenceSummary(knifeOptimized.knifeSequenceSummary());
        SlittingValidation.validateResult(p,result);return result;
    }
}
