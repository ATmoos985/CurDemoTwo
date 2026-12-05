package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.business.model.CutReportCompletionProjection;
import com.example.cutdemotwo.business.model.CuttingPlan;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.ExecutionOrder;
import com.example.cutdemotwo.business.model.InventoryCount;
import com.example.cutdemotwo.business.model.InventoryEvent;
import com.example.cutdemotwo.business.model.InventoryLedgerEntry;
import com.example.cutdemotwo.business.model.InventoryReceiptDocument;
import com.example.cutdemotwo.business.model.InventoryTransfer;
import com.example.cutdemotwo.business.model.MaterialIssueDocument;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.QualityDisposition;
import com.example.cutdemotwo.business.model.QualityReleaseDocument;
import com.example.cutdemotwo.business.model.RemnantStock;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * JDBC 热冷数据分离与按需分页/点查协作者（仅属 persistence 层，绝不反向依赖 JdbcInventoryStore）。
 * 全部 SQL 查询与关联索引写入严格按 {@code tenant_id = TenantContext.currentTenantId()} 隔离。
 */
final class JdbcColdArchiveQueries {
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final TransactionTemplate readOnlyTransaction;
    private final ObjectMapper json;
    private final JdbcSchemeIndexSupport schemeIndexes;

    JdbcColdArchiveQueries(JdbcTemplate jdbc, TransactionTemplate readOnlyTransaction, ObjectMapper json) {
        this.jdbc = jdbc;
        this.readOnlyTransaction = readOnlyTransaction;
        this.json = json;
        this.schemeIndexes = new JdbcSchemeIndexSupport(jdbc, readOnlyTransaction, json);
    }

    void maintainSchemeLinks(String schemeId, SchedulingScheme scheme) {
        schemeIndexes.maintainSchemeLinks(schemeId, scheme);
    }

    void deleteSchemeLinks(String schemeId) {
        schemeIndexes.deleteSchemeLinks(schemeId);
    }

    void pruneOrphanedSchemeLinks() {
        schemeIndexes.pruneOrphanedSchemeLinks();
    }

    HotColdModels.HotInventoryBootstrap loadHotSnapshot() {
        String tenantId = TenantContext.currentTenantId();
        return readOnlyTransaction.execute(status -> {
            JdbcTenantRevisionSupport.RevisionRow meta = JdbcTenantRevisionSupport.queryRevisionRow(jdbc, tenantId);
            if (meta.revision() == 0) {
                return null;
            }
            Long maxLedgerSeq = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(entry_sequence), 0) FROM inventory_ledger WHERE tenant_id = ?", Long.class, tenantId);
            Long maxOutboxSeq = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(event_sequence), 0) FROM inventory_outbox WHERE tenant_id = ?", Long.class, tenantId);
            List<String> headIds = jdbc.query(
                    "SELECT id FROM inventory_outbox WHERE tenant_id = ? AND event_sequence = 1",
                    (rs, i) -> rs.getString(1), tenantId);
            String headId = headIds.isEmpty() ? null : headIds.get(0);

            List<HotColdModels.OrderedEntry<ExecutionOrder>> hotExecs = orderedRows(
                    "SELECT id, sort_order, data_json FROM execution_order WHERE tenant_id = ? AND state NOT IN ('REPORTED','CANCELLED','REVERSED','FAILED') ORDER BY sort_order",
                    ExecutionOrder.class, tenantId);
            List<HotColdModels.OrderedEntry<SchedulingScheme>> hotSchemes = orderedRows(
                    "SELECT id, sort_order, data_json FROM scheduling_scheme WHERE tenant_id = ? AND state IN ('AWAITING_ROLL','READY_TO_CUT','DISPATCHED_MES') ORDER BY sort_order",
                    SchedulingScheme.class, tenantId);
            List<HotColdModels.OrderedEntry<CuttingPlan>> hotPlans = orderedRows(
                    "SELECT id, sort_order, data_json FROM cutting_plan WHERE tenant_id = ? AND status = 'PENDING' ORDER BY sort_order",
                    CuttingPlan.class, tenantId);

            Set<String> loadedPlanIds = new LinkedHashSet<>();
            hotPlans.forEach(p -> loadedPlanIds.add(p.id()));
            Set<String> extraPlanIds = new LinkedHashSet<>();
            hotExecs.forEach(e -> { if (!loadedPlanIds.contains(e.value().planId())) extraPlanIds.add(e.value().planId()); });
            hotSchemes.forEach(s -> {
                for (String pid : s.value().linkedPlanIds()) {
                    if (!loadedPlanIds.contains(pid)) extraPlanIds.add(pid);
                }
            });
            if (!extraPlanIds.isEmpty()) {
                hotPlans.addAll(loadOrderedByIds("cutting_plan", extraPlanIds, CuttingPlan.class, tenantId));
            }

            List<HotColdModels.OrderedEntry<MotherRollInfo>> hotRolls = orderedRows(
                    "SELECT id, sort_order, data_json FROM mother_roll WHERE tenant_id = ? AND remaining_mm > 0.001 ORDER BY sort_order",
                    MotherRollInfo.class, tenantId);
            List<HotColdModels.OrderedEntry<RemnantStock>> hotRemnants = orderedRows(
                    "SELECT id, sort_order, data_json FROM remnant_stock WHERE tenant_id = ? AND status IN ('AVAILABLE','QUARANTINED','LOST') ORDER BY sort_order",
                    RemnantStock.class, tenantId);

            Set<String> loadedRollIds = new LinkedHashSet<>();
            hotRolls.forEach(r -> loadedRollIds.add(r.id()));
            Set<String> loadedRemnantIds = new LinkedHashSet<>();
            hotRemnants.forEach(r -> loadedRemnantIds.add(r.id()));

            Set<String> extraRollIds = new LinkedHashSet<>();
            Set<String> extraRemnantIds = new LinkedHashSet<>();
            Set<String> hotRefTaskIds = new LinkedHashSet<>();
            for (var e : hotExecs) {
                hotRefTaskIds.add(e.value().taskId());
                if ("roll".equalsIgnoreCase(e.value().materialType()) && !loadedRollIds.contains(e.value().materialId())) {
                    extraRollIds.add(e.value().materialId());
                } else if ("remnant".equalsIgnoreCase(e.value().materialType()) && !loadedRemnantIds.contains(e.value().materialId())) {
                    extraRemnantIds.add(e.value().materialId());
                }
            }
            for (var s : hotSchemes) {
                hotRefTaskIds.addAll(s.value().involvedTaskIds());
                if (s.value().rollId() != null && !loadedRollIds.contains(s.value().rollId())) extraRollIds.add(s.value().rollId());
                if (s.value().remnantId() != null && !loadedRemnantIds.contains(s.value().remnantId())) extraRemnantIds.add(s.value().remnantId());
            }
            for (var p : hotPlans) {
                if (p.value().request().getTaskId() != null) hotRefTaskIds.add(p.value().request().getTaskId());
                if ("PENDING".equals(p.value().status())) {
                    if (p.value().request().getRollId() != null && !loadedRollIds.contains(p.value().request().getRollId())) {
                        extraRollIds.add(p.value().request().getRollId());
                    }
                    if (p.value().request().getSourceRemnantId() != null && !loadedRemnantIds.contains(p.value().request().getSourceRemnantId())) {
                        extraRemnantIds.add(p.value().request().getSourceRemnantId());
                    }
                }
            }
            if (!extraRollIds.isEmpty()) hotRolls.addAll(loadOrderedByIds("mother_roll", extraRollIds, MotherRollInfo.class, tenantId));
            if (!extraRemnantIds.isEmpty()) hotRemnants.addAll(loadOrderedByIds("remnant_stock", extraRemnantIds, RemnantStock.class, tenantId));

            List<HotColdModels.OrderedEntry<CuttingTask>> hotTasks = loadHotTasks(hotRefTaskIds, tenantId);
            Map<String, Long> activeCountRevisions = loadActiveCountRevisions(hotRolls, hotRemnants, tenantId);

            return new HotColdModels.HotInventoryBootstrap(
                    meta.revision(),
                    meta.remnantSeq(),
                    meta.defectSeq(),
                    maxLedgerSeq == null ? 0L : maxLedgerSeq,
                    maxOutboxSeq == null ? 0L : maxOutboxSeq,
                    headId,
                    hotRolls, hotRemnants, hotTasks, hotPlans, hotExecs, hotSchemes,
                    activeCountRevisions,
                    nextSortOrder("mother_roll", tenantId),
                    nextSortOrder("remnant_stock", tenantId),
                    nextSortOrder("cutting_task", tenantId),
                    nextSortOrder("cutting_plan", tenantId),
                    nextSortOrder("cut_report", tenantId),
                    nextSortOrder("execution_order", tenantId),
                    nextSortOrder("scheduling_scheme", tenantId)
            );
        });
    }

    private List<HotColdModels.OrderedEntry<CuttingTask>> loadHotTasks(Set<String> hotRefTaskIds, String tenantId) {
        List<HotColdModels.OrderedEntry<CuttingTask>> result = new ArrayList<>();
        int offset = 0;
        int batch = 100;
        while (true) {
            List<HotColdModels.OrderedEntry<CuttingTask>> page = jdbc.query(
                    "SELECT id, sort_order, data_json FROM cutting_task WHERE tenant_id = ? ORDER BY sort_order LIMIT ? OFFSET ?",
                    (rs, i) -> new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), json.readValue(rs.getString(3), CuttingTask.class)),
                    tenantId, batch, offset
            );
            if (page.isEmpty()) break;
            List<HotColdModels.OrderedEntry<CuttingTask>> needCheck = new ArrayList<>();
            for (var item : page) {
                if (hotRefTaskIds.contains(item.id())) {
                    result.add(item);
                } else {
                    needCheck.add(item);
                }
            }
            if (!needCheck.isEmpty()) {
                Map<String, Map<String, Integer>> completedByTask = loadCompletedForTasks(
                        needCheck.stream().map(HotColdModels.OrderedEntry::id).toList(), tenantId);
                for (var item : needCheck) {
                    CuttingTask task = item.value();
                    Map<String, Integer> done = completedByTask.getOrDefault(task.id(), Map.of());
                    boolean finished = !task.demands().isEmpty() && task.demands().stream()
                            .allMatch(line -> done.getOrDefault(String.valueOf(line.id()), 0) >= line.quantity());
                    if (!finished) {
                        result.add(item);
                    }
                }
            }
            if (page.size() < batch) break;
            offset += batch;
        }
        return result;
    }

    private Map<String, Map<String, Integer>> loadCompletedForTasks(List<String> taskIds, String tenantId) {
        if (taskIds.isEmpty()) return Map.of();
        Set<String> taskIdSet = new LinkedHashSet<>(taskIds);
        List<String> distinctIds = new ArrayList<>(taskIdSet);
        Map<String, Map<String, Integer>> completedByTask = new HashMap<>();
        for (int i = 0; i < distinctIds.size(); i += 200) {
            List<String> chunk = distinctIds.subList(i, Math.min(distinctIds.size(), i + 200));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() * 2 + 2);
            args.add(tenantId);
            args.addAll(chunk);
            args.add(tenantId);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT data_json FROM cut_report WHERE tenant_id = ? AND status <> 'REVERSED' AND (task_id IN (" + placeholders
                            + ") OR id IN (SELECT report_id FROM cut_report_task_link WHERE tenant_id = ? AND task_id IN (" + placeholders + ")))",
                    rs -> {
                        Map<String, Object> receipt = json.readValue(rs.getString(1), MAP_TYPE);
                        for (String tid : extractReceiptTaskIds(receipt)) {
                            if (taskIdSet.contains(tid)) {
                                accumulateReceiptCompletion(receipt, tid, completedByTask.computeIfAbsent(tid, k -> new HashMap<>()));
                            }
                        }
                    },
                    args.toArray()
            );
        }
        return completedByTask;
    }

    private static Set<String> extractReceiptTaskIds(Map<String, Object> receipt) {
        if (receipt == null) return Set.of();
        if (receipt.get("taskDemandQuantities") instanceof Map<?, ?> multi) {
            Set<String> ids = new LinkedHashSet<>();
            for (Object k : multi.keySet()) {
                if (k != null && !k.toString().isBlank()) ids.add(k.toString());
            }
            return ids;
        }
        if (receipt.get("taskId") instanceof String tid && !tid.isBlank()) {
            return Set.of(tid);
        }
        return Set.of();
    }

    private void accumulateReceiptCompletion(Map<String, Object> receipt, String taskId, Map<String, Integer> target) {
        CutReportCompletionProjection.accumulateCompletedForTask(receipt, taskId, target, json);
    }

    private Map<String, Long> loadActiveCountRevisions(
            List<HotColdModels.OrderedEntry<MotherRollInfo>> hotRolls,
            List<HotColdModels.OrderedEntry<RemnantStock>> hotRemnants,
            String tenantId
    ) {
        Map<String, Long> result = new HashMap<>();
        queryMaxCountRevisions("roll", hotRolls.stream().map(HotColdModels.OrderedEntry::id).toList(), tenantId, result);
        queryMaxCountRevisions("remnant", hotRemnants.stream().map(HotColdModels.OrderedEntry::id).toList(), tenantId, result);
        return result;
    }

    private void queryMaxCountRevisions(String type, List<String> ids, String tenantId, Map<String, Long> out) {
        for (int i = 0; i < ids.size(); i += 100) {
            List<String> chunk = ids.subList(i, Math.min(ids.size(), i + 100));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 2);
            args.add(tenantId);
            args.add(type);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT material_id, MAX(inventory_revision) FROM inventory_count_material_link WHERE tenant_id = ? AND material_type = ? AND material_id IN ("
                            + placeholders + ") GROUP BY material_id",
                    rs -> {
                        out.put(type + "/" + rs.getString(1), rs.getLong(2));
                    },
                    args.toArray()
            );
        }
    }

    void maintainCutReportLinks(String reportId, Map<String, Object> receipt) {
        String tenantId = TenantContext.currentTenantId();
        jdbc.update("DELETE FROM cut_report_task_link WHERE tenant_id = ? AND report_id = ?", tenantId, reportId);
        Set<String> taskIds = new LinkedHashSet<>();
        if (receipt.get("taskId") instanceof String s && !s.isBlank()) taskIds.add(s);
        if (receipt.get("taskDemandQuantities") instanceof Map<?, ?> multi) {
            for (Object k : multi.keySet()) {
                if (k != null && !k.toString().isBlank()) taskIds.add(k.toString());
            }
        }
        for (String tid : taskIds) {
            jdbc.update(
                    "INSERT INTO cut_report_task_link (tenant_id, report_id, task_id) VALUES (?, ?, ?)",
                    tenantId, reportId, tid
            );
        }
    }

    void pruneOrphanedCutReportLinks() {
        String tenantId = TenantContext.currentTenantId();
        jdbc.update(
                "DELETE FROM cut_report_task_link WHERE tenant_id = ? AND report_id NOT IN (SELECT id FROM cut_report WHERE tenant_id = ?)",
                tenantId, tenantId
        );
    }

    void maintainTransferLinks(InventoryTransfer doc) {
        String tenantId = TenantContext.currentTenantId();
        Set<String> seen = new LinkedHashSet<>();
        for (var line : doc.lines()) {
            if (seen.add(line.type() + "/" + line.id())) {
                jdbc.update(
                        "INSERT INTO inventory_transfer_material_link (tenant_id, transfer_id, material_type, material_id) VALUES (?, ?, ?, ?)",
                        tenantId, doc.id(), line.type(), line.id()
                );
            }
        }
    }

    void maintainCountLinks(InventoryCount doc) {
        String tenantId = TenantContext.currentTenantId();
        Set<String> seen = new LinkedHashSet<>();
        for (var line : doc.lines()) {
            if (seen.add(line.type() + "/" + line.id())) {
                jdbc.update(
                        "INSERT INTO inventory_count_material_link (tenant_id, count_id, material_type, material_id, inventory_revision) VALUES (?, ?, ?, ?, ?)",
                        tenantId, doc.id(), line.type(), line.id(), doc.inventoryRevision()
                );
            }
        }
    }

    void maintainReceiptLinks(InventoryReceiptDocument doc) {
        String tenantId = TenantContext.currentTenantId();
        Set<String> seen = new LinkedHashSet<>();
        for (var line : doc.lines()) {
            if (line.rollId() != null && seen.add(line.rollId())) {
                jdbc.update(
                        "INSERT INTO inventory_receipt_roll_link (tenant_id, receipt_id, roll_id) VALUES (?, ?, ?)",
                        tenantId, doc.id(), line.rollId()
                );
            }
        }
    }

    // ==================== Ledger & Outbox 查询 ====================

    long countLedgerEntries() {
        String tenantId = TenantContext.currentTenantId();
        Long count = jdbc.queryForObject(
                "SELECT COALESCE(MAX(entry_sequence), 0) FROM inventory_ledger WHERE tenant_id = ?", Long.class, tenantId);
        return count == null ? 0L : count;
    }

    Optional<String> findLatestAggregateAfterJson(String aggregateType, String aggregateId) {
        String tenantId = TenantContext.currentTenantId();
        List<String> rows = jdbc.query(
                "SELECT entry_sequence, data_json FROM inventory_ledger WHERE tenant_id = ? AND aggregate_type = ? AND aggregate_id = ? ORDER BY entry_sequence DESC LIMIT 1",
                (rs, i) -> rs.getString(2),
                tenantId, aggregateType, aggregateId
        );
        if (rows.isEmpty()) return Optional.empty();
        InventoryLedgerEntry entry = json.readValue(rows.get(0), InventoryLedgerEntry.class);
        return Optional.ofNullable(entry.afterJson());
    }

    List<String> findReversalLedgerIds(String aggregateType, String aggregateId, String businessId, boolean dispositionRevoke) {
        String tenantId = TenantContext.currentTenantId();
        List<String> rows = jdbc.query(
                "SELECT entry_sequence, data_json FROM inventory_ledger WHERE tenant_id = ? AND aggregate_type = ? AND aggregate_id = ? ORDER BY entry_sequence ASC",
                (rs, i) -> rs.getString(2),
                tenantId, aggregateType, aggregateId
        );
        List<String> ids = new ArrayList<>();
        for (String raw : rows) {
            InventoryLedgerEntry e = json.readValue(raw, InventoryLedgerEntry.class);
            if (dispositionRevoke) {
                if ("QUALITY_DISPOSITION".equals(e.eventType())
                        && (e.sourceReportIds().contains(businessId) || Objects.equals(e.businessId(), businessId))) {
                    ids.add(e.id());
                }
            } else if (e.sourceReportIds().contains(businessId) || "MIGRATION_OPENING".equals(e.eventType())) {
                ids.add(e.id());
            }
        }
        return ids;
    }

    Map<String, Object> queryLedgerPage(String aggregateType, String aggregateId, long after, int limit) {
        String tenantId = TenantContext.currentTenantId();
        return readOnlyTransaction.execute(status -> {
            StringBuilder sql = new StringBuilder(
                    "SELECT entry_sequence, data_json FROM inventory_ledger WHERE tenant_id = ? AND entry_sequence > ?");
            List<Object> args = new ArrayList<>();
            args.add(tenantId);
            args.add(after);
            if (aggregateType != null && !aggregateType.isBlank()) {
                sql.append(" AND aggregate_type = ?");
                args.add(aggregateType);
            }
            if (aggregateId != null && !aggregateId.isBlank()) {
                sql.append(" AND aggregate_id = ?");
                args.add(aggregateId);
            }
            sql.append(" ORDER BY entry_sequence ASC LIMIT ?");
            args.add(limit + 1);
            List<InventoryLedgerEntry> fetched = jdbc.query(sql.toString(),
                    (rs, i) -> json.readValue(rs.getString(2), InventoryLedgerEntry.class), args.toArray());
            boolean hasMore = fetched.size() > limit;
            List<InventoryLedgerEntry> items = hasMore ? fetched.subList(0, limit) : fetched;
            long nextCursor = items.isEmpty() ? after : items.get(items.size() - 1).sequence();
            long rev = JdbcTenantRevisionSupport.queryCurrentRevision(jdbc, tenantId);
            return Map.of("items", List.copyOf(items), "hasMore", hasMore, "nextCursor", nextCursor, "revision", rev);
        });
    }

    void streamLedgerEntries(int batchSize, Consumer<List<InventoryLedgerEntry>> consumer) {
        String tenantId = TenantContext.currentTenantId();
        streamBySequence(
                "SELECT entry_sequence, data_json FROM inventory_ledger WHERE tenant_id = ? AND entry_sequence > ? ORDER BY entry_sequence ASC LIMIT ?",
                tenantId, batchSize, raw -> json.readValue(raw, InventoryLedgerEntry.class), consumer);
    }

    long countOutboxEvents() {
        String tenantId = TenantContext.currentTenantId();
        Long count = jdbc.queryForObject(
                "SELECT COALESCE(MAX(event_sequence), 0) FROM inventory_outbox WHERE tenant_id = ?", Long.class, tenantId);
        return count == null ? 0L : count;
    }

    Optional<String> findOutboxFirstEventId() {
        String tenantId = TenantContext.currentTenantId();
        List<String> rows = jdbc.query(
                "SELECT id FROM inventory_outbox WHERE tenant_id = ? AND event_sequence = 1",
                (rs, i) -> rs.getString(1), tenantId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    Optional<InventoryEvent> findOutboxBySequence(long sequence) {
        String tenantId = TenantContext.currentTenantId();
        List<InventoryEvent> rows = jdbc.query(
                "SELECT data_json FROM inventory_outbox WHERE tenant_id = ? AND event_sequence = ?",
                (rs, i) -> json.readValue(rs.getString(1), InventoryEvent.class), tenantId, sequence);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    Map<Long, InventoryEvent> outboxBySequences(Collection<Long> sequences) {
        if (sequences == null || sequences.isEmpty()) return Map.of();
        List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(sequences.stream()
                .filter(s -> s != null && s >= 1).toList()));
        if (distinct.isEmpty()) return Map.of();
        String tenantId = TenantContext.currentTenantId();
        Map<Long, InventoryEvent> result = new LinkedHashMap<>();
        for (int i = 0; i < distinct.size(); i += 500) {
            List<Long> chunk = distinct.subList(i, Math.min(distinct.size(), i + 500));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 1);
            args.add(tenantId);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT event_sequence, data_json FROM inventory_outbox WHERE tenant_id = ? AND event_sequence IN ("
                            + placeholders + ")",
                    rs -> { result.put(rs.getLong(1), json.readValue(rs.getString(2), InventoryEvent.class)); },
                    args.toArray()
            );
        }
        return result;
    }

    List<InventoryEvent> queryOutboxPage(long after, int limit) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT data_json FROM inventory_outbox WHERE tenant_id = ? AND event_sequence > ? ORDER BY event_sequence ASC LIMIT ?",
                (rs, i) -> json.readValue(rs.getString(1), InventoryEvent.class), tenantId, after, limit);
    }

    // ==================== 5 类只增单据分页 / 幂等 / 存在性 / 流式 ====================

    <T> List<T> listDocumentPage(String table, Class<T> type, int limit, int offset) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT data_json FROM " + table + " WHERE tenant_id = ? ORDER BY inventory_revision DESC, id ASC LIMIT ? OFFSET ?",
                (rs, i) -> json.readValue(rs.getString(1), type), tenantId, limit, offset);
    }

    <T> Optional<T> findByIdempotencyKey(String table, Class<T> type, String key) {
        String tenantId = TenantContext.currentTenantId();
        List<T> rows = jdbc.query(
                "SELECT data_json FROM " + table + " WHERE tenant_id = ? AND idempotency_key = ? LIMIT 1",
                (rs, i) -> json.readValue(rs.getString(1), type), tenantId, key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    boolean hasTransferForMaterial(String type, String id) {
        String tenantId = TenantContext.currentTenantId();
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_transfer_material_link WHERE tenant_id = ? AND material_type = ? AND material_id = ?",
                Integer.class, tenantId, type, id);
        if (cnt != null && cnt > 0) return true;
        List<InventoryTransfer> rows = jdbc.query(
                "SELECT data_json FROM inventory_transfer WHERE tenant_id = ? AND data_json LIKE ? ESCAPE '!' LIMIT 20",
                (rs, i) -> json.readValue(rs.getString(1), InventoryTransfer.class), tenantId, escapeLikePattern(id));
        return rows.stream().flatMap(t -> t.lines().stream())
                .anyMatch(l -> type.equals(l.type()) && id.equals(l.id()));
    }

    long findMaxCountRevision(String type, String id) {
        String tenantId = TenantContext.currentTenantId();
        Long maxRev = jdbc.queryForObject(
                "SELECT COALESCE(MAX(inventory_revision), 0) FROM inventory_count_material_link WHERE tenant_id = ? AND material_type = ? AND material_id = ?",
                Long.class, tenantId, type, id);
        if (maxRev != null && maxRev > 0) return maxRev;
        List<InventoryCount> rows = jdbc.query(
                "SELECT data_json FROM inventory_count WHERE tenant_id = ? AND data_json LIKE ? ESCAPE '!' ORDER BY inventory_revision DESC LIMIT 20",
                (rs, i) -> json.readValue(rs.getString(1), InventoryCount.class), tenantId, escapeLikePattern(id));
        return rows.stream().filter(c -> c.lines().stream().anyMatch(l -> type.equals(l.type()) && id.equals(l.id())))
                .mapToLong(InventoryCount::inventoryRevision).max().orElse(0L);
    }

    boolean hasQualityReleaseForRemnant(String remnantId) {
        String tenantId = TenantContext.currentTenantId();
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quality_release_document WHERE tenant_id = ? AND remnant_id = ?",
                Integer.class, tenantId, remnantId);
        return cnt != null && cnt > 0;
    }

    boolean hasInventoryReceiptForRoll(String rollId) {
        String tenantId = TenantContext.currentTenantId();
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_receipt_roll_link WHERE tenant_id = ? AND roll_id = ?",
                Integer.class, tenantId, rollId);
        if (cnt != null && cnt > 0) return true;
        List<InventoryReceiptDocument> rows = jdbc.query(
                "SELECT data_json FROM inventory_receipt_document WHERE tenant_id = ? AND data_json LIKE ? ESCAPE '!' LIMIT 20",
                (rs, i) -> json.readValue(rs.getString(1), InventoryReceiptDocument.class), tenantId, escapeLikePattern(rollId));
        return rows.stream().flatMap(r -> r.lines().stream()).anyMatch(l -> rollId.equals(l.rollId()));
    }

    boolean hasMaterialIssueForRoll(String rollId) {
        String tenantId = TenantContext.currentTenantId();
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM material_issue_document WHERE tenant_id = ? AND roll_id = ?",
                Integer.class, tenantId, rollId);
        return cnt != null && cnt > 0;
    }

    <T> void streamOrderedTable(String table, String orderColumn, Class<T> type, int batchSize, Consumer<List<T>> consumer) {
        String tenantId = TenantContext.currentTenantId();
        int offset = 0;
        while (true) {
            List<T> page = jdbc.query(
                    "SELECT data_json FROM " + table + " WHERE tenant_id = ? ORDER BY " + orderColumn + ", id ASC LIMIT ? OFFSET ?",
                    (rs, i) -> json.readValue(rs.getString(1), type), tenantId, batchSize, offset);
            if (page.isEmpty()) break;
            consumer.accept(page);
            if (page.size() < batchSize) break;
            offset += batchSize;
        }
    }

    // ==================== cut_report 与 4 张混合表 + 冷库存点查 ====================

    Optional<HotColdModels.OrderedEntry<Map<String, Object>>> findCutReport(String planId) {
        String tenantId = TenantContext.currentTenantId();
        List<HotColdModels.OrderedEntry<Map<String, Object>>> rows = jdbc.query(
                "SELECT id, sort_order, data_json FROM cut_report WHERE tenant_id = ? AND id = ?",
                (rs, i) -> new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), json.readValue(rs.getString(3), MAP_TYPE)),
                tenantId, planId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    List<Map<String, Object>> findCutReportsByRollId(String rollId) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query("SELECT data_json FROM cut_report WHERE tenant_id = ? AND roll_id = ? ORDER BY sort_order ASC",
                (rs, i) -> json.readValue(rs.getString(1), MAP_TYPE), tenantId, rollId);
    }

    List<Map<String, Object>> findCutReportsByTaskId(String taskId) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT data_json FROM cut_report WHERE tenant_id = ? AND (task_id = ? OR id IN (SELECT report_id FROM cut_report_task_link WHERE tenant_id = ? AND task_id = ?)) ORDER BY sort_order ASC",
                (rs, i) -> json.readValue(rs.getString(1), MAP_TYPE), tenantId, taskId, tenantId, taskId);
    }

    Map<String, List<Map<String, Object>>> findCutReportsByTaskIds(Collection<String> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) return Map.of();
        String tenantId = TenantContext.currentTenantId();
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        List<String> distinct = new ArrayList<>();
        for (String tid : taskIds) {
            if (tid != null && !tid.isBlank() && !grouped.containsKey(tid)) {
                grouped.put(tid, new ArrayList<>());
                distinct.add(tid);
            }
        }
        if (distinct.isEmpty()) return Map.of();
        Set<String> seenPlanIds = new HashSet<>();
        List<Map<String, Object>> orderedReceipts = new ArrayList<>();
        for (int i = 0; i < distinct.size(); i += 200) {
            List<String> chunk = distinct.subList(i, Math.min(distinct.size(), i + 200));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() * 2 + 2);
            args.add(tenantId);
            args.addAll(chunk);
            args.add(tenantId);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT id, data_json FROM cut_report WHERE tenant_id = ? AND (task_id IN (" + placeholders
                            + ") OR id IN (SELECT report_id FROM cut_report_task_link WHERE tenant_id = ? AND task_id IN ("
                            + placeholders + "))) ORDER BY sort_order ASC",
                    rs -> {
                        if (seenPlanIds.add(rs.getString(1))) {
                            orderedReceipts.add(json.readValue(rs.getString(2), MAP_TYPE));
                        }
                    },
                    args.toArray()
            );
        }
        for (Map<String, Object> receipt : orderedReceipts) {
            Set<String> rTasks = new LinkedHashSet<>();
            if (receipt.get("taskId") instanceof String s && !s.isBlank()) rTasks.add(s);
            if (receipt.get("taskDemandQuantities") instanceof Map<?, ?> multi) {
                for (Object k : multi.keySet()) {
                    if (k != null && !k.toString().isBlank()) rTasks.add(k.toString());
                }
            }
            for (String tid : rTasks) {
                List<Map<String, Object>> list = grouped.get(tid);
                if (list != null) list.add(receipt);
            }
        }
        return grouped;
    }

    Map<String, Map<String, Object>> findCutReportsByPlanIds(Collection<String> planIds) {
        if (planIds == null || planIds.isEmpty()) return Map.of();
        List<String> distinct = planIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (distinct.isEmpty()) return Map.of();
        String tenantId = TenantContext.currentTenantId();
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (int i = 0; i < distinct.size(); i += 200) {
            List<String> chunk = distinct.subList(i, Math.min(distinct.size(), i + 200));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 1);
            args.add(tenantId);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT id, data_json FROM cut_report WHERE tenant_id = ? AND id IN (" + placeholders + ")",
                    rs -> { result.put(rs.getString(1), json.readValue(rs.getString(2), MAP_TYPE)); },
                    args.toArray()
            );
        }
        return result;
    }

    HotColdModels.PagedSlice<Map<String, Object>> queryCutReportsPage(int limit, int offset, String statusFilter, String taskIdFilter) {
        String tenantId = TenantContext.currentTenantId();
        return readOnlyTransaction.execute(status -> {
            StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
            List<Object> args = new ArrayList<>();
            args.add(tenantId);
            if (statusFilter != null && !statusFilter.isBlank() && !"ALL".equalsIgnoreCase(statusFilter)) {
                where.append(" AND status = ?");
                args.add(statusFilter.trim().toUpperCase());
            }
            if (taskIdFilter != null && !taskIdFilter.isBlank()) {
                where.append(" AND (task_id = ? OR id IN (SELECT report_id FROM cut_report_task_link WHERE tenant_id = ? AND task_id = ?))");
                args.add(taskIdFilter.trim());
                args.add(tenantId);
                args.add(taskIdFilter.trim());
            }
            Long totalObj = jdbc.queryForObject("SELECT COUNT(*) FROM cut_report" + where, Long.class, args.toArray());
            long total = totalObj == null ? 0L : totalObj;
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(limit);
            pageArgs.add(offset);
            List<Map<String, Object>> items = jdbc.query(
                    "SELECT data_json FROM cut_report" + where + " ORDER BY sort_order DESC LIMIT ? OFFSET ?",
                    (rs, i) -> json.readValue(rs.getString(1), MAP_TYPE),
                    pageArgs.toArray()
            );
            return new HotColdModels.PagedSlice<>(items, total, limit, offset, offset + items.size() < total);
        });
    }

    void streamCutReports(boolean activeOnly, int batchSize, Consumer<List<Map<String, Object>>> consumer) {
        String tenantId = TenantContext.currentTenantId();
        long lastSort = -1L;
        while (true) {
            String sql = activeOnly
                    ? "SELECT sort_order, data_json FROM cut_report WHERE tenant_id = ? AND status <> 'REVERSED' AND sort_order > ? ORDER BY sort_order ASC LIMIT ?"
                    : "SELECT sort_order, data_json FROM cut_report WHERE tenant_id = ? AND sort_order > ? ORDER BY sort_order ASC LIMIT ?";
            List<Map.Entry<Long, Map<String, Object>>> batch = jdbc.query(sql,
                    (rs, i) -> Map.entry(rs.getLong(1), json.readValue(rs.getString(2), MAP_TYPE)),
                    tenantId, lastSort, batchSize);
            if (batch.isEmpty()) break;
            consumer.accept(batch.stream().map(Map.Entry::getValue).toList());
            lastSort = batch.get(batch.size() - 1).getKey();
            if (batch.size() < batchSize) break;
        }
    }

    Optional<Map<String, Object>> findLatestActiveCutReportForRoll(String rollId) {
        String tenantId = TenantContext.currentTenantId();
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT data_json FROM cut_report WHERE tenant_id = ? AND roll_id = ? AND status <> 'REVERSED' ORDER BY sort_order DESC LIMIT 1",
                (rs, i) -> json.readValue(rs.getString(1), MAP_TYPE), tenantId, rollId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    boolean hasAnyCutReportForRoll(String rollId) {
        String tenantId = TenantContext.currentTenantId();
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM cut_report WHERE tenant_id = ? AND roll_id = ?",
                Integer.class, tenantId, rollId);
        return cnt != null && cnt > 0;
    }

    Optional<Map<String, Object>> findCutReportByDispositionRevokeKey(String idempotencyKey) {
        for (Map<String, Object> receipt : findCutReportsLike(idempotencyKey)) {
            if (receipt.get("qualityDispositions") instanceof List<?> list) {
                for (Object raw : list) {
                    var ev = json.convertValue(raw, QualityDisposition.class);
                    if (ev.hasRevocation() && idempotencyKey.equals(ev.revocation().idempotencyKey())) {
                        return Optional.of(receipt);
                    }
                }
            }
        }
        return Optional.empty();
    }

    <T> Optional<HotColdModels.OrderedEntry<T>> findOrderedById(String table, String id, Class<T> type) {
        String tenantId = TenantContext.currentTenantId();
        List<HotColdModels.OrderedEntry<T>> rows = jdbc.query(
                "SELECT id, sort_order, data_json FROM " + table + " WHERE tenant_id = ? AND id = ?",
                (rs, i) -> new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), json.readValue(rs.getString(3), type)),
                tenantId, id
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    <T> List<T> listAllOrdered(String table, Class<T> type) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query("SELECT data_json FROM " + table + " WHERE tenant_id = ? ORDER BY sort_order ASC",
                (rs, i) -> json.readValue(rs.getString(1), type), tenantId);
    }

    <T> List<T> findByColumn(String table, String column, String value, Class<T> type) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query("SELECT data_json FROM " + table + " WHERE tenant_id = ? AND " + column + " = ? ORDER BY sort_order ASC",
                (rs, i) -> json.readValue(rs.getString(1), type), tenantId, value);
    }

    <T> Map<String, List<T>> findByColumnIn(String table, String column, Collection<String> keys, Class<T> type) {
        if (keys == null || keys.isEmpty()) return Map.of();
        String tenantId = TenantContext.currentTenantId();
        Map<String, List<T>> grouped = new LinkedHashMap<>();
        List<String> distinct = new ArrayList<>();
        for (String key : keys) {
            if (key != null && !key.isBlank() && !grouped.containsKey(key)) {
                grouped.put(key, new ArrayList<>());
                distinct.add(key);
            }
        }
        if (distinct.isEmpty()) return Map.of();
        for (int i = 0; i < distinct.size(); i += 200) {
            List<String> chunk = distinct.subList(i, Math.min(distinct.size(), i + 200));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 1);
            args.add(tenantId);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT " + column + ", data_json FROM " + table + " WHERE tenant_id = ? AND " + column + " IN ("
                            + placeholders + ") ORDER BY sort_order ASC",
                    rs -> {
                        List<T> list = grouped.get(rs.getString(1));
                        if (list != null) list.add(json.readValue(rs.getString(2), type));
                    },
                    args.toArray()
            );
        }
        return grouped;
    }

    <T> Optional<HotColdModels.OrderedEntry<T>> findFirstByIndexedColumnOrFallback(
            String table, String column, String value, Class<T> type, java.util.function.Predicate<T> predicate
    ) {
        if (value == null || value.isBlank()) return Optional.empty();
        String tenantId = TenantContext.currentTenantId();
        Optional<HotColdModels.OrderedEntry<T>> indexed = jdbc.query(
                "SELECT id, sort_order, data_json FROM " + table + " WHERE tenant_id = ? AND " + column + " = ? ORDER BY sort_order ASC",
                (org.springframework.jdbc.core.ResultSetExtractor<Optional<HotColdModels.OrderedEntry<T>>>) rs -> {
                    while (rs.next()) {
                        T val = json.readValue(rs.getString(3), type);
                        if (predicate.test(val)) {
                            return Optional.of(new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), val));
                        }
                    }
                    return Optional.empty();
                },
                tenantId, value
        );
        if (indexed != null && indexed.isPresent()) {
            return indexed;
        }
        return jdbc.query(
                "SELECT id, sort_order, data_json FROM " + table + " WHERE tenant_id = ? AND " + column + " IS NULL AND data_json LIKE ? ESCAPE '!' ORDER BY sort_order ASC",
                (org.springframework.jdbc.core.ResultSetExtractor<Optional<HotColdModels.OrderedEntry<T>>>) rs -> {
                    while (rs.next()) {
                        T val = json.readValue(rs.getString(3), type);
                        if (predicate.test(val)) {
                            return Optional.of(new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), val));
                        }
                    }
                    return Optional.empty();
                },
                tenantId, escapeLikePattern(value)
        );
    }

    <T> Optional<HotColdModels.OrderedEntry<T>> findFirstMatching(
            String table, String needle, Class<T> type, java.util.function.Predicate<T> predicate
    ) {
        if (needle == null || needle.isBlank()) return Optional.empty();
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT id, sort_order, data_json FROM " + table + " WHERE tenant_id = ? AND data_json LIKE ? ESCAPE '!' ORDER BY sort_order ASC",
                (org.springframework.jdbc.core.ResultSetExtractor<Optional<HotColdModels.OrderedEntry<T>>>) rs -> {
                    while (rs.next()) {
                        T val = json.readValue(rs.getString(3), type);
                        if (predicate.test(val)) {
                            return Optional.of(new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), val));
                        }
                    }
                    return Optional.empty();
                },
                tenantId, escapeLikePattern(needle)
        );
    }

    <T> void streamBySortOrder(String table, Class<T> type, int batchSize, Consumer<List<T>> consumer) {
        String tenantId = TenantContext.currentTenantId();
        int offset = 0;
        while (true) {
            List<T> batch = jdbc.query(
                    "SELECT data_json FROM " + table + " WHERE tenant_id = ? ORDER BY sort_order ASC, id ASC LIMIT ? OFFSET ?",
                    (rs, i) -> json.readValue(rs.getString(1), type), tenantId, batchSize, offset);
            if (batch.isEmpty()) break;
            consumer.accept(batch);
            if (batch.size() < batchSize) break;
            offset += batchSize;
        }
    }

    List<Map<String, Object>> findCutReportsLike(String needle) {
        if (needle == null || needle.isBlank()) return List.of();
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT data_json FROM cut_report WHERE tenant_id = ? AND data_json LIKE ? ESCAPE '!' ORDER BY sort_order DESC",
                (rs, i) -> json.readValue(rs.getString(1), MAP_TYPE),
                tenantId, escapeLikePattern(needle)
        );
    }

    List<SchedulingScheme> findSchemesForPlanIds(Set<String> planIds, Set<String> taskIds) {
        return schemeIndexes.findSchemesForPlanIds(planIds, taskIds);
    }

    List<SchedulingScheme> findActiveSchemesByPlanId(String planId) {
        return schemeIndexes.findActiveSchemesByPlanId(planId);
    }

    List<SchedulingScheme> findSchemesByRollId(String rollId) {
        if (rollId == null || rollId.isBlank()) return List.of();
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT data_json FROM scheduling_scheme WHERE tenant_id = ? AND roll_id = ? ORDER BY sort_order ASC",
                (rs, i) -> json.readValue(rs.getString(1), SchedulingScheme.class),
                tenantId, rollId
        );
    }

    List<SchedulingScheme> querySchemes(String stateFilter, String taskIdFilter) {
        return schemeIndexes.querySchemes(stateFilter, taskIdFilter);
    }

    long countActiveSchemesForTask(String taskId) {
        return schemeIndexes.countActiveSchemesForTask(taskId);
    }

    List<MotherRollInfo> listMotherRollsPage(int limit, int offset) {
        String tenantId = TenantContext.currentTenantId();
        return jdbc.query(
                "SELECT data_json FROM mother_roll WHERE tenant_id = ? ORDER BY sort_order ASC LIMIT ? OFFSET ?",
                (rs, i) -> json.readValue(rs.getString(1), MotherRollInfo.class),
                tenantId, limit, offset
        );
    }

    static String escapeLikePattern(String needle) {
        if (needle == null || needle.isEmpty()) return "%%";
        return "%" + escapeLikeBody(needle) + "%";
    }

    static String escapeLikeJsonQuoted(String literal) {
        return "%\"" + escapeLikeBody(literal) + "\"%";
    }

    private static String escapeLikeBody(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '!' || c == '%' || c == '_') {
                sb.append('!');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private <T> List<HotColdModels.OrderedEntry<T>> orderedRows(String sql, Class<T> type, Object... args) {
        return jdbc.query(sql, (rs, i) ->
                new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), json.readValue(rs.getString(3), type)), args);
    }

    private <T> List<HotColdModels.OrderedEntry<T>> loadOrderedByIds(String table, Set<String> ids, Class<T> type, String tenantId) {
        List<HotColdModels.OrderedEntry<T>> out = new ArrayList<>();
        List<String> list = new ArrayList<>(ids);
        for (int i = 0; i < list.size(); i += 100) {
            List<String> chunk = list.subList(i, Math.min(list.size(), i + 100));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 1);
            args.addAll(chunk);
            args.add(tenantId);
            out.addAll(jdbc.query(
                    "SELECT id, sort_order, data_json FROM " + table + " WHERE id IN (" + placeholders + ") AND tenant_id = ? ORDER BY sort_order",
                    (rs, idx) -> new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), json.readValue(rs.getString(3), type)),
                    args.toArray()
            ));
        }
        return out;
    }

    private long nextSortOrder(String table, String tenantId) {
        Long val = jdbc.queryForObject(
                "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM " + table + " WHERE tenant_id = ?", Long.class, tenantId);
        return val == null ? 0L : val;
    }

    private <T> void streamBySequence(
            String sql, String tenantId, int batchSize,
            java.util.function.Function<String, T> mapper, Consumer<List<T>> consumer
    ) {
        long cursor = 0L;
        while (true) {
            List<Map.Entry<Long, T>> batch = jdbc.query(sql,
                    (rs, i) -> Map.entry(rs.getLong(1), mapper.apply(rs.getString(2))),
                    tenantId, cursor, batchSize);
            if (batch.isEmpty()) break;
            consumer.accept(batch.stream().map(Map.Entry::getValue).toList());
            cursor = batch.get(batch.size() - 1).getKey();
            if (batch.size() < batchSize) break;
        }
    }
}
