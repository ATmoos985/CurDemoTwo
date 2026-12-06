#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <numeric>
#include <random>

namespace cutkernel::irregular {

namespace {

double ptSegDistSqMm(double px, double py, double ax, double ay, double bx, double by) {
    double dx = bx - ax, dy = by - ay, lenSq = dx * dx + dy * dy;
    if (lenSq <= 1e-18) return (px - ax) * (px - ax) + (py - ay) * (py - ay);
    double t = std::clamp(((px - ax) * dx + (py - ay) * dy) / lenSq, 0.0, 1.0);
    double cx = ax + t * dx - px, cy = ay + t * dy - py;
    return cx * cx + cy * cy;
}

bool segsIntersectDouble(double ax, double ay, double bx, double by,
                         double cx, double cy, double dx, double dy) {
    auto ccw = [](double x1, double y1, double x2, double y2, double x3, double y3) {
        return (x2 - x1) * (y3 - y1) - (y2 - y1) * (x3 - x1);
    };
    if (std::max(ax, bx) < std::min(cx, dx) - 1e-9 || std::max(cx, dx) < std::min(ax, bx) - 1e-9 ||
        std::max(ay, by) < std::min(cy, dy) - 1e-9 || std::max(cy, dy) < std::min(ay, by) - 1e-9) return false;
    double d1 = ccw(ax, ay, bx, by, cx, cy), d2 = ccw(ax, ay, bx, by, dx, dy);
    double d3 = ccw(cx, cy, dx, dy, ax, ay), d4 = ccw(cx, cy, dx, dy, bx, by);
    return ((d1 > 1e-11 && d2 < -1e-11) || (d1 < -1e-11 && d2 > 1e-11))
        && ((d3 > 1e-11 && d4 < -1e-11) || (d3 < -1e-11 && d4 > 1e-11));
}

bool ringViolatesGap(const Clipper2Lib::Path64& a, int64_t ax, int64_t ay,
                     const Clipper2Lib::Path64& b, int64_t bx, int64_t by, double minGapMm) {
    double minSq = minGapMm * minGapMm, pad = minGapMm + 0.02;
    size_t na = a.size(), nb = b.size();
    for (size_t i = 0; i < na; ++i) {
        double x1 = toMm(a[i].x + ax), y1 = toMm(a[i].y + ay);
        double x2 = toMm(a[(i + 1) % na].x + ax), y2 = toMm(a[(i + 1) % na].y + ay);
        double minX = std::min(x1, x2) - pad, maxX = std::max(x1, x2) + pad;
        double minY = std::min(y1, y2) - pad, maxY = std::max(y1, y2) + pad;
        for (size_t j = 0; j < nb; ++j) {
            double x3 = toMm(b[j].x + bx), y3 = toMm(b[j].y + by);
            double x4 = toMm(b[(j + 1) % nb].x + bx), y4 = toMm(b[(j + 1) % nb].y + by);
            if (std::max(x3, x4) < minX || std::min(x3, x4) > maxX ||
                std::max(y3, y4) < minY || std::min(y3, y4) > maxY) continue;
            if (segsIntersectDouble(x1, y1, x2, y2, x3, y3, x4, y4)) return true;
            double dSq = std::min(
                std::min(ptSegDistSqMm(x3, y3, x1, y1, x2, y2), ptSegDistSqMm(x4, y4, x1, y1, x2, y2)),
                std::min(ptSegDistSqMm(x1, y1, x3, y3, x4, y4), ptSegDistSqMm(x2, y2, x3, y3, x4, y4))
            );
            if (dSq + 1e-6 < minSq && std::sqrt(dSq) + 1e-3 < minGapMm) return true;
        }
    }
    return false;
}

} // namespace

bool violatesMinGapExact(const PreparedOri& oriA, int64_t ax, int64_t ay,
                         const PreparedOri& oriB, int64_t bx, int64_t by, double minGapMm) {
    if (minGapMm <= 1e-6) return false;
    if (ringViolatesGap(oriA.exactOuter, ax, ay, oriB.exactOuter, bx, by, minGapMm)) return true;
    for (const auto& ha : oriA.exactHoles)
        if (ringViolatesGap(ha, ax, ay, oriB.exactOuter, bx, by, minGapMm)) return true;
    for (const auto& hb : oriB.exactHoles)
        if (ringViolatesGap(oriA.exactOuter, ax, ay, hb, bx, by, minGapMm)) return true;
    return false;
}

int64_t snapCoordI64(const PreparedItemType& item, const PreparedOri& ori,
                     int64_t raw64, bool isX, int64_t minBound, int64_t maxBound) {
    int64_t clamped = std::clamp(raw64, minBound, maxBound);
    bool match = isX ? item.patternMatchX : item.patternMatchY;
    if (!match) return clamped;
    double snapped = snapAxisNearestMm(toMm(clamped), isX ? ori.anchorX : ori.anchorY,
        isX ? item.patternPhaseX : item.patternPhaseY, isX ? item.patternPeriodX : item.patternPeriodY,
        item.patternTolerance, toMm(minBound), toMm(maxBound));
    return std::clamp(toI64(snapped), minBound, maxBound);
}

bool oriDomainBounds(const PreparedContext& ctx, const PreparedItemType& item, const PreparedOri& ori,
                     int64_t maxLen64, int64_t& minX, int64_t& maxX, int64_t& minY, int64_t& maxY) {
    minX = item.minX64 - ori.exactBbox.minX;
    maxX = item.maxX64 - ori.exactBbox.maxX;
    if (ctx.req.preferBottom) {
        int64_t floorY = std::max(ctx.minY64, ctx.maxY64 - maxLen64);
        minY = floorY - ori.exactBbox.minY;
        maxY = ctx.maxY64 - ori.exactBbox.maxY;
    } else {
        minY = ctx.minY64 - ori.exactBbox.minY;
        maxY = std::min(maxLen64, ctx.maxY64) - ori.exactBbox.maxY;
    }
    return maxX >= minX && maxY >= minY;
}

bool isTimedOut(const PreparedContext& ctx, int marginMs) {
    return std::chrono::steady_clock::now() + std::chrono::milliseconds(marginMs) >= ctx.deadline;
}

double computeSolutionArea(const PreparedContext& ctx, const std::vector<PlacementState>& ps) {
    double a = 0.0;
    for (const auto& p : ps) a += ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactAreaMm2;
    return a;
}

int64_t computeUsedLength64(const PreparedContext& ctx, const std::vector<PlacementState>& ps) {
    if (ps.empty()) return 0;
    if (ctx.req.preferBottom) {
        int64_t minTop = ctx.maxY64;
        for (const auto& p : ps) {
            minTop = std::min(minTop, p.y64 + ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactBbox.minY);
        }
        return std::max<int64_t>(0, ctx.maxY64 - minTop);
    }
    int64_t len = 0;
    for (const auto& p : ps) {
        len = std::max(len, p.y64 + ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactBbox.maxY);
    }
    return len;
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
    int noImprove = 0;
    const int maxNoImprove = (!ctx.isStripMode && ctx.totalRequested <= 20) ? 12 : (ctx.isStripMode ? 140 : 24);
    int64_t bestObservedLen = bestSol.usedLength64;
    for (int iter = 0; !ctx.shouldStopAt(deadline); ++iter) {
        if (iter == 1 && sharedBest) sharedBest->completedRefineRounds.fetch_add(1, std::memory_order_relaxed);
        syncSharedBest(sharedBest, bestSol);
        if (isSheetRefinementStagnated(ctx, sharedBest)) break;
        if (bestSol.usedLength64 < bestObservedLen) {
            bestObservedLen = bestSol.usedLength64;
            noImprove = 0;
        }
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
            noImprove = 0;
            bestObservedLen = bestSol.usedLength64;
            curSeq = extractSeq(bestSol);
            curLen = bestSol.usedLength64;
            if (!laserActive) publishSharedBest(sharedBest, bestSol);
            reportIrregularProgress(ctx, bestSol);
        } else if (++noImprove >= maxNoImprove) {
            break;
        }
    }
    return improved;
}

void publishSharedBest(SharedBestStrip* sharedBest, const SolutionState& candSol) {
    if (!sharedBest) return;
    int64_t cur = sharedBest->bestLen64.load(std::memory_order_relaxed);
    if (candSol.usedLength64 >= cur) return;
    std::lock_guard<std::mutex> lk(sharedBest->mtx);
    if (candSol.usedLength64 < sharedBest->sol.usedLength64) {
        sharedBest->sol = candSol;
        sharedBest->bestLen64.store(candSol.usedLength64, std::memory_order_relaxed);
        sharedBest->lastImproveEpochMs.store(nowSteadyMs(), std::memory_order_relaxed);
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

} // namespace cutkernel::irregular
