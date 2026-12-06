import type { MutableRefObject } from 'react';
import type { SlittingSchemeRun } from '../../store/studioTypes';
import {
  SlittingProfile,
  extractSlittingSolverOptions,
  validateSlittingPhysicalConstraints
} from '../../store/studioSettings';
import {
  buildSlittingOptimizationRequest,
  extractSlittingKnifeMetrics,
  extractSlittingKnifeSequenceSummary,
  type UseWorkbenchSolverOptions
} from './solverRequestBuilders';
import {
  DEFAULT_MAX_EXTRA_ROLLS,
  DEFAULT_MIN_REPETITIONS_PER_PATTERN,
  extractSlittingBatchRegularization,
  extractSlittingSequenceGroupSummary,
  validateSlittingBatchRegularization
} from './slittingBatchRegUtils';
import { OptimizationSession } from '../../lib/domain/job-client.js';
import { toast } from '../../lib/core/util.js';
import type { LastConfirmSummary } from './workbenchTypes';

function prepareSlittingInputs(opts: UseWorkbenchSolverOptions) {
  const {
    slitOrders,
    slitMaterialMode,
    slitWidthMode,
    slitMotherWidthMm,
    slitLeftTrimMm,
    slitRightTrimMm,
    slitMinWidthMm,
    slitMaxWidthMm,
    slitWidthStepMm,
    slitOverCap,
    slitMaxKnives = 0,
    slitMinBladeSpacingMm = 0,
    slitKerfMm = 0,
    slitForbiddenNarrowEdgeMinMm = 0,
    slitForbiddenNarrowEdgeMaxMm = 0,
    slitBatchRegularizationMode = 'OFF',
    slitMinRepetitionsPerPattern = DEFAULT_MIN_REPETITIONS_PER_PATTERN,
    slitMaxExtraRolls = DEFAULT_MAX_EXTRA_ROLLS,
    scenario1D,
    currentRoll1D,
    batchGuardWarning
  } = opts;

  if (batchGuardWarning?.blocking) {
    throw new Error(`${batchGuardWarning.title}：${batchGuardWarning.detail}`);
  }
  let usingOriginalOrders = false;
  let validOrders = slitOrders.filter((o) => o.quantity > 0 && o.widthMm > 0);
  if (!validOrders.length) {
    const retrial = slitOrders
      .filter((o) => (o.orderedQty || 0) > 0 && o.widthMm > 0)
      .map((o) => ({ ...o, quantity: o.orderedQty || 1 }));
    if (retrial.length > 0) {
      validOrders = retrial;
      usingOriginalOrders = true;
    } else {
      throw new Error('请先载入或添加分条规格');
    }
  }
  const effMotherW = Math.floor(
    slitMaterialMode === 'STOCK_ROLL' && currentRoll1D
      ? currentRoll1D.width
      : slitMotherWidthMm
  );
  const effLeftTrim = Math.max(0, Math.floor(Number(slitLeftTrimMm) || 0));
  const effRightTrim = Math.max(0, Math.floor(Number(slitRightTrimMm) || 0));
  const maxUsable = effMotherW - effLeftTrim - effRightTrim;
  if (!Number.isFinite(effMotherW) || effMotherW <= 0 || maxUsable <= 0) {
    throw new Error('扣边后可用幅宽须 > 0 mm');
  }

  const rawMaxW = Math.floor(Number(slitMaxWidthMm) || maxUsable);
  const effMaxW = Math.min(maxUsable, rawMaxW);
  const effMinW =
    slitWidthMode === 'FIXED'
      ? effMaxW
      : Math.floor(Number(slitMinWidthMm) || effMaxW);
  const effStep = Math.max(1, Math.floor(Number(slitWidthStepMm) || 10));
  const effOverCap =
    scenario1D === 'MAX_UTIL'
      ? Math.max(Math.max(0, Math.floor(Number(slitOverCap) || 0)), 30)
      : Math.max(0, Math.floor(Number(slitOverCap) || 0));

  if (effMinW <= 0 || effMaxW < effMinW || effMaxW > maxUsable) {
    throw new Error(`组合宽 [${effMinW}, ${effMaxW}] 超出可切幅宽 ${maxUsable} mm`);
  }
  if (Math.floor((effMaxW - effMinW) / effStep) > 1000) {
    throw new Error('候选宽档位超过 1000，请调大步长');
  }
  const maxOrderW = Math.max(...validOrders.map((o) => Math.floor(o.widthMm)));
  if (maxOrderW > effMaxW) {
    throw new Error(`最大规格 ${maxOrderW} mm 超出上限 ${effMaxW} mm`);
  }
  const minOrderW = Math.min(...validOrders.map((o) => Math.floor(o.widthMm)));
  const physicalConstraints = {
    maxKnives: slitMaxKnives,
    minBladeSpacingMm: slitMinBladeSpacingMm,
    kerfMm: slitKerfMm,
    forbiddenNarrowEdgeMinMm: slitForbiddenNarrowEdgeMinMm,
    forbiddenNarrowEdgeMaxMm: slitForbiddenNarrowEdgeMaxMm
  };
  const physicalErr = validateSlittingPhysicalConstraints(physicalConstraints, minOrderW);
  if (physicalErr) {
    throw new Error(physicalErr);
  }
  const batchRegularization = {
    batchRegularizationMode: slitBatchRegularizationMode,
    minRepetitionsPerPattern: slitMinRepetitionsPerPattern,
    maxExtraRolls: slitMaxExtraRolls
  };
  const batchRegErr = validateSlittingBatchRegularization(batchRegularization);
  if (batchRegErr) {
    throw new Error(batchRegErr);
  }

  return { effMotherW, effLeftTrim, effRightTrim, effMinW, effMaxW, effStep, effOverCap,
    validOrders, usingOriginalOrders, physicalConstraints, batchRegularization };
}

function buildRunRequest(opts: UseWorkbenchSolverOptions, input: ReturnType<typeof prepareSlittingInputs>,
  profile: SlittingProfile, timeLimitSeconds: number, includeTail: boolean) {
  return buildSlittingOptimizationRequest({
    profile,
    motherWidthMm: input.effMotherW,
    leftTrimMm: input.effLeftTrim,
    rightTrimMm: input.effRightTrim,
    minWidthMm: input.effMinW,
    maxWidthMm: input.effMaxW,
    widthStepMm: input.effStep,
    totalOverCap: input.effOverCap,
    ...(includeTail
      ? { softMinWidthMm: opts.slitSoftMinWidthMm, maxTailRolls: opts.slitMaxTailRolls } : {}),
    timeLimitSeconds,
    fixedLengthMm: opts.slitFixedLengthMm,
    orders: input.validOrders,
    advOpts: extractSlittingSolverOptions(opts.settings),
    physicalConstraints: input.physicalConstraints,
    batchRegularization: input.batchRegularization
  });
}

export function buildSlittingProbeRequest(opts: UseWorkbenchSolverOptions) {
  const input = prepareSlittingInputs(opts);
  const { problem } = buildRunRequest(opts, input, opts.slitProfile ?? 'FAST', opts.settings.slitTimeLimitSeconds, false);
  return { problem, engineKey: problem.engine ?? 'ortools-1d' };
}

export async function executeSolve1D(
  opts: UseWorkbenchSolverOptions,
  activeSessionsRef: MutableRefObject<OptimizationSession[]>,
  solveEpochRef: MutableRefObject<number>,
  callbacks: {
    setRunningSolve: (running: boolean) => void;
    setLastConfirmSummary: (summary: LastConfirmSummary | null) => void;
  }
) {
  const { slitProfile = 'FAST', settings, setSlitSchemes } = opts;
  const { setRunningSolve, setLastConfirmSummary } = callbacks;
  let input: ReturnType<typeof prepareSlittingInputs>;
  try {
    input = prepareSlittingInputs(opts);
  } catch (error) {
    toast(error instanceof Error ? error.message : '分切参数无效', true);
    return;
  }
  const { validOrders, effMotherW, effLeftTrim, effRightTrim } = input;
  const floor = opts.slitSoftMinWidthMm;
  if (floor != null &&
      (!Number.isInteger(floor) || floor <= 0 || floor > input.effMinW || (input.effMinW - floor) % input.effStep !== 0)) {
    toast('收尾下限须为正整数、不能超过主力下界，且两者之差须为步长的整数倍', true);
    return;
  }
  if (input.usingOriginalOrders) toast('已排齐，按原单试算');
  const epoch = ++solveEpochRef.current;
  const isStale = () => solveEpochRef.current !== epoch;
  activeSessionsRef.current.forEach((s) => s.cancel());
  activeSessionsRef.current = [];
  setRunningSolve(true);
  setLastConfirmSummary(null);
  const advOpts = extractSlittingSolverOptions(settings);
  const runProfiles: SlittingProfile[] = settings.slitRunBothProfiles
    ? ['FAST', 'QUALITY']
    : [slitProfile];

  try {
    const profileLabel = (profile: SlittingProfile) =>
      profile === 'FAST' ? '快捷解' : '精确解';

    const makePending = (profile: SlittingProfile): SlittingSchemeRun => ({
      id: `SLIT-${profile}`,
      strategyId: profile,
      strategyName: profileLabel(profile),
      engine: advOpts.engine || 'ortools-1d',
      state: 'RUNNING',
      motherWidthMm: effMotherW,
      leftTrimMm: effLeftTrim,
      rightTrimMm: effRightTrim,
      totalCars: 0,
      missingRolls: 0,
      overproducedRolls: 0,
      avgUtilizationPct: 0,
      patterns: [],
      fulfillment: []
    });
    setSlitSchemes(runProfiles.map(makePending));

    const liveRuns = new Map<SlittingProfile, SlittingSchemeRun>(
      runProfiles.map((prof) => [prof, makePending(prof)])
    );
    const sortSchemes = (list: SlittingSchemeRun[]) =>
      [...list].sort((a, b) => {
        const rank = (s: SlittingSchemeRun) =>
          s.state === 'SUCCEEDED' ? 0 : s.state === 'RUNNING' ? 1 : 2;
        const rDiff = rank(a) - rank(b);
        if (rDiff !== 0) return rDiff;
        if (a.state === 'SUCCEEDED' && b.state === 'SUCCEEDED') {
          const missDiff = (a.missingRolls ?? 0) - (b.missingRolls ?? 0);
          if (missDiff !== 0) return missDiff;
          const overDiff = (a.overproducedRolls ?? 0) - (b.overproducedRolls ?? 0);
          if (overDiff !== 0) return overDiff;
          if (a.totalCars !== b.totalCars) return a.totalCars - b.totalCars;
          return (a.patterns?.length ?? 0) - (b.patterns?.length ?? 0);
        }
        return 0;
      });

    const runProfile = async (profile: SlittingProfile): Promise<SlittingSchemeRun> => {
      if (isStale()) {
        return { ...makePending(profile), state: 'FAILED', errorMessage: '已取消' };
      }
      const session = new OptimizationSession();
      activeSessionsRef.current.push(session);
      const t0 = performance.now();
      const effTimeLimit = Math.min(
        180,
        Math.max(
          1,
          Math.round(
            profile === 'QUALITY'
              ? Math.max(settings.slitTimeLimitSeconds, validOrders.length >= 40 ? 180 : 60)
              : settings.slitTimeLimitSeconds
          )
        )
      );
      const req = buildRunRequest(opts, input, profile, effTimeLimit, true);
      try {
        const { result } = await (session as any).solve(req, {
          onProgress: (j: any) => {
            if (isStale()) return;
            const liveElapsed =
              typeof j?.elapsedMs === 'number' && Number.isFinite(j.elapsedMs)
                ? Math.round(j.elapsedMs)
                : Math.round(performance.now() - t0);
            const prevRun = liveRuns.get(profile) || makePending(profile);
            if (prevRun.state === 'RUNNING') {
              liveRuns.set(profile, {
                ...prevRun,
                elapsedMs: liveElapsed
              });
              const currentOrdered = sortSchemes(
                runProfiles.map((p) => liveRuns.get(p) || makePending(p))
              );
              setSlitSchemes(currentOrdered);
            }
          }
        });
        if (isStale()) {
          return { ...makePending(profile), state: 'FAILED', errorMessage: '已取消' };
        }
        const s = result.slitting;
        const knifeMetrics = extractSlittingKnifeMetrics(s);
        const knifeSequenceSummary = extractSlittingKnifeSequenceSummary(s);
        const batchRegSummary = extractSlittingBatchRegularization(s);
        const sequenceGroupSummary = extractSlittingSequenceGroupSummary(s);
        const utilMetric =
          result.metrics?.find((m: any) => m.name === 'motherAreaUtilization')?.value || 0;
        const totalCars = s.patterns.reduce((n: number, p: any) => n + p.repetitions, 0);
        const missingRolls = s.fulfillment.reduce((n: number, f: any) => n + f.missing, 0);
        const overproducedRolls = s.fulfillment.reduce(
          (n: number, f: any) => n + f.overproduced,
          0
        );
        return {
          id: `SLIT-${profile}`,
          strategyId: profile,
          strategyName: profileLabel(profile),
          engine: typeof s.engine === 'string' ? s.engine : advOpts.engine || 'ortools-1d',
          state: 'SUCCEEDED',
          motherWidthMm: effMotherW,
          leftTrimMm: effLeftTrim,
          rightTrimMm: effRightTrim,
          totalCars,
          missingRolls,
          overproducedRolls,
          avgUtilizationPct: Number(utilMetric.toFixed(2)),
          estimatedKnifeChanges: knifeMetrics.estimatedKnifeChanges,
          knifeChangesSaved: knifeMetrics.knifeChangesSaved,
          knifeSequenceSummary,
          batchRegularization: batchRegSummary,
          sequenceGroupSummary,
          elapsedMs: Math.round(performance.now() - t0),
          patterns: s.patterns.map((p: any) => ({
            id: p.id,
            lengthMm: p.lengthMm,
            repetitions: p.repetitions,
            stations: p.stations,
            usedWidthMm: p.patternWidthMm,
            spareWidthMm: Math.max(
              0,
              effMotherW - effLeftTrim - effRightTrim - p.patternWidthMm
            ),
            ...(Array.isArray(p.stripOrderMm) && p.stripOrderMm.length > 0
              ? { stripOrderMm: p.stripOrderMm.map((v: any) => Math.round(Number(v) || 0)) }
              : {}),
            ...(p.surfaceTreatment ? { surfaceTreatment: p.surfaceTreatment } : {}),
            ...(Array.isArray(p.allocations) && p.allocations.length > 0
              ? {
                  allocations: p.allocations.map((a: any) => ({
                    orderId: String(a.orderId),
                    quantity: Number(a.quantity ?? a.count) || 0
                  }))
                }
              : {})
          })),
          fulfillment: s.fulfillment.map((f: any) => {
            const ord = validOrders.find((o) => o.id === String(f.orderId));
            return {
              orderId: String(f.orderId),
              name: ord?.name || f.orderId,
              widthMm: ord?.widthMm || 0,
              requested: f.requested,
              produced: f.produced,
              missing: f.missing,
              overproduced: f.overproduced
            };
          }),
          rawResult: result
        };
      } catch (e: any) {
        return {
          ...makePending(profile),
          state: 'FAILED',
          errorMessage: e.message || '求解失败'
        };
      }
    };

    const results = await Promise.all(
      runProfiles.map((prof) =>
        runProfile(prof).then((done) => {
          if (isStale()) return done;
          liveRuns.set(prof, done);
          const currentOrdered = sortSchemes(
            runProfiles.map((p) => liveRuns.get(p) || makePending(p))
          );
          setSlitSchemes(currentOrdered);
          return done;
        })
      )
    );
    if (isStale()) return;
    const orderedResults = sortSchemes(results);
    setSlitSchemes(orderedResults);
    const bestSolved = orderedResults.find((r) => r.state === 'SUCCEEDED');
    if (!bestSolved) {
      toast(orderedResults[0]?.errorMessage || '分切求解未返回有效方案', true);
    }
  } catch (e: any) {
    if (!isStale()) {
      toast('求解失败：' + e.message, true);
    }
  } finally {
    if (!isStale()) {
      setRunningSolve(false);
    }
  }
}
