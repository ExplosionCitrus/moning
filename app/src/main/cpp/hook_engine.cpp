// hook_engine.cpp —— A64 inline hook 引擎（自写，对标 v2.0.4 的
// mprotect + 指令补丁 + __clear_cache 行为）
//
// 原理：
//   1. 目标函数前 4 条指令（16B）备份到 HookEntry。
//   2. 目标处写入 B <replacement>（±128MB 内）或
//      LDR X16,lit; BR X16; lit（远距）。
//   3. Trampoline = 修正 PC 相对寻址后的原指令副本 + 回跳 target+16。
//   4. mprotect 改页权限、munmap 前 RWX 严格分离、刷指令缓存。
#include <cstdint>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <unistd.h>
#include <sys/mman.h>

#if defined(__ANDROID__)
#include <android/log.h>
#else
#include <cstdio>
#endif

namespace {

constexpr size_t kCopiedInsns = 4;      // 备份/复制的指令数（16 字节）
constexpr size_t kMaxHooks = 64;

struct HookEntry {
    void* target;
    void* replacement;
    void* trampoline;
    uint32_t saved[kCopiedInsns];
    size_t patch_len;                    // 4（B）或 12（lit pool）
    bool installed;
};

HookEntry g_entries[kMaxHooks];
size_t g_entry_count = 0;

void logi(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
#if defined(__ANDROID__)
    __android_log_vprint(ANDROID_LOG_INFO, "WuwaHook", fmt, ap);
#else
    vprintf(fmt, ap);
    printf("\n");
#endif
    va_end(ap);
}

inline int64_t sext(uint32_t insn, int bits) {
    int64_t v = insn & ((1u << bits) - 1);
    if (v & (1LL << (bits - 1))) v -= (1LL << bits);
    return v;
}

inline uint32_t enc_b(int64_t off)  { return 0x14000000 | (uint32_t)((off >> 2) & 0x3FFFFFF); }
inline uint32_t enc_bl(int64_t off) { return 0x94000000 | (uint32_t)((off >> 2) & 0x3FFFFFF); }
inline uint32_t enc_ldr_lit(uint32_t rt, int64_t off) {
    return 0x58000000 | (uint32_t)(((off >> 2) & 0x7FFFF) << 5) | (rt & 0x1F);
}
inline uint32_t enc_br(uint32_t rt) { return 0xD61F0000 | (rt & 0x1F); }

// PC 相对指令修正：把 orig_addr 处的指令改写到 copy_addr 处仍指向同一目标。
// 返回 false 表示无法修正（安装中止，安全失败）。
bool fixup_pcrel(uint32_t insn, uint64_t copy_addr, uint64_t orig_addr) {
    uint32_t op = insn >> 24;
    int64_t off;
    switch (op) {
        case 0x14:                                     // B
        case 0x94: {                                   // BL
            off = sext(insn & 0x3FFFFFF, 26) << 2;
            int64_t tgt = (int64_t)orig_addr + off;
            int64_t n = tgt - (int64_t)copy_addr;
            if (n < -(1LL << 27) || n >= (1LL << 27)) return false;
            uint32_t enc = (op == 0x14) ? enc_b(n) : enc_bl(n);
            memcpy((void*)copy_addr, &enc, 4);
            return true;
        }
        case 0x10: {                                   // ADR Xd, label
            int64_t imm = (sext((insn >> 5) & 0x7FFFF, 19) << 2) | ((insn >> 29) & 3);
            int64_t tgt = (int64_t)orig_addr + imm;
            int64_t n = tgt - (int64_t)copy_addr;
            if (n < -(1LL << 20) || n >= (1LL << 20)) return false;
            uint32_t rd = insn & 0x1F;
            uint32_t enc = 0x10000000 | (uint32_t)(((n >> 2) & 0x7FFFF) << 5) | rd |
                          (((uint32_t)(n >> 2) & 3) << 29);
            memcpy((void*)copy_addr, &enc, 4);
            return true;
        }
        case 0x58: {                                   // LDR (literal) Xt
            int64_t imm = sext((insn >> 5) & 0x7FFFF, 19) << 2;
            int64_t tgt = (int64_t)orig_addr + imm;
            int64_t n = tgt - (int64_t)copy_addr;
            if (n < -(1LL << 20) || n >= (1LL << 20)) return false;
            uint32_t enc = 0x58000000 | (uint32_t)(((n >> 2) & 0x7FFFF) << 5) |
                          (insn & 0x1F);
            memcpy((void*)copy_addr, &enc, 4);
            return true;
        }
        case 0x90: {                                   // ADRP Xd, label
            int64_t imm = (sext((insn >> 5) & 0x7FFFF, 19) << 2) | ((insn >> 29) & 3);
            imm <<= 12;
            int64_t orig_page = (int64_t)orig_addr & ~0xFFF;
            int64_t tgt_page = orig_page + imm;
            int64_t copy_page = (int64_t)copy_addr & ~0xFFF;
            int64_t n = tgt_page - copy_page;
            if (n < -(1LL << 20) || n >= (1LL << 20)) return false;
            uint32_t enc = 0x90000000 | (uint32_t)(((n >> 12) & 0x7FFFF) << 5) |
                          (insn & 0x1F) | (((uint32_t)(n >> 12) & 3) << 29);
            memcpy((void*)copy_addr, &enc, 4);
            return true;
        }
        default:
            return true;                               // 非 PC 相对，原样保留
    }
}

} // namespace

extern "C" {

// 安装 inline hook。成功返回 true，trampoline_out 收到原函数入口的
// 可执行副本（调用它等价于先执行原函数前 4 条指令再跳 target+16）。
__attribute__((visibility("default")))
bool hook_install(void* target, void* replacement, void** trampoline_out) {
    if ((uintptr_t)target & 3) return false;
    if (g_entry_count >= kMaxHooks) return false;

    uint32_t saved[kCopiedInsns];
    memcpy(saved, target, sizeof saved);

    // trampoline：修正副本 + LDR X16,lit; BR X16; .quad(target+16)
    size_t tr_size = kCopiedInsns * 4 + 16 + 8;
    uint8_t* tr = (uint8_t*)mmap(nullptr, tr_size, PROT_READ | PROT_WRITE,
                                MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (tr == MAP_FAILED) return false;
    // 先原样复制，再在 trampoline 内逐条修正 PC 相对寻址
    for (size_t i = 0; i < kCopiedInsns; i++)
        memcpy(tr + i * 4, &saved[i], 4);
    for (size_t i = 0; i < kCopiedInsns; i++)
        if (!fixup_pcrel(saved[i], (uint64_t)(tr + i * 4),
                         (uint64_t)((uint8_t*)target + i * 4))) {
            munmap(tr, tr_size);
            return false;
        }
    uint64_t ret_addr = (uint64_t)target + kCopiedInsns * 4;
    size_t lit_off = kCopiedInsns * 4;
    // literal 紧跟 LDR（+8 字节），LDR 从自身算偏移
    uint32_t ldr = enc_ldr_lit(16, 8);
    uint32_t br = enc_br(16);
    memcpy(tr + lit_off, &ldr, 4);
    memcpy(tr + lit_off + 4, &br, 4);
    memcpy(tr + lit_off + 8, &ret_addr, 8);
    if (mprotect(tr, tr_size, PROT_READ | PROT_EXEC) != 0) {
        munmap(tr, tr_size);
        return false;
    }

    // 补丁目标函数
    uintptr_t page = (uintptr_t)target & ~0xFFF;
    size_t patch_len;
    if (mprotect((void*)page, 0x1000, PROT_READ | PROT_WRITE) != 0) {
        munmap(tr, tr_size);
        return false;
    }
    int64_t off = (int64_t)(uintptr_t)replacement - (int64_t)(uintptr_t)target - 4;
    if (off >= -(1LL << 27) && off < (1LL << 27)) {
        uint32_t b = enc_b(off);
        memcpy(target, &b, 4);
        patch_len = 4;
    } else {
        // 远距：LDR X16,lit; BR X16; .quad(replacement) @ target
        uint64_t hook_addr = (uint64_t)(uintptr_t)replacement;
        size_t lit = 8;
        uint32_t ldr = enc_ldr_lit(16, lit), br = enc_br(16);
        memcpy(target, &ldr, 4);
        memcpy((uint8_t*)target + 4, &br, 4);
        memcpy((uint8_t*)target + 8, &hook_addr, 8);
        patch_len = 12;
    }
    mprotect((void*)page, 0x1000, PROT_READ | PROT_EXEC);

    __builtin___clear_cache((char*)target, (char*)target + patch_len);
    __builtin___clear_cache((char*)tr, (char*)tr + tr_size);

    HookEntry* e = &g_entries[g_entry_count++];
    e->target = target;
    e->replacement = replacement;
    e->trampoline = tr;
    memcpy(e->saved, saved, sizeof saved);
    e->patch_len = patch_len;
    e->installed = true;
    if (trampoline_out) *trampoline_out = tr;
    logi("inline hook %p->%p successfully! %zu bytes overwritten", target, replacement, patch_len);
    return true;
}

// 卸载：恢复原指令并刷缓存。
__attribute__((visibility("default")))
bool hook_remove(void* target) {
    for (size_t i = 0; i < g_entry_count; i++) {
        if (g_entries[i].target != target || !g_entries[i].installed) continue;
        uintptr_t page = (uintptr_t)target & ~0xFFF;
        mprotect((void*)page, 0x1000, PROT_READ | PROT_WRITE);
        memcpy(target, g_entries[i].saved, sizeof g_entries[i].saved);
        mprotect((void*)page, 0x1000, PROT_READ | PROT_EXEC);
        __builtin___clear_cache((char*)target, (char*)target + 16);
        munmap(g_entries[i].trampoline, 0x1000);
        g_entries[i].installed = false;
        return true;
    }
    return false;
}

} // extern "C"
