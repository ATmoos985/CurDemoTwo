#!/usr/bin/env node
// 双自主 C++20 排样内核极限压测脚本：覆盖直刀 CLI、异形 CLI 与 8080 HTTP 高并发风暴。
// 严格纯只读计算，不修改任何正式库存数据，临时文件结束后自动清理。
import { parseArgs } from 'node:util';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { netShapeArea, polygonWithHoles as polygon, problem } from './problems.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, '..');
const GUILLOTINE_EXE = path.join(REPO_ROOT, 'data', 'solver', process.platform === 'win32' ? 'cutkernel_guillotine.exe' : 'cutkernel_guillotine');
const IRREGULAR_EXE = path.join(REPO_ROOT, 'data', 'solver', process.platform === 'win32' ? 'cutkernel_irregular.exe' : 'cutkernel_irregular');

const round = (v, d = 2) => Math.round(v * 10 ** d) / 10 ** d;

function mulberry32(seed) {
    let a = seed >>> 0;
    return () => {
        a |= 0;
        a = (a + 0x6d2b79f5) | 0;
        let t = Math.imul(a ^ (a >>> 15), 1 | a);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

function normalizePts(rawPts) {
    const minX = Math.min(...rawPts.map(p => p.x));
    const minY = Math.min(...rawPts.map(p => p.y));
    return rawPts.map(p => ({ x: round(p.x - minX, 2), y: round(p.y - minY, 2) }));
}

function rotatePts(pts, deg) {
    const rad = (deg * Math.PI) / 180;
    const c = Math.cos(rad);
    const s = Math.sin(rad);
    return normalizePts(pts.map(p => ({ x: p.x * c - p.y * s, y: p.x * s + p.y * c })));
}

function bboxOf(pts) {
    const xs = pts.map(p => p.x);
    const ys = pts.map(p => p.y);
    return {
        minX: Math.min(...xs),
        maxX: Math.max(...xs),
        minY: Math.min(...ys),
        maxY: Math.max(...ys),
        width: round(Math.max(...xs) - Math.min(...xs), 2),
        height: round(Math.max(...ys) - Math.min(...ys), 2)
    };
}

function polygonAreaMm2(pts) {
    let s = 0;
    for (let i = 0; i < pts.length; i++) {
        const a = pts[i];
        const b = pts[(i + 1) % pts.length];
        s += a.x * b.y - b.x * a.y;
    }
    return Math.abs(s) * 0.5;
}

function makeOri(outerPts, holesPts, angleDeg) {
    const rad = (angleDeg * Math.PI) / 180;
    const c = Math.cos(rad);
    const s = Math.sin(rad);
    const rotRaw = pts => pts.map(p => ({ x: p.x * c - p.y * s, y: p.x * s + p.y * c }));
    const rOuter = rotRaw(outerPts);
    const minX = Math.min(...rOuter.map(p => p.x));
    const minY = Math.min(...rOuter.map(p => p.y));
    const shift = pts => pts.map(p => ({ x: round(p.x - minX, 2), y: round(p.y - minY, 2) }));
    const shiftedOuter = shift(rOuter);
    const shiftedHoles = (holesPts || []).map(h => shift(rotRaw(h)));
    const bb = bboxOf(shiftedOuter);
    return {
        angleDeg,
        width: bb.width,
        height: bb.height,
        outer: shiftedOuter,
        holes: shiftedHoles,
        anchorX: 0,
        anchorY: 0
    };
}

function nestBodyToGuillotineCli(body, timeLimitMs, extra = {}) {
    const U = 10; // 0.1 mm
    const trimStart = Math.round((body.process?.trimStart ?? 0) * U);
    const rollW = Math.round(body.material.shape.width * U);
    const rollH = Math.round(body.material.shape.height * U) - trimStart;
    const fab = body.material.fabricRule ?? {};
    const leftSel = Math.round((fab.leftSelvedgeMm ?? 0) * U);
    const rightSel = Math.round((fab.rightSelvedgeMm ?? 0) * U);

    const defects = (body.material.exclusions ?? []).map(ex => ({
        id: ex.id,
        x: Math.round(ex.x * U),
        y: Math.round(ex.y * U) - trimStart,
        w: Math.round(ex.shape.width * U),
        h: Math.round(ex.shape.height * U)
    })).filter(d => d.w > 0 && d.h > 0 && d.y + d.h > 0 && d.y < rollH);

    const itemTypes = body.parts.map((part, idx) => {
        const rule = part.rule ?? {};
        const allowAux = Boolean(fab.allowAuxiliaryInSelvedge && rule.role === 'AUXILIARY');
        const minX = allowAux ? 0 : leftSel;
        const maxX = allowAux ? rollW : Math.max(minX, rollW - rightSel);
        return {
            typeId: part.id ?? (idx + 1),
            w: Math.round(part.shape.width * U),
            h: Math.round(part.shape.height * U),
            qty: part.quantity,
            allowRotation: Boolean(part.allowRotation),
            minX,
            maxX,
            useExplicitHardDefects: false,
            hardDefectIds: [],
            patternMatchX: false,
            patternMatchY: Boolean(rule.patternMatch && (fab.repeatYMm ?? 0) > 0),
            patternPeriodX: 0,
            patternPeriodY: Math.round((fab.repeatYMm ?? 0) * U),
            patternPhaseX: 0,
            patternPhaseY: Math.round((fab.phaseYMm ?? 0) * U),
            patternAnchorX0: 0,
            patternAnchorY0: Math.round((rule.patternAnchorYMm ?? 0) * U),
            patternAnchorX90: 0,
            patternAnchorY90: Math.round((rule.patternAnchorYMm ?? 0) * U),
            patternTolerance: Math.round((rule.patternToleranceMm ?? 1.0) * U)
        };
    });

    return {
        schemaVersion: '1',
        timeLimitMs,
        threads: 0,
        rollW,
        rollH,
        horizontalFirst: (body.process?.firstStageOrientation ?? 'horizontal') !== 'vertical',
        continuesAfterRegion: Boolean(body.material?.continuesAfterRegion),
        rightOrigin: false,
        mirrorY: false,
        trimStart,
        physicalRollH: rollH + trimStart,
        kerf: Math.round((body.process?.kerf ?? 0) * U),
        pieceGap: Math.round((body.process?.pieceGap ?? 0) * U),
        minReusableW: 0,
        minReusableH: 0,
        defects,
        itemTypes,
        ...extra
    };
}

function buildGuillotineStressCases() {
    // 1. g-fast-200ms
    const s4 = problem('scenario4').body;
    // 2. g-fast-500ms
    const syn200 = problem('synthetic200').body;
    // 3. g-scale-5000 (~50 规格 x 100 件 = 5000 件)
    const rng5k = mulberry32(2026112901);
    const parts5k = [];
    let area5k = 0;
    for (let i = 0; i < 50; i++) {
        const w = 120 + Math.floor(rng5k() * 48) * 10;
        const h = 150 + Math.floor(rng5k() * 65) * 10;
        const qty = 100;
        parts5k.push({ id: i + 1, name: `S5K-${i + 1}`, shape: { type: 'RECTANGLE', width: w, height: h }, quantity: qty, allowRotation: i % 3 !== 0 });
        area5k += w * h * qty;
    }
    const len5k = Math.round(area5k / (2000 * 0.96));
    const body5k = {
        schemaVersion: '1', unit: 'mm', engine: 'cutkernel-guillotine', timeLimitSeconds: 5,
        material: { id: 'STRESS-5K', shape: { type: 'RECTANGLE', width: 2000, height: len5k }, continuesAfterRegion: true,
            exclusions: [{ id: 1, x: 500, y: Math.round(len5k * 0.35), shape: { type: 'RECTANGLE', width: 80, height: 100 }, clearance: 0 }] },
        parts: parts5k,
        process: { mode: 'GUILLOTINE', feedMode: 'CONTINUOUS', firstStageOrientation: 'horizontal', kerf: 0, pieceGap: 0 }
    };

    // 4. g-scale-10000 (100 规格 x 100 件 = 10000 件)
    const rng10k = mulberry32(2026112902);
    const parts10k = [];
    let area10k = 0;
    for (let i = 0; i < 100; i++) {
        const w = 100 + Math.floor(rng10k() * 45) * 10;
        const h = 120 + Math.floor(rng10k() * 60) * 10;
        const qty = 100;
        parts10k.push({ id: i + 1, name: `S10K-${i + 1}`, shape: { type: 'RECTANGLE', width: w, height: h }, quantity: qty, allowRotation: i % 2 === 0 });
        area10k += w * h * qty;
    }
    const len10k = Math.round(area10k / (2200 * 0.96));
    const body10k = {
        schemaVersion: '1', unit: 'mm', engine: 'cutkernel-guillotine', timeLimitSeconds: 8,
        material: { id: 'STRESS-10K', shape: { type: 'RECTANGLE', width: 2200, height: len10k }, continuesAfterRegion: true,
            exclusions: [{ id: 1, x: 800, y: Math.round(len10k * 0.3), shape: { type: 'RECTANGLE', width: 90, height: 120 }, clearance: 0 }] },
        parts: parts10k,
        process: { mode: 'GUILLOTINE', feedMode: 'CONTINUOUS', firstStageOrientation: 'horizontal', kerf: 0, pieceGap: 0 }
    };

    // 5 & 6: distinct 1000 & distinct 2000
    const dist1000 = problem('distinct1000').body;
    const dist2000 = problem('distinct2000').body;

    // 7. g-curtain-heavy-500: 500 件 + kerf=3 + pieceGap=2 + 布边 + repeatY=640 + 6 处混合硬软疵点
    const rngCurt = mulberry32(2026112903);
    const partsCurt = [];
    for (let i = 0; i < 20; i++) {
        const w = 220 + Math.floor(rngCurt() * 25) * 20;
        const h = 320 + Math.floor(rngCurt() * 20) * 20;
        partsCurt.push({
            id: i + 1,
            name: `Curt-${i + 1}`,
            shape: { type: 'RECTANGLE', width: w, height: h },
            quantity: 25,
            allowRotation: i % 2 === 0,
            rule: { role: 'MAIN', patternMatch: true, patternAnchorYMm: 0, patternToleranceMm: 1.0 }
        });
    }
    const bodyCurt = {
        schemaVersion: '1', unit: 'mm', engine: 'cutkernel-guillotine', timeLimitSeconds: 6,
        material: {
            id: 'STRESS-CURTAIN-500',
            shape: { type: 'RECTANGLE', width: 2400, height: 60000 },
            continuesAfterRegion: true,
            fabricRule: { leftSelvedgeMm: 25, rightSelvedgeMm: 25, allowAuxiliaryInSelvedge: false, repeatYMm: 640, phaseYMm: 0 },
            exclusions: [
                { id: 1, x: 400, y: 3200, shape: { type: 'RECTANGLE', width: 80, height: 80 }, clearance: 0 },
                { id: 2, x: 1600, y: 9500, shape: { type: 'RECTANGLE', width: 100, height: 60 }, clearance: 0 },
                { id: 3, x: 900, y: 18000, shape: { type: 'RECTANGLE', width: 70, height: 90 }, clearance: 0 },
                { id: 4, x: 1850, y: 27000, shape: { type: 'RECTANGLE', width: 110, height: 70 }, clearance: 0 },
                { id: 5, x: 600, y: 38000, shape: { type: 'RECTANGLE', width: 90, height: 110 }, clearance: 0 },
                { id: 6, x: 1300, y: 49000, shape: { type: 'RECTANGLE', width: 120, height: 80 }, clearance: 0 }
            ]
        },
        parts: partsCurt,
        process: { mode: 'GUILLOTINE', feedMode: 'CONTINUOUS', firstStageOrientation: 'horizontal', kerf: 3, pieceGap: 2 }
    };
    const cliCurt = nestBodyToGuillotineCli(bodyCurt, 6000);
    // 2处设为仅软瑕疵（部分规格允许忽略 ids 4,6）
    for (let i = 0; i < cliCurt.itemTypes.length; i++) {
        cliCurt.itemTypes[i].useExplicitHardDefects = true;
        cliCurt.itemTypes[i].hardDefectIds = (i % 2 === 0) ? [1, 2, 3, 5] : [1, 2, 3, 4, 5, 6];
    }

    return [
        { name: 'g-fast-200ms', desc: '74件经典极速(200ms)', req: nestBodyToGuillotineCli(s4, 200) },
        { name: 'g-fast-500ms', desc: '200件短时限(500ms)', req: nestBodyToGuillotineCli(syn200, 500) },
        { name: 'g-scale-5000', desc: '5000件大批量(50规格×100)', req: nestBodyToGuillotineCli(body5k, 5000) },
        { name: 'g-scale-10000', desc: '10000件上限(100规格×100)', req: nestBodyToGuillotineCli(body10k, 8000) },
        { name: 'g-distinct-1000', desc: '1000种全异规格', req: nestBodyToGuillotineCli(dist1000, 8000) },
        { name: 'g-distinct-2000', desc: '2000种全异规格', req: nestBodyToGuillotineCli(dist2000, 8000) },
        { name: 'g-curtain-heavy-500', desc: '500件重约束窗帘', req: cliCurt }
    ];
}

function validateGuillotineResult(req, res) {
    const errs = [];
    if (res.status !== 'FEASIBLE') errs.push(`status=${res.status}`);
    const typeMap = new Map(req.itemTypes.map(it => [it.typeId, it]));
    const countMap = new Map();
    const minSep = Math.max(req.kerf, req.pieceGap, 2 * Math.ceil(req.kerf / 2));
    const placed = res.pieces ?? [];

    for (let i = 0; i < placed.length; i++) {
        const p = placed[i];
        const it = typeMap.get(p.typeId);
        if (!it) { errs.push(`未知typeId=${p.typeId}`); break; }
        countMap.set(p.typeId, (countMap.get(p.typeId) ?? 0) + 1);
        const expW = p.rotated ? it.h : it.w;
        const expH = p.rotated ? it.w : it.h;
        if (p.w !== expW || p.h !== expH) { errs.push(`尺寸不符#${i}`); break; }
        if (p.x < 0 || p.y < 0 || p.x + p.w > req.rollW || p.y + p.h > req.rollH) {
            errs.push(`越界#${i}: (${p.x},${p.y},${p.w},${p.h}) vs (${req.rollW},${req.rollH})`);
            break;
        }
        if (p.x < it.minX || p.x + p.w > it.maxX) {
            errs.push(`布边越界#${i}`); break;
        }
        for (const d of req.defects) {
            if (it.useExplicitHardDefects && !it.hardDefectIds.includes(d.id)) continue;
            if (p.x < d.x + d.w && p.x + p.w > d.x && p.y < d.y + d.h && p.y + p.h > d.y) {
                errs.push(`命中硬疵点d=${d.id}`); break;
            }
        }
        if (it.patternMatchY && it.patternPeriodY > 0) {
            const anchor = p.rotated ? it.patternAnchorY90 : it.patternAnchorY0;
            const physY = p.y + req.trimStart;
            const rawDiff = (((physY + anchor - it.patternPhaseY) % it.patternPeriodY) + it.patternPeriodY) % it.patternPeriodY;
            const diff = Math.min(rawDiff, it.patternPeriodY - rawDiff);
            if (diff > it.patternTolerance) {
                errs.push(`对花超差 diff=${diff} > ${it.patternTolerance}`); break;
            }
        }
    }
    for (const [tid, cnt] of countMap) {
        if (cnt > (typeMap.get(tid)?.qty ?? 0)) { errs.push(`超产typeId=${tid}`); break; }
    }
    // 扫描线 X 排序检查重叠与间距
    if (errs.length === 0 && placed.length > 1) {
        const sorted = [...placed].sort((a, b) => a.x - b.x);
        for (let i = 0; i < sorted.length; i++) {
            const a = sorted[i];
            const ax2 = a.x + a.w + minSep;
            for (let j = i + 1; j < sorted.length; j++) {
                const b = sorted[j];
                if (b.x >= ax2) break;
                if (a.y < b.y + b.h + minSep && b.y < a.y + a.h + minSep) {
                    errs.push(`重叠或间距不足 between ${i}&${j}`);
                    break;
                }
            }
            if (errs.length > 0) break;
        }
    }
    return errs;
}

function buildIrregularGarmentTemplate(rng, kind) {
    if (kind === 0) {
        return [
            { x: 0, y: 60 }, { x: 140, y: 0 }, { x: 460, y: 0 }, { x: 600, y: 60 },
            { x: 600, y: 200 }, { x: 500, y: 220 }, { x: 500, y: 360 }, { x: 100, y: 360 },
            { x: 100, y: 220 }, { x: 0, y: 200 }
        ];
    }
    if (kind === 1) {
        return [
            { x: 0, y: 110 }, { x: 90, y: 30 }, { x: 200, y: 0 }, { x: 300, y: 0 },
            { x: 410, y: 30 }, { x: 500, y: 110 }, { x: 440, y: 280 }, { x: 280, y: 260 },
            { x: 220, y: 260 }, { x: 60, y: 280 }
        ];
    }
    if (kind === 2) {
        return [
            { x: 0, y: 0 }, { x: 380, y: 0 }, { x: 380, y: 140 },
            { x: 150, y: 140 }, { x: 150, y: 360 }, { x: 0, y: 360 }
        ];
    }
    const w = 180 + Math.floor(rng() * 140);
    const h = 160 + Math.floor(rng() * 140);
    const notchW = Math.round(w * (0.3 + rng() * 0.2));
    const notchH = Math.round(h * (0.3 + rng() * 0.25));
    return [
        { x: 0, y: 0 }, { x: w, y: 0 }, { x: w, y: notchH },
        { x: notchW, y: notchH }, { x: notchW, y: h }, { x: 0, y: h }
    ];
}

function buildDirty512Outer() {
    const cx = 180, cy = 175;
    const pts = [];
    const collinearCount = 48;
    pts.push({ x: 60, y: 20 });
    for (let k = 1; k <= collinearCount; k++) {
        pts.push({ x: round(60 + (240 * k) / (collinearCount + 1), 2), y: 20 });
    }
    pts.push({ x: 300, y: 20 });
    const startAngle = Math.atan2(20 - cy, 300 - cx);
    const endAngle = Math.atan2(20 - cy, 60 - cx) + 2 * Math.PI;
    const rem = 512 - pts.length;
    for (let i = 1; i <= rem; i++) {
        const frac = i / (rem + 1);
        let theta = startAngle + (endAngle - startAngle) * frac;
        if (i === 90 || i === 220 || i === 360) theta += 0.04;
        else if (i === 91 || i === 221 || i === 361) theta -= 0.04;
        const r = (i % 2 === 0 ? 158 : 122) + 17 * Math.sin(4 * theta);
        pts.push({ x: round(cx + r * Math.cos(theta), 2), y: round(cy + r * Math.sin(theta), 2) });
    }
    return normalizePts(pts);
}

function buildIrregularStressCases() {
    const rng = mulberry32(2026112904);
    const rectMat = (w, h) => ([{ x: 0, y: 0 }, { x: w, y: 0 }, { x: w, y: h }, { x: 0, y: h }]);

    // 1. i-fast-1s-mixed40
    const lPts = [{ x: 0, y: 0 }, { x: 500, y: 0 }, { x: 500, y: 200 }, { x: 200, y: 200 }, { x: 200, y: 500 }, { x: 0, y: 500 }];
    const tPts = [{ x: 0, y: 0 }, { x: 480, y: 0 }, { x: 480, y: 160 }, { x: 320, y: 160 }, { x: 320, y: 420 }, { x: 160, y: 420 }, { x: 160, y: 160 }, { x: 0, y: 160 }];
    const triPts = [{ x: 0, y: 0 }, { x: 400, y: 0 }, { x: 0, y: 400 }];
    const recPts = [{ x: 0, y: 0 }, { x: 300, y: 0 }, { x: 300, y: 360 }, { x: 0, y: 360 }];
    const angles4 = [0, 90, 180, 270];
    const reqMixed40 = {
        schemaVersion: '1', mode: 'STRIP_COMPACT', timeLimitMs: 1000, threads: 0,
        materialWidth: 2200, materialHeight: 3200, materialOuter: rectMat(2200, 3200), materialHoles: [],
        pieceGap: 0, kerf: 0, preferRight: false, preferBottom: false,
        exclusions: [
            { id: 1, outer: [{ x: 640, y: 690 }, { x: 780, y: 690 }, { x: 780, y: 810 }, { x: 640, y: 810 }] },
            { id: 2, outer: [{ x: 1490, y: 1390 }, { x: 1610, y: 1390 }, { x: 1610, y: 1530 }, { x: 1490, y: 1530 }] }
        ],
        itemTypes: [lPts, tPts, triPts, recPts].map((pts, idx) => ({
            typeId: idx + 1, qty: 10, netArea: polygonAreaMm2(pts), minX: 0, maxX: 2200,
            useExplicitHardDefects: false, hardDefectIds: [],
            orientations: angles4.map(a => makeOri(pts, [], a))
        }))
    };

    // 2, 3, 4: i-garment-24 / 48 / 80 (STRIP_COMPACT)
    const bodice = buildIrregularGarmentTemplate(rng, 0);
    const sleeve = buildIrregularGarmentTemplate(rng, 1);
    const makeGarmentReq = (totalPieces, matW, matH, timeMs) => {
        const q1 = Math.floor(totalPieces / 2);
        const q2 = totalPieces - q1;
        return {
            schemaVersion: '1', mode: 'STRIP_COMPACT', timeLimitMs: timeMs, threads: 0,
            materialWidth: matW, materialHeight: matH, materialOuter: rectMat(matW, matH), materialHoles: [],
            pieceGap: 0, kerf: 0, preferRight: false, preferBottom: false, exclusions: [],
            itemTypes: [
                { typeId: 1, qty: q1, netArea: polygonAreaMm2(bodice), minX: 0, maxX: matW, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(bodice, [], a)) },
                { typeId: 2, qty: q2, netArea: polygonAreaMm2(sleeve), minX: 0, maxX: matW, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(sleeve, [], a)) }
            ]
        };
    };

    // 5. i-diverse-200-10s: 40 种非凸多边形 × 4 角度 (=160 朝向 > 64) × 5 件 = 200 件
    const diverseItems = [];
    for (let t = 0; t < 40; t++) {
        const pts = buildIrregularGarmentTemplate(rng, t % 4);
        diverseItems.push({
            typeId: t + 1, qty: 5, netArea: polygonAreaMm2(pts), minX: 0, maxX: 2600,
            useExplicitHardDefects: false, hardDefectIds: [],
            orientations: angles4.map(a => makeOri(pts, [], a))
        });
    }
    const reqDiverse200 = {
        schemaVersion: '1', mode: 'KNAPSACK', timeLimitMs: 10000, threads: 0,
        materialWidth: 2600, materialHeight: 8000, materialOuter: rectMat(2600, 8000), materialHoles: [],
        pieceGap: 0, kerf: 0, preferRight: false, preferBottom: false, exclusions: [],
        itemTypes: diverseItems
    };

    // 6. i-holes-32-8s: 32 件含内孔 + 可嵌小件
    const frameOuter = [{ x: 0, y: 0 }, { x: 640, y: 0 }, { x: 640, y: 520 }, { x: 0, y: 520 }];
    const frameHoles = [
        [{ x: 110, y: 110 }, { x: 310, y: 110 }, { x: 310, y: 360 }, { x: 110, y: 360 }],
        [{ x: 360, y: 120 }, { x: 540, y: 120 }, { x: 540, y: 350 }, { x: 360, y: 350 }]
    ];
    const insertTri = [{ x: 0, y: 0 }, { x: 160, y: 0 }, { x: 80, y: 180 }];
    const insertRec = [{ x: 0, y: 0 }, { x: 140, y: 0 }, { x: 140, y: 180 }, { x: 0, y: 180 }];
    const frameNet = polygonAreaMm2(frameOuter) - frameHoles.reduce((s, h) => s + polygonAreaMm2(h), 0);
    const reqHoles32 = {
        schemaVersion: '1', mode: 'STRIP_COMPACT', timeLimitMs: 8000, threads: 0,
        materialWidth: 2200, materialHeight: 4200, materialOuter: rectMat(2200, 4200), materialHoles: [],
        pieceGap: 0, kerf: 0, preferRight: false, preferBottom: false, exclusions: [],
        itemTypes: [
            { typeId: 1, qty: 8, netArea: frameNet, minX: 0, maxX: 2200, useExplicitHardDefects: false, hardDefectIds: [], orientations: [0, 90].map(a => makeOri(frameOuter, frameHoles, a)) },
            { typeId: 2, qty: 12, netArea: polygonAreaMm2(insertTri), minX: 0, maxX: 2200, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(insertTri, [], a)) },
            { typeId: 3, qty: 12, netArea: polygonAreaMm2(insertRec), minX: 0, maxX: 2200, useExplicitHardDefects: false, hardDefectIds: [], orientations: [0, 90].map(a => makeOri(insertRec, [], a)) }
        ]
    };

    // 7. i-dirty-512v-24-8s
    const dirty512 = buildDirty512Outer();
    const reqDirty24 = {
        schemaVersion: '1', mode: 'STRIP_COMPACT', timeLimitMs: 8000, threads: 0,
        materialWidth: 2000, materialHeight: 4200, materialOuter: rectMat(2000, 4200), materialHoles: [],
        pieceGap: 0, kerf: 0, preferRight: false, preferBottom: false, exclusions: [],
        itemTypes: [
            { typeId: 1, qty: 24, netArea: polygonAreaMm2(dirty512), minX: 0, maxX: 2000, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(dirty512, [], a)) }
        ]
    };

    return [
        { name: 'i-fast-1s-mixed40', desc: '40件混合异形极速(1s)', req: reqMixed40 },
        { name: 'i-garment-24-6s', desc: '24件服装唛架(6s)', req: makeGarmentReq(24, 1600, 3600, 6000) },
        { name: 'i-garment-48-8s', desc: '48件中规模服装(8s)', req: makeGarmentReq(48, 1800, 6500, 8000) },
        { name: 'i-garment-80-10s', desc: '80件大规模服装(10s)', req: makeGarmentReq(80, 2000, 9800, 10000) },
        { name: 'i-diverse-200-10s', desc: '40种160朝向×5=200件', req: reqDiverse200 },
        { name: 'i-holes-32-8s', desc: '32件带大内孔+嵌小件', req: reqHoles32 },
        { name: 'i-dirty-512v-24-8s', desc: '24件512顶点微自交脏环', req: reqDirty24 }
    ];
}

function validateIrregularResult(req, res) {
    const errs = [];
    if (res.status !== 'FEASIBLE') errs.push(`status=${res.status}`);
    const typeMap = new Map(req.itemTypes.map(it => [it.typeId, it]));
    const countMap = new Map();
    const placements = res.placements ?? [];
    for (let i = 0; i < placements.length; i++) {
        const p = placements[i];
        const it = typeMap.get(p.typeId);
        if (!it) { errs.push(`未知typeId=${p.typeId}`); break; }
        countMap.set(p.typeId, (countMap.get(p.typeId) ?? 0) + 1);
        const ori = it.orientations.find(o => o.angleDeg === p.angleDeg) ?? it.orientations[0];
        if (!ori) { errs.push(`缺少朝向angle=${p.angleDeg}`); break; }
        const bb = bboxOf(ori.outer);
        const x1 = p.x + bb.minX;
        const x2 = p.x + bb.maxX;
        const y1 = p.y + bb.minY;
        const y2 = p.y + bb.maxY;
        if (x1 < -0.15 || y1 < -0.15 || x2 > req.materialWidth + 0.15 || y2 > req.materialHeight + 0.15) {
            errs.push(`包络越界#${i}: [${x1.toFixed(1)},${x2.toFixed(1)}]x[${y1.toFixed(1)},${y2.toFixed(1)}]`);
            break;
        }
    }
    for (const [tid, cnt] of countMap) {
        if (cnt > (typeMap.get(tid)?.qty ?? 0)) { errs.push(`超产typeId=${tid}`); break; }
    }
    return errs;
}

function runNativeCliWithPeakMemory(exePath, inputPath, outputPath, timeoutMs) {
    if (process.platform === 'win32') {
        const esc = s => s.replace(/'/g, "''");
        const ps = `$ErrorActionPreference='Stop'; `
            + `$sw=[System.Diagnostics.Stopwatch]::StartNew(); `
            + `$psi=New-Object System.Diagnostics.ProcessStartInfo('${esc(exePath)}', '-i "${esc(inputPath)}" -o "${esc(outputPath)}"'); `
            + `$psi.UseShellExecute=$false; $psi.CreateNoWindow=$true; `
            + `$p=[System.Diagnostics.Process]::Start($psi); `
            + `$peak=0L; `
            + `while(-not $p.HasExited){ try{ $p.Refresh(); if($p.PeakWorkingSet64 -gt $peak){$peak=$p.PeakWorkingSet64} }catch{}; Start-Sleep -Milliseconds 15 }; `
            + `$p.WaitForExit(); try{ $p.Refresh(); if($p.PeakWorkingSet64 -gt $peak){$peak=$p.PeakWorkingSet64} }catch{}; `
            + `Write-Output ('EXIT='+$p.ExitCode+' PEAK_KB='+[math]::Round($peak/1024)+' WALL_MS='+$sw.ElapsedMilliseconds)`;
        const r = spawnSync('powershell.exe', ['-NoProfile', '-Command', ps], {
            encoding: 'utf8',
            timeout: timeoutMs + 15000
        });
        const out = String(r.stdout ?? '');
        const exitM = /EXIT=(-?\d+)/.exec(out);
        const peakM = /PEAK_KB=(\d+)/.exec(out);
        const wallM = /WALL_MS=(\d+)/.exec(out);
        return {
            exitCode: exitM ? Number(exitM[1]) : (r.status ?? -1),
            peakRssMb: peakM && Number(peakM[1]) > 0 ? round(Number(peakM[1]) / 1024, 1) : null,
            wallMs: wallM ? Number(wallM[1]) : null
        };
    }
    const t0 = Date.now();
    const r = spawnSync(exePath, ['-i', inputPath, '-o', outputPath], { encoding: 'utf8', timeout: timeoutMs + 15000 });
    return { exitCode: r.status ?? -1, peakRssMb: null, wallMs: Date.now() - t0 };
}

function runGuillotineSuite(workDir) {
    if (!existsSync(GUILLOTINE_EXE)) {
        throw new Error(`找不到自主直刀可执行文件：${GUILLOTINE_EXE}`);
    }
    const cases = buildGuillotineStressCases();
    const rows = [];
    for (const c of cases) {
        const inPath = path.join(workDir, `${c.name}.in.json`);
        const outPath = path.join(workDir, `${c.name}.out.json`);
        writeFileSync(inPath, JSON.stringify(c.req));
        const proc = runNativeCliWithPeakMemory(GUILLOTINE_EXE, inPath, outPath, c.req.timeLimitMs);
        let parsed = null;
        if (existsSync(outPath)) {
            try { parsed = JSON.parse(readFileSync(outPath, 'utf8')); } catch { parsed = null; }
        }
        const totalReq = c.req.itemTypes.reduce((s, it) => s + it.qty, 0);
        const placed = parsed?.pieces?.length ?? 0;
        const placedArea = (parsed?.pieces ?? []).reduce((s, p) => s + p.w * p.h, 0);
        const matArea = c.req.rollW * c.req.rollH;
        const utilPct = matArea > 0 ? round((placedArea / matArea) * 100, 2) : 0;
        const valErrs = parsed ? validateGuillotineResult(c.req, parsed) : ['无输出JSON'];
        rows.push({
            name: c.name,
            desc: c.desc,
            budgetMs: c.req.timeLimitMs,
            elapsedMs: parsed?.elapsedMs ?? proc.wallMs ?? -1,
            wallMs: proc.wallMs,
            peakRssMb: proc.peakRssMb,
            exitCode: proc.exitCode,
            status: parsed?.status ?? 'CRASH',
            requested: totalReq,
            placed,
            utilPct,
            exploredNodes: parsed?.exploredNodes ?? 0,
            beamWidthReached: parsed?.beamWidthReached ?? 0,
            valid: proc.exitCode === 0 && valErrs.length === 0,
            errors: valErrs
        });
    }
    return rows;
}

function runIrregularSuite(workDir) {
    if (!existsSync(IRREGULAR_EXE)) {
        throw new Error(`找不到自主异形可执行文件：${IRREGULAR_EXE}`);
    }
    const cases = buildIrregularStressCases();
    const rows = [];
    for (const c of cases) {
        const inPath = path.join(workDir, `${c.name}.in.json`);
        const outPath = path.join(workDir, `${c.name}.out.json`);
        writeFileSync(inPath, JSON.stringify(c.req));
        const proc = runNativeCliWithPeakMemory(IRREGULAR_EXE, inPath, outPath, c.req.timeLimitMs);
        let parsed = null;
        if (existsSync(outPath)) {
            try { parsed = JSON.parse(readFileSync(outPath, 'utf8')); } catch { parsed = null; }
        }
        const totalReq = c.req.itemTypes.reduce((s, it) => s + it.qty, 0);
        const typeMap = new Map(c.req.itemTypes.map(it => [it.typeId, it]));
        const placements = parsed?.placements ?? [];
        const placed = placements.length;
        const placedArea = placements.reduce((s, p) => s + (typeMap.get(p.typeId)?.netArea ?? 0), 0);
        const usedLen = parsed?.usedLengthMm > 0 ? parsed.usedLengthMm : c.req.materialHeight;
        const effDenom = (c.req.mode === 'STRIP_COMPACT' && usedLen > 0)
            ? (c.req.materialWidth * usedLen)
            : (c.req.materialWidth * c.req.materialHeight);
        const utilPct = effDenom > 0 ? round((placedArea / effDenom) * 100, 2) : 0;
        const valErrs = parsed ? validateIrregularResult(c.req, parsed) : ['无输出JSON'];
        rows.push({
            name: c.name,
            desc: c.desc,
            mode: c.req.mode,
            budgetMs: c.req.timeLimitMs,
            elapsedMs: parsed?.elapsedMs ?? proc.wallMs ?? -1,
            wallMs: proc.wallMs,
            peakRssMb: proc.peakRssMb,
            exitCode: proc.exitCode,
            status: parsed?.status ?? 'CRASH',
            requested: totalReq,
            placed,
            utilPct,
            usedLengthMm: round(parsed?.usedLengthMm ?? 0, 2),
            exploredStates: parsed?.exploredStates ?? 0,
            sanitizedPartsCount: parsed?.sanitizedPartsCount ?? 0,
            valid: proc.exitCode === 0 && valErrs.length === 0,
            errors: valErrs
        });
    }
    return rows;
}

function percentile(sortedArr, p) {
    if (sortedArr.length === 0) return 0;
    const idx = Math.min(sortedArr.length - 1, Math.max(0, Math.ceil((p / 100) * sortedArr.length) - 1));
    return sortedArr[idx];
}

async function runHttpStormGroup(base, label, requests, timeoutMs) {
    const wall0 = Date.now();
    const outcomes = await Promise.all(requests.map(async (item, idx) => {
        const t0 = Date.now();
        try {
            const resp = await fetch(`${base}/api/v2/nesting/solve?allowFallback=true`, {
                method: 'POST',
                headers: { 'content-type': 'application/json' },
                body: JSON.stringify(item.body),
                signal: AbortSignal.timeout(timeoutMs)
            });
            const latencyMs = Date.now() - t0;
            const data = await resp.json().catch(() => null);
            const matArea = netShapeArea(item.body.material.shape);
            const placed = Array.isArray(data?.placements) ? data.placements.length : 0;
            const reqCount = item.body.parts.reduce((s, p) => s + p.quantity, 0);
            const area = Number.isFinite(data?.metrics?.pieceAreaMm2)
                ? data.metrics.pieceAreaMm2
                : (data?.placements ?? []).reduce((s, p) => s + (p?.shape ? netShapeArea(p.shape) : 0), 0);
            const utilPct = matArea > 0 ? round((area / matArea) * 100, 2) : 0;
            const ok = resp.ok && data?.status === 'FEASIBLE' && placed > 0;
            const degraded = Boolean(data?.fallbackReason) || (data?.engine && data.engine !== item.expectedEngine);
            return { idx, name: item.label, http: resp.status, ok, degraded, status: data?.status ?? `HTTP_${resp.status}`, engine: data?.engine, placed, requested: reqCount, utilPct, latencyMs, msg: data?.message ?? null };
        } catch (err) {
            return { idx, name: item.label, http: 0, ok: false, degraded: false, status: err.name === 'TimeoutError' ? 'TIMEOUT' : 'ERROR', engine: null, placed: 0, requested: 0, utilPct: 0, latencyMs: Date.now() - t0, msg: err.message };
        }
    }));
    const totalWallMs = Date.now() - wall0;
    const latencies = outcomes.map(o => o.latencyMs).sort((a, b) => a - b);
    const succeeded = outcomes.filter(o => o.ok).length;
    const degradedCount = outcomes.filter(o => o.degraded).length;
    const timedOut = outcomes.filter(o => o.status === 'TIMEOUT').length;
    const failed = outcomes.length - succeeded;
    const avgUtil = succeeded > 0
        ? round(outcomes.filter(o => o.ok).reduce((s, o) => s + o.utilPct, 0) / succeeded, 2)
        : 0;
    return {
        label,
        concurrency: requests.length,
        succeeded,
        failed,
        timedOut,
        degradedCount,
        totalWallMs,
        qps: totalWallMs > 0 ? round((requests.length * 1000) / totalWallMs, 2) : 0,
        p50Ms: percentile(latencies, 50),
        p95Ms: percentile(latencies, 95),
        maxMs: latencies[latencies.length - 1] ?? 0,
        avgUtilPct: avgUtil,
        details: outcomes
    };
}

async function runHttpSuite(base) {
    const h = await fetch(`${base}/api/health`, { signal: AbortSignal.timeout(5000) });
    if (!h.ok) throw new Error(`健康检查失败 HTTP ${h.status}`);
    const hJson = await h.json();

    // 12 并发直刀（200~2000 件，3s 时限）
    const rectTemplates = ['synthetic200', 'synthetic500', 'synthetic1000', 'synthetic2000'];
    const rectRequests = Array.from({ length: 12 }, (_, i) => {
        const key = rectTemplates[i % rectTemplates.length];
        const body = problem(key).body;
        body.engine = 'cutkernel-guillotine';
        body.timeLimitSeconds = 3;
        return { label: `${key}#${i + 1}`, expectedEngine: 'cutkernel-guillotine', body };
    });
    const rectStorm = await runHttpStormGroup(base, '直刀12路并发风暴(200~2000件,3s)', rectRequests, 45_000);

    // 8 并发异形（14~60 件，4s 时限）
    const baseMixed40 = problem('contour14').body;
    const irr60 = {
        ...baseMixed40,
        engine: 'cutkernel-irregular',
        timeLimitSeconds: 4,
        material: { ...baseMixed40.material, shape: { type: 'RECTANGLE', width: 2200, height: 3200 }, exclusions: [] },
        parts: baseMixed40.parts.map(p => ({ ...p, quantity: 30 }))
    };
    const irrRequests = Array.from({ length: 8 }, (_, i) => {
        const body = (i % 2 === 0)
            ? { ...problem('contour14').body, engine: 'cutkernel-irregular', timeLimitSeconds: 4 }
            : JSON.parse(JSON.stringify(irr60));
        return { label: `${i % 2 === 0 ? 'contour14' : 'contour60'}#${i + 1}`, expectedEngine: 'cutkernel-irregular', body };
    });
    const irrStorm = await runHttpStormGroup(base, '异形8路并发风暴(14~60件,4s)', irrRequests, 60_000);

    return { health: hJson, storms: [rectStorm, irrStorm] };
}

function formatReport(report) {
    const lines = ['# CurDemoTwo 双自主内核极限压力测试报告', '', `- 时间：${report.timestamp}`, `- 平台：${process.platform} (${process.arch})`, ''];
    if (report.guillotine) {
        lines.push('## 一、直刀内核 CLI 极限压测（cutkernel_guillotine）', '');
        lines.push('| 用例 | 说明 | 预算(ms) | 内核耗时(ms) | 墙钟(ms) | 峰值RSS(MB) | 齐套/放置 | 利用率 | 探索节点 | Beam宽 | 状态 |');
        lines.push('| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |');
        for (const r of report.guillotine) {
            lines.push(`| ${r.name} | ${r.desc} | ${r.budgetMs} | ${r.elapsedMs} | ${r.wallMs ?? 'N/A'} | ${r.peakRssMb ?? 'N/A'} | ${r.placed}/${r.requested} | ${r.utilPct}% | ${r.exploredNodes} | ${r.beamWidthReached} | ${r.valid ? 'PASS' : `FAIL(${r.errors.join(';')})`} |`);
        }
        lines.push('');
    }
    if (report.irregular) {
        lines.push('## 二、异形内核 CLI 极限压测（cutkernel_irregular）', '');
        lines.push('| 用例 | 模式 | 预算(ms) | 内核耗时(ms) | 墙钟(ms) | 峰值RSS(MB) | 齐套/放置 | 利用率 | 版长(mm) | 状态数 | 状态 |');
        lines.push('| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |');
        for (const r of report.irregular) {
            lines.push(`| ${r.name} | ${r.mode} | ${r.budgetMs} | ${r.elapsedMs} | ${r.wallMs ?? 'N/A'} | ${r.peakRssMb ?? 'N/A'} | ${r.placed}/${r.requested} | ${r.utilPct}% | ${r.usedLengthMm} | ${r.exploredStates} | ${r.valid ? 'PASS' : `FAIL(${r.errors.join(';')})`} |`);
        }
        lines.push('');
    }
    if (report.http) {
        lines.push('## 三、HTTP 8080 并发压力风暴', '');
        lines.push('| 压测组 | 并发数 | 成功 | 失败 | 超时 | 降级 | 总墙钟(ms) | 吞吐(QPS) | P50(ms) | P95(ms) | Max(ms) | 平均利用率 |');
        lines.push('| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |');
        for (const s of report.http.storms) {
            lines.push(`| ${s.label} | ${s.concurrency} | ${s.succeeded} | ${s.failed} | ${s.timedOut} | ${s.degradedCount} | ${s.totalWallMs} | ${s.qps} | ${s.p50Ms} | ${s.p95Ms} | ${s.maxMs} | ${s.avgUtilPct}% |`);
        }
        lines.push('');
    }
    return lines.join('\n');
}

async function main() {
    const parsed = parseArgs({
        args: process.argv.slice(2),
        options: {
            mode: { type: 'string', default: 'all' },
            base: { type: 'string', default: 'http://127.0.0.1:8080' },
            out: { type: 'string' },
            help: { type: 'boolean', short: 'h', default: false }
        }
    });
    if (parsed.values.help) {
        console.log('用法: node benchmark/stress-limit.mjs [--mode cli|http|all] [--base http://127.0.0.1:8080] [--out path.json]');
        return;
    }
    const mode = parsed.values.mode;
    const base = parsed.values.base.replace(/\/+$/, '');
    const workDir = path.join(tmpdir(), `cutkernel-stress-${Date.now()}`);
    mkdirSync(workDir, { recursive: true });

    const report = { timestamp: new Date().toISOString(), mode, base };
    try {
        if (mode === 'cli' || mode === 'all') {
            report.guillotine = runGuillotineSuite(workDir);
            report.irregular = runIrregularSuite(workDir);
        }
        if (mode === 'http' || mode === 'all') {
            report.http = await runHttpSuite(base);
        }
    } finally {
        rmSync(workDir, { recursive: true, force: true });
    }

    if (parsed.values.out) {
        mkdirSync(path.dirname(path.resolve(parsed.values.out)), { recursive: true });
        writeFileSync(parsed.values.out, JSON.stringify(report, null, 2));
    }
    console.log(formatReport(report));
}

main().catch(err => {
    console.error('[stress-limit] 异常：', err);
    process.exit(1);
});
