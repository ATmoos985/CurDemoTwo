import React, { RefObject, useEffect, useMemo, useRef, useState } from 'react';
import type {
  DemandCluster,
  DemandFamilySummary,
  DemandItem,
  ShapeGeometry
} from '../../store/studioTypes';
import { useActiveDemands2D, useWorkbenchSidebarClusters } from '../../store/selectors';
import { formatPartRuleTags } from '../../lib/domain/nesting-request-adapter.js';
import { NumberInput } from '../../components/ui/NumberInput';
import { CollapseLeftIcon } from '../../components/ui/LayoutIcons';
import { DemandRowView, OverviewStats } from './workbenchTypes';

const DemandShapeThumb: React.FC<{
  width: number;
  length: number;
  shape?: ShapeGeometry;
  done?: boolean;
}> = ({ width, length, shape, done }) => {
  const stroke = done ? '#10b981' : '#5b61f6';
  const fill = done ? 'rgba(16, 185, 129, 0.12)' : 'rgba(91, 97, 246, 0.1)';
  if (shape?.type === 'POLYGON' && shape.vertices && shape.vertices.length >= 3) {
    const sw = Math.max(1, shape.width || width);
    const sh = Math.max(1, shape.height || length);
    const scale = Math.min(16 / sw, 16 / sh);
    const ox = (22 - sw * scale) / 2;
    const oy = (22 - sh * scale) / 2;
    const pts = shape.vertices
      .map((p) => `${(ox + p.x * scale).toFixed(1)},${(oy + p.y * scale).toFixed(1)}`)
      .join(' ');
    return (
      <svg className="wb-row-thumb" viewBox="0 0 22 22" width={22} height={22} aria-hidden="true">
        <polygon
          points={pts}
          fill={fill}
          stroke={stroke}
          strokeWidth="1.25"
          strokeLinejoin="round"
        />
      </svg>
    );
  }
  const w = Math.max(1, width);
  const h = Math.max(1, length);
  const scale = Math.min(15 / w, 15 / h);
  const rw = Math.max(4, w * scale);
  const rh = Math.max(4, h * scale);
  const rx = (22 - rw) / 2;
  const ry = (22 - rh) / 2;
  return (
    <svg className="wb-row-thumb" viewBox="0 0 22 22" width={22} height={22} aria-hidden="true">
      <rect
        x={rx}
        y={ry}
        width={rw}
        height={rh}
        rx={1.5}
        fill={fill}
        stroke={stroke}
        strokeWidth="1.25"
      />
    </svg>
  );
};

export interface WorkbenchDemandSidebarProps {
  leftPaneRef: RefObject<HTMLElement | null>;
  collapsed?: boolean;
  onCollapse?: () => void;
  is2D: boolean;
  demandSourceTab: 'POOL' | 'TEMPLATE';
  setDemandSourceTab: (tab: 'POOL' | 'TEMPLATE') => void;
  filteredPoolFamilies: DemandFamilySummary[];
  filteredClusters?: DemandCluster[];
  loadedTaskId: string | null;
  loadedTaskName: string;
  slitLoadedTaskId: string | null;
  slitLoadedTaskName: string;
  loadDemandFamilyIntoWorkbench: (fam: DemandFamilySummary) => void;
  onClearConfirmSummary: () => void;
  quickCluster?: DemandCluster | undefined;
  quickCounts?: Record<string, number>;
  setActiveClusterQuickId?: (id: string) => void;
  setClusterCount?: (clusterId: string, size: string, count: number) => void;
  loadClusterInto2D: (clusterId: string, append: boolean) => void;
  loadClusterInto1D: (clusterId: string, append: boolean) => void;
  overviewStats: OverviewStats;
  demandRowsView: DemandRowView[];
  activeHighlightKey: string | null;
  pinnedDemandKey: string | null;
  highlightedDemandKeys: Set<string>;
  demandBadgeByKey: Map<string, string>;
  isHighlightPinned: boolean;
  highlightMode: 'NONE' | 'DEMAND' | 'STRIP_1D';
  setHoveredDemandKey: (key: string | null) => void;
  onTogglePinDemand: (key: string) => void;
  onClearPinnedHighlight: () => void;
  filterLinkedOrdersOnly: boolean;
  onToggleFilterLinkedOrdersOnly: () => void;
  onOpenOverview: (tab: 'progress' | 'edit') => void;
  onAddBlankDemand: () => void;
  activeDemands2D?: DemandItem[];
}

export const WorkbenchDemandSidebar: React.FC<WorkbenchDemandSidebarProps> = React.memo(({
  leftPaneRef,
  collapsed = false,
  onCollapse,
  is2D,
  demandSourceTab,
  setDemandSourceTab,
  filteredPoolFamilies,
  filteredClusters: propFilteredClusters,
  loadedTaskId,
  loadedTaskName,
  slitLoadedTaskId,
  slitLoadedTaskName,
  loadDemandFamilyIntoWorkbench,
  onClearConfirmSummary,
  quickCluster: propQuickCluster,
  quickCounts: propQuickCounts,
  setActiveClusterQuickId: propSetActiveClusterQuickId,
  setClusterCount: propSetClusterCount,
  loadClusterInto2D,
  loadClusterInto1D,
  overviewStats,
  demandRowsView,
  activeHighlightKey,
  pinnedDemandKey,
  highlightedDemandKeys,
  demandBadgeByKey,
  isHighlightPinned,
  highlightMode,
  setHoveredDemandKey,
  onTogglePinDemand,
  onClearPinnedHighlight,
  filterLinkedOrdersOnly,
  onToggleFilterLinkedOrdersOnly,
  onOpenOverview,
  onAddBlankDemand,
  activeDemands2D
}) => {
  const storeDemands2D = useActiveDemands2D();
  const { clusters: storeClusters, clusterSelections, setClusterCount: storeSetClusterCount } = useWorkbenchSidebarClusters();
  const [localQuickClusterId, setLocalQuickClusterId] = useState('DXF_1226');
  const setActiveClusterQuickId = propSetActiveClusterQuickId ?? setLocalQuickClusterId;
  const setClusterCount = propSetClusterCount ?? storeSetClusterCount;
  const filteredClusters = useMemo(
    () => propFilteredClusters ?? storeClusters.filter((c) => c.dimension === (is2D ? '2D' : '1D')),
    [propFilteredClusters, storeClusters, is2D]
  );
  const quickCluster = useMemo(
    () => propQuickCluster ?? (filteredClusters.find((c) => c.id === localQuickClusterId) || filteredClusters[0]),
    [propQuickCluster, filteredClusters, localQuickClusterId]
  );
  const quickCounts =
    propQuickCounts ?? ((quickCluster && clusterSelections[quickCluster.id]) || quickCluster?.defaultSizeCounts || {});
  const resolvedDemands2D = activeDemands2D ?? storeDemands2D;
  const demandById = useMemo(
    () => new Map<number, DemandItem>(resolvedDemands2D.map((d) => [d.id, d])),
    [resolvedDemands2D]
  );
  const demandListRef = useRef<HTMLDivElement | null>(null);
  const lastScrolledLinkedRef = useRef<string>('');

  useEffect(() => {
    if (!isHighlightPinned || highlightMode !== 'STRIP_1D' || highlightedDemandKeys.size === 0) {
      lastScrolledLinkedRef.current = '';
      return;
    }
    const scrollKey = [...highlightedDemandKeys].join('|');
    if (lastScrolledLinkedRef.current === scrollKey) return;
    lastScrolledLinkedRef.current = scrollKey;

    if (!demandListRef.current) return;
    const rows = demandListRef.current.querySelectorAll<HTMLElement>('[data-demand-key]');
    for (const el of rows) {
      if (el.dataset.demandKey && highlightedDemandKeys.has(el.dataset.demandKey)) {
        el.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
        break;
      }
    }
  }, [isHighlightPinned, highlightMode, highlightedDemandKeys]);

  const visibleDemandRows =
    isHighlightPinned && highlightMode === 'STRIP_1D' && filterLinkedOrdersOnly
      ? demandRowsView.filter((r) => highlightedDemandKeys.has(r.key))
      : demandRowsView;

  return (
    <section
      ref={leftPaneRef}
      className={`pane studio-left ${collapsed ? 'is-collapsed' : ''}`}
      aria-hidden={collapsed || undefined}
    >
      <div className="pane-h">
        <span>需求</span>
        <span className="sp" />
        <a href="#/demands" className="link-btn" tabIndex={collapsed ? -1 : undefined}>
          ＋ 新建
        </a>
        <a href="#/demand-library" className="link-btn" tabIndex={collapsed ? -1 : undefined}>
          需求库
        </a>
        {onCollapse && (
          <button
            type="button"
            className="wb-pane-collapse-btn"
            onClick={onCollapse}
            aria-label="收起需求栏"
            title="收起需求栏 (Alt+[)"
            tabIndex={collapsed ? -1 : undefined}
          >
            <CollapseLeftIcon />
          </button>
        )}
      </div>

      <div className="pane-b">
        {/* Source Switcher */}
        <div className="wb-source-box">
          <div className="seg">
            <button
              type="button"
              className={demandSourceTab === 'POOL' ? 'on' : ''}
              onClick={() => setDemandSourceTab('POOL')}
            >
              需求族 ({filteredPoolFamilies.length})
            </button>
            <button
              type="button"
              className={demandSourceTab === 'TEMPLATE' ? 'on' : ''}
              onClick={() => setDemandSourceTab('TEMPLATE')}
            >
              模板 ({filteredClusters.length})
            </button>
          </div>

          {demandSourceTab === 'POOL' ? (
            filteredPoolFamilies.length > 0 ? (
              <>
                <select
                  className="field"
                  style={{ width: '100%' }}
                  value={(is2D ? loadedTaskId : slitLoadedTaskId) || ''}
                  onChange={(e) => {
                    const fam = filteredPoolFamilies.find((f) => f.id === e.target.value);
                    if (fam) {
                      loadDemandFamilyIntoWorkbench(fam);
                      onClearConfirmSummary();
                    }
                  }}
                >
                  <option value="">选择需求族…</option>
                  {filteredPoolFamilies.map((f) => (
                    <option key={f.id} value={f.id}>
                      {f.name} · 余 {f.openTotal}/{f.orderedTotal}
                    </option>
                  ))}
                </select>
                {(is2D ? loadedTaskName : slitLoadedTaskName) && (
                  <div className="wb-source-meta">
                    已关联：<b>{is2D ? loadedTaskName : slitLoadedTaskName}</b>
                  </div>
                )}
              </>
            ) : (
              <div className="wb-source-meta">
                暂无需求族，可去 <a href="#/demands">需求池</a> 创建或切换模板
              </div>
            )
          ) : (
            quickCluster && (
              <>
                <select
                  className="field"
                  style={{ width: '100%' }}
                  value={quickCluster.id}
                  onChange={(e) => setActiveClusterQuickId(e.target.value)}
                >
                  {filteredClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
                </select>
                <div className="cluster-quick-sizes">
                  {quickCluster.availableSizes.map((sz) => (
                    <label key={sz} className={(quickCounts[sz] || 0) > 0 ? 'on' : ''}>
                      <span>{sz}</span>
                      <NumberInput
                        min={0}
                        max={100}
                        fallback={0}
                        integer
                        value={quickCounts[sz] ?? 0}
                        onValueChange={(v) => setClusterCount(quickCluster.id, sz, v)}
                      />
                    </label>
                  ))}
                </div>
                <div className="cluster-quick-btns">
                  <button
                    type="button"
                    className="btn sm soft-accent"
                    style={{ flex: 1, justifyContent: 'center' }}
                    onClick={() => {
                      onClearConfirmSummary();
                      if (is2D) loadClusterInto2D(quickCluster.id, false);
                      else loadClusterInto1D(quickCluster.id, false);
                    }}
                  >
                    载入
                  </button>
                  <button
                    type="button"
                    className="btn sm"
                    onClick={() => {
                      if (is2D) loadClusterInto2D(quickCluster.id, true);
                      else loadClusterInto1D(quickCluster.id, true);
                    }}
                  >
                    ＋ 追加
                  </button>
                </div>
              </>
            )
          )}
        </div>

        {/* Compact Progress Summary Strip */}
        <div className="wb-summary-strip">
          <div className="wb-summary-top">
            <div className="wb-summary-nums num">
              <span>
                已排 <b>{overviewStats.settled + overviewStats.cand}</b>/{overviewStats.ordered}
              </span>
              {overviewStats.uncut === 0 ? (
                <span className="is-ok">已排齐</span>
              ) : (
                <span>
                  余 {overviewStats.afterCandUncut}
                  {overviewStats.unit}
                </span>
              )}
            </div>
            <button
              type="button"
              className="wb-overview-trigger"
              onClick={() => onOpenOverview('progress')}
            >
              具体需求概览
            </button>
          </div>
          <div className="wb-mini-prog" aria-label={`总体进度 ${overviewStats.pct}%`}>
            <i
              className="seg-done"
              style={{
                width: `${
                  overviewStats.ordered > 0
                    ? Math.min(100, (overviewStats.done / overviewStats.ordered) * 100)
                    : 0
                }%`
              }}
            />
            <i
              className="seg-plan"
              style={{
                width: `${
                  overviewStats.ordered > 0
                    ? Math.min(
                        100 - (overviewStats.done / overviewStats.ordered) * 100,
                        (overviewStats.planned / overviewStats.ordered) * 100
                      )
                    : 0
                }%`
              }}
            />
            {overviewStats.cand > 0 && (
              <i
                className="seg-cand"
                style={{
                  width: `${
                    overviewStats.ordered > 0
                      ? Math.min(
                          100 - (overviewStats.settled / overviewStats.ordered) * 100,
                          (overviewStats.cand / overviewStats.ordered) * 100
                        )
                      : 0
                  }%`
                }}
              />
            )}
          </div>
        </div>

        {/* List Section Header */}
        <div className="wb-list-toolbar">
          <span className="num">规格 · {demandRowsView.length}</span>
          <div className="wb-list-toolbar-actions">
            <button
              type="button"
              className="wb-tiny-ghost"
              onClick={() => onOpenOverview('edit')}
            >
              编辑
            </button>
            <button type="button" className="wb-tiny-ghost" onClick={onAddBlankDemand}>
              ＋ 新增
            </button>
          </div>
        </div>

        {isHighlightPinned && highlightMode !== 'NONE' && (
          <div className="wb-sidebar-pin-bar" role="status">
            <span className="wb-sidebar-pin-text num">
              {highlightMode === 'DEMAND' ? (
                '已固定 1 项'
              ) : (
                <>
                  已关联 <b>{highlightedDemandKeys.size}</b> 单
                </>
              )}
            </span>
            <span className="sp" />
            {highlightMode === 'STRIP_1D' && (
              <button
                type="button"
                className={`wb-tiny-ghost${filterLinkedOrdersOnly ? ' is-active' : ''}`}
                aria-pressed={filterLinkedOrdersOnly}
                onClick={onToggleFilterLinkedOrdersOnly}
              >
                仅看关联
              </button>
            )}
            <button type="button" className="wb-tiny-ghost" onClick={onClearPinnedHighlight}>
              取消
            </button>
          </div>
        )}

        {/* Magpie Single-Card Flat Demand List */}
        <div ref={demandListRef} className="wb-demand-list" role="list" aria-label="逐项需求完成进度列表">
          {visibleDemandRows.length === 0 ? (
            <div className="empty" style={{ padding: 20 }}>
              {demandRowsView.length === 0 ? '暂无需求规格' : '当前无关联订单'}
            </div>
          ) : (
            visibleDemandRows.map((row) => {
              const settledRow = row.done + row.planned;
              const donePct = Math.min(100, (row.done / row.ordered) * 100);
              const planPct = Math.min(100 - donePct, (row.planned / row.ordered) * 100);
              const candPct = Math.min(
                100 - donePct - planPct,
                (row.cand / row.ordered) * 100
              );
              const isFinished = row.uncut === 0;
              const isHighlighted = highlightedDemandKeys.has(row.key) || activeHighlightKey === row.key;
              const isPinnedRow = isHighlightPinned && pinnedDemandKey === row.key;
              const isDimmedRow = isHighlightPinned && !isHighlighted;
              const badgeText = demandBadgeByKey.get(row.key);
              const ruleTags = is2D ? formatPartRuleTags(demandById.get(Number(row.rawId))) : [];
              const displayFilled = settledRow + row.cand;

              return (
                <div
                  key={row.key}
                  data-demand-key={row.key}
                  role="listitem"
                  aria-pressed={isPinnedRow}
                  className={`wb-demand-prog-row ${
                    isFinished ? 'is-done' : row.cand > 0 ? 'is-cand' : 'is-open'
                  }${isHighlighted ? ' is-highlighted' : ''}${isPinnedRow ? ' is-pinned' : ''}${
                    isDimmedRow ? ' is-dimmed' : ''
                  }`}
                  onMouseEnter={() => setHoveredDemandKey(row.key)}
                  onMouseLeave={() => setHoveredDemandKey(null)}
                  onClick={() => onTogglePinDemand(row.key)}
                >
                  <div className="wb-row-main">
                    <DemandShapeThumb
                      width={row.width}
                      length={row.length}
                      shape={row.shape}
                      done={isFinished}
                    />
                    <div className="wb-row-info">
                      <span className="wb-row-name" title={row.name}>
                        {row.name}
                      </span>
                      <span className="wb-row-dim num">
                        {row.compactDim}
                        {row.directionLabel && (
                          <span className="muted" style={{ marginLeft: 4 }}>
                            · {row.directionLabel}
                          </span>
                        )}
                        {row.sourceTaskName && (
                          <span
                            className="wb-source-badge"
                            title={`来源需求族：${row.sourceTaskName}${row.sourceLineId != null ? ` (#${row.sourceLineId})` : ''}`}
                          >
                            {row.sourceTaskName}
                            {row.sourceLineId != null ? ` #${row.sourceLineId}` : ''}
                          </span>
                        )}
                        {isPinnedRow && <span className="wb-row-pin-tag">已固定</span>}
                        {badgeText && <span className="wb-row-alloc-pill">{badgeText}</span>}
                        {ruleTags.map((tag) => (
                          <span key={tag} className="wb-source-badge num" style={{ marginLeft: 4 }}>
                            {tag}
                          </span>
                        ))}
                      </span>
                    </div>
                    <span
                      className={`wb-row-count num ${
                        isFinished ? 'is-done' : row.cand > 0 ? 'is-cand' : ''
                      }`}
                    >
                      {isFinished && (
                        <svg
                          className="wb-row-check"
                          viewBox="0 0 16 16"
                          fill="none"
                          aria-hidden="true"
                        >
                          <path
                            d="M3.5 8.5L6.5 11.5L12.5 4.8"
                            stroke="currentColor"
                            strokeWidth="1.8"
                            strokeLinecap="round"
                            strokeLinejoin="round"
                          />
                        </svg>
                      )}
                      {displayFilled}/{row.ordered}
                    </span>
                  </div>
                  <div className="wb-mini-prog" aria-hidden="true">
                    <i className="seg-done" style={{ width: `${donePct}%` }} />
                    <i className="seg-plan" style={{ width: `${planPct}%` }} />
                    {candPct > 0 && <i className="seg-cand" style={{ width: `${candPct}%` }} />}
                  </div>
                </div>
              );
            })
          )}
        </div>
      </div>
    </section>
  );
});
