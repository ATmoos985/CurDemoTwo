import React, { useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import { BrandCanvas } from './BrandCanvas';
import { CutPathReplay } from './CutPathReplay';
import { createPatternTrace } from './scenes/patternTrace';
import type { RoomView, WorkshopSceneConfig } from './scenes/workshopCatalog';
import { useShowroomCamera } from './useShowroomCamera';

export type { RoomView };

const portraitQuery = '(max-aspect-ratio: 19/20)';
function watchPortrait(change: () => void) {
  const match = window.matchMedia(portraitQuery);
  match.addEventListener('change', change);
  return () => match.removeEventListener('change', change);
}

interface HeroSectionProps {
  scene: WorkshopSceneConfig;
  activeIndex: number;
  visibleScenes: readonly WorkshopSceneConfig[];
  view: RoomView;
  motionEnabled: boolean;
  onOpen: (next: RoomView, button: HTMLButtonElement) => void;
  onClose: () => void;
  onSelectScene: (id: OverviewSceneId) => void;
  onSelectIndex: (index: number) => void;
  onStepScene: (delta: -1 | 1) => void;
}

export function HeroSection({
  scene,
  activeIndex,
  visibleScenes,
  view,
  motionEnabled,
  onOpen,
  onClose,
  onSelectScene,
  onSelectIndex,
  onStepScene
}: HeroSectionProps) {
  const [contours, setContours] = useState(false);
  const tabRefs = useRef<Record<string, HTMLButtonElement | null>>({});
  const trackRef = useRef<HTMLDivElement>(null);
  const [thumbStyle, setThumbStyle] = useState<{ x: number; w: number; ready: boolean }>({
    x: 0,
    w: 0,
    ready: false
  });

  const portrait = useSyncExternalStore(
    watchPortrait,
    () => window.matchMedia(portraitQuery).matches,
    () => false
  );
  const sheet = portrait ? scene.portraitSheet : scene.landscapeSheet;
  const draw = useMemo(
    () => createPatternTrace(sheet, scene.traceStyle),
    [sheet, scene.traceStyle]
  );
  const full = view === 'room';
  const multiScene = visibleScenes.length > 1;

  const {
    cameraPos,
    isDragging,
    isMoving,
    onPointerDown,
    onPointerMove,
    onPointerUp,
    onPointerCancel,
    onWheel
  } = useShowroomCamera({
    activeIndex,
    count: visibleScenes.length,
    enabled: full && multiScene,
    motionEnabled,
    onSelectIndex
  });

  useLayoutEffect(() => {
    const measure = () => {
      const btn = tabRefs.current[scene.id];
      if (!btn) return;
      setThumbStyle({ x: btn.offsetLeft, w: btn.offsetWidth, ready: true });
    };
    measure();
    if (typeof ResizeObserver === 'undefined' || !trackRef.current) return;
    const ro = new ResizeObserver(measure);
    ro.observe(trackRef.current);
    return () => ro.disconnect();
  }, [scene.id, visibleScenes.length, portrait]);

  const bayCountLabel = String(visibleScenes.length).padStart(2, '0');
  const currentBayNumber = String(activeIndex + 1).padStart(2, '0');

  return (
    <div
      className="cp-room-visual"
      data-dragging={isDragging ? 'true' : 'false'}
      data-gliding={isMoving ? 'true' : 'false'}
      data-multi-scene={multiScene ? 'true' : 'false'}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={onPointerUp}
      onPointerCancel={onPointerCancel}
      onWheel={onWheel}
    >
      {/* Subtle architectural overhead studio key-light & quiet corner crop marks */}
      <div className="cp-room-atmosphere" aria-hidden="true" />
      <div className="cp-room-frame-marks" aria-hidden="true">
        <span /><span /><span /><span />
      </div>

      {/* Continuous GPU showroom rail: all visible bays stay mounted & decoded */}
      {visibleScenes.map((bay, idx) => {
        const isActive = idx === activeIndex;
        const baySheet = portrait ? bay.portraitSheet : bay.landscapeSheet;
        const baySrc = portrait ? bay.tallPhoto : bay.widePhoto;
        const delta = idx - cameraPos;
        const absDelta = Math.abs(delta);
        const opacity = motionEnabled ? Math.max(0, 1 - absDelta * 1.18) : isActive ? 1 : 0;
        const scale = motionEnabled ? 1 - Math.min(1, absDelta) * 0.075 : 1;
        const shiftPct = motionEnabled ? delta * 56 : 0;
        const pinOpacity = motionEnabled ? Math.max(0, Math.min(1, 1 - absDelta * 3.8)) : 1;

        if (!isActive && (!motionEnabled || opacity <= 0.01)) {
          return (
            <div
              key={bay.id}
              className="cp-room-bay-plane is-parked"
              aria-hidden="true"
            >
              <img src={baySrc} width={baySheet.width} height={baySheet.height} alt="" />
            </div>
          );
        }

        return (
          <div
            key={bay.id}
            className={isActive ? 'cp-room-photo-plane' : 'cp-room-bay-plane'}
            aria-hidden={isActive ? undefined : true}
            style={{
              '--bay-shift': `${shiftPct.toFixed(3)}%`,
              '--bay-scale': scale.toFixed(4),
              opacity
            } as React.CSSProperties}
          >
            <img
              src={baySrc}
              width={baySheet.width}
              height={baySheet.height}
              fetchPriority={isActive ? 'high' : 'low'}
              draggable={false}
              alt={isActive ? bay.alt : ''}
            />
            {isActive && full && contours && (
              <BrandCanvas
                draw={draw}
                motionEnabled={motionEnabled}
                className="cp-room-trace"
                ariaLabel={bay.traceAriaLabel}
                testId="brand-hero-canvas"
              />
            )}
            {isActive &&
              full &&
              bay.landmarks.map((point) => {
                const [x, y] = portrait ? point.tall : point.xy;
                return (
                  <button
                    key={`${bay.id}-${point.view}`}
                    id={'cp-room-pin-' + point.view}
                    type="button"
                    className="cp-room-pin"
                    style={{
                      left: x + '%',
                      top: y + '%',
                      opacity: pinOpacity,
                      pointerEvents: pinOpacity > 0.65 ? 'auto' : 'none'
                    }}
                    onClick={(event) => onOpen(point.view, event.currentTarget)}
                  >
                    <i aria-hidden="true">+</i>
                    <span>{point.label}</span>
                  </button>
                );
              })}
          </div>
        );
      })}

      {/* Editorial Swiss-Industrial Lockup */}
      <div className="cp-room-intro" hidden={!full}>
        <div className="cp-room-eyebrow" aria-hidden="true">
          <span className="cp-room-eyebrow-dot" />
          <span className="cp-room-eyebrow-code">
            {currentBayNumber} / {bayCountLabel}
          </span>
          <span className="cp-room-eyebrow-sep">·</span>
          <span key={scene.id} className="cp-room-eyebrow-tag">
            {scene.enTag}
          </span>
        </div>
        <h1>
          <span lang="en">CutPlan</span> <small>智能排样与下料优化平台</small>
        </h1>
        <p key={`sub-${scene.id}`} className="cp-room-subtitle">
          {scene.subtitle}
        </p>
        <div key={`spec-${scene.id}`} className="cp-room-spec" aria-hidden="true">
          <span>{scene.specLine}</span>
        </div>
      </div>

      {/* Unified Showroom Bay Switcher Dock (bottom-center on wide desktop, under intro on mobile) */}
      {full && multiScene && (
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
          <div className="cp-room-switcher-track" ref={trackRef}>
            {thumbStyle.ready && (
              <span
                className="cp-room-switcher-thumb"
                aria-hidden="true"
                style={{
                  width: `${thumbStyle.w}px`,
                  transform: `translate3d(${thumbStyle.x}px, 0, 0)`
                }}
              />
            )}
            {visibleScenes.map((item, idx) => (
              <button
                key={item.id}
                ref={(el) => {
                  tabRefs.current[item.id] = el;
                }}
                type="button"
                className="cp-room-switcher-tab"
                data-testid={`overview-scene-tab-${item.id}`}
                aria-pressed={item.id === scene.id}
                onClick={() => onSelectScene(item.id)}
              >
                <em aria-hidden="true">{String(idx + 1).padStart(2, '0')}</em>
                <span>{item.shortLabel}</span>
              </button>
            ))}
          </div>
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

      {/* Wide-desktop edge arrows */}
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
