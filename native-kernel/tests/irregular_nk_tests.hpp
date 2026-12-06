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

void testNkNegatedNfpSymmetryEquivalence() {
    // Verify -NFP(B, A) symmetry cache matches direct NFP(A, B) computation on asymmetric concave
    // polygons (with and without holes, gap=0 and gap=4mm).
    std::vector<Point2D> polyA = {
        {0, 0}, {320, 0}, {320, 120}, {140, 120}, {140, 290}, {0, 290}
    };
    std::vector<std::vector<Point2D>> holesA = {
        {{20, 20}, {110, 20}, {110, 95}, {20, 95}}
    };
    std::vector<Point2D> polyB = {
        {0, 60}, {150, 0}, {250, 90}, {210, 240}, {90, 180}, {20, 250}
    };
    std::vector<Point2D> smallC = {
        {0, 0}, {60, 0}, {45, 50}, {10, 45}
    };

    for (double gap : {0.0, 4.0}) {
        IrregularRequest req;
        req.mode = "STRIP_COMPACT";
        req.timeLimitMs = 800;
        req.materialWidth = 1400.0;
        req.materialHeight = 2000.0;
        req.pieceGap = gap;
        req.itemTypes.push_back(makeItem(1, 2, polyA, holesA, {0, 90}, 1400.0));
        req.itemTypes.push_back(makeItem(2, 2, polyB, {}, {0, 180}, 1400.0));
        req.itemTypes.push_back(makeItem(3, 2, smallC, {}, {0}, 1400.0));

        auto ctx = buildPreparedContext(req);
        NfpCache nfp(ctx);

        // Compare cached negated NFP(1, rB, 0, rA) against direct computeOuterNfpPaths(B, A)
        // for both gap=0 and gap=4, verifying symmetric difference area == 0.
        for (int rA = 0; rA < static_cast<int>(ctx.itemTypes[0].orientations.size()); ++rA) {
            for (int rB = 0; rB < static_cast<int>(ctx.itemTypes[1].orientations.size()); ++rB) {
                const auto& cachedBA = nfp.getOuterNfp(1, rB, 0, rA);
                const auto& cachedAB = nfp.getOuterNfp(0, rA, 1, rB);
                REQUIRE(!cachedAB.empty());
                REQUIRE(!cachedBA.empty());

                Clipper2Lib::Paths64 negAB;
                for (const auto& ring : cachedAB) {
                    Clipper2Lib::Path64 nr;
                    nr.reserve(ring.size());
                    for (const auto& pt : ring) nr.emplace_back(-pt.x, -pt.y);
                    negAB.push_back(std::move(nr));
                }
                auto symDiff = Clipper2Lib::Xor(cachedBA, negAB, Clipper2Lib::FillRule::NonZero);
                double xorArea = 0.0;
                for (const auto& p : symDiff) xorArea += std::abs(Clipper2Lib::Area(p));
                REQUIRE(xorArea < 1e-3);
            }
        }

        // Also compare smallC (type 2) against polyA with hole (type 0): ensures hole IFP subtraction
        // is accurately reflected under -NFP(B, A) negation.
        const auto& cachedCA = nfp.getOuterNfp(2, 0, 0, 0);
        const auto& oriC = ctx.itemTypes[2].orientations[0];
        const auto& oriA = ctx.itemTypes[0].orientations[0];
        auto directCA = computeOuterNfpPaths(oriC.collOuter, oriC.collConvex, oriA.collOuter, oriA.collConvex);
        if (ctx.effectiveGapMm <= 1e-6 && !directCA.empty()) {
            auto shrunk = Clipper2Lib::InflatePaths(directCA, -1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
            if (!shrunk.empty()) directCA = std::move(shrunk);
        }
        REQUIRE(!cachedCA.empty());
        // Hole in A creates an inner feasible pocket, so cachedCA area must be strictly smaller than solid directCA
        double areaCachedCA = 0.0, areaDirectCA = 0.0;
        for (const auto& p : cachedCA) areaCachedCA += Clipper2Lib::Area(p);
        for (const auto& p : directCA) areaDirectCA += Clipper2Lib::Area(p);
        REQUIRE(areaCachedCA < areaDirectCA - 100.0);

        auto res = solve(req);
        assertStrictValid(req, res, gap <= 1e-6 ? "nk-negated-nfp-gap0" : "nk-negated-nfp-gap4");
        REQUIRE(res.placements.size() == 6);
    }
    std::cout << "[PASS] nk-negated-nfp-symmetry-equivalence" << std::endl;
}
