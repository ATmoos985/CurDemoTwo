#include "cutkernel/irregular_multi_bin_protocol.hpp"
#include "cutkernel/irregular_internal.hpp"
#include "cutkernel/irregular_solver.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <memory>
#include <numeric>
#include <set>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace cutkernel::irregular {

namespace {

using Clock = std::chrono::steady_clock;

struct BinPoolEntry {
    int poolIdx = 0, maxCopies = 1;
    IrregularBinSpec spec;
    double effWidth = 0.0, effHeight = 0.0, usableW = 0.0, usableH = 0.0, netAreaMm2 = 0.0, costPerMm2 = 0.0;
};
struct AllocatedBin {
    int poolIdx = 0;
    IrregularBinAllocationOut out;
    std::vector<int> counts;
    double placedAreaMm2 = 0.0, consumedAreaMm2 = 0.0;
};
struct PlanSummary {
    int totalPlaced = 0, binsUsed = 0, remnantBinsUsed = 0;
    double totalCost = 0.0, totalConsumedMm2 = 0.0, totalPlacedMm2 = 0.0, overallUtilPct = 0.0;
};
struct MultiBinPlan { std::vector<AllocatedBin> allocs; PlanSummary summary; };
struct BinTemplate {
    PreparedContext ctx;
    std::unique_ptr<NfpCache> staticNfp;
};
struct SolverContext {
    const IrregularMultiBinRequest& req;
    Clock::time_point startTime, deadline;
    std::vector<BinPoolEntry> pool;
    std::vector<IrregularItemType> items;
    std::vector<double> itemNetAreaMm2;
    std::vector<std::vector<std::pair<double, double>>> itemOriDims;
    std::unordered_map<int, int> typeIdToIdx;
    int totalRequested = 0;
    bool hasCostInfo = false;
    PreparedContext masterCtx;
    std::unique_ptr<NfpCache> masterNfp;
    mutable std::vector<std::unique_ptr<BinTemplate>> binTemplates;

    int64_t remainingMs() const {
        auto now = Clock::now();
        return (now >= deadline) ? 0 : std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
    }
    bool timeUp() const { return Clock::now() >= deadline; }
    const NfpCache* getBinStaticNfp(int poolIdx) const;
};
enum class OrderingMode { StrategyPrimary, RemnantSmallFirst, RemnantLargeFirst, CostPerAreaAsc, UnitCostAsc, FitMatch };

double clampPos(double v) { return v > 0.0 ? v : 0.0; }
int sumQty(const std::vector<int>& q) { int s = 0; for (int v : q) s += std::max(0, v); return s; }
void subCounts(std::vector<int>& rem, const std::vector<int>& dec) {
    for (size_t i = 0; i < rem.size(); ++i) rem[i] = std::max(0, rem[i] - dec[i]);
}
double computePolyAreaMm2(const std::vector<Point2D>& pts) {
    auto p = sanitizePolygon(pts, nullptr);
    return p.size() >= 3 ? polygonAreaMm2(p) : 0.0;
}
double computeItemNetAreaMm2(const IrregularItemType& it) {
    if (it.netArea > 0.0) return it.netArea;
    if (it.orientations.empty()) return 0.0;
    double area = computePolyAreaMm2(it.orientations[0].outer);
    for (const auto& h : it.orientations[0].holes) area -= computePolyAreaMm2(h);
    return std::max(0.0, area);
}
std::pair<double, double> computeOriDims(const OrientationSpec& ori) {
    if (ori.width > 0.0 && ori.height > 0.0) return {ori.width, ori.height};
    auto p = sanitizePolygon(ori.outer, nullptr);
    if (p.size() < 3) return {0.0, 0.0};
    IRect b = computeBbox(p);
    return {toMm(b.width()), toMm(b.height())};
}

IrregularRequest buildSingleReq(const SolverContext& ctx, const BinPoolEntry& bin,
                                const std::vector<int>& qtyVec, int64_t timeMs) {
    IrregularRequest sreq{ctx.req.schemaVersion, ctx.req.mode, std::max<int64_t>(50, timeMs), ctx.req.threads,
                          false, 0, bin.effWidth, bin.effHeight, bin.spec.materialOuter, bin.spec.materialHoles,
                          clampPos(bin.spec.trimLeft), clampPos(bin.spec.trimRight),
                          clampPos(bin.spec.trimTop), clampPos(bin.spec.trimBottom),
                          clampPos(ctx.req.pieceGap), clampPos(ctx.req.kerf), ctx.req.commonEdgeBonus,
                          false, false, clampPos(ctx.req.leadInMm), clampPos(ctx.req.thermalSpreadRadiusMm),
                          clampPos(ctx.req.thermalPenaltyWeight), clampPos(ctx.req.microJointMinEdgeMm),
                          bin.spec.exclusions, {}};
    for (size_t i = 0; i < ctx.items.size(); ++i) {
        if (qtyVec[i] <= 0) continue;
        IrregularItemType it = ctx.items[i];
        it.qty = qtyVec[i]; it.netArea = ctx.itemNetAreaMm2[i];
        it.minX = std::clamp(it.minX, 0.0, bin.effWidth);
        it.maxX = (it.maxX > 0.0) ? std::min(it.maxX, bin.effWidth) : bin.effWidth;
        if (it.minX < it.maxX - 1e-6) sreq.itemTypes.push_back(std::move(it));
    }
    return sreq;
}

const NfpCache* SolverContext::getBinStaticNfp(int poolIdx) const {
    if (poolIdx < 0 || poolIdx >= static_cast<int>(binTemplates.size()) || !masterNfp) return nullptr;
    if (!binTemplates[poolIdx]) {
        const auto& bin = pool[poolIdx];
        std::vector<int> allOne(items.size(), 1);
        IrregularRequest tmplReq = buildSingleReq(*this, bin, allOne, 500);
        auto bt = std::make_unique<BinTemplate>();
        bt->ctx = buildBinPreparedContextFromMaster(masterCtx, tmplReq);
        bt->staticNfp = std::make_unique<NfpCache>(bt->ctx, masterNfp.get(), false);
        bt->staticNfp->prewarmAll(!bin.spec.exclusions.empty(), 1);
        binTemplates[poolIdx] = std::move(bt);
    }
    return binTemplates[poolIdx]->staticNfp.get();
}

bool pieceFitsBin(const BinPoolEntry& bin, const SolverContext& ctx, size_t itemIdx) {
    const auto& it = ctx.items[itemIdx];
    double xLo = std::max(clampPos(bin.spec.trimLeft), std::clamp(it.minX, 0.0, bin.effWidth));
    double rawMaxX = (it.maxX > 0.0) ? std::min(it.maxX, bin.effWidth) : bin.effWidth;
    double availW = std::max(0.0, std::min(bin.effWidth - clampPos(bin.spec.trimRight), rawMaxX) - xLo);
    if (availW <= 1e-6 || bin.usableH <= 1e-6) return false;
    for (const auto& d : ctx.itemOriDims[itemIdx])
        if (d.first > 0.0 && d.second > 0.0 && d.first <= availW + 1e-3 && d.second <= bin.usableH + 1e-3) return true;
    return false;
}
bool canFitAny(const BinPoolEntry& bin, const SolverContext& ctx, const std::vector<int>& remQty) {
    if (bin.usableW <= 1e-6 || bin.usableH <= 1e-6) return false;
    for (size_t i = 0; i < ctx.items.size(); ++i) if (remQty[i] > 0 && pieceFitsBin(bin, ctx, i)) return true;
    return false;
}
double estimatePackableArea(const BinPoolEntry& bin, const SolverContext& ctx, const std::vector<int>& remQty) {
    if (bin.usableW <= 1e-6 || bin.usableH <= 1e-6) return 0.0;
    double usableArea = std::min(bin.netAreaMm2, bin.usableW * bin.usableH), demandFit = 0.0;
    for (size_t i = 0; i < ctx.items.size(); ++i)
        if (remQty[i] > 0 && pieceFitsBin(bin, ctx, i)) demandFit += ctx.itemNetAreaMm2[i] * remQty[i];
    return std::min(usableArea, demandFit);
}
double sumDemandAreaMm2(const SolverContext& ctx, const std::vector<int>& q) {
    double a = 0.0;
    for (size_t i = 0; i < ctx.items.size(); ++i) if (q[i] > 0) a += ctx.itemNetAreaMm2[i] * q[i];
    return a;
}

bool solveSingleBin(const SolverContext& ctx, int poolIdx, int copyIndex,
                    const std::vector<int>& qtyVec, int64_t timeMs, AllocatedBin& outBin) {
    const auto& bin = ctx.pool[poolIdx];
    if (!canFitAny(bin, ctx, qtyVec)) return false;
    IrregularRequest sreq = buildSingleReq(ctx, bin, qtyVec, timeMs);
    if (sreq.itemTypes.empty()) return false;

    IrregularResponse sres = ctx.masterNfp
        ? solveWithSharedNfp(ctx.masterCtx, *ctx.masterNfp, ctx.getBinStaticNfp(poolIdx), sreq)
        : solve(sreq);
    if (sres.status != "FEASIBLE" || sres.placements.empty()) return false;

    outBin = AllocatedBin{poolIdx, {bin.spec.binId, copyIndex, bin.effWidth, bin.effHeight, sres.usedLengthMm,
                          bin.spec.unitCost, bin.spec.isRemnant, 0.0, sres.leadInValidCount,
                          sres.leadInBlockedCount, sres.thermalHotspotCount, {}},
                          std::vector<int>(ctx.items.size(), 0), 0.0, bin.netAreaMm2};
    for (const auto& p : sres.placements) {
        auto it = ctx.typeIdToIdx.find(p.typeId);
        if (it == ctx.typeIdToIdx.end() || outBin.counts[it->second] >= qtyVec[it->second]) continue;
        outBin.counts[it->second] += 1;
        outBin.out.placements.push_back(p);
        outBin.placedAreaMm2 += ctx.itemNetAreaMm2[it->second];
    }
    if (outBin.out.placements.empty()) return false;
    outBin.out.utilizationPct = outBin.consumedAreaMm2 > 0.0 ? (outBin.placedAreaMm2 * 100.0 / outBin.consumedAreaMm2) : 0.0;
    return true;
}

bool acceptIfBetter(MultiBinPlan& cand, MultiBinPlan& best, bool hasCostInfo) {
    PlanSummary s;
    s.binsUsed = static_cast<int>(cand.allocs.size());
    for (const auto& a : cand.allocs) {
        s.totalPlaced += static_cast<int>(a.out.placements.size());
        s.totalCost += a.out.unitCost; s.totalConsumedMm2 += a.consumedAreaMm2; s.totalPlacedMm2 += a.placedAreaMm2;
        if (a.out.isRemnant) ++s.remnantBinsUsed;
    }
    s.overallUtilPct = s.totalConsumedMm2 > 0.0 ? (s.totalPlacedMm2 * 100.0 / s.totalConsumedMm2) : 0.0;
    cand.summary = s;
    if (s.totalPlaced <= 0) return false;
    const auto& b = best.summary;
    bool better = (b.totalPlaced == 0) || (s.totalPlaced != b.totalPlaced ? s.totalPlaced > b.totalPlaced
        : (hasCostInfo && std::abs(s.totalCost - b.totalCost) > 1e-6 ? s.totalCost < b.totalCost
        : (std::abs(s.totalConsumedMm2 - b.totalConsumedMm2) > 1.0 ? s.totalConsumedMm2 < b.totalConsumedMm2
        : (s.binsUsed != b.binsUsed ? s.binsUsed < b.binsUsed
        : (std::abs(s.overallUtilPct - b.overallUtilPct) > 1e-6 ? s.overallUtilPct > b.overallUtilPct
        : s.remnantBinsUsed > b.remnantBinsUsed)))));
    if (better) { best = std::move(cand); return true; }
    return false;
}

void sortByCostArea(const SolverContext& ctx, std::vector<int>& cands, bool remnantFirst) {
    std::sort(cands.begin(), cands.end(), [&](int a, int b) {
        if (remnantFirst && ctx.pool[a].spec.isRemnant != ctx.pool[b].spec.isRemnant)
            return ctx.pool[a].spec.isRemnant > ctx.pool[b].spec.isRemnant;
        if (ctx.hasCostInfo && std::abs(ctx.pool[a].spec.unitCost - ctx.pool[b].spec.unitCost) > 1e-6)
            return ctx.pool[a].spec.unitCost < ctx.pool[b].spec.unitCost;
        return ctx.pool[a].netAreaMm2 < ctx.pool[b].netAreaMm2;
    });
}

double scoreBinCandidate(const SolverContext& ctx, const BinPoolEntry& bin,
                         const std::vector<int>& remQty, double remDemandArea, OrderingMode mode) {
    double fitArea = estimatePackableArea(bin, ctx, remQty);
    if (fitArea <= 0.0) return 1e30;
    double fillRatio = fitArea / std::max(1.0, bin.netAreaMm2);
    bool coversAll = (fitArea >= remDemandArea - 1.0);
    if (mode == OrderingMode::StrategyPrimary) {
        if (ctx.req.strategy == "MIN_COST")
            return (bin.spec.unitCost / std::max(1.0, fitArea * 0.01)) * 1e4 + bin.spec.unitCost * 0.01 - (coversAll ? 50.0 : 0.0);
        if (ctx.req.strategy == "MIN_WASTE")
            return (1.0 - fillRatio) * 1000.0 - (coversAll ? 100.0 : 0.0) + (bin.spec.isRemnant ? -5.0 : 0.0) + bin.costPerMm2 * 10.0;
        double costTerm = ctx.hasCostInfo ? bin.spec.unitCost * 0.1 : bin.netAreaMm2 * 1e-8;
        return (bin.spec.isRemnant ? -1e9 : 0.0) - bin.spec.priority * 1e5 + (1.0 - fillRatio) * 1000.0 - (coversAll ? 200.0 : 0.0) + costTerm;
    }
    if (mode == OrderingMode::RemnantSmallFirst)
        return (bin.spec.isRemnant ? -1e9 : 0.0) - bin.spec.priority * 1e5 + bin.netAreaMm2 * 1e-6 + bin.spec.unitCost * 0.01;
    if (mode == OrderingMode::RemnantLargeFirst)
        return (bin.spec.isRemnant ? -1e9 : 0.0) - bin.spec.priority * 1e5 - bin.netAreaMm2 * 1e-6 + bin.spec.unitCost * 0.01;
    if (mode == OrderingMode::CostPerAreaAsc) return bin.costPerMm2 * 1e6 + (1.0 - fillRatio) * 100.0 + bin.netAreaMm2 * 1e-9;
    if (mode == OrderingMode::UnitCostAsc) return bin.spec.unitCost * 100.0 - fillRatio * 10.0 + bin.netAreaMm2 * 1e-9;
    return (coversAll ? -1e6 : 0.0) + (1.0 - fillRatio) * 1000.0 + bin.netAreaMm2 * 1e-8 + bin.spec.unitCost * 0.05;
}

std::vector<int> rankCandidateBins(const SolverContext& ctx, const std::vector<int>& copyUsed,
                                   const std::vector<int>& remQty, OrderingMode mode) {
    double remArea = sumDemandAreaMm2(ctx, remQty);
    std::vector<std::pair<double, int>> scored;
    for (int i = 0; i < static_cast<int>(ctx.pool.size()); ++i)
        if (copyUsed[i] < ctx.pool[i].maxCopies && canFitAny(ctx.pool[i], ctx, remQty))
            scored.push_back({scoreBinCandidate(ctx, ctx.pool[i], remQty, remArea, mode), i});
    std::sort(scored.begin(), scored.end(), [](const auto& a, const auto& b) {
        return std::abs(a.first - b.first) > 1e-9 ? (a.first < b.first) : (a.second < b.second);
    });
    std::vector<int> out; out.reserve(scored.size());
    for (const auto& kv : scored) out.push_back(kv.second);
    return out;
}

void fillSequential(const SolverContext& ctx, std::vector<int>& copyUsed, std::vector<int>& remQty,
                    OrderingMode mode, Clock::time_point phaseEnd, std::vector<AllocatedBin>& allocs,
                    std::set<int>* seenFirstBin) {
    bool isFirst = (seenFirstBin != nullptr);
    while (sumQty(remQty) > 0 && !ctx.timeUp() && Clock::now() < phaseEnd) {
        auto candidates = rankCandidateBins(ctx, copyUsed, remQty, mode);
        if (candidates.empty()) break;
        if (isFirst && mode != OrderingMode::StrategyPrimary && seenFirstBin->count(candidates.front()) > 0) {
            auto it = std::find_if(candidates.begin() + 1, candidates.end(), [&](int p) { return seenFirstBin->count(p) == 0; });
            if (it == candidates.end()) break;
            std::swap(candidates.front(), *it);
        }
        bool placed = false;
        int64_t remPhase = std::chrono::duration_cast<std::chrono::milliseconds>(phaseEnd - Clock::now()).count();
        int64_t budget = std::max<int64_t>(50, std::min<int64_t>(300, std::min(ctx.remainingMs(), remPhase > 0 ? remPhase : ctx.remainingMs())));
        for (int poolIdx : candidates) {
            if (ctx.timeUp()) break;
            AllocatedBin alloc;
            if (!solveSingleBin(ctx, poolIdx, copyUsed[poolIdx] + 1, remQty, budget, alloc)) continue;
            if (isFirst) { seenFirstBin->insert(poolIdx); isFirst = false; }
            copyUsed[poolIdx] += 1; subCounts(remQty, alloc.counts); allocs.push_back(std::move(alloc));
            placed = true; break;
        }
        if (!placed) break;
    }
}

std::vector<int> computeCopyUsed(const SolverContext& ctx, const MultiBinPlan& plan) {
    std::vector<int> used(ctx.pool.size(), 0);
    for (const auto& a : plan.allocs) used[a.poolIdx] += 1;
    return used;
}

std::vector<int> computeRemainingQty(const SolverContext& ctx, const MultiBinPlan& plan) {
    std::vector<int> rem(ctx.items.size(), 0);
    for (size_t i = 0; i < ctx.items.size(); ++i) rem[i] = ctx.items[i].qty;
    for (const auto& a : plan.allocs) subCounts(rem, a.counts);
    return rem;
}

bool tryReplaceBinsWithOne(const SolverContext& ctx, MultiBinPlan& bestPlan, size_t idxA, size_t idxB, int64_t subMs) {
    bool isMerge = (idxB != static_cast<size_t>(-1));
    auto copyUsed = computeCopyUsed(ctx, bestPlan);
    const auto& binA = bestPlan.allocs[idxA];
    copyUsed[binA.poolIdx] -= 1;
    if (isMerge) copyUsed[bestPlan.allocs[idxB].poolIdx] -= 1;
    std::vector<int> targetQty = binA.counts;
    double targetPlacedArea = binA.placedAreaMm2, targetCost = binA.out.unitCost, targetConsumed = binA.consumedAreaMm2;
    if (isMerge) {
        const auto& binB = bestPlan.allocs[idxB];
        for (size_t i = 0; i < ctx.items.size(); ++i) targetQty[i] += binB.counts[i];
        targetPlacedArea += binB.placedAreaMm2; targetCost += binB.out.unitCost; targetConsumed += binB.consumedAreaMm2;
    }
    int targetCount = sumQty(targetQty);
    std::vector<int> cands;
    for (int p = 0; p < static_cast<int>(ctx.pool.size()); ++p) {
        const auto& bin = ctx.pool[p];
        if (copyUsed[p] >= bin.maxCopies || bin.netAreaMm2 < targetPlacedArea - 1.0) continue;
        if (!isMerge) {
            if (p == binA.poolIdx) continue;
            bool costLow = ctx.hasCostInfo && (bin.spec.unitCost < targetCost - 1e-6);
            bool areaLow = (!ctx.hasCostInfo || std::abs(bin.spec.unitCost - targetCost) <= 1e-6) && (bin.netAreaMm2 < targetConsumed - 1.0);
            bool remPref = bin.spec.isRemnant && !binA.out.isRemnant && (!ctx.hasCostInfo || bin.spec.unitCost <= targetCost + 1e-6) && (bin.netAreaMm2 <= targetConsumed + 1.0);
            if (!costLow && !areaLow && !remPref) continue;
        } else if ((ctx.hasCostInfo && bin.spec.unitCost > targetCost + 1e-6) || (!ctx.hasCostInfo && bin.netAreaMm2 > targetConsumed + 1.0 && !bin.spec.isRemnant)) {
            continue;
        }
        cands.push_back(p);
    }
    sortByCostArea(ctx, cands, isMerge);
    int tried = 0, limit = isMerge ? 5 : 4;
    for (int p : cands) {
        if (ctx.timeUp() || ++tried > limit) break;
        AllocatedBin repl;
        if (!solveSingleBin(ctx, p, 1, targetQty, subMs, repl) || static_cast<int>(repl.out.placements.size()) < targetCount) continue;
        MultiBinPlan cand = bestPlan;
        if (isMerge) {
            cand.allocs[std::min(idxA, idxB)] = std::move(repl);
            cand.allocs.erase(cand.allocs.begin() + static_cast<ptrdiff_t>(std::max(idxA, idxB)));
        } else { cand.allocs[idxA] = std::move(repl); }
        if (acceptIfBetter(cand, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

bool trySwallowTailBin(const SolverContext& ctx, MultiBinPlan& bestPlan, size_t tailIdx, int64_t subMs) {
    if (bestPlan.allocs.size() < 2 || tailIdx >= bestPlan.allocs.size()) return false;
    MultiBinPlan cand = bestPlan;
    std::vector<int> looseQty = computeRemainingQty(ctx, bestPlan);
    for (size_t i = 0; i < ctx.items.size(); ++i) looseQty[i] += cand.allocs[tailIdx].counts[i];
    cand.allocs.erase(cand.allocs.begin() + static_cast<ptrdiff_t>(tailIdx));

    std::vector<size_t> hosts(cand.allocs.size());
    std::iota(hosts.begin(), hosts.end(), 0);
    std::sort(hosts.begin(), hosts.end(), [&](size_t a, size_t b) {
        return (cand.allocs[a].consumedAreaMm2 - cand.allocs[a].placedAreaMm2)
             > (cand.allocs[b].consumedAreaMm2 - cand.allocs[b].placedAreaMm2);
    });

    int tried = 0;
    for (size_t hi : hosts) {
        if (ctx.timeUp() || sumQty(looseQty) == 0 || ++tried > 4) break;
        double hostSlack = cand.allocs[hi].consumedAreaMm2 - cand.allocs[hi].placedAreaMm2;
        if (hostSlack < 100.0) break;
        std::vector<int> combined(ctx.items.size(), 0);
        for (size_t i = 0; i < ctx.items.size(); ++i) combined[i] = cand.allocs[hi].counts[i] + looseQty[i];
        AllocatedBin rep;
        if (!solveSingleBin(ctx, cand.allocs[hi].poolIdx, 1, combined, subMs, rep)) continue;
        if (rep.placedAreaMm2 > cand.allocs[hi].placedAreaMm2 + 1.0) {
            for (size_t i = 0; i < ctx.items.size(); ++i) looseQty[i] = combined[i] - rep.counts[i];
            cand.allocs[hi] = std::move(rep);
        }
    }
    if (sumQty(looseQty) == 0) return acceptIfBetter(cand, bestPlan, ctx.hasCostInfo);
    if (sumDemandAreaMm2(ctx, looseQty) < bestPlan.allocs[tailIdx].placedAreaMm2 - 1.0) {
        auto copyUsed = computeCopyUsed(ctx, cand);
        fillSequential(ctx, copyUsed, looseQty, OrderingMode::CostPerAreaAsc, ctx.deadline, cand.allocs, nullptr);
        if (acceptIfBetter(cand, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

bool tryRuinAndRecreate(const SolverContext& ctx, MultiBinPlan& bestPlan,
                        const std::vector<size_t>& targets, int forbidPoolIdx,
                        OrderingMode mode, int64_t subMs) {
    if (targets.empty() || targets.size() > bestPlan.allocs.size()) return false;
    std::vector<uint8_t> dropped(bestPlan.allocs.size(), 0);
    for (size_t ti : targets) dropped[ti] = 1;

    MultiBinPlan cand;
    std::vector<int> poolQty = computeRemainingQty(ctx, bestPlan);
    for (size_t i = 0; i < bestPlan.allocs.size(); ++i) {
        if (dropped[i]) {
            for (size_t t = 0; t < ctx.items.size(); ++t) poolQty[t] += bestPlan.allocs[i].counts[t];
        } else {
            cand.allocs.push_back(bestPlan.allocs[i]);
        }
    }
    auto copyUsed = computeCopyUsed(ctx, cand);
    auto candidates = rankCandidateBins(ctx, copyUsed, poolQty, mode);
    int tried = 0;
    for (int p1 : candidates) {
        if (ctx.timeUp() || tried >= 2) break;
        if (p1 == forbidPoolIdx && candidates.size() > 1) continue;
        ++tried;
        AllocatedBin firstBin;
        if (!solveSingleBin(ctx, p1, copyUsed[p1] + 1, poolQty, subMs, firstBin)) continue;
        MultiBinPlan trial = cand;
        std::vector<int> remAfter = poolQty;
        subCounts(remAfter, firstBin.counts);
        trial.allocs.push_back(std::move(firstBin));
        auto nextUsed = copyUsed;
        nextUsed[p1] += 1;
        if (bestPlan.summary.totalPlaced == ctx.totalRequested && ctx.hasCostInfo) {
            double curCost = 0.0;
            for (const auto& a : trial.allocs) curCost += a.out.unitCost;
            if (curCost > bestPlan.summary.totalCost + 1e-6) continue;
        }
        fillSequential(ctx, nextUsed, remAfter, mode, ctx.deadline, trial.allocs, nullptr);
        if (acceptIfBetter(trial, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

void improveWithLns(const SolverContext& ctx, MultiBinPlan& bestPlan) {
    const OrderingMode rrModes[3] = {OrderingMode::FitMatch, OrderingMode::CostPerAreaAsc, OrderingMode::UnitCostAsc};
    for (int pass = 0; pass < 6 && !bestPlan.allocs.empty() && !ctx.timeUp(); ++pass) {
        bool improved = false;
        std::vector<size_t> order(bestPlan.allocs.size());
        std::iota(order.begin(), order.end(), 0);
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            double ua = bestPlan.allocs[a].out.utilizationPct, ub = bestPlan.allocs[b].out.utilizationPct;
            return std::abs(ua - ub) > 1e-6 ? (ua < ub) : (bestPlan.allocs[a].out.unitCost > bestPlan.allocs[b].out.unitCost);
        });
        int64_t subMs = std::max<int64_t>(50, std::min<int64_t>(260, ctx.remainingMs()));
        for (size_t idx : order)
            if (!ctx.timeUp() && tryReplaceBinsWithOne(ctx, bestPlan, idx, static_cast<size_t>(-1), subMs)) { improved = true; break; }
        for (size_t i = 0; i < order.size() && !improved && !ctx.timeUp(); ++i)
            for (size_t j = i + 1; j < order.size() && !improved && !ctx.timeUp(); ++j)
                if (tryReplaceBinsWithOne(ctx, bestPlan, order[i], order[j], subMs)) { improved = true; break; }
        if (!improved && !ctx.timeUp() && trySwallowTailBin(ctx, bestPlan, order.front(), subMs)) improved = true;
        if (!improved && order.size() >= 2 && !ctx.timeUp()) {
            size_t tailCount = std::min<size_t>(order.size(), 3);
            for (size_t i = 0; i < tailCount && !improved && !ctx.timeUp(); ++i) {
                for (size_t j = i + 1; j < tailCount && !improved && !ctx.timeUp(); ++j) {
                    int forbidP = (pass % 2 == 1) ? bestPlan.allocs[order[i]].poolIdx : -1;
                    if (tryRuinAndRecreate(ctx, bestPlan, {order[i], order[j]}, forbidP, rrModes[pass % 3], subMs)) {
                        improved = true; break;
                    }
                }
            }
            if (!improved && order.size() >= 3 && !ctx.timeUp()) {
                improved = tryRuinAndRecreate(ctx, bestPlan, {order[0], order[1], order[2]},
                                              bestPlan.allocs[order[0]].poolIdx, rrModes[(pass + 1) % 3], subMs);
            }
        }
        if (!improved) break;
    }
}

IrregularMultiBinResponse finishResp(IrregularMultiBinResponse resp, const char* status, const char* msg, Clock::time_point startTime) {
    resp.status = status; resp.message = msg;
    resp.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - startTime).count();
    return resp;
}

} // namespace

IrregularMultiBinResponse solveMultiBin(const IrregularMultiBinRequest& req) {
    auto startTime = Clock::now();
    IrregularMultiBinResponse resp; resp.schemaVersion = req.schemaVersion;
    std::vector<IrregularItemType> items;
    std::vector<double> itemNetAreaMm2;
    std::vector<std::vector<std::pair<double, double>>> itemOriDims;
    std::unordered_map<int, int> typeIdToIdx;
    int totalRequested = 0;
    for (const auto& rawIt : req.itemTypes) {
        double netA = (rawIt.qty > 0 && !rawIt.orientations.empty()) ? computeItemNetAreaMm2(rawIt) : 0.0;
        if (netA <= 1e-6) continue;
        totalRequested += rawIt.qty;
        auto existing = typeIdToIdx.find(rawIt.typeId);
        if (existing != typeIdToIdx.end()) { items[existing->second].qty += rawIt.qty; continue; }
        typeIdToIdx[rawIt.typeId] = static_cast<int>(items.size());
        items.push_back(rawIt); itemNetAreaMm2.push_back(netA);
        std::vector<std::pair<double, double>> dims;
        for (const auto& ori : rawIt.orientations) dims.push_back(computeOriDims(ori));
        itemOriDims.push_back(std::move(dims));
    }
    resp.totalRequested = totalRequested;
    if (items.empty()) return finishResp(std::move(resp), "FEASIBLE", "No positive-quantity items to place", startTime);

    std::vector<BinPoolEntry> pool; bool hasCostInfo = false;
    for (const auto& b : req.bins) {
        if (b.maxCopies == 0) continue;
        double effW = b.width, effH = b.height, areaMm2 = 0.0;
        if (!b.materialOuter.empty()) {
            auto poly = sanitizePolygon(b.materialOuter, nullptr);
            if (poly.size() < 3) continue;
            IRect mb = computeBbox(poly);
            if (effW <= 0.0) effW = toMm(mb.width());
            if (effH <= 0.0) effH = toMm(mb.height());
            areaMm2 = polygonAreaMm2(poly);
        } else if (effW > 0.0 && effH > 0.0) { areaMm2 = effW * effH; } else { continue; }
        for (const auto& h : b.materialHoles) areaMm2 -= computePolyAreaMm2(h);
        areaMm2 = std::max(0.0, areaMm2);
        double usableW = std::max(0.0, effW - clampPos(b.trimLeft) - clampPos(b.trimRight));
        double usableH = std::max(0.0, effH - clampPos(b.trimTop) - clampPos(b.trimBottom));
        if (areaMm2 <= 1e-6 || usableW <= 1e-6 || usableH <= 1e-6) continue;
        pool.push_back({static_cast<int>(pool.size()), (b.maxCopies < 0) ? std::max(1, totalRequested) : b.maxCopies,
                        b, effW, effH, usableW, usableH, areaMm2, areaMm2 > 0.0 ? (b.unitCost / areaMm2) : 0.0});
        if (b.unitCost > 0.0) hasCostInfo = true;
    }
    if (pool.empty()) return finishResp(std::move(resp), "NO_SOLUTION", "No valid bins provided", startTime);

    int64_t totalBudgetMs = std::max<int64_t>(50, req.timeLimitMs);
    int64_t reserveMs = std::min<int64_t>(200, std::max<int64_t>(15, totalBudgetMs / 12));
    auto deadline = startTime + std::chrono::milliseconds(std::max<int64_t>(35, totalBudgetMs - reserveMs));

    IrregularRequest masterReq{req.schemaVersion, req.mode, totalBudgetMs, req.threads, false, 0,
                               1e6, 1e6, {}, {}, 0, 0, 0, 0, clampPos(req.pieceGap), clampPos(req.kerf),
                               req.commonEdgeBonus, false, false, clampPos(req.leadInMm),
                               clampPos(req.thermalSpreadRadiusMm), clampPos(req.thermalPenaltyWeight),
                               clampPos(req.microJointMinEdgeMm), {}, {}};
    for (size_t i = 0; i < items.size(); ++i) {
        IrregularItemType it = items[i];
        it.netArea = itemNetAreaMm2[i]; it.minX = 0.0; it.maxX = 1e6;
        masterReq.itemTypes.push_back(std::move(it));
    }
    PreparedContext masterCtx = buildPreparedContext(masterReq);
    auto masterNfp = std::make_unique<NfpCache>(masterCtx);
    masterNfp->prewarmAll(false, resolveWorkerThreads(req.threads));
    std::vector<std::unique_ptr<BinTemplate>> binTemplates(pool.size());

    SolverContext ctx{req, startTime, deadline, std::move(pool), std::move(items), std::move(itemNetAreaMm2),
                      std::move(itemOriDims), std::move(typeIdToIdx), totalRequested, hasCostInfo,
                      std::move(masterCtx), std::move(masterNfp), std::move(binTemplates)};
    auto constructDeadline = std::min(deadline, startTime + std::chrono::milliseconds(std::max<int64_t>(30, (totalBudgetMs - reserveMs) * 48 / 100)));
    const OrderingMode modes[] = {OrderingMode::StrategyPrimary, OrderingMode::RemnantSmallFirst, OrderingMode::RemnantLargeFirst,
                                  OrderingMode::CostPerAreaAsc, OrderingMode::UnitCostAsc, OrderingMode::FitMatch};
    MultiBinPlan bestPlan; std::set<int> seenFirst;
    for (OrderingMode mode : modes) {
        if ((Clock::now() >= constructDeadline && bestPlan.summary.totalPlaced > 0) || ctx.timeUp()) break;
        MultiBinPlan cand; std::vector<int> remQty(ctx.items.size(), 0), copyUsed(ctx.pool.size(), 0);
        for (size_t i = 0; i < ctx.items.size(); ++i) remQty[i] = ctx.items[i].qty;
        fillSequential(ctx, copyUsed, remQty, mode, constructDeadline, cand.allocs, &seenFirst);
        acceptIfBetter(cand, bestPlan, ctx.hasCostInfo);
    }
    if (bestPlan.summary.totalPlaced > 0 && !ctx.timeUp()) improveWithLns(ctx, bestPlan);
    if (bestPlan.summary.totalPlaced <= 0 || bestPlan.allocs.empty())
        return finishResp(std::move(resp), "NO_SOLUTION", "No feasible placement found across available bins", startTime);

    std::vector<int> usedByItem(ctx.items.size(), 0), copyCounter(ctx.pool.size(), 0);
    double totalPlacedMm2 = 0.0, totalConsumedMm2 = 0.0;
    for (auto& a : bestPlan.allocs) {
        std::vector<PlacementOut> safe; double areaSum = 0.0;
        for (const auto& p : a.out.placements) {
            auto it = ctx.typeIdToIdx.find(p.typeId);
            if (it == ctx.typeIdToIdx.end() || usedByItem[it->second] >= ctx.items[it->second].qty) continue;
            usedByItem[it->second] += 1; areaSum += ctx.itemNetAreaMm2[it->second]; safe.push_back(p);
        }
        if (safe.empty()) continue;
        a.out.placements = std::move(safe); a.out.copyIndex = ++copyCounter[a.poolIdx];
        double cMm2 = ctx.pool[a.poolIdx].netAreaMm2;
        a.out.utilizationPct = cMm2 > 0.0 ? (areaSum * 100.0 / cMm2) : 0.0;
        resp.totalPlaced += static_cast<int>(a.out.placements.size()); resp.totalCost += a.out.unitCost;
        totalPlacedMm2 += areaSum; totalConsumedMm2 += cMm2; resp.allocations.push_back(std::move(a.out));
    }
    resp.binsUsed = static_cast<int>(resp.allocations.size()); resp.totalAreaMm2 = totalConsumedMm2;
    resp.overallUtilizationPct = totalConsumedMm2 > 0.0 ? (totalPlacedMm2 * 100.0 / totalConsumedMm2) : 0.0;
    return finishResp(std::move(resp), (resp.totalPlaced > 0) ? "FEASIBLE" : "NO_SOLUTION",
                      (resp.totalPlaced < resp.totalRequested) ? "Partial allocation: bin capacity exhausted" : "", startTime);
}

} // namespace cutkernel::irregular
