#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>

namespace cutkernel::irregular {

int64_t snapCoordI64(const PreparedItemType& item, const PreparedOri& ori,
                     int64_t raw64, bool isX, int64_t minBound, int64_t maxBound) {
    int64_t clamped = std::clamp(raw64, minBound, maxBound);
    bool match = isX ? item.patternMatchX : item.patternMatchY;
    if (!match) return clamped;
    double snapped = snapAxisNearestMm(toMm(clamped), isX ? ori.anchorX : ori.anchorY,
        isX ? item.patternPhaseX : item.patternPhaseY, isX ? item.patternPeriodX : item.patternPeriodY,
        item.patternTolerance, toMm(minBound), toMm(maxBound));
    return std::clamp(toI64(snapped), minBound, maxBound);
}

bool oriDomainBounds(const PreparedContext& ctx, const PreparedItemType& item, const PreparedOri& ori,
                     int64_t maxLen64, int64_t& minX, int64_t& maxX, int64_t& minY, int64_t& maxY) {
    minX = item.minX64 - ori.exactBbox.minX; maxX = item.maxX64 - ori.exactBbox.maxX;
    minY = ctx.minY64 - ori.exactBbox.minY; maxY = std::min(maxLen64, ctx.maxY64) - ori.exactBbox.maxY;
    return maxX >= minX && maxY >= minY;
}

bool isValidMoveInState(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                        size_t idx, int oriIdx, int64_t nx, int64_t ny,
                        int64_t maxLen64, double maxSoftPen) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    const auto& ori = item.orientations[oriIdx];
    if (nx + ori.exactBbox.minX < item.minX64 || nx + ori.exactBbox.maxX > item.maxX64 ||
        ny + ori.exactBbox.minY < ctx.minY64 || ny + ori.exactBbox.maxY > std::min(maxLen64, ctx.maxY64) ||
        !isPlacementDomainFeasible(ctx, item, ori, nx, ny)) return false;

    double softPen = 0.0;
    if (obstacleCollisionPenalty(ctx, item, ori, nx, ny, &softPen) > 0.0) return false;
    if (softPen > maxSoftPen + 1e-6) return false;

    IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny, ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
    for (size_t j = 0; j < ps.size(); ++j) {
        if (j == idx || !box.intersects(ps[j].collBbox, 0)) continue;
        const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
        if (pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64) > 0.0) return false;
    }
    return true;
}

bool isValidMoveInStateGrid(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                            const DynamicPlacementGrid& grid, size_t idx, int oriIdx,
                            int64_t nx, int64_t ny, int64_t maxLen64, double maxSoftPen) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    const auto& ori = item.orientations[oriIdx];
    if (nx + ori.exactBbox.minX < item.minX64 || nx + ori.exactBbox.maxX > item.maxX64 ||
        ny + ori.exactBbox.minY < ctx.minY64 || ny + ori.exactBbox.maxY > std::min(maxLen64, ctx.maxY64) ||
        !isPlacementDomainFeasible(ctx, item, ori, nx, ny)) return false;

    double softPen = 0.0;
    if (obstacleCollisionPenalty(ctx, item, ori, nx, ny, &softPen) > 0.0) return false;
    if (softPen > maxSoftPen + 1e-6) return false;

    IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny, ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
    return !grid.queryStoppable(box, [&](size_t j) {
        if (j == idx) return false;
        const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
        return pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64) > 0.0;
    });
}

namespace {

template <typename ValidFn>
bool binarySlideImpl(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                     size_t idx, int64_t dxDir, int64_t dyDir, int64_t maxLen64,
                     ValidFn&& isValid) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    const auto& ori = item.orientations[ps[idx].oriIdx];
    if ((dxDir != 0 && item.patternMatchX) || (dyDir != 0 && item.patternMatchY)) {
        int64_t stepP = toI64((dyDir != 0 && item.patternMatchY) ? item.patternPeriodY : item.patternPeriodX);
        if (stepP <= 0) return false;
        bool moved = false;
        while (isValid(ps[idx].x64 + dxDir * stepP, ps[idx].y64 + dyDir * stepP)) {
            ps[idx].x64 += dxDir * stepP; ps[idx].y64 += dyDir * stepP;
            updatePlacementBox(ctx, ps[idx]); moved = true;
        }
        return moved;
    }

    int64_t maxStep = 0;
    if (dxDir < 0) maxStep = (ps[idx].x64 + ori.exactBbox.minX) - item.minX64;
    else if (dxDir > 0) maxStep = item.maxX64 - (ps[idx].x64 + ori.exactBbox.maxX);
    if (dyDir < 0) {
        int64_t my = (ps[idx].y64 + ori.exactBbox.minY) - ctx.minY64;
        maxStep = (dxDir == 0) ? my : std::min(maxStep, my);
    } else if (dyDir > 0) {
        int64_t my = std::min(maxLen64, ctx.maxY64) - (ps[idx].y64 + ori.exactBbox.maxY);
        maxStep = (dxDir == 0) ? my : std::min(maxStep, my);
    }
    if (maxStep <= 1) return false;

    if (isValid(ps[idx].x64 + dxDir * maxStep, ps[idx].y64 + dyDir * maxStep)) {
        ps[idx].x64 += dxDir * maxStep; ps[idx].y64 += dyDir * maxStep;
        updatePlacementBox(ctx, ps[idx]); return true;
    }
    int64_t lo = 0, probe = 1;
    while (probe <= maxStep && isValid(ps[idx].x64 + dxDir * probe, ps[idx].y64 + dyDir * probe)) {
        lo = probe; probe *= 2;
    }
    int64_t hi = std::min(maxStep, probe);
    while (lo + 1 < hi) {
        int64_t mid = lo + (hi - lo) / 2;
        if (isValid(ps[idx].x64 + dxDir * mid, ps[idx].y64 + dyDir * mid)) lo = mid;
        else hi = mid;
    }
    if (lo <= 0) return false;
    ps[idx].x64 += dxDir * lo; ps[idx].y64 += dyDir * lo;
    updatePlacementBox(ctx, ps[idx]); return true;
}

} // namespace

bool binarySlideOne(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                    size_t idx, int64_t dxDir, int64_t dyDir, int64_t maxLen64, double baseSoftPen) {
    return binarySlideImpl(ctx, ps, idx, dxDir, dyDir, maxLen64, [&](int64_t nx, int64_t ny) {
        return isValidMoveInState(ctx, ps, idx, ps[idx].oriIdx, nx, ny, maxLen64, baseSoftPen);
    });
}

bool binarySlideOneGrid(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                        DynamicPlacementGrid& grid, size_t idx, int64_t dxDir, int64_t dyDir,
                        int64_t maxLen64, double baseSoftPen) {
    bool moved = binarySlideImpl(ctx, ps, idx, dxDir, dyDir, maxLen64, [&](int64_t nx, int64_t ny) {
        return isValidMoveInStateGrid(ctx, ps, grid, idx, ps[idx].oriIdx, nx, ny, maxLen64, baseSoftPen);
    });
    if (moved) grid.update(idx, ps[idx].collBbox);
    return moved;
}

namespace {

struct GlsState {
    const PreparedContext& ctx;
    std::vector<PlacementState> ps;
    int64_t maxLen64 = 0;
    DynamicPlacementGrid grid;
    std::vector<std::vector<std::pair<uint32_t, double>>> adj;
    SparseWeightMap weights;
    std::vector<double> obsPen, softPen, itemRawPen;
    std::vector<size_t> collidingBuf;
    double totalRawPen = 0.0;
    double maxObservedWeight = 1.0;
    int weightUpdateCount = 0;

    GlsState(const PreparedContext& c, std::vector<PlacementState> init, int64_t targetLen)
        : ctx(c), ps(std::move(init)), maxLen64(targetLen) {
        size_t n = ps.size();
        adj.resize(n);
        obsPen.assign(n, 0.0);
        softPen.assign(n, 0.0);
        itemRawPen.assign(n, 0.0);
        collidingBuf.reserve(n);
        recompute();
    }

    static void eraseNeighbor(std::vector<std::pair<uint32_t, double>>& vec, uint32_t target) {
        for (size_t k = 0; k < vec.size(); ++k) {
            if (vec[k].first == target) {
                vec[k] = vec.back();
                vec.pop_back();
                return;
            }
        }
    }

    void recompute() {
        size_t n = ps.size();
        totalRawPen = 0.0;
        for (size_t i = 0; i < n; ++i) {
            adj[i].clear();
            updatePlacementBox(ctx, ps[i]);
            const auto& it = ctx.itemTypes[ps[i].typeIdx];
            obsPen[i] = obstacleCollisionPenalty(ctx, it, it.orientations[ps[i].oriIdx], ps[i].x64, ps[i].y64, &softPen[i]);
            itemRawPen[i] = obsPen[i];
            totalRawPen += obsPen[i];
        }
        grid.build(ps, ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, maxLen64);
        for (size_t i = 0; i < n; ++i) {
            const auto& oriA = ctx.itemTypes[ps[i].typeIdx].orientations[ps[i].oriIdx];
            grid.query(ps[i].collBbox, [&](size_t j) {
                if (j <= i) return;
                const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
                double p = pairCollisionPenalty(ctx, oriA, ps[i].x64, ps[i].y64, oriB, ps[j].x64, ps[j].y64);
                if (p > 0.0) {
                    adj[i].emplace_back(static_cast<uint32_t>(j), p);
                    adj[j].emplace_back(static_cast<uint32_t>(i), p);
                    itemRawPen[i] += p;
                    itemRawPen[j] += p;
                    totalRawPen += p;
                }
            });
        }
        if (totalRawPen < 1e-6) totalRawPen = 0.0;
    }

    double evalMoveWeightedCost(size_t idx, int oriIdx, int64_t nx, int64_t ny,
                                double pruneLimit = 1e30,
                                int64_t* outPushX = nullptr, int64_t* outPushY = nullptr,
                                int64_t* outStrongPx = nullptr, int64_t* outStrongPy = nullptr) const {
        const auto& it = ctx.itemTypes[ps[idx].typeIdx];
        const auto& ori = it.orientations[oriIdx];
        double sp = 0.0, op = obstacleCollisionPenalty(ctx, it, ori, nx, ny, &sp);
        double weighted = op * 2.5 + sp * 0.02;
        const bool needPush = (outPushX != nullptr || outPushY != nullptr ||
                               outStrongPx != nullptr || outStrongPy != nullptr);
        if (!needPush && weighted >= pruneLimit) return weighted;

        IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny, ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
        double sumW = 0.0, gradX = 0.0, gradY = 0.0, bestSingleW = -1.0;
        int overlapCount = 0;
        int64_t strongPx = 0, strongPy = 0;

        grid.queryStoppable(box, [&](size_t j) -> bool {
            if (j == idx) return false;
            const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
            if (needPush) {
                int64_t px = 0, py = 0;
                double p = pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64, &px, &py);
                if (p > 0.0) {
                    double w = weights.get(idx, j);
                    double pw = p * w;
                    weighted += pw;
                    sumW += w;
                    ++overlapCount;
                    gradX += w * static_cast<double>(px);
                    gradY += w * static_cast<double>(py);
                    if (pw > bestSingleW) { bestSingleW = pw; strongPx = px; strongPy = py; }
                }
                return false;
            }
            double p = pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64);
            if (p > 0.0) {
                weighted += p * weights.get(idx, j);
                if (weighted >= pruneLimit) return true;
            }
            return false;
        });

        double scale = (sumW > 0.0) ? (static_cast<double>(overlapCount) / sumW) : 0.0;
        if (outPushX) *outPushX = (sumW > 0.0) ? static_cast<int64_t>(std::llround(gradX * scale)) : 0;
        if (outPushY) *outPushY = (sumW > 0.0) ? static_cast<int64_t>(std::llround(gradY * scale)) : 0;
        if (outStrongPx) *outStrongPx = strongPx;
        if (outStrongPy) *outStrongPy = strongPy;
        return weighted;
    }

    void commitMove(size_t idx, int oriIdx, int64_t nx, int64_t ny) {
        const uint32_t uIdx = static_cast<uint32_t>(idx);
        for (const auto& edge : adj[idx]) {
            size_t j = edge.first;
            double oldP = edge.second;
            eraseNeighbor(adj[j], uIdx);
            itemRawPen[j] = adj[j].empty() ? obsPen[j] : std::max(obsPen[j], itemRawPen[j] - oldP);
            totalRawPen -= oldP;
        }
        adj[idx].clear();

        ps[idx].oriIdx = oriIdx; ps[idx].x64 = nx; ps[idx].y64 = ny;
        updatePlacementBox(ctx, ps[idx]);
        grid.update(idx, ps[idx].collBbox);

        const auto& it = ctx.itemTypes[ps[idx].typeIdx];
        const auto& ori = it.orientations[oriIdx];
        totalRawPen -= obsPen[idx];
        obsPen[idx] = obstacleCollisionPenalty(ctx, it, ori, nx, ny, &softPen[idx]);
        totalRawPen += obsPen[idx];
        itemRawPen[idx] = obsPen[idx];

        grid.query(ps[idx].collBbox, [&](size_t j) {
            if (j == idx) return;
            const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
            double newP = pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64);
            if (newP > 0.0) {
                adj[idx].emplace_back(static_cast<uint32_t>(j), newP);
                adj[j].emplace_back(uIdx, newP);
                itemRawPen[idx] += newP;
                itemRawPen[j] += newP;
                totalRawPen += newP;
            }
        });
        if (adj[idx].empty() && obsPen[idx] <= 0.0) itemRawPen[idx] = 0.0;
        if (totalRawPen < 1e-6) totalRawPen = 0.0;
    }

    void updateGlsWeights() {
        double maxUtil = 0.0;
        for (size_t i = 0; i < adj.size(); ++i) {
            for (const auto& e : adj[i]) {
                if (e.first <= i) continue;
                double w = weights.get(i, e.first);
                maxUtil = std::max(maxUtil, e.second / w);
            }
        }
        if (maxUtil <= 0.0) return;
        for (size_t i = 0; i < adj.size(); ++i) {
            for (const auto& e : adj[i]) {
                if (e.first <= i) continue;
                double w = weights.get(i, e.first);
                if ((e.second / w) >= maxUtil * 0.65) {
                    maxObservedWeight = std::max(maxObservedWeight, weights.add(i, e.first, 1.0));
                }
            }
        }
        if (maxObservedWeight > 64.0) {
            weights.decay(0.85);
            weightUpdateCount = 0;
            maxObservedWeight = 1.0 + (maxObservedWeight - 1.0) * 0.85;
        }
    }
};

template <typename Fn>
void forEachNfpClosestPoint(const NfpEntry& entry, int64_t ox, int64_t oy,
                            int64_t curX, int64_t curY, Fn&& onPoint) {
    for (const auto& ring : entry.paths) {
        size_t rn = ring.size();
        if (rn < 2) continue;
        int64_t bestDistSq = std::numeric_limits<int64_t>::max();
        int64_t bestPx = curX, bestPy = curY;
        size_t bestEdge = 0;
        for (size_t k = 0; k < rn; ++k) {
            const auto& a = ring[k];
            const auto& b = ring[(k + 1) % rn];
            double ax = static_cast<double>(a.x + ox), ay = static_cast<double>(a.y + oy);
            double bx = static_cast<double>(b.x + ox), by = static_cast<double>(b.y + oy);
            double dx = bx - ax, dy = by - ay, lenSq = dx * dx + dy * dy;
            double t = lenSq > 1.0 ? std::clamp(((curX - ax) * dx + (curY - ay) * dy) / lenSq, 0.0, 1.0) : 0.0;
            int64_t px = static_cast<int64_t>(std::llround(ax + t * dx));
            int64_t py = static_cast<int64_t>(std::llround(ay + t * dy));
            int64_t dSq = (px - curX) * (px - curX) + (py - curY) * (py - curY);
            if (dSq < bestDistSq) { bestDistSq = dSq; bestPx = px; bestPy = py; bestEdge = k; }
        }
        onPoint(bestPx, bestPy);
        const auto& ea = ring[bestEdge];
        const auto& eb = ring[(bestEdge + 1) % rn];
        onPoint(ea.x + ox, ea.y + oy);
        onPoint(eb.x + ox, eb.y + oy);
        onPoint((ea.x + eb.x) / 2 + ox, (ea.y + eb.y) / 2 + oy);
    }
}

bool tryNfpEscapeMove(const PreparedContext& ctx, GlsState& gls, size_t idx,
                      int64_t targetLen64, NfpCache& nfp, std::mt19937_64& rng) {
    int ti = gls.ps[idx].typeIdx;
    const auto& item = ctx.itemTypes[ti];
    int numOri = static_cast<int>(item.orientations.size());
    int startRot = static_cast<int>(rng() % numOri);

    bool foundAny = false;
    int bestO = gls.ps[idx].oriIdx;
    int64_t bestX = gls.ps[idx].x64, bestY = gls.ps[idx].y64;
    double bestCost = gls.evalMoveWeightedCost(idx, bestO, bestX, bestY);

    int fixedDeg = resolveGroupFixedAngle(ctx, gls.ps, idx, ti);
    for (int rOff = 0; rOff < numOri && bestCost > 1e-6; ++rOff) {
        int oi = (startRot + rOff) % numOri;
        const auto& ori = item.orientations[oi];
        if (fixedDeg >= 0 && normAngleDeg(ori.angleDeg) != fixedDeg) continue;
        int64_t minX, maxX, minY, maxY;
        if (!oriDomainBounds(ctx, item, ori, targetLen64, minX, maxX, minY, maxY)) continue;

        auto baseFeasible = nfp.getStaticIfp(ti, oi, true);
        if (baseFeasible.empty()) continue;

        int64_t winX0 = minX, winX1 = maxX, winY0 = minY, winY1 = maxY;
        if (gls.ps.size() > 60) {
            int64_t padX = std::max<int64_t>(ori.width64 * 2, 12000);
            int64_t padY = std::max<int64_t>(ori.height64 * 2, 12000);
            winX0 = std::max(minX, gls.ps[idx].x64 - padX);
            winX1 = std::min(maxX, gls.ps[idx].x64 + padX);
            winY0 = std::max(minY, gls.ps[idx].y64 - padY);
            winY1 = std::min(maxY, gls.ps[idx].y64 + padY);
            if (winX1 <= winX0 || winY1 <= winY0) { winX0 = minX; winX1 = maxX; winY0 = minY; winY1 = maxY; }
        }
        auto feasible = Clipper2Lib::Intersect(baseFeasible, {rectPath64(winX0, winY0, winX1, winY1)}, Clipper2Lib::FillRule::NonZero);
        if (feasible.empty() && (winX0 > minX || winX1 < maxX || winY0 > minY || winY1 < maxY)) {
            winX0 = minX; winX1 = maxX; winY0 = minY; winY1 = maxY;
            feasible = Clipper2Lib::Intersect(baseFeasible, {rectPath64(minX, minY, maxX, maxY)}, Clipper2Lib::FillRule::NonZero);
        }
        if (feasible.empty()) continue;

        IRect fBox{winX0, winY0, winX1, winY1};
        IRect qBox{fBox.minX + ori.collBbox.minX - 10, fBox.minY + ori.collBbox.minY - 10,
                   fBox.maxX + ori.collBbox.maxX + 10, fBox.maxY + ori.collBbox.maxY + 10};
        Clipper2Lib::Paths64 forbid;
        gls.grid.query(qBox, [&](size_t j) {
            if (j == idx) return;
            const auto& pj = gls.ps[j];
            const auto& entry = nfp.getOuterNfpEntry(pj.typeIdx, pj.oriIdx, ti, oi);
            if (entry.paths.empty()) return;
            IRect tBox{entry.totalBbox.minX + pj.x64, entry.totalBbox.minY + pj.y64,
                       entry.totalBbox.maxX + pj.x64, entry.totalBbox.maxY + pj.y64};
            if (!tBox.intersects(fBox, 2)) return;
            for (size_t ri = 0; ri < entry.paths.size(); ++ri) {
                const auto& rb = entry.ringBboxes[ri];
                IRect rBox{rb.minX + pj.x64, rb.minY + pj.y64, rb.maxX + pj.x64, rb.maxY + pj.y64};
                if (rBox.intersects(fBox, 2)) forbid.push_back(Clipper2Lib::TranslatePath(entry.paths[ri], pj.x64, pj.y64));
            }
        });
        if (!forbid.empty()) feasible = Clipper2Lib::Difference(feasible, forbid, Clipper2Lib::FillRule::NonZero);

        for (const auto& ring : feasible) {
            size_t step = std::max<size_t>(1, ring.size() / 16);
            for (size_t vi = 0; vi < ring.size(); vi += step) {
                for (int dx = -1; dx <= 1; ++dx) {
                    int64_t cx = snapCoordI64(item, ori, ring[vi].x + dx, true, minX, maxX);
                    int64_t cy = snapCoordI64(item, ori, ring[vi].y, false, minY, maxY);
                    if (!isPlacementDomainFeasible(ctx, item, ori, cx, cy)) continue;
                    double c = gls.evalMoveWeightedCost(idx, oi, cx, cy, bestCost - 1e-6);
                    if (c < bestCost - 1e-6) { bestCost = c; bestO = oi; bestX = cx; bestY = cy; foundAny = true; }
                }
            }
        }
    }
    if (foundAny) gls.commitMove(idx, bestO, bestX, bestY);
    return foundAny;
}

} // namespace

bool isTimedOut(const PreparedContext& ctx, int marginMs) { return std::chrono::steady_clock::now() + std::chrono::milliseconds(marginMs) >= ctx.deadline; }
double computeSolutionArea(const PreparedContext& ctx, const std::vector<PlacementState>& ps) {
    double a = 0.0; for (const auto& p : ps) a += ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactAreaMm2; return a;
}
int64_t computeUsedLength64(const PreparedContext& ctx, const std::vector<PlacementState>& ps) {
    int64_t len = 0; for (const auto& p : ps) len = std::max(len, p.y64 + ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactBbox.maxY); return len;
}
void compactDirectionalCorner(const PreparedContext& ctx, std::vector<PlacementState>& placements,
                              int64_t maxLength64, int64_t dxMain, int64_t dyMain,
                              std::chrono::steady_clock::time_point deadline) {
    if (placements.empty()) return;
    for (auto& p : placements) updatePlacementBox(ctx, p);
    const bool useGrid = (placements.size() >= 16);
    DynamicPlacementGrid grid;
    if (useGrid) grid.build(placements, ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, maxLength64);

    std::vector<size_t> order(placements.size());
    std::iota(order.begin(), order.end(), 0);
    const int64_t dirs[4][2] = {{0, dyMain}, {dxMain, 0}, {dxMain, dyMain}, {-dxMain, dyMain}};
    for (int pass = 0; pass < 8 && !ctx.shouldStopAt(deadline); ++pass) {
        bool anyMoved = false;
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            return (pass % 2 == 0) ? (dyMain < 0 ? placements[a].y64 < placements[b].y64 : placements[a].y64 > placements[b].y64)
                                   : (dxMain < 0 ? placements[a].x64 < placements[b].x64 : placements[a].x64 > placements[b].x64);
        });
        for (int d = 0; d < 4 && !ctx.shouldStopAt(deadline); ++d)
            for (size_t idx : order) {
                const auto& item = ctx.itemTypes[placements[idx].typeIdx]; double sp = 0.0;
                obstacleCollisionPenalty(ctx, item, item.orientations[placements[idx].oriIdx], placements[idx].x64, placements[idx].y64, &sp);
                bool moved = useGrid ? binarySlideOneGrid(ctx, placements, grid, idx, dirs[d][0], dirs[d][1], maxLength64, sp)
                                     : binarySlideOne(ctx, placements, idx, dirs[d][0], dirs[d][1], maxLength64, sp);
                if (moved) anyMoved = true;
            }
        if (!anyMoved) break;
    }
}
void compactDirectional(const PreparedContext& ctx, std::vector<PlacementState>& placements,
                        int64_t maxLength64, std::chrono::steady_clock::time_point deadline) {
    compactDirectionalCorner(ctx, placements, maxLength64, ctx.req.preferRight ? 1 : -1, ctx.req.preferBottom ? 1 : -1, deadline);
}

bool tryResolveOverlapGls(const PreparedContext& ctx, std::vector<PlacementState>& ioPlacements,
                          int64_t targetLen64, uint64_t seed,
                          std::chrono::steady_clock::time_point deadline, NfpCache* nfpOpt) {
    GlsState gls(ctx, ioPlacements, targetLen64);
    if (gls.totalRawPen <= 0.0) { ioPlacements = std::move(gls.ps); return true; }
    std::mt19937_64 rng(seed);
    size_t n = gls.ps.size();
    int stagnant = 0, escapeCooldown = 0;
    double bestRawPen = gls.totalRawPen;

    for (int iter = 0; iter < 30000 && !ctx.shouldStopAt(deadline); ++iter) {
        if (gls.totalRawPen <= 0.0) { ioPlacements = std::move(gls.ps); return true; }
        auto& colliding = gls.collidingBuf;
        colliding.clear();
        for (size_t i = 0; i < n; ++i) if (gls.itemRawPen[i] > 0.0) colliding.push_back(i);
        if (colliding.empty()) { ioPlacements = std::move(gls.ps); return true; }

        size_t idx = (colliding.size() > 1 && rng() % 3 == 0)
            ? *std::max_element(colliding.begin(), colliding.end(), [&](size_t a, size_t b) { return gls.itemRawPen[a] < gls.itemRawPen[b]; })
            : colliding[rng() % colliding.size()];

        const auto& item = ctx.itemTypes[gls.ps[idx].typeIdx];
        int fixedDeg = resolveGroupFixedAngle(ctx, gls.ps, idx, gls.ps[idx].typeIdx);
        int curOri = gls.ps[idx].oriIdx, bestOri = curOri;
        int64_t curX = gls.ps[idx].x64, curY = gls.ps[idx].y64, bestX = curX, bestY = curY;
        int64_t gradPx = 0, gradPy = 0, strongPx = 0, strongPy = 0;
        double curW = gls.evalMoveWeightedCost(idx, curOri, curX, curY, 1e30, &gradPx, &gradPy, &strongPx, &strongPy);
        double bestW = curW;

        auto testCand = [&](int oIdx, int64_t cx, int64_t cy) {
            const auto& ori = item.orientations[oIdx];
            if (fixedDeg >= 0 && normAngleDeg(ori.angleDeg) != fixedDeg) return;
            int64_t minX, maxX, minY, maxY;
            if (!oriDomainBounds(ctx, item, ori, targetLen64, minX, maxX, minY, maxY)) return;
            int64_t sx = snapCoordI64(item, ori, cx, true, minX, maxX);
            int64_t sy = snapCoordI64(item, ori, cy, false, minY, maxY);
            if (bestW <= 1e-6 && sy >= bestY) return;
            if (!isPlacementDomainFeasible(ctx, item, ori, sx, sy)) return;
            double w = gls.evalMoveWeightedCost(idx, oIdx, sx, sy, bestW + 1e-6);
            if (w < bestW - 1e-6 || (std::abs(w - bestW) <= 1e-6 && sy < bestY)) {
                bestW = w; bestOri = oIdx; bestX = sx; bestY = sy;
            }
        };

        if (gradPx != 0 || gradPy != 0) {
            testCand(curOri, curX + gradPx, curY + gradPy);
            testCand(curOri, curX + gradPx * 2, curY + gradPy * 2);
            testCand(curOri, curX + gradPx / 2, curY + gradPy / 2);
            testCand(curOri, curX + gradPx * 135 / 100, curY + gradPy * 135 / 100);
            if (stagnant >= 2 && bestW > 1e-6) {
                testCand(curOri, curX - gradPy / 2, curY + gradPx / 2);
                testCand(curOri, curX + gradPy / 2, curY - gradPx / 2);
            }
        }
        if (stagnant >= 2 && (strongPx != gradPx || strongPy != gradPy) && (strongPx != 0 || strongPy != 0) && bestW > 1e-6) {
            testCand(curOri, curX + strongPx, curY + strongPy);
            testCand(curOri, curX + strongPx * 135 / 100, curY + strongPy * 135 / 100);
            testCand(curOri, curX + strongPx / 2, curY + strongPy / 2);
        }

        if (nfpOpt && !gls.adj[idx].empty()) {
            int nbrChecked = 0;
            int numRot = static_cast<int>(item.orientations.size());
            for (const auto& edge : gls.adj[idx]) {
                const auto& pj = gls.ps[edge.first];
                for (int rStep = 0; rStep < std::min(numRot, 2); ++rStep) {
                    int tryOri = (curOri + rStep) % numRot;
                    if (fixedDeg >= 0 && normAngleDeg(item.orientations[tryOri].angleDeg) != fixedDeg) continue;
                    const auto& entry = nfpOpt->getOuterNfpEntry(pj.typeIdx, pj.oriIdx, gls.ps[idx].typeIdx, tryOri);
                    forEachNfpClosestPoint(entry, pj.x64, pj.y64, curX, curY, [&](int64_t sx, int64_t sy) {
                        testCand(tryOri, sx, sy);
                    });
                }
                if (++nbrChecked >= 3) break;
            }
        }

        static constexpr int64_t STEPS[] = {15, 60, 220, 800, 2400, 6500, 15000};
        for (int64_t d : STEPS) {
            testCand(curOri, curX - d, curY); testCand(curOri, curX + d, curY);
            testCand(curOri, curX, curY - d); testCand(curOri, curX, curY + d);
        }
        if (stagnant >= 2 && bestW > 1e-6) {
            int64_t penStep = static_cast<int64_t>(std::llround(std::sqrt(std::max(1.0, gls.itemRawPen[idx]))));
            if (penStep >= 100 && penStep <= 20000) {
                testCand(curOri, curX - penStep, curY); testCand(curOri, curX + penStep, curY);
                testCand(curOri, curX, curY - penStep); testCand(curOri, curX, curY + penStep);
            }
        }

        int numRot = static_cast<int>(item.orientations.size());
        for (int r = 0; r < numRot; ++r) if (r != curOri) testCand(r, curX, curY);

        int samples = (stagnant > 8) ? 28 : 16;
        for (int k = 0; k < samples; ++k) {
            int ro = (fixedDeg >= 0) ? curOri : static_cast<int>(rng() % numRot);
            int64_t minX, maxX, minY, maxY;
            if (!oriDomainBounds(ctx, item, item.orientations[ro], targetLen64, minX, maxX, minY, maxY)) continue;
            if (k < samples * 3 / 4) {
                int64_t rad = 35000;
                testCand(ro, curX + static_cast<int64_t>(rng() % static_cast<uint64_t>(2 * rad + 1)) - rad,
                             curY + static_cast<int64_t>(rng() % static_cast<uint64_t>(2 * rad + 1)) - rad);
            } else {
                testCand(ro, minX + static_cast<int64_t>(rng() % static_cast<uint64_t>(maxX - minX + 1)),
                             minY + static_cast<int64_t>(rng() % static_cast<uint64_t>(maxY - minY + 1)));
            }
        }

        if (bestW < curW - 1e-6) {
            gls.commitMove(idx, bestOri, bestX, bestY);
            if (gls.totalRawPen < bestRawPen - 1e-6) { bestRawPen = gls.totalRawPen; stagnant = 0; }
            else ++stagnant;
        } else {
            bool swapped = false;
            if (n >= 2) {
                size_t j = rng() % n;
                if (j != idx) {
                    const auto& itemJ = ctx.itemTypes[gls.ps[j].typeIdx];
                    const auto& oriI = item.orientations[curOri], &oriJ = itemJ.orientations[gls.ps[j].oriIdx];
                    int64_t minXI, maxXI, minYI, maxYI, minXJ, maxXJ, minYJ, maxYJ;
                    if (oriDomainBounds(ctx, item, oriI, targetLen64, minXI, maxXI, minYI, maxYI) &&
                        oriDomainBounds(ctx, itemJ, oriJ, targetLen64, minXJ, maxXJ, minYJ, maxYJ)) {
                        int64_t jx = gls.ps[j].x64, jy = gls.ps[j].y64;
                        int64_t nxI = snapCoordI64(item, oriI, jx, true, minXI, maxXI), nyI = snapCoordI64(item, oriI, jy, false, minYI, maxYI);
                        int64_t nxJ = snapCoordI64(itemJ, oriJ, curX, true, minXJ, maxXJ), nyJ = snapCoordI64(itemJ, oriJ, curY, false, minYJ, maxYJ);
                        if (isPlacementDomainFeasible(ctx, item, oriI, nxI, nyI) &&
                            isPlacementDomainFeasible(ctx, itemJ, oriJ, nxJ, nyJ)) {
                            double oldSum = gls.itemRawPen[idx] + gls.itemRawPen[j];
                            gls.commitMove(idx, curOri, nxI, nyI); gls.commitMove(j, gls.ps[j].oriIdx, nxJ, nyJ);
                            if (gls.itemRawPen[idx] + gls.itemRawPen[j] < oldSum - 1e-6) {
                                swapped = true;
                                if (gls.totalRawPen < bestRawPen - 1e-6) { bestRawPen = gls.totalRawPen; stagnant = 0; }
                            } else {
                                gls.commitMove(idx, curOri, curX, curY); gls.commitMove(j, gls.ps[j].oriIdx, jx, jy);
                            }
                        }
                    }
                }
            }
            if (!swapped) ++stagnant;
        }

        if (stagnant >= 8) {
            if (nfpOpt && colliding.size() <= 8 && n <= 96 && (n <= 60 || (escapeCooldown++ % 3 == 0)) &&
                tryNfpEscapeMove(ctx, gls, idx, targetLen64, *nfpOpt, rng)) {
                if (gls.totalRawPen < bestRawPen - 1e-6) bestRawPen = gls.totalRawPen;
                stagnant = 0; continue;
            }
            gls.updateGlsWeights();
            size_t pIdx = colliding[rng() % colliding.size()];
            const auto& pItem = ctx.itemTypes[gls.ps[pIdx].typeIdx];
            int fixedP = resolveGroupFixedAngle(ctx, gls.ps, pIdx, gls.ps[pIdx].typeIdx);
            int ro = (fixedP >= 0) ? gls.ps[pIdx].oriIdx : static_cast<int>(rng() % pItem.orientations.size());
            const auto& ori = pItem.orientations[ro];
            int64_t minX, maxX, minY, maxY;
            if (oriDomainBounds(ctx, pItem, ori, targetLen64, minX, maxX, minY, maxY)) {
                int64_t rx = snapCoordI64(pItem, ori, minX + static_cast<int64_t>(rng() % static_cast<uint64_t>(maxX - minX + 1)), true, minX, maxX);
                int64_t ry = snapCoordI64(pItem, ori, minY + static_cast<int64_t>(rng() % static_cast<uint64_t>(maxY - minY + 1)), false, minY, maxY);
                if (isPlacementDomainFeasible(ctx, pItem, ori, rx, ry)) gls.commitMove(pIdx, ro, rx, ry);
            }
            stagnant = 0;
        }
    }
    if (gls.totalRawPen <= 0.0) { ioPlacements = std::move(gls.ps); return true; }
    return false;
}

} // namespace cutkernel::irregular
