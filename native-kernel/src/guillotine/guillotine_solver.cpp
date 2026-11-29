#include "cutkernel/guillotine_solver.hpp"
#include "cutkernel/guillotine_internal.hpp"

#include <algorithm>
#include <chrono>
#include <numeric>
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
            uint16_t q = static_cast<uint16_t>(std::max(0, initialQty[i]));
            root.inlineQty[i] = q;
            qh ^= splitMix64Local(static_cast<uint64_t>(i + 1) * 1000003ULL + q);
        }
    } else {
        root.qtyOffset = static_cast<int32_t>(qtyPool_.size());
        for (int i = 0; i < numTypes_; ++i) {
            uint16_t q = static_cast<uint16_t>(std::max(0, initialQty[i]));
            qtyPool_.push_back(q);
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
    child.guideScore = move.guideScore;

    const SearchNode& p = nodes_[move.parentIdx];
    int dec = std::max(1, move.action.repeatCount);
    if (numTypes_ <= 16) {
        child.inlineQty = p.inlineQty;
        uint16_t curQ = child.inlineQty[move.action.itemIdx];
        child.inlineQty[move.action.itemIdx] = static_cast<uint16_t>(curQ > dec ? (curQ - dec) : 0);
    } else {
        child.qtyOffset = static_cast<int32_t>(qtyPool_.size());
        qtyPool_.insert(qtyPool_.end(), qtyPool_.begin() + p.qtyOffset, qtyPool_.begin() + p.qtyOffset + numTypes_);
        uint16_t curQ = qtyPool_[child.qtyOffset + move.action.itemIdx];
        qtyPool_[child.qtyOffset + move.action.itemIdx] = static_cast<uint16_t>(curQ > dec ? (curQ - dec) : 0);
    }
    nodes_.push_back(child);
    return static_cast<int32_t>(nodes_.size()) - 1;
}

int SearchTreeArena::remainingQty(int32_t nodeIdx, int itemIdx) const {
    const SearchNode& n = nodes_[nodeIdx];
    if (numTypes_ <= 16) return n.inlineQty[itemIdx];
    return qtyPool_[n.qtyOffset + itemIdx];
}

void SearchTreeArena::extractRemainingQty(int32_t nodeIdx, std::vector<int>& out) const {
    out.resize(numTypes_);
    const SearchNode& n = nodes_[nodeIdx];
    if (numTypes_ <= 16) {
        for (int i = 0; i < numTypes_; ++i) out[i] = n.inlineQty[i];
    } else {
        const uint16_t* ptr = &qtyPool_[n.qtyOffset];
        for (int i = 0; i < numTypes_; ++i) out[i] = ptr[i];
    }
}

bool SearchTreeArena::sameRemainingQty(int32_t nodeA, int32_t nodeB) const {
    const SearchNode& a = nodes_[nodeA];
    const SearchNode& b = nodes_[nodeB];
    if (numTypes_ <= 16) {
        for (int i = 0; i < numTypes_; ++i) {
            if (a.inlineQty[i] != b.inlineQty[i]) return false;
        }
        return true;
    }
    const uint16_t* pa = &qtyPool_[a.qtyOffset];
    const uint16_t* pb = &qtyPool_[b.qtyOffset];
    return std::equal(pa, pa + numTypes_, pb);
}

void SearchTreeArena::clear() {
    nodes_.clear();
    qtyPool_.clear();
}

ProblemContext::ProblemContext(const SolveRequest& request) : req(request) {
    transposed = !request.horizontalFirst;
    U = transposed ? request.rollH : request.rollW;
    V = transposed ? request.rollW : request.rollH;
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
        it.minX = std::max<int64_t>(0, src.minX);
        it.maxX = (src.maxX > 0) ? std::min(request.rollW, src.maxX) : request.rollW;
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

        int itemIdx = static_cast<int>(items.size());
        items.push_back(std::move(it));
        totalDemandPieces += src.qty;
        totalDemandArea += src.w * src.h * static_cast<int64_t>(src.qty);

        const auto& cur = items.back();
        int64_t du0 = transposed ? cur.h : cur.w;
        int64_t dv0 = transposed ? cur.w : cur.h;
        if (du0 <= U && dv0 <= V) {
            allOptions.push_back({itemIdx, false, du0, dv0, cur.w, cur.h, cur.w * cur.h});
        }
        if (cur.allowRotation && cur.w != cur.h) {
            int64_t du1 = transposed ? cur.w : cur.h;
            int64_t dv1 = transposed ? cur.h : cur.w;
            if (du1 <= U && dv1 <= V) {
                allOptions.push_back({itemIdx, true, du1, dv1, cur.h, cur.w, cur.w * cur.h});
            }
        }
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
    auto startTime = Clock::now();
    SolveResponse res;
    res.schemaVersion = req.schemaVersion;

    if (req.rollW <= 0 || req.rollH <= 0) {
        res.status = "NO_SOLUTION";
        res.message = "Invalid sheet/roll dimensions";
        return res;
    }

    ProblemContext ctx(req);
    if (ctx.items.empty()) {
        res.status = "FEASIBLE";
        res.message = "No positive-quantity items to place";
        if (req.rollW >= req.minReusableW && req.rollH >= req.minReusableH) {
            res.remnants.push_back({0, 0, req.rollW, req.rollH});
        }
        res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - startTime).count();
        return res;
    }

    int64_t budgetMs = std::max<int64_t>(50, req.timeLimitMs);
    int64_t reserveMs = std::min<int64_t>(300, std::max<int64_t>(30, budgetMs / 10));
    int64_t searchMs = std::max<int64_t>(20, budgetMs - reserveMs);
    ctx.deadline = startTime + std::chrono::milliseconds(searchMs);

    SearchOutcome outcome;

    // 1. Fast multi-heuristic greedy baseline (strong bound & large-instance fallback)
    runMultiStartGreedy(ctx, outcome);

    // 2. Iterative widening 3-stage BranchingScheme beam search using remaining time budget
    if (!ctx.timeUp()) {
        runIterativeBeamSearch(ctx, outcome);
    }

    // 3. Lightweight 3-stage residual pocket refill (respecting defects & pattern repeat)
    if (outcome.hasSolution && !outcome.bestActions.empty()) {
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
