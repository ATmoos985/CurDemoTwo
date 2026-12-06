#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <vector>

namespace cutkernel::irregular {

namespace {

bool tryFastInPlaceOriFlip(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                           DynamicPlacementGrid& grid, bool useGrid, size_t idx,
                           int64_t maxLen64, NfpCache& nfp, int fixedDeg) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    int numOri = static_cast<int>(item.orientations.size());
    if (numOri <= 1) return false;

    const bool pb = ctx.req.preferBottom;
    const int origOri = ps[idx].oriIdx;
    int64_t bestEdge = pb ? ps[idx].exactBbox.minY : ps[idx].exactBbox.maxY;
    int bestOri = origOri;
    int64_t bestX = ps[idx].x64, bestY = ps[idx].y64;
    bool improved = false;

    for (int oi = 0; oi < numOri; ++oi) {
        if (oi == origOri) continue;
        const auto& ori = item.orientations[oi];
        if (fixedDeg >= 0 && normAngleDeg(ori.angleDeg) != fixedDeg) continue;
        int64_t minX, maxX, minY, maxY;
        if (!oriDomainBounds(ctx, item, ori, maxLen64, minX, maxX, minY, maxY)) continue;

        int64_t lastX = std::numeric_limits<int64_t>::min(), lastY = lastX;
        auto tryPt = [&](int64_t cx, int64_t cy) {
            int64_t sx = snapCoordI64(item, ori, cx, true, minX, maxX);
            int64_t sy = snapCoordI64(item, ori, cy, false, minY, maxY);
            int64_t candEdge = pb ? (sy + ori.exactBbox.minY) : (sy + ori.exactBbox.maxY);
            if (pb ? (candEdge <= bestEdge) : (candEdge >= bestEdge)) return;
            if (std::abs(sx - lastX) <= 1 && std::abs(sy - lastY) <= 1) return;
            lastX = sx; lastY = sy;
            bool ok = useGrid ? isValidMoveInStateGrid(ctx, ps, grid, idx, oi, sx, sy, maxLen64, 0.0)
                              : isValidMoveInState(ctx, ps, idx, oi, sx, sy, maxLen64, 0.0);
            if (ok) {
                bestEdge = candEdge; bestOri = oi; bestX = sx; bestY = sy; improved = true;
            }
        };

        tryPt(ps[idx].x64, ps[idx].y64);
        tryPt(ps[idx].x64, ps[idx].y64 + (pb ? 1 : -1) * std::max<int64_t>(0, ori.height64 / 4));
        tryPt(minX, pb ? maxY : minY);
        for (size_t j = 0; j < ps.size(); ++j) {
            if (j == idx) continue;
            if (pb ? (ps[j].exactBbox.maxY <= bestEdge - 200) : (ps[j].exactBbox.minY >= bestEdge + 200)) continue;
            const auto& pj = ps[j];
            const auto& entry = nfp.getOuterNfpEntry(pj.typeIdx, pj.oriIdx, ps[idx].typeIdx, oi);
            if (entry.paths.empty()) continue;
            if (pb ? (pj.y64 + entry.totalBbox.maxY + ori.exactBbox.minY <= bestEdge)
                   : (pj.y64 + entry.totalBbox.minY + ori.exactBbox.maxY >= bestEdge)) continue;
            if (pj.y64 + entry.totalBbox.maxY < minY - 10 || pj.y64 + entry.totalBbox.minY > maxY + 10) continue;
            if (pj.x64 + entry.totalBbox.maxX < minX - 10 || pj.x64 + entry.totalBbox.minX > maxX + 10) continue;
            for (const auto& ring : entry.paths) {
                size_t rn = ring.size();
                size_t step = (rn <= 24) ? 1 : std::max<size_t>(1, rn / 16);
                for (size_t vi = 0; vi < rn; vi += step) {
                    int64_t vx = ring[vi].x + pj.x64, vy = ring[vi].y + pj.y64;
                    int64_t vEdge = pb ? (vy + ori.exactBbox.minY) : (vy + ori.exactBbox.maxY);
                    if (pb ? (vEdge > bestEdge) : (vEdge < bestEdge)) tryPt(vx, vy);
                    const auto& nextP = ring[(vi + 1) % rn];
                    int64_t mx = (ring[vi].x + nextP.x) / 2 + pj.x64;
                    int64_t my = (ring[vi].y + nextP.y) / 2 + pj.y64;
                    int64_t mEdge = pb ? (my + ori.exactBbox.minY) : (my + ori.exactBbox.maxY);
                    if (pb ? (mEdge > bestEdge) : (mEdge < bestEdge)) tryPt(mx, my);
                }
            }
        }
    }

    if (improved) {
        ps[idx].oriIdx = bestOri; ps[idx].x64 = bestX; ps[idx].y64 = bestY;
        updatePlacementBox(ctx, ps[idx]);
        int64_t slideDy = pb ? 1 : -1;
        if (useGrid) {
            grid.update(idx, ps[idx].collBbox);
            binarySlideOneGrid(ctx, ps, grid, idx, 0, slideDy, maxLen64, 0.0);
        } else {
            binarySlideOne(ctx, ps, idx, 0, slideDy, maxLen64, 0.0);
        }
    }
    return improved;
}

} // namespace

void nfpSlideDownPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                      int64_t maxLen64, NfpCache& nfp,
                      std::chrono::steady_clock::time_point deadline) {
    if (ps.empty()) return;
    const bool pb = ctx.req.preferBottom;
    DynamicPlacementGrid grid;
    const bool useGrid = (ps.size() >= 12);
    if (useGrid) grid.build(ps, ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, pb ? ctx.maxY64 : maxLen64);

    std::vector<size_t> order(ps.size());
    std::iota(order.begin(), order.end(), 0);
    const size_t limit = std::min<size_t>(ps.size(), 36);
    const int maxRounds = 1;

    for (int round = 0; round < maxRounds && !ctx.shouldStopAt(deadline); ++round) {
        int64_t prevUsedLen = computeUsedLength64(ctx, ps);
        bool anyMoved = false;
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            return pb ? (ps[a].exactBbox.minY < ps[b].exactBbox.minY)
                      : (ps[a].exactBbox.maxY > ps[b].exactBbox.maxY);
        });

        for (size_t k = 0; k < limit && !ctx.shouldStopAt(deadline); ++k) {
            size_t idx = order[k];
            const auto& item = ctx.itemTypes[ps[idx].typeIdx];
            int numOri = static_cast<int>(item.orientations.size());
            int fixedDeg = resolveGroupFixedAngle(ctx, ps, idx, ps[idx].typeIdx);
            int64_t bestEdge = pb ? ps[idx].exactBbox.minY : ps[idx].exactBbox.maxY;
            int bestOri = ps[idx].oriIdx;
            int64_t bestX = ps[idx].x64, bestY = ps[idx].y64;
            bool improved = false;

            for (int oi = 0; oi < numOri; ++oi) {
                const auto& ori = item.orientations[oi];
                if (fixedDeg >= 0 && normAngleDeg(ori.angleDeg) != fixedDeg) continue;
                int64_t minX, maxX, minY, maxY;
                if (!oriDomainBounds(ctx, item, ori, maxLen64, minX, maxX, minY, maxY)) continue;
                int64_t lastTriedX = std::numeric_limits<int64_t>::min(), lastTriedY = lastTriedX;
                auto tryPt = [&](int64_t cx, int64_t cy) {
                    int64_t sx = snapCoordI64(item, ori, cx, true, minX, maxX);
                    int64_t sy = snapCoordI64(item, ori, cy, false, minY, maxY);
                    int64_t candEdge = pb ? (sy + ori.exactBbox.minY) : (sy + ori.exactBbox.maxY);
                    if (pb ? (candEdge <= bestEdge) : (candEdge >= bestEdge)) return;
                    if (std::abs(sx - lastTriedX) <= 1 && std::abs(sy - lastTriedY) <= 1) return;
                    lastTriedX = sx; lastTriedY = sy;
                    bool ok = useGrid ? isValidMoveInStateGrid(ctx, ps, grid, idx, oi, sx, sy, maxLen64, 0.0)
                                      : isValidMoveInState(ctx, ps, idx, oi, sx, sy, maxLen64, 0.0);
                    if (ok) {
                        bestEdge = candEdge; bestOri = oi; bestX = sx; bestY = sy; improved = true;
                    }
                };
                tryPt(minX, pb ? maxY : minY);
                tryPt(maxX, pb ? maxY : minY);
                for (size_t j = 0; j < ps.size(); ++j) {
                    if (j == idx) continue;
                    if (pb ? (ps[j].exactBbox.maxY <= bestEdge - 200) : (ps[j].exactBbox.minY >= bestEdge + 200)) continue;
                    const auto& pj = ps[j];
                    const auto& entry = nfp.getOuterNfpEntry(pj.typeIdx, pj.oriIdx, ps[idx].typeIdx, oi);
                    if (entry.paths.empty()) continue;
                    if (pb ? (pj.y64 + entry.totalBbox.maxY + ori.exactBbox.minY <= bestEdge)
                           : (pj.y64 + entry.totalBbox.minY + ori.exactBbox.maxY >= bestEdge)) continue;
                    if (pj.y64 + entry.totalBbox.maxY < minY - 10 || pj.y64 + entry.totalBbox.minY > maxY + 10) continue;
                    if (pj.x64 + entry.totalBbox.maxX < minX - 10 || pj.x64 + entry.totalBbox.minX > maxX + 10) continue;
                    for (const auto& ring : entry.paths) {
                        size_t rn = ring.size();
                        size_t step = (rn <= 32) ? 1 : std::max<size_t>(1, rn / 20);
                        for (size_t vi = 0; vi < rn; vi += step) {
                            int64_t vx = ring[vi].x + pj.x64, vy = ring[vi].y + pj.y64;
                            int64_t vEdge = pb ? (vy + ori.exactBbox.minY) : (vy + ori.exactBbox.maxY);
                            if (pb ? (vEdge > bestEdge) : (vEdge < bestEdge)) tryPt(vx, vy);
                            const auto& nextP = ring[(vi + 1) % rn];
                            int64_t mx = (ring[vi].x + nextP.x) / 2 + pj.x64;
                            int64_t my = (ring[vi].y + nextP.y) / 2 + pj.y64;
                            int64_t mEdge = pb ? (my + ori.exactBbox.minY) : (my + ori.exactBbox.maxY);
                            if (pb ? (mEdge > bestEdge) : (mEdge < bestEdge)) tryPt(mx, my);
                        }
                    }
                }
            }
            if (improved) {
                ps[idx].oriIdx = bestOri; ps[idx].x64 = bestX; ps[idx].y64 = bestY;
                updatePlacementBox(ctx, ps[idx]);
                int64_t slideDy = pb ? 1 : -1;
                if (useGrid) {
                    grid.update(idx, ps[idx].collBbox);
                    binarySlideOneGrid(ctx, ps, grid, idx, 0, slideDy, maxLen64, 0.0);
                } else {
                    binarySlideOne(ctx, ps, idx, 0, slideDy, maxLen64, 0.0);
                }
                anyMoved = true;
            }
        }
        if (!anyMoved || computeUsedLength64(ctx, ps) >= prevUsedLen) break;
    }
}

bool orientFlipCompactionPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                              int64_t& ioUsedLen64, NfpCache& nfp,
                              std::chrono::steady_clock::time_point deadline) {
    if (ps.empty() || ctx.numOrientGroups > 0 || ctx.shouldStopAt(deadline)) {
        return false;
    }
    bool anyMultiOri = false;
    for (const auto& p : ps) {
        if (ctx.itemTypes[p.typeIdx].orientations.size() > 1) { anyMultiOri = true; break; }
    }
    if (!anyMultiOri) return false;

    const bool pb = ctx.req.preferBottom;
    bool overallImproved = false;
    DynamicPlacementGrid grid;
    const bool useGrid = (ps.size() >= 12);
    if (useGrid) grid.build(ps, ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, pb ? ctx.maxY64 : ioUsedLen64);

    for (int pass = 0; pass < 3 && !ctx.shouldStopAt(deadline); ++pass) {
        bool passImproved = false;
        std::vector<size_t> order(ps.size());
        std::iota(order.begin(), order.end(), 0);
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            return pb ? (ps[a].exactBbox.minY < ps[b].exactBbox.minY)
                      : (ps[a].exactBbox.maxY > ps[b].exactBbox.maxY);
        });

        // Layer 1 (large N): fast zero-Clipper in-place flip + NFP contact slide (reserve budget for Layer 2)
        if (ps.size() > 48) {
            auto l1Dead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40));
            size_t fastLimit = std::min<size_t>(order.size(), 16);
            for (size_t k = 0; k < fastLimit && !ctx.shouldStopAt(l1Dead); ++k) {
                size_t idx = order[k];
                if (tryFastInPlaceOriFlip(ctx, ps, grid, useGrid, idx, ioUsedLen64, nfp, -1)) {
                    int64_t newLen = computeUsedLength64(ctx, ps);
                    if (newLen < ioUsedLen64) {
                        ioUsedLen64 = newLen;
                        passImproved = true;
                        overallImproved = true;
                    }
                }
            }
            if (passImproved) continue;
        }

        // Layer 2: local Y-window NFP re-pack flip
        size_t limit = std::min<size_t>(order.size(), 12);
        for (size_t k = 0; k < limit && !ctx.shouldStopAt(deadline); ++k) {
            size_t idx = order[k];
            const auto& item = ctx.itemTypes[ps[idx].typeIdx];
            int numOri = static_cast<int>(item.orientations.size());
            if (numOri <= 1) continue;
            const int origOri = ps[idx].oriIdx;
            const IRect targetBox = ps[idx].exactBbox;

            std::vector<size_t> liftAbove;
            for (size_t j = 0; j < ps.size(); ++j) {
                if (j == idx) continue;
                const auto& jb = ps[j].exactBbox;
                if (jb.minY >= targetBox.minY && jb.maxX > targetBox.minX - 200 && jb.minX < targetBox.maxX + 200 &&
                    jb.maxY >= targetBox.maxY - 2000) {
                    liftAbove.push_back(j);
                }
            }
            std::sort(liftAbove.begin(), liftAbove.end(), [&](size_t a, size_t b) {
                return ps[a].exactBbox.maxY > ps[b].exactBbox.maxY;
            });
            if (liftAbove.size() > 2) liftAbove.resize(2);

            for (int variant = 0; variant < (liftAbove.empty() ? 1 : 2) && !ctx.shouldStopAt(deadline); ++variant) {
                std::vector<uint8_t> dropped(ps.size(), 0);
                dropped[idx] = 1;
                std::vector<PieceOrderEntry> upperTail;
                if (variant == 1) {
                    for (size_t lj : liftAbove) {
                        dropped[lj] = 1;
                        upperTail.push_back({ps[lj].typeIdx, ps[lj].oriIdx});
                    }
                    std::sort(upperTail.begin(), upperTail.end(), [&](const PieceOrderEntry& a, const PieceOrderEntry& b) {
                        return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea;
                    });
                }
                std::vector<PlacementState> prefix;
                prefix.reserve(ps.size());
                for (size_t j = 0; j < ps.size(); ++j) {
                    if (!dropped[j]) {
                        prefix.push_back(ps[j]);
                        prefix.back().instId = static_cast<int>(prefix.size()) - 1;
                    }
                }

                bool useWin = (ps.size() > 48 && ctx.isRectMaterial);
                int64_t winFloorY = ctx.minY64;
                std::vector<PlacementState> belowFloor, inWin;
                if (useWin) {
                    winFloorY = std::max(ctx.minY64, targetBox.minY - std::max<int64_t>(targetBox.height() * 2, 12000));
                    for (const auto& p : prefix) {
                        if (p.collBbox.maxY < winFloorY - ctx.gapFullPad64 - 20) belowFloor.push_back(p);
                        else inWin.push_back(p);
                    }
                    if (belowFloor.size() < 8) useWin = false;
                }

                for (int oi = 0; oi < numOri && !ctx.shouldStopAt(deadline); ++oi) {
                    if (oi == origOri) continue;
                    std::vector<PlacementState> candPlacements;
                    if (useWin) {
                        PreparedContext winCtx = ctx;
                        winCtx.minY64 = winFloorY;
                        NfpCache winNfp(winCtx, &nfp, false);
                        auto tryDead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25));
                        auto step1 = constructNfpPartial(winCtx, winNfp, inWin, {{ps[idx].typeIdx, oi}},
                                                         PlacementMode::MAX_CONTACT_LOCAL, false, true, tryDead, 0ULL, nullptr, nullptr);
                        if (step1.placements.size() != inWin.size() + 1) continue;
                        if (!upperTail.empty()) {
                            auto tryDead2 = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25));
                            step1 = constructNfpPartial(winCtx, winNfp, step1.placements, upperTail,
                                                        PlacementMode::MAX_CONTACT_LOCAL, true, true, tryDead2, 0ULL, nullptr, nullptr);
                        }
                        if (step1.placements.size() != inWin.size() + 1 + upperTail.size()) continue;
                        candPlacements = belowFloor;
                        candPlacements.insert(candPlacements.end(), step1.placements.begin(), step1.placements.end());
                    } else {
                        auto tryDead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25));
                        auto step1 = constructNfpPartial(ctx, nfp, prefix, {{ps[idx].typeIdx, oi}},
                                                         PlacementMode::MAX_CONTACT_LOCAL, false, true, tryDead, 0ULL, nullptr, nullptr);
                        if (step1.placements.size() != prefix.size() + 1) continue;
                        if (!upperTail.empty()) {
                            auto tryDead2 = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25));
                            step1 = constructNfpPartial(ctx, nfp, step1.placements, upperTail,
                                                        PlacementMode::MAX_CONTACT_LOCAL, true, true, tryDead2, 0ULL, nullptr, nullptr);
                        }
                        if (step1.placements.size() != ps.size()) continue;
                        candPlacements = std::move(step1.placements);
                    }
                    compactDirectional(ctx, candPlacements, ctx.maxY64,
                                       std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(15)));
                    int64_t tmpLen = computeUsedLength64(ctx, candPlacements);
                    nfpSlideDownPass(ctx, candPlacements, tmpLen, nfp,
                                     std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(20)));
                    int64_t newLen = computeUsedLength64(ctx, candPlacements);
                    if (newLen < ioUsedLen64 && validateSolutionExact(ctx, candPlacements)) {
                        for (size_t pi = 0; pi < candPlacements.size(); ++pi) {
                            candPlacements[pi].instId = static_cast<int>(pi);
                        }
                        ps = std::move(candPlacements);
                        ioUsedLen64 = newLen;
                        if (useGrid) grid.build(ps, ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, pb ? ctx.maxY64 : ioUsedLen64);
                        passImproved = true;
                        overallImproved = true;
                        break;
                    }
                }
                if (passImproved) break;
            }
            if (passImproved) break;
        }
        if (!passImproved) break;
    }
    return overallImproved;
}

} // namespace cutkernel::irregular
