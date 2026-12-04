/**
 * 行业场景与规则目录：介绍页、场景演示页和通用操作台的行业预设共用同一份数据。
 * 状态口径：ready 生产流程可用；demo 只能预览或属近似实现；none 当前版本没有。
 */
export const STATUS = Object.freeze({ready: '已支持', demo: '演示级', none: '未支持'});

/** 通用操作台“设置 → 工艺与切刀 / 料头管理策略”中可被行业预设改写的字段，与 settings.js 的 cfg-* 对应。 */
export const PRESET_FIELDS = Object.freeze([
    {key: 'defectMargin', id: 'cfg-defect-margin', label: '疵点避让间距', unit: 'mm'},
    {key: 'trimStart', id: 'cfg-trim-start', label: '卷头修边', unit: 'mm'},
    {key: 'allowRotation', id: 'cfg-allow-rot', label: '裁片旋转', options: {0: '禁止旋转', 1: '允许 90° 旋转'}},
    {key: 'allowLongitudinal', id: 'cfg-allow-longi', label: '机台纵切', options: {0: '仅横切', 1: '支持纵切'}},
    {key: 'minRemnantWidth', id: 'cfg-min-rem-w', label: '料头最小宽', unit: 'mm'},
    {key: 'minRemnantLength', id: 'cfg-min-rem-l', label: '料头最小长', unit: 'mm'}
]);

const rule = (name, value, status, where) => ({name, value, status, where});
const scenario = (key, name, note) => ({key, name, note});

/** 4 套标准行业契约包元数据（与后端 ConstraintPack 记录 14 字段 100% 同构）。 */
export const CONSTRAINT_PACKS = Object.freeze({
    curtain: Object.freeze({
        packId: 'curtain',
        name: '窗帘 · 家纺',
        trimLeftMm: 20,
        trimRightMm: 20,
        trimTopMm: 0,
        trimBottomMm: 0,
        commonEdgeBonus: 0,
        stagnationMs: 1500,
        kitBindingEnabled: false,
        leadInMm: 0,
        thermalSpreadRadiusMm: 0,
        enforceWoodGrain: false,
        edgeBandingAllowanceMm: 0,
        microJointMinEdgeMm: 0
    }),
    board: Object.freeze({
        packId: 'board',
        name: '板材开料',
        trimLeftMm: 10,
        trimRightMm: 10,
        trimTopMm: 10,
        trimBottomMm: 10,
        commonEdgeBonus: 1.0,
        stagnationMs: 1200,
        kitBindingEnabled: true,
        leadInMm: 0,
        thermalSpreadRadiusMm: 0,
        enforceWoodGrain: true,
        edgeBandingAllowanceMm: 1.0,
        microJointMinEdgeMm: 0
    }),
    garment: Object.freeze({
        packId: 'garment',
        name: '服装唛架',
        trimLeftMm: 15,
        trimRightMm: 15,
        trimTopMm: 0,
        trimBottomMm: 0,
        commonEdgeBonus: 0,
        stagnationMs: 2000,
        kitBindingEnabled: true,
        leadInMm: 0,
        thermalSpreadRadiusMm: 0,
        enforceWoodGrain: false,
        edgeBandingAllowanceMm: 0,
        microJointMinEdgeMm: 0
    }),
    'sheet-metal': Object.freeze({
        packId: 'sheet-metal',
        name: '钣金激光',
        trimLeftMm: 5,
        trimRightMm: 5,
        trimTopMm: 5,
        trimBottomMm: 5,
        commonEdgeBonus: 2.5,
        stagnationMs: 1500,
        kitBindingEnabled: false,
        leadInMm: 3.0,
        thermalSpreadRadiusMm: 40.0,
        enforceWoodGrain: false,
        edgeBandingAllowanceMm: 0,
        microJointMinEdgeMm: 0
    })
});

const FALLBACK_CONSTRAINT_PACK_DESCRIPTORS = Object.freeze([
    Object.freeze({
        packId: 'curtain',
        name: CONSTRAINT_PACKS.curtain.name,
        description: '窗帘家纺契约包：提供左右布边修边（20mm/20mm），适配经纬双轴对花、疵点分级避让与同组倒顺毛。',
        supportedModes: Object.freeze(['CROSSCUT', 'GUILLOTINE', 'ORTHOGONAL', 'CONTOUR']),
        pack: CONSTRAINT_PACKS.curtain,
        builtIn: true
    }),
    Object.freeze({
        packId: 'board',
        name: CONSTRAINT_PACKS.board.name,
        description: '板材开料契约包：四边修边（10mm）、共边直切激励（1.0）、同单柜体成套齐套绑定、强制顺纹锁定旋转及封边留量（1.0mm）。',
        supportedModes: Object.freeze(['GUILLOTINE', 'ORTHOGONAL', 'CROSSCUT']),
        pack: CONSTRAINT_PACKS.board,
        builtIn: true
    }),
    Object.freeze({
        packId: 'garment',
        name: CONSTRAINT_PACKS.garment.name,
        description: '服装唛架契约包：左右布边修边（15mm/15mm）、同组倒顺毛方向一致性与同床成套齐套绑定。',
        supportedModes: Object.freeze(['CONTOUR']),
        pack: CONSTRAINT_PACKS.garment,
        builtIn: true
    }),
    Object.freeze({
        packId: 'sheet-metal',
        name: CONSTRAINT_PACKS['sheet-metal'].name,
        description: '钣金激光契约包：四边板边修边（5mm）、高权重共边切割激励（2.5）、引入线（3.0mm）与激光热影响分散半径（40.0mm），降低穿孔、空程与热变形。',
        supportedModes: Object.freeze(['CONTOUR', 'GUILLOTINE', 'ORTHOGONAL']),
        pack: CONSTRAINT_PACKS['sheet-metal'],
        builtIn: true
    })
]);

const roundPack01 = v => {
    const n = Number(v);
    if (!Number.isFinite(n)) return 0;
    const q = Math.max(0, Math.round(n * 10) / 10);
    return Object.is(q, -0) ? 0 : q;
};

const roundBonus = v => {
    const n = Number(v);
    if (!Number.isFinite(n)) return 0;
    const q = Math.max(0, Math.round(n * 1000) / 1000);
    return Object.is(q, -0) ? 0 : q;
};

function normalizePackRecord(raw, fallbackPack = null) {
    if (!raw || typeof raw !== 'object') return fallbackPack;
    const packId = String(raw.packId || fallbackPack?.packId || '').trim();
    if (!packId) return fallbackPack;
    const fb = fallbackPack || CONSTRAINT_PACKS[packId] || {};
    const pickNum = (val, def, fn) => {
        const has = val !== undefined && val !== null && val !== '' && typeof val !== 'boolean' && Number.isFinite(Number(val));
        return fn(has ? Number(val) : (def ?? 0));
    };
    const pickInt = (val, def) => {
        const has = val !== undefined && val !== null && val !== '' && typeof val !== 'boolean' && Number.isFinite(Number(val));
        return Math.min(60000, Math.max(0, Math.round(has ? Number(val) : (def ?? 0))));
    };
    const pickBool = (val, def) => (typeof val === 'boolean' ? val : Boolean(def));
    return Object.freeze({
        packId,
        name: String(raw.name || fb.name || packId),
        trimLeftMm: pickNum(raw.trimLeftMm, fb.trimLeftMm, roundPack01),
        trimRightMm: pickNum(raw.trimRightMm, fb.trimRightMm, roundPack01),
        trimTopMm: pickNum(raw.trimTopMm, fb.trimTopMm, roundPack01),
        trimBottomMm: pickNum(raw.trimBottomMm, fb.trimBottomMm, roundPack01),
        commonEdgeBonus: pickNum(raw.commonEdgeBonus, fb.commonEdgeBonus, roundBonus),
        stagnationMs: pickInt(raw.stagnationMs, fb.stagnationMs),
        kitBindingEnabled: pickBool(raw.kitBindingEnabled, fb.kitBindingEnabled),
        leadInMm: pickNum(raw.leadInMm, fb.leadInMm, roundPack01),
        thermalSpreadRadiusMm: pickNum(raw.thermalSpreadRadiusMm, fb.thermalSpreadRadiusMm, roundPack01),
        enforceWoodGrain: pickBool(raw.enforceWoodGrain, fb.enforceWoodGrain),
        edgeBandingAllowanceMm: pickNum(raw.edgeBandingAllowanceMm, fb.edgeBandingAllowanceMm, roundPack01),
        microJointMinEdgeMm: pickNum(raw.microJointMinEdgeMm, fb.microJointMinEdgeMm, roundPack01)
    });
}

let syncedDescriptors = FALLBACK_CONSTRAINT_PACK_DESCRIPTORS;
let syncedPacksMap = CONSTRAINT_PACKS;
let catalogVersion = 0;
const catalogListeners = new Set();

function notifyCatalogListeners() {
    catalogVersion += 1;
    for (const fn of catalogListeners) {
        try {
            fn(catalogVersion);
        } catch {}
    }
}

export function subscribeConstraintPackCatalog(listener) {
    if (typeof listener !== 'function') return () => {};
    catalogListeners.add(listener);
    return () => catalogListeners.delete(listener);
}

export function getConstraintPackCatalogVersion() {
    return catalogVersion;
}

/** 同步后端 /api/v2/nesting/constraint-packs 下发的契约包目录，非法或空条目回退本地同构兜底。 */
export function syncConstraintPackCatalog(descriptors) {
    if (!Array.isArray(descriptors) || descriptors.length === 0) {
        return getConstraintPackDescriptors();
    }
    const nextDescriptors = [];
    const nextMap = {};
    for (const item of descriptors) {
        if (!item || typeof item !== 'object') continue;
        const rawPack = item.pack && typeof item.pack === 'object' ? item.pack : item;
        const packId = String(item.packId || rawPack.packId || '').trim();
        if (!packId) continue;
        const fallbackDesc = FALLBACK_CONSTRAINT_PACK_DESCRIPTORS.find(d => d.packId === packId);
        const normalizedPack = normalizePackRecord({ ...rawPack, packId, name: rawPack.name || item.name }, fallbackDesc?.pack ?? null);
        if (!normalizedPack) continue;
        const modes = Array.isArray(item.supportedModes)
            ? Object.freeze(item.supportedModes.map(m => String(m || '').trim()).filter(Boolean))
            : (fallbackDesc?.supportedModes ?? Object.freeze([]));
        const builtIn = typeof item.builtIn === 'boolean' ? item.builtIn : Boolean(fallbackDesc);
        nextMap[packId] = normalizedPack;
        nextDescriptors.push(Object.freeze({
            packId,
            name: String(item.name || normalizedPack.name),
            description: String(item.description || fallbackDesc?.description || ''),
            supportedModes: modes,
            pack: normalizedPack,
            builtIn
        }));
    }
    if (nextDescriptors.length === 0) {
        return getConstraintPackDescriptors();
    }
    syncedDescriptors = Object.freeze(nextDescriptors);
    syncedPacksMap = Object.freeze(nextMap);
    notifyCatalogListeners();
    return syncedDescriptors;
}

export function getConstraintPackDescriptors() {
    return syncedDescriptors;
}

export function resetConstraintPackCatalog() {
    syncedDescriptors = FALLBACK_CONSTRAINT_PACK_DESCRIPTORS;
    syncedPacksMap = CONSTRAINT_PACKS;
    notifyCatalogListeners();
    return syncedDescriptors;
}

export const constraintPack = id => (id && Object.prototype.hasOwnProperty.call(syncedPacksMap, id) ? syncedPacksMap[id] : null);
export const listConstraintPacks = () => Object.values(syncedPacksMap);

/** 生成当前契约包生效的深度工艺原语摘要标签列表，供设置页与单测共用。 */
export function summarizeConstraintPackPrimitives(packOrId) {
    const pack = typeof packOrId === 'string'
        ? constraintPack(packOrId.trim())
        : (packOrId && typeof packOrId === 'object' ? packOrId : null);
    if (!pack) return [];

    const pills = [];
    if (pack.enforceWoodGrain) pills.push('顺纹锁角');
    if (Number(pack.edgeBandingAllowanceMm) > 0) pills.push(`封边 ${Number(pack.edgeBandingAllowanceMm)}mm`);
    if (Number(pack.leadInMm) > 0) pills.push(`激光引入线 ${Number(pack.leadInMm)}mm`);
    if (Number(pack.thermalSpreadRadiusMm) > 0) pills.push(`热分散半径 ${Number(pack.thermalSpreadRadiusMm)}mm`);
    if (Number(pack.microJointMinEdgeMm) > 0) pills.push(`微连接最小边 ${Number(pack.microJointMinEdgeMm)}mm`);

    const tl = Number(pack.trimLeftMm) || 0;
    const tr = Number(pack.trimRightMm) || 0;
    const tt = Number(pack.trimTopMm) || 0;
    const tb = Number(pack.trimBottomMm) || 0;
    if (tl > 0 && tl === tr && tt === 0 && tb === 0) {
        pills.push(`左右布边 ${tl}mm`);
    } else if (tl > 0 && tl === tr && tl === tt && tl === tb) {
        pills.push(`四边留边 ${tl}mm`);
    } else if (tl > 0 || tr > 0 || tt > 0 || tb > 0) {
        pills.push(`修边 L${tl}/R${tr}/T${tt}/B${tb}mm`);
    }

    if (pack.kitBindingEnabled) pills.push('成套齐套绑定');
    if (Number(pack.commonEdgeBonus) > 0) pills.push(`共边激励 ${Number(pack.commonEdgeBonus)}`);
    return pills;
}

/** 将契约包标识/对象与全量 12 个可选覆盖项规范化为后端同构 ConstraintPack；未启用且无有效覆盖时返回 null。 */
export function buildConstraintPackPayload(packOrId, overrides = {}) {
    const normalizedId = typeof packOrId === 'string' ? packOrId.trim() : '';
    const base = typeof packOrId === 'string'
        ? (normalizedId && normalizedId !== 'none' ? constraintPack(normalizedId) : null)
        : (packOrId && typeof packOrId === 'object' ? packOrId : null);

    const hasFinite = v => v !== undefined && v !== null && v !== '' && typeof v !== 'boolean' && Number.isFinite(Number(v));
    const pickNonNeg = (ov, bv) => roundPack01(hasFinite(ov) ? Number(ov) : (bv ?? 0));
    const pickBonus = (ov, bv) => roundBonus(hasFinite(ov) ? Number(ov) : (bv ?? 0));
    const pickBool = (ov, bv) => (typeof ov === 'boolean' ? ov : Boolean(bv));
    const rawStag = overrides?.stagnationMs;
    const hasOverrideStag = hasFinite(rawStag) && Number(rawStag) > 0;
    const overrideStagMs = hasOverrideStag ? Math.min(60000, Math.max(0, Math.round(Number(rawStag)))) : null;

    if (!base) {
        const customCandidate = {
            trimLeftMm: pickNonNeg(overrides?.trimLeftMm, 0),
            trimRightMm: pickNonNeg(overrides?.trimRightMm, 0),
            trimTopMm: pickNonNeg(overrides?.trimTopMm, 0),
            trimBottomMm: pickNonNeg(overrides?.trimBottomMm, 0),
            commonEdgeBonus: pickBonus(overrides?.commonEdgeBonus, 0),
            stagnationMs: overrideStagMs ?? 0,
            kitBindingEnabled: pickBool(overrides?.kitBindingEnabled, false),
            leadInMm: pickNonNeg(overrides?.leadInMm, 0),
            thermalSpreadRadiusMm: pickNonNeg(overrides?.thermalSpreadRadiusMm, 0),
            enforceWoodGrain: pickBool(overrides?.enforceWoodGrain, false),
            edgeBandingAllowanceMm: pickNonNeg(overrides?.edgeBandingAllowanceMm, 0),
            microJointMinEdgeMm: pickNonNeg(overrides?.microJointMinEdgeMm, 0)
        };
        const hasAnyActive =
            customCandidate.trimLeftMm > 0 ||
            customCandidate.trimRightMm > 0 ||
            customCandidate.trimTopMm > 0 ||
            customCandidate.trimBottomMm > 0 ||
            customCandidate.commonEdgeBonus > 0 ||
            customCandidate.stagnationMs > 0 ||
            customCandidate.kitBindingEnabled ||
            customCandidate.leadInMm > 0 ||
            customCandidate.thermalSpreadRadiusMm > 0 ||
            customCandidate.enforceWoodGrain ||
            customCandidate.edgeBandingAllowanceMm > 0 ||
            customCandidate.microJointMinEdgeMm > 0;
        if (!hasAnyActive) {
            return null;
        }
        const onlyStag =
            customCandidate.stagnationMs > 0 &&
            customCandidate.trimLeftMm === 0 &&
            customCandidate.trimRightMm === 0 &&
            customCandidate.trimTopMm === 0 &&
            customCandidate.trimBottomMm === 0 &&
            customCandidate.commonEdgeBonus === 0 &&
            !customCandidate.kitBindingEnabled &&
            customCandidate.leadInMm === 0 &&
            customCandidate.thermalSpreadRadiusMm === 0 &&
            !customCandidate.enforceWoodGrain &&
            customCandidate.edgeBandingAllowanceMm === 0 &&
            customCandidate.microJointMinEdgeMm === 0;
        return {
            packId: 'custom',
            name: onlyStag ? '自定义早停策略' : '自定义工艺契约包',
            ...customCandidate
        };
    }

    const baseStag = Math.min(60000, Math.max(0, Math.round(Number(base.stagnationMs) || 0)));
    return {
        packId: String(base.packId || 'custom'),
        name: String(base.name || base.packId || '行业契约包'),
        trimLeftMm: pickNonNeg(overrides?.trimLeftMm, base.trimLeftMm),
        trimRightMm: pickNonNeg(overrides?.trimRightMm, base.trimRightMm),
        trimTopMm: pickNonNeg(overrides?.trimTopMm, base.trimTopMm),
        trimBottomMm: pickNonNeg(overrides?.trimBottomMm, base.trimBottomMm),
        commonEdgeBonus: pickBonus(overrides?.commonEdgeBonus, base.commonEdgeBonus),
        stagnationMs: overrideStagMs !== null ? overrideStagMs : baseStag,
        kitBindingEnabled: pickBool(overrides?.kitBindingEnabled, base.kitBindingEnabled),
        leadInMm: pickNonNeg(overrides?.leadInMm, base.leadInMm),
        thermalSpreadRadiusMm: pickNonNeg(overrides?.thermalSpreadRadiusMm, base.thermalSpreadRadiusMm),
        enforceWoodGrain: pickBool(overrides?.enforceWoodGrain, base.enforceWoodGrain),
        edgeBandingAllowanceMm: pickNonNeg(overrides?.edgeBandingAllowanceMm, base.edgeBandingAllowanceMm),
        microJointMinEdgeMm: pickNonNeg(overrides?.microJointMinEdgeMm, base.microJointMinEdgeMm)
    };
}

export const SHEET_METAL = Object.freeze({
    id: 'sheet-metal',
    name: '钣金 · 激光下料',
    dimension: '二维',
    lead: '冷轧/不锈钢整板激光套料：四边板缘安全留边、激光引入线与热影响分散、鼓励共边切割降穿孔数，兼容异形轮廓与内孔。',
    cuts: ['共边激光套料', '引入线与热分散', '四边板缘留边', '异形内孔排料', '停滞极速早停'],
    rules: [
        rule('四边板缘留边', '左右上下默认各留 5 mm 夹持安全区', 'ready', '排料策略与时限 → 行业契约包'),
        rule('激光引入线补偿', '默认 3 mm 引入线避障校验，防止穿孔点碰伤相邻件与板缘', 'ready', '排料策略与时限 → 行业契约包'),
        rule('热影响区分散', '默认 40 mm 热分散半径引导路径分散排布，减少热聚集变形', 'ready', '排料策略与时限 → 行业契约包'),
        rule('共边切割激励', '高共边权重引导相邻直边贴合减少激光穿孔', 'ready', '排料策略与时限 → 行业契约包'),
        rule('90° 步进旋转', '无拉丝方向限制时允许 90°/180° 旋转套料', 'ready', '设置 → 裁切工艺与预设'),
        rule('极速早停控制', '停滞阈值内无显著利用率提升自动收工', 'ready', '排料策略与时限 → 极速早停'),
        rule('内孔与复杂轮廓', '支持带孔洞多边形净面积计算与避障', 'ready', '工作台 → DXF 纸样导入'),
        rule('蛙跳与动态穿孔时序', '已支持引入线与热分散；蛙跳路径优化未支持', 'none', '')
    ],
    presets: [{
        id: 'sheet-metal',
        name: '钣金 · 激光下料',
        values: {defectMargin: 5, trimStart: 10, allowRotation: 1, allowLongitudinal: 1, minRemnantWidth: 200, minRemnantLength: 300}
    }],
    scenarios: [
        scenario('SHEET_METAL_LASER', '钣金激光 · 带孔异形套料', '1500×2400 冷轧板四边留边，28 件带孔法兰/L形座/梯形肋板混排，开启 3mm 引入线与 40mm 热分散'),
        scenario('SHEET_METAL_COEDGE', '钣金共边 · 机箱板材下料', '1500×3000 不锈钢板 32 件机箱面板、侧板与安装条共边直刀高密排料')
    ]
});

export const INDUSTRIES = Object.freeze([
    {
        id: 'curtain', name: '窗帘 · 家纺', dimension: '二维',
        lead: '门幅宽、整幅长条多：以整幅横切为主，绕开布面疵点，剩余料头回库复用。',
        cuts: ['整幅横切', '贯通套裁', '疵点避让', '料头复用', '连续送料'],
        rules: [
            rule('整幅横切', '按需求顺序一刀切到边', 'ready', '操作台 · 场景演示「整幅横切」'),
            rule('疵点避让间距', '默认 20 mm，疵点外扩为禁入区', 'ready', '设置 → 工艺与切刀'),
            rule('裁片旋转', '默认禁止，保持经向', 'ready', '设置 → 工艺与切刀'),
            rule('机台纵切能力', '支持分条 + 断刀，也可限定仅横切', 'ready', '设置 → 工艺与切刀'),
            rule('卷头修边', '默认 0 mm', 'ready', '设置 → 工艺与切刀'),
            rule('裁片间距', '0–100 mm，成品尺寸不变', 'ready', '操作台 → 机台与工艺参数'),
            rule('料头回收门槛', '默认宽 200 × 长 300 mm', 'ready', '设置 → 料头管理策略'),
            rule('连续送料', '母卷长于工位时自动接续', 'ready', '操作台 · 场景演示「连续送料工位」'),
            rule('机床代码 / DXF 导出', '导出机床代码或 DXF 文件', 'ready', '操作台 → 工具与设置'),
            rule('对花 · 花型循环', '支持经纬双轴花距 repeatY/repeatX 与相位 phaseY/phaseX 对齐，及辅片对花容差', 'ready', '设置 → 裁切工艺与预设 → 窗帘对花、布边与疵点策略'),
            rule('布边留边与疵点分级', '契约包默认左右布边 20mm，支持 1–4 级疵点分级避让与辅片穿透策略', 'ready', '设置 → 裁切工艺与预设 → 行业场景契约包'),
            rule('任意角度斜裁 · 弧线', '当前支持 0°/90°/180° 正交裁剪，未支持斜裁与弧线', 'none', '')
        ],
        presets: [{
            id: 'curtain', name: '窗帘 · 家纺',
            values: {defectMargin: 20, trimStart: 0, allowRotation: 0, allowLongitudinal: 1, minRemnantWidth: 200, minRemnantLength: 300}
        }],
        scenarios: [
            scenario('CROSSCUT', '整幅横切', '7 件多规格定高整幅帘顺序横切到边，铺满 4500 mm 台面'),
            scenario('GUILLOTINE', '二维避疵', '左下方存在疵点禁入区，7 类 24 件大件与长条/辅件高密套裁'),
            scenario('3', '短料头复用', '在库 1.6m 短料头上混排 6 类 22 件短帘、抱枕与绑带'),
            scenario('4', '多规格套裁', '窗幔、平幔、绑带与抱枕 74 件套同幅直刀连续套裁'),
            scenario('6', '连续送料工位', '60 m 大卷 108 件套按工位接续，展示多工位连续套裁全貌')
        ]
    },
    {
        id: 'garment', name: '服装', dimension: '二维',
        lead: '裁片形状各异、多件混排：异形轮廓排料，经向固定，以实际利用率与未排数量评价。',
        cuts: ['异形轮廓排料', '多件混排', '经向固定'],
        rules: [
            rule('轮廓排料', '支持多边形与带内孔轮廓排料，自动扣除净面积', 'ready', '工作台 → DXF 导入 / 异形排料'),
            rule('布纹方向', '支持 0° 保经向、180° 对倒与同组倒顺毛一致性（grainGroupId）', 'ready', '工作台 → 裁切方向规则'),
            rule('90° 步进旋转', '支持单件配置允许 90° 旋转或自定义离散角度', 'ready', '工作台 / 建单 → 方向规则'),
            rule('多件混排', '上衣、长裤、半裙及衣身袖片高密混排与同床成套齐套绑定', 'ready', '场景演示 · 服装 / 行业场景契约包'),
            rule('刀序 · 刀补', '轮廓只是裁片边界预览', 'none', ''),
            rule('任意角度旋转 · 弧线 · 孔洞', '', 'none', ''),
            rule('对条对格', '', 'none', ''),
            rule('多材料 / 多床联合优化', '支持多料头接力与多母卷联合对比排程（多料联排）', 'ready', '工作台 → 多料联排')
        ],
        presets: [{
            id: 'garment', name: '服装（矩形裁切参数）',
            values: {defectMargin: 10, trimStart: 50, allowRotation: 0, allowLongitudinal: 1, minRemnantWidth: 100, minRemnantLength: 100}
        }],
        scenarios: [
            scenario('CONTOUR', '异形排料', 'L 形材料含禁入区，5 类 30 件 L 形/梯形/三角/凹口件紧致嵌合'),
            scenario('GARMENT_SHIRT', '上衣裁片', 'M/L 双码 36 件前后片、袖片、领片与袋布高密混排'),
            scenario('GARMENT_PANTS', '长裤裁片', 'M/L 双码 36 件前后裤片、腰头、裤袋与门襟同场套裁'),
            scenario('GARMENT_SKIRT', '半裙裁片', 'M/L 混码 28 件半裙裙片、贴袋与腰头交错密排'),
            scenario('GARMENT_FULL', '衣身袖片密排', '多尺码 45 件衣身、袖片、领片与袋布 10 秒深度压紧')
        ]
    },
    {
        id: 'board', name: '板材', dimension: '二维',
        lead: '定尺整板开料：贯通直切并输出刀序；契约包支持顺纹锁角与 1 mm 封边留量，素色板允许旋转以换取更高出材率。',
        cuts: ['贯通直切', '顺纹锁角', '封边留量', '缺陷区避让', '余料回收'],
        rules: [
            rule('贯通直切 + 刀序', '全刀直切，输出切割顺序', 'ready', '场景演示 · 板材'),
            rule('纹理方向与顺纹锁角', '木纹板禁止旋转；契约包默认开启顺纹锁角（enforceWoodGrain），支持裁片 grainLocked 锁定 0°', 'ready', '排料策略与时限 → 行业契约包'),
            rule('封边留量', '契约包默认预留 1 mm 封边余量，支持裁片级 edgeBandingMm 透传', 'ready', '排料策略与时限 → 行业契约包'),
            rule('缺陷区避让', '缺陷以禁入区外扩安全距离', 'ready', '设置 → 工艺与切刀'),
            rule('余料回收', '按最小回收尺寸划分整板余料', 'ready', '设置 → 料头管理策略'),
            rule('锯缝补偿', '以裁片间距近似；引擎按 0 刀缝计算', 'demo', '操作台 → 机台与工艺参数'),
            rule('板边四边修边', '契约包默认四边各留 10 mm 修边，亦可配置首端修边', 'ready', '排料策略与时限 → 行业契约包'),
            rule('多板联合排料 · 板材库存', '支持在库余料接力与多板/多卷联合择优排料', 'ready', '工作台 → 多料联排'),
            rule('排钻 · 标签', '', 'none', '')
        ],
        presets: [
            {id: 'board-plain', name: '板材 · 素色板',
                values: {defectMargin: 30, trimStart: 0, allowRotation: 1, allowLongitudinal: 1, minRemnantWidth: 300, minRemnantLength: 300}},
            {id: 'board-grain', name: '板材 · 木纹板',
                values: {defectMargin: 30, trimStart: 0, allowRotation: 0, allowLongitudinal: 1, minRemnantWidth: 300, minRemnantLength: 300}}
        ],
        scenarios: [
            scenario('BOARD_GRAIN', '木纹板 · 禁止旋转', '9 类 16 块全屋定制柜体板件，严格 0° 锁定木纹方向'),
            scenario('BOARD_PLAIN', '素色板 · 允许旋转', '同一批 9 类 16 块柜体板件，解锁 90° 旋转提升出板率')
        ]
    },
    {
        id: 'roll', name: '卷材 · 薄膜', dimension: '一维',
        lead: '母卷按幅宽方向切成多条：把不同订单的条宽搭配到同一母卷，尽量用满幅宽。',
        cuts: ['幅宽分条', '多订单搭切', '选组重切'],
        rules: [
            rule('母卷幅宽与左右固定切边', '光学膜示例母卷 4600 mm，左右各 100 mm', 'ready', '分切工作台 → 母卷与固定切边'),
            rule('组合宽度上下限与步长', '光学膜示例 4200–4400 mm，步长 10 mm', 'ready', '分切工作台 → 组合宽度'),
            rule('卷长 + 表面处理分组', '同卷长、同表面处理的订单才会搭切', 'ready', '分切工作台 → 分切需求'),
            rule('超产上限', '示例均为 30 卷', 'ready', '分切工作台 → 组合宽度'),
            rule('快速计算 / 精细优化', '精细优化耗时更长，不承诺全局最优', 'ready', '分切工作台 · 搭切对比'),
            rule('选组重切 · 撤销调整', '只重算勾选的组合', 'ready', '分切工作台'),
            rule('Excel 导入 / 导出', '支持标准 ERP/APS 与线下模板，导出保留输出模板', 'ready', '分切工作台'),
            rule('刀缝补偿', '条宽需已含锯缝', 'none', '')
        ],
        presets: [],
        scenarios: [
            scenario('film', '光学膜', '10 组规格 168 卷、同卷长 6000m 幅宽混搭合卷分切'),
            scenario('film-real-1', '真实示例 1', '50 条宽幅卷材订单（宽 730–1480 mm，卷长 1350 m，共 3,111 卷）大批量合卷搭切'),
            scenario('film-real-2', '真实示例 2', '17 条宽幅卷材订单（宽 860–1480 mm，卷长 1350 m，共 591 卷）中批量合卷搭切'),
            scenario('film-real-3', '真实示例 3', '85 条多规格卷材订单（宽 740–1480 mm，卷长 1350 m，共 2,501 卷）高复杂度合单搭切'),
            scenario('curtain', '卷帘面料', '9 类规格 196 卷涂层面料开条，条宽跨度大组合搭切'),
            scenario('board', '板条开条', '9 类规格 210 条 1220 × 2440 整板开条，锯缝已含在条宽内')
        ]
    },
    SHEET_METAL
]);

/** 切割能力总览：engines 为 /api/v2/nesting/engines 中的引擎标识；demo 为场景演示键，link 为一维页面。 */
export const CAPABILITIES = Object.freeze([
    {id: 'crosscut', dimension: '二维', name: '整幅横切', status: 'ready', engines: ['crosscut'], demo: 'CROSSCUT',
        text: '按需求顺序沿整幅一刀切到边，需求宽度等于材料宽度。'},
    {id: 'guillotine', dimension: '二维', name: '矩形贯通套裁', status: 'ready', engines: ['cutkernel-guillotine', 'javaguillotine', 'packingsolver'], demo: '4',
        text: '多规格矩形混排，全刀直切并输出刀序，可逐件限定是否允许旋转 90°。'},
    {id: 'defect', dimension: '二维', name: '疵点 / 缺陷区避让', status: 'ready', engines: [], demo: 'GUILLOTINE',
        text: '疵点按安全距离外扩为禁入区，裁片不压疵，其余面积尽量排满。'},
    {id: 'remnant', dimension: '二维', name: '料头复用与余料回收', status: 'ready', engines: [], demo: '3',
        text: '先用在库短料头套裁，剩余面积按最小回收尺寸划分为候选余料。'},
    {id: 'continuous', dimension: '二维', name: '连续送料', status: 'ready', engines: [], demo: '6',
        text: '母卷长于工位时按工位接续，报工后推进到下一工位。'},
    {id: 'contour', dimension: '二维', name: '异形轮廓排料', status: 'ready', engines: ['cutkernel-irregular', 'deepnest', 'packingsolver-irregular'], demo: 'GARMENT_FULL',
        text: '简单多边形与 90° 步进旋转；输出裁片边界，尚无刀序刀补，也不划分余料。'},
    {id: 'linear', dimension: '一维', name: '幅宽分条搭切', status: 'ready', engines: [], link: '/linear-demo.html',
        text: '把不同订单的条宽组合到同一母卷，受组合宽度上下限与固定切边约束，减少母卷用量。'},
    {id: 'profile', dimension: '一维', name: '快速计算 / 精细优化', status: 'ready', engines: [], link: '/linear-demo.html',
        text: '快速通常数秒内出方案，精细优化搜索更久；两者都不承诺全局最优。'},
    {id: 'recut', dimension: '一维', name: '选组重切与 Excel 导出', status: 'ready', engines: [], link: '/linear.html',
        text: '只重算勾选的组合，可撤销；方案导出 Excel 并保留标准输出模板。'}
]);

export const industry = id => INDUSTRIES.find(item => item.id === id) ?? null;

/** 二维场景键所属的行业；一维演示场景不在场景演示页中。 */
export const industryOfScenario = key => INDUSTRIES.find(item => item.dimension === '二维' && item.scenarios.some(s => s.key === String(key))) ?? null;

export const presets = () => INDUSTRIES.flatMap(item => item.presets.map(preset => ({...preset, industry: item.id})));

/** 当前设置值与哪个行业预设完全一致；都不一致返回空串（自定义）。 */
export function matchPreset(values) {
    const same = preset => PRESET_FIELDS.every(({key}) => Number(values?.[key]) === preset.values[key]);
    return presets().find(same)?.id ?? '';
}

/** 预设值的可读摘要，用于设置面板与介绍页：“疵点避让间距 20 mm · 禁止旋转 …”。 */
export function describePreset(values) {
    return PRESET_FIELDS.map(({key, label, unit, options}) => ({label, text: options ? options[values[key]] : `${values[key]} ${unit}`}));
}

const MODES = {GUILLOTINE: '矩形贯通切割', ORTHOGONAL: '非通切正交切割', CROSSCUT: '整幅横切', CONTOUR: '轮廓排料'};

/** 当前标准输入里实际用到的规则，场景演示页据此列出“本场景用到了什么规则”。 */
export function scenarioRules(problem) {
    const {material, parts, process} = problem;
    const exclusions = material.exclusions?.length ?? 0, rotating = parts.filter(part => part.allowRotation).length;
    const rows = [
        ['排料方式', MODES[process.mode] ?? process.mode],
        ['材料', `${material.shape.width} × ${material.shape.height} mm · ${process.feedMode === 'CONTINUOUS' ? '连续送料' : '整块材料'}${material.continuesAfterRegion ? '，末端接续' : ''}`],
        ['裁片旋转', !rotating ? '全部禁止旋转' : rotating === parts.length ? '全部允许 90° 旋转' : `${rotating} / ${parts.length} 种允许 90° 旋转`],
        ['禁入区', exclusions ? `${exclusions} 处（疵点 / 缺陷）` : '无']
    ];
    if (process.mode !== 'CONTOUR') {
        rows.push(['入口修边', `${process.trimStart} mm`], ['最小回收', `${process.minReusableWidth} × ${process.minReusableHeight} mm`]);
    }
    return rows.map(([name, value]) => ({name, value}));
}
