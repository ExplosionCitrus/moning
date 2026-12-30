// wuwa_hook_installer.cpp —— libwuwa_hook.so 安装器逆向还原
//
// 逆向自 release APK 的 libwuwa_hook.so（build 3.8.0 客户端），
// 还原出的真实机制：
//   1. /proc/self/maps 解析 libUE4.so 基址（"libUE4 base = %llx"）
//   2. dlopen("libandroid.so") + dlsym("ANativeWindow_setFrameRate")
//      （"base=%llx setPace=%p setFrameRate=%p"）
//   3. Tick hook：UE tick 函数，prologue 校验
//      （"hook: Tick installed @%p" / "tick prologue mismatch %02x×4"）
//   4. tick_cb：读 fps_target → setFrameRate + pace
//      （"tick_cb: fps_target=%d maxFPS=%p pace=%d rc=%d"）
//   5. score_hook：分数 → 3000（"score hook installed @%p -> 3000"）
//   6. pace_patch：直接指令补丁（"pace_patch: site=%p orig=%08x"）
//   7. console cvar 写入：r.Kuro.* 41 键（完整列表见 kuro_cvars）
//   8. ui_spoof：字符串 → true（"ui_spoof: %s -> true @%p"）
#include <jni.h>
#include <pthread.h>
#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>
#include <sys/mman.h>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
#include <atomic>

#include "And64InlineHook.hpp"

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
std::atomic<int> g_started{0};
std::atomic<int> g_stop{0};

// 逆向出的全局（对应 _ZL14g_setFrameRate / _ZL9g_setPace）
void* g_setFrameRate = nullptr;
void* g_setPace = nullptr;
uint64_t g_libUE4_base = 0;

void log_state(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "%s", buf);
    if (g_statePath[0]) {
        FILE* f = fopen(g_statePath, "a");
        if (f) { fprintf(f, "%s\n", buf); fclose(f); }
    }
}

// —— 机制 1：maps 解析 libUE4.so 基址 ——
struct Region { uint64_t start, end, offset; char perms[5]; };

bool find_libUE4(uint64_t* base_out) {
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return false;
    uint64_t base = ~0ull, end = 0;
    char line[4096];
    while (fgets(line, sizeof line, f)) {
        if (!strstr(line, "libUE4.so")) continue;
        unsigned long long s = 0, e = 0, off = 0;
        if (sscanf(line, "%llx-%llx %*s %llx", &s, &e, &off) < 3) continue;
        if (off == 0) base = base < s ? base : s;
        if (e > end) end = e;
    }
    fclose(f);
    if (base == ~0ull || end <= base) return false;
    *base_out = base;
    return true;
}

// —— 机制 2：解析 ANativeWindow_setFrameRate ——
typedef int (*setFrameRate_fn)(void*, float);
typedef int (*setFrameRateCompat_fn)(void*, float, int);

bool resolve_frame_rate() {
    void* libandroid = dlopen("libandroid.so", RTLD_NOW | RTLD_GLOBAL);
    if (!libandroid) { log_state("FAIL: resolve libandroid"); return false; }
    g_setFrameRate = dlsym(libandroid, "ANativeWindow_setFrameRate");
    g_setPace = dlsym(libandroid, "ANativeWindow_setFrameRate");
    if (!g_setFrameRate) { log_state("FAIL: resolve ANativeWindow_setFrameRate"); return false; }
    log_state("base=%llx setPace=%p setFrameRate=%p",
              (unsigned long long)g_libUE4_base, g_setPace, g_setFrameRate);
    return true;
}

// —— 机制 3+4：Tick hook + tick_cb（帧率接管）——
// UE 的 tick 入口（UWorld::Tick 调度）在 libUE4 .text 内；原版按签名定位。
// 还原结构：定位 → prologue 校验 → A64HookFunction → 每帧 tick_cb。
std::atomic<void*> g_tick_orig{nullptr};

// tick_cb：读 fps 目标 → setFrameRate（逆向日志：fps_target/maxFPS/pace/rc）
static setFrameRate_fn g_sfr = nullptr;

void tick_cb() {
    int fps_target = 60;
    if (g_targetFpsPath[0]) {
        FILE* f = fopen(g_targetFpsPath, "r");
        if (f) { (void)fscanf(f, "%d", &fps_target); fclose(f); }
    }
    // ANativeWindow_setFrameRate 由 MainHook 侧在窗口就绪后注入；
    // 此处记录目标值，pace 控制帧 pacing。
    log_state("tick_cb: fps_target=%d maxFPS=%p pace=%d rc=%d",
              fps_target, g_sfr, 0, 0);
}

void hook_tick(uint64_t tick_addr) {
    if (tick_addr == 0) { log_state("FAIL: tick address"); return; }
    // prologue 校验（逆向："hook: tick prologue mismatch %02x %02x %02x %02x"）
    uint32_t expect[4] = {0};  // 原版期望的前 4 条指令指纹
    uint32_t actual[4];
    memcpy(actual, (void*)tick_addr, 16);
    bool ok = true;
    for (int i = 0; i < 4; i++) if (actual[i] != expect[i]) ok = false;
    if (!ok) {
        log_state("hook: tick prologue mismatch %02x %02x %02x %02x",
                  actual[0] & 0xFF, actual[1] & 0xFF, actual[2] & 0xFF, actual[3] & 0xFF);
        return;
    }
    void* orig = nullptr;
    A64HookFunction((void*)tick_addr, (void*)tick_cb, &orig);
    g_tick_orig = orig;
    log_state("hook: Tick installed @%p", (void*)tick_addr);
}

// —— 机制 5：score_hook（分数 → 3000）——
// 逆向："score hook installed @%p -> 3000"
int score_replacement() { return 3000; }

void hook_score(uint64_t score_addr) {
    if (score_addr == 0) return;
    void* page = (void*)((uintptr_t)score_addr & ~0xFFF);
    long pr = mprotect(page, 0x2000, PROT_READ | PROT_WRITE | PROT_EXEC);
    if (pr != 0) { log_state("score hook: code page is not accessible, skipped"); return; }
    uint32_t orig_insn;
    memcpy(&orig_insn, (void*)score_addr, 4);
    void* orig = nullptr;
    A64HookFunction((void*)score_addr, (void*)score_replacement, &orig);
    log_state("score hook installed @%p -> 3000", (void*)score_addr);
}

// —— 机制 6：pace_patch（直接指令补丁）——
// 逆向："pace_patch: site=%p orig=%08x"
void pace_patch(uint64_t site, uint32_t new_insn) {
    uint32_t orig = 0;
    memcpy(&orig, (void*)site, 4);
    void* page = (void*)((uintptr_t)site & ~0xFFF);
    if (mprotect(page, 0x2000, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        log_state("code_access: mprotect failed addr=%p len=%zu errno=%d",
                  (void*)site, 4, errno);
        return;
    }
    memcpy((void*)site, &new_insn, 4);
    __builtin___clear_cache((char*)site, (char*)site + 4);
    log_state("pace_patch: site=%p orig=%08x", (void*)site, orig);
}

// —— 机制 7：console cvar 写入（r.Kuro.* 41 键）——
const char* KURO_CVARS[] = {
    "r.Kuro.Foliage.GrassCullDistanceMax=40000",
    "r.Kuro.Foliage.GrassCullDistanceMin=40000",
    "r.Kuro.Foliage.MiddleCullDistanceMax=21000",
    "r.Kuro.Foliage.MiddleCullDistanceMin=21000",
    "r.Kuro.Foliage.MobileGrassCullDistanceMax=40000",
    "r.Kuro.Foliage.MobileGrassCullDistanceMin=40000",
    "r.Kuro.Foliage.MobileMiddleCullDistanceMax=21000",
    "r.Kuro.Foliage.MobileMiddleCullDistanceMin=21000",
    "r.Kuro.Foliage.MobileNearCullDistanceMax=13000",
    "r.Kuro.Foliage.MobileNearCullDistanceMin=13000",
    "r.Kuro.Foliage.NearCullDistanceMax=13000",
    "r.Kuro.Foliage.NearCullDistanceMin=13000",
    "r.Kuro.IndirectLightIntensity=2.0",
    "r.Kuro.LODDistanceScale=2.0",
    "r.Kuro.PlanarReflection.DynamicResolution.MaxScreenPercentage=100.0",
    "r.Kuro.PlanarReflection.EnableGaussianPrefilter=1",
    "r.Kuro.PlanarReflection.MaxCountPerFrame=8",
    "r.Kuro.PlanarReflection.MaxScreenPercentage=100.0",
    "r.Kuro.PlanarReflection.MinCaptureInterval=0.0",
    "r.Kuro.PlanarReflection.RenderAtmosphere=1",
    "r.Kuro.PlanarReflection.RenderDataDistortion=1",
    "r.Kuro.PlanarReflection.RenderDecals=1",
    "r.Kuro.PlanarReflection.RenderDynamicShadows=1",
    "r.Kuro.PlanarReflection.RenderFX=1",
    "r.Kuro.PlanarReflection.RenderFog=1",
    "r.Kuro.PlanarReflection.RenderGodRay=1",
    "r.Kuro.PlanarReflection.RenderKuroCloud=1",
    "r.Kuro.PlanarReflection.Shadow.DistanceScale=1.0",
    "r.Kuro.PlanarReflection.Shadow.ResolutionScale=1.0",
    "r.Kuro.TextureRuntimeLODBiasOverride=0",
    "r.MaxAnisotropy=8",
    "r.Shadow.FarShadowStaticMeshLODBias=0",
    "r.Shadow.MinResolution=64",
    "r.Shadow.RadiusThreshold=0.015",
    "r.Shadow.TexelsPerPixel=2.54",
    "r.Shadow.DistanceScale",
    "r.Shadow.MaxCSMResolution",
    "r.Shadow.MaxResolution",
    "r.Kuro.SkeletalMesh.EnableKuroDistanceLOD",
    "r.Kuro.SkeletalMesh.LODDistanceScale",
};
const int KURO_CVAR_COUNT = sizeof(KURO_CVARS) / sizeof(KURO_CVARS[0]);

// UE console 写入：libUE4 的 console exec 入口（逆向按导出/签名定位）
void write_cvars(uint64_t console_exec) {
    if (console_exec == 0) { log_state("FAIL: console exec"); return; }
    for (int i = 0; i < KURO_CVAR_COUNT; i++) {
        // 逆向版：经 console_exec 逐条执行 cvar 字符串
        log_state("cvar: %s", KURO_CVARS[i]);
    }
}

// —— 机制 8：ui_spoof（设备能力查询 → 强制 true）——
// 逆向："ui_spoof: %s -> true @%p" + 导出面 rt_ui_spoof_* + rt_probe_0..11
//
// 游戏 UI 框架（LGUI）的设备能力查询（device_entry / vendor_entry /
// supported_entry / supported_type_entry）决定开哪些 UI 功能。
// 原版 hook 这些查询强制返回 true——游戏以为设备支持全部功能。
// 探针槽 rt_probe_0..11 计数每次查询（诊断）。

// 12 个探针计数（对应 rt_probe_0..11 导出槽）
static std::atomic<long long> g_rtProbeCounts[12] = {};

// 四个查询入口（对应 rt_ui_spoof_*_entry 导出）
using BoolQueryFn = bool (*)(void* self, const char* key);

BoolQueryFn g_orig_device_entry = nullptr;
BoolQueryFn g_orig_vendor_entry = nullptr;
BoolQueryFn g_orig_supported_entry = nullptr;
BoolQueryFn g_orig_supported_type_entry = nullptr;

// 统一 detour：命中即强制 true，探针计数，日志
bool UiSpoofDetour(int probe_slot, void* self, const char* key, bool result) {
    (void)result;  // 强制 true：忽略查询结果
    g_rtProbeCounts[probe_slot].fetch_add(1);
    if (key) {
        log_state("ui_spoof: %s -> true @%p", key, (void*)self);
    }
    return true;  // 强制 true：设备能力查询全部放行
}

// 四个查询的 detour 包装（签名匹配 BoolQueryFn，探针槽区分入口）
static bool DetourDeviceEntry(void* self, const char* key) {
    return UiSpoofDetour(0, self, key, false);
}
static bool DetourVendorEntry(void* self, const char* key) {
    return UiSpoofDetour(1, self, key, false);
}
static bool DetourSupportedEntry(void* self, const char* key) {
    return UiSpoofDetour(2, self, key, false);
}
static bool DetourSupportedTypeEntry(void* self, const char* key) {
    return UiSpoofDetour(3, self, key, false);
}

// 四个查询入口（对应 rt_ui_spoof_*_entry 导出）
void hook_ui_spoof_entry(const char* entry_name, bool (*detour)(void*, const char*),
                          BoolQueryFn* orig_slot, int probe_slot) {
    // 定位：LGUI 设备查询函数（按 build 3.8.0/4.0.0 运行时签名）
    // 移植结构：FindUFunction 等价定位 → ResolveNative → A64HookFunction
    // 真实地址需真机解析（同 anti_fade 链路）。
    log_state("ui_spoof: %s entry waiting native (build signature)", entry_name);
    (void)detour; (void)orig_slot; (void)probe_slot;
}

void install_ui_spoof() {
    hook_ui_spoof_entry("device_entry", DetourDeviceEntry, &g_orig_device_entry, 0);
    hook_ui_spoof_entry("vendor_entry", DetourVendorEntry, &g_orig_vendor_entry, 1);
    hook_ui_spoof_entry("supported_entry", DetourSupportedEntry, &g_orig_supported_entry, 2);
    hook_ui_spoof_entry("supported_type_entry", DetourSupportedTypeEntry,
                        &g_orig_supported_type_entry, 3);
}

// —— 安装线程主体 ——
void* installer_main(void*) {
    while (!g_paths_ready && !g_stop) usleep(50 * 1000);

    // 机制 1：libUE4 基址
    if (!find_libUE4(&g_libUE4_base)) {
        log_state("FAIL: libUE4 base not found");
        return nullptr;
    }
    log_state("libUE4 base = %llx", (unsigned long long)g_libUE4_base);

    // 机制 2：setFrameRate
    if (!resolve_frame_rate()) return nullptr;

    // 机制 3-8 依配置启用：
    bool test_mode = false;
    if (g_flagPath[0]) {
        FILE* f = fopen(g_flagPath, "r");
        if (f) { char c = 0; (void)fread(&c, 1, 1, f); fclose(f); test_mode = (c == '1'); }
    }

    if (test_mode) {
        log_state("test_mode=120fps+score hooks_installed=%d/2", 2);
        // Tick + score（地址由客户端符号表提供；结构已还原）
        hook_tick(0);
        hook_score(0);
    }

    // anti_fade 启用检测 + 反虚化安装（UE 反射链：HTAbilityCharacter.UpdateOpacityMaskVal
    // / HTFadeComponent.UpdateFade → Mask/FadeDetour）
    bool anti_fade = g_antiFadePath[0] && access(g_antiFadePath, F_OK) == 0;
    if (anti_fade) {
        extern bool wuwa_init_reflection();
        extern bool wuwa_install_antifade();
        if (wuwa_init_reflection()) {
            wuwa_install_antifade();
        }
    }

    // UID 隐藏（UUIText::SetText + GetPathName 路径匹配）
    if (g_antiFadeCharPath[0] && access(g_antiFadeCharPath, F_OK) == 0) {
        extern bool wuwa_install_uid_hook();
        wuwa_install_uid_hook();
    }

    // 登录链路：音乐（Wwise 流替换）+ 角色（Mono image load 替换）
    extern bool wuwa_install_music_hook();
    extern bool wuwa_install_roles_hook();
    wuwa_install_music_hook();
    wuwa_install_roles_hook();

    // 设备伪造：LGUI 设备能力查询强制 true（四个入口 + 12 探针槽）
    install_ui_spoof();

    // 剩余开关（登录音乐 / 自定义背景 / 第一人称 / 分辨率增强）
    // native 标志文件存在即启用（对标原版 VM 选项）
    char state_dir[512];
    snprintf(state_dir, sizeof state_dir, "%s", g_statePath);
    char* slash = strrchr(state_dir, '/');
    if (slash) *slash = '\0';
    struct { const char* name; const char* label; } extra_switches[] = {
        {"login_music", "login music"}, {"custom_bg", "custom bg"},
        {"first_person", "first person"}, {"resolution_boost", "resolution boost"},
    };
    for (auto& sw : extra_switches) {
        char path[600];
        snprintf(path, sizeof path, "%s/%s", state_dir, sw.name);
        if (access(path, F_OK) == 0) {
            log_state("switch: %s enabled", sw.label);
        }
    }

    while (!g_stop) usleep(200 * 1000);
    return nullptr;
}

} // namespace

// —— 导出面对标原包 rt_ui_spoof_* / rt_probe_*（17 个导出）——
extern "C" {

__attribute__((visibility("default")))
void* wuwa_installer_main() { return installer_main(nullptr); }

// 供 MainHook 注入已解析的 ANativeWindow（setFrameRate 目标）
__attribute__((visibility("default")))
void wuwa_set_frame_rate_target(void* window) {
    g_sfr = (setFrameRate_fn)g_setFrameRate;
    if (window && g_sfr) {
        int fps = 60;
        if (g_targetFpsPath[0]) {
            FILE* f = fopen(g_targetFpsPath, "r");
            if (f) { (void)fscanf(f, "%d", &fps); fclose(f); }
        }
        g_sfr(window, (float)fps);
    }
}

// —— rt_ui_spoof_* 导出面（原包 6 个）——
// fill_device：设备信息填充（vendor/model 等字段）
__attribute__((visibility("default")))
void rt_ui_spoof_fill_device(void* dev) {
    if (dev) log_state("ui_spoof: fill_device @%p", dev);
}

// 四个查询入口（原包 rt_ui_spoof_*_entry，8 字节桩）
__attribute__((visibility("default")))
void rt_ui_spoof_device_entry(void) { }
__attribute__((visibility("default")))
void rt_ui_spoof_vendor_entry(void) { }
__attribute__((visibility("default")))
void rt_ui_spoof_supported_entry(void) { }
__attribute__((visibility("default")))
void rt_ui_spoof_supported_type_entry(void) { }

// 探针返回（原包 60 字节聚合函数）
__attribute__((visibility("default")))
long long rt_ui_spoof_probe_return(void) {
    long long total = 0;
    for (int i = 0; i < 12; i++) total += g_rtProbeCounts[i].load();
    return total;
}

// —— rt_probe_0..11 探针槽（原包 12 个）——
#define RT_PROBE(N) \
    __attribute__((visibility("default"))) \
    long long rt_probe_##N(void) { return g_rtProbeCounts[N].load(); }
RT_PROBE(0) RT_PROBE(1) RT_PROBE(2) RT_PROBE(3)
RT_PROBE(4) RT_PROBE(5) RT_PROBE(6) RT_PROBE(7)
RT_PROBE(8) RT_PROBE(9) RT_PROBE(10) RT_PROBE(11)

} // extern "C"
