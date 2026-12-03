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

namespace {
struct ClipEntry { Clipper2Lib::Paths64 feasible; IRect bbox; size_t syncedCount = 0; bool initialized = false, exhausted = false; };
double modeMergeWeight(const PreparedContext& ctx, PlacementMode mode) {
    switch (mode) {
        case PlacementMode::MAX_CONTACT_LOCAL: return 3.2;
        case PlacementMode::CONTACT_CLUSTER:   return 1.8;
        case PlacementMode::MIN_BBOX:          return ctx.matWMm * 0.5;
        case PlacementMode::BOTTOM_LEFT:       return 0.05;
        default:                               return 0.35;
    }
}
} // namespace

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
    double kitPen = (!sol.complete && ctx.numKitGroups > 0) ? computeKitPenalty(ctx, sol.placements) : 0.0;
    return 1e12 * (unplacedA / std::max(1.0, ctx.matAreaMm2)) + 1e8 * unplacedC + kitPen
         + toMm(sol.usedLength64) * 1000.0 + sol.softPenalty * 1000.0;
}

namespace {

// On overfilled sheets, vary how many large pieces go down before smaller pieces fill the gaps.
void seedKnapsackByBatchSize(const PreparedContext& ctx, NfpCache& nfp, SolutionState& best,
                             std::chrono::steady_clock::time_point deadline) {
    std::mt19937_64 rng(42424242ULL);
    auto order = buildStrategyOrder(ctx, 5, rng); // ascending area, alternating half-turns
    const double largestArea = ctx.itemTypes[order.back().typeIdx].netArea;
    auto large = std::find_if(order.begin(), order.end(), [&](const PieceOrderEntry& piece) {
        return ctx.itemTypes[piece.typeIdx].netArea == largestArea;
    });
    if (large == order.begin()) return;
    for (auto front = order.begin(); large != order.end() && !ctx.shouldStopAt(deadline); ++front, ++large) {
        std::rotate(front, large, large + 1);
        auto candidate = constructNfpPartial(ctx, nfp, {}, order, PlacementMode::LEFT_BOTTOM, false, true, deadline);
        if (computeFitness(ctx, candidate) < computeFitness(ctx, best) && validateSolutionExact(ctx, candidate.placements)) {
            best = std::move(candidate);
            reportIrregularProgress(ctx, best);
        }
    }
}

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

bool detectMultiOriWithZero(const PreparedContext& ctx, std::vector<int>& outZeroOriIdx, bool& outAllZeroIsIdx0) {
    outZeroOriIdx.assign(ctx.itemTypes.size(), -1);
    outAllZeroIsIdx0 = true;
    bool hasMulti = false;
    for (size_t ti = 0; ti < ctx.itemTypes.size(); ++ti) {
        const auto& os = ctx.itemTypes[ti].orientations;
        if (os.size() > 1) hasMulti = true;
        int zIdx = -1;
        for (int oi = 0; oi < static_cast<int>(os.size()); ++oi) {
            if (normAngleDeg(os[oi].angleDeg) == 0) {
                zIdx = oi;
                break;
            }
        }
        if (zIdx < 0) {
            outZeroOriIdx.clear();
            outAllZeroIsIdx0 = false;
            return false;
        }
        if (zIdx != 0) outAllZeroIsIdx0 = false;
        outZeroOriIdx[ti] = zIdx;
    }
    return hasMulti;
}

} // namespace

int64_t gaEngineLoop(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::vector<SolutionState>* stripSeedsOut, uint64_t seedVal,
                     int maxGen, bool stopOnComplete, std::chrono::steady_clock::time_point deadline,
                     int workerThreads) {
    return gaEngineLoop(ctx, nfp, bestSol, stripSeedsOut, seedVal, maxGen, stopOnComplete, deadline, workerThreads, nullptr);
}

int64_t gaEngineLoop(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::vector<SolutionState>* stripSeedsOut, uint64_t seedVal,
                     int maxGen, bool stopOnComplete, std::chrono::steady_clock::time_point deadline,
                     int workerThreads, const LaserModel* laser) {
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
        if (ctx.totalRequested < 80) {
            pushSeed(1, PlacementMode::COMPACT_GRAVITY, true);     pushSeed(6, PlacementMode::MAX_CONTACT_LOCAL, true);
            pushSeed(7, PlacementMode::COMPACT_GRAVITY, true);     pushSeed(5, PlacementMode::MIN_BBOX, true);
            pushSeed(8, PlacementMode::LEFT_BOTTOM, false);        pushSeed(12, PlacementMode::LEFT_BOTTOM, false);
            pushSeed(10, PlacementMode::LEFT_BOTTOM, false);       pushSeed(11, PlacementMode::COMPACT_GRAVITY, true);
        }
        std::vector<int> zeroOriIdx;
        bool allZeroIdx0 = false;
        if (detectMultiOriWithZero(ctx, zeroOriIdx, allZeroIdx0)) {
            pushSeed(19, PlacementMode::MAX_CONTACT_LOCAL, false);
            pushSeed(19, PlacementMode::BOTTOM_LEFT, false);
            pushSeed(19, PlacementMode::COMPACT_GRAVITY, false);
            pushSeed(20, PlacementMode::MAX_CONTACT_LOCAL, false);
            pushSeed(21, PlacementMode::BOTTOM_LEFT, false);
        }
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

    if (ctx.numKitGroups > 0) {
        pop.push_back({buildKitBalancedOrder(ctx, rng), PlacementMode::MAX_CONTACT_LOCAL, true, 1e18, {}});
        pop.push_back({buildKitBalancedOrder(ctx, rng), PlacementMode::COMPACT_GRAVITY, false, 1e18, {}});
    }

    bool hasSoftDefects = false;
    for (const auto& it : ctx.itemTypes)
        for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) if (!it.isHardDefect[ei]) hasSoftDefects = true;
    double bestFit = bestSol.placements.empty() ? std::numeric_limits<double>::infinity() : computeFitness(ctx, bestSol);
    int64_t explored = 0; int stagnantGens = 0;
    const bool parallelOk = (workerThreads > 1 && nfp.isFullyPrewarmed());
    const bool laserActive = (laser && laser->active);
    std::atomic<int64_t> stripBound64{std::numeric_limits<int64_t>::max()};

    for (int gen = 0; gen < maxGen; ++gen) {
        if (gen > 0 && ctx.shouldStopAt(deadline)) break;
        bool improvedGen = false;
        if (ctx.isStripMode && !laserActive && bestSol.complete && (!stripSeedsOut || stripSeedsOut->size() >= 4)) {
            stripBound64.store(bestSol.usedLength64, std::memory_order_relaxed);
        }

        std::vector<size_t> toEval;
        toEval.reserve(pop.size());
        for (size_t i = 0; i < pop.size(); ++i) if (pop[i].fitness >= 1e17) toEval.push_back(i);

        auto evalOne = [&](NfpCache& localNfp, size_t idx) -> SolutionState {
            uint64_t gSeed = (ctx.totalRequested <= 32 && (gen > 0 || idx >= 14)) ? (seedVal + gen * 131ULL + idx * 17ULL) : 0ULL;
            const std::atomic<int64_t>* boundPtr = (ctx.isStripMode && ctx.totalRequested >= 80 && !laserActive && stripBound64.load(std::memory_order_relaxed) < std::numeric_limits<int64_t>::max())
                ? &stripBound64 : nullptr;
            auto s = constructNfpPartial(ctx, localNfp, {}, pop[idx].seq, pop[idx].mode, pop[idx].greedyAngles, true, deadline, gSeed, laser, boundPtr);
            if (!s.placements.empty()) {
                if (laserActive) {
                    s.softPenalty = evaluateLaserSolution(ctx, *laser, s.placements).softPenalty;
                    auto comp = s;
                    compactDirectional(ctx, comp.placements, ctx.maxY64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(35)));
                    comp.usedLength64 = computeUsedLength64(ctx, comp.placements);
                    comp.softPenalty = evaluateLaserSolution(ctx, *laser, comp.placements).softPenalty;
                    if (computeFitness(ctx, comp) < computeFitness(ctx, s)) s = std::move(comp);
                } else {
                    compactDirectional(ctx, s.placements, ctx.maxY64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(35)));
                    s.usedLength64 = computeUsedLength64(ctx, s.placements);
                }
            }
            if (hasSoftDefects && !s.complete && gen == 0 && idx == 0) {
                auto soft = constructNfpPartial(ctx, localNfp, {}, pop[idx].seq, pop[idx].mode, true, false, deadline, 0ULL, laser, nullptr);
                if (laserActive && !soft.placements.empty()) soft.softPenalty = evaluateLaserSolution(ctx, *laser, soft.placements).softPenalty;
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
                        if (!bestSol.placements.empty() && ctx.shouldStopAt(deadline)) break;
                        size_t k = cursor.fetch_add(1, std::memory_order_relaxed);
                        if (k >= toEval.size()) break;
                        evalResults[k] = evalOne(localNfp, toEval[k]);
                    }
                });
            }
            for (auto& w : workers) w.join();
        } else {
            for (size_t k = 0; k < toEval.size(); ++k) {
                if (!bestSol.placements.empty() && ctx.shouldStopAt(deadline)) break;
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
                    reportIrregularProgress(ctx, bestSol);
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
            if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, child.seq, nullptr);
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
    return constructNfpPartial(ctx, nfp, basePlaced, order, mode, greedyAngles, avoidSoftDefects, deadline, graspSeed, nullptr, nullptr);
}

SolutionState constructNfpPartial(const PreparedContext& ctx, NfpCache& nfp,
                                  const std::vector<PlacementState>& basePlaced,
                                  const std::vector<PieceOrderEntry>& order,
                                  PlacementMode mode, bool greedyAngles, bool avoidSoftDefects,
                                  std::chrono::steady_clock::time_point deadline,
                                  uint64_t graspSeed, const LaserModel* laser,
                                  const std::atomic<int64_t>* sharedMaxLen64) {
    SolutionState sol;
    sol.placements = basePlaced;
    sol.placements.reserve(basePlaced.size() + order.size());
    size_t numTypes = ctx.itemTypes.size();
    std::vector<std::vector<ClipEntry>> cache(numTypes);
    std::vector<std::vector<int64_t>> monoMinY(numTypes);
    for (size_t t = 0; t < numTypes; ++t) {
        size_t no = ctx.itemTypes[t].orientations.size();
        cache[t].resize(no);
        monoMinY[t].assign(no, std::numeric_limits<int64_t>::min());
    }

    int64_t curMaxX = 0, curMaxY = 0, curMinX = ctx.trimRightX64, curMinY = ctx.maxY64;
    std::vector<int> groupAngle(ctx.numOrientGroups, -1);
    for (const auto& bp : basePlaced) {
        const auto& bt = ctx.itemTypes[bp.typeIdx];
        const auto& ori = bt.orientations[bp.oriIdx];
        if (bt.orientGroupIdx >= 0 && groupAngle[bt.orientGroupIdx] < 0) {
            groupAngle[bt.orientGroupIdx] = normAngleDeg(ori.angleDeg);
        }
        sol.placedAreaMm2 += ori.exactAreaMm2;
        curMaxX = std::max(curMaxX, bp.x64 + ori.exactBbox.maxX); curMaxY = std::max(curMaxY, bp.y64 + ori.exactBbox.maxY);
        curMinX = std::min(curMinX, bp.x64 + ori.exactBbox.minX); curMinY = std::min(curMinY, bp.y64 + ori.exactBbox.minY);
    }

    const bool useGrid = (basePlaced.size() + order.size() >= 16);
    PlacementSpatialIndex grid;
    if (useGrid) {
        grid.init(ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, ctx.maxY64, 10, 24);
        grid.mark.resize(basePlaced.size() + order.size(), 0);
        for (size_t i = 0; i < basePlaced.size(); ++i) grid.insert(i, basePlaced[i].collBbox);
    }
    const PlacementSpatialIndex* gridPtr = useGrid ? &grid : nullptr;
    const bool laserActive = (laser && laser->active);
    const bool canUseMonoY = (!ctx.req.preferBottom && ctx.totalRequested >= 80 && ctx.isStripMode);

    double mergeW = modeMergeWeight(ctx, mode);
    bool useCommonEdge = (ctx.req.commonEdgeBonus > 0.0 && ctx.req.pieceGap <= ctx.req.kerf + 1e-6);
    bool checkContact = (ctx.effectiveGapMm <= 1e-6) || useCommonEdge;
    double ceScale = useCommonEdge ? (1.0 + std::min(5.0, ctx.req.commonEdgeBonus) * 0.2) : 1.0;
    int maxCandCheck = (ctx.totalRequested >= 80) ? 24 : ((ctx.totalRequested >= 16) ? 32 : 48);
    std::mt19937_64 graspRng(graspSeed ? graspSeed : 1ULL);

    for (size_t step = 0; step < order.size(); ++step) {
        if (ctx.shouldStopAt(deadline)) break;
        if (sharedMaxLen64 && ctx.isStripMode && !ctx.req.preferBottom &&
            curMaxY >= sharedMaxLen64->load(std::memory_order_relaxed) + 4000) {
            break;
        }
        int ti = order[step].typeIdx;
        const auto& item = ctx.itemTypes[ti];
        int numOri = static_cast<int>(item.orientations.size());
        int fixedDeg = (item.orientGroupIdx >= 0) ? groupAngle[item.orientGroupIdx] : -1;
        auto oriAllowed = [&](int oi) {
            return fixedDeg < 0 || normAngleDeg(item.orientations[oi].angleDeg) == fixedDeg;
        };
        std::vector<int> oriTry;
        int pref = std::clamp(order[step].preferredOri, 0, numOri - 1);
        if (greedyAngles || numOri == 1 || sol.placements.empty()) {
            for (int r = 0, off = ctx.isStripMode ? pref : static_cast<int>(step % static_cast<size_t>(numOri)); r < numOri; ++r) {
                int oi = (r + off) % numOri;
                if (oriAllowed(oi)) oriTry.push_back(oi);
            }
        } else if (oriAllowed(pref)) {
            oriTry.push_back(pref);
        }

        auto tryOrientations = [&](const std::vector<int>& rots) {
            double bestScore = std::numeric_limits<double>::infinity();
            int bestOri = -1; int64_t bestX = 0, bestY = 0;
            struct Choice { double s; int o; int64_t x, y; } top[3] = {{1e30,-1,0,0},{1e30,-1,0,0},{1e30,-1,0,0}};
            int validTop = 0;

            for (int oi : rots) {
                if (ctx.shouldStopAt(deadline)) break;
                ClipEntry& ce = cache[ti][oi];
                if (ce.exhausted) continue;
                if (!ce.initialized) {
                    ce.feasible = nfp.getStaticIfp(ti, oi, avoidSoftDefects);
                    ce.bbox = computePathsBbox(ce.feasible); ce.initialized = true;
                    if (ce.feasible.empty()) { ce.exhausted = true; continue; }
                }
                const int64_t floorY = (canUseMonoY && !item.patternMatchX && !item.patternMatchY)
                    ? monoMinY[ti][oi] : std::numeric_limits<int64_t>::min();
                if (floorY > ce.bbox.minY + 1500) {
                    Clipper2Lib::Rect64 rc(ce.bbox.minX - 2, floorY - 2, ce.bbox.maxX + 2, ce.bbox.maxY + 2);
                    if (rc.right > rc.left && rc.bottom > rc.top) {
                        ce.feasible = Clipper2Lib::RectClip(rc, ce.feasible);
                        if (ce.feasible.empty()) { ce.exhausted = true; continue; }
                        ce.bbox = computePathsBbox(ce.feasible);
                    }
                }
                // A single translation is checked against existing pieces by evalSpot below.
                if (ce.syncedCount < sol.placements.size() && (ce.bbox.width() > 0 || ce.bbox.height() > 0)) {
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
                double maxBonus = checkContact ? (ori.widthMm + ori.heightMm) * 2.0 * mergeW * ceScale : 0.0;
                double maxAllowedBase = std::isfinite(bestScore) ? (bestScore + maxBonus) : 1e30;
                int64_t droppedMinY = std::numeric_limits<int64_t>::max();
                auto cands = buildScoredCandidates(ctx, item, ori, mode, ce.feasible, ce.bbox,
                                                   curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase,
                                                   floorY, &droppedMinY);
                int checked = 0; size_t stoppedAt = cands.size();
                int64_t lx = 0, ly = 0;
                int64_t minValidYInOri = std::numeric_limits<int64_t>::max();
                auto evalSpot = [&](const CandPt& cp) {
                    int64_t cx = cp.x, cy = cp.y;
                    if (!verifySpotExactQuick(ctx, sol.placements, item, ori, cx, cy, avoidSoftDefects, gridPtr)) {
                        static constexpr int64_t DX[16] = {1,-1,0,0, 1,-1,1,-1, 2,-2,0,0, 2,-2,2,-2};
                        static constexpr int64_t DY[16] = {0,0,1,-1, 1,1,-1,-1, 0,0,2,-2, 2,2,-2,-2};
                        bool ok = false;
                        for (int d = 0; d < 16; ++d)
                            if (verifySpotExactQuick(ctx, sol.placements, item, ori, cx + DX[d], cy + DY[d], avoidSoftDefects, gridPtr)) { cx += DX[d]; cy += DY[d]; ok = true; break; }
                        if (!ok) return;
                    }
                    minValidYInOri = std::min(minValidYInOri, cy);
                    double bonus = checkContact ? calcContactBonus(ctx, sol.placements, ori, cx, cy, gridPtr) * mergeW * ceScale : 0.0;
                    double lPen = laserActive ? scoreLaserCandidate(ctx, *laser, sol.placements, gridPtr, ti, oi, cx, cy) : 0.0;
                    double total = cp.baseScore - bonus + lPen;
                    if (total < bestScore) { bestScore = total; bestOri = oi; bestX = cx; bestY = cy; }
                    Choice ch{total, oi, cx, cy};
                    for (int t = 0; t < 3; ++t) if (ch.s < top[t].s) std::swap(ch, top[t]);
                    if (validTop < 3) ++validTop;
                };
                for (size_t ci = 0; ci < cands.size(); ++ci) {
                    const auto& cp = cands[ci];
                    if (ci > 0 && std::abs(cp.x - lx) <= 1 && std::abs(cp.y - ly) <= 1) continue;
                    lx = cp.x; ly = cp.y;
                    if (cp.baseScore - maxBonus >= bestScore) { stoppedAt = ci; break; }
                    evalSpot(cp); ++checked;
                    if (checked >= (bestOri >= 0 ? maxCandCheck : 256)) { stoppedAt = ci + 1; break; }
                }
                if (stoppedAt < cands.size() && bestOri >= 0) {
                    double bestSpanY = ctx.req.preferBottom ? toMm(ctx.maxY64 - std::min(curMinY, bestY + ori.exactBbox.minY))
                                                            : toMm(std::max(curMaxY, bestY + ori.exactBbox.maxY));
                    int extra = 0;
                    for (size_t ci = stoppedAt; ci < cands.size() && extra < 16; ++ci) {
                        const auto& cp = cands[ci]; if (cp.baseScore - maxBonus >= bestScore) break;
                        bool flush = (cp.x <= item.minX64 - ori.exactBbox.minX + 5) || (cp.x >= item.maxX64 - ori.exactBbox.maxX - 5);
                        if (cp.newSpanY <= bestSpanY + 0.1 || flush) { ++extra; evalSpot(cp); }
                        else droppedMinY = std::min(droppedMinY, cp.y);
                    }
                    for (size_t ci = stoppedAt + static_cast<size_t>(extra); ci < cands.size(); ++ci) {
                        droppedMinY = std::min(droppedMinY, cands[ci].y);
                    }
                } else {
                    for (size_t ci = stoppedAt; ci < cands.size(); ++ci) droppedMinY = std::min(droppedMinY, cands[ci].y);
                }
                if (canUseMonoY && !item.patternMatchX && !item.patternMatchY) {
                    int64_t safeFloorY = std::min(droppedMinY, minValidYInOri);
                    if (safeFloorY < std::numeric_limits<int64_t>::max() / 2 && safeFloorY - 200 > monoMinY[ti][oi]) {
                        monoMinY[ti][oi] = safeFloorY - 200;
                    }
                }
            }
            if (validTop > 0) {
                int pick = 0;
                if (graspSeed != 0 && validTop > 1) { uint64_t r = graspRng() % 100; pick = (r >= 88 && validTop >= 3) ? 2 : (r >= 68 ? 1 : 0); }
                const auto& ch = top[pick];
                size_t newIdx = sol.placements.size();
                PlacementState ps{static_cast<int>(newIdx), ti, ch.o, ch.x, ch.y, {}, {}};
                updatePlacementBox(ctx, ps); sol.placements.push_back(ps);
                if (useGrid) grid.insert(newIdx, ps.collBbox);
                if (item.orientGroupIdx >= 0 && groupAngle[item.orientGroupIdx] < 0) {
                    groupAngle[item.orientGroupIdx] = normAngleDeg(item.orientations[ch.o].angleDeg);
                }
                sol.placedAreaMm2 += item.orientations[ch.o].exactAreaMm2;
                curMaxX = std::max(curMaxX, ps.exactBbox.maxX); curMaxY = std::max(curMaxY, ps.exactBbox.maxY);
                curMinX = std::min(curMinX, ps.exactBbox.minX); curMinY = std::min(curMinY, ps.exactBbox.minY);
                return true;
            }
            return false;
        };
        if (!tryOrientations(oriTry) && (!greedyAngles || oriTry.empty()) && numOri > 1) {
            std::vector<int> fallback;
            for (int r = 0; r < numOri; ++r) {
                if (oriAllowed(r) && std::find(oriTry.begin(), oriTry.end(), r) == oriTry.end()) {
                    fallback.push_back(r);
                }
            }
            if (!fallback.empty()) tryOrientations(fallback);
        }
    }
    sol.placedCount = static_cast<int>(sol.placements.size());
    sol.usedLength64 = computeUsedLength64(ctx, sol.placements); sol.complete = (sol.placedCount == ctx.totalRequested);
    return sol;
}

IrregularResponse solve(const IrregularRequest& req) {
    return solve(req, cutkernel::IncumbentCallback{});
}

IrregularResponse solve(const IrregularRequest& req, cutkernel::IncumbentCallback onIncumbent) {
    IrregularResponse res; res.schemaVersion = req.schemaVersion;
    PreparedContext ctx = buildPreparedContext(req); res.sanitizedPartsCount = ctx.sanitizedCount;
    ctx.progress = std::make_shared<SolveProgressMonitor>(
        ctx.startTime, ctx.deadline, req.stagnationMs, req.streamIncumbents, std::move(onIncumbent));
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
    const LaserModel laserModel = buildLaserModel(ctx);

    auto totalBudget = ctx.deadline - ctx.startTime;
    int gaPct = ctx.isStripMode ? (ctx.totalRequested >= 80 ? 22 : 26) : (ctx.totalRequested <= 20 ? 25 : (ctx.totalRequested <= 32 ? 32 : 42));
    auto gaDeadline = ctx.startTime + totalBudget * gaPct / 100;
    auto refineDeadline = ctx.deadline - std::chrono::milliseconds(std::min<int64_t>(220, std::max<int64_t>(50, req.timeLimitMs / 12)));

    SolutionState bestSol; std::vector<SolutionState> stripSeeds;
    if (!ctx.isStripMode && !laserModel.active && ctx.numKitGroups == 0 && ctx.numOrientGroups == 0 &&
        ctx.itemTypes.size() > 1 && ctx.totalRequestedAreaMm2 > ctx.matAreaMm2) {
        seedKnapsackByBatchSize(ctx, nfp, bestSol, ctx.startTime + totalBudget / 10);
    }
    bool usePeriodicPre = ctx.isStripMode && ctx.isRectMaterial && ctx.totalRequested >= 16 &&
                          ctx.totalRequested <= 80 && !laserModel.active &&
                          ctx.exclusions.empty() && ctx.numOrientGroups == 0;
    if (usePeriodicPre && !ctx.shouldStopAt(refineDeadline)) {
        auto periodicDur = (ctx.totalRequested < 28)
            ? std::min(totalBudget * 18 / 100, std::chrono::duration_cast<decltype(totalBudget)>(std::chrono::milliseconds(900)))
            : (totalBudget * 44 / 100);
        auto periodicDead = std::min(refineDeadline, ctx.startTime + periodicDur);
        if (buildPeriodicStripSeeds(ctx, nfp, workers, periodicDead, bestSol, stripSeeds) && bestSol.complete) {
            if (ctx.totalRequested < 28) {
                auto smallGaDur = std::min(totalBudget * 18 / 100, std::chrono::duration_cast<decltype(totalBudget)>(std::chrono::milliseconds(900)));
                gaDeadline = std::min(refineDeadline, std::chrono::steady_clock::now() + smallGaDur);
            } else {
                gaDeadline = std::min(refineDeadline, std::chrono::steady_clock::now() + totalBudget * 8 / 100);
            }
        }
    }
    int maxGen = bestSol.complete ? 4 : ((ctx.totalRequested >= 80) ? 14 : 32);
    int64_t exploredStates = gaEngineLoop(ctx, nfp, bestSol, &stripSeeds, 42424242ULL, maxGen, false, gaDeadline, workers, &laserModel);

    if (!bestSol.placements.empty() && !ctx.shouldStopAt(refineDeadline)) {
        if (!bestSol.complete && lnsKnapsackRefine(ctx, nfp, bestSol, refineDeadline, workers)) ++exploredStates;
        if (bestSol.complete && !ctx.shouldStopAt(refineDeadline)) {
            if (stripSeeds.empty()) stripSeeds.push_back(bestSol);
            size_t targetParallel = (workers > 1 && nfp.isConcurrentSafe() && (ctx.isStripMode || ctx.totalRequested >= 16))
                ? static_cast<size_t>(std::min(workers, 6))
                : ((ctx.isStripMode || ctx.totalRequested <= 48) ? std::min<size_t>(stripSeeds.size(), 2) : 1);

            if (targetParallel > 1 && stripSeeds.size() < targetParallel && !ctx.shouldStopAt(refineDeadline - std::chrono::milliseconds(120))) {
                static constexpr PlacementMode EXTRA_MODES[4] = {
                    PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::MIN_BBOX, PlacementMode::COMPACT_GRAVITY, PlacementMode::BOTTOM_LEFT
                };
                std::mt19937_64 sRng(778899ULL);
                for (int k = 0; k < 6 && stripSeeds.size() < targetParallel && !ctx.shouldStopAt(refineDeadline); ++k) {
                    auto seq = buildStrategyOrder(ctx, 14 + (k % 5), sRng);
                    auto s = constructNfpPartial(ctx, nfp, {}, seq, EXTRA_MODES[k % 4], (k % 2 == 0), true,
                        std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(90)), 1001ULL + k, &laserModel, nullptr);
                    if (s.complete && validateSolutionExact(ctx, s.placements)) {
                        if (laserModel.active) s.softPenalty = evaluateLaserSolution(ctx, laserModel, s.placements).softPenalty;
                        addDiverseSeed(stripSeeds, s, 6);
                        if (computeFitness(ctx, s) < computeFitness(ctx, bestSol)) {
                            bestSol = std::move(s);
                            reportIrregularProgress(ctx, bestSol);
                        }
                    }
                }
            }

            std::vector<int> zeroOriIdx;
            bool allZeroIsIdx0 = false;
            const bool multiOriWithZero = (ctx.isStripMode && !laserModel.active &&
                                           detectMultiOriWithZero(ctx, zeroOriIdx, allZeroIsIdx0));

            if (workers > 1 && (stripSeeds.size() > 1 || ctx.isStripMode) && nfp.isConcurrentSafe() && !ctx.shouldStopAt(refineDeadline)) {
                size_t nThr = ctx.isStripMode ? targetParallel : std::min<size_t>(targetParallel, stripSeeds.size());
                SharedBestStrip sharedBest;
                sharedBest.bestLen64.store(bestSol.usedLength64, std::memory_order_relaxed);
                sharedBest.sol = bestSol;
                std::atomic<int64_t> parExplored{0};
                std::vector<std::thread> threads;
                threads.reserve(nThr);
                const bool useZeroWorker = (multiOriWithZero && nThr >= 3);
                for (size_t si = 0; si < nThr; ++si) {
                    threads.emplace_back([&, si]() {
                        NfpCache localNfp(ctx, &nfp, true);
                        if (useZeroWorker && si == nThr - 1) {
                            PreparedContext zeroCtx = ctx;
                            zeroCtx.progress = nullptr;
                            zeroCtx.req.stagnationMs = 0;
                            zeroCtx.deadline = refineDeadline;
                            for (size_t ti = 0; ti < zeroCtx.itemTypes.size(); ++ti) {
                                PreparedOri zOri = ctx.itemTypes[ti].orientations[zeroOriIdx[ti]];
                                zOri.oriIdx = 0;
                                zeroCtx.itemTypes[ti].orientations.clear();
                                zeroCtx.itemTypes[ti].orientations.push_back(std::move(zOri));
                            }
                            NfpCache zeroNfp(zeroCtx, allZeroIsIdx0 ? &nfp : nullptr, allZeroIsIdx0);
                            if (!allZeroIsIdx0 && zeroCtx.totalRequested <= 40) {
                                zeroNfp.prewarmAll(hasSoftDefects, 1);
                            }

                            SolutionState zBest;
                            std::vector<SolutionState> zSeeds;
                            int64_t lastPromotedZeroLen = std::numeric_limits<int64_t>::max();
                            auto promoteZeroSol = [&](const SolutionState& zSol) {
                                if (!zSol.complete || zSol.placements.empty()) return;
                                SolutionState lifted = zSol;
                                for (auto& p : lifted.placements) {
                                    p.oriIdx = zeroOriIdx[p.typeIdx];
                                    updatePlacementBox(ctx, p);
                                }
                                compactDirectional(ctx, lifted.placements, ctx.maxY64,
                                                   std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(25)));
                                lifted.usedLength64 = computeUsedLength64(ctx, lifted.placements);
                                nfpSlideDownPass(ctx, lifted.placements, lifted.usedLength64, localNfp,
                                                 std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40)));
                                lifted.usedLength64 = computeUsedLength64(ctx, lifted.placements);
                                orientFlipCompactionPass(ctx, lifted.placements, lifted.usedLength64, localNfp,
                                                         std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(50)));
                                lifted.usedLength64 = computeUsedLength64(ctx, lifted.placements);
                                lifted.placedCount = static_cast<int>(lifted.placements.size());
                                lifted.placedAreaMm2 = computeSolutionArea(ctx, lifted.placements);
                                lifted.complete = (lifted.placedCount == ctx.totalRequested);
                                if (lifted.complete &&
                                    lifted.usedLength64 < sharedBest.bestLen64.load(std::memory_order_relaxed) &&
                                    validateSolutionExact(ctx, lifted.placements)) {
                                    publishSharedBest(&sharedBest, lifted);
                                    reportIrregularProgress(ctx, lifted);
                                    parExplored.fetch_add(1, std::memory_order_relaxed);
                                }
                            };

                            auto slice1End = std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(350));
                            gaEngineLoop(zeroCtx, zeroNfp, zBest, &zSeeds, 919191ULL, 14, false, slice1End, 1, nullptr);
                            if (zBest.complete && validateSolutionExact(zeroCtx, zBest.placements)) {
                                lastPromotedZeroLen = zBest.usedLength64;
                                promoteZeroSol(zBest);
                            }
                            if (zSeeds.empty() && zBest.complete) zSeeds.push_back(zBest);

                            int sliceIdx = 0;
                            while (!ctx.shouldStopAt(refineDeadline) && zBest.complete) {
                                auto sliceEnd = std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(300));
                                zeroCtx.deadline = sliceEnd;
                                if ((sliceIdx % 2) == 0) {
                                    glsCompactStrip(zeroCtx, zeroNfp, zBest, sliceEnd, 919201ULL + sliceIdx * 101ULL, nullptr, nullptr);
                                } else {
                                    SolutionState ilsSol = (zSeeds.size() > 1 && sliceIdx == 1) ? zSeeds[1] : zBest;
                                    bool zChg = stripOrderIls(zeroCtx, zeroNfp, ilsSol, sliceEnd, 919301ULL + sliceIdx * 101ULL, nullptr, nullptr);
                                    if (zChg && ilsSol.usedLength64 < zBest.usedLength64 && validateSolutionExact(zeroCtx, ilsSol.placements)) {
                                        zBest = std::move(ilsSol);
                                    }
                                }
                                if (sliceIdx == 0 || zBest.usedLength64 < lastPromotedZeroLen) {
                                    lastPromotedZeroLen = zBest.usedLength64;
                                    promoteZeroSol(zBest);
                                }
                                ++sliceIdx;
                            }
                            return;
                        }

                        SolutionState localSol = (si == 0 || si >= stripSeeds.size()) ? bestSol : stripSeeds[si];
                        bool chg = false;
                        if (ctx.isStripMode && ctx.totalRequested <= 140 &&
                            (si == 1 || (useZeroWorker && nThr >= 4 && si == 2))) {
                            chg = stripOrderIls(ctx, localNfp, localSol, refineDeadline, 20261129ULL + si * 10007ULL, &sharedBest, &laserModel);
                        } else {
                            chg = glsCompactStrip(ctx, localNfp, localSol, refineDeadline, 20261129ULL + si * 10007ULL, &sharedBest, &laserModel);
                        }
                        if (chg) parExplored.fetch_add(1, std::memory_order_relaxed);
                    });
                }
                for (auto& t : threads) t.join();
                exploredStates += parExplored.load(std::memory_order_relaxed);
                if (computeFitness(ctx, sharedBest.sol) < computeFitness(ctx, bestSol) && validateSolutionExact(ctx, sharedBest.sol.placements)) {
                    bestSol = std::move(sharedBest.sol);
                    reportIrregularProgress(ctx, bestSol);
                }
            } else {
                auto remMs = std::chrono::duration_cast<std::chrono::milliseconds>(refineDeadline - std::chrono::steady_clock::now()).count();
                size_t nSeeds = (!ctx.isStripMode && ctx.totalRequested <= 20) ? 1
                    : ((ctx.isStripMode || ctx.totalRequested <= 48) ? std::min<size_t>(stripSeeds.size(), 2) : 1);
                for (size_t si = 0; si < nSeeds && !ctx.shouldStopAt(refineDeadline); ++si) {
                    SolutionState seedSol = (si == 0) ? bestSol : stripSeeds[si];
                    auto seedEnd = (si + 1 == nSeeds) ? refineDeadline
                        : std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(std::max<int64_t>(250, remMs / static_cast<int64_t>(nSeeds))));
                    if (glsCompactStrip(ctx, nfp, seedSol, seedEnd, 20261129ULL + si * 10007ULL, nullptr, &laserModel)) ++exploredStates;
                    if (computeFitness(ctx, seedSol) < computeFitness(ctx, bestSol)) {
                        bestSol = std::move(seedSol);
                        reportIrregularProgress(ctx, bestSol);
                    }
                }
            }
        }
    }

    if (!laserModel.active && bestSol.complete && bestSol.placements.size() <= 48 &&
        !ctx.shouldStopAt(ctx.deadline - std::chrono::milliseconds(40))) {
        SolutionState polished = bestSol;
        if (orientFlipCompactionPass(ctx, polished.placements, polished.usedLength64, nfp,
                                     std::min(ctx.deadline - std::chrono::milliseconds(20),
                                              std::chrono::steady_clock::now() + std::chrono::milliseconds(80))) &&
            validateSolutionExact(ctx, polished.placements)) {
            bestSol = std::move(polished);
            bestSol.placedCount = static_cast<int>(bestSol.placements.size());
            bestSol.placedAreaMm2 = computeSolutionArea(ctx, bestSol.placements);
            reportIrregularProgress(ctx, bestSol);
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
    if (laserModel.active) {
        LaserEvalStats lst = evaluateLaserSolution(ctx, laserModel, bestSol.placements);
        res.leadInValidCount = lst.leadInValidCount;
        res.leadInBlockedCount = lst.leadInBlockedCount;
        res.thermalHotspotCount = lst.thermalHotspotCount;
    }
    res.placements.reserve(bestSol.placements.size());
    for (const auto& ps : bestSol.placements) {
        const auto& it = ctx.itemTypes[ps.typeIdx];
        res.placements.push_back({it.typeId, toMm(ps.x64), toMm(ps.y64), it.orientations[ps.oriIdx].angleDeg});
    }
    return res;
}

} // namespace cutkernel::irregular
