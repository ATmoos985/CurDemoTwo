# 2026-11-30 异形自研内核 0°/180° 单调性与中小床互补压紧修复日志

## 问题背景

用户反馈在 `DXF-1226` 服装 16 件样片（8 种版片各 2 件，门幅 `1780 mm`，`stagnationMs = 1800 ms`，`constraintPack = garment`）上，开启 `180°` 旋转（`PS_ROT` / `cutkernel-irregular`）实测长度 `1,807.6 mm`（利用率 `79.64%`）反而劣于锁定 `0°` 单向（`PS_FIXED` / `cutkernel-irregular`）的 `1,795.3 mm`（利用率 `80.18%`）。

## 根因定位

1. **纯 `0°` 种子缺失**：当 `{0°, 180°}` 开启且处于 Strip 模式时，`gaEngineLoop`（`irregular_solver.cpp`）与 `buildStrategyOrder`（`strip_tiling.cpp`）仅使用贪心旋转或强制 `0°/180°` 交替，未构造纯 `0°` 确定性初始种子。
2. **并行精炼搜索稀释与早停**：`2^N` 朝向组合稀释了局部搜索迭代预算，在 `1800 ms` 停滞早停下尚未收敛到 `{0°}` 基线即提前退出，且并行线程缺少独立的纯 `0°` 单调基线联动线程。
3. **周期块拉链预通道门槛过高**：`buildPeriodicStripSeeds` 硬编码 `totalRequested >= 28`，导致 `16~27` 件具备成套重复倍数的中小床（如 `8 × 2 = 16` 件）完全跳过头尾 `180°` 对偶拉链装填。
4. **顶部多件联动翻转下拉不足**：`nfpSlideDownPass` 仅在单件自身 `maxY` 严格下降时接受换向，未能捕获“翻转顶部支撑件并让上方相邻件共同下滑”的协同缩长。

## 变更文件

- `native-kernel/include/cutkernel/irregular_internal.hpp`
- `native-kernel/src/irregular/strip_tiling.cpp`
- `native-kernel/src/irregular/strip_compactor.cpp`
- `native-kernel/src/irregular/irregular_solver.cpp`
- `native-kernel/tests/test_irregular.cpp`
- `docs/logs/2026-11-30_irregular-180-monotonicity-fix.md`

## 核心改动

1. **`strip_tiling.cpp`**：
   - 在 `buildStrategyOrder` 新增 `strat = 19/20/21` 三套全 `0°` 确定性排序策略（按面积、0° 高、0° 宽降序）。
   - 将 `buildPeriodicStripSeeds` 的 `totalRequested` 下限从 `28` 下调至 `16`（仍要求 `mult >= 2` 与 `subN >= 8`），为 `16~27` 件收敛设置子块时间上限，并补充 `(flip=true, MAX_CONTACT_LOCAL)` 对偶拉链组合。
2. **`irregular_internal.hpp` / `strip_compactor.cpp`**：
   - 新增 `orientFlipCompactionPass`：针对最高位候选件尝试备选角度翻转（并支持连带抬起并重排其正上方相邻件），经方向压紧与 `nfpSlideDownPass` 后仅在 `usedLength64` 严格缩短且通过 `validateSolutionExact` 时提交。
   - 在 `glsCompactStrip` 初始抛光阶段接入 `orientFlipCompactionPass`。
3. **`irregular_solver.cpp`**：
   - 在 Strip 模式下检测多角度且全件支持 `0°` 时，向 GA 初始种群注入 5 个纯 `0°` 种子；放开 `usePeriodicPre` 下限至 `16` 件并调优中小床预分配预算。
   - 在并行精炼阶段增派第二条 `stripOrderIls` 线程，并将末尾线程设为纯 `0°` 单调子空间求精线程（短时间片受父上下文停滞与截止时间控制，提炼出 `zBest` 后映射回完整上下文并执行 `orientFlipCompactionPass` 向上推入 `sharedBest`）。
   - 主求解收尾阶段前再执行一次快速 `orientFlipCompactionPass` 抛光。
4. **`tests/test_irregular.cpp`**：
   - 新增 `testGarment16Rot180Monotonicity()` 回归测试，校验 `1780 mm` 16 件服装样片在 `{0°, 180°}` 下的排版长度不劣于 `{0°}`。

## 验证与实测结果

1. **C++ 原生内核构建与全量 4 套测试（`scripts/build-native-kernel.ps1`，退出码 0）**：
   - `cutkernel_guillotine_tests.exe`：全部通过（退出码 0）
   - `cutkernel_multibin_tests.exe`：全部通过（退出码 0）
   - `cutkernel_irregular_tests.exe`：全部通过（退出码 0），其中 `[garment-16-rot180-mono]` `fixed0 = 1584.4 mm (78.15%)` 对比 `rot0180 = 1558.8 mm (79.43%)`；`garment-strip-24` `84.56%`、`garment-120-strip` `86.70%` 无回退
   - `cutkernel_multibin_irregular_tests.exe`：全部通过（退出码 0）
2. **架构耦合审计与 Java 测试**：
   - `node scripts/arch-coupling-audit.mjs --fail-on-cycle`：通过（0 循环依赖）
   - `.\mvnw.cmd -B test -Dcutdemo.requireNativeSolvers=true -Dtest=CutKernelIrregularEngineTests,ModuleBoundaryTests`：运行 28 项（`9 + 19`），失败 0，错误 0，跳过 0
   - `.\mvnw.cmd -B clean package -DskipTests`：编译打包成功（`BUILD SUCCESS`）
3. **8080 后台服务重启与 `DXF-1226` 实时 HTTP 复测（`/api/health` = UP，5 项本地内核就绪均为 `true`）**：
   - `1780 mm` `PS_FIXED` (`0°`)：`1803.4 mm` (`79.82%`, `2505 ms`)
   - `1780 mm` `PS_ROT` (`0°/180°`)：**`1750.1 mm` (`82.25%`, `2625 ms`, `180:8,0:8`)** —— 较修复前 `1807.6 mm` 缩短 **`57.5 mm`**，较 `PS_FIXED` 缩短 **`53.3 mm`**（`+2.43%` 利用率）
   - `1650 mm` `PS_FIXED` (`0°`)：`1938.8 mm` (`80.10%`, `2503 ms`)（较此前 `2017.0 mm` 缩短 `78.2 mm`）
   - `1650 mm` `PS_ROT` (`0°/180°`)：**`1859.0 mm` (`83.54%`, `2696 ms`, `180:8,0:8`)** —— 较 `1899.6 mm` 进一步缩短 `40.6 mm`，较 `PS_FIXED` 缩短 **`79.8 mm`**（`+3.44%` 利用率）
   - `1780 mm` `DN`（单阶段 `CONTOUR`/`SHEET`）：`DN_FIXED = 1880.9 mm (76.53%)` vs `DN_GA = 1843.6 mm (78.08%)`
