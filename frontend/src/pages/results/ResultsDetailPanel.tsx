import React from 'react';
import { fmtM, fmtN } from '../../lib/core/util.js';
import { summarizeConstraintPackPrimitives } from '../../lib/domain/industry-profiles.js';
import { CadCanvasView } from '../../components/CadCanvasView';
import { SlittingStripBar } from '../CuttingWorkbenchPage';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { NextStepBanner } from '../../components/ui/NextStepBanner';
import { OperationFeedbackCard } from '../../components/OperationFeedbackCard';
import { RoleGuardedButton, RoleReadOnlyBanner } from '../../components/RoleGuardedAction';
import type { AuthSession } from '../../utils/authClient';
import type { ExportSlittingFormat } from '../../utils/exportApiClient';
import { STATE_BADGE, sanitizeSchemeTitle } from './resultsSceneUtils';

export interface ResultsDetailPanelProps {
  auth?: AuthSession | null;
  activeEntry: any;
  activeScheme: any;
  busy: boolean;
  canGenerateReplenish: boolean;
  schemeReversal: { showAction: boolean; eligible: boolean; reason?: string };
  taskOpenMap: Record<string, number>;
  createdReplenishTask: { id: string; name?: string } | null;
  matchingPassedRolls: any[];
  matchingPendingRolls: any[];
  rolls: any[];
  bindRollId: string;
  onSetBindRollId: (id: string) => void;
  newRollCode: string;
  onSetNewRollCode: (v: string) => void;
  pendingCreatedRollId: string;
  onOpenQuickComplete: () => void;
  onOpenCompleteModal: () => void;
  onDispatchMes: () => void;
  onOpenReplenishModal: () => void;
  onOpenReverseModal: () => void;
  onOpenCancelConfirm: () => void;
  onBindStockRoll: (autoCreate: boolean) => void;
  onExport2DCamLocal: (kind: 'dxf' | 'nc') => void;
  onExportSlitLocalCsv: () => void;
  onExportExcelLocal: () => void;
  onOpenCamExportModal: () => void;
  slitExportFormat: ExportSlittingFormat;
  onSetSlitExportFormat: (fmt: ExportSlittingFormat) => void;
  onDownloadSlittingServer: () => void;
  onDownloadTicketPdfServer: () => void;
  onOpenTicketModal: () => void;
  exportError: { title: string; message: string; status?: number; traceId?: string } | null;
  onDismissExportError: () => void;
  replayScene2D: any;
  vertical: boolean;
  onToggleVertical: () => void;
  showPath: boolean;
  onToggleShowPath: () => void;
  canvasRef: React.MutableRefObject<any>;
}

export const ResultsDetailPanel: React.FC<ResultsDetailPanelProps> = ({
  auth,
  activeEntry,
  activeScheme,
  busy,
  canGenerateReplenish,
  schemeReversal,
  createdReplenishTask,
  matchingPassedRolls,
  matchingPendingRolls,
  rolls,
  bindRollId,
  onSetBindRollId,
  newRollCode,
  onSetNewRollCode,
  pendingCreatedRollId,
  onOpenQuickComplete,
  onOpenCompleteModal,
  onDispatchMes,
  onOpenReplenishModal,
  onOpenReverseModal,
  onOpenCancelConfirm,
  onBindStockRoll,
  onExport2DCamLocal,
  onExportSlitLocalCsv,
  onExportExcelLocal,
  onOpenCamExportModal,
  slitExportFormat,
  onSetSlitExportFormat,
  onDownloadSlittingServer,
  onDownloadTicketPdfServer,
  onOpenTicketModal,
  exportError,
  onDismissExportError,
  replayScene2D,
  vertical,
  onToggleVertical,
  showPath,
  onToggleShowPath,
  canvasRef
}) => {
  const moreMenuRef = React.useRef<HTMLDetailsElement | null>(null);
  const [bindPanelOpen, setBindPanelOpen] = React.useState<boolean>(Boolean(pendingCreatedRollId));
  const [dismissedCompletedId, setDismissedCompletedId] = React.useState<string | null>(null);

  React.useEffect(() => {
    if (pendingCreatedRollId) {
      setBindPanelOpen(true);
    }
  }, [pendingCreatedRollId]);

  const closeMoreMenu = () => {
    if (moreMenuRef.current) {
      moreMenuRef.current.open = false;
    }
  };

  if (!activeScheme) return null;

  const frozenConstraintPack = activeScheme.constraintPack || null;
  const frozenPackPrimitives: string[] = frozenConstraintPack
    ? summarizeConstraintPackPrimitives(frozenConstraintPack)
    : [];
  const isAwaitingComplete = Boolean(activeEntry?.canComplete);
  const exportPrimaryBtnClass = isAwaitingComplete ? 'btn sm soft-accent' : 'btn sm pri';
  const reconHref = `#/reconciliation?schemeId=${encodeURIComponent(activeScheme.id)}${
    activeScheme.taskId ? `&taskId=${encodeURIComponent(activeScheme.taskId)}` : ''
  }`;

  return (
    <>
      <div style={{ marginBottom: 8 }}>
        <RoleReadOnlyBanner
          auth={auth}
          capability="EXECUTION_WRITE"
          actionSummary="完工记账与 MES 派工需排产计划员、现场操作员或管理员；绑卷、补片、冲销与作废需排产计划员或管理员。您可正常预览并导出 DXF / G-Code / PDF / Excel。"
        />
      </div>
      <div className="mp-res-detail-card">
        <div className="mp-res-detail-head">
          <div className="mp-res-detail-identity">
            <div className="mp-res-detail-title-row">
              <h2 className="mp-res-detail-title">{sanitizeSchemeTitle(activeScheme.title)}</h2>
              <CodeBadge>{activeScheme.id}</CodeBadge>
              <span className={`tag ${STATE_BADGE[activeScheme.state]?.cls || ''}`}>
                {STATE_BADGE[activeScheme.state]?.label || activeScheme.state}
              </span>
              <span className="tag kind">
                {activeScheme.dimension === 'SLITTING_1D'
                  ? '一维定长分切'
                  : activeScheme.dimension === 'CONTOUR_2D'
                  ? '二维异形排料'
                  : '二维矩形开料'}
              </span>
              {frozenConstraintPack && (
                <span
                  className="tag ok"
                  data-testid="res-scheme-constraint-pack"
                  title={`冻结契约包标识：${frozenConstraintPack.packId || ''}`}
                >
                  契约包：{frozenConstraintPack.name || frozenConstraintPack.packId}
                </span>
              )}
            </div>
            <div className="mp-res-detail-subtitle num">
              关联需求族「{activeScheme.taskName}」 · 创建于 {activeScheme.createdAt}
            </div>
            {frozenPackPrimitives.length > 0 && (
              <div
                data-testid="res-scheme-constraint-primitives"
                style={{ display: 'flex', flexWrap: 'wrap', gap: 5, marginTop: 6 }}
              >
                {frozenPackPrimitives.map((pill) => (
                  <span key={pill} className="tag num" style={{ fontSize: 11 }}>
                    {pill}
                  </span>
                ))}
              </div>
            )}
          </div>

          <div className="mp-res-detail-actions">
            {activeEntry.canComplete && (
              <>
                <RoleGuardedButton
                  type="button"
                  className="btn pri cp-cta-guide"
                  auth={auth}
                  capability="EXECUTION_WRITE"
                  disabled={busy}
                  onClick={onOpenQuickComplete}
                >
                  一键完工记账
                </RoleGuardedButton>
                <RoleGuardedButton
                  type="button"
                  className="btn"
                  auth={auth}
                  capability="EXECUTION_WRITE"
                  disabled={busy}
                  onClick={onOpenCompleteModal}
                >
                  明细核销 (登记异常/余料)
                </RoleGuardedButton>
              </>
            )}
            {(activeScheme.state === 'READY_TO_CUT' || activeScheme.state === 'DISPATCHED_MES') && (
              <RoleGuardedButton
                type="button"
                className="btn"
                auth={auth}
                capability="EXECUTION_WRITE"
                disabled={busy}
                onClick={onDispatchMes}
              >
                {activeScheme.state === 'DISPATCHED_MES' ? '重新导出 MES 派工包' : '下发 MES 派工单'}
              </RoleGuardedButton>
            )}
            {canGenerateReplenish && (
              <RoleGuardedButton
                type="button"
                className="btn soft-accent"
                auth={auth}
                capability="PLAN_WRITE"
                disabled={busy}
                onClick={onOpenReplenishModal}
                title="按源方案母卷缸号/色号一键创建高优同缸加急补片任务"
              >
                一键生成同缸加急补片单
              </RoleGuardedButton>
            )}
            {schemeReversal.showAction && (
              <RoleGuardedButton
                type="button"
                className="mp-ghost-btn mp-btn-danger-ghost"
                auth={auth}
                capability="PLAN_WRITE"
                disabled={busy || !schemeReversal.eligible}
                onClick={onOpenReverseModal}
                title={
                  schemeReversal.eligible
                    ? '冲销已完工报工，恢复母卷/料头消耗并回滚订单完成量'
                    : schemeReversal.reason
                }
              >
                冲销报工
              </RoleGuardedButton>
            )}
            {activeEntry.canCancel && (
              <RoleGuardedButton
                type="button"
                className="mp-ghost-btn mp-btn-danger-ghost"
                auth={auth}
                capability="PLAN_WRITE"
                disabled={busy}
                onClick={onOpenCancelConfirm}
              >
                作废并退回需求
              </RoleGuardedButton>
            )}
          </div>
        </div>

        <div className="mp-res-spec-grid num">
          <div className="mp-res-spec-cell">
            <small>物料品号</small>
            <b title={activeScheme.materialModel}>{activeScheme.materialModel}</b>
          </div>
          <div className="mp-res-spec-cell">
            <small>门幅 × 实占总长</small>
            <b>
              {activeScheme.widthMm} × {fmtN(activeScheme.occupiedLengthMm, 1)} mm
            </b>
          </div>
          <div className="mp-res-spec-cell">
            <small>净材料利用率</small>
            <b className="is-ok">{activeScheme.utilizationPct}%</b>
          </div>
          <div className="mp-res-spec-cell">
            <small>排入产出</small>
            <b>
              {activeScheme.placedCount} / {activeScheme.requestedCount}
            </b>
          </div>
          <div className="mp-res-spec-cell">
            <small>母卷绑定状态</small>
            {activeScheme.rollId ? (
              <b
                className="is-accent"
                title={`实卷 ${activeScheme.rollId} (Y=${fmtN(activeScheme.windowStartY)}~${fmtN(
                  activeScheme.windowStartY + activeScheme.occupiedLengthMm
                )} mm)`}
              >
                {activeScheme.rollId} · Y{fmtN(activeScheme.windowStartY, 0)}~
                {fmtN(activeScheme.windowStartY + activeScheme.occupiedLengthMm, 0)}
              </b>
            ) : (
              <b>待绑实卷</b>
            )}
          </div>
        </div>

        <div className="mp-res-export-bar" style={{ position: 'relative' }}>
          <span className="mp-res-export-label">结果交付与导出</span>
          {activeScheme.dimension !== 'SLITTING_1D' ? (
            <button
              type="button"
              className={exportPrimaryBtnClass}
              data-testid="res-open-cam-export-modal-btn"
              onClick={onOpenCamExportModal}
            >
              CAM / 工艺导出设置
            </button>
          ) : (
            <>
              <button type="button" className={exportPrimaryBtnClass} onClick={onExportSlitLocalCsv}>
                导出分切机排刀配方 (.csv)
              </button>
              <div style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                <select
                  className="field"
                  style={{ height: 28, fontSize: 12 }}
                  aria-label="服务端分切导出格式"
                  data-testid="res-slitting-export-format-select"
                  value={slitExportFormat}
                  onChange={(e) => onSetSlitExportFormat(e.target.value as ExportSlittingFormat)}
                >
                  <option value="xlsx">XLSX</option>
                  <option value="csv">CSV</option>
                  <option value="json">JSON</option>
                </select>
                <button
                  type="button"
                  className="btn sm soft-accent"
                  data-testid="res-slitting-export-btn"
                  disabled={busy}
                  onClick={onDownloadSlittingServer}
                >
                  服务端分切导出
                </button>
              </div>
            </>
          )}
          <button
            type="button"
            className="btn sm"
            data-testid="res-ticket-pdf-download-btn"
            disabled={busy}
            onClick={onDownloadTicketPdfServer}
          >
            下载随工单 PDF
          </button>
          <button type="button" className="btn sm soft-accent" onClick={onOpenTicketModal}>
            打印 A4 车间派工裁切单
          </button>

          <details
            ref={moreMenuRef}
            className="mp-res-more-menu"
            data-testid="res-export-more-menu"
            style={{ position: 'relative', display: 'inline-block' }}
          >
            <summary
              className="btn sm"
              style={{
                cursor: 'pointer',
                listStyle: 'none',
                display: 'inline-flex',
                alignItems: 'center',
                gap: 4,
                userSelect: 'none'
              }}
            >
              更多格式 ▾
            </summary>
            <div
              role="menu"
              aria-label="更多导出格式与操作"
              style={{
                position: 'absolute',
                top: 'calc(100% + 6px)',
                left: 0,
                zIndex: 30,
                minWidth: 210,
                padding: 6,
                borderRadius: 8,
                background: 'var(--cp-surface)',
                border: '1px solid var(--cp-border-strong)',
                boxShadow: '0 8px 24px rgba(15, 23, 42, 0.14)',
                display: 'flex',
                flexDirection: 'column',
                gap: 4
              }}
            >
              {activeScheme.dimension !== 'SLITTING_1D' && (
                <>
                  <button
                    type="button"
                    className="btn sm"
                    style={{ justifyContent: 'flex-start', width: '100%' }}
                    onClick={() => {
                      closeMoreMenu();
                      onExport2DCamLocal('dxf');
                    }}
                  >
                    导出 CAD DXF
                  </button>
                  <button
                    type="button"
                    className="btn sm"
                    style={{ justifyContent: 'flex-start', width: '100%' }}
                    onClick={() => {
                      closeMoreMenu();
                      onExport2DCamLocal('nc');
                    }}
                  >
                    导出 CNC G-Code (.nc)
                  </button>
                </>
              )}
              <button
                type="button"
                className="btn sm"
                style={{ justifyContent: 'flex-start', width: '100%' }}
                onClick={() => {
                  closeMoreMenu();
                  onExportExcelLocal();
                }}
              >
                导出 Excel 用料与排程表
              </button>
              {activeScheme.rollId && (
                <a
                  className="mp-ghost-btn mp-ghost-sm"
                  style={{ justifyContent: 'flex-start', width: '100%' }}
                  href={`#/inventory?roll=${encodeURIComponent(activeScheme.rollId)}`}
                  onClick={closeMoreMenu}
                >
                  在库存查看母卷切割区
                </a>
              )}
            </div>
          </details>
        </div>

        {exportError && (
          <div style={{ marginTop: 8 }}>
            <OperationFeedbackCard
              tone="err"
              testId="export-error-banner"
              title={exportError.title}
              message={exportError.message}
              traceId={exportError.traceId}
              actions={[
                ...(exportError.status === 401
                  ? [{ label: '前往登录', primary: true, onClick: () => { location.hash = '#/login'; } }]
                  : []),
                { label: '关闭提示', onClick: onDismissExportError }
              ]}
            />
          </div>
        )}

        {createdReplenishTask && (
          <div style={{ marginTop: 8 }}>
            <NextStepBanner
              tone="info"
              badge="补片单已生成"
              testId="res-replenish-next-banner"
              title={`同缸加急补片任务「${createdReplenishTask.name || createdReplenishTask.id}」已加入需求池`}
              description="已自动标记 URGENT 与同缸强约束，可直接带入搭切工作台立即排补片，无需去需求库二次翻找。"
              primaryAction={{
                label: '立即去工作台排补片 →',
                href: `#/workbench?taskId=${encodeURIComponent(createdReplenishTask.id)}`,
                testId: 'res-replenish-go-workbench-btn'
              }}
              secondaryActions={[{ label: '在需求库查看', href: '#/demand-library' }]}
            />
          </div>
        )}

        {activeScheme.state === 'COMPLETED' && dismissedCompletedId !== activeScheme.id && (
          <div style={{ marginTop: 8 }}>
            <NextStepBanner
              tone="success"
              badge="完工已记账"
              testId="res-completed-next-banner"
              title={`方案 ${activeScheme.id} 已完成裁切完工过账`}
              description={
                <span className="num">
                  实占 {fmtN(activeScheme.occupiedLengthMm, 1)} mm · 排入 {activeScheme.placedCount}/
                  {activeScheme.requestedCount} 件 · 利用率 {activeScheme.utilizationPct}%。可前往复检补排与对账核销质量/账实，或查看单耗成本。
                </span>
              }
              primaryAction={
                createdReplenishTask
                  ? undefined
                  : {
                      label: '前往复检与对账 →',
                      href: reconHref,
                      testId: 'res-next-reconciliation-btn'
                    }
              }
              secondaryActions={[
                ...(createdReplenishTask
                  ? [{ label: '前往复检与对账 →', href: reconHref, testId: 'res-next-reconciliation-btn' }]
                  : []),
                { label: '查看成本与备料', href: '#/cost-analytics' }
              ]}
              onDismiss={() => setDismissedCompletedId(activeScheme.id)}
            />
          </div>
        )}
      </div>

      {activeEntry.canBindRoll && (
        <div
          className="mp-res-bind-card"
          data-testid="res-virtual-roll-panel"
          style={{
            boxShadow: 'var(--cp-shadow-card)',
            border: '1px solid var(--cp-border)',
            borderLeft: '3px solid var(--cp-accent)',
            gap: 8
          }}
        >
          <div className="mp-res-bind-head" style={{ justifyContent: 'space-between' }}>
            <div style={{ display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: 8 }}>
              <span className="tag kind">虚拟新母卷</span>
              <span>
                <strong>虚拟卷方案已可直接导出 DXF / G-Code / 分切配方与随工单</strong>
                <span style={{ color: 'var(--cp-ink-3)', marginLeft: 6 }}>
                  （如无需仓库核销，直接导出上述文件即可下料）
                </span>
              </span>
            </div>
          </div>

          <details
            open={bindPanelOpen}
            onToggle={(e) => setBindPanelOpen((e.currentTarget as HTMLDetailsElement).open)}
            data-testid="res-bind-roll-advanced"
            style={{
              borderTop: '1px solid var(--cp-divider)',
              paddingTop: 8
            }}
          >
            <summary
              style={{
                cursor: 'pointer',
                fontSize: 12,
                fontWeight: 600,
                color: 'var(--cp-ink-2)',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                flexWrap: 'wrap',
                gap: 8,
                userSelect: 'none'
              }}
            >
              <span>进阶：绑定真实母卷并入账 {bindPanelOpen ? '▾' : '▸'}</span>
              <span className="num" style={{ fontSize: 11.5, fontWeight: 500, color: 'var(--cp-ink-3)' }}>
                建议备料 {activeScheme.materialModel} · 门幅 {activeScheme.widthMm} mm · ≥
                {fmtN(activeScheme.suggestedRoll?.minLengthMm || activeScheme.occupiedLengthMm, 1)} mm
              </span>
            </summary>

            <div className="mp-res-bind-controls" style={{ marginTop: 8 }}>
              {matchingPassedRolls.length > 0 ? (
                <>
                  <select
                    className="field mp-res-bind-select"
                    aria-label="选择在库合格母卷"
                    value={bindRollId}
                    onChange={(e) => onSetBindRollId(e.target.value)}
                  >
                    {matchingPassedRolls.map((r) => (
                      <option key={r.rollId} value={r.rollId}>
                        在库合格卷：{r.rollId} · {r.rollModel} (余{fmtM(r.currentRemainingLength)}m · 疵{(r.defects || []).length}处)
                      </option>
                    ))}
                  </select>
                  <RoleGuardedButton
                    type="button"
                    className="btn sm pri"
                    auth={auth}
                    capability="PLAN_WRITE"
                    disabled={busy || !bindRollId}
                    onClick={() => onBindStockRoll(false)}
                  >
                    绑定所选在库母卷并校验疵点
                  </RoleGuardedButton>
                  <span className="mp-toolbar-count">或</span>
                </>
              ) : (
                <span className="mp-toolbar-count">
                  当前暂无同幅宽 ({activeScheme.widthMm}mm) 合格母卷，可直接按建议规格建档入库：
                </span>
              )}
              <input
                className="field num mp-res-bind-input"
                style={{ height: 28 }}
                placeholder="新母卷条码 (可留空自动生成)"
                value={newRollCode}
                onChange={(e) => onSetNewRollCode(e.target.value)}
              />
              <RoleGuardedButton
                type="button"
                className={`btn sm ${matchingPassedRolls.length > 0 ? 'soft-accent' : 'pri'}`}
                auth={auth}
                capability="PLAN_WRITE"
                disabled={busy}
                onClick={() => onBindStockRoll(true)}
              >
                ＋ 按方案规格新建待检母卷
              </RoleGuardedButton>
            </div>
            {(pendingCreatedRollId || matchingPendingRolls.length > 0) &&
              (() => {
                const focusPendingId =
                  pendingCreatedRollId &&
                  rolls.some((r) => r.rollId === pendingCreatedRollId && r.inspectionStatus === 'PENDING')
                    ? pendingCreatedRollId
                    : matchingPendingRolls[0]?.rollId || pendingCreatedRollId;
                if (!focusPendingId) return null;
                return (
                  <div
                    className="mp-res-pending-roll-hint"
                    data-pending-roll-id={focusPendingId}
                    style={{
                      marginTop: 8,
                      padding: '8px 10px',
                      borderRadius: 6,
                      background: 'var(--warn-bg)',
                      border: '1px solid rgba(245, 158, 11, 0.35)',
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 10,
                      flexWrap: 'wrap',
                      fontSize: 12
                    }}
                  >
                    <span>
                      <span className="tag warn" style={{ marginRight: 6 }}>
                        待质检放行
                      </span>
                      母卷 <b className="num">{focusPendingId}</b> 已按方案规格入库（状态 PENDING），须完成跑布验疵并质检放行后，再刷新并选择该合格卷执行锁卷绑定。
                    </span>
                    <a className="mp-ghost-btn mp-ghost-sm" href={`#/inspection/${encodeURIComponent(focusPendingId)}`}>
                      前往跑布验疵放行 →
                    </a>
                  </div>
                );
              })()}
          </details>
        </div>
      )}

      {activeScheme.dimension !== 'SLITTING_1D' && replayScene2D ? (
        <div className="mp-res-cad-card">
          <div className="ctool">
            <span style={{ fontSize: 12, fontWeight: 600 }}>1:1 排料图纸与走刀复盘</span>
            <span className="div" />
            <button type="button" onClick={() => canvasRef.current?.fit()}>
              居中适配
            </button>
            <button type="button" aria-pressed={!vertical} onClick={onToggleVertical}>
              {vertical ? '竖排' : '横排'}
            </button>
            <button type="button" aria-pressed={showPath} onClick={onToggleShowPath}>
              切割刀路
            </button>
            <span className="sp" />
            <span className="num ctool-readout">
              排入 {activeScheme.placedCount} 件 · 净面积 {activeScheme.pieceAreaM2} m²
            </span>
          </div>
          <div className="mp-res-cad-viewport">
            <CadCanvasView
              scene={replayScene2D}
              vertical={vertical}
              showPath={showPath}
              showDimensions={true}
              canvasRefOut={canvasRef}
            />
          </div>
        </div>
      ) : activeScheme.slitting1D ? (
        <div className="mp-res-slit-card">
          <div className="mp-res-pane-head">
            <span>一维分切刀组与订单履约明细</span>
            <span className="mp-toolbar-count num">共 {activeScheme.slitting1D.totalCars} 车</span>
          </div>
          <div className="slit-patterns-list">
            {(() => {
              const allWidths: number[] = [];
              for (const pat of activeScheme.slitting1D.patterns || []) {
                for (const st of pat.stations || []) {
                  if (st.widthMm > 0) allWidths.push(st.widthMm);
                }
              }
              const minW = allWidths.length ? Math.min(...allWidths) : 0;
              const maxW = allWidths.length ? Math.max(...allWidths) : 0;
              return activeScheme.slitting1D.patterns.map((p: any, idx: number) => (
                <div key={p.id || idx} className="slit-pattern-row">
                  <div className="slit-pattern-meta">
                    <span className="tag kind">组 {idx + 1}</span>
                    <b className="num">{p.repetitions} 车</b>
                    <span className="num">
                      {p.stations.map((s: any) => `${s.widthMm}×${s.countPerRepetition}`).join(' + ')}
                    </span>
                    <span className="sp" />
                    <span className="num muted">
                      已切 {p.usedWidthMm} mm · 余 {p.spareWidthMm} mm
                    </span>
                  </div>
                  <SlittingStripBar
                    motherWidthMm={activeScheme.widthMm}
                    leftTrimMm={activeScheme.slitting1D.leftTrimMm}
                    rightTrimMm={activeScheme.slitting1D.rightTrimMm}
                    stations={p.stations}
                    stripOrderMm={p.stripOrderMm}
                    minWidthMm={minW}
                    maxWidthMm={maxW}
                  />
                </div>
              ));
            })()}
          </div>
        </div>
      ) : null}
    </>
  );
};
