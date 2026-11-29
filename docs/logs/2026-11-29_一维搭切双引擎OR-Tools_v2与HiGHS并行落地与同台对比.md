# 2026-11-29 一维搭切双引擎 OR-Tools v2 与 HiGHS 并行落地与同台对比

## 一、双引擎架构与交付清单

本次通过蜂群并行开发并在不改变 `SlittingProblem -> SlittingResult` 对外输入输出契约的前提下，在同一代码库并行落地两套一维分切引擎（默认主引擎 `ortools-1d` 已标注 `@Primary`，`highs-1d` 标注 `@Service` 可按需切换对比）：

### 1. `ortools-1d` v2（零新增外部依赖增强版，commit `af6c9d1`）
仅依赖原有 `ortools-java:9.10.4067`（GLOP/CLP + SCIP），**任意版本裸跑 Ubuntu 服务器可直接运行**：
- **新增（8 个文件）**：
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/pattern/CompactPatternSpace.java`
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/model/SolveDiagnostics.java`
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/mip/FullSpaceL1LowerBoundProver.java`
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/mip/SmallPoolExactCardinalityProver.java`
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/mip/FullSpaceIrL1ColumnSelector.java`
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/mip/OrToolsV2FullSpaceEnhancer.java`
  - `src/main/java/com/example/cutdemotwo/algorithm/slitting/OrToolsSlittingDiagnostics.java`
  - `src/test/java/com/example/cutdemotwo/algorithm/slitting/OrToolsV2SlittingTests.java`
- **修改（6 个文件）**：
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/pattern/CompletePatternEnumerator.java`（补充单列超需求过滤 `a_{ip} <= d_i + overCap_i`）
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/mip/LegacyPatternStage4Mip.java`（零超产双向紧化 + 额外废边背包约束）
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/mip/LegacyOrderPatternSelectionSolver.java`（取消小池 `<= 2,000` 误截断）
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/ALayerSearchCoordinator.java`（全空间三通道自适应调度）
  - `src/main/java/changyang/cut/apsmodule/generator/NewSolver/CuttingSolver.java`（多组诊断汇总与预算反哺）
  - `src/main/java/com/example/cutdemotwo/algorithm/slitting/LinearSlittingSolverEngine.java`（`@Primary` 标注、默认跳过冗余 B 层 LNS、`solveWithDiagnostics`）

### 2. `highs-1d`（理论优先规模自适应新引擎，commit `363442f`）
- **新增（5 个文件）**：
  - `src/main/java/com/example/cutdemotwo/algorithm/slitting/HighsPatternEnumerator.java`
  - `src/main/java/com/example/cutdemotwo/algorithm/slitting/HighsProcessBridge.java`（生产优先调用 `HIGHS_PATH` 原生单文件 `highs` 二进制；开发机无原生二进制时自动桥接本机 `Python + SciPy` 内置 HiGHS；支持超时强杀）
  - `src/main/java/com/example/cutdemotwo/algorithm/slitting/HighsExactSlittingPlanner.java`（L1 精确下界证明 + 通道 A 全空间 `min sum(y)` 证最优 + 通道 B Full-Space IR-L1 稀疏发现与紧凑 MIP + 严格区间无解时自动开启低宽收尾兜底）
  - `src/main/java/com/example/cutdemotwo/algorithm/slitting/HighsSlittingSolverEngine.java`（`@Service` 无 `@Primary`，多宽母卷池与物理刀架硬约束自动安全委托 `ConstrainedSlittingSolver`）
  - `src/test/java/com/example/cutdemotwo/algorithm/slitting/HighsSlittingSolverEngineTests.java`

### 3. 双引擎同台横向打擂测试
- 新增：`src/test/java/com/example/cutdemotwo/algorithm/slitting/SlittingDualEngineComparisonTest.java`

---

## 二、三方横向实测对比（同台打擂实测结果）

| 算例 | 原基线（`33536c6`） | `ortools-1d` v2（零新增依赖） | `highs-1d`（`highs-scipy` 桥接） |
| --- | --- | --- | --- |
| `film (overCap=30)` | 19 车 / over=3 / 92.91% / 3 组 | `19(19)` 车 / over=3 / 92.91% / `3(3)` 组 / `84ms` / **L1+L2** | **`18(18)` 车 / over=0** / 92.56% / `3(3)` 组 / `2386ms` / **L1+L2** |
| `curtain (overCap=30)` | 28 车 / over=2 / 96.43% / 4 组 | `28(28)` 车 / over=2 / 96.43% / `4(4)` 组 / `157ms` / **L1+L2** | `28(28)` 车 / **over=0** / 93.37% / `4(4)` 组 / `2583ms` / **L1+L2** |
| `board (overCap=30)` | 30 车 / over=8 / 97.54% / 3 组 | `30(30)` 车 / over=8 / 97.54% / `3(3)` 组 / `101ms` / **L1+L2** | **`28(28)` 车 / over=0** / 96.72% / `3(3)` 组 / `2500ms` / **L1+L2** |
| `T10-17 (over0, d4)` | 150 车 / 95.00% / 10 组 / 3.9s | `150(150)` 车 / over=0 / 95.00% / **`9(9)` 组** / `18571ms` / **L1+L2 全球最优** | `150(150)` 车 / over=0 / 95.00% / **`9(9)` 组** / **`6946ms`** / **L1+L2 全球最优** |
| `T29-50 (over0, d4)` | 696 车 / 95.20% / 27 组 / 4.8s | `696(696)` 车 / over=0 / 95.20% / **`23` 组** / **`12167ms`** / **L1 已证** | `696(696)` 车 / over=0 / 95.20% / `24(13)` 组 / `26560ms` / **L1 已证** |
| `T29-85 (over0, d4)` | 585 车 / 95.64% / 42 组 / 12.3s | `585(585)` 车 / over=0 / 95.64% / `38` 组 / **`15642ms`** / **L1 已证** | `585(585)` 车 / over=0 / 95.64% / **`34(15)` 组** / `30539ms` / **L1 已证** |
| `T29-85 (over0, d5)` | — | `585(585)` 车 / over=0 / 95.64% / `33` 组 / **`14019ms`** / **L1 已证** | `585(585)` 车 / over=0 / 95.64% / **`32(14)` 组** / `33369ms` / **L1 已证** |

> **建模差异注记**：在 `film`/`curtain`/`board`（`maxWidth` 区间内组合较紧）上，`ortools-1d` 仍沿用严格的 `patternWidth >= minWidthMm` 要求，因此靠少量超产凑齐组合宽；`highs-1d` 遵循 `SlittingValidation` 契约，在严格区间零超产无解时自动放开低宽收尾（`rollWidth` 仍严格落在 `[minWidthMm, maxWidthMm]`），从而在 `film` 上省 1 车、`board` 上省 2 车且三者全部实现 **0 超产**。

---

## 三、面向裸跑未知版本 Ubuntu 生产环境的部署建议

1. **立即可零风险上线 `ortools-1d` v2**：不依赖任何外部二进制或 Python 环境，现有 JAR 直接部署到任何版本的 Ubuntu 即可生效，`T10-17` 已能证出全球最优 9 组、`T29-50` 压至 23 组（比原 27 组 -4 组）、`T29-85` 压至 38 组（d5 为 33 组），且耗时全部保持在 12~19 秒内。
2. **后续接入原生 `highs-1d`**：待确认线上 Ubuntu 具体版本（如 Ubuntu 22.04/24.04 glibc 版本）后，只需将对应或静态编译的单个原生 `highs` 二进制放至服务器并通过 `HIGHS_PATH=/opt/solver/highs` 指定即可启用，无需安装 Python/SciPy，缺二进制时自动安全不启用/回退，绝不影响宿主机已有环境版本。

---

## 四、验证与门禁记录

1. **全量 1D + 双引擎单元测试（10 个测试类）**：执行 **92**、通过 **92**、失败 **0**、跳过 **0**（含 `LinearSlittingSolverEngineTests`、`HighsSlittingSolverEngineTests`、`OrToolsV2SlittingTests`、`SlittingTaskTests`、`SlittingOptimizationTests`、`ModuleBoundaryTests` 等）。
2. **双引擎同台打擂测试（`SlittingDualEngineComparisonTest`）**：执行 **1**、通过 **1**、失败 **0**、跳过 **0**（7 组对比算例全部通过 `SlittingValidation.validateResult`）。
3. **架构耦合与闭环审计**：`node scripts/arch-coupling-audit.mjs --fail-on-cycle` PASS（0 循环依赖、0 超千行源码文件）；`node scripts/workflow-closure-audit.mjs --fail` PASS（0 违规）。
4. **真机 `v2-gate` 质量门禁（`node benchmark/gate.mjs --set v2-gate --auth`）**：**8/8 全部通过**，正式库存 `data/cutdemo-state.json` SHA-256 校验零变动（`85CC0FB69A3B40AA652089503C78496AF2BAFB0C18D0948D9A3B908E57D6A626`）。
