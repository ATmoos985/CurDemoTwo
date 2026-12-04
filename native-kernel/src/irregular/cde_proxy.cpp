#include "cutkernel/cde_proxy.hpp"
#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <queue>
#include <random>

namespace cutkernel::irregular {

namespace {

bool pointInRing(double px, double py, const Clipper2Lib::Path64& ring) {
    bool inside = false;
    const size_t n = ring.size();
    for (size_t i = 0, j = n - 1; i < n; j = i++) {
        const double xi = static_cast<double>(ring[i].x), yi = static_cast<double>(ring[i].y);
        const double xj = static_cast<double>(ring[j].x), yj = static_cast<double>(ring[j].y);
        const bool cond = ((yi > py) != (yj > py)) &&
                          (px < (xj - xi) * (py - yi) / (yj - yi) + xi);
        if (cond) inside = !inside;
    }
    return inside;
}

double distSqPointToSeg(double px, double py, double ax, double ay, double bx, double by) {
    double dx = bx - ax, dy = by - ay;
    double len2 = dx * dx + dy * dy;
    if (len2 <= 1e-12) {
        double ex = px - ax, ey = py - ay;
        return ex * ex + ey * ey;
    }
    double t = ((px - ax) * dx + (py - ay) * dy) / len2;
    t = std::clamp(t, 0.0, 1.0);
    double projX = ax + t * dx, projY = ay + t * dy;
    double ex = px - projX, ey = py - projY;
    return ex * ex + ey * ey;
}

double minDistSqToRing(double px, double py, const Clipper2Lib::Path64& ring) {
    double minD2 = std::numeric_limits<double>::infinity();
    const size_t n = ring.size();
    for (size_t i = 0, j = n - 1; i < n; j = i++) {
        double d2 = distSqPointToSeg(
            px, py,
            static_cast<double>(ring[j].x), static_cast<double>(ring[j].y),
            static_cast<double>(ring[i].x), static_cast<double>(ring[i].y));
        if (d2 < minD2) minD2 = d2;
    }
    return minD2;
}

// Positive when strictly inside outer and outside all holes; negative otherwise.
double signedDistToPoly(double px, double py,
                        const Clipper2Lib::Path64& outer,
                        const Clipper2Lib::Paths64& holes) {
    bool inside = pointInRing(px, py, outer);
    double minD2 = minDistSqToRing(px, py, outer);
    for (const auto& h : holes) {
        if (h.size() < 3) continue;
        if (inside && pointInRing(px, py, h)) inside = false;
        double hd2 = minDistSqToRing(px, py, h);
        if (hd2 < minD2) minD2 = hd2;
    }
    double d = std::sqrt(minD2);
    return inside ? d : -d;
}

struct PolyCell {
    double x = 0.0, y = 0.0, h = 0.0;
    double d = 0.0;
    double maxD = 0.0;
    bool operator<(const PolyCell& other) const { return maxD < other.maxD; }
};

double effectiveSignedDist(double px, double py,
                           const Clipper2Lib::Path64& outer,
                           const Clipper2Lib::Paths64& holes,
                           const std::array<InscribedCircle, CdeShapeProxy::MAX_CIRCLES>& prev,
                           int prevCount) {
    double d = signedDistToPoly(px, py, outer, holes);
    for (int i = 0; i < prevCount; ++i) {
        double dx = px - prev[static_cast<size_t>(i)].cx;
        double dy = py - prev[static_cast<size_t>(i)].cy;
        double gap = std::sqrt(dx * dx + dy * dy) - prev[static_cast<size_t>(i)].r;
        if (gap < d) d = gap;
    }
    return d;
}

bool findNextInscribedCircle(const Clipper2Lib::Path64& outer,
                             const Clipper2Lib::Paths64& holes,
                             const IRect& bbox,
                             const std::array<InscribedCircle, CdeShapeProxy::MAX_CIRCLES>& prev,
                             int prevCount,
                             double minRadius,
                             InscribedCircle& outCircle) {
    const double w = static_cast<double>(bbox.width());
    const double h = static_cast<double>(bbox.height());
    if (w <= 4.0 || h <= 4.0) return false;
    const double cellSize = std::min(w, h) / 4.0;
    const double half = cellSize * 0.5;
    if (half <= 1e-6) return false;
    const double precision = std::max(2.0, std::min(w, h) * 0.015);
    static constexpr double SQRT2 = 1.4142135623730951;

    auto makeCell = [&](double cx, double cy, double ch) {
        PolyCell c;
        c.x = cx; c.y = cy; c.h = ch;
        c.d = effectiveSignedDist(cx, cy, outer, holes, prev, prevCount);
        c.maxD = c.d + ch * SQRT2;
        return c;
    };

    std::priority_queue<PolyCell> pq;
    PolyCell best = makeCell((bbox.minX + bbox.maxX) * 0.5, (bbox.minY + bbox.maxY) * 0.5, 0.0);

    for (double x = static_cast<double>(bbox.minX); x < static_cast<double>(bbox.maxX); x += cellSize) {
        for (double y = static_cast<double>(bbox.minY); y < static_cast<double>(bbox.maxY); y += cellSize) {
            PolyCell c = makeCell(x + half, y + half, half);
            if (c.d > best.d) best = c;
            if (c.maxD > minRadius) pq.push(c);
        }
    }

    int iters = 0;
    while (!pq.empty() && iters < 72) {
        PolyCell cell = pq.top();
        pq.pop();
        if (cell.d > best.d) best = cell;
        if (cell.maxD - best.d <= precision) break;
        if (cell.maxD <= minRadius) break;
        const double nh = cell.h * 0.5;
        if (nh < 0.5) continue;
        static constexpr double OFF[4][2] = {{-1.0, -1.0}, {1.0, -1.0}, {-1.0, 1.0}, {1.0, 1.0}};
        for (int k = 0; k < 4; ++k) {
            PolyCell child = makeCell(cell.x + OFF[k][0] * nh, cell.y + OFF[k][1] * nh, nh);
            if (child.d > best.d) best = child;
            if (child.maxD > best.d + precision && child.maxD > minRadius) {
                pq.push(child);
            }
        }
        ++iters;
    }

    // Subtract 1.0 unit (0.01 mm) safety margin so the circle is strictly inside collOuter \ collHoles.
    const double safeR = best.d - 1.0;
    if (safeR < minRadius) return false;
    outCircle = {best.x, best.y, safeR};
    return true;
}

bool spotFeasibleCde(const PreparedContext& ctx,
                     const std::vector<PlacementState>& placed,
                     const PlacementSpatialIndex& grid,
                     const PreparedItemType& item,
                     const PreparedOri& ori,
                     int64_t x64, int64_t y64,
                     bool avoidSoftDefects) {
    if (!isPlacementDomainFeasible(ctx, item, ori, x64, y64)) return false;
    if (!ctx.isRectMaterial && !isInsideMaterialExact(ctx, ori, x64, y64)) return false;
    double softPen = 0.0;
    if (obstacleCollisionPenalty(ctx, item, ori, x64, y64, &softPen) > 0.0) return false;
    if (avoidSoftDefects && softPen > 0.0) return false;

    IRect box{ori.collBbox.minX + x64, ori.collBbox.minY + y64,
              ori.collBbox.maxX + x64, ori.collBbox.maxY + y64};
    bool hit = false;
    grid.query(box, [&](size_t j) {
        if (hit) return;
        const auto& pj = placed[j];
        if (!box.intersects(pj.collBbox, 0)) return;
        const auto& oriB = ctx.itemTypes[pj.typeIdx].orientations[pj.oriIdx];
        if (cdeFastIntersects(ctx, ori, x64, y64, oriB, pj.x64, pj.y64)) hit = true;
    });
    return !hit;
}

void slideBinaryAxis(const PreparedContext& ctx,
                     const std::vector<PlacementState>& placed,
                     const PlacementSpatialIndex& grid,
                     const PreparedItemType& item,
                     const PreparedOri& ori,
                     int64_t& x64, int64_t& y64,
                     int64_t dx, int64_t dy,
                     int64_t minX, int64_t maxX, int64_t minY, int64_t maxY,
                     bool avoidSoftDefects) {
    int64_t maxStep = 0;
    if (dx < 0) maxStep = x64 - minX;
    else if (dx > 0) maxStep = maxX - x64;
    else if (dy < 0) maxStep = y64 - minY;
    else if (dy > 0) maxStep = maxY - y64;
    if (maxStep <= 0) return;

    int64_t step = 1;
    while (step * 2 <= maxStep) step *= 2;
    while (step >= 1) {
        int64_t nx = std::clamp(x64 + dx * step, minX, maxX);
        int64_t ny = std::clamp(y64 + dy * step, minY, maxY);
        if (item.patternMatchX) nx = snapCoordI64(item, ori, nx, true, minX, maxX);
        if (item.patternMatchY) ny = snapCoordI64(item, ori, ny, false, minY, maxY);
        if ((nx != x64 || ny != y64) &&
            spotFeasibleCde(ctx, placed, grid, item, ori, nx, ny, avoidSoftDefects)) {
            x64 = nx;
            y64 = ny;
        }
        step /= 2;
    }
}

} // namespace

CdeShapeProxy buildCdeShapeProxy(const PreparedOri& ori) {
    CdeShapeProxy proxy;
    if (ori.collOuter.size() < 3) return proxy;

    proxy.boundCx = (static_cast<double>(ori.collBbox.minX) + static_cast<double>(ori.collBbox.maxX)) * 0.5;
    proxy.boundCy = (static_cast<double>(ori.collBbox.minY) + static_cast<double>(ori.collBbox.maxY)) * 0.5;
    double maxR2 = 0.0;
    for (const auto& pt : ori.collOuter) {
        double dx = static_cast<double>(pt.x) - proxy.boundCx;
        double dy = static_cast<double>(pt.y) - proxy.boundCy;
        double d2 = dx * dx + dy * dy;
        if (d2 > maxR2) maxR2 = d2;
    }
    // Add 1.0 unit safety margin so bounding circle strictly encloses collOuter.
    proxy.boundR = std::sqrt(maxR2) + 1.0;

    const double minDim = static_cast<double>(std::min(ori.collBbox.width(), ori.collBbox.height()));
    const double minRadius = std::max(10.0, minDim * 0.04);
    for (int k = 0; k < CdeShapeProxy::MAX_CIRCLES; ++k) {
        InscribedCircle c;
        if (!findNextInscribedCircle(ori.collOuter, ori.collHoles, ori.collBbox,
                                     proxy.inscribed, proxy.inscribedCount, minRadius, c)) {
            break;
        }
        proxy.inscribed[static_cast<size_t>(proxy.inscribedCount++)] = c;
    }
    return proxy;
}

bool cdeFastIntersects(const PreparedContext& ctx,
                       const PreparedOri& oriA, int64_t ax, int64_t ay,
                       const PreparedOri& oriB, int64_t bx, int64_t by) {
    IRect ba{oriA.collBbox.minX + ax, oriA.collBbox.minY + ay,
             oriA.collBbox.maxX + ax, oriA.collBbox.maxY + ay};
    IRect bb{oriB.collBbox.minX + bx, oriB.collBbox.minY + by,
             oriB.collBbox.maxX + bx, oriB.collBbox.maxY + by};
    if (!ba.intersects(bb, 0)) return false;
    if (cdeBoundingDisjoint(oriA.cdeProxy, ax, ay, oriB.cdeProxy, bx, by)) return false;
    if (oriA.collHoles.empty() && oriB.collHoles.empty() &&
        cdeInscribedOverlap(oriA.cdeProxy, ax, ay, oriB.cdeProxy, bx, by) > 0.0) {
        return true;
    }
    return pairCollisionPenalty(ctx, oriA, ax, ay, oriB, bx, by) > 0.0;
}

SolutionState constructCdeDenseAngle(const PreparedContext& ctx,
                                     const std::vector<PieceOrderEntry>& order,
                                     std::chrono::steady_clock::time_point deadline,
                                     uint64_t seed) {
    SolutionState sol;
    sol.placements.reserve(order.size());
    PlacementSpatialIndex grid;
    grid.init(ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, ctx.maxY64, 12, 24);
    grid.mark.resize(order.size() + 4, 0);

    std::mt19937_64 rng(seed ? seed : 20261204ULL);
    std::vector<int> groupAngle(ctx.numOrientGroups, -1);
    int64_t curMaxY = ctx.minY64;
    int64_t curMinY = ctx.maxY64;
    const bool preferBottom = ctx.req.preferBottom;
    const int64_t mainDy = preferBottom ? 1 : -1;

    for (size_t step = 0; step < order.size(); ++step) {
        if (ctx.shouldStopAt(deadline)) break;
        const int ti = order[step].typeIdx;
        const auto& item = ctx.itemTypes[ti];
        const int numOri = static_cast<int>(item.orientations.size());
        if (numOri <= 0) continue;

        const int fixedDeg = (item.orientGroupIdx >= 0) ? groupAngle[item.orientGroupIdx] : -1;
        std::vector<int> candOris;
        if (fixedDeg >= 0) {
            for (int oi = 0; oi < numOri; ++oi) {
                if (normAngleDeg(item.orientations[oi].angleDeg) == fixedDeg) candOris.push_back(oi);
            }
        } else if (numOri <= 16) {
            candOris.resize(static_cast<size_t>(numOri));
            for (int oi = 0; oi < numOri; ++oi) candOris[static_cast<size_t>(oi)] = oi;
        } else {
            // Sample up to 16 strided angles + preferred orientation to cover [0, 360) smoothly.
            int pref = std::clamp(order[step].preferredOri, 0, numOri - 1);
            candOris.push_back(pref);
            int stride = std::max(1, numOri / 12);
            int offset = static_cast<int>(rng() % static_cast<uint64_t>(stride));
            for (int oi = offset; oi < numOri && candOris.size() < 16; oi += stride) {
                if (oi != pref) candOris.push_back(oi);
            }
        }

        bool found = false;
        double bestScore = std::numeric_limits<double>::infinity();
        int bestOri = -1;
        int64_t bestX = 0, bestY = 0;

        for (int oi : candOris) {
            if (ctx.shouldStopAt(deadline)) break;
            const auto& ori = item.orientations[oi];
            int64_t minX = 0, maxX = 0, minY = 0, maxY = 0;
            if (!oriDomainBounds(ctx, item, ori, ctx.maxY64, minX, maxX, minY, maxY)) continue;

            std::vector<std::pair<int64_t, int64_t>> seeds;
            seeds.reserve(28);
            const int64_t startY = preferBottom
                ? std::max(minY, std::min(maxY, curMinY - ori.exactBbox.maxY - 200))
                : std::min(maxY, std::max(minY, curMaxY - ori.exactBbox.minY + 200));

            // 1) Strip frontier scan across X
            constexpr int NX = 8;
            for (int k = 0; k < NX; ++k) {
                int64_t sx = (NX == 1 || maxX <= minX)
                    ? minX
                    : minX + (maxX - minX) * k / (NX - 1);
                seeds.emplace_back(sx, startY);
            }
            // 2) Pocket probes anchored near recent placements
            size_t nPlaced = sol.placements.size();
            size_t lookback = std::min<size_t>(nPlaced, 10);
            for (size_t k = 0; k < lookback; ++k) {
                const auto& p = sol.placements[nPlaced - 1 - k];
                int64_t px1 = std::clamp(p.collBbox.maxX - ori.collBbox.minX + 2, minX, maxX);
                int64_t px2 = std::clamp(p.collBbox.minX - ori.collBbox.maxX - 2, minX, maxX);
                int64_t py = std::clamp(p.collBbox.minY - ori.collBbox.minY, minY, maxY);
                seeds.emplace_back(px1, py);
                seeds.emplace_back(px2, py);
                int64_t pyTop = std::clamp(p.collBbox.maxY - ori.collBbox.minY + 2, minY, maxY);
                seeds.emplace_back(std::clamp(p.x64, minX, maxX), pyTop);
            }

            for (const auto& sp : seeds) {
                int64_t cx = sp.first, cy = sp.second;
                if (item.patternMatchX) cx = snapCoordI64(item, ori, cx, true, minX, maxX);
                if (item.patternMatchY) cy = snapCoordI64(item, ori, cy, false, minY, maxY);
                if (!spotFeasibleCde(ctx, sol.placements, grid, item, ori, cx, cy, true)) continue;

                slideBinaryAxis(ctx, sol.placements, grid, item, ori, cx, cy, 0, mainDy, minX, maxX, minY, maxY, true);
                slideBinaryAxis(ctx, sol.placements, grid, item, ori, cx, cy, -1, 0, minX, maxX, minY, maxY, true);
                slideBinaryAxis(ctx, sol.placements, grid, item, ori, cx, cy, 0, mainDy, minX, maxX, minY, maxY, true);

                int64_t spanY = preferBottom
                    ? (ctx.maxY64 - std::min(curMinY, cy + ori.exactBbox.minY))
                    : std::max(curMaxY, cy + ori.exactBbox.maxY);
                double score = static_cast<double>(spanY) * 100.0
                             + static_cast<double>(preferBottom ? -(cy + ori.exactBbox.minY) : (cy + ori.exactBbox.maxY))
                             + static_cast<double>(cx - minX) * 0.05;
                if (score < bestScore) {
                    bestScore = score;
                    bestOri = oi;
                    bestX = cx;
                    bestY = cy;
                    found = true;
                }
            }
        }

        if (found && bestOri >= 0) {
            size_t newIdx = sol.placements.size();
            PlacementState ps{static_cast<int>(newIdx), ti, bestOri, bestX, bestY, {}, {}};
            updatePlacementBox(ctx, ps);
            sol.placements.push_back(ps);
            grid.insert(newIdx, ps.collBbox);
            if (item.orientGroupIdx >= 0 && groupAngle[item.orientGroupIdx] < 0) {
                groupAngle[item.orientGroupIdx] = normAngleDeg(item.orientations[bestOri].angleDeg);
            }
            sol.placedAreaMm2 += item.orientations[bestOri].exactAreaMm2;
            curMaxY = std::max(curMaxY, ps.exactBbox.maxY);
            curMinY = std::min(curMinY, ps.exactBbox.minY);
        }
    }

    sol.placedCount = static_cast<int>(sol.placements.size());
    sol.usedLength64 = computeUsedLength64(ctx, sol.placements);
    sol.complete = (sol.placedCount == ctx.totalRequested);
    return sol;
}

} // namespace cutkernel::irregular
