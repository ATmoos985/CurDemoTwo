import React from 'react';
import {
  BRAND_BENCHMARK_ROWS,
  BRAND_CORE_ADVANTAGES,
  BRAND_INDUSTRY_SOLUTIONS,
  BRAND_KPI_HIGHLIGHTS,
  HERO_TELEMETRY_ITEMS,
  IndustrySolutionCard
} from './cutplanBrandData';

export interface CutPlanBrandShowcaseProps {
  demoOnly?: boolean;
  engineReady: boolean;
  theme: 'light' | 'dark';
  totalCaseCount: number;
  onToggleTheme: () => void;
  onSwitchToDashboard?: () => void;
}

function renderIndustryIcon(id: IndustrySolutionCard['id']): React.ReactNode {
  switch (id) {
    case 'curtain':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M3 3h14M4.5 3v14c1.6-1.2 2.4-1.2 4 0V3M11.5 3v14c1.6-1.2 2.4-1.2 4 0V3" />
        </svg>
      );
    case 'garment':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M7 3.2 3.5 5.4l1.5 2.7 1.8-.9V16h6.4V7.2l1.8.9 1.5-2.7L13 3.2a3 3 0 0 1-6 0Z" />
        </svg>
      );
    case 'board':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <rect x="3" y="3" width="14" height="14" rx="1.6" />
          <path d="M3 9.5h14M10.5 3v6.5M8 9.5V17" />
        </svg>
      );
    case 'film':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <circle cx="7" cy="8.5" r="3.8" />
          <circle cx="7" cy="8.5" r="1.1" />
          <path d="M7 4.7h6a3.8 3.8 0 0 1 0 7.6M7 12.3h9.5l-1.4 4H5.6l1.4-4Z" />
        </svg>
      );
    case 'sheet-metal':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M10 2.5v4.2M7.8 4.8l4.4 0" />
          <path d="M3.2 11.2h13.6v5.3H3.2z" />
          <path d="M10 7.2v4M6.5 13.8h2.2M11.3 13.8h2.2" />
        </svg>
      );
  }
}

export const CutPlanBrandShowcase: React.FC<CutPlanBrandShowcaseProps> = ({
  demoOnly = false,
  engineReady,
  theme,
  totalCaseCount,
  onToggleTheme,
  onSwitchToDashboard
}) => {
  const scrollToIndustries = () => {
    document.getElementById('cp-brand-industries')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  return (
    <div className="react-page cp-brand-page" data-testid="overview-dashboard-page">
      {/* 1. 紧凑工业页头栏 */}
      <header className="cp-brand-header">
        <div className="cp-brand-title-group">
          <span className="cp-brand-logo-mark" aria-hidden="true">
            <svg viewBox="0 0 16 16" width="15" height="15">
              <path
                d="M2.5 2.5h5v5h-5v-5Zm6.2 0h4.8v3.6H8.7V2.5Zm0 4.8h4.8v6.2H8.7V7.3ZM2.5 8.7h5v4.8h-5V8.7Z"
                fill="currentColor"
              />
            </svg>
          </span>
          <div>
            <h1>CutPlan 智能排样与下料优化平台</h1>
            <span className="cp-brand-subtitle">
              全自主多维几何优化引擎矩阵 · ±0.1 mm 工业精度闭环
            </span>
          </div>
        </div>

        <div className="cp-brand-header-actions">
          <span className={`cp-ov-pill num ${engineReady ? 'is-ok' : 'is-warn'}`}>
            <span className={`dot ${engineReady ? 'ok' : 'warn'}`} aria-hidden="true" />
            <span>{engineReady ? '自研引擎集群在线' : '引擎连接中'}</span>
          </span>

          <button
            type="button"
            className="cp-ov-pill cp-ov-pill-btn"
            onClick={onToggleTheme}
            title="切换浅色桌面 / 暗色车间主题"
          >
            {theme === 'dark' ? '☀ 浅色桌面' : '☾ 暗色车间'}
          </button>

          {!demoOnly && onSwitchToDashboard && (
            <button
              type="button"
              className="cp-ov-pill cp-ov-pill-btn"
              data-testid="overview-switch-dashboard-btn"
              onClick={onSwitchToDashboard}
            >
              运营驾驶舱
            </button>
          )}

          <a className="btn sm pri" href="#/showcase" data-testid="brand-header-showcase-cta">
            进入示例沙盒
          </a>
        </div>
      </header>

      {/* 2. Split Asymmetric Hero */}
      <section className="cp-brand-hero" aria-label="核心价值与排样能力总览">
        <div className="cp-brand-hero-copy">
          <div className="cp-brand-badge">
            <span className="cp-brand-pulse-dot" aria-hidden="true" />
            <span>全自主研发 · 二维直刀 / 二维异形 / 一维分切全矩阵</span>
          </div>

          <h2 className="cp-brand-headline">
            让每一毫米板材与卷料，
            <span className="cp-brand-headline-accent">都算到极致。</span>
          </h2>

          <p className="cp-brand-lead">
            面向窗帘家纺、服装裁剪、全屋板材、光学卷膜与激光钣金五大离散制造场景，
            秒级生成零越界、零重叠、可执行贯通刀序的工业级排样方案与 CAD 蓝图。
          </p>

          <div className="cp-brand-hero-ctas">
            <a className="btn pri cp-brand-cta-main" href="#/showcase" data-testid="brand-hero-showcase-cta">
              立即体验真机算例 ({totalCaseCount} 套)
            </a>
            <button
              type="button"
              className="btn cp-brand-cta-sub"
              onClick={scrollToIndustries}
            >
              浏览五大行业方案 ↓
            </button>
          </div>

          <div className="cp-brand-telemetry-grid">
            {HERO_TELEMETRY_ITEMS.map((item) => (
              <div key={item.label} className="cp-brand-telemetry-card">
                <span className="cp-brand-telemetry-label">{item.label}</span>
                <strong className={`cp-brand-telemetry-val num ${item.accent ? 'is-accent' : ''}`}>
                  {item.value}
                </strong>
                <span className="cp-brand-telemetry-hint">{item.hint}</span>
              </div>
            ))}
          </div>
        </div>

        {/* 右侧高密度 CAD 蓝图可视化看板卡 */}
        <div className="cp-brand-preview-card" aria-label="高精度工业排样矢量示意看板">
          <div className="cp-brand-preview-bar num">
            <div className="cp-brand-preview-meta">
              <span className="cp-brand-preview-strong">母材 3000 × 1500 mm</span>
              <span className="cp-brand-sep">|</span>
              <span>工件 148 PCS</span>
              <span className="cp-brand-sep">|</span>
              <span className="cp-brand-accent-txt">多行业精密混合嵌套</span>
            </div>
            <span className="tag ok">100% 校验通过</span>
          </div>

          <div className="cp-brand-blueprint-stage">
            <svg
              viewBox="0 0 640 310"
              className="cp-brand-blueprint-svg"
              role="img"
              aria-label="精密排样蓝图：包含异形互补嵌套、验布疵点避让与可回收料头划分"
            >
              <defs>
                <pattern id="cpBrandCadGrid" width="24" height="24" patternUnits="userSpaceOnUse">
                  <path
                    d="M 24 0 L 0 0 0 24"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="0.6"
                    opacity="0.16"
                  />
                </pattern>
                <pattern id="cpDefectHatch" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
                  <line x1="0" y1="0" x2="0" y2="8" stroke="#dc2626" strokeWidth="1.5" opacity="0.45" />
                </pattern>
              </defs>

              <rect x="0" y="0" width="640" height="310" fill="url(#cpBrandCadGrid)" />

              {/* 顶部标尺 */}
              <g className="cp-svg-ruler" fontSize="10">
                <line x1="24" y1="20" x2="616" y2="20" stroke="currentColor" strokeWidth="1" opacity="0.45" />
                <text x="24" y="14">0.0 mm</text>
                <text x="305" y="14">1500.0 mm</text>
                <text x="568" y="14">3000.0 mm</text>
              </g>

              {/* 母板外框 */}
              <rect
                x="24"
                y="28"
                width="592"
                height="262"
                rx="4"
                className="cp-svg-sheet"
              />

              {/* 顶部激光夹持避让安全带 */}
              <rect x="25" y="29" width="590" height="20" fill="rgba(220, 38, 38, 0.14)" />
              <line x1="25" y1="49" x2="615" y2="49" stroke="#dc2626" strokeWidth="1" strokeDasharray="4 3" />
              <text x="34" y="42" fontSize="9.5" fill="#dc2626" fontWeight="600">
                夹持 / 修边安全禁入区 [Y: 0–20 mm]
              </text>

              {/* 左上直刀顺纹主块 + 共边线 */}
              <rect x="28" y="54" width="166" height="106" rx="2" className="cp-svg-piece-primary" />
              <text x="36" y="71" fontSize="10" fontWeight="700" className="cp-svg-label-strong">P-01 柜体主门板</text>
              <text x="36" y="86" fontSize="9" className="cp-svg-label-muted">0° 顺纹锁定 · 840 × 540</text>
              <rect x="196" y="54" width="128" height="106" rx="2" className="cp-svg-piece-soft" />
              <text x="204" y="71" fontSize="10" fontWeight="700" className="cp-svg-label-strong">P-02 侧板</text>
              <text x="204" y="86" fontSize="9" className="cp-svg-label-muted">共边直刀 · 640 × 540</text>
              <line x1="195" y1="54" x2="195" y2="160" stroke="var(--cp-accent)" strokeWidth="2" />

              {/* 右上异形互嵌组 + 内孔嵌件 */}
              <polygon
                points="330,54 474,54 474,98 388,98 388,158 330,158"
                className="cp-svg-piece-accent"
              />
              <text x="338" y="72" fontSize="10" fontWeight="700" fill="#ffffff">L-12 异形法兰</text>
              <text x="338" y="86" fontSize="9" fill="rgba(255,255,255,0.85)">凹角互补</text>

              <polygon
                points="394,104 474,104 474,158 394,158"
                className="cp-svg-piece-teal"
              />
              <text x="401" y="122" fontSize="9.5" fontWeight="700" className="cp-svg-label-strong">180° 反扣</text>
              <text x="401" y="137" fontSize="8.5" className="cp-svg-label-muted">小件填空</text>

              {/* 右侧验布疵点禁入区 */}
              <rect x="480" y="54" width="132" height="58" rx="3" fill="url(#cpDefectHatch)" stroke="#dc2626" strokeWidth="1.2" />
              <rect x="498" y="69" width="96" height="28" rx="3" fill="var(--cp-surface)" stroke="#dc2626" strokeWidth="1" />
              <text x="546" y="87" textAnchor="middle" fontSize="9.5" fill="#dc2626" fontWeight="700">
                验布疵点 · 避让
              </text>

              {/* 中下服装 0°/180° 互补纸样轮廓 */}
              <path
                d="M 28 166 L 152 166 L 166 196 L 150 284 L 28 284 Z"
                className="cp-svg-piece-soft"
              />
              <text x="38" y="190" fontSize="10" fontWeight="700" className="cp-svg-label-strong">G-A1 前身片</text>
              <text x="38" y="205" fontSize="9" className="cp-svg-label-muted">0° 经向</text>

              <path
                d="M 156 284 L 172 196 L 158 166 L 282 166 L 282 284 Z"
                className="cp-svg-piece-primary"
              />
              <text x="176" y="202" fontSize="10" fontWeight="700" className="cp-svg-label-strong">G-A2 后身片</text>
              <text x="176" y="217" fontSize="9" className="cp-svg-label-muted">180° 拉链压紧</text>

              {/* 钣金带内孔与小件嵌入 */}
              <rect x="288" y="166" width="186" height="118" rx="3" className="cp-svg-piece-slate" />
              <text x="297" y="183" fontSize="9.5" fontWeight="700" className="cp-svg-label-strong">M-204 钣金面板（40mm 热分散）</text>
              <circle cx="348" cy="232" r="34" fill="var(--cp-bg)" stroke="var(--cp-accent)" strokeWidth="1.2" strokeDasharray="3 2" />
              <circle cx="348" cy="232" r="22" className="cp-svg-piece-accent" />
              <text x="348" y="235" textAnchor="middle" fontSize="8.5" fill="#ffffff" fontWeight="700">孔内套切</text>
              <rect x="398" y="196" width="64" height="74" rx="2" className="cp-svg-piece-teal" />
              <text x="430" y="236" textAnchor="middle" fontSize="9" fontWeight="700" className="cp-svg-label-strong">3mm 引线</text>

              {/* 右下可回收料头虚线区 */}
              <rect
                x="480"
                y="118"
                width="132"
                height="166"
                rx="3"
                fill="rgba(5, 150, 105, 0.1)"
                stroke="#059669"
                strokeWidth="1.4"
                strokeDasharray="5 3"
              />
              <text x="546" y="196" textAnchor="middle" fontSize="10.5" fill="#059669" fontWeight="700">
                可用料头回收
              </text>
              <text x="546" y="213" textAnchor="middle" fontSize="9.5" fill="#059669">
                680 × 840 mm
              </text>
              <text x="546" y="230" textAnchor="middle" fontSize="8.5" className="cp-svg-label-muted">
                独立入库 · 零损耗虚增
              </text>
            </svg>
          </div>

          <div className="cp-brand-preview-foot num">
            <div>
              <span>实测利用率</span>
              <strong className="is-accent">98.42% (峰值 99.17%)</strong>
            </div>
            <div>
              <span>收敛耗时</span>
              <strong>0.84 s</strong>
            </div>
            <div>
              <span>几何校验</span>
              <strong className="is-ok">0 越界 · 0 重叠</strong>
            </div>
            <div>
              <span>内存峰值</span>
              <strong>48.2 MB</strong>
            </div>
          </div>
        </div>
      </section>

      {/* 3. 自研算法极限性能实测看板 */}
      <section className="cp-brand-section cp-brand-section-alt" aria-label="自研算法极限性能实测基准">
        <div className="cp-brand-section-head">
          <div>
            <span className="cp-brand-eyebrow">BENCHMARK PROVEN · 实测数据</span>
            <h2>全自研多维引擎 · 极限工况实测表现</h2>
          </div>
          <span className="cp-brand-head-note num">
            100% 源自本仓真实极限压测与基准门禁数据 · 零外部商业求解器依赖
          </span>
        </div>

        <div className="cp-brand-kpi-grid">
          {BRAND_KPI_HIGHLIGHTS.map((kpi) => (
            <article key={kpi.id} className="cp-brand-kpi-card">
              <div className="cp-brand-kpi-title">{kpi.title}</div>
              <div className={`cp-brand-kpi-metric num tone-${kpi.tone}`}>{kpi.metric}</div>
              <p className="cp-brand-kpi-desc">{kpi.detail}</p>
            </article>
          ))}
        </div>

        <div className="cp-brand-table-wrap">
          <table className="cp-brand-table">
            <thead>
              <tr>
                <th>压测场景与算例规模</th>
                <th>自研引擎模式</th>
                <th className="num">实测得率</th>
                <th className="num">收敛耗时</th>
                <th>核心工艺突破亮点</th>
                <th className="right">算例验证</th>
              </tr>
            </thead>
            <tbody>
              {BRAND_BENCHMARK_ROWS.map((row) => (
                <tr key={row.id}>
                  <td>
                    <div className="cp-brand-row-title">{row.scenario}</div>
                    <div className="cp-brand-row-sub num">{row.scale}</div>
                  </td>
                  <td>{row.engineMode}</td>
                  <td className="num cp-brand-metric-cell">{row.utilization}</td>
                  <td className="num">{row.elapsed}</td>
                  <td className="cp-brand-row-highlight">{row.highlight}</td>
                  <td className="right">
                    <a
                      className="cp-brand-link"
                      href={`#/showcase/${encodeURIComponent(row.caseId)}`}
                    >
                      运行算例 →
                    </a>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      {/* 4. 五大离散制造行业深度方案 */}
      <section className="cp-brand-section" id="cp-brand-industries" aria-label="五大离散制造行业解决方案">
        <div className="cp-brand-section-head">
          <div>
            <span className="cp-brand-eyebrow">VERTICAL SOLUTIONS · 行业深耕</span>
            <h2>五大离散制造行业 · 深度工艺契约直出</h2>
          </div>
          <span className="cp-brand-head-note">
            把老师傅的排版经验固化为确定性几何约束，覆盖矩形直刀、异形轮廓与一维合卷分切
          </span>
        </div>

        <div className="cp-brand-industry-grid">
          {BRAND_INDUSTRY_SOLUTIONS.map((ind) => (
            <article key={ind.id} className="cp-brand-industry-card">
              <div className="cp-brand-industry-top">
                <span className={`cp-brand-industry-ico tone-${ind.tone}`}>
                  {renderIndustryIcon(ind.id)}
                </span>
                <span className="tag kind num">{ind.metricBadge}</span>
              </div>

              <h3>{ind.title}</h3>
              <p>{ind.summary}</p>

              <div className="cp-brand-tag-row">
                {ind.tags.map((t) => (
                  <span key={t} className="cp-brand-chip">
                    {t}
                  </span>
                ))}
              </div>

              <div className="cp-brand-industry-foot">
                <span className="cp-brand-foot-metric num">{ind.footMetric}</span>
                <a
                  className="cp-brand-link"
                  href={`#/showcase/${encodeURIComponent(ind.caseId)}`}
                >
                  体验该行业示例 →
                </a>
              </div>
            </article>
          ))}
        </div>
      </section>

      {/* 5. 六大工程系统优势矩阵 */}
      <section className="cp-brand-section cp-brand-section-alt" aria-label="六大工程系统核心优势">
        <div className="cp-brand-section-head">
          <div>
            <span className="cp-brand-eyebrow">SYSTEM CAPABILITIES · 核心优势</span>
            <h2>全链路可信 · 从算法内核到车间现场闭环</h2>
          </div>
        </div>

        <div className="cp-brand-adv-grid">
          {BRAND_CORE_ADVANTAGES.map((adv) => (
            <article key={adv.id} className="cp-brand-adv-card">
              <span className="cp-brand-adv-badge num">{adv.badge}</span>
              <h3>{adv.title}</h3>
              <p>{adv.summary}</p>
            </article>
          ))}
        </div>
      </section>

      {/* 6. 底部行动条 */}
      <section className="cp-brand-cta-banner" aria-label="立即演练示例沙盒">
        <div className="cp-brand-cta-copy">
          <span className="cp-brand-cta-eyebrow">开箱即用 · 零库存负担真机算例库</span>
          <h3>已内置 {totalCaseCount} 套五大行业真实算例，点击即可发起在线真机求解</h3>
          <p>
            全面覆盖二维直刀避疵、二维异形拉链压紧、服装 M/L 齐套缩短、板材顺纹对照、钣金激光引入线及千卷级一维合卷分切。
          </p>
        </div>
        <div className="cp-brand-cta-actions">
          <a className="btn pri cp-brand-cta-main" href="#/showcase">
            进入示例沙盒开始演练 →
          </a>
        </div>
      </section>
    </div>
  );
};
