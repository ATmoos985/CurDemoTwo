#!/usr/bin/env node
// 自主可控 C++20 二维异形轮廓内核 (cutkernel-irregular) vs packingsolver-irregular vs deepnest 自动对打裁判脚本。
// 覆盖 6 个必测场景：contour14、contour200、contour-holes-16、contour-mixed-40、garment-strip-24、contour-dirty-dxf。
import { parseArgs } from 'node:util';
import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { netShapeArea, polygonWithHoles as polygon, problem } from './problems.mjs';

export const DEFAULT_BASE = 'http://127.0.0.1:18396';
export const DEFAULT_MARGIN_PP = 0.67;
export const ENGINES = ['cutkernel-irregular', 'packingsolver-irregular', 'deepnest'];

export const COMPARE_SETS = {
    irregular: [
        'contour14',
        'contour200',
        'contour-holes-16',
        'contour-mixed-40',
        'garment-strip-24',
        'contour-dirty-dxf'
    ],
    basic: [
        'contour14',
        'contour200',
        'contour-holes-16',
        'contour-mixed-40'
    ],
    strip: ['garment-strip-24'],
    dirty: ['contour-dirty-dxf']
};

const CASE_ALIASES = {
    'contour-highvert-120': 'contour-dirty-dxf'
};

export const USAGE = `用法：node benchmark/cutkernel-irregular-compare.mjs [选项]
  自动对打 cutkernel-irregular、packingsolver-irregular 与 deepnest，校验齐套、版长、利用率与复杂几何容错。

  --base <URL>         目标服务地址（默认 ${DEFAULT_BASE}，严禁使用 8080 预览实例做污染测试）
  --set <题集>         ${Object.keys(COMPARE_SETS).join('、')}（默认 irregular）
  --problems <列表>    逗号分隔的用例名，覆盖 --set（支持 contour-highvert-120 作为 contour-dirty-dxf 别名）
  --auth               启用企业认证登录
  --username <用户>    登录用户名（默认 CUTDEMO_BENCH_USER 或 admin）
  --password <密码>    登录密码（默认 CUTDEMO_BENCH_PASS 或 admin123）
  --token <令牌>       直接传入 Bearer Token（默认读取 CUTDEMO_BENCH_TOKEN）
  -h, --help           显示本说明

内置 6 大必测场景：
  1. contour14          5s，凹板避疵 14 件：校验 14/14 齐套、usedLength <= 1500mm、利用率 >= 82.24%
  2. contour200         10s，200 件高密压测：校验面积利用率 >= packingsolver-irregular - 0.67 pp 且 >= 94.00%
  3. contour-holes-16   6s，带内孔 16 件：校验 16/16 齐套、usedLength <= 1700mm（自动标识 packingsolver-irregular 不支持内孔）
  4. contour-mixed-40   6s，L+T+三角+矩形 40 件避疵：校验 40/40 齐套、usedLength <= 2600mm
  5. garment-strip-24   8s，经 /api/v2/optimization-jobs (marker-shortening v2, maxTrials=7) 测服装 10 边形 24 件缩长：
                        校验 24/24 齐套且 markerAreaUtilization >= 82.00%
  6. contour-dirty-dxf  4s，复杂高顶点数（HTTP 120 顶点含共线冗余+密集锯齿，12 件排 1800x2400；若本机存在
                        data/solver/cutkernel_irregular.exe 非桩实现，附跑 CLI 256 顶点微自交脏环烟测）

退出码：0 全部裁判规则达标；1 存在求解失败、降级或指标未达标项；2 参数错误或服务不可访问。`;

export class CompareAbort extends Error {}

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, '..');
const TERMINAL_JOB_STATES = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT']);
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const round = (value, digits = 2) => Math.round(value * 10 ** digits) / 10 ** digits;
const clone = value => JSON.parse(JSON.stringify(value));

function rectangle(width, height) {
    return { type: 'RECTANGLE', width, height };
}

function normalizePolygonToOrigin(rawPoints) {
    const minX = Math.min(...rawPoints.map(p => p.x));
    const minY = Math.min(...rawPoints.map(p => p.y));
    const shifted = rawPoints.map(p => ({
        x: round(p.x - minX, 1),
        y: round(p.y - minY, 1)
    }));
    // 消除因 0.1mm 量化带来的首尾或连续重合点（保留非零长度共线冗余点）
    const deduped = [];
    for (const pt of shifted) {
        const prev = deduped[deduped.length - 1];
        if (!prev || Math.abs(prev.x - pt.x) > 1e-6 || Math.abs(prev.y - pt.y) > 1e-6) {
            deduped.push(pt);
        }
    }
    if (deduped.length > 1) {
        const first = deduped[0];
        const last = deduped[deduped.length - 1];
        if (Math.abs(first.x - last.x) <= 1e-6 && Math.abs(first.y - last.y) <= 1e-6) {
            deduped.pop();
        }
    }
    return polygon(deduped);
}

/**
 * 构造 120 顶点复杂异形件（星形锯齿基座 + 同向共线冗余点），严格满足 Java PolygonGeometry 128 顶点与简单环门禁，
 * 同时触发 C++ 内核 >64 顶点保守外包络简化与共线清理路径。
 */
export function buildHighVert120Shape() {
    // 基于严格递增极角（100 个锯齿顶点）并在水平底边插入 20 个严格单调共线冗余点，总共精确 120 顶点
    const collinearCount = 20;
    const arcVertices = 100;
    const cx = 180;
    const cy = 175;
    const pts = [];
    // 底边从 (60, 20) 到 (300, 20) 严格向右，插入 20 个共线冗余点（含起终点共 22 点）
    pts.push({ x: 60, y: 20 });
    for (let k = 1; k <= collinearCount; k++) {
        pts.push({ x: 60 + k * 10, y: 20 });
    }
    pts.push({ x: 300, y: 20 });

    // 其余 98 个顶点按角度从 atan2(20-cy, 300-cx) 到 atan2(20-cy, 60-cx) + 2*PI 严格逆时针单调扫过
    const startAngle = Math.atan2(20 - cy, 300 - cx);
    const endAngle = Math.atan2(20 - cy, 60 - cx) + 2 * Math.PI;
    const middleCount = arcVertices - 2; // 98 个点，总计 22 + 98 = 120 顶点
    for (let i = 1; i <= middleCount; i++) {
        const frac = i / (middleCount + 1);
        const theta = startAngle + (endAngle - startAngle) * frac;
        const r = (i % 2 === 0 ? 155 : 122) + 18 * Math.sin(3 * theta);
        const x = round(cx + r * Math.cos(theta), 1);
        const y = round(cy + r * Math.sin(theta), 1);
        pts.push({ x, y });
    }
    return normalizePolygonToOrigin(pts);
}

/**
 * 构造 256 顶点含共线冗余与微自交毛刺的脏 DXF 多边形（供直连 cutkernel_irregular.exe CLI 烟测用）。
 */
export function buildDirtyDxf256Outer() {
    const cx = 180;
    const cy = 175;
    const pts = [];
    const collinearCount = 24;
    pts.push({ x: 60, y: 20 });
    for (let k = 1; k <= collinearCount; k++) {
        pts.push({ x: round(60 + (240 * k) / (collinearCount + 1), 2), y: 20 });
    }
    pts.push({ x: 300, y: 20 });

    const startAngle = Math.atan2(20 - cy, 300 - cx);
    const endAngle = Math.atan2(20 - cy, 60 - cx) + 2 * Math.PI;
    const remaining = 256 - pts.length; // 230
    for (let i = 1; i <= remaining; i++) {
        const frac = i / (remaining + 1);
        let theta = startAngle + (endAngle - startAngle) * frac;
        // 故意在两处引入微交叉锯齿毛刺，检验 C++ Clipper2 保守自愈能力
        if (i === 60 || i === 150) {
            theta += 0.035;
        } else if (i === 61 || i === 151) {
            theta -= 0.035;
        }
        const r = (i % 2 === 0 ? 158 : 124) + 16 * Math.sin(3 * theta);
        pts.push({
            x: round(cx + r * Math.cos(theta), 2),
            y: round(cy + r * Math.sin(theta), 2)
        });
    }
    const minX = Math.min(...pts.map(p => p.x));
    const minY = Math.min(...pts.map(p => p.y));
    return pts.map(p => ({ x: round(p.x - minX, 2), y: round(p.y - minY, 2) }));
}

function buildContourMixed40Body() {
    const lShape = polygon([
        { x: 0, y: 0 }, { x: 500, y: 0 }, { x: 500, y: 200 },
        { x: 200, y: 200 }, { x: 200, y: 500 }, { x: 0, y: 500 }
    ]);
    const tShape = polygon([
        { x: 0, y: 0 }, { x: 480, y: 0 }, { x: 480, y: 160 }, { x: 320, y: 160 },
        { x: 320, y: 420 }, { x: 160, y: 420 }, { x: 160, y: 160 }, { x: 0, y: 160 }
    ]);
    const triShape = polygon([{ x: 0, y: 0 }, { x: 400, y: 0 }, { x: 0, y: 400 }]);
    const rectShape = rectangle(300, 360);

    return {
        schemaVersion: '1',
        unit: 'mm',
        engine: 'auto',
        timeLimitSeconds: 6,
        material: {
            id: 'CONTOUR-MIXED-40',
            shape: rectangle(2200, 3200),
            continuesAfterRegion: false,
            exclusions: [
                { id: 1, x: 650, y: 700, shape: rectangle(120, 100), clearance: 10 },
                { id: 2, x: 1500, y: 1400, shape: rectangle(100, 120), clearance: 10 }
            ]
        },
        parts: [
            { id: 1, name: 'L形件', shape: lShape, quantity: 10, allowRotation: true },
            { id: 2, name: 'T形件', shape: tShape, quantity: 10, allowRotation: true },
            { id: 3, name: '三角件', shape: triShape, quantity: 10, allowRotation: true },
            { id: 4, name: '矩形件', shape: rectShape, quantity: 10, allowRotation: true }
        ],
        process: {
            mode: 'CONTOUR',
            feedMode: 'SHEET',
            startCorner: 'left-top',
            firstStageOrientation: 'none',
            trimStart: 0,
            minReusableWidth: 0,
            minReusableHeight: 0,
            kerf: 0,
            objective: 'MAXIMIZE_PIECE_AREA',
            pieceGap: 0
        }
    };
}

function buildGarmentStrip24Body() {
    // 两类经典服装 10 边形裁片（前衣身 10 边形 × 12 + 插肩袖 10 边形 × 12 = 24 件）
    const bodice10 = polygon([
        { x: 0, y: 60 }, { x: 140, y: 0 }, { x: 460, y: 0 }, { x: 600, y: 60 },
        { x: 600, y: 200 }, { x: 500, y: 220 }, { x: 500, y: 360 }, { x: 100, y: 360 },
        { x: 100, y: 220 }, { x: 0, y: 200 }
    ]);
    const sleeve10 = polygon([
        { x: 0, y: 110 }, { x: 90, y: 30 }, { x: 200, y: 0 }, { x: 300, y: 0 },
        { x: 410, y: 30 }, { x: 500, y: 110 }, { x: 440, y: 280 }, { x: 280, y: 260 },
        { x: 220, y: 260 }, { x: 60, y: 280 }
    ]);

    return {
        schemaVersion: '2.0',
        problemType: 'NESTING_2D',
        clientRequestId: 'bench-garment-strip-24',
        allowFallback: false,
        requireComplete: true,
        strategy: {
            id: 'marker-shortening',
            version: '2',
            maxTrials: 7
        },
        problem: {
            schemaVersion: '1',
            unit: 'mm',
            engine: 'auto',
            timeLimitSeconds: 8,
            material: {
                id: 'GARMENT-STRIP-24',
                shape: rectangle(1600, 3600),
                continuesAfterRegion: false,
                exclusions: []
            },
            parts: [
                { id: 1, name: '服装衣身10边形', shape: bodice10, quantity: 12, allowRotation: true },
                { id: 2, name: '服装袖片10边形', shape: sleeve10, quantity: 12, allowRotation: true }
            ],
            process: {
                mode: 'CONTOUR',
                feedMode: 'SHEET',
                startCorner: 'left-top',
                firstStageOrientation: 'none',
                trimStart: 0,
                minReusableWidth: 0,
                minReusableHeight: 0,
                kerf: 0,
                objective: 'MAXIMIZE_PIECE_AREA',
                pieceGap: 0
            }
        }
    };
}

function buildContourDirtyDxfBody() {
    const complex120 = buildHighVert120Shape();
    return {
        schemaVersion: '1',
        unit: 'mm',
        engine: 'auto',
        timeLimitSeconds: 4,
        material: {
            id: 'DIRTY-DXF-120',
            shape: rectangle(1800, 2400),
            continuesAfterRegion: false,
            exclusions: []
        },
        parts: [
            { id: 1, name: '高顶点锯齿共线异形件', shape: complex120, quantity: 12, allowRotation: true }
        ],
        process: {
            mode: 'CONTOUR',
            feedMode: 'SHEET',
            startCorner: 'left-top',
            firstStageOrientation: 'none',
            trimStart: 0,
            minReusableWidth: 0,
            minReusableHeight: 0,
            kerf: 0,
            objective: 'MAXIMIZE_PIECE_AREA',
            pieceGap: 0
        }
    };
}

export function canonicalCaseName(name) {
    return CASE_ALIASES[name] ?? name;
}

export function buildCase(rawName) {
    const name = canonicalCaseName(rawName);
    switch (name) {
        case 'contour14': {
            const body = clone(problem('contour14').body);
            body.timeLimitSeconds = 5;
            return {
                name,
                kind: 'nesting',
                title: '凹板避疵 14 件（5s）',
                timeLimitSeconds: 5,
                hasHoles: false,
                body
            };
        }
        case 'contour200': {
            const body = clone(problem('contour200').body);
            body.timeLimitSeconds = 10;
            return {
                name,
                kind: 'nesting',
                title: '200 件高密压测（10s）',
                timeLimitSeconds: 10,
                hasHoles: false,
                body
            };
        }
        case 'contour-holes-16': {
            const body = clone(problem('contour-holes-16').body);
            body.timeLimitSeconds = 6;
            return {
                name,
                kind: 'nesting',
                title: '带内孔 16 件（6s）',
                timeLimitSeconds: 6,
                hasHoles: true,
                body
            };
        }
        case 'contour-mixed-40': {
            return {
                name,
                kind: 'nesting',
                title: 'L+T+三角+矩形 40 件避疵（6s）',
                timeLimitSeconds: 6,
                hasHoles: false,
                body: buildContourMixed40Body()
            };
        }
        case 'garment-strip-24': {
            return {
                name,
                kind: 'optimization-job',
                title: '服装 10 边形 24 件唛架缩长（8s）',
                timeLimitSeconds: 8,
                hasHoles: false,
                body: buildGarmentStrip24Body()
            };
        }
        case 'contour-dirty-dxf': {
            return {
                name,
                kind: 'nesting',
                title: '高顶点锯齿共线件 12 件（4s）',
                timeLimitSeconds: 4,
                hasHoles: false,
                body: buildContourDirtyDxfBody()
            };
        }
        default:
            throw new CompareAbort(`未知异形对打用例：${rawName}；可用：${COMPARE_SETS.irregular.join(', ')}`);
    }
}

export function parseCompareArgs(argv = process.argv.slice(2)) {
    let parsed;
    try {
        parsed = parseArgs({
            args: argv,
            allowPositionals: false,
            options: {
                base: { type: 'string' },
                set: { type: 'string' },
                problems: { type: 'string' },
                auth: { type: 'boolean' },
                username: { type: 'string' },
                password: { type: 'string' },
                token: { type: 'string' },
                help: { type: 'boolean', short: 'h' }
            }
        });
    } catch (error) {
        throw new CompareAbort(`${error.message}\n\n${USAGE}`);
    }

    const { values } = parsed;
    if (values.help) {
        return { help: true };
    }

    const rawBase = values.base ?? DEFAULT_BASE;
    let base;
    try {
        const u = new URL(rawBase);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') {
            throw new Error('protocol');
        }
        base = rawBase.replace(/\/+$/, '');
    } catch {
        throw new CompareAbort(`--base 须为合法的 http:// 或 https:// 地址：${rawBase}`);
    }

    const set = values.problems ? null : (values.set ?? 'irregular');
    if (set && !COMPARE_SETS[set]) {
        throw new CompareAbort(`未知题集 ${set}；可用：${Object.keys(COMPARE_SETS).join('、')}`);
    }
    const caseNames = values.problems
        ? values.problems.split(',').map(s => s.trim()).filter(Boolean)
        : COMPARE_SETS[set];
    if (caseNames.length === 0) {
        throw new CompareAbort('至少需指定一个对打用例');
    }

    const token = values.token ?? process.env.CUTDEMO_BENCH_TOKEN ?? null;
    return {
        help: false,
        base,
        set,
        caseNames,
        auth: Boolean(values.auth || token),
        username: values.username ?? process.env.CUTDEMO_BENCH_USER ?? 'admin',
        password: values.password ?? process.env.CUTDEMO_BENCH_PASS ?? 'admin123',
        token
    };
}

function buildAuthHeaders(token) {
    if (!token) return {};
    const raw = String(token).trim().replace(/^Bearer\s+/i, '');
    return raw ? { authorization: `Bearer ${raw}` } : {};
}

async function fetchJson(base, apiPath, token, init = {}, timeoutMs = 15_000) {
    const headers = { ...buildAuthHeaders(token), ...(init.headers ?? {}) };
    const response = await fetch(`${base}${apiPath}`, {
        ...init,
        headers,
        signal: AbortSignal.timeout(timeoutMs)
    });
    const text = await response.text();
    let data = null;
    try {
        data = text ? JSON.parse(text) : null;
    } catch {
        data = { status: 'NON_JSON', message: text.slice(0, 200) };
    }
    return { http: response.status, ok: response.ok, data };
}

async function resolveAuthToken(options) {
    if (options.token) {
        return String(options.token).trim().replace(/^Bearer\s+/i, '');
    }
    if (!options.auth) {
        const me = await fetchJson(options.base, '/api/v2/auth/me', null);
        if (me.ok && me.data?.enabled && !me.data?.authenticated) {
            throw new CompareAbort(`${options.base} 已开启企业认证，请传入 --auth 或 --token`);
        }
        return null;
    }
    const loginRes = await fetchJson(options.base, '/api/v2/auth/login', null, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ username: options.username, password: options.password })
    });
    if (!loginRes.ok || !loginRes.data?.token) {
        throw new CompareAbort(`登录 ${options.base} 失败：HTTP ${loginRes.http} ${loginRes.data?.message ?? ''}`);
    }
    return loginRes.data.token;
}

export function computePlacedAreaMm2(problemBody, response) {
    const placements = Array.isArray(response?.placements) ? response.placements : [];
    if (placements.length > 0) {
        let sum = 0;
        for (const p of placements) {
            if (p?.shape) {
                sum += netShapeArea(p.shape);
            }
        }
        if (sum > 0) return sum;
    }
    return Number.isFinite(response?.metrics?.pieceAreaMm2) ? response.metrics.pieceAreaMm2 : 0;
}

export function computeUsedLengthMm(placements) {
    if (!Array.isArray(placements) || placements.length === 0) return null;
    let maxY = 0;
    for (const p of placements) {
        const yEnd = (Number(p?.y) || 0) + (Number(p?.shape?.height) || 0);
        if (yEnd > maxY) maxY = yEnd;
    }
    return round(maxY, 1);
}

export function measureSolve(testCase, requestedEngine, http, response, wallMs) {
    const nestingBody = testCase.kind === 'optimization-job' ? testCase.body.problem : testCase.body;
    const matAreaMm2 = netShapeArea(nestingBody.material.shape);
    const requested = nestingBody.parts.reduce((sum, p) => sum + p.quantity, 0);
    const placements = Array.isArray(response?.placements) ? response.placements : [];
    const placed = placements.length;
    const placedAreaMm2 = computePlacedAreaMm2(nestingBody, response);
    const utilizationPct = matAreaMm2 > 0 && placed > 0
        ? round((placedAreaMm2 / matAreaMm2) * 100, 2)
        : null;
    const usedLengthMm = computeUsedLengthMm(placements);
    const validationStatus = response?.validationStatus ?? response?.status ?? `HTTP_${http}`;
    const actualEngine = response?.engine ?? null;
    const fallbackReason = response?.fallbackReason ?? null;
    const elapsedMs = response?.elapsedMs ?? wallMs;

    const isUnsupportedResponse = http === 422 || response?.status === 'UNSUPPORTED' || validationStatus === 'UNSUPPORTED';
    const isHolesUnsupportedRedirect = testCase.hasHoles
        && requestedEngine === 'packingsolver-irregular'
        && (isUnsupportedResponse || Boolean(fallbackReason) || (actualEngine && actualEngine !== 'packingsolver-irregular'));

    const unsupported = isUnsupportedResponse || isHolesUnsupportedRedirect;
    const feasible = !unsupported && http === 200 && response?.status === 'FEASIBLE';
    const degraded = Boolean(fallbackReason) || (actualEngine != null && actualEngine !== requestedEngine);

    return {
        caseName: testCase.name,
        kind: testCase.kind,
        hasHoles: testCase.hasHoles,
        requestedEngine,
        actualEngine,
        http,
        status: response?.status ?? null,
        validationStatus: unsupported ? 'UNSUPPORTED' : validationStatus,
        fallbackReason,
        unsupported,
        feasible,
        degraded,
        requested,
        placed,
        usedLengthMm,
        placedAreaMm2: round(placedAreaMm2, 1),
        matAreaMm2: round(matAreaMm2, 1),
        utilizationPct,
        markerAreaUtilization: null,
        elapsedMs,
        wallMs,
        message: response?.message ?? null
    };
}

export function measureMarkerJob(testCase, requestedEngine, http, outcome, wallMs) {
    const nestingBody = testCase.body.problem;
    const requested = nestingBody.parts.reduce((sum, p) => sum + p.quantity, 0);
    const job = outcome?.job ?? null;
    const result = outcome?.result ?? null;
    const layout = result?.layout ?? null;
    const placements = Array.isArray(layout?.placements) ? layout.placements : [];
    const placed = placements.length;
    const metricsList = Array.isArray(result?.metrics) ? result.metrics : [];
    const markerMetric = metricsList.find(m => m.name === 'markerAreaUtilization');
    const occupiedLengthMm = Number.isFinite(result?.marker?.occupiedLengthMm)
        ? round(result.marker.occupiedLengthMm, 1)
        : computeUsedLengthMm(placements);
    const placedAreaMm2 = computePlacedAreaMm2(nestingBody, layout);
    const matWidth = nestingBody.material.shape.width;
    const markerAreaUtilization = Number.isFinite(markerMetric?.value)
        ? round(markerMetric.value, 2)
        : (occupiedLengthMm > 0 && placed === requested
            ? round((placedAreaMm2 / (matWidth * occupiedLengthMm)) * 100, 2)
            : null);

    let elapsedMs = null;
    if (job?.startedAt && job?.finishedAt) {
        const diff = Date.parse(job.finishedAt) - Date.parse(job.startedAt);
        if (Number.isFinite(diff) && diff >= 0) elapsedMs = Math.round(diff);
    }
    if (elapsedMs == null) elapsedMs = layout?.elapsedMs ?? wallMs;

    const validationStatus = result?.validationStatus ?? job?.state ?? `HTTP_${http}`;
    const actualEngine = layout?.engine ?? null;
    const fallbackReason = layout?.fallbackReason ?? null;
    const unsupported = http === 422 || layout?.status === 'UNSUPPORTED' || job?.code === 'UNSUPPORTED_CONSTRAINT';
    const feasible = !unsupported
        && (http === 200 || http === 202)
        && job?.state === 'SUCCEEDED'
        && result?.validationStatus === 'PASSED'
        && layout?.status === 'FEASIBLE';
    const degraded = Boolean(fallbackReason)
        || (actualEngine != null && actualEngine !== requestedEngine && actualEngine !== 'marker-compactor');

    return {
        caseName: testCase.name,
        kind: testCase.kind,
        hasHoles: testCase.hasHoles,
        requestedEngine,
        actualEngine,
        http,
        status: layout?.status ?? job?.state ?? null,
        validationStatus: unsupported ? 'UNSUPPORTED' : validationStatus,
        fallbackReason,
        unsupported,
        feasible,
        degraded,
        requested,
        placed,
        usedLengthMm: occupiedLengthMm,
        placedAreaMm2: round(placedAreaMm2, 1),
        matAreaMm2: round(netShapeArea(nestingBody.material.shape), 1),
        utilizationPct: markerAreaUtilization,
        markerAreaUtilization,
        elapsedMs,
        wallMs,
        message: job?.message ?? layout?.message ?? null
    };
}

export function buildDirtyCliRequest(timeLimitMs = 3000) {
    const dirtyOuter = buildDirtyDxf256Outer();
    const xs = dirtyOuter.map(p => p.x);
    const ys = dirtyOuter.map(p => p.y);
    const width = round(Math.max(...xs), 2);
    const height = round(Math.max(...ys), 2);
    // 计算大致面积（粗略估值，实际由 C++ 内核 Clipper2 Union 自愈后重算）
    let area = 0;
    for (let i = 0; i < dirtyOuter.length; i++) {
        const a = dirtyOuter[i];
        const b = dirtyOuter[(i + 1) % dirtyOuter.length];
        area += a.x * b.y - b.x * a.y;
    }
    return {
        schemaVersion: '1',
        mode: 'KNAPSACK',
        timeLimitMs,
        materialWidth: 1800,
        materialHeight: 2400,
        materialOuter: [
            { x: 0, y: 0 },
            { x: 1800, y: 0 },
            { x: 1800, y: 2400 },
            { x: 0, y: 2400 }
        ],
        materialHoles: [],
        pieceGap: 0,
        kerf: 0,
        preferRight: false,
        preferBottom: false,
        exclusions: [],
        itemTypes: [
            {
                typeId: 1,
                qty: 12,
                netArea: Math.abs(area) / 2,
                minX: 0,
                maxX: 1800,
                useExplicitHardDefects: false,
                hardDefectIds: [],
                patternMatchX: false,
                patternMatchY: false,
                patternPeriodX: 0,
                patternPeriodY: 0,
                patternPhaseX: 0,
                patternPhaseY: 0,
                patternTolerance: 1.0,
                orientations: [0, 90, 180, 270].map(angleDeg => ({
                    angleDeg,
                    width: angleDeg % 180 === 0 ? width : height,
                    height: angleDeg % 180 === 0 ? height : width,
                    outer: dirtyOuter,
                    holes: [],
                    anchorX: 0,
                    anchorY: 0
                }))
            }
        ]
    };
}

function runOptionalDirtyCliSmoke() {
    const exeName = process.platform === 'win32' ? 'cutkernel_irregular.exe' : 'cutkernel_irregular';
    const candidates = [
        process.env.CUTKERNEL_IRREGULAR_PATH,
        path.join(REPO_ROOT, 'data', 'solver', exeName)
    ].filter(Boolean);
    const exePath = candidates.find(p => existsSync(p));
    if (!exePath) {
        return { executed: false, skippedReason: '未找到本地 cutkernel_irregular 可执行文件' };
    }

    const req = buildDirtyCliRequest(3000);
    const started = performance.now();
    const proc = spawnSync(exePath, [], {
        input: JSON.stringify(req),
        encoding: 'utf8',
        timeout: 15_000,
        maxBuffer: 16 * 1024 * 1024
    });
    const wallMs = Math.round(performance.now() - started);
    if (proc.error) {
        return { executed: true, passed: false, exePath, wallMs, message: proc.error.message };
    }
    let parsed;
    try {
        parsed = JSON.parse(proc.stdout || '{}');
    } catch {
        return {
            executed: true,
            passed: false,
            exePath,
            wallMs,
            message: `CLI 输出非 JSON (exit=${proc.status}): ${(proc.stdout || proc.stderr || '').slice(0, 160)}`
        };
    }
    if (parsed.status === 'NO_SOLUTION' && typeof parsed.message === 'string' && parsed.message.includes('stub')) {
        return { executed: true, skippedStub: true, exePath, wallMs, message: parsed.message };
    }
    const placed = Array.isArray(parsed.placements) ? parsed.placements.length : 0;
    const sanitized = Number(parsed.sanitizedPartsCount) || 0;
    const passed = proc.status === 0 && parsed.status === 'FEASIBLE' && placed === 12 && sanitized > 0;
    return {
        executed: true,
        skippedStub: false,
        passed,
        exePath,
        status: parsed.status,
        placed,
        sanitizedPartsCount: sanitized,
        usedLengthMm: parsed.usedLengthMm ?? null,
        elapsedMs: parsed.elapsedMs ?? wallMs,
        message: parsed.message ?? null
    };
}

export function evaluateComparison(cases, rows, dirtyCliResult = null) {
    const failures = [];
    const summaries = [];

    for (const testCase of cases) {
        const byEngine = new Map(
            rows.filter(r => r.caseName === testCase.name).map(r => [r.requestedEngine, r])
        );
        const ck = byEngine.get('cutkernel-irregular');
        const ps = byEngine.get('packingsolver-irregular');
        const dn = byEngine.get('deepnest');

        if (!ck) {
            failures.push(`${testCase.name}: 缺少 cutkernel-irregular 运行记录`);
            continue;
        }
        if (!ck.feasible) {
            failures.push(`${testCase.name}: cutkernel-irregular 未返回 FEASIBLE（HTTP ${ck.http}, status=${ck.validationStatus}${ck.message ? `, ${ck.message}` : ''}）`);
        }
        if (ck.degraded) {
            failures.push(`${testCase.name}: cutkernel-irregular 发生非预期降级（actual=${ck.actualEngine}, fallbackReason=${ck.fallbackReason ?? '无'}）`);
        }

        let verdict = 'PASS';
        if (!ck.feasible || ck.degraded) {
            verdict = 'FAIL';
        }

        switch (testCase.name) {
            case 'contour14': {
                if (ck.placed !== 14) {
                    verdict = 'FAIL';
                    failures.push(`contour14: cutkernel-irregular 未 14/14 齐套（placed=${ck.placed}/14）`);
                }
                if (ck.usedLengthMm == null || ck.usedLengthMm > 1500) {
                    verdict = 'FAIL';
                    failures.push(`contour14: cutkernel-irregular usedLength=${ck.usedLengthMm ?? '-'}mm 超过 1500mm`);
                }
                if (ck.utilizationPct == null || ck.utilizationPct < 82.24) {
                    verdict = 'FAIL';
                    failures.push(`contour14: cutkernel-irregular 利用率=${ck.utilizationPct ?? '-'}% 低于 82.24%`);
                }
                break;
            }
            case 'contour200': {
                if (ck.utilizationPct == null || ck.utilizationPct < 94.0) {
                    verdict = 'FAIL';
                    failures.push(`contour200: cutkernel-irregular 利用率=${ck.utilizationPct ?? '-'}% 低于 94.00%`);
                }
                if (ps?.feasible && ps.utilizationPct != null && ck.utilizationPct != null
                    && ck.utilizationPct < round(ps.utilizationPct - DEFAULT_MARGIN_PP, 2)) {
                    verdict = 'FAIL';
                    failures.push(
                        `contour200: cutkernel-irregular 利用率 ${ck.utilizationPct.toFixed(2)}% 低于 packingsolver-irregular (${ps.utilizationPct.toFixed(2)}%) - ${DEFAULT_MARGIN_PP.toFixed(2)} pp`
                    );
                }
                break;
            }
            case 'contour-holes-16': {
                if (ck.placed !== 16) {
                    verdict = 'FAIL';
                    failures.push(`contour-holes-16: cutkernel-irregular 未 16/16 齐套（placed=${ck.placed}/16）`);
                }
                if (ck.usedLengthMm == null || ck.usedLengthMm > 1700) {
                    verdict = 'FAIL';
                    failures.push(`contour-holes-16: cutkernel-irregular usedLength=${ck.usedLengthMm ?? '-'}mm 超过 1700mm`);
                }
                if (ps && !ps.unsupported && ps.actualEngine === 'packingsolver-irregular') {
                    verdict = 'FAIL';
                    failures.push('contour-holes-16: packingsolver-irregular 未按预期标识为 UNSUPPORTED（不支持内孔）');
                }
                break;
            }
            case 'contour-mixed-40': {
                if (ck.placed !== 40) {
                    verdict = 'FAIL';
                    failures.push(`contour-mixed-40: cutkernel-irregular 未 40/40 齐套（placed=${ck.placed}/40）`);
                }
                if (ck.usedLengthMm == null || ck.usedLengthMm > 2600) {
                    verdict = 'FAIL';
                    failures.push(`contour-mixed-40: cutkernel-irregular usedLength=${ck.usedLengthMm ?? '-'}mm 超过 2600mm`);
                }
                break;
            }
            case 'garment-strip-24': {
                if (ck.placed !== 24) {
                    verdict = 'FAIL';
                    failures.push(`garment-strip-24: cutkernel-irregular 未 24/24 齐套（placed=${ck.placed}/24）`);
                }
                if (ck.markerAreaUtilization == null || ck.markerAreaUtilization < 82.0) {
                    verdict = 'FAIL';
                    failures.push(`garment-strip-24: cutkernel-irregular markerAreaUtilization=${ck.markerAreaUtilization ?? '-'}% 低于 82.00%`);
                }
                break;
            }
            case 'contour-dirty-dxf': {
                if (ck.placed !== 12) {
                    verdict = 'FAIL';
                    failures.push(`contour-dirty-dxf: cutkernel-irregular 未 12/12 齐套（placed=${ck.placed}/12）`);
                }
                if (dirtyCliResult?.executed && !dirtyCliResult.skippedStub && !dirtyCliResult.passed) {
                    verdict = 'FAIL';
                    failures.push(`contour-dirty-dxf(CLI-256): ${dirtyCliResult.message ?? '256 顶点自交脏环 CLI 烟测未通过'}`);
                }
                break;
            }
            default:
                break;
        }

        const deltaVsPs = (ck.utilizationPct != null && ps?.feasible && ps.utilizationPct != null)
            ? round(ck.utilizationPct - ps.utilizationPct, 2)
            : null;
        const deltaVsDn = (ck.utilizationPct != null && dn?.feasible && dn.utilizationPct != null)
            ? round(ck.utilizationPct - dn.utilizationPct, 2)
            : null;

        summaries.push({
            caseName: testCase.name,
            title: testCase.title,
            ckUtil: ck.utilizationPct,
            ckLen: ck.usedLengthMm,
            ckPlaced: `${ck.placed}/${ck.requested}`,
            psUtil: ps?.unsupported ? 'UNSUPPORTED (不支持内孔)' : (ps?.utilizationPct ?? null),
            psLen: ps?.unsupported ? '-' : (ps?.usedLengthMm ?? null),
            dnUtil: dn?.utilizationPct ?? null,
            dnLen: dn?.usedLengthMm ?? null,
            deltaVsPs,
            deltaVsDn,
            verdict
        });
    }

    return { passed: failures.length === 0, failures, summaries };
}

function fmtPct(v) {
    if (typeof v === 'string') return v;
    return typeof v === 'number' ? `${v.toFixed(2)}%` : '-';
}

function fmtLen(v) {
    if (typeof v === 'string') return v;
    return typeof v === 'number' ? `${v.toFixed(1)}mm` : '-';
}

function fmtDelta(v) {
    if (typeof v !== 'number') return '-';
    return `${v >= 0 ? '+' : ''}${v.toFixed(2)} pp`;
}

export function formatMarkdownReport({ base, rows, evaluation, dirtyCliResult }) {
    const lines = [
        '# CutKernel Irregular 二维异形自动对打裁判报告',
        '',
        `- 目标服务：\`${base}\``,
        `- 参战引擎：\`${ENGINES.join('` / `')}\``,
        '',
        '## 明细结果',
        '',
        '| 用例 | 引擎 | validationStatus | 件数 (placed/req) | 利用率 | 版长 usedLength | 耗时 (ms) | 实际引擎 | fallbackReason |',
        '| --- | --- | --- | --- | ---: | ---: | ---: | --- | --- |'
    ];

    for (const r of rows) {
        const statusStr = r.unsupported && r.hasHoles ? 'UNSUPPORTED (不支持内孔)' : r.validationStatus;
        const utilStr = r.unsupported ? 'UNSUPPORTED' : fmtPct(r.utilizationPct);
        const lenStr = r.unsupported ? '-' : fmtLen(r.usedLengthMm);
        const placedStr = r.unsupported ? '-' : `${r.placed}/${r.requested}`;
        const msStr = r.elapsedMs == null ? '-' : String(r.elapsedMs);
        const fbStr = r.fallbackReason ? r.fallbackReason.replace(/\|/g, '/') : '-';
        lines.push(
            `| ${r.caseName} | ${r.requestedEngine} | ${statusStr} | ${placedStr} | ${utilStr} | ${lenStr} | ${msStr} | ${r.actualEngine ?? '-'} | ${fbStr} |`
        );
    }

    lines.push(
        '',
        '## 对打裁判汇总',
        '',
        '| 用例 | cutkernel-irregular (齐套/利用率/版长) | packingsolver-irregular | deepnest | vs PS | vs Deepnest | 判定 |',
        '| --- | --- | ---: | ---: | ---: | ---: | --- |'
    );

    for (const s of evaluation.summaries) {
        const ckDesc = `${s.ckPlaced} · ${fmtPct(s.ckUtil)} · ${fmtLen(s.ckLen)}`;
        const psDesc = typeof s.psUtil === 'string' ? s.psUtil : `${fmtPct(s.psUtil)} (${fmtLen(s.psLen)})`;
        const dnDesc = `${fmtPct(s.dnUtil)} (${fmtLen(s.dnLen)})`;
        lines.push(
            `| ${s.caseName} | ${ckDesc} | ${psDesc} | ${dnDesc} | ${fmtDelta(s.deltaVsPs)} | ${fmtDelta(s.deltaVsDn)} | ${s.verdict} |`
        );
    }

    if (dirtyCliResult) {
        lines.push('', '## 本地 CLI 256 顶点含微自交脏环烟测');
        if (!dirtyCliResult.executed) {
            lines.push(`- 状态：跳过（${dirtyCliResult.skippedReason}）`);
        } else if (dirtyCliResult.skippedStub) {
            lines.push(`- 状态：跳过（${dirtyCliResult.exePath} 当前为桩二进制：${dirtyCliResult.message}）`);
        } else {
            lines.push(
                `- 状态：${dirtyCliResult.passed ? 'PASS' : 'FAIL'} · status=${dirtyCliResult.status} · placed=${dirtyCliResult.placed}/12 · sanitizedPartsCount=${dirtyCliResult.sanitizedPartsCount} · elapsed=${dirtyCliResult.elapsedMs}ms`
            );
        }
    }

    lines.push('');
    if (evaluation.passed) {
        lines.push(`**裁判结论：PASS（全部 ${evaluation.summaries.length} 组场景达标，零非预期降级）**`);
    } else {
        lines.push(`**裁判结论：FAIL（共 ${evaluation.failures.length} 项未达标）**`);
        for (const f of evaluation.failures) {
            lines.push(`- ${f}`);
        }
    }
    return lines.join('\n');
}

async function runNestingCase(base, token, testCase, engine) {
    const payload = { ...testCase.body, engine };
    const timeoutMs = (testCase.timeLimitSeconds + 60) * 1000;
    const started = performance.now();
    try {
        const res = await fetchJson(
            base,
            '/api/v2/nesting/solve?allowFallback=false',
            token,
            {
                method: 'POST',
                headers: { 'content-type': 'application/json' },
                body: JSON.stringify(payload)
            },
            timeoutMs
        );
        const wallMs = Math.round(performance.now() - started);
        return measureSolve(testCase, engine, res.http, res.data, wallMs);
    } catch (error) {
        const wallMs = Math.round(performance.now() - started);
        return measureSolve(testCase, engine, 0, {
            status: 'REQUEST_ERROR',
            message: error.cause?.message ?? error.message
        }, wallMs);
    }
}

async function runOptimizationJobCase(base, token, testCase, engine) {
    const payload = {
        ...testCase.body,
        clientRequestId: `${testCase.body.clientRequestId}-${engine}-${randomUUID().slice(0, 6)}`,
        problem: { ...testCase.body.problem, engine }
    };
    const timeoutMs = (testCase.timeLimitSeconds + 60) * 1000;
    const idempKey = `irreg-${testCase.name}-${engine}-${randomUUID().slice(0, 8)}`.replace(/[^A-Za-z0-9._:-]/g, '_');
    const started = performance.now();
    try {
        const submitRes = await fetchJson(
            base,
            '/api/v2/optimization-jobs',
            token,
            {
                method: 'POST',
                headers: {
                    'content-type': 'application/json',
                    'Idempotency-Key': idempKey
                },
                body: JSON.stringify(payload)
            },
            timeoutMs
        );
        if ((submitRes.http !== 200 && submitRes.http !== 202) || !submitRes.data?.id) {
            return measureMarkerJob(testCase, engine, submitRes.http, { job: submitRes.data, result: null }, Math.round(performance.now() - started));
        }

        const jobId = submitRes.data.id;
        let job = submitRes.data;
        const deadline = Date.now() + timeoutMs;
        while (!TERMINAL_JOB_STATES.has(job.state)) {
            if (Date.now() > deadline) {
                return measureMarkerJob(testCase, engine, 0, {
                    job: { state: 'TIMED_OUT', message: `轮询作业 ${jobId} 超时` },
                    result: null
                }, Math.round(performance.now() - started));
            }
            await sleep(150);
            const pollRes = await fetchJson(base, `/api/v2/optimization-jobs/${encodeURIComponent(jobId)}`, token, {}, 10_000);
            if (!pollRes.ok) {
                return measureMarkerJob(testCase, engine, pollRes.http, {
                    job: { state: 'FAILED', message: `轮询失败 HTTP ${pollRes.http}` },
                    result: null
                }, Math.round(performance.now() - started));
            }
            job = pollRes.data;
        }

        let result = null;
        if (job.state === 'SUCCEEDED' || job.resultRef) {
            const refPath = job.resultRef && job.resultRef.startsWith('/')
                ? job.resultRef
                : `/api/v2/optimization-results/${encodeURIComponent(jobId)}`;
            const resultRes = await fetchJson(base, refPath, token, {}, 15_000);
            if (resultRes.ok) {
                result = resultRes.data;
            }
        }
        return measureMarkerJob(testCase, engine, submitRes.http, { job, result }, Math.round(performance.now() - started));
    } catch (error) {
        return measureMarkerJob(testCase, engine, 0, {
            job: { state: 'REQUEST_ERROR', message: error.cause?.message ?? error.message },
            result: null
        }, Math.round(performance.now() - started));
    }
}

async function main() {
    const options = parseCompareArgs();
    if (options.help) {
        process.stdout.write(`${USAGE}\n`);
        return 0;
    }

    const cases = options.caseNames.map(buildCase);
    let token;
    try {
        const health = await fetchJson(options.base, '/api/v2/health', null, {}, 5000);
        if (!health.ok) {
            throw new CompareAbort(`服务健康检查失败：${options.base}/api/v2/health HTTP ${health.http}`);
        }
        token = await resolveAuthToken(options);
    } catch (error) {
        if (error instanceof CompareAbort) throw error;
        throw new CompareAbort(`无法连接目标服务 ${options.base}：${error.cause?.message ?? error.message}`);
    }

    const rows = [];
    for (const testCase of cases) {
        for (const engine of ENGINES) {
            process.stderr.write(`[cutkernel-irregular-compare] 运行 ${testCase.name} -> ${engine} (${testCase.timeLimitSeconds}s)...\n`);
            if (testCase.kind === 'optimization-job') {
                rows.push(await runOptimizationJobCase(options.base, token, testCase, engine));
            } else {
                rows.push(await runNestingCase(options.base, token, testCase, engine));
            }
        }
    }

    const dirtyCliResult = cases.some(c => c.name === 'contour-dirty-dxf')
        ? runOptionalDirtyCliSmoke()
        : null;

    const evaluation = evaluateComparison(cases, rows, dirtyCliResult);
    const report = formatMarkdownReport({
        base: options.base,
        rows,
        evaluation,
        dirtyCliResult
    });
    process.stdout.write(`${report}\n`);
    return evaluation.passed ? 0 : 1;
}

export function isMainEntrypoint(argv1 = process.argv[1], metaUrl = import.meta.url, platform = process.platform) {
    if (!argv1) return false;
    const lhs = path.resolve(argv1);
    const rhs = path.resolve(fileURLToPath(metaUrl));
    return platform === 'win32' ? lhs.toLowerCase() === rhs.toLowerCase() : lhs === rhs;
}

const isEntrypoint = isMainEntrypoint();
if (isEntrypoint) {
    try {
        process.exitCode = await main();
    } catch (error) {
        if (error instanceof CompareAbort) {
            process.stderr.write(`${error.message}\n`);
            process.exitCode = 2;
        } else {
            process.stderr.write(`执行异常：${error?.stack ?? error}\n`);
            process.exitCode = 2;
        }
    }
}
