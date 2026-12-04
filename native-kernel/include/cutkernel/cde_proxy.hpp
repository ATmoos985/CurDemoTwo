#pragma once

#include "cutkernel/irregular_protocol.hpp"
#include "clipper2/clipper.h"

#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <vector>

namespace cutkernel::irregular {

struct PreparedOri;
struct PreparedContext;
struct PieceOrderEntry;
struct SolutionState;

// jagua-rs inspired Collision Detection Engine (CDE) shape proxy:
// 1) Exact bounding circle for O(1) guaranteed-disjoint broad-phase culling.
// 2) Up to K=8 maximal inscribed circles strictly inside collOuter \ collHoles
//    for O(K^2) guaranteed-overlap fast-fail and continuous penetration depth.
struct InscribedCircle {
    double cx = 0.0;
    double cy = 0.0;
    double r = 0.0;
};

struct CdeShapeProxy {
    static constexpr int MAX_CIRCLES = 8;
    double boundCx = 0.0;
    double boundCy = 0.0;
    double boundR = 0.0;
    std::array<InscribedCircle, MAX_CIRCLES> inscribed{};
    int inscribedCount = 0;
};

CdeShapeProxy buildCdeShapeProxy(const PreparedOri& ori);

inline bool cdeBoundingDisjoint(const CdeShapeProxy& a, int64_t ax, int64_t ay,
                                const CdeShapeProxy& b, int64_t bx, int64_t by) {
    if (a.boundR <= 0.0 || b.boundR <= 0.0) return false;
    const double dx = (a.boundCx + static_cast<double>(ax)) - (b.boundCx + static_cast<double>(bx));
    const double dy = (a.boundCy + static_cast<double>(ay)) - (b.boundCy + static_cast<double>(by));
    const double rSum = a.boundR + b.boundR;
    return (dx * dx + dy * dy) > (rSum * rSum);
}

inline double cdeInscribedOverlap(const CdeShapeProxy& a, int64_t ax, int64_t ay,
                                  const CdeShapeProxy& b, int64_t bx, int64_t by,
                                  double* outPushX = nullptr, double* outPushY = nullptr) {
    if (a.inscribedCount <= 0 || b.inscribedCount <= 0) return 0.0;
    const bool needPush = (outPushX != nullptr || outPushY != nullptr);
    double total = 0.0;
    double bestPen = 0.0;
    double px = 0.0, py = 0.0;
    const double dax = static_cast<double>(ax), day = static_cast<double>(ay);
    const double dbx = static_cast<double>(bx), dby = static_cast<double>(by);
    for (int i = 0; i < a.inscribedCount; ++i) {
        const auto& ca = a.inscribed[static_cast<size_t>(i)];
        const double acx = ca.cx + dax, acy = ca.cy + day;
        for (int j = 0; j < b.inscribedCount; ++j) {
            const auto& cb = b.inscribed[static_cast<size_t>(j)];
            const double dx = acx - (cb.cx + dbx);
            const double dy = acy - (cb.cy + dby);
            const double rSum = ca.r + cb.r;
            const double d2 = dx * dx + dy * dy;
            if (d2 >= rSum * rSum) continue;
            const double dist = std::sqrt(d2);
            const double pen = rSum - dist;
            if (pen <= 1e-6) continue;
            total += pen * pen;
            if (needPush && pen > bestPen) {
                bestPen = pen;
                if (dist > 1e-6) {
                    px = (dx / dist) * pen;
                    py = (dy / dist) * pen;
                } else {
                    px = pen;
                    py = 0.0;
                }
            }
        }
    }
    if (outPushX) *outPushX = px;
    if (outPushY) *outPushY = py;
    return total;
}

bool cdeFastIntersects(const PreparedContext& ctx,
                       const PreparedOri& oriA, int64_t ax, int64_t ay,
                       const PreparedOri& oriB, int64_t bx, int64_t by);

SolutionState constructCdeDenseAngle(const PreparedContext& ctx,
                                     const std::vector<PieceOrderEntry>& order,
                                     std::chrono::steady_clock::time_point deadline,
                                     uint64_t seed);

} // namespace cutkernel::irregular
