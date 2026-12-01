import type { BrandDrawFn } from '../BrandCanvas';
import type { HeroPanoramaFocus, LabStepId } from '../brandContent';
import { drawCurtainSlittingBed } from './curtainScene';
import { drawGarmentMarkerBed } from './garmentScene';
import { drawDraftingMat, drawGrainArrow, easeOutCubic, getPalette } from './scenePalette';

export function createHeroPanoramaDraw(focus: HeroPanoramaFocus): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);

    const pad = 20;
    const topPad = 32;
    const bottomPad = 24;
    const availH = h - topPad - bottomPad;

    if (focus === 'garment') {
      drawGarmentMarkerBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, '1600 mm');
      return;
    }
    if (focus === 'curtain') {
      drawCurtainSlittingBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, '2800 mm');
      return;
    }

    // Dual panoramic layout side by side on wide stage, stacked if narrow
    if (w >= 680) {
      const gap = 22;
      const halfW = Math.floor((w - pad * 2 - gap) / 2);
      drawGarmentMarkerBed(ctx, pad, topPad, halfW, availH, t, dark, reduced, '1600 mm');
      drawCurtainSlittingBed(ctx, pad + halfW + gap, topPad, halfW, availH, t, dark, reduced, '2800 mm');
    } else {
      const gap = 28;
      const halfH = Math.floor((availH - gap) / 2);
      drawGarmentMarkerBed(ctx, pad, topPad, w - pad * 2, halfH, t, dark, reduced, '1600 mm');
      drawCurtainSlittingBed(ctx, pad, topPad + halfH + gap, w - pad * 2, halfH, t, dark, reduced, '2800 mm');
    }
  };
}

export function createLabStageDraw(
  step: LabStepId,
  options: { defectClearance: boolean; allowHalfTurn: boolean; collisionProbe: number }
): BrandDrawFn {
  return (ctx, t, w, h, { dark, reduced }) => {
    const pal = getPalette(dark);
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = pal.paper;
    ctx.fillRect(0, 0, w, h);

    const bx = 24;
    const by = 30;
    const bw = w - 48;
    const bh = h - 54;
    const phase = reduced ? 1 : (Math.sin(t * 1.4) + 1) / 2;

    if (step === 'defect') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '01 · DEFECT AVOIDANCE · 疵点外扩禁入区校验');
      const cx = bx + bw * 0.42;
      const cy = by + bh * 0.50;
      const bufR = options.defectClearance ? 46 : 20;

      // Defect core & buffer ring
      ctx.fillStyle = pal.cinnabarSoft;
      ctx.beginPath();
      ctx.arc(cx, cy, bufR, 0, Math.PI * 2);
      ctx.fill();
      ctx.strokeStyle = pal.cinnabar;
      ctx.setLineDash([5, 3]);
      ctx.lineWidth = 1.4;
      ctx.stroke();
      ctx.setLineDash([]);

      ctx.fillStyle = pal.cinnabar;
      ctx.beginPath();
      ctx.arc(cx, cy, 10, 0, Math.PI * 2);
      ctx.fill();

      // Piece shifting clear when clearance enabled
      const shift = options.defectClearance ? easeOutCubic(0.4 + 0.6 * phase) * 76 : 0;
      const px = cx + 18 + shift;
      const py = by + bh * 0.16;
      const pw = bw * 0.28;
      const ph = bh * 0.64;

      ctx.fillStyle = options.defectClearance ? pal.indigoSoft : pal.cinnabarSoft;
      ctx.fillRect(px, py, pw, ph);
      ctx.strokeStyle = options.defectClearance ? pal.indigo : pal.cinnabar;
      ctx.lineWidth = 1.6;
      ctx.strokeRect(px, py, pw, ph);

      ctx.fillStyle = pal.ink;
      ctx.font = '500 12px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText(options.defectClearance ? '已避让 +20mm 安全环' : '未启用避让 · 压疵警告', px + pw / 2, py + ph / 2);
      ctx.fillText('织疵点', cx, cy + bufR + 16);
      return;
    }

    if (step === 'grain') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '02 · WARP GRAIN LOCK · 经向锁角与 180° 半转');
      const p1x = bx + bw * 0.08;
      const p1y = by + bh * 0.16;
      const pw = bw * 0.34;
      const ph = bh * 0.66;

      ctx.fillStyle = pal.indigoSoft;
      ctx.fillRect(p1x, p1y, pw, ph);
      ctx.strokeStyle = pal.indigo;
      ctx.lineWidth = 1.4;
      ctx.strokeRect(p1x, p1y, pw, ph);
      drawGrainArrow(ctx, p1x + pw / 2, p1y + ph / 2 + 12, 42, pal.indigo, false);
      ctx.fillStyle = pal.ink;
      ctx.font = '500 12px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('左袖片 · 0° 经向', p1x + pw / 2, p1y + ph / 2 - 8);

      // Second piece rotates 180 if halfTurn enabled
      const p2x = bx + bw * (options.allowHalfTurn ? 0.46 : 0.52);
      const p2y = by + bh * 0.16;
      ctx.fillStyle = options.allowHalfTurn ? pal.sageSoft : 'rgba(184, 151, 88, 0.16)';
      ctx.fillRect(p2x, p2y, pw, ph);
      ctx.strokeStyle = options.allowHalfTurn ? pal.sage : pal.brass;
      ctx.strokeRect(p2x, p2y, pw, ph);
      drawGrainArrow(
        ctx,
        p2x + pw / 2,
        p2y + ph / 2 + 12,
        42,
        options.allowHalfTurn ? pal.sage : pal.brass,
        options.allowHalfTurn
      );
      ctx.fillStyle = pal.ink;
      ctx.fillText(
        options.allowHalfTurn ? '右袖片 · 180° 对插省布' : '右袖片 · 严格 0° 防倒毛',
        p2x + pw / 2,
        p2y + ph / 2 - 8
      );
      return;
    }

    if (step === 'collision') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '03 · COLLISION GUARD · 手调拖拽越界与碰撞拦截');
      const fixedX = bx + bw * 0.12;
      const fixedY = by + bh * 0.18;
      const fw = bw * 0.30;
      const fh = bh * 0.64;

      ctx.fillStyle = pal.indigoSoft;
      ctx.fillRect(fixedX, fixedY, fw, fh);
      ctx.strokeStyle = pal.indigo;
      ctx.lineWidth = 1.4;
      ctx.strokeRect(fixedX, fixedY, fw, fh);
      ctx.fillStyle = pal.ink;
      ctx.font = '500 12px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('已锁定主裁片', fixedX + fw / 2, fixedY + fh / 2);

      // Probe piece moves based on slider (0..100) + subtle oscillation
      const norm = options.collisionProbe / 100;
      const dragX = bx + bw * (0.28 + norm * 0.36);
      const overlaps = dragX < fixedX + fw;

      ctx.fillStyle = overlaps ? pal.cinnabarSoft : pal.sageSoft;
      ctx.fillRect(dragX, fixedY + 14, fw, fh - 28);
      ctx.strokeStyle = overlaps ? pal.cinnabar : pal.sage;
      ctx.lineWidth = 1.8;
      ctx.strokeRect(dragX, fixedY + 14, fw, fh - 28);
      ctx.fillStyle = overlaps ? pal.cinnabar : pal.sage;
      ctx.fillText(
        overlaps ? '碰撞拦截 · 禁止落位' : '净距合规 · 允许落位',
        dragX + fw / 2,
        fixedY + fh / 2
      );
      return;
    }

    // step === 'remnant'
    drawDraftingMat(ctx, bx, by, bw, bh, pal, '04 · REMNANT & GAP-FILL · 余料回收与小片补缝');
    const mainW = bw * 0.56;
    ctx.fillStyle = pal.indigoSoft;
    ctx.fillRect(bx + 12, by + 18, mainW, bh - 36);
    ctx.strokeStyle = pal.indigo;
    ctx.lineWidth = 1.4;
    ctx.strokeRect(bx + 12, by + 18, mainW, bh - 36);
    ctx.fillStyle = pal.ink;
    ctx.font = '500 12px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('主唛架 / 主帘排样区', bx + 12 + mainW / 2, by + bh / 2);

    const remX = bx + 22 + mainW;
    const remW = bw - mainW - 34;
    const fillProg = reduced ? 1 : easeOutCubic(0.35 + 0.65 * phase);

    ctx.strokeStyle = pal.sage;
    ctx.setLineDash([5, 3]);
    ctx.strokeRect(remX, by + 18, remW, bh - 36);
    ctx.setLineDash([]);

    const subH = (bh - 52) / 2;
    ctx.fillStyle = pal.sageSoft;
    ctx.fillRect(remX + 8, by + 26 + (1 - fillProg) * 14, remW - 16, subH);
    ctx.strokeStyle = pal.sage;
    ctx.strokeRect(remX + 8, by + 26 + (1 - fillProg) * 14, remW - 16, subH);

    ctx.fillRect(remX + 8, by + 34 + subH + (1 - fillProg) * 18, remW - 16, subH - 8);
    ctx.strokeRect(remX + 8, by + 34 + subH + (1 - fillProg) * 18, remW - 16, subH - 8);

    ctx.fillStyle = pal.ink;
    ctx.fillText('备用袋布 / 窗帘绑带', remX + remW / 2, by + 26 + subH / 2 + 4);
    ctx.fillText('达标余料回库', remX + remW / 2, by + 34 + subH + (subH - 8) / 2 + 4);
  };
}
