import React, { useEffect, useMemo, useState } from 'react';
import { CodeBadge, SegmentedControl } from '../../components/ui/MagpiePrimitives';
import { toast } from '../../lib/core/util.js';
import type { AuthSession } from '../../utils/authClient';
import {
  MCP_CLIENTS,
  MCP_HOST_PRESETS,
  McpClientKind,
  McpHostFlags,
  McpPresetId,
  generateMcpClientConfig
} from '../../utils/mcpCatalog';
import { canIssueAllAgents, canManageMyAgents } from '../../utils/rbacPermissions';
import {
  AGENT_SCOPE_OPTIONS,
  issueAgent,
  issueMyAgent
} from '../../utils/securityApi';
import {
  LocalMcpClientId,
  LocalMcpStatusView,
  connectLocalMcpClient,
  fetchLocalMcpStatus
} from '../../utils/mcpLocalApi';

const REPO_PATH_STORAGE_KEY = 'cutplan.aihub.repoPath';

export interface AiHubConnectionWizardProps {
  auth?: AuthSession;
  flags: McpHostFlags;
  onChangeFlags: (next: McpHostFlags) => void;
}

function defaultLoopbackUrl(): string {
  if (typeof window !== 'undefined' && window.location) {
    const port = window.location.port ? `:${window.location.port}` : '';
    const host = window.location.hostname;
    if (host === '127.0.0.1' || host === '[::1]') {
      return `${window.location.protocol}//${host}${port}`;
    }
    return `http://127.0.0.1${port || ':8080'}`;
  }
  return 'http://127.0.0.1:8080';
}

function generateSuggestedMcpSecret(): string {
  const bytes = new Uint8Array(12);
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    crypto.getRandomValues(bytes);
  } else {
    for (let i = 0; i < bytes.length; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

function loadSavedRepoPath(): string {
  try {
    return localStorage.getItem(REPO_PATH_STORAGE_KEY) || 'F:/Github/CurDemoTwo';
  } catch {
    return 'F:/Github/CurDemoTwo';
  }
}

export const AiHubConnectionWizard: React.FC<AiHubConnectionWizardProps> = ({
  auth,
  flags,
  onChangeFlags
}) => {
  const [client, setClient] = useState<McpClientKind>('codex');
  const [apiUrl, setApiUrl] = useState<string>(() => defaultLoopbackUrl());
  const [repoPath, setRepoPath] = useState<string>(() => loadSavedRepoPath());
  const [presetId, setPresetId] = useState<McpPresetId>('copilot-recommended');

  const [agentToken, setAgentToken] = useState('');
  const [revealToken, setRevealToken] = useState(false);
  const [httpPort, setHttpPort] = useState('3080');
  const [mcpApiToken, setMcpApiToken] = useState<string>(() => generateSuggestedMcpSecret());

  const [issueName, setIssueName] = useState('排产副驾驶');
  const [issueChannel, setIssueChannel] = useState<'my' | 'admin'>('my');
  const [issueScopes, setIssueScopes] = useState<string[]>([
    'DEMAND_READ',
    'INVENTORY_READ',
    'PLAN_COMPUTE',
    'DRAFT_WRITE'
  ]);
  const [issuing, setIssuing] = useState(false);
  const [issueError, setIssueError] = useState('');
  const [issuedMeta, setIssuedMeta] = useState<{ agentId: string; owner: string } | null>(null);
  const [localStatus, setLocalStatus] = useState<LocalMcpStatusView | null>(null);
  const [directConnecting, setDirectConnecting] = useState(false);

  useEffect(() => {
    try {
      localStorage.setItem(REPO_PATH_STORAGE_KEY, repoPath);
    } catch {
      // 忽略本地存储异常
    }
  }, [repoPath]);

  useEffect(() => {
    if (!canManageMyAgents(auth)) return;
    let cancelled = false;
    fetchLocalMcpStatus()
      .then((data) => {
        if (cancelled) return;
        setLocalStatus(data);
        if (data.repoRoot && !localStorage.getItem(REPO_PATH_STORAGE_KEY)) {
          setRepoPath(data.repoRoot);
        }
        if (data.apiOrigin) {
          setApiUrl(data.apiOrigin);
        }
      })
      .catch(() => {
        // 离线或无权时保持手动配置
      });
    return () => {
      cancelled = true;
    };
  }, [auth]);

  const canMyAgent = canManageMyAgents(auth);
  const canAdminAgent = canIssueAllAgents(auth);
  const authEnabled = Boolean(auth?.enabled);

  const generated = useMemo(
    () =>
      generateMcpClientConfig({
        client,
        apiUrl,
        repoPath,
        flags,
        authEnabled,
        agentToken,
        revealToken,
        httpPort: Number(httpPort) || 3080,
        mcpApiToken
      }),
    [client, apiUrl, repoPath, flags, authEnabled, agentToken, revealToken, httpPort, mcpApiToken]
  );

  const handleSelectPreset = (preset: (typeof MCP_HOST_PRESETS)[number]) => {
    setPresetId(preset.id);
    onChangeFlags({ ...preset.flags });
  };

  const handleToggleFlag = (key: keyof McpHostFlags) => {
    onChangeFlags({ ...flags, [key]: !flags[key] });
  };

  const handleToggleScope = (scope: string) => {
    setIssueScopes((prev) =>
      prev.includes(scope) ? prev.filter((item) => item !== scope) : [...prev, scope]
    );
  };

  const handleQuickIssueAgent = async () => {
    if (issuing || !canMyAgent) return;
    if (issueScopes.length === 0) {
      setIssueError('请至少选择一个 Agent 作用域（Scopes）');
      return;
    }
    setIssuing(true);
    setIssueError('');
    try {
      const payload = {
        name: issueName.trim() || '排产副驾驶',
        scopes: issueScopes,
        description: `AI 协同中心向导签发（${client.toUpperCase()}）`,
        ttlHours: 720
      };
      let res;
      if (issueChannel === 'admin' && canAdminAgent) {
        res = await issueAgent(payload);
      } else {
        try {
          res = await issueMyAgent(payload);
        } catch (err: any) {
          if ((err?.status === 404 || err?.status === 405) && canAdminAgent) {
            res = await issueAgent(payload);
          } else {
            throw err;
          }
        }
      }
      setAgentToken(res.token);
      setRevealToken(true);
      setIssuedMeta({ agentId: res.agent.agentId, owner: res.agent.ownerUsername });
      toast(`已签发 ${res.agent.agentId} 并自动注入配置`);
    } catch (err: any) {
      setIssueError(err?.message || '签发 Agent 令牌失败');
    } finally {
      setIssuing(false);
    }
  };

  const copyText = async (text: string, label: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast(`已复制${label}`);
    } catch {
      toast(`自动复制失败，请手动选中复制${label}`);
    }
  };

  const mappedLocalClientId: LocalMcpClientId | null =
    client === 'codex' ||
    client === 'claude-code' ||
    client === 'workbuddy' ||
    client === 'cursor'
      ? client
      : client === 'claude'
      ? 'claude-desktop'
      : null;

  const handleDirectLocalConnect = async () => {
    if (!mappedLocalClientId || directConnecting || !localStatus?.localConnectAvailable) return;
    setDirectConnecting(true);
    try {
      const res = await connectLocalMcpClient({
        clientId: mappedLocalClientId,
        flags,
        agentToken: agentToken.trim() || undefined,
        autoIssueToken: true,
        apiUrl,
        preserveExistingTokenWhenBlank: true
      });
      toast(`${res.message}（${res.restartHint}）`);
      const next = await fetchLocalMcpStatus();
      setLocalStatus(next);
    } catch (err: any) {
      toast(err?.message || '写入本机配置失败', true);
    } finally {
      setDirectConnecting(false);
    }
  };

  return (
    <section className="aihub-wizard-grid" aria-label="4 步连接外部智能体向导">
      {/* 左列：Step 1 - 3 */}
      <div className="box aihub-card">
        <div className="sec-card-head">
          <div>
            <h2>4 步接入外部 AI 智能体</h2>
            <span className="muted" style={{ fontSize: 12 }}>
              选择客户端 → 校验回环地址与宿主开关 → 签发/注入令牌 → 一键复制运行
            </span>
          </div>
          <span className="tag kind num">Node 22+ · stdio / HTTP</span>
        </div>

        {/* Step 1 */}
        <div className="aihub-step-block">
          <div className="aihub-step-title">
            <span className="aihub-step-num num">1</span>
            <span>选择您的 MCP 客户端</span>
          </div>
          <SegmentedControl<McpClientKind>
            ariaLabel="MCP 客户端类型"
            size="sm"
            value={client}
            onChange={setClient}
            options={MCP_CLIENTS.map((item) => ({
              value: item.id,
              label: item.label,
              title: item.description
            }))}
          />
        </div>

        {/* Step 2 */}
        <div className="aihub-step-block">
          <div className="aihub-step-title">
            <span className="aihub-step-num num">2</span>
            <span>确认本机服务地址与 4 档宿主开关</span>
          </div>
          <div className="aihub-form-grid">
            <div className="sec-field-group">
              <label htmlFor="aihub-api-url">后端服务地址（CUTTING_API_URL）</label>
              <input
                id="aihub-api-url"
                type="text"
                className="field num"
                value={apiUrl}
                onChange={(e) => setApiUrl(e.target.value)}
                placeholder="http://127.0.0.1:8080"
              />
            </div>
            <div className="sec-field-group">
              <label htmlFor="aihub-repo-path">本机仓库目录路径（仅浏览器本地记忆）</label>
              <input
                id="aihub-repo-path"
                type="text"
                className="field num"
                value={repoPath}
                onChange={(e) => setRepoPath(e.target.value)}
                placeholder="F:/Github/CurDemoTwo"
              />
            </div>
          </div>

          <div className="aihub-preset-row">
            {MCP_HOST_PRESETS.map((preset) => (
              <button
                key={preset.id}
                type="button"
                className={`aihub-preset-btn ${presetId === preset.id ? 'is-active' : ''}`}
                onClick={() => handleSelectPreset(preset)}
              >
                <div className="aihub-preset-head">
                  <span>{preset.label}</span>
                  <span className="tag kind">{preset.badge}</span>
                </div>
                <span className="aihub-preset-desc">{preset.description}</span>
              </button>
            ))}
          </div>

          <div className="aihub-flag-grid">
            <label className="aihub-flag-item">
              <input
                type="checkbox"
                checked={flags.businessRead}
                onChange={() => handleToggleFlag('businessRead')}
              />
              <div>
                <strong className="num">BUSINESS_READ</strong>
                <small>需求池、可用母卷/料头与对比分析</small>
              </div>
            </label>
            <label className="aihub-flag-item">
              <input
                type="checkbox"
                checked={flags.compute}
                onChange={() => handleToggleFlag('compute')}
              />
              <div>
                <strong className="num">COMPUTE</strong>
                <small>纯计算排料试排（不写库存）</small>
              </div>
            </label>
            <label className="aihub-flag-item">
              <input
                type="checkbox"
                checked={flags.allowDraftScheme}
                onChange={() => handleToggleFlag('allowDraftScheme')}
              />
              <div>
                <strong className="num">ALLOW_DRAFT_SCHEME</strong>
                <small>保存/作废持久化待审批草案</small>
              </div>
            </label>
            <label className="aihub-flag-item">
              <input
                type="checkbox"
                checked={flags.allowDemandWrite}
                onChange={() => handleToggleFlag('allowDemandWrite')}
              />
              <div>
                <strong className="num">ALLOW_DEMAND_WRITE</strong>
                <small>创建/合并待排需求任务（不扣库存）</small>
              </div>
            </label>
          </div>
        </div>

        {/* Step 3 */}
        <div className="aihub-step-block">
          <div className="aihub-step-title">
            <span className="aihub-step-num num">3</span>
            <span>联动当前认证与 Agent 令牌注入</span>
            <span className={`tag ${authEnabled ? 'kind' : 'ok'}`}>
              {authEnabled ? '企业 RBAC 已开启' : '本机免登沙盒'}
            </span>
          </div>

          <div className="aihub-token-box">
            {!authEnabled && (
              <p className="muted" style={{ margin: 0, fontSize: 11.5, lineHeight: 1.5 }}>
                当前为本机免登沙盒（<code>cutdemo.auth.enabled=false</code>），无需令牌即可直接连接；
                若计划切换企业认证模式，可在此预签发或粘贴 <code>CUTTING_AGENT_TOKEN</code>。
              </p>
            )}

            <div className="aihub-form-grid">
              <div className="sec-field-group">
                <label htmlFor="aihub-agent-token">CUTTING_AGENT_TOKEN（可选/自动注入）</label>
                <div style={{ display: 'flex', gap: 6 }}>
                  <input
                    id="aihub-agent-token"
                    type={revealToken ? 'text' : 'password'}
                    className="field num"
                    value={agentToken}
                    onChange={(e) => setAgentToken(e.target.value)}
                    placeholder="粘贴或点击下方一键签发"
                  />
                  <button
                    type="button"
                    className="btn sm"
                    onClick={() => setRevealToken((v) => !v)}
                  >
                    {revealToken ? '隐藏' : '明文'}
                  </button>
                </div>
              </div>

              {client === 'http' ? (
                <div className="sec-field-group">
                  <label htmlFor="aihub-http-port">HTTP 端口与服务令牌</label>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <input
                      id="aihub-http-port"
                      type="number"
                      className="field num"
                      style={{ width: 90 }}
                      value={httpPort}
                      onChange={(e) => setHttpPort(e.target.value)}
                    />
                    <button
                      type="button"
                      className="btn sm"
                      onClick={() => setMcpApiToken(generateSuggestedMcpSecret())}
                    >
                      轮换 MCP_API_TOKEN
                    </button>
                  </div>
                </div>
              ) : (
                <div className="sec-field-group">
                  <label htmlFor="aihub-agent-name">快捷签发名称</label>
                  <input
                    id="aihub-agent-name"
                    type="text"
                    className="field"
                    value={issueName}
                    onChange={(e) => setIssueName(e.target.value)}
                    placeholder="排产副驾驶"
                  />
                </div>
              )}
            </div>

            {canMyAgent ? (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
                  {AGENT_SCOPE_OPTIONS.map((opt) => (
                    <label
                      key={opt.value}
                      style={{
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: 4,
                        fontSize: 11,
                        padding: '3px 7px',
                        borderRadius: 6,
                        border: '1px solid var(--cp-border)',
                        background: 'var(--cp-surface)',
                        cursor: 'pointer'
                      }}
                    >
                      <input
                        type="checkbox"
                        checked={issueScopes.includes(opt.value)}
                        onChange={() => handleToggleScope(opt.value)}
                      />
                      <span className="num">{opt.value}</span>
                    </label>
                  ))}
                </div>

                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  {canAdminAgent && (
                    <select
                      aria-label="签发接口通道"
                      className="field"
                      style={{ width: 170 }}
                      value={issueChannel}
                      onChange={(e) => setIssueChannel(e.target.value as 'my' | 'admin')}
                    >
                      <option value="my">个人自助 (/auth/my-agents)</option>
                      <option value="admin">管理员台账 (/v2/agents)</option>
                    </select>
                  )}
                  <button
                    type="button"
                    className="btn pri sm"
                    disabled={issuing}
                    onClick={() => void handleQuickIssueAgent()}
                  >
                    {issuing ? '正在签发…' : '一键签发并注入令牌'}
                  </button>
                  {issuedMeta && (
                    <span className="tag ok num">
                      已注入 {issuedMeta.agentId} ({issuedMeta.owner})
                    </span>
                  )}
                </div>
                {issueError && (
                  <div className="sec-feedback is-err" role="alert">
                    <span>{issueError}</span>
                  </div>
                )}
              </div>
            ) : (
              <div className="sec-feedback is-warn" role="status">
                <span>
                  当前角色无自助签发 Agent 令牌权限，请联系管理员（ADMIN）或排产计划员（PLANNER）签发后粘贴至上方输入框。
                </span>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* 右列：Step 4 输出配置与自检 */}
      <div className="box aihub-card">
        <div className="sec-card-head">
          <div>
            <div className="aihub-step-title">
              <span className="aihub-step-num num">4</span>
              <span>一键复制配置与自检命令</span>
            </div>
            <span className="muted num" style={{ fontSize: 11.5 }}>
              建议配置文件位置：{generated.configPathHint}
            </span>
          </div>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            {mappedLocalClientId && localStatus?.localConnectAvailable && (
              <button
                type="button"
                className="btn pri sm"
                disabled={directConnecting}
                onClick={() => void handleDirectLocalConnect()}
              >
                {directConnecting ? '写入中…' : '一键直连写入本机配置'}
              </button>
            )}
            <a href="#/settings/ai-mcp" className="btn sm">
              在设置中管理连接
            </a>
            <button
              type="button"
              className="btn sm"
              onClick={() => setRevealToken((v) => !v)}
            >
              {revealToken ? '掩码令牌' : '明文令牌'}
            </button>
            <button
              type="button"
              className="btn pri sm"
              data-testid="aihub-copy-config-btn"
              onClick={() => void copyText(generated.configText, '客户端配置')}
            >
              一键复制 {generated.format}
            </button>
          </div>
        </div>

        {generated.warnings.map((warnText) => (
          <div key={warnText} className="sec-feedback is-warn" role="alert">
            <span>{warnText}</span>
          </div>
        ))}

        <pre className="aihub-code-pre" data-testid="aihub-generated-config">
          {generated.configText}
        </pre>

        <div className="aihub-step-block">
          <div className="aihub-step-title">
            <span>接入后自检命令</span>
            <CodeBadge>{generated.normalizedOrigin}</CodeBadge>
          </div>
          {generated.checkCommands.map((cmd, idx) => (
            <div key={cmd} className="aihub-check-item">
              <code title={cmd}>{cmd}</code>
              <button
                type="button"
                className="btn sm"
                onClick={() => void copyText(cmd, `自检命令 #${idx + 1}`)}
              >
                复制
              </button>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
};
