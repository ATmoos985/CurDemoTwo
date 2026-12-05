#pragma once

#include "cutkernel/protocol.hpp"
#include "cutkernel/solve_progress.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <memory>
#include <thread>
#include <unordered_set>
#include <vector>

namespace cutkernel::guillotine {

using Clock = std::chrono::steady_clock;

struct UVRect {
    int64_t u = 0;
    int64_t v = 0;
    int64_t du = 0;
    int64_t dv = 0;
};

struct DefectUV {
    int id = 0;
    int64_t u0 = 0;
    int64_t v0 = 0;
    int64_t u1 = 0;
    int64_t v1 = 0;
};

struct InternalItemType {
    int origIndex = 0;
    int typeId = 0;
    int64_t w = 0;
    int64_t h = 0;
    int qty = 0;
    bool allowRotation = false;

    int64_t minX = 0;
    int64_t maxX = 0;

    bool useExplicitHardDefects = false;
    bool hasSoftDefects = false;
    std::vector<DefectUV> allDefects;
    std::vector<DefectUV> hardDefects;

    bool patternMatchX = false;
    bool patternMatchY = false;
    int64_t patternPeriodX = 0;
    int64_t patternPeriodY = 0;
    int64_t patternPhaseX = 0;
    int64_t patternPhaseY = 0;
    int64_t patternAnchorX0 = 0;
    int64_t patternAnchorY0 = 0;
    int64_t patternAnchorX90 = 0;
    int64_t patternAnchorY90 = 0;
    int64_t patternTolerance = 10;

    int orientGroupIdx = -1;
    int kitGroupIdx = -1;
    int kitRatio = 1;

    bool hasPattern() const { return patternMatchX || patternMatchY; }
};

struct OrientationOption {
    int itemIdx = 0;
    bool rotated = false;
    int64_t du = 0;
    int64_t dv = 0;
    int64_t pw = 0;
    int64_t ph = 0;
    int64_t area = 0;
};

struct NodeFront {
    int64_t v1Prev = 0;
    int64_t v1Curr = 0;
    int64_t u2Prev = 0;
    int64_t u2Curr = 0;
    int64_t v3Curr = 0;
};

struct PlacedAction {
    int itemIdx = -1;
    bool rotated = false;
    uint8_t depth = 1; // 1: new 1-cut plate, 2: new 2-cut stack, 3: 3-cut in current stack
    bool softHit = false;
    int32_t repeatCount = 1; // macro batch count along V inside current stack
    int64_t pu = 0;
    int64_t pv = 0;
    int64_t du = 0;
    int64_t dv = 0;
};

struct SearchNode {
    int32_t parent = -1;
    PlacedAction action;
    NodeFront front;

    int64_t itemArea = 0;
    int64_t consumedArea = 0;
    int64_t wasteArea = 0;
    int32_t totalPlaced = 0;
    int32_t softHits = 0;
    int32_t layerSlot = -1; // index into Arena::currLayerQty_/nextLayerQty_ when numTypes > 16
    std::array<uint32_t, 16> inlineQty{};

    uint64_t qtyHash = 0;
    uint64_t layoutHash = 0;
    uint64_t groupSetMask = 0;
    uint64_t groupRotMask = 0;
    double guideScore = 0.0;
};

struct CandidateMove {
    int32_t parentIdx = -1;
    PlacedAction action;
    NodeFront front;

    int64_t itemArea = 0;
    int64_t consumedArea = 0;
    int64_t wasteArea = 0;
    int32_t totalPlaced = 0;
    int32_t softHits = 0;
    uint64_t qtyHash = 0;
    uint64_t layoutHash = 0;
    uint64_t groupSetMask = 0;
    uint64_t groupRotMask = 0;
    double guideScore = 0.0;
};

enum class GuideRule : uint8_t {
    WASTE_RATIO = 0,
    LARGE_FIRST_WASTE = 1,
    COMPACT_FRONT = 2,
    EFFICIENCY_LOOKAHEAD = 3
};

class SearchTreeArena {
public:
    explicit SearchTreeArena(int numTypes);

    int numTypes() const { return numTypes_; }
    int32_t addRoot(const std::vector<int>& initialQty);
    int32_t addChild(const CandidateMove& move);

    const SearchNode& node(int32_t idx) const { return nodes_[idx]; }
    int32_t size() const { return static_cast<int32_t>(nodes_.size()); }
    void extractRemainingQty(int32_t nodeIdx, std::vector<int>& out) const;
    void advanceLayer();

    void clear();

private:
    int numTypes_ = 0;
    std::vector<SearchNode> nodes_;
    std::vector<uint32_t> currLayerQty_;
    std::vector<uint32_t> nextLayerQty_;
};

struct KitGroupInfo {
    std::vector<int> itemIndices;
    double unitKitArea = 0.0;
};

struct ProblemContext {
    const SolveRequest& req;
    bool transposed = false; // true when horizontalFirst == false
    int64_t U = 0;
    int64_t V = 0;
    int64_t uTrimLo = 0;
    int64_t uTrimHi = 0;
    int64_t vTrimLo = 0;
    int64_t vTrimHi = 0;
    int64_t kerf = 0;
    int64_t pieceGap = 0;
    int64_t minSep = 0;
    int64_t halfKerfCeil = 0;
    int64_t effSep = 0;
    int maxStages = 4; // 4 = ROADEF 2018 3-stage + 4-cut trim

    int numTypes = 0;
    int numOrientGroups = 0;
    std::vector<int> orientGroupAllowedMask; // bit 0 = rot false, bit 1 = rot true
    int numKitGroups = 0;
    std::vector<KitGroupInfo> kitGroups;

    int totalDemandPieces = 0;
    int64_t totalDemandArea = 0;
    double avgItemArea = 1.0;

    std::vector<DefectUV> allDefectsUV;
    std::vector<InternalItemType> items;
    std::vector<OrientationOption> allOptions;
    std::vector<int> altOptIdx;
    std::vector<std::array<int, 2>> itemOptIndices;
    std::vector<int> optByAreaDesc;
    std::vector<int> optByDuDesc;
    std::vector<int> optByDvDesc;
    std::vector<uint64_t> itemZobrist;

    Clock::time_point deadline;
    std::shared_ptr<SolveProgressMonitor> progress;

    explicit ProblemContext(const SolveRequest& request,
                            std::shared_ptr<SolveProgressMonitor> monitor = nullptr);
    bool timeUp() const { return progress ? progress->shouldStop() : (Clock::now() >= deadline); }

    int64_t toLocalX(int64_t u, int64_t v) const { return transposed ? v : u; }
    int64_t toLocalY(int64_t u, int64_t v) const { return transposed ? u : v; }
};

int64_t computeConsumedArea(const ProblemContext& ctx, const NodeFront& f);

double evaluateGuide(const ProblemContext& ctx,
                     GuideRule rule,
                     int64_t itemArea,
                     int64_t wasteArea,
                     int32_t softHits,
                     const NodeFront& front,
                     const PlacedAction& action);

bool findValidPlacement(const ProblemContext& ctx,
                        const InternalItemType& item,
                        bool rotated,
                        int64_t du,
                        int64_t dv,
                        int64_t uLo,
                        int64_t uHi,
                        int64_t vLo,
                        int64_t vHi,
                        bool avoidAllDefects,
                        int64_t& outU,
                        int64_t& outV);

void expandSearchNode(const ProblemContext& ctx,
                      const SearchTreeArena& arena,
                      int32_t nodeIdx,
                      const std::vector<int>& remQty,
                      GuideRule guide,
                      int64_t bestNoSoftArea,
                      int64_t bestNoSoftMaxV,
                      std::vector<int>& optScratch,
                      std::vector<CandidateMove>& outMoves);

struct SearchOutcome {
    bool hasSolution = false;
    int64_t bestArea = 0;
    double bestEffectiveArea = 0.0;
    int32_t bestSoftHits = 0;
    int64_t bestUsedV = 0;
    int32_t bestPlacedCount = 0;
    int64_t exploredNodes = 0;
    int beamWidthReached = 0;
    std::vector<PlacedAction> bestActions;
};

inline int resolveGuillotineThreads(int requested) {
    unsigned int hw = std::thread::hardware_concurrency();
    int hwCap = hw > 0 ? static_cast<int>(hw) : 4;
    if (requested <= 0) {
        return std::max(1, std::min(6, hwCap));
    }
    return std::max(1, std::min(requested, std::max(16, hwCap)));
}

bool isBetterState(int64_t candArea,
                   double candEffectiveArea,
                   int32_t candSoftHits,
                   int64_t candUsedV,
                   int32_t candCount,
                   const SearchOutcome& best);

int64_t computeUsedV(const ProblemContext& ctx, const std::vector<PlacedAction>& actions);

// native_primitives.cpp
double computeEffectiveAreaFromCounts(const ProblemContext& ctx, int64_t itemArea, const std::vector<int>& placedCounts);
double computeEffectiveAreaFromRem(const ProblemContext& ctx, int64_t itemArea, const std::vector<int>& remQty);
double computeEffectiveAreaFromActions(const ProblemContext& ctx, int64_t itemArea, const std::vector<PlacedAction>& actions);
double computeCommonEdgeGuideBonus(const ProblemContext& ctx, const NodeFront& prevFront, const PlacedAction& action);
double computeKitGuideAdjustment(const ProblemContext& ctx, const std::vector<int>& remQty, int itemIdx, int repeatCount);
bool checkAndApplyGroupPhase(const ProblemContext& ctx,
                             const SearchTreeArena& arena,
                             int32_t parentIdx,
                             int groupIdx,
                             bool rotated,
                             uint64_t& ioSetMask,
                             uint64_t& ioRotMask);
void reportOutcomeProgress(const ProblemContext& ctx,
                           int32_t placedCount,
                           int64_t usedV,
                           int64_t itemArea);
void runKitBalancedGreedy(const ProblemContext& ctx, SearchOutcome& bestOutcome);

struct GreedyStack {
    int64_t u2Prev = 0;
    int64_t u2Curr = 0;
    int64_t v3Curr = 0;
    std::vector<PlacedAction> pieces;
};

struct GreedyPlate {
    int64_t v1Prev = 0;
    int64_t v1Curr = 0;
    std::vector<GreedyStack> stacks;
};

void emitPlatesToActions(const std::vector<GreedyPlate>& plates,
                         int32_t expectedCount,
                         std::vector<PlacedAction>& out);

bool tryPlaceInPocket(const ProblemContext& ctx,
                      int64_t uLo, int64_t uHi, int64_t vLo, int64_t vHi,
                      bool exactStackU, bool exactPlateV,
                      std::vector<int>& remQty,
                      const std::vector<int>& sortedOpts,
                      std::vector<int8_t>* groupRot,
                      PlacedAction& outAction,
                      int64_t& outArea);

void runMultiStartGreedy(const ProblemContext& ctx, SearchOutcome& bestOutcome);

void runIterativeBeamSearch(const ProblemContext& ctx, SearchOutcome& bestOutcome);

void refillResidualPockets(const ProblemContext& ctx, SearchOutcome& bestOutcome);

void extractSolution(const ProblemContext& ctx,
                     const std::vector<PlacedAction>& actions,
                     SolveResponse& res);

} // namespace cutkernel::guillotine
