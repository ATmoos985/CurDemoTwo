import React, { useState } from 'react';
import type { AuthSession } from '../utils/authClient';
import {
  CapabilityDomain,
  describeCapabilityGuard
} from '../utils/rbacPermissions';

export interface RoleGuardedButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  auth?: AuthSession | null;
  capability: CapabilityDomain;
  children?: React.ReactNode;
}

/**
 * 权限感知操作按钮：
 * - 无权限时保持按钮可见但置灰禁用，并在 `title` 中清晰透出所需角色与当前身份，避免隐藏功能引发误解。
 */
export const RoleGuardedButton: React.FC<RoleGuardedButtonProps> = ({
  auth,
  capability,
  disabled,
  title,
  onClick,
  children,
  ...rest
}) => {
  const guard = describeCapabilityGuard(auth, capability);
  const isDisabled = Boolean(disabled || !guard.allowed);
  const resolvedTitle = !guard.allowed
    ? title
      ? `${title}（${guard.reason}）`
      : guard.reason
    : title;

  return (
    <button
      {...rest}
      disabled={isDisabled}
      aria-disabled={isDisabled}
      title={resolvedTitle}
      data-guard-allowed={guard.allowed ? 'true' : 'false'}
      data-guard-capability={capability}
      onClick={(e) => {
        if (!guard.allowed) {
          e.preventDefault();
          return;
        }
        onClick?.(e);
      }}
    >
      {children}
    </button>
  );
};

export interface RoleReadOnlyBannerProps {
  auth?: AuthSession | null;
  capability: CapabilityDomain;
  actionSummary?: string;
  collapsible?: boolean;
  testId?: string;
}

/**
 * 可折叠的当前角色只读提示条：当用户进入非本人写权限范围的业务页面时明确提示权限边界。
 */
export const RoleReadOnlyBanner: React.FC<RoleReadOnlyBannerProps> = ({
  auth,
  capability,
  actionSummary,
  collapsible = true,
  testId = 'role-readonly-banner'
}) => {
  const [collapsed, setCollapsed] = useState(false);
  const guard = describeCapabilityGuard(auth, capability);

  if (guard.allowed) {
    return null;
  }

  return (
    <div className="sec-feedback is-warn" role="status" data-testid={testId}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
        <strong>只读浏览模式 · 写操作受角色隔离保护</strong>
        {collapsible && (
          <button
            type="button"
            className="btn sm"
            onClick={() => setCollapsed((prev) => !prev)}
          >
            {collapsed ? '展开权限说明' : '收起'}
          </button>
        )}
      </div>
      {!collapsed && (
        <div style={{ fontSize: 12, lineHeight: 1.55 }}>
          <span>{guard.reason}。</span>
          {actionSummary ? <span>{actionSummary}</span> : <span>您可以正常浏览、筛选与导出只读数据。</span>}
        </div>
      )}
    </div>
  );
};
