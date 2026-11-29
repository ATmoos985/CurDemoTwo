import React, { RefObject } from 'react';
import type {
  CanvasMode2D,
  MultiMaterialRunSummary,
  SavedScheme2D,
  Scenario1DType,
  Scenario2DType,
  SlittingBatchRegularizationMode,
  SlittingOrderLine,
  SlittingSchemeRun,
  StrategyJobRun
} from '../../store/studioTypes';
import { SlittingProfile, SlittingWidthMode, StudioSettings } from '../../store/studioSettings';
import { fmtN } from '../../lib/core/util.js';
import {
  ConstraintPackId,
  LastConfirmSummary,
  OverviewStats,
  SCENARIOS_2D,
  SolverStrategyDef,
  WORKBENCH_CONSTRAINT_PACKS
} from './workbenchTypes';
import { openEngineSettings } from './workbenchUtils';
import { CollapseRightIcon } from '../../components/ui/LayoutIcons';
import { RoleGuardedButton } from '../../components/RoleGuardedAction';
import type { AuthSession } from '../../utils/authClient';
import { SlittingConfigCard } from './SlittingConfigCard';
import { MultiMaterialRightSection } from './MultiMaterialRightSection';
import {
  describeBatchRegularizationBadge,
  describeSlittingFastPreviewStatus,
  formatBatchRegularizationUtilizationNote,
  formatSlittingEngineShortLabel
} from './slittingBatchRegUtils';

export interface WorkbenchRightPanelProps {
  auth?: AuthSession | null;
  rightPaneRef: RefObject<HTMLElement | null>;
  collapsed?: boolean;
  onCollapse?: () => void;
  is2D: boolean;
  schemes2D: SavedScheme2D[];
  activeScheme2D: SavedScheme2D | null;
  activeScheme1D: SlittingSchemeRun | null;
  setActiveScheme2D: (id: string) => void;
  strategyRuns2D: StrategyJobRun[];
  runningSolve: boolean;
  solveElapsedMs: number;
  confirmingScheme: boolean;
  validatingLayout: boolean;
  lastConfirmSummary: LastConfirmSummary | null;
  onContinueAfterConfirm: () => void;
  onValidateAndRebuildLayout: () => void;
  onConfirmSelectedScheme2D: () => void;
  onConfirmSelectedScheme1D: () => void;
  onQuickExportCam: (kind: 'dxf' | 'nc') => void;
  onExportMultiMaterialCsv?: () => void;
  onGenerateMultiMaterialDrafts?: () => void;
  generatingMultiMaterialDrafts?: boolean;
  activeDraftBlockedReason?: string | null;
  onStopSolve: () => void;
  onRunSolve2D: () => void;
  onRunSolve1D: () => void;

  // Scenario & display
  canvasMode: CanvasMode2D;
  multiPreferRemnants?: boolean;
  multiMaxRemnants?: number;
  multiCandidateRollCount?: number;
  multiMaterialSummary?: MultiMaterialRunSummary | null;
  scenario2D: Scenario2DType;
  setScenario2D: (sc: Scenario2DType) => void;
  scenario1D: Scenario1DType;
  setScenario1D: (sc: Scenario1DType) => void;
  overviewStats: OverviewStats;
  effectiveRollWidthMm: number;
  activeAlgos: SolverStrategyDef[];

  // 1D config
  slitMaterialMode: 'VIRTUAL_ROLL' | 'STOCK_ROLL';
  slitProfile: SlittingProfile;
  slitWidthMode: SlittingWidthMode;
  slitMotherWidthMm: number;
  slitLeftTrimMm: number;
  slitRightTrimMm: number;
  slitMinWidthMm: number;
  slitMaxWidthMm: number;
  slitWidthStepMm: number;
  slitOverCap: number;
  slitMaxKnives: number;
  slitMinBladeSpacingMm: number;
  slitKerfMm: number;
  slitForbiddenNarrowEdgeMinMm: number;
  slitForbiddenNarrowEdgeMaxMm: number;
  slitBatchRegularizationMode: SlittingBatchRegularizationMode;
  slitMinRepetitionsPerPattern: number;
  slitMaxExtraRolls: number;
  slitOrders: SlittingOrderLine[];
  slitFixedLengthMm: number;
  currentRoll1D: any;
  setSlitSpec: (spec: Record<string, any>) => void;
  settings: StudioSettings;
  updateStudioSettings: (next: StudioSettings) => void;
  /** 当前激活 2D 已确认方案的报工与复检实绩摘要（仅存在报工时传入）。 */
  activeSchemeExecutionSummary?: {
    reportCount: number;
    netQualifiedCount: number;
    reinspectedCount: number;
    rejectedTotalCount: number;
  } | null;
}

export const WorkbenchRightPanel: React.FC<WorkbenchRightPanelProps> = ({
  auth,
  rightPaneRef,
  collapsed = false,
  onCollapse,
  is2D,
  schemes2D,
  activeScheme2D,
  activeScheme1D,
  setActiveScheme2D,
  strategyRuns2D,
  runningSolve,
  solveElapsedMs,
  confirmingScheme,
  validatingLayout,
  lastConfirmSummary,
  onContinueAfterConfirm,
  onValidateAndRebuildLayout,
  onConfirmSelectedScheme2D,
  onConfirmSelectedScheme1D,
  onQuickExportCam,
  onExportMultiMaterialCsv,
  onGenerateMultiMaterialDrafts,
  generatingMultiMaterialDrafts = false,
  activeDraftBlockedReason = null,
  onStopSolve,
  onRunSolve2D,
  onRunSolve1D,
  canvasMode,
  multiPreferRemnants = true,
  multiMaxRemnants = 6,
  multiCandidateRollCount = 0,
  multiMaterialSummary = null,
  scenario2D,
  setScenario2D,
  scenario1D,
  setScenario1D,
  overviewStats,
  effectiveRollWidthMm,
  activeAlgos,
  slitMaterialMode,
  slitProfile,
  slitWidthMode,
  slitMotherWidthMm,
  slitLeftTrimMm,
  slitRightTrimMm,
  slitMinWidthMm,
  slitMaxWidthMm,
  slitWidthStepMm,
  slitOverCap,
  slitMaxKnives,
  slitMinBladeSpacingMm,
  slitKerfMm,
  slitForbiddenNarrowEdgeMinMm,
  slitForbiddenNarrowEdgeMaxMm,
  slitBatchRegularizationMode,
  slitMinRepetitionsPerPattern,
  slitMaxExtraRolls,
  slitOrders,
  slitFixedLengthMm,
  currentRoll1D,
  setSlitSpec,
  settings,
  updateStudioSettings,
  activeSchemeExecutionSummary
}) => {
  const multiSchemes2D = is2D
    ? schemes2D.filter((s) => Boolean(s.multiMaterialRole))
    : [];
  const showMultiMaterialPanel =
    is2D && (Boolean(multiMaterialSummary) || multiSchemes2D.length > 0);

  return (
    <section
      ref={rightPaneRef}
      className={`pane studio-right ${collapsed ? 'is-collapsed' : ''}`}
      aria-hidden={collapsed || undefined}
    >
      <div className="pane-h">
        <span>{canvasMode === 'MULTI_MATERIAL' ? '联排方案' : '方案'}</span>
        <span className="sp" />
        {is2D && schemes2D.length > 0 && (
          <span className="tag kind num">{schemes2D.length} 套</span>
        )}
        {onCollapse && (
          <button
            type="button"
            className="wb-pane-collapse-btn"
            onClick={onCollapse}
            aria-label="收起方案栏"
            title="收起方案栏 (Alt+])"
            tabIndex={collapsed ? -1 : undefined}
          >
            <CollapseRightIcon />
          </button>
        )}
      </div>

      <div className="pane-b">
        <MultiMaterialRightSection
          auth={auth}
          is2D={is2D}
          runningSolve={runningSolve}
          activeScheme2D={activeScheme2D}
          setActiveScheme2D={setActiveScheme2D}
          multiMaterialSummary={multiMaterialSummary}
          multiSchemes2D={multiSchemes2D}
          showMultiMaterialPanel={showMultiMaterialPanel}
          onGenerateMultiMaterialDrafts={onGenerateMultiMaterialDrafts}
          generatingMultiMaterialDrafts={generatingMultiMaterialDrafts}
          onExportMultiMaterialCsv={onExportMultiMaterialCsv}
        />

        {/* Post-Confirm Continuation Banner */}
        {lastConfirmSummary && (
          <div className="wb-confirm-banner">
            <div className="wb-confirm-head">
              <span className="tag ok">已落库</span>
              <b className="num">{lastConfirmSummary.schemeId}</b>
              <span className="sp" />
              <span className="num wb-confirm-rem">
                {lastConfirmSummary.openRemaining > 0
                  ? `余 ${lastConfirmSummary.openRemaining} 件`
                  : '已排齐'}
              </span>
            </div>
            <div style={{ display: 'flex', gap: 6, width: '100%' }}>
              <a
                className="btn sm pri"
                style={{ flex: 1, justifyContent: 'center' }}
                href={`#/results/${encodeURIComponent(lastConfirmSummary.schemeId)}`}
              >
                查看结果
              </a>
              {lastConfirmSummary.openRemaining > 0 && (
                <button type="button" className="btn sm" onClick={onContinueAfterConfirm}>
                  继续排
                </button>
              )}
            </div>
          </div>
        )}

        {/* Active Candidate Decision Card */}
        {is2D && activeScheme2D ? (
          <div className="value-hero-panel">
            <div className="value-hero-head">
              <div className="value-hero-title">{activeScheme2D.strategyName}</div>
              <div style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                {activeScheme2D.multiMaterialRole === 'ROLL_RECOMMENDED' && (
                  <span className="tag ok">推荐</span>
                )}
                {activeScheme2D.layoutDirty && !activeScheme2D.confirmedSchemeId && (
                  <span className="tag warn">待校验</span>
                )}
                <span className={`tag ${activeScheme2D.complete ? 'ok' : 'kind'}`}>
                  {activeScheme2D.complete ? '齐套' : '部分'}
                </span>
              </div>
            </div>

            {activeScheme2D.layoutDirty && !activeScheme2D.confirmedSchemeId && (
              <div className="wb-dirty-banner" role="status">
                <div className="wb-dirty-banner-title">已手调，需校验并重建刀路</div>
                {activeScheme2D.layoutValidationErrors &&
                  activeScheme2D.layoutValidationErrors.length > 0 && (
                    <ul className="wb-dirty-error-list">
                      {activeScheme2D.layoutValidationErrors.map((err, idx) => (
                        <li key={idx}>{err}</li>
                      ))}
                    </ul>
                  )}
                <button
                  type="button"
                  className="btn sm soft-accent"
                  style={{ width: '100%', justifyContent: 'center' }}
                  disabled={validatingLayout}
                  onClick={onValidateAndRebuildLayout}
                >
                  {validatingLayout ? '校验重建中…' : '校验并重建刀路'}
                </button>
              </div>
            )}

            <div className="value-kpi-grid num">
              <div className="value-kpi-cell highlight">
                <small>利用率</small>
                <b>
                  {activeScheme2D.utilizationPct}
                  <em>%</em>
                </b>
              </div>
              <div className="value-kpi-cell">
                <small>实占长度</small>
                <b>
                  {fmtN(activeScheme2D.occupiedLengthMm, 1)}
                  <em>mm</em>
                </b>
              </div>
              <div className="value-kpi-cell">
                <small>已排件数</small>
                <b>
                  {activeScheme2D.placedCount}
                  <em>/ {activeScheme2D.requestedCount}</em>
                </b>
              </div>
              <div className="value-kpi-cell">
                <small>母卷</small>
                <b style={{ fontSize: 12.5 }}>
                  {activeScheme2D.canvasMode === 'FREE_CANVAS'
                    ? `W${activeScheme2D.widthMm}`
                    : activeScheme2D.rollId || activeScheme2D.remnantId}
                </b>
              </div>
            </div>

            {activeScheme2D.confirmedSchemeId &&
              activeSchemeExecutionSummary &&
              activeSchemeExecutionSummary.reportCount > 0 && (
                <div
                  className="num"
                  role="status"
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 6,
                    padding: '6px 8px',
                    borderRadius: 4,
                    fontSize: 11.5,
                    background:
                      activeSchemeExecutionSummary.reinspectedCount > 0
                        ? 'var(--warn-bg, rgba(245, 158, 11, 0.14))'
                        : 'var(--ok-bg, rgba(16, 185, 129, 0.1))',
                    borderLeft: `3px solid ${
                      activeSchemeExecutionSummary.reinspectedCount > 0
                        ? 'var(--warn, #d97706)'
                        : 'var(--ok, #059669)'
                    }`
                  }}
                >
                  <span>
                    已报工：净合格 <b>{activeSchemeExecutionSummary.netQualifiedCount}</b> 片
                    {activeSchemeExecutionSummary.reinspectedCount > 0 && (
                      <>
                        {' '}
                        · 复检判废{' '}
                        <b style={{ color: 'var(--err, #dc2626)' }}>
                          {activeSchemeExecutionSummary.reinspectedCount}
                        </b>{' '}
                        片
                      </>
                    )}
                  </span>
                  <a href="#/reconciliation" style={{ fontWeight: 600, whiteSpace: 'nowrap' }}>
                    质检 ↗
                  </a>
                </div>
              )}

            <div className="value-actions">
              <RoleGuardedButton
                type="button"
                className="btn pri value-primary-cta"
                auth={auth}
                capability="PLAN_WRITE"
                disabled={
                  confirmingScheme ||
                  Boolean(activeScheme2D.layoutDirty && !activeScheme2D.confirmedSchemeId) ||
                  Boolean(activeDraftBlockedReason && !activeScheme2D.confirmedSchemeId)
                }
                title={
                  activeDraftBlockedReason && !activeScheme2D.confirmedSchemeId
                    ? activeDraftBlockedReason
                    : activeScheme2D.layoutDirty && !activeScheme2D.confirmedSchemeId
                    ? '已手调，需校验并重建刀路后才可选定此方案'
                    : '扣减待排需求并保存至结果管理'
                }
                onClick={onConfirmSelectedScheme2D}
              >
                {confirmingScheme
                  ? '保存中…'
                  : activeScheme2D.confirmedSchemeId
                  ? `查看结果 · ${activeScheme2D.confirmedSchemeId}`
                  : '选定此方案'}
              </RoleGuardedButton>
              <div className="value-export-row">
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => onQuickExportCam('dxf')}
                >
                  导出 DXF
                </button>
                <button
                  type="button"
                  className="btn sm"
                  disabled={Boolean(activeScheme2D.layoutDirty && !activeScheme2D.confirmedSchemeId)}
                  title={
                    activeScheme2D.layoutDirty && !activeScheme2D.confirmedSchemeId
                      ? '已手调，需校验并重建刀路后再导出 G-Code'
                      : undefined
                  }
                  onClick={() => onQuickExportCam('nc')}
                >
                  导出 G-Code
                </button>
              </div>
            </div>
          </div>
        ) : !is2D && activeScheme1D && activeScheme1D.state === 'SUCCEEDED' ? (() => {
          const br = activeScheme1D.batchRegularization ?? null;
          const brBadge = br ? describeBatchRegularizationBadge(br) : null;
          const fastBadge =
            activeScheme1D.strategyId === 'FAST'
              ? describeSlittingFastPreviewStatus(activeScheme1D.missingRolls, activeScheme1D.overproducedRolls)
              : null;
          const engineLabel = formatSlittingEngineShortLabel(activeScheme1D.engine);
          const zeroOddAndSmall =
            br != null && br.oddPatternCount === 0 && br.smallPatternCount === 0;
          return (
          <div className="value-hero-panel">
            <div className="value-hero-head">
              <div className="value-hero-title">{activeScheme1D.strategyName}</div>
              <div className="slit-hero-badges">
                {fastBadge && (
                  <span
                    className={
                      fastBadge.tone === 'ok'
                        ? 'slit-breg-pill is-ok num'
                        : fastBadge.tone === 'err'
                        ? 'slit-warn-pill is-err num'
                        : 'slit-warn-pill num'
                    }
                    title={fastBadge.title}
                  >
                    {fastBadge.label}
                  </span>
                )}
                {brBadge && (
                  <span
                    className={`slit-breg-pill is-${brBadge.tone} num`}
                    title={brBadge.title}
                  >
                    {brBadge.label}
                  </span>
                )}
                <span className="tag num">{engineLabel}</span>
                <span className="tag ok">已验证</span>
              </div>
            </div>
            {fastBadge && (
              <div className="muted" style={{ fontSize: 11, marginBottom: 6 }}>
                快捷预览仅验证能否搭切及是否需超产；请运行「精确」获取最终优化解
              </div>
            )}

            <div className="value-kpi-grid num">
              <div
                className="value-kpi-cell highlight"
                title={
                  formatBatchRegularizationUtilizationNote(
                    br,
                    activeScheme1D.totalCars,
                    activeScheme1D.avgUtilizationPct
                  ) ?? undefined
                }
              >
                <small>利用率</small>
                <b>
                  {activeScheme1D.avgUtilizationPct}
                  <em>%</em>
                </b>
              </div>
              <div
                className="value-kpi-cell"
                title={
                  formatBatchRegularizationUtilizationNote(
                    br,
                    activeScheme1D.totalCars,
                    activeScheme1D.avgUtilizationPct
                  ) ?? undefined
                }
              >
                <small>排产车数</small>
                <b>
                  {activeScheme1D.totalCars}
                  <em>车</em>
                </b>
              </div>
              <div className="value-kpi-cell">
                <small>缺口 / 超产</small>
                <b>
                  {activeScheme1D.missingRolls}/{activeScheme1D.overproducedRolls}
                  <em>卷</em>
                </b>
              </div>
              <div className="value-kpi-cell">
                <small>母卷</small>
                <b style={{ fontSize: 12.5 }}>
                  {slitMaterialMode === 'VIRTUAL_ROLL'
                    ? `W${activeScheme1D.motherWidthMm}`
                    : currentRoll1D?.rollId || '实卷'}
                </b>
              </div>
              {(activeScheme1D.estimatedKnifeChanges != null ||
                activeScheme1D.knifeChangesSaved != null) && (
                <>
                  <div className="value-kpi-cell">
                    <small>预计换刀</small>
                    <b>
                      {activeScheme1D.estimatedKnifeChanges ?? '—'}
                      <em>次</em>
                    </b>
                  </div>
                  <div className="value-kpi-cell">
                    <small>优化省换刀</small>
                    <b
                      style={
                        (activeScheme1D.knifeChangesSaved ?? 0) > 0
                          ? { color: 'var(--ok, #059669)' }
                          : undefined
                      }
                    >
                      {(activeScheme1D.knifeChangesSaved ?? 0) > 0
                        ? `省 ${activeScheme1D.knifeChangesSaved}`
                        : activeScheme1D.knifeChangesSaved ?? 0}
                      <em>次</em>
                    </b>
                  </div>
                </>
              )}
              {br && (
                <>
                  <div className="value-kpi-cell" title={brBadge?.title}>
                    <small>奇数 / 零碎组</small>
                    <b
                      style={
                        zeroOddAndSmall ? { color: 'var(--ok, #059669)' } : undefined
                      }
                    >
                      {br.oddPatternCount}/{br.smallPatternCount}
                      <em>组</em>
                    </b>
                  </div>
                  <div
                    className="value-kpi-cell"
                    title={
                      formatBatchRegularizationUtilizationNote(
                        br,
                        activeScheme1D.totalCars,
                        activeScheme1D.avgUtilizationPct
                      ) ?? undefined
                    }
                  >
                    <small>最小批量</small>
                    <b
                      style={
                        zeroOddAndSmall && br.minRepetitionsObserved >= 4
                          ? { color: 'var(--ok, #059669)' }
                          : undefined
                      }
                    >
                      {br.minRepetitionsObserved > 0 ? `≥${br.minRepetitionsObserved}` : '—'}
                      <em>车</em>
                    </b>
                    {!br.fallbackTriggered && (
                      <small style={{ marginTop: 2, opacity: 0.85, fontSize: 10 }}>
                        {formatBatchRegularizationUtilizationNote(
                          br,
                          activeScheme1D.totalCars,
                          activeScheme1D.avgUtilizationPct
                        )}
                      </small>
                    )}
                  </div>
                </>
              )}
            </div>

            <div className="value-actions">
              <RoleGuardedButton
                type="button"
                className="btn pri value-primary-cta"
                auth={auth}
                capability="PLAN_WRITE"
                disabled={confirmingScheme || Boolean(activeDraftBlockedReason && !activeScheme1D.confirmedSchemeId)}
                title={
                  activeDraftBlockedReason && !activeScheme1D.confirmedSchemeId
                    ? activeDraftBlockedReason
                    : '扣减待排需求并保存至结果管理'
                }
                onClick={onConfirmSelectedScheme1D}
              >
                {confirmingScheme
                  ? '保存中…'
                  : activeScheme1D.confirmedSchemeId
                  ? `查看结果 · ${activeScheme1D.confirmedSchemeId}`
                  : '选定此方案'}
              </RoleGuardedButton>
            </div>
          </div>
          );
        })() : null}

        {/* Live Solve Progress Strip (minimal status dots + live metrics, zero verbose copy) */}
        {is2D &&
          strategyRuns2D.length > 0 &&
          (runningSolve ||
            (!activeScheme2D &&
              strategyRuns2D.some(
                (r) => r.state === 'FAILED' || r.state === 'TIMED_OUT' || r.placedCount === 0
              ))) && (() => {
            const doneCount = strategyRuns2D.filter(
              (r) => r.state !== 'QUEUED' && r.state !== 'RUNNING'
            ).length;
            const pct = Math.round((doneCount / strategyRuns2D.length) * 100);
            const liveSec = `${(solveElapsedMs / 1000).toFixed(1)}s`;
            return (
              <div className="wb-solve-progress">
                {runningSolve && (
                  <div className="wb-solve-bar" aria-hidden="true">
                    <i style={{ width: `${Math.max(8, pct)}%` }} />
                  </div>
                )}
                {strategyRuns2D.map((r) => {
                  const isRunning = r.state === 'RUNNING';
                  const isQueued = r.state === 'QUEUED';
                  const isOk = r.state === 'SUCCEEDED' && (r.placedCount ?? 0) > 0;
                  const isErr =
                    r.state === 'FAILED' ||
                    r.state === 'TIMED_OUT' ||
                    (r.state === 'SUCCEEDED' && (r.placedCount ?? 0) === 0);
                  const dotClass = isRunning
                    ? 'is-running'
                    : isOk
                    ? 'is-ok'
                    : isErr
                    ? 'is-err'
                    : 'is-queued';
                  const rightText = isRunning
                    ? r.incumbent?.utilizationPct != null
                      ? `${r.incumbent.utilizationPct.toFixed(1)}% · ${liveSec}`
                      : liveSec
                    : isQueued
                    ? ''
                    : r.phaseText;
                  const rowTitle = r.incumbent
                    ? `${r.description}｜当前最优 ${r.incumbent.utilizationPct?.toFixed(1) ?? '--'}% · ${r.incumbent.placedCount ?? '--'}件 · ${r.incumbent.usedLengthMm ?? '--'}mm`
                    : r.errorDetail || r.description;
                  return (
                    <div
                      key={r.strategyId}
                      className="wb-solve-progress-row"
                      title={rowTitle}
                    >
                      <i className={`wb-status-dot ${dotClass}`} aria-hidden="true" />
                      <span className="wb-solve-progress-name">{r.strategyName}</span>
                      <span
                        className={`wb-solve-progress-phase num ${
                          isErr ? 'is-err' : isOk ? 'is-ok' : ''
                        }`}
                      >
                        {rightText}
                      </span>
                    </div>
                  );
                })}
              </div>
            );
          })()}

        {/* 1D Parameter Config Section */}
        {!is2D && (
          <SlittingConfigCard
            slitWidthMode={slitWidthMode}
            slitMotherWidthMm={
              slitMaterialMode === 'STOCK_ROLL' && currentRoll1D
                ? currentRoll1D.width
                : slitMotherWidthMm
            }
            slitLeftTrimMm={slitLeftTrimMm}
            slitRightTrimMm={slitRightTrimMm}
            slitMinWidthMm={slitMinWidthMm}
            slitMaxWidthMm={slitMaxWidthMm}
            slitWidthStepMm={slitWidthStepMm}
            slitOverCap={slitOverCap}
            slitMaxKnives={slitMaxKnives}
            slitMinBladeSpacingMm={slitMinBladeSpacingMm}
            slitKerfMm={slitKerfMm}
            slitForbiddenNarrowEdgeMinMm={slitForbiddenNarrowEdgeMinMm}
            slitForbiddenNarrowEdgeMaxMm={slitForbiddenNarrowEdgeMaxMm}
            slitBatchRegularizationMode={slitBatchRegularizationMode}
            slitMinRepetitionsPerPattern={slitMinRepetitionsPerPattern}
            slitMaxExtraRolls={slitMaxExtraRolls}
            slitOrders={slitOrders}
            slitFixedLengthMm={slitFixedLengthMm}
            setSlitSpec={setSlitSpec}
            settings={settings}
            updateStudioSettings={updateStudioSettings}
          />
        )}

        {/* Compact Solving Strategy / Goal Card */}
        {is2D ? (
          canvasMode === 'MULTI_MATERIAL' ? (
            <div className="wb-multi-hint-card" role="region" aria-label="多料联排配置摘要">
              <div className="wb-multi-hint-row">
                <span>料头接力消化</span>
                <b className="num">
                  {multiPreferRemnants ? `优先 · 最多 ${multiMaxRemnants} 块` : '已关闭'}
                </b>
              </div>
              <div className="wb-multi-hint-row">
                <span>母卷对比范围</span>
                <b className="num">
                  {multiCandidateRollCount > 0
                    ? `指定 ${multiCandidateRollCount} 卷`
                    : '全部合格同型卷'}
                </b>
              </div>
              <div className="wb-multi-hint-row">
                <span>落库方式</span>
                <b>逐料预览 · 点选落库</b>
              </div>
            </div>
          ) : (
            <div className="wb-param-card">
              <div className="wb-param-head">
                <span>求解目标</span>
              </div>
              <div className="wb-goal-grid" role="radiogroup" aria-label="二维求解目标">
                {SCENARIOS_2D.map((sc) => {
                  const disabled = sc.id === 'MULTI_WIDTH' && canvasMode !== 'FREE_CANVAS';
                  const checked = scenario2D === sc.id;
                  return (
                    <button
                      key={sc.id}
                      type="button"
                      role="radio"
                      aria-checked={checked}
                      disabled={disabled}
                      title={sc.desc}
                      className={`wb-goal-pill ${checked ? 'on' : ''}`}
                      onClick={() => setScenario2D(sc.id)}
                    >
                      {sc.label}
                    </button>
                  );
                })}
              </div>

              <div className="wb-param-head" style={{ marginTop: 10 }}>
                <span>行业契约 &amp; 早停</span>
                <span className="wb-param-badge num">
                  {settings.stagnationMs > 0 ? `早停 ${settings.stagnationMs}ms` : '常规预算'}
                </span>
              </div>
              <div
                style={{ display: 'flex', gap: 6, alignItems: 'center' }}
                role="group"
                aria-label="二维行业契约包与极速早停"
              >
                <select
                  aria-label="二维行业契约包"
                  className="field"
                  style={{ flex: 1, minWidth: 0, height: 28, fontSize: 12 }}
                  value={settings.constraintPackId}
                  onChange={(e) => {
                    const nextPackId = e.target.value as ConstraintPackId;
                    const packDef = WORKBENCH_CONSTRAINT_PACKS.find((p) => p.packId === nextPackId);
                    updateStudioSettings({
                      ...settings,
                      constraintPackId: nextPackId,
                      ...(packDef && settings.stagnationMs === 0
                        ? { stagnationMs: packDef.stagnationMs }
                        : {})
                    });
                  }}
                >
                  <option value="none">默认标准（无契约包）</option>
                  {WORKBENCH_CONSTRAINT_PACKS.map((pk) => (
                    <option key={pk.packId} value={pk.packId}>
                      {pk.name}
                    </option>
                  ))}
                </select>
                <button
                  type="button"
                  className={`wb-goal-pill ${settings.stagnationMs > 0 ? 'on' : ''}`}
                  style={{ flexShrink: 0, padding: '4px 8px', fontSize: 11.5 }}
                  title={
                    settings.stagnationMs > 0
                      ? `已开启极速早停 (${settings.stagnationMs}ms)，点击关闭`
                      : '开启极速早停 (2000ms)：连续停滞无提升自动收工'
                  }
                  onClick={() => {
                    const packDef = WORKBENCH_CONSTRAINT_PACKS.find(
                      (p) => p.packId === settings.constraintPackId
                    );
                    updateStudioSettings({
                      ...settings,
                      stagnationMs: settings.stagnationMs > 0 ? 0 : packDef?.stagnationMs || 2000
                    });
                  }}
                >
                  {settings.stagnationMs > 0 ? '极速早停 ✓' : '极速早停'}
                </button>
              </div>
            </div>
          )
        ) : (
          <div className="wb-param-card">
            <div className="wb-param-head">
              <span>求解策略</span>
            </div>
            <div className="seg" role="radiogroup" aria-label="一维求解档位">
              <button
                type="button"
                role="radio"
                aria-checked={!settings.slitRunBothProfiles && slitProfile === 'FAST'}
                title="快捷预览：几秒内验证能否搭切与是否需要超产（跳过批量规整）"
                className={!settings.slitRunBothProfiles && slitProfile === 'FAST' ? 'on' : ''}
                onClick={() => {
                  setSlitSpec({ slitProfile: 'FAST' });
                  if (settings.slitRunBothProfiles) {
                    updateStudioSettings({ ...settings, slitRunBothProfiles: false, slitProfile: 'FAST' });
                  }
                }}
              >
                快捷
              </button>
              <button
                type="button"
                role="radio"
                aria-checked={!settings.slitRunBothProfiles && slitProfile === 'QUALITY'}
                title="精确优化解：最终生产优化方案（支持深度压车与批量规整）"
                className={!settings.slitRunBothProfiles && slitProfile === 'QUALITY' ? 'on' : ''}
                onClick={() => {
                  setSlitSpec({ slitProfile: 'QUALITY' });
                  if (settings.slitRunBothProfiles) {
                    updateStudioSettings({ ...settings, slitRunBothProfiles: false, slitProfile: 'QUALITY' });
                  }
                }}
              >
                精确
              </button>
              <button
                type="button"
                role="radio"
                aria-checked={settings.slitRunBothProfiles}
                title="并行运行快捷预览与精确优化解"
                className={settings.slitRunBothProfiles ? 'on' : ''}
                onClick={() => updateStudioSettings({ ...settings, slitRunBothProfiles: true })}
              >
                双档
              </button>
            </div>
            <div className="seg" role="radiogroup" aria-label="一维求解引擎">
              {(['ortools-1d', 'highs-1d'] as const).map((eng) => {
                const isHighs = eng === 'highs-1d';
                const active = (settings.slitEngine || 'ortools-1d') === eng;
                return (
                  <button
                    key={eng}
                    type="button"
                    role="radio"
                    aria-checked={active}
                    title={isHighs ? '可选切换：HiGHS 第一性原理全空间求解引擎' : '默认主引擎：OR-Tools（快捷预览与精确优化）'}
                    className={active ? 'on' : ''}
                    onClick={() => updateStudioSettings({ ...settings, slitEngine: eng })}
                  >
                    {isHighs ? 'HiGHS' : 'OR-Tools'}
                  </button>
                );
              })}
            </div>
            <div className="seg" role="radiogroup" aria-label="一维求解目标">
              <button
                type="button"
                role="radio"
                aria-checked={scenario1D === 'MIN_CARS'}
                title="控制超产上限，减少上机换刀车数"
                className={scenario1D === 'MIN_CARS' ? 'on' : ''}
                onClick={() => setScenario1D('MIN_CARS')}
              >
                最少车数
              </button>
              <button
                type="button"
                role="radio"
                aria-checked={scenario1D === 'MAX_UTIL'}
                title="适度放宽超产以提升幅宽利用率"
                className={scenario1D === 'MAX_UTIL' ? 'on' : ''}
                onClick={() => setScenario1D('MAX_UTIL')}
              >
                最高利用
              </button>
            </div>
          </div>
        )}
      </div>

      {/* Sticky Bottom-Right Primary Action Bar */}
      <div className="studio-right-foot">
        <div className="studio-right-foot-meta num">
          <span>
            待排{' '}
            <b>
              {overviewStats.uncut > 0 ? overviewStats.uncut : overviewStats.ordered}
              {overviewStats.unit}
            </b>{' '}
            ·{' '}
            {is2D
              ? canvasMode === 'MULTI_MATERIAL' && !activeScheme2D
                ? '多料联排'
                : `W${effectiveRollWidthMm}`
              : `W${
                  slitMaterialMode === 'STOCK_ROLL' && currentRoll1D
                    ? currentRoll1D.width
                    : slitMotherWidthMm
                }`}
          </span>
          {is2D ? (
            canvasMode === 'MULTI_MATERIAL' ? (
              <span className="wb-param-badge">只读评估</span>
            ) : (
              <button
                type="button"
                className="wb-algo-config-link"
                title="配置二维求解算法"
                onClick={openEngineSettings}
              >
                {activeAlgos.length} 算法 ↗
              </button>
            )
          ) : (
            <button
              type="button"
              className="wb-algo-config-link"
              title="配置一维求解参数"
              onClick={openEngineSettings}
            >
              {settings.slitRunBothProfiles ? '双档' : slitProfile === 'FAST' ? '快捷' : '精确'} ↗
            </button>
          )}
        </div>
        <div className="studio-right-foot-btns">
          {runningSolve && (
            <button type="button" className="btn" onClick={onStopSolve}>
              停止
            </button>
          )}
          <RoleGuardedButton
            type="button"
            className="btn pri studio-solve-btn"
            auth={auth}
            capability="PLAN_WRITE"
            style={{ flex: 1 }}
            disabled={runningSolve}
            onClick={is2D ? onRunSolve2D : onRunSolve1D}
          >
            {runningSolve
              ? is2D && canvasMode === 'MULTI_MATERIAL'
                ? '联排计算中…'
                : '计算中…'
              : is2D && canvasMode === 'MULTI_MATERIAL'
              ? '开始多料联排'
              : '开始排版'}
          </RoleGuardedButton>
        </div>
      </div>
    </section>
  );
};
