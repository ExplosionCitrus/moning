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
        setContent { WuwaGfxTheme { SettingsScreen(launchGame = { launchGame() }) } }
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
private fun SettingsScreen(launchGame: () -> Unit) {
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

    // MOD 素材库（对标 PcMods 选择管理）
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
        SwitchRow("自定义背景图片", customBg) { customBg = it }
        SwitchRow("第一人称", firstPerson) { firstPerson = it }
        SwitchRow("启用高级画质参数", forceQuality) { forceQuality = it }

        // —— MOD 素材库（对标 PcMods 选择 + 冲突检测）——
        Text("MOD 素材库（最多两套，桃月流羽需单独）",
            style = MaterialTheme.typography.titleMedium)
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
                        onCheckedChange = { on ->
                            selectedMods = PcMods.toggle(selectedMods, mod)
                            // 冲突在打包时检查（对标 PcMods.pack），此处仅提示
                            modConflict = PcMods.conflict(selectedMods)
                            if (!on) modConflict = PcMods.conflict(selectedMods)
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
                )
                WuwaConfig.gameIniCandidates().forEach { WuwaConfig.writeFpsLimit(s, it) }
                applied = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (applied) "已应用（ini 已写，hook 待游戏进程）" else "应用设置")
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
