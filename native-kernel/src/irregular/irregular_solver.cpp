#include "cutkernel/irregular_solver.hpp"
#include "cutkernel/irregular_internal.hpp"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>
#include <thread>

namespace cutkernel::irregular {

IRect computePathsBbox(const Clipper2Lib::Paths64& ps) {
    IRect r; if (ps.empty()) return r;
    bool first = true;
    for (const auto& p : ps) for (const auto& pt : p) {
        if (first) { r.minX = r.maxX = pt.x; r.minY = r.maxY = pt.y; first = false; }
        else { r.minX = std::min(r.minX, pt.x); r.minY = std::min(r.minY, pt.y); r.maxX = std::max(r.maxX, pt.x); r.maxY = std::max(r.maxY, pt.y); }
    }
    return r;
}

double calcContactBonus(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                        const PreparedOri& ori, int64_t x64, int64_t y64) {
    double bonus = 0.0;
    int64_t wx0 = x64 + ori.exactBbox.minX, wx1 = x64 + ori.exactBbox.maxX, wy0 = y64 + ori.exactBbox.minY;
    if (wx0 <= 12) bonus += toMm(ori.height64) * 0.75;
    if (wy0 <= 12) bonus += toMm(ori.width64) * (ctx.isStripMode ? 0.25 : 0.95);
    if (std::abs(ctx.matW64 - wx1) <= 12) bonus += toMm(ori.height64) * 0.65;
    if (placed.empty() || ori.proxyOuter.size() > 36) return bonus;

    int64_t tol = ctx.gapFullPad64 + 16;
    IRect qBox{ori.collBbox.minX + x64, ori.collBbox.minY + y64, ori.collBbox.maxX + x64, ori.collBbox.maxY + y64};
    size_t n = ori.proxyOuter.size();
    int checked = 0;
    for (size_t k = placed.size(); k > 0 && checked < 24; --k) {
        const auto& pl = placed[k - 1];
        if (!qBox.intersects(pl.collBbox, tol)) continue;
        ++checked;
        const auto& oriB = ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx];
        if (oriB.proxyOuter.size() > 36) continue;
        for (size_t i = 0; i < n; ++i) {
            auto a1 = ori.proxyOuter[i], a2 = ori.proxyOuter[(i + 1) % n];
            a1.x += x64; a1.y += y64; a2.x += x64; a2.y += y64;
            double dx = static_cast<double>(a2.x - a1.x), dy = static_cast<double>(a2.y - a1.y), lenA = std::hypot(dx, dy);
            if (lenA < 50.0) continue;
            double ux = dx / lenA, uy = dy / lenA;
            for (size_t j = 0; j < oriB.proxyOuter.size(); ++j) {
                auto b1 = oriB.proxyOuter[j], b2 = oriB.proxyOuter[(j + 1) % oriB.proxyOuter.size()];
                b1.x += pl.x64; b1.y += pl.y64; b2.x += pl.x64; b2.y += pl.y64;
                double rx1 = static_cast<double>(b1.x - a1.x), ry1 = static_cast<double>(b1.y - a1.y);
                double rx2 = static_cast<double>(b2.x - a1.x), ry2 = static_cast<double>(b2.y - a1.y);
                if (std::abs(-rx1 * uy + ry1 * ux) > tol || std::abs(-rx2 * uy + ry2 * ux) > tol) continue;
                double p1 = rx1 * ux + ry1 * uy, p2 = rx2 * ux + ry2 * uy;
                double ov = std::min(lenA, std::max(p1, p2)) - std::max(0.0, std::min(p1, p2));
                if (ov > 50.0) bonus += ov / SCALE;
            }
        }
    }
    return bonus;
}

bool verifySpotExactQuick(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                          const PreparedItemType& item, const PreparedOri& ori,
                          int64_t x64, int64_t y64, bool avoidSoftDefects) {
    if (!isPlacementDomainFeasible(ctx, item, ori, x64, y64)) return false;
    double sp = 0.0;
    if (obstacleCollisionPenalty(ctx, item, ori, x64, y64, &sp) > 0.0 || (avoidSoftDefects && sp > 0.0)) return false;
    IRect box{ori.collBbox.minX + x64, ori.collBbox.minY + y64, ori.collBbox.maxX + x64, ori.collBbox.maxY + y64};
    for (const auto& pl : placed) {
        if (!box.intersects(pl.collBbox, 0)) continue;
        if (pairCollisionPenalty(ctx, ori, x64, y64, ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx], pl.x64, pl.y64) > 0.0) return false;
    }
    return true;
}

namespace {
struct ClipEntry { Clipper2Lib::Paths64 feasible; IRect bbox; size_t syncedCount = 0; bool initialized = false, exhausted = false; };
bool pointInFeasiblePaths(const Clipper2Lib::Point64& pt, const Clipper2Lib::Paths64& paths) {
    int winding = 0;
    for (const auto& ring : paths) {
        auto r = Clipper2Lib::PointInPolygon(pt, ring);
        if (r == Clipper2Lib::PointInPolygonResult::IsOn) return true;
        if (r == Clipper2Lib::PointInPolygonResult::IsInside) winding += (Clipper2Lib::Area(ring) >= 0.0) ? 1 : -1;
    }
    return winding > 0;
}
double modeMergeWeight(const PreparedContext& ctx, PlacementMode mode) {
    switch (mode) {
        case PlacementMode::MAX_CONTACT_LOCAL: return 3.2;
        case PlacementMode::CONTACT_CLUSTER:   return 1.8;
        case PlacementMode::MIN_BBOX:          return ctx.matWMm * 0.5;
        case PlacementMode::BOTTOM_LEFT:       return 0.05;
        default:                               return 0.35;
    }
}
void pushScoredCand(const PreparedContext& ctx, const PreparedItemType& item, const PreparedOri& ori,
                    PlacementMode mode, int64_t rx, int64_t ry, int64_t minX, int64_t maxX, int64_t minY, int64_t maxY,
                    int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY,
                    double maxAllowedBase, const Clipper2Lib::Paths64* feasiblePtr, std::vector<CandPt>& out) {
    if (rx < minX - 5 || rx > maxX + 5 || ry < minY - 5 || ry > maxY + 5) return;
    int64_t cx = std::clamp(rx, minX, maxX), cy = std::clamp(ry, minY, maxY);
    if (item.patternMatchX) cx = toI64(snapAxisNearestMm(toMm(cx), ori.anchorX, item.patternPhaseX, item.patternPeriodX, item.patternTolerance, toMm(minX), toMm(maxX)));
    if (item.patternMatchY) cy = toI64(snapAxisNearestMm(toMm(cy), ori.anchorY, item.patternPhaseY, item.patternPeriodY, item.patternTolerance, toMm(minY), toMm(maxY)));
    if (cx < minX || cx > maxX || cy < minY || cy > maxY) return;
    if (feasiblePtr && !pointInFeasiblePaths({cx, cy}, *feasiblePtr)) return;
    int64_t nMaxX = std::max(curMaxX, cx + ori.exactBbox.maxX), nMaxY = std::max(curMaxY, cy + ori.exactBbox.maxY);
    int64_t nMinX = std::min(curMinX, cx + ori.exactBbox.minX), nMinY = std::min(curMinY, cy + ori.exactBbox.minY);
    double spanY = ctx.req.preferBottom ? toMm(ctx.matH64 - nMinY) : toMm(nMaxY), spanX = ctx.req.preferRight ? toMm(ctx.matW64 - nMinX) : toMm(nMaxX);
    double ownY = ctx.req.preferBottom ? toMm(ctx.matH64 - (cy + ori.exactBbox.minY)) : toMm(cy + ori.exactBbox.maxY);
    double ownX = ctx.req.preferRight ? toMm(ctx.matW64 - (cx + ori.exactBbox.minX)) : toMm(cx + ori.exactBbox.minX);
    double gw = std::max(2000.0, ctx.matWMm * 1.5), bs = 0.0;
    switch (mode) {
        case PlacementMode::BOTTOM_LEFT:       bs = ownY * 3.0 + ownX * 1.2 + spanY * 1.2; break;
        case PlacementMode::COMPACT_GRAVITY:   bs = spanY * gw + spanX + ownY * 0.25 + ownX * 0.02; break;
        case PlacementMode::LEFT_BOTTOM:       bs = spanX * gw + spanY + ownX * 0.25 + ownY * 0.02; break;
        case PlacementMode::MIN_BBOX:          bs = spanX * spanY + (ownY + ownX) * 10.0; break;
        case PlacementMode::CONTACT_CLUSTER:   bs = ownY * 2.5 + ownX * 2.0 + spanY * 0.8 + spanX * 0.5; break;
        case PlacementMode::MAX_CONTACT_LOCAL: bs = ctx.isStripMode ? (ownY * 1.0 + spanY * 0.4 + ownX * 0.12) : (ownY * 1.4 + ownX * 1.2 + spanY * 0.35 + spanX * 0.25); break;
    }
    if (bs < maxAllowedBase) out.push_back({cx, cy, bs, spanY});
}
} // namespace

std::vector<CandPt> buildScoredCandidates(const PreparedContext& ctx, const PreparedItemType& item,
                                          const PreparedOri& ori, PlacementMode mode, const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                                          int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY, double maxAllowedBase) {
    int64_t minX = item.minX64 - ori.exactBbox.minX, maxX = item.maxX64 - ori.exactBbox.maxX;
    int64_t minY = -ori.exactBbox.minY, maxY = ctx.matH64 - ori.exactBbox.maxY;
    if (maxX < minX || maxY < minY) return {};
    int64_t creaseY = ctx.req.preferBottom ? curMinY : (curMaxY - ori.height64), creaseX = ctx.req.preferRight ? curMinX : (curMaxX - ori.width64);
    bool hasPattern = item.patternMatchX || item.patternMatchY;
    const Clipper2Lib::Paths64* fPtr = hasPattern ? &feasible : nullptr;
    std::vector<CandPt> cands; cands.reserve(feasible.size() * 12);
    for (const auto& ring : feasible) {
        size_t rn = ring.size();
        for (size_t k = 0; k < rn; ++k) {
            const auto &p1 = ring[k], &p2 = ring[(k + 1) % rn];
            pushScoredCand(ctx, item, ori, mode, p1.x, p1.y, minX, maxX, minY, maxY, curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, fPtr, cands);
            if ((p1.y < creaseY && p2.y > creaseY) || (p1.y > creaseY && p2.y < creaseY)) {
                double t = static_cast<double>(creaseY - p1.y) / static_cast<double>(p2.y - p1.y);
                pushScoredCand(ctx, item, ori, mode, p1.x + static_cast<int64_t>(std::llround(t * (p2.x - p1.x))), creaseY, minX, maxX, minY, maxY, curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, fPtr, cands);
            }
            if ((p1.x < creaseX && p2.x > creaseX) || (p1.x > creaseX && p2.x < creaseX)) {
                double t = static_cast<double>(creaseX - p1.x) / static_cast<double>(p2.x - p1.x);
                pushScoredCand(ctx, item, ori, mode, creaseX, p1.y + static_cast<int64_t>(std::llround(t * (p2.y - p1.y))), minX, maxX, minY, maxY, curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, fPtr, cands);
            }
        }
    }
    if (hasPattern && cands.size() < 12) {
        int64_t stepX = item.patternMatchX ? std::max<int64_t>(100, toI64(item.patternPeriodX)) : std::max<int64_t>(1000, fbox.width() / 8);
        int64_t stepY = item.patternMatchY ? std::max<int64_t>(100, toI64(item.patternPeriodY)) : std::max<int64_t>(1000, fbox.height() / 8);
        int64_t sx = item.patternMatchX ? toI64(snapAxisNearestMm(toMm(fbox.minX), ori.anchorX,
            item.patternPhaseX, item.patternPeriodX, item.patternTolerance, toMm(minX), toMm(maxX))) : fbox.minX;
        int64_t sy = item.patternMatchY ? toI64(snapAxisNearestMm(toMm(fbox.minY), ori.anchorY,
            item.patternPhaseY, item.patternPeriodY, item.patternTolerance, toMm(minY), toMm(maxY))) : fbox.minY;
        for (int64_t y = sy; y <= fbox.maxY && cands.size() < 96; y += stepY)
            for (int64_t x = sx; x <= fbox.maxX && cands.size() < 96; x += stepX)
                pushScoredCand(ctx, item, ori, mode, x, y, minX, maxX, minY, maxY,
                               curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, &feasible, cands);
    }
    auto candCmp = [](const CandPt& a, const CandPt& b) { return a.baseScore < b.baseScore; };
    constexpr size_t kSortCap = 160;
    if (cands.size() > kSortCap) {
        std::nth_element(cands.begin(), cands.begin() + static_cast<ptrdiff_t>(kSortCap), cands.end(), candCmp);
        cands.resize(kSortCap);
    }
    std::sort(cands.begin(), cands.end(), candCmp);
    return cands;
}

namespace {

struct GaInd {
    std::vector<PieceOrderEntry> seq;
    PlacementMode mode = PlacementMode::COMPACT_GRAVITY;
    bool greedyAngles = true;
    double fitness = std::numeric_limits<double>::infinity();
    SolutionState sol;
};

} // namespace

double computeFitness(const PreparedContext& ctx, const SolutionState& sol) {
    if (sol.placements.empty()) return 1e18;
    double unplacedA = std::max(0.0, ctx.totalRequestedAreaMm2 - sol.placedAreaMm2);
    int unplacedC = std::max(0, ctx.totalRequested - sol.placedCount);
    return 1e12 * (unplacedA / std::max(1.0, ctx.matAreaMm2)) + 1e8 * unplacedC
         + toMm(sol.usedLength64) * 1000.0 + sol.softPenalty * 1000.0;
}

namespace {

std::vector<PieceOrderEntry> crossoverOrder(const PreparedContext& ctx, const std::vector<PieceOrderEntry>& p1,
                                            const std::vector<PieceOrderEntry>& p2, std::mt19937_64& rng) {
    size_t n = p1.size(), cut = (n > 2) ? (1 + rng() % (n - 1)) : n;
    std::vector<int> used(ctx.itemTypes.size(), 0);
    std::vector<PieceOrderEntry> child; child.reserve(n);
    for (size_t i = 0; i < cut; ++i) { child.push_back(p1[i]); used[p1[i].typeIdx]++; }
    for (const auto& e : p2) if (used[e.typeIdx] < ctx.itemTypes[e.typeIdx].qty) { child.push_back(e); used[e.typeIdx]++; }
    return child;
}

void addDiverseSeed(std::vector<SolutionState>& seeds, const SolutionState& cand, size_t maxSeeds) {
    if (!cand.complete || cand.placements.empty()) return;
    for (const auto& s : seeds)
        if (s.usedLength64 == cand.usedLength64 && std::abs(s.placedAreaMm2 - cand.placedAreaMm2) < 1e-2) return;
    seeds.push_back(cand);
    std::sort(seeds.begin(), seeds.end(), [](const auto& a, const auto& b) { return a.usedLength64 < b.usedLength64; });
    if (seeds.size() > maxSeeds) seeds.resize(maxSeeds);
}

} // namespace

int64_t gaEngineLoop(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::vector<SolutionState>* stripSeedsOut, uint64_t seedVal,
                     int maxGen, bool stopOnComplete, std::chrono::steady_clock::time_point deadline,
                     int workerThreads) {
    static constexpr PlacementMode MODES[6] = {
        PlacementMode::COMPACT_GRAVITY, PlacementMode::MIN_BBOX, PlacementMode::CONTACT_CLUSTER,
        PlacementMode::LEFT_BOTTOM, PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::BOTTOM_LEFT
    };
    std::mt19937_64 rng(seedVal);
    std::vector<GaInd> pop;
    auto pushSeed = [&](int strat, PlacementMode mode, bool greedy) {
        pop.push_back({buildStrategyOrder(ctx, strat, rng), mode, greedy, 1e18, {}});
    };
    if (ctx.isStripMode) {
        pushSeed(1, PlacementMode::MAX_CONTACT_LOCAL, true);   pushSeed(1, PlacementMode::BOTTOM_LEFT, true);
        pushSeed(0, PlacementMode::LEFT_BOTTOM, true);         pushSeed(13, PlacementMode::BOTTOM_LEFT, false);
        pushSeed(17, PlacementMode::MAX_CONTACT_LOCAL, false); pushSeed(18, PlacementMode::COMPACT_GRAVITY, false);
        pushSeed(14, PlacementMode::MAX_CONTACT_LOCAL, false); pushSeed(15, PlacementMode::BOTTOM_LEFT, false);
        pushSeed(16, PlacementMode::MAX_CONTACT_LOCAL, false); pushSeed(3, PlacementMode::BOTTOM_LEFT, false);
        pushSeed(2, PlacementMode::BOTTOM_LEFT, false);        pushSeed(2, PlacementMode::MAX_CONTACT_LOCAL, false);
        pushSeed(0, PlacementMode::MAX_CONTACT_LOCAL, true);   pushSeed(0, PlacementMode::COMPACT_GRAVITY, true);
        pushSeed(1, PlacementMode::COMPACT_GRAVITY, true);     pushSeed(6, PlacementMode::MAX_CONTACT_LOCAL, true);
        pushSeed(7, PlacementMode::COMPACT_GRAVITY, true);     pushSeed(5, PlacementMode::MIN_BBOX, true);
        pushSeed(8, PlacementMode::LEFT_BOTTOM, false);        pushSeed(12, PlacementMode::LEFT_BOTTOM, false);
        pushSeed(10, PlacementMode::LEFT_BOTTOM, false);       pushSeed(11, PlacementMode::COMPACT_GRAVITY, true);
    } else {
        pushSeed(0, PlacementMode::COMPACT_GRAVITY, false); pushSeed(0, PlacementMode::MAX_CONTACT_LOCAL, true);
        pushSeed(2, PlacementMode::COMPACT_GRAVITY, false); pushSeed(2, PlacementMode::MAX_CONTACT_LOCAL, false);
        pushSeed(8, PlacementMode::LEFT_BOTTOM, false);     pushSeed(12, PlacementMode::LEFT_BOTTOM, false);
        pushSeed(10, PlacementMode::LEFT_BOTTOM, false);    pushSeed(11, PlacementMode::COMPACT_GRAVITY, true);
        pushSeed(13, PlacementMode::MIN_BBOX, false);       pushSeed(13, PlacementMode::MAX_CONTACT_LOCAL, false);
        pushSeed(5, PlacementMode::LEFT_BOTTOM, false);     pushSeed(5, PlacementMode::COMPACT_GRAVITY, false);
        pushSeed(5, PlacementMode::MIN_BBOX, true);         pushSeed(9, PlacementMode::COMPACT_GRAVITY, true);
        pushSeed(6, PlacementMode::CONTACT_CLUSTER, true);  pushSeed(7, PlacementMode::COMPACT_GRAVITY, true);
        pushSeed(3, PlacementMode::CONTACT_CLUSTER, true);  pushSeed(4, PlacementMode::COMPACT_GRAVITY, true);
    }
    if (ctx.totalRequested <= 32) {
        pushSeed(99, PlacementMode::COMPACT_GRAVITY, true); pushSeed(99, PlacementMode::MIN_BBOX, true);
        pushSeed(6, PlacementMode::COMPACT_GRAVITY, true);  pushSeed(7, PlacementMode::MIN_BBOX, true);
    }

    bool hasSoftDefects = false;
    for (const auto& it : ctx.itemTypes)
        for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) if (!it.isHardDefect[ei]) hasSoftDefects = true;
    double bestFit = bestSol.placements.empty() ? std::numeric_limits<double>::infinity() : computeFitness(ctx, bestSol);
    int64_t explored = 0; int stagnantGens = 0;
    const bool parallelOk = (workerThreads > 1 && nfp.isFullyPrewarmed());

    for (int gen = 0; gen < maxGen; ++gen) {
        if (gen > 0 && std::chrono::steady_clock::now() >= deadline) break;
        bool improvedGen = false;

        std::vector<size_t> toEval;
        toEval.reserve(pop.size());
        for (size_t i = 0; i < pop.size(); ++i) if (pop[i].fitness >= 1e17) toEval.push_back(i);

        auto evalOne = [&](NfpCache& localNfp, size_t idx) -> SolutionState {
            uint64_t gSeed = (ctx.totalRequested <= 32 && (gen > 0 || idx >= 14)) ? (seedVal + gen * 131ULL + idx * 17ULL) : 0ULL;
            auto s = constructNfpPartial(ctx, localNfp, {}, pop[idx].seq, pop[idx].mode, pop[idx].greedyAngles, true, deadline, gSeed);
            if (!s.placements.empty()) {
                compactDirectional(ctx, s.placements, ctx.matH64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(35)));
                s.usedLength64 = computeUsedLength64(ctx, s.placements);
            }
            if (hasSoftDefects && !s.complete && gen == 0 && idx == 0) {
                auto soft = constructNfpPartial(ctx, localNfp, {}, pop[idx].seq, pop[idx].mode, true, false, deadline);
                if (soft.placedAreaMm2 > s.placedAreaMm2) s = std::move(soft);
            }
            return s;
        };

        std::vector<SolutionState> evalResults(toEval.size());
        if (parallelOk && toEval.size() >= 2) {
            int nThr = std::min<int>(workerThreads, static_cast<int>(toEval.size()));
            std::atomic<size_t> cursor{0};
            std::vector<std::thread> workers;
            workers.reserve(nThr);
            for (int t = 0; t < nThr; ++t) {
                workers.emplace_back([&]() {
                    NfpCache localNfp(ctx, &nfp, true);
                    while (true) {
                        if (!bestSol.placements.empty() && std::chrono::steady_clock::now() >= deadline) break;
                        size_t k = cursor.fetch_add(1, std::memory_order_relaxed);
                        if (k >= toEval.size()) break;
                        evalResults[k] = evalOne(localNfp, toEval[k]);
                    }
                });
            }
            for (auto& w : workers) w.join();
        } else {
            for (size_t k = 0; k < toEval.size(); ++k) {
                if (!bestSol.placements.empty() && std::chrono::steady_clock::now() >= deadline) break;
                evalResults[k] = evalOne(nfp, toEval[k]);
            }
        }

        for (size_t k = 0; k < toEval.size(); ++k) {
            size_t i = toEval[k];
            auto& s = evalResults[k];
            if (s.placements.empty()) { pop[i].fitness = 1e17; continue; }
            ++explored;
            double candFit = computeFitness(ctx, s);
            bool needSeed = (stripSeedsOut && s.complete);
            bool needBest = (candFit < bestFit - 1e-3);
            bool validOk = (!needBest && !needSeed) || validateSolutionExact(ctx, s.placements);
            if (validOk) {
                pop[i].fitness = candFit; pop[i].sol = std::move(s);
                if (needSeed) addDiverseSeed(*stripSeedsOut, pop[i].sol, 6);
                if (needBest) {
                    bestFit = pop[i].fitness; bestSol = pop[i].sol; improvedGen = true;
                    if (stopOnComplete && bestSol.complete) return explored;
                }
            } else pop[i].fitness = 1e17;
        }

        std::sort(pop.begin(), pop.end(), [](const GaInd& a, const GaInd& b) { return a.fitness < b.fitness; });
        stagnantGens = improvedGen ? 0 : (stagnantGens + 1);
        if (bestSol.complete && ((!ctx.isStripMode && ctx.totalRequested <= 20) || stagnantGens >= (ctx.isStripMode ? 12 : 5))) break;

        std::vector<GaInd> nextPop; nextPop.reserve(pop.size());
        nextPop.push_back(pop[0]);
        if (pop.size() > 1) nextPop.push_back(pop[1]);
        while (nextPop.size() < pop.size()) {
            size_t i1 = rng() % std::min<size_t>(pop.size(), 6), i2 = rng() % pop.size();
            GaInd child;
            child.seq = crossoverOrder(ctx, pop[i1].seq, pop[i2].seq, rng);
            child.mode = (rng() % 5 == 0) ? MODES[rng() % 6] : pop[i1].mode;
            child.greedyAngles = (rng() % 4 == 0) ? !pop[i1].greedyAngles : pop[i1].greedyAngles;
            size_t mutCnt = (!bestSol.complete && stagnantGens % 3 == 2) ? std::max<size_t>(2, child.seq.size() / 4) : 2;
            for (size_t m = 0; m < mutCnt && child.seq.size() >= 2; ++m) {
                std::swap(child.seq[rng() % child.seq.size()], child.seq[rng() % child.seq.size()]);
                size_t rp = rng() % child.seq.size();
                child.seq[rp].preferredOri = static_cast<int>(rng() % ctx.itemTypes[child.seq[rp].typeIdx].orientations.size());
            }
            nextPop.push_back(std::move(child));
        }
        pop = std::move(nextPop);
    }
    return explored;
}

SolutionState constructNfpPartial(const PreparedContext& ctx, NfpCache& nfp,
                                  const std::vector<PlacementState>& basePlaced,
                                  const std::vector<PieceOrderEntry>& order,
                                  PlacementMode mode, bool greedyAngles, bool avoidSoftDefects,
                                  std::chrono::steady_clock::time_point deadline,
                                  uint64_t graspSeed) {
    SolutionState sol;
    sol.placements = basePlaced;
    size_t numTypes = ctx.itemTypes.size();
    std::vector<std::vector<ClipEntry>> cache(numTypes);
    for (size_t t = 0; t < numTypes; ++t) cache[t].resize(ctx.itemTypes[t].orientations.size());

    int64_t curMaxX = 0, curMaxY = 0, curMinX = ctx.matW64, curMinY = ctx.matH64;
    for (const auto& bp : basePlaced) {
        const auto& ori = ctx.itemTypes[bp.typeIdx].orientations[bp.oriIdx];
        sol.placedAreaMm2 += ori.exactAreaMm2;
        curMaxX = std::max(curMaxX, bp.x64 + ori.exactBbox.maxX); curMaxY = std::max(curMaxY, bp.y64 + ori.exactBbox.maxY);
        curMinX = std::min(curMinX, bp.x64 + ori.exactBbox.minX); curMinY = std::min(curMinY, bp.y64 + ori.exactBbox.minY);
    }

    double mergeW = modeMergeWeight(ctx, mode);
    bool checkContact = (ctx.effectiveGapMm <= 1e-6);
    int maxCandCheck = (ctx.totalRequested >= 16) ? 32 : 48;
    std::mt19937_64 graspRng(graspSeed ? graspSeed : 1ULL);

    for (size_t step = 0; step < order.size(); ++step) {
        if (std::chrono::steady_clock::now() >= deadline) break;
        int ti = order[step].typeIdx;
        const auto& item = ctx.itemTypes[ti];
        int numOri = static_cast<int>(item.orientations.size());
        std::vector<int> oriTry;
        int pref = std::clamp(order[step].preferredOri, 0, numOri - 1);
        if (greedyAngles || numOri == 1 || sol.placements.empty()) {
            for (int r = 0, off = ctx.isStripMode ? pref : static_cast<int>(step % static_cast<size_t>(numOri)); r < numOri; ++r) oriTry.push_back((r + off) % numOri);
        } else oriTry.push_back(pref);

        auto tryOrientations = [&](const std::vector<int>& rots) {
            double bestScore = std::numeric_limits<double>::infinity();
            int bestOri = -1; int64_t bestX = 0, bestY = 0;
            struct Choice { double s; int o; int64_t x, y; } top[3] = {{1e30,-1,0,0},{1e30,-1,0,0},{1e30,-1,0,0}};
            int validTop = 0;

            for (int oi : rots) {
                if (std::chrono::steady_clock::now() >= deadline) break;
                ClipEntry& ce = cache[ti][oi];
                if (ce.exhausted) continue;
                if (!ce.initialized) {
                    ce.feasible = nfp.getStaticIfp(ti, oi, avoidSoftDefects);
                    ce.bbox = computePathsBbox(ce.feasible); ce.initialized = true;
                    if (ce.feasible.empty()) { ce.exhausted = true; continue; }
                }
                if (ce.syncedCount < sol.placements.size()) {
                    Clipper2Lib::Paths64 batch;
                    for (size_t k = ce.syncedCount; k < sol.placements.size(); ++k) {
                        const auto& pk = sol.placements[k];
                        const auto& entry = nfp.getOuterNfpEntry(pk.typeIdx, pk.oriIdx, ti, oi);
                        if (entry.paths.empty()) continue;
                        IRect tBox{entry.totalBbox.minX + pk.x64, entry.totalBbox.minY + pk.y64,
                                   entry.totalBbox.maxX + pk.x64, entry.totalBbox.maxY + pk.y64};
                        if (!tBox.intersects(ce.bbox, 2)) continue;
                        for (size_t ri = 0; ri < entry.paths.size(); ++ri) {
                            const auto& rb = entry.ringBboxes[ri];
                            IRect rBox{rb.minX + pk.x64, rb.minY + pk.y64, rb.maxX + pk.x64, rb.maxY + pk.y64};
                            if (rBox.intersects(ce.bbox, 2)) batch.push_back(Clipper2Lib::TranslatePath(entry.paths[ri], pk.x64, pk.y64));
                        }
                    }
                    ce.syncedCount = sol.placements.size();
                    if (!batch.empty()) {
                        ce.feasible = Clipper2Lib::Difference(ce.feasible, batch, Clipper2Lib::FillRule::NonZero);
                        if (ce.feasible.empty()) { ce.exhausted = true; continue; }
                        ce.bbox = computePathsBbox(ce.feasible);
                    }
                }
                const auto& ori = item.orientations[oi];
                double maxBonus = checkContact ? (ori.widthMm + ori.heightMm) * 2.0 * mergeW : 0.0;
                double maxAllowedBase = std::isfinite(bestScore) ? (bestScore + maxBonus) : 1e30;
                auto cands = buildScoredCandidates(ctx, item, ori, mode, ce.feasible, ce.bbox,
                                                   curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase);
                int checked = 0; size_t stoppedAt = cands.size();
                int64_t lx = std::numeric_limits<int64_t>::min(), ly = lx;
                auto evalSpot = [&](const CandPt& cp) {
                    int64_t cx = cp.x, cy = cp.y;
                    if (!verifySpotExactQuick(ctx, sol.placements, item, ori, cx, cy, avoidSoftDefects)) {
                        static constexpr int64_t DX[16] = {1,-1,0,0, 1,-1,1,-1, 2,-2,0,0, 2,-2,2,-2};
                        static constexpr int64_t DY[16] = {0,0,1,-1, 1,1,-1,-1, 0,0,2,-2, 2,2,-2,-2};
                        bool ok = false;
                        for (int d = 0; d < 16; ++d)
                            if (verifySpotExactQuick(ctx, sol.placements, item, ori, cx + DX[d], cy + DY[d], avoidSoftDefects)) { cx += DX[d]; cy += DY[d]; ok = true; break; }
                        if (!ok) return;
                    }
                    double bonus = checkContact ? calcContactBonus(ctx, sol.placements, ori, cx, cy) * mergeW : 0.0;
                    double total = cp.baseScore - bonus;
                    if (total < bestScore) { bestScore = total; bestOri = oi; bestX = cx; bestY = cy; }
                    Choice ch{total, oi, cx, cy};
                    for (int t = 0; t < 3; ++t) if (ch.s < top[t].s) std::swap(ch, top[t]);
                    if (validTop < 3) ++validTop;
                };
                for (size_t ci = 0; ci < cands.size(); ++ci) {
                    const auto& cp = cands[ci];
                    if (std::abs(cp.x - lx) <= 1 && std::abs(cp.y - ly) <= 1) continue;
                    lx = cp.x; ly = cp.y;
                    if (cp.baseScore - maxBonus >= bestScore) break;
                    evalSpot(cp); ++checked;
                    if (checked >= (bestOri >= 0 ? maxCandCheck : 256)) { stoppedAt = ci + 1; break; }
                }
                if (stoppedAt < cands.size() && bestOri >= 0) {
                    double bestSpanY = ctx.req.preferBottom ? toMm(ctx.matH64 - std::min(curMinY, bestY + ori.exactBbox.minY))
                                                            : toMm(std::max(curMaxY, bestY + ori.exactBbox.maxY));
                    int extra = 0;
                    for (size_t ci = stoppedAt; ci < cands.size() && extra < 16; ++ci) {
                        const auto& cp = cands[ci]; if (cp.baseScore - maxBonus >= bestScore) break;
                        bool flush = (cp.x <= item.minX64 - ori.exactBbox.minX + 5) || (cp.x >= item.maxX64 - ori.exactBbox.maxX - 5);
                        if (cp.newSpanY <= bestSpanY + 0.1 || flush) { ++extra; evalSpot(cp); }
                    }
                }
            }
            if (validTop > 0) {
                int pick = 0;
                if (graspSeed != 0 && validTop > 1) { uint64_t r = graspRng() % 100; pick = (r >= 88 && validTop >= 3) ? 2 : (r >= 68 ? 1 : 0); }
                const auto& ch = top[pick];
                PlacementState ps{static_cast<int>(sol.placements.size()), ti, ch.o, ch.x, ch.y, {}, {}};
                updatePlacementBox(ctx, ps); sol.placements.push_back(ps);
                sol.placedAreaMm2 += item.orientations[ch.o].exactAreaMm2;
                curMaxX = std::max(curMaxX, ps.exactBbox.maxX); curMaxY = std::max(curMaxY, ps.exactBbox.maxY);
                curMinX = std::min(curMinX, ps.exactBbox.minX); curMinY = std::min(curMinY, ps.exactBbox.minY);
                return true;
            }
            return false;
        };
        if (!tryOrientations(oriTry) && !greedyAngles && numOri > 1) {
            std::vector<int> fallback;
            for (int r = 0; r < numOri; ++r) if (r != oriTry[0]) fallback.push_back(r);
            tryOrientations(fallback);
        }
    }
    sol.placedCount = static_cast<int>(sol.placements.size());
    sol.usedLength64 = computeUsedLength64(ctx, sol.placements); sol.complete = (sol.placedCount == ctx.totalRequested);
    return sol;
}

IrregularResponse solve(const IrregularRequest& req) {
    IrregularResponse res; res.schemaVersion = req.schemaVersion;
    PreparedContext ctx = buildPreparedContext(req); res.sanitizedPartsCount = ctx.sanitizedCount;
    if (ctx.itemTypes.empty()) {
        res.status = "FEASIBLE";
        res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - ctx.startTime).count();
        return res;
    }
    const int workers = resolveWorkerThreads(req.threads);
    bool hasSoftDefects = false;
    for (const auto& it : ctx.itemTypes)
        for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) if (!it.isHardDefect[ei]) hasSoftDefects = true;

    NfpCache nfp(ctx);
    if (workers > 1) nfp.prewarmAll(hasSoftDefects, workers);

    auto totalBudget = ctx.deadline - ctx.startTime;
    int gaPct = ctx.isStripMode ? 26 : (ctx.totalRequested <= 20 ? 25 : (ctx.totalRequested <= 32 ? 32 : 42));
    auto gaDeadline = ctx.startTime + totalBudget * gaPct / 100;
    auto refineDeadline = ctx.deadline - std::chrono::milliseconds(std::min<int64_t>(220, std::max<int64_t>(50, req.timeLimitMs / 12)));

    SolutionState bestSol; std::vector<SolutionState> stripSeeds;
    int maxGen = (ctx.totalRequested >= 80) ? 14 : 32;
    int64_t exploredStates = gaEngineLoop(ctx, nfp, bestSol, &stripSeeds, 42424242ULL, maxGen, false, gaDeadline, workers);

    if (!bestSol.placements.empty() && std::chrono::steady_clock::now() < refineDeadline) {
        if (!bestSol.complete && lnsKnapsackRefine(ctx, nfp, bestSol, refineDeadline, workers)) ++exploredStates;
        if (bestSol.complete && std::chrono::steady_clock::now() < refineDeadline) {
            if (stripSeeds.empty()) stripSeeds.push_back(bestSol);
            size_t targetParallel = (workers > 1 && nfp.isConcurrentSafe() && (ctx.isStripMode || ctx.totalRequested >= 16))
                ? static_cast<size_t>(std::min(workers, 6))
                : ((ctx.isStripMode || ctx.totalRequested <= 48) ? std::min<size_t>(stripSeeds.size(), 2) : 1);

            if (targetParallel > 1 && stripSeeds.size() < targetParallel && std::chrono::steady_clock::now() + std::chrono::milliseconds(120) < refineDeadline) {
                static constexpr PlacementMode EXTRA_MODES[4] = {
                    PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::MIN_BBOX, PlacementMode::COMPACT_GRAVITY, PlacementMode::BOTTOM_LEFT
                };
                std::mt19937_64 sRng(778899ULL);
                for (int k = 0; k < 6 && stripSeeds.size() < targetParallel; ++k) {
                    auto seq = buildStrategyOrder(ctx, 14 + (k % 5), sRng);
                    auto s = constructNfpPartial(ctx, nfp, {}, seq, EXTRA_MODES[k % 4], (k % 2 == 0), true,
                        std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(90)), 1001ULL + k);
                    if (s.complete && validateSolutionExact(ctx, s.placements)) {
                        addDiverseSeed(stripSeeds, s, 6);
                        if (computeFitness(ctx, s) < computeFitness(ctx, bestSol)) bestSol = std::move(s);
                    }
                }
            }

            if (workers > 1 && stripSeeds.size() > 1 && nfp.isConcurrentSafe()) {
                size_t nThr = std::min<size_t>(targetParallel, stripSeeds.size());
                SharedBestStrip sharedBest;
                sharedBest.bestLen64.store(bestSol.usedLength64, std::memory_order_relaxed);
                sharedBest.sol = bestSol;
                std::atomic<int64_t> parExplored{0};
                std::vector<std::thread> threads;
                threads.reserve(nThr);
                for (size_t si = 0; si < nThr; ++si) {
                    threads.emplace_back([&, si]() {
                        NfpCache localNfp(ctx, &nfp, true);
                        SolutionState localSol = (si == 0) ? bestSol : stripSeeds[si];
                        bool chg = false;
                        if (ctx.isStripMode && ctx.totalRequested <= 96 && si == 1) {
                            chg = stripOrderIls(ctx, localNfp, localSol, refineDeadline, 20261129ULL + si * 10007ULL, &sharedBest);
                        } else {
                            chg = glsCompactStrip(ctx, localNfp, localSol, refineDeadline, 20261129ULL + si * 10007ULL, &sharedBest);
                        }
                        if (chg) parExplored.fetch_add(1, std::memory_order_relaxed);
                    });
                }
                for (auto& t : threads) t.join();
                exploredStates += parExplored.load(std::memory_order_relaxed);
                if (computeFitness(ctx, sharedBest.sol) < computeFitness(ctx, bestSol) && validateSolutionExact(ctx, sharedBest.sol.placements)) {
                    bestSol = std::move(sharedBest.sol);
                }
            } else {
                auto remMs = std::chrono::duration_cast<std::chrono::milliseconds>(refineDeadline - std::chrono::steady_clock::now()).count();
                size_t nSeeds = (!ctx.isStripMode && ctx.totalRequested <= 20) ? 1
                    : ((ctx.isStripMode || ctx.totalRequested <= 48) ? std::min<size_t>(stripSeeds.size(), 2) : 1);
                for (size_t si = 0; si < nSeeds && std::chrono::steady_clock::now() < refineDeadline; ++si) {
                    SolutionState seedSol = (si == 0) ? bestSol : stripSeeds[si];
                    auto seedEnd = (si + 1 == nSeeds) ? refineDeadline
                        : std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(std::max<int64_t>(250, remMs / static_cast<int64_t>(nSeeds))));
                    if (glsCompactStrip(ctx, nfp, seedSol, seedEnd, 20261129ULL + si * 10007ULL, nullptr)) ++exploredStates;
                    if (computeFitness(ctx, seedSol) < computeFitness(ctx, bestSol)) bestSol = std::move(seedSol);
                }
            }
        }
    }

    std::string valErr;
    if (!bestSol.placements.empty() && !validateSolutionExact(ctx, bestSol.placements, &valErr)) {
        while (!bestSol.placements.empty() && !validateSolutionExact(ctx, bestSol.placements, &valErr))
            bestSol.placements.pop_back();
        bestSol.placedCount = static_cast<int>(bestSol.placements.size());
        bestSol.placedAreaMm2 = computeSolutionArea(ctx, bestSol.placements);
        bestSol.usedLength64 = computeUsedLength64(ctx, bestSol.placements);
    }

    res.exploredStates = exploredStates;
    res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - ctx.startTime).count();
    if (bestSol.placements.empty()) {
        res.status = "NO_SOLUTION";
        res.message = valErr.empty() ? "No valid placement found" : valErr;
        return res;
    }
    res.status = "FEASIBLE";
    res.usedLengthMm = toMm(bestSol.usedLength64);
    res.placements.reserve(bestSol.placements.size());
    for (const auto& ps : bestSol.placements) {
        const auto& it = ctx.itemTypes[ps.typeIdx];
        res.placements.push_back({it.typeId, toMm(ps.x64), toMm(ps.y64), it.orientations[ps.oriIdx].angleDeg});
    }
    return res;
}

} // namespace cutkernel::irregular
