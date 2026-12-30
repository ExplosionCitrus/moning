package com.momodening.mc.hook

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 配置中心：设置模型 + 持久化 + 双通道落地。
 *
 * 通道一（ini）：FrameRateLimit 写进 GameUserSettings.ini。
 *   由 [applyIniForFps] 完成，调用点在游戏进程内（MainHook），
 *   因此不需要 root —— 游戏有权限读写自己的配置目录。
 * 通道二（开关文件）：写进 [workDir] 下的一批标志文件，native 侧按
 *   “文件存在即启用”读取。UI 进程无权直接写游戏私有目录，走 root。
 *
 * 约定：所有开关都是“写文件 / 删文件”对称的，关掉即删，
 * 否则 native 的 access() 判断会一直为真（旧版本关不掉开关的根因）。
 */
object WuwaConfig {
    private const val TAG = "Moning"
    private const val PREFS = "moning_settings"

    const val GAME_PACKAGE = "com.kurogame.mingchao"

    /** 双通道共用目录：游戏自己的 files 目录（native 直接读，UI 用 root 写）。 */
    fun workDir(): File = File("/data/user/0/$GAME_PACKAGE/files/moning")

    enum class Preset(val dir: String, val label: String) {
        LOW("low", "低"),
        MEDIUM("medium", "中"),
        HIGH("high", "高"),
        ULTRA("ultra", "极高");

        companion object {
            fun of(dir: String?): Preset = entries.firstOrNull { it.dir == dir } ?: HIGH
        }
    }

    data class Settings(
        var fps: Int = 60,
        var preset: Preset = Preset.HIGH,
        var antiFade: Boolean = false,
        var antiFadeGlobal: Boolean = false,
        var hideUid: Boolean = false,
        var uiSpoof: Boolean = true,
        var forceQuality: Boolean = false,
        var resolutionBoost: Int = 0,
        var loginMusic: Boolean = false,
        var customBg: Boolean = false,
        var firstPerson: Boolean = false,
        var mods: List<PcMods.PcSelection> = emptyList(),
    )

    data class ApplyResult(
        val ok: Boolean,
        val viaRoot: Boolean,
        val message: String,
    )

    // ————————————————————— 持久化 —————————————————————

    fun load(ctx: Context): Settings {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Settings(
            fps = p.getInt("fps", 60).coerceIn(30, 120),
            preset = Preset.of(p.getString("preset", Preset.HIGH.dir)),
            antiFade = p.getBoolean("anti_fade", false),
            antiFadeGlobal = p.getBoolean("anti_fade_global", false),
            hideUid = p.getBoolean("hide_uid", false),
            uiSpoof = p.getBoolean("ui_spoof", true),
            forceQuality = p.getBoolean("force_quality", false),
            resolutionBoost = p.getInt("resolution_boost", 0).coerceIn(0, 4),
            loginMusic = p.getBoolean("login_music", false),
            customBg = p.getBoolean("custom_bg", false),
            firstPerson = p.getBoolean("first_person", false),
            mods = PcMods.decode(p.getString("mods", "").orEmpty()).orEmpty(),
        )
    }

    fun save(ctx: Context, s: Settings) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("fps", s.fps)
            .putString("preset", s.preset.dir)
            .putBoolean("anti_fade", s.antiFade)
            .putBoolean("anti_fade_global", s.antiFadeGlobal)
            .putBoolean("hide_uid", s.hideUid)
            .putBoolean("ui_spoof", s.uiSpoof)
            .putBoolean("force_quality", s.forceQuality)
            .putInt("resolution_boost", s.resolutionBoost)
            .putBoolean("login_music", s.loginMusic)
            .putBoolean("custom_bg", s.customBg)
            .putBoolean("first_person", s.firstPerson)
            .putString("mods", PcMods.encode(s.mods))
            .apply()
    }

    // ————————————————————— 通道二：开关文件 —————————————————————

    /** 文件名 → 内容；内容为 null 表示该开关关闭、需要删除文件。 */
    fun filePlan(s: Settings): Map<String, String?> = linkedMapOf(
        "targetfps" to "${s.fps}\n",
        "native120" to if (s.fps >= 120) "1\n" else null,
        "preset" to "${s.preset.dir}\n",
        "resolution_boost" to if (s.resolutionBoost > 0) "${s.resolutionBoost}\n" else null,
        "anti_fade" to if (s.antiFade) "1\n" else null,
        "anti_fade_global" to if (s.antiFade && s.antiFadeGlobal) "1\n" else null,
        "hide_uid" to if (s.hideUid) "1\n" else null,
        "force_quality" to if (s.forceQuality) "1\n" else null,
        "ui_spoof" to if (s.uiSpoof) "1\n" else null,
        "login_music" to if (s.loginMusic) "1\n" else null,
        "custom_bg" to if (s.customBg) "1\n" else null,
        "first_person" to if (s.firstPerson) "1\n" else null,
        "mods" to if (s.mods.isEmpty()) null else PcMods.encode(s.mods) + "\n",
    )

    /**
     * 落地全部开关。
     * 跑在游戏进程内（MainHook）时直接写；跑在模块 UI 进程时走一次 su 会话。
     */
    fun applyAll(s: Settings, dir: File = workDir()): ApplyResult {
        val plan = filePlan(s)

        if (dir.isDirectory && dir.canWrite()) {
            val direct = runCatching {
                plan.forEach { (name, content) -> writeOne(dir, name, content) }
                dir.setReadable(true, false)
                dir.setExecutable(true, false)
                dir.setWritable(true, false)
                true
            }.getOrDefault(false)
            if (direct) return ApplyResult(true, false, "已写入 ${plan.size} 个开关（进程内直写）")
        }

        val script = buildString {
            append("mkdir -p ").append(shellQuote(dir.absolutePath)).append('\n')
            for ((name, content) in plan) {
                val path = dir.resolve(name).absolutePath
                if (content == null) {
                    append("rm -f ").append(shellQuote(path)).append('\n')
                } else {
                    append("printf %s ").append(shellQuote(content))
                        .append(" > ").append(shellQuote(path)).append('\n')
                }
            }
            // 目录 0777 / 文件 0666：让游戏进程读得到
            append("chmod 0777 ").append(shellQuote(dir.absolutePath)).append('\n')
            append("chmod 0666 ").append(shellQuote(dir.absolutePath)).append("/* 2>/dev/null\nexit 0\n")
        }

        if (!RootDetector.execScript(script)) {
            return ApplyResult(false, true, "Root 写入失败：请先授权 Root（设置页顶部检测）")
        }

        val expected = plan["targetfps"].orEmpty().trim()
        val actual = RootDetector.readText(dir.resolve("targetfps").absolutePath).orEmpty().trim()
        return if (actual == expected) {
            ApplyResult(true, true, "已写入 ${plan.size} 个开关（root），游戏启动时生效")
        } else {
            ApplyResult(false, true, "回读校验失败：期望 $expected，实际 '$actual'")
        }
    }

    private fun writeOne(dir: File, name: String, content: String?) {
        val f = dir.resolve(name)
        if (content == null) {
            if (f.exists()) f.delete()
        } else {
            f.writeText(content)
            f.setReadable(true, false)
        }
    }

    private fun shellQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    // ————————————————————— 通道一：ini 帧率 —————————————————————

    /** 游戏 UserSettings 候选路径（游戏进程内可读，UI 进程读不到）。 */
    fun gameIniCandidates(): List<File> {
        val out = mutableListOf<File>()
        for (uid in listOf("0", "10")) {
            val root = File("/data/user/$uid/$GAME_PACKAGE")
            if (!root.exists()) continue
            root.walkTopDown()
                .filter { it.name == "GameUserSettings.ini" }
                .take(10)
                .forEach { out.add(it) }
        }
        return out.distinctBy { it.absolutePath }
    }

    /** 从通道二的文件里读出目标帧率（游戏进程内调用）。 */
    fun fpsFromConfig(dir: File = workDir()): Int =
        dir.resolve("targetfps").takeIf { it.isFile }
            ?.readText()?.trim()?.toIntOrNull()?.coerceIn(30, 120) ?: 60

    /** 把 fps 写进所有 ini 候选（游戏进程内调用，不需要 root）。 */
    fun applyIniForFps(fps: Int): Int {
        val limit = "$fps.000000"
        var ok = 0
        for (ini in gameIniCandidates()) {
            val patched = try {
                var text = ini.readText()
                text = patchSection(text, SECTION_ENGINE, limit)
                text = patchSection(text, SECTION_HT, limit)
                ini.writeText(text)
                val back = ini.readText()
                sectionValue(back, SECTION_HT, "FrameRateLimit") == limit ||
                    sectionValue(back, SECTION_ENGINE, "FrameRateLimit") == limit
            } catch (t: Throwable) {
                Log.e(TAG, "ini patch failed: $ini", t)
                false
            }
            if (patched) ok++ else Log.e(TAG, "WUWA_FPS_VERIFY_FAILED $ini")
        }
        return ok
    }

    private const val SECTION_ENGINE = "[/Script/Engine.GameUserSettings]"
    private const val SECTION_HT = "[/Script/HTGame.HTGameUserSettings]"

    /** 在指定 section 内设置 FrameRateLimit；段不存在则整段追加。 */
    private fun patchSection(text: String, section: String, limit: String): String {
        val lines = text.lines().toMutableList()
        val head = lines.indexOfFirst { it.trim().equals(section, ignoreCase = true) }
        if (head < 0) {
            val tail = if (text.endsWith("\n")) "" else "\n"
            return "$text$tail\n$section\nFrameRateLimit=$limit\n"
        }
        var end = lines.size
        for (i in head + 1 until lines.size) {
            if (lines[i].trim().startsWith("[")) {
                end = i
                break
            }
        }
        var replaced = false
        for (i in head + 1 until end) {
            if (lines[i].trim().startsWith("FrameRateLimit=", ignoreCase = true)) {
                lines[i] = "FrameRateLimit=$limit"
                replaced = true
            }
        }
        if (!replaced) lines.add(head + 1, "FrameRateLimit=$limit")
        return lines.joinToString("\n")
    }

    /** 只读目标 section 里的某个键（旧版是在整文件里搜，会假成功）。 */
    private fun sectionValue(text: String, section: String, key: String): String? {
        val lines = text.lines()
        val head = lines.indexOfFirst { it.trim().equals(section, ignoreCase = true) }
        if (head < 0) return null
        for (i in head + 1 until lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("[")) return null
            if (line.startsWith("$key=", ignoreCase = true)) return line.substringAfter('=').trim()
        }
        return null
    }

    // ————————————————————— 资源导入 —————————————————————

    /** 复制导入文件到工作目录（root 写入）。 */
    fun copyIntoWorkDir(ctx: Context, uri: android.net.Uri, targetName: String): Boolean {
        val dir = workDir()
        val tmp = File(ctx.cacheDir, targetName)
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            } ?: return false
            val ok = RootDetector.execScript(
                buildString {
                    append("mkdir -p ").append(shellQuote(dir.absolutePath)).append('\n')
                    val dst = dir.resolve(targetName).absolutePath
                    append("cp ").append(shellQuote(tmp.absolutePath)).append(' ')
                        .append(shellQuote(dst)).append('\n')
                    append("chmod 0666 ").append(shellQuote(dst)).append('\n')
                    append("chmod 0777 ").append(shellQuote(dir.absolutePath)).append("\nexit 0\n")
                },
            )
            tmp.delete()
            ok
        } catch (t: Throwable) {
            Log.e(TAG, "import failed: $targetName", t)
            tmp.delete()
            false
        }
    }
}
