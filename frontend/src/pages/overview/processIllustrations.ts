import { bench, bore, makeBrush, part, place, roundRect, wire, type Finish } from './processMaterials';

export type ProcessMode = 'defect' | 'nest' | 'slit' | 'guard' | 'reuse' | 'export';
type Context = CanvasRenderingContext2D;

function flange() {
  const outline = new Path2D('M17 0 H95 Q100 0 105 4 L126 20 Q132 24 143 24 H152 Q160 24 160 32 V51 Q160 60 151 60 H100 Q95 60 90 57 L70 46 Q63 42 56 42 H15 Q1 42 1 29 V15 Q1 0 17 0 Z');
  bore(outline, 18, 21, 7);
  bore(outline, 143, 41, 6.8);
  outline.addPath(roundRect(46, 12, 42, 10, 5));
  return outline;
}

function makeNest() {
  // Both sides of each seam share the same control points. The translations
  // in drawNest leave a visible kerf between the mated concave faces.
  const seamA = 'M180 0 V35 C180 59 133 59 133 87 C133 116 201 114 201 146 V210';
  const seamB = 'M389 0 V49 C389 81 449 66 449 103 C449 140 383 130 383 166 V210';
  const left = new Path2D(seamA + ' H12 Q0 210 0 198 V12 Q0 0 12 0 Z');
  left.addPath(roundRect(29, 28, 72, 118, 31));
  bore(left, 147, 169, 14);
  bore(left, 33, 177, 8);
  const middle = new Path2D(seamB + ' H201 V146 C201 114 133 116 133 87 C133 59 180 59 180 35 V0 Z');
  middle.addPath(roundRect(230, 35, 108, 41, 20));
  bore(middle, 272, 139, 38);
  bore(middle, 350, 164, 8);
  const right = new Path2D('M389 0 H574 Q587 0 587 13 V196 Q587 210 572 210 H383 V166 C383 130 449 140 449 103 C449 66 389 81 389 49 Z');
  right.addPath(roundRect(486, 38, 53, 130, 26));
  bore(right, 427, 174, 10);
  return { left, middle, right, seam: new Path2D(seamA) };
}

function step(t: number, from: number, to: number) {
  const p = Math.max(0, Math.min(1, (t - from) / (to - from)));
  return p * p * (3 - 2 * p);
}

function caption(ctx: Context, words: string, x: number, y: number, color = '#425559') {
  ctx.fillStyle = color;
  ctx.font = '600 16px "Microsoft YaHei", sans-serif';
  ctx.fillText(words, x, y);
}

function line(ctx: Context, path: string, color: string, width = 1) {
  ctx.strokeStyle = color;
  ctx.lineWidth = width;
  ctx.stroke(new Path2D(path));
}

function roller(ctx: Context, x: number, y: number, length: number, r: number, angle: number, bronze = false) {
  place(ctx, x, y, () => {
    const depth = r * .52;
    const skin = ctx.createLinearGradient(-r, 0, r, 0);
    const tones = bronze
      ? ['#775a3e', '#ad855a', '#e0bd8d', '#c7a37f', '#8e6847']
      : ['#37484e', '#8e9b96', '#dce0d3', '#9dada9', '#54676a'];
    tones.forEach((color, i) => skin.addColorStop(i / 4, color));
    ctx.fillStyle = skin;
    ctx.beginPath();
    ctx.ellipse(0, 0, r, depth, 0, Math.PI, Math.PI * 2);
    ctx.lineTo(r, length);
    ctx.ellipse(0, length, r, depth, 0, 0, Math.PI);
    ctx.closePath();
    ctx.fill();
    ctx.strokeStyle = 'rgba(55,66,65,.32)';
    ctx.stroke();
    ctx.fillStyle = 'rgba(239,242,223,.3)';
    ctx.fillRect(-r * .34, 2, 1.3, length - 3);
    ctx.save();
    ctx.translate(0, length);
    ctx.scale(1, .52);
    ctx.beginPath();
    ctx.arc(0, 0, r, 0, Math.PI * 2);
    ctx.fillStyle = bronze ? '#a48660' : '#819091';
    ctx.fill();
    for (let radius = r - 1; radius > r * .24; radius -= 2.6) {
      ctx.beginPath();
      ctx.arc(0, 0, radius, 0, Math.PI * 2);
      ctx.strokeStyle = Math.round(radius) % 2 ? 'rgba(49,63,64,.45)' : 'rgba(244,242,219,.6)';
      ctx.lineWidth = .8;
      ctx.stroke();
    }
    ctx.rotate(angle);
    ctx.fillStyle = '#344951';
    ctx.beginPath();
    ctx.arc(0, 0, r * .23, 0, Math.PI * 2);
    ctx.fill();
    ctx.fillStyle = '#cfbb96';
    ctx.fillRect(r * .23, -1.5, r * .38, 3);
    ctx.restore();
  });
}

export function makeProcessIllustration(ctx: Context, mode: ProcessMode) {
  const backdrop = bench();
  const grain = makeBrush(ctx);
  const stock = roundRect(0, 0, 640, 280, 7);
  const bracket = flange();
  const nest = makeNest();
  const defect = new Path2D('M258 132 Q259 108 302 104 L353 107 Q378 111 379 133 Q377 157 343 167 L290 167 Q258 165 258 147 Z');
  const remnant = roundRect(0, 0, 138, 189, 3);
  const leftBatch = roundRect(0, 0, 244, 215, 5);
  leftBatch.addPath(roundRect(92, 14, 138, 189, 3));
  leftBatch.addPath(roundRect(14, 19, 60, 130, 24));
  bore(leftBatch, 45, 177, 13);
  const guardPart = new Path2D('M18 0 H205 Q220 0 220 15 V142 Q220 158 205 158 H166 Q154 158 149 150 L126 120 Q119 111 106 111 H17 Q1 111 1 94 V17 Q1 0 18 0 Z');
  guardPart.addPath(roundRect(31, 26, 109, 42, 21));
  bore(guardPart, 179, 34, 12);
  bore(guardPart, 181, 119, 13);

  function show(path: Path2D, w: number, h: number, finish: Finish) {
    part(ctx, grain, path, w, h, finish);
  }

  function showBracket(x: number, y: number, finish: Finish, scale = 1) {
    place(ctx, x, y, () => show(bracket, 160, 60, finish), scale);
  }

  function drawDefect(t: number, travel: number) {
    show(stock, 640, 280, 'stock');
    for (const y of [17, 192]) {
      showBracket(18, y, 'steel', 1.16);
      showBracket(223, y, 'titanium', 1.16);
      showBracket(429, y, 'steel', 1.16);
    }
    showBracket(21, 102, 'titanium', 1.16);
    ctx.save();
    ctx.clip(defect);
    ctx.fillStyle = '#d9a468';
    ctx.fill(defect);
    for (let x = 200; x < 420; x += 9) {
      ctx.beginPath();
      ctx.moveTo(x, 173);
      ctx.lineTo(x + 47, 99);
      ctx.strokeStyle = 'rgba(91,59,29,.46)';
      ctx.lineWidth = 1.4;
      ctx.stroke();
    }
    ctx.restore();
    wire(ctx, defect, '#90612e', true);
    line(ctx, 'M287 144 l9 -10 11 3 8 -9 8 6 15 -11 11 2', '#68492f', 3);
    showBracket(305 + travel * 120, 102, 'steel', 1.16);
    const scanner = 16 + t * 605;
    const glow = ctx.createLinearGradient(scanner - 23, 0, scanner, 0);
    glow.addColorStop(0, 'rgba(246,182,92,0)');
    glow.addColorStop(1, 'rgba(246,182,92,.2)');
    ctx.fillStyle = glow;
    ctx.fillRect(scanner - 23, 7, 23, 262);
    ctx.fillStyle = '#bd823c';
    ctx.fillRect(scanner, 7, 1.35, 262);
  }

  function drawNest(travel: number) {
    const gap = 1 - travel;
    const y = 34;
    place(ctx, 22 - 36 * gap, y + 10 * gap, () => show(nest.left, 205, 210, 'steel'), 1, -.065 * gap);
    place(ctx, 27, y, () => show(nest.middle, 447, 210, 'titanium'));
    place(ctx, 32 + 31 * gap, y - 11 * gap, () => show(nest.right, 590, 210, 'steel'), 1, .06 * gap);
    ctx.save();
    ctx.globalAlpha = travel * .9;
    place(ctx, 24, y, () => wire(ctx, nest.seam, '#cc8b45'));
    ctx.restore();
  }

  function drawSlit(t: number) {
    const bands = [
      { start: 16, width: 79, offset: -18, end: 496 },
      { start: 96, width: 53, offset: -4, end: 531 },
      { start: 150, width: 117, offset: 16, end: 570 },
    ];
    for (const [i, band] of bands.entries()) {
      const { start, width, offset, end } = band;
      const edge = new Path2D();
      edge.moveTo(90, start);
      edge.lineTo(304, start);
      edge.bezierCurveTo(361, start, 406, start + offset, end, start + offset);
      edge.lineTo(end, start + width + offset);
      edge.bezierCurveTo(406, start + width + offset, 361, start + width, 304, start + width);
      edge.lineTo(90, start + width);
      edge.closePath();
      show(edge, end, 250, i === 1 ? 'bronze' : 'titanium');
      roller(ctx, end, start + offset, width, 28, t * Math.PI * 8, i === 1);
    }
    roller(ctx, 94, 14, 254, 50, t * Math.PI * 4);
    for (const y of [95, 149]) {
      roller(ctx, 304, y - 4, 7, 20, -t * Math.PI * 10);
    }
  }

  function drawGuard(travel: number) {
    show(stock, 640, 280, 'stock');
    place(ctx, 78, 56, () => show(guardPart, 220, 158, 'steel'));
    const request = 397 - 136 * travel;
    const stop = 310;
    const collision = request < stop;
    const actual = Math.max(request, stop);
    place(ctx, actual, 68, () => show(guardPart, 220, 158, 'titanium'));
    if (collision) {
      place(ctx, request, 68, () => wire(ctx, guardPart, '#9f422a', true));
      ctx.fillStyle = '#bb642b';
      ctx.fillRect(300, 67, 3, 142);
      ctx.fillStyle = 'rgba(210,139,61,.27)';
      ctx.fillRect(298, 68, 12, 141);
    }
    place(ctx, request + 86, 117, () => {
      const pointer = new Path2D('M0 0 L6 32 L13 21 L25 19 Z');
      ctx.fillStyle = '#243a43';
      ctx.fill(pointer);
      wire(ctx, pointer, '#fff9e6');
    });
  }

  function drawReuse(travel: number) {
    place(ctx, 5, 34, () => show(leftBatch, 244, 215, 'steel'));
    place(ctx, 446, 49, () => wire(ctx, remnant, '#718580', true));
    const x = 97 + (446 - 97) * travel;
    const y = 48 - 50 * Math.sin(travel * Math.PI);
    place(ctx, x, y, () => {
      show(remnant, 138, 189, 'bronze');
      ctx.globalAlpha = .19 + .81 * travel;
      for (const row of [14, 74, 133]) {
        place(ctx, 9, row, () => wire(ctx, bracket, '#5a4935'), .74);
      }
    });
    const arrow = new Path2D('M265 140 H400 M387 132 L400 140 L387 148');
    wire(ctx, arrow, '#687b78', true);
    caption(ctx, '前单余料', 23, 278);
    caption(ctx, '下一工单', 446, 278);
  }

  function drawExport(travel: number) {
    showBracket(8, 25, 'steel', 1.18);
    place(ctx, 8, 174, () => wire(ctx, bracket, '#486574', true), 1.18);
    caption(ctx, '实料', 20, 123);
    caption(ctx, '虚拟料', 20, 272);
    const merge = new Path2D('M213 65 H228 L273 137 H313 M213 209 H228 L273 137');
    wire(ctx, merge, '#70817d');
    for (const origin of [65, 209]) {
      const x = 215 + 90 * travel;
      const y = origin + (137 - origin) * step(travel, .14, .65);
      ctx.beginPath();
      ctx.arc(x, y, 3.8, 0, Math.PI * 2);
      ctx.fillStyle = '#b77939';
      ctx.fill();
    }
    const sheet = roundRect(0, 0, 252, 187, 2);
    for (let i = 0; i < 3; i++) {
      const spread = (2 - i) * (5 + 13 * travel);
      place(ctx, 324 + spread, 43 + spread, () => {
        ctx.fillStyle = 'rgba(56,67,63,.18)';
        ctx.fillRect(3, 5, 250, 186);
        ctx.fillStyle = i === 2 ? '#fbf9ee' : '#d3d9d4';
        ctx.fill(sheet);
        wire(ctx, sheet, '#85908b');
        if (i < 2) return;
        caption(ctx, '裁切工单', 14, 28);
        line(ctx, 'M14 39 H238 M14 151 H238 M14 169 H238 M173 151 V185', '#899a91');
        place(ctx, 26, 56, () => {
          ctx.fillStyle = '#d1d8cd';
          ctx.fill(bracket, 'evenodd');
          wire(ctx, bracket, '#587079');
          ctx.save();
          ctx.beginPath();
          ctx.rect(0, -2, 162 * travel, 66);
          ctx.clip();
          wire(ctx, bracket, '#b47433');
          ctx.restore();
        }, 1.26);
        ctx.font = '12px Consolas, monospace';
        ctx.fillStyle = '#586d6c';
        ctx.fillText('DXF  /  PLT  /  G-Code', 14, 165);
      });
    }
  }

  return function draw(t: number, width: number, height: number) {
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.drawImage(backdrop, 0, 0, width, height);
    const scale = Math.min(width / 800, height / 450);
    ctx.setTransform(scale, 0, 0, scale, (width - 800 * scale) / 2, (height - 450 * scale) / 2);
    ctx.translate(400, 224);
    ctx.rotate(-.115);
    ctx.transform(1, 0, -.24, .84, 0, 0);
    ctx.translate(-320, -140);
    const travel = step(t, .07, .57) * (1 - step(t, .82, 1));
    switch (mode) {
      case 'defect': drawDefect(t, travel); break;
      case 'nest': drawNest(travel); break;
      case 'slit': drawSlit(t); break;
      case 'guard': drawGuard(travel); break;
      case 'reuse': drawReuse(travel); break;
      case 'export': drawExport(travel); break;
    }
  };
}
