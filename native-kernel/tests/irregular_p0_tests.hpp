#pragma once

#include "cutkernel/cde_proxy.hpp"
#include "cutkernel/irregular_internal.hpp"
#include "cutkernel/irregular_solver.hpp"

#include <cmath>
#include <iostream>
#include <vector>

namespace cutkernel::irregular::p0_tests {

inline bool checkTest(bool cond, const char* name, const char* msg) {
    if (!cond) {
        std::cerr << "[FAIL] " << name << ": " << msg << "\n";
        return false;
    }
    return true;
}

inline IrregularItemType makeP0Item(int typeId, int qty, const std::vector<Point2D>& baseOuter,
                                    const std::vector<int>& angles, double matW) {
    constexpr double PI = 3.14159265358979323846;
    IrregularItemType it;
    it.typeId = typeId;
    it.qty = qty;
    it.minX = 0.0;
    it.maxX = matW;
    double area2 = 0.0;
    for (size_t i = 0; i < baseOuter.size(); ++i) {
        const auto& a = baseOuter[i];
        const auto& b = baseOuter[(i + 1) % baseOuter.size()];
        area2 += a.x * b.y - b.x * a.y;
    }
    it.netArea = std::abs(area2) * 0.5;
    for (int deg : angles) {
        double rad = static_cast<double>(deg) * PI / 180.0;
        double c = std::cos(rad), s = std::sin(rad);
        std::vector<Point2D> rot;
        rot.reserve(baseOuter.size());
        double minX = 1e18, minY = 1e18, maxX = -1e18, maxY = -1e18;
        for (const auto& p : baseOuter) {
            double rx = p.x * c - p.y * s;
            double ry = p.x * s + p.y * c;
            rot.push_back({rx, ry});
            minX = std::min(minX, rx); minY = std::min(minY, ry);
            maxX = std::max(maxX, rx); maxY = std::max(maxY, ry);
        }
        for (auto& p : rot) { p.x -= minX; p.y -= minY; }
        OrientationSpec os;
        os.angleDeg = deg;
        os.width = maxX - minX;
        os.height = maxY - minY;
        os.outer = std::move(rot);
        it.orientations.push_back(std::move(os));
    }
    return it;
}

// 1) jagua-rs CDE inscribed circles proxy: non-empty inscribed circles strictly inside polygon,
//    bounding circle disjoint fast-reject, and zero false positives on separated L-shapes.
inline bool testCdeInscribedCirclesProxy() {
    const char* name = "cde-inscribed-circles-proxy";
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.materialWidth = 1000.0;
    req.materialHeight = 1000.0;
    req.timeLimitMs = 1000;

    std::vector<Point2D> lOuter = {{0, 0}, {160, 0}, {160, 50}, {50, 50}, {50, 160}, {0, 160}};
    req.itemTypes.push_back(makeP0Item(1, 2, lOuter, {0, 180}, 1000.0));

    PreparedContext ctx = buildPreparedContext(req);
    if (!checkTest(!ctx.itemTypes.empty() && ctx.itemTypes[0].orientations.size() == 2, name, "prepared orientations"))
        return false;

    const auto& ori0 = ctx.itemTypes[0].orientations[0];
    const auto& ori180 = ctx.itemTypes[0].orientations[1];
    if (!checkTest(ori0.cdeProxy.boundR > 8000.0, name, "bounding circle radius positive")) return false;
    if (!checkTest(ori0.cdeProxy.inscribedCount >= 2, name, "L-shape has >= 2 inscribed circles")) return false;

    if (!checkTest(cdeBoundingDisjoint(ori0.cdeProxy, 0, 0, ori0.cdeProxy, 40000, 0),
                   name, "far pieces must be bounding-disjoint")) return false;

    double ovSame = cdeInscribedOverlap(ori0.cdeProxy, 0, 0, ori0.cdeProxy, 0, 0);
    if (!checkTest(ovSame > 0.0, name, "coincident pieces must have positive inscribed overlap")) return false;

    double ovInterlock = cdeInscribedOverlap(ori0.cdeProxy, 0, 0, ori180.cdeProxy, 6000, 6000);
    if (!checkTest(ovInterlock <= 0.0, name, "non-overlapping interlocked L-shapes must have 0 inscribed overlap"))
        return false;

    std::cout << "[PASS] " << name << " (circles=" << ori0.cdeProxy.inscribedCount
              << ", boundR=" << ori0.cdeProxy.boundR << ")\n";
    return true;
}

// 2) Sparrow Exploration->Compression strip optimization produces valid compact layout.
inline bool testSparrowExploreCompressStrip() {
    const char* name = "sparrow-explore-compress-strip";
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.materialWidth = 600.0;
    req.materialHeight = 2000.0;
    req.timeLimitMs = 1500;
    req.threads = 2;

    std::vector<Point2D> trap = {{0, 0}, {180, 0}, {140, 90}, {20, 90}};
    req.itemTypes.push_back(makeP0Item(10, 10, trap, {0, 90, 180, 270}, 600.0));

    PreparedContext ctx = buildPreparedContext(req);
    NfpCache nfp(ctx);
    nfp.prewarmAll(false, 2);

    std::mt19937_64 rng(12345ULL);
    auto order = buildStrategyOrder(ctx, 0, rng);
    auto seedSol = constructNfpPartial(ctx, nfp, {}, order, PlacementMode::BOTTOM_LEFT, true, true,
                                       std::chrono::steady_clock::now() + std::chrono::milliseconds(400), 0);
    if (!checkTest(seedSol.complete && validateSolutionExact(ctx, seedSol.placements), name, "seed solution valid"))
        return false;

    int64_t beforeLen = seedSol.usedLength64;
    sparrowOptimizeStrip(ctx, nfp, seedSol,
                         std::chrono::steady_clock::now() + std::chrono::milliseconds(700),
                         20261204ULL, nullptr, nullptr);
    if (!checkTest(seedSol.complete && validateSolutionExact(ctx, seedSol.placements), name, "sparrow output valid"))
        return false;
    if (!checkTest(seedSol.usedLength64 <= beforeLen, name, "sparrow length non-worsening")) return false;

    std::cout << "[PASS] " << name << " (before=" << toMm(beforeLen)
              << "mm, after=" << toMm(seedSol.usedLength64) << "mm)\n";
    return true;
}

// 3) Dense/free rotation (36 angles at 10-degree step) activates denseAngleMode, avoids NFP explosion,
//    and solves completely within budget with exact geometric validity.
inline bool testDenseAngleFreeRotation36() {
    const char* name = "dense-angle-free-rotation-36";
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.materialWidth = 800.0;
    req.materialHeight = 2500.0;
    req.timeLimitMs = 2000;
    req.threads = 2;

    std::vector<int> angles36;
    for (int a = 0; a < 360; a += 10) angles36.push_back(a);

    std::vector<Point2D> tri = {{0, 0}, {220, 0}, {70, 130}};
    std::vector<Point2D> lPart = {{0, 0}, {180, 0}, {180, 60}, {60, 60}, {60, 150}, {0, 150}};
    req.itemTypes.push_back(makeP0Item(1, 8, tri, angles36, 800.0));
    req.itemTypes.push_back(makeP0Item(2, 6, lPart, angles36, 800.0));

    PreparedContext ctx = buildPreparedContext(req);
    if (!checkTest(ctx.denseAngleMode, name, "36 angles per type must enable denseAngleMode")) return false;

    auto res = solve(req);
    if (!checkTest(res.status == "FEASIBLE", name, "dense angle solve feasible")) return false;
    if (!checkTest(res.placements.size() == 14, name, "all 14 parts placed")) return false;
    if (!checkTest(res.elapsedMs < 3500, name, "fast solve without NFP explosion")) return false;

    std::cout << "[PASS] " << name << " (placed=" << res.placements.size()
              << "/14, usedLen=" << res.usedLengthMm << "mm, elapsed=" << res.elapsedMs << "ms)\n";
    return true;
}

} // namespace cutkernel::irregular::p0_tests
