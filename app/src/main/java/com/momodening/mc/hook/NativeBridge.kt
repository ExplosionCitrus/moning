package com.momodening.mc.hook

import android.content.Context

/**
 * 鸣潮原生 hook 桥。
 *
 * JNI 签名（自编 libwuwa_hook.so）：
 *   Java_com_momodening_mc_hook_MainHook_setConfigPaths
 *       (JNIEnv*, jobject, jstring state, jstring flag, jstring mode,
 *        jstring native120, jstring targetFps)
 *   Java_com_momodening_mc_hook_MainHook_shutdown()
 *
 * so 由 app/src/main/cpp/ 自编（hook_engine.cpp + hook_bridge.cpp），
 * CMake 产出 libwuwa_hook.so 打入 jniLibs。
 */
object NativeBridge {
    @Volatile private var loaded = false

    fun loadHookLib(ctx: Context) {
        if (loaded) return
        System.loadLibrary("wuwa_hook")
        loaded = true
    }

    /** 对应 MainHook_setConfigPaths：5 个路径参数进入 native 全局变量并派生安装线程。 */
    fun setConfigPaths(
        statePath: String, flagPath: String, modePath: String,
        native120Path: String, targetFpsPath: String,
    ) {
        if (!loaded) return
        _setConfigPaths(statePath, flagPath, modePath, native120Path, targetFpsPath)
    }

    /** 对应 MainHook_shutdown：置 g_stop 协作式停止标志。 */
    fun shutdown() {
        if (!loaded) return
        _shutdown()
    }

    private external fun _setConfigPaths(
        state: String, flag: String, mode: String,
        native120: String, targetFps: String,
    )
    private external fun _shutdown()
}
