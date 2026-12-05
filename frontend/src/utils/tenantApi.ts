import {
  LoginResult,
  TenantSummary,
  applyLoginResult,
  buildAuthHeaders,
  getAuthToken,
  parseTenantSummaries
} from './authClient';

export type IndustryPackPresetId = 'curtain' | 'board' | 'garment' | 'sheet-metal';

export interface IndustryPresetOption {
  id: IndustryPackPresetId;
  label: string;
  subtitle: string;
}

export const INDUSTRY_PRESET_OPTIONS: readonly IndustryPresetOption[] = [
  { id: 'curtain', label: '窗帘 / 家纺布艺', subtitle: '卷料二维排料 · 经向定长' },
  { id: 'board', label: '板材 / 定制家具', subtitle: '齐边开料 · 锯缝与余料回收' },
  { id: 'garment', label: '服装 / 唛架裁床', subtitle: '多码套排 · 经纬向约束' },
  { id: 'sheet-metal', label: '钣金 / 激光切割', subtitle: '板料排样 · CNC 路径导出' }
];

export interface RegisterTenantPayload {
  tenantName: string;
  industryPackId?: string;
  username: string;
  displayName?: string;
  password: string;
}

export interface CreateTenantPayload {
  name: string;
  industryPackId?: string;
}

export interface CreateTenantResult {
  tenant: TenantSummary;
  login: LoginResult;
}

export interface CreateInvitePayload {
  role: string;
  emailHint?: string;
  ttlHours?: number;
}

export interface CreateInviteResult {
  inviteCode: string;
  tenantId: string;
  role: string;
  expiresAt: string | number | null;
  invitePath: string;
}

export interface InvitePreview {
  inviteCode: string;
  tenantId: string;
  tenantName: string;
  role: string;
  expiresAt: string | number | null;
  valid: boolean;
}

export interface AcceptInvitePayload {
  username?: string;
  displayName?: string;
  password?: string;
}

type FetchFn = typeof fetch;

async function readJsonSafe(res: Response): Promise<any> {
  try {
    return await res.json();
  } catch {
    return null;
  }
}

export function industryPackLabel(packId?: string | null): string {
  if (!packId) return '通用排料';
  const found = INDUSTRY_PRESET_OPTIONS.find((item) => item.id === packId);
  return found ? found.label : packId;
}

export function formatInviteExpiry(expiresAt: string | number | null | undefined): string {
  if (expiresAt === null || expiresAt === undefined || expiresAt === '') return '短期有效';
  const date =
    typeof expiresAt === 'number'
      ? new Date(expiresAt)
      : Number.isFinite(Number(expiresAt))
      ? new Date(Number(expiresAt))
      : new Date(String(expiresAt));
  if (Number.isNaN(date.getTime())) {
    return String(expiresAt);
  }
  return date.toLocaleString('zh-CN', { hour12: false });
}

export function buildInviteFullUrl(inviteCode: string, invitePath?: string | null): string {
  const hashPart =
    invitePath && invitePath.startsWith('#/')
      ? invitePath
      : `#/login?invite=${encodeURIComponent(inviteCode)}`;
  if (typeof window === 'undefined' || !window.location) {
    return hashPart;
  }
  const basePath = window.location.pathname || '/app/';
  return `${window.location.origin}${basePath}${hashPart}`;
}

/** 自助注册新企业/厂区工作区与初始管理员账号，返回并持久化登录态 */
export async function registerTenantWorkspace(
  payload: RegisterTenantPayload,
  fetchImpl: FetchFn = globalThis.fetch
): Promise<LoginResult> {
  const tenantName = payload.tenantName.trim();
  const username = payload.username.trim();
  const displayName = payload.displayName?.trim() || undefined;
  const password = payload.password;
  if (!tenantName) {
    throw new Error('请输入企业或厂区名称');
  }
  if (!username || !password) {
    throw new Error('请输入管理员账号与登录密码');
  }
  const res = await fetchImpl('/api/v2/auth/register', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      tenantName,
      ...(payload.industryPackId ? { industryPackId: payload.industryPackId } : {}),
      username,
      ...(displayName ? { displayName } : {}),
      password
    })
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(
      body?.message ||
        (res.status === 409 ? '该管理员账号已被注册，请更换用户名' : '创建企业工作区失败，请检查表单后重试')
    );
  }
  return applyLoginResult(body, username);
}

/** 切换当前用户活动租户工作区，换取目标租户 JWT 与刷新令牌 */
export async function switchTenantWorkspace(
  tenantId: string,
  fetchImpl: FetchFn = globalThis.fetch
): Promise<LoginResult> {
  const cleanId = tenantId.trim();
  if (!cleanId) {
    throw new Error('请选择目标工作区');
  }
  const res = await fetchImpl('/api/v2/auth/switch-tenant', {
    method: 'POST',
    credentials: 'same-origin',
    headers: buildAuthHeaders({ 'Content-Type': 'application/json' }, getAuthToken()),
    body: JSON.stringify({ tenantId: cleanId })
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(
      body?.message ||
        (res.status === 403 ? '您不是目标工作区的成员，无法切换' : '切换工作区失败，请稍后重试')
    );
  }
  return applyLoginResult(body);
}

/** 查询当前账号有权限访问的所有企业/厂区工作区列表 */
export async function fetchMyTenants(
  fetchImpl: FetchFn = globalThis.fetch
): Promise<TenantSummary[]> {
  const res = await fetchImpl('/api/v2/tenants/mine', {
    cache: 'no-store',
    credentials: 'same-origin',
    headers: buildAuthHeaders(undefined, getAuthToken())
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(body?.message || '获取工作区列表失败');
  }
  return parseTenantSummaries(body) ?? [];
}

/** 为已登录用户新建额外企业/厂区工作区并自动切换至新工作区 */
export async function createTenantWorkspace(
  payload: CreateTenantPayload,
  fetchImpl: FetchFn = globalThis.fetch
): Promise<CreateTenantResult> {
  const name = payload.name.trim();
  if (!name) {
    throw new Error('请输入新企业或厂区名称');
  }
  const res = await fetchImpl('/api/v2/tenants', {
    method: 'POST',
    credentials: 'same-origin',
    headers: buildAuthHeaders({ 'Content-Type': 'application/json' }, getAuthToken()),
    body: JSON.stringify({
      name,
      ...(payload.industryPackId ? { industryPackId: payload.industryPackId } : {})
    })
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(body?.message || '新建企业/厂区工作区失败');
  }
  const loginPayload = body?.login;
  const login = applyLoginResult(loginPayload);
  const rawTenant = body?.tenant || {};
  const tenant: TenantSummary = {
    id: String(rawTenant.id || login.tenantId || ''),
    name: String(rawTenant.name || name),
    role: String(rawTenant.role || login.role || 'ADMIN'),
    industryPackId: rawTenant.industryPackId != null ? String(rawTenant.industryPackId) : null,
    ...(rawTenant.planTier ? { planTier: String(rawTenant.planTier) } : {})
  };
  return { tenant, login };
}

/** 管理员为当前工作区生成一次性成员邀请码与邀请链接 */
export async function createTenantInvite(
  payload: CreateInvitePayload,
  fetchImpl: FetchFn = globalThis.fetch
): Promise<CreateInviteResult> {
  const role = String(payload.role || 'PLANNER').trim().toUpperCase();
  const emailHint = payload.emailHint?.trim() || undefined;
  const ttlHours = payload.ttlHours;
  const res = await fetchImpl('/api/v2/tenants/invites', {
    method: 'POST',
    credentials: 'same-origin',
    headers: buildAuthHeaders({ 'Content-Type': 'application/json' }, getAuthToken()),
    body: JSON.stringify({
      role,
      ...(emailHint ? { emailHint } : {}),
      ...(typeof ttlHours === 'number' && Number.isFinite(ttlHours) ? { ttlHours } : {})
    })
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(
      body?.message ||
        (res.status === 403 ? '仅工作区管理员可签发成员邀请链接' : '生成邀请链接失败')
    );
  }
  const inviteCode = String(body?.inviteCode || '').trim();
  if (!inviteCode) {
    throw new Error('邀请响应缺少有效邀请码');
  }
  return {
    inviteCode,
    tenantId: String(body.tenantId || ''),
    role: String(body.role || role),
    expiresAt: body.expiresAt ?? null,
    invitePath: String(body.invitePath || `#/login?invite=${encodeURIComponent(inviteCode)}`)
  };
}

/** 预览邀请码对应的目标工作区、岗位角色与有效性 */
export async function fetchInvitePreview(
  inviteCode: string,
  fetchImpl: FetchFn = globalThis.fetch
): Promise<InvitePreview> {
  const cleanCode = inviteCode.trim();
  if (!cleanCode) {
    throw new Error('邀请码无效');
  }
  const res = await fetchImpl(`/api/v2/auth/invites/${encodeURIComponent(cleanCode)}`, {
    cache: 'no-store',
    credentials: 'same-origin',
    headers: buildAuthHeaders(undefined, getAuthToken())
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(body?.message || '邀请链接不存在或已失效');
  }
  return {
    inviteCode: String(body?.inviteCode || cleanCode),
    tenantId: String(body?.tenantId || ''),
    tenantName: String(body?.tenantName || body?.tenantId || '目标工作区'),
    role: String(body?.role || 'OPERATOR'),
    expiresAt: body?.expiresAt ?? null,
    valid: Boolean(body?.valid)
  };
}

/** 接受邀请加入目标工作区（已登录用户可留空凭据直接加入，新用户填账号密码注册并加入） */
export async function acceptTenantInvite(
  inviteCode: string,
  payload: AcceptInvitePayload = {},
  fetchImpl: FetchFn = globalThis.fetch
): Promise<LoginResult> {
  const cleanCode = inviteCode.trim();
  if (!cleanCode) {
    throw new Error('邀请码无效');
  }
  const reqBody: Record<string, string> = {};
  if (payload.username?.trim()) reqBody.username = payload.username.trim();
  if (payload.displayName?.trim()) reqBody.displayName = payload.displayName.trim();
  if (payload.password) reqBody.password = payload.password;

  const res = await fetchImpl(`/api/v2/auth/invites/${encodeURIComponent(cleanCode)}/accept`, {
    method: 'POST',
    credentials: 'same-origin',
    headers: buildAuthHeaders({ 'Content-Type': 'application/json' }, getAuthToken()),
    body: JSON.stringify(reqBody)
  });
  const body = await readJsonSafe(res);
  if (!res.ok) {
    throw new Error(
      body?.message ||
        (res.status === 409 ? '该用户名已被占用，请更换账号名或先登录后加入' : '接受邀请失败，请核对邀请有效性')
    );
  }
  return applyLoginResult(body, reqBody.username);
}
