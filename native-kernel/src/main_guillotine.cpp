#include "cutkernel/guillotine_solver.hpp"
#include "nlohmann/json.hpp"

#include <fstream>
#include <iostream>
#include <sstream>
#include <string>

using json = nlohmann::json;

namespace {

cutkernel::SolveRequest parseRequest(const json& j) {
    cutkernel::SolveRequest req;
    req.schemaVersion = j.value("schemaVersion", "1");
    req.timeLimitMs = j.value("timeLimitMs", int64_t{3000});
    req.threads = j.value("threads", 0);
    req.rollW = j.value("rollW", int64_t{0});
    req.rollH = j.value("rollH", int64_t{0});
    req.horizontalFirst = j.value("horizontalFirst", true);
    req.continuesAfterRegion = j.value("continuesAfterRegion", false);
    req.rightOrigin = j.value("rightOrigin", false);
    req.mirrorY = j.value("mirrorY", false);
    req.trimStart = j.value("trimStart", int64_t{0});
    req.physicalRollH = j.value("physicalRollH", req.rollH + req.trimStart);
    req.kerf = j.value("kerf", int64_t{0});
    req.pieceGap = j.value("pieceGap", int64_t{0});
    if (j.contains("maxStages") && !j["maxStages"].is_null()) {
        req.maxStages = j["maxStages"].get<int>();
    }
    req.minReusableW = j.value("minReusableW", int64_t{0});
    req.minReusableH = j.value("minReusableH", int64_t{0});

    if (j.contains("defects") && j["defects"].is_array()) {
        for (const auto& jd : j["defects"]) {
            cutkernel::DefectBox d;
            d.id = jd.value("id", 0);
            d.x = jd.value("x", int64_t{0});
            d.y = jd.value("y", int64_t{0});
            d.w = jd.value("w", int64_t{0});
            d.h = jd.value("h", int64_t{0});
            req.defects.push_back(d);
        }
    }

    if (j.contains("itemTypes") && j["itemTypes"].is_array()) {
        for (const auto& ji : j["itemTypes"]) {
            cutkernel::ItemTypeSpec it;
            it.typeId = ji.value("typeId", 0);
            it.w = ji.value("w", int64_t{0});
            it.h = ji.value("h", int64_t{0});
            it.qty = ji.value("qty", 0);
            it.allowRotation = ji.value("allowRotation", false);
            it.minX = ji.value("minX", int64_t{0});
            it.maxX = ji.value("maxX", req.rollW);
            it.useExplicitHardDefects = ji.value("useExplicitHardDefects", false);
            if (ji.contains("hardDefectIds") && ji["hardDefectIds"].is_array()) {
                for (const auto& hid : ji["hardDefectIds"]) {
                    it.hardDefectIds.push_back(hid.get<int>());
                }
            }
            it.patternMatchX = ji.value("patternMatchX", false);
            it.patternMatchY = ji.value("patternMatchY", false);
            it.patternPeriodX = ji.value("patternPeriodX", int64_t{0});
            it.patternPeriodY = ji.value("patternPeriodY", int64_t{0});
            it.patternPhaseX = ji.value("patternPhaseX", int64_t{0});
            it.patternPhaseY = ji.value("patternPhaseY", int64_t{0});
            it.patternAnchorX0 = ji.value("patternAnchorX0", int64_t{0});
            it.patternAnchorY0 = ji.value("patternAnchorY0", int64_t{0});
            it.patternAnchorX90 = ji.value("patternAnchorX90", int64_t{0});
            it.patternAnchorY90 = ji.value("patternAnchorY90", int64_t{0});
            it.patternTolerance = ji.value("patternTolerance", int64_t{10});
            req.itemTypes.push_back(std::move(it));
        }
    }
    return req;
}

json serializeResponse(const cutkernel::SolveResponse& res) {
    json j;
    j["schemaVersion"] = res.schemaVersion;
    j["status"] = res.status;
    j["elapsedMs"] = res.elapsedMs;
    j["exploredNodes"] = res.exploredNodes;
    j["beamWidthReached"] = res.beamWidthReached;
    if (!res.message.empty()) {
        j["message"] = res.message;
    }

    json jp = json::array();
    for (const auto& p : res.pieces) {
        jp.push_back({
            {"typeId", p.typeId},
            {"x", p.x},
            {"y", p.y},
            {"w", p.w},
            {"h", p.h},
            {"rotated", p.rotated}
        });
    }
    j["pieces"] = std::move(jp);

    json jc = json::array();
    for (const auto& c : res.cuts) {
        jc.push_back({
            {"horizontal", c.horizontal},
            {"pos", c.pos},
            {"start", c.start},
            {"end", c.end},
            {"stage", c.stage}
        });
    }
    j["cuts"] = std::move(jc);

    json jr = json::array();
    for (const auto& r : res.remnants) {
        jr.push_back({
            {"x", r.x},
            {"y", r.y},
            {"w", r.w},
            {"h", r.h}
        });
    }
    j["remnants"] = std::move(jr);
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
            std::cout << "cutkernel_guillotine 1.0.0\n";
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
        auto res = cutkernel::guillotine::solve(req);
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
            {"exploredNodes", 0},
            {"beamWidthReached", 0},
            {"message", std::string("Protocol error: ") + ex.what()},
            {"pieces", json::array()},
            {"cuts", json::array()},
            {"remnants", json::array()}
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
