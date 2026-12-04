import { describe, expect, it } from 'vitest';
import {
  DEFAULT_STUDIO_SETTINGS,
  buildSlittingPhysicalConstraintFields,
  extractSlittingSolverOptions,
  validateSlittingPhysicalConstraints
} from '../../../store/studioSettings';
import {
  DEFAULT_MAX_EXTRA_ROLLS,
  buildSlittingBatchRegularizationFields,
  buildSlittingOptimizationRequest,
  computeSlittingPatternBatchStats,
  describeBatchRegularizationBadge,
  estimateEvenHalfspaceMinOverproduction,
  extractSlittingBatchRegularization,
  extractSlittingKnifeMetrics,
  extractSlittingSequenceGroupSummary,
  formatBatchRegularizationUtilizationNote,
  resolveSlittingSequenceGroupSummary,
  shouldPersistConfirm2DShape,
  validateSlittingBatchRegularization
} from '../useWorkbenchSolver';
import { extractSlittingKnifeSequenceSummary } from '../solverRequestBuilders';
import {
  annotateBoardPiecesWithReinspection,
  computeTaskExecutionProjection
} from '../../CuttingWorkbenchPage';
import { receiptSummary, effectivePieceResults } from '../../../lib/model/quality.js';
import type { BoardPlacedPiece } from '../../../components/WorkbenchBoardCanvas';

describe('一维物理刀架硬约束请求体构建与换刀结果提取', () => {
  const sampleOrders = [
    { id: '1', name: '宽条A', widthMm: 1080, lengthMm: 2000, quantity: 10 },
    { id: '2', name: '宽条B', widthMm: 760, lengthMm: 2000, quantity: 12 }
  ];

  it('默认物理约束全部为 0 或未配置时，problem 不注入物理刀架字段（零回归兼容）', () => {
    expect(
      validateSlittingPhysicalConstraints(
        {
          maxKnives: 0,
          minBladeSpacingMm: 0,
          kerfMm: 0,
          forbiddenNarrowEdgeMinMm: 0,
          forbiddenNarrowEdgeMaxMm: 0
        },
        760
      )
    ).toBeNull();

    const req = buildSlittingOptimizationRequest({
      profile: 'FAST',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 30,
      timeLimitSeconds: 30,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      physicalConstraints: {
        maxKnives: 0,
        minBladeSpacingMm: 0,
        kerfMm: 0,
        forbiddenNarrowEdgeMinMm: 0,
        forbiddenNarrowEdgeMaxMm: 0
      },
      clientRequestId: 'slit-test-default'
    });

    expect(req.problemType).toBe('SLITTING_1D');
    expect(req.problem).not.toHaveProperty('maxKnives');
    expect(req.problem).not.toHaveProperty('minBladeSpacingMm');
    expect(req.problem).not.toHaveProperty('kerfMm');
    expect(req.problem).not.toHaveProperty('forbiddenNarrowEdgeMinMm');
    expect(req.problem).not.toHaveProperty('forbiddenNarrowEdgeMaxMm');
  });

  it('软收尾关闭时省略两个字段，开启时保留显式零车上限', () => {
    const input = {
      profile: 'QUALITY' as const, motherWidthMm: 4600, leftTrimMm: 100, rightTrimMm: 100,
      minWidthMm: 4350, maxWidthMm: 4400, widthStepMm: 10, totalOverCap: 0,
      timeLimitSeconds: 30, fixedLengthMm: 2000, orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS)
    };
    const baseline = buildSlittingOptimizationRequest(input).problem;
    expect(buildSlittingOptimizationRequest({ ...input, softMinWidthMm: null, maxTailRolls: 1 }).problem)
      .toEqual(baseline);
    expect(buildSlittingOptimizationRequest({ ...input, softMinWidthMm: 4200 }).problem)
      .toEqual({ ...baseline, softMinWidthMm: 4200, maxTailRolls: 2 });
    expect(buildSlittingOptimizationRequest({ ...input, softMinWidthMm: 4200, maxTailRolls: 0 }).problem)
      .toEqual({ ...baseline, softMinWidthMm: 4200, maxTailRolls: 0 });
  });

  it('配置正值物理刀架约束时，按 SlittingProblem.java 精确字段名透传到 SLITTING_1D problem', () => {
    const physical = {
      maxKnives: 6,
      minBladeSpacingMm: 120,
      kerfMm: 4,
      forbiddenNarrowEdgeMinMm: 5,
      forbiddenNarrowEdgeMaxMm: 35
    };
    expect(validateSlittingPhysicalConstraints(physical, 760)).toBeNull();
    expect(buildSlittingPhysicalConstraintFields(physical)).toEqual(physical);

    const req = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4200,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 20,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      physicalConstraints: physical,
      clientRequestId: 'slit-test-physical'
    });

    expect(req.problem.maxKnives).toBe(6);
    expect(req.problem.minBladeSpacingMm).toBe(120);
    expect(req.problem.kerfMm).toBe(4);
    expect(req.problem.forbiddenNarrowEdgeMinMm).toBe(5);
    expect(req.problem.forbiddenNarrowEdgeMaxMm).toBe(35);
  });

  it('危险细边丝禁区允许下限=0、上限>0，但拦截单填下限或下限大于上限或最小刀距大于订单宽', () => {
    expect(
      buildSlittingPhysicalConstraintFields({
        forbiddenNarrowEdgeMinMm: 0,
        forbiddenNarrowEdgeMaxMm: 25
      })
    ).toEqual({
      forbiddenNarrowEdgeMinMm: 0,
      forbiddenNarrowEdgeMaxMm: 25
    });

    expect(
      validateSlittingPhysicalConstraints({
        forbiddenNarrowEdgeMinMm: 15,
        forbiddenNarrowEdgeMaxMm: 0
      })
    ).toContain('上限');

    expect(
      validateSlittingPhysicalConstraints({
        forbiddenNarrowEdgeMinMm: 40,
        forbiddenNarrowEdgeMaxMm: 20
      })
    ).toContain('不能大于');

    expect(
      validateSlittingPhysicalConstraints({ minBladeSpacingMm: 800 }, 760)
    ).toContain('小于机台最小物理刀距');
  });

  it('从后端 SlittingResult 准确提取 estimatedKnifeChanges 与 knifeChangesSaved（含合法 0 值）', () => {
    expect(
      extractSlittingKnifeMetrics({ estimatedKnifeChanges: 4, knifeChangesSaved: 3 })
    ).toEqual({ estimatedKnifeChanges: 4, knifeChangesSaved: 3 });

    expect(
      extractSlittingKnifeMetrics({ estimatedKnifeChanges: 0, knifeChangesSaved: 0 })
    ).toEqual({ estimatedKnifeChanges: 0, knifeChangesSaved: 0 });

    expect(extractSlittingKnifeMetrics({})).toEqual({
      estimatedKnifeChanges: null,
      knifeChangesSaved: null
    });
  });
});

describe('工作台报工与复检判废实绩投影（与质检页 / 履约账本 100% 同源口径）', () => {
  it('聚合任务报工净合格件、复检判废扣回与待补排余量，且自动忽略已冲销报工与已撤销复检', () => {
    const activeReport = {
      reportId: 'PLAN-101',
      planId: 'PLAN-101',
      schemeId: 'SCH-001',
      taskId: 'TASK-A',
      status: 'CONFIRMED',
      pieceResults: [
        { pieceId: 1, demandId: 1, name: '客厅主帘', outcome: 'QUALIFIED', w: 800, l: 1200 },
        { pieceId: 2, demandId: 1, name: '客厅主帘', outcome: 'QUALIFIED', w: 800, l: 1200 },
        { pieceId: 3, demandId: 2, name: '短帘', outcome: 'QUALIFIED', w: 600, l: 900 },
        { pieceId: 4, demandId: 2, name: '短帘', outcome: 'REJECTED', w: 600, l: 900 }
      ],
      qualityDispositions: [
        {
          id: 'DISP-1',
          command: { pieceId: 2, disposition: 'SCRAP', inspector: '质检甲', reason: '抽丝破损' }
        },
        {
          id: 'DISP-2',
          command: { pieceId: 3, disposition: 'REMNANT', inspector: '质检甲', reason: '角部污渍转料头' },
          revocation: { operator: '主管', reason: '误判撤销' }
        }
      ]
    };
    const reversedReport = {
      reportId: 'PLAN-REV',
      planId: 'PLAN-REV',
      schemeId: 'SCH-OLD',
      taskId: 'TASK-A',
      status: 'REVERSED',
      pieceResults: [{ pieceId: 1, demandId: 1, name: '冲销片', outcome: 'QUALIFIED', w: 500, l: 500 }],
      qualityDispositions: []
    };

    const projection = computeTaskExecutionProjection({
      taskId: 'TASK-A',
      rawReports: [activeReport, reversedReport],
      openRemainingCount: 3
    });

    // 与 ReconciliationPage 使用的 receiptSummary 校验 100% 一致
    const expectedFromQuality = receiptSummary(activeReport, effectivePieceResults);
    expect(projection).not.toBeNull();
    expect(projection!.reportCount).toBe(1);
    expect(projection!.netQualifiedCount).toBe(expectedFromQuality.qualified); // 2 片（#1 与已撤销复检的 #3）
    expect(projection!.rejectedTotalCount).toBe(expectedFromQuality.rejected); // 2 片（复检判废 #2 + 初始不良 #4）
    expect(projection!.reinspectionDisposedTotal).toBe(expectedFromQuality.dispositions); // 1 片生效复检处置
    expect(projection!.reinspectionScrapCount).toBe(1);
    expect(projection!.reinspectionRemnantCount).toBe(0);
    expect(projection!.openRemainingCount).toBe(3);

    const schemeExec = projection!.bySchemeId.get('SCH-001');
    expect(schemeExec).toBeDefined();
    expect(schemeExec!.disposedPieces.has(2)).toBe(true);
    expect(schemeExec!.disposedPieces.has(3)).toBe(false); // 已撤销不标注

    // 画布裁片标注：对已判废的 pieceId=2 打上「复检判废」标签并刷新签名 ID
    const pieces: BoardPlacedPiece[] = [
      { id: 1, index: 0, demandId: 1, demandKey: '1', name: '客厅主帘', x: 0, y: 0, width: 800, height: 1200 },
      { id: 2, index: 1, demandId: 1, demandKey: '1', name: '客厅主帘', x: 800, y: 0, width: 800, height: 1200 },
      { id: 3, index: 2, demandId: 2, demandKey: '2', name: '短帘', x: 0, y: 1200, width: 600, height: 900 }
    ];
    const annotated = annotateBoardPiecesWithReinspection(pieces, schemeExec);
    expect(annotated[0].name).toBe('客厅主帘');
    expect(annotated[1].name).toBe('[复检判废] 客厅主帘');
    expect(annotated[1].id).toBe('2-REINSPECTED');
    expect(annotated[2].name).toBe('短帘');
  });

  it('报工记录未携带 schemeId 时可通过 taskSchemes.linkedPlanIds 准确回溯方案并标注转料头判废片', () => {
    const rawReport = {
      planId: 'PLAN-LINKED-9',
      taskId: 'TASK-B',
      status: 'CONFIRMED',
      pieceResults: [
        { pieceId: 1, demandId: 1, name: '飘窗帘', outcome: 'QUALIFIED', w: 600, l: 900 }
      ],
      qualityDispositions: [
        {
          id: 'DISP-9',
          command: { pieceId: 1, disposition: 'REMNANT', inspector: '质检乙', reason: '色差转料头' }
        }
      ]
    };

    const projection = computeTaskExecutionProjection({
      taskId: 'TASK-B',
      rawReports: [rawReport],
      taskSchemes: [{ id: 'SCH-LINKED-9', linkedPlanIds: ['PLAN-LINKED-9'] }],
      openRemainingCount: 1
    });

    const schemeExec = projection?.bySchemeId.get('SCH-LINKED-9');
    expect(schemeExec).toBeDefined();
    expect(projection!.reinspectionRemnantCount).toBe(1);
    expect(projection!.netQualifiedCount).toBe(0);

    const pieces: BoardPlacedPiece[] = [
      { id: 'm-1', index: 0, demandId: 1, demandKey: '1', name: '飘窗帘', x: 0, y: 0, width: 600, height: 900 }
    ];
    const annotated = annotateBoardPiecesWithReinspection(pieces, schemeExec);
    expect(annotated[0].name).toBe('[复检判废·转料头] 飘窗帘');
  });

  it('2D 方案确认落库同时兼容 POLYGON 与带内孔 holes 的矩形外壳，保证 shape.holes 不被剥离', () => {
    const rectWithoutHole = [{ shape: { type: 'RECTANGLE', width: 600, height: 800 } }];
    const rectWithHole = [
      {
        shape: {
          type: 'RECTANGLE',
          width: 600,
          height: 800,
          holes: [[{ x: 100, y: 100 }, { x: 200, y: 100 }, { x: 200, y: 200 }, { x: 100, y: 200 }]]
        }
      }
    ];
    const polygonDemand = [{ shape: { type: 'POLYGON', width: 500, height: 700 } }];

    expect(shouldPersistConfirm2DShape(rectWithoutHole)).toBe(false);
    expect(shouldPersistConfirm2DShape(rectWithHole)).toBe(true);
    expect(shouldPersistConfirm2DShape(polygonDemand)).toBe(true);
    expect(shouldPersistConfirm2DShape(rectWithoutHole, rectWithHole)).toBe(true);
  });
});

describe('一维批量规整（去奇数车/去零碎车）请求构建、最小凑偶估算与结果投影', () => {
  const sampleOrders = [
    { id: '1', name: '宽条A', widthMm: 1080, lengthMm: 2000, quantity: 7, surfaceTreatment: '单面电晕' },
    { id: '2', name: '宽条B', widthMm: 760, lengthMm: 2000, quantity: 2, surfaceTreatment: '单面电晕' },
    { id: '3', name: '宽条C', widthMm: 520, lengthMm: 2000, quantity: 10, surfaceTreatment: '单面电晕' }
  ];

  it('模式为 OFF 或未配置时，SLITTING_1D problem 严格省略全部批量规整字段（零哈希变化）', () => {
    expect(buildSlittingBatchRegularizationFields({ batchRegularizationMode: 'OFF' })).toEqual({});
    expect(validateSlittingBatchRegularization({ batchRegularizationMode: 'OFF', minRepetitionsPerPattern: 3 })).toBeNull();

    const req = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 0,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      batchRegularization: {
        batchRegularizationMode: 'OFF',
        minRepetitionsPerPattern: 4,
        maxExtraRolls: 4
      },
      clientRequestId: 'slit-breg-off'
    });

    expect(req.problem).not.toHaveProperty('batchRegularizationMode');
    expect(req.problem).not.toHaveProperty('minRepetitionsPerPattern');
    expect(req.problem).not.toHaveProperty('maxExtraRolls');
  });

  it('启用 ZERO_OVER_EVEN 与 EVEN_HALFSPACE 时精确透传 3 个契约字段，并拦截非法批量与微涨上限', () => {
    const reqZero = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 0,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      batchRegularization: {
        batchRegularizationMode: 'ZERO_OVER_EVEN',
        minRepetitionsPerPattern: 4,
        maxExtraRolls: 2
      },
      clientRequestId: 'slit-breg-zero'
    });
    expect(reqZero.problem.batchRegularizationMode).toBe('ZERO_OVER_EVEN');
    expect(reqZero.problem.minRepetitionsPerPattern).toBe(4);
    expect(reqZero.problem.maxExtraRolls).toBe(2);

    const reqDefaultZeroExtra = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 0,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      batchRegularization: {
        batchRegularizationMode: 'ZERO_OVER_EVEN'
      },
      clientRequestId: 'slit-breg-default-0'
    });
    expect(DEFAULT_MAX_EXTRA_ROLLS).toBe(0);
    expect(reqDefaultZeroExtra.problem.maxExtraRolls).toBe(0);

    const reqEven = buildSlittingOptimizationRequest({
      profile: 'FAST',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 15,
      timeLimitSeconds: 30,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      batchRegularization: {
        batchRegularizationMode: 'EVEN_HALFSPACE',
        minRepetitionsPerPattern: 6,
        maxExtraRolls: 5
      },
      clientRequestId: 'slit-breg-even'
    });
    expect(reqEven.problem.batchRegularizationMode).toBe('EVEN_HALFSPACE');
    expect(reqEven.problem.minRepetitionsPerPattern).toBe(6);
    expect(reqEven.problem.maxExtraRolls).toBe(5);

    expect(
      validateSlittingBatchRegularization({
        batchRegularizationMode: 'EVEN_HALFSPACE',
        minRepetitionsPerPattern: 3,
        maxExtraRolls: 4
      })
    ).toContain('偶数');
    expect(
      validateSlittingBatchRegularization({
        batchRegularizationMode: 'ZERO_OVER_EVEN',
        minRepetitionsPerPattern: 4,
        maxExtraRolls: 101
      })
    ).toContain('0–100');
  });

  it('按工艺组(卷长+表面处理+宽幅)聚合准确估算 EVEN_HALFSPACE 最小凑偶超产', () => {
    const orders = [
      // 同组同宽 1080mm 两笔订单 3+4=7 -> 凑偶到 8 (+1)
      { widthMm: 1080, lengthMm: 2000, quantity: 3, surfaceTreatment: '电晕' },
      { widthMm: 1080, lengthMm: 2000, quantity: 4, surfaceTreatment: '电晕' },
      // 极小偶数需求 2 (< 4) -> 补到 4 (+2)
      { widthMm: 760, lengthMm: 2000, quantity: 2, surfaceTreatment: '电晕' },
      // 极小奇数需求 1 (< 4) -> 补到 4 (+3)
      { widthMm: 620, lengthMm: 2000, quantity: 1, surfaceTreatment: '电晕' },
      // 已达标偶数 10 -> +0
      { widthMm: 520, lengthMm: 2000, quantity: 10, surfaceTreatment: '电晕' }
    ];
    const est = estimateEvenHalfspaceMinOverproduction(orders, 4, 2000);
    expect(est).toEqual({
      minOverproductionRolls: 6,
      oddWidthGroupCount: 2,
      smallDemandGroupCount: 2
    });
  });

  it('准确提取 SlittingResult.batchRegularization 摘要并映射结果徽标（含 0 奇 0 碎、零超产与自动回退）', () => {
    expect(extractSlittingBatchRegularization({})).toBeNull();

    const perfect = extractSlittingBatchRegularization({
      batchRegularization: {
        requestedMode: 'EVEN_HALFSPACE',
        appliedMode: 'EVEN_HALFSPACE',
        oddPatternCount: 0,
        smallPatternCount: 0,
        minRepetitionsObserved: 4,
        extraRollsUsed: 3,
        fallbackTriggered: false,
        fallbackReason: null
      }
    });
    expect(perfect).toEqual({
      requestedMode: 'EVEN_HALFSPACE',
      appliedMode: 'EVEN_HALFSPACE',
      oddPatternCount: 0,
      smallPatternCount: 0,
      minRepetitionsObserved: 4,
      extraRollsUsed: 3,
      fallbackTriggered: false,
      fallbackReason: null
    });
    const perfectBadge = describeBatchRegularizationBadge(perfect!);
    expect(perfectBadge.tone).toBe('ok');
    expect(perfectBadge.label).toBe('0 奇数 · 0 零碎');
    expect(perfectBadge.compactLabel).toBe('全偶≥4车');

    const zeroOver = extractSlittingBatchRegularization({
      batchRegularization: {
        requestedMode: 'ZERO_OVER_EVEN',
        appliedMode: 'ZERO_OVER_EVEN',
        oddPatternCount: 2,
        smallPatternCount: 1,
        minRepetitionsObserved: 2,
        extraRollsUsed: 0,
        fallbackTriggered: false
      }
    });
    const zeroBadge = describeBatchRegularizationBadge(zeroOver!);
    expect(zeroBadge.tone).toBe('info');
    expect(zeroBadge.label).toBe('零超产规整 · 仅 2 组奇数');
    expect(zeroBadge.title).toContain('0 涨车（利用率无损）');
    expect(formatBatchRegularizationUtilizationNote(zeroOver, 585, 95.64)).toBe('0 涨车 · 利用率无损');
    expect(formatBatchRegularizationUtilizationNote(perfect, 588, 95.16)).toContain('+3车（利用率约 -0.49%）');

    const fallback = extractSlittingBatchRegularization({
      batchRegularization: {
        requestedMode: 'EVEN_HALFSPACE',
        appliedMode: 'OFF',
        oddPatternCount: 5,
        smallPatternCount: 3,
        minRepetitionsObserved: 1,
        extraRollsUsed: 0,
        fallbackTriggered: true,
        fallbackReason: '所需最小凑偶超产 11 卷超过当前超产上限 0 卷'
      }
    });
    const fbBadge = describeBatchRegularizationBadge(fallback!);
    expect(fbBadge.tone).toBe('warn');
    expect(fbBadge.label).toBe('已自动回退标准解');
    expect(fbBadge.title).toContain('超过当前超产上限');

    expect(
      computeSlittingPatternBatchStats([
        { repetitions: 6 },
        { repetitions: 4 },
        { repetitions: 7 },
        { repetitions: 2 }
      ])
    ).toEqual({
      oddPatternCount: 1,
      smallPatternCount: 1,
      minRepetitionsObserved: 2
    });

    const reqDefaultEngine = buildSlittingOptimizationRequest({
      profile: 'FAST',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 30,
      timeLimitSeconds: 30,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions(DEFAULT_STUDIO_SETTINGS),
      clientRequestId: 'slit-eng-default'
    });
    expect(reqDefaultEngine.problem).not.toHaveProperty('engine');

    const reqHighsEngine = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 0,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions({ ...DEFAULT_STUDIO_SETTINGS, slitEngine: 'highs-1d' }),
      clientRequestId: 'slit-eng-highs'
    });
    expect(reqHighsEngine.problem.engine).toBe('highs-1d');

    expect(extractSlittingSequenceGroupSummary({})).toBeNull();
    const extractedSeq = extractSlittingSequenceGroupSummary({
      sequenceGroupSummary: {
        totalSequenceGroups: 34,
        distinctOrderCount: 29,
        oddCarGroups: 8,
        oneCarGroups: 2,
        smallCarGroups: 10
      }
    });
    expect(extractedSeq).toEqual({
      totalSequenceGroups: 34,
      distinctOrderCount: 29,
      oddCarGroups: 8,
      oneCarGroups: 2,
      smallCarGroups: 10
    });
    expect(
      resolveSlittingSequenceGroupSummary({
        sequenceGroupSummary: extractedSeq,
        patterns: [{ repetitions: 10 }],
        fulfillment: [{ orderId: 'O1', produced: 20 }]
      })
    ).toEqual(extractedSeq);
    expect(
      resolveSlittingSequenceGroupSummary({
        sequenceGroupSummary: null,
        patterns: [{ repetitions: 6 }, { repetitions: 1 }, { repetitions: 3 }],
        fulfillment: [
          { orderId: 'O1', produced: 10 },
          { orderId: 'O2', produced: 5 },
          { orderId: 'O3', produced: 0 }
        ]
      })
    ).toEqual({
      totalSequenceGroups: 3,
      distinctOrderCount: 2,
      oddCarGroups: 2,
      oneCarGroups: 1,
      smallCarGroups: 2
    });
  });

  it('一维换刀条序联合优化与开放栈上限请求构建及 knifeSequenceSummary 提取', () => {
    const reqJoint = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 0,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions({
        ...DEFAULT_STUDIO_SETTINGS,
        slitKnifeSequenceMode: 'JOINT_STRIP_MOSP',
        slitMaxOpenStacks: 4
      }),
      clientRequestId: 'slit-joint-mosp'
    });
    expect(reqJoint.problem.knifeSequenceMode).toBe('JOINT_STRIP_MOSP');
    expect(reqJoint.problem.maxOpenStacks).toBe(4);

    const reqLegacy = buildSlittingOptimizationRequest({
      profile: 'QUALITY',
      motherWidthMm: 4600,
      leftTrimMm: 100,
      rightTrimMm: 100,
      minWidthMm: 4300,
      maxWidthMm: 4400,
      widthStepMm: 10,
      totalOverCap: 0,
      timeLimitSeconds: 60,
      fixedLengthMm: 2000,
      orders: sampleOrders,
      advOpts: extractSlittingSolverOptions({
        ...DEFAULT_STUDIO_SETTINGS,
        slitKnifeSequenceMode: 'LEGACY',
        slitMaxOpenStacks: 0
      }),
      clientRequestId: 'slit-legacy'
    });
    expect(reqLegacy.problem).not.toHaveProperty('knifeSequenceMode');
    expect(reqLegacy.problem).not.toHaveProperty('maxOpenStacks');

    expect(extractSlittingKnifeSequenceSummary({})).toBeNull();
    expect(
      extractSlittingKnifeSequenceSummary({
        knifeSequenceSummary: {
          mode: 'JOINT_STRIP_MOSP',
          originalKnifeChanges: 30,
          estimatedKnifeChanges: 14,
          knifeChangesSaved: 16,
          stripReorderedPatterns: 4,
          baselineMaxOpenStacks: 8,
          maxOpenStacks: 5,
          maxOpenStacksLimit: 6,
          openStackLimitSatisfied: true,
          totalOpenStackSpan: 22
        }
      })
    ).toEqual({
      mode: 'JOINT_STRIP_MOSP',
      originalKnifeChanges: 30,
      estimatedKnifeChanges: 14,
      knifeChangesSaved: 16,
      stripReorderedPatterns: 4,
      baselineMaxOpenStacks: 8,
      maxOpenStacks: 5,
      maxOpenStacksLimit: 6,
      openStackLimitSatisfied: true,
      totalOpenStackSpan: 22
    });
  });
});
