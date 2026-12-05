import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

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
  stateCursor: 0,
  refCursor: 0,
  cbCursor: 0,
  memoCursor: 0,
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
  hookCtx.cbCursor = 0;
  hookCtx.memoCursor = 0;
  hookCtx.effectCursor = 0;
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

vi.mock('react', async () => {
  const actual = await vi.importActual<typeof import('react')>('react');
  const useStateMock = <T,>(initial: T | (() => T)) => {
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
  };
  const useRefMock = <T,>(initial: T) => {
    const idx = hookCtx.refCursor++;
    if (!(idx in hookCtx.refs)) {
      hookCtx.refs[idx] = { current: initial };
    }
    return hookCtx.refs[idx] as { current: T };
  };
  const useCallbackMock = <T extends Function>(fn: T, deps?: unknown[]) => {
    const idx = hookCtx.cbCursor++;
    const prev = hookCtx.callbacks[idx];
    if (!prev || depsChanged(prev.deps, deps)) {
      hookCtx.callbacks[idx] = { fn, deps };
    }
    return hookCtx.callbacks[idx].fn as T;
  };
  const useMemoMock = <T,>(factory: () => T, deps?: unknown[]) => {
    const idx = hookCtx.memoCursor++;
    const prev = hookCtx.memos[idx];
    if (!prev || depsChanged(prev.deps, deps)) {
      hookCtx.memos[idx] = { val: factory(), deps };
    }
    return hookCtx.memos[idx].val as T;
  };
  const useEffectMock = (create: () => void | (() => void), deps?: unknown[]) => {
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
  };
  const patched = {
    ...actual,
    useState: useStateMock,
    useRef: useRefMock,
    useCallback: useCallbackMock,
    useMemo: useMemoMock,
    useEffect: useEffectMock
  };
  return {
    ...patched,
    default: patched
  };
});

const patchScheme2DByIdMock = vi.fn();
const upsertActiveScheme2DMock = vi.fn();

vi.mock('../../../store/selectors', () => ({
  patchScheme2DById: (...args: any[]) => patchScheme2DByIdMock(...args),
  upsertActiveScheme2D: (...args: any[]) => upsertActiveScheme2DMock(...args),
  useActiveDemands2D: () => [],
  useCuttingWorkbenchStore: () => ({}),
  getStudioStoreState: () => ({ schemes2D: [], slitSchemes: [] })
}));

vi.mock('../../../lib/core/util.js', async () => {
  const apiReq = await vi.importActual<typeof import('../../../lib/core/api-request.js')>(
    '../../../lib/core/api-request.js'
  );
  return {
    requestJSON: apiReq.requestJSON,
    toast: vi.fn(),
    fmtN: (n: number, d = 1) => Number(n).toFixed(d),
    fmtM: (n: number) => String(n),
    idempotentPost: vi.fn()
  };
});

const sessionInstances: Array<{
  cancel: ReturnType<typeof vi.fn>;
  solve: ReturnType<typeof vi.fn>;
}> = [];
let nextSolveImpl: ((req: any, opts?: any) => Promise<any>) | null = null;

vi.mock('../../../lib/domain/job-client.js', () => ({
  OptimizationSession: class MockOptimizationSession {
    cancel = vi.fn();
    solve = vi.fn((req: any, opts?: any) => {
      if (nextSolveImpl) return nextSolveImpl(req, opts);
      return new Promise(() => {});
    });
    constructor() {
      sessionInstances.push(this as any);
    }
  }
}));

import { DEFAULT_STUDIO_SETTINGS } from '../../../store/studioSettings';
import type { SavedScheme2D } from '../../../store/studioTypes';
import { executeSolve2D } from '../workbenchSolve2D';
import { executeSolve1D } from '../workbenchSolve1D';
import { useWorkbenchBoardEdit } from '../useWorkbenchBoardEdit';
import { useWorkbenchDataAndDeeplink } from '../useWorkbenchDataAndDeeplink';
import { useDraftInbox } from '../useDraftInbox';
import { createCursorChannel, WorkbenchCursorReadout } from '../WorkbenchCursorReadout';
import { ToolpathPlayerBar } from '../ToolpathPlayerBar';
import { WorkbenchDemandSidebar } from '../WorkbenchDemandSidebar';
import { WorkbenchCenterPanel } from '../WorkbenchCenterPanel';
import { WorkbenchTopBar } from '../WorkbenchTopBar';
import { WorkbenchRightPanel } from '../WorkbenchRightPanel';
import { WorkbenchBoardCanvas } from '../../../components/WorkbenchBoardCanvas';

function mountHook<T>(fn: () => T) {
  hookCtx.states = [];
  hookCtx.refs = [];
  hookCtx.callbacks = [];
  hookCtx.memos = [];
  hookCtx.effects = [];
  hookCtx.mounted = true;
  hookCtx.renderFn = fn;
  runRender();
  return {
    get: () => hookCtx.latestResult as T,
    rerender: () => runRender()
  };
}

function unmountHook() {
  for (const eff of hookCtx.effects) {
    if (typeof eff.cleanup === 'function') {
      eff.cleanup();
    }
  }
  hookCtx.mounted = false;
  hookCtx.renderFn = null;
}

async function flushMicrotasks() {
  for (let i = 0; i < 6; i++) {
    await new Promise((r) => setTimeout(r, 0));
  }
}

function makeBaseScheme2D(overrides: Partial<SavedScheme2D> = {}): SavedScheme2D {
  return {
    id: 'SCH-EDIT-1',
    title: '方案 1',
    strategyId: 'BALANCED',
    strategyName: '均衡方案',
    scenarioId: 'FIXED_BED',
    createdAt: '12:00:00',
    canvasMode: 'FREE_CANVAS',
    materialModel: 'STD',
    widthMm: 1500,
    canvasLengthMm: 3000,
    occupiedLengthMm: 600,
    utilizationPct: 80,
    pieceAreaM2: 0.5,
    placedCount: 1,
    requestedCount: 1,
    gapFillCount: 0,
    complete: true,
    layoutDirty: true,
    demands: [
      {
        id: 1,
        name: '窗帘片 A',
        width: 400,
        length: 500,
        quantity: 1,
        orderedQty: 1,
        allowRotation: true
      }
    ],
    request: {
      schemaVersion: '2.0',
      problemType: 'NESTING_2D',
      problem: {
        schemaVersion: '1',
        unit: 'mm',
        material: {
          id: 'MAT-1',
          shape: { type: 'RECTANGLE', width: 1500, height: 3000 },
          exclusions: []
        },
        parts: [],
        process: { mode: 'GUILLOTINE', startCorner: 'left-top', trimStart: 0 }
      }
    },
    result: {
      schemaVersion: '1',
      unit: 'mm',
      coordinateSystem: 'source-local-top-left',
      status: 'FEASIBLE',
      engine: 'cutkernel',
      layout: {
        placements: [
          {
            id: 1,
            demandId: 1,
            name: '窗帘片 A',
            x: 100,
            y: 100,
            rotationDegrees: 0,
            shape: { type: 'RECTANGLE', width: 400, height: 500 }
          }
        ],
        leftovers: [],
        cuts: []
      },
      marker: { occupiedLengthMm: 600, gapFillPlacements: [] }
    },
    ...overrides
  };
}

describe('M7 工作台协同与竞态修复回归测试', () => {
  beforeEach(() => {
    sessionInstances.length = 0;
    nextSolveImpl = null;
    patchScheme2DByIdMock.mockReset();
    upsertActiveScheme2DMock.mockReset();
  });

  afterEach(() => {
    unmountHook();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('FE-B5: executeSolve1D 取消旧会话且 solveEpochRef 防止旧 1D/2D 求解晚到覆盖新状态或误关 runningSolve', async () => {
    const activeSessionsRef = { current: [] as any[] };
    const solveEpochRef = { current: 0 };
    const setRunningSolve = vi.fn();
    const setLastConfirmSummary = vi.fn();
    const setSlitSchemes = vi.fn();
    const setStrategyRuns2D = vi.fn();
    const addSchemes2D = vi.fn();

    let rejectOld1D!: (e: Error) => void;
    let resolveOld2D!: (v: any) => void;

    // 1. 先发起 1D 求解（挂起中）
    nextSolveImpl = () =>
      new Promise((_, reject) => {
        rejectOld1D = reject;
      });
    const baseOpts: any = {
      activeDemands2D: [{ id: 1, name: 'P1', width: 300, length: 400, quantity: 1 }],
      activeAlgos: [{ id: 'BALANCED', name: '均衡', description: '均衡', lockZeroGrain: false }],
      canvasMode: 'FREE_CANVAS',
      scenario2D: 'FIXED_BED',
      multiWidthsText2D: '1500',
      canvasWidthMm: 1500,
      canvasLengthMm: 3000,
      pieceGapMm: 0,
      trimStartMm: 0,
      materialModel2D: 'STD',
      loadedTaskId: null,
      loadedTaskName: '',
      loadedExternalRef: '',
      currentRoll2D: null,
      currentRemnant2D: null,
      activeScheme2D: null,
      setStrategyRuns2D,
      addSchemes2D,
      markSchemeDispatched: vi.fn(),
      slitOrders: [{ id: 'O1', name: '条1', widthMm: 300, quantity: 2 }],
      slitMaterialMode: 'VIRTUAL_ROLL',
      slitWidthMode: 'RANGE',
      slitProfile: 'FAST',
      slitMotherWidthMm: 1500,
      slitLeftTrimMm: 0,
      slitRightTrimMm: 0,
      slitMinWidthMm: 300,
      slitMaxWidthMm: 1500,
      slitWidthStepMm: 10,
      slitOverCap: 0,
      slitFixedLengthMm: 1000,
      slitAvoidDefects: false,
      slitMaterialModel: 'STD',
      slitLoadedTaskId: null,
      slitLoadedTaskName: '',
      scenario1D: 'MIN_CARS',
      currentRoll1D: null,
      activeScheme1D: null,
      setSlitSchemes,
      markSlitSchemeDispatched: vi.fn(),
      settings: { ...DEFAULT_STUDIO_SETTINGS, slitRunBothProfiles: false },
      reloadReferenceData: vi.fn(async () => []),
      syncDemandFamilyProgress: vi.fn()
    };

    const p1d = executeSolve1D(baseOpts, activeSessionsRef, solveEpochRef, {
      setRunningSolve,
      setLastConfirmSummary
    });
    expect(sessionInstances).toHaveLength(1);
    const oldSession1D = sessionInstances[0];

    // 2. 立刻再发起新一轮 1D 求解（未先点停止）：必须 cancel 旧会话并递增 epoch
    nextSolveImpl = async () => ({
      result: {
        slitting: { patterns: [], fulfillment: [] },
        metrics: []
      }
    });
    setSlitSchemes.mockClear();
    setRunningSolve.mockClear();
    const p1dNew = executeSolve1D(baseOpts, activeSessionsRef, solveEpochRef, {
      setRunningSolve,
      setLastConfirmSummary
    });
    expect(oldSession1D.cancel).toHaveBeenCalledTimes(1);
    await p1dNew;

    // 3. 此时旧 1D 会话晚到 reject，不得污染 setSlitSchemes 或再次调用 setRunningSolve(false)
    setSlitSchemes.mockClear();
    setRunningSolve.mockClear();
    rejectOld1D(new Error('late stale error'));
    await p1d;
    expect(setSlitSchemes).not.toHaveBeenCalled();
    expect(setRunningSolve).not.toHaveBeenCalled();

    // 4. 测试 2D 求解期间点停止（递增 solveEpochRef）后旧结果晚到不回写
    nextSolveImpl = () =>
      new Promise((resolve) => {
        resolveOld2D = resolve;
      });
    setStrategyRuns2D.mockClear();
    setRunningSolve.mockClear();
    const p2d = executeSolve2D(baseOpts, activeSessionsRef, solveEpochRef, {
      setRunningSolve,
      setLastConfirmSummary
    });
    // 模拟停止并重启新 epoch
    solveEpochRef.current += 1;
    setStrategyRuns2D.mockClear();
    setRunningSolve.mockClear();

    resolveOld2D({
      job: { id: 'J-OLD', state: 'SUCCEEDED' },
      result: {
        fulfillmentStatus: 'COMPLETE',
        layout: { placements: [{ id: 1, x: 0, y: 0, shape: { type: 'RECTANGLE', width: 300, height: 400 } }] },
        marker: { occupiedLengthMm: 400, gapFillPlacements: [] }
      }
    });
    await p2d;
    expect(addSchemes2D).not.toHaveBeenCalled();
    expect(setStrategyRuns2D).not.toHaveBeenCalled();
    expect(setRunningSolve).not.toHaveBeenCalled();
  });

  it('FE-B5: validate-layout 在途期间用户移动裁片，过期校验响应必须被丢弃并保留 layoutDirty: true', async () => {
    let resolveValidate!: (resp: Response) => void;
    vi.stubGlobal(
      'fetch',
      vi.fn(
        () =>
          new Promise<Response>((resolve) => {
            resolveValidate = resolve;
          })
      )
    );

    const scheme = makeBaseScheme2D({ layoutDirty: true });
    const hook = mountHook(() =>
      useWorkbenchBoardEdit({
        activeScheme2D: scheme,
        activeDemands2D: scheme.demands,
        canvasMode: 'FREE_CANVAS',
        scenario2D: 'FIXED_BED',
        currentRoll2D: null,
        currentRemnant2D: null,
        materialModel2D: 'STD',
        effectiveRollWidthMm: 1500,
        effectiveRollLengthMm: 3000,
        effectiveWindowStartY: 0,
        pieceGapMm: 0,
        trimStartMm: 0,
        windowDefects2D: [],
        settings: DEFAULT_STUDIO_SETTINGS,
        removeScheme2D: vi.fn(),
        setSelectedPieceIndex: vi.fn(),
        setSelectedLeftoverId: vi.fn(),
        setLastConfirmSummary: vi.fn()
      })
    );

    const validatePromise = hook.get().handleValidateAndRebuildLayout();
    await flushMicrotasks();
    expect(typeof resolveValidate).toBe('function');

    // 在 validate-layout 在途时移动裁片（递增 editRevisionRef）
    hook.get().handleMovePlacedPiece(0, 220, 240);
    expect(upsertActiveScheme2DMock).toHaveBeenCalledTimes(1);

    // 过期 validate-layout 响应带着旧 cuts 返回 feasible: true
    resolveValidate(
      new Response(
        JSON.stringify({
          feasible: true,
          cuts: [{ sequence: 1, kind: 'HORIZONTAL', startX: 0, startY: 500, endX: 1500, endY: 500 }],
          leftovers: []
        }),
        { status: 200 }
      )
    );
    await validatePromise;
    await flushMicrotasks();

    // 仅调用 patchScheme2DById 保持 layoutDirty: true，绝不写入过期 cuts 或置 layoutDirty=false
    expect(patchScheme2DByIdMock).toHaveBeenCalledTimes(1);
    const patchFn = patchScheme2DByIdMock.mock.calls[0][1];
    const patched = patchFn({ ...scheme, layoutDirty: true });
    expect(patched.layoutDirty).toBe(true);
    expect(patched.result?.layout?.cuts).toEqual([]);
  });

  it('FE-B6 & FE-P1: 光标通道隔离零父重渲染、主要面板包裹 React.memo 且 ToolpathPlayerBar 仅依赖 [playing, speed]', async () => {
    // 1. 主要面板与画布组件均有 React.memo 保护
    const memoSymbol = Symbol.for('react.memo');
    expect((WorkbenchDemandSidebar as any).$$typeof).toBe(memoSymbol);
    expect((WorkbenchCenterPanel as any).$$typeof).toBe(memoSymbol);
    expect((WorkbenchTopBar as any).$$typeof).toBe(memoSymbol);
    expect((WorkbenchRightPanel as any).$$typeof).toBe(memoSymbol);
    expect((WorkbenchBoardCanvas as any).$$typeof).toBe(memoSymbol);
    expect((WorkbenchCursorReadout as any).$$typeof).toBe(memoSymbol);

    // 2. createCursorChannel + WorkbenchCursorReadout 直接驱动 DOM 文本而不触发 React 重渲染
    const channel = createCursorChannel();
    const fakeSpan = { textContent: '' };
    const sub = vi.fn();
    channel.subscribe(sub);
    channel.publish({ x: 123.4, y: 567.8 });
    channel.publish({ x: 123.4, y: 567.8 }); // 相同坐标去重
    expect(sub).toHaveBeenCalledTimes(1);

    const readoutHook = mountHook(() => {
      // 挂载 WorkbenchCursorReadout 的订阅逻辑等价验证
      (WorkbenchCursorReadout as any).type({ channel, summaryText: '1500×600 mm · 80%' });
    });
    // 给 ref 赋值模拟挂载节点
    const refEntry = hookCtx.refs[0] as { current: { textContent: string } | null };
    refEntry.current = fakeSpan;
    runRender();
    channel.publish({ x: 200, y: 300 });
    expect(fakeSpan.textContent).toContain('200.0');
    expect(fakeSpan.textContent).toContain('300.0');
    unmountHook();
    void readoutHook;

    // 3. ToolpathPlayerBar 在播放过程中随 simCutStep 与 onChangeSimCutStep 变化不重建 setInterval
    let intervalCount = 0;
    let clearCount = 0;
    let intervalTick: (() => void) | null = null;
    vi.stubGlobal('window', {
      setInterval: (fn: () => void) => {
        intervalCount += 1;
        intervalTick = fn;
        return intervalCount;
      },
      clearInterval: () => {
        clearCount += 1;
      }
    });

    let currentStep: number | null = 1;
    let renderVer = 0;
    const playerHook = mountHook(() =>
      (ToolpathPlayerBar as any).type({
        cuts: [
          { sequence: 1, startX: 0, startY: 100, endX: 500, endY: 100 },
          { sequence: 2, startX: 500, startY: 100, endX: 500, endY: 400 },
          { sequence: 3, startX: 500, startY: 400, endX: 0, endY: 400 }
        ],
        startCorner: 'left-top',
        rollWidthMm: 1500,
        rollLengthMm: 1000,
        simCutStep: currentStep,
        onChangeSimCutStep: (next: number | null) => {
          renderVer += 1;
          currentStep = next;
          void renderVer;
        }
      })
    );

    // 触发播放
    const barElem = playerHook.get();
    const playBtn = barElem.props.children[0].props.children[0];
    playBtn.props.onClick();
    await flushMicrotasks();

    expect(intervalCount).toBe(1);
    expect(clearCount).toBe(0);

    // 模拟两次定时器步进并传入全新匿名 onChangeSimCutStep + 新的 simCutStep，setInterval 绝不销毁重建
    intervalTick?.();
    playerHook.rerender();
    intervalTick?.();
    playerHook.rerender();

    expect(currentStep).toBe(3);
    expect(intervalCount).toBe(1);
    expect(clearCount).toBe(0);
  });

  it('FE-B7 & FE-P4: 深链打开不重复拉取 /schemes 与 /reports，reloadReferenceData 乱序响应按 seqRef/AbortController 丢弃旧包', async () => {
    const requestedUrls: string[] = [];
    interface PendingFetch {
      url: string;
      signal?: AbortSignal;
      resolve: (resp: Response) => void;
    }
    const deferredList: PendingFetch[] = [];
    let holdMode = false;

    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: RequestInit) => {
        requestedUrls.push(url);
        if (holdMode && (url.includes('/api/v2/rolls') || url.includes('/api/v2/schemes'))) {
          return new Promise<Response>((resolve) => {
            deferredList.push({ url, signal: init?.signal ?? undefined, resolve });
          });
        }
        if (url.includes('/api/v2/workbench/results/RES-1/context')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                resultId: 'RES-1',
                problemType: 'NESTING_2D',
                source: { taskId: 'TASK-1' },
                result: {
                  layout: { placements: [], leftovers: [], cuts: [] },
                  marker: { occupiedLengthMm: 0, gapFillPlacements: [] }
                }
              }),
              { status: 200 }
            )
          );
        }
        if (url.includes('/api/v2/demand-pool/TASK-1')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({ id: 'TASK-1', name: '任务1', dimension: 'NESTING_2D', items: [] }),
              { status: 200 }
            )
          );
        }
        if (url.includes('/api/v2/reconciliation/reports')) {
          return Promise.resolve(new Response(JSON.stringify({ items: [] }), { status: 200 }));
        }
        return Promise.resolve(new Response(JSON.stringify([]), { status: 200 }));
      })
    );

    const hook = mountHook(() =>
      useWorkbenchDataAndDeeplink({
        taskId: 'TASK-1',
        resultId: 'RES-1',
        activeDimension: '2D',
        loadedTaskId: 'TASK-1',
        slitLoadedTaskId: null,
        activeScheme2D: null,
        activeScheme1D: null,
        syncTemplatesFromServer: vi.fn(),
        syncDemandFamilyProgress: vi.fn(),
        loadDemandFamilyIntoWorkbench: vi.fn(),
        setActiveDimension: vi.fn(),
        setCanvasSpec: vi.fn(),
        setActiveDemands2D: vi.fn(),
        setSchemes2D: vi.fn(),
        setSlitSpec: vi.fn(),
        setSlitSchemes: vi.fn(),
        setActiveSlitScheme: vi.fn(),
        getSchemes2D: () => [],
        getSlitSchemes: () => [],
        onDeeplinkHydratedDraft: vi.fn(),
        onDemandPoolLoaded: vi.fn()
      })
    );

    await flushMicrotasks();

    // 校验深链打开仅拉取 1 次 /schemes 与 1 次 /reconciliation/reports，无双发
    const schemeCalls = requestedUrls.filter((u) => u.startsWith('/api/v2/schemes?taskId=TASK-1'));
    const reportCalls = requestedUrls.filter((u) =>
      u.startsWith('/api/v2/reconciliation/reports')
    );
    const rollCalls = requestedUrls.filter((u) => u === '/api/v2/rolls');
    expect(schemeCalls).toHaveLength(1);
    expect(reportCalls).toHaveLength(1);
    expect(rollCalls).toHaveLength(1);

    // 验证 reloadReferenceData 乱序竞态：先发 TASK-OLD，再发 TASK-NEW
    holdMode = true;
    const pOld = hook.get().reloadReferenceData('TASK-OLD');
    const oldBatch = [...deferredList];
    deferredList.length = 0;

    const pNew = hook.get().reloadReferenceData('TASK-NEW');
    const newBatch = [...deferredList];

    // 旧请求的 AbortSignal 已被触发取消
    expect(oldBatch.some((d) => d.signal?.aborted)).toBe(true);

    // 新请求先返回
    for (const d of newBatch) {
      const body = d.url.includes('/schemes')
        ? [{ id: 'SCH-NEW' }]
        : d.url.includes('/rolls')
        ? [{ rollId: 'ROLL-NEW' }]
        : [];
      d.resolve(new Response(JSON.stringify(body), { status: 200 }));
    }
    await pNew;
    await flushMicrotasks();
    expect(hook.get().taskSchemes.map((s: any) => s.id)).toEqual(['SCH-NEW']);
    expect(hook.get().rolls.map((r: any) => r.rollId)).toEqual(['ROLL-NEW']);

    // 旧请求晚到强行 resolve，不得覆盖新数据
    for (const d of oldBatch) {
      const body = d.url.includes('/schemes')
        ? [{ id: 'SCH-STALE' }]
        : d.url.includes('/rolls')
        ? [{ rollId: 'ROLL-STALE' }]
        : [];
      d.resolve(new Response(JSON.stringify(body), { status: 200 }));
    }
    await pOld;
    await flushMicrotasks();
    expect(hook.get().taskSchemes.map((s: any) => s.id)).toEqual(['SCH-NEW']);
    expect(hook.get().rolls.map((r: any) => r.rollId)).toEqual(['ROLL-NEW']);
  });

  it('FE-P4: useDraftInbox 挂载请求在途时立即 openDrawer() 复用同一请求，不双发 /api/v2/workbench/drafts', async () => {
    const pendingDraftFetches: Array<{ resolve: (r: Response) => void }> = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(
        () =>
          new Promise<Response>((resolve) => {
            pendingDraftFetches.push({ resolve });
          })
      )
    );

    const hook = mountHook(() => useDraftInbox({}));
    expect(pendingDraftFetches).toHaveLength(1);

    // 模拟深链 openDrafts=1 在挂载同帧调用 openDrawer()
    hook.get().openDrawer();
    await flushMicrotasks();
    expect(pendingDraftFetches).toHaveLength(1);
    expect(hook.get().drawerOpen).toBe(true);

    pendingDraftFetches[0].resolve(
      new Response(
        JSON.stringify({
          items: [{ id: 'DFT-1', draftId: 'DFT-1', status: 'PENDING_CONFIRMATION', target: { resultId: 'R-1' }, stale: false, staleReasons: [], riskChecks: [], issuedAt: '', expiresAt: '' }],
          total: 1,
          page: 0,
          size: 40,
          pendingCount: 1
        }),
        { status: 200 }
      )
    );
    await flushMicrotasks();
    expect(hook.get().loading).toBe(false);
    expect(hook.get().drafts).toHaveLength(1);
  });
});
