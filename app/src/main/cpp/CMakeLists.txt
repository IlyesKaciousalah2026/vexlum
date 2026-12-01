cmake_minimum_required(VERSION 3.22.1)
project(poco_camera LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(poco_camera SHARED
        camera_probe.cpp
        jni_bridge.cpp
)

target_compile_options(poco_camera PRIVATE -Wall -Wextra -Wpedantic)

target_link_libraries(poco_camera
        camera2ndk
        mediandk
        log
)
target_link_options(poco_camera PRIVATE "-Wl,-z,max-page-size=16384")