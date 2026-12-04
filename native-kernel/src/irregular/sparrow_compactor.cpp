#include "cutkernel/irregular_internal.hpp"
#include "cutkernel/cde_proxy.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>
#include <vector>

namespace cutkernel::irregular {

namespace {

struct SparrowGrid {
    int64_t minX = 0, minY = 0, cellW = 1, cellH = 1;
    int gx = 1, gy = 1;
    std::vector<std::vector<size_t>> cells;
    mutable std::vector<uint32_t> mark;
    mutable uint32_t stamp = 1;

    void init(int64_t x0, int64_t y0, int64_t x1, int64_t y1, size_t nItems) {
        minX = x0; minY = y0;
        gx = 10;
        gy = std::clamp(static_cast<int>(nItems / 4 + 8), 8, 28);
        cellW = std::max<int64_t>(1, (x1 - x0 + gx - 1) / gx);
        cellH = std::max<int64_t>(1, (y1 - y0 + gy - 1) / gy);
        cells.assign(static_cast<size_t>(gx * gy), {});
        mark.assign(nItems + 4, 0);
        stamp = 1;
    }

    void rebuild(const std::vector<PlacementState>& ps) {
        for (auto& c : cells) c.clear();
        for (size_t i = 0; i < ps.size(); ++i) {
            const auto& b = ps[i].collBbox;
            int c0 = std::clamp(static_cast<int>((b.minX - minX) / cellW), 0, gx - 1);
            int c1 = std::clamp(static_cast<int>((b.maxX - minX) / cellW), 0, gx - 1);
            int r0 = std::clamp(static_cast<int>((b.minY - minY) / cellH), 0, gy - 1);
            int r1 = std::clamp(static_cast<int>((b.maxY - minY) / cellH), 0, gy - 1);
            for (int r = r0; r <= r1; ++r)
                for (int c = c0; c <= c1; ++c)
                    cells[static_cast<size_t>(r) * gx + c].push_back(i);
        }
    }

    template <typename Fn>
    void query(const IRect& box, Fn&& fn) const {
        int c0 = std::clamp(static_cast<int>((box.minX - minX) / cellW), 0, gx - 1);
        int c1 = std::clamp(static_cast<int>((box.maxX - minX) / cellW), 0, gx - 1);
        int r0 = std::clamp(static_cast<int>((box.minY - minY) / cellH), 0, gy - 1);
        int r1 = std::clamp(static_cast<int>((box.maxY - minY) / cellH), 0, gy - 1);
        uint32_t s = ++stamp;
        if (s == 0) {
            mark.assign(mark.size(), 0);
            s = ++stamp;
        }
        for (int r = r0; r <= r1; ++r) {
            for (int c = c0; c <= c1; ++c) {
                for (size_t idx : cells[static_cast<size_t>(r) * gx + c]) {
                    if (idx < mark.size() && mark[idx] != s) {
                        mark[idx] = s;
                        fn(idx);
                    }
                }
            }
        }
    }
};

struct SparrowState {
    const PreparedContext& ctx;
    const LaserModel* laser;
    std::vector<PlacementState> ps;
    SparrowGrid grid;
    size_t n = 0;
    std::vector<float> pairW; // n * n decaying GLS pair weights
    int64_t targetLen64 = 0;
    double maxSoftPen = 0.0;

    SparrowState(const PreparedContext& c, const LaserModel* lm,
                 const std::vector<PlacementState>& initPs, int64_t tgtLen, double maxSoft)
        : ctx(c), laser(lm), ps(initPs), n(initPs.size()),
          pairW(initPs.size() * initPs.size(), 0.0f),
          targetLen64(tgtLen), maxSoftPen(maxSoft) {
        grid.init(ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, ctx.maxY64, n);
        grid.rebuild(ps);
    }

    inline float getW(size_t i, size_t j) const { return pairW[i * n + j]; }
    inline void addW(size_t i, size_t j, float delta) {
        float v = std::min(12.0f, pairW[i * n + j] + delta);
        pairW[i * n + j] = pairW[j * n + i] = v;
    }
    void decayWeights(float factor) {
        for (float& w : pairW) w *= factor;
    }

    double evalItemEnergy(size_t i, int oriIdx, int64_t x64, int64_t y64,
                          int64_t* outPushX = nullptr, int64_t* outPushY = nullptr,
                          int* outHitNeighbor = nullptr) const {
        const auto& item = ctx.itemTypes[ps[i].typeIdx];
        const auto& ori = item.orientations[oriIdx];
        if (!isPlacementDomainFeasible(ctx, item, ori, x64, y64)) return 1e30;
        if (!ctx.isRectMaterial && !isInsideMaterialExact(ctx, ori, x64, y64)) return 1e30;

        double soft = 0.0;
        double obsPen = obstacleCollisionPenalty(ctx, item, ori, x64, y64, &soft);
        if (obsPen > 0.0 || soft > maxSoftPen + 1e-6) return 1e24 + obsPen + soft * 1e6;

        double lenOverflow = 0.0;
        if (ctx.req.preferBottom) {
            int64_t minAllowedY = ctx.maxY64 - targetLen64;
            int64_t topY = y64 + ori.exactBbox.minY;
            if (topY < minAllowedY) {
                double ov = static_cast<double>(minAllowedY - topY);
                lenOverflow = ov * ov * 4.0;
            }
        } else {
            int64_t botY = y64 + ori.exactBbox.maxY;
            if (botY > targetLen64) {
                double ov = static_cast<double>(botY - targetLen64);
                lenOverflow = ov * ov * 4.0;
            }
        }

        IRect box{ori.collBbox.minX + x64, ori.collBbox.minY + y64,
                  ori.collBbox.maxX + x64, ori.collBbox.maxY + y64};
        double total = lenOverflow;
        double maxPairPen = 0.0;
        int64_t bestPx = 0, bestPy = 0;
        int hitNb = -1;
        const bool needPush = (outPushX != nullptr || outPushY != nullptr);

        grid.query(box, [&](size_t j) {
            if (j == i) return;
            const auto& pj = ps[j];
            if (!box.intersects(pj.collBbox, 0)) return;
            const auto& oriB = ctx.itemTypes[pj.typeIdx].orientations[pj.oriIdx];
            int64_t px = 0, py = 0;
            double pen = pairCollisionPenalty(ctx, ori, x64, y64, oriB, pj.x64, pj.y64,
                                              needPush ? &px : nullptr, needPush ? &py : nullptr);
            if (pen > 0.0) {
                double w = 1.0 + static_cast<double>(getW(i, j));
                double wp = pen * w;
                total += wp;
                if (wp > maxPairPen) {
                    maxPairPen = wp;
                    bestPx = px;
                    bestPy = py;
                    hitNb = static_cast<int>(j);
                }
            }
        });

        if (outPushX) *outPushX = bestPx;
        if (outPushY) *outPushY = bestPy;
        if (outHitNeighbor) *outHitNeighbor = hitNb;
        return total;
    }

    double totalCollisionEnergy(std::vector<size_t>& colliding) const {
        colliding.clear();
        double sum = 0.0;
        for (size_t i = 0; i < n; ++i) {
            double e = evalItemEnergy(i, ps[i].oriIdx, ps[i].x64, ps[i].y64);
            if (e > 0.0) {
                colliding.push_back(i);
                sum += e;
            }
        }
        return sum;
    }

    void clampIntoTargetLen(std::mt19937_64& rng) {
        for (size_t i = 0; i < n; ++i) {
            const auto& item = ctx.itemTypes[ps[i].typeIdx];
            const auto& ori = item.orientations[ps[i].oriIdx];
            int64_t minX = 0, maxX = 0, minY = 0, maxY = 0;
            if (!oriDomainBounds(ctx, item, ori, targetLen64, minX, maxX, minY, maxY)) continue;
            bool moved = false;
            int64_t nx = std::clamp(ps[i].x64, minX, maxX);
            int64_t ny = std::clamp(ps[i].y64, minY, maxY);
            if (ny != ps[i].y64) {
                // Slight horizontal jitter when pushed inward from strip frontier
                int64_t jitter = static_cast<int64_t>(rng() % 201) - 100;
                nx = std::clamp(nx + jitter, minX, maxX);
                moved = true;
            }
            if (item.patternMatchX) nx = snapCoordI64(item, ori, nx, true, minX, maxX);
            if (item.patternMatchY) ny = snapCoordI64(item, ori, ny, false, minY, maxY);
            if (moved || nx != ps[i].x64 || ny != ps[i].y64) {
                ps[i].x64 = nx;
                ps[i].y64 = ny;
                updatePlacementBox(ctx, ps[i]);
            }
        }
        grid.rebuild(ps);
    }

    // Continuous 8-direction decaying coordinate descent down to 1 unit (0.01 mm).
    void continuousDescend(size_t i, int& ioOri, int64_t& ioX, int64_t& ioY,
                           double& ioEnergy, int64_t minX, int64_t maxX, int64_t minY, int64_t maxY,
                           int64_t initStep) const {
        const auto& item = ctx.itemTypes[ps[i].typeIdx];
        const auto& ori = item.orientations[ioOri];
        static constexpr int64_t DX[8] = {-1, 1, 0, 0, -1, 1, -1, 1};
        static constexpr int64_t DY[8] = {0, 0, -1, 1, -1, -1, 1, 1};

        int64_t step = std::max<int64_t>(1, initStep);
        while (step >= 1 && ioEnergy > 0.0) {
            bool improved = false;
            for (int d = 0; d < 8; ++d) {
                int64_t nx = std::clamp(ioX + DX[d] * step, minX, maxX);
                int64_t ny = std::clamp(ioY + DY[d] * step, minY, maxY);
                if (item.patternMatchX) nx = snapCoordI64(item, ori, nx, true, minX, maxX);
                if (item.patternMatchY) ny = snapCoordI64(item, ori, ny, false, minY, maxY);
                if (nx == ioX && ny == ioY) continue;
                double e = evalItemEnergy(i, ioOri, nx, ny);
                if (e < ioEnergy - 1e-6) {
                    ioX = nx;
                    ioY = ny;
                    ioEnergy = e;
                    improved = true;
                    if (ioEnergy <= 0.0) return;
                }
            }
            if (!improved) step /= 2;
        }
    }

    // Multi-scale sampling + continuous coordinate descent for one item.
    bool searchItemSpot(size_t i, std::mt19937_64& rng, bool fineMode) {
        const auto& item = ctx.itemTypes[ps[i].typeIdx];
        const int numOri = static_cast<int>(item.orientations.size());
        const int fixedDeg = (item.orientGroupIdx >= 0) ? resolveGroupFixedAngle(ctx, ps, i, ps[i].typeIdx) : -1;

        std::vector<int> candOris;
        if (fixedDeg >= 0) {
            for (int oi = 0; oi < numOri; ++oi)
                if (normAngleDeg(item.orientations[oi].angleDeg) == fixedDeg) candOris.push_back(oi);
        } else if (numOri <= 8) {
            candOris.resize(static_cast<size_t>(numOri));
            std::iota(candOris.begin(), candOris.end(), 0);
        } else {
            // Dense-angle mode: probe current, local +/-1, +/-2 neighbors, and 4 random angles.
            int cur = ps[i].oriIdx;
            candOris.push_back(cur);
            static constexpr int OFF[4] = {-1, 1, -2, 2};
            for (int o : OFF) candOris.push_back((cur + o + numOri) % numOri);
            for (int k = 0; k < 4; ++k) {
                int r = static_cast<int>(rng() % static_cast<uint64_t>(numOri));
                if (std::find(candOris.begin(), candOris.end(), r) == candOris.end()) candOris.push_back(r);
            }
        }

        int64_t pushX = 0, pushY = 0;
        double curE = evalItemEnergy(i, ps[i].oriIdx, ps[i].x64, ps[i].y64, &pushX, &pushY);
        if (curE <= 0.0) return false;

        double bestE = curE;
        int bestOri = ps[i].oriIdx;
        int64_t bestX = ps[i].x64, bestY = ps[i].y64;

        const int localProbes = fineMode ? 6 : 10;
        const int globalProbes = fineMode ? 4 : 10;

        for (int oi : candOris) {
            const auto& ori = item.orientations[oi];
            int64_t minX = 0, maxX = 0, minY = 0, maxY = 0;
            if (!oriDomainBounds(ctx, item, ori, targetLen64, minX, maxX, minY, maxY)) continue;
            const int64_t spanX = std::max<int64_t>(1, maxX - minX);
            const int64_t spanY = std::max<int64_t>(1, maxY - minY);
            const int64_t localRad = std::max<int64_t>(150, std::min(ori.width64, ori.height64));

            auto evalCandidate = [&](int64_t cx, int64_t cy) {
                cx = std::clamp(cx, minX, maxX);
                cy = std::clamp(cy, minY, maxY);
                if (item.patternMatchX) cx = snapCoordI64(item, ori, cx, true, minX, maxX);
                if (item.patternMatchY) cy = snapCoordI64(item, ori, cy, false, minY, maxY);
                double e = evalItemEnergy(i, oi, cx, cy);
                if (e < bestE - 1e-6) {
                    bestE = e;
                    bestOri = oi;
                    bestX = cx;
                    bestY = cy;
                }
            };

            // 1) Push-vector jump from current collision normal
            if (oi == ps[i].oriIdx && (pushX != 0 || pushY != 0)) {
                evalCandidate(ps[i].x64 + pushX, ps[i].y64 + pushY);
                evalCandidate(ps[i].x64 + pushX * 3 / 2, ps[i].y64 + pushY * 3 / 2);
            } else if (oi != ps[i].oriIdx) {
                evalCandidate(ps[i].x64, ps[i].y64);
            }

            // 2) Local multi-scale neighborhood sampling
            for (int k = 0; k < localProbes && bestE > 0.0; ++k) {
                int64_t rad = (k < localProbes / 2) ? (localRad / 3) : localRad;
                int64_t dx = static_cast<int64_t>(rng() % static_cast<uint64_t>(2 * rad + 1)) - rad;
                int64_t dy = static_cast<int64_t>(rng() % static_cast<uint64_t>(2 * rad + 1)) - rad;
                evalCandidate(ps[i].x64 + dx, ps[i].y64 + dy);
            }

            // 3) Global domain probes inside targetLen64
            for (int k = 0; k < globalProbes && bestE > 0.0; ++k) {
                int64_t gx = minX + static_cast<int64_t>(rng() % static_cast<uint64_t>(spanX + 1));
                int64_t gy = minY + static_cast<int64_t>(rng() % static_cast<uint64_t>(spanY + 1));
                evalCandidate(gx, gy);
            }
        }

        // 4) Continuous 8-direction decaying coordinate descent from best candidate down to 1 unit (0.01 mm)
        {
            const auto& ori = item.orientations[bestOri];
            int64_t minX = 0, maxX = 0, minY = 0, maxY = 0;
            if (oriDomainBounds(ctx, item, ori, targetLen64, minX, maxX, minY, maxY)) {
                int64_t initStep = fineMode
                    ? std::max<int64_t>(32, std::min(ori.width64, ori.height64) / 8)
                    : std::max<int64_t>(128, std::min(ori.width64, ori.height64) / 4);
                continuousDescend(i, bestOri, bestX, bestY, bestE, minX, maxX, minY, maxY, initStep);
            }
        }

        if (bestE < curE - 1e-6) {
            ps[i].oriIdx = bestOri;
            ps[i].x64 = bestX;
            ps[i].y64 = bestY;
            updatePlacementBox(ctx, ps[i]);
            grid.rebuild(ps);
            return true;
        }
        return false;
    }

    // Multi-item simultaneous cluster separation (sparrow move_items_multi):
    // Moves colliding pair (i, j) apart along opposite push/orthogonal vectors together.
    bool tryMoveItemsMulti(size_t i, std::mt19937_64& rng) {
        int64_t px = 0, py = 0;
        int nb = -1;
        double eI = evalItemEnergy(i, ps[i].oriIdx, ps[i].x64, ps[i].y64, &px, &py, &nb);
        if (eI <= 0.0 || nb < 0 || static_cast<size_t>(nb) >= n) return false;
        size_t j = static_cast<size_t>(nb);
        double eJ = evalItemEnergy(j, ps[j].oriIdx, ps[j].x64, ps[j].y64);
        double baseSum = eI + eJ;

        const auto& itemI = ctx.itemTypes[ps[i].typeIdx];
        const auto& oriI = itemI.orientations[ps[i].oriIdx];
        const auto& itemJ = ctx.itemTypes[ps[j].typeIdx];
        const auto& oriJ = itemJ.orientations[ps[j].oriIdx];
        int64_t minXi, maxXi, minYi, maxYi, minXj, maxXj, minYj, maxYj;
        if (!oriDomainBounds(ctx, itemI, oriI, targetLen64, minXi, maxXi, minYi, maxYi)) return false;
        if (!oriDomainBounds(ctx, itemJ, oriJ, targetLen64, minXj, maxXj, minYj, maxYj)) return false;

        PlacementState origI = ps[i], origJ = ps[j];
        int64_t baseDx = (px == 0 && py == 0) ? 120 : px;
        int64_t baseDy = (px == 0 && py == 0) ? 120 : py;

        // Try 4 opposing shift proposals: direct push, 1.3x push, orthogonal+, orthogonal-
        const std::array<std::pair<int64_t, int64_t>, 4> shifts = {{
            {baseDx * 6 / 10, baseDy * 6 / 10},
            {baseDx * 9 / 10, baseDy * 9 / 10},
            {-baseDy * 6 / 10, baseDx * 6 / 10},
            {baseDy * 6 / 10, -baseDx * 6 / 10}
        }};

        for (const auto& sh : shifts) {
            int64_t jit = static_cast<int64_t>(rng() % 61) - 30;
            int64_t nxi = std::clamp(origI.x64 + sh.first + jit, minXi, maxXi);
            int64_t nyi = std::clamp(origI.y64 + sh.second, minYi, maxYi);
            int64_t nxj = std::clamp(origJ.x64 - sh.first - jit, minXj, maxXj);
            int64_t nyj = std::clamp(origJ.y64 - sh.second, minYj, maxYj);
            if (itemI.patternMatchX) nxi = snapCoordI64(itemI, oriI, nxi, true, minXi, maxXi);
            if (itemI.patternMatchY) nyi = snapCoordI64(itemI, oriI, nyi, false, minYi, maxYi);
            if (itemJ.patternMatchX) nxj = snapCoordI64(itemJ, oriJ, nxj, true, minXj, maxXj);
            if (itemJ.patternMatchY) nyj = snapCoordI64(itemJ, oriJ, nyj, false, minYj, maxYj);

            ps[i].x64 = nxi; ps[i].y64 = nyi; updatePlacementBox(ctx, ps[i]);
            ps[j].x64 = nxj; ps[j].y64 = nyj; updatePlacementBox(ctx, ps[j]);
            grid.rebuild(ps);

            double newSum = evalItemEnergy(i, ps[i].oriIdx, ps[i].x64, ps[i].y64)
                          + evalItemEnergy(j, ps[j].oriIdx, ps[j].x64, ps[j].y64);
            if (newSum < baseSum - 1e-6) {
                return true;
            }
            ps[i] = origI;
            ps[j] = origJ;
        }
        grid.rebuild(ps);
        return false;
    }

    bool separate(std::mt19937_64& rng,
                  std::chrono::steady_clock::time_point phaseDeadline,
                  int maxRounds, bool fineMode) {
        std::vector<size_t> colliding;
        double curE = totalCollisionEnergy(colliding);
        if (curE <= 0.0) return true;

        int stagnant = 0;
        for (int round = 0; round < maxRounds && !ctx.shouldStopAt(phaseDeadline); ++round) {
            std::shuffle(colliding.begin(), colliding.end(), rng);
            bool anyMoved = false;
            for (size_t idx : colliding) {
                if (ctx.shouldStopAt(phaseDeadline)) break;
                if (searchItemSpot(idx, rng, fineMode)) {
                    anyMoved = true;
                } else if (tryMoveItemsMulti(idx, rng)) {
                    anyMoved = true;
                }
            }
            double nextE = totalCollisionEnergy(colliding);
            if (nextE <= 0.0) return true;

            if (nextE < curE - 1e-3) {
                curE = nextE;
                stagnant = 0;
            } else {
                ++stagnant;
                // Update decaying GLS pair weights for persistent collisions
                for (size_t idx : colliding) {
                    int nb = -1;
                    evalItemEnergy(idx, ps[idx].oriIdx, ps[idx].x64, ps[idx].y64, nullptr, nullptr, &nb);
                    if (nb >= 0 && static_cast<size_t>(nb) < n) {
                        addW(idx, static_cast<size_t>(nb), 0.35f);
                    }
                }
                if ((round & 3) == 3) decayWeights(0.92f);
                if (!anyMoved && stagnant >= (fineMode ? 5 : 8)) break;
            }
        }
        return totalCollisionEnergy(colliding) <= 0.0;
    }
};

double computeMaxSoftPenalty(const PreparedContext& ctx, const std::vector<PlacementState>& ps) {
    double maxS = 0.0;
    for (const auto& p : ps) {
        double s = 0.0;
        const auto& item = ctx.itemTypes[p.typeIdx];
        obstacleCollisionPenalty(ctx, item, item.orientations[p.oriIdx], p.x64, p.y64, &s);
        maxS = std::max(maxS, s);
    }
    return maxS;
}

bool tryAdoptCandidate(const PreparedContext& ctx, const LaserModel* laser,
                       const std::vector<PlacementState>& candPs,
                       SolutionState& bestSol, SharedBestStrip* sharedBest,
                       std::chrono::steady_clock::time_point deadline) {
    std::vector<PlacementState> compactPs = candPs;
    compactDirectional(ctx, compactPs, ctx.maxY64,
                       std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(60)));
    int64_t newLen = computeUsedLength64(ctx, compactPs);
    if (newLen >= bestSol.usedLength64) return false;
    if (!validateSolutionExact(ctx, compactPs)) return false;

    SolutionState cand = bestSol;
    cand.placements = std::move(compactPs);
    cand.placedCount = static_cast<int>(cand.placements.size());
    cand.placedAreaMm2 = computeSolutionArea(ctx, cand.placements);
    cand.usedLength64 = newLen;
    cand.complete = (cand.placedCount == ctx.totalRequested);
    if (laser && laser->active) {
        cand.softPenalty = evaluateLaserSolution(ctx, *laser, cand.placements).softPenalty;
    }
    if (computeFitness(ctx, cand) < computeFitness(ctx, bestSol)) {
        bestSol = std::move(cand);
        publishSharedBest(sharedBest, bestSol);
        return true;
    }
    return false;
}

// In-place angle polish during Compression phase (especially effective for dense/free rotation).
bool anglePolishPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                     int64_t& ioUsedLen64, double maxSoftPen,
                     std::chrono::steady_clock::time_point deadline) {
    if (ps.empty()) return false;
    bool improved = false;
    SparrowGrid grid;
    grid.init(ctx.trimLeft64, ctx.minY64, ctx.trimRightX64, ctx.maxY64, ps.size());
    grid.rebuild(ps);

    // Focus on pieces near the strip frontier first
    std::vector<size_t> order(ps.size());
    std::iota(order.begin(), order.end(), 0);
    std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
        return ctx.req.preferBottom ? (ps[a].exactBbox.minY < ps[b].exactBbox.minY)
                                    : (ps[a].exactBbox.maxY > ps[b].exactBbox.maxY);
    });

    size_t limit = std::min<size_t>(order.size(), 16);
    for (size_t k = 0; k < limit && !ctx.shouldStopAt(deadline); ++k) {
        size_t i = order[k];
        const auto& item = ctx.itemTypes[ps[i].typeIdx];
        const int numOri = static_cast<int>(item.orientations.size());
        if (numOri <= 1) continue;
        if (item.orientGroupIdx >= 0) continue;

        int curOri = ps[i].oriIdx;
        int64_t curX = ps[i].x64, curY = ps[i].y64;
        std::vector<int> tryOris;
        if (numOri <= 12) {
            for (int oi = 0; oi < numOri; ++oi) if (oi != curOri) tryOris.push_back(oi);
        } else {
            static constexpr int OFF[6] = {-1, 1, -2, 2, -4, 4};
            for (int o : OFF) tryOris.push_back((curOri + o + numOri) % numOri);
        }

        for (int oi : tryOris) {
            if (ctx.shouldStopAt(deadline)) break;
            const auto& ori = item.orientations[oi];
            int64_t minX = 0, maxX = 0, minY = 0, maxY = 0;
            if (!oriDomainBounds(ctx, item, ori, ioUsedLen64, minX, maxX, minY, maxY)) continue;
            int64_t nx = std::clamp(curX, minX, maxX);
            int64_t ny = std::clamp(curY, minY, maxY);
            if (item.patternMatchX) nx = snapCoordI64(item, ori, nx, true, minX, maxX);
            if (item.patternMatchY) ny = snapCoordI64(item, ori, ny, false, minY, maxY);

            double soft = 0.0;
            if (obstacleCollisionPenalty(ctx, item, ori, nx, ny, &soft) > 0.0 || soft > maxSoftPen + 1e-6) continue;
            IRect box{ori.collBbox.minX + nx, ori.collBbox.minY + ny,
                      ori.collBbox.maxX + nx, ori.collBbox.maxY + ny};
            bool hit = false;
            grid.query(box, [&](size_t j) {
                if (hit || j == i) return;
                const auto& pj = ps[j];
                if (!box.intersects(pj.collBbox, 0)) return;
                const auto& oriB = ctx.itemTypes[pj.typeIdx].orientations[pj.oriIdx];
                if (cdeFastIntersects(ctx, ori, nx, ny, oriB, pj.x64, pj.y64)) hit = true;
            });
            if (hit) continue;

            int64_t oldEdge = ctx.req.preferBottom ? ps[i].exactBbox.minY : ps[i].exactBbox.maxY;
            int64_t newEdge = ctx.req.preferBottom ? (ny + ori.exactBbox.minY) : (ny + ori.exactBbox.maxY);
            bool betterEdge = ctx.req.preferBottom ? (newEdge > oldEdge) : (newEdge < oldEdge);
            if (betterEdge) {
                ps[i].oriIdx = oi;
                ps[i].x64 = nx;
                ps[i].y64 = ny;
                updatePlacementBox(ctx, ps[i]);
                grid.rebuild(ps);
                improved = true;
                break;
            }
        }
    }
    if (improved) {
        compactDirectional(ctx, ps, ctx.maxY64, deadline);
        ioUsedLen64 = computeUsedLength64(ctx, ps);
    }
    return improved;
}

} // namespace

bool sparrowOptimizeStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                          std::chrono::steady_clock::time_point deadline,
                          uint64_t seedBase, SharedBestStrip* sharedBest, const LaserModel* laser) {
    (void)nfp;
    if (!bestSol.complete || bestSol.placements.size() < 2) return false;
    auto now = std::chrono::steady_clock::now();
    if (now >= deadline) return false;

    std::mt19937_64 rng(seedBase ? seedBase : 2026120401ULL);
    const double maxSoft = computeMaxSoftPenalty(ctx, bestSol.placements);
    auto totalWin = deadline - now;
    auto exploreDeadline = now + totalWin * 65 / 100;
    bool anyImproved = false;

    // Phase 1: Exploration (65% budget) — adaptive strip-length shrink + continuous separation
    double shrinkStep = (bestSol.placements.size() > 60) ? 0.018 : 0.032;
    int fails = 0;
    while (!ctx.shouldStopAt(exploreDeadline)) {
        syncSharedBest(sharedBest, bestSol);
        int64_t baseLen = bestSol.usedLength64;
        int64_t delta = std::max<int64_t>(80, static_cast<int64_t>(std::llround(baseLen * shrinkStep)));
        int64_t targetLen = std::max<int64_t>(100, baseLen - delta);

        SparrowState st(ctx, laser, bestSol.placements, targetLen, maxSoft);
        st.clampIntoTargetLen(rng);

        auto roundDead = std::min(exploreDeadline,
            std::chrono::steady_clock::now() + std::chrono::milliseconds(bestSol.placements.size() > 60 ? 220 : 140));
        if (st.separate(rng, roundDead, 22, false)) {
            if (tryAdoptCandidate(ctx, laser, st.ps, bestSol, sharedBest, exploreDeadline)) {
                anyImproved = true;
                fails = 0;
                shrinkStep = std::min(0.045, shrinkStep * 1.15);
                continue;
            }
        }
        ++fails;
        shrinkStep = std::max(0.004, shrinkStep * 0.72);
        if (fails >= 6) {
            fails = 0;
            shrinkStep = (bestSol.placements.size() > 60) ? 0.015 : 0.025;
        }
    }

    // Phase 2: Compression (35% budget) — fine progressive shrink (1.2% -> 0.15%) + angle polish
    syncSharedBest(sharedBest, bestSol);
    double compStep = 0.012;
    while (!ctx.shouldStopAt(deadline)) {
        syncSharedBest(sharedBest, bestSol);
        int64_t baseLen = bestSol.usedLength64;
        int64_t delta = std::max<int64_t>(30, static_cast<int64_t>(std::llround(baseLen * compStep)));
        int64_t targetLen = std::max<int64_t>(100, baseLen - delta);

        SparrowState st(ctx, laser, bestSol.placements, targetLen, maxSoft);
        st.clampIntoTargetLen(rng);

        auto roundDead = std::min(deadline,
            std::chrono::steady_clock::now() + std::chrono::milliseconds(110));
        if (st.separate(rng, roundDead, 16, true)) {
            if (tryAdoptCandidate(ctx, laser, st.ps, bestSol, sharedBest, deadline)) {
                anyImproved = true;
                continue;
            }
        }
        compStep *= 0.65;
        if (compStep < 0.0015) break;
    }

    // Final in-place angle polish within Compression budget
    if (!ctx.shouldStopAt(deadline)) {
        std::vector<PlacementState> polished = bestSol.placements;
        int64_t polLen = bestSol.usedLength64;
        if (anglePolishPass(ctx, polished, polLen, maxSoft, deadline) && polLen < bestSol.usedLength64) {
            if (tryAdoptCandidate(ctx, laser, polished, bestSol, sharedBest, deadline)) {
                anyImproved = true;
            }
        }
    }

    return anyImproved;
}

} // namespace cutkernel::irregular
