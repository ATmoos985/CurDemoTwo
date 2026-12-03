import React, { useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { drawPatternTrace } from './scenes/patternTrace';

const roomImage = new URL('./assets/cutting-room.webp', import.meta.url).href;
export type RoomView = 'room' | 'nesting' | 'slitting' | 'quality' | 'workflow';

const landmarks = [
  { view: 'nesting', label: '纸样排料', x: 43, y: 43 },
  { view: 'slitting', label: '母卷分切', x: 79, y: 12 },
  { view: 'quality', label: '疵点检查', x: 76.3, y: 40.9 }
] as const;

interface HeroSectionProps {
  view: RoomView;
  motionEnabled: boolean;
  onOpen: (next: RoomView, button: HTMLButtonElement) => void;
}

export function HeroSection({ view, motionEnabled, onOpen }: HeroSectionProps) {
  const [contours, setContours] = useState(false);
  const full = view === 'room';
  return (
    <div className="cp-room-visual">
      <div className="cp-room-photo-plane">
        <img src={roomImage} width="1672" height="941" fetchPriority="high"
          alt="蓝色母卷沿裁床展开，衣片纸样铺在布面，右侧橙点标出待检查的疵点。" />
        {full && contours && <BrandCanvas draw={drawPatternTrace} motionEnabled={motionEnabled}
          className="cp-room-trace" ariaLabel="纸样裁边与经向轮廓叠印" testId="brand-hero-canvas" />}
        {full && landmarks.map(point => (
          <button key={point.view} id={`cp-room-pin-${point.view}`} type="button" className="cp-room-pin" style={{ left: point.x + '%', top: point.y + '%' }}
            onClick={event => onOpen(point.view, event.currentTarget)}>
            <i aria-hidden="true">+</i><span>{point.label}</span>
          </button>
        ))}
      </div>
      <div className="cp-room-intro">
        <h1><span lang="en">CutPlan</span>{' '}<small>智能排样与下料优化平台</small></h1>
        {full && <p>点选裁床上的物件，试用对应工艺。</p>}
      </div>
      {full && <button className="cp-room-layer" type="button" aria-pressed={contours} onClick={() => setContours(!contours)}>
        <svg aria-hidden="true" viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="1.6"><path d="m3 8 9-5 9 5-9 5-9-5Zm0 4 9 5 9-5M3 16l9 5 9-5"/></svg>
        纸样轮廓 <i aria-hidden="true" />
      </button>}
    </div>
  );
}
