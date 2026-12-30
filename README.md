# 鸣潮画质助手 (wuwa-gfx)

鸣潮画质增强 Xposed 模块（仅鸣潮 `com.kurogame.mingchao`）。自维护 git 仓库，
自写全部源码：hook 引擎、JNI 桥、UE 反射层、登录链路、配置管理、DDS 解码器、预设模板。

## 架构（双通道）

```
LSPosed ──assets/xposed_init──> com.momodening.mc.hook.MainHook
                                    │
              ┌─────────────────────┴──────────────────────┐
     通道一（Java 写 UE ini）                    通道二（native inline hook）
     WuwaConfig.applyAll                       libwuwa_hook.so（自编）
     GameUserSettings.ini:                        ├─ And64InlineHook：mprotect+补丁+缓存刷新
       [/Script/Engine.GameUserSettings]          ├─ hook_bridge：JNI 桥 + 安装线程
       [/Script/HTGame.HTGameSettings]            ├─ wuwa_hook_installer：安装器
       FrameRateLimit=<fps>.000000                ├─ wuwa_ue_reflection：UE 反射 + 反虚化 + UID
     （带回读校验 + Root su 兜底）                ├─ wuwa_login_chain：登录音乐 + 角色
                                                   └─ 9 个 native 标志文件开关
```

## 源码清单

| 层 | 文件 | 说明 |
|---|---|---|
| hook 引擎 | `cpp/And64InlineHook.cpp/.hpp` | A64 inline hook 引擎（公开源码，Apache-2.0） |
| JNI 桥 | `cpp/hook_bridge.cpp` | `setConfigPaths`（5 路径派生 anti_fade）、`shutdown`、安装线程 |
| 安装器 | `cpp/wuwa_hook_installer.cpp` | libUE4 基址解析、Tick/score/pace hook、cvar 41 键、设备伪造导出面 |
| UE 反射 | `cpp/wuwa_ue_reflection.cpp` | FUObjectArray/FName 解析、FindUClassByName/FindUFunction/ResolveNative、反虚化 Mask/FadeDetour、UID SetText hook |
| 登录链路 | `cpp/wuwa_login_chain.cpp` | Wwise 流音乐替换、Mono image load 角色替换（build 指纹） |
| 配置 | `java/.../WuwaConfig.kt` | ini 双段写入 + 回读校验 + Root 兜底 + 预设管理 + applyAll 双通道 |
| Root | `java/.../RootDetector.kt` | 一次 su 会话探测、管理器识别、su 读写兜底 |
| MOD 库 | `java/.../PcMods.kt` | 鸣潮衣装选择 + 冲突检测 + PcCheck 兼容枚举 + Frost 内置衣装 |
| PC 导入 | `java/.../PcImport.kt` | WWMI ZIP 检查 + 安全引用解析（只解析数据引用）+ 暂存指纹 |
| 入口 | `java/.../MainHook.kt` | Xposed 入口，鸣潮包作用域，双通道加载 |
| UI | `java/.../SettingsActivity.kt` | 设置界面（帧率/档位/anti_fade/设备伪造/分辨率/登录音乐+导入/背景/第一人称/ROOT/MOD/启动游戏） |
| DDS 解码 | `java/.../media/DdsDecoder.kt` | 纯 Kotlin DDS 解码（BC1/BC3/BC4/BC7 → RGBA8888） |
| 预设 | `assets/wuwa/{low,medium,high}/` | 自写 UE 画质模板（Engine/DeviceProfiles/UE4CommandLine） |

## 功能面

- **帧率**：30–120fps（ini 可见 + Tick hook + ANativeWindow_setFrameRate，120 走 native120 通道）
- **画质**：low/medium/high 预设 + 高级参数（`r.Kuro.*` 41 键 cvar）
- **反虚化**：角色淡入淡出移除（UE 反射定位 UpdateOpacityMaskVal/UpdateFade → 强制 opacity=1.0）
- **UID 隐藏**：大世界右下角 UID（UUIText::SetText + 路径匹配）
- **登录音乐**：5 曲替换为自定义 .wem（UI 导入）
- **登录角色**：Mono image load 替换（build 指纹 3.8.1/4.0.0）
- **设备伪造**：LGUI 能力查询强制 true（4 入口 + 12 探针槽）
- **MOD 衣装**：内置（桃月流羽/守岸人/绯雪）+ PC WWMI ZIP 导入（安全解析 + 兼容检查）
- **Root 授权**：Magisk/KernelSU/SukiSU/APatch 检测 + SELinux + su 写入兜底

## 编译验证

```bash
# C++ 五文件（宿主机 g++ 实测零错）
cd app/src/main/cpp
for f in And64InlineHook hook_bridge wuwa_hook_installer \
         wuwa_ue_reflection wuwa_login_chain; do
  g++ -std=c++17 -O2 -Wall -Wextra -I<jni-shim> -c $f.cpp -o /tmp/$f.o
done
```

## 构建

```bash
./gradlew assembleRelease
# 产物 app/build/outputs/apk/release/app-release.apk
# LSPosed 启用，作用域勾选 com.kurogame.mingchao
```

## 设计要点

- **包名/类名全自有**：`com.momodening.mc`，Xposed 入口 `com.momodening.mc.hook.MainHook`
- **双通道配置**：ini 写入（游戏设置页可见）+ inline hook（运行时参数），回读校验
- **配置文件通道**：安装线程按文件存在即启用（targetfps/native120/anti_fade×2/flag/
  login_music/custom_bg/first_person/resolution_boost）
- **UE 反射链**：FindUClassByName → FindUFunction → ResolveNative（exec thunk 扫描）→ A64HookFunction
- **协作式停止**：`shutdown()` 置停止标志，安装线程轮询退出
