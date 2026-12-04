#pragma once

#include "cutkernel/protocol.hpp"

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace cutkernel {

struct BinSpec {
    std::string binId;
    int64_t width = 0;
    int64_t height = 0;
    int maxCopies = 1;
    double unitCost = 0.0;
    bool isRemnant = false;
    int priority = 0;
    bool continuesAfterRegion = false;
    int64_t trimLeft = 0;
    int64_t trimRight = 0;
    int64_t trimTop = 0;
    int64_t trimBottom = 0;
    std::vector<DefectBox> defects;
};

struct MultiBinRequest {
    std::string schemaVersion = "1";
    int64_t timeLimitMs = 3000;
    int threads = 0;
    std::string strategy = "REMNANT_FIRST"; // REMNANT_FIRST | MIN_COST | MIN_WASTE
    bool horizontalFirst = true;
    bool nonGuillotine = false;
    int64_t kerf = 0;
    int64_t pieceGap = 0;
    double commonEdgeBonus = 0.0;
    std::optional<int> maxStages;
    int64_t minReusableW = 0;
    int64_t minReusableH = 0;
    std::vector<BinSpec> bins;
    std::vector<ItemTypeSpec> itemTypes;
};

struct BinAllocationOut {
    std::string binId;
    int copyIndex = 1;
    int64_t width = 0;
    int64_t height = 0;
    int64_t usedHeight = 0;
    double unitCost = 0.0;
    bool isRemnant = false;
    double utilizationPct = 0.0;
    std::vector<PlacedPieceOut> pieces;
    std::vector<CutLineOut> cuts;
    std::vector<RemnantOut> remnants;
};

struct MultiBinResponse {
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
    std::vector<BinAllocationOut> allocations;
};

MultiBinResponse solveMultiBin(const MultiBinRequest& req);

} // namespace cutkernel
