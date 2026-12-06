import { describe, expect, it } from 'vitest';
import {
  tryRotatePlacedPiece,
  validateRollPlacement,
  type PlacementValidationResult,
  type TrimEdgesConstraint,
  type ValidateRollPlacementParams,
  type ValidationDefect,
  type ValidationPlacedPiece,
  type ValidationPoint,
  type ValidationShapeGeometry
} from '../boardPlacementValidation';

// 确定性 Mulberry32 PRNG，确保随机差分测试可 100% 复现
function createRng(seed: number): () => number {
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = Math.imul(s ^ (s >>> 15), 1 | s);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

// ---------- 独立 O(N^2) 几何真值神谕（不依赖 spatial grid 与任何缓存） ----------

function oracleNormalizeTrim(raw: TrimEdgesConstraint | number | null | undefined) {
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

function oracleWorldVerts(
  shape: ValidationShapeGeometry | undefined,
  w: number,
  h: number,
  ox: number,
  oy: number
): ValidationPoint[] {
  if (shape?.type === 'POLYGON' && shape.vertices && shape.vertices.length >= 3) {
    return shape.vertices.map((p) => ({ x: p.x + ox, y: p.y + oy }));
  }
  return [
    { x: ox, y: oy },
    { x: ox + w, y: oy },
    { x: ox + w, y: oy + h },
    { x: ox, y: oy + h }
  ];
}

function oraclePointInPolyStrict(px: number, py: number, poly: ValidationPoint[]): boolean {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const a = poly[j];
    const b = poly[i];
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const lenSq = dx * dx + dy * dy;
    if (lenSq > 1e-6) {
      const t = Math.max(0, Math.min(1, ((px - a.x) * dx + (py - a.y) * dy) / lenSq));
      const dSq = (px - (a.x + t * dx)) ** 2 + (py - (a.y + t * dy)) ** 2;
      if (dSq <= 0.36) return false;
    }
    if ((a.y > py) !== (b.y > py) && px < ((b.x - a.x) * (py - a.y)) / (b.y - a.y) + a.x) {
      inside = !inside;
    }
  }
  return inside;
}

function oracleSegIntersect(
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

function oraclePtSegDistSq(p: ValidationPoint, a: ValidationPoint, b: ValidationPoint): number {
  const dx = b.x - a.x;
  const dy = b.y - a.y;
  const lenSq = dx * dx + dy * dy;
  if (lenSq < 1e-6) return (p.x - a.x) ** 2 + (p.y - a.y) ** 2;
  const t = Math.max(0, Math.min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq));
  return (p.x - (a.x + t * dx)) ** 2 + (p.y - (a.y + t * dy)) ** 2;
}

function oracleShapesCollide(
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
  const polyA = oracleWorldVerts(shapeA, wA, hA, xA, yA);
  const polyB = oracleWorldVerts(shapeB, wB, hB, xB, yB);
  for (let i = 0; i < polyA.length; i++) {
    const a1 = polyA[i];
    const a2 = polyA[(i + 1) % polyA.length];
    for (let j = 0; j < polyB.length; j++) {
      const b1 = polyB[j];
      const b2 = polyB[(j + 1) % polyB.length];
      if (oracleSegIntersect(a1, a2, b1, b2)) return true;
    }
  }
  for (const p of polyA) if (oraclePointInPolyStrict(p.x, p.y, polyB)) return true;
  for (const p of polyB) if (oraclePointInPolyStrict(p.x, p.y, polyA)) return true;
  const cAx = polyA.reduce((s, p) => s + p.x, 0) / polyA.length;
  const cAy = polyA.reduce((s, p) => s + p.y, 0) / polyA.length;
  const cBx = polyB.reduce((s, p) => s + p.x, 0) / polyB.length;
  const cBy = polyB.reduce((s, p) => s + p.y, 0) / polyB.length;
  if (oraclePointInPolyStrict(cAx, cAy, polyB) || oraclePointInPolyStrict(cBx, cBy, polyA)) {
    return true;
  }
  const minGap = Math.max(0, gapMm);
  if (minGap > 0.6) {
    const thrSq = (minGap - 0.5) ** 2;
    for (const p of polyA) {
      for (let j = 0; j < polyB.length; j++) {
        if (oraclePtSegDistSq(p, polyB[j], polyB[(j + 1) % polyB.length]) < thrSq) return true;
      }
    }
    for (const p of polyB) {
      for (let i = 0; i < polyA.length; i++) {
        if (oraclePtSegDistSq(p, polyA[i], polyA[(i + 1) % polyA.length]) < thrSq) return true;
      }
    }
  }
  return false;
}

function oracleValidateRollPlacement(params: ValidateRollPlacementParams): PlacementValidationResult {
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

  const te = oracleNormalizeTrim(trimEdgesMm);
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
    if (oracleShapesCollide(shape, w, h, localX, localY, undefined, dw, dh, dx, dy, 0)) {
      return { ok: false, reason: '与母卷疵点禁入区重叠' };
    }
  }
  for (const other of placedPieces) {
    if (other.index === ignorePieceIndex) continue;
    if (
      oracleShapesCollide(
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

function makeTriangleShape(w: number, h: number): ValidationShapeGeometry {
  return {
    type: 'POLYGON',
    width: w,
    height: h,
    vertices: [
      { x: 0, y: 0 },
      { x: w, y: 0 },
      { x: w * 0.5, y: h }
    ]
  };
}

function buildDense500Board(seed: number): ValidationPlacedPiece[] {
  const rand = createRng(seed);
  const pieces: ValidationPlacedPiece[] = [];
  // 25 cols x 20 rows = 500 pieces, 含小件、超大跨网格件 (>48 cells) 与三角形异形件
  for (let i = 0; i < 500; i++) {
    const col = i % 25;
    const row = Math.floor(i / 25);
    const isOversized = i === 17 || i === 313;
    const w = isOversized ? 1450 : Math.round((30 + rand() * 55) * 10) / 10;
    const h = isOversized ? 900 : Math.round((40 + rand() * 80) * 10) / 10;
    const x = isOversized ? 120 + (i % 3) * 80 : col * 90 + Math.round(rand() * 15);
    const y = isOversized ? 1500 + (i % 2) * 1200 : row * 160 + Math.round(rand() * 20);
    const isPoly = i % 5 === 0 && !isOversized;
    pieces.push({
      index: i,
      name: `P-${i}`,
      x,
      y,
      width: w,
      height: h,
      shape: isPoly ? makeTriangleShape(w, h) : { type: 'RECTANGLE', width: w, height: h }
    });
  }
  return pieces;
}

describe('boardPlacementValidation 空间网格与暴力 O(N^2) 几何神谕差分测试', () => {
  it('500 件高密画板全量 O(N^2) 成对校验与随机查询与暴力神谕 100% 一致', () => {
    const placedPieces = buildDense500Board(20261206);
    const defects: ValidationDefect[] = [
      { id: 'D1', x: 500, y: 800, w: 60, h: 40, margin: 15 },
      { id: 'D2', x: 1600, y: 2400, w: 80, h: 90, margin: 10 }
    ];
    const rollWidthMm = 2400;
    const rollLengthMm = 4000;
    const trimStartMm = 20;
    const trimEdgesMm: TrimEdgesConstraint = { left: 10, right: 10, top: 15, bottom: 15 };

    // 1. 全量 500 件互校 (500 x 500 oracle checks)
    for (const pc of placedPieces) {
      const params: ValidateRollPlacementParams = {
        shape: pc.shape,
        w: pc.width,
        h: pc.height,
        localX: pc.x,
        localY: pc.y,
        ignorePieceIndex: pc.index,
        rollWidthMm,
        rollLengthMm,
        trimStartMm,
        trimEdgesMm,
        pieceGapMm: 5,
        defects,
        placedPieces
      };
      expect(validateRollPlacement(params)).toEqual(oracleValidateRollPlacement(params));
    }

    // 2. 400 次随机探针（覆盖不同 gapMm、异形件、忽略件、空隙与越界）
    const rand = createRng(991122);
    const gaps = [0, 0.3, 0.5, 5, 12];
    for (let q = 0; q < 400; q++) {
      const w = Math.round((20 + rand() * 140) * 10) / 10;
      const h = Math.round((20 + rand() * 180) * 10) / 10;
      const localX = Math.round((-15 + rand() * 2430) * 10) / 10;
      const localY = Math.round((-10 + rand() * 4020) * 10) / 10;
      const pieceGapMm = gaps[q % gaps.length];
      const ignorePieceIndex = q % 4 === 0 ? Math.floor(rand() * 500) : -1;
      const shape: ValidationShapeGeometry =
        q % 3 === 0 ? makeTriangleShape(w, h) : { type: 'RECTANGLE', width: w, height: h };

      const params: ValidateRollPlacementParams = {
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
      };
      expect(validateRollPlacement(params)).toEqual(oracleValidateRollPlacement(params));
    }
  });

  it('负坐标、零宽/零高裁片与跨网格负坐标已排件下空间网格与暴力神谕一致', () => {
    const placedPieces: ValidationPlacedPiece[] = Array.from({ length: 40 }, (_, i) => {
      if (i === 0) {
        return { index: 0, name: 'NEG-0', x: -120, y: -40, width: 140, height: 80 };
      }
      if (i === 1) {
        return { index: 1, name: 'ZERO-W', x: 300, y: 300, width: 0, height: 100 };
      }
      if (i === 2) {
        return { index: 2, name: 'ZERO-H', x: 500, y: 300, width: 100, height: 0 };
      }
      if (i === 3) {
        return { index: 3, name: 'ZERO-PT', x: 700, y: 300, width: 0, height: 0 };
      }
      const col = i % 8;
      const row = Math.floor(i / 8);
      return {
        index: i,
        name: `P-${i}`,
        x: col * 200,
        y: row * 200,
        width: 80,
        height: 80
      };
    });

    const probes: Array<Pick<ValidateRollPlacementParams, 'w' | 'h' | 'localX' | 'localY' | 'pieceGapMm'>> = [
      // 负坐标但在 0.5mm 边界公差内 vs 超出公差，且与 NEG-0 重叠
      { w: 60, h: 60, localX: -0.4, localY: 0, pieceGapMm: 0 },
      { w: 60, h: 60, localX: -0.6, localY: 0, pieceGapMm: 0 },
      { w: 60, h: 60, localX: 0, localY: -0.4, pieceGapMm: 5 },
      { w: 60, h: 60, localX: 0, localY: -0.6, pieceGapMm: 5 },
      // 零宽/零高候选件落在现有件内部、边缘与远处
      { w: 0, h: 50, localX: 220, localY: 220, pieceGapMm: 0 },
      { w: 0, h: 50, localX: 295, localY: 310, pieceGapMm: 10 },
      { w: 50, h: 0, localX: 520, localY: 300, pieceGapMm: 0 },
      { w: 0, h: 0, localX: 700, localY: 300, pieceGapMm: 10 },
      { w: 40, h: 40, localX: 280, localY: 320, pieceGapMm: 0 },
      { w: 40, h: 40, localX: 490, localY: 280, pieceGapMm: 5 },
      { w: 40, h: 40, localX: 680, localY: 280, pieceGapMm: 5 }
    ];

    for (const p of probes) {
      const params: ValidateRollPlacementParams = {
        shape: { type: 'RECTANGLE', width: p.w, height: p.h },
        w: p.w,
        h: p.h,
        localX: p.localX,
        localY: p.localY,
        ignorePieceIndex: -1,
        rollWidthMm: 2000,
        rollLengthMm: 2000,
        trimStartMm: 0,
        pieceGapMm: p.pieceGapMm,
        defects: [],
        placedPieces
      };
      expect(validateRollPlacement(params)).toEqual(oracleValidateRollPlacement(params));
    }
  });

  it('500 件画板下 90° 旋转 (tryRotatePlacedPiece) 与暴力神谕一致', () => {
    const placedPieces = buildDense500Board(778899);
    // 确保其中既有可成功旋转件，也有旋转后碰撞件
    placedPieces[12] = {
      index: 12,
      name: 'ROT-OK',
      x: 1900,
      y: 3500,
      width: 100,
      height: 220,
      shape: { type: 'RECTANGLE', width: 100, height: 220 }
    };
    placedPieces[13] = {
      index: 13,
      name: 'ROT-POLY',
      x: 1900,
      y: 3800,
      width: 120,
      height: 160,
      shape: makeTriangleShape(120, 160)
    };

    for (const idx of [0, 5, 12, 13, 17, 100, 250, 499]) {
      const target = placedPieces[idx];
      const res = tryRotatePlacedPiece({
        target: {
          name: target.name,
          x: target.x,
          y: target.y,
          w: target.width,
          l: target.height,
          rotationDegrees: 0,
          shape: target.shape,
          allowRotation: true
        },
        pieceIndex: target.index,
        demand: { allowRotation: true },
        placedPieces,
        rollWidthMm: 2400,
        rollLengthMm: 4200,
        trimStartMm: 10,
        trimEdgesMm: { left: 10, right: 10, top: 10, bottom: 10 },
        pieceGapMm: 4,
        defects: [{ id: 1, x: 500, y: 800, w: 60, h: 40, margin: 10 }]
      });

      if (res.ok) {
        const oracle = oracleValidateRollPlacement({
          shape: res.rotatedShape,
          w: res.rotatedShape.width,
          h: res.rotatedShape.height,
          localX: res.nextX,
          localY: res.nextY,
          ignorePieceIndex: target.index,
          rollWidthMm: 2400,
          rollLengthMm: 4200,
          trimStartMm: 10,
          trimEdgesMm: { left: 10, right: 10, top: 10, bottom: 10 },
          pieceGapMm: 4,
          defects: [{ id: 1, x: 500, y: 800, w: 60, h: 40, margin: 10 }],
          placedPieces
        });
        expect(oracle.ok).toBe(true);
        expect(res.stepDeg).toBe(90);
      } else {
        // 验证拒绝原因在对应神谕中也确为不可行（若旋转后尺寸未超限）
        const rotW = target.shape?.type === 'POLYGON' ? target.height : target.height;
        const rotH = target.width;
        if (rotW <= 2380.5 && rotH <= 4180) {
          const cx = target.x + target.width / 2;
          const cy = target.y + target.height / 2;
          const nextX = Math.max(10, Math.min(2390 - rotW, Math.round((cx - rotW / 2) * 10) / 10));
          const nextY = Math.max(10, Math.min(4190 - rotH, Math.round((cy - rotH / 2) * 10) / 10));
          const oracle = oracleValidateRollPlacement({
            shape:
              target.shape?.type === 'POLYGON'
                ? {
                    type: 'POLYGON',
                    width: rotW,
                    height: rotH,
                    vertices: target.shape.vertices!.map((pt) => ({ x: target.height - pt.y, y: pt.x }))
                  }
                : { type: 'RECTANGLE', width: rotW, height: rotH },
            w: rotW,
            h: rotH,
            localX: nextX,
            localY: nextY,
            ignorePieceIndex: target.index,
            rollWidthMm: 2400,
            rollLengthMm: 4200,
            trimStartMm: 10,
            trimEdgesMm: { left: 10, right: 10, top: 10, bottom: 10 },
            pieceGapMm: 4,
            defects: [{ id: 1, x: 500, y: 800, w: 60, h: 40, margin: 10 }],
            placedPieces
          });
          expect(oracle.ok).toBe(false);
        }
      }
    }
  });

  it('精确贴边与碰撞公差边界 (0mm / 0.3mm / 10mm 刀缝，容差内外 0.01mm) 与越界拦截', () => {
    // >= 16 件确保走空间网格路径，且锚定件放在网格边界 200mm 附近
    const placedPieces: ValidationPlacedPiece[] = Array.from({ length: 24 }, (_, i) => ({
      index: i,
      name: `ANCHOR-${i}`,
      x: i === 0 ? 100 : 1000 + (i % 4) * 250,
      y: i === 0 ? 100 : 200 + Math.floor(i / 4) * 250,
      width: 100,
      height: 100
    }));

    const checkEdge = (localX: number, localY: number, pieceGapMm: number, expectedOk: boolean) => {
      const params: ValidateRollPlacementParams = {
        shape: { type: 'RECTANGLE', width: 80, height: 80 },
        w: 80,
        h: 80,
        localX,
        localY,
        ignorePieceIndex: -1,
        rollWidthMm: 3000,
        rollLengthMm: 3000,
        trimStartMm: 0,
        pieceGapMm,
        defects: [],
        placedPieces
      };
      const res = validateRollPlacement(params);
      const oracle = oracleValidateRollPlacement(params);
      expect(res).toEqual(oracle);
      expect(res.ok).toBe(expectedOk);
    };

    // gap=0: pad = -0.5 -> 贴边 x=200 (ok), 侵入 0.5mm x=199.5 (ok), 侵入 0.51mm x=199.49 (err)
    checkEdge(200, 100, 0, true);
    checkEdge(199.5, 100, 0, true);
    checkEdge(199.49, 100, 0, false);

    // Y 轴贴边与容差边界
    checkEdge(100, 200, 0, true);
    checkEdge(100, 199.5, 0, true);
    checkEdge(100, 199.49, 0, false);

    // gap=0.3: pad = -0.2 -> 侵入 0.2mm x=199.8 (ok), 侵入 0.21mm x=199.79 (err)
    checkEdge(199.8, 100, 0.3, true);
    checkEdge(199.79, 100, 0.3, false);

    // gap=10: pad = 9.5 -> 间隔 10mm x=210 (ok), 容差边界 x=209.5 (ok), 越界 x=209.49 (err)
    checkEdge(210, 100, 10, true);
    checkEdge(209.5, 100, 10, true);
    checkEdge(209.49, 100, 10, false);

    // 越界拦截（左右/上下修边、切头、卷宽/卷长超限）
    const oobCases: ValidateRollPlacementParams[] = [
      {
        shape: { type: 'RECTANGLE', width: 990, height: 100 },
        w: 990,
        h: 100,
        localX: 10,
        localY: 100,
        ignorePieceIndex: -1,
        rollWidthMm: 1000,
        rollLengthMm: 2000,
        trimStartMm: 0,
        trimEdgesMm: { left: 10, right: 10 },
        pieceGapMm: 0,
        defects: [],
        placedPieces
      },
      {
        shape: { type: 'RECTANGLE', width: 100, height: 100 },
        w: 100,
        h: 100,
        localX: 9.4,
        localY: 100,
        ignorePieceIndex: -1,
        rollWidthMm: 1000,
        rollLengthMm: 2000,
        trimStartMm: 0,
        trimEdgesMm: { left: 10 },
        pieceGapMm: 0,
        defects: [],
        placedPieces
      },
      {
        shape: { type: 'RECTANGLE', width: 100, height: 100 },
        w: 100,
        h: 100,
        localX: 890.6,
        localY: 100,
        ignorePieceIndex: -1,
        rollWidthMm: 1000,
        rollLengthMm: 2000,
        trimStartMm: 0,
        trimEdgesMm: { right: 10 },
        pieceGapMm: 0,
        defects: [],
        placedPieces
      },
      {
        shape: { type: 'RECTANGLE', width: 100, height: 100 },
        w: 100,
        h: 100,
        localX: 50,
        localY: 19.4,
        ignorePieceIndex: -1,
        rollWidthMm: 1000,
        rollLengthMm: 2000,
        trimStartMm: 20,
        pieceGapMm: 0,
        defects: [],
        placedPieces
      },
      {
        shape: { type: 'RECTANGLE', width: 100, height: 100 },
        w: 100,
        h: 100,
        localX: 50,
        localY: 1890.6,
        ignorePieceIndex: -1,
        rollWidthMm: 1000,
        rollLengthMm: 2000,
        trimStartMm: 0,
        trimEdgesMm: { bottom: 10 },
        pieceGapMm: 0,
        defects: [],
        placedPieces
      }
    ];
    for (const c of oobCases) {
      const res = validateRollPlacement(c);
      expect(res).toEqual(oracleValidateRollPlacement(c));
      expect(res.ok).toBe(false);
    }
  });
});
