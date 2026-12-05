import React, { useEffect, useState } from 'react';
import '../styles/security-views.css';
import { toast } from '../lib/core/util.js';
import {
  AuthSession,
  loginAsGuest,
  loginWithCredentials,
  roleDisplayName,
  setLocalGuestMode,
  toAuthSessionFromLogin
} from '../utils/authClient';
import {
  ROLE_RESPONSIBILITIES,
  UserRoleCode,
  isDemoShowcaseSession,
  normalizeUserRole
} from '../utils/rbacPermissions';
import { sanitizeRedirectHash } from '../utils/routeUtils';
import { ROLE_OPTIONS } from '../utils/securityApi';
import {
  INDUSTRY_PRESET_OPTIONS,
  IndustryPackPresetId,
  InvitePreview,
  acceptTenantInvite,
  fetchInvitePreview,
  formatInviteExpiry,
  registerTenantWorkspace
} from '../utils/tenantApi';

export interface LoginPageProps {
  auth: AuthSession;
  sessionNotice?: string;
  redirectHash?: string;
  inviteCode?: string;
  onAuthenticated: (session: AuthSession) => void;
}

type LoginTabMode = 'login' | 'register';

const DEMO_USERNAME_BY_ROLE: Record<UserRoleCode, string> = {
  ADMIN: 'admin',
  PLANNER: 'planner',
  OPERATOR: 'operator',
  INSPECTOR: 'inspector',
  WAREHOUSE: 'warehouse',
  DEMO: 'demo'
};

function readInviteCodeFromHash(): string {
  if (typeof window === 'undefined' || !window.location?.hash) return '';
  const query = window.location.hash.split('?')[1] || '';
  return (new URLSearchParams(query).get('invite') || '').trim();
}

export const LoginPage: React.FC<LoginPageProps> = ({
  auth,
  sessionNotice,
  redirectHash,
  inviteCode: inviteCodeProp,
  onAuthenticated
}) => {
  const resolvedInviteCode = (inviteCodeProp || readInviteCodeFromHash()).trim();
  const [tabMode, setTabMode] = useState<LoginTabMode>('login');
  const [dismissedInvite, setDismissedInvite] = useState(false);

  // 登录表单状态
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [selectedRoleHint, setSelectedRoleHint] = useState<UserRoleCode | null>(null);

  // 创建企业工作区状态
  const [tenantName, setTenantName] = useState('');
  const [industryPackId, setIndustryPackId] = useState<IndustryPackPresetId>('curtain');
  const [regUsername, setRegUsername] = useState('');
  const [regDisplayName, setRegDisplayName] = useState('');
  const [regPassword, setRegPassword] = useState('');

  // 邀请预览与加入状态
  const [inviteLoading, setInviteLoading] = useState(false);
  const [invitePreview, setInvitePreview] = useState<InvitePreview | null>(null);
  const [invitePreviewError, setInvitePreviewError] = useState('');
  const [inviteUsername, setInviteUsername] = useState('');
  const [inviteDisplayName, setInviteDisplayName] = useState('');
  const [invitePassword, setInvitePassword] = useState('');

  const [submitting, setSubmitting] = useState(false);
  const [errorMsg, setErrorMsg] = useState('');

  const activeInviteCode = dismissedInvite ? '' : resolvedInviteCode;
  const isInviteFlow = Boolean(activeInviteCode && auth.enabled);
  const isDemoSelected = selectedRoleHint === 'DEMO';
  const targetHash = isDemoSelected ? '#/overview' : sanitizeRedirectHash(redirectHash);

  useEffect(() => {
    setDismissedInvite(false);
  }, [resolvedInviteCode]);

  useEffect(() => {
    if (!isInviteFlow) {
      setInvitePreview(null);
      setInvitePreviewError('');
      setInviteLoading(false);
      return;
    }
    let cancelled = false;
    setInviteLoading(true);
    setInvitePreviewError('');
    fetchInvitePreview(activeInviteCode)
      .then((preview) => {
        if (cancelled) return;
        setInvitePreview(preview);
        if (!preview.valid) {
          setInvitePreviewError('该邀请链接已失效、已过期或已被使用，请联系工作区管理员重新签发。');
        }
      })
      .catch((err: any) => {
        if (cancelled) return;
        setInvitePreview(null);
        setInvitePreviewError(err?.message || '无法加载邀请信息，链接可能已过期或不存在');
      })
      .finally(() => {
        if (!cancelled) setInviteLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [isInviteFlow, activeInviteCode]);

  const handleSelectRoleCard = (roleRaw: string) => {
    const role = normalizeUserRole(roleRaw);
    if (!role) return;
    setTabMode('login');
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
      onAuthenticated(toAuthSessionFromLogin(res));
      window.location.replace(isDemoUser ? '#/overview' : targetHash);
    } catch (err: any) {
      setErrorMsg(err?.message || '登录验证未通过，请核对账号与密码后重试');
    } finally {
      setSubmitting(false);
    }
  };

  const handleRegisterSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (submitting) return;
    setErrorMsg('');
    setSubmitting(true);
    try {
      const res = await registerTenantWorkspace({
        tenantName,
        industryPackId,
        username: regUsername,
        displayName: regDisplayName,
        password: regPassword
      });
      setRegPassword('');
      onAuthenticated(toAuthSessionFromLogin(res));
      window.location.replace('#/workbench');
    } catch (err: any) {
      setErrorMsg(err?.message || '创建企业工作区失败，请核对信息后重试');
    } finally {
      setSubmitting(false);
    }
  };

  const handleAcceptInviteSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (submitting || !activeInviteCode) return;
    setErrorMsg('');
    setSubmitting(true);
    try {
      const isExistingUser = Boolean(auth.authenticated && !auth.isGuest);
      const res = await acceptTenantInvite(
        activeInviteCode,
        isExistingUser
          ? {}
          : {
              username: inviteUsername,
              displayName: inviteDisplayName,
              password: invitePassword
            }
      );
      setInvitePassword('');
      onAuthenticated(toAuthSessionFromLogin(res, isExistingUser ? auth : undefined));
      window.location.replace('#/workbench');
    } catch (err: any) {
      setErrorMsg(err?.message || '接受工作区邀请失败，请核对信息后重试');
    } finally {
      setSubmitting(false);
    }
  };

  const handleExitInviteFlow = () => {
    setDismissedInvite(true);
    setErrorMsg('');
    if (typeof window !== 'undefined' && window.location.hash.includes('invite=')) {
      window.location.replace('#/login');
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
            <h2 id="login-page-title">
              {isInviteFlow
                ? '受邀加入企业工作区'
                : tabMode === 'register' && auth.enabled && !auth.authenticated
                ? '创建企业工作区'
                : '企业认证登录'}
            </h2>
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
          ) : isInviteFlow ? (
            <div className="sec-login-form" data-testid="login-invite-flow">
              {inviteLoading ? (
                <div className="sec-feedback" role="status">
                  <strong>正在校验工作区邀请链接…</strong>
                  <span className="num">邀请码：{activeInviteCode}</span>
                </div>
              ) : invitePreviewError || !invitePreview?.valid ? (
                <div className="sec-feedback is-err" role="alert">
                  <strong>邀请链接不可用</strong>
                  <span>{invitePreviewError || '该邀请码不存在或已过期'}</span>
                  <div className="sec-feedback-actions">
                    <button type="button" className="btn sm" onClick={handleExitInviteFlow}>
                      返回账号登录
                    </button>
                  </div>
                </div>
              ) : (
                <form className="sec-login-form" onSubmit={handleAcceptInviteSubmit}>
                  <div className="sec-invite-banner" role="status" data-testid="invite-preview-banner">
                    <div className="sec-invite-banner-head">
                      <strong>受邀加入：{invitePreview.tenantName}</strong>
                      <span className="tag ok">{roleDisplayName(invitePreview.role)}</span>
                    </div>
                    <span className="muted num" style={{ fontSize: 11.5 }}>
                      工作区标识：{invitePreview.tenantId} · 岗位角色：{invitePreview.role} · 有效至{' '}
                      {formatInviteExpiry(invitePreview.expiresAt)}
                    </span>
                  </div>

                  {errorMsg && (
                    <div className="sec-feedback is-err" role="alert">
                      <strong>加入工作区失败</strong>
                      <span>{errorMsg}</span>
                    </div>
                  )}

                  {auth.authenticated && !auth.isGuest ? (
                    <>
                      <div className="sec-feedback is-ok" role="status">
                        <strong>
                          当前已登录：{auth.displayName}（<span className="num">@{auth.username}</span>）
                        </strong>
                        <span>确认后将直接把您的现有账号加入「{invitePreview.tenantName}」并切换进入。</span>
                      </div>
                      <button
                        type="submit"
                        className="btn pri"
                        disabled={submitting}
                        style={{ width: '100%', height: 36 }}
                      >
                        {submitting ? '正在加入工作区…' : `以 @${auth.username} 接受邀请并进入`}
                      </button>
                    </>
                  ) : (
                    <>
                      <div className="sec-form-two-col">
                        <div className="sec-field-group">
                          <label htmlFor="invite-username">新账号用户名</label>
                          <input
                            id="invite-username"
                            type="text"
                            className="field num"
                            required
                            autoComplete="username"
                            placeholder="例如：zhang_planner"
                            value={inviteUsername}
                            onChange={(e) => setInviteUsername(e.target.value)}
                          />
                        </div>
                        <div className="sec-field-group">
                          <label htmlFor="invite-display-name">显示姓名（选填）</label>
                          <input
                            id="invite-display-name"
                            type="text"
                            className="field"
                            placeholder="例如：张工"
                            value={inviteDisplayName}
                            onChange={(e) => setInviteDisplayName(e.target.value)}
                          />
                        </div>
                      </div>

                      <div className="sec-field-group">
                        <label htmlFor="invite-password">设置登录密码</label>
                        <input
                          id="invite-password"
                          type="password"
                          className="field"
                          required
                          minLength={6}
                          autoComplete="new-password"
                          placeholder="不少于 6 位字符"
                          value={invitePassword}
                          onChange={(e) => setInvitePassword(e.target.value)}
                        />
                      </div>

                      <button
                        type="submit"
                        className="btn pri"
                        disabled={submitting}
                        style={{ width: '100%', height: 36 }}
                      >
                        {submitting ? '正在创建账号并加入…' : '创建账号并加入工作区'}
                      </button>
                    </>
                  )}

                  <button type="button" className="btn sm" onClick={handleExitInviteFlow}>
                    返回标准账号登录
                  </button>
                </form>
              )}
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
            <>
              <div className="sec-login-tabs" role="tablist" aria-label="登录与注册方式">
                <button
                  type="button"
                  role="tab"
                  aria-selected={tabMode === 'login'}
                  data-testid="login-tab-signin"
                  className={`sec-login-tab ${tabMode === 'login' ? 'is-active' : ''}`}
                  onClick={() => {
                    setTabMode('login');
                    setErrorMsg('');
                  }}
                >
                  账号登录
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={tabMode === 'register'}
                  data-testid="login-tab-register"
                  className={`sec-login-tab ${tabMode === 'register' ? 'is-active' : ''}`}
                  onClick={() => {
                    setTabMode('register');
                    setErrorMsg('');
                  }}
                >
                  创建企业工作区
                </button>
              </div>

              {tabMode === 'login' ? (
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
              ) : (
                <form
                  className="sec-login-form"
                  data-testid="login-register-form"
                  onSubmit={handleRegisterSubmit}
                >
                  {errorMsg && (
                    <div className="sec-feedback is-err" role="alert">
                      <strong>创建工作区失败</strong>
                      <span>{errorMsg}</span>
                    </div>
                  )}

                  <div className="sec-field-group">
                    <label htmlFor="reg-tenant-name">企业 / 厂区名称</label>
                    <input
                      id="reg-tenant-name"
                      type="text"
                      className="field"
                      required
                      maxLength={64}
                      placeholder="例如：盛华布艺一厂"
                      value={tenantName}
                      onChange={(e) => setTenantName(e.target.value)}
                    />
                  </div>

                  <div className="sec-field-group">
                    <label>默认行业工艺预设</label>
                    <div className="sec-industry-grid" role="radiogroup" aria-label="选择行业工艺预设">
                      {INDUSTRY_PRESET_OPTIONS.map((opt) => {
                        const active = industryPackId === opt.id;
                        return (
                          <button
                            key={opt.id}
                            type="button"
                            role="radio"
                            aria-checked={active}
                            className={`sec-industry-chip ${active ? 'is-active' : ''}`}
                            data-testid={`register-industry-${opt.id}`}
                            onClick={() => setIndustryPackId(opt.id)}
                          >
                            <strong>{opt.label}</strong>
                            <span>{opt.subtitle}</span>
                          </button>
                        );
                      })}
                    </div>
                  </div>

                  <div className="sec-form-two-col">
                    <div className="sec-field-group">
                      <label htmlFor="reg-username">管理员账号</label>
                      <input
                        id="reg-username"
                        type="text"
                        className="field num"
                        required
                        autoComplete="username"
                        placeholder="用于登录的用户名"
                        value={regUsername}
                        onChange={(e) => setRegUsername(e.target.value)}
                      />
                    </div>
                    <div className="sec-field-group">
                      <label htmlFor="reg-display-name">管理员姓名（选填）</label>
                      <input
                        id="reg-display-name"
                        type="text"
                        className="field"
                        placeholder="例如：李厂长"
                        value={regDisplayName}
                        onChange={(e) => setRegDisplayName(e.target.value)}
                      />
                    </div>
                  </div>

                  <div className="sec-field-group">
                    <label htmlFor="reg-password">管理员登录密码</label>
                    <input
                      id="reg-password"
                      type="password"
                      className="field"
                      required
                      minLength={6}
                      autoComplete="new-password"
                      placeholder="请设置不少于 6 位的密码"
                      value={regPassword}
                      onChange={(e) => setRegPassword(e.target.value)}
                    />
                  </div>

                  <button
                    type="submit"
                    className="btn pri"
                    disabled={submitting}
                    style={{ width: '100%', height: 36 }}
                  >
                    {submitting ? '正在初始化独立工作区…' : '创建企业工作区并进入'}
                  </button>
                </form>
              )}
            </>
          )}
        </section>
      </div>
    </div>
  );
};
