package com.example.cutdemotwo.business.cutting;

import com.example.cutdemotwo.business.model.CutReport;
import com.example.cutdemotwo.business.model.CuttingPlan;
import com.example.cutdemotwo.business.model.CuttingTask;
import com.example.cutdemotwo.business.model.ExecutionOrder;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.QualityDisposition;
import com.example.cutdemotwo.business.model.RemnantStock;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.business.model.SolveRequest;
import com.example.cutdemotwo.business.model.SolveResponse;
import com.example.cutdemotwo.contracts.geometry.Defect;
import com.example.cutdemotwo.contracts.geometry.RemnantPiece;
import com.example.cutdemotwo.persistence.InventoryConflictException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 现场执行单、切割计划、裁切报工、批次报工、冲销、复检处置/撤销与聚合对账垂直领域服务：
 * 仅依赖 InventoryStateKernel 及下沉协作者，与其他三个垂直领域服务保持零耦合。
 */
final class CuttingExecutionAndReportService {

    private final TenantKernelRegistry kernels;
    private final DoubleSupplier toleranceSupplier;
    private final CuttingQualityDispositionSupport qualityDispositionSupport;

    CuttingExecutionAndReportService(TenantKernelRegistry kernels, DoubleSupplier toleranceSupplier) {
        this.kernels = kernels;
        this.toleranceSupplier = toleranceSupplier;
        this.qualityDispositionSupport = new CuttingQualityDispositionSupport(kernels);
    }

    // ==================== 执行单 ====================

    ExecutionOrder createExecution(String key, ExecutionOrder.Create input) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}") || input == null || input.planId() == null
                || input.station() == null || input.station().isBlank() || input.station().length() > 100)
            throw new IllegalArgumentException("请提供有效幂等键、方案和 1–100 字工位");
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate(() -> {
            for (var e : kernel.executions.values()) {
                if (e.idempotencyKey().equals(key)) {
                    if (!e.planId().equals(input.planId()) || !e.station().equals(input.station()))
                        throw new InventoryConflictException("同一幂等键已用于其他执行单内容");
                    return e;
                }
            }
            var plan = kernel.findOrLoadPlan(input.planId());
            if (plan == null || !"PENDING".equals(plan.status()) || plan.request().getTaskId() == null || plan.result().getPieces().isEmpty())
                throw new IllegalArgumentException("执行单必须关联有裁片且尚未报工的任务方案");
            if (kernel.executions.values().stream().anyMatch(e -> e.planId().equals(plan.id())
                    && !Set.of("CANCELLED", "EXPIRED").contains(e.effectiveState(kernel.currentOperationTime()))))
                throw new InventoryConflictException("该方案已有执行单，请查询已有执行单");
            var demandCounts = new LinkedHashMap<String, Integer>();
            plan.result().getPieces().forEach(piece -> {
                if (piece.getDemandId() == null) throw new IllegalArgumentException("裁片缺少需求身份");
                demandCounts.merge(String.valueOf(piece.getDemandId()), 1, Integer::sum);
            });
            var request = plan.request();
            boolean remnant = "remnant".equals(request.getFeedPortType());
            var e = new ExecutionOrder(UUID.randomUUID().toString(), key, plan.id(), request.getTaskId(), input.station(),
                    remnant ? "remnant" : "roll", remnant ? request.getSourceRemnantId() : request.getRollId(), demandCounts,
                    "DRAFT", 1, kernel.currentOperationTime(), null, List.of());
            kernel.executions.put(e.id(), e);
            return e;
        });
    }

    List<Map<String, Object>> executionOrders(String taskId) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> executionOrdersInternal(taskId));
    }

    List<Map<String, Object>> executionOrdersInternal(String taskId) {
        InventoryStateKernel kernel = kernels.current();
        Collection<ExecutionOrder> source = (taskId != null && kernel.store.supportsHotColdLoading())
                ? kernel.store.listTaskExecutions(taskId)
                : kernel.executions.values();
        return source.stream().filter(e -> taskId == null || taskId.equals(e.taskId()))
                .sorted(Comparator.comparingLong(ExecutionOrder::createdAt).thenComparing(ExecutionOrder::id))
                .map(e -> executionView(kernel, e)).toList();
    }

    Map<String, Object> executionOrder(String id) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> executionView(kernel, requiredExecution(kernel, id)));
    }

    private Map<String, Object> executionView(InventoryStateKernel kernel, ExecutionOrder e) {
        return CuttingExecutionProjectionHelper.buildExecutionView(e, kernel.currentOperationTime(), exec -> validateExecutionRelease(kernel, exec));
    }

    private ExecutionOrder requiredExecution(InventoryStateKernel kernel, String id) {
        var e = kernel.findOrLoadExecution(id);
        if (e == null) throw new IllegalArgumentException("执行单不存在");
        return e;
    }

    ExecutionOrder changeExecution(String id, String action, ExecutionOrder.Command command) {
        if (command == null || command.operationId() == null || !command.operationId().matches("[A-Za-z0-9._:-]{8,128}")
                || command.expectedVersion() < 1 || command.reason() == null || command.reason().length() > 500)
            throw new IllegalArgumentException("请提供操作幂等编号、执行单版本与不超过 500 字原因");
        if (!Set.of("release", "start", "cancel").contains(action)) throw new IllegalArgumentException("未知执行单操作");
        if ("release".equals(action) ? command.reservationSeconds() < 1 || command.reservationSeconds() > 86400 : command.reservationSeconds() != 0)
            throw new IllegalArgumentException("下达预约时长须为 1–86400 秒，其他操作填 0");
        if ("cancel".equals(action) && command.reason().isBlank()) throw new IllegalArgumentException("取消须填写原因");
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate(() -> {
            var e = requiredExecution(kernel, id);
            for (var event : e.events()) {
                if (event.operationId().equals(command.operationId())) {
                    if (!event.action().equals(action) || event.expectedVersion() != command.expectedVersion()
                            || event.reservationSeconds() != command.reservationSeconds() || !event.reason().equals(command.reason()))
                        throw new InventoryConflictException("操作编号已绑定不同执行命令");
                    return e;
                }
            }
            if (e.version() != command.expectedVersion()) throw new InventoryConflictException("执行单版本已变化，请刷新");
            long now = kernel.currentOperationTime();
            String state = e.effectiveState(now);
            ExecutionOrder updated;
            switch (action) {
                case "release" -> {
                    if (!Set.of("DRAFT", "EXPIRED").contains(state)) throw new InventoryConflictException("只有待下达或预约已过期的执行单可以下达");
                    validateExecutionRelease(kernel, e);
                    updated = e.transition("RELEASED", now + command.reservationSeconds() * 1000L, action, command, now);
                }
                case "start" -> {
                    if (!"RELEASED".equals(state)) throw new InventoryConflictException("执行单尚未下达、预约已过期或已开工");
                    validateExecutionRelease(kernel, e);
                    updated = e.transition("RUNNING", null, action, command, now);
                }
                default -> {
                    if (!Set.of("DRAFT", "RELEASED", "EXPIRED").contains(state))
                        throw new InventoryConflictException("已开工不能取消或删除；请按实际产出报工");
                    updated = e.transition("CANCELLED", null, action, command, now);
                }
            }
            kernel.executions.put(id, updated);
            return updated;
        });
    }

    private void validateExecutionRelease(InventoryStateKernel kernel, ExecutionOrder execution) {
        if (kernel.executions.values().stream().anyMatch(e -> !e.id().equals(execution.id()) && e.planId().equals(execution.planId()) && e.reserves(kernel.currentOperationTime())))
            throw new InventoryConflictException("同一方案已有其他有效执行单");
        var plan = kernel.findOrLoadPlan(execution.planId());
        if (plan == null || !"PENDING".equals(plan.status())) throw new InventoryConflictException("方案已失效或报工");
        kernel.prepareTaskSolveInternal(kernel.json.readValue(kernel.json.writeValueAsBytes(plan.request()), SolveRequest.class));
        if (!Objects.equals(plan.baseline(), kernel.materialFingerprintInternal(plan.request())))
            throw new InventoryConflictException("方案材料快照已变化，请重新排料");
        kernel.ensureMaterialNotReserved(execution.materialType(), execution.materialId(), execution.planId());
        if ("roll".equals(execution.materialType()) && !"PASSED".equals(kernel.findOrLoadRoll(execution.materialId()).getInspectionStatus()))
            throw new InventoryConflictException("母卷尚未检验合格，不能下达");
        var completed = kernel.completedQuantitiesInternal(execution.taskId());
        var reserved = kernel.reservedQuantities(execution.taskId(), execution.planId());
        var task = kernel.findOrLoadTask(execution.taskId());
        for (var entry : execution.demandQuantities().entrySet()) {
            var line = task.demands().stream().filter(d -> String.valueOf(d.id()).equals(entry.getKey())).findFirst()
                    .orElseThrow(() -> new InventoryConflictException("执行单需求已失效"));
            if (entry.getValue() > line.quantity() - completed.getOrDefault(entry.getKey(), 0) - reserved.getOrDefault(entry.getKey(), 0))
                throw new InventoryConflictException("需求已被其他执行单占用或已完成，不能重复下达");
        }
    }

    Map<String, Object> reportExecution(String id, CutReport report) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate("CUT_REPORT", report == null ? null : report.planId(), "UNAUTHENTICATED_LOCAL", () -> {
            var e = requiredExecution(kernel, id);
            if (report == null || !e.planId().equals(report.planId())) throw new IllegalArgumentException("报工方案与执行单不一致");
            if (!Set.of("RUNNING", "REPORTED").contains(e.state())) throw new InventoryConflictException("执行单尚未开工或已终止");
            return confirmPlanInternal(report);
        });
    }

    private void validateExecutionReport(InventoryStateKernel kernel, SolveRequest request, SolveResponse result, CutReport report) {
        boolean remnant = "remnant".equalsIgnoreCase(request.getFeedPortType());
        String matType = remnant ? "remnant" : "roll";
        String matId = remnant ? request.getSourceRemnantId() : request.getRollId();
        if (kernel.isMaterialReservedByExecution(matType, matId, report.planId()))
            throw new InventoryConflictException("材料已被其他执行单预约或正在加工，请先处理原执行单");
        if (remnant) {
            if (kernel.isMaterialReservedByScheme("remnant", matId, report.planId()))
                throw new InventoryConflictException("料头已被活跃排程方案预约或下发，请先完工或作废原排程方案");
        } else if (kernel.isPlanLinkedToActiveScheme(report.planId())) {
            if (kernel.isRollIntervalReservedByOtherScheme(matId, request.getWindowStartY(), report.actualCutLen(), report.planId()))
                throw new InventoryConflictException("本工位实切区间与其他活跃排程方案预占区间重叠");
        } else if (kernel.isMaterialReservedByScheme("roll", matId, null)) {
            throw new InventoryConflictException("母卷已被活跃排程方案预约或下发，禁止绕过排程方案直接报工");
        }
        var execution = kernel.executions.values().stream().filter(e -> e.planId().equals(report.planId()))
                .max(Comparator.comparing((ExecutionOrder e) -> "RUNNING".equals(e.state())).thenComparingLong(ExecutionOrder::createdAt));
        if (execution.isPresent()) {
            var e = execution.get();
            if (!"RUNNING".equals(e.state())) throw new InventoryConflictException("请通过已下达执行单开工后报工");
            var original = kernel.findOrLoadPlan(e.planId());
            if (original == null || !kernel.json.writeValueAsString(request).equals(kernel.json.writeValueAsString(original.request()))
                    || !kernel.json.writeValueAsString(result).equals(kernel.json.writeValueAsString(original.result())))
                throw new InventoryConflictException("执行报工不得替换已下达方案内容");
        }
    }

    private double skippedCoverage(InventoryStateKernel kernel, String rollId, double from, double to) {
        double covered = 0;
        Collection<Map<String, Object>> source = kernel.store.supportsHotColdLoading()
                ? kernel.store.findCutReportsByRollId(rollId) : kernel.receipts.values();
        for (Map<String, Object> receipt : source) {
            if ("REVERSED".equals(receipt.get("status")) || !"roll".equals(receipt.get("feedPortType")) || !Objects.equals(rollId, receipt.get("rollId"))) continue;
            if (!(receipt.get("undo") instanceof Map<?, ?> undo) || !(undo.get("skippedFrom") instanceof Number a) || !(undo.get("skipped") instanceof Number n)) continue;
            covered += Math.max(0, Math.min(to, a.doubleValue() + n.doubleValue()) - Math.max(from, a.doubleValue()));
        }
        return covered;
    }

    // ==================== 切割计划与调整 ====================

    void rememberPlan(CuttingPlan plan) {
        InventoryStateKernel kernel = kernels.current();
        kernel.mutate(() -> {
            if (!Objects.equals(plan.baseline(), kernel.materialFingerprintInternal(plan.request())))
                throw new IllegalArgumentException("求解期间材料或疵点已更新，请重新排料");
            kernel.plans.put(plan.id(), kernel.json.readValue(kernel.json.writeValueAsBytes(plan), CuttingPlan.class));
            return null;
        });
    }

    CuttingPlan getPlan(String id) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> {
            CuttingPlan plan = kernel.findOrLoadPlan(id);
            if (plan == null) throw new IllegalArgumentException("方案不存在");
            return plan;
        });
    }

    CuttingPlan rememberAdjustment(String parentId, String id, SolveResponse result) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate(() -> {
            CuttingPlan existing = kernel.findOrLoadPlan(id);
            if (existing != null) {
                if (!Objects.equals(existing.parentPlanId(), parentId)
                        || !kernel.json.writeValueAsString(existing.result()).equals(kernel.json.writeValueAsString(result)))
                    throw new IllegalArgumentException("调整操作编号已用于其他内容，请重新校验");
                return existing;
            }
            kernel.ensurePlanNotExecuting(parentId);
            CuttingPlan parent = kernel.findOrLoadPlan(parentId);
            if (parent == null || !"PENDING".equals(parent.status())) throw new IllegalArgumentException("原方案已报工或取消，不能保存调整版");
            kernel.prepareTaskSolveInternal(parent.request());
            if (!Objects.equals(parent.baseline(), kernel.materialFingerprintInternal(parent.request())))
                throw new IllegalArgumentException("材料或疵点已变化，请重新装载并排料");
            CuttingPlan adjusted = new CuttingPlan(id, parent.request(), result, parent.baseline(), "PENDING",
                    LocalDateTime.now().toString(), parentId, parent.version() + 1);
            adjusted = kernel.json.readValue(kernel.json.writeValueAsBytes(adjusted), CuttingPlan.class);
            kernel.plans.put(parentId, parent.withStatus("CANCELLED"));
            kernel.plans.put(id, adjusted);
            return adjusted;
        });
    }

    List<CuttingPlan> taskPlans(String taskId) {
        return taskPlans(taskId, false);
    }

    List<CuttingPlan> taskPlans(String taskId, boolean summary) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> {
            Collection<CuttingPlan> source = (taskId != null && kernel.store.supportsHotColdLoading())
                    ? kernel.store.listTaskPlans(taskId)
                    : kernel.plans.values().stream().filter(p -> Objects.equals(taskId, p.request().getTaskId())).toList();
            return source.stream()
                    .filter(p -> Objects.equals(taskId, p.request().getTaskId()))
                    .map(p -> summary ? summarizePlan(p) : p)
                    .toList();
        });
    }

    private CuttingPlan summarizePlan(CuttingPlan plan) {
        return CuttingExecutionProjectionHelper.summarizePlan(plan);
    }

    Map<String, String> planChecks(String taskId) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> {
            CuttingTask task = kernel.findOrLoadTask(taskId);
            if (task == null) throw new IllegalArgumentException("切割任务不存在");
            Map<String, String> result = new LinkedHashMap<>();
            for (CuttingPlan plan : kernel.plans.values()) {
                if (!Objects.equals(taskId, plan.request().getTaskId()) || !"PENDING".equals(plan.status())) continue;
                String reason = null;
                try {
                    if (!Objects.equals(plan.baseline(), kernel.materialFingerprintInternal(plan.request())))
                        reason = "材料或疵点已更新（验疵、作废疵点或盘点），需重新计算";
                } catch (IllegalArgumentException missing) {
                    reason = "所用材料已不在库存，需重新选料计算";
                }
                if (reason == null && task.revision() != plan.request().getTaskRevision()) reason = "任务需求已改版，需重新计算";
                if (reason != null) result.put(plan.id(), reason);
            }
            return result;
        });
    }

    CuttingPlan changePlanStatus(String id, boolean restore) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate(() -> {
            kernel.ensurePlanNotExecuting(id);
            CuttingPlan plan = kernel.findOrLoadPlan(id);
            if (plan == null || !Set.of("PENDING", "CANCELLED").contains(plan.status()))
                throw new IllegalArgumentException("已报工方案不能取消或恢复，请通过报工记录冲销");
            if (restore) {
                kernel.prepareTaskSolveInternal(plan.request());
                if (!Objects.equals(plan.baseline(), kernel.materialFingerprintInternal(plan.request())))
                    throw new IllegalArgumentException("材料或疵点已更新，请重新排料");
            }
            CuttingPlan updated = plan.withStatus(restore ? "PENDING" : "CANCELLED");
            kernel.plans.put(id, updated);
            return updated;
        });
    }

    Map<String, Object> planDetail(String id) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> CuttingExecutionProjectionHelper.buildPlanDetail(
                getPlan(id), kernel.qualityProjection(kernel.findOrLoadReceipt(id))));
    }

    // ==================== 裁切报工、批次报工与冲销 ====================

    Map<String, Object> confirmPlan(CutReport report) {
        if (report == null || report.planId() == null) throw new IllegalArgumentException("请先取得方案编号");
        InventoryStateKernel kernel = kernels.current();
        Map<String, Object> existing = kernel.read(() -> kernel.findOrLoadReceipt(report.planId()));
        if (existing != null) {
            if ("REVERSED".equals(existing.get("status"))) throw new IllegalArgumentException("该报工已冲销，请重新排料");
            kernel.verifyReportReplay(existing, report);
            return kernel.qualityProjection(existing);
        }
        return kernel.mutate("CUT_REPORT", report.planId(), "UNAUTHENTICATED_LOCAL", () -> confirmPlanInternal(report));
    }

    Map<String, Object> confirmPlanInternal(CutReport report) {
        return confirmPlanInternal(report, Set.of(), null, null);
    }

    Map<String, Object> confirmPlanInternal(CutReport report, Set<String> pendingBatchPlans) {
        return confirmPlanInternal(report, pendingBatchPlans, null, null);
    }

    Map<String, Object> confirmPlanInternal(
            CutReport report,
            Set<String> pendingBatchPlans,
            Map<String, Map<String, Integer>> taskDemandQuantities,
            Map<Integer, SchedulingScheme.TaskDemandAllocation> pieceSources
    ) {
        InventoryStateKernel kernel = kernels.current();
        Map<String, Object> receipt = kernel.findOrLoadReceipt(report.planId());
        if (receipt != null) {
            if ("REVERSED".equals(receipt.get("status"))) throw new IllegalArgumentException("该报工已冲销，请重新排料");
            kernel.verifyReportReplay(receipt, report);
            return kernel.qualityProjection(receipt);
        }
        CuttingPlan plan = kernel.findOrLoadPlan(report.planId());
        if (plan == null || !"PENDING".equals(plan.status())) throw new IllegalArgumentException("方案不存在或已取消，请重新排料");
        if (!Objects.equals(plan.baseline(), kernel.materialFingerprintInternal(plan.request())))
            throw new IllegalArgumentException("材料或疵点已更新，请重新装载并排料");
        Map<String, Object> result = confirmInternal(kernel, plan.request(), plan.result(), report, pendingBatchPlans, taskDemandQuantities, pieceSources);
        kernel.plans.put(plan.id(), plan.withStatus("CONFIRMED"));
        return kernel.qualityProjection(result);
    }

    Map<String, Object> confirm(SolveRequest request, SolveResponse plan, CutReport report) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate("CUT_REPORT", report.planId(), "UNAUTHENTICATED_LOCAL",
                () -> confirmInternal(kernel, request, plan, report, Set.of(), null, null));
    }

    Map<String, Object> confirm(SolveRequest request, SolveResponse plan, CutReport report, String baseline) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.mutate("CUT_REPORT", report.planId(), "UNAUTHENTICATED_LOCAL", () -> {
            if (!Objects.equals(baseline, kernel.materialFingerprintInternal(request)))
                throw new IllegalArgumentException("材料或疵点已更新，请重新装载并排料");
            return confirmInternal(kernel, request, plan, report, Set.of(), null, null);
        });
    }

    private void validateTaskReport(InventoryStateKernel kernel, SolveRequest request, SolveResponse plan, ReportOutput result) {
        if (request.getTaskId() == null) return;
        CuttingTask task = kernel.findOrLoadTask(request.getTaskId());
        if (task == null || task.revision() != request.getTaskRevision()) throw new IllegalArgumentException("任务已更新，请重新载入需求");
        boolean remnant = "remnant".equals(request.getFeedPortType());
        var roll = kernel.findOrLoadRoll(request.getRollId());
        var stock = remnant ? kernel.findOrLoadRemnant(request.getSourceRemnantId()) : null;
        String model = remnant ? (stock == null ? null : stock.getMaterialBatch()) : (roll == null ? null : roll.getRollModel());
        if (!Objects.equals(task.materialModel(), model)) throw new IllegalArgumentException("材料型号与任务需求不一致");
        if (remnant && !Objects.equals(stock.getSourceRollId(), request.getRollId())) throw new IllegalArgumentException("料头来源母卷不一致");
        kernel.validateBatchAndColorInternal(task, roll, remnant ? stock : null);
        if (plan.getPieces().stream().anyMatch(p -> p.getDemandId() == null)) throw new IllegalArgumentException("裁片缺少需求归属");
        Map<Integer, Long> good = result.qualified().stream().collect(Collectors.groupingBy(p -> p.getDemandId(), Collectors.counting()));
        Map<String, Integer> completed = kernel.completedQuantitiesInternal(task.id());
        var reserved = kernel.reservedQuantities(task.id(), plan.getPlanId());
        for (var piece : plan.getPieces()) {
            var line = task.demands().stream().filter(d -> d.id() == piece.getDemandId()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("裁片缺少需求归属"));
            double w = piece.isRotated() ? line.length() : line.width(), l = piece.isRotated() ? line.width() : line.length();
            if (Math.abs(piece.getW() - w) > .001 || Math.abs(piece.getL() - l) > .001)
                throw new IllegalArgumentException("裁片尺寸与当前需求不一致");
            if (good.getOrDefault(line.id(), 0L) > line.quantity() - completed.getOrDefault(String.valueOf(line.id()), 0) - reserved.getOrDefault(String.valueOf(line.id()), 0))
                throw new IllegalArgumentException("合格裁片超过当前剩余需求，请刷新任务后核对");
        }
    }

    private Map<String, Object> confirmInternal(InventoryStateKernel kernel, SolveRequest request, SolveResponse plan, CutReport report,
                                                Set<String> pendingBatchPlans,
                                                Map<String, Map<String, Integer>> taskDemandQuantities,
                                                Map<Integer, SchedulingScheme.TaskDemandAllocation> pieceSources) {
        Map<String, Object> old = kernel.findOrLoadReceipt(report.planId());
        if (old != null) {
            if ("REVERSED".equals(old.get("status"))) throw new IllegalArgumentException("该报工已撤回，请重新排料");
            kernel.verifyReportReplay(old, report);
            return old;
        }
        validateExecutionReport(kernel, request, plan, report);
        ReportOutput output = ReportOutput.resolve(plan, report);
        validateTaskReport(kernel, request, plan, output);
        boolean remnantFeed = "remnant".equalsIgnoreCase(request.getFeedPortType());
        MotherRollInfo roll = kernel.findOrLoadRoll(request.getRollId());
        RemnantStock parent = remnantFeed ? kernel.findOrLoadRemnant(request.getSourceRemnantId()) : null;
        if (remnantFeed && (parent == null || !"AVAILABLE".equals(parent.getStatus()))) {
            throw new IllegalArgumentException("原料头已不可用，请重新装载");
        }
        if (!remnantFeed && roll == null) throw new IllegalArgumentException("母卷不存在，请先从母卷档案装载");
        if (remnantFeed ? (Math.abs(parent.getWidth() - request.getRollW()) > 0.001 ||
                Math.abs(parent.getLength() - request.getRollL()) > 0.001) :
                Math.abs(roll.getWidth() - request.getRollW()) > 0.001) {
            throw new IllegalArgumentException("母料尺寸与库存档案不一致，请重新装载");
        }

        double len = report.actualCutLen();
        double used = remnantFeed ? 0 : roll.getUsedLength(), start0 = request.getWindowStartY();
        double skipped = remnantFeed ? 0 : Math.max(0, start0 - used);
        double consumed = remnantFeed ? 0 : start0 >= used - 0.001 ? skipped + len
                : Math.max(0, len - skippedCoverage(kernel, request.getRollId(), start0, start0 + len));
        if (remnantFeed ? len != 0 : (!Double.isFinite(len) || len <= 0 || len > request.getRollL() || consumed > roll.getCurrentRemainingLength() + 0.001)) {
            throw new IllegalArgumentException("实切长度无效或超过母卷剩余长度");
        }
        if (!remnantFeed) {
            double start = request.getWindowStartY();
            if (!Double.isFinite(start) || start < 0 || start + len > roll.getTotalLength()) {
                throw new IllegalArgumentException("红框实切区间超出母卷范围");
            }
            Map<String, Map<String, Object>> rollReports = new LinkedHashMap<>();
            if (kernel.store.supportsHotColdLoading()) {
                for (Map<String, Object> dbRec : kernel.store.findCutReportsByRollId(request.getRollId())) {
                    if (dbRec.get("planId") != null) rollReports.put(dbRec.get("planId").toString(), dbRec);
                }
            }
            rollReports.putAll(kernel.receipts);
            for (Map<String, Object> receipt : rollReports.values()) {
                if ("REVERSED".equals(receipt.get("status"))) continue;
                if (!request.getRollId().equals(receipt.get("rollId")) || !"roll".equals(receipt.get("feedPortType"))) continue;
                double oldStart = ((Number) receipt.get("windowStartY")).doubleValue();
                double oldEnd = oldStart + ((Number) receipt.get("actualCutLen")).doubleValue();
                double end = start + len;
                double noise = 4 * Math.max(Math.max(Math.ulp(start), Math.ulp(end)),
                        Math.max(Math.ulp(oldStart), Math.ulp(oldEnd)));
                if (Math.min(end, oldEnd) - Math.max(start, oldStart) > noise) {
                    boolean pendingConflict = pendingBatchPlans.contains(receipt.get("planId"));
                    throw new IllegalArgumentException(pendingConflict
                            ? "本工位实切区间与本批次待报工工位重叠，请核对工位位置和实切长度"
                            : "本工位实切区间与已报工区间重叠，请移动到未切区间");
                }
            }
        }
        double maxPieceY = output.cutPieces().stream().mapToDouble(p -> p.getY() + p.getL()).max().orElse(0);
        if (!remnantFeed && len + 0.001 < maxPieceY) throw new IllegalArgumentException("实切长度短于合格或异常裁片的末端");
        List<RemnantPiece> actual = report.actualRemnants() == null ? List.of() : report.actualRemnants();
        if (remnantFeed && !actual.isEmpty()) throw new IllegalArgumentException("料头只使用一次，剩余部分不再回收；请退回核对后重新报工");
        double remArea = 0;
        Set<String> seen = new HashSet<>();
        List<double[]> recoveredBounds = new ArrayList<>();
        double sourceLength = remnantFeed ? parent.getLength() : len;
        var recoveryCandidates = output.recoveryCandidates(plan, sourceLength);
        double tolRaw = toleranceSupplier.getAsDouble();
        double tolerance = Double.isFinite(tolRaw) ? Math.max(0, tolRaw) : 0;
        for (RemnantPiece item : actual) {
            if (item == null || item.getId() == null || !seen.add(item.getId())) throw new IllegalArgumentException("料头编号重复或为空");
            RemnantPiece proposed = recoveryCandidates.get(item.getId());
            if (proposed == null) throw new IllegalArgumentException("料头不属于当前排料或未切区域: " + item.getId());
            if (!Double.isFinite(item.getW()) || !Double.isFinite(item.getL()) || item.getW() <= 0 || item.getL() <= 0 ||
                    item.getW() > proposed.getW() + tolerance + 0.001 || item.getL() > proposed.getL() + tolerance + 0.001 ||
                    (proposed.isHasDefect() && !item.isHasDefect()) ||
                    proposed.getX() < 0 || proposed.getY() < 0 ||
                    proposed.getX() + item.getW() > request.getRollW() + 0.001 ||
                    proposed.getY() + item.getL() > sourceLength + 0.001) {
                throw new IllegalArgumentException("实测料头超出排料范围: " + item.getId());
            }
            boolean intersectsPiece = output.cutPieces().stream().anyMatch(piece -> overlaps(
                    proposed.getX(), proposed.getY(), item.getW(), item.getL(),
                    piece.getX(), piece.getY(), piece.getW(), piece.getL()));
            boolean intersectsRemnant = recoveredBounds.stream().anyMatch(bounds -> overlaps(
                    proposed.getX(), proposed.getY(), item.getW(), item.getL(),
                    bounds[0], bounds[1], bounds[2], bounds[3]));
            if (intersectsPiece || intersectsRemnant) {
                throw new IllegalArgumentException("实测料头与成品或其他料头重叠: " + item.getId());
            }
            recoveredBounds.add(new double[]{proposed.getX(), proposed.getY(), item.getW(), item.getL()});
            remArea += item.getW() * item.getL() / 1_000_000.0;
        }
        double sourceArea = (remnantFeed ? parent.getArea() : request.getRollW() * len / 1_000_000.0);
        if (output.qualifiedArea() + output.rejectedArea() + remArea > sourceArea + 0.001)
            throw new IllegalArgumentException("合格、异常裁片与料头面积超过实切用料面积");

        Map<String, Object> undo = new LinkedHashMap<>();
        if (remnantFeed) {
            undo.put("parentBefore", kernel.json.writeValueAsString(parent));
            parent.setStatus("CONSUMED");
            parent.setConsumedAt(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
            undo.put("parentAfter", kernel.json.writeValueAsString(parent));
        } else {
            undo.put("remainingBefore", roll.getCurrentRemainingLength());
            undo.put("usedBefore", roll.getUsedLength());
            if (skipped > 0.001) {
                undo.put("skippedFrom", used);
                undo.put("skipped", skipped);
            }
            roll.setCurrentRemainingLength(roll.getCurrentRemainingLength() - consumed);
            roll.setUsedLength(roll.getUsedLength() + consumed);
            undo.put("remainingAfter", roll.getCurrentRemainingLength());
            undo.put("usedAfter", roll.getUsedLength());
        }
        List<RemnantStock> children = new ArrayList<>();
        List<Map<String, Object>> recoveredGeometry = new ArrayList<>();
        for (RemnantPiece item : actual) {
            if (item.getW() < request.getMinRemnantWidth() || item.getL() < request.getMinRemnantLength()) continue;
            RemnantPiece proposed = recoveryCandidates.get(item.getId());
            List<Defect> childDefects = new ArrayList<>();
            for (Defect defect : request.getDefects()) {
                double left = Math.max(proposed.getX(), defect.getSafeX());
                double top = Math.max(proposed.getY(), defect.getSafeY());
                double right = Math.min(proposed.getX() + item.getW(), defect.getSafeX() + defect.getSafeW());
                double bottom = Math.min(proposed.getY() + item.getL(), defect.getSafeY() + defect.getSafeH());
                if (right > left && bottom > top) {
                    childDefects.add(new Defect(defect.getId(), left - proposed.getX(), top - proposed.getY(),
                            right - left, bottom - top, 0, defect.getDefectType(), defect.getTypeName(),
                            defect.getSeverity(), defect.getPoints(), defect.getDetectionSource(),
                            defect.getAvoidanceStrategy(), defect.getDescription()));
                }
            }
            String id = "REM-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMM")) + "-" +
                    String.format("%03d", kernel.remnantSeq.incrementAndGet());
            RemnantStock child = new RemnantStock(id, item.getW(), item.getL(),
                    report.location() == null || report.location().isBlank() ? "现场料头架" : report.location(),
                    request.getRollModel(), item.isHasDefect() && childDefects.isEmpty() ? "QUARANTINED" : "AVAILABLE",
                    request.getRollId(), item.isHasDefect() || !childDefects.isEmpty(), item.getStatus());
            child.setDefects(childDefects);
            child.setParentRemnantId(remnantFeed ? parent.getId() : null);
            child.setGeneration(remnantFeed ? parent.getGeneration() + 1 : 1);
            kernel.inheritLineageMetadata(child, roll, parent);
            child.setCreatedAt(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
            kernel.remnantPool.put(id, child);
            children.add(child);
            recoveredGeometry.add(Map.of("id", id, "sourceCandidateId", proposed.getId(), "x", proposed.getX(), "y", proposed.getY(),
                    "w", item.getW(), "l", item.getL(), "area", child.getArea(), "hasDefect", child.isHasDefect()));
        }
        Map<String, Object> receipt = CuttingExecutionProjectionHelper.buildCutReceipt(
                report, request, output, undo, taskDemandQuantities, pieceSources,
                remnantFeed, len, roll, sourceArea, children, recoveredGeometry,
                kernel.countRevision(remnantFeed ? "remnant" : "roll",
                        remnantFeed ? request.getSourceRemnantId() : request.getRollId()),
                kernel.json
        );
        kernel.receipts.put(report.planId(), receipt);
        CuttingQualityDispositionSupport.finishExecution(kernel, report.planId(), "REPORTED");
        return receipt;
    }

    private static boolean overlaps(double x, double y, double w, double l,
                                    double otherX, double otherY, double otherW, double otherL) {
        return CuttingExecutionProjectionHelper.overlaps(x, y, w, l, otherX, otherY, otherW, otherL);
    }

    List<Map<String, Object>> reportBatch(List<CutReport> reports, boolean preview) {
        if (reports == null || reports.isEmpty() || reports.size() > 100)
            throw new IllegalArgumentException("请选择 1 至 100 个待报工工位");
        InventoryStateKernel kernel = kernels.current();
        Supplier<List<Map<String, Object>>> command = () -> {
            Set<String> seen = new HashSet<>();
            Set<String> pendingBatchPlans = new HashSet<>();
            List<Map<String, Object>> result = new ArrayList<>();
            String taskId = null;
            for (CutReport report : reports) {
                if (report == null || report.planId() == null || !seen.add(report.planId()))
                    throw new IllegalArgumentException("待报工方案编号为空或重复");
                CuttingPlan plan = kernel.findOrLoadPlan(report.planId());
                if (plan == null || plan.request().getTaskId() == null)
                    throw new IllegalArgumentException("待报工方案不存在或未关联任务");
                if (taskId == null) taskId = plan.request().getTaskId();
                if (!taskId.equals(plan.request().getTaskId())) throw new IllegalArgumentException("集中报工必须属于同一任务");
                boolean alreadyReported = kernel.findOrLoadReceipt(report.planId()) != null;
                result.add(confirmPlanInternal(report, pendingBatchPlans));
                if (!alreadyReported) pendingBatchPlans.add(report.planId());
            }
            return result;
        };
        if (!preview) return kernel.mutate("CUT_REPORT_BATCH", null, "UNAUTHENTICATED_LOCAL", command);
        return kernel.withWriteLock(() -> {
            var backup = kernel.captureBackup();
            try {
                return command.get();
            } finally {
                kernel.restoreBackup(backup);
            }
        });
    }

    Map<String, Object> reverseReport(String planId, String reason) {
        return qualityDispositionSupport.reverseReport(planId, reason);
    }

    // ==================== 复检处置、受控撤销与聚合对账 ====================

    Map<String, Object> getReceipt(String planId) {
        return qualityDispositionSupport.getReceipt(planId);
    }

    Map<String, Object> qualityReview(String planId) {
        return qualityDispositionSupport.qualityReview(planId);
    }

    QualityDisposition disposeQuality(String planId, QualityDisposition.Command command) {
        return qualityDispositionSupport.disposeQuality(planId, command);
    }

    Map<String, Object> revokeQualityDisposition(String reportId, String dispositionId,
                                                 String idempotencyKey, String operatorInput, String reasonInput) {
        return qualityDispositionSupport.revokeQualityDisposition(reportId, dispositionId, idempotencyKey, operatorInput, reasonInput);
    }

    List<Map<String, Object>> taskReports(String taskId) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> kernel.taskReportsInternal(taskId));
    }

    Map<String, Integer> completedQuantities(String taskId) {
        InventoryStateKernel kernel = kernels.current();
        return kernel.read(() -> kernel.completedQuantitiesInternal(taskId));
    }

    Map<String, Object> reconciliationReports(int limit, int offset, String statusFilter, String taskIdFilter) {
        return qualityDispositionSupport.reconciliationReports(limit, offset, statusFilter, taskIdFilter);
    }
}
