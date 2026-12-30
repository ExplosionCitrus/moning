package com.momodening.mc.hook

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * 设置界面——对标原版 WuwaScreen 功能集：
 *  帧率 / 画质档位 / anti_fade / 设备伪造 / 分辨率 / 登录音乐 /
 *  自定义背景 / 第一人称 / 高级画质参数 / 恢复默认 / 启动游戏 / 清除
 */
class SettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 登录音乐导入（对标原版 picker.launch(arrayOf("audio/*"))）
        musicPickLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) importLoginMusic(uri)
        }
        // PC 衣装 ZIP 导入（对标原版 importPc(uri)）
        zipPickLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) importPcZip(uri)
        }
        setContent {
            WuwaGfxTheme {
                SettingsScreen(
                    launchGame = { launchGame() },
                    pickMusic = { musicPickLauncher?.launch(arrayOf("audio/*")) },
                    pickZip = { zipPickLauncher?.launch(arrayOf("application/zip")) },
                )
            }
        }
    }

    private var musicPickLauncher: ActivityResultLauncher<StringArray>? = null
    private var pendingMusicImport: Uri? = null

    // PC 衣装 ZIP 导入（对标原版 importPc(uri)）
    private var zipPickLauncher: ActivityResultLauncher<StringArray>? = null

    private fun importPcZip(uri: Uri) {
        Thread {
            try {
                // 复制 ZIP 到工作目录
                val work = java.io.File(
                    "/data/user/0/${WuwaConfig.GAME_PACKAGE}/files/wuwa_gfx/mods",
                ).apply { mkdirs() }
                val zipFile = work.resolve("import_${System.currentTimeMillis()}.zip")
                contentResolver.openInputStream(uri)?.use { input ->
                    zipFile.outputStream().use { input.copyTo(it) }
                }
                if (!zipFile.isFile) {
                    toast("导入失败：无法读取 ZIP")
                    return@Thread
                }
                // 检查（对标 PcImport.inspect + PcCheck）
                val source = PcImport.inspect(zipFile)
                if (source == null) {
                    toast("导入失败：不是有效的 WWMI ZIP")
                    return@Thread
                }
                val check = if (source.models.isEmpty() && source.textures.isNotEmpty()) {
                    PcMods.PcCheck.TEXTURE
                } else if (source.models.isNotEmpty()) {
                    PcMods.PcCheck.MODEL
                } else {
                    PcMods.PcCheck.SUPPORTED
                }
                val refs = PcImport.read(source)
                toast(
                    "导入：${source.title}\n" +
                    "兼容：${check.zh}\n" +
                    "贴图 ${source.textures.size} · 模型 ${source.models.size}" +
                    if (refs != null) " · 引用 ${refs.size}" else "",
                )
            } catch (e: Exception) {
                toast("导入失败：${e.message}")
            }
        }.start()
    }

    private fun toast(msg: String) {
        runOnUiThread {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun importLoginMusic(uri: Uri) {
        // 复制到游戏工作目录（native 音乐 hook 读取 NteLoginMusic.wem）
        Thread {
            try {
                val work = java.io.File(
                    "/data/user/0/${WuwaConfig.GAME_PACKAGE}/files/wuwa_gfx",
                ).apply { mkdirs() }
                contentResolver.openInputStream(uri)?.use { input ->
                    work.resolve("NteLoginMusic.wem").outputStream().use { input.copyTo(it) }
                }
                android.widget.Toast.makeText(this, "登录音乐已导入", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(this, "导入失败：${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun launchGame() {
        // 启动鸣潮（官方包）
        val intent = packageManager.getLaunchIntentForPackage(WuwaConfig.GAME_PACKAGE)
        if (intent != null) startActivity(intent)
    }
}

@Composable
private fun WuwaGfxTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsScreen(launchGame: () -> Unit, pickMusic: () -> Unit, pickZip: () -> Unit) {
    var fps by remember { mutableIntStateOf(60) }
    var preset by remember { mutableStateOf(WuwaConfig.Preset.HIGH) }
    var antiFade by remember { mutableStateOf(false) }
    var antiFadeGlobal by remember { mutableStateOf(false) }
    var uiSpoof by remember { mutableStateOf(true) }        // 设备伪造
    var resolutionBoost by remember { mutableIntStateOf(0) } // 分辨率设置
    var loginMusic by remember { mutableStateOf(false) }     // 自定义登录音乐
    var customBg by remember { mutableStateOf(false) }      // 自定义背景
    var firstPerson by remember { mutableStateOf(false) }   // 第一人称
    var forceQuality by remember { mutableStateOf(false) }  // 高级画质参数
    var applied by remember { mutableStateOf(false) }

    // MOD 衣装库（鸣潮角色换装）
    var selectedMods by remember { mutableStateOf(listOf<PcMods.PcSelection>()) }
    var modConflict by remember { mutableStateOf<PcMods.Conflict?>(null) }

    // Root 授权状态（对标原版 access.isRootAvailable / 重新检测并申请授权）
    var rootStatus by remember { mutableStateOf<RootDetector.RootStatus?>(null) }
    var checkingRoot by remember { mutableStateOf(false) }

    fun authorize() {
        checkingRoot = true
        Thread {
            rootStatus = RootDetector.detect()
            checkingRoot = false
        }.start()
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("鸣潮画质助手", style = MaterialTheme.typography.headlineMedium)

        // —— Root 授权（对标原版 access 流程）——
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val st = rootStatus
            Text(
                when {
                    checkingRoot -> "检测中…"
                    st == null -> "Root：未检测"
                    st.granted -> "Root：${st.manager.displayName} ${st.version ?: ""}（SELinux ${st.selinux ?: "?"}）"
                    st.installedNotGranted -> "Root：${st.manager.displayName}（已安装未授权）"
                    else -> "Root：未检测到"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { authorize() },
                enabled = !checkingRoot,
            ) { Text(if (checkingRoot) "检测中" else "重新检测并申请授权") }
        }

        // —— 帧率 ——
        Text("帧率上限 ${fps}fps（30–120，原生 120 需 native120 通道）",
            style = MaterialTheme.typography.bodyMedium)
        OutlinedSlider(
            value = fps.toFloat(),
            onValueChange = { fps = it.toInt().coerceIn(30, 120) },
            modifier = Modifier.fillMaxWidth(),
        )

        // —— 画质档位 ——
        Text("画质档位", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WuwaConfig.Preset.entries.forEach { p ->
                FilterChip(
                    selected = preset == p,
                    onClick = { preset = p },
                    label = { Text(p.name) },
                )
            }
        }

        // —— 分辨率设置（对标 resolutionBoostLevel）——
        Text("分辨率增强 Level ${resolutionBoost}", style = MaterialTheme.typography.bodyMedium)
        OutlinedSlider(
            value = resolutionBoost.toFloat(),
            onValueChange = { resolutionBoost = it.toInt().coerceIn(0, 4) },
            modifier = Modifier.fillMaxWidth(),
        )

        // —— 开关组（对标 VM 选项）——
        SwitchRow("反虚化 anti_fade（角色淡入淡出）", antiFade) { antiFade = it }
        SwitchRow("anti_fade_global", antiFadeGlobal) { antiFadeGlobal = it }
        SwitchRow("设备伪造 ui_spoof（能力查询强制 true）", uiSpoof) { uiSpoof = it }
        SwitchRow("自定义登录音乐", loginMusic) { loginMusic = it }
        Button(
            onClick = pickMusic,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("导入登录音乐（.wem）") }

        // —— PC 衣装导入（对标原版 importPc）——
        Button(
            onClick = pickZip,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("导入 PC 衣装（.zip）") }
        SwitchRow("自定义背景图片", customBg) { customBg = it }
        SwitchRow("第一人称", firstPerson) { firstPerson = it }
        SwitchRow("启用高级画质参数", forceQuality) { forceQuality = it }

        // —— MOD 衣装库（鸣潮角色换装，最多两套）——
        Text("MOD 衣装库", style = MaterialTheme.typography.titleMedium)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PcMods.builtIns.forEach { mod ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(mod.title, modifier = Modifier.weight(1f))
                    Switch(
                        checked = selectedMods.any { it.id == mod.id },
                        onCheckedChange = {
                            selectedMods = PcMods.toggle(selectedMods, mod)
                            modConflict = PcMods.conflict(selectedMods)
                        },
                    )
                }
            }
            modConflict?.let {
                Text("⚠ ${it.zh}", style = MaterialTheme.typography.bodySmall)
            }
        }

        // —— 操作按钮 ——
        Button(
            onClick = {
                val s = WuwaConfig.Settings(
                    fps = fps, preset = preset,
                    antiFadeEnabled = antiFade, antiFadeGlobal = antiFadeGlobal,
                    forceQuality = forceQuality,
                    loginMusicEnabled = loginMusic,
                    customBg = customBg,
                    firstPerson = firstPerson,
                    resolutionBoost = resolutionBoost,
                )
                // 双通道：ini 帧率 + native 开关文件（anti_fade/targetfps/native120/flag）
                WuwaConfig.applyAll(s)
                applied = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (applied) "已应用（ini + native 开关均已写）" else "应用设置")
        }

        Button(
            onClick = {
                fps = 60; preset = WuwaConfig.Preset.HIGH
                antiFade = false; antiFadeGlobal = false; uiSpoof = true
                resolutionBoost = 0; loginMusic = false; customBg = false
                firstPerson = false; forceQuality = false; applied = false
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("恢复默认") }

        Button(onClick = launchGame, modifier = Modifier.fillMaxWidth()) {
            Text("启动游戏")
        }
    }
}
