package com.example.cutdemotwo.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证静态资源分层缓存策略：
 * <ul>
 *   <li>{@code /app/index.html} 与 {@code /api-v2/openapi.json} 返回 {@code no-cache} + {@code must-revalidate}；</li>
 *   <li>{@code /app/assets/*} 哈希产物返回 {@code max-age=31536000} + {@code immutable}。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StaticResourceCacheTests {
    private static final Pattern ASSET_SCRIPT_PATTERN = Pattern.compile("(/app/assets/[^\"'\\s>]+\\.js)");

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("cutdemo.state.path", () -> temp.resolve("inventory.json").toString());
        registry.add("cutdemo.seed-demo-data", () -> false);
    }

    @Value("${local.server.port}")
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    @Test
    void indexHtmlAndOpenApiUseNoCacheWhileHashedAssetsAreImmutable() throws Exception {
        var indexRes = get("/app/index.html");
        assertEquals(200, indexRes.statusCode());
        String indexCacheControl = indexRes.headers().firstValue("cache-control").orElse("");
        assertTrue(indexCacheControl.contains("no-cache"), "index.html 应声明 no-cache，实际: " + indexCacheControl);
        assertTrue(indexCacheControl.contains("must-revalidate"), "index.html 应声明 must-revalidate，实际: " + indexCacheControl);

        Matcher matcher = ASSET_SCRIPT_PATTERN.matcher(indexRes.body());
        assertTrue(matcher.find(), "index.html 应引用 /app/assets/*.js 哈希产物");
        String assetPath = matcher.group(1);

        var assetRes = get(assetPath);
        assertEquals(200, assetRes.statusCode());
        String assetCacheControl = assetRes.headers().firstValue("cache-control").orElse("");
        assertTrue(assetCacheControl.contains("max-age=31536000"), "哈希静态资源应声明 1 年 max-age，实际: " + assetCacheControl);
        assertTrue(assetCacheControl.contains("immutable"), "哈希静态资源应声明 immutable，实际: " + assetCacheControl);

        var openApiRes = get("/api-v2/openapi.json");
        assertEquals(200, openApiRes.statusCode());
        String openApiCacheControl = openApiRes.headers().firstValue("cache-control").orElse("");
        assertTrue(openApiCacheControl.contains("no-cache"), "openapi.json 应声明 no-cache，实际: " + openApiCacheControl);
    }
}
