package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.api.SlittingSolverProvider;

import java.nio.file.Path;

/**
 * 一维搭切求解器默认纯 Java SPI 实现（通过 {@code META-INF/services} 供上层装配层发现）。
 */
public final class DefaultSlittingSolverProvider implements SlittingSolverProvider {

    @Override
    public ISlittingSolverEngine createOrToolsEngine(
            String childXmx,
            String childThreads,
            int maxIdleWorkers,
            long idleTtlSeconds,
            int maxActiveWorkers) {
        return new LinearSlittingSolverEngine(
                childXmx,
                LinearSlittingSolverEngine.normalizeChildThreads(childThreads),
                maxIdleWorkers,
                idleTtlSeconds,
                maxActiveWorkers);
    }

    @Override
    public ISlittingSolverEngine createHighsEngine(Path highsBinaryPath) {
        return highsBinaryPath == null
                ? SlittingSolverFacade.createHighsEngine()
                : SlittingSolverFacade.createHighsEngine(highsBinaryPath);
    }
}
