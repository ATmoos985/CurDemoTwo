import type { BoardShapeGeometry as ShapeGeometry } from './canvasTypes';
import { quantize01 } from '../../lib/domain/nesting-request-adapter.js';

export function rotateShapeGeometry(
  shape: ShapeGeometry | undefined,
  w: number,
  h: number,
  stepDeg: 90 | 180
): ShapeGeometry {
  if (shape?.type === 'POLYGON' && shape.vertices && shape.vertices.length >= 3) {
    const sw = shape.width || w;
    const sh = shape.height || h;
    const raw = shape.vertices.map((pt) =>
      stepDeg === 90 ? { x: sh - pt.y, y: pt.x } : { x: sw - pt.x, y: sh - pt.y }
    );
    const minX = Math.min(...raw.map((p) => p.x));
    const minY = Math.min(...raw.map((p) => p.y));
    const normalized = raw.map((p) => ({
      x: Math.max(0, quantize01(p.x - minX)),
      y: Math.max(0, quantize01(p.y - minY))
    }));
    const newW = quantize01(Math.max(...normalized.map((p) => p.x)));
    const newH = quantize01(Math.max(...normalized.map((p) => p.y)));
    return {
      type: 'POLYGON',
      width: newW,
      height: newH,
      vertices: normalized
    };
  }
  return stepDeg === 90
    ? { type: 'RECTANGLE', width: quantize01(h), height: quantize01(w) }
    : { type: 'RECTANGLE', width: quantize01(w), height: quantize01(h) };
}

export interface ValidationPoint {
  x: number;
  y: number;
}

export interface ValidationShapeGeometry {
  type: 'RECTANGLE' | 'POLYGON';
  width: number;
  height: number;
  vertices?: ValidationPoint[];
}

export interface ValidationDefect {
  id: string | number;
  x: number;
  y: number;
  w: number;
  h: number;
  margin?: number;
}

export interface ValidationPlacedPiece {
  index: number;
  name: string;
  x: number;
  y: number;
  width: number;
  height: number;
  shape?: ValidationShapeGeometry;
}

export interface PlacementValidationResult {
  ok: boolean;
  reason: string;
}

export interface TrimEdgesConstraint {
  left?: number;
  right?: number;
  top?: number;
  bottom?: number;
}

function normalizeTrimEdges(
  raw: TrimEdgesConstraint | number | null | undefined
): { left: number; right: number; top: number; bottom: number } {
  if (typeof raw === 'number') {
    const v = Number.isFinite(raw) ? Math.max(0, raw) : 0;
    return { left: v, right: v, top: v, bottom: v };
  }
  return {
    left: Math.max(0, Number(raw?.left) || 0),
    right: Math.max(0, Number(raw?.right) || 0),
    top: Math.max(0, Number(raw?.top) || 0),
    bottom: Math.max(0, Number(raw?.bottom) || 0)
  };
}

export interface ValidateRollPlacementParams {
  shape: ValidationShapeGeometry | undefined;
  w: number;
  h: number;
  localX: number;
  localY: number;
  ignorePieceIndex: number;
  rollWidthMm: number;
  rollLengthMm: number;
  trimStartMm: number;
  trimEdgesMm?: TrimEdgesConstraint | number | null;
  pieceGapMm: number;
  defects: ValidationDefect[];
  placedPieces: ValidationPlacedPiece[];
}

export interface RotationDemandConstraint {
  allowRotation?: boolean;
  allowHalfTurn?: boolean;
  grainLocked?: boolean;
}

export interface RotationStepDecision {
  allowed: boolean;
  stepDeg: 90 | 180 | null;
  reason: string;
}

export interface TryRotatePlacedPieceParams {
  target: {
    name?: string;
    x?: number;
    y?: number;
    w?: number;
    l?: number;
    rotationDegrees?: number;
    shape?: ShapeGeometry;
    allowRotation?: boolean;
    allowHalfTurn?: boolean;
  };
  pieceIndex: number;
  demand?: RotationDemandConstraint | null;
  placedPieces: ValidationPlacedPiece[];
  rollWidthMm: number;
  rollLengthMm: number;
  trimStartMm: number;
  trimEdgesMm?: TrimEdgesConstraint | number | null;
  enforceWoodGrain?: boolean;
  pieceGapMm: number;
  defects: ValidationDefect[];
}

export type TryRotatePlacedPieceResult =
  | {
      ok: true;
      reason: '';
      stepDeg: 90 | 180;
      nextX: number;
      nextY: number;
      nextRotationDegrees: number;
      rotatedShape: ShapeGeometry;
    }
  | {
      ok: false;
      reason: string;
    };

function getWorldVertices(
  shape: ValidationShapeGeometry | undefined,
  w: number,
  h: number,
  ox: number,
  oy: number
): ValidationPoint[] {
  if (shape?.type === 'POLYGON' && shape.vertices && shape.vertices.length >= 3) {
    return shape.vertices.map((pt) => ({ x: pt.x + ox, y: pt.y + oy }));
  }
  return [
    { x: ox, y: oy },
    { x: ox + w, y: oy },
    { x: ox + w, y: oy + h },
    { x: ox, y: oy + h }
  ];
}

function pointInPolygonStrict(px: number, py: number, poly: ValidationPoint[]): boolean {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const a = poly[j];
    const b = poly[i];
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const lenSq = dx * dx + dy * dy;
    if (lenSq > 1e-6) {
      const t = Math.max(0, Math.min(1, ((px - a.x) * dx + (py - a.y) * dy) / lenSq));
      const distSq = (px - (a.x + t * dx)) ** 2 + (py - (a.y + t * dy)) ** 2;
      if (distSq <= 0.36) return false;
    }
    if ((a.y > py) !== (b.y > py) && px < ((b.x - a.x) * (py - a.y)) / (b.y - a.y) + a.x) {
      inside = !inside;
    }
  }
  return inside;
}

function segmentsProperlyIntersect(
  a: ValidationPoint,
  b: ValidationPoint,
  c: ValidationPoint,
  d: ValidationPoint
): boolean {
  const cross = (p: ValidationPoint, q: ValidationPoint, r: ValidationPoint) =>
    (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x);
  const d1 = cross(a, b, c);
  const d2 = cross(a, b, d);
  const d3 = cross(c, d, a);
  const d4 = cross(c, d, b);
  const eps = 1e-2;
  return (
    ((d1 > eps && d2 < -eps) || (d1 < -eps && d2 > eps)) &&
    ((d3 > eps && d4 < -eps) || (d3 < -eps && d4 > eps))
  );
}

function pointToSegmentDistSq(p: ValidationPoint, a: ValidationPoint, b: ValidationPoint): number {
  const dx = b.x - a.x;
  const dy = b.y - a.y;
  const lenSq = dx * dx + dy * dy;
  if (lenSq < 1e-6) return (p.x - a.x) ** 2 + (p.y - a.y) ** 2;
  const t = Math.max(0, Math.min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq));
  return (p.x - (a.x + t * dx)) ** 2 + (p.y - (a.y + t * dy)) ** 2;
}

export function polygonsOverlapOrViolateGap(
  polyA: ValidationPoint[],
  polyB: ValidationPoint[],
  minGap: number
): boolean {
  for (let i = 0; i < polyA.length; i++) {
    const a1 = polyA[i];
    const a2 = polyA[(i + 1) % polyA.length];
    for (let j = 0; j < polyB.length; j++) {
      const b1 = polyB[j];
      const b2 = polyB[(j + 1) % polyB.length];
      if (segmentsProperlyIntersect(a1, a2, b1, b2)) return true;
    }
  }
  for (const p of polyA) {
    if (pointInPolygonStrict(p.x, p.y, polyB)) return true;
  }
  for (const p of polyB) {
    if (pointInPolygonStrict(p.x, p.y, polyA)) return true;
  }
  let cAx = 0;
  let cAy = 0;
  for (const p of polyA) {
    cAx += p.x;
    cAy += p.y;
  }
  cAx /= polyA.length;
  cAy /= polyA.length;
  let cBx = 0;
  let cBy = 0;
  for (const p of polyB) {
    cBx += p.x;
    cBy += p.y;
  }
  cBx /= polyB.length;
  cBy /= polyB.length;
  if (pointInPolygonStrict(cAx, cAy, polyB) || pointInPolygonStrict(cBx, cBy, polyA)) {
    return true;
  }

  if (minGap > 0.6) {
    const thresholdSq = (minGap - 0.5) ** 2;
    for (const p of polyA) {
      for (let j = 0; j < polyB.length; j++) {
        if (pointToSegmentDistSq(p, polyB[j], polyB[(j + 1) % polyB.length]) < thresholdSq) {
          return true;
        }
      }
    }
    for (const p of polyB) {
      for (let i = 0; i < polyA.length; i++) {
        if (pointToSegmentDistSq(p, polyA[i], polyA[(i + 1) % polyA.length]) < thresholdSq) {
          return true;
        }
      }
    }
  }
  return false;
}

export function shapesCollide(
  shapeA: ValidationShapeGeometry | undefined,
  wA: number,
  hA: number,
  xA: number,
  yA: number,
  shapeB: ValidationShapeGeometry | undefined,
  wB: number,
  hB: number,
  xB: number,
  yB: number,
  gapMm: number
): boolean {
  const pad = Math.max(0, gapMm) - 0.5;
  if (
    xA + wA + pad <= xB ||
    xB + wB + pad <= xA ||
    yA + hA + pad <= yB ||
    yB + hB + pad <= yA
  ) {
    return false;
  }
  if (shapeA?.type !== 'POLYGON' && shapeB?.type !== 'POLYGON') {
    return true;
  }
  const polyA = getWorldVertices(shapeA, wA, hA, xA, yA);
  const polyB = getWorldVertices(shapeB, wB, hB, xB, yB);
  return polygonsOverlapOrViolateGap(polyA, polyB, Math.max(0, gapMm));
}

interface SpatialPieceGrid {
  count: number;
  cellSize: number;
  cells: Map<number, number[]>;
  oversized: number[];
}

const GRID_SPATIAL_THRESHOLD = 16;
const pieceGridCache = new WeakMap<readonly ValidationPlacedPiece[], SpatialPieceGrid>();
let stampBuf = new Uint32Array(256);
let currentStamp = 1;

function cellKey(cx: number, cy: number): number {
  return (cx + 32768) * 65536 + (cy + 32768);
}

function getOrBuildSpatialGrid(placedPieces: readonly ValidationPlacedPiece[]): SpatialPieceGrid {
  const cached = pieceGridCache.get(placedPieces);
  if (cached && cached.count === placedPieces.length) {
    return cached;
  }
  let sumDim = 0;
  for (let i = 0; i < placedPieces.length; i++) {
    const p = placedPieces[i];
    sumDim += Math.max(p.width, p.height);
  }
  const avgDim = sumDim / Math.max(1, placedPieces.length);
  const cellSize = Math.max(80, Math.min(800, Math.round(avgDim * 1.5) || 200));
  const cells = new Map<number, number[]>();
  const oversized: number[] = [];

  for (let i = 0; i < placedPieces.length; i++) {
    const p = placedPieces[i];
    const x0 = Math.floor(p.x / cellSize);
    const x1 = Math.floor((p.x + p.width) / cellSize);
    const y0 = Math.floor(p.y / cellSize);
    const y1 = Math.floor((p.y + p.height) / cellSize);
    if ((x1 - x0 + 1) * (y1 - y0 + 1) > 48) {
      oversized.push(i);
      continue;
    }
    for (let cx = x0; cx <= x1; cx++) {
      for (let cy = y0; cy <= y1; cy++) {
        const key = cellKey(cx, cy);
        let bucket = cells.get(key);
        if (!bucket) {
          bucket = [];
          cells.set(key, bucket);
        }
        bucket.push(i);
      }
    }
  }

  const grid: SpatialPieceGrid = { count: placedPieces.length, cellSize, cells, oversized };
  pieceGridCache.set(placedPieces, grid);
  return grid;
}

function querySpatialCandidates(
  grid: SpatialPieceGrid,
  n: number,
  minX: number,
  minY: number,
  maxX: number,
  maxY: number
): number[] {
  if (stampBuf.length < n) {
    stampBuf = new Uint32Array(Math.max(n, stampBuf.length * 2));
  }
  currentStamp += 1;
  if (currentStamp >= 0xffffffff) {
    stampBuf.fill(0);
    currentStamp = 1;
  }
  const stamp = currentStamp;
  const candidates: number[] = [];
  const cs = grid.cellSize;
  const x0 = Math.floor(minX / cs);
  const x1 = Math.floor(maxX / cs);
  const y0 = Math.floor(minY / cs);
  const y1 = Math.floor(maxY / cs);

  for (let cx = x0; cx <= x1; cx++) {
    for (let cy = y0; cy <= y1; cy++) {
      const bucket = grid.cells.get(cellKey(cx, cy));
      if (!bucket) continue;
      for (let k = 0; k < bucket.length; k++) {
        const idx = bucket[k];
        if (stampBuf[idx] !== stamp) {
          stampBuf[idx] = stamp;
          candidates.push(idx);
        }
      }
    }
  }
  for (let k = 0; k < grid.oversized.length; k++) {
    const idx = grid.oversized[k];
    if (stampBuf[idx] !== stamp) {
      stampBuf[idx] = stamp;
      candidates.push(idx);
    }
  }
  if (candidates.length > 1) {
    candidates.sort((a, b) => a - b);
  }
  return candidates;
}

/** 校验裁片在母卷工位局部坐标系下是否越界、侵占切头区、碰撞疵点或与其他裁片重叠/间距不足。 */
export function validateRollPlacement(
  params: ValidateRollPlacementParams
): PlacementValidationResult {
  const {
    shape,
    w,
    h,
    localX,
    localY,
    ignorePieceIndex,
    rollWidthMm,
    rollLengthMm,
    trimStartMm,
    trimEdgesMm,
    pieceGapMm,
    defects,
    placedPieces
  } = params;

  const te = normalizeTrimEdges(trimEdgesMm);
  const minX = te.left;
  const maxX = rollWidthMm - te.right;
  const minY = Math.max(Math.max(0, trimStartMm || 0), te.top);
  const maxY = rollLengthMm - te.bottom;

  if (w > maxX - minX + 0.5) {
    return {
      ok: false,
      reason:
        te.left > 0 || te.right > 0
          ? `裁片宽 ${Math.round(w)}mm 超过扣除左右修边后的可用幅宽 ${Math.round(Math.max(0, maxX - minX))}mm`
          : `裁片宽 ${Math.round(w)}mm 超过母卷门幅 ${rollWidthMm}mm`
    };
  }
  if (localX < minX - 0.5) {
    return {
      ok: false,
      reason: te.left > 0 ? `进入左修边禁入区 (X < ${te.left}mm)` : '超出母卷左右边界'
    };
  }
  if (localX + w > maxX + 0.5) {
    return {
      ok: false,
      reason: te.right > 0 ? `进入右修边禁入区 (X + W > ${maxX}mm)` : '超出母卷左右边界'
    };
  }
  if (localY < minY - 0.5) {
    return {
      ok: false,
      reason:
        te.top > trimStartMm
          ? `进入上修边禁入区 (Y < ${te.top}mm)`
          : `进入切头修边区 (Y < ${trimStartMm}mm)`
    };
  }
  if (localY + h > maxY + 0.5) {
    return {
      ok: false,
      reason: te.bottom > 0 ? `进入下修边禁入区 (Y + L > ${maxY}mm)` : '超出当前母卷版长上限'
    };
  }
  for (const d of defects) {
    const m = d.margin ?? 0;
    const dx = Math.max(0, d.x - m);
    const dy = Math.max(0, d.y - m);
    const dw = d.w + m * 2;
    const dh = d.h + m * 2;
    if (shapesCollide(shape, w, h, localX, localY, undefined, dw, dh, dx, dy, 0)) {
      return { ok: false, reason: '与母卷疵点禁入区重叠' };
    }
  }
  if (placedPieces.length >= GRID_SPATIAL_THRESHOLD) {
    const grid = getOrBuildSpatialGrid(placedPieces);
    const padQuery = Math.max(0, Math.max(0, pieceGapMm) - 0.5);
    const candidates = querySpatialCandidates(
      grid,
      placedPieces.length,
      localX - padQuery,
      localY - padQuery,
      localX + w + padQuery,
      localY + h + padQuery
    );
    for (let k = 0; k < candidates.length; k++) {
      const other = placedPieces[candidates[k]];
      if (other.index === ignorePieceIndex) continue;
      if (
        shapesCollide(
          shape,
          w,
          h,
          localX,
          localY,
          other.shape,
          other.width,
          other.height,
          other.x,
          other.y,
          pieceGapMm
        )
      ) {
        return { ok: false, reason: `与裁片「${other.name}」重叠或间距不足` };
      }
    }
    return { ok: true, reason: '' };
  }
  for (const other of placedPieces) {
    if (other.index === ignorePieceIndex) continue;
    if (
      shapesCollide(
        shape,
        w,
        h,
        localX,
        localY,
        other.shape,
        other.width,
        other.height,
        other.x,
        other.y,
        pieceGapMm
      )
    ) {
      return { ok: false, reason: `与裁片「${other.name}」重叠或间距不足` };
    }
  }
  return { ok: true, reason: '' };
}

/** 与后端 ConstraintPackRule.isGrainLocked 严格同口径：件级显式锁定优先，否则跟随契约包顺纹锁角。 */
export function isPieceGrainLocked(
  enforceWoodGrain: boolean | undefined,
  constraint: RotationDemandConstraint | null | undefined
): boolean {
  if (constraint?.grainLocked === true) return true;
  if (constraint?.grainLocked === false) return false;
  return Boolean(enforceWoodGrain);
}

/** 根据需求件的 allowRotation / allowHalfTurn 及契约包顺纹锁角严格判定允许旋转步进角，不可旋转件直接拒绝。 */
export function resolveRotationStep(
  constraint: RotationDemandConstraint | null | undefined,
  pieceName?: string,
  enforceWoodGrain?: boolean
): RotationStepDecision {
  if (isPieceGrainLocked(enforceWoodGrain, constraint)) {
    return {
      allowed: false,
      stepDeg: null,
      reason: `裁片「${pieceName || '当前裁片'}」受契约包顺纹锁定（仅允许 0°），禁止旋转`
    };
  }
  const allow90 = Boolean(constraint?.allowRotation);
  const allow180 = Boolean(constraint?.allowHalfTurn);
  if (allow90) {
    return { allowed: true, stepDeg: 90, reason: '' };
  }
  if (allow180) {
    return { allowed: true, stepDeg: 180, reason: '' };
  }
  return {
    allowed: false,
    stepDeg: null,
    reason: `裁片「${pieceName || '当前裁片'}」为不可旋转件（严格 0° 方向），禁止旋转`
  };
}

/** 尝试在画布内旋转已排裁片：依次校验顺纹锁角、旋转许可、四边修边安全区、疵点禁入区与周边裁片碰撞。 */
export function tryRotatePlacedPiece(
  params: TryRotatePlacedPieceParams
): TryRotatePlacedPieceResult {
  const {
    target,
    pieceIndex,
    demand,
    placedPieces,
    rollWidthMm,
    rollLengthMm,
    trimStartMm,
    trimEdgesMm,
    enforceWoodGrain,
    pieceGapMm,
    defects
  } = params;

  const constraint: RotationDemandConstraint = demand ?? {
    allowRotation: target.allowRotation,
    allowHalfTurn: target.allowHalfTurn
  };
  const decision = resolveRotationStep(constraint, target.name, enforceWoodGrain);
  if (!decision.allowed || !decision.stepDeg) {
    return { ok: false, reason: decision.reason };
  }

  const stepDeg = decision.stepDeg;
  const curShape = target.shape;
  const curW = Number(curShape?.width ?? target.w) || 0;
  const curH = Number(curShape?.height ?? target.l) || 0;
  const rotatedShape = rotateShapeGeometry(curShape, curW, curH, stepDeg);

  const te = normalizeTrimEdges(trimEdgesMm);
  const minX = te.left;
  const maxX = rollWidthMm - te.right;
  const minY = Math.max(Math.max(0, trimStartMm || 0), te.top);
  const maxY = rollLengthMm - te.bottom;

  if (rotatedShape.width > maxX - minX + 0.5) {
    return {
      ok: false,
      reason: `旋转后宽度 ${Math.round(rotatedShape.width)}mm 超过可用门幅 ${Math.round(Math.max(0, maxX - minX))}mm`
    };
  }
  if (rotatedShape.height > maxY - minY + 0.5) {
    return {
      ok: false,
      reason: `旋转后长度 ${Math.round(rotatedShape.height)}mm 超过当前母卷可用版长`
    };
  }

  const cx = (Number(target.x) || 0) + curW / 2;
  const cy = (Number(target.y) || 0) + curH / 2;
  const nextX = Math.max(
    minX,
    Math.min(
      maxX - rotatedShape.width,
      Math.round((cx - rotatedShape.width / 2) * 10) / 10
    )
  );
  const nextY = Math.max(
    minY,
    Math.min(
      maxY - rotatedShape.height,
      Math.round((cy - rotatedShape.height / 2) * 10) / 10
    )
  );

  const check = validateRollPlacement({
    shape: rotatedShape,
    w: rotatedShape.width,
    h: rotatedShape.height,
    localX: nextX,
    localY: nextY,
    ignorePieceIndex: pieceIndex,
    rollWidthMm,
    rollLengthMm,
    trimStartMm,
    trimEdgesMm,
    pieceGapMm,
    defects,
    placedPieces
  });
  if (!check.ok) {
    return { ok: false, reason: `旋转冲突已回退：${check.reason}` };
  }

  return {
    ok: true,
    reason: '',
    stepDeg,
    nextX,
    nextY,
    nextRotationDegrees: ((Number(target.rotationDegrees) || 0) + stepDeg) % 360,
    rotatedShape
  };
}
