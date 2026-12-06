#pragma once

#include "cutkernel/solve_progress.hpp"
#include "nlohmann/json.hpp"

#include <cmath>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>

namespace cutkernel {

template <typename T>
inline T jsonOpt(const nlohmann::json& j, const char* key, const T& def) {
    auto it = j.find(key);
    if (it == j.end() || it->is_null()) {
        return def;
    }
    return it->get<T>();
}

inline double jsonOptFinite(const nlohmann::json& j, const char* key, double def) {
    double v = jsonOpt<double>(j, key, def);
    if (!std::isfinite(v)) {
        throw std::invalid_argument(std::string("Non-finite numeric value for key '") + key + "'");
    }
    return v;
}

inline bool isMultiBinRequestJson(const nlohmann::json& j) {
    auto it = j.find("bins");
    return it != j.end() && it->is_array() && !it->empty();
}

inline void writeNdjsonLine(std::mutex& mtx, const nlohmann::json& payload) {
    std::lock_guard<std::mutex> lk(mtx);
    std::cout << payload.dump() << "\n";
    std::cout.flush();
    std::fflush(stdout);
}

inline IncumbentCallback makeStdoutIncumbentEmitter(std::mutex& mtx) {
    return [&mtx](const IncumbentEvent& ev) {
        nlohmann::json j = {
            {"event", "incumbent"},
            {"elapsedMs", ev.elapsedMs},
            {"placedCount", ev.placedCount},
            {"usedLengthMm", ev.usedLengthMm},
            {"utilizationPct", ev.utilizationPct}
        };
        writeNdjsonLine(mtx, j);
    };
}

template <typename ParseFn, typename SolveFn, typename SerializeFn, typename ErrorFn>
inline int runDaemonLoop(ParseFn&& parseReq,
                         SolveFn&& solveReq,
                         SerializeFn&& serializeResp,
                         ErrorFn&& makeErrorJson) {
    std::mutex outMtx;
    writeNdjsonLine(outMtx, {{"event", "ready"}});
    std::string line;
    while (std::getline(std::cin, line)) {
        size_t first = line.find_first_not_of(" \t\r\n");
        if (first == std::string::npos) {
            continue;
        }
        size_t last = line.find_last_not_of(" \t\r\n");
        std::string trimmed = line.substr(first, last - first + 1);

        bool streamIncumbents = false;
        try {
            auto j = nlohmann::json::parse(trimmed);
            if (j.is_object()) {
                auto mbIt = j.find("multiBin");
                bool isMulti = (mbIt != j.end() && mbIt->is_boolean() && mbIt->get<bool>())
                            || (j.contains("bins") && j["bins"].is_array());
                if (!isMulti) {
                    auto siIt = j.find("streamIncumbents");
                    if (siIt != j.end() && siIt->is_boolean()) {
                        streamIncumbents = siIt->get<bool>();
                    }
                }
                auto cmdIt = j.find("cmd");
                if (cmdIt != j.end() && cmdIt->is_string()) {
                    const std::string cmd = cmdIt->get<std::string>();
                    if (cmd == "shutdown") {
                        return 0;
                    }
                    if (cmd == "ping") {
                        writeNdjsonLine(outMtx, {{"event", "pong"}});
                        continue;
                    }
                }
            }
            auto req = parseReq(j);
            streamIncumbents = req.streamIncumbents;
            auto onIncumbent = streamIncumbents ? makeStdoutIncumbentEmitter(outMtx) : IncumbentCallback{};
            auto res = solveReq(req, onIncumbent);
            auto respJson = serializeResp(res);
            if (streamIncumbents) {
                writeNdjsonLine(outMtx, {{"event", "final"}, {"response", std::move(respJson)}});
            } else {
                writeNdjsonLine(outMtx, respJson);
            }
        } catch (const std::exception& ex) {
            auto errJson = makeErrorJson(std::string("Protocol error: ") + ex.what());
            if (streamIncumbents) {
                writeNdjsonLine(outMtx, {{"event", "final"}, {"response", std::move(errJson)}});
            } else {
                writeNdjsonLine(outMtx, errJson);
            }
        }
    }
    return 0;
}

template <typename ParseReqFn, typename SolveFn, typename SerializeResFn, typename MakeErrFn>
inline int runSolverCli(int argc, char** argv,
                        const char* versionString,
                        ParseReqFn&& parseRequest,
                        SolveFn&& solve,
                        SerializeResFn&& serializeResponse,
                        MakeErrFn&& makeErrorJson) {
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
            std::cout << versionString << "\n";
            return 0;
        }
    }

    if (daemonMode) {
        return runDaemonLoop(parseRequest, solve, serializeResponse, makeErrorJson);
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

        auto jReq = nlohmann::json::parse(rawInput);
        auto req = parseRequest(jReq);
        std::mutex outMtx;
        auto cb = (req.streamIncumbents && outputPath.empty())
            ? makeStdoutIncumbentEmitter(outMtx)
            : IncumbentCallback{};
        auto res = solve(req, cb);
        auto respJson = serializeResponse(res);

        if (!outputPath.empty()) {
            std::ofstream ofs(outputPath, std::ios::binary | std::ios::trunc);
            if (!ofs) {
                std::cerr << "Cannot write output file: " << outputPath << "\n";
                return 3;
            }
            ofs << respJson.dump() << "\n";
        } else if (req.streamIncumbents) {
            writeNdjsonLine(outMtx, {{"event", "final"}, {"response", std::move(respJson)}});
        } else {
            writeNdjsonLine(outMtx, respJson);
        }
        return 0;
    } catch (const std::exception& ex) {
        auto err = makeErrorJson(std::string("Protocol error: ") + ex.what());
        if (!outputPath.empty()) {
            std::ofstream ofs(outputPath, std::ios::binary | std::ios::trunc);
            if (ofs) ofs << err.dump() << "\n";
        } else {
            std::cout << err.dump() << "\n" << std::flush;
        }
        return 1;
    }
}

} // namespace cutkernel
