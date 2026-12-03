import React, { useMemo, useState, useSyncExternalStore } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { CutPathReplay } from './CutPathReplay';
import { createPatternTrace, landscapeSheet, portraitSheet } from './scenes/patternTrace';

const widePhoto = new URL('./assets/cutting-room.webp', import.meta.url).href;
const tallPhoto = new URL('./assets/cutting-room-portrait.webp', import.meta.url).href;
const portraitQuery = '(max-aspect-ratio: 19/20)';
function watchPortrait(change: () => void) {
  const match = window.matchMedia(portraitQuery);
  match.addEventListener('change', change);
  return () => match.removeEventListener('change', change);
}

export type RoomView = 'room' | 'nesting' | 'slitting' | 'quality' | 'workflow' | 'toolpath' | 'offcut';

const landmarks = [
  { view: 'slitting', label: '母卷分切', xy: [80,12], tall: [66,27] },
  { view: 'toolpath', label: '刀路回放', xy: [69,24], tall: [49,39] },
  { view: 'nesting', label: '纸样排料', xy: [44,43], tall: [31,53] },
  { view: 'quality', label: '疵点检查', xy: [76.3,40.9], tall: [79.4,51.9] },
  { view: 'offcut', label: '余料试排', xy: [49,58], tall: [34,67.7] },
  { view: 'workflow', label: '随工单', xy: [57,71], tall: [73.2,73.2] }
] as const;

interface HeroSectionProps {
  view: RoomView;
  motionEnabled: boolean;
  onOpen: (next: RoomView, button: HTMLButtonElement) => void;
  onClose: () => void;
}

export function HeroSection({ view, motionEnabled, onOpen, onClose }: HeroSectionProps) {
  const [contours, setContours] = useState(false);
  const portrait = useSyncExternalStore(watchPortrait, () => window.matchMedia(portraitQuery).matches, () => false);
  const sheet = portrait ? portraitSheet : landscapeSheet;
  const draw = useMemo(() => createPatternTrace(sheet), [sheet]);
  const full = view === 'room';

  return <div className="cp-room-visual">
    <div className="cp-room-photo-plane">
      <img src={portrait ? tallPhoto : widePhoto} width={sheet.width} height={sheet.height} fetchPriority="high"
        alt="蓝色母卷沿裁床展开，纸样铺在布面，橙色标记指向织疵。" />
      {full && contours && <BrandCanvas draw={draw} motionEnabled={motionEnabled}
        className="cp-room-trace" ariaLabel="纸样裁边与经向轮廓叠印" testId="brand-hero-canvas" />}
      {full && landmarks.map(point => {
        const [x, y] = portrait ? point.tall : point.xy;
        return <button key={point.view} id={'cp-room-pin-' + point.view} type="button" className="cp-room-pin"
          style={{ left: x + '%', top: y + '%' }} onClick={event => onOpen(point.view, event.currentTarget)}>
          <i aria-hidden="true">+</i><span>{point.label}</span>
        </button>;
      })}
    </div>
    <div className="cp-room-intro" hidden={!full}>
      <h1><span lang="en">CutPlan</span>{' '}<small>智能排样与下料优化平台</small></h1>
      <p>点选裁床，查看排料、分切与裁片刀路。</p>
    </div>
    {full && <button className="cp-room-layer" type="button" aria-pressed={contours} onClick={() => setContours(!contours)}>
      纸样轮廓 <i aria-hidden="true" /></button>}
    {view === 'toolpath' && <CutPathReplay sheet={sheet} motion={motionEnabled} onClose={onClose} />}
  </div>;
}
