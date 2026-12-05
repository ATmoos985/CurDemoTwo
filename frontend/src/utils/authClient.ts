import { createUuid, idempotentPost, pendingWrite } from '../lib/core/util.js';

export const AUTH_TOKEN_STORAGE_KEY = 'cutplan.auth.token';
export const AUTH_REFRESH_TOKEN_STORAGE_KEY = 'cutplan.auth.refreshToken';
export const ACTIVE_TENANT_STORAGE_KEY = 'cutplan.auth.tenantId';
export const GUEST_SESSION_STORAGE_KEY = 'cutplan.auth.guest.local';
export const DEFAULT_TENANT_ID = 'default';

const TENANT_ID_PATTERN = /^[a-z0-9][a-z0-9_-]{0,62}$/;

export interface TenantSummary {
  id: string;
  name: string;
  role: string;
  industryPackId?: string | null;
  planTier?: string;
}

export interface AuthSession {
  enabled: boolean;
  authenticated: boolean;
  username: string;
  displayName: string;
  role: string;
  roles: string[];
  actorType?: string;
  agentId?: string | null;
  scopes?: string[];
  expiresAt?: string;
  isGuest?: boolean;
  superAdmin?: boolean;
  permissions?: string[];
  department?: string | null;
  mustChangePassword?: boolean;
  tenantId?: string;
  tenantName?: string;
  tenants?: TenantSummary[];
}

export interface LoginResult {
  token: string;
  username: string;
  displayName: string;
  role: string;
  expiresAt?: string;
  roles?: string[];
  permissions?: string[];
  superAdmin?: boolean;
  department?: string | null;
  mustChangePassword?: boolean;
  tenantId?: string;
  tenantName?: string;
  tenants?: TenantSummary[];
  refreshToken?: string;
  refreshExpiresAt?: string;
}

export const ROLE_LABELS: Record<string, string> = {
  ADMIN: '系统管理员',
  PLANNER: '排产计划员',
  OPERATOR: '裁床操作员',
  INSPECTOR: '质检员',
  WAREHOUSE: '仓储管理员',
  DEMO: '演示专员'
};

export const ALL_CAPABILITY_DOMAINS: readonly string[] = [
  'READ_ONLY',
  'PLAN_WRITE',
  'EXECUTION_WRITE',
  'QUALITY_WRITE',
  'WAREHOUSE_WRITE',
  'ADMIN_SECURITY'
];

export const LOCAL_FALLBACK_SESSION: AuthSession = {
  enabled: false,
  authenticated: false,
  username: 'LOCAL',
  displayName: '本机免登',
  role: 'ADMIN',
  roles: ['ADMIN'],
  actorType: 'USER',
  agentId: null,
  scopes: [],
  superAdmin: true,
  permissions: [...ALL_CAPABILITY_DOMAINS],
  department: null,
  mustChangePassword: false,
  tenantId: DEFAULT_TENANT_ID,
  tenantName: '默认工作区'
};

let activeAuthUsername: string | null = null;
let activeTenantId: string = DEFAULT_TENANT_ID;
let authContextEpoch: number = 0;

export function getAuthContextEpoch(): number {
  return authContextEpoch;
}

export function normalizeTenantId(raw?: string | null): string {
  const clean = String(raw || '').trim().toLowerCase();
  if (!clean || clean === DEFAULT_TENANT_ID) {
    return DEFAULT_TENANT_ID;
  }
  return TENANT_ID_PATTERN.test(clean) ? clean : DEFAULT_TENANT_ID;
}

export function setActiveTenantId(tenantId?: string | null): void {
  const normalized = normalizeTenantId(tenantId);
  authContextEpoch += 1;
  activeTenantId = normalized;
  try {
    if (typeof localStorage !== 'undefined') {
      if (normalized === DEFAULT_TENANT_ID) {
        localStorage.removeItem(ACTIVE_TENANT_STORAGE_KEY);
      } else {
        localStorage.setItem(ACTIVE_TENANT_STORAGE_KEY, normalized);
      }
    }
  } catch {
    // 忽略隐私模式或存储配额异常
  }
}

export function getActiveTenantId(): string {
  if (activeTenantId !== DEFAULT_TENANT_ID) {
    return activeTenantId;
  }
  try {
    if (typeof localStorage !== 'undefined') {
      const stored = localStorage.getItem(ACTIVE_TENANT_STORAGE_KEY);
      if (stored && stored.trim()) {
        return normalizeTenantId(stored);
      }
    }
  } catch {
    // 忽略存储异常
  }
  return DEFAULT_TENANT_ID;
}

/** 为本地草稿、偏好与工作页签生成租户隔离键；默认租户保持原键不变以 100% 向后兼容 */
export function scopeTenantStorageKey(baseKey: string, tenantId?: string | null): string {
  const tid = tenantId !== undefined ? normalizeTenantId(tenantId) : getActiveTenantId();
  if (!tid || tid === DEFAULT_TENANT_ID) {
    return baseKey;
  }
  return `${tid}:${baseKey}`;
}

export function parseTenantSummaries(raw: unknown): TenantSummary[] | undefined {
  if (!Array.isArray(raw)) return undefined;
  const items: TenantSummary[] = [];
  for (const entry of raw) {
    if (!entry || typeof entry !== 'object') continue;
    const item = entry as Record<string, unknown>;
    const id = String(item.id || '').trim();
    if (!id) continue;
    items.push({
      id,
      name: String(item.name || id),
      role: String(item.role || 'OPERATOR'),
      industryPackId: item.industryPackId != null ? String(item.industryPackId) : null,
      ...(item.planTier ? { planTier: String(item.planTier) } : {})
    });
  }
  return items;
}

export function setActiveAuthUsername(username?: string | null): void {
  const clean = String(username || '').trim();
  if (!clean || clean === 'LOCAL') {
    activeAuthUsername = null;
    return;
  }
  activeAuthUsername = clean;
}

export function getActiveAuthUsername(): string | null {
  return activeAuthUsername;
}

export function roleDisplayName(role?: string): string {
  if (!role) return '操作员';
  return ROLE_LABELS[String(role).toUpperCase()] || role;
}

export function getAuthToken(): string | null {
  try {
    const val = localStorage.getItem(AUTH_TOKEN_STORAGE_KEY);
    return val && val.trim() ? val.trim() : null;
  } catch {
    return null;
  }
}

export function setAuthToken(token: string): void {
  try {
    localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, token.trim());
  } catch {
    // 忽略隐私模式或存储配额异常
  }
}

export function clearAuthToken(): void {
  try {
    localStorage.removeItem(AUTH_TOKEN_STORAGE_KEY);
  } catch {
    // 忽略异常
  }
}

export function getRefreshToken(): string | null {
  try {
    const val = localStorage.getItem(AUTH_REFRESH_TOKEN_STORAGE_KEY);
    return val && val.trim() ? val.trim() : null;
  } catch {
    return null;
  }
}

export function setRefreshToken(token?: string | null): void {
  try {
    const clean = String(token || '').trim();
    if (!clean) {
      localStorage.removeItem(AUTH_REFRESH_TOKEN_STORAGE_KEY);
      return;
    }
    localStorage.setItem(AUTH_REFRESH_TOKEN_STORAGE_KEY, clean);
  } catch {
    // 忽略隐私模式或存储配额异常
  }
}

export function clearRefreshToken(): void {
  try {
    localStorage.removeItem(AUTH_REFRESH_TOKEN_STORAGE_KEY);
  } catch {
    // 忽略异常
  }
}

export function isLocalGuestMode(): boolean {
  try {
    return typeof sessionStorage !== 'undefined' && sessionStorage.getItem(GUEST_SESSION_STORAGE_KEY) === '1';
  } catch {
    return false;
  }
}

export function setLocalGuestMode(active: boolean): void {
  try {
    if (typeof sessionStorage === 'undefined') return;
    if (active) {
      sessionStorage.setItem(GUEST_SESSION_STORAGE_KEY, '1');
    } else {
      sessionStorage.removeItem(GUEST_SESSION_STORAGE_KEY);
    }
  } catch {
    // 忽略隐私模式或存储配额异常
  }
}

/** 提取请求目标路径，判断是否为应附带企业认证令牌的同源 /api/ 请求 */
export function resolveRequestPath(input: RequestInfo | URL, baseOrigin?: string): string | null {
  try {
    const rawUrl =
      typeof input === 'string'
        ? input
        : input instanceof URL
        ? input.href
        : input.url;
    if (!rawUrl) return null;
    if (rawUrl.startsWith('/')) {
      return rawUrl.split('?')[0];
    }
    const origin = baseOrigin ?? (typeof location !== 'undefined' ? location.origin : 'http://localhost');
    const parsed = new URL(rawUrl, origin);
    if (parsed.origin !== origin) return null;
    return parsed.pathname;
  } catch {
    return null;
  }
}

const AUTH_NO_TOKEN_PATHS = new Set([
  '/api/v2/auth/login',
  '/api/v2/auth/guest',
  '/api/v2/auth/register',
  '/api/v2/auth/refresh'
]);

const AUTH_NO_RETRY_401_PATHS = new Set([
  '/api/v2/auth/login',
  '/api/v2/auth/guest',
  '/api/v2/auth/register',
  '/api/v2/auth/refresh',
  '/api/v2/auth/me',
  '/api/v2/auth/logout'
]);

export function shouldAttachAuthToken(input: RequestInfo | URL, baseOrigin?: string): boolean {
  const path = resolveRequestPath(input, baseOrigin);
  if (!path || !path.startsWith('/api/')) return false;
  if (AUTH_NO_TOKEN_PATHS.has(path)) return false;
  return true;
}

export function buildAuthHeaders(
  headers: HeadersInit | undefined,
  token: string | null,
  tenantId?: string | null
): Headers {
  const next = new Headers(headers || undefined);
  if (token && !next.has('Authorization')) {
    next.set('Authorization', `Bearer ${token}`);
  }
  const resolvedTenant =
    tenantId !== undefined ? normalizeTenantId(tenantId) : getActiveTenantId();
  if (resolvedTenant && resolvedTenant !== DEFAULT_TENANT_ID && !next.has('X-Tenant-Id')) {
    next.set('X-Tenant-Id', resolvedTenant);
  }
  return next;
}

type FetchFn = typeof fetch;

let installedOriginalFetch: FetchFn | null = null;
let activeInterceptorCount = 0;
let unauthorizedListeners = new Set<() => void>();
let sessionRefreshedListeners = new Set<(result: LoginResult) => void>();
let inflightRefreshPromise: Promise<LoginResult | null> | null = null;

/** 将后端 LoginResult 载荷落盘并同步本地会话状态（访问令牌、刷新令牌、用户名、活动租户） */
export function applyLoginResult(payload: any, fallbackUsername?: string): LoginResult {
  const token = String(payload?.token || '').trim();
  if (!token) {
    throw new Error('登录响应缺少有效访问令牌');
  }
  const resolvedUser = String(payload.username || fallbackUsername || '').trim();
  const resolvedRole = String(payload.role || 'OPERATOR');
  const tenants = parseTenantSummaries(payload.tenants);
  const tenantId =
    payload.tenantId !== undefined && payload.tenantId !== null
      ? normalizeTenantId(String(payload.tenantId))
      : undefined;
  const matchedTenant = tenantId ? tenants?.find((t) => t.id === tenantId) : undefined;
  const tenantName = payload.tenantName
    ? String(payload.tenantName)
    : matchedTenant?.name;
  const refreshToken = payload.refreshToken ? String(payload.refreshToken).trim() : undefined;
  const refreshExpiresAt = payload.refreshExpiresAt
    ? String(payload.refreshExpiresAt)
    : undefined;

  setLocalGuestMode(false);
  authContextEpoch += 1;
  setAuthToken(token);
  if (refreshToken) {
    setRefreshToken(refreshToken);
  }
  setActiveAuthUsername(resolvedUser);
  if (tenantId) {
    setActiveTenantId(tenantId);
  }

  return {
    token,
    username: resolvedUser,
    displayName: String(payload.displayName || payload.username || fallbackUsername || resolvedUser),
    role: resolvedRole,
    expiresAt: payload.expiresAt ? String(payload.expiresAt) : undefined,
    roles: Array.isArray(payload.roles) && payload.roles.length ? payload.roles.map(String) : [resolvedRole],
    permissions: Array.isArray(payload.permissions) ? payload.permissions.map(String) : undefined,
    superAdmin: Boolean(payload.superAdmin),
    department: payload.department ? String(payload.department) : null,
    mustChangePassword: Boolean(payload.mustChangePassword),
    ...(tenantId ? { tenantId } : {}),
    ...(tenantName ? { tenantName } : {}),
    ...(tenants ? { tenants } : {}),
    ...(refreshToken ? { refreshToken } : {}),
    ...(refreshExpiresAt ? { refreshExpiresAt } : {})
  };
}

/** 将 LoginResult 转换为完整前端 AuthSession 对象 */
export function toAuthSessionFromLogin(
  res: LoginResult,
  prev?: Partial<AuthSession>
): AuthSession {
  const roles = res.roles && res.roles.length ? res.roles : [res.role];
  const tenantId = normalizeTenantId(res.tenantId ?? prev?.tenantId);
  const tenants = Array.isArray(res.tenants) ? res.tenants : prev?.tenants;
  const matchedTenant = tenants?.find((t) => t.id === tenantId);
  const tenantName =
    res.tenantName ||
    matchedTenant?.name ||
    (tenantId === DEFAULT_TENANT_ID ? '默认工作区' : tenantId);
  return {
    enabled: true,
    authenticated: true,
    username: res.username,
    displayName: res.displayName,
    role: res.role,
    roles,
    actorType: prev?.actorType || 'USER',
    agentId: prev?.agentId ?? null,
    scopes: prev?.scopes ?? [],
    expiresAt: res.expiresAt,
    superAdmin: Boolean(res.superAdmin),
    permissions: res.permissions ?? prev?.permissions,
    department: res.department !== undefined ? res.department : (prev?.department ?? null),
    mustChangePassword: Boolean(res.mustChangePassword),
    tenantId,
    tenantName,
    ...(tenants ? { tenants } : {})
  };
}

/**
 * 单飞（single-flight）静默刷新访问令牌：
 * - 多个并发 401 请求复用同一个刷新 Promise，保证仅发起 1 次 POST /api/v2/auth/refresh；
 * - 绕过全局 fetch 拦截器，避免 401 刷新接口自身触发递归重试死循环。
 */
export async function refreshAuthSession(fetchImpl?: FetchFn): Promise<LoginResult | null> {
  if (inflightRefreshPromise) {
    return inflightRefreshPromise;
  }
  const baseFetch = fetchImpl ?? installedOriginalFetch ?? globalThis.fetch;
  if (typeof baseFetch !== 'function') {
    return null;
  }
  const startEpoch = authContextEpoch;

  const run = (async (): Promise<LoginResult | null> => {
    const refreshToken = getRefreshToken();
    try {
      const res = await baseFetch('/api/v2/auth/refresh', {
        method: 'POST',
        credentials: 'same-origin',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(refreshToken ? { refreshToken } : {})
      });
      if (authContextEpoch !== startEpoch) {
        return null;
      }
      if (!res.ok) {
        clearRefreshToken();
        return null;
      }
      let payload: any = null;
      try {
        payload = await res.json();
      } catch {
        payload = null;
      }
      if (authContextEpoch !== startEpoch) {
        return null;
      }
      if (!payload || typeof payload.token !== 'string' || !payload.token.trim()) {
        return null;
      }
      const result = applyLoginResult(payload);
      sessionRefreshedListeners.forEach((fn) => {
        try {
          fn(result);
        } catch {
          // 忽略单个监听异常
        }
      });
      return result;
    } catch {
      return null;
    }
  })();

  inflightRefreshPromise = run;
  try {
    return await run;
  } finally {
    if (inflightRefreshPromise === run) {
      inflightRefreshPromise = null;
    }
  }
}

function buildRequestWithHeaders(
  input: RequestInfo | URL,
  init: RequestInit | undefined,
  headers: Headers
): { nextInput: RequestInfo | URL; nextInit: RequestInit | undefined } {
  if (input instanceof Request && !init) {
    return { nextInput: new Request(input, { headers }), nextInit: undefined };
  }
  return { nextInput: input, nextInit: { ...(init || {}), headers } };
}

/**
 * 非侵入式安装全局 fetch 认证拦截器：
 * - 自动为同源 `/api/` 请求附带 `Authorization: Bearer <token>` 与非默认租户 `X-Tenant-Id`；
 * - 遇到业务接口 401 时先执行一次单飞 `refreshAuthSession()` 并透明重试原请求，
 *   若刷新失败或重试仍为 401 才清理失效令牌并通知 UI 跳转登录；
 * - 返回卸载函数，便于单元测试清理。
 */
export function installAuthFetchInterceptor(options?: {
  onUnauthorized?: () => void;
  onSessionRefreshed?: (result: LoginResult) => void;
  getToken?: () => string | null;
  clearToken?: () => void;
  refreshSession?: () => Promise<LoginResult | null>;
}): () => void {
  const onUnauthorized = options?.onUnauthorized;
  const onSessionRefreshed = options?.onSessionRefreshed;
  if (onUnauthorized) {
    unauthorizedListeners.add(onUnauthorized);
  }
  if (onSessionRefreshed) {
    sessionRefreshedListeners.add(onSessionRefreshed);
  }
  activeInterceptorCount += 1;

  const readToken = options?.getToken ?? getAuthToken;
  const resetToken = options?.clearToken ?? clearAuthToken;
  const customRefresh = options?.refreshSession;

  if (!installedOriginalFetch && typeof globalThis.fetch === 'function') {
    const originalFetch = globalThis.fetch;
    const rawFetch = originalFetch.bind(globalThis);
    installedOriginalFetch = originalFetch;

    const notifyUnauthorized = () => {
      resetToken();
      clearRefreshToken();
      unauthorizedListeners.forEach((fn) => {
        try {
          fn();
        } catch {
          // 忽略单个监听异常
        }
      });
    };

    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const attach = shouldAttachAuthToken(input);
      const token = attach ? readToken() : null;
      const tenantId = attach ? getActiveTenantId() : DEFAULT_TENANT_ID;
      const needsTenantHeader = attach && tenantId !== DEFAULT_TENANT_ID;

      // 若请求体为一次性 Request 对象，提前克隆用于 401 静默刷新后的单次透明重试
      let retryRequestClone: Request | null = null;
      if (attach && input instanceof Request && typeof input.clone === 'function') {
        try {
          retryRequestClone = input.clone();
        } catch {
          retryRequestClone = null;
        }
      }

      let nextInput = input;
      let nextInit = init;
      if (token || needsTenantHeader) {
        const merged = buildAuthHeaders(
          init?.headers ?? (input instanceof Request ? input.headers : undefined),
          token,
          tenantId
        );
        const built = buildRequestWithHeaders(input, init, merged);
        nextInput = built.nextInput;
        nextInit = built.nextInit;
      }

      const res = await rawFetch(nextInput, nextInit);
      if (res.status !== 401) {
        return res;
      }

      const path = resolveRequestPath(input);
      if (!path || !path.startsWith('/api/') || AUTH_NO_RETRY_401_PATHS.has(path)) {
        return res;
      }

      // 若其他并发请求刚刚完成了静默刷新，直接复用新令牌重试一次
      const epochAt401 = authContextEpoch;
      const latestToken = readToken();
      let retryToken: string | null = null;
      if (token && latestToken && latestToken !== token) {
        retryToken = latestToken;
      } else {
        const refreshed = customRefresh
          ? await customRefresh()
          : await refreshAuthSession(rawFetch);
        retryToken = refreshed?.token || null;
      }

      if (retryToken) {
        const epochBeforeRetry = authContextEpoch;
        const retryBaseInput = retryRequestClone ?? input;
        const retryHeaders = new Headers(
          init?.headers ?? (retryBaseInput instanceof Request ? retryBaseInput.headers : undefined)
        );
        retryHeaders.set('Authorization', `Bearer ${retryToken}`);
        const refreshedTenant = getActiveTenantId();
        if (refreshedTenant && refreshedTenant !== DEFAULT_TENANT_ID) {
          retryHeaders.set('X-Tenant-Id', refreshedTenant);
        } else {
          retryHeaders.delete('X-Tenant-Id');
        }
        const retryBuilt = buildRequestWithHeaders(retryBaseInput, init, retryHeaders);
        const retryRes = await rawFetch(retryBuilt.nextInput, retryBuilt.nextInit);
        if (retryRes.status !== 401) {
          return retryRes;
        }
        if (authContextEpoch === epochBeforeRetry) {
          notifyUnauthorized();
        }
        return retryRes;
      }

      if (authContextEpoch === epochAt401) {
        notifyUnauthorized();
      }
      return res;
    }) as FetchFn;
  }

  let cleanedUp = false;
  return () => {
    if (cleanedUp) return;
    cleanedUp = true;
    activeInterceptorCount = Math.max(0, activeInterceptorCount - 1);
    if (onUnauthorized) {
      unauthorizedListeners.delete(onUnauthorized);
    }
    if (onSessionRefreshed) {
      sessionRefreshedListeners.delete(onSessionRefreshed);
    }
    if (activeInterceptorCount === 0 && unauthorizedListeners.size === 0 && installedOriginalFetch) {
      globalThis.fetch = installedOriginalFetch;
      installedOriginalFetch = null;
    }
  };
}

export interface FetchAuthMeOptions {
  fetchImpl?: FetchFn;
  syncGlobals?: boolean;
}

/** 查询当前认证配置与登录态；当后端未开启或尚无此接口(404)时平滑降级为本机免登 */
export async function fetchAuthMe(
  fetchImplOrOptions: FetchFn | FetchAuthMeOptions = globalThis.fetch,
  maybeOptions?: FetchAuthMeOptions
): Promise<AuthSession> {
  const fetchImpl: FetchFn =
    typeof fetchImplOrOptions === 'function'
      ? fetchImplOrOptions
      : fetchImplOrOptions?.fetchImpl ?? globalThis.fetch;
  const syncGlobals: boolean =
    typeof fetchImplOrOptions === 'function'
      ? maybeOptions?.syncGlobals ?? true
      : fetchImplOrOptions?.syncGlobals ?? true;
  try {
    const token = getAuthToken();
    const headers = buildAuthHeaders(undefined, token);
    const res = await fetchImpl('/api/v2/auth/me', {
      cache: 'no-store',
      headers
    });
    if (res.status === 404 || res.status === 405) {
      if (syncGlobals) {
        setActiveTenantId(DEFAULT_TENANT_ID);
      }
      if (isLocalGuestMode()) {
        return {
          enabled: false,
          authenticated: true,
          username: 'guest',
          displayName: '游客',
          role: 'DEMO',
          roles: ['DEMO'],
          actorType: 'USER',
          agentId: null,
          scopes: [],
          isGuest: true,
          tenantId: DEFAULT_TENANT_ID
        };
      }
      return { ...LOCAL_FALLBACK_SESSION };
    }
    if (!res.ok) {
      if (syncGlobals) {
        setActiveAuthUsername(null);
        setActiveTenantId(DEFAULT_TENANT_ID);
      }
      return { ...LOCAL_FALLBACK_SESSION };
    }
    const data = await res.json();
    const enabled = Boolean(data?.enabled);
    if (!enabled && isLocalGuestMode()) {
      if (syncGlobals) {
        setActiveAuthUsername('guest');
        setActiveTenantId(DEFAULT_TENANT_ID);
      }
      return {
        enabled: false,
        authenticated: true,
        username: 'guest',
        displayName: '游客',
        role: 'DEMO',
        roles: ['DEMO'],
        actorType: 'USER',
        agentId: null,
        scopes: [],
        isGuest: true,
        superAdmin: false,
        permissions: ['READ_ONLY'],
        tenantId: DEFAULT_TENANT_ID
      };
    }
    const role = String(data?.role || 'ADMIN');
    const roles = Array.isArray(data?.roles) && data.roles.length ? data.roles.map(String) : [role];
    const username = String(data?.username || (enabled ? '' : 'LOCAL'));
    const authenticated = Boolean(data?.authenticated);
    const isGuest = enabled && authenticated && username.toLowerCase() === 'guest';
    const tenants = parseTenantSummaries(data?.tenants);
    const tenantId =
      enabled && authenticated && data?.tenantId
        ? normalizeTenantId(String(data.tenantId))
        : DEFAULT_TENANT_ID;
    const matchedTenant = tenants?.find((t) => t.id === tenantId);
    const tenantName = data?.tenantName
      ? String(data.tenantName)
      : matchedTenant?.name || (tenantId === DEFAULT_TENANT_ID ? '默认工作区' : tenantId);
    if (syncGlobals) {
      setActiveAuthUsername(enabled && authenticated ? username : null);
      setActiveTenantId(enabled && authenticated && !isGuest ? tenantId : DEFAULT_TENANT_ID);
    }
    const permissions = Array.isArray(data?.permissions)
      ? data.permissions.map(String)
      : !enabled
      ? [...ALL_CAPABILITY_DOMAINS]
      : undefined;
    return {
      enabled,
      authenticated,
      username,
      displayName: String(data?.displayName || data?.username || (enabled ? '未登录' : '本机免登')),
      role,
      roles,
      actorType: data?.actorType ? String(data.actorType) : 'USER',
      agentId: data?.agentId ? String(data.agentId) : null,
      scopes: Array.isArray(data?.scopes) ? data.scopes.map(String) : [],
      expiresAt: data?.expiresAt ? String(data.expiresAt) : undefined,
      superAdmin: Boolean(data?.superAdmin ?? !enabled),
      ...(permissions ? { permissions } : {}),
      department: data?.department ? String(data.department) : null,
      mustChangePassword: Boolean(data?.mustChangePassword),
      tenantId,
      tenantName,
      ...(tenants ? { tenants } : {}),
      ...(isGuest ? { isGuest: true } : {})
    };
  } catch {
    if (isLocalGuestMode()) {
      return {
        enabled: false,
        authenticated: true,
        username: 'guest',
        displayName: '游客',
        role: 'DEMO',
        roles: ['DEMO'],
        actorType: 'USER',
        agentId: null,
        scopes: [],
        isGuest: true
      };
    }
    return { ...LOCAL_FALLBACK_SESSION };
  }
}

/** 校验用户名密码换取 Bearer Token 并持久化 */
export async function loginWithCredentials(
  username: string,
  password: string,
  fetchImpl: FetchFn = globalThis.fetch
): Promise<LoginResult> {
  const trimmedUser = username.trim();
  if (!trimmedUser || !password) {
    throw new Error('请输入操作员账号与登录密码');
  }
  const res = await fetchImpl('/api/v2/auth/login', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: trimmedUser, password })
  });
  let payload: any = null;
  try {
    payload = await res.json();
  } catch {
    payload = null;
  }
  if (!res.ok) {
    throw new Error(payload?.message || (res.status === 401 ? '账号或密码错误，请核对后重试' : '登录失败，请稍后重试'));
  }
  return applyLoginResult(payload, trimmedUser);
}

/** 免密获取受限游客会话令牌，仅用于宣传页与示例库试排 */
export async function loginAsGuest(fetchImpl: FetchFn = globalThis.fetch): Promise<LoginResult> {
  const res = await fetchImpl('/api/v2/auth/guest', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' }
  });
  let payload: any = null;
  try {
    payload = await res.json();
  } catch {
    payload = null;
  }
  if (!res.ok) {
    throw new Error(payload?.message || '无法进入游客模式，请稍后重试');
  }
  const token = String(payload?.token || '').trim();
  if (!token) {
    throw new Error('游客登录响应缺少有效访问令牌');
  }
  setLocalGuestMode(false);
  authContextEpoch += 1;
  setAuthToken(token);
  clearRefreshToken();
  setActiveTenantId(DEFAULT_TENANT_ID);
  return {
    token,
    username: String(payload.username || 'guest'),
    displayName: String(payload.displayName || '游客'),
    role: String(payload.role || 'DEMO'),
    expiresAt: payload.expiresAt ? String(payload.expiresAt) : undefined,
    tenantId: DEFAULT_TENANT_ID
  };
}

export function logoutAuth(): void {
  authContextEpoch += 1;
  inflightRefreshPromise = null;
  setActiveAuthUsername(null);
  setActiveTenantId(DEFAULT_TENANT_ID);
  setLocalGuestMode(false);
  clearAuthToken();
  clearRefreshToken();
}

/**
 * 向服务端请求吊销当前 Bearer 令牌（写入 sys_token_revocation）并清理本地持久化令牌。
 * 即使网络超时或令牌已失效，本地存储仍会被安全清除。
 */
export async function logoutServer(fetchImpl: FetchFn = globalThis.fetch): Promise<void> {
  const token = getAuthToken();
  try {
    if (token) {
      await fetchImpl('/api/v2/auth/logout', {
        method: 'POST',
        credentials: 'same-origin',
        headers: buildAuthHeaders(undefined, token)
      });
    }
  } catch {
    // 忽略登出网络异常，确保本地会话必然退出
  } finally {
    authContextEpoch += 1;
    inflightRefreshPromise = null;
    setActiveAuthUsername(null);
    setActiveTenantId(DEFAULT_TENANT_ID);
    setLocalGuestMode(false);
    clearAuthToken();
    clearRefreshToken();
  }
}

/**
 * 同步在请求体 `idempotencyKey` 与 HTTP Header `Idempotency-Key` 写入同一幂等键的受控提交助手：
 * - 首次提交生成 UUID，并委托 `idempotentPost` 落盘防重；
 * - 若上次同槽位提交结果未确认且载荷语义一致，复用原 `idempotencyKey` 重发，避免产生双重单据。
 */
export async function idempotentJsonPost<T = any>(
  slot: string,
  url: string,
  body: Record<string, any>
): Promise<T> {
  const existing = pendingWrite(slot);
  let reuseKey: string | null = null;
  if (existing?.body && typeof existing.body === 'object') {
    const { idempotencyKey: prevKey, ...prevRest } = existing.body;
    const { idempotencyKey: _ignore, ...nextRest } = body;
    if (prevKey && JSON.stringify(prevRest) === JSON.stringify(nextRest)) {
      reuseKey = String(prevKey);
    }
  }
  const finalKey = String(body.idempotencyKey || reuseKey || createUuid());
  return idempotentPost(slot, url, {
    ...body,
    idempotencyKey: finalKey
  }) as Promise<T>;
}
