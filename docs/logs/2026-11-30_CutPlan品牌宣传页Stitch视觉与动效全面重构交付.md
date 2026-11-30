# CutPlan 品牌宣传页 Stitch 视觉与动效全面重构交付（2026-11-30）

## 1. 背景与重构原则
针对上一版 `#/overview` 宣传页被指出的「后台卡片墙、数据/压测表堆砌、包含运营驾驶舱切换按钮、缺少设计感与动效」等问题，本次彻底推翻并重做：
- **彻底去除运营驾驶舱与压测表**：`#/overview` 专职承担 CutPlan 品牌与核心能力宣传页，不再提供「运营驾驶舱」切换按钮、KPI 计数器或压测数据表；后端只读接口 `GET /api/v2/overview/summary` 与对应工具 `overviewDashboardUtils.ts` 保留兼容。
- **新建 Stitch 独立项目与专属设计系统**：绝不复用工控表单工作台的 `CutPlan Industrial v2`，新建 Stitch 项目 `projects/7166759764494424313`（`CutPlan Brand Showcase Kinetic Editorial`），生成专属设计系统 `assets/7a4c8a408b6245b8bc2d8675964d2ae7`（Architectural Obsidian Darkroom & Precision Optical Cutting Atelier）及品牌屏幕 `screens/536cf518ba5142a6b41960e109cf3708`。
- **以 60fps 动效与视觉传达为核心主角**：全程仅使用 GPU 合成层属性（`transform` / `opacity` / `stroke-dashoffset`），严禁非打印 `backdrop-filter`，自动遵循 `prefers-reduced-motion`，严禁提及任何第三方求解器词。

## 2. 核心变更清单
- **数据层与 60fps 动态舞台**：
  - 重写 `frontend/src/pages/overview/cutplanBrandData.ts`（176 行）：精简为四幕式视觉叙事元信息（Hero 4 阶段运动学指标、三大引擎演播规范、四大 Bento 动态微剧场及五大制造行业工艺光谱）。
  - 新建 `frontend/src/pages/overview/BrandMotionStages.tsx`（433 行）：
    1. `HeroKineticNestingStage`：光学坐标画布、激光横向往复扫描、零件磁吸锁位、红色疵点禁入带绕避、贯通刀路动态描边及翡翠绿可回收料头高亮；
    2. `EngineTheaterStage`：单舞台切换 `guillotine`（①→②→③ 直刀级联切开 + 避疵）、`contour`（异形曲面互扣 + 内孔套料 + 激光共边走刀）、`slitting`（宽幅母卷推进与三圆刀同步分条）；
    3. `FeatureMicroStage`：拖拽触碰警戒线回弹、绿色料头飞入下一单接力复用、虚实双轨合卷流转、DXF / PLT / G-Code / A4 随工单四层展开。
- **页面、样式与壳层收口**：
  - 重写 `frontend/src/pages/overview/CutPlanBrandShowcase.tsx`（308 行）、`frontend/src/styles/theme-brand-showcase.css`（730 行）及 `frontend/src/styles/theme-brand-keyframes.css`（214 行），兼容深黑曜石光学暗房与暖白建筑纸双主题（内部矢量剧场恒定深色光学衬底）。
  - 精简 `frontend/src/pages/OverviewDashboardPage.tsx`（42 行），删除已无使用的 `OverviewTodoSection.tsx`、`theme-overview.css` 并清理 `frontend/src/main.tsx` 导入。
  - 更新 `frontend/src/App.tsx` 左上角 `.mp-nav-brand` 提示文案为「CutPlan 产品介绍」。
- **测试与验收文档同步**：
  - 更新 `frontend/src/pages/__tests__/overviewDashboard.test.ts` 与 `.agents/skills/verify-cutdemotwo/features/overview-and-ai-hub.md`。

## 3. 全量验证结论
- `npm run typecheck --prefix frontend`：通过（0 错误）
- `npm test --prefix frontend`：47 文件 **256/256** 通过
- `npm run build --prefix frontend`：284 模块生产构建通过
- `node --test src/test/js/*.test.mjs`：**171/171** 通过
- `node scripts/arch-coupling-audit.mjs --fail-on-cycle`：通过（0 循环依赖，`WorkbenchBoardCanvas.tsx` 边界通过）
- `.\mvnw.cmd "-Dtest=AuthSecurityFilterTests,OverviewAndMyAgentsTests,ModuleBoundaryTests,SiteEntryTests" test`：**33/33** 通过（0 失败，0 跳过；首次执行曾因后台并发出现 1 次 2s 求解超时，重跑全绿）
- `.\mvnw.cmd package -DskipTests`：打包成功，已重启 `8080` 常驻 Daemon 服务并验活（`/api/v2/health` = `UP`，`/app/` = `200`）
- Playwright 真机视觉检验（`8080`，`1366×768` 与 `1920×1080`）：双分辨率零横向溢出（`scrollWidth === innerWidth`）、零 `pageerror`、双主题与三引擎/行业交互正常，已亲自审阅实拍截图。
- 隔离端口真机验收：
  - `18098` `ui-preview`：**30/30** 全通过（零写请求，零 `pageerror`）；
  - `18096` `--auth` 模式下 `demo / demo123` 登录直达新版 `#/overview` 100% 通过，侧栏仅保留 `CutPlan` 与 `示例沙盒`，正式库存 `data/cutdemo-state.json` SHA-256 零变动（`29A81FE962177CDB830A6AF5440B144BE15729B7B14D98DF2F194F53E06BCF1D`）。
