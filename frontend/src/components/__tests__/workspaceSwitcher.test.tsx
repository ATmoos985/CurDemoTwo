import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { AuthSession } from '../../utils/authClient';
import { WorkspaceSwitcher } from '../WorkspaceSwitcher';

const ADMIN_MULTI_TENANT_AUTH: AuthSession = {
  enabled: true,
  authenticated: true,
  username: 'admin',
  displayName: '陈厂长',
  role: 'ADMIN',
  roles: ['ADMIN'],
  actorType: 'USER',
  agentId: null,
  scopes: [],
  superAdmin: false,
  permissions: ['READ_ONLY', 'PLAN_WRITE', 'ADMIN_SECURITY'],
  tenantId: 'plant-alpha',
  tenantName: '华东一厂',
  tenants: [
    {
      id: 'plant-alpha',
      name: '华东一厂',
      role: 'ADMIN',
      industryPackId: 'curtain',
      planTier: 'PRO'
    },
    {
      id: 'plant-beta',
      name: '板材二厂',
      role: 'PLANNER',
      industryPackId: 'board',
      planTier: 'ENTERPRISE'
    }
  ]
};

const OPERATOR_AUTH: AuthSession = {
  enabled: true,
  authenticated: true,
  username: 'op_01',
  displayName: '王师傅',
  role: 'OPERATOR',
  roles: ['OPERATOR'],
  actorType: 'USER',
  agentId: null,
  scopes: [],
  superAdmin: false,
  permissions: ['READ_ONLY', 'EXECUTION_WRITE'],
  tenantId: 'plant-alpha',
  tenantName: '华东一厂',
  tenants: [
    {
      id: 'plant-alpha',
      name: '华东一厂',
      role: 'OPERATOR',
      industryPackId: 'curtain',
      planTier: 'FREE'
    }
  ]
};

describe('WorkspaceSwitcher SSR 渲染与权限可见性验证', () => {
  it('默认收起态渲染当前工作区名称、套餐徽标及可访问菜单触发器', () => {
    const html = renderToStaticMarkup(
      React.createElement(WorkspaceSwitcher, {
        auth: ADMIN_MULTI_TENANT_AUTH,
        onTenantSwitched: vi.fn()
      })
    );
    expect(html).toContain('华东一厂');
    expect(html).toContain('PRO');
    expect(html).toContain('data-testid="workspace-switcher-trigger"');
    expect(html).toContain('aria-haspopup="menu"');
    expect(html).not.toContain('板材二厂');
  });

  it('管理员展开工作区菜单时列出全部租户、新建入口与管理员专属邀请入口', () => {
    const html = renderToStaticMarkup(
      React.createElement(WorkspaceSwitcher, {
        auth: ADMIN_MULTI_TENANT_AUTH,
        defaultOpen: true,
        onTenantSwitched: vi.fn()
      })
    );
    expect(html).toContain('华东一厂');
    expect(html).toContain('板材二厂');
    expect(html).toContain('ENT');
    expect(html).toContain('窗帘 / 家纺布艺');
    expect(html).toContain('板材 / 定制家具');
    expect(html).toContain('data-testid="workspace-create-trigger"');
    expect(html).toContain('data-testid="workspace-invite-trigger"');
    expect(html).toContain('邀请成员加入工作区');
  });

  it('非管理员操作员视图隐藏邀请成员入口及邀请弹窗', () => {
    const html = renderToStaticMarkup(
      React.createElement(WorkspaceSwitcher, {
        auth: OPERATOR_AUTH,
        defaultOpen: true,
        onTenantSwitched: vi.fn()
      })
    );
    expect(html).toContain('华东一厂');
    expect(html).toContain('FREE');
    expect(html).toContain('data-testid="workspace-create-trigger"');
    expect(html).not.toContain('data-testid="workspace-invite-trigger"');
    expect(html).not.toContain('邀请成员加入工作区');
  });

  it('缺少 tenants 列表时自动以当前租户兜底渲染，且支持无 planTier 时省略套餐徽标', () => {
    const fallbackAuth: AuthSession = {
      enabled: true,
      authenticated: true,
      username: 'planner1',
      displayName: '李计划',
      role: 'PLANNER',
      roles: ['PLANNER'],
      tenantId: 'default',
      tenantName: '默认工作区'
    };
    const html = renderToStaticMarkup(
      React.createElement(WorkspaceSwitcher, {
        auth: fallbackAuth,
        defaultOpen: true,
        onTenantSwitched: vi.fn()
      })
    );
    expect(html).toContain('默认工作区');
    expect(html).toContain('data-testid="workspace-option-default"');
    expect(html).not.toContain('mp-workspace-tier');
  });
});
