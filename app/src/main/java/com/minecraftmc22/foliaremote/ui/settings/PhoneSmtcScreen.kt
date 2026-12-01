package com.minecraftmc22.foliaremote.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minecraftmc22.foliaremote.data.protocol.ConfigPatch
import com.minecraftmc22.foliaremote.data.protocol.FragmentDto
import com.minecraftmc22.foliaremote.data.protocol.ModTargets
import com.minecraftmc22.foliaremote.data.protocol.SettingsOptionsDto
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import kotlinx.coroutines.launch

/**
 * 手机端 SMTC：手机自己的通知 / 锁屏卡片上那三行。
 *
 * 与「SMTC 设置」不是一回事——那一页改的是**电脑上**系统媒体浮窗的三行；这一页改的是**这台手机**上
 * 通知栏/锁屏里显示什么。
 *
 * 拼装仍然发生在电脑端：手机只提交编排，电脑端用同一套片段引擎算好后随状态下发（`state.phone`），
 * 免得两边的连接符、进度条模板、逐词歌词各长一套、慢慢走偏。所以这里改完要「应用」，电脑回了
 * 归一化后的配置才算数。
 */
@Composable
fun PhoneSmtcScreen(vm: RemoteViewModel, onBack: () -> Unit) {
    val config by vm.config.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var layout by remember { mutableStateOf<Map<String, List<FragmentDto>>>(emptyMap()) }
    var options by remember { mutableStateOf(SettingsOptionsDto()) }
    var dirty by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // 电脑端推来的配置就是真值：没在改的时候跟着它走（包括被夹到区间、被过滤掉的片段）。
    LaunchedEffect(config) {
        val incoming = config ?: return@LaunchedEffect
        if (!dirty) {
            layout = incoming.layout
            options = incoming.options
        }
    }
    LaunchedEffect(Unit) { vm.reloadConfig() }

    SettingsScaffold(
        title = "手机端 SMTC",
        subtitle = "这台手机的通知栏与锁屏上显示的三行",
        onBack = onBack,
        trailing = {
            Button(
                enabled = dirty && !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        // 只提交编排与开关；整份 layout 原样带上，电脑端会自己归一化。
                        val patch = ConfigPatch(layout = layout, options = options)
                        val result = vm.applyConfig(patch)
                        saving = false
                        if (result.isSuccess) {
                            dirty = false
                            message = "已应用到电脑，手机这边立刻生效"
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
                    "这一页的编排存在电脑上（手机只负责显示），所以要连着电脑才能改。",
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
            SwitchRow("按编排显示三行", "关闭后通知直接用歌曲原本的歌名 / 歌手 / 专辑", options.phoneEnabled) {
                options = options.copy(phoneEnabled = it); dirty = true
            }
            SwitchRow("显示封面", "关闭后通知与锁屏卡片只显示文字", options.phoneArtwork) {
                options = options.copy(phoneArtwork = it); dirty = true
            }
        }

        SectionLabel("三行编排")
        Text(
            "片段和电脑端完全相同：歌名、歌手、专辑、歌词、翻译、逐词歌词、播放时长、自定义文本、连接符。",
            color = Color.White.copy(alpha = 0.55f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        ModTargets.PHONE_ALL.forEach { target ->
            TargetCard(
                target = target,
                fragments = layout[target].orEmpty(),
                onChange = { next ->
                    layout = layout + (target to next)
                    dirty = true
                },
            )
        }

        Text(
            "提示：锁屏与部分手表只显示前两行，重要信息放前面。",
            color = Color.White.copy(alpha = 0.45f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.size(28.dp))
    }
}
