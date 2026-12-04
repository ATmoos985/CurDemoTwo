import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { toast } from '../../lib/core/util.js';
import type { AuthSession } from '../../utils/authClient';
import {
  MCP_HOST_PRESETS,
  McpClientKind,
  McpCloudClientKind,
  McpHostFlags,
  McpPresetId,
  generateCloudMcpClientConfig,
  generateMcpClientConfig,
  isToolEnabledByFlags,
  MCP_TOOLS_CATALOG
} from '../../utils/mcpCatalog';
import {
  LocalMcpClientId,
  LocalMcpClientStatus,
  LocalMcpProbeResponse,
  LocalMcpStatusView,
  connectLocalMcpClient,
  disconnectLocalMcpClient,
  fetchLocalMcpStatus,
  probeLocalMcpAdapter
} from '../../utils/mcpLocalApi';
import { canIssueAllAgents, canManageMyAgents } from '../../utils/rbacPermissions';
import { issueAgent, issueMyAgent } from '../../utils/securityApi';
import { SettingsGroupCard, SettingsRow } from '../ui/SettingsPrimitives';

export interface SettingsAiMcpTabProps {
  panelRef: (el: HTMLDivElement | null) => void;
  open: boolean;
  active: boolean;
  auth: AuthSession;
  onClose: () => void;
  highlightedRowId?: string | null;
}

type ConnectionMode = 'local' | 'cloud';

const CLOUD_CLIENT_OPTIONS: { id: McpCloudClientKind; label: string }[] = [
  { id: 'codex', label: 'Codex CLI' },
  { id: 'claude-code', label: 'Claude Code' },
  { id: 'workbuddy', label: 'WorkBuddy' },
  { id: 'cursor', label: 'Cursor' },
  { id: 'claude', label: 'Claude Desktop' }
];

function generateSecretHex(byteLen = 16): string {
  const bytes = new Uint8Array(byteLen);
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    crypto.getRandomValues(bytes);
  } else {
    for (let i = 0; i < bytes.length; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

function toCatalogClientKind(id: LocalMcpClientId): McpClientKind {
  return id === 'claude-desktop' ? 'claude' : id;
}

function summarizeFlagsLabel(flags: McpHostFlags | null | undefined): string {
  if (!flags) return '';
  if (flags.allowDemandWrite) return '全功能含建单';
  if (flags.allowDraftScheme) return '排产副驾驶';
  if (flags.compute) return '试排分析';
  return '安全只读';
}

export const SettingsAiMcpTab: React.FC<SettingsAiMcpTabProps> = ({
  panelRef,
  open,
  active,
  auth,
  onClose,
  highlightedRowId
}) => {
  const canManageAi = canManageMyAgents(auth);
  const canAdminAi = canIssueAllAgents(auth);

  const [mode, setMode] = useState<ConnectionMode>('local');
  const [presetId, setPresetId] = useState<McpPresetId>('copilot-recommended');
  const [flags, setFlags] = useState<McpHostFlags>(() => ({ ...MCP_HOST_PRESETS[2].flags }));

  const [status, setStatus] = useState<LocalMcpStatusView | null>(null);
  const [loadingStatus, setLoadingStatus] = useState(false);
  const [statusError, setStatusError] = useState('');

  const [busyClientId, setBusyClientId] = useState<LocalMcpClientId | null>(null);
  const [expandedClientId, setExpandedClientId] = useState<LocalMcpClientId | null>(null);
  const [lastActionNotice, setLastActionNotice] = useState<{
    kind: 'ok' | 'err';
    title: string;
    detail?: string;
  } | null>(null);

  const [probing, setProbing] = useState(false);
  const [probeResult, setProbeResult] = useState<LocalMcpProbeResponse | null>(null);

  // 云端模式配置状态
  const [cloudEndpoint, setCloudEndpoint] = useState('https://cutplan.example.com/mcp');
  const [cloudClient, setCloudClient] = useState<McpCloudClientKind>('codex');
  const [cloudMcpToken, setCloudMcpToken] = useState(() => generateSecretHex(16));
  const [cloudAgentToken, setCloudAgentToken] = useState('');
  const [revealCloudTokens, setRevealCloudTokens] = useState(false);
  const [issuingCloudToken, setIssuingCloudToken] = useState(false);

  const loadStatus = useCallback(async () => {
    if (!canManageAi) return;
    setLoadingStatus(true);
    setStatusError('');
    try {
      const data = await fetchLocalMcpStatus();
      setStatus(data);
      if (data.cloudMcpEndpoint) {
        setCloudEndpoint(data.cloudMcpEndpoint);
      }
      if (!data.localConnectAvailable) {
        setMode('cloud');
      }
    } catch (err: any) {
      setStatusError(err?.message || '探测本机 MCP 状态失败');
    } finally {
      setLoadingStatus(false);
    }
  }, [canManageAi]);

  useEffect(() => {
    if (open && active && canManageAi) {
      void loadStatus();
    }
  }, [open, active, canManageAi, loadStatus]);

  const enabledToolCount = useMemo(
    () => MCP_TOOLS_CATALOG.filter((t) => isToolEnabledByFlags(t, flags)).length,
    [flags]
  );

  const handleSelectPreset = (preset: (typeof MCP_HOST_PRESETS)[number]) => {
    setPresetId(preset.id);
    setFlags({ ...preset.flags });
  };

  const handleConnect = async (client: LocalMcpClientStatus) => {
    if (busyClientId || !status?.localConnectAvailable) return;
    setBusyClientId(client.id);
    setLastActionNotice(null);
    try {
      const res = await connectLocalMcpClient({
        clientId: client.id,
        flags,
        autoIssueToken: true,
        apiUrl: status.apiOrigin,
        preserveExistingTokenWhenBlank: true
      });
      const detailParts = [res.restartHint];
      if (res.issuedAgent) {
        detailParts.push(`已自动签发并写入受限 Agent 凭证 ${res.issuedAgent.agentId}`);
      }
      if (res.backupPath) {
        detailParts.push(`已备份原配置：${res.backupPath}`);
      }
      setLastActionNotice({
        kind: 'ok',
        title: res.message,
        detail: detailParts.join(' · ')
      });
      toast(`已连接 ${client.label}`);
      await loadStatus();
    } catch (err: any) {
      const msg = err?.message || `连接 ${client.label} 失败`;
      setLastActionNotice({ kind: 'err', title: msg });
      toast(msg, true);
    } finally {
      setBusyClientId(null);
    }
  };

  const handleDisconnect = async (client: LocalMcpClientStatus) => {
    if (busyClientId || !status?.localConnectAvailable) return;
    setBusyClientId(client.id);
    setLastActionNotice(null);
    try {
      const res = await disconnectLocalMcpClient(client.id);
      setLastActionNotice({
        kind: 'ok',
        title: res.message,
        detail: res.backupPath ? `已备份原配置：${res.backupPath}` : undefined
      });
      toast(`已断开 ${client.label}`);
      await loadStatus();
    } catch (err: any) {
      const msg = err?.message || `断开 ${client.label} 失败`;
      setLastActionNotice({ kind: 'err', title: msg });
      toast(msg, true);
    } finally {
      setBusyClientId(null);
    }
  };

  const handleProbe = async () => {
    if (probing || !status?.localConnectAvailable) return;
    setProbing(true);
    try {
      const res = await probeLocalMcpAdapter({
        flags,
        apiUrl: status.apiOrigin
      });
      setProbeResult(res);
      toast(res.message, !res.ok);
    } catch (err: any) {
      const msg = err?.message || 'MCP 握手探测失败';
      setProbeResult({
        ok: false,
        nodeVersion: status?.nodeVersion ?? null,
        toolCount: 0,
        sampleTools: [],
        elapsedMs: 0,
        message: msg
      });
      toast(msg, true);
    } finally {
      setProbing(false);
    }
  };

  const handleCopyText = async (text: string, label: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast(`已复制${label}`);
    } catch {
      toast(`复制失败，请手动选中复制${label}`, true);
    }
  };

  const handleIssueCloudAgentToken = async () => {
    if (issuingCloudToken || !canManageAi) return;
    setIssuingCloudToken(true);
    try {
      const scopes = ['PLAN_COMPUTE'];
      if (flags.businessRead) scopes.push('DEMAND_READ', 'INVENTORY_READ');
      if (flags.allowDraftScheme) scopes.push('DRAFT_WRITE');
      if (flags.allowDemandWrite) scopes.push('DEMAND_WRITE');
      const payload = {
        name: `云端MCP-${cloudClient}`,
        scopes,
        description: '设置页云端 Streamable HTTP 接入签发',
        ttlHours: 720
      };
      const res = canAdminAi ? await issueAgent(payload) : await issueMyAgent(payload);
      setCloudAgentToken(res.token);
      setRevealCloudTokens(true);
      toast(`已签发 ${res.agent.agentId}`);
    } catch (err: any) {
      toast(err?.message || '签发 Agent 令牌失败', true);
    } finally {
      setIssuingCloudToken(false);
    }
  };

  const cloudGenerated = useMemo(
    () =>
      generateCloudMcpClientConfig({
        client: cloudClient,
        endpointUrl: cloudEndpoint,
        mcpApiToken: cloudMcpToken,
        agentToken: cloudAgentToken,
        revealToken: revealCloudTokens
      }),
    [cloudClient, cloudEndpoint, cloudMcpToken, cloudAgentToken, revealCloudTokens]
  );

  const cloudServerCommand = useMemo(
    () =>
      generateMcpClientConfig({
        client: 'http',
        apiUrl: status?.apiOrigin || 'http://127.0.0.1:8080',
        repoPath: status?.repoRoot || 'D:/GitHub/CutDemoTwo',
        flags,
        authEnabled: Boolean(status?.authEnabled ?? auth?.enabled),
        agentToken: cloudAgentToken,
        revealToken: revealCloudTokens,
        httpHost: '127.0.0.1',
        httpPort: 3080,
        mcpApiToken: cloudMcpToken
      }).configText,
    [status, auth?.enabled, flags, cloudAgentToken, revealCloudTokens, cloudMcpToken]
  );

  return (
    <div
      ref={panelRef}
      role="tabpanel"
      aria-labelledby="settings-tab-ai-mcp"
      className="sc-panel"
    >
      <div className="sc-panel-inner">
        <div className="mp-cfg-stream">
          {!canManageAi ? (
            <SettingsGroupCard title="AI 与 MCP 连接" titleId="cfg-group-ai-mcp-denied">
              <div className="mp-cfg-row">
                <div className="mp-cfg-row-meta">
                  <div className="mp-cfg-row-label">当前账号无权配置外部 AI 客户端</div>
                  <div className="mp-cfg-row-desc">
                    为防止操作员绕过产线权限，仅系统管理员（ADMIN）或排产计划员（PLANNER）可管理 MCP 连接与 Agent 凭据。
                  </div>
                </div>
              </div>
            </SettingsGroupCard>
          ) : (
            <>
              <SettingsGroupCard
                id="cfg-row-ai-mcp-mode"
                title="AI 与 MCP 一键连接"
                titleId="cfg-group-ai-mcp-mode"
                className={highlightedRowId === 'cfg-row-ai-mcp-mode' ? 'sc-search-results-card' : ''}
                badge={
                  <span className="sc-state-chip ok num">
                    已开放 {enabledToolCount}/25 工具 · 零直扣库存
                  </span>
                }
                action={
                  <div className="mp-cfg-seg" role="radiogroup" aria-label="MCP 部署模式">
                    <button
                      type="button"
                      role="radio"
                      aria-checked={mode === 'local'}
                      className={`mp-cfg-seg-btn ${mode === 'local' ? 'is-active' : ''}`}
                      onClick={() => setMode('local')}
                    >
                      本机直连（当前）
                    </button>
                    <button
                      type="button"
                      role="radio"
                      aria-checked={mode === 'cloud'}
                      className={`mp-cfg-seg-btn ${mode === 'cloud' ? 'is-active' : ''}`}
                      onClick={() => setMode('cloud')}
                    >
                      云端服务器（后续部署）
                    </button>
                  </div>
                }
              >
                <SettingsRow
                  label="本机运行环境与适配器自检"
                  description={
                    status
                      ? `Node ${status.nodeVersion || '未检测到'} · ${status.dependenciesInstalled ? 'MCP 依赖已就绪' : '缺少 node_modules'} · 后端 ${status.apiOrigin}`
                      : loadingStatus
                      ? '正在探测本机 Node.js 与 AI 客户端配置…'
                      : statusError || '点击右侧刷新环境状态'
                  }
                >
                  <div className="sc-ai-inline-actions">
                    <button
                      type="button"
                      className="btn sm"
                      disabled={loadingStatus}
                      onClick={() => void loadStatus()}
                    >
                      {loadingStatus ? '探测中…' : '刷新状态'}
                    </button>
                    {status?.localConnectAvailable && (
                      <button
                        type="button"
                        className="btn pri sm"
                        disabled={probing || !status.nodeAvailable || !status.dependenciesInstalled}
                        onClick={() => void handleProbe()}
                      >
                        {probing ? '握手中…' : '实测握手'}
                      </button>
                    )}
                  </div>
                </SettingsRow>

                {probeResult && (
                  <div
                    className={`sc-ai-banner ${probeResult.ok ? 'is-ok' : 'is-err'}`}
                    role="status"
                  >
                    <strong>{probeResult.message}</strong>
                    {probeResult.sampleTools.length > 0 && (
                      <span className="num">
                        示例工具：{probeResult.sampleTools.join('、')}…
                      </span>
                    )}
                  </div>
                )}

                <div
                  id="cfg-row-ai-mcp-presets"
                  className={`sc-ai-presets-wrap ${
                    highlightedRowId === 'cfg-row-ai-mcp-presets' ? 'sc-search-results-card' : ''
                  }`}
                >
                  <div className="sc-ai-presets-head">
                    <strong>AI 工具权限档位</strong>
                    <span className="mp-cfg-row-desc">
                      安全红线：AI 绝不直接锁库、报工或出库（服务端 403 硬拦截），排产草案需人工在工作台确认
                    </span>
                  </div>
                  <div className="sc-ai-preset-grid">
                    {MCP_HOST_PRESETS.map((preset) => (
                      <button
                        key={preset.id}
                        type="button"
                        className={`sc-ai-preset-chip ${presetId === preset.id ? 'is-active' : ''}`}
                        onClick={() => handleSelectPreset(preset)}
                      >
                        <div className="sc-ai-preset-top">
                          <span>{preset.label}</span>
                          <span className="tag kind">{preset.badge}</span>
                        </div>
                        <small>{preset.description}</small>
                      </button>
                    ))}
                  </div>
                </div>
              </SettingsGroupCard>

              {mode === 'local' ? (
                <SettingsGroupCard
                  id="cfg-row-ai-mcp-clients"
                  title="本机 AI 客户端一键接入"
                  titleId="cfg-group-ai-mcp-clients"
                  className={highlightedRowId === 'cfg-row-ai-mcp-clients' ? 'sc-search-results-card' : ''}
                  badge={<span className="sc-state-chip">stdio 本地进程 · 不经过公网</span>}
                >
                  {status && !status.localConnectAvailable && (
                    <div className="sc-ai-banner is-warn" role="status">
                      <strong>当前无法直接写入本机客户端配置</strong>
                      <span>{status.localConnectDisabledReason}</span>
                    </div>
                  )}

                  {lastActionNotice && (
                    <div
                      className={`sc-ai-banner ${lastActionNotice.kind === 'ok' ? 'is-ok' : 'is-err'}`}
                      role="status"
                    >
                      <strong>{lastActionNotice.title}</strong>
                      {lastActionNotice.detail && <span>{lastActionNotice.detail}</span>}
                    </div>
                  )}

                  <div className="sc-ai-client-list">
                    {(status?.clients || []).map((client) => {
                      const isExpanded = expandedClientId === client.id;
                      const isBusy = busyClientId === client.id;
                      const snippet = generateMcpClientConfig({
                        client: toCatalogClientKind(client.id),
                        apiUrl: status?.apiOrigin || 'http://127.0.0.1:8080',
                        repoPath: status?.repoRoot || '',
                        flags,
                        authEnabled: Boolean(status?.authEnabled),
                        revealToken: false
                      });

                      return (
                        <div
                          key={client.id}
                          className={`sc-ai-client-card ${client.connected ? 'is-connected' : ''}`}
                        >
                          <div className="sc-ai-client-main">
                            <div className="sc-ai-client-info">
                              <div className="sc-ai-client-title-row">
                                <strong>{client.label}</strong>
                                <span
                                  className={`sc-state-chip ${
                                    client.connected
                                      ? client.enabled
                                        ? 'ok'
                                        : 'warn'
                                      : ''
                                  }`}
                                >
                                  {client.connected
                                    ? client.enabled
                                      ? '已连接'
                                      : '已配置（客户端内已禁用）'
                                    : client.clientDetected
                                    ? '已检测到客户端 · 未连接'
                                    : '未检测到目录 · 可直接创建'}
                                </span>
                                {client.connected && client.configuredFlags && (
                                  <span className="mp-cfg-sub-pill">
                                    {summarizeFlagsLabel(client.configuredFlags)}
                                  </span>
                                )}
                                {client.connected && !client.entryMatchesCurrentRepo && (
                                  <span className="sc-state-chip warn">指向其他目录，建议同步</span>
                                )}
                              </div>
                              <code className="sc-ai-client-path num">{client.configPath}</code>
                            </div>

                            <div className="sc-ai-inline-actions">
                              <button
                                type="button"
                                className="btn sm"
                                onClick={() =>
                                  setExpandedClientId(isExpanded ? null : client.id)
                                }
                              >
                                {isExpanded ? '收起配置' : '查看配置'}
                              </button>
                              {client.connected ? (
                                <>
                                  <button
                                    type="button"
                                    className="btn pri sm"
                                    disabled={isBusy || !status?.localConnectAvailable}
                                    onClick={() => void handleConnect(client)}
                                  >
                                    {isBusy ? '同步中…' : '同步配置'}
                                  </button>
                                  <button
                                    type="button"
                                    className="btn sm"
                                    disabled={isBusy || !status?.localConnectAvailable}
                                    onClick={() => void handleDisconnect(client)}
                                  >
                                    断开
                                  </button>
                                </>
                              ) : (
                                <button
                                  type="button"
                                  className="btn pri sm"
                                  disabled={
                                    isBusy ||
                                    !status?.localConnectAvailable ||
                                    !status?.entryScriptExists
                                  }
                                  onClick={() => void handleConnect(client)}
                                >
                                  {isBusy ? '连接中…' : '一键连接'}
                                </button>
                              )}
                            </div>
                          </div>

                          {isExpanded && (
                            <div className="sc-ai-client-preview">
                              <div className="sc-ai-preview-head">
                                <span className="num">
                                  格式：{snippet.format} · 路径：{client.configPath}
                                </span>
                                <button
                                  type="button"
                                  className="btn sm"
                                  onClick={() =>
                                    void handleCopyText(snippet.configText, `${client.label} 配置`)
                                  }
                                >
                                  复制配置
                                </button>
                              </div>
                              <pre className="sc-ai-code-pre num">{snippet.configText}</pre>
                            </div>
                          )}
                        </div>
                      );
                    })}
                  </div>
                </SettingsGroupCard>
              ) : (
                <SettingsGroupCard
                  id="cfg-row-ai-mcp-cloud"
                  title="云端服务器接入（Streamable HTTP）"
                  titleId="cfg-group-ai-mcp-cloud"
                  className={highlightedRowId === 'cfg-row-ai-mcp-cloud' ? 'sc-search-results-card' : ''}
                  badge={<span className="sc-state-chip ok">HTTPS + Bearer 双令牌</span>}
                >
                  <SettingsRow
                    htmlFor="cfg-cloud-mcp-url"
                    label="云端 MCP 服务端点 URL"
                    description="后续部署到云服务器后，通过 Caddy/Nginx 反向代理 /mcp（默认端口 3080）"
                  >
                    <input
                      id="cfg-cloud-mcp-url"
                      type="text"
                      className="field num"
                      style={{ width: 290 }}
                      value={cloudEndpoint}
                      onChange={(e) => setCloudEndpoint(e.target.value)}
                      placeholder="https://cutplan.example.com/mcp"
                    />
                  </SettingsRow>

                  <SettingsRow
                    htmlFor="cfg-cloud-mcp-token"
                    label="MCP 网关令牌（MCP_API_TOKEN）"
                    description="至少 16 位随机密钥，用于保护公网/内网 /mcp 接入端点"
                  >
                    <div className="sc-ai-inline-actions">
                      <input
                        id="cfg-cloud-mcp-token"
                        type={revealCloudTokens ? 'text' : 'password'}
                        className="field num"
                        style={{ width: 195 }}
                        value={cloudMcpToken}
                        onChange={(e) => setCloudMcpToken(e.target.value)}
                      />
                      <button
                        type="button"
                        className="btn sm"
                        onClick={() => setCloudMcpToken(generateSecretHex(16))}
                      >
                        重新生成
                      </button>
                    </div>
                  </SettingsRow>

                  <SettingsRow
                    htmlFor="cfg-cloud-agent-token"
                    label="业务 Agent 令牌（X-Cutting-Agent-Token）"
                    description="当云端开启企业认证（cutdemo.auth.enabled=true）时必须透传"
                  >
                    <div className="sc-ai-inline-actions">
                      <input
                        id="cfg-cloud-agent-token"
                        type={revealCloudTokens ? 'text' : 'password'}
                        className="field num"
                        style={{ width: 195 }}
                        value={cloudAgentToken}
                        onChange={(e) => setCloudAgentToken(e.target.value)}
                        placeholder="可留空或一键签发"
                      />
                      <button
                        type="button"
                        className="btn sm"
                        disabled={issuingCloudToken}
                        onClick={() => void handleIssueCloudAgentToken()}
                      >
                        {issuingCloudToken ? '签发中…' : '一键签发'}
                      </button>
                    </div>
                  </SettingsRow>

                  <div className="sc-ai-cloud-panel">
                    <div className="sc-ai-preview-head">
                      <div className="sc-ai-inline-actions">
                        <label htmlFor="cfg-cloud-client-select" className="mp-cfg-row-label">
                          客户端远程配置：
                        </label>
                        <select
                          id="cfg-cloud-client-select"
                          className="field"
                          style={{ width: 150 }}
                          value={cloudClient}
                          onChange={(e) => setCloudClient(e.target.value as McpCloudClientKind)}
                        >
                          {CLOUD_CLIENT_OPTIONS.map((opt) => (
                            <option key={opt.id} value={opt.id}>
                              {opt.label}
                            </option>
                          ))}
                        </select>
                      </div>
                      <div className="sc-ai-inline-actions">
                        <button
                          type="button"
                          className="btn sm"
                          onClick={() => setRevealCloudTokens((v) => !v)}
                        >
                          {revealCloudTokens ? '掩码令牌' : '显示明文'}
                        </button>
                        <button
                          type="button"
                          className="btn pri sm"
                          onClick={() =>
                            void handleCopyText(cloudGenerated.configText, '云端客户端配置')
                          }
                        >
                          复制 {cloudGenerated.format}
                        </button>
                      </div>
                    </div>

                    {cloudGenerated.warnings.map((w) => (
                      <div key={w} className="sc-ai-banner is-warn">
                        <span>{w}</span>
                      </div>
                    ))}

                    <pre className="sc-ai-code-pre num">{cloudGenerated.configText}</pre>

                    <details className="mp-cfg-fold">
                      <summary>查看云端服务器启动命令（MCP_TRANSPORT=http）</summary>
                      <div className="sc-ai-fold-body">
                        <pre className="sc-ai-code-pre num">{cloudServerCommand}</pre>
                        <button
                          type="button"
                          className="btn sm"
                          onClick={() => void handleCopyText(cloudServerCommand, '服务端启动命令')}
                        >
                          复制服务端启动命令
                        </button>
                      </div>
                    </details>
                  </div>
                </SettingsGroupCard>
              )}

              <SettingsGroupCard title="进阶工具目录与工作台草案" titleId="cfg-group-ai-mcp-hub-link">
                <SettingsRow
                  label="AI 协作与 MCP 全景中心（#/ai-hub）"
                  description="查看全部 25 个 MCP 工具入参边界、直接复制实战提示词并管理待确认 AI 草案"
                >
                  <a
                    href="#/ai-hub"
                    className="btn sm"
                    onClick={() => onClose()}
                  >
                    打开 AI 协同中心 →
                  </a>
                </SettingsRow>
              </SettingsGroupCard>
            </>
          )}
        </div>
      </div>
    </div>
  );
};
