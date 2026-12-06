import React from 'react';
import { fmtM, fmtN } from '../../lib/core/util.js';
import { DataTable, SearchInput } from '../../components/ui/PagePrimitives';
import { ROLL_STATUS_LABEL, RollFilterScope } from './inspectionTypes';

export interface InspectionRollBoardProps {
  rollFilter: RollFilterScope;
  onSetRollFilter: (f: RollFilterScope) => void;
  rollStats: {
    pending: number;
    pendingLength: number;
    passed: number;
    blocked: number;
    defects: number;
    withDefects: number;
  };
  rollQuery: string;
  onSetRollQuery: (q: string) => void;
  boardRolls: any[];
  totalRollsCount: number;
}

export const InspectionRollBoard: React.FC<InspectionRollBoardProps> = ({
  rollFilter,
  onSetRollFilter,
  rollStats,
  rollQuery,
  onSetRollQuery,
  boardRolls,
  totalRollsCount
}) => {
  return (
    <div className="mp-insp-empty-wrap">
      <div className="mp-insp-board">
        <div className="mp-kpi-row" role="group" aria-label="母卷验布概况">
          <button
            type="button"
            className={`mp-kpi ${rollFilter === 'PENDING' ? 'on' : ''}`}
            onClick={() => onSetRollFilter('PENDING')}
            title="筛选未通过验布的母卷"
          >
            <span className="mp-kpi-label">待验布</span>
            <span className="mp-kpi-value num">
              {rollStats.pending}
              <small>卷</small>
            </span>
            <span className="mp-kpi-sub num">待检余长 {fmtM(rollStats.pendingLength)} m</span>
          </button>
          <button
            type="button"
            className={`mp-kpi ${rollFilter === 'PASSED' ? 'on' : ''}`}
            onClick={() => onSetRollFilter('PASSED')}
            title="筛选验布合格母卷"
          >
            <span className="mp-kpi-label">验布合格</span>
            <span className="mp-kpi-value num">
              {rollStats.passed}
              <small>卷</small>
            </span>
            <span className="mp-kpi-sub">可进入排料与报工</span>
          </button>
          <div className="mp-kpi" data-tone={rollStats.blocked ? 'err' : undefined}>
            <span className="mp-kpi-label">不合格 / 隔离</span>
            <span className="mp-kpi-value num">
              {rollStats.blocked}
              <small>卷</small>
            </span>
            <span className="mp-kpi-sub">不参与排料</span>
          </div>
          <div className="mp-kpi">
            <span className="mp-kpi-label">已登记疵点</span>
            <span className="mp-kpi-value num">
              {rollStats.defects}
              <small>处</small>
            </span>
            <span className="mp-kpi-sub num">分布在 {rollStats.withDefects} 卷</span>
          </div>
        </div>

        <div className="mp-insp-board-card">
          <div className="mp-insp-board-head">
            <div>
              <h2>选择一卷母卷开始跑布验疵</h2>
              <p>
                疵点按距卷头的绝对物理坐标（mm）记录；本机草稿自动暂存，点右上角「保存到母卷」才正式入档。
              </p>
            </div>
            <SearchInput
              ariaLabel="搜索母卷"
              placeholder="搜卷号、品号、批次、库位"
              value={rollQuery}
              onChange={onSetRollQuery}
            />
          </div>
          <DataTable
            wrapClassName="mp-table-scroll"
            className="t mp-insp-board-table"
            rows={boardRolls}
            rowKey={(x) => x.rollId}
            rowClassName={() => 'mp-row-link'}
            onRowClick={(x) => {
              location.hash = `#/inspection/${encodeURIComponent(x.rollId)}`;
            }}
            empty={
              <div className="mp-empty-inline" style={{ padding: 36 }}>
                当前条件下暂无母卷，可清空搜索词、切换上方筛选器或先登记新母卷。
              </div>
            }
            columns={[
              { key: 'id', header: '卷号', render: (x) => <strong className="num">{x.rollId}</strong> },
              {
                key: 'status',
                header: '验布状态',
                render: (x) => {
                  const [stTxt, stCls] = ROLL_STATUS_LABEL[x.inspectionStatus] || [x.inspectionStatus || '待检', 'warn'];
                  return <span className={`tag ${stCls}`}>{stTxt}</span>;
                }
              },
              { key: 'model', header: '品号 / 材料', render: (x) => x.rollModel || x.materialName || '未分类品号' },
              { key: 'batch', header: '批次', className: 'num muted', render: (x) => x.batchNo || '—' },
              { key: 'w', header: '幅宽 mm', headerClassName: 'r', className: 'r num', render: (x) => fmtN(x.width) },
              { key: 'tot', header: '总长 m', headerClassName: 'r', className: 'r num', render: (x) => fmtM(x.totalLength) },
              { key: 'used', header: '已切 m', headerClassName: 'r', className: 'r num', render: (x) => (x.usedLength > 0 ? fmtM(x.usedLength) : '—') },
              {
                key: 'rem',
                header: '余长 m',
                headerClassName: 'r',
                className: 'r num',
                render: (x) => fmtM(x.currentRemainingLength ?? Math.max(0, (x.totalLength || 0) - (x.usedLength || 0)))
              },
              {
                key: 'def',
                header: '疵点',
                headerClassName: 'r',
                className: 'r num',
                render: (x) => {
                  const dc = x.defectsCount ?? (x.defects || []).length;
                  return dc > 0 ? <span className="tag warn">{dc} 处</span> : <span className="muted">0</span>;
                }
              },
              { key: 'loc', header: '库位', className: 'muted', render: (x) => x.storageLocation || '—' },
              {
                key: 'rec',
                header: '验布记录',
                className: 'muted num',
                render: (x) => (x.inspectionDate ? `${x.inspectionDate} · ${x.inspector || '—'}` : '未验布')
              },
              {
                key: 'op',
                header: '操作',
                headerClassName: 'r',
                className: 'r',
                render: (x) => (
                  <a
                    className={x.inspectionStatus === 'PASSED' ? 'mp-ghost-btn' : 'mp-ghost-btn mp-ghost-strong'}
                    href={`#/inspection/${encodeURIComponent(x.rollId)}`}
                    onClick={(e) => e.stopPropagation()}
                  >
                    {x.inspectionStatus === 'PASSED' ? '复验' : '开始验布'}
                  </a>
                )
              }
            ]}
          />
          <div className="mp-doc-foot">
            <span className="num">
              显示 {boardRolls.length} / 共 {totalRollsCount} 卷 · 未通过验布的母卷排在最前
            </span>
            <a href="#/inventory/receive">登记新母卷 →</a>
          </div>
        </div>
      </div>
    </div>
  );
};
