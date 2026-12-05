import React, { useCallback, useEffect, useMemo, useState } from 'react';
import '../styles/theme-magpie-settings.css';
import { toast } from '../lib/core/util.js';
import { useStudioSettingsStore } from '../store/selectors';
import {
  StudioAccentColor,
  StudioThemeMode,
  applyAccentToDocument,
  applyThemeToDocument
} from '../store/studioSettings';
import type { SettingsTabId } from '../store/studioSettings';
import { AuthSession, clearAuthToken, roleDisplayName } from '../utils/authClient';
import {
  canIssueAllAgents,
  canManageMyAgents,
  canPerformAction,
  getRoleCapabilityMatrix
} from '../utils/rbacPermissions';
import {
  AGENT_SCOPE_OPTIONS,
  AgentCredentialView,
  IssueAgentResult,
  canAccessAdminSecurity,
  changeOwnPassword,
  issueAgent,
  issueMyAgent,
  listAgents,
  listMyAgents,
  revokeAgent,
  revokeMyAgent
} from '../utils/securityApi';
import { CodeBadge } from './ui/MagpiePrimitives';
import {
  AccentColorPicker,
  BinarySegmented,
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from './ui/SettingsPrimitives';

export interface AccountProfilePanelProps {
  auth: AuthSession;
  onLogout: () => Promise<void> | void;
  onRefreshAuth?: () => Promise<void>;
  onOpenSettingsTab?: (tab?: SettingsTabId) => void;
  layout?: 'grid' | 'stack';
}

function formatExpiryCountdown(expiresAt?: string): string {
  if (!expiresAt) return '企业会话长期有效';
  const target = Date.parse(expiresAt);
  if (!Number.isFinite(target)) return expiresAt;
  const diffMin = Math.round((target - Date.now()) / 60000);
  const formatted = new Date(target).toLocaleString('zh-CN', { hour12: false });
  if (diffMin <= 0) return `${formatted}（已到期）`;
  const h = Math.floor(diffMin / 60);
  const m = diffMin % 60;
  return `${formatted}（剩余 ${h > 0 ? `${h} 小时 ` : ''}${m} 分钟）`;
}

export const AccountProfilePanel: React.FC<AccountProfilePanelProps> = ({
  auth,
  onLogout,
  onRefreshAuth,
  onOpenSettingsTab
}) => {
  const { settings, updateStudioSettings } = useStudioSettingsStore();
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [feedback, setFeedback] = useState<{ kind: 'err' | 'ok'; text: string } | null>(null);

  // 个人 AI Agent 凭据状态
  const [myAgents, setMyAgents] = useState<AgentCredentialView[]>([]);
  const [agentsLoading, setAgentsLoading] = useState(false);
  const [agentsNotice, setAgentsNotice] = useState('');
  const [agentName, setAgentName] = useState('个人排产助手');
  const [agentScopes, setAgentScopes] = useState<string[]>([
    'DEMAND_READ',
    'INVENTORY_READ',
    'PLAN_COMPUTE',
    'DRAFT_WRITE'
  ]);
  const [issuingAgent, setIssuingAgent] = useState(false);
  const [issuedResult, setIssuedResult] = useState<IssueAgentResult | null>(null);

  const isAgent = String(auth.actorType || 'USER').toUpperCase() === 'AGENT';
  const canChangePassword = auth.enabled && auth.authenticated && !isAgent;
  const adminVisible = canAccessAdminSecurity(auth);
  const canManagePersonalAgents = canManageMyAgents(auth);
  const canFallbackAdminAgents = canIssueAllAgents(auth);
  const roleText = roleDisplayName(auth.role);
  const displayName = !auth.enabled
    ? '本地免登沙盒'
    : auth.displayName || auth.username || '操作员';
  const avatarChar = !auth.enabled ? 'S' : (auth.displayName || auth.username || 'L').slice(0, 1).toUpperCase();
  const roleTone = isAgent ? 'agent' : String(auth.role || 'ADMIN').toLowerCase();

  const capabilityRows = useMemo(() => {
    const matrix = getRoleCapabilityMatrix();
    return matrix.map((row) => {
      const allowed = canPerformAction(auth, row.domain);
      let badgeLabel = allowed ? '允许' : '无权 (403)';
      let badgeTone: 'ok' | 'warn' | 'err' = allowed ? 'ok' : 'err';
      if (isAgent && row.domain === 'READ_ONLY' && allowed) {
        badgeLabel = '按 Scopes 只读';
        badgeTone = 'warn';
      }
      return { ...row, allowed, badgeLabel, badgeTone };
    });
  }, [auth, isAgent]);

  const formattedExpiry = auth.enabled
    ? formatExpiryCountdown(auth.expiresAt)
    : '本地免登运行中（无服务端过期限制）';

  const loadMyAgents = useCallback(async () => {
    if (!canManagePersonalAgents) return;
    setAgentsLoading(true);
    setAgentsNotice('');
    try {
      const items = await listMyAgents();
      setMyAgents(items);
    } catch (err: any) {
      if ((err?.status === 404 || err?.status === 405) && canFallbackAdminAgents) {
        try {
          const all = await listAgents();
          setMyAgents(all);
        } catch (fallbackErr: any) {
          setAgentsNotice(fallbackErr?.message || '读取 Agent 凭据失败');
        }
      } else {
        setAgentsNotice(err?.message || '读取个人 Agent 凭据失败');
      }
    } finally {
      setAgentsLoading(false);
    }
  }, [canManagePersonalAgents, canFallbackAdminAgents]);

  useEffect(() => {
    if (canManagePersonalAgents) {
      void loadMyAgents();
    }
  }, [canManagePersonalAgents, loadMyAgents]);

  const handlePasswordSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (submitting || !canChangePassword) return;
    setFeedback(null);

    if (!currentPassword) {
      setFeedback({ kind: 'err', text: '请输入当前密码' });
      return;
    }
    if (newPassword.length < 6) {
      setFeedback({ kind: 'err', text: '新密码长度不能少于 6 位' });
      return;
    }
    if (newPassword !== confirmPassword) {
      setFeedback({ kind: 'err', text: '两次输入的新密码不一致，请核对' });
      return;
    }
    if (newPassword === currentPassword) {
      setFeedback({ kind: 'err', text: '新密码不能与当前密码相同' });
      return;
    }

    setSubmitting(true);
    try {
      await changeOwnPassword(currentPassword, newPassword);
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      clearAuthToken();
      toast('密码修改成功，旧令牌已吊销，请使用新密码重新登录');
      await onLogout();
    } catch (err: any) {
      setFeedback({
        kind: 'err',
        text: err?.message || '修改密码失败，请核对当前密码'
      });
    } finally {
      setSubmitting(false);
    }
  };

  const handleRefresh = async () => {
    if (!onRefreshAuth || refreshing) return;
    setRefreshing(true);
    try {
      await onRefreshAuth();
      toast('会话与权限状态已同步');
    } finally {
      setRefreshing(false);
    }
  };

  const handleIssueMyAgent = async () => {
    if (issuingAgent || !canManagePersonalAgents) return;
    if (agentScopes.length === 0) {
      setAgentsNotice('请至少勾选一项 Agent 作用域');
      return;
    }
    setIssuingAgent(true);
    setAgentsNotice('');
    try {
      const payload = {
        name: agentName.trim() || '个人排产助手',
        scopes: agentScopes,
        description: `个人中心自助签发 (${auth.username})`,
        ttlHours: 720
      };
      let res: IssueAgentResult;
      try {
        res = await issueMyAgent(payload);
      } catch (err: any) {
        if ((err?.status === 404 || err?.status === 405) && canFallbackAdminAgents) {
          res = await issueAgent(payload);
        } else {
          throw err;
        }
      }
      setIssuedResult(res);
      toast(`已签发个人 Agent 凭据 ${res.agent.agentId}`);
      await loadMyAgents();
    } catch (err: any) {
      setAgentsNotice(err?.message || '签发个人 Agent 凭据失败');
    } finally {
      setIssuingAgent(false);
    }
  };

  const handleRevokePersonalAgent = async (agentId: string) => {
    try {
      try {
        await revokeMyAgent(agentId, '个人中心自助吊销');
      } catch (err: any) {
        if ((err?.status === 404 || err?.status === 405) && canFallbackAdminAgents) {
          await revokeAgent(agentId, '管理员于个人中心吊销');
        } else {
          throw err;
        }
      }
      toast(`已吊销凭据 ${agentId}`);
      await loadMyAgents();
    } catch (err: any) {
      setAgentsNotice(err?.message || '吊销凭据失败');
    }
  };

  const copyToken = async (token: string) => {
    try {
      await navigator.clipboard.writeText(token);
      toast('已复制 Agent 令牌');
    } catch {
      toast('自动复制失败，请手动选中复制');
    }
  };

  return (
    <div className="mp-cfg-stream">
      {/* 卡片 1：个人资料与 6 维权限清单矩阵 */}
      <SettingsGroupCard id="profile-section-info" ariaLabelledBy="profile-info-title">
        <div className="mp-profile-hero-row">
          <div className="mp-profile-hero-left">
            <span className={`mp-account-avatar lg tone-${roleTone}`} aria-hidden="true">
              <span className="num">{avatarChar}</span>
            </span>
            <div>
              <div className="mp-profile-hero-name">
                <strong id="profile-info-title">{displayName}</strong>
                {auth.superAdmin && <span className="tag pri">超级管理员</span>}
                <span className="tag ok">{roleText}</span>
              </div>
              <div className="mp-profile-hero-sub num">
                @{auth.username || 'LOCAL'} · {auth.enabled ? '企业 RBAC 会话' : '单机免登沙盒'}
              </div>
            </div>
          </div>
          <span className={`tag ${auth.authenticated ? 'ok' : 'warn'}`}>
            {!auth.enabled ? '免登沙盒' : auth.authenticated ? '已认证在线' : '未认证'}
          </span>
        </div>

        <SettingsRow label="登录账号">
          <span className="mp-cfg-readonly-val num">{auth.username || 'LOCAL'}</span>
        </SettingsRow>

        <SettingsRow label="所属角色与主体">
          <span className="mp-cfg-readonly-val">
            {roleText}{' '}
            <span className="muted num" style={{ fontSize: 12 }}>
              ({auth.role || 'NONE'}) · {isAgent ? 'AI AGENT（受限自动化主体）' : 'USER（人工操作员）'}
            </span>
          </span>
        </SettingsRow>

        <SettingsRow label="会话有效期">
          <span className="mp-cfg-readonly-val num">{formattedExpiry}</span>
        </SettingsRow>

        <div style={{ padding: '10px 14px', borderTop: '1px solid var(--cp-divider)' }}>
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 8 }}>
            <strong style={{ fontSize: 12.5 }}>6 维我的权限清单矩阵</strong>
            <span className="muted" style={{ fontSize: 11 }}>
              与服务端 AuthSecurityFilter 鉴权规则 1:1 同步
            </span>
          </div>
          <div className="sec-table-wrap">
            <table className="t" data-testid="profile-rbac-matrix">
              <thead>
                <tr>
                  <th>业务能力域</th>
                  <th>允许操作范围</th>
                  <th>当前授权</th>
                </tr>
              </thead>
              <tbody>
                {capabilityRows.map((row) => (
                  <tr key={row.domain}>
                    <td style={{ fontWeight: 600 }}>{row.label}</td>
                    <td className="wrap muted" style={{ fontSize: 11.5 }}>{row.summary}</td>
                    <td>
                      <span className={`tag ${row.badgeTone}`}>{row.badgeLabel}</span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>

        {(auth.agentId || (auth.scopes && auth.scopes.length > 0)) && (
          <details className="mp-cfg-fold">
            <summary>查看当前自动化凭证作用域详情</summary>
            <div className="mp-cfg-fold-body">
              {auth.agentId && (
                <p>
                  Agent ID：<code className="num">{auth.agentId}</code>
                </p>
              )}
              {auth.scopes && auth.scopes.length > 0 && (
                <p>
                  授权范围：<code className="num">{auth.scopes.join(', ')}</code>
                </p>
              )}
            </div>
          </details>
        )}
      </SettingsGroupCard>

      {/* 卡片 2：个人 AI Agent 凭据一站式管理 */}
      <SettingsGroupCard
        id="profile-section-agents"
        title="个人 AI Agent 凭据"
        titleId="profile-agents-title"
        action={
          <a href="#/ai-hub" className="btn pri sm">
            前往 AI 协同中心 →
          </a>
        }
      >
        {!canManagePersonalAgents ? (
          <SettingsRow
            label="AI 助手令牌签发受限"
            description="仅系统管理员（ADMIN）或排产计划员（PLANNER）可管理个人 AI Agent 凭据"
          >
            <span className="mp-cfg-notice-inline">只读角色</span>
          </SettingsRow>
        ) : (
          <div style={{ padding: '12px 14px', display: 'flex', flexDirection: 'column', gap: 10 }}>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
              <input
                type="text"
                className="field"
                style={{ width: 170 }}
                value={agentName}
                onChange={(e) => setAgentName(e.target.value)}
                placeholder="个人排产助手"
              />
              <button
                type="button"
                className="btn pri sm"
                disabled={issuingAgent}
                onClick={() => void handleIssueMyAgent()}
              >
                {issuingAgent ? '签发中…' : '+ 签发个人 Agent 令牌'}
              </button>
              <button
                type="button"
                className="btn sm"
                disabled={agentsLoading}
                onClick={() => void loadMyAgents()}
              >
                刷新列表
              </button>
            </div>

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
                    background: 'var(--cp-surface-subtle)',
                    cursor: 'pointer'
                  }}
                >
                  <input
                    type="checkbox"
                    checked={agentScopes.includes(opt.value)}
                    onChange={() =>
                      setAgentScopes((prev) =>
                        prev.includes(opt.value)
                          ? prev.filter((x) => x !== opt.value)
                          : [...prev, opt.value]
                      )
                    }
                  />
                  <span className="num">{opt.value}</span>
                </label>
              ))}
            </div>

            {issuedResult && (
              <div className="sec-token-reveal" role="status">
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                  <strong>已签发：{issuedResult.agent.agentId}</strong>
                  <button
                    type="button"
                    className="btn pri sm"
                    onClick={() => void copyToken(issuedResult.token)}
                  >
                    复制令牌
                  </button>
                </div>
                <div className="sec-token-code">{issuedResult.token}</div>
              </div>
            )}

            {agentsNotice && (
              <div className="sec-feedback is-warn" role="status">
                <span>{agentsNotice}</span>
              </div>
            )}

            {agentsLoading ? (
              <div className="loading">正在读取我的 Agent 凭据…</div>
            ) : myAgents.length === 0 ? (
              <div className="muted" style={{ fontSize: 12 }}>
                暂无名下活跃凭据，点击上方按钮即可签发并注入 AI 客户端配置。
              </div>
            ) : (
              <div className="sec-table-wrap">
                <table className="t">
                  <thead>
                    <tr>
                      <th>Agent ID</th>
                      <th>名称</th>
                      <th>作用域</th>
                      <th>状态</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    {myAgents.map((a) => {
                      const revoked = Boolean(a.revokedAt) || !a.enabled;
                      return (
                        <tr key={a.agentId}>
                          <td><CodeBadge>{a.agentId}</CodeBadge></td>
                          <td>{a.name}</td>
                          <td className="wrap num" style={{ fontSize: 11 }}>{a.scopes.join(', ')}</td>
                          <td>
                            <span className={`tag ${revoked ? 'err' : 'ok'}`}>
                              {revoked ? '已吊销' : '有效'}
                            </span>
                          </td>
                          <td>
                            <button
                              type="button"
                              className="btn sm"
                              disabled={revoked}
                              onClick={() => void handleRevokePersonalAgent(a.agentId)}
                            >
                              {revoked ? '已吊销' : '吊销'}
                            </button>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}
      </SettingsGroupCard>

      {/* 卡片 3：个人偏好 */}
      <SettingsGroupCard
        id="profile-section-prefs"
        title="个人偏好"
        titleId="profile-prefs-title"
        action={
          onOpenSettingsTab ? (
            <button
              type="button"
              className="btn sm"
              onClick={() => onOpenSettingsTab('general')}
            >
              打开完整系统设置 →
            </button>
          ) : null
        }
      >
        <SettingsRow label="外观" description="切换浅色工业或暗色车间大屏风格">
          <SegmentedPill<StudioThemeMode>
            ariaLabel="个人偏好外观主题"
            value={settings.theme}
            options={[
              { value: 'light', label: '浅色' },
              { value: 'dark', label: '暗色' }
            ]}
            onChange={(nextTheme) => {
              applyThemeToDocument(nextTheme);
              updateStudioSettings({ ...settings, theme: nextTheme });
            }}
          />
        </SettingsRow>

        <SettingsRow label="强调色" description="自定义全站主色与高亮标识">
          <AccentColorPicker
            value={settings.accentColor}
            onChange={(nextAccent: StudioAccentColor) => {
              applyAccentToDocument(nextAccent);
              updateStudioSettings({ ...settings, accentColor: nextAccent });
            }}
          />
        </SettingsRow>

        <SettingsRow label="画布铺布视角" description="工作台默认排布展示朝向">
          <SegmentedPill<'vertical' | 'horizontal'>
            ariaLabel="个人偏好画布视角"
            value={settings.vertical ? 'vertical' : 'horizontal'}
            options={[
              { value: 'vertical', label: '纵向卷布' },
              { value: 'horizontal', label: '横向台板' }
            ]}
            onChange={(v) => updateStudioSettings({ ...settings, vertical: v === 'vertical' })}
          />
        </SettingsRow>

        <SettingsRow label="尺寸与件号标注" description="默认在画布上标注裁片尺寸与编号">
          <BinarySegmented
            ariaLabel="个人偏好尺寸标注"
            checked={settings.showDimensions}
            onChange={(checked) => updateStudioSettings({ ...settings, showDimensions: checked })}
          />
        </SettingsRow>

        <SettingsRow label="开发者模式" description="在设置中心展开算法超参、引擎明细与开放接口">
          <BinarySegmented
            ariaLabel="个人偏好开发者模式"
            checked={settings.developerMode}
            onChange={(checked) => updateStudioSettings({ ...settings, developerMode: checked })}
          />
        </SettingsRow>
      </SettingsGroupCard>

      {/* 卡片 4：账号与安全 */}
      <SettingsGroupCard id="profile-section-security" title="账号与安全" titleId="profile-pwd-title">
        {!auth.enabled ? (
          <SettingsRow
            label="开启企业认证与 5 角色隔离"
            description="使用 scripts/start-enterprise-auth.ps1 或设置 CUTDEMO_AUTH_ENABLED=true 启动后，可启用个人改密与多角色鉴权"
          >
            <span className="mp-cfg-notice-inline">免登沙盒运行中</span>
          </SettingsRow>
        ) : isAgent ? (
          <SettingsRow
            label="自动化主体凭证"
            description="AI Agent 凭证由系统管理员或授权计划员管理"
          >
            <span className="mp-cfg-notice-inline">受限自动化主体</span>
          </SettingsRow>
        ) : (
          <div className="mp-cfg-pwd-box">
            <form className="sec-login-form" onSubmit={handlePasswordSubmit}>
              <p className="muted" style={{ margin: 0, fontSize: 12, lineHeight: 1.55 }}>
                修改登录密码后将立即吊销当前会话令牌，并引导您使用新密码重新登录。
              </p>

              {feedback && (
                <div
                  className={`sec-feedback ${feedback.kind === 'err' ? 'is-err' : 'is-ok'}`}
                  role="alert"
                >
                  <span>{feedback.text}</span>
                </div>
              )}

              <div className="sec-field-group">
                <label htmlFor="profile-cur-pwd">当前密码</label>
                <input
                  id="profile-cur-pwd"
                  type="password"
                  className="field"
                  autoComplete="current-password"
                  required
                  value={currentPassword}
                  onChange={(e) => setCurrentPassword(e.target.value)}
                />
              </div>

              <div className="sec-field-group">
                <label htmlFor="profile-new-pwd">新密码（至少 6 位）</label>
                <input
                  id="profile-new-pwd"
                  type="password"
                  className="field"
                  autoComplete="new-password"
                  minLength={6}
                  required
                  value={newPassword}
                  onChange={(e) => setNewPassword(e.target.value)}
                />
              </div>

              <div className="sec-field-group">
                <label htmlFor="profile-confirm-pwd">确认新密码</label>
                <input
                  id="profile-confirm-pwd"
                  type="password"
                  className="field"
                  autoComplete="new-password"
                  minLength={6}
                  required
                  value={confirmPassword}
                  onChange={(e) => setConfirmPassword(e.target.value)}
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                <button type="submit" className="btn pri" disabled={submitting}>
                  {submitting ? '正在保存…' : '确认修改密码并重登'}
                </button>
              </div>
            </form>
          </div>
        )}

        {onRefreshAuth && (
          <SettingsRow label="同步会话与权限" description="向服务端重新确认当前角色与授权状态">
            <button
              type="button"
              className="btn sm"
              disabled={refreshing}
              onClick={() => void handleRefresh()}
            >
              {refreshing ? '刷新中…' : '刷新会话状态'}
            </button>
          </SettingsRow>
        )}

        {adminVisible && onOpenSettingsTab && (
          <>
            <SettingsRow
              label="用户与 AI Agent 管理"
              description="管理操作员账号、角色分配与自动化调用凭证"
            >
              <button type="button" className="btn sm" onClick={() => onOpenSettingsTab('users')}>
                前往管理 →
              </button>
            </SettingsRow>
            <SettingsRow
              label="全站操作审计"
              description="按操作人、时间范围与单据检索操作流水"
            >
              <button type="button" className="btn sm" onClick={() => onOpenSettingsTab('audit')}>
                查看审计 →
              </button>
            </SettingsRow>
          </>
        )}

        {auth.enabled && auth.authenticated && (
          <SettingsRow label="退出当前登录" description="立即退出登录并使当前访问令牌失效">
            <button
              type="button"
              className="btn sm mp-btn-danger"
              onClick={() => void onLogout()}
            >
              退出登录并吊销令牌
            </button>
          </SettingsRow>
        )}
      </SettingsGroupCard>
    </div>
  );
};
