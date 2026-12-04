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

function buildMultiBinStressCases() {
    const U = 10; // 0.1 mm
    const rng = mulberry32(2026113001);
    const itemTypes = [];
    // 16 种规格合计 200 件矩形
    const qtys = [14, 14, 14, 14, 12, 12, 12, 12, 12, 12, 12, 12, 12, 12, 12, 12];
    for (let i = 0; i < qtys.length; i++) {
        const wMm = 180 + Math.floor(rng() * 34) * 10;
        const hMm = 220 + Math.floor(rng() * 36) * 10;
        itemTypes.push({
            typeId: i + 1,
            w: wMm * U,
            h: hMm * U,
            qty: qtys[i],
            allowRotation: i % 2 === 0,
            minX: 0,
            maxX: 0,
            useExplicitHardDefects: false,
            hardDefectIds: []
        });
    }
    const req = {
        schemaVersion: '1',
        multiBin: true,
        timeLimitMs: 2500,
        threads: 0,
        strategy: 'REMNANT_FIRST',
        horizontalFirst: true,
        kerf: 20, // 2.0 mm
        pieceGap: 20, // 2.0 mm
        commonEdgeBonus: 0.35,
        minReusableW: 200 * U,
        minReusableH: 200 * U,
        bins: [
            {
                binId: 'REM-HEAD-A',
                width: 1200 * U,
                height: 900 * U,
                maxCopies: 1,
                unitCost: 18,
                isRemnant: true,
                priority: 10,
                continuesAfterRegion: false,
                trimLeft: 10 * U,
                trimRight: 10 * U,
                trimTop: 10 * U,
                trimBottom: 10 * U,
                defects: []
            },
            {
                binId: 'REM-HEAD-B',
                width: 1400 * U,
                height: 1000 * U,
                maxCopies: 1,
                unitCost: 24,
                isRemnant: true,
                priority: 8,
                continuesAfterRegion: false,
                trimLeft: 10 * U,
                trimRight: 10 * U,
                trimTop: 10 * U,
                trimBottom: 10 * U,
                defects: []
            },
            {
                binId: 'REM-HEAD-C',
                width: 1000 * U,
                height: 1200 * U,
                maxCopies: 1,
                unitCost: 22,
                isRemnant: true,
                priority: 6,
                continuesAfterRegion: false,
                trimLeft: 10 * U,
                trimRight: 10 * U,
                trimTop: 10 * U,
                trimBottom: 10 * U,
                defects: [{ id: 1, x: 450 * U, y: 500 * U, w: 80 * U, h: 80 * U }]
            },
            {
                binId: 'STD-BOARD-M',
                width: 1800 * U,
                height: 1200 * U,
                maxCopies: 15,
                unitCost: 115,
                isRemnant: false,
                priority: 0,
                continuesAfterRegion: false,
                trimLeft: 10 * U,
                trimRight: 10 * U,
                trimTop: 10 * U,
                trimBottom: 10 * U,
                defects: []
            },
            {
                binId: 'STD-BOARD-L',
                width: 2440 * U,
                height: 1220 * U,
                maxCopies: 15,
                unitCost: 165,
                isRemnant: false,
                priority: 0,
                continuesAfterRegion: false,
                trimLeft: 10 * U,
                trimRight: 10 * U,
                trimTop: 10 * U,
                trimBottom: 10 * U,
                defects: []
            }
        ],
        itemTypes
    };
    return [
        { name: 'g-multibin-mixed', desc: '3料头+2标准母板×200件混排', req }
    ];
}

function buildMultiBinIrregularStressCases() {
    const rectMat = (w, h) => ([{ x: 0, y: 0 }, { x: w, y: 0 }, { x: w, y: h }, { x: 0, y: h }]);
    const lPts = [{ x: 0, y: 0 }, { x: 460, y: 0 }, { x: 460, y: 180 }, { x: 180, y: 180 }, { x: 180, y: 460 }, { x: 0, y: 460 }];
    const tPts = [{ x: 0, y: 0 }, { x: 440, y: 0 }, { x: 440, y: 150 }, { x: 290, y: 150 }, { x: 290, y: 400 }, { x: 150, y: 400 }, { x: 150, y: 150 }, { x: 0, y: 150 }];
    const rng = mulberry32(2026120401);
    const bodice = buildIrregularGarmentTemplate(rng, 0);
    const sleeve = buildIrregularGarmentTemplate(rng, 1);
    const angles4 = [0, 90, 180, 270];

    const remHoleBin = {
        binId: 'IRR-REM-HOLE',
        width: 1400,
        height: 1100,
        maxCopies: 1,
        unitCost: 22,
        isRemnant: true,
        priority: 10,
        materialOuter: [{ x: 0, y: 0 }, { x: 1400, y: 0 }, { x: 1400, y: 780 }, { x: 960, y: 1100 }, { x: 0, y: 1100 }],
        materialHoles: [[{ x: 540, y: 360 }, { x: 740, y: 360 }, { x: 740, y: 540 }, { x: 540, y: 540 }]],
        trimLeft: 10,
        trimRight: 10,
        trimTop: 10,
        trimBottom: 10,
        exclusions: []
    };
    const remLBin = {
        binId: 'IRR-REM-L',
        width: 1300,
        height: 1100,
        maxCopies: 1,
        unitCost: 20,
        isRemnant: true,
        priority: 8,
        materialOuter: [{ x: 0, y: 0 }, { x: 1300, y: 0 }, { x: 1300, y: 620 }, { x: 760, y: 620 }, { x: 760, y: 1100 }, { x: 0, y: 1100 }],
        materialHoles: [],
        trimLeft: 10,
        trimRight: 10,
        trimTop: 10,
        trimBottom: 10,
        exclusions: []
    };
    const stdMBin = {
        binId: 'IRR-STD-M',
        width: 1800,
        height: 1300,
        maxCopies: 6,
        unitCost: 115,
        isRemnant: false,
        priority: 0,
        materialOuter: rectMat(1800, 1300),
        materialHoles: [],
        trimLeft: 10,
        trimRight: 10,
        trimTop: 10,
        trimBottom: 10,
        exclusions: [{ id: 1, outer: rectMat(110, 90).map(p => ({ x: p.x + 820, y: p.y + 560 })) }]
    };
    const stdLBin = {
        binId: 'IRR-STD-L',
        width: 2400,
        height: 1500,
        maxCopies: 6,
        unitCost: 175,
        isRemnant: false,
        priority: 0,
        materialOuter: rectMat(2400, 1500),
        materialHoles: [],
        trimLeft: 10,
        trimRight: 10,
        trimTop: 10,
        trimBottom: 10,
        exclusions: []
    };

    const req = {
        schemaVersion: '1',
        multiBin: true,
        mode: 'KNAPSACK',
        timeLimitMs: 3000,
        threads: 0,
        strategy: 'REMNANT_FIRST',
        pieceGap: 0,
        kerf: 0,
        bins: [remHoleBin, remLBin, stdMBin, stdLBin],
        itemTypes: [
            { typeId: 1, qty: 10, netArea: polygonAreaMm2(lPts), minX: 0, maxX: 0, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(lPts, [], a)) },
            { typeId: 2, qty: 10, netArea: polygonAreaMm2(tPts), minX: 0, maxX: 0, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(tPts, [], a)) },
            { typeId: 3, qty: 10, netArea: polygonAreaMm2(bodice), minX: 0, maxX: 0, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(bodice, [], a)) },
            { typeId: 4, qty: 10, netArea: polygonAreaMm2(sleeve), minX: 0, maxX: 0, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(sleeve, [], a)) }
        ]
    };
    return [
        { name: 'i-multibin-mixed', desc: '2异形带孔料头+2标准母板×40件混排', req }
    ];
}

function validateMultiBinIrregularResult(req, res) {
    const errs = [];
    if (res.status !== 'FEASIBLE') errs.push(`status=${res.status}`);
    const binMap = new Map(req.bins.map(b => [b.binId, b]));
    const typeMap = new Map(req.itemTypes.map(it => [it.typeId, it]));
    const countByType = new Map();
    const usedCopyMap = new Map();
    const allocations = res.allocations ?? [];

    if ((res.binsUsed ?? 0) !== allocations.length || allocations.length === 0) {
        errs.push(`binsUsed=${res.binsUsed} vs allocations=${allocations.length}`);
    }

    for (let ai = 0; ai < allocations.length; ai++) {
        const alloc = allocations[ai];
        const bin = binMap.get(alloc.binId);
        if (!bin) { errs.push(`未知binId=${alloc.binId}`); break; }
        const copySet = usedCopyMap.get(alloc.binId) ?? new Set();
        if (alloc.copyIndex < 1 || (bin.maxCopies > 0 && alloc.copyIndex > bin.maxCopies) || copySet.has(alloc.copyIndex)) {
            errs.push(`非法copyIndex=${alloc.binId}#${alloc.copyIndex}`); break;
        }
        copySet.add(alloc.copyIndex);
        usedCopyMap.set(alloc.binId, copySet);

        const placements = alloc.placements ?? [];
        if (placements.length === 0) { errs.push(`空板分配=${alloc.binId}#${alloc.copyIndex}`); break; }
        const trimL = bin.trimLeft ?? 0;
        const trimR = bin.trimRight ?? 0;
        const trimT = bin.trimTop ?? 0;
        const trimB = bin.trimBottom ?? 0;
        const worldShapes = [];

        for (let i = 0; i < placements.length; i++) {
            const p = placements[i];
            const it = typeMap.get(p.typeId);
            if (!it) { errs.push(`未知typeId=${p.typeId}`); break; }
            countByType.set(p.typeId, (countByType.get(p.typeId) ?? 0) + 1);
            const ori = it.orientations.find(o => o.angleDeg === p.angleDeg) ?? it.orientations[0];
            if (!ori) { errs.push(`缺少朝向angle=${p.angleDeg}`); break; }
            const bb = bboxOf(ori.outer);
            const x1 = p.x + bb.minX;
            const x2 = p.x + bb.maxX;
            const y1 = p.y + bb.minY;
            const y2 = p.y + bb.maxY;
            if (x1 < trimL - 0.15 || y1 < trimT - 0.15 || x2 > bin.width - trimR + 0.15 || y2 > bin.height - trimB + 0.15) {
                errs.push(`越界或侵占修边#${ai}:${i}`); break;
            }
            worldShapes.push({
                idx: i, x1, x2, y1, y2,
                outer: ori.outer.map(pt => ({ x: p.x + pt.x, y: p.y + pt.y })),
                holes: (ori.holes ?? []).map(ring => ring.map(pt => ({ x: p.x + pt.x, y: p.y + pt.y })))
            });
        }
        if (errs.length === 0 && worldShapes.length > 1) {
            const sorted = [...worldShapes].sort((a, b) => a.x1 - b.x1);
            for (let i = 0; i < sorted.length; i++) {
                const a = sorted[i];
                for (let j = i + 1; j < sorted.length; j++) {
                    const b = sorted[j];
                    if (b.x1 >= a.x2 - 0.05) break;
                    if (polygonsOverlapStrict(a, b)) {
                        errs.push(`板内多边形重叠#${ai}:${a.idx}&${b.idx}`); break;
                    }
                }
                if (errs.length > 0) break;
            }
        }
        if (errs.length > 0) break;
    }

    for (const [tid, cnt] of countByType) {
        if (cnt > (typeMap.get(tid)?.qty ?? 0)) {
            errs.push(`跨板超产typeId=${tid} (${cnt} > ${typeMap.get(tid)?.qty ?? 0})`); break;
        }
    }
    if ((res.totalPlaced ?? 0) <= 0) errs.push('totalPlaced=0');
    return errs;
}

function validateMultiBinResult(req, res) {
    const errs = [];
    if (res.status !== 'FEASIBLE') errs.push(`status=${res.status}`);
    const binMap = new Map(req.bins.map(b => [b.binId, b]));
    const typeMap = new Map(req.itemTypes.map(it => [it.typeId, it]));
    const countByType = new Map();
    const usedCopyMap = new Map();
    const minSep = Math.max(req.kerf ?? 0, req.pieceGap ?? 0, 2 * Math.ceil((req.kerf ?? 0) / 2));
    const allocations = res.allocations ?? [];

    if ((res.binsUsed ?? 0) !== allocations.length || allocations.length === 0) {
        errs.push(`binsUsed=${res.binsUsed} vs allocations=${allocations.length}`);
    }

    for (let ai = 0; ai < allocations.length; ai++) {
        const alloc = allocations[ai];
        const bin = binMap.get(alloc.binId);
        if (!bin) { errs.push(`未知binId=${alloc.binId}`); break; }
        const copySet = usedCopyMap.get(alloc.binId) ?? new Set();
        if (alloc.copyIndex < 1 || (bin.maxCopies > 0 && alloc.copyIndex > bin.maxCopies) || copySet.has(alloc.copyIndex)) {
            errs.push(`非法copyIndex=${alloc.binId}#${alloc.copyIndex}`); break;
        }
        copySet.add(alloc.copyIndex);
        usedCopyMap.set(alloc.binId, copySet);

        const pieces = alloc.pieces ?? [];
        if (pieces.length === 0) { errs.push(`空板分配=${alloc.binId}#${alloc.copyIndex}`); break; }
        for (let i = 0; i < pieces.length; i++) {
            const p = pieces[i];
            const it = typeMap.get(p.typeId);
            if (!it) { errs.push(`未知typeId=${p.typeId}`); break; }
            countByType.set(p.typeId, (countByType.get(p.typeId) ?? 0) + 1);
            if (p.rotated && !it.allowRotation) { errs.push(`违规旋转typeId=${p.typeId}`); break; }
            const expW = p.rotated ? it.h : it.w;
            const expH = p.rotated ? it.w : it.h;
            if (p.w !== expW || p.h !== expH) { errs.push(`尺寸不符#${ai}:${i}`); break; }
            if (
                p.x < (bin.trimLeft ?? 0)
                || p.y < (bin.trimTop ?? 0)
                || p.x + p.w > bin.width - (bin.trimRight ?? 0)
                || p.y + p.h > bin.height - (bin.trimBottom ?? 0)
            ) {
                errs.push(`越界或侵占修边#${ai}:${i}`); break;
            }
            for (const d of bin.defects ?? []) {
                if (p.x < d.x + d.w && p.x + p.w > d.x && p.y < d.y + d.h && p.y + p.h > d.y) {
                    errs.push(`命中硬疵点#${ai}:${i}:d=${d.id}`); break;
                }
            }
            if (errs.length > 0) break;
        }
        if (errs.length === 0 && pieces.length > 1) {
            const sorted = [...pieces].sort((a, b) => a.x - b.x);
            for (let i = 0; i < sorted.length; i++) {
                const a = sorted[i];
                const ax2 = a.x + a.w + minSep;
                for (let j = i + 1; j < sorted.length; j++) {
                    const b = sorted[j];
                    if (b.x >= ax2) break;
                    if (a.y < b.y + b.h + minSep && b.y < a.y + a.h + minSep) {
                        errs.push(`板内重叠或间距不足#${ai}:${i}&${j}`);
                        break;
                    }
                }
                if (errs.length > 0) break;
            }
        }
        if (errs.length > 0) break;
    }

    for (const [tid, cnt] of countByType) {
        if (cnt > (typeMap.get(tid)?.qty ?? 0)) {
            errs.push(`跨板超产typeId=${tid} (${cnt} > ${typeMap.get(tid)?.qty ?? 0})`);
            break;
        }
    }
    if ((res.totalPlaced ?? 0) <= 0) errs.push('totalPlaced=0');
    return errs;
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

    // 8. i-garment-120-10s: 120件服装多规格（衣身/袖片/裙片/领口袖口，STRIP_COMPACT，width=1500，budgetMs=4000）
    const gBodice = [
        { x: 0, y: 512 }, { x: 26, y: 340 }, { x: 48, y: 190 }, { x: 84, y: 0 },
        { x: 176, y: 32 }, { x: 268, y: 0 }, { x: 304, y: 190 }, { x: 326, y: 340 },
        { x: 352, y: 512 }, { x: 176, y: 506 }
    ];
    const gSleeve = [
        { x: 0, y: 120 }, { x: 28, y: 55 }, { x: 86, y: 12 }, { x: 148, y: 0 },
        { x: 210, y: 12 }, { x: 268, y: 55 }, { x: 296, y: 120 }, { x: 258, y: 496 },
        { x: 148, y: 512 }, { x: 38, y: 496 }
    ];
    const gSkirt = [
        { x: 80, y: 0 }, { x: 180, y: 14 }, { x: 280, y: 0 }, { x: 306, y: 160 },
        { x: 334, y: 340 }, { x: 360, y: 504 }, { x: 180, y: 512 }, { x: 0, y: 504 },
        { x: 26, y: 340 }, { x: 54, y: 160 }
    ];
    const gCollar = [{ x: 0, y: 45 }, { x: 110, y: 0 }, { x: 220, y: 45 }, { x: 190, y: 115 }, { x: 110, y: 92 }, { x: 30, y: 115 }];
    const gCuff = [{ x: 0, y: 0 }, { x: 240, y: 0 }, { x: 225, y: 110 }, { x: 120, y: 125 }, { x: 15, y: 110 }];
    const reqGarment120 = {
        schemaVersion: '1', mode: 'STRIP_COMPACT', timeLimitMs: 4000, threads: 0,
        materialWidth: 1500, materialHeight: 16000, materialOuter: rectMat(1500, 16000), materialHoles: [],
        pieceGap: 0, kerf: 0, preferRight: false, preferBottom: false, exclusions: [],
        itemTypes: [
            { typeId: 1, qty: 30, netArea: polygonAreaMm2(gBodice), minX: 0, maxX: 1500, useExplicitHardDefects: false, hardDefectIds: [], orientations: [0, 180].map(a => makeOri(gBodice, [], a)) },
            { typeId: 2, qty: 30, netArea: polygonAreaMm2(gSleeve), minX: 0, maxX: 1500, useExplicitHardDefects: false, hardDefectIds: [], orientations: [0, 180].map(a => makeOri(gSleeve, [], a)) },
            { typeId: 3, qty: 30, netArea: polygonAreaMm2(gSkirt), minX: 0, maxX: 1500, useExplicitHardDefects: false, hardDefectIds: [], orientations: [0, 180].map(a => makeOri(gSkirt, [], a)) },
            { typeId: 4, qty: 15, netArea: polygonAreaMm2(gCollar), minX: 0, maxX: 1500, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(gCollar, [], a)) },
            { typeId: 5, qty: 15, netArea: polygonAreaMm2(gCuff), minX: 0, maxX: 1500, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(gCuff, [], a)) }
        ]
    };

    // 9. i-sheetmetal-laser-40: 40件钣金激光（L形/三角/带孔板件，引入线+热分散+四边修边+共边）
    const smL = [{ x: 0, y: 0 }, { x: 320, y: 0 }, { x: 320, y: 120 }, { x: 130, y: 120 }, { x: 130, y: 300 }, { x: 0, y: 300 }];
    const smTri = [{ x: 0, y: 0 }, { x: 280, y: 0 }, { x: 0, y: 240 }];
    const smPlateOuter = [{ x: 0, y: 0 }, { x: 360, y: 0 }, { x: 360, y: 260 }, { x: 0, y: 260 }];
    const smPlateHoles = [[{ x: 90, y: 70 }, { x: 270, y: 70 }, { x: 270, y: 190 }, { x: 90, y: 190 }]];
    const smPlateNet = polygonAreaMm2(smPlateOuter) - smPlateHoles.reduce((s, h) => s + polygonAreaMm2(h), 0);
    const reqLaser40 = {
        schemaVersion: '1', mode: 'KNAPSACK', timeLimitMs: 3000, threads: 0,
        materialWidth: 2200, materialHeight: 1800, materialOuter: rectMat(2200, 1800), materialHoles: [],
        trimLeft: 10, trimRight: 10, trimTop: 10, trimBottom: 10,
        pieceGap: 4, kerf: 2, commonEdgeBonus: 2.0,
        leadInMm: 6, thermalSpreadRadiusMm: 180, thermalPenaltyWeight: 1.5,
        preferRight: false, preferBottom: false, exclusions: [],
        itemTypes: [
            { typeId: 1, qty: 14, netArea: polygonAreaMm2(smL), minX: 0, maxX: 2200, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(smL, [], a)) },
            { typeId: 2, qty: 14, netArea: polygonAreaMm2(smTri), minX: 0, maxX: 2200, useExplicitHardDefects: false, hardDefectIds: [], orientations: angles4.map(a => makeOri(smTri, [], a)) },
            { typeId: 3, qty: 12, netArea: smPlateNet, minX: 0, maxX: 2200, useExplicitHardDefects: false, hardDefectIds: [], orientations: [0, 90].map(a => makeOri(smPlateOuter, smPlateHoles, a)) }
        ]
    };

    return [
        { name: 'i-fast-1s-mixed40', desc: '40件混合异形极速(1s)', req: reqMixed40 },
        { name: 'i-garment-24-6s', desc: '24件服装唛架(6s)', req: makeGarmentReq(24, 1600, 3600, 6000) },
        { name: 'i-garment-48-8s', desc: '48件中规模服装(8s)', req: makeGarmentReq(48, 1800, 6500, 8000) },
        { name: 'i-garment-80-10s', desc: '80件大规模服装(10s)', req: makeGarmentReq(80, 2000, 9800, 10000) },
        { name: 'i-diverse-200-10s', desc: '40种160朝向×5=200件', req: reqDiverse200 },
        { name: 'i-holes-32-8s', desc: '32件带大内孔+嵌小件', req: reqHoles32 },
        { name: 'i-dirty-512v-24-8s', desc: '24件512顶点微自交脏环', req: reqDirty24 },
        { name: 'i-garment-120-10s', desc: '120件服装多规格(4s)', req: reqGarment120 },
        { name: 'i-sheetmetal-laser-40', desc: '40件钣金激光(3s)', req: reqLaser40 }
    ];
}

function pointOnSegment(px, py, ax, ay, bx, by, eps = 1e-4) {
    return Math.abs((bx - ax) * (py - ay) - (by - ay) * (px - ax)) <= eps * Math.max(1, Math.hypot(bx - ax, by - ay))
        && px >= Math.min(ax, bx) - eps && px <= Math.max(ax, bx) + eps
        && py >= Math.min(ay, by) - eps && py <= Math.max(ay, by) + eps;
}

function pointInRing(px, py, ring, includeBoundary) {
    let inside = false;
    for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
        const xi = ring[i].x, yi = ring[i].y;
        const xj = ring[j].x, yj = ring[j].y;
        if (pointOnSegment(px, py, xi, yi, xj, yj)) {
            return includeBoundary;
        }
        if (((yi > py) !== (yj > py)) && (px < ((xj - xi) * (py - yi)) / (yj - yi) + xi)) {
            inside = !inside;
        }
    }
    return inside;
}

function pointInPlacedShapeStrict(px, py, outer, holes) {
    if (!pointInRing(px, py, outer, false)) return false;
    for (const h of holes) {
        if (pointInRing(px, py, h, true)) return false;
    }
    return true;
}

function segsIntersectProper(ax, ay, bx, by, cx, cy, dx, dy) {
    const ccw = (p1x, p1y, p2x, p2y, p3x, p3y) => (p2x - p1x) * (p3y - p1y) - (p2y - p1y) * (p3x - p1x);
    if (Math.max(ax, bx) <= Math.min(cx, dx) + 1e-4 || Math.max(cx, dx) <= Math.min(ax, bx) + 1e-4) return false;
    if (Math.max(ay, by) <= Math.min(cy, dy) + 1e-4 || Math.max(cy, dy) <= Math.min(ay, by) + 1e-4) return false;
    const d1 = ccw(ax, ay, bx, by, cx, cy);
    const d2 = ccw(ax, ay, bx, by, dx, dy);
    const d3 = ccw(cx, cy, dx, dy, ax, ay);
    const d4 = ccw(cx, cy, dx, dy, bx, by);
    return ((d1 > 1e-3 && d2 < -1e-3) || (d1 < -1e-3 && d2 > 1e-3))
        && ((d3 > 1e-3 && d4 < -1e-3) || (d3 < -1e-3 && d4 > 1e-3));
}

function ringSegsIntersect(ringA, ringB) {
    for (let i = 0; i < ringA.length; i++) {
        const p1 = ringA[i];
        const p2 = ringA[(i + 1) % ringA.length];
        for (let j = 0; j < ringB.length; j++) {
            const q1 = ringB[j];
            const q2 = ringB[(j + 1) % ringB.length];
            if (segsIntersectProper(p1.x, p1.y, p2.x, p2.y, q1.x, q1.y, q2.x, q2.y)) return true;
        }
    }
    return false;
}

function polygonsOverlapStrict(a, b) {
    if (a.x2 <= b.x1 + 0.05 || b.x2 <= a.x1 + 0.05 || a.y2 <= b.y1 + 0.05 || b.y2 <= a.y1 + 0.05) return false;
    for (let i = 0; i < a.outer.length; i++) {
        const p1 = a.outer[i];
        const p2 = a.outer[(i + 1) % a.outer.length];
        if (pointInPlacedShapeStrict(p1.x, p1.y, b.outer, b.holes)) return true;
        if (pointInPlacedShapeStrict((p1.x + p2.x) * 0.5, (p1.y + p2.y) * 0.5, b.outer, b.holes)) return true;
    }
    for (let i = 0; i < b.outer.length; i++) {
        const p1 = b.outer[i];
        const p2 = b.outer[(i + 1) % b.outer.length];
        if (pointInPlacedShapeStrict(p1.x, p1.y, a.outer, a.holes)) return true;
        if (pointInPlacedShapeStrict((p1.x + p2.x) * 0.5, (p1.y + p2.y) * 0.5, a.outer, a.holes)) return true;
    }
    if (ringSegsIntersect(a.outer, b.outer)) return true;
    for (const h of b.holes) {
        if (ringSegsIntersect(a.outer, h)) return true;
    }
    for (const h of a.holes) {
        if (ringSegsIntersect(b.outer, h)) return true;
    }
    return false;
}

function validateIrregularResult(req, res) {
    const errs = [];
    if (res.status !== 'FEASIBLE') errs.push(`status=${res.status}`);
    const typeMap = new Map(req.itemTypes.map(it => [it.typeId, it]));
    const countMap = new Map();
    const placements = res.placements ?? [];
    const trimL = req.trimLeft ?? 0;
    const trimR = req.trimRight ?? 0;
    const trimT = req.trimTop ?? 0;
    const trimB = req.trimBottom ?? 0;
    const worldShapes = [];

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
        if (x1 < trimL - 0.15 || y1 < trimT - 0.15 || x2 > req.materialWidth - trimR + 0.15 || y2 > req.materialHeight - trimB + 0.15) {
            errs.push(`包络越界#${i}: [${x1.toFixed(1)},${x2.toFixed(1)}]x[${y1.toFixed(1)},${y2.toFixed(1)}]`);
            break;
        }
        if (ori.outer.length <= 64) {
            worldShapes.push({
                idx: i,
                x1, x2, y1, y2,
                outer: ori.outer.map(pt => ({ x: p.x + pt.x, y: p.y + pt.y })),
                holes: (ori.holes ?? []).map(ring => ring.map(pt => ({ x: p.x + pt.x, y: p.y + pt.y })))
            });
        }
    }
    if (errs.length === 0 && worldShapes.length > 1) {
        const sorted = [...worldShapes].sort((a, b) => a.x1 - b.x1);
        for (let i = 0; i < sorted.length; i++) {
            const a = sorted[i];
            for (let j = i + 1; j < sorted.length; j++) {
                const b = sorted[j];
                if (b.x1 >= a.x2 - 0.05) break;
                if (polygonsOverlapStrict(a, b)) {
                    errs.push(`多边形重叠#${a.idx}&${b.idx}`);
                    break;
                }
            }
            if (errs.length > 0) break;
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
            leadInValidCount: parsed?.leadInValidCount ?? null,
            leadInBlockedCount: parsed?.leadInBlockedCount ?? null,
            thermalHotspotCount: parsed?.thermalHotspotCount ?? null,
            hasLaserPrimitives: (c.req.leadInMm ?? 0) > 0 || (c.req.thermalSpreadRadiusMm ?? 0) > 0,
            valid: proc.exitCode === 0 && valErrs.length === 0,
            errors: valErrs
        });
    }
    return rows;
}

function runMultiBinSuite(workDir) {
    if (!existsSync(GUILLOTINE_EXE)) {
        throw new Error(`找不到自主直刀可执行文件：${GUILLOTINE_EXE}`);
    }
    const cases = buildMultiBinStressCases();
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
        const valErrs = parsed ? validateMultiBinResult(c.req, parsed) : ['无输出JSON'];
        rows.push({
            name: c.name,
            desc: c.desc,
            strategy: c.req.strategy,
            budgetMs: c.req.timeLimitMs,
            elapsedMs: parsed?.elapsedMs ?? proc.wallMs ?? -1,
            wallMs: proc.wallMs,
            peakRssMb: proc.peakRssMb,
            exitCode: proc.exitCode,
            status: parsed?.status ?? 'CRASH',
            binsUsed: parsed?.binsUsed ?? 0,
            totalCost: round(parsed?.totalCost ?? 0, 2),
            overallUtilizationPct: round(parsed?.overallUtilizationPct ?? 0, 2),
            placed: parsed?.totalPlaced ?? 0,
            requested: parsed?.totalRequested ?? totalReq,
            valid: proc.exitCode === 0 && valErrs.length === 0,
            errors: valErrs
        });
    }
    return rows;
}

function runMultiBinIrregularSuite(workDir) {
    if (!existsSync(IRREGULAR_EXE)) {
        throw new Error(`找不到自主异形可执行文件：${IRREGULAR_EXE}`);
    }
    const cases = buildMultiBinIrregularStressCases();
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
        const valErrs = parsed ? validateMultiBinIrregularResult(c.req, parsed) : ['无输出JSON'];
        rows.push({
            name: c.name,
            desc: c.desc,
            strategy: c.req.strategy,
            budgetMs: c.req.timeLimitMs,
            elapsedMs: parsed?.elapsedMs ?? proc.wallMs ?? -1,
            wallMs: proc.wallMs,
            peakRssMb: proc.peakRssMb,
            exitCode: proc.exitCode,
            status: parsed?.status ?? 'CRASH',
            binsUsed: parsed?.binsUsed ?? 0,
            totalCost: round(parsed?.totalCost ?? 0, 2),
            overallUtilizationPct: round(parsed?.overallUtilizationPct ?? 0, 2),
            placed: parsed?.totalPlaced ?? 0,
            requested: parsed?.totalRequested ?? totalReq,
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
        const laserRows = report.irregular.filter(r => r.hasLaserPrimitives);
        if (laserRows.length > 0) {
            lines.push('');
            for (const lr of laserRows) {
                lines.push(`- 激光原语实测 (${lr.name})：leadInValidCount=${lr.leadInValidCount}, leadInBlockedCount=${lr.leadInBlockedCount}, thermalHotspotCount=${lr.thermalHotspotCount}`);
            }
        }
        lines.push('');
    }
    if (report.multiBin) {
        lines.push('## 三、多板联合求解 CLI 压测（cutkernel_guillotine multiBin）', '');
        lines.push('| 用例 | 说明 | 策略 | 预算(ms) | 内核耗时(ms) | 墙钟(ms) | 用板数(binsUsed) | 总成本(totalCost) | 齐套/放置 | 总利用率(overallUtilizationPct) | 状态 |');
        lines.push('| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |');
        for (const r of report.multiBin) {
            lines.push(`| ${r.name} | ${r.desc} | ${r.strategy} | ${r.budgetMs} | ${r.elapsedMs} | ${r.wallMs ?? 'N/A'} | ${r.binsUsed} | ${r.totalCost} | ${r.placed}/${r.requested} | ${r.overallUtilizationPct}% | ${r.valid ? 'PASS' : `FAIL(${r.errors.join(';')})`} |`);
        }
        lines.push('');
    }
    if (report.multiBinIrregular) {
        lines.push('## 三-B、多板异形联合求解 CLI 压测（cutkernel_irregular multiBin）', '');
        lines.push('| 用例 | 说明 | 策略 | 预算(ms) | 内核耗时(ms) | 墙钟(ms) | 峰值RSS(MB) | 用板数(binsUsed) | 总成本(totalCost) | 齐套/放置 | 总利用率(overallUtilizationPct) | 状态 |');
        lines.push('| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |');
        for (const r of report.multiBinIrregular) {
            lines.push(`| ${r.name} | ${r.desc} | ${r.strategy} | ${r.budgetMs} | ${r.elapsedMs} | ${r.wallMs ?? 'N/A'} | ${r.peakRssMb ?? 'N/A'} | ${r.binsUsed} | ${r.totalCost} | ${r.placed}/${r.requested} | ${r.overallUtilizationPct}% | ${r.valid ? 'PASS' : `FAIL(${r.errors.join(';')})`} |`);
        }
        lines.push('');
    }
    if (report.http) {
        lines.push('## 四、HTTP 8080 并发压力风暴', '');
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
            report.multiBin = runMultiBinSuite(workDir);
            report.irregular = runIrregularSuite(workDir);
            report.multiBinIrregular = runMultiBinIrregularSuite(workDir);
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
