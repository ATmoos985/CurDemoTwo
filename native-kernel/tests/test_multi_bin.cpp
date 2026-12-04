#include "cutkernel/multi_bin_protocol.hpp"

#include <cmath>
#include <cstdint>
#include <iostream>
#include <map>
#include <set>
#include <stdexcept>
#include <string>
#include <unordered_set>
#include <vector>

using namespace cutkernel;

namespace {

bool rectOverlap(int64_t x1, int64_t y1, int64_t w1, int64_t h1,
                 int64_t x2, int64_t y2, int64_t w2, int64_t h2) {
    return (x1 + w1 > x2) && (x2 + w2 > x1) && (y1 + h1 > y2) && (y2 + h2 > y1);
}

bool violatesSpacing(const PlacedPieceOut& a, const PlacedPieceOut& b, int64_t minSep) {
    return (a.x + a.w + minSep > b.x) && (b.x + b.w + minSep > a.x)
        && (a.y + a.h + minSep > b.y) && (b.y + b.h + minSep > a.y);
}

ItemTypeSpec makeItemMm(int id, int64_t wMm, int64_t hMm, int qty, bool allowRot) {
    ItemTypeSpec it;
    it.typeId = id;
    it.w = wMm * UNITS_PER_MM;
    it.h = hMm * UNITS_PER_MM;
    it.qty = qty;
    it.allowRotation = allowRot;
    return it;
}

BinSpec makeBinMm(const std::string& id, int64_t wMm, int64_t hMm, int maxCopies,
                  double cost, bool isRemnant, int priority = 0) {
    BinSpec b;
    b.binId = id;
    b.width = wMm * UNITS_PER_MM;
    b.height = hMm * UNITS_PER_MM;
    b.maxCopies = maxCopies;
    b.unitCost = cost;
    b.isRemnant = isRemnant;
    b.priority = priority;
    return b;
}

void assertValidMultiBinSolution(const MultiBinRequest& req,
                                 const MultiBinResponse& res,
                                 const std::string& label,
                                 bool expectFull = true) {
    if (res.status != "FEASIBLE") {
        throw std::runtime_error(label + ": expected FEASIBLE, got " + res.status + " (" + res.message + ")");
    }
    if (res.binsUsed != static_cast<int>(res.allocations.size())) {
        throw std::runtime_error(label + ": binsUsed mismatch");
    }

    std::map<std::string, const BinSpec*> binMap;
    for (const auto& b : req.bins) binMap[b.binId] = &b;

    std::map<int, int> requestedQty;
    std::map<int, const ItemTypeSpec*> itemMap;
    int totalReq = 0;
    for (const auto& it : req.itemTypes) {
        if (it.qty <= 0) continue;
        requestedQty[it.typeId] += it.qty;
        itemMap[it.typeId] = &it;
        totalReq += it.qty;
    }
    if (res.totalRequested != totalReq) {
        throw std::runtime_error(label + ": totalRequested mismatch");
    }

    std::map<int, int> placedByType;
    std::map<std::string, std::set<int>> usedCopyIndices;
    int totalPlaced = 0;
    double sumCost = 0.0;
    int64_t minSep = std::max(std::max<int64_t>(0, req.kerf), std::max<int64_t>(0, req.pieceGap));

    for (const auto& alloc : res.allocations) {
        auto bIt = binMap.find(alloc.binId);
        if (bIt == binMap.end()) {
            throw std::runtime_error(label + ": unknown binId " + alloc.binId);
        }
        const BinSpec& bin = *bIt->second;
        if (alloc.copyIndex < 1 || (bin.maxCopies > 0 && alloc.copyIndex > bin.maxCopies)) {
            throw std::runtime_error(label + ": invalid copyIndex for " + alloc.binId);
        }
        if (!usedCopyIndices[alloc.binId].insert(alloc.copyIndex).second) {
            throw std::runtime_error(label + ": duplicate copyIndex for " + alloc.binId);
        }
        if (alloc.pieces.empty()) {
            throw std::runtime_error(label + ": empty allocation returned");
        }

        sumCost += alloc.unitCost;
        for (size_t i = 0; i < alloc.pieces.size(); ++i) {
            const auto& p = alloc.pieces[i];
            auto itFind = itemMap.find(p.typeId);
            if (itFind == itemMap.end()) {
                throw std::runtime_error(label + ": unknown typeId " + std::to_string(p.typeId));
            }
            const ItemTypeSpec& spec = *itFind->second;
            ++placedByType[p.typeId];
            ++totalPlaced;

            if (p.rotated && !spec.allowRotation) {
                throw std::runtime_error(label + ": disallowed rotation");
            }
            int64_t expW = p.rotated ? spec.h : spec.w;
            int64_t expH = p.rotated ? spec.w : spec.h;
            if (p.w != expW || p.h != expH) {
                throw std::runtime_error(label + ": piece dimension mismatch");
            }
            if (p.x < bin.trimLeft || p.x + p.w > bin.width - bin.trimRight ||
                p.y < bin.trimTop || p.y + p.h > bin.height - bin.trimBottom) {
                throw std::runtime_error(label + ": piece violates trim/bin bounds");
            }
            int64_t effMaxX = (spec.maxX > 0) ? std::min(spec.maxX, bin.width) : bin.width;
            if (p.x < spec.minX || p.x + p.w > effMaxX) {
                throw std::runtime_error(label + ": piece violates minX/maxX");
            }

            std::unordered_set<int> hardIds(spec.hardDefectIds.begin(), spec.hardDefectIds.end());
            for (const auto& d : bin.defects) {
                bool isHard = !spec.useExplicitHardDefects || (hardIds.count(d.id) > 0);
                if (isHard && rectOverlap(p.x, p.y, p.w, p.h, d.x, d.y, d.w, d.h)) {
                    throw std::runtime_error(label + ": piece hits hard defect");
                }
            }

            for (size_t j = 0; j < i; ++j) {
                const auto& q = alloc.pieces[j];
                if (rectOverlap(p.x, p.y, p.w, p.h, q.x, q.y, q.w, q.h)) {
                    throw std::runtime_error(label + ": piece overlap detected");
                }
                if (minSep > 0 && violatesSpacing(p, q, minSep)) {
                    throw std::runtime_error(label + ": spacing < minSep");
                }
            }
        }
    }

    if (totalPlaced != res.totalPlaced) {
        throw std::runtime_error(label + ": totalPlaced mismatch");
    }
    if (std::abs(sumCost - res.totalCost) > 1e-4) {
        throw std::runtime_error(label + ": totalCost mismatch");
    }
    for (const auto& [tid, cnt] : placedByType) {
        if (cnt > requestedQty[tid]) {
            throw std::runtime_error(label + ": exceeded requested qty for typeId " + std::to_string(tid));
        }
    }
    if (expectFull && res.totalPlaced != res.totalRequested) {
        throw std::runtime_error(label + ": expected full placement " + std::to_string(res.totalPlaced)
                                 + "/" + std::to_string(res.totalRequested));
    }
}

void testRemnantFirstConsumption() {
    MultiBinRequest req;
    req.timeLimitMs = 1500;
    req.strategy = "REMNANT_FIRST";
    req.bins.push_back(makeBinMm("REM-A", 1000, 800, 1, 10.0, true, 10));
    req.bins.push_back(makeBinMm("REM-B", 1200, 900, 1, 12.0, true, 5));
    req.bins.push_back(makeBinMm("SHEET-STD", 1600, 1000, 2, 200.0, false, 0));

    req.itemTypes.push_back(makeItemMm(1, 500, 400, 4, true));
    req.itemTypes.push_back(makeItemMm(2, 600, 450, 4, true));
    req.itemTypes.push_back(makeItemMm(3, 800, 500, 3, true));

    auto res = solveMultiBin(req);
    assertValidMultiBinSolution(req, res, "remnant-first");

    int remCount = 0;
    for (const auto& a : res.allocations) {
        if (a.isRemnant) ++remCount;
    }
    if (remCount < 2) {
        throw std::runtime_error("remnant-first: expected both remnants to be consumed first, got "
                                 + std::to_string(remCount));
    }
    std::cout << "[PASS] (a) remnant-first: binsUsed=" << res.binsUsed
              << ", remnantsUsed=" << remCount << ", totalCost=" << res.totalCost << "\n";
}

void testMinCostMultiSizeSelection() {
    MultiBinRequest req;
    req.timeLimitMs = 1500;
    req.strategy = "MIN_COST";
    req.bins.push_back(makeBinMm("EXPENSIVE-BIG", 2440, 1220, 3, 500.0, false, 0));
    req.bins.push_back(makeBinMm("CHEAP-MED", 1500, 1200, 3, 120.0, false, 0));
    req.bins.push_back(makeBinMm("TINY-CHEAP", 800, 600, 4, 40.0, false, 0));

    req.itemTypes.push_back(makeItemMm(1, 700, 550, 4, false));

    auto res = solveMultiBin(req);
    assertValidMultiBinSolution(req, res, "min-cost-multi-size");
    if (res.binsUsed != 1 || res.allocations[0].binId != "CHEAP-MED" || res.totalCost > 120.01) {
        throw std::runtime_error("min-cost-multi-size: expected 1 CHEAP-MED at cost 120, got bins="
                                 + std::to_string(res.binsUsed) + ", cost=" + std::to_string(res.totalCost));
    }
    std::cout << "[PASS] (b) min-cost: selected=" << res.allocations[0].binId
              << ", totalCost=" << res.totalCost << "\n";
}

void testLnsTailCompactionAndCostReduction() {
    // Case 1: 2 small remnants (cost 90 each = 180) merged into 1 standard bin (cost 110) -> fewer bins & lower cost
    {
        MultiBinRequest req;
        req.timeLimitMs = 1500;
        req.strategy = "REMNANT_FIRST";
        req.bins.push_back(makeBinMm("REM-SMALL", 1000, 1000, 2, 90.0, true, 10));
        req.bins.push_back(makeBinMm("STD-MERGE", 2000, 1000, 1, 110.0, false, 0));
        req.itemTypes.push_back(makeItemMm(1, 900, 900, 2, false));

        auto res = solveMultiBin(req);
        assertValidMultiBinSolution(req, res, "lns-merge-cost");
        if (res.binsUsed != 1 || res.totalCost > 110.01) {
            throw std::runtime_error("lns-merge-cost: expected 1 bin at cost 110, got bins="
                                     + std::to_string(res.binsUsed) + ", cost=" + std::to_string(res.totalCost));
        }
        std::cout << "[PASS] (c1) lns-merge-cost: binsUsed=" << res.binsUsed
                  << ", totalCost=" << res.totalCost << "\n";
    }
    // Case 2: large remnant swallows 2 pieces so binsUsed drops from 2 to 1
    {
        MultiBinRequest req;
        req.timeLimitMs = 1500;
        req.strategy = "REMNANT_FIRST";
        req.bins.push_back(makeBinMm("REM-TINY", 700, 700, 1, 20.0, true, 20));
        req.bins.push_back(makeBinMm("REM-BIG", 1500, 800, 1, 25.0, true, 5));
        req.bins.push_back(makeBinMm("STD-FALLBACK", 2000, 1200, 1, 200.0, false, 0));
        req.itemTypes.push_back(makeItemMm(1, 650, 650, 2, false));

        auto res = solveMultiBin(req);
        assertValidMultiBinSolution(req, res, "lns-remnant-swallow");
        if (res.binsUsed != 1 || res.allocations[0].binId != "REM-BIG" || res.totalCost > 25.01) {
            throw std::runtime_error("lns-remnant-swallow: expected 1 REM-BIG bin, got bins="
                                     + std::to_string(res.binsUsed));
        }
        std::cout << "[PASS] (c2) lns-remnant-swallow: selected=" << res.allocations[0].binId
                  << ", binsUsed=" << res.binsUsed << ", totalCost=" << res.totalCost << "\n";
    }
}

void testDemandConservationStrict() {
    // Abundant bin capacity but limited demand: must never over-produce
    {
        MultiBinRequest req;
        req.timeLimitMs = 1200;
        req.strategy = "MIN_WASTE";
        req.bins.push_back(makeBinMm("SHEET-A", 2000, 1200, 3, 100.0, false, 0));
        req.bins.push_back(makeBinMm("SHEET-B", 1500, 1000, 3, 70.0, false, 0));
        req.itemTypes.push_back(makeItemMm(10, 300, 300, 3, true));
        req.itemTypes.push_back(makeItemMm(20, 400, 250, 2, true));
        req.itemTypes.push_back(makeItemMm(30, 500, 500, 1, false));

        auto res = solveMultiBin(req);
        assertValidMultiBinSolution(req, res, "demand-conservation-exact", true);
        std::cout << "[PASS] (d1) conservation-exact: placed=" << res.totalPlaced
                  << "/" << res.totalRequested << ", binsUsed=" << res.binsUsed << "\n";
    }
    // Tight capacity: partial allocation must still conserve qty & respect maxCopies
    {
        MultiBinRequest req;
        req.timeLimitMs = 1000;
        req.bins.push_back(makeBinMm("SMALL-1", 1000, 600, 1, 50.0, true, 1));
        req.itemTypes.push_back(makeItemMm(1, 500, 500, 5, false));

        auto res = solveMultiBin(req);
        assertValidMultiBinSolution(req, res, "demand-conservation-partial", false);
        if (res.totalPlaced != 2 || res.binsUsed != 1) {
            throw std::runtime_error("demand-conservation-partial: expected 2/5 placed on 1 bin");
        }
        std::cout << "[PASS] (d2) conservation-partial: placed=" << res.totalPlaced
                  << "/" << res.totalRequested << "\n";
    }
}

void testGeometryTrimDefectAndKerf() {
    MultiBinRequest req;
    req.timeLimitMs = 1500;
    req.strategy = "REMNANT_FIRST";
    req.kerf = 30;     // 3 mm
    req.pieceGap = 20; // 2 mm -> minSep = 3 mm
    req.minReusableW = 100 * UNITS_PER_MM;
    req.minReusableH = 100 * UNITS_PER_MM;

    BinSpec b1 = makeBinMm("BIN-TRIM-1", 1200, 1000, 1, 40.0, true, 10);
    b1.trimLeft = 40 * UNITS_PER_MM;
    b1.trimRight = 30 * UNITS_PER_MM;
    b1.trimTop = 25 * UNITS_PER_MM;
    b1.trimBottom = 35 * UNITS_PER_MM;
    b1.defects.push_back({1, 500 * UNITS_PER_MM, 400 * UNITS_PER_MM, 150 * UNITS_PER_MM, 150 * UNITS_PER_MM});

    BinSpec b2 = makeBinMm("BIN-TRIM-2", 1500, 1200, 2, 100.0, false, 0);
    b2.trimLeft = 20 * UNITS_PER_MM;
    b2.trimRight = 20 * UNITS_PER_MM;
    b2.trimTop = 20 * UNITS_PER_MM;
    b2.trimBottom = 20 * UNITS_PER_MM;
    b2.defects.push_back({2, 200 * UNITS_PER_MM, 200 * UNITS_PER_MM, 100 * UNITS_PER_MM, 100 * UNITS_PER_MM});

    req.bins.push_back(b1);
    req.bins.push_back(b2);

    // Leave minX/maxX default (0/0) to verify per-bin [0, bin.width] clamping works across different widths
    req.itemTypes.push_back(makeItemMm(1, 450, 350, 5, true));
    req.itemTypes.push_back(makeItemMm(2, 300, 400, 6, false));

    auto res = solveMultiBin(req);
    assertValidMultiBinSolution(req, res, "geometry-trim-defect-kerf", true);
    std::cout << "[PASS] (e) geometry-trim-defect-kerf: placed=" << res.totalPlaced
              << "/" << res.totalRequested << ", binsUsed=" << res.binsUsed
              << ", util=" << res.overallUtilizationPct << "%\n";
}

void testGdrrTailAbsorbAndBinSwap() {
    MultiBinRequest req;
    req.timeLimitMs = 2000;
    req.strategy = "MIN_COST";
    req.kerf = 20;
    req.pieceGap = 20;
    req.bins.push_back(makeBinMm("REM-1", 1000, 750, 1, 25.0, true, 10));
    req.bins.push_back(makeBinMm("STD-M", 1500, 1000, 4, 95.0, false, 0));
    req.bins.push_back(makeBinMm("STD-L", 2000, 1200, 4, 155.0, false, 0));

    req.itemTypes.push_back(makeItemMm(1, 700, 450, 4, true));
    req.itemTypes.push_back(makeItemMm(2, 500, 400, 4, true));
    req.itemTypes.push_back(makeItemMm(3, 400, 300, 6, true));
    req.itemTypes.push_back(makeItemMm(4, 300, 250, 4, true));

    auto res = solveMultiBin(req);
    assertValidMultiBinSolution(req, res, "gdrr-tail-absorb-swap", true);
    if (res.binsUsed > 3) {
        throw std::runtime_error("gdrr-tail-absorb-swap: expected <= 3 bins, got " + std::to_string(res.binsUsed));
    }
    std::cout << "[PASS] (f) gdrr-tail-absorb-swap: binsUsed=" << res.binsUsed
              << ", totalCost=" << res.totalCost << ", util=" << res.overallUtilizationPct << "%\n";
}

} // namespace

int main() {
    try {
        testRemnantFirstConsumption();
        testMinCostMultiSizeSelection();
        testLnsTailCompactionAndCostReduction();
        testDemandConservationStrict();
        testGeometryTrimDefectAndKerf();
        testGdrrTailAbsorbAndBinSwap();
        std::cout << "ALL MULTI-BIN TESTS PASSED!\n";
        return 0;
    } catch (const std::exception& ex) {
        std::cerr << "MULTI-BIN TEST FAILED: " << ex.what() << "\n";
        return 1;
    }
}
