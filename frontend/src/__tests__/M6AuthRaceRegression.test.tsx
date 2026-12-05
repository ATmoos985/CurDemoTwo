import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

type EffectEntry = {
  deps: unknown[] | undefined;
  create: () => void | (() => void);
  cleanup?: (() => void) | void;
};

const hookCtx = {
  states: [] as unknown[],
  refs: [] as { current: unknown }[],
  effects: [] as EffectEntry[],
  stateCursor: 0,
  refCursor: 0,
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
  hookCtx.effectCursor = 0;
  hookCtx.pendingEffects = [];
  hookCtx.latestResult = hookCtx.renderFn();
  for (const idx of hookCtx.pendingEffects) {
    const eff = hookCtx.effects[idx];
    if (typeof eff.cleanup === 'function') eff.cleanup();
    eff.cleanup = eff.create();
  }
}

function scheduleRerender() {
  if (!hookCtx.mounted || hookCtx.renderScheduled) return;
  hookCtx.renderScheduled = true;
  queueMicrotask(() => {
    hookCtx.renderScheduled = false;
    if (hookCtx.mounted) runRender();
  });
}

vi.mock('react', () => {
  const reactApi = {
    Component: class Component {},
    Fragment: Symbol.for('react.fragment'),
    Suspense: Symbol.for('react.suspense'),
    createElement: (type: unknown, props: Record<string, unknown> | null, ...children: unknown[]) => ({
      type,
      props: { ...(props || {}), children }
    }),
    memo: <T,>(c: T) => c,
    forwardRef: <T,>(c: T) => c,
    lazy: <T,>(loader: () => Promise<{ default: T }>) => ({ $$lazy: true, loader }),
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
    useEffect: (create: () => void | (() => void), deps?: unknown[]) => {
      const idx = hookCtx.effectCursor++;
      const prev = hookCtx.effects[idx];
      if (!prev || depsChanged(prev.deps, deps)) {
        hookCtx.effects[idx] = { deps, create, cleanup: prev?.cleanup };
        hookCtx.pendingEffects.push(idx);
      }
    }
  };
  return { ...reactApi, default: reactApi };
});

import {
  ACTIVE_TENANT_STORAGE_KEY,
  DEFAULT_TENANT_ID,
  LOCAL_FALLBACK_SESSION,
  getActiveAuthUsername,
  getActiveTenantId,
  setActiveAuthUsername,
  setActiveTenantId,
  type AuthSession
} from '../utils/authClient';
import { parseHashRoute } from '../utils/routeUtils';
import { useAppShellSession } from '../components/useAppShellSession';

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

async function flushMicrotasks(ticks = 6) {
  for (let i = 0; i < ticks; i++) {
    await new Promise((r) => setTimeout(r, 0));
  }
}

describe('M6 Auth 并发竞态回归：过期 fetchAuthMe 不得回写全局活动租户或已登出用户名', () => {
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
      replace: vi.fn()
    });
    vi.stubGlobal('document', {
      hidden: false,
      documentElement: { dataset: {}, style: { setProperty: vi.fn(), removeProperty: vi.fn() } },
      getElementById: () => null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn()
    });
    vi.stubGlobal('window', {
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      setTimeout: globalThis.setTimeout.bind(globalThis),
      clearTimeout: globalThis.clearTimeout.bind(globalThis),
      location: globalThis.location
    });
    setActiveAuthUsername(null);
    setActiveTenantId(DEFAULT_TENANT_ID);
  });

  afterEach(() => {
    for (const eff of hookCtx.effects) {
      if (typeof eff.cleanup === 'function') eff.cleanup();
    }
    hookCtx.mounted = false;
    hookCtx.renderFn = null;
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('在 handleRefreshAuth 发起后立即切租户至 plant-beta 或登出，过期 fetchAuthMe 返回 plant-alpha 不得覆盖 getActiveTenantId/localStorage/username', async () => {
    let meCalls = 0;
    const resolvers: Array<(res: Response) => void> = [];
    vi.stubGlobal(
      'fetch',
      vi.fn((input: RequestInfo | URL) => {
        if (String(input) === '/api/v2/auth/me') {
          meCalls += 1;
          if (meCalls === 1) {
            return Promise.resolve(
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
          }
          return new Promise<Response>((resolve) => {
            resolvers.push(resolve);
          });
        }
        return Promise.resolve(new Response(JSON.stringify({ status: 'UP', engines: [] }), { status: 200 }));
      })
    );

    const route = parseHashRoute('#/workbench');
    hookCtx.states = [];
    hookCtx.refs = [];
    hookCtx.effects = [];
    hookCtx.mounted = true;
    hookCtx.renderFn = () =>
      useAppShellSession({
        route,
        lastContentRoute: route,
        isSettingsLikePage: () => false,
        updateStudioSettings: vi.fn(),
        setSettingsOpen: vi.fn(),
        setProfileOpen: vi.fn(),
        setSettingsMounted: vi.fn(),
        setExpandedCats: vi.fn(),
        setWorkspaceTabs: vi.fn()
      });
    runRender();

    await flushMicrotasks();
    expect(getActiveTenantId()).toBe('plant-alpha');

    // 1. 发起慢速 refresh，期间切至 plant-beta
    const pRefresh1 = (hookCtx.latestResult as ReturnType<typeof useAppShellSession>).handleRefreshAuth();
    const sessionBeta: AuthSession = {
      ...LOCAL_FALLBACK_SESSION,
      enabled: true,
      authenticated: true,
      username: 'alice',
      displayName: 'Alice',
      tenantId: 'plant-beta',
      tenantName: '板材二厂'
    };
    (hookCtx.latestResult as ReturnType<typeof useAppShellSession>).handleTenantSwitched(sessionBeta, {
      tenantId: 'plant-beta',
      tenantName: '板材二厂'
    });
    await flushMicrotasks();
    expect(getActiveTenantId()).toBe('plant-beta');
    expect(localStore.getItem(ACTIVE_TENANT_STORAGE_KEY)).toBe('plant-beta');

    // 过期 /auth/me(plant-alpha) 返回，不得覆盖 activeTenantId 为 plant-alpha
    resolvers[0]?.(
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
    await pRefresh1;
    await flushMicrotasks();

    expect((hookCtx.latestResult as ReturnType<typeof useAppShellSession>).auth.tenantId).toBe('plant-beta');
    expect(getActiveTenantId()).toBe('plant-beta');
    expect(localStore.getItem(ACTIVE_TENANT_STORAGE_KEY)).toBe('plant-beta');

    // 2. 再测一次：慢速 refresh 期间执行登出，过期 /auth/me 不得恢复 username 与 tenantId
    const pRefresh2 = (hookCtx.latestResult as ReturnType<typeof useAppShellSession>).handleRefreshAuth();
    await (hookCtx.latestResult as ReturnType<typeof useAppShellSession>).handleLogout();
    await flushMicrotasks();
    expect(getActiveAuthUsername()).toBeNull();
    expect(getActiveTenantId()).toBe(DEFAULT_TENANT_ID);

    resolvers[1]?.(
      new Response(
        JSON.stringify({
          enabled: true,
          authenticated: true,
          username: 'alice',
          displayName: 'Alice',
          role: 'ADMIN',
          tenantId: 'plant-beta',
          tenantName: '板材二厂'
        }),
        { status: 200 }
      )
    );
    await pRefresh2;
    await flushMicrotasks();

    expect(getActiveAuthUsername()).toBeNull();
    expect(getActiveTenantId()).toBe(DEFAULT_TENANT_ID);
  });
});
