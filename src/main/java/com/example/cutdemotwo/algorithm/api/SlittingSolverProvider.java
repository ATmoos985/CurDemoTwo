package com.example.cutdemotwo.algorithm.api;

import java.nio.file.Path;

/**
 * 一维搭切求解器纯 Java SPI 提供者接口（零 Spring 依赖）。
 * 由 {@code algorithm.slitting} 实现并通过 {@code META-INF/services} 注册，
 * 使上层业务装配层与外部宿主可完全面向 {@code algorithm.api} 构造引擎实例而不依赖具体实现类。
 */
public interface SlittingSolverProvider {

    ISlittingSolverEngine createOrToolsEngine(
            String childXmx,
            String childThreads,
            int maxIdleWorkers,
            long idleTtlSeconds,
            int maxActiveWorkers);

    ISlittingSolverEngine createHighsEngine(Path highsBinaryPath);
}
