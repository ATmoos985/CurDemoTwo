import React, { type RefObject, useEffect, useId, useRef } from 'react';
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

function clamp(value: number, lo: number, hi: number) {
  return Math.max(lo, Math.min(hi, value));
}

// Project onto the photographed edge, including its curved shoulder and seam.
function closestPosition(points: DOMPoint[], x: number, y: number) {
  let distance = Infinity;
  let best = 0;
  for (let index = 1; index < points.length; index++) {
    const a = points[index - 1], b = points[index];
    const dx = b.x - a.x, dy = b.y - a.y;
    const t = clamp(((x - a.x) * dx + (y - a.y) * dy) / (dx * dx + dy * dy || 1), 0, 1);
    const squared = (a.x + t * dx - x) ** 2 + (a.y + t * dy - y) ** 2;
    if (squared < distance) {
      distance = squared;
      best = (index - 1 + t) / (points.length - 1);
    }
  }
  return best;
}

interface HeroStageProps {
  material: Material;
  motionEnabled: boolean;
  inspectionRange: RefObject<HTMLInputElement | null>;
}

export function BrandHeroStage({ material, motionEnabled, inspectionRange }: HeroStageProps) {
  const stageRef = useRef<HTMLDivElement>(null);
  const seamRef = useRef<SVGPathElement>(null);
  const lensRef = useRef<SVGGElement>(null);
  const detailRef = useRef<SVGGElement>(null);
  const planRef = useRef<SVGGElement>(null);
  const bandRef = useRef<SVGLinearGradientElement>(null);
  const syncRef = useRef<(() => void) | null>(null);
  const autoRef = useRef(motionEnabled);
  const uid = 'cp-optic-' + useId().replace(/[^a-zA-Z0-9_-]/g, '');
  const source = samples[material];
  const local = (id: string) => `url(#${uid}-${id})`;

  useEffect(() => {
    autoRef.current = motionEnabled;
    syncRef.current?.();
  }, [motionEnabled]);

  useEffect(() => {
    const stage = stageRef.current;
    const seam = seamRef.current;
    const lens = lensRef.current;
    const detail = detailRef.current;
    const plan = planRef.current;
    const band = bandRef.current;
    const range = inspectionRange.current;
    const hero = stage?.closest<HTMLElement>('.cp-brand-hero');
    const scrollPane = hero?.closest<HTMLElement>('.cp-brand-page');
    const svg = seam?.ownerSVGElement;
    if (!hero || !scrollPane || !stage || !svg || !seam || !lens || !detail || !plan || !band || !range) return;
    const length = seam.getTotalLength();
    const samplesAlongPath = Array.from({ length: 73 }, (_, i) => seam.getPointAtLength(length * i / 72));
    let position = .24;
    let direction = 1;
    let previous = 0;
    let frame = 0;
    let visible = !('IntersectionObserver' in window);
    let pointing = false;
    let previousScroll = scrollPane.scrollTop;
    let bounds = { left: 0, right: source.width as number, top: 0, bottom: source.height as number };

    const paint = () => {
      const point = seam.getPointAtLength(position * length);
      // Keep the lens readable at a cropped edge. It always magnifies the sampled cloth point.
      const x = clamp(point.x, bounds.left + 138, bounds.right - 138);
      const y = clamp(point.y, bounds.top + 138, bounds.bottom - 138);
      lens.setAttribute('transform', `translate(${x} ${y})`);
      lens.setAttribute('opacity', '1');
      detail.setAttribute('transform', `scale(1.8) translate(${-point.x} ${-point.y})`);
      seam.setAttribute('stroke-dashoffset', String(1 - position));
      plan.setAttribute('opacity', '.8');
      band.setAttribute('gradientTransform', `translate(${point.x - 450} 0) rotate(-18)`);
      range.value = String(Math.round(position * 100));
      stage.dataset.position = position.toFixed(4);
    };

    const measure = () => {
      const box = stage.getBoundingClientRect();
      const plate = svg.getBoundingClientRect();
      if (!plate.width) return;
      const ratio = source.width / plate.width;
      bounds = { left: (box.left - plate.left) * ratio, right: (box.right - plate.left) * ratio,
        top: (box.top - plate.top) * ratio, bottom: (box.bottom - plate.top) * ratio };
      paint();
    };

    const tick = (now: number) => {
      const delta = previous ? now - previous : 0;
      if (!previous) previous = now;
      if (delta >= 1000 / 30) {
        position = clamp(position + direction * Math.min(delta, 100) / 7200, 0, 1);
        if (position === 1 || position === 0) direction = -direction;
        previous = now;
        paint();
      }
      frame = requestAnimationFrame(tick);
    };

    const sync = () => {
      cancelAnimationFrame(frame);
      previous = 0;
      const running = visible && !document.hidden && autoRef.current && !pointing && document.activeElement !== range;
      stage.dataset.running = String(running);
      if (running) frame = requestAnimationFrame(tick);
    };
    const pointAtCloth = (event: PointerEvent) => {
      if (event.target instanceof Element && event.target.closest('button,a,label,input')) {
        releasePointer();
        return;
      }
      const matrix = seam.getScreenCTM();
      if (!matrix) return;
      const point = new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse());
      if (!pointing) {
        pointing = true;
        sync();
      }
      position = closestPosition(samplesAlongPath, point.x, point.y);
      paint();
    };
    function releasePointer() {
      if (!pointing) return;
      pointing = false;
      sync();
    }
    const releaseTouch = (event: PointerEvent) => {
      if (event.pointerType === 'touch') releasePointer();
    };
    const scrub = () => {
      position = range.valueAsNumber / 100;
      paint();
    };
    const scroll = () => {
      const top = scrollPane.scrollTop;
      const delta = top - previousScroll;
      previousScroll = top;
      if (!visible || !delta || document.activeElement === range) return;
      position = clamp(position + delta / Math.max(1, stage.clientHeight), 0, 1);
      paint();
    };
    const observer = 'IntersectionObserver' in window ? new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      sync();
    }) : null;
    observer?.observe(stage);
    const resize = new ResizeObserver(measure);
    resize.observe(stage);
    hero.addEventListener('pointermove', pointAtCloth, { passive: true });
    hero.addEventListener('pointerdown', pointAtCloth, { passive: true });
    hero.addEventListener('pointerleave', releasePointer);
    hero.addEventListener('pointerup', releaseTouch);
    hero.addEventListener('pointercancel', releasePointer);
    scrollPane.addEventListener('scroll', scroll, { passive: true });
    range.addEventListener('input', scrub);
    range.addEventListener('focus', sync);
    range.addEventListener('blur', sync);
    document.addEventListener('visibilitychange', sync);
    syncRef.current = sync;
    measure();
    sync();
    return () => {
      syncRef.current = null;
      observer?.disconnect();
      resize.disconnect();
      hero.removeEventListener('pointermove', pointAtCloth);
      hero.removeEventListener('pointerdown', pointAtCloth);
      hero.removeEventListener('pointerleave', releasePointer);
      hero.removeEventListener('pointerup', releaseTouch);
      hero.removeEventListener('pointercancel', releasePointer);
      scrollPane.removeEventListener('scroll', scroll);
      range.removeEventListener('input', scrub);
      range.removeEventListener('focus', sync);
      range.removeEventListener('blur', sync);
      document.removeEventListener('visibilitychange', sync);
      cancelAnimationFrame(frame);
    };
  }, [source, inspectionRange]);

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
        <g>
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
          <g ref={lensRef} data-seam-lens="" opacity="0">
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
