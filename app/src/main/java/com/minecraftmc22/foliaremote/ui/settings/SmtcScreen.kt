package com.minecraftmc22.foliaremote.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBackIos
import androidx.compose.material.icons.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minecraftmc22.foliaremote.data.protocol.ConfigMessage
import com.minecraftmc22.foliaremote.data.protocol.ConfigPatch
import com.minecraftmc22.foliaremote.data.protocol.FragmentDto
import com.minecraftmc22.foliaremote.data.protocol.ModFragmentKinds
import com.minecraftmc22.foliaremote.data.protocol.ModTargets
import com.minecraftmc22.foliaremote.data.protocol.SettingsOptionsDto
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import kotlinx.coroutines.launch

/**
 * 手机端改电脑的 SMTC 编排。
 *
 * 只做「片段顺序 + 开关 + 歌词延迟」这几件事——够日常用，又不至于把电脑端那份拖拽编辑器
 * 整套搬到手机上。改完点「应用到电脑」，由电脑端的宿主校验并落盘，再回推一份归一化后的
 * 配置，所以这里的值始终和电脑端一致（包括被夹到区间的延迟）。
 */
@Composable
fun SmtcScreen(vm: RemoteViewModel, onBack: () -> Unit) {
    val config by vm.config.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var layout by remember { mutableStateOf<Map<String, List<FragmentDto>>>(emptyMap()) }
    var options by remember { mutableStateOf(SettingsOptionsDto()) }
    var dirty by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // 电脑端推来的配置就是真值：只要没在改（!dirty），就跟着它走。
    LaunchedEffect(config) {
        val incoming = config ?: return@LaunchedEffect
        if (!dirty) {
            layout = incoming.layout
            options = incoming.options
        }
    }
    LaunchedEffect(Unit) { vm.reloadConfig() }

    SettingsScaffold(
        title = "SMTC 设置",
        subtitle = "改的是当前那台电脑上的编排",
        onBack = onBack,
        trailing = {
            Button(
                enabled = dirty && !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        val patch = ConfigPatch(layout = layout, options = options)
                        val result = vm.applyConfig(patch)
                        saving = false
                        if (result.isSuccess) {
                            dirty = false
                            message = "已应用到电脑"
                        } else {
                            message = "应用失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                        }
                    }
                },
            ) { Text(if (saving) "应用中…" else "应用") }
        },
    ) {
        if (config == null) {
            SettingsCard {
                Text("正在读取电脑端配置…", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "读不到时先回设置页确认这台电脑是连着的——配置要走同一条连接。",
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            return@SettingsScaffold
        }

        if (message != null) {
            Text(
                message!!,
                color = Color.White.copy(alpha = 0.8f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        SectionLabel("开关")
        SettingsCard {
            SwitchRow("启用 SMTC 自定义", "关闭后系统媒体恢复宿主原本的三行", options.enabled) {
                options = options.copy(enabled = it); dirty = true
            }
            SwitchRow("向系统媒体发送封面", "关闭后媒体浮窗只显示文字", options.sendArtwork) {
                options = options.copy(sendArtwork = it); dirty = true
            }
            SwitchRow("自定义标签页标题", "关闭后恢复 Folia 原本的窗口标题", options.pageTitleEnabled) {
                options = options.copy(pageTitleEnabled = it); dirty = true
            }
        }

        SectionLabel("歌词延迟")
        SettingsCard {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = options.lyricSyncMode == "auto",
                    onClick = { options = options.copy(lyricSyncMode = "auto"); dirty = true },
                    label = { Text("自动") },
                )
                FilterChip(
                    selected = options.lyricSyncMode == "manual",
                    onClick = { options = options.copy(lyricSyncMode = "manual"); dirty = true },
                    label = { Text("手动") },
                )
            }
            Text(
                if (options.lyricSyncMode == "auto") "按歌词行时间戳精确排期" else "整体推迟或提前，±3 秒",
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.bodySmall,
            )
            if (options.lyricSyncMode == "manual") {
                Text(
                    "延迟 ${"%.2f".format(options.manualOffsetSeconds)} 秒",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = options.manualOffsetSeconds.toFloat(),
                    onValueChange = { options = options.copy(manualOffsetSeconds = it.toDouble()); dirty = true },
                    valueRange = -3f..3f,
                    steps = 59,
                )
            }
        }

        SectionLabel("片段编排")
        Text(
            "每栏是从上到下拼起来的片段。连接符、自定义文本这类片段可以填文字；" +
                "播放时长留空就用默认模板。",
            color = Color.White.copy(alpha = 0.55f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        ModTargets.ALL.forEach { target ->
            val fragments = layout[target].orEmpty()
            TargetCard(
                target = target,
                fragments = fragments,
                onChange = { next ->
                    layout = layout + (target to next)
                    dirty = true
                },
            )
        }

        Spacer(Modifier.size(28.dp))
    }
}

@Composable
internal fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Text(description, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun TargetCard(target: String, fragments: List<FragmentDto>, onChange: (List<FragmentDto>) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }

    SettingsCard {
        Text(
            ModTargets.label(target),
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
        if (fragments.isEmpty()) {
            Text("（空——这一栏什么都不显示）", color = Color.White.copy(alpha = 0.45f), style = MaterialTheme.typography.bodySmall)
        }
        fragments.forEachIndexed { index, fragment ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    ModFragmentKinds.label(fragment.kind),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.width(84.dp),
                )
                if (ModFragmentKinds.CUSTOM_TEXT.contains(fragment.kind)) {
                    Text(
                        fragment.text.ifBlank { "（默认）" },
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (ModFragmentKinds.CUSTOM_TEXT.contains(fragment.kind)) {
                    TextButton(onClick = { editingIndex = index }) { Text("文字") }
                }
                IconButton(
                    onClick = {
                        if (index > 0) {
                            val next = fragments.toMutableList()
                            next[index - 1] = fragments[index]
                            next[index] = fragments[index - 1]
                            onChange(next)
                        }
                    },
                    enabled = index > 0,
                ) {
                    Icon(
                        Icons.Filled.ArrowBackIos, "上移",
                        tint = Color.White.copy(alpha = if (index > 0) 0.7f else 0.2f),
                        modifier = Modifier.size(14.dp),
                    )
                }
                IconButton(
                    onClick = {
                        if (index < fragments.lastIndex) {
                            val next = fragments.toMutableList()
                            next[index + 1] = fragments[index]
                            next[index] = fragments[index + 1]
                            onChange(next)
                        }
                    },
                    enabled = index < fragments.lastIndex,
                ) {
                    Icon(
                        Icons.Filled.ArrowForwardIos, "下移",
                        tint = Color.White.copy(alpha = if (index < fragments.lastIndex) 0.7f else 0.2f),
                        modifier = Modifier.size(14.dp),
                    )
                }
                IconButton(onClick = { onChange(fragments.filterIndexed { i, _ -> i != index }) }) {
                    Icon(
                        Icons.Filled.Close, "删除",
                        tint = Color(0xFFFF8A80).copy(alpha = 0.8f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Row {
            TextButton(onClick = { adding = true }, enabled = fragments.size < 12) {
                Icon(Icons.Filled.Add, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("添加片段")
            }
            DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                ModFragmentKinds.ALL.forEach { kind ->
                    DropdownMenuItem(
                        text = { Text(ModFragmentKinds.label(kind)) },
                        onClick = {
                            adding = false
                            onChange(fragments + FragmentDto(kind = kind))
                        },
                    )
                }
            }
        }
    }

    editingIndex?.let { index ->
        val fragment = fragments.getOrNull(index)
        if (fragment != null) {
            var text by remember(fragment) { mutableStateOf(fragment.text) }
            AlertDialog(
                onDismissRequest = { editingIndex = null },
                title = { Text(ModFragmentKinds.label(fragment.kind)) },
                text = {
                    Column {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = true,
                            label = { Text("文字") },
                            placeholder = { Text(ModFragmentKinds.hint(fragment.kind)) },
                        )
                        if (ModFragmentKinds.hint(fragment.kind).isNotBlank()) {
                            Text(
                                ModFragmentKinds.hint(fragment.kind),
                                color = Color.White.copy(alpha = 0.5f),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val next = fragments.toMutableList()
                        next[index] = fragment.copy(text = text)
                        onChange(next)
                        editingIndex = null
                    }) { Text("确定") }
                },
                dismissButton = { TextButton(onClick = { editingIndex = null }) { Text("取消") } },
            )
        }
    }
}
