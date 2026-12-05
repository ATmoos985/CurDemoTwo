package com.example.cutdemotwo;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.config.FileSecurityCredentialStore;
import com.example.cutdemotwo.config.InMemorySecurityCredentialStore;
import com.example.cutdemotwo.config.SecurityCredentialStore;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.controller.AuthController;
import com.example.cutdemotwo.controller.TenantContextBridgeFilter;
import com.example.cutdemotwo.persistence.OptimizationTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 1 SaaS 多租户身份认证、自助注册、邀请加入、工作区切换与刷新令牌轮转（含重放全量吊销）集成测试。
 * 同时覆盖 JDBC（H2 MySQL 模式 + Flyway V20）、File 持久化重启重载与 InMemory 三套凭据后端。
 */
@Tag("mysql-integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MultiTenantAuthAndInviteTests {
    private static final String TEST_SECRET = "phase1-saas-multi-tenant-auth-secret-2026";
    private static final Pattern TENANT_SLUG_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,62}$");
    private static final DriverManagerDataSource DB = OptimizationTestDatabase.create();

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(DB).cleanDisabled(true).load().migrate();
        registry.add("cutdemo.storage", () -> "mysql");
        registry.add("cutdemo.database.url", DB::getUrl);
        registry.add("cutdemo.database.username", DB::getUsername);
        registry.add("cutdemo.database.password", DB::getPassword);
        registry.add("cutdemo.state.path", () -> temp.resolve("mt-auth-state.json").toString());
        registry.add("cutdemo.seed-demo-data", () -> false);
        registry.add("cutdemo.auth.enabled", () -> true);
        registry.add("cutdemo.auth.secret", () -> TEST_SECRET);
        registry.add("cutdemo.auth.token-ttl-hours", () -> 4);
        registry.add("cutdemo.auth.refresh-token-ttl-days", () -> 14);
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    SecurityCredentialStore credentialStore;

    @Autowired
    AuthService authService;

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @AfterEach
    void tearDownContext() {
        AuthContext.clear();
        TenantContext.clear();
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceSeconds(long seconds) {
            this.current = this.current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    private HttpResponse<String> send(String method, String path, Object body, String token, String cookieHeader) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (cookieHeader != null) {
            builder.header("Cookie", cookieHeader);
        }
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void jdbcSelfRegisterRefreshRotationReplayInvitesAndWorkspaceSwitchingWorkEndToEnd() throws Exception {
        // 1. 存量 default 租户与种子用户 100% 向后兼容
        var plannerLoginRes = send("POST", "/api/v2/auth/login",
                Map.of("username", "planner", "password", "planner123"), null, null);
        assertEquals(200, plannerLoginRes.statusCode(), plannerLoginRes.body());
        JsonNode plannerLogin = json.readTree(plannerLoginRes.body());
        assertEquals("default", plannerLogin.get("tenantId").asString());
        assertEquals("默认工作区", plannerLogin.get("tenantName").asString());
        assertFalse(plannerLogin.get("refreshToken").asString().isBlank());
        assertTrue(plannerLogin.get("tenants").isArray() && plannerLogin.get("tenants").size() >= 1);
        List<String> loginCookies = plannerLoginRes.headers().allValues("Set-Cookie");
        assertTrue(loginCookies.stream().anyMatch(c ->
                c.contains(AuthController.REFRESH_COOKIE_NAME + "=")
                        && c.contains("HttpOnly")
                        && c.contains("SameSite=Lax")
                        && c.contains("Path=/api/v2/auth")), "登录必须下发 HttpOnly 刷新令牌 Cookie: " + loginCookies);

        String plannerToken = plannerLogin.get("token").asString();
        var meRes = send("GET", "/api/v2/auth/me", null, plannerToken, null);
        assertEquals(200, meRes.statusCode());
        JsonNode meJson = json.readTree(meRes.body());
        assertEquals("default", meJson.get("tenantId").asString());
        assertEquals("默认工作区", meJson.get("tenantName").asString());
        assertEquals(1, meJson.get("tenants").size());

        var currentDefaultRes = send("GET", "/api/v2/tenants/current", null, plannerToken, null);
        assertEquals(200, currentDefaultRes.statusCode(), currentDefaultRes.body());
        assertEquals("default", json.readTree(currentDefaultRes.body()).get("id").asString());
        assertTrue(json.readTree(currentDefaultRes.body()).get("memberCount").asInt() >= 6);

        // 2. 自助注册新企业工作区 + 参数校验(400) + 重名拦截(409)
        var badReg = send("POST", "/api/v2/auth/register",
                Map.of("tenantName", "", "username", "alice_owner", "password", "123"), null, null);
        assertEquals(400, badReg.statusCode());

        var regRes = send("POST", "/api/v2/auth/register", Map.of(
                "tenantName", "星辰布艺工坊",
                "industryPackId", "curtain",
                "username", "alice_owner",
                "displayName", "张厂长",
                "password", "SecretPass123"
        ), null, null);
        assertEquals(200, regRes.statusCode(), regRes.body());
        JsonNode regJson = json.readTree(regRes.body());
        String starTenantId = regJson.get("tenantId").asString();
        assertNotEquals("default", starTenantId);
        assertTrue(TENANT_SLUG_PATTERN.matcher(starTenantId).matches(), "租户 slug 必须符合格式: " + starTenantId);
        assertEquals("星辰布艺工坊", regJson.get("tenantName").asString());
        assertEquals("ADMIN", regJson.get("role").asString());
        assertFalse(regJson.get("superAdmin").asBoolean());
        String aliceToken = regJson.get("token").asString();
        String rt1 = regJson.get("refreshToken").asString();
        assertFalse(rt1.isBlank());

        var dupReg = send("POST", "/api/v2/auth/register", Map.of(
                "tenantName", "另一个厂",
                "username", "alice_owner",
                "password", "SecretPass123"
        ), null, null);
        assertEquals(409, dupReg.statusCode(), dupReg.body());

        // 非成员尝试切换到 default 工作区必须 403
        var illegalSwitch = send("POST", "/api/v2/auth/switch-tenant",
                Map.of("tenantId", "default"), aliceToken, null);
        assertEquals(403, illegalSwitch.statusCode(), illegalSwitch.body());

        // 3. 刷新令牌轮转 + Cookie 兜底 + 重放攻击全量吊销
        var rot1Res = send("POST", "/api/v2/auth/refresh", Map.of("refreshToken", rt1), null, null);
        assertEquals(200, rot1Res.statusCode(), rot1Res.body());
        JsonNode rot1Json = json.readTree(rot1Res.body());
        String rt2 = rot1Json.get("refreshToken").asString();
        assertNotEquals(rt1, rt2);
        assertEquals(starTenantId, rot1Json.get("tenantId").asString());

        // 使用 Cookie 兜底方式再次轮转 rt2 -> rt3
        var rot2Res = send("POST", "/api/v2/auth/refresh", null, null,
                AuthController.REFRESH_COOKIE_NAME + "=" + rt2);
        assertEquals(200, rot2Res.statusCode(), rot2Res.body());
        String rt3 = json.readTree(rot2Res.body()).get("refreshToken").asString();
        assertNotEquals(rt2, rt3);

        // 重放已作废的 rt1 -> 401，并联动吊销该用户全部活跃刷新令牌（包括最新合法的 rt3！）
        var replayRes = send("POST", "/api/v2/auth/refresh", Map.of("refreshToken", rt1), null, null);
        assertEquals(401, replayRes.statusCode(), replayRes.body());
        var afterReplayRes = send("POST", "/api/v2/auth/refresh", Map.of("refreshToken", rt3), null, null);
        assertEquals(401, afterReplayRes.statusCode(), "重放攻击后当前活跃的 rt3 必须已被全量吊销");

        // 4. 邀请链接创建、公开预览、新用户注册加入、单次消费防重用与非管理员 403
        var createInvite1 = send("POST", "/api/v2/tenants/invites",
                Map.of("role", "PLANNER", "emailHint", "bob@star.cn", "ttlHours", 24), aliceToken, null);
        assertEquals(200, createInvite1.statusCode(), createInvite1.body());
        JsonNode inv1 = json.readTree(createInvite1.body());
        String inviteCode1 = inv1.get("inviteCode").asString();
        assertEquals(starTenantId, inv1.get("tenantId").asString());
        assertEquals("PLANNER", inv1.get("role").asString());
        assertEquals("#/login?invite=" + inviteCode1, inv1.get("invitePath").asString());

        var previewRes = send("GET", "/api/v2/auth/invites/" + inviteCode1, null, null, null);
        assertEquals(200, previewRes.statusCode(), previewRes.body());
        JsonNode previewJson = json.readTree(previewRes.body());
        assertTrue(previewJson.get("valid").asBoolean());
        assertEquals("星辰布艺工坊", previewJson.get("tenantName").asString());
        assertEquals("PLANNER", previewJson.get("role").asString());

        var acceptNewRes = send("POST", "/api/v2/auth/invites/" + inviteCode1 + "/accept", Map.of(
                "username", "bob_planner",
                "displayName", "李计划员",
                "password", "BobPass123"
        ), null, null);
        assertEquals(200, acceptNewRes.statusCode(), acceptNewRes.body());
        JsonNode bobLogin = json.readTree(acceptNewRes.body());
        assertEquals(starTenantId, bobLogin.get("tenantId").asString());
        assertEquals("PLANNER", bobLogin.get("role").asString());
        String bobToken = bobLogin.get("token").asString();

        // 同一邀请码二次预览 valid=false，二次消费返回 409
        var previewUsed = send("GET", "/api/v2/auth/invites/" + inviteCode1, null, null, null);
        assertFalse(json.readTree(previewUsed.body()).get("valid").asBoolean());
        var acceptAgain = send("POST", "/api/v2/auth/invites/" + inviteCode1 + "/accept", Map.of(
                "username", "charlie_late",
                "password", "LatePass123"
        ), null, null);
        assertEquals(409, acceptAgain.statusCode(), acceptAgain.body());

        // 非管理员访问 /tenants/members 与 /tenants/invites 必须 403；管理员访问返回成员列表
        assertEquals(403, send("GET", "/api/v2/tenants/members", null, bobToken, null).statusCode());
        assertEquals(403, send("POST", "/api/v2/tenants/invites",
                Map.of("role", "OPERATOR"), bobToken, null).statusCode());

        var membersRes = send("GET", "/api/v2/tenants/members", null, aliceToken, null);
        assertEquals(200, membersRes.statusCode(), membersRes.body());
        JsonNode membersJson = json.readTree(membersRes.body());
        assertEquals(2, membersJson.size());

        // 5. 已登录存量用户（planner）接受邀请加入星辰工作区（角色 OPERATOR），跨工作区自由切换且权限按租户隔离
        var createInvite2 = send("POST", "/api/v2/tenants/invites",
                Map.of("role", "OPERATOR", "ttlHours", 12), aliceToken, null);
        assertEquals(200, createInvite2.statusCode(), createInvite2.body());
        String inviteCode2 = json.readTree(createInvite2.body()).get("inviteCode").asString();

        var existingAcceptRes = send("POST", "/api/v2/auth/invites/" + inviteCode2 + "/accept",
                null, plannerToken, null);
        assertEquals(200, existingAcceptRes.statusCode(), existingAcceptRes.body());
        JsonNode plannerInStar = json.readTree(existingAcceptRes.body());
        assertEquals(starTenantId, plannerInStar.get("tenantId").asString());
        assertEquals("OPERATOR", plannerInStar.get("role").asString());
        assertEquals(2, plannerInStar.get("tenants").size());
        String plannerStarToken = plannerInStar.get("token").asString();

        // 在星辰工作区中 planner 角色为 OPERATOR，写需求池被 403 拦截
        assertEquals(403, send("POST", "/api/v2/demand-pool", Map.of(), plannerStarToken, null).statusCode());

        // 切回 default 工作区恢复 PLANNER 权限
        var switchBackRes = send("POST", "/api/v2/auth/switch-tenant",
                Map.of("tenantId", "default"), plannerStarToken, null);
        assertEquals(200, switchBackRes.statusCode(), switchBackRes.body());
        JsonNode switchedBack = json.readTree(switchBackRes.body());
        assertEquals("default", switchedBack.get("tenantId").asString());
        assertEquals("PLANNER", switchedBack.get("role").asString());

        // 6. 新建第二工作区 + mine 列表校验 + 非成员切换拦截
        var createSecondRes = send("POST", "/api/v2/tenants",
                Map.of("name", "Star Branch 2", "industryPackId", "board"), aliceToken, null);
        assertEquals(200, createSecondRes.statusCode(), createSecondRes.body());
        JsonNode secondJson = json.readTree(createSecondRes.body());
        String branch2Id = secondJson.get("tenant").get("id").asString();
        assertEquals(branch2Id, secondJson.get("login").get("tenantId").asString());
        assertEquals("board", secondJson.get("tenant").get("industryPackId").asString());

        var aliceMine = send("GET", "/api/v2/tenants/mine", null, aliceToken, null);
        assertEquals(200, aliceMine.statusCode());
        assertEquals(2, json.readTree(aliceMine.body()).size());

        // bob 未加入 branch2，切换必须 403
        assertEquals(403, send("POST", "/api/v2/auth/switch-tenant",
                Map.of("tenantId", branch2Id), bobToken, null).statusCode());

        // ROLE_DEMO（demo）禁止新建企业工作区提权（403）
        var demoLoginRes = send("POST", "/api/v2/auth/login",
                Map.of("username", "demo", "password", "demo123"), null, null);
        assertEquals(200, demoLoginRes.statusCode(), demoLoginRes.body());
        String demoToken = json.readTree(demoLoginRes.body()).get("token").asString();
        assertEquals(403, send("POST", "/api/v2/tenants",
                Map.of("name", "Demo Escalate Tenant", "industryPackId", "curtain"), demoToken, null).statusCode());

        // 登出清理刷新 Cookie 并吊销旧刷新令牌
        String branch2Token = secondJson.get("login").get("token").asString();
        String branch2Refresh = secondJson.get("login").get("refreshToken").asString();
        var logoutRes = send("POST", "/api/v2/auth/logout", null, branch2Token,
                AuthController.REFRESH_COOKIE_NAME + "=" + branch2Refresh);
        assertEquals(200, logoutRes.statusCode());
        assertTrue(logoutRes.headers().allValues("Set-Cookie").stream()
                .anyMatch(c -> c.contains(AuthController.REFRESH_COOKIE_NAME + "=") && c.contains("Max-Age=0")));
        assertEquals(401, send("POST", "/api/v2/auth/refresh",
                Map.of("refreshToken", branch2Refresh), null, null).statusCode());
    }

    @Test
    void fileAndInMemoryStoresSupportTenantAuthExpiryReplayLegacyJwtAndBridgeFilter() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-05T10:00:00Z"));

        // 1. File 持久化全链路（重启重载后租户、成员、邀请码、刷新令牌仍保持一致）
        Path fileDir = temp.resolve("file-tenant-auth");
        FileSecurityCredentialStore fileStore = new FileSecurityCredentialStore(fileDir.toString());
        AuthService fileAuth = new AuthService(true, TEST_SECRET, "", 2, 7, clock, fileStore, false);

        var reg = fileAuth.registerTenantAndOwner("海风板材厂", "board", "haifeng_admin", "王主管", "Pass123456");
        String tenantId = reg.tenantId();
        var invite = fileAuth.createTenantInvite(tenantId, "WAREHOUSE", "haifeng_admin", "wh@hf.cn", 2);

        // 重建 FileStore 模拟进程重启
        FileSecurityCredentialStore reloadedStore = new FileSecurityCredentialStore(fileDir.toString());
        AuthService reloadedAuth = new AuthService(true, TEST_SECRET, "", 2, 7, clock, reloadedStore, false);

        assertTrue(reloadedAuth.previewInvite(invite.inviteCode()).valid());
        var rotated = reloadedAuth.refreshSession(reg.refreshToken()).orElseThrow();
        assertEquals(tenantId, rotated.tenantId());
        assertNotEquals(reg.refreshToken(), rotated.refreshToken());

        // 重放旧刷新令牌触发全量吊销
        assertTrue(reloadedAuth.refreshSession(reg.refreshToken()).isEmpty());
        assertTrue(reloadedAuth.refreshSession(rotated.refreshToken()).isEmpty());

        // 邀请码超时失效
        clock.advanceSeconds(3 * 3600L);
        assertFalse(reloadedAuth.previewInvite(invite.inviteCode()).valid());
        assertThrows(IllegalStateException.class, () ->
                reloadedAuth.acceptTenantInvite(invite.inviteCode(), null, "late_user", "迟到者", "Pass123456"));

        // 2. InMemory 后端 + 刷新令牌自然过期 + 无 tid 存量 JWT 兼容 default
        MutableClock memClock = new MutableClock(Instant.parse("2026-12-05T12:00:00Z"));
        InMemorySecurityCredentialStore memStore = new InMemorySecurityCredentialStore();
        AuthService memAuth = new AuthService(true, TEST_SECRET, "", 2, 1, memClock, memStore, false);

        var memLogin = memAuth.authenticate("admin", "admin123").orElseThrow();
        assertEquals("default", memLogin.tenantId());
        assertThrows(SecurityException.class, () -> memAuth.switchTenant("admin", "non-existent-tenant"));

        // 构造不带 "tid" 字段的旧版 HS256 JWT，验签必须平滑回退到 "default"
        String legacyJwt = forgeLegacyJwtWithoutTid("planner", "PLANNER", 1L, memClock.instant().plusSeconds(3600).getEpochSecond());
        AuthContext.Principal legacyPrincipal = memAuth.verifyToken(legacyJwt).orElseThrow();
        assertEquals("default", legacyPrincipal.tenantId());
        assertEquals("planner", legacyPrincipal.username());

        // 超过 1 天 TTL 后刷新令牌失效
        memClock.advanceSeconds(86401L);
        assertTrue(memAuth.refreshSession(memLogin.refreshToken()).isEmpty());

        // 3. TenantContextBridgeFilter：鉴权开启时忽略伪造 X-Tenant-Id；免登本地模式采信合法 X-Tenant-Id 并严格清理
        TenantContextBridgeFilter authEnabledBridge = new TenantContextBridgeFilter(memAuth);
        AuthContext.set(new AuthContext.Principal(
                "haifeng_admin", "王主管", AuthContext.ROLE_ADMIN, List.of(AuthContext.ROLE_ADMIN), true,
                AuthContext.ACTOR_USER, null, List.of(), null, 1L, false, AuthContext.ALL_PERMISSIONS, "tenant-real"
        ));
        var reqEnabled = new MockHttpServletRequest("GET", "/api/v2/rolls");
        reqEnabled.addHeader(TenantContextBridgeFilter.TENANT_HEADER, "spoofed-tenant");
        var seenEnabledTenant = new AtomicReference<String>();
        authEnabledBridge.doFilter(reqEnabled, new MockHttpServletResponse(),
                (r, s) -> seenEnabledTenant.set(TenantContext.currentTenantId()));
        assertEquals("tenant-real", seenEnabledTenant.get());
        assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId());
        AuthContext.clear();

        AuthService localAuth = new AuthService(false, TEST_SECRET, "", 2, memClock);
        TenantContextBridgeFilter localBridge = new TenantContextBridgeFilter(localAuth);
        var reqLocalValid = new MockHttpServletRequest("GET", "/api/v2/rolls");
        reqLocalValid.addHeader(TenantContextBridgeFilter.TENANT_HEADER, "plant-north");
        var seenLocalTenant = new AtomicReference<String>();
        localBridge.doFilter(reqLocalValid, new MockHttpServletResponse(),
                (r, s) -> seenLocalTenant.set(TenantContext.currentTenantId()));
        assertEquals("plant-north", seenLocalTenant.get());
        assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId());

        var reqLocalInvalid = new MockHttpServletRequest("GET", "/api/v2/rolls");
        reqLocalInvalid.addHeader(TenantContextBridgeFilter.TENANT_HEADER, "../evil");
        var seenFallbackTenant = new AtomicReference<String>();
        localBridge.doFilter(reqLocalInvalid, new MockHttpServletResponse(),
                (r, s) -> seenFallbackTenant.set(TenantContext.currentTenantId()));
        assertEquals(TenantContext.DEFAULT_TENANT_ID, seenFallbackTenant.get());
    }

    private String forgeLegacyJwtWithoutTid(String sub, String role, long ver, long expSec) throws Exception {
        String headerB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payloadJson = "{\"sub\":\"" + sub + "\",\"name\":\"排程计划员\",\"actorType\":\"USER\",\"role\":\""
                + role + "\",\"ver\":" + ver + ",\"exp\":" + expSec + "}";
        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sigB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
        return signingInput + "." + sigB64;
    }
}
