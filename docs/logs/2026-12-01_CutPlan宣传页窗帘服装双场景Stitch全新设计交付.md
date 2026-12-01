# CutPlan `#/overview` 窗帘与服装双场景 Stitch 全新设计交付（2026-12-01）

## 1. 背景与设计参谋说明

- **设计目标**：响应用户“重新设计宣传网页、先聚焦服装与窗帘双场景对标、提升视觉设计感”的需求，彻底替换原 `#/overview` 页面并删除旧版品牌页组件。
- **Stitch 新建项目与出稿资产**：
  - 项目：`projects/4161981935215879339`（`CutPlan Textile Brand 2026-12`）
  - 设计系统：`assets/14910022820185182069`（`CutPlan Textile Atelier` — 暖亚麻纸底 `#F7F3EA` + 深墨 `#1C1A18` + 茜草红 `#9B2C2C` + 深靛 `#1F3A5F`，衬线标题配无衬线正文与工程等宽标注，零卡片墙、零 KPI 表格、零玻璃拟态）
  - 生成屏幕：主稿 `7ce373ad274f42fcbf02c8c5be729c4a`、变体 A `8ac70a97791e4535818225c181bba512`、变体 B `4db2e0489b3d4841ba781a94336206d2`
  - **最终选型**：选用变体 B（`screen-2`，`4db2e0489b3d4841ba781a94336206d2`）为视觉基线，在首屏即同台展示“成衣多码嵌套”与“窗帘宽幅避疵分切”全景演练台，并针对 `.app-magpie` 外壳（`1366×768` 下主内容区 `1158×728`）收束首屏高度与去掉重复顶栏。
- **Claude Code 设计参谋降级说明**：尝试调用本机 `claude -p` 只读设计参谋，因网络代理拦截返回 `API Error: Connection refused (ECONNREFUSED)` 未能参与，按预定降级策略直接依托 Stitch 设计系统与多轮视觉复审子代理推进。
- **现状对比基线说明**：重做前在 `8080` 端口采集的 before 截图对应当时运行中的旧版打包产物（展示旧版总览大屏），并非代码库此前中间版本的品牌页快照。

## 2. 核心文件变更清单

- **删除旧版品牌页组件与闲置图片（共 13 个文件）**：
  - 删除 `frontend/src/pages/overview/` 下 `BrandChapterNav.tsx`、`BrandHeroStage.tsx`、`BrandMotionStages.tsx`、`CurtainSlitting.tsx`、`MaterialStory.tsx`、`ProductionEditions.tsx`、`cutplanBrandData.ts`、`materialStoryScene.ts`、`processIllustrations.ts`、`processMaterials.ts`
  - 删除 `frontend/src/assets/` 下未再引用的 `cutplan-curtain.webp`、`cutplan-linen.webp`、`cutplan-textile.webp`
- **新增与重写双场景页面（全部 `< 850` 行，零循环依赖，零第三方求解器术语，零 `backdrop-filter`）**：
  - `frontend/src/pages/overview/useBrandMotion.ts`：迁出 `useBrandMotion` 并新增 `useInViewport` 视口外暂停 Hook
  - `frontend/src/pages/overview/brandContent.ts`：纯文案与真实业务能力边界配置（不宣称未实现的对条对格或花距循环）
  - `frontend/src/pages/overview/BrandCanvas.tsx`：通用高分屏 DPR 适配与视口暂停 Canvas 宿主（`prefers-reduced-motion` 下绘制完整静态终态）
  - `frontend/src/pages/overview/scenes/{scenePalette,garmentScene,curtainScene,labScene}.ts`：弧线衣片与剪口（Notch）、窗帘 20 mm 疵点安全环与贯通切割线、四项交互工艺实验室 Canvas 绘制函数
  - `frontend/src/pages/overview/{HeroSection,ScenarioBench,CapabilityLab,WorkflowRibbon,CutPlanBrandShowcase}.tsx`：双视角全景 Hero、服装/窗帘痛点→解法对标与多门幅切换、无框顶部细线四维防呆实验室、四步横向时间线工作流及收尾 CTA
  - `frontend/src/styles/theme-brand-showcase.css` 与 `frontend/src/styles/theme-brand-keyframes.css`：浅/暗双主题编辑式排版样式
- **测试与校验文档同步**：
  - `frontend/src/pages/__tests__/overviewDashboard.test.ts`
  - `src/test/browser/overview-motion-checks.cjs`
  - `.agents/skills/verify-cutdemotwo/features/overview-and-ai-hub.md`

## 3. 多轮视觉复审与全量验证结果

- **视觉复审（子代理对照 Stitch 稿实拍核验）**：
  - 第 1 轮精修后指出窗帘疵点标签裁切、部分补缝衣片对比度偏低及 `1366` 宽度孤字折行；第 2 轮逐项修复后，浅色全段落与暗色中下段均由子代理确认**视觉过关**。
- **自动化验证与打包**：
  - `npm run typecheck --prefix frontend`：通过（0 错误）
  - `npm test --prefix frontend`：**47 文件 / 258 用例全部通过**（0 失败、0 跳过）
  - `npm run build --prefix frontend`：通过（293 模块构建产出至 `src/main/resources/static/app/`）
  - `node --test src/test/js/*.test.mjs`：**171 / 171 通过**（0 失败、0 跳过）
  - `node scripts/arch-coupling-audit.mjs --fail-on-cycle`：通过（0 循环依赖，`WorkbenchBoardCanvas.tsx` 边界通过）
  - `.\mvnw.cmd package -DskipTests`：`BUILD SUCCESS`
  - 隔离端口 `18098` `verify-ctl.mjs` `ui-preview`：**33 / 33 全部通过**（零写请求、零 `pageerror`）
  - 隔离端口 `18096` `--auth` 下 `demo / demo123` 登录验收：直达 `#/overview`，页内业务路由仅 `#/showcase`，零错误
  - 正式库存状态 `data/cutdemo-state.json` SHA-256 零变动：`f1d2ed560d228ffeec6fef7b69de3eaf02a4035a82396b6c656e071f1a55b01d`
  - 人工视觉体验与现场操作细节：`USER_TEST_PENDING`
