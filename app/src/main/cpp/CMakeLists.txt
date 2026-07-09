cmake_minimum_required(VERSION 3.22.1)
project(supercamera LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(supercamera SHARED
        native_tracker.cpp)

# arm64-v8a mandates NEON, so we can enable the intrinsics unconditionally for
# this ABI. -O3/-ffast-math are already inherited from the Gradle cppFlags.
target_compile_options(supercamera PRIVATE
        -Wall
        -ftree-vectorize
        -funroll-loops)

find_library(log-lib log)
target_link_libraries(supercamera ${log-lib})
