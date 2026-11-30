#include "cutkernel/irregular_solver.hpp"
#include "cutkernel/irregular_internal.hpp"
#include "clipper2/clipper.h"

#include <cassert>
#include <cmath>
#include <iomanip>
#include <iostream>
#include <string>
#include <vector>

using namespace cutkernel::irregular;

static int g_failures = 0;
#define REQUIRE(cond) do { \
    if (!(cond)) { \
        std::cerr << "REQUIRE FAILED at line " << __LINE__ << ": " << #cond << std::endl; \
        ++g_failures; \
    } \
} while (0)

namespace {

std::vector<Point2D> rectPts(double x, double y, double w, double h) {
    return {{x, y}, {x + w, y}, {x + w, y + h}, {x, y + h}};
}

std::vector<Point2D> rotatePtsZeroOrigin(const std::vector<Point2D>& pts, int angleDeg,
                                         double* outW = nullptr, double* outH = nullptr) {
    double rad = angleDeg * 3.14159265358979323846 / 180.0;
    double c = std::cos(rad), s = std::sin(rad);
    if (angleDeg % 90 == 0) {
        int a = ((angleDeg % 360) + 360) % 360;
        if (a == 0) { c = 1; s = 0; }
        else if (a == 90) { c = 0; s = 1; }
        else if (a == 180) { c = -1; s = 0; }
        else if (a == 270) { c = 0; s = -1; }
    }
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

Point2D rotateAnchor(const std::vector<Point2D>& baseOuter, Point2D anchor, int angleDeg) {
    double rad = angleDeg * 3.14159265358979323846 / 180.0;
    double c = std::cos(rad), s = std::sin(rad);
    if (angleDeg % 90 == 0) {
        int a = ((angleDeg % 360) + 360) % 360;
        if (a == 0) { c = 1; s = 0; }
        else if (a == 90) { c = 0; s = 1; }
        else if (a == 180) { c = -1; s = 0; }
        else if (a == 270) { c = 0; s = -1; }
    }
    double minX = 1e18, minY = 1e18;
    for (const auto& p : baseOuter) {
        double rx = p.x * c - p.y * s;
        double ry = p.x * s + p.y * c;
        minX = std::min(minX, rx); minY = std::min(minY, ry);
    }
    return {anchor.x * c - anchor.y * s - minX, anchor.x * s + anchor.y * c - minY};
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
                           const std::vector<std::vector<Point2D>>& holes,
                           const std::vector<int>& angles,
                           double matW, Point2D baseAnchor = {0, 0}) {
    IrregularItemType it;
    it.typeId = typeId;
    it.qty = qty;
    it.minX = 0.0;
    it.maxX = matW;
    double area = polyArea(outer);
    for (const auto& h : holes) area -= polyArea(h);
    it.netArea = area;

    for (int ang : angles) {
        OrientationSpec ori;
        ori.angleDeg = ang;
        ori.outer = rotatePtsZeroOrigin(outer, ang, &ori.width, &ori.height);
        for (const auto& h : holes) {
            // Rotate hole using same frame shift as outer
            double rad = ang * 3.14159265358979323846 / 180.0;
            double c = std::cos(rad), s = std::sin(rad);
            int a = ((ang % 360) + 360) % 360;
            if (a == 0) { c = 1; s = 0; }
            else if (a == 90) { c = 0; s = 1; }
            else if (a == 180) { c = -1; s = 0; }
            else if (a == 270) { c = 0; s = -1; }
            double minX = 1e18, minY = 1e18;
            for (const auto& p : outer) {
                minX = std::min(minX, p.x * c - p.y * s);
                minY = std::min(minY, p.x * s + p.y * c);
            }
            std::vector<Point2D> rh;
            for (const auto& hp : h) {
                rh.push_back({hp.x * c - hp.y * s - minX, hp.x * s + hp.y * c - minY});
            }
            ori.holes.push_back(std::move(rh));
        }
        auto ra = rotateAnchor(outer, baseAnchor, ang);
        ori.anchorX = ra.x;
        ori.anchorY = ra.y;
        it.orientations.push_back(std::move(ori));
    }
    return it;
}

void assertStrictValid(const IrregularRequest& req, const IrregularResponse& res, const std::string& label) {
    if (res.status != "FEASIBLE") {
        std::cerr << "[" << label << "] FAILED: status=" << res.status << " msg=" << res.message << "\n";
        std::abort();
    }
    PreparedContext ctx = buildPreparedContext(req);
    std::vector<PlacementState> states;
    states.reserve(res.placements.size());
    for (size_t i = 0; i < res.placements.size(); ++i) {
        const auto& p = res.placements[i];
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
        assert(tIdx >= 0 && oIdx >= 0);
        PlacementState ps;
        ps.instId = static_cast<int>(i);
        ps.typeIdx = tIdx;
        ps.oriIdx = oIdx;
        ps.x64 = toI64(p.x);
        ps.y64 = toI64(p.y);
        states.push_back(ps);
    }
    std::string err;
    if (!validateSolutionExact(ctx, states, &err)) {
        std::cerr << "[" << label << "] STRICT VALIDATION FAILED: " << err << "\n";
        std::abort();
    }
}

void testContour14() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 5000;
    req.materialWidth = 1600;
    req.materialHeight = 1600;
    req.materialOuter = {{0,0},{1600,0},{1600,900},{1000,900},{1000,1600},{0,1600}};
    req.exclusions.push_back({1, rectPts(300, 300, 120, 120)});

    auto lPts = std::vector<Point2D>{{0,0},{500,0},{500,200},{200,200},{200,500},{0,500}};
    auto triPts = std::vector<Point2D>{{0,0},{400,0},{0,400}};
    req.itemTypes.push_back(makeItem(1, 8, lPts, {}, {0,90,180,270}, 1600));
    req.itemTypes.push_back(makeItem(2, 6, triPts, {}, {0,90,180,270}, 1600));

    auto res = solve(req);
    assertStrictValid(req, res, "contour14");
    double matArea = polyArea(req.materialOuter);
    double placedArea = 0.0;
    int cntL = 0, cntT = 0;
    for (const auto& p : res.placements) {
        placedArea += (p.typeId == 1 ? 160000.0 : 80000.0);
        if (p.typeId == 1) ++cntL; else ++cntT;
    }
    double util = placedArea / matArea * 100.0;
    std::cout << "[contour14] placed=" << res.placements.size() << "/14 (L=" << cntL << ",T=" << cntT
              << ") util=" << std::fixed << std::setprecision(2)
              << util << "% len=" << res.usedLengthMm << "mm explored=" << res.exploredStates
              << " time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(res.placements.size() == 14);
    REQUIRE(util >= 82.20);
    REQUIRE(res.usedLengthMm <= 1500.0 + 1e-3);
}

void testContour200() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 10000;
    req.materialWidth = 3000;
    req.materialHeight = 4000;
    req.exclusions.push_back({1, rectPts(300, 300, 120, 120)});

    auto lPts = std::vector<Point2D>{{0,0},{500,0},{500,200},{200,200},{200,500},{0,500}};
    auto triPts = std::vector<Point2D>{{0,0},{400,0},{0,400}};
    req.itemTypes.push_back(makeItem(1, 100, lPts, {}, {0,90,180,270}, 3000));
    req.itemTypes.push_back(makeItem(2, 100, triPts, {}, {0,90,180,270}, 3000));

    auto res = solve(req);
    assertStrictValid(req, res, "contour200");
    double matArea = 3000.0 * 4000.0;
    double placedArea = 0.0;
    int cntL = 0, cntT = 0;
    for (const auto& p : res.placements) {
        placedArea += (p.typeId == 1 ? 160000.0 : 80000.0);
        if (p.typeId == 1) ++cntL; else ++cntT;
    }
    double util = placedArea / matArea * 100.0;
    std::cout << "[contour200] placed=" << res.placements.size() << "/200 (L=" << cntL << ",T=" << cntT
              << ") util=" << std::fixed << std::setprecision(2)
              << util << "% len=" << res.usedLengthMm << "mm explored=" << res.exploredStates
              << " time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(util >= 94.00);
}

void testContourHoles16() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 6000;
    req.materialWidth = 2200;
    req.materialHeight = 2400;
    // Exclusion (950,1050,160,140) clearance 20 -> (930,1030,200,180)
    req.exclusions.push_back({1, rectPts(930, 1030, 200, 180)});

    req.itemTypes.push_back(makeItem(1, 6,
        {{0,0},{600,0},{600,260},{320,260},{320,560},{0,560}},
        {{{60,60},{240,60},{240,200},{60,200}}, {{360,60},{540,60},{540,200},{360,200}}},
        {0,90,180,270}, 2200));
    req.itemTypes.push_back(makeItem(2, 6,
        {{110,0},{330,0},{440,200},{330,400},{110,400},{0,200}},
        {{{160,120},{280,120},{280,280},{160,280}}},
        {0,90,180,270}, 2200));
    req.itemTypes.push_back(makeItem(3, 4,
        {{60,0},{420,0},{480,320},{0,320}},
        {{{140,80},{340,80},{360,240},{120,240}}},
        {0,90,180,270}, 2200));

    auto res = solve(req);
    assertStrictValid(req, res, "contour-holes-16");
    std::cout << "[contour-holes-16] placed=" << res.placements.size() << "/16 len=" << res.usedLengthMm
              << "mm time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(res.placements.size() == 16);
    REQUIRE(res.usedLengthMm <= 1700.0 + 1e-3);
}

void testContourMixed40() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 6000;
    req.materialWidth = 2000;
    req.materialHeight = 3200;
    req.exclusions.push_back({1, rectPts(500, 700, 160, 140)});
    req.exclusions.push_back({2, rectPts(1300, 1400, 140, 180)});

    auto lPts = std::vector<Point2D>{{0,0},{420,0},{420,160},{160,160},{160,420},{0,420}};
    auto tPts = std::vector<Point2D>{{0,0},{420,0},{420,150},{280,150},{280,380},{140,380},{140,150},{0,150}};
    auto triPts = std::vector<Point2D>{{0,0},{360,0},{0,360}};
    auto rectP = rectPts(0, 0, 320, 180);

    req.itemTypes.push_back(makeItem(1, 10, lPts, {}, {0,90,180,270}, 2000));
    req.itemTypes.push_back(makeItem(2, 10, tPts, {}, {0,90,180,270}, 2000));
    req.itemTypes.push_back(makeItem(3, 10, triPts, {}, {0,90,180,270}, 2000));
    req.itemTypes.push_back(makeItem(4, 10, rectP, {}, {0,90}, 2000));

    auto res = solve(req);
    assertStrictValid(req, res, "contour-mixed-40");
    std::cout << "[contour-mixed-40] placed=" << res.placements.size() << "/40 len=" << res.usedLengthMm
              << "mm time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(res.placements.size() == 40);
    REQUIRE(res.usedLengthMm <= 2600.0 + 1e-3);
}

void testGarmentStrip24() {
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.timeLimitMs = 6000;
    req.materialWidth = 1500;
    req.materialHeight = 4200;

    // 10-vertex garment panels (24 pcs total, net area = 3,213,648 mm2 -> 82.82% at 2587mm)
    std::vector<Point2D> bodice = {
        {0,512},{26,340},{48,190},{84,0},{176,32},{268,0},{304,190},{326,340},{352,512},{176,506}
    };
    std::vector<Point2D> sleeve10 = {
        {0,120},{28,55},{86,12},{148,0},{210,12},{268,55},{296,120},{258,496},{148,512},{38,496}
    };
    std::vector<Point2D> skirt10 = {
        {80,0},{180,14},{280,0},{306,160},{334,340},{360,504},{180,512},{0,504},{26,340},{54,160}
    };

    req.itemTypes.push_back(makeItem(1, 8, bodice, {}, {0, 180}, 1500));
    req.itemTypes.push_back(makeItem(2, 8, sleeve10, {}, {0, 180}, 1500));
    req.itemTypes.push_back(makeItem(3, 8, skirt10, {}, {0, 180}, 1500));

    auto res = solve(req);
    assertStrictValid(req, res, "garment-strip-24");
    double totalArea = 8 * (polyArea(bodice) + polyArea(sleeve10) + polyArea(skirt10));
    double markerUtil = totalArea / (1500.0 * res.usedLengthMm) * 100.0;
    std::cout << "[garment-strip-24] placed=" << res.placements.size() << "/24 util=" << std::fixed << std::setprecision(2)
              << markerUtil << "% len=" << res.usedLengthMm << "mm time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(res.placements.size() == 24);
    REQUIRE(markerUtil >= 82.32);
    REQUIRE(res.usedLengthMm <= 2587.0 + 1e-3);
}

void testDirtyDxf() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 3000;
    req.materialWidth = 1800;
    req.materialHeight = 2400;

    // Generate 256-vertex polygon with collinear points, sawtooth edges and micro self-intersection spikes
    std::vector<Point2D> dirty;
    for (int i = 0; i < 64; ++i) {
        double x = i * (400.0 / 64.0);
        double y = (i % 4 == 2) ? 3.5 : 0.0;
        if (i == 20) {
            // Micro self-intersecting loop
            dirty.push_back({x, -2.0});
            dirty.push_back({x - 3.0, 4.0});
            dirty.push_back({x + 2.0, 2.0});
        } else {
            dirty.push_back({x, y});
        }
    }
    for (int i = 0; i < 64; ++i) {
        double y = i * (360.0 / 64.0);
        double x = 400.0 + ((i % 3 == 1) ? 2.5 : 0.0);
        dirty.push_back({x, y});
    }
    for (int i = 63; i >= 0; --i) {
        double x = i * (400.0 / 64.0);
        double y = 360.0 + ((i % 4 == 1) ? -2.0 : 0.0);
        dirty.push_back({x, y});
    }
    for (int i = 63; i >= 0; --i) {
        double y = i * (360.0 / 64.0);
        dirty.push_back({0.0, y});
    }
    // Shift to zero origin
    double minX = 1e18, minY = 1e18;
    for (const auto& p : dirty) { minX = std::min(minX, p.x); minY = std::min(minY, p.y); }
    for (auto& p : dirty) { p.x -= minX; p.y -= minY; }

    req.itemTypes.push_back(makeItem(1, 12, dirty, {}, {0, 90, 180, 270}, 1800));
    auto res = solve(req);
    assertStrictValid(req, res, "contour-dirty-dxf");
    std::cout << "[contour-dirty-dxf] placed=" << res.placements.size() << "/12 sanitized="
              << res.sanitizedPartsCount << " len=" << res.usedLengthMm << "mm time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(res.placements.size() == 12);
    REQUIRE(res.sanitizedPartsCount > 0);
}

void testConstraintsAndHoleNesting() {
    // 1. Nest small piece inside large piece's hole
    {
        IrregularRequest req;
        req.mode = "STRIP_COMPACT";
        req.timeLimitMs = 3000;
        req.materialWidth = 600;
        req.materialHeight = 1000;
        req.itemTypes.push_back(makeItem(1, 1,
            rectPts(0, 0, 500, 500), {{{100, 100}, {400, 100}, {400, 400}, {100, 400}}}, {0}, 600));
        req.itemTypes.push_back(makeItem(2, 1,
            rectPts(0, 0, 200, 200), {}, {0}, 600));
        auto res = solve(req);
        assertStrictValid(req, res, "hole-nesting");
        std::cout << "[hole-nesting] placed=" << res.placements.size() << "/2 len=" << res.usedLengthMm << "mm" << std::endl;
        REQUIRE(res.placements.size() == 2);
        REQUIRE(res.usedLengthMm <= 505.0);
    }

    // 2. pieceGap + kerf + selvedge + biaxial pattern repeat
    {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 3000;
        req.materialWidth = 1400;
        req.materialHeight = 1600;
        req.pieceGap = 4.0;
        req.kerf = 6.0; // effectiveGap = 6.0
        req.exclusions.push_back({1, rectPts(200, 200, 150, 150)}); // hard
        req.exclusions.push_back({2, rectPts(700, 300, 120, 120)}); // soft

        auto it = makeItem(1, 4, {{0,0},{300,0},{300,260},{150,260},{150,140},{0,140}},
                           {}, {0, 90, 180, 270}, 1400, {40, 30});
        it.minX = 100.0;
        it.maxX = 1300.0;
        it.useExplicitHardDefects = true;
        it.hardDefectIds = {1};
        it.patternMatchX = true;
        it.patternMatchY = true;
        it.patternPeriodX = 150.0;
        it.patternPeriodY = 200.0;
        it.patternPhaseX = 25.0;
        it.patternPhaseY = 40.0;
        it.patternTolerance = 1.0;
        req.itemTypes.push_back(std::move(it));

        auto res = solve(req);
        assertStrictValid(req, res, "constraints-gap-pattern");
        std::cout << "[constraints-gap-pattern] placed=" << res.placements.size() << "/4 len="
                  << res.usedLengthMm << "mm" << std::endl;
        REQUIRE(res.placements.size() == 4);
    }
}

void testNativePrimitivesAndStagnation() {
    // 1. Four-side trim + commonEdgeBonus
    {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 2000;
        req.materialWidth = 1200;
        req.materialHeight = 1200;
        req.trimLeft = 40;
        req.trimRight = 50;
        req.trimTop = 30;
        req.trimBottom = 60;
        req.kerf = 3.0;
        req.pieceGap = 2.0;
        req.commonEdgeBonus = 3.0;
        req.itemTypes.push_back(makeItem(1, 4, rectPts(0, 0, 450, 450), {}, {0, 90}, 1200));
        auto res = solve(req);
        assertStrictValid(req, res, "irregular-four-side-trim");
        REQUIRE(res.placements.size() == 4);
        for (const auto& p : res.placements) {
            REQUIRE(p.x >= 40.0 - 1e-2 && p.x + 450.0 <= 1150.0 + 1e-2);
            REQUIRE(p.y >= 30.0 - 1e-2 && p.y + 450.0 <= 1140.0 + 1e-2);
        }
        std::cout << "[irregular-four-side-trim] placed=" << res.placements.size() << "/4 len="
                  << res.usedLengthMm << "mm" << std::endl;
    }

    // 2. Orientation group consistency
    {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 2500;
        req.materialWidth = 1600;
        req.materialHeight = 1600;
        auto it1 = makeItem(1, 4, {{0,0},{380,0},{340,260},{40,260}}, {}, {0, 90, 180, 270}, 1600);
        it1.orientationGroupId = "G_VELVET";
        auto it2 = makeItem(2, 4, {{0,0},{320,0},{320,140},{140,140},{140,320},{0,320}}, {}, {0, 90, 180, 270}, 1600);
        it2.orientationGroupId = "G_VELVET";
        req.itemTypes.push_back(std::move(it1));
        req.itemTypes.push_back(std::move(it2));
        auto res = solve(req);
        assertStrictValid(req, res, "irregular-orientation-group");
        REQUIRE(res.placements.size() == 8);
        int deg0 = res.placements[0].angleDeg;
        for (const auto& p : res.placements) REQUIRE(p.angleDeg == deg0);
        std::cout << "[irregular-orientation-group] placed=" << res.placements.size() << "/8 deg=" << deg0 << std::endl;
    }

    // 3. Kit group balanced output on capacity-constrained sheet
    {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 2000;
        req.materialWidth = 900;
        req.materialHeight = 900;
        auto it1 = makeItem(1, 4, rectPts(0, 0, 400, 400), {}, {0}, 900);
        it1.kitGroupId = "PAIR_A";
        it1.kitRatio = 1;
        auto it2 = makeItem(2, 4, rectPts(0, 0, 400, 400), {}, {0}, 900);
        it2.kitGroupId = "PAIR_A";
        it2.kitRatio = 1;
        req.itemTypes.push_back(std::move(it1));
        req.itemTypes.push_back(std::move(it2));
        auto res = solve(req);
        assertStrictValid(req, res, "irregular-kit-balance");
        int c1 = 0, c2 = 0;
        for (const auto& p : res.placements) { if (p.typeId == 1) ++c1; else if (p.typeId == 2) ++c2; }
        REQUIRE(c1 == 2 && c2 == 2);
        std::cout << "[irregular-kit-balance] c1=" << c1 << " c2=" << c2 << std::endl;
    }

    // 4. Stagnation early stop + streamIncumbents callback
    {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 5000;
        req.stagnationMs = 180;
        req.streamIncumbents = true;
        req.materialWidth = 1400;
        req.materialHeight = 1400;
        req.itemTypes.push_back(makeItem(1, 4, rectPts(0, 0, 450, 450), {}, {0, 90}, 1400));
        int events = 0;
        auto res = solve(req, [&](const cutkernel::IncumbentEvent& ev) {
            if (ev.placedCount > 0) ++events;
        });
        assertStrictValid(req, res, "irregular-stagnation");
        REQUIRE(res.placements.size() == 4);
        REQUIRE(res.elapsedMs < 2500);
        REQUIRE(events >= 1);
        std::cout << "[irregular-stagnation] elapsed=" << res.elapsedMs << "ms incumbents=" << events << std::endl;
    }
}

void testLaserLeadinAndThermal() {
    auto buildLaserReq = [](double spreadR, double weight) {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 2500;
        req.materialWidth = 1400;
        req.materialHeight = 1400;
        req.trimLeft = 15; req.trimRight = 15; req.trimTop = 15; req.trimBottom = 15;
        req.pieceGap = 4.0;
        req.kerf = 2.0;
        req.leadInMm = 8.0;
        req.thermalSpreadRadiusMm = spreadR;
        req.thermalPenaltyWeight = weight;
        req.microJointMinEdgeMm = 40.0;
        auto smallL = std::vector<Point2D>{{0,0},{110,0},{110,45},{45,45},{45,110},{0,110}};
        auto smallTri = std::vector<Point2D>{{0,0},{120,0},{0,95}};
        req.itemTypes.push_back(makeItem(1, 6, smallL, {}, {0,90,180,270}, 1400));
        req.itemTypes.push_back(makeItem(2, 6, smallTri, {}, {0,90,180,270}, 1400));
        return req;
    };

    auto baseReq = buildLaserReq(0.0, 0.0);
    auto baseRes = solve(baseReq);
    assertStrictValid(baseReq, baseRes, "laser-base");

    auto laserReq = buildLaserReq(200.0, 2.0);
    auto laserRes = solve(laserReq);
    assertStrictValid(laserReq, laserRes, "laser-leadin-and-thermal");

    // Measure baseline hotspots under the same 200mm radius for fair comparison
    PreparedContext lCtx = buildPreparedContext(laserReq);
    LaserModel lModel = buildLaserModel(lCtx);
    std::vector<PlacementState> baseStates;
    for (size_t i = 0; i < baseRes.placements.size(); ++i) {
        const auto& p = baseRes.placements[i];
        int ti = (p.typeId == 1) ? 0 : 1, oi = 0;
        for (size_t k = 0; k < lCtx.itemTypes[ti].orientations.size(); ++k) {
            if (lCtx.itemTypes[ti].orientations[k].angleDeg == p.angleDeg) { oi = static_cast<int>(k); break; }
        }
        PlacementState ps{static_cast<int>(i), ti, oi, toI64(p.x), toI64(p.y), {}, {}};
        updatePlacementBox(lCtx, ps);
        baseStates.push_back(ps);
    }
    int baseHotspots = evaluateLaserSolution(lCtx, lModel, baseStates).thermalHotspotCount;

    std::cout << "[laser-leadin-and-thermal] placed=" << laserRes.placements.size() << "/12"
              << " leadValid=" << laserRes.leadInValidCount
              << " leadBlocked=" << laserRes.leadInBlockedCount
              << " hotspots=" << laserRes.thermalHotspotCount
              << " (baseline=" << baseHotspots << ") time=" << laserRes.elapsedMs << "ms" << std::endl;
    REQUIRE(laserRes.placements.size() == 12);
    REQUIRE(laserRes.leadInValidCount > 0);
    REQUIRE(laserRes.thermalHotspotCount < baseHotspots);
}

void testGarment120Strip() {
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.timeLimitMs = 3500;
    req.materialWidth = 1500;
    req.materialHeight = 16000;

    std::vector<Point2D> bodice = {{0,512},{26,340},{48,190},{84,0},{176,32},{268,0},{304,190},{326,340},{352,512},{176,506}};
    std::vector<Point2D> sleeve = {{0,120},{28,55},{86,12},{148,0},{210,12},{268,55},{296,120},{258,496},{148,512},{38,496}};
    std::vector<Point2D> skirt  = {{80,0},{180,14},{280,0},{306,160},{334,340},{360,504},{180,512},{0,504},{26,340},{54,160}};
    std::vector<Point2D> cuff   = {{0,0},{260,0},{240,150},{130,170},{20,150}};

    req.itemTypes.push_back(makeItem(1, 30, bodice, {}, {0, 180}, 1500));
    req.itemTypes.push_back(makeItem(2, 30, sleeve, {}, {0, 180}, 1500));
    req.itemTypes.push_back(makeItem(3, 30, skirt,  {}, {0, 180}, 1500));
    req.itemTypes.push_back(makeItem(4, 30, cuff,   {}, {0, 90, 180, 270}, 1500));

    auto res = solve(req);
    assertStrictValid(req, res, "garment-120-strip");
    double totalArea = 30.0 * (polyArea(bodice) + polyArea(sleeve) + polyArea(skirt) + polyArea(cuff));
    double markerUtil = totalArea / (1500.0 * res.usedLengthMm) * 100.0;
    std::cout << "[garment-120-strip] placed=" << res.placements.size() << "/120"
              << " util=" << std::fixed << std::setprecision(2) << markerUtil << "%"
              << " len=" << res.usedLengthMm << "mm explored=" << res.exploredStates
              << " time=" << res.elapsedMs << "ms" << std::endl;
    REQUIRE(res.placements.size() == 120);
    REQUIRE(res.exploredStates >= 1);
    REQUIRE(markerUtil >= 75.0);
}

void testGarment16Rot180Monotonicity() {
    std::vector<Point2D> front120 = {{0,512},{28,330},{56,170},{96,0},{182,36},{268,0},{308,170},{336,330},{364,512},{182,492}};
    std::vector<Point2D> back120  = {{0,496},{22,320},{46,160},{82,0},{170,22},{258,0},{294,160},{318,320},{340,496},{170,484}};
    std::vector<Point2D> slvL120  = {{0,130},{34,54},{94,10},{152,0},{210,12},{266,58},{296,130},{254,480},{152,496},{48,480}};
    std::vector<Point2D> slvR120  = {{0,130},{30,58},{86,12},{144,0},{202,10},{262,54},{296,130},{248,480},{144,496},{42,480}};
    std::vector<Point2D> front140 = {{0,564},{30,362},{62,188},{106,0},{200,40},{294,0},{338,188},{370,362},{400,564},{200,542}};
    std::vector<Point2D> back140  = {{0,546},{24,352},{50,176},{90,0},{186,24},{282,0},{322,176},{348,352},{372,546},{186,532}};
    std::vector<Point2D> slvL140  = {{0,142},{38,60},{102,12},{166,0},{230,14},{292,64},{324,142},{278,528},{166,544},{52,528}};
    std::vector<Point2D> slvR140  = {{0,142},{32,64},{94,14},{158,0},{222,12},{286,60},{324,142},{272,528},{158,544},{46,528}};

    const std::vector<std::vector<Point2D>> polys = {
        front120, back120, slvL120, slvR120, front140, back140, slvL140, slvR140
    };
    double totalArea = 0.0;
    for (const auto& p : polys) totalArea += 2.0 * polyArea(p);

    auto runCase = [&](const std::vector<int>& angles, const char* tag) {
        IrregularRequest req;
        req.mode = "STRIP_COMPACT";
        req.timeLimitMs = 6000;
        req.stagnationMs = 1800;
        req.materialWidth = 1780;
        req.materialHeight = 5000;
        req.pieceGap = 0.0;
        for (int i = 0; i < 8; ++i) {
            req.itemTypes.push_back(makeItem(i + 1, 2, polys[i], {}, angles, 1780));
        }
        auto res = solve(req);
        assertStrictValid(req, res, tag);
        REQUIRE(res.placements.size() == 16);
        return res;
    };

    auto fixedRes = runCase({0}, "garment-16-fixed0");
    auto rot180Res = runCase({0, 180}, "garment-16-rot0180");

    double fixedUtil = totalArea / (1780.0 * fixedRes.usedLengthMm) * 100.0;
    double rotUtil = totalArea / (1780.0 * rot180Res.usedLengthMm) * 100.0;
    std::cout << "[garment-16-rot180-mono] fixed0 len=" << std::fixed << std::setprecision(1) << fixedRes.usedLengthMm
              << "mm (" << std::setprecision(2) << fixedUtil << "%) time=" << fixedRes.elapsedMs << "ms"
              << " | rot0180 len=" << std::setprecision(1) << rot180Res.usedLengthMm
              << "mm (" << std::setprecision(2) << rotUtil << "%) time=" << rot180Res.elapsedMs << "ms" << std::endl;
    REQUIRE(rot180Res.usedLengthMm <= fixedRes.usedLengthMm + 0.5);
}

} // namespace

int main() {
    std::cout << "Starting irregular tests..." << std::endl;
    testContour14();
    testContour200();
    testContourHoles16();
    testContourMixed40();
    testGarmentStrip24();
    testDirtyDxf();
    testConstraintsAndHoleNesting();
    testNativePrimitivesAndStagnation();
    testLaserLeadinAndThermal();
    testGarment120Strip();
    testGarment16Rot180Monotonicity();
    if (g_failures > 0) {
        std::cerr << "TOTAL FAILURES: " << g_failures << std::endl;
        return 1;
    }
    std::cout << "ALL IRREGULAR TESTS PASSED!" << std::endl;
    return 0;
}
