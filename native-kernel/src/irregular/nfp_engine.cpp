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

ConvexPoly makeConvexPoly(Clipper2Lib::Path64 pts) {
    ConvexPoly cp;
    cp.pts = std::move(pts);
    cp.bbox = computeBbox(cp.pts);
    cp.cx = (cp.bbox.minX + cp.bbox.maxX) * 0.5;
    cp.cy = (cp.bbox.minY + cp.bbox.maxY) * 0.5;
    size_t n = cp.pts.size();
    cp.axes.reserve(n);
    for (size_t i = 0; i < n; ++i) {
        const auto& p0 = cp.pts[i];
        const auto& p1 = cp.pts[(i + 1) % n];
        double ex = static_cast<double>(p1.x - p0.x);
        double ey = static_cast<double>(p1.y - p0.y);
        double len = std::hypot(ex, ey);
        if (len < 1e-9) continue;
        double nx = ey / len, ny = -ex / len;
        bool dup = false;
        for (const auto& prev : cp.axes) {
            if (std::abs(nx * prev.ny - ny * prev.nx) < 1e-7) { dup = true; break; }
        }
        if (dup) continue;
        double minP = std::numeric_limits<double>::infinity();
        double maxP = -std::numeric_limits<double>::infinity();
        for (const auto& q : cp.pts) {
            double pr = q.x * nx + q.y * ny;
            if (pr < minP) minP = pr;
            if (pr > maxP) maxP = pr;
        }
        cp.axes.push_back({nx, ny, minP, maxP});
    }
    return cp;
}

std::vector<ConvexPoly> decomposeConvexCCW(const Clipper2Lib::Path64& ccwPoly) {
    auto pts = ccwPoly;
    ensurePositiveWinding(pts);
    if (pts.size() < 3) return {};
    if (isConvexCCW(pts)) return {makeConvexPoly(std::move(pts))};

    auto pieces = earClipTriangulate(pts);
    if (pieces.empty()) {
        Clipper2Lib::Paths64 delTris;
        if (Clipper2Lib::Triangulate({pts}, delTris, false) == Clipper2Lib::TriangulateResult::success) {
            for (auto& t : delTris) { ensurePositiveWinding(t); if (t.size() >= 3) pieces.push_back(std::move(t)); }
        }
    }
    if (pieces.empty()) {
        return {makeConvexPoly(convexHullCCW(pts))};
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
        out.push_back(makeConvexPoly(std::move(p)));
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

NfpEntry NfpCache::buildEntry(Clipper2Lib::Paths64&& ps) {
    NfpEntry entry;
    entry.paths = std::move(ps);
    entry.ringBboxes.reserve(entry.paths.size());
    bool first = true;
    for (const auto& r : entry.paths) {
        IRect rb = computeBbox(r);
        if (first && !r.empty()) {
            entry.totalBbox = rb;
            first = false;
        } else if (!r.empty()) {
            entry.totalBbox.minX = std::min(entry.totalBbox.minX, rb.minX);
            entry.totalBbox.minY = std::min(entry.totalBbox.minY, rb.minY);
            entry.totalBbox.maxX = std::max(entry.totalBbox.maxX, rb.maxX);
            entry.totalBbox.maxY = std::max(entry.totalBbox.maxY, rb.maxY);
        }
        entry.ringBboxes.push_back(rb);
    }
    return entry;
}

static Clipper2Lib::Paths64 negatePaths(const Clipper2Lib::Paths64& src) {
    Clipper2Lib::Paths64 out;
    out.reserve(src.size());
    for (const auto& ring : src) {
        Clipper2Lib::Path64 nr;
        nr.reserve(ring.size());
        for (const auto& p : ring) nr.emplace_back(-p.x, -p.y);
        out.push_back(std::move(nr));
    }
    return out;
}
const NfpEntry& NfpCache::getOuterNfpEntry(int typeA, int rotA, int typeB, int rotB) const {
    if (sharedPairSrc_) return sharedPairSrc_->getOuterNfpEntry(typeA, rotA, typeB, rotB);
    uint64_t k = outerKey(typeA, rotA, typeB, rotB);
    if (const NfpEntry* hit = outerCache_.findPtr(k)) return *hit;
    if (typeA > typeB || (typeA == typeB && rotA > rotB)) {
        return outerCache_.insertOrGet(k, buildEntry(negatePaths(getOuterNfpEntry(typeB, rotB, typeA, rotA).paths)));
    }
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
                auto inverted = negatePaths(hIfpBA);
                if (ctx_.effectiveGapMm <= 1e-6) {
                    auto exp = Clipper2Lib::InflatePaths(inverted, 1.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
                    if (!exp.empty()) inverted = std::move(exp);
                }
                nfp = Clipper2Lib::Difference(nfp, inverted, Clipper2Lib::FillRule::NonZero);
            }
        }
    }
    return outerCache_.insertOrGet(k, buildEntry(std::move(nfp)));
}

const Clipper2Lib::Paths64& NfpCache::getStaticIfp(int typeIdx, int rotIdx, bool avoidSoftDefects) const {
    if (sharedPairSrc_ && shareStaticIfp_) return sharedPairSrc_->getStaticIfp(typeIdx, rotIdx, avoidSoftDefects);
    uint64_t k = ifpKey(typeIdx, rotIdx, avoidSoftDefects);
    if (const auto* hit = staticIfpCache_.findPtr(k)) return *hit;

    const auto& item = ctx_.itemTypes[typeIdx];
    const auto& ori = item.orientations[rotIdx];
    int64_t domMinX = item.minX64 - ori.exactBbox.minX, domMaxX = item.maxX64 - ori.exactBbox.maxX;
    int64_t domMinY = ctx_.minY64 - ori.exactBbox.minY, domMaxY = ctx_.maxY64 - ori.exactBbox.maxY;
    int64_t chPad = (ctx_.effectiveGapMm <= 1e-6) ? 2 : 1;

    Clipper2Lib::Paths64 ifp;
    // An exact fit has one translation and no polygonal area for Clipper to preserve.
    if (domMinX == domMaxX && domMinY == domMaxY) {
        if (isInsideMaterialExact(ctx_, ori, domMinX, domMinY) &&
            verifySpotExactQuick(ctx_, {}, item, ori, domMinX, domMinY, avoidSoftDefects)) {
            ifp.push_back({Clipper2Lib::Point64(domMinX, domMinY)});
        }
        return staticIfpCache_.insertOrGet(k, std::move(ifp));
    }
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
    return staticIfpCache_.insertOrGet(k, std::move(ifp));
}

const Clipper2Lib::Paths64& NfpCache::getHoleIfp(int outerType, int outerRot, int holeIdx,
                                                 int innerType, int innerRot) const {
    if (sharedPairSrc_) return sharedPairSrc_->getHoleIfp(outerType, outerRot, holeIdx, innerType, innerRot);
    uint64_t k = holeKey(outerType, outerRot, holeIdx, innerType, innerRot);
    if (const auto* hit = holeIfpCache_.findPtr(k)) return *hit;
    const auto& outerOri = ctx_.itemTypes[outerType].orientations[outerRot];
    const auto& innerOri = ctx_.itemTypes[innerType].orientations[innerRot];
    Clipper2Lib::Paths64 hIfp;
    if (holeIdx >= 0 && holeIdx < static_cast<int>(outerOri.collHoles.size())) {
        hIfp = computeHoleIfpPaths(outerOri.collHoles[holeIdx],
                                   innerOri.collOuter, innerOri.collConvex, innerOri.collBbox);
    }
    return holeIfpCache_.insertOrGet(k, std::move(hIfp));
}

void NfpCache::prewarmAll(bool includeSoftStaticIfp, int workers) {
    int totalOris = 0;
    for (const auto& it : ctx_.itemTypes) totalOris += static_cast<int>(it.orientations.size());
    int nTypes = static_cast<int>(ctx_.itemTypes.size());
    if (!sharedPairSrc_ || !shareStaticIfp_) {
        for (int tA = 0; tA < nTypes; ++tA) {
            if (ctx_.itemTypes[tA].qty <= 0) continue;
            int rA = static_cast<int>(ctx_.itemTypes[tA].orientations.size());
            for (int a = 0; a < rA; ++a) {
                getStaticIfp(tA, a, true);
                if (includeSoftStaticIfp) getStaticIfp(tA, a, false);
            }
        }
    }
    if (!sharedPairSrc_ && !ctx_.denseAngleMode && totalOris <= 96 && totalOris > 0) {
        std::vector<std::array<int, 4>> pairs;
        pairs.reserve(static_cast<size_t>(totalOris * (totalOris + 1) / 2));
        for (int tA = 0; tA < nTypes; ++tA) {
            int rA = static_cast<int>(ctx_.itemTypes[tA].orientations.size());
            for (int a = 0; a < rA; ++a)
                for (int tB = tA; tB < nTypes; ++tB) {
                    int rB = static_cast<int>(ctx_.itemTypes[tB].orientations.size());
                    int startB = (tB == tA) ? a : 0;
                    for (int b = startB; b < rB; ++b) pairs.push_back({tA, a, tB, b});
                }
        }
        auto budget = (ctx_.deadline - ctx_.startTime) / 5;
        auto pwDead = std::min(ctx_.deadline, ctx_.startTime + std::min(budget, std::chrono::steady_clock::duration(std::chrono::milliseconds(1000))));
        int nThr = std::clamp(workers, 1, 6);
        std::atomic<size_t> idx{0};
        std::vector<std::thread> ths;
        for (int t = 0; t < nThr; ++t) {
            ths.emplace_back([&]() {
                while (std::chrono::steady_clock::now() < pwDead) {
                    size_t k = idx.fetch_add(1, std::memory_order_relaxed);
                    if (k >= pairs.size()) break;
                    getOuterNfpEntry(pairs[k][0], pairs[k][1], pairs[k][2], pairs[k][3]);
                }
            });
        }
        for (auto& th : ths) th.join();
    }
    concurrentSafe_ = true;
}

double satConvexOverlapScore(const ConvexPoly& a, int64_t ax, int64_t ay,
                             const ConvexPoly& b, int64_t bx, int64_t by,
                             int64_t* outPushX, int64_t* outPushY) {
    if (a.bbox.maxX + ax < b.bbox.minX + bx || a.bbox.minX + ax > b.bbox.maxX + bx ||
        a.bbox.maxY + ay < b.bbox.minY + by || a.bbox.minY + ay > b.bbox.maxY + by)
        return 0.0;

    const bool needPush = (outPushX != nullptr || outPushY != nullptr);
    double minPen = std::numeric_limits<double>::infinity(), bestNx = 0.0, bestNy = 0.0;
    auto testAxes = [&](const ConvexPoly& host, int64_t hx, int64_t hy,
                        const ConvexPoly& guest, int64_t gx, int64_t gy) {
        const auto* gPts = guest.pts.data();
        const size_t gn = guest.pts.size();
        for (const auto& axInfo : host.axes) {
            const double nx = axInfo.nx, ny = axInfo.ny;
            const double hShift = static_cast<double>(hx) * nx + static_cast<double>(hy) * ny;
            const double minH = axInfo.minProj + hShift;
            const double maxH = axInfo.maxProj + hShift;
            double minG0 = 1e30, maxG0 = -1e30;
            for (size_t i = 0; i < gn; ++i) {
                double pr = static_cast<double>(gPts[i].x) * nx + static_cast<double>(gPts[i].y) * ny;
                if (pr < minG0) minG0 = pr;
                if (pr > maxG0) maxG0 = pr;
            }
            const double gShift = static_cast<double>(gx) * nx + static_cast<double>(gy) * ny;
            const double ov = std::min(maxH, maxG0 + gShift) - std::max(minH, minG0 + gShift);
            if (ov <= 1e-6) return false;
            if (ov < minPen) {
                minPen = ov;
                if (needPush) { bestNx = nx; bestNy = ny; }
            }
        }
        return true;
    };
    if (!testAxes(a, ax, ay, b, bx, by) || !testAxes(b, bx, by, a, ax, ay) ||
        !std::isfinite(minPen) || minPen <= 1e-6) return 0.0;
    if (needPush) {
        double dir = ((a.cx + ax - (b.cx + bx)) * bestNx + (a.cy + ay - (b.cy + by)) * bestNy >= 0.0) ? 1.0 : -1.0;
        if (outPushX) *outPushX = static_cast<int64_t>(std::llround(bestNx * dir * minPen));
        if (outPushY) *outPushY = static_cast<int64_t>(std::llround(bestNy * dir * minPen));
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
    if (cdeBoundingDisjoint(oriA.cdeProxy, ax, ay, oriB.cdeProxy, bx, by)) return 0.0;

    auto canFitAnyHole = [](const PreparedOri& host, const IRect& guest) {
        for (const auto& h : host.collHoles) {
            IRect hb = computeBbox(h);
            if (guest.width() <= hb.width() && guest.height() <= hb.height()) return true;
        }
        return false;
    };
    bool checkHoles = (!oriA.collHoles.empty() && canFitAnyHole(oriA, bb))
                   || (!oriB.collHoles.empty() && canFitAnyHole(oriB, ba));

    const bool needPush = (outPushX != nullptr || outPushY != nullptr);
    if (!checkHoles && !needPush) {
        double cdePen = cdeInscribedOverlap(oriA.cdeProxy, ax, ay, oriB.cdeProxy, bx, by);
        if (cdePen > 0.0) return cdePen;
    }

    double satTotal = 0.0, maxPen = 0.0;
    int64_t px = 0, py = 0;
    if (oriA.collConvex.size() == 1 && oriB.collConvex.size() == 1) {
        satTotal = satConvexOverlapScore(oriA.collConvex[0], ax, ay, oriB.collConvex[0], bx, by,
                                         needPush ? &px : nullptr, needPush ? &py : nullptr);
    } else {
        for (const auto& ca : oriA.collConvex) {
            for (const auto& cb : oriB.collConvex) {
                int64_t tx = 0, ty = 0;
                double s = satConvexOverlapScore(ca, ax, ay, cb, bx, by,
                                                 needPush ? &tx : nullptr, needPush ? &ty : nullptr);
                if (s > 0.0) {
                    satTotal += s;
                    if (needPush && s > maxPen) { maxPen = s; px = tx; py = ty; }
                }
            }
        }
    }
    if (satTotal <= 0.0) return 0.0;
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
        if (ov <= 0.0) return 0.0;
        if (outPushX) *outPushX = px;
        if (outPushY) *outPushY = py;
        return ov * SCALE * SCALE;
    }
    if (outPushX) *outPushX = px;
    if (outPushY) *outPushY = py;
    return satTotal;
}

double obstacleCollisionPenalty(const PreparedContext& ctx, const PreparedItemType& item,
                                const PreparedOri& ori, int64_t x64, int64_t y64,
                                double* outSoftPenalty) {
    if (outSoftPenalty) *outSoftPenalty = 0.0;
    double hardPen = 0.0;
    IRect eb{ori.exactBbox.minX + x64, ori.exactBbox.minY + y64, ori.exactBbox.maxX + x64, ori.exactBbox.maxY + y64};
    if (!ctx.isRectMaterial && (!ctx.matConcavityObs.empty() || !ctx.matHoleObs.empty())) {
        IRect pBox{ori.proxyBbox.minX + x64, ori.proxyBbox.minY + y64, ori.proxyBbox.maxX + x64, ori.proxyBbox.maxY + y64};
        Clipper2Lib::Path64 wp;
        auto checkObs = [&](const std::vector<PreparedObstacle>& obsList) {
            for (const auto& obs : obsList) {
                if (!pBox.intersects(obs.bbox, 2)) continue;
                double sat = 0.0;
                for (const auto& cp : ori.proxyConvex)
                    for (const auto& oc : obs.convex) sat += satConvexOverlapScore(cp, x64, y64, oc, 0, 0);
                if (sat <= 0.0) continue;
                if (wp.empty()) wp = Clipper2Lib::TranslatePath(ori.proxyOuter, x64, y64);
                double ov = overlapAreaExactMm2({wp}, {obs.poly});
                if (ov > 0.0) hardPen += ov * SCALE * SCALE;
            }
        };
        checkObs(ctx.matConcavityObs);
        checkObs(ctx.matHoleObs);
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

} // namespace cutkernel::irregular
