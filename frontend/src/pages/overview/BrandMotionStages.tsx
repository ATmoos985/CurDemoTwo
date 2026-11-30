import { useEffect, useRef } from 'react';
import { makeProcessIllustration, type ProcessMode } from './processIllustrations';

export type { ProcessMode } from './processIllustrations';

const descriptions: Record<ProcessMode, string> = {
  defect: '扫描标出母板上的疵点，裁片向侧面移动，为禁入区留出空间。',
  nest: '三块带孔零件靠拢，互补凹凸轮廓沿同一条缝隙嵌合。',
  slit: '整幅母卷展开后经过圆刀，分成不同宽度的连续窄卷。',
  guard: '拖动指针越过安全间隙时，虚线显示碰撞位置，实体零件停在边界。',
  reuse: '上张料板的整块余料移入下一张工单，在保留的材料上排入新零件。',
  export: '实料与虚拟料沿两条路径汇入同一张裁切图，生成设备刀路与工单。',
};

const cycleMs = 6400;
const settledMs = cycleMs * .72;

export function ProcessCanvas({ mode, paused }: { mode: ProcessMode; paused: boolean }) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const pausedRef = useRef(paused);
  const syncRef = useRef<(() => void) | null>(null);

  useEffect(() => {
    pausedRef.current = paused;
    syncRef.current?.();
  }, [paused]);

  useEffect(() => {
    const canvas = canvasRef.current;
    const ctx = canvas?.getContext('2d', { alpha: false });
    if (!canvas || !ctx) return;

    const motion = window.matchMedia('(prefers-reduced-motion: reduce)');
    const draw = makeProcessIllustration(ctx, mode);
    let elapsed = motion.matches || pausedRef.current ? settledMs : cycleMs * .1;
    let frame = 0;
    let previousTime = 0;
    let visible = typeof IntersectionObserver === 'undefined';

    function paint() {
      draw(elapsed / cycleMs, canvas!.width, canvas!.height);
    }

    function animate(now: number) {
      elapsed = (elapsed + (previousTime ? Math.min(now - previousTime, 80) : 0)) % cycleMs;
      previousTime = now;
      paint();
      frame = requestAnimationFrame(animate);
    }

    function sync() {
      cancelAnimationFrame(frame);
      previousTime = 0;
      if (motion.matches) {
        elapsed = settledMs;
        paint();
      } else if (visible && !document.hidden && !pausedRef.current) {
        frame = requestAnimationFrame(animate);
      }
    }

    function resize() {
      const { width, height } = canvas!.getBoundingClientRect();
      const dpr = Math.min(2, window.devicePixelRatio || 1);
      if (!width || !height) return;
      canvas!.width = Math.max(1, Math.round(width * dpr));
      canvas!.height = Math.max(1, Math.round(height * dpr));
      paint();
    }

    const resizeObserver = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(resize);
    const intersection = typeof IntersectionObserver === 'undefined' ? null : new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      sync();
    });
    resizeObserver?.observe(canvas);
    intersection?.observe(canvas);
    window.addEventListener('resize', resize);
    document.addEventListener('visibilitychange', sync);
    motion.addEventListener('change', sync);
    syncRef.current = sync;
    resize();
    sync();
    return () => {
      syncRef.current = null;
      cancelAnimationFrame(frame);
      resizeObserver?.disconnect();
      intersection?.disconnect();
      window.removeEventListener('resize', resize);
      document.removeEventListener('visibilitychange', sync);
      motion.removeEventListener('change', sync);
    };
  }, [mode]);

  return <canvas className="cp-process-canvas" ref={canvasRef} width="800" height="450"
    data-process-mode={mode} role="img" aria-label={descriptions[mode]} />;
}
