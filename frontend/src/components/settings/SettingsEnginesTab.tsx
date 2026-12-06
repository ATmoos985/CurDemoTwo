import React from 'react';
import { toast, fmtN } from '../../lib/core/util.js';
import {
  ConstraintPackId,
  DEFAULT_SLITTING_SOLVER_SETTINGS,
  SettingsTabId,
  SlittingEngineId,
  SlittingProfile,
  StudioSettings,
  WORKBENCH_STRATEGIES_2D
} from '../../store/studioSettings';
import {
  buildResetPackOverridesPatch,
  hasPackOverrides,
  resolveEffectiveConstraintPack
} from '../../store/constraintPackSettings';
import {
  listConstraintPacks,
  summarizeConstraintPackPrimitives
} from '../../lib/domain/industry-profiles.js';
import { NumberInput } from '../ui/NumberInput';
import {
  BinarySegmented,
  PresetNumberControl,
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from '../ui/SettingsPrimitives';
import { formatEngineDisplayName, formatEngineModeLabel } from './settingsMeta';

export interface SettingsEnginesTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  cap: any;
  capLoading: boolean;
  capError: string | null;
  allEngines: any[];
  onRefreshStatus: () => void;
  onToggleStrategy: (strategyId: string, nextChecked: boolean) => void;
  highlightedRowId?: string | null;
  onSwitchTab?: (tab: SettingsTabId) => void;
}

export const SettingsEnginesTab: React.FC<SettingsEnginesTabProps> = ({
  panelRef,
  draft,
  patchDraft,
  cap,
  capLoading,
  capError,
  allEngines,
  onRefreshStatus,
  onToggleStrategy,
  highlightedRowId,
  onSwitchTab
}) => {
  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-engines"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          <SettingsGroupCard title="二维求解时限与容错" titleId="cfg-group-2d-budget">
            <SettingsRow
              rowId="cfg-row-time2d"
              highlighted={highlightedRowId === 'cfg-row-time2d'}
              htmlFor="s-time"
              label="基准求解时限"
              description="二维排料单轮计算的预算时间上限（1 – 60 秒）"
            >
              <PresetNumberControl
                id="s-time"
                ariaLabel="二维时限快捷档"
                value={draft.timeLimitSeconds}
                presets={[3, 5, 10, 30].map((v) => ({ value: v, label: `${v}s` }))}
                unit="s"
                min={1}
                max={60}
                inputWidth={54}
                onChange={(v) => patchDraft({ timeLimitSeconds: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-fallback"
              highlighted={highlightedRowId === 'cfg-row-fallback'}
              label="主引擎不可用时自动切换备用引擎"
              description="当高精度本地内核超时或未就绪时自动回退至内置 Java 引擎"
            >
              <BinarySegmented
                ariaLabel="主引擎不可用时自动切换备用引擎"
                checked={draft.allowFallback}
                onChange={(checked) => patchDraft({ allowFallback: checked })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-constraint-pack"
              highlighted={highlightedRowId === 'cfg-row-constraint-pack'}
              label="行业契约包 (ConstraintPack)"
              description={(() => {
                const effectivePack = resolveEffectiveConstraintPack(draft);
                const pills = summarizeConstraintPackPrimitives(effectivePack);
                const customized = hasPackOverrides(draft);
                return (
                  <>
                    <div>按行业预设四边安全留边、顺纹封边、激光引入线/热分散与成套齐套约束，缺省保持纯几何求解</div>
                    <div
                      className="mp-cfg-pack-pills"
                      data-testid="constraint-pack-primitives"
                      style={{ display: 'flex', flexWrap: 'wrap', gap: 6, marginTop: 6, alignItems: 'center' }}
                    >
                      {customized && (
                        <span className="sc-state-chip">已自定义</span>
                      )}
                      {pills.length > 0 ? (
                        pills.map((text) => (
                          <span key={text} className="mp-cfg-sub-pill num">
                            {text}
                          </span>
                        ))
                      ) : (
                        <span className="mp-cfg-sub-pill">当前未启用（纯几何求解）</span>
                      )}
                      {onSwitchTab && (
                        <button
                          type="button"
                          className="btn sm"
                          style={{ marginLeft: 4 }}
                          onClick={() => onSwitchTab('craft')}
                        >
                          前往裁切工艺精调原语 ↗
                        </button>
                      )}
                    </div>
                  </>
                );
              })()}
            >
              <SegmentedPill<ConstraintPackId>
                ariaLabel="行业契约包"
                size="sm"
                value={draft.constraintPackId}
                options={[
                  { value: 'none', label: '不启用' },
                  ...(listConstraintPacks() as any[]).map((pk) => ({
                    value: pk.packId as ConstraintPackId,
                    label: pk.name.split(' · ')[0]
                  }))
                ]}
                onChange={(v) => {
                  patchDraft(buildResetPackOverridesPatch(v));
                }}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-stagnation"
              highlighted={highlightedRowId === 'cfg-row-stagnation'}
              htmlFor="s-stagnation-ms"
              label="极速早停停滞阈值"
              description="已有可行解后连续无显著提升时提前收工（0 表示不启用，建议 1200–3500 ms）"
            >
              <PresetNumberControl
                id="s-stagnation-ms"
                ariaLabel="极速早停快捷档"
                value={draft.stagnationMs}
                presets={[
                  { value: 0, label: '关闭' },
                  { value: 1200, label: '1.2s' },
                  { value: 2000, label: '2.0s' },
                  { value: 3500, label: '3.5s' }
                ]}
                unit="ms"
                min={0}
                max={60000}
                step={200}
                inputWidth={64}
                onChange={(v) => patchDraft({ stagnationMs: v })}
              />
            </SettingsRow>
          </SettingsGroupCard>

          <SettingsGroupCard
            id="cfg-row-strategies2d"
            title="二维并行排料策略"
            titleId="cfg-group-2d-strategies"
            badge={
              <code className="mp-cfg-sub-pill num">
                已启用 {draft.enabledStrategies2D.length} / {WORKBENCH_STRATEGIES_2D.length}
              </code>
            }
          >
            {WORKBENCH_STRATEGIES_2D.map((st) => {
              const enabled = draft.enabledStrategies2D.includes(st.id);
              const inputId = `cfg-strategy-${st.id}`;
              return (
                <SettingsRow
                  key={st.id}
                  highlighted={highlightedRowId === 'cfg-row-strategies2d'}
                  dataAttributes={{ 'data-strategy-id': st.id }}
                  label={
                    <>
                      <span>{st.name}</span>
                      <span className="mp-cfg-sub-pill num">{st.badge}</span>
                    </>
                  }
                  description={st.shortTag}
                >
                  <BinarySegmented
                    id={inputId}
                    ariaLabel={`启用二维策略 ${st.name}`}
                    checked={enabled}
                    onChange={(nextChecked) => onToggleStrategy(st.id, nextChecked)}
                  />
                </SettingsRow>
              );
            })}
          </SettingsGroupCard>

          <SettingsGroupCard
            id="cfg-slitting-1d-card"
            title="一维分切求解参数"
            titleId="cfg-group-1d-slitting"
            badge={
              <code className="mp-cfg-sub-pill num">
                {draft.slitProfile === 'QUALITY' ? '精确解' : '快捷解'}
              </code>
            }
            action={
              <button
                type="button"
                className="btn sm"
                onClick={() => {
                  patchDraft({ ...DEFAULT_SLITTING_SOLVER_SETTINGS });
                  toast('已恢复一维分切默认参数');
                }}
              >
                恢复一维默认
              </button>
            }
          >
            <SettingsRow
              rowId="cfg-row-slit-profile"
              highlighted={highlightedRowId === 'cfg-row-slit-profile'}
              label="默认求解档位"
              description={
                draft.slitProfile === 'QUALITY'
                  ? '精确解：最终生产优化解，执行深度压车、压组与批量规整'
                  : '快捷解：数秒内预览能否搭切与是否需要超产，自动跳过批量规整'
              }
            >
              <SegmentedPill<SlittingProfile>
                ariaLabel="一维默认求解档位"
                value={draft.slitProfile}
                options={[
                  { value: 'FAST', label: '快捷解' },
                  { value: 'QUALITY', label: '精确解' }
                ]}
                onChange={(v) => patchDraft({ slitProfile: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-slit-engine"
              highlighted={highlightedRowId === 'cfg-row-slit-engine'}
              label="一维求解引擎"
              description={
                draft.slitEngine === 'highs-1d'
                  ? '1D2.0（可选）：全空间枚举 + IR-L1 稀疏精确与数学下界证明'
                  : '1D1.0（默认）：覆盖快捷预览、精确压车及全套物理约束兜底'
              }
            >
              <SegmentedPill<SlittingEngineId>
                ariaLabel="一维求解引擎"
                value={draft.slitEngine || 'ortools-1d'}
                options={[
                  { value: 'ortools-1d', label: '1D1.0（默认）' },
                  { value: 'highs-1d', label: '1D2.0（可选）' }
                ]}
                onChange={(v) => patchDraft({ slitEngine: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-slit-both"
              highlighted={highlightedRowId === 'cfg-row-slit-both'}
              label="工作台同时对照快捷解与精确解"
              description="关闭时仅运行所选档位，响应更快"
            >
              <BinarySegmented
                id="cfg-slit-run-both"
                ariaLabel="工作台同时对照快捷解与精确解"
                checked={draft.slitRunBothProfiles}
                onChange={(checked) => patchDraft({ slitRunBothProfiles: checked })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-slit-time"
              highlighted={highlightedRowId === 'cfg-row-slit-time'}
              htmlFor="cfg-slit-time"
              label="一维总求解时限"
              description="一维分切多阶段优化的总时间预算（1 – 180 秒）"
            >
              <PresetNumberControl
                id="cfg-slit-time"
                ariaLabel="一维时限快捷档"
                value={draft.slitTimeLimitSeconds}
                presets={[10, 30, 60, 120, 180].map((v) => ({ value: v, label: `${v}s` }))}
                unit="s"
                min={1}
                max={180}
                inputWidth={60}
                onChange={(v) => patchDraft({ slitTimeLimitSeconds: v })}
              />
            </SettingsRow>

            {draft.developerMode && (
              <>
                {(
                  [
                    ['cfg-slit-topk', 'slitTopK', 'TOP K 超产宽度', '允许超产的前 K 个大需求宽幅（默认 3）', 0, 50, 1, 96, 'cfg-row-slit-adv'],
                    ['cfg-slit-max-iter', 'slitMaxIterations', '最大迭代轮次', '方案生成循环上限（默认 300）', 1, 5000, 10, 96, undefined],
                    ['cfg-slit-max-pat', 'slitMaxPatterns', '最大花型池', '候选分切花型池上限（默认 800）', 1, 20000, 50, 96, undefined],
                    ['cfg-slit-max-distinct', 'slitMaxDistinctWidths', '单卷不同宽幅上限', '单支母卷最多搭切不同规格数（默认 6，自动兼顾 ≤4 宽幅简洁组合）', 1, 20, 1, 96, undefined],
                    ['cfg-slit-stage-ms', 'slitStageTimeLimitMs', '单阶段求解时限（毫秒）', '单个求解阶段的安全上限（默认 120000 ms）', 1000, 600000, 1000, 112, undefined]
                  ] as const
                ).map(([id, key, label, description, min, max, step, width, rowId]) => (
                  <SettingsRow
                    key={id}
                    rowId={rowId}
                    highlighted={rowId ? highlightedRowId === rowId : undefined}
                    htmlFor={id}
                    label={label}
                    description={description}
                  >
                    <NumberInput
                      id={id}
                      min={min}
                      max={max}
                      step={step}
                      integer
                      className="field num"
                      style={{ width }}
                      value={draft[key]}
                      onValueChange={(v) => patchDraft({ [key]: v })}
                    />
                  </SettingsRow>
                ))}
                <SettingsRow
                  label="启用最优换刀分配"
                  description="优先压减换刀次数（默认开启）"
                >
                  <BinarySegmented
                    id="cfg-slit-opt-assign"
                    ariaLabel="启用最优换刀分配"
                    checked={draft.slitUseOptimizedAssignment}
                    onChange={(checked) =>
                      patchDraft({ slitUseOptimizedAssignment: checked })
                    }
                  />
                </SettingsRow>
                <details className="mp-cfg-fold">
                  <summary>高级目标权重系数（欠产惩罚 / 顺序组权重）</summary>
                  <div className="mp-cfg-fold-body">
                    <div className="sc-slit-grid">
                      <div className="sc-slit-field">
                        <label htmlFor="cfg-slit-under-pen">欠产惩罚系数</label>
                        <NumberInput
                          id="cfg-slit-under-pen"
                          min={0}
                          step={10000}
                          className="field num"
                          value={draft.slitUnderPenalty}
                          onValueChange={(v) => patchDraft({ slitUnderPenalty: v })}
                        />
                      </div>
                      <div className="sc-slit-field">
                        <label htmlFor="cfg-slit-alpha">顺序组权重 α / β</label>
                        <div style={{ display: 'flex', gap: 6 }}>
                          <NumberInput
                            id="cfg-slit-alpha"
                            min={0}
                            step={0.1}
                            className="field num"
                            aria-label="顺序组权重 alpha"
                            value={draft.slitSeqGroupAlpha}
                            onValueChange={(v) => patchDraft({ slitSeqGroupAlpha: v })}
                          />
                          <NumberInput
                            id="cfg-slit-beta"
                            min={0}
                            step={0.1}
                            className="field num"
                            aria-label="顺序组权重 beta"
                            value={draft.slitSeqGroupBeta}
                            onValueChange={(v) => patchDraft({ slitSeqGroupBeta: v })}
                          />
                        </div>
                      </div>
                    </div>
                  </div>
                </details>
              </>
            )}
          </SettingsGroupCard>

          {draft.developerMode ? (
            <SettingsGroupCard
              id="cfg-row-engine-table"
              title="求解内核能力与引擎状态"
              titleId="cfg-group-engines-status"
              badge={
                cap ? (
                  <code className="mp-cfg-sub-pill num">
                    并发 {cap?.limits?.workers ?? '—'} · 队列 {cap?.limits?.queueCapacity ?? '—'} ·
                    异形上限 {fmtN(cap?.limits?.maxContourPieces ?? 0)}
                  </code>
                ) : null
              }
              action={
                <button
                  type="button"
                  className="btn sm"
                  disabled={capLoading}
                  onClick={onRefreshStatus}
                >
                  {capLoading ? '检测中…' : '↻ 刷新能力'}
                </button>
              }
            >
              {capError && (
                <div id="capabilities-error" className="sc-alert-row" style={{ margin: 12 }}>
                  <span>读取失败：{capError}</span>
                  <button type="button" className="btn sm" onClick={onRefreshStatus}>
                    重试
                  </button>
                </div>
              )}
              {cap ? (
                <div className="sc-table-scroll">
                  <table className="sc-engine-table">
                    <thead>
                      <tr>
                        <th>求解引擎</th>
                        <th>运行状态</th>
                        <th>支持工艺</th>
                        <th className="r">坐标精度</th>
                      </tr>
                    </thead>
                    <tbody id="engine-rows">
                      {allEngines.map((e: any) => (
                        <tr key={e.id}>
                          <td className="sc-eng-id">{formatEngineDisplayName(e.id)}</td>
                          <td>
                            <span className={`sc-status-pill ${e.available ? 'ok' : 'err'}`}>
                              <i aria-hidden="true" />
                              {e.available ? '就绪' : '未就绪'}
                            </span>
                          </td>
                          <td>
                            <div className="sc-mode-tags">
                              {[...(e.modes || []), ...(e.shapes || [])].map((m: string) => (
                                <span key={m}>{formatEngineModeLabel(m)}</span>
                              ))}
                            </div>
                          </td>
                          <td className="r num">{e.coordinateResolutionMm} mm</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : !capError ? (
                <div className="loading" style={{ padding: 18 }}>
                  正在检测求解引擎…
                </div>
              ) : null}
            </SettingsGroupCard>
          ) : (
            <SettingsGroupCard>
              <SettingsRow
                label="底层算法超参、并发配额与求解引擎明细已隐藏"
                description="日常生产无需调整上述高级参数；如需联调算法或核查引擎状态，可开启开发者模式"
              >
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => patchDraft({ developerMode: true })}
                >
                  开启开发者模式
                </button>
              </SettingsRow>
            </SettingsGroupCard>
          )}
        </div>
      </div>
    </div>
  );
};
