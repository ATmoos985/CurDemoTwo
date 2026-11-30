export interface HeroTelemetryItem {
  label: string;
  value: string;
  hint: string;
  accent?: boolean;
}

export interface BrandKpiHighlight {
  id: string;
  title: string;
  metric: string;
  unit?: string;
  tone: 'accent' | 'ok' | 'ink';
  detail: string;
}

export interface BrandBenchmarkRow {
  id: string;
  scenario: string;
  scale: string;
  engineMode: string;
  utilization: string;
  elapsed: string;
  highlight: string;
  caseId: string;
}

export interface IndustrySolutionCard {
  id: 'curtain' | 'garment' | 'board' | 'film' | 'sheet-metal';
  title: string;
  metricBadge: string;
  summary: string;
  tags: readonly string[];
  footMetric: string;
  caseId: string;
  tone: 'accent' | 'ok' | 'warn';
}

export interface CoreAdvantageCard {
  id: string;
  badge: string;
  title: string;
  summary: string;
}

export const HERO_TELEMETRY_ITEMS: readonly HeroTelemetryItem[] = [
  {
    label: '引擎并发吞吐',
    value: '12 路并发',
    hint: '0 降级 · 0 丢包稳态输出',
    accent: true
  },
  {
    label: '几何公差精度',
    value: '±0.1 mm',
    hint: '物理闭环与刀序贯通校验'
  },
  {
    label: '工程工艺约束',
    value: '42+ 种',
    hint: '顺纹 · 避疵 · 封边 · 热分散',
    accent: true
  }
];

export const BRAND_KPI_HIGHLIGHTS: readonly BrandKpiHighlight[] = [
  {
    id: 'scale-10k',
    title: '万件级直刀全量收敛',
    metric: '1.32 s',
    tone: 'accent',
    detail: '10,000 件标准板料 96.00% 实测得率；2,000 全异构规格高达 99.17%，运行内存峰值仅 133 MB。'
  },
  {
    id: 'garment-120',
    title: '百件级异形样板齐套压紧',
    metric: '87.67%',
    tone: 'ink',
    detail: '120 件服装样板 3.78 s 收敛（200 件混排高达 96.00%），支持 0°/180° 互补拉链嵌套与坏线自修复。'
  },
  {
    id: 'film-3111',
    title: '光学反射膜千卷同单齐套',
    metric: '95%+',
    tone: 'ok',
    detail: '50 单 3,111 卷 100% 齐套零缺口；85 单 2,501 卷跨客户同卷长秒级合卷排刀、超产严格受控。'
  },
  {
    id: 'multibin-relay',
    title: '多料头 + 多母卷全局联排',
    metric: '92.67%',
    tone: 'accent',
    detail: '优先消纳库存零散料头并接力标准整板，单机 12 路直刀 / 8 路异形并发压测 0 降级稳定吞吐。'
  }
];

export const BRAND_BENCHMARK_ROWS: readonly BrandBenchmarkRow[] = [
  {
    id: 'bm-10k',
    scenario: '万件大规模直刀',
    scale: '10,000 件标准矩形构件',
    engineMode: '自适应二维贯通直刀引擎',
    utilization: '96.00%',
    elapsed: '1.32 s',
    highlight: '分级贯通刀序直出，峰值内存仅 56.4 MB',
    caseId: '4'
  },
  {
    id: 'bm-2k',
    scenario: '两千全异构规格',
    scale: '2,000 种多长宽板件',
    engineMode: '高密多阶段直刀搜索引擎',
    utilization: '99.17%',
    elapsed: '7.71 s',
    highlight: '顺纹锁角与 90° 旋转智能协同，省去 94% 内存冗余',
    caseId: 'BOARD_PLAIN'
  },
  {
    id: 'bm-garment',
    scenario: '百件级服装大床',
    scale: '120 件不规则弧线样板',
    engineMode: '二维异形拉链周期压紧引擎',
    utilization: '87.67%',
    elapsed: '3.78 s',
    highlight: '0°/180° 丝缕互补贴合，M/L 混码二分缩短床长',
    caseId: 'marker-GARMENT_SHIRT'
  },
  {
    id: 'bm-holes',
    scenario: '带内孔复杂异形',
    scale: '40 件激光钣金多孔构件',
    engineMode: '二维拓扑内孔与热分散引擎',
    utilization: '91.24%',
    elapsed: '0.14 s',
    highlight: '3mm 引入线穿孔避障与 40mm 热影响区离散调度',
    caseId: 'SHEET_METAL_LASER'
  },
  {
    id: 'bm-relay',
    scenario: '多板料头接力联排',
    scale: '库存余料 + 备选母板混排',
    engineMode: '多板联合接力调度引擎',
    utilization: '92.67%',
    elapsed: '2.32 s',
    highlight: '优先消化高残值短料头，自动并板削减母板消耗',
    caseId: '3'
  },
  {
    id: 'bm-film',
    scenario: '光学反射膜千卷合单',
    scale: '50 单 3,111 卷跨客分切',
    engineMode: '一维分切列级搭切优化引擎',
    utilization: '95.80%',
    elapsed: '1.80 s',
    highlight: '同卷长跨客合刀搭切，100% 齐套且切边损耗 < 1.5%',
    caseId: 'film-t29-50'
  }
];

export const BRAND_INDUSTRY_SOLUTIONS: readonly IndustrySolutionCard[] = [
  {
    id: 'curtain',
    title: '窗帘与家纺制造',
    metricBadge: '得率 94%+',
    summary: '支持定高整幅横切、验布疵点外扩禁入区智能避让、60 米长卷连续拉布工位接续及短料头自动回收套裁。',
    tags: ['验布疵点避让', '整幅横切定高', '短料头复用'],
    footMetric: '支持连续送料多工位续切',
    caseId: 'GUILLOTINE',
    tone: 'accent'
  },
  {
    id: 'garment',
    title: '服装与软体裁剪',
    metricBadge: '耗时 < 4 s',
    summary: '严格锁定 0°/180° 经向丝缕互补，支持 M/L 多尺码成套齐套约束与二分缩短床长，原生修复 DXF 坏线与内孔嵌套。',
    tags: ['0°/180° 丝缕互补', 'M/L 齐套缩短', 'DXF 坏线自修复'],
    footMetric: '200 件混排实测利用率 96.00%',
    caseId: 'marker-GARMENT_SHIRT',
    tone: 'ok'
  },
  {
    id: 'board',
    title: '家具与全屋板材',
    metricBadge: '出板率 99.17%',
    summary: '内置木纹 0° 顺纹锁角与素色板 90° 自由旋转双契约，自动预留 1mm 封边修整量与四边修边，输出电子锯贯通刀序。',
    tags: ['顺纹 0° 锁角', '1mm 封边留量', '贯通式切割刀序'],
    footMetric: '单机秒级消纳 2,000 种规格',
    caseId: 'BOARD_PLAIN',
    tone: 'accent'
  },
  {
    id: 'film',
    title: '光学薄膜与卷材分切',
    metricBadge: '3,111 卷齐套',
    summary: '面向光学膜、保护膜及涂层面料分切，自动按卷长与表面处理分组搭刀，提供极速快切与极限精算双档及超产零容忍控制。',
    tags: ['跨客户合卷搭切', '双档速/精切换', '超产精确封顶'],
    footMetric: '85 单 2,501 卷跨客合单零缺口',
    caseId: 'film-t29-50',
    tone: 'warn'
  },
  {
    id: 'sheet-metal',
    title: '钣金与激光下料',
    metricBadge: '0 干涉穿孔',
    summary: '四边板缘夹持安全留边、3mm 激光引入线避障校验、40mm 热分散半径抑制局部过热变形，并激发相邻直边共边切割。',
    tags: ['3mm 激光引入线', '40mm 热分散', '共边切割激励'],
    footMetric: '带内孔复杂构件实测高效嵌入',
    caseId: 'SHEET_METAL_LASER',
    tone: 'accent'
  }
];

export const BRAND_CORE_ADVANTAGES: readonly CoreAdvantageCard[] = [
  {
    id: 'adv-kernel',
    badge: '01 · 自主内核',
    title: '全自主原生优化内核矩阵',
    summary: '一维分切、二维贯通直刀、二维异形轮廓与多板联合引擎全部自主可控，不依赖外部商业求解器黑盒，工艺规则可深度定制。'
  },
  {
    id: 'adv-precision',
    badge: '02 · 几何闭环',
    title: '±0.1 mm 工业级物理闭环',
    summary: '从裁片间距、锯缝刀补、激光引入线到四边修边与顺纹锁角，前后端同口径校验，生成的排样蓝图零越界、零重叠直接上机。'
  },
  {
    id: 'adv-scale',
    badge: '03 · 极致吞吐',
    title: '极低内存占用与高并发稳态',
    summary: '万件大规模直刀仅耗 56 MB 内存、2,000 异构规格峰值仅 133 MB，单机 12 路并发请求 0 降级 0 失败，热冷分离轻量部署。'
  },
  {
    id: 'adv-canvas',
    badge: '04 · 人机协同',
    title: '交互式 CAD 蓝图与手调校验',
    summary: '支持浏览器内高帧率缩放平移、单件微调拖拽与方向旋转、走刀顺序动态仿真及 1D 分切条带双向定位核对。'
  },
  {
    id: 'adv-io',
    badge: '05 · 产线直连',
    title: '全格式导入与 CAM / 工单交付',
    summary: '原生解析 DXF 纸样与 Excel/CSV 多层 BOM 下料单，一键导出 DXF / PLT / NC G代码、分切配方表与 A4 车间随工单。'
  },
  {
    id: 'adv-security',
    badge: '06 · 安全可控',
    title: '多角色 RBAC 与审计可追溯',
    summary: '支持私有化离线部署、岗位级权限隔离（计划/裁床/质检/仓储/演示专员）、操作审计追踪与 AI 草案零自动扣库红线。'
  }
];
