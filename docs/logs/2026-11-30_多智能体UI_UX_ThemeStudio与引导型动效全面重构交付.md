# 多智能体 UI/UX、Theme Studio 与引导型动效全面重构交付（2026-11-30）

## 1. 背景与目标

针对前端各模块长期“搭积木式”演进导致的四大核心痛点，在不推翻底层业务 API、算法引擎与 Konva 四层 CAD 画布内核的前提下，通过 4 路调研 + 5 路并行开发（Wave 1 / Wave 2 / Wave 3）与 Stitch 设计系统协同完成全站重构：

1. **视觉与主题割裂**：原 18 个 CSS 存在 1,165+ 处硬编码色值，暗色模式大面积漏白且切非蓝强调色失效；
2. **默认外观保护 + 可实时调试主题**：按用户要求**保持现有默认经典配色（浅色冷白 `#f5f6f8` / `#ffffff` + `#5b61f6` 及现有暗色深板岩质感）不变**，同时在设置中心内置可视化 **Theme Studio**；
3. **搭切工作台人机工学断层**：解决“进工作台不知怎么开工、窄屏主按钮消失、多主按钮打架、落库后不知下一步去哪”；
4. **全链路跨页断点与非合成层重绘动效**：打通 `openDrafts=1` / `rollId` / `dim=2D` / `schemeId` 跨页上下文深链，落地 8 类纯 GPU 合成层引导型动效并 100% 尊重 `prefers-reduced-motion`。

- **Stitch 云端设计系统真相源**：项目 `projects/3751640490291031072` · 资产 `assets/10521854318626601264`（`CutPlan 精密工业设计系统 v2（保留经典主色）`）。
- **严格零改动保护红线**：`WorkbenchBoardCanvas.tsx` 及 `frontend/src/components/canvas/*`（13 个底层画布模块）、`CadCanvasView.tsx`、`SlittingStripBar.tsx`、`ToolpathPlayerBar.tsx` 与全部后端 Java / `/api/v2/*` 契约零破坏。

---

## 2. 核心变更清单

### Wave 1：Theme Studio 唯一视觉底座与 8 类 GPU 合成层动效内核
- **新建**：
  - `frontend/src/styles/tokens.css`：全站唯一颜色/表面对比度/圆角系数/密度系数/动效倍速令牌底座，默认配色 100% 沿用现有冷白与 `#5b61f6`，通过 `color-mix()` 自动派生全站交互色，内置 6 套预设（经典简约/精密钴蓝/暖纸图纸/极简石墨/车间暗夜/高对比工控）。
  - `frontend/src/store/themeAppearance.ts`：外观纯函数与 DOM 令牌适配器（6 套预设、WCAG 对比度计算、`system` 偏好监听、JSON 导入/导出、兼容旧 `localStorage` 键）。
  - `frontend/src/components/settings/SettingsThemeStudioSection.tsx`：设置中心可视化 Theme Studio（模式切换、6 套预设卡片、精选色卡 + 系统取色器 + Hex 微调 + WCAG 实时读数、对比度/圆角/密度/动效 2×2 调校、同屏实时预览沙盒、导入/导出与一键恢复默认）。
  - `frontend/src/store/__tests__/themeAppearance.test.ts`：Theme Studio 单元测试。
- **修改**：
  - `frontend/src/store/studioSettings.ts`（接入 `appearance`，`showWorkflowGuide` 默认改为 `true`）、`SettingsGeneralTab.tsx`、`SettingsModal.tsx`（取消关闭自动回滚外观快照）、`main.tsx`（首行置顶加载 `tokens.css` 与启动初始化）。
  - `frontend/src/styles/motion-system.css`（唯一动效真相源，乘算 `--cp-motion-scale`，8 类纯 GPU 合成层原语：路由/View Transitions 与页签滑块、`.cp-cta-guide` 主按钮柔光呼吸、抽屉/边缘把手合成推移、3 类 `<dialog>` 与 `.toast` 对称无模糊进退场、`.cp-stagger-item` 错峰落位、`.cp-pulse-ring`/`.cp-shimmer`/`.cp-metric-pop`、`.cp-locate-ring` 定位脉冲圈、100% 减弱动效归零）。
  - `frontend/src/lib/core/util.js`（`toast()` 对称进退场）、`frontend/src/components/WorkspaceTabBar.tsx`（`.cp-tab-indicator` GPU 页签滑块）。

### Wave 2：全站样式清淤、搭切工作台人机工学重塑与全链路接力闭环
- **全站 17 个样式文件去割裂与暗色零漏白**：清理 `theme-magpie.css`、`tokens-dark.css`、`theme-workbench-v2.css`、`theme-magpie-showcase.css`、`theme-demand-create.css`、`theme-demand-library.css`、`theme-magpie-inventory.css`、`theme-magpie-settings.css`、`theme-magpie-results.css`、`theme-overview.css`、`theme-ai-hub.css`、`security-views.css`、`studio.css`、`app-base.css`、`multiMaterialWorkbench.css`、`draftInbox.css`、`garment-cutplan.css` 中的硬编码紫/蓝强调色、暗色漏白（含 4 处 `var(--cp-ink)` 白底白字对比度陷阱）、非打印 `backdrop-filter` 模糊与非合成层循环重绘；同步打磨 1366×768 紧凑单行顶栏与 `34px` 画布工具栏。
- **搭切工作台人机工学重塑**：
  - 新建 `WorkbenchEmptyGuide.tsx`（2D 空态标准 Flex 文档流底栏起步引导卡，区分示例/真实订单，与右下缩放胶囊零重叠）与 `WorkbenchNextStepCard.tsx`（落库后吸底区上方常驻绿色下一步接力卡）。
  - 修改 `CuttingWorkbenchPage.tsx`（消费 `initialOpenDrafts`/`initialRollId`/`initialDim`，右栏折叠阈值调至 `<960px`）、`WorkbenchTopBar.tsx`（常显 4 步精准聚焦引导带 + 1366 单行瘦身）、`WorkbenchCenterPanel.tsx`（接入起步引导卡与 `<960px` 浮动呼出钮）、`WorkbenchRightPanel.tsx` & `SlittingResultHeroPanel.tsx`（严格 5 态单 `btn pri` 状态机）、`WorkbenchWorkspaceView.tsx`（修复 1D 同缸推荐误写 `selectedRollId` → `slitRollId`）。
- **全链路导航与跨页接力闭环**：
  - 新建通用 `components/ui/NextStepBanner.tsx`；扩展 `utils/routeUtils.ts` 解析 `openDrafts`/`rollId`/`dim`/`schemeId`；
  - 修改 `App.tsx`（左上角 CutPlan 品牌区增加「总览」提示微标且保持每路由 `nav [aria-current="page"] === 1`）、`AccountMenuDrawer.tsx`（闭合态不向 DOM 暴露排在主标题之前的隐藏 `<h1>`）、`DraftInboxDrawer.tsx`/`useDraftInbox.ts`/`AiHubPage.tsx`（打通 `#/workbench?openDrafts=1`）、`OverviewDashboardPage.tsx`（动态单主动作卡 + 错峰落位）、`DemandCreatePage.tsx`（保存后接力条 + 非法行脉冲定位）、`DemandLibraryPage.tsx`（去重纸样入口 + `?taskId=` 深链）、`InventoryPage.tsx`/`GarmentWidthPage.tsx`（跳工作台同步切 `2D` 防串台）、`InspectionPage.tsx`（放行后主次按钮纠偏 + 带 `rollId` 接力）、`ResultsDetailPanel.tsx`（单主动作 + 完工接力复检/成本 + 补片单直达工作台）、`ReconciliationPage.tsx`（消费 `schemeId`/`taskId` 自动定位高亮）、`settingsMeta.tsx`（补充 Theme Studio 搜索索引）。

---

## 3. 验证与实测数据

| 验证项 | 发现/计划 | 实际执行 | 成功 | 失败 | 跳过 | 说明 |
| :--- | ---: | ---: | ---: | ---: | ---: | :--- |
| 前端 TypeScript 检查（`npm run typecheck --prefix frontend`） | 1 | 1 | 1 | 0 | 0 | 0 错误 |
| 前端 Vitest 单元测试（`npm test --prefix frontend`） | 249 | 249 | 249 | 0 | 0 | 46 文件全绿（含新增 `themeAppearance.test.ts` 与深链测试） |
| 前端生产构建（`npm run build --prefix frontend`） | 1 | 1 | 1 | 0 | 0 | 281 模块刷新 `src/main/resources/static/app/` |
| JS 模块与脚本测试（`node --test src/test/js/*.test.mjs scripts/*.test.mjs`） | 186 | 186 | 186 | 0 | 0 | 含前端全图 Tarjan SCC 无环门禁 |
| 全仓架构耦合体检（`node scripts/arch-coupling-audit.mjs --fail-on-cycle`） | 1 | 1 | 1 | 0 | 0 | 0 循环依赖、超千行文件 `0`、`useStudioStore` 扇入 `3`、画布边界 `PASS` |
| 工作流闭环门禁（`node scripts/workflow-closure-audit.mjs --fail`） | 1 | 1 | 1 | 0 | 0 | 四维度 0 违规（20 路由/121 OpenAPI/0 超千行） |
| 后端入口与架构测试（`SiteEntryTests` + `ModuleBoundaryTests`） | 20 | 20 | 20 | 0 | 0 | 后端零业务改动，打包 `CutDemoTwo-0.0.1-SNAPSHOT.jar` 成功 |
| 隔离 `18091` 真机 E2E：`ui-preview` | 30 | 30 | 30 | 0 | 0 | 20 路由 + 6 重定向 + 导航/Logo 跳总览 + 零报错 |
| 隔离 `18091` 真机 E2E：`unified-workflow` | 5 | 5 | 5 | 0 | 0 | 下单→2D排料→落库→验布绑卷→完工记账→设置中心全闭环 |
| 隔离 `18091` 真机 E2E：`drafts-inbox-and-relay` | 21 | 21 | 21 | 0 | 0 | 草案收件箱分页/作废/过期/多料联排全闭环 |
| 隔离 `18091` 真机 E2E：`inspection-and-slitting` | 20 | 20 | 20 | 0 | 0 | 跑布验疵放行 + 1D 分切排产与配方导出全闭环 |
| 正式 `8080` 浏览器真机视觉巡检（1366×768，只读零写库） | 9 | 9 | 9 | 0 | 0 | 暗色 4 页零漏白、Theme Studio 实时调色与复位、顶栏首行零折行、`.ctool` `34px`、起步卡与缩放胶囊 `0px` 重叠、底沿 `748px <= 768px` |

- **正式库存零污染证明**：全部隔离 E2E 跑完后 `prodInventoryUntouched: true`、`prodDraftsUntouched: true`（`data/cutdemo-state.json` SHA-256 严格一致）。
