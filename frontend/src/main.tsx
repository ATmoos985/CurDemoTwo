import './styles/app-base.css';
import React from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
import './styles/studio.css';
import './styles/theme-magpie.css';
import './styles/theme-magpie-results.css';
import './styles/theme-magpie-inventory.css';
import './styles/theme-magpie-showcase.css';
import './styles/security-views.css';
import './styles/theme-overview.css';
import './styles/theme-ai-hub.css';
import './styles/tokens-dark.css';
import './styles/theme-magpie-settings.css';
import './styles/motion-system.css';
import {
  applyAccentToDocument,
  applyThemeToDocument,
  loadStudioSettings
} from './store/studioSettings';

const initialSettings = loadStudioSettings();
applyThemeToDocument(initialSettings.theme);
applyAccentToDocument(initialSettings.accentColor);

const container = document.getElementById('root');
if (container) {
  createRoot(container).render(
    <React.StrictMode>
      <App />
    </React.StrictMode>
  );
}
