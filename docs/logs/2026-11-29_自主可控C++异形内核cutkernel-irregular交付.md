# 自主可控 C++20 二维异形内核 `cutkernel-irregular` 第 2 期交付日志

- 日期：2026-11-29
- 分支：`master`

## 一、核心交付与架构变更

1. **自主 C++20 异形几何与排样内核（`native-kernel`）**
   - [irregular_internal.hpp](file:///f:/Github/CurDemoTwo/native-kernel/include/cutkernel/irregular_internal.hpp)：内部 `SCALE = 100.0`（0.01 mm）网格数据结构、`PreparedOri` 精确/代理/碰撞环与凸包缓存结构。
   - [geometry_ops.cpp](file:///f:/Github/CurDemoTwo/native-kernel/src/irregular/geometry_ops.cpp)：实现多边形自愈净化（`sanitizePolygon`，含 256+ 顶点微自交清理解环）、保守外包络代理构建、材料凹区与内孔约束、以及 `SUB = 100` 亚百分毫米高精度交集/包含校验（`overlapAreaExactMm2`、`containsExactPoly`）。
   - [nfp_engine.cpp](file:///f:/Github/CurDemoTwo/native-kernel/src/irregular/nfp_engine.cpp)：实现基于 Clipper2 的外/内轮廓 NFP 与孔洞 IFP 缓存、SAT 凸分解碰撞评分（`satConvexOverlapScore`，`1e-6` 严格零穿透）、精确孔洞包络匹配（`canFitAnyHole`）及小规模回溯网格求解（`exactGridBacktrack`）。
   - [gls_compactor.cpp](file:///f:/Github/CurDemoTwo/native-kernel/src/irregular/gls_compactor.cpp)：实现双方向二分滑移压紧（`compactDirectional`）、Guided Local Search + NFP 逃逸消重（`tryResolveOverlapGls`）、多轮缩长（`glsCompactStrip`）与大邻域重构（`lnsKnapsackRefine`）。
   - [irregular_solver.cpp](file:///f:/Github/CurDemoTwo/native-kernel/src/irregular/irregular_solver.cpp)：实现多策略遗传种子调度（含 `STRIP_COMPACT` 模式 `180°` 同相起手与 `KNAPSACK` 策略隔离）、时间窗分片管理、部分解构建与兜底合法性复核。
   - [test_irregular.cpp](file:///f:/Github/CurDemoTwo/native-kernel/tests/test_irregular.cpp)：覆盖 8 组场景 C++ 单测与性能红线校验。

2. **Java 桥接适配、路由收敛与前端同步**
   - [CutKernelIrregularEngine.java](file:///f:/Github/CurDemoTwo/src/main/java/com/example/cutdemotwo/algorithm/nesting/CutKernelIrregularEngine.java)：实现 `ICutSolverEngine` 与 `StripSearchCapable`，通过 `IsolatedProcessRunner` 驱动 `cutkernel_irregular.exe`，支持 `KNAPSACK` / `STRIP_COMPACT` 双模式、外环内孔重建、窗帘花型与疵点约束转换以及精细化子进程预算扣除。
   - [SolverFactory.java](file:///f:/Github/CurDemoTwo/src/main/java/com/example/cutdemotwo/algorithm/nesting/SolverFactory.java) & [application.properties](file:///f:/Github/CurDemoTwo/src/main/resources/application.properties)：接入 `cutkernel-irregular` 自动路由与配置路径，在 `capabilities()` 能力发现列表中下线收敛 `javairregular` 入口同时保留 `engineMap` 显式兼容。
   - [settingsMeta.tsx](file:///f:/Github/CurDemoTwo/frontend/src/components/settings/settingsMeta.tsx)、[industry-profiles.js](file:///f:/Github/CurDemoTwo/frontend/src/lib/domain/industry-profiles.js)、[nesting-request-adapter.js](file:///f:/Github/CurDemoTwo/frontend/src/lib/domain/nesting-request-adapter.js) 及构建产物 [static/app](file:///f:/Github/CurDemoTwo/src/main/resources/static/app/index.html)：同步前端引擎选项、行业配置及生产静态资源。
   - [CutKernelIrregularEngineTests.java](file:///f:/Github/CurDemoTwo/src/test/java/com/example/cutdemotwo/algorithm/nesting/CutKernelIrregularEngineTests.java) & [NativeSolverFallbackApiTests.java](file:///f:/Github/CurDemoTwo/src/test/java/com/example/cutdemotwo/NativeSolverFallbackApiTests.java)：覆盖协议序列化/逆序列化/内孔重建/窗帘约束单测，并补齐纯 Java 降级接口测试的自主原生内核路径隔离。

3. **跨平台构建、Docker 集成与自动对打基础设施**
   - [build-native-kernel.ps1](file:///f:/Github/CurDemoTwo/scripts/build-native-kernel.ps1) & [Dockerfile](file:///f:/Github/CurDemoTwo/Dockerfile)：支持 Windows MSVC 与 Linux 容器内编译测试 `cutkernel-guillotine` 与 `cutkernel-irregular` 双原生内核及第三方许可证安装。
   - [cutkernel-irregular-compare.mjs](file:///f:/Github/CurDemoTwo/benchmark/cutkernel-irregular-compare.mjs)：自动化端到端 6 组 HTTP 场景对打与 256 顶点含微自交脏环 CLI 烟测裁判脚本。

---

## 二、核心实测结果

### 1. C++ 原生双内核单测（`scripts/build-native-kernel.ps1`）
- `cutkernel_guillotine_tests.exe`：全部通过，退出码 `0`（`scenario4=96.75%`、`synthetic200=99.02%`、`synthetic2000=99.57%`、`distinct500=98.18%`）。
- `cutkernel_irregular_tests.exe`：8/8 通过，退出码 `0`：
  - `contour14`：14/14，82.24%，`1500.00 mm`
  - `contour200`：119/200，94.67%，`4000.00 mm`
  - `contour-holes-16`：16/16，`1610.00 mm`
  - `contour-mixed-40`：40/40，`2060.00 mm`
  - `garment-strip-24`：24/24，84.31%，`2541.22 mm`
  - `contour-dirty-dxf`：12/12，sanitized=12，`1086.00 mm`
  - `hole-nesting`：2/2，`500.00 mm`
  - `constraints-gap-pattern`：4/4，`480.00 mm`

### 2. HTTP 端到端 6 组对打基准（`benchmark/cutkernel-irregular-compare.mjs`，隔离实例 `18396`）

| 用例 | `cutkernel-irregular`（齐套/利用率/版长） | `packingsolver-irregular` | `deepnest` | 判定 |
| --- | --- | ---: | ---: | --- |
| `contour14` | 14/14 · 82.24% · 1500.0mm | 82.24% (1500.0mm) | 82.24% (1600.0mm) | PASS |
| `contour200` | 119/200 · 94.00% · 4000.0mm | 94.67% (4000.0mm) | 82.00% (3940.0mm) | PASS |
| `contour-holes-16` | 16/16 · 43.24% · 1610.0mm | UNSUPPORTED（不支持内孔） | 43.24% (1700.0mm) | PASS |
| `contour-mixed-40` | 40/40 · 66.25% · 2520.0mm | 66.25% (3200.0mm) | 66.25% (2740.0mm) | PASS |
| `garment-strip-24` | 24/24 · 82.33% · 2615.4mm | 84.84% (2538.0mm) | 79.73% (2700.6mm) | PASS |
| `contour-dirty-dxf` | 12/12 · 18.01% · 647.8mm | 18.01% (891.4mm) | 18.01% (740.9mm) | PASS |
| 本地 256 顶点脏环 CLI | 12/12 · sanitizedPartsCount=12 · 2785ms | - | - | PASS |

### 3. Java 回归、JS 测试与架构门禁
- Java 10 个核心测试集（`CutKernelIrregularEngineTests`、`CutKernelGuillotineEngineTests`、`DeepnestSolverEngineTests`、`JavaIrregularSolverEngineTests`、`MarkerOptimizationTests`、`NativeSolverFallbackTests`、`NativeSolverFallbackApiTests`、`Phase3CurtainConstraintsTests`、`NestingApiTests`、`PieceGapTests`）：`Tests run: 84, Failures: 0, Errors: 0, Skipped: 0`。
- `node --test benchmark/*.test.mjs`：27/27 通过（0 失败、0 跳过）。
- `node --test src/test/js/*.test.mjs`：167/167 通过（0 失败、0 跳过）。
- `node scripts/arch-coupling-audit.mjs --fail-on-cycle`：PASS（0 循环依赖、0 超千行源码、`WorkbenchBoardCanvas.tsx` 边界校验 PASS）。
- `node scripts/workflow-closure-audit.mjs --fail`：PASS（违规项：0）。
