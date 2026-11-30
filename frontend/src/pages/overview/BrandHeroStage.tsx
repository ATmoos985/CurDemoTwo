import React, { useEffect, useId, useRef } from 'react';
import '../../styles/brand-hero-stage.css';

type Material = 'garment' | 'curtain';

// Registered against the rendered cloth's selvage in original image coordinates.
function curtainSeamX(y: number) {
  return 1182 - 193 * y / 820 + 18 * Math.sin(4 * y / 820);
}
const guideHeights = [650, 525, 400, 275, 150];
const curtainSeam = Array.from({ length: 32 }, (_, index) => {
  const y = 740 - 20 * index;
  return `${index ? 'L' : 'M'}${curtainSeamX(y).toFixed(2)} ${y}`;
}).join(' ');

const samples = {
  curtain: {
    photo: new URL('../../assets/cutplan-curtain.webp', import.meta.url).href,
    width: 1824, height: 820,
    caption: '花位',
    seam: curtainSeam,
    outlines: [] as string[],
    plate: `${curtainSeam} L1580 120 L1415 740 Z`,
    accent: '#f1dfae', wash: '#c6dac2'
  },
  garment: {
    photo: new URL('../../assets/cutplan-textile.webp', import.meta.url).href,
    width: 1942, height: 809,
    caption: '裁边',
    seam: 'M1657 124 C1560 156 1442 186 1355 224 C1325 275 1340 345 1303 411 C1264 485 1206 510 1128 536 C1062 557 996 576 931 609 C893 630 860 685 848 733 L832 808',
    outlines: [
      'M1598 46 C1503 83 1379 125 1287 152 C1275 215 1264 313 1225 374 C1190 435 1116 477 1025 507 C937 534 876 549 824 572 L771 724',
      'M913 86 C930 164 946 254 925 333 C907 416 842 485 711 550 L667 650',
      'M1677 491 C1646 554 1650 625 1620 690 C1601 737 1535 765 1459 776 L1309 790'
    ],
    plate: 'M1657 124 C1560 156 1442 186 1355 224 C1325 275 1340 345 1303 411 C1264 485 1206 510 1128 536 C1062 557 996 576 931 609 C893 630 860 685 848 733 L832 809 H1309 L1459 776 C1535 765 1601 737 1620 690 C1650 625 1646 554 1677 491 L1942 440 V245 Z',
    accent: '#ffe3a3', wash: '#90b6ff'
  }
} as const;

function ramp(value: number, start: number, end: number) {
  const p = Math.max(0, Math.min(1, (value - start) / (end - start)));
  return p * p * (3 - 2 * p);
}

export function BrandHeroStage({ material, paused }: { material: Material; paused: boolean }) {
  const stageRef = useRef<HTMLDivElement>(null);
  const seamRef = useRef<SVGPathElement>(null);
  const lensRef = useRef<SVGGElement>(null);
  const detailRef = useRef<SVGGElement>(null);
  const planRef = useRef<SVGGElement>(null);
  const cameraRef = useRef<SVGGElement>(null);
  const bandRef = useRef<SVGLinearGradientElement>(null);
  const syncRef = useRef<(() => void) | null>(null);
  const pauseRef = useRef(paused);
  const uid = 'cp-optic-' + useId().replace(/[^a-zA-Z0-9_-]/g, '');
  const source = samples[material];
  const local = (id: string) => `url(#${uid}-${id})`;

  useEffect(() => {
    pauseRef.current = paused;
    syncRef.current?.();
  }, [paused]);

  useEffect(() => {
    const stage = stageRef.current;
    const seam = seamRef.current;
    const lens = lensRef.current;
    const detail = detailRef.current;
    const plan = planRef.current;
    const camera = cameraRef.current;
    const band = bandRef.current;
    if (!stage || !seam || !lens || !detail || !plan || !camera || !band) return;
    const length = seam.getTotalLength();
    const motionPreference = window.matchMedia('(prefers-reduced-motion: reduce)');
    const duration = 11000;
    let elapsed = 350;
    let previous = 0;
    let frame = 0;
    let visible = !('IntersectionObserver' in window);

    const paint = () => {
      const t = elapsed / duration;
      const reveal = ramp(t, 0, .12) * (1 - ramp(t, .77, .97));
      const along = ramp(t, .025, .69);
      const point = seam.getPointAtLength(along * length);
      const aperture = .4 + .6 * reveal;
      const scale = 1 + .025 * reveal;
      // The source photograph and both optical overlays share the same crop and lens axis.
      camera.setAttribute('transform', `translate(${source.width * .72 * (1 - scale)} ${source.height * .62 * (1 - scale)}) scale(${scale})`);
      lens.setAttribute('transform', `translate(${point.x} ${point.y}) scale(${aperture})`);
      lens.setAttribute('opacity', String(reveal));
      const magnification = 1.8 / aperture;
      detail.setAttribute('transform', `scale(${magnification}) translate(${-point.x} ${-point.y})`);
      seam.setAttribute('stroke-dashoffset', String(1 - along));
      seam.setAttribute('opacity', String(reveal));
      plan.setAttribute('opacity', String(reveal * (.38 + .62 * ramp(t, .17, .60))));
      band.setAttribute('gradientTransform', `translate(${-660 + 2320 * ramp(t, .06, .95)} 0) rotate(-18)`);
    };

    const tick = (now: number) => {
      if (!previous) previous = now;
      const delta = now - previous;
      if (delta >= 1000 / 30) {
        elapsed = (elapsed + Math.min(delta, 100)) % duration;
        previous = now;
        paint();
      }
      frame = requestAnimationFrame(tick);
    };

    const sync = () => {
      cancelAnimationFrame(frame);
      previous = 0;
      const running = visible && !document.hidden && !motionPreference.matches && !pauseRef.current;
      stage.dataset.running = String(running);
      if (motionPreference.matches) {
        elapsed = duration * .44;
        paint();
      }
      if (running) frame = requestAnimationFrame(tick);
    };
    const observer = 'IntersectionObserver' in window ? new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      sync();
    }) : null;
    observer?.observe(stage);
    motionPreference.addEventListener('change', sync);
    document.addEventListener('visibilitychange', sync);
    syncRef.current = sync;
    paint();
    sync();
    return () => {
      syncRef.current = null;
      observer?.disconnect();
      motionPreference.removeEventListener('change', sync);
      document.removeEventListener('visibilitychange', sync);
      cancelAnimationFrame(frame);
    };
  }, [material, source]);

  return (
    <div className="cp-hero-stage" ref={stageRef} data-material={material} aria-hidden="true">
      <svg className="cp-hero-stage-plate" viewBox={`0 0 ${source.width} ${source.height}`} focusable="false">
        <defs>
          <image id={uid + '-photo'} href={source.photo} width={source.width} height={source.height} />
          <path id={uid + '-line'} d={source.seam} />
          <clipPath id={uid + '-lens'}><circle r="129" /></clipPath>
          <pattern id={uid + '-hatch'} width="14" height="14" patternUnits="userSpaceOnUse" patternTransform="rotate(34)">
            <path d="M0 0V14" stroke={source.wash} strokeWidth="1.6" opacity=".66" />
          </pattern>
          <linearGradient id={uid + '-band'} ref={bandRef} gradientUnits="userSpaceOnUse" x1="0" x2="700">
            <stop stopColor={source.wash} stopOpacity="0" />
            <stop offset=".25" stopColor={source.wash} stopOpacity=".18" />
            <stop offset=".68" stopColor={source.accent} stopOpacity=".44" />
            <stop offset=".70" stopColor={source.accent} stopOpacity=".85" />
            <stop offset=".71" stopColor={source.wash} stopOpacity=".13" />
            <stop offset="1" stopOpacity="0" />
          </linearGradient>
          <linearGradient id={uid + '-rim'} x1="0" y1="0" x2=".65" y2="1">
            <stop stopColor="#f9f1c9" /><stop offset=".28" stopColor="#5e7379" />
            <stop offset=".55" stopColor="#c4e4e6" /><stop offset=".85" stopColor="#24383d" />
            <stop offset="1" stopColor="#eac78d" />
          </linearGradient>
          <radialGradient id={uid + '-glass'} cx=".43" cy=".4" r=".65">
            <stop offset=".60" stopColor="#c5faff" stopOpacity="0" />
            <stop offset=".9" stopColor="#194758" stopOpacity=".20" />
            <stop offset="1" stopColor="#b8e7ec" stopOpacity=".46" />
          </radialGradient>
        </defs>
        <g ref={cameraRef}>
          <use href={'#' + uid + '-photo'} />
          <g ref={planRef} opacity="0" fill="none">
            {material === 'garment' && <path d={source.plate} fill={local('hatch')} opacity=".58" />}
            <path d={source.plate} fill={local('band')} />
            {source.outlines.map((d) => <path key={d} d={d} stroke={source.wash} opacity=".68" strokeWidth="1.8" />)}
            {material === 'curtain' && guideHeights.map((y) => (
              <g key={y} transform={`translate(${curtainSeamX(y)} ${y})`} stroke={source.accent}>
                <path d="M-102 0h78 m48 0h78" strokeDasharray="3 6" opacity=".8" />
                <path d="M-25 -5v10 m50 -10v10 M-25 0h16 M9 0h16" strokeWidth="2" />
              </g>
            ))}
            {material === 'garment' && <use href={'#' + uid + '-line'} transform="translate(13 3)"
              stroke={source.accent} strokeWidth="2" strokeDasharray="8 7" />}
          </g>
          <path ref={seamRef} d={source.seam} fill="none" stroke={source.accent} strokeWidth="3"
            pathLength="1" strokeDasharray="1" strokeDashoffset="1" />
          <g ref={lensRef} opacity="0">
            <circle cy="5" r="138" fill="#020b10" opacity=".62" />
            <circle r="134" fill="#1a292f" stroke={local('rim')} strokeWidth="4" />
            <g clipPath={local('lens')}>
              <g ref={detailRef}>
                <use href={'#' + uid + '-photo'} />
                <path d={source.plate} fill={source.wash} opacity=".12" />
                <use href={'#' + uid + '-line'} fill="none" stroke={source.accent} strokeWidth="1.7" />
                {material === 'curtain' && guideHeights.map((y) => (
                  <path key={y} transform={`translate(${curtainSeamX(y)} ${y})`} d="M-78 0h60 M18 0h60"
                    fill="none" stroke="#f1eac5" strokeWidth="1.5" strokeDasharray="4 4" />
                ))}
                {material === 'garment' && <use href={'#' + uid + '-line'} transform="translate(13 3)"
                  fill="none" stroke="#fff1c6" strokeWidth="1.6" strokeDasharray="7 6" />}
              </g>
              <circle r="129" fill={local('glass')} />
              <path d="M-15 0H-6 M6 0H15 M0 -15V-6 M0 6V15" stroke="#fdf7e6" strokeWidth="1.4" />
              <rect x="-51" y="81" width="102" height="25" rx="2" fill="#101c24" opacity=".89" />
              <text x="0" y="99" textAnchor="middle" fill="#fcf1d8"
                fontSize="15" fontFamily="monospace">{source.caption} · 1.8×</text>
            </g>
            <circle r="130" stroke="#e2d3af" fill="none" strokeWidth="1.2" />
            <path d="M-138 0h10 M138 0h-10 M0 -138v10 M0 138v-10" stroke={source.accent} strokeWidth="3" />
          </g>
        </g>
      </svg>
    </div>
  );
}
