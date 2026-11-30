# 2026-11-30 修复原生 HiGHS 的 MIP 选项传参与 MPS 整数边界并支持本地自动探测

- **日期**：2026-11-30
- **分支**：`master`（基线 `611ccfd`）
- **本机验证环境**：macOS arm64 + Homebrew HiGHS `1.16.0`（`/opt/homebrew/bin/highs` 软链至 `data/solver/highs`）

## 一、问题根因

1. **`highs-1d` 未就绪原因**：`HighsProcessBridge` 原先仅默认探测 `/opt/solver/highs`（及系统属性 `cutdemo.slitting.highs-path` / 环境变量 `HIGHS_PATH`），并回退探测带 `numpy` + `scipy` 的 Python；本机既无上述路径下的 `highs` 二进制，系统 `/usr/bin/python3` 也未安装 `scipy`。
2. **原生 `highs` 二进制无法解 MIP 的两处真实 Bug**：
   - `HighsProcessBridge.buildNativeCommand` 对 `isMip=true` 直接传入命令行参数 `--mip_rel_gap=0.0`，但 HiGHS CLI（1.16.0 CLI11 解析器）不支持该命令行参数，导致所有 MIP 调用报 `The following argument was not expected: --mip_rel_gap=0.0` 并无解回退。
   - `HighsProcessBridge.writeMps` 在 `BOUNDS` 节对 `Double.POSITIVE_INFINITY` 上界的一般整数变量未写出 `PL BND`，导致 HiGHS MPS 解析器按标准默认值将其锁死为 `[0, 1]` 二进制变量（`0/1 binary`），所有需要刀组重复 `>= 2` 次的整数模型瞬间 `Infeasible`。

## 二、最小改动文件

- `src/main/java/com/example/cutdemotwo/algorithm/slitting/HighsProcessBridge.java`（996 行 `< 1000`）：
  - 新增 `buildNativeCommand(..., Path optionsFile)` 与 `writeNativeOptionsFile(dir, mip, nodeLimit)`，通过 `--options_file` 统一传入 `mip_rel_gap = 0.0`（及 `mip_max_nodes`）；保留原 5 参签名转发以兼容现有调用方，无解文件时输出 `highs.log` 尾部诊断。
  - 修复 `writeMps`：对 `isInt && !Double.isFinite(hi)` 显式写入 `PL BND`。
  - 增强 `resolveNativeBinary()`：显式路径失效时不穿透回退；未传显式路径时按序探测系统属性、环境变量、`/opt/solver/highs`、`data/solver/highs`、`data/solver/highs.exe`、`/opt/homebrew/bin/highs`、`/usr/local/bin/highs` 并统一规范为绝对路径。
- `src/test/java/com/example/cutdemotwo/algorithm/slitting/HighsSlittingSolverEngineTests.java`：
  - 更新 `--options_file` 命令行断言、补充无上界整数 `PL BND` 写出断言与显式路径不穿透/无 SciPy 环境自适应降级断言；保留全部基准质量红线不变。

## 三、测试与门禁实测

- 架构耦合审计（`node scripts/arch-coupling-audit.mjs --fail-on-cycle`）：**PASS**（0 循环依赖，`HighsProcessBridge.java` 996 行 `< 1000`）。
- 专项测试（`./mvnw -B test -Dtest=HighsSlittingSolverEngineTests,SlittingSequenceGroupTests`）：
  - 发现 **10** / 实际执行 **10** / 成功 **9** / 失败 **1** / 跳过 **0**
  - `SlittingSequenceGroupTests` **3/3 PASS**（全部走 `backend=highs-native`）。
  - `HighsSlittingSolverEngineTests` **6/7 PASS**：`smallScenariosAndMultiGroupOrderConservation`（`film` 54ms、`curtain` 78ms、`board` 49ms、`multiGroup` 51ms 均以 `highs-native` 证出 L1+L2 最优）、`t1017`、`unifiedSinglePassOvercap`、`nativeBinaryResolutionCommandParsingMpsAndGracefulDegradation`、`physicalConstraints`、`springContextCoexistence` 全过；仅 `largeScaleChannelBBenchmarkAndDeterminism` 中 `T29-50(d4)` 在独立子进程冷启动模式下收敛为 `cars=696 (LB=696, L1=true), util=95.20%, over=0, pats=27`（未达原 SciPy 温热通道 `<= 25` 组门禁）。
