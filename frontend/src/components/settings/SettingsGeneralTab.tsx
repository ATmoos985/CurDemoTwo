import React from 'react';
import {
  OVERVIEW_SCENE_OPTIONS,
  OverviewSceneId,
  StartCornerType,
  StudioSettings
} from '../../store/studioSettings';
import {
  BinarySegmented,
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from '../ui/SettingsPrimitives';
import { CORNERS } from './settingsMeta';
import { SettingsThemeStudioSection } from './SettingsThemeStudioSection';

export interface SettingsGeneralTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  onToggleOverviewScene: (sceneId: OverviewSceneId, nextChecked: boolean) => void;
  highlightedRowId?: string | null;
}

export const SettingsGeneralTab: React.FC<SettingsGeneralTabProps> = ({
  panelRef,
  draft,
  patchDraft,
  onToggleOverviewScene,
  highlightedRowId
}) => {
  const activeCornerMeta = CORNERS.find((c) => c.id === draft.startCorner) || CORNERS[0];

  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-general"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          <SettingsGroupCard title="外观与界面" titleId="cfg-group-appearance">
            <SettingsThemeStudioSection
              draft={draft}
              patchDraft={patchDraft}
              highlightedRowId={highlightedRowId}
            />

            <SettingsRow
              rowId="cfg-row-orient"
              highlighted={highlightedRowId === 'cfg-row-orient'}
              label="画布铺布视角"
              description="设置工作台默认的母卷纵向进给或裁床横向台板视角"
            >
              <SegmentedPill<'vertical' | 'horizontal'>
                ariaLabel="画布默认排布朝向"
                value={draft.vertical ? 'vertical' : 'horizontal'}
                options={[
                  { value: 'vertical', label: '纵向卷布' },
                  { value: 'horizontal', label: '横向台板' }
                ]}
                onChange={(v) => patchDraft({ vertical: v === 'vertical' })}
              />
            </SettingsRow>
          </SettingsGroupCard>

          <SettingsGroupCard
            id="cfg-row-overview-scenes"
            title="产品介绍页展示场景"
            titleId="cfg-group-overview-scenes"
            badge={
              <code className="mp-cfg-sub-pill num">
                已显示 {draft.overviewVisibleScenes.length} / {OVERVIEW_SCENE_OPTIONS.length} 屏
              </code>
            }
          >
            {OVERVIEW_SCENE_OPTIONS.map((sceneOpt) => {
              const enabled = draft.overviewVisibleScenes.includes(sceneOpt.id);
              return (
                <SettingsRow
                  key={sceneOpt.id}
                  highlighted={highlightedRowId === 'cfg-row-overview-scenes'}
                  dataAttributes={{ 'data-overview-scene-id': sceneOpt.id }}
                  label={
                    <>
                      <span>{sceneOpt.name}</span>
                      <span className="mp-cfg-sub-pill num">{sceneOpt.badge}</span>
                    </>
                  }
                  description={sceneOpt.description}
                >
                  <BinarySegmented
                    id={`cfg-overview-scene-${sceneOpt.id}`}
                    ariaLabel={`显示介绍页场景 ${sceneOpt.name}`}
                    offLabel="隐藏"
                    onLabel="显示"
                    checked={enabled}
                    onChange={(nextChecked) => onToggleOverviewScene(sceneOpt.id, nextChecked)}
                  />
                </SettingsRow>
              );
            })}
            {draft.overviewVisibleScenes.length > 1 && (
              <SettingsRow
                rowId="cfg-row-overview-default"
                highlighted={highlightedRowId === 'cfg-row-overview-default'}
                label="默认首屏场景"
                description="进入产品介绍页（#/overview）时优先展示的机台场景"
              >
                <SegmentedPill<OverviewSceneId>
                  id="cfg-overview-default-scene"
                  ariaLabel="产品介绍页默认首屏场景"
                  size="sm"
                  value={draft.overviewDefaultScene}
                  options={OVERVIEW_SCENE_OPTIONS.filter((opt) =>
                    draft.overviewVisibleScenes.includes(opt.id)
                  ).map((opt) => ({
                    value: opt.id,
                    label: opt.shortLabel
                  }))}
                  onChange={(sceneId) => patchDraft({ overviewDefaultScene: sceneId })}
                />
              </SettingsRow>
            )}
          </SettingsGroupCard>

          <SettingsGroupCard title="机床起刀与默认图层" titleId="cfg-group-canvas">
            <SettingsRow
              rowId="cfg-row-corner"
              highlighted={highlightedRowId === 'cfg-row-corner'}
              label="机床起刀零点"
              description={`当前基准：${activeCornerMeta.sub}`}
            >
              <SegmentedPill<StartCornerType>
                ariaLabel="默认起刀位置"
                size="sm"
                value={draft.startCorner}
                options={CORNERS.map((c) => ({
                  value: c.id,
                  label: c.short.replace('起刀', ''),
                  title: c.sub
                }))}
                onChange={(corner) => patchDraft({ startCorner: corner })}
              />
            </SettingsRow>

            {draft.developerMode && (
              <SettingsRow
                htmlFor="cfg-studio-corner"
                label="坐标基准枚举"
                description="用于快速核对 CAM 坐标系映射名称"
              >
                <select
                  id="cfg-studio-corner"
                  className="field num"
                  value={draft.startCorner}
                  onChange={(e) =>
                    patchDraft({ startCorner: e.target.value as StartCornerType })
                  }
                >
                  {CORNERS.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.short} ({c.sub})
                    </option>
                  ))}
                </select>
              </SettingsRow>
            )}

            <SettingsRow
              rowId="cfg-row-dim"
              highlighted={highlightedRowId === 'cfg-row-dim'}
              label="尺寸与件号标注"
              description="在画布裁片上默认显示 W × L mm 与 #ID 件号"
            >
              <BinarySegmented
                ariaLabel="尺寸与件号标注"
                checked={draft.showDimensions}
                onChange={(checked) => patchDraft({ showDimensions: checked })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-path"
              highlighted={highlightedRowId === 'cfg-row-path'}
              label="CNC 刀序与走刀轨迹"
              description="叠加显示 G00 空程与 G01 切削路径预览线"
            >
              <BinarySegmented
                ariaLabel="CNC 刀序与走刀轨迹"
                checked={draft.showPath}
                onChange={(checked) => patchDraft({ showPath: checked })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-guide"
              highlighted={highlightedRowId === 'cfg-row-guide'}
              label="排程流程引导条"
              description="在工作台顶部显示分步引导指示（默认开启，可按需收起）"
            >
              <BinarySegmented
                id="cfg-show-workflow-guide"
                ariaLabel="显示排程流程引导"
                checked={draft.showWorkflowGuide}
                onChange={(checked) => patchDraft({ showWorkflowGuide: checked })}
              />
            </SettingsRow>

            <SettingsRow
              rowId="cfg-row-expand-inv"
              highlighted={highlightedRowId === 'cfg-row-expand-inv'}
              label="默认展开工厂库存模块"
              description="开启后左侧栏默认展开「库存与车间（可选）」分组，适合仓管与验布岗位"
            >
              <BinarySegmented
                id="cfg-expand-inventory-nav"
                ariaLabel="默认展开工厂库存模块"
                checked={draft.expandInventoryNav}
                onChange={(checked) => patchDraft({ expandInventoryNav: checked })}
              />
            </SettingsRow>

            <details className="mp-cfg-fold">
              <summary>查看起刀零点坐标示意与历史方案兼容规则</summary>
              <div className="mp-cfg-fold-body">
                <div className="mp-cfg-vis-grid">
                  <svg
                    viewBox="0 0 280 180"
                    className="sc-bed-svg"
                    style={{ maxHeight: 140 }}
                    aria-hidden="true"
                  >
                    <rect
                      x="38"
                      y="34"
                      width="204"
                      height="112"
                      rx="4"
                      fill="#0f172a"
                      stroke="#475569"
                      strokeWidth="1.5"
                    />
                    <text x="140" y="21" textAnchor="middle" fill="#64748b" fontSize="10">
                      母卷进给方向 ↓
                    </text>
                    <text x="140" y="168" textAnchor="middle" fill="#64748b" fontSize="10">
                      裁床前端落料口
                    </text>
                    <rect
                      x="68"
                      y="56"
                      width="68"
                      height="42"
                      rx="2"
                      fill="rgba(56,189,248,0.14)"
                      stroke="rgba(56,189,248,0.45)"
                      strokeDasharray="3 2"
                    />
                    <rect
                      x="144"
                      y="56"
                      width="66"
                      height="66"
                      rx="2"
                      fill="rgba(56,189,248,0.09)"
                      stroke="rgba(56,189,248,0.34)"
                      strokeDasharray="3 2"
                    />
                    <line
                      x1={activeCornerMeta.cx}
                      y1={activeCornerMeta.cy}
                      x2={activeCornerMeta.cx + activeCornerMeta.dx * 54}
                      y2={activeCornerMeta.cy}
                      stroke="#38bdf8"
                      strokeWidth="2.2"
                    />
                    <line
                      x1={activeCornerMeta.cx}
                      y1={activeCornerMeta.cy}
                      x2={activeCornerMeta.cx}
                      y2={activeCornerMeta.cy + activeCornerMeta.dy * 44}
                      stroke="#10b981"
                      strokeWidth="2.2"
                    />
                    <circle
                      cx={activeCornerMeta.cx}
                      cy={activeCornerMeta.cy}
                      r="4.5"
                      fill="#38bdf8"
                    />
                  </svg>
                  <p>
                    更改起刀零点仅作用于新发起的排料计算与 CAM
                    导出；已确认锁定的历史方案保留原快照坐标不变。
                  </p>
                </div>
              </div>
            </details>
          </SettingsGroupCard>

          <SettingsGroupCard title="高级" titleId="cfg-group-advanced">
            <SettingsRow
              rowId="cfg-row-dev"
              highlighted={highlightedRowId === 'cfg-row-dev'}
              label="开发者模式"
              description="展开算法超参、求解引擎状态表、CNC G-Code 后处理与开放接口契约"
            >
              <BinarySegmented
                id="cfg-developer-mode"
                ariaLabel="开发者模式"
                checked={draft.developerMode}
                onChange={(checked) => patchDraft({ developerMode: checked })}
              />
            </SettingsRow>
          </SettingsGroupCard>
        </div>
      </div>
    </div>
  );
};
