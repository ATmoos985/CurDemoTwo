#include "cutkernel/irregular_internal.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <thread>
#include <vector>

namespace cutkernel::irregular {

namespace {

Clipper2Lib::Paths64 negatePaths(const Clipper2Lib::Paths64& src) {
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

} // namespace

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

} // namespace cutkernel::irregular
