#include "cutkernel/guillotine_solver.hpp"
#include <iostream>

int main() {
    cutkernel::SolveRequest req;
    auto res = cutkernel::guillotine::solve(req);
    std::cout << "stub status=" << res.status << "\n";
    return 0;
}
