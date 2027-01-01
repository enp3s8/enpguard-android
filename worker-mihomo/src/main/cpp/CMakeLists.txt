# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.22.1)
project(enpguard_mihomo_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(JNILIBS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")

add_library(mihomo_bridge SHARED IMPORTED)
set_target_properties(mihomo_bridge PROPERTIES
    IMPORTED_LOCATION "${JNILIBS_DIR}/libmihomo_bridge.so"
)

add_library(mihomo_jni SHARED mihomo_jni.cpp)

target_link_libraries(mihomo_jni PRIVATE mihomo_bridge log)
target_link_options(mihomo_jni PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
