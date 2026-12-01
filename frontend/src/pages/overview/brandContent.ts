export type BrandScenarioId = 'garment' | 'curtain';
export type HeroPanoramaFocus = 'dual' | 'garment' | 'curtain';
export type LabStepId = 'defect' | 'grain' | 'collision' | 'remnant';

export interface ScenarioPoint {
  code: string;
  title: string;
  detail: string;
}

export interface ScenarioSpec {
  id: BrandScenarioId;
  tabLabel: string;
  englishTag: string;
  painTitle: string;
  painCopy: string;
  resolutionTitle: string;
  resolutionCopy: string;
  widths: number[];
  defaultWidth: number;
  points: ScenarioPoint[];
}

export interface LabSpec {
  id: LabStepId;
  code: string;
  title: string;
  english: string;
  summary: string;
  ruleNote: string;
}

export interface WorkflowStepSpec {
  step: string;
  title: string;
  english: string;
  detail: string;
  tags: string[];
}

export const HERO_CONTENT = {
  eyebrow: 'TEXTILE ATELIER · GARMENT & CURTAIN',
  headlinePrefix: 'CutPlan',
  headlineTitle: '智能排样与下料优化平台',
  lead: '面向成衣异形唛架与宽幅窗帘分切的几何排样系统：在经纬纱向与布面疵点约束下，自动压缩空隙、核验碰撞，并将方案直接导出至裁床与车间随工单。',
  primaryCta: '进入示例沙盒',
  secondaryCta: '对比双场景',
  specLine: 'AAMA / ASTM DXF 解析 · 20 mm 疵点避让 · 0.1 mm 校验'
} as const;

export const SCENARIO_SPECS: Record<BrandScenarioId, ScenarioSpec> = {
  garment: {
    id: 'garment',
    tabLabel: '服装裁床',
    englishTag: 'GARMENT MARKER',
    painTitle: '行业痛点：异形衣片空隙难压、多码门幅全靠老师傅试排',
    painCopy: '前后片、袖笼与领贴曲边交错，人工摆片难以在 1200–2000 mm 多种门幅间反复比选，散落空档里的备用小件也常因算力不足而整片浪费。',
    resolutionTitle: 'CutPlan 解法：轮廓紧致嵌合 + 门幅比选 + 小片补缝',
    resolutionCopy: '直接读取 AAMA / ASTM 标准 DXF 纸样并自动生成左右对称镜像，在经向锁角前提下完成 M/L 混码紧窗压紧，并将备用散件填入主唛架余隙。',
    widths: [1400, 1600, 1850],
    defaultWidth: 1600,
    points: [
      {
        code: '01',
        title: 'DXF 纸样解析与左右对称镜像',
        detail: '识别多尺码闭合轮廓与左右对称标记，自动拆分成对袖片、前中片与袋布，确保齐套不漏片。'
      },
      {
        code: '02',
        title: '混码紧窗压紧与多门幅试算',
        detail: '支持 M/L 等多码混排并在 1200–2000 mm 门幅间横向对比，输出单件用布与净利用率。'
      },
      {
        code: '03',
        title: '经向锁定、半转与小片补缝',
        detail: '默认锁定经向防倒毛，可按面料解锁 180° 半转，并将备用散件自动补入主唛架空隙。'
      }
    ]
  },
  curtain: {
    id: 'curtain',
    tabLabel: '窗帘家纺',
    englishTag: 'CURTAIN SLITTING',
    painTitle: '行业痛点：宽幅布面带疵点、多订单分条与余布回用难统筹',
    painCopy: '2800 mm 以上宽幅帘布一旦遇到织斑或抽纱，整段报废成本高；多户型窄幅订单组合分切时，左右留边、切刀宽度与短料头去向往往顾此失彼。',
    resolutionTitle: 'CutPlan 解法：避疵贯通套裁 + 余布跨单 + 一维多卷搭切',
    resolutionCopy: '二维场景支持整幅横切、左右布边留边与疵点安全外扩避让，剩余短料头自动匹配抱枕与绑带；一维分切则把多户型订单按步长搭切并卷。',
    widths: [1600, 2200, 2800],
    defaultWidth: 2800,
    points: [
      {
        code: '01',
        title: '整幅横切与二维贯通套裁',
        detail: '覆盖定高整幅一刀切到边，以及主帘、窗幔、抱枕与绑带同幅直刀连续套裁。'
      },
      {
        code: '02',
        title: '布边留边与疵点 20 mm 避让',
        detail: '支持按验布记录标定疵点禁入区并外扩安全距离，同时保留左右布边修边余量。'
      },
      {
        code: '03',
        title: '一维宽幅搭切与短料头复用',
        detail: '按卷长与表面处理分组做多订单合卷分条（支持选组重切），并将短料头纳入后续复用。'
      }
    ]
  }
};

export const LAB_SPECS: LabSpec[] = [
  {
    id: 'defect',
    code: '01',
    title: '疵点安全避让',
    english: 'DEFECT BUFFER',
    summary: '按验布坐标标定织疵禁入区并向外扩展安全余量（窗帘默认 20 mm），自动将受影响裁片推离禁入区后重新落位。',
    ruleNote: '可配置避让间距 · 零压疵校验'
  },
  {
    id: 'grain',
    code: '02',
    title: '经向锁定与半转约束',
    english: 'GRAIN & HALF-TURN',
    summary: '依据面料倒顺毛与经纬规范锁定 0° 经向；在素色平纹面料上可按需开启 180° 半转或 90° 旋转，换取更高排幅。',
    ruleNote: '0° 锁定 / 180° 半转可控'
  },
  {
    id: 'collision',
    code: '03',
    title: '手调碰撞实时防呆',
    english: 'COLLISION GUARD',
    summary: '人工拖拽微调裁片或窗帘条幅时实时判定多边形重叠、跨出布边及入侵疵点区，越界即刻标红拦截。',
    ruleNote: '0.1 mm 几何越界拦截'
  },
  {
    id: 'remnant',
    code: '04',
    title: '余料回收与小片补缝',
    english: 'REMNANT & GAP-FILL',
    summary: '将裁后达标余布回库复用，或在主唛架自然空隙中嵌入备用袖口、袋布与窗帘绑带，减少边角浪费。',
    ruleNote: '达标料头自动识别与补排'
  }
];

export const WORKFLOW_STEPS: WorkflowStepSpec[] = [
  {
    step: '01',
    title: '订单与图纸导入',
    english: 'ORDER & DXF INGEST',
    detail: '导入 Excel / CSV 尺码明细或 AAMA / ASTM 标准 DXF 纸样，选定布料门幅与修边口径。',
    tags: ['Excel / CSV', 'DXF 纸样']
  },
  {
    step: '02',
    title: '自动排样与分切求解',
    english: 'SOLVE & COMPACT',
    detail: '按行业规则执行二维异形嵌合、贯通直切或一维宽幅合卷搭切，支持多门幅并行试算。',
    tags: ['2D 轮廓/直刀', '1D 合卷']
  },
  {
    step: '03',
    title: '画布交互微调防呆',
    english: 'MANUAL GUARD',
    detail: '支持局部移动、旋转、选组重切与实时碰撞检查，未通过边界校验的排法无法锁定落库。',
    tags: ['实时避碰', '选组重切']
  },
  {
    step: '04',
    title: '直出裁床与随工单',
    english: 'CAM & SHOP FLOOR',
    detail: '一键导出裁床可执行的矢量图纸、刀路指令以及带刀序与耗料明细的 A4 车间随工单。',
    tags: ['DXF', 'PLT', 'G-Code', 'A4 工单']
  }
];

export const FOOTER_CONTENT = {
  kicker: 'READY FOR THE TABLE',
  title: '把下一幅布，放上裁床',
  description: '在示例沙盒中直接运行服装混码唛架与窗帘避疵分切算例，所有演示计算均不修改正式库存账本。',
  showcaseCta: '打开示例沙盒',
  workbenchCta: '进入排产工作台'
} as const;
