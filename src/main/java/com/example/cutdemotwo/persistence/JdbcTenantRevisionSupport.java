package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * JDBC 租户版本行协作者（仅属 {@code persistence} 层）：
 * <ul>
 *   <li>{@code "default"} 租户严格沿用 {@code cutdemo_revision WHERE id = 1}，保证所有存量测试与直接 SQL 夹具 100% 兼容；</li>
 *   <li>非 {@code "default"} 租户读写 {@code saas_tenant_revision WHERE tenant_id = ?}，首次写入自动原子初始化。</li>
 * </ul>
 */
final class JdbcTenantRevisionSupport {
    private static final int DEFAULT_REMNANT_SEQ = 10;
    private static final int DEFAULT_DEFECT_SEQ = 20;

    record RevisionRow(long revision, int remnantSeq, int defectSeq) {}

    private JdbcTenantRevisionSupport() {}

    static String currentTenantId() {
        return TenantContext.currentTenantId();
    }

    static boolean isDefault(String tenantId) {
        return TenantContext.DEFAULT_TENANT_ID.equals(tenantId);
    }

    static long queryCurrentRevision(JdbcTemplate jdbc, String tenantId) {
        List<Long> rows = isDefault(tenantId)
                ? jdbc.query("SELECT revision FROM cutdemo_revision WHERE id = 1", (rs, idx) -> rs.getLong(1))
                : jdbc.query("SELECT revision FROM saas_tenant_revision WHERE tenant_id = ?", (rs, idx) -> rs.getLong(1), tenantId);
        return rows.isEmpty() ? 0L : rows.get(0);
    }

    static RevisionRow queryRevisionRow(JdbcTemplate jdbc, String tenantId) {
        List<RevisionRow> rows = isDefault(tenantId)
                ? jdbc.query(
                        "SELECT revision, remnant_seq, defect_seq FROM cutdemo_revision WHERE id = 1",
                        (rs, idx) -> new RevisionRow(rs.getLong(1), rs.getInt(2), rs.getInt(3)))
                : jdbc.query(
                        "SELECT revision, remnant_seq, defect_seq FROM saas_tenant_revision WHERE tenant_id = ?",
                        (rs, idx) -> new RevisionRow(rs.getLong(1), rs.getInt(2), rs.getInt(3)),
                        tenantId);
        if (rows.isEmpty()) {
            return new RevisionRow(0L, DEFAULT_REMNANT_SEQ, DEFAULT_DEFECT_SEQ);
        }
        return rows.get(0);
    }

    static int compareAndIncrementRevision(
            JdbcTemplate jdbc,
            String tenantId,
            int remnantSeq,
            int defectSeq,
            long expectedRevision
    ) {
        if (isDefault(tenantId)) {
            return jdbc.update(
                    "UPDATE cutdemo_revision SET revision = revision + 1, remnant_seq = ?, defect_seq = ? WHERE id = 1 AND revision = ?",
                    remnantSeq, defectSeq, expectedRevision
            );
        }
        int changed = jdbc.update(
                "UPDATE saas_tenant_revision SET revision = revision + 1, remnant_seq = ?, defect_seq = ? WHERE tenant_id = ? AND revision = ?",
                remnantSeq, defectSeq, tenantId, expectedRevision
        );
        if (changed == 1 || expectedRevision != 0L) {
            return changed;
        }
        List<Long> existing = jdbc.query(
                "SELECT revision FROM saas_tenant_revision WHERE tenant_id = ?",
                (rs, idx) -> rs.getLong(1),
                tenantId
        );
        if (!existing.isEmpty()) {
            return 0;
        }
        try {
            return jdbc.update(
                    "INSERT INTO saas_tenant_revision (tenant_id, revision, remnant_seq, defect_seq) VALUES (?, 1, ?, ?)",
                    tenantId, remnantSeq, defectSeq
            );
        } catch (DuplicateKeyException concurrentFirstWrite) {
            return 0;
        }
    }
}
