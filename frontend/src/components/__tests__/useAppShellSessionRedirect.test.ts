import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const hookCtx = {
  states: [] as unknown[],
  refs: [] as { current: unknown }[],
  effects: [] as Array<{ deps?: unknown[]; create: () => void | (() => void); cleanup?: void | (() => void) }>,
  stateCursor: 0,
  refCursor: 0,
  effectCursor: 0,
  pendingEffects: [] as number[],
  renderFn: null as null | (() => unknown),
  latestResult: undefined as unknown,
  mounted: false,
  renderScheduled: false
};

function depsChanged(prev?: unknown[], next?: unknown[]): boolean {
  if (!prev || !next || prev.length !== next.length) return true;
  return prev.some((v, i) => !Object.is(v, next[i]));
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

vi.mock('react', () => {
  const reactApi = {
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
          if (hookCtx.mounted && !hookCtx.renderScheduled) {
            hookCtx.renderScheduled = true;
            queueMicrotask(() => {
              hookCtx.renderScheduled = false;
              if (hookCtx.mounted) runRender();
            });
          }
        }
      };
      return [hookCtx.states[idx] as T, setState] as const;
    },
    useRef: <T,>(initial: T) => {
      const idx = hookCtx.refCursor++;
      if (!(idx in hookCtx.refs)) hookCtx.refs[idx] = { current: initial };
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

import { parseHashRoute } from '../../utils/routeUtils';
import { useAppShellSession } from '../useAppShellSession';

function mountHook(render: () => unknown) {
  hookCtx.states = [];
  hookCtx.refs = [];
  hookCtx.effects = [];
  hookCtx.mounted = true;
  hookCtx.renderFn = render;
  runRender();
}

function createMemoryStorage(): Storage {
  const m = new Map<string, string>();
  return {
    get length() { return m.size; },
    clear: () => m.clear(),
    getItem: (k) => m.get(k) ?? null,
    key: (i) => Array.from(m.keys())[i] ?? null,
    removeItem: (k) => { m.delete(k); },
    setItem: (k, v) => { m.set(k, String(v)); }
  };
}

const flush = async () => {
  for (let i = 0; i < 6; i++) await new Promise((r) => setTimeout(r, 0));
};

describe('useAppShellSession login redirect preservation (T3-F10xF11)', () => {
  let replaceSpy: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.stubGlobal('localStorage', createMemoryStorage());
    vi.stubGlobal('sessionStorage', createMemoryStorage());
    replaceSpy = vi.fn((next: string) => {
      (globalThis.location as any).hash = next;
    });
    const loc = { hash: '#/workbench', origin: 'http://localhost:8080', replace: replaceSpy };
    vi.stubGlobal('location', loc);
    vi.stubGlobal('document', {
      hidden: false,
      documentElement: { dataset: {}, style: { setProperty: vi.fn(), removeProperty: vi.fn() } },
      addEventListener: vi.fn(),
      removeEventListener: vi.fn()
    });
    vi.stubGlobal('window', {
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      setTimeout: globalThis.setTimeout.bind(globalThis),
      clearTimeout: globalThis.clearTimeout.bind(globalThis),
      location: loc
    });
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

  it('onUnauthorized 后在 hashchange 更新 route.page 前保留 #/login?redirect=%23%2Fworkbench', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn((input: RequestInfo | URL) => {
        const url = String(input);
        if (url === '/api/v2/auth/me') {
          return Promise.resolve(
            new Response(
              JSON.stringify({ enabled: true, authenticated: true, username: 'planner', role: 'PLANNER', roles: ['PLANNER'] }),
              { status: 200 }
            )
          );
        }
        if (url === '/api/v2/schemes') {
          return Promise.resolve(new Response(JSON.stringify({ message: 'unauthorized' }), { status: 401 }));
        }
        return Promise.resolve(new Response(JSON.stringify({ status: 'UP', engines: [] }), { status: 200 }));
      })
    );

    const staleWorkbenchRoute = parseHashRoute('#/workbench');
    mountHook(() =>
      useAppShellSession({
        route: staleWorkbenchRoute,
        lastContentRoute: staleWorkbenchRoute,
        isSettingsLikePage: () => false,
        updateStudioSettings: vi.fn(),
        setSettingsOpen: vi.fn(),
        setProfileOpen: vi.fn(),
        setExpandedCats: vi.fn(),
        setWorkspaceTabs: vi.fn()
      })
    );

    await flush();
    expect(replaceSpy).not.toHaveBeenCalled();

    // Trigger 401 while route.page is still stale 'workbench'
    await globalThis.fetch('/api/v2/schemes');
    await flush();

    expect(replaceSpy).toHaveBeenCalledTimes(1);
    expect(replaceSpy).toHaveBeenCalledWith('#/login?redirect=%23%2Fworkbench');
    expect(globalThis.location.hash).toBe('#/login?redirect=%23%2Fworkbench');
  });

  it('location.hash 已是 #/login?redirect=... 时未登录拦截不覆盖 ?redirect= 参数', async () => {
    (globalThis.location as any).hash = '#/login?redirect=%23%2Fworkbench';
    vi.stubGlobal(
      'fetch',
      vi.fn(() =>
        Promise.resolve(new Response(JSON.stringify({ enabled: true, authenticated: false }), { status: 200 }))
      )
    );

    const staleWorkbenchRoute = parseHashRoute('#/workbench');
    mountHook(() =>
      useAppShellSession({
        route: staleWorkbenchRoute,
        lastContentRoute: staleWorkbenchRoute,
        isSettingsLikePage: () => false,
        updateStudioSettings: vi.fn(),
        setSettingsOpen: vi.fn(),
        setProfileOpen: vi.fn(),
        setExpandedCats: vi.fn(),
        setWorkspaceTabs: vi.fn()
      })
    );

    await flush();
    expect(replaceSpy).not.toHaveBeenCalled();
    expect(globalThis.location.hash).toBe('#/login?redirect=%23%2Fworkbench');
  });
});
