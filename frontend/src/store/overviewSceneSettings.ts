import { scopeTenantStorageKey } from '../utils/authClient';

export type OverviewSceneId = 'textile' | 'sheet-metal' | 'roll-slitting';

export interface OverviewSceneOption {
  id: OverviewSceneId;
  name: string;
  shortLabel: string;
  badge: string;
  description: string;
}

export const OVERVIEW_SCENE_OPTIONS: readonly OverviewSceneOption[] = [
  {
    id: 'textile',
    name: '纺织 / 服装裁床',
    shortLabel: '纺织裁床',
    badge: '2D · 1D',
    description: '服装唛架异形排料、窗帘横切避疵与母卷分条'
  },
  {
    id: 'sheet-metal',
    name: '钢板 / 钣金激光',
    shortLabel: '钣金激光',
    badge: '2D 激光',
    description: '带孔异形套料、机箱共边直切、引入线与热影响分散'
  },
  {
    id: 'roll-slitting',
    name: '光学膜 / 卷材分条',
    shortLabel: '卷材分条',
    badge: '1D 分切',
    description: '宽幅母卷左右切边、多订单幅宽搭切与卷长分组'
  }
] as const;

export const DEFAULT_OVERVIEW_VISIBLE_SCENES: OverviewSceneId[] = [
  'textile',
  'sheet-metal',
  'roll-slitting'
];

export const DEFAULT_OVERVIEW_DEFAULT_SCENE: OverviewSceneId = 'textile';

const VALID_OVERVIEW_SCENE_IDS = new Set<OverviewSceneId>(
  OVERVIEW_SCENE_OPTIONS.map((item) => item.id)
);

const STORAGE_KEY_VISIBLE = 'cutplan.studio.overviewVisibleScenes';
const STORAGE_KEY_DEFAULT = 'cutplan.studio.overviewDefaultScene';

export function normalizeOverviewVisibleScenes(raw: unknown): OverviewSceneId[] {
  if (!Array.isArray(raw)) {
    return [...DEFAULT_OVERVIEW_VISIBLE_SCENES];
  }
  const picked = new Set<OverviewSceneId>();
  for (const item of raw) {
    if (typeof item === 'string' && VALID_OVERVIEW_SCENE_IDS.has(item as OverviewSceneId)) {
      picked.add(item as OverviewSceneId);
    }
  }
  const ordered = OVERVIEW_SCENE_OPTIONS.map((item) => item.id).filter((id) => picked.has(id));
  return ordered.length > 0 ? ordered : [...DEFAULT_OVERVIEW_VISIBLE_SCENES];
}

export function normalizeOverviewDefaultScene(
  raw: unknown,
  visibleScenes: readonly OverviewSceneId[]
): OverviewSceneId {
  const safeVisible =
    visibleScenes.length > 0 ? visibleScenes : DEFAULT_OVERVIEW_VISIBLE_SCENES;
  if (
    typeof raw === 'string' &&
    safeVisible.includes(raw as OverviewSceneId)
  ) {
    return raw as OverviewSceneId;
  }
  return safeVisible[0];
}

export interface OverviewSceneSettingsSlice {
  overviewVisibleScenes: OverviewSceneId[];
  overviewDefaultScene: OverviewSceneId;
}

export function loadOverviewSceneSettings(): OverviewSceneSettingsSlice {
  try {
    const rawVisible = localStorage.getItem(scopeTenantStorageKey(STORAGE_KEY_VISIBLE));
    const rawDefault = localStorage.getItem(scopeTenantStorageKey(STORAGE_KEY_DEFAULT));
    let parsedVisible: unknown = null;
    if (rawVisible != null) {
      try {
        parsedVisible = JSON.parse(rawVisible);
      } catch {
        parsedVisible = null;
      }
    }
    const overviewVisibleScenes = normalizeOverviewVisibleScenes(parsedVisible);
    const overviewDefaultScene = normalizeOverviewDefaultScene(
      rawDefault,
      overviewVisibleScenes
    );
    return { overviewVisibleScenes, overviewDefaultScene };
  } catch {
    return {
      overviewVisibleScenes: [...DEFAULT_OVERVIEW_VISIBLE_SCENES],
      overviewDefaultScene: DEFAULT_OVERVIEW_DEFAULT_SCENE
    };
  }
}

export function validateOverviewSceneSettings(
  draft: Partial<OverviewSceneSettingsSlice>
): string | null {
  if (
    !Array.isArray(draft.overviewVisibleScenes) ||
    draft.overviewVisibleScenes.filter((id) => VALID_OVERVIEW_SCENE_IDS.has(id)).length < 1
  ) {
    return '产品介绍页至少保留 1 个显示场景';
  }
  return null;
}

export function persistOverviewSceneSettings(
  next: Partial<OverviewSceneSettingsSlice>
): OverviewSceneSettingsSlice {
  const overviewVisibleScenes = normalizeOverviewVisibleScenes(next.overviewVisibleScenes);
  const overviewDefaultScene = normalizeOverviewDefaultScene(
    next.overviewDefaultScene,
    overviewVisibleScenes
  );
  try {
    localStorage.setItem(scopeTenantStorageKey(STORAGE_KEY_VISIBLE), JSON.stringify(overviewVisibleScenes));
    localStorage.setItem(scopeTenantStorageKey(STORAGE_KEY_DEFAULT), overviewDefaultScene);
  } catch {
    // ignore storage quota errors
  }
  return { overviewVisibleScenes, overviewDefaultScene };
}
