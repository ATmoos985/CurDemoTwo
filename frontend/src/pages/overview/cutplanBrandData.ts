export type HeroKineticStageId = 'avoid' | 'scan' | 'kerf' | 'remnant';

export interface HeroKineticStage {
  id: HeroKineticStageId;
  code: string;
  title: string;
  telemetryTag: string;
  coords: string;
  caption: string;
}

export type EngineTheaterId = 'guillotine' | 'contour' | 'slitting';

export interface EngineTheaterSpec {
  id: EngineTheaterId;
  tabLabel: string;
  code: string;
  headline: string;
  caption: string;
  specs: readonly [string, string, string];
}

export type FeatureBentoId = 'drag-guard' | 'remnant-relay' | 'dual-track' | 'cam-export';

export interface FeatureBentoItem {
  id: FeatureBentoId;
  span: 'wide' | 'narrow';
  code: string;
  title: string;
  summary: string;
}

export interface IndustrySpectrumItem {
  id: 'curtain' | 'garment' | 'board' | 'film' | 'sheet-metal';
  code: string;
  name: string;
  focusLabel: string;
  craftNote: string;
  showcaseGroup: string;
}

export const HERO_KINETIC_STAGES: readonly HeroKineticStage[] = [
  {
    id: 'avoid',
    code: '01',
    title: '瑕疵避让',
    telemetryTag: 'STAGE 01 // 瑕疵实时避让',
    coords: '板幅 2440×1220mm  ·  疵点安全间隙锁定',
    caption: '自动锁定母材表面瑕疵与禁入带，零件绕障顺滑就位。'
  },
  {
    id: 'scan',
    code: '02',
    title: '光学寻优',
    telemetryTag: 'STAGE 02 // 多姿态几何寻优',
    coords: '方向约束 0°/90°/180°  ·  自动磁吸紧贴',
    caption: '依据纹理与花位约束旋转试探，瞬时收敛高密度排版。'
  },
  {
    id: 'kerf',
    code: '03',
    title: '贯通刀路',
    telemetryTag: 'STAGE 03 // 刀序与刀缝校验',
    coords: '刀缝补偿 0.20mm  ·  贯通级联校验通过',
    caption: '逐段规划零干涉切割顺序，直刀贯通与共边刀路一步成型。'
  },
  {
    id: 'remnant',
    code: '04',
    title: '余料回收',
    telemetryTag: 'STAGE 04 // 整块余料归档复用',
    coords: '可复用整块料头  ·  自动入池接力下批',
    caption: '将边角空间聚合为整块规整余料，直接回流下一批次订单。'
  }
];

export const ENGINE_THEATER_SPECS: readonly EngineTheaterSpec[] = [
  {
    id: 'guillotine',
    tabLabel: '二维直刀与避疵排样',
    code: 'ENGINE A // 2D GUILLOTINE',
    headline: '多级贯通直刀 · 疵点物理绕避',
    caption: '严格遵循电子锯与裁断机一刀切贯通规则，在顺纹与对花约束下把零散废边压成整块可用料头。',
    specs: ['级联贯通切口 ①→②→③', '多区段疵点安全绕避', '顺纹锁角与 90° 协同']
  },
  {
    id: 'contour',
    tabLabel: '二维异形与曲线嵌套',
    code: 'ENGINE B // 2D CONTOUR INTERLOCK',
    headline: '自由曲面咬合 · 共边激光引线',
    caption: '针对服装样片与激光钣金件做真几何曲线互补嵌套，自动修复坏线断口并规划共边微连刀路。',
    specs: ['0° / 180° 凹凸曲线互扣', '内孔套料与激光防撞引线', '开环断线几何自修复']
  },
  {
    id: 'slitting',
    tabLabel: '一维宽幅合卷分切',
    code: 'ENGINE C // 1D COIL SLITTING',
    headline: '跨单宽幅合卷 · 极少换刀排程',
    caption: '面向光学反射膜与门幅卷布做多客户合卷拼条，同步统筹卷长齐套、少刀架切换与极窄修边。',
    specs: ['跨客户需求同卷合切', '圆刀刀距连续少换刀', '卷长齐套与超产受控']
  }
];

export const FEATURE_BENTO_ITEMS: readonly FeatureBentoItem[] = [
  {
    id: 'drag-guard',
    span: 'wide',
    code: 'KINEMATICS // 01',
    title: '拖拽防呆与瞬时吸附',
    summary: '现场微调时实时感知刀缝与红区边界，越界瞬间高亮告警并自动回弹磁吸至安全位置。'
  },
  {
    id: 'remnant-relay',
    span: 'narrow',
    code: 'RELAY // 02',
    title: '余料跨单接力复用',
    summary: '本批切剩的整块绿色料头自动建档，优先流转匹配下一笔相近工艺订单。'
  },
  {
    id: 'dual-track',
    span: 'narrow',
    code: 'DUAL TRACK // 03',
    title: '虚实双轨免建库秒排',
    summary: '无需先录入实体仓库，既可用虚拟标准料秒出方案，也可随时叠加在库实卷联合排产。'
  },
  {
    id: 'cam-export',
    span: 'wide',
    code: 'EXPORT // 04',
    title: '一图直出机台与工单',
    summary: '确认排版后直接生成标准 DXF、PLT 刀路、数控代码与 A4 车间随工派工单。'
  }
];

export const INDUSTRY_SPECTRUM_ITEMS: readonly IndustrySpectrumItem[] = [
  {
    id: 'curtain',
    code: '01',
    name: '家纺卷布',
    focusLabel: '定高定宽 · 跨缸避疵',
    craftNote: '长幅卷布支持花位对齐、段差验疵避让与卷长分段优化，把零碎布头压到最小。',
    showcaseGroup: 'curtain'
  },
  {
    id: 'garment',
    code: '02',
    name: '服装异形',
    focusLabel: '曲线唛架 · 经纬锁向',
    craftNote: '高精度样片轮廓紧致咬合，严守经纬纱向、条格对位与裁床分床门幅试算。',
    showcaseGroup: 'garment'
  },
  {
    id: 'board',
    code: '03',
    name: '全屋板材',
    focusLabel: '直刀开料 · 纹理封边',
    craftNote: '贴合电子锯多级贯通切割刀路，自动标记木纹方向、封边优先级与整块余料回收。',
    showcaseGroup: 'board'
  },
  {
    id: 'film',
    code: '04',
    name: '光学卷膜',
    focusLabel: '宽幅合卷 · 少换刀分条',
    craftNote: '针对高价值反射膜与离型膜进行多规格合并分切，显著降低换刀次数与修边损耗。',
    showcaseGroup: 'slitting'
  },
  {
    id: 'sheet-metal',
    code: '05',
    name: '激光钣金',
    focusLabel: '共边切割 · 热分散引线',
    craftNote: '支持共边省刀、内孔防碰撞避让与散件微连固定，适配光纤激光切割与冲剪工位。',
    showcaseGroup: 'metal'
  }
];
