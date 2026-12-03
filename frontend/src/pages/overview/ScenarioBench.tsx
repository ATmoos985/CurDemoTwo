import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { SCENARIO_SPECS, type BrandScenarioId } from './brandContent';
import { createCurtainScenarioDraw } from './scenes/curtainScene';
import { createGarmentScenarioDraw } from './scenes/garmentScene';
import './overview-workshop.css';

export const ScenarioBench: React.FC<{ motionEnabled: boolean }> = ({ motionEnabled }) => {
  const [scenarioId, setScenarioId] = useState<BrandScenarioId>('curtain');
  const [selectedWidths, setSelectedWidths] = useState<Record<BrandScenarioId, number>>({
    garment: SCENARIO_SPECS.garment.defaultWidth,
    curtain: SCENARIO_SPECS.curtain.defaultWidth
  });
  const spec = SCENARIO_SPECS[scenarioId];
  const widthMm = selectedWidths[scenarioId];
  const draw = useMemo(() => scenarioId === 'garment'
    ? createGarmentScenarioDraw(widthMm)
    : createCurtainScenarioDraw(widthMm), [scenarioId, widthMm]);
  const widthRatio = widthMm / Math.max(...spec.widths);

  return (
    <section className="cp-workshop" id="cp-scenarios" tabIndex={-1} aria-labelledby="cp-scenarios-heading">
      <header className="cp-workshop-heading">
        <h2 id="cp-scenarios-heading">二维排料</h2>
        <div className="cp-workshop-switch" role="group" aria-label="切换服装与窗帘场景">
          {(['curtain', 'garment'] as const).map(id => (
            <button key={id} type="button" aria-pressed={scenarioId === id}
              data-testid={`scenario-tab-${id}`} aria-controls="cp-scenario-sample"
              onClick={() => setScenarioId(id)}>
              {SCENARIO_SPECS[id].tabLabel}
            </button>
          ))}
        </div>
      </header>

      <div className="cp-workshop-bench" id="cp-scenario-sample" data-scenario={scenarioId}>
        <div className="cp-workshop-caption">
          <h3>{spec.title}</h3>
          <p>{spec.summary}</p>
          <dl className="cp-workshop-specs">
            <div><dt>排法</dt><dd>{spec.technique}</dd></div>
            <div><dt>约束</dt><dd>{spec.constraint}</dd></div>
          </dl>
        </div>
        <figure className="cp-workshop-frame">
          <figcaption className="cp-workshop-bar">
            <span>示意门幅</span>
            <div className="cp-workshop-widths" role="group" aria-label="切换试算门幅">
              {spec.widths.map(width => (
                <button key={width} type="button" aria-pressed={widthMm === width}
                  onClick={() => setSelectedWidths(prev => ({ ...prev, [scenarioId]: width }))}>
                  {width} mm
                </button>
              ))}
            </div>
          </figcaption>
          <div className="cp-workshop-bed" style={{ '--bed-fraction': widthRatio } as React.CSSProperties}>
            <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-plot"
              ariaLabel={`${spec.tabLabel}门幅 ${widthMm} 毫米排样示意`} testId="brand-scenario-canvas" />
          </div>
        </figure>
      </div>
    </section>
  );
};
