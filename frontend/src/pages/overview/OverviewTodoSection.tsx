import React, { useState } from 'react';
import { CodeBadge, SegmentedControl, SegmentedOption } from '../../components/ui/MagpiePrimitives';
import { fmtN, shortId } from '../../lib/core/util.js';
import { formatDraftMaterialType, getDraftStatusMeta } from '../workbench/draftInboxApi';
import {
  OverviewSummaryData,
  dimensionLabel,
  formatDraftCountdown,
  priorityBadge,
  schemeStateBadge
} from './overviewDashboardUtils';

export type TodoTabKey = 'orders' | 'drafts' | 'deliverables';

export interface OverviewTodoSectionProps {
  data: OverviewSummaryData;
  loading: boolean;
}

function buildDraftWorkbenchHref(draft: OverviewSummaryData['todos']['pendingDrafts'][number]): string {
  const qs = new URLSearchParams();
  if (draft.target?.taskId) qs.set('taskId', draft.target.taskId);
  if (draft.target?.resultId) qs.set('resultId', draft.target.resultId);
  const id = draft.draftId || draft.id;
  if (id) qs.set('draftId', id);
  const query = qs.toString();
  return query ? `#/workbench?${query}` : '#/workbench';
}

export const OverviewTodoSection: React.FC<OverviewTodoSectionProps> = ({ data, loading }) => {
  const [todoTab, setTodoTab] = useState<TodoTabKey>('orders');

  const deliverableCount =
    data.todos.deliverableSchemes.length + data.todos.pendingRolls.length;

  const todoOptions: SegmentedOption<TodoTabKey>[] = [
    {
      value: 'orders',
      label: '待排订单',
      count: data.workflowCounts.openOrders,
      accent: data.kpis.urgentOrderCount > 0 ? 'amber' : 'default'
    },
    {
      value: 'drafts',
      label: '待确认 AI 草案',
      count: data.workflowCounts.pendingDrafts,
      accent: data.workflowCounts.pendingDrafts > 0 ? 'amber' : 'default'
    },
    {
      value: 'deliverables',
      label: '待交付与待检卷',
      count: deliverableCount,
      accent: 'indigo'
    }
  ];

  return (
    <section className="cp-ov-lower-split" aria-label="近期待办与快速能力入口">
      <div className="cp-ov-card">
        <div className="cp-ov-card-head">
          <h3>近期待办工作台</h3>
          <SegmentedControl<TodoTabKey>
            size="sm"
            options={todoOptions}
            value={todoTab}
            onChange={(val) => setTodoTab(val)}
            ariaLabel="切换近期待办分类"
          />
        </div>

        {loading && !data.todos.openTasks.length && !data.todos.pendingDrafts.length && !deliverableCount ? (
          <div className="cp-ov-empty">正在汇总各业务域待办数据…</div>
        ) : todoTab === 'orders' ? (
          data.todos.openTasks.length === 0 ? (
            <div className="cp-ov-empty">
              <span>当前暂无待排订单，可直接前往新建订单或体验快速下料。</span>
              <a className="btn sm pri" href="#/demands">
                ＋ 新建 / 导入订单
              </a>
            </div>
          ) : (
            <div className="cp-ov-todo-list">
              {data.todos.openTasks.map((task) => {
                const dim = dimensionLabel(task.dimension);
                const pri = priorityBadge(task.priority);
                const ordered = Math.max(1, task.orderedTotal);
                const donePct = Math.min(
                  100,
                  Math.round(((task.completedTotal + task.plannedTotal) / ordered) * 100)
                );
                return (
                  <div key={task.id} className="cp-ov-todo-row">
                    <div className="cp-ov-todo-main">
                      <div className="cp-ov-todo-title-row">
                        <span className="cp-ov-todo-name">{task.name}</span>
                        <CodeBadge>{shortId(task.id)}</CodeBadge>
                        <span className={`tag ${dim.cls}`}>{dim.text}</span>
                        {pri && <span className={`tag ${pri.cls}`}>{pri.text}</span>}
                      </div>
                      <div className="cp-ov-todo-meta num">
                        <span>品号 {task.materialModel}</span>
                        <span>
                          待排 {fmtN(task.openTotal)} {dim.unit} / 共 {fmtN(task.orderedTotal)} {dim.unit}
                        </span>
                        {task.dueDate && <span>交期 {task.dueDate}</span>}
                        <span className="cp-ov-prog-wrap">
                          <span className="cp-ov-prog-bar" aria-hidden="true">
                            <span className="cp-ov-prog-fill" style={{ width: `${donePct}%` }} />
                          </span>
                          <span>{donePct}%</span>
                        </span>
                      </div>
                    </div>
                    <a
                      className="btn sm pri"
                      href={`#/workbench?taskId=${encodeURIComponent(task.id)}`}
                    >
                      去排料 →
                    </a>
                  </div>
                );
              })}
            </div>
          )
        ) : todoTab === 'drafts' ? (
          data.todos.pendingDrafts.length === 0 ? (
            <div className="cp-ov-empty">
              <span>当前没有待人工确认的 AI 排产草案。</span>
              <a className="btn sm" href="#/ai-hub">
                查看 AI 协作状态
              </a>
            </div>
          ) : (
            <div className="cp-ov-todo-list">
              {data.todos.pendingDrafts.map((draft) => {
                const draftId = draft.draftId || draft.id;
                const statusMeta = getDraftStatusMeta(draft.status, draft.stale);
                const countdown = formatDraftCountdown(draft.expiresAt);
                const matLabel = formatDraftMaterialType(draft.target?.materialType);
                return (
                  <div key={draftId} className="cp-ov-todo-row">
                    <div className="cp-ov-todo-main">
                      <div className="cp-ov-todo-title-row">
                        <span className="cp-ov-todo-name">
                          草案 {shortId(draftId)} · {matLabel}
                        </span>
                        <span className={`tag ${statusMeta.tagClass}`}>{statusMeta.label}</span>
                        <span className={`tag ${countdown.tone === 'err' ? 'err' : countdown.tone === 'warn' ? 'warn' : ''}`}>
                          {countdown.label}
                        </span>
                      </div>
                      <div className="cp-ov-todo-meta num">
                        <span>任务 {draft.target?.taskId ? shortId(draft.target.taskId) : '未绑定'}</span>
                        <span>材料 {draft.target?.materialId || '虚拟新母卷'}</span>
                        <span>零自动扣库 · 需人工核对后确认</span>
                      </div>
                    </div>
                    <a className="btn sm pri" href={buildDraftWorkbenchHref(draft)}>
                      工作台核对 →
                    </a>
                  </div>
                );
              })}
            </div>
          )
        ) : deliverableCount === 0 ? (
          <div className="cp-ov-empty">
            <span>暂无待导出交付方案或待质检母卷。</span>
            <a className="btn sm" href="#/results">
              查看历史方案与工单
            </a>
          </div>
        ) : (
          <div className="cp-ov-todo-list">
            {data.todos.deliverableSchemes.map((sch) => {
              const badge = schemeStateBadge(sch.state);
              const dim = dimensionLabel(sch.dimension);
              return (
                <div key={sch.id} className="cp-ov-todo-row">
                  <div className="cp-ov-todo-main">
                    <div className="cp-ov-todo-title-row">
                      <span className="cp-ov-todo-name">{sch.title || sch.id}</span>
                      <CodeBadge>{sch.id}</CodeBadge>
                      <span className={`tag ${badge.cls}`}>{badge.text}</span>
                      <span className={`tag ${dim.cls}`}>{dim.text}</span>
                    </div>
                    <div className="cp-ov-todo-meta num">
                      <span>{sch.taskName || sch.materialModel}</span>
                      <span>
                        {fmtN(sch.widthMm, 1)} × {fmtN(sch.occupiedLengthMm, 1)} mm
                      </span>
                      <span>利用率 {fmtN(sch.utilizationPct, 1)}%</span>
                    </div>
                  </div>
                  <a className="btn sm" href={`#/results/${encodeURIComponent(sch.id)}`}>
                    去导出 / 交付 →
                  </a>
                </div>
              );
            })}
            {data.todos.pendingRolls.map((roll) => (
              <div key={roll.rollId} className="cp-ov-todo-row">
                <div className="cp-ov-todo-main">
                  <div className="cp-ov-todo-title-row">
                    <span className="cp-ov-todo-name">待检母卷 {roll.rollId}</span>
                    <span className="tag warn">PENDING 待验布</span>
                  </div>
                  <div className="cp-ov-todo-meta num">
                    <span>品号 {roll.rollModel}</span>
                    <span>
                      门幅 {fmtN(roll.widthMm, 1)} mm · 总长 {fmtN(roll.totalLengthM, 1)} m
                    </span>
                    {roll.batchNo && <span>缸号 {roll.batchNo}</span>}
                  </div>
                </div>
                <a className="btn sm" href={`#/inspection/${encodeURIComponent(roll.rollId)}`}>
                  去验布放行 →
                </a>
              </div>
            ))}
          </div>
        )}
      </div>

      <div className="cp-ov-side-stack">
        <article className="cp-ov-card cp-ov-lane-card" data-testid="ov-zero-stock-lane">
          <div className="cp-ov-flow-top">
            <span className="cp-ov-flow-step">
              <span className="cp-ov-flow-num">⚡</span>
              零库存 3 步快速下料快车道
            </span>
            <span className="tag ok">免建仓库即可用</span>
          </div>
          <p className="cp-ov-flow-desc">
            不做仓库台账与入库单据，也能完整跑通核心下料闭环：直接采用虚拟新母卷排料并导出机台文件。
          </p>
          <div className="cp-ov-lane-steps">
            <div className="cp-ov-lane-step">
              <b>1. 建单/导单</b>
              <span>支持 Excel / DXF</span>
            </div>
            <div className="cp-ov-lane-step">
              <b>2. 虚拟卷秒排</b>
              <span>无需预先建库</span>
            </div>
            <div className="cp-ov-lane-step">
              <b>3. 导出机台</b>
              <span>DXF / NC / A4 工单</span>
            </div>
          </div>
          <div className="cp-ov-cap-actions">
            <a className="mp-ghost-btn mp-ghost-sm" href="#/demands">
              先建/导订单
            </a>
            <a className="btn sm pri" href="#/workbench">
              立即进入快速下料 →
            </a>
          </div>
        </article>

        <article className="cp-ov-card cp-ov-lane-card" data-testid="ov-capabilities-card">
          <div className="cp-ov-flow-top">
            <span className="cp-ov-flow-step">系统能力与 AI 协作状态</span>
            <span className={`tag ${data.kpis.engineOk ? 'ok' : 'warn'}`}>
              {data.kpis.engineOk ? '引擎在线' : '引擎连接中'}
            </span>
          </div>
          <div className="cp-ov-cap-grid">
            <span className={`tag ${data.capabilities.nesting2d ? 'ok' : ''}`}>2D 矩形直刀排料</span>
            <span className={`tag ${data.capabilities.contour2d ? 'ok' : 'kind'}`}>
              2D 异形带孔套排
            </span>
            <span className={`tag ${data.capabilities.slitting1d ? 'ok' : ''}`}>1D 分切多刀配刀</span>
            <span className="tag kind">MCP 25 工具 / 草案审核</span>
            <span className="tag">CAM 导出（DXF / PLT / NC）</span>
          </div>
          <div className="cp-ov-cap-actions">
            <a className="mp-ghost-btn mp-ghost-sm" href="#/showcase">
              示例沙盒体验
            </a>
            <a className="btn sm soft-accent" href="#/ai-hub">
              AI 协作中心 →
            </a>
          </div>
        </article>
      </div>
    </section>
  );
};
