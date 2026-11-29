package com.example.cutdemotwo.algorithm.nesting.constraints;

import com.example.cutdemotwo.algorithm.geometry.EngineGeometry;
import com.example.cutdemotwo.algorithm.geometry.NestingValidation;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.nesting.NestingResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 行业声明式契约包注册中心与合法性校验器：
 * <ul>
 *   <li>对外暴露 4 套标准契约包列表（{@code curtain}、{@code board}、{@code garment}、{@code sheet-metal}），含适用工艺模式、中文说明与默认原语参数；</li>
 *   <li>校验四边修边 {@code >= 0}、{@code commonEdgeBonus >= 0}、{@code stagnationMs >= 0} 及 {@code kitGroupId}/{@code kitRatio} 合法性；</li>
 *   <li>单向兼容现有 {@link CurtainConstraintPack}，保持零循环依赖与无约束请求零开销 {@link ConstraintPipeline#NOOP}。</li>
 * </ul>
 */
public final class IndustryConstraintPackRegistry {
    private static final double EPS = EngineGeometry.COORDINATE_EPS_MM;

    private IndustryConstraintPackRegistry() {}

    /** 返回 4 套标准行业声明式契约包只读目录。 */
    public static List<ConstraintPackDescriptor> listAll() {
        return ConstraintPackDescriptor.standardCatalog();
    }

    /** 按 packId 查找标准行业契约包描述。 */
    public static Optional<ConstraintPackDescriptor> findById(String packId) {
        return ConstraintPackDescriptor.findStandardById(packId);
    }

    /** 校验声明式契约包各原语参数的合法性。 */
    public static void validate(ConstraintPack pack) {
        NestingValidation.require(pack != null, "声明式契约包 constraintPack 不能为空");
        NestingValidation.require(pack.packId() != null && !pack.packId().isBlank(),
                "契约包标识 packId 不能为空");
        NestingValidation.require(isNonNegativeFinite(pack.trimLeftMm()), "左修边 trimLeftMm 必须为非负有限数值");
        NestingValidation.require(isNonNegativeFinite(pack.trimRightMm()), "右修边 trimRightMm 必须为非负有限数值");
        NestingValidation.require(isNonNegativeFinite(pack.trimTopMm()), "上修边 trimTopMm 必须为非负有限数值");
        NestingValidation.require(isNonNegativeFinite(pack.trimBottomMm()), "下修边 trimBottomMm 必须为非负有限数值");
        NestingValidation.require(isNonNegativeFinite(pack.commonEdgeBonus()), "共边激励 commonEdgeBonus 必须为非负有限数值");
        NestingValidation.require(pack.stagnationMs() >= 0L, "停滞早停窗口 stagnationMs 不能为负数");
        NestingValidation.require(isNonNegativeFinite(pack.leadInMm()), "引入线长度 leadInMm 必须为非负有限数值");
        NestingValidation.require(isNonNegativeFinite(pack.thermalSpreadRadiusMm()), "激光热影响分散半径 thermalSpreadRadiusMm 必须为非负有限数值");
        NestingValidation.require(isNonNegativeFinite(pack.edgeBandingAllowanceMm()), "板材封边留量 edgeBandingAllowanceMm 必须为非负有限数值");
    }

    /** 校验求解输入中的契约包、裁片成套齐套与封边参数合法性。 */
    public static void validateProblem(NestingProblem problem) {
        if (problem == null) return;
        ConstraintPack pack = problem.constraintPack();
        if (pack != null) {
            validate(pack);
            if (problem.material() != null && problem.material().shape() != null) {
                double w = problem.width();
                double h = problem.height();
                if (w > 0) {
                    NestingValidation.require(pack.trimLeftMm() + pack.trimRightMm() < w - EPS,
                            "左右修边之和（" + (pack.trimLeftMm() + pack.trimRightMm()) + " mm）必须小于材料幅宽（" + w + " mm）");
                }
                if (h > 0) {
                    NestingValidation.require(pack.trimTopMm() + pack.trimBottomMm() < h - EPS,
                            "上下修边之和（" + (pack.trimTopMm() + pack.trimBottomMm()) + " mm）必须小于材料长度（" + h + " mm）");
                }
            }
        }
        for (NestingProblem.Part part : problem.parts()) {
            if (part == null || part.rule() == null) continue;
            NestingProblem.PartRule rule = part.rule();
            if (rule.kitRatio() != null) {
                NestingValidation.require(rule.kitRatio() >= 1,
                        "裁片成套配比 kitRatio 必须为 >= 1 的正整数：" + part.name());
                NestingValidation.require(rule.kitGroupId() != null && !rule.kitGroupId().isBlank(),
                        "声明 kitRatio 时必须同时指定非空 kitGroupId：" + part.name());
            }
            if (rule.kitGroupId() != null && rule.kitGroupId().trim().length() > 128) {
                NestingValidation.require(false, "kitGroupId 长度不能超过 128 个字符：" + part.name());
            }
            if (rule.edgeBandingMm() != null) {
                double edgeBanding = rule.edgeBandingMm();
                NestingValidation.require(isNonNegativeFinite(edgeBanding) && edgeBanding <= 100.0,
                        "单件封边留量 edgeBandingMm 必须为 [0, 100.0] mm 范围内的有限数值：" + part.name());
            }
        }
    }

    /**
     * 装配兼容既有 {@link CurtainConstraintPack} 的四阶段约束管线。
     * 未携带任何契约包、齐套绑定或窗帘规则时直接返回 {@link ConstraintPipeline#NOOP}。
     */
    public static ConstraintPipeline forProblem(NestingProblem problem) {
        if (problem == null || problem.material() == null) {
            return ConstraintPipeline.NOOP;
        }
        ConstraintPipeline base = CurtainConstraintPack.forProblem(problem);
        boolean hasPackOrKit = problem.constraintPack() != null || hasAnyKitRule(problem);
        if (!hasPackOrKit) {
            return base;
        }
        List<ProblemConstraintCheck> checks = new ArrayList<>(2);
        checks.add(IndustryConstraintPackRegistry::validateProblem);
        if (!base.isNoop()) {
            checks.add(base::checkProblem);
        }
        if (base.isNoop()) {
            return new ConstraintPipeline(checks, List.of(), List.of(), List.of());
        }
        FeasibleDomainClipper delegatedClipper = new FeasibleDomainClipper() {
            @Override
            public double[] clipXBounds(NestingProblem p, NestingProblem.Part part, double minX, double maxX) {
                return base.clipXBounds(p, part, minX, maxX);
            }

            @Override
            public List<NestingProblem.Exclusion> hardExclusionsFor(NestingProblem p, NestingProblem.Part part) {
                return base.hardExclusionsFor(p, part);
            }

            @Override
            public double snapY(NestingProblem p, NestingProblem.Part part, int angleDeg, double rawY) {
                return base.snapY(p, part, angleDeg, rawY);
            }

            @Override
            public double snapX(NestingProblem p, NestingProblem.Part part, int angleDeg, double rawX) {
                return base.snapX(p, part, angleDeg, rawX);
            }

            @Override
            public double snapYNearest(NestingProblem p, NestingProblem.Part part, int angleDeg,
                                       double rawY, double minY, double maxY) {
                return base.snapYNearest(p, part, angleDeg, rawY, minY, maxY);
            }

            @Override
            public double snapXNearest(NestingProblem p, NestingProblem.Part part, int angleDeg,
                                       double rawX, double minX, double maxX) {
                return base.snapXNearest(p, part, angleDeg, rawX, minX, maxX);
            }
        };
        PlacementScorer delegatedScorer = base::penalty;
        ResultConstraintVerifier delegatedVerifier = (p, placements, leftovers) -> base.verifyResult(p, placements, leftovers);
        return new ConstraintPipeline(
                checks,
                List.of(delegatedClipper),
                List.of(delegatedScorer),
                List.of(delegatedVerifier)
        );
    }

    private static boolean hasAnyKitRule(NestingProblem problem) {
        for (NestingProblem.Part part : problem.parts()) {
            if (part == null || part.rule() == null) continue;
            if ((part.rule().kitGroupId() != null && !part.rule().kitGroupId().isBlank())
                    || part.rule().kitRatio() != null
                    || part.rule().edgeBandingMm() != null) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNonNegativeFinite(double value) {
        return Double.isFinite(value) && value >= 0.0;
    }
}
