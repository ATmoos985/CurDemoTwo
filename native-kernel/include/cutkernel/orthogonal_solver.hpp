#pragma once

#include "cutkernel/multi_bin_protocol.hpp"
#include "cutkernel/protocol.hpp"
#include "cutkernel/solve_progress.hpp"

namespace cutkernel::orthogonal {

SolveResponse solve(const SolveRequest& req, IncumbentCallback onIncumbent = {});
MultiBinResponse solveMultiBin(const MultiBinRequest& req);

} // namespace cutkernel::orthogonal
