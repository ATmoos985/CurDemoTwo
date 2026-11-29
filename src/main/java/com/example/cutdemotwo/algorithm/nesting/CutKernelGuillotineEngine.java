package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.CurtainConstraintPack;
import com.example.cutdemotwo.algorithm.nesting.constraints.GrainGroupRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.PatternRepeatRule;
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
import com.example.cutdemotwo.contracts.nesting.NestingResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 自主可控 C++20 二维直刀求解内核 {@code cutkernel-guillotine} 的 Java 桥接适配层。
 * 负责将 {@link NestingProblem} 及窗帘/刀缝/间距/阶数约束序列化为 0.1 mm 整型协议 JSON，
 * 通过 {@link IsolatedProcessRunner} 执行原生进程，并将输出映射回物理坐标系与标准工步。
 */
@Service
public class CutKernelGuillotineEngine implements ICutSolverEngine {
    private static final Logger log = LoggerFactory.getLogger(CutKernelGuillotineEngine.class);
    private static final int UNITS_PER_MM = 10;
    private static final int DIAGNOSTIC_LOG_TAIL_BYTES = 4096;
    private static final int DEFAULT_MAX_CONCURRENT_PROCESSES =
            Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
    private static final Semaphore SHARED_PROCESS_PERMITS = new Semaphore(DEFAULT_MAX_CONCURRENT_PROCESSES, true);
    private static final AtomicInteger ACTIVE_PROCESSES = new AtomicInteger(0);
    private static final ObjectMapper JSON = JsonMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();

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
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("UNAVAILABLE");
            err.setMessage("自主直刀内核可执行文件缺失或不可执行");
            return err;
        }

        CoordinateFrame frame = CoordinateFrame.of(req);
        double activeL = frame.activeLength();
        if (frame.width() <= 0 || frame.height() <= 0 || activeL <= 0) {
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("FAILED");
            err.setMessage("母卷幅宽或卷头修齐后有效长度无效");
            return err;
        }

        List<NestingProblem.Part> itemTypes = req.parts().stream()
                .filter(p -> p != null && p.quantity() > 0)
                .toList();

        try {
            int threads = resolveThreads(Math.max(1, ACTIVE_PROCESSES.get() + 1));
            String inputJson = buildProtocolJson(req, itemTypes, threads);
            String rawOutput = executeNativeJson(inputJson, req.timeLimitSeconds(), IncumbentStreamContext.hasListener());
            return parseResponse(rawOutput, req, itemTypes);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (NativeExecException execErr) {
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("FAILED");
            err.setMessage(execErr.getMessage());
            return err;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("cutkernel-guillotine execution error", e);
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("FAILED");
            err.setMessage("自主直刀内核执行异常: " + e.getMessage());
            return err;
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
        List<MultiBinProblem.BinInput> bins = problem.bins().stream()
                .filter(b -> b != null && b.width() > 0 && b.height() > 0 && b.maxCopies() != 0)
                .toList();
        List<NestingProblem.Part> itemTypes = problem.parts().stream()
                .filter(p -> p != null && p.quantity() > 0 && p.shape() != null
                        && "RECTANGLE".equals(p.shape().type()) && !p.shape().hasHoles()
                        && p.shape().width() > 0 && p.shape().height() > 0)
                .toList();
        if (bins.isEmpty() || itemTypes.isEmpty()) {
            return Optional.empty();
        }

        int timeLimitSec = Math.max(1, problem.timeLimitSeconds() > 0 ? problem.timeLimitSeconds() : 3);
        try {
            int threads = resolveThreads(Math.max(1, ACTIVE_PROCESSES.get() + 1));
            String inputJson = buildMultiBinProtocolJson(problem, bins, itemTypes, threads);
            String rawOutput = executeNativeJson(inputJson, timeLimitSec, false);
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

    private String executeNativeJson(String inputJson, int timeLimitSeconds, boolean streamIncumbents)
            throws IOException, NativeExecException {
        long acquireWaitMs = Math.max(2000L, Math.min(30_000L, timeLimitSeconds * 2000L));
        int poolLimit = effectiveMaxConcurrentProcesses(maxConcurrentProcesses);

        if (daemonEnabled && daemonPool != null) {
            ACTIVE_PROCESSES.incrementAndGet();
            try {
                long timeLimitMs = nativeTimeLimitMs(timeLimitSeconds);
                return daemonPool.execute(
                        new CutKernelDaemonPool.DaemonRequest(
                                CutKernelDaemonPool.KernelKind.GUILLOTINE,
                                solverPath,
                                memoryLimitMb,
                                poolLimit,
                                acquireWaitMs,
                                inputJson,
                                timeLimitMs,
                                streamIncumbents
                        ),
                        streamIncumbents ? IncumbentStreamContext.current() : null
                );
            } catch (CutKernelDaemonPool.DaemonFallbackException fallback) {
                log.warn("cutkernel-guillotine 常驻进程池回退至 -i/-o 一次性运行路径：{}", fallback.getMessage());
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                log.error("cutkernel-guillotine daemon execution error", e);
                throw new NativeExecException("自主直刀内核执行异常: " + e.getMessage());
            } finally {
                ACTIVE_PROCESSES.decrementAndGet();
            }
        }

        Semaphore semaphore = resolvePermitSemaphore(maxConcurrentProcesses, permitPoolRef);
        if (!acquirePermit(semaphore, acquireWaitMs)) {
            throw new NativeExecException("自主直刀内核并发队列繁忙，等待超时；请稍后重试");
        }

        ACTIVE_PROCESSES.incrementAndGet();
        Path tmpDir = null;
        Path solverLog = null;
        try {
            tmpDir = Files.createTempDirectory("ck_guillotine_");
            solverLog = tmpDir.resolve("solver.log");
            Path inputFile = tmpDir.resolve("input.json");
            Path outputFile = tmpDir.resolve("output.json");
            Files.writeString(inputFile, inputJson, StandardCharsets.UTF_8);

            ProcessBuilder pb = new ProcessBuilder(buildNativeCommand(
                    solverPath, inputFile, outputFile, memoryLimitMb, System.getProperty("os.name", "")));
            pb.redirectErrorStream(true);
            pb.redirectOutput(solverLog.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(
                    pb, (timeLimitSeconds + 5L) * 1000L, IsolatedProcessRunner.DEFAULT_POLL_MILLIS, true);
            if (run.timedOut()) {
                logDiagnosticTail("cutkernel-guillotine timed out", solverLog, -1);
                throw new NativeExecException("自主直刀内核求解超过时限，已终止；库存未变更");
            }
            int exitCode = run.exitCode();
            log.info("cutkernel-guillotine finished with code {}", exitCode);
            if (exitCode != 0 || !Files.isRegularFile(outputFile) || Files.size(outputFile) == 0L) {
                logDiagnosticTail("cutkernel-guillotine failure", solverLog, exitCode);
                throw new NativeExecException(exitCode == -1073741515
                        ? "自主直刀内核缺少运行库（0xC0000135），请检查服务器 C++ 运行环境；库存未变更"
                        : "自主直刀内核退出码 " + exitCode + "，未生成有效输出；请检查输入与运行环境");
            }
            return Files.readString(outputFile, StandardCharsets.UTF_8);
        } catch (CancellationException | NativeExecException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            String tail = PackingSolverService.readLogTail(solverLog, DIAGNOSTIC_LOG_TAIL_BYTES);
            if (!tail.isEmpty()) {
                log.error("cutkernel-guillotine error, solver.log 尾部 4KB：\n{}", tail, e);
            } else {
                log.error("cutkernel-guillotine execution error", e);
            }
            throw new NativeExecException("自主直刀内核执行异常: " + e.getMessage());
        } finally {
            ACTIVE_PROCESSES.decrementAndGet();
            semaphore.release();
            IsolatedProcessRunner.deleteTempDirectory(tmpDir);
        }
    }

    private static final class NativeExecException extends Exception {
        NativeExecException(String message) { super(message); }
    }

    static long nativeTimeLimitMs(int requestedSeconds) {
        double margin = Math.min(0.45, Math.max(0.18, requestedSeconds * 0.08));
        double budget = Math.max(0.35, requestedSeconds - margin);
        return Math.max(350L, Math.round(budget * 1000.0));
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
            String executablePath,
            Path inputFile,
            Path outputFile,
            int memoryLimitMb,
            String osName) {
        String exeAbs = Path.of(executablePath).toAbsolutePath().toString();
        String inAbs = inputFile.toAbsolutePath().toString();
        String outAbs = outputFile.toAbsolutePath().toString();
        boolean isLinux = osName != null && osName.toLowerCase(Locale.ROOT).contains("linux");
        if (isLinux) {
            long limitKb = clampMemoryLimitMb(memoryLimitMb) * 1024L;
            return List.of(
                    "/bin/sh",
                    "-c",
                    "ulimit -v \"$1\" && exec \"$2\" --input \"$3\" --output \"$4\"",
                    "cutkernel",
                    Long.toString(limitKb),
                    exeAbs,
                    inAbs,
                    outAbs
            );
        }
        return List.of(exeAbs, "--input", inAbs, "--output", outAbs);
    }

    static String buildProtocolJson(NestingProblem req, List<NestingProblem.Part> itemTypes) {
        return buildProtocolJson(req, itemTypes, resolveThreads(Math.max(1, ACTIVE_PROCESSES.get())));
    }

    static String buildProtocolJson(NestingProblem req, List<NestingProblem.Part> itemTypes, Integer threads) {
        CoordinateFrame frame = CoordinateFrame.of(req);
        double activeL = frame.activeLength();
        long rollWUnits = nativeUnits(frame.width());
        long rollHUnits = nativeUnits(activeL);
        boolean horizontalFirst = !"vertical".equalsIgnoreCase(req.process().firstStageOrientation());
        ConstraintPipeline pipeline = CurtainConstraintPack.forProblem(req);
        NestingProblem.FabricRule fabricRule = req.material().fabricRule();
        ConstraintPack pack = req.constraintPack();

        List<ProtocolDefect> defectBoxes = buildLocalDefectBoxes(
                EngineGeometry.defects(req), frame, frame.width(), activeL, rollWUnits, rollHUnits);

        List<ProtocolItemType> itemSpecs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            NestingProblem.Part part = itemTypes.get(type);
            boolean allowRotation = resolveAllowRotation(pack, pipeline, part);
            long minX = 0L;
            long maxX = rollWUnits;
            if (!pipeline.isNoop()) {
                double[] physBounds = pipeline.clipXBounds(req, part, 0.0, frame.width());
                double localMinX = frame.isRightOrigin() ? (frame.width() - physBounds[1]) : physBounds[0];
                double localMaxX = frame.isRightOrigin() ? (frame.width() - physBounds[0]) : physBounds[1];
                // 可行区间向内保守取整，避免舍入越过左右布边禁区
                minX = Math.max(0L, (long) Math.ceil(localMinX * UNITS_PER_MM - 1e-6));
                maxX = Math.min(rollWUnits, (long) Math.floor(localMaxX * UNITS_PER_MM + 1e-6));
            }

            boolean useExplicitHardDefects = !pipeline.isNoop();
            List<Integer> hardDefectIds = useExplicitHardDefects
                    ? pipeline.hardExclusionsFor(req, part).stream().map(NestingProblem.Exclusion::id).toList()
                    : List.of();

            boolean patternMatchX = !pipeline.isNoop() && PatternRepeatRule.requiresPatternMatchX(req, part);
            boolean patternMatchY = !pipeline.isNoop() && PatternRepeatRule.requiresPatternMatchY(req, part);
            long patternPeriodX = (patternMatchX && fabricRule != null && fabricRule.repeatXMm() != null)
                    ? toUnitsRounded(fabricRule.repeatXMm()) : 0L;
            long patternPeriodY = (patternMatchY && fabricRule != null && fabricRule.repeatYMm() != null)
                    ? toUnitsRounded(fabricRule.repeatYMm()) : 0L;
            long patternPhaseX = (patternMatchX && fabricRule != null && fabricRule.phaseXMm() != null)
                    ? toUnitsRounded(fabricRule.phaseXMm()) : 0L;
            long patternPhaseY = (patternMatchY && fabricRule != null && fabricRule.phaseYMm() != null)
                    ? toUnitsRounded(fabricRule.phaseYMm()) : 0L;

            long edgeUnits = Math.max(0L, toUnitsRounded(resolveEdgeBandingMm(pack, part)));
            double[] anchor0 = PatternRepeatRule.transformedAnchor(part, 0);
            double[] anchor90 = PatternRepeatRule.transformedAnchor(part, 90);
            boolean hasPattern = patternMatchX || patternMatchY;
            long anchorX0 = hasPattern ? toUnitsRounded(anchor0[0]) + edgeUnits : 0L;
            long anchorY0 = hasPattern ? toUnitsRounded(anchor0[1]) + edgeUnits : 0L;
            long anchorX90 = hasPattern ? toUnitsRounded(anchor90[0]) + edgeUnits : 0L;
            long anchorY90 = hasPattern ? toUnitsRounded(anchor90[1]) + edgeUnits : 0L;
            long patternTolerance = toUnitsRounded(PatternRepeatRule.toleranceMm(part));
            String orientationGroupId = (part.rule() != null && part.rule().grainGroupId() != null)
                    ? part.rule().grainGroupId().trim() : "";
            String kitGroupId = (part.rule() != null && part.rule().kitGroupId() != null)
                    ? part.rule().kitGroupId().trim() : "";
            int kitRatio = (part.rule() != null && part.rule().kitRatio() != null)
                    ? Math.max(1, part.rule().kitRatio()) : 1;

            itemSpecs.add(new ProtocolItemType(
                    type,
                    nativeUnits(part.shape().width()) + 2L * edgeUnits,
                    nativeUnits(part.shape().height()) + 2L * edgeUnits,
                    part.quantity(), allowRotation, minX, maxX,
                    useExplicitHardDefects, hardDefectIds,
                    patternMatchX, patternMatchY, patternPeriodX, patternPeriodY, patternPhaseX, patternPhaseY,
                    anchorX0, anchorY0, anchorX90, anchorY90, patternTolerance,
                    orientationGroupId, kitGroupId, kitRatio));
        }

        long rawTrimLeft = pack != null ? toUnitsRounded(Math.max(0.0, pack.trimLeftMm())) : 0L;
        long rawTrimRight = pack != null ? toUnitsRounded(Math.max(0.0, pack.trimRightMm())) : 0L;
        long rawTrimTop = pack != null ? toUnitsRounded(Math.max(0.0, pack.trimTopMm())) : 0L;
        long rawTrimBottom = pack != null ? toUnitsRounded(Math.max(0.0, pack.trimBottomMm())) : 0L;
        long trimLeft = frame.isRightOrigin() ? rawTrimRight : rawTrimLeft;
        long trimRight = frame.isRightOrigin() ? rawTrimLeft : rawTrimRight;
        long trimTop = frame.isMirrorY() ? rawTrimBottom : rawTrimTop;
        long trimBottom = frame.isMirrorY() ? rawTrimTop : rawTrimBottom;
        double commonEdgeBonus = pack != null ? Math.max(0.0, pack.commonEdgeBonus()) : 0.0;
        long stagnationMs = pack != null ? Math.max(0L, pack.stagnationMs()) : 0L;
        boolean streamIncumbents = IncumbentStreamContext.hasListener();

        ProtocolRequest payload = new ProtocolRequest(
                "1", nativeTimeLimitMs(req.timeLimitSeconds()), threads, streamIncumbents, stagnationMs,
                rollWUnits, rollHUnits, horizontalFirst, req.material().continuesAfterRegion(),
                frame.isRightOrigin(), frame.isMirrorY(), nativeUnits(frame.trimStart()), nativeUnits(frame.height()),
                trimLeft, trimRight, trimTop, trimBottom,
                nativeUnits(Math.max(0.0, req.process().kerf())), nativeUnits(Math.max(0.0, req.process().pieceGap())),
                commonEdgeBonus, req.process().maxStages(),
                nativeUnits(Math.max(0.0, req.process().minReusableWidth())),
                nativeUnits(Math.max(0.0, req.process().minReusableHeight())),
                defectBoxes, itemSpecs);
        return JSON.writeValueAsString(payload);
    }

    static String buildMultiBinProtocolJson(
            MultiBinProblem problem, List<MultiBinProblem.BinInput> bins,
            List<NestingProblem.Part> itemTypes, Integer threads) {
        ConstraintPack pack = problem.constraintPack();
        double packLeft = pack != null ? Math.max(0.0, pack.trimLeftMm()) : 0.0;
        double packRight = pack != null ? Math.max(0.0, pack.trimRightMm()) : 0.0;
        double packTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double packBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;

        List<ProtocolBinSpec> binSpecs = new ArrayList<>(bins.size());
        for (MultiBinProblem.BinInput b : bins) {
            long bw = toUnitsRounded(b.width());
            long bh = toUnitsRounded(b.height());
            double selL = (b.fabricRule() != null && b.fabricRule().leftSelvedgeMm() != null)
                    ? Math.max(0.0, b.fabricRule().leftSelvedgeMm()) : 0.0;
            double selR = (b.fabricRule() != null && b.fabricRule().rightSelvedgeMm() != null)
                    ? Math.max(0.0, b.fabricRule().rightSelvedgeMm()) : 0.0;
            List<Defect> defects = toDefectList(b);
            binSpecs.add(new ProtocolBinSpec(
                    b.binId(), bw, bh, b.maxCopies(), b.unitCost(), b.isRemnant(), b.priority(), b.continuesAfterRegion(),
                    toUnitsRounded(Math.max(packLeft, selL)), toUnitsRounded(Math.max(packRight, selR)),
                    toUnitsRounded(packTop), toUnitsRounded(packBottom),
                    buildLocalDefectBoxes(defects, null, b.width(), b.height(), bw, bh)));
        }

        List<ProtocolItemType> itemSpecs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            NestingProblem.Part part = itemTypes.get(type);
            long edgeUnits = Math.max(0L, toUnitsRounded(resolveEdgeBandingMm(pack, part)));
            boolean allowRotation = resolveAllowRotation(pack, ConstraintPipeline.NOOP, part);
            if (allowRotation && GrainGroupRule.normalizedGroupId(part) != null) allowRotation = false;
            String orientationGroupId = (part.rule() != null && part.rule().grainGroupId() != null)
                    ? part.rule().grainGroupId().trim() : "";
            String kitGroupId = (part.rule() != null && part.rule().kitGroupId() != null)
                    ? part.rule().kitGroupId().trim() : "";
            int kitRatio = (part.rule() != null && part.rule().kitRatio() != null)
                    ? Math.max(1, part.rule().kitRatio()) : 1;
            itemSpecs.add(new ProtocolItemType(
                    type, nativeUnits(part.shape().width()) + 2L * edgeUnits,
                    nativeUnits(part.shape().height()) + 2L * edgeUnits,
                    part.quantity(), allowRotation, 0L, 0L, false, List.of(),
                    false, false, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 10L,
                    orientationGroupId, kitGroupId, kitRatio));
        }

        NestingProblem.Process proc = problem.process();
        String strategy = (problem.strategy() != null && !problem.strategy().isBlank())
                ? problem.strategy().trim() : MultiBinProblem.STRATEGY_REMNANT_FIRST;
        boolean horizontalFirst = proc == null || !"vertical".equalsIgnoreCase(proc.firstStageOrientation());
        int timeLimitSec = problem.timeLimitSeconds() > 0 ? problem.timeLimitSeconds() : 3;
        ProtocolMultiBinRequest payload = new ProtocolMultiBinRequest(
                true, problem.schemaVersion() != null ? problem.schemaVersion() : "1",
                nativeTimeLimitMs(timeLimitSec), threads, strategy, horizontalFirst,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.kerf())) : 0L,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.pieceGap())) : 0L,
                pack != null ? Math.max(0.0, pack.commonEdgeBonus()) : 0.0,
                proc != null ? proc.maxStages() : null,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.minReusableWidth())) : 0L,
                proc != null ? toUnitsRounded(Math.max(0.0, proc.minReusableHeight())) : 0L,
                binSpecs, itemSpecs);
        return JSON.writeValueAsString(payload);
    }

    EngineResult parseResponse(String rawJson, NestingProblem req, List<NestingProblem.Part> itemTypes) throws IOException {
        ProtocolResponse resp = JSON.readValue(rawJson, ProtocolResponse.class);
        if (resp == null) {
            throw new IOException("自主直刀内核返回空响应");
        }
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(java.util.Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("FAILED");
            err.setMessage(resp.message() != null && !resp.message().isBlank() ? resp.message() : "未知内核返回状态: " + status);
            return err;
        }
        if ("NO_SOLUTION".equals(status) && resp.message() != null && resp.message().startsWith("Protocol error")) {
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("FAILED");
            err.setMessage(resp.message());
            return err;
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
        long[] edgeUnitsByType = edgeUnitsArray(req.constraintPack(), itemTypes);
        boolean hasEdgeBanding = hasPositive(edgeUnitsByType);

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
                    double netX = clampCoord(frame.toPhysicalX(lx + edgeMm, netW), 0.0, Math.max(0.0, frame.width() - netW));
                    double netY = clampCoord(frame.toPhysicalY(ly + edgeMm, netL), 0.0, Math.max(0.0, frame.height() - netL));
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
                CutStep step;
                if (c.horizontal()) {
                    double physPos = frame.toPhysicalHorizontalCutY(pos);
                    double[] span = frame.toPhysicalXSpan(start, end);
                    step = new CutStep(stepIdx++, "横切", physPos, span[0], span[1],
                            String.format("第 %d 阶段横切", Math.max(1, c.stage())));
                } else {
                    double physPos = frame.toPhysicalVerticalCutX(pos);
                    double[] span = frame.toPhysicalYSpan(start, end);
                    step = new CutStep(stepIdx++, "纵切", physPos, span[0], span[1],
                            String.format("第 %d 阶段纵切", Math.max(1, c.stage())));
                }
                step.setStage(Math.max(1, c.stage()) + stageOffset);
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
                if (!isRemnantCollisionFree(physX, physY, lw, lh, frame.width(), frame.height(), grossPieces, remnants, rawCuts, kerf, pieceGap)) {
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
        List<CutStep> continuousCuts = GuillotinePostProcessor.completeAndOptimizeCuts(
                cutBoundaryCompletionService, toolpathOptimizerService, grossPieces, remnants, rawCuts,
                frame, true, kerf, allowedMaxStage);

        res.setPieces(netPieces);
        res.setRemnants(remnants);
        res.setCuts(continuousCuts);
        res.setSuggestedFeedLength(GuillotinePostProcessor.suggestedFeedLength(netPieces));
        return res;
    }

    MultiBinResult parseMultiBinResponse(
            String rawJson, MultiBinProblem problem,
            List<MultiBinProblem.BinInput> bins, List<NestingProblem.Part> itemTypes) throws IOException {
        ProtocolMultiBinResponse resp = JSON.readValue(rawJson, ProtocolMultiBinResponse.class);
        if (resp == null) throw new IOException("自主直刀多板内核返回空响应");
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            return MultiBinResult.failure("FAILED",
                    resp.message() != null && !resp.message().isBlank() ? resp.message() : "未知多板内核状态: " + status,
                    getEngineType(), resp.elapsedMs());
        }
        if ("NO_SOLUTION".equals(status) && resp.message() != null && resp.message().startsWith("Protocol error")) {
            return MultiBinResult.failure("FAILED", resp.message(), getEngineType(), resp.elapsedMs());
        }
        int totalRequested = itemTypes.stream().mapToInt(NestingProblem.Part::quantity).sum();
        if (!"FEASIBLE".equals(status) || resp.allocations() == null || resp.allocations().isEmpty()) {
            return new MultiBinResult("NO_SOLUTION", false, getEngineType(), resp.elapsedMs(),
                    0, totalRequested, 0, 0.0, 0.0, List.of(), resp.message());
        }

        Map<String, MultiBinProblem.BinInput> binById = new HashMap<>();
        for (MultiBinProblem.BinInput b : bins) binById.put(b.binId(), b);
        long[] edgeUnitsByType = edgeUnitsArray(problem.constraintPack(), itemTypes);
        double minRemW = problem.process() != null ? Math.max(0.0, problem.process().minReusableWidth()) : 0.0;
        double minRemH = problem.process() != null ? Math.max(0.0, problem.process().minReusableHeight()) : 0.0;
        double kerf = problem.process() != null ? Math.max(0.0, problem.process().kerf()) : 0.0;
        double pieceGap = problem.process() != null ? Math.max(0.0, problem.process().pieceGap()) : 0.0;

        List<MultiBinResult.BinAllocation> allocations = new ArrayList<>(resp.allocations().size());
        int totalPlaced = 0;
        int nextPlacementId = 1;
        for (ProtocolBinAllocationOut a : resp.allocations()) {
            if (a == null || a.pieces() == null || a.pieces().isEmpty()) continue;
            double bw = a.width() / (double) UNITS_PER_MM;
            double bh = a.height() / (double) UNITS_PER_MM;
            List<PlacedPiece> grossPieces = new ArrayList<>(a.pieces().size());
            List<NestingResult.Placement> placements = new ArrayList<>(a.pieces().size());
            double maxNetUsedH = 0.0;
            for (ProtocolPlacedPiece p : a.pieces()) {
                if (p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                    throw new IOException("自主直刀多板内核返回未知裁片类型: " + p.typeId());
                }
                NestingProblem.Part part = itemTypes.get(p.typeId());
                double lx = p.x() / (double) UNITS_PER_MM, ly = p.y() / (double) UNITS_PER_MM;
                double lw = p.w() / (double) UNITS_PER_MM, lh = p.h() / (double) UNITS_PER_MM;
                double edgeMm = edgeUnitsByType[p.typeId()] / (double) UNITS_PER_MM;
                double netW = p.rotated() ? part.shape().height() : part.shape().width();
                double netL = p.rotated() ? part.shape().width() : part.shape().height();
                double netX = clampCoord(lx + edgeMm, 0.0, Math.max(0.0, bw - netW));
                double netY = clampCoord(ly + edgeMm, 0.0, Math.max(0.0, bh - netL));
                int pid = nextPlacementId++;
                grossPieces.add(new PlacedPiece(pid, part.name(), lx, ly, lw, lh, p.rotated(), part.id()));
                placements.add(new NestingResult.Placement(pid, part.id(), part.name(),
                        netX, netY, NestingProblem.Shape.rectangle(netW, netL), p.rotated() ? 90 : 0));
                maxNetUsedH = Math.max(maxNetUsedH, netY + netL);
            }
            List<CutStep> rawCuts = new ArrayList<>();
            List<MultiBinResult.CutStep> cuts = new ArrayList<>();
            if (a.cuts() != null) {
                int stepIdx = 1;
                for (ProtocolCutLine c : a.cuts()) {
                    double pos = c.pos() / (double) UNITS_PER_MM;
                    double start = c.start() / (double) UNITS_PER_MM;
                    double end = c.end() / (double) UNITS_PER_MM;
                    String typeLabel = c.horizontal() ? "横切" : "纵切";
                    int stage = Math.max(1, c.stage());
                    String desc = String.format("第 %d 阶段%s", stage, typeLabel);
                    CutStep cs = new CutStep(stepIdx, typeLabel, pos, start, end, desc);
                    cs.setStage(stage);
                    rawCuts.add(cs);
                    cuts.add(new MultiBinResult.CutStep(stepIdx++, typeLabel, pos, start, end, desc, stage));
                }
            }
            MultiBinProblem.BinInput srcBin = binById.get(a.binId());
            List<Defect> binDefects = toDefectList(srcBin);
            List<RemnantPiece> existingRem = new ArrayList<>();
            List<MultiBinResult.RemnantPiece> remnants = new ArrayList<>();
            if (a.remnants() != null) {
                int remIdx = 1;
                for (ProtocolRemnant r : a.remnants()) {
                    double rx = r.x() / (double) UNITS_PER_MM, ry = r.y() / (double) UNITS_PER_MM;
                    double rw = r.w() / (double) UNITS_PER_MM, rh = r.h() / (double) UNITS_PER_MM;
                    if (rw < minRemW - EngineGeometry.COORDINATE_EPS_MM || rh < minRemH - EngineGeometry.COORDINATE_EPS_MM) continue;
                    if (rw <= EngineGeometry.COORDINATE_EPS_MM || rh <= EngineGeometry.COORDINATE_EPS_MM) continue;
                    if (!isRemnantCollisionFree(rx, ry, rw, rh, bw, bh, grossPieces, existingRem, rawCuts, kerf, pieceGap)) continue;
                    boolean hasDef = GuillotinePostProcessor.hasDefectOverlap(rx, ry, rw, rh, binDefects);
                    String rid = String.format("REM-MB-%s-%d-%02d", a.binId(), Math.max(1, a.copyIndex()), remIdx++);
                    existingRem.add(new RemnantPiece(rid, hasDef ? "带疵料头" : "可用料头", rx, ry, rw, rh, rw * rh / 1_000_000.0, hasDef));
                    remnants.add(new MultiBinResult.RemnantPiece(rid, hasDef ? "带疵料头" : "可用料头", rx, ry, rw, rh, rw * rh, hasDef));
                }
            }
            double usedH = a.usedHeight() > 0 ? Math.max(maxNetUsedH, a.usedHeight() / (double) UNITS_PER_MM) : maxNetUsedH;
            allocations.add(new MultiBinResult.BinAllocation(
                    a.binId(), Math.max(1, a.copyIndex()), bw, bh, Math.min(bh, usedH),
                    a.unitCost(), a.isRemnant(), a.utilizationPct(), placements, cuts, remnants));
            totalPlaced += placements.size();
        }
        boolean feasible = totalPlaced > 0 && !allocations.isEmpty();
        return new MultiBinResult(feasible ? "FEASIBLE" : "NO_SOLUTION", feasible, getEngineType(),
                resp.elapsedMs(), totalPlaced, totalRequested, allocations.size(),
                resp.totalCost(), resp.overallUtilizationPct(), allocations, resp.message());
    }

    private static boolean isRemnantCollisionFree(
            double x, double y, double w, double h, double matW, double matH,
            List<PlacedPiece> pieces, List<RemnantPiece> existingRemnants,
            List<CutStep> rawCuts, double kerf, double pieceGap) {
        double eps = EngineGeometry.COORDINATE_EPS_MM;
        if (x < -eps || y < -eps || x + w > matW + eps || y + h > matH + eps) return false;
        for (PlacedPiece p : pieces) {
            if (rectsOverlap(x, y, w, h, p.getX(), p.getY(), p.getW(), p.getL(), eps)) return false;
        }
        for (RemnantPiece r : existingRemnants) {
            if (rectsOverlap(x, y, w, h, r.getX(), r.getY(), r.getW(), r.getL(), eps)) return false;
        }
        if (kerf > eps || pieceGap > eps) {
            double halfKerf = kerf * 0.5;
            for (CutStep c : rawCuts) {
                boolean horizontal = "横切".equals(c.getType());
                double s = Math.min(c.getStart(), c.getEnd()), e = Math.max(c.getStart(), c.getEnd());
                if (horizontal) {
                    if ((c.getPos() + halfKerf > y + eps) && (c.getPos() - halfKerf < y + h - eps)
                            && (e > x + eps) && (s < x + w - eps)) return false;
                } else if ((c.getPos() + halfKerf > x + eps) && (c.getPos() - halfKerf < x + w - eps)
                        && (e > y + eps) && (s < y + h - eps)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean rectsOverlap(
            double ax, double ay, double aw, double ah, double bx, double by, double bw, double bh, double eps) {
        return ax + aw > bx + eps && bx + bw > ax + eps && ay + ah > by + eps && by + bh > ay + eps;
    }

    static boolean isGrainLocked(ConstraintPack pack, NestingProblem.Part part) {
        Boolean partLock = (part != null && part.rule() != null) ? part.rule().grainLocked() : null;
        if (Boolean.TRUE.equals(partLock)) return true;
        return pack != null && pack.enforceWoodGrain() && !Boolean.FALSE.equals(partLock);
    }

    static double resolveEdgeBandingMm(ConstraintPack pack, NestingProblem.Part part) {
        if (part != null && part.rule() != null && part.rule().edgeBandingMm() != null) {
            double v = part.rule().edgeBandingMm();
            return Double.isFinite(v) ? Math.max(0.0, v) : 0.0;
        }
        return (pack != null && Double.isFinite(pack.edgeBandingAllowanceMm()))
                ? Math.max(0.0, pack.edgeBandingAllowanceMm()) : 0.0;
    }

    private static long[] edgeUnitsArray(ConstraintPack pack, List<NestingProblem.Part> itemTypes) {
        long[] units = new long[itemTypes.size()];
        for (int i = 0; i < itemTypes.size(); i++) {
            units[i] = Math.max(0L, toUnitsRounded(resolveEdgeBandingMm(pack, itemTypes.get(i))));
        }
        return units;
    }

    private static boolean hasPositive(long[] arr) {
        for (long v : arr) if (v > 0L) return true;
        return false;
    }

    private static double clampCoord(double v, double min, double max) {
        return EngineGeometry.normalizeZero(Math.max(min, Math.min(max, v)));
    }

    private static List<ProtocolDefect> buildLocalDefectBoxes(
            List<Defect> defects, CoordinateFrame frame, double matW, double matL, long wUnits, long hUnits) {
        List<ProtocolDefect> out = new ArrayList<>(defects.size());
        for (Defect d : defects) {
            double lx = frame != null ? frame.toLocalX(d.getSafeX(), d.getSafeW()) : d.getSafeX();
            double ly = frame != null ? frame.toLocalY(d.getSafeY(), d.getSafeH()) : d.getSafeY();
            double left = Math.max(0.0, lx), top = Math.max(0.0, ly);
            double right = Math.min(matW, lx + d.getSafeW()), bottom = Math.min(matL, ly + d.getSafeH());
            if (right > left + EngineGeometry.COORDINATE_EPS_MM && bottom > top + EngineGeometry.COORDINATE_EPS_MM) {
                long x0 = Math.max(0L, (long) Math.floor(left * UNITS_PER_MM + 1e-6));
                long y0 = Math.max(0L, (long) Math.floor(top * UNITS_PER_MM + 1e-6));
                long x1 = Math.min(wUnits, (long) Math.ceil(right * UNITS_PER_MM - 1e-6));
                long y1 = Math.min(hUnits, (long) Math.ceil(bottom * UNITS_PER_MM - 1e-6));
                if (x1 > x0 && y1 > y0) out.add(new ProtocolDefect(d.getId(), x0, y0, x1 - x0, y1 - y0));
            }
        }
        return out;
    }

    private static List<Defect> toDefectList(MultiBinProblem.BinInput bin) {
        if (bin == null || bin.exclusions().isEmpty()) return List.of();
        List<Defect> out = new ArrayList<>(bin.exclusions().size());
        for (NestingProblem.Exclusion exc : bin.exclusions()) {
            if (exc == null || exc.shape() == null) continue;
            out.add(new Defect(exc.id(), exc.x(), exc.y(), exc.shape().width(), exc.shape().height(), exc.clearance()));
        }
        return out;
    }

    private static boolean resolveAllowRotation(
            ConstraintPack pack, ConstraintPipeline pipeline, NestingProblem.Part part) {
        if (isGrainLocked(pack, part)) return false;
        boolean allowRotation = part.allowRotation();
        if (pipeline.isNoop()) return allowRotation;
        if (GrainGroupRule.normalizedGroupId(part) != null) return false;
        if (part.rule() != null && part.rule().allowedAnglesDeg() != null && !part.rule().allowedAnglesDeg().isEmpty()) {
            List<Integer> angles = part.contourAngles();
            return allowRotation && (angles.contains(90) || angles.contains(270));
        }
        return allowRotation;
    }

    private static long nativeUnits(double millimeters) {
        double scaled = millimeters * UNITS_PER_MM;
        long units = Math.round(scaled);
        if (!Double.isFinite(scaled) || Math.abs(scaled - units) > .000001) {
            throw new IllegalArgumentException("尺寸必须是 0.1 mm 的整数倍: " + millimeters);
        }
        return units;
    }

    private static long toUnitsRounded(double millimeters) {
        return Double.isFinite(millimeters) ? Math.round(millimeters * UNITS_PER_MM) : 0L;
    }

    private static void logDiagnosticTail(String summary, Path solverLog, int exitCode) {
        String tail = PackingSolverService.readLogTail(solverLog, DIAGNOSTIC_LOG_TAIL_BYTES);
        if (!tail.isEmpty()) {
            log.warn("{} (code={} / 0x{})，solver.log 尾部 4KB：\n{}", summary, exitCode, Integer.toHexString(exitCode), tail);
        } else {
            log.warn("{} (code={} / 0x{})，solver.log 为空或不可读", summary, exitCode, Integer.toHexString(exitCode));
        }
    }

    private record ProtocolDefect(int id, long x, long y, long w, long h) {}
    private record ProtocolItemType(
            int typeId, long w, long h, int qty, boolean allowRotation, long minX, long maxX,
            boolean useExplicitHardDefects, List<Integer> hardDefectIds,
            boolean patternMatchX, boolean patternMatchY, long patternPeriodX, long patternPeriodY,
            long patternPhaseX, long patternPhaseY, long patternAnchorX0, long patternAnchorY0,
            long patternAnchorX90, long patternAnchorY90, long patternTolerance,
            String orientationGroupId, String kitGroupId, int kitRatio) {}
    private record ProtocolRequest(
            String schemaVersion, long timeLimitMs, Integer threads, boolean streamIncumbents, long stagnationMs,
            long rollW, long rollH, boolean horizontalFirst, boolean continuesAfterRegion,
            boolean rightOrigin, boolean mirrorY, long trimStart, long physicalRollH,
            long trimLeft, long trimRight, long trimTop, long trimBottom,
            long kerf, long pieceGap, double commonEdgeBonus, Integer maxStages,
            long minReusableW, long minReusableH, List<ProtocolDefect> defects, List<ProtocolItemType> itemTypes) {}
    private record ProtocolBinSpec(
            String binId, long width, long height, int maxCopies, double unitCost, boolean isRemnant,
            int priority, boolean continuesAfterRegion, long trimLeft, long trimRight, long trimTop, long trimBottom,
            List<ProtocolDefect> defects) {}
    private record ProtocolMultiBinRequest(
            boolean multiBin, String schemaVersion, long timeLimitMs, Integer threads, String strategy,
            boolean horizontalFirst, long kerf, long pieceGap, double commonEdgeBonus, Integer maxStages,
            long minReusableW, long minReusableH, List<ProtocolBinSpec> bins, List<ProtocolItemType> itemTypes) {}
    private record ProtocolPlacedPiece(int typeId, long x, long y, long w, long h, boolean rotated) {}
    private record ProtocolCutLine(boolean horizontal, long pos, long start, long end, int stage) {}
    private record ProtocolRemnant(long x, long y, long w, long h) {}
    private record ProtocolResponse(
            String schemaVersion, String status, long elapsedMs, long exploredNodes, int beamWidthReached,
            String message, List<ProtocolPlacedPiece> pieces, List<ProtocolCutLine> cuts, List<ProtocolRemnant> remnants) {}
    private record ProtocolBinAllocationOut(
            String binId, int copyIndex, long width, long height, long usedHeight, double unitCost,
            boolean isRemnant, double utilizationPct, List<ProtocolPlacedPiece> pieces,
            List<ProtocolCutLine> cuts, List<ProtocolRemnant> remnants) {}
    private record ProtocolMultiBinResponse(
            String schemaVersion, String status, long elapsedMs, int totalPlaced, int totalRequested,
            int binsUsed, double totalCost, double totalAreaMm2, double overallUtilizationPct,
            String message, List<ProtocolBinAllocationOut> allocations) {}
}
