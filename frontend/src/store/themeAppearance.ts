/**
 * CutPlan 外观主题底座（纯状态与 DOM 令牌适配器，零 Store 循环依赖）。
 * 负责 6 套视觉预设、自由取色、WCAG 对比度计算、对比度/圆角/密度/动效应用、
 * 系统明暗监听以及 localStorage / JSON 导入导出。
 */

import { scopeTenantStorageKey } from '../utils/authClient';

export type AppearanceMode = 'light' | 'dark' | 'system';
export type ThemePresetId =
  | 'classic'
  | 'cobalt'
  | 'paper'
  | 'graphite'
  | 'midnight'
  | 'high-contrast';
export type SurfaceContrast = 'low' | 'normal' | 'high';
export type RadiusPreset = 'sharp' | 'balanced' | 'soft';
export type DensityPreset = 'compact' | 'standard' | 'comfortable';
export type MotionScale = 0 | 0.6 | 1 | 1.4;
export type CompatibleAccentId =
  | 'indigo'
  | 'blue'
  | 'teal'
  | 'emerald'
  | 'amber'
  | 'rose'
  | 'slate';

export interface StudioAppearanceConfig {
  mode: AppearanceMode;
  preset: ThemePresetId;
  customAccentHex: string | null;
  surfaceContrast: SurfaceContrast;
  radiusPreset: RadiusPreset;
  density: DensityPreset;
  motionScale: MotionScale;
}

export interface ThemePresetMeta {
  id: ThemePresetId;
  name: string;
  tagline: string;
  recommendedMode: 'light' | 'dark';
  defaultAccentHex: string;
  darkAccentHex: string;
  compatibleAccent: CompatibleAccentId;
  preview: {
    bg: string;
    sidebar: string;
    surface: string;
    ink: string;
    accent: string;
    border: string;
  };
}

export type ContrastGrade = 'AAA' | 'AA' | '偏低';

export interface ContrastEvaluation {
  ratio: number;
  grade: ContrastGrade;
  passesAA: boolean;
  passesAAA: boolean;
}

export const APPEARANCE_STORAGE_KEY = 'cutplan.studio.appearance.v1';

/** 默认外观：与现有冷白极简桌面 100% 一致，确保老用户升级零视觉突变。 */
export const DEFAULT_APPEARANCE: StudioAppearanceConfig = {
  mode: 'light',
  preset: 'classic',
  customAccentHex: null,
  surfaceContrast: 'normal',
  radiusPreset: 'balanced',
  density: 'standard',
  motionScale: 1
};

export const THEME_PRESETS: ThemePresetMeta[] = [
  {
    id: 'classic',
    name: '经典简约',
    tagline: '冷白默认 · 靛蓝主色',
    recommendedMode: 'light',
    defaultAccentHex: '#5b61f6',
    darkAccentHex: '#818cf8',
    compatibleAccent: 'indigo',
    preview: {
      bg: '#f5f6f8',
      sidebar: '#fafafb',
      surface: '#ffffff',
      ink: '#18181b',
      accent: '#5b61f6',
      border: '#e2e5ec'
    }
  },
  {
    id: 'cobalt',
    name: '精密钴蓝',
    tagline: '工业冷白 · 钴钢蓝',
    recommendedMode: 'light',
    defaultAccentHex: '#0369a1',
    darkAccentHex: '#38bdf8',
    compatibleAccent: 'blue',
    preview: {
      bg: '#f4f6f9',
      sidebar: '#edf2f7',
      surface: '#ffffff',
      ink: '#0f172a',
      accent: '#0369a1',
      border: '#d6e0ec'
    }
  },
  {
    id: 'paper',
    name: '暖纸图纸',
    tagline: '温润米白 · 工程深蓝',
    recommendedMode: 'light',
    defaultAccentHex: '#1d4ed8',
    darkAccentHex: '#60a5fa',
    compatibleAccent: 'blue',
    preview: {
      bg: '#f6f4ef',
      sidebar: '#efeae0',
      surface: '#fffdf9',
      ink: '#1f1d1a',
      accent: '#1d4ed8',
      border: '#e2dacc'
    }
  },
  {
    id: 'graphite',
    name: '极简石墨',
    tagline: '雾灰底面 · 炭黑克制',
    recommendedMode: 'light',
    defaultAccentHex: '#18181b',
    darkAccentHex: '#64748b',
    compatibleAccent: 'slate',
    preview: {
      bg: '#eceef2',
      sidebar: '#e3e6ec',
      surface: '#f8f9fb',
      ink: '#18181b',
      accent: '#18181b',
      border: '#cfd5e0'
    }
  },
  {
    id: 'midnight',
    name: '车间暗夜',
    tagline: '深板岩暗色 · 天蓝高亮',
    recommendedMode: 'dark',
    defaultAccentHex: '#38bdf8',
    darkAccentHex: '#38bdf8',
    compatibleAccent: 'blue',
    preview: {
      bg: '#0b1220',
      sidebar: '#0f172a',
      surface: '#162133',
      ink: '#f8fafc',
      accent: '#38bdf8',
      border: '#2c3d57'
    }
  },
  {
    id: 'high-contrast',
    name: '高对比工控',
    tagline: '暗黑强边框 · 亮青视效',
    recommendedMode: 'dark',
    defaultAccentHex: '#0ea5e9',
    darkAccentHex: '#0ea5e9',
    compatibleAccent: 'blue',
    preview: {
      bg: '#090d16',
      sidebar: '#0c1220',
      surface: '#121b2e',
      ink: '#ffffff',
      accent: '#0ea5e9',
      border: '#4f83a8'
    }
  }
];

const VALID_MODES = new Set<AppearanceMode>(['light', 'dark', 'system']);
const VALID_PRESETS = new Set<ThemePresetId>(THEME_PRESETS.map((p) => p.id));
const VALID_CONTRASTS = new Set<SurfaceContrast>(['low', 'normal', 'high']);
const VALID_RADII = new Set<RadiusPreset>(['sharp', 'balanced', 'soft']);
const VALID_DENSITIES = new Set<DensityPreset>(['compact', 'standard', 'comfortable']);
const VALID_MOTIONS = new Set<MotionScale>([0, 0.6, 1, 1.4]);

const LEGACY_ACCENT_HEX_LIGHT: Record<string, string> = {
  indigo: '#5b61f6',
  blue: '#2563eb',
  teal: '#0d9488',
  emerald: '#10b981',
  amber: '#d97706',
  rose: '#e11d48',
  slate: '#334155'
};

const LEGACY_ACCENT_HEX_DARK: Record<string, string> = {
  indigo: '#818cf8',
  blue: '#38bdf8',
  teal: '#2dd4bf',
  emerald: '#34d399',
  amber: '#fbbf24',
  rose: '#fb7185',
  slate: '#94a3b8'
};

/** 校验并规范化 3/6 位 Hex 颜色为标准小写 #rrggbb。 */
export function normalizeHexColor(raw: unknown): string | null {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  const shortMatch = /^#?([0-9a-fA-F]{3})$/.exec(trimmed);
  if (shortMatch) {
    const [r, g, b] = shortMatch[1].split('');
    return `#${r}${r}${g}${g}${b}${b}`.toLowerCase();
  }
  const fullMatch = /^#?([0-9a-fA-F]{6})$/.exec(trimmed);
  if (fullMatch) {
    return `#${fullMatch[1].toLowerCase()}`;
  }
  return null;
}

export function normalizeAppearance(
  raw: unknown,
  legacyTheme?: 'light' | 'dark'
): StudioAppearanceConfig {
  const fallbackMode: AppearanceMode = legacyTheme === 'dark' ? 'dark' : DEFAULT_APPEARANCE.mode;
  if (!raw || typeof raw !== 'object') {
    return { ...DEFAULT_APPEARANCE, mode: fallbackMode };
  }
  const obj = raw as Record<string, unknown>;
  const mode = VALID_MODES.has(obj.mode as AppearanceMode)
    ? (obj.mode as AppearanceMode)
    : fallbackMode;
  const preset = VALID_PRESETS.has(obj.preset as ThemePresetId)
    ? (obj.preset as ThemePresetId)
    : DEFAULT_APPEARANCE.preset;
  const customAccentHex =
    obj.customAccentHex === null || obj.customAccentHex === ''
      ? null
      : normalizeHexColor(obj.customAccentHex);
  const surfaceContrast = VALID_CONTRASTS.has(obj.surfaceContrast as SurfaceContrast)
    ? (obj.surfaceContrast as SurfaceContrast)
    : DEFAULT_APPEARANCE.surfaceContrast;
  const radiusPreset = VALID_RADII.has(obj.radiusPreset as RadiusPreset)
    ? (obj.radiusPreset as RadiusPreset)
    : DEFAULT_APPEARANCE.radiusPreset;
  const density = VALID_DENSITIES.has(obj.density as DensityPreset)
    ? (obj.density as DensityPreset)
    : DEFAULT_APPEARANCE.density;
  const parsedMotion = Number(obj.motionScale);
  const motionScale = VALID_MOTIONS.has(parsedMotion as MotionScale)
    ? (parsedMotion as MotionScale)
    : DEFAULT_APPEARANCE.motionScale;

  return {
    mode,
    preset,
    customAccentHex,
    surfaceContrast,
    radiusPreset,
    density,
    motionScale
  };
}

export function areAppearancesEqual(
  a: StudioAppearanceConfig | null | undefined,
  b: StudioAppearanceConfig | null | undefined
): boolean {
  if (a === b) return true;
  if (!a || !b) return false;
  return (
    a.mode === b.mode &&
    a.preset === b.preset &&
    a.customAccentHex === b.customAccentHex &&
    a.surfaceContrast === b.surfaceContrast &&
    a.radiusPreset === b.radiusPreset &&
    a.density === b.density &&
    a.motionScale === b.motionScale
  );
}

/** 根据外观模式解析实际明暗值，支持 system 跟随操作系统偏好。 */
export function resolveEffectiveTheme(mode: AppearanceMode): 'light' | 'dark' {
  if (mode === 'dark') return 'dark';
  if (mode === 'light') return 'light';
  try {
    if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
      return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
    }
  } catch {
    // 非浏览器环境回退浅色
  }
  return 'light';
}

export function getPresetMeta(id: ThemePresetId): ThemePresetMeta {
  return THEME_PRESETS.find((p) => p.id === id) || THEME_PRESETS[0];
}

/** 计算当前配置实际生效的主强调色 Hex（用于对比度实时读数与色盘回显）。 */
export function resolveEffectiveAccentHex(
  cfg: StudioAppearanceConfig,
  fallbackAccent?: string
): string {
  const custom = normalizeHexColor(cfg.customAccentHex);
  if (custom) return custom;
  const effectiveTheme = resolveEffectiveTheme(cfg.mode);
  if (cfg.preset === 'classic') {
    const table = effectiveTheme === 'dark' ? LEGACY_ACCENT_HEX_DARK : LEGACY_ACCENT_HEX_LIGHT;
    return (fallbackAccent && table[fallbackAccent]) || table.indigo;
  }
  const meta = getPresetMeta(cfg.preset);
  return effectiveTheme === 'dark' ? meta.darkAccentHex : meta.defaultAccentHex;
}

/** 计算当前配置的主卡片底色（用于对比度参考背景）。 */
export function resolveEffectiveSurfaceHex(cfg: StudioAppearanceConfig): string {
  const effectiveTheme = resolveEffectiveTheme(cfg.mode);
  if (effectiveTheme === 'dark') {
    if (cfg.preset === 'high-contrast') return '#121b2e';
    if (cfg.preset === 'paper') return '#24201b';
    if (cfg.preset === 'graphite') return '#1f232b';
    return '#162133';
  }
  const meta = getPresetMeta(cfg.preset);
  return meta.recommendedMode === 'light' ? meta.preview.surface : '#ffffff';
}

function hexToRgb(hex: string): [number, number, number] | null {
  const normalized = normalizeHexColor(hex);
  if (!normalized) return null;
  const r = parseInt(normalized.slice(1, 3), 16);
  const g = parseInt(normalized.slice(3, 5), 16);
  const b = parseInt(normalized.slice(5, 7), 16);
  return [r, g, b];
}

function relativeLuminance(rgb: [number, number, number]): number {
  const toLinear = (channel: number) => {
    const s = channel / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  };
  const [r, g, b] = rgb;
  return 0.2126 * toLinear(r) + 0.7152 * toLinear(g) + 0.0722 * toLinear(b);
}

/** 按 WCAG 2.1 标准计算两色对比度（1.00 ~ 21.00）。 */
export function calcContrastRatio(fgHex: string, bgHex: string): number {
  const fg = hexToRgb(fgHex);
  const bg = hexToRgb(bgHex);
  if (!fg || !bg) return 1;
  const l1 = relativeLuminance(fg);
  const l2 = relativeLuminance(bg);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return Math.round(((lighter + 0.05) / (darker + 0.05)) * 100) / 100;
}

export function evaluateContrast(fgHex: string, bgHex: string): ContrastEvaluation {
  const ratio = calcContrastRatio(fgHex, bgHex);
  const passesAAA = ratio >= 7;
  const passesAA = ratio >= 4.5;
  const grade: ContrastGrade = passesAAA ? 'AAA' : passesAA ? 'AA' : '偏低';
  return { ratio, grade, passesAA, passesAAA };
}

// 系统明暗切换监听器单例管理，防止重复挂载或切出 system 后残留监听
let systemMediaQuery: MediaQueryList | null = null;
let systemMediaListener: (() => void) | null = null;
let activeSystemConfig: StudioAppearanceConfig | null = null;
let activeSystemFallbackAccent: string | undefined;

function detachSystemMediaListener(): void {
  if (!systemMediaQuery || !systemMediaListener) return;
  try {
    if (typeof systemMediaQuery.removeEventListener === 'function') {
      systemMediaQuery.removeEventListener('change', systemMediaListener);
    } else if (typeof systemMediaQuery.removeListener === 'function') {
      systemMediaQuery.removeListener(systemMediaListener);
    }
  } catch {
    // 忽略旧环境卸载异常
  }
  systemMediaQuery = null;
  systemMediaListener = null;
}

function attachSystemMediaListener(): void {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
  if (systemMediaQuery && systemMediaListener) return;
  try {
    const mq = window.matchMedia('(prefers-color-scheme: dark)');
    const onChange = () => {
      if (activeSystemConfig && activeSystemConfig.mode === 'system') {
        applyAppearanceDomOnly(activeSystemConfig, activeSystemFallbackAccent);
      }
    };
    if (typeof mq.addEventListener === 'function') {
      mq.addEventListener('change', onChange);
    } else if (typeof mq.addListener === 'function') {
      mq.addListener(onChange);
    }
    systemMediaQuery = mq;
    systemMediaListener = onChange;
  } catch {
    // 忽略无 matchMedia 环境
  }
}

function applyAppearanceDomOnly(
  cfg: StudioAppearanceConfig,
  fallbackAccent?: string
): 'light' | 'dark' {
  const effectiveTheme = resolveEffectiveTheme(cfg.mode);
  if (typeof document === 'undefined' || !document.documentElement) {
    return effectiveTheme;
  }
  const root = document.documentElement;
  if (root.dataset) {
    root.dataset.theme = effectiveTheme;
    root.dataset.themePreset = cfg.preset;
    root.dataset.contrast = cfg.surfaceContrast;
    root.dataset.radius = cfg.radiusPreset;
    root.dataset.density = cfg.density;
    root.dataset.motion = cfg.motionScale === 0 ? 'off' : String(cfg.motionScale);
    if (fallbackAccent) {
      root.dataset.accent = fallbackAccent;
    }
    if (cfg.customAccentHex) {
      root.dataset.customAccent = '1';
    } else {
      delete root.dataset.customAccent;
    }
  }

  // 防御性判断 root.style，兼容测试环境中仅 mock dataset 的极简 fakeDoc
  if (root.style && typeof root.style.setProperty === 'function') {
    if (cfg.customAccentHex) {
      root.style.setProperty('--cp-accent', cfg.customAccentHex);
    } else if (typeof root.style.removeProperty === 'function') {
      root.style.removeProperty('--cp-accent');
    }
    root.style.setProperty('--cp-motion-scale', String(cfg.motionScale));
  }

  return effectiveTheme;
}

/** 将完整外观配置应用到 documentElement，并在 system 模式下自动绑定系统偏好监听。 */
export function applyAppearanceToDocument(
  cfg: StudioAppearanceConfig,
  fallbackAccent?: string
): 'light' | 'dark' {
  const safe = normalizeAppearance(cfg);
  if (safe.mode === 'system') {
    activeSystemConfig = safe;
    activeSystemFallbackAccent = fallbackAccent;
    attachSystemMediaListener();
  } else {
    activeSystemConfig = null;
    activeSystemFallbackAccent = undefined;
    detachSystemMediaListener();
  }
  return applyAppearanceDomOnly(safe, fallbackAccent);
}

/** 读取已保存外观配置；老用户无新键时自动兼容既有 cutplan.studio.theme。 */
export function loadAppearance(legacyTheme?: 'light' | 'dark'): StudioAppearanceConfig {
  try {
    const resolvedLegacy =
      legacyTheme ??
      (localStorage.getItem(scopeTenantStorageKey('cutplan.studio.theme')) === 'dark' ? 'dark' : 'light');
    const raw = localStorage.getItem(scopeTenantStorageKey(APPEARANCE_STORAGE_KEY));
    if (!raw) {
      return { ...DEFAULT_APPEARANCE, mode: resolvedLegacy };
    }
    return normalizeAppearance(JSON.parse(raw), resolvedLegacy);
  } catch {
    return {
      ...DEFAULT_APPEARANCE,
      mode: legacyTheme === 'dark' ? 'dark' : DEFAULT_APPEARANCE.mode
    };
  }
}

/** 持久化外观配置至 cutplan.studio.appearance.v1，并同步维护旧键 cutplan.studio.theme。 */
export function saveAppearance(cfg: StudioAppearanceConfig): StudioAppearanceConfig {
  const safe = normalizeAppearance(cfg);
  try {
    localStorage.setItem(scopeTenantStorageKey(APPEARANCE_STORAGE_KEY), JSON.stringify(safe));
    localStorage.setItem(scopeTenantStorageKey('cutplan.studio.theme'), resolveEffectiveTheme(safe.mode));
  } catch {
    // 忽略隐私模式或配额异常
  }
  return safe;
}

export function exportAppearanceJson(cfg: StudioAppearanceConfig): string {
  const safe = normalizeAppearance(cfg);
  return JSON.stringify(
    {
      schema: 'cutplan.appearance.v1',
      appearance: safe
    },
    null,
    2
  );
}

export function parseAppearanceJson(
  raw: string
): { ok: true; config: StudioAppearanceConfig } | { ok: false; error: string } {
  const text = raw.trim();
  if (!text) {
    return { ok: false, error: '请先粘贴主题配置 JSON 内容' };
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { ok: false, error: 'JSON 格式无法解析，请检查括号或引号是否完整' };
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return { ok: false, error: '主题配置必须是合法的 JSON 对象' };
  }
  const container = parsed as Record<string, unknown>;
  const candidate =
    container.appearance && typeof container.appearance === 'object'
      ? (container.appearance as Record<string, unknown>)
      : container;

  const knownKeys = [
    'mode',
    'preset',
    'customAccentHex',
    'surfaceContrast',
    'radiusPreset',
    'density',
    'motionScale'
  ];
  const hasKnownKey = knownKeys.some((k) => Object.prototype.hasOwnProperty.call(candidate, k));
  if (!hasKnownKey) {
    return { ok: false, error: '未识别到有效外观字段（如 preset / mode / customAccentHex）' };
  }
  if (
    candidate.customAccentHex !== undefined &&
    candidate.customAccentHex !== null &&
    candidate.customAccentHex !== '' &&
    !normalizeHexColor(candidate.customAccentHex)
  ) {
    return { ok: false, error: 'customAccentHex 须为合法的 6 位十六进制颜色（如 #5b61f6）' };
  }
  return { ok: true, config: normalizeAppearance(candidate) };
}
