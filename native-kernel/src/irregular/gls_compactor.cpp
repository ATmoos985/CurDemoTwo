#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>

namespace cutkernel::irregular {

namespace {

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

bool oriDomainBounds(const PreparedItemType& item, const PreparedOri& ori, int64_t maxLen64,
                     int64_t& minX, int64_t& maxX, int64_t& minY, int64_t& maxY) {
    minX = item.minX64 - ori.exactBbox.minX; maxX = item.maxX64 - ori.exactBbox.maxX;
    minY = -ori.exactBbox.minY; maxY = maxLen64 - ori.exactBbox.maxY;
    return maxX >= minX && maxY >= minY;
}

bool isValidMoveInState(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                        size_t idx, int oriIdx, int64_t nx, int64_t ny,
                        int64_t maxLen64, double maxSoftPen) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    const auto& ori = item.orientations[oriIdx];
    if (nx + ori.exactBbox.minX < item.minX64 || nx + ori.exactBbox.maxX > item.maxX64 ||
        ny + ori.exactBbox.minY < 0 || ny + ori.exactBbox.maxY > maxLen64 ||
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

bool binarySlideOne(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                    size_t idx, int64_t dxDir, int64_t dyDir, int64_t maxLen64, double baseSoftPen) {
    const auto& item = ctx.itemTypes[ps[idx].typeIdx];
    const auto& ori = item.orientations[ps[idx].oriIdx];
    if ((dxDir != 0 && item.patternMatchX) || (dyDir != 0 && item.patternMatchY)) {
        int64_t stepP = toI64((dyDir != 0 && item.patternMatchY) ? item.patternPeriodY : item.patternPeriodX);
        if (stepP <= 0) return false;
        bool moved = false;
        while (isValidMoveInState(ctx, ps, idx, ps[idx].oriIdx,
                ps[idx].x64 + dxDir * stepP, ps[idx].y64 + dyDir * stepP, maxLen64, baseSoftPen)) {
            ps[idx].x64 += dxDir * stepP; ps[idx].y64 += dyDir * stepP;
            updatePlacementBox(ctx, ps[idx]); moved = true;
        }
        return moved;
    }

    int64_t maxStep = 0;
    if (dxDir < 0) maxStep = (ps[idx].x64 + ori.exactBbox.minX) - item.minX64;
    else if (dxDir > 0) maxStep = item.maxX64 - (ps[idx].x64 + ori.exactBbox.maxX);
    if (dyDir < 0) {
        int64_t my = ps[idx].y64 + ori.exactBbox.minY;
        maxStep = (dxDir == 0) ? my : std::min(maxStep, my);
    } else if (dyDir > 0) {
        int64_t my = maxLen64 - (ps[idx].y64 + ori.exactBbox.maxY);
        maxStep = (dxDir == 0) ? my : std::min(maxStep, my);
    }
    if (maxStep <= 1) return false;

    if (isValidMoveInState(ctx, ps, idx, ps[idx].oriIdx,
            ps[idx].x64 + dxDir * maxStep, ps[idx].y64 + dyDir * maxStep, maxLen64, baseSoftPen)) {
        ps[idx].x64 += dxDir * maxStep; ps[idx].y64 += dyDir * maxStep;
        updatePlacementBox(ctx, ps[idx]); return true;
    }
    int64_t lo = 0, probe = 1;
    while (probe <= maxStep && isValidMoveInState(ctx, ps, idx, ps[idx].oriIdx,
            ps[idx].x64 + dxDir * probe, ps[idx].y64 + dyDir * probe, maxLen64, baseSoftPen)) {
        lo = probe; probe *= 2;
    }
    int64_t hi = std::min(maxStep, probe);
    while (lo + 1 < hi) {
        int64_t mid = lo + (hi - lo) / 2;
        if (isValidMoveInState(ctx, ps, idx, ps[idx].oriIdx,
                ps[idx].x64 + dxDir * mid, ps[idx].y64 + dyDir * mid, maxLen64, baseSoftPen)) lo = mid;
        else hi = mid;
    }
    if (lo <= 0) return false;
    ps[idx].x64 += dxDir * lo; ps[idx].y64 += dyDir * lo;
    updatePlacementBox(ctx, ps[idx]); return true;
}

struct GlsState {
    const PreparedContext& ctx;
    std::vector<PlacementState> ps;
    int64_t maxLen64 = 0;
    std::vector<double> pairPen, pairWeight, obsPen, softPen, itemRawPen;
    double totalRawPen = 0.0;

    GlsState(const PreparedContext& c, std::vector<PlacementState> init, int64_t targetLen)
        : ctx(c), ps(std::move(init)), maxLen64(targetLen) {
        size_t n = ps.size();
        pairPen.assign(n * n, 0.0); pairWeight.assign(n * n, 1.0);
        obsPen.assign(n, 0.0); softPen.assign(n, 0.0); itemRawPen.assign(n, 0.0);
        recompute();
    }

    void recompute() {
        size_t n = ps.size();
        std::fill(pairPen.begin(), pairPen.end(), 0.0);
        std::fill(itemRawPen.begin(), itemRawPen.end(), 0.0);
        totalRawPen = 0.0;
        for (size_t i = 0; i < n; ++i) {
            updatePlacementBox(ctx, ps[i]);
            const auto& it = ctx.itemTypes[ps[i].typeIdx];
            obsPen[i] = obstacleCollisionPenalty(ctx, it, it.orientations[ps[i].oriIdx], ps[i].x64, ps[i].y64, &softPen[i]);
            itemRawPen[i] += obsPen[i]; totalRawPen += obsPen[i];
        }
        for (size_t i = 0; i < n; ++i) {
            const auto& oriA = ctx.itemTypes[ps[i].typeIdx].orientations[ps[i].oriIdx];
            for (size_t j = i + 1; j < n; ++j) {
                const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
                double p = pairCollisionPenalty(ctx, oriA, ps[i].x64, ps[i].y64, oriB, ps[j].x64, ps[j].y64);
                pairPen[i * n + j] = pairPen[j * n + i] = p;
                itemRawPen[i] += p; itemRawPen[j] += p; totalRawPen += p;
            }
        }
    }

    double evalMoveWeightedCost(size_t idx, int oriIdx, int64_t nx, int64_t ny,
                                int64_t* outPushX = nullptr, int64_t* outPushY = nullptr) const {
        const auto& it = ctx.itemTypes[ps[idx].typeIdx];
        const auto& ori = it.orientations[oriIdx];
        double sp = 0.0, op = obstacleCollisionPenalty(ctx, it, ori, nx, ny, &sp);
        double weighted = op * 2.5 + sp * 0.02;
        IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny, ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
        size_t n = ps.size();
        int64_t sumPx = 0, sumPy = 0;
        for (size_t j = 0; j < n; ++j) {
            if (j == idx || !box.intersects(ps[j].collBbox, 0)) continue;
            const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
            int64_t px = 0, py = 0;
            double p = pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64, &px, &py);
            if (p > 0.0) { weighted += p * pairWeight[idx * n + j]; sumPx += px; sumPy += py; }
        }
        if (outPushX) *outPushX = sumPx;
        if (outPushY) *outPushY = sumPy;
        return weighted;
    }

    void commitMove(size_t idx, int oriIdx, int64_t nx, int64_t ny) {
        size_t n = ps.size();
        ps[idx].oriIdx = oriIdx; ps[idx].x64 = nx; ps[idx].y64 = ny;
        updatePlacementBox(ctx, ps[idx]);
        const auto& it = ctx.itemTypes[ps[idx].typeIdx];
        const auto& ori = it.orientations[oriIdx];
        totalRawPen -= obsPen[idx];
        obsPen[idx] = obstacleCollisionPenalty(ctx, it, ori, nx, ny, &softPen[idx]);
        totalRawPen += obsPen[idx]; itemRawPen[idx] = obsPen[idx];
        for (size_t j = 0; j < n; ++j) {
            if (j == idx) continue;
            double oldP = pairPen[idx * n + j];
            itemRawPen[j] -= oldP; totalRawPen -= oldP;
            const auto& oriB = ctx.itemTypes[ps[j].typeIdx].orientations[ps[j].oriIdx];
            double newP = pairCollisionPenalty(ctx, ori, nx, ny, oriB, ps[j].x64, ps[j].y64);
            pairPen[idx * n + j] = pairPen[j * n + idx] = newP;
            itemRawPen[idx] += newP; itemRawPen[j] += newP; totalRawPen += newP;
        }
        if (totalRawPen < 1e-6) totalRawPen = 0.0;
    }

    void updateGlsWeights() {
        size_t n = ps.size();
        double maxW = 0.0;
        for (size_t i = 0; i < n; ++i)
            for (size_t j = i + 1; j < n; ++j)
                if (pairPen[i * n + j] > 0.0) maxW = std::max(maxW, pairPen[i * n + j] / pairWeight[i * n + j]);
        if (maxW <= 0.0) return;
        for (size_t i = 0; i < n; ++i)
            for (size_t j = i + 1; j < n; ++j) {
                double p = pairPen[i * n + j];
                if (p > 0.0 && (p / pairWeight[i * n + j]) >= maxW * 0.65) {
                    pairWeight[i * n + j] += 1.0; pairWeight[j * n + i] += 1.0;
                }
            }
    }
};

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

    for (int rOff = 0; rOff < numOri; ++rOff) {
        int oi = (startRot + rOff) % numOri;
        const auto& ori = item.orientations[oi];
        int64_t minX, maxX, minY, maxY;
        if (!oriDomainBounds(item, ori, targetLen64, minX, maxX, minY, maxY)) continue;

        auto feasible = nfp.getStaticIfp(ti, oi, true);
        if (feasible.empty()) continue;
        feasible = Clipper2Lib::Intersect(feasible, {rectPath64(minX, minY, maxX, maxY)}, Clipper2Lib::FillRule::NonZero);
        if (feasible.empty()) continue;

        Clipper2Lib::Paths64 forbid;
        for (size_t j = 0; j < gls.ps.size(); ++j) {
            if (j == idx) continue;
            const auto& pj = gls.ps[j];
            for (const auto& ring : nfp.getOuterNfp(pj.typeIdx, pj.oriIdx, ti, oi))
                forbid.push_back(Clipper2Lib::TranslatePath(ring, pj.x64, pj.y64));
        }
        if (!forbid.empty()) feasible = Clipper2Lib::Difference(feasible, forbid, Clipper2Lib::FillRule::NonZero);

        for (const auto& ring : feasible) {
            size_t step = std::max<size_t>(1, ring.size() / 16);
            for (size_t vi = 0; vi < ring.size(); vi += step) {
                for (int dx = -1; dx <= 1; ++dx) {
                    int64_t cx = snapCoordI64(item, ori, ring[vi].x + dx, true, minX, maxX);
                    int64_t cy = snapCoordI64(item, ori, ring[vi].y, false, minY, maxY);
                    if (!isPlacementDomainFeasible(ctx, item, ori, cx, cy)) continue;
                    double c = gls.evalMoveWeightedCost(idx, oi, cx, cy);
                    if (c < bestCost - 1e-6) { bestCost = c; bestO = oi; bestX = cx; bestY = cy; foundAny = true; }
                }
            }
        }
    }
    if (foundAny) gls.commitMove(idx, bestO, bestX, bestY);
    return foundAny;
}

std::pair<int64_t, int64_t> pickSparseWindowCenter(const PreparedContext& ctx,
                                                   const std::vector<PlacementState>& placed,
                                                   std::mt19937_64& rng) {
    constexpr int GX = 6, GY = 8;
    int64_t cw = std::max<int64_t>(100, ctx.matW64 / GX), ch = std::max<int64_t>(100, ctx.matH64 / GY);
    double cellFill[GX * GY] = {0.0};
    for (const auto& p : placed) {
        int gx0 = std::clamp<int>(static_cast<int>(p.exactBbox.minX / cw), 0, GX - 1);
        int gx1 = std::clamp<int>(static_cast<int>(p.exactBbox.maxX / cw), 0, GX - 1);
        int gy0 = std::clamp<int>(static_cast<int>(p.exactBbox.minY / ch), 0, GY - 1);
        int gy1 = std::clamp<int>(static_cast<int>(p.exactBbox.maxY / ch), 0, GY - 1);
        double partA = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactAreaMm2
                     / std::max(1, (gx1 - gx0 + 1) * (gy1 - gy0 + 1));
        for (int gy = gy0; gy <= gy1; ++gy)
            for (int gx = gx0; gx <= gx1; ++gx) cellFill[gy * GX + gx] += partA;
    }
    std::vector<std::pair<double, int>> cells;
    for (int i = 0; i < GX * GY; ++i) {
        Clipper2Lib::Point64 c((i % GX) * cw + cw / 2, (i / GX) * ch + ch / 2);
        if (ctx.isRectMaterial || Clipper2Lib::PointInPolygon(c, ctx.matOuter) != Clipper2Lib::PointInPolygonResult::IsOutside)
            cells.emplace_back(cellFill[i], i);
    }
    if (cells.empty()) return {ctx.matW64 / 2, ctx.matH64 / 2};
    std::sort(cells.begin(), cells.end());
    int ci = cells[rng() % std::min<size_t>(cells.size(), 6)].second;
    return {(ci % GX) * cw + cw / 2, (ci / GX) * ch + ch / 2};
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
    std::vector<size_t> order(placements.size());
    std::iota(order.begin(), order.end(), 0);
    const int64_t dirs[4][2] = {{0, dyMain}, {dxMain, 0}, {dxMain, dyMain}, {-dxMain, dyMain}};
    for (int pass = 0; pass < 8 && std::chrono::steady_clock::now() < deadline; ++pass) {
        bool anyMoved = false;
        std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
            return (pass % 2 == 0) ? (dyMain < 0 ? placements[a].y64 < placements[b].y64 : placements[a].y64 > placements[b].y64)
                                   : (dxMain < 0 ? placements[a].x64 < placements[b].x64 : placements[a].x64 > placements[b].x64);
        });
        for (int d = 0; d < 4 && std::chrono::steady_clock::now() < deadline; ++d)
            for (size_t idx : order) {
                const auto& item = ctx.itemTypes[placements[idx].typeIdx]; double sp = 0.0;
                obstacleCollisionPenalty(ctx, item, item.orientations[placements[idx].oriIdx], placements[idx].x64, placements[idx].y64, &sp);
                if (binarySlideOne(ctx, placements, idx, dirs[d][0], dirs[d][1], maxLength64, sp)) anyMoved = true;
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
    int stagnant = 0;
    double bestRawPen = gls.totalRawPen;

    for (int iter = 0; iter < 30000 && std::chrono::steady_clock::now() < deadline; ++iter) {
        if (gls.totalRawPen <= 0.0) { ioPlacements = std::move(gls.ps); return true; }
        std::vector<size_t> colliding;
        for (size_t i = 0; i < n; ++i) if (gls.itemRawPen[i] > 0.0) colliding.push_back(i);
        if (colliding.empty()) { ioPlacements = std::move(gls.ps); return true; }

        size_t idx = (colliding.size() > 1 && rng() % 3 == 0)
            ? *std::max_element(colliding.begin(), colliding.end(), [&](size_t a, size_t b) { return gls.itemRawPen[a] < gls.itemRawPen[b]; })
            : colliding[rng() % colliding.size()];

        const auto& item = ctx.itemTypes[gls.ps[idx].typeIdx];
        int curOri = gls.ps[idx].oriIdx, bestOri = curOri;
        int64_t curX = gls.ps[idx].x64, curY = gls.ps[idx].y64, bestX = curX, bestY = curY;
        int64_t pushX = 0, pushY = 0;
        double curW = gls.evalMoveWeightedCost(idx, curOri, curX, curY, &pushX, &pushY), bestW = curW;

        auto testCand = [&](int oIdx, int64_t cx, int64_t cy) {
            const auto& ori = item.orientations[oIdx];
            int64_t minX, maxX, minY, maxY;
            if (!oriDomainBounds(item, ori, targetLen64, minX, maxX, minY, maxY)) return;
            int64_t sx = snapCoordI64(item, ori, cx, true, minX, maxX);
            int64_t sy = snapCoordI64(item, ori, cy, false, minY, maxY);
            if (!isPlacementDomainFeasible(ctx, item, ori, sx, sy)) return;
            double w = gls.evalMoveWeightedCost(idx, oIdx, sx, sy);
            if (w < bestW - 1e-6 || (std::abs(w - bestW) <= 1e-6 && sy < bestY)) {
                bestW = w; bestOri = oIdx; bestX = sx; bestY = sy;
            }
        };

        if (pushX != 0 || pushY != 0) {
            testCand(curOri, curX + pushX, curY + pushY);
            testCand(curOri, curX + pushX * 2, curY + pushY * 2);
            testCand(curOri, curX + pushX / 2, curY + pushY / 2);
        }
        static constexpr int64_t STEPS[] = {15, 60, 220, 800, 2400, 6500, 15000};
        for (int64_t d : STEPS) {
            testCand(curOri, curX - d, curY); testCand(curOri, curX + d, curY);
            testCand(curOri, curX, curY - d); testCand(curOri, curX, curY + d);
        }
        int numRot = static_cast<int>(item.orientations.size());
        for (int r = 0; r < numRot; ++r) if (r != curOri) testCand(r, curX, curY);

        int samples = (stagnant > 8) ? 28 : 16;
        for (int k = 0; k < samples; ++k) {
            int ro = static_cast<int>(rng() % numRot);
            int64_t minX, maxX, minY, maxY;
            if (!oriDomainBounds(item, item.orientations[ro], targetLen64, minX, maxX, minY, maxY)) continue;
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
                    if (oriDomainBounds(item, oriI, targetLen64, minXI, maxXI, minYI, maxYI) &&
                        oriDomainBounds(itemJ, oriJ, targetLen64, minXJ, maxXJ, minYJ, maxYJ)) {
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
            if (nfpOpt && colliding.size() <= 8 && n <= 60 && tryNfpEscapeMove(ctx, gls, idx, targetLen64, *nfpOpt, rng)) {
                if (gls.totalRawPen < bestRawPen - 1e-6) bestRawPen = gls.totalRawPen;
                stagnant = 0; continue;
            }
            gls.updateGlsWeights();
            size_t pIdx = colliding[rng() % colliding.size()];
            const auto& pItem = ctx.itemTypes[gls.ps[pIdx].typeIdx];
            int ro = static_cast<int>(rng() % pItem.orientations.size());
            const auto& ori = pItem.orientations[ro];
            int64_t minX, maxX, minY, maxY;
            if (oriDomainBounds(pItem, ori, targetLen64, minX, maxX, minY, maxY)) {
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

bool glsCompactStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::chrono::steady_clock::time_point deadline) {
    if (!bestSol.complete || bestSol.placements.empty()) return false;
    bool improved = false;
    uint64_t seed = 20261129ULL;

    int64_t minPossibleLen = static_cast<int64_t>((bestSol.placedAreaMm2 / std::max(1.0, ctx.matWMm)) * SCALE);
    for (const auto& p : bestSol.placements) {
        int64_t hMin = std::numeric_limits<int64_t>::max();
        for (const auto& ori : ctx.itemTypes[p.typeIdx].orientations) hMin = std::min(hMin, ori.height64);
        minPossibleLen = std::max(minPossibleLen, hMin);
    }

    double stepRatio = ctx.isStripMode ? 0.028 : 0.0625;
    int bandPhase = 0;
    while (std::chrono::steady_clock::now() < deadline) {
        int64_t delta = std::max<int64_t>(50, static_cast<int64_t>(bestSol.usedLength64 * stepRatio));
        int64_t rawTarget = std::max(minPossibleLen, bestSol.usedLength64 - delta);
        // Align first jumps cleanly onto 10mm (1000 unit) multiples so exact grid targets like 1500.00mm are not missed by 0.8mm
        int64_t targetLen = (delta >= 2000 && rawTarget < bestSol.usedLength64 - 1000)
            ? std::min(bestSol.usedLength64 - 500, ((rawTarget + 999) / 1000) * 1000)
            : rawTarget;
        if (targetLen >= bestSol.usedLength64 - 20) break;

        bool resolved = false;
        std::vector<PlacementState> cand;
        PreparedContext subCtx = ctx;
        subCtx.matH64 = targetLen; subCtx.matHMm = toMm(targetLen);
        if (ctx.isRectMaterial) subCtx.matOuter = rectPath64(0, 0, ctx.matW64, targetLen);
        NfpCache subNfp(subCtx);
        subNfp.inheritPairCachesFrom(nfp);

        {
            std::vector<PlacementState> kept;
            std::vector<PieceOrderEntry> removedOrder;
            if (bandPhase % 3 != 2) {
                int64_t ruinCutoff = targetLen - std::max<int64_t>(22000, delta * 4);
                for (const auto& p : bestSol.placements) {
                    const auto& ori = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx];
                    if (p.y64 + ori.exactBbox.maxY > ruinCutoff) removedOrder.push_back({p.typeIdx, p.oriIdx});
                    else kept.push_back(p);
                }
            } else {
                int64_t bandH = std::max<int64_t>(28000, targetLen / 3);
                int64_t y0 = static_cast<int64_t>(seed % static_cast<uint64_t>(std::max<int64_t>(1, targetLen - bandH / 2)));
                for (const auto& p : bestSol.placements) {
                    const auto& ori = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx];
                    int64_t py1 = p.y64 + ori.exactBbox.maxY, py0 = p.y64 + ori.exactBbox.minY;
                    if ((py1 >= y0 && py0 <= y0 + bandH) || py1 > targetLen) removedOrder.push_back({p.typeIdx, p.oriIdx});
                    else kept.push_back(p);
                }
            }
            ++bandPhase;
            if (!removedOrder.empty() && kept.size() < bestSol.placements.size()) {
                compactDirectional(subCtx, kept, targetLen, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40)));
                std::mt19937_64 rng(seed);
                if (bandPhase % 3 == 0) std::sort(removedOrder.begin(), removedOrder.end(), [&](const auto& a, const auto& b) {
                    return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea;
                });
                else std::shuffle(removedOrder.begin(), removedOrder.end(), rng);
                PlacementMode pm = (bandPhase % 3 == 0) ? PlacementMode::MAX_CONTACT_LOCAL
                    : ((bandPhase % 3 == 1) ? PlacementMode::MIN_BBOX : PlacementMode::COMPACT_GRAVITY);
                auto recSol = constructNfpPartial(subCtx, subNfp, kept, removedOrder, pm, true, true,
                    std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(220)), seed);
                if (static_cast<int>(recSol.placements.size()) == ctx.totalRequested && validateSolutionExact(subCtx, recSol.placements)) {
                    cand = std::move(recSol.placements); resolved = true;
                }
            }
        }

        if (!resolved && ctx.totalRequested <= 32 && (bandPhase % 2 == 1 || ctx.totalRequested <= 26) &&
            std::chrono::steady_clock::now() < deadline) {
            SolutionState gaWinSol;
            int64_t winBudgetMs = (ctx.totalRequested <= 18 && !ctx.isStripMode) ? 1400 : (ctx.isStripMode ? 780 : 320);
            auto gaWinDead = std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(winBudgetMs));
            if (runWindowGaSearch(subCtx, subNfp, gaWinSol, seed + 17, gaWinDead) && validateSolutionExact(subCtx, gaWinSol.placements)) {
                cand = std::move(gaWinSol.placements); resolved = true;
            }
        }

        // Phase C: Force clamp overflow & GLS + NFP-escape resolution
        if (!resolved && std::chrono::steady_clock::now() < deadline) {
            cand = bestSol.placements;
            for (auto& p : cand) {
                const auto& item = ctx.itemTypes[p.typeIdx]; const auto& ori = item.orientations[p.oriIdx];
                int64_t maxY = targetLen - ori.exactBbox.maxY;
                if (p.y64 > maxY) p.y64 = snapCoordI64(item, ori, maxY, false, -ori.exactBbox.minY, maxY);
                updatePlacementBox(ctx, p);
            }
            if (tryResolveOverlapGls(subCtx, cand, targetLen, seed++,
                    std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(550)), &subNfp)) {
                resolved = true;
            }
        }
        if (resolved) {
            compactDirectional(ctx, cand, targetLen, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(80)));
            if (validateSolutionExact(ctx, cand)) {
                int64_t newLen = computeUsedLength64(ctx, cand);
                if (newLen < bestSol.usedLength64) {
                    bestSol.placements = std::move(cand); bestSol.usedLength64 = newLen; improved = true;
                    stepRatio = std::min(0.05, std::max(0.015, stepRatio * 1.1));
                    continue;
                }
            }
        }
        stepRatio *= 0.65;
        if (stepRatio < 0.002) stepRatio = 0.028;
    }
    return improved;
}

bool lnsKnapsackRefine(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                       std::chrono::steady_clock::time_point deadline) {
    if (bestSol.complete) return false;
    bool improved = false;
    std::mt19937_64 rng(99112233ULL);
    static constexpr PlacementMode MODES[4] = {
        PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::MIN_BBOX, PlacementMode::COMPACT_GRAVITY, PlacementMode::LEFT_BOTTOM
    };
    static constexpr int64_t CORNER_DX[4] = {-1, 1, -1, 1}, CORNER_DY[4] = {-1, -1, 1, 1};

    for (int round = 0; std::chrono::steady_clock::now() < deadline; ++round) {
        std::vector<PlacementState> base; std::vector<PieceOrderEntry> todo;
        std::vector<int> rem(ctx.itemTypes.size());
        for (size_t i = 0; i < ctx.itemTypes.size(); ++i) rem[i] = ctx.itemTypes[i].qty;
        for (const auto& p : bestSol.placements) rem[p.typeIdx]--;
        if (round % 4 == 0) {
            base = bestSol.placements; int ci = (round / 4) % 4;
            compactDirectionalCorner(ctx, base, ctx.matH64, CORNER_DX[ci], CORNER_DY[ci],
                std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(60)));
        } else if (round % 4 == 3 && bestSol.placements.size() >= 24) {
            size_t n = bestSol.placements.size(); bool vert = ((round / 4) % 2 == 0);
            int64_t span = vert ? ctx.matW64 : ctx.matH64, bandW = std::max<int64_t>(45000, span / 5);
            int64_t pos0 = static_cast<int64_t>(rng() % static_cast<uint64_t>(std::max<int64_t>(1, span - bandW)));
            std::vector<uint8_t> ruined(n, 0); size_t rCnt = 0;
            for (size_t i = 0; i < n && rCnt < 20; ++i) {
                const auto& b = bestSol.placements[i].exactBbox;
                int64_t p0 = vert ? b.minX : b.minY, p1 = vert ? b.maxX : b.maxY;
                if (p1 >= pos0 && p0 <= pos0 + bandW) { ruined[i] = 1; ++rCnt; }
            }
            for (size_t i = 0; i < n; ++i) {
                if (ruined[i]) todo.push_back({bestSol.placements[i].typeIdx, bestSol.placements[i].oriIdx});
                else base.push_back(bestSol.placements[i]);
            }
            compactDirectionalCorner(ctx, base, ctx.matH64, vert ? -1 : CORNER_DX[round % 4], vert ? CORNER_DY[round % 4] : -1,
                std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(50)));
        } else {
            size_t n = bestSol.placements.size();
            auto sc = (round % 4 == 1) ? pickSparseWindowCenter(ctx, bestSol.placements, rng)
                : std::make_pair((bestSol.placements[rng() % n].exactBbox.minX + bestSol.placements[rng() % n].exactBbox.maxX) / 2,
                                 (bestSol.placements[rng() % n].exactBbox.minY + bestSol.placements[rng() % n].exactBbox.maxY) / 2);
            std::vector<std::pair<double, size_t>> dists; dists.reserve(n);
            for (size_t i = 0; i < n; ++i) {
                int64_t px = (bestSol.placements[i].exactBbox.minX + bestSol.placements[i].exactBbox.maxX) / 2;
                int64_t py = (bestSol.placements[i].exactBbox.minY + bestSol.placements[i].exactBbox.maxY) / 2;
                dists.emplace_back(static_cast<double>(px - sc.first) * (px - sc.first) + static_cast<double>(py - sc.second) * (py - sc.second), i);
            }
            std::sort(dists.begin(), dists.end());
            size_t minRuin = (ctx.totalRequested <= 24) ? std::max<size_t>(4, n / 2) : 6, maxRuin = (ctx.totalRequested <= 24) ? n : 16;
            size_t ruinK = std::min<size_t>(n, minRuin + (rng() % std::max<size_t>(1, maxRuin - minRuin + 1)));
            std::vector<uint8_t> ruined(n, 0);
            for (size_t k = 0; k < ruinK; ++k) {
                ruined[dists[k].second] = 1;
                todo.push_back({bestSol.placements[dists[k].second].typeIdx, bestSol.placements[dists[k].second].oriIdx});
            }
            for (size_t i = 0; i < n; ++i) if (!ruined[i]) base.push_back(bestSol.placements[i]);
            int ci = (round / 2) % 4;
            compactDirectionalCorner(ctx, base, ctx.matH64, CORNER_DX[ci], CORNER_DY[ci],
                std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40)));
        }
        int extraAdded = 0, extraCap = (ctx.totalRequested <= 40) ? 40 : 14;
        bool addedInPass = true;
        while (extraAdded < extraCap && addedInPass) {
            addedInPass = false;
            for (size_t ti = 0; ti < rem.size() && extraAdded < extraCap; ++ti)
                if (rem[ti] > 0) { rem[ti]--; todo.push_back({static_cast<int>(ti), static_cast<int>(rng() % ctx.itemTypes[ti].orientations.size())}); ++extraAdded; addedInPass = true; }
        }
        if (todo.empty()) break;
        if (round % 3 == 0) std::sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) { return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea; });
        else if (round % 3 == 1) std::sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) { return ctx.itemTypes[a.typeIdx].netArea < ctx.itemTypes[b.typeIdx].netArea; });
        else std::shuffle(todo.begin(), todo.end(), rng);
        auto cand = constructNfpPartial(ctx, nfp, base, todo, MODES[round % 4], true, true,
            std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(300)),
            ctx.totalRequested <= 32 ? (500001ULL + round * 313ULL) : 0ULL);
        if (!cand.placements.empty()) {
            compactDirectional(ctx, cand.placements, ctx.matH64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40)));
            cand.usedLength64 = computeUsedLength64(ctx, cand.placements);
            cand.placedCount = static_cast<int>(cand.placements.size());
            cand.complete = (cand.placedCount == ctx.totalRequested);
            if (validateSolutionExact(ctx, cand.placements) &&
                (cand.placedAreaMm2 > bestSol.placedAreaMm2 + 1e-4 ||
                 (std::abs(cand.placedAreaMm2 - bestSol.placedAreaMm2) <= 1e-4 && (cand.placedCount > bestSol.placedCount || cand.usedLength64 < bestSol.usedLength64)))) {
                bestSol = std::move(cand); improved = true; if (bestSol.complete) break;
            }
        }
    }
    return improved;
}

} // namespace cutkernel::irregular
