#include "cutkernel/guillotine_solver.hpp"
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
    req.commonEdgeBonus = jsonOpt<double>(j, "commonEdgeBonus", 0.0);
    if (j.contains("maxStages") && !j["maxStages"].is_null()) {
        req.maxStages = j["maxStages"].get<int>();
    }
    req.minReusableW = jsonOpt<int64_t>(j, "minReusableW", int64_t{0});
    req.minReusableH = jsonOpt<int64_t>(j, "minReusableH", int64_t{0});

    if (j.contains("defects") && j["defects"].is_array()) {
        for (const auto& jd : j["defects"]) {
            cutkernel::DefectBox d;
            d.id = jsonOpt<int>(jd, "id", 0);
            d.x = jsonOpt<int64_t>(jd, "x", int64_t{0});
            d.y = jsonOpt<int64_t>(jd, "y", int64_t{0});
            d.w = jsonOpt<int64_t>(jd, "w", int64_t{0});
            d.h = jsonOpt<int64_t>(jd, "h", int64_t{0});
            req.defects.push_back(d);
        }
    }

    if (j.contains("itemTypes") && j["itemTypes"].is_array()) {
        for (const auto& ji : j["itemTypes"]) {
            cutkernel::ItemTypeSpec it;
            it.typeId = jsonOpt<int>(ji, "typeId", 0);
            it.w = jsonOpt<int64_t>(ji, "w", int64_t{0});
            it.h = jsonOpt<int64_t>(ji, "h", int64_t{0});
            it.qty = jsonOpt<int>(ji, "qty", 0);
            it.allowRotation = jsonOpt<bool>(ji, "allowRotation", false);
            it.minX = jsonOpt<int64_t>(ji, "minX", int64_t{0});
            it.maxX = jsonOpt<int64_t>(ji, "maxX", req.rollW);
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
            parseRequest,
            [](const cutkernel::SolveRequest& req, const cutkernel::IncumbentCallback& cb) {
                return cutkernel::guillotine::solve(req, cb);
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
        auto res = cutkernel::guillotine::solve(req, cb);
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
