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

    const pad = 18;
    const topPad = 28;
    const bottomPad = 22;
    const availH = h - topPad - bottomPad;

    if (focus === 'garment') {
      drawGarmentMarkerBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, '1600 mm');
      return;
    }
    if (focus === 'curtain') {
      drawCurtainSlittingBed(ctx, pad, topPad, w - pad * 2, availH, t, dark, reduced, '2800 mm');
      return;
    }

    if (w >= 680) {
      const gap = 20;
      const halfW = Math.floor((w - pad * 2 - gap) / 2);
      drawGarmentMarkerBed(ctx, pad, topPad, halfW, availH, t, dark, reduced, '1600 mm');
      drawCurtainSlittingBed(ctx, pad + halfW + gap, topPad, halfW, availH, t, dark, reduced, '2800 mm');
    } else {
      const gap = 26;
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

    const bx = 20;
    const by = 28;
    const bw = w - 40;
    const bh = h - 50;
    const phase = reduced ? 1 : (Math.sin(t * 1.4) + 1) / 2;

    if (step === 'defect') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '01 · DEFECT AVOIDANCE · 疵点外扩禁入区校验');
      const cx = bx + bw * 0.40;
      const cy = by + bh * 0.50;
      const bufR = options.defectClearance ? 46 : 20;

      ctx.fillStyle = pal.dangerSoft;
      ctx.beginPath();
      ctx.arc(cx, cy, bufR, 0, Math.PI * 2);
      ctx.fill();
      ctx.strokeStyle = pal.danger;
      ctx.setLineDash([5, 3]);
      ctx.lineWidth = 1.4;
      ctx.stroke();
      ctx.setLineDash([]);

      ctx.fillStyle = pal.danger;
      ctx.beginPath();
      ctx.arc(cx, cy, 9, 0, Math.PI * 2);
      ctx.fill();

      const shift = options.defectClearance ? easeOutCubic(0.45 + 0.55 * phase) * 76 : 0;
      const px = cx + 18 + shift;
      const py = by + bh * 0.14;
      const pw = bw * 0.30;
      const ph = bh * 0.68;

      ctx.fillStyle = options.defectClearance ? pal.accentSoft : pal.dangerSoft;
      ctx.fillRect(px, py, pw, ph);
      ctx.strokeStyle = options.defectClearance ? pal.accent : pal.danger;
      ctx.lineWidth = 1.6;
      ctx.strokeRect(px, py, pw, ph);

      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText(options.defectClearance ? '已避让 +20mm 安全环' : '未启用避让 · 压疵警告', px + pw / 2, py + ph / 2);
      ctx.fillStyle = pal.danger;
      ctx.fillText('织疵点', cx, cy + bufR + 16);
      return;
    }

    if (step === 'grain') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '02 · WARP GRAIN LOCK · 经向锁角与 180° 对插');
      const p1x = bx + bw * 0.10;
      const p1y = by + bh * 0.14;
      const pw = bw * 0.34;
      const ph = bh * 0.70;

      ctx.fillStyle = pal.accentSoft;
      ctx.fillRect(p1x, p1y, pw, ph);
      ctx.strokeStyle = pal.accent;
      ctx.lineWidth = 1.4;
      ctx.strokeRect(p1x, p1y, pw, ph);
      drawGrainArrow(ctx, p1x + pw / 2, p1y + ph / 2 + 12, 42, pal.accent, false);
      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('左袖片 · 0° 经向', p1x + pw / 2, p1y + ph / 2 - 8);

      const p2x = bx + bw * (options.allowHalfTurn ? 0.45 : 0.52);
      ctx.fillStyle = options.allowHalfTurn ? pal.mintSoft : pal.amberSoft;
      ctx.fillRect(p2x, p1y, pw, ph);
      ctx.strokeStyle = options.allowHalfTurn ? pal.mint : pal.amber;
      ctx.strokeRect(p2x, p1y, pw, ph);
      drawGrainArrow(
        ctx,
        p2x + pw / 2,
        p1y + ph / 2 + 12,
        42,
        options.allowHalfTurn ? pal.mint : pal.amber,
        options.allowHalfTurn
      );
      ctx.fillStyle = pal.ink;
      ctx.fillText(
        options.allowHalfTurn ? '右袖片 · 180° 对插省布' : '右袖片 · 严格 0° 防倒毛',
        p2x + pw / 2,
        p1y + ph / 2 - 8
      );
      return;
    }

    if (step === 'collision') {
      drawDraftingMat(ctx, bx, by, bw, bh, pal, '03 · COLLISION GUARD · 手调拖拽越界与碰撞拦截');
      const fixedX = bx + bw * 0.12;
      const fixedY = by + bh * 0.15;
      const fw = bw * 0.30;
      const fh = bh * 0.68;

      ctx.fillStyle = pal.accentSoft;
      ctx.fillRect(fixedX, fixedY, fw, fh);
      ctx.strokeStyle = pal.accent;
      ctx.lineWidth = 1.4;
      ctx.strokeRect(fixedX, fixedY, fw, fh);
      ctx.fillStyle = pal.ink;
      ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('已锁定主裁片', fixedX + fw / 2, fixedY + fh / 2);

      const norm = options.collisionProbe / 100;
      const dragX = bx + bw * (0.28 + norm * 0.36);
      const overlaps = dragX < fixedX + fw;

      ctx.fillStyle = overlaps ? pal.dangerSoft : pal.mintSoft;
      ctx.fillRect(dragX, fixedY + 12, fw, fh - 24);
      ctx.strokeStyle = overlaps ? pal.danger : pal.mint;
      ctx.lineWidth = 1.8;
      ctx.strokeRect(dragX, fixedY + 12, fw, fh - 24);
      ctx.fillStyle = overlaps ? pal.danger : pal.mint;
      ctx.fillText(
        overlaps ? '碰撞拦截 · 禁止落位' : '净距合规 · 允许落位',
        dragX + fw / 2,
        fixedY + fh / 2
      );
      return;
    }

    drawDraftingMat(ctx, bx, by, bw, bh, pal, '04 · REMNANT & GAP-FILL · 余料回收与小片补缝');
    const mainW = bw * 0.58;
    ctx.fillStyle = pal.accentSoft;
    ctx.fillRect(bx + 10, by + 16, mainW, bh - 32);
    ctx.strokeStyle = pal.accent;
    ctx.lineWidth = 1.4;
    ctx.strokeRect(bx + 10, by + 16, mainW, bh - 32);
    ctx.fillStyle = pal.ink;
    ctx.font = '600 11.5px "Microsoft YaHei UI", "PingFang SC", sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('主唛架 / 主帘排样区', bx + 10 + mainW / 2, by + bh / 2);

    const remX = bx + 18 + mainW;
    const remW = bw - mainW - 28;
    const fillProg = reduced ? 1 : easeOutCubic(0.35 + 0.65 * phase);

    ctx.strokeStyle = pal.mint;
    ctx.setLineDash([5, 3]);
    ctx.strokeRect(remX, by + 16, remW, bh - 32);
    ctx.setLineDash([]);

    const subH = (bh - 48) / 2;
    ctx.fillStyle = pal.mintSoft;
    ctx.fillRect(remX + 7, by + 23 + (1 - fillProg) * 12, remW - 14, subH);
    ctx.strokeStyle = pal.mint;
    ctx.strokeRect(remX + 7, by + 23 + (1 - fillProg) * 12, remW - 14, subH);

    ctx.fillRect(remX + 7, by + 31 + subH + (1 - fillProg) * 16, remW - 14, subH - 8);
    ctx.strokeRect(remX + 7, by + 31 + subH + (1 - fillProg) * 16, remW - 14, subH - 8);

    ctx.fillStyle = pal.ink;
    ctx.fillText('备用袋布 / 窗帘绑带', remX + remW / 2, by + 23 + subH / 2 + 4);
    ctx.fillText('达标余料回库', remX + remW / 2, by + 31 + subH + (subH - 8) / 2 + 4);
  };
}
