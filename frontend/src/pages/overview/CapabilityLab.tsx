import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import type { LabStepId } from './brandContent';
import { createLabStageDraw } from './scenes/labScene';
import './overview-workshop.css';

const rules: { id: LabStepId; title: string; instruction: string }[] = [
  { id: 'defect', title: '疵点避让', instruction: '切换缓冲区，比较裁片到织疵的距离。' },
  { id: 'grain', title: '经向锁定', instruction: '改变右袖片的方向，查看两片的拼排方式。' },
  { id: 'collision', title: '碰撞检查', instruction: '移动裁片，观察两片重叠时的标记。' },
  { id: 'remnant', title: '余料复用', instruction: '主件排好后，剩余空间可用来裁袋布或绑带。' }
];

export const CapabilityLab: React.FC<{ motionEnabled: boolean }> = ({ motionEnabled }) => {
  const [activeStep, setActiveStep] = useState<LabStepId>('defect');
  const [defectClearance, setDefectClearance] = useState(true);
  const [allowHalfTurn, setAllowHalfTurn] = useState(false);
  const [collisionProbe, setCollisionProbe] = useState(32);
  const current = rules.find(rule => rule.id === activeStep)!;
  const draw = useMemo(() => createLabStageDraw(activeStep, { defectClearance, allowHalfTurn, collisionProbe }),
    [activeStep, defectClearance, allowHalfTurn, collisionProbe]);

  return (
    <section className="cp-workshop" id="cp-capability-lab" tabIndex={-1} aria-labelledby="cp-lab-heading">
      <header className="cp-workshop-heading"><h2 id="cp-lab-heading">工艺检查</h2></header>
      <div className="cp-workshop-lab">
        <div className="cp-workshop-rule-list" role="group" aria-label="选择工艺演示">
          {rules.map(rule => (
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
