import React, { useEffect, useState } from 'react';
import { toast } from '../../lib/core/util.js';
import {
  STUDIO_ACCENT_PRESETS,
  StudioAccentColor,
  StudioSettings
} from '../../store/studioSettings';
import {
  AppearanceMode,
  DEFAULT_APPEARANCE,
  DensityPreset,
  MotionScale,
  RadiusPreset,
  StudioAppearanceConfig,
  SurfaceContrast,
  THEME_PRESETS,
  ThemePresetMeta,
  applyAppearanceToDocument,
  evaluateContrast,
  exportAppearanceJson,
  normalizeHexColor,
  parseAppearanceJson,
  resolveEffectiveAccentHex,
  resolveEffectiveSurfaceHex,
  resolveEffectiveTheme
} from '../../store/themeAppearance';
import { SegmentedPill, SettingsRow } from '../ui/SettingsPrimitives';

export interface SettingsThemeStudioSectionProps {
  draft: StudioSettings;
  patchDraft: (patch: Partial<StudioSettings>) => void;
  highlightedRowId?: string | null;
}

const MODE_OPTIONS: { value: AppearanceMode; label: string }[] = [
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '暗色' },
  { value: 'system', label: '跟随系统' }
];

const CONTRAST_OPTIONS: { value: SurfaceContrast; label: string }[] = [
  { value: 'low', label: '柔和' },
  { value: 'normal', label: '标准' },
  { value: 'high', label: '清晰' }
];

const RADIUS_OPTIONS: { value: RadiusPreset; label: string }[] = [
  { value: 'sharp', label: '硬朗' },
  { value: 'balanced', label: '平衡' },
  { value: 'soft', label: '圆润' }
];

const DENSITY_OPTIONS: { value: DensityPreset; label: string }[] = [
  { value: 'compact', label: '紧凑' },
  { value: 'standard', label: '标准' },
  { value: 'comfortable', label: '舒展' }
];

type MotionOptionValue = '0' | '0.6' | '1' | '1.4';
const MOTION_OPTIONS: { value: MotionOptionValue; label: string }[] = [
  { value: '0', label: '关闭' },
  { value: '0.6', label: '极速' },
  { value: '1', label: '标准' },
  { value: '1.4', label: '舒缓' }
];

function gradeClassName(grade: 'AAA' | 'AA' | '偏低'): string {
  if (grade === 'AAA') return 'is-aaa';
  if (grade === 'AA') return 'is-aa';
  return 'is-low';
}

export const SettingsThemeStudioSection: React.FC<SettingsThemeStudioSectionProps> = ({
  draft,
  patchDraft,
  highlightedRowId
}) => {
  const appearance = draft.appearance || DEFAULT_APPEARANCE;
  const effectiveAccentHex = resolveEffectiveAccentHex(appearance, draft.accentColor);
  const effectiveSurfaceHex = resolveEffectiveSurfaceHex(appearance);

  const [hexInput, setHexInput] = useState(effectiveAccentHex);
  const [hexInvalid, setHexInvalid] = useState(false);
  const [sandboxInput, setSandboxInput] = useState('OPT-1600 · 母卷 #R-204');
  const [importOpen, setImportOpen] = useState(false);
  const [importText, setImportText] = useState('');
  const [importError, setImportError] = useState<string | null>(null);

  useEffect(() => {
    setHexInput(effectiveAccentHex);
    setHexInvalid(false);
  }, [effectiveAccentHex]);

  const btnContrast = evaluateContrast('#ffffff', effectiveAccentHex);
  const surfaceContrastEval = evaluateContrast(effectiveAccentHex, effectiveSurfaceHex);

  const commitAppearance = (
    nextAppearance: StudioAppearanceConfig,
    nextAccentColor: StudioAccentColor = draft.accentColor
  ) => {
    const resolvedTheme = resolveEffectiveTheme(nextAppearance.mode);
    patchDraft({
      appearance: nextAppearance,
      theme: resolvedTheme,
      accentColor: nextAccentColor
    });
    applyAppearanceToDocument(nextAppearance, nextAccentColor);
  };

  const handleModeChange = (nextMode: AppearanceMode) => {
    commitAppearance({ ...appearance, mode: nextMode });
  };

  const handlePresetClick = (preset: ThemePresetMeta) => {
    const nextAppearance: StudioAppearanceConfig = {
      ...appearance,
      preset: preset.id,
      mode: preset.recommendedMode,
      customAccentHex: null
    };
    commitAppearance(nextAppearance, preset.compatibleAccent);
  };

  const handleAccentDotClick = (accentId: StudioAccentColor, swatchHex: string) => {
    // 经典简约预设直接驱动原生 data-accent，其余预设通过自定义强调色覆盖预设默认色
    const nextCustomHex = appearance.preset === 'classic' ? null : swatchHex.toLowerCase();
    commitAppearance({ ...appearance, customAccentHex: nextCustomHex }, accentId);
  };

  const handleNativeColorChange = (rawHex: string) => {
    const normalized = normalizeHexColor(rawHex);
    if (!normalized) return;
    setHexInput(normalized);
    setHexInvalid(false);
    commitAppearance({ ...appearance, customAccentHex: normalized });
  };

  const handleHexTextChange = (raw: string) => {
    setHexInput(raw);
    const trimmed = raw.trim();
    if (!trimmed) {
      setHexInvalid(false);
      return;
    }
    const normalized = normalizeHexColor(trimmed);
    if (normalized) {
      setHexInvalid(false);
      commitAppearance({ ...appearance, customAccentHex: normalized });
    } else {
      setHexInvalid(true);
    }
  };

  const handleHexTextBlur = () => {
    if (hexInvalid || !hexInput.trim()) {
      setHexInput(effectiveAccentHex);
      setHexInvalid(false);
    }
  };

  const handleResetAppearance = () => {
    commitAppearance({ ...DEFAULT_APPEARANCE }, 'indigo');
    toast('已恢复默认经典简约外观，点击「保存并应用」生效');
  };

  const handleCopyJson = async () => {
    const payload = exportAppearanceJson(appearance);
    try {
      if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
        await navigator.clipboard.writeText(payload);
        toast('已复制当前主题 JSON 到剪贴板');
        return;
      }
    } catch {
      // 降级到下方展开框便于手动复制
    }
    setImportOpen(true);
    setImportText(payload);
    setImportError(null);
    toast('当前环境不支持自动剪贴板，已填入下方文本框供复制');
  };

  const handleApplyImport = () => {
    const result = parseAppearanceJson(importText);
    if ('error' in result) {
      setImportError(result.error);
      return;
    }
    const presetMeta = THEME_PRESETS.find((p) => p.id === result.config.preset) || THEME_PRESETS[0];
    const nextAccent = result.config.customAccentHex ? draft.accentColor : presetMeta.compatibleAccent;
    commitAppearance(result.config, nextAccent);
    setImportError(null);
    setImportOpen(false);
    toast('已导入并预览主题配置，点击「保存并应用」持久化');
  };

  return (
    <>
      <SettingsRow
        rowId="cfg-row-theme"
        highlighted={highlightedRowId === 'cfg-row-theme'}
        label="外观模式"
        description="支持浅色桌面、暗色车间大屏或自动跟随操作系统日夜切换"
      >
        <SegmentedPill<AppearanceMode>
          ariaLabel="界面外观模式"
          value={appearance.mode}
          options={MODE_OPTIONS}
          onChange={handleModeChange}
        />
      </SettingsRow>

      <SettingsRow
        rowId="cfg-row-preset"
        highlighted={highlightedRowId === 'cfg-row-preset'}
        label="主题预设"
        description="6 套面向办公与车间场景的预设，点击即实时预览全站效果"
        stacked
      >
        <div className="ts-preset-grid" role="group" aria-label="视觉主题预设">
          {THEME_PRESETS.map((preset) => {
            const active = appearance.preset === preset.id;
            return (
              <button
                key={preset.id}
                type="button"
                aria-pressed={active}
                className={`ts-preset-card ${active ? 'is-active' : ''}`}
                onClick={() => handlePresetClick(preset)}
              >
                <div
                  className="ts-preset-thumb"
                  aria-hidden="true"
                  style={
                    {
                      '--ts-p-bg': preset.preview.bg,
                      '--ts-p-sidebar': preset.preview.sidebar,
                      '--ts-p-surface': preset.preview.surface,
                      '--ts-p-ink': preset.preview.ink,
                      '--ts-p-accent': preset.preview.accent,
                      '--ts-p-border': preset.preview.border
                    } as React.CSSProperties
                  }
                >
                  <div className="ts-preset-thumb-rail">
                    <i />
                    <i />
                    <i />
                  </div>
                  <div className="ts-preset-thumb-main">
                    <div className="ts-preset-thumb-card">
                      <span />
                      <em />
                    </div>
                    <div className="ts-preset-thumb-bars">
                      <i />
                      <i />
                    </div>
                  </div>
                </div>
                <div className="ts-preset-meta">
                  <div className="ts-preset-title-row">
                    <span className="ts-preset-name">{preset.name}</span>
                    {active && <span className="ts-preset-check">当前</span>}
                  </div>
                  <span className="ts-preset-tag">{preset.tagline}</span>
                </div>
              </button>
            );
          })}
        </div>
      </SettingsRow>

      <SettingsRow
        rowId="cfg-row-accent"
        highlighted={highlightedRowId === 'cfg-row-accent'}
        label="强调色与自由取色"
        description="支持精选色卡、色盘自由取色与 Hex 输入，自动通过 color-mix() 派生悬浮/柔和/聚焦色调"
        stacked
      >
        <div className="ts-accent-deck">
          <div className="ts-accent-top">
            <div className="mp-accent-dots" role="radiogroup" aria-label="精选强调色">
              {STUDIO_ACCENT_PRESETS.map((item) => {
                const active = appearance.customAccentHex
                  ? appearance.customAccentHex.toLowerCase() === item.swatch.toLowerCase()
                  : appearance.preset === 'classic' && draft.accentColor === item.id;
                return (
                  <button
                    key={item.id}
                    type="button"
                    role="radio"
                    aria-checked={active}
                    aria-label={item.label}
                    title={item.label}
                    className={`mp-accent-dot ${active ? 'is-active' : ''}`}
                    style={{ '--dot-color': item.swatch } as React.CSSProperties}
                    onClick={() => handleAccentDotClick(item.id, item.swatch)}
                  />
                );
              })}
            </div>

            <div className="ts-picker-group">
              <label className="ts-color-trigger" title="打开系统色盘自由取色">
                <input
                  type="color"
                  aria-label="自定义强调色取色器"
                  value={effectiveAccentHex}
                  onChange={(e) => handleNativeColorChange(e.target.value)}
                />
                <span>取色</span>
              </label>
              <input
                type="text"
                aria-label="主强调色十六进制值"
                className={`ts-hex-input ${hexInvalid ? 'is-invalid' : ''}`}
                value={hexInput}
                maxLength={7}
                spellCheck={false}
                onChange={(e) => handleHexTextChange(e.target.value)}
                onBlur={handleHexTextBlur}
              />
              {appearance.customAccentHex && (
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => commitAppearance({ ...appearance, customAccentHex: null })}
                >
                  用预设色
                </button>
              )}
            </div>
          </div>

          <div className="ts-contrast-bar" aria-live="polite">
            <span className="ts-contrast-item">
              <span>白字主按钮对比度</span>
              <strong className="num">{btnContrast.ratio.toFixed(2)}:1</strong>
              <span className={`ts-grade-pill ${gradeClassName(btnContrast.grade)}`}>
                WCAG {btnContrast.grade}
              </span>
            </span>
            <span className="ts-contrast-item">
              <span>表面文字对比度</span>
              <strong className="num">{surfaceContrastEval.ratio.toFixed(2)}:1</strong>
              <span className={`ts-grade-pill ${gradeClassName(surfaceContrastEval.grade)}`}>
                {surfaceContrastEval.grade}
              </span>
            </span>
          </div>
        </div>
      </SettingsRow>

      <SettingsRow
        rowId="cfg-row-visual-tune"
        highlighted={highlightedRowId === 'cfg-row-visual-tune'}
        label="质感与人机调校"
        description="实时调整边框层次、圆角几何、控件密度与动效节奏"
        stacked
      >
        <div className="ts-tune-grid">
          <div className="ts-tune-cell">
            <span className="ts-tune-label">表面对比度</span>
            <SegmentedPill<SurfaceContrast>
              ariaLabel="表面对比度"
              size="sm"
              value={appearance.surfaceContrast}
              options={CONTRAST_OPTIONS}
              onChange={(v) => commitAppearance({ ...appearance, surfaceContrast: v })}
            />
          </div>

          <div className="ts-tune-cell">
            <span className="ts-tune-label">圆角风格</span>
            <SegmentedPill<RadiusPreset>
              ariaLabel="圆角风格"
              size="sm"
              value={appearance.radiusPreset}
              options={RADIUS_OPTIONS}
              onChange={(v) => commitAppearance({ ...appearance, radiusPreset: v })}
            />
          </div>

          <div className="ts-tune-cell">
            <span className="ts-tune-label">界面密度</span>
            <SegmentedPill<DensityPreset>
              ariaLabel="界面密度"
              size="sm"
              value={appearance.density}
              options={DENSITY_OPTIONS}
              onChange={(v) => commitAppearance({ ...appearance, density: v })}
            />
          </div>

          <div className="ts-tune-cell">
            <span className="ts-tune-label">动效节奏</span>
            <SegmentedPill<MotionOptionValue>
              ariaLabel="动效节奏"
              size="sm"
              value={String(appearance.motionScale) as MotionOptionValue}
              options={MOTION_OPTIONS}
              onChange={(v) =>
                commitAppearance({ ...appearance, motionScale: Number(v) as MotionScale })
              }
            />
          </div>
        </div>
      </SettingsRow>

      <SettingsRow
        label="实时预览与配置共享"
        description="修改上方任意外观参数即时联动下方微缩控件与整站界面；取消关闭将自动回滚"
        stacked
      >
        <div className="ts-sandbox" aria-label="Theme Studio 实时预览沙盒">
          <div className="ts-sandbox-top">
            <div className="ts-sandbox-kpi">
              <strong>91.4%</strong>
              <span>材料利用率 · 2D 异形最优解</span>
            </div>
            <div className="ts-sandbox-badges">
              <span className="ts-sandbox-badge is-ok">齐套就绪</span>
              <span className="ts-sandbox-badge is-accent">C++ 实时引擎</span>
            </div>
          </div>

          <div className="ts-sandbox-controls">
            <button type="button" className="ts-sandbox-btn-pri">
              确认排料方案
            </button>
            <button type="button" className="ts-sandbox-btn-sec">
              导出 CAM
            </button>
            <input
              type="text"
              className="ts-sandbox-input"
              aria-label="预览聚焦输入框"
              value={sandboxInput}
              onChange={(e) => setSandboxInput(e.target.value)}
            />
          </div>

          <div className="ts-sandbox-rows">
            <div className="ts-sandbox-row is-selected">
              <span>
                <i className="ts-sandbox-row-dot" aria-hidden="true" />
                方案 #01 · 异形进化（选中态）
              </span>
              <span className="num">91.4% · 12.6 m</span>
            </div>
            <div className="ts-sandbox-row">
              <span>方案 #02 · 旋转缩长</span>
              <span className="num">88.9% · 13.1 m</span>
            </div>
          </div>
        </div>

        <div className="ts-actions-bar">
          <button type="button" className="btn sm" onClick={handleResetAppearance}>
            恢复默认外观
          </button>
          <div className="ts-actions-right">
            <button type="button" className="btn sm" onClick={handleCopyJson}>
              复制主题 JSON
            </button>
            <button
              type="button"
              className="btn sm"
              onClick={() => {
                setImportOpen((prev) => !prev);
                setImportError(null);
              }}
            >
              {importOpen ? '收起导入' : '导入主题 JSON'}
            </button>
          </div>
        </div>

        {importOpen && (
          <div className="ts-import-panel">
            <textarea
              className="ts-import-textarea"
              aria-label="粘贴主题配置 JSON"
              placeholder='粘贴导出的 JSON，如 {"preset":"paper","customAccentHex":"#1d4ed8"}'
              value={importText}
              onChange={(e) => {
                setImportText(e.target.value);
                setImportError(null);
              }}
            />
            {importError && <div className="ts-import-err">{importError}</div>}
            <div className="ts-actions-right">
              <button type="button" className="btn sm pri" onClick={handleApplyImport}>
                应用并预览
              </button>
              <button
                type="button"
                className="btn sm"
                onClick={() => {
                  setImportOpen(false);
                  setImportError(null);
                }}
              >
                取消
              </button>
            </div>
          </div>
        )}
      </SettingsRow>
    </>
  );
};
