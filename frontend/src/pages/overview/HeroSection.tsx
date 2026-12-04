import React, { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import { BrandCanvas } from './BrandCanvas';
import { CutPathReplay } from './CutPathReplay';
import { createPatternTrace } from './scenes/patternTrace';
import type { RoomView, WorkshopSceneConfig } from './scenes/workshopCatalog';

export type { RoomView };

const portraitQuery = '(max-aspect-ratio: 19/20)';
function watchPortrait(change: () => void) {
  const match = window.matchMedia(portraitQuery);
  match.addEventListener('change', change);
  return () => match.removeEventListener('change', change);
}

interface HeroSectionProps {
  scene: WorkshopSceneConfig;
  visibleScenes: readonly WorkshopSceneConfig[];
  view: RoomView;
  motionEnabled: boolean;
  transitionDir?: -1 | 1;
  transitionSeq?: number;
  onOpen: (next: RoomView, button: HTMLButtonElement) => void;
  onClose: () => void;
  onSelectScene: (id: OverviewSceneId) => void;
  onStepScene: (delta: -1 | 1) => void;
}

interface OutgoingGhost {
  id: string;
  src: string;
  width: number;
  height: number;
  dir: -1 | 1;
  seq: number;
}

export function HeroSection({
  scene,
  visibleScenes,
  view,
  motionEnabled,
  transitionDir = 1,
  transitionSeq = 0,
  onOpen,
  onClose,
  onSelectScene,
  onStepScene
}: HeroSectionProps) {
  const [contours, setContours] = useState(false);
  const [ghost, setGhost] = useState<OutgoingGhost | null>(null);
  const prevSceneRef = useRef<{ id: string; src: string; width: number; height: number } | null>(null);
  const swipeStart = useRef<{ x: number; y: number } | null>(null);
  const portrait = useSyncExternalStore(
    watchPortrait,
    () => window.matchMedia(portraitQuery).matches,
    () => false
  );
  const sheet = portrait ? scene.portraitSheet : scene.landscapeSheet;
  const currentSrc = portrait ? scene.tallPhoto : scene.widePhoto;

  useEffect(() => {
    const prev = prevSceneRef.current;
    prevSceneRef.current = { id: scene.id, src: currentSrc, width: sheet.width, height: sheet.height };
    if (!motionEnabled || !prev || prev.id === scene.id) {
      setGhost(null);
      return;
    }
    setGhost({ ...prev, dir: transitionDir, seq: transitionSeq });
    const timer = window.setTimeout(() => setGhost(null), 400);
    return () => window.clearTimeout(timer);
  }, [scene.id, currentSrc, sheet.width, sheet.height, motionEnabled, transitionDir, transitionSeq]);
  const draw = useMemo(
    () => createPatternTrace(sheet, scene.traceStyle),
    [sheet, scene.traceStyle]
  );
  const full = view === 'room';
  const multiScene = visibleScenes.length > 1;

  function handleTouchStart(event: React.TouchEvent) {
    if (!full || !multiScene || event.touches.length !== 1) return;
    const t = event.touches[0];
    swipeStart.current = { x: t.clientX, y: t.clientY };
  }

  function handleTouchEnd(event: React.TouchEvent) {
    if (!full || !multiScene || !swipeStart.current || event.changedTouches.length !== 1) {
      swipeStart.current = null;
      return;
    }
    const t = event.changedTouches[0];
    const dx = t.clientX - swipeStart.current.x;
    const dy = t.clientY - swipeStart.current.y;
    swipeStart.current = null;
    if (Math.abs(dx) > 56 && Math.abs(dx) > Math.abs(dy) * 1.4) {
      onStepScene(dx < 0 ? 1 : -1);
    }
  }

  return (
    <div
      className="cp-room-visual"
      onTouchStart={handleTouchStart}
      onTouchEnd={handleTouchEnd}
    >
      {ghost && motionEnabled && (
        <div
          key={`ghost-${ghost.id}-${ghost.seq}`}
          className="cp-room-ghost-plane"
          data-exit-dir={ghost.dir > 0 ? 'next' : 'prev'}
          aria-hidden="true"
        >
          <img src={ghost.src} width={ghost.width} height={ghost.height} alt="" />
        </div>
      )}
      <div
        key={`plane-${scene.id}-${transitionSeq}`}
        className="cp-room-photo-plane"
        data-enter-dir={motionEnabled && transitionSeq > 0 ? (transitionDir > 0 ? 'next' : 'prev') : undefined}
      >
        <img
          src={currentSrc}
          width={sheet.width}
          height={sheet.height}
          fetchPriority="high"
          alt={scene.alt}
        />
        {full && contours && (
          <BrandCanvas
            draw={draw}
            motionEnabled={motionEnabled}
            className="cp-room-trace"
            ariaLabel={scene.traceAriaLabel}
            testId="brand-hero-canvas"
          />
        )}
        {full &&
          scene.landmarks.map((point) => {
            const [x, y] = portrait ? point.tall : point.xy;
            return (
              <button
                key={`${scene.id}-${point.view}`}
                id={'cp-room-pin-' + point.view}
                type="button"
                className="cp-room-pin"
                style={{ left: x + '%', top: y + '%' }}
                onClick={(event) => onOpen(point.view, event.currentTarget)}
              >
                <i aria-hidden="true">+</i>
                <span>{point.label}</span>
              </button>
            );
          })}
      </div>

      <div className="cp-room-intro" hidden={!full}>
        <h1>
          <span lang="en">CutPlan</span> <small>智能排样与下料优化平台</small>
        </h1>
        <p>{scene.subtitle}</p>
        {multiScene && (
          <div
            className="cp-room-switcher"
            role="group"
            aria-label="切换展示场景"
            data-testid="overview-scene-switcher"
          >
            <button
              type="button"
              className="cp-room-switcher-step"
              aria-label="切换到上一个机台场景"
              onClick={() => onStepScene(-1)}
            >
              ‹
            </button>
            {visibleScenes.map((item) => (
              <button
                key={item.id}
                type="button"
                className="cp-room-switcher-tab"
                data-testid={`overview-scene-tab-${item.id}`}
                aria-pressed={item.id === scene.id}
                onClick={() => onSelectScene(item.id)}
              >
                {item.shortLabel}
              </button>
            ))}
            <button
              type="button"
              className="cp-room-switcher-step"
              aria-label="切换到下一个机台场景"
              onClick={() => onStepScene(1)}
            >
              ›
            </button>
          </div>
        )}
      </div>

      {full && multiScene && (
        <>
          <button
            type="button"
            className="cp-room-arrow cp-room-arrow--prev"
            aria-label="上一个场景"
            data-testid="overview-scene-prev"
            onClick={() => onStepScene(-1)}
          >
            ‹
          </button>
          <button
            type="button"
            className="cp-room-arrow cp-room-arrow--next"
            aria-label="下一个场景"
            data-testid="overview-scene-next"
            onClick={() => onStepScene(1)}
          >
            ›
          </button>
        </>
      )}

      {full && (
        <button
          className="cp-room-layer"
          type="button"
          aria-pressed={contours}
          onClick={() => setContours(!contours)}
        >
          {scene.contourLabel} <i aria-hidden="true" />
        </button>
      )}

      {view === 'toolpath' && (
        <CutPathReplay
          sheet={sheet}
          motion={motionEnabled}
          onClose={onClose}
          names={scene.replayCopy.names}
          title={scene.replayCopy.title}
          finishedText={scene.replayCopy.finishedText}
          stepUnit={scene.replayCopy.stepUnit}
          closeLabel={scene.replayCopy.closeLabel}
          strokeColor={scene.replayStyle.strokeColor}
          guideStroke={scene.replayStyle.guideStroke}
          guideFill={scene.replayStyle.guideFill}
        />
      )}
    </div>
  );
}
