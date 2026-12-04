import React from 'react';
import { AuthSession } from '../utils/authClient';
import { isDemoShowcaseSession } from '../utils/rbacPermissions';
import { canAccessAdminSecurity } from '../utils/securityApi';
import { ParsedRoute } from '../utils/routeUtils';

export interface NavSubItem {
  id: string;
  label: string;
  href: string;
  icon: React.ReactNode;
  badge?: number;
  isActive: (r: ParsedRoute) => boolean;
}

export interface NavCategory {
  id: string;
  label: string;
  items: NavSubItem[];
}

export const NAV_PAGE_ICONS: Record<string, React.ReactNode> = {
  overview: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="2.2" y="2.4" width="5" height="5" rx="1" />
      <rect x="8.8" y="2.4" width="5" height="3.6" rx="1" />
      <rect x="8.8" y="7.6" width="5" height="6" rx="1" />
      <rect x="2.2" y="9" width="5" height="4.6" rx="1" />
    </svg>
  ),
  'ai-hub': (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="3" y="4.2" width="10" height="8.6" rx="2" />
      <path d="M8 2v2.2M6 8.2h.01M10 8.2h.01M6.2 10.6h3.6" />
      <path d="M1.6 7.4v2.2M14.4 7.4v2.2" />
    </svg>
  ),
  demands: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M8.5 13.5H3.5a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1h7a1 1 0 0 1 1 1V7" />
      <path d="M5 5.6h4M5 8.4h2.6" />
      <path d="M11.5 9.2v4.6M9.2 11.5h4.6" />
    </svg>
  ),
  'demand-library': (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="2.2" y="2.6" width="11.6" height="10.8" rx="1.6" />
      <path d="M4.8 5.6h6.4M4.8 8.2h4.2" />
      <path d="M4.8 10.8h6.4" opacity="0.32" />
      <path d="M4.8 10.8h3.8" />
    </svg>
  ),
  clusters: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M2.5 5.2h6.3l2 2v6.3H2.5V5.2Z" />
      <path d="M5.4 5.2V3.3a.8.8 0 0 1 .8-.8h5.2l2.1 2.1v5.9a.8.8 0 0 1-.8.8h-1.9" />
    </svg>
  ),
  workbench: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="2.2" y="2.6" width="11.6" height="10.8" rx="1.4" />
      <path d="M9.4 2.6v10.8M2.2 8.2h7.2M9.4 6.2h4.4" />
    </svg>
  ),
  results: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M8.5 2.6H3.4a1 1 0 0 0-1 1v9a1 1 0 0 0 1 1h9.2a1 1 0 0 0 1-1V7.6" />
      <rect x="4.6" y="7.8" width="3.4" height="3.2" rx="0.5" />
      <path d="M4.6 5.4h2.8M9.5 6.5l4-4M10.4 2.5h3.1v3.1" />
    </svg>
  ),
  reconciliation: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M8 2.2 13 4.2v3.7c0 3-2 4.9-5 5.9-3-1-5-2.9-5-5.9V4.2L8 2.2Z" />
      <path d="m5.8 8.1 1.5 1.5 3-3.1" />
    </svg>
  ),
  'cost-analytics': (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M2.4 13.2h11.2M4.2 13.2V9.4M7.8 13.2V6.6M11.4 13.2V7.8" />
      <circle cx="11.4" cy="4.1" r="1.4" />
    </svg>
  ),
  inventory: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <circle cx="5.5" cy="6.5" r="3.1" />
      <circle cx="5.5" cy="6.5" r="0.8" />
      <path d="M5.5 3.4h4.8a3.1 3.1 0 0 1 0 6.2" />
      <path d="M5.5 9.6h8l-1.2 3H4.3l1.2-3Z" />
    </svg>
  ),
  inspection: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M2.2 3.6h11.6M2.2 12.4h11.6" />
      <circle cx="8" cy="8" r="2.3" />
      <path d="M8 4.8V6M8 10v1.2M4.8 8H6M10 8h1.2" />
    </svg>
  ),
  documents: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M3 6.8V3.3a1 1 0 0 1 1-1h8a1 1 0 0 1 1 1v3.5M5.5 4.8h5" />
      <path d="M3.2 9.6h9.4m-1.8-1.5 1.8 1.5-1.8 1.5" />
      <path d="M12.6 12.8H3.2M5 11.3l-1.8 1.5L5 14.3" />
    </svg>
  ),
  showcase: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M6.2 2.4h3.6M6.8 2.4v3.4L3.4 12a1.2 1.2 0 0 0 1 1.8h7.2a1.2 1.2 0 0 0 1-1.8L9.2 5.8V2.4M4.8 9.8h6.4" />
    </svg>
  ),
  garment: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M5.6 2.5 3 4.2l1.2 2.1 1.4-.7v4.5h4.8V5.6l1.4.7L13 4.2l-2.6-1.7a2.4 2.4 0 0 1-4.8 0Z" />
      <path d="M2.6 13h10.8M4.2 11.6 2.6 13l1.6 1.4M11.8 11.6 13.4 13l-1.6 1.4" />
    </svg>
  ),
  users: (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M8 2.1 13 4v3.8c0 3-2 5-5 6.1-3-1.1-5-3.1-5-6.1V4l5-1.9Z" />
      <circle cx="8" cy="7.2" r="1.4" />
    </svg>
  ),
  'audit-logs': (
    <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="2.6" y="2.4" width="10.8" height="11.2" rx="1.4" />
      <path d="M5.2 5.8h5.6M5.2 8.4h5.6M5.2 11h3.6" />
    </svg>
  )
};

export function getNavItemIconByPage(page: string): React.ReactNode {
  const key = page === 'slitting' ? 'workbench' : page;
  return NAV_PAGE_ICONS[key] || NAV_PAGE_ICONS.workbench;
}

export function buildNavCategories(params: {
  candidateCount: number;
  clusterCount: number;
  auth?: AuthSession;
}): NavCategory[] {
  const { candidateCount, clusterCount, auth } = params;

  if (isDemoShowcaseSession(auth)) {
    return [
      {
        id: 'demo-showcase',
        label: '演练中心',
        items: [
          {
            id: 'showcase-all',
            label: '示例沙盒',
            href: '#/showcase',
            icon: NAV_PAGE_ICONS.showcase,
            isActive: (r) => r.page === 'showcase'
          }
        ]
      }
    ];
  }

  const categories: NavCategory[] = [
    {
      id: 'flow',
      label: '生产主流程',
      items: [
        {
          id: 'demand-library',
          label: '订单与需求',
          href: '#/demand-library',
          icon: NAV_PAGE_ICONS['demand-library'],
          badge: clusterCount || undefined,
          isActive: (r) =>
            r.page === 'demand-library' || r.page === 'demands' || r.page === 'clusters'
        },
        {
          id: 'workbench',
          label: '搭切工作台',
          href: '#/workbench',
          icon: NAV_PAGE_ICONS.workbench,
          badge: candidateCount || undefined,
          isActive: (r) => r.page === 'workbench' || r.page === 'slitting'
        },
        {
          id: 'results-center',
          label: '方案与交付',
          href: '#/results',
          icon: NAV_PAGE_ICONS.results,
          isActive: (r) => r.page === 'results'
        },
        {
          id: 'ai-hub',
          label: 'AI 协作中心',
          href: '#/ai-hub',
          icon: NAV_PAGE_ICONS['ai-hub'],
          isActive: (r) => r.page === 'ai-hub'
        }
      ]
    },
    {
      id: 'inventory',
      label: '库存与车间（可选）',
      items: [
        {
          id: 'stock',
          label: '卷料台账',
          href: '#/inventory',
          icon: NAV_PAGE_ICONS.inventory,
          isActive: (r) => r.page === 'inventory'
        },
        {
          id: 'inspection',
          label: '验布打标',
          href: '#/inspection',
          icon: NAV_PAGE_ICONS.inspection,
          isActive: (r) => r.page === 'inspection'
        },
        {
          id: 'documents',
          label: '出入库单',
          href: '#/documents',
          icon: NAV_PAGE_ICONS.documents,
          isActive: (r) => r.page === 'documents'
        }
      ]
    },
    {
      id: 'analytics',
      label: '核算与试验（可选）',
      items: [
        {
          id: 'reconciliation',
          label: '复检与对账',
          href: '#/reconciliation',
          icon: NAV_PAGE_ICONS.reconciliation,
          isActive: (r) => r.page === 'reconciliation'
        },
        {
          id: 'cost-analytics',
          label: '成本与备料',
          href: '#/cost-analytics',
          icon: NAV_PAGE_ICONS['cost-analytics'],
          isActive: (r) => r.page === 'cost-analytics'
        },
        {
          id: 'garment',
          label: '服装唛架',
          href: '#/garment',
          icon: NAV_PAGE_ICONS.garment,
          isActive: (r) => r.page === 'garment'
        },
        {
          id: 'showcase-all',
          label: '示例沙盒',
          href: '#/showcase',
          icon: NAV_PAGE_ICONS.showcase,
          isActive: (r) => r.page === 'showcase'
        }
      ]
    }
  ];

  if (auth && canAccessAdminSecurity(auth)) {
    categories.push({
      id: 'governance',
      label: '系统治理',
      items: [
        {
          id: 'users',
          label: '用户权限管理',
          href: '#/users',
          icon: NAV_PAGE_ICONS.users,
          isActive: (r) => r.page === 'users'
        },
        {
          id: 'audit-logs',
          label: '操作审计流水',
          href: '#/audit-logs',
          icon: NAV_PAGE_ICONS['audit-logs'],
          isActive: (r) => r.page === 'audit-logs'
        }
      ]
    });
  }

  return categories;
}
