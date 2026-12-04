import React, { useEffect, useState } from 'react';
import {
  getConstraintPackCatalogVersion,
  getConstraintPackDescriptors,
  subscribeConstraintPackCatalog,
  summarizeConstraintPackPrimitives
} from '../../lib/domain/industry-profiles.js';
import {
  ConstraintPackId,
  ConstraintPackOverrides,
  DefectAvoidancePolicy,
  buildRecommendedCraftPatchForPack,
  buildResetPackOverridesPatch,
  createCustomConstraintPack,
  deleteCustomConstraintPack,
  hasPackOverrides,
  resolveEffectiveConstraintPack,
  updateCustomConstraintPack
} from '../../store/constraintPackSettings';
import { toast } from '../../lib/core/util.js';
import { StudioSettings } from '../../store/studioSettings';
import { NumberInput } from '../ui/NumberInput';
import {
  BinarySegmented,
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from '../ui/SettingsPrimitives';

export interface SettingsConstraintPackSectionProps {
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  packCatalogSource?: 'server' | 'fallback' | 'loading';
  highlightedRowId?: string | null;
}

const DEFECT_POLICY_OPTIONS: Array<{ value: DefectAvoidancePolicy; label: string }> = [
  { value: 'HARD_FORBID', label: 'HARD_FORBID · 严禁全员触碰' },
  { value: 'MUST_AVOID', label: 'MUST_AVOID · 必须避让（默认）' },
  { value: 'ALLOW_AUXILIARY', label: 'ALLOW_AUXILIARY · 允许辅片覆盖' },
  { value: 'ALLOW_REMNANT', label: 'ALLOW_REMNANT · 仅允许入余料' },
  { value: 'PENETRABLE', label: 'PENETRABLE · 轻度可穿透' }
];

export const SettingsConstraintPackSection: React.FC<SettingsConstraintPackSectionProps> = ({
  draft,
  patchDraft,
  packCatalogSource = 'fallback',
  highlightedRowId
}) => {
  const [, setCatalogVersion] = useState<number>(() => getConstraintPackCatalogVersion());
  useEffect(() => subscribeConstraintPackCatalog(setCatalogVersion), []);

  const [saveAsOpen, setSaveAsOpen] = useState(false);
  const [customPackId, setCustomPackId] = useState('');
  const [customName, setCustomName] = useState('');
  const [customDesc, setCustomDesc] = useState('');
  const [customModes, setCustomModes] = useState<string[]>(['GUILLOTINE', 'ORTHOGONAL', 'CONTOUR']);
  const [crudBusy, setCrudBusy] = useState(false);
  const [crudError, setCrudError] = useState<string | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);

  const descriptors = getConstraintPackDescriptors() as unknown as ReadonlyArray<{
    packId: ConstraintPackId;
    name: string;
    description: string;
    supportedModes: readonly string[];
    builtIn?: boolean;
    pack: Record<string, any>;
  }>;
  const activeDescriptor = descriptors.find((d) => d.packId === draft.constraintPackId) || null;
  const isCustomSelected = Boolean(activeDescriptor && activeDescriptor.builtIn === false);
  const effectivePack = resolveEffectiveConstraintPack(draft);
  const customized = hasPackOverrides(draft);
  const pills = summarizeConstraintPackPrimitives(effectivePack);

  const curNum = (key: keyof ConstraintPackOverrides, fallback = 0): number => {
    const ov = draft.constraintPackOverrides?.[key];
    if (typeof ov === 'number' && Number.isFinite(ov)) return ov;
    if (key === 'stagnationMs' && Number(draft.stagnationMs) > 0) {
      return Number(draft.stagnationMs);
    }
    return effectivePack ? Number(effectivePack[key] ?? fallback) : fallback;
  };

  const curBool = (key: 'kitBindingEnabled' | 'enforceWoodGrain'): boolean => {
    const ov = draft.constraintPackOverrides?.[key];
    if (typeof ov === 'boolean') return ov;
    return effectivePack ? Boolean(effectivePack[key]) : false;
  };

  const setOverride = <K extends keyof ConstraintPackOverrides>(
    key: K,
    val: ConstraintPackOverrides[K]
  ) => {
    patchDraft({
      ...(key === 'stagnationMs' ? { stagnationMs: Number(val) || 0 } : {}),
      constraintPackOverrides: {
        ...(draft.constraintPackOverrides || {}),
        [key]: val
      }
    });
  };

  const setFabric = (patch: Partial<StudioSettings['fabricCraftRule']>) => {
    patchDraft({
      fabricCraftRule: {
        ...draft.fabricCraftRule,
        ...patch
      }
    });
  };

  const setDefect = (patch: Partial<StudioSettings['defectGrading']>) => {
    patchDraft({
      defectGrading: {
        ...draft.defectGrading,
        ...patch
      }
    });
  };

  const isBoardWoodGrain = curBool('enforceWoodGrain') && !draft.defaultAllowRotation;
  const foldFabricDefaultOpen =
    draft.constraintPackId === 'curtain' ||
    draft.fabricCraftRule.enabled ||
    draft.defectGrading.enabled;

  const buildCurrentPackRecord = (packId: string, name: string) => ({
    packId,
    name,
    trimLeftMm: curNum('trimLeftMm'),
    trimRightMm: curNum('trimRightMm'),
    trimTopMm: curNum('trimTopMm'),
    trimBottomMm: curNum('trimBottomMm'),
    commonEdgeBonus: curNum('commonEdgeBonus'),
    stagnationMs: curNum('stagnationMs'),
    kitBindingEnabled: curBool('kitBindingEnabled'),
    leadInMm: curNum('leadInMm'),
    thermalSpreadRadiusMm: curNum('thermalSpreadRadiusMm'),
    enforceWoodGrain: curBool('enforceWoodGrain'),
    edgeBandingAllowanceMm: curNum('edgeBandingAllowanceMm'),
    microJointMinEdgeMm: curNum('microJointMinEdgeMm')
  });

  const handleCreateCustomPack = async () => {
    const cleanId = customPackId.trim().toLowerCase();
    const cleanName = customName.trim();
    if (!/^[a-z0-9][a-z0-9_-]{1,63}$/.test(cleanId)) {
      setCrudError('标识须为 2–64 位小写字母、数字、连字符或下划线，且以字母或数字开头');
      return;
    }
    if (!cleanName) {
      setCrudError('请输入自定义契约包名称');
      return;
    }
    setCrudBusy(true);
    setCrudError(null);
    try {
      await createCustomConstraintPack({
        packId: cleanId,
        name: cleanName,
        description: customDesc.trim() || `企业自定义契约包：${cleanName}`,
        supportedModes: customModes.length > 0 ? customModes : ['GUILLOTINE', 'ORTHOGONAL', 'CONTOUR'],
        pack: buildCurrentPackRecord(cleanId, cleanName)
      });
      patchDraft(buildResetPackOverridesPatch(cleanId));
      setSaveAsOpen(false);
      setCustomPackId('');
      setCustomName('');
      setCustomDesc('');
      toast(`已保存企业自定义契约包「${cleanName}」`);
    } catch (err: any) {
      setCrudError(err?.message || '保存自定义契约包失败');
    } finally {
      setCrudBusy(false);
    }
  };

  const handleUpdateCurrentCustomPack = async () => {
    if (!isCustomSelected || !activeDescriptor) return;
    setCrudBusy(true);
    setCrudError(null);
    try {
      await updateCustomConstraintPack(activeDescriptor.packId, {
        packId: activeDescriptor.packId,
        name: activeDescriptor.name,
        description: activeDescriptor.description,
        supportedModes: [...activeDescriptor.supportedModes],
        pack: buildCurrentPackRecord(activeDescriptor.packId, activeDescriptor.name)
      });
      patchDraft(buildResetPackOverridesPatch(activeDescriptor.packId));
      toast(`已更新自定义契约包「${activeDescriptor.name}」`);
    } catch (err: any) {
      setCrudError(err?.message || '更新自定义契约包失败');
    } finally {
      setCrudBusy(false);
    }
  };

  const handleDeleteCurrentCustomPack = async () => {
    if (!isCustomSelected || !activeDescriptor) return;
    if (confirmDeleteId !== activeDescriptor.packId) {
      setConfirmDeleteId(activeDescriptor.packId);
      return;
    }
    setCrudBusy(true);
    setCrudError(null);
    try {
      await deleteCustomConstraintPack(activeDescriptor.packId);
      setConfirmDeleteId(null);
      patchDraft(buildResetPackOverridesPatch('none'));
      toast(`已删除自定义契约包「${activeDescriptor.name}」`);
    } catch (err: any) {
      setCrudError(err?.message || '删除自定义契约包失败');
    } finally {
      setCrudBusy(false);
    }
  };

  const numSpecs: Array<{
    id: string;
    key: keyof ConstraintPackOverrides;
    label: string;
    unit: string;
    min: number;
    max: number;
    step: number;
    integer?: boolean;
  }> = [
    { id: 'cfg-pk-trim-l', key: 'trimLeftMm', label: '左修边 / 左布边', unit: 'mm', min: 0, max: 500, step: 0.5 },
    { id: 'cfg-pk-trim-r', key: 'trimRightMm', label: '右修边 / 右布边', unit: 'mm', min: 0, max: 500, step: 0.5 },
    { id: 'cfg-pk-trim-t', key: 'trimTopMm', label: '上修边 / 首端留边', unit: 'mm', min: 0, max: 500, step: 0.5 },
    { id: 'cfg-pk-trim-b', key: 'trimBottomMm', label: '下修边 / 尾端留边', unit: 'mm', min: 0, max: 500, step: 0.5 },
    { id: 'cfg-pk-coedge', key: 'commonEdgeBonus', label: '共边激励权重', unit: '权重', min: 0, max: 100, step: 0.1 },
    { id: 'cfg-pk-stag', key: 'stagnationMs', label: '极速早停阈值', unit: 'ms', min: 0, max: 60000, step: 100, integer: true },
    { id: 'cfg-pk-edgeband', key: 'edgeBandingAllowanceMm', label: '封边留量', unit: 'mm', min: 0, max: 50, step: 0.5 },
    { id: 'cfg-pk-leadin', key: 'leadInMm', label: '激光引入线', unit: 'mm', min: 0, max: 100, step: 0.5 },
    { id: 'cfg-pk-thermal', key: 'thermalSpreadRadiusMm', label: '热影响分散半径', unit: 'mm', min: 0, max: 500, step: 1 },
    { id: 'cfg-pk-microjoint', key: 'microJointMinEdgeMm', label: '微连接最小边长', unit: 'mm', min: 0, max: 500, step: 0.5 }
  ];

  return (
    <SettingsGroupCard
      title="行业场景契约包"
      titleId="cfg-group-presets"
      badge={
        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
          <span className={`sc-state-chip ${effectivePack ? 'ok' : ''}`}>
            {effectivePack ? effectivePack.name : '未启用（纯几何求解）'}
          </span>
          {customized && <span className="sc-state-chip">已自定义原语</span>}
          <span className="mp-cfg-sub-pill">
            {packCatalogSource === 'server'
              ? '服务端标准目录'
              : packCatalogSource === 'loading'
              ? '同步目录中…'
              : '本地同构目录'}
          </span>
        </div>
      }
      action={
        <button
          type="button"
          className="btn sm"
          disabled={!customized && draft.constraintPackId === 'none'}
          onClick={() => patchDraft(buildResetPackOverridesPatch(draft.constraintPackId))}
        >
          恢复当前行业默认
        </button>
      }
    >
      <SettingsRow
        rowId="cfg-row-presets"
        highlighted={highlightedRowId === 'cfg-row-presets'}
        stacked
        label="选择行业场景契约包"
        description="统一切换四边修边、旋转/顺纹、封边、激光引入线/热分散/微连接与齐套规则，并联动推荐通用容差"
      >
        <div className="width-quick-pills" role="group" aria-label="行业场景契约包">
          <button
            type="button"
            className={draft.constraintPackId === 'none' ? 'on' : ''}
            aria-pressed={draft.constraintPackId === 'none'}
            onClick={() => patchDraft(buildRecommendedCraftPatchForPack('none') as Partial<StudioSettings>)}
          >
            不启用（纯几何）
          </button>
          {descriptors.map((desc) => {
            const active = draft.constraintPackId === desc.packId;
            return (
              <button
                key={desc.packId}
                type="button"
                className={active ? 'on' : ''}
                aria-pressed={active}
                title={desc.description}
                onClick={() => {
                  setConfirmDeleteId(null);
                  setCrudError(null);
                  patchDraft(buildRecommendedCraftPatchForPack(desc.packId) as Partial<StudioSettings>);
                }}
              >
                {desc.builtIn === false ? `${desc.name} · 自定义` : desc.name}
              </button>
            );
          })}
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginTop: 8, flexWrap: 'wrap' }}>
          <button
            type="button"
            className="btn sm"
            data-testid="cfg-custom-pack-save-as-btn"
            disabled={crudBusy}
            onClick={() => {
              setCrudError(null);
              setConfirmDeleteId(null);
              setSaveAsOpen((v) => !v);
            }}
          >
            {saveAsOpen ? '收起新建表单' : '另存为企业自定义包'}
          </button>
          {isCustomSelected && customized && (
            <button
              type="button"
              className="btn sm pri"
              data-testid="cfg-custom-pack-update-btn"
              disabled={crudBusy}
              onClick={handleUpdateCurrentCustomPack}
            >
              保存到当前自定义包
            </button>
          )}
          {isCustomSelected && (
            <button
              type="button"
              className="btn sm"
              data-testid="cfg-custom-pack-delete-btn"
              disabled={crudBusy}
              onClick={handleDeleteCurrentCustomPack}
            >
              {confirmDeleteId === activeDescriptor?.packId ? '确认删除该自定义包？' : '删除自定义包'}
            </button>
          )}
        </div>

        {crudError && (
          <div className="note err" role="alert" style={{ marginTop: 6, padding: '6px 10px', fontSize: 12 }}>
            {crudError}
          </div>
        )}

        {saveAsOpen && (
          <div
            data-testid="cfg-custom-pack-form"
            style={{
              marginTop: 8,
              padding: 10,
              borderRadius: 6,
              border: '1px solid var(--cp-border, rgba(148,163,184,0.28))',
              display: 'grid',
              gap: 8
            }}
          >
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
              <input
                type="text"
                className="field num"
                placeholder="英文标识，如 laser-stainless-3mm"
                aria-label="自定义契约包标识"
                value={customPackId}
                onChange={(e) => setCustomPackId(e.target.value)}
              />
              <input
                type="text"
                className="field"
                placeholder="中文名称，如 3mm不锈钢激光专版"
                aria-label="自定义契约包名称"
                value={customName}
                onChange={(e) => setCustomName(e.target.value)}
              />
            </div>
            <input
              type="text"
              className="field"
              placeholder="工艺说明（可选）"
              aria-label="自定义契约包说明"
              value={customDesc}
              onChange={(e) => setCustomDesc(e.target.value)}
            />
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12, flexWrap: 'wrap' }}>
                <span className="muted">适用工艺：</span>
                {(['GUILLOTINE', 'ORTHOGONAL', 'CONTOUR', 'CROSSCUT'] as const).map((m) => (
                  <label key={m} style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                    <input
                      type="checkbox"
                      checked={customModes.includes(m)}
                      onChange={(e) =>
                        setCustomModes((prev) =>
                          e.target.checked ? [...new Set([...prev, m])] : prev.filter((x) => x !== m)
                        )
                      }
                    />
                    <span>{m}</span>
                  </label>
                ))}
              </div>
              <button
                type="button"
                className="btn sm pri"
                data-testid="cfg-custom-pack-submit-btn"
                disabled={crudBusy}
                onClick={handleCreateCustomPack}
              >
                {crudBusy ? '保存中…' : '保存自定义契约包'}
              </button>
            </div>
          </div>
        )}

        {draft.constraintPackId === 'board' && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginTop: 8, flexWrap: 'wrap' }}>
            <span className="mp-cfg-row-desc">板材纹理快捷切换：</span>
            <SegmentedPill<'wood' | 'plain'>
              ariaLabel="板材木纹或素色模式"
              size="sm"
              value={isBoardWoodGrain ? 'wood' : 'plain'}
              options={[
                { value: 'wood', label: '木纹板（0° 顺纹锁角）' },
                { value: 'plain', label: '素色板（允许 90° 旋转）' }
              ]}
              onChange={(mode) => {
                const wood = mode === 'wood';
                patchDraft({
                  defaultAllowRotation: !wood,
                  defaultDirectionMode: wood ? 'FIXED' : 'ROTATE_90',
                  constraintPackOverrides: {
                    ...(draft.constraintPackOverrides || {}),
                    enforceWoodGrain: wood
                  }
                });
              }}
            />
          </div>
        )}

        <div
          className="mp-cfg-pack-pills"
          data-testid="craft-constraint-pack-primitives"
          style={{ display: 'flex', flexWrap: 'wrap', gap: 6, marginTop: 8 }}
        >
          {pills.length > 0 ? (
            pills.map((text) => (
              <span key={text} className="mp-cfg-sub-pill num">
                {text}
              </span>
            ))
          ) : (
            <span className="mp-cfg-sub-pill">当前未配置非零契约原语（纯几何求解）</span>
          )}
        </div>
      </SettingsRow>

      <SettingsRow stacked label="12 项契约包原语精调" description="精确到 0.1 mm / 1 ms，修改任意原语将自动标记为已自定义">
        <div
          style={{
            display: 'grid',
            gridTemplateColumns: 'repeat(auto-fill, minmax(220px, 1fr))',
            gap: 10,
            width: '100%'
          }}
        >
          {numSpecs.map((spec) => (
            <div key={spec.key} className="sc-slit-field" style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
              <label htmlFor={spec.id} style={{ fontSize: 12, fontWeight: 500 }}>
                {spec.label} <span className="muted num">({spec.unit})</span>
              </label>
              <div className="settings-unit-input">
                <NumberInput
                  id={spec.id}
                  min={spec.min}
                  max={spec.max}
                  step={spec.step}
                  integer={spec.integer}
                  className="field num"
                  style={{ width: '100%' }}
                  value={curNum(spec.key)}
                  onValueChange={(v) => setOverride(spec.key, v)}
                />
                <span className="num">{spec.unit}</span>
              </div>
            </div>
          ))}

          <div className="sc-slit-field" style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span style={{ fontSize: 12, fontWeight: 500 }}>成套齐套绑定 (kitBinding)</span>
            <BinarySegmented
              ariaLabel="成套齐套绑定"
              checked={curBool('kitBindingEnabled')}
              onChange={(checked) => setOverride('kitBindingEnabled', checked)}
            />
          </div>

          <div className="sc-slit-field" style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span style={{ fontSize: 12, fontWeight: 500 }}>强制顺纹锁角 0° (woodGrain)</span>
            <BinarySegmented
              ariaLabel="强制顺纹锁角"
              checked={curBool('enforceWoodGrain')}
              onChange={(checked) => setOverride('enforceWoodGrain', checked)}
            />
          </div>
        </div>
      </SettingsRow>

      <div style={{ padding: '4px 16px 14px' }}>
        <details
          id="cfg-row-fabric-defect"
          className={`mp-cfg-fold ${highlightedRowId === 'cfg-row-fabric-defect' ? 'is-highlighted' : ''}`}
          open={foldFabricDefaultOpen}
        >
          <summary>
            窗帘对花、布边与疵点分级策略
            {(draft.fabricCraftRule.enabled || draft.defectGrading.enabled) && (
              <span className="mp-cfg-sub-pill" style={{ marginLeft: 8 }}>
                {draft.fabricCraftRule.enabled ? '对花/布边已启' : ''}
                {draft.fabricCraftRule.enabled && draft.defectGrading.enabled ? ' · ' : ''}
                {draft.defectGrading.enabled ? `疵点 L${draft.defectGrading.defaultSeverity}` : ''}
              </span>
            )}
          </summary>
          <div className="mp-cfg-fold-body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <div>
                <div style={{ fontSize: 12.5, fontWeight: 600 }}>经纬双轴对花与布边禁区 (FabricRule)</div>
                <div className="mp-cfg-row-desc">启用后随二维请求透传 repeatY/X、phaseY/X 及左右布边辅片放行策略</div>
              </div>
              <BinarySegmented
                ariaLabel="启用经纬对花与布边策略"
                checked={draft.fabricCraftRule.enabled}
                onChange={(checked) => setFabric({ enabled: checked })}
              />
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(180px, 1fr))', gap: 8 }}>
              {[
                { id: 'cfg-fr-left-sel', label: '左布边禁区 (mm)', val: draft.fabricCraftRule.leftSelvedgeMm, max: 500, key: 'leftSelvedgeMm' as const },
                { id: 'cfg-fr-right-sel', label: '右布边禁区 (mm)', val: draft.fabricCraftRule.rightSelvedgeMm, max: 500, key: 'rightSelvedgeMm' as const },
                { id: 'cfg-fr-rep-y', label: '经向花距 repeatY (mm)', val: draft.fabricCraftRule.repeatYMm, max: 10000, key: 'repeatYMm' as const },
                { id: 'cfg-fr-pha-y', label: '经向相位 phaseY (mm)', val: draft.fabricCraftRule.phaseYMm, max: 10000, key: 'phaseYMm' as const },
                { id: 'cfg-fr-rep-x', label: '纬向花距 repeatX (mm)', val: draft.fabricCraftRule.repeatXMm, max: 10000, key: 'repeatXMm' as const },
                { id: 'cfg-fr-pha-x', label: '纬向相位 phaseX (mm)', val: draft.fabricCraftRule.phaseXMm, max: 10000, key: 'phaseXMm' as const }
              ].map((item) => (
                <div key={item.key} style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
                  <label htmlFor={item.id} style={{ fontSize: 11.5 }}>{item.label}</label>
                  <div className="settings-unit-input">
                    <NumberInput
                      id={item.id}
                      min={0}
                      max={item.max}
                      step={0.5}
                      className="field num"
                      style={{ width: '100%' }}
                      value={item.val}
                      onValueChange={(v) => setFabric({ [item.key]: v })}
                    />
                    <span className="num">mm</span>
                  </div>
                </div>
              ))}
            </div>

            <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12 }}>
              <input
                type="checkbox"
                checked={draft.fabricCraftRule.allowAuxiliaryInSelvedge}
                onChange={(e) => setFabric({ allowAuxiliaryInSelvedge: e.target.checked })}
              />
              <span>允许辅片（AUXILIARY）落入左右布边安全区</span>
            </label>

            <hr style={{ border: 0, borderTop: '1px solid var(--cp-border, rgba(148,163,184,0.22))', margin: '2px 0' }} />

            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <div>
                <div style={{ fontSize: 12.5, fontWeight: 600 }}>默认疵点分级与避让策略 (DefectGrading)</div>
                <div className="mp-cfg-row-desc">为未单独指定分级/策略的疵点补充默认 severity (1–4) 与 avoidancePolicy</div>
              </div>
              <BinarySegmented
                ariaLabel="启用默认疵点分级策略"
                checked={draft.defectGrading.enabled}
                onChange={(checked) => setDefect({ enabled: checked })}
              />
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 10, alignItems: 'end' }}>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                <span style={{ fontSize: 11.5 }}>默认疵点严重等级 (severity)</span>
                <SegmentedPill<'1' | '2' | '3' | '4'>
                  ariaLabel="默认疵点严重等级"
                  size="sm"
                  value={String(draft.defectGrading.defaultSeverity) as '1' | '2' | '3' | '4'}
                  options={[
                    { value: '1', label: '1 轻微' },
                    { value: '2', label: '2 一般' },
                    { value: '3', label: '3 严重' },
                    { value: '4', label: '4 致命' }
                  ]}
                  onChange={(v) => setDefect({ defaultSeverity: Number(v) as 1 | 2 | 3 | 4 })}
                />
              </div>

              <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                <label htmlFor="cfg-dg-policy" style={{ fontSize: 11.5 }}>默认避让策略 (avoidancePolicy)</label>
                <select
                  id="cfg-dg-policy"
                  className="field"
                  value={draft.defectGrading.defaultAvoidancePolicy}
                  onChange={(e) => setDefect({ defaultAvoidancePolicy: e.target.value as DefectAvoidancePolicy })}
                >
                  {DEFECT_POLICY_OPTIONS.map((opt) => (
                    <option key={opt.value} value={opt.value}>{opt.label}</option>
                  ))}
                </select>
              </div>
            </div>
          </div>
        </details>
      </div>
    </SettingsGroupCard>
  );
};
