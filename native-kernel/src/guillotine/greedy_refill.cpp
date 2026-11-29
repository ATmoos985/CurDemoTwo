#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <limits>
#include <numeric>

namespace cutkernel::guillotine {

namespace {

struct GreedyStack {
    int64_t u2Prev = 0;
    int64_t u2Curr = 0;
    int64_t v3Curr = 0;
    std::vector<PlacedAction> pieces;
};

struct GreedyPlate {
    int64_t v1Prev = 0;
    int64_t v1Curr = 0;
    std::vector<GreedyStack> stacks;
};

enum class GreedySort {
    AREA_DESC,
    DV_DESC,
    DU_DESC,
    PERIMETER_DESC,
    MAX_SIDE_DESC,
    RATIO_EXTREME_DESC
};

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

void collectItemOrients(const ProblemContext& ctx, const OrientationOption& primaryOpt,
                        std::vector<OrientationOption>& orients) {
    orients.clear();
    orients.push_back(primaryOpt);
    const auto& item = ctx.items[primaryOpt.itemIdx];
    if (item.allowRotation && item.w != item.h) {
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
                    // 1. Existing stack (Depth 3)
                    if (ctx.maxStages >= 3) {
                        for (int pi = 0; pi < static_cast<int>(plates.size()); ++pi) {
                            const auto& pl = plates[pi];
                            int64_t vMaxAllowed = (pi + 1 < static_cast<int>(plates.size()))
                                ? (plates[pi + 1].v1Prev - ctx.effSep)
                                : ctx.V;
                            if (pi < static_cast<int>(plateVCaps.size())) {
                                vMaxAllowed = std::min(vMaxAllowed, plateVCaps[pi]);
                            }
                            for (int si = 0; si < static_cast<int>(pl.stacks.size()); ++si) {
                                const auto& st = pl.stacks[si];
                                if (st.v3Curr + opt.dv > vMaxAllowed) continue;
                                int64_t uMaxAllowed = (si + 1 < static_cast<int>(pl.stacks.size()))
                                    ? (pl.stacks[si + 1].u2Prev - ctx.effSep)
                                    : ctx.U;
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
                                int64_t pen = expandV * ctx.U + expandU * (pl.v1Curr - pl.v1Prev)
                                            + patJumpPen + (preferTightFit ? slackU * 10 : 0) + pi;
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
                            if (uStart + opt.du > ctx.U) continue;
                            int64_t vMaxAllowed = (pi + 1 < static_cast<int>(plates.size()))
                                ? (plates[pi + 1].v1Prev - ctx.effSep)
                                : ctx.V;
                            if (pi < static_cast<int>(plateVCaps.size())) {
                                vMaxAllowed = std::min(vMaxAllowed, plateVCaps[pi]);
                            }
                            if (pl.v1Prev + opt.dv > vMaxAllowed) continue;
                            if (ctx.maxStages == 2 && opt.dv != (pl.v1Curr - pl.v1Prev)) continue;

                            int64_t pu = 0, pv = 0;
                            if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv,
                                                    uStart, ctx.U, pl.v1Prev, vMaxAllowed,
                                                    avoidAll, pu, pv)) {
                                continue;
                            }
                            if (ctx.maxStages == 2 && (pv != pl.v1Prev || pv + opt.dv != pl.v1Curr)) continue;
                            int64_t expandV = std::max<int64_t>(0, (pv + opt.dv) - pl.v1Curr);
                            int64_t slackV = std::abs((pl.v1Curr - pl.v1Prev) - opt.dv);
                            int64_t pen = expandV * ctx.U + slackV * opt.du
                                        + (preferTightFit ? slackV * 20 : 0) + 1000000LL + pi;
                            if (pen < bestPenalty) {
                                bestPenalty = pen; found = true; bestIsSoft = !avoidAll; bestType = 1;
                                bestPlateIdx = pi; bestU = pu; bestV = pv; bestOpt = opt;
                            }
                        }
                    }

                    // 3. New plate (Depth 1)
                    int64_t vStart = plates.empty() ? 0 : (plates.back().v1Curr + ctx.effSep);
                    int newPi = static_cast<int>(plates.size());
                    int64_t vLimit = (newPi < static_cast<int>(plateVCaps.size()))
                        ? std::min(ctx.V, plateVCaps[newPi])
                        : ctx.V;
                    if (vStart + opt.dv <= vLimit && opt.du <= ctx.U) {
                        if (!(ctx.maxStages == 1 && opt.du != ctx.U)) {
                            int64_t pu = 0, pv = 0;
                            if (findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv,
                                                   0, ctx.U, vStart, vLimit, avoidAll, pu, pv)) {
                                bool stageOk = !(ctx.maxStages == 2 && pv != vStart)
                                            && !(ctx.maxStages == 1 && pu != 0);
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
                pl.v1Prev = plates.empty() ? 0 : (plates.back().v1Curr + ctx.effSep);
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
    if (isBetterState(placedArea, softHits, usedV, placedCount, bestOutcome)) {
        bestOutcome.hasSolution = true;
        bestOutcome.bestArea = placedArea;
        bestOutcome.bestSoftHits = softHits;
        bestOutcome.bestUsedV = usedV;
        bestOutcome.bestPlacedCount = placedCount;
        bestOutcome.bestActions = std::move(actions);
    }
}

bool tryPlaceInPocket(const ProblemContext& ctx,
                      int64_t uLo, int64_t uHi, int64_t vLo, int64_t vHi,
                      bool exactStackU, bool exactPlateV,
                      std::vector<int>& remQty,
                      const std::vector<int>& sortedOpts,
                      PlacedAction& outAction,
                      int64_t& outArea) {
    for (int oi : sortedOpts) {
        const auto& opt = ctx.allOptions[oi];
        if (remQty[opt.itemIdx] <= 0) continue;
        if (exactStackU && opt.du != (uHi - uLo)) continue;
        if (exactPlateV && opt.dv != (vHi - vLo)) continue;
        if (opt.du > uHi - uLo || opt.dv > vHi - vLo) continue;
        const auto& item = ctx.items[opt.itemIdx];
        int64_t pu = 0, pv = 0;
        if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv, uLo, uHi, vLo, vHi, true, pu, pv)) {
            continue;
        }
        if (exactStackU && (pu != uLo || pu + opt.du != uHi)) continue;
        if (exactPlateV && (pv != vLo || pv + opt.dv != vHi)) continue;
        outAction = {opt.itemIdx, opt.rotated, 3, false, 1, pu, pv, opt.du, opt.dv};
        outArea = opt.area;
        remQty[opt.itemIdx]--;
        return true;
    }
    return false;
}

void runMultiBandGreedy(const ProblemContext& ctx,
                        const std::vector<int64_t>& bandUpperBounds,
                        const std::vector<int>& sortedOpts,
                        SearchOutcome& bestOutcome) {
    std::vector<int> remQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) remQty[i] = ctx.items[i].qty;
    std::vector<GreedyPlate> plates;
    int64_t placedArea = 0;
    int32_t placedCount = 0;
    int64_t vStart = 0;

    for (size_t bi = 0; bi < bandUpperBounds.size() && vStart < ctx.V; ++bi) {
        int64_t vEnd = std::min(ctx.V, bandUpperBounds[bi]);
        if (vEnd <= vStart) continue;
        GreedyPlate pl;
        pl.v1Prev = vStart;
        pl.v1Curr = vStart;
        int64_t uCursor = 0;

        while (uCursor < ctx.U) {
            PlacedAction act;
            int64_t addA = 0;
            if (!tryPlaceInPocket(ctx, uCursor, ctx.U, vStart, vEnd,
                                  (ctx.maxStages == 1), false, remQty, sortedOpts, act, addA)) {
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
                                      true, false, remQty, sortedOpts, act3, addA3)) {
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
    if (isBetterState(placedArea, 0, usedV, placedCount, bestOutcome)) {
        bestOutcome.hasSolution = true;
        bestOutcome.bestArea = placedArea;
        bestOutcome.bestSoftHits = 0;
        bestOutcome.bestUsedV = usedV;
        bestOutcome.bestPlacedCount = placedCount;
        bestOutcome.bestActions = std::move(actions);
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
            if (d.v0 > 0 && d.v0 < ctx.V) firstCuts.push_back(d.v0);
            if (d.v1 > 0 && d.v1 < ctx.V) firstCuts.push_back(d.v1);
        }
    }
    for (const auto& opt : ctx.allOptions) {
        if (opt.dv > 0 && opt.dv < ctx.V) {
            int64_t tailStart = ctx.V - opt.dv;
            if (tailStart > 0) secondCuts.push_back(tailStart);
            if (opt.dv * 2 < ctx.V) firstCuts.push_back(opt.dv * 2);
        }
    }
    firstCuts.push_back(ctx.V / 2);
    firstCuts.push_back(ctx.V * 2 / 3);
    std::sort(firstCuts.begin(), firstCuts.end());
    firstCuts.erase(std::unique(firstCuts.begin(), firstCuts.end()), firstCuts.end());
    std::sort(secondCuts.begin(), secondCuts.end());
    secondCuts.erase(std::unique(secondCuts.begin(), secondCuts.end()), secondCuts.end());

    const std::vector<int>* orderLists[] = {&ctx.optByAreaDesc, &ctx.optByDvDesc, &ctx.optByDuDesc};
    for (const auto* ord : orderLists) {
        for (int64_t c0 : firstCuts) {
            if (ctx.timeUp()) break;
            runMultiBandGreedy(ctx, {c0, ctx.V}, *ord, bestOutcome);
            for (int64_t c1 : secondCuts) {
                if (c1 <= c0 || c1 >= ctx.V) continue;
                runMultiBandGreedy(ctx, {c0, c1, ctx.V}, *ord, bestOutcome);
            }
        }
    }
}

} // namespace

void runMultiStartGreedy(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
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
        runSingleGreedyHeuristicCore(ctx, s, true, emptyCaps, bestOutcome);
        if (ctx.timeUp()) break;
        runSingleGreedyHeuristicCore(ctx, s, false, emptyCaps, bestOutcome);
    }
    runPatternBandedGreedy(ctx, bestOutcome);
}

void refillResidualPockets(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    if (!bestOutcome.hasSolution || bestOutcome.bestActions.empty()) return;
    if (bestOutcome.bestArea >= ctx.totalDemandArea) return;

    std::vector<int> remQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) remQty[i] = ctx.items[i].qty;

    std::vector<GreedyPlate> plates;
    int64_t placedArea = 0;
    int32_t placedCount = 0;
    for (const auto& a : bestOutcome.bestActions) {
        if (a.itemIdx < 0 || a.itemIdx >= ctx.numTypes || remQty[a.itemIdx] <= 0) continue;
        remQty[a.itemIdx]--;
        placedArea += a.du * a.dv;
        placedCount++;
        if (a.depth == 1 || plates.empty()) {
            GreedyPlate pl;
            pl.v1Prev = plates.empty() ? 0 : (plates.back().v1Curr + ctx.effSep);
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

    // Tighten v1Prev of each plate to the actual minimum piece pv when >= 3-stage
    // so empty horizontal bands skipped for pattern/defects become independent plate slots.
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
    bool changed = false;

    auto fillStackV = [&](GreedyPlate& pl, GreedyStack& st, int64_t vCap) {
        if (ctx.maxStages < 3) return;
        while (st.v3Curr < vCap) {
            PlacedAction act;
            int64_t area = 0;
            if (!tryPlaceInPocket(ctx, st.u2Prev, st.u2Curr, st.v3Curr, vCap,
                                  true, false, remQty, sortedOpts, act, area)) {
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

    // Pass 1: Fill existing stacks inside each plate without overflowing into next plate
    for (size_t pi = 0; pi < plates.size() && !ctx.timeUp(); ++pi) {
        int64_t vMax = (pi + 1 < plates.size()) ? (plates[pi + 1].v1Prev - ctx.effSep) : ctx.V;
        for (size_t si = 0; si < plates[pi].stacks.size() && !ctx.timeUp(); ++si) {
            fillStackV(plates[pi], plates[pi].stacks[si], vMax);
        }
    }

    // Pass 2: Open new 2-cut stacks on the right side of existing plates
    if (ctx.maxStages >= 2) {
        for (size_t pi = 0; pi < plates.size() && !ctx.timeUp(); ++pi) {
            int64_t vMax = (pi + 1 < plates.size()) ? (plates[pi + 1].v1Prev - ctx.effSep) : ctx.V;
            while (!plates[pi].stacks.empty() && !ctx.timeUp()) {
                int64_t uStart = plates[pi].stacks.back().u2Curr + ctx.effSep;
                if (uStart >= ctx.U) break;
                int64_t pVHi = (ctx.maxStages == 2) ? plates[pi].v1Curr : vMax;
                PlacedAction act;
                int64_t area = 0;
                if (!tryPlaceInPocket(ctx, uStart, ctx.U, plates[pi].v1Prev, pVHi,
                                      false, (ctx.maxStages == 2), remQty, sortedOpts, act, area)) {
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

    // Pass 3: Insert new 1-cut plates in gaps between plates (including [0..v1Prev[0]] and trailing strip)
    std::vector<GreedyPlate> newPlates;
    newPlates.reserve(plates.size() + 4);
    int64_t cursorV = 0;
    auto fillGapWithPlates = [&](int64_t gapLo, int64_t gapHi) {
        int64_t curV = gapLo;
        while (curV < gapHi) {
            PlacedAction act;
            int64_t area = 0;
            if (!tryPlaceInPocket(ctx, 0, ctx.U, curV, gapHi,
                                  (ctx.maxStages == 1), false, remQty, sortedOpts, act, area)) {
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
                while (gp.stacks.back().u2Curr + ctx.effSep < ctx.U) {
                    int64_t uStart = gp.stacks.back().u2Curr + ctx.effSep;
                    int64_t pVHi = (ctx.maxStages == 2) ? gp.v1Curr : gapHi;
                    PlacedAction act2;
                    int64_t area2 = 0;
                    if (!tryPlaceInPocket(ctx, uStart, ctx.U, gp.v1Prev, pVHi,
                                          false, (ctx.maxStages == 2), remQty, sortedOpts, act2, area2)) {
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
    if (!ctx.timeUp() && cursorV < ctx.V) {
        fillGapWithPlates(cursorV, ctx.V);
    }

    if (!changed) return;

    std::vector<PlacedAction> actions;
    emitPlatesToActions(newPlates, placedCount, actions);
    int64_t usedV = computeUsedV(ctx, actions);
    if (isBetterState(placedArea, bestOutcome.bestSoftHits, usedV, placedCount, bestOutcome)) {
        bestOutcome.bestArea = placedArea;
        bestOutcome.bestUsedV = usedV;
        bestOutcome.bestPlacedCount = placedCount;
        bestOutcome.bestActions = std::move(actions);
    }
}

} // namespace cutkernel::guillotine
