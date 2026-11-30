import { useEffect, useRef } from 'react';
import { makeProcessIllustration, type ProcessMode } from './processIllustrations';

export type { ProcessMode } from './processIllustrations';

const descriptions: Record<ProcessMode, string> = {
  nest: '前后身片、袖片和袖口在布幅中成组靠拢。',
  grain: '衣片上的纱向箭头逐渐与布边平行。',
  defect: '局部疵点保留在空位里，袋布向旁边的可用布面移动。',
  guard: '指针将袖片向前片拖动，画面标出会侵入相邻裁片的位置。',
  reuse: '余布移入下一单的排样位置，两条绑带标在可用布面上。',
  kit: 'M 码与 L 码各自归组，最后的袖口片归入对应尺码。',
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
