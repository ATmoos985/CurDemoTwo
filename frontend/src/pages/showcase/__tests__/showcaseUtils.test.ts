import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import {
  ShowcasePage,
  applySlitDraftToRequest,
  buildSlitDraftFromRequest,
  buildSlittingCompareRows,
  evaluateCaseResult,
  getCaseMeta,
  matchesShowcaseCase,
  summarizeCaseInput,
  validateShowcaseSlitDraft
} from '../../ShowcasePage';
import { CaseThumbSvg } from '../ShowcaseThumbnails';
import { ShowcaseDetailPanel } from '../ShowcaseDetailPanel';
import { ShowcaseInspectionSandbox } from '../ShowcaseInspectionSandbox';
import { ShowcaseKernelBenchmarkPanel } from '../ShowcaseKernelBenchmarkPanel';
import {
  KERNEL_BENCHMARK_SUITES,
  computeAbHeadline,
  extractSuiteSnapshot,
  summarizeBenchmarkDashboard
} from '../kernelBenchmarkSuites';
import { SHOWCASE_CASES, showcaseRequest, showcaseScene } from '../../../lib/model/showcase.js';
import { LINEAR_SCENARIOS } from '../../../lib/domain/linear-scenarios.js';
import type { ThumbKind } from '../showcaseCaseMeta';

describe('ShowcasePage 1D 分切草稿与参数校验', () => {
  it('buildSlitDraftFromRequest 识别 FIXED/FLEXIBLE 且在 Node 无 localStorage 时安全兜底', () => {
    const fixedDraft = buildSlitDraftFromRequest({
      problem: {
        motherWidthMm: 4500,
        leftTrimMm: 50,
        rightTrimMm: 50,
        minWidthMm: 4200,
        maxWidthMm: 4200,
        widthStepMm: 20,
        totalOverCap: 0,
        timeLimitSeconds: 45
      }
    });
    expect(fixedDraft.widthMode).toBe('FIXED');
    expect(fixedDraft.motherWidthMm).toBe(4500);
    expect(fixedDraft.leftTrimMm).toBe(50);
    expect(fixedDraft.totalOverCap).toBe(0);
    expect(fixedDraft.timeLimitSeconds).toBe(45);

    const flexDraft = buildSlitDraftFromRequest({
      problem: {
        minWidthMm: 4100,
        maxWidthMm: 4400
      }
    });
    expect(flexDraft.widthMode).toBe('FLEXIBLE');
    expect(flexDraft.minWidthMm).toBe(4100);
    expect(flexDraft.maxWidthMm).toBe(4400);
  });

  it('applySlitDraftToRequest 对 FIXED 幅宽、QUALITY 时限提升与高级参数上下限做精确钳制', () => {
    const baseLarge = {
      problemType: 'SLITTING_1D',
      problem: {
        orders: Array.from({ length: 42 }, (_, idx) => ({
          id: `O-${idx}`,
          widthMm: 1000,
          lengthMm: 1350,
          quantity: 10
        }))
      }
    };
    const draft = buildSlitDraftFromRequest(baseLarge);
    const applied = applySlitDraftToRequest(
      baseLarge,
      {
        ...draft,
        widthMode: 'FIXED',
        motherWidthMm: 4600,
        leftTrimMm: 100,
        rightTrimMm: 100,
        minWidthMm: 3800,
        maxWidthMm: 4500, // 超过 usable 4400，应被钳制为 4400
        timeLimitSeconds: 20,
        topK: 99,
        maxIterations: 99999,
        maxPatterns: 99999,
        maxDistinctWidths: 99,
        stageTimeLimitMs: 100
      },
      'QUALITY'
    );

    expect(applied.problem.maxWidthMm).toBe(4400);
    expect(applied.problem.minWidthMm).toBe(4400);
    expect(applied.problem.timeLimitSeconds).toBe(180);
    expect(applied.problem.topK).toBe(50);
    expect(applied.problem.maxIterations).toBe(5000);
    expect(applied.problem.maxPatterns).toBe(20000);
    expect(applied.problem.maxDistinctWidths).toBe(20);
    expect(applied.problem.stageTimeLimitMs).toBe(1000);

    const smallQuality = applySlitDraftToRequest(
      { problem: { orders: [{ id: '1', widthMm: 900, lengthMm: 1000, quantity: 5 }] } },
      { ...draft, timeLimitSeconds: 15 },
      'QUALITY'
    );
    expect(smallQuality.problem.timeLimitSeconds).toBe(60);
  });

  it('validateShowcaseSlitDraft 拦截无效可切宽区间与超宽订单', () => {
    const baseDraft = buildSlitDraftFromRequest({});
    expect(
      validateShowcaseSlitDraft(
        { ...baseDraft, motherWidthMm: 200, leftTrimMm: 120, rightTrimMm: 100 },
        []
      )
    ).toContain('可切幅宽须大于 0');

    expect(
      validateShowcaseSlitDraft(
        { ...baseDraft, widthMode: 'FLEXIBLE', motherWidthMm: 4600, minWidthMm: 4300, maxWidthMm: 4100 },
        []
      )
    ).toContain('最小组合宽');

    expect(
      validateShowcaseSlitDraft(
        { ...baseDraft, widthMode: 'FIXED', motherWidthMm: 4600, leftTrimMm: 100, rightTrimMm: 100, maxWidthMm: 1200 },
        [{ widthMm: 1350 }]
      )
    ).toContain('1350 mm');

    expect(
      validateShowcaseSlitDraft(
        { ...baseDraft, widthMode: 'FIXED', motherWidthMm: 4600, leftTrimMm: 100, rightTrimMm: 100, maxWidthMm: 4400 },
        [{ widthMm: 1480 }]
      )
    ).toBeNull();
  });
});

describe('ShowcasePage 元数据、算例评估与对比表', () => {
  it('getCaseMeta 精确返回已知算例阈值与未知算例分类兜底', () => {
    const guil = getCaseMeta({ id: 'GUILLOTINE' });
    expect(guil.minUtilization).toBe(80);
    expect(guil.smoke).toBe(true);

    const rotOff = getCaseMeta({ id: 'rotation-off' });
    expect(rotOff.expectUnplaced).toBe(true);

    const unknownSlit = getCaseMeta({ id: 'unknown-s', kind: 'slitting', group: '卷材 · 薄膜', name: '新膜', note: '说明' });
    expect(unknownSlit.capGroup).toBe('1d-slitting');
    expect(unknownSlit.thumb).toBe('slitting');

    const unknownMarker = getCaseMeta({ id: 'unknown-m', kind: 'marker', group: '服装齐套', name: '新款式', note: '说明' });
    expect(unknownMarker.capGroup).toBe('2d-marker');

    const laserMeta = getCaseMeta({ id: 'SHEET_METAL_LASER' });
    expect(laserMeta.capGroup).toBe('2d-contour');
    expect(laserMeta.featureTag).toContain('激光');
    const laserReq: any = showcaseRequest('SHEET_METAL_LASER');
    expect(laserReq.problem.constraintPack?.packId).toBe('sheet-metal');
    expect(laserReq.problem.parts.some((pt: any) => Array.isArray(pt.shape?.holes) && pt.shape.holes.length > 0)).toBe(true);
  });

  it('summarizeCaseInput 覆盖 1D、2D 异形与无效 ID 降级', () => {
    const filmCase = SHOWCASE_CASES.find((c: any) => c.id === 'film');
    expect(filmCase).toBeDefined();
    const filmSum = summarizeCaseInput(filmCase);
    expect(filmSum.engineBadge).toBe('1D 分切');
    expect(filmSum.specText).toContain('幅宽');

    const contourCase = SHOWCASE_CASES.find((c: any) => c.id === 'CONTOUR');
    expect(contourCase).toBeDefined();
    const contourSum = summarizeCaseInput(contourCase);
    expect(contourSum.engineBadge).toBe('2D 异形');

    const fallback = summarizeCaseInput({ id: '__nonexistent__', kind: 'marker' });
    expect(fallback.specText).toBe('标准规格');
    expect(fallback.engineBadge).toBe('齐套缩短');
  });

  it('evaluateCaseResult 校验 rotation-off 预期阻断、1D 齐套与 2D 指标优先级', () => {
    const rotOffCase = SHOWCASE_CASES.find((c: any) => c.id === 'rotation-off');
    const passBlocked = evaluateCaseResult(
      rotOffCase,
      {},
      { fulfillmentStatus: 'INCOMPLETE', layout: { placements: [] }, metrics: [] },
      12
    );
    expect(passBlocked.pass).toBe(true);
    expect(passBlocked.badgeText).toBe('✓ 符合预期未排');

    const failPlaced = evaluateCaseResult(
      rotOffCase,
      {},
      { fulfillmentStatus: 'COMPLETE', layout: { placements: [{ id: 1 }] }, metrics: [] },
      12
    );
    expect(failPlaced.pass).toBe(false);

    const slitPass = evaluateCaseResult(
      { id: 'film', kind: 'slitting' },
      {},
      {
        fulfillmentStatus: 'COMPLETE',
        slitting: { patterns: [{ repetitions: 3 }, { repetitions: 2 }] },
        metrics: [{ name: 'usableAreaUtilization', value: 94.5 }]
      },
      25
    );
    expect(slitPass.pass).toBe(true);
    expect(slitPass.badgeText).toContain('5 车');

    const guilCase = SHOWCASE_CASES.find((c: any) => c.id === 'GUILLOTINE');
    const guilPass = evaluateCaseResult(
      guilCase,
      {},
      {
        fulfillmentStatus: 'COMPLETE',
        layout: { placements: [{ id: 1 }] },
        metrics: [
          { name: 'usableAreaUtilization', value: 70 },
          { name: 'processingAreaUtilization', value: 82.5 },
          { name: 'markerAreaUtilization', value: 84.0 }
        ]
      },
      18
    );
    expect(guilPass.pass).toBe(true);
    expect(guilPass.utilizationValue).toBe(84);

    const guilLow = evaluateCaseResult(
      guilCase,
      {},
      {
        fulfillmentStatus: 'COMPLETE',
        layout: { placements: [{ id: 1 }] },
        metrics: [{ name: 'processingAreaUtilization', value: 75.0 }]
      },
      18
    );
    expect(guilLow.pass).toBe(false);
  });

  it('matchesShowcaseCase 与 buildSlittingCompareRows 准确筛选并构造对比表', () => {
    const filmCase = SHOWCASE_CASES.find((c: any) => c.id === 'film');
    expect(
      matchesShowcaseCase(filmCase, {
        mainTab: 'lab',
        capFilter: '1d-slitting',
        scenarioFilter: 'all',
        activeGroup: 'all',
        searchQuery: ''
      })
    ).toBe(true);
    expect(
      matchesShowcaseCase(filmCase, {
        mainTab: 'lab',
        capFilter: 'boundary',
        scenarioFilter: 'all',
        activeGroup: 'all',
        searchQuery: ''
      })
    ).toBe(false);

    const filmReq = showcaseRequest('film');
    const rows = buildSlittingCompareRows(filmReq.problem, {
      FAST: {
        slitting: {
          patterns: [{ repetitions: 4 }],
          fulfillment: [{ missing: 0 }],
          totalOverproduced: 1
        }
      },
      QUALITY: {
        slitting: {
          patterns: [{ repetitions: 3 }],
          fulfillment: [{ missing: 0 }],
          totalOverproduced: 0
        }
      }
    });
    expect(rows[0][0]).toBe('逐规格独立分切');
    expect(rows[1]).toEqual(['快速搭切', 4, 0, 1]);
    expect(rows[2]).toEqual(['精细优化', 3, 0, 0]);
  });

  it('ShowcaseThumbnails & ShowcasePage & ShowcaseDetailPanel SSR 渲染保留关键 DOM ID', () => {
    const thumbs: ThumbKind[] = [
      'orthogonal', 'perf-speed', 'crosscut', 'defect', 'remnant', 'guillotine', 'window', 'contour',
      'marker', 'grain-lock', 'grain-free', 'slitting', 'block', 'rotate-ok', 'gap'
    ];
    for (const kind of thumbs) {
      const svgHtml = renderToStaticMarkup(React.createElement(CaseThumbSvg, { kind }));
      expect(svgHtml).toContain('class="mp-case-thumb"');
      expect(svgHtml).toContain('aria-hidden="true"');
    }

    const overviewHtml = renderToStaticMarkup(React.createElement(ShowcasePage, {}));
    expect(overviewHtml).toContain('id="case-search"');
    expect(overviewHtml).toContain('id="case-tabs"');
    expect(overviewHtml).toContain('id="case-catalogue"');
    expect(overviewHtml).toContain('疵点记录');

    const sandboxHtml = renderToStaticMarkup(React.createElement(ShowcaseInspectionSandbox, {}));
    expect(sandboxHtml).toContain('showcase-inspection-sandbox');
    expect(sandboxHtml).toContain('sandbox-solve-defects-btn');
    expect(sandboxHtml).toContain('窗帘宽幅卷 (2000mm×12m)');
    expect(sandboxHtml).toContain('污渍 / 斑点');

    const defectAvoidCase = SHOWCASE_CASES.find((c: any) => c.id === 'GARMENT_DEFECT_AVOID');
    const defectAvoidReq = showcaseRequest('GARMENT_DEFECT_AVOID');
    const defectDetailHtml = renderToStaticMarkup(
      React.createElement(ShowcaseDetailPanel, {
        selected: defectAvoidCase,
        request: defectAvoidReq,
        result: null,
        errorText: null,
        cancelledHint: false,
        busy: false,
        stateText: '待计算',
        patternIndex: 0,
        onChangePatternIndex: () => {},
        vertical: true,
        onToggleVertical: () => {},
        showPath: false,
        onToggleShowPath: () => {},
        selectionText: '提示',
        detailTab: 'data',
        onChangeDetailTab: () => {},
        activeScene: null,
        canvasRef: { current: null },
        onContextInspect: () => {},
        slitRuns: {},
        slitDraft: null,
        onPatchSlitDraft: () => {},
        onResetSlitDraft: () => {},
        caseInputSummaries: { [defectAvoidCase.id]: summarizeCaseInput(defectAvoidCase) },
        verifications: {},
        onDownloadJson: () => {},
        onCancel: () => {},
        onRun: () => {}
      })
    );
    expect(defectDetailHtml).toContain('疵点禁入区记录 (2)');

    const filmCase = SHOWCASE_CASES.find((c: any) => c.id === 'film');
    const filmReq = showcaseRequest('film');
    const detailHtml = renderToStaticMarkup(
      React.createElement(ShowcaseDetailPanel, {
        selected: filmCase,
        request: filmReq,
        result: null,
        errorText: null,
        cancelledHint: false,
        busy: false,
        stateText: '待计算',
        patternIndex: 0,
        onChangePatternIndex: () => {},
        vertical: true,
        onToggleVertical: () => {},
        showPath: false,
        onToggleShowPath: () => {},
        selectionText: '提示',
        detailTab: 'data',
        onChangeDetailTab: () => {},
        activeScene: null,
        canvasRef: { current: null },
        onContextInspect: () => {},
        slitRuns: {},
        slitDraft: buildSlitDraftFromRequest(filmReq),
        onPatchSlitDraft: () => {},
        onResetSlitDraft: () => {},
        caseInputSummaries: { [filmCase.id]: summarizeCaseInput(filmCase) },
        verifications: {},
        onDownloadJson: () => {},
        onCancel: () => {},
        onRun: () => {}
      })
    );
    for (const id of [
      'id="demo-case-select"',
      'id="demo-fit"',
      'id="demo-rotate"',
      'id="demo-path"',
      'id="demo-canvas"',
      'id="demo-selection"',
      'id="demo-result"',
      'id="demo-slit-params"',
      'id="demo-input"',
      'id="demo-state"',
      'id="demo-input-export"',
      'id="demo-result-export"',
      'id="demo-cancel"',
      'id="demo-run"',
      'id="demo-quality"'
    ]) {
      expect(detailHtml).toContain(id);
    }
  });

  it('一维真实示例已脱敏命名为真实示例 1/2/3 且新增宣传页对齐算例输入契约有效', () => {
    expect(SHOWCASE_CASES.filter((c: any) => ['film-real-1', 'film-real-2', 'film-real-3'].includes(c.id)).map((c: any) => c.name)).toEqual([
      '真实示例 1',
      '真实示例 2',
      '真实示例 3'
    ]);
    for (const key of ['film-real-1', 'film-real-2', 'film-real-3'] as const) {
      const orders = LINEAR_SCENARIOS[key].input.orderItems;
      expect(orders.length).toBeGreaterThan(10);
      for (const item of orders) {
        expect(item.messageText).toMatch(/^需求 #\d+$/);
      }
    }
    const serialized = JSON.stringify(SHOWCASE_CASES) + JSON.stringify(LINEAR_SCENARIOS);
    expect(serialized).not.toMatch(/反射膜|T29_DJY|T10_ESY|Samsung|诚誉兴|长阳/);

    const defectReq: any = showcaseRequest('GARMENT_DEFECT_AVOID');
    expect(defectReq.problem.material.exclusions).toHaveLength(2);
    expect(defectReq.problem.process.mode).toBe('CONTOUR');

    const lockReq: any = showcaseRequest('GARMENT_GRAIN_LOCK');
    const halfReq: any = showcaseRequest('GARMENT_HALF_TURN');
    expect(lockReq.problem.parts.every((pt: any) => pt.allowRotation === false && pt.allowHalfTurn === false)).toBe(true);
    expect(halfReq.problem.parts.every((pt: any) => pt.allowRotation === false && pt.allowHalfTurn === true)).toBe(true);

    const offcutReq: any = showcaseRequest('GARMENT_OFFCUT_FILL');
    expect(offcutReq.problem.process.pieceGap).toBe(5);
    expect(offcutReq.problem.parts.some((pt: any) => pt.name.includes('袋布'))).toBe(true);
    expect(offcutReq.problem.parts.some((pt: any) => pt.name.includes('绑带'))).toBe(true);
  });

  it('新增 6 个内核性能基准算例契约有效、支持非通切/36角/条序重排且无敏感词', () => {
    const perfIds = [
      'PERF_PINWHEEL_ORTHO',
      'PERF_ORTHO_MIX200',
      'PERF_GUILLOTINE_2000',
      'PERF_IRREGULAR_FREE36',
      'PERF_IRREGULAR_200',
      'PERF_SLIT_JOINT_MOSP'
    ];
    for (const id of perfIds) {
      const c = SHOWCASE_CASES.find((item: any) => item.id === id);
      expect(c).toBeDefined();
      expect(getCaseMeta(c).capGroup).toBe('kernel-perf');
      const req = showcaseRequest(id);
      expect(req.schemaVersion).toBe('2.0');
    }

    const pinwheelCase = SHOWCASE_CASES.find((c: any) => c.id === 'PERF_PINWHEEL_ORTHO');
    expect(summarizeCaseInput(pinwheelCase).engineBadge).toBe('2D 非通切');
    const pinwheelReq: any = showcaseRequest('PERF_PINWHEEL_ORTHO');
    expect(pinwheelReq.problem.process.mode).toBe('ORTHOGONAL');
    expect(pinwheelReq.problem.process.firstStageOrientation).toBe('none');

    const free36Req: any = showcaseRequest('PERF_IRREGULAR_FREE36');
    expect(free36Req.problem.material.shape.height).toBeGreaterThanOrEqual(400);
    expect(free36Req.problem.parts[0].rule.allowedAnglesDeg).toHaveLength(36);
    expect(free36Req.problem.timeLimitSeconds).toBe(4);

    const guil2000Req: any = showcaseRequest('PERF_GUILLOTINE_2000');
    expect(guil2000Req.problem.timeLimitSeconds).toBe(5);

    const irreg200Req: any = showcaseRequest('PERF_IRREGULAR_200');
    expect(irreg200Req.problem.timeLimitSeconds).toBe(6);

    const slitJointReq: any = showcaseRequest('PERF_SLIT_JOINT_MOSP');
    expect(slitJointReq.problem.knifeSequenceMode).toBe('JOINT_STRIP_MOSP');
    expect(slitJointReq.problem.orders).toHaveLength(17);
    expect(slitJointReq.problem.timeLimitSeconds).toBe(15);
    const slitDraft = buildSlitDraftFromRequest(slitJointReq);
    expect(slitDraft.knifeSequenceMode).toBe('JOINT_STRIP_MOSP');
    const appliedLegacy = applySlitDraftToRequest(
      slitJointReq,
      { ...slitDraft, knifeSequenceMode: 'LEGACY', maxOpenStacks: 0 },
      'FAST'
    );
    expect(appliedLegacy.problem).not.toHaveProperty('knifeSequenceMode');

    // 1D showcaseScene 优先按物理 stripOrderMm 渲染
    const scene = showcaseScene(
      slitJointReq,
      {
        slitting: {
          patterns: [
            {
              lengthMm: 1350,
              stations: [{ widthMm: 700, countPerRepetition: 1 }, { widthMm: 900, countPerRepetition: 1 }],
              stripOrderMm: [900, 700]
            }
          ]
        }
      },
      0
    );
    expect(scene.segments[0].pieces.map((p: any) => p.dv)).toEqual([900, 700]);
  });

  it('内核性能实时对标实验室套件度量、A/B 摘要与 SSR 渲染通过', () => {
    expect(KERNEL_BENCHMARK_SUITES).toHaveLength(6);
    const pwSuite = KERNEL_BENCHMARK_SUITES[0];
    const priSnap = extractSuiteSnapshot(
      pwSuite.buildPrimaryRequest(),
      {
        fulfillmentStatus: 'COMPLETE',
        layout: { engine: 'cutkernel-orthogonal', status: 'FEASIBLE', elapsedMs: 4, placements: [1, 2, 3, 4, 5] },
        metrics: [{ name: 'processingAreaUtilization', value: 100.0 }]
      },
      35
    );
    const baseSnap = extractSuiteSnapshot(
      pwSuite.buildBaselineRequest!(),
      {
        fulfillmentStatus: 'INCOMPLETE',
        layout: { engine: 'cutkernel-guillotine', status: 'FEASIBLE', elapsedMs: 1200, placements: [1, 2, 3, 4] },
        metrics: [{ name: 'processingAreaUtilization', value: 76.0 }]
      },
      1230
    );
    expect(priSnap.kernelElapsedMs).toBe(4);
    expect(computeAbHeadline(pwSuite, priSnap, baseSnap)).toContain('+24 pp');

    const dash = summarizeBenchmarkDashboard({
      'pinwheel-ortho-vs-guillotine': { status: 'done', primary: priSnap, baseline: baseSnap }
    });
    expect(dash.completedCount).toBe(1);
    expect(dash.pinwheelText).toContain('+24 pp');
    expect(dash.mix200Text).toBe('待实测');

    const benchHtml = renderToStaticMarkup(
      React.createElement(ShowcaseKernelBenchmarkPanel, {
        verifications: {},
        onCacheVerification: () => {}
      })
    );
    expect(benchHtml).toContain('id="kernel-benchmark-panel"');
    expect(benchHtml).toContain('id="kb-run-all-btn"');
    expect(benchHtml).toContain('风车非通切 vs 直刀通切');
  });
});
