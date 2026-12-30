package com.momodening.mc.hook

import android.os.Process
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * 鸣潮原生 hook 桥。
 *
 * so 不能直接 System.loadLibrary：模块代码跑在鸣潮进程里，
 * loadLibrary 会去游戏的 nativeLibraryDir 找，找不到模块 APK 里的 so。
 * 这里优先用 LSPosed 提供的 lpparam.modulePath（<apk>!/lib/<abi>/libwuwa_hook.so）。
 */
object NativeBridge {
    private const val LIB = "libwuwa_hook.so"

    @Volatile
    private var loaded = false

    val available: Boolean get() = loaded

    fun loadHookLib(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (loaded) return
        val abi = if (Process.is64Bit()) "arm64-v8a" else "armeabi-v7a"
        for (path in candidates(lpparam, abi)) {
            try {
                System.load(path)
                loaded = true
                XposedBridge.log("Moning: loaded $LIB from $path")
                return
            } catch (t: Throwable) {
                XposedBridge.log("Moning: load failed ($path): $t")
            }
        }
        XposedBridge.log("Moning: loadHookLib FAILED — native 通道不可用，仅通道一（ini）生效")
    }

    private fun candidates(lpparam: XC_LoadPackage.LoadPackageParam, abi: String): List<String> {
        val out = mutableListOf<String>()
        val modulePath = try {
            lpparam.javaClass.getField("modulePath").get(lpparam) as? String
        } catch (_: Throwable) {
            null
        }
        if (!modulePath.isNullOrEmpty()) {
            out.add("$modulePath!/lib/$abi/$LIB")
            val extracted = File(modulePath).parentFile?.resolve("lib/$abi/$LIB")
            if (extracted != null && extracted.isFile) out.add(extracted.absolutePath)
        }
        out.add(LIB)
        return out
    }

    fun setConfigPaths(
        statePath: String,
        flagPath: String,
        modePath: String,
        native120Path: String,
        targetFpsPath: String,
    ) {
        if (!loaded) return
        nativeSetConfigPaths(statePath, flagPath, modePath, native120Path, targetFpsPath)
    }

    fun shutdown() {
        if (loaded) nativeShutdown()
    }

    private external fun nativeSetConfigPaths(
        state: String,
        flag: String,
        mode: String,
        native120: String,
        targetFps: String,
    )

    private external fun nativeShutdown()
}
