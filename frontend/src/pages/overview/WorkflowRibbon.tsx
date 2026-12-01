import React from 'react';
import './overview-workshop.css';

const steps = [
  { view: 'import', title: '导入订单', detail: '订单明细与 DXF 纸样' },
  { view: 'layout', title: '生成排料', detail: '按门幅和工艺约束排样' },
  { view: 'inspect', title: '校验裁片', detail: '检查间距、越界与疵点' },
  { view: 'output', title: '导出工单', detail: '把版图与刀序交给裁床' }
];

export const WorkflowRibbon: React.FC = () => (
  <section className="cp-workshop" id="cp-workflow" tabIndex={-1} aria-labelledby="cp-workflow-heading">
    <header className="cp-workshop-heading"><h2 id="cp-workflow-heading">从订单到裁床</h2></header>
    <ol className="cp-workshop-flow">
      {steps.map(step => (
        <li key={step.view}>
          <div className={`cp-workshop-diagram cp-workshop-diagram--${step.view}`} aria-hidden="true">
            <span /><span /><span /><span />
          </div>
          <h3>{step.title}</h3>
          <p>{step.detail}</p>
        </li>
      ))}
    </ol>
  </section>
);
