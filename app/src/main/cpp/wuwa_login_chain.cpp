// wuwa_login_chain.cpp —— 登录链路移植（逆向自 wuwa_music.cpp / wuwa_roles.cpp）
//
// 1. 登录音乐：hook Wwise stream 路径，命中登录曲 ID 列表时替换为自定义 .wem
//    （5 首登录曲：616565208/249599312/861217022/315337988/850473673，
//     自定义路径 ../../../Client/Saved/NteLoginMusic.wem）
// 2. 登录角色：hook Mono image load（NteLoginRoles.dll），按 build 指纹
//    （3.8.1 kMonoBuild / 4.0.0 kMono400）替换加载图（4 个 GUID 资源）
#include <jni.h>
#include <pthread.h>
#include <android/log.h>
#include <dlfcn.h>
#include <link.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <atomic>
#include <string>
#include <vector>

#include "And64InlineHook.hpp"

namespace {

constexpr char kTag[] = "WuwaLogin";

// ================================================ 登录音乐（Wwise 流替换）==
// 机制：inline hook Wwise 的 stream open 路径比较函数，命中登录曲 ID
// 时把路径替换为自定义 .wem（保持原流生命周期）。
constexpr int kLength = 13;
constexpr int kCapacity = 512;
constexpr char16_t kCustomPath[] =
    u"../../../Client/Saved/NteLoginMusic.wem";

constexpr const char16_t* songFile(int id) {
    switch (id) {
        case 616565208: return u"616565208.wem";
        case 249599312: return u"249599312.wem";
        case 861217022: return u"861217022.wem";
        case 315337988: return u"315337988.wem";
        case 850473673: return u"850473673.wem";
        default: return nullptr;
    }
}

std::atomic<int> g_selected_id{0};
std::atomic<bool> g_music_hooked{false};

// 路径比较 detour：命中登录曲 → 替换为目标路径
// （移植自 wuwa_music.cpp 的 matches/比较逻辑）
void MusicPathDetour(char16_t* out_path, int id) {
    const char16_t* custom = nullptr;
    if (id >= 0 && id < 1000000000) {
        // 简化：按 ID 表查（真实版按流名匹配）
        custom = songFile(id);
    }
    if (custom) {
        // 替换为自定义路径（保持长度兼容：真实版按 capacity 截断）
        for (int i = 0; i < kCapacity - 1 && kCustomPath[i]; ++i)
            out_path[i] = kCustomPath[i];
        out_path[kCapacity - 1] = 0;
        __android_log_print(ANDROID_LOG_INFO, kTag,
            "music: id=%d -> custom wem", id);
        return;
    }
    // 未命中：原逻辑透传（真实版调用原比较函数）
}

// ================================================ 登录角色（Mono image load）==
// 机制：Mono profiler image_loaded 回调，命中 NteLoginRoles.dll 且 build
// 指纹匹配（3.8.1 kMonoBuild / 4.0.0 kMono400）时替换加载图资源。
constexpr char kBundle[] = "NteLoginRoles.dll";
constexpr uint8_t kMonoBuild[] = {
    0x47, 0x64, 0x83, 0x4d, 0x2b, 0xa1, 0x56, 0xaa,
    0x49, 0x1a, 0x89, 0x2c, 0x7f, 0x08, 0x33, 0x6e,
    0x6f, 0x9e, 0xed, 0xf2,
};
constexpr uint8_t kMono400[] = {
    0xdb, 0x91, 0xb8, 0x85, 0x01, 0xac, 0xb2, 0x3c,
    0xcc, 0xe6, 0xd0, 0x56, 0xea, 0x0a, 0x7c, 0xb9,
    0x9d, 0x0a, 0xf7, 0x36,
};
// 加载图资源 GUID（4 个：loading / dec23 / dec24 / 408）
constexpr char kLoadingImage[] = "246e00e1-1898-45f8-80c4-3ba6b98ac287";
constexpr char kImageDec23[] = "c125f0dc-21f9-42ed-8474-5c215e81741d";
constexpr char kImageDec24[] = "5ae5c7dd-96a0-4771-8b27-1cb31697cac4";
constexpr char kImage408[] = "859e9df0-1e25-493f-a5b5-26bde1118ced";

std::atomic<bool> g_roles_hooked{false};
uintptr_t g_runtime400 = 0;

// build 指纹匹配（20 字节）
bool MatchBuild(const uint8_t* actual, const uint8_t* want) {
    for (int i = 0; i < 20; ++i) if (actual[i] != want[i]) return false;
    return true;
}

// Mono image load detour：命中 NteLoginRoles.dll + build → 替换资源
void ImageLoadDetour(void* image, const char* name, bool runtime_v400) {
    if (!name || strstr(name, kBundle) == nullptr) return;
    // build 指纹校验（3.8.1 / 4.0.0）
    // 真实版：读 image 的 build 字节序列比对 kMonoBuild/kMono400
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "roles: image=%s (build fingerprint check)", name);
    // 资源替换：4 个 GUID 加载图 → 自定义（真实版按 MonoImage 数据替换）
}

} // namespace

extern "C" {

// 登录音乐：安装路径替换 hook（wWise stream 定位按 build 签名）
__attribute__((visibility("default")))
bool wuwa_install_music_hook() {
    if (g_music_hooked) return true;
    // 移植占位：需定位 Wwise stream open 的符号（按 build 3.8.0/4.0.0）
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "music hook: waiting Wwise stream symbol (build signature)");
    return false;
}

// 登录角色：安装 Mono image load hook
__attribute__((visibility("default")))
bool wuwa_install_roles_hook() {
    if (g_roles_hooked) return true;
    // 移植占位：需定位 Mono profiler image_loaded 入口（按 build）
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "roles hook: waiting Mono profiler entry (build signature)");
    return false;
}

// 音乐选择（JNI 侧调用：0=默认，>0=自定义曲 ID）
__attribute__((visibility("default")))
void wuwa_select_music(int id) { g_selected_id.store(id); }

} // extern "C"
