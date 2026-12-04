package com.example.cutdemotwo.business.model;

import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 报工单据任务完成量投影单一真源（Single Source of Truth）。
 * <p>
 * 统一服务 {@code business.cutting.InventoryJournal} 与 {@code persistence.JdbcColdArchiveQueries}，
 * 消除跨层重复实现：支持多任务混排（{@code taskDemandQuantities} + {@code pieceSources}）与单任务报工，
 * 自动跳过 {@code REVERSED} 冲销报工并扣减未撤回的合格件复检判废（{@code qualityDispositions}）。
 */
public final class CutReportCompletionProjection {

    private CutReportCompletionProjection() {}

    public static void accumulateCompletedForTask(
            Map<String, Object> receipt,
            String taskId,
            Map<String, Integer> target,
            ObjectMapper json
    ) {
        if (receipt == null || taskId == null || target == null) return;
        if ("REVERSED".equals(receipt.get("status"))) return;
        boolean multiTask = receipt.get("taskDemandQuantities") instanceof Map<?, ?>;
        if (multiTask) {
            Map<?, ?> multi = (Map<?, ?>) receipt.get("taskDemandQuantities");
            if (!(multi.get(taskId) instanceof Map<?, ?> quantities)) return;
            quantities.forEach((id, n) -> target.merge(id.toString(), ((Number) n).intValue(), Integer::sum));
            Map<?, ?> pieceSources = receipt.get("pieceSources") instanceof Map<?, ?> ps ? ps : null;
            if (pieceSources != null && receipt.get("qualityDispositions") instanceof List<?> events) {
                for (var raw : events) {
                    var event = json.convertValue(raw, QualityDisposition.class);
                    if (event.hasRevocation() || !"QUALIFIED".equals(event.originalOutcome())) continue;
                    Object srcObj = pieceSources.get(String.valueOf(event.command().pieceId()));
                    if (srcObj == null) srcObj = pieceSources.get(event.command().pieceId());
                    if (srcObj instanceof Map<?, ?> srcMap && Objects.equals(taskId, srcMap.get("taskId"))
                            && srcMap.get("lineId") instanceof Number ln) {
                        target.merge(String.valueOf(ln.intValue()), -1, Integer::sum);
                    }
                }
            }
        } else if (Objects.equals(taskId, receipt.get("taskId"))) {
            if (receipt.get("demandQuantities") instanceof Map<?, ?> quantities) {
                quantities.forEach((id, n) -> target.merge(id.toString(), ((Number) n).intValue(), Integer::sum));
            }
            if (receipt.get("qualityDispositions") instanceof List<?> events) {
                for (var raw : events) {
                    var event = json.convertValue(raw, QualityDisposition.class);
                    if (!event.hasRevocation() && "QUALIFIED".equals(event.originalOutcome())) {
                        target.merge(String.valueOf(event.demandId()), -1, Integer::sum);
                    }
                }
            }
        }
    }
}
