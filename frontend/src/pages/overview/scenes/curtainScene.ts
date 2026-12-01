import type { BrandDrawFn } from '../BrandCanvas';
import { drawDraftingMat, drawPieceLabel, easeInOutCubic, easeOutCubic, getPalette, lerp } from './scenePalette';

interface CurtainRect {
  label: string;
  shortLabel: string;
  /** Tight compacted rect (normalized 0..1) */
  x: number;
  y: number;
  w: number;
  h: number;
  /** Loose starting delta before compaction / defect shift */
  looseDx: number;
  looseDy: number;
  tone: 'accent' | 'sky' | 'amber' | 'mint';
  isRemnant?: boolean;
}

const CURTAIN_PIECES: CurtainRect[] = [
  { label: '主帘 A · 2650mm', shortLabel: '主帘 A', x: 0.012, y: 0.055, w: 0.245, h: 0.890, looseDx: 0.01, looseDy: 0, tone: 'accent' },
  { label: '主帘 B · 2650mm', shortLabel: '主帘 B', x: 0.264, y: 0.055, w: 0.245, h: 0.615, looseDx: 0.05, looseDy: 0, tone: 'sky' },
  { label: '窗幔 · 横裁', shortLabel: '窗幔', x: 0.264, y: 0.682, w: 0.245, h: 0.263, looseDx: 0.05, looseDy: 0.02, tone: 'amber' },
  { label: '短帘 C · 避疵位', shortLabel: '短帘 C', x: 0.516, y: 0.055, w: 0.165, h: 0.440, looseDx: 0.08, looseDy: 0.06, tone: 'sky' },
  { label: '抱枕面 ×2', shortLabel: '抱枕', x: 0.688, y: 0.055, w: 0.145, h: 0.440, looseDx: 0.06, looseDy: 0, tone: 'amber' },
  { label: '绑带 ×4', shortLabel: '绑带', x: 0.516, y: 0.725, w: 0.317, h: 0.220, looseDx: 0.05, looseDy: -0.05, tone: 'mint' },
  { label: '余料回库', shortLabel: '余料', x: 0.842, y: 0.055, w: 0.146, h: 0.890, looseDx: 0.02, looseDy: 0, tone: 'mint', isRemnant: true }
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
  const cycle = reduced ? 5.6 : timeSec % 7.2;

  const packT = reduced ? 1 : easeInOutCubic((cycle - 0.8) / 2.2);
  const cutLineT = reduced ? 1 : easeOutCubic((cycle - 3.0) / 1.4);

  const stageText =
    packT < 0.12
      ? '识别疵点坐标...'
      : packT < 0.96
      ? '避疵绕行与贯通压紧...'
      : '直刀刀序锁定 · 零压疵';

  drawDraftingMat(
    ctx,
    bx,
    by,
    bw,
    bh,
    pal,
    bw < 480 ? `帘片 · 门幅 ${widthLabel}` : `CURTAIN BED · 门幅 ${widthLabel} · 留边/避疵 20mm`,
    bw < 480 ? undefined : stageText
  );

  ctx.save();
  ctx.beginPath();
  ctx.rect(bx + 1, by + 1, bw - 2, bh - 2);
  ctx.clip();

  // Defect exclusion zone nestled cleanly in the band y: 0.51 .. 0.71, x: 0.52 .. 0.83
  const defCx = bx + bw * 0.674;
  const defCy = by + bh * 0.610;
  const flawLabel = bw < 520 ? '避疵 20mm' : '疵点 20mm 禁入区';
  ctx.font = '600 10px "Microsoft YaHei UI", "PingFang SC", sans-serif';
  const labelW = ctx.measureText(flawLabel).width;
  const defRx = Math.min(bw * 0.148, Math.max(42, labelW / 2 + 16));
  const defRy = Math.max(14, bh * 0.088);

  ctx.fillStyle = pal.dangerSoft;
  ctx.beginPath();
  ctx.ellipse(defCx, defCy, defRx, defRy, 0, 0, Math.PI * 2);
  ctx.fill();
  ctx.strokeStyle = pal.danger;
  ctx.setLineDash([4, 3]);
  ctx.lineWidth = 1.25;
  ctx.stroke();
  ctx.setLineDash([]);

  ctx.fillStyle = pal.danger;
  ctx.beginPath();
  ctx.arc(defCx - labelW / 2 - 7, defCy, 3, 0, Math.PI * 2);
  ctx.fill();
  ctx.textAlign = 'center';
  ctx.fillText(flawLabel, defCx + 4, defCy + 3.5);

  // Tightly packed curtain pieces
  for (const p of CURTAIN_PIECES) {
    const tone = {
      accent: { fill: pal.accentSoft, stroke: pal.accent },
      sky: { fill: pal.skySoft, stroke: pal.sky },
      amber: { fill: pal.amberSoft, stroke: pal.amber },
      mint: { fill: pal.mintSoft, stroke: pal.mint }
    }[p.tone];

    const px = bx + (p.x + p.looseDx * (1 - packT)) * bw;
    const py = by + (p.y + p.looseDy * (1 - packT)) * bh;
    const pw = p.w * bw;
    const ph = p.h * bh;

    ctx.save();
    ctx.fillStyle = tone.fill;
    ctx.fillRect(px, py, pw, ph);
    ctx.strokeStyle = tone.stroke;
    ctx.lineWidth = 1.35;
    if (p.isRemnant) ctx.setLineDash([5, 3]);
    ctx.strokeRect(px, py, pw, ph);
    ctx.setLineDash([]);

    ctx.fillStyle = p.isRemnant ? pal.mint : pal.ink;
    ctx.font = '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    drawPieceLabel(ctx, bw < 480 ? p.shortLabel : p.label, p.shortLabel, px + pw / 2, py + ph / 2 + 3.5, pw - 6);
    ctx.restore();
  }

  // Animated guillotine through-cut blade lines (① ② ③)
  if (cutLineT > 0.05) {
    const cuts = [0.260, 0.512, 0.838];
    cuts.forEach((frac, idx) => {
      const segT = Math.max(0, Math.min(1, cutLineT * 3 - idx * 0.7));
      if (segT <= 0.01) return;
      const cx = bx + bw * frac;
      const yStart = by + 7;
      const yEnd = lerp(yStart, by + bh - 7, segT);

      ctx.strokeStyle = pal.accent;
      ctx.lineWidth = 1.4;
      ctx.setLineDash([5, 3]);
      ctx.beginPath();
      ctx.moveTo(cx, yStart);
      ctx.lineTo(cx, yEnd);
      ctx.stroke();
      ctx.setLineDash([]);

      if (segT > 0.85) {
        ctx.fillStyle = pal.accent;
        ctx.beginPath();
        ctx.arc(cx, yStart + 9, 7, 0, Math.PI * 2);
        ctx.fill();
        ctx.fillStyle = '#ffffff';
        ctx.font = '600 9px "JetBrains Mono", Consolas, monospace';
        ctx.textAlign = 'center';
        ctx.fillText(String(idx + 1), cx, yStart + 12);
      }
    });
  }

  ctx.restore();

  ctx.fillStyle = pal.muted;
  ctx.font = '10px "JetBrains Mono", Consolas, monospace';
  ctx.textAlign = 'left';
  ctx.fillText(bw < 480 ? '①②③ 贯通刀序' : '2D 贯通直刀套裁 · ①②③ 刀序', bx + 4, by + bh + 14);
  ctx.textAlign = 'right';
  if (bw >= 480) ctx.fillText('1D 并卷分条 · 10mm 步长', bx + bw - 4, by + bh + 14);
}

export function createCurtainScenarioDraw(widthMm: number): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);

    const padX = 20;
    const padY = 28;
    const bedW = w - padX * 2;
    const bedH = h - padY * 2;
    drawCurtainSlittingBed(ctx, padX, padY, bedW, bedH, t, dark, reduced, `${widthMm} mm`);
  };
}
