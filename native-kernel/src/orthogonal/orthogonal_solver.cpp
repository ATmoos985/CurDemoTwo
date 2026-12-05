#include "orthogonal_internal.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <limits>
#include <numeric>
#include <random>
#include <unordered_map>
#include <vector>

namespace cutkernel::orthogonal {

namespace {

OrthoContext buildContext(const SolveRequest& req, IncumbentCallback onIncumbent) {
    OrthoContext ctx{req};
    ctx.effGap = std::max<int64_t>(0, std::max(req.kerf, req.pieceGap));
    ctx.usableX0 = std::max<int64_t>(0, req.trimLeft);
    ctx.usableY0 = std::max<int64_t>(0, req.trimTop);
    ctx.usableX1 = std::max<int64_t>(ctx.usableX0, req.rollW - std::max<int64_t>(0, req.trimRight));
    ctx.usableY1 = std::max<int64_t>(ctx.usableY0, req.rollH - std::max<int64_t>(0, req.trimBottom));
    ctx.startTime = std::chrono::steady_clock::now();
    ctx.deadline = ctx.startTime + std::chrono::milliseconds(std::max<int64_t>(50, req.timeLimitMs));
    ctx.progress = std::make_shared<SolveProgressMonitor>(
        ctx.startTime, ctx.deadline, req.stagnationMs, req.streamIncumbents, std::move(onIncumbent));

    std::unordered_map<std::string, int> ogMap, kgMap;
    ctx.isHardDefect.resize(req.itemTypes.size());
    ctx.orientGroupId.assign(req.itemTypes.size(), -1);
    ctx.kitGroupId.assign(req.itemTypes.size(), -1);

    for (size_t i = 0; i < req.itemTypes.size(); ++i) {
        const auto& it = req.itemTypes[i];
        if (it.qty > 0 && it.w > 0 && it.h > 0) {
            ctx.totalRequested += it.qty;
            ctx.totalRequestedArea += static_cast<int64_t>(it.qty) * it.w * it.h;
        }
        ctx.isHardDefect[i].assign(req.defects.size(), it.useExplicitHardDefects ? 0 : 1);
        if (it.useExplicitHardDefects) {
            for (size_t di = 0; di < req.defects.size(); ++di) {
                if (std::find(it.hardDefectIds.begin(), it.hardDefectIds.end(), req.defects[di].id) != it.hardDefectIds.end()) {
                    ctx.isHardDefect[i][di] = 1;
                }
            }
        }
        if (!it.orientationGroupId.empty()) {
            auto [p, ins] = ogMap.emplace(it.orientationGroupId, ctx.numOrientGroups);
            if (ins) ++ctx.numOrientGroups;
            ctx.orientGroupId[i] = p->second;
        }
        if (!it.kitGroupId.empty()) {
            auto [p, ins] = kgMap.emplace(it.kitGroupId, ctx.numKitGroups);
            if (ins) ++ctx.numKitGroups;
            ctx.kitGroupId[i] = p->second;
        }
    }
    return ctx;
}

bool patternOkAxis(int64_t physCoord, int64_t anchor, int64_t phase, int64_t period, int64_t tol) {
    if (period <= 0) return true;
    int64_t diff = (physCoord + anchor - phase) % period;
    if (diff < 0) diff += period;
    int64_t err = std::min(diff, period - diff);
    return err <= tol;
}

void splitFreeRects(std::vector<Rect>& freeRects, const Rect& excl, FreeRectScratch& scratch) {
    auto& next = scratch.next;
    next.clear();
    if (next.capacity() < freeRects.size() + 8) next.reserve(freeRects.size() + 8);
    for (const auto& r : freeRects) {
        if (!rectsOverlap(r, excl)) {
            next.push_back(r);
            continue;
        }
        if (excl.x > r.x) next.push_back({r.x, r.y, excl.x - r.x, r.h});
        if (excl.x2() < r.x2()) next.push_back({excl.x2(), r.y, r.x2() - excl.x2(), r.h});
        if (excl.y > r.y) next.push_back({r.x, r.y, r.w, excl.y - r.y});
        if (excl.y2() < r.y2()) next.push_back({r.x, excl.y2(), r.w, r.y2() - excl.y2()});
    }
    if (next.size() > 600) {
        std::sort(next.begin(), next.end(), [](const Rect& a, const Rect& b) {
            return a.area() > b.area();
        });
        next.resize(600);
    }
    auto& dead = scratch.dead;
    dead.assign(next.size(), 0);
    for (size_t i = 0; i < next.size(); ++i) {
        if (dead[i]) continue;
        for (size_t j = i + 1; j < next.size(); ++j) {
            if (dead[j]) continue;
            if (rectContains(next[i], next[j])) { dead[j] = 1; }
            else if (rectContains(next[j], next[i])) { dead[i] = 1; break; }
        }
    }
    freeRects.clear();
    for (size_t i = 0; i < next.size(); ++i) {
        if (!dead[i] && next[i].w > 0 && next[i].h > 0) freeRects.push_back(next[i]);
    }
}

std::vector<Rect> buildInitialFreeRects(const OrthoContext& ctx, bool subtractAllDefects, FreeRectScratch& scratch) {
    std::vector<Rect> fr;
    if (ctx.usableX1 > ctx.usableX0 && ctx.usableY1 > ctx.usableY0) {
        fr.push_back({ctx.usableX0, ctx.usableY0, ctx.usableX1 - ctx.usableX0, ctx.usableY1 - ctx.usableY0});
    }
    if (subtractAllDefects) {
        for (const auto& d : ctx.req.defects) {
            if (d.w > 0 && d.h > 0) splitFreeRects(fr, {d.x, d.y, d.w, d.h}, scratch);
        }
    }
    return fr;
}

int64_t computeContactScore(const OrthoContext& ctx, const std::vector<PlacedItem>& placed,
                            int64_t x, int64_t y, int64_t w, int64_t h) {
    int64_t score = 0;
    if (x == ctx.usableX0 || x + w == ctx.usableX1) score += h;
    if (y == ctx.usableY0 || y + h == ctx.usableY1) score += w;
    const int64_t g = ctx.effGap;
    for (const auto& p : placed) {
        if (p.x == x + w + g || p.x + p.w + g == x) {
            int64_t ov = std::min(y + h, p.y + p.h) - std::max(y, p.y);
            if (ov > 0) score += ov;
        }
        if (p.y == y + h + g || p.y + p.h + g == y) {
            int64_t ov = std::min(x + w, p.x + p.w) - std::max(x, p.x);
            if (ov > 0) score += ov;
        }
    }
    return score;
}

bool isBetterSolution(const Solution& a, const Solution& b) {
    if (a.area != b.area) return a.area > b.area;
    if (std::abs(a.softPen - b.softPen) > 1e-3) return a.softPen < b.softPen;
    if (a.pieces.size() != b.pieces.size()) return a.pieces.size() > b.pieces.size();
    return a.usedH < b.usedH;
}

enum class MaxRectsRule { BSSF, BLSF, BAF, BL, CP, BL_TIGHT };

Solution runMaxRectsOrder(const OrthoContext& ctx,
                          const std::vector<int>& itemSeq,
                          MaxRectsRule rule,
                          bool avoidSoftDefects,
                          const std::vector<PlacedItem>& seedPlaced = {}) {
    Solution sol;
    sol.pieces = seedPlaced;
    bool allDefectsHard = true;
    for (size_t i = 0; i < ctx.req.itemTypes.size(); ++i) {
        if (ctx.req.itemTypes[i].useExplicitHardDefects) { allDefectsHard = false; break; }
    }
    FreeRectScratch scratch;
    std::vector<Rect> freeRects = buildInitialFreeRects(ctx, allDefectsHard, scratch);
    std::vector<int> groupRot(ctx.numOrientGroups, -1);

    for (const auto& p : seedPlaced) {
        sol.area += p.w * p.h;
        int og = ctx.orientGroupId[p.typeIdx];
        if (og >= 0 && groupRot[og] < 0) groupRot[og] = p.rotated ? 1 : 0;
        int64_t g = ctx.effGap;
        splitFreeRects(freeRects, {p.x - g, p.y - g, p.w + 2 * g, p.h + 2 * g}, scratch);
    }

    for (int ti : itemSeq) {
        if (ctx.shouldStop()) break;
        const auto& it = ctx.req.itemTypes[ti];
        const int64_t itemMinX = std::max(ctx.usableX0, it.minX);
        const int64_t itemMaxX = (it.maxX > 0) ? std::min(ctx.usableX1, it.maxX) : ctx.usableX1;
        int og = ctx.orientGroupId[ti];
        int fixedRot = (og >= 0) ? groupRot[og] : -1;

        bool found = false;
        int64_t bestS1 = std::numeric_limits<int64_t>::max();
        int64_t bestS2 = std::numeric_limits<int64_t>::max();
        PlacedItem bestPi{};
        double bestSoft = 0.0;

        for (int rot = 0; rot < 2; ++rot) {
            if (rot == 1 && (!it.allowRotation || it.w == it.h)) continue;
            if (fixedRot >= 0 && rot != fixedRot) continue;
            int64_t pw = rot ? it.h : it.w;
            int64_t ph = rot ? it.w : it.h;
            if (itemMaxX - itemMinX < pw || ctx.usableY1 - ctx.usableY0 < ph) continue;

            for (const auto& fr : freeRects) {
                if (fr.w < pw || fr.h < ph) continue;
                int64_t cx = std::max(fr.x, itemMinX);
                int64_t cy = fr.y;
                if (cx + pw > fr.x2() || cx + pw > itemMaxX) continue;

                int64_t s1 = 0, s2 = 0;
                if (rule != MaxRectsRule::CP) {
                    int64_t leftX = fr.w - pw, leftY = fr.h - ph;
                    switch (rule) {
                        case MaxRectsRule::BSSF: s1 = std::min(leftX, leftY); s2 = std::max(leftX, leftY); break;
                        case MaxRectsRule::BLSF: s1 = std::max(leftX, leftY); s2 = std::min(leftX, leftY); break;
                        case MaxRectsRule::BAF:  s1 = fr.area() - pw * ph; s2 = std::min(leftX, leftY); break;
                        case MaxRectsRule::BL:   s1 = cy + ph; s2 = cx; break;
                        case MaxRectsRule::BL_TIGHT: s1 = cy; s2 = cx; break;
                        default: break;
                    }
                    if (found && (s1 > bestS1 || (s1 == bestS1 && s2 >= bestS2))) continue;
                }

                double soft = 0.0;
                if (!isPlacementFeasible(ctx, ti, cx, cy, pw, ph, rot == 1, sol.pieces, avoidSoftDefects, &soft)) {
                    continue;
                }

                if (rule == MaxRectsRule::CP) {
                    s1 = -computeContactScore(ctx, sol.pieces, cx, cy, pw, ph);
                    s2 = cy + ph;
                }
                if (soft > 0.0) s1 += static_cast<int64_t>(1e12);

                if (!found || s1 < bestS1 || (s1 == bestS1 && s2 < bestS2)) {
                    found = true;
                    bestS1 = s1;
                    bestS2 = s2;
                    bestSoft = soft;
                    bestPi = {ti, it.typeId, cx, cy, pw, ph, rot == 1};
                }
            }
        }

        if (found) {
            sol.pieces.push_back(bestPi);
            sol.area += bestPi.w * bestPi.h;
            sol.softPen += bestSoft;
            if (og >= 0 && groupRot[og] < 0) groupRot[og] = bestPi.rotated ? 1 : 0;
            int64_t g = ctx.effGap;
            splitFreeRects(freeRects, {bestPi.x - g, bestPi.y - g, bestPi.w + 2 * g, bestPi.h + 2 * g}, scratch);
        }
    }
    sol.usedH = computeUsedH(sol.pieces);
    return sol;
}

std::vector<int> buildItemOrder(const OrthoContext& ctx, int strategy, std::mt19937_64& rng) {
    std::vector<int> seq;
    seq.reserve(static_cast<size_t>(ctx.totalRequested));
    std::vector<int> types;
    for (size_t i = 0; i < ctx.req.itemTypes.size(); ++i) {
        if (ctx.req.itemTypes[i].qty > 0 && ctx.req.itemTypes[i].w > 0 && ctx.req.itemTypes[i].h > 0) {
            types.push_back(static_cast<int>(i));
        }
    }
    if (strategy == 6 && ctx.numKitGroups > 0) {
        std::vector<int> rem(ctx.req.itemTypes.size(), 0);
        for (int ti : types) rem[ti] = ctx.req.itemTypes[ti].qty;
        bool more = true;
        while (more) {
            more = false;
            for (int ti : types) {
                int take = std::min(rem[ti], std::max(1, ctx.req.itemTypes[ti].kitRatio));
                for (int k = 0; k < take; ++k) seq.push_back(ti);
                rem[ti] -= take;
                if (rem[ti] > 0) more = true;
            }
        }
        return seq;
    }

    std::sort(types.begin(), types.end(), [&](int a, int b) {
        const auto& ia = ctx.req.itemTypes[a];
        const auto& ib = ctx.req.itemTypes[b];
        switch (strategy) {
            case 0: return ia.w * ia.h > ib.w * ib.h;
            case 1: return std::max(ia.w, ia.h) > std::max(ib.w, ib.h);
            case 2: return ia.h != ib.h ? ia.h > ib.h : ia.w > ib.w;
            case 3: return ia.w != ib.w ? ia.w > ib.w : ia.h > ib.h;
            case 4: return (ia.w + ia.h) > (ib.w + ib.h);
            case 5: return std::min(ia.w, ia.h) > std::min(ib.w, ib.h);
            default: return ia.w * ia.h > ib.w * ib.h;
        }
    });
    for (int ti : types) {
        for (int k = 0; k < ctx.req.itemTypes[ti].qty; ++k) seq.push_back(ti);
    }
    if (strategy >= 7) {
        for (size_t i = 0; i + 1 < seq.size(); ++i) {
            if ((rng() % 100) < 28) {
                size_t j = std::min(seq.size() - 1, i + 1 + static_cast<size_t>(rng() % 5));
                std::swap(seq[i], seq[j]);
            }
        }
    }
    return seq;
}

void extractCutsAndRemnants(const OrthoContext& ctx, const std::vector<PlacedItem>& pieces,
                            std::vector<CutLineOut>& outCuts, std::vector<RemnantOut>& outRemnants) {
    outCuts.clear();
    outRemnants.clear();

    const int64_t hk = std::max<int64_t>(0, ctx.req.kerf / 2);
    outCuts.reserve(pieces.size() * 4);
    for (const auto& p : pieces) {
        int64_t x0 = std::max<int64_t>(0, p.x - hk);
        int64_t x1 = std::min<int64_t>(ctx.req.rollW, p.x + p.w + hk);
        int64_t y0 = std::max<int64_t>(0, p.y - hk);
        int64_t y1 = std::min<int64_t>(ctx.req.rollH, p.y + p.h + hk);
        if (y0 > 0 && y0 < ctx.req.rollH && x1 > x0) outCuts.push_back({true, y0, x0, x1, 1});
        if (y1 > 0 && y1 < ctx.req.rollH && x1 > x0) outCuts.push_back({true, y1, x0, x1, 1});
        if (x0 > 0 && x0 < ctx.req.rollW && y1 > y0) outCuts.push_back({false, x0, y0, y1, 1});
        if (x1 > 0 && x1 < ctx.req.rollW && y1 > y0) outCuts.push_back({false, x1, y0, y1, 1});
    }

    if (ctx.req.minReusableW <= 0 && ctx.req.minReusableH <= 0) return;
    FreeRectScratch scratch;
    std::vector<Rect> fr = buildInitialFreeRects(ctx, true, scratch);
    const int64_t g = ctx.effGap;
    for (const auto& p : pieces) {
        splitFreeRects(fr, {p.x - g, p.y - g, p.w + 2 * g, p.h + 2 * g}, scratch);
    }
    std::sort(fr.begin(), fr.end(), [](const Rect& a, const Rect& b) { return a.area() > b.area(); });
    std::vector<Rect> chosen;
    for (const auto& r : fr) {
        if (r.w < ctx.req.minReusableW || r.h < ctx.req.minReusableH) continue;
        bool overlap = false;
        for (const auto& c : chosen) {
            if (rectsOverlap(r, c)) { overlap = true; break; }
        }
        if (!overlap) {
            chosen.push_back(r);
            outRemnants.push_back({r.x, r.y, r.w, r.h});
            if (chosen.size() >= 16) break;
        }
    }
}

} // namespace

int64_t computeUsedH(const std::vector<PlacedItem>& pieces) {
    int64_t mh = 0;
    for (const auto& p : pieces) mh = std::max(mh, p.y + p.h);
    return mh;
}

bool isPlacementFeasible(const OrthoContext& ctx, int typeIdx, int64_t x, int64_t y,
                         int64_t w, int64_t h, bool rotated,
                         const std::vector<PlacedItem>& placed,
                         bool avoidSoftDefects, double* outSoftPen) {
    const auto& it = ctx.req.itemTypes[typeIdx];
    int64_t minX = std::max(ctx.usableX0, it.minX);
    int64_t maxX = (it.maxX > 0) ? std::min(ctx.usableX1, it.maxX) : ctx.usableX1;
    if (x < minX || x + w > maxX || y < ctx.usableY0 || y + h > ctx.usableY1) return false;

    if (it.patternMatchX) {
        int64_t px = ctx.req.rightOrigin ? (ctx.req.rollW - (x + w)) : x;
        int64_t anc = rotated ? it.patternAnchorX90 : it.patternAnchorX0;
        if (!patternOkAxis(px, anc, it.patternPhaseX, it.patternPeriodX, it.patternTolerance)) return false;
    }
    if (it.patternMatchY) {
        int64_t py = ctx.req.mirrorY ? (ctx.req.physicalRollH - ctx.req.trimStart - (y + h)) : (y + ctx.req.trimStart);
        int64_t anc = rotated ? it.patternAnchorY90 : it.patternAnchorY0;
        if (!patternOkAxis(py, anc, it.patternPhaseY, it.patternPeriodY, it.patternTolerance)) return false;
    }

    Rect cand{x, y, w, h};
    double soft = 0.0;
    for (size_t di = 0; di < ctx.req.defects.size(); ++di) {
        const auto& d = ctx.req.defects[di];
        Rect dr{d.x, d.y, d.w, d.h};
        if (rectsOverlap(cand, dr)) {
            if (ctx.isHardDefect[typeIdx][di]) return false;
            if (avoidSoftDefects) return false;
            int64_t ox = std::min(cand.x2(), dr.x2()) - std::max(cand.x, dr.x);
            int64_t oy = std::min(cand.y2(), dr.y2()) - std::max(cand.y, dr.y);
            soft += static_cast<double>(ox) * static_cast<double>(oy);
        }
    }
    if (outSoftPen) *outSoftPen = soft;

    const int64_t g = ctx.effGap;
    for (const auto& p : placed) {
        if (x < p.x + p.w + g && p.x < x + w + g &&
            y < p.y + p.h + g && p.y < y + h + g) {
            return false;
        }
    }
    return true;
}

SolveResponse solve(const SolveRequest& req, IncumbentCallback onIncumbent) {
    SolveResponse res;
    res.schemaVersion = req.schemaVersion;
    OrthoContext ctx = buildContext(req, std::move(onIncumbent));
    if (ctx.usableX1 <= ctx.usableX0 || ctx.usableY1 <= ctx.usableY0) {
        res.status = "NO_SOLUTION";
        res.message = "Invalid or zero usable plate area";
        return res;
    }
    if (ctx.totalRequested <= 0) {
        res.status = "FEASIBLE";
        res.message = "No positive-quantity items to place";
        extractCutsAndRemnants(ctx, {}, res.cuts, res.remnants);
        res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - ctx.startTime).count();
        return res;
    }

    std::mt19937_64 rng(20261204ULL);
    Solution best;
    int64_t explored = 0;

    static constexpr MaxRectsRule RULES[6] = {
        MaxRectsRule::BSSF, MaxRectsRule::BAF, MaxRectsRule::CP,
        MaxRectsRule::BLSF, MaxRectsRule::BL, MaxRectsRule::BL_TIGHT
    };

    // Phase 1: Multi-rule x Multi-ordering MaxRects constructive portfolio
    bool optimal = false;
    const int64_t usableW = ctx.usableX1 - ctx.usableX0;
    for (int strat = 0; strat < 9 && !optimal && !ctx.shouldStop(); ++strat) {
        auto seq = buildItemOrder(ctx, strat, rng);
        int ruleLimit = (strat < 6) ? 6 : 3;
        for (int ri = 0; ri < ruleLimit && !ctx.shouldStop(); ++ri) {
            Solution cand = runMaxRectsOrder(ctx, seq, RULES[ri], true);
            ++explored;
            if (isBetterSolution(cand, best)) {
                best = std::move(cand);
                reportOrthoProgress(ctx, best);
                if (best.area == ctx.totalRequestedArea && usableW > 0 &&
                    (best.usedH - ctx.usableY0) <= (best.area + usableW - 1) / usableW) {
                    optimal = true;
                    break;
                }
            }
        }
    }

    if (best.pieces.empty() && !ctx.req.defects.empty()) {
        auto seq = buildItemOrder(ctx, 0, rng);
        Solution cand = runMaxRectsOrder(ctx, seq, MaxRectsRule::BSSF, false);
        ++explored;
        if (isBetterSolution(cand, best)) {
            best = std::move(cand);
            reportOrthoProgress(ctx, best);
        }
    }

    // Phase 2: Exact conflict-driven backtracking for small/medium instances (N <= 36)
    if (ctx.totalRequested <= 36 && best.area < ctx.totalRequestedArea && !ctx.shouldStop()) {
        auto btDeadline = std::min(ctx.deadline,
            std::chrono::steady_clock::now() + std::chrono::milliseconds(std::min<int64_t>(450, req.timeLimitMs / 2)));
        explored += runExactBacktrack(ctx, best, btDeadline);
    }

    // Phase 3: LNS ruin-and-recreate within remaining time budget
    while (!ctx.shouldStop() && !best.pieces.empty() && best.pieces.size() < static_cast<size_t>(ctx.totalRequested)) {
        std::vector<int> placedCnt(ctx.req.itemTypes.size(), 0);
        for (const auto& p : best.pieces) placedCnt[p.typeIdx]++;

        std::vector<PlacedItem> survivors;
        std::vector<int> toPlace;
        bool ruinTail = ((rng() & 1ULL) == 0);
        size_t ruinCount = std::max<size_t>(1, best.pieces.size() * (20 + static_cast<size_t>(rng() % 16)) / 100);
        std::vector<size_t> order(best.pieces.size());
        std::iota(order.begin(), order.end(), 0);
        if (ruinTail) {
            std::sort(order.begin(), order.end(), [&](size_t a, size_t b) {
                return best.pieces[a].y + best.pieces[a].h > best.pieces[b].y + best.pieces[b].h;
            });
        } else {
            std::shuffle(order.begin(), order.end(), rng);
        }
        std::vector<uint8_t> removed(best.pieces.size(), 0);
        for (size_t k = 0; k < ruinCount; ++k) removed[order[k]] = 1;
        for (size_t i = 0; i < best.pieces.size(); ++i) {
            if (removed[i]) toPlace.push_back(best.pieces[i].typeIdx);
            else survivors.push_back(best.pieces[i]);
        }
        for (size_t ti = 0; ti < ctx.req.itemTypes.size(); ++ti) {
            int rem = ctx.req.itemTypes[ti].qty - placedCnt[ti];
            for (int k = 0; k < rem; ++k) toPlace.push_back(static_cast<int>(ti));
        }
        std::sort(toPlace.begin(), toPlace.end(), [&](int a, int b) {
            return ctx.req.itemTypes[a].w * ctx.req.itemTypes[a].h >
                   ctx.req.itemTypes[b].w * ctx.req.itemTypes[b].h;
        });
        if ((rng() % 3) == 0) std::shuffle(toPlace.begin(), toPlace.end(), rng);

        MaxRectsRule rule = RULES[rng() % 6];
        Solution cand = runMaxRectsOrder(ctx, toPlace, rule, true, survivors);
        ++explored;
        if (isBetterSolution(cand, best)) {
            best = std::move(cand);
            reportOrthoProgress(ctx, best);
        }
        if (explored >= 240) break;
    }

    res.elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - ctx.startTime).count();
    res.exploredNodes = explored;
    res.beamWidthReached = 1;
    if (best.pieces.empty()) {
        res.status = "NO_SOLUTION";
        res.message = "No valid orthogonal placement found";
        return res;
    }

    res.status = "FEASIBLE";
    res.pieces.reserve(best.pieces.size());
    for (const auto& p : best.pieces) {
        res.pieces.push_back({p.typeId, p.x, p.y, p.w, p.h, p.rotated});
    }
    extractCutsAndRemnants(ctx, best.pieces, res.cuts, res.remnants);
    return res;
}

} // namespace cutkernel::orthogonal
