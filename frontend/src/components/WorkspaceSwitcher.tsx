import React, { useEffect, useMemo, useRef, useState } from 'react';
import '../styles/security-views.css';
import { toast } from '../lib/core/util.js';
import {
  AuthSession,
  DEFAULT_TENANT_ID,
  TenantSummary,
  normalizeTenantId,
  roleDisplayName,
  toAuthSessionFromLogin
} from '../utils/authClient';
import { ROLE_OPTIONS, canAccessAdminSecurity } from '../utils/securityApi';
import {
  CreateInviteResult,
  INDUSTRY_PRESET_OPTIONS,
  IndustryPackPresetId,
  buildInviteFullUrl,
  createTenantInvite,
  createTenantWorkspace,
  fetchMyTenants,
  formatInviteExpiry,
  industryPackLabel,
  switchTenantWorkspace
} from '../utils/tenantApi';

export interface WorkspaceSwitcherProps {
  auth: AuthSession;
  defaultOpen?: boolean;
  onTenantSwitched: (
    session: AuthSession,
    summary: { tenantId: string; tenantName: string }
  ) => void;
  onTenantsUpdated?: (tenants: TenantSummary[]) => void;
}

const PLAN_TIER_LABELS: Record<string, string> = {
  FREE: 'FREE',
  STARTER: 'STARTER',
  PRO: 'PRO',
  ENTERPRISE: 'ENT'
};

function formatPlanTier(tier?: string | null): string | null {
  const clean = String(tier || '').trim().toUpperCase();
  if (!clean) return null;
  return PLAN_TIER_LABELS[clean] || clean;
}

export const WorkspaceSwitcher: React.FC<WorkspaceSwitcherProps> = ({
  auth,
  defaultOpen = false,
  onTenantSwitched,
  onTenantsUpdated
}) => {
  const [menuOpen, setMenuOpen] = useState(defaultOpen);
  const [tenants, setTenants] = useState<TenantSummary[]>(() => auth.tenants ?? []);
  const [loadingTenants, setLoadingTenants] = useState(false);
  const [switchingTenantId, setSwitchingTenantId] = useState<string | null>(null);

  // 新建企业/厂区弹窗状态
  const [createOpen, setCreateOpen] = useState(false);
  const [newTenantName, setNewTenantName] = useState('');
  const [newIndustryPack, setNewIndustryPack] = useState<IndustryPackPresetId>('curtain');
  const [createSubmitting, setCreateSubmitting] = useState(false);
  const [createError, setCreateError] = useState('');

  // 邀请成员弹窗状态
  const [inviteOpen, setInviteOpen] = useState(false);
  const [inviteRole, setInviteRole] = useState('PLANNER');
  const [inviteEmailHint, setInviteEmailHint] = useState('');
  const [inviteTtlHours, setInviteTtlHours] = useState(72);
  const [inviteSubmitting, setInviteSubmitting] = useState(false);
  const [inviteError, setInviteError] = useState('');
  const [inviteResult, setInviteResult] = useState<CreateInviteResult | null>(null);

  const wrapRef = useRef<HTMLDivElement | null>(null);
  const createDialogRef = useRef<HTMLDialogElement | null>(null);
  const inviteDialogRef = useRef<HTMLDialogElement | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    if (Array.isArray(auth.tenants)) {
      setTenants(auth.tenants);
    }
  }, [auth.tenants]);

  const currentTenantId = normalizeTenantId(auth.tenantId);

  const effectiveTenants = useMemo<TenantSummary[]>(() => {
    if (tenants.length > 0) return tenants;
    return [
      {
        id: currentTenantId,
        name: auth.tenantName || (currentTenantId === DEFAULT_TENANT_ID ? '默认工作区' : currentTenantId),
        role: auth.role || 'ADMIN'
      }
    ];
  }, [tenants, currentTenantId, auth.tenantName, auth.role]);

  const currentTenant = useMemo(
    () => effectiveTenants.find((t) => t.id === currentTenantId) || effectiveTenants[0],
    [effectiveTenants, currentTenantId]
  );

  const currentTenantName =
    auth.tenantName ||
    currentTenant?.name ||
    (currentTenantId === DEFAULT_TENANT_ID ? '默认工作区' : currentTenantId);
  const planBadge = formatPlanTier(currentTenant?.planTier);
  const isTenantAdmin =
    canAccessAdminSecurity(auth) ||
    String(currentTenant?.role || auth.role || '').toUpperCase() === 'ADMIN';

  // 点击外部或 ESC 关闭工作区弹出菜单
  useEffect(() => {
    if (!menuOpen) return;
    const onPointerDown = (e: MouseEvent) => {
      if (wrapRef.current && !wrapRef.current.contains(e.target as Node)) {
        setMenuOpen(false);
      }
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        setMenuOpen(false);
      }
    };
    document.addEventListener('mousedown', onPointerDown);
    window.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('mousedown', onPointerDown);
      window.removeEventListener('keydown', onKeyDown);
    };
  }, [menuOpen]);

  // 展开菜单时按需同步最新工作区列表
  useEffect(() => {
    if (!menuOpen || !auth.enabled || !auth.authenticated || auth.isGuest) return;
    let cancelled = false;
    setLoadingTenants(true);
    fetchMyTenants()
      .then((list) => {
        if (cancelled) return;
        if (list.length > 0) {
          setTenants(list);
          onTenantsUpdated?.(list);
        }
      })
      .catch(() => {
        // 保留已有工作区列表，不打断操作
      })
      .finally(() => {
        if (!cancelled) setLoadingTenants(false);
      });
    return () => {
      cancelled = true;
    };
  }, [menuOpen, auth.enabled, auth.authenticated, auth.isGuest]);

  // 同步两个原生 <dialog> 打开/关闭状态
  useEffect(() => {
    const dialog = createDialogRef.current;
    if (!dialog) return;
    if (createOpen) {
      if (!dialog.open && typeof dialog.showModal === 'function') dialog.showModal();
    } else if (dialog.open) {
      dialog.close();
    }
  }, [createOpen]);

  useEffect(() => {
    const dialog = inviteDialogRef.current;
    if (!dialog) return;
    if (inviteOpen) {
      if (!dialog.open && typeof dialog.showModal === 'function') dialog.showModal();
    } else if (dialog.open) {
      dialog.close();
    }
  }, [inviteOpen]);

  useEffect(() => {
    const createDlg = createDialogRef.current;
    const inviteDlg = inviteDialogRef.current;
    const onCreateClose = () => setCreateOpen(false);
    const onInviteClose = () => setInviteOpen(false);
    createDlg?.addEventListener('close', onCreateClose);
    inviteDlg?.addEventListener('close', onInviteClose);
    return () => {
      createDlg?.removeEventListener('close', onCreateClose);
      inviteDlg?.removeEventListener('close', onInviteClose);
    };
  }, []);

  const handleSelectTenant = async (target: TenantSummary) => {
    if (target.id === currentTenantId) {
      setMenuOpen(false);
      return;
    }
    if (switchingTenantId) return;
    setSwitchingTenantId(target.id);
    try {
      const loginRes = await switchTenantWorkspace(target.id);
      if (!mountedRef.current) return;
      const nextTenants =
        loginRes.tenants && loginRes.tenants.length > 0 ? loginRes.tenants : effectiveTenants;
      setTenants(nextTenants);
      const nextSession = toAuthSessionFromLogin(
        { ...loginRes, tenants: nextTenants },
        auth
      );
      setMenuOpen(false);
      onTenantSwitched(nextSession, {
        tenantId: nextSession.tenantId || target.id,
        tenantName: nextSession.tenantName || target.name
      });
    } catch (err: any) {
      if (!mountedRef.current) return;
      toast(err?.message || '切换工作区失败，请稍后重试', true);
    } finally {
      if (mountedRef.current) setSwitchingTenantId(null);
    }
  };

  const handleCreateTenantSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (createSubmitting) return;
    const cleanName = newTenantName.trim();
    if (!cleanName) {
      setCreateError('请输入企业或厂区名称');
      return;
    }
    setCreateError('');
    setCreateSubmitting(true);
    try {
      const { tenant, login } = await createTenantWorkspace({
        name: cleanName,
        industryPackId: newIndustryPack
      });
      if (!mountedRef.current) return;
      const mergedTenants =
        login.tenants && login.tenants.length > 0
          ? login.tenants
          : [...effectiveTenants.filter((t) => t.id !== tenant.id), tenant];
      setTenants(mergedTenants);
      const nextSession = toAuthSessionFromLogin(
        { ...login, tenantId: tenant.id, tenantName: tenant.name, tenants: mergedTenants },
        auth
      );
      setNewTenantName('');
      setCreateOpen(false);
      onTenantSwitched(nextSession, {
        tenantId: tenant.id,
        tenantName: tenant.name
      });
    } catch (err: any) {
      if (!mountedRef.current) return;
      setCreateError(err?.message || '新建企业/厂区失败，请稍后重试');
    } finally {
      if (mountedRef.current) setCreateSubmitting(false);
    }
  };

  const handleCreateInviteSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (inviteSubmitting) return;
    setInviteError('');
    setInviteSubmitting(true);
    try {
      const res = await createTenantInvite({
        role: inviteRole,
        emailHint: inviteEmailHint.trim() || undefined,
        ttlHours: inviteTtlHours
      });
      if (!mountedRef.current) return;
      setInviteResult(res);
      toast('已生成一次性工作区邀请链接');
    } catch (err: any) {
      if (!mountedRef.current) return;
      setInviteError(err?.message || '生成邀请链接失败');
    } finally {
      if (mountedRef.current) setInviteSubmitting(false);
    }
  };

  const handleCopyInviteLink = async (link: string) => {
    try {
      await navigator.clipboard.writeText(link);
      toast('邀请链接已复制到剪贴板');
    } catch {
      toast('自动复制失败，请手动选中链接复制', true);
    }
  };

  const inviteLinkText = inviteResult
    ? buildInviteFullUrl(inviteResult.inviteCode, inviteResult.invitePath)
    : '';

  return (
    <>
      <div className="mp-workspace-wrap" ref={wrapRef}>
        <button
          type="button"
          className={`mp-workspace-trigger ${menuOpen ? 'is-open' : ''}`}
          data-testid="workspace-switcher-trigger"
          aria-haspopup="menu"
          aria-expanded={menuOpen}
          aria-label={`当前工作区：${currentTenantName}`}
          title={`当前工作区：${currentTenantName}（${currentTenantId}）· 点击切换或管理厂区`}
          onClick={() => setMenuOpen((v) => !v)}
        >
          <span className="mp-workspace-ico" aria-hidden="true">
            <svg
              viewBox="0 0 16 16"
              width="13"
              height="13"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.45"
              strokeLinecap="round"
              strokeLinejoin="round"
            >
              <path d="M2.5 13.5V4.2L7.5 2.5v11M7.5 6.5h6v7M4.5 6.2h1M4.5 8.8h1M10 9h1.2M10 11.2h1.2M1.8 13.5h12.4" />
            </svg>
          </span>
          <span className="mp-workspace-name">{currentTenantName}</span>
          {planBadge && <span className="mp-workspace-tier num">{planBadge}</span>}
          <svg
            className="mp-account-caret"
            viewBox="0 0 12 12"
            width="11"
            height="11"
            fill="none"
            stroke="currentColor"
            strokeWidth="1.5"
            strokeLinecap="round"
            strokeLinejoin="round"
            aria-hidden="true"
          >
            <path d="M3 4.5 6 7.5l3-3" />
          </svg>
        </button>

        {menuOpen && (
          <div className="mp-workspace-popover" role="menu" aria-label="工作区切换与管理">
            <div className="mp-workspace-popover-head">
              <div className="mp-workspace-head-row">
                <strong>当前企业 / 厂区工作区</strong>
                {loadingTenants && <span className="muted num">同步中…</span>}
              </div>
              <div className="mp-workspace-head-sub num">
                {currentTenantId} · {roleDisplayName(currentTenant?.role || auth.role)}
              </div>
            </div>

            <div className="mp-workspace-list" role="group" aria-label="可切换工作区">
              {effectiveTenants.map((item) => {
                const isActive = item.id === currentTenantId;
                const isSwitching = switchingTenantId === item.id;
                const itemTier = formatPlanTier(item.planTier);
                return (
                  <button
                    key={item.id}
                    type="button"
                    role="menuitemradio"
                    aria-checked={isActive}
                    disabled={Boolean(switchingTenantId)}
                    data-testid={`workspace-option-${item.id}`}
                    className={`mp-workspace-item ${isActive ? 'is-active' : ''}`}
                    onClick={() => void handleSelectTenant(item)}
                  >
                    <div className="mp-workspace-item-main">
                      <span className="mp-workspace-item-title">{item.name}</span>
                      <span className="mp-workspace-item-meta num">
                        {roleDisplayName(item.role)}
                        {item.industryPackId ? ` · ${industryPackLabel(item.industryPackId)}` : ''}
                      </span>
                    </div>
                    <div className="mp-workspace-item-right">
                      {itemTier && <span className="mp-workspace-tier num">{itemTier}</span>}
                      {isSwitching ? (
                        <span className="mp-workspace-state num">切换中</span>
                      ) : isActive ? (
                        <span className="mp-workspace-check" aria-label="当前工作区">
                          当前
                        </span>
                      ) : null}
                    </div>
                  </button>
                );
              })}
            </div>

            <div className="mp-account-popover-foot">
              <button
                type="button"
                role="menuitem"
                className="mp-menu-item"
                data-testid="workspace-create-trigger"
                onClick={() => {
                  setMenuOpen(false);
                  setCreateError('');
                  setCreateOpen(true);
                }}
              >
                <svg
                  viewBox="0 0 16 16"
                  width="14"
                  height="14"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.5"
                  strokeLinecap="round"
                  aria-hidden="true"
                >
                  <path d="M8 3.2v9.6M3.2 8h9.6" />
                </svg>
                <span>新建企业 / 厂区</span>
              </button>

              {isTenantAdmin && (
                <button
                  type="button"
                  role="menuitem"
                  className="mp-menu-item"
                  data-testid="workspace-invite-trigger"
                  onClick={() => {
                    setMenuOpen(false);
                    setInviteError('');
                    setInviteResult(null);
                    setInviteOpen(true);
                  }}
                >
                  <svg
                    viewBox="0 0 16 16"
                    width="14"
                    height="14"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.5"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <circle cx="6.5" cy="5.5" r="2.3" />
                    <path d="M2.2 13c.6-2 2.2-3 4.3-3s3.7 1 4.3 3M12 4.8v4.4M9.8 7h4.4" />
                  </svg>
                  <span>邀请成员加入工作区</span>
                </button>
              )}
            </div>
          </div>
        )}
      </div>

      {/* 新建企业/厂区原生模态弹窗 */}
      <dialog
        ref={createDialogRef}
        closedby="any"
        aria-labelledby="workspace-create-title"
        className="native-modal-dialog"
        style={{ ['--modal-max-w' as string]: '480px' } as React.CSSProperties}
      >
        <div className="native-modal-head">
          <h2 id="workspace-create-title">新建企业 / 厂区工作区</h2>
          <button type="button" className="btn sm" onClick={() => setCreateOpen(false)}>
            关闭
          </button>
        </div>
        <div className="native-modal-body">
          <form className="sec-dialog-form" onSubmit={handleCreateTenantSubmit}>
            {createError && (
              <div className="sec-feedback is-err" role="alert">
                <strong>创建失败</strong>
                <span>{createError}</span>
              </div>
            )}

            <div className="sec-field-group">
              <label htmlFor="ws-create-name">企业或厂区名称</label>
              <input
                id="ws-create-name"
                type="text"
                className="field"
                required
                maxLength={64}
                placeholder="例如：华东二厂 · 窗帘家纺车间"
                value={newTenantName}
                onChange={(e) => setNewTenantName(e.target.value)}
              />
            </div>

            <div className="sec-field-group">
              <label>行业工艺预设</label>
              <div className="sec-industry-grid" role="radiogroup" aria-label="选择行业工艺预设">
                {INDUSTRY_PRESET_OPTIONS.map((opt) => {
                  const active = newIndustryPack === opt.id;
                  return (
                    <button
                      key={opt.id}
                      type="button"
                      role="radio"
                      aria-checked={active}
                      className={`sec-industry-chip ${active ? 'is-active' : ''}`}
                      data-testid={`workspace-industry-${opt.id}`}
                      onClick={() => setNewIndustryPack(opt.id)}
                    >
                      <strong>{opt.label}</strong>
                      <span>{opt.subtitle}</span>
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="sec-dialog-foot">
              <button
                type="button"
                className="btn sm"
                disabled={createSubmitting}
                onClick={() => setCreateOpen(false)}
              >
                取消
              </button>
              <button type="submit" className="btn pri sm" disabled={createSubmitting}>
                {createSubmitting ? '正在创建…' : '创建并进入工作区'}
              </button>
            </div>
          </form>
        </div>
      </dialog>

      {/* 邀请成员原生模态弹窗（仅 ADMIN 可见） */}
      {isTenantAdmin && (
        <dialog
          ref={inviteDialogRef}
          closedby="any"
          aria-labelledby="workspace-invite-title"
          className="native-modal-dialog"
          style={{ ['--modal-max-w' as string]: '480px' } as React.CSSProperties}
        >
          <div className="native-modal-head">
            <h2 id="workspace-invite-title">邀请成员加入 · {currentTenantName}</h2>
            <button type="button" className="btn sm" onClick={() => setInviteOpen(false)}>
              关闭
            </button>
          </div>
          <div className="native-modal-body">
            <form className="sec-dialog-form" onSubmit={handleCreateInviteSubmit}>
              {inviteError && (
                <div className="sec-feedback is-err" role="alert">
                  <strong>生成邀请失败</strong>
                  <span>{inviteError}</span>
                </div>
              )}

              <div className="sec-form-two-col">
                <div className="sec-field-group">
                  <label htmlFor="ws-invite-role">授予岗位角色</label>
                  <select
                    id="ws-invite-role"
                    className="field"
                    value={inviteRole}
                    onChange={(e) => setInviteRole(e.target.value)}
                  >
                    {ROLE_OPTIONS.map((opt) => (
                      <option key={opt.value} value={opt.value}>
                        {opt.label}
                      </option>
                    ))}
                  </select>
                </div>

                <div className="sec-field-group">
                  <label htmlFor="ws-invite-ttl">链接有效期</label>
                  <select
                    id="ws-invite-ttl"
                    className="field num"
                    value={inviteTtlHours}
                    onChange={(e) => setInviteTtlHours(Number(e.target.value))}
                  >
                    <option value={24}>24 小时</option>
                    <option value={72}>72 小时（推荐）</option>
                    <option value={168}>7 天（168 小时）</option>
                  </select>
                </div>
              </div>

              <div className="sec-field-group">
                <label htmlFor="ws-invite-hint">被邀请人备注 / 邮箱（选填）</label>
                <input
                  id="ws-invite-hint"
                  type="text"
                  className="field"
                  maxLength={120}
                  placeholder="例如：planner@factory.example 或 张工（二车间）"
                  value={inviteEmailHint}
                  onChange={(e) => setInviteEmailHint(e.target.value)}
                />
              </div>

              {inviteResult && (
                <div className="sec-token-reveal" role="status" data-testid="workspace-invite-result">
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                    <strong>一次性邀请链接已就绪（{roleDisplayName(inviteResult.role)}）</strong>
                    <button
                      type="button"
                      className="btn pri sm"
                      onClick={() => void handleCopyInviteLink(inviteLinkText)}
                    >
                      复制邀请链接
                    </button>
                  </div>
                  <div className="sec-token-code">{inviteLinkText}</div>
                  <span className="muted num" style={{ fontSize: 11 }}>
                    邀请码：{inviteResult.inviteCode} · 有效至 {formatInviteExpiry(inviteResult.expiresAt)}
                  </span>
                </div>
              )}

              <div className="sec-dialog-foot">
                <button
                  type="button"
                  className="btn sm"
                  disabled={inviteSubmitting}
                  onClick={() => setInviteOpen(false)}
                >
                  关闭
                </button>
                <button type="submit" className="btn pri sm" disabled={inviteSubmitting}>
                  {inviteSubmitting
                    ? '正在签发…'
                    : inviteResult
                    ? '重新生成邀请链接'
                    : '生成邀请链接'}
                </button>
              </div>
            </form>
          </div>
        </dialog>
      )}
    </>
  );
};
