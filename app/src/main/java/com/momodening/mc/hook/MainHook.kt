package com.momodening.mc.hook

import android.content.Context
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Xposed 入口（assets/xposed_init 注册）。
 *
 * 工作方式（复刻 v2.0.4 双通道）：
 *  1. 检测鸣潮进程 → 释放/加载自编 hook so（通道二：inline hook）。
 *  2. 通道一：直接写 GameUserSettings.ini（FrameRateLimit 等）。
 *  3. native 侧派生 anti_fade 路径并安装。
 */
class MainHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != WuwaConfig.GAME_PACKAGE) return

        val ctx = lpparam.classLoader.loadClass("android.app.AppGlobals")
            .getStaticField("initialApplication") as? Context
            ?: return

        XposedBridge.log("WuwaGfx: game process $lpparam.packageName, installing hooks")

        // 通道二：自编 hook so（CMake 产出，随 APK 加载）
        NativeBridge.loadHookLib(ctx)

        // 工作目录
        val work = java.io.File("/data/local/tmp/wuwa_gfx_${System.nanoTime() xor 0x5DEECE66DL}")
        work.mkdirs()

        // 通道一：写 ini（FrameRateLimit）
        val settings = WuwaConfig.Settings()
        WuwaConfig.gameIniCandidates()
            .forEach { WuwaConfig.writeFpsLimit(settings, it) }

        // 通道二：native hook（setConfigPaths 5 参数 + strrchr 派生
        // anti_fade / anti_fade_global / anti_fade_char 路径）
        NativeBridge.setConfigPaths(
            statePath = "${work.absolutePath}/state.txt",
            flagPath = "${work.absolutePath}/flag",
            modePath = "${work.absolutePath}/mode",
            native120Path = "${work.absolutePath}/native120",
            targetFpsPath = "${work.absolutePath}/targetfps",
        )
    }
}
