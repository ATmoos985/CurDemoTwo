#include "cutkernel/irregular_multi_bin_protocol.hpp"
#include "cutkernel/irregular_internal.hpp"

#include <cmath>
#include <iostream>
#include <map>
#include <set>
#include <stdexcept>
#include <string>
#include <vector>

using namespace cutkernel::irregular;

namespace {

std::vector<Point2D> rectPts(double x, double y, double w, double h) {
    return {{x, y}, {x + w, y}, {x + w, y + h}, {x, y + h}};
}

std::vector<Point2D> rotatePtsZeroOrigin(const std::vector<Point2D>& pts, int angleDeg,
                                         double* outW = nullptr, double* outH = nullptr) {
    double rad = angleDeg * 3.14159265358979323846 / 180.0;
    double c = std::cos(rad), s = std::sin(rad);
    int a = ((angleDeg % 360) + 360) % 360;
    if (a == 0) { c = 1; s = 0; }
    else if (a == 90) { c = 0; s = 1; }
    else if (a == 180) { c = -1; s = 0; }
    else if (a == 270) { c = 0; s = -1; }

    std::vector<Point2D> res;
    res.reserve(pts.size());
    double minX = 1e18, minY = 1e18, maxX = -1e18, maxY = -1e18;
    for (const auto& p : pts) {
        double rx = p.x * c - p.y * s;
        double ry = p.x * s + p.y * c;
        res.push_back({rx, ry});
        minX = std::min(minX, rx); minY = std::min(minY, ry);
        maxX = std::max(maxX, rx); maxY = std::max(maxY, ry);
    }
    for (auto& p : res) { p.x -= minX; p.y -= minY; }
    if (outW) *outW = maxX - minX;
    if (outH) *outH = maxY - minY;
    return res;
}

double polyArea(const std::vector<Point2D>& pts) {
    double s = 0.0;
    for (size_t i = 0; i < pts.size(); ++i) {
        const auto& a = pts[i];
        const auto& b = pts[(i + 1) % pts.size()];
        s += a.x * b.y - b.x * a.y;
    }
    return std::abs(s) * 0.5;
}

IrregularItemType makeItem(int typeId, int qty, const std::vector<Point2D>& outer,
                           const std::vector<int>& angles, double minX = 0.0, double maxX = 0.0) {
    IrregularItemType it;
    it.typeId = typeId;
    it.qty = qty;
    it.minX = minX;
    it.maxX = maxX;
    it.netArea = polyArea(outer);
    for (int ang : angles) {
        OrientationSpec ori;
        ori.angleDeg = ang;
        ori.outer = rotatePtsZeroOrigin(outer, ang, &ori.width, &ori.height);
        it.orientations.push_back(std::move(ori));
    }
    return it;
}

IrregularBinSpec makeBin(const std::string& id, double w, double h, int maxCopies,
                         double cost, bool isRemnant, int priority = 0) {
    IrregularBinSpec b;
    b.binId = id;
    b.width = w;
    b.height = h;
    b.maxCopies = maxCopies;
    b.unitCost = cost;
    b.isRemnant = isRemnant;
    b.priority = priority;
    return b;
}

void assertValidIrregularMultiBin(const IrregularMultiBinRequest& req,
                                 const IrregularMultiBinResponse& res,
                                 const std::string& label,
                                 bool expectFull = true) {
    if (res.status != "FEASIBLE") {
        throw std::runtime_error(label + ": expected FEASIBLE, got " + res.status + " (" + res.message + ")");
    }
    if (res.binsUsed != static_cast<int>(res.allocations.size())) {
        throw std::runtime_error(label + ": binsUsed mismatch");
    }

    std::map<std::string, const IrregularBinSpec*> binMap;
    for (const auto& b : req.bins) binMap[b.binId] = &b;

    std::map<int, int> requestedQty;
    std::map<int, const IrregularItemType*> itemMap;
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

    for (const auto& alloc : res.allocations) {
        auto bIt = binMap.find(alloc.binId);
        if (bIt == binMap.end()) throw std::runtime_error(label + ": unknown binId " + alloc.binId);
        const IrregularBinSpec& bin = *bIt->second;
        if (alloc.copyIndex < 1 || (bin.maxCopies > 0 && alloc.copyIndex > bin.maxCopies)) {
            throw std::runtime_error(label + ": invalid copyIndex for " + alloc.binId);
        }
        if (!usedCopyIndices[alloc.binId].insert(alloc.copyIndex).second) {
            throw std::runtime_error(label + ": duplicate copyIndex for " + alloc.binId);
        }
        if (alloc.placements.empty()) {
            throw std::runtime_error(label + ": empty allocation returned");
        }
        sumCost += alloc.unitCost;

        IrregularRequest singleReq;
        singleReq.mode = req.mode;
        singleReq.materialWidth = alloc.width;
        singleReq.materialHeight = alloc.height;
        singleReq.materialOuter = bin.materialOuter;
        singleReq.materialHoles = bin.materialHoles;
        singleReq.trimLeft = bin.trimLeft;
        singleReq.trimRight = bin.trimRight;
        singleReq.trimTop = bin.trimTop;
        singleReq.trimBottom = bin.trimBottom;
        singleReq.pieceGap = req.pieceGap;
        singleReq.kerf = req.kerf;
        singleReq.exclusions = bin.exclusions;
        for (const auto& srcIt : req.itemTypes) {
            IrregularItemType it = srcIt;
            it.minX = std::clamp(it.minX, 0.0, alloc.width);
            it.maxX = (it.maxX > 0.0) ? std::min(it.maxX, alloc.width) : alloc.width;
            singleReq.itemTypes.push_back(std::move(it));
        }

        PreparedContext ctx = buildPreparedContext(singleReq);
        std::vector<PlacementState> states;
        states.reserve(alloc.placements.size());
        for (size_t i = 0; i < alloc.placements.size(); ++i) {
            const auto& p = alloc.placements[i];
            if (itemMap.find(p.typeId) == itemMap.end()) {
                throw std::runtime_error(label + ": unknown typeId");
            }
            ++placedByType[p.typeId];
            ++totalPlaced;

            int tIdx = -1, oIdx = -1;
            for (size_t ti = 0; ti < ctx.itemTypes.size(); ++ti) {
                if (ctx.itemTypes[ti].typeId == p.typeId) {
                    tIdx = static_cast<int>(ti);
                    for (size_t oi = 0; oi < ctx.itemTypes[ti].orientations.size(); ++oi) {
                        if (ctx.itemTypes[ti].orientations[oi].angleDeg == p.angleDeg) {
                            oIdx = static_cast<int>(oi);
                            break;
                        }
                    }
                    break;
                }
            }
            if (tIdx < 0 || oIdx < 0) {
                throw std::runtime_error(label + ": invalid typeId/angleDeg in placement");
            }
            states.push_back({static_cast<int>(i), tIdx, oIdx, toI64(p.x), toI64(p.y), {}, {}});
        }

        std::string err;
        if (!validateSolutionExact(ctx, states, &err)) {
            throw std::runtime_error(label + " (" + alloc.binId + "): exact validation failed: " + err);
        }
    }

    if (totalPlaced != res.totalPlaced) throw std::runtime_error(label + ": totalPlaced mismatch");
    if (std::abs(sumCost - res.totalCost) > 1e-4) throw std::runtime_error(label + ": totalCost mismatch");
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

void testRemnantFirstIrregularConsumption() {
    IrregularMultiBinRequest req;
    req.timeLimitMs = 2500;
    req.strategy = "REMNANT_FIRST";

    IrregularBinSpec remL = makeBin("REM-L", 0, 0, 1, 15.0, true, 10);
    remL.materialOuter = {{0,0},{1200,0},{1200,500},{600,500},{600,1000},{0,1000}};

    IrregularBinSpec remCut = makeBin("REM-CUT", 1100, 900, 1, 18.0, true, 5);
    remCut.materialOuter = {{0,0},{1100,0},{1100,600},{700,900},{0,900}};

    IrregularBinSpec stdSheet = makeBin("SHEET-STD", 1600, 1200, 2, 200.0, false, 0);

    req.bins = {remL, remCut, stdSheet};

    auto lPts = std::vector<Point2D>{{0,0},{500,0},{500,200},{200,200},{200,500},{0,500}};
    auto triPts = std::vector<Point2D>{{0,0},{400,0},{0,400}};
    req.itemTypes.push_back(makeItem(1, 5, lPts, {0, 90, 180, 270}));
    req.itemTypes.push_back(makeItem(2, 5, triPts, {0, 90, 180, 270}));

    auto res = solveMultiBin(req);
    assertValidIrregularMultiBin(req, res, "remnant-first-irregular", true);

    int remUsed = 0;
    for (const auto& a : res.allocations) {
        if (a.isRemnant) ++remUsed;
    }
    if (remUsed < 2) {
        throw std::runtime_error("remnant-first-irregular: expected both irregular remnants consumed, got "
                                 + std::to_string(remUsed));
    }
    std::cout << "[PASS] (a) irregular remnant-first: binsUsed=" << res.binsUsed
              << ", remnantsUsed=" << remUsed << ", util=" << res.overallUtilizationPct
              << "%, cost=" << res.totalCost << "\n";
}

void testMinCostHolesAndLaserPrimitives() {
    IrregularMultiBinRequest req;
    req.timeLimitMs = 2500;
    req.strategy = "MIN_COST";
    req.leadInMm = 3.0;
    req.thermalSpreadRadiusMm = 80.0;
    req.thermalPenaltyWeight = 2.0;

    IrregularBinSpec bigExp = makeBin("EXPENSIVE-BIG", 2400, 1200, 2, 500.0, false, 0);
    IrregularBinSpec cheapHoled = makeBin("CHEAP-HOLED", 1600, 1100, 2, 110.0, false, 0);
    cheapHoled.materialHoles.push_back(rectPts(700, 450, 200, 200));
    cheapHoled.exclusions.push_back({1, rectPts(100, 100, 120, 120)});
    IrregularBinSpec tinyCheap = makeBin("TINY-CHEAP", 350, 350, 3, 30.0, false, 0);

    req.bins = {bigExp, cheapHoled, tinyCheap};

    auto lPts = std::vector<Point2D>{{0,0},{400,0},{400,220},{220,220},{220,400},{0,400}};
    req.itemTypes.push_back(makeItem(1, 4, lPts, {0, 90, 180, 270}));

    auto res = solveMultiBin(req);
    assertValidIrregularMultiBin(req, res, "min-cost-holes-laser", true);
    if (res.binsUsed != 1 || res.allocations[0].binId != "CHEAP-HOLED" || res.totalCost > 110.01) {
        throw std::runtime_error("min-cost-holes-laser: expected 1 CHEAP-HOLED at cost 110, got bins="
                                 + std::to_string(res.binsUsed) + ", cost=" + std::to_string(res.totalCost));
    }
    const auto& alloc = res.allocations[0];
    if (alloc.leadInValidCount + alloc.leadInBlockedCount != 4) {
        throw std::runtime_error("min-cost-holes-laser: expected laser lead-in counts == 4");
    }
    std::cout << "[PASS] (b) min-cost holes+laser: selected=" << alloc.binId
              << ", cost=" << res.totalCost << ", leadInValid=" << alloc.leadInValidCount
              << ", leadInBlocked=" << alloc.leadInBlockedCount
              << ", hotspots=" << alloc.thermalHotspotCount << "\n";
}

void testLnsTailCompactionAndCostReduction() {
    {
        IrregularMultiBinRequest req;
        req.timeLimitMs = 2500;
        req.strategy = "REMNANT_FIRST";
        req.bins.push_back(makeBin("REM-SMALL", 1000, 1000, 2, 90.0, true, 10));
        req.bins.push_back(makeBin("STD-MERGE", 1800, 1000, 1, 110.0, false, 0));

        auto lPts = std::vector<Point2D>{{0,0},{800,0},{800,350},{350,350},{350,800},{0,800}};
        req.itemTypes.push_back(makeItem(1, 2, lPts, {0, 90, 180, 270}));

        auto res = solveMultiBin(req);
        assertValidIrregularMultiBin(req, res, "lns-merge-cost", true);
        if (res.binsUsed != 1 || res.totalCost > 110.01) {
            throw std::runtime_error("lns-merge-cost: expected 1 bin at cost 110, got bins="
                                     + std::to_string(res.binsUsed) + ", cost=" + std::to_string(res.totalCost));
        }
        std::cout << "[PASS] (c1) lns-merge-cost: binsUsed=" << res.binsUsed
                  << ", selected=" << res.allocations[0].binId << ", cost=" << res.totalCost << "\n";
    }
    {
        IrregularMultiBinRequest req;
        req.timeLimitMs = 2500;
        req.strategy = "REMNANT_FIRST";
        req.bins.push_back(makeBin("REM-TINY", 700, 700, 1, 20.0, true, 20));
        req.bins.push_back(makeBin("REM-BIG", 1400, 800, 1, 25.0, true, 5));
        req.bins.push_back(makeBin("STD-FALLBACK", 2000, 1200, 1, 200.0, false, 0));

        auto lPts = std::vector<Point2D>{{0,0},{600,0},{600,250},{250,250},{250,600},{0,600}};
        req.itemTypes.push_back(makeItem(1, 2, lPts, {0, 90, 180, 270}));

        auto res = solveMultiBin(req);
        assertValidIrregularMultiBin(req, res, "lns-remnant-swallow", true);
        if (res.binsUsed != 1 || res.allocations[0].binId != "REM-BIG" || res.totalCost > 25.01) {
            throw std::runtime_error("lns-remnant-swallow: expected 1 REM-BIG bin, got bins="
                                     + std::to_string(res.binsUsed));
        }
        std::cout << "[PASS] (c2) lns-remnant-swallow: selected=" << res.allocations[0].binId
                  << ", binsUsed=" << res.binsUsed << ", cost=" << res.totalCost << "\n";
    }
}

void testDemandConservationAndZeroOverlap() {
    {
        IrregularMultiBinRequest req;
        req.timeLimitMs = 2500;
        req.strategy = "MIN_WASTE";
        req.pieceGap = 5.0;
        req.kerf = 3.0;

        IrregularBinSpec b1 = makeBin("SHEET-A", 2000, 1200, 3, 100.0, false, 0);
        b1.trimLeft = b1.trimRight = b1.trimTop = b1.trimBottom = 15.0;
        IrregularBinSpec b2 = makeBin("SHEET-B", 1500, 1000, 3, 70.0, false, 0);
        b2.trimLeft = b2.trimRight = b2.trimTop = b2.trimBottom = 15.0;
        req.bins = {b1, b2};

        auto lPts = std::vector<Point2D>{{0,0},{450,0},{450,180},{180,180},{180,450},{0,450}};
        auto triPts = std::vector<Point2D>{{0,0},{420,0},{0,380}};
        auto notchPts = std::vector<Point2D>{{0,0},{500,0},{500,320},{320,320},{320,220},{180,220},{180,320},{0,320}};
        // Leave maxX=0 on item 10 & 20, and out-of-range maxX=9999 on item 30 to verify per-bin clamping
        req.itemTypes.push_back(makeItem(10, 3, lPts, {0, 90, 180, 270}, 0.0, 0.0));
        req.itemTypes.push_back(makeItem(20, 3, triPts, {0, 90, 180, 270}, 0.0, 0.0));
        req.itemTypes.push_back(makeItem(30, 2, notchPts, {0, 90, 180, 270}, -20.0, 9999.0));

        auto res = solveMultiBin(req);
        assertValidIrregularMultiBin(req, res, "conservation-exact", true);
        std::cout << "[PASS] (d1) conservation-exact: placed=" << res.totalPlaced << "/" << res.totalRequested
                  << ", binsUsed=" << res.binsUsed << ", util=" << res.overallUtilizationPct << "%\n";
    }
    {
        IrregularMultiBinRequest req;
        req.timeLimitMs = 1500;
        req.bins.push_back(makeBin("SMALL-1", 900, 600, 1, 50.0, true, 1));
        auto triPts = std::vector<Point2D>{{0,0},{500,0},{0,500}};
        req.itemTypes.push_back(makeItem(1, 6, triPts, {0, 90, 180, 270}));

        auto res = solveMultiBin(req);
        assertValidIrregularMultiBin(req, res, "conservation-partial", false);
        if (res.totalPlaced <= 0 || res.totalPlaced >= 6 || res.binsUsed != 1) {
            throw std::runtime_error("conservation-partial: unexpected partial count " + std::to_string(res.totalPlaced));
        }
        std::cout << "[PASS] (d2) conservation-partial: placed=" << res.totalPlaced
                  << "/" << res.totalRequested << "\n";
    }
}

void testSharedNfpAndTailSwallow() {
    IrregularMultiBinRequest req;
    req.timeLimitMs = 2500;
    req.strategy = "REMNANT_FIRST";
    IrregularBinSpec remA = makeBin("REM-HOLE", 1200, 900, 1, 20.0, true, 10);
    remA.materialHoles.push_back(rectPts(500, 350, 180, 180));
    IrregularBinSpec remB = makeBin("REM-L", 1100, 900, 1, 22.0, true, 8);
    remB.materialOuter = {{0,0},{1100,0},{1100,520},{650,520},{650,900},{0,900}};
    IrregularBinSpec stdM = makeBin("STD-M", 1600, 1100, 3, 110.0, false, 0);
    IrregularBinSpec stdL = makeBin("STD-L", 2200, 1200, 3, 180.0, false, 0);
    req.bins = {remA, remB, stdM, stdL};

    auto lPts = std::vector<Point2D>{{0,0},{440,0},{440,170},{170,170},{170,440},{0,440}};
    auto tPts = std::vector<Point2D>{{0,0},{420,0},{420,140},{280,140},{280,380},{140,380},{140,140},{0,140}};
    auto triPts = std::vector<Point2D>{{0,0},{360,0},{0,360}};
    req.itemTypes.push_back(makeItem(1, 8, lPts, {0, 90, 180, 270}));
    req.itemTypes.push_back(makeItem(2, 7, tPts, {0, 90, 180, 270}));
    req.itemTypes.push_back(makeItem(3, 7, triPts, {0, 90, 180, 270}));

    auto res = solveMultiBin(req);
    assertValidIrregularMultiBin(req, res, "shared-nfp-swallow", true);
    std::cout << "[PASS] (e) shared-nfp-swallow: binsUsed=" << res.binsUsed
              << ", cost=" << res.totalCost << ", util=" << res.overallUtilizationPct
              << "%, elapsed=" << res.elapsedMs << "ms\n";
}

} // namespace

int main() {
    try {
        testRemnantFirstIrregularConsumption();
        testMinCostHolesAndLaserPrimitives();
        testLnsTailCompactionAndCostReduction();
        testDemandConservationAndZeroOverlap();
        testSharedNfpAndTailSwallow();
        std::cout << "ALL MULTI-BIN IRREGULAR TESTS PASSED!\n";
        return 0;
    } catch (const std::exception& ex) {
        std::cerr << "MULTI-BIN IRREGULAR TEST FAILED: " << ex.what() << "\n";
        return 1;
    }
}
