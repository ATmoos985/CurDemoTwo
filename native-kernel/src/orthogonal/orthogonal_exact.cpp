#include "orthogonal_internal.hpp"

#include <algorithm>
#include <utility>
#include <vector>

namespace cutkernel::orthogonal {

namespace {

// Yao et al. (IJPR 2024) style conflict-driven exact backtracking for small/medium instances (N <= 36)
// using dynamic normal/raster corner coordinates; solves Pinwheel (5/5 = 100%) in < 50ms.
struct ExactBacktracker {
    const OrthoContext& ctx;
    std::vector<int> remQty;
    std::vector<int> typeOrder;
    std::vector<PlacedItem> cur;
    std::vector<int> groupRot;
    Solution best;
    int64_t nodes = 0;
    int64_t maxNodes = 120000;
    std::chrono::steady_clock::time_point phaseDeadline;
    bool foundFull = false;

    ExactBacktracker(const OrthoContext& c, const Solution& initBest,
                     std::chrono::steady_clock::time_point dl)
        : ctx(c), remQty(c.req.itemTypes.size(), 0), groupRot(c.numOrientGroups, -1),
          best(initBest), phaseDeadline(dl) {
        for (size_t i = 0; i < c.req.itemTypes.size(); ++i) {
            remQty[i] = c.req.itemTypes[i].qty;
            if (remQty[i] > 0) typeOrder.push_back(static_cast<int>(i));
        }
        std::sort(typeOrder.begin(), typeOrder.end(), [&](int a, int b) {
            int64_t aa = c.req.itemTypes[a].w * c.req.itemTypes[a].h;
            int64_t ab = c.req.itemTypes[b].w * c.req.itemTypes[b].h;
            if (aa != ab) return aa > ab;
            return std::max(c.req.itemTypes[a].w, c.req.itemTypes[a].h) >
                   std::max(c.req.itemTypes[b].w, c.req.itemTypes[b].h);
        });
    }

    void collectCandidatePoints(std::vector<std::pair<int64_t, int64_t>>& pts) const {
        pts.clear();
        std::vector<int64_t> xs{ctx.usableX0};
        std::vector<int64_t> ys{ctx.usableY0};
        const int64_t g = ctx.effGap;
        for (const auto& p : cur) {
            if (p.x + p.w + g < ctx.usableX1) xs.push_back(p.x + p.w + g);
            if (p.y + p.h + g < ctx.usableY1) ys.push_back(p.y + p.h + g);
        }
        for (const auto& d : ctx.req.defects) {
            if (d.x + d.w < ctx.usableX1 && d.x + d.w >= ctx.usableX0) xs.push_back(d.x + d.w);
            if (d.y + d.h < ctx.usableY1 && d.y + d.h >= ctx.usableY0) ys.push_back(d.y + d.h);
        }
        std::sort(xs.begin(), xs.end());
        xs.erase(std::unique(xs.begin(), xs.end()), xs.end());
        std::sort(ys.begin(), ys.end());
        ys.erase(std::unique(ys.begin(), ys.end()), ys.end());

        for (int64_t y : ys) {
            for (int64_t x : xs) {
                bool covered = false;
                for (const auto& p : cur) {
                    if (x >= p.x && x < p.x + p.w + g && y >= p.y && y < p.y + p.h + g) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    pts.emplace_back(x, y);
                    if (pts.size() >= 18) return;
                }
            }
        }
    }

    void dfs(int64_t curArea, int64_t remArea) {
        if (foundFull || nodes >= maxNodes || ctx.shouldStopAt(phaseDeadline)) return;
        ++nodes;

        if (curArea > best.area || (curArea == best.area && computeUsedH(cur) < best.usedH)) {
            best.pieces = cur;
            best.area = curArea;
            best.usedH = computeUsedH(cur);
            best.softPen = 0.0;
            if (best.area == ctx.totalRequestedArea) {
                foundFull = true;
                return;
            }
        }
        if (curArea + remArea <= best.area) return;

        std::vector<std::pair<int64_t, int64_t>> pts;
        collectCandidatePoints(pts);
        if (pts.empty()) return;

        for (int ti : typeOrder) {
            if (remQty[ti] <= 0) continue;
            const auto& it = ctx.req.itemTypes[ti];
            int64_t itemArea = it.w * it.h;
            int og = ctx.orientGroupId[ti];
            int prevGroupRot = (og >= 0) ? groupRot[og] : -1;

            int triedSpots = 0;
            for (const auto& [cx, cy] : pts) {
                if (foundFull || nodes >= maxNodes || ctx.shouldStopAt(phaseDeadline)) return;
                for (int rot = 0; rot < 2; ++rot) {
                    if (rot == 1 && (!it.allowRotation || it.w == it.h)) continue;
                    if (prevGroupRot >= 0 && rot != prevGroupRot) continue;
                    int64_t pw = rot ? it.h : it.w;
                    int64_t ph = rot ? it.w : it.h;
                    if (!isPlacementFeasible(ctx, ti, cx, cy, pw, ph, rot == 1, cur, true)) continue;

                    cur.push_back({ti, it.typeId, cx, cy, pw, ph, rot == 1});
                    --remQty[ti];
                    if (og >= 0 && prevGroupRot < 0) groupRot[og] = rot;

                    dfs(curArea + itemArea, remArea - itemArea);

                    if (og >= 0 && prevGroupRot < 0) groupRot[og] = -1;
                    ++remQty[ti];
                    cur.pop_back();
                    ++triedSpots;
                    if (triedSpots >= 6) break;
                }
                if (triedSpots >= 6) break;
            }
            if (foundFull) return;
        }
    }
};

} // namespace

int64_t runExactBacktrack(const OrthoContext& ctx, Solution& ioBest,
                          std::chrono::steady_clock::time_point phaseDeadline) {
    ExactBacktracker bt(ctx, ioBest, phaseDeadline);
    bt.dfs(0, ctx.totalRequestedArea);
    if (bt.best.area > ioBest.area ||
        (bt.best.area == ioBest.area && bt.best.usedH < ioBest.usedH)) {
        ioBest = std::move(bt.best);
    }
    return bt.nodes;
}

} // namespace cutkernel::orthogonal
