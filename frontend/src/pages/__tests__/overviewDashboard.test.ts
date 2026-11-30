import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { OverviewDashboardPage } from '../OverviewDashboardPage';
import {
  buildOverviewFromRawSources,
  loadOverviewDashboardData
} from '../overview/overviewDashboardUtils';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';

function jsonResponse(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json' }
  });
}

describe('CutPlan 品牌宣传页 (#/overview) 与总览聚合工具单测', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('优先调用 /api/v2/overview/summary 并在可用时直接归一化返回', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url === '/api/v2/overview/summary') {
        return jsonResponse({
          refreshedAt: '2026-11-29T08:00:00Z',
          kpis: {
            openOrderCount: 4,
            openPieceCount: 68,
            urgentOrderCount: 1,
            passedRollCount: 3,
            passedRollRemainingM: 145.6,
            availableRemnantCount: 2,
            availableRemnantAreaM2: 6.45,
            pendingRollCount: 1,
            pendingDraftCount: 2,
            draftNeedsReviewCount: 1,
            avgUtilizationPct: 89.4,
            utilizationSampleCount: 5,
            utilizationBasisLabel: '近 5 套方案预计',
            recoveredRemnantAreaM2: 3.25,
            hasPostedReports: true,
            postedReportCount: 2,
            reconciliationStatus: 'BALANCED',
            ledgerRevision: 18,
            engineOk: true,
            engineCount: 3
          },
          workflowCounts: {
            openOrders: 4,
            pendingDrafts: 2,
            deliverableSchemes: 3,
            pendingInspectionRolls: 1,
            costReportCount: 2
          },
          todos: {
            openTasks: [],
            pendingDrafts: [],
            deliverableSchemes: [],
            pendingRolls: []
          }
        });
      }
      throw new Error(`Unexpected fallback call: ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);

    const data = await loadOverviewDashboardData({
      healthProp: { ok: true, workers: 4, engineCount: 3 }
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(data.sourceMode).toBe('summary-api');
    expect(data.kpis.openOrderCount).toBe(4);
    expect(data.kpis.openPieceCount).toBe(68);
    expect(data.kpis.reconciliationStatus).toBe('BALANCED');
    expect(data.kpis.recoveredRemnantAreaM2).toBe(3.25);
  });

  it('当 /api/v2/overview/summary 返回 404 时自动降级并行请求 8 个只读接口且绝不虚构指标', async () => {
    const requestedUrls: string[] = [];
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      requestedUrls.push(url);
      if (url === '/api/v2/overview/summary') {
        return jsonResponse({ message: 'Not Found' }, 404);
      }
      if (url.startsWith('/api/v2/demand-pool')) {
        return jsonResponse([
          {
            id: 'TASK-LOW',
            name: '普通窗帘单',
            materialModel: 'TC-100',
            dimension: 'RECT_2D',
            priority: 'NORMAL',
            dueDate: '2026-12-10',
            orderedTotal: 10,
            plannedTotal: 0,
            completedTotal: 0,
            openTotal: 10,
            status: 'OPEN'
          },
          {
            id: 'TASK-URGENT',
            name: '加急补片单',
            materialModel: 'TC-100',
            dimension: 'CONTOUR_2D',
            priority: 'URGENT',
            dueDate: '2026-11-30',
            orderedTotal: 8,
            plannedTotal: 2,
            completedTotal: 0,
            openTotal: 6,
            status: 'PARTIAL_PLANNED'
          }
        ]);
      }
      if (url.startsWith('/api/v2/schemes')) {
        return jsonResponse([
          {
            scheme: {
              id: 'SCH-1',
              title: '有效方案1',
              taskName: '加急补片单',
              state: 'AWAITING_ROLL',
              dimension: 'RECT_2D',
              materialModel: 'TC-100',
              widthMm: 1600,
              occupiedLengthMm: 2200,
              utilizationPct: 88.2
            }
          },
          {
            scheme: {
              id: 'SCH-CANCEL',
              title: '已作废方案',
              state: 'CANCELLED',
              utilizationPct: 10.0
            }
          }
        ]);
      }
      if (url.startsWith('/api/v2/workbench/drafts')) {
        return jsonResponse({
          items: [
            {
              id: 'DRF-1',
              draftId: 'DRF-1',
              status: 'PENDING_CONFIRMATION',
              issuedAt: '2026-11-29T07:00:00Z',
              expiresAt: '2099-01-01T00:00:00Z',
              stale: true,
              staleReasons: ['任务变更'],
              target: { resultId: 'RES-1', taskId: 'TASK-URGENT', materialType: 'FREE_CANVAS' },
              riskChecks: []
            }
          ],
          total: 1,
          page: 0,
          size: 10,
          pendingCount: 1
        });
      }
      if (url === '/api/v2/rolls') return jsonResponse([]);
      if (url === '/api/v2/remnants') return jsonResponse([]);
      if (url === '/api/v2/health') {
        return jsonResponse({
          status: 'UP',
          packingsolverAvailable: true,
          packingsolverIrregularAvailable: true,
          slittingAvailable: true,
          revision: 7
        });
      }
      if (url === '/api/v2/inventory-ledger/reconciliation') {
        return jsonResponse({ status: 'UNPOSTED', revision: 7 });
      }
      if (url === '/api/v2/analytics/cost-summary') {
        return jsonResponse({ summary: { totalReports: 0 } });
      }
      return jsonResponse({}, 404);
    });
    vi.stubGlobal('fetch', fetchMock);

    const data = await loadOverviewDashboardData({
      healthProp: { ok: true, workers: 2, engineCount: 3 }
    });

    expect(data.sourceMode).toBe('fallback-readonly');
    expect(requestedUrls).toEqual(
      expect.arrayContaining([
        '/api/v2/overview/summary',
        '/api/v2/demand-pool?limit=50',
        '/api/v2/schemes?summary=true&limit=50',
        '/api/v2/workbench/drafts?status=PENDING_CONFIRMATION&page=0&size=10',
        '/api/v2/rolls',
        '/api/v2/remnants',
        '/api/v2/health',
        '/api/v2/inventory-ledger/reconciliation',
        '/api/v2/analytics/cost-summary'
      ])
    );

    expect(data.todos.openTasks[0].id).toBe('TASK-URGENT');
    expect(data.kpis.openOrderCount).toBe(2);
    expect(data.kpis.openPieceCount).toBe(16);
    expect(data.kpis.urgentOrderCount).toBe(1);
    expect(data.kpis.inventoryIsEmpty).toBe(true);
    expect(data.kpis.avgUtilizationPct).toBe(88.2);
    expect(data.kpis.hasPostedReports).toBe(false);
    expect(data.kpis.recoveredRemnantAreaM2).toBeNull();
    expect(data.kpis.pendingDraftCount).toBe(1);
    expect(data.kpis.draftNeedsReviewCount).toBe(1);
  });

  it('健康检查同时兼容 cutkernelGuillotineAvailable / cutkernelIrregularAvailable 与旧 packingsolver 字段，不误报离线', () => {
    const cutkernelOnly = buildOverviewFromRawSources({
      health: {
        status: 'UP',
        cutkernelGuillotineAvailable: true,
        cutkernelIrregularAvailable: true,
        slittingAvailable: true,
        revision: 1
      }
    });
    expect(cutkernelOnly.capabilities.nesting2d).toBe(true);
    expect(cutkernelOnly.capabilities.contour2d).toBe(true);
    expect(cutkernelOnly.capabilities.slitting1d).toBe(true);
    expect(cutkernelOnly.kpis.engineOk).toBe(true);
    expect(cutkernelOnly.kpis.engineCount).toBe(3);

    const mixedWithLegacyFalse = buildOverviewFromRawSources({
      health: {
        status: 'UP',
        cutkernelGuillotineAvailable: true,
        cutkernelIrregularAvailable: true,
        packingsolverAvailable: false,
        packingsolverIrregularAvailable: false,
        slittingAvailable: true
      }
    });
    expect(mixedWithLegacyFalse.capabilities.nesting2d).toBe(true);
    expect(mixedWithLegacyFalse.capabilities.contour2d).toBe(true);
    expect(mixedWithLegacyFalse.kpis.engineCount).toBe(3);

    const bothUnavailable = buildOverviewFromRawSources({
      health: {
        status: 'DEGRADED',
        cutkernelGuillotineAvailable: false,
        cutkernelIrregularAvailable: false,
        packingsolverAvailable: false,
        packingsolverIrregularAvailable: false,
        slittingAvailable: false
      }
    });
    expect(bothUnavailable.capabilities.nesting2d).toBe(false);
    expect(bothUnavailable.capabilities.contour2d).toBe(false);
    expect(bothUnavailable.capabilities.slitting1d).toBe(false);
    expect(bothUnavailable.kpis.engineCount).toBe(0);
  });

  it('OverviewDashboardPage 渲染动效品牌宣传页，彻底移除运营驾驶舱与压测表，严禁出现第三方求解器词且隔离 DEMO 角色', () => {
    const brandHtml = renderToStaticMarkup(
      React.createElement(OverviewDashboardPage, {
        auth: LOCAL_FALLBACK_SESSION,
        health: { ok: true, workers: 6, engineCount: 3 }
      })
    );

    expect(brandHtml).toContain('<h1 class="cp-hero-title">CutPlan 智能排样与下料优化平台</h1>');
    expect(brandHtml).toContain('让每一毫米材料，向零浪费收敛');
    expect(brandHtml).toContain('data-testid="hero-kinetic-stage"');
    expect(brandHtml).toContain('data-testid="engine-stage-guillotine"');
    expect(brandHtml).toContain('data-testid="brand-bento-drag-guard"');
    expect(brandHtml).toContain('data-testid="brand-bento-remnant-relay"');
    expect(brandHtml).toContain('data-testid="brand-bento-dual-track"');
    expect(brandHtml).toContain('data-testid="brand-bento-cam-export"');
    expect(brandHtml).toContain('data-testid="brand-industry-detail"');
    expect(brandHtml).toContain('#/showcase');
    expect(brandHtml).toContain('#/workbench');

    // 彻底不存在运营驾驶舱、旧总览大屏与压测表格数据
    expect(brandHtml).not.toContain('overview-switch-dashboard-btn');
    expect(brandHtml).not.toContain('运营驾驶舱');
    expect(brandHtml).not.toContain('CutPlan 总览大屏');
    for (const forbidden of ['OR-Tools', 'HiGHS', 'PackingSolver', 'Deepnest', 'Gurobi', 'CPLEX', 'NewSolver']) {
      expect(brandHtml).not.toContain(forbidden);
    }

    const demoHtml = renderToStaticMarkup(
      React.createElement(OverviewDashboardPage, {
        auth: {
          enabled: true,
          authenticated: true,
          username: 'demo',
          displayName: '演示专员',
          role: 'DEMO',
          roles: ['DEMO'],
          actorType: 'USER',
          agentId: null,
          scopes: []
        },
        health: { ok: true, workers: 6, engineCount: 3 },
        initialViewMode: 'dashboard'
      })
    );
    expect(demoHtml).toContain('CutPlan 智能排样与下料优化平台');
    expect(demoHtml).toContain('#/showcase');
    expect(demoHtml).not.toContain('overview-switch-dashboard-btn');
    expect(demoHtml).not.toContain('#/workbench');
    expect(demoHtml).not.toContain('#/ai-hub');
    expect(demoHtml).not.toContain('#/settings');
  });
});
