import React, { useEffect, useId, useRef, useState } from 'react';
import { NumberInput } from '../../components/ui/NumberInput';
import { requestJSON } from '../../lib/core/api-request.js';
import type { SlittingProbeRequest } from './solverRequestBuilders';

interface ProbeResult {
  currentMinWidthFeasible: boolean | null;
  zeroOverMinWidthMm: number | null;
  complete: boolean;
  bottleneckWidths: number[];
  recommendations: Array<{
    minWidthMm: number;
    rollsLowerBound: number;
    estimatedUtilizationPct: number;
    zeroOverFeasible: boolean;
  }>;
}

function RangeRecommendations({ request, inputError, apply }: {
  request: SlittingProbeRequest | null;
  inputError: string;
  apply: (width: number) => void;
}) {
  const [result, setResult] = useState<ProbeResult | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const active = useRef<AbortController | null>(null);
  useEffect(() => () => active.current?.abort(), []);

  async function probe() {
    if (!request) {
      setError(inputError);
      return;
    }
    active.current?.abort();
    const controller = new AbortController();
    active.current = controller;
    setResult(null);
    setError('');
    setBusy(true);
    try {
      const next = await requestJSON('/api/v2/slitting/probe-range', request, {}, { signal: controller.signal });
      if (!controller.signal.aborted) setResult(next);
    } catch (e) {
      if (!controller.signal.aborted) setError(e instanceof Error ? e.message : '下界探测失败，请重试');
    } finally {
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  const tightest = result?.zeroOverMinWidthMm;
  return (
    <div className="wb-width-probe">
      <button type="button" className="btn sm" onClick={probe} disabled={busy}>
        {busy ? '正在探测…' : '自动推荐下界'}
      </button>
      <div role="status">
        {error && <p>{error}</p>}
        {result && <>
          <p>
            {tightest != null
              ? result.complete ? `零超产松弛可行的最高下界为 ${tightest} mm。` : `已验证松弛下界 ${tightest} mm，时限内尚未确定最高值。`
              : result.complete ? '探测区间内未找到零超产松弛可行下界。' : '时限内未确定零超产下界。'}
            {result.bottleneckWidths.length > 0 && ` 瓶颈宽幅 ${result.bottleneckWidths.join('、')} mm。`}
          </p>
          {result.recommendations.length > 0 && <p>选择档位回填主力下界。车数和得率为连续松弛估计。</p>}
        </>}
      </div>
      {result?.recommendations.map((tier, i, all) => (
        <button type="button" className="btn sm wb-width-tier" key={tier.minWidthMm}
          onClick={() => apply(tier.minWidthMm)}>
          <strong>{i === 0 ? '紧致档' : i === all.length - 1 ? '最少车数档' : '平衡档'} · {tier.minWidthMm} mm</strong>
          <span>理论车数下界 {tier.rollsLowerBound} · 预计得率 {tier.estimatedUtilizationPct.toFixed(1)}%</span>
        </button>
      ))}
    </div>
  );
}

export function SlittingRangeControls({ getProbeRequest, widthMode, minWidthMm, widthStepMm,
  softMinWidthMm, maxTailRolls, setSlitSpec }: {
  getProbeRequest: () => SlittingProbeRequest;
  widthMode: 'FLEXIBLE' | 'FIXED';
  minWidthMm: number;
  widthStepMm: number;
  softMinWidthMm: number | null;
  maxTailRolls: number;
  setSlitSpec: (patch: { slitWidthMode?: 'FLEXIBLE'; slitMinWidthMm?: number; slitSoftMinWidthMm?: number | null; slitMaxTailRolls?: number }) => void;
}) {
  const id = useId();
  let request: SlittingProbeRequest | null = null;
  let inputError = '';
  try { request = getProbeRequest(); }
  catch (e) { inputError = e instanceof Error ? e.message : '请核对分切参数'; }

  return <>
    <RangeRecommendations key={request ? JSON.stringify(request) : inputError}
      request={request} inputError={inputError} apply={(width) => setSlitSpec({
        slitMinWidthMm: width,
        ...(softMinWidthMm != null && softMinWidthMm > width ? { slitSoftMinWidthMm: width } : {}),
        ...(widthMode === 'FIXED' && width < minWidthMm ? { slitWidthMode: 'FLEXIBLE' } : {})
      })} />
    <div className="wb-param-fold">
      <input type="checkbox" id={id} aria-controls={id + '-fields'} checked={softMinWidthMm != null}
        onChange={(event) => setSlitSpec({ slitSoftMinWidthMm: event.target.checked
          ? (minWidthMm > widthStepMm ? minWidthMm - widthStepMm : minWidthMm) : null })} />
      <label htmlFor={id}>尾单软收尾</label>
      <div className="wb-param-grid-2" id={id + '-fields'} hidden={softMinWidthMm == null}>
        {softMinWidthMm != null && <>
          <label className="wb-field" htmlFor={id + '-floor'}>
            <span>收尾下限（mm）</span>
            <NumberInput id={id + '-floor'} min={1} max={minWidthMm} integer value={softMinWidthMm}
              className="field num" onValueChange={(v) => setSlitSpec({ slitSoftMinWidthMm: v })} />
          </label>
          <label className="wb-field" htmlFor={id + '-cap'}>
            <span>最大收尾车数</span>
            <NumberInput id={id + '-cap'} min={0} max={20} integer value={maxTailRolls}
              className="field num" onValueChange={(v) => setSlitSpec({ slitMaxTailRolls: v })} />
          </label>
        </>}
      </div>
    </div>
  </>;
}
