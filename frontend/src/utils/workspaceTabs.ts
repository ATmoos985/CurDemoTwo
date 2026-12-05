import type { ParsedRoute } from './routeUtils';
import { scopeTenantStorageKey } from './authClient';

export interface WorkspaceTabItem {
  id: string;
  label: string;
  href: string;
  pinned?: boolean;
}

export interface WorkspaceTabMeta {
  id: string;
  label: string;
  defaultHref: string;
  pinned?: boolean;
  adminOnly?: boolean;
}

export const WORKSPACE_TABS_STORAGE_KEY = 'cutplan.workspace.tabs.v1';

export const TAB_PAGE_META: Record<string, WorkspaceTabMeta> = {
  overview: {
    id: 'overview',
    label: '产品总览',
    defaultHref: '#/overview'
  },
  workbench: {
    id: 'workbench',
    label: '搭切工作台',
    defaultHref: '#/workbench',
    pinned: true
  },
  demands: {
    id: 'demands',
    label: '新建订单',
    defaultHref: '#/demands'
  },
  'demand-library': {
    id: 'demand-library',
    label: '待排订单',
    defaultHref: '#/demand-library'
  },
  clusters: {
    id: 'clusters',
    label: '纸样模板',
    defaultHref: '#/clusters'
  },
  results: {
    id: 'results',
    label: '方案与工单',
    defaultHref: '#/results'
  },
  'ai-hub': {
    id: 'ai-hub',
    label: 'AI 协作中心',
    defaultHref: '#/ai-hub'
  },
  reconciliation: {
    id: 'reconciliation',
    label: '复检与对账',
    defaultHref: '#/reconciliation'
  },
  'cost-analytics': {
    id: 'cost-analytics',
    label: '成本与备料',
    defaultHref: '#/cost-analytics'
  },
  inventory: {
    id: 'inventory',
    label: '卷料台账',
    defaultHref: '#/inventory'
  },
  inspection: {
    id: 'inspection',
    label: '验布打标',
    defaultHref: '#/inspection'
  },
  documents: {
    id: 'documents',
    label: '出入库单',
    defaultHref: '#/documents'
  },
  garment: {
    id: 'garment',
    label: '服装唛架',
    defaultHref: '#/garment'
  },
  showcase: {
    id: 'showcase',
    label: '示例沙盒',
    defaultHref: '#/showcase'
  },
  users: {
    id: 'users',
    label: '用户权限管理',
    defaultHref: '#/users',
    adminOnly: true
  },
  'audit-logs': {
    id: 'audit-logs',
    label: '操作审计流水',
    defaultHref: '#/audit-logs',
    adminOnly: true
  }
};

const NON_TAB_PAGES = new Set(['login', 'settings', 'profile']);

export function normalizeTabPageId(page: string): string {
  if (page === 'slitting') return 'workbench';
  return page;
}

function getDefaultPinnedTab(demoOnly = false): WorkspaceTabItem {
  const meta = demoOnly ? TAB_PAGE_META.overview : TAB_PAGE_META.workbench;
  return {
    id: meta.id,
    label: demoOnly ? 'CutPlan 概览' : meta.label,
    href: meta.defaultHref,
    pinned: true
  };
}

function normalizeHref(rawHash: string | undefined, fallbackHref: string): string {
  const trimmed = String(rawHash || '').trim();
  if (!trimmed) return fallbackHref;
  if (trimmed.startsWith('#/')) return trimmed;
  if (trimmed.startsWith('/')) return `#${trimmed}`;
  return `#/${trimmed.replace(/^#?/, '')}`;
}

export function pruneUnauthorizedTabs(
  tabs: WorkspaceTabItem[],
  isAdminVisible: boolean,
  demoOnly = false
): WorkspaceTabItem[] {
  const filtered = tabs.filter((tab) => {
    if (NON_TAB_PAGES.has(tab.id)) return false;
    if (demoOnly && tab.id !== 'overview' && tab.id !== 'showcase') return false;
    const meta = TAB_PAGE_META[tab.id];
    if (!meta) return false;
    if (meta.adminOnly && !isAdminVisible) return false;
    return true;
  });
  return ensurePinnedFirst(filtered, demoOnly);
}

function ensurePinnedFirst(tabs: WorkspaceTabItem[], demoOnly = false): WorkspaceTabItem[] {
  const seen = new Set<string>();
  const pinnedKey = demoOnly ? 'overview' : 'workbench';
  let pinnedTab: WorkspaceTabItem | null = null;
  const others: WorkspaceTabItem[] = [];

  for (const item of tabs) {
    if (!item || typeof item.id !== 'string' || seen.has(item.id)) continue;
    if (demoOnly && item.id !== 'overview' && item.id !== 'showcase') continue;
    const meta = TAB_PAGE_META[item.id];
    if (!meta) continue;
    seen.add(item.id);
    if (item.id === pinnedKey) {
      pinnedTab = {
        id: pinnedKey,
        label: demoOnly ? 'CutPlan 概览' : meta.label,
        href: item.href || meta.defaultHref,
        pinned: true
      };
    } else {
      others.push({
        id: item.id,
        label: meta.label,
        href: item.href || meta.defaultHref
      });
    }
  }

  return [pinnedTab || getDefaultPinnedTab(demoOnly), ...others];
}

export function syncTabsWithRoute(
  tabs: WorkspaceTabItem[],
  route: ParsedRoute,
  rawHash: string,
  isAdminVisible: boolean,
  demoOnly = false
): WorkspaceTabItem[] {
  const base = pruneUnauthorizedTabs(tabs, isAdminVisible, demoOnly);
  if (NON_TAB_PAGES.has(route.page)) {
    return base;
  }
  const tabId = normalizeTabPageId(route.page);
  if (demoOnly && tabId !== 'overview' && tabId !== 'showcase') {
    return base;
  }
  const meta = TAB_PAGE_META[tabId];
  if (!meta) return base;
  if (meta.adminOnly && !isAdminVisible) return base;

  const isPinned = demoOnly ? tabId === 'overview' : Boolean(meta.pinned);
  const resolvedLabel = demoOnly && tabId === 'overview' ? 'CutPlan 概览' : meta.label;
  const nextHref = normalizeHref(rawHash, meta.defaultHref);
  const existingIdx = base.findIndex((t) => t.id === tabId);
  if (existingIdx >= 0) {
    const existing = base[existingIdx];
    if (existing.href === nextHref && existing.label === resolvedLabel) {
      return base;
    }
    const next = [...base];
    next[existingIdx] = {
      ...existing,
      label: resolvedLabel,
      href: nextHref,
      ...(isPinned ? { pinned: true } : {})
    };
    return next;
  }

  return [
    ...base,
    {
      id: meta.id,
      label: resolvedLabel,
      href: nextHref,
      ...(isPinned ? { pinned: true } : {})
    }
  ];
}

export function closeWorkspaceTab(
  tabs: WorkspaceTabItem[],
  targetId: string,
  activePageId: string,
  demoOnly = false
): { nextTabs: WorkspaceTabItem[]; nextHref: string | null } {
  const idx = tabs.findIndex((t) => t.id === targetId);
  if (idx < 0) return { nextTabs: tabs, nextHref: null };
  const target = tabs[idx];
  const targetPinned = demoOnly ? target.id === 'overview' : Boolean(target.pinned || TAB_PAGE_META[target.id]?.pinned);
  if (targetPinned) {
    return { nextTabs: tabs, nextHref: null };
  }

  const nextTabs = tabs.filter((t) => t.id !== targetId);
  const normalizedActive = normalizeTabPageId(activePageId);
  if (normalizedActive !== targetId) {
    return { nextTabs, nextHref: null };
  }

  const fallback = nextTabs[Math.max(0, idx - 1)] || nextTabs[0] || getDefaultPinnedTab(demoOnly);
  return {
    nextTabs,
    nextHref: fallback.href
  };
}

export function closeOtherWorkspaceTabs(
  tabs: WorkspaceTabItem[],
  keepId: string,
  demoOnly = false
): WorkspaceTabItem[] {
  const normalizedKeep = normalizeTabPageId(keepId);
  const pinnedKey = demoOnly ? 'overview' : 'workbench';
  const kept = tabs.filter((t) => t.pinned || t.id === pinnedKey || t.id === normalizedKeep);
  return ensurePinnedFirst(kept, demoOnly);
}

export function closeAllClosableTabs(tabs: WorkspaceTabItem[], demoOnly = false): WorkspaceTabItem[] {
  const pinnedKey = demoOnly ? 'overview' : 'workbench';
  const pinnedOnly = tabs.filter((t) => t.pinned || t.id === pinnedKey);
  return ensurePinnedFirst(pinnedOnly, demoOnly);
}

export function getWorkspaceTabsStorageKey(): string {
  return scopeTenantStorageKey(WORKSPACE_TABS_STORAGE_KEY);
}

export function loadInitialWorkspaceTabs(
  initialRoute: ParsedRoute,
  isAdminVisible: boolean,
  rawHash?: string,
  demoOnly = false
): WorkspaceTabItem[] {
  let restored: WorkspaceTabItem[] = [getDefaultPinnedTab(demoOnly)];
  try {
    if (typeof sessionStorage !== 'undefined') {
      const raw = sessionStorage.getItem(getWorkspaceTabsStorageKey());
      if (raw) {
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed)) {
          restored = parsed.filter(
            (it): it is WorkspaceTabItem =>
              Boolean(it) && typeof it.id === 'string' && typeof it.href === 'string'
          );
        }
      }
    }
  } catch {
    restored = [getDefaultPinnedTab(demoOnly)];
  }

  const sanitized = pruneUnauthorizedTabs(restored, isAdminVisible, demoOnly);
  const hashToSync =
    rawHash ??
    (initialRoute.rawKey ? `#/${initialRoute.rawKey}` : `#/${initialRoute.page}`);
  return syncTabsWithRoute(sanitized, initialRoute, hashToSync, isAdminVisible, demoOnly);
}

export function saveWorkspaceTabs(tabs: WorkspaceTabItem[]): void {
  try {
    if (typeof sessionStorage !== 'undefined') {
      sessionStorage.setItem(getWorkspaceTabsStorageKey(), JSON.stringify(tabs));
    }
  } catch {
    // 忽略隐私模式或存储配额异常
  }
}
