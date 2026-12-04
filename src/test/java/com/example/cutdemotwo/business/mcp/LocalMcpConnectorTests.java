package com.example.cutdemotwo.business.mcp;

import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.ConnectOutcome;
import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.DisconnectOutcome;
import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.LocalMcpStatusView;
import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport.McpHostFlags;
import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.config.InMemoryOperationAuditStore;
import com.example.cutdemotwo.config.InMemorySecurityCredentialStore;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.SecurityAdminService;
import com.example.cutdemotwo.controller.McpConnectionController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LocalMcpConnectorTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path tempDir;

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    private Path createFakeRepo() throws IOException {
        Path repo = tempDir.resolve("repo");
        Path entry = repo.resolve("integrations/mcp/src/index.mjs");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "// test placeholder\n", StandardCharsets.UTF_8);
        return repo;
    }

    @Test
    void codexTomlUpsertPreservesUnrelatedSectionsAndRemovesCleanly() throws IOException {
        Path repo = createFakeRepo();
        Path home = tempDir.resolve("home");
        Path codexDir = home.resolve(".codex");
        Files.createDirectories(codexDir);
        Path configToml = codexDir.resolve("config.toml");
        Files.writeString(configToml, """
                model = "gpt-5"

                [mcp_servers.other_tool]
                command = "uvx"
                args = ["other-mcp"]

                [mcp_servers.cutting]
                command = "node"
                args = ["old/path/index.mjs"]

                [mcp_servers.cutting.env]
                CUTTING_API_URL = "http://127.0.0.1:9999"
                """, StandardCharsets.UTF_8);

        LocalMcpConnectorService service = new LocalMcpConnectorService(
                repo, home, home.resolve("AppData/Roaming"), "Windows 11",
                "auto", true, "", 8080
        );

        ConnectOutcome connected = service.connectClient(
                "codex",
                "http://127.0.0.1:8080",
                new McpHostFlags(true, true, true, false),
                "tok-abc-123",
                false
        );
        assertTrue(connected.connected());
        assertNotNull(connected.backupPath());
        assertTrue(Files.isRegularFile(Path.of(connected.backupPath())));

        String afterConnect = Files.readString(configToml, StandardCharsets.UTF_8);
        assertTrue(afterConnect.contains("model = \"gpt-5\""));
        assertTrue(afterConnect.contains("[mcp_servers.other_tool]"));
        assertTrue(afterConnect.contains("[mcp_servers.cutting]"));
        assertTrue(afterConnect.contains("CUTTING_API_URL = \"http://127.0.0.1:8080\""));
        assertTrue(afterConnect.contains("CUTTING_AGENT_TOKEN = \"tok-abc-123\""));
        assertFalse(afterConnect.contains("old/path/index.mjs"));

        LocalMcpStatusView status = service.inspectStatus(true, 8080, false);
        var codexView = status.clients().stream().filter(c -> "codex".equals(c.id())).findFirst().orElseThrow();
        assertTrue(codexView.connected());
        assertTrue(codexView.entryMatchesCurrentRepo());
        assertTrue(codexView.hasAgentToken());
        assertEquals("http://127.0.0.1:8080", codexView.configuredApiUrl());

        DisconnectOutcome disconnected = service.disconnectClient("codex");
        assertFalse(disconnected.connected());
        assertFalse(disconnected.client().connected());
        String afterDisconnect = Files.readString(configToml, StandardCharsets.UTF_8);
        assertTrue(afterDisconnect.contains("[mcp_servers.other_tool]"));
        assertFalse(afterDisconnect.contains("[mcp_servers.cutting]"));
        assertFalse(afterDisconnect.contains("CUTTING_AGENT_TOKEN"));
    }

    @Test
    void jsonClientsPreserveTopLevelKeysAndWriteClientSpecificSchemas() throws IOException {
        Path repo = createFakeRepo();
        Path home = tempDir.resolve("home");
        Path appData = tempDir.resolve("appdata");
        Files.createDirectories(appData.resolve("Claude"));
        Files.writeString(appData.resolve("Claude/claude_desktop_config.json"), """
                {
                  "preferences": { "sidebarMode": "chat" },
                  "mcpServers": {
                    "magpie-memory": { "command": "node", "args": ["m.js"] }
                  }
                }
                """, StandardCharsets.UTF_8);

        Files.createDirectories(home.resolve(".workbuddy"));
        Files.writeString(home.resolve(".workbuddy/mcp.json"), """
                {
                  "mcpServers": {
                    "playwright": { "type": "stdio", "command": "npx", "args": ["pw"], "disabled": true }
                  }
                }
                """, StandardCharsets.UTF_8);

        LocalMcpConnectorService service = new LocalMcpConnectorService(
                repo, home, appData, "Windows 11",
                "auto", true, "", 8080
        );

        // 1. Claude Desktop preserves preferences + existing mcpServers
        service.connectClient("claude-desktop", "http://127.0.0.1:8080", McpHostFlags.recommendedCopilot(), "", false);
        JsonNode claudeJson = JSON.readTree(Files.readString(appData.resolve("Claude/claude_desktop_config.json")));
        assertEquals("chat", claudeJson.path("preferences").path("sidebarMode").asString());
        assertTrue(claudeJson.path("mcpServers").has("magpie-memory"));
        assertEquals("node", claudeJson.path("mcpServers").path("cutting").path("command").asString());

        // 2. WorkBuddy writes type=stdio and disabled=false
        service.connectClient("workbuddy", "http://127.0.0.1:8080", McpHostFlags.recommendedCopilot(), "", false);
        JsonNode wbJson = JSON.readTree(Files.readString(home.resolve(".workbuddy/mcp.json")));
        assertTrue(wbJson.path("mcpServers").has("playwright"));
        JsonNode wbCutting = wbJson.path("mcpServers").path("cutting");
        assertEquals("stdio", wbCutting.path("type").asString());
        assertFalse(wbCutting.path("disabled").asBoolean(true));

        // 3. Claude Code writes ~/.claude.json with type=stdio
        service.connectClient("claude-code", "http://127.0.0.1:8080", McpHostFlags.recommendedCopilot(), "", false);
        JsonNode ccJson = JSON.readTree(Files.readString(home.resolve(".claude.json")));
        assertEquals("stdio", ccJson.path("mcpServers").path("cutting").path("type").asString());

        // 4. Cursor writes ~/.cursor/mcp.json
        service.connectClient("cursor", "http://127.0.0.1:8080", McpHostFlags.recommendedCopilot(), "", false);
        JsonNode cursorJson = JSON.readTree(Files.readString(home.resolve(".cursor/mcp.json")));
        assertEquals("node", cursorJson.path("mcpServers").path("cutting").path("command").asString());
    }

    @Test
    void rejectsNonLoopbackOriginAndBlocksWritesInCloudOrRemoteMode() throws IOException {
        Path repo = createFakeRepo();
        Path home = tempDir.resolve("home");

        LocalMcpConnectorService localService = new LocalMcpConnectorService(
                repo, home, home.resolve("appdata"), "Windows 11",
                "auto", true, "", 8080
        );
        assertThrows(IllegalArgumentException.class, () ->
                localService.connectClient("codex", "https://demo.example.com", McpHostFlags.recommendedCopilot(), "", false)
        );
        assertThrows(IllegalArgumentException.class, () ->
                localService.connectClient("codex", "http://localhost:8080", McpHostFlags.recommendedCopilot(), "", false)
        );

        assertFalse(localService.isLocalConnectAvailable(false));
        assertTrue(localService.isLocalConnectAvailable(true));

        LocalMcpConnectorService cloudService = new LocalMcpConnectorService(
                repo, home, home.resolve("appdata"), "Linux",
                "cloud", true, "https://cut.example.com/mcp", 8080
        );
        LocalMcpStatusView cloudStatus = cloudService.inspectStatus(true, 8080, true);
        assertEquals("cloud", cloudStatus.deploymentMode());
        assertFalse(cloudStatus.localConnectAvailable());
        assertEquals("https://cut.example.com/mcp", cloudStatus.cloudMcpEndpoint());
    }

    @Test
    void controllerAutoIssuesScopedAgentTokenWhenAuthEnabledAndBlocksRemoteForwardedRequests() throws IOException {
        Path repo = createFakeRepo();
        Path home = tempDir.resolve("home");
        LocalMcpConnectorService connector = new LocalMcpConnectorService(
                repo, home, home.resolve("appdata"), "Windows 11",
                "auto", true, "", 8080
        );
        InMemorySecurityCredentialStore credStore = new InMemorySecurityCredentialStore();
        AuthService authService = new AuthService(true, "unit-test-secret-0123456789abcdef", "", 12, Clock.systemUTC(), credStore);
        SecurityAdminService adminService = new SecurityAdminService(credStore, authService);
        OperationAuditService auditService = new OperationAuditService(new InMemoryOperationAuditStore());
        McpConnectionController controller = new McpConnectionController(connector, authService, adminService, auditService);

        AuthContext.set(new AuthContext.Principal("planner", "排程计划员", "PLANNER", List.of("PLANNER"), true));
        MockHttpServletRequest localReq = new MockHttpServletRequest("POST", "/api/v2/mcp/local/connect");
        localReq.setRemoteAddr("127.0.0.1");
        localReq.setLocalPort(8080);

        var resp = controller.connect(
                new McpConnectionController.ConnectRequest(
                        "workbuddy",
                        new McpHostFlags(true, true, true, false),
                        "",
                        true,
                        null,
                        true
                ),
                localReq
        );
        assertTrue(resp.connected());
        assertNotNull(resp.issuedAgent());
        assertEquals("planner", resp.issuedAgent().ownerUsername());
        assertTrue(resp.issuedAgent().scopes().containsAll(List.of("PLAN_COMPUTE", "DEMAND_READ", "INVENTORY_READ", "DRAFT_WRITE")));
        assertFalse(resp.issuedAgent().scopes().contains("DEMAND_WRITE"));
        assertTrue(resp.client().hasAgentToken());

        MockHttpServletRequest remoteReq = new MockHttpServletRequest("POST", "/api/v2/mcp/local/connect");
        remoteReq.setRemoteAddr("127.0.0.1");
        remoteReq.addHeader("X-Forwarded-For", "203.0.113.10");
        assertThrows(ResponseStatusException.class, () ->
                controller.connect(new McpConnectionController.ConnectRequest("codex", McpHostFlags.recommendedCopilot(), "", true, null, true), remoteReq)
        );
    }
}
