import React, { RefObject } from 'react';
import type { CanvasMode2D, DemandItem, Scenario2DType } from '../../store/studioTypes';
import type { DefaultDirectionMode, SlittingWidthMode } from '../../store/studioSettings';
import { NumberInput } from '../../components/ui/NumberInput';
import { FocusCanvasIcon } from '../../components/ui/LayoutIcons';
import { fmtM } from '../../lib/core/util.js';
import { openCraftSettings } from './workbenchUtils';
import type { MultiMaterialCandidateRollOption, MultiMaterialFilterContext } from './workbenchTypes';

export type WorkbenchFlowStep = 1 | 2 | 3 | 4;

const WORKFLOW_STEPS: { step: WorkbenchFlowStep; label: string; title: string }[] = [
  { step: 1, label: '1. 确认需求', title: '展开左栏并聚焦需求列表，核对生产订单或模板' },
  { step: 2, label: '2. 核对材料与工艺', title: '聚焦投料来源、门幅尺寸与工艺参数' },
  {
    step: 3,
    label: '3. 排版与方案比选',
    title: '未排时展开右栏并高亮聚焦「开始排版」；已排时定位至候选方案与画布'
  },
  { step: 4, label: '4. 确认落库与交付', title: '展开右栏并定位到选定落库或下一步接力卡' }
];

export interface WorkbenchTopBarProps {
  is2D: boolean;
  setActiveDimension: (d: '2D' | '1D') => void;
  showWorkflowGuide: boolean;
  currentStage: WorkbenchFlowStep;
  stageHintText?: string;
  onSelectWorkflowStep?: (step: WorkbenchFlowStep) => void;
  leftPaneRef: RefObject<HTMLElement | null>;
  rightPaneRef: RefObject<HTMLElement | null>;
  stripRef: RefObject<HTMLDivElement | null>;
  materialControlRef?: RefObject<HTMLDivElement | null>;
  isCanvasFocused: boolean;
  onToggleFocusCanvas: () => void;
  pendingDraftCount?: number;
  onOpenDraftInbox?: () => void;

  // 2D spec
  canvasMode: CanvasMode2D;
  scenario2D: Scenario2DType;
  multiWidthsText2D: string;
  setMultiWidthsText2D: (val: string) => void;
  canvasWidthMm: number;
  canvasLengthMm: number;
  effectiveWindowStartY: number;
  pieceGapMm: number;
  trimStartMm: number;
  activeDemands2D?: DemandItem[];
  defaultDirectionMode?: DefaultDirectionMode;
  onApplyDirectionMode2D?: (mode: DefaultDirectionMode) => void;
  setCanvasSpec: (spec: Record<string, any>) => void;
  onRequestChangeMaterial2D: (spec: Record<string, any>, label: string) => void;
  onSuggestFeedWindow: () => void;
  passedRolls: any[];
  availableRemnants: any[];
  currentRoll2D: any;
  currentRemnant2D: any;
  multiPreferRemnants: boolean;
  multiMaxRemnants: number;
  multiCandidateRollIds: string[];
  multiCandidateRollOptions: MultiMaterialCandidateRollOption[];
  multiFilterContext: MultiMaterialFilterContext;

  // 1D spec
  slitMaterialMode: 'VIRTUAL_ROLL' | 'STOCK_ROLL';
  slitMotherWidthMm: number;
  slitFixedLengthMm: number;
  slitLeftTrimMm: number;
  slitRightTrimMm: number;
  slitWidthMode: SlittingWidthMode;
  slitMinWidthMm: number;
  slitMaxWidthMm: number;
  currentRoll1D: any;
  setSlitSpec: (spec: Record<string, any>) => void;
  onRequestChangeMaterial1D: (spec: Record<string, any>, label: string) => void;
}

export const WorkbenchTopBar: React.FC<WorkbenchTopBarProps> = React.memo(({
  is2D, setActiveDimension, showWorkflowGuide, currentStage, stageHintText, onSelectWorkflowStep,
  leftPaneRef, rightPaneRef, stripRef, materialControlRef, isCanvasFocused, onToggleFocusCanvas,
  pendingDraftCount = 0, onOpenDraftInbox, canvasMode, scenario2D, multiWidthsText2D,
  setMultiWidthsText2D, canvasWidthMm, canvasLengthMm, effectiveWindowStartY, pieceGapMm,
  trimStartMm, activeDemands2D = [], defaultDirectionMode = 'FIXED', onApplyDirectionMode2D,
  setCanvasSpec, onRequestChangeMaterial2D, onSuggestFeedWindow, passedRolls,
  availableRemnants, currentRoll2D, currentRemnant2D, multiPreferRemnants, multiMaxRemnants,
  multiCandidateRollIds, multiCandidateRollOptions, multiFilterContext, slitMaterialMode,
  slitMotherWidthMm, slitFixedLengthMm, slitLeftTrimMm, slitRightTrimMm, slitWidthMode,
  slitMinWidthMm, slitMaxWidthMm, currentRoll1D, setSlitSpec, onRequestChangeMaterial1D
}) => {
  const minRollStartY = currentRoll2D ? Math.max(0, Number(currentRoll2D.usedLength) || 0) : 0;
  const maxRollStartY = currentRoll2D
    ? Math.max(minRollStartY, Math.floor((Number(currentRoll2D.totalLength) || 0) - 500))
    : 0;
  const eligibleMultiRollsCount = multiCandidateRollOptions.filter((r) => r.eligible).length;
  const selectedRollSet = new Set(multiCandidateRollIds);
  const topDirState: DefaultDirectionMode | 'MIXED' = (() => {
    if (!activeDemands2D.length) return defaultDirectionMode;
    let first: DefaultDirectionMode | null = null;
    for (const d of activeDemands2D) {
      const cur: DefaultDirectionMode = d.allowRotation
        ? 'ROTATE_90'
        : d.allowHalfTurn
        ? 'HALF_180'
        : 'FIXED';
      if (first === null) first = cur;
      else if (first !== cur) return 'MIXED';
    }
    return first ?? defaultDirectionMode;
  })();
  const topDirShort =
    topDirState === 'MIXED'
      ? '混排'
      : topDirState === 'HALF_180'
      ? '180°'
      : topDirState === 'ROTATE_90'
      ? '90°'
      : '单向';
  const toggleMultiCandidateRoll = (rollId: string) => {
    const next = selectedRollSet.has(rollId)
      ? multiCandidateRollIds.filter((id) => id !== rollId)
      : [...multiCandidateRollIds, rollId];
    setCanvasSpec({ multiCandidateRollIds: next });
  };

  const handleStepClick = (step: WorkbenchFlowStep) => {
    if (onSelectWorkflowStep) {
      onSelectWorkflowStep(step);
      return;
    }
    const target =
      step === 1
        ? leftPaneRef.current
        : step === 2
        ? materialControlRef?.current || leftPaneRef.current
        : step === 3
        ? stripRef.current || rightPaneRef.current
        : rightPaneRef.current;
    target?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  };

  return (
    <div className="studio-top-bar" style={{ flexDirection: 'column', alignItems: 'stretch', gap: 5 }}>
      {/* 主控制单行：1366×768 紧凑单行排布，低频辅助项收拢进工艺/工位弹出面板 */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 7, width: '100%', flexWrap: 'wrap', minWidth: 0 }}>
        <h1 className="studio-title" style={{ whiteSpace: 'nowrap', flexShrink: 0 }}>
          搭切工作台
        </h1>

        <div className="seg" role="group" aria-label="裁切维度" style={{ flexShrink: 0 }}>
          <button type="button" className={is2D ? 'on' : ''} aria-pressed={is2D} onClick={() => setActiveDimension('2D')}>
            二维排料
          </button>
          <button type="button" className={!is2D ? 'on' : ''} aria-pressed={!is2D} onClick={() => setActiveDimension('1D')}>
            一维分切
          </button>
        </div>

        {/* 投料源与尺寸控制区（步骤 2 精准聚焦与定位高亮） */}
        <div
          ref={materialControlRef}
          style={{ display: 'inline-flex', alignItems: 'center', gap: 7, flexWrap: 'wrap', minWidth: 0, borderRadius: 8 }}
        >
          {is2D ? (
            <>
              <div className="seg" role="group" aria-label="母卷投料来源" style={{ flexShrink: 0 }}>
                <button
                  type="button"
                  className={canvasMode === 'FREE_CANVAS' ? 'on' : ''}
                  aria-pressed={canvasMode === 'FREE_CANVAS'}
                  onClick={() =>
                    canvasMode !== 'FREE_CANVAS' &&
                    onRequestChangeMaterial2D({ canvasMode: 'FREE_CANVAS', windowStartY2D: null }, '切换至「默认新母卷」')
                  }
                >
                  默认新母卷
                </button>
                <button
                  type="button"
                  className={canvasMode === 'STOCK_ROLL' ? 'on' : ''}
                  aria-pressed={canvasMode === 'STOCK_ROLL'}
                  onClick={() =>
                    canvasMode !== 'STOCK_ROLL' &&
                    onRequestChangeMaterial2D({ canvasMode: 'STOCK_ROLL', windowStartY2D: null }, '切换至「现有母卷」')
                  }
                >
                  现有母卷 ({passedRolls.length})
                </button>
                <button
                  type="button"
                  className={canvasMode === 'REMNANT' ? 'on' : ''}
                  aria-pressed={canvasMode === 'REMNANT'}
                  onClick={() =>
                    canvasMode !== 'REMNANT' &&
                    onRequestChangeMaterial2D({ canvasMode: 'REMNANT', windowStartY2D: null }, '切换至「在库料头」')
                  }
                >
                  在库料头 ({availableRemnants.length})
                </button>
                <button
                  type="button"
                  className={canvasMode === 'MULTI_MATERIAL' ? 'on' : ''}
                  aria-pressed={canvasMode === 'MULTI_MATERIAL'}
                  title="跨多块在库料头接力消化 + 多卷在库母卷对比联合排产"
                  onClick={() =>
                    canvasMode !== 'MULTI_MATERIAL' &&
                    onRequestChangeMaterial2D({ canvasMode: 'MULTI_MATERIAL', windowStartY2D: null }, '切换至「多料联排」')
                  }
                >
                  多料联排
                </button>
              </div>

              {canvasMode === 'FREE_CANVAS' ? (
                <div className="studio-canvas-inputs">
                  {scenario2D === 'MULTI_WIDTH' ? (
                    <label>
                      <span>门幅列表</span>
                      <input
                        className="field num"
                        style={{ width: 136 }}
                        value={multiWidthsText2D}
                        onChange={(e) => setMultiWidthsText2D(e.target.value)}
                        placeholder="1500, 1650, 1800"
                      />
                      <em>mm</em>
                    </label>
                  ) : (
                    <label>
                      <span>门幅 W</span>
                      <NumberInput
                        className="field num"
                        style={{ width: 64 }}
                        min={300}
                        fallback={1500}
                        value={canvasWidthMm}
                        onValueChange={(w) => setCanvasSpec({ canvasWidthMm: w })}
                      />
                      <em>mm</em>
                    </label>
                  )}
                  <label>
                    <span>版长 L</span>
                    <NumberInput
                      className="field num"
                      style={{ width: 66 }}
                      min={500}
                      fallback={2000}
                      value={canvasLengthMm}
                      onValueChange={(l) => setCanvasSpec({ canvasLengthMm: l })}
                    />
                    <em>mm</em>
                  </label>
                </div>
              ) : canvasMode === 'STOCK_ROLL' ? (
                <div className="studio-canvas-inputs">
                  <label>
                    <span>母卷</span>
                    <select
                      className="field"
                      style={{ maxWidth: 190 }}
                      value={currentRoll2D?.rollId || ''}
                      onChange={(e) => {
                        const r = passedRolls.find((x) => x.rollId === e.target.value);
                        onRequestChangeMaterial2D(
                          {
                            selectedRollId: e.target.value,
                            windowStartY2D: null,
                            ...(r ? { canvasWidthMm: r.width, materialModel2D: r.rollModel } : {})
                          },
                          `切换实卷至 ${e.target.value}`
                        );
                      }}
                    >
                      {passedRolls.map((r) => (
                        <option key={r.rollId} value={r.rollId}>
                          {r.rollId} · {r.rollModel} (W{r.width} · 余{fmtM(r.currentRemainingLength)}m)
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    <span>拉布长 L</span>
                    <NumberInput
                      className="field num"
                      style={{ width: 64 }}
                      min={500}
                      fallback={2000}
                      value={canvasLengthMm}
                      onValueChange={(l) => setCanvasSpec({ canvasLengthMm: l })}
                    />
                    <em>mm</em>
                  </label>
                </div>
              ) : canvasMode === 'REMNANT' ? (
                <div className="studio-canvas-inputs">
                  <label>
                    <span>料头</span>
                    <select
                      className="field"
                      style={{ maxWidth: 210 }}
                      value={currentRemnant2D?.id || ''}
                      onChange={(e) =>
                        onRequestChangeMaterial2D(
                          { selectedRemnantId: e.target.value, windowStartY2D: null },
                          `切换料头至 ${e.target.value}`
                        )
                      }
                    >
                      {availableRemnants.map((rm) => (
                        <option key={rm.id} value={rm.id}>
                          {rm.id} · {rm.materialBatch} ({rm.width}×{rm.length}mm)
                        </option>
                      ))}
                    </select>
                  </label>
                </div>
              ) : (
                <div className="studio-canvas-inputs wb-multi-controls">
                  <label className="wb-multi-check" title="先跨多块在库合格料头接力消化裁片，再将剩余件送入多卷母卷比选">
                    <input
                      type="checkbox"
                      checked={multiPreferRemnants}
                      onChange={(e) => setCanvasSpec({ multiPreferRemnants: e.target.checked })}
                    />
                    <span>优先料头</span>
                  </label>
                  <label title="最多连续接力消化的在库料头块数（0–20）">
                    <span>上限</span>
                    <NumberInput
                      className="field num"
                      style={{ width: 46 }}
                      min={0}
                      max={20}
                      integer
                      fallback={6}
                      disabled={!multiPreferRemnants}
                      value={multiMaxRemnants}
                      onValueChange={(v) => setCanvasSpec({ multiMaxRemnants: v })}
                    />
                    <em>块</em>
                  </label>
                  <details className="craft-disclosure wb-multi-roll-picker">
                    <summary title="选择参与多料联排对比的在库母卷（默认按品号/缸号/色号自动匹配全部合格同型卷）">
                      候选母卷{' '}
                      <span className="num">
                        {multiCandidateRollIds.length > 0
                          ? `已选 ${multiCandidateRollIds.length}`
                          : `同型 (${eligibleMultiRollsCount})`}
                      </span>
                    </summary>
                    <div className="craft-disclosure-panel wb-multi-roll-panel">
                      <div className="wb-multi-roll-head">
                        <span>勾选特定母卷（留空=全部合格同型卷）</span>
                        <div className="wb-multi-roll-head-actions">
                          {multiCandidateRollIds.length > 0 && (
                            <button
                              type="button"
                              className="wb-tiny-ghost"
                              onClick={() => setCanvasSpec({ multiCandidateRollIds: [] })}
                            >
                              恢复全部同型
                            </button>
                          )}
                          {eligibleMultiRollsCount > 0 && (
                            <button
                              type="button"
                              className="wb-tiny-ghost"
                              onClick={() =>
                                setCanvasSpec({
                                  multiCandidateRollIds: multiCandidateRollOptions
                                    .filter((r) => r.eligible)
                                    .map((r) => r.rollId)
                                })
                              }
                            >
                              全选同型
                            </button>
                          )}
                        </div>
                      </div>
                      {(multiFilterContext.materialModel ||
                        multiFilterContext.requiredBatchNo ||
                        multiFilterContext.requiredColor) && (
                        <div className="wb-multi-guard-chips num">
                          {multiFilterContext.materialModel && <span>品号 {multiFilterContext.materialModel}</span>}
                          {multiFilterContext.requiredBatchNo && (
                            <span>
                              · 缸号 {multiFilterContext.requiredBatchNo}
                              {multiFilterContext.strictBatchMatch ? ' (强同缸)' : ''}
                            </span>
                          )}
                          {multiFilterContext.requiredColor && <span>· 色号 {multiFilterContext.requiredColor}</span>}
                        </div>
                      )}
                      {multiCandidateRollOptions.length === 0 ? (
                        <div className="wb-multi-roll-empty">暂无已质检放行的在库合格母卷</div>
                      ) : (
                        <div className="wb-multi-roll-list">
                          {multiCandidateRollOptions.map((opt) => {
                            const checked = selectedRollSet.has(opt.rollId);
                            return (
                              <label
                                key={opt.rollId}
                                className={`wb-multi-roll-opt${checked ? ' is-checked' : ''}${opt.blockedByStrict ? ' is-disabled' : ''}`}
                                title={opt.mismatchReason || `${opt.rollId} · ${opt.rollModel}`}
                              >
                                <input
                                  type="checkbox"
                                  checked={checked}
                                  disabled={opt.blockedByStrict}
                                  onChange={() => toggleMultiCandidateRoll(opt.rollId)}
                                />
                                <div className="wb-multi-roll-opt-body">
                                  <div className="wb-multi-roll-opt-top num">
                                    <b>{opt.rollId}</b>
                                    <span>W{opt.width}</span>
                                    <span>余{fmtM(opt.availableLengthMm)}m</span>
                                    <span className="sp" />
                                    {opt.eligible ? (
                                      <span className="tag ok">同型适配</span>
                                    ) : (
                                      <span className="tag warn">{opt.mismatchReason || '非同型'}</span>
                                    )}
                                  </div>
                                  <div className="wb-multi-roll-opt-sub">
                                    {opt.rollModel || '未登记品号'}
                                    {opt.batchNo ? ` · 缸号 ${opt.batchNo}` : ''}
                                    {opt.color ? ` · ${opt.color}` : ''}
                                  </div>
                                </div>
                              </label>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  </details>
                </div>
              )}

              {/* 紧凑工艺 & 低频辅助面板（收拢常用门幅与实卷起切 Y / 建议拉布） */}
              <details className="craft-disclosure">
                <summary>
                  工艺{' '}
                  <span className="num">
                    {canvasMode === 'STOCK_ROLL' && currentRoll2D
                      ? `Y${effectiveWindowStartY} · 距${pieceGapMm} · ${topDirShort}`
                      : `距${pieceGapMm} · 头${trimStartMm} · ${topDirShort}`}
                  </span>
                </summary>
                <div className="craft-disclosure-panel" style={{ minWidth: 242 }}>
                  {canvasMode === 'FREE_CANVAS' && scenario2D !== 'MULTI_WIDTH' && (
                    <div
                      style={{
                        display: 'flex',
                        flexDirection: 'column',
                        gap: 5,
                        paddingBottom: 6,
                        borderBottom: '1px solid var(--cp-divider, rgba(15, 23, 42, 0.08))'
                      }}
                    >
                      <span style={{ fontSize: 11, color: 'var(--cp-ink-3, #8e929b)' }}>常用门幅快捷切换 (mm)</span>
                      <div className="width-quick-pills" role="group" aria-label="常用门幅" style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
                        {[1220, 1500, 1650, 1800, 2000].map((w) => (
                          <button
                            key={w}
                            type="button"
                            className={canvasWidthMm === w ? 'on' : ''}
                            aria-pressed={canvasWidthMm === w}
                            onClick={() => setCanvasSpec({ canvasWidthMm: w })}
                          >
                            {w}
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {canvasMode === 'STOCK_ROLL' && currentRoll2D && (
                    <div
                      style={{
                        display: 'flex',
                        flexDirection: 'column',
                        gap: 6,
                        paddingBottom: 6,
                        borderBottom: '1px solid var(--cp-divider, rgba(15, 23, 42, 0.08))'
                      }}
                    >
                      <label title="调节本次连续开卷工位起切位置（仅调整试算窗口，不扣库存）">
                        <span>工位起切 Y (mm)</span>
                        <NumberInput
                          className="field num"
                          min={minRollStartY}
                          max={maxRollStartY}
                          step={50}
                          fallback={minRollStartY}
                          value={effectiveWindowStartY}
                          onValueChange={(v) =>
                            setCanvasSpec({ windowStartY2D: Math.max(minRollStartY, Math.min(maxRollStartY, v)) })
                          }
                        />
                      </label>
                      {maxRollStartY > minRollStartY && (
                        <input
                          type="range"
                          className="wb-starty-slider"
                          style={{ width: '100%' }}
                          aria-label="连续开卷工位起切点滑块"
                          min={minRollStartY}
                          max={maxRollStartY}
                          step={50}
                          value={effectiveWindowStartY}
                          onChange={(e) => setCanvasSpec({ windowStartY2D: Number(e.target.value) })}
                        />
                      )}
                      <button
                        type="button"
                        className="btn sm"
                        style={{ width: '100%', justifyContent: 'center' }}
                        title="根据当前需求长度、面积与母卷疵点自动建议拉布窗口（仅更新预览，不写库）"
                        onClick={onSuggestFeedWindow}
                      >
                        按需求建议拉布
                      </button>
                    </div>
                  )}

                  <label>
                    <span>裁片安全间距 (mm)</span>
                    <NumberInput
                      className="field num"
                      min={0}
                      max={50}
                      fallback={0}
                      value={pieceGapMm}
                      onValueChange={(v) => setCanvasSpec({ pieceGapMm: v })}
                    />
                  </label>
                  <label>
                    <span>首端修边切头 (mm)</span>
                    <NumberInput
                      className="field num"
                      min={0}
                      max={200}
                      fallback={0}
                      value={trimStartMm}
                      onValueChange={(v) => setCanvasSpec({ trimStartMm: v })}
                    />
                  </label>
                  {onApplyDirectionMode2D && (
                    <div
                      style={{
                        display: 'flex',
                        flexDirection: 'column',
                        gap: 5,
                        paddingTop: 6,
                        borderTop: '1px solid var(--cp-divider, rgba(15, 23, 42, 0.08))'
                      }}
                    >
                      <span style={{ fontSize: 11, color: 'var(--cp-ink-3, #8e929b)' }}>
                        裁切方向（{topDirState === 'MIXED' ? '按件混排' : topDirState === 'HALF_180' ? '允许 180°' : topDirState === 'ROTATE_90' ? '允许 90°' : '0° 单向'}）
                      </span>
                      <div className="seg" role="radiogroup" aria-label="顶栏工作台裁切方向" style={{ width: '100%' }}>
                        {([
                          { value: 'FIXED', label: '0° 单向' },
                          { value: 'HALF_180', label: '允许 180°' },
                          { value: 'ROTATE_90', label: '允许 90°' }
                        ] as const).map((opt) => (
                          <button
                            key={opt.value}
                            type="button"
                            role="radio"
                            aria-checked={topDirState === opt.value}
                            style={{ flex: 1, justifyContent: 'center' }}
                            className={topDirState === opt.value ? 'on' : ''}
                            onClick={() => onApplyDirectionMode2D(opt.value)}
                          >
                            {opt.label}
                          </button>
                        ))}
                      </div>
                    </div>
                  )}
                  <button
                    type="button"
                    className="btn sm"
                    style={{ width: '100%', justifyContent: 'center', marginTop: 2 }}
                    onClick={(e) => {
                      e.currentTarget.closest('details')?.removeAttribute('open');
                      openCraftSettings();
                    }}
                  >
                    更多全局工艺设置…
                  </button>
                </div>
              </details>
            </>
          ) : (
            <>
              <div className="seg" role="group" aria-label="一维母卷来源" style={{ flexShrink: 0 }}>
                <button
                  type="button"
                  className={slitMaterialMode === 'VIRTUAL_ROLL' ? 'on' : ''}
                  aria-pressed={slitMaterialMode === 'VIRTUAL_ROLL'}
                  onClick={() =>
                    slitMaterialMode !== 'VIRTUAL_ROLL' &&
                    onRequestChangeMaterial1D({ slitMaterialMode: 'VIRTUAL_ROLL' }, '一维母卷切换至「默认新母卷」')
                  }
                >
                  默认新母卷
                </button>
                <button
                  type="button"
                  className={slitMaterialMode === 'STOCK_ROLL' ? 'on' : ''}
                  aria-pressed={slitMaterialMode === 'STOCK_ROLL'}
                  onClick={() =>
                    slitMaterialMode !== 'STOCK_ROLL' &&
                    onRequestChangeMaterial1D(
                      {
                        slitMaterialMode: 'STOCK_ROLL',
                        slitAvoidDefects: true,
                        ...(currentRoll1D ? { slitRollId: currentRoll1D.rollId, slitMotherWidthMm: currentRoll1D.width } : {})
                      },
                      '一维母卷切换至「现有母卷」'
                    )
                  }
                >
                  现有母卷 ({passedRolls.length})
                </button>
              </div>

              {slitMaterialMode === 'VIRTUAL_ROLL' ? (
                <div className="studio-canvas-inputs">
                  <label>
                    <span>母卷幅宽</span>
                    <NumberInput
                      className="field num"
                      style={{ width: 68 }}
                      min={500}
                      fallback={2000}
                      value={slitMotherWidthMm}
                      onValueChange={(w) => {
                        const usable = Math.max(100, w - slitLeftTrimMm - slitRightTrimMm);
                        const nextMax = Math.min(slitMaxWidthMm, usable);
                        setSlitSpec({
                          slitMotherWidthMm: w,
                          slitMaxWidthMm: nextMax,
                          slitMinWidthMm: slitWidthMode === 'FIXED' ? nextMax : Math.min(slitMinWidthMm, nextMax)
                        });
                      }}
                    />
                    <em>mm</em>
                  </label>
                  <label>
                    <span>定长</span>
                    <NumberInput
                      className="field num"
                      style={{ width: 68 }}
                      min={100}
                      value={slitFixedLengthMm}
                      onValueChange={(v) => setSlitSpec({ slitFixedLengthMm: v })}
                    />
                    <em>mm</em>
                  </label>
                </div>
              ) : (
                <div className="studio-canvas-inputs">
                  <label>
                    <span>实卷</span>
                    <select
                      className="field"
                      style={{ maxWidth: 196 }}
                      value={currentRoll1D?.rollId || ''}
                      onChange={(e) => {
                        const r = passedRolls.find((x) => x.rollId === e.target.value);
                        const usable = r ? Math.max(100, r.width - slitLeftTrimMm - slitRightTrimMm) : slitMaxWidthMm;
                        onRequestChangeMaterial1D(
                          {
                            slitRollId: e.target.value,
                            ...(r
                              ? {
                                  slitMotherWidthMm: r.width,
                                  slitMaterialModel: r.rollModel,
                                  slitMaxWidthMm: Math.min(slitMaxWidthMm, usable),
                                  slitMinWidthMm:
                                    slitWidthMode === 'FIXED'
                                      ? Math.min(slitMaxWidthMm, usable)
                                      : Math.min(slitMinWidthMm, Math.min(slitMaxWidthMm, usable))
                                }
                              : {})
                          },
                          `一维实卷切换至 ${e.target.value}`
                        );
                      }}
                    >
                      {passedRolls.map((r) => (
                        <option key={r.rollId} value={r.rollId}>
                          {r.rollId} (W{r.width}mm · 余{fmtM(r.currentRemainingLength)}m)
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    <span>定长</span>
                    <NumberInput
                      className="field num"
                      style={{ width: 66 }}
                      min={100}
                      value={slitFixedLengthMm}
                      onValueChange={(v) => setSlitSpec({ slitFixedLengthMm: v })}
                    />
                    <em>mm</em>
                  </label>
                </div>
              )}
            </>
          )}
        </div>

        <span className="sp" />

        {onOpenDraftInbox && (
          <button
            type="button"
            className="btn sm wb-draft-inbox-trigger"
            onClick={onOpenDraftInbox}
            title="打开待确认草案收件箱（仅预览核对，未扣减库存）"
            data-testid="draft-inbox-trigger"
          >
            <span>待审草案</span>
            <span className={`wb-draft-count-badge num ${pendingDraftCount > 0 ? '' : 'is-zero'}`}>
              {pendingDraftCount}
            </span>
          </button>
        )}

        <button
          type="button"
          className={`btn sm wb-focus-btn ${isCanvasFocused ? 'on' : ''}`}
          aria-pressed={isCanvasFocused}
          aria-label={isCanvasFocused ? '恢复左右侧栏' : '专注画布（收起左右侧栏）'}
          title={isCanvasFocused ? '恢复左右侧栏 (Alt+\\)' : '收起左右侧栏专注画布 (Alt+\\)'}
          onClick={onToggleFocusCanvas}
        >
          <FocusCanvasIcon active={isCanvasFocused} />
          <span>{isCanvasFocused ? '恢复面板' : '专注画布'}</span>
        </button>
      </div>

      {/* 默认常显 4 步流程引导带：独立超紧凑单行，绝不打乱上方控制条 */}
      {showWorkflowGuide && (
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            width: '100%',
            paddingTop: 5,
            borderTop: '1px solid var(--cp-divider, rgba(15, 23, 42, 0.06))',
            flexWrap: 'wrap'
          }}
        >
          <div className="stage-stepper" role="group" aria-label="排程流程引导">
            {WORKFLOW_STEPS.map((item, idx) => {
              const isActive = currentStage === item.step;
              const isDone = item.step < currentStage;
              return (
                <React.Fragment key={item.step}>
                  {idx > 0 && (
                    <span className="stage-arrow" aria-hidden="true">
                      ›
                    </span>
                  )}
                  <button
                    type="button"
                    className={isActive ? 'active' : ''}
                    aria-current={isActive ? 'step' : undefined}
                    title={item.title}
                    onClick={() => handleStepClick(item.step)}
                    style={
                      isDone
                        ? { color: 'var(--ok, #059669)', fontWeight: 500 }
                        : isActive
                        ? { color: 'var(--cp-accent-ink, var(--cp-ink, #18181b))' }
                        : undefined
                    }
                  >
                    <b>
                      {isDone ? '✓ ' : ''}
                      {item.label}
                    </b>
                  </button>
                </React.Fragment>
              );
            })}
          </div>
          {stageHintText && (
            <span
              style={{
                fontSize: 11.5,
                color: 'var(--cp-ink-3, #71717a)',
                whiteSpace: 'nowrap',
                overflow: 'hidden',
                textOverflow: 'ellipsis'
              }}
            >
              {stageHintText}
            </span>
          )}
        </div>
      )}
    </div>
  );
});
