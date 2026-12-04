import { ToolFailure } from './api.mjs';
import {
  id,
  object,
  openObject,
  ref,
  LEDGER_AGGREGATE_TYPES,
  PARTIAL_ERROR_SCHEMA,
  toPartialError,
  buildWorkbenchUrl,
  matchesDimension,
  summarizeRemnantForTrace,
  buildProductionInsights
} from './schemas.mjs';

/**
 * 注册业务只读与决策分析工具（10 个，需 CUTTING_MCP_BUSINESS_READ=true）。
 */
export function registerInventoryAndInsightTools({ tool, api, config }) {
  if (!config.businessRead) return;

  tool(
    'get_cutting_task',
    '只读查询内部裁剪任务详情与当前净履约进度，不修改任务或库存。',
    object({ taskId: id }),
    { type: 'object' },
    ({ taskId }) => api('/api/v2/cutting/tasks/' + encodeURIComponent(taskId))
  );

  tool(
    'get_inventory_ledger',
    '只读分页查询内部库存流水账（使用返回的 nextCursor 作为下一页 after）；属于内部台账而非外部 WMS 对账。',
    object(
      {
        after: { type: 'integer', minimum: 0, default: 0 },
        limit: { type: 'integer', minimum: 1, maximum: 100, default: 20 },
        aggregateType: { type: 'string', enum: LEDGER_AGGREGATE_TYPES },
        aggregateId: { type: 'string', minLength: 1, maxLength: 256 }
      },
      []
    ),
    ref('InventoryLedgerPage'),
    (args) => api('/api/v2/inventory-ledger?' + new URLSearchParams({ after: 0, limit: 20, ...args }))
  );

  tool(
    'find_material_candidates',
    '只读选料与多料头/多母卷联合排产推荐（调用 /api/v2/planning/multi-material）。不预占也不扣减库存。',
    ref('MultiMaterialPlanRequest'),
    ref('MultiMaterialPlanResponse'),
    async (args) => {
      const hasTask = Boolean(args?.taskId);
      const hasModel = Boolean(args?.materialModel);
      const hasDemands = Array.isArray(args?.demands) && args.demands.length > 0;
      if (!hasTask && !hasModel && !hasDemands) {
        throw new ToolFailure('INVALID_INPUT', '请至少提供 taskId、materialModel 或 demands 之一');
      }
      return api('/api/v2/planning/multi-material', args);
    }
  );

  tool(
    'get_material_trace',
    '只读查询母卷空间图（/api/v2/rolls/{rollId}/spatial-map）、派生料头谱系与关联库存流水。主源失败立即报错，辅助源失败显式记录 partialErrors 绝不静默伪装为空库存。',
    object(
      {
        rollId: id,
        includeLedger: { type: 'boolean', default: true },
        ledgerLimit: { type: 'integer', minimum: 1, maximum: 50, default: 20 }
      },
      ['rollId']
    ),
    object({
      rollId: { type: 'string' },
      spatialMap: { type: 'object' },
      derivedRemnants: { type: 'array', items: { type: 'object' } },
      ledgerEntries: { type: 'array', items: { type: 'object' } },
      degraded: { type: 'boolean' },
      partialErrors: { type: 'array', items: PARTIAL_ERROR_SCHEMA },
      summary: object({
        cutZoneCount: { type: 'integer' },
        plannedZoneCount: { type: 'integer' },
        cleanSpanCount: { type: 'integer' },
        defectCount: { type: 'integer' },
        derivedRemnantCount: { type: 'integer' },
        ledgerCount: { type: 'integer' }
      })
    }),
    async ({ rollId, includeLedger = true, ledgerLimit = 20 }) => {
      const spatialMap = await api('/api/v2/rolls/' + encodeURIComponent(rollId) + '/spatial-map');
      const [remnantsSettled, ledgerSettled] = await Promise.allSettled([
        api('/api/v2/remnants'),
        includeLedger
          ? api(
              '/api/v2/inventory-ledger?' +
                new URLSearchParams({
                  aggregateType: 'ROLL',
                  aggregateId: rollId,
                  after: '0',
                  limit: String(ledgerLimit)
                })
            )
          : Promise.resolve({ items: [] })
      ]);

      const partialErrors = [];
      let allRemnants = [];
      if (remnantsSettled.status === 'fulfilled') {
        const remnantsRaw = remnantsSettled.value;
        allRemnants = Array.isArray(remnantsRaw)
          ? remnantsRaw
          : Array.isArray(remnantsRaw?.items)
          ? remnantsRaw.items
          : [];
      } else {
        partialErrors.push(toPartialError('remnants', remnantsSettled.reason));
      }

      let ledgerEntries = [];
      if (ledgerSettled.status === 'fulfilled') {
        ledgerEntries = Array.isArray(ledgerSettled.value?.items) ? ledgerSettled.value.items : [];
      } else {
        partialErrors.push(toPartialError('inventory-ledger', ledgerSettled.reason));
      }

      const derivedRemnants = allRemnants
        .filter((r) => String(r?.sourceRollId || '') === rollId)
        .map(summarizeRemnantForTrace);

      return {
        rollId,
        spatialMap,
        derivedRemnants,
        ledgerEntries,
        degraded: partialErrors.length > 0,
        partialErrors,
        summary: {
          cutZoneCount: Array.isArray(spatialMap?.cutZones) ? spatialMap.cutZones.length : 0,
          plannedZoneCount: Array.isArray(spatialMap?.plannedZones) ? spatialMap.plannedZones.length : 0,
          cleanSpanCount: Array.isArray(spatialMap?.cleanSpans) ? spatialMap.cleanSpans.length : 0,
          defectCount: Array.isArray(spatialMap?.defects) ? spatialMap.defects.length : 0,
          derivedRemnantCount: derivedRemnants.length,
          ledgerCount: ledgerEntries.length
        }
      };
    }
  );

  tool(
    'analyze_production_insights',
    '只读工厂运营归因：汇总账实对账异常、实绩成本与废料偏差、跨订单备料缺口及待排需求负荷，严格区分事实与建议；任意辅助源失败显式记录 partialErrors 绝不吞错。',
    object(
      {
        defaultUnitPricePerSqm: { type: 'number', minimum: 0.01, maximum: 100000 },
        remnantResidualFactor: { type: 'number', minimum: 0, maximum: 1 },
        safetyBufferPct: { type: 'number', minimum: 0, maximum: 200 },
        defaultRollLengthM: { type: 'number', minimum: 1, maximum: 5000 }
      },
      []
    ),
    object({
      generatedAt: { type: 'string' },
      reconciliation: { type: 'object' },
      costSummary: ref('CostSummaryResponse'),
      procurement: ref('ProcurementSuggestionsResponse'),
      degraded: { type: 'boolean' },
      partialErrors: { type: 'array', items: PARTIAL_ERROR_SCHEMA },
      pendingDemandSummary: object({
        dataAvailable: { type: 'boolean' },
        totalTasks: { type: 'integer' },
        pendingTaskCount: { type: 'integer' },
        totalOpenPieces: { type: 'integer' }
      }),
      insights: {
        type: 'array',
        items: object({
          category: { type: 'string' },
          severity: { type: 'string' },
          fact: { type: 'string' },
          cause: { type: 'string' },
          recommendation: { type: 'string' }
        })
      }
    }),
    async ({
      defaultUnitPricePerSqm = 25,
      remnantResidualFactor = 0.7,
      safetyBufferPct = 15,
      defaultRollLengthM = 50
    } = {}) => {
      const costParams = new URLSearchParams({
        defaultUnitPricePerSqm: String(defaultUnitPricePerSqm),
        remnantResidualFactor: String(remnantResidualFactor)
      });
      const procParams = new URLSearchParams({
        safetyBufferPct: String(safetyBufferPct),
        defaultRollLengthM: String(defaultRollLengthM)
      });

      const [coreResults, demandSettled] = await Promise.all([
        Promise.all([
          api('/api/v2/inventory-ledger/reconciliation'),
          api('/api/v2/analytics/cost-summary?' + costParams.toString()),
          api('/api/v2/analytics/procurement-suggestions?' + procParams.toString())
        ]),
        api('/api/v2/demand-pool').then(
          (value) => ({ status: 'fulfilled', value }),
          (reason) => ({ status: 'rejected', reason })
        )
      ]);
      const [reconciliation, costSummary, procurement] = coreResults;

      const partialErrors = [];
      let demandPool = [];
      let demandPoolError = null;
      if (demandSettled.status === 'fulfilled') {
        demandPool = Array.isArray(demandSettled.value) ? demandSettled.value : [];
      } else {
        demandPoolError = toPartialError('demand-pool', demandSettled.reason);
        partialErrors.push(demandPoolError);
      }

      const { pendingDemandSummary, insights } = buildProductionInsights({
        reconciliation,
        costSummary,
        procurement,
        demandPool,
        demandPoolError
      });

      return {
        generatedAt: new Date().toISOString(),
        reconciliation,
        costSummary,
        procurement,
        degraded: partialErrors.length > 0,
        partialErrors,
        pendingDemandSummary,
        insights
      };
    }
  );

  tool(
    'list_demand_pool',
    '只读查询多维待排需求池（GET /api/v2/demand-pool），支持按维度、品号、优先级与是否仅看未齐套任务过滤，并附带每条任务的可点击前端工作台深链 URL。',
    object(
      {
        dimension: {
          type: 'string',
          enum: ['ALL', 'RECT_2D', 'CONTOUR_2D', 'SLITTING_1D', '2D', '1D'],
          default: 'ALL'
        },
        materialModel: { type: 'string', maxLength: 128 },
        priority: { type: 'string', enum: ['ALL', 'NORMAL', 'HIGH', 'URGENT'], default: 'ALL' },
        onlyOpen: { type: 'boolean', default: true },
        limit: { type: 'integer', minimum: 1, maximum: 100, default: 20 }
      },
      []
    ),
    object({
      totalMatched: { type: 'integer' },
      returnedCount: { type: 'integer' },
      onlyOpen: { type: 'boolean' },
      items: {
        type: 'array',
        items: object({
          id: { type: 'string' },
          name: { type: 'string' },
          dimension: { type: 'string' },
          materialModel: { type: 'string' },
          status: { type: 'string' },
          orderedTotal: { type: 'integer' },
          plannedTotal: { type: 'integer' },
          completedTotal: { type: 'integer' },
          openTotal: { type: 'integer' },
          dueDate: { type: ['string', 'null'] },
          priority: { type: 'string' },
          customerName: { type: ['string', 'null'] },
          requiredBatchNo: { type: ['string', 'null'] },
          requiredColor: { type: ['string', 'null'] },
          strictBatchMatch: { type: 'boolean' },
          lineCount: { type: 'integer' },
          workbenchUrl: { type: 'string' }
        })
      }
    }),
    async ({ dimension = 'ALL', materialModel = '', priority = 'ALL', onlyOpen = true, limit = 20 } = {}) => {
      const raw = await api('/api/v2/demand-pool');
      const list = Array.isArray(raw) ? raw : [];
      const modelNeedle = String(materialModel || '').trim().toLowerCase();
      const filtered = list.filter((t) => {
        if (!matchesDimension(t?.dimension, dimension)) return false;
        if (modelNeedle && !String(t?.materialModel || '').toLowerCase().includes(modelNeedle)) return false;
        const itemPriority = String(t?.priority || 'NORMAL').toUpperCase();
        if (priority !== 'ALL' && itemPriority !== priority) return false;
        const openTotal = Number(t?.openTotal ?? t?.remainingPieces ?? 0);
        if (onlyOpen && openTotal <= 0) return false;
        return true;
      });
      const sliced = filtered.slice(0, limit).map((t) => {
        const taskId = String(t?.id ?? '');
        return {
          id: taskId,
          name: String(t?.name ?? ''),
          dimension: String(t?.dimension ?? 'RECT_2D'),
          materialModel: String(t?.materialModel ?? ''),
          status: String(t?.status ?? 'OPEN'),
          orderedTotal: Number(t?.orderedTotal ?? 0),
          plannedTotal: Number(t?.plannedTotal ?? 0),
          completedTotal: Number(t?.completedTotal ?? 0),
          openTotal: Number(t?.openTotal ?? t?.remainingPieces ?? 0),
          dueDate: t?.dueDate ?? null,
          priority: String(t?.priority ?? 'NORMAL'),
          customerName: t?.customerName ?? null,
          requiredBatchNo: t?.requiredBatchNo ?? null,
          requiredColor: t?.requiredColor ?? null,
          strictBatchMatch: Boolean(t?.strictBatchMatch),
          lineCount: Array.isArray(t?.lines) ? t.lines.length : 0,
          workbenchUrl: buildWorkbenchUrl(config.origin, { taskId })
        };
      });
      return {
        totalMatched: filtered.length,
        returnedCount: sliced.length,
        onlyOpen,
        items: sliced
      };
    }
  );

  tool(
    'list_available_materials',
    '并发只读查询在库母卷（GET /api/v2/rolls）与料头（GET /api/v2/remnants），严禁静默吞错；按类型、品号、缸号、最小门幅筛选，明确区分 inspectionStatus=PASSED 可用卷与 PENDING 待检禁领卷。',
    object(
      {
        type: { type: 'string', enum: ['ALL', 'ROLL', 'REMNANT'], default: 'ALL' },
        materialModel: { type: 'string', maxLength: 128 },
        batchNo: { type: 'string', maxLength: 128 },
        minWidthMm: { type: 'number', minimum: 0, maximum: 100000 },
        includePending: { type: 'boolean', default: false },
        limit: { type: 'integer', minimum: 1, maximum: 100, default: 50 }
      },
      []
    ),
    object({
      filters: object({
        type: { type: 'string' },
        materialModel: { type: ['string', 'null'] },
        batchNo: { type: ['string', 'null'] },
        minWidthMm: { type: ['number', 'null'] },
        includePending: { type: 'boolean' }
      }),
      summary: object({
        availableRollCount: { type: 'integer' },
        pendingRollCount: { type: 'integer' },
        availableRemnantCount: { type: 'integer' },
        totalReturned: { type: 'integer' }
      }),
      rolls: {
        type: 'array',
        items: object({
          rollId: { type: 'string' },
          materialModel: { type: 'string' },
          batchNo: { type: ['string', 'null'] },
          color: { type: ['string', 'null'] },
          widthMm: { type: 'number' },
          totalLengthMm: { type: 'number' },
          remainingLengthMm: { type: 'number' },
          inspectionStatus: { type: 'string' },
          eligibleForPlanning: { type: 'boolean' },
          availabilityNote: { type: 'string' },
          defectCount: { type: 'integer' },
          storageLocation: { type: ['string', 'null'] }
        })
      },
      remnants: {
        type: 'array',
        items: object({
          remnantId: { type: 'string' },
          materialModel: { type: 'string' },
          batchNo: { type: ['string', 'null'] },
          color: { type: ['string', 'null'] },
          widthMm: { type: 'number' },
          lengthMm: { type: 'number' },
          areaM2: { type: 'number' },
          status: { type: 'string' },
          qualityGrade: { type: ['string', 'null'] },
          hasDefect: { type: 'boolean' },
          sourceRollId: { type: ['string', 'null'] },
          storageLocation: { type: ['string', 'null'] },
          eligibleForPlanning: { type: 'boolean' }
        })
      }
    }),
    async ({
      type = 'ALL',
      materialModel = '',
      batchNo = '',
      minWidthMm,
      includePending = false,
      limit = 50
    } = {}) => {
      const needRolls = type === 'ALL' || type === 'ROLL';
      const needRemnants = type === 'ALL' || type === 'REMNANT';
      const [rollsRaw, remnantsRaw] = await Promise.all([
        needRolls ? api('/api/v2/rolls') : Promise.resolve([]),
        needRemnants ? api('/api/v2/remnants') : Promise.resolve([])
      ]);

      const modelNeedle = String(materialModel || '').trim().toLowerCase();
      const batchNeedle = String(batchNo || '').trim().toLowerCase();
      const minW = Number.isFinite(minWidthMm) ? Number(minWidthMm) : 0;

      const rollsAll = Array.isArray(rollsRaw) ? rollsRaw : [];
      let pendingRollCount = 0;
      let availableRollCount = 0;

      const filteredRolls = [];
      for (const r of rollsAll) {
        const widthMm = Number(r?.width ?? r?.widthMm ?? 0);
        const remainingLengthMm = Number(r?.currentRemainingLength ?? r?.remainingLengthMm ?? 0);
        const inspectionStatus = String(r?.inspectionStatus || 'PASSED').trim().toUpperCase();
        const modelText = String(r?.rollModel ?? r?.materialModel ?? '');
        const batchText = String(r?.batchNo ?? '');

        if (remainingLengthMm <= 0) continue;
        if (widthMm < minW) continue;
        if (
          modelNeedle &&
          !modelText.toLowerCase().includes(modelNeedle) &&
          !String(r?.materialName || '').toLowerCase().includes(modelNeedle)
        ) {
          continue;
        }
        if (batchNeedle && !batchText.toLowerCase().includes(batchNeedle)) continue;

        if (inspectionStatus === 'PASSED') {
          availableRollCount++;
          filteredRolls.push({
            rollId: String(r?.rollId ?? r?.id ?? ''),
            materialModel: modelText,
            batchNo: r?.batchNo ?? null,
            color: r?.color ?? null,
            widthMm,
            totalLengthMm: Number(r?.totalLength ?? r?.totalLengthMm ?? 0),
            remainingLengthMm,
            inspectionStatus: 'PASSED',
            eligibleForPlanning: true,
            availabilityNote: '验布合格（PASSED），可直接试排与领用。',
            defectCount: Array.isArray(r?.defects) ? r.defects.length : Number(r?.defectsCount ?? 0),
            storageLocation: r?.storageLocation ?? null
          });
        } else if (inspectionStatus === 'PENDING') {
          pendingRollCount++;
          if (includePending) {
            filteredRolls.push({
              rollId: String(r?.rollId ?? r?.id ?? ''),
              materialModel: modelText,
              batchNo: r?.batchNo ?? null,
              color: r?.color ?? null,
              widthMm,
              totalLengthMm: Number(r?.totalLength ?? r?.totalLengthMm ?? 0),
              remainingLengthMm,
              inspectionStatus: 'PENDING',
              eligibleForPlanning: false,
              availabilityNote: '待检禁领卷（PENDING），完成验布放行前禁止排产或领用。',
              defectCount: Array.isArray(r?.defects) ? r.defects.length : Number(r?.defectsCount ?? 0),
              storageLocation: r?.storageLocation ?? null
            });
          }
        }
      }

      const remnantsAll = Array.isArray(remnantsRaw)
        ? remnantsRaw
        : Array.isArray(remnantsRaw?.items)
        ? remnantsRaw.items
        : [];
      const filteredRemnants = [];
      for (const rem of remnantsAll) {
        const status = String(rem?.status || 'UNKNOWN').trim().toUpperCase();
        if (status !== 'AVAILABLE') continue;
        const widthMm = Number(rem?.width ?? rem?.widthMm ?? 0);
        const lengthMm = Number(rem?.length ?? rem?.lengthMm ?? 0);
        if (widthMm < minW || lengthMm <= 0) continue;
        const modelText = String(rem?.materialBatch ?? rem?.materialModel ?? '');
        const batchText = String(rem?.batchNo ?? '');
        if (modelNeedle && !modelText.toLowerCase().includes(modelNeedle)) continue;
        if (batchNeedle && !batchText.toLowerCase().includes(batchNeedle) && !modelText.toLowerCase().includes(batchNeedle)) {
          continue;
        }
        const areaM2 = Number(rem?.area ?? rem?.areaM2 ?? Number(((widthMm * lengthMm) / 1_000_000).toFixed(4)));
        filteredRemnants.push({
          remnantId: String(rem?.id ?? ''),
          materialModel: modelText,
          batchNo: rem?.batchNo ?? null,
          color: rem?.color ?? null,
          widthMm,
          lengthMm,
          areaM2,
          status,
          qualityGrade: rem?.qualityGrade ?? null,
          hasDefect: Boolean(rem?.hasDefect),
          sourceRollId: rem?.sourceRollId ?? null,
          storageLocation: rem?.location ?? rem?.storageLocation ?? null,
          eligibleForPlanning: status === 'AVAILABLE'
        });
      }

      const rollsOut = filteredRolls.slice(0, limit);
      const remnantsBudget = Math.max(0, limit - rollsOut.length);
      const remnantsOut = type === 'REMNANT' ? filteredRemnants.slice(0, limit) : filteredRemnants.slice(0, remnantsBudget || limit);

      return {
        filters: {
          type,
          materialModel: materialModel.trim() || null,
          batchNo: batchNo.trim() || null,
          minWidthMm: Number.isFinite(minWidthMm) ? Number(minWidthMm) : null,
          includePending
        },
        summary: {
          availableRollCount,
          pendingRollCount,
          availableRemnantCount: filteredRemnants.length,
          totalReturned: rollsOut.length + remnantsOut.length
        },
        rolls: rollsOut,
        remnants: remnantsOut
      };
    }
  );

  tool(
    'list_demand_templates',
    '只读查询静态需求模板/纸样配方库（GET /api/v2/demand-templates），支持按维度与关键词筛选，返回精简模板摘要。',
    object(
      {
        dimension: {
          type: 'string',
          enum: ['ALL', 'RECT_2D', 'CONTOUR_2D', 'SLITTING_1D', '2D', '1D'],
          default: 'ALL'
        },
        keyword: { type: 'string', maxLength: 128 },
        limit: { type: 'integer', minimum: 1, maximum: 100, default: 50 }
      },
      []
    ),
    object({
      totalMatched: { type: 'integer' },
      returnedCount: { type: 'integer' },
      items: {
        type: 'array',
        items: object({
          id: { type: 'string' },
          code: { type: 'string' },
          name: { type: 'string' },
          dimension: { type: 'string' },
          materialModel: { type: 'string' },
          defaultWidthMm: { type: 'number' },
          availableSizes: { type: 'array', items: { type: 'string' } },
          pieceCount: { type: 'integer' }
        })
      }
    }),
    async ({ dimension = 'ALL', keyword = '', limit = 50 } = {}) => {
      const raw = await api('/api/v2/demand-templates');
      const list = Array.isArray(raw) ? raw : [];
      const kw = String(keyword || '').trim().toLowerCase();
      const filtered = list.filter((tpl) => {
        const dim = tpl?.dimension || tpl?.mode || 'RECT_2D';
        if (!matchesDimension(dim, dimension)) return false;
        if (kw) {
          const hay = [tpl?.id, tpl?.code, tpl?.name, tpl?.materialModel, tpl?.category, tpl?.description]
            .filter(Boolean)
            .join(' ')
            .toLowerCase();
          if (!hay.includes(kw)) return false;
        }
        return true;
      });
      const items = filtered.slice(0, limit).map((tpl) => ({
        id: String(tpl?.id ?? ''),
        code: String(tpl?.code ?? tpl?.id ?? ''),
        name: String(tpl?.name ?? ''),
        dimension: String(tpl?.dimension ?? tpl?.mode ?? 'RECT_2D'),
        materialModel: String(tpl?.materialModel ?? ''),
        defaultWidthMm: Number(tpl?.defaultWidthMm ?? 0),
        availableSizes: Array.isArray(tpl?.availableSizes) ? tpl.availableSizes.map(String) : [],
        pieceCount: Array.isArray(tpl?.pieces)
          ? tpl.pieces.length
          : Array.isArray(tpl?.items)
          ? tpl.items.length
          : 0
      }));
      return {
        totalMatched: filtered.length,
        returnedCount: items.length,
        items
      };
    }
  );

  tool(
    'generate_cut_plan',
    '服装颜色×尺码多床自动分床与拉布核算纯计算（POST /api/v2/planning/cut-plan），输出床次配比、总用布米数与克重估算，零库存写入。',
    ref('CutPlanRequest'),
    ref('CutPlanResponse'),
    (args) => api('/api/v2/planning/cut-plan', args)
  );

  tool(
    'compare_task_results',
    '针对同一裁剪任务对比两个试排候选结果（GET /api/v2/workbench/tasks/{taskId}/result-comparison），返回逐规格缺件明细、硬约束差异与双齐套物理占长节省结论。',
    object({
      taskId: id,
      leftId: id,
      rightId: id
    }),
    openObject(
      {
        taskId: { type: 'string' },
        left: { type: 'object' },
        right: { type: 'object' },
        sameConstraints: { type: 'boolean' },
        constraintDifferences: { type: 'array', items: { type: 'string' } },
        metricDeltas: { type: 'array', items: { type: 'object' } },
        lengthComparison: { type: 'object' }
      },
      ['taskId', 'left', 'right', 'sameConstraints', 'constraintDifferences', 'metricDeltas', 'lengthComparison']
    ),
    ({ taskId, leftId, rightId }) =>
      api(
        '/api/v2/workbench/tasks/' +
          encodeURIComponent(taskId) +
          '/result-comparison?' +
          new URLSearchParams({ leftId, rightId })
      )
  );
}
