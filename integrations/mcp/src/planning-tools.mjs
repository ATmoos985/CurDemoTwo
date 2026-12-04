import { randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { ToolFailure, withExtraContent } from './api.mjs';
import { renderCuttingPreviewPng } from './preview-png.mjs';
import {
  id,
  object,
  openObject,
  ref,
  TERMINAL_JOB_STATES,
  PREVIEW_SUMMARY_SCHEMA,
  extractResultId,
  buildWorkbenchUrl,
  resolveWorkbenchUrl,
  normalizeDraftMaterialType,
  summarizeResultMetrics
} from './schemas.mjs';

/**
 * 注册任务试排编排、受控需求建单与待审批草案保存工具（严格遵循零扣库存红线）。
 */
export function registerPlanningAndDraftTools({
  tool,
  api,
  config,
  pollIntervalMs,
  maxPollMsOverride,
  loadResultContextWithFallback
}) {
  // ==================== 四、计算 + 业务只读编排工具（1 个） ====================

  if (config.compute && config.businessRead) {
    tool(
      'plan_task_on_material',
      '按任务剩余待排量自动装配 2D/1D 求解请求并在指定母卷、料头或自由画布上执行纯计算试排（POST /api/v2/workbench/tasks/{taskId}/plan-jobs）。默认有界轮询至终态并自动附带 PNG 排料预览图与前端工作台深链 URL；绝不锁库或扣库存。',
      object(
        {
          taskId: id,
          idempotencyKey: { type: 'string', pattern: '^[A-Za-z0-9._:-]{8,128}$' },
          materialType: { type: 'string', enum: ['STOCK_ROLL', 'REMNANT', 'FREE_CANVAS'] },
          materialId: id,
          widthMm: { type: 'number', exclusiveMinimum: 0, maximum: 100000 },
          windowStartMm: { type: 'number', minimum: 0, maximum: 10000000 },
          windowLengthMm: { type: 'number', exclusiveMinimum: 0, maximum: 10000000 },
          processMode: { type: 'string', enum: ['CROSSCUT', 'GUILLOTINE', 'ORTHOGONAL', 'CONTOUR', 'SLITTING_1D'] },
          objective: {
            type: 'string',
            maxLength: 64,
            description: '2D: MAXIMIZE_PIECE_AREA / MINIMIZE_LENGTH / INPUT_ORDER; 1D: FAST / QUALITY'
          },
          allowGapFill: { type: 'boolean' },
          pieceGapMm: { type: 'number', minimum: 0, maximum: 100 },
          trimStartMm: { type: 'number', minimum: 0, maximum: 10000 },
          avoidDefects: { type: 'boolean' },
          timeLimitSeconds: { type: 'integer', minimum: 1, maximum: 60 },
          constraintPackId: {
            type: 'string',
            minLength: 1,
            maxLength: 64,
            description: '可选行业契约包标识（内置或自定义，可通过 list_constraint_packs 查询）'
          },
          constraintPack: ref('ConstraintPack'),
          waitForResult: { type: 'boolean', default: true },
          includePreview: { type: 'boolean', default: true },
          previewWidthPx: { type: 'integer', minimum: 320, maximum: 2000, default: 800 },
          previewHeightPx: { type: 'integer', minimum: 200, maximum: 1600, default: 420 }
        },
        ['taskId', 'materialType']
      ),
      object({
        id: { type: 'string' },
        taskId: { type: 'string' },
        idempotencyKey: { type: 'string' },
        job: openObject({ id: { type: 'string' }, state: { type: 'string' } }, ['id', 'state']),
        source: { anyOf: [{ type: 'object' }, { type: 'null' }] },
        waited: { type: 'boolean' },
        timedOut: { type: 'boolean' },
        inventoryMutated: { type: 'boolean' },
        workbenchUrl: { type: 'string' },
        resultSummary: {
          anyOf: [
            object({
              id: { type: 'string' },
              jobId: { type: 'string' },
              validationStatus: { type: 'string' },
              fulfillmentStatus: { type: 'string' },
              meetsRequirement: { type: 'boolean' },
              terminationReason: { type: 'string' },
              placedCount: { type: 'integer' },
              unplacedCount: { type: 'integer' },
              occupiedLengthMm: { type: 'number' },
              patternCount: { type: 'integer' },
              metrics: { type: 'array', items: { type: 'object' } }
            }),
            { type: 'null' }
          ]
        },
        previewIncluded: { type: 'boolean' },
        preview: {
          anyOf: [
            object({
              mode: { type: 'string' },
              widthPx: { type: 'integer' },
              heightPx: { type: 'integer' },
              byteLength: { type: 'integer' },
              mimeType: { type: 'string', const: 'image/png' },
              summary: PREVIEW_SUMMARY_SCHEMA
            }),
            { type: 'null' }
          ]
        }
      }),
      async ({
        taskId,
        idempotencyKey,
        materialType,
        materialId,
        widthMm,
        windowStartMm,
        windowLengthMm,
        processMode,
        objective,
        allowGapFill,
        pieceGapMm,
        trimStartMm,
        avoidDefects,
        timeLimitSeconds,
        constraintPackId,
        constraintPack,
        waitForResult = true,
        includePreview = true,
        previewWidthPx = 800,
        previewHeightPx = 420
      }) => {
        if ((materialType === 'STOCK_ROLL' || materialType === 'REMNANT') && !materialId) {
          throw new ToolFailure('INVALID_INPUT', `${materialType} 投料模式必须提供 materialId。`);
        }
        if (materialType === 'FREE_CANVAS' && !(Number.isFinite(widthMm) && widthMm > 0)) {
          throw new ToolFailure('INVALID_INPUT', 'FREE_CANVAS 自由画布模式必须提供正数 widthMm。');
        }

        const effectiveKey = idempotencyKey || 'mcp-plan-' + randomUUID();
        const payload = {
          materialType,
          ...(materialId !== undefined ? { materialId } : {}),
          ...(widthMm !== undefined ? { widthMm } : {}),
          ...(windowStartMm !== undefined ? { windowStartMm } : {}),
          ...(windowLengthMm !== undefined ? { windowLengthMm } : {}),
          ...(processMode !== undefined ? { processMode } : {}),
          ...(objective !== undefined ? { objective } : {}),
          ...(allowGapFill !== undefined ? { allowGapFill } : {}),
          ...(pieceGapMm !== undefined ? { pieceGapMm } : {}),
          ...(trimStartMm !== undefined ? { trimStartMm } : {}),
          ...(avoidDefects !== undefined ? { avoidDefects } : {}),
          ...(timeLimitSeconds !== undefined ? { timeLimitSeconds } : {}),
          ...(constraintPackId !== undefined ? { constraintPackId } : {}),
          ...(constraintPack !== undefined ? { constraintPack } : {})
        };

        const submitted = await api(
          '/api/v2/workbench/tasks/' + encodeURIComponent(taskId) + '/plan-jobs',
          payload,
          effectiveKey
        );
        let currentJob = submitted?.job || submitted;
        if (!currentJob || !currentJob.id) {
          throw new ToolFailure('INVALID_RESPONSE', '后端未返回有效的计算作业编号。');
        }
        const jobId = String(currentJob.id);
        let source = submitted?.source ?? null;
        let workbenchUrl = resolveWorkbenchUrl(config.origin, submitted?.workbenchUrl, {
          taskId,
          resultId: jobId
        });

        let timedOut = false;
        if (waitForResult && !TERMINAL_JOB_STATES.has(String(currentJob.state || ''))) {
          const maxWaitMs =
            maxPollMsOverride ?? Math.min(55_000, Math.max(15_000, ((timeLimitSeconds || 10) + 15) * 1000));
          const deadline = Date.now() + maxWaitMs;
          while (!TERMINAL_JOB_STATES.has(String(currentJob.state || ''))) {
            if (Date.now() >= deadline) {
              timedOut = true;
              break;
            }
            if (pollIntervalMs > 0) await delay(pollIntervalMs);
            currentJob = await api('/api/v2/optimization-jobs/' + encodeURIComponent(jobId));
          }
        }

        let resultSummary = null;
        let previewIncluded = false;
        let previewMeta = null;
        const extraContent = [];

        if (waitForResult && currentJob.state === 'SUCCEEDED') {
          const resultId = extractResultId(currentJob, jobId);
          const loaded = await loadResultContextWithFallback(resultId);
          if (loaded.source) source = loaded.source;
          resultSummary = summarizeResultMetrics(loaded.result);
          workbenchUrl = resolveWorkbenchUrl(config.origin, loaded.workbenchUrl || submitted?.workbenchUrl, {
            taskId,
            resultId
          });
          if (includePreview) {
            const rendered = renderCuttingPreviewPng({
              result: loaded.result,
              input: loaded.input,
              source,
              taskSummary: loaded.taskSummary,
              widthPx: previewWidthPx,
              heightPx: previewHeightPx
            });
            previewIncluded = true;
            previewMeta = {
              mode: rendered.mode,
              widthPx: rendered.widthPx,
              heightPx: rendered.heightPx,
              byteLength: rendered.buffer.length,
              mimeType: 'image/png',
              summary: rendered.summary
            };
            extraContent.push({
              type: 'image',
              mimeType: 'image/png',
              data: rendered.buffer.toString('base64')
            });
          }
        }

        const data = {
          id: jobId,
          taskId,
          idempotencyKey: effectiveKey,
          job: currentJob,
          source,
          waited: Boolean(waitForResult),
          timedOut,
          inventoryMutated: false,
          workbenchUrl,
          resultSummary,
          previewIncluded,
          preview: previewMeta
        };
        return extraContent.length > 0 ? withExtraContent(data, extraContent) : data;
      },
      false,
      false,
      true
    );
  }

  // ==================== 五、受控需求写入工具（1 个） ====================

  if (config.allowDemandWrite) {
    const demandLineInputSchema = object(
      {
        id: { type: 'integer', minimum: 1 },
        name: { type: 'string', minLength: 1, maxLength: 160 },
        width: { type: 'number', exclusiveMinimum: 0, maximum: 100000 },
        length: { type: 'number', exclusiveMinimum: 0, maximum: 1000000 },
        quantity: { type: 'integer', minimum: 1, maximum: 100000 },
        allowRotation: { type: 'boolean' },
        allowHalfTurn: { type: 'boolean' },
        sizeLabel: { type: 'string', maxLength: 64 },
        sourceTemplateId: { type: 'string', maxLength: 128 },
        surfaceTreatment: { type: 'string', maxLength: 100 },
        shape: ref('Shape')
      },
      ['quantity']
    );

    tool(
      'create_demand_task',
      '在待排需求池创建或合并 2D 矩形 / 2D 异形多边形（含外轮廓 vertices 与内孔 holes）/ 1D 分条待排需求族（POST /api/v2/demand-pool）。仅写需求池，绝不锁定或扣减任何实物库存；返回任务摘要与工作台深链 URL。',
      object(
        {
          id,
          mergeIntoTaskId: id,
          name: { type: 'string', minLength: 1, maxLength: 160 },
          materialModel: { type: 'string', minLength: 1, maxLength: 128 },
          externalRef: { type: 'string', maxLength: 128 },
          dimension: { type: 'string', enum: ['RECT_2D', 'CONTOUR_2D', 'SLITTING_1D', '2D', '1D'], default: 'RECT_2D' },
          bedLengthMm: { type: 'number', exclusiveMinimum: 0, maximum: 10000000 },
          trimStartMm: { type: 'number', minimum: 0, maximum: 10000 },
          pieceGapMm: { type: 'number', minimum: 0, maximum: 100 },
          leftTrimMm: { type: 'integer', minimum: 0, maximum: 10000 },
          rightTrimMm: { type: 'integer', minimum: 0, maximum: 10000 },
          minWidthMm: { type: 'integer', minimum: 1, maximum: 100000 },
          maxWidthMm: { type: 'integer', minimum: 1, maximum: 100000 },
          widthStepMm: { type: 'integer', minimum: 1, maximum: 10000 },
          totalOverCap: { type: 'integer', minimum: 0, maximum: 10000 },
          dueDate: { type: 'string', maxLength: 64 },
          priority: { type: 'string', enum: ['NORMAL', 'HIGH', 'URGENT'] },
          customerName: { type: 'string', maxLength: 128 },
          kittingGroup: { type: 'string', maxLength: 128 },
          requiredBatchNo: { type: 'string', maxLength: 128 },
          requiredColor: { type: 'string', maxLength: 128 },
          strictBatchMatch: { type: 'boolean' },
          machineId: { type: 'string', maxLength: 64 },
          shiftTeam: { type: 'string', maxLength: 64 },
          demands: {
            type: 'array',
            minItems: 1,
            maxItems: 200,
            items: demandLineInputSchema
          }
        },
        ['demands']
      ),
      object({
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
        lineCount: { type: 'integer' },
        merged: { type: 'boolean' },
        inventoryMutated: { type: 'boolean' },
        workbenchUrl: { type: 'string' }
      }),
      async (args) => {
        const normalizedDemands = args.demands.map((line, index) => {
          const width = Number(line.width ?? line.shape?.width ?? 0);
          const length = Number(line.length ?? line.shape?.height ?? 0);
          if (!(Number.isFinite(width) && width > 0 && Number.isFinite(length) && length > 0)) {
            throw new ToolFailure(
              'INVALID_INPUT',
              `第 ${index + 1} 条需求明细必须提供正数的 width 与 length（或有效 shape.width/height）。`
            );
          }
          return {
            ...line,
            width,
            length
          };
        });

        const payload = { ...args, demands: normalizedDemands };
        const saved = await api('/api/v2/demand-pool', payload);
        const taskId = String(saved?.id ?? '');
        if (!taskId) {
          throw new ToolFailure('INVALID_RESPONSE', '需求池未返回有效的任务编号。');
        }
        return {
          id: taskId,
          name: String(saved?.name ?? ''),
          dimension: String(saved?.dimension ?? args.dimension ?? 'RECT_2D'),
          materialModel: String(saved?.materialModel ?? args.materialModel ?? ''),
          status: String(saved?.status ?? 'OPEN'),
          orderedTotal: Number(saved?.orderedTotal ?? 0),
          plannedTotal: Number(saved?.plannedTotal ?? 0),
          completedTotal: Number(saved?.completedTotal ?? 0),
          openTotal: Number(saved?.openTotal ?? 0),
          dueDate: saved?.dueDate ?? null,
          priority: String(saved?.priority ?? 'NORMAL'),
          lineCount: Array.isArray(saved?.lines) ? saved.lines.length : normalizedDemands.length,
          merged: Boolean(args.mergeIntoTaskId),
          inventoryMutated: false,
          workbenchUrl: buildWorkbenchUrl(config.origin, { taskId })
        };
      },
      false,
      false,
      false
    );
  }

  // ==================== 六、受控持久化待审批草案工具（1 个） ====================

  if (config.allowDraftScheme) {
    tool(
      'save_draft_scheme',
      '调用后端真实持久化草案接口（POST /api/v2/workbench/drafts）创建带 SHA-256 防篡改哈希、有效期、风险预检项与完整工作台深链的待审批草案。严禁直接落库锁料或扣减库存，必须交由授权计划员人工确认。',
      object(
        {
          resultId: id,
          taskId: id,
          materialId: id,
          materialType: { type: 'string', enum: ['STOCK_ROLL', 'REMNANT', 'FREE_CANVAS', 'ROLL', 'VIRTUAL'] },
          note: { type: 'string', maxLength: 300 },
          ttlSeconds: { type: 'integer', minimum: 60, maximum: 3600, default: 900 }
        },
        ['resultId']
      ),
      openObject(
        {
          id: { type: 'string' },
          draftId: { type: 'string' },
          status: { type: 'string', enum: ['PENDING_CONFIRMATION', 'CONFIRMED', 'DISCARDED', 'EXPIRED'] },
          approvalToken: { type: 'string' },
          contentHash: { type: 'string', pattern: '^[a-f0-9]{64}$' },
          issuedAt: { type: 'string' },
          expiresAt: { type: 'string' },
          ttlSeconds: { type: 'integer' },
          requiresHumanConfirmation: { type: 'boolean', const: true },
          inventoryMutated: { type: 'boolean', const: false },
          stale: { type: 'boolean' },
          staleReasons: { type: 'array', items: { type: 'string' } },
          target: openObject(
            {
              resultId: { type: 'string' },
              taskId: { type: ['string', 'null'] },
              materialId: { type: ['string', 'null'] },
              materialType: { type: ['string', 'null'] }
            },
            ['resultId']
          ),
          riskChecks: {
            type: 'array',
            items: object({
              code: { type: 'string' },
              passed: { type: 'boolean' },
              message: { type: 'string' }
            })
          },
          workbenchUrl: { type: 'string' },
          nextStep: { type: 'string' }
        },
        [
          'id',
          'draftId',
          'status',
          'approvalToken',
          'contentHash',
          'issuedAt',
          'expiresAt',
          'ttlSeconds',
          'requiresHumanConfirmation',
          'inventoryMutated',
          'stale',
          'staleReasons',
          'target',
          'riskChecks',
          'workbenchUrl',
          'nextStep'
        ]
      ),
      async ({ resultId, taskId, materialId, materialType, note, ttlSeconds = 900 }) => {
        const normalizedMaterialType = normalizeDraftMaterialType(materialType);
        const body = {
          resultId,
          ...(taskId !== undefined ? { taskId } : {}),
          ...(materialId !== undefined ? { materialId } : {}),
          ...(normalizedMaterialType !== undefined ? { materialType: normalizedMaterialType } : {}),
          ...(note !== undefined ? { note } : {}),
          ttlSeconds
        };
        const draft = await api('/api/v2/workbench/drafts', body);
        if (draft?.inventoryMutated !== false || draft?.requiresHumanConfirmation !== true) {
          throw new ToolFailure('INVALID_RESPONSE', '后端草案响应违反“待人工确认且不写库存”安全契约。');
        }
        const draftId = String(draft.draftId || draft.id || '');
        const resolvedTaskId = draft?.target?.taskId ?? taskId ?? null;
        const resolvedResultId = draft?.target?.resultId ?? resultId;
        const workbenchUrl = resolveWorkbenchUrl(config.origin, draft.workbenchUrl, {
          taskId: resolvedTaskId,
          resultId: resolvedResultId,
          draftId
        });
        return {
          ...draft,
          id: String(draft.id || draftId),
          draftId,
          stale: Boolean(draft.stale),
          staleReasons: Array.isArray(draft.staleReasons) ? draft.staleReasons : [],
          workbenchUrl
        };
      },
      false,
      false,
      false
    );
  }
}
