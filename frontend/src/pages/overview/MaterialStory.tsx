import React, { useEffect, useRef, useState } from 'react';
import { createMaterialScene } from './materialStoryScene';
import { CurtainSlitting } from './CurtainSlitting';
import '../../styles/material-story.css';

const chapters = [
  {
    label: '验布', title: '展开提花布，圈出跳纱',
    copy: '沿卷长展开布面，在疵点两侧留出安全余量。左右主帘要成对落在可用幅宽内，布边也要避开。',
    detail: '珊瑚色划粉圈住一处跳纱。保留它在卷面上的位置，后面摆样时还会用到。'
  },
  {
    label: '对花', title: '两片主帘，花头落在同一行',
    copy: '保持两片纸样的布纹方向一致，再沿卷长移动右片，让同一组枝叶花纹在左右帘片上对齐。',
    detail: '横向划粉线指向同一花回。纸样外缘是裁剪线，里面的虚线标出折边余量。'
  },
  {
    label: '裁片', title: '沿纸样外缘裁出左右片',
    copy: '主帘以完整长片裁出。先核对成对纸样的上端、布纹方向和折边余量，再沿外轮廓下剪。',
    detail: '剪刀沿同一片布料上的排样线前进。疵点落在主帘以外，另一侧仍有一条连续的好布。'
  },
  {
    label: '配带', title: '剩下的长布条，再排一对绑带',
    copy: '把可用长条与带疵的零碎布边分开。实际裁后登记尺寸，下一单需要同色绑带时，就能按余布的幅宽与花向试排。',
    detail: '右侧移出的同色布条保留原来的织纹。两条窄纸样给出顺纹裁绑带的一种排法。'
  }
] as const;

const stackedLayout = '(max-width: 900px)';

export function MaterialStory({ motionEnabled }: { motionEnabled: boolean }) {
  const sectionRef = useRef<HTMLElement>(null);
  const stageRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const textRefs = useRef<Array<HTMLLIElement | null>>([]);
  const chooseRef = useRef<(index: number) => void>(() => {});
  const motionRef = useRef(motionEnabled);
  const pausedRef = useRef(false);
  const syncPlayback = useRef<(() => void) | null>(null);
  const [chapter, setChapter] = useState(0);
  const [paused, setPaused] = useState(false);

  useEffect(() => {
    motionRef.current = motionEnabled;
    pausedRef.current = paused;
    syncPlayback.current?.();
  }, [motionEnabled, paused]);

  useEffect(() => {
    const section = sectionRef.current;
    const stage = stageRef.current;
    const canvas = canvasRef.current;
    const scroller = section?.closest<HTMLElement>('.cp-brand-page');
    if (!section || !stage || !canvas || !scroller) return;

    const ctx = canvas.getContext('2d', { alpha: false });
    const stacked = window.matchMedia(stackedLayout);
    let paint: ReturnType<typeof createMaterialScene> | undefined;
    let visible = typeof IntersectionObserver === 'undefined';
    let current = 0;
    let target = 0;
    let selected = 0;
    let staticPreview = !motionRef.current;
    let clock = 0;
    let previous = 0;
    let frame = 0;
    let stickyTop = 0;

    function selectAt(position: number) {
      target = Math.max(0, Math.min(chapters.length - 1, position));
      const index = Math.round(target);
      if (index !== selected) {
        selected = index;
        setChapter(index);
        if (!motionRef.current || pausedRef.current) current = selected;
      }
      requestPaint();
    }

    function draw(now: number) {
      frame = 0;
      if (!visible || document.hidden || !ctx) return;
      const delta = previous ? Math.min(75, now - previous) : 16;
      previous = now;
      const playing = motionRef.current && !pausedRef.current;
      if (playing) {
        staticPreview = false;
        clock += delta / 1000;
        current += (target - current) * (1 - Math.exp(-delta / 85));
        if (Math.abs(target - current) < .001) current = target;
      }
      paint ??= createMaterialScene(ctx);
      paint(canvas!.width, canvas!.height, current, clock, staticPreview);
      // The inspection light and dressmaking shears keep moving while visible.
      // The paper patterns and the recovered tieback strip settle into place.
      const machineRunning = current < .92 || (current > 1.32 && current <= 2.17);
      if (playing && (current !== target || machineRunning)) requestPaint();
    }

    function requestPaint() {
      if (!frame && visible && !document.hidden && ctx) frame = requestAnimationFrame(draw);
    }

    function viewportAnchor() {
      const bounds = scroller!.getBoundingClientRect();
      if (stacked.matches) {
        const textTop = Math.min(scroller!.clientHeight, stickyTop + stage!.offsetHeight);
        return bounds.top + textTop + (scroller!.clientHeight - textTop) * .45;
      }
      return bounds.top + Math.min(scroller!.clientHeight * .55, stage!.offsetHeight * .56 + 97);
    }

    function updatePosition() {
      const anchor = viewportAnchor();
      const centers = textRefs.current.map(node => {
        const box = node!.getBoundingClientRect();
        return box.top + box.height / 2;
      });
      let index = 0;
      while (index < centers.length - 2 && anchor >= centers[index + 1]) index++;
      selectAt(index + (anchor - centers[index]) / Math.max(1, centers[index + 1] - centers[index]));
    }

    function resize() {
      const box = canvas!.getBoundingClientRect();
      stickyTop = parseFloat(getComputedStyle(stage!).top) || 0;
      const ratio = Math.min(window.devicePixelRatio || 1, 1.75);
      const w = Math.max(1, Math.round(box.width * ratio));
      const h = Math.max(1, Math.round(box.height * ratio));
      if (w !== canvas!.width || h !== canvas!.height) {
        canvas!.width = w;
        canvas!.height = h;
      }
      updatePosition();
      requestPaint();
    }

    function syncVisibility() {
      cancelAnimationFrame(frame);
      frame = 0;
      previous = 0;
      if (visible) updatePosition();
      requestPaint();
    }

    chooseRef.current = index => {
      const bounds = textRefs.current[index]!.getBoundingClientRect();
      scroller.scrollBy({
        top: bounds.top + bounds.height / 2 - viewportAnchor(),
        behavior: motionRef.current ? 'smooth' : 'instant'
      });
    };
    syncPlayback.current = () => {
      previous = 0;
      requestPaint();
    };

    const observer = typeof IntersectionObserver === 'undefined' ? null : new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      syncVisibility();
    }, { root: scroller });
    const resizeObserver = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(resize);
    const onScroll = () => { if (visible) updatePosition(); };
    observer?.observe(stage);
    resizeObserver?.observe(canvas);
    scroller.addEventListener('scroll', onScroll, { passive: true });
    window.addEventListener('resize', resize);
    document.addEventListener('visibilitychange', syncVisibility);
    stacked.addEventListener('change', resize);
    resize();
    return () => {
      cancelAnimationFrame(frame);
      observer?.disconnect();
      resizeObserver?.disconnect();
      scroller.removeEventListener('scroll', onScroll);
      window.removeEventListener('resize', resize);
      document.removeEventListener('visibilitychange', syncVisibility);
      stacked.removeEventListener('change', resize);
      chooseRef.current = () => {};
      syncPlayback.current = null;
    };
  }, []);

  return (
    <section id="cp-material-story" ref={sectionRef} tabIndex={-1} aria-labelledby="cp-material-title" className="cp-material-story">
      <header className="cp-material-heading">
        <div>
          <span className="cp-brand-kicker" lang="en">CURTAIN CUTTING STUDY</span>
          <h2 id="cp-material-title">一幅窗帘的裁剪过程</h2>
        </div>
        <p>跟随一卷青蓝提花布，从两片对花主帘，看到下一单的同色绑带。</p>
      </header>
      <div className="cp-material-layout">
        <div className="cp-material-stage" ref={stageRef}>
          <figure>
            <canvas ref={canvasRef} width={760} height={500} role="img"
              aria-label={chapters[chapter].title + '。' + chapters[chapter].detail} />
            <figcaption>
              <span>提花帘布 <i aria-hidden="true">/</i> <span>{chapters[chapter].label}</span></span>
              {!motionEnabled ? <span>随滚动查看</span> : (
                <button type="button" className="cp-story-pause"
                  aria-label={paused ? '播放窗帘裁剪演示' : '暂停窗帘裁剪演示'}
                  onClick={() => setPaused(value => !value)}>
                  <i className={paused ? 'cp-brand-play-icon' : 'cp-brand-pause-icon'} aria-hidden="true" />
                  {paused ? '播放' : '暂停'}
                </button>
              )}
            </figcaption>
          </figure>
          <div role="group" aria-label="跳至下料工序" className="cp-material-nav">
            {chapters.map((item, index) => (
              <button key={item.label} type="button" aria-pressed={chapter === index}
                aria-controls={'cp-material-step-' + index} onClick={() => chooseRef.current(index)}>
                <span aria-hidden="true">0{index + 1} </span>{item.label}
              </button>
            ))}
          </div>
        </div>
        <ol className="cp-material-script">
          {chapters.map((item, index) => (
            <li key={item.label} id={'cp-material-step-' + index} data-active={chapter === index}
              ref={node => { textRefs.current[index] = node; }}>
              <div className="cp-material-step-heading">
                <span className="cp-material-step-index" aria-hidden="true">0{index + 1}</span>
                <h3>{item.title}</h3>
              </div>
              <p>{item.copy}</p>
              <p className="cp-material-note">{item.detail}</p>
            </li>
          ))}
        </ol>
      </div>
      <CurtainSlitting motionEnabled={motionEnabled} />
    </section>
  );
}
