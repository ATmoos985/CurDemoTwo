package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.geometry.PolygonGeometry;
import com.example.cutdemotwo.algorithm.nesting.CutKernelIrregularMultiBinCodec.ProtocolExclusion;
import com.example.cutdemotwo.algorithm.nesting.CutKernelIrregularMultiBinCodec.ProtocolItemType;
import com.example.cutdemotwo.algorithm.nesting.CutKernelIrregularMultiBinCodec.ProtocolOrientation;
import com.example.cutdemotwo.algorithm.nesting.CutKernelIrregularMultiBinCodec.ProtocolPlacement;
import com.example.cutdemotwo.algorithm.nesting.CutKernelIrregularMultiBinCodec.ProtocolPoint;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.GrainGroupRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;
import com.example.cutdemotwo.algorithm.nesting.constraints.PatternRepeatRule;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.MultiBinProblem;
import com.example.cutdemotwo.contracts.nesting.MultiBinResult;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Exclusion;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.FabricRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.nesting.NestingResult.Placement;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 自主可控 C++20 二维异形内核 {@code cutkernel-irregular} 的 Java 桥接适配层。
 * 负责将 {@link NestingProblem}、多边形外环/内孔、膨胀禁入区、离散旋转轮廓与窗帘工艺约束序列化为协议 JSON，
 * 通过 {@link IsolatedProcessRunner} / {@link CutKernelDaemonPool} 执行原生进程，并将输出位姿映射为原生保真轮廓；
 * 多板联合排料协议编解码委托 {@link CutKernelIrregularMultiBinCodec} 处理。
 */
@Service
public class CutKernelIrregularEngine implements ICutSolverEngine, StripSearchCapable {
    private static final Logger log = LoggerFactory.getLogger(CutKernelIrregularEngine.class);
    private static final int DIAGNOSTIC_LOG_TAIL_BYTES = 4096;
    private static final double PROTOCOL_RESOLUTION_MM = 0.1;

    @Value("${cutkernel.irregular.executable.path:data/solver/cutkernel_irregular.exe}")
    private String solverPath = "data/solver/cutkernel_irregular.exe";

    @Value("${cutkernel.irregular.memory-limit-mb:${cutkernel.memory-limit-mb:512}}")
    private int memoryLimitMb = 512;

    @Value("${cutkernel.irregular.max-concurrent-processes:${cutkernel.max-concurrent-processes:0}}")
    private int maxConcurrentProcesses = 0;

    @Value("${cutkernel.daemon.enabled:true}")
    private boolean daemonEnabled = true;

    private final AtomicReference<CutKernelGuillotineEngine.PermitPool> permitPoolRef = new AtomicReference<>();
    private final CutKernelDaemonPool daemonPool;

    @Autowired
    public CutKernelIrregularEngine(CutKernelDaemonPool daemonPool) {
        this.daemonPool = daemonPool != null ? daemonPool : new CutKernelDaemonPool();
    }

    public CutKernelIrregularEngine() {
        this(new CutKernelDaemonPool());
    }

    CutKernelDaemonPool daemonPool() {
        return daemonPool;
    }

    @Override
    public String getEngineType() {
        return "cutkernel-irregular";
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
    public void warmUpAsync() {
        if (daemonEnabled && daemonPool != null && isAvailable()) {
            daemonPool.prewarmAsync(
                    CutKernelDaemonPool.KernelKind.IRREGULAR,
                    solverPath,
                    memoryLimitMb,
                    Math.min(3, CutKernelGuillotineEngine.effectiveMaxConcurrentProcesses(maxConcurrentProcesses))
            );
        }
    }

    @Override
    public EngineCapabilities capabilities() {
        return new EngineCapabilities(
                getEngineType(),
                "1",
                List.of("RECTANGLE", "POLYGON"),
                List.of("CONTOUR"),
                List.of("MAXIMIZE_PIECE_AREA"),
                PROTOCOL_RESOLUTION_MM,
                isAvailable()
        );
    }

    @Override
    public EngineResult solve(NestingProblem problem) {
        return solveWithMode(problem, "KNAPSACK");
    }

    /** 固定门幅下开放带状缩长试算入口，供 {@code MarkerOptimization} STRIP_SEARCH 调用。 */
    @Override
    public EngineResult solveStripCandidate(NestingProblem problem) {
        return solveWithMode(problem, "STRIP_COMPACT");
    }

    /** 原生多板/多卷联合异形求解入口（优先复用 --daemon 常驻进程池，失败安全降级至 -i/-o）。 */
    public Optional<MultiBinResult> solveMultiBin(MultiBinProblem problem) {
        ComputationCancellation.check();
        if (!isAvailable() || problem == null || problem.process() == null) {
            return Optional.empty();
        }
        String mode = problem.process().mode();
        if (mode != null && !mode.isBlank()
                && !"CONTOUR".equalsIgnoreCase(mode) && !"KNAPSACK".equalsIgnoreCase(mode)) {
            return Optional.empty();
        }
        List<MultiBinProblem.BinInput> bins = CutKernelIrregularMultiBinCodec.filterValidBins(problem);
        List<Part> itemTypes = CutKernelIrregularMultiBinCodec.filterValidParts(problem);
        if (bins.isEmpty() || itemTypes.isEmpty()) {
            return Optional.empty();
        }

        int timeLimitSec = Math.max(1, problem.timeLimitSeconds() > 0 ? problem.timeLimitSeconds() : 3);
        try {
            String rawOutput = executeNativeJson(
                    (threads, budgetMs) -> CutKernelIrregularMultiBinCodec.buildProtocolJson(problem, bins, itemTypes, threads),
                    timeLimitSec,
                    false,
                    "MULTI_BIN"
            );
            return Optional.of(CutKernelIrregularMultiBinCodec.parseResponse(
                    rawOutput, problem, bins, itemTypes, getEngineType()));
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (NativeExecException execErr) {
            return Optional.of(MultiBinResult.failure("FAILED", execErr.getMessage(), getEngineType(), 0L));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("cutkernel-irregular multi-bin execution error", e);
            return Optional.of(MultiBinResult.failure(
                    "FAILED", "自主异形多板内核执行异常: " + e.getMessage(), getEngineType(), 0L));
        }
    }

    private EngineResult solveWithMode(NestingProblem problem, String mode) {
        ComputationCancellation.check();
        if (!isAvailable()) {
            return failure("UNAVAILABLE", "自主异形内核可执行文件缺失或不可执行");
        }
        if (problem == null || problem.material() == null || problem.material().shape() == null
                || problem.width() <= 0 || problem.height() <= 0) {
            return failure("FAILED", "材料轮廓或尺寸无效");
        }

        List<Part> itemTypes = problem.parts().stream()
                .filter(p -> p != null && p.quantity() > 0)
                .toList();
        if (itemTypes.isEmpty()) {
            EngineResult empty = new EngineResult();
            empty.setSuccess(true);
            empty.setPlacements(List.of());
            return empty;
        }

        try {
            String rawOutput = executeNativeJson(
                    (threads, budgetMs) -> buildProtocolJson(problem, itemTypes, mode, threads, budgetMs),
                    problem.timeLimitSeconds(),
                    IncumbentStreamContext.hasListener(),
                    mode
            );
            return parseResponse(rawOutput, problem, itemTypes);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (NativeExecException execErr) {
            return failure("FAILED", execErr.getMessage());
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("cutkernel-irregular execution error", e);
            return failure("FAILED", "自主异形内核执行异常: " + e.getMessage());
        }
    }

    private String executeNativeJson(
            CutKernelGuillotineEngine.ProtocolJsonBuilder jsonBuilder,
            int timeLimitSeconds,
            boolean streamIncumbents,
            String modeTag
    ) throws IOException, NativeExecException {
        long acquireWaitMs = Math.max(2000L, Math.min(30_000L, timeLimitSeconds * 2000L));
        int poolLimit = CutKernelGuillotineEngine.effectiveMaxConcurrentProcesses(maxConcurrentProcesses);

        if (daemonEnabled && daemonPool != null) {
            int activeCount = CutKernelGuillotineEngine.incrementActiveProcesses();
            try {
                int threads = CutKernelGuillotineEngine.resolveThreads(activeCount);
                long timeLimitMs = nativeTimeLimitMs(timeLimitSeconds);
                return daemonPool.execute(
                        new CutKernelDaemonPool.DaemonRequest(
                                CutKernelDaemonPool.KernelKind.IRREGULAR,
                                solverPath,
                                memoryLimitMb,
                                poolLimit,
                                acquireWaitMs,
                                "",
                                timeLimitMs,
                                streamIncumbents
                        ),
                        remainingMs -> {
                            try {
                                return jsonBuilder.build(threads, remainingMs);
                            } catch (IOException e) {
                                throw new java.io.UncheckedIOException(e);
                            }
                        },
                        streamIncumbents ? IncumbentStreamContext.current() : null
                );
            } catch (java.io.UncheckedIOException ioWrap) {
                throw ioWrap.getCause();
            } catch (CutKernelDaemonPool.DaemonFallbackException fallback) {
                log.warn("cutkernel-irregular ({}) 常驻进程池回退至 -i/-o 一次性运行路径：{}", modeTag, fallback.getMessage());
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.error("cutkernel-irregular daemon execution error", e);
                throw new NativeExecException("自主异形内核执行异常: " + e.getMessage());
            } finally {
                CutKernelGuillotineEngine.decrementActiveProcesses();
            }
        }

        Semaphore semaphore = CutKernelGuillotineEngine.resolvePermitSemaphore(maxConcurrentProcesses, permitPoolRef);
        if (!CutKernelGuillotineEngine.acquirePermit(semaphore, acquireWaitMs)) {
            throw new NativeExecException("自主异形内核并发队列繁忙，等待超时；请稍后重试");
        }

        int activeCount = CutKernelGuillotineEngine.incrementActiveProcesses();
        Path tmpDir = null;
        Path solverLog = null;
        try {
            tmpDir = Files.createTempDirectory("ck_irregular_").toAbsolutePath();
            solverLog = tmpDir.resolve("solver.log");
            Path inputFile = tmpDir.resolve("input.json");
            Path outputFile = tmpDir.resolve("output.json");

            int threads = CutKernelGuillotineEngine.resolveThreads(activeCount);
            String inputJson = jsonBuilder.build(threads, nativeTimeLimitMs(timeLimitSeconds));
            Files.writeString(inputFile, inputJson, StandardCharsets.UTF_8);

            ProcessBuilder pb = new ProcessBuilder(CutKernelGuillotineEngine.buildNativeCommand(
                    solverPath, inputFile, outputFile, memoryLimitMb, System.getProperty("os.name", "")));
            pb.directory(tmpDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(solverLog.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(
                    pb, (timeLimitSeconds + 5L) * 1000L, IsolatedProcessRunner.DEFAULT_POLL_MILLIS, true);
            if (run.timedOut()) {
                logDiagnosticTail("cutkernel-irregular timed out", solverLog, -1);
                throw new NativeExecException("自主异形内核求解超过时限，已终止；库存未变更");
            }
            int exitCode = run.exitCode();
            log.info("cutkernel-irregular ({}) finished with code {}", modeTag, exitCode);

            if (exitCode != 0 || !Files.isRegularFile(outputFile) || Files.size(outputFile) == 0L) {
                logDiagnosticTail("cutkernel-irregular failure", solverLog, exitCode);
                throw new NativeExecException(exitCode == -1073741515
                        ? "自主异形内核缺少运行库（0xC0000135），请检查服务器 C++ 运行环境；库存未变更"
                        : "自主异形内核退出码 " + exitCode + "，未生成有效输出；请检查输入与运行环境");
            }

            return Files.readString(outputFile, StandardCharsets.UTF_8);
        } catch (CancellationException | NativeExecException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String tail = PackingSolverService.readLogTail(solverLog, DIAGNOSTIC_LOG_TAIL_BYTES);
            if (!tail.isEmpty()) {
                log.error("cutkernel-irregular error, solver.log 尾部 4KB：\n{}", tail, e);
            } else {
                log.error("cutkernel-irregular execution error", e);
            }
            throw new NativeExecException("自主异形内核执行异常: " + e.getMessage());
        } finally {
            CutKernelGuillotineEngine.decrementActiveProcesses();
            semaphore.release();
            IsolatedProcessRunner.deleteTempDirectory(tmpDir);
        }
    }

    static long nativeTimeLimitMs(int requestedSeconds) {
        if (requestedSeconds <= 1) {
            return 650L;
        }
        double margin = Math.min(1.0, Math.max(0.55, requestedSeconds * 0.15));
        double budget = Math.max(0.50, requestedSeconds - margin);
        return Math.max(500L, Math.round(budget * 1000.0));
    }

    static String buildProtocolJson(NestingProblem problem, List<Part> itemTypes, String mode) {
        int threads = CutKernelGuillotineEngine.resolveThreads(
                Math.max(1, CutKernelGuillotineEngine.activeProcessCount()));
        return buildProtocolJson(problem, itemTypes, mode, threads);
    }

    static String buildProtocolJson(NestingProblem problem, List<Part> itemTypes, String mode, Integer threads) {
        return buildProtocolJson(problem, itemTypes, mode, threads, nativeTimeLimitMs(problem.timeLimitSeconds()));
    }

    static String buildProtocolJson(
            NestingProblem problem,
            List<Part> itemTypes,
            String mode,
            Integer threads,
            long nativeBudgetMs
    ) {
        Shape matShape = problem.material().shape();
        double matW = problem.width();
        double matH = problem.height();
        List<ProtocolPoint> materialOuter = "RECTANGLE".equals(matShape.type())
                ? List.of(
                        new ProtocolPoint(0.0, 0.0),
                        new ProtocolPoint(matW, 0.0),
                        new ProtocolPoint(matW, matH),
                        new ProtocolPoint(0.0, matH)
                )
                : CutKernelIrregularMultiBinCodec.toProtocolPoints(PolygonGeometry.vertices(matShape));
        List<List<ProtocolPoint>> materialHoles = CutKernelIrregularMultiBinCodec.toProtocolRings(matShape.holes());

        String corner = problem.process().startCorner() == null ? "left-top" : problem.process().startCorner();
        boolean preferRight = corner.startsWith("right");
        boolean preferBottom = !"STRIP_COMPACT".equals(mode) && corner.endsWith("bottom");

        List<ProtocolExclusion> exclusions = CutKernelIrregularMultiBinCodec.buildExclusions(problem.material().exclusions());

        ConstraintPipeline pipeline = IndustryConstraintPackRegistry.forProblem(problem);
        ConstraintPack pack = problem.constraintPack();
        FabricRule fabricRule = problem.material().fabricRule();
        boolean useExplicitHardDefects = !pipeline.isNoop();

        List<ProtocolItemType> specs = new ArrayList<>(itemTypes.size());
        for (int type = 0; type < itemTypes.size(); type++) {
            Part part = itemTypes.get(type);
            double minX = 0.0;
            double maxX = matW;
            if (!pipeline.isNoop()) {
                double[] clipped = pipeline.clipXBounds(problem, part, 0.0, matW);
                minX = clipped[0];
                maxX = clipped[1];
            }

            List<Integer> hardDefectIds = List.of();
            if (useExplicitHardDefects) {
                hardDefectIds = pipeline.hardExclusionsFor(problem, part).stream()
                        .map(Exclusion::id)
                        .toList();
            }

            boolean patternMatchX = !pipeline.isNoop() && PatternRepeatRule.requiresPatternMatchX(problem, part);
            boolean patternMatchY = !pipeline.isNoop() && PatternRepeatRule.requiresPatternMatchY(problem, part);
            boolean hasPattern = patternMatchX || patternMatchY;
            double patternPeriodX = (patternMatchX && fabricRule != null && fabricRule.repeatXMm() != null)
                    ? fabricRule.repeatXMm() : 0.0;
            double patternPeriodY = (patternMatchY && fabricRule != null && fabricRule.repeatYMm() != null)
                    ? fabricRule.repeatYMm() : 0.0;
            double patternPhaseX = (patternMatchX && fabricRule != null && fabricRule.phaseXMm() != null)
                    ? fabricRule.phaseXMm() : 0.0;
            double patternPhaseY = (patternMatchY && fabricRule != null && fabricRule.phaseYMm() != null)
                    ? fabricRule.phaseYMm() : 0.0;
            double patternTolerance = PatternRepeatRule.toleranceMm(part);

            List<Integer> allowedAngles = CutKernelMultiBinCodec.isGrainLocked(pack, part)
                    ? List.of(0)
                    : (GrainGroupRule.normalizedGroupId(part) != null
                            ? GrainGroupRule.allowedAnglesForPart(problem, part)
                            : part.contourAngles());
            List<ProtocolOrientation> orientations = CutKernelIrregularMultiBinCodec.buildOrientations(
                    part, allowedAngles, hasPattern);

            specs.add(new ProtocolItemType(
                    type,
                    part.quantity(),
                    PolygonGeometry.area(part.shape()),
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
                    patternTolerance,
                    CutKernelMultiBinCodec.grainGroupId(part),
                    CutKernelMultiBinCodec.kitGroupId(part),
                    CutKernelMultiBinCodec.kitRatio(part),
                    orientations
            ));
        }

        double trimLeft = pack != null ? Math.max(0.0, pack.trimLeftMm()) : 0.0;
        double trimRight = pack != null ? Math.max(0.0, pack.trimRightMm()) : 0.0;
        double trimTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double trimBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;
        double commonEdgeBonus = pack != null ? Math.max(0.0, pack.commonEdgeBonus()) : 0.0;
        long stagnationMs = pack != null ? Math.max(0L, pack.stagnationMs()) : 0L;
        double leadInMm = pack != null && Double.isFinite(pack.leadInMm()) ? Math.max(0.0, pack.leadInMm()) : 0.0;
        double thermalSpreadRadiusMm = pack != null && Double.isFinite(pack.thermalSpreadRadiusMm())
                ? Math.max(0.0, pack.thermalSpreadRadiusMm()) : 0.0;
        double thermalPenaltyWeight = thermalSpreadRadiusMm > 0.0 ? 1.0 : 0.0;
        double microJointMinEdgeMm = pack != null && Double.isFinite(pack.microJointMinEdgeMm())
                ? Math.max(0.0, pack.microJointMinEdgeMm()) : 0.0;
        boolean streamIncumbents = IncumbentStreamContext.hasListener();

        ProtocolRequest payload = new ProtocolRequest(
                "1",
                mode,
                Math.max(150L, nativeBudgetMs),
                threads,
                streamIncumbents,
                stagnationMs,
                matW,
                matH,
                materialOuter,
                materialHoles,
                trimLeft,
                trimRight,
                trimTop,
                trimBottom,
                Math.max(0.0, problem.process().pieceGap()),
                Math.max(0.0, problem.process().kerf()),
                commonEdgeBonus,
                preferRight,
                preferBottom,
                exclusions,
                specs,
                leadInMm,
                thermalSpreadRadiusMm,
                thermalPenaltyWeight,
                microJointMinEdgeMm
        );
        return CutKernelIrregularMultiBinCodec.JSON.writeValueAsString(payload);
    }

    EngineResult parseResponse(String rawJson, NestingProblem problem, List<Part> itemTypes) throws IOException {
        ProtocolResponse resp = CutKernelIrregularMultiBinCodec.JSON.readValue(rawJson, ProtocolResponse.class);
        if (resp == null) {
            throw new IOException("自主异形内核返回空响应");
        }
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            return failure("FAILED", resp.message() != null && !resp.message().isBlank()
                    ? resp.message()
                    : "未知内核返回状态: " + status);
        }
        if ("NO_SOLUTION".equals(status) && resp.message() != null && resp.message().startsWith("Protocol error")) {
            return failure("FAILED", resp.message());
        }

        EngineResult res = new EngineResult();
        res.setSuccess(true);
        ConstraintPack pack = problem != null ? problem.constraintPack() : null;
        boolean hasLaserStats = resp.leadInValidCount() != null
                || resp.leadInBlockedCount() != null
                || resp.thermalHotspotCount() != null;
        boolean laserEnabled = pack != null && (pack.leadInMm() > 0.0 || pack.thermalSpreadRadiusMm() > 0.0);
        boolean hasPositiveLaserStats = (resp.leadInValidCount() != null && resp.leadInValidCount() > 0)
                || (resp.leadInBlockedCount() != null && resp.leadInBlockedCount() > 0)
                || (resp.thermalHotspotCount() != null && resp.thermalHotspotCount() > 0);
        boolean includeLaserStats = (laserEnabled && hasLaserStats) || hasPositiveLaserStats;
        res.setMessage(CutKernelIrregularMultiBinCodec.formatLaserSummary(
                resp.message(),
                pack,
                includeLaserStats,
                resp.leadInValidCount(),
                resp.leadInBlockedCount(),
                resp.thermalHotspotCount()
        ));
        res.setSuggestedFeedLength(resp.usedLengthMm() != null && Double.isFinite(resp.usedLengthMm())
                ? Math.max(0.0, resp.usedLengthMm())
                : 0.0);
        if (includeLaserStats) {
            res.setLeadInValidCount(resp.leadInValidCount());
            res.setLeadInBlockedCount(resp.leadInBlockedCount());
            res.setThermalHotspotCount(resp.thermalHotspotCount());
        }
        if (resp.placements() == null || resp.placements().isEmpty()) {
            return res;
        }

        Map<Long, Shape> rotatedCache = new HashMap<>();
        List<Placement> placements = new ArrayList<>(resp.placements().size());
        int nextId = 1;
        for (ProtocolPlacement p : resp.placements()) {
            if (p == null || p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                throw new IOException("自主异形内核返回了未知裁片类型: " + (p == null ? "null" : p.typeId()));
            }
            if (!Double.isFinite(p.x()) || !Double.isFinite(p.y())) {
                throw new IOException("自主异形内核返回了无效坐标");
            }
            Part part = itemTypes.get(p.typeId());
            int angleDeg = Math.floorMod(p.angleDeg(), 360);
            long cacheKey = (((long) p.typeId()) << 32) | (angleDeg & 0xFFFFFFFFL);
            Shape rotatedShape = rotatedCache.computeIfAbsent(cacheKey, k -> PolygonGeometry.rotate(part.shape(), angleDeg));
            double px = (p.x() >= -1e-9 && p.x() < 0.0) ? 0.0 : p.x();
            double py = (p.y() >= -1e-9 && p.y() < 0.0) ? 0.0 : p.y();
            placements.add(new Placement(
                    nextId++,
                    part.id(),
                    part.name(),
                    px,
                    py,
                    rotatedShape,
                    angleDeg
            ));
        }

        res.setPlacements(placements);
        return res;
    }

    private static EngineResult failure(String status, String message) {
        EngineResult err = new EngineResult();
        err.setSuccess(false);
        err.setFailureStatus(status);
        err.setMessage(message);
        return err;
    }

    private static final class NativeExecException extends Exception {
        NativeExecException(String message) {
            super(message);
        }
    }

    private static void logDiagnosticTail(String summary, Path solverLog, int exitCode) {
        String tail = PackingSolverService.readLogTail(solverLog, DIAGNOSTIC_LOG_TAIL_BYTES);
        if (!tail.isEmpty()) {
            log.warn("{} (code={} / 0x{})，solver.log 尾部 4KB：\n{}", summary, exitCode, Integer.toHexString(exitCode), tail);
        } else {
            log.warn("{} (code={} / 0x{})，solver.log 为空或不可读", summary, exitCode, Integer.toHexString(exitCode));
        }
    }

    private record ProtocolRequest(
            String schemaVersion,
            String mode,
            long timeLimitMs,
            Integer threads,
            boolean streamIncumbents,
            long stagnationMs,
            double materialWidth,
            double materialHeight,
            List<ProtocolPoint> materialOuter,
            List<List<ProtocolPoint>> materialHoles,
            double trimLeft,
            double trimRight,
            double trimTop,
            double trimBottom,
            double pieceGap,
            double kerf,
            double commonEdgeBonus,
            boolean preferRight,
            boolean preferBottom,
            List<ProtocolExclusion> exclusions,
            List<ProtocolItemType> itemTypes,
            double leadInMm,
            double thermalSpreadRadiusMm,
            double thermalPenaltyWeight,
            double microJointMinEdgeMm
    ) {}

    private record ProtocolResponse(
            String schemaVersion,
            String status,
            Long elapsedMs,
            Long exploredStates,
            Integer sanitizedPartsCount,
            Double usedLengthMm,
            String message,
            List<ProtocolPlacement> placements,
            Integer leadInValidCount,
            Integer leadInBlockedCount,
            Integer thermalHotspotCount
    ) {}
}
