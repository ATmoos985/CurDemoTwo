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
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
    private static final ObjectMapper JSON = new ObjectMapper();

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

        long acquireWaitMs = Math.max(2000L, Math.min(30_000L, req.timeLimitSeconds() * 2000L));
        int poolLimit = effectiveMaxConcurrentProcesses(maxConcurrentProcesses);

        if (daemonEnabled && daemonPool != null) {
            int activeCount = ACTIVE_PROCESSES.incrementAndGet();
            try {
                int threads = resolveThreads(activeCount);
                String inputJson = buildProtocolJson(req, itemTypes, threads);
                long timeLimitMs = nativeTimeLimitMs(req.timeLimitSeconds());
                boolean streamIncumbents = IncumbentStreamContext.hasListener();
                String rawOutput = daemonPool.execute(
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
                        IncumbentStreamContext.current()
                );
                return parseResponse(rawOutput, req, itemTypes);
            } catch (CutKernelDaemonPool.DaemonFallbackException fallback) {
                log.warn("cutkernel-guillotine 常驻进程池回退至 -i/-o 一次性运行路径：{}", fallback.getMessage());
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.error("cutkernel-guillotine daemon execution error", e);
                EngineResult err = new EngineResult();
                err.setSuccess(false);
                err.setFailureStatus("FAILED");
                err.setMessage("自主直刀内核执行异常: " + e.getMessage());
                return err;
            } finally {
                ACTIVE_PROCESSES.decrementAndGet();
            }
        }

        Semaphore semaphore = resolvePermitSemaphore(maxConcurrentProcesses, permitPoolRef);
        if (!acquirePermit(semaphore, acquireWaitMs)) {
            EngineResult busy = new EngineResult();
            busy.setSuccess(false);
            busy.setFailureStatus("FAILED");
            busy.setMessage("自主直刀内核并发队列繁忙，等待超时；请稍后重试");
            return busy;
        }

        int activeCount = ACTIVE_PROCESSES.incrementAndGet();
        Path tmpDir = null;
        Path solverLog = null;
        try {
            tmpDir = Files.createTempDirectory("ck_guillotine_");
            solverLog = tmpDir.resolve("solver.log");
            Path inputFile = tmpDir.resolve("input.json");
            Path outputFile = tmpDir.resolve("output.json");

            int threads = resolveThreads(activeCount);
            String inputJson = buildProtocolJson(req, itemTypes, threads);
            Files.writeString(inputFile, inputJson, StandardCharsets.UTF_8);

            ProcessBuilder pb = new ProcessBuilder(buildNativeCommand(
                    solverPath, inputFile, outputFile, memoryLimitMb, System.getProperty("os.name", "")));
            pb.redirectErrorStream(true);
            pb.redirectOutput(solverLog.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(
                    pb, (req.timeLimitSeconds() + 5L) * 1000L, IsolatedProcessRunner.DEFAULT_POLL_MILLIS, true);
            if (run.timedOut()) {
                logDiagnosticTail("cutkernel-guillotine timed out", solverLog, -1);
                throw new IOException("自主直刀内核求解超过时限，已终止；库存未变更");
            }
            int exitCode = run.exitCode();
            log.info("cutkernel-guillotine finished with code {}", exitCode);

            if (exitCode != 0 || !Files.isRegularFile(outputFile) || Files.size(outputFile) == 0L) {
                EngineResult err = new EngineResult();
                err.setSuccess(false);
                err.setFailureStatus("FAILED");
                logDiagnosticTail("cutkernel-guillotine failure", solverLog, exitCode);
                err.setMessage(exitCode == -1073741515
                        ? "自主直刀内核缺少运行库（0xC0000135），请检查服务器 C++ 运行环境；库存未变更"
                        : "自主直刀内核退出码 " + exitCode + "，未生成有效输出；请检查输入与运行环境");
                return err;
            }

            String rawOutput = Files.readString(outputFile, StandardCharsets.UTF_8);
            return parseResponse(rawOutput, req, itemTypes);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String tail = PackingSolverService.readLogTail(solverLog, DIAGNOSTIC_LOG_TAIL_BYTES);
            if (!tail.isEmpty()) {
                log.error("cutkernel-guillotine error, solver.log 尾部 4KB：\n{}", tail, e);
            } else {
                log.error("cutkernel-guillotine execution error", e);
            }
            EngineResult err = new EngineResult();
            err.setSuccess(false);
            err.setFailureStatus("FAILED");
            err.setMessage("自主直刀内核执行异常: " + e.getMessage());
            return err;
        } finally {
            ACTIVE_PROCESSES.decrementAndGet();
            semaphore.release();
            IsolatedProcessRunner.deleteTempDirectory(tmpDir);
        }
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

        List<Defect> allDefects = EngineGeometry.defects(req);
        List<ProtocolDefect> defectBoxes = new ArrayList<>(allDefects.size());
        for (Defect d : allDefects) {
            double localX = frame.toLocalX(d.getSafeX(), d.getSafeW());
            double localY = frame.toLocalY(d.getSafeY(), d.getSafeH());
            double left = Math.max(0.0, localX);
            double top = Math.max(0.0, localY);
            double right = Math.min(frame.width(), localX + d.getSafeW());
            double bottom = Math.min(activeL, localY + d.getSafeH());
            if (right > left + EngineGeometry.COORDINATE_EPS_MM
                    && bottom > top + EngineGeometry.COORDINATE_EPS_MM) {
                // 瑕疵安全框保守外扩到 0.1 mm 整型边界，避免舍入缩水导致裁片侵入安全区
                long x0 = Math.max(0L, (long) Math.floor(left * UNITS_PER_MM + 1e-6));
                long y0 = Math.max(0L, (long) Math.floor(top * UNITS_PER_MM + 1e-6));
                long x1 = Math.min(rollWUnits, (long) Math.ceil(right * UNITS_PER_MM - 1e-6));
                long y1 = Math.min(rollHUnits, (long) Math.ceil(bottom * UNITS_PER_MM - 1e-6));
                if (x1 > x0 && y1 > y0) {
                    defectBoxes.add(new ProtocolDefect(d.getId(), x0, y0, x1 - x0, y1 - y0));
                }
            }
        }

        List<ProtocolItemType> itemSpecs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            NestingProblem.Part part = itemTypes.get(type);
            boolean allowRotation = resolveAllowRotation(pipeline, part);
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
            List<Integer> hardDefectIds = List.of();
            if (useExplicitHardDefects) {
                hardDefectIds = pipeline.hardExclusionsFor(req, part).stream()
                        .map(NestingProblem.Exclusion::id)
                        .toList();
            }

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

            double[] anchor0 = PatternRepeatRule.transformedAnchor(part, 0);
            double[] anchor90 = PatternRepeatRule.transformedAnchor(part, 90);
            boolean hasPattern = patternMatchX || patternMatchY;
            long anchorX0 = hasPattern ? toUnitsRounded(anchor0[0]) : 0L;
            long anchorY0 = hasPattern ? toUnitsRounded(anchor0[1]) : 0L;
            long anchorX90 = hasPattern ? toUnitsRounded(anchor90[0]) : 0L;
            long anchorY90 = hasPattern ? toUnitsRounded(anchor90[1]) : 0L;
            long patternTolerance = toUnitsRounded(PatternRepeatRule.toleranceMm(part));
            String orientationGroupId = (part.rule() != null && part.rule().grainGroupId() != null)
                    ? part.rule().grainGroupId().trim() : "";
            String kitGroupId = (part.rule() != null && part.rule().kitGroupId() != null)
                    ? part.rule().kitGroupId().trim() : "";
            int kitRatio = (part.rule() != null && part.rule().kitRatio() != null)
                    ? Math.max(1, part.rule().kitRatio()) : 1;

            itemSpecs.add(new ProtocolItemType(
                    type,
                    nativeUnits(part.shape().width()),
                    nativeUnits(part.shape().height()),
                    part.quantity(),
                    allowRotation,
                    minX,
                    maxX,
                    useExplicitHardDefects,
                    hardDefectIds,
                    patternMatchX,
                    patternMatchY,
                    patternPeriodX,
                    patternPeriodY,
                    patternPhaseX,
                    patternPhaseY,
                    anchorX0,
                    anchorY0,
                    anchorX90,
                    anchorY90,
                    patternTolerance,
                    orientationGroupId,
                    kitGroupId,
                    kitRatio
            ));
        }

        ConstraintPack pack = req.constraintPack();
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
                "1",
                nativeTimeLimitMs(req.timeLimitSeconds()),
                threads,
                streamIncumbents,
                stagnationMs,
                rollWUnits,
                rollHUnits,
                horizontalFirst,
                req.material().continuesAfterRegion(),
                frame.isRightOrigin(),
                frame.isMirrorY(),
                nativeUnits(frame.trimStart()),
                nativeUnits(frame.height()),
                trimLeft,
                trimRight,
                trimTop,
                trimBottom,
                nativeUnits(Math.max(0.0, req.process().kerf())),
                nativeUnits(Math.max(0.0, req.process().pieceGap())),
                commonEdgeBonus,
                req.process().maxStages(),
                nativeUnits(Math.max(0.0, req.process().minReusableWidth())),
                nativeUnits(Math.max(0.0, req.process().minReusableHeight())),
                defectBoxes,
                itemSpecs
        );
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

        List<PlacedPiece> pieces = new ArrayList<>(resp.pieces().size());
        for (ProtocolPlacedPiece p : resp.pieces()) {
            if (p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                throw new IOException("自主直刀内核返回了未知裁片类型 " + p.typeId());
            }
            NestingProblem.Part part = itemTypes.get(p.typeId());
            double lx = p.x() / (double) UNITS_PER_MM;
            double ly = p.y() / (double) UNITS_PER_MM;
            double lw = p.w() / (double) UNITS_PER_MM;
            double lh = p.h() / (double) UNITS_PER_MM;
            double physX = frame.toPhysicalX(lx, lw);
            double physY = frame.toPhysicalY(ly, lh);
            pieces.add(new PlacedPiece(nextPieceId[p.typeId()]++, part.name(), physX, physY, lw, lh, p.rotated(), part.id()));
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
                double lx = r.x() / (double) UNITS_PER_MM;
                double ly = r.y() / (double) UNITS_PER_MM;
                double lw = r.w() / (double) UNITS_PER_MM;
                double lh = r.h() / (double) UNITS_PER_MM;
                if (lw <= EngineGeometry.COORDINATE_EPS_MM || lh <= EngineGeometry.COORDINATE_EPS_MM) {
                    continue;
                }
                double physX = frame.toPhysicalX(lx, lw);
                double physY = frame.toPhysicalY(ly, lh);
                if (!isRemnantCollisionFree(physX, physY, lw, lh, frame, pieces, remnants, rawCuts, kerf, pieceGap)) {
                    continue;
                }
                RemnantPiece remnant = GuillotinePostProcessor.tryCreateRemnant(
                        req, frame, remPrefix, remIndex, ly, physX, physY, lw, lh, allDefects
                );
                if (remnant != null) {
                    remIndex++;
                    remnants.add(remnant);
                }
            }
        }

        Integer allowedMaxStage = req.process().maxStages() == null
                ? null
                : req.process().maxStages() + stageOffset;
        List<CutStep> continuousCuts = GuillotinePostProcessor.completeAndOptimizeCuts(
                cutBoundaryCompletionService, toolpathOptimizerService, pieces, remnants, rawCuts,
                frame, true, kerf, allowedMaxStage
        );

        res.setPieces(pieces);
        res.setRemnants(remnants);
        res.setCuts(continuousCuts);
        res.setSuggestedFeedLength(GuillotinePostProcessor.suggestedFeedLength(pieces));
        return res;
    }

    private static boolean isRemnantCollisionFree(
            double x,
            double y,
            double w,
            double h,
            CoordinateFrame frame,
            List<PlacedPiece> pieces,
            List<RemnantPiece> existingRemnants,
            List<CutStep> rawCuts,
            double kerf,
            double pieceGap) {
        double eps = EngineGeometry.COORDINATE_EPS_MM;
        if (x < -eps || y < -eps || x + w > frame.width() + eps || y + h > frame.height() + eps) {
            return false;
        }
        for (PlacedPiece p : pieces) {
            if (rectsOverlap(x, y, w, h, p.getX(), p.getY(), p.getW(), p.getL(), eps)) {
                return false;
            }
        }
        for (RemnantPiece r : existingRemnants) {
            if (rectsOverlap(x, y, w, h, r.getX(), r.getY(), r.getW(), r.getL(), eps)) {
                return false;
            }
        }
        if (kerf > eps || pieceGap > eps) {
            double halfKerf = kerf * 0.5;
            for (CutStep c : rawCuts) {
                boolean horizontal = "横切".equals(c.getType());
                double s = Math.min(c.getStart(), c.getEnd());
                double e = Math.max(c.getStart(), c.getEnd());
                if (horizontal) {
                    boolean yInside = (c.getPos() + halfKerf > y + eps) && (c.getPos() - halfKerf < y + h - eps);
                    boolean xOverlap = (e > x + eps) && (s < x + w - eps);
                    if (yInside && xOverlap) {
                        return false;
                    }
                } else {
                    boolean xInside = (c.getPos() + halfKerf > x + eps) && (c.getPos() - halfKerf < x + w - eps);
                    boolean yOverlap = (e > y + eps) && (s < y + h - eps);
                    if (xInside && yOverlap) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean rectsOverlap(
            double ax, double ay, double aw, double ah,
            double bx, double by, double bw, double bh,
            double eps) {
        return ax + aw > bx + eps && bx + bw > ax + eps
                && ay + ah > by + eps && by + bh > ay + eps;
    }

    private static boolean resolveAllowRotation(ConstraintPipeline pipeline, NestingProblem.Part part) {
        boolean allowRotation = part.allowRotation();
        if (pipeline.isNoop()) {
            return allowRotation;
        }
        if (GrainGroupRule.normalizedGroupId(part) != null) {
            return false;
        }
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
        if (!Double.isFinite(millimeters)) {
            return 0L;
        }
        return Math.round(millimeters * UNITS_PER_MM);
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
            int typeId,
            long w,
            long h,
            int qty,
            boolean allowRotation,
            long minX,
            long maxX,
            boolean useExplicitHardDefects,
            List<Integer> hardDefectIds,
            boolean patternMatchX,
            boolean patternMatchY,
            long patternPeriodX,
            long patternPeriodY,
            long patternPhaseX,
            long patternPhaseY,
            long patternAnchorX0,
            long patternAnchorY0,
            long patternAnchorX90,
            long patternAnchorY90,
            long patternTolerance,
            String orientationGroupId,
            String kitGroupId,
            int kitRatio
    ) {}

    private record ProtocolRequest(
            String schemaVersion,
            long timeLimitMs,
            Integer threads,
            boolean streamIncumbents,
            long stagnationMs,
            long rollW,
            long rollH,
            boolean horizontalFirst,
            boolean continuesAfterRegion,
            boolean rightOrigin,
            boolean mirrorY,
            long trimStart,
            long physicalRollH,
            long trimLeft,
            long trimRight,
            long trimTop,
            long trimBottom,
            long kerf,
            long pieceGap,
            double commonEdgeBonus,
            Integer maxStages,
            long minReusableW,
            long minReusableH,
            List<ProtocolDefect> defects,
            List<ProtocolItemType> itemTypes
    ) {}

    private record ProtocolPlacedPiece(int typeId, long x, long y, long w, long h, boolean rotated) {}

    private record ProtocolCutLine(boolean horizontal, long pos, long start, long end, int stage) {}

    private record ProtocolRemnant(long x, long y, long w, long h) {}

    private record ProtocolResponse(
            String schemaVersion,
            String status,
            long elapsedMs,
            long exploredNodes,
            int beamWidthReached,
            String message,
            List<ProtocolPlacedPiece> pieces,
            List<ProtocolCutLine> cuts,
            List<ProtocolRemnant> remnants
    ) {}
}
