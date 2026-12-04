import { describe, expect, it } from 'vitest';
import { applyOrthoLock, computeDragAlignGuides, findCadSnapPoint } from '../canvasSnap';
import type { BoardPlacedPiece } from '../canvasTypes';

const SAMPLE_PIECES: BoardPlacedPiece[] = [
  {
    id: 'P-1',
    index: 0,
    demandKey: 'D-1',
    name: '法兰盘',
    x: 100,
    y: 200,
    width: 120,
    height: 80,
    shape: {
      type: 'POLYGON',
      width: 120,
      height: 80,
      vertices: [
        { x: 0, y: 0 },
        { x: 120, y: 0 },
        { x: 120, y: 80 },
        { x: 0, y: 80 }
      ],
      holes: [
        [
          { x: 40, y: 20 },
          { x: 80, y: 20 },
          { x: 80, y: 60 },
          { x: 40, y: 60 }
        ]
      ]
    }
  },
  {
    id: 'P-2',
    index: 1,
    demandKey: 'D-2',
    name: '右侧件',
    x: 224,
    y: 200,
    width: 100,
    height: 80,
    shape: { type: 'RECTANGLE', width: 100, height: 80 }
  }
];

describe('CAD 对象捕捉（OSNAP）、正交锁定与对齐辅助线', () => {
  it('优先捕捉多边形裁片外轮廓与内孔顶点，其次捕捉边中点与板角', () => {
    // 靠近外框右上角 (220, 200) -> 捕捉 endpoint
    const endSnap = findCadSnapPoint(
      { x: 218.5, y: 201 },
      { scale: 1, rollWidthMm: 1600, rollLengthMm: 2000, placedPieces: SAMPLE_PIECES }
    );
    expect(endSnap).toEqual({ point: { x: 220, y: 200 }, kind: 'endpoint', label: '端点' });

    // 靠近内孔左上顶点 (140, 220) -> 同样可精确捕捉端点
    const holeVertexSnap = findCadSnapPoint(
      { x: 141, y: 219.2 },
      { scale: 1, rollWidthMm: 1600, rollLengthMm: 2000, placedPieces: SAMPLE_PIECES }
    );
    expect(holeVertexSnap).toEqual({ point: { x: 140, y: 220 }, kind: 'endpoint', label: '端点' });

    // 靠近上边中点 (160, 200) -> 捕捉 midpoint
    const midSnap = findCadSnapPoint(
      { x: 160.5, y: 202 },
      { scale: 1, rollWidthMm: 1600, rollLengthMm: 2000, placedPieces: SAMPLE_PIECES }
    );
    expect(midSnap).toEqual({ point: { x: 160, y: 200 }, kind: 'midpoint', label: '中点' });

    // 靠近卷料已排定线右侧角点 (1600, 1200) -> 捕捉 corner
    const cornerSnap = findCadSnapPoint(
      { x: 1598, y: 1201 },
      { scale: 1, rollWidthMm: 1600, rollLengthMm: 2000, occupiedLengthMm: 1200, placedPieces: SAMPLE_PIECES }
    );
    expect(cornerSnap).toEqual({ point: { x: 1600, y: 1200 }, kind: 'corner', label: '板角' });
  });

  it('Shift 正交锁定（ORTHO）按主位移轴锁为水平或垂直向量', () => {
    expect(applyOrthoLock({ x: 100, y: 200 }, { x: 260, y: 215 })).toEqual({ x: 260, y: 200 });
    expect(applyOrthoLock({ x: 100, y: 200 }, { x: 112, y: 480 })).toEqual({ x: 100, y: 480 });
  });

  it('拖拽对齐检测边齐平参考线与邻近净空隙 mm 读数', () => {
    // 将第 1 件 (P-2) 放在 x=224, y=200，与 P-1 (x=100..220, y=200..280) 上下边齐平且 X 间距 4mm
    const res = computeDragAlignGuides(224, 200, 100, 80, {
      ignorePieceIndex: 1,
      rollWidthMm: 1600,
      rollLengthMm: 2000,
      trimStartMm: 0,
      pieceGapMm: 4,
      placedPieces: SAMPLE_PIECES
    });

    expect(res.guides).toContainEqual({ axis: 'y', coord: 200, from: 100, to: 324 });
    expect(res.gaps).toContainEqual({
      axis: 'x',
      x1: 220,
      y1: 240,
      x2: 224,
      y2: 240,
      gapMm: 4
    });
  });
});
