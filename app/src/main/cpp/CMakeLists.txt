cmake_minimum_required(VERSION 3.22)
project(wuwa_hook CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 引擎（公开源码 And64InlineHook）+ JNI 桥 + 逆向还原安装器 + UE 反射层 + 登录链路
add_library(wuwa_hook SHARED
    And64InlineHook.cpp
    hook_bridge.cpp
    wuwa_hook_installer.cpp
    wuwa_ue_reflection.cpp
    wuwa_login_chain.cpp
)
target_compile_options(wuwa_hook PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(wuwa_hook PRIVATE -Wl,--gc-sections -Wl,-soname,libwuwa_hook.so)
find_library(log-lib log)
find_library(android-lib android)
# Android 上 pthread/dl 都在 libc，不能显式 -lpthread（NDK 无该库文件）
target_link_libraries(wuwa_hook ${log-lib} ${android-lib})
