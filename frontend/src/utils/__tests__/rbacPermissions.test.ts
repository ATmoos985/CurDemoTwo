import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { RoleGuardedButton, RoleReadOnlyBanner } from '../../components/RoleGuardedAction';
import { AccountMenuDrawer } from '../../components/AccountMenuDrawer';
import { WorkspaceTabBar } from '../../components/WorkspaceTabBar';
import type { AuthSession } from '../authClient';
import {
  ALL_USER_ROLES,
  CapabilityDomain,
  canAgentUseScope,
  canIssueAllAgents,
  canManageMyAgents,
  canPerformAction,
  describeCapabilityGuard,
  getRoleCapabilityMatrix,
  isDemoShowcaseSession,
  resolveDefaultPermissionsForRoles
} from '../rbacPermissions';
import { issueMyAgent, listMyAgents, revokeMyAgent } from '../securityApi';

function makeSession(overrides: Partial<AuthSession> = {}): AuthSession {
  const role = overrides.role !== undefined ? overrides.role : 'PLANNER';
  const roles = overrides.roles !== undefined ? overrides.roles : (role ? [role] : []);
  return {
    enabled: true,
    authenticated: true,
    username: 'user',
    displayName: '测试用户',
    role,
    roles,
    actorType: 'USER',
    agentId: null,
    scopes: [],
    ...overrides
  };
}

const ALL_DOMAINS: CapabilityDomain[] = [
  'READ_ONLY',
  'PLAN_WRITE',
  'EXECUTION_WRITE',
  'QUALITY_WRITE',
  'WAREHOUSE_WRITE',
  'ADMIN_SECURITY'
];

describe('rbacPermissions 权限单一事实源（对齐 AuthSecurityFilter.java:246-320）', () => {
  it('免登模式（enabled=false）对所有 6 大能力域放行', () => {
    const local = makeSession({ enabled: false, authenticated: false, username: 'LOCAL', role: 'ADMIN' });
    for (const domain of ALL_DOMAINS) {
      expect(canPerformAction(local, domain)).toBe(true);
    }
    expect(canManageMyAgents(local)).toBe(true);
    expect(canIssueAllAgents(local)).toBe(true);
  });

  it('未登录会话（enabled=true && !authenticated）拒绝所有能力域', () => {
    const anon = makeSession({ enabled: true, authenticated: false, username: '', role: '' });
    for (const domain of ALL_DOMAINS) {
      expect(canPerformAction(anon, domain)).toBe(false);
    }
    expect(canManageMyAgents(anon)).toBe(false);
    expect(canIssueAllAgents(anon)).toBe(false);
  });

  it('5 个企业人工角色的 6 维能力边界精确匹配后端规则', () => {
    const expected: Record<(typeof ALL_USER_ROLES)[number], Record<CapabilityDomain, boolean>> = {
      ADMIN: {
        READ_ONLY: true,
        PLAN_WRITE: true,
        EXECUTION_WRITE: true,
        QUALITY_WRITE: true,
        WAREHOUSE_WRITE: true,
        ADMIN_SECURITY: true
      },
      PLANNER: {
        READ_ONLY: true,
        PLAN_WRITE: true,
        EXECUTION_WRITE: true,
        QUALITY_WRITE: false,
        WAREHOUSE_WRITE: false,
        ADMIN_SECURITY: false
      },
      OPERATOR: {
        READ_ONLY: true,
        PLAN_WRITE: false,
        EXECUTION_WRITE: true,
        QUALITY_WRITE: false,
        WAREHOUSE_WRITE: false,
        ADMIN_SECURITY: false
      },
      INSPECTOR: {
        READ_ONLY: true,
        PLAN_WRITE: false,
        EXECUTION_WRITE: false,
        QUALITY_WRITE: true,
        WAREHOUSE_WRITE: false,
        ADMIN_SECURITY: false
      },
      WAREHOUSE: {
        READ_ONLY: true,
        PLAN_WRITE: false,
        EXECUTION_WRITE: false,
        QUALITY_WRITE: false,
        WAREHOUSE_WRITE: true,
        ADMIN_SECURITY: false
      },
      DEMO: {
        READ_ONLY: true,
        PLAN_WRITE: false,
        EXECUTION_WRITE: false,
        QUALITY_WRITE: false,
        WAREHOUSE_WRITE: false,
        ADMIN_SECURITY: false
      }
    };

    for (const role of ALL_USER_ROLES) {
      const session = makeSession({ username: role.toLowerCase(), role, roles: [role] });
      for (const domain of ALL_DOMAINS) {
        expect(canPerformAction(session, domain), `${role} -> ${domain}`).toBe(expected[role][domain]);
      }
    }
  });

  it('AI Agent 主体严禁写入业务落库/报工/质检/仓储/系统管理，仅可按 scopes 只读', () => {
    const agent = makeSession({
      username: 'agent:AGT-01',
      role: 'AGENT',
      roles: ['AGENT'],
      actorType: 'AGENT',
      agentId: 'AGT-01',
      scopes: ['DEMAND_READ', 'PLAN_COMPUTE', 'DRAFT_WRITE']
    });

    expect(canPerformAction(agent, 'READ_ONLY')).toBe(true);
    expect(canPerformAction(agent, 'PLAN_WRITE')).toBe(false);
    expect(canPerformAction(agent, 'EXECUTION_WRITE')).toBe(false);
    expect(canPerformAction(agent, 'QUALITY_WRITE')).toBe(false);
    expect(canPerformAction(agent, 'WAREHOUSE_WRITE')).toBe(false);
    expect(canPerformAction(agent, 'ADMIN_SECURITY')).toBe(false);
    expect(canManageMyAgents(agent)).toBe(false);
    expect(canIssueAllAgents(agent)).toBe(false);

    expect(canAgentUseScope(agent, 'DEMAND_READ')).toBe(true);
    expect(canAgentUseScope(agent, 'INVENTORY_READ')).toBe(false);

    const emptyAgent = makeSession({
      actorType: 'AGENT',
      agentId: 'AGT-02',
      scopes: []
    });
    expect(canPerformAction(emptyAgent, 'READ_ONLY')).toBe(false);
  });

  it('canManageMyAgents 仅放行 ADMIN 与 PLANNER', () => {
    expect(canManageMyAgents(makeSession({ role: 'ADMIN' }))).toBe(true);
    expect(canManageMyAgents(makeSession({ role: 'PLANNER' }))).toBe(true);
    expect(canManageMyAgents(makeSession({ role: 'OPERATOR' }))).toBe(false);
    expect(canManageMyAgents(makeSession({ role: 'INSPECTOR' }))).toBe(false);
    expect(canManageMyAgents(makeSession({ role: 'WAREHOUSE' }))).toBe(false);
    expect(canManageMyAgents(makeSession({ role: 'DEMO' }))).toBe(false);
    expect(isDemoShowcaseSession(makeSession({ role: 'DEMO' }))).toBe(true);
    expect(isDemoShowcaseSession(makeSession({ role: 'PLANNER' }))).toBe(false);
    expect(isDemoShowcaseSession(makeSession({ enabled: false, authenticated: false, role: 'DEMO' }))).toBe(false);
    expect(isDemoShowcaseSession(makeSession({ enabled: false, authenticated: true, username: 'guest', role: 'DEMO', isGuest: true }))).toBe(true);
    expect(isDemoShowcaseSession(makeSession({ enabled: true, authenticated: true, username: 'guest', role: 'DEMO', isGuest: true }))).toBe(true);
  });

  it('游客/演示模式下右上角 AccountMenuDrawer 与 WorkspaceTabBar 仅保留用户与页签，隐藏设置和额外项目菜单', () => {
    const guestSession = makeSession({
      enabled: true,
      authenticated: true,
      username: 'guest',
      displayName: '游客',
      role: 'DEMO',
      isGuest: true
    });
    const accountHtml = renderToStaticMarkup(
      React.createElement(AccountMenuDrawer, {
        auth: guestSession,
        drawerOpen: false,
        demoOnly: true,
        onOpenDrawer: () => {},
        onCloseDrawer: () => {},
        onRefreshAuth: async () => {},
        onLogout: () => {},
        onOpenSettings: () => {}
      })
    );
    expect(accountHtml).toContain('游客');
    expect(accountHtml).not.toContain('demo-toggle-theme-btn');
    expect(accountHtml).not.toContain('系统与引擎设置');
    expect(accountHtml).not.toContain('个人中心');
    expect(accountHtml).not.toContain('AI 协作');

    const tabBarHtml = renderToStaticMarkup(
      React.createElement(WorkspaceTabBar, {
        tabs: [{ id: 'overview', label: 'CutPlan 概览', href: '#/overview', pinned: true }],
        activeTabId: 'overview',
        navCollapsed: true,
        demoOnly: true,
        onToggleNavCollapsed: () => {},
        onSelectTab: () => {},
        onCloseTab: () => {},
        onCloseOthers: () => {},
        onCloseAll: () => {},
        renderIcon: () => null
      })
    );
    expect(tabBarHtml).not.toContain('mp-tabs-more-wrap');
  });

  it('describeCapabilityGuard 与 RoleGuardedButton / RoleReadOnlyBanner 输出准确的权限说明', () => {
    const planner = makeSession({ role: 'PLANNER', displayName: '李排产' });
    const guard = describeCapabilityGuard(planner, 'QUALITY_WRITE');
    expect(guard.allowed).toBe(false);
    expect(guard.reason).toContain('INSPECTOR');
    expect(guard.reason).toContain('排产计划员');

    const btnHtml = renderToStaticMarkup(
      React.createElement(
        RoleGuardedButton,
        { auth: planner, capability: 'QUALITY_WRITE', className: 'btn pri sm' },
        '提交验布放行'
      )
    );
    expect(btnHtml).toContain('disabled=""');
    expect(btnHtml).toContain('data-guard-allowed="false"');
    expect(btnHtml).toContain('提交验布放行');

    const bannerHtml = renderToStaticMarkup(
      React.createElement(RoleReadOnlyBanner, {
        auth: planner,
        capability: 'WAREHOUSE_WRITE',
        actionSummary: '当前仅可查看出入库台账。'
      })
    );
    expect(bannerHtml).toContain('只读浏览模式');
    expect(bannerHtml).toContain('WAREHOUSE');

    const admin = makeSession({ role: 'ADMIN' });
    const adminBanner = renderToStaticMarkup(
      React.createElement(RoleReadOnlyBanner, { auth: admin, capability: 'WAREHOUSE_WRITE' })
    );
    expect(adminBanner).toBe('');
  });

  it('getRoleCapabilityMatrix 完整覆盖 6 大能力域', () => {
    const matrix = getRoleCapabilityMatrix();
    expect(matrix).toHaveLength(6);
    expect(matrix.map((m) => m.domain)).toEqual(ALL_DOMAINS);
  });

  it('securityApi 个人 Agent 凭据封装正确请求 /api/v2/auth/my-agents', async () => {
    const calls: Array<{ url: string; method: string; body?: any }> = [];
    const mockFetch = (async (url: RequestInfo | URL, init?: RequestInit) => {
      const u = String(url);
      const m = String(init?.method || 'GET');
      const b = init?.body ? JSON.parse(String(init.body)) : undefined;
      calls.push({ url: u, method: m, body: b });
      if (u === '/api/v2/auth/my-agents' && m === 'GET') {
        return new Response(JSON.stringify({ items: [{ agentId: 'AGT-MY-1', name: '我的助手', scopes: ['DEMAND_READ'] }] }), { status: 200 });
      }
      if (u === '/api/v2/auth/my-agents' && m === 'POST') {
        return new Response(JSON.stringify({ agent: { agentId: 'AGT-MY-2', name: b.name, scopes: b.scopes }, token: 'tok-123' }), { status: 201 });
      }
      return new Response(JSON.stringify({ agentId: 'AGT-MY-2', enabled: false, revokedAt: 12345 }), { status: 200 });
    }) as any;

    const list = await listMyAgents(mockFetch);
    expect(list).toHaveLength(1);
    expect(list[0].agentId).toBe('AGT-MY-1');

    const issued = await issueMyAgent({ name: '副驾驶', scopes: ['DEMAND_READ', 'PLAN_COMPUTE'] }, mockFetch);
    expect(issued.token).toBe('tok-123');

    const revoked = await revokeMyAgent('AGT-MY-2', '过期轮换', mockFetch);
    expect(revoked.enabled).toBe(false);
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'GET /api/v2/auth/my-agents',
      'POST /api/v2/auth/my-agents',
      'POST /api/v2/auth/my-agents/AGT-MY-2/revoke'
    ]);
  });

  it('支持超级管理员直通、多角色兼岗并集及细粒度自定义权限覆写', () => {
    const superAdmin = makeSession({
      username: 'admin',
      role: 'ADMIN',
      roles: ['ADMIN'],
      superAdmin: true,
      permissions: ['READ_ONLY']
    });
    for (const domain of ALL_DOMAINS) {
      expect(canPerformAction(superAdmin, domain)).toBe(true);
    }

    const combo = makeSession({
      username: 'combo_user',
      role: 'PLANNER',
      roles: ['PLANNER', 'WAREHOUSE']
    });
    expect(canPerformAction(combo, 'PLAN_WRITE')).toBe(true);
    expect(canPerformAction(combo, 'EXECUTION_WRITE')).toBe(true);
    expect(canPerformAction(combo, 'WAREHOUSE_WRITE')).toBe(true);
    expect(canPerformAction(combo, 'QUALITY_WRITE')).toBe(false);
    expect(canPerformAction(combo, 'ADMIN_SECURITY')).toBe(false);
    expect(resolveDefaultPermissionsForRoles(['PLANNER', 'WAREHOUSE'])).toEqual([
      'READ_ONLY',
      'PLAN_WRITE',
      'EXECUTION_WRITE',
      'WAREHOUSE_WRITE'
    ]);

    const customOverride = makeSession({
      username: 'custom_op',
      role: 'OPERATOR',
      roles: ['OPERATOR'],
      permissions: ['READ_ONLY', 'EXECUTION_WRITE', 'QUALITY_WRITE']
    });
    expect(canPerformAction(customOverride, 'QUALITY_WRITE')).toBe(true);
    expect(canPerformAction(customOverride, 'PLAN_WRITE')).toBe(false);
  });
});
