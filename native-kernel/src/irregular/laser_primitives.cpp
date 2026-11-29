#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <vector>

namespace cutkernel::irregular {

namespace {

std::pair<double, double> computePolygonCentroidMm(const PreparedOri& ori) {
    const auto& pts = ori.exactOuter;
    if (pts.size() < 3) {
        return {toMm(ori.exactBbox.minX + ori.exactBbox.maxX) * 0.5,
                toMm(ori.exactBbox.minY + ori.exactBbox.maxY) * 0.5};
    }
    double a2 = 0.0, cx = 0.0, cy = 0.0;
    size_t n = pts.size();
    for (size_t i = 0; i < n; ++i) {
        size_t j = (i + 1) % n;
        double x0 = toMm(pts[i].x), y0 = toMm(pts[i].y);
        double x1 = toMm(pts[j].x), y1 = toMm(pts[j].y);
        double cr = x0 * y1 - x1 * y0;
        a2 += cr;
        cx += (x0 + x1) * cr;
        cy += (y0 + y1) * cr;
    }
    if (std::abs(a2) < 1e-6) {
        return {toMm(ori.exactBbox.minX + ori.exactBbox.maxX) * 0.5,
                toMm(ori.exactBbox.minY + ori.exactBbox.maxY) * 0.5};
    }
    return {cx / (3.0 * a2), cy / (3.0 * a2)};
}

bool pointInPolyLocal(const Clipper2Lib::Path64& ring, int64_t px, int64_t py) {
    if (ring.size() < 3) return false;
    return Clipper2Lib::PointInPolygon(Clipper2Lib::Point64(px, py), ring) != Clipper2Lib::PointInPolygonResult::IsOutside;
}

double pointToRingMinDistSqMm(const Clipper2Lib::Path64& ring, int64_t ox, int64_t oy, double px, double py) {
    double best = std::numeric_limits<double>::infinity();
    size_t n = ring.size();
    for (size_t i = 0; i < n; ++i) {
        const auto& a = ring[i];
        const auto& b = ring[(i + 1) % n];
        double ax = toMm(a.x + ox), ay = toMm(a.y + oy);
        double bx = toMm(b.x + ox), by = toMm(b.y + oy);
        double dx = bx - ax, dy = by - ay, lenSq = dx * dx + dy * dy;
        double t = (lenSq > 1e-12) ? std::clamp(((px - ax) * dx + (py - ay) * dy) / lenSq, 0.0, 1.0) : 0.0;
        double qx = ax + t * dx - px, qy = ay + t * dy - py;
        best = std::min(best, qx * qx + qy * qy);
    }
    return best;
}

bool segIntersectsRingMm(double ax, double ay, double bx, double by,
                         const Clipper2Lib::Path64& ring, int64_t ox, int64_t oy) {
    auto ccw = [](double x1, double y1, double x2, double y2, double x3, double y3) {
        return (x2 - x1) * (y3 - y1) - (y2 - y1) * (x3 - x1);
    };
    double minX = std::min(ax, bx), maxX = std::max(ax, bx);
    double minY = std::min(ay, by), maxY = std::max(ay, by);
    size_t n = ring.size();
    for (size_t i = 0; i < n; ++i) {
        const auto& p0 = ring[i];
        const auto& p1 = ring[(i + 1) % n];
        double cx = toMm(p0.x + ox), cy = toMm(p0.y + oy);
        double dx = toMm(p1.x + ox), dy = toMm(p1.y + oy);
        if (std::max(cx, dx) < minX - 1e-6 || std::min(cx, dx) > maxX + 1e-6 ||
            std::max(cy, dy) < minY - 1e-6 || std::min(cy, dy) > maxY + 1e-6) continue;
        double d1 = ccw(ax, ay, bx, by, cx, cy), d2 = ccw(ax, ay, bx, by, dx, dy);
        double d3 = ccw(cx, cy, dx, dy, ax, ay), d4 = ccw(cx, cy, dx, dy, bx, by);
        if (((d1 > 1e-9 && d2 < -1e-9) || (d1 < -1e-9 && d2 > 1e-9)) &&
            ((d3 > 1e-9 && d4 < -1e-9) || (d3 < -1e-9 && d4 > 1e-9))) {
            return true;
        }
    }
    return false;
}

bool isPointInMaterialAndClear(const PreparedContext& ctx, double xMm, double yMm) {
    int64_t x64 = toI64(xMm), y64 = toI64(yMm);
    if (x64 < 0 || x64 > ctx.matW64 || y64 < 0 || y64 > ctx.matH64) return false;
    if (!ctx.isRectMaterial) {
        if (!pointInPolyLocal(ctx.matOuter, x64, y64)) return false;
        for (const auto& mh : ctx.matHoles) {
            if (pointInPolyLocal(mh, x64, y64)) return false;
        }
    }
    for (const auto& ex : ctx.exclusions) {
        if (x64 >= ex.bbox.minX && x64 <= ex.bbox.maxX && y64 >= ex.bbox.minY && y64 <= ex.bbox.maxY) {
            if (pointInPolyLocal(ex.poly, x64, y64)) return false;
        }
    }
    return true;
}

bool isProbeClear(const PreparedContext& ctx, const LaserModel& lm,
                  const std::vector<PlacementState>& placed,
                  const PlacementSpatialIndex* grid,
                  const PreparedOri& curOri, int64_t x64, int64_t y64,
                  size_t skipPlacedIdx, const LaserPierceProbe& probe) {
    const double lead = lm.leadInMm;
    const double mx = toMm(x64) + probe.mxMm;
    const double my = toMm(y64) + probe.myMm;
    const double hx = mx + probe.nx * (lead * 0.5);
    const double hy = my + probe.ny * (lead * 0.5);
    const double px = mx + probe.nx * lead;
    const double py = my + probe.ny * lead;

    if (!isPointInMaterialAndClear(ctx, hx, hy) || !isPointInMaterialAndClear(ctx, px, py)) {
        return false;
    }
    // Prevent lead-in probe from stabbing into an internal concavity of the piece itself
    if (Clipper2Lib::PointInPolygon(Clipper2Lib::Point64(toI64(hx) - x64, toI64(hy) - y64), curOri.exactOuter) == Clipper2Lib::PointInPolygonResult::IsInside ||
        Clipper2Lib::PointInPolygon(Clipper2Lib::Point64(toI64(px) - x64, toI64(py) - y64), curOri.exactOuter) == Clipper2Lib::PointInPolygonResult::IsInside) {
        return false;
    }

    const double tipClearMm = std::min(lead * 0.25, 1.5);
    const double tipClearSq = tipClearMm * tipClearMm;
    const int64_t pad64 = toI64(lead + tipClearMm) + 20;
    const int64_t mx64 = toI64(mx), my64 = toI64(my), px64 = toI64(px), py64 = toI64(py);
    const int64_t hx64 = toI64(hx), hy64 = toI64(hy);
    IRect qBox{std::min(mx64, px64) - pad64, std::min(my64, py64) - pad64,
               std::max(mx64, px64) + pad64, std::max(my64, py64) + pad64};

    auto hitsNeighbor = [&](size_t j) -> bool {
        if (j == skipPlacedIdx) return false;
        const auto& pl = placed[j];
        if (!qBox.intersects(pl.exactBbox, 0)) return false;
        const auto& oB = ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx];
        if (pointInPolyLocal(oB.exactOuter, px64 - pl.x64, py64 - pl.y64) ||
            pointInPolyLocal(oB.exactOuter, hx64 - pl.x64, hy64 - pl.y64)) {
            return true;
        }
        if (segIntersectsRingMm(mx, my, px, py, oB.exactOuter, pl.x64, pl.y64)) return true;
        if (pointToRingMinDistSqMm(oB.exactOuter, pl.x64, pl.y64, px, py) < tipClearSq) return true;
        return false;
    };

    if (grid && !grid->cells.empty()) {
        bool blocked = false;
        grid->query(qBox, [&](size_t j) {
            if (!blocked && hitsNeighbor(j)) blocked = true;
        });
        return !blocked;
    }
    for (size_t j = 0; j < placed.size(); ++j) {
        if (hitsNeighbor(j)) return false;
    }
    return true;
}

int countValidProbes(const PreparedContext& ctx, const LaserModel& lm,
                     const std::vector<PlacementState>& placed,
                     const PlacementSpatialIndex* grid,
                     int typeIdx, int oriIdx, int64_t x64, int64_t y64,
                     size_t skipPlacedIdx, bool stopOnFirst) {
    const auto& info = lm.oris[typeIdx][oriIdx];
    const auto& ori = ctx.itemTypes[typeIdx].orientations[oriIdx];
    int valid = 0;
    for (const auto& pr : info.probes) {
        if (isProbeClear(ctx, lm, placed, grid, ori, x64, y64, skipPlacedIdx, pr)) {
            ++valid;
            if (stopOnFirst) return valid;
        }
    }
    return valid;
}

} // namespace

LaserModel buildLaserModel(const PreparedContext& ctx) {
    LaserModel lm;
    lm.leadInMm = std::max(0.0, ctx.req.leadInMm);
    lm.thermalRadiusMm = std::max(0.0, ctx.req.thermalSpreadRadiusMm);
    lm.thermalWeight = (lm.thermalRadiusMm > 1e-6)
        ? (ctx.req.thermalPenaltyWeight > 1e-6 ? ctx.req.thermalPenaltyWeight : 1.0)
        : 0.0;
    lm.microJointMinEdgeMm = std::max(0.0, ctx.req.microJointMinEdgeMm);
    lm.leadInActive = (lm.leadInMm > 1e-6);
    lm.thermalActive = (lm.thermalRadiusMm > 1e-6);
    lm.microJointActive = (lm.microJointMinEdgeMm > 1e-6);
    lm.active = lm.leadInActive || lm.thermalActive || lm.microJointActive;
    if (!lm.active || ctx.itemTypes.empty()) return lm;

    double avgArea = (ctx.totalRequested > 0) ? (ctx.totalRequestedAreaMm2 / static_cast<double>(ctx.totalRequested)) : 0.0;
    lm.smallAreaLimitMm2 = std::max(avgArea * 1.15, lm.thermalRadiusMm * lm.thermalRadiusMm * 1.5);

    lm.oris.resize(ctx.itemTypes.size());
    for (size_t ti = 0; ti < ctx.itemTypes.size(); ++ti) {
        const auto& item = ctx.itemTypes[ti];
        lm.oris[ti].resize(item.orientations.size());
        for (size_t oi = 0; oi < item.orientations.size(); ++oi) {
            const auto& ori = item.orientations[oi];
            LaserOriInfo info;
            auto [cx, cy] = computePolygonCentroidMm(ori);
            info.localCxMm = cx;
            info.localCyMm = cy;

            std::vector<LaserPierceProbe> allProbes;
            const auto& pts = ori.exactOuter;
            size_t n = pts.size();
            allProbes.reserve(n);
            for (size_t k = 0; k < n; ++k) {
                const auto& a = pts[k];
                const auto& b = pts[(k + 1) % n];
                double dx = toMm(b.x - a.x), dy = toMm(b.y - a.y);
                double len = std::hypot(dx, dy);
                if (len < 1.0) continue;
                info.maxEdgeMm = std::max(info.maxEdgeMm, len);
                if (lm.microJointActive && len + 1e-6 >= lm.microJointMinEdgeMm) {
                    ++info.microJointEdges;
                }
                if (lm.leadInActive) {
                    double mx = toMm(a.x + b.x) * 0.5;
                    double my = toMm(a.y + b.y) * 0.5;
                    allProbes.push_back({mx, my, dy / len, -dx / len, len});
                }
            }
            if (lm.leadInActive && !allProbes.empty()) {
                std::sort(allProbes.begin(), allProbes.end(), [](const LaserPierceProbe& a, const LaserPierceProbe& b) {
                    return a.edgeLenMm > b.edgeLenMm;
                });
                // Pick best edge per quadrant first so every outer direction is covered, then longest remaining
                std::vector<uint8_t> used(allProbes.size(), 0);
                for (int q = 0; q < 4; ++q) {
                    for (size_t i = 0; i < allProbes.size(); ++i) {
                        if (used[i]) continue;
                        int pq = (std::abs(allProbes[i].nx) >= std::abs(allProbes[i].ny))
                            ? (allProbes[i].nx >= 0 ? 0 : 1)
                            : (allProbes[i].ny >= 0 ? 2 : 3);
                        if (pq == q) {
                            info.probes.push_back(allProbes[i]);
                            used[i] = 1;
                            break;
                        }
                    }
                }
                for (size_t i = 0; i < allProbes.size() && info.probes.size() < 8; ++i) {
                    if (!used[i]) info.probes.push_back(allProbes[i]);
                }
            }
            lm.oris[ti][oi] = std::move(info);
        }
    }
    return lm;
}

double scoreLaserCandidate(const PreparedContext& ctx, const LaserModel& lm,
                           const std::vector<PlacementState>& placed,
                           const PlacementSpatialIndex* grid,
                           int typeIdx, int oriIdx, int64_t x64, int64_t y64) {
    if (!lm.active) return 0.0;
    double pen = 0.0;
    const auto& info = lm.oris[typeIdx][oriIdx];
    const auto& ori = ctx.itemTypes[typeIdx].orientations[oriIdx];

    if (lm.leadInActive && !info.probes.empty()) {
        int valid = countValidProbes(ctx, lm, placed, grid, typeIdx, oriIdx, x64, y64, placed.size(), true);
        if (valid == 0) {
            pen += std::max(140.0, lm.leadInMm * 20.0);
        }
    }

    if (lm.thermalActive && !placed.empty()) {
        const double R = lm.thermalRadiusMm;
        const double Rsq = R * R;
        const double cx = toMm(x64) + info.localCxMm;
        const double cy = toMm(y64) + info.localCyMm;
        const bool curSmall = (ori.exactAreaMm2 <= lm.smallAreaLimitMm2);
        double thermalSum = 0.0;
        size_t n = placed.size();
        for (size_t k = 0; k < n; ++k) {
            const auto& pl = placed[k];
            const auto& plInfo = lm.oris[pl.typeIdx][pl.oriIdx];
            double pcx = toMm(pl.x64) + plInfo.localCxMm;
            double dx = cx - pcx;
            if (std::abs(dx) >= R) continue;
            double pcy = toMm(pl.y64) + plInfo.localCyMm;
            double dy = cy - pcy;
            double dSq = dx * dx + dy * dy;
            if (dSq >= Rsq) continue;
            double proximity = (R - std::sqrt(dSq)) / R;
            bool plSmall = (ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx].exactAreaMm2 <= lm.smallAreaLimitMm2);
            double recencyBoost = (n - k <= 8) ? 1.25 : 1.0;
            double sizeFactor = (curSmall && plSmall) ? 1.25 : 0.75;
            thermalSum += proximity * sizeFactor * recencyBoost;
        }
        pen += lm.thermalWeight * thermalSum * std::max(140.0, R * 2.4);
    }

    if (lm.microJointActive && info.microJointEdges == 0) {
        pen += 8.0;
    }
    return pen;
}

LaserEvalStats evaluateLaserSolution(const PreparedContext& ctx, const LaserModel& lm,
                                     const std::vector<PlacementState>& placements) {
    LaserEvalStats st;
    if (!lm.active || placements.empty()) return st;

    size_t n = placements.size();
    PlacementSpatialIndex grid;
    if (lm.leadInActive && n >= 12) {
        grid.rebuild(placements);
    }
    const PlacementSpatialIndex* gPtr = (lm.leadInActive && n >= 12) ? &grid : nullptr;

    std::vector<double> cxs(n), cys(n), areas(n);
    for (size_t i = 0; i < n; ++i) {
        const auto& p = placements[i];
        const auto& info = lm.oris[p.typeIdx][p.oriIdx];
        cxs[i] = toMm(p.x64) + info.localCxMm;
        cys[i] = toMm(p.y64) + info.localCyMm;
        areas[i] = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx].exactAreaMm2;

        if (lm.leadInActive) {
            int ok = countValidProbes(ctx, lm, placements, gPtr, p.typeIdx, p.oriIdx, p.x64, p.y64, i, true);
            if (ok > 0) ++st.leadInValidCount;
            else ++st.leadInBlockedCount;
        }
        if (lm.microJointActive && info.microJointEdges > 0) {
            ++st.microJointCapableCount;
        }
    }

    double thermalSeverity = 0.0;
    if (lm.thermalActive) {
        const double R = lm.thermalRadiusMm;
        const double Rsq = R * R;
        for (size_t i = 0; i < n; ++i) {
            for (size_t j = i + 1; j < n; ++j) {
                double dx = cxs[i] - cxs[j];
                if (std::abs(dx) >= R) continue;
                double dy = cys[i] - cys[j];
                double dSq = dx * dx + dy * dy;
                if (dSq >= Rsq) continue;
                if (std::min(areas[i], areas[j]) <= lm.smallAreaLimitMm2) {
                    ++st.thermalHotspotCount;
                    thermalSeverity += (R - std::sqrt(dSq)) / R;
                }
            }
        }
    }

    st.softPenalty = static_cast<double>(st.leadInBlockedCount) * 35.0
                   + (static_cast<double>(st.thermalHotspotCount) * 14.0 + thermalSeverity * 12.0) * lm.thermalWeight;
    return st;
}

} // namespace cutkernel::irregular
