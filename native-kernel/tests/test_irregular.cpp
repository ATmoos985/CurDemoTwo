#include "cutkernel/irregular_solver.hpp"
#include "clipper2/clipper.h"
#include <iostream>

int main() {
    cutkernel::irregular::IrregularRequest req;
    auto res = cutkernel::irregular::solve(req);
    Clipper2Lib::Path64 p = { {0, 0}, {100, 0}, {100, 100}, {0, 100} };
    double area = Clipper2Lib::Area(p);
    std::cout << "irregular stub status=" << res.status << " clipper2_area=" << area << "\n";
    return 0;
}
