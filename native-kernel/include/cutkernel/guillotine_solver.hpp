#pragma once

#include "cutkernel/protocol.hpp"
#include "cutkernel/solve_progress.hpp"

namespace cutkernel::guillotine {

/**
 * Solve a 2D rectangular guillotine cutting problem within timeLimitMs.
 */
SolveResponse solve(const SolveRequest& req);
SolveResponse solve(const SolveRequest& req, cutkernel::IncumbentCallback onIncumbent);

} // namespace cutkernel::guillotine
