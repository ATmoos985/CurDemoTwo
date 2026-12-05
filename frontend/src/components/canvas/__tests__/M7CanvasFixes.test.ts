import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const { MockKonvaNode, MockLayer, MockStage } = vi.hoisted(() => {
  class MockKonvaNode {
    attrs: Record<string, any>;
    children: MockKonvaNode[] = [];
    handlers = new Map<string, Array<(e?: any) => void>>();
    private _visible = true;
    private _x = 0;
    private _y = 0;
    private _width = 0;
    private _height = 0;
    private _rotation = 0;
    private _scale = { x: 1, y: 1 };
    private _draggable = false;

    constructor(attrs: Record<string, any> = {}) {
      this.attrs = { ...attrs };
      if (typeof attrs.x === 'number') this._x = attrs.x;
      if (typeof attrs.y === 'number') this._y = attrs.y;
      if (typeof attrs.width === 'number') this._width = attrs.width;
      if (typeof attrs.height === 'number') this._height = attrs.height;
      if (typeof attrs.rotation === 'number') this._rotation = attrs.rotation;
      if (typeof attrs.visible === 'boolean') this._visible = attrs.visible;
      if (typeof attrs.draggable === 'boolean') this._draggable = attrs.draggable;
    }

    add(...nodes: MockKonvaNode[]) {
      this.children.push(...nodes);
      return this;
    }
    destroyChildren() {
      this.children = [];
    }
    hasChildren() {
      return this.children.length > 0;
    }
    destroy() {
      this.children = [];
      this.handlers.clear();
    }
    on(evNames: string, fn: (e?: any) => void) {
      for (const ev of evNames.split(/\s+/).filter(Boolean)) {
        const list = this.handlers.get(ev) ?? [];
        list.push(fn);
        this.handlers.set(ev, list);
      }
    }
    emit(ev: string, payload?: any) {
      for (const fn of this.handlers.get(ev) ?? []) {
        fn(payload);
      }
    }
    position(pos?: { x: number; y: number }) {
      if (pos) {
        this._x = pos.x;
        this._y = pos.y;
        return this;
      }
      return { x: this._x, y: this._y };
    }
    x(val?: number) {
      if (typeof val === 'number') {
        this._x = val;
        return this;
      }
      return this._x;
    }
    y(val?: number) {
      if (typeof val === 'number') {
        this._y = val;
        return this;
      }
      return this._y;
    }
    width(val?: number) {
      if (typeof val === 'number') {
        this._width = val;
        return this;
      }
      return this._width || this.attrs.width || 40;
    }
    height(val?: number) {
      if (typeof val === 'number') {
        this._height = val;
        return this;
      }
      return this._height || this.attrs.height || 20;
    }
    size(sz?: { width: number; height: number }) {
      if (sz) {
        this._width = sz.width;
        this._height = sz.height;
        return this;
      }
      return { width: this._width, height: this._height };
    }
    rotation(deg?: number) {
      if (typeof deg === 'number') {
        this._rotation = deg;
        return this;
      }
      return this._rotation;
    }
    scale(sc?: { x: number; y: number }) {
      if (sc) {
        this._scale = sc;
        return this;
      }
      return this._scale;
    }
    visible(v?: boolean) {
      if (typeof v === 'boolean') {
        this._visible = v;
        return this;
      }
      return this._visible;
    }
    draggable(v?: boolean) {
      if (typeof v === 'boolean') {
        this._draggable = v;
        return this;
      }
      return this._draggable;
    }
    moveToTop() {}
    points(_pts?: number[]) {}
    text(t?: string) {
      if (t !== undefined) {
        this.attrs.text = t;
        return this;
      }
      return this.attrs.text ?? '';
    }
    fontSize(_f?: number) {}
    cornerRadius(_r?: number) {}
    offsetX(_v?: number) {}
    offsetY(_v?: number) {}
    stroke(_s?: string) {}
    strokeWidth(_w?: number) {}
    shadowEnabled(_v?: boolean) {}
    shadowColor(_c?: string) {}
    shadowBlur(_b?: number) {}
    dash(_d?: number[]) {}
    getAbsoluteTransform() {
      return {
        copy: () => ({
          invert: () => ({
            point: (pt: { x: number; y: number }) => pt
          })
        })
      };
    }
  }

  class MockLayer extends MockKonvaNode {
    batchDrawCount = 0;
    batchDraw() {
      this.batchDrawCount += 1;
    }
  }

  class MockStage extends MockKonvaNode {
    pointerPos: { x: number; y: number } | null = null;
    intersectionNode: any = null;
    getPointerPosition() {
      return this.pointerPos;
    }
    getIntersection() {
      return this.intersectionNode;
    }
  }

  return { MockKonvaNode, MockLayer, MockStage };
});

type MockKonvaNode = InstanceType<typeof MockKonvaNode>;
type MockLayer = InstanceType<typeof MockLayer>;
type MockStage = InstanceType<typeof MockStage>;

vi.mock('../../../vendor/konva', () => ({
  default: {
    Stage: MockStage,
    Layer: MockLayer,
    Group: MockKonvaNode,
    Rect: MockKonvaNode,
    Line: MockKonvaNode,
    Circle: MockKonvaNode,
    Text: MockKonvaNode,
    Shape: MockKonvaNode
  }
}));

import {
  buildBatchPieceScene,
  MAX_BATCH_TEMPLATE_CACHE,
  type Path2DLike
} from '../canvasBatchPieces';
import {
  rollLocalToStagingWorldPos,
  stagingWorldToRollLocalPos
} from '../canvasGeometry';
import { renderBaseLayer } from '../canvasBaseLayer';
import { mountWorkbenchStage } from '../canvasStageMount';
import { renderStagingArea } from '../canvasStagingArea';
import { renderOverlay } from '../canvasDynamicOverlay';
import { createCameraController } from '../canvasCamera';
import { renderToolpathLayer } from '../canvasToolpathLayer';
import type { BoardCanvasLiveProps, BoardCanvasRefs } from '../canvasKonvaHelpers';
import type { BoardPlacedPiece } from '../canvasTypes';

function makeBatchPieces(count = 300): BoardPlacedPiece[] {
  const pieces: BoardPlacedPiece[] = [];
  for (let i = 0; i < count; i++) {
    const col = i % 10;
    const row = Math.floor(i / 10);
    pieces.push({
      id: `P-${i + 1}`,
      index: i,
      demandId: (i % 5) + 1,
      demandKey: `D-${(i % 5) + 1}`,
      name: `件-${i + 1}`,
      x: 50 + col * 100,
      y: 50 + row * 100,
      width: 80,
      height: 80,
      shape: { type: 'RECTANGLE', width: 80, height: 80 }
    });
  }
  return pieces;
}

function createHarness(overrides: Partial<BoardCanvasLiveProps> = {}) {
  const hostListeners = new Map<string, Array<(e: any) => void>>();
  const host: any = {
    clientWidth: 1000,
    clientHeight: 800,
    style: { cursor: '' },
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 1000, height: 800 }),
    addEventListener: (ev: string, fn: (e: any) => void) => {
      const list = hostListeners.get(ev) ?? [];
      list.push(fn);
      hostListeners.set(ev, list);
    },
    removeEventListener: (ev: string, fn: (e: any) => void) => {
      const list = hostListeners.get(ev) ?? [];
      hostListeners.set(
        ev,
        list.filter((f) => f !== fn)
      );
    },
    emit: (ev: string, e: any) => {
      for (const fn of hostListeners.get(ev) ?? []) fn(e);
    }
  };

  const refs: BoardCanvasRefs = {
    hostRef: { current: host },
    gridCanvasRef: { current: null },
    rulerCanvasRef: { current: null },
    stageRef: { current: null },
    baseLayerRef: { current: null },
    piecesLayerRef: { current: null },
    toolpathLayerRef: { current: null },
    dynamicLayerRef: { current: null },
    worldGroupsRef: { current: [] },
    rollGroupsRef: { current: [] },
    stagingGroupRef: { current: null },
    baseRollGroupRef: { current: null },
    rollSheetRef: { current: null },
    piecesRollGroupRef: { current: null },
    toolpathRollGroupRef: { current: null },
    dynamicRollGroupRef: { current: null },
    feedNodesRef: { current: null },
    overlayGroupRef: { current: null },
    baseScaleNodesRef: { current: [] },
    piecesScaleNodesRef: { current: [] },
    toolpathScaleNodesRef: { current: [] },
    culledPiecesRef: { current: [] },
    lastBaseSigRef: { current: '' },
    lastPiecesSigRef: { current: '' },
    camRef: { current: { x: 0, y: 0, scale: 1, fitScale: 1 } },
    rollOffsetRef: { current: { x: 0, y: 0 } },
    cursorLocalRef: { current: null },
    cursorStageRef: { current: null },
    snapHintRef: { current: null },
    dragGuidesRef: { current: null },
    stagingOffsetsRef: { current: new Map() },
    stagingBoundsRef: { current: { x: 0, y: 0, width: 1500, height: 3000 } },
    didInitialFitRef: { current: false },
    lastFitSigRef: { current: '' },
    rafCamIdRef: { current: null },
    rafRulerIdRef: { current: null },
    hatchCacheRef: { current: {} },
    measureLineRef: { current: null },
    defectDraftRef: { current: null },
    pieceNodeMapRef: { current: [] },
    batchTemplateCacheRef: { current: new Map() },
    batchRenderActiveRef: { current: false }
  };

  const propsRef: { current: BoardCanvasLiveProps } = {
    current: {
      rollTitle: 'ROLL-1',
      rollWidthMm: 1600,
      rollLengthMm: 4000,
      occupiedLengthMm: 1000,
      trimStartMm: 0,
      trimEdgesMm: null,
      pieceGapMm: 0,
      defects: [],
      demands: [],
      placedPieces: [],
      leftovers: [],
      cuts: [],
      zones: [],
      rollShape: null,
      feedPositionMm: null,
      selectedDefectId: null,
      selectedLeftoverId: null,
      simCutStep: null,
      startCorner: 'left-top',
      showStaging: false,
      interactivePieces: true,
      vertical: true,
      tool: 'pan',
      renderStyle: 'filled',
      showGrid: false,
      showCrosshair: false,
      showDimensions: false,
      showPath: false,
      highlightedDemandKey: null,
      selectedPieceIndex: null,
      darkTheme: false,
      ...overrides
    }
  };

  return { host, refs, propsRef };
}

describe('M7 画布修复：FE-B3 批量点击穿透、FE-B4 横排吸附与 FE-P3 帧率/缓存优化', () => {
  beforeEach(() => {
    vi.stubGlobal('document', {
      createElement: () => ({
        width: 10,
        height: 10,
        getContext: () => ({
          fillStyle: '',
          strokeStyle: '',
          lineWidth: 1,
          fillRect: () => {},
          beginPath: () => {},
          moveTo: () => {},
          lineTo: () => {},
          stroke: () => {}
        })
      })
    });
    vi.stubGlobal('window', {
      addEventListener: () => {},
      removeEventListener: () => {},
      requestAnimationFrame: (cb: FrameRequestCallback) => {
        cb(0);
        return 1;
      },
      cancelAnimationFrame: () => {},
      matchMedia: () => ({ matches: true })
    });
    vi.stubGlobal(
      'ResizeObserver',
      class {
        observe() {}
        disconnect() {}
      }
    );
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('FE-B3: >=300 件批量模式下命中 rollSheet 上的裁片时，click 与 contextmenu 正确选中裁片而非被 rollSheet 拦截清空', () => {
    const pieces = makeBatchPieces(300);
    const onSelectPiece = vi.fn();
    const onSelectLeftover = vi.fn();
    const onContextMenu = vi.fn();
    const { refs, propsRef } = createHarness({
      placedPieces: pieces,
      onSelectPiece,
      onSelectLeftover,
      onContextMenu
    });

    const cam = createCameraController(refs, propsRef, () => {});
    const cleanup = mountWorkbenchStage(refs, propsRef, cam);
    renderBaseLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement: () => ({ ok: true, reason: '' }),
      setDragFeedback: () => {}
    });

    const stage = refs.stageRef.current as MockStage;
    const rollSheet = refs.rollSheetRef?.current as MockKonvaNode;
    expect(rollSheet).toBeTruthy();

    // 模拟点击落在 rollSheet 上的第 0 件裁片 (x=50..130, y=50..130)
    stage.intersectionNode = rollSheet;
    stage.pointerPos = { x: 75, y: 75 };

    const clickEvt = { cancelBubble: false };
    rollSheet.emit('click', clickEvt);
    // rollSheet 不得截断冒泡，也不得误调用 onSelectPiece(null)
    expect(clickEvt.cancelBubble).toBe(false);
    expect(onSelectPiece).not.toHaveBeenCalledWith(null);

    // 冒泡到 stage.on('click') 时正确命中第 0 件
    stage.emit('click');
    expect(onSelectPiece).toHaveBeenCalledWith(0);

    // 右键命中第 11 件 (col=1, row=1 -> x=150..230, y=150..230)
    onSelectPiece.mockClear();
    onContextMenu.mockClear();
    stage.pointerPos = { x: 180, y: 180 };
    const ctxEvt = {
      cancelBubble: false,
      evt: { clientX: 300, clientY: 400, preventDefault: vi.fn() }
    };
    rollSheet.emit('contextmenu', ctxEvt);
    expect(ctxEvt.cancelBubble).toBe(false);
    expect(onContextMenu).not.toHaveBeenCalledWith(expect.objectContaining({ kind: 'empty' }));

    stage.emit('contextmenu', ctxEvt);
    expect(onSelectPiece).toHaveBeenCalledWith(11);
    expect(onContextMenu).toHaveBeenCalledWith(
      expect.objectContaining({ kind: 'piece', pieceIndex: 11, clientX: 300, clientY: 400 })
    );

    // 点击 rollSheet 空白处 (x=10, y=10) 回退为空白清空选中 / empty 菜单
    onSelectPiece.mockClear();
    onContextMenu.mockClear();
    stage.pointerPos = { x: 10, y: 10 };
    const blankClick = { cancelBubble: false };
    rollSheet.emit('click', blankClick);
    expect(blankClick.cancelBubble).toBe(true);
    expect(onSelectPiece).toHaveBeenCalledWith(null);

    const blankCtx = {
      cancelBubble: false,
      evt: { clientX: 120, clientY: 130, preventDefault: vi.fn() }
    };
    rollSheet.emit('contextmenu', blankCtx);
    expect(blankCtx.cancelBubble).toBe(true);
    expect(onContextMenu).toHaveBeenCalledWith(
      expect.objectContaining({ kind: 'empty', localX: 10, localY: 10 })
    );

    cleanup();
  });

  it('FE-B4: rollLocalToStagingWorldPos 与 stagingWorldToRollLocalPos 在横排模式 (!vertical) 精确可逆，且 dragmove/dragend 正确吸附落位', () => {
    const ro = { x: 120, y: 800 };
    const cases = [
      { localX: 150, localY: 420, w: 300, h: 180, vertical: true },
      { localX: 150, localY: 420, w: 300, h: 180, vertical: false },
      { localX: 0, localY: 0, w: 240, h: 120, vertical: false }
    ];
    for (const c of cases) {
      const world = rollLocalToStagingWorldPos(c.localX, c.localY, c.w, c.h, ro, c.vertical);
      const back = stagingWorldToRollLocalPos(world.x, world.y, c.w, c.h, ro, c.vertical);
      expect(back.x).toBeCloseTo(c.localX, 6);
      expect(back.y).toBeCloseTo(c.localY, 6);
    }

    const onDropStagingPiece = vi.fn();
    const { host, refs, propsRef } = createHarness({
      vertical: false,
      showStaging: true,
      rollWidthMm: 1500,
      rollLengthMm: 3000,
      trimStartMm: 0,
      demands: [
        {
          key: 'DEM-1',
          demandId: 1,
          name: '横排件',
          width: 300,
          length: 200,
          remainingQty: 1,
          totalQty: 1
        }
      ],
      onDropStagingPiece
    });
    refs.rollOffsetRef.current = { x: 0, y: 1500 };
    const stagingGroup = new MockKonvaNode();
    refs.baseLayerRef.current = new MockLayer();

    renderStagingArea({
      refs,
      propsRef,
      host,
      stagingGroup,
      getRollWorldRect: () => ({ x: 0, y: 0, width: 3000, height: 1500 }),
      validateRollPlacement: () => ({ ok: true, reason: '' }),
      setDragFeedback: () => {}
    });

    const pieceEntry = refs.pieceNodeMapRef.current[0];
    expect(pieceEntry).toBeTruthy();
    const pieceGroup = pieceEntry.node as MockKonvaNode;

    // 拖到靠近母卷局部坐标 (4, 5) 处（在吸附半径内，应吸附到 (0, 0)）
    const nearWorld = rollLocalToStagingWorldPos(4, 5, 300, 200, refs.rollOffsetRef.current, false);
    pieceGroup.position(nearWorld);
    pieceGroup.emit('dragmove', { cancelBubble: false });

    const expectedSnappedWorld = rollLocalToStagingWorldPos(
      0,
      0,
      300,
      200,
      refs.rollOffsetRef.current,
      false
    );
    expect(pieceGroup.x()).toBeCloseTo(expectedSnappedWorld.x, 4);
    expect(pieceGroup.y()).toBeCloseTo(expectedSnappedWorld.y, 4);

    pieceGroup.emit('dragend', { cancelBubble: false });
    expect(onDropStagingPiece).toHaveBeenCalledWith('DEM-1', 0, 0);
  });

  it('FE-P3: 空覆盖层跳过 destroyChildren/batchDraw，空 toolpathLayer 跳过重绘，batchTemplateCacheRef 严格 512 上限 LRU 淘汰', () => {
    const { refs, propsRef } = createHarness();
    const cam = createCameraController(refs, propsRef, () => {});
    const cleanup = mountWorkbenchStage(refs, propsRef, cam);

    const dynLayer = refs.dynamicLayerRef.current as MockLayer;
    const tpLayer = refs.toolpathLayerRef.current as MockLayer;
    const overlay = refs.overlayGroupRef.current as MockKonvaNode;
    const destroySpy = vi.spyOn(overlay, 'destroyChildren');

    // 初始空覆盖层不触发任何 destroyChildren 或 batchDraw
    const drewEmpty = renderOverlay(refs, propsRef);
    expect(drewEmpty).toBe(false);
    expect(destroySpy).not.toHaveBeenCalled();
    expect(dynLayer.batchDrawCount).toBe(0);

    // toolpathLayer 为空时不调用 batchDraw
    renderToolpathLayer(refs, propsRef, cam);
    expect(tpLayer.batchDrawCount).toBe(0);

    // applyCameraImmediate 在空 overlay / 空 toolpath 下不重绘 dynamicLayer 和 toolpathLayer
    cam.applyCameraImmediate();
    expect(dynLayer.batchDrawCount).toBe(0);
    expect(tpLayer.batchDrawCount).toBe(0);

    // 写入一次测距线再清除：清除时重绘 1 次，之后再次空调用直接跳过
    refs.measureLineRef.current = { p1: { x: 0, y: 0 }, p2: { x: 100, y: 100 } };
    expect(renderOverlay(refs, propsRef)).toBe(true);
    expect(dynLayer.batchDrawCount).toBe(1);
    refs.measureLineRef.current = null;
    expect(renderOverlay(refs, propsRef)).toBe(true);
    expect(dynLayer.batchDrawCount).toBe(2);
    expect(renderOverlay(refs, propsRef)).toBe(false);
    expect(dynLayer.batchDrawCount).toBe(2);

    cleanup();

    // 验证 batchTemplateCacheRef 512 LRU 淘汰
    class MockPath2D implements Path2DLike {
      rect() {}
      moveTo() {}
      lineTo() {}
      closePath() {}
    }
    const cache = new Map<string, any>();
    const pieces520: BoardPlacedPiece[] = Array.from({ length: 520 }, (_, i) => ({
      id: `B-${i}`,
      index: i,
      demandId: 1,
      demandKey: 'D-1',
      name: `件-${i}`,
      x: 0,
      y: 0,
      width: 100 + i,
      height: 50,
      shape: { type: 'RECTANGLE', width: 100 + i, height: 50 }
    }));

    expect(MAX_BATCH_TEMPLATE_CACHE).toBe(512);
    buildBatchPieceScene(pieces520.slice(0, 512), cache, MockPath2D);
    expect(cache.size).toBe(512);

    // 访问第一个模板 key，使其刷新为最近使用，接着插入第 513 个模板
    buildBatchPieceScene([pieces520[0], pieces520[512]], cache, MockPath2D);
    expect(cache.size).toBe(512);
    expect(cache.has('R:100x50')).toBe(true);
    expect(cache.has('R:101x50')).toBe(false);
    expect(cache.has('R:612x50')).toBe(true);
  });
});
