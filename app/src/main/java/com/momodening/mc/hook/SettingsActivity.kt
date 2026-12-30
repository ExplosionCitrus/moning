package com.momodening.mc.hook

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * 设置界面（液态玻璃）：玻璃卡片浮在渐变光斑背景上，
 * 所有功能都有一级开关/选项，改动即时持久化，点「应用设置」写入 native 通道。
 */
class SettingsActivity : ComponentActivity() {

    private var settings: WuwaConfig.Settings by mutableStateOf(WuwaConfig.Settings())
    private var rootStatus: RootDetector.RootStatus? by mutableStateOf(null)
    private var rootChecking by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var status: String? by mutableStateOf(null)

    private var musicLauncher: ActivityResultLauncher<Array<String>>? = null
    private var imageLauncher: ActivityResultLauncher<Array<String>>? = null
    private var zipLauncher: ActivityResultLauncher<Array<String>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = WuwaConfig.load(this)

        musicLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onMusicPicked(uri)
        }
        imageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onBgPicked(uri)
        }
        zipLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onZipPicked(uri)
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AccentCyan,
                    background = Ink,
                    surface = Color.Transparent,
                    onSurface = Color.White,
                ),
            ) {
                SettingsScreen(
                    state = ScreenState(settings, rootStatus, rootChecking, busy, status),
                    onFps = { v -> update { it.copy(fps = v) } },
                    onPreset = { v -> update { it.copy(preset = v) } },
                    onResolution = { v -> update { it.copy(resolutionBoost = v) } },
                    onAntiFade = { v -> update { it.copy(antiFade = v) } },
                    onAntiFadeGlobal = { v -> update { it.copy(antiFadeGlobal = v) } },
                    onHideUid = { v -> update { it.copy(hideUid = v) } },
                    onUiSpoof = { v -> update { it.copy(uiSpoof = v) } },
                    onForceQuality = { v -> update { it.copy(forceQuality = v) } },
                    onLoginMusic = { v -> update { it.copy(loginMusic = v) } },
                    onCustomBg = { v -> update { it.copy(customBg = v) } },
                    onFirstPerson = { v -> update { it.copy(firstPerson = v) } },
                    onToggleMod = { mod ->
                        val next = PcMods.toggle(settings.mods, mod)
                        if (next.size > settings.mods.size && next.size > 2) {
                            status = "最多同时穿两套"
                        } else {
                            update { it.copy(mods = next) }
                        }
                    },
                    onPickMusic = { musicLauncher?.launch(arrayOf("audio/*")) },
                    onPickImage = { imageLauncher?.launch(arrayOf("image/*")) },
                    onPickZip = { zipLauncher?.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                    onCheckRoot = ::checkRoot,
                    onApply = ::applySettings,
                    onReset = ::resetSettings,
                    onLaunchGame = ::launchGame,
                )
            }
        }
    }

    // ————————————————————— 状态 —————————————————————

    private fun update(block: (WuwaConfig.Settings) -> WuwaConfig.Settings) {
        settings = block(settings)
        WuwaConfig.save(this, settings)
    }

    private fun checkRoot() {
        if (rootChecking) return
        rootChecking = true
        Thread {
            val st = RootDetector.detect()
            runOnUiThread {
                rootStatus = st
                rootChecking = false
                status = if (st.granted) "Root 已授权（${st.manager.displayName}）" else "未取得 Root 授权"
            }
        }.apply { isDaemon = true }.start()
    }

    private fun applySettings() {
        if (busy) return
        busy = true
        val snapshot = settings
        Thread {
            val r = WuwaConfig.applyAll(snapshot)
            runOnUiThread {
                busy = false
                status = r.message
            }
        }.apply { isDaemon = true }.start()
    }

    private fun resetSettings() {
        val fresh = WuwaConfig.Settings()
        settings = fresh
        WuwaConfig.save(this, fresh)
        status = "已恢复默认（记得点「应用设置」）"
    }

    private fun launchGame() {
        val intent = packageManager.getLaunchIntentForPackage(WuwaConfig.GAME_PACKAGE)
        if (intent == null) {
            status = "没找到鸣潮，请先安装游戏（官服/B服/国际服）"
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    // ————————————————————— 导入 —————————————————————

    private fun onMusicPicked(uri: Uri) {
        runImport("登录音乐", uri, "NteLoginMusic.wem") { ok ->
            if (ok) update { it.copy(loginMusic = true) }
        }
    }

    private fun onBgPicked(uri: Uri) {
        runImport("自定义背景", uri, "custom_bg_image") { ok ->
            if (ok) update { it.copy(customBg = true) }
        }
    }

    private fun runImport(label: String, uri: Uri, target: String, done: (Boolean) -> Unit) {
        status = "正在导入$label…"
        Thread {
            val ok = WuwaConfig.copyIntoWorkDir(this, uri, target)
            runOnUiThread {
                status = if (ok) "$label 已导入" else "$label 导入失败（需要 Root 授权）"
                done(ok)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun onZipPicked(uri: Uri) {
        status = "正在检查 MOD 包…"
        Thread {
            val dir = cacheDir
            val tmp = File(dir, "import_${System.currentTimeMillis()}.zip")
            val msg = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                val source = PcImport.inspect(tmp)
                if (source == null) {
                    "不是有效的 WWMI ZIP"
                } else {
                    val check = when {
                        source.models.isEmpty() && source.textures.isNotEmpty() -> PcMods.PcCheck.TEXTURE
                        source.models.isNotEmpty() -> PcMods.PcCheck.MODEL
                        else -> PcMods.PcCheck.SUPPORTED
                    }
                    val refs = PcImport.read(source)
                    "兼容：${check.zh} · 贴图 ${source.textures.size} · 模型 ${source.models.size}" +
                        if (refs != null) " · 引用 ${refs.size}" else ""
                }
            } catch (t: Throwable) {
                "导入失败：${t.message}"
            } finally {
                tmp.delete()
            }
            runOnUiThread { status = msg }
        }.apply { isDaemon = true }.start()
    }
}

// ————————————————————— 视觉 —————————————————————

private val Ink = Color(0xFF070A14)
private val AccentCyan = Color(0xFF67E8F9)
private val AccentBlue = Color(0xFF7AA2FF)
private val GlassShape = RoundedCornerShape(26.dp)

private data class ScreenState(
    val settings: WuwaConfig.Settings,
    val root: RootDetector.RootStatus?,
    val rootChecking: Boolean,
    val busy: Boolean,
    val status: String?,
)

@Composable
private fun SettingsScreen(
    state: ScreenState,
    onFps: (Int) -> Unit,
    onPreset: (WuwaConfig.Preset) -> Unit,
    onResolution: (Int) -> Unit,
    onAntiFade: (Boolean) -> Unit,
    onAntiFadeGlobal: (Boolean) -> Unit,
    onHideUid: (Boolean) -> Unit,
    onUiSpoof: (Boolean) -> Unit,
    onForceQuality: (Boolean) -> Unit,
    onLoginMusic: (Boolean) -> Unit,
    onCustomBg: (Boolean) -> Unit,
    onFirstPerson: (Boolean) -> Unit,
    onToggleMod: (PcMods.PcSelection) -> Unit,
    onPickMusic: () -> Unit,
    onPickImage: () -> Unit,
    onPickZip: () -> Unit,
    onCheckRoot: () -> Unit,
    onApply: () -> Unit,
    onReset: () -> Unit,
    onLaunchGame: () -> Unit,
) {
    val s = state.settings
    Box(Modifier.fillMaxSize()) {
        LiquidBackdrop()
        LazyColumn(
            modifier = Modifier.fillMaxSize().systemBarsPadding(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { Header() }

            item {
                GlassCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Root 权限", style = MaterialTheme.typography.titleSmall, color = Dim)
                            Spacer(Modifier.height(4.dp))
                            Text(rootLine(state), color = Color.White.copy(alpha = 0.92f), fontSize = 14.sp)
                        }
                        GlassButton(
                            text = if (state.rootChecking) "检测中" else "重新检测",
                            enabled = !state.rootChecking,
                            onClick = onCheckRoot,
                        )
                    }
                }
            }

            item {
                SectionTitle("性能")
                GlassCard {
                    RowLabel("帧率上限", "${s.fps} FPS")
                    Slider(
                        value = s.fps.toFloat(),
                        onValueChange = { onFps(it.toInt().coerceIn(30, 120)) },
                        valueRange = 30f..120f,
                        steps = 8,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = AccentCyan,
                            inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                        ),
                    )
                    Hint(
                        if (s.fps >= 120) "已启用原生 120 通道（native120）" else "原生 120 通道需要 120 帧才开启",
                    )
                    Spacer(Modifier.height(14.dp))
                    RowLabel("分辨率增强", if (s.resolutionBoost == 0) "关闭" else "Level ${s.resolutionBoost}")
                    GlassSegmented(
                        options = listOf(0, 1, 2, 3, 4).map { it to it.toString() },
                        selected = s.resolutionBoost,
                        onSelect = onResolution,
                    )
                }
            }

            item {
                SectionTitle("画质")
                GlassCard {
                    RowLabel("画质档位", s.preset.label)
                    GlassSegmented(
                        options = WuwaConfig.Preset.entries.map { it to it.label },
                        selected = s.preset,
                        onSelect = onPreset,
                    )
                    Spacer(Modifier.height(8.dp))
                    GlassSwitch(
                        "高级画质参数",
                        "41 项 r.Kuro.* 画质参数（实验性）",
                        s.forceQuality,
                        onForceQuality,
                    )
                    GlassSwitch(
                        "设备伪装",
                        "强制设备能力查询返回 true，放开隐藏画质项",
                        s.uiSpoof,
                        onUiSpoof,
                    )
                }
            }

            item {
                SectionTitle("画面")
                GlassCard {
                    GlassSwitch(
                        "反虚化",
                        "去掉进图 / 切角色时的淡入淡出",
                        s.antiFade,
                        onAntiFade,
                    )
                    GlassSwitch(
                        "全局反虚化",
                        "对所有角色生效（依赖反虚化总开关）",
                        s.antiFadeGlobal,
                        onAntiFadeGlobal,
                        enabled = s.antiFade,
                    )
                    GlassSwitch(
                        "隐藏 UID",
                        "大世界角色身上的 UID 不再显示",
                        s.hideUid,
                        onHideUid,
                    )
                }
            }

            item {
                SectionTitle("外观")
                GlassCard {
                    GlassSwitch(
                        "自定义登录音乐",
                        "替换登录界面 BGM（.wem）",
                        s.loginMusic,
                        onLoginMusic,
                    )
                    GlassButton("导入音乐文件", onClick = onPickMusic, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    GlassSwitch(
                        "自定义背景图",
                        "替换登录加载界面立绘 / 背景",
                        s.customBg,
                        onCustomBg,
                    )
                    GlassButton("导入背景图片", onClick = onPickImage, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    GlassSwitch(
                        "第一人称",
                        "视角切到第一人称（实验性）",
                        s.firstPerson,
                        onFirstPerson,
                    )
                }
            }

            item {
                SectionTitle("MOD 衣装")
                GlassCard {
                    PcMods.builtIns.forEach { mod ->
                        GlassSwitch(
                            mod.title,
                            if (mod == PcMods.peach) "需单独使用" else null,
                            s.mods.any { it.id == mod.id },
                            { onToggleMod(mod) },
                        )
                    }
                    val conflict = PcMods.conflict(s.mods)
                    if (conflict != null) Hint("冲突：${conflict.zh}", warn = true)
                    GlassButton("导入 PC 衣装（.zip）", onClick = onPickZip, modifier = Modifier.fillMaxWidth())
                }
            }

            item {
                SectionTitle("操作")
                GlassCard {
                    Button(
                        onClick = onApply,
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White.copy(alpha = 0.9f),
                            contentColor = Ink,
                            disabledContainerColor = Color.White.copy(alpha = 0.35f),
                            disabledContentColor = Ink.copy(alpha = 0.6f),
                        ),
                    ) {
                        Text(
                            if (state.busy) "应用中…" else "应用设置",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassButton("恢复默认", onClick = onReset, modifier = Modifier.weight(1f))
                        GlassButton("启动游戏", onClick = onLaunchGame, modifier = Modifier.weight(1f), primary = true)
                    }
                    state.status?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(it, color = AccentCyan.copy(alpha = 0.95f), fontSize = 12.sp)
                    }
                }
            }

            item {
                Text(
                    "配置写入游戏目录，下次启动游戏生效。需要 LSPosed 启用本模块并勾选鸣潮。",
                    color = Color.White.copy(alpha = 0.42f),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

private fun rootLine(state: ScreenState): String {
    val r = state.root
    return when {
        state.rootChecking -> "检测中…"
        r == null -> "未检测，点击右侧授权"
        r.granted -> "${r.manager.displayName} ${r.version ?: ""}".trim() + if (r.selinuxEnforcing) " · SELinux enforcing" else ""
        r.installedNotGranted -> "${r.manager.displayName} 已安装，未授权"
        else -> "未检测到 Root"
    }
}

// ————————————————————— 玻璃组件 —————————————————————

private val Dim = Color.White.copy(alpha = 0.62f)

@Composable
private fun LiquidBackdrop() {
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0C1226), Ink))),
    ) {
        Blob(Color(0xFF3B82F6), 360.dp, Modifier.offset(x = (-110).dp, y = (-40).dp))
        Blob(Color(0xFF8B5CF6), 300.dp, Modifier.offset(x = 150.dp, y = 180.dp))
        Blob(Color(0xFF06B6D4), 280.dp, Modifier.offset(x = (-60).dp, y = 420.dp))
        Blob(Color(0xFFEC4899), 240.dp, Modifier.offset(x = 190.dp, y = 640.dp))
    }
}

@Composable
private fun Blob(color: Color, size: Dp, modifier: Modifier) {
    Box(
        modifier
            .size(size)
            .background(
                Brush.radialGradient(listOf(color.copy(alpha = 0.55f), Color.Transparent)),
                CircleShape,
            ),
    )
}

@Composable
private fun Header() {
    Column(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
        Text(
            "鸣潮画质助手",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text("帧率 · 画质 · 反虚化 · 隐私 · 衣装", color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = Color.White.copy(alpha = 0.55f),
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(GlassShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f)),
                ),
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.55f),
                        Color.White.copy(alpha = 0.08f),
                        Color.White.copy(alpha = 0.28f),
                    ),
                ),
                shape = GlassShape,
            )
            .padding(16.dp),
        content = content,
    )
}

@Composable
private fun RowLabel(title: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Color.White.copy(alpha = 0.9f), fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = AccentCyan, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Hint(text: String, warn: Boolean = false) {
    Spacer(Modifier.height(6.dp))
    Text(
        text,
        color = if (warn) Color(0xFFFFB4AB) else Color.White.copy(alpha = 0.45f),
        fontSize = 11.sp,
    )
}

@Composable
private fun <T> GlassSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) Color.White.copy(alpha = 0.88f) else Color.Transparent)
                    .clickable { onSelect(value) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (active) Ink else Color.White.copy(alpha = 0.72f),
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun GlassSwitch(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                title,
                color = if (enabled) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.4f),
                fontSize = 14.sp,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = Color.White.copy(alpha = 0.42f), fontSize = 11.sp)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink,
                checkedTrackColor = AccentCyan,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.25f),
                disabledCheckedTrackColor = AccentCyan.copy(alpha = 0.3f),
                disabledUncheckedTrackColor = Color.White.copy(alpha = 0.06f),
            ),
        )
    }
}

@Composable
private fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .height(44.dp)
            .clip(shape)
            .background(
                if (primary) {
                    Brush.horizontalGradient(listOf(AccentBlue.copy(alpha = 0.95f), AccentCyan.copy(alpha = 0.9f)))
                } else {
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.08f)))
                },
            )
            .border(1.dp, Color.White.copy(alpha = if (primary) 0.35f else 0.22f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) Ink else Color.White.copy(alpha = if (enabled) 0.9f else 0.4f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
