import React from 'react';
import {
  DefaultDirectionMode,
  FirstStageOrientation,
  RectProcessMode,
  StudioSettings
} from '../../store/studioSettings';
import {
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from '../ui/SettingsPrimitives';
import { StepperNumberInput } from './settingsMeta';
import { SettingsConstraintPackSection } from './SettingsConstraintPackSection';

export interface SettingsCraftTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  packCatalogSource?: 'server' | 'fallback' | 'loading';
  highlightedRowId?: string | null;
}

export const SettingsCraftTab: React.FC<SettingsCraftTabProps> = ({
  panelRef,
  draft,
  patchDraft,
  packCatalogSource = 'fallback',
  highlightedRowId
}) => {
  const trimVis = Math.min(28, Math.max(0, Math.round(draft.trimStartMm / 8)));
  const marginVis = Math.min(18, Math.max(2, Math.round(draft.defectMarginMm / 4)));
  const gapVis = Math.min(16, Math.max(2, Math.round(2 + draft.pieceGapMm * 0.6)));

  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-craft"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          <SettingsConstraintPackSection
            draft={draft}
            patchDraft={patchDraft}
            packCatalogSource={packCatalogSource}
            highlightedRowId={highlightedRowId}
          />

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
              rowId="cfg-row-rect-mode"
              highlighted={highlightedRowId === 'cfg-row-rect-mode'}
              label="矩形切割工艺"
              description="直刀通切适合板材/玻璃/裁床剪板机；非通切正交（ORTHOGONAL）适合激光/振动刀，允许风车嵌套突破通切利用率上限"
            >
              <SegmentedPill<RectProcessMode>
                ariaLabel="矩形切割工艺"
                value={draft.rectProcessMode}
                options={[
                  { value: 'GUILLOTINE', label: '直刀通切' },
                  { value: 'ORTHOGONAL', label: '非通切正交' }
                ]}
                onChange={(v) => patchDraft({ rectProcessMode: v })}
              />
            </SettingsRow>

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
