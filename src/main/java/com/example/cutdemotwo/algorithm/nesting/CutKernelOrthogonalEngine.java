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
import java.util.concurrent.atomic.AtomicReference;

/**
 * 自主可控 C++20 二维非通切正交矩形求解内核 {@code cutkernel-orthogonal} 的 Java 桥接适配层。
 * 复用 {@code cutkernel_guillotine} 可执行文件与 {@link CutKernelDaemonPool}，通过 {@code nonGuillotine=true}
 * 启用 Reduced Raster Points + MaxRects + 精确回溯 + LNS 非通切正交排料，支持单板与多板联合求解。
 */
@Service
public class CutKernelOrthogonalEngine implements ICutSolverEngine {
    private static final Logger log = LoggerFactory.getLogger(CutKernelOrthogonalEngine.class);
    private static final int UNITS_PER_MM = CutKernelMultiBinCodec.UNITS_PER_MM;

    @Value("${cutkernel.guillotine.executable.path:data/solver/cutkernel_guillotine.exe}")
    private String solverPath = "data/solver/cutkernel_guillotine.exe";

    @Value("${cutkernel.guillotine.memory-limit-mb:${cutkernel.memory-limit-mb:512}}")
    private int memoryLimitMb = 512;

    @Value("${cutkernel.guillotine.max-concurrent-processes:${cutkernel.max-concurrent-processes:0}}")
    private int maxConcurrentProcesses = 0;

    @Value("${cutkernel.daemon.enabled:true}")
    private boolean daemonEnabled = true;

    private final AtomicReference<CutKernelGuillotineEngine.PermitPool> permitPoolRef = new AtomicReference<>();
    private final ToolpathOptimizerService toolpathOptimizerService;
    private final CutKernelDaemonPool daemonPool;

    @Autowired
    public CutKernelOrthogonalEngine(
            ToolpathOptimizerService toolpathOptimizerService,
            CutKernelDaemonPool daemonPool) {
        this.toolpathOptimizerService = toolpathOptimizerService != null ? toolpathOptimizerService : new ToolpathOptimizerService();
        this.daemonPool = daemonPool != null ? daemonPool : new CutKernelDaemonPool();
    }

    public CutKernelOrthogonalEngine() {
        this(new ToolpathOptimizerService(), new CutKernelDaemonPool());
    }

    @Override
    public String getEngineType() {
        return "cutkernel-orthogonal";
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
                List.of("ORTHOGONAL"),
                List.of("MAXIMIZE_PIECE_AREA"),
                1.0 / UNITS_PER_MM,
                isAvailable()
        );
    }

    @Override
    public EngineResult solve(NestingProblem req) {
        ComputationCancellation.check();
        if (!isAvailable()) {
            return failedResult("UNAVAILABLE", "自主非通切正交内核可执行文件缺失或不可执行");
        }
        CoordinateFrame frame = CoordinateFrame.of(req);
        if (frame.width() <= 0 || frame.height() <= 0 || frame.activeLength() <= 0) {
            return failedResult("FAILED", "材料幅宽或修边后有效长度无效");
        }
        List<NestingProblem.Part> itemTypes = req.parts().stream()
                .filter(p -> p != null && p.quantity() > 0)
                .toList();
        long totalQty = itemTypes.stream().mapToLong(NestingProblem.Part::quantity).sum();
        try {
            String rawOutput = executeNativeJson(
                    (threads, budgetMs) -> buildProtocolJson(
                            req, itemTypes, totalQty <= 20L ? 1 : threads, budgetMs),
                    req.timeLimitSeconds(),
                    CutKernelGuillotineEngine.nativeTimeLimitMs(req.timeLimitSeconds(), totalQty),
                    false);
            return parseResponse(rawOutput, req, itemTypes);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("cutkernel-orthogonal execution error", e);
            return failedResult("FAILED", "自主正交内核执行异常: " + e.getMessage());
        }
    }

    public Optional<MultiBinResult> solveMultiBin(MultiBinProblem problem) {
        ComputationCancellation.check();
        if (!isAvailable() || problem == null || problem.process() == null) {
            return Optional.empty();
        }
        String mode = problem.process().mode();
        if (mode != null && !mode.isBlank() && !"ORTHOGONAL".equalsIgnoreCase(mode)) {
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
                    (threads, budgetMs) -> CutKernelMultiBinCodec.buildProtocolJson(
                            problem, bins, itemTypes, totalQty <= 20L ? 1 : threads, true),
                    timeLimitSec,
                    CutKernelGuillotineEngine.nativeTimeLimitMs(timeLimitSec, totalQty),
                    false);
            return Optional.of(CutKernelMultiBinCodec.parseResponse(rawOutput, problem, bins, itemTypes, getEngineType()));
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("cutkernel-orthogonal multi-bin execution error", e);
            return Optional.of(MultiBinResult.failure("FAILED", "自主正交多板内核执行异常: " + e.getMessage(), getEngineType(), 0L));
        }
    }

    private String executeNativeJson(
            CutKernelGuillotineEngine.ProtocolJsonBuilder jsonBuilder,
            int timeLimitSeconds,
            long initialNativeBudgetMs,
            boolean streamIncumbents
    ) throws IOException {
        long acquireWaitMs = Math.max(2000L, Math.min(30_000L, timeLimitSeconds * 2000L));
        int poolLimit = CutKernelGuillotineEngine.effectiveMaxConcurrentProcesses(maxConcurrentProcesses);

        if (daemonEnabled && daemonPool != null) {
            int activeCount = CutKernelGuillotineEngine.incrementActiveProcesses();
            try {
                int threads = CutKernelGuillotineEngine.resolveThreads(activeCount);
                return daemonPool.execute(
                        new CutKernelDaemonPool.DaemonRequest(
                                CutKernelDaemonPool.KernelKind.GUILLOTINE,
                                solverPath, memoryLimitMb, poolLimit, acquireWaitMs,
                                "", initialNativeBudgetMs, streamIncumbents),
                        remainingMs -> {
                            try {
                                return jsonBuilder.build(threads, remainingMs);
                            } catch (IOException e) {
                                throw new java.io.UncheckedIOException(e);
                            }
                        },
                        streamIncumbents ? IncumbentStreamContext.current() : null);
            } catch (java.io.UncheckedIOException ioWrap) {
                throw ioWrap.getCause();
            } catch (CutKernelDaemonPool.DaemonFallbackException fallback) {
                log.warn("cutkernel-orthogonal 常驻进程池回退至 -i/-o 运行路径：{}", fallback.getMessage());
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IOException("自主正交内核执行异常: " + e.getMessage(), e);
            } finally {
                CutKernelGuillotineEngine.decrementActiveProcesses();
            }
        }

        Semaphore semaphore = CutKernelGuillotineEngine.resolvePermitSemaphore(maxConcurrentProcesses, permitPoolRef);
        if (!CutKernelGuillotineEngine.acquirePermit(semaphore, acquireWaitMs)) {
            throw new IOException("自主正交内核并发队列繁忙，等待超时；请稍后重试");
        }
        int activeCount = CutKernelGuillotineEngine.incrementActiveProcesses();
        Path tmpDir = null;
        try {
            tmpDir = Files.createTempDirectory("ck_orthogonal_");
            Path solverLog = tmpDir.resolve("solver.log");
            Path inputFile = tmpDir.resolve("input.json");
            Path outputFile = tmpDir.resolve("output.json");
            int threads = CutKernelGuillotineEngine.resolveThreads(activeCount);
            Files.writeString(inputFile, jsonBuilder.build(threads, initialNativeBudgetMs), StandardCharsets.UTF_8);

            ProcessBuilder pb = new ProcessBuilder(CutKernelGuillotineEngine.buildNativeCommand(
                    solverPath, inputFile, outputFile, memoryLimitMb, System.getProperty("os.name", "")));
            pb.redirectErrorStream(true);
            pb.redirectOutput(solverLog.toFile());

            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(
                    pb, (timeLimitSeconds + 5L) * 1000L, IsolatedProcessRunner.DEFAULT_POLL_MILLIS, true);
            if (run.timedOut()) {
                throw new IOException("自主正交内核求解超过时限，已终止；库存未变更");
            }
            if (run.exitCode() != 0 || !Files.isRegularFile(outputFile) || Files.size(outputFile) == 0L) {
                throw new IOException("自主正交内核退出码 " + run.exitCode() + "，未生成有效输出");
            }
            return Files.readString(outputFile, StandardCharsets.UTF_8);
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("自主正交内核执行异常: " + ex.getMessage(), ex);
        } finally {
            CutKernelGuillotineEngine.decrementActiveProcesses();
            semaphore.release();
            IsolatedProcessRunner.deleteTempDirectory(tmpDir);
        }
    }

    static String buildProtocolJson(NestingProblem req, List<NestingProblem.Part> itemTypes, Integer threads) {
        return buildProtocolJson(req, itemTypes, threads, CutKernelGuillotineEngine.nativeTimeLimitMs(req.timeLimitSeconds()));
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
                false, pack != null ? Math.max(0L, pack.stagnationMs()) : 0L,
                rollWUnits, rollHUnits, horizontalFirst, true, req.material().continuesAfterRegion(),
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
                null,
                CutKernelMultiBinCodec.nativeUnits(Math.max(0.0, req.process().minReusableWidth())),
                CutKernelMultiBinCodec.nativeUnits(Math.max(0.0, req.process().minReusableHeight())),
                defectBoxes, itemSpecs);
        return CutKernelMultiBinCodec.JSON.writeValueAsString(payload);
    }

    EngineResult parseResponse(String rawJson, NestingProblem req, List<NestingProblem.Part> itemTypes) throws IOException {
        ProtocolResponse resp = CutKernelMultiBinCodec.JSON.readValue(rawJson, ProtocolResponse.class);
        if (resp == null) {
            throw new IOException("自主正交内核返回空响应");
        }
        String status = resp.status() == null ? "" : resp.status().trim().toUpperCase(Locale.ROOT);
        if (!"FEASIBLE".equals(status) && !"NO_SOLUTION".equals(status)) {
            return failedResult("FAILED",
                    resp.message() != null && !resp.message().isBlank() ? resp.message() : "未知内核返回状态: " + status);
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
        long[] edgeUnitsByType = CutKernelMultiBinCodec.edgeUnitsArray(req.constraintPack(), itemTypes);
        boolean hasEdgeBanding = CutKernelMultiBinCodec.hasPositive(edgeUnitsByType);

        List<PlacedPiece> grossPieces = new ArrayList<>(resp.pieces().size());
        List<PlacedPiece> netPieces = hasEdgeBanding ? new ArrayList<>(resp.pieces().size()) : grossPieces;
        for (ProtocolPlacedPiece p : resp.pieces()) {
            if (p.typeId() < 0 || p.typeId() >= itemTypes.size()) {
                throw new IOException("自主正交内核返回了未知裁片类型 " + p.typeId());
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
                CutStep step;
                if (c.horizontal()) {
                    double[] span = frame.toPhysicalXSpan(start, end);
                    step = new CutStep(stepIdx++, "横切", frame.toPhysicalHorizontalCutY(pos),
                            span[0], span[1], "正交轮廓横切");
                } else {
                    double[] span = frame.toPhysicalYSpan(start, end);
                    step = new CutStep(stepIdx++, "纵切", frame.toPhysicalVerticalCutX(pos),
                            span[0], span[1], "正交轮廓纵切");
                }
                step.setStage(1);
                rawCuts.add(step);
            }
        }

        List<CutStep> dedupCuts = toolpathOptimizerService.deduplicateCommonEdges(rawCuts, 0.05);
        List<CutStep> chainedCuts = toolpathOptimizerService.optimizeAndChain(dedupCuts, frame.homeX(), frame.homeY(), false);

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
                        grossPieces, remnants, chainedCuts, kerf, pieceGap)) {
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

        res.setPieces(netPieces);
        res.setRemnants(remnants);
        res.setCuts(chainedCuts);
        res.setSuggestedFeedLength(GuillotinePostProcessor.suggestedFeedLength(netPieces));
        return res;
    }

    private static EngineResult failedResult(String failureStatus, String message) {
        EngineResult err = new EngineResult();
        err.setSuccess(false);
        err.setFailureStatus(failureStatus);
        err.setMessage(message);
        return err;
    }
}
