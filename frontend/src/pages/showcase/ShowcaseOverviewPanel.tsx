import React, { useMemo } from 'react';
import { SHOWCASE_CASES } from '../../lib/model/showcase.js';
import { SegmentedControl, SegmentedOption } from '../../components/ui/MagpiePrimitives';
import { GarmentWidthPage } from '../GarmentWidthPage';
import { ShowcaseInspectionSandbox } from './ShowcaseInspectionSandbox';
import { ShowcaseKernelBenchmarkPanel } from './ShowcaseKernelBenchmarkPanel';
import { KERNEL_BENCHMARK_SUITES } from './kernelBenchmarkSuites';
import {
  CAP_GROUPS,
  CAP_GROUP_TITLES,
  CapabilityCategory,
  SCENARIO_DOMAINS,
  ShowcaseMainTab,
  getCaseMeta
} from './showcaseCaseMeta';
import {
  CaseInputSummary,
  VerificationRecord,
  matchesShowcaseCase
} from './showcaseEvaluation';
import { CaseThumbSvg } from './ShowcaseThumbnails';

interface ShowcaseOverviewPanelProps {
  mainTab: ShowcaseMainTab;
  onChangeMainTab: (next: ShowcaseMainTab) => void;
  capFilter: CapabilityCategory;
  onChangeCapFilter: (next: CapabilityCategory) => void;
  scenarioFilter: string;
  onChangeScenarioFilter: (next: string) => void;
  activeGroup: string;
  searchQuery: string;
  onChangeSearchQuery: (q: string) => void;
  viewStyle: 'list' | 'card';
  onChangeViewStyle: (next: 'list' | 'card') => void;
  caseInputSummaries: Record<string, CaseInputSummary>;
  verifications: Record<string, VerificationRecord>;
  smokeCases: any[];
  batchRunning: boolean;
  batchProgressText: string;
  onBatchVerify: (targetCases: any[]) => void;
  onCancelBatch: () => void;
  onCacheVerification: (caseId: string, record: VerificationRecord) => void;
  demoOnly?: boolean;
}

export const ShowcaseOverviewPanel: React.FC<ShowcaseOverviewPanelProps> = ({
  mainTab,
  onChangeMainTab,
  capFilter,
  onChangeCapFilter,
  scenarioFilter,
  onChangeScenarioFilter,
  activeGroup,
  searchQuery,
  onChangeSearchQuery,
  viewStyle,
  onChangeViewStyle,
  caseInputSummaries,
  verifications,
  smokeCases,
  batchRunning,
  batchProgressText,
  onBatchVerify,
  onCancelBatch,
  onCacheVerification,
  demoOnly = false
}) => {
  const filterOpts = {
    mainTab,
    capFilter,
    scenarioFilter,
    activeGroup,
    searchQuery
  };

  const visibleCases = useMemo(
    () => SHOWCASE_CASES.filter((c: any) => matchesShowcaseCase(c, filterOpts)),
    [mainTab, capFilter, scenarioFilter, activeGroup, searchQuery]
  );

  const verifiedList = Object.values(verifications);
  const verifiedPassCount = verifiedList.filter((v) => v.pass).length;

  const mainTabOptions: SegmentedOption<ShowcaseMainTab>[] = [
    {
      value: 'lab',
      label: '按算法能力',
      count: SHOWCASE_CASES.length,
      accent: 'indigo'
    },
    {
      value: 'benchmark',
      label: '内核性能',
      count: KERNEL_BENCHMARK_SUITES.length,
      accent: 'emerald'
    },
    {
      value: 'scenario',
      label: '按行业场景',
      count: SCENARIO_DOMAINS.length
    },
    {
      value: 'garment',
      label: '多门幅对比'
    },
    {
      value: 'inspection',
      label: '疵点记录',
      accent: 'emerald'
    }
  ];

  const capFilterOptions: { value: CapabilityCategory; label: string; count: number }[] = useMemo(
    () => [
      { value: 'all', label: '全部算例', count: SHOWCASE_CASES.length },
      {
        value: 'kernel-perf',
        label: '内核性能',
        count: SHOWCASE_CASES.filter((c: any) => getCaseMeta(c).capGroup === 'kernel-perf').length
      },
      {
        value: '2d-guillotine',
        label: '二维套裁与避疵',
        count: SHOWCASE_CASES.filter((c: any) => getCaseMeta(c).capGroup === '2d-guillotine').length
      },
      {
        value: '2d-contour',
        label: '异形与密排',
        count: SHOWCASE_CASES.filter((c: any) => getCaseMeta(c).capGroup === '2d-contour').length
      },
      {
        value: '2d-marker',
        label: '服装齐套缩短',
        count: SHOWCASE_CASES.filter((c: any) => getCaseMeta(c).capGroup === '2d-marker').length
      },
      {
        value: '1d-slitting',
        label: '一维分切搭切',
        count: SHOWCASE_CASES.filter((c: any) => getCaseMeta(c).capGroup === '1d-slitting').length
      },
      {
        value: 'boundary',
        label: '边界对照',
        count: SHOWCASE_CASES.filter((c: any) => getCaseMeta(c).capGroup === 'boundary').length
      }
    ],
    []
  );

  const scenarioFilterOptions: { value: string; label: string; count: number }[] = useMemo(
    () => [
      { value: 'all', label: '全部场景', count: SHOWCASE_CASES.length },
      ...SCENARIO_DOMAINS.map((d) => ({
        value: d.id,
        label: d.title,
        count: SHOWCASE_CASES.filter((c: any) => d.groups.includes(c.group)).length
      }))
    ],
    []
  );

  const renderCaseItem = (c: any) => {
    const meta = getCaseMeta(c);
    const sum = caseInputSummaries[c.id];
    const ver = verifications[c.id];
    const isHidden = !matchesShowcaseCase(c, filterOpts);

    if (viewStyle === 'list') {
      return (
        <a
          key={c.id}
          className="mp-sc-list-row"
          data-case={c.id}
          href={`#/showcase/${encodeURIComponent(c.id)}`}
          hidden={isHidden}
        >
          <CaseThumbSvg kind={meta.thumb} />
          <div className="mp-sc-list-main">
            <b>{c.name}</b>
            <p>{c.note}</p>
          </div>
          <span className="mp-cc3-feature">{meta.featureTag}</span>
          <span className="mp-sc-list-spec num">{sum?.specText}</span>
          <div className="mp-sc-list-tail num">
            <span className="mp-sc-list-pieces">{sum?.pieceSummary}</span>
            {ver ? (
              <span className={`mp-lab-ver-badge num ${ver.pass ? 'ok' : 'warn'}`}>
                {ver.badgeText}
              </span>
            ) : (
              <span className="mp-clr-arrow" aria-hidden="true">
                →
              </span>
            )}
          </div>
        </a>
      );
    }

    return (
      <a
        key={c.id}
        className="mp-sc-gallery-card"
        data-case={c.id}
        href={`#/showcase/${encodeURIComponent(c.id)}`}
        hidden={isHidden}
      >
        <div className="mp-sc-card-preview">
          <CaseThumbSvg kind={meta.thumb} variant="gallery" />
          <div className="mp-sc-card-badges">
            {ver && (
              <span className={`mp-lab-ver-badge num ${ver.pass ? 'ok' : 'warn'}`}>
                {ver.badgeText}
              </span>
            )}
            <span className="mp-cc3-feature">{meta.featureTag}</span>
          </div>
        </div>

        <div className="mp-sc-card-body">
          <div className="mp-sc-card-title-row">
            <b>{c.name}</b>
            <span className="mp-clr-arrow" aria-hidden="true">
              →
            </span>
          </div>
          <p className="mp-sc-card-note">{c.note}</p>
        </div>

        <div className="mp-sc-card-foot num">
          <span>{sum?.specText}</span>
          <span>{sum?.pieceSummary}</span>
        </div>
      </a>
    );
  };

  const resetFilters = () => {
    onChangeSearchQuery('');
    onChangeCapFilter('all');
    onChangeScenarioFilter('all');
  };

  return (
    <div className="react-page page-host mp-showcase-page">
      <div className="mp-sc-topbar mp-sc-header-v2">
        <div className="mp-sc-brand-title">
          <h1>能力展示</h1>
          <span className="mp-sc-sub num">
            {SHOWCASE_CASES.length} 算例 · 零扣库存
          </span>
        </div>

        <SegmentedControl
          options={mainTabOptions}
          value={mainTab}
          onChange={onChangeMainTab}
          ariaLabel="切换算法能力、行业场景、多门幅对比与疵点记录"
        />

        <span className="sp" />

        {(mainTab === 'lab' || mainTab === 'scenario') && (
          <div className="mp-sc-quick-actions">
            <div className="mp-search-wrap">
              <span className="mp-search-ico" aria-hidden="true">
                <svg viewBox="0 0 16 16" width="14" height="14">
                  <circle
                    cx="7.2"
                    cy="7.2"
                    r="4.6"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.4"
                  />
                  <path
                    d="m10.8 10.8 2.8 2.8"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.4"
                    strokeLinecap="round"
                  />
                </svg>
              </span>
              <input
                className="mp-search-input mp-sc-top-search"
                id="case-search"
                type="search"
                aria-label="查找用例"
                placeholder="搜算例、工艺或行业"
                value={searchQuery}
                onChange={(e) => onChangeSearchQuery(e.target.value)}
              />
            </div>

            {verifiedList.length > 0 && (
              <span className="mp-verify-summary num">
                已检 {verifiedList.length} · 通过 <b>{verifiedPassCount}</b>
              </span>
            )}

            {batchRunning ? (
              <button type="button" className="btn sm" onClick={onCancelBatch}>
                停止快检 ({batchProgressText})
              </button>
            ) : (
              <button
                type="button"
                className="mp-ghost-btn"
                onClick={() => onBatchVerify(smokeCases)}
                title="自动依次检验核心基准算例并回填实测利用率"
              >
                一键快检 ({smokeCases.length})
              </button>
            )}
          </div>
        )}
      </div>

      {mainTab === 'benchmark' ? (
        <ShowcaseKernelBenchmarkPanel
          verifications={verifications}
          onCacheVerification={onCacheVerification}
        />
      ) : mainTab === 'garment' ? (
        <div className="mp-sc-garment-host">
          <GarmentWidthPage embedded demoOnly={demoOnly} />
        </div>
      ) : mainTab === 'inspection' ? (
        <ShowcaseInspectionSandbox />
      ) : (
        <div className="mp-page-shell mp-sc-overview-shell">
          <div className="mp-sc-filter-bar" id="case-tabs">
            <div
              className="mp-sc-pill-bar"
              role="tablist"
              aria-label={mainTab === 'lab' ? '按算法能力筛选' : '按行业场景筛选'}
            >
              {(mainTab === 'lab' ? capFilterOptions : scenarioFilterOptions).map((opt) => {
                const selected =
                  mainTab === 'lab'
                    ? capFilter === opt.value
                    : scenarioFilter === opt.value;
                return (
                  <button
                    key={opt.value}
                    type="button"
                    role="tab"
                    aria-selected={selected}
                    className={`mp-sc-pill ${selected ? 'is-active' : ''}`}
                    onClick={() =>
                      mainTab === 'lab'
                        ? onChangeCapFilter(opt.value as CapabilityCategory)
                        : onChangeScenarioFilter(opt.value)
                    }
                  >
                    <span>{opt.label}</span>
                    <span className="mp-sc-pill-cnt num">{opt.count}</span>
                  </button>
                );
              })}
            </div>

            <div className="mp-sc-filter-right">
              <span className="mp-toolbar-count num">
                {visibleCases.length} / {SHOWCASE_CASES.length}
              </span>
              <div className="mp-sc-view-toggle" role="group" aria-label="切换画廊或清单视图">
                <button
                  type="button"
                  className={viewStyle === 'card' ? 'is-active' : ''}
                  aria-pressed={viewStyle === 'card'}
                  title="CAD 蓝图画廊"
                  onClick={() => onChangeViewStyle('card')}
                >
                  <svg viewBox="0 0 16 16" width="13" height="13" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
                    <rect x="2.2" y="2.2" width="4.8" height="4.8" rx="1" />
                    <rect x="9" y="2.2" width="4.8" height="4.8" rx="1" />
                    <rect x="2.2" y="9" width="4.8" height="4.8" rx="1" />
                    <rect x="9" y="9" width="4.8" height="4.8" rx="1" />
                  </svg>
                  <span>画廊</span>
                </button>
                <button
                  type="button"
                  className={viewStyle === 'list' ? 'is-active' : ''}
                  aria-pressed={viewStyle === 'list'}
                  title="全宽对比清单"
                  onClick={() => onChangeViewStyle('list')}
                >
                  <svg viewBox="0 0 16 16" width="13" height="13" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" aria-hidden="true">
                    <path d="M2.5 4h11M2.5 8h11M2.5 12h11" />
                  </svg>
                  <span>清单</span>
                </button>
              </div>
            </div>
          </div>

          <div id="case-catalogue" className="mp-sc-sections-stack">
            {visibleCases.length === 0 ? (
              <div className="mp-sc-empty">
                <strong>未找到匹配的算例</strong>
                <p>当前筛选条件或关键词没有命中算例，可清空后查看全部 {SHOWCASE_CASES.length} 项。</p>
                <button type="button" className="btn sm" onClick={resetFilters}>
                  重置筛选条件
                </button>
              </div>
            ) : mainTab === 'lab' ? (
              CAP_GROUPS.map((cg, gIdx) => {
                const groupCases = SHOWCASE_CASES.filter(
                  (c: any) => getCaseMeta(c).capGroup === cg
                );
                const visibleInGroup = groupCases.filter((c: any) =>
                  matchesShowcaseCase(c, filterOpts)
                ).length;
                const [title, tagsText] = CAP_GROUP_TITLES[cg];
                return (
                  <section
                    key={cg}
                    data-case-group={cg}
                    hidden={visibleInGroup === 0}
                    className="mp-sc-section"
                  >
                    <header className="mp-sc-section-head">
                      <span className="mp-scene-index num">0{gIdx + 1}</span>
                      <div className="mp-scene-title-wrap">
                        <h3>{title}</h3>
                        <span className="mp-scene-sub">{tagsText}</span>
                      </div>
                      <span className="mp-scene-count num">{visibleInGroup} 项</span>
                    </header>
                    <div
                      className={
                        viewStyle === 'card' ? 'mp-sc-gallery-grid' : 'mp-sc-list-table'
                      }
                    >
                      {groupCases.map((c: any) => renderCaseItem(c))}
                    </div>
                  </section>
                );
              })
            ) : (
              SCENARIO_DOMAINS.map((dom, gIdx) => {
                const domCases = SHOWCASE_CASES.filter((c: any) =>
                  dom.groups.includes(c.group)
                );
                const visibleInDom = domCases.filter((c: any) =>
                  matchesShowcaseCase(c, filterOpts)
                ).length;
                return (
                  <section
                    key={dom.id}
                    data-case-group={dom.id}
                    hidden={visibleInDom === 0}
                    className="mp-sc-section"
                  >
                    <header className="mp-sc-section-head">
                      <span className="mp-scene-index num">0{gIdx + 1}</span>
                      <div className="mp-scene-title-wrap">
                        <h3>{dom.title}</h3>
                        <span className="mp-scene-sub">{dom.tags.join(' · ')}</span>
                      </div>
                      <span className="mp-scene-count num">{visibleInDom} 项</span>
                    </header>
                    <div
                      className={
                        viewStyle === 'card' ? 'mp-sc-gallery-grid' : 'mp-sc-list-table'
                      }
                    >
                      {domCases.map((c: any) => renderCaseItem(c))}
                    </div>
                  </section>
                );
              })
            )}
          </div>
        </div>
      )}
    </div>
  );
};
