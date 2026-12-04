#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>

namespace cutkernel::guillotine {

void emitPlatesToActions(const std::vector<GreedyPlate>& plates, int32_t expectedCount, std::vector<PlacedAction>& out) {
    out.clear();
    out.reserve(expectedCount);
    for (const auto& pl : plates) {
        for (size_t si = 0; si < pl.stacks.size(); ++si) {
            const auto& st = pl.stacks[si];
            for (size_t pi = 0; pi < st.pieces.size(); ++pi) {
                PlacedAction a = st.pieces[pi];
                a.depth = (si == 0 && pi == 0) ? 1 : (pi == 0 ? 2 : 3);
                a.repeatCount = 1;
                out.push_back(a);
            }
        }
    }
}

namespace {

enum class GreedySort {
    AREA_DESC,
    DV_DESC,
    DU_DESC,
    PERIMETER_DESC,
    MAX_SIDE_DESC,
    RATIO_EXTREME_DESC
};

void collectItemOrients(const ProblemContext& ctx, const OrientationOption& primaryOpt,
                        std::vector<OrientationOption>& orients) {
    orients.clear();
    orients.push_back(primaryOpt);
    const auto& item = ctx.items[primaryOpt.itemIdx];
    if (item.allowRotation && (item.w != item.h || item.orientGroupIdx >= 0)) {
        for (const auto& alt : ctx.allOptions) {
            if (alt.itemIdx == primaryOpt.itemIdx && alt.rotated != primaryOpt.rotated) {
                orients.push_back(alt);
                break;
            }
        }
    }
}

void runSingleGreedyHeuristicCore(const ProblemContext& ctx,
                                  GreedySort sortMode,
                                  bool preferTightFit,
                                  const std::vector<int64_t>& plateVCaps,
                                  int forcedGroupRot,
                                  SearchOutcome& bestOutcome) {
    if (ctx.allOptions.empty()) return;

    std::vector<int> sortedOpts(ctx.allOptions.size());
    std::iota(sortedOpts.begin(), sortedOpts.end(), 0);
    std::sort(sortedOpts.begin(), sortedOpts.end(), [&](int ia, int ib) {
        const auto& a = ctx.allOptions[ia];
        const auto& b = ctx.allOptions[ib];
        int64_t ka = 0, kb = 0;
        switch (sortMode) {
            case GreedySort::AREA_DESC: ka = a.area; kb = b.area; break;
            case GreedySort::DV_DESC: ka = a.dv * 100000LL + a.du; kb = b.dv * 100000LL + b.du; break;
            case GreedySort::DU_DESC: ka = a.du * 100000LL + a.dv; kb = b.du * 100000LL + b.dv; break;
            case GreedySort::PERIMETER_DESC: ka = a.du + a.dv; kb = b.du + b.dv; break;
            case GreedySort::MAX_SIDE_DESC: ka = std::max(a.du, a.dv); kb = std::max(b.du, b.dv); break;
            case GreedySort::RATIO_EXTREME_DESC:
                ka = std::max(a.du, a.dv) * 1000LL / std::max<int64_t>(1, std::min(a.du, a.dv));
                kb = std::max(b.du, b.dv) * 1000LL / std::max<int64_t>(1, std::min(b.du, b.dv));
                break;
        }
        if (ka != kb) return ka > kb;
        return a.area > b.area;
    });

    std::vector<int> remQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) remQty[i] = ctx.items[i].qty;
    std::vector<int8_t> groupRot(ctx.numOrientGroups, -1);
    if (forcedGroupRot == 0 || forcedGroupRot == 1) {
        for (int g = 0; g < ctx.numOrientGroups; ++g) {
            int mask = ctx.orientGroupAllowedMask[g];
            if (mask & (1 << forcedGroupRot)) groupRot[g] = static_cast<int8_t>(forcedGroupRot);
            else if (mask == 1) groupRot[g] = 0;
            else if (mask == 2) groupRot[g] = 1;
        }
    }

    const bool useCommonEdge = (ctx.req.commonEdgeBonus > 0.0 && ctx.pieceGap <= ctx.kerf);
    const double wCe = useCommonEdge ? std::min(10.0, ctx.req.commonEdgeBonus) : 0.0;

    std::vector<GreedyPlate> plates;
    std::vector<OrientationOption> orients;
    int64_t placedArea = 0;
    int32_t softHits = 0;
    int32_t placedCount = 0;

    for (int oi : sortedOpts) {
        if (ctx.timeUp()) break;
        const auto& primaryOpt = ctx.allOptions[oi];
        if (remQty[primaryOpt.itemIdx] <= 0) continue;

        while (remQty[primaryOpt.itemIdx] > 0) {
            if (ctx.timeUp()) break;
            const auto& item = ctx.items[primaryOpt.itemIdx];
            collectItemOrients(ctx, primaryOpt, orients);

            bool found = false;
            bool bestIsSoft = false;
            int bestType = -1;
            int bestPlateIdx = -1;
            int bestStackIdx = -1;
            int64_t bestU = 0, bestV = 0;
            OrientationOption bestOpt = primaryOpt;
            int64_t bestPenalty = std::numeric_limits<int64_t>::max();

            for (int pass = 0; pass < (item.hasSoftDefects ? 2 : 1) && !found; ++pass) {
                bool avoidAll = (pass == 0);
                for (const auto& opt : orients) {
                    if (item.orientGroupIdx >= 0 && groupRot[item.orientGroupIdx] != -1
                        && groupRot[item.orientGroupIdx] != (opt.rotated ? 1 : 0)) {
                        continue;
                    }
                    // 1. Existing stack (Depth 3)
                    if (ctx.maxStages >= 3) {
                        for (int pi = 0; pi < static_cast<int>(plates.size()); ++pi) {
                            const auto& pl = plates[pi];
                            int64_t vMaxAllowed = (pi + 1 < static_cast<int>(plates.size()))
                                ? (plates[pi + 1].v1Prev - ctx.effSep)
                                : ctx.vTrimHi;
                            if (pi < static_cast<int>(plateVCaps.size())) {
                                vMaxAllowed = std::min(vMaxAllowed, plateVCaps[pi]);
                            }
                            for (int si = 0; si < static_cast<int>(pl.stacks.size()); ++si) {
                                const auto& st = pl.stacks[si];
                                if (st.v3Curr + opt.dv > vMaxAllowed) continue;
                                int64_t uMaxAllowed = (si + 1 < static_cast<int>(pl.stacks.size()))
                                    ? (pl.stacks[si + 1].u2Prev - ctx.effSep)
                                    : ctx.uTrimHi;
                                if (ctx.maxStages == 3 && opt.du != (st.u2Curr - st.u2Prev)) continue;
                                if (st.u2Prev + opt.du > uMaxAllowed) continue;

                                int64_t pu = 0, pv = 0;
                                if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv,
                                                        st.u2Prev, uMaxAllowed, st.v3Curr, vMaxAllowed,
                                                        avoidAll, pu, pv)) {
                                    continue;
                                }
                                if (ctx.maxStages == 3 && (pu != st.u2Prev || pu + opt.du != st.u2Curr)) continue;
                                int64_t expandV = std::max<int64_t>(0, (pv + opt.dv) - pl.v1Curr);
                                int64_t expandU = std::max<int64_t>(0, (pu + opt.du) - st.u2Curr);
                                int64_t slackU = std::abs((st.u2Curr - st.u2Prev) - opt.du);
                                int64_t patJumpPen = (item.hasPattern() && expandV > 0 && pv > pl.v1Prev)
                                    ? (expandV * ctx.U * 8) : 0;
                                int64_t ceDisc = 0;
                                if (useCommonEdge && pu == st.u2Prev && opt.du == (st.u2Curr - st.u2Prev)) {
                                    ceDisc = static_cast<int64_t>(std::llround(wCe * static_cast<double>(opt.du) * 80.0));
                                }
                                int64_t pen = expandV * ctx.U + expandU * (pl.v1Curr - pl.v1Prev)
                                            + patJumpPen + (preferTightFit ? slackU * 10 : 0) + pi - ceDisc;
                                if (pen < bestPenalty) {
                                    bestPenalty = pen; found = true; bestIsSoft = !avoidAll; bestType = 0;
                                    bestPlateIdx = pi; bestStackIdx = si; bestU = pu; bestV = pv; bestOpt = opt;
                                }
                            }
                        }
                    }

                    // 2. New stack in existing plate (Depth 2)
                    if (ctx.maxStages >= 2) {
                        for (int pi = 0; pi < static_cast<int>(plates.size()); ++pi) {
                            const auto& pl = plates[pi];
                            if (pl.stacks.empty()) continue;
                            int64_t uStart = pl.stacks.back().u2Curr + ctx.effSep;
                            if (uStart + opt.du > ctx.uTrimHi) continue;
                            int64_t vMaxAllowed = (pi + 1 < static_cast<int>(plates.size()))
                                ? (plates[pi + 1].v1Prev - ctx.effSep)
                                : ctx.vTrimHi;
                            if (pi < static_cast<int>(plateVCaps.size())) {
                                vMaxAllowed = std::min(vMaxAllowed, plateVCaps[pi]);
                            }
                            if (pl.v1Prev + opt.dv > vMaxAllowed) continue;
                            if (ctx.maxStages == 2 && opt.dv != (pl.v1Curr - pl.v1Prev)) continue;

                            int64_t pu = 0, pv = 0;
                            if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv,
                                                    uStart, ctx.uTrimHi, pl.v1Prev, vMaxAllowed,
                                                    avoidAll, pu, pv)) {
                                continue;
                            }
                            if (ctx.maxStages == 2 && (pv != pl.v1Prev || pv + opt.dv != pl.v1Curr)) continue;
                            int64_t expandV = std::max<int64_t>(0, (pv + opt.dv) - pl.v1Curr);
                            int64_t slackV = std::abs((pl.v1Curr - pl.v1Prev) - opt.dv);
                            int64_t ceDisc = 0;
                            if (useCommonEdge && pv == pl.v1Prev && opt.dv == (pl.v1Curr - pl.v1Prev)) {
                                ceDisc = static_cast<int64_t>(std::llround(wCe * static_cast<double>(opt.dv) * 80.0));
                            }
                            int64_t pen = expandV * ctx.U + slackV * opt.du
                                        + (preferTightFit ? slackV * 20 : 0) + 1000000LL + pi - ceDisc;
                            if (pen < bestPenalty) {
                                bestPenalty = pen; found = true; bestIsSoft = !avoidAll; bestType = 1;
                                bestPlateIdx = pi; bestU = pu; bestV = pv; bestOpt = opt;
                            }
                        }
                    }

                    // 3. New plate (Depth 1)
                    int64_t vStart = plates.empty() ? ctx.vTrimLo : (plates.back().v1Curr + ctx.effSep);
                    int newPi = static_cast<int>(plates.size());
                    int64_t vLimit = (newPi < static_cast<int>(plateVCaps.size()))
                        ? std::min(ctx.vTrimHi, plateVCaps[newPi])
                        : ctx.vTrimHi;
                    if (vStart + opt.dv <= vLimit && opt.du <= (ctx.uTrimHi - ctx.uTrimLo)) {
                        if (!(ctx.maxStages == 1 && opt.du != (ctx.uTrimHi - ctx.uTrimLo))) {
                            int64_t pu = 0, pv = 0;
                            if (findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv,
                                                   ctx.uTrimLo, ctx.uTrimHi, vStart, vLimit, avoidAll, pu, pv)) {
                                bool stageOk = !(ctx.maxStages == 2 && pv != vStart)
                                            && !(ctx.maxStages == 1 && pu != ctx.uTrimLo);
                                if (stageOk) {
                                    int64_t wasteLine = (pv + opt.dv - vStart) * ctx.U - opt.area;
                                    int64_t pen = wasteLine + 10000000000LL + (pv - vStart) * ctx.U;
                                    if (pen < bestPenalty) {
                                        bestPenalty = pen; found = true; bestIsSoft = !avoidAll; bestType = 2;
                                        bestU = pu; bestV = pv; bestOpt = opt;
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!found) break;

            remQty[bestOpt.itemIdx]--;
            placedArea += bestOpt.area;
            placedCount++;
            if (bestIsSoft) softHits++;
            if (item.orientGroupIdx >= 0 && groupRot[item.orientGroupIdx] < 0) {
                groupRot[item.orientGroupIdx] = bestOpt.rotated ? 1 : 0;
            }

            if (bestType == 0) {
                auto& pl = plates[bestPlateIdx];
                auto& st = pl.stacks[bestStackIdx];
                pl.v1Curr = std::max(pl.v1Curr, bestV + bestOpt.dv);
                st.u2Curr = std::max(st.u2Curr, bestU + bestOpt.du);
                st.v3Curr = bestV + bestOpt.dv + ctx.effSep;
                st.pieces.push_back({bestOpt.itemIdx, bestOpt.rotated, 3, bestIsSoft, 1, bestU, bestV, bestOpt.du, bestOpt.dv});
            } else if (bestType == 1) {
                auto& pl = plates[bestPlateIdx];
                pl.v1Curr = std::max(pl.v1Curr, bestV + bestOpt.dv);
                GreedyStack st;
                st.u2Prev = bestU;
                st.u2Curr = bestU + bestOpt.du;
                st.v3Curr = bestV + bestOpt.dv + ctx.effSep;
                st.pieces.push_back({bestOpt.itemIdx, bestOpt.rotated, 2, bestIsSoft, 1, bestU, bestV, bestOpt.du, bestOpt.dv});
                pl.stacks.push_back(std::move(st));
            } else {
                GreedyPlate pl;
                pl.v1Prev = plates.empty() ? ctx.vTrimLo : (plates.back().v1Curr + ctx.effSep);
                pl.v1Curr = bestV + bestOpt.dv;
                GreedyStack st;
                st.u2Prev = bestU;
                st.u2Curr = bestU + bestOpt.du;
                st.v3Curr = bestV + bestOpt.dv + ctx.effSep;
                st.pieces.push_back({bestOpt.itemIdx, bestOpt.rotated, 1, bestIsSoft, 1, bestU, bestV, bestOpt.du, bestOpt.dv});
                pl.stacks.push_back(std::move(st));
                plates.push_back(std::move(pl));
            }
        }
    }

    if (placedCount == 0) return;

    std::vector<PlacedAction> actions;
    emitPlatesToActions(plates, placedCount, actions);

    int64_t usedV = computeUsedV(ctx, actions);
    double effArea = computeEffectiveAreaFromActions(ctx, placedArea, actions);
    if (isBetterState(placedArea, effArea, softHits, usedV, placedCount, bestOutcome)) {
        bestOutcome.hasSolution = true;
        bestOutcome.bestArea = placedArea;
        bestOutcome.bestEffectiveArea = effArea;
        bestOutcome.bestSoftHits = softHits;
        bestOutcome.bestUsedV = usedV;
        bestOutcome.bestPlacedCount = placedCount;
        bestOutcome.bestActions = std::move(actions);
        reportOutcomeProgress(ctx, placedCount, usedV, placedArea);
    }
}

void runMultiBandGreedy(const ProblemContext& ctx,
                        const std::vector<int64_t>& bandUpperBounds,
                        const std::vector<int>& sortedOpts,
                        SearchOutcome& bestOutcome) {
    std::vector<int> remQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) remQty[i] = ctx.items[i].qty;
    std::vector<int8_t> groupRot(ctx.numOrientGroups, -1);
    std::vector<GreedyPlate> plates;
    int64_t placedArea = 0;
    int32_t placedCount = 0;
    int64_t vStart = ctx.vTrimLo;

    for (size_t bi = 0; bi < bandUpperBounds.size() && vStart < ctx.vTrimHi; ++bi) {
        int64_t vEnd = std::min(ctx.vTrimHi, bandUpperBounds[bi]);
        if (vEnd <= vStart) continue;
        GreedyPlate pl;
        pl.v1Prev = vStart;
        pl.v1Curr = vStart;
        int64_t uCursor = ctx.uTrimLo;

        while (uCursor < ctx.uTrimHi) {
            PlacedAction act;
            int64_t addA = 0;
            if (!tryPlaceInPocket(ctx, uCursor, ctx.uTrimHi, vStart, vEnd,
                                  (ctx.maxStages == 1), false, remQty, sortedOpts, &groupRot, act, addA)) {
                break;
            }
            act.depth = 2;
            placedArea += addA;
            placedCount++;
            pl.v1Curr = std::max(pl.v1Curr, act.pv + act.dv);
            GreedyStack st{act.pu, act.pu + act.du, act.pv + act.dv + ctx.effSep, {act}};
            while (st.v3Curr < vEnd && ctx.maxStages >= 3) {
                PlacedAction act3;
                int64_t addA3 = 0;
                if (!tryPlaceInPocket(ctx, st.u2Prev, st.u2Curr, st.v3Curr, vEnd,
                                      (ctx.maxStages == 3), false, remQty, sortedOpts, &groupRot, act3, addA3)) {
                    break;
                }
                act3.depth = 3;
                placedArea += addA3;
                placedCount++;
                pl.v1Curr = std::max(pl.v1Curr, act3.pv + act3.dv);
                st.v3Curr = act3.pv + act3.dv + ctx.effSep;
                st.pieces.push_back(act3);
            }
            uCursor = st.u2Curr + ctx.effSep;
            pl.stacks.push_back(std::move(st));
        }
        if (!pl.stacks.empty()) {
            vStart = pl.v1Curr + ctx.effSep;
            plates.push_back(std::move(pl));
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

void runPatternBandedGreedy(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    bool hasPat = false;
    for (const auto& it : ctx.items) {
        if (it.hasPattern()) { hasPat = true; break; }
    }
    if (!hasPat || ctx.maxStages < 3 || ctx.numTypes > 24 || ctx.timeUp()) return;

    std::vector<int64_t> firstCuts;
    std::vector<int64_t> secondCuts;
    for (const auto& it : ctx.items) {
        for (const auto& d : it.hardDefects) {
            if (d.v0 > ctx.vTrimLo && d.v0 < ctx.vTrimHi) firstCuts.push_back(d.v0);
            if (d.v1 > ctx.vTrimLo && d.v1 < ctx.vTrimHi) firstCuts.push_back(d.v1);
        }
    }
    for (const auto& opt : ctx.allOptions) {
        if (opt.dv > 0 && ctx.vTrimLo + opt.dv < ctx.vTrimHi) {
            int64_t tailStart = ctx.vTrimHi - opt.dv;
            if (tailStart > ctx.vTrimLo) secondCuts.push_back(tailStart);
            if (ctx.vTrimLo + opt.dv * 2 < ctx.vTrimHi) firstCuts.push_back(ctx.vTrimLo + opt.dv * 2);
        }
    }
    std::vector<int64_t> periods;
    for (const auto& it : ctx.items) {
        if (it.patternMatchY && it.patternPeriodY > 0) periods.push_back(it.patternPeriodY);
    }
    std::sort(periods.begin(), periods.end());
    periods.erase(std::unique(periods.begin(), periods.end()), periods.end());
    for (int64_t pY : periods) {
        for (int64_t k = 1; k <= 4; ++k) {
            int64_t c = ctx.vTrimLo + k * pY;
            if (c < ctx.vTrimHi) firstCuts.push_back(c);
        }
    }

    int64_t usableV = ctx.vTrimHi - ctx.vTrimLo;
    firstCuts.push_back(ctx.vTrimLo + usableV / 2);
    firstCuts.push_back(ctx.vTrimLo + usableV * 2 / 3);
    std::sort(firstCuts.begin(), firstCuts.end());
    firstCuts.erase(std::unique(firstCuts.begin(), firstCuts.end()), firstCuts.end());
    std::sort(secondCuts.begin(), secondCuts.end());
    secondCuts.erase(std::unique(secondCuts.begin(), secondCuts.end()), secondCuts.end());

    const std::vector<int>* orderLists[] = {&ctx.optByAreaDesc, &ctx.optByDvDesc, &ctx.optByDuDesc};
    for (const auto* ord : orderLists) {
        for (int64_t pY : periods) {
            for (int mult = 1; mult <= 2 && !ctx.timeUp(); ++mult) {
                int64_t step = pY * mult;
                if (step <= 0 || step >= usableV) continue;
                std::vector<int64_t> pBounds;
                for (int64_t v = ctx.vTrimLo + step; v < ctx.vTrimHi; v += step) pBounds.push_back(v);
                pBounds.push_back(ctx.vTrimHi);
                runMultiBandGreedy(ctx, pBounds, *ord, bestOutcome);
            }
        }
        for (int64_t c0 : firstCuts) {
            if (ctx.timeUp()) break;
            runMultiBandGreedy(ctx, {c0, ctx.vTrimHi}, *ord, bestOutcome);
            for (int64_t c1 : secondCuts) {
                if (c1 <= c0 || c1 >= ctx.vTrimHi) continue;
                runMultiBandGreedy(ctx, {c0, c1, ctx.vTrimHi}, *ord, bestOutcome);
            }
        }
    }
}

} // namespace

bool tryPlaceInPocket(const ProblemContext& ctx,
                      int64_t uLo, int64_t uHi, int64_t vLo, int64_t vHi,
                      bool exactStackU, bool exactPlateV,
                      std::vector<int>& remQty,
                      const std::vector<int>& sortedOpts,
                      std::vector<int8_t>* groupRot,
                      PlacedAction& outAction,
                      int64_t& outArea) {
    for (int oi : sortedOpts) {
        const auto& opt = ctx.allOptions[oi];
        if (remQty[opt.itemIdx] <= 0) continue;
        if (exactStackU && opt.du != (uHi - uLo)) continue;
        if (exactPlateV && opt.dv != (vHi - vLo)) continue;
        if (opt.du > uHi - uLo || opt.dv > vHi - vLo) continue;
        const auto& item = ctx.items[opt.itemIdx];
        if (groupRot && item.orientGroupIdx >= 0 && (*groupRot)[item.orientGroupIdx] != -1
            && (*groupRot)[item.orientGroupIdx] != (opt.rotated ? 1 : 0)) {
            continue;
        }
        int64_t pu = 0, pv = 0;
        if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv, uLo, uHi, vLo, vHi, true, pu, pv)) {
            continue;
        }
        if (exactStackU && (pu != uLo || pu + opt.du != uHi)) continue;
        if (exactPlateV && (pv != vLo || pv + opt.dv != vHi)) continue;
        outAction = {opt.itemIdx, opt.rotated, 3, false, 1, pu, pv, opt.du, opt.dv};
        outArea = opt.area;
        remQty[opt.itemIdx]--;
        if (groupRot && item.orientGroupIdx >= 0 && (*groupRot)[item.orientGroupIdx] < 0) {
            (*groupRot)[item.orientGroupIdx] = opt.rotated ? 1 : 0;
        }
        return true;
    }
    return false;
}

void runMultiStartGreedy(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    if (ctx.numKitGroups > 0) {
        runKitBalancedGreedy(ctx, bestOutcome);
    }
    const GreedySort sorts[] = {
        GreedySort::AREA_DESC,
        GreedySort::DV_DESC,
        GreedySort::DU_DESC,
        GreedySort::PERIMETER_DESC,
        GreedySort::MAX_SIDE_DESC,
        GreedySort::RATIO_EXTREME_DESC
    };
    const std::vector<int64_t> emptyCaps;
    for (GreedySort s : sorts) {
        if (ctx.timeUp()) break;
        runSingleGreedyHeuristicCore(ctx, s, true, emptyCaps, -1, bestOutcome);
        if (ctx.timeUp()) break;
        runSingleGreedyHeuristicCore(ctx, s, false, emptyCaps, -1, bestOutcome);
    }
    if (ctx.numOrientGroups > 0 && !ctx.timeUp()) {
        runSingleGreedyHeuristicCore(ctx, GreedySort::AREA_DESC, true, emptyCaps, 1, bestOutcome);
    }
    runPatternBandedGreedy(ctx, bestOutcome);
}

} // namespace cutkernel::guillotine
