import { fmtN } from '../../lib/core/util.js';
import { showcaseRequest } from '../../lib/model/showcase.js';
import type { ThumbKind } from './showcaseCaseMeta';

export type BenchmarkSuiteKind = 'ab' | 'throughput';
export type BenchmarkDomain = '2d-orthogonal' | '2d-guillotine' | '2d-irregular' | '1d-slitting';

export interface KernelBenchmarkSuite {
  id: string;
  caseId: string;
  title: string;
  domain: BenchmarkDomain;
  domainBadge: string;
  kind: BenchmarkSuiteKind;
  thumb: ThumbKind;
  scaleLabel: string;
  primaryLabel: string;
  baselineLabel?: string;
  takeaway: string;
  referenceGoal: string;
  buildPrimaryRequest: () => any;
  buildBaselineRequest?: () => any;
}

export interface SuiteMetricSnapshot {
  engine: string;
  status: string;
  fulfillmentStatus: string;
  placedCount: number;
  requestedCount: number;
  utilizationPct: number | null;
  kernelElapsedMs: number | null;
  wallElapsedMs: number;
  // 1D slitting specific metrics
  totalCars?: number;
  patternCount?: number;
  estimatedKnifeChanges?: number | null;
  originalKnifeChanges?: number | null;
  knifeChangesSaved?: number | null;
  maxOpenStacks?: number | null;
  baselineMaxOpenStacks?: number | null;
  stripReorderedPatterns?: number | null;
}

export interface SuiteRunState {
  status: 'idle' | 'running' | 'done' | 'error';
  stageText?: string;
  errorText?: string;
  primary?: SuiteMetricSnapshot;
  baseline?: SuiteMetricSnapshot;
  primaryResult?: any;
  primaryRequest?: any;
}

function buildGuillotineBaselineFromOrtho(caseId: string): any {
  const req: any = showcaseRequest(caseId, 'FAST');
  return {
    ...req,
    clientRequestId: `bench-base-${caseId}-${Date.now()}`,
    problem: {
      ...req.problem,
      process: {
        ...req.problem.process,
        mode: 'GUILLOTINE',
        firstStageOrientation: 'horizontal'
      }
    }
  };
}

function buildSlittingLegacyBaseline(caseId: string): any {
  const req: any = showcaseRequest(caseId, 'FAST');
  const nextProblem: Record<string, any> = { ...req.problem };
  delete nextProblem.knifeSequenceMode;
  delete nextProblem.maxOpenStacks;
  return {
    ...req,
    clientRequestId: `bench-base-${caseId}-${Date.now()}`,
    problem: nextProblem
  };
}

export const KERNEL_BENCHMARK_SUITES: KernelBenchmarkSuite[] = [
  {
    id: 'pinwheel-ortho-vs-guillotine',
    caseId: 'PERF_PINWHEEL_ORTHO',
    title: '风车非通切 vs 直刀通切',
    domain: '2d-orthogonal',
    domainBadge: '2D 非通切 · 精确突破',
    kind: 'ab',
    thumb: 'orthogonal',
    scaleLabel: '1000×1000 mm · 5 件',
    primaryLabel: '非通切正交 (ORTHOGONAL)',
    baselineLabel: '直刀通切 (GUILLOTINE)',
    takeaway: '4 片翼板环抱中心方芯，直刀通切理论上限仅 4/5（76%）；自研非通切正交内核毫秒级排满 5/5（100%）。',
    referenceGoal: '目标：非通切 100.00% vs 通切 76.00%（净增 +24.00 pp）',
    buildPrimaryRequest: () => ({
      ...showcaseRequest('PERF_PINWHEEL_ORTHO', 'FAST'),
      clientRequestId: `bench-pri-pinwheel-${Date.now()}`
    }),
    buildBaselineRequest: () => buildGuillotineBaselineFromOrtho('PERF_PINWHEEL_ORTHO')
  },
  {
    id: 'ortho-mix200-speed',
    caseId: 'PERF_ORTHO_MIX200',
    title: '非通切 · 200 件毫秒高密混排',
    domain: '2d-orthogonal',
    domainBadge: '2D 非通切 · 毫秒吞吐',
    kind: 'ab',
    thumb: 'perf-speed',
    scaleLabel: '3000×1500 mm · 200 件',
    primaryLabel: '非通切正交 (ORTHOGONAL)',
    baselineLabel: '直刀通切 (GUILLOTINE)',
    takeaway: '6 规则 × 9 排序 MaxRects + LNS 极速精修，几十毫秒即达 97.8%+ 高密整板利用率。',
    referenceGoal: '目标：内核几十毫秒即达 97%+ 高密排样',
    buildPrimaryRequest: () => ({
      ...showcaseRequest('PERF_ORTHO_MIX200', 'FAST'),
      clientRequestId: `bench-pri-mix200-${Date.now()}`
    }),
    buildBaselineRequest: () => buildGuillotineBaselineFromOrtho('PERF_ORTHO_MIX200')
  },
  {
    id: 'guillotine-scale-2000',
    caseId: 'PERF_GUILLOTINE_2000',
    title: '直刀通切 · 2000 件超大卷避疵',
    domain: '2d-guillotine',
    domainBadge: '2D 直刀 · 两千件压测',
    kind: 'throughput',
    thumb: 'perf-speed',
    scaleLabel: '2000×60000 mm · 2,000 件 · 2 疵点',
    primaryLabel: '自研直刀 (cutkernel-guillotine)',
    takeaway: 'C++20 多线程并行树搜索直面 2,000 件大批量需求与双织疵禁入区，3 秒限时冲至 99%+ 得率。',
    referenceGoal: '目标：双疵点零干涉，利用率 ≥ 98%',
    buildPrimaryRequest: () => ({
      ...showcaseRequest('PERF_GUILLOTINE_2000', 'FAST'),
      clientRequestId: `bench-pri-guil2000-${Date.now()}`
    })
  },
  {
    id: 'irregular-free36-cde',
    caseId: 'PERF_IRREGULAR_FREE36',
    title: '异形 CDE+Sparrow · 36 角度自由旋转',
    domain: '2d-irregular',
    domainBadge: '2D 异形 · 免 NFP 爆炸',
    kind: 'throughput',
    thumb: 'contour',
    scaleLabel: '800×420 mm · 14 件 × 36 角',
    primaryLabel: '自研异形 (CDE + Sparrow)',
    takeaway: '每件开放 36 个 10° 旋转角（504 离散姿态），jagua-rs 内接圆碰撞代理 + Sparrow 连续精修绕过 NFP 组合爆炸。',
    referenceGoal: '目标：14/14 全量齐套，3 秒预算内精确完排',
    buildPrimaryRequest: () => ({
      ...showcaseRequest('PERF_IRREGULAR_FREE36', 'FAST'),
      clientRequestId: `bench-pri-free36-${Date.now()}`
    })
  },
  {
    id: 'irregular-dense-200',
    caseId: 'PERF_IRREGULAR_200',
    title: '异形 CDE+Sparrow · 200 件满额密排',
    domain: '2d-irregular',
    domainBadge: '2D 异形 · 满额高密',
    kind: 'throughput',
    thumb: 'contour',
    scaleLabel: '3000×4000 mm · 200 件 · 1 疵点',
    primaryLabel: '自研异形 (cutkernel-irregular)',
    takeaway: '100 件 L 形凹多边形 + 100 件三角形满额压测，避让疵点并实现凹角深度嵌合。',
    referenceGoal: '目标：单次 200 件异形上限，利用率 ≥ 94%',
    buildPrimaryRequest: () => ({
      ...showcaseRequest('PERF_IRREGULAR_200', 'FAST'),
      clientRequestId: `bench-pri-irreg200-${Date.now()}`
    })
  },
  {
    id: 'slitting-viterbi-mosp',
    caseId: 'PERF_SLIT_JOINT_MOSP',
    title: '一维分切 · Viterbi 条序 + MOSP 联合压降',
    domain: '1d-slitting',
    domainBadge: '1D 分切 · 换刀与聚合',
    kind: 'ab',
    thumb: 'slitting',
    scaleLabel: '4600 mm 母卷 · 50 单 3,111 卷',
    primaryLabel: 'Viterbi 条序 + MOSP 联合',
    baselineLabel: '传统升序 (LEGACY)',
    takeaway: '在不降低母卷得率与齐套前提下，通过刀内物理条序重排对齐共享刀位，并同步压低峰值开放栈。',
    referenceGoal: '目标：显著压降换刀次数与峰值开放栈（MOSP）',
    buildPrimaryRequest: () => ({
      ...showcaseRequest('PERF_SLIT_JOINT_MOSP', 'FAST'),
      clientRequestId: `bench-pri-slit-${Date.now()}`
    }),
    buildBaselineRequest: () => buildSlittingLegacyBaseline('PERF_SLIT_JOINT_MOSP')
  }
];

export function extractSuiteSnapshot(req: any, res: any, wallElapsedMs: number): SuiteMetricSnapshot {
  const layout = res?.layout;
  const slit = res?.slitting;
  const metrics = res?.metrics || [];
  const primaryMetric =
    metrics.find((m: any) => m.name === 'processingAreaUtilization') ||
    metrics.find((m: any) => m.name === 'usableAreaUtilization') ||
    metrics.find((m: any) => m.name === 'motherAreaUtilization') ||
    metrics[0];
  const utilizationPct =
    primaryMetric && Number.isFinite(Number(primaryMetric.value))
      ? Number(primaryMetric.value)
      : null;

  if (slit) {
    const requestedCount = (req?.problem?.orders || []).reduce(
      (sum: number, o: any) => sum + (Number(o.quantity) || 0),
      0
    );
    const totalCars = (slit.patterns || []).reduce(
      (sum: number, p: any) => sum + (Number(p.repetitions) || 0),
      0
    );
    const ks = slit.knifeSequenceSummary;
    return {
      engine: slit.engine || 'ortools-1d',
      status: slit.status || 'FEASIBLE',
      fulfillmentStatus: res?.fulfillmentStatus || 'INCOMPLETE',
      placedCount: totalCars,
      requestedCount,
      utilizationPct,
      kernelElapsedMs: null,
      wallElapsedMs: Math.max(1, Math.round(wallElapsedMs)),
      totalCars,
      patternCount: (slit.patterns || []).length,
      estimatedKnifeChanges:
        typeof ks?.estimatedKnifeChanges === 'number'
          ? ks.estimatedKnifeChanges
          : typeof slit.estimatedKnifeChanges === 'number'
          ? slit.estimatedKnifeChanges
          : null,
      originalKnifeChanges:
        typeof ks?.originalKnifeChanges === 'number' ? ks.originalKnifeChanges : null,
      knifeChangesSaved:
        typeof ks?.knifeChangesSaved === 'number'
          ? ks.knifeChangesSaved
          : typeof slit.knifeChangesSaved === 'number'
          ? slit.knifeChangesSaved
          : null,
      maxOpenStacks: typeof ks?.maxOpenStacks === 'number' ? ks.maxOpenStacks : null,
      baselineMaxOpenStacks:
        typeof ks?.baselineMaxOpenStacks === 'number' ? ks.baselineMaxOpenStacks : null,
      stripReorderedPatterns:
        typeof ks?.stripReorderedPatterns === 'number' ? ks.stripReorderedPatterns : null
    };
  }

  const requestedCount = (req?.problem?.parts || []).reduce(
    (sum: number, pt: any) => sum + (Number(pt.quantity) || 0),
    0
  );
  const placedCount = layout?.placements?.length ?? 0;
  const kernelElapsedMs =
    typeof layout?.elapsedMs === 'number' && Number.isFinite(layout.elapsedMs)
      ? Math.max(0, Math.round(layout.elapsedMs))
      : null;

  return {
    engine: layout?.engine || 'auto',
    status: layout?.status || 'UNKNOWN',
    fulfillmentStatus: res?.fulfillmentStatus || 'INCOMPLETE',
    placedCount,
    requestedCount,
    utilizationPct,
    kernelElapsedMs,
    wallElapsedMs: Math.max(1, Math.round(wallElapsedMs))
  };
}

export function computeAbHeadline(
  suite: KernelBenchmarkSuite,
  primary: SuiteMetricSnapshot,
  baseline?: SuiteMetricSnapshot
): string {
  if (suite.domain === '1d-slitting') {
    const parts: string[] = [];
    const baseKnife =
      baseline?.estimatedKnifeChanges ?? primary.originalKnifeChanges ?? null;
    const jointKnife = primary.estimatedKnifeChanges ?? null;
    if (baseKnife != null && jointKnife != null && baseKnife > 0) {
      const diff = baseKnife - jointKnife;
      const pct = (diff / baseKnife) * 100;
      parts.push(
        diff >= 0
          ? `换刀降 ${diff} 次 (${fmtN(pct, 1)}%)`
          : `换刀 ${jointKnife} 次`
      );
    }
    if (
      primary.baselineMaxOpenStacks != null &&
      primary.maxOpenStacks != null &&
      primary.baselineMaxOpenStacks > 0
    ) {
      const stackDiff = primary.baselineMaxOpenStacks - primary.maxOpenStacks;
      if (stackDiff > 0) {
        parts.push(`峰值开放栈降 ${stackDiff} 栈`);
      } else {
        parts.push(`峰值开放栈 ${primary.maxOpenStacks} 栈`);
      }
    }
    if (primary.stripReorderedPatterns != null && primary.stripReorderedPatterns > 0) {
      parts.push(`重排 ${primary.stripReorderedPatterns} 组条序`);
    }
    return parts.length > 0 ? parts.join(' · ') : '已完成联合优化对标';
  }

  if (baseline && primary.utilizationPct != null && baseline.utilizationPct != null) {
    const utilDelta = primary.utilizationPct - baseline.utilizationPct;
    const speedRatio =
      primary.kernelElapsedMs != null &&
      baseline.kernelElapsedMs != null &&
      primary.kernelElapsedMs > 0 &&
      baseline.kernelElapsedMs > primary.kernelElapsedMs * 1.5
        ? baseline.kernelElapsedMs / primary.kernelElapsedMs
        : null;
    if (utilDelta >= 0.5) {
      return `利用率净提升 +${fmtN(utilDelta, 2)} pp${
        speedRatio != null ? ` · 提速 ${fmtN(speedRatio, 1)}×` : ''
      }`;
    }
    if (speedRatio != null) {
      return `内核提速 ${fmtN(speedRatio, 1)}×（${primary.kernelElapsedMs} ms vs ${
        baseline.kernelElapsedMs
      } ms）· 得率 ${fmtN(primary.utilizationPct, 2)}%`;
    }
    return `得率 ${fmtN(primary.utilizationPct, 2)}% vs 基线 ${fmtN(baseline.utilizationPct, 2)}%`;
  }

  return primary.utilizationPct != null
    ? `实测得率 ${fmtN(primary.utilizationPct, 2)}%`
    : `排入 ${primary.placedCount} 件`;
}

export interface BenchmarkDashboardSummary {
  completedCount: number;
  totalCount: number;
  pinwheelText: string;
  mix200Text: string;
  slittingText: string;
}

export function summarizeBenchmarkDashboard(
  runs: Record<string, SuiteRunState>
): BenchmarkDashboardSummary {
  const totalCount = KERNEL_BENCHMARK_SUITES.length;
  const completedCount = KERNEL_BENCHMARK_SUITES.filter(
    (s) => runs[s.id]?.status === 'done'
  ).length;

  const pw = runs['pinwheel-ortho-vs-guillotine'];
  let pinwheelText = '待实测';
  if (pw?.status === 'done' && pw.primary) {
    const u1 = pw.primary.utilizationPct;
    const u0 = pw.baseline?.utilizationPct;
    const delta = u1 != null && u0 != null ? `+${fmtN(u1 - u0, 2)} pp` : `${fmtN(u1 ?? 0, 2)}%`;
    const ms = pw.primary.kernelElapsedMs != null ? ` · ${pw.primary.kernelElapsedMs} ms` : '';
    pinwheelText = `${delta}${ms}`;
  }

  const m200 = runs['ortho-mix200-speed'];
  let mix200Text = '待实测';
  if (m200?.status === 'done' && m200.primary) {
    const ms = m200.primary.kernelElapsedMs ?? m200.primary.wallElapsedMs;
    const u = m200.primary.utilizationPct;
    mix200Text = `${ms} ms${u != null ? ` · ${fmtN(u, 2)}%` : ''}`;
  }

  const sl = runs['slitting-viterbi-mosp'];
  let slittingText = '待实测';
  if (sl?.status === 'done' && sl.primary) {
    const baseK = sl.baseline?.estimatedKnifeChanges ?? sl.primary.originalKnifeChanges;
    const optK = sl.primary.estimatedKnifeChanges;
    const kSaved = baseK != null && optK != null ? baseK - optK : null;
    const sSaved =
      sl.primary.baselineMaxOpenStacks != null && sl.primary.maxOpenStacks != null
        ? sl.primary.baselineMaxOpenStacks - sl.primary.maxOpenStacks
        : null;
    const chunks: string[] = [];
    if (kSaved != null) chunks.push(`省 ${Math.max(0, kSaved)} 次换刀`);
    if (sSaved != null) chunks.push(`降 ${Math.max(0, sSaved)} 栈`);
    slittingText = chunks.length > 0 ? chunks.join(' · ') : `${sl.primary.totalCars ?? 0} 车齐套`;
  }

  return { completedCount, totalCount, pinwheelText, mix200Text, slittingText };
}
