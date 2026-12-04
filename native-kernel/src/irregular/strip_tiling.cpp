#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>

namespace cutkernel::irregular {

namespace {

int findAngleOriIdx(const PreparedItemType& item, int targetDeg) {
    int normTarget = normAngleDeg(targetDeg);
    for (int oi = 0; oi < static_cast<int>(item.orientations.size()); ++oi) {
        if (normAngleDeg(item.orientations[oi].angleDeg) == normTarget) return oi;
    }
    return -1;
}

bool planSubBlocks(const PreparedContext& ctx, std::vector<std::vector<int>>& blockQtys, int& outMultiplier) {
    int nTypes = static_cast<int>(ctx.itemTypes.size());
    int g = 0;
    for (const auto& it : ctx.itemTypes) {
        if (it.qty > 0) g = (g == 0) ? it.qty : std::gcd(g, it.qty);
    }
    if (g >= 2) {
        int bestK = 0, bestDiff = std::numeric_limits<int>::max();
        for (int k = 2; k <= g; ++k) {
            if (g % k != 0) continue;
            int subN = ctx.totalRequested / k;
            if (subN < 6) continue;
            int penalty = (subN >= 8 && subN <= 24) ? std::abs(subN - 16) : (1000 + std::abs(subN - 16));
            if (penalty < bestDiff) {
                bestDiff = penalty;
                bestK = k;
            }
        }
        if (bestK >= 2) {
            std::vector<int> q(nTypes, 0);
            for (int ti = 0; ti < nTypes; ++ti) q[ti] = ctx.itemTypes[ti].qty / bestK;
            blockQtys.assign(1, std::move(q));
            outMultiplier = bestK;
            return true;
        }
    }
    if (ctx.totalRequested < 24) return false;
    std::vector<int> order(nTypes);
    std::iota(order.begin(), order.end(), 0);
    std::sort(order.begin(), order.end(), [&](int a, int b) {
        return ctx.itemTypes[a].netArea > ctx.itemTypes[b].netArea;
    });
    std::vector<int> qA(nTypes, 0), qB(nTypes, 0);
    int sumA = 0, sumB = 0, oddTurn = 0;
    for (int ti : order) {
        int q = ctx.itemTypes[ti].qty;
        if (q <= 0) continue;
        int half = q / 2;
        qA[ti] += half;
        qB[ti] += half;
        sumA += half;
        sumB += half;
        if ((q & 1) != 0) {
            if ((oddTurn & 1) == 0) { qA[ti]++; sumA++; }
            else { qB[ti]++; sumB++; }
            oddTurn++;
        }
    }
    if (sumA < 8 || sumB < 8) return false;
    blockQtys.clear();
    blockQtys.push_back(std::move(qA));
    blockQtys.push_back(std::move(qB));
    outMultiplier = 1;
    return true;
}

bool solveSubBlock(const PreparedContext& parentCtx, NfpCache& parentNfp, int workers,
                   const std::vector<int>& qtys,
                   std::chrono::steady_clock::time_point phaseDeadline,
                   std::chrono::steady_clock::time_point hardStopDeadline,
                   uint64_t seedBase, SolutionState& outSub) {
    PreparedContext subCtx = parentCtx;
    subCtx.progress = nullptr;
    subCtx.numKitGroups = 0;
    subCtx.kitGroups.clear();
    subCtx.req.stagnationMs = 0;
    subCtx.startTime = std::chrono::steady_clock::now();
    subCtx.deadline = hardStopDeadline;
    subCtx.totalRequested = 0;
    subCtx.totalRequestedAreaMm2 = 0.0;
    for (size_t ti = 0; ti < subCtx.itemTypes.size(); ++ti) {
        subCtx.itemTypes[ti].qty = qtys[ti];
        subCtx.itemTypes[ti].kitGroupIdx = -1;
        subCtx.itemTypes[ti].kitRatio = 1;
        subCtx.totalRequested += qtys[ti];
        subCtx.totalRequestedAreaMm2 += static_cast<double>(qtys[ti]) * subCtx.itemTypes[ti].netArea;
    }
    if (subCtx.totalRequested <= 0) return false;

    NfpCache subNfp(subCtx, &parentNfp, true);
    auto now = std::chrono::steady_clock::now();
    auto effDead = std::min(phaseDeadline, hardStopDeadline);
    if (now >= effDead) return false;
    auto totalWin = effDead - now;
    auto gaDead = now + totalWin * 38 / 100;

    SolutionState best;
    std::vector<SolutionState> seeds;
    gaEngineLoop(subCtx, subNfp, best, &seeds, seedBase + 101ULL, 24, false, gaDead, workers);
    if (!best.complete || !validateSolutionExact(subCtx, best.placements)) {
        return false;
    }
    if (seeds.empty()) seeds.push_back(best);
    if (!parentCtx.shouldStopAt(effDead)) {
        if (workers > 1 && parentNfp.isConcurrentSafe()) {
            size_t nThr = static_cast<size_t>(std::min(workers, 6));
            SharedBestStrip subShared;
            subShared.bestLen64.store(best.usedLength64, std::memory_order_relaxed);
            subShared.sol = best;
            std::vector<std::thread> ths;
            ths.reserve(nThr);
            for (size_t si = 0; si < nThr; ++si) {
                ths.emplace_back([&, si]() {
                    NfpCache localNfp(subCtx, &parentNfp, true);
                    SolutionState localSol = (si == 0 || si >= seeds.size()) ? best : seeds[si];
                    if (si == 1) stripOrderIls(subCtx, localNfp, localSol, effDead, seedBase + 211ULL + si * 97ULL, &subShared);
                    else if (si == 2) sparrowOptimizeStrip(subCtx, localNfp, localSol, effDead, seedBase + 419ULL + si * 97ULL, &subShared);
                    else glsCompactStrip(subCtx, localNfp, localSol, effDead, seedBase + 317ULL + si * 97ULL, &subShared);
                });
            }
            for (auto& t : ths) t.join();
            if (subShared.sol.usedLength64 < best.usedLength64 && validateSolutionExact(subCtx, subShared.sol.placements)) {
                best = std::move(subShared.sol);
            }
        } else {
            glsCompactStrip(subCtx, subNfp, best, effDead, seedBase + 317ULL, nullptr);
        }
    }
    compactDirectional(subCtx, best.placements, subCtx.maxY64, std::min(hardStopDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(60)));
    best.usedLength64 = computeUsedLength64(subCtx, best.placements);
    nfpSlideDownPass(subCtx, best.placements, best.usedLength64, subNfp, std::min(hardStopDeadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(60)));
    best.usedLength64 = computeUsedLength64(subCtx, best.placements);
    if (!best.complete || !validateSolutionExact(subCtx, best.placements)) {
        return false;
    }
    outSub = std::move(best);
    return true;
}

bool rotateBlock180(const PreparedContext& ctx, const std::vector<PlacementState>& src,
                    int64_t blockMaxY64, std::vector<PlacementState>& dst) {
    if (src.empty()) return false;
    int64_t sumX = ctx.trimLeft64 + ctx.trimRightX64;
    int64_t sumY = ctx.minY64 + blockMaxY64;
    dst.clear();
    dst.reserve(src.size());
    for (const auto& p : src) {
        const auto& item = ctx.itemTypes[p.typeIdx];
        int targetDeg = normAngleDeg(item.orientations[p.oriIdx].angleDeg + 180);
        int oi180 = findAngleOriIdx(item, targetDeg);
        if (oi180 < 0) return false;
        const auto& oSrc = item.orientations[p.oriIdx];
        const auto& oDst = item.orientations[oi180];
        int64_t nx = sumX - (p.x64 + oSrc.exactBbox.maxX) - oDst.exactBbox.minX;
        int64_t ny = sumY - (p.y64 + oSrc.exactBbox.maxY) - oDst.exactBbox.minY;
        nx = snapCoordI64(item, oDst, nx, true, item.minX64 - oDst.exactBbox.minX, item.maxX64 - oDst.exactBbox.maxX);
        ny = std::max(ny, ctx.minY64 - oDst.exactBbox.minY);
        PlacementState q{p.instId, p.typeIdx, oi180, nx, ny, {}, {}};
        updatePlacementBox(ctx, q);
        if (q.exactBbox.minX < item.minX64 || q.exactBbox.maxX > item.maxX64 || q.exactBbox.minY < ctx.minY64) {
            return false;
        }
        dst.push_back(q);
    }
    for (size_t i = 0; i < dst.size(); ++i) {
        const auto& oA = ctx.itemTypes[dst[i].typeIdx].orientations[dst[i].oriIdx];
        for (size_t j = i + 1; j < dst.size(); ++j) {
            if (!dst[i].collBbox.intersects(dst[j].collBbox, 0)) continue;
            const auto& oB = ctx.itemTypes[dst[j].typeIdx].orientations[dst[j].oriIdx];
            if (pairCollisionPenalty(ctx, oA, dst[i].x64, dst[i].y64, oB, dst[j].x64, dst[j].y64) > 0.0) {
                return false;
            }
        }
    }
    return true;
}

bool blockShiftValid(const PreparedContext& ctx, const std::vector<PlacementState>& base,
                     const std::vector<PlacementState>& block, int64_t dx, int64_t dy, bool checkMaxY) {
    for (const auto& p : block) {
        const auto& item = ctx.itemTypes[p.typeIdx];
        const auto& ori = item.orientations[p.oriIdx];
        int64_t nx = p.x64 + dx, ny = p.y64 + dy;
        if (nx + ori.exactBbox.minX < item.minX64 || nx + ori.exactBbox.maxX > item.maxX64) return false;
        if (ny + ori.exactBbox.minY < ctx.minY64 || (checkMaxY && ny + ori.exactBbox.maxY > ctx.maxY64)) return false;
        IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny, ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
        for (const auto& b : base) {
            if (!box.intersects(b.collBbox, 0)) continue;
            const auto& oB = ctx.itemTypes[b.typeIdx].orientations[b.oriIdx];
            if (pairCollisionPenalty(ctx, ori, nx, ny, oB, b.x64, b.y64) > 0.0) return false;
        }
    }
    return true;
}

bool slideBlockDownToFit(const PreparedContext& ctx, std::vector<PlacementState>& base,
                         const std::vector<PlacementState>& rawBlock) {
    if (rawBlock.empty()) return true;
    if (base.empty()) {
        int64_t minY = std::numeric_limits<int64_t>::max();
        for (const auto& p : rawBlock) minY = std::min(minY, p.exactBbox.minY);
        int64_t shiftY = ctx.minY64 - minY;
        for (auto p : rawBlock) {
            p.y64 += shiftY;
            p.instId = static_cast<int>(base.size());
            updatePlacementBox(ctx, p);
            base.push_back(p);
        }
        return true;
    }

    int64_t baseMaxY = ctx.minY64;
    for (const auto& b : base) baseMaxY = std::max(baseMaxY, b.exactBbox.maxY);

    int64_t blkMinY = std::numeric_limits<int64_t>::max(), blkMaxY = std::numeric_limits<int64_t>::min();
    int64_t minAllowDx = std::numeric_limits<int64_t>::min() / 4, maxAllowDx = std::numeric_limits<int64_t>::max() / 4;
    for (const auto& p : rawBlock) {
        const auto& item = ctx.itemTypes[p.typeIdx];
        blkMinY = std::min(blkMinY, p.exactBbox.minY);
        blkMaxY = std::max(blkMaxY, p.exactBbox.maxY);
        minAllowDx = std::max(minAllowDx, item.minX64 - p.exactBbox.minX);
        maxAllowDx = std::min(maxAllowDx, item.maxX64 - p.exactBbox.maxX);
    }

    std::vector<int64_t> dxCands = {0};
    if (maxAllowDx > minAllowDx) {
        dxCands.push_back(minAllowDx);
        dxCands.push_back(maxAllowDx);
        dxCands.push_back((minAllowDx + maxAllowDx) / 2);
        dxCands.push_back(minAllowDx / 2);
        dxCands.push_back(maxAllowDx / 2);
    }

    int64_t bestDy = std::numeric_limits<int64_t>::max(), bestDx = 0;
    bool found = false;
    int64_t safeTopDy = (baseMaxY + ctx.gapFullPad64 + 100) - blkMinY;
    for (int64_t dx : dxCands) {
        if (dx < minAllowDx || dx > maxAllowDx) continue;
        if (!blockShiftValid(ctx, base, rawBlock, dx, safeTopDy, false)) continue;
        int64_t lo = (ctx.minY64 - blkMinY) - 1;
        int64_t hi = safeTopDy;
        while (lo + 100 < hi) {
            int64_t mid = lo + (hi - lo) / 2;
            if (blockShiftValid(ctx, base, rawBlock, dx, mid, false)) hi = mid;
            else lo = mid;
        }
        int64_t fine = hi;
        for (int64_t step : {50, 10, 2, 1}) {
            while (fine - step > lo && blockShiftValid(ctx, base, rawBlock, dx, fine - step, false)) fine -= step;
        }
        if (blkMaxY + fine <= ctx.maxY64 && (!found || fine < bestDy)) {
            found = true;
            bestDy = fine;
            bestDx = dx;
        }
    }
    if (!found) return false;

    for (auto p : rawBlock) {
        p.x64 += bestDx;
        p.y64 += bestDy;
        p.instId = static_cast<int>(base.size());
        updatePlacementBox(ctx, p);
        base.push_back(p);
    }
    return true;
}

bool tryAssembleChain(const PreparedContext& ctx, NfpCache& nfp,
                      const std::vector<SolutionState>& blocks, bool flipOdd180,
                      std::chrono::steady_clock::time_point deadline,
                      SolutionState& outSol) {
    if (blocks.empty()) return false;
    std::vector<PlacementState> acc;
    acc.reserve(ctx.totalRequested);
    for (size_t bi = 0; bi < blocks.size(); ++bi) {
        const auto& blk = blocks[bi];
        std::vector<PlacementState> cur = blk.placements;
        if (flipOdd180 && (bi % 2 == 1)) {
            std::vector<PlacementState> rot;
            if (!rotateBlock180(ctx, cur, blk.usedLength64, rot)) return false;
            cur = std::move(rot);
        }
        if (!slideBlockDownToFit(ctx, acc, cur)) return false;
    }
    if (static_cast<int>(acc.size()) != ctx.totalRequested) return false;
    compactDirectional(ctx, acc, ctx.maxY64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(50)));
    int64_t curLen = computeUsedLength64(ctx, acc);
    nfpSlideDownPass(ctx, acc, curLen, nfp, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(70)));
    curLen = computeUsedLength64(ctx, acc);
    if (!validateSolutionExact(ctx, acc)) return false;
    outSol.placements = std::move(acc);
    outSol.placedCount = ctx.totalRequested;
    outSol.placedAreaMm2 = computeSolutionArea(ctx, outSol.placements);
    outSol.usedLength64 = curLen;
    outSol.complete = true;
    return true;
}

bool tryAssembleZipperNfp(const PreparedContext& ctx, NfpCache& nfp,
                          const std::vector<SolutionState>& blocks, bool flipOdd180,
                          PlacementMode pm, std::chrono::steady_clock::time_point deadline,
                          SolutionState& outSol) {
    if (blocks.empty() || blocks[0].placements.empty()) return false;
    std::vector<PlacementState> acc = blocks[0].placements;
    for (size_t i = 0; i < acc.size(); ++i) acc[i].instId = static_cast<int>(i);
    for (size_t bi = 1; bi < blocks.size(); ++bi) {
        if (ctx.shouldStopAt(deadline)) return false;
        const auto& blk = blocks[bi];
        std::vector<PlacementState> cur = blk.placements;
        if (flipOdd180 && (bi % 2 == 1)) {
            std::vector<PlacementState> rot;
            if (rotateBlock180(ctx, cur, blk.usedLength64, rot)) cur = std::move(rot);
        }
        std::sort(cur.begin(), cur.end(), [](const PlacementState& a, const PlacementState& b) {
            if (a.exactBbox.minY != b.exactBbox.minY) return a.exactBbox.minY < b.exactBbox.minY;
            return a.exactBbox.minX < b.exactBbox.minX;
        });
        std::vector<PieceOrderEntry> blkOrder;
        blkOrder.reserve(cur.size());
        for (const auto& p : cur) blkOrder.push_back({p.typeIdx, p.oriIdx});
        auto stepDead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(1100));
        auto merged = constructNfpPartial(ctx, nfp, acc, blkOrder, pm, true, true, stepDead, 0ULL, nullptr, nullptr);
        if (merged.placements.size() != acc.size() + blkOrder.size()) return false;
        acc = std::move(merged.placements);
    }
    if (static_cast<int>(acc.size()) != ctx.totalRequested) return false;
    compactDirectional(ctx, acc, ctx.maxY64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(100)));
    int64_t curLen = computeUsedLength64(ctx, acc);
    nfpSlideDownPass(ctx, acc, curLen, nfp, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(100)));
    curLen = computeUsedLength64(ctx, acc);
    if (!validateSolutionExact(ctx, acc)) return false;
    outSol.placements = std::move(acc);
    outSol.placedCount = ctx.totalRequested;
    outSol.placedAreaMm2 = computeSolutionArea(ctx, outSol.placements);
    outSol.usedLength64 = curLen;
    outSol.complete = true;
    return true;
}

} // namespace

bool buildPeriodicStripSeeds(const PreparedContext& ctx, NfpCache& nfp, int workers,
                             std::chrono::steady_clock::time_point phaseDeadline,
                             SolutionState& ioBest, std::vector<SolutionState>& ioSeeds) {
    if (!ctx.isStripMode || !ctx.isRectMaterial || ctx.totalRequested < 16 ||
        ctx.totalRequested > 80 || !ctx.exclusions.empty() || ctx.numOrientGroups > 0 ||
        ctx.shouldStopAt(phaseDeadline)) {
        return false;
    }
    for (const auto& it : ctx.itemTypes) {
        if (it.patternMatchX || it.patternMatchY) return false;
    }

    std::vector<std::vector<int>> blockQtys;
    int mult = 1;
    if (!planSubBlocks(ctx, blockQtys, mult) || mult < 2) return false;
    int subN = ctx.totalRequested / mult;
    if (subN < 8 || subN > 22) return false;

    auto now = std::chrono::steady_clock::now();
    auto rem = phaseDeadline - now;
    if (rem < std::chrono::milliseconds(350)) return false;

    auto subDur = (ctx.totalRequested < 28)
        ? std::min(rem * 72 / 100, std::chrono::duration_cast<decltype(rem)>(std::chrono::milliseconds(650)))
        : (rem * 78 / 100);
    auto subDead = now + subDur;
    SolutionState sub;
    if (!solveSubBlock(ctx, nfp, workers, blockQtys[0], subDead, phaseDeadline, 717171ULL, sub)) {
        return false;
    }
    if (ctx.shouldStopAt(phaseDeadline)) return false;

    std::vector<SolutionState> solvedBlocks(static_cast<size_t>(mult), std::move(sub));
    bool anyAdded = false;
    auto pushCand = [&](SolutionState& cand) {
        bool dup = false;
        for (const auto& s : ioSeeds) {
            if (std::abs(s.usedLength64 - cand.usedLength64) < 50) { dup = true; break; }
        }
        if (!dup && ioSeeds.size() < 6) ioSeeds.push_back(cand);
        if (!ioBest.complete || cand.usedLength64 < ioBest.usedLength64) {
            ioBest = cand;
            reportIrregularProgress(ctx, ioBest);
        }
        anyAdded = true;
    };

    for (bool flip180 : {false, true}) {
        if (ctx.shouldStopAt(phaseDeadline)) break;
        SolutionState cand;
        if (tryAssembleChain(ctx, nfp, solvedBlocks, flip180, phaseDeadline, cand)) pushCand(cand);
    }
    for (int zi = 0; zi < 3 && !ctx.shouldStopAt(phaseDeadline); ++zi) {
        SolutionState cand;
        bool flip = (zi != 0);
        PlacementMode pm = (zi <= 1) ? PlacementMode::MAX_CONTACT_LOCAL : PlacementMode::COMPACT_GRAVITY;
        if (tryAssembleZipperNfp(ctx, nfp, solvedBlocks, flip, pm, phaseDeadline, cand)) pushCand(cand);
    }
    return anyAdded;
}

std::vector<PieceOrderEntry> buildStrategyOrder(const PreparedContext& ctx, int strat, std::mt19937_64& rng) {
    std::vector<PieceOrderEntry> list; list.reserve(ctx.totalRequested);
    for (int ti = 0; ti < static_cast<int>(ctx.itemTypes.size()); ++ti)
        for (int q = 0; q < ctx.itemTypes[ti].qty; ++q) list.push_back({ti, 0});
    auto byAreaDesc = [&](const PieceOrderEntry& a, const PieceOrderEntry& b) {
        double da = ctx.itemTypes[a.typeIdx].netArea, db = ctx.itemTypes[b.typeIdx].netArea;
        return std::abs(da - db) > 1e-3 ? da > db : a.typeIdx < b.typeIdx;
    };
    auto findOri = [&](int ti, int deg) {
        const auto& os = ctx.itemTypes[ti].orientations;
        for (int oi = 0; oi < static_cast<int>(os.size()); ++oi) if (os[oi].angleDeg == deg) return oi;
        return 0;
    };
    auto pairAngles = [&](int a0, int a1) {
        for (size_t i = 0; i < list.size(); ++i) list[i].preferredOri = findOri(list[i].typeIdx, (i % 2 == 0) ? a0 : a1);
    };
    auto pairTypeAlt0180 = [&](bool start180) {
        std::vector<int> seen(ctx.itemTypes.size(), 0);
        for (auto& e : list) {
            int p = seen[e.typeIdx]++;
            e.preferredOri = findOri(e.typeIdx, ((p + (start180 ? 1 : 0)) % 2 == 0) ? 0 : 180);
        }
    };
    bool has90or270 = false, has180 = false;
    for (const auto& it : ctx.itemTypes) for (const auto& o : it.orientations) {
        int d = normAngleDeg(o.angleDeg);
        if (d == 90 || d == 270) has90or270 = true; else if (d == 180) has180 = true;
    }
    const bool alt0180 = (!has90or270 && has180);

    if (strat <= 3) {
        if (alt0180 && strat == 3) {
            std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
                double ha = ctx.itemTypes[a.typeIdx].orientations[0].heightMm, hb = ctx.itemTypes[b.typeIdx].orientations[0].heightMm;
                return std::abs(ha - hb) > 1e-3 ? ha > hb : byAreaDesc(a, b);
            });
            pairTypeAlt0180(false);
        } else {
            std::sort(list.begin(), list.end(), byAreaDesc);
            if (strat == 1) pairAngles(180, 180); else if (strat == 2) pairAngles(0, 180); else pairAngles(90, 270);
        }
    } else if (strat == 4) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
            double ha = ctx.itemTypes[a.typeIdx].orientations[0].heightMm, hb = ctx.itemTypes[b.typeIdx].orientations[0].heightMm;
            return std::abs(ha - hb) > 1e-3 ? ha > hb : byAreaDesc(a, b);
        }); pairAngles(0, 180);
    } else if (strat == 5) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) { return ctx.itemTypes[a.typeIdx].netArea < ctx.itemTypes[b.typeIdx].netArea; });
        pairAngles(0, 180);
    } else if (strat == 6 || strat == 7) {
        std::sort(list.begin(), list.end(), byAreaDesc);
        std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size(); int blk = (strat == 6) ? 2 : 1;
        while (l < r) { for (int k = 0; k < blk && l < r; ++k) out.push_back(list[l++]); for (int k = 0; k < blk && l < r; ++k) out.push_back(list[--r]); }
        list = std::move(out); pairAngles(0, 180);
    } else if (strat == 8 || strat == 10 || strat == 11 || strat == 12) {
        if (alt0180 && strat == 10) {
            std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
                const auto& oa = ctx.itemTypes[a.typeIdx].orientations[0], &ob = ctx.itemTypes[b.typeIdx].orientations[0];
                double fa = ctx.itemTypes[a.typeIdx].netArea / std::max(1.0, oa.widthMm * oa.heightMm);
                double fb = ctx.itemTypes[b.typeIdx].netArea / std::max(1.0, ob.widthMm * ob.heightMm);
                return std::abs(fa - fb) > 1e-3 ? fa < fb : byAreaDesc(a, b);
            });
            pairTypeAlt0180(false);
        } else if (alt0180 && strat == 12) {
            std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
                double wa = ctx.itemTypes[a.typeIdx].orientations[0].widthMm, wb = ctx.itemTypes[b.typeIdx].orientations[0].widthMm;
                return std::abs(wa - wb) > 1e-3 ? wa > wb : byAreaDesc(a, b);
            });
            std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size();
            while (l < r) { out.push_back(list[l++]); if (l < r) out.push_back(list[--r]); }
            list = std::move(out); pairAngles(180, 0);
        } else if (alt0180 && strat == 8) {
            std::sort(list.begin(), list.end(), byAreaDesc);
            std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size();
            while (l < r) { out.push_back(list[l++]); if (l < r) out.push_back(list[--r]); }
            list = std::move(out); pairTypeAlt0180(false);
        } else {
            std::sort(list.begin(), list.end(), byAreaDesc);
            size_t n = list.size(), split = n * 50 / 100, head = n * ((strat == 8 || strat == 12) ? 11 : (strat == 10 ? 22 : 35)) / 100;
            std::vector<PieceOrderEntry> out;
            for (size_t i = 0; i < head; ++i) out.push_back(list[i]);
            for (size_t i = n; i > split; --i) out.push_back(list[i - 1]);
            for (size_t i = head; i < split; ++i) out.push_back(list[i]);
            list = std::move(out);
            if (strat != 11) {
                int a0 = (strat == 12) ? 270 : 90, a1 = (strat == 12) ? 90 : 270;
                for (size_t i = 0; i < head; ++i) list[i].preferredOri = findOri(list[i].typeIdx, (i % 2 == 0) ? a0 : a1);
                for (size_t i = head; i < n; ++i) list[i].preferredOri = findOri(list[i].typeIdx, (i % 2 == 0) ? 0 : 180);
            } else pairAngles(0, 180);
        }
    } else if (strat == 9) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
            double wa = ctx.itemTypes[a.typeIdx].orientations[0].widthMm, wb = ctx.itemTypes[b.typeIdx].orientations[0].widthMm;
            return std::abs(wa - wb) > 1e-3 ? wa > wb : byAreaDesc(a, b);
        }); pairAngles(0, 180);
    } else if (strat == 13) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
            return a.typeIdx != b.typeIdx ? ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea : false;
        }); pairAngles(0, 180);
    } else if (strat == 14 || strat == 15 || strat == 16) {
        std::sort(list.begin(), list.end(), byAreaDesc);
        if (alt0180) {
            if (strat == 14) {
                std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
                    return a.typeIdx != b.typeIdx ? byAreaDesc(a, b) : false;
                });
                pairTypeAlt0180(false);
            } else if (strat == 16) {
                std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size();
                while (l < r) { for (int k = 0; k < 2 && l < r; ++k) out.push_back(list[l++]); for (int k = 0; k < 2 && l < r; ++k) out.push_back(list[--r]); }
                list = std::move(out); pairAngles(180, 0);
            } else pairAngles(180, 0);
        } else if (strat == 16) {
            std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size();
            while (l < r) { for (int k = 0; k < 2 && l < r; ++k) out.push_back(list[l++]); for (int k = 0; k < 2 && l < r; ++k) out.push_back(list[--r]); }
            list = std::move(out); pairAngles(90, 270);
        } else {
            for (size_t i = 0; i < list.size(); ++i) {
                bool use90 = (strat == 14) ? (i % 4 >= 2) : (i % 3 == 0);
                list[i].preferredOri = findOri(list[i].typeIdx, use90 ? ((i % 2 == 0) ? 90 : 270) : ((i % 2 == 0) ? 0 : 180));
            }
        }
    } else if (strat == 17 || strat == 18) {
        std::vector<int> remQ(ctx.itemTypes.size());
        for (size_t t = 0; t < ctx.itemTypes.size(); ++t) remQ[t] = ctx.itemTypes[t].qty;
        list.clear();
        for (int round = 0; ; ++round) {
            bool any = false;
            for (int t = 0; t < static_cast<int>(ctx.itemTypes.size()); ++t) if (remQ[t] > 0) {
                int k = static_cast<int>(list.size());
                int deg = alt0180 ? ((strat == 17 ? (k & 1) : (round & 1)) ? 180 : 0)
                                  : ((strat == 17) ? ((k % 2 == 0) ? 90 : 270) : ((k % 4) * 90));
                list.push_back({t, findOri(t, deg)});
                remQ[t]--; any = true;
            }
            if (!any) break;
        }
    } else if (strat >= 19 && strat <= 21) {
        if (strat == 20) {
            std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
                int o0a = findOri(a.typeIdx, 0), o0b = findOri(b.typeIdx, 0);
                double ha = ctx.itemTypes[a.typeIdx].orientations[o0a].heightMm;
                double hb = ctx.itemTypes[b.typeIdx].orientations[o0b].heightMm;
                return std::abs(ha - hb) > 1e-3 ? ha > hb : byAreaDesc(a, b);
            });
        } else if (strat == 21) {
            std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
                int o0a = findOri(a.typeIdx, 0), o0b = findOri(b.typeIdx, 0);
                double wa = ctx.itemTypes[a.typeIdx].orientations[o0a].widthMm;
                double wb = ctx.itemTypes[b.typeIdx].orientations[o0b].widthMm;
                return std::abs(wa - wb) > 1e-3 ? wa > wb : byAreaDesc(a, b);
            });
        } else {
            std::sort(list.begin(), list.end(), byAreaDesc);
        }
        for (auto& e : list) e.preferredOri = findOri(e.typeIdx, 0);
    } else {
        std::sort(list.begin(), list.end(), byAreaDesc);
        for (size_t i = 0; i < list.size(); ++i) {
            if (rng() % 3 == 0) std::swap(list[i], list[rng() % list.size()]);
            list[i].preferredOri = static_cast<int>(rng() % ctx.itemTypes[list[i].typeIdx].orientations.size());
        }
    }
    if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, list, nullptr);
    return list;
}

} // namespace cutkernel::irregular
