import React, { Suspense, lazy, useEffect, useId, useMemo, useRef, useState } from 'react';
import '../styles/theme-magpie-settings.css';
import { requestJSON, toast } from '../lib/core/util.js';
import { fetchAndSyncConstraintPacks } from '../store/constraintPackSettings';
import {
  DEFAULT_APPEARANCE,
  DEFAULT_STUDIO_SETTINGS,
  OVERVIEW_SCENE_OPTIONS,
  OverviewSceneId,
  SettingsTabId,
  StudioAccentColor,
  StudioAppearanceConfig,
  StudioSettings,
  WORKBENCH_STRATEGIES_2D,
  applyAppearanceToDocument,
  loadStudioSettings,
  validateStudioSettings
} from '../store/studioSettings';
import { areAppearancesEqual } from '../store/themeAppearance';
import { getStudioSettingsSnapshot, useStudioSettingsStore } from '../store/selectors';
import { canAccessAdminSecurity } from '../utils/securityApi';
import {
  SETTINGS_SEARCH_INDEX,
  SettingsModalProps,
  SettingsSearchEntry,
  TABS,
  countChangedFields
} from './settings/settingsMeta';
import { SettingsGeneralTab } from './settings/SettingsGeneralTab';
import { SettingsCraftTab } from './settings/SettingsCraftTab';
import { SettingsRemnantTab } from './settings/SettingsRemnantTab';
import { SettingsEnginesTab } from './settings/SettingsEnginesTab';
import { SettingsIntegrationTab } from './settings/SettingsIntegrationTab';
import { SettingsAiMcpTab } from './settings/SettingsAiMcpTab';

const UsersAdminPage = lazy(() =>
  import('../pages/UsersAdminPage').then((m) => ({ default: m.UsersAdminPage }))
);
const AuditLogsPage = lazy(() =>
  import('../pages/AuditLogsPage').then((m) => ({ default: m.AuditLogsPage }))
);

export type { SettingsModalProps };

const EmbeddedSecurityFallback: React.FC = () => (
  <div className="loading" role="status" aria-live="polite">
    正在加载安全管理模块…
  </div>
);

export const SettingsModal: React.FC<SettingsModalProps> = ({
  open,
  initialTab = 'general',
  auth,
  onClose,
  onCapabilitiesLoaded
}) => {
  const dialogRef = useRef<HTMLDialogElement | null>(null);
  const tabRefs = useRef<Record<SettingsTabId, HTMLButtonElement | null>>({
    general: null,
    craft: null,
    remnant: null,
    engines: null,
    integration: null,
    'ai-mcp': null,
    users: null,
    audit: null
  });
  const panelRefs = useRef<Record<SettingsTabId, HTMLDivElement | null>>({
    general: null,
    craft: null,
    remnant: null,
    engines: null,
    integration: null,
    'ai-mcp': null,
    users: null,
    audit: null
  });
  const titleId = useId();
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  const { settings: storeSettings, updateStudioSettings } = useStudioSettingsStore();

  const [activeTab, setActiveTab] = useState<SettingsTabId>(initialTab);
  const [draft, setDraft] = useState<StudioSettings>(() => loadStudioSettings());
  const [validationError, setValidationError] = useState<string | null>(null);
  const [searchQuery, setSearchQuery] = useState('');
  const [highlightedRowId, setHighlightedRowId] = useState<string | null>(null);
  const highlightTimerRef = useRef<number | null>(null);
  const appearanceSnapshotRef = useRef<{
    appearance: StudioAppearanceConfig;
    accentColor: StudioAccentColor;
  } | null>(null);
  const savedOnCloseRef = useRef(false);

  const [cap, setCap] = useState<any>(null);
  const [healthInfo, setHealthInfo] = useState<any>(null);
  const [capLoading, setCapLoading] = useState(false);
  const [capError, setCapError] = useState<string | null>(null);
  const [packCatalogSource, setPackCatalogSource] = useState<'server' | 'fallback' | 'loading'>('fallback');
  const fetchSeqRef = useRef(0);
  const packSeqRef = useRef(0);

  const adminVisible = canAccessAdminSecurity(auth);

  const workspaceTabs = useMemo(() => TABS.filter((t) => t.group === 'workspace'), []);
  const securityTabs = useMemo(
    () => (adminVisible ? TABS.filter((t) => t.group === 'security') : []),
    [adminVisible]
  );
  const visibleTabs = useMemo(
    () => [...workspaceTabs, ...securityTabs],
    [workspaceTabs, securityTabs]
  );

  const fetchRuntimeStatus = () => {
    const seq = ++fetchSeqRef.current;
    setCapLoading(true);
    setCapError(null);
    Promise.all([
      requestJSON('/api/v2/capabilities'),
      requestJSON('/api/v2/health').catch(() => null)
    ])
      .then(([c, h]) => {
        if (seq !== fetchSeqRef.current) return;
        setCap(c);
        setHealthInfo(h);
        setCapLoading(false);
        const availableCount =
          (c?.engines || []).filter((e: any) => e.available).length +
          (c?.slittingEngine?.available ? 1 : 0);
        onCapabilitiesLoaded?.({
          ok: h ? h.status === 'UP' : true,
          workers: c?.limits?.workers,
          engineCount: availableCount || undefined
        });
      })
      .catch((err: any) => {
        if (seq !== fetchSeqRef.current) return;
        setCapLoading(false);
        setCapError(err?.message || '读取并发求解能力失败');
      });
  };

  useEffect(() => {
    if (open) {
      const loaded = loadStudioSettings();
      const storeSnap = getStudioSettingsSnapshot();
      const alignedDraft: StudioSettings = areAppearancesEqual(
        loaded.appearance,
        storeSnap.appearance
      )
        ? { ...loaded, appearance: storeSnap.appearance }
        : loaded;
      appearanceSnapshotRef.current = {
        appearance: { ...storeSnap.appearance },
        accentColor: storeSnap.accentColor
      };
      savedOnCloseRef.current = false;
      setDraft(alignedDraft);
      setValidationError(null);
      setSearchQuery('');
      setHighlightedRowId(null);
      setActiveTab(initialTab);
      fetchRuntimeStatus();
      const packSeq = ++packSeqRef.current;
      setPackCatalogSource('loading');
      fetchAndSyncConstraintPacks().then((res) => {
        if (packSeq !== packSeqRef.current) return;
        setPackCatalogSource(res.source);
      });
      return () => {
        packSeqRef.current += 1;
      };
    } else {
      fetchSeqRef.current += 1;
      packSeqRef.current += 1;
    }
  }, [open, initialTab]);

  useEffect(() => {
    return () => {
      fetchSeqRef.current += 1;
      packSeqRef.current += 1;
      if (highlightTimerRef.current) {
        window.clearTimeout(highlightTimerRef.current);
      }
    };
  }, []);

  useEffect(() => {
    if (!open) {
      setDraft(storeSettings);
    }
  }, [storeSettings, open]);

  // Sync hidden="until-found" & beforematch for browser find-in-page per modern-web-guidance `tabs`
  useEffect(() => {
    const cleanups: (() => void)[] = [];
    for (const tab of TABS) {
      const el = panelRefs.current[tab.id];
      if (!el) continue;
      if (activeTab === tab.id) {
        el.removeAttribute('hidden');
      } else {
        el.setAttribute('hidden', 'until-found');
      }
      const onBeforeMatch = () => setActiveTab(tab.id);
      el.addEventListener('beforematch', onBeforeMatch);
      cleanups.push(() => el.removeEventListener('beforematch', onBeforeMatch));
    }
    return () => cleanups.forEach((fn) => fn());
  }, [activeTab, open, searchQuery]);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    if (open) {
      if (!dialog.open) {
        dialog.showModal();
      }
    } else if (dialog.open) {
      dialog.close();
    }
  }, [open]);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;

    const handleClose = () => {
      dialog.returnValue = '';
      if (!savedOnCloseRef.current) {
        const snap = appearanceSnapshotRef.current;
        const storeSnap = getStudioSettingsSnapshot();
        applyAppearanceToDocument(
          snap ? snap.appearance : storeSnap.appearance,
          snap ? snap.accentColor : storeSnap.accentColor
        );
      }
      savedOnCloseRef.current = false;
      onCloseRef.current();
    };
    dialog.addEventListener('close', handleClose);

    let cleanupFallback: (() => void) | undefined;
    if (!('closedBy' in HTMLDialogElement.prototype)) {
      let pressedOutside = false;
      const isOutside = (e: PointerEvent) => {
        const rect = dialog.getBoundingClientRect();
        return (
          e.clientX < rect.left ||
          e.clientX > rect.right ||
          e.clientY < rect.top ||
          e.clientY > rect.bottom
        );
      };
      const onPointerDown = (e: PointerEvent) => {
        if (e.target !== dialog) {
          pressedOutside = false;
          return;
        }
        pressedOutside = isOutside(e);
      };
      const onPointerUp = (e: PointerEvent) => {
        if (e.target === dialog && pressedOutside && isOutside(e)) {
          dialog.close();
        }
        pressedOutside = false;
      };
      dialog.addEventListener('pointerdown', onPointerDown);
      dialog.addEventListener('pointerup', onPointerUp);
      cleanupFallback = () => {
        dialog.removeEventListener('pointerdown', onPointerDown);
        dialog.removeEventListener('pointerup', onPointerUp);
      };
    }

    return () => {
      dialog.removeEventListener('close', handleClose);
      cleanupFallback?.();
    };
  }, []);

  const patchDraft = (patch: Partial<StudioSettings>) => {
    setValidationError(null);
    setDraft((prev) => ({ ...prev, ...patch }));
  };

  const handleRestoreDefaults = () => {
    const nextDraft: StudioSettings = {
      ...DEFAULT_STUDIO_SETTINGS,
      appearance: { ...DEFAULT_APPEARANCE },
      overviewVisibleScenes: [...DEFAULT_STUDIO_SETTINGS.overviewVisibleScenes],
      overviewDefaultScene: DEFAULT_STUDIO_SETTINGS.overviewDefaultScene,
      enabledStrategies2D: [...DEFAULT_STUDIO_SETTINGS.enabledStrategies2D]
    };
    setDraft(nextDraft);
    applyAppearanceToDocument(nextDraft.appearance, nextDraft.accentColor);
    setValidationError(null);
    toast('已恢复默认参数，点击「保存并应用」生效');
  };

  const handleToggleOverviewScene = (sceneId: OverviewSceneId, nextChecked: boolean) => {
    const currentlyEnabled = draft.overviewVisibleScenes.includes(sceneId);
    if (!nextChecked && currentlyEnabled && draft.overviewVisibleScenes.length <= 1) {
      toast('产品介绍页至少保留 1 个显示场景', true);
      return;
    }
    const nextSet = new Set<OverviewSceneId>(draft.overviewVisibleScenes);
    if (nextChecked) {
      nextSet.add(sceneId);
    } else {
      nextSet.delete(sceneId);
    }
    const ordered = OVERVIEW_SCENE_OPTIONS.map((item) => item.id).filter((id) => nextSet.has(id));
    const nextDefault = ordered.includes(draft.overviewDefaultScene)
      ? draft.overviewDefaultScene
      : ordered[0];
    patchDraft({
      overviewVisibleScenes: ordered,
      overviewDefaultScene: nextDefault
    });
  };

  const handleToggleStrategy = (strategyId: string, nextChecked: boolean) => {
    const currentlyEnabled = draft.enabledStrategies2D.includes(strategyId);
    if (!nextChecked && currentlyEnabled && draft.enabledStrategies2D.length <= 1) {
      toast('至少保留 1 个启用算法', true);
      return;
    }
    const nextSet = new Set(draft.enabledStrategies2D);
    if (nextChecked) {
      nextSet.add(strategyId);
    } else {
      nextSet.delete(strategyId);
    }
    const ordered = WORKBENCH_STRATEGIES_2D.map((s) => s.id).filter((id) => nextSet.has(id));
    patchDraft({ enabledStrategies2D: ordered });
  };

  const handleSave = () => {
    const err = validateStudioSettings(draft);
    if (err) {
      setValidationError(err);
      toast(err, true);
      return;
    }
    const saved = updateStudioSettings(draft, {
      syncDirectionToWorkbench: activeTab === 'craft'
    });
    appearanceSnapshotRef.current = {
      appearance: { ...saved.appearance },
      accentColor: saved.accentColor
    };
    savedOnCloseRef.current = true;
    toast('设置已保存并应用');
    dialogRef.current?.close();
  };

  const handleTabKeyDown = (e: React.KeyboardEvent, tabId: SettingsTabId) => {
    const idx = visibleTabs.findIndex((t) => t.id === tabId);
    if (idx < 0) return;
    let nextIdx = -1;
    if (e.key === 'ArrowDown' || e.key === 'ArrowRight') {
      nextIdx = (idx + 1) % visibleTabs.length;
    } else if (e.key === 'ArrowUp' || e.key === 'ArrowLeft') {
      nextIdx = (idx - 1 + visibleTabs.length) % visibleTabs.length;
    } else if (e.key === 'Home') {
      nextIdx = 0;
    } else if (e.key === 'End') {
      nextIdx = visibleTabs.length - 1;
    }
    if (nextIdx >= 0) {
      e.preventDefault();
      const targetTab = visibleTabs[nextIdx].id;
      setActiveTab(targetTab);
      tabRefs.current[targetTab]?.focus();
    }
  };

  const allEngines = useMemo(() => {
    if (!cap) return [];
    const slittingList = Array.isArray(cap.slittingEngines) && cap.slittingEngines.length > 0
      ? cap.slittingEngines
      : cap.slittingEngine
      ? [cap.slittingEngine]
      : [];
    return [
      ...(cap.engines || []),
      ...slittingList.map((se: any) => ({
        ...se,
        shapes: ['1D STRIP'],
        modes: ['SLITTING'],
        coordinateResolutionMm: se.lengthResolutionMm ?? 1
      }))
    ];
  }, [cap]);

  const readyEngineCount = useMemo(
    () => allEngines.filter((e: any) => e.available).length,
    [allEngines]
  );

  const changedCount = useMemo(() => {
    const normalizedDraft = areAppearancesEqual(draft.appearance, storeSettings.appearance)
      ? { ...draft, appearance: storeSettings.appearance }
      : draft;
    return countChangedFields(normalizedDraft, storeSettings);
  }, [draft, storeSettings]);

  const isRealtimeTab = activeTab === 'ai-mcp' || activeTab === 'users' || activeTab === 'audit';
  const activeTabMeta = visibleTabs.find((t) => t.id === activeTab) || visibleTabs[0];

  const searchHits = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return [];
    return SETTINGS_SEARCH_INDEX.filter((item) => {
      if (item.adminOnly && !adminVisible) return false;
      const hay = `${item.title} ${item.tabLabel} ${item.keywords}`.toLowerCase();
      return hay.includes(q);
    }).slice(0, 8);
  }, [searchQuery, adminVisible]);

  const handleSelectSearchHit = (hit: SettingsSearchEntry) => {
    if (hit.developerOnly && !draft.developerMode) {
      patchDraft({ developerMode: true });
    }
    setActiveTab(hit.tabId);
    setSearchQuery('');
    setHighlightedRowId(hit.rowId);
    if (highlightTimerRef.current) {
      window.clearTimeout(highlightTimerRef.current);
    }
    highlightTimerRef.current = window.setTimeout(() => {
      setHighlightedRowId(null);
    }, 2200);
    window.setTimeout(() => {
      document.getElementById(hit.rowId)?.scrollIntoView({ block: 'center', behavior: 'smooth' });
    }, 60);
  };

  const renderTabButton = (tab: (typeof TABS)[number]) => {
    const selected = activeTab === tab.id;
    return (
      <button
        key={tab.id}
        ref={(el) => {
          tabRefs.current[tab.id] = el;
        }}
        type="button"
        role="tab"
        id={`settings-tab-${tab.id}`}
        aria-selected={selected}
        tabIndex={selected ? 0 : -1}
        {...(selected ? ({ focusgroupstart: '' } as any) : {})}
        className="sc-tab"
        onClick={() => setActiveTab(tab.id)}
        onKeyDown={(e) => handleTabKeyDown(e, tab.id)}
      >
        <span className="sc-tab-ico">{tab.icon}</span>
        <strong>{tab.label}</strong>
        {tab.id === 'engines' && draft.developerMode && allEngines.length > 0 && (
          <span className="sc-tab-pill num">
            {readyEngineCount}/{allEngines.length}
          </span>
        )}
      </button>
    );
  };

  return (
    <dialog
      ref={dialogRef}
      id="studio-settings-dialog"
      closedby="any"
      aria-labelledby={titleId}
      className="native-modal-dialog settings-center-dialog"
    >
      {/* Slim Architectural Top Bar with Breadcrumb & Quick Search */}
      <div className="sc-head">
        <div className="mp-dlg-breadcrumb">
          <span className="sc-brand-mark" aria-hidden="true">
            <svg viewBox="0 0 16 16" width="15" height="15">
              <circle cx="8" cy="8" r="2.3" fill="none" stroke="currentColor" strokeWidth="1.5" />
              <path
                d="M8 1.8v1.7M8 12.5v1.7M1.8 8h1.7M12.5 8h1.7M3.6 3.6l1.2 1.2M11.2 11.2l1.2 1.2M12.4 3.6l-1.2 1.2M4.8 11.2l-1.2 1.2"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.5"
                strokeLinecap="round"
              />
            </svg>
          </span>
          <h1 id={titleId}>设置</h1>
          <span className="mp-dlg-crumb-sep" aria-hidden="true">
            /
          </span>
          <span className="mp-dlg-crumb-cur">{activeTabMeta?.label || '画布与常规'}</span>
          {draft.developerMode && (
            <span className="sc-dev-badge num" title="开发者模式已开启：显示算法超参、引擎内核与开放接口">
              DEV
            </span>
          )}
        </div>

        <div className="sc-head-right">
          <div className="sc-search-box">
            <svg
              className="sc-search-ico"
              viewBox="0 0 16 16"
              width="13"
              height="13"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.6"
              strokeLinecap="round"
              aria-hidden="true"
            >
              <circle cx="7" cy="7" r="4.5" />
              <path d="m10.5 10.5 3 3" />
            </svg>
            <input
              type="search"
              className="sc-search-input"
              aria-label="查找设置"
              placeholder="查找设置…"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
            />
            {searchQuery && (
              <button
                type="button"
                className="sc-search-clear"
                aria-label="清空搜索"
                onClick={() => setSearchQuery('')}
              >
                ×
              </button>
            )}
          </div>
          <kbd className="sc-kbd" aria-hidden="true">
            ESC
          </kbd>
          <button
            type="button"
            className="sc-close-btn"
            aria-label="关闭设置弹窗"
            onClick={() => dialogRef.current?.close()}
          >
            <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
              <path
                d="M4 4l8 8M12 4l-8 8"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.6"
                strokeLinecap="round"
              />
            </svg>
            <span>关闭</span>
          </button>
        </div>
      </div>

      {/* Main Split Workspace: Left Vertical Tabs + Right Instrument Deck (div avoids nested <form>) */}
      <div className="sc-form">
        <div className="sc-body">
          {/* Left Vertical Tab Rail */}
          <div
            className="sc-rail"
            role="tablist"
            aria-orientation="vertical"
            aria-label="系统设置分类"
            {...({ focusgroup: 'tablist nomemory' } as any)}
          >
            <div className="sc-rail-group-label">工作台与工艺</div>
            <div className="sc-rail-tabs">{workspaceTabs.map(renderTabButton)}</div>

            {securityTabs.length > 0 && (
              <>
                <div className="sc-rail-group-label is-spaced">系统与安全</div>
                <div className="sc-rail-tabs">{securityTabs.map(renderTabButton)}</div>
              </>
            )}
          </div>

          <div className="sc-panels-host">
            {searchQuery.trim() ? (
              <div className="sc-panel">
                <div className="sc-panel-inner">
                  <div className="mp-cfg-stream">
                    <section className="mp-cfg-card sc-search-results-card" aria-label="设置搜索结果">
                      <header className="mp-cfg-group-head">
                        <div className="mp-cfg-group-title-wrap">
                          <h2 className="mp-cfg-group-title">
                            搜索 “{searchQuery.trim()}” 的设置项
                          </h2>
                          <span className="mp-cfg-sub-pill num">{searchHits.length} 项</span>
                        </div>
                        <button
                          type="button"
                          className="btn sm"
                          onClick={() => setSearchQuery('')}
                        >
                          清除搜索
                        </button>
                      </header>
                      {searchHits.length === 0 ? (
                        <div className="mp-cfg-row">
                          <div className="mp-cfg-row-meta">
                            <div className="mp-cfg-row-label">未找到匹配的设置项</div>
                            <div className="mp-cfg-row-desc">
                              请尝试“主题”“强调色”“刀缝”“余料”“起刀”“导出”等关键词
                            </div>
                          </div>
                        </div>
                      ) : (
                        searchHits.map((hit) => (
                          <button
                            key={hit.rowId}
                            type="button"
                            className="sc-search-hit-btn"
                            onClick={() => handleSelectSearchHit(hit)}
                          >
                            <span>
                              {hit.title}
                              {hit.developerOnly && !draft.developerMode && (
                                <span className="mp-cfg-row-desc" style={{ marginLeft: 8 }}>
                                  （点击将自动开启开发者模式并定位）
                                </span>
                              )}
                            </span>
                            <span className="sc-search-hit-cat">{hit.tabLabel} ▸</span>
                          </button>
                        ))
                      )}
                    </section>
                  </div>
                </div>
              </div>
            ) : (
              <>
                <SettingsGeneralTab
                  panelRef={(el) => {
                    panelRefs.current.general = el;
                  }}
                  draft={draft}
                  patchDraft={patchDraft}
                  onToggleOverviewScene={handleToggleOverviewScene}
                  highlightedRowId={highlightedRowId}
                />
                <SettingsCraftTab
                  panelRef={(el) => {
                    panelRefs.current.craft = el;
                  }}
                  draft={draft}
                  patchDraft={patchDraft}
                  packCatalogSource={packCatalogSource}
                  highlightedRowId={highlightedRowId}
                />
                <SettingsRemnantTab
                  panelRef={(el) => {
                    panelRefs.current.remnant = el;
                  }}
                  draft={draft}
                  patchDraft={patchDraft}
                  highlightedRowId={highlightedRowId}
                />
                <SettingsEnginesTab
                  panelRef={(el) => {
                    panelRefs.current.engines = el;
                  }}
                  draft={draft}
                  patchDraft={patchDraft}
                  cap={cap}
                  capLoading={capLoading}
                  capError={capError}
                  allEngines={allEngines}
                  onRefreshStatus={fetchRuntimeStatus}
                  onToggleStrategy={handleToggleStrategy}
                  highlightedRowId={highlightedRowId}
                  onSwitchTab={(tab) => setActiveTab(tab)}
                />
                <SettingsIntegrationTab
                  panelRef={(el) => {
                    panelRefs.current.integration = el;
                  }}
                  draft={draft}
                  patchDraft={patchDraft}
                  healthInfo={healthInfo}
                  highlightedRowId={highlightedRowId}
                  onSwitchTab={(tab) => setActiveTab(tab)}
                />
                <SettingsAiMcpTab
                  panelRef={(el) => {
                    panelRefs.current['ai-mcp'] = el;
                  }}
                  open={open}
                  active={activeTab === 'ai-mcp'}
                  auth={auth}
                  onClose={() => dialogRef.current?.close()}
                  highlightedRowId={highlightedRowId}
                />

                <div
                  ref={(el) => {
                    panelRefs.current.users = el;
                  }}
                  role="tabpanel"
                  aria-labelledby="settings-tab-users"
                  className="sc-panel"
                >
                  <div className="sc-panel-inner is-wide">
                    {open && activeTab === 'users' && (
                      <Suspense fallback={<EmbeddedSecurityFallback />}>
                        <UsersAdminPage auth={auth} embedded />
                      </Suspense>
                    )}
                  </div>
                </div>

                <div
                  ref={(el) => {
                    panelRefs.current.audit = el;
                  }}
                  role="tabpanel"
                  aria-labelledby="settings-tab-audit"
                  className="sc-panel"
                >
                  <div className="sc-panel-inner is-wide">
                    {open && activeTab === 'audit' && (
                      <Suspense fallback={<EmbeddedSecurityFallback />}>
                        <AuditLogsPage auth={auth} embedded />
                      </Suspense>
                    )}
                  </div>
                </div>
              </>
            )}
          </div>
        </div>

        {/* Clean Single-Row Footer */}
        <div className="sc-foot">
          {isRealtimeTab ? (
            <>
              <span className="muted" style={{ fontSize: 12 }}>
                {activeTab === 'ai-mcp'
                  ? 'AI 客户端连接配置与握手校验即时写入生效，无需点击参数保存'
                  : '安全台账与操作审计实时落库生效，无需点击参数保存'}
              </span>
              <div className="sc-foot-mid" role="status">
                {changedCount > 0 && (
                  <span className="sc-dirty-pill">
                    <i aria-hidden="true" /> 另有 {changedCount} 项工作台参数待保存
                  </span>
                )}
              </div>
              <div className="sc-foot-actions">
                <button
                  type="button"
                  className="btn"
                  onClick={() => dialogRef.current?.close()}
                >
                  关闭
                </button>
              </div>
            </>
          ) : (
            <>
              <button type="button" className="btn" onClick={handleRestoreDefaults}>
                恢复默认
              </button>

              <div className="sc-foot-mid" role="status">
                {validationError ? (
                  <span className="sc-err-msg">{validationError}</span>
                ) : changedCount > 0 ? (
                  <span className="sc-dirty-pill">
                    <i aria-hidden="true" /> {changedCount} 项待保存
                  </span>
                ) : null}
              </div>

              <div className="sc-foot-actions">
                <button
                  type="button"
                  className="btn"
                  onClick={() => dialogRef.current?.close()}
                >
                  取消
                </button>
                <button
                  type="button"
                  className="btn pri sc-save-btn"
                  onClick={handleSave}
                >
                  保存并应用
                </button>
              </div>
            </>
          )}
        </div>
      </div>
    </dialog>
  );
};
