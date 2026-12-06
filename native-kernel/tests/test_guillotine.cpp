#include "cutkernel/guillotine_solver.hpp"
#include "cutkernel/guillotine_internal.hpp"
#include "cutkernel/daemon_loop.hpp"
#include "cutkernel/solve_progress.hpp"

#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <iomanip>
#include <iostream>
#include <map>
#include <set>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unordered_set>
#include <vector>

using namespace cutkernel;

namespace {

int64_t modPos(int64_t a, int64_t m) {
    int64_t r = a % m;
    return r < 0 ? r + m : r;
}

int64_t axisError(int64_t coord, int64_t anchor, int64_t phase, int64_t repeat) {
    int64_t rem = modPos(coord + anchor - phase, repeat);
    return std::min(rem, repeat - rem);
}

bool rectOverlap(int64_t x1, int64_t y1, int64_t w1, int64_t h1,
                 int64_t x2, int64_t y2, int64_t w2, int64_t h2) {
    return (x1 + w1 > x2) && (x2 + w2 > x1) && (y1 + h1 > y2) && (y2 + h2 > y1);
}

bool violatesSpacing(const PlacedPieceOut& a, const PlacedPieceOut& b, int64_t minSep) {
    return (a.x + a.w + minSep > b.x) && (b.x + b.w + minSep > a.x)
        && (a.y + a.h + minSep > b.y) && (b.y + b.h + minSep > a.y);
}

void assertValidSolution(const SolveRequest& req, const SolveResponse& res, const std::string& label) {
    if (res.status != "FEASIBLE") {
        throw std::runtime_error(label + ": expected FEASIBLE, got " + res.status + " (" + res.message + ")");
    }
    std::map<int, const ItemTypeSpec*> itemMap;
    for (const auto& it : req.itemTypes) {
        itemMap[it.typeId] = &it;
    }

    std::map<int, int> counts;
    int64_t minSep = std::max(std::max<int64_t>(0, req.kerf), std::max<int64_t>(0, req.pieceGap));
    double halfKerf = std::max<int64_t>(0, req.kerf) * 0.5;

    for (size_t i = 0; i < res.pieces.size(); ++i) {
        const auto& p = res.pieces[i];
        auto mapIt = itemMap.find(p.typeId);
        if (mapIt == itemMap.end()) {
            throw std::runtime_error(label + ": unknown typeId " + std::to_string(p.typeId));
        }
        const auto& spec = *mapIt->second;
        if (++counts[p.typeId] > spec.qty) {
            throw std::runtime_error(label + ": exceeded qty for typeId " + std::to_string(p.typeId));
        }
        if (p.rotated && !spec.allowRotation) {
            throw std::runtime_error(label + ": rotated disallowed piece");
        }
        int64_t expW = p.rotated ? spec.h : spec.w;
        int64_t expH = p.rotated ? spec.w : spec.h;
        if (p.w != expW || p.h != expH) {
            throw std::runtime_error(label + ": piece dimension mismatch");
        }
        if (p.x < 0 || p.y < 0 || p.x + p.w > req.rollW || p.y + p.h > req.rollH) {
            throw std::runtime_error(label + ": piece out of roll bounds");
        }
        if (p.x < req.trimLeft || p.x + p.w > req.rollW - req.trimRight ||
            p.y < req.trimTop || p.y + p.h > req.rollH - req.trimBottom) {
            throw std::runtime_error(label + ": piece enters four-side trim margin");
        }
        int64_t effMaxX = (spec.maxX > 0) ? spec.maxX : req.rollW;
        if (p.x < spec.minX || p.x + p.w > effMaxX) {
            throw std::runtime_error(label + ": piece violates minX/maxX");
        }

        // Pattern match validation
        if (spec.patternMatchX && spec.patternPeriodX > 0) {
            int64_t physX = req.rightOrigin ? (req.rollW - p.x - p.w) : p.x;
            int64_t anchorX = p.rotated ? spec.patternAnchorX90 : spec.patternAnchorX0;
            int64_t errX = axisError(physX, anchorX, spec.patternPhaseX, spec.patternPeriodX);
            if (errX > spec.patternTolerance) {
                throw std::runtime_error(label + ": patternMatchX error " + std::to_string(errX));
            }
        }
        if (spec.patternMatchY && spec.patternPeriodY > 0) {
            int64_t physY = req.mirrorY ? (req.physicalRollH - p.y - p.h - req.trimStart) : (p.y + req.trimStart);
            int64_t anchorY = p.rotated ? spec.patternAnchorY90 : spec.patternAnchorY0;
            int64_t errY = axisError(physY, anchorY, spec.patternPhaseY, spec.patternPeriodY);
            if (errY > spec.patternTolerance) {
                throw std::runtime_error(label + ": patternMatchY error " + std::to_string(errY));
            }
        }

        // Hard defects check
        std::unordered_set<int> hardIds(spec.hardDefectIds.begin(), spec.hardDefectIds.end());
        for (const auto& d : req.defects) {
            bool isHard = !spec.useExplicitHardDefects || (hardIds.count(d.id) > 0);
            if (isHard && rectOverlap(p.x, p.y, p.w, p.h, d.x, d.y, d.w, d.h)) {
                throw std::runtime_error(label + ": piece enters hard defect " + std::to_string(d.id));
            }
        }

        // Overlap & spacing against previous pieces
        for (size_t j = 0; j < i; ++j) {
            const auto& q = res.pieces[j];
            if (rectOverlap(p.x, p.y, p.w, p.h, q.x, q.y, q.w, q.h)) {
                throw std::runtime_error(label + ": piece overlap detected");
            }
            if (minSep > 0 && violatesSpacing(p, q, minSep)) {
                throw std::runtime_error(label + ": piece spacing < minSep");
            }
        }
    }

    // Orientation group phase consistency validation
    std::map<std::string, bool> groupRot;
    for (const auto& p : res.pieces) {
        const auto& spec = *itemMap[p.typeId];
        if (spec.orientationGroupId.empty()) continue;
        auto it = groupRot.find(spec.orientationGroupId);
        if (it == groupRot.end()) groupRot[spec.orientationGroupId] = p.rotated;
        else if (it->second != p.rotated) {
            throw std::runtime_error(label + ": orientationGroupId phase mismatch");
        }
    }

    // Remnants validation
    for (size_t i = 0; i < res.remnants.size(); ++i) {
        const auto& r = res.remnants[i];
        if (r.x < 0 || r.y < 0 || r.w <= 0 || r.h <= 0 || r.x + r.w > req.rollW || r.y + r.h > req.rollH) {
            throw std::runtime_error(label + ": remnant out of bounds");
        }
        if (r.w < req.minReusableW || r.h < req.minReusableH) {
            throw std::runtime_error(label + ": remnant smaller than minReusable");
        }
        for (const auto& p : res.pieces) {
            if (rectOverlap(r.x, r.y, r.w, r.h, p.x, p.y, p.w, p.h)) {
                throw std::runtime_error(label + ": remnant overlaps piece");
            }
        }
        for (size_t j = 0; j < i; ++j) {
            const auto& o = res.remnants[j];
            if (rectOverlap(r.x, r.y, r.w, r.h, o.x, o.y, o.w, o.h)) {
                throw std::runtime_error(label + ": remnant overlaps remnant");
            }
        }
    }

    // Cuts validation
    constexpr double EPS = 1e-6;
    for (const auto& c : res.cuts) {
        if (c.stage < 1 || (req.maxStages.has_value() && c.stage > *req.maxStages)) {
            throw std::runtime_error(label + ": cut stage " + std::to_string(c.stage) + " invalid");
        }
        if (c.start < 0 || c.end <= c.start) {
            throw std::runtime_error(label + ": cut span invalid");
        }
        if (c.horizontal) {
            if (c.pos < 0 || c.pos > req.rollH || c.end > req.rollW) {
                throw std::runtime_error(label + ": horizontal cut out of bounds");
            }
            for (const auto& p : res.pieces) {
                bool yInside = (c.pos + halfKerf > p.y + EPS) && (c.pos - halfKerf < p.y + p.h - EPS);
                bool xOverlap = (c.end > p.x + EPS) && (c.start < p.x + p.w - EPS);
                if (yInside && xOverlap) {
                    throw std::runtime_error(label + ": horizontal cut penetrates piece");
                }
            }
        } else {
            if (c.pos < 0 || c.pos > req.rollW || c.end > req.rollH) {
                throw std::runtime_error(label + ": vertical cut out of bounds");
            }
            for (const auto& p : res.pieces) {
                bool xInside = (c.pos + halfKerf > p.x + EPS) && (c.pos - halfKerf < p.x + p.w - EPS);
                bool yOverlap = (c.end > p.y + EPS) && (c.start < p.y + p.h - EPS);
                if (xInside && yOverlap) {
                    throw std::runtime_error(label + ": vertical cut penetrates piece");
                }
            }
        }
    }
}

double utilizationPct(const SolveRequest& req, const SolveResponse& res) {
    double placed = 0.0;
    for (const auto& p : res.pieces) {
        placed += static_cast<double>(p.w) * static_cast<double>(p.h);
    }
    double total = static_cast<double>(req.rollW) * static_cast<double>(req.rollH);
    return (total > 0.0) ? (placed * 100.0 / total) : 0.0;
}

ItemTypeSpec makeItem(int id, int64_t wMm, int64_t hMm, int qty, bool rot, int64_t rollW) {
    ItemTypeSpec it;
    it.typeId = id;
    it.w = wMm * UNITS_PER_MM;
    it.h = hMm * UNITS_PER_MM;
    it.qty = qty;
    it.allowRotation = rot;
    it.minX = 0;
    it.maxX = rollW;
    return it;
}

void testBasicDefectAndMirrors() {
    SolveRequest req;
    req.timeLimitMs = 500;
    req.rollW = 2000 * UNITS_PER_MM;
    req.rollH = 4000 * UNITS_PER_MM;
    req.horizontalFirst = true;
    req.rightOrigin = true;
    req.mirrorY = true;
    req.trimStart = 100 * UNITS_PER_MM;
    req.physicalRollH = 4100 * UNITS_PER_MM;
    req.minReusableW = 100 * UNITS_PER_MM;
    req.minReusableH = 100 * UNITS_PER_MM;
    req.defects.push_back({1, 150 * UNITS_PER_MM, 1450 * UNITS_PER_MM, 250 * UNITS_PER_MM, 700 * UNITS_PER_MM});
    req.itemTypes.push_back(makeItem(1, 1500, 3000, 1, false, req.rollW));

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "BasicDefectAndMirrors");
    if (res.pieces.size() != 1) throw std::runtime_error("BasicDefectAndMirrors: should place 1 piece");
    std::cout << "[PASS] BasicDefectAndMirrors (elapsed=" << res.elapsedMs << "ms, cuts=" << res.cuts.size()
              << ", remnants=" << res.remnants.size() << ")\n";
}

void testKerfAndPieceGap() {
    for (int64_t kerf : {int64_t{30}, int64_t{3}}) {
        SolveRequest req;
        req.timeLimitMs = 600;
        req.rollW = 2000 * UNITS_PER_MM;
        req.rollH = 3000 * UNITS_PER_MM;
        req.kerf = kerf;
        req.pieceGap = 50; // 5mm
        req.minReusableW = 100 * UNITS_PER_MM;
        req.minReusableH = 100 * UNITS_PER_MM;
        req.itemTypes.push_back(makeItem(1, 600, 900, 6, true, req.rollW));
        req.itemTypes.push_back(makeItem(2, 400, 700, 6, true, req.rollW));

        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "KerfAndPieceGap_" + std::to_string(kerf));
        if (res.pieces.size() < 10) throw std::runtime_error("KerfAndPieceGap: expected >= 10 pieces placed");
        std::cout << "[PASS] KerfAndPieceGap(kerf=" << kerf << ", gap=50): placed=" << res.pieces.size()
                  << "/12, util=" << std::fixed << std::setprecision(2) << utilizationPct(req, res) << "%\n";
    }
}

void testMaxStages() {
    for (int stages : {2, 3}) {
        SolveRequest req;
        req.timeLimitMs = 600;
        req.rollW = 2000 * UNITS_PER_MM;
        req.rollH = 2500 * UNITS_PER_MM;
        req.maxStages = stages;
        req.kerf = 20;
        req.itemTypes.push_back(makeItem(1, 600, 1000, 4, true, req.rollW));
        req.itemTypes.push_back(makeItem(2, 400, 500, 6, true, req.rollW));
        req.itemTypes.push_back(makeItem(3, 600, 500, 4, false, req.rollW));

        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "MaxStages_" + std::to_string(stages));
        std::cout << "[PASS] MaxStages(" << stages << "): placed=" << res.pieces.size()
                  << ", util=" << std::fixed << std::setprecision(2) << utilizationPct(req, res) << "%\n";
    }
}

void testVerticalFirstAndCurtainConstraints() {
    SolveRequest req;
    req.timeLimitMs = 1000;
    req.rollW = 2800 * UNITS_PER_MM;
    req.rollH = 4000 * UNITS_PER_MM;
    req.horizontalFirst = false; // vertical 1-cut
    req.rightOrigin = true;
    req.mirrorY = false;
    req.trimStart = 50 * UNITS_PER_MM;
    req.physicalRollH = 4050 * UNITS_PER_MM;
    req.kerf = 20;
    req.minReusableW = 100 * UNITS_PER_MM;
    req.minReusableH = 100 * UNITS_PER_MM;

    // Defect 1 (hard for all), Defect 2 (soft for small items)
    req.defects.push_back({1, 200 * UNITS_PER_MM, 300 * UNITS_PER_MM, 200 * UNITS_PER_MM, 200 * UNITS_PER_MM});
    req.defects.push_back({2, 1200 * UNITS_PER_MM, 1500 * UNITS_PER_MM, 300 * UNITS_PER_MM, 300 * UNITS_PER_MM});

    ItemTypeSpec big = makeItem(1, 1000, 1200, 2, false, req.rollW);
    big.minX = 100 * UNITS_PER_MM;
    big.maxX = 2700 * UNITS_PER_MM;
    big.useExplicitHardDefects = true;
    big.hardDefectIds = {1}; // defect 2 is soft for big
    big.patternMatchX = true;
    big.patternMatchY = true;
    big.patternPeriodX = 320 * UNITS_PER_MM;
    big.patternPeriodY = 640 * UNITS_PER_MM;
    big.patternPhaseX = 0;
    big.patternPhaseY = 0;
    big.patternTolerance = 10;

    ItemTypeSpec small = makeItem(2, 400, 600, 4, true, req.rollW);
    small.useExplicitHardDefects = false; // avoids all defects

    req.itemTypes.push_back(big);
    req.itemTypes.push_back(small);

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "VerticalFirstAndCurtain");
    if (res.pieces.size() < 5) throw std::runtime_error("VerticalFirstAndCurtain: expected >= 5 pieces");
    std::cout << "[PASS] VerticalFirstAndCurtain: placed=" << res.pieces.size()
              << "/6, util=" << std::fixed << std::setprecision(2) << utilizationPct(req, res) << "%\n";
}

void testSoftDefectFallback() {
    SolveRequest req;
    req.timeLimitMs = 400;
    req.rollW = 1000 * UNITS_PER_MM;
    req.rollH = 1000 * UNITS_PER_MM;
    req.defects.push_back({1, 450 * UNITS_PER_MM, 450 * UNITS_PER_MM, 100 * UNITS_PER_MM, 100 * UNITS_PER_MM});
    ItemTypeSpec it = makeItem(1, 900, 900, 1, false, req.rollW);
    it.useExplicitHardDefects = true; // hardDefectIds is empty => defect 1 is soft
    req.itemTypes.push_back(it);

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "SoftDefectFallback");
    if (res.pieces.size() != 1) throw std::runtime_error("SoftDefectFallback: should place via soft fallback");
    std::cout << "[PASS] SoftDefectFallback: placed=" << res.pieces.size() << "\n";
}

void benchScenario4() {
    SolveRequest req;
    req.timeLimitMs = 5000;
    req.rollW = 2000 * UNITS_PER_MM;
    req.rollH = 4500 * UNITS_PER_MM;
    req.horizontalFirst = true;
    req.continuesAfterRegion = true;
    req.rightOrigin = true;
    req.minReusableW = 100 * UNITS_PER_MM;
    req.minReusableH = 100 * UNITS_PER_MM;
    // Defect: x=470..680 -> rightOrigin localX = 2000 - 680 = 1320, w=210, y=1370, h=210
    req.defects.push_back({1, 1320 * UNITS_PER_MM, 1370 * UNITS_PER_MM, 210 * UNITS_PER_MM, 210 * UNITS_PER_MM});
    req.itemTypes.push_back(makeItem(1, 800, 1200, 12, false, req.rollW));
    req.itemTypes.push_back(makeItem(2, 600, 1000, 12, false, req.rollW));
    req.itemTypes.push_back(makeItem(3, 200, 800, 24, false, req.rollW));
    req.itemTypes.push_back(makeItem(4, 450, 450, 16, false, req.rollW));
    req.itemTypes.push_back(makeItem(5, 300, 800, 10, false, req.rollW));

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "scenario4");
    double util = utilizationPct(req, res);
    std::cout << "[BENCH] scenario4: util=" << std::fixed << std::setprecision(2) << util
              << "%, placed=" << res.pieces.size() << "/74, beam=" << res.beamWidthReached
              << ", nodes=" << res.exploredNodes << ", elapsed=" << res.elapsedMs << "ms\n";
    if (util < 96.25) {
        throw std::runtime_error("scenario4 util < 96.25%");
    }
}

void benchSynthetic(int count, int64_t timeMs, double targetUtil) {
    int64_t lengthMm = 30LL * count;
    SolveRequest req;
    req.timeLimitMs = timeMs;
    req.rollW = 2000 * UNITS_PER_MM;
    req.rollH = lengthMm * UNITS_PER_MM;
    req.horizontalFirst = true;
    req.continuesAfterRegion = true;
    req.rightOrigin = true;
    req.minReusableW = 100 * UNITS_PER_MM;
    req.minReusableH = 100 * UNITS_PER_MM;

    int64_t d1y = lengthMm / 5 - 20;
    int64_t d2y = (lengthMm * 41 + 30) / 60 - 20;
    // rightOrigin localX: 2000 - (680 + 160) = 1160, 2000 - (1480 + 100) = 420
    req.defects.push_back({1, 1160 * UNITS_PER_MM, d1y * UNITS_PER_MM, 160 * UNITS_PER_MM, 120 * UNITS_PER_MM});
    req.defects.push_back({2, 420 * UNITS_PER_MM, d2y * UNITS_PER_MM, 100 * UNITS_PER_MM, 340 * UNITS_PER_MM});

    const int sizes[10][2] = {
        {300,400},{250,500},{200,300},{350,450},{150,600},
        {400,400},{220,330},{180,240},{500,260},{320,280}
    };
    for (int i = 0; i < 10; ++i) {
        req.itemTypes.push_back(makeItem(i + 1, sizes[i][0], sizes[i][1], count / 10, (i % 2 == 0), req.rollW));
    }

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "synthetic" + std::to_string(count));
    double util = utilizationPct(req, res);
    std::cout << "[BENCH] synthetic" << count << ": util=" << std::fixed << std::setprecision(2) << util
              << "%, placed=" << res.pieces.size() << "/" << count << ", beam=" << res.beamWidthReached
              << ", nodes=" << res.exploredNodes << ", elapsed=" << res.elapsedMs << "ms\n";
    if (util < targetUtil) {
        throw std::runtime_error("synthetic" + std::to_string(count) + " util < target");
    }
}

void benchDistinct500() {
    uint32_t seed = 20261018U;
    auto nextRand = [&]() -> double {
        seed = seed + 0x6D2B79F5U;
        uint32_t t = (seed ^ (seed >> 15)) * (1U | seed);
        t = (t + ((t ^ (t >> 7)) * (61U | t))) ^ t;
        return static_cast<double>(t ^ (t >> 14)) / 4294967296.0;
    };

    std::set<std::pair<int64_t, int64_t>> seen;
    std::vector<ItemTypeSpec> items;
    double sumAreaMm = 0.0;
    while (static_cast<int>(items.size()) < 500) {
        int64_t w = 150 + static_cast<int64_t>(nextRand() * 351.0);
        int64_t h = 200 + static_cast<int64_t>(nextRand() * 401.0);
        if (!seen.emplace(w, h).second) continue;
        int idx = static_cast<int>(items.size());
        items.push_back(makeItem(idx + 1, w, h, 1, (idx % 2 == 0), 2000 * UNITS_PER_MM));
        sumAreaMm += static_cast<double>(w) * static_cast<double>(h);
    }

    int64_t lengthMm = static_cast<int64_t>(std::llround(sumAreaMm / 1.75 / 2000.0));
    SolveRequest req;
    req.timeLimitMs = 8000;
    req.rollW = 2000 * UNITS_PER_MM;
    req.rollH = lengthMm * UNITS_PER_MM;
    req.horizontalFirst = true;
    req.continuesAfterRegion = true;
    req.rightOrigin = true;
    req.minReusableW = 100 * UNITS_PER_MM;
    req.minReusableH = 100 * UNITS_PER_MM;
    int64_t d1y = static_cast<int64_t>(std::llround(static_cast<double>(lengthMm) / 5.0)) - 20;
    req.defects.push_back({1, 1160 * UNITS_PER_MM, d1y * UNITS_PER_MM, 160 * UNITS_PER_MM, 120 * UNITS_PER_MM});
    req.itemTypes = std::move(items);

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "distinct500");
    double util = utilizationPct(req, res);
    std::cout << "[BENCH] distinct500: util=" << std::fixed << std::setprecision(2) << util
              << "%, placed=" << res.pieces.size() << "/500, beam=" << res.beamWidthReached
              << ", nodes=" << res.exploredNodes << ", elapsed=" << res.elapsedMs << "ms\n";
    if (util < 93.00) {
        throw std::runtime_error("distinct500 util < 93.00%");
    }
}

void testScenario4KerfAndCurtain() {
    // 1. scenario4 + kerf=3mm
    {
        SolveRequest req;
        req.timeLimitMs = 2000;
        req.rollW = 2000 * UNITS_PER_MM;
        req.rollH = 4500 * UNITS_PER_MM;
        req.horizontalFirst = true;
        req.rightOrigin = true;
        req.kerf = 30; // 3mm
        req.minReusableW = 100 * UNITS_PER_MM;
        req.minReusableH = 100 * UNITS_PER_MM;
        req.defects.push_back({1, 1320 * UNITS_PER_MM, 1370 * UNITS_PER_MM, 210 * UNITS_PER_MM, 210 * UNITS_PER_MM});
        req.itemTypes.push_back(makeItem(1, 800, 1200, 12, false, req.rollW));
        req.itemTypes.push_back(makeItem(2, 600, 1000, 12, false, req.rollW));
        req.itemTypes.push_back(makeItem(3, 200, 800, 24, false, req.rollW));
        req.itemTypes.push_back(makeItem(4, 450, 450, 16, false, req.rollW));
        req.itemTypes.push_back(makeItem(5, 300, 800, 10, false, req.rollW));

        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "scenario4-kerf3");
        std::cout << "[PASS] scenario4-kerf3: util=" << std::fixed << std::setprecision(2)
                  << utilizationPct(req, res) << "%, placed=" << res.pieces.size() << "\n";
    }
    // 2. scenario4 + 20mm selvedge + repeatY=640mm
    {
        SolveRequest req;
        req.timeLimitMs = 2000;
        req.rollW = 2000 * UNITS_PER_MM;
        req.rollH = 4500 * UNITS_PER_MM;
        req.horizontalFirst = true;
        req.rightOrigin = true;
        req.minReusableW = 100 * UNITS_PER_MM;
        req.minReusableH = 100 * UNITS_PER_MM;
        req.defects.push_back({1, 1320 * UNITS_PER_MM, 1370 * UNITS_PER_MM, 210 * UNITS_PER_MM, 210 * UNITS_PER_MM});
        int dims[5][3] = {{800, 1200, 12}, {600, 1000, 12}, {200, 800, 24}, {450, 450, 16}, {300, 800, 10}};
        for (int i = 0; i < 5; ++i) {
            auto it = makeItem(i + 1, dims[i][0], dims[i][1], dims[i][2], false, req.rollW);
            it.minX = 20 * UNITS_PER_MM;
            it.maxX = req.rollW - 20 * UNITS_PER_MM;
            if (i < 2) {
                it.patternMatchY = true;
                it.patternPeriodY = 640 * UNITS_PER_MM;
                it.patternTolerance = 10;
            }
            req.itemTypes.push_back(it);
        }
        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "scenario4-curtain");
        std::cout << "[PASS] scenario4-curtain: util=" << std::fixed << std::setprecision(2)
                  << utilizationPct(req, res) << "%, placed=" << res.pieces.size() << "\n";
    }
}

void testPrimitivesAndStagnation() {
    // 1. Four-side trim + trimStart + commonEdgeBonus
    {
        SolveRequest req;
        req.timeLimitMs = 1000;
        req.rollW = 1200 * UNITS_PER_MM;
        req.rollH = 1200 * UNITS_PER_MM;
        req.trimStart = 50 * UNITS_PER_MM;
        req.physicalRollH = 1250 * UNITS_PER_MM;
        req.trimLeft = 30 * UNITS_PER_MM;
        req.trimRight = 40 * UNITS_PER_MM;
        req.trimTop = 25 * UNITS_PER_MM;
        req.trimBottom = 35 * UNITS_PER_MM;
        req.kerf = 20;
        req.pieceGap = 10;
        req.commonEdgeBonus = 4.0;
        req.itemTypes.push_back(makeItem(1, 500, 500, 4, true, req.rollW));
        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "four-side-trim-common-edge");
        if (res.pieces.size() != 4) throw std::runtime_error("four-side-trim: expected 4 pieces");
        std::cout << "[PASS] four-side-trim-common-edge: placed=" << res.pieces.size() << "/4\n";
    }
    // 2. Orientation group consistency
    {
        SolveRequest req;
        req.timeLimitMs = 1000;
        req.rollW = 1500 * UNITS_PER_MM;
        req.rollH = 1500 * UNITS_PER_MM;
        auto it1 = makeItem(1, 400, 700, 4, true, req.rollW);
        it1.orientationGroupId = "G_NAP";
        auto it2 = makeItem(2, 300, 600, 4, true, req.rollW);
        it2.orientationGroupId = "G_NAP";
        req.itemTypes.push_back(it1);
        req.itemTypes.push_back(it2);
        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "orientation-group");
        if (res.pieces.size() != 8) throw std::runtime_error("orientation-group: expected 8 pieces");
        std::cout << "[PASS] orientation-group: placed=" << res.pieces.size() << "/8\n";
    }
    // 3. Kit group balanced output on tight sheet
    {
        SolveRequest req;
        req.timeLimitMs = 1000;
        req.rollW = 1000 * UNITS_PER_MM;
        req.rollH = 1000 * UNITS_PER_MM;
        auto it1 = makeItem(1, 400, 400, 6, false, req.rollW);
        it1.kitGroupId = "KIT_A";
        it1.kitRatio = 1;
        auto it2 = makeItem(2, 400, 400, 6, false, req.rollW);
        it2.kitGroupId = "KIT_A";
        it2.kitRatio = 1;
        req.itemTypes.push_back(it1);
        req.itemTypes.push_back(it2);
        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "kit-group-balance");
        int c1 = 0, c2 = 0;
        for (const auto& p : res.pieces) { if (p.typeId == 1) ++c1; else if (p.typeId == 2) ++c2; }
        if (c1 < 2 || c2 < 2) throw std::runtime_error("kit-group-balance: expected >= 2 kits");
        std::cout << "[PASS] kit-group-balance: c1=" << c1 << ", c2=" << c2 << "\n";
    }
    // 4. Stagnation early stop + streamIncumbents callback
    {
        SolveRequest req;
        req.timeLimitMs = 5000;
        req.stagnationMs = 150;
        req.streamIncumbents = true;
        req.rollW = 2000 * UNITS_PER_MM;
        req.rollH = 2000 * UNITS_PER_MM;
        req.itemTypes.push_back(makeItem(1, 500, 500, 12, true, req.rollW));
        int events = 0;
        auto res = guillotine::solve(req, [&](const IncumbentEvent& ev) {
            if (ev.placedCount > 0) ++events;
        });
        assertValidSolution(req, res, "stagnation-early-stop");
        if (res.pieces.size() != 12 || res.elapsedMs >= 2500 || events < 1) {
            throw std::runtime_error("stagnation-early-stop failed");
        }
        std::cout << "[PASS] stagnation-early-stop: elapsed=" << res.elapsedMs << "ms, incumbents=" << events << "\n";
    }
}

#include "guillotine_nk_tests.hpp"

} // namespace

int main() {
    try {
        testBasicDefectAndMirrors();
        testKerfAndPieceGap();
        testMaxStages();
        testVerticalFirstAndCurtainConstraints();
        testSoftDefectFallback();
        testScenario4KerfAndCurtain();
        testPrimitivesAndStagnation();
        testNkB1TransposedPruningAndUtil();
        testNkB8ProgressAndDaemonError();
        testNkB9LargeDemandArena();
        testNkEmptyDemandOnZeroUsablePlate();
        testNkPartialPlacementBeamAndGuideProbe();
        testNkSinglePieceTransposedContinuesAfterRegion();
        benchScenario4();
        benchSynthetic(200, 5000, 98.15);
        benchSynthetic(2000, 8000, 98.80);
        benchDistinct500();
        std::cout << "ALL GUILLOTINE TESTS & BENCHMARKS PASSED!\n";
        return 0;
    } catch (const std::exception& ex) {
        std::cerr << "TEST FAILED: " << ex.what() << "\n";
        return 1;
    }
}
