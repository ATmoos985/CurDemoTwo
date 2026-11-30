import React from 'react';
import {
  DefaultDirectionMode,
  FirstStageOrientation,
  StudioSettings
} from '../../store/studioSettings';
import {
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from '../ui/SettingsPrimitives';
import { StepperNumberInput } from './settingsMeta';

export interface SettingsCraftTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  industryPresets: any[];
  matchedPresetId: string | null | undefined;
  onApplyIndustryPreset: (preset: any) => void;
  highlightedRowId?: string | null;
}

export const SettingsCraftTab: React.FC<SettingsCraftTabProps> = ({
  panelRef,
  draft,
  patchDraft,
  industryPresets,
  matchedPresetId,
  onApplyIndustryPreset,
  highlightedRowId
}) => {
  const trimVis = Math.min(28, Math.max(0, Math.round(draft.trimStartMm / 8)));
  const marginVis = Math.min(18, Math.max(2, Math.round(draft.defectMarginMm / 4)));
  const gapVis = Math.min(16, Math.max(2, Math.round(2 + draft.pieceGapMm * 0.6)));

  const matchedPresetName = matchedPresetId
    ? industryPresets.find((p) => p.id === matchedPresetId)?.name
    : null;

  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-craft"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          <SettingsGroupCard
            title="行业工艺预设"
            titleId="cfg-group-presets"
            badge={
              <span className={`sc-state-chip ${matchedPresetId ? 'ok' : ''}`}>
                {matchedPresetName ? `已匹配：${matchedPresetName}` : '自定义工艺组合'}
              </span>
            }
          >
            <SettingsRow
              rowId="cfg-row-presets"
              highlighted={highlightedRowId === 'cfg-row-presets'}
              stacked
              label="一键套用行业模板"
              description="自动填充常用避疵外扩、卷头切头、默认旋转与余料回收门槛"
            >
              <div className="width-quick-pills" role="group" aria-label="行业工艺预设">
                {industryPresets.map((preset: any) => {
                  const active = matchedPresetId === preset.id;
                  const v = preset.values || {};
                  return (
                    <button
                      key={preset.id}
                      type="button"
                      className={active ? 'on' : ''}
                      aria-pressed={active}
                      title={`避疵 ${v.defectMargin}mm · 切头 ${v.trimStart}mm · ${
                        Number(v.allowRotation) === 1 ? '允许90°旋转' : '0°保经向'
                      }`}
                      onClick={() => onApplyIndustryPreset(preset)}
                    >
                      {preset.name}
                    </button>
                  );
                })}
              </div>
            </SettingsRow>
          </SettingsGroupCard>

          <SettingsGroupCard
            title="几何安全容差"
            titleId="cfg-group-tolerance"
            badge={<span className="mp-cfg-sub-pill num">精度 0.1 mm</span>}
          >
            <SettingsRow
              rowId="cfg-row-margin"
              highlighted={highlightedRowId === 'cfg-row-margin'}
              htmlFor="cfg-studio-margin"
              label="疵点避让外扩"
              description="标注布面/板面瑕疵周围自动保留的安全缓冲区（0 – 200 mm）"
            >
              <StepperNumberInput
                id="cfg-studio-margin"
                value={draft.defectMarginMm}
                min={0}
                max={200}
                step={5}
                unit="mm"
                onChange={(v) => patchDraft({ defectMarginMm: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-trim"
              highlighted={highlightedRowId === 'cfg-row-trim'}
              htmlFor="cfg-studio-trim"
              label="卷头修边切头"
              description="母卷起始端优先切平去除毛边的长度（0 – 1000 mm）"
            >
              <StepperNumberInput
                id="cfg-studio-trim"
                value={draft.trimStartMm}
                min={0}
                max={1000}
                step={10}
                unit="mm"
                onChange={(v) => patchDraft({ trimStartMm: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-gap"
              highlighted={highlightedRowId === 'cfg-row-gap'}
              htmlFor="cfg-studio-gap"
              label="裁片安全刀缝"
              description="相邻裁片之间预留的锯缝或切割补偿间距（0 – 50 mm）"
            >
              <StepperNumberInput
                id="cfg-studio-gap"
                value={draft.pieceGapMm}
                min={0}
                max={50}
                step={0.5}
                unit="mm"
                onChange={(v) => patchDraft({ pieceGapMm: v })}
              />
            </SettingsRow>

            <details className="mp-cfg-fold">
              <summary>
                查看容差实时示意图（切头 {draft.trimStartMm} · 刀缝 {draft.pieceGapMm} · 避疵{' '}
                {draft.defectMarginMm} mm）
              </summary>
              <div className="mp-cfg-fold-body">
                <svg
                  viewBox="0 0 280 98"
                  className="sc-craft-svg"
                  style={{ maxWidth: 360 }}
                  aria-hidden="true"
                >
                  <rect
                    x="10"
                    y="10"
                    width="260"
                    height="78"
                    rx="3"
                    fill="#0f172a"
                    stroke="#334155"
                  />
                  {trimVis > 0 && (
                    <rect
                      x="10"
                      y="10"
                      width={trimVis}
                      height="78"
                      fill="rgba(245,158,11,0.28)"
                      stroke="#f59e0b"
                      strokeDasharray="3 2"
                    />
                  )}
                  <rect
                    x={18 + trimVis}
                    y="20"
                    width="68"
                    height="56"
                    rx="2"
                    fill="rgba(56,189,248,0.2)"
                    stroke="#38bdf8"
                  />
                  <rect
                    x={18 + trimVis + 68 + gapVis}
                    y="20"
                    width="62"
                    height="56"
                    rx="2"
                    fill="rgba(56,189,248,0.2)"
                    stroke="#38bdf8"
                  />
                  <rect
                    x={216 - marginVis}
                    y={46 - marginVis}
                    width={16 + marginVis * 2}
                    height={12 + marginVis * 2}
                    rx="2"
                    fill="rgba(239,68,68,0.16)"
                    stroke="#ef4444"
                    strokeDasharray="3 2"
                  />
                  <circle cx="224" cy="52" r="4" fill="#ef4444" />
                </svg>
              </div>
            </details>
          </SettingsGroupCard>

          <SettingsGroupCard title="裁切方向与旋转策略" titleId="cfg-group-cutdir">
            <SettingsRow
              rowId="cfg-row-first-stage"
              highlighted={highlightedRowId === 'cfg-row-first-stage'}
              label="首阶段直刀方向"
              description="直刀排料第一刀优先沿横幅还是纵长剖开"
            >
              <SegmentedPill<FirstStageOrientation>
                ariaLabel="第一阶段直刀方向"
                value={draft.firstStageOrientation}
                options={[
                  { value: 'horizontal', label: '横向优先' },
                  { value: 'vertical', label: '纵向优先' }
                ]}
                onChange={(v) => patchDraft({ firstStageOrientation: v })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-rotation"
              highlighted={highlightedRowId === 'cfg-row-rotation'}
              label="裁切方向规则"
              description="切换保存后立即同步当前搭切工作台裁片，并作为新建裁片默认方向：0° 单向保经向、允许 180° 对倒，或允许 90° 自由旋转"
            >
              <SegmentedPill<DefaultDirectionMode>
                ariaLabel="默认方向规则"
                value={draft.defaultDirectionMode}
                options={[
                  { value: 'FIXED', label: '0° 单向' },
                  { value: 'HALF_180', label: '允许 180°' },
                  { value: 'ROTATE_90', label: '允许 90°' }
                ]}
                onChange={(mode) =>
                  patchDraft({
                    defaultDirectionMode: mode,
                    defaultAllowRotation: mode === 'ROTATE_90'
                  })
                }
              />
            </SettingsRow>
          </SettingsGroupCard>
        </div>
      </div>
    </div>
  );
};
