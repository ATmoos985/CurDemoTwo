#pragma once

#include "cutkernel/irregular_protocol.hpp"

#include <cstdint>
#include <string>
#include <vector>

namespace cutkernel::irregular {

struct IrregularBinSpec {
    std::string binId;
    double width = 0.0;
    double height = 0.0;
    int maxCopies = 1;
    double unitCost = 0.0;
    bool isRemnant = false;
    int priority = 0;
    std::vector<Point2D> materialOuter;
    std::vector<std::vector<Point2D>> materialHoles;
    double trimLeft = 0.0;
    double trimRight = 0.0;
    double trimTop = 0.0;
    double trimBottom = 0.0;
    std::vector<ExclusionPoly> exclusions;
};

struct IrregularMultiBinRequest {
    std::string schemaVersion = "1";
    std::string mode = "KNAPSACK";
    int64_t timeLimitMs = 3000;
    int threads = 0;
    std::string strategy = "REMNANT_FIRST"; // REMNANT_FIRST | MIN_COST | MIN_WASTE
    double pieceGap = 0.0;
    double kerf = 0.0;
    double commonEdgeBonus = 0.0;
    double leadInMm = 0.0;
    double thermalSpreadRadiusMm = 0.0;
    double thermalPenaltyWeight = 0.0;
    double microJointMinEdgeMm = 0.0;
    std::vector<IrregularBinSpec> bins;
    std::vector<IrregularItemType> itemTypes;
};

struct IrregularBinAllocationOut {
    std::string binId;
    int copyIndex = 1;
    double width = 0.0;
    double height = 0.0;
    double usedLengthMm = 0.0;
    double unitCost = 0.0;
    bool isRemnant = false;
    double utilizationPct = 0.0;
    int leadInValidCount = 0;
    int leadInBlockedCount = 0;
    int thermalHotspotCount = 0;
    std::vector<PlacementOut> placements;
};

struct IrregularMultiBinResponse {
    std::string schemaVersion = "1";
    std::string status = "NO_SOLUTION";
    int64_t elapsedMs = 0;
    int totalPlaced = 0;
    int totalRequested = 0;
    int binsUsed = 0;
    double totalCost = 0.0;
    double totalAreaMm2 = 0.0;
    double overallUtilizationPct = 0.0;
    std::string message;
    std::vector<IrregularBinAllocationOut> allocations;
};

IrregularMultiBinResponse solveMultiBin(const IrregularMultiBinRequest& req);

} // namespace cutkernel::irregular
