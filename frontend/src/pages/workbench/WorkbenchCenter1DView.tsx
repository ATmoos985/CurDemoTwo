import React, { RefObject, useEffect, useMemo, useRef } from 'react';
import type { SlittingOrderLine, SlittingSchemeRun } from '../../store/studioTypes';
import { fmtN } from '../../lib/core/util.js';
import { SlittingStripBar } from './SlittingStripBar';
import type { DefectScheduleRow } from './workbenchTypes';
import { FloatingRightFab, PaneEdgeHandles } from './WorkbenchPaneOverlays';
import {
  describeBatchRegularizationBadge,
  describeSlittingFastPreviewStatus,
  formatSlittingEngineShortLabel,
  resolveSlittingSequenceGroupSummary
} from './slittingBatchRegUtils';
import type { StripHighlightTarget1D, WorkbenchHighlightProjection } from './workbenchHighlightUtils';

function fmtElapsed(ms?: number): string {
  const n = Math.max(0, Math.round(ms || 0));
  return n < 1000 ? `${n}ms` : `${(n / 1000).toFixed(1)}s`;
}

export interface WorkbenchCenter1DViewProps {
  stripRef: RefObject<HTMLDivElement | null>;
  leftCollapsed: boolean;
  rightCollapsed: boolean;
  onExpandLeftPane?: () => void;
  onExpandRightPane?: () => void;
  runningSolve: boolean;
  floatingFabLabel: string;
  slitSchemes: SlittingSchemeRun[];
  activeScheme1D: SlittingSchemeRun | null;
  setActiveSlitScheme: (id: string) => void;
  solveElapsedMs: number;
  slitMaterialMode: 'VIRTUAL_ROLL' | 'STOCK_ROLL';
  slitMotherWidthMm: number;
  slitFixedLengthMm: number;
  currentRoll1D: any;
  slitOrders: SlittingOrderLine[];
  totalRolls1D: number;
  defectSchedules1D: DefectScheduleRow[];
  highlightProjection: WorkbenchHighlightProjection;
  filterMatchedOnly1D: boolean;
  onToggleFilterMatchedOnly1D: () => void;
  onHoverStrip1D: (target: StripHighlightTarget1D | null) => void;
  onTogglePinStrip1D: (target: StripHighlightTarget1D) => void;
  onClearPinnedHighlight: () => void;
  onRunSolve1D: () => void;
  onQuickExportExcel1D: () => void;
}

export const WorkbenchCenter1DView: React.FC<WorkbenchCenter1DViewProps> = React.memo(({
  stripRef,
  leftCollapsed,
  rightCollapsed,
  onExpandLeftPane,
  onExpandRightPane,
  runningSolve,
  floatingFabLabel,
  slitSchemes,
  activeScheme1D,
  setActiveSlitScheme,
  solveElapsedMs,
  slitMaterialMode,
  slitMotherWidthMm,
  slitFixedLengthMm,
  currentRoll1D,
  slitOrders,
  totalRolls1D,
  defectSchedules1D,
  highlightProjection,
  filterMatchedOnly1D,
  onToggleFilterMatchedOnly1D,
  onHoverStrip1D,
  onTogglePinStrip1D,
  onClearPinnedHighlight,
  onRunSolve1D,
  onQuickExportExcel1D
}) => {
  const patternsListRef = useRef<HTMLDivElement | null>(null);
  const lastScrolledPinRef = useRef<string>('');

  const widthBounds1D = useMemo(() => {
    const widths: number[] = [];
    for (const p of activeScheme1D?.patterns || []) {
      for (const st of p.stations || []) {
        if (st.widthMm > 0) widths.push(st.widthMm);
      }
    }
    return widths.length ? { min: Math.min(...widths), max: Math.max(...widths) } : { min: 0, max: 0 };
  }, [activeScheme1D]);

  const highlightedOrder1D = useMemo(
    () =>
      highlightProjection.mode === 'DEMAND' && highlightProjection.activeDemandKey
        ? slitOrders.find((o) => String(o.id) === highlightProjection.activeDemandKey) || null
        : null,
    [highlightProjection.mode, highlightProjection.activeDemandKey, slitOrders]
  );

  const effectiveHighlightWidth1D = highlightProjection.effectiveWidthMm1D;

  useEffect(() => {
    if (
      !highlightProjection.isPinned ||
      highlightProjection.mode !== 'DEMAND' ||
      !highlightProjection.activeDemandKey ||
      !activeScheme1D ||
      activeScheme1D.state !== 'SUCCEEDED'
    ) {
      lastScrolledPinRef.current = '';
      return;
    }
    const pinKey = `${activeScheme1D.id}|${highlightProjection.activeDemandKey}`;
    if (lastScrolledPinRef.current === pinKey) return;
    lastScrolledPinRef.current = pinKey;

    const firstMatchedPattern = activeScheme1D.patterns.find((p) =>
      highlightProjection.matchedPatternIds1D.has(p.id)
    );
    if (!firstMatchedPattern || !patternsListRef.current) return;
    const rows = patternsListRef.current.querySelectorAll<HTMLElement>('[data-pattern-id]');
    for (const el of rows) {
      if (el.dataset.patternId === firstMatchedPattern.id) {
        el.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
        break;
      }
    }
  }, [
    activeScheme1D,
    highlightProjection.isPinned,
    highlightProjection.mode,
    highlightProjection.activeDemandKey,
    highlightProjection.matchedPatternIds1D
  ]);

  const bestSolved1DId = slitSchemes.find((s) => s.state === 'SUCCEEDED')?.id || null;

  return (
    <section ref={stripRef as any} className="pane studio-center-1d" style={{ background: 'var(--bg)', position: 'relative' }}>
      <PaneEdgeHandles
        leftCollapsed={leftCollapsed}
        rightCollapsed={rightCollapsed}
        onExpandLeftPane={onExpandLeftPane}
        onExpandRightPane={onExpandRightPane}
      />
      {rightCollapsed && onExpandRightPane && (
        <FloatingRightFab
          label={floatingFabLabel}
          bottomPx={16}
          runningSolve={runningSolve}
          onExpandRightPane={onExpandRightPane}
        />
      )}
      <div className="body" style={{ overflowY: 'auto' }}>
        {slitSchemes.length === 0 ? (
          <div className="box slit-empty-box wb-empty-guide">
            <div className="slit-empty-meta num">
              <span>
                {slitMaterialMode === 'VIRTUAL_ROLL'
                  ? `W${slitMotherWidthMm}`
                  : `${currentRoll1D?.rollId || '实卷'} · W${currentRoll1D?.width || slitMotherWidthMm}`}
              </span>
              <span className="slit-empty-sep" aria-hidden="true" />
              <span>L{slitFixedLengthMm}</span>
              <span className="slit-empty-sep" aria-hidden="true" />
              <span>{slitOrders.length} 规格 · {totalRolls1D} 卷</span>
            </div>
            <button
              type="button"
              className={rightCollapsed ? 'btn pri' : 'btn soft-accent'}
              onClick={onRunSolve1D}
            >
              开始排版
            </button>
          </div>
        ) : (
          <>
            <div
              className="cards slit-scheme-grid"
              style={{ gridTemplateColumns: `repeat(${Math.min(2, Math.max(1, slitSchemes.length))}, minmax(0, 1fr))` }}
            >
              {slitSchemes.map((s, idx) => {
                const isRunning = s.state === 'RUNNING';
                const isFailed = s.state === 'FAILED' || s.state === 'TIMED_OUT';
                const isSolved = s.state === 'SUCCEEDED';
                const isBest = isSolved && s.id === bestSolved1DId;
                const seq = isSolved ? resolveSlittingSequenceGroupSummary(s) : null;
                const seqDiff = seq ? seq.totalSequenceGroups - (s.patterns?.length ?? 0) : 0;
                const fastPreviewBadge =
                  s.strategyId === 'FAST' && isSolved
                    ? describeSlittingFastPreviewStatus(s.missingRolls, s.overproducedRolls)
                    : null;
                const techTitle =
                  s.strategyId === 'FAST'
                    ? '快捷预览：快速检查能否搭切与是否需要超产（自动跳过批量规整）'
                    : '精确优化解：最终生产优化方案（支持深度压车、压组与批量规整）';

                return (
                  <div
                    key={s.id}
                    className={`card slit-scheme-card cp-stagger-item ${activeScheme1D?.id === s.id ? 'on' : ''} ${
                      isRunning ? 'is-running' : ''
                    } ${isFailed ? 'is-failed' : ''}`}
                    style={{ '--cp-i': idx } as React.CSSProperties}
                    title={s.errorMessage || techTitle}
                    onClick={() => !isRunning && setActiveSlitScheme(s.id)}
                  >
                    {isRunning && <span className="slit-progress-line" aria-hidden="true" />}
                    <div className="slit-card-head">
                      <span className="slit-card-name">{s.strategyName}</span>
                      {s.engine && (
                        <span className="tag num" title={`求解引擎：${formatSlittingEngineShortLabel(s.engine)}`}>
                          {formatSlittingEngineShortLabel(s.engine)}
                        </span>
                      )}
                      {isBest && <span className="tag ok">最优</span>}
                      <span className="sp" />
                      {isRunning ? (
                        <span className="slit-card-timer num">
                          <i className="wb-status-dot is-running cp-pulse-ring" aria-hidden="true" />
                          {fmtElapsed(solveElapsedMs)}
                        </span>
                      ) : isSolved ? (
                        <span className="slit-card-time num">{fmtElapsed(s.elapsedMs)}</span>
                      ) : (
                        <span className="tag err">失败</span>
                      )}
                    </div>

                    {isRunning ? (
                      <>
                        <div className="slit-skeleton-num cp-shimmer" aria-hidden="true" />
                        <div className="slit-skeleton-sub cp-shimmer" aria-hidden="true" />
                      </>
                    ) : isFailed ? (
                      <>
                        <b className="num slit-card-main is-muted">—</b>
                        <div className="d slit-card-err">{s.errorMessage || '求解未完成'}</div>
                      </>
                    ) : (
                      <>
                        <div className="slit-card-main-row">
                          <b key={`${s.id}-${s.totalCars}`} className="num slit-card-main cp-metric-pop">
                            {s.totalCars}<em>车</em>
                          </b>
                        </div>
                        <div className="d num slit-card-meta">
                          <span>{s.avgUtilizationPct}%</span>
                          <span>·</span>
                          <span>{s.patterns?.length ?? 0} 刀组</span>
                          {seq && (
                            <>
                              <span>·</span>
                              <span
                                title={
                                  `连续相同「幅宽+订单序号」合并为 1 个序号组：共 ${seq.totalSequenceGroups} 组（涉 ${seq.distinctOrderCount} 个序号）` +
                                  (seqDiff > 0 ? `；同宽多单多拆出 +${seqDiff} 组` : '') +
                                  `；奇数 ${seq.oddCarGroups} · 1车 ${seq.oneCarGroups} · 零碎(<4车) ${seq.smallCarGroups}`
                                }
                              >
                                {seq.totalSequenceGroups} 序号组 · {seq.distinctOrderCount} 序号
                              </span>
                            </>
                          )}
                          {fastPreviewBadge && (
                            <span
                              className={
                                fastPreviewBadge.tone === 'ok'
                                  ? 'slit-breg-pill is-ok'
                                  : fastPreviewBadge.tone === 'err'
                                  ? 'slit-warn-pill is-err'
                                  : 'slit-warn-pill'
                              }
                              title={fastPreviewBadge.title}
                            >
                              {fastPreviewBadge.compactLabel}
                            </span>
                          )}
                          {s.batchRegularization && (() => {
                            const badge = describeBatchRegularizationBadge(s.batchRegularization);
                            return (
                              <span className={`slit-breg-pill is-${badge.tone}`} title={badge.title}>
                                {badge.compactLabel}
                              </span>
                            );
                          })()}
                          {!fastPreviewBadge && s.missingRolls > 0 && <span className="slit-warn-pill is-err">缺 {s.missingRolls}</span>}
                          {!fastPreviewBadge && s.overproducedRolls > 0 && <span className="slit-warn-pill">超 {s.overproducedRolls}</span>}
                        </div>
                      </>
                    )}
                  </div>
                );
              })}
            </div>

            {activeScheme1D && activeScheme1D.state === 'SUCCEEDED' && (() => {
              const activeSeq = resolveSlittingSequenceGroupSummary(activeScheme1D);
              const allZeroSeq = activeSeq.oddCarGroups === 0 && activeSeq.smallCarGroups === 0;
              return (
                <div className="box" style={{ margin: '12px 0 0' }}>
                  <div className="pane-h">
                    <span>
                      刀组排布 · {activeScheme1D.patterns.length} 刀组 · {activeSeq.totalSequenceGroups} 序号组 ·{' '}
                      {activeSeq.distinctOrderCount} 序号 · {activeScheme1D.totalCars} 车
                    </span>
                    <span
                      className={`slit-breg-pill is-${allZeroSeq ? 'ok' : activeSeq.oneCarGroups > 0 ? 'warn' : 'info'} num`}
                      style={{ marginLeft: 8 }}
                      title={`真实逐车序号组统计：共 ${activeSeq.totalSequenceGroups} 组（涉及 ${activeSeq.distinctOrderCount} 个订单序号）；奇数车 ${activeSeq.oddCarGroups} 组、1 车 ${activeSeq.oneCarGroups} 组、零碎(<4车) ${activeSeq.smallCarGroups} 组`}
                    >
                      奇数 {activeSeq.oddCarGroups} · 1车 {activeSeq.oneCarGroups} · 零碎(&lt;4车) {activeSeq.smallCarGroups}
                    </span>
                    {activeScheme1D.batchRegularization && (() => {
                      const badge = describeBatchRegularizationBadge(activeScheme1D.batchRegularization);
                      return (
                        <span className={`slit-breg-pill is-${badge.tone} num`} style={{ marginLeft: 6 }} title={badge.title}>
                          {badge.compactLabel}
                        </span>
                      );
                    })()}
                    <span className="sp" />
                    <span className="slit-legend" aria-label="条带图例">
                      <span className="slit-legend-item" title="色阶深浅对应条宽由窄到宽">
                        <i className="slit-swatch-scale" aria-hidden="true" />窄→宽
                      </span>
                      <span className="slit-legend-item"><i className="slit-swatch-trim" aria-hidden="true" />切边</span>
                      <span className="slit-legend-item"><i className="slit-swatch-spare" aria-hidden="true" />余宽</span>
                    </span>
                    <button type="button" className="btn sm" onClick={onQuickExportExcel1D}>导出 Excel</button>
                  </div>
                  {highlightProjection.isPinned && highlightProjection.mode !== 'NONE' && (
                    <div className="wb-pin-bar" role="status" aria-live="polite">
                      <span className="wb-pin-dot" aria-hidden="true" />
                      <div className="wb-pin-bar-text num">
                        {highlightProjection.mode === 'DEMAND' ? (
                          <>
                            已固定订单：
                            <b>{highlightedOrder1D?.name || highlightProjection.activeDemandKey}</b>
                            {effectiveHighlightWidth1D != null && ` · ${effectiveHighlightWidth1D} mm`}
                            {` · 命中 ${highlightProjection.matchedPatternIds1D.size} 刀组`}
                            {highlightProjection.totalMatchedQty1D != null &&
                              ` · 共 ${highlightProjection.totalMatchedQty1D} 卷`}
                          </>
                        ) : (
                          <>
                            已固定块：
                            <b>
                              组 {highlightProjection.activeStrip1D?.patternIndex} ·{' '}
                              {highlightProjection.activeStrip1D?.widthMm} mm
                            </b>
                            {highlightProjection.stripLinkedOrders1D.length === 0 ? (
                              ' · 暂未匹配到同宽订单'
                            ) : (
                              <>
                                {' · 关联 '}
                                {highlightProjection.stripLinkedOrders1D
                                  .slice(0, 3)
                                  .map((o) => (o.quantity != null ? `${o.name}(${o.quantity}卷)` : o.name))
                                  .join('、')}
                                {highlightProjection.stripLinkedOrders1D.length > 3
                                  ? ` 等 ${highlightProjection.stripLinkedOrders1D.length} 单`
                                  : ''}
                              </>
                            )}
                            {` · 含此宽 ${highlightProjection.matchedPatternIds1D.size} 刀组`}
                          </>
                        )}
                      </div>
                      <span className="sp" />
                      <button
                        type="button"
                        className={`btn sm${filterMatchedOnly1D ? ' soft-accent' : ''}`}
                        aria-pressed={filterMatchedOnly1D}
                        onClick={onToggleFilterMatchedOnly1D}
                      >
                        {highlightProjection.mode === 'DEMAND' ? '仅看命中刀组' : '仅看同宽刀组'}
                      </button>
                      <button type="button" className="wb-tiny-ghost" onClick={onClearPinnedHighlight}>
                        取消固定 (Esc)
                      </button>
                    </div>
                  )}

                  <div ref={patternsListRef} className="slit-patterns-list">
                    {(() => {
                      const hasHighlight1D = highlightProjection.mode !== 'NONE';
                      const indexedPatterns = activeScheme1D.patterns.map((p, idx) => ({
                        pattern: p,
                        origIdx: idx
                      }));
                      const visiblePatterns =
                        highlightProjection.isPinned && filterMatchedOnly1D
                          ? indexedPatterns.filter((item) =>
                              highlightProjection.matchedPatternIds1D.has(item.pattern.id)
                            )
                          : indexedPatterns;

                      if (visiblePatterns.length === 0) {
                        return (
                          <div className="empty" style={{ padding: 16 }}>
                            当前方案中没有命中该筛选条件的刀组
                          </div>
                        );
                      }

                      return visiblePatterns.map(({ pattern: p, origIdx }) => {
                        const isRowMatched =
                          hasHighlight1D && highlightProjection.matchedPatternIds1D.has(p.id);
                        const isRowDimmed = hasHighlight1D && !isRowMatched;
                        const isPinnedSourceRow = Boolean(
                          highlightProjection.isPinned &&
                            highlightProjection.mode === 'STRIP_1D' &&
                            highlightProjection.activeStrip1D?.patternId === p.id
                        );
                        const matchedAllocQty =
                          highlightProjection.mode === 'DEMAND'
                            ? highlightProjection.patternAllocQtyById1D.get(p.id) ?? null
                            : null;

                        return (
                          <div
                            key={p.id}
                            data-pattern-id={p.id}
                            className={`slit-pattern-row${isRowMatched ? ' is-matched' : ''}${
                              isPinnedSourceRow ? ' is-pinned-source' : ''
                            }${isRowDimmed ? ' is-dimmed' : ''}`}
                          >
                            <div className="slit-pattern-meta">
                              <span className="tag kind">组 {origIdx + 1}</span>
                              <b className="num">{p.repetitions} 车</b>
                              <span className="num">
                                {p.stations.map((st) => `${st.widthMm}×${st.countPerRepetition}`).join(' + ')}
                              </span>
                              {matchedAllocQty != null && matchedAllocQty > 0 && (
                                <span className="slit-alloc-pill num">本单 {matchedAllocQty} 卷</span>
                              )}
                              {isPinnedSourceRow && (
                                <span className="slit-alloc-pill num">已固定源</span>
                              )}
                              <span className="sp" />
                              <span className="num muted">
                                已切 {p.usedWidthMm} mm · 余 {p.spareWidthMm} mm
                              </span>
                            </div>
                            <SlittingStripBar
                              motherWidthMm={activeScheme1D.motherWidthMm}
                              leftTrimMm={activeScheme1D.leftTrimMm}
                              rightTrimMm={activeScheme1D.rightTrimMm}
                              stations={p.stations}
                              stripOrderMm={p.stripOrderMm}
                              minWidthMm={widthBounds1D.min}
                              maxWidthMm={widthBounds1D.max}
                              highlightedWidthMm={isRowDimmed ? null : effectiveHighlightWidth1D}
                              dimAll={isRowDimmed}
                              isPinnedSource={isPinnedSourceRow}
                              isPinnedHighlight={highlightProjection.isPinned}
                              onHoverWidth={(w) =>
                                onHoverStrip1D(
                                  w == null ? null : { patternId: p.id, patternIndex: origIdx + 1, widthMm: w }
                                )
                              }
                              onClickWidth={(w) =>
                                onTogglePinStrip1D({
                                  patternId: p.id,
                                  patternIndex: origIdx + 1,
                                  widthMm: w
                                })
                              }
                            />
                          </div>
                        );
                      });
                    })()}
                  </div>

                  {defectSchedules1D.length > 0 && (
                    <div style={{ padding: '0 12px 12px' }}>
                      <div className="sec">实卷避疵车次 ({currentRoll1D?.rollId})</div>
                      <table className="t" style={{ marginTop: 6 }}>
                        <thead>
                          <tr>
                            <th>车次</th>
                            <th className="r">母卷区间 mm</th>
                            <th>排刀组合</th>
                            <th>状态</th>
                          </tr>
                        </thead>
                        <tbody>
                          {defectSchedules1D.map((row) => (
                            <tr key={row.carNo}>
                              <td className="num">#{row.carNo}</td>
                              <td className="r num">{fmtN(row.startY)} ~ {fmtN(row.endY)}</td>
                              <td className="num">{row.comp}</td>
                              <td>{row.avoided ? <span className="tag warn">跳段避疵</span> : <span className="tag ok">连续净区</span>}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              );
            })()}
          </>
        )}
      </div>
    </section>
  );
});
