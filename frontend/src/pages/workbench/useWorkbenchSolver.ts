import { useEffect, useRef, useState } from 'react';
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

  const handleRunSolve2D = () =>
    executeSolve2D(opts, activeSessionsRef, solveEpochRef, {
      setRunningSolve,
      setLastConfirmSummary
    });

  const handleRunSolve1D = () =>
    executeSolve1D(opts, activeSessionsRef, solveEpochRef, {
      setRunningSolve,
      setLastConfirmSummary
    });

  const handleStopSolve = () => {
    solveEpochRef.current += 1;
    activeSessionsRef.current.forEach((s) => s.cancel());
    activeSessionsRef.current = [];
    setRunningSolve(false);
    toast('已停止');
  };

  const handleConfirmSelectedScheme2D = () =>
    executeConfirmScheme2D(opts, confirmingScheme, {
      setConfirmingScheme,
      setLastConfirmSummary
    });

  const handleConfirmSelectedScheme1D = () =>
    executeConfirmScheme1D(opts, confirmingScheme, {
      setConfirmingScheme,
      setLastConfirmSummary
    });

  return {
    runningSolve,
    solveElapsedMs,
    confirmingScheme,
    lastConfirmSummary,
    setLastConfirmSummary,
    handleRunSolve2D,
    getProbeRequest: () => buildSlittingProbeRequest(opts),
    handleRunSolve1D,
    handleStopSolve,
    handleConfirmSelectedScheme2D,
    handleConfirmSelectedScheme1D
  };
}
