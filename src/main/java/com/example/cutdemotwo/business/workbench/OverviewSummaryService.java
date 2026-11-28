package com.example.cutdemotwo.business.workbench;

import com.example.cutdemotwo.business.cutting.ProductionCostAndProcurementService;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.cutting.SchedulingStudioService;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.model.RemnantStock;
import com.example.cutdemotwo.business.model.SchedulingScheme;
import com.example.cutdemotwo.business.optimization.OptimizationService;
import com.example.cutdemotwo.contracts.jobs.WorkbenchSchemeDraft;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 数字大屏总览只读聚合服务（严格只读、零库存/数据库写入）：
 * 聚合待排需求池、母卷/料头材料池、待审 AI 草案、已选排程方案、成本与采购预警及账实/引擎健康态。
 */
@Service
public class OverviewSummaryService {
    private static final int TOP_LIMIT = 10;

    private final SchedulingStudioService studioService;
    private final RemnantService remnantService;
    private final WorkbenchDraftService draftService;
    private final ProductionCostAndProcurementService costAndProcurementService;
    private final OptimizationService optimizationService;
    private final Clock clock;

    @Autowired
    public OverviewSummaryService(
            SchedulingStudioService studioService,
            RemnantService remnantService,
            WorkbenchDraftService draftService,
            ProductionCostAndProcurementService costAndProcurementService,
            OptimizationService optimizationService
    ) {
        this(studioService, remnantService, draftService, costAndProcurementService, optimizationService, Clock.systemUTC());
    }

    public OverviewSummaryService(
            SchedulingStudioService studioService,
            RemnantService remnantService,
            WorkbenchDraftService draftService,
            ProductionCostAndProcurementService costAndProcurementService,
            OptimizationService optimizationService,
            Clock clock
    ) {
        this.studioService = Objects.requireNonNull(studioService, "studioService");
        this.remnantService = Objects.requireNonNull(remnantService, "remnantService");
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.costAndProcurementService = Objects.requireNonNull(costAndProcurementService, "costAndProcurementService");
        this.optimizationService = Objects.requireNonNull(optimizationService, "optimizationService");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public record OverviewSummaryResult(
            String generatedAt,
            OverviewKpis kpis,
            WorkflowCounts workflowCounts,
            OverviewTodoLists todo,
            OverviewHealth health
    ) {}

    public record OverviewKpis(
            int openTasksCount,
            int openOrderPieces,
            int urgentTasksCount,
            int totalTasksCount,
            int availableRollsCount,
            double availableRollLengthM,
            int pendingInspectionRollsCount,
            int quarantinedRollsCount,
            int availableRemnantsCount,
            double availableRemnantAreaM2,
            long pendingDraftsCount,
            int staleDraftsCount,
            int activeSchemesCount,
            int awaitingRollSchemesCount,
            int readyToCutSchemesCount,
            int dispatchedMesSchemesCount,
            int completedSchemesCount,
            double avgPlannedUtilizationPct,
            int totalReports,
            double netGoodAreaM2,
            double recoveredRemnantAreaM2,
            int shortageModelsCount,
            String reconciliationStatus,
            long ledgerRevision,
            int ledgerEntryCount,
            int reconciliationIssueCount
    ) {}

    public record WorkflowCounts(
            int step1OpenTasks,
            long step2PendingDrafts,
            int step3DeliverableSchemes,
            int step4ShortageModels,
            int step4PendingInspectionRolls,
            int step4TotalReports
    ) {}

    public record OpenTaskTodoItem(
            String id,
            String name,
            String materialModel,
            String dimension,
            String status,
            String priority,
            String dueDate,
            int orderedTotal,
            int plannedTotal,
            int completedTotal,
            int openTotal,
            long schemeCount
    ) {}

    public record PendingDraftTodoItem(
            String draftId,
            String taskId,
            String resultId,
            String materialType,
            String materialId,
            String status,
            boolean stale,
            List<String> staleReasons,
            String expiresAt,
            String issuedAt,
            String batchGroupId,
            String workbenchUrl,
            String note
    ) {}

    public record PendingRollTodoItem(
            String rollId,
            String rollModel,
            double widthMm,
            double totalLengthMm,
            double currentRemainingLengthMm,
            String storageLocation,
            String inspectionStatus,
            String createdAt
    ) {}

    public record ActiveSchemeTodoItem(
            String id,
            String title,
            String dimension,
            String taskId,
            String taskName,
            String materialModel,
            String rollId,
            String state,
            double utilizationPct,
            double occupiedLengthMm,
            int placedCount,
            int requestedCount,
            boolean canBindRoll,
            boolean canComplete,
            String createdAt
    ) {}

    public record OverviewTodoLists(
            List<OpenTaskTodoItem> openTasksTop10,
            List<PendingDraftTodoItem> pendingDraftsTop10,
            List<PendingRollTodoItem> pendingRollsTop10,
            List<ActiveSchemeTodoItem> activeSchemesTop10
    ) {}

    public record EngineStatusItem(
            String id,
            String version,
            boolean available,
            List<String> modes
    ) {}

    public record OverviewHealth(
            String overallStatus,
            String storageStatus,
            long revision,
            String reconciliationStatus,
            boolean slittingAvailable,
            int available2DEnginesCount,
            int total2DEnginesCount,
            int workers,
            List<EngineStatusItem> engines
    ) {}

    public OverviewSummaryResult getSummary() {
        List<Map<String, Object>> demandPool = safeList(studioService.listDemandPool());
        List<MotherRollInfo> rolls = safeList(remnantService.getMotherRolls());
        List<RemnantStock> availableRemnants = safeList(remnantService.getAvailableRemnants());
        WorkbenchDraftService.DraftListPage draftPage = draftService.listDrafts(
                WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION, null, null, 0, TOP_LIMIT);
        List<Map<String, Object>> schemeViews = safeList(studioService.listSchemes(null, null, true));
        ProductionCostAndProcurementService.CostSummaryResult costSummary =
                costAndProcurementService.summarizeCosts(25.0, 0.7);
        ProductionCostAndProcurementService.ProcurementSuggestionsResult procurement =
                costAndProcurementService.suggestProcurement(15.0, 50.0);
        Map<String, Object> reconciliation = safeMap(remnantService.reconcileInventory());
        Map<String, Object> storageHealth = safeMap(remnantService.healthStatus());
        Map<String, Object> capabilities = safeMap(optimizationService.capabilities());

        return buildSummary(
                demandPool, rolls, availableRemnants, draftPage, schemeViews,
                costSummary, procurement, reconciliation, storageHealth, capabilities
        );
    }

    private OverviewSummaryResult buildSummary(
            List<Map<String, Object>> demandPool,
            List<MotherRollInfo> rolls,
            List<RemnantStock> availableRemnants,
            WorkbenchDraftService.DraftListPage draftPage,
            List<Map<String, Object>> schemeViews,
            ProductionCostAndProcurementService.CostSummaryResult costSummary,
            ProductionCostAndProcurementService.ProcurementSuggestionsResult procurement,
            Map<String, Object> reconciliation,
            Map<String, Object> storageHealth,
            Map<String, Object> capabilities
    ) {
        List<OpenTaskTodoItem> openTasks = new ArrayList<>();
        int openOrderPieces = 0;
        int urgentTasksCount = 0;
        for (Map<String, Object> row : demandPool) {
            if (row == null) continue;
            int openTotal = intVal(row.get("openTotal"));
            String status = strVal(row.get("status"), "OPEN");
            if (openTotal > 0 && !"COMPLETED".equalsIgnoreCase(status)) {
                openOrderPieces += openTotal;
                String priority = strVal(row.get("priority"), "NORMAL");
                if ("URGENT".equalsIgnoreCase(priority)) {
                    urgentTasksCount++;
                }
                openTasks.add(new OpenTaskTodoItem(
                        strVal(row.get("id"), ""),
                        strVal(row.get("name"), ""),
                        strVal(row.get("materialModel"), ""),
                        strVal(row.get("dimension"), "RECT_2D"),
                        status,
                        priority,
                        strOrNull(row.get("dueDate")),
                        intVal(row.get("orderedTotal")),
                        intVal(row.get("plannedTotal")),
                        intVal(row.get("completedTotal")),
                        openTotal,
                        longVal(row.get("schemeCount"))
                ));
            }
        }
        openTasks.sort(Comparator
                .comparingInt((OpenTaskTodoItem t) -> priorityRank(t.priority()))
                .thenComparing(t -> t.dueDate() == null || t.dueDate().isBlank() ? "\uffff" : t.dueDate())
                .thenComparing(Comparator.comparingInt(OpenTaskTodoItem::openTotal).reversed())
                .thenComparing(OpenTaskTodoItem::id));
        List<OpenTaskTodoItem> openTasksTop10 = openTasks.stream().limit(TOP_LIMIT).toList();

        int availableRollsCount = 0;
        double availableRollLengthMm = 0.0;
        int pendingInspectionRollsCount = 0;
        int quarantinedRollsCount = 0;
        List<PendingRollTodoItem> pendingRolls = new ArrayList<>();
        for (MotherRollInfo roll : rolls) {
            if (roll == null) continue;
            String insp = roll.getInspectionStatus() == null ? "PASSED" : roll.getInspectionStatus().trim().toUpperCase(Locale.ROOT);
            if ("SCRAPPED".equals(insp)) continue;
            if ("PENDING".equals(insp)) {
                pendingInspectionRollsCount++;
                pendingRolls.add(new PendingRollTodoItem(
                        nullSafe(roll.getRollId()),
                        nullSafe(roll.getRollModel()),
                        roll.getWidth(),
                        roll.getTotalLength(),
                        roll.getCurrentRemainingLength(),
                        nullSafe(roll.getStorageLocation()),
                        insp,
                        nullSafe(roll.getCreatedAt())
                ));
            } else if ("QUARANTINED".equals(insp)) {
                quarantinedRollsCount++;
            } else if ("PASSED".equals(insp) && roll.getCurrentRemainingLength() > 0) {
                availableRollsCount++;
                availableRollLengthMm += roll.getCurrentRemainingLength();
            }
        }
        pendingRolls.sort(Comparator
                .comparing(PendingRollTodoItem::createdAt, Comparator.reverseOrder())
                .thenComparing(PendingRollTodoItem::rollId));
        List<PendingRollTodoItem> pendingRollsTop10 = pendingRolls.stream().limit(TOP_LIMIT).toList();

        double availableRemnantAreaM2 = 0.0;
        for (RemnantStock rm : availableRemnants) {
            if (rm != null && "AVAILABLE".equalsIgnoreCase(rm.getStatus())) {
                availableRemnantAreaM2 += rm.getArea();
            }
        }

        List<WorkbenchSchemeDraft> draftItems = draftPage == null || draftPage.items() == null ? List.of() : draftPage.items();
        long pendingDraftsCount = draftPage == null ? 0L : draftPage.pendingCount();
        int staleDraftsCount = (int) draftItems.stream().filter(WorkbenchSchemeDraft::stale).count();
        List<PendingDraftTodoItem> pendingDraftsTop10 = draftItems.stream()
                .limit(TOP_LIMIT)
                .map(d -> new PendingDraftTodoItem(
                        d.draftId(),
                        d.target() == null ? null : d.target().taskId(),
                        d.target() == null ? null : d.target().resultId(),
                        d.target() == null ? null : d.target().materialType(),
                        d.target() == null ? null : d.target().materialId(),
                        d.status(),
                        d.stale(),
                        d.staleReasons(),
                        d.expiresAt(),
                        d.issuedAt(),
                        d.batchGroupId(),
                        d.workbenchUrl(),
                        d.note()
                ))
                .toList();

        int awaitingRoll = 0;
        int readyToCut = 0;
        int dispatchedMes = 0;
        int completedSchemes = 0;
        double utilSum = 0.0;
        int utilCount = 0;
        List<ActiveSchemeTodoItem> activeSchemes = new ArrayList<>();
        for (Map<String, Object> view : schemeViews) {
            if (view == null || !(view.get("scheme") instanceof SchedulingScheme s)) continue;
            String state = s.state();
            boolean isActive = SchedulingScheme.STATE_AWAITING_ROLL.equals(state)
                    || SchedulingScheme.STATE_READY_TO_CUT.equals(state)
                    || SchedulingScheme.STATE_DISPATCHED_MES.equals(state);
            if (SchedulingScheme.STATE_AWAITING_ROLL.equals(state)) awaitingRoll++;
            else if (SchedulingScheme.STATE_READY_TO_CUT.equals(state)) readyToCut++;
            else if (SchedulingScheme.STATE_DISPATCHED_MES.equals(state)) dispatchedMes++;
            else if (SchedulingScheme.STATE_COMPLETED.equals(state)) completedSchemes++;

            if (!SchedulingScheme.STATE_CANCELLED.equals(state) && !SchedulingScheme.STATE_REVERSED.equals(state)
                    && Double.isFinite(s.utilizationPct()) && s.utilizationPct() > 0) {
                utilSum += s.utilizationPct();
                utilCount++;
            }
            if (isActive && activeSchemes.size() < TOP_LIMIT) {
                activeSchemes.add(new ActiveSchemeTodoItem(
                        s.id(), s.title(), s.dimension(), s.taskId(), s.taskName(), s.materialModel(),
                        s.rollId(), state, round2(s.utilizationPct()), round2(s.occupiedLengthMm()),
                        s.placedCount(), s.requestedCount(),
                        Boolean.TRUE.equals(view.get("canBindRoll")),
                        Boolean.TRUE.equals(view.get("canComplete")),
                        s.createdAt()
                ));
            }
        }
        int activeSchemesCount = awaitingRoll + readyToCut + dispatchedMes;
        double avgUtilPct = utilCount > 0 ? round2(utilSum / utilCount) : 0.0;

        int totalReports = costSummary != null && costSummary.summary() != null ? costSummary.summary().totalReports() : 0;
        double netGoodAreaM2 = costSummary != null && costSummary.summary() != null ? round2(costSummary.summary().netGoodAreaM2()) : 0.0;
        double recoveredRemnantAreaM2 = costSummary != null && costSummary.summary() != null ? round2(costSummary.summary().recoveredRemnantAreaM2()) : 0.0;
        int shortageModelsCount = procurement != null ? procurement.shortageModels() : 0;

        String reconciliationStatus = strVal(reconciliation.get("status"), "NOT_INITIALIZED");
        long ledgerRevision = longVal(reconciliation.get("revision"));
        int ledgerEntryCount = intVal(reconciliation.get("entryCount"));
        int reconciliationIssueCount = reconciliation.get("issues") instanceof List<?> list ? list.size() : 0;

        boolean storageHealthy = Boolean.TRUE.equals(storageHealth.get("storageHealthy"));
        String storageStatus = storageHealthy ? "UP" : "DOWN";
        long healthRevision = longVal(storageHealth.get("revision"));
        if (healthRevision == 0L) healthRevision = ledgerRevision;

        boolean slittingAvailable = extractSlittingAvailable(capabilities);
        int workers = extractWorkers(capabilities);
        List<EngineStatusItem> engines = extractEngines(capabilities);
        int available2DEnginesCount = (int) engines.stream().filter(EngineStatusItem::available).count();
        String overallStatus = !storageHealthy ? "DOWN" : (available2DEnginesCount == 0 ? "DEGRADED" : "UP");

        OverviewKpis kpis = new OverviewKpis(
                openTasks.size(),
                openOrderPieces,
                urgentTasksCount,
                demandPool.size(),
                availableRollsCount,
                round2(availableRollLengthMm / 1000.0),
                pendingInspectionRollsCount,
                quarantinedRollsCount,
                availableRemnants.size(),
                round2(availableRemnantAreaM2),
                pendingDraftsCount,
                staleDraftsCount,
                activeSchemesCount,
                awaitingRoll,
                readyToCut,
                dispatchedMes,
                completedSchemes,
                avgUtilPct,
                totalReports,
                netGoodAreaM2,
                recoveredRemnantAreaM2,
                shortageModelsCount,
                reconciliationStatus,
                ledgerRevision,
                ledgerEntryCount,
                reconciliationIssueCount
        );
        WorkflowCounts workflowCounts = new WorkflowCounts(
                openTasks.size(),
                pendingDraftsCount,
                activeSchemesCount,
                shortageModelsCount,
                pendingInspectionRollsCount,
                totalReports
        );
        OverviewTodoLists todo = new OverviewTodoLists(
                openTasksTop10,
                pendingDraftsTop10,
                pendingRollsTop10,
                activeSchemes
        );
        OverviewHealth health = new OverviewHealth(
                overallStatus,
                storageStatus,
                healthRevision,
                reconciliationStatus,
                slittingAvailable,
                available2DEnginesCount,
                engines.size(),
                workers,
                engines
        );
        return new OverviewSummaryResult(clock.instant().toString(), kpis, workflowCounts, todo, health);
    }

    private static boolean extractSlittingAvailable(Map<String, Object> capabilities) {
        if (capabilities.get("slittingEngine") instanceof Map<?, ?> m) {
            return Boolean.TRUE.equals(m.get("available"));
        }
        return false;
    }

    private static int extractWorkers(Map<String, Object> capabilities) {
        if (capabilities.get("limits") instanceof Map<?, ?> m) {
            return intVal(m.get("workers"));
        }
        return 0;
    }

    private static List<EngineStatusItem> extractEngines(Map<String, Object> capabilities) {
        Object raw = capabilities.get("engines");
        if (!(raw instanceof List<?> list)) return List.of();
        List<EngineStatusItem> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof EngineCapabilities ec) {
                out.add(new EngineStatusItem(ec.id(), ec.version(), ec.available(), ec.modes() == null ? List.of() : ec.modes()));
            } else if (item instanceof Map<?, ?> m) {
                List<String> modes = m.get("modes") instanceof List<?> ms
                        ? ms.stream().map(String::valueOf).toList()
                        : List.of();
                out.add(new EngineStatusItem(strVal(m.get("id"), ""), strVal(m.get("version"), ""),
                        Boolean.TRUE.equals(m.get("available")), modes));
            }
        }
        return List.copyOf(out);
    }

    private static int priorityRank(String priority) {
        if (priority == null) return 2;
        return switch (priority.toUpperCase(Locale.ROOT)) {
            case "URGENT" -> 0;
            case "HIGH" -> 1;
            case "NORMAL" -> 2;
            case "LOW" -> 3;
            default -> 2;
        };
    }

    private static <T> List<T> safeList(List<T> input) {
        return input == null ? List.of() : input;
    }

    private static Map<String, Object> safeMap(Map<String, Object> input) {
        return input == null ? Map.of() : input;
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }

    private static String strVal(Object o, String fallback) {
        if (o == null) return fallback;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? fallback : s;
    }

    private static String strOrNull(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    private static int intVal(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static long longVal(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static double round2(double v) {
        return Double.isFinite(v) ? Math.rint(v * 100.0) / 100.0 : 0.0;
    }
}
