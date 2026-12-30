package com.momodening.mc.hook

import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Root 检测与授权（特征优先、命令兜底，一次 su 会话内完成全部探测）。
 *
 * 检测项：id -u（授权判定）+ magisk/ksud/apd 版本 + 路径特征 + SELinux 状态。
 * Root 管理器识别：Magisk / KernelSU / KernelSU Next / SukiSU / APatch / 未知。
 */
object RootDetector {

    enum class RootManager(val displayName: String) {
        MAGISK("Magisk"),
        KERNELSU("KernelSU"),
        KERNELSU_NEXT("KernelSU Next"),
        SUKISU("SukiSU"),
        APATCH("APatch"),
        UNKNOWN("未知"),
        NONE("未检测到"),
    }

    data class RootStatus(
        val granted: Boolean = false,
        val manager: RootManager = RootManager.NONE,
        val version: String? = null,
        val selinux: String? = null,
        val installedNotGranted: Boolean = false,
        val raw: String = "",
    ) {
        val selinuxEnforcing: Boolean
            get() = selinux?.lowercase(Locale.US)?.contains("enforcing") == true
    }

    private const val PROBE = """
        echo '@@id'; id -u
        echo '@@magisk'; (magisk -v 2>/dev/null) || true
        echo '@@ksud'; (ksud -V 2>/dev/null) || (ksud --version 2>/dev/null) || true
        echo '@@apd'; (apd -V 2>/dev/null) || true
        echo '@@paths'
        for p in /data/adb/ksu /data/adb/ap /data/adb/modules /data/adb/sukisu /sbin/magisk /debug_ramdisk/magisk /system/bin/magisk /system/bin/ksud /system/bin/apd; do
          [ -e "${'$'}p" ] && echo "P:${'$'}p"
        done
        true
        echo '@@selinux'; (getenforce 2>/dev/null) || (cat /sys/fs/selinux/enforce 2>/dev/null) || true
        echo '@@props'; getprop ro.build.version.release; getprop ro.build.version.sdk
    """

    data class ShellResult(val stdout: String, val ok: Boolean)

    /**
     * 执行一次性 su 命令。
     *
     * 旧实现先把输出流读干净再 waitFor：su 授权弹窗没人点时会永久阻塞，
     * timeout 形同虚设。现在读流放到守护线程，超时直接 destroy。
     */
    private fun suRun(command: String, timeoutMs: Long = 15_000): ShellResult {
        return try {
            val proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = StringBuffer()
            val reader = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { r ->
                        var line = r.readLine()
                        while (line != null) {
                            out.append(line).append('\n')
                            line = r.readLine()
                        }
                    }
                } catch (_: Throwable) {
                    // 流被 destroy 打断是预期路径
                }
            }
            reader.isDaemon = true
            reader.start()
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroy()
                reader.join(500)
            }
            ShellResult(
                stdout = if (finished) out.toString() else "",
                ok = finished && proc.exitValue() == 0,
            )
        } catch (_: Throwable) {
            ShellResult("", false)
        }
    }

    private fun parseSections(stdout: String): Map<String, String> {
        val sections = mutableMapOf<String, String>()
        var current: String? = null
        val sb = StringBuilder()
        for (line in stdout.lines()) {
            if (line.startsWith("@@") && line.length > 2) {
                if (current != null) sections[current] = sb.toString().trim()
                current = line.substring(2)
                sb.clear()
            } else if (current != null) {
                sb.appendLine(line)
            }
        }
        if (current != null) sections[current] = sb.toString().trim()
        return sections
    }

    fun detect(): RootStatus {
        val shell = suRun(PROBE.trimIndent())
        if (!shell.ok) return RootStatus(granted = false, raw = shell.stdout)
        val sections = parseSections(shell.stdout)

        val idOut = sections["id"].orEmpty()
        val granted = idOut.trim() == "0"

        val magiskOut = sections["magisk"].orEmpty()
        val ksudOut = sections["ksud"].orEmpty()
        val apdOut = sections["apd"].orEmpty()
        val paths = sections["paths"].orEmpty()

        val hasKsu = paths.contains("/data/adb/ksu") || ksudOut.isNotEmpty()
        val hasApatch = paths.contains("/data/adb/ap") || apdOut.isNotEmpty()
        val hasMagisk = paths.contains("magisk") || magiskOut.isNotEmpty()

        val manager = when {
            hasKsu && ksudOut.contains("next", true) -> RootManager.KERNELSU_NEXT
            hasKsu -> RootManager.KERNELSU
            hasApatch -> RootManager.APATCH
            hasMagisk -> RootManager.MAGISK
            else -> RootManager.UNKNOWN
        }
        val version = when (manager) {
            RootManager.MAGISK -> magiskOut.ifEmpty { null }
            RootManager.KERNELSU, RootManager.KERNELSU_NEXT -> ksudOut.ifEmpty { null }
            RootManager.APATCH -> apdOut.ifEmpty { null }
            else -> null
        }
        val selinux = sections["selinux"].orEmpty().ifEmpty { null }

        return RootStatus(
            granted = granted,
            manager = if (granted) manager else RootManager.NONE,
            version = version,
            selinux = selinux,
            installedNotGranted = !granted && (hasMagisk || hasKsu || hasApatch),
            raw = shell.stdout,
        )
    }

    /** 执行一段 shell 脚本（root），返回是否成功。 */
    fun execScript(script: String, timeoutMs: Long = 30_000): Boolean =
        suRun(script, timeoutMs).ok

    /** root 读文件。 */
    fun readText(path: String): String? {
        val r = suRun("cat '$path' 2>/dev/null")
        return r.stdout.takeIf { r.ok && it.isNotEmpty() }
    }

    /** root 写文件（base64 传输，避免引号/换行问题）。 */
    fun writeText(path: String, content: String): Boolean {
        val b64 = Base64.getEncoder().encodeToString(content.toByteArray())
        return suRun("echo '$b64' | base64 -d > '$path'").ok
    }
}
