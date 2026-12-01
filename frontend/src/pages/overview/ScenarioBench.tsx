import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { SCENARIO_SPECS, type BrandScenarioId } from './brandContent';
import { createCurtainScenarioDraw } from './scenes/curtainScene';
import { createGarmentScenarioDraw } from './scenes/garmentScene';

interface ScenarioBenchProps {
  motionEnabled: boolean;
}

export const ScenarioBench: React.FC<ScenarioBenchProps> = ({ motionEnabled }) => {
  const [scenarioId, setScenarioId] = useState<BrandScenarioId>('curtain');
  const [selectedWidths, setSelectedWidths] = useState<Record<BrandScenarioId, number>>({
    garment: SCENARIO_SPECS.garment.defaultWidth,
    curtain: SCENARIO_SPECS.curtain.defaultWidth
  });

  const active = SCENARIO_SPECS[scenarioId];
  const widthMm = selectedWidths[scenarioId];

  const drawScenario = useMemo(
    () =>
      scenarioId === 'garment'
        ? createGarmentScenarioDraw(widthMm)
        : createCurtainScenarioDraw(widthMm),
    [scenarioId, widthMm]
  );

  return (
    <section
      className="cp-brand-section cp-brand-scenarios"
      id="cp-scenarios"
      tabIndex={-1}
      aria-labelledby="cp-scenarios-heading"
    >
      <div className="cp-brand-section-head">
        <div>
          <span className="cp-brand-kicker" lang="en">
            DUAL TEXTILE BENCHMARK
          </span>
          <h2 id="cp-scenarios-heading">服装与窗帘双场景对标</h2>
        </div>

        <div className="cp-brand-seg cp-brand-seg-lg" role="group" aria-label="切换服装与窗帘场景">
          {(['curtain', 'garment'] as const).map(id => {
            const spec = SCENARIO_SPECS[id];
            return (
              <button
                key={id}
                type="button"
                className="cp-brand-seg-btn"
                aria-pressed={scenarioId === id}
                onClick={() => setScenarioId(id)}
                data-testid={`scenario-tab-${id}`}
              >
                {spec.tabLabel}
              </button>
            );
          })}
        </div>
      </div>

      <div className="cp-brand-spread" data-scenario={scenarioId}>
        <div className="cp-brand-narrative">
          <div className="cp-brand-pain-block">
            <span className="cp-brand-badge">痛点与解法 · {active.englishTag}</span>
            <h3>{active.painTitle}</h3>
            <p>{active.painCopy}</p>
          </div>

          <div className="cp-brand-resolution-block">
            <h4>{active.resolutionTitle}</h4>
            <p>{active.resolutionCopy}</p>
          </div>

          <ol className="cp-brand-points">
            {active.points.map(pt => (
              <li key={pt.code}>
                <span className="cp-brand-point-num" aria-hidden="true">
                  {pt.code}
                </span>
                <div>
                  <strong>{pt.title}</strong>
                  <p>{pt.detail}</p>
                </div>
              </li>
            ))}
          </ol>
        </div>

        <div className="cp-brand-stage-frame">
          <div className="cp-brand-stage-toolbar">
            <span className="cp-brand-mono-tag">标定门幅：{widthMm} mm</span>
            <div className="cp-brand-width-group" role="group" aria-label="切换试算门幅">
              {active.widths.map(w => (
                <button
                  key={w}
                  type="button"
                  className="cp-brand-chip-btn"
                  aria-pressed={widthMm === w}
                  onClick={() => setSelectedWidths(prev => ({ ...prev, [scenarioId]: w }))}
                >
                  {w} mm
                </button>
              ))}
            </div>
          </div>

          <div className="cp-brand-stage-box">
            <BrandCanvas
              draw={drawScenario}
              motionEnabled={motionEnabled}
              className="cp-brand-canvas cp-brand-canvas-scenario"
              ariaLabel={`${active.tabLabel}门幅 ${widthMm} 毫米排样演示`}
              testId="brand-scenario-canvas"
            />
          </div>
        </div>
      </div>
    </section>
  );
};
