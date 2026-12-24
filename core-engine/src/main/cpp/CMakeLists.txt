cmake_minimum_required(VERSION 3.16)
project(jarvis_engine LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

add_library(jarvis-engine SHARED jarvis_engine.cpp)

target_compile_options(jarvis-engine PRIVATE
    -O3
    -flto=thin
    -fomit-frame-pointer
    -funroll-loops
    -march=armv8.2-a+fp16+dotprod
    -Wall
    -Wextra
    -Wno-unused-parameter
    -fno-exceptions
    -fno-rtti
)

target_link_options(jarvis-engine PRIVATE
    -flto=thin
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)

find_library(LOG_LIB log REQUIRED)
target_link_libraries(jarvis-engine PRIVATE ${LOG_LIB})
