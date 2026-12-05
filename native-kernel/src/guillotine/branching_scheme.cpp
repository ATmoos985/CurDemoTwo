#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

namespace cutkernel::guillotine {

namespace {

uint64_t splitMix64(uint64_t x) {
    x += 0x9e3779b97f4a7c15ULL;
    x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9ULL;
    x = (x ^ (x >> 27)) * 0x94d049bb133111ebULL;
    return x ^ (x >> 31);
}

int64_t modPos(int64_t a, int64_t m) {
    int64_t r = a % m;
    return r < 0 ? r + m : r;
}

int64_t axisError(int64_t coord, int64_t anchor, int64_t phase, int64_t repeat) {
    int64_t rem = modPos(coord + anchor - phase, repeat);
    return std::min(rem, repeat - rem);
}

int64_t snapLocalCoordForward(int64_t localCoord,
                              int64_t maxLocalCoord,
                              int64_t size,
                              bool reversed,
                              int64_t totalSpan,
                              int64_t extraOffset,
                              int64_t anchor,
                              int64_t phase,
                              int64_t repeat,
                              int64_t tol) {
    if (repeat <= 0) return localCoord;
    int64_t phys = reversed ? (totalSpan - localCoord - size - extraOffset) : (localCoord + extraOffset);
    int64_t rem = modPos(phys + anchor - phase, repeat);
    if (rem <= tol || repeat - rem <= tol) {
        return localCoord;
    }
    int64_t stepToCenter = reversed ? rem : (repeat - rem);
    int64_t nextCenter = localCoord + stepToCenter;
    if (nextCenter <= maxLocalCoord) {
        return nextCenter;
    }
    int64_t stepToTolEdge = stepToCenter - tol;
    if (stepToTolEdge > 0 && localCoord + stepToTolEdge <= maxLocalCoord) {
        return localCoord + stepToTolEdge;
    }
    return maxLocalCoord + 1; // infeasible
}

struct CollidingDefects {
    std::array<DefectUV, 32> inlineBuf{};
    size_t inlineCount = 0;
    std::vector<DefectUV> overflow;

    bool empty() const { return inlineCount == 0 && overflow.empty(); }
    void push_back(const DefectUV& d) {
        if (overflow.empty() && inlineCount < inlineBuf.size()) {
            inlineBuf[inlineCount++] = d;
        } else {
            if (overflow.empty()) {
                overflow.assign(inlineBuf.begin(), inlineBuf.begin() + static_cast<ptrdiff_t>(inlineCount));
            }
            overflow.push_back(d);
        }
    }
    const DefectUV* data() const { return overflow.empty() ? inlineBuf.data() : overflow.data(); }
    size_t size() const { return overflow.empty() ? inlineCount : overflow.size(); }
};

bool overlapsAny(int64_t u, int64_t v, int64_t du, int64_t dv, const DefectUV* defs, size_t nDefs) {
    for (size_t i = 0; i < nDefs; ++i) {
        const auto& d = defs[i];
        if (u + du > d.u0 && u < d.u1 && v + dv > d.v0 && v < d.v1) {
            return true;
        }
    }
    return false;
}

const DefectUV* firstOverlap(int64_t u, int64_t v, int64_t du, int64_t dv, const DefectUV* defs, size_t nDefs) {
    for (size_t i = 0; i < nDefs; ++i) {
        const auto& d = defs[i];
        if (u + du > d.u0 && u < d.u1 && v + dv > d.v0 && v < d.v1) {
            return &d;
        }
    }
    return nullptr;
}

bool checkPatternAndSnap(const ProblemContext& ctx,
                         const InternalItemType& item,
                         bool rotated,
                         int64_t du,
                         int64_t dv,
                         int64_t uLo,
                         int64_t uHi,
                         int64_t vLo,
                         int64_t vHi,
                         const CollidingDefects& colliding,
                         int64_t& ioU,
                         int64_t& ioV) {
    int64_t pw = rotated ? item.h : item.w;
    int64_t ph = rotated ? item.w : item.h;
    int64_t anchorX = rotated ? item.patternAnchorX90 : item.patternAnchorX0;
    int64_t anchorY = rotated ? item.patternAnchorY90 : item.patternAnchorY0;
    int64_t tol = std::max<int64_t>(0, item.patternTolerance);

    int64_t maxU = uHi - du;
    int64_t maxV = vHi - dv;
    int64_t u = ioU;

    if (item.patternMatchX && item.patternPeriodX > 0) {
        if (!ctx.transposed) {
            u = snapLocalCoordForward(u, maxU, pw, ctx.req.rightOrigin, ctx.req.rollW, 0,
                                      anchorX, item.patternPhaseX, item.patternPeriodX, tol);
        }
    }
    if (item.patternMatchY && item.patternPeriodY > 0 && ctx.transposed) {
        u = snapLocalCoordForward(u, maxU, ph, ctx.req.mirrorY, ctx.req.physicalRollH, ctx.req.trimStart,
                                  anchorY, item.patternPhaseY, item.patternPeriodY, tol);
    }
    if (u < uLo || u > maxU) return false;

    int64_t v = ioV;
    for (int iter = 0; iter < 8; ++iter) {
        if (item.patternMatchY && item.patternPeriodY > 0 && !ctx.transposed) {
            v = snapLocalCoordForward(v, maxV, ph, ctx.req.mirrorY, ctx.req.physicalRollH, ctx.req.trimStart,
                                      anchorY, item.patternPhaseY, item.patternPeriodY, tol);
        }
        if (item.patternMatchX && item.patternPeriodX > 0 && ctx.transposed) {
            v = snapLocalCoordForward(v, maxV, pw, ctx.req.rightOrigin, ctx.req.rollW, 0,
                                      anchorX, item.patternPhaseX, item.patternPeriodX, tol);
        }
        if (v < vLo || v > maxV) return false;

        const DefectUV* hit = firstOverlap(u, v, du, dv, colliding.data(), colliding.size());
        if (!hit) {
            int64_t lx = ctx.toLocalX(u, v);
            int64_t ly = ctx.toLocalY(u, v);
            if (item.patternMatchX && item.patternPeriodX > 0) {
                int64_t physX = ctx.req.rightOrigin ? (ctx.req.rollW - lx - pw) : lx;
                if (axisError(physX, anchorX, item.patternPhaseX, item.patternPeriodX) > tol) return false;
            }
            if (item.patternMatchY && item.patternPeriodY > 0) {
                int64_t physY = ctx.req.mirrorY ? (ctx.req.physicalRollH - ly - ph - ctx.req.trimStart) : (ly + ctx.req.trimStart);
                if (axisError(physY, anchorY, item.patternPhaseY, item.patternPeriodY) > tol) return false;
            }
            ioU = u;
            ioV = v;
            return true;
        }
        if (hit->v1 <= v) return false;
        v = hit->v1;
    }
    return false;
}

} // namespace

int64_t computeConsumedArea(const ProblemContext& ctx, const NodeFront& f) {
    int64_t pastPlates = f.v1Prev * ctx.U;
    int64_t pastStacks = (f.v1Curr - f.v1Prev) * f.u2Prev;
    int64_t currStackV = std::max<int64_t>(0, std::min(f.v3Curr, f.v1Curr) - f.v1Prev);
    int64_t currStack = currStackV * std::max<int64_t>(0, f.u2Curr - f.u2Prev);
    return pastPlates + pastStacks + currStack;
}

double evaluateGuide(const ProblemContext& ctx,
                     GuideRule rule,
                     int64_t itemArea,
                     int64_t wasteArea,
                     int32_t softHits,
                     const NodeFront& front,
                     const PlacedAction& action) {
    double softPenalty = static_cast<double>(softHits) * 1e9;
    double areaD = std::max(1.0, static_cast<double>(itemArea));
    double wasteRatio = static_cast<double>(wasteArea) / areaD;
    double plateArea = std::max(1.0, static_cast<double>(ctx.U) * static_cast<double>(ctx.V));

    switch (rule) {
        case GuideRule::WASTE_RATIO:
            return softPenalty + wasteRatio - 1e-4 * (areaD / plateArea);
        case GuideRule::LARGE_FIRST_WASTE: {
            double meanArea = areaD / std::max(1.0, static_cast<double>(ctx.totalDemandPieces));
            double actBonus = static_cast<double>(action.du) * static_cast<double>(action.dv) / std::max(1.0, ctx.avgItemArea);
            return softPenalty + wasteRatio - 0.015 * actBonus - 1e-4 * (meanArea / std::max(1.0, ctx.avgItemArea));
        }
        case GuideRule::COMPACT_FRONT: {
            double frontSpan = static_cast<double>(front.v1Curr) * static_cast<double>(ctx.U);
            double consumed = static_cast<double>(computeConsumedArea(ctx, front));
            double effWaste = static_cast<double>(wasteArea) + 0.08 * std::max(0.0, frontSpan - consumed);
            return softPenalty + effWaste / areaD - 1e-4 * (areaD / plateArea);
        }
        case GuideRule::EFFICIENCY_LOOKAHEAD: {
            double depthBonus = (action.depth == 3) ? -0.012 : ((action.depth == 2) ? -0.004 : 0.0);
            return softPenalty + wasteRatio + depthBonus - 1e-4 * (areaD / plateArea);
        }
    }
    return softPenalty + wasteRatio;
}

bool findValidPlacement(const ProblemContext& ctx,
                        const InternalItemType& item,
                        bool rotated,
                        int64_t du,
                        int64_t dv,
                        int64_t uLo,
                        int64_t uHi,
                        int64_t vLo,
                        int64_t vHi,
                        bool avoidAllDefects,
                        int64_t& outU,
                        int64_t& outV) {
    int64_t effULo = std::max(uLo, ctx.transposed ? ctx.uTrimLo : std::max(ctx.uTrimLo, item.minX));
    int64_t effUHi = std::min(uHi, ctx.transposed ? ctx.uTrimHi : std::min(ctx.uTrimHi, item.maxX));
    int64_t effVLo = std::max(vLo, ctx.transposed ? std::max(ctx.vTrimLo, item.minX) : ctx.vTrimLo);
    int64_t effVHi = std::min(vHi, ctx.transposed ? std::min(ctx.vTrimHi, item.maxX) : ctx.vTrimHi);

    if (effUHi - effULo < du || effVHi - effVLo < dv) {
        return false;
    }

    const auto& defs = avoidAllDefects ? item.allDefects : item.hardDefects;
    if (!item.hasPattern() && !overlapsAny(effULo, effVLo, du, dv, defs.data(), defs.size())) {
        outU = effULo;
        outV = effVLo;
        return true;
    }

    CollidingDefects colliding;
    for (const auto& d : defs) {
        if (effUHi > d.u0 && effULo < d.u1 && effVHi > d.v0 && effVLo < d.v1) {
            colliding.push_back(d);
        }
    }

    if (!item.hasPattern() && colliding.empty()) {
        outU = effULo;
        outV = effVLo;
        return true;
    }

    std::array<int64_t, 64> candU{};
    std::array<int64_t, 64> candV{};
    int nU = 0;
    int nV = 0;
    candU[nU++] = effULo;
    candV[nV++] = effVLo;

    const DefectUV* collData = colliding.data();
    const size_t collSize = colliding.size();
    for (size_t ci = 0; ci < collSize; ++ci) {
        const auto& d = collData[ci];
        if (d.u1 > effULo && d.u1 + du <= effUHi && nU < 64) candU[nU++] = d.u1;
        if (d.v1 > effVLo && d.v1 + dv <= effVHi && nV < 64) candV[nV++] = d.v1;
    }
    std::sort(candU.begin(), candU.begin() + nU);
    nU = static_cast<int>(std::unique(candU.begin(), candU.begin() + nU) - candU.begin());
    std::sort(candV.begin(), candV.begin() + nV);
    nV = static_cast<int>(std::unique(candV.begin(), candV.begin() + nV) - candV.begin());

    for (int iv = 0; iv < nV; ++iv) {
        int64_t v0 = candV[iv];
        if (v0 + dv > effVHi) break;
        for (int iu = 0; iu < nU; ++iu) {
            int64_t u0 = candU[iu];
            if (u0 + du > effUHi) break;
            if (!item.hasPattern()) {
                if (!overlapsAny(u0, v0, du, dv, collData, collSize)) {
                    outU = u0;
                    outV = v0;
                    return true;
                }
            } else {
                int64_t cu = u0;
                int64_t cv = v0;
                if (checkPatternAndSnap(ctx, item, rotated, du, dv, effULo, effUHi, effVLo, effVHi, colliding, cu, cv)) {
                    outU = cu;
                    outV = cv;
                    return true;
                }
            }
        }
    }
    return false;
}

namespace {

void emitCandidateWithRepeat(const ProblemContext& ctx,
                             const SearchNode& parent,
                             int32_t parentIdx,
                             const std::vector<int>& remQty,
                             const OrientationOption& opt,
                             uint8_t depth,
                             int64_t uLo,
                             int64_t vLo,
                             int64_t pu,
                             int64_t pv,
                             bool softHit,
                             int repeatCount,
                             uint64_t groupSetMask,
                             uint64_t groupRotMask,
                             GuideRule guide,
                             int64_t bestNoSoftArea,
                             int64_t bestNoSoftMaxV,
                             int64_t remDemandArea,
                             std::vector<CandidateMove>& outMoves) {
    int64_t spanDv = static_cast<int64_t>(repeatCount) * opt.dv + static_cast<int64_t>(repeatCount - 1) * ctx.effSep;
    NodeFront nf = parent.front;
    if (depth == 3) {
        nf.v1Curr = std::max(nf.v1Curr, pv + spanDv);
        nf.u2Curr = std::max(nf.u2Curr, pu + opt.du);
        nf.v3Curr = pv + spanDv + ctx.effSep;
    } else if (depth == 2) {
        nf.v1Curr = std::max(nf.v1Curr, pv + spanDv);
        nf.u2Prev = pu;
        nf.u2Curr = pu + opt.du;
        nf.v3Curr = pv + spanDv + ctx.effSep;
    } else {
        nf.v1Prev = vLo;
        nf.v1Curr = pv + spanDv;
        nf.u2Prev = pu;
        nf.u2Curr = pu + opt.du;
        nf.v3Curr = pv + spanDv + ctx.effSep;
    }

    int64_t addArea = opt.area * static_cast<int64_t>(repeatCount);
    int64_t newItemArea = parent.itemArea + addArea;
    int64_t consumed = computeConsumedArea(ctx, nf);
    int64_t waste = std::max<int64_t>(0, consumed - newItemArea);
    int32_t newSoftHits = parent.softHits + (softHit ? 1 : 0);

    // Branch-and-bound upper bound pruning for clean solutions
    if (newSoftHits == 0 && bestNoSoftArea > 0) {
        if (bestNoSoftArea < ctx.totalDemandArea) {
            if (ctx.numKitGroups == 0) {
                int64_t freeBoardArea = std::max<int64_t>(0, ctx.U * ctx.V - consumed);
                int64_t nextRemDemand = remDemandArea - addArea;
                int64_t upperBound = newItemArea + std::min(freeBoardArea, nextRemDemand);
                if (upperBound <= bestNoSoftArea) {
                    return;
                }
            }
        } else if (nf.v1Curr >= bestNoSoftMaxV) {
            return;
        }
    }

    int oldQ = remQty[opt.itemIdx];
    int newQ = std::max(0, oldQ - repeatCount);
    uint64_t nextQtyHash = parent.qtyHash
        ^ splitMix64(static_cast<uint64_t>(opt.itemIdx + 1) * 1000003ULL + static_cast<uint64_t>(oldQ))
        ^ splitMix64(static_cast<uint64_t>(opt.itemIdx + 1) * 1000003ULL + static_cast<uint64_t>(newQ));

    CandidateMove mv;
    mv.parentIdx = parentIdx;
    mv.action = {opt.itemIdx, opt.rotated, depth, softHit, repeatCount, pu, pv, opt.du, opt.dv};
    mv.front = nf;
    mv.itemArea = newItemArea;
    mv.consumedArea = consumed;
    mv.wasteArea = waste;
    mv.totalPlaced = parent.totalPlaced + repeatCount;
    mv.softHits = newSoftHits;
    mv.qtyHash = nextQtyHash;
    mv.groupSetMask = groupSetMask;
    mv.groupRotMask = groupRotMask;

    uint64_t h = nextQtyHash;
    h ^= splitMix64(static_cast<uint64_t>(nf.v1Prev) * 1315423911ULL ^ static_cast<uint64_t>(nf.v1Curr));
    h ^= splitMix64(static_cast<uint64_t>(nf.u2Prev) * 2654435761ULL ^ static_cast<uint64_t>(nf.u2Curr));
    h ^= splitMix64(static_cast<uint64_t>(nf.v3Curr) ^ (static_cast<uint64_t>(newSoftHits) << 48));
    if (ctx.numOrientGroups > 0) {
        h ^= splitMix64(groupSetMask * 0x9e3779b97f4a7c15ULL ^ groupRotMask);
    }
    mv.layoutHash = h;
    mv.guideScore = evaluateGuide(ctx, guide, newItemArea, waste, newSoftHits, nf, mv.action)
                  - computeCommonEdgeGuideBonus(ctx, parent.front, mv.action)
                  + computeKitGuideAdjustment(ctx, remQty, opt.itemIdx, repeatCount);
    (void)uLo;
    outMoves.push_back(mv);
}

bool tryAddCandidate(const ProblemContext& ctx,
                     const SearchTreeArena& arena,
                     int32_t parentIdx,
                     const std::vector<int>& remQty,
                     const OrientationOption& opt,
                     uint8_t depth,
                     int64_t uLo,
                     int64_t uHi,
                     int64_t vLo,
                     int64_t vHi,
                     GuideRule guide,
                     int64_t bestNoSoftArea,
                     int64_t bestNoSoftMaxV,
                     int64_t remDemandArea,
                     std::vector<CandidateMove>& outMoves) {
    const SearchNode& parent = arena.node(parentIdx);
    const auto& item = ctx.items[opt.itemIdx];
    uint64_t nextSetMask = parent.groupSetMask;
    uint64_t nextRotMask = parent.groupRotMask;
    if (!checkAndApplyGroupPhase(ctx, arena, parentIdx, item.orientGroupIdx, opt.rotated, nextSetMask, nextRotMask)) {
        return false;
    }

    int64_t pu = 0, pv = 0;
    bool softHit = false;

    if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv, uLo, uHi, vLo, vHi, true, pu, pv)) {
        if (!item.hasSoftDefects) return false;
        if (!findValidPlacement(ctx, item, opt.rotated, opt.du, opt.dv, uLo, uHi, vLo, vHi, false, pu, pv)) {
            return false;
        }
        softHit = true;
    }

    // maxStages constraints
    if (ctx.maxStages == 1) {
        if (depth != 1 || pu != ctx.uTrimLo || opt.du != (ctx.uTrimHi - ctx.uTrimLo)) return false;
    } else if (ctx.maxStages == 2) {
        if (depth == 3) return false;
        if (depth == 1 && pv != vLo) return false;
        if (depth == 2 && (pv != parent.front.v1Prev || pv + opt.dv != parent.front.v1Curr)) return false;
    } else if (ctx.maxStages == 3) {
        if (depth == 3 && (pu != parent.front.u2Prev || pu + opt.du != parent.front.u2Curr)) return false;
    }

    emitCandidateWithRepeat(ctx, parent, parentIdx, remQty, opt, depth, uLo, vLo,
                            pu, pv, softHit, 1, nextSetMask, nextRotMask,
                            guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);

    // Macro batching along V inside the same 2-cut stack to shrink search tree depth for high-qty types
    if (!softHit && remQty[opt.itemIdx] >= 2 && !item.hasPattern() && ctx.maxStages >= 3
        && (ctx.totalDemandPieces >= 20 || remQty[opt.itemIdx] >= 4)) {
        int64_t effVHi = ctx.transposed ? std::min(vHi, std::min(ctx.vTrimHi, item.maxX)) : std::min(vHi, ctx.vTrimHi);
        int64_t stepV = opt.dv + ctx.effSep;
        if (stepV > 0 && effVHi - pv >= opt.dv) {
            int maxFit = static_cast<int>(1 + (effVHi - pv - opt.dv) / stepV);
            maxFit = std::min(maxFit, remQty[opt.itemIdx]);
            if (!item.allDefects.empty()) {
                for (const auto& d : item.allDefects) {
                    if (pu + opt.du > d.u0 && pu < d.u1 && d.v1 > pv) {
                        if (d.v0 <= pv + opt.dv) {
                            maxFit = 1;
                            break;
                        }
                        int capByDef = static_cast<int>(1 + (d.v0 - pv - opt.dv) / stepV);
                        maxFit = std::min(maxFit, capByDef);
                    }
                }
            }
            if (maxFit >= 2) {
                int plateFit = 0;
                if (depth == 3 && parent.front.v1Curr - pv >= opt.dv) {
                    plateFit = static_cast<int>(1 + (parent.front.v1Curr - pv - opt.dv) / stepV);
                    plateFit = std::min(plateFit, maxFit);
                    if (plateFit >= 2) {
                        emitCandidateWithRepeat(ctx, parent, parentIdx, remQty, opt, depth, uLo, vLo,
                                                pu, pv, false, plateFit, nextSetMask, nextRotMask,
                                                guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);
                    }
                }
                if (maxFit != plateFit) {
                    emitCandidateWithRepeat(ctx, parent, parentIdx, remQty, opt, depth, uLo, vLo,
                                            pu, pv, false, maxFit, nextSetMask, nextRotMask,
                                            guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);
                }
                if (maxFit >= 8) {
                    int halfFit = maxFit / 2;
                    if (halfFit >= 2 && halfFit != plateFit && halfFit != maxFit) {
                        emitCandidateWithRepeat(ctx, parent, parentIdx, remQty, opt, depth, uLo, vLo,
                                                pu, pv, false, halfFit, nextSetMask, nextRotMask,
                                                guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);
                    }
                }
            }
        }
    }
    return true;
}

void collectFilteredOptions(const ProblemContext& ctx,
                            const std::vector<int>& remQty,
                            int64_t targetDu,
                            int64_t targetDv,
                            uint8_t depth,
                            std::vector<int>& outOptIndices) {
    outOptIndices.clear();
    int activeCount = 0;
    for (int q : remQty) {
        if (q > 0) ++activeCount;
    }

    if (activeCount <= 35 || ctx.allOptions.size() <= 70) {
        for (int oi = 0; oi < static_cast<int>(ctx.allOptions.size()); ++oi) {
            if (remQty[ctx.allOptions[oi].itemIdx] > 0) {
                outOptIndices.push_back(oi);
            }
        }
        return;
    }

    // Large distinct-type acceleration: tight-fit binary search + top-area diversity
    if (depth == 3) {
        auto it = std::lower_bound(ctx.optByDuDesc.begin(), ctx.optByDuDesc.end(), targetDu,
                                   [&](int oi, int64_t val) { return ctx.allOptions[oi].du > val; });
        int picked = 0;
        for (; it != ctx.optByDuDesc.end() && picked < 14; ++it) {
            const auto& o = ctx.allOptions[*it];
            if (remQty[o.itemIdx] > 0) {
                outOptIndices.push_back(*it);
                ++picked;
            }
        }
    } else if (depth == 2) {
        auto it = std::lower_bound(ctx.optByDvDesc.begin(), ctx.optByDvDesc.end(), targetDv,
                                   [&](int oi, int64_t val) { return ctx.allOptions[oi].dv > val; });
        int picked = 0;
        for (; it != ctx.optByDvDesc.end() && picked < 16; ++it) {
            const auto& o = ctx.allOptions[*it];
            if (remQty[o.itemIdx] > 0) {
                outOptIndices.push_back(*it);
                ++picked;
            }
        }
    }

    int areaPicked = 0;
    int areaCap = (depth == 1) ? 14 : 8;
    for (int oi : ctx.optByAreaDesc) {
        if (remQty[ctx.allOptions[oi].itemIdx] > 0) {
            outOptIndices.push_back(oi);
            if (++areaPicked >= areaCap) break;
        }
    }
    if (depth == 1) {
        int dvPicked = 0;
        for (int oi : ctx.optByDvDesc) {
            if (remQty[ctx.allOptions[oi].itemIdx] > 0) {
                outOptIndices.push_back(oi);
                if (++dvPicked >= 8) break;
            }
        }
    }
    std::sort(outOptIndices.begin(), outOptIndices.end());
    outOptIndices.erase(std::unique(outOptIndices.begin(), outOptIndices.end()), outOptIndices.end());
}

} // namespace

void expandSearchNode(const ProblemContext& ctx,
                      const SearchTreeArena& arena,
                      int32_t nodeIdx,
                      const std::vector<int>& remQty,
                      GuideRule guide,
                      int64_t bestNoSoftArea,
                      int64_t bestNoSoftMaxV,
                      std::vector<int>& optScratch,
                      std::vector<CandidateMove>& outMoves) {
    const SearchNode& node = arena.node(nodeIdx);
    int64_t remDemandArea = std::max<int64_t>(0, ctx.totalDemandArea - node.itemArea);
    if (remDemandArea <= 0) return;

    // Depth 3: extend current 2-cut stack vertically
    if (node.totalPlaced > 0 && ctx.maxStages >= 3 && node.front.v3Curr < ctx.vTrimHi) {
        int64_t stackW = node.front.u2Curr - node.front.u2Prev;
        int64_t remHInPlate = std::max<int64_t>(0, node.front.v1Curr - node.front.v3Curr);
        collectFilteredOptions(ctx, remQty, stackW, remHInPlate, 3, optScratch);
        for (int oi : optScratch) {
            const auto& opt = ctx.allOptions[oi];
            if (ctx.maxStages == 3 && opt.du != stackW) continue;
            if (node.front.v3Curr + opt.dv > ctx.vTrimHi) continue;
            if (node.front.u2Prev + opt.du > ctx.uTrimHi) continue;
            tryAddCandidate(ctx, arena, nodeIdx, remQty, opt, 3,
                            node.front.u2Prev, ctx.uTrimHi, node.front.v3Curr, ctx.vTrimHi,
                            guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);
        }
    }

    // Depth 2: start new 2-cut stack in current 1-cut plate
    if (node.totalPlaced > 0 && ctx.maxStages >= 2) {
        int64_t uStart = node.front.u2Curr + ctx.effSep;
        if (uStart < ctx.uTrimHi) {
            int64_t plateH = node.front.v1Curr - node.front.v1Prev;
            collectFilteredOptions(ctx, remQty, ctx.uTrimHi - uStart, plateH, 2, optScratch);
            for (int oi : optScratch) {
                const auto& opt = ctx.allOptions[oi];
                if (uStart + opt.du > ctx.uTrimHi || node.front.v1Prev + opt.dv > ctx.vTrimHi) continue;
                if (ctx.maxStages == 2 && opt.dv != plateH) continue;
                tryAddCandidate(ctx, arena, nodeIdx, remQty, opt, 2,
                                uStart, ctx.uTrimHi, node.front.v1Prev, ctx.vTrimHi,
                                guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);
            }
        }
    }

    // Depth 1: start new 1-cut plate
    int64_t vStart = (node.totalPlaced == 0) ? ctx.vTrimLo : (node.front.v1Curr + ctx.effSep);
    if (vStart < ctx.vTrimHi) {
        collectFilteredOptions(ctx, remQty, ctx.uTrimHi - ctx.uTrimLo, ctx.vTrimHi - vStart, 1, optScratch);
        for (int oi : optScratch) {
            const auto& opt = ctx.allOptions[oi];
            if (opt.du > (ctx.uTrimHi - ctx.uTrimLo) || vStart + opt.dv > ctx.vTrimHi) continue;
            if (ctx.maxStages == 1 && opt.du != (ctx.uTrimHi - ctx.uTrimLo)) continue;
            tryAddCandidate(ctx, arena, nodeIdx, remQty, opt, 1,
                            ctx.uTrimLo, ctx.uTrimHi, vStart, ctx.vTrimHi,
                            guide, bestNoSoftArea, bestNoSoftMaxV, remDemandArea, outMoves);
        }
    }
}

} // namespace cutkernel::guillotine
