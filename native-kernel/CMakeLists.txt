cmake_minimum_required(VERSION 3.20)
project(CutKernel LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

find_package(Threads REQUIRED)
include(CheckIPOSupported)
check_ipo_supported(RESULT CUTKERNEL_IPO_SUPPORTED OUTPUT CUTKERNEL_IPO_ERR)
if(CUTKERNEL_IPO_SUPPORTED)
    set(CMAKE_INTERPROCEDURAL_OPTIMIZATION_RELEASE ON)
    set(CMAKE_INTERPROCEDURAL_OPTIMIZATION_RELWITHDEBINFO ON)
    if(NOT CMAKE_BUILD_TYPE OR CMAKE_BUILD_TYPE STREQUAL "Release")
        set(CMAKE_INTERPROCEDURAL_OPTIMIZATION ON)
    endif()
endif()

if(MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
    add_compile_options(/O2 /W3 /utf-8 /EHsc)
else()
    add_compile_options(-O3 -Wall -Wextra)
endif()

add_library(cutkernel_guillotine_lib STATIC
    src/guillotine/guillotine_solver.cpp
    src/guillotine/multi_bin_solver.cpp
    src/guillotine/multi_bin_gdrr.cpp
    src/guillotine/branching_scheme.cpp
    src/guillotine/beam_search.cpp
    src/guillotine/greedy_refill.cpp
    src/guillotine/pocket_refill.cpp
    src/guillotine/native_primitives.cpp
    src/guillotine/cut_extractor.cpp
    src/orthogonal/orthogonal_solver.cpp
    src/orthogonal/orthogonal_exact.cpp
    src/orthogonal/orthogonal_multi_bin.cpp
)

target_include_directories(cutkernel_guillotine_lib PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party
)
target_link_libraries(cutkernel_guillotine_lib PUBLIC Threads::Threads)

add_executable(cutkernel_guillotine
    src/main_guillotine.cpp
)
target_link_libraries(cutkernel_guillotine PRIVATE cutkernel_guillotine_lib)

add_library(clipper2_lib STATIC
    third_party/clipper2/src/clipper.engine.cpp
    third_party/clipper2/src/clipper.offset.cpp
    third_party/clipper2/src/clipper.rectclip.cpp
    third_party/clipper2/src/clipper.triangulation.cpp
)
target_include_directories(clipper2_lib PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/clipper2/include
)

add_library(cutkernel_irregular_lib STATIC
    src/irregular/geometry_ops.cpp
    src/irregular/cde_proxy.cpp
    src/irregular/nfp_engine.cpp
    src/irregular/nfp_cache.cpp
    src/irregular/gls_compactor.cpp
    src/irregular/sparrow_compactor.cpp
    src/irregular/strip_compactor.cpp
    src/irregular/strip_polish.cpp
    src/irregular/strip_ils.cpp
    src/irregular/strip_tiling.cpp
    src/irregular/irregular_refine.cpp
    src/irregular/irregular_primitives.cpp
    src/irregular/laser_primitives.cpp
    src/irregular/irregular_ga.cpp
    src/irregular/irregular_solver.cpp
    src/irregular/multi_bin_irregular.cpp
)
target_include_directories(cutkernel_irregular_lib PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party
)
target_link_libraries(cutkernel_irregular_lib PUBLIC clipper2_lib Threads::Threads)

add_executable(cutkernel_irregular
    src/main_irregular.cpp
)
target_link_libraries(cutkernel_irregular PRIVATE cutkernel_irregular_lib)

enable_testing()
add_executable(cutkernel_guillotine_tests
    tests/test_guillotine.cpp
)
target_link_libraries(cutkernel_guillotine_tests PRIVATE cutkernel_guillotine_lib)
add_test(NAME cutkernel_guillotine_tests COMMAND cutkernel_guillotine_tests)

add_executable(cutkernel_irregular_tests
    tests/test_irregular.cpp
)
target_link_libraries(cutkernel_irregular_tests PRIVATE cutkernel_irregular_lib)
add_test(NAME cutkernel_irregular_tests COMMAND cutkernel_irregular_tests)

add_executable(cutkernel_multibin_tests
    tests/test_multi_bin.cpp
)
target_link_libraries(cutkernel_multibin_tests PRIVATE cutkernel_guillotine_lib)
add_test(NAME cutkernel_multibin_tests COMMAND cutkernel_multibin_tests)

add_executable(cutkernel_multibin_irregular_tests
    tests/test_multi_bin_irregular.cpp
)
target_link_libraries(cutkernel_multibin_irregular_tests PRIVATE cutkernel_irregular_lib)
add_test(NAME cutkernel_multibin_irregular_tests COMMAND cutkernel_multibin_irregular_tests)

add_executable(cutkernel_orthogonal_tests
    tests/test_orthogonal.cpp
)
target_link_libraries(cutkernel_orthogonal_tests PRIVATE cutkernel_guillotine_lib)
add_test(NAME cutkernel_orthogonal_tests COMMAND cutkernel_orthogonal_tests)
