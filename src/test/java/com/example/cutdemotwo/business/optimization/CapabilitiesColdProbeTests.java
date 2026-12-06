package com.example.cutdemotwo.business.optimization;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.JavaGuillotineSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.persistence.FileOptimizationJobStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code /api/v2/capabilities} 冷探针响应性及非阻塞边界验证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CapabilitiesColdProbeTests {

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("cutdemo.state.path", () -> temp.resolve("cap-inventory.json").toString());
        r.add("cutdemo.seed-demo-data", () -> false);
        r.add("cutdemo.slitting.prewarm", () -> false);
        r.add("cutkernel.daemon.prewarm", () -> false);
    }

    @Value("${local.server.port}")
    int port;

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void capabilitiesEndpointReturnsCleanlyWhenPrewarmDisabled() throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v2/capabilities"))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        long t0 = System.nanoTime();
        HttpResponse<String> coldResp = http.send(req, HttpResponse.BodyHandlers.ofString());
        long coldMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertEquals(200, coldResp.statusCode(), coldResp.body());
        var body = json.readTree(coldResp.body());
        assertEquals("2.0", body.get("schemaVersion").asText());
        assertTrue(body.has("slittingEngines") && body.get("slittingEngines").isArray());
        assertTrue(body.has("engines") && body.get("engines").isArray());

        long t1 = System.nanoTime();
        HttpResponse<String> warmResp = http.send(req, HttpResponse.BodyHandlers.ofString());
        long warmMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1);

        assertEquals(200, warmResp.statusCode());
        assertEquals(coldResp.body(), warmResp.body());
        assertTrue(warmMs < 500L, "热态 /api/v2/capabilities 应快速返回，实际=" + warmMs + "ms (coldMs=" + coldMs + ")");
    }

    @Test
    void capabilitiesMustNotBlockCallerThreadOnSlowColdEngineProbe() throws Exception {
        CountDownLatch releaseColdProbe = new CountDownLatch(1);
        ISlittingSolverEngine blockingColdEngine = new ISlittingSolverEngine() {
            @Override public String getEngineType() { return "highs-1d"; }
            @Override public boolean isAvailable() {
                try {
                    // 模拟冷 Python/SciPy 探针耗时（若 capabilities() 同步调用 isAvailable() 将直接阻塞）
                    releaseColdProbe.await(1500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return false;
            }
            @Override public SlittingResult solve(SlittingProblem problem) {
                throw new UnsupportedOperationException();
            }
        };
        ISlittingSolverEngine primaryEngine = new ISlittingSolverEngine() {
            @Override public String getEngineType() { return "ortools-1d"; }
            @Override public boolean isAvailable() { return true; }
            @Override public SlittingResult solve(SlittingProblem problem) {
                throw new UnsupportedOperationException();
            }
        };

        var solvers = new SolverFactory(List.of(new CrossCutSolverService(), new JavaGuillotineSolverEngine()));
        var store = new FileOptimizationJobStore(temp.resolve("cap-jobs"));
        try (var service = new OptimizationService(
                solvers, primaryEngine, store, 1, 8, 16, 168L, "768m", 1, List.of(primaryEngine, blockingColdEngine))) {
            long start = System.nanoTime();
            Map<String, Object> caps = service.capabilities();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertNotNull(caps.get("slittingEngines"));
            // 此处观测真实阻塞时间：若未异步化/缓存，elapsedMs 将 >= 1400ms
            assertTrue(elapsedMs < 500L,
                    "OptimizationService.capabilities() 在冷引擎探针阻塞时同步阻塞了调用线程 " + elapsedMs + "ms");
        } finally {
            releaseColdProbe.countDown();
        }
    }
}
