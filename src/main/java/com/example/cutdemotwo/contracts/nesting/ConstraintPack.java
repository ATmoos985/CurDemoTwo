package com.example.cutdemotwo.contracts.nesting;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 行业统一声明式约束契约包：封装四边修边、共边激励、停滞早停、成套齐套绑定及行业深度工艺原语。
 */
public record ConstraintPack(
        String packId,
        String name,
        double trimLeftMm,
        double trimRightMm,
        double trimTopMm,
        double trimBottomMm,
        double commonEdgeBonus,
        long stagnationMs,
        boolean kitBindingEnabled,
        double leadInMm,
        double thermalSpreadRadiusMm,
        boolean enforceWoodGrain,
        double edgeBandingAllowanceMm,
        double microJointMinEdgeMm
) {
    public static final String ID_CURTAIN = "curtain";
    public static final String ID_BOARD = "board";
    public static final String ID_GARMENT = "garment";
    public static final String ID_SHEET_METAL = "sheet-metal";

    /** 反序列化兼容工厂：允许历史 9/13 字段归档 JSON 省略后续新增原语字段（按 0.0 / false 缺省）。 */
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public static ConstraintPack fromJson(
            @JsonProperty("packId") String packId,
            @JsonProperty("name") String name,
            @JsonProperty("trimLeftMm") Double trimLeftMm,
            @JsonProperty("trimRightMm") Double trimRightMm,
            @JsonProperty("trimTopMm") Double trimTopMm,
            @JsonProperty("trimBottomMm") Double trimBottomMm,
            @JsonProperty("commonEdgeBonus") Double commonEdgeBonus,
            @JsonProperty("stagnationMs") Long stagnationMs,
            @JsonProperty("kitBindingEnabled") Boolean kitBindingEnabled,
            @JsonProperty("leadInMm") Double leadInMm,
            @JsonProperty("thermalSpreadRadiusMm") Double thermalSpreadRadiusMm,
            @JsonProperty("enforceWoodGrain") Boolean enforceWoodGrain,
            @JsonProperty("edgeBandingAllowanceMm") Double edgeBandingAllowanceMm,
            @JsonProperty("microJointMinEdgeMm") Double microJointMinEdgeMm
    ) {
        return new ConstraintPack(
                packId,
                name,
                trimLeftMm != null ? trimLeftMm : 0.0,
                trimRightMm != null ? trimRightMm : 0.0,
                trimTopMm != null ? trimTopMm : 0.0,
                trimBottomMm != null ? trimBottomMm : 0.0,
                commonEdgeBonus != null ? commonEdgeBonus : 0.0,
                stagnationMs != null ? stagnationMs : 0L,
                Boolean.TRUE.equals(kitBindingEnabled),
                leadInMm != null ? leadInMm : 0.0,
                thermalSpreadRadiusMm != null ? thermalSpreadRadiusMm : 0.0,
                Boolean.TRUE.equals(enforceWoodGrain),
                edgeBandingAllowanceMm != null ? edgeBandingAllowanceMm : 0.0,
                microJointMinEdgeMm != null ? microJointMinEdgeMm : 0.0
        );
    }

    /** 向后兼容 9 参数构造器：默认关闭引入线、热分散半径、板材顺纹锁角、封边留量与微连接最小边长。 */
    public ConstraintPack(
            String packId,
            String name,
            double trimLeftMm,
            double trimRightMm,
            double trimTopMm,
            double trimBottomMm,
            double commonEdgeBonus,
            long stagnationMs,
            boolean kitBindingEnabled
    ) {
        this(
                packId,
                name,
                trimLeftMm,
                trimRightMm,
                trimTopMm,
                trimBottomMm,
                commonEdgeBonus,
                stagnationMs,
                kitBindingEnabled,
                0.0,
                0.0,
                false,
                0.0,
                0.0
        );
    }

    /** 向后兼容 13 参数构造器：默认关闭微连接最小边长（microJointMinEdgeMm = 0.0）。 */
    public ConstraintPack(
            String packId,
            String name,
            double trimLeftMm,
            double trimRightMm,
            double trimTopMm,
            double trimBottomMm,
            double commonEdgeBonus,
            long stagnationMs,
            boolean kitBindingEnabled,
            double leadInMm,
            double thermalSpreadRadiusMm,
            boolean enforceWoodGrain,
            double edgeBandingAllowanceMm
    ) {
        this(
                packId,
                name,
                trimLeftMm,
                trimRightMm,
                trimTopMm,
                trimBottomMm,
                commonEdgeBonus,
                stagnationMs,
                kitBindingEnabled,
                leadInMm,
                thermalSpreadRadiusMm,
                enforceWoodGrain,
                edgeBandingAllowanceMm,
                0.0
        );
    }

    /** 校验声明式契约包各原语参数的合法性（供 contracts / business 层无算法依赖调用）。 */
    public static void validatePrimitives(ConstraintPack pack) {
        if (pack == null) {
            throw new IllegalArgumentException("声明式契约包 constraintPack 不能为空");
        }
        if (pack.packId() == null || pack.packId().isBlank()) {
            throw new IllegalArgumentException("契约包标识 packId 不能为空");
        }
        if (!Double.isFinite(pack.trimLeftMm()) || pack.trimLeftMm() < 0.0) {
            throw new IllegalArgumentException("左修边 trimLeftMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.trimRightMm()) || pack.trimRightMm() < 0.0) {
            throw new IllegalArgumentException("右修边 trimRightMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.trimTopMm()) || pack.trimTopMm() < 0.0) {
            throw new IllegalArgumentException("上修边 trimTopMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.trimBottomMm()) || pack.trimBottomMm() < 0.0) {
            throw new IllegalArgumentException("下修边 trimBottomMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.commonEdgeBonus()) || pack.commonEdgeBonus() < 0.0) {
            throw new IllegalArgumentException("共边激励 commonEdgeBonus 必须为非负有限数值");
        }
        if (pack.stagnationMs() < 0L) {
            throw new IllegalArgumentException("停滞早停窗口 stagnationMs 不能为负数");
        }
        if (!Double.isFinite(pack.leadInMm()) || pack.leadInMm() < 0.0) {
            throw new IllegalArgumentException("引入线长度 leadInMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.thermalSpreadRadiusMm()) || pack.thermalSpreadRadiusMm() < 0.0) {
            throw new IllegalArgumentException("激光热影响分散半径 thermalSpreadRadiusMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.edgeBandingAllowanceMm()) || pack.edgeBandingAllowanceMm() < 0.0) {
            throw new IllegalArgumentException("板材封边留量 edgeBandingAllowanceMm 必须为非负有限数值");
        }
        if (!Double.isFinite(pack.microJointMinEdgeMm()) || pack.microJointMinEdgeMm() < 0.0) {
            throw new IllegalArgumentException("微连接最小边长 microJointMinEdgeMm 必须为非负有限数值");
        }
    }

    /** 窗帘家纺标准契约包：侧重左右布边修边，关闭成套绑定。 */
    public static ConstraintPack curtain() {
        return new ConstraintPack(
                ID_CURTAIN,
                "窗帘 · 家纺",
                20.0,
                20.0,
                0.0,
                0.0,
                0.0,
                1500L,
                false,
                0.0,
                0.0,
                false,
                0.0,
                0.0
        );
    }

    /** 板材开料标准契约包：四边均等修边，启用共边激励、成套齐套绑定、顺纹锁角与 1.0mm 封边留量。 */
    public static ConstraintPack board() {
        return new ConstraintPack(
                ID_BOARD,
                "板材开料",
                10.0,
                10.0,
                10.0,
                10.0,
                1.0,
                1200L,
                true,
                0.0,
                0.0,
                true,
                1.0,
                0.0
        );
    }

    /** 服装唛架标准契约包：左右布边修边，启用同床成套齐套绑定。 */
    public static ConstraintPack garment() {
        return new ConstraintPack(
                ID_GARMENT,
                "服装唛架",
                15.0,
                15.0,
                0.0,
                0.0,
                0.0,
                2000L,
                true,
                0.0,
                0.0,
                false,
                0.0,
                0.0
        );
    }

    /** 钣金切割标准契约包：四边小幅板边修边，强化共边切割激励、3.0mm 引入线与 40.0mm 热影响分散半径。 */
    public static ConstraintPack sheetMetal() {
        return new ConstraintPack(
                ID_SHEET_METAL,
                "钣金激光",
                5.0,
                5.0,
                5.0,
                5.0,
                2.5,
                1500L,
                false,
                3.0,
                40.0,
                false,
                0.0,
                0.0
        );
    }
}
