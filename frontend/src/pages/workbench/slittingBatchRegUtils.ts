import type {
  SlittingBatchRegularizationMode,
  SlittingBatchRegularizationSummary,
  SlittingOrderLine,
  SlittingSequenceGroupSummary
} from '../../store/studioTypes';

export const DEFAULT_MIN_REPETITIONS_PER_PATTERN = 4;
export const DEFAULT_MAX_EXTRA_ROLLS = 0;

/** 一维批量规整（去奇数车 / 去零碎车）可选输入配置。 */
export interface SlittingBatchRegularizationInput {
  batchRegularizationMode?: SlittingBatchRegularizationMode | string | null;
  minRepetitionsPerPattern?: number | null;
  maxExtraRolls?: number | null;
}

/** 透传给 POST /api/v2/optimization-jobs SLITTING_1D problem 的可选批量规整字段。 */
export interface SlittingBatchRegularizationPayload {
  batchRegularizationMode?: 'ZERO_OVER_EVEN' | 'EVEN_HALFSPACE';
  minRepetitionsPerPattern?: number;
  maxExtraRolls?: number;
}

export interface EvenHalfspaceOverproductionEstimate {
  /** 满足全偶数且每宽幅 >= minRepetitionsPerPattern 所需的最小凑偶超产卷数。 */
  minOverproductionRolls: number;
  /** 存在奇数需求的宽幅工艺分组数量。 */
  oddWidthGroupCount: number;
  /** 需求量低于 minRepetitionsPerPattern 的极小宽幅工艺分组数量。 */
  smallDemandGroupCount: number;
}

export interface SlittingPatternBatchStats {
  oddPatternCount: number;
  smallPatternCount: number;
  minRepetitionsObserved: number;
}

export interface BatchRegularizationBadgeInfo {
  label: string;
  compactLabel: string;
  tone: 'ok' | 'info' | 'warn';
  title: string;
}

export interface SlittingFastPreviewBadge {
  label: string;
  compactLabel: string;
  tone: 'ok' | 'warn' | 'err';
  title: string;
}

export function formatSlittingEngineShortLabel(engine?: string | null): string {
  return engine === 'highs-1d' ? 'HiGHS' : 'OR-Tools';
}

export function describeSlittingFastPreviewStatus(
  missingRolls: number,
  overproducedRolls: number
): SlittingFastPreviewBadge {
  const missing = Math.max(0, Math.round(missingRolls || 0));
  const over = Math.max(0, Math.round(overproducedRolls || 0));
  if (missing > 0) {
    return {
      label: `未齐套 · 缺 ${missing} 卷`,
      compactLabel: `缺 ${missing} 卷`,
      tone: 'err',
      title: '快捷预览存在未满足规格需求，请检查母卷宽幅、切边或放宽超产上限'
    };
  }
  if (over > 0) {
    return {
      label: `可搭切 · 需超产 ${over} 卷`,
      compactLabel: `可搭切 · 超 ${over} 卷`,
      tone: 'warn',
      title: `快捷预览可完成全部需求，但产生 ${over} 卷超产；建议再运行精确解压缩车数与超产`
    };
  }
  return {
    label: '可搭切 · 零超产',
    compactLabel: '可搭切 · 零超产',
    tone: 'ok',
    title: '快捷预览零超产即可搭切齐套；建议再运行精确解获取最优生产方案'
  };
}

function toOptionalInt(raw: number | null | undefined): number | null {
  if (raw === null || raw === undefined) return null;
  const n = Number(raw);
  if (!Number.isFinite(n)) return null;
  return Math.floor(n);
}

/** 规范化批量规整模式字符串，未知值安全回落为 'OFF'。 */
export function normalizeSlittingBatchRegularizationMode(
  raw: unknown
): SlittingBatchRegularizationMode {
  const s = String(raw ?? '')
    .trim()
    .toUpperCase();
  if (s === 'ZERO_OVER_EVEN') return 'ZERO_OVER_EVEN';
  if (s === 'EVEN_HALFSPACE') return 'EVEN_HALFSPACE';
  return 'OFF';
}

/**
 * 校验一维批量规整配置（与后端 SlittingValidation.java 保持一致）：
 * - OFF 模式不校验且不发送字段；
 * - 开启模式下 minRepetitionsPerPattern 须为 2..50 的偶数，maxExtraRolls 须为 0..100 的整数。
 */
export function validateSlittingBatchRegularization(
  input: SlittingBatchRegularizationInput | null | undefined
): string | null {
  if (!input) return null;
  const mode = normalizeSlittingBatchRegularizationMode(input.batchRegularizationMode);
  if (mode === 'OFF') return null;

  const minReps = toOptionalInt(input.minRepetitionsPerPattern);
  if (minReps !== null) {
    if (minReps < 2 || minReps > 50 || minReps % 2 !== 0) {
      return '单组最小批量须为 2–50 之间的偶数（如 2、4、6）';
    }
  }
  const maxExtra = toOptionalInt(input.maxExtraRolls);
  if (maxExtra !== null && (maxExtra < 0 || maxExtra > 100)) {
    return '允许微涨车数须在 0–100 之间';
  }
  return null;
}

/**
 * 构造透传给 POST /api/v2/optimization-jobs SLITTING_1D problem 的可选批量规整字段。
 * 当模式为 OFF 或未启用时严格返回空对象 {}，保证历史请求体与幂等输入哈希零变化。
 */
export function buildSlittingBatchRegularizationFields(
  input: SlittingBatchRegularizationInput | null | undefined
): SlittingBatchRegularizationPayload {
  if (!input) return {};
  const mode = normalizeSlittingBatchRegularizationMode(input.batchRegularizationMode);
  if (mode === 'OFF') return {};

  const rawMinReps = toOptionalInt(input.minRepetitionsPerPattern);
  const clampedMinReps =
    rawMinReps !== null && rawMinReps >= 2 && rawMinReps <= 50
      ? rawMinReps % 2 === 0
        ? rawMinReps
        : Math.min(50, rawMinReps + 1)
      : DEFAULT_MIN_REPETITIONS_PER_PATTERN;

  const rawMaxExtra = toOptionalInt(input.maxExtraRolls);
  const clampedMaxExtra =
    rawMaxExtra !== null && rawMaxExtra >= 0 && rawMaxExtra <= 100
      ? rawMaxExtra
      : DEFAULT_MAX_EXTRA_ROLLS;

  return {
    batchRegularizationMode: mode,
    minRepetitionsPerPattern: clampedMinReps,
    maxExtraRolls: clampedMaxExtra
  };
}

/**
 * 估算启用 EVEN_HALFSPACE（全偶数极简）模式所需的最小凑偶超产卷数：
 * 按 (lengthMm, surfaceTreatment, widthMm) 聚合需求 d_i，
 * 累计 sum(max(L, d_i + (d_i % 2)) - d_i)。
 */
export function estimateEvenHalfspaceMinOverproduction(
  orders: ReadonlyArray<
    Pick<SlittingOrderLine, 'widthMm' | 'lengthMm' | 'quantity' | 'surfaceTreatment'>
  >,
  minRepetitionsPerPattern: number = DEFAULT_MIN_REPETITIONS_PER_PATTERN,
  fixedLengthMm: number = 2000
): EvenHalfspaceOverproductionEstimate {
  const L =
    Number.isFinite(minRepetitionsPerPattern) && minRepetitionsPerPattern >= 2
      ? Math.floor(minRepetitionsPerPattern) % 2 === 0
        ? Math.floor(minRepetitionsPerPattern)
        : Math.floor(minRepetitionsPerPattern) + 1
      : DEFAULT_MIN_REPETITIONS_PER_PATTERN;

  const demandByGroup = new Map<string, number>();
  for (const o of orders) {
    const qty = Math.floor(Number(o.quantity) || 0);
    const width = Math.floor(Number(o.widthMm) || 0);
    if (qty <= 0 || width <= 0) continue;
    const len = Math.floor(Number(o.lengthMm) > 0 ? Number(o.lengthMm) : fixedLengthMm);
    const surf = (o.surfaceTreatment || '不电晕/不涂布').trim() || '不电晕/不涂布';
    const key = `${len}|${surf}|${width}`;
    demandByGroup.set(key, (demandByGroup.get(key) || 0) + qty);
  }

  let minOverproductionRolls = 0;
  let oddWidthGroupCount = 0;
  let smallDemandGroupCount = 0;

  for (const d of demandByGroup.values()) {
    if (d % 2 !== 0) oddWidthGroupCount += 1;
    if (d < L) smallDemandGroupCount += 1;
    const target = Math.max(L, d + (d % 2));
    minOverproductionRolls += target - d;
  }

  return {
    minOverproductionRolls,
    oddWidthGroupCount,
    smallDemandGroupCount
  };
}

/** 从后端 SlittingResult 安全提取 batchRegularization 摘要（缺失或无效返回 null）。 */
export function extractSlittingBatchRegularization(
  slittingResult: any
): SlittingBatchRegularizationSummary | null {
  const raw = slittingResult?.batchRegularization;
  if (!raw || typeof raw !== 'object') return null;
  const requestedMode = String(raw.requestedMode ?? '').trim();
  const appliedMode = String(raw.appliedMode ?? '').trim();
  if (!requestedMode && !appliedMode) return null;

  const nonNegInt = (v: unknown): number => {
    const n = Number(v);
    return Number.isFinite(n) && n >= 0 ? Math.round(n) : 0;
  };
  const reason =
    typeof raw.fallbackReason === 'string' && raw.fallbackReason.trim()
      ? raw.fallbackReason.trim()
      : null;

  return {
    requestedMode: requestedMode || 'OFF',
    appliedMode: appliedMode || requestedMode || 'OFF',
    oddPatternCount: nonNegInt(raw.oddPatternCount),
    smallPatternCount: nonNegInt(raw.smallPatternCount),
    minRepetitionsObserved: nonNegInt(raw.minRepetitionsObserved),
    extraRollsUsed: nonNegInt(raw.extraRollsUsed),
    fallbackTriggered: Boolean(raw.fallbackTriggered),
    fallbackReason: reason
  };
}

/** 从排刀列表确定性统计奇数车组数、零碎车组数（< threshold）与最小单组车数。 */
export function computeSlittingPatternBatchStats(
  patterns: ReadonlyArray<{ repetitions: number }> | null | undefined,
  smallThreshold: number = DEFAULT_MIN_REPETITIONS_PER_PATTERN
): SlittingPatternBatchStats {
  if (!Array.isArray(patterns) || patterns.length === 0) {
    return { oddPatternCount: 0, smallPatternCount: 0, minRepetitionsObserved: 0 };
  }
  let oddPatternCount = 0;
  let smallPatternCount = 0;
  let minRepetitionsObserved = Infinity;
  for (const p of patterns) {
    const reps = Math.max(0, Math.floor(Number(p.repetitions) || 0));
    if (reps % 2 !== 0) oddPatternCount += 1;
    if (reps > 0 && reps < smallThreshold) smallPatternCount += 1;
    if (reps > 0 && reps < minRepetitionsObserved) minRepetitionsObserved = reps;
  }
  return {
    oddPatternCount,
    smallPatternCount,
    minRepetitionsObserved: Number.isFinite(minRepetitionsObserved) ? minRepetitionsObserved : 0
  };
}

export function batchRegularizationModeLabel(mode: string): string {
  switch (mode) {
    case 'ZERO_OVER_EVEN':
      return '零超产规整';
    case 'EVEN_HALFSPACE':
      return '全偶数极简';
    default:
      return '标准精确解';
  }
}

/** 将后端 batchRegularization 摘要映射为工业工作台结果徽标与提示文本。 */
export function describeBatchRegularizationBadge(
  summary: SlittingBatchRegularizationSummary
): BatchRegularizationBadgeInfo {
  if (summary.fallbackTriggered) {
    const reasonText = summary.fallbackReason || '当前条件未满足规整阈值，已安全回退标准精确解';
    return {
      label: '已自动回退标准解',
      compactLabel: '已回退标准解',
      tone: 'warn',
      title: `请求模式：${batchRegularizationModeLabel(summary.requestedMode)} · 回退原因：${reasonText}`
    };
  }

  const minReps = summary.minRepetitionsObserved;
  const extraHint =
    summary.extraRollsUsed > 0 ? ` · 多用 +${summary.extraRollsUsed} 车` : ' · 0 涨车（利用率无损）';

  if (summary.oddPatternCount === 0 && summary.smallPatternCount === 0) {
    return {
      label: '0 奇数 · 0 零碎',
      compactLabel: minReps > 0 ? `全偶≥${minReps}车` : '0奇·0碎',
      tone: 'ok',
      title: `${batchRegularizationModeLabel(summary.appliedMode)}生效：全部刀组均为偶数且最小 ${minReps} 车/组${extraHint}`
    };
  }

  if (summary.appliedMode === 'ZERO_OVER_EVEN') {
    const oddPart =
      summary.oddPatternCount > 0 ? `仅 ${summary.oddPatternCount} 组奇数` : '0 奇数';
    return {
      label: `零超产规整 · ${oddPart}`,
      compactLabel: `零超产·${summary.oddPatternCount}奇`,
      tone: 'info',
      title: `零超产 GF(2) 奇偶分解生效：奇数 ${summary.oddPatternCount} 组、零碎 ${summary.smallPatternCount} 组、最小 ${minReps} 车/组${extraHint}`
    };
  }

  return {
    label: `${batchRegularizationModeLabel(summary.appliedMode)} · ${summary.oddPatternCount} 奇`,
    compactLabel: `${summary.oddPatternCount}奇·${summary.smallPatternCount}碎`,
    tone: 'info',
    title: `模式 ${batchRegularizationModeLabel(summary.appliedMode)}：奇数 ${summary.oddPatternCount} 组、零碎 ${summary.smallPatternCount} 组、最小 ${minReps} 车/组${extraHint}`
  };
}

/** 格式化批量规整对利用率与总车数的精确经济影响说明。 */
export function formatBatchRegularizationUtilizationNote(
  summary: SlittingBatchRegularizationSummary | null | undefined,
  totalCars: number,
  avgUtilizationPct: number
): string | null {
  if (!summary || summary.fallbackTriggered) return null;
  if (summary.extraRollsUsed <= 0) {
    return '0 涨车 · 利用率无损';
  }
  const baseCars = totalCars - summary.extraRollsUsed;
  if (baseCars > 0 && avgUtilizationPct > 0) {
    const deltaPct = avgUtilizationPct * (totalCars / baseCars - 1);
    return `+${summary.extraRollsUsed}车（利用率约 -${deltaPct.toFixed(2)}%）`;
  }
  return `+${summary.extraRollsUsed}车`;
}

/** 从后端 SlittingResult 安全提取逐车序号组统计摘要（缺失或无效返回 null）。 */
export function extractSlittingSequenceGroupSummary(
  slittingResult: any
): SlittingSequenceGroupSummary | null {
  const raw = slittingResult?.sequenceGroupSummary;
  if (!raw || typeof raw !== 'object') return null;
  const nonNegInt = (v: unknown): number => {
    const n = Number(v);
    return Number.isFinite(n) && n >= 0 ? Math.round(n) : 0;
  };
  return {
    totalSequenceGroups: nonNegInt(raw.totalSequenceGroups),
    distinctOrderCount: nonNegInt(raw.distinctOrderCount),
    oddCarGroups: nonNegInt(raw.oddCarGroups),
    oneCarGroups: nonNegInt(raw.oneCarGroups),
    smallCarGroups: nonNegInt(raw.smallCarGroups)
  };
}

/** 解析方案的序号组统计摘要：优先使用后端精准统计，历史归档缺失时按刀组与履约安全降级计算。 */
export function resolveSlittingSequenceGroupSummary(scheme: {
  sequenceGroupSummary?: SlittingSequenceGroupSummary | null;
  patterns?: ReadonlyArray<{ repetitions: number; allocations?: ReadonlyArray<{ orderId: string; quantity: number }> }> | null;
  fulfillment?: ReadonlyArray<{ orderId: string; produced: number }> | null;
}): SlittingSequenceGroupSummary {
  if (scheme.sequenceGroupSummary) {
    return scheme.sequenceGroupSummary;
  }
  const patterns = Array.isArray(scheme.patterns) ? scheme.patterns : [];
  let oddCarGroups = 0;
  let oneCarGroups = 0;
  let smallCarGroups = 0;
  const allocOrderIds = new Set<string>();
  for (const p of patterns) {
    const reps = Math.max(0, Math.floor(Number(p.repetitions) || 0));
    if (reps % 2 !== 0) oddCarGroups += 1;
    if (reps === 1) oneCarGroups += 1;
    if (reps > 0 && reps < DEFAULT_MIN_REPETITIONS_PER_PATTERN) smallCarGroups += 1;
    if (Array.isArray(p.allocations)) {
      for (const a of p.allocations) {
        if ((Number(a.quantity) || 0) > 0 && a.orderId) allocOrderIds.add(String(a.orderId));
      }
    }
  }
  const fulfillment = Array.isArray(scheme.fulfillment) ? scheme.fulfillment : [];
  const fulfilledCount = fulfillment.filter((f) => (Number(f.produced) || 0) > 0).length;
  return {
    totalSequenceGroups: patterns.length,
    distinctOrderCount: fulfilledCount > 0 ? fulfilledCount : allocOrderIds.size,
    oddCarGroups,
    oneCarGroups,
    smallCarGroups
  };
}
