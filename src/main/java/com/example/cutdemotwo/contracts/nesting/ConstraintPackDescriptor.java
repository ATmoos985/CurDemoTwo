package com.example.cutdemotwo.contracts.nesting;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Optional;

/**
 * 行业声明式约束契约包目录描述条目：包含适用工艺模式、中文说明、是否内置与标准原语参数。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConstraintPackDescriptor(
        String packId,
        String name,
        String description,
        List<String> supportedModes,
        ConstraintPack pack,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean builtIn
) {
    private static final List<ConstraintPackDescriptor> STANDARD_CATALOG = List.of(
            descriptor(
                    ConstraintPack.curtain(),
                    List.of("CROSSCUT", "GUILLOTINE", "ORTHOGONAL", "CONTOUR"),
                    "窗帘家纺契约包：提供左右布边修边（20mm/20mm），适配经纬双轴对花、疵点分级避让与同组倒顺毛。"
            ),
            descriptor(
                    ConstraintPack.board(),
                    List.of("GUILLOTINE", "ORTHOGONAL", "CROSSCUT"),
                    "板材开料契约包：四边修边（10mm）、共边直切激励（1.0）、同单柜体成套齐套绑定、强制顺纹锁定旋转及封边留量（1.0mm）。"
            ),
            descriptor(
                    ConstraintPack.garment(),
                    List.of("CONTOUR"),
                    "服装唛架契约包：左右布边修边（15mm/15mm）、同组倒顺毛方向一致性与同床成套齐套绑定。"
            ),
            descriptor(
                    ConstraintPack.sheetMetal(),
                    List.of("CONTOUR", "GUILLOTINE", "ORTHOGONAL"),
                    "钣金激光契约包：四边板边修边（5mm）、高权重共边切割激励（2.5）、引入线（3.0mm）与激光热影响分散半径（40.0mm），降低穿孔、空程与热变形。"
            )
    );

    public ConstraintPackDescriptor {
        supportedModes = supportedModes == null ? List.of() : List.copyOf(supportedModes);
    }

    /** 兼容旧 5 参数构造器。 */
    public ConstraintPackDescriptor(
            String packId,
            String name,
            String description,
            List<String> supportedModes,
            ConstraintPack pack
    ) {
        this(packId, name, description, supportedModes, pack, null);
    }

    private static ConstraintPackDescriptor descriptor(
            ConstraintPack pack,
            List<String> supportedModes,
            String description
    ) {
        return new ConstraintPackDescriptor(pack.packId(), pack.name(), description, supportedModes, pack, Boolean.TRUE);
    }

    /** 返回全量 4 套标准行业声明式契约包只读目录。 */
    public static List<ConstraintPackDescriptor> standardCatalog() {
        return STANDARD_CATALOG;
    }

    /** 按契约包标识查询标准目录条目。 */
    public static Optional<ConstraintPackDescriptor> findStandardById(String packId) {
        if (packId == null || packId.isBlank()) {
            return Optional.empty();
        }
        String normalized = packId.trim();
        for (ConstraintPackDescriptor item : STANDARD_CATALOG) {
            if (item.packId().equals(normalized)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
