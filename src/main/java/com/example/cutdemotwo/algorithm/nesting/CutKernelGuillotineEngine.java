package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolCutLine;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolDefect;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolItemType;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolPlacedPiece;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolRemnant;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolRequest;
import com.example.cutdemotwo.algorithm.nesting.CutKernelMultiBinCodec.ProtocolResponse;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import com.example.cutdemotwo.algorithm.toolpath.CutBoundaryCompletionService;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import com.example.cutdemotwo.contracts.geometry.CutStep;
import com.example.cutdemotwo.contracts.geometry.Defect;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.geometry.RemnantPiece;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 自主可控 C++20 二维直刀求解内核 {@code cutkernel-guillotine} 的 Java 桥接适配层。
 * 负责将 {@link NestingProblem} 及窗帘/刀缝/间距/阶数约束序列化为 0.1 mm 整型协议 JSON，
 * 通过 {@link IsolatedProcessRunner} / {@link CutKernelDaemonPool} 执行原生进程，并将输出映射回物理坐标系与标准工步；
 * 多板联合排料协议编解码委托 {@link CutKernelMultiBinCodec} 处理。
 */
@Service
public class CutKernelGuillotineEngine implements ICutSolverEngine {
    private static final Logger log = LoggerFactory.getLogger(CutKernelGuillotineEngine.class);
    private static final int UNITS_PER_MM = CutKernelMultiBinCodec.UNITS_PER_MM;
    private static final int DIAGNOSTIC_LOG_TAIL_BYTES = 4096;
    private static final int DEFAULT_MAX_CONCURRENT_PROCESSES =
            Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
    private static final Semaphore SHARED_PROCESS_PERMITS = new Semaphore(DEFAULT_MAX_CONCURRENT_PROCESSES, true);
    private static final AtomicInteger ACTIVE_PROCESSES = new AtomicInteger(0);

    record PermitPool(int limit, Semaphore semaphore) {}

    @Value("${cutkernel.guillotine.executable.path:data/solver/cutkernel_guillotine.exe}")
    private String solverPath = "data/solver/cutkernel_guillotine.exe";

    @Value("${cutkernel.guillotine.memory-limit-mb:${cutkernel.memory-limit-mb:512}}")
    private int memoryLimitMb = 512;

    @Value("${cutkernel.guillotine.max-concurrent-processes:${cutkernel.max-concurrent-processes:0}}")
    private int maxConcurrentProcesses = 0;

    @Value("${cutkernel.daemon.enabled:true}")
    private boolean daemonEnabled = true;

    private final AtomicReference<PermitPool> permitPoolRef = new AtomicReference<>();
    private final ToolpathOptimizerService toolpathOptimizerService;
    private final CutBoundaryCompletionService cutBoundaryCompletionService;
    private final CutKernelDaemonPool daemonPool;

    @Autowired
    public CutKernelGuillotineEngine(
            ToolpathOptimizerService toolpathOptimizerService,
            CutBoundaryCompletionService cutBoundaryCompletionService,
            CutKernelDaemonPool daemonPool) {
        this.toolpathOptimizerService = toolpathOptimizerService;
        this.cutBoundaryCompletionService = cutBoundaryCompletionService;
        this.daemonPool = daemonPool != null ? daemonPool : new CutKernelDaemonPool();
    }

    public CutKernelGuillotineEngine(
            ToolpathOptimizerService toolpathOptimizerService,
            CutBoundaryCompletionService cutBoundaryCompletionService) {
        this(toolpathOptimizerService, cutBoundaryCompletionService, new CutKernelDaemonPool());
    }

    public CutKernelGuillotineEngine() {
        this(new ToolpathOptimizerService(), new CutBoundaryCompletionService(), new CutKernelDaemonPool());
    }

    CutKernelDaemonPool daemonPool() {
        return daemonPool;
    }

    @Override
    public void warmUpAsync() {
        if (daemonEnabled && daemonPool != null && isAvailable()) {
            daemonPool.prewarmAsync(
                    CutKernelDaemonPool.KernelKind.GUILLOTINE,
                    solverPath,
                    memoryLimitMb,
                    Math.min(3, effectiveMaxConcurrentProcesses(maxConcurrentProcesses))
            );
        }
    }

    @Override
    public String getEngineType() {
        return "cutkernel-guillotine";
    }

    @Override
    public boolean isAvailable() {
        if (solverPath == null || solverPath.isBlank()) {
            return false;
        }
        Path path = Path.of(solverPath);
        return Files.isRegularFile(path) && Files.isExecutable(path);
    }

    @Override
    public EngineCapabilities capabilities() {
        return new EngineCapabilities(
                getEngineType(),
                "1",
                List.of("RECTANGLE"),
                List.of("GUILLOTINE"),
                List.of("MAXIMIZE_PIECE_AREA"),
                1.0 / UNITS_PER_MM,
                isAvailable()
        );
    }

    @Override
    public EngineResult solve(NestingProblem req) {
        ComputationCancellation.check();
        if (!isAvailable()) {
            return failedResult("UNAVAILABLE", "自主直刀内核可执行文件缺失或不可执行");
        }
        CoordinateFrame frame = CoordinateFrame.of(req);
        if (frame.width() <= 0 || frame.height() <= 0 || frame.activeLength() <= 0) {
            return failedResult("FAILED", "母卷幅宽或卷头修齐后有效长度无效");
        }
        List<NestingProblem.Part> itemTypes = req.parts().stream()
                .filter(p -> p != null && p.quantity() > 0)
                .toList();
        long totalQty = itemTypes.stream().mapToLong(NestingProblem.Part::quantity).sum();
        try {
            String rawOutput = executeNativeJson(
                    (threads, budgetMs) -> buildProtocolJson(req, itemTypes, threads, budgetMs),
                    req.timeLimitSeconds(),
                    nativeTimeLimitMs(req.timeLimitSeconds(), totalQty),
                    IncumbentStreamContext.hasListener());
            return parseResponse(rawOutput, req, itemTypes);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (NativeExecException execErr) {
            return failedResult("FAILED", execErr.getMessage());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("cutkernel-guillotine execution error", e);
            return failedResult("FAILED", "自主直刀内核执行异常: " + e.getMessage());
        }
    }

    /** 原生多板/多卷联合直刀求解入口（优先复用 --daemon 常驻进程池，失败安全回退 -i/-o）。 */
    public Optional<MultiBinResult> solveMultiBin(MultiBinProblem problem) {
        ComputationCancellation.check();
        if (!isAvailable() || problem == null || problem.process() == null) {
            return Optional.empty();
        }
        String mode = problem.process().mode();
        if (mode != null && !mode.isBlank() && !"GUILLOTINE".equalsIgnoreCase(mode)) {
            return Optional.empty();
        }
        List<MultiBinProblem.BinInput> bins = CutKernelMultiBinCodec.filterValidBins(problem);
        List<NestingProblem.Part> itemTypes = CutKernelMultiBinCodec.filterValidParts(problem);
        if (bins.isEmpty() || itemTypes.isEmpty()) {
            return Optional.empty();
        }

        int timeLimitSec = Math.max(1, problem.timeLimitSeconds() > 0 ? problem.timeLimitSeconds() : 3);
        long totalQty = itemTypes.stream().mapToLong(NestingProblem.Part::quantity).sum();
        try {
            String rawOutput = executeNativeJson(
                    (threads, budgetMs) -> buildMultiBinProtocolJson(problem, bins, itemTypes, threads),
                    timeLimitSec,
                    nativeTimeLimitMs(timeLimitSec, totalQty),
                    false);
            return Optional.of(parseMultiBinResponse(rawOutput, problem, bins, itemTypes));
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (NativeExecException execErr) {
            return Optional.of(MultiBinResult.failure("FAILED", execErr.getMessage(), getEngineType(), 0L));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("cutkernel-guillotine multi-bin execution error", e);
            return Optional.of(MultiBinResult.failure("FAILED", "自主直刀多板内核执行异常: " + e.getMessage(), getEngineType(), 0L));
        }
    }

    @FunctionalInterface
    interface ProtocolJsonBuilder {
        String build(int threads, long nativeBudgetMs) throws IOException;
    }

    private String executeNativeJson(
            ProtocolJsonBuilder jsonBuilder,
            int timeLimitSeconds,
            long initialNativeBudgetMs,
            boolean streamIncumbents
    ) throws IOException, NativeExecException {
        return executeNativeJson(
                CutKernelDaemonPool.KernelKind.GUILLOTINE,
                solverPath,
                memoryLimitMb,
                maxConcurrentProcesses,
                daemonEnabled,
                daemonPool,
                permitPoolRef,
                "cutkernel-guillotine",
                "ck_guillotine_",
                "自主直刀内核",
                jsonBuilder,
                timeLimitSeconds,
                initialNativeBudgetMs,
                streamIncumbents);
    }

    static String executeNativeJson(
            CutKernelDaemonPool.KernelKind kind,
            String solverPath,
            int memoryLimitMb,
            int maxConcurrentProcesses,
            boolean daemonEnabled,
            CutKernelDaemonPool daemonPool,
            AtomicReference<PermitPool> permitPoolRef,
            String logLabel,
            String tempPrefix,
            String chineseLabel,
            ProtocolJsonBuilder jsonBuilder,
            int timeLimitSeconds,
            long initialNativeBudgetMs,
            boolean streamIncumbents
    ) throws IOException, NativeExecException {
        long acquireWaitMs = Math.max(2000L, Math.min(30_000L, timeLimitSeconds * 2000L));
        int poolLimit = effectiveMaxConcurrentProcesses(maxConcurrentProcesses);

        if (daemonEnabled && daemonPool != null) {
            try {
                return daemonPool.execute(
                        new CutKernelDaemonPool.DaemonRequest(
                                kind, solverPath, memoryLimitMb, poolLimit, acquireWaitMs,
                                "", initialNativeBudgetMs, streamIncumbents),
                        remainingMs -> {
                            try {
                                int threads = resolveThreads(Math.max(1, activeProcessCount()));
                                return jsonBuilder.build(threads, remainingMs);
                            } catch (IOException e) {
                                throw new java.io.UncheckedIOException(e);
                            }
                        },
                        streamIncumbents ? IncumbentStreamContext.current() : null);
            } catch (java.io.UncheckedIOException ioWrap) {
                throw ioWrap.getCause();
            } catch (CutKernelDaemonPool.DaemonFallbackException fallback) {
                log.warn("{} 常驻进程池回退至 -i/-o 一次性运行路径：{}", logLabel, fallback.getMessage());
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                log.error("{} daemon execution error", logLabel, e);
                throw new NativeExecException(chineseLabel + "执行异常: " + e.getMessage());
            }
        }

        Semaphore semaphore = resolvePermitSemaphore(maxConcurrentProcesses, permitPoolRef);
        if (!acquirePermit(semaphore, acquireWaitMs)) {
            throw new NativeExecException(chineseLabel + "并发队列繁忙，等待超时；请稍后重试");
        }

        int activeCount = ACTIVE_PROCESSES.incrementAndGet();
        Path tmpDir = null;
        Path solverLog = null;
        try {
            tmpDir = Files.createTempDirectory(tempPrefix).toAbsolutePath();
            solverLog = tmpDir.resolve("solver.log");
            Path inputFile = tmpDir.resolve("input.json");
            Path outputFile = tmpDir.resolve("output.json");
            int threads = resolveThreads(activeCount);
            Files.writeString(inputFile, jsonBuilder.build(threads, initialNativeBudgetMs), StandardCharsets.UTF_8);

            ProcessBuilder pb = new ProcessBuilder(buildNativeCommand(
                    solverPath, inputFile, outputFile, memoryLimitMb, System.getProperty("os.name", "")));
            pb.directory(tmpDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(solverLog.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(
                    pb, (timeLimitSeconds + 5L) * 1000L, IsolatedProcessRunner.DEFAULT_POLL_MILLIS, true);
            if (run.timedOut()) {
                logDiagnosticTail(logLabel + " timed out", solverLog, -1);
                throw new NativeExecException(chineseLabel + "求解超过时限，已终止；库存未变更");
            }
            int exitCode = run.exitCode();
            log.info("{} finished with code {}", logLabel, exitCode);
            if (exitCode != 0 || !Files.isRegularFile(outputFile) || Files.size(outputFile) == 0L) {
                logDiagnosticTail(logLabel + " failure", solverLog, exitCode);
                throw new NativeExecException(exitCode == -1073741515
                        ? chineseLabel + "缺少运行库（0xC0000135），请检查服务器 C++ 运行环境；库存未变更"
                        : chineseLabel + "退出码 " + exitCode + "，未生成有效输出；请检查输入与运行环境");
            }
            return Files.readString(outputFile, StandardCharsets.UTF_8);
        } catch (CancellationException | NativeExecException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            String tail = IsolatedProcessRunner.readLogTail(solverLog, IsolatedProcessRunner.DIAGNOSTIC_LOG_TAIL_BYTES);
            if (!tail.isEmpty()) {
                log.error("{} error, solver.log 尾部 4KB：\n{}", logLabel, tail, e);
            } else {
                log.error("{} execution error", logLabel, e);
            }
            throw new NativeExecException(chineseLabel + "执行异常: " + e.getMessage());
        } finally {
            ACTIVE_PROCESSES.decrementAndGet();
            semaphore.release();
            IsolatedProcessRunner.deleteTempDirectory(tmpDir);
        }
    }

    private static EngineResult failedResult(String failureStatus, String message) {
        EngineResult err = new EngineResult();
        err.setSuccess(false);
        err.setFailureStatus(failureStatus);
        err.setMessage(message);
        return err;
    }

    static final class NativeExecException extends Exception {
        NativeExecException(String message) { super(message); }
    }

    static long nativeTimeLimitMs(int requestedSeconds) {
        if (requestedSeconds <= 1) {
            return 650L;
        }
        double margin = Math.min(1.0, Math.max(0.55, requestedSeconds * 0.15));
        double budget = Math.max(0.50, requestedSeconds - margin);
        return Math.max(500L, Math.round(budget * 1000.0));
    }

    /** 规模感知原生时间预算：当总需求件数达到数千至万件时，额外为后处理（JSON/刀路/校验）预留缓冲。 */
    static long nativeTimeLimitMs(int requestedSeconds, long totalQuantity) {
        long base = nativeTimeLimitMs(requestedSeconds);
        if (totalQuantity < 2000L) {
            return base;
        }
        long extraPostMs = Math.min(500L, (totalQuantity - 1000L) / 20L);
        return Math.max(400L, base - extraPostMs);
    }

    static int clampMemoryLimitMb(int configuredMb) {
        return Math.min(4096, Math.max(128, configuredMb));
    }

    static int effectiveMaxConcurrentProcesses(int configuredMax) {
        return configuredMax > 0 ? Math.min(16, configuredMax) : DEFAULT_MAX_CONCURRENT_PROCESSES;
    }

    static int activeProcessCount() {
        return ACTIVE_PROCESSES.get();
    }

    static int incrementActiveProcesses() {
        return ACTIVE_PROCESSES.incrementAndGet();
    }

    static void decrementActiveProcesses() {
        ACTIVE_PROCESSES.decrementAndGet();
    }

    static int resolveThreads(int activeTasks) {
        return resolveThreads(activeTasks, Runtime.getRuntime().availableProcessors());
    }

    static int resolveThreads(int activeTasks, int availableProcessors) {
        int cpus = Math.max(1, availableProcessors);
        int active = Math.max(1, activeTasks);
        int budget = Math.max(4, Math.min(12, (cpus * 3) / 4));
        int cap = (active == 1) ? Math.min(6, cpus) : 4;
        return Math.max(1, Math.min(cap, Math.min(cpus, budget / active)));
    }

    static Semaphore resolvePermitSemaphore(int configuredMax, AtomicReference<PermitPool> poolRef) {
        if (configuredMax <= 0) {
            return SHARED_PROCESS_PERMITS;
        }
        int limit = effectiveMaxConcurrentProcesses(configuredMax);
        PermitPool current = poolRef.get();
        if (current != null && current.limit() == limit) {
            return current.semaphore();
        }
        PermitPool created = new PermitPool(limit, new Semaphore(limit, true));
        if (poolRef.compareAndSet(current, created)) {
            return created.semaphore();
        }
        PermitPool updated = poolRef.get();
        return updated != null && updated.limit() == limit ? updated.semaphore() : created.semaphore();
    }

    static boolean acquirePermit(Semaphore semaphore, long waitMs) {
        ComputationCancellation.check();
        try {
            return semaphore.tryAcquire(Math.max(100L, waitMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("计算收到停止请求");
        }
    }

    static List<String> buildNativeCommand(
            String executablePath, Path inputFile, Path outputFile, int memoryLimitMb, String osName) {
        String exeAbs = Path.of(executablePath).toAbsolutePath().toString();
        String inAbs = inputFile.toAbsolutePath().toString();
        String outAbs = outputFile.toAbsolutePath().toString();
        boolean isLinux = osName != null && osName.toLowerCase(Locale.ROOT).contains("linux");
        if (isLinux) {
            long limitKb = clampMemoryLimitMb(memoryLimitMb) * 1024L;
            return List.of(
                    "/bin/sh", "-c",
                    "ulimit -v \"$1\" && exec \"$2\" --input \"$3\" --output \"$4\"",
                    "cutkernel", Long.toString(limitKb), exeAbs, inAbs, outAbs);
        }
        return List.of(exeAbs, "--input", inAbs, "--output", outAbs);
    }

    static String buildProtocolJson(NestingProblem req, List<NestingProblem.Part> itemTypes) {
        return buildProtocolJson(req, itemTypes, resolveThreads(Math.max(1, ACTIVE_PROCESSES.get())));
    }

    static String buildProtocolJson(NestingProblem req, List<NestingProblem.Part> itemTypes, Integer threads) {
        return buildProtocolJson(req, itemTypes, threads, nativeTimeLimitMs(req.timeLimitSeconds()));
    }

    static String buildProtocolJson(
            NestingProblem req,
            List<NestingProblem.Part> itemTypes,
            Integer threads,
            long nativeBudgetMs
    ) {
        CoordinateFrame frame = CoordinateFrame.of(req);
        double activeL = frame.activeLength();
        long rollWUnits = CutKernelMultiBinCodec.nativeUnits(frame.width());
        long rollHUnits = CutKernelMultiBinCodec.nativeUnits(activeL);
        boolean horizontalFirst = !"vertical".equalsIgnoreCase(req.process().firstStageOrientation());
        ConstraintPipeline pipeline = IndustryConstraintPackRegistry.forProblem(req);
        NestingProblem.FabricRule fabricRule = req.material().fabricRule();
        ConstraintPack pack = req.constraintPack();

        List<ProtocolDefect> defectBoxes = CutKernelMultiBinCodec.buildLocalDefectBoxes(
                EngineGeometry.defects(req), frame, frame.width(), activeL, rollWUnits, rollHUnits);

        List<ProtocolItemType> itemSpecs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            itemSpecs.add(CutKernelMultiBinCodec.buildSingleItemSpec(
                    req, frame, pipeline, fabricRule, pack, rollWUnits, type, itemTypes.get(type)));
        }

        long rawTrimLeft = pack != null ? CutKernelMultiBinCodec.toUnitsRounded(Math.max(0.0, pack.trimLeftMm())) : 0L;
        long rawTrimRight = pack != null ? CutKernelMultiBinCodec.toUnitsRounded(Math.max(0.0, pack.trimRightMm())) : 0L;
        long rawTrimTop = pack != null ? CutKernelMultiBinCodec.toUnitsRounded(Math.max(0.0, pack.trimTopMm())) : 0L;
        long rawTrimBottom = pack != null ? CutKernelMultiBinCodec.toUnitsRounded(Math.max(0.0, pack.trimBottomMm())) : 0L;
        ProtocolRequest payload = new ProtocolRequest(
                "1", Math.max(150L, nativeBudgetMs), threads,
                IncumbentStreamContext.hasListener(),
                pack != null ? Math.max(0L, pack.stagnationMs()) : 0L,
                rollWUnits, rollHUnits, horizontalFirst, req.material().continuesAfterRegion(),
                frame.isRightOrigin(), frame.isMirrorY(),
                CutKernelMultiBinCodec.nativeUnits(frame.trimStart()),
                CutKernelMultiBinCodec.nativeUnits(frame.height()),
                frame.isRightOrigin() ? rawTrimRight : rawTrimLeft,
                frame.isRightOrigin() ? rawTrimLeft : rawTrimRight,
                frame.isMirrorY() ? rawTrimBottom : rawTrimTop,
                frame.isMirrorY() ? rawTrimTop : rawTrimBottom,
                CutKernelMultiBinCodec.nativeUnits(Math.max(0.0, req.process().kerf())),
                CutKernelMultiBinCodec.nativeUnits(Math.max(0.0, req.process().pieceGap())),
                pack != null ? Math.max(0.0, pack.commonEdgeBonus()) : 0.0,
                req.process().maxStages(),
                CutKernelMultiBinCodec.nativeUnits(Math.max(0.0, req.process().minReusableWidth())),
                CutKernelMultiBinCodec.nativeUnits(Math.max(0.0, req.process().minReusableHeight())),
                defectBoxes, itemSpecs);
        return CutKernelMultiBinCodec.JSON.writeValueAsString(payload);
    }

    static String buildMultiBinProtocolJson(
            MultiBinProblem problem, List<MultiBinProblem.BinInput> bins,
            List<NestingProblem.Part> itemTypes, Integer threads) {
        return CutKernelMultiBinCodec.buildProtocolJson(problem, bins, itemTypes, threads);
    }

    EngineResult parseResponse(String rawJson, NestingProblem req, List<NestingProblem.Part> itemTypes) throws IOException {
        ProtocolResponse resp = CutKernelMultiBinCodec.JSON.readValue(rawJson, ProtocolResponse.class);
        if (resp == null) {
            throw new IOException("自主直刀内核返回空响应");
        }
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            return failedResult("FAILED",
                    resp.message() != null && !resp.message().isBlank() ? resp.message() : "未知内核返回状态: " + status);
        }
        if ("NO_SOLUTION".equals(status) && resp.message() != null && resp.message().startsWith("Protocol error")) {
            return failedResult("FAILED", resp.message());
        }

        EngineResult res = new EngineResult();
        res.setSuccess(true);
        res.setMessage(resp.message());
        if (resp.pieces() == null || resp.pieces().isEmpty()) {
            res.setSuggestedFeedLength(0.0);
            return res;
        }

        int[] nextPieceId = new int[itemTypes.size()];
        for (int type = 1; type < itemTypes.size(); type++) {
            nextPieceId[type] = nextPieceId[type - 1] + itemTypes.get(type - 1).quantity();
        }

        CoordinateFrame frame = CoordinateFrame.of(req);
        List<Defect> allDefects = EngineGeometry.defects(req);
        double trim = frame.trimStart();
        double kerf = Math.max(0.0, req.process().kerf());
        double pieceGap = Math.max(0.0, req.process().pieceGap());
        int stageOffset = trim > 0 ? 1 : 0;
        long[] edgeUnitsByType = CutKernelMultiBinCodec.edgeUnitsArray(req.constraintPack(), itemTypes);
        boolean hasEdgeBanding = CutKernelMultiBinCodec.hasPositive(edgeUnitsByType);

        List<PlacedPiece> grossPieces = new ArrayList<>(resp.pieces().size());
        List<PlacedPiece> netPieces = hasEdgeBanding ? new ArrayList<>(resp.pieces().size()) : grossPieces;
        for (ProtocolPlacedPiece p : resp.pieces()) {
            if (p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                throw new IOException("自主直刀内核返回了未知裁片类型 " + p.typeId());
            }
            NestingProblem.Part part = itemTypes.get(p.typeId());
            int pieceId = nextPieceId[p.typeId()]++;
            double lx = p.x() / (double) UNITS_PER_MM, ly = p.y() / (double) UNITS_PER_MM;
            double lw = p.w() / (double) UNITS_PER_MM, lh = p.h() / (double) UNITS_PER_MM;
            PlacedPiece gross = new PlacedPiece(pieceId, part.name(),
                    frame.toPhysicalX(lx, lw), frame.toPhysicalY(ly, lh), lw, lh, p.rotated(), part.id());
            grossPieces.add(gross);
            if (hasEdgeBanding) {
                long eu = edgeUnitsByType[p.typeId()];
                if (eu > 0L) {
                    double edgeMm = eu / (double) UNITS_PER_MM;
                    double netW = p.rotated() ? part.shape().height() : part.shape().width();
                    double netL = p.rotated() ? part.shape().width() : part.shape().height();
                    double netX = CutKernelMultiBinCodec.clampCoord(
                            frame.toPhysicalX(lx + edgeMm, netW), 0.0, Math.max(0.0, frame.width() - netW));
                    double netY = CutKernelMultiBinCodec.clampCoord(
                            frame.toPhysicalY(ly + edgeMm, netL), 0.0, Math.max(0.0, frame.height() - netL));
                    netPieces.add(new PlacedPiece(pieceId, part.name(), netX, netY, netW, netL, p.rotated(), part.id()));
                } else {
                    netPieces.add(gross);
                }
            }
        }

        List<CutStep> rawCuts = new ArrayList<>();
        int stepIdx = 1;
        if (trim > 0) {
            CutStep trimCut = GuillotinePostProcessor.createTrimCut(frame, stepIdx++, kerf);
            trimCut.setStage(1);
            rawCuts.add(trimCut);
        }
        if (resp.cuts() != null) {
            for (ProtocolCutLine c : resp.cuts()) {
                double pos = c.pos() / (double) UNITS_PER_MM;
                double start = c.start() / (double) UNITS_PER_MM;
                double end = c.end() / (double) UNITS_PER_MM;
                int stage = Math.max(1, c.stage());
                CutStep step;
                if (c.horizontal()) {
                    double[] span = frame.toPhysicalXSpan(start, end);
                    step = new CutStep(stepIdx++, "横切", frame.toPhysicalHorizontalCutY(pos),
                            span[0], span[1], String.format("第 %d 阶段横切", stage));
                } else {
                    double[] span = frame.toPhysicalYSpan(start, end);
                    step = new CutStep(stepIdx++, "纵切", frame.toPhysicalVerticalCutX(pos),
                            span[0], span[1], String.format("第 %d 阶段纵切", stage));
                }
                step.setStage(stage + stageOffset);
                rawCuts.add(step);
            }
        }

        List<RemnantPiece> remnants = new ArrayList<>();
        int remIndex = 1;
        String remPrefix = frame.isSheet() ? "REM-SUB" : "REM-CK";
        if (trim > 0) {
            remnants.add(GuillotinePostProcessor.createTrimRemnant(frame, remIndex++));
        }
        if (resp.remnants() != null) {
            for (ProtocolRemnant r : resp.remnants()) {
                double lx = r.x() / (double) UNITS_PER_MM, ly = r.y() / (double) UNITS_PER_MM;
                double lw = r.w() / (double) UNITS_PER_MM, lh = r.h() / (double) UNITS_PER_MM;
                if (lw <= EngineGeometry.COORDINATE_EPS_MM || lh <= EngineGeometry.COORDINATE_EPS_MM) continue;
                double physX = frame.toPhysicalX(lx, lw), physY = frame.toPhysicalY(ly, lh);
                if (!CutKernelMultiBinCodec.isRemnantCollisionFree(
                        physX, physY, lw, lh, frame.width(), frame.height(),
                        grossPieces, remnants, rawCuts, kerf, pieceGap)) {
                    continue;
                }
                RemnantPiece remnant = GuillotinePostProcessor.tryCreateRemnant(
                        req, frame, remPrefix, remIndex, ly, physX, physY, lw, lh, allDefects);
                if (remnant != null) {
                    remIndex++;
                    remnants.add(remnant);
                }
            }
        }

        Integer allowedMaxStage = req.process().maxStages() == null ? null : req.process().maxStages() + stageOffset;
        res.setPieces(netPieces);
        res.setRemnants(remnants);
        res.setCuts(GuillotinePostProcessor.completeAndOptimizeCuts(
                cutBoundaryCompletionService, toolpathOptimizerService, grossPieces, remnants, rawCuts,
                frame, true, kerf, allowedMaxStage));
        res.setSuggestedFeedLength(GuillotinePostProcessor.suggestedFeedLength(netPieces));
        return res;
    }

    MultiBinResult parseMultiBinResponse(
            String rawJson, MultiBinProblem problem,
            List<MultiBinProblem.BinInput> bins, List<NestingProblem.Part> itemTypes) throws IOException {
        return CutKernelMultiBinCodec.parseResponse(rawJson, problem, bins, itemTypes, getEngineType());
    }

    static boolean isGrainLocked(ConstraintPack pack, NestingProblem.Part part) {
        return CutKernelMultiBinCodec.isGrainLocked(pack, part);
    }

    static double resolveEdgeBandingMm(ConstraintPack pack, NestingProblem.Part part) {
        return CutKernelMultiBinCodec.resolveEdgeBandingMm(pack, part);
    }

    private static void logDiagnosticTail(String summary, Path solverLog, int exitCode) {
        IsolatedProcessRunner.logDiagnosticTail(log, summary, solverLog, exitCode);
    }
}
