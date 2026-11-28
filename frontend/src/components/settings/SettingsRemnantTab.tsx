import React from 'react';
import { fmtN } from '../../lib/core/util.js';
import { StudioSettings } from '../../store/studioSettings';
import { SegmentedPill, SettingsGroupCard, SettingsRow } from '../ui/SettingsPrimitives';
import { StepperNumberInput } from './settingsMeta';

export interface SettingsRemnantTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  highlightedRowId?: string | null;
}

const REMNANT_QUICK_TIERS = [
  { id: '100x100', label: '100 × 100 小料', w: 100, l: 100 },
  { id: '200x300', label: '200 × 300 标准', w: 200, l: 300 },
  { id: '300x300', label: '300 × 300 整板', w: 300, l: 300 }
] as const;

export const SettingsRemnantTab: React.FC<SettingsRemnantTabProps> = ({
  panelRef,
  draft,
  patchDraft,
  highlightedRowId
}) => {
  const minRemnantAreaM2 = ((draft.minRemnantWidthMm * draft.minRemnantLengthMm) / 1_000_000).toFixed(
    3
  );
  const remVisW = Math.round(
    Math.min(132, Math.max(44, (draft.minRemnantWidthMm / 1000) * 140))
  );
  const remVisH = Math.round(
    Math.min(108, Math.max(38, (draft.minRemnantLengthMm / 1200) * 116))
  );

  const matchedTier =
    REMNANT_QUICK_TIERS.find(
      (q) => q.w === draft.minRemnantWidthMm && q.l === draft.minRemnantLengthMm
    )?.id ?? 'custom';

  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-remnant"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          <SettingsGroupCard
            title="候选余料回收门槛"
            titleId="cfg-group-remnant"
            badge={
              <code className="mp-cfg-sub-pill num">
                ≥ {fmtN(draft.minRemnantWidthMm)} × {fmtN(draft.minRemnantLengthMm)} mm
              </code>
            }
          >
            <SettingsRow
              rowId="cfg-row-remnant-quick"
              highlighted={highlightedRowId === 'cfg-row-remnant-quick'}
              label="常用回收档位"
              description="快速切换常见行业最小可回收入库尺寸门槛"
            >
              <SegmentedPill<'100x100' | '200x300' | '300x300' | 'custom'>
                ariaLabel="常用回收门槛快捷档"
                size="sm"
                value={matchedTier}
                options={[
                  ...REMNANT_QUICK_TIERS.map((q) => ({ value: q.id, label: q.label })),
                  ...(matchedTier === 'custom'
                    ? [{ value: 'custom' as const, label: '自定义' }]
                    : [])
                ]}
                onChange={(id) => {
                  const found = REMNANT_QUICK_TIERS.find((q) => q.id === id);
                  if (found) {
                    patchDraft({ minRemnantWidthMm: found.w, minRemnantLengthMm: found.l });
                  }
                }}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-remnant-w"
              highlighted={highlightedRowId === 'cfg-row-remnant-w'}
              htmlFor="s-width"
              label="最小回收宽度 W"
              description="小于此宽度的边角料直接计入废料损耗（50 – 2000 mm）"
            >
              <StepperNumberInput
                id="s-width"
                value={draft.minRemnantWidthMm}
                min={50}
                max={2000}
                step={10}
                unit="mm"
                onChange={(v) => patchDraft({ minRemnantWidthMm: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-remnant-l"
              highlighted={highlightedRowId === 'cfg-row-remnant-l'}
              htmlFor="s-length"
              label="最小回收长度 L"
              description="达到宽高双门槛的剩余区块才生成候选余料（50 – 5000 mm）"
            >
              <StepperNumberInput
                id="s-length"
                value={draft.minRemnantLengthMm}
                min={50}
                max={5000}
                step={10}
                unit="mm"
                onChange={(v) => patchDraft({ minRemnantLengthMm: v })}
              />
            </SettingsRow>

            <SettingsRow label="单块最小入库面积" description="由最小宽度与最小长度实时计算">
              <strong className="mp-cfg-readonly-val num">{minRemnantAreaM2} m²</strong>
            </SettingsRow>

            <details className="mp-cfg-fold">
              <summary>查看余料划分示意与试算 / 过账 / 复检规则</summary>
              <div className="mp-cfg-fold-body">
                <div className="mp-cfg-vis-grid">
                  <svg
                    viewBox="0 0 280 184"
                    className="sc-rem-svg"
                    style={{ maxHeight: 150 }}
                    aria-hidden="true"
                  >
                    <rect
                      x="18"
                      y="16"
                      width="244"
                      height="152"
                      rx="4"
                      fill="#0f172a"
                      stroke="#334155"
                      strokeWidth="1.5"
                    />
                    <rect
                      x="26"
                      y="24"
                      width={220 - remVisW}
                      height="84"
                      rx="2"
                      fill="rgba(16,185,129,0.16)"
                      stroke="#10b981"
                    />
                    <text
                      x={26 + (220 - remVisW) / 2}
                      y="70"
                      textAnchor="middle"
                      fill="#6ee7b7"
                      fontSize="11"
                    >
                      合格裁片区
                    </text>
                    <rect
                      x="26"
                      y="114"
                      width={220 - remVisW}
                      height="46"
                      rx="2"
                      fill="rgba(56,189,248,0.14)"
                      stroke="#38bdf8"
                    />
                    <rect
                      x={254 - remVisW}
                      y="24"
                      width={remVisW}
                      height={remVisH}
                      rx="2"
                      fill="rgba(245,158,11,0.22)"
                      stroke="#f59e0b"
                      strokeWidth="1.6"
                      strokeDasharray="4 2"
                    />
                    <text
                      x={254 - remVisW / 2}
                      y={24 + remVisH / 2 - 3}
                      textAnchor="middle"
                      fill="#fcd34d"
                      fontSize="10.5"
                      fontWeight="700"
                    >
                      可回收料头
                    </text>
                    <text
                      x={254 - remVisW / 2}
                      y={24 + remVisH / 2 + 12}
                      textAnchor="middle"
                      fill="#fde68a"
                      fontSize="10"
                      fontFamily="var(--mono)"
                    >
                      {draft.minRemnantWidthMm}×{draft.minRemnantLengthMm}
                    </text>
                    {136 - remVisH > 16 && (
                      <rect
                        x={254 - remVisW}
                        y={28 + remVisH}
                        width={remVisW}
                        height={132 - remVisH}
                        rx="2"
                        fill="rgba(100,116,139,0.16)"
                        stroke="#475569"
                      />
                    )}
                  </svg>
                  <p>
                    排料试算仅划分候选余料区、零扣库存；完工过账后生成独立条码入库；复检判废剪裁转料头须处于原裁片轮廓内且不冲抵原卷耗用。
                  </p>
                </div>
              </div>
            </details>
          </SettingsGroupCard>
        </div>
      </div>
    </div>
  );
};
