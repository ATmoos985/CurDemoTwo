import { requestJSON } from '../../lib/core/util.js';
import { fetchWorkbenchDrafts, WorkbenchDraftDto } from '../workbench/draftInboxApi';

export interface OverviewHealthInput {
  ok: boolean;
  workers?: number;
  engineCount?: number;
}

export interface OverviewKpiSnapshot {
  openOrderCount: number;
  openPieceCount: number;
  urgentOrderCount: number;
  passedRollCount: number;
  passedRollRemainingM: number;
  availableRemnantCount: number;
  availableRemnantAreaM2: number;
  pendingRollCount: number;
  inventoryIsEmpty: boolean;
  pendingDraftCount: number;
  draftNeedsReviewCount: number;
  avgUtilizationPct: number | null;
  utilizationSampleCount: number;
  utilizationBasisLabel: string;
  recoveredRemnantAreaM2: number | null;
  hasPostedReports: boolean;
  postedReportCount: number;
  reconciliationStatus: 'BALANCED' | 'MISMATCH' | 'UNPOSTED';
  ledgerRevision: number;
  engineOk: boolean;
  engineCount: number;
  workersCount: number | null;
}

export interface OverviewWorkflowCounts {
  openOrders: number;
  pendingDrafts: number;
  deliverableSchemes: number;
  pendingInspectionRolls: number;
  costReportCount: number;
}

export interface OverviewTaskTodoItem {
  id: string;
  name: string;
  materialModel: string;
  dimension: string;
  priority: string;
  dueDate: string | null;
  orderedTotal: number;
  plannedTotal: number;
  completedTotal: number;
  openTotal: number;
  status: string;
}

export interface OverviewSchemeTodoItem {
  id: string;
  title: string;
  taskName: string;
  state: string;
  dimension: string;
  materialModel: string;
  widthMm: number;
  occupiedLengthMm: number;
  utilizationPct: number;
  createdAt: string;
}

export interface OverviewPendingRollTodoItem {
  rollId: string;
  rollModel: string;
  widthMm: number;
  totalLengthM: number;
  batchNo: string;
  defectCount: number;
}

export interface OverviewSummaryData {
  sourceMode: 'summary-api' | 'fallback-readonly';
  refreshedAt: string;
  kpis: OverviewKpiSnapshot;
  workflowCounts: OverviewWorkflowCounts;
  todos: {
    openTasks: OverviewTaskTodoItem[];
    pendingDrafts: WorkbenchDraftDto[];
    deliverableSchemes: OverviewSchemeTodoItem[];
    pendingRolls: OverviewPendingRollTodoItem[];
  };
  capabilities: {
    nesting2d: boolean;
    contour2d: boolean;
    slitting1d: boolean;
  };
  partialWarnings: string[];
}

const PRIORITY_RANK: Record<string, number> = {
  URGENT: 3,
  HIGH: 2,
  NORMAL: 1
};

function toNum(v: unknown, fallback = 0): number {
  const n = Number(v);
  return Number.isFinite(n) ? n : fallback;
}

function round1(v: number): number {
  return Math.round(v * 10) / 10;
}

function round2(v: number): number {
  return Math.round(v * 100) / 100;
}

export function normalizeReconciliationState(rawStatus?: string): 'BALANCED' | 'MISMATCH' | 'UNPOSTED' {
  const s = String(rawStatus || '').trim().toUpperCase();
  if (s === 'BALANCED') return 'BALANCED';
  if (s === 'MISMATCH') return 'MISMATCH';
  return 'UNPOSTED';
}

export function getReconciliationDisplay(status: 'BALANCED' | 'MISMATCH' | 'UNPOSTED'): {
  label: string;
  tone: 'ok' | 'err' | 'idle';
} {
  if (status === 'BALANCED') return { label: 'BALANCED 平衡', tone: 'ok' };
  if (status === 'MISMATCH') return { label: '发现差异', tone: 'err' };
  return { label: '待首次记账', tone: 'idle' };
}

export function sortOpenTasksByUrgency<
  T extends { priority?: string; dueDate?: string | null; openTotal?: number }
>(items: T[]): T[] {
  return [...items].sort((a, b) => {
    const pa = PRIORITY_RANK[String(a.priority || 'NORMAL').toUpperCase()] ?? 1;
    const pb = PRIORITY_RANK[String(b.priority || 'NORMAL').toUpperCase()] ?? 1;
    if (pb !== pa) return pb - pa;
    const da = a.dueDate || '9999-12-31';
    const db = b.dueDate || '9999-12-31';
    const cmp = da.localeCompare(db);
    if (cmp !== 0) return cmp;
    return toNum(b.openTotal) - toNum(a.openTotal);
  });
}

export function formatDraftCountdown(expiresAt?: string, nowMs = Date.now()): {
  label: string;
  tone: 'warn' | 'err' | 'idle';
} {
  if (!expiresAt) return { label: '永久有效', tone: 'idle' };
  const expMs = Date.parse(expiresAt);
  if (!Number.isFinite(expMs)) return { label: expiresAt, tone: 'idle' };
  const diffSec = Math.floor((expMs - nowMs) / 1000);
  if (diffSec <= 0) return { label: '已过期', tone: 'err' };
  const mins = Math.floor(diffSec / 60);
  if (mins < 15) return { label: `剩余 ${Math.max(1, mins)} 分钟`, tone: 'warn' };
  if (mins < 120) return { label: `剩余 ${mins} 分钟`, tone: 'idle' };
  const hrs = Math.floor(mins / 60);
  return { label: `剩余 ${hrs} 小时`, tone: 'idle' };
}

export function dimensionLabel(dim?: string): { text: string; cls: string; unit: string } {
  const key = String(dim || '').toUpperCase();
  if (key === 'SLITTING_1D') return { text: '一维分切', cls: 'kind', unit: '卷' };
  if (key === 'CONTOUR_2D') return { text: '二维异形', cls: 'run', unit: '片' };
  return { text: '二维矩形', cls: 'ok', unit: '件' };
}

export function priorityBadge(priority?: string): { text: string; cls: string } | null {
  const key = String(priority || '').toUpperCase();
  if (key === 'URGENT') return { text: '加急', cls: 'err' };
  if (key === 'HIGH') return { text: '高优', cls: 'warn' };
  return null;
}

export function schemeStateBadge(state?: string): { text: string; cls: string } {
  switch (String(state || '').toUpperCase()) {
    case 'AWAITING_ROLL':
      return { text: '虚拟卷可导出', cls: 'kind' };
    case 'READY_TO_CUT':
      return { text: '已锁料待切', cls: 'run' };
    case 'DISPATCHED_MES':
      return { text: '已下发 MES', cls: 'kind' };
    case 'COMPLETED':
      return { text: '已完工记账', cls: 'ok' };
    default:
      return { text: state || '待处理', cls: '' };
  }
}

function isEngineActiveCount(healthRaw: any, healthProp?: OverviewHealthInput): {
  engineOk: boolean;
  engineCount: number;
  nesting2d: boolean;
  contour2d: boolean;
  slitting1d: boolean;
} {
  const hasN2dFlag =
    healthRaw?.cutkernelGuillotineAvailable !== undefined ||
    healthRaw?.packingsolverAvailable !== undefined;
  const n2d = hasN2dFlag
    ? Boolean(healthRaw?.cutkernelGuillotineAvailable) || Boolean(healthRaw?.packingsolverAvailable)
    : true;
  const hasC2dFlag =
    healthRaw?.cutkernelIrregularAvailable !== undefined ||
    healthRaw?.packingsolverIrregularAvailable !== undefined;
  const c2d = hasC2dFlag
    ? Boolean(healthRaw?.cutkernelIrregularAvailable) || Boolean(healthRaw?.packingsolverIrregularAvailable)
    : false;
  const s1d = Boolean(healthRaw?.slittingAvailable ?? true);
  const derivedCount = [n2d, c2d, s1d].filter(Boolean).length;
  const engineCount = healthProp?.engineCount ?? (healthRaw ? derivedCount : 0);
  const engineOk =
    healthRaw?.status === 'UP' ||
    (healthRaw == null && Boolean(healthProp?.ok));
  return {
    engineOk,
    engineCount,
    nesting2d: n2d,
    contour2d: c2d,
    slitting1d: s1d
  };
}

export function buildOverviewFromRawSources(params: {
  demandPool?: any[];
  schemeEntries?: any[];
  draftPage?: { items?: WorkbenchDraftDto[]; pendingCount?: number } | null;
  rolls?: any[];
  remnants?: any[];
  health?: any;
  reconciliation?: any;
  costSummary?: any;
  healthProp?: OverviewHealthInput;
  partialWarnings?: string[];
}): OverviewSummaryData {
  const demandPool = Array.isArray(params.demandPool) ? params.demandPool : [];
  const schemeEntries = Array.isArray(params.schemeEntries) ? params.schemeEntries : [];
  const draftItems = Array.isArray(params.draftPage?.items) ? params.draftPage!.items : [];
  const rolls = Array.isArray(params.rolls) ? params.rolls : [];
  const remnants = Array.isArray(params.remnants) ? params.remnants : [];

  const openTasksRaw = demandPool.filter((t) => toNum(t?.openTotal) > 0);
  const openTasksSorted = sortOpenTasksByUrgency(openTasksRaw);
  const openPieceCount = openTasksRaw.reduce((sum, t) => sum + Math.max(0, toNum(t?.openTotal)), 0);
  const urgentOrderCount = openTasksRaw.filter((t) => {
    const p = String(t?.priority || '').toUpperCase();
    return p === 'URGENT' || p === 'HIGH';
  }).length;

  const passedRolls = rolls.filter((r) => String(r?.inspectionStatus || '').toUpperCase() === 'PASSED');
  const pendingRolls = rolls.filter((r) => String(r?.inspectionStatus || '').toUpperCase() === 'PENDING');
  const passedRollRemainingMm = passedRolls.reduce(
    (sum, r) => sum + Math.max(0, toNum(r?.currentRemainingLength ?? r?.remainingLength ?? r?.totalLength)),
    0
  );

  const availableRemnants = remnants.filter(
    (rem) => String(rem?.status || 'AVAILABLE').toUpperCase() === 'AVAILABLE'
  );
  const availableRemnantAreaM2 = availableRemnants.reduce(
    (sum, rem) => sum + (Math.max(0, toNum(rem?.width)) * Math.max(0, toNum(rem?.length))) / 1_000_000,
    0
  );

  const activeSchemes = schemeEntries
    .map((entry) => entry?.scheme || entry)
    .filter((s) => s && s.id && s.state !== 'CANCELLED' && s.state !== 'REVERSED');

  const deliverableSchemes = activeSchemes.filter(
    (s) => s.state === 'AWAITING_ROLL' || s.state === 'READY_TO_CUT' || s.state === 'DISPATCHED_MES'
  );

  const utilSamples = activeSchemes
    .map((s) => Number(s.utilizationPct))
    .filter((n) => Number.isFinite(n) && n > 0);

  const costTotals = params.costSummary?.summary;
  const postedReportCount = Math.max(0, toNum(costTotals?.totalReports));
  const hasPostedReports = postedReportCount > 0;
  const consumedAreaM2 = toNum(costTotals?.totalConsumedAreaM2);
  const netGoodAreaM2 = toNum(costTotals?.netGoodAreaM2);
  const realNetRatePct =
    hasPostedReports && consumedAreaM2 > 0 ? round1((netGoodAreaM2 / consumedAreaM2) * 100) : null;

  let avgUtilizationPct: number | null = null;
  let utilizationBasisLabel = '暂无已确认方案';
  if (utilSamples.length > 0) {
    avgUtilizationPct = round1(utilSamples.reduce((a, b) => a + b, 0) / utilSamples.length);
    utilizationBasisLabel = `近 ${utilSamples.length} 套方案预计`;
    if (realNetRatePct !== null) {
      utilizationBasisLabel += ` · 实绩净良品率 ${realNetRatePct}%`;
    }
  } else if (realNetRatePct !== null) {
    avgUtilizationPct = realNetRatePct;
    utilizationBasisLabel = `实绩净良品率（${postedReportCount} 笔报工）`;
  }

  const recoveredFromCost =
    hasPostedReports && costTotals?.recoveredRemnantAreaM2 != null
      ? round2(toNum(costTotals.recoveredRemnantAreaM2))
      : null;

  const pendingDraftCount = Math.max(
    toNum(params.draftPage?.pendingCount),
    draftItems.filter((d) => d.status === 'PENDING_CONFIRMATION').length
  );
  const draftNeedsReviewCount = draftItems.filter(
    (d) =>
      Boolean(d.stale) ||
      d.target?.materialType === 'STOCK_ROLL' ||
      d.target?.materialType === 'REMNANT' ||
      (Array.isArray(d.riskChecks) && d.riskChecks.some((rc) => !rc.passed))
  ).length;

  const engineInfo = isEngineActiveCount(params.health, params.healthProp);
  const reconStatus = normalizeReconciliationState(params.reconciliation?.status);
  const ledgerRevision = toNum(params.reconciliation?.revision ?? params.health?.revision, 0);

  return {
    sourceMode: 'fallback-readonly',
    refreshedAt: new Date().toISOString(),
    kpis: {
      openOrderCount: openTasksRaw.length,
      openPieceCount,
      urgentOrderCount,
      passedRollCount: passedRolls.length,
      passedRollRemainingM: round1(passedRollRemainingMm / 1000),
      availableRemnantCount: availableRemnants.length,
      availableRemnantAreaM2: round2(availableRemnantAreaM2),
      pendingRollCount: pendingRolls.length,
      inventoryIsEmpty: rolls.length === 0 && availableRemnants.length === 0,
      pendingDraftCount,
      draftNeedsReviewCount,
      avgUtilizationPct,
      utilizationSampleCount: utilSamples.length,
      utilizationBasisLabel,
      recoveredRemnantAreaM2: recoveredFromCost,
      hasPostedReports,
      postedReportCount,
      reconciliationStatus: reconStatus,
      ledgerRevision,
      engineOk: engineInfo.engineOk,
      engineCount: engineInfo.engineCount,
      workersCount: params.healthProp?.workers ?? null
    },
    workflowCounts: {
      openOrders: openTasksRaw.length,
      pendingDrafts: pendingDraftCount,
      deliverableSchemes: deliverableSchemes.length,
      pendingInspectionRolls: pendingRolls.length,
      costReportCount: postedReportCount
    },
    todos: {
      openTasks: openTasksSorted.slice(0, 10).map((t) => ({
        id: String(t.id),
        name: String(t.name || t.id),
        materialModel: String(t.materialModel || '通用物料'),
        dimension: String(t.dimension || 'RECT_2D'),
        priority: String(t.priority || 'NORMAL'),
        dueDate: t.dueDate ? String(t.dueDate) : null,
        orderedTotal: toNum(t.orderedTotal),
        plannedTotal: toNum(t.plannedTotal),
        completedTotal: toNum(t.completedTotal),
        openTotal: toNum(t.openTotal),
        status: String(t.status || 'OPEN')
      })),
      pendingDrafts: draftItems.slice(0, 10),
      deliverableSchemes: deliverableSchemes.slice(0, 8).map((s) => ({
        id: String(s.id),
        title: String(s.title || s.id),
        taskName: String(s.taskName || ''),
        state: String(s.state || ''),
        dimension: String(s.dimension || 'RECT_2D'),
        materialModel: String(s.materialModel || ''),
        widthMm: round1(toNum(s.widthMm)),
        occupiedLengthMm: round1(toNum(s.occupiedLengthMm)),
        utilizationPct: round1(toNum(s.utilizationPct)),
        createdAt: String(s.createdAt || '')
      })),
      pendingRolls: pendingRolls.slice(0, 6).map((r) => ({
        rollId: String(r.rollId),
        rollModel: String(r.rollModel || '未标型号'),
        widthMm: round1(toNum(r.width)),
        totalLengthM: round1(toNum(r.totalLength) / 1000),
        batchNo: String(r.batchNo || ''),
        defectCount: Array.isArray(r.defects) ? r.defects.length : 0
      }))
    },
    capabilities: {
      nesting2d: engineInfo.nesting2d,
      contour2d: engineInfo.contour2d,
      slitting1d: engineInfo.slitting1d
    },
    partialWarnings: params.partialWarnings || []
  };
}

export function normalizeOverviewSummaryResponse(
  raw: any,
  healthProp?: OverviewHealthInput
): OverviewSummaryData | null {
  if (!raw || typeof raw !== 'object' || !raw.kpis || typeof raw.kpis !== 'object') {
    return null;
  }
  const k = raw.kpis;
  const todos = raw.todos || raw.todo || {};
  const wf = raw.workflowCounts || {};
  const openTasksRaw = Array.isArray(todos.openTasks || todos.openTasksTop10)
    ? todos.openTasks || todos.openTasksTop10
    : [];
  const pendingDraftsRaw = Array.isArray(todos.pendingDrafts || todos.pendingDraftsTop10)
    ? todos.pendingDrafts || todos.pendingDraftsTop10
    : [];
  const deliverableSchemesRaw = Array.isArray(todos.deliverableSchemes || todos.activeSchemesTop10)
    ? todos.deliverableSchemes || todos.activeSchemesTop10
    : [];
  const pendingRollsRaw = Array.isArray(todos.pendingRolls || todos.pendingRollsTop10)
    ? todos.pendingRolls || todos.pendingRollsTop10
    : [];

  const avgUtil =
    k.avgUtilizationPct !== null && k.avgUtilizationPct !== undefined && Number.isFinite(Number(k.avgUtilizationPct))
      ? round1(Number(k.avgUtilizationPct))
      : null;
  const recoveredArea =
    k.recoveredRemnantAreaM2 !== null &&
    k.recoveredRemnantAreaM2 !== undefined &&
    Number.isFinite(Number(k.recoveredRemnantAreaM2))
      ? round2(Number(k.recoveredRemnantAreaM2))
      : null;

  const passedRollCount = toNum(k.passedRollCount);
  const availableRemnantCount = toNum(k.availableRemnantCount);
  const pendingRollCount = toNum(k.pendingRollCount);
  const postedReportCount = toNum(k.postedReportCount ?? wf.costReportCount);

  return {
    sourceMode: 'summary-api',
    refreshedAt: String(raw.refreshedAt || new Date().toISOString()),
    kpis: {
      openOrderCount: toNum(k.openOrderCount),
      openPieceCount: toNum(k.openPieceCount),
      urgentOrderCount: toNum(k.urgentOrderCount),
      passedRollCount,
      passedRollRemainingM: round1(toNum(k.passedRollRemainingM)),
      availableRemnantCount,
      availableRemnantAreaM2: round2(toNum(k.availableRemnantAreaM2)),
      pendingRollCount,
      inventoryIsEmpty:
        k.inventoryIsEmpty !== undefined
          ? Boolean(k.inventoryIsEmpty)
          : passedRollCount === 0 && availableRemnantCount === 0 && pendingRollCount === 0,
      pendingDraftCount: toNum(k.pendingDraftCount),
      draftNeedsReviewCount: toNum(k.draftNeedsReviewCount),
      avgUtilizationPct: avgUtil,
      utilizationSampleCount: toNum(k.utilizationSampleCount),
      utilizationBasisLabel: String(
        k.utilizationBasisLabel || (avgUtil !== null ? '方案综合利用率' : '暂无已确认方案')
      ),
      recoveredRemnantAreaM2: recoveredArea,
      hasPostedReports: k.hasPostedReports !== undefined ? Boolean(k.hasPostedReports) : postedReportCount > 0,
      postedReportCount,
      reconciliationStatus: normalizeReconciliationState(k.reconciliationStatus),
      ledgerRevision: toNum(k.ledgerRevision),
      engineOk:
        k.engineOk !== undefined && k.engineOk !== null
          ? Boolean(k.engineOk)
          : raw.health?.status !== undefined
          ? raw.health.status === 'UP'
          : Boolean(healthProp?.ok),
      engineCount: toNum(k.engineCount ?? healthProp?.engineCount),
      workersCount: k.workersCount !== undefined && k.workersCount !== null ? toNum(k.workersCount) : (healthProp?.workers ?? null)
    },
    workflowCounts: {
      openOrders: toNum(wf.openOrders ?? k.openOrderCount),
      pendingDrafts: toNum(wf.pendingDrafts ?? k.pendingDraftCount),
      deliverableSchemes: toNum(wf.deliverableSchemes ?? deliverableSchemesRaw.length),
      pendingInspectionRolls: toNum(wf.pendingInspectionRolls ?? pendingRollCount),
      costReportCount: postedReportCount
    },
    todos: {
      openTasks: sortOpenTasksByUrgency(openTasksRaw),
      pendingDrafts: pendingDraftsRaw,
      deliverableSchemes: deliverableSchemesRaw,
      pendingRolls: pendingRollsRaw
    },
    capabilities: {
      nesting2d: Boolean(raw.capabilities?.nesting2d ?? true),
      contour2d: Boolean(raw.capabilities?.contour2d ?? true),
      slitting1d: Boolean(raw.capabilities?.slitting1d ?? true)
    },
    partialWarnings: Array.isArray(raw.partialWarnings) ? raw.partialWarnings : []
  };
}

export async function loadOverviewDashboardData(options?: {
  signal?: AbortSignal;
  healthProp?: OverviewHealthInput;
}): Promise<OverviewSummaryData> {
  const signal = options?.signal;
  try {
    const summaryRaw = await requestJSON('/api/v2/overview/summary', undefined, {}, { signal });
    const normalized = normalizeOverviewSummaryResponse(summaryRaw, options?.healthProp);
    if (normalized) return normalized;
  } catch (err: any) {
    if (err?.name === 'AbortError') throw err;
    // 若 /api/v2/overview/summary 返回 404 或不可用，自动降级并行请求既有只读接口
  }

  const reqOpts = signal ? { signal } : {};
  const warnings: string[] = [];
  const settled = await Promise.allSettled([
    requestJSON('/api/v2/demand-pool?limit=50', undefined, {}, reqOpts),
    requestJSON('/api/v2/schemes?summary=true&limit=50', undefined, {}, reqOpts),
    fetchWorkbenchDrafts({ status: 'PENDING_CONFIRMATION', page: 0, size: 10 }, reqOpts),
    requestJSON('/api/v2/rolls', undefined, {}, reqOpts),
    requestJSON('/api/v2/remnants', undefined, {}, reqOpts),
    requestJSON('/api/v2/health', undefined, {}, reqOpts),
    requestJSON('/api/v2/inventory-ledger/reconciliation', undefined, {}, reqOpts),
    requestJSON('/api/v2/analytics/cost-summary', undefined, {}, reqOpts)
  ]);

  if (signal?.aborted) {
    throw new DOMException('Aborted', 'AbortError');
  }

  const pick = <T>(idx: number, label: string, fallback: T): T => {
    const res = settled[idx];
    if (res.status === 'fulfilled') return res.value as T;
    warnings.push(`${label}读取降级`);
    return fallback;
  };

  return buildOverviewFromRawSources({
    demandPool: pick<any[]>(0, '待排需求池', []),
    schemeEntries: pick<any[]>(1, '排程方案', []),
    draftPage: pick(2, 'AI 待审草案', null),
    rolls: pick<any[]>(3, '母卷库存', []),
    remnants: pick<any[]>(4, '料头库存', []),
    health: pick<any>(5, '引擎健康', null),
    reconciliation: pick<any>(6, '账实对账', null),
    costSummary: pick<any>(7, '成本汇总', null),
    healthProp: options?.healthProp,
    partialWarnings: warnings
  });
}
