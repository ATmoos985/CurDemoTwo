import type { AgentScopeCode } from './rbacPermissions';

export type McpClientKind =
  | 'codex'
  | 'claude'
  | 'claude-code'
  | 'workbuddy'
  | 'cursor'
  | 'pi'
  | 'http';

export type McpCloudClientKind = 'codex' | 'claude-code' | 'workbuddy' | 'cursor' | 'claude';

export type McpToolScenario = 'INSIGHT' | 'COMPUTE' | 'ORCHESTRATION' | 'DEMAND_WRITE';

export type McpPresetId =
  | 'safe-read'
  | 'compute-read'
  | 'copilot-recommended'
  | 'full-assistant';

export interface McpHostFlags {
  compute: boolean;
  businessRead: boolean;
  allowDraftScheme: boolean;
  allowDemandWrite: boolean;
}

export interface McpHostPreset {
  id: McpPresetId;
  label: string;
  badge: string;
  description: string;
  flags: McpHostFlags;
}

export interface McpToolItem {
  name: string;
  scenario: McpToolScenario;
  summary: string;
  requiredFlags: Array<keyof McpHostFlags>;
  requiredScopes: AgentScopeCode[];
  safetyTag: string;
}

export interface McpResourceItem {
  uri: string;
  mimeType: string;
  description: string;
}

export interface McpPromptItem {
  name: string;
  title: string;
  requiredArgs: string[];
  description: string;
}

export interface McpQuickPromptCard {
  id: string;
  title: string;
  scenarioTag: string;
  promptText: string;
}

export interface McpClientDefinition {
  id: McpClientKind;
  label: string;
  format: 'TOML' | 'JSON' | 'SHELL';
  configPathHint: string;
  description: string;
}

export interface GenerateMcpConfigInput {
  client: McpClientKind;
  apiUrl: string;
  repoPath: string;
  flags: McpHostFlags;
  authEnabled: boolean;
  agentToken?: string;
  revealToken?: boolean;
  httpHost?: string;
  httpPort?: number;
  mcpApiToken?: string;
}

export interface GeneratedMcpConfigResult {
  client: McpClientKind;
  format: 'TOML' | 'JSON' | 'SHELL';
  configText: string;
  configPathHint: string;
  checkCommands: string[];
  warnings: string[];
  normalizedOrigin: string;
  loopbackValid: boolean;
}

export const MCP_SCENARIO_META: Record<
  McpToolScenario,
  { title: string; subtitle: string; countHint: number }
> = {
  INSIGHT: {
    title: '全景洞察与库存需求只读',
    subtitle: '查询能力探针、待排订单、合格料库（自动剔除待检卷）、台账追溯、分床核算与草案列表',
    countHint: 11
  },
  COMPUTE: {
    title: '纯计算试排与 PNG 蓝图预览',
    subtitle: '几何/工艺校验、纯计算作业提交取消、结果摘要/坐标查询、同口径对比与零依赖 PNG 预览图',
    countHint: 8
  },
  ORCHESTRATION: {
    title: '一键智能排产与多料接力草案',
    subtitle: '单料自动试排、同任务双方案对比、持久化待审批草案与多料接力批量草案（均不扣库存）',
    countHint: 5
  },
  DEMAND_WRITE: {
    title: '需求入池（不扣库存）',
    subtitle: '把客户订单或纸样尺寸换算为毫米后写入或合并至待排需求池',
    countHint: 1
  }
};

export const MCP_HOST_PRESETS: readonly McpHostPreset[] = [
  {
    id: 'safe-read',
    label: '安全只读预设',
    badge: '零写入',
    description: '仅开放全景查询、纯计算结果读取与 PNG 预览，适合首次接入体检与运营复盘',
    flags: { compute: false, businessRead: true, allowDraftScheme: false, allowDemandWrite: false }
  },
  {
    id: 'compute-read',
    label: '试排分析预设',
    badge: '含算力',
    description: '开放业务只读与纯计算试排算力，可对比多卷方案但不向工作台提交草案',
    flags: { compute: true, businessRead: true, allowDraftScheme: false, allowDemandWrite: false }
  },
  {
    id: 'copilot-recommended',
    label: '排产副驾驶推荐',
    badge: '推荐',
    description: '开放全景洞察 + 纯计算试排 + 持久化待审草案（仍禁直接修改需求或扣减库存）',
    flags: { compute: true, businessRead: true, allowDraftScheme: true, allowDemandWrite: false }
  },
  {
    id: 'full-assistant',
    label: '全功能协作模式',
    badge: '含建待排单',
    description: '额外开放 create_demand_task 需求入池能力；实物库存与报工仍受后端 403 硬拦截',
    flags: { compute: true, businessRead: true, allowDraftScheme: true, allowDemandWrite: true }
  }
];

export const MCP_CLIENTS: readonly McpClientDefinition[] = [
  {
    id: 'codex',
    label: 'Codex CLI',
    format: 'TOML',
    configPathHint: '~/.codex/config.toml（Windows：%USERPROFILE%\\.codex\\config.toml）',
    description: 'OpenAI Codex CLI 标准 stdio MCP 配置块'
  },
  {
    id: 'claude',
    label: 'Claude Desktop',
    format: 'JSON',
    configPathHint: '%APPDATA%\\Claude\\claude_desktop_config.json（macOS：~/Library/Application Support/Claude/claude_desktop_config.json）',
    description: 'Claude Desktop 本机 stdio MCP 客户端配置'
  },
  {
    id: 'claude-code',
    label: 'Claude Code',
    format: 'JSON',
    configPathHint: '~/.claude.json（Windows：%USERPROFILE%\\.claude.json）',
    description: 'Claude Code CLI 本机 stdio MCP 配置（type: "stdio"）'
  },
  {
    id: 'workbuddy',
    label: 'WorkBuddy',
    format: 'JSON',
    configPathHint: '~/.workbuddy/mcp.json（Windows：%USERPROFILE%\\.workbuddy\\mcp.json）',
    description: 'WorkBuddy 桌面端本机 stdio MCP 配置（自动启用的 cutting 服务）'
  },
  {
    id: 'cursor',
    label: 'Cursor',
    format: 'JSON',
    configPathHint: '~/.cursor/mcp.json（或 <项目根目录>/.cursor/mcp.json）',
    description: 'Cursor IDE 集成 MCP 工具配置文件'
  },
  {
    id: 'pi',
    label: 'Pi',
    format: 'JSON',
    configPathHint: '~/.pi/agent/mcp.json',
    description: 'Pi Agent CLI stdio MCP 配置'
  },
  {
    id: 'http',
    label: 'Streamable HTTP',
    format: 'SHELL',
    configPathHint: '本机或云端服务器终端启动脚本（默认 POST http://127.0.0.1:3080/mcp）',
    description: '基于 Node 22 原生 HTTP 的受保护 Streamable HTTP 服务端启动命令'
  }
];

/**
 * 25 个 MCP 工具单一事实源（与 `integrations/mcp/src/server.mjs` 和 `draft-tools.mjs` 100% 对齐）。
 */
export const MCP_TOOLS_CATALOG: readonly McpToolItem[] = [
  // A 组：全景洞察与库存需求只读（11 个）
  {
    name: 'get_cutting_capabilities',
    scenario: 'INSIGHT',
    summary: '查询当前引擎可用性、支持的问题维度与单次作业配额上限',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '默认只读'
  },
  {
    name: 'get_cutting_task',
    scenario: 'INSIGHT',
    summary: '只读查询单个裁剪任务详情、未齐套余量与当前净履约进度',
    requiredFlags: ['businessRead'],
    requiredScopes: ['DEMAND_READ'],
    safetyTag: '只读'
  },
  {
    name: 'list_demand_pool',
    scenario: 'INSIGHT',
    summary: '多维过滤查询待排需求池，返回齐套统计与工作台深链 URL',
    requiredFlags: ['businessRead'],
    requiredScopes: ['DEMAND_READ'],
    safetyTag: '只读'
  },
  {
    name: 'list_available_materials',
    scenario: 'INSIGHT',
    summary: '并发读取母卷与可用料头，明确区分 PASSED 可用卷与 PENDING 待检禁领卷',
    requiredFlags: ['businessRead'],
    requiredScopes: ['INVENTORY_READ'],
    safetyTag: '只读'
  },
  {
    name: 'list_demand_templates',
    scenario: 'INSIGHT',
    summary: '按维度或关键词筛选标准纸样模板与配码配方摘要',
    requiredFlags: ['businessRead'],
    requiredScopes: ['DEMAND_READ'],
    safetyTag: '只读'
  },
  {
    name: 'find_material_candidates',
    scenario: 'INSIGHT',
    summary: '只读选料与多料头/多母卷联合排产候选推荐（不占库、不锁卷）',
    requiredFlags: ['businessRead'],
    requiredScopes: ['INVENTORY_READ'],
    safetyTag: '只读推荐'
  },
  {
    name: 'get_material_trace',
    scenario: 'INSIGHT',
    summary: '查询母卷空间图、派生料头谱系与关联账本流水（显式报告 partialErrors）',
    requiredFlags: ['businessRead'],
    requiredScopes: ['INVENTORY_READ'],
    safetyTag: '只读追溯'
  },
  {
    name: 'get_inventory_ledger',
    scenario: 'INSIGHT',
    summary: '分页查询不可变库存流水（1–100 条/页），支持全量聚合枚举',
    requiredFlags: ['businessRead'],
    requiredScopes: ['INVENTORY_READ'],
    safetyTag: '只读流水'
  },
  {
    name: 'analyze_production_insights',
    scenario: 'INSIGHT',
    summary: '工厂运营归因分析（账实对账、废料成本、备料缺口与待排负荷）',
    requiredFlags: ['businessRead'],
    requiredScopes: ['INVENTORY_READ', 'DEMAND_READ'],
    safetyTag: '只读洞察'
  },
  {
    name: 'generate_cut_plan',
    scenario: 'INSIGHT',
    summary: '服装颜色×尺码多床自动分床与拉布核算纯计算（不落库）',
    requiredFlags: ['businessRead'],
    requiredScopes: ['DEMAND_READ'],
    safetyTag: '纯计算'
  },
  {
    name: 'list_draft_schemes',
    scenario: 'INSIGHT',
    summary: '分页倒序查询后端持久化待审批草案（含过期/版本漂移标记与深链）',
    requiredFlags: ['businessRead'],
    requiredScopes: ['DRAFT_WRITE'],
    safetyTag: '只读查询'
  },

  // B 组：纯计算试排与 PNG 蓝图预览（8 个）
  {
    name: 'validate_cutting_problem',
    scenario: 'COMPUTE',
    summary: '执行与标准 REST 同口径的 nesting-v1 / slitting-v1 问题合法性校验',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '纯校验'
  },
  {
    name: 'submit_optimization_job',
    scenario: 'COMPUTE',
    summary: '提交持久化纯计算排料作业（支持 idempotencyKey 防重），绝不触碰库存',
    requiredFlags: ['compute'],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '纯计算'
  },
  {
    name: 'cancel_optimization_job',
    scenario: 'COMPUTE',
    summary: '请求协作取消正在运行的排料计算作业（非生产撤销）',
    requiredFlags: ['compute'],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '计算控制'
  },
  {
    name: 'get_optimization_job',
    scenario: 'COMPUTE',
    summary: '查询纯计算作业真实阶段/状态与 resultRef，不伪造进度百分比',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '默认只读'
  },
  {
    name: 'get_optimization_input',
    scenario: 'COMPUTE',
    summary: '读取纯计算作业的不可变标准化输入快照',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '默认只读'
  },
  {
    name: 'get_optimization_result',
    scenario: 'COMPUTE',
    summary: '读取试排结果（默认 summary 省上下文；detail=full 返回完整坐标）',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '默认只读'
  },
  {
    name: 'compare_cutting_results',
    scenario: 'COMPUTE',
    summary: '服务端确定性比较已存排料结果（硬约束不同时自动抑制误导差值）',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '同口径对比'
  },
  {
    name: 'render_cutting_preview',
    scenario: 'COMPUTE',
    summary: '零依赖生成 2D（含内孔/疵点/料头）或 1D 分切高对比 PNG 排料预览图',
    requiredFlags: [],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '预览渲染'
  },

  // C 组：一键智能排产与多料接力草案（5 个）
  {
    name: 'plan_task_on_material',
    scenario: 'ORCHESTRATION',
    summary: '按任务余量在指定母卷/料头/自由画布上自动装配求解并附带 PNG 预览与深链',
    requiredFlags: ['compute', 'businessRead'],
    requiredScopes: ['DEMAND_READ', 'INVENTORY_READ', 'PLAN_COMPUTE'],
    safetyTag: '预测不锁库'
  },
  {
    name: 'compare_task_results',
    scenario: 'ORCHESTRATION',
    summary: '同任务双方案逐规格缺件、约束差异与双齐套占长节省精确比选',
    requiredFlags: ['businessRead'],
    requiredScopes: ['PLAN_COMPUTE'],
    safetyTag: '只读比选'
  },
  {
    name: 'save_draft_scheme',
    scenario: 'ORCHESTRATION',
    summary: '生成防篡改哈希的持久化待审批草案与工作台深链（待人工核对后确认）',
    requiredFlags: ['allowDraftScheme'],
    requiredScopes: ['DRAFT_WRITE'],
    safetyTag: '仅写草案'
  },
  {
    name: 'discard_draft_scheme',
    scenario: 'ORCHESTRATION',
    summary: '原子作废待确认草案并留存作废原因与审计记录',
    requiredFlags: ['allowDraftScheme'],
    requiredScopes: ['DRAFT_WRITE'],
    safetyTag: '作废草案'
  },
  {
    name: 'plan_multi_material_drafts',
    scenario: 'ORCHESTRATION',
    summary: '多料头接力 + 多母卷连续接力一键归档并生成同 batchGroupId 批量草案组',
    requiredFlags: ['compute', 'businessRead', 'allowDraftScheme'],
    requiredScopes: ['DEMAND_READ', 'INVENTORY_READ', 'PLAN_COMPUTE', 'DRAFT_WRITE'],
    safetyTag: '批量草案不锁库'
  },

  // D 组：需求入池（1 个）
  {
    name: 'create_demand_task',
    scenario: 'DEMAND_WRITE',
    summary: '创建或 mergeIntoTaskId 合并 2D 矩形/异形带孔/1D 分条待排任务（零库存变更）',
    requiredFlags: ['allowDemandWrite'],
    requiredScopes: ['DEMAND_WRITE'],
    safetyTag: '仅写待排池'
  }
];

export const MCP_RESOURCES_CATALOG: readonly McpResourceItem[] = [
  {
    uri: 'cutting://contracts/openapi',
    mimeType: 'application/json',
    description: '仓内 OpenAPI 3.1 权威契约、物理单位定义与全部 REST 接口清单'
  },
  {
    uri: 'cutting://guides/operations',
    mimeType: 'text/markdown',
    description: '工业搭切操作手册：毫米单位、同缸防色差、方向约束（FIXED/ROTATE_90/HALF_180）与禁扣库红线'
  }
];

export const MCP_PROMPTS_CATALOG: readonly McpPromptItem[] = [
  {
    name: 'import-order-to-demand',
    title: '订单导入待排需求池',
    requiredArgs: ['orderText'],
    description: '将客户原始文本清单换算为毫米制规格并调用 create_demand_task 入池'
  },
  {
    name: 'plan-afternoon-schedule',
    title: '班次一键排产与待审交付',
    requiredArgs: [],
    description: '执行「查全景 → 选合格料 → 纯计算试排附 PNG 图 → 保存持久化草案」标准四步工作流'
  },
  {
    name: 'compare-cutting-plans',
    title: '同口径双排料方案对比',
    requiredArgs: ['taskId', 'leftResultId', 'rightResultId'],
    description: '同口径对比同一任务的两个排料结果，输出逐规格缺件与双方 PNG 预览图'
  }
];

export const MCP_QUICK_PROMPT_CARDS: readonly McpQuickPromptCard[] = [
  {
    id: 'afternoon-gap',
    title: '排查下午待排订单与备料缺口',
    scenarioTag: '全景诊断',
    promptText:
      '请先阅读 cutting://guides/operations，然后调用 list_demand_pool（仅看未齐套任务）、list_available_materials（排除待检卷）与 analyze_production_insights，汇总今天下午待排订单、对应合格母卷/可用料头以及需要提前采购补货的缺口品号。'
  },
  {
    id: 'multi-material-relay',
    title: '用合格料头 + 母卷生成多料接力草案并附图',
    scenarioTag: '多料联排',
    promptText:
      '请调用 list_demand_pool 找到待排件数最多的任务，优先匹配同品号、同缸号的 PASSED 母卷与 AVAILABLE 料头，执行 plan_multi_material_drafts 生成优先消化料头的多料接力批量待审批草案，附上 PNG 排料预览图与 workbenchUrl 供我在工作台核对确认。'
  },
  {
    id: 'compare-two-plans',
    title: '对比两套排料方案省料差异',
    scenarioTag: '同口径比选',
    promptText:
      '请对当前待排任务的候选结果调用 compare_task_results，核对硬约束是否一致、是否双双齐套，并分别调用 render_cutting_preview 输出两张排料蓝图对比，明确告知实际占用卷长差值（如约束不同请勿直接比较）。'
  },
  {
    id: 'order-text-to-mm',
    title: '将客户文本清单转为毫米需求单',
    scenarioTag: '快速导单',
    promptText:
      '请按照 import-order-to-demand 规范，先查 list_demand_templates 是否有同类纸样模板，再把下面客户订单中的尺寸全部换算为毫米（mm），核对旋转限制与同缸要求后调用 create_demand_task 写入待排需求池（严禁锁库），最后返回任务号与 workbenchUrl。'
  }
];

export function maskSecretToken(token?: string): string {
  const clean = String(token || '').trim();
  if (!clean) return '<请填入 CUTTING_AGENT_TOKEN>';
  if (clean.length <= 10) return '••••••••••';
  return `${clean.slice(0, 6)}••••••••${clean.slice(-4)}`;
}

/**
 * 严格对齐 `integrations/mcp/src/api.mjs:35-48` 的字面量回环地址校验。
 */
export function validateLoopbackOrigin(rawUrl: string): {
  valid: boolean;
  origin: string;
  warning?: string;
} {
  const input = String(rawUrl || '').trim() || 'http://127.0.0.1:8080';
  try {
    const parsed = new URL(input);
    const isHttp = parsed.protocol === 'http:' || parsed.protocol === 'https:';
    const isLoopbackHost = parsed.hostname === '127.0.0.1' || parsed.hostname === '[::1]';
    const hasExtraParts =
      Boolean(parsed.username) ||
      Boolean(parsed.password) ||
      Boolean(parsed.search) ||
      Boolean(parsed.hash) ||
      parsed.pathname !== '/';

    if (!isHttp || !isLoopbackHost || hasExtraParts) {
      return {
        valid: false,
        origin: parsed.origin,
        warning:
          'MCP 适配器（api.mjs）严格校验字面量回环地址，仅允许 http(s)://127.0.0.1[:port] 或 http(s)://[::1][:port]（禁止域名、localhost、路径或凭据）'
      };
    }
    return { valid: true, origin: parsed.origin };
  } catch {
    return {
      valid: false,
      origin: 'http://127.0.0.1:8080',
      warning: '服务地址格式无效，请输入如 http://127.0.0.1:8080 的合法 URL'
    };
  }
}

export function normalizeRepoEntryPath(repoPath: string): string {
  const clean = String(repoPath || '').trim().replace(/\\/g, '/').replace(/\/+$/, '');
  const base = clean || 'F:/Github/CurDemoTwo';
  return `${base}/integrations/mcp/src/index.mjs`;
}

export function isToolEnabledByFlags(tool: McpToolItem, flags: McpHostFlags): boolean {
  return tool.requiredFlags.every((flag) => Boolean(flags[flag]));
}

export function generateMcpClientConfig(input: GenerateMcpConfigInput): GeneratedMcpConfigResult {
  const clientDef = MCP_CLIENTS.find((c) => c.id === input.client) || MCP_CLIENTS[0];
  const loopback = validateLoopbackOrigin(input.apiUrl);
  const warnings: string[] = [];
  if (!loopback.valid && loopback.warning) {
    warnings.push(loopback.warning);
  }

  const trimmedToken = String(input.agentToken || '').trim();
  if (input.authEnabled && !trimmedToken) {
    warnings.push(
      '当前后端已开启企业认证（cutdemo.auth.enabled=true），请先签发或粘贴 CUTTING_AGENT_TOKEN，否则 MCP 工具调用将返回 401'
    );
  }

  const displayedAgentToken = trimmedToken
    ? input.revealToken !== false
      ? trimmedToken
      : maskSecretToken(trimmedToken)
    : '';

  const entryScript = normalizeRepoEntryPath(input.repoPath);
  const envMap: Record<string, string> = {
    CUTTING_API_URL: loopback.origin,
    CUTTING_MCP_COMPUTE: String(Boolean(input.flags.compute)),
    CUTTING_MCP_BUSINESS_READ: String(Boolean(input.flags.businessRead)),
    CUTTING_MCP_ALLOW_DRAFT_SCHEME: String(Boolean(input.flags.allowDraftScheme)),
    CUTTING_MCP_ALLOW_DEMAND_WRITE: String(Boolean(input.flags.allowDemandWrite))
  };
  if (displayedAgentToken || input.authEnabled) {
    envMap.CUTTING_AGENT_TOKEN = displayedAgentToken || '<请粘贴个人或管理员签发的 CUTTING_AGENT_TOKEN>';
  }

  let configText = '';
  if (input.client === 'codex') {
    const lines = [
      '[mcp_servers.cutting]',
      'command = "node"',
      `args = [${JSON.stringify(entryScript)}]`,
      '',
      '[mcp_servers.cutting.env]'
    ];
    for (const [k, v] of Object.entries(envMap)) {
      lines.push(`${k} = ${JSON.stringify(v)}`);
    }
    configText = lines.join('\n');
  } else if (input.client === 'http') {
    const httpHost = (input.httpHost || '127.0.0.1').trim() || '127.0.0.1';
    const httpPort = Number.isFinite(input.httpPort) ? Math.trunc(Number(input.httpPort)) : 3080;
    const rawMcpToken = String(input.mcpApiToken || '').trim() || 'cutplan-mcp-secret-token-change-me';
    const shownMcpToken =
      input.revealToken !== false ? rawMcpToken : maskSecretToken(rawMcpToken);
    const shellLines = [
      'MCP_TRANSPORT=http \\',
      `MCP_HTTP_HOST=${httpHost} \\`,
      `MCP_HTTP_PORT=${httpPort} \\`,
      `MCP_API_TOKEN=${JSON.stringify(shownMcpToken)} \\`
    ];
    for (const [k, v] of Object.entries(envMap)) {
      shellLines.push(`${k}=${JSON.stringify(v)} \\`);
    }
    shellLines.push('MCP_AUDIT_LOG_PATH=./logs/mcp-audit.jsonl \\');
    shellLines.push(`node ${JSON.stringify(entryScript)}`);
    shellLines.push('');
    shellLines.push(
      `# 远程客户端请求 http://${httpHost}:${httpPort}/mcp 时，需附带请求头：Authorization: Bearer <MCP_API_TOKEN> 与 X-Cutting-Agent-Token: <CUTTING_AGENT_TOKEN>`
    );
    configText = shellLines.join('\n');
  } else {
    let serverEntry: Record<string, unknown>;
    if (input.client === 'pi') {
      serverEntry = {
        transport: 'stdio',
        command: 'node',
        args: [entryScript],
        env: envMap
      };
    } else if (input.client === 'workbuddy') {
      serverEntry = {
        type: 'stdio',
        command: 'node',
        args: [entryScript],
        env: envMap,
        disabled: false
      };
    } else if (input.client === 'claude-code') {
      serverEntry = {
        type: 'stdio',
        command: 'node',
        args: [entryScript],
        env: envMap
      };
    } else {
      serverEntry = {
        command: 'node',
        args: [entryScript],
        env: envMap
      };
    }
    configText = JSON.stringify(
      {
        mcpServers: {
          cutting: serverEntry
        }
      },
      null,
      2
    );
  }

  const authCurlHeader = displayedAgentToken
    ? `-H "Authorization: Bearer ${displayedAgentToken}" `
    : '';
  const checkCommands = [
    'npm test --prefix integrations/mcp',
    `curl -s ${authCurlHeader}${loopback.origin}/api/v2/capabilities`
  ];

  return {
    client: input.client,
    format: clientDef.format,
    configText,
    configPathHint: clientDef.configPathHint,
    checkCommands,
    warnings,
    normalizedOrigin: loopback.origin,
    loopbackValid: loopback.valid
  };
}

export interface GenerateCloudMcpConfigInput {
  client: McpCloudClientKind;
  endpointUrl: string;
  mcpApiToken: string;
  agentToken?: string;
  revealToken?: boolean;
}

export interface GeneratedCloudMcpConfigResult {
  client: McpCloudClientKind;
  format: 'TOML' | 'JSON';
  configText: string;
  endpointUrl: string;
  warnings: string[];
}

export function generateCloudMcpClientConfig(
  input: GenerateCloudMcpConfigInput
): GeneratedCloudMcpConfigResult {
  const rawUrl = String(input.endpointUrl || '').trim() || 'https://cutplan.example.com/mcp';
  const warnings: string[] = [];
  let normalizedUrl = rawUrl;
  try {
    const parsed = new URL(rawUrl);
    normalizedUrl = parsed.toString().replace(/\/+$/, '');
    if (parsed.protocol !== 'https:') {
      warnings.push('云端生产部署建议通过 HTTPS 反向代理（Caddy/Nginx）对外暴露 /mcp 端点');
    }
  } catch {
    warnings.push('云端 MCP 地址格式无效，请输入完整 URL，例如 https://cutplan.example.com/mcp');
  }

  const rawMcpToken = String(input.mcpApiToken || '').trim();
  if (rawMcpToken.length < 16) {
    warnings.push('MCP_API_TOKEN 长度须至少 16 位字符，否则 Streamable HTTP 服务将拒绝启动');
  }
  const shownMcpToken = rawMcpToken
    ? input.revealToken !== false
      ? rawMcpToken
      : maskSecretToken(rawMcpToken)
    : '<至少16位 MCP_API_TOKEN>';

  const rawAgentToken = String(input.agentToken || '').trim();
  const shownAgentToken = rawAgentToken
    ? input.revealToken !== false
      ? rawAgentToken
      : maskSecretToken(rawAgentToken)
    : '';

  const headers: Record<string, string> = {
    Authorization: `Bearer ${shownMcpToken}`
  };
  if (shownAgentToken) {
    headers['X-Cutting-Agent-Token'] = shownAgentToken;
  }

  if (input.client === 'codex') {
    const lines = [
      '[mcp_servers.cutting]',
      `url = ${JSON.stringify(normalizedUrl)}`,
      '',
      '[mcp_servers.cutting.http_headers]'
    ];
    for (const [k, v] of Object.entries(headers)) {
      lines.push(`${k} = ${JSON.stringify(v)}`);
    }
    return {
      client: input.client,
      format: 'TOML',
      configText: lines.join('\n'),
      endpointUrl: normalizedUrl,
      warnings
    };
  }

  if (input.client === 'claude') {
    const remoteArgs = [
      '-y',
      'mcp-remote',
      normalizedUrl,
      '--header',
      `Authorization: Bearer ${shownMcpToken}`
    ];
    if (shownAgentToken) {
      remoteArgs.push('--header', `X-Cutting-Agent-Token: ${shownAgentToken}`);
    }
    return {
      client: input.client,
      format: 'JSON',
      configText: JSON.stringify(
        {
          mcpServers: {
            cutting: {
              command: 'npx',
              args: remoteArgs
            }
          }
        },
        null,
        2
      ),
      endpointUrl: normalizedUrl,
      warnings
    };
  }

  const entry: Record<string, unknown> = {
    type: input.client === 'workbuddy' || input.client === 'claude-code' ? 'http' : undefined,
    url: normalizedUrl,
    headers
  };
  if (entry.type === undefined) {
    delete entry.type;
  }
  if (input.client === 'workbuddy') {
    entry.disabled = false;
  }

  return {
    client: input.client,
    format: 'JSON',
    configText: JSON.stringify(
      {
        mcpServers: {
          cutting: entry
        }
      },
      null,
      2
    ),
    endpointUrl: normalizedUrl,
    warnings
  };
}
