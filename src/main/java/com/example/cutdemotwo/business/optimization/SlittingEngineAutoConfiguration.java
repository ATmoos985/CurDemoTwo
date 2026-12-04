package com.example.cutdemotwo.business.optimization;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.api.NestingSolver;
import com.example.cutdemotwo.algorithm.api.SlittingSolverProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import com.example.cutdemotwo.algorithm.api.SlittingRangeProbe;
import java.util.ServiceLoader;

/**
 * 一维搭切求解器 Spring 薄壳装配类。
 * <p>
 * 仅依赖 {@code algorithm.api} 纯 SPI 契约，通过 JDK {@link ServiceLoader} 发现并装配
 * 零 Spring 依赖的 {@code ortools-1d}（主 Bean）与 {@code highs-1d}（可选 Bean），
 * 完整保留主工程 Bean 优先级与 {@code close()} 停机销毁生命周期。
 */
@Configuration
public class SlittingEngineAutoConfiguration {

    private static SlittingSolverProvider loadProvider() {
        return ServiceLoader.load(SlittingSolverProvider.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "未发现 SlittingSolverProvider 实现，请检查 META-INF/services 配置"));
    }

    @Bean(initMethod = "warmUp", destroyMethod = "close")
    public SlittingRangeProbe slittingRangeProbe() {
        return ServiceLoader.load(SlittingRangeProbe.class).findFirst().orElseThrow();
    }

    @Bean(destroyMethod = "close")
    @Primary
    public ISlittingSolverEngine linearSlittingSolverEngine(
            @Value("${cutdemo.slitting.child-xmx:768m}") String childXmx,
            @Value("${cutdemo.slitting.child-threads:auto}") String childThreads,
            @Value("${cutdemo.slitting.max-idle-workers:2}") int maxIdleWorkers,
            @Value("${cutdemo.slitting.idle-ttl-seconds:600}") long idleTtlSeconds,
            @Value("${cutdemo.slitting.max-active-workers:2}") int maxActiveWorkers) {
        return loadProvider().createOrToolsEngine(
                childXmx, childThreads, maxIdleWorkers, idleTtlSeconds, maxActiveWorkers);
    }

    @Bean
    public ApplicationRunner slittingWorkerPrewarmer(
            ISlittingSolverEngine linearSlittingSolverEngine,
            @Autowired(required = false) NestingSolver nestingSolver,
            @Value("${cutdemo.slitting.prewarm:true}") boolean prewarm,
            @Value("${cutkernel.daemon.prewarm:true}") boolean nativePrewarm) {
        return args -> {
            if (prewarm) {
                linearSlittingSolverEngine.warmUpAsync();
            }
            if (nativePrewarm && nestingSolver != null) {
                nestingSolver.warmUpAsync();
            }
        };
    }

    @Bean(destroyMethod = "close")
    public ISlittingSolverEngine highsSlittingSolverEngine() {
        return loadProvider().createHighsEngine(null);
    }
}
