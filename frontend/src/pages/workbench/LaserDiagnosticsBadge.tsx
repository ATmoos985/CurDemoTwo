import React from 'react';
import type { SavedScheme2D } from '../../store/studioTypes';
import {
  extractLaserDiagnostics,
  formatLaserDiagnosticsView
} from './workbenchProjectionUtils';

export interface LaserDiagnosticsBadgeProps {
  scheme: SavedScheme2D | Record<string, any> | null | undefined;
}

/**
 * 钣金激光工艺诊断紧凑徽标：展示引入线安全率/受阻数与热聚集风险点；无诊断数据时零渲染占位。
 */
export const LaserDiagnosticsBadge: React.FC<LaserDiagnosticsBadgeProps> = ({ scheme }) => {
  const view = formatLaserDiagnosticsView(extractLaserDiagnostics(scheme));
  if (!view) return null;

  const isWarn = view.level === 'warn';
  return (
    <div
      data-testid="laser-diagnostics-badge"
      role="status"
      aria-label="激光工艺诊断摘要"
      title={`激光引入线与热影响区诊断：${view.leadInSafetyText}，${view.thermalBadgeText}`}
      className="num"
      style={{
        display: 'flex',
        alignItems: 'center',
        flexWrap: 'wrap',
        gap: 4,
        padding: '5px 7px',
        borderRadius: 4,
        fontSize: 11.5,
        background: isWarn
          ? 'var(--warn-bg, rgba(245, 158, 11, 0.12))'
          : 'var(--ok-bg, rgba(16, 185, 129, 0.09))',
        borderLeft: `3px solid ${
          isWarn ? 'var(--warn, #d97706)' : 'var(--ok, #059669)'
        }`
      }}
    >
      <span className={`tag ${view.level}`}>激光工艺</span>
      <span className={`tag ${view.hasLeadInWarning ? 'warn' : 'ok'} num`}>
        {view.leadInBadgeText}
      </span>
      {view.blockedBadgeText && (
        <span className="tag warn num">{view.blockedBadgeText}</span>
      )}
      <span className={`tag ${view.hasThermalWarning ? 'warn' : 'ok'} num`}>
        {view.thermalBadgeText}
      </span>
    </div>
  );
};
