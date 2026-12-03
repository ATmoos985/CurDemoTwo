import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { SCENARIO_SPECS, type BrandScenarioId } from './brandContent';
import { createCurtainScenarioDraw } from './scenes/curtainScene';
import { createGarmentScenarioDraw } from './scenes/garmentScene';
import { createHeroPanoramaDraw } from './scenes/labScene';
import './overview-workshop.css';

type Mode = BrandScenarioId | 'dual';
export const ScenarioBench: React.FC<{
  motionEnabled: boolean;
  mode: Mode;
  onMode: (mode: Mode) => void;
}> = ({ motionEnabled, mode, onMode }) => {
  const [selectedWidths, setSelectedWidths] = useState<Record<BrandScenarioId, number>>({
    garment: SCENARIO_SPECS.garment.defaultWidth,
    curtain: SCENARIO_SPECS.curtain.defaultWidth
  });
  const scenarioId = mode === 'dual' ? 'curtain' : mode;
  const spec = SCENARIO_SPECS[scenarioId];
  const widthMm = selectedWidths[scenarioId];
  const draw = useMemo(() => {
    if (mode === 'dual') return createHeroPanoramaDraw('dual');
    return mode === 'garment' ? createGarmentScenarioDraw(widthMm) : createCurtainScenarioDraw(widthMm);
  }, [mode, widthMm]);
  const widthRatio = mode === 'dual' ? 1 : widthMm / Math.max(...spec.widths);

  return (
    <section className="cp-workshop" id="cp-scenarios" tabIndex={-1} aria-labelledby="cp-scenarios-heading">
      <header className="cp-workshop-heading">
        <h2 id="cp-scenarios-heading">二维排料</h2>
        <div className="cp-workshop-switch" role="group" aria-label="切换服装与窗帘场景">
          {(['curtain', 'garment', 'dual'] as const).map(id => (
            <button key={id} type="button" aria-pressed={mode === id}
              data-testid={`scenario-tab-${id}`} aria-controls="cp-scenario-sample"
              onClick={() => onMode(id)}>
              {id === 'dual' ? '双图对照' : SCENARIO_SPECS[id].tabLabel}
            </button>
          ))}
        </div>
      </header>

      <div className="cp-workshop-bench" id="cp-scenario-sample" data-scenario={mode}>
        <div className="cp-workshop-caption">
          <p>{mode === 'dual' ? '对照衣片曲边拼排与帘片贯通直切。' : spec.summary}</p>
        </div>
        <figure className="cp-workshop-frame">
          {mode !== 'dual' && <figcaption className="cp-workshop-bar">
            <span>示意门幅</span>
            <div className="cp-workshop-widths" role="group" aria-label="切换试算门幅">
              {spec.widths.map(width => (
                <button key={width} type="button" aria-pressed={widthMm === width}
                  onClick={() => setSelectedWidths(prev => ({ ...prev, [scenarioId]: width }))}>
                  {width} mm
                </button>
              ))}
            </div>
          </figcaption>}
          <div className="cp-workshop-bed" style={{ '--bed-fraction': widthRatio } as React.CSSProperties}>
            <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-plot"
              ariaLabel={mode === 'dual' ? '服装与窗帘排料对照图' : `${spec.tabLabel}门幅 ${widthMm} 毫米排样示意`} testId="brand-scenario-canvas" />
          </div>
        </figure>
      </div>
    </section>
  );
};
