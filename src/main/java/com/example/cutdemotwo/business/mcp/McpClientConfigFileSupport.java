package com.example.cutdemotwo.business.mcp;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本机 AI 客户端（Codex / Claude Desktop / Claude Code / WorkBuddy / Cursor）MCP 配置文件读写器。
 * <p>
 * 仅修改目标客户端配置中的 {@code cutting} 服务器条目，严格保留其他 MCP 服务与全部无关配置字段，
 * 并在覆盖既有配置文件前生成 {@code *.cutplan.bak} 备份与执行临时文件原子替换。
 */
public final class McpClientConfigFileSupport {
    public static final String SERVER_KEY = "cutting";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();
    private static final Pattern TOML_SECTION_HEADER = Pattern.compile("^\\s*\\[([^\\]]+)\\]\\s*(?:#.*)?$");
    private static final Pattern TOML_KV = Pattern.compile("^\\s*([A-Za-z0-9_\"'.-]+)\\s*=\\s*(.+?)\\s*$");

    public record McpHostFlags(
            boolean compute,
            boolean businessRead,
            boolean allowDraftScheme,
            boolean allowDemandWrite
    ) {
        public static McpHostFlags recommendedCopilot() {
            return new McpHostFlags(true, true, true, false);
        }
    }

    public record ClientSpec(
            String id,
            String label,
            String format,
            Path configPath,
            Path detectionDir,
            String restartHint
    ) {}

    public record ParsedCuttingConfig(
            boolean connected,
            boolean enabled,
            String entryScript,
            String apiUrl,
            McpHostFlags flags,
            boolean hasAgentToken
    ) {
        public static ParsedCuttingConfig disconnected() {
            return new ParsedCuttingConfig(false, false, null, null, null, false);
        }
    }

    public record WriteResult(
            Path configPath,
            Path backupPath,
            boolean createdNew
    ) {}

    private McpClientConfigFileSupport() {}

    public static List<ClientSpec> listAllSpecs(Path userHome, Path appData, String osName) {
        return List.of(
                resolveClientSpec("codex", userHome, appData, osName),
                resolveClientSpec("claude-desktop", userHome, appData, osName),
                resolveClientSpec("claude-code", userHome, appData, osName),
                resolveClientSpec("workbuddy", userHome, appData, osName),
                resolveClientSpec("cursor", userHome, appData, osName)
        );
    }

    public static ClientSpec resolveClientSpec(String clientId, Path userHome, Path appData, String osName) {
        String id = normalizeClientId(clientId);
        Path home = userHome == null ? Path.of(System.getProperty("user.home")) : userHome;
        String os = (osName == null ? System.getProperty("os.name", "") : osName).toLowerCase(Locale.ROOT);
        boolean isWindows = os.contains("win");
        boolean isMac = os.contains("mac") || os.contains("darwin");

        return switch (id) {
            case "codex" -> new ClientSpec(
                    "codex",
                    "Codex CLI",
                    "TOML",
                    home.resolve(".codex").resolve("config.toml"),
                    home.resolve(".codex"),
                    "配置已写入 ~/.codex/config.toml；新开一个 Codex CLI 会话即可自动加载 cutting 工具。"
            );
            case "claude-desktop" -> {
                Path base;
                if (isWindows) {
                    Path roaming = appData != null ? appData : home.resolve("AppData").resolve("Roaming");
                    base = roaming.resolve("Claude");
                } else if (isMac) {
                    base = home.resolve("Library").resolve("Application Support").resolve("Claude");
                } else {
                    base = home.resolve(".config").resolve("Claude");
                }
                yield new ClientSpec(
                        "claude-desktop",
                        "Claude Desktop",
                        "JSON",
                        base.resolve("claude_desktop_config.json"),
                        base,
                        "配置已写入 claude_desktop_config.json；请完全退出并重启 Claude Desktop 使其生效。"
                );
            }
            case "claude-code" -> new ClientSpec(
                    "claude-code",
                    "Claude Code",
                    "JSON",
                    home.resolve(".claude.json"),
                    home.resolve(".claude"),
                    "配置已写入 ~/.claude.json；重启或新开 Claude Code 会话即可在 /mcp 中看到 cutting。"
            );
            case "workbuddy" -> new ClientSpec(
                    "workbuddy",
                    "WorkBuddy",
                    "JSON",
                    home.resolve(".workbuddy").resolve("mcp.json"),
                    home.resolve(".workbuddy"),
                    "配置已写入 ~/.workbuddy/mcp.json；请在 WorkBuddy 设置 → MCP 中点击刷新或重启客户端。"
            );
            case "cursor" -> new ClientSpec(
                    "cursor",
                    "Cursor",
                    "JSON",
                    home.resolve(".cursor").resolve("mcp.json"),
                    home.resolve(".cursor"),
                    "配置已写入 ~/.cursor/mcp.json；请在 Cursor Settings → MCP 中刷新或重载窗口。"
            );
            default -> throw new IllegalArgumentException("不支持的客户端类型：" + clientId);
        };
    }

    public static String normalizeClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("clientId 不能为空");
        }
        String normalized = clientId.trim().toLowerCase(Locale.ROOT);
        if ("claude".equals(normalized)) {
            return "claude-desktop";
        }
        if ("codex".equals(normalized)
                || "claude-desktop".equals(normalized)
                || "claude-code".equals(normalized)
                || "workbuddy".equals(normalized)
                || "cursor".equals(normalized)) {
            return normalized;
        }
        throw new IllegalArgumentException("不支持的客户端类型：" + clientId);
    }

    public static ParsedCuttingConfig readClientConfig(ClientSpec spec) {
        if (spec == null || !Files.isRegularFile(spec.configPath())) {
            return ParsedCuttingConfig.disconnected();
        }
        try {
            String raw = stripUtf8Bom(Files.readString(spec.configPath(), StandardCharsets.UTF_8));
            if ("TOML".equals(spec.format())) {
                return parseCodexToml(raw);
            }
            return parseJsonConfig(raw);
        } catch (Exception ignored) {
            return ParsedCuttingConfig.disconnected();
        }
    }

    public static WriteResult upsertClientConfig(
            ClientSpec spec,
            String entryScript,
            String apiUrl,
            McpHostFlags flags,
            String agentToken,
            boolean preserveExistingTokenWhenBlank
    ) throws IOException {
        if (spec == null) {
            throw new IllegalArgumentException("客户端规格不能为空");
        }
        String normalizedEntry = normalizeForwardSlashPath(entryScript);
        McpHostFlags effectiveFlags = flags == null ? McpHostFlags.recommendedCopilot() : flags;

        if ("TOML".equals(spec.format())) {
            return upsertCodexToml(spec, normalizedEntry, apiUrl, effectiveFlags, agentToken, preserveExistingTokenWhenBlank);
        }
        return upsertJsonConfig(spec, normalizedEntry, apiUrl, effectiveFlags, agentToken, preserveExistingTokenWhenBlank);
    }

    public static WriteResult removeClientConfig(ClientSpec spec) throws IOException {
        if (spec == null) {
            throw new IllegalArgumentException("客户端规格不能为空");
        }
        Path configPath = spec.configPath();
        if (!Files.isRegularFile(configPath)) {
            return new WriteResult(configPath, null, false);
        }
        String raw = stripUtf8Bom(Files.readString(configPath, StandardCharsets.UTF_8));
        if ("TOML".equals(spec.format())) {
            String updated = removeCodexSections(raw);
            return writeWithBackup(configPath, updated);
        }
        ObjectNode root = readObjectNodeOrThrow(raw, configPath);
        JsonNode serversNode = root.get("mcpServers");
        if (serversNode instanceof ObjectNode serversObj && serversObj.has(SERVER_KEY)) {
            serversObj.remove(SERVER_KEY);
        }
        String serialized = JSON.writeValueAsString(root) + System.lineSeparator();
        return writeWithBackup(configPath, serialized);
    }

    private static WriteResult upsertJsonConfig(
            ClientSpec spec,
            String entryScript,
            String apiUrl,
            McpHostFlags flags,
            String agentToken,
            boolean preserveExistingTokenWhenBlank
    ) throws IOException {
        Path configPath = spec.configPath();
        ObjectNode root;
        if (Files.isRegularFile(configPath)) {
            String raw = stripUtf8Bom(Files.readString(configPath, StandardCharsets.UTF_8));
            root = raw.isBlank() ? JSON.createObjectNode() : readObjectNodeOrThrow(raw, configPath);
        } else {
            root = JSON.createObjectNode();
        }

        ObjectNode servers;
        JsonNode existingServers = root.get("mcpServers");
        if (existingServers == null || existingServers.isNull()) {
            servers = JSON.createObjectNode();
            root.set("mcpServers", servers);
        } else if (existingServers instanceof ObjectNode obj) {
            servers = obj;
        } else {
            throw new IllegalStateException("配置文件中的 mcpServers 不是 JSON 对象：" + configPath);
        }

        String resolvedToken = resolveEffectiveAgentToken(
                extractExistingJsonAgentToken(servers.get(SERVER_KEY)),
                agentToken,
                preserveExistingTokenWhenBlank
        );

        ObjectNode cuttingNode = JSON.createObjectNode();
        if ("workbuddy".equals(spec.id()) || "claude-code".equals(spec.id())) {
            cuttingNode.put("type", "stdio");
        }
        cuttingNode.put("command", "node");
        ArrayNode argsNode = JSON.createArrayNode();
        argsNode.add(entryScript);
        cuttingNode.set("args", argsNode);

        ObjectNode envNode = JSON.createObjectNode();
        for (Map.Entry<String, String> entry : buildEnvMap(apiUrl, flags, resolvedToken).entrySet()) {
            envNode.put(entry.getKey(), entry.getValue());
        }
        cuttingNode.set("env", envNode);

        if ("workbuddy".equals(spec.id())) {
            cuttingNode.put("disabled", false);
        }

        servers.set(SERVER_KEY, cuttingNode);
        String serialized = JSON.writeValueAsString(root) + System.lineSeparator();
        return writeWithBackup(configPath, serialized);
    }

    private static WriteResult upsertCodexToml(
            ClientSpec spec,
            String entryScript,
            String apiUrl,
            McpHostFlags flags,
            String agentToken,
            boolean preserveExistingTokenWhenBlank
    ) throws IOException {
        Path configPath = spec.configPath();
        String existing = Files.isRegularFile(configPath)
                ? stripUtf8Bom(Files.readString(configPath, StandardCharsets.UTF_8))
                : "";
        String existingToken = extractExistingTomlAgentToken(existing);
        String resolvedToken = resolveEffectiveAgentToken(existingToken, agentToken, preserveExistingTokenWhenBlank);

        String base = removeCodexSections(existing).replaceAll("\\s+$", "");
        StringBuilder block = new StringBuilder();
        block.append("[mcp_servers.cutting]\n");
        block.append("command = \"node\"\n");
        block.append("args = [\"").append(escapeTomlString(entryScript)).append("\"]\n");
        block.append("enabled = true\n\n");
        block.append("[mcp_servers.cutting.env]\n");
        for (Map.Entry<String, String> entry : buildEnvMap(apiUrl, flags, resolvedToken).entrySet()) {
            block.append(entry.getKey())
                    .append(" = \"")
                    .append(escapeTomlString(entry.getValue()))
                    .append("\"\n");
        }

        String updated = base.isEmpty() ? block.toString() : base + "\n\n" + block;
        return writeWithBackup(configPath, updated);
    }

    private static ParsedCuttingConfig parseJsonConfig(String raw) {
        if (raw == null || raw.isBlank()) {
            return ParsedCuttingConfig.disconnected();
        }
        JsonNode root = JSON.readTree(raw);
        if (root == null || !root.isObject()) {
            return ParsedCuttingConfig.disconnected();
        }
        JsonNode servers = root.get("mcpServers");
        if (servers == null || !servers.isObject()) {
            return ParsedCuttingConfig.disconnected();
        }
        JsonNode cutting = servers.get(SERVER_KEY);
        if (cutting == null || !cutting.isObject()) {
            return ParsedCuttingConfig.disconnected();
        }
        boolean disabled = cutting.path("disabled").asBoolean(false);
        String entryScript = null;
        JsonNode args = cutting.get("args");
        if (args != null && args.isArray() && !args.isEmpty()) {
            entryScript = normalizeForwardSlashPath(args.get(args.size() - 1).asString(""));
        }
        JsonNode env = cutting.get("env");
        String apiUrl = env != null && env.isObject() ? trimToNull(env.path("CUTTING_API_URL").asString(null)) : null;
        boolean hasToken = env != null && env.isObject() && trimToNull(env.path("CUTTING_AGENT_TOKEN").asString(null)) != null;
        McpHostFlags flags = env != null && env.isObject()
                ? new McpHostFlags(
                        "true".equalsIgnoreCase(env.path("CUTTING_MCP_COMPUTE").asString("false")),
                        "true".equalsIgnoreCase(env.path("CUTTING_MCP_BUSINESS_READ").asString("false")),
                        "true".equalsIgnoreCase(env.path("CUTTING_MCP_ALLOW_DRAFT_SCHEME").asString("false")),
                        "true".equalsIgnoreCase(env.path("CUTTING_MCP_ALLOW_DEMAND_WRITE").asString("false"))
                )
                : null;
        return new ParsedCuttingConfig(true, !disabled, entryScript, apiUrl, flags, hasToken);
    }

    private static ParsedCuttingConfig parseCodexToml(String raw) {
        if (raw == null || raw.isBlank()) {
            return ParsedCuttingConfig.disconnected();
        }
        boolean foundSection = false;
        boolean enabled = true;
        String entryScript = null;
        String apiUrl = null;
        boolean compute = false;
        boolean businessRead = false;
        boolean allowDraft = false;
        boolean allowDemand = false;
        boolean hasToken = false;

        String currentSection = "";
        for (String line : raw.split("\\r?\\n")) {
            Matcher sec = TOML_SECTION_HEADER.matcher(line);
            if (sec.matches()) {
                currentSection = normalizeTomlSectionName(sec.group(1));
                if ("mcp_servers.cutting".equals(currentSection) || "mcp_servers.cutting.env".equals(currentSection)) {
                    foundSection = true;
                }
                continue;
            }
            if (!"mcp_servers.cutting".equals(currentSection) && !"mcp_servers.cutting.env".equals(currentSection)) {
                continue;
            }
            Matcher kv = TOML_KV.matcher(line);
            if (!kv.matches()) {
                continue;
            }
            String key = stripQuotes(kv.group(1).trim());
            String val = stripInlineTomlComment(kv.group(2).trim());
            if ("mcp_servers.cutting".equals(currentSection)) {
                if ("enabled".equals(key)) {
                    enabled = !"false".equalsIgnoreCase(val);
                } else if ("args".equals(key)) {
                    entryScript = extractLastTomlArrayString(val);
                }
            } else {
                String unquoted = unquoteTomlValue(val);
                switch (key) {
                    case "CUTTING_API_URL" -> apiUrl = trimToNull(unquoted);
                    case "CUTTING_MCP_COMPUTE" -> compute = "true".equalsIgnoreCase(unquoted);
                    case "CUTTING_MCP_BUSINESS_READ" -> businessRead = "true".equalsIgnoreCase(unquoted);
                    case "CUTTING_MCP_ALLOW_DRAFT_SCHEME" -> allowDraft = "true".equalsIgnoreCase(unquoted);
                    case "CUTTING_MCP_ALLOW_DEMAND_WRITE" -> allowDemand = "true".equalsIgnoreCase(unquoted);
                    case "CUTTING_AGENT_TOKEN" -> hasToken = trimToNull(unquoted) != null;
                    default -> {
                    }
                }
            }
        }
        if (!foundSection) {
            return ParsedCuttingConfig.disconnected();
        }
        return new ParsedCuttingConfig(
                true,
                enabled,
                entryScript,
                apiUrl,
                new McpHostFlags(compute, businessRead, allowDraft, allowDemand),
                hasToken
        );
    }

    private static String removeCodexSections(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String[] lines = raw.split("\\r?\\n", -1);
        List<String> kept = new ArrayList<>(lines.length);
        boolean skipping = false;
        for (String line : lines) {
            Matcher sec = TOML_SECTION_HEADER.matcher(line);
            if (sec.matches()) {
                String section = normalizeTomlSectionName(sec.group(1));
                skipping = "mcp_servers.cutting".equals(section) || "mcp_servers.cutting.env".equals(section);
                if (skipping) {
                    continue;
                }
            }
            if (!skipping) {
                kept.add(line);
            }
        }
        String joined = String.join("\n", kept).replaceAll("\n{3,}", "\n\n").trim();
        return joined.isEmpty() ? "" : joined + "\n";
    }

    private static String extractExistingTomlAgentToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String currentSection = "";
        for (String line : raw.split("\\r?\\n")) {
            Matcher sec = TOML_SECTION_HEADER.matcher(line);
            if (sec.matches()) {
                currentSection = normalizeTomlSectionName(sec.group(1));
                continue;
            }
            if (!"mcp_servers.cutting.env".equals(currentSection)) {
                continue;
            }
            Matcher kv = TOML_KV.matcher(line);
            if (kv.matches() && "CUTTING_AGENT_TOKEN".equals(stripQuotes(kv.group(1).trim()))) {
                return trimToNull(unquoteTomlValue(stripInlineTomlComment(kv.group(2).trim())));
            }
        }
        return null;
    }

    private static String extractExistingJsonAgentToken(JsonNode cuttingNode) {
        if (cuttingNode == null || !cuttingNode.isObject()) {
            return null;
        }
        JsonNode env = cuttingNode.get("env");
        if (env == null || !env.isObject()) {
            return null;
        }
        return trimToNull(env.path("CUTTING_AGENT_TOKEN").asString(null));
    }

    private static String resolveEffectiveAgentToken(
            String existingToken,
            String requestedToken,
            boolean preserveExistingTokenWhenBlank
    ) {
        String cleanRequested = trimToNull(requestedToken);
        if (cleanRequested != null) {
            return cleanRequested;
        }
        return preserveExistingTokenWhenBlank ? trimToNull(existingToken) : null;
    }

    private static Map<String, String> buildEnvMap(String apiUrl, McpHostFlags flags, String agentToken) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("CUTTING_API_URL", apiUrl);
        env.put("CUTTING_MCP_COMPUTE", String.valueOf(flags.compute()));
        env.put("CUTTING_MCP_BUSINESS_READ", String.valueOf(flags.businessRead()));
        env.put("CUTTING_MCP_ALLOW_DRAFT_SCHEME", String.valueOf(flags.allowDraftScheme()));
        env.put("CUTTING_MCP_ALLOW_DEMAND_WRITE", String.valueOf(flags.allowDemandWrite()));
        if (agentToken != null && !agentToken.isBlank()) {
            env.put("CUTTING_AGENT_TOKEN", agentToken.trim());
        }
        return env;
    }

    private static ObjectNode readObjectNodeOrThrow(String raw, Path path) {
        JsonNode parsed = JSON.readTree(raw);
        if (!(parsed instanceof ObjectNode obj)) {
            throw new IllegalStateException("配置文件根节点不是 JSON 对象：" + path);
        }
        return obj;
    }

    private static WriteResult writeWithBackup(Path configPath, String content) throws IOException {
        Path parent = configPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        boolean existed = Files.isRegularFile(configPath);
        Path backupPath = null;
        if (existed) {
            backupPath = configPath.resolveSibling(configPath.getFileName() + ".cutplan.bak");
            Files.copy(configPath, backupPath, StandardCopyOption.REPLACE_EXISTING);
        }
        Path tempFile = Files.createTempFile(parent != null ? parent : Path.of("."), "cutplan-mcp-", ".tmp");
        try {
            Files.writeString(tempFile, content, StandardCharsets.UTF_8);
            Files.move(tempFile, configPath, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tempFile);
        }
        return new WriteResult(configPath, backupPath, !existed);
    }

    public static String normalizeForwardSlashPath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        return rawPath.trim().replace('\\', '/');
    }

    private static String stripUtf8Bom(String s) {
        return (s != null && s.startsWith("\uFEFF")) ? s.substring(1) : (s == null ? "" : s);
    }

    private static String normalizeTomlSectionName(String raw) {
        String[] parts = raw.trim().split("\\.");
        List<String> clean = new ArrayList<>(parts.length);
        for (String p : parts) {
            clean.add(stripQuotes(p.trim()));
        }
        return String.join(".", clean);
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String stripInlineTomlComment(String s) {
        boolean inDouble = false;
        boolean inSingle = false;
        for (int i = 0; i < s.length(); i += 1) {
            char c = s.charAt(i);
            if (c == '\\' && inDouble && i + 1 < s.length()) {
                i += 1;
                continue;
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '#' && !inDouble && !inSingle) {
                return s.substring(0, i).trim();
            }
        }
        return s;
    }

    private static String unquoteTomlValue(String raw) {
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            String inner = raw.substring(1, raw.length() - 1);
            return inner.replace("\\\"", "\"").replace("\\\\", "\\");
        }
        if (raw.length() >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    private static String extractLastTomlArrayString(String raw) {
        List<String> items = new ArrayList<>();
        Matcher m = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"|'([^']*)'").matcher(raw);
        while (m.find()) {
            String val = m.group(1) != null
                    ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\")
                    : m.group(2);
            items.add(val);
        }
        return items.isEmpty() ? null : normalizeForwardSlashPath(items.get(items.size() - 1));
    }

    private static String escapeTomlString(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
