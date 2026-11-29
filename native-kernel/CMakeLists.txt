cmake_minimum_required(VERSION 3.20)
project(CutKernel LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
    add_compile_options(/O2 /W3 /utf-8 /EHsc)
else()
    add_compile_options(-O3 -Wall -Wextra)
endif()

add_library(cutkernel_guillotine_lib STATIC
    src/guillotine/guillotine_solver.cpp
    src/guillotine/branching_scheme.cpp
    src/guillotine/beam_search.cpp
    src/guillotine/cut_extractor.cpp
)

target_include_directories(cutkernel_guillotine_lib PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party
)

add_executable(cutkernel_guillotine
    src/main_guillotine.cpp
)
target_link_libraries(cutkernel_guillotine PRIVATE cutkernel_guillotine_lib)

enable_testing()
add_executable(cutkernel_guillotine_tests
    tests/test_guillotine.cpp
)
target_link_libraries(cutkernel_guillotine_tests PRIVATE cutkernel_guillotine_lib)
add_test(NAME cutkernel_guillotine_tests COMMAND cutkernel_guillotine_tests)
