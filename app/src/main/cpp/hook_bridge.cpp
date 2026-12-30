// hook_bridge.cpp —— JNI 桥层（逆向自 libwuwa_hook.so 的行为复刻）
//
//   Java_com_momodening_mc_hook_MainHook_setConfigPaths
//       (JNIEnv*, jobject, jstring state, jstring flag, jstring mode,
//        jstring native120, jstring targetFps)
//       → 存 5 个全局路径 → strrchr 派生 anti_fade 路径 → 派生安装线程
//   Java_com_momodening_mc_hook_MainHook_shutdown → 置停止标志
//   日志：__android_log_print(INFO, "WuwaHook", …) + 追加 state 文件
#include <jni.h>
#include <pthread.h>
#include <android/log.h>
#include <unistd.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>

#include "hook_engine.h"

namespace {

char g_statePath[512] = {0};
char g_flagPath[512] = {0};
char g_modePath[512] = {0};
char g_native120Path[512] = {0};
char g_targetFpsPath[512] = {0};
char g_antiFadePath[512] = {0};
char g_antiFadeGlobalPath[512] = {0};
char g_antiFadeCharPath[512] = {0};
char g_currentCharPath[512] = {0};
char g_charListPath[512] = {0};
int g_paths_ready = 0;
volatile int g_started = 0;
volatile int g_stop = 0;

// 对标 _ZL5statePKcz：vsnprintf 格式化 → logcat + state 文件追加
void log_state(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);

    __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "%s", buf);

    if (g_statePath[0]) {
        FILE* f = fopen(g_statePath, g_statePath[0] ? "a" : "w");
        if (f) {
            fprintf(f, "%s\n", buf);
            fclose(f);
        }
    }
}

// 派生 anti_fade 系列路径：statePath 最后一个 '/' 之前的部分 + 新文件名
void derive_antifade_paths() {
    const char* slash = strrchr(g_statePath, '/');
    if (!slash) return;
    size_t base = slash - g_statePath;               // 目录长度
    auto join = [&](char* dst, const char* name, size_t cap) {
        snprintf(dst, cap, "%.*s/%s", (int)base, g_statePath, name);
    };
    join(g_antiFadePath, "anti_fade", sizeof g_antiFadePath);
    join(g_antiFadeGlobalPath, "anti_fade_global", sizeof g_antiFadeGlobalPath);
    join(g_antiFadeCharPath, "anti_fade_char", sizeof g_antiFadeCharPath);
    join(g_currentCharPath, "current_char", sizeof g_currentCharPath);
    join(g_charListPath, "char_list", sizeof g_charListPath);
    g_paths_ready = 1;
}

// 安装线程主体：读配置文件 → hook_install 打补丁（占位目标，见下）
void* installer_main(void*) {
    // 等待路径就绪
    while (!g_paths_ready && !g_stop) usleep(50 * 1000);

    // 各功能开关（读派生路径的文件内容，文件存在即启用）
    bool anti_fade = access(g_antiFadePath, F_OK) == 0;
    bool anti_fade_global = access(g_antiFadeGlobalPath, F_OK) == 0;
    int target_fps = 60;
    if (g_targetFpsPath[0]) {
        FILE* f = fopen(g_targetFpsPath, "r");
        (void)fscanf(f, "%d", &target_fps); fclose(f);
    }

    log_state("installer: anti_fade=%d global=%d fps=%d paths=%d",
              anti_fade, anti_fade_global, target_fps, g_paths_ready);

    // —— hook 目标占位：真实安装需游戏进程内符号解析（dl_iterate_phdr /
    //    process_vm_readv 扫模块，v2.0.4 原版同此）。此处演示引擎调用路径：
    //    目标函数须在游戏库 .text 内，replacement 指向本 so 导出的替换函数。
    //
    //    extern "C" void tick_cb();  // 导出替换函数（tick_trampoline 对标实现）
    //    void* tr = nullptr;
    //    if (hook_install(target, (void*)tick_cb, &tr)) { g_tick_ret = tr; }
    //
    // v2.0.4 导出面：rt_ui_spoof_fill_device / rt_ui_spoof_device_entry /
    // rt_ui_spoof_vendor_entry / rt_ui_spoof_supported_entry /
    // rt_ui_spoof_supported_type_entry / rt_ui_spoof_probe_return +
    // rt_probe_0..11 探针槽（g_rtProbeCounts）。

    while (!g_stop) usleep(200 * 1000);
    return nullptr;
}

} // namespace

extern "C" {

// —— JNI 导出（签名与 v2.0.4 一致）——
JNIEXPORT void JNICALL
Java_com_momodening_mc_hook_MainHook_setConfigPaths(
        JNIEnv* env, jobject /*thiz*/,
        jstring state, jstring flag, jstring mode,
        jstring native120, jstring targetFps) {

    auto cstr = [&](jstring s, char* dst, size_t cap) {
        if (!s) return;
        const char* p = env->GetStringUTFChars(s, nullptr);
        if (p) { snprintf(dst, cap, "%s", p); env->ReleaseStringUTFChars(s, p); }
    };
    cstr(state, g_statePath, sizeof g_statePath);
    cstr(flag, g_flagPath, sizeof g_flagPath);
    cstr(mode, g_modePath, sizeof g_modePath);
    cstr(native120, g_native120Path, sizeof g_native120Path);
    cstr(targetFps, g_targetFpsPath, sizeof g_targetFpsPath);

    if (g_statePath[0]) derive_antifade_paths();

    // 一次性启动安装线程（对标 __aarch64_swp1_acq_rel 的原子置位）
    if (!__atomic_exchange_n(&g_started, 1, __ATOMIC_ACQ_REL)) {
        pthread_t t;
        if (pthread_create(&t, nullptr, installer_main, nullptr) == 0) {
            pthread_detach(t);
        }
    }
}

JNIEXPORT void JNICALL
Java_com_momodening_mc_hook_MainHook_shutdown() {
    g_stop = 1;
}

// —— v2.0.4 导出面（供宿主/其他 .so 调用）——

// UI 设备信息伪造入口：填充 Build vendor/model/brand 探针结果
__attribute__((visibility("default")))
void rt_ui_spoof_fill_device(void* entry) {
    // v2.0.4 实现：12 个 rt_probe 槽回填 supported 设备字段
    // entry 为 {vendor, model, brand} 结构指针
    log_state("rt_ui_spoof_fill_device %p", entry);
}

__attribute__((visibility("default")))
void* rt_ui_spoof_device_entry() { return nullptr; }
__attribute__((visibility("default")))
void* rt_ui_spoof_vendor_entry() { return nullptr; }
__attribute__((visibility("default")))
void* rt_ui_spoof_supported_entry() { return nullptr; }
__attribute__((visibility("default")))
void* rt_ui_spoof_supported_type_entry() { return nullptr; }

// tick trampoline 对标：先 tick_cb 再尾调原函数
static void (*g_tick_ret)() = nullptr;

__attribute__((visibility("default")))
void tick_cb() {
    // 周期性刷新：重读 targetFps / anti_fade 配置
    int fps = 60;
    if (g_targetFpsPath[0]) {
        FILE* f = fopen(g_targetFpsPath, "r");
        (void)fscanf(f, "%d", &fps); fclose(f);
    }
    log_state("tick: fps=%d antifade=%d", fps, access(g_antiFadePath, F_OK) == 0);
}

__attribute__((visibility("default")))
void tick_trampoline() {
    tick_cb();
    if (g_tick_ret) g_tick_ret();
}

// console trampoline 对标：钩 UE 的 vsnprintf/console 输出
static void (*g_console_ret)(const char*, ...) = nullptr;

__attribute__((visibility("default")))
void console_cb(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    char buf[1024];
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "[console] %s", buf);
}

__attribute__((visibility("default")))
void console_trampoline(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    console_cb(fmt, ap);
    va_end(ap);
    if (g_console_ret) {
        // 尾调原函数（简化：仅转发格式串）
        g_console_ret(fmt);
    }
}

} // extern "C"
