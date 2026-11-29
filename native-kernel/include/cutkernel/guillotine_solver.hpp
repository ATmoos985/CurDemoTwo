#pragma once

#include "cutkernel/protocol.hpp"

namespace cutkernel::guillotine {

/**
 * Solve a 2D rectangular guillotine cutting problem within timeLimitMs.
 */
SolveResponse solve(const SolveRequest& req);

} // namespace cutkernel::guillotine
