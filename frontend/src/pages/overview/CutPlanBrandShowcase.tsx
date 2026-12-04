import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  DEFAULT_OVERVIEW_DEFAULT_SCENE,
  DEFAULT_OVERVIEW_VISIBLE_SCENES,
  normalizeOverviewDefaultScene,
  type OverviewSceneId
} from '../../store/overviewSceneSettings';
import { CapabilityLab } from './CapabilityLab';
import { HeroSection, type RoomView } from './HeroSection';
import { OffcutStudy } from './OffcutStudy';
import { ScenarioBench } from './ScenarioBench';
import { SlittingShowcase } from './SlittingShowcase';
import { useBrandMotion } from './useBrandMotion';
import { WorkflowRibbon } from './WorkflowRibbon';
import { resolveVisibleWorkshopScenes } from './scenes/workshopCatalog';

export interface CutPlanBrandShowcaseProps {
  demoOnly: boolean;
  totalCaseCount: number;
  visibleScenes?: readonly OverviewSceneId[];
  defaultSceneId?: OverviewSceneId;
}

export function CutPlanBrandShowcase({
  demoOnly,
  totalCaseCount,
  visibleScenes = DEFAULT_OVERVIEW_VISIBLE_SCENES,
  defaultSceneId = DEFAULT_OVERVIEW_DEFAULT_SCENE
}: CutPlanBrandShowcaseProps) {
  const scenes = useMemo(() => resolveVisibleWorkshopScenes(visibleScenes), [visibleScenes]);
  const sceneIds = useMemo(() => scenes.map((s) => s.id), [scenes]);
  const resolvedDefaultId = useMemo(
    () => normalizeOverviewDefaultScene(defaultSceneId, sceneIds),
    [defaultSceneId, sceneIds]
  );

  const [activeSceneId, setActiveSceneId] = useState<OverviewSceneId>(resolvedDefaultId);
  const [transitionDir, setTransitionDir] = useState<-1 | 1>(1);
  const [transitionSeq, setTransitionSeq] = useState(0);
  const [view, setView] = useState<RoomView>('room');
  const [pattern, setPattern] = useState<'curtain' | 'garment' | 'dual'>('curtain');
  const motion = useBrandMotion();
  const inspector = useRef<HTMLElement>(null);
  const lastPin = useRef('');

  useEffect(() => {
    if (typeof window === 'undefined' || typeof Image === 'undefined') return;
    const isPortrait = window.matchMedia?.('(max-aspect-ratio: 19/20)').matches ?? false;
    for (const s of scenes) {
      const img = new Image();
      img.src = isPortrait ? s.tallPhoto : s.widePhoto;
      img.decode?.().catch(() => {});
    }
  }, [scenes]);

  useEffect(() => {
    if (!sceneIds.includes(activeSceneId)) {
      setActiveSceneId(resolvedDefaultId);
      setView('room');
    }
  }, [sceneIds, activeSceneId, resolvedDefaultId]);

  const activeScene = scenes.find((s) => s.id === activeSceneId) ?? scenes[0];
  const room = view === 'room';
  const panel = !room && view !== 'toolpath';
  const activeLandmark = activeScene.landmarks.find((item) => item.view === view);

  function selectScene(nextId: OverviewSceneId) {
    if (nextId === activeScene.id) return;
    const curIdx = scenes.findIndex((s) => s.id === activeScene.id);
    const nextIdx = scenes.findIndex((s) => s.id === nextId);
    setTransitionDir(nextIdx >= curIdx ? 1 : -1);
    setTransitionSeq((n) => n + 1);
    setActiveSceneId(nextId);
    setView('room');
  }

  function stepScene(delta: -1 | 1) {
    if (scenes.length <= 1) return;
    const idx = scenes.findIndex((s) => s.id === activeScene.id);
    const nextIdx = (idx + delta + scenes.length) % scenes.length;
    setTransitionDir(delta);
    setTransitionSeq((n) => n + 1);
    setActiveSceneId(scenes[nextIdx].id);
    setView('room');
  }

  function openView(next: RoomView, button: HTMLButtonElement) {
    lastPin.current = button.id;
    if (next === 'nesting' && activeScene.id === 'textile') setPattern('garment');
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

  function handleKeyDown(event: React.KeyboardEvent) {
    if (event.key === 'Escape' && !room) {
      closeView();
      return;
    }
    if (!room || scenes.length <= 1) return;
    const tag = (event.target as HTMLElement | null)?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    if (event.key === 'ArrowLeft') {
      event.preventDefault();
      stepScene(-1);
    } else if (event.key === 'ArrowRight') {
      event.preventDefault();
      stepScene(1);
    }
  }

  const stageStyle = {
    '--room-stage-bg': activeScene.stageBg,
    '--room-wide-bg': activeScene.ultrawideBg,
    ...(activeLandmark ? { '--detail-origin': activeLandmark.detailOrigin } : {})
  } as React.CSSProperties;

  return (
    <div
      className="react-page cp-brand-page"
      data-testid="overview-dashboard-page"
      data-motion={motion ? 'on' : 'off'}
      data-room-view={view}
      data-scene={activeScene.id}
      style={stageStyle}
      onKeyDown={handleKeyDown}
    >
      <div className="cp-room-stage">
        <HeroSection
          scene={activeScene}
          visibleScenes={scenes}
          view={view}
          motionEnabled={motion}
          transitionDir={transitionDir}
          transitionSeq={transitionSeq}
          onOpen={openView}
          onClose={closeView}
          onSelectScene={selectScene}
          onStepScene={stepScene}
        />
        <aside
          ref={inspector}
          className="cp-room-inspector"
          tabIndex={-1}
          hidden={!panel}
          aria-label={panel ? activeScene.panelLabels[view] : undefined}
        >
          <button
            type="button"
            className="cp-room-close"
            onClick={closeView}
            aria-label={activeScene.closePanelLabel}
          >
            ×
          </button>
          <div hidden={view !== 'nesting'}>
            <ScenarioBench
              sceneId={activeScene.id}
              mode={pattern}
              onMode={setPattern}
              motionEnabled={motion && view === 'nesting'}
            />
          </div>
          <div hidden={view !== 'slitting'}>
            <SlittingShowcase sceneId={activeScene.id} />
          </div>
          <div hidden={view !== 'quality'}>
            <CapabilityLab sceneId={activeScene.id} motionEnabled={motion && view === 'quality'} />
          </div>
          <div hidden={view !== 'offcut'}>
            <OffcutStudy sceneId={activeScene.id} />
          </div>
          <div hidden={view !== 'workflow'}>
            <WorkflowRibbon sceneId={activeScene.id} onReplay={() => setView('toolpath')} />
          </div>
        </aside>
        <footer id="cp-example-library" className="cp-room-foot" tabIndex={-1} hidden={!room}>
          {!demoOnly && <a href="#/workbench">返回工作台</a>}
          <a className="cp-room-library" href="#/showcase" data-testid="brand-hero-showcase-cta">
            示例沙盒 <small>{totalCaseCount}</small>
            <span aria-hidden="true">↗</span>
          </a>
        </footer>
      </div>
    </div>
  );
}
