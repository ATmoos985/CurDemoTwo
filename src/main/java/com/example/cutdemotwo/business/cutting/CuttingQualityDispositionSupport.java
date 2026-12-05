package com.example.cutdemotwo.business.cutting;

import com.example.cutdemotwo.business.model.CuttingPlan;
import com.example.cutdemotwo.business.model.ExecutionOrder;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.QualityDisposition;
import com.example.cutdemotwo.business.model.RemnantStock;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.persistence.InventoryConflictException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 报工撤回冲销、产出复检处置、受控复检撤销与聚合对账支撑协作者：
 * 严格单向被上层执行报工服务调用，仅依赖 {@link TenantKernelRegistry} 与 {@link InventoryStateKernel}，保持零循环依赖。
 */
final class CuttingQualityDispositionSupport {

    private final TenantKernelRegistry kernels;

    CuttingQualityDispositionSupport(TenantKernelRegistry kernels) {
        this.kernels = kernels;
    }

    static void finishExecution(InventoryStateKernel kernel, String planId, String state) {
        kernel.executions.replaceAll((id, e) -> e.planId().equals(planId) && Set.of("RUNNING", "REPORTED").contains(e.state())
                ? e.transition(state, null, state.toLowerCase(),
                new ExecutionOrder.Command("system-" + state.toLowerCase() + "-" + planId, e.version(), 0, "报工事务"),
                kernel.currentOperationTime()) : e);
    }

    Map<String, Object> reverseReport(String planId, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500)
            throw new IllegalArgumentException("请填写 1 至 500 字的撤回原因");
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate("REPORT_REVERSE", planId, "UNAUTHENTICATED_LOCAL", () -> {
            Map<String, Object> receipt = kernel.findOrLoadReceipt(planId);
            if (receipt == null) throw new IllegalArgumentException("报工记录不存在");
            if ("REVERSED".equals(receipt.get("status"))) return receipt;
            String countedType = "remnant".equals(receipt.get("feedPortType")) ? "remnant" : "roll";
            String countedId = Objects.toString(receipt.get("remnant".equals(countedType) ? "sourceRemnantId" : "rollId"), "");
            long originalCount = receipt.get("inventoryCountRevision") instanceof Number n ? n.longValue() : 0;
            if (kernel.countRevision(countedType, countedId) != originalCount)
                throw new InventoryConflictException("材料已有后续盘点，不能用撤回覆盖实测库存");
            if (!kernel.qualityEvents(receipt).isEmpty())
                throw new IllegalArgumentException("报工已有复检处置，不能撤回原料耗用；请保留实际裁切事实");
            if (!(receipt.get("undo") instanceof Map<?, ?> undo))
                throw new IllegalArgumentException("历史报工没有撤回快照，请人工核对库存后处理");
            List<RemnantStock> children = new ArrayList<>();
            for (Object item : (List<?>) receipt.get("derivedRemnants")) {
                RemnantStock original = kernel.json.convertValue(item, RemnantStock.class);
                kernel.ensureMaterialNotReserved("remnant", original.getId(), null);
                if (kernel.countRevision("remnant", original.getId()) > 0)
                    throw new InventoryConflictException("派生料头已有盘点追溯，不能撤回原报工");
                RemnantStock current = kernel.findOrLoadRemnant(original.getId());
                if (current == null || !kernel.json.writeValueAsString(original).equals(kernel.json.writeValueAsString(current)))
                    throw new IllegalArgumentException("派生料头 " + original.getId() + " 已流转或修改，请先撤回后续操作");
                children.add(current);
            }
            boolean remnant = "remnant".equals(receipt.get("feedPortType"));
            kernel.ensureMaterialNotReserved(remnant ? "remnant" : "roll",
                    String.valueOf(receipt.get(remnant ? "sourceRemnantId" : "rollId")), null);
            if (remnant) {
                RemnantStock parent = kernel.findOrLoadRemnant(Objects.toString(receipt.get("sourceRemnantId"), null));
                if (parent == null || !kernel.json.writeValueAsString(parent).equals(undo.get("parentAfter")))
                    throw new IllegalArgumentException("原料头状态已变化，不能撤回此报工");
                RemnantStock original = kernel.json.readValue(undo.get("parentBefore").toString(), RemnantStock.class);
                kernel.remnantPool.put(original.getId(), original);
            } else {
                String targetRollId = Objects.toString(receipt.get("rollId"), "");
                boolean isLatest;
                if (kernel.store.supportsHotColdLoading()) {
                    var latestOpt = kernel.store.findLatestActiveCutReportForRoll(targetRollId);
                    isLatest = latestOpt.isPresent() && Objects.equals(planId, latestOpt.get().get("planId"));
                } else {
                    Map<String, Object> latest = null;
                    for (var candidate : kernel.receipts.values())
                        if (!"REVERSED".equals(candidate.get("status")) && "roll".equals(candidate.get("feedPortType"))
                                && Objects.equals(targetRollId, candidate.get("rollId"))) latest = candidate;
                    isLatest = (latest == receipt);
                }
                MotherRollInfo roll = kernel.findOrLoadRoll(targetRollId);
                if (!isLatest || roll == null ||
                        Math.abs(roll.getUsedLength() - ((Number) undo.get("usedAfter")).doubleValue()) > .001 ||
                        Math.abs(roll.getCurrentRemainingLength() - ((Number) undo.get("remainingAfter")).doubleValue()) > .001)
                    throw new IllegalArgumentException("母卷已有后续报工或库存变更，请从最近一次报工开始撤回");
                roll.setUsedLength(((Number) undo.get("usedBefore")).doubleValue());
                roll.setCurrentRemainingLength(((Number) undo.get("remainingBefore")).doubleValue());
            }
            children.forEach(child -> child.setStatus("REVERSED"));
            String reversedAt = LocalDateTime.now().toString();
            Map<String, Object> updatedReceipt = new LinkedHashMap<>(receipt);
            updatedReceipt.put("status", "REVERSED");
            updatedReceipt.put("reversedAt", reversedAt);
            updatedReceipt.put("reversalReason", reason.trim());
            kernel.receipts.put(planId, updatedReceipt);
            finishExecution(kernel, planId, "REVERSED");
            CuttingPlan plan = kernel.findOrLoadPlan(planId);
            if (plan != null) kernel.plans.put(planId, plan.withStatus("REVERSED"));
            if (kernel.store.supportsHotColdLoading()) {
                for (SchedulingScheme sc : kernel.store.findActiveSchemesByPlanId(planId)) {
                    kernel.findOrLoadScheme(sc.id());
                }
            }
            kernel.schemes.replaceAll((sid, sc) -> sc.linkedPlanIds().contains(planId)
                    && !SchedulingScheme.STATE_CANCELLED.equals(sc.state())
                    && !SchedulingScheme.STATE_REVERSED.equals(sc.state())
                    ? sc.withReversed(reversedAt, reason.trim())
                    : sc);
            return updatedReceipt;
        });
    }

    Map<String, Object> getReceipt(String planId) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> kernel.qualityProjection(kernel.findOrLoadReceipt(planId)));
    }

    Map<String, Object> qualityReview(String planId) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> {
            var receipt = kernel.findOrLoadReceipt(planId);
            if (receipt == null) throw new IllegalArgumentException("报工记录不存在");
            return kernel.qualityProjection(receipt);
        });
    }

    QualityDisposition disposeQuality(String planId, QualityDisposition.Command command) {
        QualityDispositionRules.validateCommand(command);
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate("QUALITY_DISPOSITION", planId, "DECLARED:" + command.inspector(), () -> {
            var receipt = kernel.findOrLoadReceipt(planId);
            if (receipt == null) throw new IllegalArgumentException("报工记录不存在");
            var events = new ArrayList<>(kernel.qualityEvents(receipt));
            for (var event : events) {
                if (event.command().operationId().equals(command.operationId())) {
                    if (event.command().equals(command)) return event;
                    throw new InventoryConflictException("此操作编号已用于其他复检内容，请刷新记录");
                }
            }
            if (!"CONFIRMED".equals(receipt.get("status"))) throw new IllegalArgumentException("仅已确认报工可以复检处置");
            if (command.expectedRevision() != kernel.qualityRevisionOf(events)) throw new InventoryConflictException("复检记录已更新，请重新打开报工记录");
            if (events.stream().anyMatch(e -> !e.hasRevocation() && e.command().pieceId() == command.pieceId()))
                throw new InventoryConflictException("该裁片已处置，不能重复转料头或报废");
            if (!(receipt.get("pieceResults") instanceof List<?> pieces))
                throw new IllegalArgumentException("历史记录缺少逐件产出，不能自动复检处置");
            var piece = pieces.stream().map(p -> kernel.json.convertValue(p, ReportOutput.ReportedPiece.class))
                    .filter(p -> p.pieceId() == command.pieceId()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("裁片不属于此报工"));
            CuttingPlan plan = kernel.findOrLoadPlan(planId);
            if (plan == null) throw new IllegalArgumentException("方案不存在");
            var request = plan.request();
            double recovered = QualityDispositionRules.recoveredArea(command, piece, request.getMinRemnantWidth(), request.getMinRemnantLength());
            double area = piece.shape() == null ? piece.w() * piece.l() : piece.shape().areaMm2();
            String eventId = UUID.randomUUID().toString(), now = LocalDateTime.now().toString(), remnantId = null;
            if ("REMNANT".equals(command.disposition())) {
                var region = command.recovery();
                remnantId = "REM-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMM")) + "-"
                        + String.format("%03d", kernel.remnantSeq.incrementAndGet());
                boolean isolated = "QUARANTINED".equals(region.quality());
                var child = new RemnantStock(remnantId, region.width(), region.length(), region.location().trim(), request.getRollModel(),
                        isolated ? "QUARANTINED" : "AVAILABLE", request.getRollId(), isolated, command.reason().trim());
                var parent = kernel.findOrLoadRemnant(request.getSourceRemnantId());
                child.setParentRemnantId(parent == null ? null : parent.getId());
                child.setGeneration(parent == null ? 1 : parent.getGeneration() + 1);
                kernel.inheritLineageMetadata(child, kernel.findOrLoadRoll(request.getRollId()), parent);
                child.setCreatedAt(now);
                child.setSourceReportId(planId);
                child.setSourcePieceId(piece.pieceId());
                child.setQualityDispositionId(eventId);
                kernel.remnantPool.put(remnantId, child);
            }
            var event = new QualityDisposition(eventId, planId, command, piece.demandId(), piece.outcome(), area,
                    recovered, Math.max(0, area - recovered), remnantId, now);
            events.add(event);
            Map<String, Object> updatedReceipt = new LinkedHashMap<>(receipt);
            updatedReceipt.put("qualityDispositions", events);
            kernel.receipts.put(planId, updatedReceipt);
            return event;
        });
    }

    Map<String, Object> revokeQualityDisposition(String reportId, String dispositionId,
                                                 String idempotencyKey, String operatorInput, String reasonInput) {
        if (reportId == null || reportId.isBlank() || dispositionId == null || dispositionId.isBlank()) {
            throw new IllegalArgumentException("请提供有效的报工编号和复检处置编号");
        }
        String key = InventoryStateKernel.requireIdempotencyKey(idempotencyKey);
        String operator = InventoryStateKernel.requireText(operatorInput, 100, "请填写 1–100 字操作人");
        String reason = InventoryStateKernel.requireText(reasonInput, 500, "请填写 1–500 字撤销原因");
        String cleanReportId = reportId.trim();
        String cleanDispositionId = dispositionId.trim();
        InventoryStateKernel kernel = kernels.current();

        Map<String, Object> result = kernel.mutate("QUALITY_DISPOSITION_REVOKE", cleanReportId, "DECLARED:" + operator, () -> {
            Map<String, Object> targetReceipt = kernel.findOrLoadReceipt(cleanReportId);
            if (targetReceipt != null) {
                for (QualityDisposition ev : kernel.qualityEvents(targetReceipt)) {
                    if (ev.hasRevocation() && key.equals(ev.revocation().idempotencyKey())) {
                        if (cleanDispositionId.equals(ev.id())
                                && operator.equals(ev.revocation().operator()) && reason.equals(ev.revocation().reason())) {
                            return buildRevokeDispositionPayload(kernel, targetReceipt);
                        }
                        throw new InventoryConflictException("同一幂等键已用于其他复检处置撤销内容");
                    }
                }
            }
            if (kernel.store.supportsHotColdLoading()) {
                var matchedOther = kernel.store.findCutReportByDispositionRevokeKey(key);
                if (matchedOther.isPresent()) {
                    throw new InventoryConflictException("同一幂等键已用于其他复检处置撤销内容");
                }
            } else {
                for (var entry : kernel.receipts.entrySet()) {
                    for (QualityDisposition ev : kernel.qualityEvents(entry.getValue())) {
                        if (ev.hasRevocation() && key.equals(ev.revocation().idempotencyKey())) {
                            throw new InventoryConflictException("同一幂等键已用于其他复检处置撤销内容");
                        }
                    }
                }
            }
            return null;
        }, () -> {
            Map<String, Object> receipt = kernel.findOrLoadReceipt(cleanReportId);
            if (receipt == null) throw new IllegalArgumentException("报工记录不存在: " + cleanReportId);
            if (!"CONFIRMED".equals(receipt.get("status"))) {
                throw new InventoryConflictException("仅已确认报工的复检处置允许撤销");
            }
            List<QualityDisposition> events = new ArrayList<>(kernel.qualityEvents(receipt));
            int targetIdx = -1;
            for (int i = 0; i < events.size(); i++) {
                if (cleanDispositionId.equals(events.get(i).id())) {
                    targetIdx = i;
                    break;
                }
            }
            if (targetIdx < 0) throw new IllegalArgumentException("复检处置记录不存在: " + cleanDispositionId);
            QualityDisposition target = events.get(targetIdx);
            if (target.hasRevocation()) {
                throw new InventoryConflictException("该复检处置已撤销，不可重复撤销");
            }

            RemnantStock derived = null;
            if (target.remnantId() != null && !target.remnantId().isBlank()) {
                derived = kernel.findOrLoadRemnant(target.remnantId());
                if (derived == null) {
                    throw new InventoryConflictException("派生回收料头缺失，无法撤销原复检处置");
                }
                String expectedStatus = (target.command().recovery() != null && "QUARANTINED".equals(target.command().recovery().quality()))
                        ? "QUARANTINED" : "AVAILABLE";
                if (!expectedStatus.equals(derived.getStatus())) {
                    throw new InventoryConflictException("派生回收料头 " + derived.getId() + " 状态已变更为 " + derived.getStatus() + "，无法撤销原复检处置");
                }
                kernel.ensureMaterialNotReserved("remnant", derived.getId(), null);
                String derivedId = derived.getId();
                if (kernel.countRevision("remnant", derivedId) > 0) {
                    throw new InventoryConflictException("派生回收料头 " + derivedId + " 已有盘点单追溯，无法撤销原复检处置");
                }
                boolean hasTransfer = kernel.store.supportsHotColdLoading()
                        ? kernel.store.hasTransferForMaterial("remnant", derivedId)
                        : kernel.transfers.values().stream().flatMap(t -> t.lines().stream())
                        .anyMatch(l -> "remnant".equals(l.type()) && derivedId.equals(l.id()));
                if (hasTransfer) {
                    throw new InventoryConflictException("派生回收料头 " + derivedId + " 已发生移库变更，无法撤销原复检处置");
                }
                boolean hasRelease = kernel.store.supportsHotColdLoading()
                        ? kernel.store.hasQualityReleaseForRemnant(derivedId)
                        : kernel.qualityReleases.values().stream().anyMatch(q -> derivedId.equals(q.remnantId()));
                if (hasRelease) {
                    throw new InventoryConflictException("派生回收料头 " + derivedId + " 已完成质量放行或判废，无法撤销原复检处置");
                }
                String expectedLoc = target.command().recovery() != null ? Objects.toString(target.command().recovery().location(), "").trim() : "";
                if (!expectedLoc.isEmpty() && !expectedLoc.equals(Objects.toString(derived.getLocation(), "").trim())) {
                    throw new InventoryConflictException("派生回收料头 " + derivedId + " 库位已变更，无法撤销原复检处置");
                }
            }

            if ("QUALIFIED".equals(target.originalOutcome())) {
                validateTaskCapacityForDispositionRevoke(kernel, receipt, target);
            }

            QualityDisposition revoked = target.withRevocation(new QualityDisposition.Revocation(
                    key, operator, reason, LocalDateTime.now().toString()
            ));
            events.set(targetIdx, revoked);
            Map<String, Object> updatedReceipt = new LinkedHashMap<>(receipt);
            updatedReceipt.put("qualityDispositions", events);
            kernel.receipts.put(cleanReportId, updatedReceipt);
            if (derived != null) {
                derived.setStatus("REVOKED");
                derived.setDefectDesc((InventoryStateKernel.blankToNull(derived.getDefectDesc()) != null ? derived.getDefectDesc() + " | " : "")
                        + "复检撤销作废(" + operator + "): " + reason);
            }
            return buildRevokeDispositionPayload(kernel, updatedReceipt);
        });

        result.put("revision", kernel.revision);
        return result;
    }

    private void validateTaskCapacityForDispositionRevoke(InventoryStateKernel kernel, Map<String, Object> receipt, QualityDisposition target) {
        CuttingExecutionProjectionHelper.validateTaskCapacityForDispositionRevoke(
                receipt, target, kernel::findOrLoadTask, kernel::completedQuantitiesInternal);
    }

    private Map<String, Object> buildRevokeDispositionPayload(InventoryStateKernel kernel, Map<String, Object> receipt) {
        return CuttingExecutionProjectionHelper.buildRevokeDispositionPayload(
                kernel.qualityProjection(receipt), receipt.get("taskId"),
                kernel::findOrLoadTask, kernel::completedQuantitiesInternal);
    }

    Map<String, Object> reconciliationReports(int limit, int offset, String statusFilter, String taskIdFilter) {
        if (limit < 1 || limit > 200 || offset < 0) {
            throw new IllegalArgumentException("分页参数无效：limit 需在 1–200 之间，offset 不得为负");
        }
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> ColdStateQueryBridge.buildReconciliationReportsPage(
                kernel.json,
                kernel.store,
                kernel.receipts,
                kernel.schemes,
                id -> Optional.ofNullable(kernel.findOrLoadTask(id)),
                id -> Optional.ofNullable(kernel.findOrLoadPlan(id)),
                id -> Optional.ofNullable(kernel.findOrLoadRoll(id)),
                id -> Optional.ofNullable(kernel.findOrLoadRemnant(id)),
                limit, offset, statusFilter, taskIdFilter
        ));
    }
}
