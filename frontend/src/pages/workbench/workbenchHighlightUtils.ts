import type { SlittingOrderLine, SlittingSchemeRun } from '../../store/studioTypes';

export interface StripHighlightTarget1D {
  patternId: string;
  patternIndex: number;
  widthMm: number;
}

export interface LinkedOrderSummary1D {
  orderId: string;
  name: string;
  widthMm: number;
  quantity: number | null;
}

export interface WorkbenchHighlightProjection {
  mode: 'NONE' | 'DEMAND' | 'STRIP_1D';
  isPinned: boolean;
  activeDemandKey: string | null;
  activeStrip1D: StripHighlightTarget1D | null;
  highlightedDemandKeys: Set<string>;
  demandBadgeByKey: Map<string, string>;
  effectiveWidthMm1D: number | null;
  matchedPatternIds1D: Set<string>;
  patternAllocQtyById1D: Map<string, number>;
  totalMatchedQty1D: number | null;
  stripLinkedOrders1D: LinkedOrderSummary1D[];
}

export interface ResolveWorkbenchHighlightParams {
  is2D: boolean;
  demandKeys: Set<string>;
  slitOrders: SlittingOrderLine[];
  activeScheme1D: SlittingSchemeRun | null;
  pinnedDemandKey: string | null;
  hoveredDemandKey: string | null;
  pinnedStrip1D: StripHighlightTarget1D | null;
  hoveredStrip1D: StripHighlightTarget1D | null;
}

function resolveValidStrip1D(
  target: StripHighlightTarget1D | null,
  is2D: boolean,
  activeScheme1D: SlittingSchemeRun | null
): { target: StripHighlightTarget1D; patternIndex: number } | null {
  if (!target || is2D || !activeScheme1D || activeScheme1D.state !== 'SUCCEEDED') {
    return null;
  }
  const roundedW = Math.round(target.widthMm);
  const idx = activeScheme1D.patterns.findIndex((p) => p.id === target.patternId);
  if (idx < 0) return null;
  const pattern = activeScheme1D.patterns[idx];
  const hasWidth = pattern.stations.some((st) => Math.round(st.widthMm) === roundedW);
  if (!hasWidth) return null;
  return {
    target: {
      patternId: pattern.id,
      patternIndex: idx + 1,
      widthMm: roundedW
    },
    patternIndex: idx
  };
}

export function resolveWorkbenchHighlight({
  is2D,
  demandKeys,
  slitOrders,
  activeScheme1D,
  pinnedDemandKey,
  hoveredDemandKey,
  pinnedStrip1D,
  hoveredStrip1D
}: ResolveWorkbenchHighlightParams): WorkbenchHighlightProjection {
  const validPinnedDemand = pinnedDemandKey && demandKeys.has(pinnedDemandKey) ? pinnedDemandKey : null;
  const validPinnedStrip = resolveValidStrip1D(pinnedStrip1D, is2D, activeScheme1D);

  let mode: 'NONE' | 'DEMAND' | 'STRIP_1D' = 'NONE';
  let isPinned = false;
  let activeDemandKey: string | null = null;
  let activeStripResolved: { target: StripHighlightTarget1D; patternIndex: number } | null = null;

  if (validPinnedDemand) {
    mode = 'DEMAND';
    isPinned = true;
    activeDemandKey = validPinnedDemand;
  } else if (validPinnedStrip) {
    mode = 'STRIP_1D';
    isPinned = true;
    activeStripResolved = validPinnedStrip;
  } else {
    const validHoveredDemand =
      hoveredDemandKey && demandKeys.has(hoveredDemandKey) ? hoveredDemandKey : null;
    const validHoveredStrip = resolveValidStrip1D(hoveredStrip1D, is2D, activeScheme1D);
    if (validHoveredDemand) {
      mode = 'DEMAND';
      activeDemandKey = validHoveredDemand;
    } else if (validHoveredStrip) {
      mode = 'STRIP_1D';
      activeStripResolved = validHoveredStrip;
    }
  }

  const highlightedDemandKeys = new Set<string>();
  const demandBadgeByKey = new Map<string, string>();
  const matchedPatternIds1D = new Set<string>();
  const patternAllocQtyById1D = new Map<string, number>();
  const stripLinkedOrders1D: LinkedOrderSummary1D[] = [];
  let effectiveWidthMm1D: number | null = null;
  let totalMatchedQty1D: number | null = null;

  if (mode === 'DEMAND' && activeDemandKey) {
    highlightedDemandKeys.add(activeDemandKey);
    if (!is2D && activeScheme1D && activeScheme1D.state === 'SUCCEEDED') {
      const order = slitOrders.find((o) => String(o.id) === activeDemandKey) || null;
      effectiveWidthMm1D = order ? Math.round(order.widthMm) : null;
      let allocSum = 0;
      let hasAnyAlloc = false;
      let usedFallback = false;

      for (const p of activeScheme1D.patterns) {
        const hasAlloc = Boolean(p.allocations && p.allocations.length > 0);
        if (hasAlloc) {
          hasAnyAlloc = true;
          const matchedAlloc = p.allocations!.find(
            (a) => String(a.orderId) === activeDemandKey && a.quantity > 0
          );
          if (matchedAlloc) {
            matchedPatternIds1D.add(p.id);
            patternAllocQtyById1D.set(p.id, matchedAlloc.quantity);
            allocSum += matchedAlloc.quantity;
          }
        } else if (
          effectiveWidthMm1D != null &&
          p.stations.some((st) => Math.round(st.widthMm) === effectiveWidthMm1D)
        ) {
          matchedPatternIds1D.add(p.id);
          usedFallback = true;
        }
      }

      totalMatchedQty1D = hasAnyAlloc && !usedFallback ? allocSum : null;
    }
  } else if (mode === 'STRIP_1D' && activeStripResolved && activeScheme1D) {
    const { target, patternIndex } = activeStripResolved;
    const sourcePattern = activeScheme1D.patterns[patternIndex];
    const widthMm = target.widthMm;
    effectiveWidthMm1D = widthMm;

    const orderById = new Map(slitOrders.map((o) => [String(o.id), o]));
    const hasAlloc = Boolean(sourcePattern.allocations && sourcePattern.allocations.length > 0);

    if (hasAlloc) {
      for (const alloc of sourcePattern.allocations!) {
        if (alloc.quantity <= 0) continue;
        const oid = String(alloc.orderId);
        const ord = orderById.get(oid);
        if (!ord || Math.round(ord.widthMm) !== widthMm) continue;
        highlightedDemandKeys.add(oid);
        demandBadgeByKey.set(oid, `组${target.patternIndex} · ${alloc.quantity}卷`);
        stripLinkedOrders1D.push({
          orderId: oid,
          name: ord.name,
          widthMm: ord.widthMm,
          quantity: alloc.quantity
        });
      }
      stripLinkedOrders1D.sort((a, b) => (b.quantity ?? 0) - (a.quantity ?? 0));
    } else {
      for (const ord of slitOrders) {
        if (Math.round(ord.widthMm) !== widthMm) continue;
        const oid = String(ord.id);
        highlightedDemandKeys.add(oid);
        demandBadgeByKey.set(oid, `同宽 ${widthMm}mm`);
        stripLinkedOrders1D.push({
          orderId: oid,
          name: ord.name,
          widthMm: ord.widthMm,
          quantity: null
        });
      }
    }

    for (const p of activeScheme1D.patterns) {
      if (p.stations.some((st) => Math.round(st.widthMm) === widthMm)) {
        matchedPatternIds1D.add(p.id);
      }
    }
  }

  return {
    mode,
    isPinned,
    activeDemandKey,
    activeStrip1D: activeStripResolved ? activeStripResolved.target : null,
    highlightedDemandKeys,
    demandBadgeByKey,
    effectiveWidthMm1D,
    matchedPatternIds1D,
    patternAllocQtyById1D,
    totalMatchedQty1D,
    stripLinkedOrders1D
  };
}
