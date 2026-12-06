import { Dispatch, SetStateAction, useEffect, useRef, useState } from 'react';
import { requestJSON, toast } from '../lib/core/util.js';
import { resetConstraintPackCatalog } from '../lib/domain/industry-profiles.js';
import {
  StudioSettings,
  applyAppearanceToDocument,
  loadStudioSettings
} from '../store/studioSettings';
import { resetTenantRuntimeState } from '../store/selectors';
import {
  AuthSession,
  DEFAULT_TENANT_ID,
  LOCAL_FALLBACK_SESSION,
  fetchAuthMe,
  getActiveTenantId,
  installAuthFetchInterceptor,
  logoutServer,
  normalizeTenantId,
  roleDisplayName,
  setActiveAuthUsername,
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
  setSettingsMounted?: Dispatch<SetStateAction<boolean>>;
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
  setSettingsMounted,
  setExpandedCats,
  setWorkspaceTabs
}: UseAppShellSessionOptions) {
  const [health, setHealth] = useState<AppShellHealthSummary>({ ok: false });
  const [refreshingHealth, setRefreshingHealth] = useState(false);
  const [auth, setAuth] = useState<AuthSession>(LOCAL_FALLBACK_SESSION);
  const [authLoaded, setAuthLoaded] = useState<boolean>(false);
  const [authNotice, setAuthNotice] = useState<string>('');
  const [authReloadKey, setAuthReloadKey] = useState<number>(0);

  const authSeqRef = useRef(0);
  const mountedRef = useRef(true);
  const routeStateRef = useRef({ route, lastContentRoute });
  routeStateRef.current = { route, lastContentRoute };

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      authSeqRef.current += 1;
    };
  }, []);

  const isDemoMode = isDemoShowcaseSession(auth);

  const refreshHealth = () => {
    setRefreshingHealth(true);
    Promise.all([
      requestJSON('/api/v2/health').catch(() => null),
      requestJSON('/api/v2/capabilities').catch(() => null)
    ])
      .then(([h, c]) => {
        if (!mountedRef.current) return;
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
        window.setTimeout(() => {
          if (mountedRef.current) setRefreshingHealth(false);
        }, 320);
      });
  };

  const syncTenantLocalPreferences = (
    session: AuthSession,
    options?: { resetStore?: boolean }
  ) => {
    setActiveTenantId(session.isGuest ? 'default' : session.tenantId || 'default');
    if (options?.resetStore) {
      resetTenantRuntimeState();
      resetConstraintPackCatalog();
    }
    const reloaded = loadStudioSettings();
    updateStudioSettings(reloaded);
    applyAppearanceToDocument(reloaded.appearance, reloaded.accentColor);
    const { route: curRoute, lastContentRoute: curLastContentRoute } = routeStateRef.current;
    const contentRoute =
      isSettingsLikePage(curRoute.page) || curRoute.page === 'profile'
        ? curLastContentRoute
        : curRoute;
    setWorkspaceTabs(
      loadInitialWorkspaceTabs(
        contentRoute,
        canAccessAdminSecurity(session),
        location.hash,
        isDemoShowcaseSession(session)
      )
    );
  };

  useEffect(() => {
    let cancelled = false;
    const seq = ++authSeqRef.current;
    const uninstall = installAuthFetchInterceptor({
      onUnauthorized: () => {
        authSeqRef.current += 1;
        setActiveAuthUsername(null);
        setActiveTenantId('default');
        resetTenantRuntimeState();
        resetConstraintPackCatalog();
        setSettingsOpen(false);
        setProfileOpen(false);
        setSettingsMounted?.(false);
        setAuth((prev) =>
          prev.enabled ? { ...prev, authenticated: false } : { ...prev, enabled: true, authenticated: false }
        );
        setAuthReloadKey((k) => k + 1);
        setAuthNotice('会话令牌已失效或已过期，请重新登录');
        if (!location.hash.startsWith('#/login')) {
          window.location.replace(buildLoginHash(location.hash));
        }
      },
      onSessionRefreshed: (refreshed) => {
        const expectedTenant = normalizeTenantId(refreshed.tenantId);
        setAuth((prev) => {
          const prevTenant = normalizeTenantId(prev.tenantId);
          if (prev.enabled && !prev.authenticated) return prev;
          if (prevTenant !== expectedTenant) return prev;
          return toAuthSessionFromLogin(refreshed, prev);
        });
      }
    });
    const initialTenant = getActiveTenantId();
    fetchAuthMe({ syncGlobals: false }).then((session) => {
      if (cancelled || !mountedRef.current || seq !== authSeqRef.current) return;
      setAuth(session);
      if (session.enabled && !session.authenticated) {
        setActiveAuthUsername(null);
        setActiveTenantId(DEFAULT_TENANT_ID);
        if (initialTenant !== DEFAULT_TENANT_ID) {
          resetTenantRuntimeState();
          resetConstraintPackCatalog();
        }
        setAuthLoaded(true);
        if (!location.hash.startsWith('#/login')) {
          window.location.replace(buildLoginHash(location.hash));
        }
      } else {
        const isLocalGuestFallback = !session.enabled && Boolean(session.isGuest);
        setActiveAuthUsername(
          session.enabled && session.authenticated
            ? session.username
            : isLocalGuestFallback
            ? 'guest'
            : null
        );
        const resolvedTenant = normalizeTenantId(session.isGuest ? DEFAULT_TENANT_ID : session.tenantId);
        syncTenantLocalPreferences(session, { resetStore: resolvedTenant !== initialTenant });
        setAuthLoaded(true);
        refreshHealth();
      }
    });
    return () => {
      cancelled = true;
      authSeqRef.current += 1;
      uninstall();
    };
  }, []);

  useEffect(() => {
    if (
      authLoaded &&
      auth.enabled &&
      !auth.authenticated &&
      route.page !== 'login' &&
      !location.hash.startsWith('#/login')
    ) {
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
    const seq = ++authSeqRef.current;
    const session = await fetchAuthMe({ syncGlobals: false });
    if (!mountedRef.current || seq !== authSeqRef.current) return;
    const isLocalGuestFallback = !session.enabled && Boolean(session.isGuest);
    setActiveAuthUsername(
      session.enabled && session.authenticated
        ? session.username
        : isLocalGuestFallback
        ? 'guest'
        : null
    );
    setActiveTenantId(
      session.enabled && session.authenticated && !session.isGuest
        ? session.tenantId || DEFAULT_TENANT_ID
        : DEFAULT_TENANT_ID
    );
    setAuth(session);
  };

  const handleAuthenticated = (session: AuthSession) => {
    authSeqRef.current += 1;
    const demoSession = isDemoShowcaseSession(session);
    setAuth(session);
    setAuthLoaded(true);
    setAuthNotice('');
    syncTenantLocalPreferences(session, { resetStore: true });
    setSettingsMounted?.(false);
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
    authSeqRef.current += 1;
    setAuth(nextSession);
    syncTenantLocalPreferences(nextSession, { resetStore: true });
    setSettingsOpen(false);
    setProfileOpen(false);
    setSettingsMounted?.(false);
    setAuthReloadKey((k) => k + 1);
    refreshHealth();
    toast(`已切换至工作区：${summary.tenantName}`);
  };

  const handleLogout = async () => {
    const wasGuest = Boolean(auth.isGuest);
    const wasAuthEnabled = Boolean(auth.enabled);
    const seq = ++authSeqRef.current;
    await logoutServer();
    if (!mountedRef.current || seq !== authSeqRef.current) return;
    resetTenantRuntimeState();
    resetConstraintPackCatalog();
    setSettingsOpen(false);
    setProfileOpen(false);
    setSettingsMounted?.(false);
    setAuthReloadKey((k) => k + 1);
    const reloaded = loadStudioSettings();
    updateStudioSettings(reloaded);
    applyAppearanceToDocument(reloaded.appearance, reloaded.accentColor);
    const { route: curRoute, lastContentRoute: curLastContentRoute } = routeStateRef.current;
    const contentRoute =
      isSettingsLikePage(curRoute.page) || curRoute.page === 'profile'
        ? curLastContentRoute
        : curRoute;
    setWorkspaceTabs(
      loadInitialWorkspaceTabs(contentRoute, !wasAuthEnabled, location.hash, false)
    );
    if (!wasAuthEnabled) {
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
    if (wasAuthEnabled || wasGuest) {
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
