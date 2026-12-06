package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * JDBC 模式企业自定义契约包持久化存储（MySQL 8.4 与兼容测试 H2 双支持）：
 * 仅读写 {@code custom_constraint_pack} 独立表，绝不读写库存表或递增库存 revision。
 */
public final class JdbcConstraintPackStore implements ConstraintPackStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public JdbcConstraintPackStore(DataSource source) {
        JdbcStoreSupport.DbHandle db = JdbcStoreSupport.init(
                source, "自定义契约包数据库存储仅支持 MySQL 与兼容测试 H2，当前驱动：", 5
        );
        this.jdbc = db.jdbc();
        this.transaction = db.tx();
    }

    @Override
    public List<ConstraintPackDescriptor> listAll() {
        String tenantId = TenantContext.currentTenantId();
        return List.copyOf(jdbc.query(
                "SELECT pack_id, name, description, supported_modes_json, pack_json "
                        + "FROM custom_constraint_pack WHERE tenant_id=? ORDER BY updated_at DESC, pack_id ASC",
                (rs, idx) -> mapRow(rs),
                tenantId
        ));
    }

    @Override
    public Optional<ConstraintPackDescriptor> find(String packId) {
        if (packId == null || !packId.matches(FileConstraintPackStore.VALID_PACK_ID_PATTERN)) {
            return Optional.empty();
        }
        String tenantId = TenantContext.currentTenantId();
        List<ConstraintPackDescriptor> rows = jdbc.query(
                "SELECT pack_id, name, description, supported_modes_json, pack_json "
                        + "FROM custom_constraint_pack WHERE tenant_id=? AND pack_id=?",
                (rs, idx) -> mapRow(rs),
                tenantId,
                packId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public ConstraintPackDescriptor save(ConstraintPackDescriptor descriptor, String actor) {
        Objects.requireNonNull(descriptor, "descriptor");
        String packId = descriptor.packId();
        if (packId == null || !packId.matches(FileConstraintPackStore.VALID_PACK_ID_PATTERN)) {
            throw new IllegalArgumentException("自定义契约包标识不合法");
        }
        String tenantId = TenantContext.currentTenantId();
        ConstraintPackDescriptor normalized = new ConstraintPackDescriptor(
                packId, descriptor.name(), descriptor.description(), descriptor.supportedModes(),
                descriptor.pack(), Boolean.FALSE
        );
        String cleanActor = (actor == null || actor.isBlank()) ? "LOCAL" : actor.trim();
        long now = System.currentTimeMillis();
        String modesJson = JdbcStoreSupport.writeJson(normalized.supportedModes());
        String packJson = JdbcStoreSupport.writeJson(normalized.pack());

        return transaction.execute(status -> {
            int updated = jdbc.update(
                    "UPDATE custom_constraint_pack SET name=?, description=?, supported_modes_json=?, "
                            + "pack_json=?, updated_by=?, updated_at=? WHERE tenant_id=? AND pack_id=?",
                    normalized.name(), normalized.description(), modesJson, packJson,
                    cleanActor, now, tenantId, packId
            );
            if (updated == 0) {
                jdbc.update(
                        "INSERT INTO custom_constraint_pack(tenant_id, pack_id, name, description, supported_modes_json, "
                                + "pack_json, created_by, created_at, updated_by, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                        tenantId, packId, normalized.name(), normalized.description(), modesJson, packJson,
                        cleanActor, now, cleanActor, now
                );
            }
            return normalized;
        });
    }

    @Override
    public boolean delete(String packId) {
        if (packId == null || !packId.matches(FileConstraintPackStore.VALID_PACK_ID_PATTERN)) {
            return false;
        }
        String tenantId = TenantContext.currentTenantId();
        Integer deleted = transaction.execute(status ->
                jdbc.update("DELETE FROM custom_constraint_pack WHERE tenant_id=? AND pack_id=?", tenantId, packId)
        );
        return deleted != null && deleted > 0;
    }

    private static ConstraintPackDescriptor mapRow(ResultSet rs) throws SQLException {
        return new ConstraintPackDescriptor(
                rs.getString("pack_id"),
                rs.getString("name"),
                rs.getString("description"),
                JsonMapperSupport.DEFAULT.readValue(rs.getString("supported_modes_json"), JsonMapperSupport.STRING_LIST_TYPE),
                JdbcStoreSupport.readJson(rs.getString("pack_json"), ConstraintPack.class),
                Boolean.FALSE
        );
    }
}
