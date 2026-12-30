// hook_bridge.cpp —— JNI 桥层 + 配置路径定义
//
//   Java_com_momodening_mc_hook_NativeBridge_nativeSetConfigPaths
//       (JNIEnv*, jobject, jstring state, jstring flag, jstring mode,
//        jstring native120, jstring targetFps)
//       → 存 5 个全局路径 → 按 state 所在目录派生开关文件 → 起安装线程
//   Java_com_momodening_mc_hook_NativeBridge_nativeShutdown → 置停止标志
//
// 路径全局变量定义在本文件，安装线程通过 wuwa_config.h 的 extern 声明共用同一份。
#include <jni.h>
#include <pthread.h>
#include <android/log.h>
#include <unistd.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <atomic>

#include "And64InlineHook.hpp"
#include "wuwa_config.h"

// 安装器入口（定义于 wuwa_hook_installer.cpp，extern "C" 导出）
extern "C" void* wuwa_installer_main();

// —— 模块内唯一一份配置路径 ——
char g_statePath[512] = {0};
char g_flagPath[512] = {0};
char g_modePath[512] = {0};
char g_native120Path[512] = {0};
char g_targetFpsPath[512] = {0};
char g_antiFadePath[512] = {0};
char g_antiFadeGlobalPath[512] = {0};
char g_hideUidPath[512] = {0};
char g_currentCharPath[512] = {0};
char g_charListPath[512] = {0};

std::atomic<int> g_paths_ready{0};
std::atomic<int> g_stop{0};
static std::atomic<int> g_started{0};

namespace {

// 对标 _ZL5statePKcz：vsnprintf 格式化 → logcat + state 文件追加
void log_state(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);

    __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "%s", buf);

    if (g_statePath[0]) {
        FILE* f = fopen(g_statePath, "a");
        if (f) {
            fprintf(f, "%s\n", buf);
            fclose(f);
        }
    }
}

// 派生开关文件路径：statePath 最后一级目录 + 新文件名
void derive_paths() {
    const char* slash = strrchr(g_statePath, '/');
    if (!slash) return;
    size_t base = (size_t)(slash - g_statePath);
    auto join = [&](char* dst, const char* name) {
        snprintf(dst, 512, "%.*s/%s", (int)base, g_statePath, name);
    };
    join(g_antiFadePath, "anti_fade");
    join(g_antiFadeGlobalPath, "anti_fade_global");
    join(g_hideUidPath, "hide_uid");
    join(g_currentCharPath, "current_char");
    join(g_charListPath, "char_list");
    g_paths_ready.store(1);
}

// 安装线程主体：委托给 wuwa_hook_installer.cpp
void* installer_main(void*) {
    return wuwa_installer_main();
}

} // namespace

extern "C" {

// —— JNI 导出（类 NativeBridge，方法 nativeSetConfigPaths / nativeShutdown）——
JNIEXPORT void JNICALL
Java_com_momodening_mc_hook_NativeBridge_nativeSetConfigPaths(
        JNIEnv* env, jobject /*thiz*/,
        jstring state, jstring flag, jstring mode,
        jstring native120, jstring targetFps) {

    auto cstr = [&](jstring s, char* dst) {
        if (!s) return;
        const char* p = env->GetStringUTFChars(s, nullptr);
        if (p) {
            snprintf(dst, 512, "%s", p);
            env->ReleaseStringUTFChars(s, p);
        }
    };
    cstr(state, g_statePath);
    cstr(flag, g_flagPath);
    cstr(mode, g_modePath);
    cstr(native120, g_native120Path);
    cstr(targetFps, g_targetFpsPath);

    if (g_statePath[0]) derive_paths();

    // 一次性启动安装线程
    if (g_started.exchange(1) == 0) {
        pthread_t t;
        if (pthread_create(&t, nullptr, installer_main, nullptr) == 0) {
            pthread_detach(t);
        } else {
            log_state("FAIL: pthread_create installer");
        }
    }
}

JNIEXPORT void JNICALL
Java_com_momodening_mc_hook_NativeBridge_nativeShutdown(JNIEnv* /*env*/, jobject /*thiz*/) {
    g_stop.store(1);
}

// —— 调试用 trampoline（v2.0.4 导出面，未被安装器启用）——

static void (*g_tick_ret)() = nullptr;

__attribute__((visibility("default")))
void tick_cb() {
    int fps = 60;
    if (g_targetFpsPath[0]) {
        FILE* f = fopen(g_targetFpsPath, "r");
        if (f) {
            if (fscanf(f, "%d", &fps) != 1) fps = 60;
            fclose(f);
        }
    }
    log_state("tick: fps=%d antifade=%d", fps, access(g_antiFadePath, F_OK) == 0 ? 1 : 0);
}

__attribute__((visibility("default")))
void tick_trampoline() {
    tick_cb();
    if (g_tick_ret) g_tick_ret();
}

static void (*g_console_ret)(const char*, ...) = nullptr;

__attribute__((visibility("default")))
void console_cb(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "[console] %s", buf);
}

__attribute__((visibility("default")))
void console_trampoline(const char* fmt, ...) {
    // va_list 不能直接传给可变参数函数（否则被调方 va_start 读到垃圾），
    // 这里统一走 console_cb 的格式化路径，不再转发给原函数。
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "[console] %s", buf);
    if (g_console_ret) g_console_ret("%s", buf);
}

} // extern "C"
