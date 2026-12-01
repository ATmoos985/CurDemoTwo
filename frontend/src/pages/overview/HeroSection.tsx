import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { HERO_CONTENT, type HeroPanoramaFocus } from './brandContent';
import { createHeroPanoramaDraw } from './scenes/labScene';

interface HeroSectionProps {
  motionEnabled: boolean;
  onJumpScenarios: () => void;
}

const PANORAMA_TABS: Array<{ id: HeroPanoramaFocus; label: string }> = [
  { id: 'dual', label: '双场景联排全景' },
  { id: 'garment', label: '成衣多码唛架' },
  { id: 'curtain', label: '窗帘避疵分切' }
];

export const HeroSection: React.FC<HeroSectionProps> = ({ motionEnabled, onJumpScenarios }) => {
  const [focus, setFocus] = useState<HeroPanoramaFocus>('dual');
  const drawHero = useMemo(() => createHeroPanoramaDraw(focus), [focus]);

  return (
    <header className="cp-brand-hero" data-focus={focus}>
      <div className="cp-brand-hero-head">
        <div className="cp-brand-hero-copy">
          <p className="cp-brand-eyebrow" lang="en">
            {HERO_CONTENT.eyebrow}
          </p>
          <h1>
            <span className="cp-brand-wordmark" lang="en">
              {HERO_CONTENT.headlinePrefix}
            </span>{' '}
            <span className="cp-brand-product">{HERO_CONTENT.headlineTitle}</span>
          </h1>
          <p className="cp-brand-lead">{HERO_CONTENT.lead}</p>
        </div>

        <div className="cp-brand-hero-aside">
          <p className="cp-brand-spec-line">{HERO_CONTENT.specLine}</p>
          <div className="cp-brand-actions">
            <a className="cp-brand-btn-primary" href="#/showcase" data-testid="brand-hero-showcase-cta">
              {HERO_CONTENT.primaryCta}
              <span aria-hidden="true">→</span>
            </a>
            <button type="button" className="cp-brand-btn-ghost" onClick={onJumpScenarios}>
              {HERO_CONTENT.secondaryCta}
              <span aria-hidden="true">↓</span>
            </button>
          </div>
        </div>
      </div>

      <figure className="cp-brand-panorama">
        <div className="cp-brand-panorama-bar">
          <span className="cp-brand-mono-tag" lang="en">
            WORKBENCH PANORAMA · LIVE DRAFTING MAT
          </span>
          <div className="cp-brand-seg" role="group" aria-label="首屏排样视角切换">
            {PANORAMA_TABS.map(tab => (
              <button
                key={tab.id}
                type="button"
                className="cp-brand-seg-btn"
                aria-pressed={focus === tab.id}
                onClick={() => setFocus(tab.id)}
              >
                {tab.label}
              </button>
            ))}
          </div>
        </div>

        <div className="cp-brand-panorama-stage">
          <BrandCanvas
            draw={drawHero}
            motionEnabled={motionEnabled}
            className="cp-brand-canvas cp-brand-canvas-hero"
            ariaLabel="CutPlan 服装唛架与窗帘裁剪实时排样全景演示"
            testId="brand-hero-canvas"
          />
        </div>
      </figure>
    </header>
  );
};
