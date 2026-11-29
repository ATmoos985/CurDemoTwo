package com.example.cutdemotwo.contracts.nesting;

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
        double edgeBandingAllowanceMm
) {
    public static final String ID_CURTAIN = "curtain";
    public static final String ID_BOARD = "board";
    public static final String ID_GARMENT = "garment";
    public static final String ID_SHEET_METAL = "sheet-metal";

    /** 向后兼容 9 参数构造器：默认关闭引入线、热分散半径、板材顺纹锁角与封边留量。 */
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
                0.0
        );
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
                1.0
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
                0.0
        );
    }
}
