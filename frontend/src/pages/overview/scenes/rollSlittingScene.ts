import type { BrandDrawFn } from '../BrandCanvas';
import {
  drawDraftingMat,
  drawPieceLabel,
  getPalette,
  smoothCycleEnvelope
} from './scenePalette';

interface RollLane {
  label: string;
  shortLabel: string;
  widthMm: number;
  tone: 'accent' | 'sky' | 'amber' | 'mint';
}

const FILM_LANES: RollLane[] = [
  { label: '棱镜膜 1630mm', shortLabel: '1630', widthMm: 1630, tone: 'sky' },
  { label: '增亮基材 1520mm', shortLabel: '1520', widthMm: 1520, tone: 'accent' },
  { label: '光学扩散 1250mm', shortLabel: '1250', widthMm: 1250, tone: 'mint' }
];

const BATCH_GROUPS = [
  { label: '单面处理 · 6000m · 车组 A', strips: [1630, 1520, 1250], cars: '6 车' },
  { label: '单面处理 · 6000m · 车组 B', strips: [1380, 1120, 1050, 840], cars: '4 车' },
  { label: '不电晕 · 1350m · 合卷组 C', strips: [1480, 1260, 990, 670], cars: '12 车' }
];

export function drawRollSlittingBed(
  ctx: CanvasRenderingContext2D,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  timeSec: number,
  dark: boolean,
  reduced: boolean,
  widthMm = 4600
) {
  const pal = getPalette(dark);
  const trim = 100;
  const usable = widthMm - trim * 2;
  const scale = bw / widthMm;
  const { packT } = smoothCycleEnvelope(timeSec, reduced, 7.6);
  const feedShift = reduced ? 0 : (timeSec * 22) % 24;

  drawDraftingMat(
    ctx,
    bx,
    by,
    bw,
    bh,
    pal,
    bw < 460 ? `母卷 · ${widthMm} mm` : `WIDE-WEB SLITTING · 母卷 ${widthMm} mm · 左右切边 100mm`,
    bw < 460 ? undefined : `可用幅宽 ${usable} mm`
  );

  ctx.save();
  ctx.beginPath();
  ctx.rect(bx + 1, by + 1, bw - 2, bh - 2);
  ctx.clip();

  const laneY = by + bh * 0.14;
  const laneH = bh * 0.72;
  const trimW = trim * scale;

  ctx.fillStyle = pal.dangerSoft;
  ctx.fillRect(bx, laneY, trimW, laneH);
  ctx.fillRect(bx + bw - trimW, laneY, trimW, laneH);

  let cursorX = bx + trimW;
  const ratio = usable / 4400;
  for (const lane of FILM_LANES) {
    const tone = {
      accent: { fill: pal.accentSoft, stroke: pal.accent },
      sky: { fill: pal.skySoft, stroke: pal.sky },
      amber: { fill: pal.amberSoft, stroke: pal.amber },
      mint: { fill: pal.mintSoft, stroke: pal.mint }
    }[lane.tone];
    const scaledW = Math.round(lane.widthMm * ratio);
    const wPx = scaledW * scale;
    ctx.fillStyle = tone.fill;
    ctx.fillRect(cursorX, laneY, wPx, laneH);
    ctx.strokeStyle = tone.stroke;
    ctx.lineWidth = 1.4;
    ctx.strokeRect(cursorX, laneY, wPx, laneH);

    // Gentle continuous web-feed flow dashes inside each strip
    if (!reduced) {
      ctx.save();
      ctx.strokeStyle = tone.stroke;
      ctx.globalAlpha = 0.22;
      ctx.setLineDash([6, 18]);
      ctx.lineDashOffset = -feedShift;
      ctx.beginPath();
      ctx.moveTo(cursorX + wPx * 0.5, laneY + 8);
      ctx.lineTo(cursorX + wPx * 0.5, laneY + laneH - 8);
      ctx.stroke();
      ctx.restore();
    }

    // Slitting knife line with smooth vertical glow
    ctx.strokeStyle = pal.danger;
    ctx.globalAlpha = 0.55 + 0.45 * packT;
    ctx.lineWidth = 1.8;
    ctx.beginPath();
    ctx.moveTo(cursorX, laneY - 6);
    ctx.lineTo(cursorX, laneY + laneH + 6);
    ctx.stroke();
    ctx.globalAlpha = 1;

    ctx.fillStyle = pal.ink;
    ctx.font = '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    drawPieceLabel(ctx, `${scaledW} mm`, String(scaledW), cursorX + wPx / 2, laneY + laneH / 2 + 4, wPx - 10);
    cursorX += wPx;
  }

  ctx.strokeStyle = pal.danger;
  ctx.globalAlpha = 0.55 + 0.45 * packT;
  ctx.lineWidth = 1.8;
  ctx.beginPath();
  ctx.moveTo(cursorX, laneY - 6);
  ctx.lineTo(cursorX, laneY + laneH + 6);
  ctx.stroke();
  ctx.globalAlpha = 1;

  ctx.restore();
}

export function drawRollBatchGroupBed(
  ctx: CanvasRenderingContext2D,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  timeSec: number,
  dark: boolean,
  reduced: boolean
) {
  const pal = getPalette(dark);
  const { packT } = smoothCycleEnvelope(timeSec, reduced, 8.0);

  drawDraftingMat(
    ctx,
    bx,
    by,
    bw,
    bh,
    pal,
    bw < 460 ? '多单合卷分组' : 'ORDER GROUPING · 同卷长 + 同表面处理合卷搭切',
    bw < 460 ? undefined : '自动压车 · 控制收尾'
  );

  const rowGap = 12;
  const rowH = (bh - 28 - rowGap * (BATCH_GROUPS.length - 1)) / BATCH_GROUPS.length;
  const tones = [pal.sky, pal.accent, pal.mint, pal.amber];
  const fills = [pal.skySoft, pal.accentSoft, pal.mintSoft, pal.amberSoft];

  BATCH_GROUPS.forEach((grp, rowIdx) => {
    const ry = by + 14 + rowIdx * (rowH + rowGap);
    const total = grp.strips.reduce((a, b) => a + b, 0);
    let x = bx + 10;
    const barW = (bw - 20) * (0.90 + 0.10 * packT);
    const barH = Math.max(16, rowH - 18);

    grp.strips.forEach((wMm, i) => {
      const segW = (wMm / total) * barW;
      ctx.fillStyle = fills[i % fills.length];
      ctx.fillRect(x, ry + 15, Math.max(2, segW - 3), barH);
      ctx.strokeStyle = tones[i % tones.length];
      ctx.lineWidth = 1.25;
      ctx.strokeRect(x, ry + 15, Math.max(2, segW - 3), barH);
      ctx.fillStyle = pal.ink;
      ctx.font = '600 10px "JetBrains Mono", Consolas, monospace';
      ctx.textAlign = 'center';
      drawPieceLabel(ctx, `${wMm}`, `${wMm}`, x + (segW - 3) / 2, ry + 15 + barH / 2 + 3.5, segW - 8);
      x += segW;
    });

    ctx.fillStyle = pal.muted;
    ctx.font = '500 10px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'left';
    ctx.fillText(grp.label, bx + 10, ry + 10);
    ctx.textAlign = 'right';
    ctx.fillStyle = pal.accent;
    ctx.fillText(grp.cars, bx + bw - 10, ry + 10);
  });
}

export function createRollScenarioDraw(mode: 'film' | 'batch' | 'dual', widthMm: number): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);
    const pad = 16;
    const topPad = 26;
    const bottomPad = 18;
    const availH = h - topPad - bottomPad;
    if (mode === 'film') {
      drawRollSlittingBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, widthMm);
      return;
    }
    if (mode === 'batch') {
      drawRollBatchGroupBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced);
      return;
    }
    if (w >= 640) {
      const gap = 18;
      const halfW = Math.floor((w - pad * 2 - gap) / 2);
      drawRollSlittingBed(ctx, pad, topPad, halfW, availH, t, dark, reduced, 4600);
      drawRollBatchGroupBed(ctx, pad + halfW + gap, topPad, halfW, availH, t, dark, reduced);
    } else {
      const gap = 36;
      const halfH = Math.floor((availH - gap) / 2);
      drawRollSlittingBed(ctx, pad, topPad, w - pad * 2, halfH, t, dark, reduced, 4600);
      drawRollBatchGroupBed(ctx, pad, topPad + halfH + gap, w - pad * 2, halfH, t, dark, reduced);
    }
  };
}

export type RollLabStepId = 'trim' | 'group' | 'blade' | 'overcap';

export function createRollLabDraw(
  step: RollLabStepId,
  options: { fixedTrim: boolean; strictGroup: boolean; bladeProbe: number }
): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);
    const bx = 20;
    const by = 28;
    const bw = w - 40;
    const bh = h - 50;
    const breath = reduced ? 1 : 0.5 + 0.5 * Math.sin(t * 1.4);

    if (step === 'trim') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '01 · EDGE TRIM & WINDOW · 左右 100mm 切边与组合宽窗');
      const trimW = options.fixedTrim ? bw * 0.11 : 0;
      const y = by + bh * 0.22;
      const hBar = bh * 0.56;
      if (trimW > 0) {
        ctx.fillStyle = pal.dangerSoft;
        ctx.fillRect(bx, y, trimW, hBar);
        ctx.fillRect(bx + bw - trimW, y, trimW, hBar);
      }
      ctx.fillStyle = pal.skySoft;
      ctx.fillRect(bx + trimW, y, bw - trimW * 2, hBar);
      ctx.strokeStyle = pal.sky;
      ctx.lineWidth = 1.5;
      ctx.strokeRect(bx + trimW, y, bw - trimW * 2, hBar);
      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText(
        options.fixedTrim ? '已扣除左右 100mm 切边 · 可用 4400mm' : '未设固定切边 · 卷边毛刺风险',
        bx + bw / 2,
        y + hBar / 2 + 4
      );
      return;
    }

    if (step === 'group') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '02 · LENGTH & SURFACE GROUP · 卷长与表面处理分组');
      const boxW = bw * 0.36;
      const boxH = bh * 0.62;
      const y = by + bh * 0.19;
      ctx.fillStyle = pal.accentSoft;
      ctx.fillRect(bx + bw * 0.08, y, boxW, boxH);
      ctx.strokeStyle = pal.accent;
      ctx.strokeRect(bx + bw * 0.08, y, boxW, boxH);

      ctx.fillStyle = options.strictGroup ? pal.mintSoft : pal.dangerSoft;
      ctx.fillRect(bx + bw * 0.56, y, boxW, boxH);
      ctx.strokeStyle = options.strictGroup ? pal.mint : pal.danger;
      ctx.strokeRect(bx + bw * 0.56, y, boxW, boxH);

      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('6000m · 单面处理', bx + bw * 0.08 + boxW / 2, y + boxH / 2 + 4);
      ctx.fillText(
        options.strictGroup ? '同工艺独立分组 · 合规搭切' : '混入 1350m 订单 · 禁止合卷',
        bx + bw * 0.56 + boxW / 2,
        y + boxH / 2 + 4
      );
      return;
    }

    if (step === 'blade') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '03 · KNIFE SPACING · 最小物理刀距与细边丝禁区');
      const k1 = bx + bw * 0.32;
      const k2 = bx + bw * (0.36 + (options.bladeProbe / 100) * 0.44);
      const tooClose = k2 - k1 < bw * 0.14;
      const y = by + bh * 0.18;
      const hBar = bh * 0.64;

      ctx.fillStyle = pal.skySoft;
      ctx.fillRect(bx + 12, y, bw - 24, hBar);
      ctx.fillStyle = tooClose ? pal.dangerSoft : pal.mintSoft;
      ctx.fillRect(k1, y, k2 - k1, hBar);

      [k1, k2].forEach((kx) => {
        ctx.strokeStyle = tooClose ? pal.danger : pal.accent;
        ctx.lineWidth = 2.4;
        ctx.beginPath();
        ctx.moveTo(kx, y - 6);
        ctx.lineTo(kx, y + hBar + 6);
        ctx.stroke();
      });
      ctx.fillStyle = tooClose ? pal.danger : pal.mint;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText(tooClose ? '刀距过窄 · 触发细边丝禁区' : '刀距合规 · 可稳定分切', (k1 + k2) / 2, y + hBar / 2 + 4);
      return;
    }

    drawDraftingMat(ctx, bx, by, bw, bh, pal, '04 · OVERCAP & TAIL CONTROL · 超产上限与收尾压车');
    const mainW = (bw - 30) * 0.72;
    ctx.fillStyle = pal.skySoft;
    ctx.fillRect(bx + 10, by + 18, mainW, bh - 36);
    ctx.strokeStyle = pal.sky;
    ctx.strokeRect(bx + 10, by + 18, mainW, bh - 36);

    const tailX = bx + 18 + mainW;
    const tailW = (bw - 30) * 0.24;
    ctx.save();
    ctx.globalAlpha = 0.65 + 0.35 * breath;
    ctx.fillStyle = pal.mintSoft;
    ctx.fillRect(tailX, by + 18, tailW, bh - 36);
    ctx.strokeStyle = pal.mint;
    ctx.strokeRect(tailX, by + 18, tailW, bh - 36);
    ctx.restore();

    ctx.fillStyle = pal.ink;
    ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('主力高满幅刀组', bx + 10 + mainW / 2, by + bh / 2 + 4);
    ctx.fillText('收尾 <= 30 卷', tailX + tailW / 2, by + bh / 2 + 4);
  };
}
