#pragma once

#include "cutkernel/multi_bin_protocol.hpp"
#include "cutkernel/guillotine_solver.hpp"

#include <chrono>
#include <cstdint>
#include <set>
#include <unordered_map>
#include <vector>

namespace cutkernel {

using MultiBinClock = std::chrono::steady_clock;

struct BinPoolEntry {
    int poolIdx = 0;
    BinSpec spec;
    int maxCopies = 1;
    int64_t usableW = 0, usableH = 0;
    double fullAreaUnits2 = 0.0, costPerMm2 = 0.0;
};

struct AllocatedBin {
    int poolIdx = 0;
    BinAllocationOut out;
    std::vector<int> counts;
    double placedAreaUnits2 = 0.0, consumedAreaUnits2 = 0.0;
};

struct PlanSummary {
    int totalPlaced = 0, binsUsed = 0, remnantBinsUsed = 0;
    double totalCost = 0.0, totalConsumedUnits2 = 0.0, totalPlacedUnits2 = 0.0, overallUtilPct = 0.0;
};

struct MultiBinPlan {
    std::vector<AllocatedBin> allocs;
    PlanSummary summary;
};

struct SolverContext {
    const MultiBinRequest& req;
    MultiBinClock::time_point startTime, deadline;
    std::vector<BinPoolEntry> pool;
    std::vector<ItemTypeSpec> items;
    std::unordered_map<int, int> typeIdToIdx;
    int totalRequested = 0;
    bool hasCostInfo = false;

    int64_t remainingMs() const {
        auto now = MultiBinClock::now();
        return (now >= deadline) ? 0 : std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
    }
    bool timeUp() const { return MultiBinClock::now() >= deadline; }
};

enum class OrderingMode {
    StrategyPrimary, RemnantSmallFirst, RemnantLargeFirst, CostPerAreaAsc, UnitCostAsc, FitMatch
};

int64_t clampPos(int64_t v);
int sumQty(const std::vector<int>& q);
void subCounts(std::vector<int>& rem, const std::vector<int>& dec);
double sumDemandAreaUnits2(const SolverContext& ctx, const std::vector<int>& q);
bool solveSingleBin(const SolverContext& ctx, int poolIdx, int copyIndex,
                    const std::vector<int>& qtyVec, int64_t timeMs, AllocatedBin& outBin);
void recomputeSummary(MultiBinPlan& plan);
bool isBetterPlan(const MultiBinPlan& cand, const MultiBinPlan& best, bool hasCostInfo);
bool acceptIfBetter(MultiBinPlan& cand, MultiBinPlan& best, bool hasCostInfo);
void sortByCostArea(const SolverContext& ctx, std::vector<int>& cands, bool remnantFirst);
std::vector<int> rankCandidateBins(const SolverContext& ctx, const std::vector<int>& copyUsed,
                                   const std::vector<int>& remQty, OrderingMode mode);
int64_t calcSubBudget(const SolverContext& ctx, int64_t capMs, MultiBinClock::time_point phaseEnd);
void fillSequential(const SolverContext& ctx, std::vector<int>& copyUsed, std::vector<int>& remQty,
                    OrderingMode mode, MultiBinClock::time_point phaseEnd, std::vector<AllocatedBin>& allocs,
                    std::set<int>* seenFirstBin);
std::vector<int> computeCopyUsed(const SolverContext& ctx, const MultiBinPlan& plan);
std::vector<int> computeRemainingQty(const SolverContext& ctx, const MultiBinPlan& plan);

// multi_bin_gdrr.cpp
void improveWithGdrr(const SolverContext& ctx, MultiBinPlan& bestPlan);

} // namespace cutkernel
