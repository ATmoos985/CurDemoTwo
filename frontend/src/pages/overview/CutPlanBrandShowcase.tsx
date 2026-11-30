import React, { useEffect, useState } from 'react';
import {
  ENGINE_THEATER_SPECS,
  EngineTheaterId,
  FEATURE_BENTO_ITEMS,
  HERO_KINETIC_STAGES,
  INDUSTRY_SPECTRUM_ITEMS
} from './cutplanBrandData';
import {
  EngineTheaterStage,
  FeatureMicroStage,
  HeroKineticNestingStage,
  IndustryEmblem
} from './BrandMotionStages';

export interface CutPlanBrandShowcaseProps {
  demoOnly?: boolean;
  engineReady: boolean;
  theme: 'light' | 'dark';
  totalCaseCount: number;
  onToggleTheme: () => void;
}

export const CutPlanBrandShowcase: React.FC<CutPlanBrandShowcaseProps> = ({
  demoOnly = false,
  engineReady,
  theme,
  totalCaseCount,
  onToggleTheme
}) => {
  const [heroStageIdx, setHeroStageIdx] = useState(0);
  const [heroPaused, setHeroPaused] = useState(false);

  const [engineIdx, setEngineIdx] = useState(0);
  const [enginePaused, setEnginePaused] = useState(false);

  const [industryIdx, setIndustryIdx] = useState(0);

  // 自动循环演绎 Hero 4 阶段运动学流程
  useEffect(() => {
    if (heroPaused) return;
    const timer = window.setInterval(() => {
      setHeroStageIdx((prev) => (prev + 1) % HERO_KINETIC_STAGES.length);
    }, 3800);
    return () => window.clearInterval(timer);
  }, [heroPaused]);

  // 自动轮播三大核心引擎单舞台
  useEffect(() => {
    if (enginePaused) return;
    const timer = window.setInterval(() => {
      setEngineIdx((prev) => (prev + 1) % ENGINE_THEATER_SPECS.length);
    }, 6500);
    return () => window.clearInterval(timer);
  }, [enginePaused]);

  // 滚动显现错峰节奏（未支持 IntersectionObserver 时默认全可见）
  useEffect(() => {
    if (typeof window === 'undefined' || typeof IntersectionObserver === 'undefined') return;
    const nodes = Array.from(document.querySelectorAll<HTMLElement>('.cp-atelier-reveal'));
    if (!nodes.length) return;
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            entry.target.classList.add('is-visible');
            observer.unobserve(entry.target);
          }
        }
      },
      { threshold: 0.08 }
    );
    nodes.forEach((node) => observer.observe(node));
    return () => observer.disconnect();
  }, []);

  const activeEngine = ENGINE_THEATER_SPECS[engineIdx] || ENGINE_THEATER_SPECS[0];
  const activeIndustry = INDUSTRY_SPECTRUM_ITEMS[industryIdx] || INDUSTRY_SPECTRUM_ITEMS[0];

  const handleSelectEngine = (idx: number, _id: EngineTheaterId) => {
    setEngineIdx(idx);
  };

  return (
    <div
      className={`react-page cp-atelier ${theme === 'light' ? 'is-light' : 'is-dark'}`}
      data-testid="overview-dashboard-page"
    >
      {/* 极简品牌光学顶栏 */}
      <header className="cp-atelier-topbar">
        <div className="cp-topbar-brand">
          <span className={`cp-engine-pulse ${engineReady ? 'is-ok' : 'is-warn'}`} aria-hidden="true" />
          <span className="cp-mono cp-topbar-code">CUTPLAN // OPTICAL NESTING ATELIER</span>
          <span className="cp-topbar-status">
            {engineReady ? '核心引擎就绪' : '引擎初始化中'}
          </span>
        </div>

        <div className="cp-topbar-actions">
          <button
            type="button"
            className="cp-theme-btn"
            onClick={onToggleTheme}
            data-testid="brand-theme-toggle-btn"
          >
            {theme === 'dark' ? '建筑白纸' : '光学暗房'}
          </button>
        </div>
      </header>

      <main className="cp-atelier-main">
        {/* 第一幕：非对称电影感 Hero + 实时光学排样剧场 */}
        <section className="cp-act cp-act-hero" aria-label="CutPlan 品牌主张与实时排样剧场">
          <div className="cp-hero-editorial">
            <div className="cp-eyebrow">
              <span className="cp-eyebrow-tick" aria-hidden="true" />
              <span className="cp-mono">INDUSTRIAL CUTTING ENGINE</span>
            </div>

            <h1 className="cp-hero-title">CutPlan 智能排样与下料优化平台</h1>

            <p className="cp-hero-claim">让每一毫米材料，向零浪费收敛</p>

            <p className="cp-hero-lead">
              面向多行业板材、卷料与异形轮廓的自主几何排样系统。所见即所得的动态避疵、自动嵌合与一刀直出能力，让下料车间告别经验试错。
            </p>

            <div className="cp-hero-cta-row">
              <a className="cp-cta-primary" href="#/showcase" data-testid="brand-hero-showcase-cta">
                <span>体验实时排样示例</span>
                <span className="cp-mono" aria-hidden="true">→</span>
              </a>

              {!demoOnly && (
                <a className="cp-cta-ghost" href="#/workbench">
                  <span>进入排产工作台</span>
                  <span className="cp-mono" aria-hidden="true">→</span>
                </a>
              )}
            </div>
          </div>

          <div className="cp-hero-stage-col">
            <HeroKineticNestingStage
              activeStageIndex={heroStageIdx}
              paused={heroPaused}
              onSelectStage={setHeroStageIdx}
              onPauseChange={setHeroPaused}
            />
          </div>
        </section>

        {/* 第二幕：三大核心引擎交互演播台（单舞台切换，非卡片墙） */}
        <section
          className="cp-act cp-act-engines cp-atelier-reveal is-visible"
          id="cp-engine-theater"
          aria-label="三大核心光学排样引擎"
          onMouseEnter={() => setEnginePaused(true)}
          onMouseLeave={() => setEnginePaused(false)}
        >
          <div className="cp-engine-head">
            <div>
              <span className="cp-mono cp-section-kicker">CORE KINEMATIC ENGINES</span>
              <h2 className="cp-section-title">三大核心引擎 · 动态工况演播</h2>
            </div>

            <div className="cp-engine-tabs" role="tablist" aria-label="切换核心排样引擎">
              {ENGINE_THEATER_SPECS.map((spec, idx) => {
                const active = idx === engineIdx;
                return (
                  <button
                    key={spec.id}
                    type="button"
                    role="tab"
                    aria-selected={active}
                    data-testid={`brand-engine-tab-${spec.id}`}
                    className={`cp-engine-tab ${active ? 'is-active' : ''}`}
                    onClick={() => handleSelectEngine(idx, spec.id)}
                  >
                    <span>{spec.tabLabel}</span>
                    <span
                      className={`cp-engine-hairline ${active && !enginePaused ? 'is-running' : ''}`}
                      aria-hidden="true"
                    />
                  </button>
                );
              })}
            </div>
          </div>

          <div className="cp-engine-theater-shell">
            <EngineTheaterStage activeEngine={activeEngine.id} />

            <div className="cp-engine-caption-bar">
              <div className="cp-engine-caption-main">
                <span className="cp-mono cp-engine-code">{activeEngine.code}</span>
                <h3>{activeEngine.headline}</h3>
                <p>{activeEngine.caption}</p>
              </div>
              <ul className="cp-engine-spec-list">
                {activeEngine.specs.map((item) => (
                  <li key={item}>
                    <span className="cp-spec-dot" aria-hidden="true" />
                    <span>{item}</span>
                  </li>
                ))}
              </ul>
            </div>
          </div>
        </section>

        {/* 第三幕：12 栅格非对称动态 Bento 特点画廊 */}
        <section
          className="cp-act cp-act-bento cp-atelier-reveal is-visible"
          aria-label="CutPlan 核心特点动态画廊"
        >
          <div className="cp-bento-head">
            <span className="cp-mono cp-section-kicker">PRECISION MICRO-KINEMATICS</span>
            <h2 className="cp-section-title">一眼看懂的核心能力与现场防呆</h2>
          </div>

          <div className="cp-bento-grid">
            {FEATURE_BENTO_ITEMS.map((item) => (
              <article
                key={item.id}
                className={`cp-bento-block is-${item.span}`}
                data-testid={`brand-bento-${item.id}`}
              >
                <div className="cp-bento-stage">
                  <FeatureMicroStage id={item.id} />
                </div>
                <div className="cp-bento-copy">
                  <span className="cp-mono cp-bento-code">{item.code}</span>
                  <h3>{item.title}</h3>
                  <p>{item.summary}</p>
                </div>
              </article>
            ))}
          </div>
        </section>

        {/* 第四幕：跨行业工艺光谱 + 剧场收尾 CTA */}
        <section
          className="cp-act cp-act-spectrum cp-atelier-reveal is-visible"
          aria-label="跨行业工艺适配光谱"
        >
          <div className="cp-bento-head">
            <span className="cp-mono cp-section-kicker">INDUSTRY SPECTRUM</span>
            <h2 className="cp-section-title">多行业工艺原生直连</h2>
          </div>

          <div className="cp-spectrum-rail" role="tablist" aria-label="选择制造行业">
            {INDUSTRY_SPECTRUM_ITEMS.map((item, idx) => {
              const active = idx === industryIdx;
              return (
                <button
                  key={item.id}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  data-testid={`brand-industry-tab-${item.id}`}
                  className={`cp-spectrum-node ${active ? 'is-active' : ''}`}
                  onClick={() => setIndustryIdx(idx)}
                  onMouseEnter={() => setIndustryIdx(idx)}
                >
                  <div className="cp-spectrum-node-top">
                    <span className="cp-mono cp-spectrum-code">{item.code}</span>
                    <span className="cp-spectrum-icon">
                      <IndustryEmblem id={item.id} />
                    </span>
                  </div>
                  <strong className="cp-spectrum-name">{item.name}</strong>
                  <span className="cp-spectrum-focus">{item.focusLabel}</span>
                </button>
              );
            })}
          </div>

          <div className="cp-spectrum-detail" data-testid="brand-industry-detail">
            <p>
              <strong>{activeIndustry.name}</strong>：{activeIndustry.craftNote}
            </p>
            <a
              className="cp-spectrum-link"
              href={`#/showcase?group=${encodeURIComponent(activeIndustry.showcaseGroup)}`}
            >
              <span>查看该行业真机算例</span>
              <span className="cp-mono" aria-hidden="true">→</span>
            </a>
          </div>

          <div className="cp-finale-cta">
            <div>
              <span className="cp-mono cp-section-kicker">INTERACTIVE SANDBOX</span>
              <h3>即刻在真实几何画布上验证您的下料场景</h3>
              <p>内建 {totalCaseCount} 组覆盖卷布、服装、板材、光学膜与激光钣金的实测算例，点击即可实时排算。</p>
            </div>
            <a className="cp-cta-primary cp-cta-lg" href="#/showcase">
              <span>进入 {totalCaseCount} 组工业排样沙盒</span>
              <span className="cp-mono" aria-hidden="true">→</span>
            </a>
          </div>
        </section>
      </main>

      <footer className="cp-atelier-footer">
        <span className="cp-mono">CUTPLAN // PRECISION OPTICAL NESTING SYSTEM</span>
        <span className="cp-mono">几何精度 ±0.1 MM · 全流程闭环下料</span>
      </footer>
    </div>
  );
};
