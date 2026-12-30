# 鸣潮画质助手 (wuwa-gfx)

鸣潮画质增强 Xposed 模块。**全部自写**：hook 引擎（C++）、JNI 桥、配置管理、
DDS 解码器（Kotlin）、预设模板——无任何提取的第三方二进制，自维护 git 仓库。

## 架构（双通道）

```
LSPosed ──assets/xposed_init──> com.momodening.mc.hook.MainHook
                                    │
              ┌─────────────────────┴──────────────────────┐
     通道一（Java 写 UE ini）                    通道二（native inline hook）
     WuwaConfig.writeFpsLimit                   libwuwa_hook.so（自编）
     GameUserSettings.ini:                        ├─ hook_engine：mprotect+补丁+缓存刷新
       [/Script/Engine.GameUserSettings]          ├─ hook_bridge：JNI 桥 + 安装线程
       [/Script/HTGame.HTGameUserSettings]        ├─ tick/console trampoline（替换-透传）
       FrameRateLimit=<fps>.000000                └─ rt_ui_spoof_* 导出面
     （带回读校验）
```

## 自写内容

| 层 | 文件 | 说明 |
|---|---|---|
| hook 引擎 | `app/src/main/cpp/hook_engine.cpp` | A64 inline hook：4 指令备份、B/字面池补丁、trampoline PC 相对修正（B/BL/ADR/ADRP/LDR-literal）、mprotect RWX 分离、`__clear_cache` |
| JNI 桥 | `app/src/main/cpp/hook_bridge.cpp` | `setConfigPaths`（5 路径→派生 anti_fade→pthread 安装线程）、`shutdown`、`tick/console trampoline`、`rt_ui_spoof_*` |
| 自测 | `app/src/main/cpp/engine_selftest.cpp` | 宿主机实测：install→替换 105✓、trampoline 透传 12✓、卸载恢复 2✓ |
| 配置 | `app/src/main/java/com/momodening/mc/hook/WuwaConfig.kt` | ini 双段写入 + 回读校验 + 预设管理 |
| 入口 | `app/src/main/java/com.momodening.mc.hook.MainHook.kt` | Xposed 入口，鸣潮三包名作用域 |
| DDS 解码 | `app/src/main/java/com/momodening/mc/media/DdsDecoder.kt` | 纯 Kotlin DDS 解码（BC1/BC3/BC4/BC7 块解码，输出 RGBA8888） |
| 预设 | `app/src/main/assets/wuwa/{low,medium,high}/` | 自写 UE 画质模板（Engine/DeviceProfiles/UE4CommandLine） |

## 编译验证（已跑通）

```bash
cd app/src/main/cpp
g++ -std=c++17 -O2 engine_selftest.cpp hook_engine.cpp -o engine_test
./engine_test   # ALL ENGINE TESTS PASSED
```

## 构建

```bash
./gradlew assembleRelease
# 产物 app/build/outputs/apk/release/app-release.apk
# LSPosed 启用，作用域勾选 com.kurogame.mingchao（+bilibili/global）
```

## 设计要点

- **包名/类名全自有**：`com.momodening.mc`，Xposed 入口 `com.momodening.mc.hook.MainHook`
- **双通道配置**：ini 写入（游戏设置页可见）+ inline hook（运行时参数）
- **anti_fade**：native 从 statePath 派生 `anti_fade`/`anti_fade_global`/`anti_fade_char`/`current_char`/`char_list` 路径
- **UI 设备伪造**：`rt_ui_spoof_*` 导出面 + 探针槽
- **协作式停止**：`shutdown()` 置停止标志，安装线程/tick 循环轮询退出
