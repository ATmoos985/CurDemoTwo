#!/usr/bin/env node
// 自主可控 C++20 内核 (cutkernel-guillotine) vs packingsolver vs javaguillotine 自动对打裁判脚本。
// 基于 benchmark/problems.mjs 与 Node 22 原生 fetch，向运行中服务发起 POST /api/v2/nesting/solve?allowFallback=false。
import { parseArgs } from 'node:util';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { netShapeArea, problem } from './problems.mjs';

export const DEFAULT_BASE = 'http://127.0.0.1:18395';
export const DEFAULT_MARGIN_PP = 0.50;
export const ENGINES = ['cutkernel-guillotine', 'packingsolver', 'javaguillotine'];

export const COMPARE_SETS = {
    rect: [
        'scenario4',
        'synthetic200',
        'synthetic2000',
        'distinct500',
        'scenario4-kerf3',
        'scenario4-curtain'
    ],
    unconstrained: [
        'scenario4',
        'synthetic200',
        'synthetic2000',
        'distinct500'
    ],
    constrained: [
        'scenario4-kerf3',
        'scenario4-curtain'
    ]
};

export const USAGE = `用法：node benchmark/cutkernel-compare.mjs [选项]
  自动对打 cutkernel-guillotine、packingsolver 与 javaguillotine，校验准确率、零降级与面积利用率差距。

  --base <URL>               目标服务地址（默认 ${DEFAULT_BASE}，如需测本地预览请显式传 --base http://127.0.0.1:8080）
  --set <题集>               ${Object.keys(COMPARE_SETS).join('、')}（默认 rect）
  --problems <列表>          逗号分隔的用例名，覆盖 --set
  --allow-fail-margin <pp>   非约束题 cutkernel 相对 packingsolver 允许的最小差距百分点（默认 ${DEFAULT_MARGIN_PP}，即 >= packingsolver - ${DEFAULT_MARGIN_PP} pp）
  --auth                     启用企业认证登录
  --username <用户>          登录用户名（默认 CUTDEMO_BENCH_USER 或 admin）
  --password <密码>          登录密码（默认 CUTDEMO_BENCH_PASS 或 admin123）
  --token <令牌>             直接传入 Bearer Token（默认读取 CUTDEMO_BENCH_TOKEN）
  -h, --help                 显示本说明

内置对打用例：
  - scenario4          preset 案例 4（74 件，5s，无附加约束）
  - synthetic200       合成 200 件连续卷（5s，无附加约束）
  - synthetic2000      合成 2000 件连续卷（8s，无附加约束）
  - distinct500        合成 500 种不同规格（8s，无附加约束）
  - scenario4-kerf3    案例 4 + kerf=3mm（5s，重点核验 cutkernel 原生求解、零降级且不输 javaguillotine）
  - scenario4-curtain  案例 4 + 窗帘左右布边(20mm)+经向对花(repeatY=640mm)（5s，核验 cutkernel 原生求解、零降级）

退出码：0 全部裁判规则达标；1 存在求解失败、降级或利用率未达标项；2 参数错误或服务不可访问。`;

export class CompareAbort extends Error {}

const round = (value, digits = 2) => Math.round(value * 10 ** digits) / 10 ** digits;

function clone(value) {
    return JSON.parse(JSON.stringify(value));
}

export function buildCase(name) {
    switch (name) {
        case 'scenario4': {
            const base = problem('scenario4');
            return {
                name,
                title: '案例 4（74 件）',
                constrained: false,
                constraintKind: 'none',
                timeLimitSeconds: 5,
                body: { ...base.body, timeLimitSeconds: 5 }
            };
        }
        case 'synthetic200': {
            const base = problem('synthetic200');
            return {
                name,
                title: '合成 200 件',
                constrained: false,
                constraintKind: 'none',
                timeLimitSeconds: 5,
                body: { ...base.body, timeLimitSeconds: 5 }
            };
        }
        case 'synthetic2000': {
            const base = problem('synthetic2000');
            return {
                name,
                title: '合成 2000 件',
                constrained: false,
                constraintKind: 'none',
                timeLimitSeconds: 8,
                body: { ...base.body, timeLimitSeconds: 8 }
            };
        }
        case 'distinct500': {
            const base = problem('distinct500');
            return {
                name,
                title: '500 种不同规格',
                constrained: false,
                constraintKind: 'none',
                timeLimitSeconds: 8,
                body: { ...base.body, timeLimitSeconds: 8 }
            };
        }
        case 'scenario4-kerf3': {
            const body = clone(problem('scenario4').body);
            body.timeLimitSeconds = 5;
            body.process.kerf = 3;
            return {
                name,
                title: '案例 4 + kerf=3mm',
                constrained: true,
                constraintKind: 'kerf',
                timeLimitSeconds: 5,
                body
            };
        }
        case 'scenario4-curtain': {
            const body = clone(problem('scenario4').body);
            body.timeLimitSeconds = 5;
            body.material.fabricRule = {
                leftSelvedgeMm: 20,
                rightSelvedgeMm: 20,
                allowAuxiliaryInSelvedge: false,
                repeatYMm: 640,
                phaseYMm: 0
            };
            body.parts = body.parts.map(p => ({
                ...p,
                rule: {
                    role: 'MAIN',
                    patternMatch: true,
                    patternAnchorYMm: 0,
                    patternToleranceMm: 1.0
                }
            }));
            return {
                name,
                title: '案例 4 + 布边20mm + 经向对花640mm',
                constrained: true,
                constraintKind: 'curtain',
                timeLimitSeconds: 5,
                body
            };
        }
        default:
            throw new CompareAbort(`未知对打用例：${name}；可用：${COMPARE_SETS.rect.join(', ')}`);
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
                'allow-fail-margin': { type: 'string' },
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

    const set = values.problems ? null : (values.set ?? 'rect');
    if (set && !COMPARE_SETS[set]) {
        throw new CompareAbort(`未知题集 ${set}；可用：${Object.keys(COMPARE_SETS).join('、')}`);
    }
    const caseNames = values.problems
        ? values.problems.split(',').map(s => s.trim()).filter(Boolean)
        : COMPARE_SETS[set];
    if (caseNames.length === 0) {
        throw new CompareAbort('至少需指定一个对打用例');
    }

    const marginRaw = values['allow-fail-margin'];
    const allowFailMargin = marginRaw == null ? DEFAULT_MARGIN_PP : Number(marginRaw);
    if (!Number.isFinite(allowFailMargin) || allowFailMargin < 0) {
        throw new CompareAbort(`--allow-fail-margin 须为非负数值：${marginRaw}`);
    }

    const token = values.token ?? process.env.CUTDEMO_BENCH_TOKEN ?? null;
    return {
        help: false,
        base,
        set,
        caseNames,
        allowFailMargin,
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

export function computePlacedAreaMm2(response) {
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

export function measureSolve(testCase, requestedEngine, http, response, wallMs) {
    const matAreaMm2 = netShapeArea(testCase.body.material.shape);
    const requested = testCase.body.parts.reduce((sum, p) => sum + p.quantity, 0);
    const placements = Array.isArray(response?.placements) ? response.placements : [];
    const placed = placements.length;
    const placedAreaMm2 = computePlacedAreaMm2(response);
    const utilizationPct = matAreaMm2 > 0 && placed > 0
        ? round((placedAreaMm2 / matAreaMm2) * 100, 2)
        : null;
    const validationStatus = response?.validationStatus ?? response?.status ?? `HTTP_${http}`;
    const actualEngine = response?.engine ?? null;
    const fallbackReason = response?.fallbackReason ?? null;
    const elapsedMs = response?.elapsedMs ?? wallMs;

    const isUnsupportedResponse = http === 422 || response?.status === 'UNSUPPORTED' || validationStatus === 'UNSUPPORTED';
    const isConstrainedPackingsolverRedirect = testCase.constrained
        && requestedEngine === 'packingsolver'
        && (isUnsupportedResponse || Boolean(fallbackReason) || (actualEngine && actualEngine !== 'packingsolver'));

    const unsupported = isUnsupportedResponse || isConstrainedPackingsolverRedirect;
    const feasible = !unsupported && http === 200 && response?.status === 'FEASIBLE';
    const degraded = Boolean(fallbackReason) || (actualEngine != null && actualEngine !== requestedEngine);

    return {
        caseName: testCase.name,
        constrained: testCase.constrained,
        constraintKind: testCase.constraintKind,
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
        placedAreaMm2: round(placedAreaMm2, 1),
        matAreaMm2: round(matAreaMm2, 1),
        utilizationPct,
        elapsedMs,
        wallMs,
        message: response?.message ?? null
    };
}

export function evaluateComparison(cases, rows, allowFailMargin = DEFAULT_MARGIN_PP) {
    const failures = [];
    const summaries = [];

    for (const testCase of cases) {
        const byEngine = new Map(
            rows.filter(r => r.caseName === testCase.name).map(r => [r.requestedEngine, r])
        );
        const ck = byEngine.get('cutkernel-guillotine');
        const ps = byEngine.get('packingsolver');
        const jg = byEngine.get('javaguillotine');

        if (!ck) {
            failures.push(`${testCase.name}: 缺少 cutkernel-guillotine 运行记录`);
            continue;
        }
        if (!ck.feasible) {
            failures.push(`${testCase.name}: cutkernel-guillotine 未返回 FEASIBLE（HTTP ${ck.http}, status=${ck.validationStatus}${ck.message ? `, ${ck.message}` : ''}）`);
        }
        if (ck.degraded) {
            failures.push(`${testCase.name}: cutkernel-guillotine 发生非预期降级（actual=${ck.actualEngine}, fallbackReason=${ck.fallbackReason ?? '无'}）`);
        }
        if (ck.feasible && ck.placed <= 0) {
            failures.push(`${testCase.name}: cutkernel-guillotine 排入件数为 0`);
        }

        const deltaVsPs = (ck.utilizationPct != null && ps?.feasible && ps.utilizationPct != null)
            ? round(ck.utilizationPct - ps.utilizationPct, 2)
            : null;
        const deltaVsJg = (ck.utilizationPct != null && jg?.feasible && jg.utilizationPct != null)
            ? round(ck.utilizationPct - jg.utilizationPct, 2)
            : null;

        let verdict = 'PASS';
        if (!ck.feasible || ck.degraded || ck.placed <= 0) {
            verdict = 'FAIL';
        } else if (!testCase.constrained) {
            if (!ps || !ps.feasible || ps.utilizationPct == null) {
                verdict = 'FAIL';
                failures.push(`${testCase.name}: packingsolver 对照基线未获得有效可行解（HTTP ${ps?.http ?? '?'}, status=${ps?.validationStatus ?? '缺失'}）`);
            } else if (ck.utilizationPct < ps.utilizationPct - allowFailMargin) {
                verdict = 'FAIL';
                failures.push(
                    `${testCase.name}: cutkernel-guillotine 利用率 ${ck.utilizationPct.toFixed(2)}% 低于 packingsolver (${ps.utilizationPct.toFixed(2)}%) - ${allowFailMargin.toFixed(2)} pp（差距 ${deltaVsPs.toFixed(2)} pp）`
                );
            }
        } else if (testCase.constraintKind === 'kerf') {
            if (jg?.feasible && jg.utilizationPct != null && ck.utilizationPct < jg.utilizationPct) {
                verdict = 'FAIL';
                failures.push(
                    `${testCase.name}: kerf=3mm 下 cutkernel-guillotine 利用率 ${ck.utilizationPct.toFixed(2)}% 低于 javaguillotine (${jg.utilizationPct.toFixed(2)}%)（差距 ${deltaVsJg.toFixed(2)} pp）`
                );
            }
        } else if (testCase.constraintKind === 'curtain') {
            if (ps && !ps.unsupported && ps.actualEngine === 'packingsolver') {
                failures.push(`${testCase.name}: packingsolver 未按预期标记为 UNSUPPORTED`);
                verdict = 'FAIL';
            }
        }

        summaries.push({
            caseName: testCase.name,
            title: testCase.title,
            constrained: testCase.constrained,
            ckUtil: ck.utilizationPct,
            psUtil: ps?.unsupported ? 'UNSUPPORTED' : (ps?.utilizationPct ?? null),
            jgUtil: jg?.utilizationPct ?? null,
            deltaVsPs,
            deltaVsJg,
            verdict
        });
    }

    return { passed: failures.length === 0, failures, summaries };
}

function fmtPct(v) {
    if (v === 'UNSUPPORTED') return 'UNSUPPORTED';
    return typeof v === 'number' ? `${v.toFixed(2)}%` : '-';
}

function fmtDelta(v) {
    if (typeof v !== 'number') return '-';
    return `${v >= 0 ? '+' : ''}${v.toFixed(2)} pp`;
}

export function formatMarkdownReport({ base, allowFailMargin, rows, evaluation }) {
    const lines = [
        `# CutKernel 自动对打裁判报告`,
        ``,
        `- 目标服务：\`${base}\``,
        `- 非约束题允许差距阈值：\`>= packingsolver - ${allowFailMargin.toFixed(2)} pp\``,
        ``,
        `## 明细结果`,
        ``,
        `| 用例 | 引擎 | validationStatus | 件数 (placed/req) | 面积利用率 | 耗时 (ms) | 实际引擎 | fallbackReason |`,
        `| --- | --- | --- | --- | ---: | ---: | --- | --- |`
    ];

    for (const r of rows) {
        const utilStr = r.unsupported ? 'UNSUPPORTED' : fmtPct(r.utilizationPct);
        const placedStr = r.unsupported ? '-' : `${r.placed}/${r.requested}`;
        const msStr = r.elapsedMs == null ? '-' : String(r.elapsedMs);
        const fbStr = r.fallbackReason ? r.fallbackReason.replace(/\|/g, '/') : '-';
        lines.push(
            `| ${r.caseName} | ${r.requestedEngine} | ${r.validationStatus} | ${placedStr} | ${utilStr} | ${msStr} | ${r.actualEngine ?? '-'} | ${fbStr} |`
        );
    }

    lines.push(
        ``,
        `## 对打裁判汇总`,
        ``,
        `| 用例 | 约束 | cutkernel | packingsolver | javaguillotine | vs packingsolver | vs javaguillotine | 判定 |`,
        `| --- | --- | ---: | ---: | ---: | ---: | ---: | --- |`
    );

    for (const s of evaluation.summaries) {
        lines.push(
            `| ${s.caseName} | ${s.constrained ? '是' : '否'} | ${fmtPct(s.ckUtil)} | ${fmtPct(s.psUtil)} | ${fmtPct(s.jgUtil)} | ${fmtDelta(s.deltaVsPs)} | ${fmtDelta(s.deltaVsJg)} | ${s.verdict} |`
        );
    }

    lines.push('');
    if (evaluation.passed) {
        lines.push(`**裁判结论：PASS（全部 ${evaluation.summaries.length} 组用例达标，零非预期降级）**`);
    } else {
        lines.push(`**裁判结论：FAIL（共 ${evaluation.failures.length} 项未达标）**`);
        for (const f of evaluation.failures) {
            lines.push(`- ${f}`);
        }
    }
    return lines.join('\n');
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
            const payload = { ...testCase.body, engine };
            const timeoutMs = (testCase.timeLimitSeconds + 60) * 1000;
            const started = performance.now();
            process.stderr.write(`[cutkernel-compare] 运行 ${testCase.name} -> ${engine} (${testCase.timeLimitSeconds}s)...\n`);
            try {
                const res = await fetchJson(
                    options.base,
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
                rows.push(measureSolve(testCase, engine, res.http, res.data, wallMs));
            } catch (error) {
                const wallMs = Math.round(performance.now() - started);
                rows.push(measureSolve(testCase, engine, 0, {
                    status: 'REQUEST_ERROR',
                    message: error.cause?.message ?? error.message
                }, wallMs));
            }
        }
    }

    const evaluation = evaluateComparison(cases, rows, options.allowFailMargin);
    const report = formatMarkdownReport({
        base: options.base,
        allowFailMargin: options.allowFailMargin,
        rows,
        evaluation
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
