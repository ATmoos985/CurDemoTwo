import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { AuthSession, roleDisplayName } from '../../utils/authClient';
import { CAPABILITY_DEFINITIONS } from '../../utils/rbacPermissions';
import {
  ROLE_OPTIONS,
  UserAccountView,
  listUsers
} from '../../utils/securityApi';
import {
  ConfirmGovernanceAction,
  ConfirmGovernanceModal,
  CreateUserModal,
  EditUserModal,
  ResetPasswordModal
} from './UserAccountFormModals';
import { UserPermissionModal } from './UserPermissionModal';

export interface UserAccountsPanelProps {
  auth?: AuthSession;
  onCountChange?: (count: number) => void;
  onDataChange?: (users: UserAccountView[]) => void;
}

const SHORT_PERM_LABEL: Record<string, string> = {
  READ_ONLY: '只读',
  PLAN_WRITE: '排产',
  EXECUTION_WRITE: '报工',
  QUALITY_WRITE: '质检',
  WAREHOUSE_WRITE: '仓储',
  ADMIN_SECURITY: '治理'
};

function formatTs(ts: number | null | undefined): string {
  if (!ts) return '—';
  return new Date(ts).toLocaleString('zh-CN', { hour12: false });
}

export const UserAccountsPanel: React.FC<UserAccountsPanelProps> = ({
  auth,
  onCountChange,
  onDataChange
}) => {
  const [users, setUsers] = useState<UserAccountView[]>([]);
  const [loading, setLoading] = useState(true);
  const [errorMsg, setErrorMsg] = useState('');

  const [query, setQuery] = useState('');
  const [roleFilter, setRoleFilter] = useState('ALL');
  const [statusFilter, setStatusFilter] = useState<'ALL' | 'ENABLED' | 'DISABLED'>('ALL');

  const [createOpen, setCreateOpen] = useState(false);
  const [editTarget, setEditTarget] = useState<UserAccountView | null>(null);
  const [permTarget, setPermTarget] = useState<UserAccountView | null>(null);
  const [resetTarget, setResetTarget] = useState<UserAccountView | null>(null);
  const [confirmAction, setConfirmAction] = useState<ConfirmGovernanceAction | null>(null);

  const callerIsSuperAdmin = !auth?.enabled || Boolean(auth?.superAdmin);
  const currentUsername = auth?.username || '';

  const onCountChangeRef = useRef(onCountChange);
  onCountChangeRef.current = onCountChange;
  const onDataChangeRef = useRef(onDataChange);
  onDataChangeRef.current = onDataChange;

  const reload = useCallback(async () => {
    setLoading(true);
    setErrorMsg('');
    try {
      const items = await listUsers();
      setUsers(items);
      onCountChangeRef.current?.(items.length);
      onDataChangeRef.current?.(items);
    } catch (err: any) {
      setErrorMsg(err?.message || '加载用户台账失败');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  const filteredUsers = useMemo(() => {
    const cleanQ = query.trim().toLowerCase();
    return users.filter((u) => {
      if (statusFilter === 'ENABLED' && !u.enabled) return false;
      if (statusFilter === 'DISABLED' && u.enabled) return false;
      if (roleFilter !== 'ALL') {
        const hasRole =
          u.role === roleFilter || (Array.isArray(u.roles) && u.roles.includes(roleFilter));
        if (!hasRole) return false;
      }
      if (cleanQ) {
        const hay = [u.username, u.displayName, u.department || '', u.phone || '']
          .join(' ')
          .toLowerCase();
        if (!hay.includes(cleanQ)) return false;
      }
      return true;
    });
  }, [users, query, roleFilter, statusFilter]);

  return (
    <div className="box sec-card">
      <div className="sec-card-head">
        <div>
          <h2>操作员账户与全站权限治理台账</h2>
          <span className="muted" style={{ fontSize: 12 }}>
            支持多角色兼岗、用户级 6 维能力域覆写、强制踢下线与账号启停；改权/禁用/重置密码均即时吊销存量令牌
          </span>
        </div>
        <div style={{ display: 'flex', gap: 8 }}>
          <button type="button" className="btn sm" onClick={() => void reload()} disabled={loading}>
            刷新
          </button>
          <button
            type="button"
            className="btn pri sm"
            onClick={() => setCreateOpen(true)}
          >
            + 新建操作员
          </button>
        </div>
      </div>

      <div className="sec-filter-bar" role="search" aria-label="用户权限筛选">
        <input
          type="search"
          className="field"
          style={{ width: 220 }}
          placeholder="搜索账号 / 姓名 / 部门 / 电话…"
          aria-label="搜索操作员账号"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
        <select
          className="field"
          style={{ width: 170 }}
          aria-label="按岗位角色筛选"
          value={roleFilter}
          onChange={(e) => setRoleFilter(e.target.value)}
        >
          <option value="ALL">全部岗位角色</option>
          {ROLE_OPTIONS.map((r) => (
            <option key={r.value} value={r.value}>
              {r.label}
            </option>
          ))}
        </select>
        <select
          className="field"
          style={{ width: 130 }}
          aria-label="按启用状态筛选"
          value={statusFilter}
          onChange={(e) => setStatusFilter(e.target.value as 'ALL' | 'ENABLED' | 'DISABLED')}
        >
          <option value="ALL">全部状态</option>
          <option value="ENABLED">仅启用中</option>
          <option value="DISABLED">仅已禁用</option>
        </select>
        {(query || roleFilter !== 'ALL' || statusFilter !== 'ALL') && (
          <button
            type="button"
            className="btn sm"
            onClick={() => {
              setQuery('');
              setRoleFilter('ALL');
              setStatusFilter('ALL');
            }}
          >
            重置筛选
          </button>
        )}
        <span className="muted num" style={{ marginLeft: 'auto', fontSize: 11.5 }}>
          显示 {filteredUsers.length} / {users.length} 人
        </span>
      </div>

      {errorMsg && (
        <div className="sec-feedback is-err" role="alert">
          <span>{errorMsg}</span>
        </div>
      )}

      {loading ? (
        <div className="loading">正在读取用户台账…</div>
      ) : filteredUsers.length === 0 ? (
        <div className="empty">暂无匹配的账户记录</div>
      ) : (
        <div className="sec-table-wrap">
          <table className="t">
            <thead>
              <tr>
                <th>账号与身份</th>
                <th>显示名称 / 部门</th>
                <th>岗位角色组合</th>
                <th>生效能力域</th>
                <th>状态</th>
                <th>版本 / 最近登录</th>
                <th>治理操作</th>
              </tr>
            </thead>
            <tbody>
              {filteredUsers.map((u) => {
                const roles =
                  Array.isArray(u.roles) && u.roles.length > 0 ? u.roles : [u.role];
                const effectivePerms = Array.isArray(u.effectivePermissions)
                  ? u.effectivePermissions
                  : [];
                const isCustom = Array.isArray(u.customPermissions);
                const superProtected = Boolean(u.superAdmin);
                const isSelf = Boolean(currentUsername && currentUsername === u.username);
                const blockedForNonSuper = superProtected && !callerIsSuperAdmin;

                return (
                  <tr key={u.username}>
                    <td>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                        <CodeBadge>{u.username}</CodeBadge>
                        {superProtected && <span className="sec-super-badge">超级管理员</span>}
                        {u.mustChangePassword && <span className="tag warn">待改密</span>}
                      </div>
                    </td>
                    <td>
                      <div style={{ fontWeight: 600 }}>{u.displayName}</div>
                      {(u.department || u.phone) && (
                        <div className="muted" style={{ fontSize: 11 }}>
                          {[u.department, u.phone].filter(Boolean).join(' · ')}
                        </div>
                      )}
                    </td>
                    <td>
                      <div className="sec-role-pills">
                        {roles.map((r) => (
                          <span key={r} className="tag kind">
                            {roleDisplayName(r)} ({r})
                          </span>
                        ))}
                      </div>
                    </td>
                    <td>
                      <div className="sec-perm-pills">
                        {CAPABILITY_DEFINITIONS.map((def) => {
                          const granted = superProtected || effectivePerms.includes(def.domain);
                          const cls = granted
                            ? def.domain === 'ADMIN_SECURITY'
                              ? 'sec-perm-pill is-admin'
                              : 'sec-perm-pill is-granted'
                            : 'sec-perm-pill';
                          return (
                            <span
                              key={def.domain}
                              className={cls}
                              title={`${def.label}：${granted ? '已授权' : '无权'}`}
                            >
                              {SHORT_PERM_LABEL[def.domain] || def.domain}
                            </span>
                          );
                        })}
                        {isCustom && !superProtected && (
                          <span className="tag warn" title="已启用用户级自定义权限覆写">
                            特批
                          </span>
                        )}
                      </div>
                    </td>
                    <td>
                      <span className={`tag ${u.enabled ? 'ok' : 'err'}`}>
                        {u.enabled ? '启用中' : '已禁用'}
                      </span>
                    </td>
                    <td>
                      <div className="num" style={{ fontSize: 12 }}>v{u.tokenVersion}</div>
                      <div className="muted num" style={{ fontSize: 11 }}>
                        {formatTs(u.lastLoginAt)}
                      </div>
                    </td>
                    <td>
                      <div className="sec-table-actions">
                        <button
                          type="button"
                          className="btn sm"
                          disabled={blockedForNonSuper}
                          title={blockedForNonSuper ? '仅超级管理员可配置超管权限' : '配置多角色与细粒度权限'}
                          onClick={() => setPermTarget(u)}
                        >
                          权限配置
                        </button>
                        <button
                          type="button"
                          className="btn sm"
                          disabled={blockedForNonSuper}
                          onClick={() => setEditTarget(u)}
                        >
                          编辑
                        </button>
                        <button
                          type="button"
                          className="btn sm"
                          disabled={blockedForNonSuper}
                          onClick={() => setResetTarget(u)}
                        >
                          重置密码
                        </button>
                        <button
                          type="button"
                          className="btn sm"
                          disabled={blockedForNonSuper}
                          title="递增令牌版本，立即使该账号所有在线会话失效"
                          onClick={() => setConfirmAction({ kind: 'force-logout', user: u })}
                        >
                          强制下线
                        </button>
                        <button
                          type="button"
                          className="btn sm"
                          disabled={superProtected}
                          title={superProtected ? '超级管理员账号受系统保护，不可禁用' : u.enabled ? '禁用账号' : '启用账号'}
                          onClick={() =>
                            setConfirmAction({
                              kind: 'toggle-status',
                              user: u,
                              nextEnabled: !u.enabled
                            })
                          }
                        >
                          {u.enabled ? '禁用' : '启用'}
                        </button>
                        <button
                          type="button"
                          className="btn sm mp-btn-danger"
                          disabled={superProtected || isSelf}
                          title={
                            superProtected
                              ? '超级管理员不可删除'
                              : isSelf
                              ? '不能删除当前正在登录的本人账号'
                              : '永久删除该操作员账号'
                          }
                          onClick={() => setConfirmAction({ kind: 'delete', user: u })}
                        >
                          删除
                        </button>
                        <a
                          className="btn sm"
                          href={`#/audit-logs?actor=${encodeURIComponent(u.username)}`}
                          title={`查看 ${u.username} 的操作审计流水`}
                        >
                          审计流水
                        </a>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}

      <CreateUserModal
        open={createOpen}
        callerIsSuperAdmin={callerIsSuperAdmin}
        onClose={() => setCreateOpen(false)}
        onSuccess={reload}
      />
      <EditUserModal
        target={editTarget}
        callerIsSuperAdmin={callerIsSuperAdmin}
        onClose={() => setEditTarget(null)}
        onSuccess={reload}
      />
      <UserPermissionModal
        target={permTarget}
        callerIsSuperAdmin={callerIsSuperAdmin}
        onClose={() => setPermTarget(null)}
        onSaved={reload}
      />
      <ResetPasswordModal
        target={resetTarget}
        onClose={() => setResetTarget(null)}
        onSuccess={reload}
      />
      <ConfirmGovernanceModal
        action={confirmAction}
        onClose={() => setConfirmAction(null)}
        onSuccess={reload}
      />
    </div>
  );
};
