package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.IncumbentStreamContext;
import com.example.cutdemotwo.algorithm.geometry.PolygonGeometry;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.CurtainConstraintPack;
import com.example.cutdemotwo.algorithm.nesting.constraints.GrainGroupRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.PatternRepeatRule;
import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Exclusion;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.FabricRule;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Point;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Shape;
import com.example.cutdemotwo.contracts.nesting.NestingResult.Placement;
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
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 自主可控 C++20 二维异形内核 {@code cutkernel-irregular} 的 Java 桥接适配层。
 * 负责将 {@link NestingProblem}、多边形外环/内孔、膨胀禁入区、离散旋转轮廓与窗帘工艺约束序列化为协议 JSON，
 * 通过 {@link IsolatedProcessRunner} 执行原生进程，并将输出位姿映射为原生保真轮廓。
 */
@Service
public class CutKernelIrregularEngine implements ICutSolverEngine, StripSearchCapable {
    private static final Logger log = LoggerFactory.getLogger(CutKernelIrregularEngine.class);
    private static final int DIAGNOSTIC_LOG_TAIL_BYTES = 4096;
    private static final double PROTOCOL_RESOLUTION_MM = 0.1;
    private static final ObjectMapper JSON = JsonMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();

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

        long acquireWaitMs = Math.max(2000L, Math.min(30_000L, problem.timeLimitSeconds() * 2000L));
        int poolLimit = CutKernelGuillotineEngine.effectiveMaxConcurrentProcesses(maxConcurrentProcesses);

        if (daemonEnabled && daemonPool != null) {
            int activeCount = CutKernelGuillotineEngine.incrementActiveProcesses();
            try {
                int threads = CutKernelGuillotineEngine.resolveThreads(activeCount);
                String inputJson = buildProtocolJson(problem, itemTypes, mode, threads);
                long timeLimitMs = nativeTimeLimitMs(problem.timeLimitSeconds());
                boolean streamIncumbents = IncumbentStreamContext.hasListener();
                String rawOutput = daemonPool.execute(
                        new CutKernelDaemonPool.DaemonRequest(
                                CutKernelDaemonPool.KernelKind.IRREGULAR,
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
                return parseResponse(rawOutput, problem, itemTypes);
            } catch (CutKernelDaemonPool.DaemonFallbackException fallback) {
                log.warn("cutkernel-irregular ({}) 常驻进程池回退至 -i/-o 一次性运行路径：{}", mode, fallback.getMessage());
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.error("cutkernel-irregular daemon execution error", e);
                return failure("FAILED", "自主异形内核执行异常: " + e.getMessage());
            } finally {
                CutKernelGuillotineEngine.decrementActiveProcesses();
            }
        }

        Semaphore semaphore = CutKernelGuillotineEngine.resolvePermitSemaphore(maxConcurrentProcesses, permitPoolRef);
        if (!CutKernelGuillotineEngine.acquirePermit(semaphore, acquireWaitMs)) {
            return failure("FAILED", "自主异形内核并发队列繁忙，等待超时；请稍后重试");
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
            String inputJson = buildProtocolJson(problem, itemTypes, mode, threads);
            Files.writeString(inputFile, inputJson, StandardCharsets.UTF_8);

            ProcessBuilder pb = new ProcessBuilder(CutKernelGuillotineEngine.buildNativeCommand(
                    solverPath, inputFile, outputFile, memoryLimitMb, System.getProperty("os.name", "")));
            pb.directory(tmpDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(solverLog.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(
                    pb, (problem.timeLimitSeconds() + 5L) * 1000L, IsolatedProcessRunner.DEFAULT_POLL_MILLIS, true);
            if (run.timedOut()) {
                logDiagnosticTail("cutkernel-irregular timed out", solverLog, -1);
                throw new IOException("自主异形内核求解超过时限，已终止；库存未变更");
            }
            int exitCode = run.exitCode();
            log.info("cutkernel-irregular ({}) finished with code {}", mode, exitCode);

            if (exitCode != 0 || !Files.isRegularFile(outputFile) || Files.size(outputFile) == 0L) {
                logDiagnosticTail("cutkernel-irregular failure", solverLog, exitCode);
                return failure("FAILED", exitCode == -1073741515
                        ? "自主异形内核缺少运行库（0xC0000135），请检查服务器 C++ 运行环境；库存未变更"
                        : "自主异形内核退出码 " + exitCode + "，未生成有效输出；请检查输入与运行环境");
            }

            String rawOutput = Files.readString(outputFile, StandardCharsets.UTF_8);
            return parseResponse(rawOutput, problem, itemTypes);
        } catch (CancellationException cancelled) {
            throw cancelled;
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
            return failure("FAILED", "自主异形内核执行异常: " + e.getMessage());
        } finally {
            CutKernelGuillotineEngine.decrementActiveProcesses();
            semaphore.release();
            IsolatedProcessRunner.deleteTempDirectory(tmpDir);
        }
    }

    static long nativeTimeLimitMs(int requestedSeconds) {
        double margin = Math.min(0.45, Math.max(0.18, requestedSeconds * 0.08));
        double budget = Math.max(0.35, requestedSeconds - margin);
        return Math.max(350L, Math.round(budget * 1000.0));
    }

    static String buildProtocolJson(NestingProblem problem, List<Part> itemTypes, String mode) {
        int threads = CutKernelGuillotineEngine.resolveThreads(
                Math.max(1, CutKernelGuillotineEngine.activeProcessCount()));
        return buildProtocolJson(problem, itemTypes, mode, threads);
    }

    static String buildProtocolJson(NestingProblem problem, List<Part> itemTypes, String mode, Integer threads) {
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
                : toProtocolPoints(PolygonGeometry.vertices(matShape));
        List<List<ProtocolPoint>> materialHoles = toProtocolRings(matShape.holes());

        String corner = problem.process().startCorner() == null ? "left-top" : problem.process().startCorner();
        boolean preferRight = corner.startsWith("right");
        boolean preferBottom = !"STRIP_COMPACT".equals(mode) && corner.endsWith("bottom");

        List<ProtocolExclusion> exclusions = new ArrayList<>(problem.material().exclusions().size());
        for (Exclusion d : problem.material().exclusions()) {
            var expanded = ContourGeometrySupport.expandExclusion(d);
            List<ProtocolPoint> outer = PolygonGeometry.vertices(expanded.shape()).stream()
                    .map(pt -> new ProtocolPoint(pt.x() + expanded.x(), pt.y() + expanded.y()))
                    .toList();
            exclusions.add(new ProtocolExclusion(d.id(), outer));
        }

        ConstraintPipeline pipeline = CurtainConstraintPack.forProblem(problem);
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

            List<Integer> allowedAngles = GrainGroupRule.normalizedGroupId(part) != null
                    ? GrainGroupRule.allowedAnglesForPart(problem, part)
                    : part.contourAngles();
            List<ProtocolOrientation> orientations = new ArrayList<>(allowedAngles.size());
            for (int rawAngle : allowedAngles) {
                int angleDeg = Math.floorMod(rawAngle, 360);
                Shape rotated = PolygonGeometry.rotate(part.shape(), angleDeg);
                double[] anchor = hasPattern
                        ? PatternRepeatRule.transformedAnchor(part, angleDeg)
                        : new double[]{0.0, 0.0};
                orientations.add(new ProtocolOrientation(
                        angleDeg,
                        rotated.width(),
                        rotated.height(),
                        toProtocolPoints(PolygonGeometry.vertices(rotated)),
                        toProtocolRings(rotated.holes()),
                        anchor[0],
                        anchor[1]
                ));
            }

            String orientationGroupId = (part.rule() != null && part.rule().grainGroupId() != null)
                    ? part.rule().grainGroupId().trim() : "";
            String kitGroupId = (part.rule() != null && part.rule().kitGroupId() != null)
                    ? part.rule().kitGroupId().trim() : "";
            int kitRatio = (part.rule() != null && part.rule().kitRatio() != null)
                    ? Math.max(1, part.rule().kitRatio()) : 1;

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
                    orientationGroupId,
                    kitGroupId,
                    kitRatio,
                    orientations
            ));
        }

        ConstraintPack pack = problem.constraintPack();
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
        double microJointMinEdgeMm = 0.0;
        boolean streamIncumbents = IncumbentStreamContext.hasListener();

        ProtocolRequest payload = new ProtocolRequest(
                "1",
                mode,
                nativeTimeLimitMs(problem.timeLimitSeconds()),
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
        return JSON.writeValueAsString(payload);
    }

    EngineResult parseResponse(String rawJson, NestingProblem problem, List<Part> itemTypes) throws IOException {
        ProtocolResponse resp = JSON.readValue(rawJson, ProtocolResponse.class);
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
        res.setMessage(formatResponseMessage(resp, problem));
        res.setSuggestedFeedLength(resp.usedLengthMm() != null && Double.isFinite(resp.usedLengthMm())
                ? Math.max(0.0, resp.usedLengthMm())
                : 0.0);
        res.setLeadInValidCount(resp.leadInValidCount());
        res.setLeadInBlockedCount(resp.leadInBlockedCount());
        res.setThermalHotspotCount(resp.thermalHotspotCount());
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

    private static List<ProtocolPoint> toProtocolPoints(List<Point> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        List<ProtocolPoint> out = new ArrayList<>(points.size());
        for (Point pt : points) {
            out.add(new ProtocolPoint(pt.x(), pt.y()));
        }
        return out;
    }

    private static List<List<ProtocolPoint>> toProtocolRings(List<List<Point>> rings) {
        if (rings == null || rings.isEmpty()) {
            return List.of();
        }
        List<List<ProtocolPoint>> out = new ArrayList<>(rings.size());
        for (List<Point> ring : rings) {
            if (ring != null && !ring.isEmpty()) {
                out.add(toProtocolPoints(ring));
            }
        }
        return out;
    }

    private static EngineResult failure(String status, String message) {
        EngineResult err = new EngineResult();
        err.setSuccess(false);
        err.setFailureStatus(status);
        err.setMessage(message);
        return err;
    }

    private static void logDiagnosticTail(String summary, Path solverLog, int exitCode) {
        String tail = PackingSolverService.readLogTail(solverLog, DIAGNOSTIC_LOG_TAIL_BYTES);
        if (!tail.isEmpty()) {
            log.warn("{} (code={} / 0x{})，solver.log 尾部 4KB：\n{}", summary, exitCode, Integer.toHexString(exitCode), tail);
        } else {
            log.warn("{} (code={} / 0x{})，solver.log 为空或不可读", summary, exitCode, Integer.toHexString(exitCode));
        }
    }

    private static String formatResponseMessage(ProtocolResponse resp, NestingProblem problem) {
        ConstraintPack pack = problem != null ? problem.constraintPack() : null;
        boolean laserEnabled = pack != null && (pack.leadInMm() > 0.0 || pack.thermalSpreadRadiusMm() > 0.0);
        boolean hasLaserStats = resp.leadInValidCount() != null
                || resp.leadInBlockedCount() != null
                || resp.thermalHotspotCount() != null;
        String base = resp.message() != null ? resp.message().trim() : "";
        if (!laserEnabled || !hasLaserStats) {
            return resp.message();
        }
        String laserSummary = String.format(
                "激光原语[引入线有效=%d, 受阻=%d, 热聚簇=%d]",
                resp.leadInValidCount() != null ? resp.leadInValidCount() : 0,
                resp.leadInBlockedCount() != null ? resp.leadInBlockedCount() : 0,
                resp.thermalHotspotCount() != null ? resp.thermalHotspotCount() : 0
        );
        return base.isEmpty() ? laserSummary : (base + "；" + laserSummary);
    }

    private record ProtocolPoint(double x, double y) {}

    private record ProtocolExclusion(int id, List<ProtocolPoint> outer) {}

    private record ProtocolOrientation(
            int angleDeg,
            double width,
            double height,
            List<ProtocolPoint> outer,
            List<List<ProtocolPoint>> holes,
            double anchorX,
            double anchorY
    ) {}

    private record ProtocolItemType(
            int typeId,
            int qty,
            double netArea,
            double minX,
            double maxX,
            boolean useExplicitHardDefects,
            List<Integer> hardDefectIds,
            boolean patternMatchX,
            boolean patternMatchY,
            double patternPeriodX,
            double patternPeriodY,
            double patternPhaseX,
            double patternPhaseY,
            double patternTolerance,
            String orientationGroupId,
            String kitGroupId,
            int kitRatio,
            List<ProtocolOrientation> orientations
    ) {}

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

    private record ProtocolPlacement(int typeId, double x, double y, int angleDeg) {}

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
