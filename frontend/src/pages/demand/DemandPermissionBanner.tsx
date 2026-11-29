import React from 'react';
import { AuthSession } from '../../utils/authClient';
import { RoleReadOnlyBanner } from '../../components/RoleGuardedAction';

export interface DemandPermissionBannerProps {
  auth?: AuthSession;
  actionSummary?: string;
}

/**
 * 需求域只读角色提示条：统一委托 RoleReadOnlyBanner 展示 PLAN_WRITE 权限边界。
 */
export const DemandPermissionBanner: React.FC<DemandPermissionBannerProps> = ({
  auth,
  actionSummary = '新建/修改需求、写入需求池或管理纸样模板需排产计划员 (PLANNER) 或系统管理员 (ADMIN) 权限。'
}) => (
  <RoleReadOnlyBanner
    auth={auth}
    capability="PLAN_WRITE"
    actionSummary={actionSummary}
    testId="demand-readonly-banner"
  />
);
