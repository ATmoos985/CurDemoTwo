#include "cutkernel/guillotine_solver.hpp"

namespace cutkernel::guillotine {

SolveResponse solve(const SolveRequest& req) {
    SolveResponse res;
    res.schemaVersion = req.schemaVersion;
    res.status = "NO_SOLUTION";
    res.message = "cutkernel-guillotine stub";
    return res;
}

} // namespace cutkernel::guillotine
