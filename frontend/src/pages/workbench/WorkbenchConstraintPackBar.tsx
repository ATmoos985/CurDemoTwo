import React, { useEffect, useState } from 'react';
import {
  getConstraintPackCatalogVersion,
  getConstraintPackDescriptors,
  subscribeConstraintPackCatalog,
  summarizeConstraintPackPrimitives
} from '../../lib/domain/industry-profiles.js';
import {
  ConstraintPackId,
  buildResetPackOverridesPatch,
  hasPackOverrides,
  resolveEffectiveConstraintPack
} from '../../store/constraintPackSettings';
import type { StudioSettings } from '../../store/studioSettings';
import { openCraftSettings } from './workbenchUtils';

export interface WorkbenchConstraintPackBarProps {
  settings: StudioSettings;
  updateStudioSettings: (next: StudioSettings) => void;
  topMargin?: number;
}

export const WorkbenchConstraintPackBar: React.FC<WorkbenchConstraintPackBarProps> = ({
  settings,
  updateStudioSettings,
  topMargin = 10
}) => {
  const [, setCatalogVersion] = useState<number>(() => getConstraintPackCatalogVersion());
  useEffect(() => subscribeConstraintPackCatalog(setCatalogVersion), []);

  const descriptors = getConstraintPackDescriptors() as ReadonlyArray<{
    packId: string;
    name: string;
    builtIn?: boolean;
    pack: { stagnationMs: number };
  }>;
  const effectivePack = resolveEffectiveConstraintPack(settings);
  const customized = hasPackOverrides(settings);
  const pills = summarizeConstraintPackPrimitives(effectivePack);
  const activeStagMs = Number(effectivePack?.stagnationMs ?? settings.stagnationMs) || 0;

  return (
    <div style={{ marginTop: topMargin }}>
      <div className="wb-param-head">
        <span>行业契约 &amp; 早停</span>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
          {customized && <span className="wb-param-badge">已自定义</span>}
          <span className="wb-param-badge num">
            {activeStagMs > 0 ? `早停 ${activeStagMs}ms` : '常规预算'}
          </span>
        </span>
      </div>

      <div
        style={{ display: 'flex', gap: 6, alignItems: 'center' }}
        role="group"
        aria-label="二维行业契约包与极速早停"
      >
        <select
          aria-label="二维行业契约包"
          className="field"
          style={{ flex: 1, minWidth: 0, height: 28, fontSize: 12 }}
          value={settings.constraintPackId}
          onChange={(e) => {
            const nextPackId = e.target.value as ConstraintPackId;
            updateStudioSettings({
              ...settings,
              ...buildResetPackOverridesPatch(nextPackId)
            });
          }}
        >
          <option value="none">默认标准（无契约包）</option>
          {descriptors.map((pk) => (
            <option key={pk.packId} value={pk.packId}>
              {pk.builtIn === false ? `${pk.name}（自定义）` : pk.name}
            </option>
          ))}
        </select>

        <button
          type="button"
          className={`wb-goal-pill ${settings.stagnationMs > 0 ? 'on' : ''}`}
          style={{ flexShrink: 0, padding: '4px 8px', fontSize: 11.5 }}
          title={
            settings.stagnationMs > 0
              ? `已开启极速早停 (${settings.stagnationMs}ms)，点击关闭`
              : '开启极速早停：连续停滞无提升自动收工'
          }
          onClick={() => {
            const packDef = descriptors.find((p) => p.packId === settings.constraintPackId);
            const nextStag = settings.stagnationMs > 0 ? 0 : packDef?.pack?.stagnationMs || 2000;
            const nextOverrides = { ...(settings.constraintPackOverrides || {}) };
            delete nextOverrides.stagnationMs;
            updateStudioSettings({
              ...settings,
              stagnationMs: nextStag,
              constraintPackOverrides: nextOverrides
            });
          }}
        >
          {settings.stagnationMs > 0 ? '早停 ✓' : '早停'}
        </button>
      </div>

      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 6,
          marginTop: 5,
          flexWrap: 'wrap'
        }}
      >
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, flex: 1, minWidth: 0 }}>
          {pills.length > 0 ? (
            pills.slice(0, 4).map((p) => (
              <span key={p} className="wb-param-badge num" style={{ fontSize: 10.5 }}>
                {p}
              </span>
            ))
          ) : (
            <span className="muted" style={{ fontSize: 11 }}>
              纯几何求解
            </span>
          )}
          {pills.length > 4 && (
            <span className="wb-param-badge num" style={{ fontSize: 10.5 }}>
              +{pills.length - 4}
            </span>
          )}
        </div>
        <button
          type="button"
          className="wb-algo-config-link"
          style={{ fontSize: 11, flexShrink: 0 }}
          title="前往设置调整 12 项契约包原语、窗帘对花与疵点分级"
          onClick={openCraftSettings}
        >
          精调原语 ↗
        </button>
      </div>
    </div>
  );
};
