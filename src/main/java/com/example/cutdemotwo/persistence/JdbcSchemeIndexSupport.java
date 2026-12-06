package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 排程方案 V19/V21 二级关联索引维护与查询协作者（仅属 {@code persistence} 层）。
 * <p>
 * 全部查询与写入严格按 {@code tenant_id = TenantContext.currentTenantId()} 隔离；
 * 优先走 {@code scheduling_scheme_plan_link} / {@code scheduling_scheme_task_link} B-Tree 索引，
 * 仅对尚未回填关联表的历史遗留行回退至带 {@code NOT EXISTS} 过滤的 {@code LIKE ... ESCAPE '!'}。
 */
final class JdbcSchemeIndexSupport {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate readOnlyTransaction;

    JdbcSchemeIndexSupport(JdbcTemplate jdbc, TransactionTemplate readOnlyTransaction) {
        this.jdbc = jdbc;
        this.readOnlyTransaction = readOnlyTransaction;
    }

    void maintainSchemeLinks(String schemeId, SchedulingScheme scheme) {
        if (schemeId == null || schemeId.isBlank()) return;
        String tenantId = TenantContext.currentTenantId();
        deleteSchemeLinks(schemeId);
        if (scheme == null) return;
        Set<String> planIds = new LinkedHashSet<>();
        for (String pid : scheme.linkedPlanIds()) {
            if (pid != null && !pid.isBlank()) planIds.add(pid.trim());
        }
        for (String pid : planIds) {
            jdbc.update(
                    "INSERT INTO scheduling_scheme_plan_link (tenant_id, scheme_id, plan_id) VALUES (?, ?, ?)",
                    tenantId, schemeId, pid
            );
        }
        Set<String> taskIds = new LinkedHashSet<>();
        for (String tid : scheme.involvedTaskIds()) {
            if (tid != null && !tid.isBlank()) taskIds.add(tid.trim());
        }
        for (String tid : taskIds) {
            jdbc.update(
                    "INSERT INTO scheduling_scheme_task_link (tenant_id, scheme_id, task_id) VALUES (?, ?, ?)",
                    tenantId, schemeId, tid
            );
        }
    }

    void deleteSchemeLinks(String schemeId) {
        if (schemeId == null || schemeId.isBlank()) return;
        String tenantId = TenantContext.currentTenantId();
        jdbc.update("DELETE FROM scheduling_scheme_plan_link WHERE tenant_id = ? AND scheme_id = ?", tenantId, schemeId);
        jdbc.update("DELETE FROM scheduling_scheme_task_link WHERE tenant_id = ? AND scheme_id = ?", tenantId, schemeId);
    }

    void pruneOrphanedSchemeLinks() {
        String tenantId = TenantContext.currentTenantId();
        jdbc.update(
                "DELETE FROM scheduling_scheme_plan_link WHERE tenant_id = ? AND scheme_id NOT IN (SELECT id FROM scheduling_scheme WHERE tenant_id = ?)",
                tenantId, tenantId
        );
        jdbc.update(
                "DELETE FROM scheduling_scheme_task_link WHERE tenant_id = ? AND scheme_id NOT IN (SELECT id FROM scheduling_scheme WHERE tenant_id = ?)",
                tenantId, tenantId
        );
    }

    List<SchedulingScheme> findSchemesForPlanIds(Set<String> planIds, Set<String> taskIds) {
        if (planIds == null || planIds.isEmpty()) return List.of();
        String tenantId = TenantContext.currentTenantId();
        return readOnlyTransaction.execute(status -> {
            Map<String, SchedulingScheme> byId = new LinkedHashMap<>();
            Set<String> remaining = new LinkedHashSet<>(planIds);

            // 1. 优先通过 V19/V21 scheduling_scheme_plan_link B-Tree 索引直接定位
            List<String> planList = new ArrayList<>(remaining);
            for (int i = 0; i < planList.size(); i += 100) {
                List<String> chunk = planList.subList(i, Math.min(planList.size(), i + 100));
                String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
                List<Object> args = new ArrayList<>(chunk.size() + 2);
                args.add(tenantId);
                args.add(tenantId);
                args.addAll(chunk);
                List<SchedulingScheme> found = jdbc.query(
                        "SELECT data_json FROM scheduling_scheme WHERE tenant_id = ? AND id IN (SELECT scheme_id FROM scheduling_scheme_plan_link WHERE tenant_id = ? AND plan_id IN ("
                                + placeholders + ")) ORDER BY sort_order ASC",
                        (rs, idx) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                        args.toArray()
                );
                for (SchedulingScheme sc : found) {
                    byId.put(sc.id(), sc);
                    remaining.removeAll(sc.linkedPlanIds());
                }
            }

            // 2. 若仍有未命中的 planId，补充按 task_id / scheduling_scheme_task_link 索引检索
            if (!remaining.isEmpty() && taskIds != null && !taskIds.isEmpty()) {
                List<String> taskList = new ArrayList<>(taskIds);
                for (int i = 0; i < taskList.size(); i += 100) {
                    List<String> chunk = taskList.subList(i, Math.min(taskList.size(), i + 100));
                    String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
                    List<Object> args = new ArrayList<>(chunk.size() * 2 + 2);
                    args.add(tenantId);
                    args.addAll(chunk);
                    args.add(tenantId);
                    args.addAll(chunk);
                    List<SchedulingScheme> found = jdbc.query(
                            "SELECT data_json FROM scheduling_scheme WHERE tenant_id = ? AND (task_id IN (" + placeholders
                                    + ") OR id IN (SELECT scheme_id FROM scheduling_scheme_task_link WHERE tenant_id = ? AND task_id IN ("
                                    + placeholders + "))) ORDER BY sort_order ASC",
                            (rs, idx) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                            args.toArray()
                    );
                    for (SchedulingScheme sc : found) {
                        byId.put(sc.id(), sc);
                        remaining.removeAll(sc.linkedPlanIds());
                    }
                }
            }

            // 3. 仅针对未建关联索引的历史遗留冷行执行受控 ESCAPE '!' 回退
            for (String pid : new ArrayList<>(remaining)) {
                if (!remaining.contains(pid)) continue;
                SchedulingScheme matched = jdbc.query(
                        "SELECT data_json FROM scheduling_scheme WHERE tenant_id = ? AND NOT EXISTS (SELECT 1 FROM scheduling_scheme_plan_link l WHERE l.tenant_id = scheduling_scheme.tenant_id AND l.scheme_id = scheduling_scheme.id) AND data_json LIKE ? ESCAPE '!' ORDER BY sort_order ASC",
                        (org.springframework.jdbc.core.ResultSetExtractor<SchedulingScheme>) rs -> {
                            while (rs.next()) {
                                SchedulingScheme sc = JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class);
                                if (sc.linkedPlanIds().contains(pid)) return sc;
                            }
                            return null;
                        },
                        tenantId,
                        JdbcColdArchiveQueries.escapeLikeJsonQuoted(pid)
                );
                if (matched != null) {
                    byId.put(matched.id(), matched);
                    remaining.removeAll(matched.linkedPlanIds());
                }
            }
            return List.copyOf(byId.values());
        });
    }

    List<SchedulingScheme> findActiveSchemesByPlanId(String planId) {
        if (planId == null || planId.isBlank()) return List.of();
        String tenantId = TenantContext.currentTenantId();
        String clean = planId.trim();
        List<SchedulingScheme> indexed = jdbc.query(
                "SELECT data_json FROM scheduling_scheme WHERE tenant_id = ? AND state NOT IN ('CANCELLED','REVERSED') AND id IN (SELECT scheme_id FROM scheduling_scheme_plan_link WHERE tenant_id = ? AND plan_id = ?) ORDER BY sort_order ASC",
                (rs, i) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                tenantId, tenantId, clean
        );
        if (!indexed.isEmpty()) {
            return indexed.stream().filter(sc -> sc.linkedPlanIds().contains(clean)).toList();
        }
        List<SchedulingScheme> legacy = jdbc.query(
                "SELECT data_json FROM scheduling_scheme WHERE tenant_id = ? AND state NOT IN ('CANCELLED','REVERSED') AND NOT EXISTS (SELECT 1 FROM scheduling_scheme_plan_link l WHERE l.tenant_id = scheduling_scheme.tenant_id AND l.scheme_id = scheduling_scheme.id) AND data_json LIKE ? ESCAPE '!' ORDER BY sort_order ASC",
                (rs, i) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                tenantId,
                JdbcColdArchiveQueries.escapeLikeJsonQuoted(clean)
        );
        return legacy.stream().filter(sc -> sc.linkedPlanIds().contains(clean)).toList();
    }

    List<SchedulingScheme> querySchemes(String stateFilter, String taskIdFilter) {
        String tenantId = TenantContext.currentTenantId();
        StringBuilder base = new StringBuilder("SELECT data_json FROM scheduling_scheme WHERE tenant_id = ?");
        List<Object> baseArgs = new ArrayList<>();
        baseArgs.add(tenantId);
        if (stateFilter != null && !stateFilter.isBlank() && !"ALL".equalsIgnoreCase(stateFilter)) {
            base.append(" AND state = ?");
            baseArgs.add(stateFilter.trim().toUpperCase(Locale.ROOT));
        }
        String cleanTaskId = (taskIdFilter == null || taskIdFilter.isBlank()) ? null : taskIdFilter.trim();
        if (cleanTaskId == null) {
            base.append(" ORDER BY sort_order ASC");
            return jdbc.query(base.toString(),
                    (rs, i) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                    baseArgs.toArray());
        }
        List<Object> indexedArgs = new ArrayList<>(baseArgs);
        indexedArgs.add(cleanTaskId);
        indexedArgs.add(tenantId);
        indexedArgs.add(cleanTaskId);
        List<SchedulingScheme> indexed = jdbc.query(
                base + " AND (task_id = ? OR id IN (SELECT scheme_id FROM scheduling_scheme_task_link WHERE tenant_id = ? AND task_id = ?)) ORDER BY sort_order ASC",
                (rs, i) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                indexedArgs.toArray()
        );
        if (!indexed.isEmpty()) {
            return indexed.stream().filter(s -> s.involvesTask(cleanTaskId)).toList();
        }
        List<Object> legacyArgs = new ArrayList<>(baseArgs);
        legacyArgs.add(JdbcColdArchiveQueries.escapeLikeJsonQuoted(cleanTaskId));
        List<SchedulingScheme> legacy = jdbc.query(
                base + " AND NOT EXISTS (SELECT 1 FROM scheduling_scheme_task_link l WHERE l.tenant_id = scheduling_scheme.tenant_id AND l.scheme_id = scheduling_scheme.id) AND data_json LIKE ? ESCAPE '!' ORDER BY sort_order ASC",
                (rs, i) -> JsonMapperSupport.DEFAULT.readValue(rs.getString(1), SchedulingScheme.class),
                legacyArgs.toArray()
        );
        return legacy.stream().filter(s -> s.involvesTask(cleanTaskId)).toList();
    }

    long countActiveSchemesForTask(String taskId) {
        if (taskId == null || taskId.isBlank()) return 0L;
        String tenantId = TenantContext.currentTenantId();
        String clean = taskId.trim();
        Long indexed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM scheduling_scheme WHERE tenant_id = ? AND state NOT IN ('CANCELLED','REVERSED') AND (task_id = ? OR id IN (SELECT scheme_id FROM scheduling_scheme_task_link WHERE tenant_id = ? AND task_id = ?))",
                Long.class,
                tenantId,
                clean,
                tenantId,
                clean
        );
        if (indexed != null && indexed > 0L) {
            return indexed;
        }
        Long legacy = jdbc.queryForObject(
                "SELECT COUNT(*) FROM scheduling_scheme WHERE tenant_id = ? AND state NOT IN ('CANCELLED','REVERSED') AND NOT EXISTS (SELECT 1 FROM scheduling_scheme_task_link l WHERE l.tenant_id = scheduling_scheme.tenant_id AND l.scheme_id = scheduling_scheme.id) AND data_json LIKE ? ESCAPE '!'",
                Long.class,
                tenantId,
                JdbcColdArchiveQueries.escapeLikeJsonQuoted(clean)
        );
        return legacy == null ? 0L : legacy;
    }
}
