package com.momodening.mc.hook

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 鸣潮配置管理——双通道配置。
 *
 * 通道一（本类）：直接写 GameUserSettings.ini
 *   [/Script/Engine.GameUserSettings]   FrameRateLimit=<fps>.000000
 *   [/Script/HTGame.HTGameUserSettings] FrameRateLimit=<fps>.000000
 *   带回读校验。
 *
 * 预设资产：assets/wuwa/{low,medium,high}/Engine.ini 等（自写模板）。
 */
object WuwaConfig {
    private const val TAG = "WuwaGfx"

    const val GAME_PACKAGE = "com.kurogame.mingchao"

    /** 游戏 UserSettings 候选路径。 */
    fun gameIniCandidates(): List<File> {
        val out = mutableListOf<File>()
        for (pkg in listOf(GAME_PACKAGE)) {
            for (uid in listOf("0", "10")) {
                val root = File("/data/user/$uid/$pkg")
                if (!root.exists()) continue
                root.walkTopDown()
                    .filter { it.name == "GameUserSettings.ini" }
                    .take(10)
                    .forEach { out.add(it) }
            }
        }
        return out.distinctBy { it.absolutePath }
    }

    enum class Preset(val dir: String) { LOW("low"), MEDIUM("medium"), HIGH("high"), ULTRA("ultra") }

    data class Settings(
        var fps: Int = 60,
        var preset: Preset = Preset.HIGH,
        var antiFadeEnabled: Boolean = false,
        var antiFadeGlobal: Boolean = false,
        var antiFadeChar: String = "",
        var forceQuality: Boolean = false,
        var loginMusicEnabled: Boolean = false,
        var customBg: Boolean = false,
        var firstPerson: Boolean = false,
        var resolutionBoost: Int = 0,
    )

    /** 在 section 段内设置 FrameRateLimit=<limit>；段缺失则追加。 */
    private fun patchSection(text: String, section: String, limit: String): String {
        val idx = text.indexOf(section)
        if (idx < 0) return "$text\n$section\n$limit\n"
        val secEnd = text.indexOf("[", idx + section.length).takeIf { it > 0 } ?: text.length
        val body = text.substring(idx + section.length, secEnd)
        val patched = if (body.contains("FrameRateLimit=")) {
            body.replace(Regex("^FrameRateLimit=.*$", RegexOption.MULTILINE), limit)
        } else body.trimEnd() + "\n$limit\n"
        return text.substring(0, idx + section.length) + patched + text.substring(secEnd)
    }

    /** native hook 工作目录（与 MainHook.loadIntoGame 的 work 一致）。 */
    fun workDir(): File =
        File("/data/user/0/$GAME_PACKAGE/files/wuwa_gfx").apply { mkdirs() }

    /** 应用全部设置：ini 帧率 + native 开关文件（anti_fade/targetfps/native120/flag）。 */
    fun applyAll(settings: Settings, workDir: File = workDir()) {
        // 通道一：ini 帧率写入（带回读校验 + Root 兜底）
        gameIniCandidates().forEach { writeFpsLimit(settings, it) }

        // 通道二：native 开关文件（安装线程按文件存在即启用）
        // targetfps：帧率目标（tick_cb 读取）
        File("${workDir.absolutePath}/targetfps").writeText("${settings.fps}\n")
        // native120：原生 120 通道（fps=120 时启用）
        if (settings.fps >= 120) File("${workDir.absolutePath}/native120").writeText("1\n")
        // anti_fade / anti_fade_char：反虚化开关（桥层从 state 路径派生）
        val antiFade = File("${workDir.absolutePath}/anti_fade")
        if (settings.antiFadeEnabled) antiFade.writeText("1\n") else antiFade.delete()
        val antiFadeChar = File("${workDir.absolutePath}/anti_fade_char")
        if (settings.antiFadeEnabled) antiFadeChar.writeText("1\n") else antiFadeChar.delete()
        // flag：高级画质参数（test_mode：120fps+score hooks）
        if (settings.forceQuality) File("${workDir.absolutePath}/flag").writeText("1\n")
        // 登录音乐 / 自定义背景 / 第一人称 / 分辨率增强（native 标志文件）
        if (settings.loginMusicEnabled) File("${workDir.absolutePath}/login_music").writeText("1\n")
        if (settings.customBg) File("${workDir.absolutePath}/custom_bg").writeText("1\n")
        if (settings.firstPerson) File("${workDir.absolutePath}/first_person").writeText("1\n")
        if (settings.resolutionBoost > 0)
            File("${workDir.absolutePath}/resolution_boost").writeText("${settings.resolutionBoost}\n")
    }

    /** 通道一：写 FrameRateLimit，带回读校验；直写失败走 Root 兜底。 */
    fun writeFpsLimit(settings: Settings, ini: File): Boolean {
        if (!ini.exists()) return false
        val limit = "${settings.fps}.000000"
        var text = ini.readText()
        text = patchSection(text, "[/Script/Engine.GameUserSettings]", limit)
        text = patchSection(text, "[/Script/HTGame.HTGameSettings]", limit)

        val direct = try {
            ini.writeText(text)
            Regex("^FrameRateLimit=${settings.fps}\\.000000$", RegexOption.MULTILINE)
                .containsMatchIn(ini.readText())
        } catch (_: Exception) {
            false
        }
        if (direct) return true

        // Root 兜底：su 写 + 回读校验
        val rootOk = RootDetector.suWriteText(ini.absolutePath, text)
        if (rootOk) {
            val readBack = RootDetector.suReadText(ini.absolutePath)
            return Regex("^FrameRateLimit=${settings.fps}\\.000000$", RegexOption.MULTILINE)
                .containsMatchIn(readBack ?: "")
        }
        Log.e(TAG, "WUWA_FPS_VERIFY_FAILED $ini")
        return false
    }

    /** 复制预设资产到工作目录。 */
    fun extractPreset(ctx: Context, preset: Preset, dest: File): Map<String, File> {
        dest.mkdirs()
        val out = mutableMapOf<String, File>()
        for (name in listOf("Engine.ini", "DeviceProfiles.ini", "UE4CommandLine.txt")) {
            val f = File(dest, name)
            try {
                ctx.assets.open("wuwa/${preset.dir}/$name").use { input ->
                    f.outputStream().use { input.copyTo(it) }
                }
                out[name] = f
            } catch (_: Exception) { /* 该档位可能缺资产 */ }
        }
        return out
    }

    fun logState(settings: Settings) {
        Log.i(TAG, "fps=${settings.fps} preset=${settings.preset} antiFade=${settings.antiFadeEnabled}")
    }
}
