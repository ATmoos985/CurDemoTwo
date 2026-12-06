#pragma once

// Extracted NK-B1 / NK-B8 / NK-B9 regression tests (included inside anonymous namespace of test_guillotine.cpp)

void testNkB1TransposedPruningAndUtil() {
    SolveRequest req;
    req.rollW = 1200;
    req.rollH = 400;
    req.horizontalFirst = false; // transposed: U = rollH = 400, V = rollW = 1200
    req.timeLimitMs = 2000;
    req.maxStages = 4;

    ItemTypeSpec tall;
    tall.typeId = 1;
    tall.w = 250;
    tall.h = 350;
    tall.qty = 4; // 4 * 250 = 1000mm along V (=X), exceeding rollH (400)!
    tall.allowRotation = false;
    req.itemTypes.push_back(tall);

    ItemTypeSpec small;
    small.typeId = 2;
    small.w = 150;
    small.h = 45;
    small.qty = 4;
    small.allowRotation = false;
    req.itemTypes.push_back(small);

    auto res = guillotine::solve(req);
    assertValidSolution(req, res, "nk-b1-transposed");
    if (res.pieces.size() != 8) {
        throw std::runtime_error("nk-b1-transposed expected all 8 pieces placed, got " +
                                 std::to_string(res.pieces.size()));
    }
    int64_t maxX = 0;
    for (const auto& p : res.pieces) maxX = std::max(maxX, p.x + p.w);
    if (maxX <= req.rollH) {
        throw std::runtime_error("nk-b1-transposed did not exercise multi-plate V > rollH");
    }
    std::cout << "[PASS] nk-b1-transposed: placed=" << res.pieces.size()
              << ", maxX=" << maxX << "mm, util=" << std::fixed << std::setprecision(2)
              << utilizationPct(req, res) << "%\n";
}

void testNkB8ProgressAndDaemonError() {
    // 1. SolveProgressMonitor: non-blocking callback (re-entrant call does not deadlock)
    //    and huge stagnationMs does not overflow signed int64 nanoseconds.
    {
        auto now = std::chrono::steady_clock::now();
        int cbCalls = 0;
        SolveProgressMonitor* monPtr = nullptr;
        SolveProgressMonitor mon(
            now, now + std::chrono::seconds(5),
            10000000000000LL, // > INT64_MAX / 1e6 if naively multiplied by 1'000'000
            true,
            [&](const IncumbentEvent& ev) {
                ++cbCalls;
                if (ev.placedCount == 1 && monPtr != nullptr) {
                    if (monPtr->shouldStop()) {
                        throw std::runtime_error("nk-b8: unexpected stagnation stop on huge stagnationMs");
                    }
                    monPtr->reportIncumbent(2, 100.0, 50.0);
                }
            });
        monPtr = &mon;
        mon.reportIncumbent(1, 200.0, 25.0);
        if (cbCalls != 1 || mon.shouldStop()) {
            throw std::runtime_error("nk-b8: monitor re-entrant/overflow check failed");
        }
    }

    // 2. runDaemonLoop: parseReq failure when streamIncumbents=true still wraps error in NDJSON final frame.
    {
        std::istringstream in("{\"streamIncumbents\":true,\"broken\":1}\n");
        std::ostringstream out;
        auto* oldIn = std::cin.rdbuf(in.rdbuf());
        auto* oldOut = std::cout.rdbuf(out.rdbuf());
        struct RdbufGuard {
            std::streambuf* inBuf;
            std::streambuf* outBuf;
            ~RdbufGuard() {
                std::cin.rdbuf(inBuf);
                std::cout.rdbuf(outBuf);
            }
        } guard{oldIn, oldOut};

        struct DummyReq { bool streamIncumbents = false; };
        struct DummyResp { int dummy = 0; };
        runDaemonLoop(
            [](const nlohmann::json&) -> DummyReq {
                throw std::runtime_error("synthetic parse error");
            },
            [](const DummyReq&, const IncumbentCallback&) -> DummyResp { return {}; },
            [](const DummyResp&) -> nlohmann::json { return {{"status", "FEASIBLE"}}; },
            [](const std::string& msg) -> nlohmann::json {
                return {{"status", "ERROR"}, {"message", msg}};
            });

        std::istringstream lines(out.str());
        std::string readyLine, errLine;
        std::getline(lines, readyLine);
        std::getline(lines, errLine);
        auto jReady = nlohmann::json::parse(readyLine);
        auto jErr = nlohmann::json::parse(errLine);
        if (jReady.value("event", "") != "ready" ||
            jErr.value("event", "") != "final" ||
            !jErr.contains("response") ||
            jErr["response"].value("status", "") != "ERROR") {
            throw std::runtime_error("nk-b8: unexpected daemon NDJSON error frame: " + out.str());
        }
    }
    std::cout << "[PASS] nk-b8-progress-and-daemon-error\n";
}

void testNkB9LargeDemandArena() {
    for (int numTypes : {4, 20}) {
        guillotine::SearchTreeArena arena(numTypes);
        std::vector<int> initQty(static_cast<size_t>(numTypes), 70000);
        int32_t root = arena.addRoot(initQty);
        std::vector<int> extracted;
        arena.extractRemainingQty(root, extracted);
        if (static_cast<int>(extracted.size()) != numTypes || extracted[0] != 70000 || extracted.back() != 70000) {
            throw std::runtime_error("nk-b9: SearchTreeArena truncated qty > 65535 for numTypes=" +
                                     std::to_string(numTypes));
        }
        guillotine::CandidateMove mv;
        mv.parentIdx = root;
        mv.action.itemIdx = 0;
        mv.action.repeatCount = 1;
        mv.action.depth = 1;
        int32_t child = arena.addChild(mv);
        arena.advanceLayer();
        arena.extractRemainingQty(child, extracted);
        if (extracted[0] != 69999) {
            throw std::runtime_error("nk-b9: SearchTreeArena child qty mismatch for numTypes=" +
                                     std::to_string(numTypes));
        }
    }
    std::cout << "[PASS] nk-b9-large-demand-arena\n";
}

void testNkEmptyDemandOnZeroUsablePlate() {
    {
        SolveRequest req;
        req.rollW = 1000 * UNITS_PER_MM;
        req.rollH = 1000 * UNITS_PER_MM;
        auto res = guillotine::solve(req);
        if (res.status != "FEASIBLE") {
            throw std::runtime_error("nk-empty-demand-valid: expected FEASIBLE, got " + res.status);
        }
    }
    {
        SolveRequest req;
        req.rollW = 1000 * UNITS_PER_MM;
        req.rollH = 1000 * UNITS_PER_MM;
        req.trimLeft = 500 * UNITS_PER_MM;
        req.trimRight = 500 * UNITS_PER_MM;
        auto res = guillotine::solve(req);
        if (res.status != "NO_SOLUTION") {
            throw std::runtime_error("nk-empty-demand-trim-zero: expected NO_SOLUTION, got " + res.status);
        }
    }
    std::cout << "[PASS] nk-empty-demand-on-zero-usable-plate\n";
}

void testNkPartialPlacementBeamAndGuideProbe() {
    // 1. Adversarial partial-placement problem (demand >> bin area) where ALL 6 greedy heuristics
    //    get trapped by a square decoy piece (550x550 > 500x500 > 100x100 on every sort key,
    //    leaving 50mm unusable strips), while beam search recovers 100% fill under single-thread
    //    (nThreads=1) and nThreads < 4 configurations and exercises all 4 GuideRules at maxBeam=256.
    for (int threads : {1, 2, 3}) {
        SolveRequest req;
        req.timeLimitMs = 1500;
        req.threads = threads;
        req.rollW = 1000 * UNITS_PER_MM;
        req.rollH = 1000 * UNITS_PER_MM;
        req.horizontalFirst = true;
        req.maxStages = 4;

        // All squares => RATIO_EXTREME_DESC ties at 1000 and falls back to area DESC, so EVERY
        // greedy sort places 550x550 first (max ~90.25% fill). Optimal partial subset places 4 x 500x500 (100%).
        req.itemTypes.push_back(makeItem(1, 550, 550, 1, false, req.rollW));
        req.itemTypes.push_back(makeItem(2, 500, 500, 4, false, req.rollW));
        req.itemTypes.push_back(makeItem(3, 100, 100, 1200, false, req.rollW)); // totalDemandPieces >= 1200 -> maxBeam=256

        // Verify greedy baseline alone is strictly suboptimal (< 95%)
        {
            guillotine::ProblemContext ctx(req);
            ctx.deadline = guillotine::Clock::now() + std::chrono::milliseconds(1000);
            guillotine::SearchOutcome greedyOnly;
            guillotine::runMultiStartGreedy(ctx, greedyOnly);
            if (!greedyOnly.hasSolution || greedyOnly.bestArea >= 950000LL * UNITS_PER_MM * UNITS_PER_MM) {
                throw std::runtime_error("nk-partial-beam: expected greedy baseline < 95%, got " +
                                         std::to_string(greedyOnly.bestArea / (UNITS_PER_MM * UNITS_PER_MM)));
            }
        }

        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "nk-partial-beam-threads-" + std::to_string(threads));
        double util = utilizationPct(req, res);
        if (util < 99.99) {
            throw std::runtime_error("nk-partial-beam-threads-" + std::to_string(threads) +
                                     ": expected 100% partial-placement fill, got " + std::to_string(util) + "%");
        }
        if (threads == 1 && (res.beamWidthReached < 256 || res.exploredNodes < 13)) {
            throw std::runtime_error("nk-partial-beam-threads-1: expected beamWidthReached >= 256 and exploredNodes >= 13 (all 4 GuideRules), got beam=" +
                                     std::to_string(res.beamWidthReached) + ", nodes=" + std::to_string(res.exploredNodes));
        }
        std::cout << "[PASS] nk-partial-beam(threads=" << threads << "): util=" << std::fixed
                  << std::setprecision(2) << util << "%, placed=" << res.pieces.size()
                  << ", beam=" << res.beamWidthReached << ", nodes=" << res.exploredNodes << "\n";
    }

    // 2. Partial placement with continuesAfterRegion = true where greedy gets <= 905,000 mm2
    //    and beam search improves bestNoSoftArea + bestNoSoftUsedLen to 1,005,000 mm2 (nThreads=1).
    {
        SolveRequest req;
        req.timeLimitMs = 1500;
        req.threads = 1;
        req.rollW = 1000 * UNITS_PER_MM;
        req.rollH = 1200 * UNITS_PER_MM;
        req.horizontalFirst = true;
        req.continuesAfterRegion = true;
        req.itemTypes.push_back(makeItem(1, 550, 550, 1, false, req.rollW)); // decoy
        req.itemTypes.push_back(makeItem(2, 500, 400, 4, false, req.rollW)); // 3 pcs = 600,000 mm2
        req.itemTypes.push_back(makeItem(3, 450, 450, 4, false, req.rollW)); // 2 pcs = 405,000 mm2

        guillotine::ProblemContext ctx(req);
        ctx.deadline = guillotine::Clock::now() + std::chrono::milliseconds(1000);
        guillotine::SearchOutcome greedyOnly;
        guillotine::runMultiStartGreedy(ctx, greedyOnly);

        auto res = guillotine::solve(req);
        assertValidSolution(req, res, "nk-partial-beam-continues");
        int64_t placedArea = 0;
        for (const auto& p : res.pieces) placedArea += p.w * p.h;
        int64_t expectedArea = 1005000LL * UNITS_PER_MM * UNITS_PER_MM;
        if (placedArea < expectedArea || placedArea <= greedyOnly.bestArea) {
            throw std::runtime_error("nk-partial-beam-continues: expected beam > greedy (" +
                                     std::to_string(greedyOnly.bestArea) + ") and >= 1,005,000 mm2, got " +
                                     std::to_string(placedArea / (UNITS_PER_MM * UNITS_PER_MM)));
        }
        std::cout << "[PASS] nk-partial-beam-continues: greedy=" << (greedyOnly.bestArea / (UNITS_PER_MM * UNITS_PER_MM))
                  << " -> beam=" << (placedArea / (UNITS_PER_MM * UNITS_PER_MM))
                  << "mm2, beam=" << res.beamWidthReached << ", nodes=" << res.exploredNodes << "\n";
    }
}

void testNkSinglePieceTransposedContinuesAfterRegion() {
    // Adversarial single-piece rotatable transposed test with continuesAfterRegion = true:
    // Greedy Depth-1 minimizes dv * U - area (preferring du=800, dv=200 => usedY=800mm),
    // whereas rotated orientation (du=200, dv=800 => usedY=200mm) yields 4x tighter usedV.
    for (int threads : {0, 1}) {
        {
            SolveRequest req;
            req.timeLimitMs = 1000;
            req.threads = threads;
            req.rollW = 1000 * UNITS_PER_MM;
            req.rollH = 1000 * UNITS_PER_MM;
            req.horizontalFirst = false; // transposed: U=rollH, V=rollW, usedV = pu + du = y + h
            req.continuesAfterRegion = true;
            req.itemTypes.push_back(makeItem(1, 200, 800, 1, true, req.rollW));

            auto res = guillotine::solve(req);
            assertValidSolution(req, res, "nk-single-transposed-1000");
            if (res.pieces.size() != 1) {
                throw std::runtime_error("nk-single-transposed-1000: expected 1 piece");
            }
            const auto& p = res.pieces[0];
            int64_t usedY = p.y + p.h;
            if (!p.rotated || p.w != 800 * UNITS_PER_MM || p.h != 200 * UNITS_PER_MM || usedY != 200 * UNITS_PER_MM) {
                throw std::runtime_error("nk-single-transposed-1000(t=" + std::to_string(threads) +
                                         "): expected rotated 800x200 with usedY=200mm, got " +
                                         std::to_string(p.w / UNITS_PER_MM) + "x" +
                                         std::to_string(p.h / UNITS_PER_MM) + " usedY=" +
                                         std::to_string(usedY / UNITS_PER_MM) + "mm");
            }
        }
        {
            SolveRequest req;
            req.timeLimitMs = 1000;
            req.threads = threads;
            req.rollW = 800 * UNITS_PER_MM;
            req.rollH = 1200 * UNITS_PER_MM;
            req.horizontalFirst = false;
            req.continuesAfterRegion = true;
            req.itemTypes.push_back(makeItem(1, 200, 800, 1, true, req.rollW));

            auto res = guillotine::solve(req);
            assertValidSolution(req, res, "nk-single-transposed-800x1200");
            if (res.pieces.size() != 1) {
                throw std::runtime_error("nk-single-transposed-800x1200: expected 1 piece");
            }
            const auto& p = res.pieces[0];
            if (!p.rotated || (p.y + p.h) != 200 * UNITS_PER_MM) {
                throw std::runtime_error("nk-single-transposed-800x1200: failed to find tighter usedY=200mm");
            }
        }
    }
    std::cout << "[PASS] nk-single-piece-transposed-continues-after-region\n";
}
