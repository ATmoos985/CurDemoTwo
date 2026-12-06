#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>

namespace cutkernel::irregular {

namespace {

void updateStripLengthContext(PreparedContext& subCtx, NfpCache& subNfp, int64_t newLen,
                              int64_t baseMinY64, int64_t baseMaxY64) {
    if (subCtx.req.preferBottom) {
        subCtx.minY64 = std::max(baseMinY64, baseMaxY64 - newLen);
        subCtx.maxY64 = baseMaxY64;
    } else {
        subCtx.matH64 = newLen;
        subCtx.matHMm = toMm(newLen);
        subCtx.maxY64 = std::min(baseMaxY64, newLen);
        if (subCtx.isRectMaterial && subCtx.matOuter.size() == 4) {
            subCtx.matOuter[2].y = newLen;
            subCtx.matOuter[3].y = newLen;
        }
    }
    subNfp.clearStaticIfp();
}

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

bool glsCompactStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::chrono::steady_clock::time_point deadline,
                     uint64_t seedBase, SharedBestStrip* sharedBest) {
    return glsCompactStrip(ctx, nfp, bestSol, deadline, seedBase, sharedBest, nullptr);
}

bool glsCompactStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::chrono::steady_clock::time_point deadline,
                     uint64_t seedBase, SharedBestStrip* sharedBest, const LaserModel* laser) {
    if (!bestSol.complete || bestSol.placements.empty()) return false;
    const bool laserActive = (laser && laser->active);
    if (laserActive && (laser->thermalActive || laser->leadInActive)) return false;
    bool improved = false;
    uint64_t seed = seedBase;

    int64_t minPossibleLen = ctx.minY64 + static_cast<int64_t>((bestSol.placedAreaMm2 / std::max(1.0, ctx.matWMm)) * SCALE);
    for (const auto& p : bestSol.placements) {
        int64_t hMin = std::numeric_limits<int64_t>::max();
        for (const auto& ori : ctx.itemTypes[p.typeIdx].orientations) hMin = std::min(hMin, ori.height64);
        minPossibleLen = std::max(minPossibleLen, ctx.minY64 + hMin);
    }

    if ((ctx.isStripMode || !laserActive) && !ctx.shouldStopAt(deadline - std::chrono::milliseconds(150))) {
        auto cand0 = bestSol.placements;
        compactDirectional(ctx, cand0, bestSol.usedLength64, std::chrono::steady_clock::now() + std::chrono::milliseconds(60));
        nfpSlideDownPass(ctx, cand0, bestSol.usedLength64, nfp, std::chrono::steady_clock::now() + std::chrono::milliseconds(80));
        int64_t len0 = computeUsedLength64(ctx, cand0);
        if (!laserActive && cand0.size() <= 48 && !ctx.shouldStopAt(deadline - std::chrono::milliseconds(80))) {
            orientFlipCompactionPass(ctx, cand0, len0, nfp,
                std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(55)));
            len0 = computeUsedLength64(ctx, cand0);
        }
        if (len0 < bestSol.usedLength64 && validateSolutionExact(ctx, cand0)) {
            bestSol.placements = std::move(cand0); bestSol.usedLength64 = len0; improved = true;
            publishSharedBest(sharedBest, bestSol);
            reportIrregularProgress(ctx, bestSol);
        }
    }

    PreparedContext subCtx = ctx;
    NfpCache subNfp(subCtx, &nfp, false);

    double stepRatio = (ctx.isStripMode || bestSol.placements.size() >= 24) ? 0.024 : 0.0625;
    int bandPhase = static_cast<int>(seedBase % 3);
    int noImprove = 0;
    const int maxNoImprove = (!ctx.isStripMode && ctx.totalRequested <= 20) ? 5 : (ctx.isStripMode ? 14 : 9);
    int64_t lastGlobalRefLen = bestSol.usedLength64;
    while (!ctx.shouldStopAt(deadline)) {
        syncSharedBest(sharedBest, bestSol);
        if (bestSol.usedLength64 <= minPossibleLen) break;
        if (bestSol.usedLength64 < lastGlobalRefLen) {
            lastGlobalRefLen = bestSol.usedLength64;
            noImprove = 0;
        }
        int64_t globalRefLen = bestSol.usedLength64;
        int64_t delta = std::max<int64_t>(50, static_cast<int64_t>(globalRefLen * stepRatio));
        int64_t rawTarget = std::max(minPossibleLen, globalRefLen - delta);
        int64_t targetLen = (delta >= 2000 && rawTarget < globalRefLen - 1000)
            ? std::min(globalRefLen - 500, ((rawTarget + 999) / 1000) * 1000)
            : rawTarget;
        if (targetLen >= globalRefLen - 20) break;
        if (sharedBest && targetLen >= sharedBest->bestLen64.load(std::memory_order_relaxed)) {
            syncSharedBest(sharedBest, bestSol);
            continue;
        }

        bool resolved = false;
        int64_t resolvedLen = targetLen;
        std::vector<PlacementState> cand;
        updateStripLengthContext(subCtx, subNfp, targetLen, ctx.minY64, ctx.maxY64);

        std::vector<PlacementState> nearCompleteSeed;
        {
            std::vector<PlacementState> kept;
            std::vector<PieceOrderEntry> removedOrder;
            int64_t origRemovedMinY = std::numeric_limits<int64_t>::max(), maxRemH = 0;
            bool isTopBandRuin = false;
            size_t totalN = bestSol.placements.size();
            const bool pb = ctx.req.preferBottom;
            const int64_t floorY = std::max(ctx.minY64, ctx.maxY64 - targetLen);
            if (bandPhase % 3 == 0 && totalN <= 40) {
                if (pb) {
                    int64_t ruinCutoff = floorY + std::max<int64_t>(26000, delta * 5);
                    for (const auto& p : bestSol.placements) {
                        if (p.exactBbox.minY < ruinCutoff) removedOrder.push_back({p.typeIdx, p.oriIdx});
                        else kept.push_back(p);
                    }
                } else {
                    int64_t ruinCutoff = targetLen - std::max<int64_t>(26000, delta * 5);
                    for (const auto& p : bestSol.placements) {
                        if (p.exactBbox.maxY > ruinCutoff) removedOrder.push_back({p.typeIdx, p.oriIdx});
                        else kept.push_back(p);
                    }
                }
            } else if (bandPhase % 3 != 2 || totalN > 40) {
                isTopBandRuin = !pb;
                std::vector<size_t> byY(totalN);
                std::iota(byY.begin(), byY.end(), 0);
                std::sort(byY.begin(), byY.end(), [&](size_t a, size_t b) {
                    return pb ? (bestSol.placements[a].exactBbox.minY > bestSol.placements[b].exactBbox.minY)
                              : (bestSol.placements[a].exactBbox.maxY < bestSol.placements[b].exactBbox.maxY);
                });
                size_t minKeep = (totalN > 36) ? (totalN - std::min<size_t>(24, totalN / 2)) : (totalN * 35 / 100);
                size_t maxKeep = (totalN > 36) ? (totalN - std::min<size_t>(10, totalN / 4)) : (totalN * 70 / 100);
                size_t keepN = minKeep + static_cast<size_t>(seed % std::max<size_t>(1, maxKeep - minKeep + 1));
                for (size_t k = 0; k < totalN; ++k) {
                    const auto& p = bestSol.placements[byY[k]];
                    bool inTarget = pb ? (p.exactBbox.minY >= floorY) : (p.exactBbox.maxY <= targetLen);
                    if (k < keepN && inTarget) kept.push_back(p);
                    else {
                        removedOrder.push_back({p.typeIdx, p.oriIdx});
                        origRemovedMinY = std::min(origRemovedMinY, p.exactBbox.minY);
                        maxRemH = std::max(maxRemH, p.exactBbox.height());
                    }
                }
            } else {
                int64_t bandH = std::max<int64_t>(28000, targetLen / 3);
                int64_t baseY = pb ? floorY : ctx.minY64;
                int64_t y0 = baseY + static_cast<int64_t>(seed % static_cast<uint64_t>(std::max<int64_t>(1, targetLen - bandH / 2)));
                for (const auto& p : bestSol.placements) {
                    int64_t py1 = p.exactBbox.maxY, py0 = p.exactBbox.minY;
                    bool out = pb ? (py0 < floorY) : (py1 > targetLen);
                    if ((py1 >= y0 && py0 <= y0 + bandH) || out) removedOrder.push_back({p.typeIdx, p.oriIdx});
                    else kept.push_back(p);
                }
            }
            ++bandPhase;
            if (!removedOrder.empty() && kept.size() < bestSol.placements.size()) {
                compactDirectional(subCtx, kept, targetLen, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25)));
                std::mt19937_64 rng(seed);
                if (bandPhase % 4 == 0) {
                    std::sort(removedOrder.begin(), removedOrder.end(), [&](const auto& a, const auto& b) {
                        return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea;
                    });
                } else {
                    std::shuffle(removedOrder.begin(), removedOrder.end(), rng);
                    for (auto& e : removedOrder) {
                        e.preferredOri = static_cast<int>(rng() % ctx.itemTypes[e.typeIdx].orientations.size());
                    }
                }
                if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(subCtx, removedOrder, &kept);
                static constexpr PlacementMode PMS[4] = {
                    PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::MIN_BBOX, PlacementMode::COMPACT_GRAVITY, PlacementMode::LEFT_BOTTOM
                };
                PlacementMode pm = PMS[bandPhase % 4];
                bool greedyAng = (bandPhase % 3 != 0);

                if (isTopBandRuin && totalN >= 60 && ctx.isRectMaterial && origRemovedMinY < targetLen) {
                    int64_t winFloorY = std::max(ctx.minY64, origRemovedMinY - std::max<int64_t>(maxRemH / 2, 4500));
                    if (winFloorY > ctx.minY64 + 5000 && winFloorY < targetLen - maxRemH) {
                        std::vector<PlacementState> belowFloor, inWin;
                        belowFloor.reserve(kept.size()); inWin.reserve(kept.size());
                        for (const auto& p : kept) {
                            if (p.collBbox.maxY < winFloorY - ctx.gapFullPad64 - 20) belowFloor.push_back(p);
                            else inWin.push_back(p);
                        }
                        if (belowFloor.size() >= 15) {
                            PreparedContext winCtx = subCtx;
                            winCtx.minY64 = winFloorY;
                            NfpCache winNfp(winCtx, &nfp, false);
                            auto winSol = constructNfpPartial(winCtx, winNfp, inWin, removedOrder, pm, greedyAng, true,
                                std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(45)), seed);
                            if (winSol.placements.size() == inWin.size() + removedOrder.size()) {
                                cand = std::move(belowFloor);
                                cand.insert(cand.end(), winSol.placements.begin(), winSol.placements.end());
                                if (validateSolutionExact(subCtx, cand)) resolved = true;
                                else cand.clear();
                            }
                        }
                    }
                }
                if (!resolved && (!sharedBest || targetLen < sharedBest->bestLen64.load(std::memory_order_relaxed))) {
                    int64_t recMs = (totalN >= 80) ? 65 : 110;
                    auto recSol = constructNfpPartial(subCtx, subNfp, kept, removedOrder, pm, greedyAng, true,
                        std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(recMs)), seed);
                    if (static_cast<int>(recSol.placements.size()) == ctx.totalRequested) {
                        cand = std::move(recSol.placements); resolved = true;
                    } else if (static_cast<int>(recSol.placements.size()) + 3 >= ctx.totalRequested && !recSol.placements.empty()) {
                        std::vector<int> placedCnt(ctx.itemTypes.size(), 0);
                        for (const auto& p : recSol.placements) placedCnt[p.typeIdx]++;
                        nearCompleteSeed = std::move(recSol.placements);
                        for (int ti = 0; ti < static_cast<int>(ctx.itemTypes.size()); ++ti) {
                            while (placedCnt[ti] < ctx.itemTypes[ti].qty) {
                                const auto& item = ctx.itemTypes[ti];
                                int fixedDeg = resolveGroupFixedAngle(subCtx, nearCompleteSeed, nearCompleteSeed.size(), ti);
                                int oi = static_cast<int>(rng() % item.orientations.size());
                                if (fixedDeg >= 0) {
                                    for (int r = 0; r < static_cast<int>(item.orientations.size()); ++r) {
                                        if (normAngleDeg(item.orientations[r].angleDeg) == fixedDeg) { oi = r; break; }
                                    }
                                }
                                const auto& ori = item.orientations[oi];
                                int64_t minX, maxX, minY, maxY;
                                if (!oriDomainBounds(subCtx, item, ori, targetLen, minX, maxX, minY, maxY)) break;
                                int64_t rx = snapCoordI64(item, ori, minX + static_cast<int64_t>(rng() % static_cast<uint64_t>(maxX - minX + 1)), true, minX, maxX);
                                int64_t ry = snapCoordI64(item, ori, minY + static_cast<int64_t>(rng() % static_cast<uint64_t>(maxY - minY + 1)), false, minY, maxY);
                                PlacementState ps{static_cast<int>(nearCompleteSeed.size()), ti, oi, rx, ry, {}, {}};
                                updatePlacementBox(ctx, ps);
                                nearCompleteSeed.push_back(ps);
                                placedCnt[ti]++;
                            }
                        }
                    }
                }
            }
        }

        if (!resolved && ctx.totalRequested <= 18 && !ctx.isStripMode && !ctx.shouldStopAt(deadline)) {
            SolutionState gaWinSol;
            auto gaWinDead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(900));
            if (runWindowGaSearch(subCtx, subNfp, gaWinSol, seed + 17, gaWinDead)) {
                cand = std::move(gaWinSol.placements); resolved = true;
            }
        }

        if (!resolved && !ctx.shouldStopAt(deadline) &&
            (!sharedBest || targetLen < sharedBest->bestLen64.load(std::memory_order_relaxed))) {
            if (static_cast<int>(nearCompleteSeed.size()) == ctx.totalRequested) {
                cand = std::move(nearCompleteSeed);
            } else {
                cand = bestSol.placements;
                for (auto& p : cand) {
                    const auto& item = ctx.itemTypes[p.typeIdx]; const auto& ori = item.orientations[p.oriIdx];
                    if (ctx.req.preferBottom) {
                        int64_t floorY = std::max(ctx.minY64, ctx.maxY64 - targetLen);
                        int64_t minY = floorY - ori.exactBbox.minY;
                        int64_t maxY = ctx.maxY64 - ori.exactBbox.maxY;
                        if (p.y64 < minY && minY <= maxY) {
                            p.y64 = snapCoordI64(item, ori, minY, false, minY, maxY);
                        }
                    } else {
                        int64_t maxY = std::min(targetLen, ctx.maxY64) - ori.exactBbox.maxY;
                        int64_t minY = ctx.minY64 - ori.exactBbox.minY;
                        if (p.y64 > maxY && minY <= maxY) {
                            p.y64 = snapCoordI64(item, ori, maxY, false, minY, maxY);
                        }
                    }
                    updatePlacementBox(ctx, p);
                }
            }
            int64_t glsMs = (ctx.isStripMode || bestSol.placements.size() >= 24) ? (bestSol.placements.size() >= 80 ? 115 : 175) : 280;
            if (tryResolveOverlapGls(subCtx, cand, targetLen, seed++,
                    std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(glsMs)), &subNfp)) {
                resolved = true;
            } else if (!ctx.shouldStopAt(deadline) && globalRefLen - targetLen > 400) {
                int64_t midLen = targetLen + (globalRefLen - targetLen) * 45 / 100;
                updateStripLengthContext(subCtx, subNfp, midLen, ctx.minY64, ctx.maxY64);
                if (tryResolveOverlapGls(subCtx, cand, midLen, seed++,
                        std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(130)), &subNfp)) {
                    resolved = true; resolvedLen = midLen;
                }
            }
        }
        if (resolved) {
            compactDirectional(ctx, cand, resolvedLen, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(45)));
            if (ctx.isStripMode || !laserActive) {
                nfpSlideDownPass(ctx, cand, resolvedLen, nfp, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(60)));
            }
            int64_t newLen = computeUsedLength64(ctx, cand);
            if (newLen < bestSol.usedLength64 && validateSolutionExact(ctx, cand)) {
                bestSol.placements = std::move(cand); bestSol.usedLength64 = newLen; improved = true;
                lastGlobalRefLen = newLen;
                noImprove = 0;
                publishSharedBest(sharedBest, bestSol);
                reportIrregularProgress(ctx, bestSol);
                stepRatio = std::min(0.045, std::max(0.012, stepRatio * 1.1));
                continue;
            }
        }
        if (++noImprove >= maxNoImprove) break;
        stepRatio *= 0.65;
        if (stepRatio < 0.002) stepRatio = 0.022;
    }
    return improved;
}

} // namespace cutkernel::irregular
