import type { BrandDrawFn } from '../BrandCanvas';
import { drawDraftingMat, drawGrainArrow, easeOutCubic, getPalette } from './scenePalette';

type Pt = [number, number];

interface GarmentCurvePiece {
  label: string;
  pts: Pt[];
  fill: 'indigo' | 'cinnabar' | 'sage' | 'brass';
  delay: number;
  offsetX: number;
  offsetY: number;
  halfTurn?: boolean;
  labelPos?: Pt;
}

// Curved garment pattern pieces (normalized 0..1 within safe selvedge margin 0.08..0.90)
const BODICE_FRONT: Pt[] = [
  [0.025, 0.11], [0.16, 0.11], [0.21, 0.14], [0.26, 0.20], [0.275, 0.28],
  [0.255, 0.37], [0.245, 0.45], [0.025, 0.45]
];

const BODICE_BACK: Pt[] = [
  [0.295, 0.11], [0.495, 0.11], [0.495, 0.45], [0.295, 0.45],
  [0.305, 0.35], [0.335, 0.24], [0.305, 0.16]
];

const SLEEVE_A: Pt[] = [
  [0.03, 0.51], [0.24, 0.51], [0.30, 0.61], [0.32, 0.72], [0.26, 0.86], [0.05, 0.86]
];

const SLEEVE_B: Pt[] = [
  [0.35, 0.51], [0.56, 0.51], [0.59, 0.67], [0.57, 0.86], [0.37, 0.86], [0.33, 0.70]
];

const HOOD_L: Pt[] = [
  [0.52, 0.11], [0.71, 0.11], [0.75, 0.21], [0.74, 0.34], [0.66, 0.45], [0.52, 0.45]
];

const COLLAR_BAND: Pt[] = [
  [0.62, 0.51], [0.95, 0.51], [0.95, 0.65], [0.62, 0.65]
];

const GAP_FILL_CUFF: Pt[] = [
  [0.62, 0.69], [0.80, 0.69], [0.80, 0.86], [0.62, 0.86]
];

const GAP_FILL_POCKET: Pt[] = [
  [0.78, 0.11], [0.96, 0.11], [0.96, 0.40], [0.87, 0.45], [0.78, 0.40]
];

const GARMENT_PIECES: GarmentCurvePiece[] = [
  { label: '前片 M', pts: BODICE_FRONT, fill: 'indigo', delay: 0.0, offsetX: -30, offsetY: -16 },
  { label: '后片 M', pts: BODICE_BACK, fill: 'indigo', delay: 0.12, offsetX: 24, offsetY: -18 },
  { label: '左袖 · 对称', pts: SLEEVE_A, fill: 'brass', delay: 0.24, offsetX: -24, offsetY: 16 },
  { label: '右袖 · 镜像', pts: SLEEVE_B, fill: 'brass', delay: 0.36, offsetX: 16, offsetY: 20, halfTurn: true },
  { label: '帽片 L', pts: HOOD_L, fill: 'cinnabar', delay: 0.48, offsetX: 26, offsetY: -14 },
  { label: '领口条', pts: COLLAR_BAND, fill: 'indigo', delay: 0.60, offsetX: 34, offsetY: 10 },
  { label: '袋布 · 补缝', pts: GAP_FILL_POCKET, fill: 'sage', delay: 0.72, offsetX: 28, offsetY: -12 },
  { label: '袖口 · 补缝', pts: GAP_FILL_CUFF, fill: 'sage', delay: 0.84, offsetX: 24, offsetY: 14 }
];

function drawSmoothClosedContour(ctx: CanvasRenderingContext2D, pts: Array<{ x: number; y: number }>) {
  const n = pts.length;
  if (n < 3) return;
  const mid = (a: { x: number; y: number }, b: { x: number; y: number }) => ({
    x: (a.x + b.x) / 2,
    y: (a.y + b.y) / 2
  });
  const start = mid(pts[n - 1], pts[0]);
  ctx.beginPath();
  ctx.moveTo(start.x, start.y);
  for (let i = 0; i < n; i++) {
    const curr = pts[i];
    const next = pts[(i + 1) % n];
    const m = mid(curr, next);
    ctx.quadraticCurveTo(curr.x, curr.y, m.x, m.y);
  }
  ctx.closePath();
}

function drawNotchTicks(ctx: CanvasRenderingContext2D, pts: Array<{ x: number; y: number }>, color: string) {
  ctx.save();
  ctx.strokeStyle = color;
  ctx.lineWidth = 1.2;
  for (let i = 0; i < pts.length; i += 2) {
    const a = pts[i];
    const b = pts[(i + 1) % pts.length];
    const mx = (a.x + b.x) / 2;
    const my = (a.y + b.y) / 2;
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const len = Math.hypot(dx, dy) || 1;
    const nx = (-dy / len) * 4;
    const ny = (dx / len) * 4;
    ctx.beginPath();
    ctx.moveTo(mx, my);
    ctx.lineTo(mx + nx, my + ny);
    ctx.stroke();
  }
  ctx.restore();
}

function drawPolyPiece(
  ctx: CanvasRenderingContext2D,
  piece: GarmentCurvePiece,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  progress: number,
  pal: ReturnType<typeof getPalette>
) {
  const ease = easeOutCubic(progress);
  const dx = piece.offsetX * (1 - ease);
  const dy = piece.offsetY * (1 - ease);

  const colorMap = {
    indigo: { fill: pal.indigoSoft, stroke: pal.indigo },
    cinnabar: { fill: pal.cinnabarSoft, stroke: pal.cinnabar },
    sage: { fill: pal.sageSoft, stroke: pal.sage },
    brass: { fill: 'rgba(184, 151, 88, 0.20)', stroke: pal.brass }
  }[piece.fill];

  const screenPts = piece.pts.map(([nx, ny]) => ({
    x: bx + nx * bw + dx,
    y: by + ny * bh + dy
  }));

  ctx.save();
  ctx.globalAlpha = Math.max(0.45, ease);
  drawSmoothClosedContour(ctx, screenPts);
  ctx.fillStyle = colorMap.fill;
  ctx.fill();
  ctx.strokeStyle = colorMap.stroke;
  ctx.lineWidth = 1.5;
  ctx.stroke();
  drawNotchTicks(ctx, screenPts, colorMap.stroke);

  const cx = screenPts.reduce((s, p) => s + p.x, 0) / screenPts.length;
  const cy = screenPts.reduce((s, p) => s + p.y, 0) / screenPts.length;
  drawGrainArrow(ctx, cx, cy + 9, 22, colorMap.stroke, piece.halfTurn);

  ctx.fillStyle = pal.ink;
  ctx.font = '600 11px "Microsoft YaHei UI", "PingFang SC", sans-serif';
  ctx.textAlign = 'center';
  ctx.fillText(piece.label, cx, cy - 3);
  ctx.restore();
}

export function drawGarmentMarkerBed(
  ctx: CanvasRenderingContext2D,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  timeSec: number,
  dark: boolean,
  reduced: boolean,
  widthLabel = '1600 mm'
) {
  const pal = getPalette(dark);
  drawDraftingMat(ctx, bx, by, bw, bh, pal, `DXF MARKER · 幅宽 ${widthLabel} · 经向 0°`);

  const cycle = reduced ? 3.2 : timeSec % 6.2;
  const rollProgress = reduced ? 1 : easeOutCubic(Math.min(1, cycle / 1.05));

  ctx.save();
  ctx.beginPath();
  ctx.rect(bx, by, bw * rollProgress, bh);
  ctx.clip();

  for (const piece of GARMENT_PIECES) {
    const localP = reduced ? 1 : Math.max(0, Math.min(1, (cycle - 0.28 - piece.delay) / 0.85));
    drawPolyPiece(ctx, piece, bx, by, bw, bh, localP, pal);
  }

  if (!reduced && cycle > 2.2 && cycle < 4.8) {
    const scanX = bx + ((cycle - 2.2) / 2.6) * bw;
    ctx.strokeStyle = pal.cinnabar;
    ctx.lineWidth = 1.5;
    ctx.globalAlpha = 0.65;
    ctx.beginPath();
    ctx.moveTo(scanX, by + 10);
    ctx.lineTo(scanX, by + bh - 10);
    ctx.stroke();
  }
  ctx.restore();

  if (rollProgress < 0.995) {
    const rx = bx + bw * rollProgress;
    ctx.fillStyle = pal.clothAlt;
    ctx.strokeStyle = pal.brass;
    ctx.lineWidth = 1.5;
    ctx.fillRect(rx - 6, by - 4, 12, bh + 8);
    ctx.strokeRect(rx - 6, by - 4, 12, bh + 8);
  }

  ctx.fillStyle = pal.muted;
  ctx.font = '10px "JetBrains Mono", Consolas, monospace';
  ctx.textAlign = 'left';
  ctx.fillText('0 mm', bx + 4, by + bh + 14);
  ctx.textAlign = 'right';
  ctx.fillText('M+L 混码齐套 · 补缝余隙利用', bx + bw - 4, by + bh + 14);
}

export function createGarmentScenarioDraw(widthMm: number): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);

    const padX = 24;
    const padY = 30;
    const bedW = w - padX * 2;
    const bedH = h - padY * 2;
    drawGarmentMarkerBed(ctx, padX, padY, bedW, bedH, t, dark, reduced, `${widthMm} mm`);
  };
}
