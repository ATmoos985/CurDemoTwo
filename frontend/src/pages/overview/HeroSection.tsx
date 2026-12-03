import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import type { HeroPanoramaFocus } from './brandContent';
import { createHeroPanoramaDraw } from './scenes/labScene';
import { drawPatternTrace } from './scenes/patternTrace';

const cuttingTable = new URL('./assets/cutting-table.webp', import.meta.url).href;

const VIEWS = [
  { id: 'pattern', label: '纸样', caption: '衣片轮廓识读' },
  { id: 'garment', label: '衣片', caption: '成衣多码排样' },
  { id: 'curtain', label: '帘片', caption: '窗帘避疵分切' },
  { id: 'dual', label: '对照', caption: '两种排样方式对照' }
] as const;

interface HeroSectionProps {
  motionEnabled: boolean;
  onJumpSection: (id: 'cp-scenarios' | 'cp-slitting') => void;
}

export const HeroSection: React.FC<HeroSectionProps> = ({ motionEnabled, onJumpSection }) => {
  const [focus, setFocus] = useState<HeroPanoramaFocus | 'pattern'>('pattern');
  const draw = useMemo(() => focus === 'pattern' ? drawPatternTrace : createHeroPanoramaDraw(focus), [focus]);
  const view = VIEWS.find(item => item.id === focus)!;

  return (
    <header className="cp-brand-hero">
      <div className="cp-brand-intro">
        <div className="cp-brand-eyebrow"><i aria-hidden="true" />产品演示</div>
        <h1><span className="cp-brand-wordmark" lang="en">CutPlan</span>{' '}
          <span className="cp-brand-product">智能排样与下料优化平台</span>
        </h1>
        <p className="cp-brand-lead">看衣片怎样沿布面排样，也看不同条宽的订单怎样合在一车分切。</p>
        <div className="cp-brand-actions">
          <a className="cp-brand-btn-primary" href="#/showcase" data-testid="brand-hero-showcase-cta">
            运行示例 <span aria-hidden="true">↗</span>
          </a>
          <button type="button" className="cp-brand-btn-ghost" onClick={() => onJumpSection('cp-scenarios')}>二维排料 <span aria-hidden="true">↓</span></button>
          <button type="button" className="cp-brand-btn-ghost" onClick={() => onJumpSection('cp-slitting')}>一维搭切 <span aria-hidden="true">↓</span></button>
        </div>
      </div>
      <figure className="cp-brand-panorama">
        <div className="cp-brand-panorama-stage" data-view={focus}>
          {focus === 'pattern' && <img className="cp-brand-photo" width="1536" height="1024" src={cuttingTable} alt="靛蓝色面料上摊开的前身纸样，弧形袖窿与经向标记清晰可见" fetchPriority="high" />}
          <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-brand-canvas" testId="brand-hero-canvas" ariaLabel={view.caption} />
        </div>
        <figcaption className="cp-brand-caption">
          <strong><i aria-hidden="true" />{view.caption}</strong>
          <div className="cp-brand-views" role="group" aria-label="切换排料视图">
            {VIEWS.map(item => (
              <button key={item.id} type="button" aria-pressed={item.id === focus} onClick={() => setFocus(item.id)}>{item.label}</button>
            ))}
          </div>
        </figcaption>
      </figure>
    </header>
  );
};
