import { requestJSON } from '../lib/core/util.js';
import { buildAuthHeaders, getAuthToken, scopeTenantStorageKey } from '../utils/authClient';
import {
  buildConstraintPackPayload,
  constraintPack,
  getConstraintPackDescriptors,
  syncConstraintPackCatalog
} from '../lib/domain/industry-profiles.js';

export type BuiltInConstraintPackId = 'curtain' | 'board' | 'garment' | 'sheet-metal';
export type ConstraintPackId = 'none' | BuiltInConstraintPackId | (string & {});

export interface UpsertCustomConstraintPackPayload {
  packId: string;
  name: string;
  description?: string;
  supportedModes?: string[];
  pack: Record<string, any>;
}

export interface ConstraintPackOverrides {
  trimLeftMm?: number;
  trimRightMm?: number;
  trimTopMm?: number;
  trimBottomMm?: number;
  commonEdgeBonus?: number;
  stagnationMs?: number;
  kitBindingEnabled?: boolean;
  leadInMm?: number;
  thermalSpreadRadiusMm?: number;
  microJointMinEdgeMm?: number;
  enforceWoodGrain?: boolean;
  edgeBandingAllowanceMm?: number;
}

export interface FabricCraftRuleSettings {
  enabled: boolean;
  leftSelvedgeMm: number;
  rightSelvedgeMm: number;
  allowAuxiliaryInSelvedge: boolean;
  repeatYMm: number;
  phaseYMm: number;
  repeatXMm: number;
  phaseXMm: number;
}

export type DefectAvoidancePolicy =
  | 'HARD_FORBID'
  | 'MUST_AVOID'
  | 'ALLOW_AUXILIARY'
  | 'ALLOW_REMNANT'
  | 'PENETRABLE';

export interface DefectGradingSettings {
  enabled: boolean;
  defaultSeverity: 1 | 2 | 3 | 4;
  defaultAvoidancePolicy: DefectAvoidancePolicy;
}

export interface ConstraintPackSettingsSlice {
  constraintPackId: ConstraintPackId;
  stagnationMs: number;
  constraintPackOverrides: ConstraintPackOverrides;
  fabricCraftRule: FabricCraftRuleSettings;
  defectGrading: DefectGradingSettings;
}

export const DEFAULT_CONSTRAINT_PACK_OVERRIDES: ConstraintPackOverrides = {};

export const DEFAULT_FABRIC_CRAFT_RULE: FabricCraftRuleSettings = {
  enabled: false,
  leftSelvedgeMm: 0,
  rightSelvedgeMm: 0,
  allowAuxiliaryInSelvedge: false,
  repeatYMm: 0,
  phaseYMm: 0,
  repeatXMm: 0,
  phaseXMm: 0
};

export const DEFAULT_DEFECT_GRADING_SETTINGS: DefectGradingSettings = {
  enabled: false,
  defaultSeverity: 3,
  defaultAvoidancePolicy: 'MUST_AVOID'
};

export const CONSTRAINT_PACK_STORAGE_KEYS = {
  packId: 'cutplan.studio.constraintPackId',
  stagnationMs: 'cutplan.studio.stagnationMs',
  overrides: 'cutplan.studio.constraintPackOverrides',
  fabricCraftRule: 'cutplan.studio.fabricCraftRule',
  defectGrading: 'cutplan.studio.defectGrading'
} as const;

const VALID_PACK_IDS = new Set<string>([
  'none',
  'curtain',
  'board',
  'garment',
  'sheet-metal'
]);
const CUSTOM_PACK_ID_PATTERN = /^[a-z0-9][a-z0-9_-]{1,63}$/;

const VALID_POLICIES = new Set<DefectAvoidancePolicy>([
  'HARD_FORBID',
  'MUST_AVOID',
  'ALLOW_AUXILIARY',
  'ALLOW_REMNANT',
  'PENETRABLE'
]);

const PACK_OVERRIDE_NUM_KEYS: Array<keyof ConstraintPackOverrides> = [
  'trimLeftMm',
  'trimRightMm',
  'trimTopMm',
  'trimBottomMm',
  'commonEdgeBonus',
  'stagnationMs',
  'leadInMm',
  'thermalSpreadRadiusMm',
  'microJointMinEdgeMm',
  'edgeBandingAllowanceMm'
];

const PACK_OVERRIDE_BOOL_KEYS: Array<keyof ConstraintPackOverrides> = [
  'kitBindingEnabled',
  'enforceWoodGrain'
];

function clampNumber(raw: unknown, min: number, max: number, decimals = 1): number | null {
  if (raw === undefined || raw === null || raw === '' || typeof raw === 'boolean') return null;
  const n = Number(raw);
  if (!Number.isFinite(n)) return null;
  const factor = Math.pow(10, decimals);
  const clamped = Math.min(max, Math.max(min, n));
  const rounded = Math.round(clamped * factor) / factor;
  return Object.is(rounded, -0) ? 0 : rounded;
}

export function normalizeConstraintPackId(raw: unknown): ConstraintPackId {
  if (typeof raw !== 'string') return 'none';
  const trimmed = raw.trim().toLowerCase();
  if (VALID_PACK_IDS.has(trimmed)) {
    return trimmed as ConstraintPackId;
  }
  if (trimmed && trimmed !== 'custom' && CUSTOM_PACK_ID_PATTERN.test(trimmed)) {
    return trimmed as ConstraintPackId;
  }
  return 'none';
}

export function normalizeConstraintPackOverrides(raw: unknown): ConstraintPackOverrides {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {};
  const src = raw as Record<string, unknown>;
  const out: ConstraintPackOverrides = {};

  for (const key of PACK_OVERRIDE_NUM_KEYS) {
    const val = src[key];
    if (val === undefined || val === null || val === '') continue;
    const max = key === 'stagnationMs' ? 60000 : key === 'thermalSpreadRadiusMm' || key.startsWith('trim') || key === 'microJointMinEdgeMm' ? 500 : 100;
    const dec = key === 'stagnationMs' ? 0 : key === 'commonEdgeBonus' ? 3 : 1;
    const parsed = clampNumber(val, 0, max, dec);
    if (parsed !== null) {
      (out as Record<string, unknown>)[key] = parsed;
    }
  }
  for (const key of PACK_OVERRIDE_BOOL_KEYS) {
    if (typeof src[key] === 'boolean') {
      (out as Record<string, unknown>)[key] = src[key];
    }
  }
  return out;
}

export function normalizeFabricCraftRule(raw: unknown): FabricCraftRuleSettings {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return { ...DEFAULT_FABRIC_CRAFT_RULE };
  }
  const src = raw as Record<string, unknown>;
  return {
    enabled: Boolean(src.enabled),
    leftSelvedgeMm: clampNumber(src.leftSelvedgeMm, 0, 500, 1) ?? 0,
    rightSelvedgeMm: clampNumber(src.rightSelvedgeMm, 0, 500, 1) ?? 0,
    allowAuxiliaryInSelvedge: Boolean(src.allowAuxiliaryInSelvedge),
    repeatYMm: clampNumber(src.repeatYMm, 0, 10000, 1) ?? 0,
    phaseYMm: clampNumber(src.phaseYMm, 0, 10000, 1) ?? 0,
    repeatXMm: clampNumber(src.repeatXMm, 0, 10000, 1) ?? 0,
    phaseXMm: clampNumber(src.phaseXMm, 0, 10000, 1) ?? 0
  };
}

export function normalizeDefectGradingSettings(raw: unknown): DefectGradingSettings {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return { ...DEFAULT_DEFECT_GRADING_SETTINGS };
  }
  const src = raw as Record<string, unknown>;
  const rawSev = Math.floor(Number(src.defaultSeverity));
  const defaultSeverity: 1 | 2 | 3 | 4 =
    rawSev === 1 || rawSev === 2 || rawSev === 3 || rawSev === 4 ? rawSev : 3;
  const rawPol = typeof src.defaultAvoidancePolicy === 'string' ? src.defaultAvoidancePolicy.trim().toUpperCase() : '';
  const defaultAvoidancePolicy = VALID_POLICIES.has(rawPol as DefectAvoidancePolicy)
    ? (rawPol as DefectAvoidancePolicy)
    : DEFAULT_DEFECT_GRADING_SETTINGS.defaultAvoidancePolicy;
  return {
    enabled: Boolean(src.enabled),
    defaultSeverity,
    defaultAvoidancePolicy
  };
}

function readJsonStorage(key: string): unknown {
  try {
    const raw = localStorage.getItem(scopeTenantStorageKey(key));
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

export function loadConstraintPackSettings(): ConstraintPackSettingsSlice {
  try {
    const rawStag = localStorage.getItem(scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.stagnationMs));
    const stagnationMs = clampNumber(rawStag, 0, 60000, 0) ?? 0;
    return {
      constraintPackId: normalizeConstraintPackId(
        localStorage.getItem(scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.packId))
      ),
      stagnationMs,
      constraintPackOverrides: normalizeConstraintPackOverrides(
        readJsonStorage(CONSTRAINT_PACK_STORAGE_KEYS.overrides)
      ),
      fabricCraftRule: normalizeFabricCraftRule(
        readJsonStorage(CONSTRAINT_PACK_STORAGE_KEYS.fabricCraftRule)
      ),
      defectGrading: normalizeDefectGradingSettings(
        readJsonStorage(CONSTRAINT_PACK_STORAGE_KEYS.defectGrading)
      )
    };
  } catch {
    return {
      constraintPackId: 'none',
      stagnationMs: 0,
      constraintPackOverrides: {},
      fabricCraftRule: { ...DEFAULT_FABRIC_CRAFT_RULE },
      defectGrading: { ...DEFAULT_DEFECT_GRADING_SETTINGS }
    };
  }
}

export function sanitizeConstraintPackSettings(
  input: Partial<ConstraintPackSettingsSlice>
): ConstraintPackSettingsSlice {
  return {
    constraintPackId: normalizeConstraintPackId(input.constraintPackId),
    stagnationMs: clampNumber(input.stagnationMs, 0, 60000, 0) ?? 0,
    constraintPackOverrides: normalizeConstraintPackOverrides(input.constraintPackOverrides),
    fabricCraftRule: normalizeFabricCraftRule(input.fabricCraftRule),
    defectGrading: normalizeDefectGradingSettings(input.defectGrading)
  };
}

export function persistConstraintPackSettings(
  input: Partial<ConstraintPackSettingsSlice>
): ConstraintPackSettingsSlice {
  const sanitized = sanitizeConstraintPackSettings(input);
  try {
    localStorage.setItem(scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.packId), sanitized.constraintPackId);
    localStorage.setItem(scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.stagnationMs), String(sanitized.stagnationMs));
    localStorage.setItem(
      scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.overrides),
      JSON.stringify(sanitized.constraintPackOverrides)
    );
    localStorage.setItem(
      scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.fabricCraftRule),
      JSON.stringify(sanitized.fabricCraftRule)
    );
    localStorage.setItem(
      scopeTenantStorageKey(CONSTRAINT_PACK_STORAGE_KEYS.defectGrading),
      JSON.stringify(sanitized.defectGrading)
    );
  } catch {}
  return sanitized;
}

export function validateConstraintPackSettings(
  draft: Partial<ConstraintPackSettingsSlice>
): string | null {
  const stagMs = draft.stagnationMs ?? 0;
  if (!Number.isFinite(stagMs) || stagMs < 0 || stagMs > 60000) {
    return '极速早停停滞阈值须在 0–60000 毫秒之间（0 表示不早停）';
  }
  const ov = draft.constraintPackOverrides || {};
  const checkRange = (val: unknown, label: string, min: number, max: number): string | null => {
    if (val === undefined || val === null) return null;
    const n = Number(val);
    if (!Number.isFinite(n) || n < min || n > max) {
      return `${label}须在 ${min}–${max} 之间`;
    }
    return null;
  };
  const ovChecks = [
    checkRange(ov.trimLeftMm, '左修边宽度', 0, 500),
    checkRange(ov.trimRightMm, '右修边宽度', 0, 500),
    checkRange(ov.trimTopMm, '上修边宽度', 0, 500),
    checkRange(ov.trimBottomMm, '下修边宽度', 0, 500),
    checkRange(ov.commonEdgeBonus, '共边激励权重', 0, 100),
    checkRange(ov.stagnationMs, '契约早停阈值', 0, 60000),
    checkRange(ov.leadInMm, '激光引入线长度', 0, 100),
    checkRange(ov.thermalSpreadRadiusMm, '热分散半径', 0, 500),
    checkRange(ov.microJointMinEdgeMm, '微连接最小边长', 0, 500),
    checkRange(ov.edgeBandingAllowanceMm, '封边留量', 0, 50)
  ];
  const ovErr = ovChecks.find(Boolean);
  if (ovErr) return ovErr;

  const fr = draft.fabricCraftRule;
  if (fr) {
    const frChecks = [
      checkRange(fr.leftSelvedgeMm, '左布边禁区', 0, 500),
      checkRange(fr.rightSelvedgeMm, '右布边禁区', 0, 500),
      checkRange(fr.repeatYMm, '经向花距 Repeat Y', 0, 10000),
      checkRange(fr.phaseYMm, '经向相位 Phase Y', 0, 10000),
      checkRange(fr.repeatXMm, '纬向花距 Repeat X', 0, 10000),
      checkRange(fr.phaseXMm, '纬向相位 Phase X', 0, 10000)
    ];
    const frErr = frChecks.find(Boolean);
    if (frErr) return frErr;
  }

  const dg = draft.defectGrading;
  if (dg) {
    if (![1, 2, 3, 4].includes(Number(dg.defaultSeverity))) {
      return '默认疵点严重等级须为 1–4 级';
    }
    if (!VALID_POLICIES.has(dg.defaultAvoidancePolicy)) {
      return '默认疵点避让策略不受支持';
    }
  }
  return null;
}

/** 从后端 /api/v2/nesting/constraint-packs 同步标准与企业自定义契约包目录；离线时自动回退本地同构目录。 */
export async function fetchAndSyncConstraintPacks(): Promise<{
  ok: boolean;
  source: 'server' | 'fallback';
  descriptors: ReturnType<typeof getConstraintPackDescriptors>;
}> {
  try {
    const data = await requestJSON('/api/v2/nesting/constraint-packs');
    if (Array.isArray(data) && data.length > 0) {
      const descriptors = syncConstraintPackCatalog(data);
      return { ok: true, source: 'server', descriptors };
    }
  } catch {}
  return {
    ok: false,
    source: 'fallback',
    descriptors: getConstraintPackDescriptors()
  };
}

async function mutateConstraintPackApi(
  url: string,
  method: 'POST' | 'PUT' | 'DELETE',
  body?: unknown,
  fetchImpl: typeof fetch = globalThis.fetch
): Promise<any> {
  const headers = buildAuthHeaders(
    body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
    getAuthToken()
  );
  const res = await fetchImpl(url, {
    method,
    cache: 'no-store',
    headers,
    ...(body !== undefined ? { body: JSON.stringify(body) } : {})
  });
  let payload: any = null;
  try {
    payload = await res.json();
  } catch {
    payload = null;
  }
  if (!res.ok) {
    const msg =
      payload?.message ||
      (res.status === 403
        ? '当前账号无权维护企业自定义契约包（需计划员或管理员权限）'
        : res.status === 409
        ? '契约包标识已存在或属于只读内置标准包'
        : `请求失败（HTTP ${res.status}）`);
    throw new Error(String(msg));
  }
  return payload;
}

/** 创建企业自定义契约包并刷新目录。 */
export async function createCustomConstraintPack(
  payload: UpsertCustomConstraintPackPayload,
  fetchImpl: typeof fetch = globalThis.fetch
): Promise<any> {
  const created = await mutateConstraintPackApi(
    '/api/v2/nesting/constraint-packs',
    'POST',
    payload,
    fetchImpl
  );
  await fetchAndSyncConstraintPacks();
  return created;
}

/** 更新企业自定义契约包并刷新目录。 */
export async function updateCustomConstraintPack(
  packId: string,
  payload: UpsertCustomConstraintPackPayload,
  fetchImpl: typeof fetch = globalThis.fetch
): Promise<any> {
  const updated = await mutateConstraintPackApi(
    `/api/v2/nesting/constraint-packs/${encodeURIComponent(packId)}`,
    'PUT',
    payload,
    fetchImpl
  );
  await fetchAndSyncConstraintPacks();
  return updated;
}

/** 删除企业自定义契约包并刷新目录。 */
export async function deleteCustomConstraintPack(
  packId: string,
  fetchImpl: typeof fetch = globalThis.fetch
): Promise<any> {
  const deleted = await mutateConstraintPackApi(
    `/api/v2/nesting/constraint-packs/${encodeURIComponent(packId)}`,
    'DELETE',
    undefined,
    fetchImpl
  );
  await fetchAndSyncConstraintPacks();
  return deleted;
}

/** 结合当前选中契约包、原语覆写与极速早停阈值，计算最终下发后端的 ConstraintPack 载荷。 */
export function resolveEffectiveConstraintPack(
  settings: Partial<ConstraintPackSettingsSlice> | null | undefined
) {
  if (!settings) return null;
  const packId = normalizeConstraintPackId(settings.constraintPackId);
  const ov = normalizeConstraintPackOverrides(settings.constraintPackOverrides);
  const mergedOverrides: ConstraintPackOverrides = {
    ...ov,
    ...(ov.stagnationMs === undefined && Number(settings.stagnationMs) > 0
      ? { stagnationMs: Math.round(Number(settings.stagnationMs)) }
      : {})
  };
  return buildConstraintPackPayload(packId, mergedOverrides);
}

/** 判断用户是否对当前契约包（或全局原语）设置了偏离行业默认的覆写项。 */
export function hasPackOverrides(
  settings: Partial<ConstraintPackSettingsSlice> | null | undefined
): boolean {
  if (!settings) return false;
  const packId = normalizeConstraintPackId(settings.constraintPackId);
  const ov = normalizeConstraintPackOverrides(settings.constraintPackOverrides);
  const base = packId === 'none' ? null : (constraintPack(packId) as Record<string, unknown> | null);

  for (const key of PACK_OVERRIDE_NUM_KEYS) {
    const val = ov[key];
    if (val === undefined) continue;
    const baseVal = base ? Number(base[key] ?? 0) : 0;
    if (Math.abs(Number(val) - baseVal) > 1e-6) return true;
  }
  for (const key of PACK_OVERRIDE_BOOL_KEYS) {
    const val = ov[key];
    if (val === undefined) continue;
    const baseVal = base ? Boolean(base[key]) : false;
    if (Boolean(val) !== baseVal) return true;
  }
  if (base && Number(settings.stagnationMs) > 0 && Number(settings.stagnationMs) !== Number(base.stagnationMs)) {
    return true;
  }
  return false;
}

/** 生成“恢复当前行业默认”的设置补丁（清空原语覆写并回填行业默认早停阈值）。 */
export function buildResetPackOverridesPatch(
  packId: ConstraintPackId
): Pick<ConstraintPackSettingsSlice, 'constraintPackId' | 'constraintPackOverrides' | 'stagnationMs'> {
  const normalized = normalizeConstraintPackId(packId);
  const base = normalized === 'none' ? null : constraintPack(normalized);
  return {
    constraintPackId: normalized,
    constraintPackOverrides: {},
    stagnationMs: base ? Number(base.stagnationMs) || 0 : 0
  };
}

/** 在工艺设置切换行业契约包时，生成推荐的通用几何容差与方向联动补丁。 */
export function buildRecommendedCraftPatchForPack(packId: ConstraintPackId): Record<string, unknown> {
  const basePatch = buildResetPackOverridesPatch(packId);
  switch (basePatch.constraintPackId) {
    case 'curtain':
      return {
        ...basePatch,
        defectMarginMm: 20,
        trimStartMm: 0,
        defaultAllowRotation: false,
        defaultDirectionMode: 'FIXED',
        minRemnantWidthMm: 200,
        minRemnantLengthMm: 300
      };
    case 'board':
      return {
        ...basePatch,
        defectMarginMm: 30,
        trimStartMm: 0,
        defaultAllowRotation: false,
        defaultDirectionMode: 'FIXED',
        minRemnantWidthMm: 300,
        minRemnantLengthMm: 300
      };
    case 'garment':
      return {
        ...basePatch,
        defectMarginMm: 10,
        trimStartMm: 0,
        defaultAllowRotation: false,
        defaultDirectionMode: 'FIXED',
        minRemnantWidthMm: 100,
        minRemnantLengthMm: 100
      };
    case 'sheet-metal':
      return {
        ...basePatch,
        defectMarginMm: 5,
        trimStartMm: 0,
        defaultAllowRotation: true,
        defaultDirectionMode: 'ROTATE_90',
        minRemnantWidthMm: 200,
        minRemnantLengthMm: 300
      };
    default: {
      if (basePatch.constraintPackId !== 'none') {
        const customDef = constraintPack(basePatch.constraintPackId);
        if (customDef) {
          return {
            ...basePatch,
            defaultAllowRotation: !customDef.enforceWoodGrain,
            defaultDirectionMode: customDef.enforceWoodGrain ? 'FIXED' : 'ROTATE_90'
          };
        }
      }
      return basePatch;
    }
  }
}
