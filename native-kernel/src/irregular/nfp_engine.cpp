#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
#include <numeric>

namespace cutkernel::irregular {

namespace {

bool isConvexCCW(const Clipper2Lib::Path64& pts) {
    size_t n = pts.size();
    if (n < 3) return false;
    for (size_t i = 0; i < n; ++i) {
        if (crossD(pts[i], pts[(i + 1) % n], pts[(i + 2) % n]) < -0.5) return false;
    }
    return true;
}

bool pointInTriCCW(const Clipper2Lib::Point64& p, const Clipper2Lib::Point64& a,
                   const Clipper2Lib::Point64& b, const Clipper2Lib::Point64& c) {
    return crossD(a, b, p) >= -0.5 && crossD(b, c, p) >= -0.5 && crossD(c, a, p) >= -0.5;
}

std::vector<Clipper2Lib::Path64> earClipTriangulate(const Clipper2Lib::Path64& poly) {
    Clipper2Lib::Path64 rem = poly;
    std::vector<Clipper2Lib::Path64> tris;
    if (rem.size() < 3) return tris;
    tris.reserve(rem.size() - 2);
    size_t guard = rem.size() * rem.size() + 32;

    while (rem.size() > 3 && guard-- > 0) {
        size_t n = rem.size(), bestEar = n;
        double bestScore = -1.0;
        for (size_t i = 0; i < n; ++i) {
            const auto &prev = rem[(i + n - 1) % n], &curr = rem[i], &next = rem[(i + 1) % n];
            double cr = crossD(prev, curr, next);
            if (cr <= 0.5) continue;
            bool contains = false;
            for (size_t j = 0; j < n; ++j) {
                if (j == (i + n - 1) % n || j == i || j == (i + 1) % n) continue;
                if (pointInTriCCW(rem[j], prev, curr, next)) { contains = true; break; }
            }
            if (!contains) {
                auto dSq = [](const Clipper2Lib::Point64& p, const Clipper2Lib::Point64& q) {
                    double dx = static_cast<double>(p.x - q.x), dy = static_cast<double>(p.y - q.y);
                    return dx * dx + dy * dy;
                };
                double perimSq = dSq(prev, curr) + dSq(curr, next) + dSq(next, prev);
                double score = perimSq > 1.0 ? cr / perimSq : cr;
                if (score > bestScore) { bestScore = score; bestEar = i; }
            }
        }
        if (bestEar == n) return {};
        tris.push_back({rem[(bestEar + n - 1) % n], rem[bestEar], rem[(bestEar + 1) % n]});
        rem.erase(rem.begin() + static_cast<ptrdiff_t>(bestEar));
    }
    if (rem.size() == 3 && crossD(rem[0], rem[1], rem[2]) > 0.5) tris.push_back(rem);
    return tris;
}

bool tryMergeConvexPair(const Clipper2Lib::Path64& a, const Clipper2Lib::Path64& b, Clipper2Lib::Path64& out) {
    size_t na = a.size(), nb = b.size();
    for (size_t ia = 0; ia < na; ++ia) {
        const auto &a1 = a[ia], &a2 = a[(ia + 1) % na];
        for (size_t ib = 0; ib < nb; ++ib) {
            if (a1 == b[(ib + 1) % nb] && a2 == b[ib]) {
                out.clear();
                out.reserve(na + nb - 2);
                for (size_t k = 0; k < na; ++k) out.push_back(a[(ia + 1 + k) % na]);
                for (size_t k = 1; k + 1 < nb; ++k) out.push_back(b[(ib + 1 + k) % nb]);
                for (size_t k = 0; k < out.size() && out.size() > 3;) {
                    size_t m = out.size();
                    if (std::abs(crossD(out[(k + m - 1) % m], out[k], out[(k + 1) % m])) <= 0.5)
                        out.erase(out.begin() + static_cast<ptrdiff_t>(k));
                    else ++k;
                }
                return isConvexCCW(out);
            }
        }
    }
    return false;
}

size_t minYXIdx(const Clipper2Lib::Path64& p) {
    size_t best = 0;
    for (size_t i = 1; i < p.size(); ++i)
        if (p[i].y < p[best].y || (p[i].y == p[best].y && p[i].x < p[best].x)) best = i;
    return best;
}

int compareEdgePolar(int64_t ux, int64_t uy, int64_t wx, int64_t wy) {
    int hu = (uy > 0 || (uy == 0 && ux >= 0)) ? 0 : 1;
    int hw = (wy > 0 || (wy == 0 && wx >= 0)) ? 0 : 1;
    if (hu != hw) return hu < hw ? -1 : 1;
    double cr = static_cast<double>(ux) * static_cast<double>(wy)
              - static_cast<double>(uy) * static_cast<double>(wx);
    return cr > 0.5 ? -1 : (cr < -0.5 ? 1 : 0);
}

Clipper2Lib::Path64 negateCCW(const Clipper2Lib::Path64& p) {
    Clipper2Lib::Path64 neg;
    neg.reserve(p.size());
    for (const auto& pt : p) neg.emplace_back(-pt.x, -pt.y);
    return neg;
}

Clipper2Lib::Path64 clipPolyHalfPlane(const Clipper2Lib::Path64& poly,
                                      const Clipper2Lib::Point64& p0, const Clipper2Lib::Point64& p1) {
    if (poly.empty()) return {};
    Clipper2Lib::Path64 out;
    size_t n = poly.size();
    for (size_t i = 0; i < n; ++i) {
        const auto &curr = poly[i], &next = poly[(i + 1) % n];
        double c1 = crossD(p0, p1, curr), c2 = crossD(p0, p1, next);
        bool in1 = c1 >= -0.5, in2 = c2 >= -0.5;
        auto intersectEdge = [&]() {
            double denom = c1 - c2;
            if (std::abs(denom) < 1e-6) return curr;
            double t = c1 / denom;
            return Clipper2Lib::Point64(
                static_cast<int64_t>(std::llround(curr.x + t * (next.x - curr.x))),
                static_cast<int64_t>(std::llround(curr.y + t * (next.y - curr.y))));
        };
        if (in1 && in2) out.push_back(next);
        else if (in1 && !in2) out.push_back(intersectEdge());
        else if (!in1 && in2) { out.push_back(intersectEdge()); out.push_back(next); }
    }
    Clipper2Lib::Path64 dedup;
    for (const auto& p : out) if (dedup.empty() || dedup.back() != p) dedup.push_back(p);
    if (dedup.size() > 1 && dedup.front() == dedup.back()) dedup.pop_back();
    return dedup;
}

Clipper2Lib::Paths64 computeHoleIfpPaths(const Clipper2Lib::Path64& holeCCW,
                                         const Clipper2Lib::Path64& partOuter,
                                         const std::vector<ConvexPoly>& partConvex,
                                         const IRect& partBbox) {
    IRect hbox = computeBbox(holeCCW);
    if (partBbox.width() > hbox.width() || partBbox.height() > hbox.height()) return {};
    auto holeHull = convexHullCCW(holeCCW);
    auto ifp = computeConvexIfp(holeHull, partOuter, partBbox);
    if (ifp.empty()) return {};

    auto concavities = Clipper2Lib::Difference({holeHull}, {holeCCW}, Clipper2Lib::FillRule::NonZero);
    if (!concavities.empty()) {
        Clipper2Lib::Paths64 forbidden;
        for (auto& conc : concavities) {
            ensurePositiveWinding(conc);
            auto nfp = computeOuterNfpPaths(conc, decomposeConvexCCW(conc), partOuter, partConvex);
            forbidden.insert(forbidden.end(), nfp.begin(), nfp.end());
        }
        if (!forbidden.empty()) ifp = Clipper2Lib::Difference(ifp, forbidden, Clipper2Lib::FillRule::NonZero);
    }
    return ifp;
}

} // namespace

std::vector<ConvexPoly> decomposeConvexCCW(const Clipper2Lib::Path64& ccwPoly) {
    auto pts = ccwPoly;
    ensurePositiveWinding(pts);
    if (pts.size() < 3) return {};
    if (isConvexCCW(pts)) return {ConvexPoly{pts, computeBbox(pts)}};

    auto pieces = earClipTriangulate(pts);
    if (pieces.empty()) {
        Clipper2Lib::Paths64 delTris;
        if (Clipper2Lib::Triangulate({pts}, delTris, false) == Clipper2Lib::TriangulateResult::success) {
            for (auto& t : delTris) { ensurePositiveWinding(t); if (t.size() >= 3) pieces.push_back(std::move(t)); }
        }
    }
    if (pieces.empty()) {
        auto hull = convexHullCCW(pts);
        return {ConvexPoly{hull, computeBbox(hull)}};
    }

    bool merged = true;
    while (merged && pieces.size() > 1) {
        merged = false;
        for (size_t i = 0; i < pieces.size() && !merged; ++i) {
            for (size_t j = i + 1; j < pieces.size(); ++j) {
                Clipper2Lib::Path64 cand;
                if (tryMergeConvexPair(pieces[i], pieces[j], cand)) {
                    pieces[i] = std::move(cand);
                    pieces.erase(pieces.begin() + static_cast<ptrdiff_t>(j));
                    merged = true;
                    break;
                }
            }
        }
    }
    std::vector<ConvexPoly> out;
    out.reserve(pieces.size());
    for (auto& p : pieces) {
        ensurePositiveWinding(p);
        out.push_back(ConvexPoly{p, computeBbox(p)});
    }
    return out;
}

Clipper2Lib::Path64 minkowskiSumConvexCCW(const Clipper2Lib::Path64& p, const Clipper2Lib::Path64& q) {
    size_t np = p.size(), nq = q.size();
    if (np < 3 || nq < 3) return {};
    size_t ip0 = minYXIdx(p), jq0 = minYXIdx(q);
    Clipper2Lib::Path64 out;
    out.reserve(np + nq);
    size_t i = 0, j = 0;
    while (i < np || j < nq) {
        const auto &pv = p[(ip0 + (i % np)) % np], &qv = q[(jq0 + (j % nq)) % nq];
        Clipper2Lib::Point64 sum(pv.x + qv.x, pv.y + qv.y);
        if (out.empty() || out.back() != sum) out.push_back(sum);
        if (i >= np) { ++j; continue; }
        if (j >= nq) { ++i; continue; }
        const auto &pn = p[(ip0 + ((i + 1) % np)) % np], &qn = q[(jq0 + ((j + 1) % nq)) % nq];
        int cmp = compareEdgePolar(pn.x - pv.x, pn.y - pv.y, qn.x - qv.x, qn.y - qv.y);
        if (cmp < 0) ++i; else if (cmp > 0) ++j; else { ++i; ++j; }
    }
    if (out.size() > 1 && out.front() == out.back()) out.pop_back();
    return out;
}

Clipper2Lib::Paths64 computeOuterNfpPaths(const Clipper2Lib::Path64& polyA,
                                          const std::vector<ConvexPoly>& convA,
                                          const Clipper2Lib::Path64& polyB,
                                          const std::vector<ConvexPoly>& convB) {
    if (polyA.size() < 3 || polyB.size() < 3) return {};
    if (convA.empty() || convB.empty()) return Clipper2Lib::MinkowskiDiff(polyB, polyA, true);
    Clipper2Lib::Paths64 pieces;
    pieces.reserve(convA.size() * convB.size());
    std::vector<Clipper2Lib::Path64> negB;
    negB.reserve(convB.size());
    for (const auto& cb : convB) negB.push_back(negateCCW(cb.pts));
    for (const auto& ca : convA)
        for (const auto& nb : negB) {
            auto sum = minkowskiSumConvexCCW(ca.pts, nb);
            if (sum.size() >= 3) pieces.push_back(std::move(sum));
        }
    if (pieces.size() <= 1) return pieces;
    return Clipper2Lib::Union(pieces, Clipper2Lib::FillRule::NonZero);
}

Clipper2Lib::Paths64 computeConvexIfp(const Clipper2Lib::Path64& convexContainer,
                                      const Clipper2Lib::Path64& polyB, const IRect& bboxB) {
    if (convexContainer.size() < 3 || polyB.size() < 3) return {};
    IRect cbox = computeBbox(convexContainer);
    int64_t minX = cbox.minX - bboxB.minX, maxX = cbox.maxX - bboxB.maxX;
    int64_t minY = cbox.minY - bboxB.minY, maxY = cbox.maxY - bboxB.maxY;
    if (maxX < minX || maxY < minY) return {};

    Clipper2Lib::Path64 cur = rectPath64(minX, minY, maxX, maxY);
    size_t nc = convexContainer.size();
    for (size_t i = 0; i < nc && cur.size() >= 3; ++i) {
        const auto &a = convexContainer[i], &b = convexContainer[(i + 1) % nc];
        int64_t ex = b.x - a.x, ey = b.y - a.y;
        double nx = -static_cast<double>(ey), ny = static_cast<double>(ex);
        double minDot = polyB[0].x * nx + polyB[0].y * ny;
        size_t bestQ = 0;
        for (size_t q = 1; q < polyB.size(); ++q) {
            double d = polyB[q].x * nx + polyB[q].y * ny;
            if (d < minDot) { minDot = d; bestQ = q; }
        }
        Clipper2Lib::Point64 p0(a.x - polyB[bestQ].x, a.y - polyB[bestQ].y);
        Clipper2Lib::Point64 p1(p0.x + ex, p0.y + ey);
        cur = clipPolyHalfPlane(cur, p0, p1);
    }
    if (cur.size() < 3) return {};
    ensurePositiveWinding(cur);
    return std::abs(Clipper2Lib::Area(cur)) < 1.0 ? Clipper2Lib::Paths64{} : Clipper2Lib::Paths64{cur};
}

const Clipper2Lib::Paths64& NfpCache::getOuterNfp(int typeA, int rotA, int typeB, int rotB) {
    uint64_t k = outerKey(typeA, rotA, typeB, rotB);
    if (auto it = outerCache_.find(k); it != outerCache_.end()) return it->second;

    const auto& oriA = ctx_.itemTypes[typeA].orientations[rotA];
    const auto& oriB = ctx_.itemTypes[typeB].orientations[rotB];
    auto nfp = computeOuterNfpPaths(oriA.collOuter, oriA.collConvex, oriB.collOuter, oriB.collConvex);
    if (ctx_.effectiveGapMm <= 1e-6 && !nfp.empty()) {
        auto shrunk = Clipper2Lib::InflatePaths(nfp, -1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
        if (!shrunk.empty()) nfp = std::move(shrunk);
    }

    if (!nfp.empty() && !oriA.collHoles.empty()) {
        for (size_t hi = 0; hi < oriA.collHoles.size(); ++hi) {
            auto hIfp = getHoleIfp(typeA, rotA, static_cast<int>(hi), typeB, rotB);
            if (ctx_.effectiveGapMm <= 1e-6 && !hIfp.empty()) {
                auto exp = Clipper2Lib::InflatePaths(hIfp, 1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
                if (!exp.empty()) hIfp = std::move(exp);
            }
            if (!hIfp.empty()) nfp = Clipper2Lib::Difference(nfp, hIfp, Clipper2Lib::FillRule::NonZero);
        }
    }
    if (!nfp.empty() && !oriB.collHoles.empty()) {
        for (size_t hi = 0; hi < oriB.collHoles.size(); ++hi) {
            const auto& hIfpBA = getHoleIfp(typeB, rotB, static_cast<int>(hi), typeA, rotA);
            if (!hIfpBA.empty()) {
                Clipper2Lib::Paths64 inverted;
                for (const auto& ring : hIfpBA) {
                    Clipper2Lib::Path64 ir;
                    ir.reserve(ring.size());
                    for (const auto& p : ring) ir.emplace_back(-p.x, -p.y);
                    inverted.push_back(std::move(ir));
                }
                if (ctx_.effectiveGapMm <= 1e-6) {
                    auto exp = Clipper2Lib::InflatePaths(inverted, 1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
                    if (!exp.empty()) inverted = std::move(exp);
                }
                nfp = Clipper2Lib::Difference(nfp, inverted, Clipper2Lib::FillRule::NonZero);
            }
        }
    }
    return outerCache_.emplace(k, std::move(nfp)).first->second;
}

const Clipper2Lib::Paths64& NfpCache::getStaticIfp(int typeIdx, int rotIdx, bool avoidSoftDefects) {
    uint64_t k = ifpKey(typeIdx, rotIdx, avoidSoftDefects);
    if (auto it = staticIfpCache_.find(k); it != staticIfpCache_.end()) return it->second;

    const auto& item = ctx_.itemTypes[typeIdx];
    const auto& ori = item.orientations[rotIdx];
    int64_t domMinX = item.minX64 - ori.exactBbox.minX, domMaxX = item.maxX64 - ori.exactBbox.maxX;
    int64_t domMinY = -ori.exactBbox.minY, domMaxY = ctx_.matH64 - ori.exactBbox.maxY;
    int64_t chPad = (ctx_.effectiveGapMm <= 1e-6) ? 2 : 0;

    Clipper2Lib::Paths64 ifp;
    if (domMaxX >= domMinX && domMaxY >= domMinY) {
        auto domRect = rectPath64(domMinX - chPad, domMinY - chPad, domMaxX + chPad, domMaxY + chPad);
        if (ctx_.isRectMaterial) {
            ifp.push_back(std::move(domRect));
        } else {
            ifp = computeConvexIfp(ctx_.matHull, ori.proxyOuter, ori.exactBbox);
            if (chPad > 0 && !ifp.empty()) {
                auto exp = Clipper2Lib::InflatePaths(ifp, static_cast<double>(chPad), Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
                if (!exp.empty()) ifp = std::move(exp);
            }
            if (!ifp.empty()) ifp = Clipper2Lib::Intersect(ifp, {domRect}, Clipper2Lib::FillRule::NonZero);
            auto subtractObstacles = [&](const Clipper2Lib::Paths64& obs) {
                if (ifp.empty() || obs.empty()) return;
                Clipper2Lib::Paths64 forbid;
                for (const auto& p : obs) {
                    auto nfp = computeOuterNfpPaths(p, decomposeConvexCCW(p), ori.proxyOuter, ori.proxyConvex);
                    forbid.insert(forbid.end(), nfp.begin(), nfp.end());
                }
                if (chPad > 0 && !forbid.empty()) {
                    forbid = Clipper2Lib::InflatePaths(forbid, -1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
                }
                if (!forbid.empty()) ifp = Clipper2Lib::Difference(ifp, forbid, Clipper2Lib::FillRule::NonZero);
            };
            subtractObstacles(ctx_.matConcavities);
            subtractObstacles(ctx_.matHoles);
        }
        if (!ifp.empty() && !ctx_.exclusions.empty()) {
            Clipper2Lib::Paths64 forbid;
            for (size_t ei = 0; ei < ctx_.exclusions.size(); ++ei) {
                if (!item.isHardDefect[ei] && !avoidSoftDefects) continue;
                const auto& ex = ctx_.exclusions[ei];
                auto nfp = computeOuterNfpPaths(ex.poly, ex.convex, ori.proxyOuter, ori.proxyConvex);
                forbid.insert(forbid.end(), nfp.begin(), nfp.end());
            }
            if (chPad > 0 && !forbid.empty()) {
                forbid = Clipper2Lib::InflatePaths(forbid, -1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
            }
            if (!forbid.empty()) ifp = Clipper2Lib::Difference(ifp, forbid, Clipper2Lib::FillRule::NonZero);
        }
    }
    return staticIfpCache_.emplace(k, std::move(ifp)).first->second;
}

const Clipper2Lib::Paths64& NfpCache::getHoleIfp(int outerType, int outerRot, int holeIdx,
                                                 int innerType, int innerRot) {
    uint64_t k = holeKey(outerType, outerRot, holeIdx, innerType, innerRot);
    if (auto it = holeIfpCache_.find(k); it != holeIfpCache_.end()) return it->second;
    const auto& outerOri = ctx_.itemTypes[outerType].orientations[outerRot];
    const auto& innerOri = ctx_.itemTypes[innerType].orientations[innerRot];
    Clipper2Lib::Paths64 hIfp;
    if (holeIdx >= 0 && holeIdx < static_cast<int>(outerOri.collHoles.size())) {
        hIfp = computeHoleIfpPaths(outerOri.collHoles[holeIdx],
                                   innerOri.collOuter, innerOri.collConvex, innerOri.collBbox);
    }
    return holeIfpCache_.emplace(k, std::move(hIfp)).first->second;
}

double satConvexOverlapScore(const ConvexPoly& a, int64_t ax, int64_t ay,
                             const ConvexPoly& b, int64_t bx, int64_t by,
                             int64_t* outPushX, int64_t* outPushY) {
    if (!IRect{a.bbox.minX + ax, a.bbox.minY + ay, a.bbox.maxX + ax, a.bbox.maxY + ay}
            .intersects({b.bbox.minX + bx, b.bbox.minY + by, b.bbox.maxX + bx, b.bbox.maxY + by}, 0))
        return 0.0;

    double minPen = std::numeric_limits<double>::infinity(), bestNx = 0.0, bestNy = 0.0;
    auto testAxes = [&](const Clipper2Lib::Path64& poly) {
        size_t n = poly.size();
        for (size_t i = 0; i < n; ++i) {
            double ex = static_cast<double>(poly[(i + 1) % n].x - poly[i].x);
            double ey = static_cast<double>(poly[(i + 1) % n].y - poly[i].y);
            double len = std::hypot(ex, ey);
            if (len < 1e-9) continue;
            double nx = ey / len, ny = -ex / len;
            double minA = 1e30, maxA = -1e30, minB = 1e30, maxB = -1e30;
            for (const auto& q : a.pts) { double pr = (q.x + ax) * nx + (q.y + ay) * ny; minA = std::min(minA, pr); maxA = std::max(maxA, pr); }
            for (const auto& q : b.pts) { double pr = (q.x + bx) * nx + (q.y + by) * ny; minB = std::min(minB, pr); maxB = std::max(maxB, pr); }
            double ov = std::min(maxA, maxB) - std::max(minA, minB);
            if (ov <= 1e-6) return false;
            if (ov < minPen) {
                minPen = ov;
                double cAx = (a.bbox.minX + a.bbox.maxX) * 0.5 + ax, cAy = (a.bbox.minY + a.bbox.maxY) * 0.5 + ay;
                double cBx = (b.bbox.minX + b.bbox.maxX) * 0.5 + bx, cBy = (b.bbox.minY + b.bbox.maxY) * 0.5 + by;
                double dir = ((cAx - cBx) * nx + (cAy - cBy) * ny >= 0) ? 1.0 : -1.0;
                bestNx = nx * dir; bestNy = ny * dir;
            }
        }
        return true;
    };
    if (!testAxes(a.pts) || !testAxes(b.pts) || !std::isfinite(minPen) || minPen <= 1e-6) return 0.0;
    if (outPushX && outPushY) {
        *outPushX = static_cast<int64_t>(std::llround(bestNx * minPen));
        *outPushY = static_cast<int64_t>(std::llround(bestNy * minPen));
    }
    return minPen * minPen;
}

double pairCollisionPenalty(const PreparedContext&,
                            const PreparedOri& oriA, int64_t ax, int64_t ay,
                            const PreparedOri& oriB, int64_t bx, int64_t by,
                            int64_t* outPushX, int64_t* outPushY) {
    IRect ba{oriA.collBbox.minX + ax, oriA.collBbox.minY + ay, oriA.collBbox.maxX + ax, oriA.collBbox.maxY + ay};
    IRect bb{oriB.collBbox.minX + bx, oriB.collBbox.minY + by, oriB.collBbox.maxX + bx, oriB.collBbox.maxY + by};
    if (!ba.intersects(bb, 0)) return 0.0;

    auto canFitAnyHole = [](const PreparedOri& host, const IRect& guest) {
        for (const auto& h : host.collHoles) {
            IRect hb = computeBbox(h);
            if (guest.width() <= hb.width() && guest.height() <= hb.height()) return true;
        }
        return false;
    };
    bool checkHoles = (!oriA.collHoles.empty() && canFitAnyHole(oriA, bb))
                   || (!oriB.collHoles.empty() && canFitAnyHole(oriB, ba));
    if (checkHoles) {
        auto buildColl = [](const PreparedOri& ori, int64_t x, int64_t y) {
            Clipper2Lib::Paths64 ps{Clipper2Lib::TranslatePath(ori.collOuter, x, y)};
            for (const auto& h : ori.collHoles) {
                auto wh = Clipper2Lib::TranslatePath(h, x, y);
                std::reverse(wh.begin(), wh.end());
                ps.push_back(std::move(wh));
            }
            return ps;
        };
        double ov = overlapAreaExactMm2(buildColl(oriA, ax, ay), buildColl(oriB, bx, by));
        return ov <= 0.0 ? 0.0 : ov * SCALE * SCALE;
    }

    double total = 0.0, maxPen = 0.0;
    int64_t px = 0, py = 0;
    for (const auto& ca : oriA.collConvex) {
        for (const auto& cb : oriB.collConvex) {
            int64_t tx = 0, ty = 0;
            double s = satConvexOverlapScore(ca, ax, ay, cb, bx, by, &tx, &ty);
            if (s > 0.0) { total += s; if (s > maxPen) { maxPen = s; px = tx; py = ty; } }
        }
    }
    if (outPushX) *outPushX = px;
    if (outPushY) *outPushY = py;
    return total;
}

double obstacleCollisionPenalty(const PreparedContext& ctx, const PreparedItemType& item,
                                const PreparedOri& ori, int64_t x64, int64_t y64,
                                double* outSoftPenalty) {
    if (outSoftPenalty) *outSoftPenalty = 0.0;
    double hardPen = 0.0;
    IRect eb{ori.exactBbox.minX + x64, ori.exactBbox.minY + y64, ori.exactBbox.maxX + x64, ori.exactBbox.maxY + y64};
    if (!ctx.isRectMaterial) {
        auto wp = Clipper2Lib::TranslatePath(ori.proxyOuter, x64, y64);
        for (const auto& conc : ctx.matConcavities) {
            double ov = overlapAreaExactMm2({wp}, {conc});
            if (ov > 0.0) hardPen += ov * SCALE * SCALE;
        }
        if (!ctx.matHoles.empty()) {
            double ov = overlapAreaExactMm2({wp}, ctx.matHoles);
            if (ov > 0.0) hardPen += ov * SCALE * SCALE;
        }
    }
    for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) {
        const auto& ex = ctx.exclusions[ei];
        if (!eb.intersects(ex.bbox, 0)) continue;
        double pen = 0.0;
        for (const auto& cp : ori.proxyConvex)
            for (const auto& ec : ex.convex) pen += satConvexOverlapScore(cp, x64, y64, ec, 0, 0);
        if (pen > 0.0) {
            if (item.isHardDefect[ei]) hardPen += pen;
            else if (outSoftPenalty) *outSoftPenalty += pen;
        }
    }
    return hardPen;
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
        if (pt.x < 0 || pt.x > ctx.matW64 || pt.y < 0 || pt.y > ctx.matH64) continue;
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
        if ((++nodes & 1023) == 0 && (nodes > 400000 || std::chrono::steady_clock::now() >= deadline)) { aborted = true; return false; }
        int b = -1;
        for (int i = 0; i < NW && b < 0; ++i) {
            uint64_t avail = validMask.w[i] & ~occ.w[i];
            if (avail) for (int k = 0; k < 64; ++k) if (avail & (1ULL << k)) { b = i * 64 + k; break; }
        }
        if (b < 0) return false;
        for (int idx : byFirstQ[b]) {
            const auto& t = tmpls[idx];
            if (rem[t.ti] <= 0 || occ.overlaps(t.b)) continue;
            occ.orWith(t.b); rem[t.ti]--; chosen.push_back(idx);
            if (self(self, occ, remLeft - 1, spQ)) return true;
            chosen.pop_back(); rem[t.ti]++; occ.xorWith(t.b);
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

} // namespace cutkernel::irregular
