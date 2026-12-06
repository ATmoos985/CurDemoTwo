#pragma once

#include "cutkernel/irregular_protocol.hpp"
#include "cutkernel/cde_proxy.hpp"
#include "cutkernel/solve_progress.hpp"
#include "cutkernel/spatial_index.hpp"
#include "clipper2/clipper.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <memory>
#include <mutex>
#include <random>
#include <shared_mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace cutkernel::irregular {

inline int resolveWorkerThreads(int requested) {
    if (requested > 0) return requested;
    int hw = static_cast<int>(std::thread::hardware_concurrency());
    return std::min(std::max(1, hw), 6);
}

inline constexpr double SCALE = 100.0; // 0.01 mm integer precision
inline constexpr int64_t SCALE_I64 = 100;

inline int64_t toI64(double mm) {
    if (!std::isfinite(mm)) return 0;
    double scaled = mm * SCALE;
    if (!std::isfinite(scaled) || std::abs(scaled) >= 4.0e18) {
        return scaled >= 0.0 ? std::numeric_limits<int64_t>::max() / 2
                             : std::numeric_limits<int64_t>::min() / 2;
    }
    return static_cast<int64_t>(std::llround(scaled));
}
inline double toMm(int64_t units) { return static_cast<double>(units) / SCALE; }

inline double crossD(const Clipper2Lib::Point64& a, const Clipper2Lib::Point64& b, const Clipper2Lib::Point64& c) {
    return static_cast<double>(b.x - a.x) * static_cast<double>(c.y - a.y)
         - static_cast<double>(b.y - a.y) * static_cast<double>(c.x - a.x);
}

inline double dotD(const Clipper2Lib::Point64& a, const Clipper2Lib::Point64& b, const Clipper2Lib::Point64& c) {
    return static_cast<double>(b.x - a.x) * static_cast<double>(c.x - b.x)
         + static_cast<double>(b.y - a.y) * static_cast<double>(c.y - b.y);
}

inline int sgnD(double v) { return (v > 0.5) ? 1 : ((v < -0.5) ? -1 : 0); }

inline Clipper2Lib::Path64 rectPath64(int64_t x0, int64_t y0, int64_t x1, int64_t y1) {
    return {
        Clipper2Lib::Point64(x0, y0), Clipper2Lib::Point64(x1, y0),
        Clipper2Lib::Point64(x1, y1), Clipper2Lib::Point64(x0, y1)
    };
}

inline IRect computeBbox(const Clipper2Lib::Path64& path) {
    IRect r;
    if (path.empty()) return r;
    r.minX = r.maxX = path[0].x;
    r.minY = r.maxY = path[0].y;
    for (size_t i = 1; i < path.size(); ++i) {
        r.minX = std::min(r.minX, path[i].x);
        r.minY = std::min(r.minY, path[i].y);
        r.maxX = std::max(r.maxX, path[i].x);
        r.maxY = std::max(r.maxY, path[i].y);
    }
    return r;
}

inline double signedArea2D(const Clipper2Lib::Path64& path) {
    if (path.size() < 3) return 0.0;
    double sum = 0.0;
    size_t n = path.size();
    for (size_t i = 0; i < n; ++i) {
        size_t j = (i + 1) % n;
        sum += static_cast<double>(path[i].x) * static_cast<double>(path[j].y)
             - static_cast<double>(path[j].x) * static_cast<double>(path[i].y);
    }
    return sum;
}

inline double polygonAreaMm2(const Clipper2Lib::Path64& path) {
    return std::abs(signedArea2D(path)) / (2.0 * SCALE * SCALE);
}

inline void ensurePositiveWinding(Clipper2Lib::Path64& path) {
    if (signedArea2D(path) < 0.0) std::reverse(path.begin(), path.end());
}

struct SatAxis {
    double nx = 0.0, ny = 0.0;
    double minProj = 0.0, maxProj = 0.0;
};

struct ConvexPoly {
    Clipper2Lib::Path64 pts;
    IRect bbox;
    double cx = 0.0, cy = 0.0;
    std::vector<SatAxis> axes;
};

struct PreparedOri {
    int oriIdx = 0;
    int angleDeg = 0;
    double widthMm = 0.0, heightMm = 0.0;
    int64_t width64 = 0, height64 = 0;
    double anchorX = 0.0, anchorY = 0.0;

    Clipper2Lib::Path64 exactOuter;
    Clipper2Lib::Paths64 exactHoles;
    Clipper2Lib::Path64 proxyOuter;
    Clipper2Lib::Path64 collOuter;
    Clipper2Lib::Paths64 collHoles;

    IRect exactBbox, collBbox, proxyBbox;
    std::vector<ConvexPoly> collConvex;
    std::vector<ConvexPoly> proxyConvex;
    CdeShapeProxy cdeProxy;
    double exactAreaMm2 = 0.0, collAreaMm2 = 0.0;
    bool quantPadded = false;
};

struct PreparedItemType {
    int typeIdx = 0, typeId = 0, qty = 0;
    double netArea = 0.0;
    double minXMm = 0.0, maxXMm = 0.0;
    int64_t minX64 = 0, maxX64 = 0;
    bool useExplicitHardDefects = false;
    std::vector<uint8_t> isHardDefect;
    bool patternMatchX = false, patternMatchY = false;
    double patternPeriodX = 0.0, patternPeriodY = 0.0;
    double patternPhaseX = 0.0, patternPhaseY = 0.0;
    double patternTolerance = 1.0;
    int orientGroupIdx = -1;
    int kitGroupIdx = -1;
    int kitRatio = 1;
    std::vector<PreparedOri> orientations;
};

struct PreparedExclusion {
    int id = 0;
    Clipper2Lib::Path64 poly;
    IRect bbox;
    std::vector<ConvexPoly> convex;
};

struct PreparedObstacle {
    Clipper2Lib::Path64 poly;
    IRect bbox;
    std::vector<ConvexPoly> convex;
};

struct IrregularKitGroup {
    std::vector<int> itemIndices;
    double unitKitAreaMm2 = 0.0;
};

struct PreparedContext {
    IrregularRequest req;
    bool isStripMode = false, isRectMaterial = true;
    double matWMm = 0.0, matHMm = 0.0;
    int64_t matW64 = 0, matH64 = 0;
    double trimLeftMm = 0.0, trimRightMm = 0.0, trimTopMm = 0.0, trimBottomMm = 0.0;
    int64_t trimLeft64 = 0, trimRightX64 = 0, minY64 = 0, maxY64 = 0;
    int numOrientGroups = 0;
    int numKitGroups = 0;
    std::vector<IrregularKitGroup> kitGroups;
    Clipper2Lib::Path64 matOuter, matHull;
    Clipper2Lib::Paths64 matHoles, matConcavities;
    std::vector<PreparedObstacle> matHoleObs, matConcavityObs;
    double matAreaMm2 = 0.0;
    double effectiveGapMm = 0.0;
    int64_t gapHalfPad64 = 0, gapFullPad64 = 0;
    std::vector<PreparedExclusion> exclusions;
    std::vector<PreparedItemType> itemTypes;
    int totalRequested = 0, sanitizedCount = 0;
    double totalRequestedAreaMm2 = 0.0;
    bool denseAngleMode = false;
    std::chrono::steady_clock::time_point startTime, deadline;
    std::shared_ptr<SolveProgressMonitor> progress;

    bool shouldStop() const {
        return progress ? progress->shouldStop() : (std::chrono::steady_clock::now() >= deadline);
    }
    bool shouldStopAt(std::chrono::steady_clock::time_point phaseDeadline) const {
        return progress ? progress->shouldStopAt(phaseDeadline) : (std::chrono::steady_clock::now() >= phaseDeadline);
    }
};

struct PlacementState {
    int instId = 0, typeIdx = 0, oriIdx = 0;
    int64_t x64 = 0, y64 = 0;
    IRect collBbox, exactBbox;
};

struct SolutionState {
    std::vector<PlacementState> placements;
    int placedCount = 0;
    double placedAreaMm2 = 0.0;
    int64_t usedLength64 = 0;
    double softPenalty = 0.0;
    bool complete = false;
};

inline void updatePlacementBox(const PreparedContext& ctx, PlacementState& p) {
    const auto& ori = ctx.itemTypes[p.typeIdx].orientations[p.oriIdx];
    p.collBbox = {ori.collBbox.minX + p.x64, ori.collBbox.minY + p.y64,
                  ori.collBbox.maxX + p.x64, ori.collBbox.maxY + p.y64};
    p.exactBbox = {ori.exactBbox.minX + p.x64, ori.exactBbox.minY + p.y64,
                   ori.exactBbox.maxX + p.x64, ori.exactBbox.maxY + p.y64};
}

// geometry_ops.cpp
Clipper2Lib::Path64 sanitizePolygon(const std::vector<Point2D>& pts, bool* wasSanitized);
Clipper2Lib::Path64 buildConservativeProxy(const Clipper2Lib::Path64& exactCCW, int maxVerts, bool* simplified);
Clipper2Lib::Path64 inflateConservative(const Clipper2Lib::Path64& ccw, double deltaUnits, int maxVerts);
Clipper2Lib::Paths64 shrinkPolygon(const Clipper2Lib::Path64& ccw, double deltaUnits);
Clipper2Lib::Path64 convexHullCCW(const Clipper2Lib::Path64& pts);
PreparedContext buildPreparedContext(const IrregularRequest& req);
PreparedContext buildBinPreparedContextFromMaster(const PreparedContext& masterCtx,
                                                  const IrregularRequest& req);

double axisPatternErrorMm(double coordMm, double anchorMm, double phaseMm, double periodMm);
double snapAxisNearestMm(double rawMm, double anchorMm, double phaseMm, double periodMm,
                         double tolMm, double minBoundMm, double maxBoundMm);
bool isPlacementDomainFeasible(const PreparedContext& ctx, const PreparedItemType& item,
                               const PreparedOri& ori, int64_t x64, int64_t y64);
double overlapAreaExactMm2(const Clipper2Lib::Paths64& a, const Clipper2Lib::Paths64& b);
bool isInsideMaterialExact(const PreparedContext& ctx, const PreparedOri& ori, int64_t x64, int64_t y64);
bool violatesMinGapExact(const PreparedOri& oriA, int64_t ax, int64_t ay,
                         const PreparedOri& oriB, int64_t bx, int64_t by, double minGapMm);
bool validateSolutionExact(const PreparedContext& ctx, const std::vector<PlacementState>& placements,
                           std::string* errOut = nullptr);

// nfp_engine.cpp
ConvexPoly makeConvexPoly(Clipper2Lib::Path64 pts);
std::vector<ConvexPoly> decomposeConvexCCW(const Clipper2Lib::Path64& ccwPoly);
Clipper2Lib::Path64 minkowskiSumConvexCCW(const Clipper2Lib::Path64& p, const Clipper2Lib::Path64& q);
Clipper2Lib::Paths64 computeOuterNfpPaths(const Clipper2Lib::Path64& polyA,
                                          const std::vector<ConvexPoly>& convA,
                                          const Clipper2Lib::Path64& polyB,
                                          const std::vector<ConvexPoly>& convB);
Clipper2Lib::Paths64 computeConvexIfp(const Clipper2Lib::Path64& convexContainer,
                                      const Clipper2Lib::Path64& polyB, const IRect& bboxB);
Clipper2Lib::Paths64 computeHoleIfpPaths(const Clipper2Lib::Path64& holeCCW,
                                         const Clipper2Lib::Path64& partOuter,
                                         const std::vector<ConvexPoly>& partConvex,
                                         const IRect& partBbox);
double satConvexOverlapScore(const ConvexPoly& a, int64_t ax, int64_t ay,
                             const ConvexPoly& b, int64_t bx, int64_t by,
                             int64_t* outPushX = nullptr, int64_t* outPushY = nullptr);
double pairCollisionPenalty(const PreparedContext& ctx,
                            const PreparedOri& oriA, int64_t ax, int64_t ay,
                            const PreparedOri& oriB, int64_t bx, int64_t by,
                            int64_t* outPushX = nullptr, int64_t* outPushY = nullptr);
double obstacleCollisionPenalty(const PreparedContext& ctx, const PreparedItemType& item,
                                const PreparedOri& ori, int64_t x64, int64_t y64,
                                double* outSoftPenalty = nullptr);

struct NfpEntry {
    Clipper2Lib::Paths64 paths;
    std::vector<IRect> ringBboxes;
    IRect totalBbox;
};

template <typename V>
struct ShardedCache {
    static constexpr size_t NUM_SHARDS = 32;
    struct Shard {
        mutable std::shared_mutex mtx;
        std::unordered_map<uint64_t, std::unique_ptr<V>> map;
    };
    mutable std::array<Shard, NUM_SHARDS> shards;

    static size_t shardIndex(uint64_t key) {
        uint64_t mixed = key ^ (key >> 16) ^ (key >> 32) ^ (key >> 48);
        return static_cast<size_t>(mixed) & (NUM_SHARDS - 1);
    }

    const V* findPtr(uint64_t key) const {
        const Shard& s = shards[shardIndex(key)];
        std::shared_lock<std::shared_mutex> lk(s.mtx);
        auto it = s.map.find(key);
        return (it != s.map.end()) ? it->second.get() : nullptr;
    }

    const V& insertOrGet(uint64_t key, V&& val) const {
        Shard& s = shards[shardIndex(key)];
        std::unique_lock<std::shared_mutex> lk(s.mtx);
        auto it = s.map.find(key);
        if (it != s.map.end()) return *it->second;
        auto ptr = std::make_unique<V>(std::move(val));
        const V& ref = *ptr;
        s.map.emplace(key, std::move(ptr));
        return ref;
    }

    void clear() {
        for (auto& s : shards) {
            std::unique_lock<std::shared_mutex> lk(s.mtx);
            s.map.clear();
        }
    }
};

class NfpCache {
public:
    explicit NfpCache(const PreparedContext& ctx, const NfpCache* sharedPairSrc = nullptr, bool shareStatic = false)
        : ctx_(ctx), sharedPairSrc_(sharedPairSrc), shareStaticIfp_(shareStatic),
          concurrentSafe_(sharedPairSrc != nullptr && sharedPairSrc->isConcurrentSafe()) {}
    void setSharedPairSource(const NfpCache* src, bool shareStatic = false) {
        sharedPairSrc_ = src;
        shareStaticIfp_ = shareStatic;
        concurrentSafe_ = (sharedPairSrc_ != nullptr && sharedPairSrc_->isConcurrentSafe());
    }
    void inheritPairCachesFrom(const NfpCache& src) {
        sharedPairSrc_ = &src;
        shareStaticIfp_ = false;
        concurrentSafe_ = src.isConcurrentSafe();
    }
    void clearStaticIfp() { staticIfpCache_.clear(); }
    void prewarmAll(bool includeSoftStaticIfp, int workers = 1);
    bool isFullyPrewarmed() const { return concurrentSafe_; }
    bool isConcurrentSafe() const { return concurrentSafe_; }
    const NfpEntry& getOuterNfpEntry(int typeA, int rotA, int typeB, int rotB) const;
    const Clipper2Lib::Paths64& getOuterNfp(int typeA, int rotA, int typeB, int rotB) const {
        return getOuterNfpEntry(typeA, rotA, typeB, rotB).paths;
    }
    const Clipper2Lib::Paths64& getStaticIfp(int typeIdx, int rotIdx, bool avoidSoftDefects) const;
    const Clipper2Lib::Paths64& getHoleIfp(int outerType, int outerRot, int holeIdx,
                                           int innerType, int innerRot) const;
private:
    const PreparedContext& ctx_;
    const NfpCache* sharedPairSrc_ = nullptr;
    bool shareStaticIfp_ = false;
    bool concurrentSafe_ = false;
    ShardedCache<NfpEntry> outerCache_;
    ShardedCache<Clipper2Lib::Paths64> staticIfpCache_, holeIfpCache_;
    static NfpEntry buildEntry(Clipper2Lib::Paths64&& ps);
    static uint64_t outerKey(int tA, int rA, int tB, int rB) {
        return (uint64_t(tA) << 48) | (uint64_t(rA) << 32) | (uint64_t(tB) << 16) | uint64_t(rB);
    }
    static uint64_t ifpKey(int t, int r, bool avoidSoft) {
        return (uint64_t(t) << 20) | (uint64_t(r) << 4) | (avoidSoft ? 1ULL : 0ULL);
    }
    static uint64_t holeKey(int ot, int orot, int hidx, int it, int irot) {
        return (uint64_t(ot) << 48) | (uint64_t(orot) << 38) | (uint64_t(hidx) << 26)
             | (uint64_t(it) << 12) | uint64_t(irot);
    }
};

// irregular_solver.cpp (reusable partial NFP constructor for LNS)
enum class PlacementMode {
    COMPACT_GRAVITY, BOTTOM_LEFT, LEFT_BOTTOM, MIN_BBOX, CONTACT_CLUSTER, MAX_CONTACT_LOCAL
};
struct PieceOrderEntry {
    int typeIdx = 0;
    int preferredOri = 0;
};
struct CandPt { int64_t x = 0, y = 0; double baseScore = 0.0, newSpanY = 0.0; };

struct PlacementSpatialIndex {
    int64_t minX = 0, minY = 0, cellW = 1, cellH = 1;
    int gx = 1, gy = 1;
    std::vector<std::vector<size_t>> cells;
    mutable std::vector<uint32_t> mark;
    mutable uint32_t stamp = 1;

    void init(int64_t x0, int64_t y0, int64_t x1, int64_t y1, int cols = 10, int rows = 20);
    void clear();
    void insert(size_t idx, const IRect& box);
    void rebuild(const std::vector<PlacementState>& ps);

    template <typename Fn>
    void query(const IRect& box, Fn&& fn) const {
        if (cells.empty()) return;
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

// laser_primitives.cpp
struct LaserPierceProbe {
    double mxMm = 0.0, myMm = 0.0;
    double nx = 0.0, ny = 0.0;
    double edgeLenMm = 0.0;
};
struct LaserOriInfo {
    double localCxMm = 0.0, localCyMm = 0.0;
    double maxEdgeMm = 0.0;
    int microJointEdges = 0;
    std::vector<LaserPierceProbe> probes;
};
struct LaserModel {
    bool active = false;
    bool leadInActive = false;
    bool thermalActive = false;
    bool microJointActive = false;
    double leadInMm = 0.0;
    double thermalRadiusMm = 0.0;
    double thermalWeight = 0.0;
    double microJointMinEdgeMm = 0.0;
    double smallAreaLimitMm2 = 0.0;
    std::vector<std::vector<LaserOriInfo>> oris;
};
struct LaserEvalStats {
    int leadInValidCount = 0;
    int leadInBlockedCount = 0;
    int thermalHotspotCount = 0;
    int microJointCapableCount = 0;
    double softPenalty = 0.0;
};

LaserModel buildLaserModel(const PreparedContext& ctx);
double scoreLaserCandidate(const PreparedContext& ctx, const LaserModel& lm,
                           const std::vector<PlacementState>& placed,
                           const PlacementSpatialIndex* grid,
                           int typeIdx, int oriIdx, int64_t x64, int64_t y64);
LaserEvalStats evaluateLaserSolution(const PreparedContext& ctx, const LaserModel& lm,
                                     const std::vector<PlacementState>& placements);

IRect computePathsBbox(const Clipper2Lib::Paths64& ps);
double calcContactBonus(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                        const PreparedOri& ori, int64_t x64, int64_t y64);
double calcContactBonus(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                        const PreparedOri& ori, int64_t x64, int64_t y64,
                        const PlacementSpatialIndex* grid);
bool verifySpotExactQuick(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                          const PreparedItemType& item, const PreparedOri& ori,
                          int64_t x64, int64_t y64, bool avoidSoftDefects);
bool verifySpotExactQuick(const PreparedContext& ctx, const std::vector<PlacementState>& placed,
                          const PreparedItemType& item, const PreparedOri& ori,
                          int64_t x64, int64_t y64, bool avoidSoftDefects,
                          const PlacementSpatialIndex* grid);
void buildScoredCandidatesInto(const PreparedContext& ctx, const PreparedItemType& item,
                               const PreparedOri& ori, PlacementMode mode,
                               const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                               int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY,
                               double maxAllowedBase, int64_t minCandY, int64_t* outDroppedMinY,
                               std::vector<CandPt>& outCands);
std::vector<CandPt> buildScoredCandidates(const PreparedContext& ctx, const PreparedItemType& item,
                                          const PreparedOri& ori, PlacementMode mode,
                                          const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                                          int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY,
                                          double maxAllowedBase);
std::vector<CandPt> buildScoredCandidates(const PreparedContext& ctx, const PreparedItemType& item,
                                          const PreparedOri& ori, PlacementMode mode,
                                          const Clipper2Lib::Paths64& feasible, const IRect& fbox,
                                          int64_t curMinX, int64_t curMaxX, int64_t curMinY, int64_t curMaxY,
                                          double maxAllowedBase,
                                          int64_t minCandY, int64_t* outDroppedMinY);
SolutionState constructNfpPartial(const PreparedContext& ctx, NfpCache& nfp,
                                  const std::vector<PlacementState>& basePlaced,
                                  const std::vector<PieceOrderEntry>& order,
                                  PlacementMode mode, bool greedyAngles, bool avoidSoftDefects,
                                  std::chrono::steady_clock::time_point deadline,
                                  uint64_t graspSeed = 0);
SolutionState constructNfpPartial(const PreparedContext& ctx, NfpCache& nfp,
                                  const std::vector<PlacementState>& basePlaced,
                                  const std::vector<PieceOrderEntry>& order,
                                  PlacementMode mode, bool greedyAngles, bool avoidSoftDefects,
                                  std::chrono::steady_clock::time_point deadline,
                                  uint64_t graspSeed,
                                  const LaserModel* laser,
                                  const std::atomic<int64_t>* sharedMaxLen64);
std::vector<PieceOrderEntry> buildStrategyOrder(const PreparedContext& ctx, int strat, std::mt19937_64& rng);
double computeFitness(const PreparedContext& ctx, const SolutionState& sol);
int64_t gaEngineLoop(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::vector<SolutionState>* stripSeedsOut, uint64_t seedVal,
                     int maxGen, bool stopOnComplete, std::chrono::steady_clock::time_point deadline,
                     int workerThreads = 1);
int64_t gaEngineLoop(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::vector<SolutionState>* stripSeedsOut, uint64_t seedVal,
                     int maxGen, bool stopOnComplete, std::chrono::steady_clock::time_point deadline,
                     int workerThreads, const LaserModel* laser);
bool beamSearchNfp(const PreparedContext& ctx, NfpCache& nfp, SolutionState& outBest,
                   std::chrono::steady_clock::time_point deadline);
bool runWindowGaSearch(const PreparedContext& ctx, NfpCache& nfp, SolutionState& ioBest,
                       uint64_t seed, std::chrono::steady_clock::time_point deadline);
bool exactGridBacktrack(const PreparedContext& ctx, SolutionState& outBest,
                        std::chrono::steady_clock::time_point deadline);

// gls_compactor.cpp
int64_t snapCoordI64(const PreparedItemType& item, const PreparedOri& ori,
                     int64_t raw64, bool isX, int64_t minBound, int64_t maxBound);
bool oriDomainBounds(const PreparedContext& ctx, const PreparedItemType& item, const PreparedOri& ori,
                     int64_t maxLen64, int64_t& minX, int64_t& maxX, int64_t& minY, int64_t& maxY);
bool isValidMoveInState(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                        size_t idx, int oriIdx, int64_t nx, int64_t ny,
                        int64_t maxLen64, double maxSoftPen);
bool isValidMoveInStateGrid(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                            const DynamicPlacementGrid& grid, size_t idx, int oriIdx,
                            int64_t nx, int64_t ny, int64_t maxLen64, double maxSoftPen);
bool binarySlideOne(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                    size_t idx, int64_t dxDir, int64_t dyDir, int64_t maxLen64, double baseSoftPen);
bool binarySlideOneGrid(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                        DynamicPlacementGrid& grid, size_t idx, int64_t dxDir, int64_t dyDir,
                        int64_t maxLen64, double baseSoftPen);
bool isTimedOut(const PreparedContext& ctx, int marginMs = 0);
double computeSolutionArea(const PreparedContext& ctx, const std::vector<PlacementState>& ps);
int64_t computeUsedLength64(const PreparedContext& ctx, const std::vector<PlacementState>& ps);
void compactDirectionalCorner(const PreparedContext& ctx, std::vector<PlacementState>& placements,
                              int64_t maxLength64, int64_t dxMain, int64_t dyMain,
                              std::chrono::steady_clock::time_point deadline);
void compactDirectional(const PreparedContext& ctx, std::vector<PlacementState>& placements,
                        int64_t maxLength64, std::chrono::steady_clock::time_point deadline);
bool tryResolveOverlapGls(const PreparedContext& ctx, std::vector<PlacementState>& ioPlacements,
                          int64_t targetLen64, uint64_t seed,
                          std::chrono::steady_clock::time_point deadline,
                          NfpCache* nfpOpt = nullptr);
struct SharedBestStrip {
    std::mutex mtx;
    std::atomic<int64_t> bestLen64{0};
    std::atomic<int64_t> lastImproveEpochMs{0};
    std::atomic<int> completedRefineRounds{0};
    SolutionState sol;
};

inline int64_t nowSteadyMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

inline bool isSheetRefinementStagnated(const PreparedContext& ctx, const SharedBestStrip* sharedBest) {
    if (ctx.isStripMode || !sharedBest) return false;
    if (sharedBest->completedRefineRounds.load(std::memory_order_relaxed) < 1) return false;
    int64_t lastMs = sharedBest->lastImproveEpochMs.load(std::memory_order_relaxed);
    if (lastMs <= 0) return false;
    int64_t windowMs = (ctx.totalRequested <= 20) ? 550 : 950;
    return (nowSteadyMs() - lastMs) >= windowMs;
}

bool glsCompactStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::chrono::steady_clock::time_point deadline,
                     uint64_t seedBase = 20261129ULL,
                     SharedBestStrip* sharedBest = nullptr);
bool glsCompactStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                     std::chrono::steady_clock::time_point deadline,
                     uint64_t seedBase, SharedBestStrip* sharedBest, const LaserModel* laser);
// sparrow_compactor.cpp
bool sparrowOptimizeStrip(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                          std::chrono::steady_clock::time_point deadline,
                          uint64_t seedBase = 20261204ULL,
                          SharedBestStrip* sharedBest = nullptr,
                          const LaserModel* laser = nullptr);
void nfpSlideDownPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                      int64_t maxLen64, NfpCache& nfp,
                      std::chrono::steady_clock::time_point deadline);
bool orientFlipCompactionPass(const PreparedContext& ctx, std::vector<PlacementState>& ps,
                              int64_t& ioUsedLen64, NfpCache& nfp,
                              std::chrono::steady_clock::time_point deadline);
void publishSharedBest(SharedBestStrip* sharedBest, const SolutionState& candSol);
void syncSharedBest(SharedBestStrip* sharedBest, SolutionState& localBest);
bool stripOrderIls(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                   std::chrono::steady_clock::time_point deadline,
                   uint64_t seedBase, SharedBestStrip* sharedBest);
bool stripOrderIls(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                   std::chrono::steady_clock::time_point deadline,
                   uint64_t seedBase, SharedBestStrip* sharedBest, const LaserModel* laser);
bool buildPeriodicStripSeeds(const PreparedContext& ctx, NfpCache& nfp, int workers,
                             std::chrono::steady_clock::time_point phaseDeadline,
                             SolutionState& ioBest, std::vector<SolutionState>& ioSeeds);
bool lnsKnapsackRefine(const PreparedContext& ctx, NfpCache& nfp, SolutionState& bestSol,
                       std::chrono::steady_clock::time_point deadline,
                       int workerThreads = 1);

// irregular_ga.cpp
void seedKnapsackByBatchSize(const PreparedContext& ctx, NfpCache& nfp, SolutionState& best,
                             std::chrono::steady_clock::time_point deadline);
void addDiverseSeed(std::vector<SolutionState>& seeds, const SolutionState& cand, size_t maxSeeds);
bool detectMultiOriWithZero(const PreparedContext& ctx, std::vector<int>& outZeroOriIdx, bool& outAllZeroIsIdx0);
void runZeroOrientationStripWorker(const PreparedContext& ctx, const NfpCache& nfp,
                                   const std::vector<int>& zeroOriIdx, bool allZeroIsIdx0,
                                   bool hasSoftDefects, std::chrono::steady_clock::time_point refineDeadline,
                                   SharedBestStrip& sharedBest, std::atomic<int64_t>& parExplored);

// irregular_solver.cpp (shared NFP multi-bin entry)
IrregularResponse solveWithSharedNfp(const PreparedContext& masterCtx, const NfpCache& masterNfp,
                                     const NfpCache* binStaticNfpOpt, const IrregularRequest& req);

// irregular_primitives.cpp
inline int normAngleDeg(int deg) {
    int r = deg % 360;
    return r < 0 ? r + 360 : r;
}
int resolveGroupFixedAngle(const PreparedContext& ctx, const std::vector<PlacementState>& ps,
                           size_t skipIdx, int typeIdx);
void enforceOrderGroupConsistency(const PreparedContext& ctx, std::vector<PieceOrderEntry>& order,
                                  const std::vector<PlacementState>* fixedPrefix = nullptr);
std::vector<int> pickGroupCommonAngles(const PreparedContext& ctx, int groupIdx);
double computeKitPenalty(const PreparedContext& ctx, const std::vector<PlacementState>& ps);
std::vector<PieceOrderEntry> buildKitBalancedOrder(const PreparedContext& ctx, std::mt19937_64& rng);
void reportIrregularProgress(const PreparedContext& ctx, const SolutionState& sol);
Clipper2Lib::Paths64 buildWorldExactPaths(const PreparedOri& ori, int64_t x64, int64_t y64);

} // namespace cutkernel::irregular
