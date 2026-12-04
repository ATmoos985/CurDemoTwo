import React from 'react';
import { roleDisplayName } from '../../utils/authClient';
import {
  ALL_USER_ROLES,
  ROLE_RESPONSIBILITIES,
  getRoleCapabilityMatrix
} from '../../utils/rbacPermissions';
import type { PermissionCatalog, UserAccountView } from '../../utils/securityApi';

export interface RolePermissionMatrixPanelProps {
  users: UserAccountView[];
  catalog?: PermissionCatalog | null;
}

export const RolePermissionMatrixPanel: React.FC<RolePermissionMatrixPanelProps> = ({
  users,
  catalog
}) => {
  const matrixRows = getRoleCapabilityMatrix();

  const roleUserCount = (roleCode: string): number =>
    users.filter(
      (u) => u.role === roleCode || (Array.isArray(u.roles) && u.roles.includes(roleCode))
    ).length;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
      <section className="box sec-card" data-testid="admin-rbac-matrix" aria-label="6 角色 6 能力域权限对照矩阵">
        <div className="sec-card-head">
          <div>
            <h2>6 角色 × 6 能力域权限对照矩阵</h2>
            <span className="muted" style={{ fontSize: 12 }}>
              与服务端 AuthSecurityFilter 1:1 对齐；其中{' '}
              <code className="num">@{catalog?.superAdminUsername || 'admin'}</code>{' '}
              为超级管理员，恒定拥有全部 6 项能力域且不可被降级或禁用。
            </span>
          </div>
          <span className="sec-super-badge">超级管理员统御底座</span>
        </div>

        <div className="sec-table-wrap">
          <table className="t">
            <thead>
              <tr>
                <th>业务能力域与受控路径</th>
                {ALL_USER_ROLES.map((role) => (
                  <th key={role}>
                    <div>{roleDisplayName(role)}</div>
                    <span className="muted num" style={{ display: 'block', fontSize: 10.5, fontWeight: 400 }}>
                      {role} · {roleUserCount(role)} 人
                    </span>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {matrixRows.map((row) => {
                const serverDef = catalog?.permissions.find((p) => p.permission === row.domain);
                return (
                  <tr key={row.domain}>
                    <td>
                      <strong style={{ fontSize: 12 }}>{serverDef?.label || row.label}</strong>
                      <div className="muted" style={{ fontSize: 11, marginTop: 2 }}>
                        {serverDef?.summary || row.summary}
                      </div>
                      {serverDef?.endpointsHint && (
                        <div className="muted num" style={{ fontSize: 10.5, marginTop: 2 }}>
                          {serverDef.endpointsHint}
                        </div>
                      )}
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
                );
              })}
            </tbody>
          </table>
        </div>
      </section>

      <section className="box sec-card" aria-label="岗位角色职责说明">
        <div className="sec-card-head">
          <div>
            <h2>岗位职责与兼岗授信说明</h2>
            <span className="muted" style={{ fontSize: 12 }}>
              支持在「用户与授权」中为同一操作员勾选多个岗位角色，或针对单个用户显式开启/收回能力域。
            </span>
          </div>
        </div>
        <div className="sec-checkbox-grid">
          {ALL_USER_ROLES.map((role) => (
            <div
              key={role}
              style={{
                padding: '10px 12px',
                borderRadius: 8,
                border: '1px solid var(--cp-divider)',
                background: 'var(--cp-surface-subtle)',
                display: 'flex',
                flexDirection: 'column',
                gap: 4
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <strong style={{ fontSize: 12.5 }}>
                  {roleDisplayName(role)} <span className="muted num">({role})</span>
                </strong>
                <span className="tag kind num">{roleUserCount(role)} 账号</span>
              </div>
              <span className="muted" style={{ fontSize: 11.5, lineHeight: 1.5 }}>
                {ROLE_RESPONSIBILITIES[role]}
              </span>
            </div>
          ))}
        </div>
      </section>
    </div>
  );
};
