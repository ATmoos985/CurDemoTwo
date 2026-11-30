import React, { useCallback, useEffect, useState } from 'react';
import { fmtN } from '../lib/core/util.js';
import { SHOWCASE_CASES } from '../lib/model/showcase.js';
import { useStudioSettingsStore } from '../store/selectors';
import { applyThemeToDocument } from '../store/studioSettings';
import { AuthSession, LOCAL_FALLBACK_SESSION, roleDisplayName } from '../utils/authClient';
import { isDemoShowcaseSession } from '../utils/rbacPermissions';
import {
  OverviewHealthInput,
  OverviewSummaryData,
  buildOverviewFromRawSources,
  getReconciliationDisplay,
  loadOverviewDashboardData
} from './overview/overviewDashboardUtils';
import { CutPlanBrandShowcase } from './overview/CutPlanBrandShowcase';
import { OverviewTodoSection } from './overview/OverviewTodoSection';
import '../styles/theme-overview.css';
import '../styles/theme-brand-showcase.css';

export interface OverviewDashboardPageProps {
  auth?: AuthSession;
  health?: OverviewHealthInput;
  initialSummary?: OverviewSummaryData | null;
  initialViewMode?: 'brand' | 'dashboard';
  onRefreshHealth?: () => void;
}

const EMPTY_SUMMARY = buildOverviewFromRawSources({});

export const OverviewDashboardPage: React.FC<OverviewDashboardPageProps> = ({
  auth = LOCAL_FALLBACK_SESSION,
  health,
  initialSummary = null,
  initialViewMode,
  onRefreshHealth
}) => {
  const { settings, updateStudioSettings } = useStudioSettingsStore();
  const isDemoMode = isDemoShowcaseSession(auth);
  const [viewMode, setViewMode] = useState<'brand' | 'dashboard'>(() => {
    if (isDemoMode) return 'brand';
    if (initialViewMode) return initialViewMode;
    return initialSummary ? 'dashboard' : 'brand';
  });
  const [data, setData] = useState<OverviewSummaryData>(() => initialSummary || EMPTY_SUMMARY);
  const [loading, setLoading] = useState<boolean>(!initialSummary);

  const loadSummary = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true);
      try {
        const next = await loadOverviewDashboardData({ signal, healthProp: health });
        if (!signal?.aborted) {
          setData(next);
        }
      } catch (err: any) {
        if (err?.name !== 'AbortError') {
          // loadOverviewDashboardData 内部已做降级兜底；此处保证不抛出未捕获异常
        }
      } finally {
        if (!signal?.aborted) {
          setLoading(false);
        }
      }
    },
    [health]
  );

  useEffect(() => {
    if (isDemoMode && viewMode !== 'brand') {
      setViewMode('brand');
    }
  }, [isDemoMode, viewMode]);

  useEffect(() => {
    if (initialSummary || isDemoMode || viewMode !== 'dashboard') return;
    const ctrl = new AbortController();
    loadSummary(ctrl.signal);
    return () => ctrl.abort();
  }, [initialSummary, isDemoMode, viewMode, loadSummary]);

  const toggleTheme = () => {
    const nextTheme = settings.theme === 'dark' ? 'light' : 'dark';
    updateStudioSettings({ ...settings, theme: nextTheme });
    applyThemeToDocument(nextTheme);
  };

  const handleManualRefresh = () => {
    onRefreshHealth?.();
    loadSummary();
  };

  const effectiveViewMode = isDemoMode ? 'brand' : viewMode;
  const engineReady = health ? health.ok : data.kpis.engineOk;
  if (effectiveViewMode === 'brand') {
    return (
      <CutPlanBrandShowcase
        demoOnly={isDemoMode}
        engineReady={engineReady}
        theme={settings.theme === 'dark' ? 'dark' : 'light'}
        totalCaseCount={SHOWCASE_CASES.length}
        onToggleTheme={toggleTheme}
        onSwitchToDashboard={isDemoMode ? undefined : () => setViewMode('dashboard')}
      />
    );
  }

  const { kpis, workflowCounts } = data;
  const reconView = getReconciliationDisplay(kpis.reconciliationStatus);
  const engineCount = health?.engineCount ?? kpis.engineCount;
  const workers = health?.workers ?? kpis.workersCount;

  // 根据真实待办动态选出当下唯一最推荐推进步骤，消除 4 张流程卡主按钮并排竞争
  const recommendedStep: 1 | 2 | 3 | 4 =
    workflowCounts.openOrders > 0 || workflowCounts.pendingDrafts > 0
      ? 2
      : workflowCounts.deliverableSchemes > 0
      ? 3
      : workflowCounts.costReportCount > 0 || kpis.reconciliationStatus === 'MISMATCH'
      ? 4
      : 1;
  const step2OnlyDrafts = workflowCounts.openOrders === 0 && workflowCounts.pendingDrafts > 0;
  const staggerStyle = (index: number, highlight = false): React.CSSProperties =>
    ({
      '--cp-i': index,
      ...(highlight
        ? {
            borderColor: 'var(--cp-accent-border, var(--cp-accent))',
            boxShadow:
              '0 2px 10px color-mix(in srgb, var(--cp-accent) 12%, transparent), 0 0 0 1px var(--cp-accent-border, var(--cp-accent))'
          }
        : {})
    }) as React.CSSProperties;

  return (
    <div className="react-page cp-ov-page" data-testid="overview-dashboard-page">
      <header className="cp-ov-header">
        <div className="cp-ov-title-group">
          <h1>CutPlan 总览大屏</h1>
          <span className="cp-ov-subtitle">
            {auth.displayName || '本机免登'}（{roleDisplayName(auth.role)}）· 实时产线与排产态势总览
          </span>
        </div>

        <div className="cp-ov-status-bar">
          <span className={`cp-ov-pill num ${engineReady ? 'is-ok' : 'is-warn'}`}>
            <span className={`dot ${engineReady ? 'ok' : 'warn'}`} aria-hidden="true" />
            <span>
              {engineReady ? '引擎就绪' : '引擎连接中'}
              {engineCount > 0 ? ` · ${engineCount} 引擎` : ''}
              {workers ? ` · ${workers} 并发` : ''}
            </span>
          </span>

          <a
            className={`cp-ov-pill num ${
              reconView.tone === 'ok' ? 'is-ok' : reconView.tone === 'err' ? 'is-err' : ''
            }`}
            href="#/reconciliation"
            title="查看库存不可变流水与账实核对"
          >
            <span>账实：{reconView.label}</span>
          </a>

          <button
            type="button"
            className="cp-ov-pill cp-ov-pill-btn"
            onClick={toggleTheme}
            title="切换浅色桌面 / 暗色车间主题"
          >
            {settings.theme === 'dark' ? '☀ 浅色桌面' : '☾ 暗色车间'}
          </button>

          <a className="cp-ov-pill cp-ov-pill-btn" href="#/ai-hub">
            AI 协作中心
          </a>

          <button
            type="button"
            className="cp-ov-pill cp-ov-pill-btn"
            data-testid="overview-switch-brand-btn"
            onClick={() => setViewMode('brand')}
          >
            产品全景
          </button>

          <button
            type="button"
            className="cp-ov-pill cp-ov-pill-btn"
            onClick={handleManualRefresh}
            disabled={loading}
          >
            {loading ? '刷新中…' : '刷新数据'}
          </button>
        </div>
      </header>

      {data.partialWarnings.length > 0 && (
        <div className="cp-ov-partial-warn" role="status">
          <span>部分只读统计处于降级模式：{data.partialWarnings.join('、')}，其余真值数据已正常展示。</span>
          <button type="button" className="btn sm" onClick={handleManualRefresh}>
            重试汇总
          </button>
        </div>
      )}

      {/* 第一层：5 张真值 KPI 驾驶舱卡 */}
      <section className="cp-ov-kpi-grid" aria-label="生产核心真值指标">
        <a
          href="#/demand-library"
          className={`cp-ov-kpi-card cp-stagger-item ${kpis.urgentOrderCount > 0 ? 'tone-warn' : 'tone-accent'}`}
          style={staggerStyle(0)}
          data-testid="ov-kpi-orders"
        >
          <div className="cp-ov-kpi-head">
            <span className="cp-ov-kpi-label">待排订单</span>
            <span className={`tag ${kpis.urgentOrderCount > 0 ? 'warn' : 'kind'}`}>
              {kpis.urgentOrderCount > 0 ? `加急 ${kpis.urgentOrderCount} 单` : '正常排产'}
            </span>
          </div>
          <div className="cp-ov-kpi-val num">{fmtN(kpis.openOrderCount)} 单</div>
          <div className="cp-ov-kpi-sub num">
            待排 {fmtN(kpis.openPieceCount)} 件(卷) · 加急/高优 {fmtN(kpis.urgentOrderCount)} 单
          </div>
        </a>

        <a
          href="#/inventory"
          className={`cp-ov-kpi-card cp-stagger-item ${kpis.inventoryIsEmpty ? 'tone-ok' : 'tone-accent'}`}
          style={staggerStyle(1)}
          data-testid="ov-kpi-materials"
        >
          <div className="cp-ov-kpi-head">
            <span className="cp-ov-kpi-label">可用材料池</span>
            <span className={`tag ${kpis.inventoryIsEmpty ? 'ok' : kpis.pendingRollCount > 0 ? 'warn' : 'ok'}`}>
              {kpis.inventoryIsEmpty
                ? '免建库直排'
                : kpis.pendingRollCount > 0
                ? `${kpis.pendingRollCount} 卷待检`
                : '在库就绪'}
            </span>
          </div>
          <div className="cp-ov-kpi-val num">
            {kpis.inventoryIsEmpty ? '0 卷（虚拟可用）' : `${fmtN(kpis.passedRollCount)} 卷母卷`}
          </div>
          <div
            className="cp-ov-kpi-sub num"
            title={
              kpis.inventoryIsEmpty
                ? '可直接用虚拟新母卷排料，无需先建库存'
                : undefined
            }
          >
            {kpis.inventoryIsEmpty
              ? '可直接用虚拟新母卷排料，无需先建库存'
              : `余 ${fmtN(kpis.passedRollRemainingM, 1)} m · ${fmtN(kpis.availableRemnantCount)} 块料头 (${fmtN(
                  kpis.availableRemnantAreaM2,
                  2
                )} m²)`}
          </div>
        </a>

        <a
          href="#/workbench?openDrafts=1"
          className={`cp-ov-kpi-card cp-stagger-item ${kpis.pendingDraftCount > 0 ? 'tone-warn' : ''}`}
          style={staggerStyle(2)}
          data-testid="ov-kpi-drafts"
        >
          <div className="cp-ov-kpi-head">
            <span className="cp-ov-kpi-label">AI 待确认草案</span>
            <span className={`tag ${kpis.pendingDraftCount > 0 ? 'warn' : ''}`}>
              {kpis.pendingDraftCount > 0 ? '待人工审核' : '已清零'}
            </span>
          </div>
          <div className={`cp-ov-kpi-val num ${kpis.pendingDraftCount > 0 ? 'is-warn' : ''}`}>
            {fmtN(kpis.pendingDraftCount)} 份待审
          </div>
          <div className="cp-ov-kpi-sub num">
            含 {fmtN(kpis.draftNeedsReviewCount)} 份库存/风险需复核 · 零自动扣库
          </div>
        </a>

        <a
          href="#/cost-analytics"
          className="cp-ov-kpi-card cp-stagger-item tone-ok"
          style={staggerStyle(3)}
          data-testid="ov-kpi-utilization"
        >
          <div className="cp-ov-kpi-head">
            <span className="cp-ov-kpi-label">方案平均利用率 & 回收余料</span>
            <span className="tag ok">
              {kpis.hasPostedReports ? `实绩 ${kpis.postedReportCount} 笔` : '预览/方案口径'}
            </span>
          </div>
          <div className={`cp-ov-kpi-val num ${kpis.avgUtilizationPct !== null ? 'is-ok' : ''}`}>
            {kpis.avgUtilizationPct !== null ? `${fmtN(kpis.avgUtilizationPct, 1)}%` : '暂无已确认方案'}
          </div>
          <div className="cp-ov-kpi-sub num" title={kpis.utilizationBasisLabel}>
            {kpis.utilizationBasisLabel} ·{' '}
            {kpis.hasPostedReports && kpis.recoveredRemnantAreaM2 !== null
              ? `回收余料 ${fmtN(kpis.recoveredRemnantAreaM2, 2)} m²`
              : '暂无已过账实切'}
          </div>
        </a>

        <a
          href="#/reconciliation"
          className={`cp-ov-kpi-card cp-stagger-item ${
            reconView.tone === 'ok' ? 'tone-ok' : reconView.tone === 'err' ? 'tone-err' : ''
          }`}
          style={staggerStyle(4)}
          data-testid="ov-kpi-reconciliation"
        >
          <div className="cp-ov-kpi-head">
            <span className="cp-ov-kpi-label">账实对账与引擎健康</span>
            <span className={`tag ${reconView.tone === 'ok' ? 'ok' : reconView.tone === 'err' ? 'err' : ''}`}>
              {engineReady ? '系统 UP' : '连接中'}
            </span>
          </div>
          <div
            className={`cp-ov-kpi-val ${
              reconView.tone === 'ok' ? 'is-ok' : reconView.tone === 'err' ? 'is-err' : ''
            }`}
          >
            {reconView.label}
          </div>
          <div className="cp-ov-kpi-sub num">
            账本 v{fmtN(kpis.ledgerRevision)} · 引擎 {fmtN(engineCount)} 可用
          </div>
        </a>
      </section>

      {/* 第二层：从 0 到 1 生产主流程 4 步横向引导卡 */}
      <section aria-label="从 0 到 1 生产主流程">
        <div className="cp-ov-section-head">
          <h2>从 0 到 1 生产主流程</h2>
          <span className="cp-ov-section-hint">
            已按实时待办智能高亮当前推荐步骤 · 支持零库存直接排料导出
          </span>
        </div>

        <div className="cp-ov-flow-grid">
          <article
            className="cp-ov-flow-card cp-stagger-item"
            style={staggerStyle(0, recommendedStep === 1)}
            data-recommended={recommendedStep === 1 ? '1' : undefined}
          >
            <div className="cp-ov-flow-top">
              <span className="cp-ov-flow-step">
                <span className="cp-ov-flow-num">1</span>
                STEP 1 · 建需求 / 导单
              </span>
              <span className="tag kind num">待排 {fmtN(workflowCounts.openOrders)} 单</span>
            </div>
            <h3 className="cp-ov-flow-title">录入订单或导入图纸</h3>
            <p className="cp-ov-flow-desc">
              支持 Excel / CSV / DXF 拖拽导单，或直接套用标准纸样模板快速建单。
            </p>
            <div className="cp-ov-flow-foot">
              <a className="cp-ov-flow-link" href="#/demand-library">
                查看待排订单 →
              </a>
              <a
                className={recommendedStep === 1 ? 'btn sm pri cp-cta-guide' : 'btn sm'}
                href="#/demands"
              >
                ＋ 新建 / 导入订单
              </a>
            </div>
          </article>

          <article
            className="cp-ov-flow-card cp-stagger-item"
            style={staggerStyle(1, recommendedStep === 2)}
            data-recommended={recommendedStep === 2 ? '1' : undefined}
          >
            <div className="cp-ov-flow-top">
              <span className="cp-ov-flow-step">
                <span className="cp-ov-flow-num">2</span>
                STEP 2 · 选料排产
              </span>
              <span className={`tag num ${workflowCounts.pendingDrafts > 0 ? 'warn' : ''}`}>
                待审草案 {fmtN(workflowCounts.pendingDrafts)}
              </span>
            </div>
            <h3 className="cp-ov-flow-title">2D 搭切 / 1D 分切求解</h3>
            <p className="cp-ov-flow-desc">
              默认可用虚拟新母卷秒排；启用实卷时支持按缸号匹配与疵点安全避让。
            </p>
            <div className="cp-ov-flow-foot">
              <a className="cp-ov-flow-link" href="#/slitting">
                一维分切 →
              </a>
              <a
                className={recommendedStep === 2 ? 'btn sm pri cp-cta-guide' : 'btn sm'}
                href={step2OnlyDrafts ? '#/workbench?openDrafts=1' : '#/workbench'}
              >
                {step2OnlyDrafts ? '审核待确认草案' : '进入搭切工作台'}
              </a>
            </div>
          </article>

          <article
            className="cp-ov-flow-card cp-stagger-item"
            style={staggerStyle(2, recommendedStep === 3)}
            data-recommended={recommendedStep === 3 ? '1' : undefined}
          >
            <div className="cp-ov-flow-top">
              <span className="cp-ov-flow-step">
                <span className="cp-ov-flow-num">3</span>
                STEP 3 · 确认落库 / 导出机台
              </span>
              <span className="tag run num">待交付 {fmtN(workflowCounts.deliverableSchemes)} 单</span>
            </div>
            <h3 className="cp-ov-flow-title">下发机台切割与派工单</h3>
            <p className="cp-ov-flow-desc">
              虚拟卷方案亦可直接导出 DXF / G-Code / 分切配方与 A4 车间随工单。
            </p>
            <div className="cp-ov-flow-foot">
              <span className="cp-ov-section-hint">免绑实卷可导出</span>
              <a
                className={recommendedStep === 3 ? 'btn sm pri cp-cta-guide' : 'btn sm'}
                href="#/results"
              >
                打开方案与工单
              </a>
            </div>
          </article>

          <article
            className="cp-ov-flow-card cp-stagger-item"
            style={staggerStyle(3, recommendedStep === 4)}
            data-recommended={recommendedStep === 4 ? '1' : undefined}
          >
            <div className="cp-ov-flow-top">
              <span className="cp-ov-flow-step">
                <span className="cp-ov-flow-num">4</span>
                STEP 4 · 报工复检 / 看成本
              </span>
              <span className="tag ok num">实绩 {fmtN(workflowCounts.costReportCount)} 笔</span>
            </div>
            <h3 className="cp-ov-flow-title">完工核销与成本对账</h3>
            <p className="cp-ov-flow-desc">
              按需完成母卷消耗记账、裁后复检判废补片、余料回收入账与成本核算。
            </p>
            <div className="cp-ov-flow-foot">
              <a className="cp-ov-flow-link" href="#/reconciliation">
                复检与对账 →
              </a>
              <a
                className={recommendedStep === 4 ? 'btn sm pri cp-cta-guide' : 'btn sm'}
                href={kpis.reconciliationStatus === 'MISMATCH' ? '#/reconciliation' : '#/cost-analytics'}
              >
                {kpis.reconciliationStatus === 'MISMATCH' ? '核对账实差异' : '成本与备料分析'}
              </a>
            </div>
          </article>
        </div>
      </section>

      {/* 第三层：左栏 3 态待办 + 右栏快捷卡 */}
      <OverviewTodoSection data={data} loading={loading} />
    </div>
  );
};
