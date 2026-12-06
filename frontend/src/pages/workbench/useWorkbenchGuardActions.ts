import { useCallback, useMemo, useRef, useState } from 'react';
import type {
  CanvasMode2D,
  DemandFamilySummary,
  DemandItem,
  SavedScheme2D,
  SlittingSchemeRun
} from '../../store/studioTypes';
import { toast } from '../../lib/core/util.js';
import { computeSuggestedFeedWindow } from './workbenchUtils';
import { buildMultiMaterialWorkbenchRequest } from './multiMaterialWorkbenchUtils';
import type { PendingConfirmAction } from './WorkbenchSwitchConfirmModal';

export interface UseWorkbenchGuardActionsParams {
  is2D: boolean;
  schemes2D: SavedScheme2D[];
  activeScheme2D: SavedScheme2D | null;
  slitSchemes: SlittingSchemeRun[];
  canvasMode: CanvasMode2D;
  currentRoll2D: any | null;
  activeDemands2D: DemandItem[];
  effectiveWindowStartY: number;
  trimStartMm: number;
  pieceGapMm: number;
  defectMarginMm: number;
  loadedTaskId: string | null;
  materialModel2D: string;
  activePoolFamily: DemandFamilySummary | null;
  multiPreferRemnants: boolean;
  multiMaxRemnants: number;
  multiCandidateRollIds: string[];
  clearSchemes2D: () => void;
  setLastConfirmSummary: (v: any) => void;
  setCanvasSpec: (spec: Record<string, any>) => void;
  setSlitSchemes: (schemes: SlittingSchemeRun[]) => void;
  setSlitSpec: (spec: Record<string, any>) => void;
  loadDemandFamilyIntoWorkbench: (fam: DemandFamilySummary) => void;
  loadClusterInto2D: (clusterId: string, append: boolean) => void;
  loadClusterInto1D: (clusterId: string, append: boolean) => void;
  triggerMultiMaterialDraftBatch: (payload: any) => void;
}

export function useWorkbenchGuardActions(params: UseWorkbenchGuardActionsParams) {
  const {
    is2D,
    schemes2D,
    activeScheme2D,
    slitSchemes,
    canvasMode,
    currentRoll2D,
    activeDemands2D,
    effectiveWindowStartY,
    trimStartMm,
    pieceGapMm,
    defectMarginMm,
    loadedTaskId,
    materialModel2D,
    activePoolFamily,
    multiPreferRemnants,
    multiMaxRemnants,
    multiCandidateRollIds,
    clearSchemes2D,
    setLastConfirmSummary,
    setCanvasSpec,
    setSlitSchemes,
    setSlitSpec,
    loadDemandFamilyIntoWorkbench,
    loadClusterInto2D,
    loadClusterInto1D,
    triggerMultiMaterialDraftBatch
  } = params;

  const [pendingConfirm, setPendingConfirm] = useState<PendingConfirmAction | null>(null);

  const latestParamsRef = useRef(params);
  latestParamsRef.current = params;

  const hasUnsavedPreviewWork = useMemo(() => {
    if (is2D) {
      return schemes2D.some((s) => !s.confirmedSchemeId) || Boolean(activeScheme2D?.layoutDirty);
    }
    return slitSchemes.some(
      (s) => s.state === 'SUCCEEDED' && !s.confirmedSchemeId
    );
  }, [is2D, schemes2D, activeScheme2D?.layoutDirty, slitSchemes]);
  const hasUnsavedRef = useRef(hasUnsavedPreviewWork);
  hasUnsavedRef.current = hasUnsavedPreviewWork;

  const guardDestructiveSwitch = useCallback((title: string, description: string, action: () => void) => {
    if (!hasUnsavedRef.current) {
      action();
      return;
    }
    setPendingConfirm({ title, description, action });
  }, []);

  const handleRequestChangeMaterial2D = useCallback((spec: Record<string, any>, label: string) => {
    guardDestructiveSwitch(
      `确认${label}？`,
      '当前工作台存在未选定落库的候选方案或手调排布修改。切换母卷/料头来源后将清空当前未确认预览方案，是否继续？',
      () => {
        const cur = latestParamsRef.current;
        cur.clearSchemes2D();
        cur.setLastConfirmSummary(null);
        cur.setCanvasSpec(spec);
      }
    );
  }, [guardDestructiveSwitch]);

  const handleRequestChangeMaterial1D = useCallback((spec: Record<string, any>, label: string) => {
    guardDestructiveSwitch(
      `确认${label}？`,
      '当前存在未落库的一维分切候选方案。切换母卷来源后将清空当前候选方案，是否继续？',
      () => {
        const cur = latestParamsRef.current;
        cur.setSlitSchemes([]);
        cur.setLastConfirmSummary(null);
        cur.setSlitSpec(spec);
      }
    );
  }, [guardDestructiveSwitch]);

  const handleSuggestFeedWindow = useCallback(() => {
    const cur = latestParamsRef.current;
    if (cur.canvasMode !== 'STOCK_ROLL' || !cur.currentRoll2D) return;
    const suggestion = computeSuggestedFeedWindow({
      roll: cur.currentRoll2D,
      demands: cur.activeDemands2D,
      windowStartY: cur.effectiveWindowStartY,
      trimStartMm: cur.trimStartMm,
      defaultDefectMarginMm: cur.defectMarginMm
    });
    cur.setCanvasSpec({
      canvasLengthMm: suggestion.suggestedLengthMm,
      windowStartY2D: suggestion.suggestedStartY
    });
    toast(suggestion.reason);
  }, []);

  const handleGuardedLoadFamily = useCallback((fam: DemandFamilySummary) => {
    guardDestructiveSwitch(
      `确认载入需求族「${fam.name}」？`,
      '当前工作台存在未落库的候选方案或手排修改。切换需求族将替换当前需求列表并清空未确认预览，是否继续？',
      () => {
        const cur = latestParamsRef.current;
        cur.setLastConfirmSummary(null);
        cur.loadDemandFamilyIntoWorkbench(fam);
      }
    );
  }, [guardDestructiveSwitch]);

  const handleGuardedLoadCluster2D = useCallback((clusterId: string, append: boolean) => {
    if (append) {
      latestParamsRef.current.loadClusterInto2D(clusterId, true);
      return;
    }
    guardDestructiveSwitch(
      '确认重载需求模板？',
      '当前工作台存在未落库的候选方案或手排修改。重新载入模板将清空当前候选预览并替换需求清单，是否继续？',
      () => {
        const cur = latestParamsRef.current;
        cur.setLastConfirmSummary(null);
        cur.loadClusterInto2D(clusterId, false);
      }
    );
  }, [guardDestructiveSwitch]);

  const handleGuardedLoadCluster1D = useCallback((clusterId: string, append: boolean) => {
    if (append) {
      latestParamsRef.current.loadClusterInto1D(clusterId, true);
      return;
    }
    guardDestructiveSwitch(
      '确认重载一维分切模板？',
      '当前存在未落库的一维分切候选方案。重新载入模板将清空当前候选方案，是否继续？',
      () => {
        const cur = latestParamsRef.current;
        cur.setLastConfirmSummary(null);
        cur.loadClusterInto1D(clusterId, false);
      }
    );
  }, [guardDestructiveSwitch]);

  const handleGenerateMultiMaterialDrafts = useCallback(() => {
    const cur = latestParamsRef.current;
    const reqRes = buildMultiMaterialWorkbenchRequest({
      demands: cur.activeDemands2D,
      taskId: cur.loadedTaskId,
      materialModel: cur.materialModel2D,
      requiredBatchNo: cur.activePoolFamily?.requiredBatchNo || null,
      requiredColor: cur.activePoolFamily?.requiredColor || null,
      preferRemnants: cur.multiPreferRemnants,
      maxRemnants: cur.multiMaxRemnants,
      candidateRollIds: cur.multiCandidateRollIds,
      pieceGapMm: cur.pieceGapMm,
      trimStartMm: cur.trimStartMm
    });
    if ('error' in reqRes) {
      toast(reqRes.error, true);
      return;
    }
    cur.triggerMultiMaterialDraftBatch({
      ...reqRes.payload,
      continueAcrossRolls: true,
      ttlSeconds: 1800
    });
  }, []);

  return {
    pendingConfirm,
    setPendingConfirm,
    handleRequestChangeMaterial2D,
    handleRequestChangeMaterial1D,
    handleSuggestFeedWindow,
    handleGuardedLoadFamily,
    handleGuardedLoadCluster2D,
    handleGuardedLoadCluster1D,
    handleGenerateMultiMaterialDrafts
  };
}
