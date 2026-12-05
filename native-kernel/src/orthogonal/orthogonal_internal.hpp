#pragma once

#include "cutkernel/orthogonal_solver.hpp"

#include <chrono>
#include <cstdint>
#include <memory>
#include <vector>

namespace cutkernel::orthogonal {

struct Rect {
    int64_t x = 0, y = 0, w = 0, h = 0;
    int64_t x2() const { return x + w; }
    int64_t y2() const { return y + h; }
    int64_t area() const { return w * h; }
};

inline bool rectsOverlap(const Rect& a, const Rect& b) {
    return a.x < b.x2() && b.x < a.x2() && a.y < b.y2() && b.y < a.y2();
}

inline bool rectContains(const Rect& outer, const Rect& inner) {
    return inner.x >= outer.x && inner.y >= outer.y &&
           inner.x2() <= outer.x2() && inner.y2() <= outer.y2();
}

struct PlacedItem {
    int typeIdx = 0;
    int typeId = 0;
    int64_t x = 0, y = 0, w = 0, h = 0;
    bool rotated = false;
    Rect rect() const { return {x, y, w, h}; }
};

struct OrthoContext {
    const SolveRequest& req;
    int64_t effGap = 0;
    int64_t usableX0 = 0, usableY0 = 0, usableX1 = 0, usableY1 = 0;
    int64_t totalRequested = 0;
    int64_t totalRequestedArea = 0;
    std::vector<std::vector<uint8_t>> isHardDefect;
    std::vector<int> orientGroupId;
    int numOrientGroups = 0;
    std::vector<int> kitGroupId;
    int numKitGroups = 0;
    std::chrono::steady_clock::time_point startTime;
    std::chrono::steady_clock::time_point deadline;
    std::shared_ptr<SolveProgressMonitor> progress;

    bool shouldStop() const {
        return progress ? progress->shouldStop() : (std::chrono::steady_clock::now() >= deadline);
    }
    bool shouldStopAt(std::chrono::steady_clock::time_point tp) const {
        return progress ? progress->shouldStopAt(tp) : (std::chrono::steady_clock::now() >= tp);
    }
};

struct Solution {
    std::vector<PlacedItem> pieces;
    int64_t area = 0;
    int64_t usedH = 0;
    double softPen = 0.0;
};

struct FreeRectScratch {
    std::vector<Rect> next;
    std::vector<uint8_t> dead;
};

inline void reportOrthoProgress(const OrthoContext& ctx, const Solution& sol) {
    if (!ctx.progress || sol.pieces.empty()) return;
    double usedMm = static_cast<double>(sol.usedH) / static_cast<double>(UNITS_PER_MM);
    double totalArea = static_cast<double>(ctx.req.rollW) * static_cast<double>(ctx.req.rollH);
    double utilPct = (totalArea > 0.0) ? (static_cast<double>(sol.area) * 100.0 / totalArea) : 0.0;
    ctx.progress->reportIncumbent(static_cast<int>(sol.pieces.size()), usedMm, utilPct);
}

int64_t computeUsedH(const std::vector<PlacedItem>& pieces);

bool isPlacementFeasible(const OrthoContext& ctx, int typeIdx, int64_t x, int64_t y,
                         int64_t w, int64_t h, bool rotated,
                         const std::vector<PlacedItem>& placed,
                         bool avoidSoftDefects, double* outSoftPen = nullptr);

int64_t runExactBacktrack(const OrthoContext& ctx, Solution& ioBest,
                          std::chrono::steady_clock::time_point phaseDeadline);

} // namespace cutkernel::orthogonal
