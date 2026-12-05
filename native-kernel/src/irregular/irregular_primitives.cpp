#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>
#include <vector>

namespace cutkernel::irregular {

Clipper2Lib::Paths64 buildWorldExactPaths(const PreparedOri& ori, int64_t x64, int64_t y64) {
    Clipper2Lib::Paths64 ps;
    ps.reserve(1 + ori.exactHoles.size());
    ps.push_back(Clipper2Lib::TranslatePath(ori.exactOuter, x64, y64));
    for (const auto& h : ori.exactHoles) {
        auto wh = Clipper2Lib::TranslatePath(h, x64, y64);
        std::reverse(wh.begin(), wh.end());
        ps.push_back(std::move(wh));
    }
    return ps;
}

int resolveGroupFixedAngle(const PreparedContext& ctx,
                           const std::vector<PlacementState>& ps,
                           size_t skipIdx,
                           int typeIdx) {
    if (ctx.numOrientGroups <= 0 || typeIdx < 0 || typeIdx >= static_cast<int>(ctx.itemTypes.size())) {
        return -1;
    }
    int g = ctx.itemTypes[typeIdx].orientGroupIdx;
    if (g < 0) return -1;
    for (size_t i = 0; i < ps.size(); ++i) {
        if (i == skipIdx) continue;
        const auto& otherItem = ctx.itemTypes[ps[i].typeIdx];
        if (otherItem.orientGroupIdx == g) {
            return normAngleDeg(otherItem.orientations[ps[i].oriIdx].angleDeg);
        }
    }
    return -1;
}

std::vector<int> pickGroupCommonAngles(const PreparedContext& ctx, int groupIdx) {
    std::vector<int> common;
    if (groupIdx < 0) return common;
    bool first = true;
    for (const auto& it : ctx.itemTypes) {
        if (it.orientGroupIdx != groupIdx) continue;
        std::vector<int> mine;
        for (const auto& o : it.orientations) {
            mine.push_back(normAngleDeg(o.angleDeg));
        }
        if (first) {
            common = std::move(mine);
            first = false;
        } else {
            common.erase(std::remove_if(common.begin(), common.end(), [&](int d) {
                return std::find(mine.begin(), mine.end(), d) == mine.end();
            }), common.end());
        }
    }
    return common;
}

void enforceOrderGroupConsistency(const PreparedContext& ctx,
                                  std::vector<PieceOrderEntry>& order,
                                  const std::vector<PlacementState>* fixedPrefix) {
    if (ctx.numOrientGroups <= 0) return;
    std::vector<int> targetDeg(ctx.numOrientGroups, -1);
    if (fixedPrefix) {
        for (const auto& p : *fixedPrefix) {
            const auto& it = ctx.itemTypes[p.typeIdx];
            if (it.orientGroupIdx >= 0 && targetDeg[it.orientGroupIdx] < 0) {
                targetDeg[it.orientGroupIdx] = normAngleDeg(it.orientations[p.oriIdx].angleDeg);
            }
        }
    }
    for (const auto& e : order) {
        const auto& it = ctx.itemTypes[e.typeIdx];
        if (it.orientGroupIdx >= 0 && targetDeg[it.orientGroupIdx] < 0) {
            int oi = std::clamp(e.preferredOri, 0, static_cast<int>(it.orientations.size()) - 1);
            targetDeg[it.orientGroupIdx] = normAngleDeg(it.orientations[oi].angleDeg);
        }
    }
    for (int g = 0; g < ctx.numOrientGroups; ++g) {
        auto common = pickGroupCommonAngles(ctx, g);
        if (!common.empty() && std::find(common.begin(), common.end(), targetDeg[g]) == common.end()) {
            targetDeg[g] = common.front();
        }
    }
    for (auto& e : order) {
        const auto& it = ctx.itemTypes[e.typeIdx];
        if (it.orientGroupIdx < 0) continue;
        int deg = targetDeg[it.orientGroupIdx];
        for (int oi = 0; oi < static_cast<int>(it.orientations.size()); ++oi) {
            if (normAngleDeg(it.orientations[oi].angleDeg) == deg) {
                e.preferredOri = oi;
                break;
            }
        }
    }
}

double computeKitPenalty(const PreparedContext& ctx, const std::vector<PlacementState>& ps) {
    if (ctx.numKitGroups <= 0 || ps.empty()) return 0.0;
    std::vector<int> placed(ctx.itemTypes.size(), 0);
    for (const auto& p : ps) {
        if (p.typeIdx >= 0 && p.typeIdx < static_cast<int>(placed.size())) {
            placed[p.typeIdx]++;
        }
    }
    double imbalanceArea = 0.0;
    int unmatchedCount = 0;
    for (const auto& kg : ctx.kitGroups) {
        if (kg.itemIndices.size() <= 1) continue;
        double minProg = std::numeric_limits<double>::infinity();
        double maxProg = 0.0;
        int minWholeKits = std::numeric_limits<int>::max();
        for (int ti : kg.itemIndices) {
            int ratio = std::max(1, ctx.itemTypes[ti].kitRatio);
            double prog = static_cast<double>(placed[ti]) / static_cast<double>(ratio);
            minProg = std::min(minProg, prog);
            maxProg = std::max(maxProg, prog);
            minWholeKits = std::min(minWholeKits, placed[ti] / ratio);
        }
        if (!std::isfinite(minProg)) continue;
        for (int ti : kg.itemIndices) {
            int ratio = std::max(1, ctx.itemTypes[ti].kitRatio);
            double prog = static_cast<double>(placed[ti]) / static_cast<double>(ratio);
            imbalanceArea += std::max(0.0, maxProg - prog) * static_cast<double>(ratio) * ctx.itemTypes[ti].netArea;
            unmatchedCount += std::max(0, placed[ti] - minWholeKits * ratio);
        }
    }
    return 1e11 * (imbalanceArea / std::max(1.0, ctx.matAreaMm2)) + 2e7 * static_cast<double>(unmatchedCount);
}

std::vector<PieceOrderEntry> buildKitBalancedOrder(const PreparedContext& ctx, std::mt19937_64& rng) {
    std::vector<int> remQ(ctx.itemTypes.size(), 0);
    for (size_t i = 0; i < ctx.itemTypes.size(); ++i) remQ[i] = ctx.itemTypes[i].qty;
    std::vector<PieceOrderEntry> list;
    list.reserve(ctx.totalRequested);

    std::vector<int> typeOrder(ctx.itemTypes.size());
    std::iota(typeOrder.begin(), typeOrder.end(), 0);
    std::sort(typeOrder.begin(), typeOrder.end(), [&](int a, int b) {
        return ctx.itemTypes[a].netArea > ctx.itemTypes[b].netArea;
    });

    while (static_cast<int>(list.size()) < ctx.totalRequested) {
        bool progressed = false;
        for (int ti : typeOrder) {
            if (remQ[ti] <= 0) continue;
            int batch = (ctx.itemTypes[ti].kitGroupIdx >= 0) ? std::max(1, ctx.itemTypes[ti].kitRatio) : 1;
            int take = std::min(remQ[ti], batch);
            for (int k = 0; k < take; ++k) {
                int numO = static_cast<int>(ctx.itemTypes[ti].orientations.size());
                int ori = (numO > 1) ? static_cast<int>(rng() % numO) : 0;
                list.push_back({ti, ori});
                --remQ[ti];
            }
            progressed = true;
        }
        if (!progressed) break;
    }
    enforceOrderGroupConsistency(ctx, list, nullptr);
    return list;
}

void reportIrregularProgress(const PreparedContext& ctx, const SolutionState& sol) {
    if (!ctx.progress || sol.placements.empty()) return;
    double usedMm = toMm(sol.usedLength64);
    double utilPct = (ctx.isStripMode && usedMm > 0.0 && ctx.matWMm > 0.0)
        ? (sol.placedAreaMm2 / (ctx.matWMm * usedMm) * 100.0)
        : (sol.placedAreaMm2 / std::max(1.0, ctx.matAreaMm2) * 100.0);
    ctx.progress->reportIncumbent(sol.placedCount, usedMm, utilPct);
}

bool validateSolutionExact(const PreparedContext& ctx, const std::vector<PlacementState>& placements,
                           std::string* errOut) {
    std::vector<int> counts(ctx.itemTypes.size(), 0);
    std::vector<int> groupAngle(ctx.numOrientGroups, -1);
    std::vector<Clipper2Lib::Paths64> worldPolys(placements.size());
    std::vector<Clipper2Lib::Paths64> quantSafePolys(placements.size());
    bool anyQuantPadded = false;
    for (size_t i = 0; i < placements.size(); ++i) {
        const auto& p = placements[i];
        if (p.typeIdx < 0 || p.typeIdx >= static_cast<int>(ctx.itemTypes.size())) {
            if (errOut) *errOut = "Invalid typeIdx";
            return false;
        }
        const auto& it = ctx.itemTypes[p.typeIdx];
        if (++counts[p.typeIdx] > it.qty) {
            if (errOut) *errOut = "Exceeded requested quantity";
            return false;
        }
        if (p.oriIdx < 0 || p.oriIdx >= static_cast<int>(it.orientations.size())) {
            if (errOut) *errOut = "Invalid oriIdx";
            return false;
        }
        const auto& ori = it.orientations[p.oriIdx];
        if (it.orientGroupIdx >= 0) {
            int deg = normAngleDeg(ori.angleDeg);
            if (groupAngle[it.orientGroupIdx] < 0) {
                groupAngle[it.orientGroupIdx] = deg;
            } else if (groupAngle[it.orientGroupIdx] != deg) {
                if (errOut) *errOut = "Orientation group phase mismatch";
                return false;
            }
        }
        if (!isPlacementDomainFeasible(ctx, it, ori, p.x64, p.y64)) {
            if (errOut) *errOut = "Domain/selvedge/pattern violation";
            return false;
        }
        if (!isInsideMaterialExact(ctx, ori, p.x64, p.y64)) {
            if (errOut) *errOut = "Outside material or inside material hole";
            return false;
        }
        worldPolys[i] = buildWorldExactPaths(ori, p.x64, p.y64);
        if (ori.quantPadded && ctx.effectiveGapMm <= 1e-6) {
            anyQuantPadded = true;
            Clipper2Lib::Paths64 qp;
            qp.reserve(1 + ori.collHoles.size());
            qp.push_back(Clipper2Lib::TranslatePath(ori.collOuter, p.x64, p.y64));
            for (const auto& h : ori.collHoles) {
                auto wh = Clipper2Lib::TranslatePath(h, p.x64, p.y64);
                std::reverse(wh.begin(), wh.end());
                qp.push_back(std::move(wh));
            }
            quantSafePolys[i] = std::move(qp);
        }
        IRect eb{p.x64 + ori.exactBbox.minX, p.y64 + ori.exactBbox.minY,
                 p.x64 + ori.exactBbox.maxX, p.y64 + ori.exactBbox.maxY};
        for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) {
            if (!it.isHardDefect[ei] || !eb.intersects(ctx.exclusions[ei].bbox, 2)) continue;
            if (overlapAreaExactMm2(worldPolys[i], {ctx.exclusions[ei].poly}) > 0.0) {
                if (errOut) *errOut = "Overlaps hard exclusion";
                return false;
            }
        }
    }
    int64_t gapPad = toI64(ctx.effectiveGapMm) + 5;
    std::vector<IRect> exactBoxes(placements.size());
    std::vector<size_t> sweepOrder(placements.size());
    for (size_t i = 0; i < placements.size(); ++i) {
        const auto& pa = placements[i];
        const auto& oriA = ctx.itemTypes[pa.typeIdx].orientations[pa.oriIdx];
        exactBoxes[i] = {pa.x64 + oriA.exactBbox.minX, pa.y64 + oriA.exactBbox.minY,
                         pa.x64 + oriA.exactBbox.maxX, pa.y64 + oriA.exactBbox.maxY};
        sweepOrder[i] = i;
    }
    std::sort(sweepOrder.begin(), sweepOrder.end(), [&](size_t a, size_t b) {
        return exactBoxes[a].minY < exactBoxes[b].minY;
    });
    for (size_t si = 0; si < sweepOrder.size(); ++si) {
        size_t i = sweepOrder[si];
        const auto& pa = placements[i];
        const auto& oriA = ctx.itemTypes[pa.typeIdx].orientations[pa.oriIdx];
        const IRect& ba = exactBoxes[i];
        for (size_t sj = si + 1; sj < sweepOrder.size(); ++sj) {
            size_t j = sweepOrder[sj];
            const IRect& bb = exactBoxes[j];
            if (bb.minY > ba.maxY + gapPad) break;
            if (bb.maxX < ba.minX - gapPad || bb.minX > ba.maxX + gapPad) continue;
            const auto& pb = placements[j];
            const auto& oriB = ctx.itemTypes[pb.typeIdx].orientations[pb.oriIdx];
            if (overlapAreaExactMm2(worldPolys[i], worldPolys[j]) > 0.0) {
                if (errOut) *errOut = "Piece overlap";
                return false;
            }
            if (anyQuantPadded && ctx.effectiveGapMm <= 1e-6 && (oriA.quantPadded || oriB.quantPadded)) {
                const auto& paPoly = oriA.quantPadded ? quantSafePolys[i] : worldPolys[i];
                const auto& pbPoly = oriB.quantPadded ? quantSafePolys[j] : worldPolys[j];
                if (overlapAreaExactMm2(paPoly, pbPoly) > 0.0) {
                    if (errOut) *errOut = "Piece quantization overlap";
                    return false;
                }
            }
            if (ctx.effectiveGapMm > 1e-6 &&
                violatesMinGapExact(oriA, pa.x64, pa.y64, oriB, pb.x64, pb.y64, ctx.effectiveGapMm)) {
                if (errOut) *errOut = "Minimum gap violated";
                return false;
            }
        }
    }
    return true;
}

void PlacementSpatialIndex::init(int64_t x0, int64_t y0, int64_t x1, int64_t y1, int cols, int rows) {
    minX = x0;
    minY = y0;
    gx = std::max(1, cols);
    gy = std::max(1, rows);
    cellW = std::max<int64_t>(100, (std::max<int64_t>(100, x1 - x0) + gx - 1) / gx);
    cellH = std::max<int64_t>(100, (std::max<int64_t>(100, y1 - y0) + gy - 1) / gy);
    cells.assign(static_cast<size_t>(gx * gy), {});
    mark.clear();
    stamp = 1;
}

void PlacementSpatialIndex::clear() {
    for (auto& c : cells) c.clear();
}

void PlacementSpatialIndex::insert(size_t idx, const IRect& box) {
    if (cells.empty()) return;
    if (idx >= mark.size()) mark.resize(idx + 1, 0);
    int c0 = std::clamp(static_cast<int>((box.minX - minX) / cellW), 0, gx - 1);
    int c1 = std::clamp(static_cast<int>((box.maxX - minX) / cellW), 0, gx - 1);
    int r0 = std::clamp(static_cast<int>((box.minY - minY) / cellH), 0, gy - 1);
    int r1 = std::clamp(static_cast<int>((box.maxY - minY) / cellH), 0, gy - 1);
    for (int r = r0; r <= r1; ++r) {
        for (int c = c0; c <= c1; ++c) {
            cells[static_cast<size_t>(r) * gx + c].push_back(idx);
        }
    }
}

void PlacementSpatialIndex::rebuild(const std::vector<PlacementState>& ps) {
    if (ps.empty()) { clear(); return; }
    int64_t x0 = ps[0].collBbox.minX, x1 = ps[0].collBbox.maxX;
    int64_t y0 = ps[0].collBbox.minY, y1 = ps[0].collBbox.maxY;
    for (size_t i = 1; i < ps.size(); ++i) {
        x0 = std::min(x0, ps[i].collBbox.minX);
        x1 = std::max(x1, ps[i].collBbox.maxX);
        y0 = std::min(y0, ps[i].collBbox.minY);
        y1 = std::max(y1, ps[i].collBbox.maxY);
    }
    init(x0, y0, x1, y1, 10, 20);
    mark.assign(ps.size(), 0);
    for (size_t i = 0; i < ps.size(); ++i) insert(i, ps[i].collBbox);
}

IRect computePathsBbox(const Clipper2Lib::Paths64& ps) {
    IRect r; if (ps.empty()) return r;
    bool first = true;
    for (const auto& p : ps) for (const auto& pt : p) {
        if (first) { r.minX = r.maxX = pt.x; r.minY = r.maxY = pt.y; first = false; }
        else { r.minX = std::min(r.minX, pt.x); r.minY = std::min(r.minY, pt.y); r.maxX = std::max(r.maxX, pt.x); r.maxY = std::max(r.maxY, pt.y); }
    }
    return r;
}

double calcContactBonus(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                        const PreparedOri& ori, int64_t x64, int64_t y64) {
    return calcContactBonus(ctx, placed, ori, x64, y64, nullptr);
}

double calcContactBonus(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                        const PreparedOri& ori, int64_t x64, int64_t y64,
                        const PlacementSpatialIndex* grid) {
    double bonus = 0.0;
    int64_t wx0 = x64 + ori.exactBbox.minX, wx1 = x64 + ori.exactBbox.maxX, wy0 = y64 + ori.exactBbox.minY;
    if (wx0 <= ctx.trimLeft64 + 12) bonus += toMm(ori.height64) * 0.75;
    if (wy0 <= ctx.minY64 + 12) bonus += toMm(ori.width64) * (ctx.isStripMode ? 0.25 : 0.95);
    if (std::abs(ctx.trimRightX64 - wx1) <= 12) bonus += toMm(ori.height64) * 0.65;
    if (placed.empty() || ori.proxyOuter.size() > 36) return bonus;

    int64_t tol = ctx.gapFullPad64 + 16;
    IRect qBox{ori.collBbox.minX + x64, ori.collBbox.minY + y64, ori.collBbox.maxX + x64, ori.collBbox.maxY + y64};
    size_t n = ori.proxyOuter.size();
    int checked = 0;
    auto evalNeighbor = [&](const PlacementState& pl) {
        if (checked >= 24 || !qBox.intersects(pl.collBbox, tol)) return;
        const auto& oriB = ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx];
        if (oriB.proxyOuter.size() > 36) return;
        ++checked;
        for (size_t i = 0; i < n; ++i) {
            auto a1 = ori.proxyOuter[i], a2 = ori.proxyOuter[(i + 1) % n];
            a1.x += x64; a1.y += y64; a2.x += x64; a2.y += y64;
            double dx = static_cast<double>(a2.x - a1.x), dy = static_cast<double>(a2.y - a1.y), lenA = std::hypot(dx, dy);
            if (lenA < 50.0) continue;
            double ux = dx / lenA, uy = dy / lenA;
            for (size_t j = 0; j < oriB.proxyOuter.size(); ++j) {
                auto b1 = oriB.proxyOuter[j], b2 = oriB.proxyOuter[(j + 1) % oriB.proxyOuter.size()];
                b1.x += pl.x64; b1.y += pl.y64; b2.x += pl.x64; b2.y += pl.y64;
                double rx1 = static_cast<double>(b1.x - a1.x), ry1 = static_cast<double>(b1.y - a1.y);
                double rx2 = static_cast<double>(b2.x - a1.x), ry2 = static_cast<double>(b2.y - a1.y);
                if (std::abs(-rx1 * uy + ry1 * ux) > tol || std::abs(-rx2 * uy + ry2 * ux) > tol) continue;
                double p1 = rx1 * ux + ry1 * uy, p2 = rx2 * ux + ry2 * uy;
                double ov = std::min(lenA, std::max(p1, p2)) - std::max(0.0, std::min(p1, p2));
                if (ov > 50.0) bonus += ov / SCALE;
            }
        }
    };
    if (grid && !grid->cells.empty()) {
        IRect padBox{qBox.minX - tol, qBox.minY - tol, qBox.maxX + tol, qBox.maxY + tol};
        grid->query(padBox, [&](size_t idx) { evalNeighbor(placed[idx]); });
    } else {
        for (size_t k = placed.size(); k > 0 && checked < 24; --k) evalNeighbor(placed[k - 1]);
    }
    return bonus;
}

bool verifySpotExactQuick(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                          const PreparedItemType& item, const PreparedOri& ori,
                          int64_t x64, int64_t y64, bool avoidSoftDefects) {
    return verifySpotExactQuick(ctx, placed, item, ori, x64, y64, avoidSoftDefects, nullptr);
}

bool verifySpotExactQuick(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                          const PreparedItemType& item, const PreparedOri& ori,
                          int64_t x64, int64_t y64, bool avoidSoftDefects,
                          const PlacementSpatialIndex* grid) {
    if (!isPlacementDomainFeasible(ctx, item, ori, x64, y64)) return false;
    double sp = 0.0;
    if (obstacleCollisionPenalty(ctx, item, ori, x64, y64, &sp) > 0.0 || (avoidSoftDefects && sp > 0.0)) return false;
    IRect box{ori.collBbox.minX + x64, ori.collBbox.minY + y64, ori.collBbox.maxX + x64, ori.collBbox.maxY + y64};
    if (grid && !grid->cells.empty()) {
        bool hit = false;
        grid->query(box, [&](size_t idx) {
            if (hit) return;
            const auto& pl = placed[idx];
            if (box.intersects(pl.collBbox, 0) &&
                pairCollisionPenalty(ctx, ori, x64, y64, ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx], pl.x64, pl.y64) > 0.0) {
                hit = true;
            }
        });
        return !hit;
    }
    for (const auto& pl : placed) {
        if (!box.intersects(pl.collBbox, 0)) continue;
        if (pairCollisionPenalty(ctx, ori, x64, y64, ctx.itemTypes[pl.typeIdx].orientations[pl.oriIdx], pl.x64, pl.y64) > 0.0) return false;
    }
    return true;
}

namespace {
bool pointInFeasiblePaths(const Clipper2Lib::Point64& pt, const Clipper2Lib::Paths64& paths) {
    int winding = 0;
    for (const auto& ring : paths) {
        if (ring.size() == 1 && ring.front() == pt) return true;
        auto r = Clipper2Lib::PointInPolygon(pt, ring);
        if (r == Clipper2Lib::PointInPolygonResult::IsOn) return true;
        if (r == Clipper2Lib::PointInPolygonResult::IsInside) winding += (Clipper2Lib::Area(ring) >= 0.0) ? 1 : -1;
    }
    return winding > 0;
}
void pushScoredCand(const PreparedContext& ctx, const PreparedItemType& item, const PreparedOri& ori,
                    PlacementMode mode, int64_t rx, int64_t ry, int64_t minX, int64_t maxX, int64_t minY, int64_t maxY,
                    int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY,
                    double maxAllowedBase, const Clipper2Lib::Paths64* feasiblePtr, std::vector<CandPt>& out,
                    int64_t& droppedMinY) {
    if (rx < minX - 5 || rx > maxX + 5 || ry < minY - 5 || ry > maxY + 5) return;
    int64_t cx = std::clamp(rx, minX, maxX), cy = std::clamp(ry, minY, maxY);
    if (item.patternMatchX) cx = toI64(snapAxisNearestMm(toMm(cx), ori.anchorX, item.patternPhaseX, item.patternPeriodX, item.patternTolerance, toMm(minX), toMm(maxX)));
    if (item.patternMatchY) cy = toI64(snapAxisNearestMm(toMm(cy), ori.anchorY, item.patternPhaseY, item.patternPeriodY, item.patternTolerance, toMm(minY), toMm(maxY)));
    if (cx < minX || cx > maxX || cy < minY || cy > maxY) return;
    if (feasiblePtr && !pointInFeasiblePaths({cx, cy}, *feasiblePtr)) return;
    int64_t nMaxX = std::max(curMaxX, cx + ori.exactBbox.maxX), nMaxY = std::max(curMaxY, cy + ori.exactBbox.maxY);
    int64_t nMinX = std::min(curMinX, cx + ori.exactBbox.minX), nMinY = std::min(curMinY, cy + ori.exactBbox.minY);
    double spanY = ctx.req.preferBottom ? toMm(ctx.maxY64 - nMinY) : toMm(nMaxY);
    double spanX = ctx.req.preferRight ? toMm(ctx.trimRightX64 - nMinX) : toMm(nMaxX);
    double ownY = ctx.req.preferBottom ? toMm(ctx.maxY64 - (cy + ori.exactBbox.minY)) : toMm(cy + ori.exactBbox.maxY);
    double ownX = ctx.req.preferRight ? toMm(ctx.trimRightX64 - (cx + ori.exactBbox.minX)) : toMm(cx + ori.exactBbox.minX);
    double gw = std::max(2000.0, ctx.matWMm * 1.5), bs = 0.0;
    switch (mode) {
        case PlacementMode::BOTTOM_LEFT:       bs = ownY * 3.0 + ownX * 1.2 + spanY * 1.2; break;
        case PlacementMode::COMPACT_GRAVITY:   bs = spanY * gw + spanX + ownY * 0.25 + ownX * 0.02; break;
        case PlacementMode::LEFT_BOTTOM:       bs = spanX * gw + spanY + ownX * 0.25 + ownY * 0.02; break;
        case PlacementMode::MIN_BBOX:          bs = spanX * spanY + (ownY + ownX) * 10.0; break;
        case PlacementMode::CONTACT_CLUSTER:   bs = ownY * 2.5 + ownX * 2.0 + spanY * 0.8 + spanX * 0.5; break;
        case PlacementMode::MAX_CONTACT_LOCAL: bs = ctx.isStripMode ? (ownY * 1.0 + spanY * 0.4 + ownX * 0.12) : (ownY * 1.4 + ownX * 1.2 + spanY * 0.35 + spanX * 0.25); break;
    }
    if (bs < maxAllowedBase) out.push_back({cx, cy, bs, spanY});
    else droppedMinY = std::min(droppedMinY, cy);
}
} // namespace

void buildScoredCandidatesInto(const PreparedContext& ctx, const PreparedItemType& item,
                               const PreparedOri& ori, PlacementMode mode, const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                               int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY, double maxAllowedBase,
                               int64_t minCandY, int64_t* outDroppedMinY, std::vector<CandPt>& cands) {
    cands.clear();
    int64_t minX = item.minX64 - ori.exactBbox.minX, maxX = item.maxX64 - ori.exactBbox.maxX;
    int64_t rawMinY = ctx.minY64 - ori.exactBbox.minY;
    int64_t minY = std::max(rawMinY, minCandY);
    int64_t maxY = ctx.maxY64 - ori.exactBbox.maxY;
    int64_t droppedMinY = std::numeric_limits<int64_t>::max();
    if (maxX < minX || maxY < minY) {
        if (outDroppedMinY) *outDroppedMinY = droppedMinY;
        return;
    }
    int64_t creaseY = ctx.req.preferBottom ? curMinY : (curMaxY - ori.height64), creaseX = ctx.req.preferRight ? curMinX : (curMaxX - ori.width64);
    bool hasPattern = item.patternMatchX || item.patternMatchY;
    const Clipper2Lib::Paths64* fPtr = hasPattern ? &feasible : nullptr;
    if (cands.capacity() < feasible.size() * 12) cands.reserve(feasible.size() * 12);
    for (const auto& ring : feasible) {
        size_t rn = ring.size();
        for (size_t k = 0; k < rn; ++k) {
            const auto &p1 = ring[k], &p2 = ring[(k + 1) % rn];
            if (p1.y < minY - 5 && p2.y < minY - 5) continue;
            pushScoredCand(ctx, item, ori, mode, p1.x, p1.y, minX, maxX, minY, maxY, curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, fPtr, cands, droppedMinY);
            if ((p1.y < creaseY && p2.y > creaseY) || (p1.y > creaseY && p2.y < creaseY)) {
                double t = static_cast<double>(creaseY - p1.y) / static_cast<double>(p2.y - p1.y);
                pushScoredCand(ctx, item, ori, mode, p1.x + static_cast<int64_t>(std::llround(t * (p2.x - p1.x))), creaseY, minX, maxX, minY, maxY, curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, fPtr, cands, droppedMinY);
            }
            if ((p1.x < creaseX && p2.x > creaseX) || (p1.x > creaseX && p2.x < creaseX)) {
                double t = static_cast<double>(creaseX - p1.x) / static_cast<double>(p2.x - p1.x);
                pushScoredCand(ctx, item, ori, mode, creaseX, p1.y + static_cast<int64_t>(std::llround(t * (p2.y - p1.y))), minX, maxX, minY, maxY, curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, fPtr, cands, droppedMinY);
            }
        }
    }
    if (hasPattern && cands.size() < 12) {
        int64_t stepX = item.patternMatchX ? std::max<int64_t>(100, toI64(item.patternPeriodX)) : std::max<int64_t>(1000, fbox.width() / 8);
        int64_t stepY = item.patternMatchY ? std::max<int64_t>(100, toI64(item.patternPeriodY)) : std::max<int64_t>(1000, fbox.height() / 8);
        int64_t sx = item.patternMatchX ? toI64(snapAxisNearestMm(toMm(fbox.minX), ori.anchorX,
            item.patternPhaseX, item.patternPeriodX, item.patternTolerance, toMm(minX), toMm(maxX))) : fbox.minX;
        int64_t sy = item.patternMatchY ? toI64(snapAxisNearestMm(toMm(fbox.minY), ori.anchorY,
            item.patternPhaseY, item.patternPeriodY, item.patternTolerance, toMm(minY), toMm(maxY))) : fbox.minY;
        for (int64_t y = sy; y <= fbox.maxY && cands.size() < 96; y += stepY)
            for (int64_t x = sx; x <= fbox.maxX && cands.size() < 96; x += stepX)
                pushScoredCand(ctx, item, ori, mode, x, y, minX, maxX, minY, maxY,
                               curMinX, curMaxX, curMinY, curMaxY, maxAllowedBase, &feasible, cands, droppedMinY);
    }
    auto candCmp = [](const CandPt& a, const CandPt& b) { return a.baseScore < b.baseScore; };
    constexpr size_t kSortCap = 160;
    if (cands.size() > kSortCap) {
        std::nth_element(cands.begin(), cands.begin() + static_cast<ptrdiff_t>(kSortCap), cands.end(), candCmp);
        for (size_t i = kSortCap; i < cands.size(); ++i) droppedMinY = std::min(droppedMinY, cands[i].y);
        cands.resize(kSortCap);
    }
    std::sort(cands.begin(), cands.end(), candCmp);
    if (outDroppedMinY) *outDroppedMinY = droppedMinY;
}

std::vector<CandPt> buildScoredCandidates(const PreparedContext& ctx, const PreparedItemType& item,
                                          const PreparedOri& ori, PlacementMode mode, const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                                          int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY, double maxAllowedBase) {
    return buildScoredCandidates(ctx, item, ori, mode, feasible, fbox, curMinX, curMaxX, curMinY, curMaxY,
                                 maxAllowedBase, std::numeric_limits<int64_t>::min(), nullptr);
}

std::vector<CandPt> buildScoredCandidates(const PreparedContext& ctx, const PreparedItemType& item,
                                          const PreparedOri& ori, PlacementMode mode, const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                                          int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY, double maxAllowedBase,
                                          int64_t minCandY, int64_t* outDroppedMinY) {
    std::vector<CandPt> cands;
    buildScoredCandidatesInto(ctx, item, ori, mode, feasible, fbox, curMinX, curMaxX, curMinY, curMaxY,
                              maxAllowedBase, minCandY, outDroppedMinY, cands);
    return cands;
}

double axisPatternErrorMm(double coordMm, double anchorMm, double phaseMm, double periodMm) {
    if (periodMm <= 0.0) return 0.0;
    double rem = std::fmod(std::fmod(coordMm + anchorMm - phaseMm, periodMm) + periodMm, periodMm);
    return std::min(rem, periodMm - rem);
}

double snapAxisNearestMm(double rawMm, double anchorMm, double phaseMm, double periodMm,
                         double tolMm, double minBoundMm, double maxBoundMm) {
    if (periodMm <= 0.0) return std::clamp(rawMm, minBoundMm, maxBoundMm);
    double rem = std::fmod(std::fmod(rawMm + anchorMm - phaseMm, periodMm) + periodMm, periodMm);
    if (rem <= tolMm + 1e-9 || periodMm - rem <= tolMm + 1e-9) return std::clamp(rawMm, minBoundMm, maxBoundMm);
    double down = rawMm - rem, up = rawMm + (periodMm - rem);
    bool downOk = down >= minBoundMm - 1e-6 && down <= maxBoundMm + 1e-6;
    bool upOk = up >= minBoundMm - 1e-6 && up <= maxBoundMm + 1e-6;
    if (downOk && upOk) return rem <= (periodMm - rem) ? std::max(minBoundMm, down) : std::min(maxBoundMm, up);
    if (downOk) return std::max(minBoundMm, down);
    if (upOk) return std::min(maxBoundMm, up);
    return std::clamp(up, minBoundMm, maxBoundMm);
}

bool isPlacementDomainFeasible(const PreparedContext& ctx, const PreparedItemType& item,
                               const PreparedOri& ori, int64_t x64, int64_t y64) {
    if (x64 + ori.exactBbox.minX < item.minX64 || x64 + ori.exactBbox.maxX > item.maxX64 ||
        y64 + ori.exactBbox.minY < ctx.minY64 || y64 + ori.exactBbox.maxY > ctx.maxY64) return false;
    double xMm = toMm(x64), yMm = toMm(y64);
    if (item.patternMatchX &&
        axisPatternErrorMm(xMm, ori.anchorX, item.patternPhaseX, item.patternPeriodX) > item.patternTolerance + 1e-5) return false;
    if (item.patternMatchY &&
        axisPatternErrorMm(yMm, ori.anchorY, item.patternPhaseY, item.patternPeriodY) > item.patternTolerance + 1e-5) return false;
    return true;
}

} // namespace cutkernel::irregular
