package com.momodening.mc.hook

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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

/**
 * 设置界面：帧率 / 画质档位 / anti_fade。
 * 应用时走 WuwaConfig 双通道（ini 写入 + native hook 参数）。
 */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WuwaGfxTheme { SettingsScreen() } }
    }
}

@Composable
private fun WuwaGfxTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}

@Composable
private fun SettingsScreen() {
    var fps by remember { mutableIntStateOf(60) }
    var preset by remember { mutableStateOf(WuwaConfig.Preset.HIGH) }
    var antiFade by remember { mutableStateOf(false) }
    var antiFadeGlobal by remember { mutableStateOf(false) }
    var applied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("鸣潮画质助手", style = MaterialTheme.typography.headlineMedium)
        Text(
            "帧率上限 ${fps}fps（30–120，原生 120 需 native120 通道）",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedSlider(
            value = fps.toFloat(),
            onValueChange = { fps = it.toInt().coerceIn(30, 120) },
            modifier = Modifier.fillMaxWidth(),
        )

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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("anti_fade（角色淡入淡出）")
            Switch(checked = antiFade, onCheckedChange = { antiFade = it })
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("anti_fade_global")
            Switch(checked = antiFadeGlobal, onCheckedChange = { antiFadeGlobal = it })
        }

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
    }
}
