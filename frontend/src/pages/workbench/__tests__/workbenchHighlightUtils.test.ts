import { describe, expect, it } from 'vitest';
import type { SlittingOrderLine, SlittingSchemeRun } from '../../../store/studioTypes';
import { resolveWorkbenchHighlight } from '../workbenchHighlightUtils';

function makeOrders(): SlittingOrderLine[] {
  return [
    { id: 'ord-1', name: 'A公司-740', widthMm: 740, lengthMm: 3000, quantity: 20 },
    { id: 'ord-2', name: 'B公司-740', widthMm: 740, lengthMm: 3000, quantity: 10 },
    { id: 'ord-3', name: 'C公司-900', widthMm: 900, lengthMm: 3000, quantity: 15 }
  ];
}

function makeScheme(withAllocations = true): SlittingSchemeRun {
  return {
    id: 'SLIT-QUALITY',
    strategyId: 'QUALITY',
    strategyName: '精确解',
    state: 'SUCCEEDED',
    motherWidthMm: 4500,
    leftTrimMm: 100,
    rightTrimMm: 100,
    totalCars: 20,
    missingRolls: 0,
    overproducedRolls: 0,
    avgUtilizationPct: 95.5,
    patterns: [
      {
        id: 'P-1',
        lengthMm: 3000,
        repetitions: 10,
        stations: [
          { widthMm: 740, countPerRepetition: 2 },
          { widthMm: 900, countPerRepetition: 1 }
        ],
        usedWidthMm: 2380,
        spareWidthMm: 1920,
        ...(withAllocations
          ? {
              allocations: [
                { orderId: 'ord-1', quantity: 20 },
                { orderId: 'ord-3', quantity: 10 }
              ]
            }
          : {})
      },
      {
        id: 'P-2',
        lengthMm: 3000,
        repetitions: 5,
        stations: [
          { widthMm: 740, countPerRepetition: 2 },
          { widthMm: 900, countPerRepetition: 1 }
        ],
        usedWidthMm: 2380,
        spareWidthMm: 1920,
        ...(withAllocations
          ? {
              allocations: [
                { orderId: 'ord-2', quantity: 10 },
                { orderId: 'ord-3', quantity: 5 }
              ]
            }
          : {})
      }
    ],
    fulfillment: []
  };
}

describe('resolveWorkbenchHighlight', () => {
  it('固定左侧订单后不被其他订单或右侧块 hover 抢占', () => {
    const orders = makeOrders();
    const scheme = makeScheme(true);
    const res = resolveWorkbenchHighlight({
      is2D: false,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: 'ord-1',
      hoveredDemandKey: 'ord-3',
      pinnedStrip1D: null,
      hoveredStrip1D: { patternId: 'P-2', patternIndex: 2, widthMm: 900 }
    });

    expect(res.mode).toBe('DEMAND');
    expect(res.isPinned).toBe(true);
    expect(res.activeDemandKey).toBe('ord-1');
    expect(res.effectiveWidthMm1D).toBe(740);
    expect([...res.highlightedDemandKeys]).toEqual(['ord-1']);
    expect([...res.matchedPatternIds1D]).toEqual(['P-1']);
    expect(res.patternAllocQtyById1D.get('P-1')).toBe(20);
    expect(res.totalMatchedQty1D).toBe(20);
  });

  it('固定右侧刀组块后不被左侧订单或右侧其他块 hover 抢占', () => {
    const orders = makeOrders();
    const scheme = makeScheme(true);
    const res = resolveWorkbenchHighlight({
      is2D: false,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: null,
      hoveredDemandKey: 'ord-3',
      pinnedStrip1D: { patternId: 'P-2', patternIndex: 2, widthMm: 740 },
      hoveredStrip1D: { patternId: 'P-1', patternIndex: 1, widthMm: 900 }
    });

    expect(res.mode).toBe('STRIP_1D');
    expect(res.isPinned).toBe(true);
    expect(res.activeStrip1D).toEqual({ patternId: 'P-2', patternIndex: 2, widthMm: 740 });
    expect([...res.highlightedDemandKeys]).toEqual(['ord-2']);
  });

  it('含 allocations 时点击右侧块仅精准高亮该刀组实际分配到的同宽订单及卷数徽标', () => {
    const orders = makeOrders();
    const scheme = makeScheme(true);
    const res = resolveWorkbenchHighlight({
      is2D: false,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: null,
      hoveredDemandKey: null,
      pinnedStrip1D: { patternId: 'P-1', patternIndex: 1, widthMm: 740 },
      hoveredStrip1D: null
    });

    expect([...res.highlightedDemandKeys]).toEqual(['ord-1']);
    expect(res.demandBadgeByKey.get('ord-1')).toBe('组1 · 20卷');
    expect(res.demandBadgeByKey.has('ord-2')).toBe(false);
    expect(res.stripLinkedOrders1D).toEqual([
      { orderId: 'ord-1', name: 'A公司-740', widthMm: 740, quantity: 20 }
    ]);
    expect([...res.matchedPatternIds1D]).toEqual(['P-1', 'P-2']);
  });

  it('无 allocations 时降级按同幅宽关联左侧全部同宽订单', () => {
    const orders = makeOrders();
    const scheme = makeScheme(false);
    const res = resolveWorkbenchHighlight({
      is2D: false,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: null,
      hoveredDemandKey: null,
      pinnedStrip1D: { patternId: 'P-1', patternIndex: 1, widthMm: 740 },
      hoveredStrip1D: null
    });

    expect([...res.highlightedDemandKeys]).toEqual(['ord-1', 'ord-2']);
    expect(res.demandBadgeByKey.get('ord-1')).toBe('同宽 740mm');
    expect(res.demandBadgeByKey.get('ord-2')).toBe('同宽 740mm');
    expect(res.stripLinkedOrders1D.every((o) => o.quantity === null)).toBe(true);
  });

  it('未固定态下支持双向 hover 预览', () => {
    const orders = makeOrders();
    const scheme = makeScheme(true);
    const res = resolveWorkbenchHighlight({
      is2D: false,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: null,
      hoveredDemandKey: null,
      pinnedStrip1D: null,
      hoveredStrip1D: { patternId: 'P-1', patternIndex: 1, widthMm: 900 }
    });

    expect(res.mode).toBe('STRIP_1D');
    expect(res.isPinned).toBe(false);
    expect([...res.highlightedDemandKeys]).toEqual(['ord-3']);
    expect(res.demandBadgeByKey.get('ord-3')).toBe('组1 · 10卷');
  });

  it('切换到 2D 或换方案后失效的固定源自动退化为 NONE', () => {
    const orders = makeOrders();
    const scheme = makeScheme(true);
    const in2D = resolveWorkbenchHighlight({
      is2D: true,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: null,
      hoveredDemandKey: null,
      pinnedStrip1D: { patternId: 'P-1', patternIndex: 1, widthMm: 740 },
      hoveredStrip1D: null
    });
    expect(in2D.mode).toBe('NONE');
    expect(in2D.isPinned).toBe(false);

    const missingPattern = resolveWorkbenchHighlight({
      is2D: false,
      demandKeys: new Set(orders.map((o) => o.id)),
      slitOrders: orders,
      activeScheme1D: scheme,
      pinnedDemandKey: null,
      hoveredDemandKey: null,
      pinnedStrip1D: { patternId: 'P-999', patternIndex: 9, widthMm: 740 },
      hoveredStrip1D: null
    });
    expect(missingPattern.mode).toBe('NONE');
    expect(missingPattern.isPinned).toBe(false);
  });
});
