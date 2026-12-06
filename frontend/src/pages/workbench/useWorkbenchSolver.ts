import { useCallback, useEffect, useRef, useState } from 'react';
import { getStudioStoreState } from '../../store/selectors';
import { OptimizationSession } from '../../lib/domain/job-client.js';
import { toast } from '../../lib/core/util.js';
import type { LastConfirmSummary } from './workbenchTypes';
import {
  buildSlittingOptimizationRequest,
  extractSlittingKnifeMetrics,
  hasContourOrHolesShape,
  shouldPersistConfirm2DShape,
  type BuildSlittingOptimizationRequestParams,
  type UseWorkbenchSolverOptions
} from './solverRequestBuilders';
import {
  DEFAULT_MAX_EXTRA_ROLLS,
  buildSlittingBatchRegularizationFields,
  computeSlittingPatternBatchStats,
  describeBatchRegularizationBadge,
  estimateEvenHalfspaceMinOverproduction,
  extractSlittingBatchRegularization,
  extractSlittingSequenceGroupSummary,
  formatBatchRegularizationUtilizationNote,
  resolveSlittingSequenceGroupSummary,
  validateSlittingBatchRegularization
} from './slittingBatchRegUtils';
import { executeSolve2D } from './workbenchSolve2D';
import { buildSlittingProbeRequest, executeSolve1D } from './workbenchSolve1D';
import { executeConfirmScheme1D, executeConfirmScheme2D } from './workbenchSchemeConfirm';

export type { BuildSlittingOptimizationRequestParams, UseWorkbenchSolverOptions };
export {
  DEFAULT_MAX_EXTRA_ROLLS,
  buildSlittingOptimizationRequest,
  buildSlittingBatchRegularizationFields,
  computeSlittingPatternBatchStats,
  describeBatchRegularizationBadge,
  estimateEvenHalfspaceMinOverproduction,
  extractSlittingBatchRegularization,
  extractSlittingSequenceGroupSummary,
  formatBatchRegularizationUtilizationNote,
  resolveSlittingSequenceGroupSummary,
  validateSlittingBatchRegularization,
  hasContourOrHolesShape,
  shouldPersistConfirm2DShape,
  extractSlittingKnifeMetrics
};

export function useWorkbenchSolver(opts: UseWorkbenchSolverOptions) {
  const [runningSolve, setRunningSolve] = useState(false);
  const [solveElapsedMs, setSolveElapsedMs] = useState(0);
  const [confirmingScheme, setConfirmingScheme] = useState(false);
  const [lastConfirmSummary, setLastConfirmSummary] = useState<LastConfirmSummary | null>(null);
  const activeSessionsRef = useRef<OptimizationSession[]>([]);
  const solveEpochRef = useRef<number>(0);
  const solveStartedAtRef = useRef<number>(0);
  const latestOptsRef = useRef(opts);
  latestOptsRef.current = opts;
  const confirmingSchemeRef = useRef(confirmingScheme);
  confirmingSchemeRef.current = confirmingScheme;

  const resolveLatestOpts = (): UseWorkbenchSolverOptions => {
    const cur = latestOptsRef.current;
    const st = getStudioStoreState();
    return {
      ...cur,
      slitProfile: cur.slitProfile ?? st.slitProfile,
      slitWidthStepMm: cur.slitWidthStepMm ?? st.slitWidthStepMm,
      slitSoftMinWidthMm: cur.slitSoftMinWidthMm !== undefined ? cur.slitSoftMinWidthMm : st.slitSoftMinWidthMm,
      slitMaxTailRolls: cur.slitMaxTailRolls ?? st.slitMaxTailRolls,
      slitOverCap: cur.slitOverCap ?? st.slitOverCap,
      slitMaxKnives: cur.slitMaxKnives ?? st.slitMaxKnives,
      slitMinBladeSpacingMm: cur.slitMinBladeSpacingMm ?? st.slitMinBladeSpacingMm,
      slitKerfMm: cur.slitKerfMm ?? st.slitKerfMm,
      slitForbiddenNarrowEdgeMinMm: cur.slitForbiddenNarrowEdgeMinMm ?? st.slitForbiddenNarrowEdgeMinMm,
      slitForbiddenNarrowEdgeMaxMm: cur.slitForbiddenNarrowEdgeMaxMm ?? st.slitForbiddenNarrowEdgeMaxMm,
      slitBatchRegularizationMode: cur.slitBatchRegularizationMode ?? st.slitBatchRegularizationMode,
      slitMinRepetitionsPerPattern: cur.slitMinRepetitionsPerPattern ?? st.slitMinRepetitionsPerPattern,
      slitMaxExtraRolls: cur.slitMaxExtraRolls ?? st.slitMaxExtraRolls
    };
  };
  const prevScopeRef = useRef<{
    activeDimension?: '2D' | '1D';
    loadedTaskId: string | null;
    slitLoadedTaskId: string | null;
  }>({
    activeDimension: opts.activeDimension,
    loadedTaskId: opts.loadedTaskId,
    slitLoadedTaskId: opts.slitLoadedTaskId
  });

  useEffect(() => {
    if (!runningSolve) return;
    solveStartedAtRef.current = performance.now();
    setSolveElapsedMs(0);
    const timer = window.setInterval(() => {
      setSolveElapsedMs(Math.max(0, Math.round(performance.now() - solveStartedAtRef.current)));
    }, 250);
    return () => window.clearInterval(timer);
  }, [runningSolve]);

  useEffect(() => {
    const prev = prevScopeRef.current;
    const changed =
      prev.activeDimension !== opts.activeDimension ||
      prev.loadedTaskId !== opts.loadedTaskId ||
      prev.slitLoadedTaskId !== opts.slitLoadedTaskId;
    if (changed) {
      prevScopeRef.current = {
        activeDimension: opts.activeDimension,
        loadedTaskId: opts.loadedTaskId,
        slitLoadedTaskId: opts.slitLoadedTaskId
      };
      solveEpochRef.current += 1;
      activeSessionsRef.current.forEach((s) => s.cancel());
      activeSessionsRef.current = [];
      setRunningSolve(false);
    }
  }, [opts.activeDimension, opts.loadedTaskId, opts.slitLoadedTaskId]);

  useEffect(() => {
    return () => {
      solveEpochRef.current += 1;
      activeSessionsRef.current.forEach((s) => s.cancel());
      activeSessionsRef.current = [];
    };
  }, []);

  const handleRunSolve2D = useCallback(
    () =>
      executeSolve2D(resolveLatestOpts(), activeSessionsRef, solveEpochRef, {
        setRunningSolve,
        setLastConfirmSummary
      }),
    []
  );

  const handleRunSolve1D = useCallback(
    () =>
      executeSolve1D(resolveLatestOpts(), activeSessionsRef, solveEpochRef, {
        setRunningSolve,
        setLastConfirmSummary
      }),
    []
  );

  const handleStopSolve = useCallback(() => {
    solveEpochRef.current += 1;
    activeSessionsRef.current.forEach((s) => s.cancel());
    activeSessionsRef.current = [];
    setRunningSolve(false);
    toast('已停止');
  }, []);

  const handleConfirmSelectedScheme2D = useCallback(
    () =>
      executeConfirmScheme2D(resolveLatestOpts(), confirmingSchemeRef.current, {
        setConfirmingScheme,
        setLastConfirmSummary
      }),
    []
  );

  const handleConfirmSelectedScheme1D = useCallback(
    () =>
      executeConfirmScheme1D(resolveLatestOpts(), confirmingSchemeRef.current, {
        setConfirmingScheme,
        setLastConfirmSummary
      }),
    []
  );

  const getProbeRequest = useCallback(() => buildSlittingProbeRequest(resolveLatestOpts()), []);

  return {
    runningSolve,
    solveElapsedMs,
    confirmingScheme,
    lastConfirmSummary,
    setLastConfirmSummary,
    handleRunSolve2D,
    getProbeRequest,
    handleRunSolve1D,
    handleStopSolve,
    handleConfirmSelectedScheme2D,
    handleConfirmSelectedScheme1D
  };
}
