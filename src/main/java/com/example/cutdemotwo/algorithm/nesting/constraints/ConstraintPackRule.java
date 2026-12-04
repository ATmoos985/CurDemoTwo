package com.example.cutdemotwo.algorithm.nesting.constraints;

import com.example.cutdemotwo.algorithm.geometry.CoordinateFrame;
import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.Part;
import com.example.cutdemotwo.contracts.nesting.NestingProblem.PartRule;
import com.example.cutdemotwo.contracts.nesting.NestingResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 行业声明式契约包约束规则：
 * <ul>
 *   <li>四边修边可行域裁剪与独立终检（{@code trimLeftMm / trimRightMm / trimTopMm / trimBottomMm}）；</li>
 *   <li>板材顺纹锁角校验（{@code enforceWoodGrain} 与件级 {@code grainLocked} 覆盖）；</li>
 *   <li>非异形工艺封边留量毛坯包络与无重叠终检（{@code edgeBandingAllowanceMm} / {@code edgeBandingMm}）；</li>
 *   <li>成套齐套绑定完整性校验（{@code kitBindingEnabled} 与 {@code kitGroupId} / {@code kitRatio}）。</li>
 * </ul>
 */
public final class ConstraintPackRule implements ProblemConstraintCheck, FeasibleDomainClipper, ResultConstraintVerifier {
    private static final double EPS = EngineGeometry.COORDINATE_EPS_MM;

    public static boolean isGrainLocked(ConstraintPack pack, Part part) {
        Boolean partLock = (part != null && part.rule() != null) ? part.rule().grainLocked() : null;
        if (Boolean.TRUE.equals(partLock)) {
            return true;
        }
        return pack != null && pack.enforceWoodGrain() && !Boolean.FALSE.equals(partLock);
    }

    public static double resolveEdgeBandingMm(ConstraintPack pack, Part part) {
        if (part != null && part.rule() != null && part.rule().edgeBandingMm() != null) {
            double v = part.rule().edgeBandingMm();
            return Double.isFinite(v) ? Math.max(0.0, v) : 0.0;
        }
        return (pack != null && Double.isFinite(pack.edgeBandingAllowanceMm()))
                ? Math.max(0.0, pack.edgeBandingAllowanceMm()) : 0.0;
    }

    public static boolean hasTrim(ConstraintPack pack) {
        if (pack == null) {
            return false;
        }
        return pack.trimLeftMm() > EPS
                || pack.trimRightMm() > EPS
                || pack.trimTopMm() > EPS
                || pack.trimBottomMm() > EPS;
    }

    public static boolean hasAnyPackRule(NestingProblem problem) {
        if (problem == null) {
            return false;
        }
        if (problem.constraintPack() != null) {
            return true;
        }
        for (Part part : problem.parts()) {
            if (part == null || part.rule() == null) {
                continue;
            }
            PartRule rule = part.rule();
            if ((rule.kitGroupId() != null && !rule.kitGroupId().isBlank())
                    || rule.kitRatio() != null
                    || rule.grainLocked() != null
                    || rule.edgeBandingMm() != null) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void check(NestingProblem problem) {
        IndustryConstraintPackRegistry.validateProblem(problem);
    }

    @Override
    public double[] clipXBounds(NestingProblem problem, Part part, double minX, double maxX) {
        ConstraintPack pack = problem == null ? null : problem.constraintPack();
        if (pack == null || problem.material() == null) {
            return new double[]{minX, maxX};
        }
        String mode = problem.process() != null ? problem.process().mode() : null;
        if ("CROSSCUT".equals(mode)) {
            return new double[]{minX, maxX};
        }
        double left = Math.max(0.0, pack.trimLeftMm());
        double right = Math.max(0.0, pack.trimRightMm());
        return new double[]{
                Math.max(minX, left),
                Math.min(maxX, problem.width() - right)
        };
    }

    @Override
    public double[] clipYBounds(NestingProblem problem, Part part, double minY, double maxY) {
        ConstraintPack pack = problem == null ? null : problem.constraintPack();
        if (pack == null || problem.material() == null) {
            return new double[]{minY, maxY};
        }
        double top = Math.max(0.0, pack.trimTopMm());
        double bottom = Math.max(0.0, pack.trimBottomMm());
        return new double[]{
                Math.max(minY, top),
                Math.min(maxY, problem.height() - bottom)
        };
    }

    @Override
    public void verify(NestingProblem problem,
                       List<NestingResult.Placement> placements,
                       List<NestingResult.Leftover> leftovers) {
        if (problem == null || placements == null || placements.isEmpty()) {
            return;
        }
        ConstraintPack pack = problem.constraintPack();
        Map<Integer, Part> partById = new HashMap<>(problem.parts().size() * 2 + 1);
        for (Part part : problem.parts()) {
            if (part != null) {
                partById.put(part.id(), part);
            }
        }

        double trimLeft = pack != null ? Math.max(0.0, pack.trimLeftMm()) : 0.0;
        double trimRight = pack != null ? Math.max(0.0, pack.trimRightMm()) : 0.0;
        double trimTop = pack != null ? Math.max(0.0, pack.trimTopMm()) : 0.0;
        double trimBottom = pack != null ? Math.max(0.0, pack.trimBottomMm()) : 0.0;
        boolean checkTrim = pack != null && hasTrim(pack);

        String mode = problem.process() != null ? problem.process().mode() : null;
        boolean nonContour = !"CONTOUR".equals(mode);
        boolean isCrosscut = "CROSSCUT".equals(mode);
        CoordinateFrame frame = CoordinateFrame.of(problem);
        double trimStart = frame.trimStart();
        double grossMinY = frame.isMirrorY() ? trimTop : Math.max(trimStart, trimTop);
        double grossMaxY = frame.isMirrorY()
                ? (problem.height() - Math.max(trimStart, trimBottom))
                : (problem.height() - trimBottom);

        boolean anyPositiveEdge = false;
        List<double[]> grossBoxes = nonContour ? new ArrayList<>(placements.size()) : List.of();
        Map<Integer, Integer> placedByDemand = new HashMap<>();

        for (NestingResult.Placement p : placements) {
            Part part = partById.get(p.demandId());
            placedByDemand.merge(p.demandId(), 1, Integer::sum);

            double px = p.x();
            double py = p.y();
            double pw = p.shape().width();
            double ph = p.shape().height();

            if (checkTrim) {
                boolean violateX = !isCrosscut
                        && (px < trimLeft - EPS || px + pw > problem.width() - trimRight + EPS);
                boolean violateY = py < trimTop - EPS || py + ph > problem.height() - trimBottom + EPS;
                if (violateX || violateY) {
                    throw new IllegalArgumentException(
                            "裁片越出契约包四边修边安全区（允许 X=[" + String.format("%.1f", isCrosscut ? 0.0 : trimLeft) + ", "
                                    + String.format("%.1f", isCrosscut ? problem.width() : problem.width() - trimRight) + "], Y=["
                                    + String.format("%.1f", trimTop) + ", "
                                    + String.format("%.1f", problem.height() - trimBottom) + "]）：" + p.name());
                }
            }

            int deg = Math.floorMod(p.rotationDegrees(), 360);
            if (isGrainLocked(pack, part) && deg != 0) {
                throw new IllegalArgumentException(
                        "裁片违反顺纹锁定约束（仅允许 0°，实际 " + deg + "°）：" + p.name());
            }

            if (nonContour) {
                double edgeMm = resolveEdgeBandingMm(pack, part);
                if (edgeMm > EPS) {
                    anyPositiveEdge = true;
                }
                double edgeX = isCrosscut ? 0.0 : edgeMm;
                grossBoxes.add(new double[]{
                        px - edgeX,
                        py - edgeMm,
                        pw + 2.0 * edgeX,
                        ph + 2.0 * edgeMm
                });
            }
        }

        if (nonContour && anyPositiveEdge) {
            double effectiveMinX = isCrosscut ? 0.0 : trimLeft;
            double effectiveMaxX = isCrosscut ? problem.width() : problem.width() - trimRight;
            for (int i = 0; i < grossBoxes.size(); i++) {
                double[] box = grossBoxes.get(i);
                String name = placements.get(i).name();
                if (box[0] < effectiveMinX - EPS
                        || box[0] + box[2] > effectiveMaxX + EPS
                        || box[1] < grossMinY - EPS
                        || box[1] + box[3] > grossMaxY + EPS) {
                    throw new IllegalArgumentException(
                            "含封边留量的毛坯外包盒越出修边/卷头安全边界：" + name);
                }
                for (int j = 0; j < i; j++) {
                    double[] prev = grossBoxes.get(j);
                    boolean overlap = prev[0] + prev[2] > box[0] + EPS
                            && box[0] + box[2] > prev[0] + EPS
                            && prev[1] + prev[3] > box[1] + EPS
                            && box[1] + box[3] > prev[1] + EPS;
                    if (overlap) {
                        throw new IllegalArgumentException(
                                "含封边留量的裁片毛坯外包盒发生重叠：" + name);
                    }
                }
            }
        }

        if (pack != null && pack.kitBindingEnabled()) {
            verifyKitCompleteness(problem, placedByDemand);
        }
    }

    private static void verifyKitCompleteness(NestingProblem problem, Map<Integer, Integer> placedByDemand) {
        Map<String, List<Part>> kitGroups = new LinkedHashMap<>();
        for (Part part : problem.parts()) {
            if (part == null || part.rule() == null || part.rule().kitGroupId() == null) {
                continue;
            }
            String gid = part.rule().kitGroupId().trim();
            if (!gid.isEmpty()) {
                kitGroups.computeIfAbsent(gid, k -> new ArrayList<>()).add(part);
            }
        }
        for (Map.Entry<String, List<Part>> entry : kitGroups.entrySet()) {
            String gid = entry.getKey();
            List<Part> members = entry.getValue();
            if (members.size() < 2) {
                continue;
            }
            boolean allSatisfyRatio = true;
            int placedTotal = 0;
            int minCompleteKits = Integer.MAX_VALUE;
            for (Part m : members) {
                int ratio = (m.rule().kitRatio() != null && m.rule().kitRatio() >= 1) ? m.rule().kitRatio() : 1;
                if (m.quantity() < ratio) {
                    allSatisfyRatio = false;
                    break;
                }
                int placed = placedByDemand.getOrDefault(m.id(), 0);
                placedTotal += placed;
                minCompleteKits = Math.min(minCompleteKits, placed / ratio);
            }
            if (allSatisfyRatio && placedTotal > 0 && minCompleteKits < 1) {
                throw new IllegalArgumentException(
                        "成套组 " + gid + " 出现断套：已有部分部件排入，但未能形成至少 1 套完整齐套");
            }
        }
    }
}
