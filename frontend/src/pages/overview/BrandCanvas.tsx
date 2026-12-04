import React, { useEffect, useRef } from 'react';
import { useInViewport } from './useBrandMotion';

export type BrandDrawFn = (
  ctx: CanvasRenderingContext2D,
  timeSec: number,
  width: number,
  height: number,
  options: { dark: boolean; reduced: boolean }
) => void;

export interface BrandCanvasProps {
  draw: BrandDrawFn;
  motionEnabled: boolean;
  className?: string;
  ariaLabel: string;
  staticTime?: number;
  testId?: string;
}

function isDarkTheme(): boolean {
  if (typeof document === 'undefined') return false;
  return document.documentElement.dataset.theme === 'dark';
}

export const BrandCanvas: React.FC<BrandCanvasProps> = ({
  draw,
  motionEnabled,
  className,
  ariaLabel,
  staticTime = 3.2,
  testId
}) => {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const inView = useInViewport(canvasRef, 0.04);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    let rafId = 0;
    let startTs = 0;
    let lastTimeSec = motionEnabled ? 0 : staticTime;
    let width = 0;
    let height = 0;

    const measureAndPaint = (timeSec: number) => {
      lastTimeSec = timeSec;
      const rect = canvas.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const nextW = Math.max(1, Math.round(rect.width));
      const nextH = Math.max(1, Math.round(rect.height));
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      if (canvas.width !== Math.round(nextW * dpr) || canvas.height !== Math.round(nextH * dpr)) {
        canvas.width = Math.round(nextW * dpr);
        canvas.height = Math.round(nextH * dpr);
      }
      width = nextW;
      height = nextH;
      ctx.save();
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      draw(ctx, timeSec, width, height, {
        dark: isDarkTheme(),
        reduced: !motionEnabled
      });
      ctx.restore();
    };

    const currentSampleTime = () =>
      motionEnabled ? (startTs ? (performance.now() - startTs) / 1000 : lastTimeSec) : staticTime;

    measureAndPaint(motionEnabled ? 0 : staticTime);

    const resizeObserver =
      typeof ResizeObserver !== 'undefined'
        ? new ResizeObserver(() => measureAndPaint(currentSampleTime()))
        : null;
    resizeObserver?.observe(canvas);

    const themeObserver = new MutationObserver(() => {
      measureAndPaint(currentSampleTime());
    });
    themeObserver.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-theme']
    });

    if (motionEnabled && inView) {
      const tick = (now: number) => {
        if (!startTs) startTs = now;
        const elapsed = (now - startTs) / 1000;
        measureAndPaint(elapsed);
        rafId = window.requestAnimationFrame(tick);
      };
      rafId = window.requestAnimationFrame(tick);
    }

    return () => {
      if (rafId) window.cancelAnimationFrame(rafId);
      resizeObserver?.disconnect();
      themeObserver.disconnect();
    };
  }, [draw, motionEnabled, inView, staticTime]);

  return (
    <canvas
      ref={canvasRef}
      className={className}
      role="img"
      aria-label={ariaLabel}
      data-testid={testId}
      data-motion-active={motionEnabled && inView ? 'true' : 'false'}
    />
  );
};
