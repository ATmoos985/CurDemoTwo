#pragma once

// Extracted NK-B2 / NK-B3 / NK-B5 / NK-B6 / NK-B7 / NK-B9 regression tests
// (included inside anonymous namespace of test_irregular.cpp)

void testNkB2StaticIfpTightEdge() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 1000;
    req.materialWidth = 200.0;
    req.materialHeight = 400.0;
    req.pieceGap = 4.0;
    req.itemTypes.push_back(makeItem(1, 1, rectPts(0, 0, 200.0, 100.0), {}, {0}, 200.0));

    auto ctx = buildPreparedContext(req);
    NfpCache nfp(ctx);
    const auto& ifp = nfp.getStaticIfp(0, 0, false);
    REQUIRE(!ifp.empty());

    auto res = solve(req);
    assertStrictValid(req, res, "nk-b2-tight-edge");
    REQUIRE(res.status == "FEASIBLE");
    REQUIRE(res.placements.size() == 1);
    std::cout << "[PASS] nk-b2-tight-edge: placed=" << res.placements.size() << std::endl;
}

void testNkB3HoleInHole45Deg() {
    auto outerRing = rectPts(0, 0, 500, 500);
    auto holeRing = rectPts(120, 120, 260, 260);
    for (double gap : {0.0, 2.0}) {
        IrregularRequest req;
        req.mode = "KNAPSACK";
        req.timeLimitMs = 2000;
        req.materialWidth = 760.0;
        req.materialHeight = 760.0;
        req.pieceGap = gap;
        req.itemTypes.push_back(makeItem(1, 1, outerRing, {holeRing}, {45}, 760.0));
        req.itemTypes.push_back(makeItem(2, 1, rectPts(0, 0, 100, 100), {}, {0, 45}, 760.0));

        auto ctx = buildPreparedContext(req);
        const auto& oriOuter = ctx.itemTypes[0].orientations[0];
        const auto& oriInner = ctx.itemTypes[1].orientations[0];
        if (gap <= 1e-6) {
            // Confirm quantPadded + effectiveGapMm <= 1e-6 exercises quantSafePolys hole reversal
            REQUIRE(oriOuter.quantPadded);
            REQUIRE(ctx.effectiveGapMm <= 1e-6);
        }
        int64_t ox = toI64(25.0), oy = toI64(25.0);
        int64_t cx = ox + (oriOuter.exactBbox.minX + oriOuter.exactBbox.maxX) / 2
                        - (oriInner.exactBbox.minX + oriInner.exactBbox.maxX) / 2;
        int64_t cy = oy + (oriOuter.exactBbox.minY + oriOuter.exactBbox.maxY) / 2
                        - (oriInner.exactBbox.minY + oriInner.exactBbox.maxY) / 2;
        std::vector<PlacementState> validPair(2);
        validPair[0] = {0, 0, 0, ox, oy, {}, {}};
        validPair[1] = {1, 1, 0, cx, cy, {}, {}};
        for (auto& p : validPair) updatePlacementBox(ctx, p);
        std::string err;
        REQUIRE(validateSolutionExact(ctx, validPair, &err));

        auto res = solve(req);
        assertStrictValid(req, res, gap <= 1e-6 ? "nk-b3-hole-45-gap0" : "nk-b3-hole-45-gap2");
        REQUIRE(res.status == "FEASIBLE");
        REQUIRE(res.placements.size() == 2);
    }
    std::cout << "[PASS] nk-b3-hole-in-hole-45 (gap=0 and gap=2): placed=2" << std::endl;
}

void testNkB5IntervalInfeasible() {
    IrregularRequest req;
    req.mode = "KNAPSACK";
    req.timeLimitMs = 500;
    req.materialWidth = 1000.0;
    req.materialHeight = 500.0;
    auto it = makeItem(1, 1, rectPts(0, 0, 100, 100), {}, {0}, 1000.0);
    it.minX = 100.0;
    it.maxX = 100.0;
    req.itemTypes.push_back(it);

    auto res = solve(req);
    REQUIRE(res.status == "NO_SOLUTION");
    REQUIRE(res.placements.empty());
    std::cout << "[PASS] nk-b5-irregular-empty-interval" << std::endl;
}

void testNkB6PreferBottomStrip() {
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.timeLimitMs = 1500;
    req.materialWidth = 600.0;
    req.materialHeight = 1000.0;
    req.preferBottom = true;
    req.itemTypes.push_back(makeItem(1, 4, rectPts(0, 0, 250, 150), {}, {0, 90}, 600.0));

    auto res = solve(req);
    assertStrictValid(req, res, "nk-b6-prefer-bottom");
    REQUIRE(res.status == "FEASIBLE");
    REQUIRE(res.placements.size() == 4);
    double minPieceY = 1e9;
    for (const auto& p : res.placements) minPieceY = std::min(minPieceY, p.y);
    REQUIRE(minPieceY >= 500.0);
    std::cout << "[PASS] nk-b6-prefer-bottom: usedLen=" << res.usedLengthMm
              << "mm, minY=" << minPieceY << "mm" << std::endl;
}

void testNkB7SparrowConcaveAndLaser() {
    IrregularRequest req;
    req.mode = "STRIP_COMPACT";
    req.timeLimitMs = 1500;
    req.materialWidth = 1000.0;
    req.materialHeight = 1000.0;
    req.materialOuter = {{0,0},{1000,0},{1000,500},{500,500},{500,1000},{0,1000}};
    req.itemTypes.push_back(makeItem(1, 3, rectPts(0, 0, 200, 200), {}, {0}, 1000.0));

    auto ctx = buildPreparedContext(req);
    NfpCache nfp(ctx);
    SolutionState sol;
    sol.complete = true;
    sol.placedCount = 3;
    sol.placedAreaMm2 = 3.0 * 40000.0;
    sol.placements = {
        {0, 0, 0, toI64(0), toI64(0), {}, {}},
        {1, 0, 0, toI64(250), toI64(0), {}, {}},
        {2, 0, 0, toI64(0), toI64(250), {}, {}}
    };
    for (auto& p : sol.placements) updatePlacementBox(ctx, p);
    sol.usedLength64 = computeUsedLength64(ctx, sol.placements);
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(400);
    sparrowOptimizeStrip(ctx, nfp, sol, deadline, 20261204ULL, nullptr, nullptr);
    std::string err;
    REQUIRE(validateSolutionExact(ctx, sol.placements, &err));

    LaserModel activeLaser;
    activeLaser.active = true;
    bool mutated = sparrowOptimizeStrip(ctx, nfp, sol, deadline, 20261204ULL, nullptr, &activeLaser);
    REQUIRE(!mutated);
    std::cout << "[PASS] nk-b7-sparrow-concave-and-laser" << std::endl;
}

void testNkB9NonFiniteSanitization() {
    const double qnan = std::numeric_limits<double>::quiet_NaN();
    const double pinf = std::numeric_limits<double>::infinity();
    const double ninf = -std::numeric_limits<double>::infinity();
    REQUIRE(toI64(qnan) == 0);
    REQUIRE(toI64(pinf) == 0);
    REQUIRE(toI64(ninf) == 0);
    REQUIRE(toI64(1e30) == std::numeric_limits<int64_t>::max() / 2);
    REQUIRE(toI64(-1e30) == std::numeric_limits<int64_t>::min() / 2);

    bool wasSanitized = false;
    auto poly = sanitizePolygon({{0, 0}, {100, 0}, {qnan, 50}, {100, 100}, {0, 100}}, &wasSanitized);
    REQUIRE(wasSanitized);
    REQUIRE(poly.empty());
    std::cout << "[PASS] nk-b9-nonfinite-sanitization" << std::endl;
}

void testNkEmptyDemandZeroOrDegeneratePlate() {
    {
        IrregularRequest req;
        req.materialWidth = 1000.0;
        req.materialHeight = 1000.0;
        auto res = solve(req);
        REQUIRE(res.status == "FEASIBLE");
    }
    {
        IrregularRequest req;
        req.materialWidth = 0.0;
        req.materialHeight = 0.0;
        auto res = solve(req);
        REQUIRE(res.status == "NO_SOLUTION");
    }
    {
        IrregularRequest req;
        req.materialWidth = 1000.0;
        req.materialHeight = 1000.0;
        req.trimLeft = 600.0;
        req.trimRight = 600.0;
        auto res = solve(req);
        REQUIRE(res.status == "NO_SOLUTION");
    }
    {
        IrregularRequest req;
        req.materialWidth = 1000.0;
        req.materialHeight = 1000.0;
        req.materialOuter = {{0, 0}, {100, 0}, {200, 0}};
        auto res = solve(req);
        REQUIRE(res.status == "NO_SOLUTION");
    }
    std::cout << "[PASS] nk-empty-demand-zero-or-degenerate-plate" << std::endl;
}
