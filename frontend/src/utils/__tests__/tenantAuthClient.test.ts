import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  ACTIVE_TENANT_STORAGE_KEY,
  AUTH_REFRESH_TOKEN_STORAGE_KEY,
  AUTH_TOKEN_STORAGE_KEY,
  DEFAULT_TENANT_ID,
  buildAuthHeaders,
  clearAuthToken,
  clearRefreshToken,
  fetchAuthMe,
  getActiveTenantId,
  getAuthToken,
  getRefreshToken,
  installAuthFetchInterceptor,
  logoutServer,
  refreshAuthSession,
  scopeTenantStorageKey,
  setActiveAuthUsername,
  setActiveTenantId,
  setAuthToken,
  setRefreshToken,
  shouldAttachAuthToken
} from '../authClient';
import {
  acceptTenantInvite,
  createTenantInvite,
  createTenantWorkspace,
  fetchInvitePreview,
  fetchMyTenants,
  registerTenantWorkspace,
  switchTenantWorkspace
} from '../tenantApi';
import { parseHashRoute } from '../routeUtils';
import {
  WORKSPACE_TABS_STORAGE_KEY,
  getWorkspaceTabsStorageKey,
  loadInitialWorkspaceTabs,
  saveWorkspaceTabs
} from '../workspaceTabs';
import {
  WORKBENCH_DRAFT_PREFIX,
  loadWorkbenchDraft,
  saveWorkbenchDraft,
  workbenchDraftKey
} from '../../store/workbenchDraft';
import {
  DEFAULT_STUDIO_SETTINGS,
  loadStudioSettings,
  persistStudioSettings
} from '../../store/studioSettings';
import { draftKey as inspectionDraftKey } from '../../pages/inspection/inspectionTypes';

function createMemoryStorage(): Storage {
  const store = new Map<string, string>();
  return {
    get length() {
      return store.size;
    },
    clear() {
      store.clear();
    },
    getItem(key: string) {
      return store.has(key) ? store.get(key)! : null;
    },
    key(index: number) {
      return Array.from(store.keys())[index] ?? null;
    },
    removeItem(key: string) {
      store.delete(key);
    },
    setItem(key: string, value: string) {
      store.set(key, String(value));
    }
  };
}

describe('tenantAuthClient 多租户认证、单飞 401 刷新与存储隔离', () => {
  const originalFetch = globalThis.fetch;
  const originalLocalStorage = (globalThis as any).localStorage;
  const originalSessionStorage = (globalThis as any).sessionStorage;
  let localStore: Storage;
  let sessionStore: Storage;

  beforeEach(() => {
    localStore = createMemoryStorage();
    sessionStore = createMemoryStorage();
    Object.defineProperty(globalThis, 'localStorage', {
      value: localStore,
      configurable: true,
      writable: true
    });
    Object.defineProperty(globalThis, 'sessionStorage', {
      value: sessionStore,
      configurable: true,
      writable: true
    });
    setActiveAuthUsername(null);
    setActiveTenantId(DEFAULT_TENANT_ID);
    clearAuthToken();
    clearRefreshToken();
  });

  afterEach(() => {
    globalThis.fetch = originalFetch;
    setActiveAuthUsername(null);
    setActiveTenantId(DEFAULT_TENANT_ID);
    clearAuthToken();
    clearRefreshToken();
    Object.defineProperty(globalThis, 'localStorage', {
      value: originalLocalStorage,
      configurable: true,
      writable: true
    });
    Object.defineProperty(globalThis, 'sessionStorage', {
      value: originalSessionStorage,
      configurable: true,
      writable: true
    });
    vi.restoreAllMocks();
  });

  it('并发 401 仅发起一次单飞 /api/v2/auth/refresh 并使用新令牌透明重试全部原请求', async () => {
    setAuthToken('expired-jwt');
    setRefreshToken('refresh-v1');
    setActiveTenantId('plant-east');

    let refreshCallCount = 0;
    const retriedAuthHeaders: Record<string, string | null> = {};
    const retriedTenantHeaders: Record<string, string | null> = {};

    const mockBaseFetch = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const headers = new Headers(init?.headers);
      const authHeader = headers.get('Authorization');

      if (url === '/api/v2/auth/refresh') {
        refreshCallCount += 1;
        // 模拟网络延迟，确保 3 个并发 401 命中同一飞行中的 Promise
        await new Promise((resolve) => setTimeout(resolve, 15));
        const body = JSON.parse(String(init?.body || '{}'));
        expect(body.refreshToken).toBe('refresh-v1');
        return new Response(
          JSON.stringify({
            token: 'fresh-jwt-v2',
            refreshToken: 'refresh-v2',
            refreshExpiresAt: '2026-12-31T00:00:00Z',
            username: 'alice',
            displayName: 'Alice',
            role: 'ADMIN',
            tenantId: 'plant-east',
            tenantName: '华东一厂'
          }),
          { status: 200 }
        );
      }

      if (authHeader === 'Bearer expired-jwt') {
        return new Response(JSON.stringify({ message: 'token expired' }), { status: 401 });
      }

      retriedAuthHeaders[url] = authHeader;
      retriedTenantHeaders[url] = headers.get('X-Tenant-Id');
      return new Response(JSON.stringify({ url, ok: true }), { status: 200 });
    });

    globalThis.fetch = mockBaseFetch as any;
    const onUnauthorized = vi.fn();
    const onSessionRefreshed = vi.fn();
    const uninstall = installAuthFetchInterceptor({ onUnauthorized, onSessionRefreshed });

    try {
      const [r1, r2, r3] = await Promise.all([
        globalThis.fetch('/api/v2/rolls'),
        globalThis.fetch('/api/v2/schemes'),
        globalThis.fetch('/api/v2/tasks')
      ]);

      expect(refreshCallCount).toBe(1);
      expect(r1.status).toBe(200);
      expect(r2.status).toBe(200);
      expect(r3.status).toBe(200);
      expect(await r1.json()).toEqual({ url: '/api/v2/rolls', ok: true });
      expect(retriedAuthHeaders['/api/v2/rolls']).toBe('Bearer fresh-jwt-v2');
      expect(retriedAuthHeaders['/api/v2/schemes']).toBe('Bearer fresh-jwt-v2');
      expect(retriedAuthHeaders['/api/v2/tasks']).toBe('Bearer fresh-jwt-v2');
      expect(retriedTenantHeaders['/api/v2/rolls']).toBe('plant-east');
      expect(getAuthToken()).toBe('fresh-jwt-v2');
      expect(getRefreshToken()).toBe('refresh-v2');
      expect(onUnauthorized).not.toHaveBeenCalled();
      expect(onSessionRefreshed).toHaveBeenCalledTimes(1);
    } finally {
      uninstall();
    }
  });

  it('刷新失败时清理本地访问与刷新令牌并回调 onUnauthorized，且 /auth/refresh 401 绝不循环重试', async () => {
    setAuthToken('expired-jwt');
    setRefreshToken('revoked-refresh');

    let refreshAttempts = 0;
    const mockBaseFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url === '/api/v2/auth/refresh') {
        refreshAttempts += 1;
        return new Response(JSON.stringify({ message: 'refresh revoked' }), { status: 401 });
      }
      return new Response(JSON.stringify({ message: 'unauthorized' }), { status: 401 });
    });
    globalThis.fetch = mockBaseFetch as any;

    const onUnauthorized = vi.fn();
    const uninstall = installAuthFetchInterceptor({ onUnauthorized });

    try {
      const res = await globalThis.fetch('/api/v2/rolls');
      expect(res.status).toBe(401);
      expect(refreshAttempts).toBe(1);
      expect(onUnauthorized).toHaveBeenCalledTimes(1);
      expect(getAuthToken()).toBeNull();
      expect(getRefreshToken()).toBeNull();

      // 直接请求被排除的认证端点 401 不会触发额外 refresh 或 onUnauthorized
      const directRefresh = await globalThis.fetch('/api/v2/auth/refresh', { method: 'POST' });
      expect(directRefresh.status).toBe(401);
      expect(refreshAttempts).toBe(2);
      expect(onUnauthorized).toHaveBeenCalledTimes(1);

      const directRegister = await globalThis.fetch('/api/v2/auth/register', { method: 'POST' });
      expect(directRegister.status).toBe(401);
      expect(onUnauthorized).toHaveBeenCalledTimes(1);
    } finally {
      uninstall();
    }
  });

  it('非默认租户自动附带 X-Tenant-Id，默认租户不附带且排除公开认证路径', () => {
    expect(shouldAttachAuthToken('/api/v2/auth/register', 'http://localhost:8080')).toBe(false);
    expect(shouldAttachAuthToken('/api/v2/auth/refresh', 'http://localhost:8080')).toBe(false);
    expect(shouldAttachAuthToken('/api/v2/auth/guest', 'http://localhost:8080')).toBe(false);
    expect(shouldAttachAuthToken('/api/v2/tenants/mine', 'http://localhost:8080')).toBe(true);

    setActiveTenantId('default');
    const defaultHeaders = buildAuthHeaders(undefined, 'tok-1');
    expect(defaultHeaders.get('Authorization')).toBe('Bearer tok-1');
    expect(defaultHeaders.get('X-Tenant-Id')).toBeNull();

    setActiveTenantId('factory-b');
    const tenantHeaders = buildAuthHeaders(undefined, 'tok-1');
    expect(tenantHeaders.get('X-Tenant-Id')).toBe('factory-b');
    expect(localStore.getItem(ACTIVE_TENANT_STORAGE_KEY)).toBe('factory-b');
  });

  it('租户级本地存储隔离：default 保持历史键名，非默认租户按 <tenantId>: 前缀严格隔离', () => {
    // 1. 默认租户键名 100% 与既有兼容
    setActiveTenantId('default');
    setActiveAuthUsername('planner');
    expect(scopeTenantStorageKey('cutplan.studio.theme')).toBe('cutplan.studio.theme');
    expect(workbenchDraftKey('TASK-1')).toBe(`${WORKBENCH_DRAFT_PREFIX}u.planner.TASK-1`);
    expect(getWorkspaceTabsStorageKey()).toBe(WORKSPACE_TABS_STORAGE_KEY);
    expect(inspectionDraftKey('ROLL-9')).toBe('cutplan.app.inspection.ROLL-9');

    // 2. 非默认租户隔离草稿、设置与工作页签
    setActiveTenantId('tenant-a');
    expect(workbenchDraftKey('TASK-1')).toBe(`tenant-a:${WORKBENCH_DRAFT_PREFIX}u.planner.TASK-1`);
    expect(getWorkspaceTabsStorageKey()).toBe(`tenant-a:${WORKSPACE_TABS_STORAGE_KEY}`);
    expect(inspectionDraftKey('ROLL-9')).toBe('tenant-a:cutplan.app.inspection.ROLL-9');

    persistStudioSettings({ ...DEFAULT_STUDIO_SETTINGS, exportPrefix: 'PLANT_A', pieceGapMm: 8 });
    saveWorkspaceTabs([
      { id: 'workbench', label: '搭切工作台', href: '#/workbench', pinned: true },
      { id: 'inventory', label: '卷料台账', href: '#/inventory' }
    ]);
    saveWorkbenchDraft(
      'TASK-1',
      {
        activeDimension: '2D',
        scenario2D: 'SHORTEN_KIT',
        multiWidthsText2D: '1500',
        canvasMode: 'STOCK_ROLL',
        canvasWidthMm: 1600,
        canvasLengthMm: 2000,
        windowStartY2D: 0,
        pieceGapMm: 8,
        trimStartMm: 20,
        selectedRollId: 'ROLL-A',
        selectedRemnantId: '',
        materialModel2D: 'TC-A',
        activeDemands2D: [{ id: 1, name: 'A厂帘片', width: 600, length: 900, quantity: 2, allowRotation: false }],
        unconfirmedSchemes2D: [],
        activeSchemeId2D: null,
        scenario1D: 'MIN_CARS',
        slitMaterialMode: 'VIRTUAL_ROLL',
        slitWidthMode: 'FLEXIBLE',
        slitProfile: 'FAST',
        slitMotherWidthMm: 4600,
        slitLeftTrimMm: 100,
        slitRightTrimMm: 100,
        slitMinWidthMm: 4300,
        slitMaxWidthMm: 4400,
        slitWidthStepMm: 10,
        slitOverCap: 10,
        slitFixedLengthMm: 2000,
        slitAvoidDefects: false,
        slitRollId: '',
        slitMaterialModel: 'FILM',
        slitOrders: []
      },
      localStore
    );

    // 切到 tenant-b 看不到 tenant-a 的设置、页签与草稿
    setActiveTenantId('tenant-b');
    expect(loadStudioSettings().exportPrefix).toBe(DEFAULT_STUDIO_SETTINGS.exportPrefix);
    expect(loadWorkbenchDraft('TASK-1', localStore)).toBeNull();
    const tabsB = loadInitialWorkspaceTabs(parseHashRoute('#/workbench'), true, '#/workbench');
    expect(tabsB.map((t) => t.id)).toEqual(['workbench']);

    // 切回 tenant-a 完整还原
    setActiveTenantId('tenant-a');
    expect(loadStudioSettings().exportPrefix).toBe('PLANT_A');
    expect(loadWorkbenchDraft('TASK-1', localStore)?.selectedRollId).toBe('ROLL-A');
    const tabsA = loadInitialWorkspaceTabs(parseHashRoute('#/workbench'), true, '#/workbench');
    expect(tabsA.map((t) => t.id)).toEqual(['workbench', 'inventory']);
  });

  it('覆盖注册、切换、新建工作区、邀请签发/预览/接受及登出清理完整客户端契约', async () => {
    const calls: Array<{ url: string; method?: string; body?: any; tenantHeader?: string | null }> = [];
    const mockFetch = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const headers = new Headers(init?.headers);
      const parsedBody = init?.body ? JSON.parse(String(init.body)) : undefined;
      calls.push({
        url,
        method: init?.method || 'GET',
        body: parsedBody,
        tenantHeader: headers.get('X-Tenant-Id')
      });

      if (url === '/api/v2/auth/register') {
        return new Response(
          JSON.stringify({
            token: 'reg-jwt',
            refreshToken: 'reg-refresh',
            username: 'boss',
            displayName: '李厂长',
            role: 'ADMIN',
            tenantId: 'shenghua-plant',
            tenantName: '盛华布艺一厂',
            tenants: [{ id: 'shenghua-plant', name: '盛华布艺一厂', role: 'ADMIN', industryPackId: 'curtain', planTier: 'FREE' }]
          }),
          { status: 200 }
        );
      }
      if (url === '/api/v2/tenants' && init?.method === 'POST') {
        return new Response(
          JSON.stringify({
            tenant: { id: 'board-plant-2', name: '二号板材厂', role: 'ADMIN', industryPackId: 'board', planTier: 'PRO' },
            login: {
              token: 'new-tenant-jwt',
              refreshToken: 'new-tenant-refresh',
              username: 'boss',
              displayName: '李厂长',
              role: 'ADMIN',
              tenantId: 'board-plant-2',
              tenantName: '二号板材厂'
            }
          }),
          { status: 200 }
        );
      }
      if (url === '/api/v2/tenants/mine') {
        return new Response(
          JSON.stringify([
            { id: 'shenghua-plant', name: '盛华布艺一厂', role: 'ADMIN', industryPackId: 'curtain', planTier: 'FREE' },
            { id: 'board-plant-2', name: '二号板材厂', role: 'ADMIN', industryPackId: 'board', planTier: 'PRO' }
          ]),
          { status: 200 }
        );
      }
      if (url === '/api/v2/auth/switch-tenant') {
        return new Response(
          JSON.stringify({
            token: 'switched-jwt',
            refreshToken: 'switched-refresh',
            username: 'boss',
            displayName: '李厂长',
            role: 'ADMIN',
            tenantId: 'shenghua-plant',
            tenantName: '盛华布艺一厂'
          }),
          { status: 200 }
        );
      }
      if (url === '/api/v2/tenants/invites') {
        return new Response(
          JSON.stringify({
            inviteCode: 'INV-2026-XYZ',
            tenantId: 'shenghua-plant',
            role: 'PLANNER',
            expiresAt: '2026-12-10T00:00:00Z',
            invitePath: '#/login?invite=INV-2026-XYZ'
          }),
          { status: 200 }
        );
      }
      if (url === '/api/v2/auth/invites/INV-2026-XYZ') {
        return new Response(
          JSON.stringify({
            inviteCode: 'INV-2026-XYZ',
            tenantId: 'shenghua-plant',
            tenantName: '盛华布艺一厂',
            role: 'PLANNER',
            expiresAt: '2026-12-10T00:00:00Z',
            valid: true
          }),
          { status: 200 }
        );
      }
      if (url === '/api/v2/auth/invites/INV-2026-XYZ/accept') {
        return new Response(
          JSON.stringify({
            token: 'invited-user-jwt',
            refreshToken: 'invited-user-refresh',
            username: 'zhang_planner',
            displayName: '张工',
            role: 'PLANNER',
            tenantId: 'shenghua-plant',
            tenantName: '盛华布艺一厂'
          }),
          { status: 200 }
        );
      }
      if (url === '/api/v2/auth/me') {
        return new Response(
          JSON.stringify({
            enabled: true,
            authenticated: true,
            username: 'zhang_planner',
            displayName: '张工',
            role: 'PLANNER',
            roles: ['PLANNER'],
            tenantId: 'shenghua-plant',
            tenantName: '盛华布艺一厂',
            tenants: [{ id: 'shenghua-plant', name: '盛华布艺一厂', role: 'PLANNER', planTier: 'PRO' }]
          }),
          { status: 200 }
        );
      }
      return new Response(JSON.stringify({ revoked: true }), { status: 200 });
    });

    const reg = await registerTenantWorkspace(
      {
        tenantName: '盛华布艺一厂',
        industryPackId: 'curtain',
        username: 'boss',
        displayName: '李厂长',
        password: 'password123'
      },
      mockFetch as any
    );
    expect(reg.tenantId).toBe('shenghua-plant');
    expect(getActiveTenantId()).toBe('shenghua-plant');
    expect(localStore.getItem(AUTH_TOKEN_STORAGE_KEY)).toBe('reg-jwt');
    expect(localStore.getItem(AUTH_REFRESH_TOKEN_STORAGE_KEY)).toBe('reg-refresh');

    const created = await createTenantWorkspace(
      { name: '二号板材厂', industryPackId: 'board' },
      mockFetch as any
    );
    expect(created.tenant.id).toBe('board-plant-2');
    expect(getActiveTenantId()).toBe('board-plant-2');

    const mine = await fetchMyTenants(mockFetch as any);
    expect(mine).toHaveLength(2);

    const switched = await switchTenantWorkspace('shenghua-plant', mockFetch as any);
    expect(switched.tenantId).toBe('shenghua-plant');
    expect(getActiveTenantId()).toBe('shenghua-plant');

    const inv = await createTenantInvite(
      { role: 'PLANNER', emailHint: 'zhang@factory.cn', ttlHours: 72 },
      mockFetch as any
    );
    expect(inv.inviteCode).toBe('INV-2026-XYZ');

    expect(parseHashRoute('#/login?invite=INV-2026-XYZ').inviteQuery).toBe('INV-2026-XYZ');

    const preview = await fetchInvitePreview('INV-2026-XYZ', mockFetch as any);
    expect(preview.valid).toBe(true);
    expect(preview.tenantName).toBe('盛华布艺一厂');

    const accepted = await acceptTenantInvite(
      'INV-2026-XYZ',
      { username: 'zhang_planner', displayName: '张工', password: 'password123' },
      mockFetch as any
    );
    expect(accepted.username).toBe('zhang_planner');
    expect(accepted.tenantId).toBe('shenghua-plant');

    const me = await fetchAuthMe(mockFetch as any);
    expect(me.tenantId).toBe('shenghua-plant');
    expect(me.tenantName).toBe('盛华布艺一厂');
    expect(me.tenants).toHaveLength(1);

    await logoutServer(mockFetch as any);
    expect(getAuthToken()).toBeNull();
    expect(getRefreshToken()).toBeNull();
    expect(getActiveTenantId()).toBe(DEFAULT_TENANT_ID);

    // 直接调用 refreshAuthSession 验证请求路径
    setRefreshToken('r-standalone');
    const refreshed = await refreshAuthSession((async () =>
      new Response(
        JSON.stringify({
          token: 'r-jwt-new',
          refreshToken: 'r-rot-2',
          username: 'boss',
          displayName: '李厂长',
          role: 'ADMIN',
          tenantId: 'default'
        }),
        { status: 200 }
      )) as any);
    expect(refreshed?.token).toBe('r-jwt-new');
    expect(getRefreshToken()).toBe('r-rot-2');
    expect(calls.some((c) => c.url === '/api/v2/tenants/mine' && c.tenantHeader === 'board-plant-2')).toBe(
      true
    );
  });
});
