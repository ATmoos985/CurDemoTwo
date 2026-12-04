import React from 'react';
import { SHOWCASE_CASES } from '../lib/model/showcase.js';
import { useStudioSettings } from '../store/selectors';
import type { OverviewSceneId } from '../store/overviewSceneSettings';
import { AuthSession, LOCAL_FALLBACK_SESSION } from '../utils/authClient';
import { isDemoShowcaseSession } from '../utils/rbacPermissions';
import type { OverviewHealthInput } from './overview/overviewDashboardUtils';
import { CutPlanBrandShowcase } from './overview/CutPlanBrandShowcase';
import '../styles/theme-brand-showcase.css';
import '../styles/theme-brand-keyframes.css';

export interface OverviewDashboardPageProps {
  auth?: AuthSession;
  health?: OverviewHealthInput;
  initialSummary?: unknown;
  initialViewMode?: 'brand' | 'dashboard';
  onRefreshHealth?: () => void;
  visibleScenes?: OverviewSceneId[];
  defaultSceneId?: OverviewSceneId;
}

export const OverviewDashboardPage: React.FC<OverviewDashboardPageProps> = ({
  auth = LOCAL_FALLBACK_SESSION,
  visibleScenes,
  defaultSceneId
}) => {
  const settings = useStudioSettings();
  return (
    <CutPlanBrandShowcase
      demoOnly={isDemoShowcaseSession(auth)}
      totalCaseCount={SHOWCASE_CASES.length}
      visibleScenes={visibleScenes ?? settings.overviewVisibleScenes}
      defaultSceneId={defaultSceneId ?? settings.overviewDefaultScene}
    />
  );
};
