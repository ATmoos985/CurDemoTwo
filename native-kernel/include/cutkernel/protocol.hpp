#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace cutkernel {

// 0.1 mm precision integer unit (1 mm = 10 units)
constexpr int64_t UNITS_PER_MM = 10;

struct DefectBox {
    int id = 0;
    int64_t x = 0;
    int64_t y = 0;
    int64_t w = 0;
    int64_t h = 0;
};

struct ItemTypeSpec {
    int typeId = 0;
    int64_t w = 0;
    int64_t h = 0;
    int qty = 0;
    bool allowRotation = false;

    // Clipped feasible X interval in solver local coordinates [0, rollW]
    int64_t minX = 0;
    int64_t maxX = 0;

    // Hard defects for this item type; empty means fall back to all defects if applyAllDefects is true
    bool useExplicitHardDefects = false;
    std::vector<int> hardDefectIds;

    // Pattern repeat matching constraints (in 0.1 mm units, physical frame reference)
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
    int64_t patternTolerance = 10; // default 1.0 mm = 10 units

    // Industry native primitives
    std::string orientationGroupId;
    std::string kitGroupId;
    int kitRatio = 1;
};

struct SolveRequest {
    std::string schemaVersion = "1";
    int64_t timeLimitMs = 3000;
    int threads = 0; // 0 = auto min(hardware_concurrency, 4)
    bool streamIncumbents = false;
    int64_t stagnationMs = 0;

    int64_t rollW = 0;
    int64_t rollH = 0; // active length in local coordinates
    bool horizontalFirst = true;
    bool nonGuillotine = false;
    bool continuesAfterRegion = false;

    // Physical coordinate mapping metadata (for pattern repeat verification in physical frame)
    bool rightOrigin = false;
    bool mirrorY = false;
    int64_t trimStart = 0;
    int64_t physicalRollH = 0;

    // Four-side trim margins in 0.1 mm units
    int64_t trimLeft = 0;
    int64_t trimRight = 0;
    int64_t trimTop = 0;
    int64_t trimBottom = 0;

    int64_t kerf = 0;
    int64_t pieceGap = 0;
    double commonEdgeBonus = 0.0;
    std::optional<int> maxStages;
    int64_t minReusableW = 0;
    int64_t minReusableH = 0;

    std::vector<DefectBox> defects;
    std::vector<ItemTypeSpec> itemTypes;
};

struct PlacedPieceOut {
    int typeId = 0;
    int64_t x = 0;
    int64_t y = 0;
    int64_t w = 0;
    int64_t h = 0;
    bool rotated = false;
};

struct CutLineOut {
    bool horizontal = true;
    int64_t pos = 0;
    int64_t start = 0;
    int64_t end = 0;
    int stage = 1;
};

struct RemnantOut {
    int64_t x = 0;
    int64_t y = 0;
    int64_t w = 0;
    int64_t h = 0;
};

struct SolveResponse {
    std::string schemaVersion = "1";
    std::string status = "NO_SOLUTION"; // FEASIBLE or NO_SOLUTION
    int64_t elapsedMs = 0;
    int64_t exploredNodes = 0;
    int beamWidthReached = 0;
    std::string message;

    std::vector<PlacedPieceOut> pieces;
    std::vector<CutLineOut> cuts;
    std::vector<RemnantOut> remnants;
};

} // namespace cutkernel
