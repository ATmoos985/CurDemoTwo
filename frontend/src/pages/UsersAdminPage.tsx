import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { SegmentedControl } from '../components/ui/MagpiePrimitives';
import { AuthSession, roleDisplayName } from '../utils/authClient';
import {
  ALL_USER_ROLES,
  getRoleCapabilityMatrix
} from '../utils/rbacPermissions';
import {
  AgentCredentialView,
  UserAccountView,
  canAccessAdminSecurity,
  listAgents,
  listUsers
} from '../utils/securityApi';
import { AgentCredentialsPanel } from './security/AgentCredentialsPanel';
import { UserAccountsPanel } from './security/UserAccountsPanel';

export interface UsersAdminPageProps {
  auth: AuthSession;
  embedded?: boolean;
}

type AdminTab = 'users' | 'agents';

const STALE_PWD_DAYS_MS = 90 * 24 * 3600 * 1000;
const EXPIRING_SOON_MS = 7 * 24 * 3600 * 1000;

export const UsersAdminPage: React.FC<UsersAdminPageProps> = ({ auth, embedded = false }) => {
  const [tab, setTab] = useState<AdminTab>('users');
  const [userCount, setUserCount] = useState<number | undefined>(undefined);
  const [agentCount, setAgentCount] = useState<number | undefined>(undefined);
  const [userItems, setUserItems] = useState<UserAccountView[]>([]);
  const [agentItems, setAgentItems] = useState<AgentCredentialView[]>([]);
  const [matrixExpanded, setMatrixExpanded] = useState(false);

  const allowed = canAccessAdminSecurity(auth);
  const matrixRows = useMemo(() => getRoleCapabilityMatrix(), []);

  const refreshHealthSummary = useCallback(async () => {
    if (!allowed) return;
    try {
      const [users, agents] = await Promise.all([listUsers(), listAgents()]);
      setUserItems(users);
      setAgentItems(agents);
      setUserCount(users.length);
      setAgentCount(agents.length);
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
    const neverLoggedIn = userItems.filter((u) => !u.lastLoginAt).length;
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
      neverLoggedIn,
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
            <h1>用户与 AI Agent 管理</h1>
          </div>
        </div>
        <section className="box sec-forbidden-card" role="alert">
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <span className="tag err">403 权限不足</span>
            <h2>仅系统管理员（ADMIN）可访问用户与 Agent 凭证台账</h2>
          </div>
          <p className="muted" style={{ margin: 0, fontSize: 12.5, lineHeight: 1.6 }}>
            当前登录身份为「{auth.displayName || auth.username}」（{roleDisplayName(auth.role)}），
            无权创建账号、重置口令或签发/吊销 AI Agent 凭证。如需变更权限请联系管理员。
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

  return (
    <div className={`mp-page-shell ${embedded ? 'is-embedded' : ''}`}>
      <div className="mp-page-head">
        <div className="mp-page-title-block">
          <h1>用户与 AI Agent 管理</h1>
          <span className="mp-page-summary">
            数据库持久化用户口令、启停吊销与受限 AI Agent 作用域凭证管理
          </span>
        </div>
        <div className="sp" />
        <SegmentedControl<AdminTab>
          ariaLabel="安全管理切换"
          value={tab}
          onChange={setTab}
          options={[
            { value: 'users', label: '操作员账户', count: userCount, accent: 'indigo' },
            { value: 'agents', label: 'AI Agent 凭证', count: agentCount, accent: 'emerald' }
          ]}
        />
      </div>

      {!auth.enabled && (
        <div className="sec-feedback is-warn" role="status">
          <strong>当前处于免登沙盒模式（cutdemo.auth.enabled=false）</strong>
          <span>
            您仍可在此预配置系统用户和 AI Agent 凭证；实际鉴权拦截需在服务端开启企业认证后生效。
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
          <strong style={{ fontSize: 12.5 }}>全站账号安全体检</strong>
          <span className="tag ok num">启用账号 {healthMetrics.enabledUsers}</span>
          <span className={`tag ${healthMetrics.disabledUsers > 0 ? 'warn' : 'kind'} num`}>
            已禁用 {healthMetrics.disabledUsers}
          </span>
          <span className={`tag ${healthMetrics.neverLoggedIn > 0 ? 'warn' : 'kind'} num`}>
            从未登录 {healthMetrics.neverLoggedIn}
          </span>
          <span className={`tag ${healthMetrics.stalePasswords > 0 ? 'warn' : 'ok'} num`}>
            长期未改密 {healthMetrics.stalePasswords}
          </span>
          <span className="tag ok num">有效 Agent {healthMetrics.activeAgents}</span>
          <span className={`tag ${healthMetrics.expiringSoonAgents > 0 ? 'warn' : 'kind'} num`}>
            7 日内到期 Agent {healthMetrics.expiringSoonAgents}
          </span>
          <span className="tag kind num">已吊销 Agent {healthMetrics.revokedAgents}</span>
        </div>
        <button
          type="button"
          className="btn sm"
          data-testid="toggle-role-matrix-btn"
          onClick={() => setMatrixExpanded((v) => !v)}
        >
          {matrixExpanded ? '收起 5×6 权限对照矩阵 ▲' : '展开 5 角色 × 6 模块权限对照矩阵 ▼'}
        </button>
      </section>

      {/* 可展开的 5 角色 × 6 模块权限对照矩阵 */}
      {matrixExpanded && (
        <section className="box sec-card" data-testid="admin-rbac-matrix" aria-label="5 角色 6 模块权限对照矩阵">
          <div className="sec-card-head">
            <div>
              <h2>5 角色 × 6 能力域权限对照矩阵</h2>
              <span className="muted" style={{ fontSize: 12 }}>
                创建或调整操作员岗位时以此表为唯一授权依据；AI Agent 严禁跨出只读/试排/草案边界
              </span>
            </div>
          </div>
          <div className="sec-table-wrap">
            <table className="t">
              <thead>
                <tr>
                  <th>业务能力域</th>
                  {ALL_USER_ROLES.map((role) => (
                    <th key={role}>
                      {roleDisplayName(role)}
                      <span className="muted num" style={{ display: 'block', fontSize: 10.5, fontWeight: 400 }}>
                        {role}
                      </span>
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {matrixRows.map((row) => (
                  <tr key={row.domain}>
                    <td>
                      <strong style={{ fontSize: 12 }}>{row.label}</strong>
                      <div className="muted" style={{ fontSize: 11 }}>{row.summary}</div>
                    </td>
                    {ALL_USER_ROLES.map((role) => {
                      const granted = row.allowedRoles.includes(role);
                      return (
                        <td key={role}>
                          <span className={`tag ${granted ? 'ok' : 'kind'}`}>
                            {granted ? '允许' : '只读 / 403'}
                          </span>
                        </td>
                      );
                    })}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      {tab === 'users' ? (
        <UserAccountsPanel
          onCountChange={setUserCount}
          onDataChange={handleUsersDataChange}
        />
      ) : (
        <AgentCredentialsPanel
          onCountChange={setAgentCount}
          onDataChange={handleAgentsDataChange}
        />
      )}
    </div>
  );
};
