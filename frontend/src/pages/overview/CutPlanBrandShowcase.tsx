import React, { useEffect, useRef, useState } from 'react';
import { ProcessCanvas } from './BrandMotionStages';
import { processStudies } from './cutplanBrandData';
import { BrandChapterNav, visitBrandChapter } from './BrandChapterNav';
import { BrandHeroStage } from './BrandHeroStage';
import { MaterialStory } from './MaterialStory';
import { ProductionEditions } from './ProductionEditions';

const reduceMotionQuery = '(prefers-reduced-motion: reduce)';

function allowsAutomaticPlayback() {
  if (typeof window === 'undefined') return false;
  const themeMotion = document.documentElement.dataset.motion;
  return themeMotion !== 'off' && themeMotion !== '0' &&
    window.matchMedia?.(reduceMotionQuery).matches === false;
}

function useAutomaticMotion() {
  const [autoPlayback, setAutoPlayback] = useState(allowsAutomaticPlayback);
  useEffect(() => {
    const preference = window.matchMedia?.(reduceMotionQuery);
    const sync = () => setAutoPlayback(allowsAutomaticPlayback());
    const theme = new MutationObserver(sync);
    theme.observe(document.documentElement, { attributes: true, attributeFilter: ['data-motion'] });
    preference?.addEventListener('change', sync);
    sync();
    return () => {
      theme.disconnect();
      preference?.removeEventListener('change', sync);
    };
  }, []);

  return autoPlayback;
}

const materials = [
  { id: 'garment', title: '服装唛架', description: '从一件衬衫的前片、袖片，到一对窗帘的花位，让每块布各得其所。' },
  { id: 'curtain', title: '窗帘家纺', description: '摊开一卷提花布，找准左右帘的花位。裁下主帘，余下一段还能配绑带。' }
] as const;

function Arrow({ down = false }: { down?: boolean }) {
  return (
    <svg aria-hidden="true" width="17" height="17" viewBox="0 0 20 20" fill="none"
      className={down ? 'cp-brand-arrow-down' : undefined}>
      <path d="M3 10h13m-5.5-5.5L16 10l-5.5 5.5" stroke="currentColor" strokeWidth="1.6" />
    </svg>
  );
}

function ProcessAtlas({ motionEnabled }: { motionEnabled: boolean }) {
  const [selectedIndex, setSelectedIndex] = useState(0);
  const [paused, setPaused] = useState(false);
  const study = processStudies[selectedIndex];
  return (
    <section className="cp-brand-process" id="cp-process-atlas" tabIndex={-1} aria-labelledby="cp-process-heading">
      <div className="cp-brand-section-head">
        <div>
          <span className="cp-brand-kicker" lang="en">PATTERN ROOM</span>
          <h2 id="cp-process-heading">裁剪室里的六种排法</h2>
        </div>
        <span className="cp-brand-folio" aria-hidden="true">
          <b>{String(selectedIndex + 1).padStart(2, '0')}</b><i />{String(processStudies.length).padStart(2, '0')}
        </span>
      </div>

      <div className="cp-process-layout">
        <figure className="cp-process-figure" id="cp-study-view">
          <div className="cp-process-plate">
            <ProcessCanvas mode={study.mode} paused={!motionEnabled || paused} />
          </div>
          <figcaption>
            <span className="cp-process-caption"><b>{study.title}</b><span lang="en">{study.english}</span></span>
            {!motionEnabled ? <span className="cp-process-static">静态演示</span> : (
              <button type="button" className="cp-process-play"
                onClick={() => setPaused(!paused)} aria-label={paused ? '播放工艺演示' : '暂停工艺演示'}>
                <i aria-hidden="true" className={paused ? 'cp-brand-play-icon' : 'cp-brand-pause-icon'} />
                {paused ? '播放' : '暂停'}
              </button>
            )}
          </figcaption>
        </figure>
        <div className="cp-process-index" role="group" aria-label="选择排样工艺">
          {processStudies.map((item, index) => (
            <button type="button" key={item.mode} className="cp-process-choice"
              aria-pressed={index === selectedIndex} aria-controls="cp-study-view"
              onClick={() => setSelectedIndex(index)}>
              <span className="cp-choice-number" aria-hidden="true">{String(index + 1).padStart(2, '0')}</span>
              <span className="cp-choice-copy">
                <strong>{item.title}</strong>
                {index === selectedIndex && <span className="cp-choice-detail">{item.description}</span>}
              </span>
              <span className="cp-choice-indicator" aria-hidden="true">{index === selectedIndex ? '−' : '+'}</span>
            </button>
          ))}
        </div>
      </div>
    </section>
  );
}

export function CutPlanBrandShowcase({ demoOnly, totalCaseCount }: { demoOnly: boolean; totalCaseCount: number }) {
  const [material, setMaterial] = useState<(typeof materials)[number]>(materials[0]);
  const motionEnabled = useAutomaticMotion();
  const pageRef = useRef<HTMLDivElement>(null);
  const inspectionRange = useRef<HTMLInputElement>(null);

  return (
    <div ref={pageRef} className="react-page cp-brand-page" data-testid="overview-dashboard-page"
      data-motion={motionEnabled ? 'on' : 'off'}>
      <header className="cp-brand-hero" data-material={material.id}>
        <BrandHeroStage material={material.id} motionEnabled={motionEnabled} inspectionRange={inspectionRange} />
        <div className="cp-brand-hero-copy">
          <p className="cp-brand-eyebrow"><i aria-hidden="true" />服装与家纺 <span lang="en">/ TEXTILE ATELIER</span></p>
          <h1><span className="cp-brand-wordmark" lang="en">CutPlan</span>{' '}<span className="cp-brand-product">智能排样与下料优化平台</span></h1>
          <p className="cp-brand-intro" key={material.id}>{material.description}</p>
          <div className="cp-brand-actions">
            <button type="button" className="cp-brand-primary" onClick={() => visitBrandChapter(pageRef.current, 'cp-material-story')}>
              观看窗帘裁剪 <Arrow down />
            </button>
            <a href="#/showcase" className="cp-brand-jump" data-testid="brand-hero-showcase-cta">进入示例沙盒 <Arrow /></a>
          </div>
        </div>
        <div className="cp-cover-controls">
          <label className="cp-hero-inspector">
            <span>{material.id === 'garment' ? '沿裁边取样' : '沿接缝对花'}</span>
            <input ref={inspectionRange} type="range" min="0" max="100" step="1" defaultValue="24"
              aria-label={material.id === 'garment' ? '沿裁边查看位置' : '沿接缝查看位置'} />
          </label>
          <div className="cp-material-switch" role="group" aria-label="选择材料特写">
            {materials.map((item, index) => (
              <button key={item.id} type="button" aria-pressed={material.id === item.id} onClick={() => setMaterial(item)}>
                <span aria-hidden="true">0{index + 1}</span> {item.title}
              </button>
            ))}
          </div>
        </div>
      </header>

      <BrandChapterNav pageRef={pageRef} />
      <MaterialStory motionEnabled={motionEnabled} />
      <ProcessAtlas motionEnabled={motionEnabled} />
      <ProductionEditions motionEnabled={motionEnabled} />

      <footer className="cp-brand-footer" id="cp-example-library" tabIndex={-1} aria-label="示例沙盒">
        <div><span className="cp-brand-kicker" lang="en">EXAMPLE LIBRARY</span>
          <h2>把下一幅布，放上裁床</h2>
          <p>从上衣混码唛架、主帘避疵或余布绑带开始。沙盒共收录 {totalCaseCount} 套跨行业算例。</p>
        </div>
        <div className="cp-brand-footer-links">
          <a className="cp-brand-primary" href="#/showcase">打开示例沙盒 <Arrow /></a>
          {!demoOnly && <a className="cp-brand-workbench" href="#/workbench">进入排产工作台 <Arrow /></a>}
        </div>
      </footer>
    </div>
  );
}
