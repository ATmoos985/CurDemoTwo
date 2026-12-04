import { describe, expect, it, vi } from 'vitest';
import {
  FAST_BATCH_THRESHOLD,
  buildBatchPieceScene,
  computeRollLocalViewportBounds,
  dispatchBatchPiecePointerAction,
  drawBatchPiecesToContext,
  hitTestBatchPieces,
  shouldUseFastBatch,
  type Path2DLike
} from '../canvasBatchPieces';
import type { BoardPlacedPiece } from '../canvasTypes';

function make3000Pieces(): BoardPlacedPiece[] {
  const pieces: BoardPlacedPiece[] = [];
  const cols = 10;
  for (let i = 0; i < 3000; i++) {
    const col = i % cols;
    const row = Math.floor(i / cols);
    const kind = i % 12;
    const isLShape = kind >= 8;
    const width = isLShape ? 120 : 80 + (kind % 4) * 10;
    const height = isLShape ? 100 : 60 + (kind % 3) * 15;
    pieces.push({
      id: `P-${i + 1}`,
      index: i,
      demandId: (kind % 6) + 1,
      demandKey: `D-${(kind % 6) + 1}`,
      name: `件-${i + 1}`,
      x: col * 150,
      y: row * 130,
      width,
      height,
      gapFill: i % 50 === 0,
      shape: isLShape
        ? {
            type: 'POLYGON',
            width,
            height,
            vertices: [
              { x: 0, y: 0 },
              { x: 120, y: 0 },
              { x: 120, y: 40 },
              { x: 45, y: 40 },
              { x: 45, y: 100 },
              { x: 0, y: 100 }
            ]
          }
        : { type: 'RECTANGLE', width, height }
    });
  }
  return pieces;
}

function createMockCtx() {
  let tx = 0;
  let ty = 0;
  const strokes: string[] = [];
  let fillCount = 0;
  let strokeCount = 0;
  const ctx: any = {
    fillStyle: '',
    strokeStyle: '',
    lineWidth: 1,
    lineJoin: 'miter',
    translate(dx: number, dy: number) {
      tx += dx;
      ty += dy;
    },
    setLineDash() {},
    beginPath() {},
    rect() {},
    moveTo() {},
    lineTo() {},
    closePath() {},
    fill() {
      fillCount += 1;
    },
    stroke() {
      strokeCount += 1;
      strokes.push(String(ctx.strokeStyle));
    }
  };
  return {
    ctx,
    getTranslation: () => ({ tx, ty }),
    getCounts: () => ({ fillCount, strokeCount }),
    strokes
  };
}

describe('高密度 Path2D 批直绘层（>=300 件自动切换，3000 件 <50ms）', () => {
  it('严格按 FAST_BATCH_THRESHOLD = 300 切换常规逐件与批直绘模式', () => {
    expect(FAST_BATCH_THRESHOLD).toBe(300);
    const list299 = make3000Pieces().slice(0, 299);
    const list300 = make3000Pieces().slice(0, 300);
    expect(shouldUseFastBatch(list299)).toBe(false);
    expect(shouldUseFastBatch(list300)).toBe(true);
  });

  it('3000 件裁片复用 Path2D 几何模板并在 <50ms 内完成全量构建与视口批直绘', () => {
    const pieces = make3000Pieces();
    let pathConstructed = 0;
    class MockPath2D implements Path2DLike {
      constructor() {
        pathConstructed += 1;
      }
      rect() {}
      moveTo() {}
      lineTo() {}
      closePath() {}
    }

    const t0 = performance.now();
    const scene = buildBatchPieceScene(pieces, undefined, MockPath2D);
    const mock = createMockCtx();
    const fullStats = drawBatchPiecesToContext(mock.ctx, scene, {
      scale: 0.25,
      localViewport: null,
      selectedPieceIndex: 10,
      highlightedDemandKey: 'D-2'
    });
    const elapsedMs = performance.now() - t0;

    expect(scene.items).toHaveLength(3000);
    // 12 种几何模板，同规格共享 Path2D 缓存
    expect(pathConstructed).toBeLessThanOrEqual(12);
    expect(fullStats.totalCount).toBe(3000);
    expect(fullStats.visibleCount).toBe(3000);
    expect(fullStats.highlightedCount).toBeGreaterThan(0);
    expect(mock.getCounts().fillCount).toBe(3000);
    expect(mock.strokes).toContain('#18181b');
    expect(mock.strokes).toContain('#5b61f6');
    expect(mock.getTranslation().tx).toBeCloseTo(0, 6);
    expect(mock.getTranslation().ty).toBeCloseTo(0, 6);
    expect(elapsedMs).toBeLessThan(50);

    // 视口裁剪仅绘制可见切片
    const localVp = computeRollLocalViewportBounds(
      { x: 0, y: 0, scale: 1 },
      900,
      600,
      { x: 0, y: 0 },
      true,
      0
    );
    const vpMock = createMockCtx();
    const vpStats = drawBatchPiecesToContext(vpMock.ctx, scene, {
      scale: 1,
      localViewport: localVp,
      selectedPieceIndex: null,
      highlightedDemandKey: null
    });
    expect(vpStats.visibleCount).toBeGreaterThan(0);
    expect(vpStats.visibleCount).toBeLessThan(200);
  });

  it('统一世界坐标命中检测对矩形、凹多边形内外与回调分发均准确无误', () => {
    const pieces = make3000Pieces();
    // index=8 为第 1 个 L 形凹多边形件：x=1200, y=0, w=120, h=100，凹缺口在局部 [45..120, 40..100]
    const lPiece = pieces[8];
    expect(lPiece.shape?.type).toBe('POLYGON');

    // 命中 L 形实体臂内
    const hitArm = hitTestBatchPieces(pieces, lPiece.x + 20, lPiece.y + 70);
    expect(hitArm?.index).toBe(8);

    // 落在外包框内但处于 L 形凹缺口外侧，不得误中
    const missConcave = hitTestBatchPieces(pieces, lPiece.x + 90, lPiece.y + 80);
    expect(missConcave).toBeNull();

    // 命中第 2999 件末尾矩形件并触发 select / contextmenu 回调
    const tail = pieces[2999];
    const onSelectPiece = vi.fn();
    const onSelectLeftover = vi.fn();
    const onContextMenu = vi.fn();
    const onContextInspect = vi.fn();

    const selected = dispatchBatchPiecePointerAction(
      'select',
      { x: tail.x + 15, y: tail.y + 15 },
      { placedPieces: pieces, onSelectLeftover, onSelectPiece }
    );
    expect(selected?.index).toBe(2999);
    expect(onSelectLeftover).toHaveBeenCalledWith(null);
    expect(onSelectPiece).toHaveBeenCalledWith(2999);

    const ctxHit = dispatchBatchPiecePointerAction(
      'contextmenu',
      { x: tail.x + 15, y: tail.y + 15 },
      { placedPieces: pieces, onSelectLeftover, onSelectPiece, onContextMenu, onContextInspect },
      { clientX: 640, clientY: 360 }
    );
    expect(ctxHit?.index).toBe(2999);
    expect(onContextMenu).toHaveBeenCalledWith({
      kind: 'piece',
      pieceIndex: 2999,
      entityId: tail.id,
      clientX: 640,
      clientY: 360,
      localX: tail.x,
      localY: tail.y
    });
    expect(onContextInspect).toHaveBeenCalledWith({
      entityId: tail.id,
      x: tail.x,
      y: tail.y
    });
  });

  it('带内孔（holes）裁片在 Path2D 批直绘中使用 evenodd 填充并在孔洞内部穿透命中', () => {
    const holedPieces: BoardPlacedPiece[] = [
      {
        id: 'H-1',
        index: 0,
        demandId: 1,
        demandKey: 'D-1',
        name: '镂空框件',
        x: 100,
        y: 100,
        width: 200,
        height: 200,
        shape: {
          type: 'POLYGON',
          width: 200,
          height: 200,
          vertices: [
            { x: 0, y: 0 },
            { x: 200, y: 0 },
            { x: 200, y: 200 },
            { x: 0, y: 200 }
          ],
          holes: [
            [
              { x: 50, y: 50 },
              { x: 150, y: 50 },
              { x: 150, y: 150 },
              { x: 50, y: 150 }
            ]
          ]
        }
      },
      {
        id: 'H-INNER',
        index: 1,
        demandId: 2,
        demandKey: 'D-2',
        name: '孔内套料小件',
        x: 165,
        y: 165,
        width: 60,
        height: 60,
        shape: { type: 'RECTANGLE', width: 60, height: 60 }
      }
    ];

    // 点击外框环带（120, 120）应命中外框 H-1
    expect(hitTestBatchPieces(holedPieces, 120, 120)?.index).toBe(0);
    // 点击孔洞内部未套料区域（155, 155）应穿透孔洞返回 null
    expect(hitTestBatchPieces(holedPieces, 155, 155)).toBeNull();
    // 点击孔洞内部套料小件（180, 180）应直接命中 H-INNER
    expect(hitTestBatchPieces(holedPieces, 180, 180)?.index).toBe(1);

    const fillRules: Array<string | undefined> = [];
    const filledTexts: string[] = [];
    class MockPath2D implements Path2DLike {
      rect() {}
      moveTo() {}
      lineTo() {}
      closePath() {}
    }
    const { ctx } = createMockCtx();
    const origFill = ctx.fill;
    ctx.fill = function (_path?: unknown, rule?: string) {
      fillRules.push(rule);
      return origFill.call(ctx);
    };
    ctx.save = () => {};
    ctx.restore = () => {};
    ctx.fillText = (txt: string) => {
      filledTexts.push(txt);
    };
    ctx.font = '';
    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';

    const scene = buildBatchPieceScene(holedPieces, undefined, MockPath2D);
    drawBatchPiecesToContext(ctx, scene, {
      scale: 0.6,
      darkTheme: true,
      wireframe: false,
      enableLodLabels: true,
      vertical: true
    });

    expect(fillRules).toContain('evenodd');
    expect(filledTexts.some((t) => t.includes('镂空框件'))).toBe(true);
  });
});
