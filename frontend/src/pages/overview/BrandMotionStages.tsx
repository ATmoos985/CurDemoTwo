import React from 'react';
import {
  EngineTheaterId,
  FeatureBentoId,
  HERO_KINETIC_STAGES,
  HeroKineticStageId,
  IndustrySpectrumItem
} from './cutplanBrandData';

export interface HeroKineticNestingStageProps {
  activeStageIndex: number;
  paused: boolean;
  onSelectStage: (index: number) => void;
  onPauseChange: (paused: boolean) => void;
}

export const HeroKineticNestingStage: React.FC<HeroKineticNestingStageProps> = ({
  activeStageIndex,
  paused,
  onSelectStage,
  onPauseChange
}) => {
  const stage = HERO_KINETIC_STAGES[activeStageIndex] || HERO_KINETIC_STAGES[0];
  const stageMode: HeroKineticStageId = stage.id;

  return (
    <div
      className={`cp-hero-theater is-stage-${stageMode} ${paused ? 'is-paused' : ''}`}
      data-testid="hero-kinetic-stage"
      data-active-stage={stageMode}
      onMouseEnter={() => onPauseChange(true)}
      onMouseLeave={() => onPauseChange(false)}
    >
      <div className="cp-theater-topbar">
        <div className="cp-theater-status">
          <span className="cp-live-dot" aria-hidden="true" />
          <span className="cp-mono">{stage.telemetryTag}</span>
        </div>
        <span className="cp-mono cp-theater-coords">{stage.coords}</span>
      </div>

      <div className="cp-theater-canvas">
        <svg viewBox="0 0 800 470" className="cp-stage-svg" role="img" aria-label="CutPlan 实时激光排样与避疵动态示意">
          <defs>
            <pattern id="cp-hero-grid" width="40" height="40" patternUnits="userSpaceOnUse">
              <path d="M 40 0 L 0 0 0 40" fill="none" stroke="rgba(255,255,255,0.05)" strokeWidth="1" />
            </pattern>
            <linearGradient id="cp-laser-grad" x1="0%" y1="0%" x2="0%" y2="100%">
              <stop offset="0%" stopColor="#0EA5E9" stopOpacity="0" />
              <stop offset="50%" stopColor="#0EA5E9" stopOpacity="0.95" />
              <stop offset="100%" stopColor="#0EA5E9" stopOpacity="0" />
            </linearGradient>
          </defs>

          <rect width="800" height="470" fill="url(#cp-hero-grid)" />
          {/* 母材边界与基准尺 */}
          <rect
            x="28"
            y="26"
            width="744"
            height="418"
            fill="none"
            stroke="rgba(245,247,250,0.22)"
            strokeWidth="1.2"
          />
          <path d="M 28 18 L 28 26 M 20 26 L 28 26 M 772 18 L 772 26 M 772 26 L 780 26" stroke="#0EA5E9" strokeWidth="1.2" />

          {/* 已排零件组：带细腻位移/锁定动画 */}
          <g className="cp-hero-parts">
            <rect className="cp-part cp-part-1" x="36" y="34" width="196" height="132" />
            <rect className="cp-part cp-part-2" x="240" y="34" width="174" height="132" />
            <rect className="cp-part cp-part-3" x="422" y="34" width="194" height="114" />
            <rect className="cp-part cp-part-4" x="36" y="174" width="152" height="180" />
            <path className="cp-part cp-part-5" d="M 196 174 L 382 174 L 382 278 L 296 354 L 196 354 Z" />
            <path className="cp-part cp-part-6" d="M 422 156 L 616 156 L 616 254 L 494 254 L 422 204 Z" />
            <rect className="cp-part cp-part-7" x="36" y="362" width="242" height="74" />
            <rect className="cp-part cp-part-8" x="286" y="362" width="110" height="74" />
          </g>

          {/* 红色疵点禁入带 */}
          <g className="cp-hero-defect">
            <polygon
              points="406,282 524,268 548,346 420,362"
              fill="rgba(239,68,68,0.14)"
              stroke="#EF4444"
              strokeWidth="1.5"
              strokeDasharray="5 3"
            />
            <line x1="406" y1="282" x2="548" y2="346" stroke="#EF4444" strokeWidth="1" opacity="0.7" />
            <line x1="524" y1="268" x2="420" y2="362" stroke="#EF4444" strokeWidth="1" opacity="0.7" />
            <rect x="424" y="302" width="106" height="20" fill="#0D1118" fillOpacity="0.88" stroke="#EF4444" strokeWidth="0.8" />
            <text x="477" y="316" textAnchor="middle" fill="#EF4444" className="cp-svg-mono">
              疵点禁入区
            </text>
          </g>

          {/* 贯通直刀与共边切割刀路 */}
          <g className="cp-hero-kerf-paths">
            <line className="cp-kerf-line" x1="236" y1="26" x2="236" y2="170" />
            <line className="cp-kerf-line" x1="418" y1="26" x2="418" y2="262" />
            <line className="cp-kerf-line" x1="28" y1="170" x2="620" y2="170" />
            <line className="cp-kerf-line" x1="622" y1="26" x2="622" y2="444" />
            <line className="cp-kerf-line" x1="28" y1="358" x2="404" y2="358" />
          </g>

          {/* 右侧翡翠绿整块可回收料头 */}
          <g className="cp-hero-remnant">
            <rect
              x="630"
              y="34"
              width="134"
              height="402"
              fill="rgba(16,185,129,0.11)"
              stroke="#10B981"
              strokeWidth="1.6"
              strokeDasharray="6 4"
            />
            <line x1="652" y1="235" x2="742" y2="235" stroke="#10B981" strokeWidth="1" opacity="0.55" />
            <line x1="697" y1="190" x2="697" y2="280" stroke="#10B981" strokeWidth="1" opacity="0.55" />
            <text x="697" y="64" textAnchor="middle" fill="#10B981" className="cp-svg-mono">
              可回收料头
            </text>
            <text x="697" y="82" textAnchor="middle" fill="#6EE7B7" className="cp-svg-mono-sm">
              接力下一批次
            </text>
          </g>

          {/* 光学激光扫描束（横向扫过整幅板材） */}
          <g className="cp-hero-laser-beam">
            <rect x="0" y="26" width="56" height="418" fill="url(#cp-laser-grad)" opacity="0.22" />
            <line x1="28" y1="26" x2="28" y2="444" stroke="#0EA5E9" strokeWidth="2" />
            <circle cx="28" cy="235" r="4.5" fill="#0EA5E9" />
            <circle cx="28" cy="235" r="13" fill="none" stroke="#0EA5E9" strokeWidth="1" opacity="0.6" />
          </g>
        </svg>

        <div className="cp-theater-caption-pill">
          <span className="cp-mono cp-caption-tag">OPTICAL KERNEL</span>
          <span>{stage.caption}</span>
        </div>
      </div>

      <div className="cp-stage-markers" role="tablist" aria-label="排样实时动效阶段">
        {HERO_KINETIC_STAGES.map((item, idx) => {
          const active = idx === activeStageIndex;
          return (
            <button
              key={item.id}
              type="button"
              role="tab"
              aria-selected={active}
              className={`cp-stage-marker ${active ? 'is-active' : ''}`}
              onClick={() => onSelectStage(idx)}
            >
              <span className="cp-mono cp-marker-code">{item.code}</span>
              <span className="cp-marker-title">{item.title}</span>
              <span className="cp-marker-bar" aria-hidden="true" />
            </button>
          );
        })}
      </div>
    </div>
  );
};

export interface EngineTheaterStageProps {
  activeEngine: EngineTheaterId;
}

export const EngineTheaterStage: React.FC<EngineTheaterStageProps> = ({ activeEngine }) => {
  return (
    <div className="cp-engine-canvas-wrap" data-testid={`engine-stage-${activeEngine}`}>
      <svg
        key={activeEngine}
        viewBox="0 0 1050 420"
        className="cp-engine-svg"
        role="img"
        aria-label={`核心引擎动态演示：${activeEngine}`}
      >
        <defs>
          <pattern id="cp-engine-grid" width="35" height="35" patternUnits="userSpaceOnUse">
            <path d="M 35 0 L 0 0 0 35" fill="none" stroke="rgba(255,255,255,0.045)" strokeWidth="1" />
          </pattern>
        </defs>
        <rect width="1050" height="420" fill="url(#cp-engine-grid)" />

        {activeEngine === 'guillotine' && (
          <g className="cp-eng-guillotine">
            {/* 母板外框 */}
            <rect x="44" y="34" width="962" height="352" fill="none" stroke="rgba(245,247,250,0.22)" strokeWidth="1.2" />
            {/* 零件组 */}
            <rect className="cp-eng-rect" x="54" y="44" width="296" height="154" />
            <rect className="cp-eng-rect" x="54" y="210" width="144" height="166" />
            <rect className="cp-eng-rect" x="206" y="210" width="144" height="166" />
            <rect className="cp-eng-rect" x="370" y="44" width="302" height="196" />
            <rect className="cp-eng-rect" x="370" y="252" width="136" height="124" />
            {/* 红色疵点绕避区 */}
            <g className="cp-eng-hazard">
              <rect x="520" y="256" width="146" height="114" fill="rgba(239,68,68,0.14)" stroke="#EF4444" strokeWidth="1.4" strokeDasharray="4 3" />
              <line x1="520" y1="256" x2="666" y2="370" stroke="#EF4444" strokeWidth="1" opacity="0.6" />
              <text x="593" y="317" textAnchor="middle" fill="#EF4444" className="cp-svg-mono">
                疵点隔离区
              </text>
            </g>
            {/* 绿色可复用余料板 */}
            <g className="cp-eng-remnant">
              <rect x="690" y="44" width="306" height="332" fill="rgba(16,185,129,0.10)" stroke="#10B981" strokeWidth="1.6" strokeDasharray="6 4" />
              <text x="843" y="84" textAnchor="middle" fill="#10B981" className="cp-svg-mono">
                整块可复用料头
              </text>
              <line x1="780" y1="210" x2="906" y2="210" stroke="#10B981" strokeWidth="1" opacity="0.5" />
              <line x1="843" y1="150" x2="843" y2="270" stroke="#10B981" strokeWidth="1" opacity="0.5" />
            </g>
            {/* 三级贯通直刀逐刀划开 */}
            <line className="cp-gcut cp-gcut-1" x1="360" y1="34" x2="360" y2="386" />
            <line className="cp-gcut cp-gcut-2" x1="680" y1="34" x2="680" y2="386" />
            <line className="cp-gcut cp-gcut-3" x1="44" y1="204" x2="360" y2="204" />
            <line className="cp-gcut cp-gcut-4" x1="360" y1="246" x2="680" y2="246" />
            {/* 刀序圆标 */}
            <g className="cp-cut-badge cp-badge-1">
              <circle cx="360" cy="56" r="11" fill="#0EA5E9" />
              <text x="360" y="60" textAnchor="middle" fill="#090B0F" className="cp-svg-badge">1</text>
            </g>
            <g className="cp-cut-badge cp-badge-2">
              <circle cx="680" cy="56" r="11" fill="#0EA5E9" />
              <text x="680" y="60" textAnchor="middle" fill="#090B0F" className="cp-svg-badge">2</text>
            </g>
            <g className="cp-cut-badge cp-badge-3">
              <circle cx="72" cy="204" r="11" fill="#0EA5E9" />
              <text x="72" y="208" textAnchor="middle" fill="#090B0F" className="cp-svg-badge">3</text>
            </g>
          </g>
        )}

        {activeEngine === 'contour' && (
          <g className="cp-eng-contour">
            <rect x="44" y="34" width="962" height="352" fill="none" stroke="rgba(245,247,250,0.22)" strokeWidth="1.2" />
            {/* 互补曲线衣片/钣金异形件 */}
            <path
              className="cp-contour-piece cp-contour-a"
              d="M 76 74 C 154 46, 224 128, 306 72 L 344 198 C 254 234, 158 172, 76 218 Z"
            />
            <path
              className="cp-contour-piece cp-contour-b"
              d="M 314 78 C 392 132, 464 46, 542 82 L 578 206 C 492 174, 412 232, 350 198 Z"
            />
            <path
              className="cp-contour-piece cp-contour-c"
              d="M 76 238 C 168 196, 254 258, 344 218 L 368 352 C 266 378, 168 326, 76 364 Z"
            />
            {/* 带内孔的激光钣金异形件（内孔套料小圆件） */}
            <path
              className="cp-contour-piece cp-contour-d"
              d="M 594 64 L 844 64 L 892 138 L 892 346 L 604 346 L 566 230 Z"
            />
            <circle cx="732" cy="206" r="54" fill="#090B0F" stroke="rgba(245,247,250,0.45)" strokeWidth="1.3" />
            <circle className="cp-inner-nest" cx="732" cy="206" r="34" />
            <text x="732" y="210" textAnchor="middle" fill="#0EA5E9" className="cp-svg-mono-sm">
              内孔套料
            </text>
            {/* 激光沿共边轮廓行走路径与高亮激光头 */}
            <path
              className="cp-laser-trace"
              d="M 76 74 C 154 46, 224 128, 306 72 L 344 198 L 578 206 L 542 82 M 594 64 L 844 64 L 892 138 L 892 346 L 604 346"
              fill="none"
            />
            <rect x="908" y="64" width="84" height="282" fill="rgba(16,185,129,0.09)" stroke="#10B981" strokeWidth="1.4" strokeDasharray="5 3" />
            <text x="950" y="206" textAnchor="middle" fill="#10B981" className="cp-svg-mono-sm">
              余料
            </text>
          </g>
        )}

        {activeEngine === 'slitting' && (
          <g className="cp-eng-slitting">
            {/* 左侧母卷端面与展开大卷 */}
            <ellipse cx="102" cy="210" rx="34" ry="152" fill="rgba(14,165,233,0.07)" stroke="#0EA5E9" strokeWidth="1.4" />
            <ellipse cx="102" cy="210" rx="12" ry="52" fill="#090B0F" stroke="rgba(245,247,250,0.45)" strokeWidth="1.2" />
            <rect x="102" y="58" width="896" height="304" fill="none" stroke="rgba(245,247,250,0.22)" strokeWidth="1.2" />

            {/* 四条客户合卷条带 */}
            <g className="cp-slit-strips">
              <rect className="cp-slit-band cp-band-1" x="112" y="72" width="420" height="62" />
              <rect className="cp-slit-band cp-band-2" x="540" y="72" width="448" height="62" />
              <rect className="cp-slit-band cp-band-1" x="112" y="144" width="600" height="68" />
              <rect className="cp-slit-band cp-band-remnant" x="720" y="144" width="268" height="68" />
              <rect className="cp-slit-band cp-band-3" x="112" y="222" width="876" height="68" />
              <rect className="cp-slit-band cp-band-2" x="112" y="300" width="520" height="46" />
              <rect className="cp-slit-band cp-band-1" x="640" y="300" width="348" height="46" />
            </g>

            {/* 连续分切刀路光束 */}
            <line className="cp-slit-knife" x1="102" y1="139" x2="998" y2="139" />
            <line className="cp-slit-knife" x1="102" y1="217" x2="998" y2="217" />
            <line className="cp-slit-knife" x1="102" y1="295" x2="998" y2="295" />

            {/* 三把圆刀轮标示 */}
            <circle className="cp-slit-wheel" cx="310" cy="139" r="9" />
            <circle className="cp-slit-wheel" cx="310" cy="217" r="9" />
            <circle className="cp-slit-wheel" cx="310" cy="295" r="9" />

            <text x="152" y="108" fill="#F5F7FA" className="cp-svg-mono-sm">客户 A · 620mm</text>
            <text x="152" y="182" fill="#F5F7FA" className="cp-svg-mono-sm">客户 B · 680mm</text>
            <text x="854" y="182" textAnchor="middle" fill="#10B981" className="cp-svg-mono-sm">整条库存余卷</text>
            <text x="152" y="260" fill="#0EA5E9" className="cp-svg-mono-sm">客户 C · 连续合切零换刀</text>
          </g>
        )}
      </svg>
    </div>
  );
};

export interface FeatureMicroStageProps {
  id: FeatureBentoId;
}

export const FeatureMicroStage: React.FC<FeatureMicroStageProps> = ({ id }) => {
  switch (id) {
    case 'drag-guard':
      return (
        <svg viewBox="0 0 520 220" className="cp-bento-svg" aria-hidden="true">
          <rect x="52" y="42" width="160" height="136" fill="rgba(245,247,250,0.04)" stroke="rgba(245,247,250,0.35)" strokeWidth="1.2" />
          {/* 警戒线：触碰时闪烁 */}
          <line className="cp-guard-line" x1="224" y1="30" x2="224" y2="190" stroke="#EF4444" strokeWidth="1.5" strokeDasharray="4 3" />
          <text x="224" y="24" textAnchor="middle" fill="#EF4444" className="cp-svg-mono-sm">安全刀缝边界</text>
          {/* 被拖拽的零件：靠近撞线再自动弹回合法吸附位 */}
          <g className="cp-guard-moving-part">
            <rect x="260" y="42" width="176" height="136" fill="rgba(14,165,233,0.12)" stroke="#0EA5E9" strokeWidth="1.6" />
            <circle cx="348" cy="110" r="4" fill="#0EA5E9" />
            <path d="M 352 114 L 366 122 L 359 124 L 357 131 Z" fill="#F5F7FA" />
          </g>
        </svg>
      );

    case 'remnant-relay':
      return (
        <svg viewBox="0 0 380 220" className="cp-bento-svg" aria-hidden="true">
          {/* 左：旧批板材 */}
          <rect x="28" y="40" width="128" height="140" fill="none" stroke="rgba(245,247,250,0.22)" strokeWidth="1.2" />
          <rect x="34" y="46" width="66" height="128" fill="rgba(245,247,250,0.05)" stroke="rgba(245,247,250,0.3)" strokeWidth="1" />
          <rect x="104" y="46" width="46" height="128" fill="rgba(16,185,129,0.06)" stroke="#10B981" strokeDasharray="3 3" strokeWidth="1" />
          {/* 飞行轨迹 */}
          <path d="M 136 110 Q 190 54 246 110" fill="none" stroke="#10B981" strokeWidth="1.4" strokeDasharray="4 3" opacity="0.65" />
          {/* 飞翔的绿色余料 */}
          <rect className="cp-flying-remnant" x="104" y="46" width="46" height="128" fill="rgba(16,185,129,0.22)" stroke="#10B981" strokeWidth="1.8" />
          {/* 右：新批订单画布 */}
          <rect x="228" y="40" width="124" height="140" fill="none" stroke="rgba(16,185,129,0.4)" strokeWidth="1.2" />
          <rect x="282" y="46" width="64" height="62" fill="rgba(14,165,233,0.1)" stroke="#0EA5E9" strokeWidth="1.2" />
          <rect x="282" y="114" width="64" height="60" fill="rgba(14,165,233,0.1)" stroke="#0EA5E9" strokeWidth="1.2" />
        </svg>
      );

    case 'dual-track':
      return (
        <svg viewBox="0 0 380 220" className="cp-bento-svg" aria-hidden="true">
          {/* 上轨：实体在库卷 */}
          <rect x="28" y="46" width="114" height="48" fill="rgba(245,247,250,0.05)" stroke="rgba(245,247,250,0.4)" strokeWidth="1.2" />
          <text x="85" y="74" textAnchor="middle" fill="#F5F7FA" className="cp-svg-mono-sm">在库实卷</text>
          {/* 下轨：虚拟标准料 */}
          <rect x="28" y="126" width="114" height="48" fill="rgba(14,165,233,0.08)" stroke="#0EA5E9" strokeDasharray="4 3" strokeWidth="1.2" />
          <text x="85" y="154" textAnchor="middle" fill="#0EA5E9" className="cp-svg-mono-sm">虚拟标准卷</text>
          {/* 汇流线与脉冲粒子 */}
          <path d="M 142 70 L 214 110 M 142 150 L 214 110" fill="none" stroke="#0EA5E9" strokeWidth="1.5" />
          <circle className="cp-merge-dot-top" cx="142" cy="70" r="3.5" fill="#F5F7FA" />
          <circle className="cp-merge-dot-bot" cx="142" cy="150" r="3.5" fill="#0EA5E9" />
          {/* 汇合统一方案 */}
          <rect className="cp-merge-target" x="218" y="56" width="134" height="108" fill="rgba(14,165,233,0.12)" stroke="#0EA5E9" strokeWidth="1.6" />
          <line x1="218" y1="110" x2="352" y2="110" stroke="#0EA5E9" strokeWidth="1" opacity="0.55" />
          <text x="285" y="90" textAnchor="middle" fill="#F5F7FA" className="cp-svg-mono-sm">统一最优方案</text>
          <text x="285" y="136" textAnchor="middle" fill="#10B981" className="cp-svg-mono-sm">免建库可直出</text>
        </svg>
      );

    case 'cam-export':
      return (
        <svg viewBox="0 0 520 220" className="cp-bento-svg" aria-hidden="true">
          <g className="cp-export-stack">
            <g className="cp-sheet cp-sheet-4">
              <rect x="92" y="34" width="150" height="104" fill="#11141B" stroke="rgba(245,247,250,0.22)" strokeWidth="1.1" />
              <text x="110" y="58" fill="#94A3B8" className="cp-svg-mono-sm">A4 随工单</text>
            </g>
            <g className="cp-sheet cp-sheet-3">
              <rect x="150" y="50" width="150" height="104" fill="#11141B" stroke="rgba(245,247,250,0.34)" strokeWidth="1.2" />
              <text x="168" y="74" fill="#CBD5E1" className="cp-svg-mono-sm">NC G-CODE</text>
            </g>
            <g className="cp-sheet cp-sheet-2">
              <rect x="208" y="66" width="150" height="104" fill="#11141B" stroke="rgba(16,185,129,0.55)" strokeWidth="1.3" />
              <text x="226" y="90" fill="#6EE7B7" className="cp-svg-mono-sm">PLT 刀路文件</text>
            </g>
            <g className="cp-sheet cp-sheet-1">
              <rect x="266" y="82" width="164" height="104" fill="rgba(14,165,233,0.14)" stroke="#0EA5E9" strokeWidth="1.6" />
              <path d="M 284 114 L 348 114 L 348 164 L 284 164 Z M 358 114 L 412 114 L 412 164 L 358 164 Z" fill="none" stroke="rgba(245,247,250,0.45)" strokeWidth="1" />
              <text x="284" y="104" fill="#F5F7FA" className="cp-svg-mono">DXF 矢量总图</text>
            </g>
          </g>
        </svg>
      );
  }
};

export const IndustryEmblem: React.FC<{ id: IndustrySpectrumItem['id'] }> = ({ id }) => {
  switch (id) {
    case 'curtain':
      return (
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
          <path d="M3 4h18M5 4v16c2-1.4 3-1.4 5 0V4M14 4v16c2-1.4 3-1.4 5 0V4" />
        </svg>
      );
    case 'garment':
      return (
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
          <path d="M8.5 4 4 6.8l1.8 3.2 2.2-1.1V20h8V8.9l2.2 1.1L20 6.8 15.5 4a3.6 3.6 0 0 1-7 0Z" />
        </svg>
      );
    case 'board':
      return (
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
          <rect x="3.5" y="3.5" width="17" height="17" />
          <path d="M3.5 11.5h17M12.5 3.5v8M9.5 11.5v9" />
        </svg>
      );
    case 'film':
      return (
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
          <circle cx="8" cy="10" r="4.5" />
          <circle cx="8" cy="10" r="1.4" />
          <path d="M8 5.5h8a4.5 4.5 0 0 1 0 9M8 14.5h11.5l-1.6 4.5H6.4L8 14.5Z" />
        </svg>
      );
    case 'sheet-metal':
      return (
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
          <path d="M12 3v5M9.5 5.5h5M3.5 13h17v6.5h-17zM12 8v5M7.5 16.2h2.8M13.7 16.2h2.8" />
        </svg>
      );
  }
};
