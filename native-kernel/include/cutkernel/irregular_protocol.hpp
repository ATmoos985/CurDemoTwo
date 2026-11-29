#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace cutkernel::irregular {

struct Point2D {
    double x = 0.0;
    double y = 0.0;
};

struct ExclusionPoly {
    int id = 0;
    std::vector<Point2D> outer;
};

struct OrientationSpec {
    int angleDeg = 0;
    double width = 0.0;
    double height = 0.0;
    std::vector<Point2D> outer;
    std::vector<std::vector<Point2D>> holes;
    double anchorX = 0.0;
    double anchorY = 0.0;
};

struct IrregularItemType {
    int typeId = 0;
    int qty = 0;
    double netArea = 0.0;

    // Clipped feasible X interval in physical material frame [0, materialWidth]
    double minX = 0.0;
    double maxX = 0.0;

    // Hard defects for this item type; when useExplicitHardDefects is false, avoid all exclusions
    bool useExplicitHardDefects = false;
    std::vector<int> hardDefectIds;

    // Pattern repeat constraints in mm
    bool patternMatchX = false;
    bool patternMatchY = false;
    double patternPeriodX = 0.0;
    double patternPeriodY = 0.0;
    double patternPhaseX = 0.0;
    double patternPhaseY = 0.0;
    double patternTolerance = 1.0;

    // Industry native primitives
    std::string orientationGroupId;
    std::string kitGroupId;
    int kitRatio = 1;

    std::vector<OrientationSpec> orientations;
};

struct IrregularRequest {
    std::string schemaVersion = "1";
    std::string mode = "KNAPSACK"; // "KNAPSACK" or "STRIP_COMPACT"
    int64_t timeLimitMs = 3000;
    int threads = 0; // 0 = auto min(hardware_concurrency, 4)
    bool streamIncumbents = false;
    int64_t stagnationMs = 0;

    double materialWidth = 0.0;
    double materialHeight = 0.0;
    std::vector<Point2D> materialOuter;
    std::vector<std::vector<Point2D>> materialHoles;

    // Four-side trim margins in mm
    double trimLeft = 0.0;
    double trimRight = 0.0;
    double trimTop = 0.0;
    double trimBottom = 0.0;

    double pieceGap = 0.0;
    double kerf = 0.0;
    double commonEdgeBonus = 0.0;
    bool preferRight = false;
    bool preferBottom = false;

    // Sheet-metal laser cutting native primitives (inactive when <= 0.0)
    double leadInMm = 0.0;
    double thermalSpreadRadiusMm = 0.0;
    double thermalPenaltyWeight = 0.0;
    double microJointMinEdgeMm = 0.0;

    std::vector<ExclusionPoly> exclusions;
    std::vector<IrregularItemType> itemTypes;
};

struct PlacementOut {
    int typeId = 0;
    double x = 0.0;
    double y = 0.0;
    int angleDeg = 0;
};

struct IrregularResponse {
    std::string schemaVersion = "1";
    std::string status = "NO_SOLUTION"; // "FEASIBLE" or "NO_SOLUTION"
    int64_t elapsedMs = 0;
    int64_t exploredStates = 0;
    int sanitizedPartsCount = 0;
    double usedLengthMm = 0.0;
    int leadInValidCount = 0;
    int leadInBlockedCount = 0;
    int thermalHotspotCount = 0;
    std::string message;

    std::vector<PlacementOut> placements;
};

} // namespace cutkernel::irregular
