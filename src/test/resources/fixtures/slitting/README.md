# 分切工业基准快照

`baseline-3a85419.properties` 保存完整 `SlittingInternalJson.writeResult` 输出的 SHA-256。
参考源码固定为 `3a85419a2fabfeb8a5fd0c7bf26414717bfbeadc`，不是待测版本。

## 2026-12-14 核查结果

原来的 8 项快照采集于 Windows x64，1D2.0 使用 SciPy HiGHS。
测试曾不区分运行环境，在 macOS ARM64、原生 HiGHS 上仍直接比较这组快照，导致 7 项失败。

本次将参考提交源码导出到独立临时目录，以同一套 Java 依赖编译；使用当前测试的相同输入，
分别调用参考版本和当前版本的两个引擎，保存完整 JSON 后逐字节比较。
8 项旧、新结果全部相同；其中恰好 7 项与 Windows 快照不同。
因此已复现的是基线环境不匹配，不是近期求解器修改造成的结果回归。

| 输入订单数 | 引擎 | 参考版本与当前版本 | 与原 Windows 哈希 | 卷数 | 利用率 |
| --- | --- | --- | --- | --- | --- |
| 27 | ortools-1d | 逐字节相同 | 相同 | 80 | 94.16% |
| 53 | ortools-1d | 逐字节相同 | 不同 | 169 | 95.26% |
| 86 | ortools-1d | 逐字节相同 | 不同 | 462 | 95.19% |
| 110 | ortools-1d | 逐字节相同 | 不同 | 788 | 95.56% |
| 27 | highs-1d | 逐字节相同 | 不同 | 80 | 94.16% |
| 53 | highs-1d | 逐字节相同 | 不同 | 169 | 95.26% |
| 86 | highs-1d | 逐字节相同 | 不同 | 462 | 95.19% |
| 110 | highs-1d | 逐字节相同 | 不同 | 788 | 95.56% |

采集环境：macOS ARM64，Oracle JDK 17.0.18，OR-Tools 9.10.4067，
原生 HiGHS 1.16.0（`f3f113d`）。只替换 JSON 中的 HiGHS 后端名称也不能匹配旧哈希；
差异不局限于后端名称字段。Windows 原始 JSON 未留存，不能进一步断言具体哪一个底层数值决策造成差异。

## 选择与门禁

- 原来的 8 项哈希保持不变，其他平台继续使用原来的严格比较。
- macOS ARM64 使用 `macos-aarch64.<实际 engineVersion>.<订单数>.<引擎>` 对应的单个快照。
- 实际后端或版本没有对应快照时明确失败，不跳过测试、不回退到其他平台，也不根据实际哈希挑选期望值。
- 卷数、利用率（容差仍为 0.005）、零超产、需求满足、结果校验和重复求解逐字节一致性断言全部保留。
- 这些 macOS 快照不能作为其他平台、SciPy 后端或不同求解器版本的验收证据。

## 复现与扩展

先通过 `git archive 3a85419a2fabfeb8a5fd0c7bf26414717bfbeadc` 将参考源码导出到独立目录，
独立编译，确保运行时 classpath 优先使用参考版本的生产类，不能误用当前 `target/classes`。
输入构造与 `SlittingRangeProbeAndSoftFloorTests.industrialBaselines` 保持一致：
27、53、110 单使用 `OrToolsLargeScalePerfTests` 的相应订单方法，86 单使用 `t9-est188-86.csv`。

分别用 `LinearSlittingSolverEngine`、`HighsSlittingSolverEngine` 求解，通过
`SlittingValidation.validateResult` 后保存 `SlittingInternalJson.writeResult` 原始字节并计算 SHA-256。
参考结果和当前结果都应独立保存，再逐字节对照；不能直接把失败日志里的实际哈希写成新基线。
如存在差异，应先定位字段及业务影响。扩展环境时记录 OS、架构、JDK、底层求解器版本和实际后端。

针对本门禁的回归命令：

```sh
./mvnw -B -Dtest=SlittingRangeProbeAndSoftFloorTests,SlittingBaselineSelectionTests test
```
