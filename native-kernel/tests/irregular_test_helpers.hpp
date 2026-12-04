#pragma once

#include "cutkernel/irregular_solver.hpp"
#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cassert>
#include <cmath>
#include <iostream>
#include <string>
#include <vector>

namespace cutkernel::irregular::testutil {

inline std::vector<Point2D> rectPts(double x, double y, double w, double h) {
    return {{x, y}, {x + w, y}, {x + w, y + h}, {x, y + h}};
}

inline std::vector<Point2D> rotatePtsZeroOrigin(const std::vector<Point2D>& pts, int angleDeg,
                                                double* outW = nullptr, double* outH = nullptr) {
    double rad = angleDeg * 3.14159265358979323846 / 180.0;
    double c = std::cos(rad), s = std::sin(rad);
    if (angleDeg % 90 == 0) {
        int a = ((angleDeg % 360) + 360) % 360;
        if (a == 0) { c = 1; s = 0; }
        else if (a == 90) { c = 0; s = 1; }
        else if (a == 180) { c = -1; s = 0; }
        else if (a == 270) { c = 0; s = -1; }
    }
    std::vector<Point2D> res;
    res.reserve(pts.size());
    double minX = 1e18, minY = 1e18, maxX = -1e18, maxY = -1e18;
    for (const auto& p : pts) {
        double rx = p.x * c - p.y * s;
        double ry = p.x * s + p.y * c;
        res.push_back({rx, ry});
        minX = std::min(minX, rx); minY = std::min(minY, ry);
        maxX = std::max(maxX, rx); maxY = std::max(maxY, ry);
    }
    for (auto& p : res) { p.x -= minX; p.y -= minY; }
    if (outW) *outW = maxX - minX;
    if (outH) *outH = maxY - minY;
    return res;
}

inline Point2D rotateAnchor(const std::vector<Point2D>& baseOuter, Point2D anchor, int angleDeg) {
    double rad = angleDeg * 3.14159265358979323846 / 180.0;
    double c = std::cos(rad), s = std::sin(rad);
    if (angleDeg % 90 == 0) {
        int a = ((angleDeg % 360) + 360) % 360;
        if (a == 0) { c = 1; s = 0; }
        else if (a == 90) { c = 0; s = 1; }
        else if (a == 180) { c = -1; s = 0; }
        else if (a == 270) { c = 0; s = -1; }
    }
    double minX = 1e18, minY = 1e18;
    for (const auto& p : baseOuter) {
        double rx = p.x * c - p.y * s;
        double ry = p.x * s + p.y * c;
        minX = std::min(minX, rx); minY = std::min(minY, ry);
    }
    return {anchor.x * c - anchor.y * s - minX, anchor.x * s + anchor.y * c - minY};
}

inline double polyArea(const std::vector<Point2D>& pts) {
    double s = 0.0;
    for (size_t i = 0; i < pts.size(); ++i) {
        const auto& a = pts[i];
        const auto& b = pts[(i + 1) % pts.size()];
        s += a.x * b.y - b.x * a.y;
    }
    return std::abs(s) * 0.5;
}

inline IrregularItemType makeItem(int typeId, int qty, const std::vector<Point2D>& outer,
                                  const std::vector<std::vector<Point2D>>& holes,
                                  const std::vector<int>& angles,
                                  double matW, Point2D baseAnchor = {0, 0}) {
    IrregularItemType it;
    it.typeId = typeId;
    it.qty = qty;
    it.minX = 0.0;
    it.maxX = matW;
    double area = polyArea(outer);
    for (const auto& h : holes) area -= polyArea(h);
    it.netArea = area;

    for (int ang : angles) {
        OrientationSpec ori;
        ori.angleDeg = ang;
        ori.outer = rotatePtsZeroOrigin(outer, ang, &ori.width, &ori.height);
        for (const auto& h : holes) {
            double rad = ang * 3.14159265358979323846 / 180.0;
            double c = std::cos(rad), s = std::sin(rad);
            int a = ((ang % 360) + 360) % 360;
            if (a == 0) { c = 1; s = 0; }
            else if (a == 90) { c = 0; s = 1; }
            else if (a == 180) { c = -1; s = 0; }
            else if (a == 270) { c = 0; s = -1; }
            double minX = 1e18, minY = 1e18;
            for (const auto& p : outer) {
                minX = std::min(minX, p.x * c - p.y * s);
                minY = std::min(minY, p.x * s + p.y * c);
            }
            std::vector<Point2D> rh;
            for (const auto& hp : h) {
                rh.push_back({hp.x * c - hp.y * s - minX, hp.x * s + hp.y * c - minY});
            }
            ori.holes.push_back(std::move(rh));
        }
        auto ra = rotateAnchor(outer, baseAnchor, ang);
        ori.anchorX = ra.x;
        ori.anchorY = ra.y;
        it.orientations.push_back(std::move(ori));
    }
    return it;
}

inline void assertStrictValid(const IrregularRequest& req, const IrregularResponse& res, const std::string& label) {
    if (res.status != "FEASIBLE") {
        std::cerr << "[" << label << "] FAILED: status=" << res.status << " msg=" << res.message << "\n";
        std::abort();
    }
    PreparedContext ctx = buildPreparedContext(req);
    std::vector<PlacementState> states;
    states.reserve(res.placements.size());
    for (size_t i = 0; i < res.placements.size(); ++i) {
        const auto& p = res.placements[i];
        int tIdx = -1, oIdx = -1;
        for (size_t ti = 0; ti < ctx.itemTypes.size(); ++ti) {
            if (ctx.itemTypes[ti].typeId == p.typeId) {
                tIdx = static_cast<int>(ti);
                for (size_t oi = 0; oi < ctx.itemTypes[ti].orientations.size(); ++oi) {
                    if (ctx.itemTypes[ti].orientations[oi].angleDeg == p.angleDeg) {
                        oIdx = static_cast<int>(oi);
                        break;
                    }
                }
                break;
            }
        }
        assert(tIdx >= 0 && oIdx >= 0);
        PlacementState ps;
        ps.instId = static_cast<int>(i);
        ps.typeIdx = tIdx;
        ps.oriIdx = oIdx;
        ps.x64 = toI64(p.x);
        ps.y64 = toI64(p.y);
        states.push_back(ps);
    }
    std::string err;
    if (!validateSolutionExact(ctx, states, &err)) {
        std::cerr << "[" << label << "] STRICT VALIDATION FAILED: " << err << "\n";
        std::abort();
    }
}

} // namespace cutkernel::irregular::testutil
