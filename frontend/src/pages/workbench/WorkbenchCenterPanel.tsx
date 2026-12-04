import React, { Dispatch, RefObject, SetStateAction, useEffect, useMemo, useRef, useState } from 'react';
import type {
  CanvasMode2D,
  SavedScheme2D,
  SlittingOrderLine,
  SlittingSchemeRun
} from '../../store/studioTypes';
import type { StartCornerType } from '../../store/studioSettings';
import type { AuthSession } from '../../utils/authClient';
import {
  WorkbenchBoardCanvas,
  WorkbenchBoardHandle,
  BoardContextMenuEvent,
  BoardDemandSpec,
  BoardLeftover,
  BoardPlacedPiece,
  BoardDefect,
  BoardCutLine
} from '../../components/WorkbenchBoardCanvas';
import { toast, fmtN } from '../../lib/core/util.js';
import { SlittingStripBar } from './SlittingStripBar';
import type { DefectScheduleRow } from './workbenchTypes';
import { WorkbenchContextMenu } from './WorkbenchContextMenu';
import { ToolpathPlayerBar } from './ToolpathPlayerBar';
import { WorkbenchEmptyGuide } from './WorkbenchEmptyGuide';
import { ExpandLeftIcon, ExpandRightIcon } from '../../components/ui/LayoutIcons';
import {
  describeBatchRegularizationBadge,
  describeSlittingFastPreviewStatus,
  formatSlittingEngineShortLabel,
  resolveSlittingSequenceGroupSummary
} from './slittingBatchRegUtils';
import type {
  StripHighlightTarget1D,
  WorkbenchHighlightProjection
} from './workbenchHighlightUtils';

export interface WorkbenchCenterPanelProps {
  auth?: AuthSession | null;
  is2D: boolean;
  stripRef: RefObject<HTMLDivElement | null>;
  boardRef: RefObject<WorkbenchBoardHandle | null>;
  leftCollapsed?: boolean;
  rightCollapsed?: boolean;
  onExpandLeftPane?: () => void;
  onExpandRightPane?: () => void;
  runningSolve?: boolean;
  hasExternalPlan?: boolean;
  hasConfirmedScheme?: boolean;
  canvasMode?: CanvasMode2D;
  loadedTaskId?: string | null;
  loadedTaskName?: string;
  demandItemCount?: number;
  demandPieceCount?: number;
  onRunSolve2D?: () => void;
  onSwitchRealOrder?: () => void;
  onFocusMaterialStep?: () => void;
  onFocusDemandStep?: () => void;

  // 2D view
  vertical: boolean;
  onToggleVertical: () => void;
  startCorner: StartCornerType;
  showDimensions: boolean;
  setShowDimensions: Dispatch<SetStateAction<boolean>>;
  showPath: boolean;
  setShowPath: Dispatch<SetStateAction<boolean>>;
  selectedPieceIndex: number | null;
  setSelectedPieceIndex: Dispatch<SetStateAction<number | null>>;
  selectedLeftoverId: string | null;
  setSelectedLeftoverId: Dispatch<SetStateAction<string | null>>;
  cursor: { x: number; y: number } | null;
  setCursor: Dispatch<SetStateAction<{ x: number; y: number } | null>>;
  activeScheme2D: SavedScheme2D | null;
  schemes2D: SavedScheme2D[];
  bestUtil2D: number;
  setActiveScheme2D: (id: string) => void;
  removeScheme2D: (id: string) => void;
  clearSchemes2D: () => void;
  effectiveRollTitle: string;
  effectiveRollWidthMm: number;
  effectiveRollLengthMm: number;
  trimStartMm: number;
  pieceGapMm: number;
  windowDefects2D: BoardDefect[];
  boardStagingDemands: BoardDemandSpec[];
  boardPlacedPieces: BoardPlacedPiece[];
  boardLeftovers: BoardLeftover[];
  boardCuts: BoardCutLine[];
  activeHighlightKey: string | null;
  setHoveredDemandKey: (key: string | null) => void;
  highlightProjection: WorkbenchHighlightProjection;
  onHoverStrip1D: (target: StripHighlightTarget1D | null) => void;
  onTogglePinStrip1D: (target: StripHighlightTarget1D) => void;
  onClearPinnedHighlight: () => void;
  filterMatchedOnly1D: boolean;
  onToggleFilterMatchedOnly1D: () => void;
  canUndo: boolean;
  canRedo: boolean;
  canRestoreOriginal: boolean;
  onUndo: () => void;
  onRedo: () => void;
  onRestoreOriginalPreview: () => void;
  onDropStagingPiece: (demandKey: string, localX: number, localY: number) => void;
  onMovePlacedPiece: (pieceIndex: number, localX: number, localY: number) => void;
  onNudgePlacedPiece: (pieceIndex: number, dxMm: number, dyMm: number) => void;
  onRotatePlacedPiece: (pieceIndex: number) => void;
  onRemovePlacedPiece: (pieceIndex: number) => void;
  onDiscardLeftover: (leftoverId: string) => void;
  validatingLayout: boolean;
  onValidateAndRebuildLayout: () => void;

  // 1D view
  slitSchemes: SlittingSchemeRun[];
  activeScheme1D: SlittingSchemeRun | null;
  setActiveSlitScheme: (id: string) => void;
  solveElapsedMs: number;
  slitMaterialMode: 'VIRTUAL_ROLL' | 'STOCK_ROLL';
  slitMotherWidthMm: number;
  slitFixedLengthMm: number;
  currentRoll1D: any;
  slitOrders: SlittingOrderLine[];
  totalRolls1D: number;
  defectSchedules1D: DefectScheduleRow[];
  onRunSolve1D: () => void;
  onQuickExportExcel1D: () => void;
}

function fmtElapsed(ms?: number): string {
  const n = Math.max(0, Math.round(ms || 0));
  return n < 1000 ? `${n}ms` : `${(n / 1000).toFixed(1)}s`;
}

const PaneEdgeHandles: React.FC<{
  leftCollapsed: boolean;
  rightCollapsed: boolean;
  onExpandLeftPane?: () => void;
  onExpandRightPane?: () => void;
}> = ({ leftCollapsed, rightCollapsed, onExpandLeftPane, onExpandRightPane }) => (
  <>
    {leftCollapsed && onExpandLeftPane && (
      <button
        type="button"
        className="wb-edge-handle cp-edge-handle is-left"
        data-tip="展开需求 (Alt+[)"
        aria-label="展开需求栏"
        title="展开需求栏 (Alt+[)"
        onClick={onExpandLeftPane}
      >
        <ExpandLeftIcon />
      </button>
    )}
    {rightCollapsed && onExpandRightPane && (
      <button
        type="button"
        className="wb-edge-handle cp-edge-handle is-right"
        data-tip="展开方案 (Alt+])"
        aria-label="展开方案栏"
        title="展开方案栏 (Alt+])"
        onClick={onExpandRightPane}
      >
        <ExpandRightIcon />
      </button>
    )}
  </>
);

const FloatingRightFab: React.FC<{
  label: string;
  bottomPx?: number;
  runningSolve: boolean;
  onExpandRightPane: () => void;
}> = ({ label, runningSolve, onExpandRightPane }) => (
  <button
    type="button"
    className={`btn pri wb-floating-right-fab${runningSolve ? '' : ' cp-cta-guide'}`}
    aria-label={`${label}（展开右侧结果与操作栏）`}
    title="展开右侧方案与主操作栏 (Alt+])"
    data-testid="wb-floating-right-fab"
    onClick={onExpandRightPane}
    style={{ position: 'absolute', top: 44, right: 14, bottom: 'auto', width: 'auto' }}
  >
    {runningSolve && (
      <i
        className="wb-status-dot is-running cp-pulse-ring"
        style={{ background: '#ffffff' }}
        aria-hidden="true"
      />
    )}
    <span>{label}</span>
    <span aria-hidden="true">↗</span>
  </button>
);

export const WorkbenchCenterPanel: React.FC<WorkbenchCenterPanelProps> = ({
  auth, is2D, stripRef, boardRef, leftCollapsed = false, rightCollapsed = false,
  onExpandLeftPane, onExpandRightPane, runningSolve = false, hasExternalPlan = false,
  hasConfirmedScheme = false, canvasMode = 'FREE_CANVAS', loadedTaskId = null,
  loadedTaskName = '', demandItemCount = 0, demandPieceCount = 0, onRunSolve2D,
  onSwitchRealOrder, onFocusMaterialStep, onFocusDemandStep, vertical, onToggleVertical,
  startCorner, showDimensions, setShowDimensions, showPath, setShowPath, selectedPieceIndex,
  setSelectedPieceIndex, selectedLeftoverId, setSelectedLeftoverId, cursor, setCursor,
  activeScheme2D, schemes2D, bestUtil2D, setActiveScheme2D, removeScheme2D, clearSchemes2D,
  effectiveRollTitle, effectiveRollWidthMm, effectiveRollLengthMm, trimStartMm, pieceGapMm,
  windowDefects2D, boardStagingDemands, boardPlacedPieces, boardLeftovers, boardCuts,
  activeHighlightKey, setHoveredDemandKey, highlightProjection, onHoverStrip1D, onTogglePinStrip1D,
  onClearPinnedHighlight, filterMatchedOnly1D, onToggleFilterMatchedOnly1D,
  canUndo, canRedo, canRestoreOriginal, onUndo, onRedo,
  onRestoreOriginalPreview, onDropStagingPiece, onMovePlacedPiece, onNudgePlacedPiece,
  onRotatePlacedPiece, onRemovePlacedPiece, onDiscardLeftover, validatingLayout,
  onValidateAndRebuildLayout, slitSchemes, activeScheme1D, setActiveSlitScheme, solveElapsedMs,
  slitMaterialMode, slitMotherWidthMm, slitFixedLengthMm, currentRoll1D, slitOrders,
  totalRolls1D, defectSchedules1D, onRunSolve1D, onQuickExportExcel1D
}) => {
  const [contextMenu, setContextMenu] = useState<BoardContextMenuEvent | null>(null);
  const [simCutStep, setSimCutStep] = useState<number | null>(null);
  const [canvasTool, setCanvasTool] = useState<'pan' | 'measure'>('pan');
  const [renderStyle, setRenderStyle] = useState<'filled' | 'wireframe'>('filled');
  const [showCrosshair, setShowCrosshair] = useState<boolean>(true);
  const patternsListRef = useRef<HTMLDivElement | null>(null);
  const lastScrolledPinRef = useRef<string>('');

  useEffect(() => {
    setSimCutStep(null);
    setContextMenu(null);
  }, [activeScheme2D?.id]);

  const selectedLeftover = useMemo(
    () =>
      selectedLeftoverId != null
        ? boardLeftovers.find((rm) => String(rm.id) === String(selectedLeftoverId)) || null
        : null,
    [selectedLeftoverId, boardLeftovers]
  );
  const contextPiece = useMemo(
    () =>
      contextMenu?.kind === 'piece' && contextMenu.pieceIndex != null
        ? boardPlacedPieces.find((p) => p.index === contextMenu.pieceIndex) || null
        : null,
    [contextMenu, boardPlacedPieces]
  );
  const contextLeftover = useMemo(
    () =>
      contextMenu?.kind === 'leftover' && contextMenu.leftoverId != null
        ? boardLeftovers.find((rm) => String(rm.id) === String(contextMenu.leftoverId)) || null
        : null,
    [contextMenu, boardLeftovers]
  );
  const widthBounds1D = useMemo(() => {
    const widths: number[] = [];
    for (const p of activeScheme1D?.patterns || []) {
      for (const st of p.stations || []) {
        if (st.widthMm > 0) widths.push(st.widthMm);
      }
    }
    return widths.length ? { min: Math.min(...widths), max: Math.max(...widths) } : { min: 0, max: 0 };
  }, [activeScheme1D]);
  const highlightedOrder1D = useMemo(
    () =>
      !is2D && highlightProjection.mode === 'DEMAND' && highlightProjection.activeDemandKey
        ? slitOrders.find((o) => String(o.id) === highlightProjection.activeDemandKey) || null
        : null,
    [is2D, highlightProjection.mode, highlightProjection.activeDemandKey, slitOrders]
  );
  const effectiveHighlightWidth1D = highlightProjection.effectiveWidthMm1D;

  useEffect(() => {
    if (
      is2D ||
      !highlightProjection.isPinned ||
      highlightProjection.mode !== 'DEMAND' ||
      !highlightProjection.activeDemandKey ||
      !activeScheme1D ||
      activeScheme1D.state !== 'SUCCEEDED'
    ) {
      lastScrolledPinRef.current = '';
      return;
    }
    const pinKey = `${activeScheme1D.id}|${highlightProjection.activeDemandKey}`;
    if (lastScrolledPinRef.current === pinKey) return;
    lastScrolledPinRef.current = pinKey;

    const firstMatchedPattern = activeScheme1D.patterns.find((p) =>
      highlightProjection.matchedPatternIds1D.has(p.id)
    );
    if (!firstMatchedPattern || !patternsListRef.current) return;
    const rows = patternsListRef.current.querySelectorAll<HTMLElement>('[data-pattern-id]');
    for (const el of rows) {
      if (el.dataset.patternId === firstMatchedPattern.id) {
        el.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
        break;
      }
    }
  }, [
    is2D,
    activeScheme1D,
    highlightProjection.isPinned,
    highlightProjection.mode,
    highlightProjection.activeDemandKey,
    highlightProjection.matchedPatternIds1D
  ]);

  const floatingFabLabel = useMemo(() => {
    if (runningSolve) return '计算中… · 展开结果栏';
    if (is2D && activeScheme2D?.layoutDirty && !activeScheme2D.confirmedSchemeId) {
      return '校验并重建刀路 · 展开';
    }
    if (hasConfirmedScheme) return '查看结果与导出 · 展开';
    const hasPreview = is2D
      ? Boolean(activeScheme2D)
      : Boolean(activeScheme1D && activeScheme1D.state === 'SUCCEEDED');
    return hasPreview ? '选定落库 · 展开结果栏' : '开始排版 / 展开结果栏';
  }, [runningSolve, is2D, activeScheme2D, activeScheme1D, hasConfirmedScheme]);

  const showEmptyGuide2D =
    is2D && schemes2D.length === 0 && !runningSolve && !hasExternalPlan && Boolean(onRunSolve2D);

  if (is2D) {
    const fabBottom2D = schemes2D.length > 0 || showEmptyGuide2D ? 114 : 48;
    return (
      <section className="pane studio-center">
        <div className="ctool" role="toolbar" aria-label="画布视图工具">
          <div className="ctool-group" role="group" aria-label="缩放与对齐">
            <button type="button" onClick={() => boardRef.current?.fit()}>居中适配</button>
            <button type="button" onClick={() => boardRef.current?.zoom(1 / 1.25)} aria-label="缩小">−</button>
            <button type="button" onClick={() => boardRef.current?.zoom(1.25)} aria-label="放大">＋</button>
            <button type="button" onClick={() => boardRef.current?.resetRollOffset()}>重置卷位</button>
            <button type="button" aria-pressed={!vertical} title="切换纵向走布 / 横向台板视角" onClick={onToggleVertical}>
              {vertical ? '纵向走布' : '横向台板'}
            </button>
          </div>

          <span className="div" role="separator" aria-orientation="vertical" />

          <div className="ctool-group" role="group" aria-label="手调撤销重做">
            <button type="button" disabled={!canUndo} title="撤销手调 (Ctrl+Z)" onClick={onUndo}>↶ 撤销</button>
            <button type="button" disabled={!canRedo} title="重做手调 (Ctrl+Y / Ctrl+Shift+Z)" onClick={onRedo}>↷ 重做</button>
            {canRestoreOriginal && (
              <button type="button" title="一键还原到初始求解预览" onClick={onRestoreOriginalPreview}>恢复原预览</button>
            )}
          </div>

          <span className="div" role="separator" aria-orientation="vertical" />

          <div className="ctool-group" role="group" aria-label="图层与CAD工具">
            <button
              type="button"
              aria-pressed={canvasTool === 'measure'}
              title="两点精确测距，自动捕捉顶点与边中点，Shift 锁定正交 (快捷键 M)"
              onClick={() => {
                setCanvasTool((t) => (t === 'measure' ? 'pan' : 'measure'));
                if (canvasTool === 'measure') boardRef.current?.clearMeasure();
              }}
            >
              测距 (M)
            </button>
            <button
              type="button"
              aria-pressed={renderStyle === 'wireframe'}
              title="切换 CAD 纯线框视图与半透明填充视图 (快捷键 W)"
              onClick={() => setRenderStyle((s) => (s === 'filled' ? 'wireframe' : 'filled'))}
            >
              线框 (W)
            </button>
            <button
              type="button"
              aria-pressed={showCrosshair}
              title="切换全视口 CAD 光标十字准星"
              onClick={() => setShowCrosshair((v) => !v)}
            >
              准星
            </button>
            <button type="button" aria-pressed={showDimensions} onClick={() => setShowDimensions((s) => !s)}>标尺尺寸</button>
            <button type="button" aria-pressed={showPath} onClick={() => setShowPath((s) => !s)}>切割刀路</button>
          </div>

          {selectedPieceIndex != null && (
            <>
              <span className="div" role="separator" aria-orientation="vertical" />
              <div className="ctool-group" role="group" aria-label="选中裁片操作">
                <button type="button" className="ctool-piece-act" onClick={() => onRotatePlacedPiece(selectedPieceIndex)}>
                  旋转 (R)
                </button>
                <button type="button" onClick={() => onRemovePlacedPiece(selectedPieceIndex)}>退回待排</button>
                <span className="ctool-nudge-hint num" title="选中裁片后可用方向键微调 1mm，按住 Shift 微调 0.1mm">
                  ←↑↓→ 微调
                </span>
              </div>
            </>
          )}

          {activeScheme2D?.layoutDirty && !activeScheme2D.confirmedSchemeId && (
            <>
              <span className="div" role="separator" aria-orientation="vertical" />
              <button type="button" className="ctool-piece-act" disabled={validatingLayout} onClick={onValidateAndRebuildLayout}>
                {validatingLayout ? '校验重建中…' : '校验并重建刀路'}
              </button>
            </>
          )}

          <span className="sp" />

          <span className="num ctool-readout">
            {activeScheme2D
              ? `${activeScheme2D.widthMm}×${fmtN(activeScheme2D.occupiedLengthMm, 1)} mm · ${activeScheme2D.utilizationPct}%`
              : `${effectiveRollWidthMm}×${effectiveRollLengthMm} mm`}
            {cursor ? ` · X ${fmtN(cursor.x, 1)} / Y ${fmtN(cursor.y, 1)}` : ''}
          </span>
        </div>

        {selectedLeftover && (
          <div className="wb-leftover-banner" role="status">
            <span className="num">
              已选计划余料 <b>#{selectedLeftover.id}</b> · {Math.round(selectedLeftover.width)}×
              {Math.round(selectedLeftover.height)} mm（
              {((selectedLeftover.width * selectedLeftover.height) / 1_000_000).toFixed(3)} m²）
              {selectedLeftover.hasDefect ? ' · 含疵点' : ''}
            </span>
            <span className="sp" />
            {!activeScheme2D?.confirmedSchemeId && (
              <button type="button" className="btn sm" onClick={() => onDiscardLeftover(selectedLeftover.id)}>
                从预览抛弃此余料
              </button>
            )}
            <button type="button" className="wb-tiny-ghost" onClick={() => setSelectedLeftoverId(null)}>关闭</button>
          </div>
        )}

        <div className="canvas-wrap" style={{ flex: 1, minHeight: 0, position: 'relative' }}>
          <WorkbenchBoardCanvas
            rollTitle={effectiveRollTitle}
            rollWidthMm={effectiveRollWidthMm}
            rollLengthMm={effectiveRollLengthMm}
            occupiedLengthMm={activeScheme2D?.occupiedLengthMm || 0}
            trimStartMm={trimStartMm}
            pieceGapMm={pieceGapMm}
            defects={windowDefects2D}
            demands={boardStagingDemands}
            placedPieces={boardPlacedPieces}
            leftovers={boardLeftovers}
            cuts={boardCuts}
            selectedLeftoverId={selectedLeftoverId}
            simCutStep={simCutStep}
            startCorner={startCorner}
            vertical={vertical}
            tool={canvasTool}
            renderStyle={renderStyle}
            showCrosshair={showCrosshair}
            showDimensions={showDimensions}
            showPath={showPath}
            onToggleTool={(next) => {
              setCanvasTool(next);
              if (next !== 'measure') boardRef.current?.clearMeasure();
            }}
            onToggleRenderStyle={() =>
              setRenderStyle((s) => (s === 'filled' ? 'wireframe' : 'filled'))
            }
            highlightedDemandKey={activeHighlightKey}
            selectedPieceIndex={selectedPieceIndex}
            onDropStagingPiece={onDropStagingPiece}
            onMovePlacedPiece={onMovePlacedPiece}
            onNudgePlacedPiece={onNudgePlacedPiece}
            onRotatePlacedPiece={onRotatePlacedPiece}
            onRemovePlacedPiece={onRemovePlacedPiece}
            onUndo={onUndo}
            onRedo={onRedo}
            onSelectLeftover={setSelectedLeftoverId}
            onHoverDemandKey={setHoveredDemandKey}
            onSelectPiece={setSelectedPieceIndex}
            onCursorMove={setCursor}
            onContextMenu={setContextMenu}
            onCollisionNotice={(msg) => toast(msg, true)}
            boardRef={boardRef}
          />
        </div>

        {boardCuts.length > 0 && (
          <ToolpathPlayerBar
            cuts={boardCuts}
            startCorner={startCorner}
            rollWidthMm={effectiveRollWidthMm}
            rollLengthMm={activeScheme2D?.occupiedLengthMm || effectiveRollLengthMm}
            simCutStep={simCutStep}
            onChangeSimCutStep={(next) => {
              setSimCutStep(next);
              if (next != null && !showPath) setShowPath(true);
            }}
          />
        )}

        <PaneEdgeHandles
          leftCollapsed={leftCollapsed}
          rightCollapsed={rightCollapsed}
          onExpandLeftPane={onExpandLeftPane}
          onExpandRightPane={onExpandRightPane}
        />

        {rightCollapsed && onExpandRightPane && (
          <FloatingRightFab
            label={floatingFabLabel}
            bottomPx={fabBottom2D}
            runningSolve={runningSolve}
            onExpandRightPane={onExpandRightPane}
          />
        )}

        <WorkbenchContextMenu
          menu={contextMenu}
          piece={contextPiece}
          leftover={contextLeftover}
          canUndo={canUndo}
          canRedo={canRedo}
          canRestoreOriginal={canRestoreOriginal}
          showDimensions={showDimensions}
          showPath={showPath}
          onClose={() => setContextMenu(null)}
          onRotatePiece={onRotatePlacedPiece}
          onFocusPiece={(pc) =>
            boardRef.current?.focusRange(
              Math.max(0, pc.y - 120),
              pc.y + pc.height + 120,
              Math.max(0, pc.x - 120),
              pc.x + pc.width + 120
            )
          }
          onRemovePiece={onRemovePlacedPiece}
          onDiscardLeftover={onDiscardLeftover}
          onFocusLeftover={(rm) =>
            boardRef.current?.focusRange(
              Math.max(0, rm.y - 120),
              rm.y + rm.height + 120,
              Math.max(0, rm.x - 120),
              rm.x + rm.width + 120
            )
          }
          onUndo={onUndo}
          onRedo={onRedo}
          onRestoreOriginal={onRestoreOriginalPreview}
          onFitView={() => boardRef.current?.fit()}
          onResetRollOffset={() => boardRef.current?.resetRollOffset()}
          onToggleDimensions={() => setShowDimensions((s) => !s)}
          onTogglePath={() => setShowPath((s) => !s)}
        />

        {showEmptyGuide2D && onRunSolve2D && (
          <WorkbenchEmptyGuide
            auth={auth}
            loadedTaskId={loadedTaskId}
            loadedTaskName={loadedTaskName}
            demandItemCount={demandItemCount}
            demandPieceCount={demandPieceCount}
            effectiveRollWidthMm={effectiveRollWidthMm}
            effectiveRollLengthMm={effectiveRollLengthMm}
            canvasMode={canvasMode}
            materialLabel={effectiveRollTitle}
            onRunSolve={onRunSolve2D}
            onSwitchRealOrder={onSwitchRealOrder || onExpandLeftPane || (() => {})}
            onFocusMaterialStep={onFocusMaterialStep}
            onFocusDemandStep={onFocusDemandStep}
          />
        )}

        {schemes2D.length > 0 && (
          <div ref={stripRef} className="scheme-strip" role="region" aria-label="候选方案切换">
            <div className="scheme-slots">
              {schemes2D.map((s, idx) => {
                const isBest = schemes2D.length > 1 && s.utilizationPct === bestUtil2D;
                const isSelected = activeScheme2D?.id === s.id;
                return (
                  <div
                    key={s.id}
                    className={`scheme-slot cp-stagger-item ${isSelected ? 'on' : ''}`}
                    style={{ '--cp-i': idx } as React.CSSProperties}
                    onClick={() => setActiveScheme2D(s.id)}
                    role="button"
                    tabIndex={0}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' || e.key === ' ') {
                        e.preventDefault();
                        setActiveScheme2D(s.id);
                      }
                    }}
                  >
                    <span className="scheme-slot-name" title={s.strategyName}>{s.strategyName}</span>
                    <span className="scheme-slot-stat num">
                      <b>{s.utilizationPct}%</b> · {fmtN(s.occupiedLengthMm, 0)}mm
                    </span>
                    {s.multiMaterialRole === 'ROLL_RECOMMENDED' ? (
                      <span className="tag ok">推荐</span>
                    ) : s.multiMaterialRole === 'REMNANT_RELAY' ? (
                      <span className="tag kind">料头</span>
                    ) : (
                      isBest && <span className="tag ok">最优</span>
                    )}
                    {s.layoutDirty && !s.confirmedSchemeId && <span className="tag warn">待校验</span>}
                    {s.confirmedSchemeId && <span className="tag run">已选定</span>}
                    <button
                      type="button"
                      className="scheme-del"
                      aria-label={`删除候选方案 ${s.strategyName}`}
                      onClick={(e) => {
                        e.stopPropagation();
                        removeScheme2D(s.id);
                      }}
                    >
                      ×
                    </button>
                  </div>
                );
              })}
            </div>
            <button type="button" className="wb-tiny-ghost" onClick={clearSchemes2D}>清空</button>
          </div>
        )}
      </section>
    );
  }

  const bestSolved1DId = slitSchemes.find((s) => s.state === 'SUCCEEDED')?.id || null;

  return (
    <section ref={stripRef as any} className="pane studio-center-1d" style={{ background: 'var(--bg)', position: 'relative' }}>
      <PaneEdgeHandles
        leftCollapsed={leftCollapsed}
        rightCollapsed={rightCollapsed}
        onExpandLeftPane={onExpandLeftPane}
        onExpandRightPane={onExpandRightPane}
      />
      {rightCollapsed && onExpandRightPane && (
        <FloatingRightFab
          label={floatingFabLabel}
          bottomPx={16}
          runningSolve={runningSolve}
          onExpandRightPane={onExpandRightPane}
        />
      )}
      <div className="body" style={{ overflowY: 'auto' }}>
        {slitSchemes.length === 0 ? (
          <div className="box slit-empty-box wb-empty-guide">
            <div className="slit-empty-meta num">
              <span>
                {slitMaterialMode === 'VIRTUAL_ROLL'
                  ? `W${slitMotherWidthMm}`
                  : `${currentRoll1D?.rollId || '实卷'} · W${currentRoll1D?.width || slitMotherWidthMm}`}
              </span>
              <span className="slit-empty-sep" aria-hidden="true" />
              <span>L{slitFixedLengthMm}</span>
              <span className="slit-empty-sep" aria-hidden="true" />
              <span>{slitOrders.length} 规格 · {totalRolls1D} 卷</span>
            </div>
            <button
              type="button"
              className={rightCollapsed ? 'btn pri' : 'btn soft-accent'}
              onClick={onRunSolve1D}
            >
              开始排版
            </button>
          </div>
        ) : (
          <>
            <div
              className="cards slit-scheme-grid"
              style={{ gridTemplateColumns: `repeat(${Math.min(2, Math.max(1, slitSchemes.length))}, minmax(0, 1fr))` }}
            >
              {slitSchemes.map((s, idx) => {
                const isRunning = s.state === 'RUNNING';
                const isFailed = s.state === 'FAILED' || s.state === 'TIMED_OUT';
                const isSolved = s.state === 'SUCCEEDED';
                const isBest = isSolved && s.id === bestSolved1DId;
                const seq = isSolved ? resolveSlittingSequenceGroupSummary(s) : null;
                const seqDiff = seq ? seq.totalSequenceGroups - (s.patterns?.length ?? 0) : 0;
                const fastPreviewBadge =
                  s.strategyId === 'FAST' && isSolved
                    ? describeSlittingFastPreviewStatus(s.missingRolls, s.overproducedRolls)
                    : null;
                const techTitle =
                  s.strategyId === 'FAST'
                    ? '快捷预览：快速检查能否搭切与是否需要超产（自动跳过批量规整）'
                    : '精确优化解：最终生产优化方案（支持深度压车、压组与批量规整）';

                return (
                  <div
                    key={s.id}
                    className={`card slit-scheme-card cp-stagger-item ${activeScheme1D?.id === s.id ? 'on' : ''} ${
                      isRunning ? 'is-running' : ''
                    } ${isFailed ? 'is-failed' : ''}`}
                    style={{ '--cp-i': idx } as React.CSSProperties}
                    title={s.errorMessage || techTitle}
                    onClick={() => !isRunning && setActiveSlitScheme(s.id)}
                  >
                    {isRunning && <span className="slit-progress-line" aria-hidden="true" />}
                    <div className="slit-card-head">
                      <span className="slit-card-name">{s.strategyName}</span>
                      {s.engine && (
                        <span className="tag num" title={`求解引擎：${formatSlittingEngineShortLabel(s.engine)}`}>
                          {formatSlittingEngineShortLabel(s.engine)}
                        </span>
                      )}
                      {isBest && <span className="tag ok">最优</span>}
                      <span className="sp" />
                      {isRunning ? (
                        <span className="slit-card-timer num">
                          <i className="wb-status-dot is-running cp-pulse-ring" aria-hidden="true" />
                          {fmtElapsed(solveElapsedMs)}
                        </span>
                      ) : isSolved ? (
                        <span className="slit-card-time num">{fmtElapsed(s.elapsedMs)}</span>
                      ) : (
                        <span className="tag err">失败</span>
                      )}
                    </div>

                    {isRunning ? (
                      <>
                        <div className="slit-skeleton-num cp-shimmer" aria-hidden="true" />
                        <div className="slit-skeleton-sub cp-shimmer" aria-hidden="true" />
                      </>
                    ) : isFailed ? (
                      <>
                        <b className="num slit-card-main is-muted">—</b>
                        <div className="d slit-card-err">{s.errorMessage || '求解未完成'}</div>
                      </>
                    ) : (
                      <>
                        <div className="slit-card-main-row">
                          <b key={`${s.id}-${s.totalCars}`} className="num slit-card-main cp-metric-pop">
                            {s.totalCars}<em>车</em>
                          </b>
                        </div>
                        <div className="d num slit-card-meta">
                          <span>{s.avgUtilizationPct}%</span>
                          <span>·</span>
                          <span>{s.patterns?.length ?? 0} 刀组</span>
                          {seq && (
                            <>
                              <span>·</span>
                              <span
                                title={
                                  `连续相同「幅宽+订单序号」合并为 1 个序号组：共 ${seq.totalSequenceGroups} 组（涉 ${seq.distinctOrderCount} 个序号）` +
                                  (seqDiff > 0 ? `；同宽多单多拆出 +${seqDiff} 组` : '') +
                                  `；奇数 ${seq.oddCarGroups} · 1车 ${seq.oneCarGroups} · 零碎(<4车) ${seq.smallCarGroups}`
                                }
                              >
                                {seq.totalSequenceGroups} 序号组 · {seq.distinctOrderCount} 序号
                              </span>
                            </>
                          )}
                          {fastPreviewBadge && (
                            <span
                              className={
                                fastPreviewBadge.tone === 'ok'
                                  ? 'slit-breg-pill is-ok'
                                  : fastPreviewBadge.tone === 'err'
                                  ? 'slit-warn-pill is-err'
                                  : 'slit-warn-pill'
                              }
                              title={fastPreviewBadge.title}
                            >
                              {fastPreviewBadge.compactLabel}
                            </span>
                          )}
                          {s.batchRegularization && (() => {
                            const badge = describeBatchRegularizationBadge(s.batchRegularization);
                            return (
                              <span className={`slit-breg-pill is-${badge.tone}`} title={badge.title}>
                                {badge.compactLabel}
                              </span>
                            );
                          })()}
                          {!fastPreviewBadge && s.missingRolls > 0 && <span className="slit-warn-pill is-err">缺 {s.missingRolls}</span>}
                          {!fastPreviewBadge && s.overproducedRolls > 0 && <span className="slit-warn-pill">超 {s.overproducedRolls}</span>}
                        </div>
                      </>
                    )}
                  </div>
                );
              })}
            </div>

            {activeScheme1D && activeScheme1D.state === 'SUCCEEDED' && (() => {
              const activeSeq = resolveSlittingSequenceGroupSummary(activeScheme1D);
              const allZeroSeq = activeSeq.oddCarGroups === 0 && activeSeq.smallCarGroups === 0;
              return (
                <div className="box" style={{ margin: '12px 0 0' }}>
                  <div className="pane-h">
                    <span>
                      刀组排布 · {activeScheme1D.patterns.length} 刀组 · {activeSeq.totalSequenceGroups} 序号组 ·{' '}
                      {activeSeq.distinctOrderCount} 序号 · {activeScheme1D.totalCars} 车
                    </span>
                    <span
                      className={`slit-breg-pill is-${allZeroSeq ? 'ok' : activeSeq.oneCarGroups > 0 ? 'warn' : 'info'} num`}
                      style={{ marginLeft: 8 }}
                      title={`真实逐车序号组统计：共 ${activeSeq.totalSequenceGroups} 组（涉及 ${activeSeq.distinctOrderCount} 个订单序号）；奇数车 ${activeSeq.oddCarGroups} 组、1 车 ${activeSeq.oneCarGroups} 组、零碎(<4车) ${activeSeq.smallCarGroups} 组`}
                    >
                      奇数 {activeSeq.oddCarGroups} · 1车 {activeSeq.oneCarGroups} · 零碎(&lt;4车) {activeSeq.smallCarGroups}
                    </span>
                    {activeScheme1D.batchRegularization && (() => {
                      const badge = describeBatchRegularizationBadge(activeScheme1D.batchRegularization);
                      return (
                        <span className={`slit-breg-pill is-${badge.tone} num`} style={{ marginLeft: 6 }} title={badge.title}>
                          {badge.compactLabel}
                        </span>
                      );
                    })()}
                    <span className="sp" />
                    <span className="slit-legend" aria-label="条带图例">
                      <span className="slit-legend-item" title="色阶深浅对应条宽由窄到宽">
                        <i className="slit-swatch-scale" aria-hidden="true" />窄→宽
                      </span>
                      <span className="slit-legend-item"><i className="slit-swatch-trim" aria-hidden="true" />切边</span>
                      <span className="slit-legend-item"><i className="slit-swatch-spare" aria-hidden="true" />余宽</span>
                    </span>
                    <button type="button" className="btn sm" onClick={onQuickExportExcel1D}>导出 Excel</button>
                  </div>
                  {highlightProjection.isPinned && highlightProjection.mode !== 'NONE' && (
                    <div className="wb-pin-bar" role="status" aria-live="polite">
                      <span className="wb-pin-dot" aria-hidden="true" />
                      <div className="wb-pin-bar-text num">
                        {highlightProjection.mode === 'DEMAND' ? (
                          <>
                            已固定订单：
                            <b>{highlightedOrder1D?.name || highlightProjection.activeDemandKey}</b>
                            {effectiveHighlightWidth1D != null && ` · ${effectiveHighlightWidth1D} mm`}
                            {` · 命中 ${highlightProjection.matchedPatternIds1D.size} 刀组`}
                            {highlightProjection.totalMatchedQty1D != null &&
                              ` · 共 ${highlightProjection.totalMatchedQty1D} 卷`}
                          </>
                        ) : (
                          <>
                            已固定块：
                            <b>
                              组 {highlightProjection.activeStrip1D?.patternIndex} ·{' '}
                              {highlightProjection.activeStrip1D?.widthMm} mm
                            </b>
                            {highlightProjection.stripLinkedOrders1D.length === 0 ? (
                              ' · 暂未匹配到同宽订单'
                            ) : (
                              <>
                                {' · 关联 '}
                                {highlightProjection.stripLinkedOrders1D
                                  .slice(0, 3)
                                  .map((o) => (o.quantity != null ? `${o.name}(${o.quantity}卷)` : o.name))
                                  .join('、')}
                                {highlightProjection.stripLinkedOrders1D.length > 3
                                  ? ` 等 ${highlightProjection.stripLinkedOrders1D.length} 单`
                                  : ''}
                              </>
                            )}
                            {` · 含此宽 ${highlightProjection.matchedPatternIds1D.size} 刀组`}
                          </>
                        )}
                      </div>
                      <span className="sp" />
                      <button
                        type="button"
                        className={`btn sm${filterMatchedOnly1D ? ' soft-accent' : ''}`}
                        aria-pressed={filterMatchedOnly1D}
                        onClick={onToggleFilterMatchedOnly1D}
                      >
                        {highlightProjection.mode === 'DEMAND' ? '仅看命中刀组' : '仅看同宽刀组'}
                      </button>
                      <button type="button" className="wb-tiny-ghost" onClick={onClearPinnedHighlight}>
                        取消固定 (Esc)
                      </button>
                    </div>
                  )}

                  <div ref={patternsListRef} className="slit-patterns-list">
                    {(() => {
                      const hasHighlight1D = highlightProjection.mode !== 'NONE';
                      const indexedPatterns = activeScheme1D.patterns.map((p, idx) => ({
                        pattern: p,
                        origIdx: idx
                      }));
                      const visiblePatterns =
                        highlightProjection.isPinned && filterMatchedOnly1D
                          ? indexedPatterns.filter((item) =>
                              highlightProjection.matchedPatternIds1D.has(item.pattern.id)
                            )
                          : indexedPatterns;

                      if (visiblePatterns.length === 0) {
                        return (
                          <div className="empty" style={{ padding: 16 }}>
                            当前方案中没有命中该筛选条件的刀组
                          </div>
                        );
                      }

                      return visiblePatterns.map(({ pattern: p, origIdx }) => {
                        const isRowMatched =
                          hasHighlight1D && highlightProjection.matchedPatternIds1D.has(p.id);
                        const isRowDimmed = hasHighlight1D && !isRowMatched;
                        const isPinnedSourceRow = Boolean(
                          highlightProjection.isPinned &&
                            highlightProjection.mode === 'STRIP_1D' &&
                            highlightProjection.activeStrip1D?.patternId === p.id
                        );
                        const matchedAllocQty =
                          highlightProjection.mode === 'DEMAND'
                            ? highlightProjection.patternAllocQtyById1D.get(p.id) ?? null
                            : null;

                        return (
                          <div
                            key={p.id}
                            data-pattern-id={p.id}
                            className={`slit-pattern-row${isRowMatched ? ' is-matched' : ''}${
                              isPinnedSourceRow ? ' is-pinned-source' : ''
                            }${isRowDimmed ? ' is-dimmed' : ''}`}
                          >
                            <div className="slit-pattern-meta">
                              <span className="tag kind">组 {origIdx + 1}</span>
                              <b className="num">{p.repetitions} 车</b>
                              <span className="num">
                                {p.stations.map((st) => `${st.widthMm}×${st.countPerRepetition}`).join(' + ')}
                              </span>
                              {matchedAllocQty != null && matchedAllocQty > 0 && (
                                <span className="slit-alloc-pill num">本单 {matchedAllocQty} 卷</span>
                              )}
                              {isPinnedSourceRow && (
                                <span className="slit-alloc-pill num">已固定源</span>
                              )}
                              <span className="sp" />
                              <span className="num muted">
                                已切 {p.usedWidthMm} mm · 余 {p.spareWidthMm} mm
                              </span>
                            </div>
                            <SlittingStripBar
                              motherWidthMm={activeScheme1D.motherWidthMm}
                              leftTrimMm={activeScheme1D.leftTrimMm}
                              rightTrimMm={activeScheme1D.rightTrimMm}
                              stations={p.stations}
                              stripOrderMm={p.stripOrderMm}
                              minWidthMm={widthBounds1D.min}
                              maxWidthMm={widthBounds1D.max}
                              highlightedWidthMm={isRowDimmed ? null : effectiveHighlightWidth1D}
                              dimAll={isRowDimmed}
                              isPinnedSource={isPinnedSourceRow}
                              isPinnedHighlight={highlightProjection.isPinned}
                              onHoverWidth={(w) =>
                                onHoverStrip1D(
                                  w == null ? null : { patternId: p.id, patternIndex: origIdx + 1, widthMm: w }
                                )
                              }
                              onClickWidth={(w) =>
                                onTogglePinStrip1D({
                                  patternId: p.id,
                                  patternIndex: origIdx + 1,
                                  widthMm: w
                                })
                              }
                            />
                          </div>
                        );
                      });
                    })()}
                  </div>

                  {defectSchedules1D.length > 0 && (
                    <div style={{ padding: '0 12px 12px' }}>
                      <div className="sec">实卷避疵车次 ({currentRoll1D?.rollId})</div>
                      <table className="t" style={{ marginTop: 6 }}>
                        <thead>
                          <tr>
                            <th>车次</th>
                            <th className="r">母卷区间 mm</th>
                            <th>排刀组合</th>
                            <th>状态</th>
                          </tr>
                        </thead>
                        <tbody>
                          {defectSchedules1D.map((row) => (
                            <tr key={row.carNo}>
                              <td className="num">#{row.carNo}</td>
                              <td className="r num">{fmtN(row.startY)} ~ {fmtN(row.endY)}</td>
                              <td className="num">{row.comp}</td>
                              <td>{row.avoided ? <span className="tag warn">跳段避疵</span> : <span className="tag ok">连续净区</span>}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              );
            })()}
          </>
        )}
      </div>
    </section>
  );
};
