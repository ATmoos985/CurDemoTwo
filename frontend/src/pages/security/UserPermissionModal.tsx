import React, { useEffect, useMemo, useState } from 'react';
import { ModalDialog } from '../../components/ModalDialog';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { toast } from '../../lib/core/util.js';
import { roleDisplayName } from '../../utils/authClient';
import {
  ALL_USER_ROLES,
  CAPABILITY_DEFINITIONS,
  CapabilityDomain,
  resolveDefaultPermissionsForRoles
} from '../../utils/rbacPermissions';
import {
  ROLE_OPTIONS,
  UserAccountView,
  updateUser
} from '../../utils/securityApi';

export interface UserPermissionModalProps {
  target: UserAccountView | null;
  callerIsSuperAdmin: boolean;
  onClose: () => void;
  onSaved: () => Promise<void> | void;
}

export const UserPermissionModal: React.FC<UserPermissionModalProps> = ({
  target,
  callerIsSuperAdmin,
  onClose,
  onSaved
}) => {
  const [primaryRole, setPrimaryRole] = useState('PLANNER');
  const [extraRoles, setExtraRoles] = useState<string[]>(['PLANNER']);
  const [useCustomPerms, setUseCustomPerms] = useState(false);
  const [customPerms, setCustomPerms] = useState<CapabilityDomain[]>(['READ_ONLY']);
  const [submitting, setSubmitting] = useState(false);
  const [errMsg, setErrMsg] = useState('');

  useEffect(() => {
    if (!target) return;
    const baseRole = target.role || 'OPERATOR';
    const currentRoles =
      Array.isArray(target.roles) && target.roles.length > 0 ? target.roles : [baseRole];
    setPrimaryRole(baseRole);
    setExtraRoles(Array.from(new Set([baseRole, ...currentRoles])));
    const hasCustom = Array.isArray(target.customPermissions);
    setUseCustomPerms(hasCustom);
    const initialPerms = hasCustom
      ? (target.customPermissions as CapabilityDomain[])
      : resolveDefaultPermissionsForRoles(currentRoles);
    setCustomPerms(
      initialPerms.includes('READ_ONLY') ? initialPerms : ['READ_ONLY', ...initialPerms]
    );
    setErrMsg('');
  }, [target]);

  const normalizedRoles = useMemo(
    () => Array.from(new Set([primaryRole, ...extraRoles.filter((r) => ALL_USER_ROLES.includes(r as any))])),
    [primaryRole, extraRoles]
  );

  const inheritedPerms = useMemo(
    () => resolveDefaultPermissionsForRoles(normalizedRoles),
    [normalizedRoles]
  );

  const displayedPerms = useCustomPerms ? customPerms : inheritedPerms;
  const isLockedSuperAdmin = Boolean(target?.superAdmin);

  const toggleExtraRole = (roleCode: string) => {
    if (isLockedSuperAdmin) return;
    if (roleCode === primaryRole) return;
    setExtraRoles((prev) =>
      prev.includes(roleCode) ? prev.filter((r) => r !== roleCode) : [...prev, roleCode]
    );
  };

  const togglePermission = (domain: CapabilityDomain) => {
    if (isLockedSuperAdmin || domain === 'READ_ONLY') return;
    const base = useCustomPerms ? customPerms : inheritedPerms;
    const next = base.includes(domain)
      ? base.filter((d) => d !== domain)
      : [...base, domain];
    setUseCustomPerms(true);
    setCustomPerms(next.includes('READ_ONLY') ? next : ['READ_ONLY', ...next]);
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!target || submitting) return;
    if (isLockedSuperAdmin) {
      onClose();
      return;
    }
    setErrMsg('');
    setSubmitting(true);
    try {
      await updateUser(target.username, {
        displayName: target.displayName || target.username,
        role: primaryRole,
        roles: normalizedRoles,
        ...(useCustomPerms
          ? { customPermissions: customPerms }
          : { resetPermissionsToDefault: true }),
        department: target.department || '',
        phone: target.phone || ''
      });
      toast(`已更新 ${target.username} 的角色组合与权限配置`);
      onClose();
      await onSaved();
    } catch (err: any) {
      setErrMsg(err?.message || '保存权限配置失败');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <ModalDialog
      open={Boolean(target)}
      title={`多角色与细粒度权限配置：${target?.username || ''}`}
      maxWidth={640}
      onClose={onClose}
    >
      {target && (
        <form className="sec-dialog-form" onSubmit={handleSave}>
          {errMsg && (
            <div className="sec-feedback is-err" role="alert">
              <span>{errMsg}</span>
            </div>
          )}

          {isLockedSuperAdmin && (
            <div className="sec-feedback is-ok" role="status">
              <strong>超级管理员权限锁定保护</strong>
              <span>
                <CodeBadge>{target.username}</CodeBadge> 为系统最高超级管理员，恒定拥有全部 6 大能力域权限，不可降级或收窄权限。
              </span>
            </div>
          )}

          <div className="sec-form-two-col">
            <div className="sec-field-group">
              <label htmlFor="perm-primary-role">主岗位角色</label>
              <select
                id="perm-primary-role"
                className="field"
                disabled={isLockedSuperAdmin}
                value={primaryRole}
                onChange={(e) => {
                  const next = e.target.value;
                  setPrimaryRole(next);
                  setExtraRoles((prev) => Array.from(new Set([next, ...prev])));
                }}
              >
                {ROLE_OPTIONS.filter((r) => callerIsSuperAdmin || r.value !== 'ADMIN' || primaryRole === 'ADMIN').map((r) => (
                  <option key={r.value} value={r.value}>
                    {r.label}
                  </option>
                ))}
              </select>
            </div>

            <div className="sec-field-group">
              <label>授权模式</label>
              <div style={{ display: 'flex', gap: 6, alignItems: 'center', minHeight: 34 }}>
                <button
                  type="button"
                  className={`btn sm ${!useCustomPerms ? 'pri' : ''}`}
                  disabled={isLockedSuperAdmin}
                  onClick={() => {
                    setUseCustomPerms(false);
                    setCustomPerms(inheritedPerms);
                  }}
                >
                  按角色默认继承
                </button>
                <button
                  type="button"
                  className={`btn sm ${useCustomPerms ? 'pri' : ''}`}
                  disabled={isLockedSuperAdmin}
                  onClick={() => {
                    setUseCustomPerms(true);
                    setCustomPerms(displayedPerms);
                  }}
                >
                  自定义细粒度覆写
                </button>
              </div>
            </div>
          </div>

          <div className="sec-field-group">
            <label>兼岗角色组合（多选并集，解决一人多岗协同）</label>
            <div className="sec-checkbox-grid">
              {ROLE_OPTIONS.map((opt) => {
                const checked = normalizedRoles.includes(opt.value);
                const disabled =
                  isLockedSuperAdmin ||
                  opt.value === primaryRole ||
                  (!callerIsSuperAdmin && opt.value === 'ADMIN');
                return (
                  <label
                    key={opt.value}
                    className={`sec-checkbox-chip ${checked ? 'is-checked' : ''}`}
                    style={disabled ? { opacity: 0.72, cursor: 'default' } : undefined}
                  >
                    <input
                      type="checkbox"
                      checked={checked}
                      disabled={disabled}
                      onChange={() => toggleExtraRole(opt.value)}
                    />
                    <span>
                      <strong>{roleDisplayName(opt.value)}</strong>{' '}
                      <span className="muted num">({opt.value})</span>
                      {opt.value === primaryRole && <span className="muted"> · 主岗</span>}
                    </span>
                  </label>
                );
              })}
            </div>
          </div>

          <div className="sec-field-group">
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
              <label>6 大能力域细粒度开关</label>
              {useCustomPerms && !isLockedSuperAdmin && (
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => {
                    setUseCustomPerms(false);
                    setCustomPerms(inheritedPerms);
                  }}
                >
                  恢复角色默认
                </button>
              )}
            </div>
            <div className="sec-perm-switch-list">
              {CAPABILITY_DEFINITIONS.map((def) => {
                const active = isLockedSuperAdmin || displayedPerms.includes(def.domain);
                const inherited = inheritedPerms.includes(def.domain);
                const adminBlocked = !callerIsSuperAdmin && def.domain === 'ADMIN_SECURITY';
                const disabled = isLockedSuperAdmin || def.domain === 'READ_ONLY' || adminBlocked;
                return (
                  <label
                    key={def.domain}
                    className={`sec-perm-switch-item ${active ? 'is-active' : ''}`}
                    style={disabled ? { opacity: 0.8 } : { cursor: 'pointer' }}
                  >
                    <div>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                        <strong style={{ fontSize: 12.5 }}>{def.label}</strong>
                        <code className="num" style={{ fontSize: 10.5 }}>{def.domain}</code>
                        {useCustomPerms && active !== inherited && (
                          <span className={`tag ${active ? 'ok' : 'warn'}`}>
                            {active ? '特批授予' : '已收回'}
                          </span>
                        )}
                      </div>
                      <div className="muted" style={{ fontSize: 11, marginTop: 2 }}>{def.summary}</div>
                    </div>
                    <input
                      type="checkbox"
                      checked={active}
                      disabled={disabled}
                      onChange={() => togglePermission(def.domain)}
                    />
                  </label>
                );
              })}
            </div>
          </div>

          <div className="sec-dialog-foot">
            <button type="button" className="btn sm" onClick={onClose}>
              {isLockedSuperAdmin ? '关闭' : '取消'}
            </button>
            {!isLockedSuperAdmin && (
              <button type="submit" className="btn pri sm" disabled={submitting}>
                {submitting ? '正在保存…' : '保存权限配置'}
              </button>
            )}
          </div>
        </form>
      )}
    </ModalDialog>
  );
};
