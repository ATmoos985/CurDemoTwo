import React, { useState } from 'react';
import { toast } from '../lib/core/util.js';
import {
  AuthSession,
  loginAsGuest,
  loginWithCredentials,
  roleDisplayName,
  setLocalGuestMode
} from '../utils/authClient';
import {
  ROLE_RESPONSIBILITIES,
  UserRoleCode,
  isDemoShowcaseSession,
  normalizeUserRole
} from '../utils/rbacPermissions';
import { sanitizeRedirectHash } from '../utils/routeUtils';
import { ROLE_OPTIONS } from '../utils/securityApi';

export interface LoginPageProps {
  auth: AuthSession;
  sessionNotice?: string;
  redirectHash?: string;
  onAuthenticated: (session: AuthSession) => void;
}

const DEMO_USERNAME_BY_ROLE: Record<UserRoleCode, string> = {
  ADMIN: 'admin',
  PLANNER: 'planner',
  OPERATOR: 'operator',
  INSPECTOR: 'inspector',
  WAREHOUSE: 'warehouse',
  DEMO: 'demo'
};

export const LoginPage: React.FC<LoginPageProps> = ({
  auth,
  sessionNotice,
  redirectHash,
  onAuthenticated
}) => {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [selectedRoleHint, setSelectedRoleHint] = useState<UserRoleCode | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [errorMsg, setErrorMsg] = useState('');

  const isDemoSelected = selectedRoleHint === 'DEMO';
  const targetHash = isDemoSelected ? '#/overview' : sanitizeRedirectHash(redirectHash);

  const handleSelectRoleCard = (roleRaw: string) => {
    const role = normalizeUserRole(roleRaw);
    if (!role) return;
    setSelectedRoleHint(role);
    setUsername(DEMO_USERNAME_BY_ROLE[role]);
    setErrorMsg('');
  };

  const handleCopyAuthCmd = async () => {
    const cmd = 'powershell -ExecutionPolicy Bypass -File scripts/start-enterprise-auth.ps1';
    try {
      await navigator.clipboard.writeText(cmd);
      toast('已复制企业认证启动命令');
    } catch {
      toast('自动复制失败，请手动复制');
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (submitting) return;
    setErrorMsg('');
    setSubmitting(true);
    try {
      const res = await loginWithCredentials(username, password);
      setPassword('');
      const isDemoUser = String(res.role || '').toUpperCase() === 'DEMO';
      onAuthenticated({
        enabled: true,
        authenticated: true,
        username: res.username,
        displayName: res.displayName,
        role: res.role,
        roles: res.roles && res.roles.length ? res.roles : [res.role],
        actorType: 'USER',
        agentId: null,
        scopes: [],
        expiresAt: res.expiresAt,
        superAdmin: Boolean(res.superAdmin),
        permissions: res.permissions,
        department: res.department ?? null,
        mustChangePassword: Boolean(res.mustChangePassword)
      });
      window.location.replace(isDemoUser ? '#/overview' : targetHash);
    } catch (err: any) {
      setErrorMsg(err?.message || '登录验证未通过，请核对账号与密码后重试');
    } finally {
      setSubmitting(false);
    }
  };

  const handleGuestLogin = async () => {
    if (submitting) return;
    setErrorMsg('');
    setSubmitting(true);
    try {
      if (!auth.enabled) {
        setLocalGuestMode(true);
        onAuthenticated({
          enabled: false,
          authenticated: true,
          username: 'guest',
          displayName: '游客',
          role: 'DEMO',
          roles: ['DEMO'],
          actorType: 'USER',
          agentId: null,
          scopes: [],
          isGuest: true
        });
      } else {
        const res = await loginAsGuest();
        onAuthenticated({
          enabled: true,
          authenticated: true,
          username: res.username,
          displayName: res.displayName || '游客',
          role: res.role || 'DEMO',
          roles: [res.role || 'DEMO'],
          actorType: 'USER',
          agentId: null,
          scopes: [],
          expiresAt: res.expiresAt,
          isGuest: true
        });
      }
      window.location.replace('#/overview');
    } catch (err: any) {
      setErrorMsg(err?.message || '进入游客模式失败，请稍后重试');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="sec-login-shell">
      <div className="sec-login-frame">
        <aside className="sec-login-aside" aria-label="系统角色与安全说明">
          <div className="sec-login-brand">
            <span className="mp-brand-mark" aria-hidden="true">
              <svg viewBox="0 0 16 16" width="14" height="14">
                <path
                  d="M3 3h4v4H3V3Zm6 0h4v3H9V3ZM9 7.8h4V13H9V7.8ZM3 8.8h4V13H3V8.8Z"
                  fill="currentColor"
                />
              </svg>
            </span>
            <div>
              <h1>CutPlan 工业排产与裁切工作台</h1>
              <span className="muted" style={{ fontSize: 11.5 }}>
                多角色权限隔离 · AI Agent 作用域受控 · 全站操作审计
              </span>
            </div>
          </div>

          <p className="sec-login-lead">
            企业认证模式下，所有排料确认、车间报工、质检放行与库存单据均绑定操作员身份与操作审计流水。
            点击下方角色卡片可快捷填入演示账号名并查看岗位职责边界：
          </p>

          <ul className="sec-role-list">
            {ROLE_OPTIONS.map((item) => {
              const roleCode = normalizeUserRole(item.value);
              const isSelected = Boolean(roleCode && selectedRoleHint === roleCode);
              const demoName = roleCode ? DEMO_USERNAME_BY_ROLE[roleCode] : item.value.toLowerCase();
              return (
                <li key={item.value}>
                  <button
                    type="button"
                    className="sec-role-item"
                    data-testid={`login-role-card-${item.value}`}
                    onClick={() => handleSelectRoleCard(item.value)}
                    style={{
                      width: '100%',
                      textAlign: 'left',
                      cursor: 'pointer',
                      borderColor: isSelected ? 'var(--cp-accent)' : undefined,
                      background: isSelected ? 'var(--cp-accent-soft)' : undefined
                    }}
                    title={`点击填入演示账号名 ${demoName}`}
                  >
                    <strong className="num">
                      {item.value}
                      <span className="muted" style={{ display: 'block', fontSize: 10.5, fontWeight: 400 }}>
                        @{demoName}{item.value === 'ADMIN' ? ' · 超管' : ''}
                      </span>
                    </strong>
                    <span>{roleCode ? ROLE_RESPONSIBILITIES[roleCode] : item.summary}</span>
                  </button>
                </li>
              );
            })}
          </ul>
        </aside>

        <section className="sec-login-main" aria-labelledby="login-page-title">
          <div className="sec-login-head">
            <h2 id="login-page-title">企业认证登录</h2>
            <span className="tag kind">
              {auth.enabled ? 'RBAC 受控模式' : '免登沙盒模式'}
            </span>
          </div>

          {!auth.enabled ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div className="sec-feedback is-ok" role="status">
                <strong>当前节点处于免登沙盒模式（cutdemo.auth.enabled=false）</strong>
                <span>
                  无需输入密码即可直接以本机管理员身份进入排产与库存工作台。
                </span>
                <div className="sec-feedback-actions">
                  <button
                    type="button"
                    className="btn pri sm"
                    onClick={() => window.location.replace(targetHash)}
                  >
                    进入工作台
                  </button>
                  <button
                    type="button"
                    className="btn sm"
                    data-testid="login-guest-btn"
                    disabled={submitting}
                    onClick={() => void handleGuestLogin()}
                  >
                    游客模式进入
                  </button>
                  <a className="btn sm" href="#/ai-hub">
                    AI 协同中心
                  </a>
                </div>
              </div>

              <div className="box" style={{ padding: '12px 14px', display: 'flex', flexDirection: 'column', gap: 8 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                  <strong style={{ fontSize: 12.5 }}>如何开启企业 5 角色认证速查</strong>
                  <button type="button" className="btn sm" onClick={() => void handleCopyAuthCmd()}>
                    复制脚本命令
                  </button>
                </div>
                <pre className="sec-audit-detail-pre" style={{ maxHeight: 140 }}>
{`# 一键以企业 RBAC 模式启动（预置 5 角色演示账号）
powershell -ExecutionPolicy Bypass -File scripts/start-enterprise-auth.ps1

# 或手动设置环境变量：
CUTDEMO_AUTH_ENABLED=true CUTDEMO_AUTH_SECRET=<随机密钥>`}
                </pre>
              </div>
            </div>
          ) : auth.authenticated ? (
            <div className="sec-feedback is-ok" role="status">
              <strong>
                当前已登录：{auth.displayName}（<span className="num">{auth.username}</span> ·{' '}
                {roleDisplayName(auth.role)}）
              </strong>
              <span>您可以直接返回目标工作台页面，或前往个人中心管理密码与登出。</span>
              <div className="sec-feedback-actions">
                <button
                  type="button"
                  className="btn pri sm"
                  onClick={() =>
                    window.location.replace(isDemoShowcaseSession(auth) ? '#/overview' : targetHash)
                  }
                >
                  {isDemoShowcaseSession(auth) ? '进入宣传页' : '前往目标页面'}
                </button>
                {!isDemoShowcaseSession(auth) && (
                  <a className="btn sm" href="#/profile">
                    个人中心
                  </a>
                )}
              </div>
            </div>
          ) : (
            <form className="sec-login-form" onSubmit={handleSubmit}>
              {(errorMsg || sessionNotice) && (
                <div
                  className={`sec-feedback ${errorMsg ? 'is-err' : 'is-warn'}`}
                  role="alert"
                >
                  <strong>{errorMsg ? '身份验证失败' : '会话状态提示'}</strong>
                  <span>{errorMsg || sessionNotice}</span>
                </div>
              )}

              {selectedRoleHint && (
                <div className="sec-feedback" role="status">
                  <strong>
                    已选中角色：{roleDisplayName(selectedRoleHint)}（{selectedRoleHint}）
                  </strong>
                  <span>{ROLE_RESPONSIBILITIES[selectedRoleHint]}</span>
                </div>
              )}

              <div className="sec-field-group">
                <label htmlFor="login-username">操作员账号</label>
                <input
                  id="login-username"
                  name="username"
                  type="text"
                  className="field num"
                  autoComplete="username"
                  required
                  autoFocus
                  placeholder="请输入工号/用户名，或点击左侧角色卡片填入"
                  value={username}
                  onChange={(e) => setUsername(e.target.value)}
                />
              </div>

              <div className="sec-field-group">
                <label htmlFor="login-password">登录密码</label>
                <input
                  id="login-password"
                  name="password"
                  type="password"
                  className="field"
                  autoComplete="current-password"
                  required
                  placeholder="请输入登录密码"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                />
              </div>

              <div className="muted" style={{ fontSize: 11.5 }}>
                登录成功后将自动跳转：<span className="num">{targetHash}</span>
              </div>

              <button
                type="submit"
                className="btn pri"
                disabled={submitting}
                style={{ width: '100%', height: 36 }}
              >
                {submitting ? '正在验证身份…' : '登录并进入系统'}
              </button>

              <div style={{ display: 'flex', flexDirection: 'column', gap: 6, marginTop: 2 }}>
                <button
                  type="button"
                  className="btn"
                  data-testid="login-guest-btn"
                  disabled={submitting}
                  style={{ width: '100%', height: 34 }}
                  onClick={() => void handleGuestLogin()}
                >
                  游客模式进入（仅看宣传页与示例库）
                </button>
                <span className="muted" style={{ fontSize: 11.5, textAlign: 'center' }}>
                  无需账号密码，直达产品宣传页与示例库体验
                </span>
              </div>
            </form>
          )}
        </section>
      </div>
    </div>
  );
};
