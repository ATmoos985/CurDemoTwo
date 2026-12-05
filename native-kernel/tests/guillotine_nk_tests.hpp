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
