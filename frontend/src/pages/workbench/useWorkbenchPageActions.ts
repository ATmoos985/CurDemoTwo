import { RefObject, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { toast } from '../../lib/core/util.js';
import type { DefaultDirectionMode } from '../../store/studioSettings';
import type { SavedScheme2D, SlittingOrderLine, SlittingSchemeRun } from '../../store/studioTypes';
import type { WorkbenchFlowStep } from './WorkbenchTopBar';
import { resolveWorkbenchHighlight, type StripHighlightTarget1D } from './workbenchHighlightUtils';
import type { DemandRowView } from './workbenchTypes';

export function flashLocateTarget(el: HTMLElement | null, focusableSelector?: string) {
  if (!el) return;
  el.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  el.removeAttribute('data-locate');
  void el.offsetWidth;
  el.setAttribute('data-locate', '1');
  window.setTimeout(() => el.removeAttribute('data-locate'), 1260);
  const focusEl = focusableSelector
    ? (el.querySelector(focusableSelector) as HTMLElement | null) || el
    : el;
  if (typeof focusEl.focus === 'function') {
    try {
      focusEl.focus({ preventScroll: true });
    } catch {
      // 忽略不可聚焦节点
    }
  }
}

export function stripTransientDraftQueryFromHash() {
  if (typeof window === 'undefined') return;
  const hash = window.location.hash || '';
  const qIdx = hash.indexOf('?');
  if (qIdx < 0) return;
  const pathPart = hash.slice(0, qIdx);
  const sp = new URLSearchParams(hash.slice(qIdx + 1));
  if (!sp.has('openDrafts') && !sp.has('drafts')) return;
  sp.delete('openDrafts');
  sp.delete('drafts');
  const nextQuery = sp.toString();
  window.history.replaceState(null, '', nextQuery ? `${pathPart}?${nextQuery}` : pathPart);
}

export interface UseWorkbenchPageActionsOptions {
  is2D: boolean;
  activeDimension: '2D' | '1D';
  forceDimension?: '2D' | '1D';
  initialOpenDrafts?: boolean;
  initialRollId?: string | null;
  initialDim?: '2D' | '1D' | null;
  activeTaskId: string | null;
  activeScheme2D: SavedScheme2D | null;
  activeScheme1D: SlittingSchemeRun | null;
  slitOrders: SlittingOrderLine[];
  demandRowsView: DemandRowView[];
  passedRolls: any[];
  runningSolve: boolean;
  hasLastConfirmSummary: boolean;
  overviewModalOpen: boolean;
  draftInboxOpen: boolean;
  hasPendingConfirm: boolean;
  openDraftInboxDrawer: () => void;
  setActiveDimension: (dim: '2D' | '1D') => void;
  setCanvasSpec: (patch: Record<string, any>) => void;
  setSlitSpec: (patch: Record<string, any>) => void;
  applyDirectionMode2D: (mode: DefaultDirectionMode) => void;
  setDemandSourceTab: (tab: 'POOL' | 'TEMPLATE') => void;
  leftPaneRef: RefObject<HTMLElement | null>;
  rightPaneRef: RefObject<HTMLElement | null>;
  stripRef: RefObject<HTMLDivElement | null>;
  materialControlRef: RefObject<HTMLDivElement | null>;
}

export function useWorkbenchPageActions(opts: UseWorkbenchPageActionsOptions) {
  const {
    is2D,
    activeDimension,
    forceDimension,
    initialOpenDrafts,
    initialRollId,
    initialDim,
    activeTaskId,
    activeScheme2D,
    activeScheme1D,
    slitOrders,
    demandRowsView,
    passedRolls,
    runningSolve,
    hasLastConfirmSummary,
    overviewModalOpen,
    draftInboxOpen,
    hasPendingConfirm,
    openDraftInboxDrawer,
    setActiveDimension,
    setCanvasSpec,
    setSlitSpec,
    applyDirectionMode2D,
    setDemandSourceTab,
    leftPaneRef,
    rightPaneRef,
    stripRef,
    materialControlRef
  } = opts;

  const [hoveredDemandKey, setHoveredDemandKey] = useState<string | null>(null);
  const [pinnedDemandKey, setPinnedDemandKey] = useState<string | null>(null);
  const [hoveredStrip1D, setHoveredStrip1D] = useState<StripHighlightTarget1D | null>(null);
  const [pinnedStrip1D, setPinnedStrip1D] = useState<StripHighlightTarget1D | null>(null);
  const [filterMatchedOnly1D, setFilterMatchedOnly1D] = useState<boolean>(false);
  const [filterLinkedOrdersOnly, setFilterLinkedOrdersOnly] = useState<boolean>(false);

  const [leftCollapsed, setLeftCollapsed] = useState<boolean>(false);
  const [rightCollapsed, setRightCollapsed] = useState<boolean>(
    () => typeof window !== 'undefined' && window.innerWidth < 960
  );
  const preFocusPanesRef = useRef<{ left: boolean; right: boolean }>({ left: false, right: false });
  const isCanvasFocused = leftCollapsed && rightCollapsed;

  const handleToggleFocusCanvas = () => {
    if (isCanvasFocused) {
      const prev = preFocusPanesRef.current;
      const restoreBoth = prev.left && prev.right;
      setLeftCollapsed(restoreBoth ? false : prev.left);
      setRightCollapsed(restoreBoth ? false : prev.right);
      return;
    }
    preFocusPanesRef.current = { left: leftCollapsed, right: rightCollapsed };
    setLeftCollapsed(true);
    setRightCollapsed(true);
  };

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (!e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
      const target = e.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable)
      ) {
        return;
      }
      if (e.code === 'BracketLeft') {
        e.preventDefault();
        setLeftCollapsed((v) => !v);
      } else if (e.code === 'BracketRight') {
        e.preventDefault();
        setRightCollapsed((v) => !v);
      } else if (e.code === 'Backslash') {
        e.preventDefault();
        handleToggleFocusCanvas();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [leftCollapsed, rightCollapsed]);

  const appliedDimKeyRef = useRef<string>('');
  useEffect(() => {
    const targetDim = forceDimension || initialDim || null;
    if (!targetDim) return;
    const key = `${forceDimension || ''}|${initialDim || ''}`;
    if (appliedDimKeyRef.current === key) return;
    appliedDimKeyRef.current = key;
    setActiveDimension(targetDim);
  }, [forceDimension, initialDim]);

  // 透传深链：自动打开待审草案抽屉（一次性消费防死循环）
  const openedDraftsOnceRef = useRef<boolean>(false);
  useEffect(() => {
    if (!initialOpenDrafts) {
      openedDraftsOnceRef.current = false;
      return;
    }
    if (openedDraftsOnceRef.current) return;
    openedDraftsOnceRef.current = true;
    openDraftInboxDrawer();
    stripTransientDraftQueryFromHash();
  }, [initialOpenDrafts, openDraftInboxDrawer]);

  // 透传深链：按 initialRollId 自动选中指定真实库存母卷
  const appliedInitialRollRef = useRef<string>('');
  useEffect(() => {
    const cleanRollId = String(initialRollId || '').trim();
    if (!cleanRollId) {
      appliedInitialRollRef.current = '';
      return;
    }
    const targetDim = forceDimension || initialDim || activeDimension;
    const matched = passedRolls.find((r) => r.rollId === cleanRollId) || null;
    const applyKey = `${targetDim}|${cleanRollId}|${matched ? 'matched' : 'id'}`;
    if (
      appliedInitialRollRef.current === applyKey ||
      appliedInitialRollRef.current === `${targetDim}|${cleanRollId}|matched`
    ) {
      return;
    }
    appliedInitialRollRef.current = applyKey;
    if (targetDim === '1D') {
      setSlitSpec({
        slitMaterialMode: 'STOCK_ROLL',
        slitRollId: cleanRollId,
        slitAvoidDefects: true,
        ...(matched ? { slitMotherWidthMm: matched.width, slitMaterialModel: matched.rollModel } : {})
      });
    } else {
      setCanvasSpec({
        canvasMode: 'STOCK_ROLL',
        selectedRollId: cleanRollId,
        windowStartY2D: null,
        ...(matched ? { canvasWidthMm: matched.width, materialModel2D: matched.rollModel } : {})
      });
    }
  }, [initialRollId, forceDimension, initialDim, passedRolls]);

  const hasCandidateResult = is2D
    ? Boolean(activeScheme2D)
    : Boolean(activeScheme1D && activeScheme1D.state === 'SUCCEEDED');
  const hasConfirmedScheme = Boolean(
    (is2D ? activeScheme2D?.confirmedSchemeId : activeScheme1D?.confirmedSchemeId) ||
      (!hasCandidateResult && hasLastConfirmSummary)
  );
  const currentStage: WorkbenchFlowStep = hasConfirmedScheme
    ? 4
    : runningSolve || hasCandidateResult
    ? 3
    : activeTaskId
    ? 2
    : 1;
  const stageHintText =
    currentStage === 1
      ? '先在左侧核对需求或切换真实订单，再点右侧「开始排版」'
      : currentStage === 2
      ? '核对顶部母卷门幅与工艺参数，点击右侧「开始排版」'
      : currentStage === 3
      ? runningSolve
        ? '正在自动排料计算中，请稍候…'
        : is2D && activeScheme2D?.layoutDirty
        ? '已手调排布，请点击右下角「校验并重建刀路」'
        : '比选满意方案后，点击右下角「选定当前方案并落库」'
      : '方案已落库，点击右下角前往结果页导出或打印工单';

  const handleSelectWorkflowStep = (step: WorkbenchFlowStep) => {
    if (step === 1) {
      if (leftCollapsed) setLeftCollapsed(false);
      window.setTimeout(() => {
        const target =
          (leftPaneRef.current?.querySelector('.wb-source-box') as HTMLElement | null) ||
          leftPaneRef.current;
        flashLocateTarget(target, 'select, button');
      }, 60);
      return;
    }
    if (step === 2) {
      if (leftCollapsed) setLeftCollapsed(false);
      window.setTimeout(() => flashLocateTarget(materialControlRef.current, 'input, select, button'), 60);
      return;
    }
    if (step === 3) {
      if (!hasCandidateResult) {
        if (rightCollapsed) setRightCollapsed(false);
        window.setTimeout(() => {
          const btn =
            (rightPaneRef.current?.querySelector(
              '[data-wb-primary-cta="1"], button.studio-solve-btn'
            ) as HTMLElement | null) || rightPaneRef.current;
          flashLocateTarget(btn);
        }, 60);
      } else {
        flashLocateTarget(stripRef.current);
      }
      return;
    }
    if (rightCollapsed) setRightCollapsed(false);
    window.setTimeout(() => {
      const target =
        (rightPaneRef.current?.querySelector(
          '.wb-next-card, [data-wb-primary-cta="1"], .studio-right-foot'
        ) as HTMLElement | null) || rightPaneRef.current;
      flashLocateTarget(target, 'a, button');
    }, 60);
  };

  const handleSwitchRealOrder = () => {
    setLeftCollapsed(false);
    setDemandSourceTab('POOL');
    window.setTimeout(() => {
      const box =
        (leftPaneRef.current?.querySelector('.wb-source-box') as HTMLElement | null) ||
        leftPaneRef.current;
      flashLocateTarget(box, 'select, a');
    }, 60);
  };

  const handleApplyDirectionMode2D = (mode: DefaultDirectionMode) => {
    applyDirectionMode2D(mode);
    const label =
      mode === 'HALF_180'
        ? '已切换为「允许 180° 对倒」（矩形支持画布按 R 掉头，异形/对花自动 0°/180° 互补）'
        : mode === 'ROTATE_90'
        ? '已切换为「允许 90° 旋转」（全部裁片可自由换向寻优）'
        : '已切换为「0° 单向」（严格保持经向，禁止 90°/180° 旋转）';
    toast(label);
  };

  const clearPinnedHighlight = useCallback(() => {
    setPinnedDemandKey(null);
    setPinnedStrip1D(null);
    setFilterMatchedOnly1D(false);
    setFilterLinkedOrdersOnly(false);
  }, []);

  const handleTogglePinDemand = useCallback(
    (key: string) => {
      if (pinnedDemandKey === key) {
        clearPinnedHighlight();
        return;
      }
      setPinnedDemandKey(key);
      setPinnedStrip1D(null);
      setFilterLinkedOrdersOnly(false);
    },
    [pinnedDemandKey, clearPinnedHighlight]
  );

  const handleTogglePinStrip1D = useCallback(
    (target: StripHighlightTarget1D) => {
      const roundedW = Math.round(target.widthMm);
      if (
        pinnedStrip1D &&
        pinnedStrip1D.patternId === target.patternId &&
        Math.round(pinnedStrip1D.widthMm) === roundedW
      ) {
        clearPinnedHighlight();
        return;
      }
      setPinnedStrip1D({ ...target, widthMm: roundedW });
      setPinnedDemandKey(null);
      setFilterMatchedOnly1D(false);
    },
    [pinnedStrip1D, clearPinnedHighlight]
  );

  const demandKeySet = useMemo(() => new Set(demandRowsView.map((r) => r.key)), [demandRowsView]);

  const highlightProjection = useMemo(
    () =>
      resolveWorkbenchHighlight({
        is2D,
        demandKeys: demandKeySet,
        slitOrders,
        activeScheme1D,
        pinnedDemandKey,
        hoveredDemandKey,
        pinnedStrip1D,
        hoveredStrip1D
      }),
    [
      is2D,
      demandKeySet,
      slitOrders,
      activeScheme1D,
      pinnedDemandKey,
      hoveredDemandKey,
      pinnedStrip1D,
      hoveredStrip1D
    ]
  );

  useEffect(() => {
    setPinnedDemandKey(null);
    setHoveredDemandKey(null);
    setPinnedStrip1D(null);
    setHoveredStrip1D(null);
    setFilterMatchedOnly1D(false);
    setFilterLinkedOrdersOnly(false);
  }, [is2D]);

  useEffect(() => {
    setPinnedStrip1D(null);
    setHoveredStrip1D(null);
    setFilterMatchedOnly1D(false);
    setFilterLinkedOrdersOnly(false);
  }, [activeScheme1D?.id]);

  useEffect(() => {
    if (!highlightProjection.isPinned) {
      setFilterMatchedOnly1D(false);
      setFilterLinkedOrdersOnly(false);
    }
  }, [highlightProjection.isPinned]);

  useEffect(() => {
    if (!highlightProjection.isPinned) return;
    const onEscKeyDown = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
      if (overviewModalOpen || draftInboxOpen || hasPendingConfirm) return;
      const target = e.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable)
      ) {
        return;
      }
      e.preventDefault();
      clearPinnedHighlight();
    };
    window.addEventListener('keydown', onEscKeyDown);
    return () => window.removeEventListener('keydown', onEscKeyDown);
  }, [
    highlightProjection.isPinned,
    overviewModalOpen,
    draftInboxOpen,
    hasPendingConfirm,
    clearPinnedHighlight
  ]);

  const activeHighlightKey = highlightProjection.activeDemandKey;
  const splitCls = [
    'studio-split',
    leftCollapsed ? 'is-left-collapsed' : '',
    rightCollapsed ? 'is-right-collapsed' : ''
  ]
    .filter(Boolean)
    .join(' ');

  return {
    leftCollapsed,
    setLeftCollapsed,
    rightCollapsed,
    setRightCollapsed,
    isCanvasFocused,
    handleToggleFocusCanvas,
    splitCls,
    hasCandidateResult,
    hasConfirmedScheme,
    currentStage,
    stageHintText,
    handleSelectWorkflowStep,
    handleSwitchRealOrder,
    handleApplyDirectionMode2D,
    hoveredDemandKey,
    setHoveredDemandKey,
    pinnedDemandKey,
    hoveredStrip1D,
    setHoveredStrip1D,
    pinnedStrip1D,
    filterMatchedOnly1D,
    setFilterMatchedOnly1D,
    filterLinkedOrdersOnly,
    setFilterLinkedOrdersOnly,
    highlightProjection,
    activeHighlightKey,
    clearPinnedHighlight,
    handleTogglePinDemand,
    handleTogglePinStrip1D
  };
}
