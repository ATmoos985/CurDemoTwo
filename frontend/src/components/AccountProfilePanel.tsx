import React, { useMemo, useState } from 'react';
import { toast } from '../lib/core/util.js';
import {
  StudioAccentColor,
  StudioThemeMode,
  applyAccentToDocument,
  applyThemeToDocument
} from '../store/studioSettings';
import { useStudioSettingsStore } from '../store/selectors';
import { AuthSession, clearAuthToken, roleDisplayName } from '../utils/authClient';
import { canAccessAdminSecurity, changeOwnPassword } from '../utils/securityApi';
import {
  AccentColorPicker,
  BinarySegmented,
  SegmentedPill,
  SettingsGroupCard,
  SettingsRow
} from './ui/SettingsPrimitives';
import type { SettingsTabId } from '../store/studioSettings';

export interface AccountProfilePanelProps {
  auth: AuthSession;
  onLogout: () => Promise<void> | void;
  onRefreshAuth?: () => Promise<void>;
  onOpenSettingsTab?: (tab?: SettingsTabId) => void;
  layout?: 'grid' | 'stack';
}

function getRolePermissions(role: string | undefined, isAgent: boolean): string[] {
  if (isAgent) {
    return ['自动化排料调度', '按授权作用域调用'];
  }
  switch (String(role || 'ADMIN').toUpperCase()) {
    case 'ADMIN':
      return ['订单管理', '排料工作台', '方案与工单', '材料库存', '系统与审计'];
    case 'PLANNER':
      return ['订单管理', '排料工作台', '方案与工单', '材料台账浏览'];
    case 'OPERATOR':
      return ['领料执行', '完工报工', '工单打印'];
    case 'INSPECTOR':
      return ['质检复检', '判废转料头', '实耗核销'];
    case 'WAREHOUSE':
      return ['母卷与余料库存', '出入库台账', '条码打印'];
    default:
      return ['工作台基础操作'];
  }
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

  const isAgent = String(auth.actorType || 'USER').toUpperCase() === 'AGENT';
  const canChangePassword = auth.enabled && auth.authenticated && !isAgent;
  const adminVisible = canAccessAdminSecurity(auth);
  const roleText = roleDisplayName(auth.role);
  const displayName = !auth.enabled
    ? '本地免登用户'
    : auth.displayName || auth.username || '操作员';
  const avatarChar = (auth.displayName || auth.username || 'L').slice(0, 1).toUpperCase();
  const roleTone = isAgent ? 'agent' : String(auth.role || 'ADMIN').toLowerCase();
  const rolePermissions = useMemo(
    () => getRolePermissions(auth.role, isAgent),
    [auth.role, isAgent]
  );

  const formattedExpiry = auth.enabled
    ? auth.expiresAt
      ? new Date(auth.expiresAt).toLocaleString('zh-CN', { hour12: false })
      : '企业会话长期有效'
    : '本地免登运行中';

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

  return (
    <div className="mp-cfg-stream">
      {/* 卡片 1：个人资料 */}
      <SettingsGroupCard
        id="profile-section-info"
        ariaLabelledBy="profile-info-title"
      >
        <div className="mp-profile-hero-row">
          <div className="mp-profile-hero-left">
            <span className={`mp-account-avatar lg tone-${roleTone}`} aria-hidden="true">
              <span className="num">{avatarChar}</span>
            </span>
            <div>
              <div className="mp-profile-hero-name">
                <strong id="profile-info-title">{displayName}</strong>
                <span className="tag ok">{roleText}</span>
              </div>
              <div className="mp-profile-hero-sub num">
                @{auth.username || 'LOCAL'} · {auth.enabled ? '企业认证会话' : '单机免登模式'}
              </div>
            </div>
          </div>
          <span className={`tag ${auth.authenticated || !auth.enabled ? 'ok' : 'warn'}`}>
            {!auth.enabled ? '在线 · 免登' : auth.authenticated ? '已认证在线' : '未认证'}
          </span>
        </div>

        <SettingsRow label="登录账号">
          <span className="mp-cfg-readonly-val num">{auth.username || 'LOCAL'}</span>
        </SettingsRow>

        <SettingsRow label="所属角色与身份">
          <span className="mp-cfg-readonly-val">
            {roleText}{' '}
            <span className="muted num" style={{ fontSize: 12 }}>
              ({auth.role || 'NONE'}) · {isAgent ? 'AI AGENT（受限自动化主体）' : 'USER（人工操作员）'}
            </span>
          </span>
        </SettingsRow>

        <SettingsRow label="我的工作权限" description="当前账号在工作台可操作的业务模块">
          <div className="mp-perm-tags">
            {rolePermissions.map((perm) => (
              <span key={perm} className="mp-perm-tag">
                {perm}
              </span>
            ))}
          </div>
        </SettingsRow>

        <SettingsRow label="会话有效期">
          <span className="mp-cfg-readonly-val num">{formattedExpiry}</span>
        </SettingsRow>

        {(auth.agentId || (auth.scopes && auth.scopes.length > 0)) && (
          <details className="mp-cfg-fold">
            <summary>查看自动化凭证与作用域详情</summary>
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

      {/* 卡片 2：个人偏好（即改即生效） */}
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

      {/* 卡片 3：账号与安全 */}
      <SettingsGroupCard
        id="profile-section-security"
        title="账号与安全"
        titleId="profile-pwd-title"
      >
        {!auth.enabled ? (
          <SettingsRow
            label="登录密码管理"
            description="当前处于本地免登模式，无需设置或修改登录密码"
          >
            <span className="mp-cfg-notice-inline">免登运行中</span>
          </SettingsRow>
        ) : isAgent ? (
          <SettingsRow
            label="自动化主体凭证"
            description="AI Agent 凭证由系统管理员在「用户与 Agent 管理」页面统一签发或吊销"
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
          <SettingsRow
            label="同步会话与权限"
            description="向服务端重新确认当前角色与授权状态"
          >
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
              <button
                type="button"
                className="btn sm"
                onClick={() => onOpenSettingsTab('users')}
              >
                前往管理 →
              </button>
            </SettingsRow>
            <SettingsRow
              label="全站操作审计"
              description="按操作人、时间范围与单据检索操作流水"
            >
              <button
                type="button"
                className="btn sm"
                onClick={() => onOpenSettingsTab('audit')}
              >
                查看审计 →
              </button>
            </SettingsRow>
          </>
        )}

        {auth.enabled && auth.authenticated && (
          <SettingsRow
            label="退出当前登录"
            description="立即退出登录并使当前访问令牌失效"
          >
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
