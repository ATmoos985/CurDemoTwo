import type { BrandDrawFn } from '../BrandCanvas';
import { drawDraftingMat, easeOutCubic, getPalette } from './scenePalette';

interface RectPiece {
  label: string;
  x: number;
  y: number;
  w: number;
  h: number;
  tone: 'indigo' | 'cinnabar' | 'sage' | 'brass';
  delay: number;
}

const CURTAIN_PIECES: RectPiece[] = [
  { label: '主帘 A · 2650mm', x: 0.025, y: 0.10, w: 0.295, h: 0.78, tone: 'indigo', delay: 0.0 },
  { label: '主帘 B · 2650mm', x: 0.335, y: 0.10, w: 0.285, h: 0.50, tone: 'indigo', delay: 0.16 },
  { label: '窗幔 · 横裁', x: 0.335, y: 0.63, w: 0.22, h: 0.25, tone: 'brass', delay: 0.30 },
  { label: '抱枕面 ×2', x: 0.645, y: 0.10, w: 0.18, h: 0.30, tone: 'brass', delay: 0.44 },
  { label: '绑带 ×4', x: 0.645, y: 0.70, w: 0.18, h: 0.18, tone: 'sage', delay: 0.56 },
  { label: '余料回库', x: 0.85, y: 0.10, w: 0.125, h: 0.78, tone: 'sage', delay: 0.70 }
];

export function drawCurtainSlittingBed(
  ctx: CanvasRenderingContext2D,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  timeSec: number,
  dark: boolean,
  reduced: boolean,
  widthLabel = '2800 mm'
) {
  const pal = getPalette(dark);
  drawDraftingMat(ctx, bx, by, bw, bh, pal, `CURTAIN BED · 幅宽 ${widthLabel} · 留边/避疵 20mm`);

  const cycle = reduced ? 3.4 : timeSec % 6.2;
  const rollProgress = reduced ? 1 : easeOutCubic(Math.min(1, cycle / 0.85));

  ctx.save();
  ctx.beginPath();
  ctx.rect(bx, by, bw * rollProgress, bh);
  ctx.clip();

  // Defect exclusion buffer zone cleanly placed between 抱枕面 (y<=0.40) and 绑带 (y>=0.70)
  const defCx = bx + bw * 0.74;
  const defCy = by + bh * 0.55;
  const flawLabel = bw < 520 ? '避疵 20mm' : '疵点 20mm 禁入';
  ctx.font = '600 10px "Microsoft YaHei UI", "PingFang SC", sans-serif';
  const labelW = ctx.measureText(flawLabel).width;
  const defRx = Math.min(bw * 0.145, Math.max(40, labelW / 2 + 16));
  const defRy = Math.max(15, bh * 0.085);

  ctx.fillStyle = pal.cinnabarSoft;
  ctx.beginPath();
  ctx.ellipse(defCx, defCy, defRx, defRy, 0, 0, Math.PI * 2);
  ctx.fill();
  ctx.strokeStyle = pal.cinnabar;
  ctx.setLineDash([4, 3]);
  ctx.lineWidth = 1.25;
  ctx.stroke();
  ctx.setLineDash([]);

  // Flaw center dot (left of text, inside ellipse)
  const dotX = defCx - labelW / 2 - 7;
  ctx.fillStyle = pal.cinnabar;
  ctx.beginPath();
  ctx.arc(dotX, defCy, 3, 0, Math.PI * 2);
  ctx.fill();

  ctx.textAlign = 'center';
  ctx.fillText(flawLabel, defCx + 4, defCy + 3.5);

  // Guillotine through-cut line
  const cutX = bx + bw * 0.632;
  ctx.strokeStyle = pal.cinnabar;
  ctx.globalAlpha = 0.55;
  ctx.setLineDash([6, 4]);
  ctx.beginPath();
  ctx.moveTo(cutX, by + 10);
  ctx.lineTo(cutX, by + bh - 10);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.globalAlpha = 1;

  for (const p of CURTAIN_PIECES) {
    const local = reduced ? 1 : easeOutCubic((cycle - 0.12 - p.delay * 0.72) / 0.65);
    const alpha = Math.max(0.45, local);
    const tone = {
      indigo: { fill: pal.indigoSoft, stroke: pal.indigo },
      cinnabar: { fill: pal.cinnabarSoft, stroke: pal.cinnabar },
      sage: { fill: pal.sageSoft, stroke: pal.sage },
      brass: { fill: 'rgba(184, 151, 88, 0.20)', stroke: pal.brass }
    }[p.tone];

    const px = bx + p.x * bw;
    const py = by + p.y * bh - (1 - local) * 10;
    const pw = p.w * bw;
    const ph = p.h * bh;

    ctx.save();
    ctx.globalAlpha = alpha;
    ctx.fillStyle = tone.fill;
    ctx.fillRect(px, py, pw, ph);
    ctx.strokeStyle = tone.stroke;
    ctx.lineWidth = 1.4;
    if (p.label === '余料回库') {
      ctx.setLineDash([5, 3]);
    }
    ctx.strokeRect(px, py, pw, ph);
    ctx.setLineDash([]);

    ctx.fillStyle = pal.ink;
    ctx.font = '600 11px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText(p.label, px + pw / 2, py + ph / 2 + 4);
    ctx.restore();
  }

  ctx.restore();

  ctx.fillStyle = pal.muted;
  ctx.font = '10px "JetBrains Mono", Consolas, monospace';
  ctx.textAlign = 'left';
  ctx.fillText('2D 贯通套裁 + 避疵', bx + 4, by + bh + 14);
  ctx.textAlign = 'right';
  ctx.fillText('1D 并卷分条 · 10mm 步长', bx + bw - 4, by + bh + 14);
}

export function createCurtainScenarioDraw(widthMm: number): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);

    const padX = 24;
    const padY = 30;
    const bedW = w - padX * 2;
    const bedH = h - padY * 2;
    drawCurtainSlittingBed(ctx, padX, padY, bedW, bedH, t, dark, reduced, `${widthMm} mm`);
  };
}
