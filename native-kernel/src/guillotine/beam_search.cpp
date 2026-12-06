#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <limits>
#include <mutex>
#include <numeric>
#include <thread>

namespace cutkernel::guillotine {

namespace {

class FlatHashSet {
public:
    void reset(size_t expectedItems) {
        size_t need = 16;
        size_t target = std::max<size_t>(16, expectedItems * 2 + 8);
        while (need < target) need <<= 1;
        if (keys_.size() < need) {
            keys_.assign(need, 0);
            stamps_.assign(need, 0);
            curStamp_ = 1;
        } else {
            ++curStamp_;
            if (curStamp_ == 0) {
                std::fill(stamps_.begin(), stamps_.end(), 0);
                curStamp_ = 1;
            }
        }
        mask_ = keys_.size() - 1;
    }

    bool insert(uint64_t key) {
        size_t pos = static_cast<size_t>((key ^ (key >> 33)) * 0xff51afd7ed558ccdULL) & mask_;
        while (stamps_[pos] == curStamp_) {
            if (keys_[pos] == key) return false;
            pos = (pos + 1) & mask_;
        }
        keys_[pos] = key;
        stamps_[pos] = curStamp_;
        return true;
    }

private:
    std::vector<uint64_t> keys_;
    std::vector<uint32_t> stamps_;
    uint32_t curStamp_ = 1;
    size_t mask_ = 0;
};

void reconstructActions(const SearchTreeArena& arena,
                        int64_t effSep,
                        int32_t leafIdx,
                        std::vector<PlacedAction>& out) {
    std::vector<PlacedAction> rev;
    int32_t cur = leafIdx;
    while (cur > 0) {
        const auto& nd = arena.node(cur);
        rev.push_back(nd.action);
        cur = nd.parent;
    }
    out.clear();
    out.reserve(rev.size());
    for (auto it = rev.rbegin(); it != rev.rend(); ++it) {
        const PlacedAction& a = *it;
        int rep = std::max(1, a.repeatCount);
        if (rep == 1) {
            out.push_back(a);
        } else {
            for (int k = 0; k < rep; ++k) {
                PlacedAction unit = a;
                unit.depth = (k == 0) ? a.depth : 3;
                unit.repeatCount = 1;
                unit.pv = a.pv + static_cast<int64_t>(k) * (a.dv + effSep);
                out.push_back(unit);
            }
        }
    }
}

int64_t computeMaxPv(const std::vector<PlacedAction>& actions) {
    int64_t bv = 0;
    for (const auto& a : actions) {
        bv = std::max(bv, a.pv + a.dv);
    }
    return bv;
}

struct SharedBeamState {
    std::mutex mtx;
    double bestNoSoftEffArea{0.0};
    std::atomic<int64_t> bestNoSoftArea{0};
    std::atomic<int64_t> bestNoSoftMaxV{std::numeric_limits<int64_t>::max()};
    std::atomic<int64_t> bestNoSoftUsedLen{std::numeric_limits<int64_t>::max()};
    std::atomic<int64_t> exploredNodes{0};
    std::atomic<int> beamWidthReached{0};
    std::atomic<bool> optimalStop{false};
    SearchOutcome& bestOutcome;

    explicit SharedBeamState(const ProblemContext& ctx, SearchOutcome& out) : bestOutcome(out) {
        if (out.hasSolution && out.bestSoftHits == 0) {
            bestNoSoftEffArea = out.bestEffectiveArea;
            bestNoSoftArea.store(out.bestArea, std::memory_order_relaxed);
            if (out.bestArea >= 0) {
                bestNoSoftMaxV.store(computeMaxPv(out.bestActions), std::memory_order_relaxed);
                if (out.bestUsedV > 0) {
                    bestNoSoftUsedLen.store(out.bestUsedV, std::memory_order_relaxed);
                }
            }
            int64_t spanAxis = ctx.transposed ? ctx.V : ctx.U;
            if (out.bestArea == ctx.totalDemandArea && out.bestPlacedCount == ctx.totalDemandPieces &&
                (!ctx.req.continuesAfterRegion || (out.bestUsedV > 0 && spanAxis > 0 && out.bestUsedV * spanAxis <= ctx.totalDemandArea))) {
                optimalStop.store(true, std::memory_order_relaxed);
            }
        }
    }

    struct ProgressSnapshot {
        int64_t area;
        double effectiveArea;
        int64_t usedLen;
    };

    ProgressSnapshot snapshotNoSoftProgress() {
        std::lock_guard<std::mutex> lk(mtx);
        return {
            bestNoSoftArea.load(std::memory_order_relaxed),
            bestNoSoftEffArea,
            bestNoSoftUsedLen.load(std::memory_order_relaxed)
        };
    }

    void updateMaxBeamWidth(int w) {
        int cur = beamWidthReached.load(std::memory_order_relaxed);
        while (w > cur && !beamWidthReached.compare_exchange_weak(cur, w, std::memory_order_relaxed)) {}
    }

    void tryCommitLeaf(const ProblemContext& ctx,
                       const SearchTreeArena& arena,
                       int32_t childIdx,
                       const CandidateMove& mv) {
        std::vector<PlacedAction> tmp;
        reconstructActions(arena, ctx.effSep, childIdx, tmp);
        int64_t exactUsedV = computeUsedV(ctx, tmp);
        double effArea = computeEffectiveAreaFromActions(ctx, mv.itemArea, tmp);

        bool committed = false;
        {
            std::lock_guard<std::mutex> lk(mtx);
            if (!isBetterState(mv.itemArea, effArea, mv.softHits, exactUsedV, mv.totalPlaced, bestOutcome)) {
                return;
            }
            bestOutcome.hasSolution = true;
            bestOutcome.bestArea = mv.itemArea;
            bestOutcome.bestEffectiveArea = effArea;
            bestOutcome.bestSoftHits = mv.softHits;
            bestOutcome.bestUsedV = exactUsedV;
            bestOutcome.bestPlacedCount = mv.totalPlaced;
            bestOutcome.bestActions = std::move(tmp);
            committed = true;

            if (mv.softHits == 0) {
                bestNoSoftEffArea = effArea;
                bestNoSoftArea.store(mv.itemArea, std::memory_order_relaxed);
                if (exactUsedV > 0) {
                    bestNoSoftUsedLen.store(exactUsedV, std::memory_order_relaxed);
                }
                if (mv.itemArea == ctx.totalDemandArea) {
                    bestNoSoftMaxV.store(computeMaxPv(bestOutcome.bestActions), std::memory_order_relaxed);
                    int64_t spanAxis = ctx.transposed ? ctx.V : ctx.U;
                    if (!ctx.req.continuesAfterRegion || (exactUsedV > 0 && spanAxis > 0 && exactUsedV * spanAxis <= ctx.totalDemandArea)) {
                        optimalStop.store(true, std::memory_order_relaxed);
                    }
                }
                if (mv.itemArea == ctx.U * ctx.V && mv.itemArea == ctx.totalDemandArea) {
                    optimalStop.store(true, std::memory_order_relaxed);
                }
            }
        }
        if (committed) {
            reportOutcomeProgress(ctx, mv.totalPlaced, exactUsedV, mv.itemArea);
        }
    }
};

void runBeamWorker(const ProblemContext& ctx,
                   const std::vector<int>& initialQty,
                   int workerId,
                   int nThreads,
                   int maxBeam,
                   SharedBeamState& shared) {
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
    FlatHashSet dedupSet;

    int round = 0;
    int stagnantMaxBeamRounds = 0;
    SharedBeamState::ProgressSnapshot lastSeen = shared.snapshotNoSoftProgress();
    const int minGuideRounds = (4 + nThreads - 1) / nThreads;
    const int stagnantThreshold = std::max(2, minGuideRounds);
    int beamWidth = (nThreads > 1 && ctx.totalDemandPieces < 200) ? 4 : 1;
    beamWidth = std::min(beamWidth, maxBeam);

    while (!ctx.timeUp() && !shared.optimalStop.load(std::memory_order_relaxed)) {
        GuideRule guide = (nThreads == 1)
            ? guides[round % 4]
            : guides[(workerId + round * nThreads) % 4];
        arena.clear();
        frontier.clear();
        int32_t rootIdx = arena.addRoot(initialQty);
        frontier.push_back(rootIdx);

        int64_t localExplored = 0;
        while (!frontier.empty() && !ctx.timeUp() && !shared.optimalStop.load(std::memory_order_relaxed)) {
            moves.clear();
            int64_t bestNoSoftArea = shared.bestNoSoftArea.load(std::memory_order_relaxed);
            int64_t bestNoSoftMaxV = (!ctx.transposed && bestNoSoftArea == ctx.totalDemandArea)
                ? shared.bestNoSoftMaxV.load(std::memory_order_relaxed)
                : std::numeric_limits<int64_t>::max();

            for (size_t fi = 0; fi < frontier.size(); ++fi) {
                if ((fi & 15) == 0 && (ctx.timeUp() || shared.optimalStop.load(std::memory_order_relaxed))) break;
                int32_t nid = frontier[fi];
                arena.extractRemainingQty(nid, remQtyScratch);
                expandSearchNode(ctx, arena, nid, remQtyScratch, guide, bestNoSoftArea, bestNoSoftMaxV, optScratch, moves);
                ++localExplored;
            }

            if (moves.empty() || ctx.timeUp() || shared.optimalStop.load(std::memory_order_relaxed)) break;

            orderIdx.resize(moves.size());
            std::iota(orderIdx.begin(), orderIdx.end(), 0);
            auto cmp = [&](int a, int b) {
                if (moves[a].guideScore != moves[b].guideScore) {
                    return moves[a].guideScore < moves[b].guideScore;
                }
                if (moves[a].itemArea != moves[b].itemArea) {
                    return moves[a].itemArea > moves[b].itemArea;
                }
                return moves[a].front.v1Curr < moves[b].front.v1Curr;
            };

            size_t topK = std::min<size_t>(orderIdx.size(), static_cast<size_t>(beamWidth) * 3);
            if (topK < orderIdx.size()) {
                std::partial_sort(orderIdx.begin(), orderIdx.begin() + static_cast<ptrdiff_t>(topK), orderIdx.end(), cmp);
            } else {
                std::sort(orderIdx.begin(), orderIdx.end(), cmp);
            }

            frontier.clear();
            dedupSet.reset(std::min<size_t>(orderIdx.size(), static_cast<size_t>(beamWidth) * 2));

            bool fullSorted = (topK >= orderIdx.size());
            size_t pos = 0;
            int64_t curBestArea = shared.bestNoSoftArea.load(std::memory_order_relaxed);
            while (pos < orderIdx.size() && static_cast<int>(frontier.size()) < beamWidth) {
                if (pos == topK && !fullSorted) {
                    std::sort(orderIdx.begin() + static_cast<ptrdiff_t>(topK), orderIdx.end(), cmp);
                    fullSorted = true;
                }
                const CandidateMove& mv = moves[orderIdx[pos++]];
                if (!dedupSet.insert(mv.layoutHash)) continue;

                int32_t childIdx = arena.addChild(mv);
                frontier.push_back(childIdx);

                // Commit leaf when potentially improving (full comparison done inside lock)
                if (mv.softHits == 0 && (mv.itemArea > curBestArea || (ctx.numKitGroups > 0 && mv.itemArea >= curBestArea / 2))) {
                    shared.tryCommitLeaf(ctx, arena, childIdx, mv);
                    curBestArea = shared.bestNoSoftArea.load(std::memory_order_relaxed);
                } else if (mv.softHits == 0 && mv.itemArea == curBestArea && mv.totalPlaced == ctx.totalDemandPieces) {
                    shared.tryCommitLeaf(ctx, arena, childIdx, mv);
                } else if (mv.softHits > 0 && curBestArea == 0) {
                    shared.tryCommitLeaf(ctx, arena, childIdx, mv);
                }
            }
            arena.advanceLayer();
        }
        shared.exploredNodes.fetch_add(localExplored, std::memory_order_relaxed);

        if (ctx.totalDemandPieces >= 1000 && round >= 0 &&
            shared.bestNoSoftArea.load(std::memory_order_relaxed) == ctx.totalDemandArea) {
            int64_t bv = shared.bestNoSoftUsedLen.load(std::memory_order_relaxed);
            if (bv > 0 && bv < std::numeric_limits<int64_t>::max()) {
                int64_t spanAxis = ctx.transposed ? ctx.V : ctx.U;
                double effUtil = static_cast<double>(ctx.totalDemandArea) /
                    (static_cast<double>(spanAxis) * static_cast<double>(bv));
                if (!ctx.req.continuesAfterRegion || effUtil >= 0.960) {
                    shared.optimalStop.store(true, std::memory_order_relaxed);
                }
            }
        }

        if (!ctx.timeUp()) {
            shared.updateMaxBeamWidth(beamWidth);
        }
        if (beamWidth >= maxBeam) {
            SharedBeamState::ProgressSnapshot cur = shared.snapshotNoSoftProgress();
            if (cur.area > lastSeen.area ||
                cur.effectiveArea > lastSeen.effectiveArea + 1e-3 ||
                (cur.area == lastSeen.area && cur.usedLen < lastSeen.usedLen)) {
                lastSeen = cur;
                stagnantMaxBeamRounds = 0;
            } else if (++stagnantMaxBeamRounds >= stagnantThreshold &&
                       round + 1 >= minGuideRounds &&
                       cur.area > 0) {
                break;
            }
        }
        ++round;
        if (beamWidth < maxBeam) {
            beamWidth = std::min(maxBeam, beamWidth * 2);
        }
    }
}

} // namespace

bool isBetterState(int64_t candArea,
                   double candEffectiveArea,
                   int32_t candSoftHits,
                   int64_t candUsedV,
                   int32_t candCount,
                   const SearchOutcome& best) {
    if (!best.hasSolution) return candCount > 0;
    if (candSoftHits != best.bestSoftHits) return candSoftHits < best.bestSoftHits;
    if (std::abs(candEffectiveArea - best.bestEffectiveArea) > 1e-3) {
        return candEffectiveArea > best.bestEffectiveArea;
    }
    if (candArea != best.bestArea) return candArea > best.bestArea;
    if (candUsedV != best.bestUsedV) return candUsedV < best.bestUsedV;
    return candCount > best.bestPlacedCount;
}

int64_t computeUsedV(const ProblemContext& ctx, const std::vector<PlacedAction>& actions) {
    int64_t maxV = 0;
    for (const auto& a : actions) {
        int64_t endCoord = ctx.transposed ? (a.pu + a.du) : (a.pv + a.dv);
        maxV = std::max(maxV, endCoord);
    }
    return maxV;
}

void runIterativeBeamSearch(const ProblemContext& ctx, SearchOutcome& bestOutcome) {
    if (ctx.allOptions.empty() || ctx.timeUp()) return;

    std::vector<int> initialQty(ctx.numTypes);
    for (int i = 0; i < ctx.numTypes; ++i) {
        initialQty[i] = ctx.items[i].qty;
    }

    int maxBeam = 4096;
    if (ctx.totalDemandPieces >= 1200) {
        maxBeam = 256;
    } else if (ctx.totalDemandPieces >= 400) {
        maxBeam = 512;
    }

    SharedBeamState shared(ctx, bestOutcome);
    if (shared.optimalStop.load(std::memory_order_relaxed)) {
        return;
    }
    int threadCap = (ctx.numTypes >= 500) ? 4 : 6;
    int nThreads = std::min(threadCap, resolveGuillotineThreads(ctx.req.threads));

    if (nThreads <= 1) {
        runBeamWorker(ctx, initialQty, 0, 1, maxBeam, shared);
    } else {
        std::vector<std::thread> threads;
        threads.reserve(static_cast<size_t>(nThreads));
        for (int t = 0; t < nThreads; ++t) {
            threads.emplace_back([&, t]() {
                runBeamWorker(ctx, initialQty, t, nThreads, maxBeam, shared);
            });
        }
        for (auto& th : threads) th.join();
    }

    bestOutcome.exploredNodes += shared.exploredNodes.load(std::memory_order_relaxed);
    bestOutcome.beamWidthReached = std::max(bestOutcome.beamWidthReached, shared.beamWidthReached.load(std::memory_order_relaxed));
}

} // namespace cutkernel::guillotine
