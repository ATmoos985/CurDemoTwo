---
routes:
  - overview
  - ai-hub
---

# CutPlan 品牌页、AI 协作中心与业务页面权限

左上角 `CutPlan` 徽标进入 `#/overview`。品牌页以服装与窗帘为主线，示例沙盒提供可实际求解的算例。侧栏「AI 协作中心」和草案空态按钮进入 `#/ai-hub`。全站核心业务页通过 `RoleReadOnlyBanner` 与 `RoleGuardedButton` 展示当前权限。

## Sub-features

- `HUB-01` 品牌宣传页。侧栏展开和收起时，点击 `.mp-nav-brand` 均进入 `#/overview`，并显示主标题「CutPlan 智能排样与下料优化平台」。首屏切换服装与窗帘，滚动阅读验布、对花、裁片与配带，可切换两组订单查看同一幅窗帘衬布的分切刀位及留边。衣片排法包含六项工艺。裁床交付展示 DXF 版型、PLT 唛架、G-Code 刀路与裁剪工单，实际试排进入 `#/showcase`。普通用户默认首页为 `#/workbench`。`DEMO` 登录后直达品牌页，精简侧栏保留徽标和示例沙盒，页内业务链接均通往沙盒。
- `HUB-02`：`#/ai-hub` AI 协作与 MCP 接入中心。展示安全红线横幅（服务端 403 硬拦截 AI 锁库/报工/质检）、4 步向导（含 `Codex CLI` / `Claude Desktop` / `Cursor` / `Pi` 配置生成、脱敏与回环校验）、25 工具与 2 Resources / 3 Prompts 目录、4 套实战提示词及待审 AI 草案列表；工作台草案收件箱空态提供直达 `#/ai-hub` 引导按钮。
- `HUB-03`：全站业务页面 RBAC 权限显性化。开启 `--auth` 后，`CuttingWorkbenchPage`（`PLAN_WRITE`）、`ResultsDetailPanel`（`EXECUTION_WRITE` / `PLAN_WRITE`）、`InventoryPage`（`WAREHOUSE_WRITE` / `QUALITY_WRITE`）、`InspectionPage`（`QUALITY_WRITE`）、`DocumentsPage`（`WAREHOUSE_WRITE`）、`ReconciliationPage`（`QUALITY_WRITE` / `PLAN_WRITE`）、`DemandCreatePage` / `DemandLibraryPage` / `ClusterCenterPage`（`PLAN_WRITE`）、`GarmentCutPlanPanel`（`PLAN_WRITE`）对无权角色保持全页面可读浏览与导出，同时展示可折叠 `RoleReadOnlyBanner` 并将越权写按钮置灰禁用（附带所需角色 `title` 提示）。

## How to get to it (user POV)

- 品牌宣传页通过左侧导航顶部的 `CutPlan` 徽标（`.mp-nav-brand`）进入。结果管理 `#/results` 默认折叠「进阶：绑定真实母卷并入账」，虚拟卷方案直接可见导出入口。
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

品牌页专项验收使用隔离认证实例和演示专员账号。登录后核对标题、材料切换、裁边自动巡查、指针与键盘定位、自然滚动与手动选工序。切换两组衬布组合，核对各子卷与留边之和等于母卷幅宽。依次操作六项衣片排法和四份输出样张。在减少动态效果的浏览器中，确认首屏打开后镜头停稳，移动指针和按方向键仍能查看不同位置的布纹。在 859 × 840 窗口内自然滚动，核对同一画布随四道工序变化，再反向滚动回到验布。在 `1366×768` 与 `1920×1080` 分别使用浅色及暗色主题检查溢出和页面错误，保留实拍。清理隔离实例后复核正式状态文件 SHA-256 与草案目录指纹。

## Gotchas

- `WORKBENCH_DEFAULT_ROUTE` 必须保持为 `'workbench'`，切勿把 `#/overview` 改为默认首页，以免破坏既有工作台首屏契约与自动化流程断言。
- `#/results` 页面「进阶：绑定真实母卷并入账」默认为折叠状态；自动化点击「＋ 按方案规格新建待检母卷」前必须先展开 `[data-testid="res-bind-roll-advanced"] summary`。
