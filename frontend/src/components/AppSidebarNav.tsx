import React from 'react';
import type { SettingsTabId } from '../store/studioSettings';
import type { ParsedRoute } from '../utils/routeUtils';
import type { NavCategory } from './navCategories';

export interface AppSidebarNavProps {
  route: ParsedRoute;
  effectiveRoute: ParsedRoute;
  categories: NavCategory[];
  expandedCats: Record<string, boolean>;
  navCollapsed: boolean;
  isDemoMode: boolean;
  isSettingsRoute: boolean;
  isModalVisible: boolean;
  refreshingHealth: boolean;
  health: { ok: boolean; workers?: number; engineCount?: number };
  enabledAlgoCount: number;
  onToggleCategory: (id: string) => void;
  onOpenSettings: (tab?: SettingsTabId) => void;
  onRefreshHealth: () => void;
}

export const AppSidebarNav: React.FC<AppSidebarNavProps> = ({
  route,
  effectiveRoute,
  categories,
  expandedCats,
  navCollapsed,
  isDemoMode,
  isSettingsRoute,
  isModalVisible,
  refreshingHealth,
  health,
  enabledAlgoCount,
  onToggleCategory,
  onOpenSettings,
  onRefreshHealth
}) => (
  <nav className="nav" id="nav" aria-label="功能导航">
    <div className="mp-nav-head">
      <a
        className={`mp-nav-brand ${route.page === 'overview' ? 'on' : ''}`}
        href="#/overview"
        aria-label="CutPlan 产品介绍"
        aria-current={route.page === 'overview' ? 'page' : undefined}
        title="回到 CutPlan 品牌能力宣传页"
      >
        <span className="mp-brand-mark" aria-hidden="true">
          <svg viewBox="0 0 16 16" width="14" height="14">
            <path
              d="M3 3h4v4H3V3Zm6 0h4v3H9V3ZM9 7.8h4V13H9V7.8ZM3 8.8h4V13H3V8.8Z"
              fill="currentColor"
            />
          </svg>
        </span>
        <span className="mp-nav-label">CutPlan</span>
        <span className="mp-brand-home-hint mp-nav-label">总览</span>
      </a>
    </div>

    <div className="nav-main">
      {categories.map((cat) => {
        const isOpen = navCollapsed || Boolean(expandedCats[cat.id]);
        const subListId = `nav-sub-${cat.id}`;
        const navActiveRoute = route.page === 'profile' ? effectiveRoute : route;
        return (
          <div key={cat.id} className="nav-group">
            <button
              type="button"
              className="nav-group-trigger"
              aria-expanded={isOpen}
              aria-controls={subListId}
              onClick={() => onToggleCategory(cat.id)}
            >
              <span className="nav-group-label">{cat.label}</span>
            </button>
            <ul id={subListId} className="nav-sublist" hidden={!isOpen}>
              {cat.items.map((item) => {
                const active = item.isActive(navActiveRoute);
                const tip =
                  item.badge !== undefined ? `${item.label} (${item.badge})` : item.label;
                return (
                  <li key={item.id}>
                    <a
                      href={item.href}
                      className={active ? 'on' : undefined}
                      aria-current={active ? 'page' : undefined}
                      title={navCollapsed ? tip : undefined}
                    >
                      <span className="mp-nav-ico">{item.icon}</span>
                      <span className="mp-nav-label">{item.label}</span>
                      {item.badge !== undefined && (
                        <span className="cnt num">{item.badge}</span>
                      )}
                    </a>
                  </li>
                );
              })}
            </ul>
          </div>
        );
      })}
    </div>

    <div className="nav-foot">
      {!isDemoMode && (
        <div className="mp-nav-foot-actions">
          <a
            href="#/settings"
            className={`nav-settings-link mp-foot-action ${
              isSettingsRoute || isModalVisible ? 'on' : ''
            }`}
            aria-current={isSettingsRoute ? 'page' : undefined}
            aria-haspopup="dialog"
            aria-expanded={isModalVisible}
            title="系统与引擎设置"
            onClick={(e) => {
              if (!e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey) {
                e.preventDefault();
                onOpenSettings('general');
              }
            }}
          >
            <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
              <path
                d="M8 2.1 13.1 5v6L8 13.9 2.9 11V5L8 2.1Z"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.35"
                strokeLinejoin="round"
              />
              <circle
                cx="8"
                cy="8"
                r="2.1"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.35"
              />
            </svg>
            <span className="mp-nav-label">设置</span>
          </a>

          <button
            type="button"
            className={`mp-foot-action mp-foot-refresh ${refreshingHealth ? 'is-spinning' : ''}`}
            onClick={onRefreshHealth}
            title="刷新引擎与服务状态"
            aria-label="刷新引擎与服务状态"
          >
            <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
              <path
                d="M13.2 8A5.2 5.2 0 1 1 11.7 4.3M13.2 2.8v2.6h-2.6"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.4"
                strokeLinecap="round"
                strokeLinejoin="round"
              />
            </svg>
            <span className="mp-nav-label">刷新</span>
          </button>
        </div>
      )}

      {isDemoMode ? (
        <div
          id="engine-status"
          className="mp-engine-foot-btn"
          style={{ cursor: 'default' }}
          title={health.ok ? 'CutPlan 引擎集群在线' : '引擎连接中'}
        >
          <span className={`dot ${health.ok ? 'ok' : 'warn'}`} aria-hidden="true" />
          <span className="mp-engine-label mp-nav-label num">
            {health.ok ? '引擎在线 · 演示就绪' : '引擎连接中'}
          </span>
        </div>
      ) : (
        <button
          type="button"
          id="engine-status"
          className="mp-engine-foot-btn"
          onClick={() => onOpenSettings('engines')}
          title={`${health.ok ? '引擎就绪' : '引擎连接中'} · ${enabledAlgoCount}算法${
            health.workers ? ` · ${health.workers}并发` : ''
          }（点击管理并行排版算法与系统配额）`}
        >
          <span className={`dot ${health.ok ? 'ok' : 'warn'}`} aria-hidden="true" />
          <span className="mp-engine-label mp-nav-label num">
            {health.ok ? '引擎就绪' : '引擎连接中'}
            {` · ${enabledAlgoCount}算法`}
            {health.workers ? ` · ${health.workers}并发` : ''}
          </span>
        </button>
      )}
    </div>
  </nav>
);
