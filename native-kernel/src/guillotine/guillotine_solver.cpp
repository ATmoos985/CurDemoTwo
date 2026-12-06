#include "cutkernel/guillotine_solver.hpp"
#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <chrono>
#include <numeric>
#include <unordered_map>
#include <unordered_set>

namespace cutkernel::guillotine {

namespace {

uint64_t splitMix64Local(uint64_t x) {
    x += 0x9e3779b97f4a7c15ULL;
    x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9ULL;
    x = (x ^ (x >> 27)) * 0x94d049bb133111ebULL;
    return x ^ (x >> 31);
}

} // namespace

SearchTreeArena::SearchTreeArena(int numTypes) : numTypes_(numTypes) {}

int32_t SearchTreeArena::addRoot(const std::vector<int>& initialQty) {
    SearchNode root;
    root.parent = -1;
    uint64_t qh = 0;
    if (numTypes_ <= 16) {
        for (int i = 0; i < numTypes_; ++i) {
            uint32_t q = static_cast<uint32_t>(std::max(0, initialQty[i]));
            root.inlineQty[i] = q;
            qh ^= splitMix64Local(static_cast<uint64_t>(i + 1) * 1000003ULL + q);
        }
    } else {
        currLayerQty_.clear();
        nextLayerQty_.clear();
        root.layerSlot = 0;
        currLayerQty_.resize(static_cast<size_t>(numTypes_));
        for (int i = 0; i < numTypes_; ++i) {
            uint32_t q = static_cast<uint32_t>(std::max(0, initialQty[i]));
            currLayerQty_[i] = q;
            qh ^= splitMix64Local(static_cast<uint64_t>(i + 1) * 1000003ULL + q);
        }
    }
    root.qtyHash = qh;
    nodes_.push_back(root);
    return static_cast<int32_t>(nodes_.size()) - 1;
}

int32_t SearchTreeArena::addChild(const CandidateMove& move) {
    SearchNode child;
    child.parent = move.parentIdx;
    child.action = move.action;
    child.front = move.front;
    child.itemArea = move.itemArea;
    child.consumedArea = move.consumedArea;
    child.wasteArea = move.wasteArea;
    child.totalPlaced = move.totalPlaced;
    child.softHits = move.softHits;
    child.qtyHash = move.qtyHash;
    child.layoutHash = move.layoutHash;
    child.groupSetMask = move.groupSetMask;
    child.groupRotMask = move.groupRotMask;
    child.guideScore = move.guideScore;

    const SearchNode& p = nodes_[move.parentIdx];
    uint32_t decU = static_cast<uint32_t>(std::max(1, move.action.repeatCount));
    if (numTypes_ <= 16) {
        child.inlineQty = p.inlineQty;
        uint32_t curQ = child.inlineQty[move.action.itemIdx];
        child.inlineQty[move.action.itemIdx] = (curQ > decU) ? (curQ - decU) : 0U;
    } else {
        size_t nt = static_cast<size_t>(numTypes_);
        child.layerSlot = static_cast<int32_t>(nextLayerQty_.size() / nt);
        size_t baseSrc = static_cast<size_t>(std::max(0, p.layerSlot)) * nt;
        size_t baseDst = nextLayerQty_.size();
        nextLayerQty_.resize(baseDst + nt);
        std::copy_n(currLayerQty_.data() + baseSrc, nt, nextLayerQty_.data() + baseDst);
        uint32_t curQ = nextLayerQty_[baseDst + static_cast<size_t>(move.action.itemIdx)];
        nextLayerQty_[baseDst + static_cast<size_t>(move.action.itemIdx)] = (curQ > decU) ? (curQ - decU) : 0U;
    }
    nodes_.push_back(child);
    return static_cast<int32_t>(nodes_.size()) - 1;
}

void SearchTreeArena::extractRemainingQty(int32_t nodeIdx, std::vector<int>& out) const {
    out.resize(numTypes_);
    const SearchNode& n = nodes_[nodeIdx];
    if (numTypes_ <= 16) {
        for (int i = 0; i < numTypes_; ++i) out[i] = static_cast<int>(n.inlineQty[i]);
    } else {
        const uint32_t* ptr = currLayerQty_.data() + static_cast<size_t>(std::max(0, n.layerSlot)) * static_cast<size_t>(numTypes_);
        for (int i = 0; i < numTypes_; ++i) out[i] = static_cast<int>(ptr[i]);
    }
}

void SearchTreeArena::advanceLayer() {
    if (numTypes_ > 16) {
        currLayerQty_.swap(nextLayerQty_);
        nextLayerQty_.clear();
    }
}

void SearchTreeArena::clear() {
    nodes_.clear();
    currLayerQty_.clear();
    nextLayerQty_.clear();
}

ProblemContext::ProblemContext(const SolveRequest& request,
                               std::shared_ptr<SolveProgressMonitor> monitor)
    : req(request), progress(std::move(monitor)) {
    transposed = !request.horizontalFirst;
    U = transposed ? request.rollH : request.rollW;
    V = transposed ? request.rollW : request.rollH;

    int64_t tLeft = std::max<int64_t>(0, request.trimLeft);
    int64_t tRight = std::max<int64_t>(0, request.trimRight);
    int64_t tTop = std::max<int64_t>(0, request.trimTop);
    int64_t tBottom = std::max<int64_t>(0, request.trimBottom);
    int64_t xLo = std::min(request.rollW, tLeft);
    int64_t xHi = std::max(xLo, request.rollW - tRight);
    int64_t yLo = std::min(request.rollH, tTop);
    int64_t yHi = std::max(yLo, request.rollH - tBottom);
    uTrimLo = transposed ? yLo : xLo;
    uTrimHi = transposed ? yHi : xHi;
    vTrimLo = transposed ? xLo : yLo;
    vTrimHi = transposed ? xHi : yHi;

    kerf = std::max<int64_t>(0, request.kerf);
    pieceGap = std::max<int64_t>(0, request.pieceGap);
    minSep = std::max(kerf, pieceGap);
    halfKerfCeil = (kerf + 1) / 2;
    effSep = std::max(minSep, 2 * halfKerfCeil);
    maxStages = request.maxStages.has_value() ? *request.maxStages : 4;

    for (const auto& d : request.defects) {
        int64_t u0 = transposed ? d.y : d.x;
        int64_t v0 = transposed ? d.x : d.y;
        int64_t u1 = u0 + (transposed ? d.h : d.w);
        int64_t v1 = v0 + (transposed ? d.w : d.h);
        u0 = std::max<int64_t>(0, u0);
        v0 = std::max<int64_t>(0, v0);
        u1 = std::min(U, u1);
        v1 = std::min(V, v1);
        if (u1 > u0 && v1 > v0) {
            allDefectsUV.push_back({d.id, u0, v0, u1, v1});
        }
    }

    std::unordered_map<std::string, int> orientGroupMap;
    std::unordered_map<std::string, int> kitGroupMap;

    for (int i = 0; i < static_cast<int>(request.itemTypes.size()); ++i) {
        const auto& src = request.itemTypes[i];
        if (src.qty <= 0 || src.w <= 0 || src.h <= 0) continue;

        InternalItemType it;
        it.origIndex = i;
        it.typeId = src.typeId;
        it.w = src.w;
        it.h = src.h;
        it.qty = src.qty;
        it.allowRotation = src.allowRotation;
        it.minX = std::max<int64_t>(xLo, src.minX);
        it.maxX = (src.maxX > 0) ? std::min(xHi, src.maxX) : xHi;
        it.useExplicitHardDefects = src.useExplicitHardDefects;
        it.allDefects = allDefectsUV;

        if (!src.useExplicitHardDefects) {
            it.hardDefects = allDefectsUV;
        } else {
            std::unordered_set<int> hardIds(src.hardDefectIds.begin(), src.hardDefectIds.end());
            for (const auto& d : allDefectsUV) {
                if (hardIds.count(d.id) > 0) {
                    it.hardDefects.push_back(d);
                }
            }
        }
        it.hasSoftDefects = it.hardDefects.size() < it.allDefects.size();

        it.patternMatchX = src.patternMatchX;
        it.patternMatchY = src.patternMatchY;
        it.patternPeriodX = src.patternPeriodX;
        it.patternPeriodY = src.patternPeriodY;
        it.patternPhaseX = src.patternPhaseX;
        it.patternPhaseY = src.patternPhaseY;
        it.patternAnchorX0 = src.patternAnchorX0;
        it.patternAnchorY0 = src.patternAnchorY0;
        it.patternAnchorX90 = src.patternAnchorX90;
        it.patternAnchorY90 = src.patternAnchorY90;
        it.patternTolerance = src.patternTolerance;

        if (!src.orientationGroupId.empty()) {
            auto [git, inserted] = orientGroupMap.emplace(src.orientationGroupId, numOrientGroups);
            if (inserted) {
                ++numOrientGroups;
                orientGroupAllowedMask.push_back(3);
            }
            it.orientGroupIdx = git->second;
            int mask = 1 | (src.allowRotation ? 2 : 0);
            orientGroupAllowedMask[it.orientGroupIdx] &= mask;
        }
        if (!src.kitGroupId.empty()) {
            auto [kit, inserted] = kitGroupMap.emplace(src.kitGroupId, numKitGroups);
            if (inserted) {
                ++numKitGroups;
                kitGroups.emplace_back();
            }
            it.kitGroupIdx = kit->second;
            it.kitRatio = std::max(1, src.kitRatio);
        }

        int itemIdx = static_cast<int>(items.size());
        items.push_back(std::move(it));
        if (items.back().kitGroupIdx >= 0) {
            auto& kg = kitGroups[items.back().kitGroupIdx];
            kg.itemIndices.push_back(itemIdx);
            kg.unitKitArea += static_cast<double>(src.w) * static_cast<double>(src.h)
                            * static_cast<double>(items.back().kitRatio);
        }
        totalDemandPieces += src.qty;
        totalDemandArea += src.w * src.h * static_cast<int64_t>(src.qty);

        const auto& cur = items.back();
        int64_t usableU = std::max<int64_t>(0, uTrimHi - uTrimLo);
        int64_t usableV = std::max<int64_t>(0, vTrimHi - vTrimLo);
        int64_t du0 = transposed ? cur.h : cur.w;
        int64_t dv0 = transposed ? cur.w : cur.h;
        int opt0 = -1;
        int opt1 = -1;
        if (du0 <= usableU && dv0 <= usableV) {
            opt0 = static_cast<int>(allOptions.size());
            allOptions.push_back({itemIdx, false, du0, dv0, cur.w, cur.h, cur.w * cur.h});
            altOptIdx.push_back(-1);
        }
        if (cur.allowRotation && (cur.w != cur.h || cur.orientGroupIdx >= 0)) {
            int64_t du1 = transposed ? cur.w : cur.h;
            int64_t dv1 = transposed ? cur.h : cur.w;
            if (du1 <= usableU && dv1 <= usableV) {
                opt1 = static_cast<int>(allOptions.size());
                allOptions.push_back({itemIdx, true, du1, dv1, cur.h, cur.w, cur.w * cur.h});
                altOptIdx.push_back(opt0);
                if (opt0 >= 0) altOptIdx[static_cast<size_t>(opt0)] = opt1;
            }
        }
        itemOptIndices.push_back({opt0, opt1});
    }

    numTypes = static_cast<int>(items.size());
    avgItemArea = totalDemandPieces > 0
        ? static_cast<double>(totalDemandArea) / static_cast<double>(totalDemandPieces)
        : 1.0;

    itemZobrist.resize(numTypes);
    for (int i = 0; i < numTypes; ++i) {
        itemZobrist[i] = splitMix64Local(static_cast<uint64_t>(i + 1) * 0x9e3779b97f4a7c15ULL);
    }

    int optCount = static_cast<int>(allOptions.size());
    optByAreaDesc.resize(optCount);
    optByDuDesc.resize(optCount);
    optByDvDesc.resize(optCount);
    std::iota(optByAreaDesc.begin(), optByAreaDesc.end(), 0);
    std::iota(optByDuDesc.begin(), optByDuDesc.end(), 0);
    std::iota(optByDvDesc.begin(), optByDvDesc.end(), 0);

    std::sort(optByAreaDesc.begin(), optByAreaDesc.end(), [&](int a, int b) {
        return allOptions[a].area > allOptions[b].area;
    });
    std::sort(optByDuDesc.begin(), optByDuDesc.end(), [&](int a, int b) {
        if (allOptions[a].du != allOptions[b].du) return allOptions[a].du > allOptions[b].du;
        return allOptions[a].area > allOptions[b].area;
    });
    std::sort(optByDvDesc.begin(), optByDvDesc.end(), [&](int a, int b) {
        if (allOptions[a].dv != allOptions[b].dv) return allOptions[a].dv > allOptions[b].dv;
        return allOptions[a].area > allOptions[b].area;
    });
}

SolveResponse solve(const SolveRequest& req) {
    return solve(req, cutkernel::IncumbentCallback{});
}

SolveResponse solve(const SolveRequest& req, cutkernel::IncumbentCallback onIncumbent) {
    auto startTime = Clock::now();
    SolveResponse res;
    res.schemaVersion = req.schemaVersion;

    if (req.rollW <= 0 || req.rollH <= 0) {
        res.status = "NO_SOLUTION";
        res.message = "Invalid sheet/roll dimensions";
        return res;
    }

    int64_t budgetMs = std::max<int64_t>(50, req.timeLimitMs);
    int64_t reserveMs = std::min<int64_t>(300, std::max<int64_t>(30, budgetMs / 10));
    int64_t searchMs = std::max<int64_t>(20, budgetMs - reserveMs);
    auto deadline = startTime + std::chrono::milliseconds(searchMs);
    auto monitor = std::make_shared<SolveProgressMonitor>(
        startTime, deadline, req.stagnationMs, req.streamIncumbents, std::move(onIncumbent));

    ProblemContext ctx(req, monitor);
    ctx.deadline = deadline;
    if (ctx.uTrimHi <= ctx.uTrimLo || ctx.vTrimHi <= ctx.vTrimLo) {
        res.status = "NO_SOLUTION";
        res.message = "Invalid or zero usable plate area";
        res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - startTime).count();
        return res;
    }
    if (ctx.items.empty()) {
        res.status = "FEASIBLE";
        res.message = "No positive-quantity items to place";
        int64_t x0 = ctx.transposed ? ctx.vTrimLo : ctx.uTrimLo;
        int64_t x1 = ctx.transposed ? ctx.vTrimHi : ctx.uTrimHi;
        int64_t y0 = ctx.transposed ? ctx.uTrimLo : ctx.vTrimLo;
        int64_t y1 = ctx.transposed ? ctx.uTrimHi : ctx.vTrimHi;
        int64_t uw = x1 - x0;
        int64_t uh = y1 - y0;
        if (uw >= req.minReusableW && uh >= req.minReusableH) {
            res.remnants.push_back({x0, y0, uw, uh});
        }
        res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - startTime).count();
        return res;
    }

    SearchOutcome outcome;

    // 1. Fast multi-heuristic greedy baseline (strong bound & large-instance fallback)
    runMultiStartGreedy(ctx, outcome);

    const int64_t spanAxis = ctx.transposed ? ctx.V : ctx.U;
    const bool greedyProvenOptimal = outcome.hasSolution && outcome.bestSoftHits == 0 &&
        outcome.bestPlacedCount == ctx.totalDemandPieces && outcome.bestArea == ctx.totalDemandArea &&
        (!ctx.req.continuesAfterRegion ||
         (ctx.totalDemandPieces == 1 && !ctx.transposed) ||
         (outcome.bestUsedV > 0 && spanAxis > 0 && outcome.bestUsedV * spanAxis <= ctx.totalDemandArea));

    // 2. Iterative widening 3-stage BranchingScheme beam search using remaining time budget
    if (!greedyProvenOptimal && !ctx.timeUp()) {
        runIterativeBeamSearch(ctx, outcome);
    }

    // 3. Lightweight 3-stage residual pocket refill (respecting defects & pattern repeat)
    if (!greedyProvenOptimal && outcome.hasSolution && !outcome.bestActions.empty() &&
        !(outcome.bestSoftHits == 0 && outcome.bestPlacedCount == ctx.totalDemandPieces && outcome.bestArea == ctx.totalDemandArea)) {
        refillResidualPockets(ctx, outcome);
    }

    res.exploredNodes = outcome.exploredNodes;
    res.beamWidthReached = outcome.beamWidthReached;

    if (!outcome.hasSolution || outcome.bestActions.empty()) {
        res.status = "NO_SOLUTION";
        res.message = "No feasible placement found for any item";
        res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - startTime).count();
        return res;
    }

    extractSolution(ctx, outcome.bestActions, res);
    res.status = "FEASIBLE";
    res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - startTime).count();
    return res;
}

} // namespace cutkernel::guillotine
