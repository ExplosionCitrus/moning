// engine_selftest.cpp —— hook 引擎自测（aarch64 宿主 = arm64 目标）
// 目标函数放 mmap RWX 页（模拟被 hook 的库 .text），避开宿主对主程序
// text 页的保护限制，也更贴近真实 inline hook 场景。
//
// 编译：g++ -std=c++17 -O2 engine_selftest.cpp hook_engine.cpp -o engine_test
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <sys/mman.h>
#include "hook_engine.h"

static int replacement_calls = 0;

// 目标函数机器码（arm64）：
//   sub w0, w0, #1     51000400
//   b 2f               14000002      <- PC 相对寻址（验证 fixup）
// 1: add w0, w0, #8    11002000
// 2: lsl w0, w0, #1    531f7800
//   ret                d65f03c0
static const uint32_t kTargetCode[] = {
    0x51000400, 0x14000002, 0x11002000, 0x531f7800, 0xd65f03c0,
};

static int replacement(int x) {
    replacement_calls++;
    return x + 100;
}

int main() {
    void* page = mmap(nullptr, 0x1000, PROT_READ | PROT_WRITE | PROT_EXEC,
                      MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (page == MAP_FAILED) { perror("mmap"); return 1; }
    memcpy(page, kTargetCode, sizeof kTargetCode);
    void* target = page;
    fprintf(stderr, "target=%p\n", target);

    void* tr = nullptr;
    bool ok = hook_install(target, (void*)replacement, &tr);
    fprintf(stderr, "install: %s trampoline=%p\n", ok ? "OK" : "FAIL", tr);
    if (!ok) return 1;

    int a = ((int (*)(int))target)(5);
    fprintf(stderr, "target(5) -> %d (expect 105) replacement_calls=%d\n", a, replacement_calls);
    if (a != 105) return 1;

    int b = ((int (*)(int))tr)(7);
    fprintf(stderr, "trampoline(7) -> %d (expect 12)\n", b);
    if (b != 12) return 1;

    hook_remove(target);
    int c = ((int (*)(int))target)(2);
    fprintf(stderr, "after remove target(2) -> %d (expect 2)\n", c);
    if (c != 2) return 1;

    fprintf(stderr, "ALL ENGINE TESTS PASSED\n");
    return 0;
}
