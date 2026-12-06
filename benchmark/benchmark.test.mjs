import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { SETS, problem, problemNames, expectedEngine, hash, prepare, polygonWithHoles, netShapeArea } from './problems.mjs';
import {
    parseBase, schedule, measure, summarize, evaluateThresholds,
    formatTable, formatProblems, formatHeader, formatRun, formatThresholdReport, formatReport
} from './lib.mjs';
import { buildAuthHeaders, parseRunArgs } from './run.mjs';
import { assertSafePort, parseGateArgs, buildJavaArgs, detectNativeSolvers, captureDataFingerprint, directoryFingerprint, sha256File, verifyDataFingerprint } from './gate.mjs';
import { isMainEntrypoint as isCompareEntrypoint } from './cutkernel-compare.mjs';
import { isMainEntrypoint as isIrregularCompareEntrypoint } from './cutkernel-irregular-compare.mjs';

// Hashes of the exact request bodies sent in the earlier ad-hoc runs (02 and 05 notes), so results stay comparable.
test('synthetic problems reproduce the request bodies of the earlier COPIES and -e runs', () => {
    assert.equal(hash(problem('synthetic2000').body), 'e6227b8cb038');
    assert.equal(hash(problem('synthetic10000').body), '1869b4e841ef');
});

test('guillotine reproduces the nesting lab default request body', () => {
    assert.equal(hash(problem('guillotine').body), '949eca11ca5d');
});

test('distinct sizes come from a seeded mulberry32 generator and reproduce the 10000-type worst case', () => {
    const body = problem('distinct10000').body;
    assert.equal(hash(body), '1f76c4f8e32b');
    assert.equal(new Set(body.parts.map(p => `${p.shape.width}x${p.shape.height}`)).size, 10000);
    assert.deepEqual(problem('distinct2000').body, problem('distinct2000').body);
});

test('parametric problem families reject sizes outside the request cap', () => {
    assert.throws(() => problem('synthetic2005'), /10 的倍数/);
    assert.throws(() => problem('synthetic20000'), /10000/);
    assert.throws(() => problem('distinct0'), /10000/);
    assert.throws(() => problem('nope'), /synthetic2000/);
});

test('presets come from the front-end scenario data and keep their engine', () => {
    const scenario4 = problem('scenario4').body;
    assert.equal(scenario4.parts.reduce((sum, p) => sum + p.quantity, 0), 74);
    assert.equal(expectedEngine(scenario4), 'packingsolver');
    assert.equal(expectedEngine(problem('scenario1').body), 'crosscut');
    assert.equal(expectedEngine(problem('contour14').body), 'deepnest');
    assert.equal(expectedEngine(problem('contour14-native').body), 'packingsolver-irregular');
    assert.equal(expectedEngine(problem('guillotine-java').body), 'javaguillotine');
    assert.equal(expectedEngine(problem('scenario4-java').body), 'javaguillotine');
    assert.equal(expectedEngine({ ...scenario4, engine: 'javaguillotine' }), 'javaguillotine');
    assert.equal(expectedEngine(problem('slitting-basic').body), 'ortools-1d');
    assert.equal(expectedEngine(problem('nesting-2d-job').body), 'javaguillotine');
    assert.equal(expectedEngine(problem('multi-material-relay').body), 'javaguillotine');
});

test('sets only name catalogue problems and all is demo plus large', () => {
    assert.deepEqual(SETS.all, [...SETS.demo, ...SETS.large]);
    for (const name of Object.values(SETS).flat()) assert.ok(problemNames().includes(name), name);
    assert.equal(SETS['v2-gate'].length, 8);
});

test('base arguments accept an optional label', () => {
    assert.deepEqual(parseBase('before=http://127.0.0.1:18310/', 'A'), { label: 'before', base: 'http://127.0.0.1:18310' });
    assert.deepEqual(parseBase('http://127.0.0.1:18311', 'B'), { label: 'B', base: 'http://127.0.0.1:18311' });
    assert.throws(() => parseBase('18310', 'A'), /http/);
});

test('two services alternate which runs first by round and every round covers every problem', () => {
    const runs = schedule(['p', 'q'], ['A', 'B'], 4);
    assert.equal(runs.length, 16);
    assert.deepEqual(runs.slice(0, 8).map(r => `${r.round}${r.problem}${r.side}`),
        ['1pA', '1pB', '1qA', '1qB', '2pB', '2pA', '2qB', '2qA']);
    for (const name of ['p', 'q']) {
        const first = runs.filter((r, i) => r.problem === name && (i === 0 || runs[i - 1].problem !== name || runs[i - 1].round !== r.round));
        assert.equal(first.filter(r => r.side === 'A').length, 2);
        assert.equal(first.filter(r => r.side === 'B').length, 2);
    }
    assert.deepEqual(schedule(['p', 'q'], ['A'], 2).map(r => `${r.round}${r.problem}${r.side}`), ['1pA', '1qA', '2pA', '2qA']);
});

const continuous = { schemaVersion: '1', unit: 'mm', engine: 'auto', timeLimitSeconds: 20,
    material: { id: 'M', shape: { type: 'RECTANGLE', width: 2000, height: 10000 }, continuesAfterRegion: true, exclusions: [] },
    parts: [{ id: 1, name: 'a', shape: { type: 'RECTANGLE', width: 1000, height: 500 }, quantity: 3, allowRotation: false }],
    process: { mode: 'GUILLOTINE', feedMode: 'CONTINUOUS' } };
const result = (extra = {}) => ({ status: 'FEASIBLE', engine: 'packingsolver', requestedEngine: 'packingsolver', fallbackReason: null,
    elapsedMs: 20150, placements: [{ id: 1, x: 0, y: 0, shape: { width: 1000, height: 500 } }, { id: 2, x: 0, y: 500, shape: { width: 1000, height: 500 } }],
    cuts: [{ airDistanceMm: 1500 }, { airDistanceMm: 250 }], metrics: { processingAreaMm2: 2e7, pieceAreaMm2: 1e6 }, ...extra });

test('a run records placed, utilization, elapsed and the engine that actually ran', () => {
    const row = measure(continuous, 200, result(), 20190);
    assert.equal(row.ok, true);
    assert.deepEqual(row.issues, []);
    assert.equal(row.engine, 'packingsolver');
    assert.equal(row.requested, 3);
    assert.equal(row.placed, 2);
    assert.equal(row.unplaced, 1);
    assert.equal(row.utilization, 5);
    assert.equal(row.pieceAreaM2, 1);
    assert.equal(row.usedLengthMm, 1000);
    assert.equal(row.cuts, 2);
    assert.equal(row.airDistanceM, 1.75);
    assert.equal(row.elapsedMs, 20150);
    assert.equal(row.overrunMs, 150);
    assert.equal(row.wallMs, 20190);
});

test('fallback, an unexpected engine, duplicate ids and failed requests are not counted as valid runs', () => {
    assert.match(measure(continuous, 200, result({ engine: 'javaguillotine', fallbackReason: '缺失' }), 1).issues.join(), /javaguillotine.*降级/);
    const duplicate = result({ placements: [{ id: 1, x: 0, y: 0, shape: { width: 1, height: 1 } }, { id: 1, x: 0, y: 1, shape: { width: 1, height: 1 } }] });
    assert.match(measure(continuous, 200, duplicate, 1).issues.join(), /编号重复/);
    const failed = measure(continuous, 503, { status: 'UNAVAILABLE', message: '原生直刀引擎可执行文件缺失', engine: 'packingsolver' }, 5);
    assert.equal(failed.ok, false);
    assert.equal(failed.placed, 0);
    assert.match(failed.issues.join(), /HTTP 503.*UNAVAILABLE/);
    assert.equal(measure({ ...continuous, process: { mode: 'GUILLOTINE', feedMode: 'SHEET' } }, 200, result(), 1).usedLengthMm, null);
    const allowedFallback = measure(continuous, 200, result({ engine: 'javaguillotine', fallbackReason: '原生缺失' }), 1, { allowFallback: true });
    assert.equal(allowedFallback.ok, true);
    assert.equal(allowedFallback.fallbackReason, '原生缺失');
});

const row = (side, placed, utilization, elapsedMs, ok = true) =>
    ({ problem: 'synthetic2000', side, label: side === 'A' ? 'before' : 'after', ok, issues: ok ? [] : ['HTTP 500'], engine: 'packingsolver',
        requested: 2000, placed, utilization, elapsedMs, overrunMs: elapsedMs - 20000, pieceAreaM2: null, usedLengthMm: null, cuts: 0, airDistanceM: 0 });

test('summary reports mean and range per problem and side over valid runs only', () => {
    const summary = summarize([row('A', 506, 64.1, 20150), row('B', 1106, 99.33, 20300), row('B', 1106, 99.33, 20440),
        row('A', 1062, 94.93, 20870), row('A', 0, 0, 25000, false)]);
    const [a, b] = summary.groups;
    assert.equal(a.side, 'A');
    assert.equal(a.n, 2);
    assert.equal(a.failed, 1);
    assert.deepEqual(a.placed, { mean: 784, min: 506, max: 1062 });
    assert.deepEqual(a.engines, ['packingsolver']);
    assert.deepEqual(b.utilization, { mean: 99.33, min: 99.33, max: 99.33 });
    assert.deepEqual(b.elapsedMs, { mean: 20370, min: 20300, max: 20440 });
    const [compare] = summary.comparisons;
    assert.equal(compare.placed.delta, 322);
    assert.equal(compare.utilization.verdict, 'separated');
    assert.equal(compare.elapsedMs.verdict, 'overlap');
});

test('identical results on both services are reported as the same', () => {
    const summary = summarize([row('A', 34, 96.75, 3131), row('B', 34, 96.75, 3171), row('B', 34, 96.75, 3204), row('A', 34, 96.75, 3180)]);
    assert.equal(summary.comparisons[0].utilization.verdict, 'same');
    assert.equal(summary.comparisons[0].placed.delta, 0);
});

test('the table shows mean with range, collapsing constant values', () => {
    const text = formatTable(summarize([row('A', 506, 64.1, 20150), row('A', 1062, 94.94, 20870), row('B', 1106, 99.33, 20300), row('B', 1106, 99.33, 20440)]));
    assert.match(text, /\| synthetic2000 \| A before \| packingsolver \| 2 \| 784（506–1062）\/2000 \| 79.52（64.10–94.94） \| 20510（20150–20870） \|/);
    assert.match(text, /\| synthetic2000 \| B after \| packingsolver \| 2 \| 1106\/2000 \| 99.33 \| 20370（20300–20440） \|/);
    assert.match(text, /\| synthetic2000 \| \+322 \| \+19.81 \| -140 \| 区间分离 \|/);
});

test('the problem list shows each body hash and the engine it should run on', () => {
    const text = formatProblems([{ name: 'synthetic2000', title: '合成', hash: 'e6227b8cb038', expectedEngine: 'packingsolver', mode: 'GUILLOTINE',
        feedMode: 'CONTINUOUS', material: '2000×60000', parts: 10, pieces: 2000, demandRatio: 1.75, exclusions: 2, timeLimitSeconds: 20 }]);
    assert.match(text, /\| synthetic2000 \| GUILLOTINE\/CONTINUOUS \| 2000×60000 \| 10\/2000 \| 1.75 \| 2 \| 20 \| packingsolver \| e6227b8cb038 \| 合成 \|/);
});

test('the header names each service, its engine status and the suite checkout', () => {
    const text = formatHeader({ suiteCheckout: { commit: 'abc1234', dirty: true }, startedAt: '2026-10-18T06:00:00.000Z',
        options: { rounds: 4, warmup: 1, timeLimitSeconds: null }, host: { os: 'win32 10.0.26200', cpu: 'i9', logicalCpus: 20, node: 'v24.15.0' },
        services: [{ side: 'A', label: 'before', base: 'http://127.0.0.1:18310',
            health: { packingsolverAvailable: true, packingsolverFallback: null, slittingAvailable: true }, authStatus: 'auth=enabled(admin)' }] });
    assert.match(text, /abc1234（有未提交改动）/);
    assert.match(text, /4 轮/);
    assert.match(text, /A before：http:\/\/127\.0\.0\.1:18310 · packingsolverAvailable=true · packingsolverFallback=null · slittingAvailable=true · auth=enabled\(admin\)/);
});

test('a prepared problem hashes the body it sends, including a time-limit override', () => {
    const canonical = prepare('synthetic2000');
    assert.equal(canonical.hash, 'e6227b8cb038');
    assert.equal(canonical.expectedEngine, 'packingsolver');
    assert.equal(canonical.pieces, 2000);
    const smoke = prepare('synthetic2000', 2);
    assert.equal(smoke.body.timeLimitSeconds, 2);
    assert.equal(smoke.timeLimitSeconds, 2);
    assert.notEqual(smoke.hash, canonical.hash);
    assert.equal(problem('synthetic2000').body.timeLimitSeconds, 20);
});

test('each solve prints one progress line with its outcome or its issues', () => {
    assert.equal(formatRun({ ...row('B', 1106, 99.33, 20370), round: 2 }), '第 2 轮 synthetic2000 B after：1106/2000 · 99.33% · 20370 ms · packingsolver');
    assert.equal(formatRun({ ...row('A', 0, null, null, false), round: 1, issues: ['HTTP 503 UNAVAILABLE'] }), '第 1 轮 synthetic2000 A before：✗ HTTP 503 UNAVAILABLE');
});

test('a report of an interrupted run says so and how many solves it covers', () => {
    const record = { suiteCheckout: { commit: 'abc1234', dirty: false }, startedAt: 'T', options: { rounds: 4, warmup: 1, timeLimitSeconds: null },
        host: { os: 'o', cpu: 'c', logicalCpus: 1, node: 'n' }, services: [], complete: false, abortReason: '请求 B 失败：ECONNREFUSED',
        rows: [row('A', 506, 64.1, 20150)] };
    const text = formatReport(record);
    assert.match(text, /未完成：请求 B 失败：ECONNREFUSED；以下只统计已完成的 1 次/);
    assert.match(text, /\| synthetic2000 \| A before \|/);
    assert.doesNotMatch(formatReport({ ...record, complete: true }), /未完成/);
});

test('one run per side is not reported as separated ranges', () => {
    const summary = summarize([row('A', 252, 33.36, 2331), row('B', 785, 93.62, 2337)]);
    assert.equal(summary.comparisons[0].utilization.verdict, 'single');
    assert.match(formatTable(summary), /\| synthetic2000 \| \+533 \| \+60.26 \| \+6 \| 单次 \|/);
    const same = summarize([row('A', 34, 96.75, 2149), row('B', 34, 96.75, 2162)]);
    assert.equal(same.comparisons[0].utilization.verdict, 'same');
});

test('thresholds.json 覆盖 demo 全 10 题与 v2-gate 全 8 题并具备合法红线字段', () => {
    const config = JSON.parse(readFileSync(new URL('./thresholds.json', import.meta.url), 'utf8'));
    assert.equal(config.schemaVersion, 1);
    const catalogue = new Set(problemNames());
    const entries = Object.entries(config.problems);
    assert.ok(entries.length >= 20);
    for (const name of [...SETS.demo, ...SETS['v2-gate']]) {
        assert.ok(config.problems[name], `thresholds.json 缺少必测题目：${name}`);
    }
    for (const [name, rule] of entries) {
        assert.ok(catalogue.has(name), `未知红线题目：${name}`);
        assert.ok(typeof rule.minUtilization === 'number' && rule.minUtilization > 0 && rule.minUtilization <= 100);
        assert.ok(typeof rule.maxElapsedMs === 'number' && rule.maxElapsedMs > 0);
        if (rule.minPlacedRatio != null) {
            assert.ok(typeof rule.minPlacedRatio === 'number' && rule.minPlacedRatio > 0 && rule.minPlacedRatio <= 1);
        }
        if (rule.minRemnantPlaced != null) assert.ok(rule.minRemnantPlaced >= 1);
        if (rule.minRelayRolls != null) assert.ok(rule.minRelayRolls >= 1);
        if (rule.maxOverproduced != null) assert.ok(rule.maxOverproduced >= 0);
    }
});

test('evaluateThresholds 校验利用率、耗时、排入比例与无有效运行违约并输出中文报告', () => {
    const config = JSON.parse(readFileSync(new URL('./thresholds.json', import.meta.url), 'utf8'));
    const okSummary = summarize([
        row('A', 1106, 92.5, 20300),
        { ...row('A', 1, 56.25, 450), problem: 'guillotine-java', requested: 1, engine: 'javaguillotine' },
        { ...row('A', 14, 82.24, 300), problem: 'contour14', requested: 14, engine: 'deepnest' },
        { ...row('A', 2000, 90.0, 12000), problem: 'distinct2000', requested: 2000, engine: 'packingsolver' },
    ]);
    const passed = evaluateThresholds(okSummary, config);
    assert.equal(passed.passed, true);
    assert.equal(passed.checked, 3);
    assert.deepEqual(passed.violations, []);
    assert.match(formatThresholdReport(passed), /全部通过（共校验 3 组）/);

    const failSummary = summarize([
        row('A', 500, 62.0, 26500),
        { ...row('A', 0, 0, 500, false), problem: 'contour14-native', requested: 14, engine: 'packingsolver-irregular' },
        { ...row('A', 0, 55.0, 400), problem: 'guillotine-java', requested: 1, engine: 'javaguillotine' },
    ]);
    const failed = evaluateThresholds(failSummary, config);
    assert.equal(failed.passed, false);
    assert.equal(failed.checked, 3);
    assert.deepEqual(failed.violations.map(v => `${v.problem}:${v.metric}`), [
        'synthetic2000:utilization',
        'synthetic2000:elapsedMs',
        'contour14-native:validRuns',
        'guillotine-java:placedRatio',
    ]);
    const text = formatThresholdReport(failed);
    assert.match(text, /未通过（共校验 3 组，发现 4 项违约）/);
    assert.match(text, /synthetic2000/);
    assert.match(text, /contour14-native/);

    const reportText = formatReport({
        suiteCheckout: { commit: 'abc1234', dirty: false }, startedAt: 'T',
        options: { rounds: 1, warmup: 0, timeLimitSeconds: null },
        host: { os: 'o', cpu: 'c', logicalCpus: 1, node: 'n' }, services: [], complete: true,
        rows: [row('A', 1106, 92.5, 20300)],
    }, config);
    assert.match(reportText, /质量红线：全部通过/);
});

test('polygonWithHoles 与 netShapeArea 精确扣除内孔面积且 contour-holes-16 覆盖完整', () => {
    const holePoly = polygonWithHoles(
        [{ x: 0, y: 0 }, { x: 400, y: 0 }, { x: 400, y: 400 }, { x: 0, y: 400 }],
        [[{ x: 100, y: 100 }, { x: 300, y: 100 }, { x: 300, y: 300 }, { x: 100, y: 300 }]]
    );
    assert.equal(netShapeArea(holePoly), 400 * 400 - 200 * 200);
    const p = prepare('contour-holes-16');
    assert.equal(p.pieces, 16);
    assert.equal(p.expectedEngine, 'deepnest');
    assert.equal(p.demandRatio, 0.43);

    // 模拟内孔净面积校验拦截未扣孔虚高结果
    const badHoles = measure(p, 200, {
        status: 'FEASIBLE',
        engine: 'deepnest',
        elapsedMs: 300,
        placements: Array.from({ length: 16 }, (_, idx) => ({ id: idx + 1, x: 0, y: 0, shape: { width: 100, height: 100 } })),
        cuts: [],
        metrics: { processingAreaMm2: 5280000, pieceAreaMm2: 3000000 }
    }, 310);
    assert.equal(badHoles.ok, false);
    assert.match(badHoles.issues.join(), /内孔净面积校验异常/);
});

test('measure 准确度量 SLITTING_1D、NESTING_2D 异步作业与 multi-material 接力结果', () => {
    const slit = prepare('slitting-basic');
    const slitMeasured = measure(slit, 202, {
        job: { state: 'SUCCEEDED', startedAt: '2026-11-27T16:00:00.000Z', finishedAt: '2026-11-27T16:00:00.250Z' },
        result: {
            validationStatus: 'PASSED',
            metrics: [
                { name: 'motherAreaUtilization', value: 91.65 },
                { name: 'usableAreaUtilization', value: 92.81 }
            ],
            slitting: {
                status: 'FEASIBLE',
                engine: 'ortools-1d',
                patterns: [{}, {}, {}],
                fulfillment: [{ requested: 34, produced: 38 }],
                pieceAreaMm2: 110e6,
                motherAreaMm2: 120e6,
                usableAreaMm2: 118.5e6,
                totalOverproduced: 4,
                estimatedKnifeChanges: 6
            }
        }
    }, 300);
    assert.equal(slitMeasured.ok, true);
    assert.equal(slitMeasured.kind, 'SLITTING_1D');
    assert.equal(slitMeasured.placed, 38);
    assert.equal(slitMeasured.requested, 34);
    assert.equal(slitMeasured.overproduced, 4);
    assert.equal(slitMeasured.patternsCount, 3);
    assert.equal(slitMeasured.utilization, 91.65);
    assert.equal(slitMeasured.usableUtilization, 92.81);
    assert.equal(slitMeasured.elapsedMs, 250);

    const slitBad = measure(slit, 202, {
        job: { state: 'FAILED', message: '子进程超时' },
        result: null
    }, 5100);
    assert.equal(slitBad.ok, false);
    assert.match(slitBad.issues.join(), /FAILED/);

    const job2d = prepare('nesting-2d-job');
    const job2dMeasured = measure(job2d, 202, {
        job: { state: 'SUCCEEDED', startedAt: '2026-11-27T16:00:00.000Z', finishedAt: '2026-11-27T16:00:00.020Z' },
        result: {
            validationStatus: 'PASSED',
            layout: {
                status: 'FEASIBLE',
                engine: 'javaguillotine',
                elapsedMs: 5,
                placements: [{ id: 1, x: 0, y: 0, shape: { width: 1500, height: 3000 } }],
                cuts: [{ airDistanceMm: 500 }],
                metrics: { processingAreaMm2: 8e6, pieceAreaMm2: 4.5e6 }
            }
        }
    }, 40);
    assert.equal(job2dMeasured.ok, true);
    assert.equal(job2dMeasured.kind, 'NESTING_2D_JOB');
    assert.equal(job2dMeasured.utilization, 56.25);

    const relay = prepare('multi-material-relay');
    const relayMeasured = measure(relay, 200, {
        totalRequestedPieces: 29,
        placedByRemnants: 7,
        placedByRoll: 22,
        unplacedPieces: 0,
        remnantAllocations: [{ widthMm: 2000, lengthMm: 1600, piecesAreaM2: 2.5 }],
        rollOptions: [
            { rollId: 'R1', widthMm: 2000, estimatedCutLengthMm: 50000, utilizationPct: 80, recommended: true, relayOrder: 1 },
            { rollId: 'R2', widthMm: 1800, estimatedCutLengthMm: 10000, utilizationPct: 70, recommended: false, relayOrder: 2 }
        ],
        totalSavedAreaM2: 5.22,
        elapsedMs: 66
    }, 80);
    assert.equal(relayMeasured.ok, true);
    assert.equal(relayMeasured.placedByRemnants, 7);
    assert.equal(relayMeasured.relayRollCount, 2);
    assert.equal(relayMeasured.totalSavedAreaM2, 5.22);

    const relayBad = measure(relay, 200, {
        totalRequestedPieces: 29,
        placedByRemnants: 0,
        placedByRoll: 10,
        unplacedPieces: 10,
        remnantAllocations: [],
        rollOptions: []
    }, 50);
    assert.equal(relayBad.ok, false);
    assert.match(relayBad.issues.join(), /件数不守恒/);
});

test('evaluateThresholds 校验 1D 超产上限、多料料头/接力红线、漏题拦截与扩展表渲染', () => {
    const config = JSON.parse(readFileSync(new URL('./thresholds.json', import.meta.url), 'utf8'));
    const summary = summarize([
        {
            problem: 'slitting-basic', kind: 'SLITTING_1D', side: 'A', label: 'gate', ok: true, issues: [],
            engine: 'ortools-1d', requested: 34, placed: 38, overproduced: 8, patternsCount: 3,
            utilization: 91.65, usableUtilization: 92.81, elapsedMs: 250, overrunMs: -4750
        },
        {
            problem: 'multi-material-relay', kind: 'multi-material', side: 'A', label: 'gate', ok: true, issues: [],
            engine: 'javaguillotine', requested: 29, placed: 29, placedByRemnants: 2, remnantCount: 1,
            relayRollCount: 1, totalSavedAreaM2: 2.1, utilization: 78.0, elapsedMs: 80, overrunMs: -11920
        }
    ]);
    const tableText = formatTable(summary);
    assert.match(tableText, /1D 分切扩展明细/);
    assert.match(tableText, /多料联排扩展明细/);

    const evalRes = evaluateThresholds(summary, config, {
        requiredProblems: ['slitting-basic', 'multi-material-relay', 'guillotine-java']
    });
    assert.equal(evalRes.passed, false);
    assert.deepEqual(evalRes.violations.map(v => `${v.problem}:${v.metric}`), [
        'guillotine-java:missingProblem',
        'slitting-basic:maxOverproduced',
        'multi-material-relay:minRemnantPlaced',
        'multi-material-relay:minRelayRolls'
    ]);
});

test('run.mjs 鉴权参数解析、Bearer 头构建与 gate.mjs 隔离护栏及指纹校验', () => {
    assert.deepEqual(buildAuthHeaders('Bearer abc.def'), { authorization: 'Bearer abc.def' });
    assert.deepEqual(buildAuthHeaders('xyz'), { authorization: 'Bearer xyz' });
    assert.deepEqual(buildAuthHeaders(null), {});

    const runOpts = parseRunArgs(['--set', 'v2-gate', '--auth', '--username', 'planner', '--password', 'secret', '--allow-fallback', 'http://127.0.0.1:18391']);
    assert.equal(runOpts.auth, true);
    assert.equal(runOpts.username, 'planner');
    assert.equal(runOpts.allowFallback, true);
    assert.equal(runOpts.set, 'v2-gate');

    assert.throws(() => assertSafePort(8080, false), /8080/);
    assert.equal(assertSafePort(8080, true), 8080);
    assert.throws(() => parseGateArgs(['--port', '8080']), /8080/);
    assert.throws(() => parseGateArgs(['--base', 'http://127.0.0.1:8080']), /8080/);

    const gateOpts = parseGateArgs(['--auth', '--port', '18399']);
    assert.equal(gateOpts.set, 'v2-gate');
    assert.equal(gateOpts.auth, true);
    assert.equal(gateOpts.port, 18399);

    const javaArgs = buildJavaArgs({
        jarPath: 'app.jar',
        port: 18399,
        statePath: '/tmp/cutdemo-state.json',
        auth: true,
        allowFallback: false
    });
    assert.ok(javaArgs.includes('--server.port=18399'));
    assert.ok(javaArgs.includes('--cutdemo.state.path=/tmp/cutdemo-state.json'));
    assert.ok(javaArgs.includes('--cutdemo.security.path=/tmp/cutdemo-state.json.security'));
    assert.ok(javaArgs.includes('--cutdemo.audit.path=/tmp/cutdemo-state.json.audit'));
    assert.ok(javaArgs.includes('--cutdemo.seed-demo-data=true'));
    assert.ok(javaArgs.includes('--cutdemo.auth.enabled=true'));
    assert.ok(javaArgs.includes('--packingsolver.fallback.enabled=false'));

    const tmp = mkdtempSync(path.join(os.tmpdir(), 'bench-fp-test-'));
    try {
        mkdirSync(path.join(tmp, 'data', 'cutdemo-state.json.drafts'), { recursive: true });
        writeFileSync(path.join(tmp, 'data', 'cutdemo-state.json'), '{"rolls":[]}');
        const before = captureDataFingerprint(tmp);
        assert.equal(verifyDataFingerprint(before, captureDataFingerprint(tmp)).clean, true);
        writeFileSync(path.join(tmp, 'data', 'cutdemo-state.json'), '{"rolls":[1]}');
        const after = verifyDataFingerprint(before, captureDataFingerprint(tmp));
        assert.equal(after.clean, false);
        assert.match(after.mismatches[0], /stateSha256/);
    } finally {
        rmSync(tmp, { recursive: true, force: true });
    }
});

test('captureDataFingerprint 跳过 *.lock 锁文件并捕获 EBUSY/EACCES 安全回退', () => {
    const tmp = mkdtempSync(path.join(os.tmpdir(), 'bench-lock-hook-'));
    try {
        const dataDir = path.join(tmp, 'data');
        const draftsDir = path.join(dataDir, 'cutdemo-state.json.drafts');
        const jobsDir = path.join(dataDir, 'cutdemo-state.json.jobs');
        const secDir = path.join(dataDir, 'cutdemo-state.json.security');
        const auditDir = path.join(dataDir, 'cutdemo-state.json.audit');
        for (const dir of [draftsDir, jobsDir, secDir, auditDir]) {
            mkdirSync(dir, { recursive: true });
        }
        writeFileSync(path.join(dataDir, 'cutdemo-state.json'), '{"rolls":[]}');
        writeFileSync(path.join(draftsDir, 'drafts.lock'), '');
        writeFileSync(path.join(draftsDir, 'd1.json'), '{"id":"d1"}');
        writeFileSync(path.join(jobsDir, 'dispatcher.lock'), '');
        writeFileSync(path.join(secDir, 'users.json'), '{"users":["admin"]}');
        writeFileSync(path.join(auditDir, 'events.jsonl'), '{"event":"boot"}\n');

        const readPaths = [];
        const noLockReadFile = filePath => {
            readPaths.push(filePath);
            if (filePath.toLowerCase().endsWith('.lock')) {
                throw new Error(`should not read .lock file: ${filePath}`);
            }
            return readFileSync(filePath);
        };

        const fp1 = captureDataFingerprint(tmp, { readFile: noLockReadFile });
        assert.equal(readPaths.some(p => p.toLowerCase().endsWith('.lock')), false);
        assert.equal(verifyDataFingerprint(fp1, captureDataFingerprint(tmp, { readFile: noLockReadFile })).clean, true);

        writeFileSync(path.join(draftsDir, 'd1.json'), '{"id":"d1","status":"CONFIRMED"}');
        const fpDraftChanged = verifyDataFingerprint(fp1, captureDataFingerprint(tmp, { readFile: noLockReadFile }));
        assert.equal(fpDraftChanged.clean, false);
        assert.match(fpDraftChanged.mismatches.join('\n'), /draftsFingerprint/);

        const busyTarget = path.join(secDir, 'users.json');
        const makeBusyHook = code => filePath => {
            if (filePath.toLowerCase().endsWith('.lock')) {
                throw new Error(`should not read .lock file: ${filePath}`);
            }
            if (path.resolve(filePath) === path.resolve(busyTarget)) {
                const err = new Error(`${code}: locked`);
                err.code = code;
                throw err;
            }
            return readFileSync(filePath);
        };

        const busyHash = sha256File(busyTarget, null, makeBusyHook('EBUSY'));
        assert.match(busyHash, /^LOCKED:\d+:\d+$/);
        assert.equal(sha256File(path.join(tmp, 'data', 'missing.json')), 'MISSING');

        const fpBusyBefore = captureDataFingerprint(tmp, { readFile: makeBusyHook('EBUSY') });
        const fpAccessSame = captureDataFingerprint(tmp, { readFile: makeBusyHook('EACCES') });
        assert.equal(verifyDataFingerprint(fpBusyBefore, fpAccessSame).clean, true);

        writeFileSync(busyTarget, '{"users":["admin","planner"],"extra":true}');
        const fpBusyResized = captureDataFingerprint(tmp, { readFile: makeBusyHook('EBUSY') });
        const resizedCheck = verifyDataFingerprint(fpBusyBefore, fpBusyResized);
        assert.equal(resizedCheck.clean, false);
        assert.match(resizedCheck.mismatches.join('\n'), /securityFingerprint/);
    } finally {
        rmSync(tmp, { recursive: true, force: true });
    }
});

test('Windows OS 真实 FileStream.Lock 字节锁冲突下 captureDataFingerprint 仍稳定通过', async () => {
    const tmp = mkdtempSync(path.join(os.tmpdir(), 'bench-os-lock-'));
    try {
        const dataDir = path.join(tmp, 'data');
        const draftsDir = path.join(dataDir, 'cutdemo-state.json.drafts');
        const jobsDir = path.join(dataDir, 'cutdemo-state.json.jobs');
        const auditDir = path.join(dataDir, 'cutdemo-state.json.audit');
        for (const dir of [draftsDir, jobsDir, auditDir]) {
            mkdirSync(dir, { recursive: true });
        }
        writeFileSync(path.join(dataDir, 'cutdemo-state.json'), '{"rolls":[]}');
        const draftsLock = path.join(draftsDir, 'drafts.lock');
        const jobsLock = path.join(jobsDir, 'dispatcher.lock');
        const auditLive = path.join(auditDir, 'live.jsonl');
        writeFileSync(draftsLock, 'L');
        writeFileSync(jobsLock, '');
        writeFileSync(auditLive, 'ok\n');

        if (process.platform === 'win32') {
            const psScript = [
                '$ErrorActionPreference = "Stop"',
                '$streams = @()',
                'try {',
                '  foreach ($p in ($env:BENCH_LOCK_TARGETS -split ";")) {',
                '    $fs = [System.IO.File]::Open($p, "Open", "ReadWrite", "ReadWrite")',
                '    $fs.Lock(0, 1024)',
                '    $streams += $fs',
                '  }',
                '  [Console]::Out.WriteLine("LOCKED")',
                '  [Console]::Out.Flush()',
                '  [void][Console]::In.ReadLine()',
                '} finally {',
                '  foreach ($fs in $streams) { try { $fs.Dispose() } catch {} }',
                '}'
            ].join('; ');

            const child = spawn('powershell', ['-NoProfile', '-Command', psScript], {
                env: {
                    ...process.env,
                    BENCH_LOCK_TARGETS: [draftsLock, jobsLock, auditLive].join(';')
                },
                stdio: ['pipe', 'pipe', 'pipe']
            });

            try {
                await new Promise((resolve, reject) => {
                    const timer = setTimeout(() => reject(new Error('等待 PowerShell 加锁超时')), 10000);
                    let buf = '';
                    let errBuf = '';
                    child.stderr.on('data', chunk => { errBuf += chunk.toString(); });
                    child.stdout.on('data', chunk => {
                        buf += chunk.toString();
                        if (buf.includes('LOCKED')) {
                            clearTimeout(timer);
                            resolve();
                        }
                    });
                    child.once('exit', code => {
                        clearTimeout(timer);
                        reject(new Error(`PowerShell 提前退出 (code=${code}): ${errBuf}`));
                    });
                });

                assert.throws(() => readFileSync(auditLive), err => err?.code === 'EBUSY');
                const before = captureDataFingerprint(tmp);
                const after = captureDataFingerprint(tmp);
                assert.equal(verifyDataFingerprint(before, after).clean, true);
                assert.notEqual(before.draftsFingerprint, 'MISSING');
                assert.notEqual(before.jobsFingerprint, 'MISSING');
                assert.notEqual(before.auditFingerprint, 'MISSING');
            } finally {
                if (child.exitCode == null) {
                    try { child.stdin.write('\n'); child.stdin.end(); } catch {}
                    await new Promise(resolve => {
                        const timer = setTimeout(() => {
                            try { child.kill(); } catch {}
                            resolve();
                        }, 5000);
                        child.once('exit', () => {
                            clearTimeout(timer);
                            resolve();
                        });
                    });
                }
            }
        } else {
            const fp1 = captureDataFingerprint(tmp);
            const permHook = filePath => {
                if (path.resolve(filePath) === path.resolve(auditLive)) {
                    const err = new Error('EPERM: locked');
                    err.code = 'EPERM';
                    throw err;
                }
                return readFileSync(filePath);
            };
            const fp2 = captureDataFingerprint(tmp, { readFile: permHook });
            assert.notEqual(fp1.draftsFingerprint, 'MISSING');
            assert.notEqual(fp2.auditFingerprint, 'MISSING');
            assert.notEqual(directoryFingerprint(draftsDir), 'MISSING');
        }
    } finally {
        rmSync(tmp, { recursive: true, force: true });
    }
});

test('gate.mjs 探测 cutkernel_* 二进制并正确路由 cutkernel 预期引擎', () => {
    const tmp = mkdtempSync(path.join(os.tmpdir(), 'bench-cutkernel-detect-'));
    try {
        const solverDir = path.join(tmp, 'data', 'solver');
        mkdirSync(solverDir, { recursive: true });
        const ext = process.platform === 'win32' ? '.exe' : '';
        const ckRect = path.join(solverDir, `cutkernel_guillotine${ext}`);
        const ckIrreg = path.join(solverDir, `cutkernel_irregular${ext}`);
        writeFileSync(ckRect, 'stub');
        writeFileSync(ckIrreg, 'stub');

        const detected = detectNativeSolvers(tmp);
        assert.equal(detected.cutkernelGuillotinePath, ckRect);
        assert.equal(detected.cutkernelIrregularPath, ckIrreg);
        assert.equal(detected.rectSolverPath, null);
        assert.equal(detected.irregularSolverPath, null);

        const javaArgs = buildJavaArgs({
            jarPath: 'app.jar',
            port: 18399,
            statePath: '/tmp/cutdemo-state.json',
            ...detected
        });
        assert.ok(javaArgs.includes(`--cutkernel.guillotine.executable.path=${ckRect}`));
        assert.ok(javaArgs.includes(`--cutkernel.irregular.executable.path=${ckIrreg}`));

        assert.equal(expectedEngine(problem('guillotine-cutkernel').body), 'cutkernel-guillotine');
        assert.equal(expectedEngine(problem('contour14-cutkernel').body), 'cutkernel-irregular');

        const ckReady = [
            { id: 'cutkernel-guillotine', available: true },
            { id: 'cutkernel-irregular', available: true },
            { id: 'packingsolver', available: true },
            { id: 'packingsolver-irregular', available: true },
            { id: 'javaguillotine', available: true },
            { id: 'deepnest', available: true }
        ];
        assert.equal(expectedEngine(problem('scenario4').body, ckReady), 'cutkernel-guillotine');
        assert.equal(expectedEngine(problem('contour14').body, ckReady), 'cutkernel-irregular');
        assert.equal(expectedEngine(problem('multi-material-relay').body, ckReady), 'cutkernel-guillotine');
        assert.equal(expectedEngine(problem('contour-holes-16').body, ckReady), 'cutkernel-irregular');
        assert.equal(
            expectedEngine({ ...problem('contour-holes-16').body, engine: 'packingsolver-irregular' }, ckReady),
            'cutkernel-irregular'
        );
    } finally {
        rmSync(tmp, { recursive: true, force: true });
    }
});

test('measure 结合服务可用引擎列表解析异形与带孔题目的预期引擎', () => {
    const ckReady = [
        { id: 'cutkernel-irregular', available: true },
        { id: 'deepnest', available: true }
    ];
    const deepnestOnly = [
        { id: 'deepnest', available: true }
    ];

    const c14 = prepare('contour14');
    const c14Ok = measure(c14, 200, {
        status: 'FEASIBLE',
        engine: 'cutkernel-irregular',
        elapsedMs: 120,
        placements: Array.from({ length: 14 }, (_, i) => ({ id: i + 1, x: 0, y: 0, shape: { width: 100, height: 100 } })),
        cuts: [],
        metrics: { processingAreaMm2: 2.56e6, pieceAreaMm2: 1.76e6 }
    }, 150, { availableEngines: ckReady });
    assert.equal(c14Ok.ok, true);
    assert.deepEqual(c14Ok.issues, []);

    const h16 = prepare('contour-holes-16');
    const h16Area = h16.body.parts.reduce((sum, p) => sum + p.quantity * netShapeArea(p.shape), 0);
    const h16Ok = measure(h16, 200, {
        status: 'FEASIBLE',
        engine: 'cutkernel-irregular',
        elapsedMs: 300,
        placements: Array.from({ length: 16 }, (_, i) => ({ id: i + 1, x: 0, y: 0, shape: { width: 100, height: 100 } })),
        cuts: [],
        metrics: { processingAreaMm2: 5.28e6, pieceAreaMm2: h16Area }
    }, 320, { availableEngines: ckReady });
    assert.equal(h16Ok.ok, true);
    assert.deepEqual(h16Ok.issues, []);

    const c14Mismatch = measure(c14, 200, {
        status: 'FEASIBLE',
        engine: 'cutkernel-irregular',
        elapsedMs: 120,
        placements: [],
        cuts: [],
        metrics: { processingAreaMm2: 2.56e6, pieceAreaMm2: 0 }
    }, 150, { availableEngines: deepnestOnly });
    assert.equal(c14Mismatch.ok, false);
    assert.match(c14Mismatch.issues.join(','), /预期 deepnest/);

    const explicitOk = measure(c14, 200, {
        status: 'FEASIBLE',
        engine: 'cutkernel-irregular',
        elapsedMs: 120,
        placements: [],
        cuts: [],
        metrics: { processingAreaMm2: 2.56e6, pieceAreaMm2: 0 }
    }, 150, { expectedEngine: 'cutkernel-irregular' });
    assert.equal(explicitOk.ok, true);
});

test('NK-B10: compare 脚本兼容相对路径与大小写差异的入口判断，且 measure 兜底缺失 shape.height', async () => {
    const compareUrl = new URL('./cutkernel-compare.mjs', import.meta.url).href;
    const irregularCompareUrl = new URL('./cutkernel-irregular-compare.mjs', import.meta.url).href;

    assert.equal(isCompareEntrypoint('benchmark/cutkernel-compare.mjs', compareUrl), true);
    assert.equal(isIrregularCompareEntrypoint('benchmark/cutkernel-irregular-compare.mjs', irregularCompareUrl), true);
    assert.equal(isCompareEntrypoint('benchmark/other.mjs', compareUrl), false);
    if (process.platform === 'win32') {
        const abs = path.resolve('benchmark/cutkernel-compare.mjs');
        const swappedCase = abs[0] === abs[0].toUpperCase() ? abs[0].toLowerCase() + abs.slice(1) : abs[0].toUpperCase() + abs.slice(1);
        assert.equal(isCompareEntrypoint(swappedCase, compareUrl, 'win32'), true);
    }

    const helpCheck = await new Promise((resolve, reject) => {
        const child = spawn(process.execPath, ['benchmark/cutkernel-compare.mjs', '--help'], { stdio: ['ignore', 'pipe', 'pipe'] });
        let stdout = '';
        let stderr = '';
        child.stdout.on('data', d => { stdout += d.toString(); });
        child.stderr.on('data', d => { stderr += d.toString(); });
        child.once('error', reject);
        child.once('exit', code => resolve({ code, stdout, stderr }));
    });
    assert.equal(helpCheck.code, 0);
    assert.match(helpCheck.stdout, /cutkernel-compare\.mjs/);

    const contProblem = {
        body: {
            timeLimitSeconds: 5,
            process: { feedMode: 'CONTINUOUS' },
            parts: [{ id: 1, quantity: 2, shape: { kind: 'RECTANGLE', width: 100, height: 50 } }]
        }
    };
    const measured = measure(contProblem, 200, {
        status: 'FEASIBLE',
        engine: 'cutkernel-guillotine',
        elapsedMs: 10,
        placements: [
            { id: 1, x: 0, y: 120 },
            { id: 2, x: 100, y: 80, shape: {} }
        ],
        cuts: [],
        metrics: { processingAreaMm2: 10000, pieceAreaMm2: 10000 }
    }, 15, { expectedEngine: 'cutkernel-guillotine' });
    assert.equal(measured.ok, true);
    assert.equal(measured.usedLengthMm, 120);
});

const FROZEN_THRESHOLD_FLOORS = Object.freeze({
    guillotine: { minUtilization: 50.0, maxElapsedMs: 5000, minPlacedRatio: 1.0 },
    'guillotine-java': { minUtilization: 50.0, maxElapsedMs: 5000, minPlacedRatio: 1.0 },
    contour14: { minUtilization: 75.0, maxElapsedMs: 6000, minPlacedRatio: 1.0 },
    'contour14-native': { minUtilization: 40.0, maxElapsedMs: 6000, minPlacedRatio: 1.0 },
    'contour-holes-16': { minUtilization: 40.0, maxElapsedMs: 12000, minPlacedRatio: 1.0 },
    'nesting-2d-job': { minUtilization: 50.0, maxElapsedMs: 6000, minPlacedRatio: 1.0 },
    'slitting-basic': { minUtilization: 88.0, maxElapsedMs: 9000, minPlacedRatio: 1.0, maxOverproduced: 6 },
    'multi-material-relay': { minUtilization: 74.0, maxElapsedMs: 16000, minPlacedRatio: 1.0, minRemnantPlaced: 5, minRelayRolls: 2 },
    contour200: { minUtilization: 45.0, maxElapsedMs: 25000 },
    scenario1: { minUtilization: 68.0, maxElapsedMs: 6000, minPlacedRatio: 0.1 },
    scenario2: { minUtilization: 85.0, maxElapsedMs: 6000, minPlacedRatio: 0.3 },
    scenario3: { minUtilization: 52.0, maxElapsedMs: 6000, minPlacedRatio: 1.0 },
    scenario4: { minUtilization: 65.0, maxElapsedMs: 6000, minPlacedRatio: 0.25 },
    'scenario4-java': { minUtilization: 75.0, maxElapsedMs: 6000, minPlacedRatio: 0.25 },
    scenario5: { minUtilization: 84.0, maxElapsedMs: 6000, minPlacedRatio: 0.5 },
    scenario6: { minUtilization: 85.0, maxElapsedMs: 6000, minPlacedRatio: 0.2 },
    scenario7: { minUtilization: 80.0, maxElapsedMs: 6000, minPlacedRatio: 0.35 },
    scenario8: { minUtilization: 15.0, maxElapsedMs: 6000, minPlacedRatio: 0.7 },
    synthetic2000: { minUtilization: 75.0, maxElapsedMs: 25000 },
    synthetic10000: { minUtilization: 70.0, maxElapsedMs: 25000 },
});

function assertThresholdFloorsNotWeakened(config, floors = FROZEN_THRESHOLD_FLOORS) {
    assert.ok(config && typeof config.problems === 'object', 'thresholds.json 缺少 problems');
    for (const [name, floor] of Object.entries(floors)) {
        const rule = config.problems[name];
        assert.ok(rule, `thresholds.json 严禁删除冻结基线题目：${name}`);
        assert.ok(
            typeof rule.minUtilization === 'number' && rule.minUtilization >= floor.minUtilization,
            `${name}.minUtilization (${rule.minUtilization}) 严禁低于冻结基线 ${floor.minUtilization}`
        );
        assert.ok(
            typeof rule.maxElapsedMs === 'number' && rule.maxElapsedMs <= floor.maxElapsedMs,
            `${name}.maxElapsedMs (${rule.maxElapsedMs}) 严禁放宽超过冻结基线 ${floor.maxElapsedMs}`
        );
        if (floor.minPlacedRatio != null) {
            assert.ok(
                typeof rule.minPlacedRatio === 'number' && rule.minPlacedRatio >= floor.minPlacedRatio,
                `${name}.minPlacedRatio (${rule.minPlacedRatio}) 严禁低于冻结基线 ${floor.minPlacedRatio}`
            );
        }
        if (floor.minRemnantPlaced != null) {
            assert.ok(
                typeof rule.minRemnantPlaced === 'number' && rule.minRemnantPlaced >= floor.minRemnantPlaced,
                `${name}.minRemnantPlaced (${rule.minRemnantPlaced}) 严禁低于冻结基线 ${floor.minRemnantPlaced}`
            );
        }
        if (floor.minRelayRolls != null) {
            assert.ok(
                typeof rule.minRelayRolls === 'number' && rule.minRelayRolls >= floor.minRelayRolls,
                `${name}.minRelayRolls (${rule.minRelayRolls}) 严禁低于冻结基线 ${floor.minRelayRolls}`
            );
        }
        if (floor.maxOverproduced != null) {
            assert.ok(
                typeof rule.maxOverproduced === 'number' && rule.maxOverproduced <= floor.maxOverproduced,
                `${name}.maxOverproduced (${rule.maxOverproduced}) 严禁放宽超过冻结基线 ${floor.maxOverproduced}`
            );
        }
    }
}

test('thresholds.json 冻结质量与耗时基线严禁静默弱化', () => {
    const config = JSON.parse(readFileSync(new URL('./thresholds.json', import.meta.url), 'utf8'));
    assertThresholdFloorsNotWeakened(config);

    // 负向防作弊探针：任一关键下限被压低或耗时/超产上限被放宽均须拦截
    const clone = () => structuredClone(config);
    const loweredUtil = clone();
    loweredUtil.problems['slitting-basic'].minUtilization = 87.9;
    assert.throws(() => assertThresholdFloorsNotWeakened(loweredUtil), /minUtilization/);

    const loweredPlaced = clone();
    loweredPlaced.problems.guillotine.minPlacedRatio = 0.99;
    assert.throws(() => assertThresholdFloorsNotWeakened(loweredPlaced), /minPlacedRatio/);

    const loweredRemnant = clone();
    loweredRemnant.problems['multi-material-relay'].minRemnantPlaced = 4;
    assert.throws(() => assertThresholdFloorsNotWeakened(loweredRemnant), /minRemnantPlaced/);

    const loweredRelay = clone();
    loweredRelay.problems['multi-material-relay'].minRelayRolls = 1;
    assert.throws(() => assertThresholdFloorsNotWeakened(loweredRelay), /minRelayRolls/);

    const raisedElapsed = clone();
    raisedElapsed.problems.contour14.maxElapsedMs = 6001;
    assert.throws(() => assertThresholdFloorsNotWeakened(raisedElapsed), /maxElapsedMs/);

    const raisedOver = clone();
    raisedOver.problems['slitting-basic'].maxOverproduced = 7;
    assert.throws(() => assertThresholdFloorsNotWeakened(raisedOver), /maxOverproduced/);

    const deletedProblem = clone();
    delete deletedProblem.problems.scenario8;
    assert.throws(() => assertThresholdFloorsNotWeakened(deletedProblem), /scenario8/);
});
