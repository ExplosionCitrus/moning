cmake_minimum_required(VERSION 3.22)
project(wuwa_hook CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 引擎 + JNI 桥合成一个 so（对标 libwuwa_hook.so）
add_library(wuwa_hook SHARED
    hook_engine.cpp
    hook_bridge.cpp
)
target_compile_options(wuwa_hook PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(wuwa_hook PRIVATE -Wl,--gc-sections -Wl,-soname,libwuwa_hook.so)
find_library(log-lib log)
find_library(android-lib android)
target_link_libraries(wuwa_hook ${log-lib} ${android-lib} pthread dl)
