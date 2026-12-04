import type { BrandDrawFn } from '../BrandCanvas';

export const patternNames = ['前身', '袖片', '领条', '袋布'];
export interface PatternSheet {
  width: number;
  height: number;
  paths: string[];
  grain: number[][];
}

// Geometry is in the photograph's native coordinate system, including the cutter replay.
export const landscapeSheet: PatternSheet = {
  width: 1672, height: 941,
  paths: [
    'M453 460 L635 381 L624 373 L684 317 Q743 325 788 269 L877 266 Q859 285 895 291 Q930 301 981 278 L1024 294 Q975 323 955 347 Q946 359 972 363 L902 413 Q864 451 817 523 Z',
    'M892 510 L1005 359 Q1102 310 1160 339 Q1172 347 1184 379 L1200 383 L1006 525 Z',
    'M1072 280 L1111 270 Q1184 309 1268 290 L1273 310 Q1156 328 1072 280 Z',
    'M1069 517 L1119 461 L1219 474 L1177 534 L1145 542 L1084 532 Z'
  ],
  grain: [[593,462,886,291], [967,483,1129,366]]
};
export const portraitSheet: PatternSheet = {
  width: 941, height: 1672,
  paths: [
    'M144 1082 L184 945 Q194 890 186 849 Q249 844 229 767 L294 752 Q304 782 341 780 Q378 781 394 752 L455 768 Q424 843 477 853 Q455 918 464 960 L496 1083 Q319 1092 144 1082 Z',
    'M504 845 Q519 842 531 822 Q554 791 591 793 Q627 790 650 818 Q660 840 679 846 L645 1074 L545 1074 Z',
    'M493 739 L521 717 Q590 756 677 721 L698 746 Q591 793 493 739 Z',
    'M686 972 L789 972 L798 1046 L772 1070 L721 1070 L692 1046 Z'
  ],
  grain: [[329,944,341,790], [590,1049,591,813]]
};

export interface PatternTraceStyle {
  stroke?: string;
  fill?: string;
}

export function createPatternTrace(sheet: PatternSheet, style?: PatternTraceStyle): BrandDrawFn {
  const stroke = style?.stroke ?? '#4231cb';
  const fill = style?.fill ?? 'rgba(108, 98, 232, 0.23)';
  return (ctx, t, w, h, { reduced }) => {
    ctx.clearRect(0, 0, w, h);
    ctx.save();
    ctx.scale(w / sheet.width, h / sheet.height);
    ctx.lineWidth = 2.2 * sheet.width / w;
    ctx.strokeStyle = stroke;
    ctx.fillStyle = fill;
    for (const outline of sheet.paths) {
      const path = new Path2D(outline);
      ctx.fill(path);
      ctx.stroke(path);
    }
    ctx.setLineDash([12, 9]);
    ctx.lineDashOffset = reduced ? 0 : -t * 9;
    ctx.beginPath();
    for (const [x, y, endX, endY] of sheet.grain) { ctx.moveTo(x, y); ctx.lineTo(endX, endY); }
    ctx.stroke();
    ctx.restore();
  };
}
