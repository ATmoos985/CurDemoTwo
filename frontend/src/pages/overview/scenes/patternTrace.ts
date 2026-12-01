import type { BrandDrawFn } from '../BrandCanvas';

// Image-space coordinates follow the paper edge. Match the photograph's centred cover crop.
export const drawPatternTrace: BrandDrawFn = (ctx, time, w, h, { reduced }) => {
  ctx.clearRect(0, 0, w, h);
  const scale = Math.max(w / 1536, h / 1024);
  ctx.save();
  ctx.translate((w - 1536 * scale) / 2, (h - 1024 * scale) / 2);
  ctx.scale(scale, scale);

  const edge = new Path2D();
  edge.moveTo(308, 664);
  edge.bezierCurveTo(359, 662, 490, 614, 520, 474);
  edge.bezierCurveTo(582, 417, 667, 333, 707, 276);
  ctx.strokeStyle = '#5551d8';
  ctx.lineWidth = 2 / scale;
  ctx.setLineDash([6 / scale, 5 / scale]);
  ctx.lineDashOffset = reduced ? 0 : -time * 8 / scale;
  ctx.stroke(edge);
  ctx.setLineDash([]);

  // Registration targets remain legible over either the fabric or the paper.
  for (const [x, y] of [[308, 664], [520, 474], [707, 276]]) {
    ctx.beginPath();
    ctx.arc(x, y, 4 / scale, 0, Math.PI * 2);
    ctx.fillStyle = '#fff';
    ctx.fill();
    ctx.stroke();
  }
  ctx.restore();
};
