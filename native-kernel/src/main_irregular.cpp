#include "cutkernel/irregular_solver.hpp"
#include "cutkernel/irregular_multi_bin_protocol.hpp"
#include "cutkernel/daemon_loop.hpp"
#include "nlohmann/json.hpp"

#include <algorithm>
#include <cmath>
#include <fstream>
#include <iostream>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

using json = nlohmann::json;
using cutkernel::jsonOpt;

namespace {

double jsonOptFinite(const json& j, const char* key, double def) {
    double val = jsonOpt<double>(j, key, def);
    if (!std::isfinite(val)) {
        throw std::invalid_argument(std::string("Non-finite numeric value for ") + key);
    }
    return val;
}

std::vector<cutkernel::irregular::Point2D> parsePoints(const json& arr) {
    std::vector<cutkernel::irregular::Point2D> pts;
    if (!arr.is_array()) return pts;
    pts.reserve(arr.size());
    for (const auto& jp : arr) {
        cutkernel::irregular::Point2D p;
        p.x = jsonOptFinite(jp, "x", 0.0);
        p.y = jsonOptFinite(jp, "y", 0.0);
        pts.push_back(p);
    }
    return pts;
}

std::vector<std::vector<cutkernel::irregular::Point2D>> parseRings(const json& arr) {
    std::vector<std::vector<cutkernel::irregular::Point2D>> rings;
    if (!arr.is_array()) return rings;
    rings.reserve(arr.size());
    for (const auto& jr : arr) {
        auto ring = parsePoints(jr);
        if (!ring.empty()) {
            rings.push_back(std::move(ring));
        }
    }
    return rings;
}

std::vector<cutkernel::irregular::ExclusionPoly> parseExclusions(const json& j) {
    std::vector<cutkernel::irregular::ExclusionPoly> out;
    if (!j.contains("exclusions") || !j["exclusions"].is_array()) return out;
    out.reserve(j["exclusions"].size());
    for (const auto& je : j["exclusions"]) {
        cutkernel::irregular::ExclusionPoly ex;
        ex.id = jsonOpt<int>(je, "id", 0);
        if (je.contains("outer") && !je["outer"].is_null()) {
            ex.outer = parsePoints(je["outer"]);
        }
        out.push_back(std::move(ex));
    }
    return out;
}

cutkernel::irregular::IrregularItemType parseItemType(const json& ji, double defaultMaxX) {
    cutkernel::irregular::IrregularItemType it;
    it.typeId = jsonOpt<int>(ji, "typeId", 0);
    it.qty = jsonOpt<int>(ji, "qty", 0);
    it.netArea = jsonOptFinite(ji, "netArea", 0.0);
    it.minX = jsonOptFinite(ji, "minX", 0.0);
    it.maxX = jsonOptFinite(ji, "maxX", defaultMaxX);
    it.useExplicitHardDefects = jsonOpt<bool>(ji, "useExplicitHardDefects", false);
    if (ji.contains("hardDefectIds") && ji["hardDefectIds"].is_array()) {
        for (const auto& hid : ji["hardDefectIds"]) {
            it.hardDefectIds.push_back(hid.get<int>());
        }
    }
    it.patternMatchX = jsonOpt<bool>(ji, "patternMatchX", false);
    it.patternMatchY = jsonOpt<bool>(ji, "patternMatchY", false);
    it.patternPeriodX = jsonOptFinite(ji, "patternPeriodX", 0.0);
    it.patternPeriodY = jsonOptFinite(ji, "patternPeriodY", 0.0);
    it.patternPhaseX = jsonOptFinite(ji, "patternPhaseX", 0.0);
    it.patternPhaseY = jsonOptFinite(ji, "patternPhaseY", 0.0);
    it.patternTolerance = jsonOptFinite(ji, "patternTolerance", 1.0);
    it.orientationGroupId = jsonOpt<std::string>(ji, "orientationGroupId", "");
    it.kitGroupId = jsonOpt<std::string>(ji, "kitGroupId", "");
    it.kitRatio = std::max(1, jsonOpt<int>(ji, "kitRatio", 1));

    if (ji.contains("orientations") && ji["orientations"].is_array()) {
        for (const auto& jo : ji["orientations"]) {
            cutkernel::irregular::OrientationSpec ori;
            ori.angleDeg = jsonOpt<int>(jo, "angleDeg", 0);
            ori.width = jsonOptFinite(jo, "width", 0.0);
            ori.height = jsonOptFinite(jo, "height", 0.0);
            if (jo.contains("outer") && !jo["outer"].is_null()) {
                ori.outer = parsePoints(jo["outer"]);
            }
            if (jo.contains("holes") && !jo["holes"].is_null()) {
                ori.holes = parseRings(jo["holes"]);
            }
            ori.anchorX = jsonOptFinite(jo, "anchorX", 0.0);
            ori.anchorY = jsonOptFinite(jo, "anchorY", 0.0);
            it.orientations.push_back(std::move(ori));
        }
    }
    return it;
}

std::vector<cutkernel::irregular::IrregularItemType> parseItemTypes(const json& j, double defaultMaxX) {
    std::vector<cutkernel::irregular::IrregularItemType> out;
    if (!j.contains("itemTypes") || !j["itemTypes"].is_array()) return out;
    out.reserve(j["itemTypes"].size());
    for (const auto& ji : j["itemTypes"]) {
        out.push_back(parseItemType(ji, defaultMaxX));
    }
    return out;
}

cutkernel::irregular::IrregularRequest parseRequest(const json& j) {
    cutkernel::irregular::IrregularRequest req;
    req.schemaVersion = jsonOpt<std::string>(j, "schemaVersion", "1");
    req.mode = jsonOpt<std::string>(j, "mode", "KNAPSACK");
    req.timeLimitMs = jsonOpt<int64_t>(j, "timeLimitMs", int64_t{3000});
    req.threads = jsonOpt<int>(j, "threads", 0);
    req.streamIncumbents = jsonOpt<bool>(j, "streamIncumbents", false);
    req.stagnationMs = jsonOpt<int64_t>(j, "stagnationMs", int64_t{0});

    req.materialWidth = jsonOptFinite(j, "materialWidth", 0.0);
    req.materialHeight = jsonOptFinite(j, "materialHeight", 0.0);
    if (j.contains("materialOuter") && !j["materialOuter"].is_null()) {
        req.materialOuter = parsePoints(j["materialOuter"]);
    }
    if (j.contains("materialHoles") && !j["materialHoles"].is_null()) {
        req.materialHoles = parseRings(j["materialHoles"]);
    }

    req.trimLeft = jsonOptFinite(j, "trimLeft", 0.0);
    req.trimRight = jsonOptFinite(j, "trimRight", 0.0);
    req.trimTop = jsonOptFinite(j, "trimTop", 0.0);
    req.trimBottom = jsonOptFinite(j, "trimBottom", 0.0);
    req.pieceGap = jsonOptFinite(j, "pieceGap", 0.0);
    req.kerf = jsonOptFinite(j, "kerf", 0.0);
    req.commonEdgeBonus = jsonOptFinite(j, "commonEdgeBonus", 0.0);
    req.preferRight = jsonOpt<bool>(j, "preferRight", false);
    req.preferBottom = jsonOpt<bool>(j, "preferBottom", false);
    req.leadInMm = jsonOptFinite(j, "leadInMm", 0.0);
    req.thermalSpreadRadiusMm = jsonOptFinite(j, "thermalSpreadRadiusMm", 0.0);
    req.thermalPenaltyWeight = jsonOptFinite(j, "thermalPenaltyWeight", 0.0);
    req.microJointMinEdgeMm = jsonOptFinite(j, "microJointMinEdgeMm", 0.0);

    req.exclusions = parseExclusions(j);
    req.itemTypes = parseItemTypes(j, req.materialWidth);
    return req;
}

cutkernel::irregular::IrregularMultiBinRequest parseMultiBinRequest(const json& j) {
    cutkernel::irregular::IrregularMultiBinRequest req;
    req.schemaVersion = jsonOpt<std::string>(j, "schemaVersion", "1");
    req.mode = jsonOpt<std::string>(j, "mode", "KNAPSACK");
    req.timeLimitMs = jsonOpt<int64_t>(j, "timeLimitMs", int64_t{3000});
    req.threads = jsonOpt<int>(j, "threads", 0);
    req.strategy = jsonOpt<std::string>(j, "strategy", "REMNANT_FIRST");
    req.pieceGap = jsonOptFinite(j, "pieceGap", 0.0);
    req.kerf = jsonOptFinite(j, "kerf", 0.0);
    req.commonEdgeBonus = jsonOptFinite(j, "commonEdgeBonus", 0.0);
    req.leadInMm = jsonOptFinite(j, "leadInMm", 0.0);
    req.thermalSpreadRadiusMm = jsonOptFinite(j, "thermalSpreadRadiusMm", 0.0);
    req.thermalPenaltyWeight = jsonOptFinite(j, "thermalPenaltyWeight", 0.0);
    req.microJointMinEdgeMm = jsonOptFinite(j, "microJointMinEdgeMm", 0.0);

    if (j.contains("bins") && j["bins"].is_array()) {
        for (const auto& jb : j["bins"]) {
            cutkernel::irregular::IrregularBinSpec b;
            b.binId = jsonOpt<std::string>(jb, "binId", "");
            b.width = jsonOptFinite(jb, "width", 0.0);
            b.height = jsonOptFinite(jb, "height", 0.0);
            b.maxCopies = jsonOpt<int>(jb, "maxCopies", 1);
            b.unitCost = jsonOptFinite(jb, "unitCost", 0.0);
            b.isRemnant = jsonOpt<bool>(jb, "isRemnant", false);
            b.priority = jsonOpt<int>(jb, "priority", 0);
            if (jb.contains("materialOuter") && !jb["materialOuter"].is_null()) {
                b.materialOuter = parsePoints(jb["materialOuter"]);
            }
            if (jb.contains("materialHoles") && !jb["materialHoles"].is_null()) {
                b.materialHoles = parseRings(jb["materialHoles"]);
            }
            b.trimLeft = jsonOptFinite(jb, "trimLeft", 0.0);
            b.trimRight = jsonOptFinite(jb, "trimRight", 0.0);
            b.trimTop = jsonOptFinite(jb, "trimTop", 0.0);
            b.trimBottom = jsonOptFinite(jb, "trimBottom", 0.0);
            b.exclusions = parseExclusions(jb);
            req.bins.push_back(std::move(b));
        }
    }
    req.itemTypes = parseItemTypes(j, 0.0);
    return req;
}

json serializePlacements(const std::vector<cutkernel::irregular::PlacementOut>& placements) {
    json jp = json::array();
    jp.get_ref<json::array_t&>().reserve(placements.size());
    for (const auto& p : placements) {
        jp.push_back({{"typeId", p.typeId}, {"x", p.x}, {"y", p.y}, {"angleDeg", p.angleDeg}});
    }
    return jp;
}

json serializeResponse(const cutkernel::irregular::IrregularResponse& res) {
    json j;
    j["schemaVersion"] = res.schemaVersion;
    j["status"] = res.status;
    j["elapsedMs"] = res.elapsedMs;
    j["exploredStates"] = res.exploredStates;
    j["sanitizedPartsCount"] = res.sanitizedPartsCount;
    j["usedLengthMm"] = res.usedLengthMm;
    j["leadInValidCount"] = res.leadInValidCount;
    j["leadInBlockedCount"] = res.leadInBlockedCount;
    j["thermalHotspotCount"] = res.thermalHotspotCount;
    if (!res.message.empty()) {
        j["message"] = res.message;
    }
    j["placements"] = serializePlacements(res.placements);
    return j;
}

json serializeMultiBinResponse(const cutkernel::irregular::IrregularMultiBinResponse& res) {
    json j;
    j["schemaVersion"] = res.schemaVersion;
    j["status"] = res.status;
    j["elapsedMs"] = res.elapsedMs;
    j["totalPlaced"] = res.totalPlaced;
    j["totalRequested"] = res.totalRequested;
    j["binsUsed"] = res.binsUsed;
    j["totalCost"] = res.totalCost;
    j["totalAreaMm2"] = res.totalAreaMm2;
    j["overallUtilizationPct"] = res.overallUtilizationPct;
    if (!res.message.empty()) {
        j["message"] = res.message;
    }

    json ja = json::array();
    ja.get_ref<json::array_t&>().reserve(res.allocations.size());
    for (const auto& a : res.allocations) {
        ja.push_back({
            {"binId", a.binId},
            {"copyIndex", a.copyIndex},
            {"width", a.width},
            {"height", a.height},
            {"usedLengthMm", a.usedLengthMm},
            {"unitCost", a.unitCost},
            {"isRemnant", a.isRemnant},
            {"utilizationPct", a.utilizationPct},
            {"leadInValidCount", a.leadInValidCount},
            {"leadInBlockedCount", a.leadInBlockedCount},
            {"thermalHotspotCount", a.thermalHotspotCount},
            {"placements", serializePlacements(a.placements)}
        });
    }
    j["allocations"] = std::move(ja);
    return j;
}

struct UnifiedRequest {
    bool isMultiBin = false;
    bool streamIncumbents = false;
    cutkernel::irregular::IrregularRequest single;
    cutkernel::irregular::IrregularMultiBinRequest multi;
};

struct UnifiedResponse {
    bool isMultiBin = false;
    cutkernel::irregular::IrregularResponse single;
    cutkernel::irregular::IrregularMultiBinResponse multi;
};

bool isMultiBinJson(const json& j) {
    if (!j.is_object()) return false;
    if (jsonOpt<bool>(j, "multiBin", false)) return true;
    return j.contains("bins") && j["bins"].is_array();
}

UnifiedRequest parseUnifiedRequest(const json& j) {
    UnifiedRequest u;
    if (isMultiBinJson(j)) {
        u.isMultiBin = true;
        u.streamIncumbents = false;
        u.multi = parseMultiBinRequest(j);
    } else {
        u.isMultiBin = false;
        u.single = parseRequest(j);
        u.streamIncumbents = u.single.streamIncumbents;
    }
    return u;
}

UnifiedResponse solveUnified(const UnifiedRequest& req, const cutkernel::IncumbentCallback& cb) {
    UnifiedResponse res;
    res.isMultiBin = req.isMultiBin;
    if (req.isMultiBin) {
        res.multi = cutkernel::irregular::solveMultiBin(req.multi);
    } else {
        res.single = cutkernel::irregular::solve(req.single, cb);
    }
    return res;
}

json serializeUnifiedResponse(const UnifiedResponse& res) {
    return res.isMultiBin ? serializeMultiBinResponse(res.multi) : serializeResponse(res.single);
}

json makeErrorResponse(const std::string& message) {
    return {
        {"schemaVersion", "1"},
        {"status", "NO_SOLUTION"},
        {"elapsedMs", 0},
        {"exploredStates", 0},
        {"sanitizedPartsCount", 0},
        {"usedLengthMm", 0.0},
        {"leadInValidCount", 0},
        {"leadInBlockedCount", 0},
        {"thermalHotspotCount", 0},
        {"message", message},
        {"placements", json::array()}
    };
}

} // namespace

int main(int argc, char** argv) {
    std::string inputPath;
    std::string outputPath;
    bool daemonMode = false;
    for (int i = 1; i < argc; ++i) {
        std::string arg = argv[i];
        if ((arg == "--input" || arg == "-i") && i + 1 < argc) {
            inputPath = argv[++i];
        } else if ((arg == "--output" || arg == "-o") && i + 1 < argc) {
            outputPath = argv[++i];
        } else if (arg == "--daemon") {
            daemonMode = true;
        } else if (arg == "--version") {
            std::cout << "cutkernel_irregular 1.0.0\n";
            return 0;
        }
    }

    if (daemonMode) {
        return cutkernel::runDaemonLoop(
            parseUnifiedRequest,
            solveUnified,
            serializeUnifiedResponse,
            makeErrorResponse
        );
    }

    try {
        std::string rawInput;
        if (!inputPath.empty()) {
            std::ifstream ifs(inputPath, std::ios::binary);
            if (!ifs) {
                std::cerr << "Cannot open input file: " << inputPath << "\n";
                return 2;
            }
            std::ostringstream oss;
            oss << ifs.rdbuf();
            rawInput = oss.str();
        } else {
            std::ostringstream oss;
            oss << std::cin.rdbuf();
            rawInput = oss.str();
        }

        auto jReq = json::parse(rawInput);
        auto req = parseUnifiedRequest(jReq);
        std::mutex outMtx;
        auto cb = (req.streamIncumbents && outputPath.empty())
            ? cutkernel::makeStdoutIncumbentEmitter(outMtx)
            : cutkernel::IncumbentCallback{};
        auto res = solveUnified(req, cb);
        auto respJson = serializeUnifiedResponse(res);

        if (!outputPath.empty()) {
            std::ofstream ofs(outputPath, std::ios::binary | std::ios::trunc);
            if (!ofs) {
                std::cerr << "Cannot write output file: " << outputPath << "\n";
                return 3;
            }
            ofs << respJson.dump() << "\n";
        } else if (req.streamIncumbents) {
            cutkernel::writeNdjsonLine(outMtx, {{"event", "final"}, {"response", std::move(respJson)}});
        } else {
            cutkernel::writeNdjsonLine(outMtx, respJson);
        }
        return 0;
    } catch (const std::exception& ex) {
        json err = makeErrorResponse(std::string("Protocol error: ") + ex.what());
        if (!outputPath.empty()) {
            std::ofstream ofs(outputPath, std::ios::binary | std::ios::trunc);
            if (ofs) ofs << err.dump() << "\n";
        } else {
            std::cout << err.dump() << "\n" << std::flush;
        }
        return 1;
    }
}
