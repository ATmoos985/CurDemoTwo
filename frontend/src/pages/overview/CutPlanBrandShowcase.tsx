import React, { useEffect, useRef, useState } from 'react';
import { CapabilityLab } from './CapabilityLab';
import { HeroSection, type RoomView } from './HeroSection';
import { ScenarioBench } from './ScenarioBench';
import { SlittingShowcase } from './SlittingShowcase';
import { useBrandMotion } from './useBrandMotion';
import { WorkflowRibbon } from './WorkflowRibbon';

export interface CutPlanBrandShowcaseProps {
  demoOnly: boolean;
  totalCaseCount: number;
}

const destinations: { id: RoomView; label: string }[] = [
  { id: 'room', label: '裁床全景' },
  { id: 'nesting', label: '二维排料' },
  { id: 'slitting', label: '一维搭切' },
  { id: 'quality', label: '工艺检查' },
  { id: 'workflow', label: '生产流程' }
];

export function CutPlanBrandShowcase({ demoOnly, totalCaseCount }: CutPlanBrandShowcaseProps) {
  const [view, setView] = useState<RoomView>('room');
  const motion = useBrandMotion();
  const inspector = useRef<HTMLElement>(null);
  const opener = useRef<HTMLButtonElement | null>(null);
  const overview = useRef<HTMLButtonElement>(null);
  const [pattern, setPattern] = useState<'curtain' | 'garment' | 'dual'>('curtain');

  const openView = (next: RoomView, button: HTMLButtonElement) => {
    if (next !== 'room') opener.current = button;
    setView(next);
    if (next === view && next !== 'room') inspector.current?.focus();
  };

  const returnToRoom = () => {
    setView('room');
    requestAnimationFrame(() => {
      const source = opener.current;
      const target = source?.isConnected ? source : document.getElementById(source?.id ?? '');
      (target ?? overview.current)?.focus();
    });
  };

  useEffect(() => {
    if (view === 'room') return;
    const panel = inspector.current;
    panel?.focus({ preventScroll: true });
    panel?.scrollTo({ top: 0 });
    if (panel && panel.getBoundingClientRect().top > window.innerHeight * 0.65) {
      panel.scrollIntoView({ block: 'start' });
    }
  }, [view]);

  return (
    <div className="react-page cp-brand-page" data-testid="overview-dashboard-page"
      data-motion={motion ? 'on' : 'off'} data-room-view={view}
      onKeyDown={event => {
        if (event.key === 'Escape' && view !== 'room') returnToRoom();
      }}>
      <nav className="cp-room-nav" aria-label="裁床体验导航">
        <div className="cp-room-modes">
          {destinations.map(item => (
            <button key={item.id} type="button" ref={item.id === 'room' ? overview : undefined}
              aria-pressed={item.id === view} onClick={event => openView(item.id, event.currentTarget)}>
              {item.label}
            </button>
          ))}
        </div>
        <a className="cp-room-library" href="#/showcase" data-testid="brand-hero-showcase-cta">
          示例沙盒 <span aria-hidden="true">↗</span>
        </a>
      </nav>

      <div className="cp-room-stage">
        <HeroSection view={view} motionEnabled={motion} onOpen={(next, button) => {
          if (next === 'nesting') setPattern('garment');
          openView(next, button);
        }} />
        <aside className="cp-room-inspector" ref={inspector} tabIndex={-1}
          aria-label={view === 'room' ? '一维搭切' : destinations.find(item => item.id === view)?.label}>
          {view !== 'room' && <button type="button" className="cp-room-close" onClick={returnToRoom} aria-label="关闭详情并返回裁床全景">×</button>}
          <div hidden={view !== 'nesting'}>
            <ScenarioBench mode={pattern} onMode={setPattern} motionEnabled={motion && view === 'nesting'} />
          </div>
          <div hidden={view !== 'slitting' && view !== 'room'}><SlittingShowcase /></div>
          <div hidden={view !== 'quality'}><CapabilityLab motionEnabled={motion && view === 'quality'} /></div>
          <div hidden={view !== 'workflow'}><WorkflowRibbon /></div>
        </aside>
      </div>
      <footer id="cp-example-library" className="cp-room-foot" tabIndex={-1}>
        <span>排料示意预览</span>
        <div><a href="#/showcase">{totalCaseCount} 套可运行算例 ↗</a>
          {!demoOnly && <a href="#/workbench">进入工作台 ↗</a>}
        </div>
      </footer>
    </div>
  );
}
