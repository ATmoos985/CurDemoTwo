import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

type EffectEntry = {
  deps: unknown[] | undefined;
  create: () => void | (() => void);
  cleanup?: (() => void) | void;
};

const hookCtx = {
  states: [] as unknown[],
  refs: [] as { current: unknown }[],
  memos: [] as { value: unknown; deps: unknown[] | undefined }[],
  callbacks: [] as { fn: unknown; deps: unknown[] | undefined }[],
  effects: [] as EffectEntry[],
  stateCursor: 0,
  refCursor: 0,
  memoCursor: 0,
  cbCursor: 0,
  effectCursor: 0,
  renderFn: null as null | (() => unknown),
  latestResult: undefined as unknown,
  pendingEffects: [] as number[],
  renderScheduled: false,
  mounted: false
};

function depsChanged(prev: unknown[] | undefined, next: unknown[] | undefined): boolean {
  if (!prev || !next) return true;
  if (prev.length !== next.length) return true;
  for (let i = 0; i < prev.length; i++) {
    if (!Object.is(prev[i], next[i])) return true;
  }
  return false;
}

function runRender() {
  if (!hookCtx.renderFn) return;
  hookCtx.stateCursor = 0;
  hookCtx.refCursor = 0;
  hookCtx.memoCursor = 0;
  hookCtx.cbCursor = 0;
  hookCtx.effectCursor = 0;
  hookCtx.pendingEffects = [];
  hookCtx.latestResult = hookCtx.renderFn();
  for (const idx of hookCtx.pendingEffects) {
    const eff = hookCtx.effects[idx];
    if (typeof eff.cleanup === 'function') {
      eff.cleanup();
    }
    eff.cleanup = eff.create();
  }
}

function scheduleRerender() {
  if (!hookCtx.mounted || hookCtx.renderScheduled) return;
  hookCtx.renderScheduled = true;
  queueMicrotask(() => {
    hookCtx.renderScheduled = false;
    if (hookCtx.mounted) {
      runRender();
    }
  });
}

vi.mock('react', () => {
  const reactApi = {
    Component: class Component<P = unknown, S = unknown> {
      props: P;
      state!: S;
      constructor(props: P) {
        this.props = props;
      }
    },
    Fragment: Symbol.for('react.fragment'),
    Suspense: Symbol.for('react.suspense'),
    createElement: (type: unknown, props: Record<string, unknown> | null, ...children: unknown[]) => ({
      type,
      props: { ...(props || {}), children }
    }),
    memo: <T,>(c: T) => c,
    forwardRef: <T,>(c: T) => c,
    lazy: <T,>(loader: () => Promise<{ default: T }>) => ({ $$lazy: true, loader }),
    createContext: <T,>(defaultValue: T) => ({ Provider: Symbol.for('react.provider'), _currentValue: defaultValue }),
    useContext: <T,>(ctx: { _currentValue: T }) => ctx._currentValue,
    useId: () => 'm6-test-id',
    useState: <T,>(initial: T | (() => T)) => {
      const idx = hookCtx.stateCursor++;
      if (!(idx in hookCtx.states)) {
        hookCtx.states[idx] = typeof initial === 'function' ? (initial as () => T)() : initial;
      }
      const setState = (updater: T | ((prev: T) => T)) => {
        const prev = hookCtx.states[idx] as T;
        const next = typeof updater === 'function' ? (updater as (p: T) => T)(prev) : updater;
        if (!Object.is(prev, next)) {
          hookCtx.states[idx] = next;
          scheduleRerender();
        }
      };
      return [hookCtx.states[idx] as T, setState] as const;
    },
    useRef: <T,>(initial: T) => {
      const idx = hookCtx.refCursor++;
      if (!(idx in hookCtx.refs)) {
        hookCtx.refs[idx] = { current: initial };
      }
      return hookCtx.refs[idx] as { current: T };
    },
    useMemo: <T,>(factory: () => T, deps?: unknown[]) => {
      const idx = hookCtx.memoCursor++;
      const prev = hookCtx.memos[idx];
      if (!prev || depsChanged(prev.deps, deps)) {
        hookCtx.memos[idx] = { value: factory(), deps };
      }
      return hookCtx.memos[idx].value as T;
    },
    useCallback: <T extends Function>(fn: T, deps?: unknown[]) => {
      const idx = hookCtx.cbCursor++;
      const prev = hookCtx.callbacks[idx];
      if (!prev || depsChanged(prev.deps, deps)) {
        hookCtx.callbacks[idx] = { fn, deps };
      }
      return hookCtx.callbacks[idx].fn as T;
    },
    useEffect: (create: () => void | (() => void), deps?: unknown[]) => {
      const idx = hookCtx.effectCursor++;
      const prev = hookCtx.effects[idx];
      if (!prev || depsChanged(prev.deps, deps)) {
        hookCtx.effects[idx] = {
          deps,
          create,
          cleanup: prev?.cleanup
        };
        hookCtx.pendingEffects.push(idx);
      }
    },
    useSyncExternalStore: <T,>(_subscribe: (cb: () => void) => () => void, getSnapshot: () => T) => getSnapshot()
  };
  return { ...reactApi, default: reactApi };
});

vi.mock('../store/selectors', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../store/selectors')>();
  return {
    ...actual,
    useStudioSettings: () => actual.getStudioStoreState().settings,
    useStudioSettingsStore: () => ({
      settings: actual.getStudioStoreState().settings,
      updateStudioSettings: actual.getStudioStoreState().updateStudioSettings
    })
  };
});

import {
  CONSTRAINT_PACKS,
  getConstraintPackDescriptors,
  resetConstraintPackCatalog,
  syncConstraintPackCatalog
} from '../lib/domain/industry-profiles.js';
import { dropWrite, idempotentPost, pendingWrite, retryWrite } from '../lib/core/util.js';
import {
  getStudioStoreState,
  resetTenantRuntimeState
} from '../store/selectors';
import {
  ACTIVE_TENANT_STORAGE_KEY,
  DEFAULT_TENANT_ID,
  LOCAL_FALLBACK_SESSION,
  setActiveAuthUsername,
  setActiveTenantId,
  type AuthSession
} from '../utils/authClient';
import {
  WORKSPACE_TABS_STORAGE_KEY,
  loadInitialWorkspaceTabs,
  saveWorkspaceTabs,
  type WorkspaceTabItem
} from '../utils/workspaceTabs';
import { parseHashRoute } from '../utils/routeUtils';
import { useAppShellSession } from '../components/useAppShellSession';
import { WorkspaceSwitcher } from '../components/WorkspaceSwitcher';
import { SettingsModal } from '../components/SettingsModal';
import { InspectionPage } from '../pages/InspectionPage';
import { ResultsCenterPage } from '../pages/ResultsCenterPage';
import { AppRouteStage } from '../pages/AppRouteStage';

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

function mountComponent<T>(render: () => T) {
  hookCtx.states = [];
  hookCtx.refs = [];
  hookCtx.memos = [];
  hookCtx.callbacks = [];
  hookCtx.effects = [];
  hookCtx.mounted = true;
  hookCtx.renderFn = render;
  runRender();
  return {
    rerender(nextRender: () => T) {
      hookCtx.renderFn = nextRender;
      runRender();
    },
    result: () => hookCtx.latestResult as T,
    unmount() {
      for (const eff of hookCtx.effects) {
        if (typeof eff.cleanup === 'function') eff.cleanup();
      }
      hookCtx.mounted = false;
      hookCtx.renderFn = null;
    }
  };
}

async function flushMicrotasks(ticks = 6) {
  for (let i = 0; i < ticks; i++) {
    await new Promise((r) => setTimeout(r, 0));
  }
}

describe('M6 多租户状态隔离、外壳竞态与页面生命周期回归测试', () => {
  let localStore: Storage;
  let sessionStore: Storage;

  beforeEach(() => {
    localStore = createMemoryStorage();
    sessionStore = createMemoryStorage();
    vi.stubGlobal('localStorage', localStore);
    vi.stubGlobal('sessionStorage', sessionStore);
    vi.stubGlobal('location', {
      hash: '#/workbench',
      origin: 'http://localhost:8080',
      replace: vi.fn((next: string) => {
        (globalThis.location as any).hash = next;
      })
    });
    vi.stubGlobal('document', {
      hidden: false,
      documentElement: { dataset: {} as Record<string, string>, style: { setProperty: vi.fn(), removeProperty: vi.fn() } },
      getElementById: () => null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn()
    });
    vi.stubGlobal('window', {
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      setTimeout: globalThis.setTimeout.bind(globalThis),
      clearTimeout: globalThis.clearTimeout.bind(globalThis),
      setInterval: globalThis.setInterval.bind(globalThis),
      clearInterval: globalThis.clearInterval.bind(globalThis),
      location: globalThis.location
    });
    setActiveAuthUsername(null);
    setActiveTenantId(DEFAULT_TENANT_ID);
    resetTenantRuntimeState();
    resetConstraintPackCatalog();
  });

  afterEach(() => {
    for (const eff of hookCtx.effects) {
      if (typeof eff.cleanup === 'function') {
        eff.cleanup();
      }
    }
    hookCtx.mounted = false;
    hookCtx.renderFn = null;
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('FE-B1: resetTenantRuntimeState 与 resetConstraintPackCatalog 彻底清空上一租户运行时业务切片与契约包缓存', () => {
    setActiveTenantId('tenant-alpha');
    const stA = getStudioStoreState();
    stA.setCanvasSpec({
      loadedTaskId: 'TASK-A-99',
      loadedTaskName: '甲厂专单',
      selectedRollId: 'ROLL-A-01'
    });
    stA.setSchemes2D([
      {
        id: 'SCH-A-1',
        title: '甲厂方案',
        strategyId: 'PS_FIXED',
        strategyName: '经向缩长',
        createdAt: '10:00:00',
        canvasMode: 'FREE_CANVAS',
        materialModel: 'MAT-A',
        widthMm: 1600,
        canvasLengthMm: 2000,
        occupiedLengthMm: 1000,
        utilizationPct: 88,
        pieceAreaM2: 1.4,
        placedCount: 2,
        requestedCount: 2,
        complete: true,
        demands: [],
        request: {},
        result: { layout: { placements: [], cuts: [], leftovers: [] } }
      }
    ]);
    stA.setSlitSpec({
      slitLoadedTaskId: 'SLIT-A-88',
      slitLoadedTaskName: '甲厂分条'
    });
    stA.addCustomCluster({
      id: 'CUSTOM-A',
      name: '甲厂私有模板',
      code: 'CUST-A',
      category: 'CURTAIN_2D',
      dimension: '2D',
      description: '',
      defaultWidthMm: 1600,
      defaultLengthMm: 2000,
      materialModel: 'MAT-A',
      availableSizes: ['标准'],
      defaultSizeCounts: { 标准: 1 },
      custom: true,
      pieces: [{ name: '主片', quantityPerUnit: 1, grainRule: 'STRICT_0', sizes: { 标准: { w: 500, h: 800 } } }]
    });
    syncConstraintPackCatalog([
      {
        packId: 'tenant-alpha-pack',
        name: '甲厂定制包',
        description: 'custom',
        supportedModes: ['CONTOUR'],
        pack: { ...CONSTRAINT_PACKS.curtain, packId: 'tenant-alpha-pack', name: '甲厂定制包' },
        builtIn: false
      }
    ]);
    expect(getConstraintPackDescriptors()).toHaveLength(1);

    // 切换到租户 Beta 并重置
    setActiveTenantId('tenant-beta');
    resetTenantRuntimeState();
    resetConstraintPackCatalog();

    const stB = getStudioStoreState();
    expect(stB.loadedTaskId).toBeNull();
    expect(stB.loadedTaskName).toBeNull();
    expect(stB.schemes2D).toEqual([]);
    expect(stB.activeSchemeId2D).toBeNull();
    expect(stB.slitLoadedTaskId).toBeNull();
    expect(stB.slitSchemes).toEqual([]);
    expect(stB.activeSlitSchemeId).toBeNull();
    expect(stB.clusters.some((c) => c.id === 'CUSTOM-A')).toBe(false);
    expect(getConstraintPackDescriptors()).toHaveLength(4);
  });

  it('FE-B1: util.js cutplan.app.pending.* 按租户严格隔离，default 兼容无前缀且独立于 authClient', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new TypeError('offline');
      })
    );

    // 1. default 租户保持无前缀键名
    localStore.removeItem(ACTIVE_TENANT_STORAGE_KEY);
    await expect(idempotentPost('confirm', '/api/v2/schemes/confirm', { v: 1 })).rejects.toThrow();
    expect(localStore.getItem('cutplan.app.pending.confirm')).toBeTruthy();
    expect(pendingWrite('confirm')?.body).toEqual({ v: 1 });

    // 2. 切至 tenant-a 独立隔离，互不串扰
    localStore.setItem(ACTIVE_TENANT_STORAGE_KEY, 'tenant-a');
    expect(pendingWrite('confirm')).toBeNull();
    await expect(idempotentPost('confirm', '/api/v2/schemes/confirm', { v: 2 })).rejects.toThrow();
    expect(localStore.getItem('tenant-a:cutplan.app.pending.confirm')).toBeTruthy();
    expect(pendingWrite('confirm')?.body).toEqual({ v: 2 });

    // 3. 切至 tenant-b 看不到 tenant-a 的待重试队列
    localStore.setItem(ACTIVE_TENANT_STORAGE_KEY, 'tenant-b');
    expect(pendingWrite('confirm')).toBeNull();
    expect(await retryWrite('confirm')).toBeNull();

    // 4. 非法租户 ID 安全回退到 default
    localStore.setItem(ACTIVE_TENANT_STORAGE_KEY, '../evil');
    expect(pendingWrite('confirm')?.body).toEqual({ v: 1 });
    dropWrite('confirm');
    expect(localStore.getItem('cutplan.app.pending.confirm')).toBeNull();
    expect(localStore.getItem('tenant-a:cutplan.app.pending.confirm')).toBeTruthy();
  });

  it('FE-B1 + FE-B2: useAppShellSession 首屏还原非默认租户标签页、守卫并发 authSeqRef 并同步清空状态', async () => {
    // 预先在 sessionStorage 为 plant-alpha 存好持久化工作页签
    setActiveTenantId('plant-alpha');
    saveWorkspaceTabs([
      { id: 'workbench', label: '搭切工作台', href: '#/workbench', pinned: true },
      { id: 'results', label: '方案与工单', href: '#/results' },
      { id: 'inventory', label: '卷料台账', href: '#/inventory' }
    ]);
    setActiveTenantId('default');

    let meCallCount = 0;
    const deferredRefresh: { resolve?: (res: Response) => void } = {};
    vi.stubGlobal(
      'fetch',
      vi.fn((input: RequestInfo | URL) => {
        const url = String(input);
        if (url === '/api/v2/auth/me') {
          meCallCount += 1;
          if (meCallCount === 1) {
            return Promise.resolve(
              new Response(
                JSON.stringify({
                  enabled: true,
                  authenticated: true,
                  username: 'alice',
                  displayName: 'Alice',
                  role: 'ADMIN',
                  roles: ['ADMIN'],
                  tenantId: 'plant-alpha',
                  tenantName: '华东一厂'
                }),
                { status: 200 }
              )
            );
          }
          return new Promise<Response>((resolve) => {
            deferredRefresh.resolve = resolve;
          });
        }
        return Promise.resolve(new Response(JSON.stringify({ status: 'UP', engines: [] }), { status: 200 }));
      })
    );

    const setSettingsOpen = vi.fn();
    const setProfileOpen = vi.fn();
    const setSettingsMounted = vi.fn();
    const setExpandedCats = vi.fn();
    const updateStudioSettings = vi.fn();
    let latestTabs: WorkspaceTabItem[] = [];
    const setWorkspaceTabs = vi.fn((updater: WorkspaceTabItem[] | ((prev: WorkspaceTabItem[]) => WorkspaceTabItem[])) => {
      latestTabs = typeof updater === 'function' ? updater(latestTabs) : updater;
    });

    const route = parseHashRoute('#/workbench');
    const mounted = mountComponent(() =>
      useAppShellSession({
        route,
        lastContentRoute: route,
        isSettingsLikePage: (p) => p === 'settings',
        updateStudioSettings,
        setSettingsOpen,
        setProfileOpen,
        setSettingsMounted,
        setExpandedCats,
        setWorkspaceTabs
      })
    );

    await flushMicrotasks();
    // FE-B2: 首屏 fetchAuthMe 返回 plant-alpha 后必须恢复 plant-alpha 的标签页
    expect(mounted.result().authLoaded).toBe(true);
    expect(mounted.result().auth.tenantId).toBe('plant-alpha');
    expect(latestTabs.map((t) => t.id)).toEqual(['workbench', 'results', 'inventory']);

    // 在内存中写入租户 A 的业务状态与契约包缓存
    getStudioStoreState().setCanvasSpec({ loadedTaskId: 'TASK-ALPHA-1' });
    syncConstraintPackCatalog([
      {
        packId: 'alpha-only',
        name: 'Alpha Pack',
        description: '',
        supportedModes: ['CONTOUR'],
        pack: { ...CONSTRAINT_PACKS.curtain, packId: 'alpha-only' },
        builtIn: false
      }
    ]);

    // 发起慢速 handleRefreshAuth，期间切到 plant-beta，再让旧 fetchAuthMe 返回
    const refreshPromise = mounted.result().handleRefreshAuth();
    const reloadBeforeSwitch = mounted.result().authReloadKey;
    const sessionBeta: AuthSession = {
      ...LOCAL_FALLBACK_SESSION,
      enabled: true,
      authenticated: true,
      username: 'alice',
      displayName: 'Alice',
      tenantId: 'plant-beta',
      tenantName: '板材二厂'
    };
    mounted.result().handleTenantSwitched(sessionBeta, { tenantId: 'plant-beta', tenantName: '板材二厂' });
    await flushMicrotasks();

    // 迟到的旧 refreshAuth 返回 plant-alpha，必须被 authSeqRef 丢弃
    deferredRefresh.resolve?.(
      new Response(
        JSON.stringify({
          enabled: true,
          authenticated: true,
          username: 'alice',
          displayName: 'Alice',
          role: 'ADMIN',
          tenantId: 'plant-alpha',
          tenantName: '华东一厂'
        }),
        { status: 200 }
      )
    );
    await refreshPromise;
    await flushMicrotasks();

    expect(mounted.result().auth.tenantId).toBe('plant-beta');
    expect(mounted.result().authReloadKey).toBe(reloadBeforeSwitch + 1);
    expect(getStudioStoreState().loadedTaskId).toBeNull();
    expect(getConstraintPackDescriptors()).toHaveLength(4);
    expect(setSettingsMounted).toHaveBeenCalledWith(false);

    // 登出后同步重置状态与 settingsMounted
    await mounted.result().handleLogout();
    await flushMicrotasks();
    expect(mounted.result().auth.authenticated).toBe(false);
    expect(mounted.result().auth.tenantId).toBe('default');
    expect(mounted.result().authReloadKey).toBe(reloadBeforeSwitch + 2);
    expect(setSettingsMounted).toHaveBeenCalledTimes(2);
    expect(sessionStore.getItem(`plant-alpha:${WORKSPACE_TABS_STORAGE_KEY}`)).toBeTruthy();

    mounted.unmount();
  });

  it('FE-B1/P2: 冷启动缓存为 plant-alpha 但 fetchAuthMe 回落至 default 时必须重置 Store 业务切片', async () => {
    setActiveTenantId('plant-alpha');
    getStudioStoreState().addCustomCluster({
      id: 'ALPHA-COLD-BOOT-CLUSTER',
      name: '甲厂遗留自定义模板',
      code: 'ALPHA-LEGACY',
      category: 'CURTAIN_2D',
      dimension: '2D',
      description: '',
      defaultWidthMm: 1600,
      defaultLengthMm: 2000,
      materialModel: 'MAT-ALPHA',
      availableSizes: ['标准'],
      defaultSizeCounts: { 标准: 1 },
      custom: true,
      pieces: [{ name: '主片', quantityPerUnit: 1, grainRule: 'STRICT_0', sizes: { 标准: { w: 500, h: 800 } } }]
    });
    expect(getStudioStoreState().clusters.some((c) => c.id === 'ALPHA-COLD-BOOT-CLUSTER')).toBe(true);

    vi.stubGlobal(
      'fetch',
      vi.fn((input: RequestInfo | URL) => {
        const url = String(input);
        if (url === '/api/v2/auth/me') {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                enabled: false,
                authenticated: false,
                username: 'LOCAL',
                displayName: '本机免登',
                role: 'ADMIN',
                tenantId: 'default'
              }),
              { status: 200 }
            )
          );
        }
        return Promise.resolve(new Response(JSON.stringify({ status: 'UP', engines: [] }), { status: 200 }));
      })
    );

    const route = parseHashRoute('#/workbench');
    const mounted = mountComponent(() =>
      useAppShellSession({
        route,
        lastContentRoute: route,
        isSettingsLikePage: (p) => p === 'settings',
        updateStudioSettings: vi.fn(),
        setSettingsOpen: vi.fn(),
        setProfileOpen: vi.fn(),
        setSettingsMounted: vi.fn(),
        setExpandedCats: vi.fn(),
        setWorkspaceTabs: vi.fn()
      })
    );

    await flushMicrotasks();
    expect(mounted.result().authLoaded).toBe(true);
    expect(mounted.result().auth.tenantId).toBe('default');
    expect(getStudioStoreState().clusters.some((c) => c.id === 'ALPHA-COLD-BOOT-CLUSTER')).toBe(false);

    mounted.unmount();
  });

  it('FE-B2: WorkspaceSwitcher 组件卸载后完成异步切租户不触发回调', async () => {
    let resolveSwitch: ((res: Response) => void) | undefined;
    vi.stubGlobal(
      'fetch',
      vi.fn(
        () =>
          new Promise<Response>((resolve) => {
            resolveSwitch = resolve;
          })
      )
    );

    const onTenantSwitched = vi.fn();
    const auth: AuthSession = {
      enabled: true,
      authenticated: true,
      username: 'admin',
      displayName: 'Admin',
      role: 'ADMIN',
      roles: ['ADMIN'],
      tenantId: 'plant-a',
      tenantName: 'A厂',
      tenants: [
        { id: 'plant-a', name: 'A厂', role: 'ADMIN' },
        { id: 'plant-b', name: 'B厂', role: 'ADMIN' }
      ]
    };

    const mounted = mountComponent(() =>
      WorkspaceSwitcher({ auth, defaultOpen: true, onTenantSwitched })
    );

    // 找到租户 B 按钮并触发点击
    const tree = mounted.result() as any;
    const findOptionB = (node: any): any => {
      if (!node || typeof node !== 'object') return null;
      if (node.props?.['data-testid'] === 'workspace-option-plant-b') return node;
      const children = Array.isArray(node.props?.children) ? node.props.children : [node.props?.children];
      for (const ch of children) {
        if (Array.isArray(ch)) {
          for (const sub of ch) {
            const hit = findOptionB(sub);
            if (hit) return hit;
          }
        } else {
          const hit = findOptionB(ch);
          if (hit) return hit;
        }
      }
      return null;
    };
    const optionB = findOptionB(tree);
    expect(optionB).toBeTruthy();

    const clickPromise = optionB.props.onClick();
    // 请求未完成前卸载组件
    mounted.unmount();
    resolveSwitch?.(
      new Response(
        JSON.stringify({
          token: 'tok-b',
          username: 'admin',
          displayName: 'Admin',
          role: 'ADMIN',
          tenantId: 'plant-b',
          tenantName: 'B厂'
        }),
        { status: 200 }
      )
    );
    await clickPromise;
    expect(onTenantSwitched).not.toHaveBeenCalled();
  });

  it('FE-B6(part2): InspectionPage 全局监听器仅在挂载时绑定 1 次，pos/pending 高频变更零拆装', async () => {
    const docAdd = vi.fn();
    const docRemove = vi.fn();
    const winAdd = vi.fn();
    const winRemove = vi.fn();
    vi.stubGlobal('document', {
      hidden: false,
      documentElement: { dataset: {} },
      getElementById: () => null,
      addEventListener: docAdd,
      removeEventListener: docRemove
    });
    vi.stubGlobal('window', {
      addEventListener: winAdd,
      removeEventListener: winRemove,
      setTimeout: globalThis.setTimeout.bind(globalThis),
      clearTimeout: globalThis.clearTimeout.bind(globalThis),
      setInterval: globalThis.setInterval.bind(globalThis),
      clearInterval: globalThis.clearInterval.bind(globalThis),
      dispatchEvent: vi.fn(),
      location: globalThis.location
    });
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (String(url).includes('/api/v2/rolls/R-1')) {
          return new Response(
            JSON.stringify({ rollId: 'R-1', width: 2000, totalLength: 50000, usedLength: 0, defects: [] }),
            { status: 200 }
          );
        }
        return new Response(JSON.stringify([]), { status: 200 });
      })
    );

    const mounted = mountComponent(() => InspectionPage({ params: ['R-1'] }));
    await flushMicrotasks();

    const initialDocAdds = docAdd.mock.calls.filter(
      (c) => c[0] === 'visibilitychange' || c[0] === 'keydown'
    ).length;
    const initialWinAdds = winAdd.mock.calls.filter((c) => c[0] === 'cutplan:inspection-saved').length;
    expect(initialDocAdds).toBe(2);
    expect(initialWinAdds).toBe(1);

    // 模拟 10Hz 跑布期间 pos 多次变化引发重渲染
    for (let i = 1; i <= 5; i++) {
      const ws = (function findWs(node: any): any {
        if (!node || typeof node !== 'object') return null;
        if (typeof node.props?.onUpdatePos === 'function') return node;
        const ch = node.props?.children;
        const list = Array.isArray(ch) ? ch.flat() : [ch];
        for (const item of list) {
          const hit = findWs(item);
          if (hit) return hit;
        }
        return null;
      })(mounted.result());
      ws?.props?.onUpdatePos(i * 100);
      await flushMicrotasks(2);
    }

    expect(
      docAdd.mock.calls.filter((c) => c[0] === 'visibilitychange' || c[0] === 'keydown').length
    ).toBe(2);
    expect(docRemove.mock.calls.length).toBe(0);
    expect(winAdd.mock.calls.filter((c) => c[0] === 'cutplan:inspection-saved').length).toBe(1);
    expect(winRemove.mock.calls.length).toBe(0);

    // 验证 Ctrl+Z 快捷键通过 stateRef.current 读取最新历史并撤销未保存疵点（零依赖重绑）
    const keydownHandler = docAdd.mock.calls.find((c) => c[0] === 'keydown')?.[1] as
      | ((e: any) => void)
      | undefined;
    expect(typeof keydownHandler).toBe('function');
    const findWs = (node: any): any => {
      if (!node || typeof node !== 'object') return null;
      if (typeof node.props?.onCanvasDefectDraw === 'function') return node;
      const ch = node.props?.children;
      const list = Array.isArray(ch) ? ch.flat() : [ch];
      for (const item of list) {
        const hit = findWs(item);
        if (hit) return hit;
      }
      return null;
    };
    const wsBeforeDraw = findWs(mounted.result());
    wsBeforeDraw?.props?.onCanvasDefectDraw({ u: 100, v: 200, du: 40, dv: 40 });
    await flushMicrotasks(2);
    expect(findWs(mounted.result())?.props?.pending).toHaveLength(1);

    keydownHandler?.({
      ctrlKey: true,
      metaKey: false,
      key: 'z',
      code: 'KeyZ',
      target: null,
      preventDefault: vi.fn()
    });
    await flushMicrotasks(2);
    expect(findWs(mounted.result())?.props?.pending).toHaveLength(0);

    mounted.unmount();
    expect(
      docRemove.mock.calls.filter((c) => c[0] === 'visibilitychange' || c[0] === 'keydown').length
    ).toBe(2);
    expect(winRemove.mock.calls.filter((c) => c[0] === 'cutplan:inspection-saved').length).toBe(1);
  });

  it('FE-B7(part2): SettingsModal 关闭或重开时通过 packSeqRef 忽略过期契约包同步响应', async () => {
    const packResolvers: Array<(res: Response) => void> = [];
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => {
        if (String(url).includes('/api/v2/nesting/constraint-packs')) {
          return new Promise<Response>((resolve) => {
            packResolvers.push(resolve);
          });
        }
        return Promise.resolve(new Response(JSON.stringify({ status: 'UP', engines: [] }), { status: 200 }));
      })
    );

    const mounted = mountComponent(() =>
      SettingsModal({
        open: true,
        initialTab: 'craft',
        auth: LOCAL_FALLBACK_SESSION,
        onClose: vi.fn()
      })
    );

    // 第一次打开已进入 loading，立即关闭再重新打开
    expect(packResolvers).toHaveLength(1);
    mounted.rerender(() =>
      SettingsModal({
        open: false,
        initialTab: 'craft',
        auth: LOCAL_FALLBACK_SESSION,
        onClose: vi.fn()
      })
    );
    mounted.rerender(() =>
      SettingsModal({
        open: true,
        initialTab: 'craft',
        auth: LOCAL_FALLBACK_SESSION,
        onClose: vi.fn()
      })
    );
    expect(packResolvers).toHaveLength(2);

    // 第二次请求先返回 server
    packResolvers[1](
      new Response(
        JSON.stringify([
          { packId: 'curtain', name: '窗帘', pack: CONSTRAINT_PACKS.curtain, builtIn: true }
        ]),
        { status: 200 }
      )
    );
    await flushMicrotasks();

    // 第一次请求后返回 fallback(空数组) —— 必须被忽略，保持 'server'
    packResolvers[0](new Response(JSON.stringify([]), { status: 200 }));
    await flushMicrotasks();

    const findCraftTab = (node: any): any => {
      if (!node || typeof node !== 'object') return null;
      if (node.props && 'packCatalogSource' in node.props) return node;
      const ch = node.props?.children;
      const list = Array.isArray(ch) ? ch.flat() : [ch];
      for (const item of list) {
        const hit = findCraftTab(item);
        if (hit) return hit;
      }
      return null;
    };
    const craftProps = findCraftTab(mounted.result())?.props;
    expect(craftProps?.packCatalogSource).toBe('server');

    mounted.unmount();
  });

  it('FE-B7(part3) + FE-P4(part2): ResultsCenterPage 切换 schemeId 不重发全量请求，切换 taskIdQuery 取消并丢弃慢响应', async () => {
    interface PendingFetch {
      url: string;
      signal?: AbortSignal;
      resolve: (res: Response) => void;
    }
    const pendingFetches: PendingFetch[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn((url: RequestInfo | URL, init?: RequestInit) => {
        return new Promise<Response>((resolve) => {
          pendingFetches.push({
            url: String(url),
            signal: init?.signal ?? undefined,
            resolve
          });
        });
      })
    );

    const mounted = mountComponent(() =>
      ResultsCenterPage({ schemeId: 'SCH-1', taskIdQuery: 'TASK-1', auth: LOCAL_FALLBACK_SESSION })
    );
    expect(pendingFetches).toHaveLength(3);
    expect(pendingFetches[0].url).toBe('/api/v2/schemes?taskId=TASK-1');

    // 第 1 批 TASK-1 返回 2 个方案
    pendingFetches[0].resolve(
      new Response(
        JSON.stringify([
          { scheme: { id: 'SCH-1', taskId: 'TASK-1', widthMm: 1600, occupiedLengthMm: 1000, state: 'READY_TO_CUT' } },
          { scheme: { id: 'SCH-2', taskId: 'TASK-1', widthMm: 1600, occupiedLengthMm: 1200, state: 'READY_TO_CUT' } }
        ]),
        { status: 200 }
      )
    );
    pendingFetches[1].resolve(new Response(JSON.stringify([]), { status: 200 }));
    pendingFetches[2].resolve(new Response(JSON.stringify([]), { status: 200 }));
    await flushMicrotasks();

    // 仅切换 schemeId='SCH-2'，不得新增任何网络请求
    mounted.rerender(() =>
      ResultsCenterPage({ schemeId: 'SCH-2', taskIdQuery: 'TASK-1', auth: LOCAL_FALLBACK_SESSION })
    );
    await flushMicrotasks();
    expect(pendingFetches).toHaveLength(3);

    const findListPane = (node: any): any => {
      if (!node || typeof node !== 'object') return null;
      if (node.props && 'selectedId' in node.props && 'filteredEntries' in node.props) return node;
      const ch = node.props?.children;
      const list = Array.isArray(ch) ? ch.flat() : [ch];
      for (const item of list) {
        const hit = findListPane(item);
        if (hit) return hit;
      }
      return null;
    };
    expect(findListPane(mounted.result())?.props?.selectedId).toBe('SCH-2');

    // 连续切换 taskIdQuery: TASK-2 (慢) -> TASK-3 (快)
    mounted.rerender(() =>
      ResultsCenterPage({ schemeId: undefined, taskIdQuery: 'TASK-2', auth: LOCAL_FALLBACK_SESSION })
    );
    expect(pendingFetches).toHaveLength(6);
    const task2Schemes = pendingFetches[3];
    expect(task2Schemes.signal?.aborted).toBe(false);

    mounted.rerender(() =>
      ResultsCenterPage({ schemeId: undefined, taskIdQuery: 'TASK-3', auth: LOCAL_FALLBACK_SESSION })
    );
    expect(pendingFetches).toHaveLength(9);
    // 旧请求已被 AbortController 取消
    expect(task2Schemes.signal?.aborted).toBe(true);

    // TASK-3 先返回
    pendingFetches[6].resolve(
      new Response(
        JSON.stringify([
          { scheme: { id: 'SCH-T3', taskId: 'TASK-3', widthMm: 1500, occupiedLengthMm: 900, state: 'COMPLETED' } }
        ]),
        { status: 200 }
      )
    );
    pendingFetches[7].resolve(new Response(JSON.stringify([]), { status: 200 }));
    pendingFetches[8].resolve(new Response(JSON.stringify([]), { status: 200 }));
    await flushMicrotasks();
    expect(findListPane(mounted.result())?.props?.filteredEntries.map((e: any) => e.scheme.id)).toEqual(['SCH-T3']);

    // 迟到的 TASK-2 响应强行 resolve，必须被 loadSeqRef 丢弃
    task2Schemes.resolve(
      new Response(
        JSON.stringify([
          { scheme: { id: 'SCH-T2-STALE', taskId: 'TASK-2', widthMm: 1500, occupiedLengthMm: 900, state: 'COMPLETED' } }
        ]),
        { status: 200 }
      )
    );
    pendingFetches[4].resolve(new Response(JSON.stringify([]), { status: 200 }));
    pendingFetches[5].resolve(new Response(JSON.stringify([]), { status: 200 }));
    await flushMicrotasks();
    expect(findListPane(mounted.result())?.props?.filteredEntries.map((e: any) => e.scheme.id)).toEqual(['SCH-T3']);

    mounted.unmount();
  });

  it('FE-P2: AppRouteStage 对 CuttingWorkbenchPage 采用 React.lazy 拆包，非工作台路由不触发工作台加载', () => {
    const workbenchRoute = parseHashRoute('#/workbench');
    const resultsRoute = parseHashRoute('#/results');

    const wbStage = AppRouteStage({
      effectiveRoute: workbenchRoute,
      auth: LOCAL_FALLBACK_SESSION,
      health: { ok: true },
      isDemoMode: false,
      onRefreshHealth: vi.fn()
    }) as any;

    const findElementByPropOrLazy = (node: any, pred: (n: any) => boolean): any => {
      if (!node || typeof node !== 'object') return null;
      if (pred(node)) return node;
      const ch = node.props?.children;
      const list = Array.isArray(ch) ? ch.flat() : [ch];
      for (const item of list) {
        const hit = findElementByPropOrLazy(item, pred);
        if (hit) return hit;
      }
      return null;
    };

    const lazyWbNode = findElementByPropOrLazy(wbStage, (n) => Boolean(n.type?.$$lazy));
    expect(lazyWbNode).toBeTruthy();
    expect(typeof lazyWbNode.type.loader).toBe('function');

    const resStage = AppRouteStage({
      effectiveRoute: resultsRoute,
      auth: LOCAL_FALLBACK_SESSION,
      health: { ok: true },
      isDemoMode: false,
      onRefreshHealth: vi.fn()
    }) as any;
    const lazyResNode = findElementByPropOrLazy(resStage, (n) => Boolean(n.type?.$$lazy));
    expect(lazyResNode).toBeTruthy();
    expect(lazyResNode.type).not.toBe(lazyWbNode.type);
  });
});
