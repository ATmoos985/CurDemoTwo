import React from 'react';
import { WORKFLOW_STEPS } from './brandContent';

export const WorkflowRibbon: React.FC = () => {
  return (
    <section
      className="cp-brand-section cp-brand-workflow"
      id="cp-workflow"
      tabIndex={-1}
      aria-labelledby="cp-workflow-heading"
    >
      <div className="cp-brand-section-head">
        <div>
          <span className="cp-brand-kicker" lang="en">
            WORKSHOP TO CUTTING TABLE
          </span>
          <h2 id="cp-workflow-heading">从纸样订单到裁床与随工单</h2>
        </div>
        <span className="cp-brand-mono-tag">EXCEL · DXF · PLT · G-CODE · A4</span>
      </div>

      <ol className="cp-brand-ribbon">
        {WORKFLOW_STEPS.map(item => (
          <li key={item.step} className="cp-brand-ribbon-step">
            <div className="cp-brand-ribbon-track" aria-hidden="true">
              <span className="cp-brand-ribbon-dot" />
            </div>
            <div className="cp-brand-ribbon-top">
              <span className="cp-brand-ribbon-num">{item.step}</span>
              <span className="cp-brand-ribbon-en" lang="en">
                {item.english}
              </span>
            </div>
            <h3>{item.title}</h3>
            <p>{item.detail}</p>
            <p className="cp-brand-ribbon-tags">{item.tags.join(' · ')}</p>
          </li>
        ))}
      </ol>
    </section>
  );
};
