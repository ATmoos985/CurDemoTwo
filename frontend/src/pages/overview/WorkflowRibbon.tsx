import React from 'react';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import { SCENARIO_SPECS } from './brandContent';
import { patternNames } from './scenes/patternTrace';
import './overview-workshop.css';

interface WorkflowSpec {
  heading: string;
  slipTitle: string;
  slipTag: string;
  slipMeta: React.ReactNode;
  listAria: string;
  items: readonly string[];
  replayLabel: string;
  steps: { view: string; title: string; detail: string }[];
}

const WORKFLOW_SPECS: Record<OverviewSceneId, WorkflowSpec> = {
  textile: {
    heading: '随工单',
    slipTitle: '衣片试裁',
    slipTag: '演示工单',
    slipMeta: <>示意门幅 <b>{SCENARIO_SPECS.garment.defaultWidth} mm</b> · 单层</>,
    listAria: '裁片刀序',
    items: patternNames,
    replayLabel: '在裁床播放刀序 ↗',
    steps: [
      { view: 'import', title: '导入订单', detail: '订单明细与 DXF 纸样' },
      { view: 'layout', title: '生成排料', detail: '按门幅和工艺约束排样' },
      { view: 'inspect', title: '校验裁片', detail: '检查间距、越界与疵点' },
      { view: 'output', title: '导出工单', detail: '把版图与刀序交给裁床' }
    ]
  },
  'sheet-metal': {
    heading: '激光工单',
    slipTitle: '钣金激光试切',
    slipTag: '演示工单',
    slipMeta: <>示意板幅 <b>1500 × 2400 mm</b> · 四边留边 5 mm · 引入线 3 mm</>,
    listAria: '激光切割顺序',
    items: ['双孔L座', '六角法兰', '开槽肋板', '补强垫片'],
    replayLabel: '在激光床播放刀序 ↗',
    steps: [
      { view: 'import', title: '导入图纸', detail: '带孔 DXF 零件与订单明细' },
      { view: 'layout', title: '契约包套料', detail: '四边留边、共边与热分散' },
      { view: 'inspect', title: '校验引入线', detail: '核对穿孔避障与净距' },
      { view: 'output', title: '导出加工单', detail: '输出 DXF / NC 与随工单' }
    ]
  },
  'roll-slitting': {
    heading: '分切工单',
    slipTitle: '光学膜合卷分切',
    slipTag: '演示工单',
    slipMeta: <>示意母卷 <b>4600 mm</b> · 左右切边 100 / 100 mm · 卷长 6000 m</>,
    listAria: '分切刀位顺序',
    items: ['左切边 100mm', '棱镜膜 1630mm', '增亮基材 1520mm', '光学扩散 1250mm'],
    replayLabel: '在分条机播放刀位 ↗',
    steps: [
      { view: 'import', title: '导入分切单', detail: '条宽、卷长与表面处理' },
      { view: 'layout', title: '生成搭切组', detail: '同工艺分组并压满母卷幅宽' },
      { view: 'inspect', title: '校验刀位', detail: '核对最小刀距与切边余宽' },
      { view: 'output', title: '导出排程表', detail: '输出刀位表与 Excel 随工单' }
    ]
  }
};

export const WorkflowRibbon: React.FC<{ onReplay: () => void; sceneId?: OverviewSceneId }> = ({
  onReplay,
  sceneId = 'textile'
}) => {
  const spec = WORKFLOW_SPECS[sceneId];
  return (
    <section className="cp-workshop" id="cp-workflow" tabIndex={-1} aria-labelledby="cp-workflow-heading">
      <header className="cp-workshop-heading"><h2 id="cp-workflow-heading">{spec.heading}</h2></header>
      <figure className="cp-order-slip">
        <figcaption><strong>{spec.slipTitle}</strong><span>{spec.slipTag}</span></figcaption>
        <p>{spec.slipMeta}</p>
        <ol aria-label={spec.listAria}>{spec.items.map(name => <li key={name}>{name}</li>)}</ol>
        <button type="button" onClick={onReplay}>{spec.replayLabel}</button>
      </figure>
      <ol className="cp-workshop-flow">
        {spec.steps.map(step => (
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
};
