export interface TextileThemePalette {
  paper: string;
  cloth: string;
  clothAlt: string;
  grid: string;
  ink: string;
  muted: string;
  cinnabar: string;
  cinnabarSoft: string;
  indigo: string;
  indigoSoft: string;
  brass: string;
  sage: string;
  sageSoft: string;
}

export function getPalette(dark: boolean): TextileThemePalette {
  if (dark) {
    return {
      paper: '#171C21',
      cloth: '#1E242B',
      clothAlt: '#262E36',
      grid: 'rgba(226, 220, 208, 0.08)',
      ink: '#F2ECE0',
      muted: '#BAC2CC',
      cinnabar: '#EE7A66',
      cinnabarSoft: 'rgba(238, 122, 102, 0.20)',
      indigo: '#8CB6E0',
      indigoSoft: 'rgba(140, 182, 224, 0.22)',
      brass: '#E2C383',
      sage: '#82CFA9',
      sageSoft: 'rgba(130, 207, 169, 0.22)'
    };
  }
  return {
    paper: '#F7F3EA',
    cloth: '#EFE8DA',
    clothAlt: '#FAF8F4',
    grid: 'rgba(28, 26, 24, 0.06)',
    ink: '#1C1A18',
    muted: '#575046',
    cinnabar: '#9B2C2C',
    cinnabarSoft: 'rgba(155, 44, 44, 0.13)',
    indigo: '#1F3A5F',
    indigoSoft: 'rgba(31, 58, 95, 0.14)',
    brass: '#9E7936',
    sage: '#225943',
    sageSoft: 'rgba(34, 89, 67, 0.16)'
  };
}

export function easeOutCubic(x: number): number {
  const c = Math.max(0, Math.min(1, x));
  return 1 - Math.pow(1 - c, 3);
}

export function drawDraftingMat(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  pal: TextileThemePalette,
  label: string
) {
  ctx.fillStyle = pal.cloth;
  ctx.fillRect(x, y, w, h);

  // Subtle woven linen grain
  ctx.strokeStyle = pal.grid;
  ctx.lineWidth = 1;
  const step = 22;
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

  // Selvedge bands top and bottom
  ctx.strokeStyle = pal.cinnabar;
  ctx.globalAlpha = 0.45;
  ctx.setLineDash([4, 4]);
  ctx.beginPath();
  ctx.moveTo(x, y + 9);
  ctx.lineTo(x + w, y + 9);
  ctx.moveTo(x, y + h - 9);
  ctx.lineTo(x + w, y + h - 9);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.globalAlpha = 1;

  ctx.strokeStyle = pal.ink;
  ctx.globalAlpha = 0.25;
  ctx.strokeRect(x, y, w, h);
  ctx.globalAlpha = 1;

  // Fine calibration ticks along top border (0mm .. width)
  ctx.strokeStyle = pal.muted;
  ctx.globalAlpha = 0.55;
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
  ctx.lineWidth = 1.2;
  ctx.beginPath();
  ctx.moveTo(-len * 0.5, 0);
  ctx.lineTo(len * 0.5, 0);
  ctx.moveTo(len * 0.5 - 5, -3);
  ctx.lineTo(len * 0.5, 0);
  ctx.lineTo(len * 0.5 - 5, 3);
  ctx.stroke();
  ctx.restore();
}
