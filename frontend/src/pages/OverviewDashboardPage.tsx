import React from 'react';
import { SHOWCASE_CASES } from '../lib/model/showcase.js';
import { useStudioSettingsStore } from '../store/selectors';
import { applyThemeToDocument } from '../store/studioSettings';
import { AuthSession, LOCAL_FALLBACK_SESSION } from '../utils/authClient';
import { isDemoShowcaseSession } from '../utils/rbacPermissions';
import { OverviewHealthInput } from './overview/overviewDashboardUtils';
import { CutPlanBrandShowcase } from './overview/CutPlanBrandShowcase';
import '../styles/theme-brand-showcase.css';
import '../styles/theme-brand-keyframes.css';

export interface OverviewDashboardPageProps {
  auth?: AuthSession;
  health?: OverviewHealthInput;
  initialSummary?: unknown;
  initialViewMode?: 'brand' | 'dashboard';
  onRefreshHealth?: () => void;
}

export const OverviewDashboardPage: React.FC<OverviewDashboardPageProps> = ({
  auth = LOCAL_FALLBACK_SESSION,
  health
}) => {
  const { settings, updateStudioSettings } = useStudioSettingsStore();
  const isDemoMode = isDemoShowcaseSession(auth);

  const toggleTheme = () => {
    const nextTheme = settings.theme === 'dark' ? 'light' : 'dark';
    updateStudioSettings({ ...settings, theme: nextTheme });
    applyThemeToDocument(nextTheme);
  };

  return (
    <CutPlanBrandShowcase
      demoOnly={isDemoMode}
      engineReady={health ? health.ok : true}
      theme={settings.theme === 'dark' ? 'dark' : 'light'}
      totalCaseCount={SHOWCASE_CASES.length}
      onToggleTheme={toggleTheme}
    />
  );
};
