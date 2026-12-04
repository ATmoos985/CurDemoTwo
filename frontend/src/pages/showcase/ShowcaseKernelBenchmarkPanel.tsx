import React, { useEffect, useMemo, useRef, useState } from 'react';
import { fmtN } from '../../lib/core/util.js';
import { OptimizationSession } from '../../lib/domain/job-client.js';
import { SHOWCASE_CASES } from '../../lib/model/showcase.js';
import {
  KERNEL_BENCHMARK_SUITES,
  KernelBenchmarkSuite,
  SuiteMetricSnapshot,
  SuiteRunState,
  computeAbHeadline,
  extractSuiteSnapshot,
  summarizeBenchmarkDashboard
} from './kernelBenchmarkSuites';
import { VerificationRecord, evaluateCaseResult } from './showcaseEvaluation';
import { CaseThumbSvg } from './ShowcaseThumbnails';

interface EngineHealthInfo {
  cutkernelGuillotineAvailable?: boolean;
  cutkernelIrregularAvailable?: boolean;
  slittingAvailable?: boolean;
  packingsolverAvailable?: boolean;
}

export interface ShowcaseKernelBenchmarkPanelProps {
  verifications: Record<string, VerificationRecord>;
  onCacheVerification: (caseId: string, record: VerificationRecord) => void;
}

function nowMs(): number {
  return typeof performance !== 'undefined' && typeof performance.now === 'function'
    ? performance.now()
    : Date.now();
}

function formatTiming(snap: SuiteMetricSnapshot): string {
  if (snap.kernelElapsedMs != null) {
    return `${snap.kernelElapsedMs} ms（总 ${snap.wallElapsedMs} ms）`;
  }
  return `${snap.wallElapsedMs} ms`;
}

export const ShowcaseKernelBenchmarkPanel: React.FC<ShowcaseKernelBenchmarkPanelProps> = ({
  onCacheVerification
}) => {
  const [runs, setRuns] = useState<Record<string, SuiteRunState>>({});
  const [batchRunning, setBatchRunning] = useState(false);
  const [batchProgress, setBatchProgress] = useState('');
  const [health, setHealth] = useState<EngineHealthInfo | null>(null);

  const sessionRef = useRef<any>(null);
  const runTokenRef = useRef<number>(0);

  useEffect(() => {
    if (typeof fetch !== 'function') return;
    let alive = true;
    fetch('/api/health', { cache: 'no-store' })
      .then((r) => (r.ok ? r.json() : null))
      .then((data) => {
        if (alive && data && typeof data === 'object') {
          setHealth(data);
        }
      })
      .catch(() => {
        // 静默降级，不阻塞实时对标面板
      });
    return () => {
      alive = false;
      runTokenRef.current++;
      sessionRef.current?.cancel?.();
    };
  }, []);

  const summary = useMemo(() => summarizeBenchmarkDashboard(runs), [runs]);

  const executeSingleSuite = async (suite: KernelBenchmarkSuite, token: number) => {
    const updateSuite = (patch: Partial<SuiteRunState>) => {
      if (token !== runTokenRef.current) return;
      setRuns((prev) => ({
        ...prev,
        [suite.id]: {
          ...(prev[suite.id] || { status: 'idle' }),
          ...patch
        }
      }));
    };

    updateSuite({ status: 'running', stageText: `正在求解：${suite.primaryLabel}…`, errorText: undefined });

    const priReq = suite.buildPrimaryRequest();
    const tPri0 = nowMs();
    try {
      const priSession = new (OptimizationSession as any)(undefined, 100);
      sessionRef.current = priSession;
      const priResp = await priSession.solve(priReq, {});
      if (token !== runTokenRef.current) return;
      const priWallMs = Math.max(1, Math.round(nowMs() - tPri0));
      const priRes = priResp.result;
      const priSnap = extractSuiteSnapshot(priReq, priRes, priWallMs);

      const showcaseCase = SHOWCASE_CASES.find((c: any) => c.id === suite.caseId);
      if (showcaseCase) {
        const record = evaluateCaseResult(showcaseCase, priReq, priRes, priWallMs);
        onCacheVerification(suite.caseId, record);
      }

      let baseSnap: SuiteMetricSnapshot | undefined;
      if (suite.kind === 'ab' && suite.buildBaselineRequest) {
        updateSuite({
          status: 'running',
          stageText: `正在求解对照基线：${suite.baselineLabel || '基线'}…`,
          primary: priSnap,
          primaryResult: priRes,
          primaryRequest: priReq
        });
        const baseReq = suite.buildBaselineRequest();
        const tBase0 = nowMs();
        const baseSession = new (OptimizationSession as any)(undefined, 100);
        sessionRef.current = baseSession;
        const baseResp = await baseSession.solve(baseReq, {});
        if (token !== runTokenRef.current) return;
        const baseWallMs = Math.max(1, Math.round(nowMs() - tBase0));
        baseSnap = extractSuiteSnapshot(baseReq, baseResp.result, baseWallMs);
      }

      updateSuite({
        status: 'done',
        stageText: undefined,
        errorText: undefined,
        primary: priSnap,
        baseline: baseSnap,
        primaryResult: priRes,
        primaryRequest: priReq
      });
    } catch (err: any) {
      if (token !== runTokenRef.current) return;
      if (err?.name === 'AbortError') {
        updateSuite({ status: 'idle', stageText: undefined });
      } else {
        updateSuite({
          status: 'error',
          stageText: undefined,
          errorText: err?.message || '求解失败，请稍后重试'
        });
      }
    }
  };

  const handleRunOne = async (suite: KernelBenchmarkSuite) => {
    if (batchRunning) return;
    const token = ++runTokenRef.current;
    await executeSingleSuite(suite, token);
  };

  const handleRunAll = async () => {
    if (batchRunning) return;
    const token = ++runTokenRef.current;
    setBatchRunning(true);
    for (let i = 0; i < KERNEL_BENCHMARK_SUITES.length; i++) {
      if (token !== runTokenRef.current) break;
      const suite = KERNEL_BENCHMARK_SUITES[i];
      setBatchProgress(`${i + 1}/${KERNEL_BENCHMARK_SUITES.length} ${suite.title}`);
      await executeSingleSuite(suite, token);
    }
    if (token === runTokenRef.current) {
      setBatchRunning(false);
      setBatchProgress('');
    }
  };

  const handleStop = () => {
    runTokenRef.current++;
    sessionRef.current?.cancel?.();
    setBatchRunning(false);
    setBatchProgress('');
    setRuns((prev) => {
      const next: Record<string, SuiteRunState> = {};
      for (const [k, v] of Object.entries(prev)) {
        next[k] = v.status === 'running' ? { ...v, status: 'idle', stageText: undefined } : v;
      }
      return next;
    });
  };

  const anyRunning =
    batchRunning || Object.values(runs).some((r) => r.status === 'running');

  return (
    <div className="mp-kb-shell" id="kernel-benchmark-panel">
      <section className="mp-kb-hero">
        <div className="mp-kb-hero-top">
          <div className="mp-kb-hero-title">
            <h2>自研求解内核实时性能对标实验室</h2>
            <p>
              全部指标由本机 C++20 / OR-Tools 求解内核实时演算产生（零静态假数据、零库存扣减），点击「打开画布详情」可直接复核排料图与刀序。
            </p>
          </div>
          <div className="mp-kb-hero-actions">
            {anyRunning ? (
              <button
                type="button"
                className="btn sm"
                id="kb-stop-btn"
                onClick={handleStop}
              >
                停止对标{batchProgress ? ` (${batchProgress})` : ''}
              </button>
            ) : (
              <button
                type="button"
                className="btn pri sm"
                id="kb-run-all-btn"
                onClick={handleRunAll}
              >
                一键运行全套实时对标 ({KERNEL_BENCHMARK_SUITES.length})
              </button>
            )}
          </div>
        </div>

        <div className="mp-kb-engine-pills" aria-label="求解内核在线状态">
          <span
            className={`mp-kb-engine-pill ${
              health?.cutkernelGuillotineAvailable ? 'is-up' : ''
            }`}
          >
            cutkernel-orthogonal / guillotine
            {health ? (health.cutkernelGuillotineAvailable ? ' · 在线' : ' · 降级') : ''}
          </span>
          <span
            className={`mp-kb-engine-pill ${
              health?.cutkernelIrregularAvailable ? 'is-up' : ''
            }`}
          >
            cutkernel-irregular (CDE+Sparrow)
            {health ? (health.cutkernelIrregularAvailable ? ' · 在线' : ' · 降级') : ''}
          </span>
          <span
            className={`mp-kb-engine-pill ${health?.slittingAvailable ? 'is-up' : ''}`}
          >
            ortools-1d (Viterbi+MOSP)
            {health ? (health.slittingAvailable ? ' · 在线' : ' · 离线') : ''}
          </span>
        </div>

        <div className="mp-kb-kpi-strip num">
          <div className="mp-kb-kpi-cell">
            <small>已实测对标套件</small>
            <strong>
              {summary.completedCount} / {summary.totalCount} 组
            </strong>
          </div>
          <div className="mp-kb-kpi-cell">
            <small>风车非通切 vs 直刀净增益</small>
            <strong>{summary.pinwheelText}</strong>
          </div>
          <div className="mp-kb-kpi-cell">
            <small>200 件非通切混排速度</small>
            <strong>{summary.mix200Text}</strong>
          </div>
          <div className="mp-kb-kpi-cell">
            <small>一维换刀与开放栈实测压降</small>
            <strong>{summary.slittingText}</strong>
          </div>
        </div>
      </section>

      <div className="mp-kb-grid" id="kb-suite-grid">
        {KERNEL_BENCHMARK_SUITES.map((suite) => {
          const state = runs[suite.id] || { status: 'idle' };
          const headline =
            state.status === 'done' && state.primary
              ? computeAbHeadline(suite, state.primary, state.baseline)
              : null;

          return (
            <article key={suite.id} className="mp-kb-card" data-benchmark-suite={suite.id}>
              <div className="mp-kb-card-head">
                <CaseThumbSvg kind={suite.thumb} />
                <div className="mp-kb-card-meta">
                  <div className="mp-kb-card-badges">
                    <span className="mp-cc3-feature">{suite.domainBadge}</span>
                    <span className="tag">{suite.kind === 'ab' ? 'A/B 实时对打' : '大吞吐压测'}</span>
                  </div>
                  <h3>{suite.title}</h3>
                  <div className="mp-kb-card-scale num">{suite.scaleLabel}</div>
                </div>
              </div>

              <p className="mp-kb-takeaway">{suite.takeaway}</p>

              <div className="mp-kb-result-box">
                {state.status === 'idle' && (
                  <div className="mp-kb-idle-note">
                    <span>尚未实测 · 点击下方「立即实测」触发实时演算</span>
                    <span className="num">{suite.referenceGoal}</span>
                  </div>
                )}

                {state.status === 'running' && (
                  <div className="mp-kb-idle-note">
                    <strong>{state.stageText || '正在实时求解…'}</strong>
                    <span className="num">本机内核运算中</span>
                  </div>
                )}

                {state.status === 'error' && (
                  <div className="mp-kb-err" role="alert">
                    实测异常：{state.errorText}
                  </div>
                )}

                {state.status === 'done' && state.primary && (
                  <>
                    <div className="mp-kb-headline">
                      <span className="mp-kb-delta-badge num">{headline}</span>
                      <span className="tag ok num">{state.primary.engine}</span>
                    </div>

                    {suite.kind === 'ab' && state.baseline ? (
                      <div className="mp-table-scroll">
                        <table className="mp-kb-ab-table num">
                          <thead>
                            <tr>
                              <th>方案</th>
                              <th>{suite.domain === '1d-slitting' ? '换刀 / 开放栈' : '排入件数'}</th>
                              <th>{suite.domain === '1d-slitting' ? '母卷得率' : '面积利用率'}</th>
                              <th>耗时</th>
                            </tr>
                          </thead>
                          <tbody>
                            <tr className="is-primary">
                              <td>{suite.primaryLabel}</td>
                              <td>
                                {suite.domain === '1d-slitting'
                                  ? `${state.primary.estimatedKnifeChanges ?? '—'} 次 / ${
                                      state.primary.maxOpenStacks ?? '—'
                                    } 栈`
                                  : `${state.primary.placedCount} / ${state.primary.requestedCount}`}
                              </td>
                              <td>
                                {state.primary.utilizationPct != null
                                  ? `${fmtN(state.primary.utilizationPct, 2)}%`
                                  : '—'}
                              </td>
                              <td>{formatTiming(state.primary)}</td>
                            </tr>
                            <tr>
                              <td>{suite.baselineLabel || '对照基线'}</td>
                              <td>
                                {suite.domain === '1d-slitting'
                                  ? `${state.baseline.estimatedKnifeChanges ?? '—'} 次 / ${
                                      state.primary.baselineMaxOpenStacks ?? '—'
                                    } 栈`
                                  : `${state.baseline.placedCount} / ${state.baseline.requestedCount}`}
                              </td>
                              <td>
                                {state.baseline.utilizationPct != null
                                  ? `${fmtN(state.baseline.utilizationPct, 2)}%`
                                  : '—'}
                              </td>
                              <td>{formatTiming(state.baseline)}</td>
                            </tr>
                          </tbody>
                        </table>
                      </div>
                    ) : (
                      <div className="mp-kb-throughput-row num">
                        <div className="mp-kb-throughput-cell">
                          <small>排入 / 需求</small>
                          <strong>
                            {state.primary.placedCount} / {state.primary.requestedCount} 件
                          </strong>
                        </div>
                        <div className="mp-kb-throughput-cell">
                          <small>实测面积利用率</small>
                          <strong>
                            {state.primary.utilizationPct != null
                              ? `${fmtN(state.primary.utilizationPct, 2)}%`
                              : '—'}
                          </strong>
                        </div>
                        <div className="mp-kb-throughput-cell">
                          <small>内核实测耗时</small>
                          <strong>{formatTiming(state.primary)}</strong>
                        </div>
                      </div>
                    )}
                  </>
                )}
              </div>

              <div className="mp-kb-card-foot">
                <button
                  type="button"
                  className="btn sm"
                  disabled={anyRunning}
                  onClick={() => handleRunOne(suite)}
                >
                  {state.status === 'done' ? '重新实测' : '立即实测'}
                </button>
                <a
                  className="mp-ghost-btn"
                  href={`#/showcase/${encodeURIComponent(suite.caseId)}`}
                >
                  打开画布详情 →
                </a>
              </div>
            </article>
          );
        })}
      </div>
    </div>
  );
};
