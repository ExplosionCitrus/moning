package com.momodening.mc.hook

import java.io.File

/**
 * MOD 素材库核心（移植自原版 PcMods/PcCheck/PcFrost/PcGarment 模型层）。
 *
 * 选择管理：PcSelection 列表 + 冲突检测（桃月流羽需单独使用 / 最多两套 /
 * 部位冲突）+ 编码持久化（pc_items_v2）。
 * 兼容检查：PcCheck 枚举（支持导入 / 模型 / 仅贴图 / 着色器跳过 / 缺文件…）。
 * 内置衣装：PcFrost（绯雪-绯提梦雪，marker Feixue|Body）。
 * 网格转换：PcSlot/PcAxes（部位槽 + 坐标系，含 IUNO_CM 厘米校准）。
 */
object PcMods {

    // —— 部位槽与坐标系（对标 PcSlot/PcAxes）——
    enum class PcSlot { SKIRT, WINGS, OUTFIT, PARTICLES }
    enum class PcAxes { Y_UP, Z_UP, Z_UP_REVERSE, Y_UP_REVERSE, IUNO_CM }

    // —— MOD 选择（对标 PcSelection）——
    data class PcSelection(val id: String, val title: String)

    // 内置选择（对标 builtIns：桃月流羽 / 守岸人海色 / 绯雪 + 冬季变体）
    val peach = PcSelection("builtin-iuno-peach", "尤诺 · 桃月流羽（测试）")
    val lucia = PcSelection("original-lucia-trial", "尤诺 · 露西亚衣装（测试）")
    val frost = PcSelection("builtin-feixue-feitimengxue", "绯雪-绯提梦雪")
    val sea = PcSelection("builtin-shorekeeper-sea", "守岸人 · 澄灵海色")
    val builtIns = listOf(peach, sea, frost)

    private val choices = builtIns + lucia

    // —— 冲突检测（对标 PcMods.conflict）——
    enum class Conflict(val zh: String) {
        PEACH("桃月流羽需单独使用，请取消其他选项"),
        SLOTS("最多同时选择两套服装"),
        IMPORT("这些 MOD 占用相同部位或无法同时使用，请调整勾选"),
    }

    fun retired(id: String?) = id == "builtin-gold-wings"

    fun conflict(items: List<PcSelection>): Conflict? {
        if (items.any { retired(it.id) }) return Conflict.IMPORT
        if (items.size <= 1) return null
        if (peach in items) return Conflict.PEACH
        if (items.size > 2) return Conflict.SLOTS
        return Conflict.IMPORT
    }

    // —— 选择管理（对标 toggle/ordered/encode/decode）——
    fun ordered(items: List<PcSelection>): List<PcSelection> {
        val ranks = choices.map { it.id }
        return items.filterNot { retired(it.id) }
            .distinctBy { it.id }
            .sortedWith(compareBy<PcSelection> {
                ranks.indexOf(it.id).takeIf { n -> n >= 0 } ?: ranks.size
            }.thenBy { it.id })
    }

    fun toggle(items: List<PcSelection>, item: PcSelection): List<PcSelection> =
        if (items.any { it.id == item.id }) items.filterNot { it.id == item.id }
        else ordered(items + item)

    fun encode(items: List<PcSelection>) = ordered(items).joinToString(",") { it.id }

    fun decode(value: String): List<PcSelection>? {
        if (value.isEmpty()) return emptyList()
        val ids = value.split(',')
        if (ids.size > 3 || ids.distinct().size != ids.size) return null
        return ordered(ids.filterNot(::retired).map { id ->
            choices.find { it.id == id } ?: return null
        })
    }

    // —— 打包（对标 PcMods.pack：冲突检查 → 有序 → 组合）——
    fun pack(items: List<PcSelection>, combine: (PcSelection, PcSelection) -> PcSelection?): PcSelection? {
        if (conflict(items) != null) return null
        val rows = ordered(items)
        return if (rows.size <= 1) rows.singleOrNull() else combine(rows.first(), rows.last())
    }

    // —— 兼容检查（对标 PcCheck）——
    enum class PcCheck(val zh: String) {
        SUPPORTED("支持导入"), MODEL("部分支持 · 衣装，保留原头部"),
        SILVER("银发、礼帽、银甲和全遮黑眼罩"), PREPARED("已转换衣装 · 保留原头部"),
        PGR("完整模型暂不支持 · 大世界和角色页"), LUCIA_TRIAL("大世界试穿 · 保留尤诺头部"),
        WEAPON("部分支持 · 武器挂件"), TEXTURE("部分支持 · 仅贴图"),
        SHADER("部分支持 · 跳过自定义着色器"), MISSING("部分支持 · 缺少引用文件"),
        PICK("待确认 · 选择模型配置"), TARGET("待确认 · 选择目标角色"),
        VERIFY("待确认 · 转换后检测"), UNKNOWN("未检测");

        fun label(english: Boolean) = if (english) zh else zh
    }

    companion object {
        /** 检查 MOD 源（对标 PcCheck.inspect，简化版）。 */
        fun inspect(prepared: Boolean, textureOnly: Boolean, models: Int, missing: Boolean,
                    customShader: Boolean, weapon: Boolean): PcCheck = when {
            prepared -> PcCheck.PREPARED
            textureOnly && (models > 0) -> PcCheck.TEXTURE
            missing -> PcCheck.MISSING
            customShader -> PcCheck.SHADER
            weapon -> PcCheck.WEAPON
            models > 0 -> PcCheck.MODEL
            else -> PcCheck.SUPPORTED
        }
    }

    // —— 内置衣装（对标 PcFrost：绯雪 marker + 完整性指纹）——
    object Frost {
        const val MARKER = "Feixue|Body"
        const val IMPORT_ID =
            "bf050b1b1f58260623d25052f9a66f3628fe4c5894735fd1a5ab61904ddd99cc"

        /** 准备内置衣装体（对标 PcFrost.prepare：outfit.pbd + atlas.png + marker）。 */
        fun prepare(stage: File, open: (String) -> java.io.InputStream) {
            fun copy(name: String, target: String) {
                open("model-lab/feixue/$name").use { input ->
                    stage.resolve(target).outputStream().use { output -> input.copyTo(output) }
                }
            }
            copy("outfit.pbd", "body.pbd")
            copy("atlas.png", "body_tex.png")
            stage.resolve("marker.txt").writeText(MARKER)
        }
    }
}
