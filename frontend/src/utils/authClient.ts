import { createUuid, idempotentPost, pendingWrite } from '../lib/core/util.js';

export const AUTH_TOKEN_STORAGE_KEY = 'cutplan.auth.token';
export const GUEST_SESSION_STORAGE_KEY = 'cutplan.auth.guest.local';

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
  mustChangePassword: false
};

let activeAuthUsername: string | null = null;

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

export function shouldAttachAuthToken(input: RequestInfo | URL, baseOrigin?: string): boolean {
  const path = resolveRequestPath(input, baseOrigin);
  if (!path || !path.startsWith('/api/')) return false;
  if (path === '/api/v2/auth/login' || path === '/api/v2/auth/guest') return false;
  return true;
}

export function buildAuthHeaders(
  headers: HeadersInit | undefined,
  token: string | null
): Headers {
  const next = new Headers(headers || undefined);
  if (token && !next.has('Authorization')) {
    next.set('Authorization', `Bearer ${token}`);
  }
  return next;
}

type FetchFn = typeof fetch;

let installedOriginalFetch: FetchFn | null = null;
let unauthorizedListeners = new Set<() => void>();

/**
 * 非侵入式安装全局 fetch 认证拦截器：
 * - 自动为同源 `/api/` 请求附带 `Authorization: Bearer <token>`（支持既有 static/util.js 中的 requestJSON 与 idempotentPost）
 * - 遇到业务接口 401 时清理失效令牌并通知 UI 弹出登录框
 * - 返回卸载函数，便于单元测试清理
 */
export function installAuthFetchInterceptor(options?: {
  onUnauthorized?: () => void;
  getToken?: () => string | null;
  clearToken?: () => void;
}): () => void {
  const onUnauthorized = options?.onUnauthorized;
  if (onUnauthorized) {
    unauthorizedListeners.add(onUnauthorized);
  }

  const readToken = options?.getToken ?? getAuthToken;
  const resetToken = options?.clearToken ?? clearAuthToken;

  if (!installedOriginalFetch && typeof globalThis.fetch === 'function') {
    const originalFetch = globalThis.fetch;
    const rawFetch = originalFetch.bind(globalThis);
    installedOriginalFetch = originalFetch;

    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const attach = shouldAttachAuthToken(input);
      const token = attach ? readToken() : null;

      let nextInput = input;
      let nextInit = init;
      if (token) {
        const merged = buildAuthHeaders(
          init?.headers ?? (input instanceof Request ? input.headers : undefined),
          token
        );
        if (input instanceof Request && !init) {
          nextInput = new Request(input, { headers: merged });
        } else {
          nextInit = { ...(init || {}), headers: merged };
        }
      }

      const res = await rawFetch(nextInput, nextInit);
      if (res.status === 401) {
        const path = resolveRequestPath(input);
        if (
          path &&
          path.startsWith('/api/') &&
          path !== '/api/v2/auth/login' &&
          path !== '/api/v2/auth/me' &&
          path !== '/api/v2/auth/logout'
        ) {
          resetToken();
          unauthorizedListeners.forEach((fn) => {
            try {
              fn();
            } catch {
              // 忽略单个监听异常
            }
          });
        }
      }
      return res;
    }) as FetchFn;
  }

  return () => {
    if (onUnauthorized) {
      unauthorizedListeners.delete(onUnauthorized);
    }
    if (unauthorizedListeners.size === 0 && installedOriginalFetch) {
      globalThis.fetch = installedOriginalFetch;
      installedOriginalFetch = null;
    }
  };
}

/** 查询当前认证配置与登录态；当后端未开启或尚无此接口(404)时平滑降级为本机免登 */
export async function fetchAuthMe(fetchImpl: FetchFn = globalThis.fetch): Promise<AuthSession> {
  try {
    const token = getAuthToken();
    const headers = buildAuthHeaders(undefined, token);
    const res = await fetchImpl('/api/v2/auth/me', {
      cache: 'no-store',
      headers
    });
    if (res.status === 404 || res.status === 405) {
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
    if (!res.ok) {
      setActiveAuthUsername(null);
      return { ...LOCAL_FALLBACK_SESSION };
    }
    const data = await res.json();
    const enabled = Boolean(data?.enabled);
    if (!enabled && isLocalGuestMode()) {
      setActiveAuthUsername('guest');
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
        permissions: ['READ_ONLY']
      };
    }
    const role = String(data?.role || 'ADMIN');
    const roles = Array.isArray(data?.roles) && data.roles.length ? data.roles.map(String) : [role];
    const username = String(data?.username || (enabled ? '' : 'LOCAL'));
    const authenticated = Boolean(data?.authenticated);
    const isGuest = enabled && authenticated && username.toLowerCase() === 'guest';
    setActiveAuthUsername(enabled && authenticated ? username : null);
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
  const token = String(payload?.token || '').trim();
  if (!token) {
    throw new Error('登录响应缺少有效访问令牌');
  }
  setLocalGuestMode(false);
  setAuthToken(token);
  const resolvedUser = String(payload.username || trimmedUser);
  const resolvedRole = String(payload.role || 'OPERATOR');
  setActiveAuthUsername(resolvedUser);
  return {
    token,
    username: resolvedUser,
    displayName: String(payload.displayName || payload.username || trimmedUser),
    role: resolvedRole,
    expiresAt: payload.expiresAt ? String(payload.expiresAt) : undefined,
    roles: Array.isArray(payload.roles) && payload.roles.length ? payload.roles.map(String) : [resolvedRole],
    permissions: Array.isArray(payload.permissions) ? payload.permissions.map(String) : undefined,
    superAdmin: Boolean(payload.superAdmin),
    department: payload.department ? String(payload.department) : null,
    mustChangePassword: Boolean(payload.mustChangePassword)
  };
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
  setAuthToken(token);
  return {
    token,
    username: String(payload.username || 'guest'),
    displayName: String(payload.displayName || '游客'),
    role: String(payload.role || 'DEMO'),
    expiresAt: payload.expiresAt ? String(payload.expiresAt) : undefined
  };
}

export function logoutAuth(): void {
  setActiveAuthUsername(null);
  setLocalGuestMode(false);
  clearAuthToken();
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
        headers: buildAuthHeaders(undefined, token)
      });
    }
  } catch {
    // 忽略登出网络异常，确保本地会话必然退出
  } finally {
    setActiveAuthUsername(null);
    setLocalGuestMode(false);
    clearAuthToken();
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
