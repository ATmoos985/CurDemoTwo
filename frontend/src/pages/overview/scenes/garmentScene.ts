import type { BrandDrawFn } from '../BrandCanvas';
import {
  drawDraftingMat,
  drawGrainArrow,
  drawPieceLabel,
  easeInOutCubic,
  easeOutCubic,
  getPalette,
  lerp
} from './scenePalette';

type Pt = [number, number];
type ToneKey = 'accent' | 'sky' | 'amber' | 'mint';

interface InterlockPiece {
  label: string;
  /** Compacted (tight) normalized polygon vertices inside 0..0.75 x 0.05..0.95 */
  pts: Pt[];
  /** Loose starting offset (delta in normalized bed coords) before compaction */
  looseDx: number;
  looseDy: number;
  /** Optional 180-deg half-turn animation during interlock */
  rotStartDeg?: number;
  tone: ToneKey;
  /** Gap-fill piece flies in after main compaction */
  isGapFill?: boolean;
  halfTurn?: boolean;
}

/**
 * 13 tightly interlocking CAD garment pieces (crisp pattern silhouettes with armhole/neckline
 * concavities) that pack from 95% loose spread down to 74% compacted marker length,
 * leaving a clean 24% saved-cloth / reusable remnant strip on the right.
 */
const INTERLOCK_PIECES: InterlockPiece[] = [
  // Row 1 (top half, y: 0.055 .. 0.495)
  {
    label: '前片 M',
    pts: [
      [0.012, 0.058], [0.165, 0.058], [0.185, 0.105], [0.215, 0.135],
      [0.215, 0.375], [0.190, 0.435], [0.165, 0.485], [0.012, 0.485]
    ],
    looseDx: 0.015,
    looseDy: 0.0,
    tone: 'accent'
  },
  {
    label: '后片 M',
    pts: [
      [0.222, 0.058], [0.395, 0.058], [0.395, 0.485], [0.222, 0.485],
      [0.198, 0.435], [0.224, 0.375], [0.224, 0.135], [0.196, 0.102]
    ],
    looseDx: 0.068,
    looseDy: -0.01,
    tone: 'sky'
  },
  {
    label: '前片 L',
    pts: [
      [0.402, 0.058], [0.560, 0.058], [0.582, 0.115], [0.608, 0.150],
      [0.608, 0.370], [0.580, 0.435], [0.555, 0.485], [0.402, 0.485]
    ],
    looseDx: 0.135,
    looseDy: 0.008,
    tone: 'accent'
  },
  {
    label: '帽片 L',
    pts: [
      [0.614, 0.058], [0.732, 0.058], [0.742, 0.175], [0.735, 0.340],
      [0.688, 0.445], [0.614, 0.445], [0.614, 0.150]
    ],
    looseDx: 0.215,
    looseDy: -0.005,
    tone: 'amber'
  },

  // Row 2 (bottom half, y: 0.505 .. 0.942) — interlocking sleeves & hood
  {
    label: '左袖 M',
    pts: [
      [0.012, 0.510], [0.185, 0.510], [0.232, 0.655], [0.212, 0.820],
      [0.165, 0.940], [0.012, 0.940]
    ],
    looseDx: 0.020,
    looseDy: 0.01,
    tone: 'amber'
  },
  {
    label: '右袖 M · 180°',
    pts: [
      [0.242, 0.510], [0.398, 0.510], [0.398, 0.940], [0.176, 0.940],
      [0.222, 0.820], [0.242, 0.655]
    ],
    looseDx: 0.095,
    looseDy: -0.008,
    rotStartDeg: 180,
    halfTurn: true,
    tone: 'amber'
  },
  {
    label: '左袖 L',
    pts: [
      [0.406, 0.510], [0.562, 0.510], [0.602, 0.665], [0.580, 0.825],
      [0.535, 0.940], [0.406, 0.940]
    ],
    looseDx: 0.165,
    looseDy: 0.008,
    tone: 'sky'
  },
  {
    label: '右袖 L · 180°',
    pts: [
      [0.610, 0.510], [0.742, 0.510], [0.742, 0.805], [0.588, 0.805],
      [0.610, 0.665]
    ],
    looseDx: 0.225,
    looseDy: -0.005,
    rotStartDeg: 180,
    halfTurn: true,
    tone: 'sky'
  },

  // Gap-fill small pieces nestled into residual pockets (mint highlight, strictly non-overlapping)
  {
    label: '领口条 · 补缝',
    pts: [
      [0.592, 0.818], [0.742, 0.818], [0.742, 0.940], [0.592, 0.940]
    ],
    looseDx: 0.20,
    looseDy: 0.04,
    tone: 'mint',
    isGapFill: true
  },
  {
    label: '袋布 · 补缝',
    pts: [
      [0.590, 0.454], [0.742, 0.454], [0.742, 0.500], [0.590, 0.500]
    ],
    looseDx: 0.24,
    looseDy: -0.02,
    tone: 'mint',
    isGapFill: true
  }
];

function drawCrispGarmentPiece(
  ctx: CanvasRenderingContext2D,
  piece: InterlockPiece,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  compactT: number,
  gapFillT: number,
  pal: ReturnType<typeof getPalette>
) {
  const activeT = piece.isGapFill ? gapFillT : compactT;
  if (piece.isGapFill && activeT <= 0.02) return;

  const shift = 1 - activeT;
  const dx = piece.looseDx * bw * shift;
  const dy = piece.looseDy * bh * shift;

  const toneMap = {
    accent: { fill: pal.accentSoft, stroke: pal.accent },
    sky: { fill: pal.skySoft, stroke: pal.sky },
    amber: { fill: pal.amberSoft, stroke: pal.amber },
    mint: { fill: pal.mintSoft, stroke: pal.mint }
  }[piece.tone];

  const screenPts = piece.pts.map(([nx, ny]) => ({
    x: bx + nx * bw + dx,
    y: by + ny * bh + dy
  }));

  const cx = screenPts.reduce((s, p) => s + p.x, 0) / screenPts.length;
  const cy = screenPts.reduce((s, p) => s + p.y, 0) / screenPts.length;

  ctx.save();
  if (piece.isGapFill) {
    ctx.globalAlpha = Math.min(1, activeT * 1.15);
  }
  if (piece.rotStartDeg && shift > 0.001) {
    ctx.translate(cx, cy);
    ctx.rotate(((piece.rotStartDeg * shift) * Math.PI) / 180);
    ctx.translate(-cx, -cy);
  }

  ctx.beginPath();
  screenPts.forEach((p, idx) => {
    if (idx === 0) ctx.moveTo(p.x, p.y);
    else ctx.lineTo(p.x, p.y);
  });
  ctx.closePath();

  ctx.fillStyle = toneMap.fill;
  ctx.fill();
  ctx.strokeStyle = toneMap.stroke;
  ctx.lineWidth = piece.isGapFill ? 1.5 : 1.35;
  ctx.stroke();

  // Tiny CAD notch tick on the first straight edge
  if (screenPts.length >= 2) {
    const a = screenPts[0];
    const b = screenPts[1];
    const mx = (a.x + b.x) / 2;
    const my = (a.y + b.y) / 2;
    ctx.beginPath();
    ctx.moveTo(mx, my);
    ctx.lineTo(mx, my + 4);
    ctx.stroke();
  }

  const pieceHeight =
    Math.max(...screenPts.map(p => p.y)) - Math.min(...screenPts.map(p => p.y));
  const pieceWidth =
    Math.max(...screenPts.map(p => p.x)) - Math.min(...screenPts.map(p => p.x));

  if (pieceWidth > 42 && pieceHeight > 18) {
    ctx.fillStyle = pal.ink;
    ctx.font = pieceHeight < 28
      ? '500 9.5px "Microsoft YaHei UI", "PingFang SC", sans-serif'
      : '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    const shortName = piece.label.split(' · ')[0];
    drawPieceLabel(ctx, piece.label, shortName, cx, pieceHeight < 34 ? cy + 3.5 : cy - 2, pieceWidth * 0.80);

    if (pieceHeight >= 38) {
      drawGrainArrow(ctx, cx, cy + 9, Math.min(24, pieceWidth * 0.35), toneMap.stroke, piece.halfTurn);
    }
  }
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
  const cycle = reduced ? 5.6 : timeSec % 7.2;

  // Phase 1 (0..1.0): loose spread; Phase 2 (1.0..3.2): tight compaction;
  // Phase 3 (3.2..4.4): gap-fill inserts; Phase 4 (4.4..7.2): compacted hold + saved cloth highlight
  const compactT = reduced ? 1 : easeInOutCubic((cycle - 0.9) / 2.3);
  const gapFillT = reduced ? 1 : easeOutCubic((cycle - 3.1) / 1.1);
  const savedGlowT = reduced ? 1 : easeOutCubic((cycle - 3.6) / 0.9);

  const stageText =
    compactT < 0.08
      ? '初始散排 · 待压缩'
      : compactT < 0.96
      ? '紧窗咬合压紧中...'
      : gapFillT < 0.95
      ? '小片补缝嵌入死角'
      : '压紧完成 · 右侧省布可回用';

  drawDraftingMat(
    ctx,
    bx,
    by,
    bw,
    bh,
    pal,
    bw < 480 ? `衣片 · 门幅 ${widthLabel}` : `DXF MARKER · 门幅 ${widthLabel} · 经向 0°`,
    bw < 480 ? undefined : stageText
  );

  // Dynamic marker boundary line sliding left from 96% -> 75%
  const markerEndFrac = lerp(0.965, 0.752, compactT);
  const markerEndX = bx + bw * markerEndFrac;

  // Saved cloth / remnant zone on the right after compaction
  if (savedGlowT > 0.02) {
    const remX = markerEndX + 4;
    const remW = bx + bw - remX - 4;
    if (remW > 36) {
      ctx.save();
      ctx.globalAlpha = savedGlowT;
      ctx.fillStyle = pal.mintSoft;
      ctx.fillRect(remX, by + 10, remW, bh - 20);
      ctx.strokeStyle = pal.mint;
      ctx.lineWidth = 1.25;
      ctx.setLineDash([5, 3]);
      ctx.strokeRect(remX, by + 10, remW, bh - 20);
      ctx.setLineDash([]);

      ctx.fillStyle = pal.mint;
      ctx.font = '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      drawPieceLabel(ctx, '省布余料区', '余料', remX + remW / 2, by + bh / 2 - 4, remW - 6);
      if (bw >= 480) {
        ctx.font = '500 9.5px "JetBrains Mono", Consolas, monospace';
        drawPieceLabel(ctx, 'COMPACTED', '', remX + remW / 2, by + bh / 2 + 11, remW - 6);
      }
      ctx.restore();
    }
  }

  // Draw all tightly interlocking pieces
  ctx.save();
  ctx.beginPath();
  ctx.rect(bx + 1, by + 1, bw - 2, bh - 2);
  ctx.clip();

  for (const piece of INTERLOCK_PIECES) {
    drawCrispGarmentPiece(ctx, piece, bx, by, bw, bh, compactT, gapFillT, pal);
  }

  // Active compaction laser sweep pushing pieces leftward
  if (!reduced && compactT > 0.02 && compactT < 0.99) {
    const grad = ctx.createLinearGradient(markerEndX - 18, 0, markerEndX + 2, 0);
    grad.addColorStop(0, 'rgba(91, 97, 246, 0)');
    grad.addColorStop(1, pal.accentSoft);
    ctx.fillStyle = grad;
    ctx.fillRect(markerEndX - 18, by + 8, 20, bh - 16);
  }

  // Marker tail boundary vertical rule
  ctx.strokeStyle = pal.accent;
  ctx.lineWidth = 1.6;
  ctx.beginPath();
  ctx.moveTo(markerEndX, by + 6);
  ctx.lineTo(markerEndX, by + bh - 6);
  ctx.stroke();

  ctx.restore();

  // Bottom ruler showing dynamic compaction length
  const currentLenMm = Math.round(lerp(2480, 1920, compactT));
  ctx.fillStyle = pal.muted;
  ctx.font = '10px "JetBrains Mono", Consolas, monospace';
  ctx.textAlign = 'left';
  ctx.fillText(`排料占长 ${currentLenMm} mm`, bx + 4, by + bh + 14);
  ctx.textAlign = 'right';
  if (bw >= 480) ctx.fillText('M+L 混码咬合 · 180° 对插 · 补缝零空洞', bx + bw - 4, by + bh + 14);
}

export function createGarmentScenarioDraw(widthMm: number): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);

    const padX = 20;
    const padY = 28;
    const bedW = w - padX * 2;
    const bedH = h - padY * 2;
    drawGarmentMarkerBed(ctx, padX, padY, bedW, bedH, t, dark, reduced, `${widthMm} mm`);
  };
}
