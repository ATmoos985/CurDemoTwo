import type { BoardPlacedPiece, BoardPoint } from './canvasTypes';
import { round1 } from './canvasGeometry';

export type CadSnapKind = 'endpoint' | 'midpoint' | 'corner';

export interface CadSnapResult {
  point: BoardPoint;
  kind: CadSnapKind;
  label: string;
}

export interface CadAlignGuideLine {
  axis: 'x' | 'y';
  coord: number;
  from: number;
  to: number;
}

export interface CadGapIndicator {
  axis: 'x' | 'y';
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  gapMm: number;
}

export interface DragAlignGuidesResult {
  guides: CadAlignGuideLine[];
  gaps: CadGapIndicator[];
}

function addPolygonSnapCandidates(
  ring: readonly BoardPoint[],
  offsetX: number,
  offsetY: number,
  outEnds: BoardPoint[],
  outMids: BoardPoint[]
): void {
  const n = ring.length;
  for (let i = 0; i < n; i++) {
    const a = ring[i];
    const b = ring[(i + 1) % n];
    const ax = offsetX + a.x;
    const ay = offsetY + a.y;
    const bx = offsetX + b.x;
    const by = offsetY + b.y;
    outEnds.push({ x: ax, y: ay });
    outMids.push({ x: (ax + bx) / 2, y: (ay + by) / 2 });
  }
}

/**
 * CAD 对象捕捉（OSNAP）：在屏幕容差内优先捕捉裁片顶点/板角（endpoint/corner），其次捕捉边中点（midpoint）。
 */
export function findCadSnapPoint(
  localPt: BoardPoint,
  params: {
    scale: number;
    rollWidthMm: number;
    rollLengthMm: number;
    occupiedLengthMm?: number;
    placedPieces: readonly BoardPlacedPiece[];
    thresholdPx?: number;
  }
): CadSnapResult | null {
  const s = Math.max(0.002, params.scale);
  const thresholdPx = params.thresholdPx ?? 12;
  const tolMm = thresholdPx / s;

  const corners: BoardPoint[] = [
    { x: 0, y: 0 },
    { x: params.rollWidthMm, y: 0 },
    { x: params.rollWidthMm, y: params.rollLengthMm },
    { x: 0, y: params.rollLengthMm }
  ];
  const occ = params.occupiedLengthMm ?? 0;
  if (occ > 0 && occ < params.rollLengthMm) {
    corners.push({ x: 0, y: occ }, { x: params.rollWidthMm, y: occ });
  }

  const endpoints: BoardPoint[] = [];
  const midpoints: BoardPoint[] = [
    { x: params.rollWidthMm / 2, y: 0 },
    { x: params.rollWidthMm / 2, y: params.rollLengthMm },
    { x: 0, y: params.rollLengthMm / 2 },
    { x: params.rollWidthMm, y: params.rollLengthMm / 2 }
  ];

  for (const pc of params.placedPieces) {
    if (
      localPt.x < pc.x - tolMm ||
      localPt.x > pc.x + pc.width + tolMm ||
      localPt.y < pc.y - tolMm ||
      localPt.y > pc.y + pc.height + tolMm
    ) {
      continue;
    }
    if (pc.shape?.type === 'POLYGON' && pc.shape.vertices && pc.shape.vertices.length >= 3) {
      addPolygonSnapCandidates(pc.shape.vertices, pc.x, pc.y, endpoints, midpoints);
    } else {
      addPolygonSnapCandidates(
        [
          { x: 0, y: 0 },
          { x: pc.width, y: 0 },
          { x: pc.width, y: pc.height },
          { x: 0, y: pc.height }
        ],
        pc.x,
        pc.y,
        endpoints,
        midpoints
      );
    }
    if (Array.isArray(pc.shape?.holes)) {
      for (const hole of pc.shape.holes) {
        if (hole.length >= 3) {
          addPolygonSnapCandidates(hole, pc.x, pc.y, endpoints, midpoints);
        }
      }
    }
  }

  let bestEnd: { pt: BoardPoint; distPx: number; kind: CadSnapKind; label: string } | null = null;
  for (const pt of endpoints) {
    const distPx = Math.hypot((pt.x - localPt.x) * s, (pt.y - localPt.y) * s);
    if (distPx <= thresholdPx && (!bestEnd || distPx < bestEnd.distPx)) {
      bestEnd = { pt: { x: round1(pt.x), y: round1(pt.y) }, distPx, kind: 'endpoint', label: '端点' };
    }
  }
  for (const pt of corners) {
    const distPx = Math.hypot((pt.x - localPt.x) * s, (pt.y - localPt.y) * s);
    if (distPx <= thresholdPx && (!bestEnd || distPx < bestEnd.distPx)) {
      bestEnd = { pt: { x: round1(pt.x), y: round1(pt.y) }, distPx, kind: 'corner', label: '板角' };
    }
  }

  let bestMid: { pt: BoardPoint; distPx: number } | null = null;
  for (const pt of midpoints) {
    const distPx = Math.hypot((pt.x - localPt.x) * s, (pt.y - localPt.y) * s);
    if (distPx <= thresholdPx && (!bestMid || distPx < bestMid.distPx)) {
      bestMid = { pt: { x: round1(pt.x), y: round1(pt.y) }, distPx };
    }
  }

  if (bestEnd && (!bestMid || bestEnd.distPx <= bestMid.distPx + 3)) {
    return { point: bestEnd.pt, kind: bestEnd.kind, label: bestEnd.label };
  }
  if (bestMid) {
    return { point: bestMid.pt, kind: 'midpoint', label: '中点' };
  }
  return null;
}

/** 测距按住 Shift 时锁定到水平或垂直正交轴（ORTHO）。 */
export function applyOrthoLock(origin: BoardPoint, target: BoardPoint): BoardPoint {
  const dx = Math.abs(target.x - origin.x);
  const dy = Math.abs(target.y - origin.y);
  return dx >= dy ? { x: target.x, y: origin.y } : { x: origin.x, y: target.y };
}

/**
 * 拖拽裁片时计算边对齐虚线（左/右/上/下齐平延伸线）与邻近 X/Y 净空隙 mm 标尺线。
 */
export function computeDragAlignGuides(
  snappedX: number,
  snappedY: number,
  w: number,
  h: number,
  params: {
    ignorePieceIndex: number;
    rollWidthMm: number;
    rollLengthMm: number;
    trimStartMm: number;
    trimLeftMm?: number;
    trimRightMm?: number;
    trimTopMm?: number;
    trimBottomMm?: number;
    pieceGapMm: number;
    placedPieces: readonly BoardPlacedPiece[];
  }
): DragAlignGuidesResult {
  const guides: CadAlignGuideLine[] = [];
  const gaps: CadGapIndicator[] = [];
  const right = snappedX + w;
  const bottom = snappedY + h;
  const tol = 0.35;
  const minX = Math.max(0, params.trimLeftMm || 0);
  const maxX = Math.max(minX, params.rollWidthMm - Math.max(0, params.trimRightMm || 0));
  const minY = Math.max(Math.max(0, params.trimStartMm || 0), Math.max(0, params.trimTopMm || 0));
  const maxY = Math.max(minY, params.rollLengthMm - Math.max(0, params.trimBottomMm || 0));

  const pushGuide = (g: CadAlignGuideLine) => {
    if (guides.length >= 6) return;
    if (!guides.some((e) => e.axis === g.axis && Math.abs(e.coord - g.coord) < tol)) {
      guides.push(g);
    }
  };

  if (Math.abs(snappedX - minX) < tol) {
    pushGuide({ axis: 'x', coord: minX, from: minY, to: bottom + 40 });
  } else if (Math.abs(right - maxX) < tol) {
    pushGuide({ axis: 'x', coord: maxX, from: minY, to: bottom + 40 });
  }
  if (Math.abs(snappedY - minY) < tol) {
    pushGuide({ axis: 'y', coord: minY, from: minX, to: maxX });
  } else if (Math.abs(bottom - maxY) < tol) {
    pushGuide({ axis: 'y', coord: maxY, from: minX, to: maxX });
  }

  let bestGapX: CadGapIndicator | null = null;
  let bestGapY: CadGapIndicator | null = null;

  for (const other of params.placedPieces) {
    if (other.index === params.ignorePieceIndex) continue;
    const oRight = other.x + other.width;
    const oBottom = other.y + other.height;

    const yOverlap = Math.min(bottom, oBottom) - Math.max(snappedY, other.y);
    const xOverlap = Math.min(right, oRight) - Math.max(snappedX, other.x);

    if (Math.abs(snappedX - other.x) < tol) {
      pushGuide({ axis: 'x', coord: other.x, from: Math.min(snappedY, other.y), to: Math.max(bottom, oBottom) });
    } else if (Math.abs(right - oRight) < tol) {
      pushGuide({ axis: 'x', coord: oRight, from: Math.min(snappedY, other.y), to: Math.max(bottom, oBottom) });
    } else if (Math.abs(snappedX - (oRight + params.pieceGapMm)) < tol) {
      pushGuide({ axis: 'x', coord: snappedX, from: Math.min(snappedY, other.y), to: Math.max(bottom, oBottom) });
    }

    if (Math.abs(snappedY - other.y) < tol) {
      pushGuide({ axis: 'y', coord: other.y, from: Math.min(snappedX, other.x), to: Math.max(right, oRight) });
    } else if (Math.abs(bottom - oBottom) < tol) {
      pushGuide({ axis: 'y', coord: oBottom, from: Math.min(snappedX, other.x), to: Math.max(right, oRight) });
    } else if (Math.abs(snappedY - (oBottom + params.pieceGapMm)) < tol) {
      pushGuide({ axis: 'y', coord: snappedY, from: Math.min(snappedX, other.x), to: Math.max(right, oRight) });
    }

    if (yOverlap > 0) {
      const midY = (Math.max(snappedY, other.y) + Math.min(bottom, oBottom)) / 2;
      if (snappedX >= oRight - 0.1) {
        const gap = Math.max(0, snappedX - oRight);
        if (gap <= 320 && (!bestGapX || gap < bestGapX.gapMm)) {
          bestGapX = { axis: 'x', x1: oRight, y1: midY, x2: snappedX, y2: midY, gapMm: round1(gap) };
        }
      } else if (oRight > right && other.x >= right - 0.1) {
        const gap = Math.max(0, other.x - right);
        if (gap <= 320 && (!bestGapX || gap < bestGapX.gapMm)) {
          bestGapX = { axis: 'x', x1: right, y1: midY, x2: other.x, y2: midY, gapMm: round1(gap) };
        }
      }
    }

    if (xOverlap > 0) {
      const midX = (Math.max(snappedX, other.x) + Math.min(right, oRight)) / 2;
      if (snappedY >= oBottom - 0.1) {
        const gap = Math.max(0, snappedY - oBottom);
        if (gap <= 320 && (!bestGapY || gap < bestGapY.gapMm)) {
          bestGapY = { axis: 'y', x1: midX, y1: oBottom, x2: midX, y2: snappedY, gapMm: round1(gap) };
        }
      } else if (oBottom > bottom && other.y >= bottom - 0.1) {
        const gap = Math.max(0, other.y - bottom);
        if (gap <= 320 && (!bestGapY || gap < bestGapY.gapMm)) {
          bestGapY = { axis: 'y', x1: midX, y1: bottom, x2: midX, y2: other.y, gapMm: round1(gap) };
        }
      }
    }
  }

  if (bestGapX) gaps.push(bestGapX);
  if (bestGapY) gaps.push(bestGapY);

  return { guides, gaps };
}
