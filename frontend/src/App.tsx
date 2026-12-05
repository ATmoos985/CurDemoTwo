import React, { Suspense, lazy, useEffect, useMemo, useState } from 'react';
import {
  SettingsTabId,
  applyThemeToDocument,
  loadStudioSettings
} from './store/studioSettings';
import { useStudioSettingsStore, useWorkspaceNavBadges } from './store/selectors';
import {
  ParsedRoute,
  WORKBENCH_DEFAULT_ROUTE,
  parseHashRoute
} from './utils/routeUtils';
import { NavCategory, buildNavCategories, getNavItemIconByPage } from './components/navCategories';
import { AppSidebarNav } from './components/AppSidebarNav';
import { WorkspaceTabBar } from './components/WorkspaceTabBar';
import { WorkspaceSwitcher } from './components/WorkspaceSwitcher';
import { AccountMenuDrawer } from './components/AccountMenuDrawer';
import { AppErrorBoundary } from './components/AppErrorBoundary';
import { useAppShellSession } from './components/useAppShellSession';
import { isDemoShowcaseSession } from './utils/rbacPermissions';
import { canAccessAdminSecurity } from './utils/securityApi';
import {
  WorkspaceTabItem,
  closeAllClosableTabs,
  closeOtherWorkspaceTabs,
  closeWorkspaceTab,
  loadInitialWorkspaceTabs,
  normalizeTabPageId,
  pruneUnauthorizedTabs,
  saveWorkspaceTabs,
  syncTabsWithRoute
} from './utils/workspaceTabs';
import {
  AppLoginStage,
  AppPresentationStage,
  AppRouteStage,
  RouteLoadingFallback
} from './pages/AppRouteStage';

const SettingsModal = lazy(() =>
  import('./components/SettingsModal').then((m) => ({ default: m.SettingsModal }))
);

const VALID_SETTINGS_TABS: SettingsTabId[] = [
  'general',
  'craft',
  'remnant',
  'engines',
  'integration',
  'ai-mcp',
  'users',
  'audit'
];

function isSettingsLikePage(page: string): boolean {
  return page === 'settings';
}

function resolveSettingsTabFromRoute(r: ParsedRoute): SettingsTabId {
  if (r.page === 'users') return 'users';
  if (r.page === 'audit-logs') return 'audit';
  if (r.page === 'settings') {
    const candidate = r.params[0] as SettingsTabId | undefined;
    if (candidate && VALID_SETTINGS_TABS.includes(candidate)) return candidate;
  }
  return 'general';
}

export const App: React.FC = () => {
  const [route, setRoute] = useState<ParsedRoute>(() => {
    if (!location.hash || location.hash === '#/' || location.hash === '#') {
      return WORKBENCH_DEFAULT_ROUTE;
    }
    return parseHashRoute(location.hash);
  });
  const [lastContentRoute, setLastContentRoute] = useState<ParsedRoute>(() => {
    const initial =
      !location.hash || location.hash === '#/' || location.hash === '#'
        ? WORKBENCH_DEFAULT_ROUTE
        : parseHashRoute(location.hash);
    return isSettingsLikePage(initial.page) || initial.page === 'profile'
      ? WORKBENCH_DEFAULT_ROUTE
      : initial;
  });
  const [settingsOpen, setSettingsOpen] = useState<boolean>(() => {
    const initial = parseHashRoute(location.hash);
    return isSettingsLikePage(initial.page);
  });
  const [profileOpen, setProfileOpen] = useState<boolean>(() => {
    const initial = parseHashRoute(location.hash);
    return initial.page === 'profile';
  });
  const [settingsTab, setSettingsTab] = useState<SettingsTabId>(() => {
    const initial = parseHashRoute(location.hash);
    return resolveSettingsTabFromRoute(initial);
  });
  const [expandedCats, setExpandedCats] = useState<Record<string, boolean>>(() => ({
    flow: true,
    inventory: Boolean(loadStudioSettings().expandInventoryNav),
    analytics: false,
    governance: true
  }));
  const [desktopNavCollapsed, setNavCollapsed] = useState<boolean>(() => {
    try {
      return localStorage.getItem('cutplan.nav.collapsed') === '1';
    } catch {
      return false;
    }
  });

  const [narrowViewport, setNarrowViewport] = useState(() => window.matchMedia?.('(max-width: 700px)').matches ?? false);
  const [overlayNavOpen, setOverlayNavOpen] = useState(false);
  useEffect(() => {
    const media = window.matchMedia?.('(max-width: 700px)');
    const sync = () => setNarrowViewport(Boolean(media?.matches));
    media?.addEventListener('change', sync);
    return () => media?.removeEventListener('change', sync);
  }, []);

  const toggleDesktopNav = () => {
    setNavCollapsed((prev) => {
      const next = !prev;
      try {
        localStorage.setItem('cutplan.nav.collapsed', next ? '1' : '0');
      } catch {
        // ignore storage quota errors
      }
      return next;
    });
    window.setTimeout(() => {
      window.dispatchEvent(new Event('resize'));
    }, 265);
  };

  const { candidateCount, clusterCount, enabledAlgoCount } = useWorkspaceNavBadges();
  const { settings: studioSettings, updateStudioSettings } = useStudioSettingsStore();

  useEffect(() => {
    setExpandedCats((prev) =>
      prev.inventory === Boolean(studioSettings.expandInventoryNav)
        ? prev
        : { ...prev, inventory: Boolean(studioSettings.expandInventoryNav) }
    );
  }, [studioSettings.expandInventoryNav]);

  const [workspaceTabs, setWorkspaceTabs] = useState<WorkspaceTabItem[]>(() => {
    const initial =
      !location.hash || location.hash === '#/' || location.hash === '#'
        ? WORKBENCH_DEFAULT_ROUTE
        : parseHashRoute(location.hash);
    const contentInitial =
      isSettingsLikePage(initial.page) || initial.page === 'profile'
        ? WORKBENCH_DEFAULT_ROUTE
        : initial;
    return loadInitialWorkspaceTabs(contentInitial, true, location.hash);
  });

  const isSettingsRoute = isSettingsLikePage(route.page);
  const isModalVisible = settingsOpen || isSettingsRoute;
  const isProfileVisible = profileOpen || route.page === 'profile';
  const [settingsMounted, setSettingsMounted] = useState<boolean>(() => isModalVisible);

  const {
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
  } = useAppShellSession({
    route,
    lastContentRoute,
    isSettingsLikePage,
    updateStudioSettings,
    setSettingsOpen,
    setProfileOpen,
    setSettingsMounted,
    setExpandedCats,
    setWorkspaceTabs
  });

  useEffect(() => setOverlayNavOpen(false), [route, narrowViewport, auth.username]);

  const openSettings = (tab: SettingsTabId = 'general') => {
    if (isDemoShowcaseSession(auth)) {
      return;
    }
    setProfileOpen(false);
    if (location.hash === '#/profile') {
      const fallbackHash = `#/${lastContentRoute.rawKey || 'workbench'}`;
      window.history.replaceState(null, '', fallbackHash);
      setRoute(lastContentRoute);
    }
    setSettingsTab(tab);
    setSettingsOpen(true);
  };

  const openProfileDrawer = () => {
    if (isDemoShowcaseSession(auth)) {
      return;
    }
    setSettingsOpen(false);
    setProfileOpen(true);
    if (location.hash !== '#/profile') {
      location.hash = '#/profile';
    }
  };

  useEffect(() => {
    const syncRoute = () => {
      const next = parseHashRoute(location.hash);
      if (next.redirectTo && location.hash !== next.redirectTo) {
        window.location.replace(next.redirectTo);
      }
      setRoute(next);
      if (isSettingsLikePage(next.page)) {
        setSettingsTab(resolveSettingsTabFromRoute(next));
        setSettingsOpen(true);
        setProfileOpen(false);
      } else if (next.page === 'profile') {
        setProfileOpen(true);
        setSettingsOpen(false);
      } else {
        setLastContentRoute(next);
        setSettingsOpen(false);
        setProfileOpen(false);
      }
    };
    const onOpenEvent = (ev: Event) => {
      const detailTab = (ev as CustomEvent)?.detail?.tab as SettingsTabId | undefined;
      openSettings(detailTab && VALID_SETTINGS_TABS.includes(detailTab) ? detailTab : 'general');
    };
    window.addEventListener('hashchange', syncRoute);
    window.addEventListener('cutplan:open-settings', onOpenEvent);
    if (!location.hash || location.hash === '#' || location.hash === '#/') {
      window.location.replace('#/workbench');
    } else {
      const initial = parseHashRoute(location.hash);
      if (initial.redirectTo && location.hash !== initial.redirectTo) {
        window.location.replace(initial.redirectTo);
      }
    }
    return () => {
      window.removeEventListener('hashchange', syncRoute);
      window.removeEventListener('cutplan:open-settings', onOpenEvent);
    };
  }, []);

  const categories: NavCategory[] = useMemo(
    () => buildNavCategories({ candidateCount, clusterCount, auth }),
    [candidateCount, clusterCount, auth]
  );

  // Ensure the category owning the active route automatically unfolds
  useEffect(() => {
    const activeCat = categories.find((cat) => cat.items.some((it) => it.isActive(route)));
    if (activeCat && !expandedCats[activeCat.id]) {
      setExpandedCats((prev) => ({ ...prev, [activeCat.id]: true }));
    }
  }, [route, categories]);

  const toggleCategory = (id: string) => {
    setExpandedCats((prev) => ({ ...prev, [id]: !prev[id] }));
  };

  const effectiveRoute =
    isSettingsLikePage(route.page) || route.page === 'profile' ? lastContentRoute : route;
  const adminVisible = canAccessAdminSecurity(auth);
  const overlayNav = isDemoMode || (narrowViewport && effectiveRoute.page === 'overview');
  const navCollapsed = overlayNav ? !overlayNavOpen : desktopNavCollapsed;
  const toggleNavCollapsed = overlayNav ? () => setOverlayNavOpen(open => !open) : toggleDesktopNav;
  const activeTabId = normalizeTabPageId(effectiveRoute.page);

  useEffect(() => {
    if (!authLoaded) return;
    setWorkspaceTabs((prev) => {
      const pruned = pruneUnauthorizedTabs(prev, adminVisible, isDemoMode);
      const rawHash =
        isSettingsLikePage(route.page) || route.page === 'profile'
          ? `#/${effectiveRoute.rawKey || effectiveRoute.page}`
          : location.hash || `#/${effectiveRoute.rawKey || effectiveRoute.page}`;
      const next = syncTabsWithRoute(pruned, effectiveRoute, rawHash, adminVisible, isDemoMode);
      saveWorkspaceTabs(next);
      return next;
    });
  }, [authLoaded, adminVisible, isDemoMode, effectiveRoute, route.page]);

  const handleSelectWorkspaceTab = (tab: WorkspaceTabItem) => {
    if (location.hash !== tab.href) {
      location.hash = tab.href;
    } else if (route.page === 'profile' || isSettingsLikePage(route.page)) {
      setProfileOpen(false);
      setSettingsOpen(false);
      location.hash = tab.href;
    }
  };

  const handleCloseWorkspaceTab = (tabId: string) => {
    setWorkspaceTabs((prev) => {
      const { nextTabs, nextHref } = closeWorkspaceTab(prev, tabId, activeTabId, isDemoMode);
      saveWorkspaceTabs(nextTabs);
      if (nextHref) {
        location.hash = nextHref;
      }
      return nextTabs;
    });
  };

  const handleCloseOtherTabs = (keepId: string) => {
    setWorkspaceTabs((prev) => {
      const next = closeOtherWorkspaceTabs(prev, keepId, isDemoMode);
      saveWorkspaceTabs(next);
      return next;
    });
  };

  const handleCloseAllTabs = () => {
    setWorkspaceTabs((prev) => {
      const next = closeAllClosableTabs(prev, isDemoMode);
      saveWorkspaceTabs(next);
      const pinnedTarget = isDemoMode ? 'overview' : 'workbench';
      if (activeTabId !== pinnedTarget) {
        location.hash = next[0]?.href || (isDemoMode ? '#/overview' : '#/workbench');
      }
      return next;
    });
  };

  const handleSettingsClose = () => {
    setSettingsOpen(false);
    if (isSettingsLikePage(route.page)) {
      location.hash = `#/${lastContentRoute.rawKey || 'workbench'}`;
    }
  };

  const handleProfileClose = () => {
    setProfileOpen(false);
    if (location.hash === '#/profile') {
      location.hash = `#/${lastContentRoute.rawKey || 'workbench'}`;
    }
  };

  useEffect(() => {
    if (isModalVisible && !settingsMounted) {
      setSettingsMounted(true);
    }
  }, [isModalVisible, settingsMounted]);

  if (!authLoaded) {
    return (
      <div className="sec-login-shell">
        <RouteLoadingFallback />
      </div>
    );
  }

  if ((auth.enabled && !auth.authenticated) || route.page === 'login') {
    return (
      <AppLoginStage
        auth={auth}
        sessionNotice={authNotice}
        redirectHash={route.redirectQuery}
        inviteCode={route.inviteQuery}
        onAuthenticated={handleAuthenticated}
      />
    );
  }

  const showPresentation = isDemoMode
    ? route.page !== 'showcase'
    : route.page === 'overview' && !isModalVisible && !isProfileVisible;
  if (showPresentation) {
    return (
      <AppPresentationStage
        auth={auth}
        health={health}
        isDemoMode={isDemoMode}
        onRefreshHealth={refreshHealth}
        onOpenProfileDrawer={openProfileDrawer}
        onCloseProfileDrawer={handleProfileClose}
        onRefreshAuth={handleRefreshAuth}
        onLogout={handleLogout}
        onOpenSettings={openSettings}
      />
    );
  }

  return (
    <AppErrorBoundary scopeLabel="应用外壳">
      <div className={`app app-magpie ${navCollapsed ? 'nav-collapsed' : ''} ${overlayNav ? 'overlay-nav' : ''}`}>
        <AppSidebarNav
          route={route}
          effectiveRoute={effectiveRoute}
          categories={categories}
          expandedCats={expandedCats}
          navCollapsed={navCollapsed}
          isDemoMode={isDemoMode}
          isSettingsRoute={isSettingsRoute}
          isModalVisible={isModalVisible}
          refreshingHealth={refreshingHealth}
          health={health}
          enabledAlgoCount={enabledAlgoCount}
          onToggleCategory={toggleCategory}
          onOpenSettings={openSettings}
          onRefreshHealth={refreshHealth}
        />

        <main className="main" id="main" key={authReloadKey}>
          <header className="mp-global-topbar" aria-label="工作页签与个人中心">
            <WorkspaceTabBar
              tabs={workspaceTabs}
              activeTabId={activeTabId}
              navCollapsed={navCollapsed}
              demoOnly={isDemoMode}
              onToggleNavCollapsed={toggleNavCollapsed}
              onSelectTab={handleSelectWorkspaceTab}
              onCloseTab={handleCloseWorkspaceTab}
              onCloseOthers={handleCloseOtherTabs}
              onCloseAll={handleCloseAllTabs}
              renderIcon={getNavItemIconByPage}
            />
            {!isDemoMode &&
              (auth.enabled || (Array.isArray(auth.tenants) && auth.tenants.length > 1) || auth.authenticated) && (
                <WorkspaceSwitcher
                  auth={auth}
                  onTenantSwitched={handleTenantSwitched}
                  onTenantsUpdated={(tenants) => setAuth((prev) => ({ ...prev, tenants }))}
                />
              )}
            {!isDemoMode && studioSettings.developerMode && (
              <button
                type="button"
                className="mp-topbar-dev-pill num"
                onClick={() => openSettings('general')}
                title="当前处于开发者模式（点击打开设置可关闭）"
              >
                DEV
              </button>
            )}
            <AccountMenuDrawer
              auth={auth}
              drawerOpen={!isDemoMode && isProfileVisible}
              demoOnly={isDemoMode}
              theme={studioSettings.theme === 'dark' ? 'dark' : 'light'}
              onToggleTheme={() => {
                const nextTheme = studioSettings.theme === 'dark' ? 'light' : 'dark';
                updateStudioSettings({ ...studioSettings, theme: nextTheme });
                applyThemeToDocument(nextTheme);
              }}
              onOpenDrawer={openProfileDrawer}
              onCloseDrawer={handleProfileClose}
              onRefreshAuth={handleRefreshAuth}
              onLogout={handleLogout}
              onOpenSettings={(tab) => openSettings(tab || 'general')}
            />
          </header>
          <AppRouteStage
            effectiveRoute={effectiveRoute}
            auth={auth}
            health={health}
            isDemoMode={isDemoMode}
            onRefreshHealth={refreshHealth}
          />
        </main>

        {!isDemoMode && settingsMounted && (
          <Suspense fallback={null}>
            <SettingsModal
              key={authReloadKey}
              open={isModalVisible}
              initialTab={settingsTab}
              auth={auth}
              onClose={handleSettingsClose}
              onCapabilitiesLoaded={(summary) => setHealth(summary)}
            />
          </Suspense>
        )}
      </div>
    </AppErrorBoundary>
  );
};
