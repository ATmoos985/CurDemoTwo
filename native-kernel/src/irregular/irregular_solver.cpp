#include "cutkernel/irregular_solver.hpp"

namespace cutkernel::irregular {

IrregularResponse solve(const IrregularRequest& req) {
    IrregularResponse res;
    res.schemaVersion = req.schemaVersion;
    res.status = "NO_SOLUTION";
    res.message = "cutkernel-irregular stub";
    return res;
}

} // namespace cutkernel::irregular
