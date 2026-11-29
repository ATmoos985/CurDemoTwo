#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <limits>
#include <numeric>
#include <unordered_map>

namespace cutkernel::guillotine {

namespace {

bool isBetterState(int64_t candArea,
                   int32_t candSoftHits,
                   int64_t candUsedV,
                   int32_t candCount,
                   const SearchOutcome& best) {
    if (!best.hasSolution) return candCount > 0;
    if (candSoftHits != best.bestSoftHits) return candSoftHits < best.bestSoftHits;
    if (candArea != best.bestArea) return candArea > best.bestArea;
    if (candUsedV != best.bestUsedV) return candUsedV < best.bestUsedV;
    return candCount > best.bestPlacedCount;
}

void reconstructActions(const SearchTreeArena& arena, int32_t leafIdx, std::vector<PlacedAction>& out) {
    out.clear();
    int32_t cur = leafIdx;
    while (cur > 0) {
        const auto& nd = arena.node(cur);
        out.push_back(nd.action);
        cur = nd.parent;
    }
    std::reverse(out.begin(), out.end());
}

int64_t computeUsedV(const ProblemContext& ctx, const std::vector<PlacedAction>& actions) {
    int64_t maxV = 0;
    for (const auto& a : actions) {
        int64_t endCoord = ctx.transposed ? (a.pu + a.du) : (a.pv + a.dv);
        if (ctx.transposed) {
            // In transposed mode, local Y is u, local X is v.
            endCoord = a.pu + a.du;
        } else {
            endCoord = a.pv + a.dv;
        }
        maxV = std::max(maxV, endCoord);
    }
    return maxV;
}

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

void runSingleGreedyHeuristic(const ProblemContext& ctx,
                              GreedySort sortMode,
                              bool preferTightFit,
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
    int64_t placedArea = 0;
    int32_t softHits = 0;
    int32_t placedCount = 0;

    for (int oi : sortedOpts) {
        if (ctx.timeUp()) break;
        const auto& primaryOpt = ctx.allOptions[oi];
        if (remQty[primaryOpt.itemIdx] <= 0) continue;

        // Place all copies of this item type (choosing best orientation per copy if rotatable)
        while (remQty[primaryOpt.itemIdx] > 0) {
            if (ctx.timeUp()) break;
            const auto& item = ctx.items[primaryOpt.itemIdx];

            // Collect candidate orientations for this item
            std::vector<OrientationOption> orients;
            orients.push_back(primaryOpt);
            if (item.allowRotation && item.w != item.h) {
                for (const auto& alt : ctx.allOptions) {
                    if (alt.itemIdx == primaryOpt.itemIdx && alt.rotated != primaryOpt.rotated) {
                        orients.push_back(alt);
                        break;
                    }
                }
            }

            bool found = false;
            bool bestIsSoft = false;
            int bestType = -1; // 0=existing stack(d3), 1=new stack(d2), 2=new plate(d1)
            int bestPlateIdx = -1;
            int bestStackIdx = -1;
            int64_t bestU = 0, bestV = 0;
            OrientationOption bestOpt = primaryOpt;
            int64_t bestPenalty = std::numeric_limits<int64_t>::max();

            for (int pass = 0; pass < (item.hasSoftDefects ? 2 : 1) && !found; ++pass) {
                bool avoidAll = (pass == 0);
                for (const auto& opt : orients) {
                    // 1. Try existing stacks in existing plates (Depth 3)
                    if (ctx.maxStages >= 3) {
                        for (int pi = 0; pi < static_cast<int>(plates.size()); ++pi) {
                            const auto& pl = plates[pi];
                            int64_t vMaxAllowed = (pi + 1 < static_cast<int>(plates.size()))
                                ? (plates[pi + 1].v1Prev - ctx.effSep)
                                : ctx.V;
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
                                int64_t pen = expandV * ctx.U + expandU * (pl.v1Curr - pl.v1Prev)
                                            + (preferTightFit ? slackU * 10 : 0) + pi;
                                if (pen < bestPenalty) {
                                    bestPenalty = pen;
                                    found = true;
                                    bestIsSoft = !avoidAll;
                                    bestType = 0;
                                    bestPlateIdx = pi;
                                    bestStackIdx = si;
                                    bestU = pu;
                                    bestV = pv;
                                    bestOpt = opt;
                                }
                            }
                        }
                    }

                    // 2. Try new stack in existing plates (Depth 2)
                    if (ctx.maxStages >= 2) {
                        for (int pi = 0; pi < static_cast<int>(plates.size()); ++pi) {
                            const auto& pl = plates[pi];
                            if (pl.stacks.empty()) continue;
                            int64_t uStart = pl.stacks.back().u2Curr + ctx.effSep;
                            if (uStart + opt.du > ctx.U) continue;
                            int64_t vMaxAllowed = (pi + 1 < static_cast<int>(plates.size()))
                                ? (plates[pi + 1].v1Prev - ctx.effSep)
                                : ctx.V;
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
                                bestPenalty = pen;
                                found = true;
                                bestIsSoft = !avoidAll;
                                bestType = 1;
                                bestPlateIdx = pi;
                                bestU = pu;
                                bestV = pv;
                                bestOpt = opt;
                            }
                        }
                    }

                    // 3. Try opening a new plate at top (Depth 1)
                    int64_t vStart = plates.empty() ? 0 : (plates.back().v1Curr + ctx.effSep);
                    if (vStart + opt.dv <= ctx.V && opt.du <= ctx.U) {
                        if (!(ctx.maxStages == 1 && opt.du != ctx.U)) {
                            int64_t pu = 0, pv = 0;
                            if (findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv,
                                                   0, ctx.U, vStart, ctx.V, avoidAll, pu, pv)) {
                                bool stageOk = !(ctx.maxStages == 2 && pv != vStart)
                                            && !(ctx.maxStages == 1 && pu != 0);
                                if (stageOk) {
                                    int64_t wasteLine = (pv + opt.dv - vStart) * ctx.U - opt.area;
                                    int64_t pen = wasteLine + 10000000000LL + (pv - vStart) * ctx.U;
                                    if (pen < bestPenalty) {
                                        bestPenalty = pen;
                                        found = true;
                                        bestIsSoft = !avoidAll;
                                        bestType = 2;
                                        bestU = pu;
                                        bestV = pv;
                                        bestOpt = opt;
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
                st.pieces.push_back({bestOpt.itemIdx, bestOpt.rotated, 3, bestIsSoft, bestU, bestV, bestOpt.du, bestOpt.dv});
            } else if (bestType == 1) {
                auto& pl = plates[bestPlateIdx];
                pl.v1Curr = std::max(pl.v1Curr, bestV + bestOpt.dv);
                GreedyStack st;
                st.u2Prev = bestU;
                st.u2Curr = bestU + bestOpt.du;
                st.v3Curr = bestV + bestOpt.dv + ctx.effSep;
                st.pieces.push_back({bestOpt.itemIdx, bestOpt.rotated, 2, bestIsSoft, bestU, bestV, bestOpt.du, bestOpt.dv});
                pl.stacks.push_back(std::move(st));
            } else {
                GreedyPlate pl;
                pl.v1Prev = plates.empty() ? 0 : (plates.back().v1Curr + ctx.effSep);
                pl.v1Curr = bestV + bestOpt.dv;
                GreedyStack st;
                st.u2Prev = bestU;
                st.u2Curr = bestU + bestOpt.du;
                st.v3Curr = bestV + bestOpt.dv + ctx.effSep;
                st.pieces.push_back({bestOpt.itemIdx, bestOpt.rotated, 1, bestIsSoft, bestU, bestV, bestOpt.du, bestOpt.dv});
                pl.stacks.push_back(std::move(st));
                plates.push_back(std::move(pl));
            }
        }
    }

    if (placedCount == 0) return;

    std::vector<PlacedAction> actions;
    actions.reserve(placedCount);
    for (const auto& pl : plates) {
        for (size_t si = 0; si < pl.stacks.size(); ++si) {
            const auto& st = pl.stacks[si];
            for (size_t pi = 0; pi < st.pieces.size(); ++pi) {
                PlacedAction a = st.pieces[pi];
                a.depth = (si == 0 && pi == 0) ? 1 : (pi == 0 ? 2 : 3);
                actions.push_back(a);
            }
        }
    }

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
    for (GreedySort s : sorts) {
        if (ctx.timeUp()) break;
        runSingleGreedyHeuristic(ctx, s, true, bestOutcome);
        if (ctx.timeUp()) break;
        runSingleGreedyHeuristic(ctx, s, false, bestOutcome);
    }
}

void runIterativeBeamSearch(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    if (ctx.allOptions.empty() || ctx.timeUp()) return;

    std::vector<int> initialQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) {
        initialQty[i] = ctx.items[i].qty;
    }

    const GuideRule guides[] = {
        GuideRule::WASTE_RATIO,
        GuideRule::EFFICIENCY_LOOKAHEAD,
        GuideRule::LARGE_FIRST_WASTE,
        GuideRule::COMPACT_FRONT
    };

    SearchTreeArena arena(ctx.numTypes);
    std::vector<int32_t> frontier;
    std::vector<int> remQtyScratch;
    std::vector<int> optScratch;
    std::vector<CandidateMove> moves;
    std::vector<int> orderIdx;
    std::unordered_map<uint64_t, int> dedupMap;

    int maxBeam = 4096;
    if (ctx.totalDemandPieces >= 1200) {
        maxBeam = 256;
    } else if (ctx.totalDemandPieces >= 400) {
        maxBeam = 512;
    }

    int round = 0;
    int beamWidth = 1;

    while (!ctx.timeUp()) {
        GuideRule guide = guides[round % 4];
        arena.clear();
        frontier.clear();
        int32_t rootIdx = arena.addRoot(initialQty);
        frontier.push_back(rootIdx);

        while (!frontier.empty() && !ctx.timeUp()) {
            moves.clear();
            int64_t bestNoSoftArea = (bestOutcome.hasSolution && bestOutcome.bestSoftHits == 0) ? bestOutcome.bestArea : 0;
            int64_t bestNoSoftUsedV = (bestOutcome.hasSolution && bestOutcome.bestSoftHits == 0)
                ? (ctx.transposed ? bestOutcome.bestUsedV : bestOutcome.bestUsedV)
                : std::numeric_limits<int64_t>::max();
            // Compute actual best V in (u, v) space if needed
            if (bestOutcome.hasSolution && bestOutcome.bestSoftHits == 0 && bestNoSoftArea == ctx.totalDemandArea) {
                int64_t bv = 0;
                for (const auto& a : bestOutcome.bestActions) {
                    bv = std::max(bv, a.pv + a.dv);
                }
                bestNoSoftUsedV = bv;
            }

            for (size_t fi = 0; fi < frontier.size(); ++fi) {
                if ((fi & 15) == 0 && ctx.timeUp()) break;
                int32_t nid = frontier[fi];
                arena.extractRemainingQty(nid, remQtyScratch);
                expandSearchNode(ctx, arena, nid, remQtyScratch, guide, bestNoSoftArea, bestNoSoftUsedV, optScratch, moves);
                bestOutcome.exploredNodes++;
            }

            if (moves.empty() || ctx.timeUp()) break;

            // Sort candidates by guideScore ascending
            orderIdx.resize(moves.size());
            std::iota(orderIdx.begin(), orderIdx.end(), 0);
            std::sort(orderIdx.begin(), orderIdx.end(), [&](int a, int b) {
                if (moves[a].guideScore != moves[b].guideScore) {
                    return moves[a].guideScore < moves[b].guideScore;
                }
                if (moves[a].itemArea != moves[b].itemArea) {
                    return moves[a].itemArea > moves[b].itemArea;
                }
                return moves[a].front.v1Curr < moves[b].front.v1Curr;
            });

            frontier.clear();
            dedupMap.clear();
            dedupMap.reserve(std::min<size_t>(orderIdx.size(), static_cast<size_t>(beamWidth) * 2));

            for (int idx : orderIdx) {
                const CandidateMove& mv = moves[idx];
                auto it = dedupMap.find(mv.layoutHash);
                if (it != dedupMap.end()) {
                    continue;
                }

                int32_t childIdx = arena.addChild(mv);
                dedupMap.emplace(mv.layoutHash, childIdx);
                frontier.push_back(childIdx);

                // Track global best leaf
                bool better = false;
                if (!bestOutcome.hasSolution) {
                    better = true;
                } else if (mv.softHits != bestOutcome.bestSoftHits) {
                    better = mv.softHits < bestOutcome.bestSoftHits;
                } else if (mv.itemArea != bestOutcome.bestArea) {
                    better = mv.itemArea > bestOutcome.bestArea;
                } else if (mv.totalPlaced == ctx.totalDemandPieces) {
                    std::vector<PlacedAction> tmp;
                    reconstructActions(arena, childIdx, tmp);
                    int64_t exactUsedV = computeUsedV(ctx, tmp);
                    if (exactUsedV < bestOutcome.bestUsedV) {
                        bestOutcome.hasSolution = true;
                        bestOutcome.bestArea = mv.itemArea;
                        bestOutcome.bestSoftHits = mv.softHits;
                        bestOutcome.bestUsedV = exactUsedV;
                        bestOutcome.bestPlacedCount = mv.totalPlaced;
                        bestOutcome.bestActions = std::move(tmp);
                    }
                    better = false;
                }

                if (better) {
                    std::vector<PlacedAction> tmp;
                    reconstructActions(arena, childIdx, tmp);
                    bestOutcome.hasSolution = true;
                    bestOutcome.bestArea = mv.itemArea;
                    bestOutcome.bestSoftHits = mv.softHits;
                    bestOutcome.bestUsedV = computeUsedV(ctx, tmp);
                    bestOutcome.bestPlacedCount = mv.totalPlaced;
                    bestOutcome.bestActions = std::move(tmp);
                }

                if (static_cast<int>(frontier.size()) >= beamWidth) {
                    break;
                }
            }
        }

        if (!ctx.timeUp()) {
            bestOutcome.beamWidthReached = std::max(bestOutcome.beamWidthReached, beamWidth);
        }

        // Check theoretical 100% optimal stop only when whole board is 100% filled with 0 waste & all placed
        if (bestOutcome.hasSolution && bestOutcome.bestSoftHits == 0
            && bestOutcome.bestArea == ctx.U * ctx.V
            && bestOutcome.bestArea == ctx.totalDemandArea) {
            break;
        }

        ++round;
        if (beamWidth < maxBeam) {
            beamWidth = std::min(maxBeam, beamWidth * 2);
        }
    }
}

} // namespace cutkernel::guillotine
