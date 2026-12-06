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
    getPointerPosition() {
      return null;
    }
    getIntersection() {
      return null;
    }
  }

  return { MockKonvaNode, MockLayer, MockStage };
});

type MockKonvaNode = InstanceType<typeof MockKonvaNode>;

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

import { mountWorkbenchStage } from '../canvasStageMount';
import { renderPiecesLayer } from '../canvasPiecesLayer';
import { createCameraController } from '../canvasCamera';
import type { BoardCanvasLiveProps, BoardCanvasRefs } from '../canvasKonvaHelpers';

function createHarness() {
  const host: any = {
    clientWidth: 1000,
    clientHeight: 800,
    style: { cursor: '' },
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 1000, height: 800 }),
    addEventListener: () => {},
    removeEventListener: () => {}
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
    rafDragMoveIdRef: { current: null },
    hatchCacheRef: { current: {} },
    measureLineRef: { current: null },
    defectDraftRef: { current: null },
    pieceNodeMapRef: { current: [] },
    batchTemplateCacheRef: { current: new Map() },
    batchRenderActiveRef: { current: false }
  };

  const propsRef: { current: BoardCanvasLiveProps } = {
    current: {
      rollTitle: 'ROLL-RAF',
      rollWidthMm: 1600,
      rollLengthMm: 3000,
      occupiedLengthMm: 800,
      trimStartMm: 0,
      trimEdgesMm: null,
      pieceGapMm: 0,
      defects: [],
      demands: [],
      placedPieces: [
        {
          id: 'P-1',
          index: 0,
          demandId: 1,
          demandKey: 'D-1',
          name: '测试片A',
          x: 100,
          y: 100,
          width: 300,
          height: 400,
          shape: { type: 'RECTANGLE', width: 300, height: 400 }
        }
      ],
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
      tool: 'move',
      renderStyle: 'filled',
      showGrid: false,
      showCrosshair: false,
      showDimensions: false,
      showPath: false,
      highlightedDemandKey: null,
      selectedPieceIndex: null,
      darkTheme: false
    }
  };

  return { refs, propsRef };
}

describe('canvasPiecesLayer dragmove rAF 生命周期与过期帧防护', () => {
  let rafQueue: Map<number, FrameRequestCallback>;
  let capturedCallbacks: Array<{ id: number; cb: FrameRequestCallback }>;
  let cancelledIds: number[];
  let nextRafId: number;

  const flushRafQueue = () => {
    const entries = Array.from(rafQueue.entries());
    rafQueue.clear();
    for (const [, cb] of entries) {
      cb(16);
    }
  };

  beforeEach(() => {
    rafQueue = new Map();
    capturedCallbacks = [];
    cancelledIds = [];
    nextRafId = 100;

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
      requestAnimationFrame: vi.fn((cb: FrameRequestCallback) => {
        const id = ++nextRafId;
        rafQueue.set(id, cb);
        capturedCallbacks.push({ id, cb });
        return id;
      }),
      cancelAnimationFrame: vi.fn((id: number) => {
        cancelledIds.push(id);
        rafQueue.delete(id);
      }),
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

  it('重绘层 (renderPiecesLayer) 在 rAF 触发前执行时取消 refs.rafDragMoveIdRef 且不调用 setDragFeedback 或修改 dragGuidesRef', () => {
    const { refs, propsRef } = createHarness();
    const cam = createCameraController(refs, propsRef, () => {});
    const cleanup = mountWorkbenchStage(refs, propsRef, cam);
    const setDragFeedback = vi.fn();

    renderPiecesLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement: () => ({ ok: true, reason: '' }),
      setDragFeedback
    });

    const pcGroup = refs.pieceNodeMapRef.current[0].node as MockKonvaNode;
    pcGroup.emit('dragstart', { cancelBubble: false });
    pcGroup.position({ x: 250, y: 260 });
    pcGroup.emit('dragmove', { cancelBubble: false });

    const scheduledId = refs.rafDragMoveIdRef!.current;
    expect(scheduledId).toBe(101);
    expect(setDragFeedback).not.toHaveBeenCalled();
    expect(refs.dragGuidesRef.current).toBeNull();

    // 在 rAF 帧回调到达前触发层重绘（如 placedPieces 变更）
    propsRef.current = {
      ...propsRef.current,
      placedPieces: [
        { ...propsRef.current.placedPieces[0], x: 120, y: 120 }
      ]
    };
    renderPiecesLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement: () => ({ ok: true, reason: '' }),
      setDragFeedback
    });

    expect(cancelledIds).toContain(101);
    expect(refs.rafDragMoveIdRef!.current).toBeNull();

    flushRafQueue();
    expect(setDragFeedback).not.toHaveBeenCalled();
    expect(refs.dragGuidesRef.current).toBeNull();

    cleanup();
  });

  it('卸载舞台 (unmount) 取消 refs.rafDragMoveIdRef，即使强制触发过期 rAF 回调也不调用 setDragFeedback 或修改 dragGuidesRef', () => {
    const { refs, propsRef } = createHarness();
    const cam = createCameraController(refs, propsRef, () => {});
    const cleanup = mountWorkbenchStage(refs, propsRef, cam);
    const setDragFeedback = vi.fn();

    renderPiecesLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement: () => ({ ok: true, reason: '' }),
      setDragFeedback
    });

    const pcGroup = refs.pieceNodeMapRef.current[0].node as MockKonvaNode;
    pcGroup.emit('dragstart', { cancelBubble: false });
    pcGroup.position({ x: 320, y: 340 });
    pcGroup.emit('dragmove', { cancelBubble: false });

    const pendingId = refs.rafDragMoveIdRef!.current;
    expect(pendingId).toBe(101);
    const staleEntry = capturedCallbacks.find((c) => c.id === pendingId)!;
    expect(staleEntry).toBeDefined();

    // 卸载画布
    cleanup();
    expect(cancelledIds).toContain(101);
    expect(refs.rafDragMoveIdRef!.current).toBeNull();
    expect(refs.stageRef.current).toBeNull();

    // 1. 常规帧队列刷新不触发
    flushRafQueue();
    expect(setDragFeedback).not.toHaveBeenCalled();
    expect(refs.dragGuidesRef.current).toBeNull();

    // 2. 即使极端竞态下过期帧回调被强行执行，也不得调用 setDragFeedback 或污染 dragGuidesRef
    staleEntry.cb(32);
    expect(setDragFeedback).not.toHaveBeenCalled();
    expect(refs.dragGuidesRef.current).toBeNull();
  });

  it('dragend 在 rAF 触发前结束拖拽时取消待执行帧并只清空反馈，后续不再产生过期高亮', () => {
    const { refs, propsRef } = createHarness();
    const cam = createCameraController(refs, propsRef, () => {});
    const cleanup = mountWorkbenchStage(refs, propsRef, cam);
    const setDragFeedback = vi.fn();

    renderPiecesLayer({
      refs,
      propsRef,
      cam,
      validateRollPlacement: () => ({ ok: true, reason: '' }),
      setDragFeedback
    });

    const pcGroup = refs.pieceNodeMapRef.current[0].node as MockKonvaNode;
    pcGroup.emit('dragstart', { cancelBubble: false });
    pcGroup.position({ x: 240, y: 240 });
    pcGroup.emit('dragmove', { cancelBubble: false });
    expect(refs.rafDragMoveIdRef!.current).toBe(101);

    pcGroup.emit('dragend', { cancelBubble: false });
    expect(cancelledIds).toContain(101);
    expect(refs.rafDragMoveIdRef!.current).toBeNull();
    expect(setDragFeedback).toHaveBeenCalledTimes(1);
    expect(setDragFeedback).toHaveBeenLastCalledWith(null);

    setDragFeedback.mockClear();
    flushRafQueue();
    expect(setDragFeedback).not.toHaveBeenCalled();
    expect(refs.dragGuidesRef.current).toBeNull();

    cleanup();
  });
});
