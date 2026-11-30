// Patterns are drawn once in CSS-independent model coordinates and then laid on the cloth.
type Context = CanvasRenderingContext2D;
export type CutPiece = 'front' | 'back' | 'sleeve' | 'pocket' | 'cuff';
const outlines: Record<CutPiece, string> = {
  front: 'M0 26 Q23 29 33 2 L69 13 Q64 53 98 63 L88 191 Q46 199 0 191 Z',
  back: 'M0 9 Q19 15 36 2 L70 13 Q67 52 98 61 L89 191 Q48 199 0 191 Z',
  sleeve: 'M0 65 C14 49 18 5 46 2 C74 -2 87 39 101 60 L84 157 Q51 164 16 157 Z',
  pocket: 'M0 0 H62 L60 52 Q34 78 3 55 Z',
  cuff: 'M0 0 L101 0 Q108 0 107 8 L104 28 H0 Z'
};
const names: Record<CutPiece, string> = { front: '前片', back: '后片', sleeve: '袖片', pocket: '袋布', cuff: '袖口' };
const labelY: Record<CutPiece, number> = { front: 104, back: 104, sleeve: 82, pocket: 31, cuff: 16 };
export function makeCutPieces(ctx: Context) {
  const paths = Object.fromEntries(Object.entries(outlines).map(([key, path]) => [key, new Path2D(path)])) as Record<CutPiece, Path2D>;
  return (piece: CutPiece, x: number, y: number, scale = 1, angle = 0,
    options: { countLabel?: string; requestedPosition?: boolean } = {}) => {
    ctx.save();
    ctx.translate(x, y);
    ctx.rotate(angle);
    ctx.scale(scale, scale);
    const path = paths[piece];
    if (options.requestedPosition) {
      ctx.fillStyle = 'rgba(221,102,70,.16)';
      ctx.fill(path);
      ctx.setLineDash([5, 4]);
      ctx.strokeStyle = '#83452d';
      ctx.lineWidth = 3.2;
      ctx.stroke(path);
      ctx.lineWidth = 1.4;
      ctx.strokeStyle = '#ffbc89';
      ctx.stroke(path);
      ctx.restore();
      return;
    }
    ctx.shadowColor = '#0b101b80';
    ctx.shadowBlur = 5;
    ctx.shadowOffsetY = 3;
    ctx.fillStyle = '#efddb7';
    ctx.fill(path);
    ctx.shadowColor = 'transparent';
    ctx.shadowBlur = 0;
    ctx.shadowOffsetY = 0;
    ctx.strokeStyle = '#f8e8c9';
    ctx.lineWidth = 1;
    ctx.stroke(path);
    const cx = piece === 'pocket' ? 30 : 49, cy = labelY[piece];
    ctx.save();
    ctx.translate(cx, cy);
    ctx.scale(.91, .93);
    ctx.translate(-cx, -cy);
    ctx.strokeStyle = '#927e66';
    ctx.setLineDash([3, 3]);
    ctx.lineWidth = .8;
    ctx.stroke(path);
    ctx.restore();
    ctx.save();
    ctx.translate(cx, cy);
    if (Math.cos(angle) < 0) ctx.rotate(Math.PI);
    ctx.fillStyle = '#454237';
    ctx.textAlign = 'center';
    ctx.font = '600 12px "Microsoft YaHei", sans-serif';
    ctx.fillText(names[piece], 0, options.countLabel ? -2 : 0);
    if (options.countLabel) {
      ctx.font = '600 11px "Microsoft YaHei", sans-serif';
      ctx.fillText(options.countLabel, 0, 11);
    }
    ctx.restore();
    if (piece !== 'cuff' && piece !== 'pocket') {
      ctx.strokeStyle = '#736047';
      ctx.beginPath();
      ctx.moveTo(cx, cy - 45);
      ctx.lineTo(cx, cy - 12);
      ctx.moveTo(cx - 3, cy - 39);
      ctx.lineTo(cx, cy - 45);
      ctx.lineTo(cx + 3, cy - 39);
      ctx.stroke();
    }
    ctx.restore();
  };
}
export function makeWeave(c: Context) {
  const tile = document.createElement('canvas');
  tile.width = tile.height = 64;
  const ink = tile.getContext('2d')!;
  ink.strokeStyle = 'rgba(251,245,222,.22)';
  ink.lineWidth = .8;
  for (let x = -64; x < 128; x += 4) {
    ink.beginPath();
    ink.moveTo(x, 0);
    ink.lineTo(x + 24, 64);
    ink.stroke();
  }
  ink.fillStyle = 'rgba(9,17,28,.25)';
  for (let y = 0; y < 64; y += 3)
    ink.fillRect(0, y, 64, 1);
  return c.createPattern(tile, 'repeat')!;
}
export function textile(c: Context, weave: CanvasPattern, x: number, y: number, w: number, h: number, green = false) {
  const shade = c.createLinearGradient(x, y, x + w, y + h * .4);
  const colors = green ? ['#294c50', '#53766d', '#799888', '#365d5c', '#607f74'] : ['#192b42', '#405a73', '#63788a', '#20364c', '#4c6476'];
  colors.forEach((value, i) => shade.addColorStop(i / (colors.length - 1), value));
  c.fillStyle = shade;
  c.fillRect(x, y, w, h);
  c.fillStyle = weave;
  c.fillRect(x, y, w, h);
  c.strokeStyle = '#d6cbbd8a';
  c.lineWidth = 1;
  c.setLineDash([2, 3]);
  c.strokeRect(x + 4, y + 3, w - 8, h - 6);
  c.setLineDash([]);
}
export function tableSurface() {
  const base = document.createElement('canvas');
  base.width = 800;
  base.height = 450;
  const c = base.getContext('2d')!;
  const shade = c.createLinearGradient(0, 0, 800, 370);
  shade.addColorStop(0, '#e7dfcb');
  shade.addColorStop(.48, '#f0e7d3');
  shade.addColorStop(1, '#cabb9e');
  c.fillStyle = shade;
  c.fillRect(0, 0, 800, 450);
  c.strokeStyle = '#9689693d';
  c.lineWidth = .6;
  for (let i = 0; i < 800; i += 20) {
    c.beginPath();
    c.moveTo(i, 0);
    c.lineTo(i, 450);
    c.stroke();
  }
  for (let i = 0; i < 450; i += 20) {
    c.beginPath();
    c.moveTo(0, i);
    c.lineTo(800, i);
    c.stroke();
  }
  return base;
}
