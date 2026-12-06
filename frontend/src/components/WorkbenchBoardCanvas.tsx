import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { validateRollPlacement as validateRollPlacementPure } from './canvas/boardPlacementValidation';
import type {
  BoardContextMenuEvent,
  BoardCutLine,
  BoardDefect,
  BoardDemandSpec,
  BoardLeftover,
  BoardPlacedPiece,
  BoardPoint,
  BoardShapeGeometry,
  BoardTrimEdgesMm,
  BoardZone,
  WorkbenchBoardCanvasProps,
  WorkbenchBoardHandle
} from './canvas/canvasTypes';
import type { CameraState } from './canvas/canvasGeometry';
import type { CadSnapResult, DragAlignGuidesResult } from './canvas/canvasSnap';
import {
  isDocumentDarkTheme,
  syncPieceHighlightState,
  type BoardCanvasLiveProps,
  type BoardCanvasRefs,
  type CulledPieceEntry,
  type DragFeedbackState,
  type HatchCache,
  type PieceNodeMapEntry,
  type ValidateRollPlacementFn
} from './canvas/canvasKonvaHelpers';
import { renderOverlay, updateFeedLineVisual } from './canvas/canvasDynamicOverlay';
import { createCameraController } from './canvas/canvasCamera';
import { mountWorkbenchStage } from './canvas/canvasStageMount';
import { attachWorkbenchKeyboard } from './canvas/canvasKeyboard';
import { renderBaseLayer } from './canvas/canvasBaseLayer';
import { renderPiecesLayer } from './canvas/canvasPiecesLayer';
import { renderToolpathLayer } from './canvas/canvasToolpathLayer';
import { ZoomMinusIcon, ZoomPlusIcon } from './ui/LayoutIcons';

export type {
  BoardPoint,
  BoardShapeGeometry,
  BoardTrimEdgesMm,
  BoardDemandSpec,
  BoardPlacedPiece,
  BoardLeftover,
  BoardDefect,
  BoardZone,
  BoardCutLine,
  BoardContextMenuEvent,
  WorkbenchBoardHandle,
  WorkbenchBoardCanvasProps
};

export const WorkbenchBoardCanvas: React.FC<WorkbenchBoardCanvasProps> = React.memo(({
  rollTitle,
  rollWidthMm,
  rollLengthMm,
  occupiedLengthMm,
  trimStartMm,
  trimEdgesMm = null,
  pieceGapMm,
  defects,
  demands,
  placedPieces,
  leftovers = [],
  cuts = [],
  zones = [],
  rollShape = null,
  feedPositionMm = null,
  selectedDefectId = null,
  selectedLeftoverId = null,
  simCutStep = null,
  startCorner = 'left-top',
  showStaging = true,
  interactivePieces = true,
  vertical = true,
  tool = 'pan',
  renderStyle = 'filled',
  showGrid = true,
  showCrosshair = true,
  showDimensions,
  showPath,
  highlightedDemandKey,
  selectedPieceIndex,
  ariaLabel = '二维交互排料工作台画布',
  onToggleTool,
  onToggleRenderStyle,
  onDropStagingPiece,
  onMovePlacedPiece,
  onNudgePlacedPiece,
  onRotatePlacedPiece,
  onRemovePlacedPiece,
  onUndo,
  onRedo,
  onSelectLeftover,
  onHoverDemandKey,
  onSelectPiece,
  onCursorMove,
  onCollisionNotice,
  onInteract,
  onContextInspect,
  onContextMenu,
  onDefectSelect,
  onDefectDraw,
  onDefectEdit,
  boardRef
}) => {
  const hostRef = useRef<HTMLDivElement | null>(null);
  const gridCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const rulerCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const [dragFeedback, setDragFeedback] = useState<DragFeedbackState | null>(null);
  const dragFeedbackRef = useRef<DragFeedbackState | null>(null);
  const pendingDragFeedbackRef = useRef<DragFeedbackState | null | undefined>(undefined);
  const rafFeedbackIdRef = useRef<number | null>(null);
  const [zoomPct, setZoomPct] = useState<number>(100);
  const [darkTheme, setDarkTheme] = useState<boolean>(() => isDocumentDarkTheme());

  const scheduleDragFeedback = useCallback((next: DragFeedbackState | null) => {
    const isSame = (a: DragFeedbackState | null, b: DragFeedbackState | null) =>
      a === b || (a != null && b != null && a.tone === b.tone && a.text === b.text);

    if (next === null) {
      if (rafFeedbackIdRef.current != null) {
        window.cancelAnimationFrame(rafFeedbackIdRef.current);
        rafFeedbackIdRef.current = null;
      }
      pendingDragFeedbackRef.current = undefined;
      if (!isSame(dragFeedbackRef.current, null)) {
        dragFeedbackRef.current = null;
        setDragFeedback(null);
      }
      return;
    }

    pendingDragFeedbackRef.current = next;
    if (rafFeedbackIdRef.current != null) return;
    rafFeedbackIdRef.current = window.requestAnimationFrame(() => {
      rafFeedbackIdRef.current = null;
      const pending = pendingDragFeedbackRef.current;
      pendingDragFeedbackRef.current = undefined;
      if (pending === undefined) return;
      if (!isSame(dragFeedbackRef.current, pending)) {
        dragFeedbackRef.current = pending;
        setDragFeedback(pending);
      }
    });
  }, []);

  useEffect(() => {
    return () => {
      if (rafFeedbackIdRef.current != null) {
        window.cancelAnimationFrame(rafFeedbackIdRef.current);
        rafFeedbackIdRef.current = null;
      }
    };
  }, []);

  useEffect(() => {
    if (typeof document === 'undefined' || typeof MutationObserver === 'undefined') return;
    const root = document.documentElement;
    const observer = new MutationObserver(() => {
      setDarkTheme(root.dataset.theme === 'dark');
    });
    observer.observe(root, { attributes: true, attributeFilter: ['data-theme'] });
    return () => observer.disconnect();
  }, []);

  const stageRef = useRef<any>(null);
  const baseLayerRef = useRef<any>(null);
  const piecesLayerRef = useRef<any>(null);
  const toolpathLayerRef = useRef<any>(null);
  const dynamicLayerRef = useRef<any>(null);

  const worldGroupsRef = useRef<any[]>([]);
  const rollGroupsRef = useRef<any[]>([]);
  const stagingGroupRef = useRef<any>(null);
  const baseRollGroupRef = useRef<any>(null);
  const rollSheetRef = useRef<any>(null);
  const piecesRollGroupRef = useRef<any>(null);
  const toolpathRollGroupRef = useRef<any>(null);
  const dynamicRollGroupRef = useRef<any>(null);

  const feedNodesRef = useRef<{
    group: any;
    line: any;
    tagBg: any;
    tagText: any;
  } | null>(null);
  const overlayGroupRef = useRef<any>(null);

  const baseScaleNodesRef = useRef<(() => void)[]>([]);
  const piecesScaleNodesRef = useRef<(() => void)[]>([]);
  const toolpathScaleNodesRef = useRef<(() => void)[]>([]);
  const culledPiecesRef = useRef<CulledPieceEntry[]>([]);

  const lastBaseSigRef = useRef<string>('');
  const lastPiecesSigRef = useRef<string>('');

  const camRef = useRef<CameraState>({
    x: 40,
    y: 40,
    scale: 0.25,
    fitScale: 0.25
  });
  const rollOffsetRef = useRef<BoardPoint>({ x: 0, y: 0 });
  const cursorLocalRef = useRef<BoardPoint | null>(null);
  const cursorStageRef = useRef<BoardPoint | null>(null);
  const snapHintRef = useRef<CadSnapResult | null>(null);
  const dragGuidesRef = useRef<DragAlignGuidesResult | null>(null);
  const stagingOffsetsRef = useRef<Map<string, BoardPoint>>(new Map());
  const stagingBoundsRef = useRef<{ x: number; y: number; width: number; height: number }>({
    x: 0,
    y: 0,
    width: 1500,
    height: 3000
  });
  const didInitialFitRef = useRef<boolean>(false);
  const lastFitSigRef = useRef<string>('');
  const rafCamIdRef = useRef<number | null>(null);
  const rafRulerIdRef = useRef<number | null>(null);
  const rafDragMoveIdRef = useRef<number | null>(null);
  const hatchCacheRef = useRef<HatchCache>({});
  const measureLineRef = useRef<{ p1: BoardPoint; p2: BoardPoint } | null>(null);
  const defectDraftRef = useRef<{ p1: BoardPoint; p2: BoardPoint } | null>(null);
  const pieceNodeMapRef = useRef<PieceNodeMapEntry[]>([]);
  const batchTemplateCacheRef = useRef<Map<string, any>>(new Map());
  const batchRenderActiveRef = useRef<boolean>(false);

  const refs: BoardCanvasRefs = {
    hostRef,
    gridCanvasRef,
    rulerCanvasRef,
    stageRef,
    baseLayerRef,
    piecesLayerRef,
    toolpathLayerRef,
    dynamicLayerRef,
    worldGroupsRef,
    rollGroupsRef,
    stagingGroupRef,
    baseRollGroupRef,
    rollSheetRef,
    piecesRollGroupRef,
    toolpathRollGroupRef,
    dynamicRollGroupRef,
    feedNodesRef,
    overlayGroupRef,
    baseScaleNodesRef,
    piecesScaleNodesRef,
    toolpathScaleNodesRef,
    culledPiecesRef,
    lastBaseSigRef,
    lastPiecesSigRef,
    camRef,
    rollOffsetRef,
    cursorLocalRef,
    cursorStageRef,
    snapHintRef,
    dragGuidesRef,
    stagingOffsetsRef,
    stagingBoundsRef,
    didInitialFitRef,
    lastFitSigRef,
    rafCamIdRef,
    rafRulerIdRef,
    rafDragMoveIdRef,
    hatchCacheRef,
    measureLineRef,
    defectDraftRef,
    pieceNodeMapRef,
    batchTemplateCacheRef,
    batchRenderActiveRef
  };

  const liveProps: BoardCanvasLiveProps = {
    rollTitle,
    rollWidthMm,
    rollLengthMm,
    occupiedLengthMm,
    trimStartMm,
    trimEdgesMm,
    pieceGapMm,
    defects,
    demands,
    placedPieces,
    leftovers,
    cuts,
    zones,
    rollShape,
    feedPositionMm,
    selectedDefectId,
    selectedLeftoverId,
    simCutStep,
    startCorner,
    showStaging,
    interactivePieces,
    vertical,
    tool,
    renderStyle,
    showGrid,
    showCrosshair,
    showDimensions,
    showPath,
    highlightedDemandKey,
    selectedPieceIndex,
    darkTheme,
    onToggleTool,
    onToggleRenderStyle,
    onDropStagingPiece,
    onMovePlacedPiece,
    onNudgePlacedPiece,
    onRotatePlacedPiece,
    onRemovePlacedPiece,
    onUndo,
    onRedo,
    onSelectLeftover,
    onHoverDemandKey,
    onSelectPiece,
    onCursorMove,
    onCollisionNotice,
    onInteract,
    onContextInspect,
    onContextMenu,
    onDefectSelect,
    onDefectDraw,
    onDefectEdit
  };

  const propsRef = useRef<BoardCanvasLiveProps>(liveProps);
  propsRef.current = liveProps;

  const cam = useMemo(() => createCameraController(refs, propsRef, setZoomPct), []);

  const validateRollPlacement: ValidateRollPlacementFn = (
    shape,
    w,
    h,
    localX,
    localY,
    ignorePieceIndex
  ) => {
    const p = propsRef.current;
    return validateRollPlacementPure({
      shape,
      w,
      h,
      localX,
      localY,
      ignorePieceIndex,
      rollWidthMm: p.rollWidthMm,
      rollLengthMm: p.rollLengthMm,
      trimStartMm: p.trimStartMm,
      trimEdgesMm: p.trimEdgesMm,
      pieceGapMm: p.pieceGapMm,
      defects: p.defects,
      placedPieces: p.placedPieces
    });
  };

  useEffect(() => {
    if (!boardRef) return;
    boardRef.current = {
      fit: cam.fitView,
      zoom: (f: number) => cam.zoomBy(f),
      resetRollOffset: cam.resetRollOffset,
      focusRange: cam.focusRange,
      followPosition: cam.followPosition,
      clearMeasure: cam.clearMeasure
    };
    return () => {
      if (boardRef) boardRef.current = null;
    };
  }, [boardRef, cam]);

  // 1. 仅挂载一次 Konva Stage 与四层 Layer
  useEffect(() => mountWorkbenchStage(refs, propsRef, cam), [cam]);

  // 同步工具光标与整卷拖动手柄开关
  useEffect(() => {
    const rollGroup = baseRollGroupRef.current;
    const host = hostRef.current;
    if (rollGroup) {
      rollGroup.draggable(tool === 'pan');
    }
    if (host) {
      host.style.cursor = tool === 'defect' || tool === 'measure' ? 'crosshair' : '';
    }
    if (tool !== 'measure' && (measureLineRef.current || snapHintRef.current)) {
      measureLineRef.current = null;
      snapHintRef.current = null;
      renderOverlay(refs, propsRef);
    }
    cam.scheduleRulerDraw();
  }, [tool, cam]);

  // 键盘快捷键
  useEffect(() => attachWorkbenchKeyboard(propsRef), []);

  // LAYER 1: 静态材料底图 + 左侧待排区
  useEffect(() => {
    renderBaseLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement,
      setDragFeedback: scheduleDragFeedback
    });
  }, [
    rollTitle,
    rollWidthMm,
    rollLengthMm,
    occupiedLengthMm,
    trimStartMm,
    trimEdgesMm,
    demands,
    zones,
    rollShape,
    showStaging,
    showDimensions,
    interactivePieces,
    vertical,
    tool,
    renderStyle,
    darkTheme
  ]);

  // LAYER 2: 裁片 + 疵点 Layer
  useEffect(() => {
    renderPiecesLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement,
      setDragFeedback: scheduleDragFeedback
    });
  }, [
    placedPieces,
    defects,
    selectedDefectId,
    interactivePieces,
    vertical,
    tool,
    renderStyle,
    darkTheme,
    rollWidthMm,
    rollLengthMm,
    trimStartMm,
    pieceGapMm,
    onDefectSelect,
    onDefectEdit
  ]);

  // LAYER 3: 料头与刀路 Layer
  useEffect(() => {
    renderToolpathLayer(refs, propsRef, cam);
  }, [
    leftovers,
    selectedLeftoverId,
    cuts,
    showPath,
    simCutStep,
    startCorner,
    rollWidthMm,
    rollLengthMm,
    occupiedLengthMm,
    vertical
  ]);

  // LAYER 4: 10Hz 验布线原地更新
  useEffect(() => {
    updateFeedLineVisual(refs, propsRef, true);
  }, [feedPositionMm, rollWidthMm, rollLengthMm, vertical]);

  // 尺寸标尺、自适应世界网格或暗色主题/准星切换时重绘
  useEffect(() => {
    cam.drawGridNow();
    cam.drawRulersNow();
  }, [showGrid, showDimensions, showCrosshair, darkTheme, vertical, rollWidthMm, rollLengthMm, cam]);

  // 轻量级高亮与选中视觉切换
  useEffect(() => {
    syncPieceHighlightState(refs, selectedPieceIndex, highlightedDemandKey, darkTheme);
  }, [highlightedDemandKey, selectedPieceIndex, placedPieces, demands, darkTheme, renderStyle]);

  return (
    <div className="wb-board-stage" aria-label={ariaLabel}>
      <canvas
        ref={gridCanvasRef}
        className="wb-board-grid-canvas"
        aria-hidden="true"
      />
      <div ref={hostRef} className="wb-board-konva-host" tabIndex={0} />
      <canvas
        ref={rulerCanvasRef}
        className="wb-board-ruler-canvas"
        aria-hidden="true"
      />
      {dragFeedback && (
        <div className={`wb-board-feedback is-${dragFeedback.tone}`} role="status">
          {dragFeedback.text}
        </div>
      )}
      <div className="wb-board-zoom-pill num" role="group" aria-label="画布缩放控制">
        <button
          type="button"
          className="wb-zoom-step"
          aria-label="缩小画布"
          title="缩小画布"
          onClick={() => cam.zoomBy(1 / 1.25)}
        >
          <ZoomMinusIcon />
        </button>
        <button
          type="button"
          className="wb-zoom-pct"
          title="点击平滑居中适配画布"
          onClick={() => cam.fitView()}
        >
          {zoomPct}%
        </button>
        <button
          type="button"
          className="wb-zoom-step"
          aria-label="放大画布"
          title="放大画布"
          onClick={() => cam.zoomBy(1.25)}
        >
          <ZoomPlusIcon />
        </button>
      </div>
    </div>
  );
});
