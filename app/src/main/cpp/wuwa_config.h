// wuwa_config.h —— JNI 桥与安装线程共享的配置路径
//
// 之前两份 .cpp 各自在匿名 namespace 里定义同名全局变量，属于两套互不相干的
// 对象：JNI 写进 bridge 那份，安装线程读 installer 那份，g_paths_ready 永远为 0，
// 安装线程只会空转。这里统一成一份定义（hook_bridge.cpp）+ extern 声明。
#pragma once

#include <atomic>

// JNI 直接写入的 5 个路径
extern char g_statePath[512];
extern char g_flagPath[512];
extern char g_modePath[512];
extern char g_native120Path[512];
extern char g_targetFpsPath[512];

// 由 g_statePath 所在目录派生的开关文件
extern char g_antiFadePath[512];
extern char g_antiFadeGlobalPath[512];
extern char g_hideUidPath[512];
extern char g_currentCharPath[512];
extern char g_charListPath[512];

// 路径是否就绪 / 协作式停止标志
extern std::atomic<int> g_paths_ready;
extern std::atomic<int> g_stop;
