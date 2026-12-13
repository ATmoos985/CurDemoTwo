package com.example.cutdemotwo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.cache.ContextCacheUtils;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证测试运行期关键防 OOM 配置与主配置继承完整性：
 * 1. {@code spring.test.context.cache.maxSize=4} 经由 {@code spring.properties} 真正生效；
 * 2. {@code application.yaml} 关闭测试子进程预热的同时不遮蔽主工程 {@code application.properties}。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TestRuntimeConfigurationTests {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void isolateStateFile(DynamicPropertyRegistry registry) {
        registry.add("cutdemo.state.path", () -> tempDir.resolve("runtime-cfg-state.json").toString());
        registry.add("cutdemo.seed-demo-data", () -> false);
    }

    @Autowired
    Environment env;

    @Test
    void testContextCacheLimitAndNonShadowedMainPropertiesAreActive() {
        assertEquals(4, ContextCacheUtils.retrieveMaxCacheSize(),
                "spring.test.context.cache.maxSize 须通过 spring.properties 生效，不应回退默认值 32");

        // 测试期后台预热默认关闭
        assertFalse(env.getProperty("cutdemo.slitting.prewarm", Boolean.class, true));
        assertFalse(env.getProperty("cutkernel.daemon.prewarm", Boolean.class, true));

        // 主工程 application.properties 中的关键配置完整保留、未被遮蔽
        assertEquals("CutDemoTwo", env.getProperty("spring.application.name"));
        assertFalse(env.getProperty("spring.jackson.deserialization.fail-on-null-for-primitives", Boolean.class, true));
        assertTrue(env.getProperty("server.servlet.encoding.force", Boolean.class, false));
        assertTrue(env.getProperty("server.compression.enabled", Boolean.class, false));
        assertTrue(env.getProperty("management.endpoint.health.probes.enabled", Boolean.class, false));
    }
}
