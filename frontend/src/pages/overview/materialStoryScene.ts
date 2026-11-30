type Context = CanvasRenderingContext2D;
type Point = { x: number; y: number };

const clothWidth = 518;
const repeat = 82;
const leftEdge = 41;
const rightEdge = leftEdge + repeat * 2;
const panelWidth = 157;
const panelTop = 66;
const panelHeight = 239;

function ramp(value: number, start: number, end: number) {
  const t = Math.max(0, Math.min(1, (value - start) / (end - start)));
  return t * t * (3 - 2 * t);
}

function noise(seed: number) {
  return () => {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    return seed / 4294967296;
  };
}

// Draw one woven botanical repeat: arcing stems, paired satin leaves and a rosette.
function wovenMotif(ctx: Context, x: number, y: number, facing: number) {
  ctx.save();
  ctx.translate(x, y);
  ctx.scale(facing, 1);
  ctx.strokeStyle = '#79a19c';
  ctx.lineWidth = 1.3;
  const stem = new Path2D('M-12 11 C-10 -4 1 -13 4 -24 C9 -40 17 -42 24 -45');
  ctx.stroke(stem);
  const leaf = new Path2D('M0 0 C-5 -12 -10 -16 -19 -17 C-20 -8 -13 1 0 0 Z');
  const leaves = [[-7, 0, -.15, 1], [0, -14, .28, -1], [4, -26, -.15, 1], [11, -36, .05, -1]];
  for (const [lx, ly, angle, mirror] of leaves) {
    ctx.save(); ctx.translate(lx, ly); ctx.rotate(angle); ctx.scale(mirror * .8, .8);
    ctx.fillStyle = '#759c98'; ctx.fill(leaf);
    ctx.strokeStyle = '#c1c2a1'; ctx.lineWidth = .48;
    ctx.stroke(new Path2D('M-17 -15 Q-8 -7 0 0 M-10 -10 L-8 -3 M-12 -11 L-6 -10'));
    ctx.restore();
  }
  ctx.translate(24, -45);
  for (let i = 0; i < 6; i++) {
    ctx.rotate(Math.PI / 3);
    ctx.fillStyle = i % 2 ? '#b0b4a0' : '#8ba69a';
    ctx.beginPath(); ctx.ellipse(0, -3.4, 1.8, 3.8, .12, 0, Math.PI * 2); ctx.fill();
  }
  ctx.restore();
}

function jacquard(ctx: Context) {
  const tile = document.createElement('canvas');
  tile.width = repeat; tile.height = 100;
  const t = tile.getContext('2d')!;
  t.fillStyle = '#235966';
  t.fillRect(0, 0, tile.width, tile.height);
  for (const dx of [-repeat, 0, repeat]) for (const dy of [-100, 0, 100]) {
    wovenMotif(t, 13 + dx, 44 + dy, 1);
    wovenMotif(t, 65 + dx, 95 + dy, -1);
  }
  const random = noise(1209);
  for (let x = 0; x < repeat; x++) {
    t.fillStyle = x % 2 ? 'rgba(8,36,44,.17)' : 'rgba(192,214,190,.13)';
    t.fillRect(x, 0, .65, 100);
  }
  for (let y = 0; y < 100; y += 1.4) {
    t.fillStyle = y % 2 > .5 ? 'rgba(205,211,176,.19)' : 'rgba(2,26,32,.21)';
    t.fillRect(0, y, repeat, .55);
    for (let s = 0; s < 4; s++) t.fillRect(random() * repeat, y, 2 + random() * 7, .6);
  }
  return ctx.createPattern(tile, 'repeat')!;
}

function worktable() {
  const surface = document.createElement('canvas');
  surface.width = 760; surface.height = 500;
  const g = surface.getContext('2d')!;
  const gradient = g.createLinearGradient(70, 40, 713, 489);
  gradient.addColorStop(0, '#d8cbb1'); gradient.addColorStop(.52, '#d0c0a6'); gradient.addColorStop(1, '#a29279');
  g.fillStyle = gradient; g.fillRect(0, 0, 760, 500);
  const random = noise(112);
  for (let i = 0; i < 13500; i++) {
    g.fillStyle = i % 2 ? 'rgba(99,82,62,.08)' : 'rgba(255,244,215,.13)';
    g.fillRect(random() * 760, random() * 500, 1 + random() * 2, .8);
  }
  g.save(); g.translate(405, 207); g.rotate(-.14); g.scale(1, .58);
  const shadow = g.createRadialGradient(0, 0, 80, 0, 0, 342);
  shadow.addColorStop(0, 'rgba(38,47,43,.42)'); shadow.addColorStop(.72, 'rgba(38,47,43,.30)'); shadow.addColorStop(1, 'rgba(38,47,43,0)');
  g.fillStyle = shadow; g.fillRect(-348,-348,696,696); g.restore();
  return surface;
}

function fabric(ctx: Context, shape: Path2D, print: CanvasPattern, lifted = false) {
  ctx.save();
  ctx.translate(1.6, lifted ? 5.4 : 2.5); ctx.fillStyle = '#354a48'; ctx.fill(shape, 'evenodd');
  ctx.restore();
  ctx.save();
  ctx.clip(shape, 'evenodd');
  ctx.fillStyle = print; ctx.fillRect(-70, -60, 720, 450);
  const folds = ctx.createLinearGradient(0, 120, 525, 53);
  for (const [loc, color] of [
    [0, 'rgba(5,25,33,.18)'], [.11, 'rgba(210,214,177,.23)'], [.23, 'rgba(6,29,42,.28)'],
    [.32, 'rgba(210,214,177,.14)'], [.51, 'rgba(5,23,32,.22)'], [.67, 'rgba(226,219,174,.23)'],
    [.79, 'rgba(3,27,39,.27)'], [1, 'rgba(224,216,173,.19)']
  ] as const) folds.addColorStop(loc,color);
  ctx.fillStyle = folds; ctx.fillRect(0, -50, 660, 440);
  // Warp stripes at the selvage stay in register on the remaining strip.
  for (const x of [2, 5, 8, 510, 513, 516]) {
    ctx.fillStyle = x % 2 ? 'rgba(210,210,170,.82)' : 'rgba(119,150,137,.8)';
    ctx.fillRect(x, 0, 1.2, 330);
  }
  ctx.restore();
}

function spool(ctx: Context, print: CanvasPattern) {
  ctx.save(); ctx.translate(-7, 3);
  const full = new Path2D('M0 -22 Q266 -23 528 -20 V49 Q279 55 0 52 C-22 51 -23 -20 0 -22 Z');
  ctx.save(); ctx.translate(3, 8); ctx.fillStyle = 'rgba(20,35,36,.45)'; ctx.fill(full); ctx.restore();
  ctx.fillStyle = print; ctx.fill(full);
  const light = ctx.createLinearGradient(0,-28,0,55);
  light.addColorStop(0,'rgba(6,28,38,.72)'); light.addColorStop(.27,'rgba(169,205,183,.44)');
  light.addColorStop(.50,'rgba(190,208,184,.18)'); light.addColorStop(.8,'rgba(11,34,43,.46)'); light.addColorStop(1,'rgba(3,26,32,.72)');
  ctx.fillStyle = light; ctx.fill(full);
  ctx.save(); ctx.translate(0, 15); ctx.rotate(-.07); ctx.scale(.45, 1);
  ctx.fillStyle = '#8daca0'; ctx.beginPath(); ctx.arc(0,0,37,0,2*Math.PI); ctx.fill();
  for (let r = 36; r >= 8; r -= 1.65) {
    ctx.strokeStyle = r % 3 < 1.4 ? '#28565b' : '#628a7e'; ctx.lineWidth = 1;
    ctx.beginPath(); ctx.arc(0,0,r,0,Math.PI*2); ctx.stroke();
  }
  ctx.fillStyle = '#876a42'; ctx.beginPath(); ctx.arc(0,0,8,0,2*Math.PI); ctx.fill();
  ctx.fillStyle = '#263b3c'; ctx.beginPath(); ctx.arc(-1,0,5.2,0,2*Math.PI); ctx.fill(); ctx.restore();
  ctx.restore();
}

function paperPattern(ctx: Context, outline: Path2D, x: number, y: number, label: string, alpha: number) {
  if (alpha <= .01) return;
  ctx.save(); ctx.translate(x,y); ctx.globalAlpha = alpha;
  ctx.fillStyle = 'rgba(238,222,188,.53)';
  ctx.fill(outline);
  ctx.strokeStyle = '#fff1cf'; ctx.lineWidth = 1.7; ctx.stroke(outline);
  ctx.strokeStyle = '#645d4e'; ctx.lineWidth = .85; ctx.setLineDash([4,3]); ctx.strokeRect(8, 12, 141, 210);
  ctx.setLineDash([]);
  ctx.strokeStyle = '#564f42'; ctx.lineWidth = 1.4;
  ctx.beginPath(); ctx.moveTo(74, 69); ctx.lineTo(74, 133);
  ctx.moveTo(69,76); ctx.lineTo(74,69); ctx.lineTo(79,76);
  ctx.moveTo(69,126); ctx.lineTo(74,133); ctx.lineTo(79,126); ctx.stroke();
  ctx.fillStyle = '#323d37'; ctx.font = '600 16px "Microsoft YaHei", sans-serif';
  ctx.textAlign = 'center'; ctx.fillText(label, 78, 166);
  ctx.restore();
}

function drawScissors(ctx: Context, at: Point, angle: number, phase: number) {
  ctx.save(); ctx.translate(at.x, at.y); ctx.rotate(angle);
  const open = .13 + .14 * (.5 + .5 * Math.sin(phase));
  for (const side of [-1,1]) {
    ctx.save(); ctx.rotate(side * open);
    ctx.fillStyle = side > 0 ? '#c5c6b9' : '#65716f';
    ctx.beginPath(); ctx.moveTo(5,-1.7); ctx.lineTo(-35,side*4.7); ctx.lineTo(-22,-1); ctx.closePath(); ctx.fill();
    ctx.strokeStyle = '#3e493e'; ctx.lineWidth = 3.1;
    ctx.beginPath(); ctx.moveTo(-25,0); ctx.quadraticCurveTo(-34,side*2,-40,side*8); ctx.stroke();
    ctx.strokeStyle = '#592f26'; ctx.lineWidth = 4.6;
    ctx.beginPath(); ctx.ellipse(-43,side*9,10,5.5,-side*.28,0,Math.PI*2); ctx.stroke();
    ctx.restore();
  }
  ctx.fillStyle = '#a98549'; ctx.beginPath(); ctx.arc(-25,0,2.8,0,Math.PI*2); ctx.fill(); ctx.restore();
}

function cutLine(ctx: Context, progress: number, seconds: number) {
  const perimeter = 2*(panelWidth+panelHeight);
  let remaining = progress * 2 * perimeter;
  for (const x of [leftEdge,rightEdge]) {
    const corners = [[x,panelTop],[x+panelWidth,panelTop],[x+panelWidth,panelTop+panelHeight],
      [x,panelTop+panelHeight],[x,panelTop]];
    ctx.strokeStyle = '#ffdfae'; ctx.lineWidth = 2.2;
    for (let i = 0; i < corners.length-1; i++) {
      const [x0,y0] = corners[i]; const [x1,y1] = corners[i+1];
      const length = Math.hypot(x1-x0,y1-y0);
      const f = Math.min(1,remaining/length);
      const point = {x:x0+(x1-x0)*f,y:y0+(y1-y0)*f};
      ctx.beginPath(); ctx.moveTo(x0,y0); ctx.lineTo(point.x,point.y); ctx.stroke();
      if (remaining < length) { drawScissors(ctx,point,Math.atan2(y1-y0,x1-x0),seconds*12); return; }
      remaining -= length;
    }
  }
}

export function createMaterialScene(ctx: Context) {
  const panelOutline = new Path2D('M0 0 Q57 .9 157 0 L157 239 Q112 238 66 240 Q28 241 0 239 Z');
  const wholeCloth = new Path2D('M0 0 H518 V319 Q499 324 476 321 Q444 318 407 322 Q365 327 317 321 Q261 316 185 323 Q128 327 79 320 Q33 314 0 320 Z');
  const strip = new Path2D('M412 54 H518 V319 Q489 324 472 320 Q447 318 412 322 Z');
  const print = jacquard(ctx);
  const table = worktable();
  const scrap = new Path2D(wholeCloth);
  for (const x of [leftEdge,rightEdge]) scrap.addPath(panelOutline, new DOMMatrix().translate(x,panelTop));
  scrap.addPath(strip);

  return (width: number, height: number, position: number, seconds: number, still: boolean) => {
    ctx.setTransform(width / 760, 0, 0, height / 500, 0, 0);
    ctx.drawImage(table,0,0);
    const align = ramp(position,.12,1);
    const release = ramp(position,2.13,3);
    const pattern = ramp(position,.08,.68)*(1-ramp(position,1.32,1.98));
    ctx.save();
    // Long warp is vertical on the cutting table. Both panels share the same repeat origin.
    ctx.transform(1.01,-.09,.235,.94,66,122);
    fabric(ctx, release > .001 ? scrap : wholeCloth, print);
    if (release > .001) {
      for (const x of [leftEdge,rightEdge]) {
        ctx.save();
        ctx.translate((x===leftEdge ? -12 : 9)*release,5*release);
        const panel = new Path2D(); panel.addPath(panelOutline,new DOMMatrix().translate(x,panelTop));
        fabric(ctx,panel,print,true); ctx.restore();
      }
      ctx.save(); ctx.translate(43*release,5*release); ctx.rotate(-.032*release);
      fabric(ctx,strip,print,true);
      ctx.globalAlpha = release;
      for (const x of [429,468]) {
        const tape = new Path2D();
        tape.roundRect(x,87,28,193,2);
        ctx.fillStyle = 'rgba(238,219,183,.79)';ctx.fill(tape);
        ctx.setLineDash([3,3]); ctx.strokeStyle = '#6e705c'; ctx.lineWidth = .8; ctx.strokeRect(x+3,92,22,183);
      }
      ctx.restore();
    }
    spool(ctx,print);
    // A short loose float is visible in the narrow rejected band between panels and clean remnant.
    ctx.save(); ctx.strokeStyle = '#dfc6a6'; ctx.lineWidth = 1.6;
    ctx.stroke(new Path2D('M378 186 Q387 179 388 186 Q388 190 395 183'));
    ctx.strokeStyle = '#efaa92'; ctx.lineWidth = 2.2;
    ctx.beginPath();ctx.ellipse(386,186,16,12,-.27,0,2*Math.PI);ctx.stroke();
    if (position < .85) {
      const sweep = 72 + (still ? .60 : (seconds * .13) % 1) * 216;
      ctx.globalAlpha = (1-ramp(position,.08,.85))*.55;
      ctx.fillStyle='rgba(249,229,177,.28)';ctx.fillRect(12,sweep,clothWidth-24,9);
      ctx.fillStyle='#eedfc0';ctx.fillRect(12,sweep,clothWidth-24,1.1);
    }
    ctx.restore();
    paperPattern(ctx,panelOutline,leftEdge,panelTop,'左帘片',pattern);
    paperPattern(ctx,panelOutline,rightEdge,panelTop+(1-align)*43,'右帘片',pattern);
    if (pattern>.02) {
      ctx.save();ctx.globalAlpha=pattern;ctx.strokeStyle='#f6d1b3';ctx.lineWidth=1.6;ctx.setLineDash([8,4]);
      ctx.beginPath();ctx.moveTo(leftEdge-11,114);ctx.lineTo(rightEdge+panelWidth+6,114);ctx.stroke();ctx.restore();
    }
    if (position>1.32 && release<.99) {
      ctx.save();ctx.globalAlpha=ramp(position,1.32,1.78)*(1-release);
      ctx.strokeStyle='#ded6bc';ctx.lineWidth=1.2;ctx.setLineDash([5,4]);
      for (const x of [leftEdge,rightEdge]) ctx.strokeRect(x,panelTop,panelWidth,panelHeight);
      ctx.setLineDash([]);
      cutLine(ctx, still ? .68 : (seconds * .15) % 1, seconds);
      ctx.restore();
    }
    ctx.restore();
  };
}
