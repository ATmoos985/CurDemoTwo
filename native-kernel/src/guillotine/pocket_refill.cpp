#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <limits>
#include <vector>

namespace cutkernel::guillotine {

void refillResidualPockets(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    if (!bestOutcome.hasSolution || bestOutcome.bestActions.empty()) return;
    if (bestOutcome.bestArea >= ctx.totalDemandArea) return;

    std::vector<int> remQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) remQty[i] = ctx.items[i].qty;
    std::vector<int8_t> groupRot(ctx.numOrientGroups, -1);

    std::vector<GreedyPlate> plates;
    int64_t placedArea = 0;
    int32_t placedCount = 0;
    for (const auto& a : bestOutcome.bestActions) {
        if (a.itemIdx < 0 || a.itemIdx >= ctx.numTypes || remQty[a.itemIdx] <= 0) continue;
        remQty[a.itemIdx]--;
        placedArea += a.du * a.dv;
        placedCount++;
        int og = ctx.items[a.itemIdx].orientGroupIdx;
        if (og >= 0 && groupRot[og] < 0) {
            groupRot[og] = a.rotated ? 1 : 0;
        }
        if (a.depth == 1 || plates.empty()) {
            GreedyPlate pl;
            pl.v1Prev = plates.empty() ? ctx.vTrimLo : (plates.back().v1Curr + ctx.effSep);
            pl.v1Curr = a.pv + a.dv;
            GreedyStack st{a.pu, a.pu + a.du, a.pv + a.dv + ctx.effSep, {a}};
            pl.stacks.push_back(std::move(st));
            plates.push_back(std::move(pl));
        } else if (a.depth == 2) {
            auto& pl = plates.back();
            pl.v1Curr = std::max(pl.v1Curr, a.pv + a.dv);
            GreedyStack st{a.pu, a.pu + a.du, a.pv + a.dv + ctx.effSep, {a}};
            pl.stacks.push_back(std::move(st));
        } else {
            auto& pl = plates.back();
            auto& st = pl.stacks.back();
            pl.v1Curr = std::max(pl.v1Curr, a.pv + a.dv);
            st.u2Curr = std::max(st.u2Curr, a.pu + a.du);
            st.v3Curr = std::max(st.v3Curr, a.pv + a.dv + ctx.effSep);
            st.pieces.push_back(a);
        }
    }

    bool anyRem = false;
    for (int q : remQty) if (q > 0) { anyRem = true; break; }
    if (!anyRem) return;

    if (ctx.maxStages >= 3) {
        for (size_t pi = 0; pi < plates.size(); ++pi) {
            int64_t minPv = std::numeric_limits<int64_t>::max();
            for (const auto& st : plates[pi].stacks) {
                for (const auto& p : st.pieces) minPv = std::min(minPv, p.pv);
            }
            if (minPv < std::numeric_limits<int64_t>::max() && minPv > plates[pi].v1Prev) {
                plates[pi].v1Prev = minPv;
            }
        }
    }

    std::vector<int> sortedOpts = ctx.optByAreaDesc;
    if (ctx.numKitGroups > 0) {
        std::sort(sortedOpts.begin(), sortedOpts.end(), [&](int ia, int ib) {
            const auto& oa = ctx.allOptions[ia];
            const auto& ob = ctx.allOptions[ib];
            const auto& a = ctx.items[oa.itemIdx];
            const auto& b = ctx.items[ob.itemIdx];
            double pa = (a.kitGroupIdx >= 0) ? static_cast<double>(a.qty - remQty[oa.itemIdx]) / std::max(1, a.kitRatio) : 1e9;
            double pb = (b.kitGroupIdx >= 0) ? static_cast<double>(b.qty - remQty[ob.itemIdx]) / std::max(1, b.kitRatio) : 1e9;
            if (std::abs(pa - pb) > 1e-9) return pa < pb;
            return oa.area > ob.area;
        });
    }

    bool changed = false;
    auto fillStackV = [&](GreedyPlate& pl, GreedyStack& st, int64_t vCap) {
        if (ctx.maxStages < 3) return;
        while (st.v3Curr < vCap) {
            PlacedAction act;
            int64_t area = 0;
            if (!tryPlaceInPocket(ctx, st.u2Prev, st.u2Curr, st.v3Curr, vCap,
                                  (ctx.maxStages == 3), false, remQty, sortedOpts, &groupRot, act, area)) {
                break;
            }
            act.depth = 3;
            st.v3Curr = act.pv + act.dv + ctx.effSep;
            pl.v1Curr = std::max(pl.v1Curr, act.pv + act.dv);
            st.pieces.push_back(act);
            placedArea += area;
            placedCount++;
            changed = true;
        }
    };

    for (size_t pi = 0; pi < plates.size() && !ctx.timeUp(); ++pi) {
        int64_t vMax = (pi + 1 < plates.size()) ? (plates[pi + 1].v1Prev - ctx.effSep) : ctx.vTrimHi;
        for (size_t si = 0; si < plates[pi].stacks.size() && !ctx.timeUp(); ++si) {
            fillStackV(plates[pi], plates[pi].stacks[si], vMax);
        }
    }

    if (ctx.maxStages >= 2) {
        for (size_t pi = 0; pi < plates.size() && !ctx.timeUp(); ++pi) {
            int64_t vMax = (pi + 1 < plates.size()) ? (plates[pi + 1].v1Prev - ctx.effSep) : ctx.vTrimHi;
            while (!plates[pi].stacks.empty() && !ctx.timeUp()) {
                int64_t uStart = plates[pi].stacks.back().u2Curr + ctx.effSep;
                if (uStart >= ctx.uTrimHi) break;
                int64_t pVHi = (ctx.maxStages == 2) ? plates[pi].v1Curr : vMax;
                PlacedAction act;
                int64_t area = 0;
                if (!tryPlaceInPocket(ctx, uStart, ctx.uTrimHi, plates[pi].v1Prev, pVHi,
                                      false, (ctx.maxStages == 2), remQty, sortedOpts, &groupRot, act, area)) {
                    break;
                }
                act.depth = 2;
                GreedyStack st{act.pu, act.pu + act.du, act.pv + act.dv + ctx.effSep, {act}};
                plates[pi].v1Curr = std::max(plates[pi].v1Curr, act.pv + act.dv);
                placedArea += area;
                placedCount++;
                changed = true;
                fillStackV(plates[pi], st, vMax);
                plates[pi].stacks.push_back(std::move(st));
            }
        }
    }

    std::vector<GreedyPlate> newPlates;
    newPlates.reserve(plates.size() + 4);
    int64_t cursorV = ctx.vTrimLo;
    auto fillGapWithPlates = [&](int64_t gapLo, int64_t gapHi) {
        int64_t curV = gapLo;
        while (curV < gapHi) {
            PlacedAction act;
            int64_t area = 0;
            if (!tryPlaceInPocket(ctx, ctx.uTrimLo, ctx.uTrimHi, curV, gapHi,
                                  (ctx.maxStages == 1), false, remQty, sortedOpts, &groupRot, act, area)) {
                break;
            }
            act.depth = 1;
            GreedyPlate gp;
            gp.v1Prev = act.pv;
            gp.v1Curr = act.pv + act.dv;
            GreedyStack st{act.pu, act.pu + act.du, act.pv + act.dv + ctx.effSep, {act}};
            placedArea += area;
            placedCount++;
            changed = true;
            fillStackV(gp, st, gapHi);
            gp.stacks.push_back(std::move(st));
            if (ctx.maxStages >= 2) {
                while (gp.stacks.back().u2Curr + ctx.effSep < ctx.uTrimHi) {
                    int64_t uStart = gp.stacks.back().u2Curr + ctx.effSep;
                    int64_t pVHi = (ctx.maxStages == 2) ? gp.v1Curr : gapHi;
                    PlacedAction act2;
                    int64_t area2 = 0;
                    if (!tryPlaceInPocket(ctx, uStart, ctx.uTrimHi, gp.v1Prev, pVHi,
                                          false, (ctx.maxStages == 2), remQty, sortedOpts, &groupRot, act2, area2)) {
                        break;
                    }
                    act2.depth = 2;
                    GreedyStack st2{act2.pu, act2.pu + act2.du, act2.pv + act2.dv + ctx.effSep, {act2}};
                    gp.v1Curr = std::max(gp.v1Curr, act2.pv + act2.dv);
                    placedArea += area2;
                    placedCount++;
                    fillStackV(gp, st2, gapHi);
                    gp.stacks.push_back(std::move(st2));
                }
            }
            curV = gp.v1Curr + ctx.effSep;
            newPlates.push_back(std::move(gp));
        }
    };

    for (auto& pl : plates) {
        if (!ctx.timeUp() && pl.v1Prev - cursorV > 0) {
            fillGapWithPlates(cursorV, pl.v1Prev - ctx.effSep);
        }
        cursorV = std::max(cursorV, pl.v1Curr + ctx.effSep);
        newPlates.push_back(std::move(pl));
    }
    if (!ctx.timeUp() && cursorV < ctx.vTrimHi) {
        fillGapWithPlates(cursorV, ctx.vTrimHi);
    }

    if (!changed) return;

    std::vector<PlacedAction> actions;
    emitPlatesToActions(newPlates, placedCount, actions);
    int64_t usedV = computeUsedV(ctx, actions);
    double effArea = computeEffectiveAreaFromActions(ctx, placedArea, actions);
    if (isBetterState(placedArea, effArea, bestOutcome.bestSoftHits, usedV, placedCount, bestOutcome)) {
        bestOutcome.bestArea = placedArea;
        bestOutcome.bestEffectiveArea = effArea;
        bestOutcome.bestUsedV = usedV;
        bestOutcome.bestPlacedCount = placedCount;
        bestOutcome.bestActions = std::move(actions);
        reportOutcomeProgress(ctx, placedCount, usedV, placedArea);
    }
}

} // namespace cutkernel::guillotine
