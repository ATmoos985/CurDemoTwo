import React, { Dispatch, RefObject, SetStateAction, useCallback, useEffect, useMemo, useRef, useState } from 'react';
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
  BoardCutLine,
  BoardTrimEdgesMm
} from '../../components/WorkbenchBoardCanvas';
import { toast, fmtN } from '../../lib/core/util.js';
import type { DefectScheduleRow } from './workbenchTypes';
import { WorkbenchContextMenu } from './WorkbenchContextMenu';
import { ToolpathPlayerBar } from './ToolpathPlayerBar';
import { WorkbenchEmptyGuide } from './WorkbenchEmptyGuide';
import { createCursorChannel, WorkbenchCursorReadout } from './WorkbenchCursorReadout';
import { FloatingRightFab, PaneEdgeHandles } from './WorkbenchPaneOverlays';
import { WorkbenchCenter1DView } from './WorkbenchCenter1DView';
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
  trimEdgesMm?: BoardTrimEdgesMm | null;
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

export const WorkbenchCenterPanel: React.FC<WorkbenchCenterPanelProps> = React.memo(({
  auth, is2D, stripRef, boardRef, leftCollapsed = false, rightCollapsed = false,
  onExpandLeftPane, onExpandRightPane, runningSolve = false, hasExternalPlan = false,
  hasConfirmedScheme = false, canvasMode = 'FREE_CANVAS', loadedTaskId = null,
  loadedTaskName = '', demandItemCount = 0, demandPieceCount = 0, onRunSolve2D,
  onSwitchRealOrder, onFocusMaterialStep, onFocusDemandStep, vertical, onToggleVertical,
  startCorner, showDimensions, setShowDimensions, showPath, setShowPath, selectedPieceIndex,
  setSelectedPieceIndex, selectedLeftoverId, setSelectedLeftoverId,
  activeScheme2D, schemes2D, bestUtil2D, setActiveScheme2D, removeScheme2D, clearSchemes2D,
  effectiveRollTitle, effectiveRollWidthMm, effectiveRollLengthMm, trimStartMm, trimEdgesMm, pieceGapMm,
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
  const cursorChannel = useMemo(() => createCursorChannel(), []);

  const handleCursorMove = useCallback(
    (pt: { x: number; y: number } | null) => {
      cursorChannel.publish(pt);
    },
    [cursorChannel]
  );

  const handleToggleTool = useCallback(
    (next: 'pan' | 'measure') => {
      setCanvasTool(next);
      if (next !== 'measure') boardRef.current?.clearMeasure();
    },
    [boardRef]
  );

  const handleToggleRenderStyle = useCallback(() => {
    setRenderStyle((s) => (s === 'filled' ? 'wireframe' : 'filled'));
  }, []);

  const handleCollisionNotice = useCallback((msg: string) => {
    toast(msg, true);
  }, []);

  const handleChangeSimCutStep = useCallback(
    (next: number | null) => {
      setSimCutStep(next);
      if (next != null) {
        setShowPath((prev) => (prev ? prev : true));
      }
    },
    [setShowPath]
  );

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

          <WorkbenchCursorReadout
            channel={cursorChannel}
            summaryText={
              activeScheme2D
                ? `${activeScheme2D.widthMm}×${fmtN(activeScheme2D.occupiedLengthMm, 1)} mm · ${activeScheme2D.utilizationPct}%`
                : `${effectiveRollWidthMm}×${effectiveRollLengthMm} mm`
            }
          />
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
            trimEdgesMm={trimEdgesMm}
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
            onToggleTool={handleToggleTool}
            onToggleRenderStyle={handleToggleRenderStyle}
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
            onCursorMove={handleCursorMove}
            onContextMenu={setContextMenu}
            onCollisionNotice={handleCollisionNotice}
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
            onChangeSimCutStep={handleChangeSimCutStep}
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

  return (
    <WorkbenchCenter1DView
      stripRef={stripRef}
      leftCollapsed={leftCollapsed}
      rightCollapsed={rightCollapsed}
      onExpandLeftPane={onExpandLeftPane}
      onExpandRightPane={onExpandRightPane}
      runningSolve={runningSolve}
      floatingFabLabel={floatingFabLabel}
      slitSchemes={slitSchemes}
      activeScheme1D={activeScheme1D}
      setActiveSlitScheme={setActiveSlitScheme}
      solveElapsedMs={solveElapsedMs}
      slitMaterialMode={slitMaterialMode}
      slitMotherWidthMm={slitMotherWidthMm}
      slitFixedLengthMm={slitFixedLengthMm}
      currentRoll1D={currentRoll1D}
      slitOrders={slitOrders}
      totalRolls1D={totalRolls1D}
      defectSchedules1D={defectSchedules1D}
      highlightProjection={highlightProjection}
      filterMatchedOnly1D={filterMatchedOnly1D}
      onToggleFilterMatchedOnly1D={onToggleFilterMatchedOnly1D}
      onHoverStrip1D={onHoverStrip1D}
      onTogglePinStrip1D={onTogglePinStrip1D}
      onClearPinnedHighlight={onClearPinnedHighlight}
      onRunSolve1D={onRunSolve1D}
      onQuickExportExcel1D={onQuickExportExcel1D}
    />
  );
});
