package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;

import java.nio.file.Path;

/**
 * 一维搭切求解器纯 Java 显式门面（零 Spring、零 Jakarta、零 Jackson 3 依赖）。
 * <p>
 * 面向需要直接嵌入生产服务的独立纯 Java SDK 调用入口，提供三种接入模式：
 * <ul>
 *   <li>{@link #solveInProcess(SlittingProblem)}：同进程直算（零子进程开销、零 JSON IPC），适合自带隔离机制的 Worker；</li>
 *   <li>{@link #createIsolatedOrToolsEngine(String, int, int, long, int)}：带温热子进程池、内存围栏与硬超时强杀的 OR-Tools v2 引擎；</li>
 *   <li>{@link #createHighsEngine(Path)}：面向裸跑 Ubuntu 的原生 {@code highs} 二进制引擎（Free MPS 通道，零 Python 依赖）。</li>
 * </ul>
 *
 * <h3>生产运行环境要求</h3>
 * <ul>
 *   <li><b>JDK/JRE 版本</b>：要求 <b>JDK 17+</b>（契约层使用 {@code record} 与 switch 表达式）；</li>
 *   <li><b>裸跑 Ubuntu 兼容性</b>：{@code ortools-1d} 依赖 {@code ortools-linux-x86-64:9.10.4067} 原生库，
 *       要求目标机 <b>{@code glibc >= 2.31}</b>（约 Ubuntu 20.04+）及 {@code libstdc++6}；
 *       若目标机 glibc 偏旧，建议配合静态编译原生 {@code /opt/solver/highs} 二进制使用 {@link #createHighsEngine(Path)}。</li>
 * </ul>
 */
public final class SlittingSolverFacade {

    private SlittingSolverFacade() {}

    /**
     * 同进程直接执行 OR-Tools 1D v2 求解并返回包含最优性证明诊断的完整结果。
     * <p>
     * 零子进程、零 JSON 序列化、零 Spring 依赖；内部仍严格执行输入与输出独立验真。
     */
    public static OrToolsSlittingDiagnostics.DetailedResult solveInProcess(SlittingProblem problem) {
        return LinearSlittingSolverEngine.solveKernelWithDiagnostics(problem);
    }

    /**
     * 创建默认配置的温热子进程隔离 OR-Tools 1D v2 求解引擎（支持硬超时强杀与 {@code -Xmx} 内存围栏）。
     * 长驻服务应作为单例复用并在停机时调用 {@link LinearSlittingSolverEngine#close()}。
     */
    public static LinearSlittingSolverEngine createIsolatedOrToolsEngine() {
        return new LinearSlittingSolverEngine();
    }

    /**
     * 创建自定义资源围栏的温热子进程隔离 OR-Tools 1D v2 求解引擎。
     */
    public static LinearSlittingSolverEngine createIsolatedOrToolsEngine(
            String childXmx,
            int childThreads,
            int maxIdleWorkers,
            long idleTtlSeconds,
            int maxActiveWorkers) {
        return new LinearSlittingSolverEngine(childXmx, childThreads, maxIdleWorkers, idleTtlSeconds, maxActiveWorkers);
    }

    /**
     * 创建默认探测路径（系统属性 / {@code HIGHS_PATH} / {@code /opt/solver/highs} / 本机 SciPy）的 HiGHS 一维求解引擎。
     */
    public static HighsSlittingSolverEngine createHighsEngine() {
        return new HighsSlittingSolverEngine();
    }

    /**
     * 创建显式指定原生 {@code highs} 二进制路径的 HiGHS 一维求解引擎（适合裸跑 Ubuntu，零 Python 依赖）。
     */
    public static HighsSlittingSolverEngine createHighsEngine(Path highsBinaryPath) {
        return new HighsSlittingSolverEngine(highsBinaryPath);
    }

    /** 按全站统一口径校验一维搭切输入契约，非法时抛出 {@link SlittingValidation.ValidationException}。 */
    public static void validateProblem(SlittingProblem problem) {
        SlittingValidation.validateProblem(problem);
    }

    /** 按全站统一口径对求解结果执行独立几何、物理约束、履约与批量规整验真。 */
    public static void validateResult(SlittingProblem problem, SlittingResult result) {
        SlittingValidation.validateResult(problem, result);
    }

    /** 返回标准 SPI 视图的默认 OR-Tools 引擎，便于统一通过 {@link ISlittingSolverEngine} 调用。 */
    public static ISlittingSolverEngine defaultEngine() {
        return createIsolatedOrToolsEngine();
    }
}
