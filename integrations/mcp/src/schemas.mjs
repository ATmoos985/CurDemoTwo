import { fromJsonSchema } from '@modelcontextprotocol/server';
import { readFileSync } from 'node:fs';
import { ToolFailure } from './api.mjs';

// 唯一权威契约来源：与仓内 OpenAPI 保持严格一致
export const openapi = JSON.parse(
  readFileSync(new URL('../../../src/main/resources/static/api-v2/openapi.json', import.meta.url), 'utf8')
);

export function resolve(schema) {
  if (Array.isArray(schema)) return schema.map(resolve);
  if (schema && typeof schema === 'object') {
    if (schema.$ref) return resolve(openapi.components.schemas[schema.$ref.split('/').at(-1)]);
    return Object.fromEntries(Object.entries(schema).map(([key, value]) => [key, resolve(value)]));
  }
  return schema;
}

export const object = (properties = {}, required = Object.keys(properties)) => ({
  type: 'object',
  additionalProperties: false,
  properties,
  required
});

export const openObject = (properties = {}, required = []) => ({
  type: 'object',
  additionalProperties: true,
  properties,
  required
});

export const id = { type: 'string', minLength: 1, maxLength: 128, pattern: '^[A-Za-z0-9_-]+$' };
export const ref = (name) => resolve(openapi.components.schemas[name]);
export const envelope = (data) => fromJsonSchema(object({ data }));

export const LEDGER_AGGREGATE_TYPES = [
  'ROLL',
  'REMNANT',
  'DEMAND',
  'REPORT',
  'CHECKPOINT',
  'TRANSFER',
  'COUNT',
  'QUALITY_RELEASE',
  'RECEIPT_IN',
  'MATERIAL_ISSUE',
  'ROLL_SCRAP'
];

export const TERMINAL_JOB_STATES = new Set(['SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED']);

export const PARTIAL_ERROR_SCHEMA = object({
  source: { type: 'string' },
  code: { type: 'string' },
  message: { type: 'string' }
});

export const PREVIEW_SUMMARY_SCHEMA = object({
  materialWidthMm: { type: 'number' },
  materialLengthMm: { type: 'number' },
  occupiedLengthMm: { type: 'number' },
  placementCount: { type: 'integer' },
  leftoverCount: { type: 'integer' },
  defectCount: { type: 'integer' },
  patternCount: { type: 'integer' },
  utilizationPct: { type: ['number', 'null'] }
});

export const PREVIEW_DIMENSION_PROPS = {
  previewWidthPx: { type: 'integer', minimum: 320, maximum: 2000, default: 800 },
  previewHeightPx: { type: 'integer', minimum: 200, maximum: 1600, default: 420 }
};

export const CONSTRAINT_PACK_PROPS = () => ({
  constraintPackId: {
    type: 'string',
    minLength: 1,
    maxLength: 64,
    description: '可选行业契约包标识（内置或自定义，可通过 list_constraint_packs 查询）'
  },
  constraintPack: ref('ConstraintPack')
});

export const OPERATIONS_GUIDE_MARKDOWN = `# 搭切排产 MCP 现场操作手册（v2 · 25 工具）

## 1. 单位与坐标系铁律
- 全链路长度/门幅/刀缝/间距单位严格为 **毫米（mm）**，面积为 **mm² / m²**，绝不混用厘米、米或英寸。
- 二维排料坐标系为 \`source-local-top-left\`（左上角原点，X 沿门幅方向，Y 沿卷长推进方向）；结果中的裁片轮廓已完成旋转变换，不得二次旋转。

## 2. 同缸号防色差与质检隔离红线
- 同一裁剪订单若要求防色差，必须核对任务上的 \`requiredBatchNo\`（缸号）、\`requiredColor\`（色号）与 \`strictBatchMatch\`，禁止混用不同染缸母卷。
- 选料时先看 \`inspectionStatus\`：仅 \`PASSED\`（验布合格）且余长 > 0 的母卷与 \`status=AVAILABLE\` 的料头允许试排；\`PENDING\`（待检禁领卷）与 \`QUARANTINED\`（隔离料头）严禁领用或试排。

## 3. 方向与纹路约束（排料旋转规则）
- **FIXED（严禁旋转 / 顺毛倒顺严控）**：\`allowRotation=false\` 且 \`allowHalfTurn=false\`。
- **ROTATE_90（允许 90° 四向旋转 / 无方向面料）**：\`allowRotation=true\`（仅矩形直刀/通刀有效）。
- **HALF_180（异形允许 0°/180° 对倒排版）**：\`allowRotation=false\` 且 \`allowHalfTurn=true\`（仅 \`CONTOUR_2D\` 异形裁片有效）。

## 4. 安全边界：严禁直接扣减实物库存
- MCP 适配器只负责**只读全景洞察、待排需求建单、纯计算试排、同口径双方案比较、PNG 蓝图预览与持久化待审批草案**。
- 所有计算结果均为**预测值（Forecast）**而非实绩过账，绝不锁定或扣减任何实物母卷/料头库存。
- 最终排产落库必须附带完整的 **工作台深链 URL（workbenchUrl）** 与预览图，交由授权计划员在前端工作台核对画布后人工点击「选定此方案」完成正式锁库与下发。

## 5. 标准四步作业工作流
1. **查全景**：调用 \`list_demand_pool\`、\`list_available_materials\`、\`analyze_production_insights\` 摸清未齐套任务、合格母卷/料头与备料缺口。
2. **建需求（可选，需宿主开启 \`CUTTING_MCP_ALLOW_DEMAND_WRITE=true\`）**：需要导入外部订单时，先按 \`list_demand_templates\` 参考标准规格或将客户单换算为毫米后调用 \`create_demand_task\` 入池（支持 \`mergeIntoTaskId\` 合并）。
3. **试排与同口径比选**：对目标任务与合格材料调用 \`plan_task_on_material\` 执行纯计算试排并自动附带 PNG 排料图；有多卷/多策略候选时调用 \`compare_task_results\` 对比逐规格缺件明细与双齐套占长节省（不同硬约束或非双齐套时严禁捏造节省值）。
4. **交付人工拍板**：调用 \`save_draft_scheme\` 或 \`plan_multi_material_drafts\`（多料头+多母卷连续接力批量草案，需 \`CUTTING_MCP_ALLOW_DRAFT_SCHEME=true\`）生成后端持久化待审批草案与防篡改哈希，连同 \`render_cutting_preview\` 排料预览图和完整 \`workbenchUrl\` 交付给计划员审核确认（可通过 \`list_draft_schemes\` 查询或 \`discard_draft_scheme\` 作废关闭建议）。
`;

export function toPartialError(source, error) {
  if (error instanceof ToolFailure) {
    return { source, code: error.code, message: error.message };
  }
  return {
    source,
    code: 'UPSTREAM_ERROR',
    message: error?.message ? String(error.message).slice(0, 300) : '数据源查询失败'
  };
}

export function isNotFoundError(error) {
  return (
    error instanceof ToolFailure &&
    (error.status === 404 || error.code === 'NOT_FOUND' || error.code === 'HTTP_404')
  );
}

export function extractResultId(job, fallbackId) {
  const rawRef = typeof job?.resultRef === 'string' ? job.resultRef.trim() : '';
  if (!rawRef) return String(fallbackId);
  const seg = rawRef.includes('/') ? rawRef.split('/').filter(Boolean).at(-1) : rawRef;
  return seg || String(fallbackId);
}

export function buildWorkbenchUrl(origin, { taskId, resultId, draftId } = {}) {
  const params = new URLSearchParams();
  if (taskId) params.set('taskId', String(taskId));
  if (resultId) params.set('resultId', String(resultId));
  if (draftId) params.set('draftId', String(draftId));
  const query = params.toString();
  return `${origin}/app/#/workbench${query ? '?' + query : ''}`;
}

export function resolveWorkbenchUrl(origin, rawUrl, fallbackParams = {}) {
  if (typeof rawUrl === 'string' && rawUrl.trim()) {
    const trimmed = rawUrl.trim();
    if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) return trimmed;
    if (trimmed.startsWith('/')) return `${origin}${trimmed}`;
    return `${origin}/${trimmed}`;
  }
  return buildWorkbenchUrl(origin, fallbackParams);
}

export function matchesDimension(actual, filter) {
  if (!filter || filter === 'ALL') return true;
  const normActual = String(actual || '').trim().toUpperCase();
  const normFilter = String(filter).trim().toUpperCase();
  if (normActual === normFilter) return true;
  if (normFilter === '2D') return normActual === 'RECT_2D' || normActual === 'CONTOUR_2D' || normActual === '2D';
  if (normFilter === '1D') return normActual === 'SLITTING_1D' || normActual === '1D';
  return false;
}

export function normalizeDraftMaterialType(materialType) {
  if (!materialType) return undefined;
  const upper = String(materialType).trim().toUpperCase();
  if (upper === 'ROLL') return 'STOCK_ROLL';
  if (upper === 'VIRTUAL') return 'FREE_CANVAS';
  return upper;
}

export function summarizeRemnantForTrace(remnant) {
  return {
    id: String(remnant?.id ?? ''),
    widthMm: Number(remnant?.width ?? remnant?.widthMm ?? 0),
    lengthMm: Number(remnant?.length ?? remnant?.lengthMm ?? 0),
    areaM2: Number(remnant?.area ?? remnant?.areaM2 ?? 0),
    status: String(remnant?.status ?? 'UNKNOWN'),
    qualityGrade: remnant?.qualityGrade ?? null,
    storageLocation: remnant?.storageLocation ?? remnant?.location ?? null,
    sourceRollId: remnant?.sourceRollId ? String(remnant.sourceRollId) : null
  };
}

export function summarizeResultMetrics(result) {
  if (!result || typeof result !== 'object') return null;
  const layout = result.layout || null;
  const slitting = result.slitting || null;
  const fulfillment2d = Array.isArray(layout?.fulfillment) ? layout.fulfillment : [];
  const fulfillment1d = Array.isArray(slitting?.fulfillment) ? slitting.fulfillment : [];
  const placedCount = layout
    ? Array.isArray(layout.placements)
      ? layout.placements.length
      : fulfillment2d.reduce((s, f) => s + Number(f.placed ?? 0), 0)
    : fulfillment1d.reduce((s, f) => s + Number(f.produced ?? 0), 0);
  const unplacedCount = layout
    ? fulfillment2d.reduce((s, f) => s + Number(f.unplaced ?? 0), 0)
    : fulfillment1d.reduce((s, f) => s + Number(f.missing ?? 0), 0);
  const occupiedLengthMm = layout
    ? Number(
        layout.metrics?.suggestedFeedLengthMm ??
          (Array.isArray(layout.placements)
            ? layout.placements.reduce((m, p) => Math.max(m, Number(p.y ?? 0) + Number(p.shape?.height ?? 0)), 0)
            : 0)
      )
    : 0;
  return {
    id: String(result.id ?? ''),
    jobId: String(result.jobId ?? result.id ?? ''),
    validationStatus: String(result.validationStatus ?? 'UNKNOWN'),
    fulfillmentStatus: String(result.fulfillmentStatus ?? 'UNKNOWN'),
    meetsRequirement: Boolean(result.meetsRequirement),
    terminationReason: String(result.terminationReason ?? 'UNKNOWN'),
    placedCount,
    unplacedCount,
    occupiedLengthMm: Math.round(occupiedLengthMm * 10) / 10,
    patternCount: Array.isArray(slitting?.patterns) ? slitting.patterns.length : 0,
    metrics: Array.isArray(result.metrics) ? result.metrics : []
  };
}

export function buildProductionInsights({ reconciliation, costSummary, procurement, demandPool, demandPoolError = null }) {
  const insights = [];
  const reconStatus = reconciliation?.status || 'UNKNOWN';
  const reconIssues = Array.isArray(reconciliation?.issues) ? reconciliation.issues : [];

  if (reconStatus === 'MISMATCH' || reconIssues.length > 0) {
    insights.push({
      category: 'RECONCILIATION',
      severity: 'HIGH',
      fact: `库存对账状态为 ${reconStatus}，检测到 ${reconIssues.length} 项流水/面积差异。`,
      cause: '报工回执、复检重分类或历史期初台账存在未平衡记录。',
      recommendation: '优先在「复检补排与对账」核查异常流水编号，未查明前禁止忽略差异强行关账。'
    });
  } else {
    insights.push({
      category: 'RECONCILIATION',
      severity: 'INFO',
      fact: `当前库存账实状态为 ${reconStatus}，无对账差异项。`,
      cause: '已过账流水与聚合余额一致。',
      recommendation: '保持现有按单复检与幂等过账流程即可。'
    });
  }

  const totals = costSummary?.summary || {};
  const totalMaterialCost = Number(totals.totalMaterialCost || 0);
  const wasteCost = Number(totals.wasteCost || 0);
  const wastePct = totalMaterialCost > 0 ? Number(((wasteCost / totalMaterialCost) * 100).toFixed(2)) : 0;
  if (Number(totals.totalReports || 0) > 0 && wastePct >= 15) {
    insights.push({
      category: 'COST',
      severity: 'WARN',
      fact: `累计 ${totals.totalReports} 笔有效报工的废料损失达 ${wasteCost.toFixed(2)} ${costSummary?.currency || 'CNY'}（占原料投入 ${wastePct}%）。`,
      cause: '可能存在单门幅排料空隙过大、尾料未回收或裁后复检判废偏高。',
      recommendation: '优先启用多料头接力联合排产与多门幅比选，并复核高废料任务的工艺余量设置。'
    });
  }

  const shortageModels = Number(procurement?.shortageModels || 0);
  const procurementItems = Array.isArray(procurement?.items) ? procurement.items : [];
  const topShortages = procurementItems
    .filter((item) => Number(item?.shortageAreaM2 || 0) > 0)
    .sort((a, b) => Number(b.shortageAreaM2 || 0) - Number(a.shortageAreaM2 || 0))
    .slice(0, 5);
  if (shortageModels > 0 || topShortages.length > 0) {
    const names = topShortages.map((x) => `${x.materialModel}(缺 ${Number(x.shortageAreaM2).toFixed(2)}m²)`).join('、');
    insights.push({
      category: 'PROCUREMENT',
      severity: 'HIGH',
      fact: `共 ${shortageModels || topShortages.length} 个品号存在备料缺口：${names}。`,
      cause: '在库可用母卷与可复用料头净面积低于待排需求加安全缓冲面积。',
      recommendation: '结合建议采购门幅与卷数提前下达采购单，并核对同缸号色差要求。'
    });
  }

  if (demandPoolError) {
    insights.push({
      category: 'DATA_QUALITY',
      severity: 'WARN',
      fact: `待排需求池接口请求失败（${demandPoolError.code}），未能读取当前开放需求统计。`,
      cause: demandPoolError.message,
      recommendation: '请排查后端 /api/v2/demand-pool 可用性或重试，切勿误判为当前无待排任务。'
    });
    return {
      pendingDemandSummary: {
        dataAvailable: false,
        totalTasks: 0,
        pendingTaskCount: 0,
        totalOpenPieces: 0
      },
      insights
    };
  }

  const list = Array.isArray(demandPool) ? demandPool : [];
  const pendingTasks = list.filter((t) => Number(t?.openTotal ?? t?.remainingPieces ?? 0) > 0);
  const totalOpenPieces = pendingTasks.reduce(
    (sum, t) => sum + Number(t?.openTotal ?? t?.remainingPieces ?? 0),
    0
  );
  if (pendingTasks.length > 0) {
    insights.push({
      category: 'DEMAND',
      severity: pendingTasks.length >= 10 ? 'WARN' : 'INFO',
      fact: `需求池当前有 ${pendingTasks.length} 个未齐套任务，待排总件数 ${totalOpenPieces} 件。`,
      cause: '存在尚未下达或复检退回补排的开放需求行。',
      recommendation: '优先将同型号、同缸号的待排任务合批进入联合排产以压缩换料与尾料损耗。'
    });
  }

  return {
    pendingDemandSummary: {
      dataAvailable: true,
      totalTasks: list.length,
      pendingTaskCount: pendingTasks.length,
      totalOpenPieces
    },
    insights
  };
}
