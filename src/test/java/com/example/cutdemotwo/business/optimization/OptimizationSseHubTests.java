package com.example.cutdemotwo.business.optimization;

import com.example.cutdemotwo.contracts.jobs.OptimizationJob;
import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OptimizationSseHubTests {

    private static StoredOptimizationJob runningJob(String jobId) {
        OptimizationJob job = new OptimizationJob(
                jobId, "2.0", "CLI-1", "hash-1",
                "RUNNING", "SOLVING", "2026-11-29T12:00:00Z", "2026-11-29T12:00:01Z",
                null, 15, null, null, null
        );
        return new StoredOptimizationJob("idem-" + jobId, null, job, null);
    }

    @RestController
    private static final class TestSseController {
        private final OptimizationSseHub hub;
        private final StoredOptimizationJob job;

        TestSseController(OptimizationSseHub hub, StoredOptimizationJob job) {
            this.hub = hub;
            this.job = job;
        }

        @GetMapping("/test-sse/{jobId}")
        SseEmitter stream(@PathVariable String jobId) {
            return hub.subscribe(job, () -> job, () -> 1);
        }
    }

    @Test
    void publishIncumbentPreviewIsNoopWithoutSubscribers() {
        OptimizationSseHub hub = new OptimizationSseHub();
        assertFalse(hub.hasSubscribers());
        assertDoesNotThrow(() -> hub.publishIncumbentPreview("job-none", Map.of(
                "utilizationPct", 81.5,
                "placedCount", 10,
                "usedLengthMm", 1520.0,
                "elapsedMs", 250L
        )));
        assertEquals(0, hub.activeSubscriberCount());
        assertFalse(hub.hasSubscribers());
    }

    @Test
    void publishIncumbentPreviewPushesEventAndDeduplicatesSameFingerprint() throws Exception {
        OptimizationSseHub hub = new OptimizationSseHub();
        StoredOptimizationJob job = runningJob("job-incumbent-1");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestSseController(hub, job)).build();

        MvcResult asyncResult = mvc.perform(get("/test-sse/" + job.job().id()))
                .andExpect(request().asyncStarted())
                .andReturn();

        assertEquals(1, hub.activeSubscriberCount());

        // 1. 首次推送 incumbent
        hub.publishIncumbentPreview(job.job().id(), Map.of(
                "utilizationPct", 82.4,
                "placedCount", 12,
                "usedLengthMm", 1600.0,
                "elapsedMs", 310L
        ));
        // 2. 同指纹重复推送（仅 elapsedMs 变化）必须被去重拦截
        hub.publishIncumbentPreview(job.job().id(), Map.of(
                "utilizationPct", 82.4,
                "placedCount", 12,
                "usedLengthMm", 1600.0,
                "elapsedMs", 520L
        ));
        // 3. 利用率与版长改善后，推送第 2 条 incumbent
        hub.publishIncumbentPreview(job.job().id(), Map.of(
                "utilizationPct", 84.9,
                "placedCount", 14,
                "usedLengthMm", 1540.0,
                "elapsedMs", 780L
        ));

        // 4. 终态结束并拉取完整 SSE 文本流
        StoredOptimizationJob done = job.transition("SUCCEEDED", "STOPPED", null, null, null, System.currentTimeMillis());
        hub.publishJobEvent(done, 1);

        String sseBody = mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        int firstIncumbentIdx = sseBody.indexOf("event:incumbent");
        assertTrue(firstIncumbentIdx >= 0, "应包含 incumbent 事件：" + sseBody);
        int secondIncumbentIdx = sseBody.indexOf("event:incumbent", firstIncumbentIdx + 1);
        assertTrue(secondIncumbentIdx > firstIncumbentIdx, "指标变化后应推送第 2 次 incumbent：" + sseBody);
        assertEquals(-1, sseBody.indexOf("event:incumbent", secondIncumbentIdx + 1),
                "同指纹重复推送应被抑制，实际仅应有 2 次 incumbent：" + sseBody);
        assertTrue(sseBody.contains("\"utilizationPct\":82.4"), sseBody);
        assertTrue(sseBody.contains("\"placedCount\":12"), sseBody);
        assertTrue(sseBody.contains("\"usedLengthMm\":1600.0"), sseBody);
        assertTrue(sseBody.contains("\"elapsedMs\":310"), sseBody);
        assertFalse(sseBody.contains("\"elapsedMs\":520"), "重复指纹帧不应输出：" + sseBody);
        assertTrue(sseBody.contains("\"utilizationPct\":84.9"), sseBody);
        assertTrue(sseBody.contains("event:done"), sseBody);
        assertEquals(0, hub.activeSubscriberCount());
    }

    @Test
    void publishIncumbentPreviewUnregistersBrokenSubscriberWithoutLeak() {
        OptimizationSseHub hub = new OptimizationSseHub();
        StoredOptimizationJob job = runningJob("job-disconnect");
        SseEmitter emitter = hub.subscribe(job, () -> job, () -> 1);
        assertEquals(1, hub.activeSubscriberCount());

        // 模拟客户端连接已提前完成/断开，后续 sendIncumbent 捕获 IllegalStateException 并自动注销
        emitter.complete();
        hub.publishIncumbentPreview(job.job().id(), Map.of(
                "utilizationPct", 86.0,
                "placedCount", 15,
                "usedLengthMm", 1500.0,
                "elapsedMs", 990L
        ));
        assertEquals(0, hub.activeSubscriberCount());
        assertFalse(hub.hasSubscribers());
    }

    @Test
    void publishIncumbentPreviewSupportsConcurrentSendAndTerminalCloseWithoutDeadlock() throws Exception {
        OptimizationSseHub hub = new OptimizationSseHub();
        StoredOptimizationJob running = runningJob("job-concurrent");
        for (int i = 0; i < 4; i++) {
            hub.subscribe(running, () -> running, () -> 1);
        }
        assertEquals(4, hub.activeSubscriberCount());

        var pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < 4; t++) {
                final int threadIdx = t;
                futures.add(pool.submit(() -> {
                    start.await(2, TimeUnit.SECONDS);
                    for (int step = 0; step < 25; step++) {
                        hub.publishIncumbentPreview("job-concurrent", Map.of(
                                "utilizationPct", 70.0 + step * 0.5 + threadIdx * 0.01,
                                "placedCount", 10 + step,
                                "usedLengthMm", 2000.0 - step * 10,
                                "elapsedMs", 100L + step * 20L
                        ));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            StoredOptimizationJob done = running.transition("SUCCEEDED", "STOPPED", null, null, null, System.currentTimeMillis());
            hub.publishJobEvent(done, 1);
            assertEquals(0, hub.activeSubscriberCount());
        } finally {
            pool.shutdownNow();
            hub.closeAll();
        }
    }
}
