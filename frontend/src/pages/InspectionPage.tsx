import React, { useEffect, useMemo, useState } from 'react';
import '../styles/theme-magpie-inventory.css';
import { requestJSON, fmtM, fmtN, toast } from '../lib/core/util.js';
import type { BoardZone } from '../components/WorkbenchBoardCanvas';
import { SegmentedControl, CodeBadge, SegmentedOption } from '../components/ui/MagpiePrimitives';
import { NextStepBanner } from '../components/ui/NextStepBanner';
import { RoleGuardedButton, RoleReadOnlyBanner } from '../components/RoleGuardedAction';
import { AuthSession, LOCAL_FALLBACK_SESSION } from '../utils/authClient';
import {
  ROLL_STATUS_LABEL,
  RollFilterScope,
  SAVED_EVENT,
  computeRollStats,
  draftKey,
  withoutSubmitted
} from './inspection/inspectionTypes';
import { useRollDefectWorkspace } from './inspection/useRollDefectWorkspace';
import { InspectionRollBoard } from './inspection/InspectionRollBoard';
import { InspectionCanvasWorkspace } from './inspection/InspectionCanvasWorkspace';
import { InspectionDecisionModal } from './inspection/InspectionDecisionModal';
import { InspectionBatchDefectModal } from './inspection/InspectionBatchDefectModal';

const persistInspectionDraft = (r: any, nextPending: any[], nextPos: number) => {
  if (!r?.rollId) return;
  try {
    localStorage.setItem(draftKey(r.rollId), JSON.stringify({ pending: nextPending, pos: nextPos }));
  } catch {}
};

export const InspectionPage: React.FC<{
  params?: string[];
  auth?: AuthSession;
}> = ({ params = [], auth = LOCAL_FALLBACK_SESSION }) => {
  const [rollParam] = params;

  const [rolls, setRolls] = useState<any[]>([]);
  const [rollFilter, setRollFilter] = useState<RollFilterScope>('ALL');
  const [error, setError] = useState<string | null>(null);
  const [roll, setRoll] = useState<any>(null);
  const [pending, setPending] = useState<any[]>([]);
  const [history, setHistory] = useState<any[][]>([]);
  const [saving, setSaving] = useState<boolean>(false);
  const [inspectModalAction, setInspectModalAction] = useState<'PASSED' | 'FAILED' | null>(null);
  const [inspectorName, setInspectorName] = useState<string>('');
  const [inspectRemarks, setInspectRemarks] = useState<string>('');
  const [inspectSubmitting, setInspectSubmitting] = useState<boolean>(false);
  const [justPassedRollId, setJustPassedRollId] = useState<string | null>(null);
  const [batchDefectModalOpen, setBatchDefectModalOpen] = useState<boolean>(false);

  const ws = useRollDefectWorkspace({
    roll,
    pending,
    setPending,
    history,
    setHistory,
    disabled: saving,
    syncDefaultsOnManualApply: true,
    onPersist: persistInspectionDraft,
    onReachedEnd: () => toast('已到卷尾（仅表示位置到达末端）')
  });

  const filteredRolls = useMemo(() => {
    const base = rolls.filter((x) => {
      if (rollFilter === 'PENDING') return x.inspectionStatus !== 'PASSED';
      if (rollFilter === 'PASSED') return x.inspectionStatus === 'PASSED';
      return true;
    });
    if (roll?.rollId && !base.some((x) => x.rollId === roll.rollId)) {
      const current = rolls.find((x) => x.rollId === roll.rollId) || roll;
      return [current, ...base];
    }
    return base;
  }, [rolls, rollFilter, roll]);

  const [rollQuery, setRollQuery] = useState<string>('');
  const boardRolls = useMemo(() => {
    const q = rollQuery.trim().toLowerCase();
    const rank = (s: string) => (s === 'PASSED' ? 2 : s === 'FAILED' || s === 'QUARANTINED' ? 1 : 0);
    return filteredRolls
      .filter(
        (x) =>
          !q ||
          [x.rollId, x.rollModel, x.materialName, x.batchNo, x.storageLocation, x.supplier].some((v) =>
            String(v || '').toLowerCase().includes(q)
          )
      )
      .slice()
      .sort(
        (a, b) =>
          rank(a.inspectionStatus) - rank(b.inspectionStatus) ||
          String(a.rollId).localeCompare(String(b.rollId))
      );
  }, [filteredRolls, rollQuery]);

  const rollStats = useMemo(() => computeRollStats(rolls), [rolls]);

  const rollFilterOptions: SegmentedOption<RollFilterScope>[] = useMemo(
    () => [
      { value: 'ALL', label: '全部', count: rolls.length },
      { value: 'PENDING', label: '待检', count: rolls.filter((r) => r.inspectionStatus !== 'PASSED').length, accent: 'indigo' },
      { value: 'PASSED', label: '已检', count: rolls.filter((r) => r.inspectionStatus === 'PASSED').length, accent: 'emerald' }
    ],
    [rolls]
  );

  useEffect(() => {
    requestJSON('/api/v2/rolls')
      .then((r) => setRolls(r || []))
      .catch((e) => setError(e.message || '读取母卷列表失败'));
  }, []);

  useEffect(() => {
    let cancelled = false;
    ws.setRunning(false);
    if (!rollParam) {
      setRoll(null);
      setPending([]);
      setHistory([]);
      ws.setSel(null);
      return;
    }
    requestJSON('/api/v2/rolls/' + encodeURIComponent(rollParam))
      .then((r) => {
        if (cancelled || !r) return;
        let draft: any = null;
        try {
          draft = JSON.parse(localStorage.getItem(draftKey(r.rollId)) || 'null');
        } catch {}
        const initPending = draft?.pending || [];
        const initPos = draft?.pos ?? Math.min(r.usedLength || 0, r.totalLength || 0);
        setRoll(r);
        setPending(initPending);
        setHistory([]);
        ws.setPos(initPos);
        ws.setSel(null);
      })
      .catch((e) => {
        if (!cancelled) {
          toast(e.message, true);
          setRoll(null);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [rollParam]);

  const inspectionZones: BoardZone[] = useMemo(() => {
    if (!roll) return [];
    const usedLen = Number(roll.usedLength || 0);
    const totalLen = Math.max(10, Number(roll.totalLength || 3000));
    if (usedLen <= 0) return [];
    return [
      {
        id: 'roll-used-band',
        startY: 0,
        lengthMm: Math.min(usedLen, totalLen),
        kind: 'used',
        label: `已使用 ${(usedLen / 1000).toFixed(2)} m`
      }
    ];
  }, [roll?.rollId, roll?.usedLength, roll?.totalLength]);

  useEffect(() => {
    const onVisibility = () => {
      const st = ws.stateRef.current;
      if (document.hidden && st.running) {
        ws.setRunning(false);
        persistInspectionDraft(st.roll, st.pending, st.pos);
      }
    };
    const onSaved = (ev: any) => {
      const { saved, submitted } = ev.detail || {};
      const st = ws.stateRef.current;
      if (!st.roll || st.roll.rollId !== saved?.rollId) return;
      const captures = new Set((submitted || []).map((d: any) => d.captureId));
      const known = new Set([
        ...(st.roll.defects || []).map((d: any) => d.id),
        ...(st.roll.voidedDefects || []).map((d: any) => d.defect.id)
      ]);
      const mergedRoll = {
        ...st.roll,
        defects: [
          ...(st.roll.defects || []),
          ...(saved.defects || []).filter((d: any) => captures.has(d.captureId) && !known.has(d.id))
        ]
      };
      const cleanedPending = withoutSubmitted(st.pending, submitted);
      setRoll(mergedRoll);
      setPending(cleanedPending);
      ws.setSel(null);
      persistInspectionDraft(mergedRoll, cleanedPending, st.pos);
    };
    const onKey = (e: KeyboardEvent) => {
      const st = ws.stateRef.current;
      const target = e.target as HTMLElement | null;
      const isTyping =
        target && (['INPUT', 'SELECT', 'TEXTAREA'].includes(target.tagName) || target.isContentEditable);
      if (!st.roll || st.disabled || isTyping) return;
      if (e.code === 'Space') {
        e.preventDefault();
        ws.setRunning((r) => {
          if (r) persistInspectionDraft(st.roll, st.pending, st.pos);
          else ws.setOverview(false);
          return !r;
        });
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') {
        e.preventDefault();
        ws.handleUndo();
      } else if ((e.key === 'Delete' || e.key === 'Backspace') && st.sel != null) {
        const k = st.sel - (st.roll.defects || []).length;
        if (k >= 0) {
          e.preventDefault();
          ws.handleRemoveSelected();
        }
      } else if (e.key === 'Escape' && st.sel != null) {
        ws.setSel(null);
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener(SAVED_EVENT, onSaved);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener(SAVED_EVENT, onSaved);
      document.removeEventListener('keydown', onKey);
    };
  }, []);

  const handleSaveToRoll = async () => {
    if (!roll || !pending.length || saving) return;
    ws.setRunning(false);
    const rollId = roll.rollId;
    const submitted = structuredClone(pending);
    setSaving(true);
    try {
      const saved = await requestJSON('/api/v2/rolls/' + encodeURIComponent(rollId) + '/inspection-defects', {
        width: roll.width,
        totalLength: roll.totalLength,
        defects: submitted
      });
      let latest: any = null;
      try {
        latest = JSON.parse(localStorage.getItem(draftKey(rollId)) || 'null');
      } catch {}
      if (latest) {
        localStorage.setItem(
          draftKey(rollId),
          JSON.stringify({ ...latest, pending: withoutSubmitted(latest.pending, submitted) })
        );
      }
      window.dispatchEvent(new CustomEvent(SAVED_EVENT, { detail: { saved, submitted } }));
      const refreshed = await requestJSON('/api/v2/rolls');
      setRolls(refreshed || []);
      toast('本次疵点已保存到母卷');
    } catch (e: any) {
      toast('保存失败，记录仍保留在本机：' + e.message, true);
    } finally {
      setSaving(false);
    }
  };

  const handleSubmitInspectionDecision = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!roll || !inspectModalAction || inspectSubmitting) return;
    ws.setRunning(false);
    const rollId = roll.rollId;
    setInspectSubmitting(true);
    try {
      if (pending.length > 0) {
        const submitted = structuredClone(pending);
        const saved = await requestJSON('/api/v2/rolls/' + encodeURIComponent(rollId) + '/inspection-defects', {
          width: roll.width,
          totalLength: roll.totalLength,
          defects: submitted
        });
        let latest: any = null;
        try {
          latest = JSON.parse(localStorage.getItem(draftKey(rollId)) || 'null');
        } catch {}
        if (latest) {
          localStorage.setItem(
            draftKey(rollId),
            JSON.stringify({ ...latest, pending: withoutSubmitted(latest.pending, submitted) })
          );
        }
        window.dispatchEvent(new CustomEvent(SAVED_EVENT, { detail: { saved, submitted } }));
      }
      const updated = await requestJSON(`/api/v2/quality/rolls/${encodeURIComponent(rollId)}/inspect-complete`, {
        status: inspectModalAction,
        inspector: inspectorName.trim() || '质检员',
        remarks: inspectRemarks.trim() || undefined
      });
      const refreshed = await requestJSON('/api/v2/rolls');
      const list = Array.isArray(refreshed) ? refreshed : [];
      setRolls(list);
      const latestRoll = list.find((x: any) => x.rollId === rollId) || updated;
      if (latestRoll) setRoll(latestRoll);
      setInspectModalAction(null);
      setInspectRemarks('');
      setJustPassedRollId(inspectModalAction === 'PASSED' ? rollId : null);
      toast(
        inspectModalAction === 'PASSED'
          ? `母卷 ${rollId} 已质检合格放行 (PASSED)，现可领料并进入搭切排料`
          : `母卷 ${rollId} 已判定不合格 (FAILED)，将拦截领料与排料`
      );
    } catch (err: any) {
      toast('提交质检判定失败：' + (err.message || '未知错误'), true);
    } finally {
      setInspectSubmitting(false);
    }
  };

  const handleVoidDefect = async () => {
    if (!roll || ws.sel == null || saving) return;
    const d = ws.allDefects[ws.sel];
    if (!d?.saved) return;
    if (!ws.voidReason.trim()) {
      toast('请填写作废原因', true);
      return;
    }
    setSaving(true);
    try {
      const updated = await requestJSON(
        `/api/v2/rolls/${encodeURIComponent(roll.rollId)}/defects/${encodeURIComponent(d.id)}/void`,
        { reason: ws.voidReason.trim() }
      );
      setRoll(updated);
      ws.setSel(null);
      ws.setVoidReason('');
      toast('疵点已作废并留痕；该卷候选方案需重新计算');
    } catch (e: any) {
      toast('作废失败：' + e.message, true);
    } finally {
      setSaving(false);
    }
  };

  const handleBatchDefectSuccess = async (affectedRollIds: string[]) => {
    const refreshed = await requestJSON('/api/v2/rolls').catch(() => null);
    if (Array.isArray(refreshed)) {
      setRolls(refreshed);
    }
    if (roll?.rollId && (!affectedRollIds.length || affectedRollIds.includes(roll.rollId))) {
      const latest = await requestJSON('/api/v2/rolls/' + encodeURIComponent(roll.rollId)).catch(() => null);
      if (latest) setRoll(latest);
    }
  };

  if (error) {
    return (
      <div className="react-page">
        <div className="mp-page-shell">
          <div className="error-box" role="alert">
            <b>读取失败</b>
            <p>{error}</p>
          </div>
        </div>
      </div>
    );
  }

  const inCutArea = Boolean(
    ws.selectedDefect && ws.selectedDefect.saved && ws.selectedDefect.y + ws.selectedDefect.h <= (roll?.usedLength || 0)
  );
  const [rollStatusText, rollStatusCls] = roll
    ? ROLL_STATUS_LABEL[roll.inspectionStatus] || [roll.inspectionStatus || '待检', 'warn']
    : ['', ''];

  return (
    <div className="react-page mp-insp-page">
      <div className="mp-insp-head inspection-head">
        <h1>跑布验疵</h1>

        <SegmentedControl
          options={rollFilterOptions}
          value={rollFilter}
          onChange={(next) => setRollFilter(next)}
          ariaLabel="筛选母卷验布状态"
          size="sm"
        />

        <select
          className="field mp-insp-roll-select"
          id="roll"
          aria-label="选择验布母卷"
          value={roll?.rollId || ''}
          onChange={(e) => {
            location.hash = e.target.value ? '#/inspection/' + encodeURIComponent(e.target.value) : '#/inspection';
          }}
        >
          <option value="">选择母卷开始验布</option>
          {filteredRolls.map((x) => (
            <option key={x.rollId} value={x.rollId}>
              {x.rollId} · {x.rollModel || ''} · {fmtN(x.width)} mm × {fmtM(x.totalLength)} m
            </option>
          ))}
        </select>

        {roll && <span className={`tag ${rollStatusCls}`}>{rollStatusText}</span>}

        {roll && (roll.usedLength || 0) > 0 && (
          <CodeBadge title="已切割区段历史疵点不可作废，验布默认从已切终点起跳">
            已切 0~{fmtM(roll.usedLength)}m · 余长 {fmtM(Math.max(0, roll.totalLength - roll.usedLength))}m
          </CodeBadge>
        )}

        <div className="mp-toolbar-actions">
          <RoleGuardedButton
            type="button"
            className="mp-ghost-btn"
            auth={auth}
            capability="QUALITY_WRITE"
            data-testid="insp-open-batch-defects-btn"
            onClick={() => setBatchDefectModalOpen(true)}
          >
            批量导入瑕疵
          </RoleGuardedButton>
          {roll && (
            <a
              className="mp-ghost-btn"
              href={`#/inventory?roll=${encodeURIComponent(roll.rollId)}`}
              title="跳转到母卷台账查看已切割区域与排程预占空间图"
            >
              看已切割区域
            </a>
          )}
          <a className="mp-ghost-btn" href="#/inventory/receive" title="登记母卷后返回跑布验疵">
            新建母卷
          </a>
          <RoleGuardedButton
            type="button"
            className={`btn ${pending.length > 0 && roll?.inspectionStatus === 'PASSED' ? 'pri' : ''}`}
            id="save"
            auth={auth}
            capability="QUALITY_WRITE"
            disabled={!pending.length || saving || inspectSubmitting}
            onClick={handleSaveToRoll}
          >
            保存到母卷{pending.length ? ` (${pending.length})` : ''}
          </RoleGuardedButton>
          {roll && roll.inspectionStatus !== 'SCRAPPED' && roll.inspectionStatus !== 'PASSED' && (
            <>
              <RoleGuardedButton
                type="button"
                className="btn pri"
                id="inspect-pass-btn"
                auth={auth}
                capability="QUALITY_WRITE"
                disabled={saving || inspectSubmitting}
                onClick={() => { setInspectorName((prev) => prev || roll.inspector || ''); setInspectModalAction('PASSED'); }}
              >
                ✓ 质检合格放行
              </RoleGuardedButton>
              <RoleGuardedButton
                type="button"
                className="btn"
                id="inspect-fail-btn"
                auth={auth}
                capability="QUALITY_WRITE"
                style={{ color: 'var(--err, #dc2626)' }}
                disabled={saving || inspectSubmitting}
                onClick={() => { setInspectorName((prev) => prev || roll.inspector || ''); setInspectModalAction('FAILED'); }}
              >
                判不合格
              </RoleGuardedButton>
            </>
          )}
          {roll && roll.inspectionStatus === 'PASSED' && (
            <>
              <a
                className={
                  pending.length === 0 && justPassedRollId !== roll.rollId
                    ? 'btn pri cp-cta-guide'
                    : 'btn soft-accent'
                }
                href={`#/workbench?rollId=${encodeURIComponent(roll.rollId)}&dim=2D`}
                title="母卷已质检放行，可直接携带本卷进入二维搭切工作台锁卷排料"
              >
                去搭切排料 →
              </a>
              <RoleGuardedButton
                type="button"
                className="btn"
                id="inspect-fail-btn"
                auth={auth}
                capability="QUALITY_WRITE"
                style={{ color: 'var(--err, #dc2626)' }}
                disabled={saving || inspectSubmitting}
                onClick={() => { setInspectorName((prev) => prev || roll.inspector || ''); setInspectModalAction('FAILED'); }}
              >
                复判不合格
              </RoleGuardedButton>
            </>
          )}
        </div>
      </div>

      <RoleReadOnlyBanner
        auth={auth}
        capability="QUALITY_WRITE"
        actionSummary="保存疵点、作废疵点、批量导入瑕疵与质检放行/判不合格需质检员 (INSPECTOR) 或管理员 (ADMIN)。"
      />

      {roll && roll.inspectionStatus === 'PASSED' && justPassedRollId === roll.rollId && pending.length === 0 && (
        <div style={{ padding: '8px 14px 0' }}>
          <NextStepBanner
            tone="success"
            badge="验布已放行"
            testId="inspection-passed-next-banner"
            title={`母卷 ${roll.rollId} 已质检合格放行，可立即锁定排料`}
            description={`门幅 ${fmtN(roll.width)} mm · 可用余长 ${fmtM(Math.max(0, (roll.totalLength || 0) - (roll.usedLength || 0)))} m · 已记录 ${(roll.defects || []).length} 处避让疵点。`}
            primaryAction={{
              label: '立即带卷去排料 →',
              href: `#/workbench?rollId=${encodeURIComponent(roll.rollId)}&dim=2D`,
              testId: 'inspection-next-workbench-btn'
            }}
            secondaryActions={[{ label: '查看母卷台账', href: `#/inventory?roll=${encodeURIComponent(roll.rollId)}` }]}
            onDismiss={() => setJustPassedRollId(null)}
          />
        </div>
      )}

      {!roll ? (
        <InspectionRollBoard
          rollFilter={rollFilter} onSetRollFilter={setRollFilter} rollStats={rollStats}
          rollQuery={rollQuery} onSetRollQuery={setRollQuery}
          boardRolls={boardRolls} totalRollsCount={rolls.length}
        />
      ) : (
        <InspectionCanvasWorkspace
          auth={auth} roll={roll} pending={pending} allDefects={ws.allDefects}
          historyLength={history.length} pos={ws.pos} posInputText={ws.posInputText}
          onSetPosInputText={ws.setPosInputText}
          onUpdatePos={ws.handleUpdatePos}
          step={ws.step} onSetStep={ws.setStep} speed={ws.speed} onSetSpeed={ws.setSpeed} running={ws.running}
          onToggleRunning={ws.handleToggleRunning}
          tool={ws.tool} onSetTool={ws.setTool} overview={ws.overview}
          onSetFollowMode={ws.handleSetFollowMode}
          onSetOverviewMode={ws.handleSetOverviewMode}
          panelCollapsed={ws.panelCollapsed} onTogglePanelCollapsed={() => ws.setPanelCollapsed((c) => !c)}
          saving={saving} pointerText={ws.pointerText} sel={ws.sel} onSelectIndex={ws.setSel}
          selectedDefect={ws.selectedDefect} editable={ws.editable} inCutArea={inCutArea}
          voidReason={ws.voidReason} onSetVoidReason={ws.setVoidReason} onVoidDefect={handleVoidDefect}
          fRight={ws.fRight} setFRight={ws.setFRight} fY={ws.fY} setFY={ws.setFY} fW={ws.fW} setFW={ws.setFW}
          fH={ws.fH} setFH={ws.setFH} fType={ws.fType} setFType={ws.setFType} fMargin={ws.fMargin} setFMargin={ws.setFMargin}
          onUndo={ws.handleUndo} onRemoveSelected={ws.handleRemoveSelected} onApplyManualDefect={ws.handleApplyManualDefect}
          onJumpToDefectRow={ws.handleJumpToDefectRow}
          canvasRef={ws.canvasRef} inspectionDefects={ws.inspectionDefects} inspectionZones={inspectionZones}
          emptyDemands={ws.emptyDemands} emptyPlaced={ws.emptyPlaced} selectedDefectKey={ws.selectedDefectKey}
          onCanvasInteract={ws.handleCanvasInteract} onCanvasCursor={ws.handleCanvasCursor}
          onCanvasDefectSelect={ws.handleCanvasDefectSelect} onCanvasDefectDraw={ws.handleCanvasDefectDraw}
          onCanvasDefectEdit={ws.handleCanvasDefectEdit}
        />
      )}

      <InspectionDecisionModal
        open={Boolean(inspectModalAction && roll)}
        action={inspectModalAction}
        roll={roll}
        pendingCount={pending.length}
        inspectorName={inspectorName}
        onSetInspectorName={setInspectorName}
        inspectRemarks={inspectRemarks}
        onSetInspectRemarks={setInspectRemarks}
        submitting={inspectSubmitting}
        onClose={() => {
          if (!inspectSubmitting) setInspectModalAction(null);
        }}
        onSubmit={handleSubmitInspectionDecision}
      />

      <InspectionBatchDefectModal
        open={batchDefectModalOpen}
        defaultRollId={roll?.rollId}
        auth={auth}
        onClose={() => setBatchDefectModalOpen(false)}
        onSuccessRefresh={handleBatchDefectSuccess}
      />
    </div>
  );
};
