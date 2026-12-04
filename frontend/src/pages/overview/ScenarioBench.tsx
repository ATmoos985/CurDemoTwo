import React, { useEffect, useMemo, useState } from 'react';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import { BrandCanvas } from './BrandCanvas';
import { SCENARIO_SPECS, type BrandScenarioId } from './brandContent';
import { createCurtainScenarioDraw } from './scenes/curtainScene';
import { createGarmentScenarioDraw } from './scenes/garmentScene';
import { createHeroPanoramaDraw } from './scenes/labScene';
import { createRollScenarioDraw } from './scenes/rollSlittingScene';
import { createSteelScenarioDraw } from './scenes/steelScene';
import './overview-workshop.css';

type TextileMode = BrandScenarioId | 'dual';
type SteelMode = 'laser' | 'coedge' | 'dual';
type RollMode = 'film' | 'batch' | 'dual';

export const ScenarioBench: React.FC<{
  motionEnabled: boolean;
  mode: TextileMode;
  onMode: (mode: TextileMode) => void;
  sceneId?: OverviewSceneId;
}> = ({ motionEnabled, mode, onMode, sceneId = 'textile' }) => {
  const [selectedWidths, setSelectedWidths] = useState<Record<BrandScenarioId, number>>({
    garment: SCENARIO_SPECS.garment.defaultWidth,
    curtain: SCENARIO_SPECS.curtain.defaultWidth
  });
  const [steelMode, setSteelMode] = useState<SteelMode>('laser');
  const [steelWidth, setSteelWidth] = useState<number>(1500);
  const [rollMode, setRollMode] = useState<RollMode>('film');
  const [rollWidth, setRollWidth] = useState<number>(4600);

  useEffect(() => {
    setSteelMode('laser');
    setRollMode('film');
  }, [sceneId]);

  const textileScenarioId = mode === 'dual' ? 'curtain' : mode;
  const textileSpec = SCENARIO_SPECS[textileScenarioId];
  const textileWidthMm = selectedWidths[textileScenarioId];

  const draw = useMemo(() => {
    if (sceneId === 'sheet-metal') {
      return createSteelScenarioDraw(steelMode, steelWidth);
    }
    if (sceneId === 'roll-slitting') {
      return createRollScenarioDraw(rollMode, rollWidth);
    }
    if (mode === 'dual') return createHeroPanoramaDraw('dual');
    return mode === 'garment'
      ? createGarmentScenarioDraw(textileWidthMm)
      : createCurtainScenarioDraw(textileWidthMm);
  }, [sceneId, mode, textileWidthMm, steelMode, steelWidth, rollMode, rollWidth]);

  if (sceneId === 'sheet-metal') {
    const widths = [1250, 1500, 1800];
    const ratio = steelMode === 'dual' ? 1 : steelWidth / 1800;
    const summary =
      steelMode === 'dual'
        ? '对照带孔异形激光套料与不锈钢机箱共边直切。'
        : steelMode === 'laser'
        ? '冷轧整板四边留边 5 mm，带孔法兰、L 形座与梯形肋板紧致嵌合，同步规划引入线与热分散。'
        : '不锈钢机箱门板与侧板启用高权重共边切割，共享直边减少激光穿孔次数。';
    return (
      <section className="cp-workshop" id="cp-scenarios" tabIndex={-1} aria-labelledby="cp-scenarios-heading">
        <header className="cp-workshop-heading">
          <h2 id="cp-scenarios-heading">钣金激光套料</h2>
          <div className="cp-workshop-switch" role="group" aria-label="切换钣金激光与共边场景">
            {([
              ['laser', '带孔异形激光'],
              ['coedge', '机箱共边直切'],
              ['dual', '双图对照']
            ] as const).map(([id, label]) => (
              <button key={id} type="button" aria-pressed={steelMode === id}
                data-testid={`scenario-tab-steel-${id}`} aria-controls="cp-scenario-sample"
                onClick={() => setSteelMode(id)}>
                {label}
              </button>
            ))}
          </div>
        </header>
        <div className="cp-workshop-bench" id="cp-scenario-sample" data-scenario={steelMode}>
          <div className="cp-workshop-caption"><p>{summary}</p></div>
          <figure className="cp-workshop-frame">
            {steelMode !== 'dual' && <figcaption className="cp-workshop-bar">
              <span>示意板幅</span>
              <div className="cp-workshop-widths" role="group" aria-label="切换钢板幅宽">
                {widths.map(w => (
                  <button key={w} type="button" aria-pressed={steelWidth === w} onClick={() => setSteelWidth(w)}>
                    {w} mm
                  </button>
                ))}
              </div>
            </figcaption>}
            <div className="cp-workshop-bed" style={{ '--bed-fraction': ratio } as React.CSSProperties}>
              <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-plot"
                ariaLabel={steelMode === 'dual' ? '激光异形与共边直切对照图' : `钣金板幅 ${steelWidth} 毫米套料示意`}
                testId="brand-scenario-canvas" />
            </div>
          </figure>
          <a className="cp-slit-case-link" href="#/showcase/SHEET_METAL_LASER">打开激光套料算例 <span aria-hidden="true">↗</span></a>
        </div>
      </section>
    );
  }

  if (sceneId === 'roll-slitting') {
    const widths = [3800, 4200, 4600];
    const ratio = rollMode === 'dual' ? 1 : rollWidth / 4600;
    const summary =
      rollMode === 'dual'
        ? '对照宽幅母卷单车刀位排布与多订单卷长分组压车。'
        : rollMode === 'film'
        ? '按母卷幅宽扣除左右 100 mm 固定切边，将不同宽度客户订单组合成高满幅单车刀组。'
        : '自动按卷长与表面处理分组，对 50 条宽幅订单执行合卷搭切并控制收尾车数。';
    return (
      <section className="cp-workshop" id="cp-scenarios" tabIndex={-1} aria-labelledby="cp-scenarios-heading">
        <header className="cp-workshop-heading">
          <h2 id="cp-scenarios-heading">宽幅卷材组合</h2>
          <div className="cp-workshop-switch" role="group" aria-label="切换卷材分切视图">
            {([
              ['film', '光学膜母卷'],
              ['batch', '多单合卷分组'],
              ['dual', '双图对照']
            ] as const).map(([id, label]) => (
              <button key={id} type="button" aria-pressed={rollMode === id}
                data-testid={`scenario-tab-roll-${id}`} aria-controls="cp-scenario-sample"
                onClick={() => setRollMode(id)}>
                {label}
              </button>
            ))}
          </div>
        </header>
        <div className="cp-workshop-bench" id="cp-scenario-sample" data-scenario={rollMode}>
          <div className="cp-workshop-caption"><p>{summary}</p></div>
          <figure className="cp-workshop-frame">
            {rollMode === 'film' && <figcaption className="cp-workshop-bar">
              <span>母卷幅宽</span>
              <div className="cp-workshop-widths" role="group" aria-label="切换母卷幅宽">
                {widths.map(w => (
                  <button key={w} type="button" aria-pressed={rollWidth === w} onClick={() => setRollWidth(w)}>
                    {w} mm
                  </button>
                ))}
              </div>
            </figcaption>}
            <div className="cp-workshop-bed" style={{ '--bed-fraction': ratio } as React.CSSProperties}>
              <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-plot"
                ariaLabel={rollMode === 'dual' ? '宽幅母卷与多单合卷对照图' : `光学膜母卷 ${rollWidth} 毫米分切示意`}
                testId="brand-scenario-canvas" />
            </div>
          </figure>
          <a className="cp-slit-case-link" href="#/showcase/film-real-1">打开大批量分切算例 <span aria-hidden="true">↗</span></a>
        </div>
      </section>
    );
  }

  const widthRatio = mode === 'dual' ? 1 : textileWidthMm / Math.max(...textileSpec.widths);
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
          <p>{mode === 'dual' ? '对照衣片曲边拼排与帘片贯通直切。' : textileSpec.summary}</p>
        </div>
        <figure className="cp-workshop-frame">
          {mode !== 'dual' && <figcaption className="cp-workshop-bar">
            <span>示意门幅</span>
            <div className="cp-workshop-widths" role="group" aria-label="切换试算门幅">
              {textileSpec.widths.map(width => (
                <button key={width} type="button" aria-pressed={textileWidthMm === width}
                  onClick={() => setSelectedWidths(prev => ({ ...prev, [textileScenarioId]: width }))}>
                  {width} mm
                </button>
              ))}
            </div>
          </figcaption>}
          <div className="cp-workshop-bed" style={{ '--bed-fraction': widthRatio } as React.CSSProperties}>
            <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-plot"
              ariaLabel={mode === 'dual' ? '服装与窗帘排料对照图' : `${textileSpec.tabLabel}门幅 ${textileWidthMm} 毫米排样示意`} testId="brand-scenario-canvas" />
          </div>
        </figure>
      </div>
    </section>
  );
};
