# 2026-11-29 自主可控 C++20 二维直刀内核 `cutkernel-guillotine` 交付日志

## 1. 背景与目标
- 围绕“引擎源码完全自主可控、性能持平或反超 `packingsolver`、原生支持业务工艺约束并无缝衔接 Java 业务层”的目标，按**方案 A（第 1 期）**建设 `native-kernel/` 模块并首先交付二维直刀内核 `cutkernel-guillotine`。
- `packingsolver` 保留作为离线基准裁判与降级对照，不直接修改其重型上游源码。

## 2. 变更文件清单

### 2.1 C++20 自主求解内核（`native-kernel/`）
- `native-kernel/CMakeLists.txt`：跨平台 CMake 构建脚本（Windows `/MT` 静态链接、Linux GCC `-O3`、`cutkernel_guillotine` 与 `cutkernel_guillotine_tests`）。
- `native-kernel/third_party/nlohmann/json.hpp`、`LICENSE.MIT`：唯一第三方轻量化单头文件依赖（MIT）。
- `native-kernel/include/cutkernel/protocol.hpp`、`guillotine_solver.hpp`、`guillotine_internal.hpp`：`0.1 mm` 整型坐标系协议（含左右/上下起刀、修齐、刀缝 `kerf`、裁片间距 `pieceGap`、`maxStages`、布边 `minX/maxX`、硬/软瑕疵区分与双轴对花锚点）与内部搜索模型。
- `native-kernel/src/main_guillotine.cpp`、`src/guillotine/{guillotine_solver,branching_scheme,beam_search,cut_extractor}.cpp`：严格一刀到底 3-Stage 阶梯前缘 `BranchingScheme` + 多启发式构造与迭代加宽 `Beam Search`（`1 -> 4096`）+ 精确切割树与零重叠余料提取。
- `native-kernel/tests/test_guillotine.cpp`：C++ 几何/刀路/工艺校验器与 11 组单测及压测套件。

### 2.2 Java 桥接与前端配置
- `src/main/java/com/example/cutdemotwo/algorithm/nesting/CutKernelGuillotineEngine.java`：实现 `ICutSolverEngine`（`engineType = "cutkernel-guillotine"`），负责协议转换、`IsolatedProcessRunner` 隔离执行与后处理映射。
- `src/main/java/com/example/cutdemotwo/algorithm/nesting/SolverFactory.java`：`GUILLOTINE` 模式 `auto` 优先选用已就绪的 `cutkernel-guillotine`（含刀缝/间距/阶数/窗帘约束原生求解）；新增 `"cutkernel-guillotine" -> "javaguillotine"` 降级兜底；`packingsolver` 遇约束时优先路由至就绪的 `cutkernel-guillotine`。
- `src/main/resources/application.properties`：新增 `cutkernel.guillotine.executable.path=${CUTKERNEL_GUILLOTINE_PATH:data/solver/cutkernel_guillotine.exe}`。
- `frontend/src/components/settings/settingsMeta.tsx` 及构建产物 `src/main/resources/static/app/`：补充 `'cutkernel-guillotine': '自主高精度直刀内核 (C++)'` 显示名称。
- `src/test/java/com/example/cutdemotwo/algorithm/nesting/CutKernelGuillotineEngineTests.java`：新增 5 项协议映射、降级与真机可执行单测。

### 2.3 构建流水线与自动对打基准
- `scripts/build-native-kernel.ps1`：Windows 一键自动探测 VS BuildTools / CMake / Ninja、编译运行 C++ 单测并安装 `data/solver/cutkernel_guillotine.exe`。
- `Dockerfile`：新增 `cutkernel` 阶段（`ubuntu:24.04` + `g++ cmake ninja-build`），在镜像构建期运行 `ctest` 并安装至 `/opt/solver/cutkernel_guillotine`。
- `benchmark/cutkernel-compare.mjs`：面向 HTTP 服务的 6 用例同题同预算自动对打裁判脚本。

## 3. 验证与真机对打结果

### 3.1 验证数据汇总
- **C++20 内核单测**（`build-native-kernel.ps1 -Clean`）：11/11 组通过（退出码 `0`）。
- **Java 回归单测**（含真实 `.exe` 已就绪态，共 8 个测试类）：`65/65` 通过，`0` 失败，`0` 跳过（含 `CutKernelGuillotineEngineTests` `5/5`）。
- **前端工程验证**（由 `java-bridge` 于合入前执行）：`typecheck` 0 错、`vitest` `227/227` PASS、`vite build` 通过并同步静态资源。
- **工程门禁与基准单测**：
  - `arch-coupling-audit.mjs --fail-on-cycle`：PASS（0 SCC，0 超千行源码文件）；
  - `workflow-closure-audit.mjs --fail`：PASS（0 违规）；
  - `node --test benchmark/*.test.mjs`：`27/27` PASS。

### 3.2 隔离端口 `18395` 同题真机对打成绩（`cutkernel-compare.mjs`）
| 用例 | 约束 | `cutkernel-guillotine` | `packingsolver` | `javaguillotine` | 相对 `packingsolver` | 结论 |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| `scenario4`（74 件，5s） | 无 | **96.75%** | 96.75% | 87.44% | **+0.00 pp** | PASS |
| `synthetic200`（200 件，5s） | 无 | **98.66%** | 98.65% | 96.45% | **+0.01 pp** | PASS |
| `synthetic2000`（2000 件，8s） | 无 | **99.57%** | 99.33% | 98.20% | **+0.24 pp** | PASS |
| `distinct500`（500 种，8s） | 无 | **98.18%** | 93.01% | 93.52% | **+5.17 pp** | PASS |
| `scenario4-kerf3`（5s） | `kerf=3mm` | **93.67%** | UNSUPPORTED | 84.50% | 原生求解（超 Java +9.17 pp） | PASS |
| `scenario4-curtain`（5s） | 布边 20mm+对花 640mm | **76.50%** | UNSUPPORTED | 76.67% | 原生求解（通过零容忍校验） | PASS |
