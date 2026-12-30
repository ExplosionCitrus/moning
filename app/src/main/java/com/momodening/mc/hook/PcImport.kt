package com.momodening.mc.hook

import java.io.File
import java.util.zip.ZipFile

/**
 * PC 导入管线（移植自原版 PcImport/PcAuto）。
 *
 * 流程：选 WWMI ZIP → PcSource 检查（textures/models/ini 清单）
 * → PcAuto.references 安全解析 ini 引用（只解析数据引用，不执行命令）
 * → PcCheck 兼容检查 → 暂存到工作目录。
 */
object PcImport {

    // —— MOD 源（对标 PcSource）——
    data class PcSource(
        val zip: File,
        val title: String,
        val textures: List<String> = emptyList(),
        val models: List<String> = emptyList(),
        val ini: String? = null,
        val customShader: Boolean = false,
        val missing: Boolean = false,
    )

    // —— ini 引用解析（对标 PcAuto.references，安全解析器）——
    // 只解析 textureoverride/resource/commandlist 段的数据引用；
    // 遇到命令/表达式/脚本/歧义即放弃（返回空）。
    private val direct = Regex(
        """(?i)T_R\d+T\d+([a-z][a-z0-9]{1,47})Md10011(Bangs|Hair|Face|Up|Down|Alpha|Eye|Shoes|Cloth)_D\.dds"""
    )
    private val hex = Regex("[a-f0-9]{8}")

    private class Binding {
        var hash: String? = null
        var next: String? = null
        var filename: String? = null
        var ambiguous = false
    }

    fun references(text: String, ini: String, textures: List<String>): Map<String, String> {
        val base = ini.replace('\\', '/').substringBeforeLast('/', "").let {
            if (it.isEmpty()) "" else "$it/"
        }
        val files = textures.associateBy { it.replace('\\', '/').lowercase() }
        if (files.size != textures.size) return emptyMap()

        val nodes = mutableMapOf<String, Binding>()
        var node: Binding? = null
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.substringBefore(';').trim().lowercase()
            if (line.startsWith('[')) {
                val section = line.removeSurrounding("[", "]").trim()
                node = null
                if (!section.startsWith("textureoverride") &&
                    !section.startsWith("resource") &&
                    !section.startsWith("commandlist")) continue
                if (!line.endsWith(']') || section.length > 512 || nodes.size >= 4096) return emptyMap()
                val fresh = Binding()
                if (nodes.put(section, fresh) != null) return emptyMap()
                node = fresh
                continue
            }
            val current = node ?: continue
            if (line.isEmpty() || line == "if \$object_detected" || line == "endif") continue
            val key = line.substringBefore('=').trim()
            val value = line.substringAfter('=', "").trim().trim('"')
            when (key) {
                "hash" -> {
                    if (current.hash != null || !hex.matches(value)) return emptyMap()
                    current.hash = value
                }
                "filename" -> {
                    if (current.filename != null) current.ambiguous = true
                    current.filename = value
                }
                "this", "run" -> {
                    val ref = value.removePrefix("ref ").trimStart()
                    val prefix = if (key == "this") "resource" else "commandlist"
                    if (current.next != null || !ref.startsWith(prefix) || ref.length > 512)
                        current.ambiguous = true
                    current.next = ref
                }
                else -> if (line.startsWith("if ") || line.startsWith("else") ||
                    key.startsWith("post ") || key.startsWith("pre ")) current.ambiguous = true
            }
        }

        val result = mutableMapOf<String, String>()
        val seen = mutableSetOf<String>()
        for ((section, binding) in nodes) {
            if (!section.startsWith("textureoverride")) continue
            val hash = binding.hash ?: continue
            if (binding.next == null && !binding.ambiguous) continue
            if (!seen.add(hash)) return emptyMap()
            var ref = binding
            // 限制路径深度，忽略循环/条件/缺失目标
            for (depth in 0..8) {
                if (ref.ambiguous) break
                val target = ref.next ?: break
                ref = nodes[target] ?: break
                if (target.startsWith("commandlist")) continue
                if (ref.ambiguous || ref.next != null) break
                val path = ref.filename?.replace('\\', '/')?.removePrefix("./") ?: break
                if (path.length > 1024 || ':' in path ||
                    path.split('/').any { it == "" || it == "." || it == ".." }) break
                files[base.lowercase() + path]?.let { result[hash] = it }
                break
            }
        }
        return result
    }

    // —— ZIP 检查（对标 PcImport 检查流程）——
    /** 打开 WWMI ZIP，提取 textures/models/ini 清单。 */
    fun inspect(zipFile: File): PcSource? = try {
        ZipFile(zipFile).use { z ->
            val entries = z.entries().toList().map { it.name }
            val textures = entries.filter {
                it.endsWith(".dds", true) || it.endsWith(".png", true)
            }
            val models = entries.filter { it.endsWith(".pbd", true) || it.endsWith(".mesh", true) }
            val ini = entries.firstOrNull {
                it.endsWith(".ini", true) && !it.contains('\\')
            }
            PcSource(
                zip = zipFile,
                title = zipFile.name,
                textures = textures,
                models = models,
                ini = ini,
            )
        }
    } catch (_: Exception) {
        null
    }

    /** 完整检查：ZIP + ini 引用解析（对标 PcAuto.read）。 */
    fun read(source: PcSource): Map<String, String>? {
        val ini = source.ini ?: return null
        return try {
            ZipFile(source.zip).use { z ->
                val entry = z.getEntry(ini) ?: return null
                val bytes = z.getInputStream(entry).readBytes()
                references(String(bytes), ini, source.textures)
            }
        } catch (_: Exception) {
            null
        }
    }

    // —— 暂存（对标 PcFiles：指纹校验 + 暂存目录）——
    const val BODY = "NtePeachBody.bin"
    const val BODY_TEX = "NtePeachBodyTex.png"
    const val EXTRA = "NtePeachExtras.bin"
    const val EXTRA_TEX = "NtePeachExtrasTex.png"

    /** 暂存目录指纹（SHA-256，文件名+大小+内容）。 */
    fun fingerprint(folder: File): String {
        val files = folder.list()?.toList()?.sorted() ?: emptyList()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        for (name in files) {
            val f = folder.resolve(name)
            if (!f.isFile || f.length() > 24_000_000L) return ""
            digest.update((name + "/" + f.length() + "/").toByteArray())
            f.inputStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
