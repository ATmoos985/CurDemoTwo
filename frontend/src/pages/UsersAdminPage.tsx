import React, { useCallback, useEffect, useMemo, useState } from 'react';
import '../styles/security-views.css';
import { SegmentedControl } from '../components/ui/MagpiePrimitives';
import { AuthSession, roleDisplayName } from '../utils/authClient';
import {
  AgentCredentialView,
  PermissionCatalog,
  UserAccountView,
  canAccessAdminSecurity,
  fetchPermissionCatalog,
  listAgents,
  listUsers
} from '../utils/securityApi';
import { AuditLogsPage } from './AuditLogsPage';
import { AgentCredentialsPanel } from './security/AgentCredentialsPanel';
import { RolePermissionMatrixPanel } from './security/RolePermissionMatrixPanel';
import { UserAccountsPanel } from './security/UserAccountsPanel';

export interface UsersAdminPageProps {
  auth: AuthSession;
  embedded?: boolean;
}

type AdminTab = 'users' | 'matrix' | 'agents' | 'audit';

const STALE_PWD_DAYS_MS = 90 * 24 * 3600 * 1000;
const EXPIRING_SOON_MS = 7 * 24 * 3600 * 1000;

export const UsersAdminPage: React.FC<UsersAdminPageProps> = ({ auth, embedded = false }) => {
  const [tab, setTab] = useState<AdminTab>('users');
  const [userCount, setUserCount] = useState<number | undefined>(undefined);
  const [agentCount, setAgentCount] = useState<number | undefined>(undefined);
  const [userItems, setUserItems] = useState<UserAccountView[]>([]);
  const [agentItems, setAgentItems] = useState<AgentCredentialView[]>([]);
  const [catalog, setCatalog] = useState<PermissionCatalog | null>(null);

  const allowed = canAccessAdminSecurity(auth);

  const refreshHealthSummary = useCallback(async () => {
    if (!allowed) return;
    try {
      const [users, agents, permCatalog] = await Promise.all([
        listUsers(),
        listAgents(),
        fetchPermissionCatalog().catch(() => null)
      ]);
      setUserItems(users);
      setAgentItems(agents);
      setUserCount(users.length);
      setAgentCount(agents.length);
      if (permCatalog) {
        setCatalog(permCatalog);
      }
    } catch {
      // 面板内部已有独立错误反馈，这里静默保留体检条降级态
    }
  }, [allowed]);

  useEffect(() => {
    void refreshHealthSummary();
  }, [refreshHealthSummary]);

  const healthMetrics = useMemo(() => {
    const now = Date.now();
    const enabledUsers = userItems.filter((u) => u.enabled).length;
    const disabledUsers = userItems.length - enabledUsers;
    const superAdminCount = userItems.filter((u) => u.superAdmin).length;
    const customOrMultiUsers = userItems.filter(
      (u) =>
        (Array.isArray(u.roles) && u.roles.length > 1) ||
        Array.isArray(u.customPermissions)
    ).length;
    const stalePasswords = userItems.filter(
      (u) => !u.passwordUpdatedAt || now - u.passwordUpdatedAt > STALE_PWD_DAYS_MS
    ).length;

    const revokedAgents = agentItems.filter((a) => Boolean(a.revokedAt) || !a.enabled).length;
    const expiringSoonAgents = agentItems.filter(
      (a) =>
        !a.revokedAt &&
        a.enabled &&
        a.expiresAt &&
        a.expiresAt > now &&
        a.expiresAt - now <= EXPIRING_SOON_MS
    ).length;
    const activeAgents = agentItems.filter(
      (a) => !a.revokedAt && a.enabled && (!a.expiresAt || a.expiresAt > now)
    ).length;

    return {
      enabledUsers,
      disabledUsers,
      superAdminCount,
      customOrMultiUsers,
      stalePasswords,
      activeAgents,
      expiringSoonAgents,
      revokedAgents
    };
  }, [userItems, agentItems]);

  const handleUsersDataChange = useCallback((items: UserAccountView[]) => {
    setUserItems(items);
    setUserCount(items.length);
  }, []);

  const handleAgentsDataChange = useCallback((items: AgentCredentialView[]) => {
    setAgentItems(items);
    setAgentCount(items.length);
  }, []);

  if (!allowed) {
    return (
      <div className={`mp-page-shell ${embedded ? 'is-embedded' : ''}`}>
        <div className="mp-page-head">
          <div className="mp-page-title-block">
            <h1>用户权限管理</h1>
          </div>
        </div>
        <section className="box sec-forbidden-card" role="alert">
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <span className="tag err">403 权限不足</span>
            <h2>仅系统管理员（ADMIN）可访问用户权限与治理台账</h2>
          </div>
          <p className="muted" style={{ margin: 0, fontSize: 12.5, lineHeight: 1.6 }}>
            当前登录身份为「{auth.displayName || auth.username}」（{roleDisplayName(auth.role)}），
            无权创建账号、变更授权、重置口令或签发/吊销 AI Agent 凭证。如需变更权限请联系超级管理员{' '}
            <code className="num">@admin</code>。
          </p>
          <div style={{ display: 'flex', gap: 8 }}>
            <a className="btn pri sm" href="#/workbench">
              返回搭切工作台
            </a>
            <a className="btn sm" href="#/profile">
              查看个人中心
            </a>
          </div>
        </section>
      </div>
    );
  }

  const tabOptions: Array<{
    value: AdminTab;
    label: string;
    count?: number;
    accent?: 'indigo' | 'emerald';
  }> = [
    { value: 'users', label: '用户与授权', count: userCount, accent: 'indigo' },
    { value: 'matrix', label: '角色权限矩阵', count: 6, accent: 'indigo' },
    { value: 'agents', label: 'AI Agent 凭证', count: agentCount, accent: 'emerald' }
  ];
  if (!embedded) {
    tabOptions.push({ value: 'audit', label: '全站操作审计', accent: 'indigo' });
  }

  return (
    <div className={`mp-page-shell ${embedded ? 'is-embedded' : ''}`}>
      <div className="mp-page-head">
        <div className="mp-page-title-block">
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <h1>用户权限管理</h1>
            {(auth.superAdmin || !auth.enabled) && (
              <span className="sec-super-badge">超级管理员统御中心</span>
            )}
          </div>
          <span className="mp-page-summary">
            超级管理员 <code className="num">@{catalog?.superAdminUsername || 'admin'}</code> 统御全系统：
            多角色兼岗、6 维细粒度权限覆写、会话强退、AI Agent 凭证与全站审计闭环
          </span>
        </div>
        <div className="sp" />
        <SegmentedControl<AdminTab>
          ariaLabel="安全治理视图切换"
          value={tab}
          onChange={setTab}
          options={tabOptions}
        />
      </div>

      {!auth.enabled && (
        <div className="sec-feedback is-warn" role="status">
          <strong>当前处于免登沙盒模式（cutdemo.auth.enabled=false）</strong>
          <span>
            您仍可在此预配置系统用户、多角色授权和 AI Agent 凭证；实际鉴权拦截需在服务端开启企业认证后生效。
          </span>
        </div>
      )}

      {/* 账号安全体检条 */}
      <section
        className="box"
        data-testid="security-health-bar"
        aria-label="账号与 Agent 安全体检"
        style={{
          padding: '10px 14px',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 10,
          flexWrap: 'wrap'
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <strong style={{ fontSize: 12.5 }}>全站安全体检</strong>
          <span className="tag ok num">超级管理员 {healthMetrics.superAdminCount}</span>
          <span className="tag ok num">启用账号 {healthMetrics.enabledUsers}</span>
          <span className={`tag ${healthMetrics.disabledUsers > 0 ? 'warn' : 'kind'} num`}>
            已禁用 {healthMetrics.disabledUsers}
          </span>
          <span className="tag kind num">兼岗 / 特批 {healthMetrics.customOrMultiUsers}</span>
          <span className={`tag ${healthMetrics.stalePasswords > 0 ? 'warn' : 'ok'} num`}>
            长期未改密 {healthMetrics.stalePasswords}
          </span>
          <span className="tag ok num">有效 Agent {healthMetrics.activeAgents}</span>
          <span className={`tag ${healthMetrics.expiringSoonAgents > 0 ? 'warn' : 'kind'} num`}>
            7 日内到期 Agent {healthMetrics.expiringSoonAgents}
          </span>
        </div>
        <button
          type="button"
          className="btn sm"
          data-testid="toggle-role-matrix-btn"
          onClick={() => setTab((prev) => (prev === 'matrix' ? 'users' : 'matrix'))}
        >
          {tab === 'matrix' ? '返回用户与授权台账' : '查看 6×6 角色权限矩阵 →'}
        </button>
      </section>

      {tab === 'users' && (
        <UserAccountsPanel
          auth={auth}
          onCountChange={setUserCount}
          onDataChange={handleUsersDataChange}
        />
      )}
      {tab === 'matrix' && (
        <RolePermissionMatrixPanel users={userItems} catalog={catalog} />
      )}
      {tab === 'agents' && (
        <AgentCredentialsPanel
          onCountChange={setAgentCount}
          onDataChange={handleAgentsDataChange}
        />
      )}
      {tab === 'audit' && !embedded && <AuditLogsPage auth={auth} embedded={true} />}
    </div>
  );
};
