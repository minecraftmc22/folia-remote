package com.minecraftmc22.foliaremote.ui.update

import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minecraftmc22.foliaremote.vm.UpdateState

/**
 * 「发现新版本」对话框。
 *
 * 只做展示与回调，不做任何网络/IO：状态全在 ViewModel 的 [UpdateState] 里，
 * 这样从设置页点「检查更新」和启动时自动检查走的是同一个对话框、同一份逻辑。
 */
@Composable
fun UpdateDialog(
    state: UpdateState,
    onInstall: () -> Unit,
    onIgnore: () -> Unit,
    onLater: () -> Unit,
) {
    val info = state.info ?: return
    val downloading = state.downloading
    val failed = state.error != null

    AlertDialog(
        // 下载中不让点外面关掉：进度和已下载的那几十兆就白费了。
        onDismissRequest = { if (!downloading) onLater() },
        containerColor = Color(0xFF151D2E),
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.8f),
        title = {
            Column {
                Text(
                    "发现新版本 ${info.version}",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text(
                        "当前 ${state.currentVersion}",
                        color = Color.White.copy(alpha = 0.5f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("→", color = Color.White.copy(alpha = 0.35f), style = MaterialTheme.typography.bodySmall)
                    Text(
                        info.version,
                        color = Color(0xFF9CC4FF),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    if (info.apkSize > 0) {
                        Text(
                            "· ${"%.1f".format(info.apkSizeMb)} MB",
                            color = Color.White.copy(alpha = 0.5f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        text = {
            Column {
                Text(
                    "更新日志",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(Modifier.height(6.dp))
                // 更新日志可能很长（一个大版本几十行），给个上限再滚，别把按钮顶出屏幕。
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = prettyNotes(info.notes),
                        color = Color.White.copy(alpha = 0.82f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                if (downloading) {
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.weight(1f),
                            color = LocalAccent.current,
                            trackColor = Color.White.copy(alpha = 0.12f),
                        )
                        Spacer(Modifier.size(10.dp))
                        Text(
                            "${(state.progress * 100).toInt()}%",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        "正在下载，完成后会自动拉起系统安装界面",
                        color = Color.White.copy(alpha = 0.45f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                state.error?.let { message ->
                    Spacer(Modifier.height(12.dp))
                    Text(
                        message,
                        color = Color(0xFFFF8A80),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onInstall, enabled = !downloading) {
                Text(
                    when {
                        downloading -> "下载中…"
                        failed -> "重试"
                        else -> "下载并安装"
                    },
                    color = if (downloading) Color.White.copy(alpha = 0.4f) else LocalAccent.current,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onIgnore, enabled = !downloading) {
                Text(
                    "不再提醒",
                    color = Color.White.copy(alpha = if (downloading) 0.3f else 0.6f),
                )
            }
        },
    )
}

/**
 * Release 说明是 Markdown。这里只做「去噪」：去掉标题井号与强调符号，
 * 保留换行和 `-` 列表——手机上读起来就够了，不值得为它引一个 Markdown 渲染器。
 */
private fun prettyNotes(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return "这一版没有写更新说明。"
    return text.lineSequence()
        .joinToString("\n") { line ->
            line.trim()
                .removePrefix("#").trim()
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
        }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}
