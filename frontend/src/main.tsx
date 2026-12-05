import './styles/tokens.css';
import './styles/app-base.css';
import React from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
import './styles/studio.css';
import './styles/theme-magpie.css';
import './styles/tenant-workspace.css';
import './styles/tokens-dark.css';
import './styles/motion-system.css';
import { applyAppearanceToDocument, loadStudioSettings } from './store/studioSettings';

const initialSettings = loadStudioSettings();
applyAppearanceToDocument(initialSettings.appearance, initialSettings.accentColor);

const container = document.getElementById('root');
if (container) {
  createRoot(container).render(
    <React.StrictMode>
      <App />
    </React.StrictMode>
  );
}
