import { describe, expect, it } from 'vitest';
import {
  MCP_CLIENTS,
  MCP_HOST_PRESETS,
  MCP_PROMPTS_CATALOG,
  MCP_QUICK_PROMPT_CARDS,
  MCP_RESOURCES_CATALOG,
  MCP_TOOLS_CATALOG,
  generateCloudMcpClientConfig,
  generateMcpClientConfig,
  isToolEnabledByFlags,
  maskSecretToken,
  validateLoopbackOrigin
} from '../mcpCatalog';

describe('mcpCatalog 25 工具目录与 7 客户端配置生成器', () => {
  it('精准登记全部 25 个 MCP 工具、2 个 Resources、3 个 Prompts 与 4 张实战提示词', () => {
    expect(MCP_TOOLS_CATALOG).toHaveLength(25);
    const uniqueNames = new Set(MCP_TOOLS_CATALOG.map((t) => t.name));
    expect(uniqueNames.size).toBe(25);

    expect(MCP_TOOLS_CATALOG.filter((t) => t.scenario === 'INSIGHT')).toHaveLength(11);
    expect(MCP_TOOLS_CATALOG.filter((t) => t.scenario === 'COMPUTE')).toHaveLength(8);
    expect(MCP_TOOLS_CATALOG.filter((t) => t.scenario === 'ORCHESTRATION')).toHaveLength(5);
    expect(MCP_TOOLS_CATALOG.filter((t) => t.scenario === 'DEMAND_WRITE')).toHaveLength(1);

    expect(MCP_RESOURCES_CATALOG.map((r) => r.uri)).toEqual([
      'cutting://contracts/openapi',
      'cutting://guides/operations'
    ]);
    expect(MCP_PROMPTS_CATALOG.map((p) => p.name)).toEqual([
      'import-order-to-demand',
      'plan-afternoon-schedule',
      'compare-cutting-plans'
    ]);
    expect(MCP_QUICK_PROMPT_CARDS).toHaveLength(4);
    expect(MCP_CLIENTS).toHaveLength(7);
    expect(MCP_CLIENTS.map((c) => c.id)).toContain('workbuddy');
    expect(MCP_CLIENTS.map((c) => c.id)).toContain('claude-code');
    expect(MCP_HOST_PRESETS).toHaveLength(4);
  });

  it('validateLoopbackOrigin 严格校验字面量回环地址（对齐 api.mjs）', () => {
    expect(validateLoopbackOrigin('http://127.0.0.1:8080')).toEqual({
      valid: true,
      origin: 'http://127.0.0.1:8080'
    });
    expect(validateLoopbackOrigin('http://[::1]:18090')).toEqual({
      valid: true,
      origin: 'http://[::1]:18090'
    });

    expect(validateLoopbackOrigin('http://localhost:8080').valid).toBe(false);
    expect(validateLoopbackOrigin('https://demo.example.com').valid).toBe(false);
    expect(validateLoopbackOrigin('http://127.0.0.1:8080/api').valid).toBe(false);
    expect(validateLoopbackOrigin('http://user:pass@127.0.0.1:8080').valid).toBe(false);
  });

  it('4 档宿主开关精确控制 25 个工具的开放数量', () => {
    const safeRead = MCP_HOST_PRESETS.find((p) => p.id === 'safe-read')!.flags;
    const computeRead = MCP_HOST_PRESETS.find((p) => p.id === 'compute-read')!.flags;
    const copilot = MCP_HOST_PRESETS.find((p) => p.id === 'copilot-recommended')!.flags;
    const full = MCP_HOST_PRESETS.find((p) => p.id === 'full-assistant')!.flags;

    const countEnabled = (f: typeof safeRead) =>
      MCP_TOOLS_CATALOG.filter((t) => isToolEnabledByFlags(t, f)).length;

    const defaultOnly = {
      compute: false,
      businessRead: false,
      allowDraftScheme: false,
      allowDemandWrite: false
    };
    expect(countEnabled(defaultOnly)).toBe(7);
    expect(countEnabled(safeRead)).toBe(18);
    expect(countEnabled(computeRead)).toBe(21);
    expect(countEnabled(copilot)).toBe(24);
    expect(countEnabled(full)).toBe(25);
  });

  it('generateMcpClientConfig 正确生成 Codex TOML / Claude / Cursor / Pi / Streamable HTTP 配置', () => {
    const baseFlags = MCP_HOST_PRESETS[2].flags;

    // 1. Codex CLI TOML（带认证令牌明文与掩码切换）
    const codexPlain = generateMcpClientConfig({
      client: 'codex',
      apiUrl: 'http://127.0.0.1:8080',
      repoPath: 'F:\\Github\\CurDemoTwo',
      flags: baseFlags,
      authEnabled: true,
      agentToken: 'eyJhbGciOiJIUzI1NiJ9.agent-secret-token-1234',
      revealToken: true
    });
    expect(codexPlain.format).toBe('TOML');
    expect(codexPlain.loopbackValid).toBe(true);
    expect(codexPlain.warnings).toHaveLength(0);
    expect(codexPlain.configText).toContain('[mcp_servers.cutting]');
    expect(codexPlain.configText).toContain('F:/Github/CurDemoTwo/integrations/mcp/src/index.mjs');
    expect(codexPlain.configText).toContain('CUTTING_AGENT_TOKEN = "eyJhbGciOiJIUzI1NiJ9.agent-secret-token-1234"');

    const codexMasked = generateMcpClientConfig({
      client: 'codex',
      apiUrl: 'http://127.0.0.1:8080',
      repoPath: 'F:/Github/CurDemoTwo',
      flags: baseFlags,
      authEnabled: true,
      agentToken: 'eyJhbGciOiJIUzI1NiJ9.agent-secret-token-1234',
      revealToken: false
    });
    expect(codexMasked.configText).not.toContain('agent-secret-token-1234');
    expect(codexMasked.configText).toContain(maskSecretToken('eyJhbGciOiJIUzI1NiJ9.agent-secret-token-1234'));

    // 2. Claude / Cursor / Pi JSON
    const claude = generateMcpClientConfig({
      client: 'claude',
      apiUrl: 'http://127.0.0.1:8080',
      repoPath: '/opt/CurDemoTwo',
      flags: baseFlags,
      authEnabled: false
    });
    const claudeJson = JSON.parse(claude.configText);
    expect(claudeJson.mcpServers.cutting.command).toBe('node');
    expect(claudeJson.mcpServers.cutting.env.CUTTING_MCP_ALLOW_DRAFT_SCHEME).toBe('true');
    expect(claudeJson.mcpServers.cutting.env.CUTTING_AGENT_TOKEN).toBeUndefined();

    const pi = generateMcpClientConfig({
      client: 'pi',
      apiUrl: 'http://127.0.0.1:8080',
      repoPath: '/opt/CurDemoTwo',
      flags: baseFlags,
      authEnabled: false
    });
    const piJson = JSON.parse(pi.configText);
    expect(piJson.mcpServers.cutting.transport).toBe('stdio');

    // 3. Streamable HTTP 模式 + 缺少令牌与非法回环告警
    const httpCfg = generateMcpClientConfig({
      client: 'http',
      apiUrl: 'http://localhost:8080',
      repoPath: '/opt/CurDemoTwo',
      flags: baseFlags,
      authEnabled: true,
      httpPort: 3099,
      mcpApiToken: '1234567890abcdef',
      revealToken: true
    });
    expect(httpCfg.format).toBe('SHELL');
    expect(httpCfg.loopbackValid).toBe(false);
    expect(httpCfg.warnings.length).toBeGreaterThanOrEqual(2);
    expect(httpCfg.configText).toContain('MCP_TRANSPORT=http');
    expect(httpCfg.configText).toContain('MCP_HTTP_PORT=3099');
    expect(httpCfg.configText).toContain('MCP_API_TOKEN="1234567890abcdef"');

    // 4. WorkBuddy & Claude Code 本机 stdio JSON
    const wb = generateMcpClientConfig({
      client: 'workbuddy',
      apiUrl: 'http://127.0.0.1:8080',
      repoPath: 'D:\\GitHub\\CutDemoTwo',
      flags: baseFlags,
      authEnabled: false
    });
    const wbJson = JSON.parse(wb.configText);
    expect(wbJson.mcpServers.cutting.type).toBe('stdio');
    expect(wbJson.mcpServers.cutting.disabled).toBe(false);
    expect(wbJson.mcpServers.cutting.args[0]).toBe('D:/GitHub/CutDemoTwo/integrations/mcp/src/index.mjs');

    const cc = generateMcpClientConfig({
      client: 'claude-code',
      apiUrl: 'http://127.0.0.1:8080',
      repoPath: 'D:/GitHub/CutDemoTwo',
      flags: baseFlags,
      authEnabled: false
    });
    const ccJson = JSON.parse(cc.configText);
    expect(ccJson.mcpServers.cutting.type).toBe('stdio');

    // 5. 云端 Streamable HTTP 远程接入生成
    const cloudCodex = generateCloudMcpClientConfig({
      client: 'codex',
      endpointUrl: 'https://cutplan.example.com/mcp',
      mcpApiToken: 'abcdef1234567890',
      agentToken: 'agent-tok-xyz',
      revealToken: true
    });
    expect(cloudCodex.format).toBe('TOML');
    expect(cloudCodex.warnings).toHaveLength(0);
    expect(cloudCodex.configText).toContain('url = "https://cutplan.example.com/mcp"');
    expect(cloudCodex.configText).toContain('Authorization = "Bearer abcdef1234567890"');
    expect(cloudCodex.configText).toContain('X-Cutting-Agent-Token = "agent-tok-xyz"');

    const cloudWorkbuddy = generateCloudMcpClientConfig({
      client: 'workbuddy',
      endpointUrl: 'http://10.0.0.5:3080/mcp',
      mcpApiToken: 'short',
      revealToken: false
    });
    expect(cloudWorkbuddy.warnings.length).toBeGreaterThanOrEqual(2);
    const cloudWbJson = JSON.parse(cloudWorkbuddy.configText);
    expect(cloudWbJson.mcpServers.cutting.type).toBe('http');
    expect(cloudWbJson.mcpServers.cutting.disabled).toBe(false);
  });
});
