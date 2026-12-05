import { Dispatch, SetStateAction, useEffect, useState } from 'react';
import { requestJSON, toast } from '../lib/core/util.js';
import {
  StudioSettings,
  applyAppearanceToDocument,
  loadStudioSettings
} from '../store/studioSettings';
import {
  AuthSession,
  LOCAL_FALLBACK_SESSION,
  fetchAuthMe,
  installAuthFetchInterceptor,
  logoutServer,
  roleDisplayName,
  setActiveTenantId,
  toAuthSessionFromLogin
} from '../utils/authClient';
import { ParsedRoute, buildLoginHash } from '../utils/routeUtils';
import { isDemoShowcaseSession } from '../utils/rbacPermissions';
import { canAccessAdminSecurity } from '../utils/securityApi';
import { WorkspaceTabItem, loadInitialWorkspaceTabs } from '../utils/workspaceTabs';

export interface AppShellHealthSummary {
  ok: boolean;
  workers?: number;
  engineCount?: number;
}

export interface UseAppShellSessionOptions {
  route: ParsedRoute;
  lastContentRoute: ParsedRoute;
  isSettingsLikePage: (page: string) => boolean;
  updateStudioSettings: (next: StudioSettings) => void;
  setSettingsOpen: Dispatch<SetStateAction<boolean>>;
  setProfileOpen: Dispatch<SetStateAction<boolean>>;
  setExpandedCats: Dispatch<SetStateAction<Record<string, boolean>>>;
  setWorkspaceTabs: Dispatch<SetStateAction<WorkspaceTabItem[]>>;
}

export function useAppShellSession({
  route,
  lastContentRoute,
  isSettingsLikePage,
  updateStudioSettings,
  setSettingsOpen,
  setProfileOpen,
  setExpandedCats,
  setWorkspaceTabs
}: UseAppShellSessionOptions) {
  const [health, setHealth] = useState<AppShellHealthSummary>({ ok: false });
  const [refreshingHealth, setRefreshingHealth] = useState(false);
  const [auth, setAuth] = useState<AuthSession>(LOCAL_FALLBACK_SESSION);
  const [authLoaded, setAuthLoaded] = useState<boolean>(false);
  const [authNotice, setAuthNotice] = useState<string>('');
  const [authReloadKey, setAuthReloadKey] = useState<number>(0);

  const isDemoMode = isDemoShowcaseSession(auth);

  const refreshHealth = () => {
    setRefreshingHealth(true);
    Promise.all([
      requestJSON('/api/v2/health').catch(() => null),
      requestJSON('/api/v2/capabilities').catch(() => null)
    ])
      .then(([h, c]) => {
        const availableEngines =
          (c?.engines || []).filter((e: any) => e.available).length +
          (c?.slittingEngine?.available ? 1 : 0);
        setHealth({
          ok: h?.status === 'UP',
          workers: c?.limits?.workers,
          engineCount: availableEngines || undefined
        });
      })
      .finally(() => {
        window.setTimeout(() => setRefreshingHealth(false), 320);
      });
  };

  useEffect(() => {
    const uninstall = installAuthFetchInterceptor({
      onUnauthorized: () => {
        setAuth((prev) =>
          prev.enabled ? { ...prev, authenticated: false } : { ...prev, enabled: true, authenticated: false }
        );
        setAuthNotice('会话令牌已失效或已过期，请重新登录');
        if (!location.hash.startsWith('#/login')) {
          window.location.replace(buildLoginHash(location.hash));
        }
      },
      onSessionRefreshed: (refreshed) => {
        setAuth((prev) => toAuthSessionFromLogin(refreshed, prev));
      }
    });
    fetchAuthMe().then((session) => {
      setAuth(session);
      setAuthLoaded(true);
      if (session.enabled && !session.authenticated) {
        if (!location.hash.startsWith('#/login')) {
          window.location.replace(buildLoginHash(location.hash));
        }
      } else {
        const reloaded = loadStudioSettings();
        updateStudioSettings(reloaded);
        applyAppearanceToDocument(reloaded.appearance, reloaded.accentColor);
        refreshHealth();
      }
    });
    return () => uninstall();
  }, []);

  useEffect(() => {
    if (authLoaded && auth.enabled && !auth.authenticated && route.page !== 'login') {
      window.location.replace(buildLoginHash(location.hash));
      return;
    }
    if (authLoaded && isDemoMode && route.page !== 'login') {
      setSettingsOpen(false);
      setProfileOpen(false);
      if (route.page !== 'overview' && route.page !== 'showcase') {
        window.location.replace('#/overview');
      }
    }
  }, [authLoaded, auth.enabled, auth.authenticated, isDemoMode, route.page]);

  const handleRefreshAuth = async () => {
    const session = await fetchAuthMe();
    setAuth(session);
  };

  const syncTenantLocalPreferences = (session: AuthSession) => {
    setActiveTenantId(session.isGuest ? 'default' : session.tenantId || 'default');
    const reloaded = loadStudioSettings();
    updateStudioSettings(reloaded);
    applyAppearanceToDocument(reloaded.appearance, reloaded.accentColor);
    const contentRoute =
      isSettingsLikePage(route.page) || route.page === 'profile' ? lastContentRoute : route;
    setWorkspaceTabs(
      loadInitialWorkspaceTabs(
        contentRoute,
        canAccessAdminSecurity(session),
        location.hash,
        isDemoShowcaseSession(session)
      )
    );
  };

  const handleAuthenticated = (session: AuthSession) => {
    const demoSession = isDemoShowcaseSession(session);
    setAuth(session);
    setAuthLoaded(true);
    setAuthNotice('');
    syncTenantLocalPreferences(session);
    setAuthReloadKey((k) => k + 1);
    if (demoSession) {
      setSettingsOpen(false);
      setProfileOpen(false);
      setExpandedCats((prev) => ({ ...prev, 'demo-showcase': true }));
    }
    refreshHealth();
    toast(
      session.isGuest
        ? '已进入游客预览模式（仅开放产品宣传页与示例库）'
        : session.mustChangePassword
        ? `欢迎回来，${session.displayName}；管理员已标记需修改初始密码`
        : `欢迎回来，${session.displayName}（${session.superAdmin ? '超级管理员' : roleDisplayName(session.role)}）`
    );
  };

  const handleTenantSwitched = (
    nextSession: AuthSession,
    summary: { tenantId: string; tenantName: string }
  ) => {
    setAuth(nextSession);
    syncTenantLocalPreferences(nextSession);
    setAuthReloadKey((k) => k + 1);
    refreshHealth();
    toast(`已切换至工作区：${summary.tenantName}`);
  };

  const handleLogout = async () => {
    const wasGuest = Boolean(auth.isGuest);
    await logoutServer();
    if (!auth.enabled) {
      setAuth({ ...LOCAL_FALLBACK_SESSION });
    } else {
      setAuth((prev) => ({
        ...prev,
        authenticated: false,
        username: '',
        displayName: '未登录',
        actorType: 'USER',
        agentId: null,
        scopes: [],
        isGuest: false,
        tenantId: 'default',
        tenantName: undefined,
        tenants: undefined
      }));
    }
    setAuthNotice(
      wasGuest
        ? '已退出游客模式，请登录账号或重新以游客进入'
        : '您已退出当前企业账号，请重新登录'
    );
    if (auth.enabled || wasGuest) {
      window.location.replace('#/login');
    }
  };

  return {
    health,
    setHealth,
    refreshingHealth,
    refreshHealth,
    auth,
    setAuth,
    authLoaded,
    authNotice,
    authReloadKey,
    isDemoMode,
    handleRefreshAuth,
    handleAuthenticated,
    handleTenantSwitched,
    handleLogout
  };
}
