import React, { useEffect, useMemo, useState } from 'react';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import { BrandCanvas } from './BrandCanvas';
import type { LabStepId } from './brandContent';
import { createLabStageDraw } from './scenes/labScene';
import { createRollLabDraw, type RollLabStepId } from './scenes/rollSlittingScene';
import { createSteelLabDraw, type SteelLabStepId } from './scenes/steelScene';
import './overview-workshop.css';

const textileRules: { id: LabStepId; title: string; instruction: string }[] = [
  { id: 'defect', title: '疵点避让', instruction: '切换缓冲区，比较裁片到织疵的距离。' },
  { id: 'grain', title: '经向锁定', instruction: '改变右袖片的方向，查看两片的拼排方式。' },
  { id: 'collision', title: '碰撞检查', instruction: '移动裁片，观察两片重叠时的标记。' },
  { id: 'remnant', title: '余料复用', instruction: '主件排好后，剩余空间可用来裁袋布或绑带。' }
];

const steelRules: { id: SteelLabStepId; title: string; instruction: string }[] = [
  { id: 'leadin', title: '引入线避障', instruction: '切换 3 mm 引入线校验，防止穿孔点碰伤相邻件。' },
  { id: 'thermal', title: '热分散半径', instruction: '开启 40 mm 热影响分散，避免局部连续穿孔变形。' },
  { id: 'collision', title: '共边与碰撞', instruction: '拖动机箱门板，观察共边贴合与干涉拦截状态。' },
  { id: 'remnant', title: '四边留边', instruction: '四边各留 5 mm 夹持安全区，达标整块余板自动回库。' }
];

const rollRules: { id: RollLabStepId; title: string; instruction: string }[] = [
  { id: 'trim', title: '切边与余宽', instruction: '切换左右 100 mm 固定切边，观察有效可用幅宽变化。' },
  { id: 'group', title: '卷长表面分组', instruction: '仅同卷长、同表面处理的订单合卷搭切，禁止跨工艺混切。' },
  { id: 'blade', title: '刀距与细边', instruction: '移动圆刀位置，测试最小物理刀距与危险细边丝禁区预警。' },
  { id: 'overcap', title: '超产与收尾', instruction: '在 30 卷超产上限内压缩尾卷车数，减少换刀次数。' }
];

export const CapabilityLab: React.FC<{ motionEnabled: boolean; sceneId?: OverviewSceneId }> = ({
  motionEnabled,
  sceneId = 'textile'
}) => {
  const [activeStep, setActiveStep] = useState<LabStepId>('defect');
  const [defectClearance, setDefectClearance] = useState(true);
  const [allowHalfTurn, setAllowHalfTurn] = useState(false);
  const [collisionProbe, setCollisionProbe] = useState(32);

  const [steelStep, setSteelStep] = useState<SteelLabStepId>('leadin');
  const [leadInEnabled, setLeadInEnabled] = useState(true);
  const [thermalSpread, setThermalSpread] = useState(true);
  const [steelProbe, setSteelProbe] = useState(46);

  const [rollStep, setRollStep] = useState<RollLabStepId>('trim');
  const [fixedTrim, setFixedTrim] = useState(true);
  const [strictGroup, setStrictGroup] = useState(true);
  const [bladeProbe, setBladeProbe] = useState(42);

  useEffect(() => {
    setActiveStep('defect');
    setSteelStep('leadin');
    setRollStep('trim');
  }, [sceneId]);

  const draw = useMemo(() => {
    if (sceneId === 'sheet-metal') {
      return createSteelLabDraw(steelStep, { leadInEnabled, thermalSpread, collisionProbe: steelProbe });
    }
    if (sceneId === 'roll-slitting') {
      return createRollLabDraw(rollStep, { fixedTrim, strictGroup, bladeProbe });
    }
    return createLabStageDraw(activeStep, { defectClearance, allowHalfTurn, collisionProbe });
  }, [
    sceneId,
    activeStep, defectClearance, allowHalfTurn, collisionProbe,
    steelStep, leadInEnabled, thermalSpread, steelProbe,
    rollStep, fixedTrim, strictGroup, bladeProbe
  ]);

  if (sceneId === 'sheet-metal') {
    const current = steelRules.find(r => r.id === steelStep)!;
    return (
      <section className="cp-workshop" id="cp-capability-lab" tabIndex={-1} aria-labelledby="cp-lab-heading">
        <header className="cp-workshop-heading"><h2 id="cp-lab-heading">激光工艺检查</h2></header>
        <div className="cp-workshop-lab">
          <div className="cp-workshop-rule-list" role="group" aria-label="选择激光工艺演示">
            {steelRules.map(rule => (
              <button key={rule.id} type="button" aria-pressed={steelStep === rule.id}
                aria-controls="cp-lab-panel" onClick={() => setSteelStep(rule.id)}>
                {rule.title}<span aria-hidden="true">↗</span>
              </button>
            ))}
          </div>
          <figure className="cp-workshop-frame" id="cp-lab-panel">
            <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-lab-plot"
              ariaLabel={`${current.title}工艺交互画布`} testId="brand-lab-canvas" />
            <figcaption className="cp-workshop-lab-controls">
              <span>{current.instruction}</span>
              {steelStep === 'leadin' && (
                <button type="button" className="cp-workshop-toggle" aria-pressed={leadInEnabled}
                  onClick={() => setLeadInEnabled(v => !v)}>
                  <i aria-hidden="true" />3 mm 引入线校验
                </button>
              )}
              {steelStep === 'thermal' && (
                <button type="button" className="cp-workshop-toggle" aria-pressed={thermalSpread}
                  onClick={() => setThermalSpread(v => !v)}>
                  <i aria-hidden="true" />40 mm 热分散
                </button>
              )}
              {steelStep === 'collision' && (
                <input type="range" min={0} max={100} value={steelProbe}
                  onChange={e => setSteelProbe(Number(e.target.value))} aria-label="调整钢板零件位置" />
              )}
            </figcaption>
          </figure>
        </div>
      </section>
    );
  }

  if (sceneId === 'roll-slitting') {
    const current = rollRules.find(r => r.id === rollStep)!;
    return (
      <section className="cp-workshop" id="cp-capability-lab" tabIndex={-1} aria-labelledby="cp-lab-heading">
        <header className="cp-workshop-heading"><h2 id="cp-lab-heading">分切约束检查</h2></header>
        <div className="cp-workshop-lab">
          <div className="cp-workshop-rule-list" role="group" aria-label="选择分切约束演示">
            {rollRules.map(rule => (
              <button key={rule.id} type="button" aria-pressed={rollStep === rule.id}
                aria-controls="cp-lab-panel" onClick={() => setRollStep(rule.id)}>
                {rule.title}<span aria-hidden="true">↗</span>
              </button>
            ))}
          </div>
          <figure className="cp-workshop-frame" id="cp-lab-panel">
            <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-lab-plot"
              ariaLabel={`${current.title}约束交互画布`} testId="brand-lab-canvas" />
            <figcaption className="cp-workshop-lab-controls">
              <span>{current.instruction}</span>
              {rollStep === 'trim' && (
                <button type="button" className="cp-workshop-toggle" aria-pressed={fixedTrim}
                  onClick={() => setFixedTrim(v => !v)}>
                  <i aria-hidden="true" />100 mm 左右切边
                </button>
              )}
              {rollStep === 'group' && (
                <button type="button" className="cp-workshop-toggle" aria-pressed={strictGroup}
                  onClick={() => setStrictGroup(v => !v)}>
                  <i aria-hidden="true" />同卷长表面分组
                </button>
              )}
              {rollStep === 'blade' && (
                <input type="range" min={0} max={100} value={bladeProbe}
                  onChange={e => setBladeProbe(Number(e.target.value))} aria-label="调整分切圆刀间距" />
              )}
            </figcaption>
          </figure>
        </div>
      </section>
    );
  }

  const current = textileRules.find(rule => rule.id === activeStep)!;
  return (
    <section className="cp-workshop" id="cp-capability-lab" tabIndex={-1} aria-labelledby="cp-lab-heading">
      <header className="cp-workshop-heading"><h2 id="cp-lab-heading">工艺检查</h2></header>
      <div className="cp-workshop-lab">
        <div className="cp-workshop-rule-list" role="group" aria-label="选择工艺演示">
          {textileRules.map(rule => (
            <button key={rule.id} type="button" aria-pressed={activeStep === rule.id}
              aria-controls="cp-lab-panel" onClick={() => setActiveStep(rule.id)}>
              {rule.title}<span aria-hidden="true">↗</span>
            </button>
          ))}
        </div>
        <figure className="cp-workshop-frame" id="cp-lab-panel">
          <BrandCanvas draw={draw} motionEnabled={motionEnabled} className="cp-workshop-lab-plot"
            ariaLabel={`${current.title}工艺交互画布`} testId="brand-lab-canvas" />
          <figcaption className="cp-workshop-lab-controls">
            <span>{current.instruction}</span>
            {activeStep === 'defect' && (
              <button type="button" className="cp-workshop-toggle" aria-pressed={defectClearance}
                onClick={() => setDefectClearance(enabled => !enabled)}>
                <i aria-hidden="true" />20 mm 避疵缓冲
              </button>
            )}
            {activeStep === 'grain' && (
              <div className="cp-workshop-widths" role="group" aria-label="经向旋转规则">
                <button type="button" aria-pressed={!allowHalfTurn} onClick={() => setAllowHalfTurn(false)}>锁定 0°</button>
                <button type="button" aria-pressed={allowHalfTurn} onClick={() => setAllowHalfTurn(true)}>允许 180°</button>
              </div>
            )}
            {activeStep === 'collision' && (
              <input type="range" min={0} max={100} value={collisionProbe}
                onChange={e => setCollisionProbe(Number(e.target.value))} aria-label="手调裁片横向位置" />
            )}
          </figcaption>
        </figure>
      </div>
    </section>
  );
};
