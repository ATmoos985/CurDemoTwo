#include "cutkernel/multi_bin_internal.hpp"

#include <algorithm>
#include <cmath>
#include <numeric>
#include <random>
#include <vector>

namespace cutkernel {

namespace {

bool tryDownsizeSingleBin(const SolverContext& ctx, MultiBinPlan& bestPlan, size_t targetIdx, int64_t subMs) {
    auto copyUsed = computeCopyUsed(ctx, bestPlan);
    const auto& cur = bestPlan.allocs[targetIdx];
    copyUsed[cur.poolIdx] -= 1;
    int targetCount = sumQty(cur.counts);

    std::vector<int> cands;
    for (int p = 0; p < static_cast<int>(ctx.pool.size()); ++p) {
        if (p == cur.poolIdx || copyUsed[p] >= ctx.pool[p].maxCopies) continue;
        const auto& bin = ctx.pool[p];
        bool costLower = ctx.hasCostInfo && (bin.spec.unitCost < cur.out.unitCost - 1e-6);
        bool areaLower = (!ctx.hasCostInfo || std::abs(bin.spec.unitCost - cur.out.unitCost) <= 1e-6)
                      && (bin.fullAreaUnits2 < cur.consumedAreaUnits2 - 1.0);
        bool remPref = bin.spec.isRemnant && !cur.out.isRemnant
                    && (!ctx.hasCostInfo || bin.spec.unitCost <= cur.out.unitCost + 1e-6)
                    && (bin.fullAreaUnits2 <= cur.consumedAreaUnits2 + 1.0);
        if ((costLower || areaLower || remPref) && static_cast<double>(bin.usableW) * bin.usableH >= cur.placedAreaUnits2 - 1.0) {
            cands.push_back(p);
        }
    }
    sortByCostArea(ctx, cands, false);

    int tried = 0;
    for (int p : cands) {
        if (ctx.timeUp() || ++tried > 4) break;
        AllocatedBin repl;
        if (!solveSingleBin(ctx, p, 1, cur.counts, subMs, repl) || static_cast<int>(repl.out.pieces.size()) < targetCount) continue;
        MultiBinPlan cand = bestPlan;
        cand.allocs[targetIdx] = std::move(repl);
        if (acceptIfBetter(cand, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

bool tryMergePairIntoOne(const SolverContext& ctx, MultiBinPlan& bestPlan, size_t idxA, size_t idxB, int64_t subMs) {
    auto copyUsed = computeCopyUsed(ctx, bestPlan);
    copyUsed[bestPlan.allocs[idxA].poolIdx] -= 1;
    copyUsed[bestPlan.allocs[idxB].poolIdx] -= 1;
    std::vector<int> mergedQty(ctx.items.size(), 0);
    for (size_t i = 0; i < ctx.items.size(); ++i) mergedQty[i] = bestPlan.allocs[idxA].counts[i] + bestPlan.allocs[idxB].counts[i];
    int mergedCount = sumQty(mergedQty);
    double mergedArea = bestPlan.allocs[idxA].placedAreaUnits2 + bestPlan.allocs[idxB].placedAreaUnits2;
    double pairCost = bestPlan.allocs[idxA].out.unitCost + bestPlan.allocs[idxB].out.unitCost;
    double pairConsumed = bestPlan.allocs[idxA].consumedAreaUnits2 + bestPlan.allocs[idxB].consumedAreaUnits2;

    std::vector<int> cands;
    for (int p = 0; p < static_cast<int>(ctx.pool.size()); ++p) {
        const auto& bin = ctx.pool[p];
        if (copyUsed[p] >= bin.maxCopies || static_cast<double>(bin.usableW) * bin.usableH < mergedArea - 1.0) continue;
        if (ctx.hasCostInfo && bin.spec.unitCost > pairCost + 1e-6) continue;
        if (!ctx.hasCostInfo && bin.fullAreaUnits2 > pairConsumed + 1.0 && !bin.spec.isRemnant) continue;
        cands.push_back(p);
    }
    sortByCostArea(ctx, cands, true);

    int tried = 0;
    for (int p : cands) {
        if (ctx.timeUp() || ++tried > 5) break;
        AllocatedBin mergedBin;
        if (!solveSingleBin(ctx, p, 1, mergedQty, subMs, mergedBin) || static_cast<int>(mergedBin.out.pieces.size()) < mergedCount) continue;
        MultiBinPlan cand = bestPlan;
        cand.allocs[std::min(idxA, idxB)] = std::move(mergedBin);
        cand.allocs.erase(cand.allocs.begin() + static_cast<ptrdiff_t>(std::max(idxA, idxB)));
        if (acceptIfBetter(cand, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

bool tryAbsorbTailBin(const SolverContext& ctx, MultiBinPlan& bestPlan, size_t tailIdx, int64_t subMs) {
    if (bestPlan.allocs.size() < 2 || tailIdx >= bestPlan.allocs.size()) return false;
    MultiBinPlan cand = bestPlan;
    std::vector<int> looseQty = computeRemainingQty(ctx, bestPlan);
    for (size_t i = 0; i < ctx.items.size(); ++i) looseQty[i] += cand.allocs[tailIdx].counts[i];
    cand.allocs.erase(cand.allocs.begin() + static_cast<ptrdiff_t>(tailIdx));

    std::vector<size_t> hosts(cand.allocs.size());
    std::iota(hosts.begin(), hosts.end(), 0);
    std::sort(hosts.begin(), hosts.end(), [&](size_t a, size_t b) {
        return (cand.allocs[a].consumedAreaUnits2 - cand.allocs[a].placedAreaUnits2)
             > (cand.allocs[b].consumedAreaUnits2 - cand.allocs[b].placedAreaUnits2);
    });

    int tried = 0;
    for (size_t hi : hosts) {
        if (ctx.timeUp() || sumQty(looseQty) == 0 || ++tried > 4) break;
        double slack = cand.allocs[hi].consumedAreaUnits2 - cand.allocs[hi].placedAreaUnits2;
        if (slack < 100.0) break;
        std::vector<int> combined(ctx.items.size(), 0);
        for (size_t i = 0; i < ctx.items.size(); ++i) combined[i] = cand.allocs[hi].counts[i] + looseQty[i];
        AllocatedBin rep;
        if (!solveSingleBin(ctx, cand.allocs[hi].poolIdx, 1, combined, subMs, rep)) continue;
        if (rep.placedAreaUnits2 > cand.allocs[hi].placedAreaUnits2 + 1.0) {
            for (size_t i = 0; i < ctx.items.size(); ++i) looseQty[i] = combined[i] - rep.counts[i];
            cand.allocs[hi] = std::move(rep);
        }
    }
    if (sumQty(looseQty) == 0) return acceptIfBetter(cand, bestPlan, ctx.hasCostInfo);
    if (sumDemandAreaUnits2(ctx, looseQty) < bestPlan.allocs[tailIdx].placedAreaUnits2 - 1.0) {
        auto copyUsed = computeCopyUsed(ctx, cand);
        fillSequential(ctx, copyUsed, looseQty, OrderingMode::CostPerAreaAsc, ctx.deadline, cand.allocs, nullptr);
        if (acceptIfBetter(cand, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

void quickLocalPolish(const SolverContext& ctx, MultiBinPlan& bestPlan, int64_t subMs) {
    for (int step = 0; step < 2 && !ctx.timeUp() && !bestPlan.allocs.empty(); ++step) {
        bool chg = false;
        std::vector<size_t> order(bestPlan.allocs.size());
        std::iota(order.begin(), order.end(), 0);
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            return bestPlan.allocs[a].out.utilizationPct < bestPlan.allocs[b].out.utilizationPct;
        });
        for (size_t idx : order) {
            if (!ctx.timeUp() && tryDownsizeSingleBin(ctx, bestPlan, idx, subMs)) { chg = true; break; }
        }
        if (chg) continue;
        for (size_t i = 0; i < order.size() && !chg && !ctx.timeUp(); ++i) {
            for (size_t j = i + 1; j < order.size() && !chg && !ctx.timeUp(); ++j) {
                if (tryMergePairIntoOne(ctx, bestPlan, order[i], order[j], subMs)) { chg = true; break; }
            }
        }
        if (!chg && !ctx.timeUp()) chg = tryAbsorbTailBin(ctx, bestPlan, order.front(), subMs);
        if (!chg) break;
    }
}

bool exceedsFullPlanBound(const SolverContext& ctx, const MultiBinPlan& partial, const MultiBinPlan& best) {
    if (best.summary.totalPlaced < ctx.totalRequested) return false;
    double cost = 0.0, consumed = 0.0;
    for (const auto& a : partial.allocs) {
        cost += a.out.unitCost;
        consumed += a.consumedAreaUnits2;
    }
    if (ctx.hasCostInfo && cost > best.summary.totalCost + 1e-6) return true;
    if (!ctx.hasCostInfo && consumed > best.summary.totalConsumedUnits2 + 1.0) return true;
    return false;
}

bool recreateSubset(const SolverContext& ctx, MultiBinPlan& bestPlan,
                    const std::vector<size_t>& ruinedIndices, OrderingMode mode,
                    int forbidPoolIdx, int forcePoolIdx, bool deferSmallPieces, int64_t subMs) {
    if (ruinedIndices.empty()) return false;
    std::vector<uint8_t> ruined(bestPlan.allocs.size(), 0);
    for (size_t ri : ruinedIndices) if (ri < ruined.size()) ruined[ri] = 1;

    MultiBinPlan base;
    std::vector<int> poolQty = computeRemainingQty(ctx, bestPlan);
    for (size_t i = 0; i < bestPlan.allocs.size(); ++i) {
        if (ruined[i]) {
            for (size_t t = 0; t < ctx.items.size(); ++t) poolQty[t] += bestPlan.allocs[i].counts[t];
        } else {
            base.allocs.push_back(bestPlan.allocs[i]);
        }
    }
    if (sumQty(poolQty) == 0) return false;

    auto copyUsed = computeCopyUsed(ctx, base);
    std::vector<int> firstCands = rankCandidateBins(ctx, copyUsed, poolQty, mode);
    if (forcePoolIdx >= 0 && copyUsed[forcePoolIdx] < ctx.pool[forcePoolIdx].maxCopies) {
        auto it = std::find(firstCands.begin(), firstCands.end(), forcePoolIdx);
        if (it != firstCands.end()) {
            firstCands.erase(it);
            firstCands.insert(firstCands.begin(), forcePoolIdx);
        }
    }

    std::vector<int> firstBatchQty = poolQty;
    std::vector<int> withheldSmall(ctx.items.size(), 0);
    if (deferSmallPieces && ctx.items.size() >= 6) {
        std::vector<size_t> activeTypes;
        for (size_t i = 0; i < ctx.items.size(); ++i) if (poolQty[i] > 0) activeTypes.push_back(i);
        if (activeTypes.size() >= 4) {
            std::sort(activeTypes.begin(), activeTypes.end(), [&](size_t a, size_t b) {
                return static_cast<double>(ctx.items[a].w) * ctx.items[a].h
                     < static_cast<double>(ctx.items[b].w) * ctx.items[b].h;
            });
            size_t holdCount = std::max<size_t>(1, activeTypes.size() / 4);
            for (size_t k = 0; k < holdCount; ++k) {
                size_t ti = activeTypes[k];
                int hold = (firstBatchQty[ti] >= 2) ? (firstBatchQty[ti] / 2) : firstBatchQty[ti];
                withheldSmall[ti] = hold;
                firstBatchQty[ti] -= hold;
            }
            if (sumQty(firstBatchQty) == 0) {
                firstBatchQty = poolQty;
                std::fill(withheldSmall.begin(), withheldSmall.end(), 0);
            }
        }
    }

    int tried = 0;
    for (int p1 : firstCands) {
        if (ctx.timeUp() || tried >= 2) break;
        if (p1 == forbidPoolIdx && firstCands.size() > 1 && forcePoolIdx != p1) continue;
        ++tried;

        AllocatedBin firstBin;
        if (!solveSingleBin(ctx, p1, copyUsed[p1] + 1, firstBatchQty, subMs, firstBin)) continue;
        MultiBinPlan cand = base;
        cand.allocs.push_back(std::move(firstBin));
        if (exceedsFullPlanBound(ctx, cand, bestPlan)) continue;

        std::vector<int> remAfter = firstBatchQty;
        subCounts(remAfter, cand.allocs.back().counts);
        for (size_t i = 0; i < remAfter.size(); ++i) remAfter[i] += withheldSmall[i];

        auto nextCopyUsed = copyUsed;
        nextCopyUsed[p1] += 1;
        while (sumQty(remAfter) > 0 && !ctx.timeUp()) {
            auto cands = rankCandidateBins(ctx, nextCopyUsed, remAfter, mode);
            if (cands.empty()) break;
            bool placed = false;
            for (int p : cands) {
                if (ctx.timeUp()) break;
                AllocatedBin nextBin;
                if (!solveSingleBin(ctx, p, nextCopyUsed[p] + 1, remAfter, calcSubBudget(ctx, 200, ctx.deadline), nextBin)) continue;
                nextCopyUsed[p] += 1;
                subCounts(remAfter, nextBin.counts);
                cand.allocs.push_back(std::move(nextBin));
                placed = true;
                break;
            }
            if (!placed || exceedsFullPlanBound(ctx, cand, bestPlan)) break;
        }
        if (acceptIfBetter(cand, bestPlan, ctx.hasCostInfo)) return true;
    }
    return false;
}

} // namespace

void improveWithGdrr(const SolverContext& ctx, MultiBinPlan& bestPlan) {
    if (bestPlan.allocs.empty() || ctx.timeUp()) return;
    if (bestPlan.summary.totalPlaced < ctx.totalRequested) {
        MultiBinPlan filled = bestPlan;
        auto remQty = computeRemainingQty(ctx, filled);
        auto copyUsed = computeCopyUsed(ctx, filled);
        if (sumQty(remQty) > 0) {
            fillSequential(ctx, copyUsed, remQty, OrderingMode::StrategyPrimary, ctx.deadline, filled.allocs, nullptr);
            acceptIfBetter(filled, bestPlan, ctx.hasCostInfo);
        }
    }
    int64_t initSubMs = std::max<int64_t>(50, std::min<int64_t>(260, ctx.remainingMs()));
    quickLocalPolish(ctx, bestPlan, initSubMs);

    if (bestPlan.allocs.size() < 2 || ctx.timeUp()) return;

    std::mt19937_64 rng(20261204ULL);
    const OrderingMode modes[4] = {
        OrderingMode::FitMatch, OrderingMode::CostPerAreaAsc, OrderingMode::UnitCostAsc, OrderingMode::StrategyPrimary
    };

    for (int iter = 0; iter < 36 && !ctx.timeUp() && bestPlan.allocs.size() >= 2; ++iter) {
        size_t nBins = bestPlan.allocs.size();
        std::vector<size_t> order(nBins);
        std::iota(order.begin(), order.end(), 0);
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            double ua = bestPlan.allocs[a].out.utilizationPct, ub = bestPlan.allocs[b].out.utilizationPct;
            return std::abs(ua - ub) > 1e-6 ? (ua < ub) : (bestPlan.allocs[a].out.unitCost > bestPlan.allocs[b].out.unitCost);
        });

        int64_t subMs = std::max<int64_t>(50, std::min<int64_t>(220, ctx.remainingMs()));
        OrderingMode mode = modes[iter % 4];
        int op = iter % 4;
        std::vector<size_t> ruined;
        int forbidPool = -1, forcePool = -1;
        bool deferSmall = false;

        if (op == 0) {
            size_t kMax = std::min<size_t>(4, std::max<size_t>(2, nBins / 2));
            size_t k = std::min(nBins, 2 + (rng() % std::max<size_t>(1, kMax - 1)));
            std::vector<double> w(nBins, 1.0);
            for (size_t i = 0; i < nBins; ++i) {
                double gap = std::max(1.0, 105.0 - bestPlan.allocs[i].out.utilizationPct);
                w[i] = gap * gap;
            }
            std::vector<uint8_t> used(nBins, 0);
            ruined.push_back(order.front());
            used[order.front()] = 1;
            while (ruined.size() < k) {
                double sumW = 0.0;
                for (size_t i = 0; i < nBins; ++i) if (!used[i]) sumW += w[i];
                if (sumW <= 0.0) break;
                double pick = (static_cast<double>(rng() % 10000) / 10000.0) * sumW;
                double acc = 0.0;
                size_t chosen = order.front();
                for (size_t i = 0; i < nBins; ++i) {
                    if (used[i]) continue;
                    acc += w[i];
                    if (acc >= pick) { chosen = i; break; }
                }
                used[chosen] = 1;
                ruined.push_back(chosen);
            }
        } else if (op == 1) {
            std::vector<int> poolCounts(ctx.pool.size(), 0);
            for (const auto& a : bestPlan.allocs) poolCounts[a.poolIdx]++;
            int targetPool = -1;
            for (size_t idx : order) {
                if (poolCounts[bestPlan.allocs[idx].poolIdx] >= 2) {
                    targetPool = bestPlan.allocs[idx].poolIdx;
                    break;
                }
            }
            if (targetPool >= 0) {
                forbidPool = targetPool;
                for (size_t idx : order) {
                    if (bestPlan.allocs[idx].poolIdx == targetPool && ruined.size() < 3) ruined.push_back(idx);
                }
            }
            if (ruined.size() < 2) ruined = {order[0], order[1]};
        } else if (op == 2) {
            auto copyUsed = computeCopyUsed(ctx, bestPlan);
            for (int p = 0; p < static_cast<int>(ctx.pool.size()); ++p) {
                if (ctx.pool[p].spec.isRemnant && copyUsed[p] < ctx.pool[p].maxCopies) { forcePool = p; break; }
            }
            for (size_t idx : order) {
                if (forcePool >= 0 && bestPlan.allocs[idx].poolIdx == forcePool) continue;
                ruined.push_back(idx);
                if (ruined.size() >= 2) break;
            }
            if (ruined.empty()) ruined = {order[0], order[1]};
        } else {
            deferSmall = true;
            size_t k = std::min<size_t>(nBins, 3);
            for (size_t i = 0; i < k; ++i) ruined.push_back(order[i]);
        }

        if (recreateSubset(ctx, bestPlan, ruined, mode, forbidPool, forcePool, deferSmall, subMs)) {
            quickLocalPolish(ctx, bestPlan, subMs);
        }
    }
}

} // namespace cutkernel
