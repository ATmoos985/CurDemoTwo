import type { BrandDrawFn } from '../BrandCanvas';

// Paths are registered to the paper and grainlines in the 1672 × 941 exhibit image.
const cutPaths = [
  'M453 460 L688 317 Q742 325 788 269 L876 266 Q852 316 980 278 L1024 294 Q924 363 973 363 L899 418 L816 523 Z',
  'M892 510 L1005 359 Q1102 310 1160 339 Q1172 347 1184 379 L1200 383 L1039 524 Z',
  'M1072 279 L1111 269 Q1184 311 1256 288 L1273 309 Q1161 327 1072 285 Z',
  'M1055 519 L1111 461 L1213 478 L1168 531 Z'
];

export const drawPatternTrace: BrandDrawFn = (ctx, t, w, h, { reduced }) => {
  ctx.clearRect(0, 0, w, h);
  ctx.save();
  ctx.scale(w / 1672, h / 941);
  ctx.lineWidth = 2.2 * 1672 / w;
  ctx.strokeStyle = '#4231cb';
  ctx.fillStyle = 'rgba(108, 98, 232, 0.23)';
  for (const outline of cutPaths) {
    const path = new Path2D(outline);
    ctx.fill(path);
    ctx.stroke(path);
  }
  ctx.setLineDash([12, 9]);
  ctx.lineDashOffset = reduced ? 0 : -t * 9;
  ctx.beginPath();
  ctx.moveTo(593, 462);
  ctx.lineTo(886, 291);
  ctx.moveTo(967, 483);
  ctx.lineTo(1129, 366);
  ctx.stroke();
  ctx.restore();
};
