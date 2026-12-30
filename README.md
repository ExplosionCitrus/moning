# moning — 鸣潮画质助手

给鸣潮改帧率、改画质、去虚化的 LSPosed 模块。设置页是玻璃质感界面，调完点应用，进游戏生效。

## 当前状态

这个项目是逆向移植的中间状态：**界面和配置链路已经打通，native 侧还有一部分没接完。** 下面按真实情况标注，别当成成品宣传。

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| 帧率上限（30–120） | 已生效 | 游戏进程内直写 `GameUserSettings.ini` 的 `FrameRateLimit`，带目标段回读校验 |
| 反虚化 | 部分生效 | UE 反射链（`UpdateOpacityMaskVal` / `UpdateFade`）已实现，需要客户端结构体偏移命中当前版本 |
| 隐藏 UID | 部分生效 | 同上，走 `UUIText::SetText` + 路径匹配 |
| 自定义登录音乐 | 未接 | 只有界面和配置文件，Wwise 流 hook 还是占位（`wuwa_install_music_hook` 直接返回 false） |
| 自定义登录立绘 | 未接 | 同上，Mono image load hook 未实现 |
| 设备伪装 | 未接 | `install_ui_spoof` 目前只打日志，不真的改设备能力查询 |
| 高级画质参数（41 项 cvar） | 未接 | cvar 列表在 `KURO_CVARS`，但只写日志，未下发到引擎 |
| 分辨率增强 | 未接 | 只写开关文件，native 没有消费点 |
| 预设档位（低/中/高/极高） | 未接 | UI 档位只记录到配置文件，`assets/wuwa/*` 模板还没做 |
| MOD 衣装（内置三套 + 导入 zip） | 部分可用 | 选择、冲突检测、ZIP 结构检查可用；真正换装需要 native 侧接入 |

帧率那条是双通道里的"通道一"，走 ini，所以即使 native 全失败它也生效。

## 怎么用

1. 装 APK
2. LSPosed 里启用本模块，作用域勾选鸣潮
3. 打开 App → 顶部「重新检测」授权 Root
4. 调设置 → 点「应用设置」（会写进游戏目录并回读校验）
5. 点「启动游戏」

配置写在 `/data/user/0/com.kurogame.mingchao/files/moning/`，开关是"文件存在即启用"，关掉会删文件。

## 要求

- Android 8.0+（minSdk 26）、**arm64** 设备（inline hook 引擎只有 AArch64 实现）
- LSPosed
- Root（写游戏配置目录需要；UI 进程用的是 `su`）

## 构建

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

需要：JDK 17、Android SDK 34、NDK 26.1.10909125、CMake 3.22.1。Xposed API 来自 `https://api.xposed.info/`（已在 `settings.gradle.kts` 声明）。

## 代码结构

```
app/src/main/java/com/momodening/mc/hook/
  MainHook.kt        Xposed 入口：加载 so、下发配置路径、写 ini 帧率
  NativeBridge.kt    JNI 桥（so 从模块 APK 的 lib 目录加载）
  WuwaConfig.kt      设置模型 / 持久化 / 开关文件 / ini 补丁
  RootDetector.kt    Root 检测 + 一次性 su 会话执行
  SettingsActivity.kt 桌面设置页（玻璃质感 UI）
  PcMods.kt / PcImport.kt  MOD 衣装库与 ZIP 检查
app/src/main/cpp/
  hook_bridge.cpp         JNI 导出 + 配置路径定义
  wuwa_config.h           路径全局的唯一声明
  wuwa_hook_installer.cpp 安装线程（libUE4 定位、cvar、ui_spoof）
  wuwa_ue_reflection.cpp  UE 反射层（反虚化 / UID 隐藏）
  wuwa_login_chain.cpp    登录音乐 / 立绘（占位）
  And64InlineHook.cpp     AArch64 inline hook 引擎
```
