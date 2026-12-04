import type { BrandDrawFn } from '../BrandCanvas';
import {
  drawDraftingMat,
  drawPieceLabel,
  getPalette,
  smoothCycleEnvelope
} from './scenePalette';

type Pt = [number, number];
type ToneKey = 'accent' | 'sky' | 'amber' | 'mint';

interface SteelPolyPart {
  label: string;
  shortLabel: string;
  outer: Pt[];
  holes?: Pt[][];
  /** Explicit label center strictly inside solid material (never over holes or borders) */
  labelPos: Pt;
  labelMaxW: number;
  leadIn: [Pt, Pt];
  thermalCenter: Pt;
  /** Strictly monotonic left-to-right looseDx so parts pull apart cleanly with zero collision */
  looseDx: number;
  looseDy: number;
  tone: ToneKey;
}

/**
 * 5 strictly non-overlapping sheet-metal parts partitioned into 3 clean vertical columns
 * inside x ∈ [0.03, 0.785], y ∈ [0.08, 0.92].
 * Because looseDx increases monotonically across columns (0.004 < 0.024 < 0.046),
 * parts never intersect at any packT ∈ [0, 1].
 */
const STEEL_LASER_PARTS: SteelPolyPart[] = [
  {
    // Column 1: x ∈ [0.03, 0.25], y ∈ [0.08, 0.91]
    label: '双孔 L 座',
    shortLabel: 'L 座',
    outer: [[0.03, 0.08], [0.25, 0.08], [0.25, 0.35], [0.165, 0.35], [0.165, 0.91], [0.03, 0.91]],
    holes: [
      [[0.055, 0.13], [0.125, 0.13], [0.125, 0.28], [0.055, 0.28]],
      [[0.155, 0.13], [0.225, 0.13], [0.225, 0.28], [0.155, 0.28]]
    ],
    labelPos: [0.097, 0.63],
    labelMaxW: 0.12,
    leadIn: [[0.016, 0.14], [0.03, 0.14]],
    thermalCenter: [0.03, 0.14],
    looseDx: 0.004,
    looseDy: 0.0,
    tone: 'sky'
  },
  {
    // Column 2 top: x ∈ [0.28, 0.52], y ∈ [0.08, 0.43]
    label: '开槽肋板',
    shortLabel: '肋板',
    outer: [[0.30, 0.08], [0.50, 0.08], [0.525, 0.43], [0.275, 0.43]],
    holes: [[[0.34, 0.15], [0.46, 0.15], [0.47, 0.26], [0.33, 0.26]]],
    labelPos: [0.40, 0.355],
    labelMaxW: 0.20,
    leadIn: [[0.285, 0.12], [0.30, 0.12]],
    thermalCenter: [0.30, 0.12],
    looseDx: 0.024,
    looseDy: -0.006,
    tone: 'amber'
  },
  {
    // Column 2 bottom: x ∈ [0.28, 0.52], y ∈ [0.49, 0.91]
    label: '六角法兰',
    shortLabel: '法兰',
    outer: [[0.33, 0.49], [0.47, 0.49], [0.52, 0.70], [0.47, 0.91], [0.33, 0.91], [0.28, 0.70]],
    holes: [[[0.37, 0.60], [0.43, 0.60], [0.43, 0.72], [0.37, 0.72]]],
    labelPos: [0.40, 0.825],
    labelMaxW: 0.15,
    leadIn: [[0.312, 0.52], [0.33, 0.52]],
    thermalCenter: [0.33, 0.52],
    looseDx: 0.026,
    looseDy: 0.006,
    tone: 'accent'
  },
  {
    // Column 3 top: x ∈ [0.56, 0.785], y ∈ [0.08, 0.44]
    label: '直角支架',
    shortLabel: '支架',
    outer: [[0.56, 0.08], [0.785, 0.08], [0.785, 0.255], [0.655, 0.255], [0.655, 0.44], [0.56, 0.44]],
    labelPos: [0.672, 0.175],
    labelMaxW: 0.19,
    leadIn: [[0.545, 0.13], [0.56, 0.13]],
    thermalCenter: [0.56, 0.13],
    looseDx: 0.046,
    looseDy: -0.006,
    tone: 'sky'
  },
  {
    // Column 3 bottom: x ∈ [0.56, 0.785], y ∈ [0.49, 0.91]
    label: '补强垫片',
    shortLabel: '垫片',
    outer: [[0.56, 0.49], [0.785, 0.91], [0.56, 0.91]],
    labelPos: [0.625, 0.805],
    labelMaxW: 0.13,
    leadIn: [[0.545, 0.55], [0.56, 0.55]],
    thermalCenter: [0.56, 0.55],
    looseDx: 0.048,
    looseDy: 0.006,
    tone: 'mint'
  }
];

interface CoedgeRect {
  label: string;
  shortLabel: string;
  x: number;
  y: number;
  w: number;
  h: number;
  tone: ToneKey;
  isRemnant?: boolean;
}

const COEDGE_RECTS: CoedgeRect[] = [
  { label: '主前门板', shortLabel: '门板', x: 0.03, y: 0.07, w: 0.27, h: 0.86, tone: 'sky' },
  { label: '侧防护板 A', shortLabel: '侧板 A', x: 0.30, y: 0.07, w: 0.24, h: 0.52, tone: 'accent' },
  { label: '顶底封板', shortLabel: '封板', x: 0.30, y: 0.59, w: 0.24, h: 0.34, tone: 'amber' },
  { label: '安装背板', shortLabel: '背板', x: 0.54, y: 0.07, w: 0.22, h: 0.46, tone: 'sky' },
  { label: '散热盖板 ×2', shortLabel: '盖板', x: 0.54, y: 0.53, w: 0.22, h: 0.40, tone: 'accent' },
  { label: '余板回库', shortLabel: '余板', x: 0.78, y: 0.07, w: 0.19, h: 0.86, tone: 'mint', isRemnant: true }
];

function tracePoly(
  ctx: CanvasRenderingContext2D,
  pts: Pt[],
  bx: number,
  by: number,
  bw: number,
  bh: number,
  dx: number,
  dy: number
) {
  pts.forEach(([px, py], i) => {
    const x = bx + (px + dx) * bw;
    const y = by + (py + dy) * bh;
    if (i === 0) ctx.moveTo(x, y);
    else ctx.lineTo(x, y);
  });
  ctx.closePath();
}

export function drawSteelLaserBed(
  ctx: CanvasRenderingContext2D,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  timeSec: number,
  dark: boolean,
  reduced: boolean,
  widthLabel = '1500 mm'
) {
  const pal = getPalette(dark);
  const { packT, detailT } = smoothCycleEnvelope(timeSec, reduced, 8.8);

  drawDraftingMat(
    ctx,
    bx,
    by,
    bw,
    bh,
    pal,
    bw < 460 ? `钢板 · ${widthLabel}` : `LASER SHEET · 板幅 ${widthLabel} · 四边留边 5mm`,
    bw < 460 ? undefined : packT < 0.92 ? '带孔异形嵌合压紧中...' : '引入线 3mm · 热分散 40mm'
  );

  ctx.save();
  ctx.beginPath();
  ctx.rect(bx + 1, by + 1, bw - 2, bh - 2);
  ctx.clip();

  // Four-side 5mm clamp trim border
  ctx.strokeStyle = pal.amber;
  ctx.globalAlpha = 0.42;
  ctx.setLineDash([4, 4]);
  ctx.strokeRect(bx + 8, by + 8, bw - 16, bh - 16);
  ctx.setLineDash([]);
  ctx.globalAlpha = 1;

  for (const part of STEEL_LASER_PARTS) {
    const tone = {
      accent: { fill: pal.accentSoft, stroke: pal.accent },
      sky: { fill: pal.skySoft, stroke: pal.sky },
      amber: { fill: pal.amberSoft, stroke: pal.amber },
      mint: { fill: pal.mintSoft, stroke: pal.mint }
    }[part.tone];
    const dx = part.looseDx * (1 - packT);
    const dy = part.looseDy * (1 - packT);

    ctx.beginPath();
    tracePoly(ctx, part.outer, bx, by, bw, bh, dx, dy);
    if (part.holes) {
      for (const hole of part.holes) {
        tracePoly(ctx, [...hole].reverse(), bx, by, bw, bh, dx, dy);
      }
    }
    ctx.fillStyle = tone.fill;
    ctx.fill('evenodd');
    ctx.strokeStyle = tone.stroke;
    ctx.lineWidth = 1.45;
    ctx.stroke();

    if (detailT > 0.02) {
      const [[x1, y1], [x2, y2]] = part.leadIn;
      ctx.save();
      ctx.globalAlpha = detailT;
      ctx.strokeStyle = pal.danger;
      ctx.lineWidth = 1.8;
      ctx.beginPath();
      ctx.moveTo(bx + (x1 + dx) * bw, by + (y1 + dy) * bh);
      ctx.lineTo(bx + (x2 + dx) * bw, by + (y2 + dy) * bh);
      ctx.stroke();

      const [cx, cy] = part.thermalCenter;
      ctx.strokeStyle = pal.amber;
      ctx.globalAlpha = 0.34 * detailT;
      ctx.setLineDash([3, 3]);
      ctx.beginPath();
      ctx.arc(bx + (cx + dx) * bw, by + (cy + dy) * bh, Math.min(bw, bh) * 0.045, 0, Math.PI * 2);
      ctx.stroke();
      ctx.setLineDash([]);
      ctx.restore();
    }

    const lx = bx + (part.labelPos[0] + dx) * bw;
    const ly = by + (part.labelPos[1] + dy) * bh;
    ctx.fillStyle = pal.ink;
    ctx.font = '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    drawPieceLabel(ctx, part.label, part.shortLabel, lx, ly + 3.5, part.labelMaxW * bw);
  }

  // Right-side remnant zone fades in cleanly only when parts are compacted left of x=0.79
  if (detailT > 0.02) {
    const remX = bx + bw * 0.82;
    const remW = bw * 0.15;
    ctx.save();
    ctx.globalAlpha = detailT;
    ctx.fillStyle = pal.mintSoft;
    ctx.fillRect(remX, by + bh * 0.08, remW, bh * 0.83);
    ctx.strokeStyle = pal.mint;
    ctx.setLineDash([5, 3]);
    ctx.strokeRect(remX, by + bh * 0.08, remW, bh * 0.83);
    ctx.setLineDash([]);
    ctx.fillStyle = pal.mint;
    ctx.font = '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    drawPieceLabel(ctx, '达标余板', '余板', remX + remW / 2, by + bh * 0.50 + 4, remW - 6);
    ctx.restore();
  }

  ctx.restore();
}

export function drawSteelCoedgeBed(
  ctx: CanvasRenderingContext2D,
  bx: number,
  by: number,
  bw: number,
  bh: number,
  timeSec: number,
  dark: boolean,
  reduced: boolean,
  widthLabel = '1500 mm'
) {
  const pal = getPalette(dark);
  const pulse = reduced ? 1 : 0.5 + 0.5 * Math.sin(timeSec * 1.8);

  drawDraftingMat(
    ctx,
    bx,
    by,
    bw,
    bh,
    pal,
    bw < 460 ? `共边 · ${widthLabel}` : `CO-EDGE LASER · 板幅 ${widthLabel} · 共边权重 2.5`,
    bw < 460 ? undefined : '共享直边 · 减少穿孔'
  );

  ctx.save();
  ctx.beginPath();
  ctx.rect(bx + 1, by + 1, bw - 2, bh - 2);
  ctx.clip();

  for (const r of COEDGE_RECTS) {
    const tone = {
      accent: { fill: pal.accentSoft, stroke: pal.accent },
      sky: { fill: pal.skySoft, stroke: pal.sky },
      amber: { fill: pal.amberSoft, stroke: pal.amber },
      mint: { fill: pal.mintSoft, stroke: pal.mint }
    }[r.tone];
    const px = bx + r.x * bw;
    const py = by + r.y * bh;
    const pw = r.w * bw;
    const ph = r.h * bh;
    ctx.fillStyle = tone.fill;
    ctx.fillRect(px, py, pw, ph);
    ctx.strokeStyle = tone.stroke;
    ctx.lineWidth = 1.3;
    if (r.isRemnant) ctx.setLineDash([5, 3]);
    ctx.strokeRect(px, py, pw, ph);
    ctx.setLineDash([]);
    ctx.fillStyle = r.isRemnant ? pal.mint : pal.ink;
    ctx.font = '600 10.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    drawPieceLabel(ctx, r.label, r.shortLabel, px + pw / 2, py + ph / 2 + 4, pw - 8);
  }

  ctx.strokeStyle = pal.danger;
  ctx.globalAlpha = 0.42 + 0.52 * pulse;
  ctx.lineWidth = 2.4;
  ctx.beginPath();
  ctx.moveTo(bx + 0.30 * bw, by + 0.07 * bh);
  ctx.lineTo(bx + 0.30 * bw, by + 0.93 * bh);
  ctx.moveTo(bx + 0.54 * bw, by + 0.07 * bh);
  ctx.lineTo(bx + 0.54 * bw, by + 0.93 * bh);
  ctx.moveTo(bx + 0.30 * bw, by + 0.59 * bh);
  ctx.lineTo(bx + 0.54 * bw, by + 0.59 * bh);
  ctx.stroke();
  ctx.globalAlpha = 1;
  ctx.restore();
}

export function createSteelScenarioDraw(mode: 'laser' | 'coedge' | 'dual', widthMm: number): BrandDrawFn {
  const widthLabel = `${widthMm} mm`;
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);
    const pad = 16;
    const topPad = 26;
    const bottomPad = 18;
    const availH = h - topPad - bottomPad;
    if (mode === 'laser') {
      drawSteelLaserBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, widthLabel);
      return;
    }
    if (mode === 'coedge') {
      drawSteelCoedgeBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, widthLabel);
      return;
    }
    if (w >= 640) {
      const gap = 18;
      const halfW = Math.floor((w - pad * 2 - gap) / 2);
      drawSteelLaserBed(ctx, pad, topPad, halfW, availH, t, dark, reduced, '1500 mm');
      drawSteelCoedgeBed(ctx, pad + halfW + gap, topPad, halfW, availH, t, dark, reduced, '1500 mm');
    } else {
      const gap = 36;
      const halfH = Math.floor((availH - gap) / 2);
      drawSteelLaserBed(ctx, pad, topPad, w - pad * 2, halfH, t, dark, reduced, '1500 mm');
      drawSteelCoedgeBed(ctx, pad, topPad + halfH + gap, w - pad * 2, halfH, t, dark, reduced, '1500 mm');
    }
  };
}

export type SteelLabStepId = 'leadin' | 'thermal' | 'collision' | 'remnant';

export function createSteelLabDraw(
  step: SteelLabStepId,
  options: { leadInEnabled: boolean; thermalSpread: boolean; collisionProbe: number }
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

    if (step === 'leadin') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '01 · LEAD-IN CLEARANCE · 3mm 激光引入线避障');
      const px1 = bx + bw * 0.12;
      const py = by + bh * 0.16;
      const pw = bw * 0.30;
      const ph = bh * 0.68;
      ctx.fillStyle = pal.skySoft;
      ctx.fillRect(px1, py, pw, ph);
      ctx.strokeStyle = pal.sky;
      ctx.lineWidth = 1.5;
      ctx.strokeRect(px1, py, pw, ph);

      const gap = options.leadInEnabled ? bw * 0.13 : bw * 0.025;
      const px2 = px1 + pw + gap;
      ctx.fillStyle = options.leadInEnabled ? pal.mintSoft : pal.dangerSoft;
      ctx.fillRect(px2, py, pw, ph);
      ctx.strokeStyle = options.leadInEnabled ? pal.mint : pal.danger;
      ctx.strokeRect(px2, py, pw, ph);

      const leadX = px2 - (options.leadInEnabled ? 22 : 16);
      const leadY = py + ph * 0.5;
      ctx.strokeStyle = pal.danger;
      ctx.lineWidth = 2.2;
      ctx.beginPath();
      ctx.moveTo(leadX, leadY);
      ctx.lineTo(px2, leadY);
      ctx.stroke();
      ctx.fillStyle = pal.danger;
      ctx.beginPath();
      ctx.arc(leadX, leadY, 4.5, 0, Math.PI * 2);
      ctx.fill();

      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('相邻法兰件', px1 + pw / 2, py + ph / 2 + 4);
      ctx.fillText(options.leadInEnabled ? '引入线安全避让 +3mm' : '穿孔点碰伤相邻件', px2 + pw / 2, py + ph / 2 + 4);
      return;
    }

    if (step === 'thermal') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '02 · THERMAL SPREAD · 40mm 激光热影响分散');
      const centers: Pt[] = options.thermalSpread
        ? [[0.20, 0.32], [0.78, 0.68], [0.22, 0.72], [0.76, 0.28]]
        : [[0.38, 0.44], [0.46, 0.50], [0.54, 0.46], [0.48, 0.58]];
      const radius = Math.min(bw, bh) * (options.thermalSpread ? 0.15 : 0.20);
      centers.forEach(([nx, ny], idx) => {
        const cx = bx + bw * nx;
        const cy = by + bh * ny;
        ctx.fillStyle = options.thermalSpread ? pal.amberSoft : pal.dangerSoft;
        ctx.beginPath();
        ctx.arc(cx, cy, radius, 0, Math.PI * 2);
        ctx.fill();
        ctx.strokeStyle = options.thermalSpread ? pal.amber : pal.danger;
        ctx.setLineDash([4, 3]);
        ctx.stroke();
        ctx.setLineDash([]);
        ctx.fillStyle = pal.ink;
        ctx.font = '600 11px "JetBrains Mono", Consolas, monospace';
        ctx.textAlign = 'center';
        ctx.fillText(`#${idx + 1}`, cx, cy + 4);
      });
      return;
    }

    if (step === 'collision') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '03 · CO-EDGE & COLLISION · 共边贴合与干涉校验');
      const fixedX = bx + bw * 0.12;
      const fixedY = by + bh * 0.16;
      const fw = bw * 0.30;
      const fh = bh * 0.68;
      ctx.fillStyle = pal.skySoft;
      ctx.fillRect(fixedX, fixedY, fw, fh);
      ctx.strokeStyle = pal.sky;
      ctx.lineWidth = 1.5;
      ctx.strokeRect(fixedX, fixedY, fw, fh);

      const dragX = bx + bw * (0.28 + (options.collisionProbe / 100) * 0.34);
      const overlaps = dragX < fixedX + fw - 2;
      const coedge = Math.abs(dragX - (fixedX + fw)) <= 6;
      ctx.fillStyle = overlaps ? pal.dangerSoft : coedge ? pal.amberSoft : pal.mintSoft;
      ctx.fillRect(dragX, fixedY, fw, fh);
      ctx.strokeStyle = overlaps ? pal.danger : coedge ? pal.amber : pal.mint;
      ctx.lineWidth = 1.8;
      ctx.strokeRect(dragX, fixedY, fw, fh);

      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('已排机箱门板', fixedX + fw / 2, fixedY + fh / 2 + 4);
      ctx.fillStyle = overlaps ? pal.danger : coedge ? pal.amber : pal.mint;
      ctx.fillText(
        overlaps ? '零件干涉 · 禁止落位' : coedge ? '共边贴合 · 省一次穿孔' : '片距合规 · 允许落位',
        dragX + fw / 2,
        fixedY + fh / 2 + 4
      );
      return;
    }

    drawDraftingMat(ctx, bx, by, bw, bh, pal, '04 · CLAMP MARGIN & REMNANT · 5mm 夹持留边与余板回收');
    ctx.strokeStyle = pal.amber;
    ctx.setLineDash([4, 3]);
    ctx.strokeRect(bx + 10, by + 10, bw - 20, bh - 20);
    ctx.setLineDash([]);

    const mainW = (bw - 36) * 0.62;
    ctx.fillStyle = pal.skySoft;
    ctx.fillRect(bx + 15, by + 16, mainW, bh - 32);
    ctx.strokeStyle = pal.sky;
    ctx.strokeRect(bx + 15, by + 16, mainW, bh - 32);

    const remX = bx + 22 + mainW;
    const remW = bw - 37 - mainW;
    ctx.save();
    ctx.globalAlpha = 0.65 + 0.35 * breath;
    ctx.fillStyle = pal.mintSoft;
    ctx.fillRect(remX, by + 16, remW, bh - 32);
    ctx.strokeStyle = pal.mint;
    ctx.strokeRect(remX, by + 16, remW, bh - 32);
    ctx.restore();

    ctx.fillStyle = pal.ink;
    ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('冷轧板主套料区', bx + 15 + mainW / 2, by + bh / 2 + 4);
    ctx.fillText('整块余板回库', remX + remW / 2, by + bh / 2 + 4);
  };
}
