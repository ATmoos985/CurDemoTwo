import React, { useEffect, useRef, useState } from 'react';
import { ProcessCanvas } from './BrandMotionStages';
import { processStudies } from './cutplanBrandData';

const materials = [
  { id: 'metal', title: '激光钣金' },
  { id: 'textile', title: '服装裁片' }
] as const;

function Arrow({ down = false }: { down?: boolean }) {
  return (
    <svg aria-hidden="true" width="17" height="17" viewBox="0 0 20 20" fill="none"
      className={down ? 'cp-brand-arrow-down' : undefined}>
      <path d="M3 10h13m-5.5-5.5L16 10l-5.5 5.5" stroke="currentColor" strokeWidth="1.6" />
    </svg>
  );
}

function ProcessAtlas({ headingRef }: { headingRef: React.RefObject<HTMLHeadingElement | null> }) {
  const [selectedIndex, setSelectedIndex] = useState(0);
  const [paused, setPaused] = useState(false);
  const [reducedMotion, setReducedMotion] = useState(false);
  useEffect(() => {
    const preference = window.matchMedia('(prefers-reduced-motion: reduce)');
    const sync = () => setReducedMotion(preference.matches);
    sync();
    preference.addEventListener('change', sync);
    return () => preference.removeEventListener('change', sync);
  }, []);

  const study = processStudies[selectedIndex];
  const isStill = reducedMotion || paused;
  return (
    <section className="cp-brand-process" aria-labelledby="cp-process-heading">
      <div className="cp-brand-section-head">
        <div>
          <span className="cp-brand-kicker" lang="en">PROCESS ATLAS</span>
          <h2 id="cp-process-heading" tabIndex={-1} ref={headingRef}>排样工艺图谱</h2>
        </div>
        <span className="cp-brand-folio" aria-hidden="true">
          <b>{String(selectedIndex + 1).padStart(2, '0')}</b><i />{String(processStudies.length).padStart(2, '0')}
        </span>
      </div>

      <div className="cp-process-layout">
        <figure className="cp-process-figure" id="cp-study-view">
          <div className="cp-process-plate">
            <ProcessCanvas mode={study.mode} paused={isStill} />
          </div>
          <figcaption>
            <span className="cp-process-caption"><b>{study.title}</b><span lang="en">{study.english}</span></span>
            {reducedMotion ? <span className="cp-process-static">静态演示</span> : (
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
  const [material, setMaterial] = useState<'metal' | 'textile'>('metal');
  const processHeading = useRef<HTMLHeadingElement>(null);
  const showProcesses = () => {
    processHeading.current?.focus({ preventScroll: true });
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    processHeading.current?.scrollIntoView({ behavior: reduce ? 'instant' : 'smooth', block: 'start' });
  };

  return (
    <div className="react-page cp-brand-page" data-testid="overview-dashboard-page">
      <header className="cp-brand-hero" data-material={material}>
        <div className="cp-brand-exposure" key={material} aria-hidden="true">
          <div className={`cp-brand-photo cp-brand-photo--${material}`}>
            {material === 'metal' && <div className="cp-cutting-point"><i /><i /><i /><i /><i /></div>}
          </div>
        </div>
        <div className="cp-brand-hero-copy">
          <p className="cp-brand-eyebrow" lang="en"><i aria-hidden="true" />PRECISION NESTING</p>
          <h1><span className="cp-brand-wordmark" lang="en">CutPlan</span>{' '}<span className="cp-brand-product">智能排样与下料优化平台</span></h1>
          <p className="cp-brand-intro">让板材避开疵点，让裁片相互咬合，<wbr />让不同条宽共用一卷材料。</p>
          <div className="cp-brand-actions">
            <a href="#/showcase" className="cp-brand-primary" data-testid="brand-hero-showcase-cta">
              进入示例沙盒 <Arrow />
            </a>
            <button type="button" className="cp-brand-jump" onClick={showProcesses}>观看工艺演示 <Arrow down /></button>
          </div>
        </div>
        <div className="cp-material-switch" role="group" aria-label="选择材料特写">
          {materials.map((item, index) => (
            <button key={item.id} type="button" aria-pressed={material === item.id} onClick={() => setMaterial(item.id)}>
              <span aria-hidden="true">0{index + 1}</span> {item.title}
            </button>
          ))}
        </div>
      </header>

      <ProcessAtlas headingRef={processHeading} />

      <footer className="cp-brand-footer">
        <div><span className="cp-brand-kicker" lang="en">EXAMPLE LIBRARY</span>
          <h2>选一套算例，亲自试排</h2>
          <p>从 {totalCaseCount} 套工业算例中选择材料、调整约束，查看自己的排样结果。</p>
        </div>
        <div className="cp-brand-footer-links">
          <a className="cp-brand-primary" href="#/showcase">打开示例沙盒 <Arrow /></a>
          {!demoOnly && <a className="cp-brand-workbench" href="#/workbench">进入排产工作台 <Arrow /></a>}
        </div>
      </footer>
    </div>
  );
}
