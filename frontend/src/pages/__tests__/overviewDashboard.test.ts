import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { OverviewDashboardPage } from '../OverviewDashboardPage';
import {
  buildOverviewFromRawSources,
  loadOverviewDashboardData
} from '../overview/overviewDashboardUtils';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';
import {
  DEFAULT_OVERVIEW_VISIBLE_SCENES,
  loadOverviewSceneSettings,
  normalizeOverviewDefaultScene,
  normalizeOverviewVisibleScenes,
  persistOverviewSceneSettings,
  validateOverviewSceneSettings
} from '../../store/overviewSceneSettings';

function jsonResponse(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json' }
  });
}

function primaryHeadings(markup: string): string[] {
  return Array.from(
    markup.matchAll(/<h1\b[^>]*>(.*?)<\/h1>/gs),
    ([, html]) => html.replace(/<[^>]+>/g, '')
  );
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

  it('品牌入口有唯一的产品主标题和示例沙盒链接，不展示运营指标与第三方求解器', () => {
    const brandHtml = renderToStaticMarkup(
      React.createElement(OverviewDashboardPage, {
        auth: LOCAL_FALLBACK_SESSION,
        health: { ok: true, workers: 6, engineCount: 3 }
      })
    );

    expect(primaryHeadings(brandHtml)).toEqual(['CutPlan 智能排样与下料优化平台']);
    expect(brandHtml).toContain('href="#/showcase"');
    expect(brandHtml).toContain('href="#/workbench"');
    expect(brandHtml).not.toMatch(/<table\b/i);
    expect(brandHtml).not.toContain('overview-switch-dashboard-btn');
    expect(brandHtml).not.toContain('运营驾驶舱');
    expect(brandHtml).not.toContain('CutPlan 总览大屏');
    for (const forbidden of ['OR-Tools', 'HiGHS', 'PackingSolver', 'Deepnest', 'Gurobi', 'CPLEX', 'NewSolver']) {
      expect(brandHtml).not.toContain(forbidden);
    }
  });

  it('演示专员从品牌页只能进入示例沙盒，包括旧版 dashboard 入口', () => {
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
    expect(primaryHeadings(demoHtml)).toEqual(['CutPlan 智能排样与下料优化平台']);
    const routes = Array.from(demoHtml.matchAll(/href="(#\/[^"]*)"/g), ([, route]) => route);
    expect(new Set(routes)).toEqual(new Set(['#/showcase', '#/showcase/curtain']));
    expect(demoHtml).not.toContain('overview-switch-dashboard-btn');
  });

  it('默认展示三机台切换器并聚焦纺织首屏，严禁未实现宣称', () => {
    const html = renderToStaticMarkup(React.createElement(OverviewDashboardPage));
    for (const id of ['cp-scenarios', 'cp-slitting', 'cp-capability-lab', 'cp-workflow', 'cp-example-library']) {
      const openingTag = html.match(new RegExp(`<(?:section|footer)\\b[^>]*id="${id}"[^>]*>`, 'i'))?.[0];
      expect(openingTag).toMatch(/tabindex="-1"/i);
    }
    expect(html).toContain('data-scene="textile"');
    expect(html).toContain('data-testid="overview-scene-switcher"');
    expect(html).toContain('data-testid="overview-scene-tab-textile"');
    expect(html).toContain('data-testid="overview-scene-tab-sheet-metal"');
    expect(html).toContain('data-testid="overview-scene-tab-roll-slitting"');
    expect(html).toContain('data-testid="scenario-tab-curtain"');
    expect(html).toContain('data-testid="scenario-tab-garment"');
    expect(html).toMatch(/<button[^>]*aria-pressed="true"[^>]*data-testid="scenario-tab-curtain"|<button[^>]*data-testid="scenario-tab-curtain"[^>]*aria-pressed="true"/);
    expect(html).toMatch(/<button[^>]*aria-pressed="false"[^>]*data-testid="scenario-tab-garment"|<button[^>]*data-testid="scenario-tab-garment"[^>]*aria-pressed="false"/);
    expect(html).toContain('服装裁床');
    expect(html).toContain('窗帘家纺');
    expect(html).not.toMatch(/电子锯|机床零件/);
    expect(html).not.toMatch(/对条对格|对花循环/);
  });

  it('按设置过滤可见场景：单场景隐藏切换器，多场景尊重默认首屏且 DEMO 外链仅限示例沙盒', () => {
    const steelOnlyHtml = renderToStaticMarkup(
      React.createElement(OverviewDashboardPage, {
        visibleScenes: ['sheet-metal'],
        defaultSceneId: 'sheet-metal'
      })
    );
    expect(steelOnlyHtml).toContain('data-scene="sheet-metal"');
    expect(steelOnlyHtml).not.toContain('data-testid="overview-scene-switcher"');
    expect(steelOnlyHtml).toContain('钣金激光套料');
    expect(steelOnlyHtml).toContain('href="#/showcase/SHEET_METAL_LASER"');
    expect(steelOnlyHtml).toContain('href="#/showcase/SHEET_METAL_COEDGE"');

    const rollDemoHtml = renderToStaticMarkup(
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
        visibleScenes: ['sheet-metal', 'roll-slitting'],
        defaultSceneId: 'roll-slitting'
      })
    );
    expect(rollDemoHtml).toContain('data-scene="roll-slitting"');
    expect(rollDemoHtml).toContain('data-testid="overview-scene-tab-sheet-metal"');
    expect(rollDemoHtml).toContain('data-testid="overview-scene-tab-roll-slitting"');
    expect(rollDemoHtml).not.toContain('data-testid="overview-scene-tab-textile"');
    const demoRoutes = Array.from(rollDemoHtml.matchAll(/href="(#\/[^"]*)"/g), ([, r]) => r);
    expect(demoRoutes.length).toBeGreaterThan(0);
    expect(demoRoutes.every((r) => r === '#/showcase' || r.startsWith('#/showcase/'))).toBe(true);
  });

  it('介绍页场景显隐配置支持规范化、非法回退、持久化与至少保留 1 屏校验', () => {
    expect(normalizeOverviewVisibleScenes(['roll-slitting', 'bad', 'textile', 'roll-slitting'])).toEqual([
      'textile',
      'roll-slitting'
    ]);
    expect(normalizeOverviewVisibleScenes([])).toEqual(DEFAULT_OVERVIEW_VISIBLE_SCENES);
    expect(normalizeOverviewDefaultScene('textile', ['sheet-metal', 'roll-slitting'])).toBe('sheet-metal');
    expect(validateOverviewSceneSettings({ overviewVisibleScenes: [] })).toContain('至少保留 1 个显示场景');
    expect(validateOverviewSceneSettings({ overviewVisibleScenes: ['sheet-metal'] })).toBeNull();

    const map = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => map.get(k) ?? null,
      setItem: (k: string, v: string) => {
        map.set(k, v);
      },
      removeItem: (k: string) => {
        map.delete(k);
      },
      clear: () => map.clear()
    });
    try {
      const saved = persistOverviewSceneSettings({
        overviewVisibleScenes: ['roll-slitting', 'sheet-metal'],
        overviewDefaultScene: 'roll-slitting'
      });
      expect(saved.overviewVisibleScenes).toEqual(['sheet-metal', 'roll-slitting']);
      expect(saved.overviewDefaultScene).toBe('roll-slitting');
      expect(loadOverviewSceneSettings()).toEqual(saved);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('二维排料之后展示一维搭切，默认选中两条搭切并能进入同一卷帘算例', () => {
    const html = renderToStaticMarkup(React.createElement(OverviewDashboardPage));
    const sectionOrder = Array.from(
      html.matchAll(/<section\b[^>]*\bid="(cp-scenarios|cp-slitting|cp-capability-lab)"[^>]*>/g),
      ([, id]) => id
    );
    expect(sectionOrder).toEqual(['cp-scenarios', 'cp-slitting', 'cp-capability-lab']);

    const slitting = html.match(/<section\b[^>]*\bid="cp-slitting"[^>]*>[\s\S]*?<\/section>/)?.[0] ?? '';
    expect(slitting).toContain('href="#/showcase/curtain"');
    const controls = Array.from(
      slitting.matchAll(/<button\b([^>]*)>([\s\S]*?)<\/button>/g),
      ([, attributes, body]) => ({
        label: body.replace(/<[^>]+>/g, '').trim(),
        pressed: attributes.match(/\baria-pressed="(true|false)"/)?.[1]
      })
    );
    expect(controls).toEqual(expect.arrayContaining([
      { label: '两条搭切', pressed: 'true' },
      { label: '四条搭切', pressed: 'false' }
    ]));
  });
});
