import type { AuthSession } from './authClient';
import { roleDisplayName } from './authClient';

export type CapabilityDomain =
  | 'READ_ONLY'
  | 'PLAN_WRITE'
  | 'EXECUTION_WRITE'
  | 'QUALITY_WRITE'
  | 'WAREHOUSE_WRITE'
  | 'ADMIN_SECURITY';

export type UserRoleCode = 'ADMIN' | 'PLANNER' | 'OPERATOR' | 'INSPECTOR' | 'WAREHOUSE' | 'DEMO';

export type AgentScopeCode =
  | 'DEMAND_READ'
  | 'DEMAND_WRITE'
  | 'INVENTORY_READ'
  | 'PLAN_COMPUTE'
  | 'DRAFT_WRITE';

export interface CapabilityDefinition {
  domain: CapabilityDomain;
  label: string;
  summary: string;
  endpointsHint: string;
  allowedRoles: readonly UserRoleCode[];
}

export interface CapabilityGuardResult {
  allowed: boolean;
  domain: CapabilityDomain;
  reason: string;
  requiredRoles: readonly UserRoleCode[];
  requiredRoleLabels: string[];
}

export interface RoleMatrixRow {
  domain: CapabilityDomain;
  label: string;
  summary: string;
  allowedRoles: readonly UserRoleCode[];
}

export const ALL_USER_ROLES: readonly UserRoleCode[] = [
  'ADMIN',
  'PLANNER',
  'OPERATOR',
  'INSPECTOR',
  'WAREHOUSE',
  'DEMO'
];

export const ROLE_RESPONSIBILITIES: Readonly<Record<UserRoleCode, string>> = {
  ADMIN: '系统全局管理：业务全写操作、操作员账号、AI Agent 凭据与全站操作审计',
  PLANNER: '排产核心岗位：新建/编辑需求、纸样模板、工作台试排确认落库、方案冲销与工单开工',
  OPERATOR: '现场裁床岗位：执行单开工、车间裁切报工与完工反馈',
  INSPECTOR: '质量管控岗位：验布打标、来料放行/拒收、成品复检判废与瑕疵批量导入',
  WAREHOUSE: '仓储物流岗位：采购入库、领退料、移库、盘点、卷料/料头批量导入与报废核销',
  DEMO: '现场演示岗位：精简展示模式，仅呈现 CutPlan 品牌宣传页与示例沙盒真机试算'
};

/**
 * 单一事实源：严格对齐后端 `AuthSecurityFilter.java:246-320` 鉴权规则。
 */
export const CAPABILITY_DEFINITIONS: readonly CapabilityDefinition[] = [
  {
    domain: 'READ_ONLY',
    label: '全站只读浏览与导出',
    summary: '查看需求池、排料工作台、方案工单、库存台账、质检报告与批量导出 ZIP',
    endpointsHint: 'GET/HEAD /api/v2/*、POST /api/v2/exports/batch-zip',
    allowedRoles: ['ADMIN', 'PLANNER', 'OPERATOR', 'INSPECTOR', 'WAREHOUSE', 'DEMO']
  },
  {
    domain: 'PLAN_WRITE',
    label: '需求排产与方案落库',
    summary: '新建/编辑待排订单、维护纸样模板、工作台确认方案落库、作废草案与报工冲销',
    endpointsHint: '/api/v2/demand-pool、/demand-templates、/workbench、/schemes/*、/reverse',
    allowedRoles: ['ADMIN', 'PLANNER']
  },
  {
    domain: 'EXECUTION_WRITE',
    label: '裁床开工与完工报工',
    summary: '执行单开工、车间报工确认、方案完工提交与 MES 派工执行反馈',
    endpointsHint: '/api/v2/execution-orders、/cutting/report-confirm、/mes/schemes/*/dispatch',
    allowedRoles: ['ADMIN', 'PLANNER', 'OPERATOR']
  },
  {
    domain: 'QUALITY_WRITE',
    label: '质检验布与复检处置',
    summary: '来料验布打标、放行/拒收、疵点作废、批量导入瑕疵与成品复检判废/撤销',
    endpointsHint: '/api/v2/quality/*、/inspection/*、/inventory/import/defects、/quality-dispositions',
    allowedRoles: ['ADMIN', 'INSPECTOR']
  },
  {
    domain: 'WAREHOUSE_WRITE',
    label: '仓储出入库与卷料核销',
    summary: '采购入库单、领退料单、移库单、盘点单、卷料/料头批量导入及报废登记',
    endpointsHint: '/api/v2/inventory-receipts、/material-issues、/inventory-transfers、/inventory-counts、/scrap',
    allowedRoles: ['ADMIN', 'WAREHOUSE']
  },
  {
    domain: 'ADMIN_SECURITY',
    label: '系统用户·Agent·审计',
    summary: '维护操作员账号、重置口令、管理全站 Agent 凭证与查阅全站操作审计流水',
    endpointsHint: '/api/v2/users/**、/api/v2/agents/**、/api/v2/audit-logs/**、/actuator/**',
    allowedRoles: ['ADMIN']
  }
];

const CAPABILITY_MAP: ReadonlyMap<CapabilityDomain, CapabilityDefinition> = new Map(
  CAPABILITY_DEFINITIONS.map((item) => [item.domain, item])
);

export function normalizeUserRole(role?: string | null): UserRoleCode | null {
  const upper = String(role || '').trim().toUpperCase();
  if (ALL_USER_ROLES.includes(upper as UserRoleCode)) {
    return upper as UserRoleCode;
  }
  return null;
}

export function isAgentSession(auth?: AuthSession | null): boolean {
  return String(auth?.actorType || 'USER').trim().toUpperCase() === 'AGENT';
}

export function isLocalSandboxSession(auth?: AuthSession | null): boolean {
  return !auth || !auth.enabled;
}

export function isDemoShowcaseSession(auth?: AuthSession | null): boolean {
  if (!auth || isAgentSession(auth) || auth.superAdmin) {
    return false;
  }
  if (auth.isGuest) {
    return true;
  }
  if (!auth.enabled || !auth.authenticated) {
    return false;
  }
  const role = normalizeUserRole(auth.role);
  if (role !== 'DEMO') {
    return false;
  }
  const roles = Array.isArray(auth.roles) ? auth.roles.map(normalizeUserRole).filter(Boolean) : [];
  if (roles.some((r) => r && r !== 'DEMO')) {
    return false;
  }
  if (Array.isArray(auth.permissions) && auth.permissions.some((p) => p !== 'READ_ONLY')) {
    return false;
  }
  return true;
}

export function resolveDefaultPermissionsForRoles(roles: readonly string[]): CapabilityDomain[] {
  const normalized = roles
    .map((r) => normalizeUserRole(r))
    .filter((r): r is UserRoleCode => r !== null);
  return CAPABILITY_DEFINITIONS
    .filter((def) => normalized.some((r) => def.allowedRoles.includes(r)))
    .map((def) => def.domain);
}

export function canAgentUseScope(auth: AuthSession | null | undefined, scope: AgentScopeCode): boolean {
  if (isLocalSandboxSession(auth)) {
    return true;
  }
  if (!auth?.authenticated || !isAgentSession(auth)) {
    return false;
  }
  const scopes = Array.isArray(auth.scopes) ? auth.scopes.map((s) => String(s).toUpperCase()) : [];
  return scopes.includes(scope);
}

/**
 * 评估当前主体是否具备指定业务能力域权限，严格对齐 `AuthSecurityFilter.java` 鉴权规则：
 * - `enabled=false` 免登模式：全部能力域放行
 * - 未认证或主体缺失：全部拒绝
 * - `AGENT` 主体：严禁写入排产落库/开工报工/质检/仓储/系统管理；仅当拥有读类或试排/草案作用域时放行 `READ_ONLY`
 * - `USER` 主体：超级管理员直通；存在显式 `permissions` 时以显式列表为准；否则取 `roles` 并集
 */
export function canPerformAction(
  auth: AuthSession | null | undefined,
  domain: CapabilityDomain
): boolean {
  if (isLocalSandboxSession(auth)) {
    return true;
  }
  if (!auth?.authenticated) {
    return false;
  }
  if (isAgentSession(auth)) {
    if (domain !== 'READ_ONLY') {
      return false;
    }
    const scopes = Array.isArray(auth.scopes) ? auth.scopes : [];
    return scopes.length > 0;
  }
  if (auth.superAdmin) {
    return true;
  }
  if (Array.isArray(auth.permissions) && auth.permissions.length > 0) {
    return auth.permissions.map((p) => String(p).toUpperCase()).includes(domain);
  }
  const def = CAPABILITY_MAP.get(domain);
  if (!def) {
    return false;
  }
  const candidateRoles = new Set<UserRoleCode>();
  const primary = normalizeUserRole(auth.role);
  if (primary) candidateRoles.add(primary);
  if (Array.isArray(auth.roles)) {
    for (const r of auth.roles) {
      const normalized = normalizeUserRole(r);
      if (normalized) candidateRoles.add(normalized);
    }
  }
  if (candidateRoles.size === 0) {
    return false;
  }
  for (const r of candidateRoles) {
    if (def.allowedRoles.includes(r)) {
      return true;
    }
  }
  return false;
}

export function describeCapabilityGuard(
  auth: AuthSession | null | undefined,
  domain: CapabilityDomain
): CapabilityGuardResult {
  const def = CAPABILITY_MAP.get(domain) || CAPABILITY_DEFINITIONS[0];
  const requiredRoleLabels = def.allowedRoles.map((r) => `${roleDisplayName(r)} (${r})`);
  const allowed = canPerformAction(auth, domain);

  if (allowed) {
    return {
      allowed: true,
      domain,
      reason: '当前身份已获得该操作授权',
      requiredRoles: def.allowedRoles,
      requiredRoleLabels
    };
  }

  if (auth?.enabled && !auth.authenticated) {
    return {
      allowed: false,
      domain,
      reason: `未登录：执行「${def.label}」请先登录 ${requiredRoleLabels.join(' 或 ')}`,
      requiredRoles: def.allowedRoles,
      requiredRoleLabels
    };
  }

  if (isAgentSession(auth)) {
    return {
      allowed: false,
      domain,
      reason: `AI Agent 受限于只读/试排/草案边界，服务端硬拦截「${def.label}」，请由授权人工操作员执行`,
      requiredRoles: def.allowedRoles,
      requiredRoleLabels
    };
  }

  const curRole = auth?.role ? `${roleDisplayName(auth.role)} (${auth.role})` : '未知角色';
  return {
    allowed: false,
    domain,
    reason: `需「${requiredRoleLabels.join('」或「')}」权限，当前身份：${curRole}`,
    requiredRoles: def.allowedRoles,
    requiredRoleLabels
  };
}

export function getRoleCapabilityMatrix(): RoleMatrixRow[] {
  return CAPABILITY_DEFINITIONS.map((def) => ({
    domain: def.domain,
    label: def.label,
    summary: def.summary,
    allowedRoles: def.allowedRoles
  }));
}

export function canManageMyAgents(auth?: AuthSession | null): boolean {
  if (isLocalSandboxSession(auth)) {
    return true;
  }
  if (!auth?.authenticated || isAgentSession(auth)) {
    return false;
  }
  return canPerformAction(auth, 'ADMIN_SECURITY') || canPerformAction(auth, 'PLAN_WRITE');
}

export function canIssueAllAgents(auth?: AuthSession | null): boolean {
  if (isLocalSandboxSession(auth)) {
    return true;
  }
  if (!auth?.authenticated || isAgentSession(auth)) {
    return false;
  }
  return canPerformAction(auth, 'ADMIN_SECURITY');
}
