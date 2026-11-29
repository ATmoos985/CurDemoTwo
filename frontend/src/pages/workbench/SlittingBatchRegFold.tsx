import React, { useMemo } from 'react';
import type { SlittingBatchRegularizationMode, SlittingOrderLine } from '../../store/studioTypes';
import { NumberInput } from '../../components/ui/NumberInput';
import {
  DEFAULT_MAX_EXTRA_ROLLS,
  DEFAULT_MIN_REPETITIONS_PER_PATTERN,
  estimateEvenHalfspaceMinOverproduction
} from './slittingBatchRegUtils';

export interface SlittingBatchRegFoldProps {
  mode: SlittingBatchRegularizationMode;
  minRepetitionsPerPattern: number;
  maxExtraRolls: number;
  slitOverCap: number;
  slitOrders: SlittingOrderLine[];
  slitFixedLengthMm: number;
  setSlitSpec: (spec: Record<string, any>) => void;
}

const MODE_OPTIONS: Array<{
  id: SlittingBatchRegularizationMode;
  label: string;
  desc: string;
}> = [
  {
    id: 'OFF',
    label: '关闭',
    desc: '标准精确解，不附加批量规整约束（默认）'
  },
  {
    id: 'ZERO_OVER_EVEN',
    label: '零超产规整',
    desc: '保持 0 超产，利用 GF(2) 奇偶分解 + 偶数半空间大幅消除奇数与零碎换刀'
  },
  {
    id: 'EVEN_HALFSPACE',
    label: '全偶数极简',
    desc: '允许在超产上限内最小凑偶，达成 0 奇数车、0 零碎车且换刀组数极少'
  }
];

function snapToEvenRange(value: number): number {
  const floored = Math.floor(Number(value) || DEFAULT_MIN_REPETITIONS_PER_PATTERN);
  const clamped = Math.max(2, Math.min(50, floored));
  return clamped % 2 === 0 ? clamped : Math.min(50, clamped + 1);
}

export const SlittingBatchRegFold: React.FC<SlittingBatchRegFoldProps> = ({
  mode,
  minRepetitionsPerPattern,
  maxExtraRolls,
  slitOverCap,
  slitOrders,
  slitFixedLengthMm,
  setSlitSpec
}) => {
  const active = mode !== 'OFF';
  const effectiveMinReps = snapToEvenRange(minRepetitionsPerPattern);

  const evenEstimate = useMemo(() => {
    if (mode !== 'EVEN_HALFSPACE') return null;
    return estimateEvenHalfspaceMinOverproduction(
      slitOrders,
      effectiveMinReps,
      slitFixedLengthMm
    );
  }, [mode, slitOrders, effectiveMinReps, slitFixedLengthMm]);

  const overCapShortfall =
    evenEstimate != null && evenEstimate.minOverproductionRolls > slitOverCap;

  const summarySuffix = !active
    ? '（默认关闭）'
    : mode === 'ZERO_OVER_EVEN'
    ? ` · 零超产 ≥${effectiveMinReps}车`
    : ` · 全偶 ≥${effectiveMinReps}车`;

  return (
    <details className="wb-param-fold" open={active || undefined}>
      <summary>
        <span>
          批量规整（去奇数 / 去零碎）
          {summarySuffix}
        </span>
      </summary>
      <div className="slit-breg-body">
        <div
          className="slit-breg-seg"
          role="radiogroup"
          aria-label="一维批量规整模式"
        >
          {MODE_OPTIONS.map((opt) => {
            const checked = mode === opt.id;
            return (
              <button
                key={opt.id}
                type="button"
                role="radio"
                aria-checked={checked}
                title={opt.desc}
                className={`slit-breg-opt${checked ? ' is-active' : ''}`}
                onClick={() =>
                  setSlitSpec({
                    slitBatchRegularizationMode: opt.id,
                    ...(opt.id !== 'OFF'
                      ? {
                          slitMinRepetitionsPerPattern: effectiveMinReps,
                          slitMaxExtraRolls: Math.max(
                            0,
                            Math.min(
                              100,
                              Math.floor(Number(maxExtraRolls ?? DEFAULT_MAX_EXTRA_ROLLS))
                            )
                          )
                        }
                      : {})
                  })
                }
              >
                {opt.label}
              </button>
            );
          })}
        </div>

        {active && (
          <div className="wb-param-grid-2">
            <label
              className="wb-field"
              title="偶数半空间每组最小重复车数（2–50 的偶数，默认 4 车，彻底杜绝 1~3 车零碎换刀）"
            >
              <span>单组最小批量（偶）</span>
              <div className="wb-input-unit">
                <NumberInput
                  min={2}
                  max={50}
                  step={2}
                  fallback={DEFAULT_MIN_REPETITIONS_PER_PATTERN}
                  integer
                  className="field num"
                  value={effectiveMinReps}
                  onValueChange={(v) =>
                    setSlitSpec({ slitMinRepetitionsPerPattern: snapToEvenRange(v) })
                  }
                />
                <em>车</em>
              </div>
            </label>
            <label
              className="wb-field"
              title="允许总车数相对理论最优下界最多微涨 N 车（0–100，默认 0 车严守最高利用率；如需进一步压少换刀组数可手动调至 1–3 车）"
            >
              <span>允许微涨车数</span>
              <div className="wb-input-unit">
                <NumberInput
                  min={0}
                  max={100}
                  fallback={DEFAULT_MAX_EXTRA_ROLLS}
                  integer
                  className="field num"
                  value={maxExtraRolls}
                  onValueChange={(v) =>
                    setSlitSpec({
                      slitMaxExtraRolls: Math.max(0, Math.min(100, Math.floor(v)))
                    })
                  }
                />
                <em>车</em>
              </div>
            </label>
          </div>
        )}

        {overCapShortfall && evenEstimate && (
          <div className="slit-breg-warn" role="status">
            <div className="slit-breg-warn-text">
              全偶数凑整至少需超产 <b className="num">{evenEstimate.minOverproductionRolls}</b> 卷
              {evenEstimate.oddWidthGroupCount > 0
                ? `（含 ${evenEstimate.oddWidthGroupCount} 组奇数宽幅）`
                : ''}
              ，高于当前超产上限 <b className="num">{slitOverCap}</b> 卷，否则将自动回退标准解。
            </div>
            <button
              type="button"
              className="btn sm slit-breg-fix-btn"
              onClick={() =>
                setSlitSpec({ slitOverCap: evenEstimate.minOverproductionRolls })
              }
            >
              一键补足超产上限（{evenEstimate.minOverproductionRolls} 卷）
            </button>
          </div>
        )}
      </div>
    </details>
  );
};
