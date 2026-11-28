import React from 'react';
import { AuthSession } from '../../utils/authClient';
import { canWriteDemandPlan, formatDemandRoleLabel } from './demandCreateTypes';

export interface DemandPermissionBannerProps {
  auth?: AuthSession;
  actionSummary?: string;
}

/**
 * 需求域只读角色提示条：当开启企业认证且当前用户不具备 PLAN_WRITE（ADMIN/PLANNER）权限时展示。
 */
export const DemandPermissionBanner: React.FC<DemandPermissionBannerProps> = ({
  auth,
  actionSummary = '新建/修改需求、写入需求池或管理纸样模板'
}) => {
  if (canWriteDemandPlan(auth)) return null;
  const roleLabel = formatDemandRoleLabel(auth);
  return (
    <div className="dc-perm-banner" role="status" data-testid="demand-readonly-banner">
      <span className="dc-perm-badge">只读模式</span>
      <span>
        当前登录角色为 <strong>{roleLabel}</strong>，{actionSummary}需要{' '}
        <strong>系统管理员 (ADMIN)</strong> 或 <strong>排产计划员 (PLANNER)</strong> 权限。
      </span>
    </div>
  );
};
