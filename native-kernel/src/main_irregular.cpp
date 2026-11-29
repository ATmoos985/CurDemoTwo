#include "cutkernel/irregular_solver.hpp"
#include "cutkernel/daemon_loop.hpp"
#include "nlohmann/json.hpp"

#include <fstream>
#include <iostream>
#include <mutex>
#include <sstream>
#include <string>

using json = nlohmann::json;
using cutkernel::jsonOpt;

namespace {

std::vector<cutkernel::irregular::Point2D> parsePoints(const json& arr) {
    std::vector<cutkernel::irregular::Point2D> pts;
    if (!arr.is_array()) return pts;
    pts.reserve(arr.size());
    for (const auto& jp : arr) {
        cutkernel::irregular::Point2D p;
        p.x = jsonOpt<double>(jp, "x", 0.0);
        p.y = jsonOpt<double>(jp, "y", 0.0);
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

cutkernel::irregular::IrregularRequest parseRequest(const json& j) {
    cutkernel::irregular::IrregularRequest req;
    req.schemaVersion = jsonOpt<std::string>(j, "schemaVersion", "1");
    req.mode = jsonOpt<std::string>(j, "mode", "KNAPSACK");
    req.timeLimitMs = jsonOpt<int64_t>(j, "timeLimitMs", int64_t{3000});
    req.threads = jsonOpt<int>(j, "threads", 0);
    req.streamIncumbents = jsonOpt<bool>(j, "streamIncumbents", false);
    req.stagnationMs = jsonOpt<int64_t>(j, "stagnationMs", int64_t{0});

    req.materialWidth = jsonOpt<double>(j, "materialWidth", 0.0);
    req.materialHeight = jsonOpt<double>(j, "materialHeight", 0.0);
    if (j.contains("materialOuter") && !j["materialOuter"].is_null()) {
        req.materialOuter = parsePoints(j["materialOuter"]);
    }
    if (j.contains("materialHoles") && !j["materialHoles"].is_null()) {
        req.materialHoles = parseRings(j["materialHoles"]);
    }

    req.trimLeft = jsonOpt<double>(j, "trimLeft", 0.0);
    req.trimRight = jsonOpt<double>(j, "trimRight", 0.0);
    req.trimTop = jsonOpt<double>(j, "trimTop", 0.0);
    req.trimBottom = jsonOpt<double>(j, "trimBottom", 0.0);
    req.pieceGap = jsonOpt<double>(j, "pieceGap", 0.0);
    req.kerf = jsonOpt<double>(j, "kerf", 0.0);
    req.commonEdgeBonus = jsonOpt<double>(j, "commonEdgeBonus", 0.0);
    req.preferRight = jsonOpt<bool>(j, "preferRight", false);
    req.preferBottom = jsonOpt<bool>(j, "preferBottom", false);
    req.leadInMm = jsonOpt<double>(j, "leadInMm", 0.0);
    req.thermalSpreadRadiusMm = jsonOpt<double>(j, "thermalSpreadRadiusMm", 0.0);
    req.thermalPenaltyWeight = jsonOpt<double>(j, "thermalPenaltyWeight", 0.0);
    req.microJointMinEdgeMm = jsonOpt<double>(j, "microJointMinEdgeMm", 0.0);

    if (j.contains("exclusions") && j["exclusions"].is_array()) {
        for (const auto& je : j["exclusions"]) {
            cutkernel::irregular::ExclusionPoly ex;
            ex.id = jsonOpt<int>(je, "id", 0);
            if (je.contains("outer") && !je["outer"].is_null()) {
                ex.outer = parsePoints(je["outer"]);
            }
            req.exclusions.push_back(std::move(ex));
        }
    }

    if (j.contains("itemTypes") && j["itemTypes"].is_array()) {
        for (const auto& ji : j["itemTypes"]) {
            cutkernel::irregular::IrregularItemType it;
            it.typeId = jsonOpt<int>(ji, "typeId", 0);
            it.qty = jsonOpt<int>(ji, "qty", 0);
            it.netArea = jsonOpt<double>(ji, "netArea", 0.0);
            it.minX = jsonOpt<double>(ji, "minX", 0.0);
            it.maxX = jsonOpt<double>(ji, "maxX", req.materialWidth);
            it.useExplicitHardDefects = jsonOpt<bool>(ji, "useExplicitHardDefects", false);
            if (ji.contains("hardDefectIds") && ji["hardDefectIds"].is_array()) {
                for (const auto& hid : ji["hardDefectIds"]) {
                    it.hardDefectIds.push_back(hid.get<int>());
                }
            }
            it.patternMatchX = jsonOpt<bool>(ji, "patternMatchX", false);
            it.patternMatchY = jsonOpt<bool>(ji, "patternMatchY", false);
            it.patternPeriodX = jsonOpt<double>(ji, "patternPeriodX", 0.0);
            it.patternPeriodY = jsonOpt<double>(ji, "patternPeriodY", 0.0);
            it.patternPhaseX = jsonOpt<double>(ji, "patternPhaseX", 0.0);
            it.patternPhaseY = jsonOpt<double>(ji, "patternPhaseY", 0.0);
            it.patternTolerance = jsonOpt<double>(ji, "patternTolerance", 1.0);
            it.orientationGroupId = jsonOpt<std::string>(ji, "orientationGroupId", "");
            it.kitGroupId = jsonOpt<std::string>(ji, "kitGroupId", "");
            it.kitRatio = std::max(1, jsonOpt<int>(ji, "kitRatio", 1));

            if (ji.contains("orientations") && ji["orientations"].is_array()) {
                for (const auto& jo : ji["orientations"]) {
                    cutkernel::irregular::OrientationSpec ori;
                    ori.angleDeg = jsonOpt<int>(jo, "angleDeg", 0);
                    ori.width = jsonOpt<double>(jo, "width", 0.0);
                    ori.height = jsonOpt<double>(jo, "height", 0.0);
                    if (jo.contains("outer") && !jo["outer"].is_null()) {
                        ori.outer = parsePoints(jo["outer"]);
                    }
                    if (jo.contains("holes") && !jo["holes"].is_null()) {
                        ori.holes = parseRings(jo["holes"]);
                    }
                    ori.anchorX = jsonOpt<double>(jo, "anchorX", 0.0);
                    ori.anchorY = jsonOpt<double>(jo, "anchorY", 0.0);
                    it.orientations.push_back(std::move(ori));
                }
            }
            req.itemTypes.push_back(std::move(it));
        }
    }
    return req;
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

    json jp = json::array();
    for (const auto& p : res.placements) {
        jp.push_back({
            {"typeId", p.typeId},
            {"x", p.x},
            {"y", p.y},
            {"angleDeg", p.angleDeg}
        });
    }
    j["placements"] = std::move(jp);
    return j;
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
            parseRequest,
            [](const cutkernel::irregular::IrregularRequest& req, const cutkernel::IncumbentCallback& cb) {
                return cutkernel::irregular::solve(req, cb);
            },
            serializeResponse,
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
        auto req = parseRequest(jReq);
        std::mutex outMtx;
        auto cb = (req.streamIncumbents && outputPath.empty())
            ? cutkernel::makeStdoutIncumbentEmitter(outMtx)
            : cutkernel::IncumbentCallback{};
        auto res = cutkernel::irregular::solve(req, cb);
        auto respJson = serializeResponse(res);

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
