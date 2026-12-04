import React from 'react';
import type { AuthSession } from '../../utils/authClient';
import {
  DEFAULT_STUDIO_SETTINGS,
  SettingsTabId,
  StartCornerType,
  StudioSettings
} from '../../store/studioSettings';
import { NumberInput } from '../ui/NumberInput';

export interface SettingsModalProps {
  open: boolean;
  initialTab?: SettingsTabId;
  auth: AuthSession;
  onClose: () => void;
  onCapabilitiesLoaded?: (summary: { ok: boolean; workers?: number; engineCount?: number }) => void;
}

export type SettingsTabGroup = 'workspace' | 'security';

export interface TabMeta {
  id: SettingsTabId;
  label: string;
  group: SettingsTabGroup;
  adminOnly?: boolean;
  realtime?: boolean;
  icon: React.ReactNode;
}

export const TABS: TabMeta[] = [
  {
    id: 'general',
    label: '画布与常规',
    group: 'workspace',
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <rect
          x="2.2"
          y="2.8"
          width="13.6"
          height="12.4"
          rx="2"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
        />
        <path d="M2.2 6.8h13.6M6.8 6.8v8.4" fill="none" stroke="currentColor" strokeWidth="1.4" />
      </svg>
    )
  },
  {
    id: 'craft',
    label: '裁切工艺与预设',
    group: 'workspace',
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <circle cx="5" cy="5" r="2.2" fill="none" stroke="currentColor" strokeWidth="1.5" />
        <circle cx="5" cy="13" r="2.2" fill="none" stroke="currentColor" strokeWidth="1.5" />
        <path
          d="M6.9 6.3 15.2 13.5M15.2 4.5 6.9 11.7"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          strokeLinecap="round"
        />
      </svg>
    )
  },
  {
    id: 'remnant',
    label: '料头与余料策略',
    group: 'workspace',
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <rect
          x="2.5"
          y="2.5"
          width="13"
          height="13"
          rx="1.8"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
        />
        <path
          d="M9.5 2.5v7h6M2.5 9.5h7v6"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.4"
          strokeLinejoin="round"
        />
      </svg>
    )
  },
  {
    id: 'engines',
    label: '排料策略与时限',
    group: 'workspace',
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <rect
          x="4.5"
          y="4.5"
          width="9"
          height="9"
          rx="1.6"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
        />
        <path
          d="M7.2 2v2.5M10.8 2v2.5M7.2 13.5V16M10.8 13.5V16M2 7.2h2.5M2 10.8h2.5M13.5 7.2H16M13.5 10.8H16"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          strokeLinecap="round"
        />
      </svg>
    )
  },
  {
    id: 'integration',
    label: '导出与打印',
    group: 'workspace',
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <path
          d="M6.2 5.5 2.8 9l3.4 3.5M11.8 5.5 15.2 9l-3.4 3.5M10.2 4l-2.4 10"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      </svg>
    )
  },
  {
    id: 'ai-mcp',
    label: 'AI 与 MCP 连接',
    group: 'workspace',
    realtime: true,
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <path
          d="M6.5 3.2v3.3M11.5 3.2v3.3M4.5 6.5h9v2.7a4.5 4.5 0 0 1-9 0V6.5ZM9 13.7v2.3"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      </svg>
    )
  },
  {
    id: 'users',
    label: '用户权限管理',
    group: 'security',
    adminOnly: true,
    realtime: true,
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <path
          d="M9 2.2 14.4 4.3v4.2c0 3.4-2.2 5.6-5.4 6.9-3.2-1.3-5.4-3.5-5.4-6.9V4.3L9 2.2Z"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          strokeLinejoin="round"
        />
        <circle cx="9" cy="8.1" r="1.6" fill="none" stroke="currentColor" strokeWidth="1.5" />
      </svg>
    )
  },
  {
    id: 'audit',
    label: '操作审计',
    group: 'security',
    adminOnly: true,
    realtime: true,
    icon: (
      <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true">
        <rect
          x="3"
          y="2.6"
          width="12"
          height="12.8"
          rx="1.8"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
        />
        <path
          d="M5.8 6.4h6.4M5.8 9.2h6.4M5.8 12h4"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          strokeLinecap="round"
        />
      </svg>
    )
  }
];

export const CORNERS: {
  id: StartCornerType;
  short: string;
  sub: string;
  cx: number;
  cy: number;
  dx: number;
  dy: number;
}[] = [
  { id: 'left-top', short: '左上起刀', sub: 'Left-Top · 标准 CAM', cx: 38, cy: 34, dx: 1, dy: 1 },
  { id: 'right-top', short: '右上起刀', sub: 'Right-Top · 右导轨顺流', cx: 242, cy: 34, dx: -1, dy: 1 },
  {
    id: 'left-bottom',
    short: '左下起刀',
    sub: 'Left-Bottom · 落料口左起',
    cx: 38,
    cy: 146,
    dx: 1,
    dy: -1
  },
  {
    id: 'right-bottom',
    short: '右下起刀',
    sub: 'Right-Bottom · 落料口右起',
    cx: 242,
    cy: 146,
    dx: -1,
    dy: -1
  }
];

const ENGINE_DISPLAY_NAMES: Record<string, string> = {
  crosscut: '通幅横切引擎',
  deepnest: '异形轮廓排料引擎',
  'cutkernel-guillotine': '自主高精度直刀内核 (C++)',
  'cutkernel-orthogonal': '自主非通切正交内核 (C++)',
  'cutkernel-irregular': '自主高精度异形内核 (C++)',
  javaguillotine: '二维直刀排料引擎',
  javaorthogonal: '二维非通切正交引擎',
  packingsolver: '高精度直刀引擎',
  'packingsolver-irregular': '高精度异形引擎',
  'highs-1d': '1D2.0 一维分切搭切引擎',
  'ortools-1d': '1D1.0 一维分切搭切引擎'
};

const ENGINE_MODE_LABELS: Record<string, string> = {
  CROSSCUT: '横切',
  GUILLOTINE: '直刀',
  ORTHOGONAL: '非通切正交',
  CONTOUR: '异形',
  SLITTING: '分切',
  RECTANGLE: '矩形',
  POLYGON: '多边形',
  '1D STRIP': '一维分条'
};

export function formatEngineDisplayName(id: string): string {
  return ENGINE_DISPLAY_NAMES[id] || '内置求解引擎';
}

export function formatEngineModeLabel(mode: string): string {
  return ENGINE_MODE_LABELS[mode] || mode;
}

function isPlainObject(v: unknown): v is Record<string, unknown> {
  return Boolean(v) && typeof v === 'object' && !Array.isArray(v);
}

function deepSettingsEqual(va: unknown, vb: unknown): boolean {
  if (Object.is(va, vb)) return true;
  if (Array.isArray(va) && Array.isArray(vb)) {
    return va.length === vb.length && va.every((item) => vb.includes(item));
  }
  if (isPlainObject(va) && isPlainObject(vb)) {
    const keys = new Set([...Object.keys(va), ...Object.keys(vb)]);
    for (const k of keys) {
      const aVal = va[k];
      const bVal = vb[k];
      if (aVal === undefined && bVal === undefined) continue;
      if (!deepSettingsEqual(aVal, bVal)) return false;
    }
    return true;
  }
  return false;
}

export function countChangedFields(a: StudioSettings, b: StudioSettings): number {
  let diff = 0;
  (Object.keys(DEFAULT_STUDIO_SETTINGS) as (keyof StudioSettings)[]).forEach((k) => {
    if (!deepSettingsEqual(a[k], b[k])) {
      diff += 1;
    }
  });
  return diff;
}

export interface SettingsSearchEntry {
  tabId: SettingsTabId;
  tabLabel: string;
  rowId: string;
  title: string;
  keywords: string;
  developerOnly?: boolean;
  adminOnly?: boolean;
}

export const SETTINGS_SEARCH_INDEX: SettingsSearchEntry[] = [
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-theme', title: '界面外观主题（浅色 / 暗色 / 跟随系统）', keywords: '主题 外观 暗色 浅色 护眼 跟随系统 dark light system' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-preset', title: '主题预设（经典简约 / 精密钴蓝 / 暖纸图纸 / 极简石墨 / 车间暗夜 / 高对比工控）', keywords: '主题 预设 经典简约 精密钴蓝 暖纸图纸 极简石墨 车间暗夜 高对比工控 preset classic cobalt paper graphite midnight high-contrast' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-accent', title: '全局强调色与自由取色', keywords: '强调色 颜色 主题色 取色 hex accent color' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-visual-tune', title: 'Theme Studio 实时调试（对比度 / 圆角 / 密度 / 动效速度 / 导入导出）', keywords: 'theme studio 实时调试 质感 对比度 圆角 密度 动效 速度 节奏 导入 导出 json contrast radius density motion' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-orient', title: '画布铺布视角（纵向 / 横向）', keywords: '画布 视角 纵向 横向 卷布 台板' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-overview-scenes', title: '产品介绍页展示场景（纺织裁床 / 钣金激光 / 卷材分条）', keywords: '介绍页 宣传页 总览 场景 显示 隐藏 裁布机 钣金 钢材 激光 卷材 光学膜 分条 overview' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-overview-default', title: '产品介绍页默认首屏场景', keywords: '介绍页 首屏 默认 场景 裁布机 钣金 卷材 overview default' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-corner', title: '机床起刀零点', keywords: '起刀 零点 坐标 左上 右上 左下 右下' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-dim', title: '尺寸与件号标注', keywords: '尺寸 件号 标注 图层' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-path', title: 'CNC 刀序与走刀轨迹', keywords: '刀序 轨迹 G00 G01 路径' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-guide', title: '排程流程引导条', keywords: '引导 流程 步骤 工作台' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-expand-inv', title: '默认展开工厂库存模块', keywords: '侧栏 导航 折叠 库存 车间' },
  { tabId: 'general', tabLabel: '画布与常规', rowId: 'cfg-row-dev', title: '开发者模式', keywords: '开发者 dev 高级 调试 超参 引擎 契约' },

  {
    tabId: 'craft',
    tabLabel: '裁切工艺与预设',
    rowId: 'cfg-row-presets',
    title: '行业场景契约包（ConstraintPack）与全量原语精调',
    keywords:
      '行业 预设 契约包 模板 窗帘 板材 服装 钣金 修边 trimLeftMm trimRightMm trimTopMm trimBottomMm 共边 commonEdgeBonus 早停 stagnationMs 齐套 kitBindingEnabled 引入线 leadInMm 热分散 thermalSpreadRadiusMm 微连接 microJointMinEdgeMm 顺纹 enforceWoodGrain 封边 edgeBandingAllowanceMm'
  },
  {
    tabId: 'craft',
    tabLabel: '裁切工艺与预设',
    rowId: 'cfg-row-fabric-defect',
    title: '窗帘对花、布边与疵点分级策略',
    keywords:
      '窗帘 对花 花距 repeatY repeatX 相位 phaseY phaseX 布边 selvedge leftSelvedgeMm rightSelvedgeMm 辅片 疵点 分级 severity avoidancePolicy HARD_FORBID MUST_AVOID ALLOW_AUXILIARY PENETRABLE'
  },
  { tabId: 'craft', tabLabel: '裁切工艺与预设', rowId: 'cfg-row-margin', title: '疵点避让外扩', keywords: '疵点 避让 外扩 安全 容差' },
  { tabId: 'craft', tabLabel: '裁切工艺与预设', rowId: 'cfg-row-trim', title: '卷头修边切头', keywords: '卷头 修边 切头 trim' },
  { tabId: 'craft', tabLabel: '裁切工艺与预设', rowId: 'cfg-row-gap', title: '裁片安全刀缝', keywords: '刀缝 间距 片距 kerf gap' },
  { tabId: 'craft', tabLabel: '裁切工艺与预设', rowId: 'cfg-row-first-stage', title: '首阶段直刀方向', keywords: '首刀 直刀 横切 纵切 方向' },
  { tabId: 'craft', tabLabel: '裁切工艺与预设', rowId: 'cfg-row-rotation', title: '裁切方向规则', keywords: '旋转 90度 180度 对倒 单向 双向 经向 丝缕 工作台' },

  { tabId: 'remnant', tabLabel: '料头与余料策略', rowId: 'cfg-row-remnant-quick', title: '常用余料回收门槛档位', keywords: '余料 料头 门槛 快捷档 回收' },
  { tabId: 'remnant', tabLabel: '料头与余料策略', rowId: 'cfg-row-remnant-w', title: '最小回收宽度 W', keywords: '余料 宽度 最小 入库' },
  { tabId: 'remnant', tabLabel: '料头与余料策略', rowId: 'cfg-row-remnant-l', title: '最小回收长度 L', keywords: '余料 长度 最小 入库' },

  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-time2d', title: '二维基准求解时限', keywords: '二维 时限 超时 秒' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-constraint-pack', title: '行业契约包（ConstraintPack）', keywords: '契约包 窗帘 板材 服装 钣金 共边 四边修边 齐套' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-stagnation', title: '极速早停停滞阈值', keywords: '早停 停滞 stagnation 毫秒 收敛' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-fallback', title: '备用引擎自动回退', keywords: '回退 备用 引擎 容错' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-strategies2d', title: '二维并行排料策略', keywords: '策略 经向 旋转 异形 进化 基线' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-slit-profile', title: '一维默认求解档位（快捷解 / 精确解）', keywords: '一维 分切 快捷解 精确解 预览 档位' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-slit-engine', title: '一维求解引擎（1D1.0 / 1D2.0）', keywords: '一维 引擎 1d1.0 1d2.0 切换' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-slit-both', title: '同时对照快捷解与精确解', keywords: '一维 对照 快捷解 精确解' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-slit-time', title: '一维总求解时限', keywords: '一维 分切 时限 秒' },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-slit-adv', title: '一维底层算法超参', keywords: 'topk 迭代 花型池 超产 宽幅 换刀', developerOnly: true },
  { tabId: 'engines', tabLabel: '排料策略与时限', rowId: 'cfg-row-engine-table', title: '求解内核能力与引擎状态表', keywords: '内核 引擎 并发 线程 状态', developerOnly: true },

  { tabId: 'integration', tabLabel: '导出与打印', rowId: 'cfg-row-export-prefix', title: 'CAM 导出文件前缀', keywords: '导出 前缀 dxf nc cam 文件名' },
  { tabId: 'integration', tabLabel: '导出与打印', rowId: 'cfg-row-ticket-cuts', title: 'A4 随工单打印直刀顺序表', keywords: '打印 工单 a4 直刀 坐标' },
  { tabId: 'integration', tabLabel: '导出与打印', rowId: 'cfg-cnc-post-card', title: 'CNC G-Code 后处理参数', keywords: 'cnc gcode 进给 空程 下刀 抬刀 后处理', developerOnly: true },
  { tabId: 'integration', tabLabel: '导出与打印', rowId: 'cfg-row-openapi', title: '开放接口与外部系统集成契约', keywords: 'openapi mes mcp 接口 流水', developerOnly: true },

  { tabId: 'ai-mcp', tabLabel: 'AI 与 MCP 连接', rowId: 'cfg-row-ai-mcp-mode', title: 'AI 与 MCP 连接模式（本机直连 / 云端服务器）', keywords: 'ai mcp codex claude workbuddy cursor 本机 云端 连接 握手' },
  { tabId: 'ai-mcp', tabLabel: 'AI 与 MCP 连接', rowId: 'cfg-row-ai-mcp-presets', title: 'AI 工具权限档位（安全只读 / 排产副驾驶）', keywords: 'ai mcp 权限 只读 试排 草案 建单 安全红线' },
  { tabId: 'ai-mcp', tabLabel: 'AI 与 MCP 连接', rowId: 'cfg-row-ai-mcp-clients', title: '本机 AI 客户端一键连接（Codex / Claude / WorkBuddy / Cursor）', keywords: 'codex claude workbuddy cursor 一键连接 断开 同步' },
  { tabId: 'ai-mcp', tabLabel: 'AI 与 MCP 连接', rowId: 'cfg-row-ai-mcp-cloud', title: '云端 Streamable HTTP MCP 接入配置', keywords: '云端 服务器 http bearer mcp_api_token 远程' },

  { tabId: 'users', tabLabel: '用户权限管理', rowId: 'settings-tab-users', title: '用户权限、多角色授权与 AI Agent 凭证管理', keywords: '用户 账号 agent 角色 密码 权限 超管', adminOnly: true },
  { tabId: 'audit', tabLabel: '操作审计', rowId: 'settings-tab-audit', title: '全站操作审计流水检索', keywords: '审计 日志 记录 操作人', adminOnly: true }
];

export const StepperNumberInput: React.FC<{
  id: string;
  value: number;
  min: number;
  max: number;
  step: number;
  unit: string;
  onChange: (next: number) => void;
}> = ({ id, value, min, max, step, unit, onChange }) => {
  const bump = (dir: -1 | 1) => {
    const raw = Number((value + dir * step).toFixed(2));
    onChange(Math.min(max, Math.max(min, raw)));
  };
  return (
    <div className="sc-stepper">
      <button
        type="button"
        className="sc-step-btn"
        aria-label="减小数值"
        disabled={value <= min}
        onClick={() => bump(-1)}
      >
        −
      </button>
      <NumberInput
        id={id}
        min={min}
        max={max}
        step={step}
        className="sc-step-input num"
        value={value}
        onValueChange={onChange}
      />
      <button
        type="button"
        className="sc-step-btn"
        aria-label="增大数值"
        disabled={value >= max}
        onClick={() => bump(1)}
      >
        +
      </button>
      <span className="sc-step-unit num">{unit}</span>
    </div>
  );
};
