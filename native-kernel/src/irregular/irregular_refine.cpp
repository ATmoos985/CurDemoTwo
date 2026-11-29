#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <limits>
#include <numeric>
#include <random>
#include <thread>

namespace cutkernel::irregular {

namespace {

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
    cells.reserve(GX * GY);
    for (int i = 0; i < GX * GY; ++i) {
        Clipper2Lib::Point64 c((i % GX) * cw + cw / 2, (i / GX) * ch + ch / 2);
        if (ctx.isRectMaterial || Clipper2Lib::PointInPolygon(c, ctx.matOuter) != Clipper2Lib::PointInPolygonResult::IsOutside)
            cells.emplace_back(cellFill[i], i);
    }
    if (cells.empty()) return {ctx.matW64 / 2, ctx.matH64 / 2};
    size_t kPick = std::min<size_t>(cells.size(), 6);
    if (cells.size() > kPick) {
        std::nth_element(cells.begin(), cells.begin() + static_cast<ptrdiff_t>(kPick), cells.end());
    }
    int ci = cells[rng() % kPick].second;
    return {(ci % GX) * cw + cw / 2, (ci / GX) * ch + ch / 2};
}

} // namespace

std::vector<PieceOrderEntry> buildStrategyOrder(const PreparedContext& ctx, int strat, std::mt19937_64& rng) {
    std::vector<PieceOrderEntry> list; list.reserve(ctx.totalRequested);
    for (int ti = 0; ti < static_cast<int>(ctx.itemTypes.size()); ++ti)
        for (int q = 0; q < ctx.itemTypes[ti].qty; ++q) list.push_back({ti, 0});
    auto byAreaDesc = [&](const PieceOrderEntry& a, const PieceOrderEntry& b) {
        double da = ctx.itemTypes[a.typeIdx].netArea, db = ctx.itemTypes[b.typeIdx].netArea;
        return std::abs(da - db) > 1e-3 ? da > db : a.typeIdx < b.typeIdx;
    };
    auto findOri = [&](int ti, int deg) {
        const auto& os = ctx.itemTypes[ti].orientations;
        for (int oi = 0; oi < static_cast<int>(os.size()); ++oi) if (os[oi].angleDeg == deg) return oi;
        return 0;
    };
    auto pairAngles = [&](int a0, int a1) {
        for (size_t i = 0; i < list.size(); ++i) list[i].preferredOri = findOri(list[i].typeIdx, (i % 2 == 0) ? a0 : a1);
    };
    if (strat <= 3) {
        std::sort(list.begin(), list.end(), byAreaDesc);
        if (strat == 1) pairAngles(180, 180); else if (strat == 2) pairAngles(0, 180); else if (strat == 3) pairAngles(90, 270);
    } else if (strat == 4) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
            double ha = ctx.itemTypes[a.typeIdx].orientations[0].heightMm, hb = ctx.itemTypes[b.typeIdx].orientations[0].heightMm;
            return std::abs(ha - hb) > 1e-3 ? ha > hb : byAreaDesc(a, b);
        }); pairAngles(0, 180);
    } else if (strat == 5) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) { return ctx.itemTypes[a.typeIdx].netArea < ctx.itemTypes[b.typeIdx].netArea; });
        pairAngles(0, 180);
    } else if (strat == 6 || strat == 7) {
        std::sort(list.begin(), list.end(), byAreaDesc);
        std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size(); int blk = (strat == 6) ? 2 : 1;
        while (l < r) { for (int k = 0; k < blk && l < r; ++k) out.push_back(list[l++]); for (int k = 0; k < blk && l < r; ++k) out.push_back(list[--r]); }
        list = std::move(out); pairAngles(0, 180);
    } else if (strat == 8 || strat == 10 || strat == 11 || strat == 12) {
        std::sort(list.begin(), list.end(), byAreaDesc);
        size_t n = list.size(), split = n * 50 / 100, head = n * ((strat == 8 || strat == 12) ? 11 : (strat == 10 ? 22 : 35)) / 100;
        std::vector<PieceOrderEntry> out;
        for (size_t i = 0; i < head; ++i) out.push_back(list[i]);
        for (size_t i = n; i > split; --i) out.push_back(list[i - 1]);
        for (size_t i = head; i < split; ++i) out.push_back(list[i]);
        list = std::move(out);
        if (strat != 11) {
            int a0 = (strat == 12) ? 270 : 90, a1 = (strat == 12) ? 90 : 270;
            for (size_t i = 0; i < head; ++i) list[i].preferredOri = findOri(list[i].typeIdx, (i % 2 == 0) ? a0 : a1);
            for (size_t i = head; i < n; ++i) list[i].preferredOri = findOri(list[i].typeIdx, (i % 2 == 0) ? 0 : 180);
        } else pairAngles(0, 180);
    } else if (strat == 9) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
            double wa = ctx.itemTypes[a.typeIdx].orientations[0].widthMm, wb = ctx.itemTypes[b.typeIdx].orientations[0].widthMm;
            return std::abs(wa - wb) > 1e-3 ? wa > wb : byAreaDesc(a, b);
        }); pairAngles(0, 180);
    } else if (strat == 13) {
        std::sort(list.begin(), list.end(), [&](const auto& a, const auto& b) {
            return a.typeIdx != b.typeIdx ? ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea : false;
        }); pairAngles(0, 180);
    } else if (strat == 14 || strat == 15 || strat == 16) {
        std::sort(list.begin(), list.end(), byAreaDesc);
        if (strat == 16) {
            std::vector<PieceOrderEntry> out; size_t l = 0, r = list.size();
            while (l < r) {
                if (l < r) out.push_back(list[l++]);
                if (l < r) out.push_back(list[l++]);
                if (l < r) out.push_back(list[--r]);
                if (l < r) out.push_back(list[--r]);
            }
            list = std::move(out);
            pairAngles(90, 270);
        } else {
            for (size_t i = 0; i < list.size(); ++i) {
                bool use90 = (strat == 14) ? (i % 4 >= 2) : (i % 3 == 0);
                list[i].preferredOri = findOri(list[i].typeIdx, use90 ? ((i % 2 == 0) ? 90 : 270) : ((i % 2 == 0) ? 0 : 180));
            }
        }
    } else if (strat == 17 || strat == 18) {
        // Balanced type-interleaved round-robin with 90/270 or mixed angles
        std::vector<int> remQ(ctx.itemTypes.size());
        for (size_t t = 0; t < ctx.itemTypes.size(); ++t) remQ[t] = ctx.itemTypes[t].qty;
        list.clear();
        bool any = true;
        while (any) {
            any = false;
            for (int t = 0; t < static_cast<int>(ctx.itemTypes.size()); ++t) {
                if (remQ[t] > 0) {
                    int k = static_cast<int>(list.size());
                    int deg = (strat == 17) ? ((k % 2 == 0) ? 90 : 270) : ((k % 4 == 0) ? 0 : ((k % 4 == 1) ? 180 : ((k % 4 == 2) ? 90 : 270)));
                    list.push_back({t, findOri(t, deg)});
                    remQ[t]--;
                    any = true;
                }
            }
        }
    } else {
        std::sort(list.begin(), list.end(), byAreaDesc);
        for (size_t i = 0; i < list.size(); ++i) {
            if (rng() % 3 == 0) std::swap(list[i], list[rng() % list.size()]);
            list[i].preferredOri = static_cast<int>(rng() % ctx.itemTypes[list[i].typeIdx].orientations.size());
        }
    }
    if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, list, nullptr);
    return list;
}

bool exactGridBacktrack(const PreparedContext& ctx, SolutionState& outBest,
                        std::chrono::steady_clock::time_point deadline) {
    if (ctx.totalRequested <= 0 || ctx.totalRequested > 18 || ctx.isStripMode || ctx.effectiveGapMm > 1e-6) return false;
    int64_t g = std::gcd(ctx.matW64, ctx.matH64);
    for (const auto& pt : ctx.matOuter) { g = std::gcd(g, std::abs(pt.x)); g = std::gcd(g, std::abs(pt.y)); }
    for (const auto& it : ctx.itemTypes) {
        if (it.orientations.empty()) return false;
        const auto& o = it.orientations[0];
        for (const auto& p : o.exactOuter) { g = std::gcd(g, std::abs(p.x - o.exactBbox.minX)); g = std::gcd(g, std::abs(p.y - o.exactBbox.minY)); }
    }
    while (g > 10000 && g % 2 == 0) g /= 2;
    if (g < 2500) return false;
    int gw = static_cast<int>((ctx.matW64 + g - 1) / g), gh = static_cast<int>((ctx.matH64 + g - 1) / g);
    if (gw <= 0 || gh <= 0 || gw * gh > 320) return false;

    static constexpr int NW = 20;
    struct Bits {
        std::array<uint64_t, NW> w{};
        bool overlaps(const Bits& o) const { for (int i = 0; i < NW; ++i) if (w[i] & o.w[i]) return true; return false; }
        void set(int b) { w[b >> 6] |= (1ULL << (b & 63)); }
        void orWith(const Bits& o) { for (int i = 0; i < NW; ++i) w[i] |= o.w[i]; }
        void xorWith(const Bits& o) { for (int i = 0; i < NW; ++i) w[i] ^= o.w[i]; }
    };
    static constexpr double PX[4] = {0.5, 0.2, 0.5, 0.8}, PY[4] = {0.2, 0.5, 0.8, 0.5};
    Bits validMask{}; int validQ = 0;
    for (int y = 0; y < gh; ++y) for (int x = 0; x < gw; ++x) for (int q = 0; q < 4; ++q) {
        Clipper2Lib::Point64 pt(static_cast<int64_t>(std::llround((x + PX[q]) * g)),
                                static_cast<int64_t>(std::llround((y + PY[q]) * g)));
        if (pt.x < ctx.trimLeft64 || pt.x > ctx.trimRightX64 || pt.y < ctx.minY64 || pt.y > ctx.maxY64) continue;
        if (!ctx.isRectMaterial && Clipper2Lib::PointInPolygon(pt, ctx.matOuter) == Clipper2Lib::PointInPolygonResult::IsOutside) continue;
        bool inHard = false;
        for (const auto& mh : ctx.matHoles) if (Clipper2Lib::PointInPolygon(pt, mh) != Clipper2Lib::PointInPolygonResult::IsOutside) { inHard = true; break; }
        for (size_t ei = 0; ei < ctx.exclusions.size() && !inHard; ++ei) {
            bool allHard = true;
            for (const auto& it : ctx.itemTypes) if (!it.isHardDefect[ei]) { allHard = false; break; }
            if (allHard && Clipper2Lib::PointInPolygon(pt, ctx.exclusions[ei].poly) != Clipper2Lib::PointInPolygonResult::IsOutside) inHard = true;
        }
        if (!inHard) { validMask.set((y * gw + x) * 4 + q); ++validQ; }
    }

    struct Templ { int ti, oi; int64_t x64, y64; Bits b; int firstQ; };
    std::vector<Templ> tmpls;
    std::vector<std::vector<int>> byFirstQ(gw * gh * 4);
    std::vector<int> rem(ctx.itemTypes.size()), minBits(ctx.itemTypes.size(), 9999);
    for (int ti = 0; ti < static_cast<int>(ctx.itemTypes.size()); ++ti) {
        const auto& item = ctx.itemTypes[ti];
        rem[ti] = item.qty;
        for (int oi = 0; oi < static_cast<int>(item.orientations.size()); ++oi) {
            const auto& ori = item.orientations[oi];
            for (int oy = 0; oy < gh; ++oy) for (int ox = 0; ox < gw; ++ox) {
                int64_t x64 = ox * g - ori.exactBbox.minX, y64 = oy * g - ori.exactBbox.minY;
                if (!isPlacementDomainFeasible(ctx, item, ori, x64, y64) ||
                    obstacleCollisionPenalty(ctx, item, ori, x64, y64) > 0.0) continue;
                auto wp = Clipper2Lib::TranslatePath(ori.exactOuter, x64, y64);
                IRect wb = computeBbox(wp);
                int gx0 = std::max(0, static_cast<int>(wb.minX / g)), gx1 = std::min(gw - 1, static_cast<int>(wb.maxX / g));
                int gy0 = std::max(0, static_cast<int>(wb.minY / g)), gy1 = std::min(gh - 1, static_cast<int>(wb.maxY / g));
                Bits b{}; int fq = gw * gh * 4, cnt = 0;
                for (int gy = gy0; gy <= gy1; ++gy) for (int gx = gx0; gx <= gx1; ++gx) for (int q = 0; q < 4; ++q) {
                    Clipper2Lib::Point64 pt(static_cast<int64_t>(std::llround((gx + PX[q]) * g)),
                                            static_cast<int64_t>(std::llround((gy + PY[q]) * g)));
                    if (Clipper2Lib::PointInPolygon(pt, wp) == Clipper2Lib::PointInPolygonResult::IsInside) {
                        int bit = (gy * gw + gx) * 4 + q; b.set(bit); fq = std::min(fq, bit); ++cnt;
                    }
                }
                if (cnt > 0 && fq < gw * gh * 4) {
                    minBits[ti] = std::min(minBits[ti], cnt);
                    byFirstQ[fq].push_back(static_cast<int>(tmpls.size()));
                    tmpls.push_back({ti, oi, x64, y64, b, fq});
                }
            }
        }
    }
    int minReqBits = 0;
    for (size_t ti = 0; ti < rem.size(); ++ti) { if (minBits[ti] >= 9999) return false; minReqBits += rem[ti] * minBits[ti]; }
    int spareQ = validQ - minReqBits;
    if (spareQ < 0) return false;

    std::vector<int> chosen;
    std::vector<int> groupAngle(ctx.numOrientGroups, -1);
    int64_t nodes = 0; bool aborted = false;
    auto dfs = [&](auto& self, Bits& occ, int remLeft, int spQ) -> bool {
        if (remLeft == 0) {
            std::vector<PlacementState> ps; ps.reserve(chosen.size());
            for (int idx : chosen) {
                const auto& t = tmpls[idx];
                ps.push_back({static_cast<int>(ps.size()), t.ti, t.oi, t.x64, t.y64, {}, {}});
                updatePlacementBox(ctx, ps.back());
            }
            if (validateSolutionExact(ctx, ps)) {
                outBest.placements = std::move(ps); outBest.placedCount = ctx.totalRequested;
                outBest.placedAreaMm2 = computeSolutionArea(ctx, outBest.placements);
                outBest.usedLength64 = computeUsedLength64(ctx, outBest.placements); outBest.complete = true;
                return true;
            }
            return false;
        }
        if ((++nodes & 1023) == 0 && (nodes > 400000 || ctx.shouldStopAt(deadline))) { aborted = true; return false; }
        int b = -1;
        for (int i = 0; i < NW && b < 0; ++i) {
            uint64_t avail = validMask.w[i] & ~occ.w[i];
            if (avail) for (int k = 0; k < 64; ++k) if (avail & (1ULL << k)) { b = i * 64 + k; break; }
        }
        if (b < 0) return false;
        for (int idx : byFirstQ[b]) {
            const auto& t = tmpls[idx];
            if (rem[t.ti] <= 0 || occ.overlaps(t.b)) continue;
            int og = ctx.itemTypes[t.ti].orientGroupIdx;
            int deg = (og >= 0) ? normAngleDeg(ctx.itemTypes[t.ti].orientations[t.oi].angleDeg) : -1;
            if (og >= 0 && groupAngle[og] >= 0 && groupAngle[og] != deg) continue;
            int prevDeg = (og >= 0) ? groupAngle[og] : -1;
            if (og >= 0) groupAngle[og] = deg;
            occ.orWith(t.b); rem[t.ti]--; chosen.push_back(idx);
            if (self(self, occ, remLeft - 1, spQ)) return true;
            chosen.pop_back(); rem[t.ti]++; occ.xorWith(t.b);
            if (og >= 0) groupAngle[og] = prevDeg;
            if (aborted) return false;
        }
        if (spQ > 0) {
            occ.set(b);
            bool ok = self(self, occ, remLeft, spQ - 1);
            occ.w[b >> 6] &= ~(1ULL << (b & 63));
            if (ok) return true;
        }
        return false;
    };
    Bits occ{};
    return dfs(dfs, occ, ctx.totalRequested, spareQ);
}

bool beamSearchNfp(const PreparedContext& ctx, NfpCache& nfp, SolutionState& outBest, std::chrono::steady_clock::time_point deadline) {
    struct BeamNode { std::vector<PlacementState> placed; std::vector<int> rem; double score = 0.0; int64_t minX, maxX, minY, maxY; };
    std::vector<int> initRem(ctx.itemTypes.size());
    for (size_t i = 0; i < ctx.itemTypes.size(); ++i) initRem[i] = ctx.itemTypes[i].qty;
    std::vector<BeamNode> beam = {{{}, initRem, 0.0, ctx.trimRightX64, 0, ctx.maxY64, 0}};
    for (int step = 0; step < ctx.totalRequested && !beam.empty() && !ctx.shouldStopAt(deadline); ++step) {
        std::vector<BeamNode> next;
        for (const auto& nd : beam) {
            for (int ti = 0; ti < static_cast<int>(ctx.itemTypes.size()) && !ctx.shouldStopAt(deadline); ++ti) {
                if (nd.rem[ti] <= 0) continue;
                const auto& item = ctx.itemTypes[ti];
                int fixedDeg = resolveGroupFixedAngle(ctx, nd.placed, nd.placed.size(), ti);
                std::vector<BeamNode> typeKids;
                for (int oi = 0; oi < static_cast<int>(item.orientations.size()); ++oi) {
                    if (fixedDeg >= 0 && normAngleDeg(item.orientations[oi].angleDeg) != fixedDeg) continue;
                    auto feasible = nfp.getStaticIfp(ti, oi, true);
                    if (feasible.empty()) continue;
                    if (!nd.placed.empty()) {
                        Clipper2Lib::Paths64 batch; IRect fb = computePathsBbox(feasible);
                        for (const auto& pk : nd.placed) {
                            const auto& entry = nfp.getOuterNfpEntry(pk.typeIdx, pk.oriIdx, ti, oi);
                            if (entry.paths.empty()) continue;
                            IRect tBox{entry.totalBbox.minX + pk.x64, entry.totalBbox.minY + pk.y64,
                                       entry.totalBbox.maxX + pk.x64, entry.totalBbox.maxY + pk.y64};
                            if (!tBox.intersects(fb, 2)) continue;
                            for (size_t ri = 0; ri < entry.paths.size(); ++ri) {
                                const auto& rb = entry.ringBboxes[ri];
                                IRect rBox{rb.minX + pk.x64, rb.minY + pk.y64, rb.maxX + pk.x64, rb.maxY + pk.y64};
                                if (rBox.intersects(fb, 2)) batch.push_back(Clipper2Lib::TranslatePath(entry.paths[ri], pk.x64, pk.y64));
                            }
                        }
                        if (!batch.empty()) feasible = Clipper2Lib::Difference(feasible, batch, Clipper2Lib::FillRule::NonZero);
                        if (feasible.empty()) continue;
                    }
                    const auto& ori = item.orientations[oi];
                    auto cands = buildScoredCandidates(ctx, item, ori, PlacementMode::COMPACT_GRAVITY, feasible,
                                                       computePathsBbox(feasible), nd.minX, nd.maxX, nd.minY, nd.maxY, 1e30);
                    int picked = 0; std::vector<std::pair<int64_t, int64_t>> pts;
                    for (size_t ci = 0; ci < cands.size() && ci < 96 && picked < 3; ++ci) {
                        int64_t cx = cands[ci].x, cy = cands[ci].y; bool near = false;
                        for (auto [px, py] : pts) if (std::abs(cx - px) < 2000 && std::abs(cy - py) < 2000) { near = true; break; }
                        if (near || !verifySpotExactQuick(ctx, nd.placed, item, ori, cx, cy, true)) continue;
                        pts.emplace_back(cx, cy); ++picked;
                        BeamNode ch = nd; ch.rem[ti]--;
                        PlacementState ps{static_cast<int>(ch.placed.size()), ti, oi, cx, cy, {}, {}};
                        updatePlacementBox(ctx, ps); ch.placed.push_back(ps);
                        ch.minX = std::min(ch.minX, ps.exactBbox.minX); ch.maxX = std::max(ch.maxX, ps.exactBbox.maxX);
                        ch.minY = std::min(ch.minY, ps.exactBbox.minY); ch.maxY = std::max(ch.maxY, ps.exactBbox.maxY);
                        double ownY = toMm(ps.exactBbox.maxY), cb = calcContactBonus(ctx, nd.placed, ori, cx, cy);
                        ch.score = ownY * 1.1 + toMm(ps.exactBbox.minY) * 1.4 + toMm(ch.maxY) * 0.8 - cb * 2.2;
                        typeKids.push_back(std::move(ch));
                    }
                }
                std::sort(typeKids.begin(), typeKids.end(), [](const auto& a, const auto& b) { return a.score < b.score; });
                for (size_t k = 0; k < typeKids.size() && k < 4; ++k) next.push_back(std::move(typeKids[k]));
            }
        }
        std::sort(next.begin(), next.end(), [](const auto& a, const auto& b) { return a.score < b.score; });
        beam.clear();
        for (auto& c : next) {
            int sameRem = 0; bool dup = false;
            for (const auto& b : beam) if (b.rem == c.rem) {
                ++sameRem;
                if (!b.placed.empty() && !c.placed.empty() && std::abs(b.placed.back().x64 - c.placed.back().x64) < 500 &&
                    std::abs(b.placed.back().y64 - c.placed.back().y64) < 500 && b.placed.back().oriIdx == c.placed.back().oriIdx) { dup = true; break; }
            }
            if (!dup && sameRem < 5) { beam.push_back(std::move(c)); if (beam.size() >= 14) break; }
        }
    }
    for (auto& nd : beam) if (static_cast<int>(nd.placed.size()) == ctx.totalRequested && validateSolutionExact(ctx, nd.placed)) {
        outBest.placements = std::move(nd.placed); outBest.placedCount = ctx.totalRequested;
        outBest.placedAreaMm2 = computeSolutionArea(ctx, outBest.placements);
        outBest.usedLength64 = computeUsedLength64(ctx, outBest.placements); outBest.complete = true; return true;
    }
    return false;
}

bool runWindowGaSearch(const PreparedContext& ctx, NfpCache& nfp, SolutionState& ioBest,
                       uint64_t seed, std::chrono::steady_clock::time_point deadline) {
    SolutionState candBest = ioBest; candBest.complete = false; candBest.placements.clear();
    auto totalWin = deadline - std::chrono::steady_clock::now();
    auto gaSlice = (ctx.totalRequested <= 18 && !ctx.isStripMode) ? (std::chrono::steady_clock::now() + totalWin * 25 / 100) : deadline;
    gaEngineLoop(ctx, nfp, candBest, nullptr, seed, ctx.isStripMode ? 12 : 20, true, gaSlice, 1);
    if (!candBest.complete && ctx.totalRequested <= 18 && !ctx.isStripMode && !ctx.shouldStopAt(deadline)) {
        if (!exactGridBacktrack(ctx, candBest, std::chrono::steady_clock::now() + (deadline - std::chrono::steady_clock::now()) * 55 / 100))
            beamSearchNfp(ctx, nfp, candBest, std::chrono::steady_clock::now() + (deadline - std::chrono::steady_clock::now()) * 75 / 100);
    }
    if (!candBest.complete && ctx.totalRequested <= 20 && !ctx.shouldStopAt(deadline)) {
        std::mt19937_64 rng(seed + 999);
        static constexpr PlacementMode PM[6] = {PlacementMode::COMPACT_GRAVITY, PlacementMode::MIN_BBOX, PlacementMode::CONTACT_CLUSTER,
                                                PlacementMode::LEFT_BOTTOM, PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::BOTTOM_LEFT};
        auto seq = buildStrategyOrder(ctx, 0, rng);
        for (int k = 0; k < 60 && !candBest.complete && !ctx.shouldStopAt(deadline); ++k) {
            if (k % 2 == 0) std::shuffle(seq.begin(), seq.end(), rng);
            else if (seq.size() >= 6) std::shuffle(seq.begin() + 3, seq.end(), rng);
            if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, seq, nullptr);
            auto s = constructNfpPartial(ctx, nfp, {}, seq, PM[k % 6], true, true, deadline, seed + k * 73ULL + 1);
            if (s.complete && validateSolutionExact(ctx, s.placements)) candBest = std::move(s);
        }
    }
    if (candBest.complete && validateSolutionExact(ctx, candBest.placements) && (!ioBest.complete || candBest.usedLength64 < ioBest.usedLength64)) {
        ioBest = std::move(candBest); return true;
    }
    return false;
}

namespace {

int findOppositeOriIdx(const PreparedItemType& item, int oriIdx) {
    int targetDeg = (item.orientations[oriIdx].angleDeg + 180) % 360;
    for (int oi = 0; oi < static_cast<int>(item.orientations.size()); ++oi) {
        if (item.orientations[oi].angleDeg == targetDeg) return oi;
    }
    return (oriIdx + 1) % static_cast<int>(item.orientations.size());
}

SolutionState runOneLnsAttempt(const PreparedContext& ctx, NfpCache& nfp,
                               const SolutionState& anchorSol, int modeTag, int round,
                               std::chrono::steady_clock::time_point deadline) {
    static constexpr PlacementMode MODES[4] = {
        PlacementMode::MAX_CONTACT_LOCAL, PlacementMode::MIN_BBOX, PlacementMode::COMPACT_GRAVITY, PlacementMode::LEFT_BOTTOM
    };
    static constexpr int64_t CORNER_DX[4] = {-1, 1, -1, 1}, CORNER_DY[4] = {-1, -1, 1, 1};
    std::mt19937_64 rng(99112233ULL + static_cast<uint64_t>(round) * 1315423911ULL + static_cast<uint64_t>(modeTag) * 2654435761ULL);

    std::vector<PlacementState> base;
    std::vector<PieceOrderEntry> todo;
    std::vector<int> rem(ctx.itemTypes.size());
    for (size_t i = 0; i < ctx.itemTypes.size(); ++i) rem[i] = ctx.itemTypes[i].qty;
    for (const auto& p : anchorSol.placements) rem[p.typeIdx]--;

    size_t n = anchorSol.placements.size();
    std::vector<std::pair<double, size_t>> dists;
    std::vector<uint8_t> ruined(n, 0);

    int opKind = modeTag % 4;
    if (opKind == 0 && round % 3 == 0) {
        base = anchorSol.placements;
        int ci = (round / 3) % 4;
        compactDirectionalCorner(ctx, base, ctx.matH64, CORNER_DX[ci], CORNER_DY[ci],
            std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(55)));
    } else if (opKind == 2 && n >= 24) {
        bool vert = ((round / 2) % 2 == 0);
        int64_t span = vert ? ctx.matW64 : ctx.matH64, bandW = std::max<int64_t>(45000, span / 5);
        int64_t pos0 = static_cast<int64_t>(rng() % static_cast<uint64_t>(std::max<int64_t>(1, span - bandW)));
        size_t rCnt = 0;
        for (size_t i = 0; i < n && rCnt < 20; ++i) {
            const auto& b = anchorSol.placements[i].exactBbox;
            int64_t p0 = vert ? b.minX : b.minY, p1 = vert ? b.maxX : b.maxY;
            if (p1 >= pos0 && p0 <= pos0 + bandW) { ruined[i] = 1; ++rCnt; }
        }
        for (size_t i = 0; i < n; ++i) {
            if (ruined[i]) todo.push_back({anchorSol.placements[i].typeIdx, anchorSol.placements[i].oriIdx});
            else base.push_back(anchorSol.placements[i]);
        }
        compactDirectionalCorner(ctx, base, ctx.matH64, vert ? -1 : CORNER_DX[round % 4], vert ? CORNER_DY[round % 4] : -1,
            std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(45)));
    } else if (opKind == 1 && n >= 6) {
        // 1-for-2 Swap + Hole-Consolidation: remove 1 large/loose piece and nearby 3..8 neighbors,
        // compact remaining away from cavity, then prioritize 2+ smaller unplaced pieces + complementary pairs
        size_t seedIdx = rng() % n;
        if (round % 2 == 0) {
            double maxA = -1.0;
            for (int k = 0; k < 6; ++k) {
                size_t candI = rng() % n;
                double a = ctx.itemTypes[anchorSol.placements[candI].typeIdx].netArea;
                if (a > maxA) { maxA = a; seedIdx = candI; }
            }
        }
        int64_t sx = (anchorSol.placements[seedIdx].exactBbox.minX + anchorSol.placements[seedIdx].exactBbox.maxX) / 2;
        int64_t sy = (anchorSol.placements[seedIdx].exactBbox.minY + anchorSol.placements[seedIdx].exactBbox.maxY) / 2;
        dists.reserve(n);
        for (size_t i = 0; i < n; ++i) {
            int64_t px = (anchorSol.placements[i].exactBbox.minX + anchorSol.placements[i].exactBbox.maxX) / 2;
            int64_t py = (anchorSol.placements[i].exactBbox.minY + anchorSol.placements[i].exactBbox.maxY) / 2;
            dists.emplace_back(static_cast<double>(px - sx) * (px - sx) + static_cast<double>(py - sy) * (py - sy), i);
        }
        size_t ruinK = std::min<size_t>(n, 4 + (rng() % 7));
        if (ruinK < dists.size()) std::nth_element(dists.begin(), dists.begin() + static_cast<ptrdiff_t>(ruinK), dists.end());
        for (size_t k = 0; k < ruinK; ++k) {
            ruined[dists[k].second] = 1;
            todo.push_back({anchorSol.placements[dists[k].second].typeIdx, anchorSol.placements[dists[k].second].oriIdx});
        }
        for (size_t i = 0; i < n; ++i) if (!ruined[i]) base.push_back(anchorSol.placements[i]);
        int64_t pushDx = (sx < ctx.matW64 / 2) ? 1 : -1;
        int64_t pushDy = (sy < ctx.matH64 / 2) ? 1 : -1;
        compactDirectionalCorner(ctx, base, ctx.matH64, pushDx, pushDy,
            std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(45)));
    } else {
        auto sc = (round % 2 == 0) ? pickSparseWindowCenter(ctx, anchorSol.placements, rng)
            : std::make_pair((anchorSol.placements[rng() % n].exactBbox.minX + anchorSol.placements[rng() % n].exactBbox.maxX) / 2,
                             (anchorSol.placements[rng() % n].exactBbox.minY + anchorSol.placements[rng() % n].exactBbox.maxY) / 2);
        dists.reserve(n);
        for (size_t i = 0; i < n; ++i) {
            int64_t px = (anchorSol.placements[i].exactBbox.minX + anchorSol.placements[i].exactBbox.maxX) / 2;
            int64_t py = (anchorSol.placements[i].exactBbox.minY + anchorSol.placements[i].exactBbox.maxY) / 2;
            dists.emplace_back(static_cast<double>(px - sc.first) * (px - sc.first) + static_cast<double>(py - sc.second) * (py - sc.second), i);
        }
        size_t minRuin = (ctx.totalRequested <= 24) ? std::max<size_t>(4, n / 2) : 6, maxRuin = (ctx.totalRequested <= 24) ? n : 16;
        size_t ruinK = std::min<size_t>(n, minRuin + (rng() % std::max<size_t>(1, maxRuin - minRuin + 1)));
        if (ruinK < dists.size()) std::nth_element(dists.begin(), dists.begin() + static_cast<ptrdiff_t>(ruinK), dists.end());
        for (size_t k = 0; k < ruinK; ++k) {
            ruined[dists[k].second] = 1;
            todo.push_back({anchorSol.placements[dists[k].second].typeIdx, anchorSol.placements[dists[k].second].oriIdx});
        }
        for (size_t i = 0; i < n; ++i) if (!ruined[i]) base.push_back(anchorSol.placements[i]);
        int ci = (round / 2) % 4;
        compactDirectionalCorner(ctx, base, ctx.matH64, CORNER_DX[ci], CORNER_DY[ci],
            std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40)));
    }

    int extraAdded = 0, extraCap = (ctx.totalRequested <= 40) ? 40 : 18;
    // 2-piece complementary pre-pairing & 1-for-2 small piece replenishment
    if (opKind == 1) {
        // Favor smaller remaining pieces first (enabling 1-for-2 swap) + complementary pairs
        std::vector<int> typeOrder(rem.size());
        std::iota(typeOrder.begin(), typeOrder.end(), 0);
        std::sort(typeOrder.begin(), typeOrder.end(), [&](int a, int b) {
            return ctx.itemTypes[a].netArea < ctx.itemTypes[b].netArea;
        });
        for (int ti : typeOrder) {
            int baseOri = static_cast<int>(rng() % ctx.itemTypes[ti].orientations.size());
            int oppOri = findOppositeOriIdx(ctx.itemTypes[ti], baseOri);
            while (rem[ti] >= 2 && extraAdded + 2 <= extraCap) {
                rem[ti] -= 2;
                todo.push_back({ti, baseOri});
                todo.push_back({ti, oppOri});
                extraAdded += 2;
                if (extraAdded >= 8) break;
            }
        }
    }
    bool addedInPass = true;
    std::vector<size_t> tiOrder(rem.size());
    std::iota(tiOrder.begin(), tiOrder.end(), 0);
    if (ctx.numKitGroups > 0) {
        std::vector<int> placedInBase(rem.size(), 0);
        for (const auto& bp : base) placedInBase[bp.typeIdx]++;
        std::sort(tiOrder.begin(), tiOrder.end(), [&](size_t a, size_t b) {
            double pa = (ctx.itemTypes[a].kitGroupIdx >= 0) ? static_cast<double>(placedInBase[a]) / std::max(1, ctx.itemTypes[a].kitRatio) : 1e9;
            double pb = (ctx.itemTypes[b].kitGroupIdx >= 0) ? static_cast<double>(placedInBase[b]) / std::max(1, ctx.itemTypes[b].kitRatio) : 1e9;
            return pa < pb;
        });
    }
    while (extraAdded < extraCap && addedInPass) {
        addedInPass = false;
        for (size_t ti : tiOrder) {
            if (extraAdded >= extraCap) break;
            if (rem[ti] > 0) {
                int ori = static_cast<int>(rng() % ctx.itemTypes[ti].orientations.size());
                rem[ti]--; todo.push_back({static_cast<int>(ti), ori}); ++extraAdded; addedInPass = true;
                if (opKind == 3 && rem[ti] > 0 && extraAdded < extraCap) {
                    rem[ti]--;
                    todo.push_back({static_cast<int>(ti), findOppositeOriIdx(ctx.itemTypes[ti], ori)});
                    ++extraAdded;
                }
            }
        }
    }
    if (todo.empty()) return {};

    if (ctx.numKitGroups > 0) {
        std::vector<int> simPlaced(rem.size(), 0);
        for (const auto& bp : base) simPlaced[bp.typeIdx]++;
        std::stable_sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) {
            double pa = (ctx.itemTypes[a.typeIdx].kitGroupIdx >= 0) ? static_cast<double>(simPlaced[a.typeIdx]) / std::max(1, ctx.itemTypes[a.typeIdx].kitRatio) : 1e9;
            double pb = (ctx.itemTypes[b.typeIdx].kitGroupIdx >= 0) ? static_cast<double>(simPlaced[b.typeIdx]) / std::max(1, ctx.itemTypes[b.typeIdx].kitRatio) : 1e9;
            if (std::abs(pa - pb) > 1e-6) return pa < pb;
            return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea;
        });
    } else if (opKind == 3) {
        // Group same type complementary pairs together by area descending
        std::stable_sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) {
            return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea;
        });
    } else if (opKind == 1) {
        std::sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) {
            return ctx.itemTypes[a.typeIdx].netArea < ctx.itemTypes[b.typeIdx].netArea;
        });
    } else if (round % 3 == 0) {
        std::sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) { return ctx.itemTypes[a.typeIdx].netArea > ctx.itemTypes[b.typeIdx].netArea; });
    } else if (round % 3 == 1) {
        std::sort(todo.begin(), todo.end(), [&](const auto& a, const auto& b) { return ctx.itemTypes[a.typeIdx].netArea < ctx.itemTypes[b.typeIdx].netArea; });
    } else {
        std::shuffle(todo.begin(), todo.end(), rng);
    }
    if (ctx.numOrientGroups > 0) enforceOrderGroupConsistency(ctx, todo, &base);

    PlacementMode pm = (opKind == 3) ? PlacementMode::MAX_CONTACT_LOCAL : MODES[(round + opKind) % 4];
    bool greedyAng = (opKind != 3);
    auto cand = constructNfpPartial(ctx, nfp, base, todo, pm, greedyAng, true,
        std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(300)),
        ctx.totalRequested <= 32 ? (500001ULL + round * 313ULL + opKind) : 0ULL);
    if (!cand.placements.empty()) {
        compactDirectional(ctx, cand.placements, ctx.maxY64, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(40)));
        cand.usedLength64 = computeUsedLength64(ctx, cand.placements);
        cand.placedCount = static_cast<int>(cand.placements.size());
        cand.complete = (cand.placedCount == ctx.totalRequested);
    }
    return cand;
}

bool isBetterKnapsack(const PreparedContext& ctx, const SolutionState& cand, const SolutionState& best) {
    if (cand.placements.empty()) return false;
    if (ctx.numKitGroups > 0) {
        return computeFitness(ctx, cand) < computeFitness(ctx, best) - 1e-3;
    }
    if (cand.placedAreaMm2 > best.placedAreaMm2 + 1e-4) return true;
    return std::abs(cand.placedAreaMm2 - best.placedAreaMm2) <= 1e-4
        && (cand.placedCount > best.placedCount || cand.usedLength64 < best.usedLength64);
}

} // namespace

bool lnsKnapsackRefine(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                       std::chrono::steady_clock::time_point deadline, int workerThreads) {
    if (bestSol.complete) return false;
    bool improved = false;
    const bool parallelOk = (workerThreads > 1 && nfp.isFullyPrewarmed());

    for (int round = 0; !ctx.shouldStopAt(deadline) && !bestSol.complete; ++round) {
        if (parallelOk) {
            int nThr = std::min(workerThreads, 6);
            std::vector<SolutionState> cands(nThr);
            std::vector<std::thread> threads;
            threads.reserve(nThr);
            for (int t = 0; t < nThr; ++t) {
                threads.emplace_back([&, t]() {
                    NfpCache localNfp(ctx, &nfp, true);
                    cands[t] = runOneLnsAttempt(ctx, localNfp, bestSol, t, round, deadline);
                });
            }
            for (auto& th : threads) th.join();
            for (auto& cand : cands) {
                if (isBetterKnapsack(ctx, cand, bestSol) && validateSolutionExact(ctx, cand.placements)) {
                    bestSol = std::move(cand); improved = true;
                    reportIrregularProgress(ctx, bestSol);
                }
            }
        } else {
            auto cand = runOneLnsAttempt(ctx, nfp, bestSol, round % 4, round, deadline);
            if (isBetterKnapsack(ctx, cand, bestSol) && validateSolutionExact(ctx, cand.placements)) {
                bestSol = std::move(cand); improved = true;
                reportIrregularProgress(ctx, bestSol);
            }
        }
    }
    return improved;
}

} // namespace cutkernel::irregular
