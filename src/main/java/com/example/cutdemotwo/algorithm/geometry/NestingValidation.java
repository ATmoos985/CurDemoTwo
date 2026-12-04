package com.example.cutdemotwo.algorithm.geometry;

import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import java.util.HashSet;
import java.util.Set;

public final class NestingValidation {
    private NestingValidation() {}
    public static class Rejected extends IllegalArgumentException {
        public final String status;
        Rejected(String status, String message) { super(message); this.status = status; }
    }
    public static void require(boolean condition, String message) {
        if (!condition) throw new Rejected("INVALID_INPUT", message);
    }
    public static void supported(boolean condition, String message) {
        if (!condition) throw new Rejected("UNSUPPORTED", message);
    }
    public static boolean positive(double n) { return Double.isFinite(n) && n > 0 && n <= 10_000_000; }
    public static boolean nonnegative(double n) { return Double.isFinite(n) && n >= 0 && n <= 10_000_000; }
    public static void rectangle(NestingProblem.Shape shape) {
        require(shape != null && shape.type() != null, "必须提供几何类型");
        supported("RECTANGLE".equals(shape.type()), "当前工艺仅支持 RECTANGLE，多边形请使用 CONTOUR 工艺");
        require(shape.vertices().isEmpty(), "矩形不能同时提供多边形顶点");
        require(shape.holes().isEmpty(), "矩形直刀工艺不支持内孔洞");
        require(positive(shape.width()) && positive(shape.height()), "矩形宽高必须是有效正数");
    }
    public static void validate(NestingProblem p) {
        require(p != null, "求解问题不能为空");
        supported("1".equals(p.schemaVersion()), "仅支持 schemaVersion=1");
        supported("mm".equals(p.unit()), "仅支持 mm；请在业务适配层转换单位");
        require(p.material() != null && p.material().id() != null && !p.material().id().isBlank(), "必须提供材料标识");
        require(p.process() != null, "必须提供加工约束");
        var c = p.process();
        boolean contour = "CONTOUR".equals(c.mode());
        boolean orthogonal = "ORTHOGONAL".equals(c.mode());
        shape(p.material().shape(), contour);
        supported(Set.of("CROSSCUT", "GUILLOTINE", "ORTHOGONAL", "CONTOUR").contains(String.valueOf(c.mode())), "不支持的切割工艺");
        supported(Set.of("CONTINUOUS", "SHEET").contains(String.valueOf(c.feedMode())), "不支持的送料方式");
        require(!p.sheet() || !p.material().continuesAfterRegion(), "整块材料不能声明后续连续材料");
        supported(Set.of("left-top", "right-top", "left-bottom", "right-bottom").contains(String.valueOf(c.startCorner())), "不支持的起刀角");
        if (contour) {
            supported(p.sheet() && "left-top".equals(c.startCorner()) && "none".equals(c.firstStageOrientation()),
                    "轮廓排料仅支持单块材料，使用 left-top 坐标基准和 none 首刀方向");
            supported(c.trimStart() == 0 && c.minReusableWidth() == 0 && c.minReusableHeight() == 0,
                    "轮廓排料尚不生成修边和余料回收划分，相关尺寸须为零");
        } else if (orthogonal) {
            supported(Set.of("none", "horizontal", "vertical").contains(String.valueOf(c.firstStageOrientation())), "不支持的首刀方向");
        } else supported(Set.of("horizontal", "vertical").contains(String.valueOf(c.firstStageOrientation())), "不支持的首刀方向");
        require(nonnegative(c.trimStart()) && c.trimStart() < p.height(), "修边长度必须小于加工区长度");
        require(nonnegative(c.minReusableWidth()) && nonnegative(c.minReusableHeight()), "余料回收尺寸无效");
        try {
            NestingProblem.Process.validateKerf(c.kerf());
        } catch (IllegalArgumentException invalid) {
            throw new Rejected("INVALID_INPUT", invalid.getMessage());
        }
        try {
            NestingProblem.Process.validatePieceGap(c.pieceGap());
        } catch (IllegalArgumentException invalid) {
            throw new Rejected("INVALID_INPUT", invalid.getMessage());
        }
        if (c.maxStages() != null) {
            supported("GUILLOTINE".equals(c.mode()), "最大通切阶数 maxStages 仅适用于直刀 GUILLOTINE 工艺");
            require(c.maxStages() >= 1 && c.maxStages() <= 16, "最大通切阶数 maxStages 应为 1–16 的正整数");
        }
        require(p.timeLimitSeconds() >= 1 && p.timeLimitSeconds() <= 60, "求解时限应为 1–60 秒");
        require(!p.parts().isEmpty(), "至少提供一项需求");
        Set<Integer> ids = new HashSet<>();
        long quantity = 0;
        long vertices = 0;
        for (var part : p.parts()) {
            require(part != null && ids.add(part.id()), "需求标识重复或为空");
            // 允许直刀/横切矩形裁片携带 allowHalfTurn=true，表示经向 0°/180° 双向对倒（仍严格禁止 90° 旋转）
            if (part.rule() != null && part.rule().allowedAnglesDeg() != null) {
                supported(contour, "自定义允许旋转角度集仅适用于轮廓排料");
                var customAngles = part.rule().allowedAnglesDeg();
                require(!customAngles.isEmpty(), "自定义允许旋转角度集不能为空");
                require(customAngles.size() <= 72, "单个裁片最多声明 72 个离散旋转角度");
                for (Integer deg : customAngles) {
                    require(deg != null && deg >= 0 && deg <= 359, "允许旋转角度必须为 0–359 的整数度");
                }
            }
            shape(part.shape(), contour);
            require(part.quantity() > 0, "需求数量必须为正整数");
            quantity += part.quantity();
            long partVerts = PolygonGeometry.vertices(part.shape()).size();
            for (var hole : part.shape().holes()) {
                partVerts += hole.size();
            }
            vertices += partVerts * part.quantity();
        }
        require(quantity <= 10_000, "单次求解最多支持 10000 件");
        require(!contour || (quantity <= 200 && vertices <= 10_000), "轮廓排料单次最多 200 件、展开后 10000 个顶点");
        require(!contour || p.material().exclusions().size() <= 128, "轮廓排料单次最多支持 128 个禁入区域");
        ids.clear();
        for (var d : p.material().exclusions()) {
            require(d != null && ids.add(d.id()), "禁入区域标识重复或为空");
            shape(d.shape(), contour);
            require(nonnegative(d.x()) && nonnegative(d.y()) && nonnegative(d.clearance()), "禁入区域坐标或间距无效");
            supported(!"POLYGON".equals(d.shape().type()) || d.clearance() == 0, "多边形禁入区暂不支持外扩，请直接提供已包含间距的轮廓");
            require(d.x() < p.width() && d.y() < p.height(), "禁入区域必须与加工区相交");
            if (contour) {
                var intersection = PolygonGeometry.region(d.shape(), d.x(), d.y());
                intersection.intersect(PolygonGeometry.region(p.material().shape(), 0, 0));
                require(PolygonGeometry.area(intersection) > 0, "禁入区域必须与材料实际轮廓相交");
            }
        }
    }
    private static void shape(NestingProblem.Shape shape, boolean contour) {
        if (contour) PolygonGeometry.validate(shape); else rectangle(shape);
    }
}
