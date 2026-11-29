---
routes:
  - overview
  - demands
  - demand-library
  - clusters
  - workbench
  - slitting
  - results
  - ai-hub
  - reconciliation
  - cost-analytics
  - inventory
  - inspection
  - documents
  - garment
  - showcase
  - settings
  - login
  - profile
  - users
  - audit-logs
---

# 导航壳层、主路由渲染与旧书签重定向

用户打开 `/app/` 后，应能通过左侧精简 **3 组 11 项**主导航（默认展开「生产主流程」4 项，默认折叠「库存与车间（可选）」3 项与「核算与试验（可选）」4 项，支持设置项 `expandInventoryNav` 控制库存组默认展开；以及左上角黑色 `CutPlan` 徽标 `.mp-nav-brand` 直达 `#/overview` 总览大屏、左下角引擎状态胶囊 `#engine-status` / 设置入口 / 顶栏账号抽屉）无报错访问全部 **20 个现代业务路由**（19 个带侧栏路由 + `#/login` 独立登录路由，含 `#/overview`、`#/ai-hub`、`#/slitting` 及 `#/workbench?taskId=&resultId=&draftId=` 深链），历史旧书签 Hash 自动跳转至对应现代路由，且纯浏览过程不产生任何非 GET 写请求或脚本异常。

## Sub-features

- `NAV-01`：3 组 11 项主导航分组结构（`生产主流程`、`库存与车间（可选）`、`核算与试验（可选）`）与当前激活态高亮（`[aria-current="page"]` 在全站 19 个带壳路由中严格唯一：`#/overview` 高亮 `.mp-nav-brand`；`订单与需求` 同时覆盖 `#/demand-library`、`#/demands`、`#/clusters`；`搭切工作台` 同时覆盖 `#/workbench`、`#/slitting`；`#/settings`/`#/users`/`#/audit-logs` 高亮底部设置入口；`#/profile` 保持背后的内容路由高亮）。
- `NAV-02`：20 个现代 Hash 路由（19 个带侧栏路由含 `#/overview`、`#/ai-hub`、`#/settings`、`#/profile`、`#/users`、`#/audit-logs`、`#/slitting` + `#/login` 无侧栏独立登录页）正常渲染一级标题且零 `pageerror`。
- `NAV-03`：6 类已下线旧路由（`#/tasks`、`#/task/new`、`#/planning`、`#/execution`、`#/quality`、`#/analysis`，以及带上下文参数的 `#/task/<id>` → `#/demands?append=<id>`、`#/execution/<id>/<planId>` → `#/results?taskId=<id>`、`#/execution/...?intent=quality` → `#/reconciliation`）自动重定向至对应现代路由。
- `NAV-04`：待排订单（`#/demand-library`）搜索框、空态文案、页头直达 `纸样模板`/`新建需求` 与状态下拉筛选可用（页面另含优先级筛选与排序控件）。
- `NAV-05`：方案与工单（`#/results`）空列表态提供可直达 `#/workbench` 的跳转链接；左上角 `.mp-nav-brand` 在侧栏展开与收起状态下点击均直接跳转 `#/overview`。
- `NAV-06`：全量只读浏览期间零非 GET 写请求、零 `pageerror`，根路径 `/` 返回 `302 → /app/`，且已退场经典旧页 `/index.html`、`/linear.html` 返回 `404`。

## How to get to it (user POV)

- 浏览器访问 `http://127.0.0.1:<PORT>/`（302 重定向）或直达 `http://127.0.0.1:<PORT>/app/`（免登默认落点 `#/workbench`；认证未登录自动重定向 `#/login?redirect=...`）。
- 左侧导航顶部黑色 `CutPlan` 徽标（`.mp-nav-brand`）：点击直接跳转 `CutPlan 总览大屏`（`#/overview`）；侧栏展开/收起交由顶栏左侧切换按钮负责。
- 左侧边栏 **3 组 11 项**导航：
  - **生产主流程**（默认展开）：`订单与需求`（`#/demand-library`，页内直达 `新建需求 #/demands` 与 `纸样模板 #/clusters`）、`搭切工作台`（`#/workbench`，另有 1D 深链 `#/slitting` 与外部试排深链 `#/workbench?taskId=&resultId=&draftId=`）、`方案与交付`（`#/results`）、`AI 协作中心`（`#/ai-hub`）
  - **库存与车间（可选）**（默认折叠，可在设置「画布与常规」开启默认展开）：`卷料台账`（`#/inventory`）、`验布打标`（`#/inspection`）、`出入库单`（`#/documents`）
  - **核算与试验（可选）**（默认折叠）：`复检与对账`（`#/reconciliation`）、`成本与备料`（`#/cost-analytics`）、`服装唛架`（`#/garment`）、`示例沙盒`（`#/showcase`）
- **左侧导航栏底部** `nav-foot` 包含引擎状态胶囊 `#engine-status` 与设置入口（`#/settings` 及 `#/settings/<tab>`）；**顶栏右侧**账号菜单抽屉提供 `个人中心`（`#/profile`）、`用户与 Agent`（`#/users`）、`操作审计`（`#/audit-logs`）及登出/切换账号。

## Driving it with Playwright (`verify-ctl.mjs`)

Preconditions: 已通过 `verify-ctl.mjs launch` 启动非 `8080` 免登隔离实例，且 `verify-ctl.mjs doctor` 返回 `HEALTHY`（认证模式下 `nav` 结构与 `#/login` 重定向由 `auth-rbac-agent-audit` 覆盖）。

- **执行全量只读 UI 冒烟（覆盖全部 20 个现代路由、3 组侧栏与 `.mp-nav-brand` 点击跳转）**：
  - 命令：`node .agents/skills/verify-cutdemotwo/scripts/verify-ctl.mjs drive --session "<sessionFile>" --script ui-preview`
  - 可观测结果：退出码 `0`；证据日志末尾 JSON 输出 `"failed": 0, "skipped": 0`，且 `browsing has no business writes or script errors` 为 `true`。
- **验证根路径重定向与已退场经典旧页 404**：
  - 命令：`curl.exe -s -o NUL -w "%{http_code}" http://127.0.0.1:<PORT>/`（期望 `302`），以及 `/index.html`、`/linear.html`（均期望 `404`）。

## Gotchas

- `ui-preview` 监听全过程 `page.on('request')`，一旦某个页面在挂载时误发 `POST`/`PUT`/`DELETE` 请求会立即判定失败，属于设计内的只读防回归护栏。
- 非首屏页面采用 `React.lazy` 分包懒加载；若刚修改前端未重新执行 `npm run build --prefix frontend` 或未重打包 JAR，可能加载到旧静态资源，先用 `doctor` 核对 JAR 时间戳。
- `app-ui-preview.cjs` 显式拒绝 `BASE_URL` 指向 `8080` 端口或非 `localhost`/`127.0.0.1` 地址。
