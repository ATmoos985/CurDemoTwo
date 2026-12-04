import React, { useState } from 'react';
import type { DemandItem, SlittingOrderLine } from '../../store/studioTypes';
import { ModalDialog } from '../../components/ModalDialog';
import { NumberInput } from '../../components/ui/NumberInput';
import { fmtN } from '../../lib/core/util.js';
import { formatPartRuleTags } from '../../lib/domain/nesting-request-adapter.js';
import { DemandRowView, OverviewStats } from './workbenchTypes';

export interface DemandOverviewModalProps {
  open: boolean;
  onClose: () => void;
  overviewTab: 'progress' | 'edit';
  setOverviewTab: (tab: 'progress' | 'edit') => void;
  is2D: boolean;
  loadedTaskName: string;
  slitLoadedTaskName: string;
  materialModel2D: string;
  slitMaterialModel: string;
  overviewStats: OverviewStats;
  demandRowsView: DemandRowView[];
  taskSchemes: any[];
  activeDemands2D: DemandItem[];
  updateDemand2D: (id: number, patch: Partial<DemandItem>) => void;
  removeDemand2D: (id: number) => void;
  addBlankDemand2D: () => void;
  slitOrders: SlittingOrderLine[];
  updateSlitOrder: (id: string, patch: Partial<SlittingOrderLine>) => void;
  removeSlitOrder: (id: string) => void;
  addSlitOrder: () => void;
}

export const DemandOverviewModal: React.FC<DemandOverviewModalProps> = ({
  open,
  onClose,
  overviewTab,
  setOverviewTab,
  is2D,
  loadedTaskName,
  slitLoadedTaskName,
  materialModel2D,
  slitMaterialModel,
  overviewStats,
  demandRowsView,
  taskSchemes,
  activeDemands2D,
  updateDemand2D,
  removeDemand2D,
  addBlankDemand2D,
  slitOrders,
  updateSlitOrder,
  removeSlitOrder,
  addSlitOrder
}) => {
  const [craftEditOpen, setCraftEditOpen] = useState(false);
  const demandById = new Map<number, DemandItem>(activeDemands2D.map((d) => [d.id, d]));

  return (
    <ModalDialog
      open={open}
      title={`本次具体需求概览 · ${
        (is2D ? loadedTaskName : slitLoadedTaskName) || '当前排程批次'
      }`}
      onClose={onClose}
      maxWidth={960}
    >
      <div className="wb-overview-modal">
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 10,
            marginBottom: 12
          }}
        >
          <div className="seg" role="group" aria-label="概览与编辑切换">
            <button
              type="button"
              className={overviewTab === 'progress' ? 'on' : ''}
              onClick={() => setOverviewTab('progress')}
            >
              切制情况与批次总览
            </button>
            <button
              type="button"
              className={overviewTab === 'edit' ? 'on' : ''}
              onClick={() => setOverviewTab('edit')}
            >
              编辑需求规格明细 ({demandRowsView.length})
            </button>
          </div>
          <div className="muted num" style={{ fontSize: 12 }}>
            物料品号：<b>{is2D ? materialModel2D : slitMaterialModel}</b> · 净面积：{' '}
            <b>{fmtN(overviewStats.totalAreaM2, 2)} m²</b>
          </div>
        </div>

        {overviewTab === 'progress' ? (
          <>
            <div className="wb-overview-kpis num">
              <div className="wb-ov-kpi">
                <small>需求总量 ({overviewStats.itemCount} 项)</small>
                <b>
                  {overviewStats.ordered} <em>{overviewStats.unit}</em>
                </b>
              </div>
              <div className="wb-ov-kpi ok">
                <small>已实切合格</small>
                <b>
                  {overviewStats.done} <em>{overviewStats.unit}</em>
                </b>
              </div>
              <div className="wb-ov-kpi plan">
                <small>已锁方案待切</small>
                <b>
                  {overviewStats.planned} <em>{overviewStats.unit}</em>
                </b>
              </div>
              <div className="wb-ov-kpi cand">
                <small>当前候选拟切</small>
                <b>
                  +{overviewStats.cand} <em>{overviewStats.unit}</em>
                </b>
              </div>
              <div className={`wb-ov-kpi ${overviewStats.uncut > 0 ? 'warn' : 'ok'}`}>
                <small>剩余未切缺口</small>
                <b>
                  {overviewStats.uncut}{' '}
                  <em>
                    {overviewStats.unit}
                    {overviewStats.cand > 0 ? ` (选定后余 ${overviewStats.afterCandUncut})` : ''}
                  </em>
                </b>
              </div>
            </div>

            {taskSchemes.length > 0 && (
              <div style={{ marginBottom: 14 }}>
                <div className="sec" style={{ margin: '0 0 6px' }}>
                  已选定排程切次记录（共 {taskSchemes.length} 次方案）
                </div>
                <table className="t">
                  <thead>
                    <tr>
                      <th>排程方案号</th>
                      <th>采用算法与规格</th>
                      <th>绑定母卷 / 模式</th>
                      <th className="r">排入数量</th>
                      <th className="r">利用率</th>
                      <th>执行状态</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {taskSchemes.map((entry: any) => {
                      const s = entry.scheme;
                      return (
                        <tr key={s.id}>
                          <td className="num" style={{ fontWeight: 600 }}>
                            {s.id}
                          </td>
                          <td>{s.title}</td>
                          <td className="num">
                            {s.rollId || s.remnantId || `虚拟新母卷 W${s.widthMm}`}
                          </td>
                          <td className="r num">{s.placedCount}</td>
                          <td className="r num">{s.utilizationPct}%</td>
                          <td>
                            <span
                              className={`tag ${
                                s.state === 'COMPLETED'
                                  ? 'ok'
                                  : s.state === 'CANCELLED'
                                  ? ''
                                  : 'run'
                              }`}
                            >
                              {s.state === 'COMPLETED'
                                ? '已完工记账'
                                : s.state === 'READY_TO_CUT'
                                ? '已锁实卷待切'
                                : s.state === 'AWAITING_ROLL'
                                ? '待绑实卷'
                                : s.state === 'DISPATCHED_MES'
                                ? '已下发 MES'
                                : '已作废'}
                            </span>
                          </td>
                          <td>
                            <a
                              className="btn sm"
                              href={`#/results/${encodeURIComponent(s.id)}`}
                              onClick={onClose}
                            >
                              查看结果
                            </a>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}

            <div className="sec" style={{ margin: '0 0 6px' }}>
              逐项具体需求切制明细（共 {demandRowsView.length} 种规格）
            </div>
            <div style={{ maxHeight: 380, overflowY: 'auto' }}>
              <table className="t">
                <thead>
                  <tr>
                    <th>#</th>
                    <th>需求部件 / 订单行名称</th>
                    <th>规格尺寸</th>
                    <th>工艺/丝缕</th>
                    <th className="r">总需求</th>
                    <th className="r">已实切</th>
                    <th className="r">已排锁</th>
                    <th className="r">本轮拟切</th>
                    <th className="r">剩余未切</th>
                    <th style={{ minWidth: 150 }}>完成进度</th>
                  </tr>
                </thead>
                <tbody>
                  {demandRowsView.map((r) => {
                    const donePct = Math.min(100, (r.done / r.ordered) * 100);
                    const planPct = Math.min(100 - donePct, (r.planned / r.ordered) * 100);
                    const candPct = Math.min(100 - donePct - planPct, (r.cand / r.ordered) * 100);
                    const settledPct = Math.min(
                      100,
                      Math.round(((r.done + r.planned) / r.ordered) * 100)
                    );
                    return (
                      <tr key={r.key}>
                        <td className="num muted">{r.index}</td>
                        <td style={{ fontWeight: 600 }}>
                          {r.name}
                          {r.sourceTaskName && (
                            <div className="muted" style={{ fontSize: 11, fontWeight: 400 }}>
                              来源需求族：{r.sourceTaskName}
                              {r.sourceLineId != null ? ` · 行 #${r.sourceLineId}` : ''}
                            </div>
                          )}
                        </td>
                        <td className="num">{r.specText}</td>
                        <td>
                          <span className="muted" style={{ fontSize: 11.5 }}>
                            {r.kindText}
                          </span>
                          {is2D && (() => {
                            const tags = formatPartRuleTags(demandById.get(Number(r.rawId)));
                            return tags.length > 0 ? (
                              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 3, marginTop: 3 }}>
                                {tags.map((t) => (
                                  <span key={t} className="tag kind num" style={{ fontSize: 10 }}>{t}</span>
                                ))}
                              </div>
                            ) : null;
                          })()}
                        </td>
                        <td className="r num">{r.ordered}</td>
                        <td className="r num" style={{ color: '#059669', fontWeight: 600 }}>
                          {r.done}
                        </td>
                        <td className="r num" style={{ color: '#4338ca', fontWeight: 600 }}>
                          {r.planned}
                        </td>
                        <td className="r num" style={{ color: '#5b61f6' }}>
                          {r.cand > 0 ? `+${r.cand}` : '—'}
                        </td>
                        <td
                          className="r num"
                          style={{
                            color: r.uncut > 0 ? '#52525b' : 'var(--ok)',
                            fontWeight: 650
                          }}
                        >
                          {r.uncut > 0 ? r.uncut : '0'}
                        </td>
                        <td>
                          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                            <div className="wb-mini-prog" style={{ flex: 1 }}>
                              <i className="seg-done" style={{ width: `${donePct}%` }} />
                              <i className="seg-plan" style={{ width: `${planPct}%` }} />
                              {candPct > 0 && (
                                <i className="seg-cand" style={{ width: `${candPct}%` }} />
                              )}
                            </div>
                            <span className="num muted" style={{ fontSize: 11, width: 34 }}>
                              {settledPct}%
                            </span>
                          </div>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </>
        ) : (
          <div>
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'center',
                gap: 8,
                flexWrap: 'wrap',
                marginBottom: 8
              }}
            >
              <span className="muted" style={{ fontSize: 12 }}>
                调整待切余量、规格尺寸、方向规则（0° 单向 / 180° 对倒 / 90°）或新增部件
              </span>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                {is2D && activeDemands2D.length > 0 && (
                  <>
                    <button
                      type="button"
                      className="btn sm"
                      title="将当前列表全部裁片设为严格 0° 单向"
                      onClick={() =>
                        activeDemands2D.forEach((d) =>
                          updateDemand2D(d.id, { allowRotation: false, allowHalfTurn: false })
                        )
                      }
                    >
                      全部 0° 单向
                    </button>
                    <button
                      type="button"
                      className="btn sm"
                      title="将当前列表全部裁片设为允许 180° 对倒"
                      onClick={() =>
                        activeDemands2D.forEach((d) =>
                          updateDemand2D(d.id, { allowRotation: false, allowHalfTurn: true })
                        )
                      }
                    >
                      全部允许 180°
                    </button>
                    <button
                      type="button"
                      className="btn sm"
                      title="将当前列表全部裁片设为允许 90° 旋转"
                      onClick={() =>
                        activeDemands2D.forEach((d) =>
                          updateDemand2D(d.id, { allowRotation: true, allowHalfTurn: false })
                        )
                      }
                    >
                      全部允许 90°
                    </button>
                  </>
                )}
                <button
                  type="button"
                  className="btn sm pri"
                  onClick={() => (is2D ? addBlankDemand2D() : addSlitOrder())}
                >
                  {is2D ? '＋ 新增二维裁片规格' : '＋ 新增一维分条规格'}
                </button>
                {is2D && (
                  <button
                    type="button"
                    className={`btn sm ${craftEditOpen ? 'soft-accent' : ''}`}
                    aria-expanded={craftEditOpen}
                    onClick={() => setCraftEditOpen((v) => !v)}
                  >
                    单件契约字段
                  </button>
                )}
              </div>
            </div>
            <div style={{ maxHeight: 420, overflowY: 'auto' }}>
              {is2D ? (
                <table className="t">
                  <thead>
                    <tr>
                      <th>#</th>
                      <th>部件名称</th>
                      <th className="r">宽 mm</th>
                      <th className="r">长 mm</th>
                      <th className="r">待切数量</th>
                      <th>方向规则</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {activeDemands2D.map((d, idx) => {
                      const isPoly = d.shape?.type === 'POLYGON';
                      const ruleTags = formatPartRuleTags(d);
                      return (
                        <React.Fragment key={d.id}>
                          <tr>
                            <td className="num muted">{idx + 1}</td>
                            <td>
                              <input
                                className="field"
                                style={{ width: '100%' }}
                                value={d.name}
                                onChange={(e) => updateDemand2D(d.id, { name: e.target.value })}
                              />
                              {ruleTags.length > 0 && (
                                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 3, marginTop: 3 }}>
                                  {ruleTags.map((t) => (
                                    <span key={t} className="tag kind num" style={{ fontSize: 10 }}>{t}</span>
                                  ))}
                                </div>
                              )}
                            </td>
                            <td className="r num">
                              {isPoly ? (
                                fmtN(d.width, 1)
                              ) : (
                                <NumberInput
                                  className="field num"
                                  style={{ width: 90, textAlign: 'right' }}
                                  min={1}
                                  value={d.width}
                                  onValueChange={(v) => updateDemand2D(d.id, { width: v })}
                                />
                              )}
                            </td>
                            <td className="r num">
                              {isPoly ? (
                                fmtN(d.length, 1)
                              ) : (
                                <NumberInput
                                  className="field num"
                                  style={{ width: 90, textAlign: 'right' }}
                                  min={1}
                                  value={d.length}
                                  onValueChange={(v) => updateDemand2D(d.id, { length: v })}
                                />
                              )}
                            </td>
                            <td className="r">
                              <NumberInput
                                min={0}
                                max={5000}
                                fallback={0}
                                integer
                                className="field num"
                                style={{ width: 84, textAlign: 'right' }}
                                value={d.quantity}
                                onValueChange={(nextQ) => {
                                  const nextOrd = Math.max(
                                    d.orderedQty || 0,
                                    (d.completedQty || 0) + (d.plannedQty || 0) + nextQ
                                  );
                                  updateDemand2D(d.id, { quantity: nextQ, orderedQty: nextOrd });
                                }}
                              />
                            </td>
                            <td>
                              <select
                                className="field"
                                style={{ minWidth: 112 }}
                                aria-label={`${d.name || `规格 ${idx + 1}`} 方向规则`}
                                value={
                                  d.allowRotation
                                    ? 'ROTATE_90'
                                    : d.allowHalfTurn
                                    ? 'HALF_180'
                                    : 'FIXED'
                                }
                                onChange={(e) => {
                                  const mode = e.target.value;
                                  updateDemand2D(d.id, {
                                    allowRotation: mode === 'ROTATE_90',
                                    allowHalfTurn: mode === 'HALF_180'
                                  });
                                }}
                              >
                                <option value="FIXED">0° 单向</option>
                                <option value="HALF_180">允许 180°</option>
                                <option value="ROTATE_90">允许 90°</option>
                              </select>
                            </td>
                            <td>
                              <button
                                type="button"
                                className="btn sm"
                                onClick={() => removeDemand2D(d.id)}
                              >
                                删除
                              </button>
                            </td>
                          </tr>
                          {craftEditOpen && (
                            <tr>
                              <td />
                              <td colSpan={6} style={{ background: 'var(--panel-header, rgba(148,163,184,0.08))', padding: '6px 10px' }}>
                                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center', fontSize: 11.5 }}>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <span>角色</span>
                                    <select
                                      className="field"
                                      style={{ height: 26, fontSize: 11.5 }}
                                      value={d.role ?? d.rule?.role ?? 'MAIN'}
                                      onChange={(e) => updateDemand2D(d.id, { role: e.target.value as 'MAIN' | 'AUXILIARY' })}
                                    >
                                      <option value="MAIN">主片</option>
                                      <option value="AUXILIARY">辅片</option>
                                    </select>
                                  </label>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <input
                                      type="checkbox"
                                      checked={Boolean(d.patternMatch ?? d.rule?.patternMatch)}
                                      onChange={(e) => updateDemand2D(d.id, { patternMatch: e.target.checked })}
                                    />
                                    <span>对花</span>
                                  </label>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <input
                                      type="checkbox"
                                      checked={Boolean(d.grainLocked ?? d.rule?.grainLocked)}
                                      onChange={(e) => updateDemand2D(d.id, { grainLocked: e.target.checked })}
                                    />
                                    <span>顺纹锁0°</span>
                                  </label>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <span>封边mm</span>
                                    <NumberInput
                                      min={0}
                                      max={50}
                                      step={0.5}
                                      className="field num"
                                      style={{ width: 64, height: 26 }}
                                      value={d.edgeBandingMm ?? d.rule?.edgeBandingMm ?? 0}
                                      onValueChange={(v) => updateDemand2D(d.id, { edgeBandingMm: v })}
                                    />
                                  </label>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <span>齐套组</span>
                                    <input
                                      className="field"
                                      style={{ width: 82, height: 26, fontSize: 11.5 }}
                                      placeholder="KIT-A"
                                      value={d.kitGroupId ?? d.rule?.kitGroupId ?? ''}
                                      onChange={(e) => updateDemand2D(d.id, { kitGroupId: e.target.value })}
                                    />
                                  </label>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <span>比例</span>
                                    <NumberInput
                                      min={1}
                                      max={100}
                                      integer
                                      className="field num"
                                      style={{ width: 52, height: 26 }}
                                      value={d.kitRatio ?? d.rule?.kitRatio ?? 1}
                                      onValueChange={(v) => updateDemand2D(d.id, { kitRatio: v })}
                                    />
                                  </label>
                                  <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                    <span>倒顺毛组</span>
                                    <input
                                      className="field"
                                      style={{ width: 82, height: 26, fontSize: 11.5 }}
                                      placeholder="G1"
                                      value={d.grainGroupId ?? d.rule?.grainGroupId ?? ''}
                                      onChange={(e) => updateDemand2D(d.id, { grainGroupId: e.target.value })}
                                    />
                                  </label>
                                </div>
                              </td>
                            </tr>
                          )}
                        </React.Fragment>
                      );
                    })}
                  </tbody>
                </table>
              ) : (
                <table className="t">
                  <thead>
                    <tr>
                      <th>#</th>
                      <th>订单条宽名称</th>
                      <th className="r">条宽 mm</th>
                      <th className="r">待切卷数</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {slitOrders.map((o, idx) => (
                      <tr key={o.id}>
                        <td className="num muted">{idx + 1}</td>
                        <td>
                          <input
                            className="field"
                            style={{ width: '100%' }}
                            value={o.name}
                            onChange={(e) => updateSlitOrder(o.id, { name: e.target.value })}
                          />
                        </td>
                        <td className="r">
                          <NumberInput
                            className="field num"
                            style={{ width: 100, textAlign: 'right' }}
                            min={1}
                            value={o.widthMm}
                            onValueChange={(v) => updateSlitOrder(o.id, { widthMm: v })}
                          />
                        </td>
                        <td className="r">
                          <NumberInput
                            min={0}
                            fallback={0}
                            integer
                            className="field num"
                            style={{ width: 90, textAlign: 'right' }}
                            value={o.quantity}
                            onValueChange={(nextQ) => {
                              const nextOrd = Math.max(
                                o.orderedQty || 0,
                                (o.completedQty || 0) + (o.plannedQty || 0) + nextQ
                              );
                              updateSlitOrder(o.id, { quantity: nextQ, orderedQty: nextOrd });
                            }}
                          />
                        </td>
                        <td>
                          <button
                            type="button"
                            className="btn sm"
                            onClick={() => removeSlitOrder(o.id)}
                          >
                            删除
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </div>
          </div>
        )}
      </div>
    </ModalDialog>
  );
};
