package com.example.cutdemotwo.business.mcp;

import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport.ClientSpec;
import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport.McpHostFlags;
import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport.ParsedCuttingConfig;
import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport.WriteResult;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 本机 MCP 客户端一键接入与实测握手服务：
 * <ul>
 *   <li>探测当前仓库 MCP 适配器、Node.js 运行时与本机主流 AI 客户端（Codex / Claude / WorkBuddy / Cursor）接入状态；</li>
 *   <li>支持从后端按本机回环安全边界一键写入/同步/移除客户端 MCP 配置；</li>
 *   <li>支持通过标准 stdio JSON-RPC 实测真实 MCP 握手与 {@code tools/list} 工具发现。</li>
 * </ul>
 */
@Service
public class LocalMcpConnectorService {
    private static final String ENTRY_REL_PATH = "integrations/mcp/src/index.mjs";
    private static final tools.jackson.databind.json.JsonMapper JSON = JsonMapperSupport.DEFAULT;

    public record ClientStatusView(
            String id,
            String label,
            String format,
            String configPath,
            boolean clientDetected,
            boolean connected,
            boolean enabled,
            boolean entryMatchesCurrentRepo,
            String configuredApiUrl,
            McpHostFlags configuredFlags,
            boolean hasAgentToken,
            String restartHint
    ) {}

    public record LocalMcpStatusView(
            String deploymentMode,
            boolean localConnectAvailable,
            String localConnectDisabledReason,
            String apiOrigin,
            String cloudMcpEndpoint,
            String repoRoot,
            String entryScriptPath,
            boolean entryScriptExists,
            boolean nodeAvailable,
            String nodeVersion,
            boolean dependenciesInstalled,
            boolean authEnabled,
            List<ClientStatusView> clients
    ) {}

    public record ConnectOutcome(
            boolean connected,
            ClientStatusView client,
            String backupPath,
            boolean createdNew,
            String restartHint,
            String message
    ) {}

    public record DisconnectOutcome(
            boolean connected,
            ClientStatusView client,
            String backupPath,
            String message
    ) {}

    public record ProbeResultView(
            boolean ok,
            String nodeVersion,
            int toolCount,
            List<String> sampleTools,
            long elapsedMs,
            String message
    ) {}

    private record NodeRuntimeInfo(boolean available, String version) {}

    private final Path repoRoot;
    private final Path userHome;
    private final Path appData;
    private final String osName;
    private final String deploymentMode;
    private final boolean localConnectEnabled;
    private final String publicHttpUrl;
    private final int defaultServerPort;
    private volatile NodeRuntimeInfo cachedNodeInfo;

    @Autowired
    public LocalMcpConnectorService(
            @Value("${cutdemo.mcp.deployment-mode:auto}") String deploymentMode,
            @Value("${cutdemo.mcp.local-connect.enabled:true}") boolean localConnectEnabled,
            @Value("${cutdemo.mcp.public-http-url:}") String publicHttpUrl,
            @Value("${server.port:8080}") int defaultServerPort
    ) {
        this(
                resolveDefaultRepoRoot(),
                Path.of(System.getProperty("user.home")),
                resolveEnvAppData(),
                System.getProperty("os.name", ""),
                deploymentMode,
                localConnectEnabled,
                publicHttpUrl,
                defaultServerPort
        );
    }

    public LocalMcpConnectorService(
            Path repoRoot,
            Path userHome,
            Path appData,
            String osName,
            String deploymentMode,
            boolean localConnectEnabled,
            String publicHttpUrl,
            int defaultServerPort
    ) {
        this.repoRoot = (repoRoot == null ? resolveDefaultRepoRoot() : repoRoot).toAbsolutePath().normalize();
        this.userHome = (userHome == null ? Path.of(System.getProperty("user.home")) : userHome).toAbsolutePath().normalize();
        this.appData = appData == null ? null : appData.toAbsolutePath().normalize();
        this.osName = osName == null ? "" : osName;
        this.deploymentMode = normalizeDeploymentMode(deploymentMode);
        this.localConnectEnabled = localConnectEnabled;
        this.publicHttpUrl = publicHttpUrl == null ? "" : publicHttpUrl.trim();
        this.defaultServerPort = defaultServerPort > 0 ? defaultServerPort : 8080;
    }

    public LocalMcpStatusView inspectStatus(boolean requestFromLoopback, int requestLocalPort, boolean authEnabled) {
        String apiOrigin = buildLoopbackApiOrigin(requestLocalPort);
        String effectiveMode = resolveEffectiveMode(requestFromLoopback);
        boolean available = isLocalConnectAvailable(requestFromLoopback);
        String disabledReason = resolveDisabledReason(requestFromLoopback, available);

        Path entryPath = repoRoot.resolve(ENTRY_REL_PATH).normalize();
        boolean entryExists = Files.isRegularFile(entryPath);
        boolean depsInstalled = Files.isDirectory(repoRoot.resolve("integrations/mcp/node_modules/@modelcontextprotocol/server"));
        NodeRuntimeInfo node = detectNodeRuntime(false);

        String expectedEntryForward = McpClientConfigFileSupport.normalizeForwardSlashPath(entryPath.toString());
        List<ClientStatusView> clients = new ArrayList<>();
        for (ClientSpec spec : McpClientConfigFileSupport.listAllSpecs(userHome, appData, osName)) {
            clients.add(toClientStatusView(spec, expectedEntryForward));
        }

        return new LocalMcpStatusView(
                effectiveMode,
                available,
                disabledReason,
                apiOrigin,
                publicHttpUrl,
                McpClientConfigFileSupport.normalizeForwardSlashPath(repoRoot.toString()),
                expectedEntryForward,
                entryExists,
                node.available(),
                node.version(),
                depsInstalled,
                authEnabled,
                clients
        );
    }

    public ConnectOutcome connectClient(
            String clientId,
            String apiUrl,
            McpHostFlags flags,
            String agentToken,
            boolean preserveExistingTokenWhenBlank
    ) {
        ClientSpec spec = McpClientConfigFileSupport.resolveClientSpec(clientId, userHome, appData, osName);
        String validatedOrigin = validateLoopbackOrigin(apiUrl);
        Path entryPath = repoRoot.resolve(ENTRY_REL_PATH).normalize();
        if (!Files.isRegularFile(entryPath)) {
            throw new IllegalStateException("未找到本机 MCP 适配器入口文件：" + entryPath);
        }
        String entryForward = McpClientConfigFileSupport.normalizeForwardSlashPath(entryPath.toString());
        McpHostFlags effectiveFlags = flags == null ? McpHostFlags.recommendedCopilot() : flags;

        try {
            WriteResult result = McpClientConfigFileSupport.upsertClientConfig(
                    spec, entryForward, validatedOrigin, effectiveFlags, agentToken, preserveExistingTokenWhenBlank
            );
            ClientStatusView status = toClientStatusView(spec, entryForward);
            String backup = result.backupPath() == null
                    ? null
                    : McpClientConfigFileSupport.normalizeForwardSlashPath(result.backupPath().toString());
            return new ConnectOutcome(
                    true,
                    status,
                    backup,
                    result.createdNew(),
                    spec.restartHint(),
                    "已将 cutting MCP 配置写入 " + spec.label()
            );
        } catch (IOException ex) {
            throw new IllegalStateException("写入 " + spec.label() + " 配置文件失败：" + ex.getMessage(), ex);
        }
    }

    public DisconnectOutcome disconnectClient(String clientId) {
        ClientSpec spec = McpClientConfigFileSupport.resolveClientSpec(clientId, userHome, appData, osName);
        Path entryPath = repoRoot.resolve(ENTRY_REL_PATH).normalize();
        String entryForward = McpClientConfigFileSupport.normalizeForwardSlashPath(entryPath.toString());
        try {
            WriteResult result = McpClientConfigFileSupport.removeClientConfig(spec);
            ClientStatusView status = toClientStatusView(spec, entryForward);
            String backup = result.backupPath() == null
                    ? null
                    : McpClientConfigFileSupport.normalizeForwardSlashPath(result.backupPath().toString());
            return new DisconnectOutcome(
                    false,
                    status,
                    backup,
                    "已从 " + spec.label() + " 移除 cutting MCP 配置"
            );
        } catch (IOException ex) {
            throw new IllegalStateException("移除 " + spec.label() + " 配置失败：" + ex.getMessage(), ex);
        }
    }

    public ProbeResultView probeAdapter(String apiUrl, McpHostFlags flags, String agentToken) {
        long startedNs = System.nanoTime();
        String validatedOrigin = validateLoopbackOrigin(apiUrl);
        Path entryPath = repoRoot.resolve(ENTRY_REL_PATH).normalize();
        if (!Files.isRegularFile(entryPath)) {
            return new ProbeResultView(false, null, 0, List.of(), 0, "未找到 MCP 入口脚本：" + entryPath);
        }
        NodeRuntimeInfo node = detectNodeRuntime(true);
        if (!node.available()) {
            return new ProbeResultView(false, null, 0, List.of(), elapsedMs(startedNs), "本机未检测到 Node.js 22+ 运行时");
        }
        if (!Files.isDirectory(repoRoot.resolve("integrations/mcp/node_modules/@modelcontextprotocol/server"))) {
            return new ProbeResultView(
                    false, node.version(), 0, List.of(), elapsedMs(startedNs),
                    "缺少 integrations/mcp/node_modules 依赖，请先执行 npm ci --prefix integrations/mcp"
            );
        }

        McpHostFlags effectiveFlags = flags == null ? McpHostFlags.recommendedCopilot() : flags;
        ProcessBuilder pb = new ProcessBuilder("node", entryPath.toString());
        pb.directory(repoRoot.toFile());
        Map<String, String> env = pb.environment();
        env.put("CUTTING_API_URL", validatedOrigin);
        env.put("CUTTING_MCP_COMPUTE", String.valueOf(effectiveFlags.compute()));
        env.put("CUTTING_MCP_BUSINESS_READ", String.valueOf(effectiveFlags.businessRead()));
        env.put("CUTTING_MCP_ALLOW_DRAFT_SCHEME", String.valueOf(effectiveFlags.allowDraftScheme()));
        env.put("CUTTING_MCP_ALLOW_DEMAND_WRITE", String.valueOf(effectiveFlags.allowDemandWrite()));
        if (agentToken != null && !agentToken.isBlank()) {
            env.put("CUTTING_AGENT_TOKEN", agentToken.trim());
        } else {
            env.remove("CUTTING_AGENT_TOKEN");
        }

        Process process = null;
        try {
            process = pb.start();
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {

                writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"cutplan-settings-probe\",\"version\":\"1.0\"}}}\n");
                writer.flush();

                JsonNode initResp = readRpcResponseById(process, reader, 1, 5000);
                if (initResp == null || initResp.has("error")) {
                    return new ProbeResultView(false, node.version(), 0, List.of(), elapsedMs(startedNs),
                            "MCP initialize 握手失败或超时");
                }

                writer.write("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n");
                writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}\n");
                writer.flush();

                JsonNode listResp = readRpcResponseById(process, reader, 2, 5000);
                if (listResp == null || listResp.has("error")) {
                    return new ProbeResultView(false, node.version(), 0, List.of(), elapsedMs(startedNs),
                            "MCP tools/list 调用失败或超时");
                }

                JsonNode toolsNode = listResp.path("result").path("tools");
                int count = toolsNode.isArray() ? toolsNode.size() : 0;
                List<String> samples = new ArrayList<>();
                if (toolsNode.isArray()) {
                    for (int i = 0; i < Math.min(8, toolsNode.size()); i += 1) {
                        String name = toolsNode.get(i).path("name").asString("");
                        if (!name.isBlank()) {
                            samples.add(name);
                        }
                    }
                }
                long elapsed = elapsedMs(startedNs);
                return new ProbeResultView(
                        count > 0,
                        node.version(),
                        count,
                        samples,
                        elapsed,
                        count > 0
                                ? "MCP stdio 实测握手成功，发现 " + count + " 个可用工具（" + elapsed + " ms）"
                                : "MCP 握手完成，但未返回任何工具"
                );
            }
        } catch (Exception ex) {
            return new ProbeResultView(
                    false,
                    node.version(),
                    0,
                    List.of(),
                    elapsedMs(startedNs),
                    "实测 MCP 握手失败：" + ex.getMessage()
            );
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
        }
    }

    public boolean isLocalConnectAvailable(boolean requestFromLoopback) {
        if (!localConnectEnabled || "cloud".equalsIgnoreCase(deploymentMode)) {
            return false;
        }
        return requestFromLoopback;
    }

    public String validateLoopbackOrigin(String rawApiUrl) {
        String candidate = (rawApiUrl == null || rawApiUrl.isBlank())
                ? "http://127.0.0.1:" + defaultServerPort
                : rawApiUrl.trim();
        URI uri;
        try {
            uri = URI.create(candidate);
        } catch (Exception ex) {
            throw new IllegalArgumentException("后端服务地址格式无效：" + candidate);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean validScheme = "http".equals(scheme) || "https".equals(scheme);
        boolean validLoopback = "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
        boolean hasExtra = uri.getUserInfo() != null
                || (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty())
                || (uri.getRawFragment() != null && !uri.getRawFragment().isEmpty())
                || (uri.getPath() != null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath()));
        if (!validScheme || !validLoopback || hasExtra) {
            throw new IllegalArgumentException(
                    "本机连接模式仅允许字面量回环地址 http(s)://127.0.0.1[:port] 或 http(s)://[::1][:port]"
            );
        }
        int port = uri.getPort();
        String normalizedHost = "::1".equals(host) ? "[::1]" : host;
        return port > 0 ? scheme + "://" + normalizedHost + ":" + port : scheme + "://" + normalizedHost;
    }

    private ClientStatusView toClientStatusView(ClientSpec spec, String expectedEntryForward) {
        ParsedCuttingConfig parsed = McpClientConfigFileSupport.readClientConfig(spec);
        boolean detected = Files.isDirectory(spec.detectionDir()) || Files.isRegularFile(spec.configPath());
        boolean entryMatch = parsed.connected()
                && parsed.entryScript() != null
                && parsed.entryScript().equalsIgnoreCase(expectedEntryForward);
        return new ClientStatusView(
                spec.id(),
                spec.label(),
                spec.format(),
                McpClientConfigFileSupport.normalizeForwardSlashPath(spec.configPath().toString()),
                detected,
                parsed.connected(),
                parsed.enabled(),
                entryMatch,
                parsed.apiUrl(),
                parsed.flags(),
                parsed.hasAgentToken(),
                spec.restartHint()
        );
    }

    private String resolveEffectiveMode(boolean requestFromLoopback) {
        if ("cloud".equalsIgnoreCase(deploymentMode)) {
            return "cloud";
        }
        if ("local".equalsIgnoreCase(deploymentMode)) {
            return "local";
        }
        return requestFromLoopback ? "local" : "cloud";
    }

    private String resolveDisabledReason(boolean requestFromLoopback, boolean available) {
        if (available) {
            return null;
        }
        if ("cloud".equalsIgnoreCase(deploymentMode) || !localConnectEnabled) {
            return "当前服务端已配置为云端/禁止本机写入模式，请使用云端 Streamable HTTP 接入配置。";
        }
        if (!requestFromLoopback) {
            return "当前通过非本机回环地址访问，已自动关闭服务端写入本机客户端配置；请切换至「云端服务器」接入模式。";
        }
        return "本机直连未启用";
    }

    private String buildLoopbackApiOrigin(int requestLocalPort) {
        int port = requestLocalPort > 0 ? requestLocalPort : defaultServerPort;
        return "http://127.0.0.1:" + port;
    }

    private NodeRuntimeInfo detectNodeRuntime(boolean forceRefresh) {
        NodeRuntimeInfo existing = this.cachedNodeInfo;
        if (!forceRefresh && existing != null) {
            return existing;
        }
        NodeRuntimeInfo probed = probeNodeVersion();
        this.cachedNodeInfo = probed;
        return probed;
    }

    private static NodeRuntimeInfo probeNodeVersion() {
        Process process = null;
        try {
            process = new ProcessBuilder("node", "--version").start();
            boolean finished = process.waitFor(3, TimeUnit.SECONDS);
            if (!finished || process.exitValue() != 0) {
                return new NodeRuntimeInfo(false, null);
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                String ver = line == null ? "" : line.trim();
                return ver.isEmpty() ? new NodeRuntimeInfo(false, null) : new NodeRuntimeInfo(true, ver);
            }
        } catch (Exception ignored) {
            return new NodeRuntimeInfo(false, null);
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
        }
    }

    private static JsonNode readRpcResponseById(Process process, BufferedReader reader, int targetId, long timeoutMs)
            throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!reader.ready()) {
                if (process != null && !process.isAlive()) {
                    return null;
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                continue;
            }
            String line = reader.readLine();
            if (line == null) {
                return null;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                continue;
            }
            try {
                JsonNode node = JSON.readTree(trimmed);
                if (node != null && node.has("id") && node.get("id").asInt(-1) == targetId) {
                    return node;
                }
            } catch (Exception ignored) {
                // 跳过非 JSON 行
            }
        }
        return null;
    }

    private static long elapsedMs(long startedNs) {
        return Math.max(1L, (System.nanoTime() - startedNs) / 1_000_000L);
    }

    private static String normalizeDeploymentMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return "auto";
        }
        String lower = mode.trim().toLowerCase(Locale.ROOT);
        return ("local".equals(lower) || "cloud".equals(lower)) ? lower : "auto";
    }

    private static Path resolveDefaultRepoRoot() {
        Path cur = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (int i = 0; i < 4 && cur != null; i += 1) {
            if (Files.isRegularFile(cur.resolve(ENTRY_REL_PATH))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    private static Path resolveEnvAppData() {
        String raw = System.getenv("APPDATA");
        if (raw != null && !raw.isBlank()) {
            return Path.of(raw);
        }
        return null;
    }
}
