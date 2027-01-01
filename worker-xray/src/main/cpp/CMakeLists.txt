# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.22.1)
project(enpguard_xray_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(JNILIBS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")
set(HEV_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/hev-socks5-tunnel/src")

add_library(xray_bridge SHARED IMPORTED)
set_target_properties(xray_bridge PROPERTIES
    IMPORTED_LOCATION "${JNILIBS_DIR}/libxray_bridge.so"
)

add_library(hev_socks5_tunnel SHARED IMPORTED)
set_target_properties(hev_socks5_tunnel PROPERTIES
    IMPORTED_LOCATION "${JNILIBS_DIR}/libhev_socks5_tunnel.so"
)

add_library(xray_jni SHARED xray_jni.cpp)

target_include_directories(xray_jni PRIVATE "${HEV_INCLUDE_DIR}")
target_link_libraries(xray_jni PRIVATE xray_bridge hev_socks5_tunnel log)
target_link_options(xray_jni PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
