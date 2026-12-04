package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService;
import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.ConnectOutcome;
import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.DisconnectOutcome;
import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.LocalMcpStatusView;
import com.example.cutdemotwo.business.mcp.LocalMcpConnectorService.ProbeResultView;
import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport;
import com.example.cutdemotwo.business.mcp.McpClientConfigFileSupport.McpHostFlags;
import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.config.OperationAuditService;
import com.example.cutdemotwo.config.SecurityAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本机 AI / MCP 一键接入控制器（{@code /api/v2/mcp/local/**}）。
 * <p>
 * 仅在服务端处于本机/自动模式且请求来自本机回环地址时允许写入本机客户端配置文件与执行本地 stdio 握手自检；
 * 云端部署或经反向代理的远端请求仅返回只读状态与云端接入指引，写入操作返回 403。
 */
@RestController
@RequestMapping("/api/v2/mcp/local")
public class McpConnectionController {
    private final LocalMcpConnectorService connectorService;
    private final AuthService authService;
    private final SecurityAdminService securityAdminService;
    private final OperationAuditService auditService;

    public record ConnectRequest(
            String clientId,
            McpHostFlags flags,
            String agentToken,
            Boolean autoIssueToken,
            String apiUrl,
            Boolean preserveExistingTokenWhenBlank
    ) {}

    public record DisconnectRequest(String clientId) {}

    public record ProbeRequest(
            McpHostFlags flags,
            String agentToken,
            String apiUrl
    ) {}

    public record IssuedAgentSummary(
            String agentId,
            String name,
            String ownerUsername,
            List<String> scopes
    ) {}

    public record ConnectResponse(
            boolean connected,
            LocalMcpConnectorService.ClientStatusView client,
            IssuedAgentSummary issuedAgent,
            String backupPath,
            boolean createdNew,
            String restartHint,
            String message
    ) {}

    public record DisconnectResponse(
            boolean connected,
            LocalMcpConnectorService.ClientStatusView client,
            String backupPath,
            String message
    ) {}

    public McpConnectionController(
            LocalMcpConnectorService connectorService,
            AuthService authService,
            SecurityAdminService securityAdminService,
            OperationAuditService auditService
    ) {
        this.connectorService = connectorService;
        this.authService = authService;
        this.securityAdminService = securityAdminService;
        this.auditService = auditService;
    }

    @GetMapping("/status")
    public LocalMcpStatusView status(HttpServletRequest request) {
        boolean fromLoopback = isLoopbackRequest(request);
        int localPort = request == null ? 8080 : request.getLocalPort();
        return connectorService.inspectStatus(fromLoopback, localPort, authService.isEnabled());
    }

    @PostMapping("/connect")
    public ConnectResponse connect(
            @RequestBody(required = false) ConnectRequest request,
            HttpServletRequest httpRequest
    ) {
        requireLocalConnectAllowed(httpRequest);
        if (request == null || request.clientId() == null || request.clientId().isBlank()) {
            throw new IllegalArgumentException("必须指定要连接的客户端 clientId");
        }
        String normalizedClientId = McpClientConfigFileSupport.normalizeClientId(request.clientId());
        McpHostFlags effectiveFlags = request.flags() == null ? McpHostFlags.recommendedCopilot() : request.flags();
        String apiOrigin = (request.apiUrl() == null || request.apiUrl().isBlank())
                ? "http://127.0.0.1:" + (httpRequest == null || httpRequest.getLocalPort() <= 0 ? 8080 : httpRequest.getLocalPort())
                : request.apiUrl().trim();

        String effectiveToken = request.agentToken() == null ? "" : request.agentToken().trim();
        boolean preserveExisting = request.preserveExistingTokenWhenBlank() == null || request.preserveExistingTokenWhenBlank();
        IssuedAgentSummary issuedSummary = null;

        if (authService.isEnabled() && effectiveToken.isEmpty() && !Boolean.FALSE.equals(request.autoIssueToken())) {
            List<String> scopes = deriveScopesForFlags(effectiveFlags);
            String owner = AuthContext.username() == null || AuthContext.username().isBlank()
                    ? "ADMIN"
                    : AuthContext.username();
            SecurityAdminService.IssueAgentResult issued = securityAdminService.issueAgent(
                    "MCP-" + normalizedClientId,
                    scopes,
                    "设置页本机一键连接自动签发（" + normalizedClientId + "）",
                    720L,
                    owner
            );
            effectiveToken = issued.token();
            preserveExisting = false;
            issuedSummary = new IssuedAgentSummary(
                    issued.agent().agentId(),
                    issued.agent().name(),
                    issued.agent().ownerUsername(),
                    issued.agent().scopes()
            );
            Map<String, Object> issueDetail = new LinkedHashMap<>();
            issueDetail.put("name", issued.agent().name());
            issueDetail.put("scopes", issued.agent().scopes());
            issueDetail.put("source", "mcp-local-connect");
            auditService.record(
                    AuthContext.current(),
                    "AGENT_ISSUE",
                    "AGENT",
                    issued.agent().agentId(),
                    "POST",
                    "/api/v2/mcp/local/connect",
                    "SUCCESS",
                    200,
                    httpRequest == null ? null : httpRequest.getRemoteAddr(),
                    issueDetail
            );
        }

        ConnectOutcome outcome = connectorService.connectClient(
                normalizedClientId,
                apiOrigin,
                effectiveFlags,
                effectiveToken,
                preserveExisting
        );

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("clientId", normalizedClientId);
        detail.put("compute", effectiveFlags.compute());
        detail.put("businessRead", effectiveFlags.businessRead());
        detail.put("allowDraftScheme", effectiveFlags.allowDraftScheme());
        detail.put("allowDemandWrite", effectiveFlags.allowDemandWrite());
        detail.put("autoIssuedAgentId", issuedSummary == null ? null : issuedSummary.agentId());
        auditService.record(
                AuthContext.current(),
                "MCP_LOCAL_CONNECT",
                "MCP_CLIENT",
                normalizedClientId,
                "POST",
                "/api/v2/mcp/local/connect",
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                detail
        );

        return new ConnectResponse(
                outcome.connected(),
                outcome.client(),
                issuedSummary,
                outcome.backupPath(),
                outcome.createdNew(),
                outcome.restartHint(),
                outcome.message()
        );
    }

    @PostMapping("/disconnect")
    public DisconnectResponse disconnect(
            @RequestBody(required = false) DisconnectRequest request,
            HttpServletRequest httpRequest
    ) {
        requireLocalConnectAllowed(httpRequest);
        if (request == null || request.clientId() == null || request.clientId().isBlank()) {
            throw new IllegalArgumentException("必须指定要断开的客户端 clientId");
        }
        String normalizedClientId = McpClientConfigFileSupport.normalizeClientId(request.clientId());
        DisconnectOutcome outcome = connectorService.disconnectClient(normalizedClientId);

        auditService.record(
                AuthContext.current(),
                "MCP_LOCAL_DISCONNECT",
                "MCP_CLIENT",
                normalizedClientId,
                "POST",
                "/api/v2/mcp/local/disconnect",
                "SUCCESS",
                200,
                httpRequest == null ? null : httpRequest.getRemoteAddr(),
                Map.of("clientId", normalizedClientId)
        );
        return new DisconnectResponse(
                outcome.connected(),
                outcome.client(),
                outcome.backupPath(),
                outcome.message()
        );
    }

    @PostMapping("/probe")
    public ProbeResultView probe(
            @RequestBody(required = false) ProbeRequest request,
            HttpServletRequest httpRequest
    ) {
        requireLocalConnectAllowed(httpRequest);
        McpHostFlags effectiveFlags = (request != null && request.flags() != null)
                ? request.flags()
                : McpHostFlags.recommendedCopilot();
        String apiOrigin = (request == null || request.apiUrl() == null || request.apiUrl().isBlank())
                ? "http://127.0.0.1:" + (httpRequest == null || httpRequest.getLocalPort() <= 0 ? 8080 : httpRequest.getLocalPort())
                : request.apiUrl().trim();
        String token = request == null || request.agentToken() == null ? "" : request.agentToken().trim();
        return connectorService.probeAdapter(apiOrigin, effectiveFlags, token);
    }

    private void requireLocalConnectAllowed(HttpServletRequest request) {
        boolean fromLoopback = isLoopbackRequest(request);
        if (!connectorService.isLocalConnectAvailable(fromLoopback)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "当前运行模式或访问来源不允许写入本机 AI 客户端配置，请改用云端 Streamable HTTP 接入方式"
            );
        }
    }

    static List<String> deriveScopesForFlags(McpHostFlags flags) {
        List<String> scopes = new ArrayList<>();
        scopes.add(AuthContext.SCOPE_PLAN_COMPUTE);
        if (flags.businessRead()) {
            scopes.add(AuthContext.SCOPE_DEMAND_READ);
            scopes.add(AuthContext.SCOPE_INVENTORY_READ);
        }
        if (flags.allowDraftScheme()) {
            scopes.add(AuthContext.SCOPE_DRAFT_WRITE);
        }
        if (flags.allowDemandWrite()) {
            scopes.add(AuthContext.SCOPE_DEMAND_WRITE);
        }
        return scopes;
    }

    static boolean isLoopbackRequest(HttpServletRequest request) {
        if (request == null) {
            return true;
        }
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            String firstHop = forwardedFor.split(",")[0].trim();
            if (!isLoopbackIpLiteral(firstHop)) {
                return false;
            }
        }
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return true;
        }
        return isLoopbackIpLiteral(remoteAddr);
    }

    private static boolean isLoopbackIpLiteral(String raw) {
        String clean = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(clean)
                || "::1".equals(clean)
                || "0:0:0:0:0:0:0:1".equals(clean)
                || "[::1]".equals(clean)
                || "localhost".equals(clean);
    }
}
