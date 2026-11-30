import React, { useEffect, useId, useRef, useState } from 'react';
import '../../styles/production-editions.css';

const editions = [
  { id: 'dxf', format: 'DXF', tab: '版型轮廓', title: '把纸样交给制版室', medium: '版型轮廓', detail: '领口、肩线和袖窿勾出前身，袖山上的剪口与袖窿对位。沿同一布纹方向摆放两片，核对各自的裁边。', handoff: '服装制版 · CAD 复核' },
  { id: 'plt', format: 'PLT', tab: '唛架绘图', title: '让绘图笔走完一张唛架', medium: '唛架绘图稿', detail: '笔尖沿前身外缘描出裁边，抬笔跨过片间空隙，再落笔绘出袖山与袖口。两片的位置随唛架保留下来。', handoff: '样衣室 · 唛架绘图仪' },
  { id: 'nc', format: 'G-Code', tab: '裁床刀路', title: '沿裁边走刀，片间抬刀', medium: '裁床刀路', detail: '前身与袖片各走一条闭合裁边，刀头在两片之间抬起换位。实际下刀前，按裁床机型核对程序与起点。', handoff: '裁床工位 · 兼容数控裁床' },
  { id: 'ticket', format: 'PDF', tab: '裁剪工单', title: '把裁片清单交给裁剪组', medium: '裁剪随工单', detail: '把面料、裁片编号和排样小图放进同一张工单。现场按片号辨认前身与袖片，对照清单点收。', handoff: '铺布裁剪 · A4 随工单' },
] as const;
type Edition = typeof editions[number];
type EditionId = Edition['id'];

// Half front and short set-in sleeve share the same warp direction. The
// single notch on the front armscye corresponds to the front sleeve cap.
const front = 'M66 50 Q88 50 94 17 L150 36 C139 65 149 87 159 97 L155 99 L162 101 Q171 107 181 110 L176 192 Q125 201 66 196 Z';
const sleeve = 'M209 112 Q217 98 225 77 L231 77 L228 72 Q245 35 267 27 Q285 21 300 38 Q316 55 325 74 L321 77 L327 78 L329 82 L325 85 L331 87 Q339 102 346 111 L323 176 Q277 184 235 177 Z';
const outlines = [front, sleeve];
const grainLines = 'M104 80V164m-3-4 3 4 3-4m-6-76 3-4 3 4M276 65v83m-3-4 3 4 3-4m-6-75 3-4 3 4';

function EditionDrawing({ mode }: { mode: EditionId }) {
  const prefix = useId().replace(/:/g, '');
  const cutting = mode === 'nc';
  const pattern = mode === 'dxf';
  return (
    <svg className="cp-ed-drawing" viewBox="0 0 400 218" fill="none" aria-hidden="true">
      <defs>
        <pattern id={prefix + '-twill'} width="3.5" height="3.5" patternUnits="userSpaceOnUse">
          <rect width="3.5" height="3.5" fill="#345167" />
          <path d="M-1 1L1-1M-.5 4l5-5m-2 6 2-2" stroke="#c2ced0" strokeOpacity=".38" strokeWidth=".85" />
          <path d="M0 0v3.5" stroke="#112b43" strokeWidth=".5" />
        </pattern>
      </defs>
      {cutting && <g>
        {outlines.map(d => <g key={d}>
          <path d={d} transform="translate(0 3)" fill="#716954" />
          <path d={d} fill={'url(#' + prefix + '-twill)'} stroke="#c0c7be" strokeWidth="1.1" />
        </g>)}
      </g>}
      {pattern && <g className="cp-ed-projection" stroke="currentColor" strokeWidth=".7">
        <path d="M69 53q22-1 27-29l50 15q-10 44 30 72l-4 77q-43 8-103 5Z" strokeDasharray="3 3" />
        <path d="M214 111q28-68 55-80 24-9 53 49l20 32-22 60q-41 8-82 1Z" strokeDasharray="3 3" />
        <path d="M79 47 55 25H30m115 17 28-20h18m-32 77 15-17h16m37-4-11-15h-17" />
        <text x="25" y="20">领口</text><text x="169" y="18">肩点</text>
        <text x="167" y="77">袖窿</text><text x="195" y="59">剪口</text>
      </g>}
      <g className="cp-ed-path-base" stroke="currentColor" strokeLinejoin="round">
        {outlines.map(path => <path key={path} d={path} />)}
      </g>
      <g className="cp-ed-grain" stroke="currentColor" strokeWidth="1">
        <path d={grainLines} />
        <text x="113" y="126">前身 F</text><text x="284" y="111">袖片 S</text>
      </g>
      {mode !== 'ticket' && <>
        <g className="cp-ed-path-ink" stroke="currentColor" strokeLinecap="round" strokeLinejoin="round">
          {outlines.map(path => <path className="cp-ed-trace" key={path} d={path} />)}
        </g>
        <g className="cp-ed-tool" opacity="0">
          {cutting ? <g>
            <ellipse cx="1" cy="2" rx="10" ry="3" fill="#172328" fillOpacity=".4" />
            <path d="m-2-15 10 3-8 13-3-1Z" fill="#e8e6d5" stroke="#6e7370" strokeWidth=".8" />
            <path d="m-5-27 14 2-.8 15-13.4-2z" fill="#b76d43" stroke="#4d433e" />
            <path d="m-3-25 4 .65-.9 11-4-.65z" fill="#d59d70" />
          </g> : mode === 'plt' ? <g transform="rotate(24)">
            <path d="M-4 -9 -4 -34Q0 -39 4 -34V-9L0 0Z" fill="#3b5058" stroke="#172d36" strokeWidth="1.1" />
            <path d="M-2 -10v-23" stroke="#afbfc2" strokeWidth="1.4" />
            <path d="M-3 -9H3L0 -1Z" fill="#a76d45" />
          </g> : <circle r="3" fill="#ffbd68" />}
        </g>
      </>}
    </svg>
  );
}

function Sheet({ edition }: { edition: Edition }) {
  if (edition.id === 'ticket') {
    return <div className="cp-ed-sheet cp-ed-order" aria-hidden="true">
      <div className="cp-ed-order-head"><small>CUTPLAN / CUTTING ROOM</small><strong>样衣裁剪随工单</strong></div>
      <div className="cp-ed-order-row"><span>面料</span><b>靛蓝斜纹棉布</b></div>
      <div className="cp-ed-order-figure"><EditionDrawing mode="ticket" /></div>
      <div className="cp-ed-order-cols"><span>片号</span><span>裁片名称</span><span>数量</span></div>
      <div className="cp-ed-order-cols"><b>F</b><b>前身样片</b><b>1 片</b></div>
      <div className="cp-ed-order-cols"><b>S</b><b>袖片样片</b><b>1 片</b></div>
      <div className="cp-ed-order-row"><span>裁剪复核</span><i /></div>
    </div>;
  }
  return <div className={'cp-ed-sheet cp-ed-sheet-' + edition.id} aria-hidden="true">
    <div className="cp-ed-sheet-head">
      <span>{edition.id === 'dxf' ? 'CUTPLAN / PATTERN' : edition.id === 'plt' ? 'CUTPLAN / MARKER' : 'CUTPLAN / CUTTING BED'}</span>
      <span>{edition.id === 'dxf' ? '基础版型' : edition.id === 'plt' ? '绘图样张' : '铺布裁剪'}</span>
    </div>
    <EditionDrawing mode={edition.id} />
    <div className="cp-ed-sheet-foot">
      <span>前身 / 袖片</span><span>{edition.id === 'dxf' ? '裁边 · 缝线 · 纱向' : edition.id === 'plt' ? '笔迹 / 平面展开' : '靛蓝斜纹布 / 下刀路径'}</span>
    </div>
  </div>;
}

function useProofPlayback(surface: React.RefObject<HTMLDivElement | null>, edition: EditionId, replay: number, motionEnabled: boolean) {
  const enabled = useRef(motionEnabled);
  const syncPlayback = useRef<(() => void) | null>(null);
  useEffect(() => {
    enabled.current = motionEnabled;
    syncPlayback.current?.();
  }, [motionEnabled]);

  useEffect(() => {
    const node = surface.current;
    if (!node) return;
    const nib = node.querySelector<SVGGElement>('.cp-ed-tool');
    let previousEnd: DOMPoint | undefined;
    let total = 0;
    const paths = Array.from(node.querySelectorAll<SVGPathElement>('.cp-ed-trace')).map(path => {
      const length = path.getTotalLength();
      const start = path.getPointAtLength(0);
      const from = previousEnd || start;
      const travel = edition === 'dxf' ? 0 : Math.hypot(start.x - from.x, start.y - from.y);
      const begin = total;
      const ink = begin + travel;
      total = ink + length;
      previousEnd = path.getPointAtLength(length);
      return { path, length, begin, ink, travel, from, start };
    });
    const duration = edition === 'ticket' ? 1250 : 3700;
    let elapsed = 0;
    let last = 0;
    let frame = 0;
    let visible = !('IntersectionObserver' in window);

    function draw(progress: number) {
      node!.style.setProperty('--ed-progress', String(progress));
      const position = total * progress;
      for (const { path, length, begin, ink, travel, from, start } of paths) {
        const distance = Math.min(length, Math.max(0, position - ink));
        path.style.strokeDasharray = String(length);
        path.style.strokeDashoffset = String(length - distance);
        if (nib && position >= begin && position <= ink + length) {
          const lifted = travel > 0 && position < ink;
          const u = lifted ? (position - begin) / travel : 0;
          const point = lifted
            ? { x: from.x + (start.x - from.x) * u, y: from.y + (start.y - from.y) * u }
            : path.getPointAtLength(distance);
          nib.setAttribute('transform', `translate(${point.x} ${point.y})`);
          nib.setAttribute('opacity', progress === 0 || progress === 1 ? '0' : lifted ? '.42' : '1');
        }
      }
    }

    function tick(now: number) {
      elapsed = Math.min(duration, elapsed + (last ? now - last : 0));
      draw(elapsed / duration);
      last = now;
      if (elapsed < duration) frame = requestAnimationFrame(tick);
    }
    function sync() {
      cancelAnimationFrame(frame);
      last = 0;
      if (enabled.current && visible && !document.hidden && elapsed < duration) {
        frame = requestAnimationFrame(tick);
      }
    }
    // Display the whole sheet when still; the first play starts at the first outline.
    draw(enabled.current ? 0 : 1);
    const observer = typeof IntersectionObserver === 'undefined' ? null : new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      sync();
    }, { threshold: .15 });
    observer?.observe(node);
    document.addEventListener('visibilitychange', sync);
    syncPlayback.current = sync;
    sync();
    return () => {
      cancelAnimationFrame(frame);
      observer?.disconnect();
      document.removeEventListener('visibilitychange', sync);
      syncPlayback.current = null;
    };
  }, [surface, edition, replay]);
}

export function ProductionEditions({ motionEnabled }: { motionEnabled: boolean }) {
  const [edition, setEdition] = useState<Edition>(editions[0]);
  const [replay, setReplay] = useState(0);
  const surface = useRef<HTMLDivElement>(null);
  useProofPlayback(surface, edition.id, replay, motionEnabled);

  return <section className="cp-editions" id="cp-output-editions" tabIndex={-1} aria-label="从排样图到裁床">
    <header className="cp-ed-heading">
      <div><span className="cp-brand-kicker" lang="en">PRODUCTION OUTPUT</span><h2>从排样图到裁床</h2></div>
      <p>同一套前身与袖片，如何从制版室送到裁床？<br />翻看四份输出样张。</p>
    </header>
    <div className="cp-ed-book">
      <div className="cp-ed-selector" role="group" aria-label="选择输出样张">
        {editions.map(item => <button type="button" key={item.id} aria-pressed={edition.id === item.id}
          aria-controls="cp-ed-proof" onClick={() => setEdition(item)}>
          <b>{item.format}</b><span>{item.tab}</span>
        </button>)}
      </div>
      <div className={'cp-ed-desk cp-ed-desk-' + edition.id} id="cp-ed-proof" data-edition={edition.id}>
        <div className="cp-ed-bench" ref={surface} role="img" aria-label={edition.medium + '样张，前身与短袖裁片位于同一幅布上'}>
          <Sheet key={edition.id} edition={edition} />
        </div>
        <div className="cp-ed-note">
          <span className="cp-ed-extension" aria-hidden="true">{edition.id === 'ticket' ? '.pdf' : '.' + edition.id}</span>
          <div aria-live="polite" aria-atomic="true">
            <h3>{edition.title}</h3><p>{edition.detail}</p>
            <div className="cp-ed-handoff"><span>交付工位</span><b>{edition.handoff}</b></div>
          </div>
          {motionEnabled && <button type="button" className="cp-ed-replay" onClick={() => setReplay(value => value + 1)}>
            <svg aria-hidden="true" width="15" height="15" fill="none" viewBox="0 0 16 16"><path d="M3.2 5.3a5.1 5.1 0 1 1-.3 4.5M3.2 1.7v3.8H7" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" strokeLinejoin="round" /></svg>
            重演样张
          </button>}
        </div>
      </div>
    </div>
  </section>;
}
