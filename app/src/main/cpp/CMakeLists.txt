cmake_minimum_required(VERSION 3.18.1)
project(bilispace LANGUAGES CXX ASM)

add_subdirectory(pico)

add_library(arcdanmaku_jni SHARED
    arcdanmaku_jni.cpp
    native/disparity/disparity_core.cpp
    native/disparity/vsync_scheduler.cpp
    native/route_a/route_a.cpp
    native/route_b/route_b.cpp
)
target_compile_features(arcdanmaku_jni PRIVATE cxx_std_20)
set_target_properties(arcdanmaku_jni PROPERTIES CXX_EXTENSIONS OFF)
target_compile_options(arcdanmaku_jni PRIVATE -O3 -Wall -Wextra -Werror)
target_include_directories(arcdanmaku_jni PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
target_link_libraries(arcdanmaku_jni PRIVATE m)
if(NOT ANDROID)
    # Both JNI libraries must be discoverable through a single java.library.path.
    set_target_properties(pico PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}")
    find_package(JNI REQUIRED)
    target_include_directories(arcdanmaku_jni PRIVATE ${JNI_INCLUDE_DIRS})
    if(CMAKE_SYSTEM_PROCESSOR STREQUAL "x86_64")
        target_compile_options(arcdanmaku_jni PRIVATE -mavx2 -mfma)
    endif()
endif()
