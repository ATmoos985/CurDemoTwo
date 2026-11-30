#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>

namespace cutkernel::irregular {

namespace {

bool isValidSlideWithGrid(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                          const PlacementSpatialIndex& grid, size_t idx, int oriIdx,
                          int64_t nx, int64_t ny, int64_t maxLen64) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    const auto& ori = item.orientations[oriIdx];
    if (nx + ori.exactBbox.minX < item.minX64 || nx + ori.exactBbox.maxX > item.maxX64 ||
        ny + ori.exactBbox.minY < ctx.minY64 || ny + ori.exactBbox.maxY > std::min(maxLen64, ctx.maxY64) ||
        !isPlacementDomainFeasible(ctx, item, ori, nx, ny)) return false;
    double softPen = 0.0;
    if (obstacleCollisionPenalty(ctx, item, ori, nx, ny, &softPen) > 0.0 || softPen > 1e-6) return false;
    IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny, ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
    bool hit = false;
    grid.query(box, [&](size_t j) {
        if (hit || j == idx || !box.intersects(ps[j].collBbox, 0)) return;
        const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
        if (pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64) > 0.0) hit = true;
    });
    return !hit;
}

void updateStripLengthContext(PreparedContext& subCtx, NfpCache& subNfp, int64_t newLen, int64_t baseMaxY64) {
    subCtx.matH64 = newLen;
    subCtx.matHMm = toMm(newLen);
    subCtx.maxY64 = std::min(baseMaxY64, newLen);
    if (subCtx.isRectMaterial && subCtx.matOuter.size() == 4) {
        subCtx.matOuter[2].y = newLen;
        subCtx.matOuter[3].y = newLen;
    }
    subNfp.clearStaticIfp();
}

} // namespace

void nfpSlideDownPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                      int64_t maxLen64, NfpCache& nfp,
                      std::chrono::steady_clock::time_point deadline) {
    if (ps.empty()) return;
    PlacementSpatialIndex grid;
    const bool useGrid = (ps.size() >= 16);
    if (useGrid) grid.rebuild(ps);

    std::vector<size_t> order(ps.size());
    std::iota(order.begin(), order.end(), 0);
    std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
        return ps[a].exactBbox.maxY > ps[b].exactBbox.maxY;
    });
    size_t limit = std::min<size_t>(order.size(), ps.size() >= 80 ? 20 : 28);
    for (size_t k = 0; k < limit && !ctx.shouldStopAt(deadline); ++k) {
        size_t idx = order[k];
        const auto& item = ctx.itemTypes[ps[idx].typeIdx];
        int numOri = static_cast<int>(item.orientations.size());
        int fixedDeg = resolveGroupFixedAngle(ctx, ps, idx, ps[idx].typeIdx);
        int64_t bestMaxY = ps[idx].exactBbox.maxY;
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
                if (sy + ori.exactBbox.maxY >= bestMaxY) return;
                if (std::abs(sx - lastTriedX) <= 1 && std::abs(sy - lastTriedY) <= 1) return;
                lastTriedX = sx; lastTriedY = sy;
                bool ok = useGrid ? isValidSlideWithGrid(ctx, ps, grid, idx, oi, sx, sy, maxLen64)
                                  : isValidMoveInState(ctx, ps, idx, oi, sx, sy, maxLen64, 0.0);
                if (ok) {
                    bestMaxY = sy + ori.exactBbox.maxY; bestOri = oi; bestX = sx; bestY = sy; improved = true;
                }
            };
            tryPt(minX, minY);
            tryPt(maxX, minY);
            for (size_t j = 0; j < ps.size(); ++j) {
                if (j == idx) continue;
                if (ps[j].exactBbox.minY >= bestMaxY + 200) continue;
                const auto& pj = ps[j];
                const auto& entry = nfp.getOuterNfpEntry(pj.typeIdx, pj.oriIdx, ps[idx].typeIdx, oi);
                if (entry.paths.empty()) continue;
                if (pj.y64 + entry.totalBbox.minY + ori.exactBbox.maxY >= bestMaxY) continue;
                if (pj.y64 + entry.totalBbox.maxY < minY - 10) continue;
                for (const auto& ring : entry.paths) {
                    size_t rn = ring.size();
                    size_t step = (rn <= 32) ? 1 : std::max<size_t>(1, rn / 20);
                    for (size_t vi = 0; vi < rn; vi += step) {
                        int64_t vx = ring[vi].x + pj.x64, vy = ring[vi].y + pj.y64;
                        if (vy + ori.exactBbox.maxY < bestMaxY) tryPt(vx, vy);
                        const auto& nextP = ring[(vi + 1) % rn];
                        int64_t mx = (ring[vi].x + nextP.x) / 2 + pj.x64;
                        int64_t my = (ring[vi].y + nextP.y) / 2 + pj.y64;
                        if (my + ori.exactBbox.maxY < bestMaxY) tryPt(mx, my);
                    }
                }
            }
        }
        if (improved) {
            ps[idx].oriIdx = bestOri; ps[idx].x64 = bestX; ps[idx].y64 = bestY;
            updatePlacementBox(ctx, ps[idx]);
            binarySlideOne(ctx, ps, idx, 0, -1, maxLen64, 0.0);
            if (useGrid) grid.rebuild(ps);
        }
    }
}

bool orientFlipCompactionPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                              int64_t& ioUsedLen64, NfpCache& nfp,
                              std::chrono::steady_clock::time_point deadline) {
    if (!ctx.isStripMode || ps.empty() || ps.size() > 48 || ctx.numOrientGroups > 0 || ctx.shouldStopAt(deadline)) {
        return false;
    }
    bool anyMultiOri = false;
    for (const auto& p : ps) {
        if (ctx.itemTypes[p.typeIdx].orientations.size() > 1) { anyMultiOri = true; break; }
    }
    if (!anyMultiOri) return false;

    bool overallImproved = false;
    for (int pass = 0; pass < 3 && !ctx.shouldStopAt(deadline); ++pass) {
        bool passImproved = false;
        std::vector<size_t> order(ps.size());
        std::iota(order.begin(), order.end(), 0);
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            return ps[a].exactBbox.maxY > ps[b].exactBbox.maxY;
        });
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

                for (int oi = 0; oi < numOri && !ctx.shouldStopAt(deadline); ++oi) {
                    if (oi == origOri) continue;
                    auto tryDead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25));
                    auto step1 = constructNfpPartial(ctx, nfp, prefix, {{ps[idx].typeIdx, oi}},
                                                     PlacementMode::MAX_CONTACT_LOCAL, false, true, tryDead, 0ULL, nullptr, nullptr);
                    if (step1.placements.size() != prefix.size() + 1) continue;
                    SolutionState candSol = std::move(step1);
                    if (!upperTail.empty()) {
                        auto tryDead2 = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25));
                        candSol = constructNfpPartial(ctx, nfp, candSol.placements, upperTail,
                                                      PlacementMode::MAX_CONTACT_LOCAL, true, true, tryDead2, 0ULL, nullptr, nullptr);
                    }
                    if (candSol.placements.size() != ps.size()) continue;
                    compactDirectional(ctx, candSol.placements, ctx.maxY64,
                                       std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(15)));
                    int64_t tmpLen = computeUsedLength64(ctx, candSol.placements);
                    nfpSlideDownPass(ctx, candSol.placements, tmpLen, nfp,
                                     std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(20)));
                    int64_t newLen = computeUsedLength64(ctx, candSol.placements);
                    if (newLen < ioUsedLen64 && validateSolutionExact(ctx, candSol.placements)) {
                        for (size_t pi = 0; pi < candSol.placements.size(); ++pi) {
                            candSol.placements[pi].instId = static_cast<int>(pi);
                        }
                        ps = std::move(candSol.placements);
                        ioUsedLen64 = newLen;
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

void publishSharedBest(SharedBestStrip* sharedBest, const SolutionState& candSol) {
    if (!sharedBest) return;
    int64_t cur = sharedBest->bestLen64.load(std::memory_order_relaxed);
    if (candSol.usedLength64 >= cur) return;
    std::lock_guard<std::mutex> lk(sharedBest->mtx);
    if (candSol.usedLength64 < sharedBest->sol.usedLength64) {
        sharedBest->sol = candSol;
        sharedBest->bestLen64.store(candSol.usedLength64, std::memory_order_relaxed);
    }
}

void syncSharedBest(SharedBestStrip* sharedBest, SolutionState& localBest) {
    if (!sharedBest) return;
    if (sharedBest->bestLen64.load(std::memory_order_relaxed) < localBest.usedLength64) {
        std::lock_guard<std::mutex> lk(sharedBest->mtx);
        if (sharedBest->sol.usedLength64 < localBest.usedLength64) {
            localBest = sharedBest->sol;
        }
    }
}

bool stripOrderIls(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                   std::chrono::steady_clock::time_point deadline,
                   uint64_t seedBase, SharedBestStrip* sharedBest) {
    return stripOrderIls(ctx, nfp, bestSol, deadline, seedBase, sharedBest, nullptr);
}

bool stripOrderIls(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                   std::chrono::steady_clock::time_point deadline,
                   uint64_t seedBase, SharedBestStrip* sharedBest, const LaserModel* laser) {
    if (!bestSol.complete || bestSol.placements.empty()) return false;
    bool improved = false;
    const bool laserActive = (laser && laser->active);
    std::mt19937_64 rng(seedBase);
    static constexpr PlacementMode MODES[4] = {
        PlacementMode::COMPACT_GRAVITY, PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::MIN_BBOX, PlacementMode::BOTTOM_LEFT
    };
    auto extractSeq = [&](const SolutionState& sol) {
        std::vector<size_t> idx(sol.placements.size());
        std::iota(idx.begin(), idx.end(), 0);
        std::sort(idx.begin(), idx.end(), [&](size_t a, size_t b) {
            if (sol.placements[a].y64 != sol.placements[b].y64) return sol.placements[a].y64 < sol.placements[b].y64;
            return sol.placements[a].x64 < sol.placements[b].x64;
        });
        std::vector<PieceOrderEntry> seq;
        seq.reserve(idx.size());
        for (size_t i : idx) seq.push_back({sol.placements[i].typeIdx, sol.placements[i].oriIdx});
        return seq;
    };
    std::vector<PieceOrderEntry> curSeq = extractSeq(bestSol);
    int64_t curLen = bestSol.usedLength64;
    bool has90or270 = false, has180 = false;
    for (const auto& it : ctx.itemTypes)
        for (const auto& o : it.orientations) {
            int d = normAngleDeg(o.angleDeg);
            if (d == 90 || d == 270) has90or270 = true;
            else if (d == 180) has180 = true;
        }
    const bool alt0180 = (!has90or270 && has180);
    for (int iter = 0; !ctx.shouldStopAt(deadline); ++iter) {
        syncSharedBest(sharedBest, bestSol);
        if (bestSol.usedLength64 < curLen && iter % 8 == 0) {
            curSeq = extractSeq(bestSol);
            curLen = bestSol.usedLength64;
        }
        auto candSeq = curSeq;
        size_t n = candSeq.size();
        int op = static_cast<int>(rng() % 6);
        if (op == 0 && n >= 2) {
            std::swap(candSeq[rng() % n], candSeq[rng() % n]);
        } else if (op == 1 && n >= 2) {
            size_t i = rng() % n, j = rng() % n;
            std::swap(candSeq[i], candSeq[j]);
            candSeq[i].preferredOri = static_cast<int>(rng() % ctx.itemTypes[candSeq[i].typeIdx].orientations.size());
        } else if (op == 2 && n >= 4) {
            size_t a = rng() % (n - 2);
            size_t b = a + 2 + (rng() % std::min<size_t>(5, n - a - 1));
            std::reverse(candSeq.begin() + static_cast<ptrdiff_t>(a), candSeq.begin() + static_cast<ptrdiff_t>(b));
        } else if (op == 3) {
            int muts = 1 + static_cast<int>(rng() % 3);
            for (int m = 0; m < muts; ++m) {
                size_t p = rng() % n;
                candSeq[p].preferredOri = static_cast<int>(rng() % ctx.itemTypes[candSeq[p].typeIdx].orientations.size());
            }
        } else if (op == 4) {
            // Pairwise alternating complementary orientations within one item type
            int targetTi = static_cast<int>(rng() % ctx.itemTypes.size());
            int numO = static_cast<int>(ctx.itemTypes[targetTi].orientations.size());
            if (numO > 1) {
                int baseO = static_cast<int>(rng() % numO);
                int altO = (baseO + numO / 2) % numO;
                int parity = 0;
                for (auto& e : candSeq) {
                    if (e.typeIdx == targetTi) e.preferredOri = ((parity++ & 1) == 0) ? baseO : altO;
                }
            }
        } else {
            candSeq = buildStrategyOrder(ctx, alt0180 ? (2 + static_cast<int>(rng() % 17)) : (14 + static_cast<int>(rng() % 6)), rng);
        }
        if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, candSeq, nullptr);
        bool greedyAng = (alt0180 && ctx.totalRequested <= 32) ? (iter % 3 == 0) : (iter % 5 == 0);
        PlacementMode pm = MODES[iter % 4];
        SolutionState s;
        if ((iter % 3) != 0 && bestSol.placements.size() >= 10) {
            size_t totalN = bestSol.placements.size();
            std::vector<size_t> byY(totalN);
            std::iota(byY.begin(), byY.end(), 0);
            std::sort(byY.begin(), byY.end(), [&](size_t a, size_t b) {
                return bestSol.placements[a].exactBbox.maxY > bestSol.placements[b].exactBbox.maxY;
            });
            std::vector<uint8_t> drop(totalN, 0);
            size_t dropCap = (totalN <= 48) ? std::min<size_t>(12, totalN / 2) : std::min<size_t>(16, totalN / 2);
            size_t dropTarget = std::clamp<size_t>(4 + (rng() % 5), 4, std::max<size_t>(4, dropCap));
            if (alt0180 && (iter % 4) == 2 && totalN >= 12) {
                size_t startIdx = rng() % std::max<size_t>(1, totalN - dropTarget);
                for (size_t k = startIdx; k < startIdx + dropTarget && k < totalN; ++k) drop[byY[k]] = 1;
            } else if ((iter % 3) == 1) {
                for (size_t k = 0; k < dropTarget; ++k) drop[byY[k]] = 1;
            } else {
                drop[byY[0]] = 1;
                drop[byY[1]] = 1;
                size_t pivot = byY[rng() % std::min<size_t>(totalN, 8)];
                int64_t px = bestSol.placements[pivot].x64, py = bestSol.placements[pivot].y64;
                std::vector<size_t> byDist(totalN);
                std::iota(byDist.begin(), byDist.end(), 0);
                std::sort(byDist.begin(), byDist.end(), [&](size_t a, size_t b) {
                    int64_t da = std::abs(bestSol.placements[a].x64 - px) + std::abs(bestSol.placements[a].y64 - py);
                    int64_t db = std::abs(bestSol.placements[b].x64 - px) + std::abs(bestSol.placements[b].y64 - py);
                    return da < db;
                });
                for (size_t k = 0; k < byDist.size() && k < dropTarget; ++k) drop[byDist[k]] = 1;
            }
            std::vector<PlacementState> fixedPrefix;
            std::vector<PieceOrderEntry> tailOrder;
            fixedPrefix.reserve(totalN);
            for (size_t k = 0; k < totalN; ++k) {
                const auto& p = bestSol.placements[k];
                if (!drop[k]) fixedPrefix.push_back(p);
                else tailOrder.push_back({p.typeIdx, p.oriIdx});
            }
            if ((rng() & 1) == 0) {
                compactDirectional(ctx, fixedPrefix, bestSol.usedLength64,
                    std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(15)));
            }
            std::shuffle(tailOrder.begin(), tailOrder.end(), rng);
            for (auto& e : tailOrder) {
                if ((rng() % 2) == 0) {
                    e.preferredOri = static_cast<int>(rng() % ctx.itemTypes[e.typeIdx].orientations.size());
                }
            }
            if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, tailOrder, &fixedPrefix);
            const std::atomic<int64_t>* boundPtr = (ctx.totalRequested >= 80 && !laserActive && sharedBest) ? &sharedBest->bestLen64 : nullptr;
            bool recGreedy = (rng() % 3 != 0);
            s = constructNfpPartial(ctx, nfp, fixedPrefix, tailOrder, pm, recGreedy, true, deadline, 0ULL, laser, boundPtr);
        } else {
            const std::atomic<int64_t>* boundPtr = (ctx.totalRequested >= 80 && !laserActive && sharedBest) ? &sharedBest->bestLen64 : nullptr;
            s = constructNfpPartial(ctx, nfp, {}, candSeq, pm, greedyAng, true, deadline, 0ULL, laser, boundPtr);
        }
        if (!s.complete) continue;
        if (!laserActive) {
            compactDirectional(ctx, s.placements, ctx.maxY64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(30)));
            s.usedLength64 = computeUsedLength64(ctx, s.placements);
            if (s.usedLength64 <= bestSol.usedLength64 + 3500) {
                nfpSlideDownPass(ctx, s.placements, s.usedLength64, nfp, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25)));
                s.usedLength64 = computeUsedLength64(ctx, s.placements);
            }
        } else {
            s.softPenalty = evaluateLaserSolution(ctx, *laser, s.placements).softPenalty;
        }
        if ((iter % 3) == 0 && s.usedLength64 <= curLen + 1500) {
            curSeq = std::move(candSeq);
            curLen = s.usedLength64;
        }
        bool better = laserActive ? (computeFitness(ctx, s) < computeFitness(ctx, bestSol) - 1e-3)
                                  : (s.usedLength64 < bestSol.usedLength64);
        if (better && validateSolutionExact(ctx, s.placements)) {
            bestSol = std::move(s);
            improved = true;
            curSeq = extractSeq(bestSol);
            curLen = bestSol.usedLength64;
            if (!laserActive) publishSharedBest(sharedBest, bestSol);
            reportIrregularProgress(ctx, bestSol);
        }
    }
    return improved;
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

    if (ctx.isStripMode && !ctx.shouldStopAt(deadline - std::chrono::milliseconds(150))) {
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

    double stepRatio = ctx.isStripMode ? 0.024 : 0.0625;
    int bandPhase = static_cast<int>(seedBase % 3);
    while (!ctx.shouldStopAt(deadline)) {
        syncSharedBest(sharedBest, bestSol);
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
        updateStripLengthContext(subCtx, subNfp, targetLen, ctx.maxY64);

        std::vector<PlacementState> nearCompleteSeed;
        {
            std::vector<PlacementState> kept;
            std::vector<PieceOrderEntry> removedOrder;
            int64_t origRemovedMinY = std::numeric_limits<int64_t>::max(), maxRemH = 0;
            bool isTopBandRuin = false;
            size_t totalN = bestSol.placements.size();
            if (bandPhase % 3 == 0 && totalN <= 40) {
                int64_t ruinCutoff = targetLen - std::max<int64_t>(26000, delta * 5);
                for (const auto& p : bestSol.placements) {
                    const auto& ori = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx];
                    if (p.y64 + ori.exactBbox.maxY > ruinCutoff) removedOrder.push_back({p.typeIdx, p.oriIdx});
                    else kept.push_back(p);
                }
            } else if (bandPhase % 3 != 2 || totalN > 40) {
                isTopBandRuin = true;
                std::vector<size_t> byY(totalN);
                std::iota(byY.begin(), byY.end(), 0);
                std::sort(byY.begin(), byY.end(), [&](size_t a, size_t b) {
                    return bestSol.placements[a].exactBbox.maxY < bestSol.placements[b].exactBbox.maxY;
                });
                size_t minKeep = (totalN > 36) ? (totalN - std::min<size_t>(24, totalN / 2)) : (totalN * 35 / 100);
                size_t maxKeep = (totalN > 36) ? (totalN - std::min<size_t>(10, totalN / 4)) : (totalN * 70 / 100);
                size_t keepN = minKeep + static_cast<size_t>(seed % std::max<size_t>(1, maxKeep - minKeep + 1));
                for (size_t k = 0; k < totalN; ++k) {
                    const auto& p = bestSol.placements[byY[k]];
                    if (k < keepN && p.exactBbox.maxY <= targetLen) kept.push_back(p);
                    else {
                        removedOrder.push_back({p.typeIdx, p.oriIdx});
                        origRemovedMinY = std::min(origRemovedMinY, p.exactBbox.minY);
                        maxRemH = std::max(maxRemH, p.exactBbox.height());
                    }
                }
            } else {
                int64_t bandH = std::max<int64_t>(28000, targetLen / 3);
                int64_t y0 = static_cast<int64_t>(seed % static_cast<uint64_t>(std::max<int64_t>(1, targetLen - bandH / 2)));
                for (const auto& p : bestSol.placements) {
                    const auto& ori = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx];
                    int64_t py1 = p.y64 + ori.exactBbox.maxY, py0 = p.y64 + ori.exactBbox.minY;
                    if ((py1 >= y0 && py0 <= y0 + bandH) || py1 > targetLen) removedOrder.push_back({p.typeIdx, p.oriIdx});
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

                // Fast Y-Band window recreate for large strip instances (skip deep settled bottom pieces)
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
                    // Inject the 1..3 remaining pieces into targetLen so GLS + NFP-edge-slide can resolve them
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
                    int64_t maxY = std::min(targetLen, ctx.maxY64) - ori.exactBbox.maxY;
                    if (p.y64 > maxY) p.y64 = snapCoordI64(item, ori, maxY, false, ctx.minY64 - ori.exactBbox.minY, maxY);
                    updatePlacementBox(ctx, p);
                }
            }
            int64_t glsMs = ctx.isStripMode ? (bestSol.placements.size() >= 80 ? 115 : 175) : 280;
            if (tryResolveOverlapGls(subCtx, cand, targetLen, seed++,
                    std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(glsMs)), &subNfp)) {
                resolved = true;
            } else if (!ctx.shouldStopAt(deadline) && globalRefLen - targetLen > 400) {
                int64_t midLen = targetLen + (globalRefLen - targetLen) * 45 / 100;
                updateStripLengthContext(subCtx, subNfp, midLen, ctx.maxY64);
                if (tryResolveOverlapGls(subCtx, cand, midLen, seed++,
                        std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(130)), &subNfp)) {
                    resolved = true; resolvedLen = midLen;
                }
            }
        }
        if (resolved) {
            compactDirectional(ctx, cand, resolvedLen, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(45)));
            if (ctx.isStripMode) nfpSlideDownPass(ctx, cand, resolvedLen, nfp, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(60)));
            int64_t newLen = computeUsedLength64(ctx, cand);
            if (newLen < bestSol.usedLength64 && validateSolutionExact(ctx, cand)) {
                bestSol.placements = std::move(cand); bestSol.usedLength64 = newLen; improved = true;
                publishSharedBest(sharedBest, bestSol);
                reportIrregularProgress(ctx, bestSol);
                stepRatio = std::min(0.045, std::max(0.012, stepRatio * 1.1));
                continue;
            }
        }
        stepRatio *= 0.65;
        if (stepRatio < 0.002) stepRatio = 0.022;
    }
    return improved;
}

} // namespace cutkernel::irregular
