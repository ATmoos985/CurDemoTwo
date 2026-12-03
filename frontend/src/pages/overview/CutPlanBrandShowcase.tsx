import React, { useEffect, useRef, useState } from 'react';
import { CapabilityLab } from './CapabilityLab';
import { HeroSection, type RoomView } from './HeroSection';
import { OffcutStudy } from './OffcutStudy';
import { ScenarioBench } from './ScenarioBench';
import { SlittingShowcase } from './SlittingShowcase';
import { useBrandMotion } from './useBrandMotion';
import { WorkflowRibbon } from './WorkflowRibbon';

export interface CutPlanBrandShowcaseProps {
  demoOnly: boolean;
  totalCaseCount: number;
}

const panelLabels = { nesting: '二维排料', slitting: '一维搭切', quality: '工艺检查', workflow: '随工单', offcut: '余料试排' };

export function CutPlanBrandShowcase({ demoOnly, totalCaseCount }: CutPlanBrandShowcaseProps) {
  const [view, setView] = useState<RoomView>('room');
  const [pattern, setPattern] = useState<'curtain' | 'garment' | 'dual'>('curtain');
  const motion = useBrandMotion();
  const inspector = useRef<HTMLElement>(null);
  const lastPin = useRef('');
  const room = view === 'room';
  const panel = !room && view !== 'toolpath';

  function openView(next: RoomView, button: HTMLButtonElement) {
    lastPin.current = button.id;
    if (next === 'nesting') setPattern('garment');
    setView(next);
  }

  function closeView() {
    setView('room');
    requestAnimationFrame(() => document.getElementById(lastPin.current)?.focus({ preventScroll: true }));
  }

  useEffect(() => {
    if (view === 'room') return;
    const target = view === 'toolpath' ? document.getElementById('cp-cut-controls') : inspector.current;
    target?.focus({ preventScroll: true });
    target?.scrollTo({ top: 0 });
  }, [view]);

  return (
    <div className="react-page cp-brand-page" data-testid="overview-dashboard-page"
      data-motion={motion ? 'on' : 'off'} data-room-view={view}
      onKeyDown={event => { if (event.key === 'Escape' && !room) closeView(); }}>
      <div className="cp-room-stage">
        <HeroSection view={view} motionEnabled={motion} onOpen={openView} onClose={closeView} />
        <aside ref={inspector} className="cp-room-inspector" tabIndex={-1} hidden={!panel}
          aria-label={panel ? panelLabels[view] : undefined}>
          <button type="button" className="cp-room-close" onClick={closeView} aria-label="关闭详情并返回裁床全景">×</button>
          <div hidden={view !== 'nesting'}><ScenarioBench mode={pattern} onMode={setPattern} motionEnabled={motion && view === 'nesting'} /></div>
          <div hidden={view !== 'slitting'}><SlittingShowcase /></div>
          <div hidden={view !== 'quality'}><CapabilityLab motionEnabled={motion && view === 'quality'} /></div>
          <div hidden={view !== 'offcut'}><OffcutStudy /></div>
          <div hidden={view !== 'workflow'}><WorkflowRibbon onReplay={() => setView('toolpath')} /></div>
        </aside>
        <footer id="cp-example-library" className="cp-room-foot" tabIndex={-1} hidden={!room}>
          {!demoOnly && <a href="#/workbench">返回工作台</a>}
          <a className="cp-room-library" href="#/showcase" data-testid="brand-hero-showcase-cta">示例沙盒 <small>{totalCaseCount}</small><span aria-hidden="true">↗</span></a>
        </footer>
      </div>
    </div>
  );
}
