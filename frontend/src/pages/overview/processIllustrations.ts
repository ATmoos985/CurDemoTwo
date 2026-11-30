import { makeCutPieces, makeWeave, tableSurface, textile } from './processMaterials';
export type ProcessMode = 'nest' | 'grain' | 'defect' | 'guard' | 'reuse' | 'kit';
export function makeProcessIllustration(ctx: CanvasRenderingContext2D, mode: ProcessMode) {
  const swatch = makeWeave(ctx);
  const bench = tableSurface();
  const piece = makeCutPieces(ctx);
  const text = (label: string, x: number, y: number, ink = '#f6ecd6') => {
    ctx.fillStyle = ink;
    ctx.font = '600 15px "Microsoft YaHei", sans-serif';
    ctx.textAlign = 'left';
    ctx.fillText(label, x, y);
  };
  function thread(x: number, y: number, h: number) {
    ctx.strokeStyle = '#eedbb5';
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    ctx.moveTo(x, y);
    ctx.lineTo(x, y + h);
    ctx.moveTo(x - 4, y + 8);
    ctx.lineTo(x, y);
    ctx.lineTo(x + 4, y + 8);
    ctx.stroke();
  }
  function fabricField(green = false) { textile(ctx, swatch, 28, 25, 744, 395, green); }
  function nesting(m: number) {
    fabricField();
    piece('front', 55, 75, 1.50);
    piece('back', 350 + 21 * (1 - m), 366, 1.5, Math.PI);
    piece('sleeve', 372 + 22 * (1 - m), 85, 1.29, -.19 * (1 - m));
    piece('sleeve', 642, 360, 1.25, Math.PI - .17 * (1 - m));
    piece('pocket', 636, 85, 1.15);
    piece('cuff', 646, 271, .95);
  }
  function grain(m: number) {
    fabricField(true);
    for (let i = 0; i < 8; i++)
      thread(72 + i * 94, 65, 315);
    ctx.save();
    ctx.translate(368, 225);
    ctx.rotate((1 - m) * .55);
    piece('front', -68, -134, 1.45);
    ctx.restore();
    piece('sleeve', 548, 97, 1.38);
    text('布边', 45, 396);
    text('经向', 683, 396);
  }
  function defects(m: number) {
    fabricField(true);
    piece('front', 74, 65, 1.55);
    piece('back', 262, 63, 1.55);
    piece('pocket', 428 + 115 * m, 142, 1.5);
    piece('cuff', 551, 304, 1.16);
    ctx.fillStyle = 'rgba(150,61,38,.20)';
    ctx.fillRect(420, 124, 78, 87);
    ctx.strokeStyle = '#ffbb91';
    ctx.lineWidth = 1.7;
    ctx.setLineDash([5, 4]);
    ctx.strokeRect(420, 124, 78, 87);
    ctx.setLineDash([]);
    ctx.beginPath();
    ctx.moveTo(431, 173);
    ctx.bezierCurveTo(440, 125, 455, 193, 479, 149);
    ctx.strokeStyle = '#814731';
    ctx.lineWidth = 3.8;
    ctx.stroke();
    ctx.strokeStyle = '#ffcf9b';
    ctx.lineWidth = 1.65;
    ctx.stroke();
    text('疵点安全区', 415, 265);
  }
  function collision(m: number) {
    fabricField();
    piece('front', 155, 73, 1.48);
    const wanted = 418 - 166 * m, stopped = Math.max(306, wanted);
    piece('sleeve', stopped, 81, 1.50);
    if (wanted < 306) {
      ctx.fillStyle = '#f3bb8180';
      ctx.fillRect(299, 85, 7, 265);
      piece('sleeve', wanted, 81, 1.50, 0, { requestedPosition: true });
      text('裁片间距', 305, 375);
    }
    ctx.fillStyle = '#fff6de';
    ctx.strokeStyle = '#122b35';
    const pointer = new Path2D('M0 0 L4 23 L10 16 L20 13 Z');
    ctx.save();
    ctx.translate(wanted + 66, 183);
    ctx.fill(pointer);
    ctx.stroke(pointer);
    ctx.restore();
  }
  function reuse(m: number) {
    textile(ctx, swatch, 44, 55, 317, 337, true);
    text('余布', 61, 86);
    ctx.fillStyle = '#ddcfb7';
    ctx.fillRect(407, 54, 339, 337);
    text('下一单 · 窗帘绑带', 423, 87, '#5d564b');
    const x = 84 + 367 * m, y = 166 - 66 * Math.sin(m * Math.PI);
    textile(ctx, swatch, x, y, 228, 108, true);
    ctx.strokeStyle = '#f8ddaf';
    ctx.lineWidth = 1.8;
    ctx.setLineDash([6, 4]);
    for (let k = 0; k < 2; k++) {
      const by = y + 15 + k * 43;
      ctx.beginPath();
      ctx.moveTo(x + 11, by + 15);
      ctx.quadraticCurveTo(x + 113, by - 9, x + 216, by + 12);
      ctx.quadraticCurveTo(x + 120, by + 42, x + 11, by + 19);
      ctx.stroke();
    }
    ctx.setLineDash([]);
  }
  function kitting(m: number) {
    fabricField();
    for (const [i, tag] of ['M 码', 'L 码'].entries()) {
      const x = 54 + i * 358, scale = i === 0 ? .93 : 1.03;
      text(tag, x + 7, 69);
      piece('front', x + 9, 96, scale, 0, { countLabel: '×2 对称' });
      piece('back', x + 112, 97, scale, 0, { countLabel: '×1 对折裁' });
      piece('sleeve', x + 211, 109, scale, 0, { countLabel: '×2 对称' });
      piece('pocket', x + 21, 306, 1.0, 0, { countLabel: '×1' });
      piece('cuff', x + 112 + 30 * (1 - m), 318 + 33 * (1 - m), 1.05, 0, { countLabel: '×2' });
    }
  }
  const scenes = { nest: nesting, grain, defect: defects, guard: collision, reuse, kit: kitting };
  return function draw(time: number, width: number, height: number) {
    ctx.setTransform(width / 800, 0, 0, height / 450, 0, 0);
    ctx.drawImage(bench, 0, 0);
    const v = Math.min(1, Math.max(0, Math.min((time - .06) / .45, (1 - time) / .19)));
    const settle = v * v * (3 - 2 * v);
    ctx.save();
    ctx.translate(9, 0);
    ctx.transform(.98, .014, -.028, .98, 0, 0);
    scenes[mode](settle);
    ctx.restore();
  };
}
