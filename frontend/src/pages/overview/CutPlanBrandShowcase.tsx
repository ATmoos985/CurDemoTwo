import React, { useRef } from 'react';
import { CapabilityLab } from './CapabilityLab';
import { HeroSection } from './HeroSection';
import { ScenarioBench } from './ScenarioBench';
import { useBrandMotion } from './useBrandMotion';
import { WorkflowRibbon } from './WorkflowRibbon';

export interface CutPlanBrandShowcaseProps {
  demoOnly: boolean;
  totalCaseCount: number;
}

export const CutPlanBrandShowcase: React.FC<CutPlanBrandShowcaseProps> = ({
  demoOnly,
  totalCaseCount
}) => {
  const motionEnabled = useBrandMotion();
  const pageRef = useRef<HTMLDivElement>(null);

  const jumpToScenarios = () => {
    const target = pageRef.current?.querySelector<HTMLElement>('#cp-scenarios');
    target?.scrollIntoView({ behavior: motionEnabled ? 'smooth' : 'auto', block: 'start' });
    target?.focus({ preventScroll: true });
  };

  return (
    <div
      ref={pageRef}
      className="react-page cp-brand-page"
      data-testid="overview-dashboard-page"
      data-motion={motionEnabled ? 'on' : 'off'}
    >
      <HeroSection motionEnabled={motionEnabled} onJumpScenarios={jumpToScenarios} />
      <ScenarioBench motionEnabled={motionEnabled} />
      <CapabilityLab motionEnabled={motionEnabled} />
      <WorkflowRibbon />

      <footer className="cp-brand-footer" id="cp-example-library" tabIndex={-1} aria-label="示例沙盒">
        <div className="cp-brand-footer-copy">
          <h2>用一个算例，试排一床布。</h2>
          <p>从 {totalCaseCount} 套示例中选择材料与需求，查看实际计算结果。</p>
        </div>

        <div className="cp-brand-footer-actions">
          <a className="cp-brand-btn-primary" href="#/showcase">
            打开示例沙盒
            <span aria-hidden="true">→</span>
          </a>
          {!demoOnly && (
            <a className="cp-brand-btn-secondary" href="#/workbench">
              进入排产工作台
              <span aria-hidden="true">→</span>
            </a>
          )}
        </div>
      </footer>
    </div>
  );
};
