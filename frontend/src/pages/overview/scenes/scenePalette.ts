export interface TextileThemePalette {
  paper: string;
  cloth: string;
  clothAlt: string;
  grid: string;
  ink: string;
  muted: string;
  accent: string;
  accentSoft: string;
  sky: string;
  skySoft: string;
  mint: string;
  mintSoft: string;
  amber: string;
  amberSoft: string;
  danger: string;
  dangerSoft: string;
  border: string;
}

export function getPalette(dark: boolean): TextileThemePalette {
  if (dark) {
    return {
      paper: '#0f172a',
      cloth: '#141f35',
      clothAlt: '#1b2942',
      grid: 'rgba(148, 163, 184, 0.09)',
      ink: '#f1f5f9',
      muted: '#94a3b8',
      accent: '#818cf8',
      accentSoft: 'rgba(129, 140, 248, 0.22)',
      sky: '#60a5fa',
      skySoft: 'rgba(96, 165, 250, 0.20)',
      mint: '#34d399',
      mintSoft: 'rgba(52, 211, 153, 0.20)',
      amber: '#fbbf24',
      amberSoft: 'rgba(251, 191, 36, 0.19)',
      danger: '#f87171',
      dangerSoft: 'rgba(248, 113, 113, 0.20)',
      border: 'rgba(148, 163, 184, 0.24)'
    };
  }
  return {
    paper: '#ffffff',
    cloth: '#f8fafc',
    clothAlt: '#f1f5f9',
    grid: 'rgba(15, 23, 42, 0.05)',
    ink: '#0f172a',
    muted: '#64748b',
    accent: '#5b61f6',
    accentSoft: 'rgba(91, 97, 246, 0.14)',
    sky: '#2563eb',
    skySoft: 'rgba(37, 99, 235, 0.13)',
    mint: '#059669',
    mintSoft: 'rgba(16, 185, 129, 0.15)',
    amber: '#d97706',
    amberSoft: 'rgba(245, 158, 11, 0.15)',
    danger: '#dc2626',
    dangerSoft: 'rgba(239, 68, 68, 0.12)',
    border: 'rgba(15, 23, 42, 0.12)'
  };
}

export function easeOutCubic(x: number): number {
  const c = Math.max(0, Math.min(1, x));
  return 1 - Math.pow(1 - c, 3);
}

export function easeInOutCubic(x: number): number {
  const c = Math.max(0, Math.min(1, x));
  return c < 0.5 ? 4 * c * c * c : 1 - Math.pow(-2 * c + 2, 3) / 2;
}

export function lerp(a: number, b: number, t: number): number {
  return a + (b - a) * t;
}

/**
 * Smooth C1-continuous loop envelope with zero wrap-around jump:
 * 0.00..0.08 rest(0) -> 0.08..0.34 compact(0->1) -> 0.34..0.74 hold(1) ->
 * 0.74..0.94 glide back(1->0) -> 0.94..1.00 rest(0).
 */
export function smoothCycleEnvelope(
  timeSec: number,
  reduced: boolean,
  periodSec = 8.4
): { packT: number; detailT: number } {
  if (reduced) return { packT: 1, detailT: 1 };
  const u = (((timeSec % periodSec) + periodSec) % periodSec) / periodSec;
  let packT = 0;
  if (u < 0.08) {
    packT = 0;
  } else if (u < 0.34) {
    packT = easeInOutCubic((u - 0.08) / 0.26);
  } else if (u < 0.74) {
    packT = 1;
  } else if (u < 0.94) {
    packT = 1 - easeInOutCubic((u - 0.74) / 0.20);
  } else {
    packT = 0;
  }

  let detailT = 0;
  if (u >= 0.32 && u < 0.44) {
    detailT = easeOutCubic((u - 0.32) / 0.12);
  } else if (u >= 0.44 && u < 0.66) {
    detailT = 1;
  } else if (u >= 0.66 && u < 0.75) {
    detailT = 1 - easeInOutCubic((u - 0.66) / 0.09);
  }
  return { packT, detailT };
}

export function drawPieceLabel(
  ctx: CanvasRenderingContext2D, label: string, shortLabel: string,
  x: number, y: number, width: number
) {
  const text = ctx.measureText(label).width <= width ? label : shortLabel;
  if (ctx.measureText(text).width <= width) ctx.fillText(text, x, y);
}

export function drawDraftingMat(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  pal: TextileThemePalette,
  label: string,
  rightBadge?: string
) {
  ctx.fillStyle = pal.cloth;
  ctx.fillRect(x, y, w, h);

  // Crisp CAD engineering grid
  ctx.strokeStyle = pal.grid;
  ctx.lineWidth = 1;
  const step = 20;
  ctx.beginPath();
  for (let gx = x + step; gx < x + w; gx += step) {
    ctx.moveTo(gx, y);
    ctx.lineTo(gx, y + h);
  }
  for (let gy = y + step; gy < y + h; gy += step) {
    ctx.moveTo(x, gy);
    ctx.lineTo(x + w, gy);
  }
  ctx.stroke();

  // Subtle selvedge allowance lines (top & bottom)
  ctx.strokeStyle = pal.accent;
  ctx.globalAlpha = 0.28;
  ctx.setLineDash([4, 4]);
  ctx.beginPath();
  ctx.moveTo(x, y + 7);
  ctx.lineTo(x + w, y + 7);
  ctx.moveTo(x, y + h - 7);
  ctx.lineTo(x + w, y + h - 7);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.globalAlpha = 1;

  ctx.strokeStyle = pal.border;
  ctx.lineWidth = 1;
  ctx.strokeRect(x, y, w, h);

  // Calibration ticks along top edge
  ctx.strokeStyle = pal.muted;
  ctx.globalAlpha = 0.45;
  ctx.beginPath();
  const tickStep = Math.max(24, Math.floor(w / 14));
  for (let tx = x; tx <= x + w; tx += tickStep) {
    ctx.moveTo(tx, y);
    ctx.lineTo(tx, y - 4);
  }
  ctx.stroke();
  ctx.globalAlpha = 1;

  ctx.fillStyle = pal.muted;
  ctx.font = '500 10px "JetBrains Mono", Consolas, monospace';
  ctx.textAlign = 'left';
  ctx.fillText(label, x + 2, y - 8);

  if (rightBadge && ctx.measureText(label).width + ctx.measureText(rightBadge).width + 16 <= w) {
    ctx.fillStyle = pal.accent;
    ctx.textAlign = 'right';
    ctx.fillText(rightBadge, x + w - 2, y - 8);
  }
}

export function drawGrainArrow(
  ctx: CanvasRenderingContext2D,
  cx: number,
  cy: number,
  len: number,
  color: string,
  flipped = false
) {
  ctx.save();
  ctx.translate(cx, cy);
  if (flipped) ctx.rotate(Math.PI);
  ctx.strokeStyle = color;
  ctx.fillStyle = color;
  ctx.lineWidth = 1.1;
  ctx.beginPath();
  ctx.moveTo(-len * 0.5, 0);
  ctx.lineTo(len * 0.5, 0);
  ctx.moveTo(len * 0.5 - 4, -2.5);
  ctx.lineTo(len * 0.5, 0);
  ctx.lineTo(len * 0.5 - 4, 2.5);
  ctx.stroke();
  ctx.restore();
}
