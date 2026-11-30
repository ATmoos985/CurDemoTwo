---
routes:
  - overview
  - ai-hub
---

# 总览大屏、AI 协作中心与全站权限显性化

验证 CutPlan 减法重构后的两大核心中枢页面及全站业务页面 RBAC 显性权限门禁：点击左上角黑色 `CutPlan` 徽标（`.mp-nav-brand`）直达 `#/overview` 总览大屏（优先聚合 `GET /api/v2/overview/summary` 并在异常时并行降级 8 个只读接口，呈现 5 张真实 KPI、4 步生产主流程卡、左栏 3 态待办工作台及右栏零库存快速下料/AI 状态卡）；通过左侧主流程「AI 协作中心」或草案空态直达 `#/ai-hub`（展示 AI 零直扣安全红线、4 步 MCP 接入向导、25 工具能力地图、实战提示词与待确认草案列表）；全站核心业务页对无写权限角色明确呈现 `RoleReadOnlyBanner` 与禁用态 `RoleGuardedButton`。

## Sub-features

- `HUB-01`：`#/overview` CutPlan 产品全景宣传页与总览大屏切换。无论左侧栏处于展开或收起态，点击左上角黑色 `CutPlan` 徽标均直接跳转 `#/overview`（`[aria-current="page"]` 唯一落在 `.mp-nav-brand`），默认呈现基于 Stitch 设计的 CutPlan 产品全景与自研算法实测宣传页（含 4 项极限基准 KPI、6 行压测表、五大行业方案、六大核心优势与 32 套算例入口，零第三方求解器词），非 `DEMO` 账号可通过页头「运营驾驶舱」按钮切换至 5 张 KPI / 4 步流程 / 3 态待办驾驶舱（`1366×768` 零横向溢出）；默认首页（`/app/` 与 `#/`）仍保持为 `#/workbench`。`DEMO` 演示专员（`demo / demo123`）登录后锁定精简展示模式，仅可见左上角 `CutPlan`（`#/overview`）与左侧 `示例沙盒`（`#/showcase`），隐藏设置入口与后台业务页。
- `HUB-02`：`#/ai-hub` AI 协作与 MCP 接入中心。展示安全红线横幅（服务端 403 硬拦截 AI 锁库/报工/质检）、4 步向导（含 `Codex CLI` / `Claude Desktop` / `Cursor` / `Pi` 配置生成、脱敏与回环校验）、25 工具与 2 Resources / 3 Prompts 目录、4 套实战提示词及待审 AI 草案列表；工作台草案收件箱空态提供直达 `#/ai-hub` 引导按钮。
- `HUB-03`：全站业务页面 RBAC 权限显性化。开启 `--auth` 后，`CuttingWorkbenchPage`（`PLAN_WRITE`）、`ResultsDetailPanel`（`EXECUTION_WRITE` / `PLAN_WRITE`）、`InventoryPage`（`WAREHOUSE_WRITE` / `QUALITY_WRITE`）、`InspectionPage`（`QUALITY_WRITE`）、`DocumentsPage`（`WAREHOUSE_WRITE`）、`ReconciliationPage`（`QUALITY_WRITE` / `PLAN_WRITE`）、`DemandCreatePage` / `DemandLibraryPage` / `ClusterCenterPage`（`PLAN_WRITE`）、`GarmentCutPlanPanel`（`PLAN_WRITE`）对无权角色保持全页面可读浏览与导出，同时展示可折叠 `RoleReadOnlyBanner` 并将越权写按钮置灰禁用（附带所需角色 `title` 提示）。

## How to get to it (user POV)

- 总览大屏：点击左侧导航顶部黑色 `CutPlan` 徽标（`.mp-nav-brand`，`#/overview`）；结果管理 `#/results` 默认折叠「进阶：绑定真实母卷并入账」，虚拟卷方案直接可见导出入口。
- AI 协作中心：点击左侧「生产主流程」→ `AI 协作中心`（`#/ai-hub`），或工作台草案收件箱空态按钮 / 个人中心 / 设置集成页入口。
- 全站权限显性化：在 `--auth` 模式下以非全权角色（如 `operator`、`inspector`、`warehouse`）访问对应页面，核对 `[data-testid="role-readonly-banner"]` 与按钮 `[data-guard-allowed="false"]` 属性及原生 `disabled` 状态。

## Driving it with Playwright / HTTP (`verify-ctl.mjs`)

Preconditions: 已通过 `verify-ctl.mjs launch` 启动隔离实例且 `doctor` 返回 `HEALTHY`（权限显性化需 `--auth` 模式）。

- **只读壳层与路由冒烟（含 `#/overview`、`#/ai-hub` 及 `.mp-nav-brand` 展开/收起点击）**：
  - 命令：`node .agents/skills/verify-cutdemotwo/scripts/verify-ctl.mjs drive --session "<sessionFile>" --script ui-preview`
  - 可观测结果：退出码 `0`，覆盖 `#/overview` 与 `#/ai-hub` 渲染且零写请求、零 `pageerror`。
- **后端总览聚合与个人 Agent 端点核对**：
  - 只读聚合接口：`GET /api/v2/overview/summary`（免登及 5 角色 `200`，匿名 `--auth` 返回 `401`）。
  - 个人 Agent 自助凭据接口：`GET/POST /api/v2/auth/my-agents`、`POST /api/v2/auth/my-agents/{agentId}/revoke`（`ADMIN`/`PLANNER` 仅管理归属本人凭证，其他角色/Agent `403`）。

## Gotchas

- `WORKBENCH_DEFAULT_ROUTE` 必须保持为 `'workbench'`，切勿把 `#/overview` 改为默认首页，以免破坏既有工作台首屏契约与自动化流程断言。
- `#/results` 页面「进阶：绑定真实母卷并入账」默认为折叠状态；自动化点击「＋ 按方案规格新建待检母卷」前必须先展开 `[data-testid="res-bind-roll-advanced"] summary`。
