#ifndef HOOK_ENGINE_H
#define HOOK_ENGINE_H
#include <stdbool.h>
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif

/** 安装 inline hook。trampoline_out 收到原函数的可执行副本。 */
bool hook_install(void* target, void* replacement, void** trampoline_out);
/** 卸载并恢复原指令。 */
bool hook_remove(void* target);

#ifdef __cplusplus
}
#endif
#endif
