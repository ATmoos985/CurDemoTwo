#include "cutkernel/irregular_solver.hpp"
#include "nlohmann/json.hpp"

#include <fstream>
#include <iostream>
#include <sstream>
#include <string>

using json = nlohmann::json;

namespace {

std::vector<cutkernel::irregular::Point2D> parsePoints(const json& arr) {
    std::vector<cutkernel::irregular::Point2D> pts;
    if (!arr.is_array()) return pts;
    pts.reserve(arr.size());
    for (const auto& jp : arr) {
        cutkernel::irregular::Point2D p;
        p.x = jp.value("x", 0.0);
        p.y = jp.value("y", 0.0);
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
    req.schemaVersion = j.value("schemaVersion", "1");
    req.mode = j.value("mode", "KNAPSACK");
    req.timeLimitMs = j.value("timeLimitMs", int64_t{3000});
    req.threads = j.value("threads", 0);

    req.materialWidth = j.value("materialWidth", 0.0);
    req.materialHeight = j.value("materialHeight", 0.0);
    if (j.contains("materialOuter")) {
        req.materialOuter = parsePoints(j["materialOuter"]);
    }
    if (j.contains("materialHoles")) {
        req.materialHoles = parseRings(j["materialHoles"]);
    }

    req.pieceGap = j.value("pieceGap", 0.0);
    req.kerf = j.value("kerf", 0.0);
    req.preferRight = j.value("preferRight", false);
    req.preferBottom = j.value("preferBottom", false);

    if (j.contains("exclusions") && j["exclusions"].is_array()) {
        for (const auto& je : j["exclusions"]) {
            cutkernel::irregular::ExclusionPoly ex;
            ex.id = je.value("id", 0);
            if (je.contains("outer")) {
                ex.outer = parsePoints(je["outer"]);
            }
            req.exclusions.push_back(std::move(ex));
        }
    }

    if (j.contains("itemTypes") && j["itemTypes"].is_array()) {
        for (const auto& ji : j["itemTypes"]) {
            cutkernel::irregular::IrregularItemType it;
            it.typeId = ji.value("typeId", 0);
            it.qty = ji.value("qty", 0);
            it.netArea = ji.value("netArea", 0.0);
            it.minX = ji.value("minX", 0.0);
            it.maxX = ji.value("maxX", req.materialWidth);
            it.useExplicitHardDefects = ji.value("useExplicitHardDefects", false);
            if (ji.contains("hardDefectIds") && ji["hardDefectIds"].is_array()) {
                for (const auto& hid : ji["hardDefectIds"]) {
                    it.hardDefectIds.push_back(hid.get<int>());
                }
            }
            it.patternMatchX = ji.value("patternMatchX", false);
            it.patternMatchY = ji.value("patternMatchY", false);
            it.patternPeriodX = ji.value("patternPeriodX", 0.0);
            it.patternPeriodY = ji.value("patternPeriodY", 0.0);
            it.patternPhaseX = ji.value("patternPhaseX", 0.0);
            it.patternPhaseY = ji.value("patternPhaseY", 0.0);
            it.patternTolerance = ji.value("patternTolerance", 1.0);

            if (ji.contains("orientations") && ji["orientations"].is_array()) {
                for (const auto& jo : ji["orientations"]) {
                    cutkernel::irregular::OrientationSpec ori;
                    ori.angleDeg = jo.value("angleDeg", 0);
                    ori.width = jo.value("width", 0.0);
                    ori.height = jo.value("height", 0.0);
                    if (jo.contains("outer")) {
                        ori.outer = parsePoints(jo["outer"]);
                    }
                    if (jo.contains("holes")) {
                        ori.holes = parseRings(jo["holes"]);
                    }
                    ori.anchorX = jo.value("anchorX", 0.0);
                    ori.anchorY = jo.value("anchorY", 0.0);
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

} // namespace

int main(int argc, char** argv) {
    std::string inputPath;
    std::string outputPath;
    for (int i = 1; i < argc; ++i) {
        std::string arg = argv[i];
        if ((arg == "--input" || arg == "-i") && i + 1 < argc) {
            inputPath = argv[++i];
        } else if ((arg == "--output" || arg == "-o") && i + 1 < argc) {
            outputPath = argv[++i];
        } else if (arg == "--version") {
            std::cout << "cutkernel_irregular 1.0.0\n";
            return 0;
        }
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
        auto res = cutkernel::irregular::solve(req);
        std::string rawOut = serializeResponse(res).dump();

        if (!outputPath.empty()) {
            std::ofstream ofs(outputPath, std::ios::binary | std::ios::trunc);
            if (!ofs) {
                std::cerr << "Cannot write output file: " << outputPath << "\n";
                return 3;
            }
            ofs << rawOut << "\n";
        } else {
            std::cout << rawOut << "\n";
        }
        return 0;
    } catch (const std::exception& ex) {
        json err = {
            {"schemaVersion", "1"},
            {"status", "NO_SOLUTION"},
            {"elapsedMs", 0},
            {"exploredStates", 0},
            {"sanitizedPartsCount", 0},
            {"usedLengthMm", 0.0},
            {"message", std::string("Protocol error: ") + ex.what()},
            {"placements", json::array()}
        };
        if (!outputPath.empty()) {
            std::ofstream ofs(outputPath, std::ios::binary | std::ios::trunc);
            if (ofs) ofs << err.dump() << "\n";
        } else {
            std::cout << err.dump() << "\n";
        }
        return 1;
    }
}
