#include "cutkernel/guillotine_solver.hpp"
#include "cutkernel/orthogonal_solver.hpp"
#include "cutkernel/multi_bin_protocol.hpp"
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

std::vector<cutkernel::DefectBox> parseDefects(const json& j) {
    std::vector<cutkernel::DefectBox> out;
    if (!j.contains("defects") || !j["defects"].is_array()) return out;
    for (const auto& jd : j["defects"]) {
        cutkernel::DefectBox d;
        d.id = jsonOpt<int>(jd, "id", 0);
        d.x = jsonOpt<int64_t>(jd, "x", int64_t{0});
        d.y = jsonOpt<int64_t>(jd, "y", int64_t{0});
        d.w = jsonOpt<int64_t>(jd, "w", int64_t{0});
        d.h = jsonOpt<int64_t>(jd, "h", int64_t{0});
        out.push_back(d);
    }
    return out;
}

std::vector<cutkernel::ItemTypeSpec> parseItemTypes(const json& j, int64_t defaultMaxX) {
    std::vector<cutkernel::ItemTypeSpec> out;
    if (!j.contains("itemTypes") || !j["itemTypes"].is_array()) return out;
    for (const auto& ji : j["itemTypes"]) {
        cutkernel::ItemTypeSpec it;
        it.typeId = jsonOpt<int>(ji, "typeId", 0);
        it.w = jsonOpt<int64_t>(ji, "w", int64_t{0});
        it.h = jsonOpt<int64_t>(ji, "h", int64_t{0});
        it.qty = jsonOpt<int>(ji, "qty", 0);
        it.allowRotation = jsonOpt<bool>(ji, "allowRotation", false);
        it.minX = jsonOpt<int64_t>(ji, "minX", int64_t{0});
        it.maxX = jsonOpt<int64_t>(ji, "maxX", defaultMaxX);
        it.useExplicitHardDefects = jsonOpt<bool>(ji, "useExplicitHardDefects", false);
        if (ji.contains("hardDefectIds") && ji["hardDefectIds"].is_array()) {
            for (const auto& hid : ji["hardDefectIds"]) {
                it.hardDefectIds.push_back(hid.get<int>());
            }
        }
        it.patternMatchX = jsonOpt<bool>(ji, "patternMatchX", false);
        it.patternMatchY = jsonOpt<bool>(ji, "patternMatchY", false);
        it.patternPeriodX = jsonOpt<int64_t>(ji, "patternPeriodX", int64_t{0});
        it.patternPeriodY = jsonOpt<int64_t>(ji, "patternPeriodY", int64_t{0});
        it.patternPhaseX = jsonOpt<int64_t>(ji, "patternPhaseX", int64_t{0});
        it.patternPhaseY = jsonOpt<int64_t>(ji, "patternPhaseY", int64_t{0});
        it.patternAnchorX0 = jsonOpt<int64_t>(ji, "patternAnchorX0", int64_t{0});
        it.patternAnchorY0 = jsonOpt<int64_t>(ji, "patternAnchorY0", int64_t{0});
        it.patternAnchorX90 = jsonOpt<int64_t>(ji, "patternAnchorX90", int64_t{0});
        it.patternAnchorY90 = jsonOpt<int64_t>(ji, "patternAnchorY90", int64_t{0});
        it.patternTolerance = jsonOpt<int64_t>(ji, "patternTolerance", int64_t{10});
        it.orientationGroupId = jsonOpt<std::string>(ji, "orientationGroupId", "");
        it.kitGroupId = jsonOpt<std::string>(ji, "kitGroupId", "");
        it.kitRatio = std::max(1, jsonOpt<int>(ji, "kitRatio", 1));
        out.push_back(std::move(it));
    }
    return out;
}

cutkernel::SolveRequest parseRequest(const json& j) {
    cutkernel::SolveRequest req;
    req.schemaVersion = jsonOpt<std::string>(j, "schemaVersion", "1");
    req.timeLimitMs = jsonOpt<int64_t>(j, "timeLimitMs", int64_t{3000});
    req.threads = jsonOpt<int>(j, "threads", 0);
    req.streamIncumbents = jsonOpt<bool>(j, "streamIncumbents", false);
    req.stagnationMs = jsonOpt<int64_t>(j, "stagnationMs", int64_t{0});
    req.rollW = jsonOpt<int64_t>(j, "rollW", int64_t{0});
    req.rollH = jsonOpt<int64_t>(j, "rollH", int64_t{0});
    req.horizontalFirst = jsonOpt<bool>(j, "horizontalFirst", true);
    req.nonGuillotine = jsonOpt<bool>(j, "nonGuillotine", false);
    req.continuesAfterRegion = jsonOpt<bool>(j, "continuesAfterRegion", false);
    req.rightOrigin = jsonOpt<bool>(j, "rightOrigin", false);
    req.mirrorY = jsonOpt<bool>(j, "mirrorY", false);
    req.trimStart = jsonOpt<int64_t>(j, "trimStart", int64_t{0});
    req.physicalRollH = jsonOpt<int64_t>(j, "physicalRollH", req.rollH + req.trimStart);
    req.trimLeft = jsonOpt<int64_t>(j, "trimLeft", int64_t{0});
    req.trimRight = jsonOpt<int64_t>(j, "trimRight", int64_t{0});
    req.trimTop = jsonOpt<int64_t>(j, "trimTop", int64_t{0});
    req.trimBottom = jsonOpt<int64_t>(j, "trimBottom", int64_t{0});
    req.kerf = jsonOpt<int64_t>(j, "kerf", int64_t{0});
    req.pieceGap = jsonOpt<int64_t>(j, "pieceGap", int64_t{0});
    req.commonEdgeBonus = jsonOptFinite(j, "commonEdgeBonus", 0.0);
    if (j.contains("maxStages") && !j["maxStages"].is_null()) {
        req.maxStages = j["maxStages"].get<int>();
    }
    req.minReusableW = jsonOpt<int64_t>(j, "minReusableW", int64_t{0});
    req.minReusableH = jsonOpt<int64_t>(j, "minReusableH", int64_t{0});
    req.defects = parseDefects(j);
    req.itemTypes = parseItemTypes(j, req.rollW);
    return req;
}

cutkernel::MultiBinRequest parseMultiBinRequest(const json& j) {
    cutkernel::MultiBinRequest req;
    req.schemaVersion = jsonOpt<std::string>(j, "schemaVersion", "1");
    req.timeLimitMs = jsonOpt<int64_t>(j, "timeLimitMs", int64_t{3000});
    req.threads = jsonOpt<int>(j, "threads", 0);
    req.strategy = jsonOpt<std::string>(j, "strategy", "REMNANT_FIRST");
    req.horizontalFirst = jsonOpt<bool>(j, "horizontalFirst", true);
    req.nonGuillotine = jsonOpt<bool>(j, "nonGuillotine", false);
    req.kerf = jsonOpt<int64_t>(j, "kerf", int64_t{0});
    req.pieceGap = jsonOpt<int64_t>(j, "pieceGap", int64_t{0});
    req.commonEdgeBonus = jsonOptFinite(j, "commonEdgeBonus", 0.0);
    if (j.contains("maxStages") && !j["maxStages"].is_null()) {
        req.maxStages = j["maxStages"].get<int>();
    }
    req.minReusableW = jsonOpt<int64_t>(j, "minReusableW", int64_t{0});
    req.minReusableH = jsonOpt<int64_t>(j, "minReusableH", int64_t{0});

    if (j.contains("bins") && j["bins"].is_array()) {
        for (const auto& jb : j["bins"]) {
            cutkernel::BinSpec b;
            b.binId = jsonOpt<std::string>(jb, "binId", "");
            b.width = jsonOpt<int64_t>(jb, "width", int64_t{0});
            b.height = jsonOpt<int64_t>(jb, "height", int64_t{0});
            b.maxCopies = jsonOpt<int>(jb, "maxCopies", 1);
            b.unitCost = jsonOptFinite(jb, "unitCost", 0.0);
            b.isRemnant = jsonOpt<bool>(jb, "isRemnant", false);
            b.priority = jsonOpt<int>(jb, "priority", 0);
            b.continuesAfterRegion = jsonOpt<bool>(jb, "continuesAfterRegion", false);
            b.trimLeft = jsonOpt<int64_t>(jb, "trimLeft", int64_t{0});
            b.trimRight = jsonOpt<int64_t>(jb, "trimRight", int64_t{0});
            b.trimTop = jsonOpt<int64_t>(jb, "trimTop", int64_t{0});
            b.trimBottom = jsonOpt<int64_t>(jb, "trimBottom", int64_t{0});
            b.defects = parseDefects(jb);
            req.bins.push_back(std::move(b));
        }
    }
    req.itemTypes = parseItemTypes(j, int64_t{0});
    return req;
}

json serializePieces(const std::vector<cutkernel::PlacedPieceOut>& pieces) {
    json jp = json::array();
    jp.get_ref<json::array_t&>().reserve(pieces.size());
    for (const auto& p : pieces) {
        jp.push_back({
            {"typeId", p.typeId}, {"x", p.x}, {"y", p.y},
            {"w", p.w}, {"h", p.h}, {"rotated", p.rotated}
        });
    }
    return jp;
}

json serializeCuts(const std::vector<cutkernel::CutLineOut>& cuts) {
    json jc = json::array();
    jc.get_ref<json::array_t&>().reserve(cuts.size());
    for (const auto& c : cuts) {
        jc.push_back({
            {"horizontal", c.horizontal}, {"pos", c.pos},
            {"start", c.start}, {"end", c.end}, {"stage", c.stage}
        });
    }
    return jc;
}

json serializeRemnants(const std::vector<cutkernel::RemnantOut>& remnants) {
    json jr = json::array();
    jr.get_ref<json::array_t&>().reserve(remnants.size());
    for (const auto& r : remnants) {
        jr.push_back({{"x", r.x}, {"y", r.y}, {"w", r.w}, {"h", r.h}});
    }
    return jr;
}

json serializeResponse(const cutkernel::SolveResponse& res) {
    json j;
    j["schemaVersion"] = res.schemaVersion;
    j["status"] = res.status;
    j["elapsedMs"] = res.elapsedMs;
    j["exploredNodes"] = res.exploredNodes;
    j["beamWidthReached"] = res.beamWidthReached;
    if (!res.message.empty()) j["message"] = res.message;
    j["pieces"] = serializePieces(res.pieces);
    j["cuts"] = serializeCuts(res.cuts);
    j["remnants"] = serializeRemnants(res.remnants);
    return j;
}

json serializeMultiBinResponse(const cutkernel::MultiBinResponse& res) {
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
    if (!res.message.empty()) j["message"] = res.message;

    json ja = json::array();
    ja.get_ref<json::array_t&>().reserve(res.allocations.size());
    for (const auto& a : res.allocations) {
        ja.push_back({
            {"binId", a.binId},
            {"copyIndex", a.copyIndex},
            {"width", a.width},
            {"height", a.height},
            {"usedHeight", a.usedHeight},
            {"unitCost", a.unitCost},
            {"isRemnant", a.isRemnant},
            {"utilizationPct", a.utilizationPct},
            {"pieces", serializePieces(a.pieces)},
            {"cuts", serializeCuts(a.cuts)},
            {"remnants", serializeRemnants(a.remnants)}
        });
    }
    j["allocations"] = std::move(ja);
    return j;
}

struct UnifiedRequest {
    bool isMultiBin = false;
    bool streamIncumbents = false;
    cutkernel::SolveRequest single;
    cutkernel::MultiBinRequest multi;
};

struct UnifiedResponse {
    bool isMultiBin = false;
    cutkernel::SolveResponse single;
    cutkernel::MultiBinResponse multi;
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
        res.multi = req.multi.nonGuillotine
            ? cutkernel::orthogonal::solveMultiBin(req.multi)
            : cutkernel::solveMultiBin(req.multi);
    } else {
        res.single = req.single.nonGuillotine
            ? cutkernel::orthogonal::solve(req.single, cb)
            : cutkernel::guillotine::solve(req.single, cb);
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
        {"exploredNodes", 0},
        {"beamWidthReached", 0},
        {"message", message},
        {"pieces", json::array()},
        {"cuts", json::array()},
        {"remnants", json::array()}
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
            std::cout << "cutkernel_guillotine 1.0.0\n";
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
