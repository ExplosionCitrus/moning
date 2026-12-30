package com.momodening.mc.hook

import android.app.Application
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Xposed 入口（assets/xposed_init 注册）。
 *
 * 工作方式（双通道）：
 *  1. 通道二：加载自编 hook so（inline hook），配置路径指向 [WuwaConfig.workDir]。
 *  2. 通道一：在游戏进程内直接写 GameUserSettings.ini 的 FrameRateLimit。
 *
 * 注意：handleLoadPackage 阶段 AppGlobals.initialApplication 往往还是 null，
 * 旧实现直接 return 导致整套 hook 不安装。这里改为“现在就取，取不到就等
 * Instrumentation.callApplicationOnCreate”。
 */
class MainHook : IXposedHookLoadPackage {

    private val installed = AtomicBoolean(false)

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != WuwaConfig.GAME_PACKAGE) return

        val app = currentApplication()
        if (app != null) {
            install(lpparam, app)
            return
        }
        try {
            XposedHelpers.findAndHookMethod(
                "android.app.Instrumentation",
                lpparam.classLoader,
                "callApplicationOnCreate",
                Application::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val a = param.args.getOrNull(0) as? Application ?: return
                        install(lpparam, a)
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("Moning: hook Instrumentation failed: $t")
        }
    }

    private fun install(lpparam: XC_LoadPackage.LoadPackageParam, app: Application) {
        if (!installed.compareAndSet(false, true)) return
        XposedBridge.log("Moning: hooking ${lpparam.packageName}")

        // 通道二：先加载 so（模块 so 不在游戏 nativeLibraryDir，走 modulePath）
        NativeBridge.loadHookLib(lpparam)

        val dir = WuwaConfig.workDir()
        Thread({
            NativeBridge.setConfigPaths(
                statePath = "${dir.absolutePath}/state.txt",
                flagPath = "${dir.absolutePath}/force_quality",
                modePath = "${dir.absolutePath}/mode",
                native120Path = "${dir.absolutePath}/native120",
                targetFpsPath = "${dir.absolutePath}/targetfps",
            )
            // 通道一：ini 帧率（游戏进程内写自己的配置目录，无需 root）
            val fps = WuwaConfig.fpsFromConfig(dir)
            val patched = WuwaConfig.applyIniForFps(fps)
            XposedBridge.log("Moning: ini fps=$fps patched=$patched")
        }, "moning-init").apply { isDaemon = true }.start()
    }

    private fun currentApplication(): Application? = try {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? Application
    } catch (_: Throwable) {
        null
    }
}
