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
    'M 782 469 L 866 420 L 916 458 L 892 478 L 928 497 L 878 520 Z',
    'M 918 420 L 995 414 L 1035 442 L 1008 476 L 933 472 L 910 440 Z',
    'M 891 524 L 978 492 L 1040 516 L 1028 582 Z',
    'M 1058 453 L 1169 503 L 1050 518 Z'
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
    'M 259 910 L 445 910 L 445 956 L 398 962 L 398 1040 L 240 1040 Z',
    'M 508 886 L 632 886 L 668 940 L 635 1003 L 508 1003 L 472 940 Z',
    'M 432 996 L 465 992 L 643 1076 L 642 1088 L 430 1087 Z',
    'M 308 928 L 378 928 L 376 966 L 304 966 Z'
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
    'M 1085 302 L 908 380 L 794 466 L 744 579',
    'M 1142 328 L 970 404 L 856 489 L 811 602',
    'M 1200 355 L 1032 428 L 923 516 L 886 629',
    'M 1260 382 L 1094 454 L 995 541 L 961 654'
  ],
  grain: [
    [1115, 320, 995, 380],
    [1225, 372, 1105, 432]
  ]
};

const rollPortraitSheet: PatternSheet = {
  width: 941,
  height: 1672,
  paths: [
    'M 383 862 L 453 1068',
    'M 466 854 L 544 1056',
    'M 545 845 L 631 1044',
    'M 621 837 L 714 1032'
  ],
  grain: [
    [415, 880, 470, 1030],
    [590, 862, 655, 1012]
  ]
};

export const WORKSHOP_SCENES: readonly WorkshopSceneConfig[] = [
  {
    id: 'textile',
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
