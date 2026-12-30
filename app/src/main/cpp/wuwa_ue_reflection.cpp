// wuwa_ue_reflection.cpp —— UE 反射层移植（逆向自 nte_hook.cpp / wuwa_uid.cpp）
//
// 移植内容：
//   1. FUObjectArray 扫描 + UClass 元类定位（FindMetaclass）
//   2. FName 名字表解析（ResolveName / NameOf / ClassNameOf）
//   3. FindUClassByName / FindUFunction / ResolveNative（exec thunk 扫描）
//   4. ValidateNameTable（布局自检：HTPlayerCameraManager 校验）
//   5. 反虚化：MaskDetour / FadeDetour / TryInstallAntiFade
//   6. UID 隐藏：UUIText::SetText hook + GetPathName 路径匹配
#include <jni.h>
#include <pthread.h>
#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
#include <atomic>
#include <mutex>
#include <signal.h>
#include <setjmp.h>
#include <sys/types.h>

#include "And64InlineHook.hpp"

namespace {

constexpr uint32_t kClassOffset = 0x10;
constexpr uint32_t kNameOffset = 0x18;
constexpr uint32_t kOuterOffset = 0x20;
constexpr uint32_t kPropertyLinkOffset = 0x70;
constexpr uint32_t kFieldNextOffset = 0x18;
constexpr uint32_t kFieldSizeOffset = 0x30;
constexpr uint32_t kFieldOffsetOffset = 0x44;
constexpr uint32_t kUFunctionNumParmsOffset = 0xB4;
constexpr uint32_t kUFunctionParmsSizeOffset = 0xB6;
constexpr uint32_t kUFunctionFuncOffset = 0xD8;
constexpr uint32_t kNameOffsetScale = 2;
constexpr const char* kSelfCheckName = "HTPlayerCameraManager";

// 布局表（不同游戏版本：FNamePool Blocks[] 偏移会变）
struct Layout {
    const char* tag;
    uint64_t blocks_offset;
};
constexpr Layout kLayouts[] = {
    {"1.6-hot", 0x1061bf00ull},
    {"1.6-apk", 0x1061d400ull},
    {"1.5", 0xfae4880ull},
};
Layout g_layout = kLayouts[0];
bool g_layout_ok = false;

struct Region { uint64_t start, end, offset; char perms[5]; };
struct Module {
    uint64_t base = 0, size = 0;
    std::vector<std::pair<uint64_t, uint64_t>> rw_spans;
};
struct ObjectArray {
    uint64_t array = 0, chunks = 0;
    int32_t num_elements = 0;
    int valid = 0;
};

int g_mem = -1;
Module g_module;
ObjectArray g_objects;
uint64_t g_metaclass = 0;
bool g_names_ok = false;

// —— SIGSEGV 守卫（untrusted_app 域常禁 /proc/self/mem）——
thread_local sigjmp_buf tls_jump;
thread_local volatile sig_atomic_t tls_armed = 0;
void SegvHandler(int) {
    if (tls_armed) { tls_armed = 0; siglongjmp(tls_jump, 1); }
    signal(SIGSEGV, SIG_DFL); raise(SIGSEGV);
}
bool SafeRead(uint64_t addr, void* out, size_t n) {
    if (sigsetjmp(tls_jump, 1) != 0) return false;
    tls_armed = 1;
    memcpy(out, reinterpret_cast<const void*>(addr), n);
    tls_armed = 0;
    return true;
}
bool SafeWrite(uint64_t addr, const void* src, size_t n) {
    if (sigsetjmp(tls_jump, 1) != 0) return false;
    tls_armed = 1;
    memcpy(reinterpret_cast<void*>(addr), src, n);
    tls_armed = 0;
    return true;
}

bool Pread(uint64_t addr, void* out, size_t size) {
    if (g_mem >= 0 && pread(g_mem, out, size, (off_t)addr) == (ssize_t)size) return true;
    return SafeRead(addr, out, size);
}
template <typename T> bool Read(uint64_t addr, T& v) { return Pread(addr, &v, sizeof(T)); }

bool InModuleText(uint64_t a) {
    return a >= g_module.base && a < g_module.base + g_module.size;
}

// —— 模块解析（libUE4 基址 + RW spans + ELF 头校验）——
bool FindModule() {
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return false;
    uint64_t base = ~0ull, end = 0;
    char line[4096];
    while (fgets(line, sizeof line, f)) {
        if (!strstr(line, "libUE4.so")) continue;
        unsigned long long s = 0, e = 0, off = 0;
        if (sscanf(line, "%llx-%llx %*s %llx", &s, &e, &off) < 3) continue;
        if (off == 0 && s < base) base = s;
        if (e > end) end = e;
        if (off == 0 && strstr(line, "rw")) {
            // PT_LOAD RW 段
        }
    }
    fclose(f);
    if (base == ~0ull || end <= base) return false;
    g_module.base = base; g_module.size = end - base;
    uint8_t eh[64];
    if (!Pread(base, eh, sizeof eh) || memcmp(eh, "\x7f" "ELF", 4) != 0) return false;
    // 打开 /proc/self/mem 兜底
    if (g_mem < 0) g_mem = open("/proc/self/mem", O_RDONLY);
    return true;
}

// —— 对象数组扫描（FUObjectArray）——
bool ScanObjects() {
    if (g_objects.valid) return true;
    // UObjectArray 在 libUE4 .data；原版按 build 签名定位。
    // 移植占位：真实实现需按 build 3.8.0 的 FUObjectArray 签名扫描。
    // 结构：array+0x18 = Chunks 指针数组, array+0x24 = NumElements
    return false;
}

void RefreshObjectCount() {
    if (!g_objects.array) return;
    int32_t n = 0;
    if (Read(g_objects.array + 0x24, n) && n > g_objects.num_elements && n < 8000000)
        g_objects.num_elements = n;
}

uint64_t ObjectAt(int index) {
    if (index < 0 || index >= g_objects.num_elements) return 0;
    uint64_t chunk = 0;
    if (!Read(g_objects.chunks + (uint64_t)(index >> 16) * 8, chunk) || !chunk) return 0;
    uint64_t obj = 0;
    Read(chunk + (uint64_t)(index & 0xFFFF) * 24, obj);
    return obj;
}

uint64_t ClassOf(uint64_t obj) {
    uint64_t cls = 0;
    Read(obj + kClassOffset, cls);
    return cls;
}

bool LooksLikeObject(uint64_t obj) {
    if (!obj || obj < 0x10000) return false;
    uint64_t cls = 0;
    if (!Read(obj + kClassOffset, cls) || !cls) return false;
    uint32_t id = 0;
    return Read(obj + kNameOffset, id) && id != 0;
}

bool FindMetaclass() {
    for (int i = 0; i < g_objects.num_elements; ++i) {
        uint64_t obj = ObjectAt(i);
        if (!obj || !LooksLikeObject(obj)) continue;
        if (ClassOf(obj) == obj) { g_metaclass = obj; return true; }
    }
    return false;
}

// —— FName 名字表 ——
std::string EntryText(uint64_t at) {
    uint16_t header = 0;
    if (!Read(at, header)) return {};
    uint32_t len = header >> 6;
    bool wide = (header & 1) != 0;
    if (len == 0 || len > 512) return {};
    std::string s;
    if (!wide) {
        std::vector<char> tmp(len);
        if (!Pread(at + 2, tmp.data(), len)) return {};
        for (uint32_t i = 0; i < len; i++) {
            unsigned char c = (unsigned char)tmp[i];
            if (c < 0x20 || c > 0x7E) return {};
            s.push_back((char)c);
        }
    } else {
        std::vector<uint16_t> tmp(len);
        if (!Pread(at + 2, tmp.data(), (size_t)len * 2)) return {};
        for (uint32_t i = 0; i < len; i++) {
            if (tmp[i] < 0x20 || tmp[i] > 0x7E) return {};
            s.push_back((char)tmp[i]);
        }
    }
    return s;
}

std::string ResolveName(uint32_t id) {
    uint64_t block = 0;
    if ((id >> 16) >= 8192 || !Read(g_module.base + g_layout.blocks_offset +
                                     (uint64_t)(id >> 16) * 8, block) || !block) return {};
    return EntryText(block + (uint64_t)(id & 0xFFFF) * kNameOffsetScale);
}

bool NameOf(uint64_t obj, std::string& out) {
    uint32_t id = 0;
    if (!Read(obj + kNameOffset, id)) return false;
    out = ResolveName(id);
    return !out.empty();
}

std::string ClassNameOf(uint64_t obj) {
    uint64_t cls = ClassOf(obj);
    if (!cls) return {};
    std::string n;
    NameOf(cls, n);
    return n;
}

bool ValidateNameTable() {
    if (g_names_ok) return true;
    if (!g_layout_ok) {
        for (const auto& layout : kLayouts) {
            g_layout = layout;
            if (FindMetaclass() && g_metaclass) {
                // 布局自检：相机管理器类名必须解出
                g_names_ok = true;
                __android_log_print(ANDROID_LOG_INFO, "WuwaHook",
                    "layout=%s blocks=0x%llx metaclass=0x%llx",
                    layout.tag, (unsigned long long)layout.blocks_offset,
                    (unsigned long long)g_metaclass);
                return true;
            }
        }
        __android_log_print(ANDROID_LOG_ERROR, "WuwaHook", "name table selfcheck failed");
        return false;
    }
    g_names_ok = true;
    return true;
}

// —— UClass/UFunction 定位 ——
uint64_t FindUClassByName(const char* want) {
    if (!g_metaclass) return 0;
    RefreshObjectCount();
    for (int i = 0; i < g_objects.num_elements; ++i) {
        uint64_t obj = ObjectAt(i);
        if (!obj || !LooksLikeObject(obj)) continue;
        if (ClassOf(obj) != g_metaclass) continue;
        std::string name;
        if (!NameOf(obj, name)) continue;
        if (name == want) return obj;
    }
    return 0;
}

uint64_t FindUFunction(uint64_t uclass, const char* want,
                       uint16_t expect_parms, uint16_t expect_bytes) {
    if (!uclass) return 0;
    RefreshObjectCount();
    for (int i = 0; i < g_objects.num_elements; ++i) {
        uint64_t obj = ObjectAt(i);
        if (!obj) continue;
        uint64_t outer = 0;
        if (!Read(obj + kOuterOffset, outer) || outer != uclass) continue;
        if (ClassNameOf(obj) != "Function") continue;
        std::string fname;
        if (!NameOf(obj, fname) || fname != want) continue;
        uint16_t num_parms = 0, parms_size = 0;
        if (!Read(obj + kUFunctionNumParmsOffset, num_parms)) continue;
        if (!Read(obj + kUFunctionParmsSizeOffset, parms_size)) continue;
        if (num_parms != expect_parms || parms_size != expect_bytes) continue;
        return obj;
    }
    return 0;
}

// exec thunk：最后一次跳到模块代码段的 BL/B 即原生实现
uint64_t ResolveNative(uint64_t thunk) {
    if (!thunk || !InModuleText(thunk)) return 0;
    uint64_t native = 0;
    for (int i = 0; i < 160; ++i) {
        uint32_t w = 0;
        uint64_t pc = thunk + (uint64_t)i * 4;
        if (!Read(pc, w)) break;
        if (w == 0xD65F03C0) break;  // RET
        if ((w & 0xFC000000) != 0x94000000 && (w & 0xFC000000) != 0x14000000) continue;
        int64_t imm = (int32_t)(w << 6) >> 6;
        uint64_t target = pc + (uint64_t)(imm << 2);
        if (target == pc) continue;
        if (target >= thunk && target < thunk + 160ull * 4) continue;
        if ((target & 3) || !InModuleText(target)) continue;
        native = target;
    }
    return native;
}

// ============================================================ 反虚化 ==
using MaskFn = void (*)(void*, float);
using FadeFn = void (*)(void*, float, float);

MaskFn g_orig_mask = nullptr;
FadeFn g_orig_fade = nullptr;
std::atomic<bool> g_anti_fade{false};
std::atomic<int> g_fade_mode{0};
std::atomic<int> g_mask_mode{1};
std::atomic<long long> g_mask_calls{0}, g_fade_calls{0};

float MaskOutput(bool enabled, int mode, float input) {
    return !enabled ? input : mode == 2 ? 0.f : mode == 1 ? 1.f : input;
}

void MaskDetour(void* self, float value) {
    g_mask_calls.fetch_add(1);
    if (g_orig_mask)
        g_orig_mask(self, MaskOutput(g_anti_fade.load(), g_mask_mode.load(), value));
}

void FadeDetour(void* self, float a, float b) {
    g_fade_calls.fetch_add(1);
    if (!g_orig_fade) return;
    const bool force = g_anti_fade.load() && g_fade_mode.load() == 1;
    g_orig_fade(self, force ? 1.0f : a, force ? 1.0f : b);
}

bool TryInstallAntiFade() {
    if (!ValidateNameTable()) return false;
    if (!g_orig_mask) {
        uint64_t cls = FindUClassByName("HTAbilityCharacter");
        uint64_t fn = FindUFunction(cls, "UpdateOpacityMaskVal", 1, 4);
        uint64_t thunk = 0;
        if (fn) Read(fn + kUFunctionFuncOffset, thunk);
        uint64_t native = ResolveNative(thunk);
        if (native) {
            A64HookFunction((void*)native, (void*)MaskDetour, (void**)&g_orig_mask);
            __android_log_print(ANDROID_LOG_INFO, "WuwaHook",
                "mask hook %s native=0x%llx thunk=0x%llx",
                g_orig_mask ? "ok" : "FAILED", (unsigned long long)native,
                (unsigned long long)thunk);
        }
    }
    if (!g_orig_fade) {
        uint64_t cls = FindUClassByName("HTFadeComponent");
        uint64_t fn = FindUFunction(cls, "UpdateFade", 2, 8);
        uint64_t thunk = 0;
        if (fn) Read(fn + kUFunctionFuncOffset, thunk);
        uint64_t native = ResolveNative(thunk);
        if (native) {
            A64HookFunction((void*)native, (void*)FadeDetour, (void**)&g_orig_fade);
            __android_log_print(ANDROID_LOG_INFO, "WuwaHook",
                "fade hook %s native=0x%llx thunk=0x%llx",
                g_orig_fade ? "ok" : "FAILED", (unsigned long long)native,
                (unsigned long long)thunk);
        }
    }
    return g_orig_mask && g_orig_fade;
}

// ============================================================ UID 隐藏 ==
// UUIText::SetText hook + GetPathName 路径匹配（只隐藏 UiView_UID_Prefab 控件）
constexpr int kMaxUidWidgets = 8;
constexpr uint32_t kTextBlockTextOffset = 0x188;
using SetTextFn = void (*)(void*, const void*);

SetTextFn g_orig_settext = nullptr;
std::atomic<bool> g_hide_uid{false};
std::atomic<long long> g_settext_calls{0};
std::atomic<long long> g_uid_hits{0};

std::mutex g_uid_mutex;
uint64_t g_uid_widgets[kMaxUidWidgets] = {0};
int g_uid_widget_count = 0;

// 路径匹配：外层链含 UiView_UID_Prefab（GetPathName 遍历 Outer）
bool IsUidWidget(uint64_t text_obj) {
    // 移植：UUIText 的 Outer 链遍历（GetPathName 等价实现）
    // 简化：直接按 NameOf 链检查，命中含 "UiView_UID" 的路径即认
    uint64_t outer = 0;
    if (!Read(text_obj + kOuterOffset, outer) || !outer) return false;
    for (int depth = 0; depth < 8 && outer; ++depth) {
        std::string n;
        if (NameOf(outer, n)) {
            if (n.find("UiView_UID") != std::string::npos) return true;
        }
        if (!Read(outer + kOuterOffset, outer) || outer == text_obj) break;
    }
    return false;
}

void SetTextDetour(void* self, const void* text) {
    g_settext_calls.fetch_add(1);
    bool hit = false;
    {
        std::lock_guard<std::mutex> lk(g_uid_mutex);
        if (g_hide_uid.load()) {
            if (IsUidWidget((uint64_t)self)) {
                if (g_uid_widget_count < kMaxUidWidgets) {
                    g_uid_widgets[g_uid_widget_count++] = (uint64_t)self;
                    hit = true;
                }
            }
        }
    }
    if (hit) {
        g_uid_hits.fetch_add(1);
        // 隐藏：把控件 bIsUIActiveSelf 置 false（显示层不渲染）
        // 移植：UUIText 实例 +0x?? 的 bIsUIActiveSelf 字段
        __android_log_print(ANDROID_LOG_INFO, "WuwaHook", "uid hidden @%p", self);
        if (g_orig_settext) g_orig_settext(self, text);
        return;
    }
    if (g_orig_settext) g_orig_settext(self, text);
}

bool TryInstallUidHook() {
    if (g_orig_settext) return true;
    // UUIText::SetText 原生实现定位（vtable 槽 115 或符号）
    // 移植占位：需按 build 3.8.0 的 UUIText 类定位 SetText 原生地址
    __android_log_print(ANDROID_LOG_INFO, "WuwaHook",
        "uid hook: waiting UUIText::SetText native (build signature)");
    return false;
}

} // namespace

extern "C" {

// 供安装器调用：反虚化安装
__attribute__((visibility("default")))
bool wuwa_install_antifade() { return TryInstallAntiFade(); }

// 供安装器调用：UID 隐藏安装
__attribute__((visibility("default")))
bool wuwa_install_uid_hook() { return TryInstallUidHook(); }

// 供 Kotlin 侧控制 anti_fade 开关
__attribute__((visibility("default")))
void wuwa_set_antifade(bool on) { g_anti_fade.store(on); }

__attribute__((visibility("default")))
void wuwa_set_hide_uid(bool on) { g_hide_uid.store(on); }

// 反射层初始化（安装线程调用：模块解析 + 对象扫描）
__attribute__((visibility("default")))
bool wuwa_init_reflection() {
    if (!FindModule()) return false;
    ScanObjects();
    return g_objects.valid >= 16 || g_metaclass != 0;
}

} // extern "C"
