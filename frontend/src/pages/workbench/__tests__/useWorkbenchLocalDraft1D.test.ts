import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const {
  hookCtx,
  runRender,
  useRefHook,
  useSyncExternalStoreHook,
  depsChanged,
  scheduleRerender
} = vi.hoisted(() => {
  type EffectEntry = {
    deps: unknown[] | undefined;
    create: () => void | (() => void);
    cleanup?: (() => void) | void;
  };

  const hookCtx = {
    states: [] as unknown[],
    refs: [] as { current: unknown }[],
    callbacks: [] as { fn: unknown; deps: unknown[] | undefined }[],
    memos: [] as { val: unknown; deps: unknown[] | undefined }[],
    effects: [] as EffectEntry[],
    syncSubs: [] as Array<{ subscribe: (cb: () => void) => () => void; unsub?: () => void }>,
    stateCursor: 0,
    refCursor: 0,
    cbCursor: 0,
    memoCursor: 0,
    effectCursor: 0,
    syncCursor: 0,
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
    hookCtx.cbCursor = 0;
    hookCtx.memoCursor = 0;
    hookCtx.effectCursor = 0;
    hookCtx.syncCursor = 0;
    hookCtx.pendingEffects = [];
    hookCtx.latestResult = hookCtx.renderFn();
    const toRun = [...hookCtx.pendingEffects];
    for (const idx of toRun) {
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

  const useRefHook = <T,>(initial: T) => {
    const idx = hookCtx.refCursor++;
    if (!(idx in hookCtx.refs)) {
      hookCtx.refs[idx] = { current: initial };
    }
    return hookCtx.refs[idx] as { current: T };
  };

  const useSyncExternalStoreHook = <T,>(
    subscribe: (cb: () => void) => () => void,
    getSnapshot: () => T
  ) => {
    const idx = hookCtx.syncCursor++;
    const entry = hookCtx.syncSubs[idx];
    if (!entry || entry.subscribe !== subscribe) {
      entry?.unsub?.();
      const unsub = subscribe(() => scheduleRerender());
      hookCtx.syncSubs[idx] = { subscribe, unsub };
    }
    return getSnapshot();
  };

  return {
    hookCtx,
    runRender,
    useRefHook,
    useSyncExternalStoreHook,
    depsChanged,
    scheduleRerender
  };
});

vi.mock('react', async () => {
  const actual = await vi.importActual<typeof import('react')>('react');
  const patched = {
    ...actual,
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
    useRef: useRefHook,
    useCallback: <T extends Function>(fn: T, deps?: unknown[]) => {
      const idx = hookCtx.cbCursor++;
      const prev = hookCtx.callbacks[idx];
      if (!prev || depsChanged(prev.deps, deps)) {
        hookCtx.callbacks[idx] = { fn, deps };
      }
      return hookCtx.callbacks[idx].fn as T;
    },
    useMemo: <T,>(factory: () => T, deps?: unknown[]) => {
      const idx = hookCtx.memoCursor++;
      const prev = hookCtx.memos[idx];
      if (!prev || depsChanged(prev.deps, deps)) {
        hookCtx.memos[idx] = { val: factory(), deps };
      }
      return hookCtx.memos[idx].val as T;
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
    useSyncExternalStore: useSyncExternalStoreHook
  };
  return {
    ...patched,
    default: patched
  };
});

vi.mock('zustand', async () => {
  const { createStore } = await vi.importActual<typeof import('zustand/vanilla')>('zustand/vanilla');
  const createImpl = (createState: any) => {
    const api = createStore(createState);
    const useBoundStore = (selector: any = (s: any) => s) =>
      useSyncExternalStoreHook(api.subscribe, () => selector(api.getState()));
    Object.assign(useBoundStore, api);
    return useBoundStore;
  };
  return {
    create: (createState?: any) => (createState ? createImpl(createState) : createImpl)
  };
});

vi.mock('zustand/react/shallow', async () => {
  const { shallow } = await vi.importActual<typeof import('zustand/vanilla/shallow')>(
    'zustand/vanilla/shallow'
  );
  return {
    useShallow: <S, U>(selector: (state: S) => U) => {
      const prev = useRefHook<U | undefined>(undefined);
      return (state: S): U => {
        const next = selector(state);
        if (shallow(prev.current, next)) {
          return prev.current as U;
        }
        prev.current = next;
        return next;
      };
    }
  };
});

import { CuttingWorkbenchPage } from '../../CuttingWorkbenchPage';
import { DEFAULT_STUDIO_SETTINGS } from '../../../store/studioSettings';
import { useStudioStore } from '../../../store/useStudioStore';
import { loadWorkbenchDraft } from '../../../store/workbenchDraft';

function mountComponent<T>(fn: () => T) {
  hookCtx.states = [];
  hookCtx.refs = [];
  hookCtx.callbacks = [];
  hookCtx.memos = [];
  hookCtx.effects = [];
  hookCtx.syncSubs = [];
  hookCtx.mounted = true;
  hookCtx.renderFn = fn;
  runRender();
  return {
    rerender: () => runRender()
  };
}

function unmountComponent() {
  for (const eff of hookCtx.effects) {
    if (typeof eff.cleanup === 'function') {
      eff.cleanup();
    }
  }
  for (const sub of hookCtx.syncSubs) {
    sub.unsub?.();
  }
  hookCtx.syncSubs = [];
  hookCtx.mounted = false;
  hookCtx.renderFn = null;
}

function createMemoryStorage(): Storage {
  const map = new Map<string, string>();
  return {
    get length() {
      return map.size;
    },
    clear() {
      map.clear();
    },
    getItem(key: string) {
      return map.has(key) ? map.get(key)! : null;
    },
    key(index: number) {
      return Array.from(map.keys())[index] ?? null;
    },
    removeItem(key: string) {
      map.delete(key);
    },
    setItem(key: string, value: string) {
      map.set(key, String(value));
    }
  };
}

async function flushMicrotasks() {
  for (let i = 0; i < 6; i++) {
    await Promise.resolve();
  }
}

describe('CuttingWorkbenchPage + useWorkbenchLocalDraft 1D 工艺参数自动草稿保存', () => {
  let storage: Storage;
  let scheduledTimers: Map<number, { fn: () => void; delay: number }>;
  let nextTimerId: number;

  const runPendingDebounceTimers = () => {
    const entries = Array.from(scheduledTimers.entries());
    scheduledTimers.clear();
    for (const [, entry] of entries) {
      entry.fn();
    }
  };

  beforeEach(() => {
    storage = createMemoryStorage();
    scheduledTimers = new Map();
    nextTimerId = 1;

    vi.stubGlobal('localStorage', storage);
    vi.stubGlobal('window', {
      innerWidth: 1440,
      location: { hash: '' },
      history: { replaceState: () => {} },
      addEventListener: () => {},
      removeEventListener: () => {},
      setTimeout: (fn: () => void, delay = 0) => {
        const id = nextTimerId++;
        scheduledTimers.set(id, { fn, delay });
        return id;
      },
      clearTimeout: (id: number) => {
        scheduledTimers.delete(id);
      }
    });
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => {
        const body = url.includes('/reconciliation/reports') || url.includes('/workbench/drafts')
          ? { items: [], total: 0, page: 0, size: 40, pendingCount: 0 }
          : [];
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      })
    );

    useStudioStore.getState().setSlitSpec({
      slitLoadedTaskId: null,
      slitProfile: 'FAST',
      slitWidthStepMm: 10,
      slitSoftMinWidthMm: null,
      slitMaxTailRolls: 0,
      slitOverCap: 30
    });
    useStudioStore.getState().setCanvasSpec({ loadedTaskId: null });
  });

  afterEach(() => {
    unmountComponent();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('通过 store 修改 5 个 1D 分切参数均触发 CuttingWorkbenchPage + useWorkbenchLocalDraft 自动保存', async () => {
    mountComponent(() => CuttingWorkbenchPage({ forceDimension: '1D' }));
    await flushMicrotasks();
    // 冲刷初始挂载自动保存
    runPendingDebounceTimers();

    const triggerAndReadDraft = async (
      patch: Parameters<ReturnType<typeof useStudioStore.getState>['setSlitSpec']>[0]
    ) => {
      storage.clear();
      useStudioStore.getState().setSlitSpec(patch);
      await flushMicrotasks();
      expect(scheduledTimers.size).toBeGreaterThan(0);
      runPendingDebounceTimers();
      const saved = loadWorkbenchDraft('scratch', storage);
      expect(saved).not.toBeNull();
      return saved!;
    };

    // 1. slitProfile
    const d1 = await triggerAndReadDraft({ slitProfile: 'QUALITY' });
    expect(d1.slitProfile).toBe('QUALITY');

    // 2. slitWidthStepMm
    const d2 = await triggerAndReadDraft({ slitWidthStepMm: 25 });
    expect(d2.slitWidthStepMm).toBe(25);

    // 3. slitSoftMinWidthMm（数值与显式清空为 null 均须真实触发保存且不被 ?? 回退）
    const d3a = await triggerAndReadDraft({ slitSoftMinWidthMm: 4250 });
    expect(d3a.slitSoftMinWidthMm).toBe(4250);
    const d3b = await triggerAndReadDraft({ slitSoftMinWidthMm: null });
    expect(d3b.slitSoftMinWidthMm).toBeNull();

    // 4. slitMaxTailRolls
    const d4 = await triggerAndReadDraft({ slitMaxTailRolls: 3 });
    expect(d4.slitMaxTailRolls).toBe(3);

    // 5. slitOverCap
    const d5 = await triggerAndReadDraft({ slitOverCap: 85 });
    expect(d5.slitOverCap).toBe(85);

    // 6. 通过 updateStudioSettings 同步修改 slitProfile（无 loadedTaskId 时同步至 1D 工作台）
    storage.clear();
    useStudioStore.getState().updateStudioSettings({
      ...DEFAULT_STUDIO_SETTINGS,
      slitProfile: 'FAST'
    });
    await flushMicrotasks();
    expect(scheduledTimers.size).toBeGreaterThan(0);
    runPendingDebounceTimers();
    const d6 = loadWorkbenchDraft('scratch', storage);
    expect(d6?.slitProfile).toBe('FAST');
  });
});
