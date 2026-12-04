import React from 'react';
import { RoleGuardedButton } from '../../components/RoleGuardedAction';
import type { SlittingSchemeRun } from '../../store/studioTypes';
import type { AuthSession } from '../../utils/authClient';
import {
  describeBatchRegularizationBadge,
  describeSlittingFastPreviewStatus,
  formatBatchRegularizationUtilizationNote,
  formatSlittingEngineShortLabel,
  resolveSlittingSequenceGroupSummary
} from './slittingBatchRegUtils';

export interface SlittingResultHeroPanelProps {
  activeScheme1D: SlittingSchemeRun;
  slitMaterialMode: 'VIRTUAL_ROLL' | 'STOCK_ROLL';
  currentRoll1D: any;
  auth?: AuthSession | null;
  confirmingScheme: boolean;
  activeDraftBlockedReason?: string | null;
  onConfirmSelectedScheme1D: () => void;
}

export const SlittingResultHeroPanel: React.FC<SlittingResultHeroPanelProps> = ({
  activeScheme1D,
  slitMaterialMode,
  currentRoll1D,
  auth,
  confirmingScheme,
  activeDraftBlockedReason,
  onConfirmSelectedScheme1D
}) => {
  const br = activeScheme1D.batchRegularization ?? null;
  const brBadge = br ? describeBatchRegularizationBadge(br) : null;
  const ks = activeScheme1D.knifeSequenceSummary ?? null;
  const fastBadge =
    activeScheme1D.strategyId === 'FAST'
      ? describeSlittingFastPreviewStatus(
          activeScheme1D.missingRolls,
          activeScheme1D.overproducedRolls
        )
      : null;
  const engineLabel = formatSlittingEngineShortLabel(activeScheme1D.engine);
  const seq = resolveSlittingSequenceGroupSummary(activeScheme1D);
  const zeroOddAndSmallSeq = seq.oddCarGroups === 0 && seq.smallCarGroups === 0;
  const zeroOddAndSmallBr =
    br != null && br.oddPatternCount === 0 && br.smallPatternCount === 0;
  const seqDiff = seq.totalSequenceGroups - activeScheme1D.patterns.length;
  const seqTooltip =
    `连续相同「幅宽 + 订单序号」车次合并为 1 个序号组：总计 ${seq.totalSequenceGroups} 个序号组、` +
    `${activeScheme1D.patterns.length} 个刀组` +
    (seqDiff > 0 ? `（因同宽多单跨车分配多拆出 ${seqDiff} 个序号组）` : '') +
    `，覆盖 ${seq.distinctOrderCount} 个订单序号`;

  return (
    <div
      className="value-hero-panel cp-stagger-item"
      style={{ '--cp-i': 0 } as React.CSSProperties}
    >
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
          {ks && (
            <span
              className={`slit-breg-pill is-${ks.openStackLimitSatisfied ? 'ok' : 'warn'} num`}
              title={`换刀条序+开放栈联合优化：换刀 ${ks.originalKnifeChanges}→${ks.estimatedKnifeChanges} 次（省 ${ks.knifeChangesSaved} 次），重排 ${ks.stripReorderedPatterns} 组刀型条序，峰值开放栈 ${ks.baselineMaxOpenStacks}→${ks.maxOpenStacks} 栈`}
            >
              条序+聚合 · 重排 {ks.stripReorderedPatterns} 组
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
          <b
            key={`${activeScheme1D.id}-${activeScheme1D.avgUtilizationPct}`}
            className="cp-metric-pop"
          >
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
        <div className="value-kpi-cell" title={seqTooltip}>
          <small>序号组 / 刀组</small>
          <b>
            {seq.totalSequenceGroups}
            <em>组</em>
          </b>
          <small style={{ marginTop: 2, opacity: 0.85, fontSize: 10 }}>
            刀组 {activeScheme1D.patterns.length} · 涉 {seq.distinctOrderCount} 序号
          </small>
        </div>
        <div
          className="value-kpi-cell"
          title={`按序号组统计：奇数车 ${seq.oddCarGroups} 组，1 车 ${seq.oneCarGroups} 组，零碎(<4车) ${seq.smallCarGroups} 组`}
        >
          <small>奇数 / 1车 / 零碎</small>
          <b style={zeroOddAndSmallSeq ? { color: 'var(--ok, #059669)' } : undefined}>
            {seq.oddCarGroups}/{seq.oneCarGroups}/{seq.smallCarGroups}
            <em>组</em>
          </b>
          <small style={{ marginTop: 2, opacity: 0.85, fontSize: 10 }}>
            零碎指 &lt;4 车
          </small>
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
              {ks && (
                <small style={{ marginTop: 2, opacity: 0.85, fontSize: 10 }}>
                  原 {ks.originalKnifeChanges} → {ks.estimatedKnifeChanges} 次
                </small>
              )}
            </div>
          </>
        )}
        {ks && (
          <div
            className="value-kpi-cell"
            title={`同订单聚合（MOSP）：峰值同时开放订单栈由 ${ks.baselineMaxOpenStacks} 降至 ${ks.maxOpenStacks} 栈，订单总跨度 ${ks.totalOpenStackSpan}${
              ks.maxOpenStacksLimit != null
                ? `（上限 ${ks.maxOpenStacksLimit} 栈，${ks.openStackLimitSatisfied ? '达标' : '未达标'}）`
                : ''
            }`}
          >
            <small>峰值开放栈</small>
            <b
              style={
                !ks.openStackLimitSatisfied
                  ? { color: 'var(--warn, #d97706)' }
                  : ks.maxOpenStacks < ks.baselineMaxOpenStacks
                  ? { color: 'var(--ok, #059669)' }
                  : undefined
              }
            >
              {ks.maxOpenStacks}
              <em>栈</em>
            </b>
            <small style={{ marginTop: 2, opacity: 0.85, fontSize: 10 }}>
              原 {ks.baselineMaxOpenStacks} 栈
              {ks.maxOpenStacks < ks.baselineMaxOpenStacks
                ? ` · 降 ${ks.baselineMaxOpenStacks - ks.maxOpenStacks}`
                : ''}
            </small>
          </div>
        )}
        {br && (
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
                zeroOddAndSmallBr && br.minRepetitionsObserved >= 4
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
        )}
      </div>

      <div className="value-actions">
        <RoleGuardedButton
          type="button"
          className="btn value-primary-cta"
          auth={auth}
          capability="PLAN_WRITE"
          disabled={
            confirmingScheme ||
            Boolean(activeDraftBlockedReason && !activeScheme1D.confirmedSchemeId)
          }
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
};
