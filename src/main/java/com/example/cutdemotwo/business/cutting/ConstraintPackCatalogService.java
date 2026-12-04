package com.example.cutdemotwo.business.cutting;

import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.persistence.ConstraintPackStore;
import com.example.cutdemotwo.persistence.FileConstraintPackStore;
import com.example.cutdemotwo.persistence.InventoryConflictException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 行业契约包目录与企业自定义契约包 CRUD 领域服务：
 * <ul>
 *   <li>对外统一提供 4 套只读受保护内置标准契约包（固定排前 4 位）+ 企业持久化自定义契约包；</li>
 *   <li>严格保护内置标识（curtain / board / garment / sheet-metal）及保留字（none / custom）不可覆盖或删除；</li>
 *   <li>为工作台试排与多料联排编排器提供 {@link #resolvePack(String, ConstraintPack)} 统一解析入口。</li>
 * </ul>
 */
@Service
public class ConstraintPackCatalogService {
    private static final Set<String> RESERVED_IDS = Set.of(
            "none", "custom",
            ConstraintPack.ID_CURTAIN,
            ConstraintPack.ID_BOARD,
            ConstraintPack.ID_GARMENT,
            ConstraintPack.ID_SHEET_METAL
    );
    private static final Set<String> VALID_MODES = Set.of("CROSSCUT", "GUILLOTINE", "ORTHOGONAL", "CONTOUR");
    private static final List<String> DEFAULT_MODES = List.of("GUILLOTINE", "ORTHOGONAL", "CONTOUR", "CROSSCUT");

    public record UpsertConstraintPackRequest(
            String packId,
            String name,
            String description,
            List<String> supportedModes,
            ConstraintPack pack
    ) {}

    private final ConstraintPackStore store;

    public ConstraintPackCatalogService(ConstraintPackStore store) {
        this.store = Objects.requireNonNull(store, "constraintPackStore");
    }

    /** 列出合并目录：前 4 条固定为内置标准契约包（builtIn=true），后接企业自定义契约包（builtIn=false）。 */
    public List<ConstraintPackDescriptor> listCatalog() {
        List<ConstraintPackDescriptor> standard = ConstraintPackDescriptor.standardCatalog();
        List<ConstraintPackDescriptor> custom = store.listAll();
        if (custom.isEmpty()) {
            return standard;
        }
        List<ConstraintPackDescriptor> merged = new ArrayList<>(standard.size() + custom.size());
        merged.addAll(standard);
        merged.addAll(custom);
        return List.copyOf(merged);
    }

    /** 按 packId 查询标准或企业自定义契约包描述。 */
    public Optional<ConstraintPackDescriptor> findById(String packId) {
        if (packId == null || packId.isBlank()) {
            return Optional.empty();
        }
        String key = packId.trim();
        Optional<ConstraintPackDescriptor> standard = ConstraintPackDescriptor.findStandardById(key);
        if (standard.isPresent()) {
            return standard;
        }
        return store.find(key);
    }

    /** 统一解析编排请求中的契约包：显式内联对象优先，否则按 packId 从标准+自定义目录加载。 */
    public ConstraintPack resolvePack(String packId, ConstraintPack inlinePack) {
        if (inlinePack != null) {
            ConstraintPack.validatePrimitives(inlinePack);
            return inlinePack;
        }
        if (packId == null || packId.isBlank() || "none".equalsIgnoreCase(packId.trim())) {
            return null;
        }
        String cleanId = packId.trim();
        return findById(cleanId)
                .map(ConstraintPackDescriptor::pack)
                .orElseThrow(() -> new IllegalArgumentException("未找到指定的行业契约包: " + cleanId));
    }

    public ConstraintPackDescriptor createCustomPack(UpsertConstraintPackRequest req, String actor) {
        if (req == null) {
            throw new IllegalArgumentException("契约包创建请求不能为空");
        }
        String packId = normalizeCustomPackId(req.packId());
        if (RESERVED_IDS.contains(packId)) {
            throw new InventoryConflictException("契约包标识「" + packId + "」为内置标准或系统保留标识，禁止覆盖");
        }
        if (store.find(packId).isPresent()) {
            throw new InventoryConflictException("自定义契约包「" + packId + "」已存在，请改用更新接口或更换标识");
        }
        ConstraintPackDescriptor descriptor = buildValidatedDescriptor(packId, req);
        return store.save(descriptor, actor);
    }

    public ConstraintPackDescriptor updateCustomPack(String rawPackId, UpsertConstraintPackRequest req, String actor) {
        if (req == null) {
            throw new IllegalArgumentException("契约包更新请求不能为空");
        }
        String packId = normalizePathPackId(rawPackId);
        if (RESERVED_IDS.contains(packId)) {
            throw new InventoryConflictException("内置标准契约包「" + packId + "」为只读受保护项，禁止修改");
        }
        if (store.find(packId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "自定义契约包不存在: " + packId);
        }
        if (req.packId() != null && !req.packId().isBlank() && !packId.equals(req.packId().trim())) {
            throw new IllegalArgumentException("路径参数 packId 与请求体 packId 不一致");
        }
        ConstraintPackDescriptor descriptor = buildValidatedDescriptor(packId, req);
        return store.save(descriptor, actor);
    }

    public Map<String, Object> deleteCustomPack(String rawPackId) {
        String packId = normalizePathPackId(rawPackId);
        if (RESERVED_IDS.contains(packId)) {
            throw new InventoryConflictException("内置标准契约包「" + packId + "」为只读受保护项，禁止删除");
        }
        boolean deleted = store.delete(packId);
        if (!deleted) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "自定义契约包不存在: " + packId);
        }
        return Map.of("deleted", true, "packId", packId);
    }

    private static ConstraintPackDescriptor buildValidatedDescriptor(String packId, UpsertConstraintPackRequest req) {
        String name = req.name() != null ? req.name().trim()
                : (req.pack() != null && req.pack().name() != null ? req.pack().name().trim() : "");
        if (name.isEmpty() || name.length() > 80) {
            throw new IllegalArgumentException("契约包名称不能为空且长度不能超过 80 个字符");
        }
        String description = req.description() == null ? "" : req.description().trim();
        if (description.length() > 500) {
            throw new IllegalArgumentException("契约包说明长度不能超过 500 个字符");
        }
        List<String> modes = normalizeModes(req.supportedModes());
        ConstraintPack rawPack = req.pack();
        if (rawPack == null) {
            throw new IllegalArgumentException("契约包原语配置 pack 不能为空");
        }
        ConstraintPack normalizedPack = new ConstraintPack(
                packId,
                name,
                rawPack.trimLeftMm(),
                rawPack.trimRightMm(),
                rawPack.trimTopMm(),
                rawPack.trimBottomMm(),
                rawPack.commonEdgeBonus(),
                rawPack.stagnationMs(),
                rawPack.kitBindingEnabled(),
                rawPack.leadInMm(),
                rawPack.thermalSpreadRadiusMm(),
                rawPack.enforceWoodGrain(),
                rawPack.edgeBandingAllowanceMm(),
                rawPack.microJointMinEdgeMm()
        );
        ConstraintPack.validatePrimitives(normalizedPack);
        return new ConstraintPackDescriptor(packId, name, description, modes, normalizedPack, Boolean.FALSE);
    }

    private static List<String> normalizeModes(List<String> rawModes) {
        if (rawModes == null || rawModes.isEmpty()) {
            return DEFAULT_MODES;
        }
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String m : rawModes) {
            if (m == null || m.isBlank()) continue;
            String upper = m.trim().toUpperCase(Locale.ROOT);
            if (!VALID_MODES.contains(upper)) {
                throw new IllegalArgumentException("不支持的适用工艺模式: " + m + "（仅支持 CROSSCUT/GUILLOTINE/ORTHOGONAL/CONTOUR）");
            }
            cleaned.add(upper);
        }
        return cleaned.isEmpty() ? DEFAULT_MODES : List.copyOf(cleaned);
    }

    private static String normalizeCustomPackId(String raw) {
        String clean = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!clean.matches(FileConstraintPackStore.VALID_PACK_ID_PATTERN)) {
            throw new IllegalArgumentException("自定义契约包标识必须为 2–64 位小写字母、数字、连字符或下划线，且以字母或数字开头");
        }
        return clean;
    }

    private static String normalizePathPackId(String raw) {
        String clean = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("契约包标识不能为空");
        }
        return clean;
    }
}
