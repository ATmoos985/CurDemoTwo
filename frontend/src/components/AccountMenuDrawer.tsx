import React, { Suspense, lazy, useCallback, useRef, useState } from 'react';
import '../styles/security-views.css';
import { ModalDialog } from './ModalDialog';
import { SvgIcon } from './ui/LayoutIcons';
import { toast } from '../lib/core/util.js';
import type { SettingsTabId } from '../store/studioSettings';
import { AuthSession, roleDisplayName } from '../utils/authClient';
import { useNativeDialog, usePopoverDismiss } from '../utils/domHooks';
import { formatTs } from '../utils/format';
import { canAccessAdminSecurity } from '../utils/securityApi';

const AccountProfilePanel = lazy(() =>
  import('./AccountProfilePanel').then((m) => ({ default: m.AccountProfilePanel }))
);

export interface AccountMenuDrawerProps {
  auth: AuthSession;
  drawerOpen: boolean;
  demoOnly?: boolean;
  theme?: 'light' | 'dark';
  onToggleTheme?: () => void;
  onOpenDrawer: () => void;
  onCloseDrawer: () => void;
  onRefreshAuth: () => Promise<void>;
  onLogout: () => Promise<void> | void;
  onOpenSettings: (tab?: SettingsTabId) => void;
}

type ProfileSectionId = 'info' | 'agents' | 'prefs' | 'security';

const PROFILE_SECTIONS: { id: ProfileSectionId; domId: string; label: string; icon: React.ReactNode }[] = [
  { id: 'info', domId: 'profile-section-info', label: '个人资料与权限', icon: <SvgIcon size={15}><circle cx="8" cy="5.5" r="2.5" /><path d="M3.2 13.4c.7-2.2 2.5-3.4 4.8-3.4s4.1 1.2 4.8 3.4" /></SvgIcon> },
  { id: 'agents', domId: 'profile-section-agents', label: 'AI 助手凭据', icon: <SvgIcon size={15}><rect x="2.5" y="3.2" width="11" height="9.6" rx="2" /><path d="M5.5 7.2h5M5.5 9.8h3.2" /></SvgIcon> },
  { id: 'prefs', domId: 'profile-section-prefs', label: '个人偏好', icon: <SvgIcon size={15}><path d="M3 4.5h10M3 8h10M3 11.5h10" /><circle cx="6" cy="4.5" r="1.2" fill="currentColor" /><circle cx="10.5" cy="8" r="1.2" fill="currentColor" /><circle cx="7" cy="11.5" r="1.2" fill="currentColor" /></SvgIcon> },
  { id: 'security', domId: 'profile-section-security', label: '账号与安全', icon: <SvgIcon size={15}><path d="M8 2.1 13 4v3.8c0 3-2 5-5 6.1-3-1.1-5-3.1-5-6.1V4l5-1.9Zm-1.8 6.1 1.3 1.3 2.5-2.6" /></SvgIcon> },
];

const ROLE_TONE: Record<string, string> = {
  ADMIN: 'admin', PLANNER: 'planner', OPERATOR: 'operator',
  INSPECTOR: 'inspector', WAREHOUSE: 'warehouse', DEMO: 'planner',
};

function resolveRoleTone(auth: AuthSession): string {
  if (String(auth.actorType || 'USER').toUpperCase() === 'AGENT') return 'agent';
  return ROLE_TONE[String(auth.role || 'ADMIN').toUpperCase()] || 'admin';
}

export const AccountMenuDrawer: React.FC<AccountMenuDrawerProps> = ({
  auth,
  drawerOpen,
  demoOnly = false,
  theme = 'light',
  onToggleTheme,
  onOpenDrawer,
  onCloseDrawer,
  onRefreshAuth,
  onLogout,
  onOpenSettings
}) => {
  const [menuOpen, setMenuOpen] = useState(false);
  const [guideOpen, setGuideOpen] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [activeSection, setActiveSection] = useState<ProfileSectionId>('info');
  const wrapRef = useRef<HTMLDivElement | null>(null);
  const dialogRef = useRef<HTMLDialogElement | null>(null);

  const isAgent = String(auth.actorType || 'USER').toUpperCase() === 'AGENT';
  const isGuest = Boolean(auth.isGuest);
  const adminVisible = canAccessAdminSecurity(auth);
  const roleTone = resolveRoleTone(auth);
  const displayName = isGuest ? '游客' : !auth.enabled ? '免登沙盒' : auth.authenticated ? auth.displayName || auth.username || '操作员' : '未登录';
  const avatarChar = isGuest ? '游' : !auth.enabled ? 'S' : (auth.displayName || auth.username || 'L').slice(0, 1).toUpperCase();
  const roleText = isGuest ? '游客模式' : auth.superAdmin ? '超级管理员' : roleDisplayName(auth.role);
  const pillText = isGuest ? '游客' : !auth.enabled ? `免登沙盒 · ${roleText}` : roleText;
  const formattedExpiry = auth.expiresAt ? formatTs(auth.expiresAt) : '长期有效';

  const closeMenu = useCallback(() => setMenuOpen(false), []);
  usePopoverDismiss(wrapRef, menuOpen, closeMenu);
  useNativeDialog(dialogRef, drawerOpen, () => {
    setActiveSection('info');
    onCloseDrawer();
  });

  const handleRefreshSession = async () => {
    setRefreshing(true);
    try {
      await onRefreshAuth();
      toast('会话与权限状态已同步');
    } finally {
      setRefreshing(false);
    }
  };

  const handleSwitchAccount = async () => {
    setMenuOpen(false);
    const currentHash = window.location.hash && window.location.hash !== '#/login'
      ? window.location.hash
      : '#/workbench';
    await onLogout();
    window.location.hash = isGuest ? '#/login' : `#/login?redirect=${encodeURIComponent(currentHash)}`;
  };

  const handleJumpSection = (sec: (typeof PROFILE_SECTIONS)[number]) => {
    setActiveSection(sec.id);
    document.getElementById(sec.domId)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  const copyCommand = async (cmd: string) => {
    try {
      await navigator.clipboard.writeText(cmd);
      toast('已复制启动命令');
    } catch {
      toast('自动复制失败，请手动复制');
    }
  };

  const activeSectionLabel =
    PROFILE_SECTIONS.find((s) => s.id === activeSection)?.label || '个人资料与权限';

  return (
    <>
      <div className="mp-account-wrap" ref={wrapRef}>
        <button
          type="button"
          className={`mp-account-trigger ${menuOpen || drawerOpen ? 'is-open' : ''}`}
          data-testid="account-menu-trigger"
          aria-haspopup="menu"
          aria-expanded={menuOpen}
          aria-label={demoOnly ? '用户账号菜单' : '个人中心与账号菜单'}
          title={demoOnly ? `${displayName} (${roleText})` : `${displayName} (${roleText}) · 点击打开个人中心菜单`}
          onClick={() => {
            setMenuOpen((v) => {
              const next = !v;
              if (next && !demoOnly) {
                void import('./AccountProfilePanel');
              }
              return next;
            });
          }}
        >
          <span className={`mp-account-avatar tone-${roleTone}`} aria-hidden="true">
            <span className="num">{avatarChar}</span>
            <span
              className={`mp-account-status-dot ${
                !auth.enabled || auth.authenticated ? 'is-online' : 'is-offline'
              }`}
            />
          </span>

          <span className="mp-account-name">{displayName}</span>
          <span className="mp-account-role-pill">{pillText}</span>

          <SvgIcon className="mp-account-caret" size={12} viewBox="0 0 12 12" d="M3 4.5 6 7.5l3-3" />
        </button>

        {menuOpen && (
          <div className="mp-account-popover" role="menu" aria-label="账号与安全菜单">
            <div className="mp-account-popover-head">
              <span className={`mp-account-avatar lg tone-${roleTone}`} aria-hidden="true">
                <span className="num">{avatarChar}</span>
              </span>
              <div className="mp-account-popover-meta">
                <div className="mp-account-popover-title">
                  <strong>{displayName}</strong>
                  <span className={`tag ${auth.authenticated ? 'ok' : !auth.enabled ? 'warn' : 'warn'}`}>
                    {isGuest ? '游客预览' : !auth.enabled ? '免登沙盒' : auth.authenticated ? '在线' : '未认证'}
                  </span>
                </div>
                <div className="mp-account-popover-sub num">
                  @{auth.username || 'LOCAL'} · {roleText}
                  {isAgent ? ' · AI AGENT' : ''}
                </div>
                {auth.enabled && auth.authenticated && !isGuest && (auth.tenantName || auth.tenantId) && (
                  <div className="mp-account-popover-tenant">
                    <span>工作区：</span>
                    <strong>{auth.tenantName || auth.tenantId}</strong>
                  </div>
                )}
                {auth.enabled && auth.authenticated && !isGuest && (
                  <div className="mp-account-popover-exp num">令牌有效至 {formattedExpiry}</div>
                )}
              </div>
            </div>

            {!demoOnly && (
              <div className="mp-account-popover-list">
                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item"
                  data-testid="account-open-profile"
                  onClick={() => {
                    setMenuOpen(false);
                    onOpenDrawer();
                  }}
                >
                  <SvgIcon><circle cx="8" cy="5.5" r="2.5" /><path d="M3.2 13.4c.7-2.2 2.5-3.4 4.8-3.4s4.1 1.2 4.8 3.4" /></SvgIcon>
                  <span>个人中心与权限矩阵</span>
                  <span className="mp-menu-hint">▸</span>
                </button>

                <a
                  href="#/ai-hub"
                  role="menuitem"
                  className="mp-menu-item"
                  onClick={() => setMenuOpen(false)}
                >
                  <SvgIcon><rect x="2.5" y="3" width="11" height="10" rx="2" /><path d="M5.5 6.8h5M5.5 9.5h3.2" /></SvgIcon>
                  <span>AI 协作与 MCP 接入中心</span>
                  <span className="mp-menu-hint">25</span>
                </a>

                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item"
                  disabled={refreshing}
                  onClick={() => {
                    setMenuOpen(false);
                    void handleRefreshSession();
                  }}
                >
                  <SvgIcon d="M13.2 8A5.2 5.2 0 1 1 11.7 4.3M13.2 2.8v2.6h-2.6" />
                  <span>{refreshing ? '正在刷新会话…' : '刷新会话状态'}</span>
                </button>

                {adminVisible && (
                  <>
                    <div className="mp-menu-divider" role="separator" />
                    <a
                      href="#/users"
                      role="menuitem"
                      className="mp-menu-item"
                      onClick={() => setMenuOpen(false)}
                    >
                      <SvgIcon><path d="M8 2.1 13 4v3.8c0 3-2 5-5 6.1-3-1.1-5-3.1-5-6.1V4l5-1.9Z" /><circle cx="8" cy="7.2" r="1.4" /></SvgIcon>
                      <span>用户权限管理</span>
                    </a>
                    <a
                      href="#/audit-logs"
                      role="menuitem"
                      className="mp-menu-item"
                      onClick={() => setMenuOpen(false)}
                    >
                      <SvgIcon><rect x="2.6" y="2.4" width="10.8" height="11.2" rx="1.4" /><path d="M5.2 5.8h5.6M5.2 8.4h5.6M5.2 11h3.6" /></SvgIcon>
                      <span>全站操作审计</span>
                    </a>
                  </>
                )}

                <div className="mp-menu-divider" role="separator" />
                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item"
                  onClick={() => {
                    setMenuOpen(false);
                    onOpenSettings('general');
                  }}
                >
                  <SvgIcon><path d="M8 2.1 13.1 5v6L8 13.9 2.9 11V5L8 2.1Z" /><circle cx="8" cy="8" r="2.1" /></SvgIcon>
                  <span>系统与引擎设置</span>
                </button>
              </div>
            )}

            {(auth.enabled && auth.authenticated) || isGuest ? (
              <div className="mp-account-popover-foot">
                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item"
                  data-testid="account-switch-btn"
                  onClick={() => void handleSwitchAccount()}
                >
                  <SvgIcon d="M3 5.5h8.8M9.5 3.2 12 5.5 9.5 7.8M13 10.5H4.2M6.5 8.2 4 10.5l2.5 2.3" />
                  <span>{isGuest ? '登录正式账号' : '切换操作员账号'}</span>
                </button>
                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item is-danger"
                  data-testid="account-logout-btn"
                  onClick={() => {
                    setMenuOpen(false);
                    void onLogout();
                  }}
                >
                  <SvgIcon d="M6.5 13.5H3.8a1.3 1.3 0 0 1-1.3-1.3V3.8a1.3 1.3 0 0 1 1.3-1.3h2.7M10.5 11l3-3-3-3M13.5 8H6.2" />
                  <span>{isGuest ? '退出游客模式' : '退出登录并吊销令牌'}</span>
                </button>
              </div>
            ) : (
              <div className="mp-account-popover-foot">
                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item"
                  data-testid="sandbox-auth-guide-btn"
                  onClick={() => {
                    setMenuOpen(false);
                    setGuideOpen(true);
                  }}
                >
                  <span>免登沙盒 · 开启企业 RBAC 认证指引</span>
                  <span className="mp-menu-hint">▸</span>
                </button>
              </div>
            )}
          </div>
        )}
      </div>

      {/* 居中原生 <dialog> 个人中心与认证指引弹窗（游客/演示模式彻底省略） */}
      {!demoOnly && (
        <>
          <dialog
        ref={dialogRef}
        id="account-profile-dialog"
        closedby="any"
        aria-labelledby="profile-dialog-title"
        className="native-modal-dialog mp-account-dialog"
      >
        <div className="sc-head">
          <div className="mp-dlg-breadcrumb">
            <span className={`mp-account-avatar tone-${roleTone}`} aria-hidden="true">
              <span className="num">{avatarChar}</span>
            </span>
            {drawerOpen ? (
              <h1 id="profile-dialog-title">个人中心</h1>
            ) : (
              <span id="profile-dialog-title">个人中心</span>
            )}
            <span className="mp-dlg-crumb-sep" aria-hidden="true">
              /
            </span>
            <span className="mp-dlg-crumb-cur">{activeSectionLabel}</span>
          </div>

          <div className="sc-head-right">
            <kbd className="sc-kbd" aria-hidden="true">
              ESC
            </kbd>
            <button
              type="button"
              className="sc-close-btn"
              aria-label="关闭个人中心"
              onClick={() => dialogRef.current?.close()}
            >
              <SvgIcon strokeWidth={1.6} d="M4 4l8 8M12 4l-8 8" />
              <span>关闭</span>
            </button>
          </div>
        </div>

        <div className="mp-account-body">
          <nav className="mp-account-rail" aria-label="个人中心分组">
            {PROFILE_SECTIONS.map((sec) => {
              const active = activeSection === sec.id;
              return (
                <button
                  key={sec.id}
                  type="button"
                  className={`mp-account-rail-btn ${active ? 'is-active' : ''}`}
                  onClick={() => handleJumpSection(sec)}
                >
                  {sec.icon}
                  <span>{sec.label}</span>
                </button>
              );
            })}
          </nav>

          <div className="mp-account-scroll">
            {drawerOpen && (
              <Suspense fallback={<div className="loading">正在加载个人中心…</div>}>
                <AccountProfilePanel
                  auth={auth}
                  onLogout={onLogout}
                  onRefreshAuth={onRefreshAuth}
                  onOpenSettingsTab={(tab) => {
                    onOpenSettings(tab || 'general');
                  }}
                />
              </Suspense>
            )}
          </div>
        </div>
      </dialog>

      <ModalDialog
        open={guideOpen}
        title="如何开启企业 5 角色 RBAC 认证模式"
        maxWidth={580}
        onClose={() => setGuideOpen(false)}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div className="sec-feedback is-warn">
            <strong>当前服务运行在免登沙盒（cutdemo.auth.enabled=false）</strong>
            <span>免登模式下前端自动以 LOCAL（ADMIN）放行，适合单机快速体验。开启企业认证后将按 5 大岗位角色隔离写操作并留存全站审计日志。</span>
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
            <strong style={{ fontSize: 12.5 }}>方式 1：使用仓内一键启动脚本（PowerShell）</strong>
            <div className="aihub-check-item" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, padding: '6px 10px', borderRadius: 6, background: 'var(--cp-surface-subtle)', border: '1px solid var(--cp-divider)' }}>
              <code className="num" style={{ fontSize: 11.5 }}>powershell -ExecutionPolicy Bypass -File scripts/start-enterprise-auth.ps1</code>
              <button type="button" className="btn sm" onClick={() => void copyCommand('powershell -ExecutionPolicy Bypass -File scripts/start-enterprise-auth.ps1')}>复制</button>
            </div>
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
            <strong style={{ fontSize: 12.5 }}>方式 2：环境变量手动启动</strong>
            <pre className="sec-audit-detail-pre">{`CUTDEMO_AUTH_ENABLED=true\nCUTDEMO_AUTH_SECRET=<不少于32位的随机签名密钥>\njava -jar target/cutdemotwo-*.jar`}</pre>
          </div>
          <div style={{ fontSize: 12, color: 'var(--cp-ink-2)', lineHeight: 1.6 }}>
            <strong>预置 5 角色演示账号（AuthService 首次空库自动播种）：</strong>
            <div className="num" style={{ marginTop: 4 }}>admin / planner / operator / inspector / warehouse（可在登录页点击角色卡快捷填入账号）</div>
          </div>
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <a href="#/users" className="btn sm" onClick={() => setGuideOpen(false)}>预配置用户与 Agent →</a>
            <button type="button" className="btn pri sm" onClick={() => setGuideOpen(false)}>知道了</button>
          </div>
        </div>
      </ModalDialog>
        </>
      )}
    </>
  );
};
