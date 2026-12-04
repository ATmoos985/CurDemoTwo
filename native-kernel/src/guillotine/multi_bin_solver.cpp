#include "cutkernel/multi_bin_internal.hpp"

#include <algorithm>
#include <cmath>
#include <numeric>
#include <utility>

namespace cutkernel {

namespace {

int64_t elapsedMsSince(MultiBinClock::time_point t0) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(MultiBinClock::now() - t0).count();
}
bool rectsOverlap(const PlacedPieceOut& a, const PlacedPieceOut& b) {
    return (a.x + a.w > b.x) && (b.x + b.w > a.x) && (a.y + a.h > b.y) && (b.y + b.h > a.y);
}

bool pieceFitsBin(const BinPoolEntry& bin, const ItemTypeSpec& it) {
    int64_t xLo = std::max(clampPos(bin.spec.trimLeft), clampPos(it.minX));
    int64_t rawMaxX = (it.maxX > 0) ? std::min(it.maxX, bin.spec.width) : bin.spec.width;
    int64_t availW = std::max<int64_t>(0, std::min(bin.spec.width - clampPos(bin.spec.trimRight), rawMaxX) - xLo);
    if (it.w <= availW && it.h <= bin.usableH) return true;
    return it.allowRotation && it.h <= availW && it.w <= bin.usableH;
}

bool canFitAny(const BinPoolEntry& bin, const SolverContext& ctx, const std::vector<int>& remQty) {
    if (bin.usableW <= 0 || bin.usableH <= 0) return false;
    for (size_t i = 0; i < ctx.items.size(); ++i) {
        if (remQty[i] > 0 && pieceFitsBin(bin, ctx.items[i])) return true;
    }
    return false;
}

double estimatePackableArea(const BinPoolEntry& bin, const SolverContext& ctx, const std::vector<int>& remQty) {
    if (bin.usableW <= 0 || bin.usableH <= 0) return 0.0;
    double usableArea = static_cast<double>(bin.usableW) * bin.usableH;
    double demandFitArea = 0.0;
    for (size_t i = 0; i < ctx.items.size(); ++i) {
        if (remQty[i] > 0 && pieceFitsBin(bin, ctx.items[i])) {
            demandFitArea += static_cast<double>(ctx.items[i].w) * ctx.items[i].h * remQty[i];
        }
    }
    return std::min(usableArea, demandFitArea);
}

SolveRequest buildSingleSolveRequest(const SolverContext& ctx, const BinPoolEntry& bin,
                                     const std::vector<int>& qtyVec, int64_t timeMs) {
    SolveRequest sreq;
    sreq.schemaVersion = ctx.req.schemaVersion;
    sreq.timeLimitMs = std::max<int64_t>(50, timeMs);
    sreq.threads = ctx.req.threads;
    sreq.rollW = bin.spec.width;
    sreq.rollH = sreq.physicalRollH = bin.spec.height;
    sreq.horizontalFirst = ctx.req.horizontalFirst;
    sreq.continuesAfterRegion = bin.spec.continuesAfterRegion;
    sreq.trimLeft = clampPos(bin.spec.trimLeft);
    sreq.trimRight = clampPos(bin.spec.trimRight);
    sreq.trimTop = clampPos(bin.spec.trimTop);
    sreq.trimBottom = clampPos(bin.spec.trimBottom);
    sreq.kerf = clampPos(ctx.req.kerf);
    sreq.pieceGap = clampPos(ctx.req.pieceGap);
    sreq.commonEdgeBonus = ctx.req.commonEdgeBonus;
    sreq.maxStages = ctx.req.maxStages;
    sreq.minReusableW = clampPos(ctx.req.minReusableW);
    sreq.minReusableH = clampPos(ctx.req.minReusableH);
    sreq.defects = bin.spec.defects;
    for (size_t i = 0; i < ctx.items.size(); ++i) {
        if (qtyVec[i] <= 0) continue;
        ItemTypeSpec it = ctx.items[i];
        it.qty = qtyVec[i];
        it.minX = clampPos(it.minX);
        it.maxX = (it.maxX > 0) ? std::min(it.maxX, bin.spec.width) : bin.spec.width;
        if (it.minX < it.maxX) sreq.itemTypes.push_back(std::move(it));
    }
    return sreq;
}

double scoreBinCandidate(const SolverContext& ctx, const BinPoolEntry& bin,
                         const std::vector<int>& remQty, double remDemandArea, OrderingMode mode) {
    double fitArea = estimatePackableArea(bin, ctx, remQty);
    if (fitArea <= 0.0) return 1e30;
    double fillRatio = fitArea / std::max(1.0, bin.fullAreaUnits2);
    bool coversAll = (fitArea >= remDemandArea - 1.0);

    if (mode == OrderingMode::StrategyPrimary) {
        if (ctx.req.strategy == "MIN_COST") {
            return (bin.spec.unitCost / std::max(1.0, fitArea * 0.01)) * 1e4
                 + bin.spec.unitCost * 0.01 - (coversAll ? 50.0 : 0.0);
        }
        if (ctx.req.strategy == "MIN_WASTE") {
            return (1.0 - fillRatio) * 1000.0 - (coversAll ? 100.0 : 0.0)
                 + (bin.spec.isRemnant ? -5.0 : 0.0) + bin.costPerMm2 * 10.0;
        }
        double costTerm = ctx.hasCostInfo ? bin.spec.unitCost * 0.1 : bin.fullAreaUnits2 * 1e-8;
        return (bin.spec.isRemnant ? -1e9 : 0.0) - bin.spec.priority * 1e5
             + (1.0 - fillRatio) * 1000.0 - (coversAll ? 200.0 : 0.0) + costTerm;
    }
    if (mode == OrderingMode::RemnantSmallFirst) {
        return (bin.spec.isRemnant ? -1e9 : 0.0) - bin.spec.priority * 1e5 + bin.fullAreaUnits2 * 1e-6 + bin.spec.unitCost * 0.01;
    }
    if (mode == OrderingMode::RemnantLargeFirst) {
        return (bin.spec.isRemnant ? -1e9 : 0.0) - bin.spec.priority * 1e5 - bin.fullAreaUnits2 * 1e-6 + bin.spec.unitCost * 0.01;
    }
    if (mode == OrderingMode::CostPerAreaAsc) return bin.costPerMm2 * 1e6 + (1.0 - fillRatio) * 100.0 + bin.fullAreaUnits2 * 1e-9;
    if (mode == OrderingMode::UnitCostAsc) return bin.spec.unitCost * 100.0 - fillRatio * 10.0 + bin.fullAreaUnits2 * 1e-9;
    return (coversAll ? -1e6 : 0.0) + (1.0 - fillRatio) * 1000.0 + bin.fullAreaUnits2 * 1e-8 + bin.spec.unitCost * 0.05;
}

void finalizeAllocations(const SolverContext& ctx, MultiBinPlan& plan, MultiBinResponse& resp) {
    std::vector<int> usedByItem(ctx.items.size(), 0), copyCounter(ctx.pool.size(), 0);
    double totalPlacedUnits2 = 0.0, totalConsumedUnits2 = 0.0;
    resp.totalPlaced = 0;
    resp.totalCost = 0.0;

    for (auto& a : plan.allocs) {
        bool trimmed = false;
        std::vector<PlacedPieceOut> safePieces;
        safePieces.reserve(a.out.pieces.size());
        a.placedAreaUnits2 = 0.0;
        a.out.usedHeight = 0;
        std::fill(a.counts.begin(), a.counts.end(), 0);

        for (const auto& p : a.out.pieces) {
            auto it = ctx.typeIdToIdx.find(p.typeId);
            if (it == ctx.typeIdToIdx.end() || usedByItem[it->second] >= ctx.items[it->second].qty) {
                trimmed = true;
                continue;
            }
            int idx = it->second;
            usedByItem[idx] += 1;
            a.counts[idx] += 1;
            a.out.usedHeight = std::max(a.out.usedHeight, p.y + p.h);
            a.placedAreaUnits2 += static_cast<double>(p.w) * p.h;
            safePieces.push_back(p);
        }
        if (safePieces.empty()) continue;
        if (trimmed) a.out.pieces = std::move(safePieces);

        copyCounter[a.poolIdx] += 1;
        a.out.copyIndex = copyCounter[a.poolIdx];
        const auto& spec = ctx.pool[a.poolIdx].spec;
        double cUnits2 = (spec.continuesAfterRegion && a.out.usedHeight > 0)
            ? static_cast<double>(a.out.width) * std::min(a.out.height, a.out.usedHeight)
            : static_cast<double>(a.out.width) * a.out.height;
        a.out.utilizationPct = cUnits2 > 0.0 ? (a.placedAreaUnits2 * 100.0 / cUnits2) : 0.0;

        resp.totalPlaced += static_cast<int>(a.out.pieces.size());
        resp.totalCost += a.out.unitCost;
        totalPlacedUnits2 += a.placedAreaUnits2;
        totalConsumedUnits2 += cUnits2;
        resp.allocations.push_back(std::move(a.out));
    }

    resp.binsUsed = static_cast<int>(resp.allocations.size());
    resp.totalAreaMm2 = totalConsumedUnits2 / static_cast<double>(UNITS_PER_MM * UNITS_PER_MM);
    resp.overallUtilizationPct = totalConsumedUnits2 > 0.0 ? (totalPlacedUnits2 * 100.0 / totalConsumedUnits2) : 0.0;
}

MultiBinResponse finishResp(MultiBinResponse resp, const char* status, const char* msg, MultiBinClock::time_point startTime) {
    resp.status = status;
    resp.message = msg;
    resp.elapsedMs = elapsedMsSince(startTime);
    return resp;
}

} // namespace

int64_t clampPos(int64_t v) { return v > 0 ? v : 0; }
int sumQty(const std::vector<int>& q) { int s = 0; for (int v : q) s += std::max(0, v); return s; }
void subCounts(std::vector<int>& rem, const std::vector<int>& dec) {
    for (size_t i = 0; i < rem.size(); ++i) rem[i] = std::max(0, rem[i] - dec[i]);
}

double sumDemandAreaUnits2(const SolverContext& ctx, const std::vector<int>& q) {
    double a = 0.0;
    for (size_t i = 0; i < ctx.items.size(); ++i) {
        if (q[i] > 0) a += static_cast<double>(ctx.items[i].w) * ctx.items[i].h * q[i];
    }
    return a;
}

bool solveSingleBin(const SolverContext& ctx, int poolIdx, int copyIndex,
                    const std::vector<int>& qtyVec, int64_t timeMs, AllocatedBin& outBin) {
    const auto& bin = ctx.pool[poolIdx];
    if (!canFitAny(bin, ctx, qtyVec)) return false;
    SolveRequest sreq = buildSingleSolveRequest(ctx, bin, qtyVec, timeMs);
    if (sreq.itemTypes.empty()) return false;

    SolveResponse sres = guillotine::solve(sreq);
    if (sres.status != "FEASIBLE" || sres.pieces.empty()) return false;

    int64_t trimL = clampPos(bin.spec.trimLeft), trimR = clampPos(bin.spec.trimRight);
    int64_t trimT = clampPos(bin.spec.trimTop), trimB = clampPos(bin.spec.trimBottom);

    outBin = AllocatedBin{};
    outBin.poolIdx = poolIdx;
    outBin.counts.assign(ctx.items.size(), 0);
    outBin.out.binId = bin.spec.binId;
    outBin.out.copyIndex = copyIndex;
    outBin.out.width = bin.spec.width;
    outBin.out.height = bin.spec.height;
    outBin.out.unitCost = bin.spec.unitCost;
    outBin.out.isRemnant = bin.spec.isRemnant;

    for (const auto& p : sres.pieces) {
        auto it = ctx.typeIdToIdx.find(p.typeId);
        if (it == ctx.typeIdToIdx.end()) continue;
        int idx = it->second;
        if (outBin.counts[idx] >= qtyVec[idx] || p.w <= 0 || p.h <= 0) continue;
        if (p.x < trimL || p.y < trimT || p.x + p.w > bin.spec.width - trimR || p.y + p.h > bin.spec.height - trimB) continue;
        bool overlap = false;
        for (const auto& prev : outBin.out.pieces) {
            if (rectsOverlap(p, prev)) { overlap = true; break; }
        }
        if (overlap) continue;
        outBin.counts[idx] += 1;
        outBin.out.pieces.push_back(p);
        outBin.out.usedHeight = std::max(outBin.out.usedHeight, p.y + p.h);
        outBin.placedAreaUnits2 += static_cast<double>(p.w) * p.h;
    }
    if (outBin.out.pieces.empty()) return false;

    outBin.out.cuts = std::move(sres.cuts);
    outBin.out.remnants = std::move(sres.remnants);
    outBin.consumedAreaUnits2 = (bin.spec.continuesAfterRegion && outBin.out.usedHeight > 0)
        ? static_cast<double>(bin.spec.width) * std::min(bin.spec.height, outBin.out.usedHeight)
        : bin.fullAreaUnits2;
    outBin.out.utilizationPct = outBin.consumedAreaUnits2 > 0.0
        ? (outBin.placedAreaUnits2 * 100.0 / outBin.consumedAreaUnits2) : 0.0;
    return true;
}

void recomputeSummary(MultiBinPlan& plan) {
    PlanSummary s;
    s.binsUsed = static_cast<int>(plan.allocs.size());
    for (const auto& a : plan.allocs) {
        s.totalPlaced += static_cast<int>(a.out.pieces.size());
        s.totalCost += a.out.unitCost;
        s.totalConsumedUnits2 += a.consumedAreaUnits2;
        s.totalPlacedUnits2 += a.placedAreaUnits2;
        if (a.out.isRemnant) ++s.remnantBinsUsed;
    }
    s.overallUtilPct = s.totalConsumedUnits2 > 0.0 ? (s.totalPlacedUnits2 * 100.0 / s.totalConsumedUnits2) : 0.0;
    plan.summary = s;
}

bool isBetterPlan(const MultiBinPlan& cand, const MultiBinPlan& best, bool hasCostInfo) {
    const auto& a = cand.summary;
    const auto& b = best.summary;
    if (a.totalPlaced != b.totalPlaced) return a.totalPlaced > b.totalPlaced;
    if (a.totalPlaced == 0) return false;
    if (hasCostInfo && std::abs(a.totalCost - b.totalCost) > 1e-6) return a.totalCost < b.totalCost;
    if (std::abs(a.totalConsumedUnits2 - b.totalConsumedUnits2) > 1.0) return a.totalConsumedUnits2 < b.totalConsumedUnits2;
    if (a.binsUsed != b.binsUsed) return a.binsUsed < b.binsUsed;
    if (std::abs(a.overallUtilPct - b.overallUtilPct) > 1e-6) return a.overallUtilPct > b.overallUtilPct;
    return a.remnantBinsUsed > b.remnantBinsUsed;
}

bool acceptIfBetter(MultiBinPlan& cand, MultiBinPlan& best, bool hasCostInfo) {
    recomputeSummary(cand);
    if (cand.summary.totalPlaced <= 0) return false;
    if (best.summary.totalPlaced == 0 || isBetterPlan(cand, best, hasCostInfo)) { best = std::move(cand); return true; }
    return false;
}

void sortByCostArea(const SolverContext& ctx, std::vector<int>& cands, bool remnantFirst) {
    std::sort(cands.begin(), cands.end(), [&](int a, int b) {
        if (remnantFirst && ctx.pool[a].spec.isRemnant != ctx.pool[b].spec.isRemnant)
            return ctx.pool[a].spec.isRemnant > ctx.pool[b].spec.isRemnant;
        if (ctx.hasCostInfo && std::abs(ctx.pool[a].spec.unitCost - ctx.pool[b].spec.unitCost) > 1e-6)
            return ctx.pool[a].spec.unitCost < ctx.pool[b].spec.unitCost;
        return ctx.pool[a].fullAreaUnits2 < ctx.pool[b].fullAreaUnits2;
    });
}

std::vector<int> rankCandidateBins(const SolverContext& ctx, const std::vector<int>& copyUsed,
                                   const std::vector<int>& remQty, OrderingMode mode) {
    double remArea = sumDemandAreaUnits2(ctx, remQty);
    std::vector<std::pair<double, int>> scored;
    for (int i = 0; i < static_cast<int>(ctx.pool.size()); ++i) {
        if (copyUsed[i] < ctx.pool[i].maxCopies && canFitAny(ctx.pool[i], ctx, remQty)) {
            scored.push_back({scoreBinCandidate(ctx, ctx.pool[i], remQty, remArea, mode), i});
        }
    }
    std::sort(scored.begin(), scored.end(), [](const auto& a, const auto& b) {
        return std::abs(a.first - b.first) > 1e-9 ? (a.first < b.first) : (a.second < b.second);
    });
    std::vector<int> out;
    out.reserve(scored.size());
    for (const auto& kv : scored) out.push_back(kv.second);
    return out;
}

int64_t calcSubBudget(const SolverContext& ctx, int64_t capMs, MultiBinClock::time_point phaseEnd) {
    int64_t remTotal = ctx.remainingMs();
    auto now = MultiBinClock::now();
    int64_t remPhase = (now < phaseEnd) ? std::chrono::duration_cast<std::chrono::milliseconds>(phaseEnd - now).count() : 0;
    return std::max<int64_t>(50, std::min(capMs, std::min(remTotal, remPhase > 0 ? remPhase : remTotal)));
}

void fillSequential(const SolverContext& ctx, std::vector<int>& copyUsed, std::vector<int>& remQty,
                    OrderingMode mode, MultiBinClock::time_point phaseEnd, std::vector<AllocatedBin>& allocs,
                    std::set<int>* seenFirstBin) {
    bool isFirst = (seenFirstBin != nullptr);
    while (sumQty(remQty) > 0 && !ctx.timeUp() && MultiBinClock::now() < phaseEnd) {
        auto candidates = rankCandidateBins(ctx, copyUsed, remQty, mode);
        if (candidates.empty()) break;
        if (isFirst && mode != OrderingMode::StrategyPrimary && seenFirstBin->count(candidates.front()) > 0) {
            auto it = std::find_if(candidates.begin() + 1, candidates.end(),
                                   [&](int p) { return seenFirstBin->count(p) == 0; });
            if (it == candidates.end()) break;
            std::swap(candidates.front(), *it);
        }
        bool placed = false;
        for (int poolIdx : candidates) {
            if (ctx.timeUp()) break;
            AllocatedBin alloc;
            double usableArea = static_cast<double>(ctx.pool[poolIdx].usableW) * ctx.pool[poolIdx].usableH;
            int64_t estBins = std::max<int64_t>(1, static_cast<int64_t>(std::ceil(sumDemandAreaUnits2(ctx, remQty) / std::max(1.0, usableArea))));
            auto now = MultiBinClock::now();
            int64_t remPhaseMs = (now < phaseEnd) ? std::chrono::duration_cast<std::chrono::milliseconds>(phaseEnd - now).count() : ctx.remainingMs();
            int64_t dynCap = (estBins >= 5) ? std::clamp<int64_t>(remPhaseMs / (estBins + 1), 65, 220) : 280;
            if (!solveSingleBin(ctx, poolIdx, copyUsed[poolIdx] + 1, remQty, calcSubBudget(ctx, dynCap, phaseEnd), alloc)) continue;
            if (isFirst) { seenFirstBin->insert(poolIdx); isFirst = false; }
            copyUsed[poolIdx] += 1;
            subCounts(remQty, alloc.counts);
            allocs.push_back(std::move(alloc));
            placed = true;
            break;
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

MultiBinResponse solveMultiBin(const MultiBinRequest& req) {
    auto startTime = MultiBinClock::now();
    MultiBinResponse resp;
    resp.schemaVersion = req.schemaVersion;

    std::vector<ItemTypeSpec> items;
    std::unordered_map<int, int> typeIdToIdx;
    int totalRequested = 0;
    for (const auto& rawIt : req.itemTypes) {
        if (rawIt.qty <= 0 || rawIt.w <= 0 || rawIt.h <= 0) continue;
        totalRequested += rawIt.qty;
        auto existing = typeIdToIdx.find(rawIt.typeId);
        if (existing != typeIdToIdx.end()) items[existing->second].qty += rawIt.qty;
        else { typeIdToIdx[rawIt.typeId] = static_cast<int>(items.size()); items.push_back(rawIt); }
    }
    resp.totalRequested = totalRequested;
    if (items.empty()) return finishResp(std::move(resp), "FEASIBLE", "No positive-quantity items to place", startTime);

    std::vector<BinPoolEntry> pool;
    bool hasCostInfo = false;
    for (const auto& b : req.bins) {
        if (b.width <= 0 || b.height <= 0 || b.maxCopies == 0) continue;
        BinPoolEntry entry;
        entry.poolIdx = static_cast<int>(pool.size());
        entry.spec = b;
        entry.maxCopies = (b.maxCopies < 0) ? std::max(1, totalRequested) : b.maxCopies;
        entry.usableW = std::max<int64_t>(0, b.width - clampPos(b.trimLeft) - clampPos(b.trimRight));
        entry.usableH = std::max<int64_t>(0, b.height - clampPos(b.trimTop) - clampPos(b.trimBottom));
        entry.fullAreaUnits2 = static_cast<double>(b.width) * b.height;
        double areaMm2 = entry.fullAreaUnits2 / static_cast<double>(UNITS_PER_MM * UNITS_PER_MM);
        entry.costPerMm2 = areaMm2 > 0.0 ? (b.unitCost / areaMm2) : 0.0;
        if (b.unitCost > 0.0) hasCostInfo = true;
        pool.push_back(std::move(entry));
    }
    if (pool.empty()) return finishResp(std::move(resp), "NO_SOLUTION", "No valid bins provided", startTime);

    int64_t totalBudgetMs = std::max<int64_t>(50, req.timeLimitMs);
    int64_t reserveMs = std::min<int64_t>(200, std::max<int64_t>(15, totalBudgetMs / 12));
    auto deadline = startTime + std::chrono::milliseconds(std::max<int64_t>(35, totalBudgetMs - reserveMs));
    SolverContext ctx{req, startTime, deadline, std::move(pool), std::move(items), std::move(typeIdToIdx),
                      totalRequested, hasCostInfo};
    auto constructDeadline = std::min(deadline, startTime + std::chrono::milliseconds(std::max<int64_t>(30, (totalBudgetMs - reserveMs) * 55 / 100)));
    auto firstPassEnd = std::max(constructDeadline, deadline - std::chrono::milliseconds(std::min<int64_t>(450, (totalBudgetMs - reserveMs) / 4)));
    const OrderingMode modes[] = {
        OrderingMode::StrategyPrimary, OrderingMode::RemnantSmallFirst, OrderingMode::RemnantLargeFirst,
        OrderingMode::CostPerAreaAsc, OrderingMode::UnitCostAsc, OrderingMode::FitMatch
    };

    MultiBinPlan bestPlan;
    std::set<int> seenFirst;
    for (OrderingMode mode : modes) {
        if ((MultiBinClock::now() >= constructDeadline && bestPlan.summary.totalPlaced > 0) || ctx.timeUp()) break;
        MultiBinPlan cand;
        std::vector<int> remQty(ctx.items.size(), 0), copyUsed(ctx.pool.size(), 0);
        for (size_t i = 0; i < ctx.items.size(); ++i) remQty[i] = ctx.items[i].qty;
        auto passEnd = (mode == OrderingMode::StrategyPrimary && bestPlan.summary.totalPlaced == 0) ? firstPassEnd : constructDeadline;
        fillSequential(ctx, copyUsed, remQty, mode, passEnd, cand.allocs, &seenFirst);
        acceptIfBetter(cand, bestPlan, ctx.hasCostInfo);
    }

    if (bestPlan.summary.totalPlaced > 0 && !ctx.timeUp()) improveWithGdrr(ctx, bestPlan);
    if (bestPlan.summary.totalPlaced <= 0 || bestPlan.allocs.empty()) {
        return finishResp(std::move(resp), "NO_SOLUTION", "No feasible placement found across available bins", startTime);
    }

    finalizeAllocations(ctx, bestPlan, resp);
    return finishResp(std::move(resp), (resp.totalPlaced > 0) ? "FEASIBLE" : "NO_SOLUTION",
                      (resp.totalPlaced < resp.totalRequested) ? "Partial allocation: bin capacity exhausted" : "", startTime);
}

} // namespace cutkernel
