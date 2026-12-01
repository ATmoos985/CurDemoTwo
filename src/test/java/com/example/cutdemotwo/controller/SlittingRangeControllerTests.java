package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.persistence.OptimizationJobStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SlittingRangeControllerTests {
    @TempDir static Path temp;
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("cutdemo.state.path", () -> temp.resolve("inventory.json").toString());
        registry.add("cutdemo.jobs.path", () -> temp.resolve("jobs").toString());
        registry.add("cutdemo.seed-demo-data", () -> false);
    }

    @Value("${local.server.port}") int port;
    @Autowired OptimizationJobStore jobs;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    private HttpResponse<String> probe(int floor) throws Exception {
        String body = """
                {"engineKey":"ortools-1d","floorMinWidthMm":%d,"problem":{
                 "schemaVersion":"1","unit":"mm","motherWidthMm":200,"leftTrimMm":0,"rightTrimMm":0,
                 "minWidthMm":200,"maxWidthMm":200,"widthStepMm":10,"totalOverCap":0,
                 "profile":"QUALITY","timeLimitSeconds":5,
                 "orders":[{"id":"A","widthMm":100,"lengthMm":1000,"quantity":2,"surfaceTreatment":"plain"}]}}
                """.formatted(floor);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v2/slitting/probe-range"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test void exposesRelaxationAndTierWithoutCreatingAnOptimizationJob() throws Exception {
        assertTrue(jobs.load().isEmpty());
        var response = probe(200);
        assertEquals(200, response.statusCode(), response.body());
        var result = json.readTree(response.body());
        assertTrue(result.get("complete").asBoolean());
        assertTrue(result.get("currentMinWidthFeasible").asBoolean());
        assertEquals(200, result.get("zeroOverMinWidthMm").asInt());
        var tier = result.get("recommendations").get(0);
        assertEquals(200, tier.get("minWidthMm").asInt());
        assertEquals(1, tier.get("rollsLowerBound").asInt());
        assertEquals(100, tier.get("estimatedUtilizationPct").asDouble(), 0.001);
        assertTrue(tier.get("zeroOverFeasible").asBoolean());
        assertTrue(tier.get("enumeratedPatterns").asInt() > 0);
        assertTrue(result.get("bottleneckWidths").isArray());
        assertTrue(jobs.load().isEmpty());
    }

    @Test void rejectsMisalignedFloorWithoutCreatingAnOptimizationJob() throws Exception {
        var response = probe(195);
        assertEquals(400, response.statusCode(), response.body());
        assertEquals("INVALID_INPUT", json.readTree(response.body()).get("code").asText());
        assertTrue(jobs.load().isEmpty());
    }
}
