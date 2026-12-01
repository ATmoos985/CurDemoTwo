import React, { useMemo, useState } from 'react';
import { BrandCanvas } from './BrandCanvas';
import { LAB_SPECS, type LabStepId } from './brandContent';
import { createLabStageDraw } from './scenes/labScene';

interface CapabilityLabProps {
  motionEnabled: boolean;
}

export const CapabilityLab: React.FC<CapabilityLabProps> = ({ motionEnabled }) => {
  const [activeStep, setActiveStep] = useState<LabStepId>('defect');
  const [defectClearance, setDefectClearance] = useState(true);
  const [allowHalfTurn, setAllowHalfTurn] = useState(false);
  const [collisionProbe, setCollisionProbe] = useState(32);

  const currentSpec = LAB_SPECS.find(item => item.id === activeStep) ?? LAB_SPECS[0];

  const drawLab = useMemo(
    () =>
      createLabStageDraw(activeStep, {
        defectClearance,
        allowHalfTurn,
        collisionProbe
      }),
    [activeStep, defectClearance, allowHalfTurn, collisionProbe]
  );

  return (
    <section
      className="cp-brand-section cp-brand-lab"
      id="cp-capability-lab"
      tabIndex={-1}
      aria-labelledby="cp-lab-heading"
    >
      <div className="cp-brand-section-head">
        <div>
          <span className="cp-brand-kicker" lang="en">
            PRECISION CRAFT LAB
          </span>
          <h2 id="cp-lab-heading">四项核心工艺与防呆验证</h2>
        </div>
        <span className="cp-brand-folio" aria-hidden="true">
          {currentSpec.code} / 04
        </span>
      </div>

      <div className="cp-brand-lab-tabs" role="tablist" aria-label="选择防呆工艺演示">
        {LAB_SPECS.map(item => (
          <button
            key={item.id}
            type="button"
            role="tab"
            className="cp-brand-lab-tab"
            aria-selected={activeStep === item.id}
            aria-controls="cp-lab-panel"
            onClick={() => setActiveStep(item.id)}
          >
            <span className="cp-brand-lab-code">{item.code}</span>
            <span className="cp-brand-lab-title">{item.title}</span>
          </button>
        ))}
      </div>

      <div className="cp-brand-lab-panel" id="cp-lab-panel" role="tabpanel">
        <div className="cp-brand-lab-copy">
          <span className="cp-brand-mono-tag" lang="en">
            {currentSpec.english}
          </span>
          <h3>{currentSpec.title}</h3>
          <p>{currentSpec.summary}</p>
          <p className="cp-brand-rule-note">{currentSpec.ruleNote}</p>

          <div className="cp-brand-lab-controls">
            {activeStep === 'defect' && (
              <button
                type="button"
                className="cp-brand-chip-btn"
                aria-pressed={defectClearance}
                onClick={() => setDefectClearance(v => !v)}
              >
                {defectClearance ? '已开启 +20 mm 避疵缓冲' : '点击开启 +20 mm 避疵缓冲'}
              </button>
            )}
            {activeStep === 'grain' && (
              <div className="cp-brand-width-group" role="group" aria-label="经向旋转规则">
                <button
                  type="button"
                  className="cp-brand-chip-btn"
                  aria-pressed={!allowHalfTurn}
                  onClick={() => setAllowHalfTurn(false)}
                >
                  0° 严格经向锁角
                </button>
                <button
                  type="button"
                  className="cp-brand-chip-btn"
                  aria-pressed={allowHalfTurn}
                  onClick={() => setAllowHalfTurn(true)}
                >
                  允许 180° 半转对插
                </button>
              </div>
            )}
            {activeStep === 'collision' && (
              <label className="cp-brand-slider-label">
                <span>手调裁片横向位置</span>
                <input
                  type="range"
                  min={0}
                  max={100}
                  step={1}
                  value={collisionProbe}
                  onChange={e => setCollisionProbe(Number(e.target.value))}
                  aria-label="手调裁片横向位置"
                />
              </label>
            )}
            {activeStep === 'remnant' && (
              <span className="cp-brand-mono-tag">主唛架空隙与达标余料自动转入下一工序</span>
            )}
          </div>
        </div>

        <div className="cp-brand-lab-stage">
          <BrandCanvas
            draw={drawLab}
            motionEnabled={motionEnabled}
            className="cp-brand-canvas cp-brand-canvas-lab"
            ariaLabel={`${currentSpec.title}工艺交互画布`}
            testId="brand-lab-canvas"
          />
        </div>
      </div>
    </section>
  );
};
