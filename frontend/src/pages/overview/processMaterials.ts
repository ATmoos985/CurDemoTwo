type Context = CanvasRenderingContext2D;
export type Finish = 'steel' | 'titanium' | 'bronze' | 'stock';

const reflections: Record<Finish, string[]> = {
  steel: ['#23343c', '#536971', '#86979a', '#465d67', '#30454d', '#768a91', '#3d5158'],
  titanium: ['#627578', '#9eaaa9', '#c6ccbf', '#899c9e', '#627a80', '#a6b1aa', '#6b8286'],
  bronze: ['#8b5e36', '#c8955a', '#ebc187', '#c09765', '#98663b', '#d5aa75', '#aa7c52'],
  stock: ['#bbbdb5', '#d5d5cd', '#e5e4db', '#c9cac2', '#b7bcb6', '#d8d9d1', '#bbc1bd'],
};

function brushedFinish(ctx: Context, finish: Finish, w: number, h: number) {
  const reflection = ctx.createLinearGradient(0, h * .95, w * .87, 0);
  reflections[finish].forEach((color, i) => reflection.addColorStop(i / 6, color));
  return reflection;
}

export function makeBrush(ctx: Context) {
  const tile = document.createElement('canvas');
  tile.width = 192;
  tile.height = 144;
  const grain = tile.getContext('2d')!;
  let seed = 17231;
  const random = () => {
    seed = (seed * 1664525 + 1013904223) >>> 0;
    return seed / 4294967296;
  };
  for (let i = 0; i < 740; i++) {
    const x = random() * 240 - 48;
    const y = random() * 144;
    grain.fillStyle = i % 3 ? 'rgba(255,252,234,.12)' : 'rgba(22,34,36,.12)';
    grain.fillRect(x, y, 2 + random() * 60, .26 + random() * .4);
  }
  return ctx.createPattern(tile, 'repeat')!;
}

export function roundRect(x: number, y: number, w: number, h: number, r = 3) {
  const path = new Path2D();
  path.roundRect(x, y, w, h, r);
  return path;
}

export function bore(path: Path2D, x: number, y: number, r: number) {
  path.moveTo(x + r, y);
  path.arc(x, y, r, 0, 2 * Math.PI);
  path.closePath();
}

export function part(ctx: Context, brush: CanvasPattern, path: Path2D, w: number, h: number, finish: Finish, lift = 0) {
  ctx.save();
  ctx.translate(lift * .12 + 2, 7 + lift * .5);
  ctx.fillStyle = 'rgba(34,43,40,.14)';
  ctx.fill(path, 'evenodd');
  ctx.restore();
  ctx.save();
  ctx.translate(0, 3.8);
  ctx.fillStyle = finish === 'bronze' ? '#64482e' : '#3c4b4c';
  ctx.fill(path, 'evenodd');
  ctx.restore();
  ctx.fillStyle = brushedFinish(ctx, finish, w, h);
  ctx.fill(path, 'evenodd');
  ctx.fillStyle = brush;
  ctx.fill(path, 'evenodd');
  ctx.lineWidth = 1.3;
  ctx.strokeStyle = 'rgba(255,253,234,.78)';
  ctx.stroke(path);
}

export function wire(ctx: Context, path: Path2D, color: string, dashed = false) {
  ctx.save();
  ctx.lineWidth = 1.5;
  ctx.setLineDash(dashed ? [4, 5] : []);
  ctx.strokeStyle = color;
  ctx.stroke(path);
  ctx.restore();
}

export function place(ctx: Context, x: number, y: number, render: () => void, scale = 1, angle = 0) {
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(angle);
  ctx.scale(scale, scale);
  render();
  ctx.restore();
}

export function bench() {
  const surface = document.createElement('canvas');
  surface.width = 800;
  surface.height = 450;
  const ctx = surface.getContext('2d')!;
  const light = ctx.createRadialGradient(364, 94, 10, 390, 117, 570);
  light.addColorStop(0, '#f6f5ee');
  light.addColorStop(.58, '#e5e5dd');
  light.addColorStop(1, '#c3c7c0');
  ctx.fillStyle = light;
  ctx.fillRect(0, 0, 800, 450);
  const pixels = ctx.getImageData(0, 0, 800, 450);
  let seed = 43;
  for (let i = 0; i < pixels.data.length; i += 4) {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    const noise = (seed >>> 28) * .37 - 2.7;
    pixels.data[i] += noise;
    pixels.data[i + 1] += noise;
    pixels.data[i + 2] += noise;
  }
  ctx.putImageData(pixels, 0, 0);
  // The contact shadow stays on the bench as the samples move above it.
  ctx.save();
  ctx.translate(405, 246);
  ctx.rotate(-.115);
  ctx.scale(1, .31);
  const shadow = ctx.createRadialGradient(0, 0, 32, 0, 0, 357);
  shadow.addColorStop(0, 'rgba(40,49,46,.42)');
  shadow.addColorStop(.66, 'rgba(53,60,54,.22)');
  shadow.addColorStop(1, 'rgba(77,76,64,0)');
  ctx.fillStyle = shadow;
  ctx.fillRect(-360, -360, 720, 720);
  ctx.restore();
  return surface;
}
