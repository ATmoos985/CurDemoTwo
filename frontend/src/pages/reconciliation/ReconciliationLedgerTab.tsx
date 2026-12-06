import React from 'react';
import { fmtN } from '../../lib/core/util.js';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { DataTable } from '../../components/ui/PagePrimitives';

export interface ReconciliationLedgerTabProps {
  recon: any;
  areaStats: {
    consumed: number;
    qualified: number;
    recovered: number;
    waste: number;
    netRate: string | null;
  };
  ledgerItems: any[];
  filteredLedger: any[];
  ledgerHasMore: boolean;
  loadingMoreLedger: boolean;
  ledgerPageSize: number;
  onLoadMoreLedger: () => void;
}

export const ReconciliationLedgerTab: React.FC<ReconciliationLedgerTabProps> = ({
  recon,
  areaStats,
  ledgerItems,
  filteredLedger,
  ledgerHasMore,
  loadingMoreLedger,
  ledgerPageSize,
  onLoadMoreLedger
}) => {
  return (
    <>
      <div className="mp-rec-kpi-grid">
        {[
          {
            label: '账实流水平衡状态',
            cls: recon?.status === 'BALANCED' ? 'ok' : recon?.status === 'MISMATCH' ? 'err' : '',
            val: recon?.status === 'BALANCED' ? 'BALANCED 平衡' : recon?.status === 'MISMATCH' ? '发现差异' : '待首次记账',
            sub: `版本 v${recon?.revision ?? 0}`,
            subNum: true
          },
          { label: '累计实耗原料面积', cls: 'num', val: `${fmtN(areaStats.consumed, 3)} m²`, sub: '含已切母卷与领用料头' },
          { label: '扣除复检净良品面积', cls: 'ok num', val: `${fmtN(areaStats.qualified, 3)} m²`, sub: '仅合格成品计入履约' },
          { label: '实际净良品产出率', cls: 'num', val: areaStats.netRate ? `${areaStats.netRate}%` : '暂无实切', sub: '净良品面积 ÷ 实耗总面积' },
          { label: '回收可用余料面积', cls: 'num', val: `${fmtN(areaStats.recovered, 3)} m²`, sub: '独立入账 · 不虚增利用率' }
        ].map((k) => (
          <div key={k.label} className="mp-rec-kpi-card">
            <small>{k.label}</small>
            <b className={`mp-rec-kpi-val ${k.cls}`.trim()}>{k.val}</b>
            <div className={`mp-rec-kpi-sub${k.subNum ? ' num' : ''}`}>{k.sub}</div>
          </div>
        ))}
      </div>

      <div className="mp-rec-table-card">
        <div className="mp-rec-card-head">
          <strong>不可变库存与需求过账流水</strong>
          <span className="mp-toolbar-count num">
            当前显示 {filteredLedger.length} / 已加载 {ledgerItems.length} 笔
            {ledgerHasMore ? '（支持下方游标加载更多）' : '（已加载全部）'}
          </span>
        </div>
        <DataTable<any>
          wrapClassName="mp-table-scroll"
          rows={filteredLedger}
          rowKey={(it) => it.id ?? it.sequence}
          empty={<div style={{ padding: '28px 16px', textAlign: 'center', color: 'var(--cp-ink-3)' }}>暂无匹配的过账流水记录</div>}
          columns={[
            { key: 'seq', header: '序号', className: 'num', render: (it) => `#${it.sequence}` },
            { key: 'evt', header: '事件类型', render: (it) => <span className="tag kind">{it.eventType}</span> },
            { key: 'type', header: '账本对象', render: (it) => it.aggregateType },
            { key: 'id', header: '对象编号', render: (it) => <CodeBadge>{it.aggregateId}</CodeBadge> },
            { key: 'actor', header: '操作方', render: (it) => it.actor },
            {
              key: 'at',
              header: '过账时间',
              headerClassName: 'r',
              className: 'r num',
              render: (it) => <span style={{ color: 'var(--cp-ink-3)' }}>{it.occurredAt ? String(it.occurredAt).replace('T', ' ').slice(0, 19) : '—'}</span>
            }
          ]}
        />

        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            padding: '10px 14px',
            borderTop: '1px solid var(--line-2, #e2e8f0)',
            fontSize: 12
          }}
        >
          <span className="muted num">
            已加载 {ledgerItems.length} 条流水 · CSV 导出仅包含当前已加载范围（含防公式注入转义）
          </span>
          {ledgerHasMore ? (
            <button
              type="button"
              className="btn sm"
              disabled={loadingMoreLedger}
              onClick={onLoadMoreLedger}
            >
              {loadingMoreLedger ? '正在加载下一批…' : `加载更多流水 (+${ledgerPageSize})`}
            </button>
          ) : (
            <span className="muted">已全部加载完成</span>
          )}
        </div>
      </div>
    </>
  );
};
