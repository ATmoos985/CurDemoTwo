import { scopeTenantStorageKey } from '../utils/authClient';

export type SlittingWidthMode = 'FLEXIBLE' | 'FIXED';

export interface SlittingWidthPreset {
  id: string;
  name: string;
  motherWidthMm: number;
  leftTrimMm: number;
  rightTrimMm: number;
  minWidthMm: number;
  maxWidthMm: number;
  widthStepMm: number;
  totalOverCap: number;
  widthMode: SlittingWidthMode;
  builtin?: boolean;
}

export const DEFAULT_SLITTING_PRESETS: SlittingWidthPreset[] = [
  {
    id: 'preset-film-4600-std',
    name: '光学膜 4600 · 标准 (4300–4400)',
    motherWidthMm: 4600,
    leftTrimMm: 100,
    rightTrimMm: 100,
    minWidthMm: 4300,
    maxWidthMm: 4400,
    widthStepMm: 10,
    totalOverCap: 30,
    widthMode: 'FLEXIBLE',
    builtin: true
  },
  {
    id: 'preset-film-4600-wide',
    name: '光学膜 4600 · 宽区 (4200–4400)',
    motherWidthMm: 4600,
    leftTrimMm: 100,
    rightTrimMm: 100,
    minWidthMm: 4200,
    maxWidthMm: 4400,
    widthStepMm: 10,
    totalOverCap: 30,
    widthMode: 'FLEXIBLE',
    builtin: true
  },
  {
    id: 'preset-curtain-2800',
    name: '窗帘宽幅 2800 (2600–2760)',
    motherWidthMm: 2800,
    leftTrimMm: 20,
    rightTrimMm: 20,
    minWidthMm: 2600,
    maxWidthMm: 2760,
    widthStepMm: 10,
    totalOverCap: 8,
    widthMode: 'FLEXIBLE',
    builtin: true
  },
  {
    id: 'preset-board-1220',
    name: '标准板材 1220 (1080–1200)',
    motherWidthMm: 1220,
    leftTrimMm: 10,
    rightTrimMm: 10,
    minWidthMm: 1080,
    maxWidthMm: 1200,
    widthStepMm: 10,
    totalOverCap: 6,
    widthMode: 'FLEXIBLE',
    builtin: true
  }
];

const SLITTING_PRESETS_KEY = 'cutplan.slitting.widthPresets.v1';

export function loadSlittingPresets(): SlittingWidthPreset[] {
  try {
    const raw = localStorage.getItem(scopeTenantStorageKey(SLITTING_PRESETS_KEY));
    if (!raw) return [...DEFAULT_SLITTING_PRESETS];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [...DEFAULT_SLITTING_PRESETS];
    const custom = parsed.filter(
      (p: any) =>
        p &&
        typeof p.name === 'string' &&
        Number.isFinite(Number(p.motherWidthMm)) &&
        Number.isFinite(Number(p.minWidthMm)) &&
        Number.isFinite(Number(p.maxWidthMm))
    );
    return [...DEFAULT_SLITTING_PRESETS, ...custom.map((p: any) => ({ ...p, builtin: false }))];
  } catch {
    return [...DEFAULT_SLITTING_PRESETS];
  }
}

export function saveCustomSlittingPresets(allPresets: SlittingWidthPreset[]): SlittingWidthPreset[] {
  const custom = allPresets.filter((p) => !p.builtin);
  try {
    localStorage.setItem(scopeTenantStorageKey(SLITTING_PRESETS_KEY), JSON.stringify(custom));
  } catch {}
  return [...DEFAULT_SLITTING_PRESETS, ...custom];
}
