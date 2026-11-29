#pragma once

#include "cutkernel/irregular_protocol.hpp"

namespace cutkernel::irregular {

/**
 * Solve a 2D irregular/contour nesting problem within timeLimitMs.
 */
IrregularResponse solve(const IrregularRequest& req);

} // namespace cutkernel::irregular
