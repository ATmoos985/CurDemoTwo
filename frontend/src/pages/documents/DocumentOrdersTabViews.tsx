import React from 'react';
import { fmtTime, shortId, fmtM } from '../../lib/core/util.js';
import { SegmentedControl, CodeBadge } from '../../components/ui/MagpiePrimitives';
import { DataTable, SearchInput, TableColumn } from '../../components/ui/PagePrimitives';
import { RoleGuardedButton } from '../../components/RoleGuardedAction';
import type { AuthSession } from '../../utils/authClient';

interface DocumentOrdersTabViewsProps {
  auth?: AuthSession | null;
  tab: 'receipt' | 'issue' | 'transfer' | 'count';
  searchQuery: string;
  onChangeSearchQuery: (q: string) => void;
  receipts: any[];
  filteredReceipts: any[];
  rolls: any[];
  lastReceiptRolls: { rollId: string; materialModel: string; inspectionStatus: string }[];
  onClearLastReceiptRolls: () => void;
  onOpenReceiptModal: () => void;
  issues: any[];
  filteredIssues: any[];
  issueDirFilter: 'ALL' | 'ISSUE' | 'RETURN';
  onChangeIssueDirFilter: (next: 'ALL' | 'ISSUE' | 'RETURN') => void;
  onOpenIssueModal: () => void;
  transfers: any[];
  filteredTransfers: any[];
  counts: any[];
  filteredCounts: any[];
}

const docIdCol = (header: string): TableColumn<any> => ({
  key: 'id',
  header,
  render: (r) => <CodeBadge title={r.id || r.documentId}>{shortId(r.id || r.documentId)}</CodeBadge>
});

const docTimeCol = (header: string): TableColumn<any> => ({
  key: 'time',
  header,
  className: 'num',
  render: (r) => fmtTime(r.postedAt || r.createdAt || r.at)
});

const docOpCol: TableColumn<any> = { key: 'op', header: '经办人', render: (r) => r.operator || '—' };

const docRevCol = (preferInvRev: boolean): TableColumn<any> => ({
  key: 'rev',
  header: '版本',
  headerClassName: 'r',
  className: 'r num',
  render: (r) =>
    r.beforeRevision != null && r.afterRevision != null
      ? `${r.beforeRevision} → ${r.afterRevision}`
      : (preferInvRev ? r.inventoryRevision ?? r.revision : r.revision) ?? '—'
});

const sortDescByRev = (list: any[]) =>
  list.slice().sort((a, b) => Number(b.inventoryRevision ?? b.postedAt ?? 0) - Number(a.inventoryRevision ?? a.postedAt ?? 0));

export const DocumentOrdersTabViews: React.FC<DocumentOrdersTabViewsProps> = ({
  auth,
  tab,
  searchQuery,
  onChangeSearchQuery,
  receipts,
  filteredReceipts,
  rolls,
  lastReceiptRolls,
  onClearLastReceiptRolls,
  onOpenReceiptModal,
  issues,
  filteredIssues,
  issueDirFilter,
  onChangeIssueDirFilter,
  onOpenIssueModal,
  transfers,
  filteredTransfers,
  counts,
  filteredCounts
}) => {
  if (tab === 'receipt') {
    return (
      <div className="mp-doc-card">
        <div className="mp-filter-toolbar" style={{ padding: '10px 14px', borderBottom: '1px solid var(--line-2, #e2e8f0)' }}>
          <SearchInput
            withIcon={false}
            ariaLabel="搜索采购入库单"
            placeholder="搜入库单号、供应商、送货单号、母卷号或缸号"
            value={searchQuery}
            onChange={onChangeSearchQuery}
          />
          <span className="mp-toolbar-count num">
            显示 {filteredReceipts.length} / 共 {receipts.length} 张采购入库单
          </span>
          <div className="mp-toolbar-actions">
            <RoleGuardedButton
              type="button"
              className="btn sm pri"
              auth={auth}
              capability="WAREHOUSE_WRITE"
              onClick={onOpenReceiptModal}
            >
              ＋ 新建采购入库单
            </RoleGuardedButton>
          </div>
        </div>
        {lastReceiptRolls.length > 0 && (
          <div
            role="status"
            style={{
              margin: '10px 14px 0',
              padding: '10px 12px',
              borderRadius: 8,
              border: '1px solid var(--ok, #059669)',
              background: 'var(--ok-bg, rgba(16, 185, 129, 0.1))',
              display: 'flex',
              flexWrap: 'wrap',
              alignItems: 'center',
              gap: 8
            }}
          >
            <strong style={{ fontSize: 12.5 }}>
              采购入库已过账（共 {lastReceiptRolls.length} 卷）
            </strong>
            {lastReceiptRolls.map((cr) => (
              <a
                key={cr.rollId}
                className={`btn sm ${cr.inspectionStatus !== 'PASSED' ? 'pri' : ''}`}
                href={`#/inspection/${encodeURIComponent(cr.rollId)}`}
              >
                {cr.rollId}
                {cr.inspectionStatus !== 'PASSED' ? ' · 去跑布验疵放行 →' : ' · 查看验布 →'}
              </a>
            ))}
            <button
              type="button"
              className="mp-ghost-btn"
              style={{ marginLeft: 'auto' }}
              onClick={onClearLastReceiptRolls}
            >
              关闭提示
            </button>
          </div>
        )}
        <DataTable<any>
          wrapClassName="mp-table-scroll"
          rows={sortDescByRev(filteredReceipts)}
          rowKey={(r, idx) => r.id || r.documentId || idx}
          empty={
            <div className="mp-empty-inline" style={{ padding: 36 }}>
              <strong>暂无采购批量入库单据</strong>
              点击右上角「＋ 新建采购入库单」一次原子录入供应商送货单与多卷新母卷（含缸号、色号、缩水率与库位）。
            </div>
          }
          columns={[
            docIdCol('入库单号'),
            docTimeCol('入库时间'),
            { key: 'sup', header: '供应商', render: (r) => <span style={{ fontWeight: 600 }}>{r.supplierName || '—'}</span> },
            { key: 'note', header: '送货单号', className: 'num', render: (r) => r.deliveryNoteNo || '—' },
            { key: 'cnt', header: '母卷数', headerClassName: 'r', className: 'r num', render: (r) => (r.lines || r.rolls || r.items || []).length },
            {
              key: 'detail',
              header: '入库母卷与缸号明细',
              className: 'mp-doc-detail-cell num',
              render: (r) => {
                const rls = r.lines || r.rolls || r.items || [];
                const detail = rls
                  .map((x: any) =>
                    [
                      x.rollId || x.id || '—',
                      x.materialModel || x.rollModel || '',
                      x.batchNo ? `缸:${x.batchNo}` : '',
                      x.widthMm && x.totalLengthMm ? `${x.widthMm}×${fmtM(x.totalLengthMm)}m` : ''
                    ]
                      .filter(Boolean)
                      .join(' ')
                  )
                  .join('；');
                return (
                  <>
                    <div title={detail}>
                      {detail || '—'}
                      {r.remarks ? ` · 备注：${r.remarks}` : ''}
                    </div>
                    {rls.length > 0 && (
                      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, marginTop: 4 }}>
                        {rls.slice(0, 6).map((x: any, li: number) => {
                          const rid = String(x.rollId || x.id || '');
                          if (!rid) return null;
                          const liveRoll = rolls.find((lr) => lr.rollId === rid);
                          const pendingQc = liveRoll && liveRoll.inspectionStatus !== 'PASSED' && liveRoll.inspectionStatus !== 'SCRAPPED';
                          return (
                            <a
                              key={`${rid}-${li}`}
                              className={`btn sm ${pendingQc ? 'soft-accent' : ''}`}
                              style={{ height: 22, padding: '0 7px', fontSize: 11 }}
                              href={`#/inspection/${encodeURIComponent(rid)}`}
                            >
                              {rid} {pendingQc ? '待检·去验布 →' : '去验布 →'}
                            </a>
                          );
                        })}
                      </div>
                    )}
                  </>
                );
              }
            },
            docOpCol,
            docRevCol(true)
          ]}
        />
      </div>
    );
  }

  if (tab === 'issue') {
    return (
      <div className="mp-doc-card">
        <div className="mp-filter-toolbar" style={{ padding: '10px 14px', borderBottom: '1px solid var(--line-2, #e2e8f0)' }}>
          <SegmentedControl
            options={[
              { value: 'ALL', label: '全部', count: issues.length },
              { value: 'ISSUE', label: '车间领料', count: issues.filter((x) => x.direction === 'ISSUE').length, accent: 'amber' },
              { value: 'RETURN', label: '车间退料', count: issues.filter((x) => x.direction === 'RETURN').length, accent: 'emerald' }
            ]}
            value={issueDirFilter}
            onChange={onChangeIssueDirFilter}
            ariaLabel="按领退料方向筛选"
            size="sm"
          />
          <SearchInput
            withIcon={false}
            ariaLabel="搜索车间领退料单"
            placeholder="搜单号、母卷号、机台、班组、库位或经办人"
            value={searchQuery}
            onChange={onChangeSearchQuery}
          />
          <div className="mp-toolbar-actions">
            <RoleGuardedButton type="button" className="btn sm pri" auth={auth} capability="WAREHOUSE_WRITE" onClick={onOpenIssueModal}>
              ＋ 新建领/退料单
            </RoleGuardedButton>
          </div>
        </div>
        <DataTable<any>
          wrapClassName="mp-table-scroll"
          rows={sortDescByRev(filteredIssues)}
          rowKey={(r, idx) => r.id || r.documentId || idx}
          empty={
            <div className="mp-empty-inline" style={{ padding: 36 }}>
              <strong>暂无车间领/退料单据</strong>
              点击「＋ 新建领/退料单」登记母卷发往裁床机台/班组，或将完工余卷退回原料仓库位。
            </div>
          }
          columns={[
            docIdCol('单据号'),
            docTimeCol('时间'),
            {
              key: 'dir',
              header: '方向',
              render: (r) => <span className={`tag ${r.direction === 'ISSUE' ? 'warn' : 'ok'}`}>{r.direction === 'ISSUE' ? '领料出库' : '退料入库'}</span>
            },
            {
              key: 'roll',
              header: '母卷编号',
              render: (r) => (
                <a href={`#/inventory?roll=${encodeURIComponent(r.rollId || '')}`} className="mp-link-btn num">
                  {r.rollId || '—'}
                </a>
              )
            },
            { key: 'mach', header: '机台 / 班组', className: 'num', render: (r) => [r.machineId, r.shiftTeam].filter(Boolean).join(' · ') || '—' },
            { key: 'loc', header: '目标库位', render: (r) => <span className="tag kind">{r.toLocation || r.targetLocation || '—'}</span> },
            { key: 'reason', header: '原因说明', className: 'mp-doc-detail-cell', render: (r) => r.reason || '—' },
            docOpCol,
            docRevCol(true)
          ]}
        />
      </div>
    );
  }

  if (tab === 'transfer') {
    return (
      <div className="mp-doc-card">
        {filteredTransfers.length > 0 ? (
          <>
            <DataTable<any>
              wrapClassName="mp-table-scroll"
              rows={filteredTransfers.slice().reverse()}
              rowKey={(r, idx) => r.id || r.documentId || idx}
              columns={[
                docIdCol('移库单号'),
                docTimeCol('过账时间'),
                { key: 'dest', header: '目标库位', render: (r) => <span className="tag ok">{r.destination || '—'}</span> },
                { key: 'cnt', header: '项数', headerClassName: 'r', className: 'r num', render: (r) => (r.items || r.materials || []).length },
                {
                  key: 'detail',
                  header: '移库材料明细',
                  className: 'mp-doc-detail-cell num',
                  render: (r) =>
                    (r.items || r.materials || [])
                      .map((m: any) => `${m.id || m.materialId || '—'}${m.fromLocation ? ` (${m.fromLocation}→${r.destination || m.toLocation || ''})` : ''}`)
                      .join('、') || '—'
                },
                { key: 'reason', header: '原因', className: 'mp-doc-detail-cell', render: (r) => r.reason || '—' },
                docOpCol,
                docRevCol(false)
              ]}
            />
            <div className="mp-doc-foot">
              <span className="num">显示 {filteredTransfers.length} / 共 {transfers.length} 张移库单</span>
            </div>
          </>
        ) : (
          <div className="mp-empty-inline" style={{ padding: 36 }}>
            <strong>暂无移库单据</strong>
            可在「母卷与料头台账」勾选在库材料后发起批量移库。
          </div>
        )}
      </div>
    );
  }

  return (
    <div className="mp-doc-card">
      {filteredCounts.length > 0 ? (
        <>
          <DataTable<any>
            wrapClassName="mp-table-scroll"
            rows={filteredCounts.slice().reverse()}
            rowKey={(r, idx) => r.id || r.documentId || idx}
            columns={[
              docIdCol('盘点单号'),
              docTimeCol('过账时间'),
              { key: 'cnt', header: '盘点项数', headerClassName: 'r', className: 'r num', render: (r) => (r.items || r.materials || []).length },
              {
                key: 'detail',
                header: '实测与差异明细',
                className: 'mp-doc-detail-cell num',
                render: (r) =>
                  (r.items || r.materials || [])
                    .map((m: any) =>
                      `${m.id || m.materialId || '—'}: ${m.present === false ? '未见实物' : `${m.actualWidth ?? m.width ?? '—'}×${m.actualLength ?? m.length ?? '—'} mm`}`
                    )
                    .join('；') || '—'
              },
              { key: 'reason', header: '盘点原因', className: 'mp-doc-detail-cell', render: (r) => r.reason || '—' },
              docOpCol,
              docRevCol(false)
            ]}
          />
          <div className="mp-doc-foot">
            <span className="num">显示 {filteredCounts.length} / 共 {counts.length} 张盘点单</span>
          </div>
        </>
      ) : (
        <div className="mp-empty-inline" style={{ padding: 36 }}>
          <strong>暂无盘点单据</strong>
          可在「母卷与料头台账」勾选在库材料后发起实物库存盘点。
        </div>
      )}
    </div>
  );
};
