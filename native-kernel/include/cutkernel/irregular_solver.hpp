#pragma once

#include "cutkernel/irregular_protocol.hpp"
#include "cutkernel/solve_progress.hpp"

namespace cutkernel::irregular {

/**
 * Solve a 2D irregular/contour nesting problem within timeLimitMs.
 */
IrregularResponse solve(const IrregularRequest& req);
IrregularResponse solve(const IrregularRequest& req, cutkernel::IncumbentCallback onIncumbent);

} // namespace cutkernel::irregular
