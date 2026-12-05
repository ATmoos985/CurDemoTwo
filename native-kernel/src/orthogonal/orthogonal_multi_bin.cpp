#include "cutkernel/orthogonal_solver.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <limits>
#include <numeric>
#include <unordered_map>
#include <vector>

namespace cutkernel::orthogonal {

namespace {

SolveRequest makeBinSolveRequest(const MultiBinRequest& req, const BinSpec& bin,
                                 const std::vector<ItemTypeSpec>& items,
                                 const std::vector<int>& remQty, int64_t timeLimitMs) {
    SolveRequest sr;
    sr.schemaVersion = req.schemaVersion;
    sr.timeLimitMs = std::max<int64_t>(40, timeLimitMs);
    sr.threads = req.threads;
    sr.rollW = bin.width;
    sr.rollH = bin.height;
    sr.horizontalFirst = req.horizontalFirst;
    sr.continuesAfterRegion = bin.continuesAfterRegion;
    sr.trimLeft = bin.trimLeft;
    sr.trimRight = bin.trimRight;
    sr.trimTop = bin.trimTop;
    sr.trimBottom = bin.trimBottom;
    sr.kerf = req.kerf;
    sr.pieceGap = req.pieceGap;
    sr.commonEdgeBonus = req.commonEdgeBonus;
    sr.maxStages = req.maxStages;
    sr.minReusableW = req.minReusableW;
    sr.minReusableH = req.minReusableH;
    sr.defects = bin.defects;
    sr.itemTypes.reserve(items.size());
    for (size_t i = 0; i < items.size(); ++i) {
        if (remQty[i] <= 0) continue;
        ItemTypeSpec it = items[i];
        it.qty = remQty[i];
        if (it.maxX <= 0) it.maxX = bin.width;
        else it.maxX = std::min(it.maxX, bin.width);
        sr.itemTypes.push_back(std::move(it));
    }
    return sr;
}

BinAllocationOut toAllocation(const BinSpec& bin, int copyIndex, const SolveResponse& sr) {
    BinAllocationOut a;
    a.binId = bin.binId;
    a.copyIndex = copyIndex;
    a.width = bin.width;
    a.height = bin.height;
    a.unitCost = bin.unitCost;
    a.isRemnant = bin.isRemnant;
    a.pieces = sr.pieces;
    a.cuts = sr.cuts;
    a.remnants = sr.remnants;
    int64_t maxY = 0;
    double placedAreaUnits = 0.0;
    for (const auto& p : sr.pieces) {
        maxY = std::max(maxY, p.y + p.h);
        placedAreaUnits += static_cast<double>(p.w) * static_cast<double>(p.h);
    }
    a.usedHeight = maxY;
    double denom = static_cast<double>(bin.width) * static_cast<double>(bin.height);
    a.utilizationPct = denom > 0.0 ? (placedAreaUnits / denom * 100.0) : 0.0;
    return a;
}

double scoreBinCandidate(const std::string& strategy, const BinSpec& bin, const SolveResponse& sr) {
    double placedArea = 0.0;
    for (const auto& p : sr.pieces) placedArea += static_cast<double>(p.w) * static_cast<double>(p.h);
    if (placedArea <= 0.0) return -1e18;
    double binArea = std::max(1.0, static_cast<double>(bin.width) * static_cast<double>(bin.height));
    double util = placedArea / binArea;
    double cost = std::max(1e-6, bin.unitCost);

    if (strategy == "MIN_COST") {
        return (placedArea / cost) * 1e-4 + util * 10.0;
    }
    if (strategy == "MIN_WASTE") {
        return util * 1000.0 + placedArea * 1e-8;
    }
    // REMNANT_FIRST (default)
    double remBonus = bin.isRemnant ? 1e6 : 0.0;
    double prioBonus = static_cast<double>(bin.priority) * 100.0;
    return remBonus + prioBonus + util * 1000.0 + placedArea * 1e-8;
}

} // namespace

MultiBinResponse solveMultiBin(const MultiBinRequest& req) {
    auto startTime = std::chrono::steady_clock::now();
    auto deadline = startTime + std::chrono::milliseconds(std::max<int64_t>(200, req.timeLimitMs));

    MultiBinResponse res;
    res.schemaVersion = req.schemaVersion;
    std::unordered_map<int, size_t> typeIdToIdx;
    std::vector<ItemTypeSpec> items;
    std::vector<int> remQty;
    items.reserve(req.itemTypes.size());
    remQty.reserve(req.itemTypes.size());
    for (const auto& src : req.itemTypes) {
        int q = std::max(0, src.qty);
        if (q <= 0 || src.w <= 0 || src.h <= 0) continue;
        auto [itFound, inserted] = typeIdToIdx.emplace(src.typeId, items.size());
        if (inserted) {
            items.push_back(src);
            items.back().qty = q;
            remQty.push_back(q);
        } else {
            items[itFound->second].qty += q;
            remQty[itFound->second] += q;
        }
        res.totalRequested += q;
    }
    if (res.totalRequested <= 0 || req.bins.empty()) {
        res.status = "NO_SOLUTION";
        res.message = "No items or bins provided";
        return res;
    }

    std::vector<int> binUsedCopies(req.bins.size(), 0);
    auto remainingCount = [&]() {
        int s = 0;
        for (int q : remQty) s += q;
        return s;
    };

    // Phase 1: Constructive greedy multi-bin assignment
    while (remainingCount() > 0 && std::chrono::steady_clock::now() < deadline) {
        int bestBi = -1;
        double bestScore = -1e18;
        SolveResponse bestSr;

        auto remMs = std::chrono::duration_cast<std::chrono::milliseconds>(deadline - std::chrono::steady_clock::now()).count();
        int64_t perBinMs = std::clamp<int64_t>(remMs / std::max<int64_t>(2, static_cast<int64_t>(req.bins.size()) * 2), 60, 350);

        for (size_t bi = 0; bi < req.bins.size(); ++bi) {
            if (std::chrono::steady_clock::now() >= deadline) break;
            const auto& bin = req.bins[bi];
            if (bin.width <= 0 || bin.height <= 0) continue;
            if (bin.maxCopies > 0 && binUsedCopies[bi] >= bin.maxCopies) continue;

            SolveRequest sr = makeBinSolveRequest(req, bin, items, remQty, perBinMs);
            SolveResponse cand = solve(sr);
            if (cand.status != "FEASIBLE" || cand.pieces.empty()) continue;

            double sc = scoreBinCandidate(req.strategy, bin, cand);
            if (sc > bestScore) {
                bestScore = sc;
                bestBi = static_cast<int>(bi);
                bestSr = std::move(cand);
            }
        }
        if (bestBi < 0) break;

        binUsedCopies[static_cast<size_t>(bestBi)]++;
        for (const auto& p : bestSr.pieces) {
            auto it = typeIdToIdx.find(p.typeId);
            if (it != typeIdToIdx.end() && remQty[it->second] > 0) remQty[it->second]--;
        }
        res.allocations.push_back(toAllocation(req.bins[static_cast<size_t>(bestBi)],
                                               binUsedCopies[static_cast<size_t>(bestBi)], bestSr));
    }

    // Phase 2: GDRR tail-absorb / 2-into-1 merge polish
    if (res.allocations.size() >= 2 && std::chrono::steady_clock::now() < deadline) {
        const size_t last = res.allocations.size() - 1;
        const size_t prev = res.allocations.size() - 2;
        std::vector<int> mergedQty(items.size(), 0);
        int mergedTotal = 0;
        for (const auto& p : res.allocations[prev].pieces) {
            auto it = typeIdToIdx.find(p.typeId);
            if (it != typeIdToIdx.end()) { mergedQty[it->second]++; mergedTotal++; }
        }
        for (const auto& p : res.allocations[last].pieces) {
            auto it = typeIdToIdx.find(p.typeId);
            if (it != typeIdToIdx.end()) { mergedQty[it->second]++; mergedTotal++; }
        }
        double twoCost = res.allocations[prev].unitCost + res.allocations[last].unitCost;
        double prevArea = static_cast<double>(res.allocations[prev].width) * static_cast<double>(res.allocations[prev].height);
        double lastArea = static_cast<double>(res.allocations[last].width) * static_cast<double>(res.allocations[last].height);
        for (size_t bi = 0; bi < req.bins.size() && std::chrono::steady_clock::now() < deadline; ++bi) {
            const auto& bin = req.bins[bi];
            if (bin.unitCost > twoCost + 1e-6) continue;
            double binArea = static_cast<double>(bin.width) * static_cast<double>(bin.height);
            if (std::abs(bin.unitCost - twoCost) <= 1e-6 && binArea > prevArea + lastArea + 1e-6) continue;
            if (bin.maxCopies > 0 && binUsedCopies[bi] >= bin.maxCopies) {
                // Allow if one of the two released bins is this same binId
                bool releasedSame = (res.allocations[prev].binId == bin.binId || res.allocations[last].binId == bin.binId);
                if (!releasedSame) continue;
            }
            SolveRequest sr = makeBinSolveRequest(req, bin, items, mergedQty, 200);
            SolveResponse cand = solve(sr);
            if (cand.status == "FEASIBLE" && static_cast<int>(cand.pieces.size()) == mergedTotal) {
                res.allocations.pop_back();
                res.allocations.pop_back();
                res.allocations.push_back(toAllocation(bin, 1, cand));
                break;
            }
        }
    }

    std::unordered_map<std::string, int> copyCounter;
    for (auto& a : res.allocations) {
        a.copyIndex = ++copyCounter[a.binId];
    }

    // Aggregate metrics
    double totalPlacedAreaMm2 = 0.0;
    double totalBinAreaMm2 = 0.0;
    for (const auto& a : res.allocations) {
        res.totalPlaced += static_cast<int>(a.pieces.size());
        res.totalCost += a.unitCost;
        totalBinAreaMm2 += (static_cast<double>(a.width) / UNITS_PER_MM) *
                           (static_cast<double>(a.height) / UNITS_PER_MM);
        for (const auto& p : a.pieces) {
            totalPlacedAreaMm2 += (static_cast<double>(p.w) / UNITS_PER_MM) *
                                  (static_cast<double>(p.h) / UNITS_PER_MM);
        }
    }
    res.binsUsed = static_cast<int>(res.allocations.size());
    res.totalAreaMm2 = totalPlacedAreaMm2;
    res.overallUtilizationPct = totalBinAreaMm2 > 0.0 ? (totalPlacedAreaMm2 / totalBinAreaMm2 * 100.0) : 0.0;
    res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - startTime).count();
    res.status = res.allocations.empty() ? "NO_SOLUTION" : "FEASIBLE";
    return res;
}

} // namespace cutkernel::orthogonal
