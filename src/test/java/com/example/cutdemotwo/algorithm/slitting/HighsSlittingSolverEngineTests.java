package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.business.optimization.SlittingEngineAutoConfiguration;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HiGHS 规模自适应一维搭切引擎（{@code highs-1d}）完整功能、最优性证明、大规模基准与确定性测试套件。
 */
class HighsSlittingSolverEngineTests {

    @Test
    void smallScenariosAndMultiGroupOrderConservation() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            assertEquals("highs-1d", engine.getEngineType());
            assertTrue(engine.isAvailable(), "本机应具备原生 HiGHS 或 Python+SciPy HiGHS 环境");

            List<Map.Entry<String, SlittingProblem>> smallCases = List.of(
                    Map.entry("film", new SlittingProblem(
                            "1", "mm", 4600, 100, 100, 4200, 4400, 10, 30, "QUALITY",
                            List.of(
                                    order("客户甲", 1250, 6_000_000L, 18, "单面处理"),
                                    order("客户乙", 1520, 6_000_000L, 14, "单面处理"),
                                    order("客户丙", 1630, 6_000_000L, 10, "单面处理"),
                                    order("客户丁", 1380, 6_000_000L, 12, "单面处理")
                            ), 30)),
                    Map.entry("curtain", new SlittingProblem(
                            "1", "mm", 2800, 20, 20, 2660, 2760, 10, 30, "QUALITY",
                            List.of(
                                    order("A 户型", 900, 50_000L, 20, "涂层"),
                                    order("B 户型", 1200, 50_000L, 16, "涂层"),
                                    order("C 户型", 1500, 50_000L, 12, "涂层"),
                                    order("D 户型", 600, 50_000L, 30, "涂层")
                            ), 30)),
                    Map.entry("board", new SlittingProblem(
                            "1", "mm", 1220, 5, 5, 1180, 1210, 5, 30, "QUALITY",
                            List.of(
                                    order("抽屉侧条", 280, 2440L, 30, "三聚氰胺"),
                                    order("隔板条", 420, 2440L, 20, "三聚氰胺"),
                                    order("门框条", 560, 2440L, 14, "三聚氰胺"),
                                    order("踢脚条", 350, 2440L, 24, "三聚氰胺")
                            ), 30))
            );

            System.out.println("\n=== HiGHS Small Scenarios ===");
            for (var entry : smallCases) {
                var outcome = engine.solveWithDiagnostics(entry.getValue());
                SlittingResult res = outcome.result();
                var diag = outcome.diagnostics();
                assertValidContract(entry.getValue(), res);
                assertEquals(0, res.totalOverproduced(), entry.getKey() + " 应优先零超产");
                assertTrue(diag.l1RollsOptimalProven(), entry.getKey() + " 应证出 L1 车数最优");
                assertTrue(diag.l2PatternsOptimalProven(), entry.getKey() + " 小算例通道 A 应证出 L2 组数最优");
                printSummary(entry.getKey(), res, diag);
            }

            // 多长度 + 多表面处理自动分组与订单守恒测试
            SlittingProblem multiGroup = new SlittingProblem(
                    "1", "mm", 2800, 20, 20, 2660, 2760, 10, 0, "QUALITY",
                    List.of(
                            order("G1-A", 900, 50_000L, 6, "涂层"),
                            order("G1-B", 900, 50_000L, 6, "涂层"),
                            order("G2-A", 1200, 60_000L, 4, "涂层"),
                            order("G2-B", 1500, 60_000L, 4, "涂层"),
                            order("G3-A", 1350, 50_000L, 8, "素色")
                    ), 30);
            var mgOutcome = engine.solveWithDiagnostics(multiGroup);
            assertValidContract(multiGroup, mgOutcome.result());
            assertEquals(0, mgOutcome.result().totalOverproduced());
            assertTrue(mgOutcome.diagnostics().l1RollsOptimalProven());
            assertTrue(mgOutcome.diagnostics().l2PatternsOptimalProven());
            assertEquals(5, mgOutcome.result().fulfillment().size());
            for (var f : mgOutcome.result().fulfillment()) {
                assertEquals(f.requested(), f.produced());
                assertEquals(0, f.missing());
            }
        }
    }

    @Test
    void t1017ProvesGlobalAbsoluteOptimality150Rolls9Patterns() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            SlittingProblem problem = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                    SlittingQualityBenchmarkTest.t1017Orders(), 60);

            var run1 = engine.solveWithDiagnostics(problem);
            var run2 = engine.solveWithDiagnostics(problem);
            SlittingResult res = run1.result();
            var diag = run1.diagnostics();

            assertValidContract(problem, res);
            int cars = totalCars(res);
            int pats = res.patterns().size();
            printSummary("T10-17", res, diag);

            assertEquals(150, cars, "T10-17 必须求得全球最优 150 车");
            assertEquals(0, res.totalOverproduced(), "T10-17 必须零超产");
            assertEquals("HS_SPR_V4", diag.channel());
            assertEquals(150, diag.rollsLowerBound());
            assertTrue(diag.l1RollsOptimalProven(), "T10-17 必须证出 L1 车数全局最优");
            var sg = res.sequenceGroupSummary();
            assertNotNull(sg);
            assertTrue(sg.totalSequenceGroups() <= 13, "T10-17 序号组应 <= 13，实际=" + sg.totalSequenceGroups());
            assertTrue(sg.oddCarGroups() <= 2, "T10-17 奇数车序号组应 <= 2，实际=" + sg.oddCarGroups());
            assertEquals(0, sg.oneCarGroups(), "T10-17 不应产生 1 车序号组");
            assertEquals(0, sg.smallCarGroups(), "T10-17 不应产生 <4 车碎组");
            assertEquals(res, run2.result(), "T10-17 连续两次求解必须 100% 确定一致");
        }
    }

    @Test
    void largeScaleChannelBBenchmarkAndDeterminism() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            System.out.println("\n=== HiGHS Channel B Large-Scale Benchmark ===");

            // 1. T29-50 (maxD=4): 目标 696 车 / <= 25 组（力争 24 组）
            SlittingProblem p50 = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                    SlittingQualityBenchmarkTest.t2950Orders(), 60,
                    null, null, null, 4, null, null, null, null, null, null);
            var r50a = engine.solveWithDiagnostics(p50);
            var r50b = engine.solveWithDiagnostics(p50);
            assertValidContract(p50, r50a.result());
            printSummary("T29-50(d4)", r50a.result(), r50a.diagnostics());
            assertEquals(696, totalCars(r50a.result()), "T29-50 必须达到 696 车");
            assertEquals(0, r50a.result().totalOverproduced());
            assertTrue(r50a.diagnostics().l1RollsOptimalProven(), "T29-50 必须证出 L1=696 全局最优");
            assertTrue(r50a.result().patterns().size() <= 25,
                    "T29-50 组数应 <= 25，实际=" + r50a.result().patterns().size());
            assertEquals(r50a.result(), r50b.result(), "T29-50 连续两次求解必须 100% 确定一致");

            // 2. T29-85 (maxD=4): 目标 585 车 / <= 36 组（力争 35 组）
            SlittingProblem p85d4 = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                    SlittingQualityBenchmarkTest.t2985Orders(), 60,
                    null, null, null, 4, null, null, null, null, null, null);
            var r85d4a = engine.solveWithDiagnostics(p85d4);
            var r85d4b = engine.solveWithDiagnostics(p85d4);
            assertValidContract(p85d4, r85d4a.result());
            printSummary("T29-85(d4)", r85d4a.result(), r85d4a.diagnostics());
            assertEquals(585, totalCars(r85d4a.result()), "T29-85(d4) 必须达到 585 车");
            assertEquals(0, r85d4a.result().totalOverproduced());
            assertTrue(r85d4a.diagnostics().l1RollsOptimalProven(), "T29-85(d4) 必须证出 L1=585 全局最优");
            assertTrue(r85d4a.result().patterns().size() <= 36,
                    "T29-85(d4) 组数应 <= 36，实际=" + r85d4a.result().patterns().size());
            assertEquals(r85d4a.result(), r85d4b.result(), "T29-85(d4) 连续两次求解必须 100% 确定一致");

            // 3. T29-85 (maxD=5): 目标 585 车 / <= 33 组（力争 32 组）
            SlittingProblem p85d5 = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 0, "QUALITY",
                    SlittingQualityBenchmarkTest.t2985Orders(), 60,
                    null, null, null, 5, null, null, null, null, null, null);
            var r85d5a = engine.solveWithDiagnostics(p85d5);
            var r85d5b = engine.solveWithDiagnostics(p85d5);
            assertValidContract(p85d5, r85d5a.result());
            printSummary("T29-85(d5)", r85d5a.result(), r85d5a.diagnostics());
            assertEquals(585, totalCars(r85d5a.result()), "T29-85(d5) 必须达到 585 车");
            assertEquals(0, r85d5a.result().totalOverproduced());
            assertTrue(r85d5a.diagnostics().l1RollsOptimalProven(), "T29-85(d5) 必须证出 L1=585 全局最优");
            assertTrue(r85d5a.result().patterns().size() <= 33,
                    "T29-85(d5) 组数应 <= 33，实际=" + r85d5a.result().patterns().size());
            assertEquals(r85d5a.result(), r85d5b.result(), "T29-85(d5) 连续两次求解必须 100% 确定一致");
        }
    }

    @Test
    void nativeBinaryResolutionCommandParsingMpsAndGracefulDegradation(@TempDir Path tempDir) throws Exception {
        // 1. 探测优先级与无效路径降级
        Path missing = tempDir.resolve("does-not-exist-highs");
        assertTrue(HighsProcessBridge.resolveNativeBinary(
                missing.toString(), missing.toString(), missing.toString(), missing).isEmpty());

        // 不可用配置（无原生二进制且禁用 Python）-> isAvailable() == false
        try (HighsProcessBridge unavailableBridge = new HighsProcessBridge(missing.toString(), null, false);
             HighsSlittingSolverEngine unavailableEngine = new HighsSlittingSolverEngine(unavailableBridge);
             HighsProcessBridge fallbackBridge = new HighsProcessBridge(missing.toString(), null, true)) {
            assertFalse(unavailableBridge.isAvailable());
            assertEquals(HighsProcessBridge.Backend.UNAVAILABLE, unavailableBridge.detectBackend());
            assertFalse(unavailableEngine.isAvailable());
            SlittingProblem simple = new SlittingProblem(
                    "1", "mm", 1200, 10, 10, 1000, 1180, 10, 0, "FAST",
                    List.of(order("O1", 500, 3000L, 2, "素色"), order("O2", 600, 3000L, 2, "素色")), 10);
            assertThrows(IllegalStateException.class, () -> unavailableEngine.solve(simple));

            // 显式指定了不存在的原生路径时不得穿透回退到默认路径，无 Python+SciPy 时应优雅降级为 UNAVAILABLE
            assertTrue(unavailableBridge.resolveNativeBinary().isEmpty());
            assertTrue(fallbackBridge.resolveNativeBinary().isEmpty());
            boolean hasSciPy = fallbackBridge.resolvePythonExecutable().isPresent();
            if (hasSciPy) {
                assertEquals(HighsProcessBridge.Backend.SCIPY_HIGHS, fallbackBridge.detectBackend());
                assertTrue(fallbackBridge.isAvailable());
            } else {
                assertEquals(HighsProcessBridge.Backend.UNAVAILABLE, fallbackBridge.detectBackend());
                assertFalse(fallbackBridge.isAvailable());
            }
        }

        // 2. 原生命令行参数构造校验（MIP 选项通过 --options_file 传递，不直接传非法 CLI 参数）
        Path fakeBin = tempDir.resolve("highs");
        Files.writeString(fakeBin, "#!/bin/sh\n", StandardCharsets.UTF_8);
        Path mps = tempDir.resolve("test.mps");
        Path sol = tempDir.resolve("test.sol");
        Path optFile = tempDir.resolve("highs.opt");
        List<String> mipCmd = HighsProcessBridge.buildNativeCommand(fakeBin, mps, sol, 12.5, optFile);
        assertEquals(fakeBin.toString(), mipCmd.get(0));
        assertTrue(mipCmd.contains("--time_limit"));
        assertTrue(mipCmd.contains("12.500"));
        assertTrue(mipCmd.contains("--random_seed=0"));
        assertTrue(mipCmd.contains("--threads=1"));
        assertTrue(mipCmd.contains("--options_file"));
        assertTrue(mipCmd.contains(optFile.toString()));
        assertFalse(mipCmd.contains("--mip_rel_gap=0.0"));
        assertTrue(mipCmd.contains("--solution_file"));

        List<String> lpCmd = HighsProcessBridge.buildNativeCommand(fakeBin, mps, sol, 3.0, false);
        assertFalse(lpCmd.contains("--options_file"));
        assertFalse(lpCmd.contains("--mip_rel_gap=0.0"));

        // 3. 标准 MPS 写出与 HiGHS .sol 解文件解析验证
        HighsProcessBridge.MpsModel model = new HighsProcessBridge.MpsModel(
                "UNIT", 2, 2,
                new double[]{0.0, 1.0},
                new double[]{0.0, 0.0},
                new double[]{10.0, 1.0},
                new boolean[]{true, true},
                new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.EQ, HighsProcessBridge.MpsSense.LE},
                new double[]{4.0, 0.0},
                new int[]{0, 2, 3},
                new int[]{0, 1, 1},
                new double[]{2.0, 1.0, -10.0},
                true
        );
        HighsProcessBridge.writeMps(mps, model);
        String mpsText = Files.readString(mps, StandardCharsets.UTF_8);
        assertTrue(mpsText.contains("ROWS"));
        assertTrue(mpsText.contains("INTORG"));
        assertTrue(mpsText.contains("INTEND"));
        assertTrue(mpsText.contains("BV BND       X1"));
        assertTrue(mpsText.contains("ENDATA"));

        Path unboundedIntMps = tempDir.resolve("unbounded-int.mps");
        HighsProcessBridge.writeMps(unboundedIntMps, new HighsProcessBridge.MpsModel(
                "UNBOUNDED_INT", 1, 1,
                new double[]{1.0},
                new double[]{0.0},
                new double[]{Double.POSITIVE_INFINITY},
                new boolean[]{true},
                new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                new double[]{2.0},
                new int[]{0, 1},
                new int[]{0},
                new double[]{1.0},
                true
        ));
        String unboundedIntText = Files.readString(unboundedIntMps, StandardCharsets.UTF_8);
        assertTrue(unboundedIntText.contains("PL BND       X0"), "无有限上界的一般整数变量必须显式写出 PL 界");

        String optimalSol = """
                Model status
                Optimal

                # Primal solution values
                Feasible
                Objective 9
                # Columns 2
                X0 2
                X1 1
                # Rows 2
                R0 4
                """;
        var parsedOpt = HighsProcessBridge.parseHighsSolution(optimalSol, 2);
        assertTrue(parsedOpt.optimal());
        assertTrue(parsedOpt.feasible());
        assertEquals("OPTIMAL", parsedOpt.status());
        assertEquals(9.0, parsedOpt.objective(), 1e-9);
        assertEquals(2.0, parsedOpt.values()[0], 1e-9);
        assertEquals(1.0, parsedOpt.values()[1], 1e-9);

        String infeasibleSol = """
                Model status
                Infeasible
                # Primal solution values
                None
                """;
        var parsedInf = HighsProcessBridge.parseHighsSolution(infeasibleSol, 2);
        assertFalse(parsedInf.feasible());
        assertEquals("INFEASIBLE", parsedInf.status());
    }

    @Test
    void physicalConstraintsAndEnumeratorLimitsStaySafe() {
        // 1. 枚举器需求过滤 a_{ip} <= d_i 与截断上限保护
        var ep = HighsPatternEnumerator.enumerate(
                new int[]{500, 600}, new int[]{1, 2}, 1000, 1200, 10, 4, 0, false, 100, 0L);
        for (int p = 0; p < ep.patternCount(); p++) {
            for (int e = ep.colPtr()[p]; e < ep.colPtr()[p + 1]; e++) {
                int wIdx = ep.rowIdx()[e];
                assertTrue(ep.rowVal()[e] <= ep.demands()[wIdx], "单列切条数必须 <= 对应需求");
            }
        }
        var trunc = HighsPatternEnumerator.enumerate(
                new int[]{200, 210, 220, 230, 240}, new int[]{50, 50, 50, 50, 50},
                1000, 2000, 10, 5, 0, false, 5, 0L);
        assertTrue(trunc.truncated());
        assertEquals(5, trunc.patternCount());

        // 2. 物理刀架硬约束安全回退兜底并通过 SlittingValidation
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            SlittingProblem constrained = new SlittingProblem(
                    "1", "mm", 1220, 5, 5, 1180, 1210, 5, 10, "FAST",
                    List.of(order("A", 300, 2000L, 4, "素色"), order("B", 450, 2000L, 4, "素色")),
                    20,
                    null, null, null, null, null, null, null, null, null, null,
                    4, 200, null, null, 2, null);
            var outcome = engine.solveWithDiagnostics(constrained);
            assertValidContract(constrained, outcome.result());
            assertEquals("FALLBACK_CONSTRAINED", outcome.diagnostics().channel());
        }
    }

    @Test
    void unifiedSinglePassOvercapHandlesChannelAAndChannelBAndReusesWarmWorker() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            // 1. 通道 A 统一单遍自动超产测试（严格区间 [4200,4400] 内每车必切 3 卷，总需求 10 卷不可被 3 整除 -> 必超产 2 卷）
            var strictChannelA = HighsPatternEnumerator.enumerate(
                    new int[]{1400, 1420, 1440}, new int[]{4, 3, 3},
                    4200, 4400, 10, 4, 0, false, 2000, 0L);
            assertTrue(strictChannelA.patternCount() > 0 && strictChannelA.patternCount() <= 2000);
            HighsProcessBridge warmBridge = new HighsProcessBridge();
            try {
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
                var respA = HighsExactSlittingPlanner.solveGroup(
                        strictChannelA, 4400, 10, "QUALITY", warmBridge,
                        warmBridge.detectBackend(), deadline);
                assertEquals("OPTIMAL", respA.status());
                assertEquals("CHANNEL_A_OVERCAP", respA.channel());
                assertEquals(2, respA.totalOverproduced(), "策略 A 通道 A 应自动用最小必需超产 2 卷一步直出");
                assertEquals(4, respA.totalRolls());
                assertTrue(respA.l2PatternsOptimalProven());
            } finally {
                warmBridge.close();
            }

            // 2. 通道 B 中大单端到端统一单遍自动超产（45 个宽幅 [1400..1488] 步长 2，每车严格 3 切且 >2000 列，总需求 91 卷 -> 必超产 2 卷）
            List<SlittingProblem.Order> chBOrders = new java.util.ArrayList<>();
            for (int i = 0; i < 45; i++) {
                int w = 1400 + i * 2;
                int qty = (i == 0) ? 3 : 2;
                chBOrders.add(order("OV-" + i, w, 1_350_000L, qty, "不电晕/不涂布"));
            }
            SlittingProblem overCapChannelB = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 5, 10, "QUALITY", chBOrders, 60);
            var outB1 = engine.solveWithDiagnostics(overCapChannelB);
            var outB2 = engine.solveWithDiagnostics(overCapChannelB);
            assertValidContract(overCapChannelB, outB1.result());
            assertEquals("CHANNEL_B_OVERCAP", outB1.diagnostics().channel());
            assertEquals(2, outB1.result().totalOverproduced(), "通道 B 必须一步直出最小超产 2 卷");
            assertEquals(31, totalCars(outB1.result()));
            assertEquals(outB1.result(), outB2.result(), "温热 Worker 连续调用必须 100% 确定性一致");

            // 3. 验证温热 Worker 复用效果：第二次求解小单无需进程冷启动，耗时应远低于 1 秒
            SlittingProblem smallFilm = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 30, "QUALITY",
                    List.of(
                            order("甲", 1250, 6_000_000L, 18, "单面处理"),
                            order("乙", 1520, 6_000_000L, 14, "单面处理"),
                            order("丙", 1630, 6_000_000L, 10, "单面处理"),
                            order("丁", 1380, 6_000_000L, 12, "单面处理")
                    ), 30);
            long tWarm = System.nanoTime();
            var warmOutcome = engine.solveWithDiagnostics(smallFilm);
            long warmMs = (System.nanoTime() - tWarm) / 1_000_000L;
            assertValidContract(smallFilm, warmOutcome.result());
            assertEquals(18, totalCars(warmOutcome.result()));
            assertEquals(0, warmOutcome.result().totalOverproduced());
            assertTrue(warmMs < 1_000L, "温热复用后小单求解应 < 1000ms，实际=" + warmMs + "ms");
            System.out.printf(Locale.ROOT,
                    "Warm HiGHS small-film: %dms | ChannelB-overcap: ch=%s, cars=%d, over=%d, pats=%d, ms=%d%n",
                    warmMs, outB1.diagnostics().channel(), totalCars(outB1.result()),
                    outB1.result().totalOverproduced(), outB1.result().patterns().size(),
                    outB1.diagnostics().elapsedMs());
        }
    }

    @Test
    void springContextCoexistenceWithoutPrimaryConflict() {
        assertNull(HighsSlittingSolverEngine.class.getAnnotation(Service.class),
                "HighsSlittingSolverEngine 须保持零 Spring 注解，由独立配置类装配");
        assertNull(HighsSlittingSolverEngine.class.getAnnotation(Primary.class),
                "HighsSlittingSolverEngine 不得标注 @Primary，避免与默认引擎产生注入歧义");
        assertNull(LinearSlittingSolverEngine.class.getAnnotation(Service.class),
                "LinearSlittingSolverEngine 须保持零 Spring 注解，由独立配置类装配");
        assertNull(LinearSlittingSolverEngine.class.getAnnotation(Primary.class),
                "LinearSlittingSolverEngine 须保持零 Spring 注解，由独立配置类标注 @Primary");

        try (var ctx = new AnnotationConfigApplicationContext(SlittingEngineAutoConfiguration.class)) {
            ISlittingSolverEngine primary = ctx.getBean(ISlittingSolverEngine.class);
            assertEquals("ortools-1d", primary.getEngineType());
            Map<String, ISlittingSolverEngine> all = ctx.getBeansOfType(ISlittingSolverEngine.class);
            assertEquals(2, all.size());
            assertTrue(all.values().stream().anyMatch(e -> "highs-1d".equals(e.getEngineType())));
            assertTrue(all.values().stream().anyMatch(e -> "ortools-1d".equals(e.getEngineType())));
        }

        // 纯 Java 显式门面 SlittingSolverFacade 进程内直算冒烟验证
        SlittingProblem smoke = new SlittingProblem(
                "1", "mm", 1360, 20, 20, 1200, 1320, 10, 0, "FAST",
                List.of(order("S1", 430, 6_000_000L, 6, "素色"), order("S2", 440, 6_000_000L, 6, "素色")),
                15);
        SlittingSolverFacade.validateProblem(smoke);
        var inProc = SlittingSolverFacade.solveInProcess(smoke);
        SlittingSolverFacade.validateResult(smoke, inProc.result());
        assertEquals("ortools-1d", inProc.result().engine());
        assertEquals("FEASIBLE", inProc.result().status());
    }

    @Test
    void fastPreviewNeverFalseOverproducesAndRunsConcurrentlyWithQuality() throws Exception {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            // 先用微小算例预热温热 Worker，排除进程冷启动后检验真实 FAST 墙钟时间与双并发互不阻塞
            SlittingProblem warmup = new SlittingProblem(
                    "1", "mm", 1200, 10, 10, 1000, 1180, 10, 0, "FAST",
                    List.of(order("W1", 500, 3000L, 2, "素色"), order("W2", 600, 3000L, 2, "素色")), 10);
            assertValidContract(warmup, engine.solveWithDiagnostics(warmup).result());

            // 1. T29-85(d4) 与 T29-85(d5) 在 overCap=50、短预算(6s/10s) 下 FAST 必须稳出 585 车 / 0 超产且确定性一致
            for (int maxD : new int[]{4, 5}) {
                for (int tl : new int[]{6, 10}) {
                    SlittingProblem fastProb = new SlittingProblem(
                            "1", "mm", 4600, 100, 100, 4200, 4400, 10, 50, "FAST",
                            SlittingQualityBenchmarkTest.t2985Orders(), tl,
                            null, null, null, maxD, null, null, null, null, null, null);
                    var f1 = engine.solveWithDiagnostics(fastProb);
                    var f2 = engine.solveWithDiagnostics(fastProb);
                    assertValidContract(fastProb, f1.result());
                    assertEquals(585, totalCars(f1.result()),
                            "T29-85(d" + maxD + ", tl=" + tl + "s) FAST 必须达到理论最优 585 车");
                    assertEquals(0, f1.result().totalOverproduced(),
                            "T29-85(d" + maxD + ", tl=" + tl + "s) FAST 绝不可误报超产");
                    assertEquals(f1.result(), f2.result(), "FAST 连续两次求解必须确定性一致");
                }
            }

            // 2. 真实必超产算例（45 个宽幅总需求 91 卷必超 2 卷）下 FAST 必须同样精准报出最少超产 2 卷、31 车
            List<SlittingProblem.Order> mustOverOrders = new java.util.ArrayList<>();
            for (int i = 0; i < 45; i++) {
                int w = 1400 + i * 2;
                int qty = (i == 0) ? 3 : 2;
                mustOverOrders.add(order("FAST-OV-" + i, w, 1_350_000L, qty, "不电晕/不涂布"));
            }
            SlittingProblem mustOverFast = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 5, 10, "FAST", mustOverOrders, 10);
            var mustOut = engine.solveWithDiagnostics(mustOverFast);
            assertValidContract(mustOverFast, mustOut.result());
            assertEquals(2, mustOut.result().totalOverproduced(), "真实必超产算例 FAST 应精准报出最少超产 2 卷");
            assertEquals(31, totalCars(mustOut.result()));

            // 3. 双档并发（QUALITY 180s 先发，随后并发 FAST 10s）：验证双 Worker 并发池互不阻塞，FAST 不超时且 0 超产
            SlittingProblem qualProb = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 50, "QUALITY",
                    SlittingQualityBenchmarkTest.t2985Orders(), 180,
                    null, null, null, 4, null, null, null, null, null, null);
            SlittingProblem fastProb = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 50, "FAST",
                    SlittingQualityBenchmarkTest.t2985Orders(), 10,
                    null, null, null, 4, null, null, null, null, null, null);

            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                var qFuture = pool.submit(() -> engine.solveWithDiagnostics(qualProb));
                Thread.sleep(200L);
                long fStart = System.nanoTime();
                var fFuture = pool.submit(() -> engine.solveWithDiagnostics(fastProb));
                var fastRes = fFuture.get(15, java.util.concurrent.TimeUnit.SECONDS);
                long fastElapsedMs = (System.nanoTime() - fStart) / 1_000_000L;
                var qualRes = qFuture.get(120, java.util.concurrent.TimeUnit.SECONDS);

                assertValidContract(fastProb, fastRes.result());
                assertValidContract(qualProb, qualRes.result());
                assertEquals(585, totalCars(fastRes.result()));
                assertEquals(0, fastRes.result().totalOverproduced(), "并发双档下 FAST 不得误报超产");
                assertEquals(585, totalCars(qualRes.result()));
                assertEquals(0, qualRes.result().totalOverproduced());
                assertTrue(fastElapsedMs < 10_000L,
                        "双并发池应避免 QUALITY 阻塞 FAST，FAST 实际耗时=" + fastElapsedMs + "ms");
                assertNotNull(qualRes.result().sequenceGroupSummary());
                assertNotNull(fastRes.result().sequenceGroupSummary());
                assertTrue(qualRes.result().sequenceGroupSummary().totalSequenceGroups()
                                <= fastRes.result().sequenceGroupSummary().totalSequenceGroups(),
                        "QUALITY 序号组数应优于或等于 FAST");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void largeScaleFastProfileNativeCompletesWithoutTimeout() {
        try (HighsSlittingSolverEngine engine = new HighsSlittingSolverEngine()) {
            assertTrue(engine.isAvailable());
            SlittingProblem problem = new SlittingProblem(
                    "1", "mm", 4600, 100, 100, 4200, 4400, 10, 30, "FAST",
                    SlittingQualityBenchmarkTest.t2985Orders(), 20);
            var outcome = engine.solveWithDiagnostics(problem);
            SlittingResult res = outcome.result();
            var diag = outcome.diagnostics();
            assertValidContract(problem, res);
            assertFalse(res.patterns().isEmpty());
            assertTrue(res.totalOverproduced() <= 30, "超产应控制在 totalOverCap=30 以内，实际=" + res.totalOverproduced());
            if ("highs-native".equals(engine.detectedBackend())) {
                assertEquals("highs-native", diag.backend(), "原生 HiGHS 应直接通过通道 B 完成 FAST 大规模求解，不应超时或降级");
            }
            printSummary("T29-85-FAST", res, diag);
        }
    }

    private static SlittingProblem.Order order(String id, int widthMm, long lengthMm, int qty, String surface) {
        return new SlittingProblem.Order(id, widthMm, lengthMm, qty, surface);
    }

    private static int totalCars(SlittingResult r) {
        return r.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
    }

    private static void assertValidContract(SlittingProblem problem, SlittingResult result) {
        assertNotNull(result);
        assertEquals("highs-1d", result.engine());
        assertEquals("FEASIBLE", result.status());
        assertFalse(result.optimalityProven(), "对外 SlittingResult 契约保持 optimalityProven=false");
        assertDoesNotThrow(() -> SlittingValidation.validateResult(problem, result));
        assertTrue(result.fulfillment().stream().allMatch(f -> f.missing() == 0), "不得存在欠产");
    }

    private static void printSummary(String name, SlittingResult r, HighsSlittingSolverEngine.Diagnostics d) {
        int cars = totalCars(r);
        double util = r.motherAreaMm2() > 0 ? (100.0 * r.pieceAreaMm2() / r.motherAreaMm2()) : 0.0;
        System.out.printf(Locale.ROOT,
                "%-12s | backend=%-11s | ch=%-9s | cars=%3d (LB=%3d, L1=%-5s) | pats=%2d (LB=%2d, L2=%-5s) | util=%6.2f%% | over=%d | ms=%5d%n",
                name, d.backend(), d.channel(), cars, d.rollsLowerBound(), d.l1RollsOptimalProven(),
                r.patterns().size(), d.patternsLowerBound(), d.l2PatternsOptimalProven(),
                util, r.totalOverproduced(), d.elapsedMs());
    }
}
