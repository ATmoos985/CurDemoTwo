#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <unordered_map>

namespace cutkernel::irregular {

namespace {

bool onSegment(const Clipper2Lib::Point64& a, const Clipper2Lib::Point64& b, const Clipper2Lib::Point64& p) {
    return p.x >= std::min(a.x, b.x) && p.x <= std::max(a.x, b.x)
        && p.y >= std::min(a.y, b.y) && p.y <= std::max(a.y, b.y);
}

bool segmentsIntersectOrTouch(const Clipper2Lib::Point64& a, const Clipper2Lib::Point64& b,
                              const Clipper2Lib::Point64& c, const Clipper2Lib::Point64& d) {
    if (std::max(a.x, b.x) < std::min(c.x, d.x) || std::max(c.x, d.x) < std::min(a.x, b.x) ||
        std::max(a.y, b.y) < std::min(c.y, d.y) || std::max(c.y, d.y) < std::min(a.y, b.y)) return false;
    int d1 = sgnD(crossD(a, b, c)), d2 = sgnD(crossD(a, b, d));
    int d3 = sgnD(crossD(c, d, a)), d4 = sgnD(crossD(c, d, b));
    if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) return true;
    return (d1 == 0 && onSegment(a, b, c)) || (d2 == 0 && onSegment(a, b, d))
        || (d3 == 0 && onSegment(c, d, a)) || (d4 == 0 && onSegment(c, d, b));
}

bool pointInTriangle(const Clipper2Lib::Point64& p, const Clipper2Lib::Point64& a,
                     const Clipper2Lib::Point64& b, const Clipper2Lib::Point64& c) {
    double c1 = crossD(a, b, p), c2 = crossD(b, c, p), c3 = crossD(c, a, p);
    return !((c1 < -0.5 || c2 < -0.5 || c3 < -0.5) && (c1 > 0.5 || c2 > 0.5 || c3 > 0.5));
}

bool rayRayIntersect(const Clipper2Lib::Point64& a, const Clipper2Lib::Point64& b,
                     const Clipper2Lib::Point64& d, const Clipper2Lib::Point64& c,
                     Clipper2Lib::Point64& out) {
    double ux = static_cast<double>(b.x - a.x), uy = static_cast<double>(b.y - a.y);
    double vx = static_cast<double>(c.x - d.x), vy = static_cast<double>(c.y - d.y);
    double denom = ux * (-vy) - uy * (-vx);
    if (std::abs(denom) < 1e-6) return false;
    double rhsX = static_cast<double>(c.x - b.x), rhsY = static_cast<double>(c.y - b.y);
    double t = (rhsX * (-vy) - rhsY * (-vx)) / denom;
    double u = (ux * rhsY - uy * rhsX) / denom;
    if (t <= 1e-6 || u <= 1e-6 || t > 40.0 || u > 40.0) return false;
    double px = b.x + t * ux, py = b.y + t * uy;
    if (!std::isfinite(px) || !std::isfinite(py) || std::abs(px) > 1e12 || std::abs(py) > 1e12) return false;
    out = Clipper2Lib::Point64(static_cast<int64_t>(std::llround(px)), static_cast<int64_t>(std::llround(py)));
    return true;
}

double ptSegDistSqMm(double px, double py, double ax, double ay, double bx, double by) {
    double dx = bx - ax, dy = by - ay, lenSq = dx * dx + dy * dy;
    if (lenSq <= 1e-18) return (px - ax) * (px - ax) + (py - ay) * (py - ay);
    double t = std::clamp(((px - ax) * dx + (py - ay) * dy) / lenSq, 0.0, 1.0);
    double cx = ax + t * dx - px, cy = ay + t * dy - py;
    return cx * cx + cy * cy;
}

bool segsIntersectDouble(double ax, double ay, double bx, double by,
                         double cx, double cy, double dx, double dy) {
    auto ccw = [](double x1, double y1, double x2, double y2, double x3, double y3) {
        return (x2 - x1) * (y3 - y1) - (y2 - y1) * (x3 - x1);
    };
    if (std::max(ax, bx) < std::min(cx, dx) - 1e-9 || std::max(cx, dx) < std::min(ax, bx) - 1e-9 ||
        std::max(ay, by) < std::min(cy, dy) - 1e-9 || std::max(cy, dy) < std::min(ay, by) - 1e-9) return false;
    double d1 = ccw(ax, ay, bx, by, cx, cy), d2 = ccw(ax, ay, bx, by, dx, dy);
    double d3 = ccw(cx, cy, dx, dy, ax, ay), d4 = ccw(cx, cy, dx, dy, bx, by);
    return ((d1 > 1e-11 && d2 < -1e-11) || (d1 < -1e-11 && d2 > 1e-11))
        && ((d3 > 1e-11 && d4 < -1e-11) || (d3 < -1e-11 && d4 > 1e-11));
}

bool ringViolatesGap(const Clipper2Lib::Path64& a, int64_t ax, int64_t ay,
                     const Clipper2Lib::Path64& b, int64_t bx, int64_t by, double minGapMm) {
    double minSq = minGapMm * minGapMm, pad = minGapMm + 0.02;
    size_t na = a.size(), nb = b.size();
    for (size_t i = 0; i < na; ++i) {
        double x1 = toMm(a[i].x + ax), y1 = toMm(a[i].y + ay);
        double x2 = toMm(a[(i + 1) % na].x + ax), y2 = toMm(a[(i + 1) % na].y + ay);
        double minX = std::min(x1, x2) - pad, maxX = std::max(x1, x2) + pad;
        double minY = std::min(y1, y2) - pad, maxY = std::max(y1, y2) + pad;
        for (size_t j = 0; j < nb; ++j) {
            double x3 = toMm(b[j].x + bx), y3 = toMm(b[j].y + by);
            double x4 = toMm(b[(j + 1) % nb].x + bx), y4 = toMm(b[(j + 1) % nb].y + by);
            if (std::max(x3, x4) < minX || std::min(x3, x4) > maxX ||
                std::max(y3, y4) < minY || std::min(y3, y4) > maxY) continue;
            if (segsIntersectDouble(x1, y1, x2, y2, x3, y3, x4, y4)) return true;
            double dSq = std::min(
                std::min(ptSegDistSqMm(x3, y3, x1, y1, x2, y2), ptSegDistSqMm(x4, y4, x1, y1, x2, y2)),
                std::min(ptSegDistSqMm(x1, y1, x3, y3, x4, y4), ptSegDistSqMm(x2, y2, x3, y3, x4, y4))
            );
            if (dSq + 1e-6 < minSq && std::sqrt(dSq) + 1e-3 < minGapMm) return true;
        }
    }
    return false;
}

bool containsExactPoly(const Clipper2Lib::Path64& container, const Clipper2Lib::Path64& inner) {
    constexpr int64_t SUB = 100;
    auto up = [](const Clipper2Lib::Path64& path) {
        Clipper2Lib::Path64 out;
        out.reserve(path.size());
        for (const auto& pt : path) out.emplace_back(pt.x * SUB, pt.y * SUB);
        return out;
    };
    auto diff = Clipper2Lib::Difference({up(inner)}, {up(container)}, Clipper2Lib::FillRule::NonZero);
    double area = 0.0;
    for (const auto& p : diff) area += std::abs(Clipper2Lib::Area(p));
    return area <= 1.0;
}

} // namespace

Clipper2Lib::Path64 sanitizePolygon(const std::vector<Point2D>& pts, bool* wasSanitized) {
    if (wasSanitized) *wasSanitized = false;
    Clipper2Lib::Path64 raw;
    raw.reserve(pts.size());
    for (const auto& pt : pts) {
        Clipper2Lib::Point64 ip(toI64(pt.x), toI64(pt.y));
        if (raw.empty() || raw.back() != ip) raw.push_back(ip);
    }
    if (raw.size() > 1 && raw.front() == raw.back()) raw.pop_back();
    if (raw.size() < 3) return {};

    bool selfX = raw.size() > 256;
    for (size_t i = 0; i < raw.size() && !selfX; ++i) {
        for (size_t j = i + 2; j < raw.size(); ++j) {
            if (i == 0 && j == raw.size() - 1) continue;
            if (segmentsIntersectOrTouch(raw[i], raw[(i + 1) % raw.size()], raw[j], raw[(j + 1) % raw.size()])) {
                selfX = true;
                break;
            }
        }
    }

    Clipper2Lib::Path64 cleaned;
    if (selfX || raw.size() > 64) {
        auto posRaw = raw;
        ensurePositiveWinding(posRaw);
        auto united = Clipper2Lib::Union({posRaw}, Clipper2Lib::FillRule::NonZero);
        double bestArea = -1.0;
        for (auto& cand : united) {
            double a = std::abs(Clipper2Lib::Area(cand));
            if (a > bestArea) { bestArea = a; cleaned = std::move(cand); }
        }
        if (cleaned.size() >= 3) cleaned = Clipper2Lib::SimplifyPath(cleaned, 1.0, true);
        if (wasSanitized && (selfX || cleaned.size() != raw.size())) *wasSanitized = true;
    } else {
        cleaned = raw;
        size_t origSz = cleaned.size();
        bool changed = true;
        while (changed && cleaned.size() > 3) {
            changed = false;
            for (size_t i = 0; i < cleaned.size(); ++i) {
                size_t m = cleaned.size();
                const auto &p0 = cleaned[(i + m - 1) % m], &p1 = cleaned[i], &p2 = cleaned[(i + 1) % m];
                if (std::abs(crossD(p0, p1, p2)) <= 0.5 && dotD(p0, p1, p2) >= 0.0) {
                    cleaned.erase(cleaned.begin() + static_cast<ptrdiff_t>(i));
                    changed = true;
                    break;
                }
            }
        }
        if (wasSanitized && cleaned.size() < origSz && origSz > 12) *wasSanitized = true;
    }
    if (cleaned.size() < 3) return {};
    ensurePositiveWinding(cleaned);
    return cleaned;
}

Clipper2Lib::Path64 convexHullCCW(const Clipper2Lib::Path64& pts) {
    if (pts.size() <= 3) { auto r = pts; ensurePositiveWinding(r); return r; }
    auto s = pts;
    std::sort(s.begin(), s.end(), [](const auto& a, const auto& b) {
        return a.x != b.x ? a.x < b.x : a.y < b.y;
    });
    s.erase(std::unique(s.begin(), s.end()), s.end());
    if (s.size() < 3) return s;
    Clipper2Lib::Path64 h(2 * s.size());
    size_t k = 0;
    for (const auto& p : s) {
        while (k >= 2 && crossD(h[k - 2], h[k - 1], p) <= 0.5) --k;
        h[k++] = p;
    }
    for (size_t i = s.size() - 1, t = k + 1; i > 0; --i) {
        while (k >= t && crossD(h[k - 2], h[k - 1], s[i - 1]) <= 0.5) --k;
        h[k++] = s[i - 1];
    }
    h.resize(k > 0 ? k - 1 : 0);
    ensurePositiveWinding(h);
    return h;
}

Clipper2Lib::Path64 buildConservativeProxy(const Clipper2Lib::Path64& exactCCW, int maxVerts, bool* simplified) {
    if (simplified) *simplified = false;
    if (static_cast<int>(exactCCW.size()) <= maxVerts) return exactCCW;
    if (simplified) *simplified = true;

    Clipper2Lib::Path64 cur = exactCCW;
    ensurePositiveWinding(cur);
    if (cur.size() > 3) {
        Clipper2Lib::Path64 clean;
        clean.reserve(cur.size());
        size_t n0 = cur.size();
        for (size_t i = 0; i < n0; ++i) {
            const auto& a = cur[(i + n0 - 1) % n0];
            const auto& b = cur[i];
            const auto& c = cur[(i + 1) % n0];
            if (std::abs(crossD(a, b, c)) <= 1.0 && dotD(a, b, c) >= 0.0) continue;
            clean.push_back(b);
        }
        if (clean.size() >= 3) cur.swap(clean);
    }
    IRect baseBox = computeBbox(cur);
    double maxAllowAdd = std::max(1e5, static_cast<double>(baseBox.width()) * baseBox.height() * 0.08);

    while (static_cast<int>(cur.size()) > maxVerts) {
        size_t n = cur.size(), bestIdx = 0;
        int bestKind = 0;
        Clipper2Lib::Point64 bestP;
        double bestAdded = std::numeric_limits<double>::infinity();

        for (size_t i = 0; i < n; ++i) {
            size_t prevIdx = (i + n - 1) % n, nextIdx = (i + 1) % n;
            const auto &a = cur[prevIdx], &b = cur[i], &c = cur[nextIdx];
            double cr = crossD(a, b, c);
            if (cr <= 0.5) {
                double added = std::max(0.0, -cr * 0.5);
                if (added >= bestAdded) continue;
                int64_t tMinX = std::min({a.x, b.x, c.x}), tMaxX = std::max({a.x, b.x, c.x});
                int64_t tMinY = std::min({a.y, b.y, c.y}), tMaxY = std::max({a.y, b.y, c.y});
                bool ok = true;
                for (size_t k = 0; k < n && ok; ++k) {
                    size_t kn = (k + 1) % n;
                    if (k == prevIdx || k == i || kn == prevIdx || kn == nextIdx) continue;
                    if (std::max(cur[k].x, cur[kn].x) < tMinX || std::min(cur[k].x, cur[kn].x) > tMaxX ||
                        std::max(cur[k].y, cur[kn].y) < tMinY || std::min(cur[k].y, cur[kn].y) > tMaxY) continue;
                    if (segmentsIntersectOrTouch(a, c, cur[k], cur[kn])) ok = false;
                }
                for (size_t v = 0; v < n && ok; ++v) {
                    if (v == prevIdx || v == i || v == nextIdx) continue;
                    if (cur[v].x < tMinX || cur[v].x > tMaxX || cur[v].y < tMinY || cur[v].y > tMaxY) continue;
                    if (pointInTriangle(cur[v], a, b, c)) ok = false;
                }
                if (ok) { bestAdded = added; bestKind = 1; bestIdx = i; }
            } else {
                const auto& d = cur[(i + 2) % n];
                if (crossD(b, c, d) <= 0.5) continue;
                Clipper2Lib::Point64 pInt;
                if (!rayRayIntersect(a, b, d, c, pInt)) continue;
                double added = crossD(b, c, pInt) * 0.5;
                if (added <= 0.0 || added > maxAllowAdd || added >= bestAdded) continue;
                int64_t tMinX = std::min({b.x, c.x, pInt.x}), tMaxX = std::max({b.x, c.x, pInt.x});
                int64_t tMinY = std::min({b.y, c.y, pInt.y}), tMaxY = std::max({b.y, c.y, pInt.y});
                bool ok = true;
                for (size_t k = 0; k < n && ok; ++k) {
                    size_t kn = (k + 1) % n;
                    if (k == prevIdx || k == i || k == nextIdx) continue;
                    if (std::max(cur[k].x, cur[kn].x) < tMinX || std::min(cur[k].x, cur[kn].x) > tMaxX ||
                        std::max(cur[k].y, cur[kn].y) < tMinY || std::min(cur[k].y, cur[kn].y) > tMaxY) continue;
                    if (segmentsIntersectOrTouch(b, pInt, cur[k], cur[kn]) ||
                        segmentsIntersectOrTouch(c, pInt, cur[k], cur[kn])) ok = false;
                }
                for (size_t v = 0; v < n && ok; ++v) {
                    if (v == i || v == nextIdx) continue;
                    if (cur[v].x < tMinX || cur[v].x > tMaxX || cur[v].y < tMinY || cur[v].y > tMaxY) continue;
                    if (pointInTriangle(cur[v], b, c, pInt)) ok = false;
                }
                if (ok) { bestAdded = added; bestKind = 2; bestIdx = i; bestP = pInt; }
            }
        }
        if (bestKind == 1) cur.erase(cur.begin() + static_cast<ptrdiff_t>(bestIdx));
        else if (bestKind == 2) {
            size_t nextIdx = (bestIdx + 1) % n;
            cur[bestIdx] = bestP;
            cur.erase(cur.begin() + static_cast<ptrdiff_t>(nextIdx));
        } else break;
    }

    if (static_cast<int>(cur.size()) > maxVerts) {
        cur = convexHullCCW(cur);
        while (static_cast<int>(cur.size()) > maxVerts) {
            size_t n = cur.size(), bestI = 0;
            Clipper2Lib::Point64 bestP;
            double bestA = std::numeric_limits<double>::infinity();
            for (size_t i = 0; i < n; ++i) {
                Clipper2Lib::Point64 pInt;
                if (rayRayIntersect(cur[(i + n - 1) % n], cur[i], cur[(i + 2) % n], cur[(i + 1) % n], pInt)) {
                    double a = crossD(cur[i], cur[(i + 1) % n], pInt) * 0.5;
                    if (a > 0.0 && a < bestA) { bestA = a; bestI = i; bestP = pInt; }
                }
            }
            if (!std::isfinite(bestA)) break;
            cur[bestI] = bestP;
            cur.erase(cur.begin() + static_cast<ptrdiff_t>((bestI + 1) % n));
        }
    }

    if (!containsExactPoly(cur, exactCCW)) {
        auto inf = Clipper2Lib::InflatePaths({cur}, 4.0, Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
        if (!inf.empty() && static_cast<int>(inf[0].size()) <= maxVerts && containsExactPoly(inf[0], exactCCW)) cur = inf[0];
        else cur = convexHullCCW(exactCCW);
    }
    ensurePositiveWinding(cur);
    return cur;
}

Clipper2Lib::Path64 inflateConservative(const Clipper2Lib::Path64& ccw, double deltaUnits, int maxVerts) {
    if (deltaUnits <= 0.0 || ccw.size() < 3) return ccw;
    auto res = Clipper2Lib::InflatePaths({ccw}, deltaUnits * 1.005 + 0.5,
        Clipper2Lib::JoinType::Round, Clipper2Lib::EndType::Polygon, 2.0, 2.5);
    if (res.empty()) return ccw;
    auto bestIt = std::max_element(res.begin(), res.end(), [](const auto& a, const auto& b) {
        return std::abs(Clipper2Lib::Area(a)) < std::abs(Clipper2Lib::Area(b));
    });
    auto out = *bestIt;
    ensurePositiveWinding(out);
    return static_cast<int>(out.size()) > maxVerts ? buildConservativeProxy(out, maxVerts, nullptr) : out;
}

Clipper2Lib::Paths64 shrinkPolygon(const Clipper2Lib::Path64& ccw, double deltaUnits) {
    if (deltaUnits <= 0.0) return {ccw};
    auto res = Clipper2Lib::InflatePaths({ccw}, -deltaUnits,
        Clipper2Lib::JoinType::Miter, Clipper2Lib::EndType::Polygon, 2.0);
    Clipper2Lib::Paths64 valid;
    for (auto& p : res) {
        if (p.size() >= 3 && std::abs(Clipper2Lib::Area(p)) > 100.0) {
            ensurePositiveWinding(p);
            valid.push_back(std::move(p));
        }
    }
    return valid;
}

void initContextMaterialAndExclusions(PreparedContext& ctx, const IrregularRequest& req) {
    if (!req.materialOuter.empty()) {
        bool san = false;
        ctx.matOuter = sanitizePolygon(req.materialOuter, &san);
        if (san) ctx.sanitizedCount++;
    } else if (req.materialWidth > 0 && req.materialHeight > 0) {
        ctx.matOuter = rectPath64(0, 0, toI64(req.materialWidth), toI64(req.materialHeight));
    }

    IRect mbox = computeBbox(ctx.matOuter);
    ctx.matW64 = req.materialWidth > 0 ? toI64(req.materialWidth) : mbox.width();
    ctx.matH64 = req.materialHeight > 0 ? toI64(req.materialHeight) : mbox.height();
    ctx.matWMm = toMm(ctx.matW64);
    ctx.matHMm = toMm(ctx.matH64);

    ctx.trimLeftMm = std::max(0.0, req.trimLeft);
    ctx.trimRightMm = std::max(0.0, req.trimRight);
    ctx.trimTopMm = std::max(0.0, req.trimTop);
    ctx.trimBottomMm = std::max(0.0, req.trimBottom);
    ctx.trimLeft64 = static_cast<int64_t>(std::ceil(ctx.trimLeftMm * SCALE - 1e-6));
    ctx.trimRightX64 = static_cast<int64_t>(std::floor(std::max(0.0, ctx.matWMm - ctx.trimRightMm) * SCALE + 1e-6));
    ctx.minY64 = static_cast<int64_t>(std::ceil(ctx.trimTopMm * SCALE - 1e-6));
    ctx.maxY64 = static_cast<int64_t>(std::floor(std::max(0.0, ctx.matHMm - ctx.trimBottomMm) * SCALE + 1e-6));

    for (const auto& hr : req.materialHoles) {
        auto cleanH = sanitizePolygon(hr, nullptr);
        if (cleanH.size() >= 3) ctx.matHoles.push_back(std::move(cleanH));
    }

    ctx.isRectMaterial = (req.materialOuter.empty() && ctx.matHoles.empty()) ||
        (ctx.matOuter.size() == 4 && ctx.matHoles.empty() && mbox.minX == 0 && mbox.minY == 0 &&
         std::abs(polygonAreaMm2(ctx.matOuter) - ctx.matWMm * ctx.matHMm) < 1e-2);

    ctx.matAreaMm2 = polygonAreaMm2(ctx.matOuter);
    for (const auto& h : ctx.matHoles) ctx.matAreaMm2 -= polygonAreaMm2(h);
    ctx.matAreaMm2 = std::max(0.0, ctx.matAreaMm2);

    if (!ctx.isRectMaterial && !ctx.matOuter.empty()) {
        ctx.matHull = convexHullCCW(ctx.matOuter);
        ctx.matConcavities = Clipper2Lib::Difference({ctx.matHull}, {ctx.matOuter}, Clipper2Lib::FillRule::NonZero);
        for (auto& c : ctx.matConcavities) ensurePositiveWinding(c);
    }

    for (const auto& ex : req.exclusions) {
        auto cleanEx = sanitizePolygon(ex.outer, nullptr);
        if (cleanEx.size() < 3) continue;
        PreparedExclusion pe{ex.id, std::move(cleanEx), {}, {}};
        pe.bbox = computeBbox(pe.poly);
        pe.convex = decomposeConvexCCW(pe.poly);
        ctx.exclusions.push_back(std::move(pe));
    }
}

bool hasFractionalQuantError(const std::vector<Point2D>& pts) {
    for (const auto& pt : pts) {
        double sx = pt.x * SCALE;
        double sy = pt.y * SCALE;
        if (std::abs(sx - std::llround(sx)) > 1e-4 || std::abs(sy - std::llround(sy)) > 1e-4) {
            return true;
        }
    }
    return false;
}

PreparedContext buildPreparedContext(const IrregularRequest& req) {
    PreparedContext ctx;
    ctx.req = req;
    ctx.isStripMode = (req.mode == "STRIP_COMPACT");
    ctx.startTime = std::chrono::steady_clock::now();
    ctx.deadline = ctx.startTime + std::chrono::milliseconds(std::max<int64_t>(200, req.timeLimitMs));

    ctx.effectiveGapMm = std::max(std::max(0.0, req.pieceGap), std::max(0.0, req.kerf));
    if (ctx.effectiveGapMm > 1e-6) {
        ctx.gapHalfPad64 = toI64(ctx.effectiveGapMm * 0.5 + 0.02);
        ctx.gapFullPad64 = toI64(ctx.effectiveGapMm + 0.04);
    }

    initContextMaterialAndExclusions(ctx, req);

    std::unordered_map<std::string, int> orientGroupMap;
    std::unordered_map<std::string, int> kitGroupMap;

    for (const auto& src : req.itemTypes) {
        if (src.qty <= 0 || src.orientations.empty()) continue;
        PreparedItemType pit;
        pit.typeIdx = static_cast<int>(ctx.itemTypes.size());
        pit.typeId = src.typeId;
        pit.qty = src.qty;
        pit.netArea = src.netArea;
        pit.minXMm = std::max(ctx.trimLeftMm, src.minX);
        double upperXMm = std::max(0.0, ctx.matWMm - ctx.trimRightMm);
        pit.maxXMm = src.maxX > src.minX ? std::min(upperXMm, src.maxX) : upperXMm;
        pit.minX64 = static_cast<int64_t>(std::ceil(pit.minXMm * SCALE - 1e-6));
        pit.maxX64 = static_cast<int64_t>(std::floor(pit.maxXMm * SCALE + 1e-6));
        pit.useExplicitHardDefects = src.useExplicitHardDefects;
        pit.isHardDefect.assign(ctx.exclusions.size(), src.useExplicitHardDefects ? 0 : 1);
        if (src.useExplicitHardDefects) {
            for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) {
                if (std::find(src.hardDefectIds.begin(), src.hardDefectIds.end(),
                              ctx.exclusions[ei].id) != src.hardDefectIds.end()) pit.isHardDefect[ei] = 1;
            }
        }
        pit.patternMatchX = src.patternMatchX && src.patternPeriodX > 0;
        pit.patternMatchY = src.patternMatchY && src.patternPeriodY > 0;
        pit.patternPeriodX = src.patternPeriodX; pit.patternPeriodY = src.patternPeriodY;
        pit.patternPhaseX = src.patternPhaseX;   pit.patternPhaseY = src.patternPhaseY;
        pit.patternTolerance = std::max(0.0, src.patternTolerance);
        if (!src.orientationGroupId.empty()) {
            auto [git, ins] = orientGroupMap.emplace(src.orientationGroupId, ctx.numOrientGroups);
            if (ins) ++ctx.numOrientGroups;
            pit.orientGroupIdx = git->second;
        }
        if (!src.kitGroupId.empty()) {
            auto [kit, ins] = kitGroupMap.emplace(src.kitGroupId, ctx.numKitGroups);
            if (ins) {
                ++ctx.numKitGroups;
                ctx.kitGroups.emplace_back();
            }
            pit.kitGroupIdx = kit->second;
            pit.kitRatio = std::max(1, src.kitRatio);
        }

        bool typeSanitized = false;
        for (const auto& so : src.orientations) {
            bool san = false;
            auto exact = sanitizePolygon(so.outer, &san);
            if (exact.size() < 3) continue;
            if (san) typeSanitized = true;

            PreparedOri po;
            po.oriIdx = static_cast<int>(pit.orientations.size());
            po.angleDeg = so.angleDeg;
            po.exactOuter = std::move(exact);
            po.exactBbox = computeBbox(po.exactOuter);
            po.width64 = po.exactBbox.width();
            po.height64 = po.exactBbox.height();
            po.widthMm = so.width > 0 ? so.width : toMm(po.width64);
            po.heightMm = so.height > 0 ? so.height : toMm(po.height64);
            po.anchorX = so.anchorX; po.anchorY = so.anchorY;

            double holeArea = 0.0;
            for (const auto& h : so.holes) {
                auto ch = sanitizePolygon(h, nullptr);
                if (ch.size() < 3) continue;
                holeArea += polygonAreaMm2(ch);
                if (ctx.gapHalfPad64 > 0) {
                    for (auto& sh : shrinkPolygon(ch, static_cast<double>(ctx.gapHalfPad64)))
                        po.collHoles.push_back(std::move(sh));
                } else {
                    po.collHoles.push_back(ch);
                }
                po.exactHoles.push_back(std::move(ch));
            }
            po.exactAreaMm2 = std::max(0.0, polygonAreaMm2(po.exactOuter) - holeArea);

            int proxyCap = (po.exactOuter.size() > 160) ? 28 : ((po.exactOuter.size() > 96) ? 36 : 48);
            bool proxySimp = false;
            po.proxyOuter = buildConservativeProxy(po.exactOuter, proxyCap, &proxySimp);
            if (proxySimp) typeSanitized = true;

            // Non-90° rotated or fractional-coordinate polygons suffer up to +-0.005 mm rounding at SCALE=100;
            // inflate collOuter by 0.02 mm (2 units) so touching slanted edges never overlap in Java double Area.
            bool needsQuantPad = (normAngleDeg(so.angleDeg) % 90 != 0) || hasFractionalQuantError(so.outer);
            po.quantPadded = needsQuantPad;
            if (ctx.gapHalfPad64 > 0) {
                po.collOuter = inflateConservative(po.proxyOuter, static_cast<double>(ctx.gapHalfPad64), proxyCap);
            } else if (needsQuantPad) {
                po.collOuter = inflateConservative(po.proxyOuter, 2.0, proxyCap);
            } else {
                po.collOuter = po.proxyOuter;
            }
            po.collBbox = computeBbox(po.collOuter);
            po.proxyConvex = decomposeConvexCCW(po.proxyOuter);
            po.collConvex = (ctx.gapHalfPad64 > 0 || needsQuantPad) ? decomposeConvexCCW(po.collOuter) : po.proxyConvex;
            po.collAreaMm2 = polygonAreaMm2(po.collOuter);
            po.cdeProxy = buildCdeShapeProxy(po);
            pit.orientations.push_back(std::move(po));
        }
        if (typeSanitized) ctx.sanitizedCount += pit.qty;
        if (!pit.orientations.empty()) {
            pit.netArea = pit.netArea > 0 ? pit.netArea : pit.orientations[0].exactAreaMm2;
            ctx.totalRequested += pit.qty;
            ctx.totalRequestedAreaMm2 += pit.netArea * pit.qty;
            if (pit.kitGroupIdx >= 0) {
                auto& kg = ctx.kitGroups[pit.kitGroupIdx];
                kg.itemIndices.push_back(pit.typeIdx);
                kg.unitKitAreaMm2 += pit.netArea * static_cast<double>(pit.kitRatio);
            }
            ctx.itemTypes.push_back(std::move(pit));
        }
    }
    int totalOris = 0;
    for (const auto& it : ctx.itemTypes) totalOris += static_cast<int>(it.orientations.size());
    ctx.denseAngleMode = (totalOris > 96) ||
        (!ctx.itemTypes.empty() && totalOris > static_cast<int>(ctx.itemTypes.size()) * 8);
    return ctx;
}

PreparedContext buildBinPreparedContextFromMaster(const PreparedContext& masterCtx,
                                                  const IrregularRequest& req) {
    PreparedContext ctx;
    ctx.req = req;
    ctx.isStripMode = (req.mode == "STRIP_COMPACT");
    ctx.startTime = std::chrono::steady_clock::now();
    ctx.deadline = ctx.startTime + std::chrono::milliseconds(std::max<int64_t>(200, req.timeLimitMs));
    ctx.effectiveGapMm = masterCtx.effectiveGapMm;
    ctx.gapHalfPad64 = masterCtx.gapHalfPad64;
    ctx.gapFullPad64 = masterCtx.gapFullPad64;

    initContextMaterialAndExclusions(ctx, req);

    ctx.numOrientGroups = masterCtx.numOrientGroups;
    ctx.numKitGroups = masterCtx.numKitGroups;
    ctx.kitGroups = masterCtx.kitGroups;
    ctx.itemTypes = masterCtx.itemTypes;
    ctx.sanitizedCount += masterCtx.sanitizedCount;
    ctx.denseAngleMode = masterCtx.denseAngleMode;

    std::unordered_map<int, const IrregularItemType*> reqMap;
    reqMap.reserve(req.itemTypes.size());
    for (const auto& src : req.itemTypes) {
        if (src.qty > 0) reqMap[src.typeId] = &src;
    }

    const double upperXMm = std::max(0.0, ctx.matWMm - ctx.trimRightMm);
    for (auto& pit : ctx.itemTypes) {
        pit.qty = 0;
        pit.isHardDefect.assign(ctx.exclusions.size(), 1);
        auto it = reqMap.find(pit.typeId);
        if (it == reqMap.end()) continue;
        const IrregularItemType& src = *it->second;
        pit.minXMm = std::max(ctx.trimLeftMm, src.minX);
        pit.maxXMm = src.maxX > src.minX ? std::min(upperXMm, src.maxX) : upperXMm;
        pit.minX64 = static_cast<int64_t>(std::ceil(pit.minXMm * SCALE - 1e-6));
        pit.maxX64 = static_cast<int64_t>(std::floor(pit.maxXMm * SCALE + 1e-6));
        if (pit.minX64 >= pit.maxX64) continue;
        pit.qty = src.qty;
        pit.useExplicitHardDefects = src.useExplicitHardDefects;
        pit.isHardDefect.assign(ctx.exclusions.size(), src.useExplicitHardDefects ? 0 : 1);
        if (src.useExplicitHardDefects) {
            for (size_t ei = 0; ei < ctx.exclusions.size(); ++ei) {
                if (std::find(src.hardDefectIds.begin(), src.hardDefectIds.end(),
                              ctx.exclusions[ei].id) != src.hardDefectIds.end()) {
                    pit.isHardDefect[ei] = 1;
                }
            }
        }
        ctx.totalRequested += pit.qty;
        ctx.totalRequestedAreaMm2 += pit.netArea * pit.qty;
    }
    return ctx;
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

double overlapAreaExactMm2(const Clipper2Lib::Paths64& a, const Clipper2Lib::Paths64& b) {
    constexpr int64_t SUB = 100;
    auto up = [](const Clipper2Lib::Paths64& ps) {
        Clipper2Lib::Paths64 out;
        out.reserve(ps.size());
        for (const auto& ring : ps) {
            Clipper2Lib::Path64 r;
            r.reserve(ring.size());
            for (const auto& pt : ring) r.emplace_back(pt.x * SUB, pt.y * SUB);
            out.push_back(std::move(r));
        }
        return out;
    };
    auto inter = Clipper2Lib::Intersect(up(a), up(b), Clipper2Lib::FillRule::NonZero);
    double sum = 0.0;
    for (const auto& p : inter) sum += std::abs(Clipper2Lib::Area(p));
    constexpr double DIV = (SCALE * SUB) * (SCALE * SUB);
    return sum / DIV;
}

bool isInsideMaterialExact(const PreparedContext& ctx, const PreparedOri& ori, int64_t x64, int64_t y64) {
    if (ctx.isRectMaterial) {
        return x64 + ori.exactBbox.minX >= 0 && x64 + ori.exactBbox.maxX <= ctx.matW64
            && y64 + ori.exactBbox.minY >= 0 && y64 + ori.exactBbox.maxY <= ctx.matH64;
    }
    auto world = Clipper2Lib::TranslatePath(ori.exactOuter, x64, y64);
    if (!containsExactPoly(ctx.matOuter, world)) return false;
    return ctx.matHoles.empty() || overlapAreaExactMm2({world}, ctx.matHoles) <= 0.0;
}

bool violatesMinGapExact(const PreparedOri& oriA, int64_t ax, int64_t ay,
                         const PreparedOri& oriB, int64_t bx, int64_t by, double minGapMm) {
    if (minGapMm <= 1e-6) return false;
    if (ringViolatesGap(oriA.exactOuter, ax, ay, oriB.exactOuter, bx, by, minGapMm)) return true;
    for (const auto& ha : oriA.exactHoles)
        if (ringViolatesGap(ha, ax, ay, oriB.exactOuter, bx, by, minGapMm)) return true;
    for (const auto& hb : oriB.exactHoles)
        if (ringViolatesGap(oriA.exactOuter, ax, ay, hb, bx, by, minGapMm)) return true;
    return false;
}

} // namespace cutkernel::irregular
