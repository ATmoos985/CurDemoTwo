#include "cutkernel/guillotine_solver.hpp"
#include "cutkernel/orthogonal_solver.hpp"

#include <algorithm>
#include <cmath>
#include <iomanip>
#include <iostream>
#include <vector>

using namespace cutkernel;

namespace {

int g_failures = 0;
#define REQUIRE(cond) do { \
    if (!(cond)) { \
        std::cerr << "REQUIRE FAILED at line " << __LINE__ << ": " << #cond << std::endl; \
        ++g_failures; \
    } \
} while (0)

void assertOrthogonalValid(const SolveRequest& req, const SolveResponse& res, const char* tag) {
    REQUIRE(res.status == "FEASIBLE");
    const int64_t g = std::max<int64_t>(0, std::max(req.kerf, req.pieceGap));
    const int64_t x0 = std::max<int64_t>(0, req.trimLeft);
    const int64_t y0 = std::max<int64_t>(0, req.trimTop);
    const int64_t x1 = req.rollW - std::max<int64_t>(0, req.trimRight);
    const int64_t y1 = req.rollH - std::max<int64_t>(0, req.trimBottom);

    for (size_t i = 0; i < res.pieces.size(); ++i) {
        const auto& a = res.pieces[i];
        REQUIRE(a.x >= x0 && a.y >= y0 && a.x + a.w <= x1 && a.y + a.h <= y1);
        for (const auto& d : req.defects) {
            bool ov = (a.x < d.x + d.w && d.x < a.x + a.w && a.y < d.y + d.h && d.y < a.y + a.h);
            REQUIRE(!ov);
        }
        for (size_t j = i + 1; j < res.pieces.size(); ++j) {
            const auto& b = res.pieces[j];
            bool ov = (a.x < b.x + b.w + g && b.x < a.x + a.w + g &&
                       a.y < b.y + b.h + g && b.y < a.y + a.h + g);
            if (ov) {
                std::cerr << "[" << tag << "] overlap between piece " << i << " and " << j << "\n";
                ++g_failures;
            }
        }
    }
    // Check perimeter cuts do not strictly penetrate any piece interior
    for (const auto& c : res.cuts) {
        if (c.horizontal) {
            REQUIRE(c.pos >= 0 && c.pos <= req.rollH && c.start >= 0 && c.end <= req.rollW && c.end > c.start);
            for (const auto& p : res.pieces) {
                bool pen = (c.pos > p.y && c.pos < p.y + p.h && c.start < p.x + p.w && c.end > p.x);
                REQUIRE(!pen);
            }
        } else {
            REQUIRE(c.pos >= 0 && c.pos <= req.rollW && c.start >= 0 && c.end <= req.rollH && c.end > c.start);
            for (const auto& p : res.pieces) {
                bool pen = (c.pos > p.x && c.pos < p.x + p.w && c.start < p.y + p.h && c.end > p.y);
                REQUIRE(!pen);
            }
        }
    }
}

// 1) Classic Pinwheel Non-Guillotine Instance:
//    Plate 100x100 (1000x1000 units), 4 pieces of 60x40 + 1 center square 20x20 = 100% area!
//    Guillotine can place at most 4 pieces (<= 80%), while Orthogonal places all 5 (100%).
void testPinwheelNonGuillotineVsGuillotine() {
    SolveRequest req;
    req.rollW = 1000;
    req.rollH = 1000;
    req.timeLimitMs = 1500;
    req.horizontalFirst = true;

    ItemTypeSpec wing;
    wing.typeId = 1; wing.w = 600; wing.h = 400; wing.qty = 4; wing.allowRotation = true; wing.maxX = 1000;
    ItemTypeSpec core;
    core.typeId = 2; core.w = 200; core.h = 200; core.qty = 1; core.allowRotation = false; core.maxX = 1000;
    req.itemTypes = {wing, core};

    auto gRes = guillotine::solve(req);
    auto oRes = orthogonal::solve(req);
    assertOrthogonalValid(req, oRes, "pinwheel");

    int64_t gArea = 0, oArea = 0;
    for (const auto& p : gRes.pieces) gArea += p.w * p.h;
    for (const auto& p : oRes.pieces) oArea += p.w * p.h;
    double gUtil = static_cast<double>(gArea) / (1000.0 * 1000.0) * 100.0;
    double oUtil = static_cast<double>(oArea) / (1000.0 * 1000.0) * 100.0;

    std::cout << "[PASS] pinwheel: guillotine=" << gRes.pieces.size() << "/5 (" << std::fixed << std::setprecision(2)
              << gUtil << "%) vs orthogonal=" << oRes.pieces.size() << "/5 (" << oUtil
              << "%, elapsed=" << oRes.elapsedMs << "ms)" << std::endl;
    REQUIRE(oRes.pieces.size() == 5);
    REQUIRE(oUtil >= 99.99);
    REQUIRE(oUtil > gUtil + 15.0);
}

// 2) Defects + Kerf + PieceGap + Four-side trim + Remnants
void testDefectsKerfTrimAndRemnants() {
    SolveRequest req;
    req.rollW = 24000; // 2400mm
    req.rollH = 12000; // 1200mm
    req.trimLeft = 100; req.trimRight = 100; req.trimTop = 100; req.trimBottom = 100;
    req.kerf = 30; req.pieceGap = 50;
    req.minReusableW = 2000; req.minReusableH = 2000;
    req.timeLimitMs = 1500;
    req.defects.push_back({1, 6000, 3000, 1500, 1500});

    ItemTypeSpec a{1, 5000, 3500, 4, true, 0, 24000};
    ItemTypeSpec b{2, 4000, 2500, 6, true, 0, 24000};
    req.itemTypes = {a, b};

    auto res = orthogonal::solve(req);
    assertOrthogonalValid(req, res, "defects-kerf");
    std::cout << "[PASS] defects-kerf-trim: placed=" << res.pieces.size()
              << "/10, cuts=" << res.cuts.size() << ", remnants=" << res.remnants.size() << std::endl;
    REQUIRE(res.pieces.size() >= 8);
    REQUIRE(!res.cuts.empty());
}

// 3) 200-piece rectangular plate performance & utilization
void testSynthetic200Orthogonal() {
    SolveRequest req;
    req.rollW = 30000;
    req.rollH = 15000;
    req.timeLimitMs = 1500;
    req.itemTypes = {
        {1, 4200, 2700, 30, true, 0, 30000},
        {2, 3100, 1900, 50, true, 0, 30000},
        {3, 2300, 1400, 60, true, 0, 30000},
        {4, 1700, 1100, 60, true, 0, 30000}
    };
    auto res = orthogonal::solve(req);
    assertOrthogonalValid(req, res, "synthetic200");
    int64_t area = 0;
    for (const auto& p : res.pieces) area += p.w * p.h;
    double util = static_cast<double>(area) / (30000.0 * 15000.0) * 100.0;
    std::cout << "[PASS] synthetic200-ortho: placed=" << res.pieces.size()
              << "/200, util=" << std::fixed << std::setprecision(2) << util
              << "%, elapsed=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(util >= 90.0);
}

// 4) Multi-bin orthogonal with remnant-first + tail merge
void testMultiBinOrthogonal() {
    MultiBinRequest req;
    req.timeLimitMs = 2000;
    req.strategy = "REMNANT_FIRST";
    req.nonGuillotine = true;

    BinSpec rem;
    rem.binId = "REM-1"; rem.width = 10000; rem.height = 10000; rem.maxCopies = 1; rem.unitCost = 30.0; rem.isRemnant = true;
    BinSpec stdBin;
    stdBin.binId = "STD-1"; stdBin.width = 20000; stdBin.height = 12000; stdBin.maxCopies = 3; stdBin.unitCost = 100.0; stdBin.isRemnant = false;
    req.bins = {rem, stdBin};
    req.itemTypes = {
        {1, 6000, 4000, 4, true, 0, 20000},
        {2, 2000, 2000, 1, false, 0, 20000},
        {3, 5000, 4000, 4, true, 0, 20000}
    };

    auto res = orthogonal::solveMultiBin(req);
    std::cout << "[PASS] multibin-ortho: placed=" << res.totalPlaced << "/" << res.totalRequested
              << ", binsUsed=" << res.binsUsed << ", util=" << std::fixed << std::setprecision(2)
              << res.overallUtilizationPct << "%, cost=" << res.totalCost << std::endl;
    REQUIRE(res.status == "FEASIBLE");
    REQUIRE(res.totalPlaced == res.totalRequested);
    REQUIRE(res.binsUsed <= 2);
}

// 5) NK-B4: duplicate typeId merging, zero-cost area guard in Phase 2, sequential copyIndex
void testNkB4MultiBinMergeAndDupTypeIds() {
    // 5a. Duplicate typeId demand conservation across items
    {
        MultiBinRequest req;
        req.timeLimitMs = 1500;
        req.strategy = "MIN_WASTE";
        req.nonGuillotine = true;
        BinSpec b;
        b.binId = "B1"; b.width = 4000; b.height = 4000; b.maxCopies = 5; b.unitCost = 10.0;
        req.bins = {b};
        req.itemTypes = {
            {7, 2000, 2000, 3, false, 0, 4000},
            {7, 2000, 2000, 2, false, 0, 4000} // duplicate typeId=7 -> total 5
        };
        auto res = orthogonal::solveMultiBin(req);
        REQUIRE(res.status == "FEASIBLE");
        REQUIRE(res.totalRequested == 5);
        REQUIRE(res.totalPlaced == 5);
        // Verify sequential copyIndex per binId
        for (size_t i = 0; i < res.allocations.size(); ++i) {
            REQUIRE(res.allocations[i].binId == "B1");
            REQUIRE(res.allocations[i].copyIndex == static_cast<int>(i + 1));
        }
    }

    // 5b. unitCost == 0.0 Phase 2 merge must not replace two smaller bins with a strictly larger-area bin
    {
        MultiBinRequest req;
        req.timeLimitMs = 1500;
        req.strategy = "MIN_WASTE";
        req.nonGuillotine = true;
        BinSpec smallBin;
        smallBin.binId = "S"; smallBin.width = 1000; smallBin.height = 1000; smallBin.maxCopies = 2; smallBin.unitCost = 0.0;
        BinSpec bigWastefulBin;
        bigWastefulBin.binId = "BIG"; bigWastefulBin.width = 2500; bigWastefulBin.height = 1000; bigWastefulBin.maxCopies = 1; bigWastefulBin.unitCost = 0.0;
        req.bins = {smallBin, bigWastefulBin};
        req.itemTypes = {
            {1, 1000, 1000, 2, false, 0, 2500}
        };
        auto res = orthogonal::solveMultiBin(req);
        REQUIRE(res.status == "FEASIBLE");
        REQUIRE(res.totalPlaced == 2);
        REQUIRE(res.binsUsed == 2);
        REQUIRE(res.allocations[0].binId == "S");
        REQUIRE(res.allocations[0].copyIndex == 1);
        REQUIRE(res.allocations[1].binId == "S");
        REQUIRE(res.allocations[1].copyIndex == 2);
    }
    std::cout << "[PASS] nk-b4-multibin-merge-and-dups" << std::endl;
}

// 6) NK-B5: empty X interval (minX >= maxX > 0), empty demand usable-area guard, and streamIncumbents
void testNkB5IntervalEmptyAndProgress() {
    // 6a. Tight empty interval minX = 100, maxX = 100 > 0 must not allow placement
    {
        SolveRequest req;
        req.rollW = 1000;
        req.rollH = 1000;
        req.timeLimitMs = 500;
        ItemTypeSpec it;
        it.typeId = 1; it.w = 100; it.h = 100; it.qty = 1; it.allowRotation = false;
        it.minX = 100; it.maxX = 100;
        req.itemTypes.push_back(it);
        auto res = orthogonal::solve(req);
        REQUIRE(res.status == "NO_SOLUTION");
        REQUIRE(res.pieces.empty());
    }

    // 6b. Empty demand returns FEASIBLE on positive usable plate, NO_SOLUTION on degenerate plate
    {
        SolveRequest req;
        req.rollW = 1000; req.rollH = 500; req.timeLimitMs = 300;
        auto okRes = orthogonal::solve(req);
        REQUIRE(okRes.status == "FEASIBLE");
        REQUIRE(okRes.pieces.empty());

        req.trimLeft = 600; req.trimRight = 400; // usableW == 0
        auto badRes = orthogonal::solve(req);
        REQUIRE(badRes.status == "NO_SOLUTION");
    }

    // 6c. IncumbentCallback receives progress event when streamIncumbents == true
    {
        SolveRequest req;
        req.rollW = 2000; req.rollH = 1000; req.timeLimitMs = 800;
        req.streamIncumbents = true;
        req.itemTypes.push_back({1, 500, 400, 6, true, 0, 2000});
        int events = 0;
        auto res = orthogonal::solve(req, [&](const IncumbentEvent& ev) {
            if (ev.placedCount > 0) ++events;
        });
        assertOrthogonalValid(req, res, "nk-b5-progress");
        REQUIRE(events >= 1);
    }
    std::cout << "[PASS] nk-b5-interval-empty-and-progress" << std::endl;
}

} // namespace

int main() {
    std::cout << "Starting orthogonal non-guillotine tests..." << std::endl;
    testPinwheelNonGuillotineVsGuillotine();
    testDefectsKerfTrimAndRemnants();
    testSynthetic200Orthogonal();
    testMultiBinOrthogonal();
    testNkB4MultiBinMergeAndDupTypeIds();
    testNkB5IntervalEmptyAndProgress();
    if (g_failures > 0) {
        std::cerr << "TOTAL FAILURES: " << g_failures << std::endl;
        return 1;
    }
    std::cout << "ALL ORTHOGONAL TESTS PASSED!" << std::endl;
    return 0;
}
