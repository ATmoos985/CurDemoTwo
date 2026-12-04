import React from 'react';
import { ExpandLeftIcon, ExpandRightIcon } from '../../components/ui/LayoutIcons';

export const PaneEdgeHandles: React.FC<{
  leftCollapsed: boolean;
  rightCollapsed: boolean;
  onExpandLeftPane?: () => void;
  onExpandRightPane?: () => void;
}> = ({ leftCollapsed, rightCollapsed, onExpandLeftPane, onExpandRightPane }) => (
  <>
    {leftCollapsed && onExpandLeftPane && (
      <button
        type="button"
        className="wb-edge-handle cp-edge-handle is-left"
        data-tip="展开需求 (Alt+[)"
        aria-label="展开需求栏"
        title="展开需求栏 (Alt+[)"
        onClick={onExpandLeftPane}
      >
        <ExpandLeftIcon />
      </button>
    )}
    {rightCollapsed && onExpandRightPane && (
      <button
        type="button"
        className="wb-edge-handle cp-edge-handle is-right"
        data-tip="展开方案 (Alt+])"
        aria-label="展开方案栏"
        title="展开方案栏 (Alt+])"
        onClick={onExpandRightPane}
      >
        <ExpandRightIcon />
      </button>
    )}
  </>
);

export const FloatingRightFab: React.FC<{
  label: string;
  bottomPx?: number;
  runningSolve: boolean;
  onExpandRightPane: () => void;
}> = ({ label, runningSolve, onExpandRightPane }) => (
  <button
    type="button"
    className={`btn pri wb-floating-right-fab${runningSolve ? '' : ' cp-cta-guide'}`}
    aria-label={`${label}（展开右侧结果与操作栏）`}
    title="展开右侧方案与主操作栏 (Alt+])"
    data-testid="wb-floating-right-fab"
    onClick={onExpandRightPane}
    style={{ position: 'absolute', top: 44, right: 14, bottom: 'auto', width: 'auto' }}
  >
    {runningSolve && (
      <i
        className="wb-status-dot is-running cp-pulse-ring"
        style={{ background: '#ffffff' }}
        aria-hidden="true"
      />
    )}
    <span>{label}</span>
    <span aria-hidden="true">↗</span>
  </button>
);
