import type { OverviewSceneId } from '../../../store/overviewSceneSettings';
import {
  landscapeSheet as textileLandscapeSheet,
  patternNames as textilePatternNames,
  portraitSheet as textilePortraitSheet,
  type PatternSheet,
  type PatternTraceStyle
} from './patternTrace';

export type RoomView = 'room' | 'nesting' | 'slitting' | 'quality' | 'workflow' | 'toolpath' | 'offcut';

export interface WorkshopLandmark {
  view: Exclude<RoomView, 'room'>;
  label: string;
  xy: readonly [number, number];
  tall: readonly [number, number];
  detailOrigin: string;
}

export interface WorkshopSceneConfig {
  id: OverviewSceneId;
  code: string;
  enTag: string;
  specLine: string;
  accentColor: string;
  accentSoft: string;
  stageGlow: string;
  name: string;
  shortLabel: string;
  subtitle: string;
  stageBg: string;
  ultrawideBg: string;
  widePhoto: string;
  tallPhoto: string;
  alt: string;
  contourLabel: string;
  traceAriaLabel: string;
  traceStyle: PatternTraceStyle;
  replayStyle: {
    strokeColor: string;
    guideStroke: string;
    guideFill: string;
  };
  replayCopy: {
    title: string;
    finishedText: string;
    stepUnit: string;
    closeLabel: string;
    names: readonly string[];
  };
  closePanelLabel: string;
  panelLabels: Record<Exclude<RoomView, 'room' | 'toolpath'>, string>;
  landmarks: readonly WorkshopLandmark[];
  landscapeSheet: PatternSheet;
  portraitSheet: PatternSheet;
}

const textileWide = new URL('../assets/cutting-room.webp', import.meta.url).href;
const textileTall = new URL('../assets/cutting-room-portrait.webp', import.meta.url).href;
const steelWide = new URL('../assets/steel-laser-room.webp', import.meta.url).href;
const steelTall = new URL('../assets/steel-laser-room-portrait.webp', import.meta.url).href;
const rollWide = new URL('../assets/roll-slitting-room.webp', import.meta.url).href;
const rollTall = new URL('../assets/roll-slitting-room-portrait.webp', import.meta.url).href;

const steelLandscapeSheet: PatternSheet = {
  width: 1672,
  height: 941,
  paths: [
    'M 784 454 L 814 471 L 878 512 L 926 480 L 927 472 L 863 439 L 886 424 L 885 417 L 865 405 L 787 450 Z',
    'M 916 437 L 916 444 L 930 466 L 939 471 L 994 475 L 1031 452 L 1031 447 L 1015 423 L 1003 419 L 955 415 Z',
    'M 1031 576 L 1038 516 L 1004 499 L 998 498 L 896 513 L 890 518 L 890 522 L 1007 579 L 1023 581 Z',
    'M 1060 462 L 1053 524 L 1059 528 L 1074 528 L 1167 508 L 1169 505 L 1167 500 L 1080 459 L 1072 457 Z'
  ],
  grain: [
    [780, 465, 990, 352],
    [1010, 595, 1220, 475]
  ]
};

const steelPortraitSheet: PatternSheet = {
  width: 941,
  height: 1672,
  paths: [
    'M 253 910 L 434 910 L 445 915 L 447 922 L 447 945 L 444 953 L 436 955 L 409 956 L 402 958 L 398 965 L 397 1031 L 395 1039 L 387 1042 L 244 1042 Z',
    'M 477 936 L 478 942 L 534 994 L 549 998 L 635 998 L 642 996 L 650 991 L 698 942 L 698 935 L 640 892 L 628 888 L 538 889 L 530 893 Z',
    'M 435 998 L 433 1087 L 435 1092 L 449 1097 L 625 1097 L 639 1091 L 639 1082 L 629 1075 L 472 994 L 451 991 L 442 993 Z',
    'M 555 928 L 621 928 L 636 942 L 621 958 L 555 958 L 540 942 Z'
  ],
  grain: [
    [235, 875, 705, 875],
    [210, 1095, 730, 1095]
  ]
};

const rollLandscapeSheet: PatternSheet = {
  width: 1672,
  height: 941,
  paths: [
    'M 908 388 L 892 418 L 835 500 L 784 585',
    'M 975 420 L 953 448 L 906 520 L 858 598',
    'M 1035 448 L 1016 476 L 966 540 L 922 615',
    'M 1101 472 L 1074 506 L 1033 562 L 1002 622'
  ],
  grain: [
    [940, 405, 870, 508],
    [1068, 460, 1000, 552]
  ]
};

const rollPortraitSheet: PatternSheet = {
  width: 941,
  height: 1672,
  paths: [
    'M 313 832 L 333 882 L 412 1054',
    'M 402 822 L 418 882 L 501 1042',
    'M 490 810 L 506 882 L 586 1028',
    'M 578 798 L 596 882 L 668 1010'
  ],
  grain: [
    [368, 860, 445, 1028],
    [542, 842, 622, 1005]
  ]
};

export const WORKSHOP_SCENES: readonly WorkshopSceneConfig[] = [
  {
    id: 'textile',
    code: '01',
    enTag: 'TEXTILE MARKER & SLITTING',
    specLine: '1400–2800 mm 幅宽 · 异形套排 / 避疵 / 母卷分切',
    accentColor: '#4b45c6',
    accentSoft: 'rgba(75, 69, 198, 0.14)',
    stageGlow: 'radial-gradient(ellipse 68% 58% at 64% 48%, rgba(255, 255, 255, 0.42), rgba(217, 210, 226, 0) 74%)',
    name: '纺织 / 服装裁床',
    shortLabel: '纺织裁床',
    subtitle: '点选裁床，查看排料、分切与裁片刀路。',
    stageBg: '#d9d2e2',
    ultrawideBg: 'linear-gradient(120deg,#d4ccdf,#dcd5e6)',
    widePhoto: textileWide,
    tallPhoto: textileTall,
    alt: '蓝色母卷沿裁床展开，纸样铺在布面，橙色标记指向织疵。',
    contourLabel: '纸样轮廓',
    traceAriaLabel: '纸样裁边与经向轮廓叠印',
    traceStyle: { stroke: '#4231cb', fill: 'rgba(108, 98, 232, 0.23)' },
    replayStyle: { strokeColor: '#fe6c26', guideStroke: '#342664', guideFill: '#9d95e853' },
    replayCopy: {
      title: '裁切刀路',
      finishedText: '四片轮廓已走完',
      stepUnit: '片',
      closeLabel: '关闭刀路并返回裁床全景',
      names: textilePatternNames
    },
    closePanelLabel: '关闭详情并返回裁床全景',
    panelLabels: {
      nesting: '二维排料',
      slitting: '一维搭切',
      quality: '工艺检查',
      workflow: '随工单',
      offcut: '余料试排'
    },
    landmarks: [
      { view: 'slitting', label: '母卷分切', xy: [80, 12], tall: [66, 27], detailOrigin: '90% 8%' },
      { view: 'toolpath', label: '刀路回放', xy: [69, 24], tall: [49, 39], detailOrigin: '69% 24%' },
      { view: 'nesting', label: '纸样排料', xy: [44, 43], tall: [31, 53], detailOrigin: '60% 42%' },
      { view: 'quality', label: '疵点检查', xy: [76.3, 40.9], tall: [79.4, 51.9], detailOrigin: '92% 45%' },
      { view: 'offcut', label: '余料试排', xy: [49, 58], tall: [34, 67.7], detailOrigin: '64% 61%' },
      { view: 'workflow', label: '随工单', xy: [57, 71], tall: [73.2, 73.2], detailOrigin: '74% 78%' }
    ],
    landscapeSheet: textileLandscapeSheet,
    portraitSheet: textilePortraitSheet
  },
  {
    id: 'sheet-metal',
    code: '02',
    enTag: 'FIBER LASER NESTING',
    specLine: '1500×3000 mm 板幅 · 共边 / 引入线 / 热分散',
    accentColor: '#1d4ed8',
    accentSoft: 'rgba(29, 78, 216, 0.14)',
    stageGlow: 'radial-gradient(ellipse 68% 58% at 64% 48%, rgba(244, 248, 255, 0.46), rgba(192, 200, 211, 0) 74%)',
    name: '钢板 / 钣金激光',
    shortLabel: '钣金激光',
    subtitle: '点选激光床面，查看异形套料、共边与引入线刀路。',
    stageBg: '#c0c8d3',
    ultrawideBg: 'linear-gradient(120deg,#bcc5d0,#c6ced8)',
    widePhoto: steelWide,
    tallPhoto: steelTall,
    alt: '冷轧钢板平铺在光纤激光切割床面，带孔金属零件与橙色缺陷标记清晰分布。',
    contourLabel: '切割轮廓',
    traceAriaLabel: '钢板异形零件切割轮廓叠印',
    traceStyle: { stroke: '#1d4ed8', fill: 'rgba(37, 99, 235, 0.22)' },
    replayStyle: { strokeColor: '#ea580c', guideStroke: '#1e3a8a', guideFill: 'rgba(59, 130, 246, 0.24)' },
    replayCopy: {
      title: '激光刀路',
      finishedText: '四件钢板轮廓已切完',
      stepUnit: '件',
      closeLabel: '关闭刀路并返回激光床全景',
      names: ['双孔L座', '六角法兰', '开槽肋板', '补强垫片']
    },
    closePanelLabel: '关闭详情并返回激光床全景',
    panelLabels: {
      nesting: '钣金激光套料',
      slitting: '共边直切与留边',
      quality: '激光工艺检查',
      workflow: '激光工单',
      offcut: '余板试排'
    },
    landmarks: [
      { view: 'slitting', label: '共边直切', xy: [79, 34], tall: [78, 42], detailOrigin: '82% 36%' },
      { view: 'toolpath', label: '激光刀路', xy: [64, 42], tall: [48, 48], detailOrigin: '64% 42%' },
      { view: 'nesting', label: '异形套料', xy: [56, 51], tall: [48, 57], detailOrigin: '58% 52%' },
      { view: 'quality', label: '工艺检查', xy: [65, 62], tall: [77, 62.5], detailOrigin: '68% 62%' },
      { view: 'offcut', label: '余板试排', xy: [43, 52], tall: [26, 65], detailOrigin: '46% 52%' },
      { view: 'workflow', label: '激光工单', xy: [73, 73], tall: [75, 74], detailOrigin: '74% 74%' }
    ],
    landscapeSheet: steelLandscapeSheet,
    portraitSheet: steelPortraitSheet
  },
  {
    id: 'roll-slitting',
    code: '03',
    enTag: 'WIDE-WEB ROLL SLITTING',
    specLine: '4600 mm 母卷 · 多单合卷 / 物理刀距约束',
    accentColor: '#0369a1',
    accentSoft: 'rgba(3, 105, 161, 0.14)',
    stageGlow: 'radial-gradient(ellipse 68% 58% at 64% 48%, rgba(240, 250, 255, 0.48), rgba(200, 213, 222, 0) 74%)',
    name: '光学膜 / 卷材分条',
    shortLabel: '卷材分条',
    subtitle: '点选分条机台，查看母卷搭切、刀位排布与卷长分组。',
    stageBg: '#c8d5de',
    ultrawideBg: 'linear-gradient(120deg,#c3d0da,#cdd9e2)',
    widePhoto: rollWide,
    tallPhoto: rollTall,
    alt: '宽幅蓝色光学膜母卷经圆刀分条机分为四条平行料带收卷，右侧标有橙色卷边标记。',
    contourLabel: '分条刀线',
    traceAriaLabel: '宽幅母卷分条刀位走线叠印',
    traceStyle: { stroke: '#0369a1', fill: 'rgba(14, 165, 233, 0.16)' },
    replayStyle: { strokeColor: '#0284c7', guideStroke: '#0c4a6e', guideFill: 'none' },
    replayCopy: {
      title: '分条刀位',
      finishedText: '四道分切刀线已走完',
      stepUnit: '刀',
      closeLabel: '关闭刀位并返回分条机全景',
      names: ['左切边 100mm', '棱镜膜 1630mm', '增亮基材 1520mm', '光学扩散 1250mm']
    },
    closePanelLabel: '关闭详情并返回分条机全景',
    panelLabels: {
      nesting: '宽幅卷材组合',
      slitting: '光学膜母卷搭切',
      quality: '分切约束检查',
      workflow: '分切工单',
      offcut: '余宽补条'
    },
    landmarks: [
      { view: 'slitting', label: '母卷搭切', xy: [76, 24], tall: [68, 35], detailOrigin: '78% 24%' },
      { view: 'toolpath', label: '刀位走线', xy: [60, 41], tall: [38, 45], detailOrigin: '60% 42%' },
      { view: 'nesting', label: '幅宽组合', xy: [53, 54], tall: [24, 58], detailOrigin: '54% 55%' },
      { view: 'quality', label: '分切约束', xy: [76.5, 44.2], tall: [80, 51], detailOrigin: '78% 45%' },
      { view: 'offcut', label: '余宽补条', xy: [43, 62], tall: [30, 67], detailOrigin: '45% 62%' },
      { view: 'workflow', label: '分切工单', xy: [72, 68], tall: [78, 74], detailOrigin: '74% 68%' }
    ],
    landscapeSheet: rollLandscapeSheet,
    portraitSheet: rollPortraitSheet
  }
];

export function getWorkshopScene(id: OverviewSceneId): WorkshopSceneConfig {
  return WORKSHOP_SCENES.find((s) => s.id === id) ?? WORKSHOP_SCENES[0];
}

export function resolveVisibleWorkshopScenes(
  visibleIds?: readonly OverviewSceneId[]
): WorkshopSceneConfig[] {
  if (!Array.isArray(visibleIds) || visibleIds.length === 0) {
    return [...WORKSHOP_SCENES];
  }
  const picked = WORKSHOP_SCENES.filter((scene) => visibleIds.includes(scene.id));
  return picked.length > 0 ? picked : [...WORKSHOP_SCENES];
}
