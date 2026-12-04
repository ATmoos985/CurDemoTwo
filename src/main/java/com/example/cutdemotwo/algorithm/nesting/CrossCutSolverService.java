package com.example.cutdemotwo.algorithm.nesting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPackRule;
import com.example.cutdemotwo.algorithm.nesting.constraints.ConstraintPipeline;
import com.example.cutdemotwo.algorithm.nesting.constraints.IndustryConstraintPackRegistry;

import com.example.cutdemotwo.contracts.geometry.CutStep;
import com.example.cutdemotwo.contracts.geometry.Defect;
import com.example.cutdemotwo.contracts.geometry.PlacedPiece;
import com.example.cutdemotwo.contracts.geometry.RemnantPiece;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.algorithm.nesting.EngineResult;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.algorithm.nesting.ICutSolverEngine;
import com.example.cutdemotwo.algorithm.toolpath.ToolpathOptimizerService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 仅横切机台：每件裁片必须占满幅宽，按送料方向避开疵点区间。 */
@Service
public class CrossCutSolverService implements ICutSolverEngine {
    private final ToolpathOptimizerService toolpathOptimizerService;

    @Autowired
    public CrossCutSolverService(ToolpathOptimizerService toolpathOptimizerService) {
        this.toolpathOptimizerService = toolpathOptimizerService;
    }

    public CrossCutSolverService() {
        this.toolpathOptimizerService = new ToolpathOptimizerService();
    }
    @Override public String getEngineType() { return "crosscut"; }
    @Override
    public EngineCapabilities capabilities() {
        return new EngineCapabilities(getEngineType(), "1", List.of("RECTANGLE"), List.of("CROSSCUT"), List.of("INPUT_ORDER"), .1, true);
    }

    @Override public boolean isAvailable() { return true; }

    @Override
    public EngineResult solve(NestingProblem req) {
        ComputationCancellation.check();
        EngineResult res = new EngineResult();
        if (req.width() <= 0 || req.height() <= 0 || req.process().trimStart() < 0 || req.process().trimStart() >= req.height()) {
            res.setMessage("母料尺寸或卷头修齐量无效");
            return res;
        }
        ConstraintPipeline pipeline = IndustryConstraintPackRegistry.forProblem(req);
        ConstraintPack pack = req.constraintPack();
        double trimTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double trimBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;
        double usableStartY = Math.max(req.process().trimStart(), trimTop);
        double usableEndY = req.height() - trimBottom;
        if (usableStartY >= usableEndY) {
            res.setFailureStatus("NO_SOLUTION_FOUND");
            res.setMessage("扣除卷头与上下修边后无可用长度");
            return res;
        }
        List<double[]> blocked = toBlockedIntervals(req.material().exclusions(), req.width(), req.height());
        double pieceGap = Math.max(0.0, req.process().pieceGap());
        double kerf = Math.max(0.0, req.process().kerf());
        double halfKerf = kerf * 0.5;
        double minSep = Math.max(pieceGap, kerf);
        double eps = EngineGeometry.COORDINATE_EPS_MM;

        record PlannedSlice(NestingProblem.Part demand, double startY, double length, double edgeMm) {}
        List<PlannedSlice> planned = new ArrayList<>();
        double simCursor = usableStartY;
        double simLastEnd = usableStartY;
        double simLastEdge = 0.0;
        int unmet = 0;
        for (NestingProblem.Part demand : req.parts()) {
            ComputationCancellation.check();
            double length = demand.shape().height();
            if (Math.abs(demand.shape().width() - req.width()) > 0.001 || length <= 0 || demand.quantity() < 0) {
                res.setMessage("仅横切要求裁片宽度等于母料幅宽，且长度与件数有效：" + demand.name());
                return res;
            }
            double edgeMm = ConstraintPackRule.resolveEdgeBandingMm(pack, demand);
            List<double[]> hardBlocked = pipeline.isNoop()
                    ? blocked
                    : toBlockedIntervals(pipeline.hardExclusionsFor(req, demand), req.width(), req.height());
            for (int i = 0; i < demand.quantity(); i++) {
                ComputationCancellation.check();
                double minStart = planned.isEmpty()
                        ? simCursor + edgeMm
                        : Math.max(simCursor + edgeMm, simLastEnd + Math.max(minSep, simLastEdge + edgeMm));
                // 优先避开全部疵点（含软疵点），放不下再退化为仅避让硬疵点（如辅片放行轻微疵点）
                double start = findNextStart(req, pipeline, demand, minStart, simCursor, kerf, length, blocked);
                if (start + length + edgeMm > usableEndY + 1e-9 && hardBlocked.size() < blocked.size()) {
                    start = findNextStart(req, pipeline, demand, minStart, simCursor, kerf, length, hardBlocked);
                }
                if (start - edgeMm < usableStartY - 1e-9) {
                    start = findNextStart(req, pipeline, demand, usableStartY + edgeMm, simCursor, kerf, length, blocked);
                    if (start + length + edgeMm > usableEndY + 1e-9 && hardBlocked.size() < blocked.size()) {
                        start = findNextStart(req, pipeline, demand, usableStartY + edgeMm, simCursor, kerf, length, hardBlocked);
                    }
                }
                if (start + length + edgeMm > usableEndY + 1e-9) {
                    unmet++;
                    continue;
                }
                planned.add(new PlannedSlice(demand, start, length, edgeMm));
                double pieceEnd = start + length;
                simLastEnd = pieceEnd;
                simLastEdge = edgeMm;
                if (kerf <= eps) {
                    simCursor = pieceEnd + edgeMm;
                } else if (pieceEnd + halfKerf <= usableEndY + eps) {
                    simCursor = Math.min(usableEndY, Math.max(pieceEnd + kerf, pieceEnd + edgeMm));
                } else {
                    simCursor = pieceEnd + edgeMm;
                }
            }
        }

        // 成套齐套绑定防呆：若开启 kitBindingEnabled 且某成套组出现断套（未凑齐至少 1 套），回滚剔除该组残片
        if (pack != null && pack.kitBindingEnabled() && !planned.isEmpty()) {
            Set<Integer> brokenDemandIds = findBrokenKitDemandIds(req, planned.stream().map(s -> s.demand().id()).toList());
            if (!brokenDemandIds.isEmpty()) {
                int before = planned.size();
                planned.removeIf(s -> brokenDemandIds.contains(s.demand().id()));
                unmet += (before - planned.size());
            }
        }

        if (planned.isEmpty()) {
            res.setFailureStatus("NO_SOLUTION_FOUND");
            res.setMessage("当前窗口无法排入整幅裁片，请检查尺寸、疵点或扩大窗口");
            return res;
        }

        List<PlacedPiece> pieces = new ArrayList<>(planned.size());
        List<RemnantPiece> remnants = new ArrayList<>();
        List<CutStep> cuts = new ArrayList<>();
        double cursor = req.process().trimStart();
        if (cursor > 0 && req.width() >= req.process().minReusableWidth() && cursor >= req.process().minReusableHeight()) {
            addRemnant(remnants, req.width(), 0, cursor, overlaps(blocked, 0, cursor));
        }
        Double lastCutPos = null;
        for (PlannedSlice slice : planned) {
            double start = slice.startY();
            double length = slice.length();
            NestingProblem.Part demand = slice.demand();
            if (start > cursor + eps) {
                double remEnd = kerf > eps ? Math.max(cursor, start - kerf) : start;
                if (remEnd - cursor > eps
                        && req.width() >= req.process().minReusableWidth()
                        && remEnd - cursor >= req.process().minReusableHeight()) {
                    addRemnant(remnants, req.width(), cursor, remEnd - cursor, overlaps(blocked, cursor, remEnd));
                }
                double cutBeforeStart = start - halfKerf;
                if (cutBeforeStart >= -eps && (lastCutPos == null || cutBeforeStart > lastCutPos + eps)) {
                    cuts.add(new CutStep(cuts.size() + 1, "横切", cutBeforeStart, 0, req.width(), "隔离疵点/间距区后起切"));
                    lastCutPos = cutBeforeStart;
                }
            }
            double pieceEnd = start + length;
            pieces.add(new PlacedPiece(pieces.size() + 1, demand.name(), 0, start,
                    req.width(), length, false, demand.id()));
            if (kerf <= eps) {
                cuts.add(new CutStep(cuts.size() + 1, "横切", pieceEnd, 0, req.width(),
                        "整幅横切 " + demand.name()));
                lastCutPos = pieceEnd;
                cursor = pieceEnd;
            } else if (pieceEnd + halfKerf <= req.height() + eps) {
                double cutAfterPiece = Math.min(req.height(), pieceEnd + halfKerf);
                cuts.add(new CutStep(cuts.size() + 1, "横切", cutAfterPiece, 0, req.width(),
                        "整幅横切 " + demand.name()));
                lastCutPos = cutAfterPiece;
                cursor = Math.min(req.height(), pieceEnd + kerf);
            } else {
                cursor = pieceEnd;
            }
        }
        if (req.height() > cursor + eps && req.width() >= req.process().minReusableWidth() && req.height() - cursor >= req.process().minReusableHeight()) addRemnant(remnants, req.width(), cursor, req.height() - cursor,
                overlaps(blocked, cursor, req.height()));
        CoordinateFrame frame = CoordinateFrame.of(req);
        List<CutStep> continuousCuts = GuillotinePostProcessor.optimizeCuts(toolpathOptimizerService, cuts, frame, false);
        res.setPieces(pieces);
        res.setRemnants(remnants);
        res.setCuts(continuousCuts);
        double maxBoundaryY = Math.max(cursor, remnants.stream().mapToDouble(r -> r.getY() + r.getL()).max().orElse(0));
        res.setSuggestedFeedLength(maxBoundaryY);
        res.setSuccess(true);
        if (unmet > 0) res.setMessage("当前窗口未排入 " + unmet + " 件，可在后续工位接续");
        return res;
    }

    /**
     * 找出开启 kitBindingEnabled 后出现断套（已有部分件排入，但未凑齐至少 1 套完整齐套）的成套组关联 demandId 集合。
     */
    static Set<Integer> findBrokenKitDemandIds(NestingProblem req, List<Integer> placedDemandIds) {
        if (req == null || placedDemandIds == null || placedDemandIds.isEmpty()) {
            return Set.of();
        }
        Map<Integer, Integer> placedByDemand = new HashMap<>();
        for (Integer id : placedDemandIds) {
            if (id != null) {
                placedByDemand.merge(id, 1, Integer::sum);
            }
        }
        Map<String, List<NestingProblem.Part>> kitGroups = new LinkedHashMap<>();
        for (NestingProblem.Part part : req.parts()) {
            if (part == null || part.rule() == null || part.rule().kitGroupId() == null) {
                continue;
            }
            String gid = part.rule().kitGroupId().trim();
            if (!gid.isEmpty()) {
                kitGroups.computeIfAbsent(gid, k -> new ArrayList<>()).add(part);
            }
        }
        Set<Integer> broken = new HashSet<>();
        for (List<NestingProblem.Part> members : kitGroups.values()) {
            if (members.size() < 2) {
                continue;
            }
            boolean allSatisfyRatio = true;
            int placedTotal = 0;
            int minCompleteKits = Integer.MAX_VALUE;
            for (NestingProblem.Part m : members) {
                int ratio = (m.rule().kitRatio() != null && m.rule().kitRatio() >= 1) ? m.rule().kitRatio() : 1;
                if (m.quantity() < ratio) {
                    allSatisfyRatio = false;
                    break;
                }
                int count = placedByDemand.getOrDefault(m.id(), 0);
                placedTotal += count;
                minCompleteKits = Math.min(minCompleteKits, count / ratio);
            }
            if (allSatisfyRatio && placedTotal > 0 && minCompleteKits < 1) {
                for (NestingProblem.Part m : members) {
                    broken.add(m.id());
                }
            }
        }
        return broken;
    }

    private List<double[]> toBlockedIntervals(List<NestingProblem.Exclusion> exclusions, double width, double height) {
        List<double[]> intervals = new ArrayList<>();
        for (NestingProblem.Exclusion e : exclusions) {
            ComputationCancellation.check();
            double safeX = Math.max(0, e.x() - e.clearance());
            double safeW = e.shape().width() + 2.0 * e.clearance();
            double safeY = Math.max(0, e.y() - e.clearance());
            double safeH = e.shape().height() + 2.0 * e.clearance();
            if (safeX < width && safeX + safeW > 0) {
                intervals.add(new double[]{Math.max(0, safeY), Math.min(height, safeY + safeH)});
            }
        }
        intervals.sort(Comparator.comparingDouble(a -> a[0]));
        return intervals;
    }

    private double findNextStart(NestingProblem req, ConstraintPipeline pipeline, NestingProblem.Part demand,
                                 double minStart, double cursor, double kerf, double length, List<double[]> intervals) {
        double start = nextCrossCutStart(req, pipeline, demand, minStart, length, intervals);
        double eps = EngineGeometry.COORDINATE_EPS_MM;
        if (kerf > eps && start > cursor + eps && start < cursor + kerf - eps) {
            // 需要前隔离切刀时保证在 cursor 与裁片上边之间留足 kerf 锯缝，避免刀线越界或侵蚀前料头
            start = nextCrossCutStart(req, pipeline, demand, cursor + kerf, length, intervals);
        }
        return start;
    }

    private double nextCrossCutStart(NestingProblem req, ConstraintPipeline pipeline, NestingProblem.Part demand,
                                     double cursor, double length, List<double[]> intervals) {
        double start = cursor;
        for (int iter = 0; iter <= intervals.size() + 2; iter++) {
            double before = start;
            for (double[] interval : intervals) {
                ComputationCancellation.check();
                if (start < interval[1] && start + length > interval[0]) start = interval[1];
            }
            if (!pipeline.isNoop()) {
                double snapped = pipeline.snapY(req, demand, 0, start);
                if (snapped > start + 1e-6) {
                    start = snapped;
                }
            }
            if (Math.abs(start - before) < 1e-6 || start + length > req.height()) {
                break;
            }
        }
        return start;
    }

    private void addRemnant(List<RemnantPiece> remnants, double width, double y, double length, boolean hasDefect) {
        remnants.add(new RemnantPiece("REM-CROSS-" + (remnants.size() + 1), hasDefect ? "带疵料头" : "可用料头",
                0, y, width, length, width * length / 1_000_000.0, hasDefect));
    }

    private boolean overlaps(List<double[]> blocked, double start, double end) {
        return blocked.stream().anyMatch(interval -> start < interval[1] && end > interval[0]);
    }
}
