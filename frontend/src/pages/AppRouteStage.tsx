import React, { Suspense, lazy } from 'react';
import { AppErrorBoundary } from '../components/AppErrorBoundary';
import { AccountMenuDrawer } from '../components/AccountMenuDrawer';
import type { SettingsTabId } from '../store/studioSettings';
import type { AuthSession } from '../utils/authClient';
import type { ParsedRoute } from '../utils/routeUtils';

// 业务页面统一采用路由级 React.lazy 拆包，避免把重型工作台与 Konva 打包进首屏入口
const CuttingWorkbenchPage = lazy(() =>
  import('./CuttingWorkbenchPage').then((m) => ({ default: m.CuttingWorkbenchPage }))
);
const OverviewDashboardPage = lazy(() =>
  import('./OverviewDashboardPage').then((m) => ({ default: m.OverviewDashboardPage }))
);
const AiHubPage = lazy(() =>
  import('./AiHubPage').then((m) => ({ default: m.AiHubPage }))
);
const ClusterCenterPage = lazy(() =>
  import('./ClusterCenterPage').then((m) => ({ default: m.ClusterCenterPage }))
);
const DemandCreatePage = lazy(() =>
  import('./DemandCreatePage').then((m) => ({ default: m.DemandCreatePage }))
);
const DemandLibraryPage = lazy(() =>
  import('./DemandLibraryPage').then((m) => ({ default: m.DemandLibraryPage }))
);
const ResultsCenterPage = lazy(() =>
  import('./ResultsCenterPage').then((m) => ({ default: m.ResultsCenterPage }))
);
const ReconciliationPage = lazy(() =>
  import('./ReconciliationPage').then((m) => ({ default: m.ReconciliationPage }))
);
const InventoryPage = lazy(() =>
  import('./InventoryPage').then((m) => ({ default: m.InventoryPage }))
);
const DocumentsPage = lazy(() =>
  import('./DocumentsPage').then((m) => ({ default: m.DocumentsPage }))
);
const InspectionPage = lazy(() =>
  import('./InspectionPage').then((m) => ({ default: m.InspectionPage }))
);
const GarmentWidthPage = lazy(() =>
  import('./GarmentWidthPage').then((m) => ({ default: m.GarmentWidthPage }))
);
const ShowcasePage = lazy(() =>
  import('./ShowcasePage').then((m) => ({ default: m.ShowcasePage }))
);
const CostAnalyticsPage = lazy(() =>
  import('./CostAnalyticsPage').then((m) => ({ default: m.CostAnalyticsPage }))
);
const UsersAdminPage = lazy(() =>
  import('./UsersAdminPage').then((m) => ({ default: m.UsersAdminPage }))
);
const AuditLogsPage = lazy(() =>
  import('./AuditLogsPage').then((m) => ({ default: m.AuditLogsPage }))
);
const LoginPage = lazy(() =>
  import('./LoginPage').then((m) => ({ default: m.LoginPage }))
);

export interface AppHealthSummary {
  ok: boolean;
  workers?: number;
  engineCount?: number;
}

export const RouteLoadingFallback: React.FC = () => (
  <div
    className="react-page"
    role="status"
    aria-live="polite"
    style={{
      display: 'flex',
      alignItems: 'center',
      justifyContent: 'center',
      minHeight: 260,
      padding: 24
    }}
  >
    <div
      style={{
        display: 'inline-flex',
        alignItems: 'center',
        gap: 10,
        padding: '10px 16px',
        borderRadius: 6,
        border: '1px solid var(--line-2, #cbd5e1)',
        background: 'var(--panel, #ffffff)',
        fontSize: 12.5,
        color: 'var(--cp-ink-2, #475569)'
      }}
    >
      <span className="dot ok" aria-hidden="true" />
      <span>正在按需加载业务模块…</span>
    </div>
  </div>
);

export interface AppLoginStageProps {
  auth: AuthSession;
  sessionNotice?: string;
  redirectHash?: string;
  inviteCode?: string;
  onAuthenticated: (session: AuthSession) => void;
}

export const AppLoginStage: React.FC<AppLoginStageProps> = ({
  auth,
  sessionNotice,
  redirectHash,
  inviteCode,
  onAuthenticated
}) => (
  <Suspense fallback={<RouteLoadingFallback />}>
    <LoginPage
      auth={auth}
      sessionNotice={sessionNotice}
      redirectHash={redirectHash}
      inviteCode={inviteCode}
      onAuthenticated={onAuthenticated}
    />
  </Suspense>
);

export interface AppPresentationStageProps {
  auth: AuthSession;
  health: AppHealthSummary;
  isDemoMode: boolean;
  onRefreshHealth: () => void;
  onOpenProfileDrawer: () => void;
  onCloseProfileDrawer: () => void;
  onRefreshAuth: () => Promise<void>;
  onLogout: () => Promise<void> | void;
  onOpenSettings: (tab?: SettingsTabId) => void;
}

export const AppPresentationStage: React.FC<AppPresentationStageProps> = ({
  auth,
  health,
  isDemoMode,
  onRefreshHealth,
  onOpenProfileDrawer,
  onCloseProfileDrawer,
  onRefreshAuth,
  onLogout,
  onOpenSettings
}) => (
  <AppErrorBoundary resetKey="overview" scopeLabel="产品介绍页">
    <main className="cp-room-host">
      {isDemoMode && (
        <div className="cp-room-user-corner">
          <AccountMenuDrawer
            auth={auth}
            drawerOpen={false}
            demoOnly={true}
            onOpenDrawer={onOpenProfileDrawer}
            onCloseDrawer={onCloseProfileDrawer}
            onRefreshAuth={onRefreshAuth}
            onLogout={onLogout}
            onOpenSettings={onOpenSettings}
          />
        </div>
      )}
      <Suspense fallback={<RouteLoadingFallback />}>
        <OverviewDashboardPage auth={auth} health={health} onRefreshHealth={onRefreshHealth} />
      </Suspense>
    </main>
  </AppErrorBoundary>
);

export interface AppRouteStageProps {
  effectiveRoute: ParsedRoute;
  auth: AuthSession;
  health: AppHealthSummary;
  isDemoMode: boolean;
  onRefreshHealth: () => void;
}

export const AppRouteStage: React.FC<AppRouteStageProps> = ({
  effectiveRoute,
  auth,
  health,
  isDemoMode,
  onRefreshHealth
}) => {
  const renderMain = () => {
    switch (effectiveRoute.page) {
      case 'overview':
        return (
          <OverviewDashboardPage
            auth={auth}
            health={health}
            onRefreshHealth={onRefreshHealth}
          />
        );
      case 'ai-hub':
        return <AiHubPage auth={auth} />;
      case 'demands':
        return <DemandCreatePage appendTaskId={effectiveRoute.appendQuery || undefined} auth={auth} />;
      case 'demand-library':
        return <DemandLibraryPage auth={auth} />;
      case 'clusters':
        return <ClusterCenterPage auth={auth} />;
      case 'workbench':
        return (
          <CuttingWorkbenchPage
            taskId={effectiveRoute.params[0] || effectiveRoute.taskIdQuery || undefined}
            resultId={effectiveRoute.resultIdQuery || undefined}
            draftId={effectiveRoute.draftIdQuery || undefined}
            initialOpenDrafts={effectiveRoute.openDrafts}
            initialRollId={effectiveRoute.rollId}
            initialDim={effectiveRoute.dim}
            auth={auth}
          />
        );
      case 'slitting':
        return <CuttingWorkbenchPage forceDimension="1D" auth={auth} />;
      case 'results':
        return (
          <ResultsCenterPage
            schemeId={effectiveRoute.params[0] || effectiveRoute.schemeId || undefined}
            taskIdQuery={effectiveRoute.taskIdQuery || undefined}
            auth={auth}
          />
        );
      case 'reconciliation':
        return (
          <ReconciliationPage
            initialSchemeId={effectiveRoute.schemeId || undefined}
            initialTaskId={effectiveRoute.taskIdQuery || undefined}
            auth={auth}
          />
        );
      case 'cost-analytics':
        return <CostAnalyticsPage auth={auth} />;
      case 'inventory':
        return <InventoryPage params={effectiveRoute.params} auth={auth} />;
      case 'inspection':
        return <InspectionPage params={effectiveRoute.params} auth={auth} />;
      case 'documents':
        return <DocumentsPage auth={auth} />;
      case 'garment':
        return <GarmentWidthPage exampleId={effectiveRoute.params[0] || undefined} auth={auth} />;
      case 'showcase':
        return (
          <ShowcasePage
            params={effectiveRoute.params}
            groupQuery={effectiveRoute.groupQuery}
            demoOnly={isDemoMode}
          />
        );
      case 'users':
        return <UsersAdminPage auth={auth} />;
      case 'audit-logs':
        return <AuditLogsPage auth={auth} />;
      default:
        return <CuttingWorkbenchPage auth={auth} />;
    }
  };

  return (
    <div className="mp-main-viewport">
      <div className="mp-route-stage" key={effectiveRoute.page}>
        <AppErrorBoundary resetKey={effectiveRoute.page} scopeLabel="业务页面">
          <Suspense fallback={<RouteLoadingFallback />}>{renderMain()}</Suspense>
        </AppErrorBoundary>
      </div>
    </div>
  );
};
