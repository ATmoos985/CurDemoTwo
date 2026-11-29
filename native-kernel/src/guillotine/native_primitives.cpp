#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>

namespace cutkernel::guillotine {

double computeEffectiveAreaFromCounts(const ProblemContext& ctx,
                                      int64_t itemArea,
                                      const std::vector<int>& placedCounts) {
    double base = static_cast<double>(itemArea);
    if (ctx.numKitGroups <= 0) {
        return base;
    }
    double matchedArea = 0.0;
    for (const auto& kg : ctx.kitGroups) {
        if (kg.itemIndices.empty() || kg.unitKitArea <= 0.0) continue;
        int minKits = std::numeric_limits<int>::max();
        for (int idx : kg.itemIndices) {
            int ratio = std::max(1, ctx.items[idx].kitRatio);
            minKits = std::min(minKits, placedCounts[idx] / ratio);
        }
        if (minKits > 0 && minKits < std::numeric_limits<int>::max()) {
            matchedArea += static_cast<double>(minKits) * kg.unitKitArea;
        }
    }
    return base + 0.5 * matchedArea;
}

double computeEffectiveAreaFromRem(const ProblemContext& ctx,
                                   int64_t itemArea,
                                   const std::vector<int>& remQty) {
    if (ctx.numKitGroups <= 0) {
        return static_cast<double>(itemArea);
    }
    std::vector<int> placed(ctx.numTypes, 0);
    for (int i = 0; i < ctx.numTypes; ++i) {
        placed[i] = std::max(0, ctx.items[i].qty - remQty[i]);
    }
    return computeEffectiveAreaFromCounts(ctx, itemArea, placed);
}

double computeEffectiveAreaFromActions(const ProblemContext& ctx,
                                       int64_t itemArea,
                                       const std::vector<PlacedAction>& actions) {
    if (ctx.numKitGroups <= 0) {
        return static_cast<double>(itemArea);
    }
    std::vector<int> placed(ctx.numTypes, 0);
    for (const auto& a : actions) {
        if (a.itemIdx >= 0 && a.itemIdx < ctx.numTypes) {
            placed[a.itemIdx] += std::max(1, a.repeatCount);
        }
    }
    return computeEffectiveAreaFromCounts(ctx, itemArea, placed);
}

double computeCommonEdgeGuideBonus(const ProblemContext& ctx,
                                   const NodeFront& prevFront,
                                   const PlacedAction& action) {
    if (ctx.req.commonEdgeBonus <= 0.0 || ctx.pieceGap > ctx.kerf) {
        return 0.0;
    }
    double wCe = std::min(10.0, ctx.req.commonEdgeBonus);
    double score = 0.0;
    if (action.depth == 3) {
        int64_t prevStackW = prevFront.u2Curr - prevFront.u2Prev;
        bool flushU = (action.pu == prevFront.u2Prev);
        bool exactStack = flushU && (action.du == prevStackW);
        double batchBonus = (action.repeatCount > 1)
            ? 0.35 * static_cast<double>(std::min(4, action.repeatCount - 1))
            : 0.0;
        if (exactStack) score = 1.0 + batchBonus;
        else if (flushU) score = 0.55 + batchBonus;
        else score = batchBonus;
    } else if (action.depth == 2) {
        int64_t prevPlateH = prevFront.v1Curr - prevFront.v1Prev;
        bool flushV = (action.pv == prevFront.v1Prev);
        bool exactPlate = flushV && (action.dv == prevPlateH);
        if (exactPlate) score = 0.90;
        else if (flushV) score = 0.45;
    } else if (action.pu == ctx.uTrimLo && action.pv > ctx.vTrimLo) {
        score = 0.30;
    }
    return wCe * 0.02 * score;
}

double computeKitGuideAdjustment(const ProblemContext& ctx,
                                 const std::vector<int>& remQty,
                                 int itemIdx,
                                 int repeatCount) {
    if (ctx.numKitGroups <= 0 || itemIdx < 0 || itemIdx >= ctx.numTypes) {
        return 0.0;
    }
    int kgIdx = ctx.items[itemIdx].kitGroupIdx;
    if (kgIdx < 0) {
        return 0.0;
    }
    const auto& kg = ctx.kitGroups[kgIdx];
    if (kg.itemIndices.size() <= 1) {
        return 0.0;
    }
    double minProg = std::numeric_limits<double>::infinity();
    double maxProg = -1.0;
    double myProg = 0.0;
    for (int idx : kg.itemIndices) {
        double ratio = static_cast<double>(std::max(1, ctx.items[idx].kitRatio));
        double p = static_cast<double>(std::max(0, ctx.items[idx].qty - remQty[idx])) / ratio;
        minProg = std::min(minProg, p);
        maxProg = std::max(maxProg, p);
        if (idx == itemIdx) myProg = p;
    }
    double myRatio = static_cast<double>(std::max(1, ctx.items[itemIdx].kitRatio));
    double nextProg = myProg + static_cast<double>(std::max(1, repeatCount)) / myRatio;
    if (myProg <= minProg + 1e-9) {
        double gap = std::min(3.0, std::max(0.0, maxProg - myProg));
        return -0.045 - 0.015 * gap;
    }
    double spreadAfter = nextProg - minProg;
    if (nextProg > maxProg + 1e-9 && spreadAfter > 1.0) {
        return 0.03 * std::min(3.0, spreadAfter - 1.0);
    }
    return 0.0;
}

bool checkAndApplyGroupPhase(const ProblemContext& ctx,
                             const SearchTreeArena& arena,
                             int32_t parentIdx,
                             int groupIdx,
                             bool rotated,
                             uint64_t& ioSetMask,
                             uint64_t& ioRotMask) {
    if (groupIdx < 0) return true;
    if (groupIdx < 64) {
        uint64_t bit = 1ULL << groupIdx;
        if (ioSetMask & bit) {
            return ((ioRotMask & bit) != 0) == rotated;
        }
        ioSetMask |= bit;
        if (rotated) ioRotMask |= bit;
        return true;
    }
    int32_t cur = parentIdx;
    while (cur > 0) {
        const auto& nd = arena.node(cur);
        if (nd.action.itemIdx >= 0 && ctx.items[nd.action.itemIdx].orientGroupIdx == groupIdx) {
            return nd.action.rotated == rotated;
        }
        cur = nd.parent;
    }
    return true;
}

void reportOutcomeProgress(const ProblemContext& ctx,
                           int32_t placedCount,
                           int64_t usedV,
                           int64_t itemArea) {
    if (!ctx.progress || placedCount <= 0) return;
    double usedMm = static_cast<double>(usedV) / static_cast<double>(UNITS_PER_MM);
    double totalArea = static_cast<double>(ctx.req.rollW) * static_cast<double>(ctx.req.rollH);
    double utilPct = (totalArea > 0.0) ? (static_cast<double>(itemArea) * 100.0 / totalArea) : 0.0;
    ctx.progress->reportIncumbent(placedCount, usedMm, utilPct);
}

void runKitBalancedGreedy(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    if (ctx.numKitGroups <= 0 || ctx.allOptions.empty() || ctx.timeUp()) return;

    std::vector<int> remQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) remQty[i] = ctx.items[i].qty;
    std::vector<int8_t> groupRot(ctx.numOrientGroups, -1);

    std::vector<GreedyPlate> plates;
    int64_t placedArea = 0;
    int32_t placedCount = 0;

    auto pickNextItem = [&]() -> int {
        int bestIdx = -1;
        double bestProg = std::numeric_limits<double>::infinity();
        int64_t bestArea = -1;
        for (int i = 0; i < ctx.numTypes; ++i) {
            if (remQty[i] <= 0) continue;
            double ratio = static_cast<double>(std::max(1, ctx.items[i].kitRatio));
            double prog = (ctx.items[i].kitGroupIdx >= 0)
                ? static_cast<double>(ctx.items[i].qty - remQty[i]) / ratio
                : 1e9;
            int64_t area = ctx.items[i].w * ctx.items[i].h;
            if (prog < bestProg - 1e-9 || (std::abs(prog - bestProg) <= 1e-9 && area > bestArea)) {
                bestProg = prog;
                bestArea = area;
                bestIdx = i;
            }
        }
        return bestIdx;
    };

    std::vector<int> singleOptList;
    while (!ctx.timeUp()) {
        int ti = pickNextItem();
        if (ti < 0) break;

        singleOptList.clear();
        for (int oi = 0; oi < static_cast<int>(ctx.allOptions.size()); ++oi) {
            if (ctx.allOptions[oi].itemIdx == ti) singleOptList.push_back(oi);
        }
        if (singleOptList.empty()) {
            remQty[ti] = 0;
            continue;
        }

        bool placed = false;
        PlacedAction act;
        int64_t area = 0;
        // 1. Existing stacks (depth 3)
        if (ctx.maxStages >= 3) {
            for (size_t pi = 0; pi < plates.size() && !placed; ++pi) {
                int64_t vMax = (pi + 1 < plates.size()) ? (plates[pi + 1].v1Prev - ctx.effSep) : ctx.vTrimHi;
                for (size_t si = 0; si < plates[pi].stacks.size() && !placed; ++si) {
                    auto& st = plates[pi].stacks[si];
                    int64_t uMax = (si + 1 < plates[pi].stacks.size())
                        ? (plates[pi].stacks[si + 1].u2Prev - ctx.effSep) : ctx.uTrimHi;
                    if (tryPlaceInPocket(ctx, st.u2Prev, uMax, st.v3Curr, vMax,
                                         (ctx.maxStages == 3), false, remQty, singleOptList, &groupRot, act, area)) {
                        act.depth = 3;
                        plates[pi].v1Curr = std::max(plates[pi].v1Curr, act.pv + act.dv);
                        st.u2Curr = std::max(st.u2Curr, act.pu + act.du);
                        st.v3Curr = act.pv + act.dv + ctx.effSep;
                        st.pieces.push_back(act);
                        placed = true;
                    }
                }
            }
        }
        // 2. New stack in existing plate (depth 2)
        if (!placed && ctx.maxStages >= 2) {
            for (size_t pi = 0; pi < plates.size() && !placed; ++pi) {
                if (plates[pi].stacks.empty()) continue;
                int64_t uStart = plates[pi].stacks.back().u2Curr + ctx.effSep;
                if (uStart >= ctx.uTrimHi) continue;
                int64_t vMax = (pi + 1 < plates.size()) ? (plates[pi + 1].v1Prev - ctx.effSep) : ctx.vTrimHi;
                int64_t pVHi = (ctx.maxStages == 2) ? plates[pi].v1Curr : vMax;
                if (tryPlaceInPocket(ctx, uStart, ctx.uTrimHi, plates[pi].v1Prev, pVHi,
                                     false, (ctx.maxStages == 2), remQty, singleOptList, &groupRot, act, area)) {
                    act.depth = 2;
                    plates[pi].v1Curr = std::max(plates[pi].v1Curr, act.pv + act.dv);
                    plates[pi].stacks.push_back({act.pu, act.pu + act.du, act.pv + act.dv + ctx.effSep, {act}});
                    placed = true;
                }
            }
        }
        // 3. New plate (depth 1)
        if (!placed) {
            int64_t vStart = plates.empty() ? ctx.vTrimLo : (plates.back().v1Curr + ctx.effSep);
            if (vStart < ctx.vTrimHi && tryPlaceInPocket(ctx, ctx.uTrimLo, ctx.uTrimHi, vStart, ctx.vTrimHi,
                                                         (ctx.maxStages == 1), false, remQty, singleOptList, &groupRot, act, area)) {
                act.depth = 1;
                GreedyPlate gp;
                gp.v1Prev = vStart;
                gp.v1Curr = act.pv + act.dv;
                gp.stacks.push_back({act.pu, act.pu + act.du, act.pv + act.dv + ctx.effSep, {act}});
                plates.push_back(std::move(gp));
                placed = true;
            }
        }
        if (!placed) {
            remQty[ti] = 0; // cannot fit remaining of this type
        } else {
            placedArea += area;
            ++placedCount;
        }
    }

    if (placedCount == 0) return;
    std::vector<PlacedAction> actions;
    emitPlatesToActions(plates, placedCount, actions);
    int64_t usedV = computeUsedV(ctx, actions);
    double effArea = computeEffectiveAreaFromActions(ctx, placedArea, actions);
    if (isBetterState(placedArea, effArea, 0, usedV, placedCount, bestOutcome)) {
        bestOutcome.hasSolution = true;
        bestOutcome.bestArea = placedArea;
        bestOutcome.bestEffectiveArea = effArea;
        bestOutcome.bestSoftHits = 0;
        bestOutcome.bestUsedV = usedV;
        bestOutcome.bestPlacedCount = placedCount;
        bestOutcome.bestActions = std::move(actions);
        reportOutcomeProgress(ctx, placedCount, usedV, placedArea);
    }
}

} // namespace cutkernel::guillotine
