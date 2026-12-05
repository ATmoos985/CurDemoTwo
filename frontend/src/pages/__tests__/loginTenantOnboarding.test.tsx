import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { AuthSession } from '../../utils/authClient';
import { LoginPage } from '../LoginPage';

describe('LoginPage 多租户企业注册与邀请接入 SSR 验证', () => {
  const unauthSession: AuthSession = {
    enabled: true,
    authenticated: false,
    username: '',
    displayName: '未登录',
    role: 'OPERATOR',
    roles: [],
    tenantId: 'default'
  };

  it('企业认证未登录态同时提供账号登录、创建企业工作区双页签与游客模式入口', () => {
    const html = renderToStaticMarkup(
      React.createElement(LoginPage, {
        auth: unauthSession,
        onAuthenticated: vi.fn()
      })
    );
    expect(html).toContain('账号登录');
    expect(html).toContain('创建企业工作区');
    expect(html).toContain('data-testid="login-tab-signin"');
    expect(html).toContain('data-testid="login-tab-register"');
    expect(html).toContain('data-testid="login-guest-btn"');
  });

  it('携带 inviteCode 时直接进入受邀加入工作区流程', () => {
    const html = renderToStaticMarkup(
      React.createElement(LoginPage, {
        auth: unauthSession,
        inviteCode: 'INV-2026-DEMO',
        onAuthenticated: vi.fn()
      })
    );
    expect(html).toContain('受邀加入企业工作区');
    expect(html).toContain('data-testid="login-invite-flow"');
    expect(html).not.toContain('data-testid="login-tab-register"');
  });

  it('免登沙盒模式保持原有快捷入口，不显示多租户注册页签', () => {
    const sandboxSession: AuthSession = {
      enabled: false,
      authenticated: false,
      username: 'LOCAL',
      displayName: '本机免登',
      role: 'ADMIN',
      roles: ['ADMIN'],
      tenantId: 'default'
    };
    const html = renderToStaticMarkup(
      React.createElement(LoginPage, {
        auth: sandboxSession,
        onAuthenticated: vi.fn()
      })
    );
    expect(html).toContain('免登沙盒模式');
    expect(html).toContain('data-testid="login-guest-btn"');
    expect(html).not.toContain('data-testid="login-tab-register"');
  });
});
