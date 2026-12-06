#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>
#include <thread>

namespace cutkernel::irregular {

namespace {

struct GaInd {
    std::vector<PieceOrderEntry> seq;
    PlacementMode mode = PlacementMode::COMPACT_GRAVITY;
    bool greedyAngles = true;
    double fitness = std::numeric_limits<double>::infinity();
    SolutionState sol;
};

std::vector<PieceOrderEntry> crossoverOrder(const PreparedContext& ctx, const std::vector<PieceOrderEntry>& p1,
                                            const std::vector<PieceOrderEntry>& p2, std::mt19937_64& rng) {
    size_t n = p1.size(), cut = (n > 2) ? (1 + rng() % (n - 1)) : n;
    std::vector<int> used(ctx.itemTypes.size(), 0);
    std::vector<PieceOrderEntry> child;
    child.reserve(n);
    for (size_t i = 0; i < cut; ++i) {
        child.push_back(p1[i]);
        used[p1[i].typeIdx]++;
    }
    for (const auto& e : p2) {
        if (used[e.typeIdx] < ctx.itemTypes[e.typeIdx].qty) {
            child.push_back(e);
            used[e.typeIdx]++;
        }
    }
    return child;
}

} // namespace

// On overfilled sheets, vary how many large pieces go down before smaller pieces fill the gaps.
void seedKnapsackByBatchSize(const PreparedContext& ctx, NfpCache& nfp, SolutionState& best,
                             std::chrono::steady_clock::time_point deadline) {
    std::mt19937_64 rng(42424242ULL);
    auto order = buildStrategyOrder(ctx, 5, rng); // ascending area, alternating half-turns
    if (order.empty()) return;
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

void addDiverseSeed(std::vector<SolutionState>& seeds, const SolutionState& cand, size_t maxSeeds) {
    if (!cand.complete || cand.placements.empty()) return;
    for (const auto& s : seeds) {
        if (s.usedLength64 == cand.usedLength64 && std::abs(s.placedAreaMm2 - cand.placedAreaMm2) < 1e-2) return;
    }
    seeds.push_back(cand);
    std::sort(seeds.begin(), seeds.end(), [](const auto& a, const auto& b) { return a.usedLength64 < b.usedLength64; });
    if (seeds.size() > maxSeeds) seeds.resize(maxSeeds);
}

bool detectMultiOriWithZero(const PreparedContext& ctx, std::vector<int>& outZeroOriIdx, bool& outAllZeroIsIdx0) {
    outZeroOriIdx.assign(ctx.itemTypes.size(), -1);
    outAllZeroIsIdx0 = true;
    bool hasMulti = false;
    for (size_t ti = 0; ti < ctx.itemTypes.size(); ++ti) {
        if (ctx.itemTypes[ti].qty <= 0) continue;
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
    const bool laserActive = (laser && laser->active);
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
        if (!laserActive && ctx.totalRequestedAreaMm2 <= ctx.matAreaMm2 * 0.88) {
            pushSeed(1, PlacementMode::MAX_CONTACT_LOCAL, true);
            pushSeed(14, PlacementMode::MAX_CONTACT_LOCAL, false);
            pushSeed(15, PlacementMode::BOTTOM_LEFT, false);
            pushSeed(17, PlacementMode::MAX_CONTACT_LOCAL, false);
            pushSeed(18, PlacementMode::COMPACT_GRAVITY, false);
        }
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
    int64_t explored = 0;
    int stagnantGens = 0;
    const bool parallelOk = (workerThreads > 1 && nfp.isFullyPrewarmed());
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
        if (bestSol.complete && ((!ctx.isStripMode && ctx.totalRequested <= 20)
                || (!ctx.isStripMode && !laserActive && stagnantGens >= 2 && (!stripSeedsOut || stripSeedsOut->size() >= 2))
                || stagnantGens >= (ctx.isStripMode ? 12 : 5))) break;

        std::vector<GaInd> nextPop;
        nextPop.reserve(pop.size());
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

void runZeroOrientationStripWorker(const PreparedContext& ctx, const NfpCache& nfp,
                                   const std::vector<int>& zeroOriIdx, bool allZeroIsIdx0,
                                   bool hasSoftDefects, std::chrono::steady_clock::time_point refineDeadline,
                                   SharedBestStrip& sharedBest, std::atomic<int64_t>& parExplored) {
    NfpCache localNfp(ctx, &nfp, true);
    PreparedContext zeroCtx = ctx;
    zeroCtx.progress = nullptr;
    zeroCtx.req.stagnationMs = 0;
    zeroCtx.deadline = refineDeadline;
    for (size_t ti = 0; ti < zeroCtx.itemTypes.size(); ++ti) {
        if (zeroOriIdx[ti] < 0) continue;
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
    int zeroNoImprove = 0;
    while (!ctx.shouldStopAt(refineDeadline) && zBest.complete) {
        auto sliceEnd = std::min(refineDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(300));
        zeroCtx.deadline = sliceEnd;
        bool sliceChg = false;
        if ((sliceIdx % 2) == 0) {
            sliceChg = glsCompactStrip(zeroCtx, zeroNfp, zBest, sliceEnd, 919201ULL + sliceIdx * 101ULL, nullptr, nullptr);
        } else {
            SolutionState ilsSol = (zSeeds.size() > 1 && sliceIdx == 1) ? zSeeds[1] : zBest;
            bool zChg = stripOrderIls(zeroCtx, zeroNfp, ilsSol, sliceEnd, 919301ULL + sliceIdx * 101ULL, nullptr, nullptr);
            if (zChg && ilsSol.usedLength64 < zBest.usedLength64 && validateSolutionExact(zeroCtx, ilsSol.placements)) {
                zBest = std::move(ilsSol);
                sliceChg = true;
            }
        }
        if (sliceIdx == 0 || zBest.usedLength64 < lastPromotedZeroLen) {
            lastPromotedZeroLen = zBest.usedLength64;
            promoteZeroSol(zBest);
            zeroNoImprove = 0;
        } else if (!sliceChg && ++zeroNoImprove >= 10) {
            break;
        }
        ++sliceIdx;
    }
}

} // namespace cutkernel::irregular
