package com.minecraftmc22.foliaremote.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.ui.theme.glassCapsule
import com.minecraftmc22.foliaremote.ui.theme.glassSurface
import com.minecraftmc22.foliaremote.vm.PlayerUiState
import com.minecraftmc22.foliaremote.vm.RemoteViewModel

/** 秒 -> mm:ss。 */
private fun fmt(sec: Double): String {
    if (sec < 0 || !sec.isFinite()) return "0:00"
    val total = sec.toInt()
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/**
 * 播放页：整页背景是一层封面（模糊），所有玻璃控件浮在同一个 backdrop 上。
 * 背景内容必须先画，再画玻璃控件——drawBackdrop 会把背景录进去。
 */
@Composable
fun PlayerScreen(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    onOpenLyrics: () -> Unit,
    onUnpair: () -> Unit,
) {
    // 封面优先用 ViewModel 经电脑端代理下载好的位图（失败时退回代理 URL，再退回原始 URL）。
    val coverModel: Any? = state.coverBitmap ?: state.coverProxyUrl ?: state.coverUrl

    Box(Modifier.fillMaxSize()) {
        // 背景层：封面大图 + 渐变遮罩（被 layerBackdrop 记录进 glass 效果）。
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            if (coverModel != null) {
                AsyncImage(
                    model = coverModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(Color(0x990B1220), Color(0xE60B1220)),
                    ),
                ),
            )
        }

        // 前景内容
        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ConnectionBadge(state.connection, backdrop)
            Spacer(Modifier.height(4.dp))
            // 封面
            Box(
                Modifier.glassSurface(backdrop, RoundedCornerShape(28.dp), alpha = 0.06f)
                    .padding(10.dp)
                    .size(240.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (coverModel != null) {
                    AsyncImage(
                        model = coverModel,
                        contentDescription = "专辑封面",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)),
                    )
                } else {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                        tint = Color.White.copy(alpha = 0.5f),
                    )
                }
            }

            // 歌曲信息
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    state.song?.title?.ifBlank { null } ?: "未在播放",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Text(
                    listOf(state.song?.artist, state.song?.album).filter { !it.isNullOrBlank() }.joinToString(" — "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
            }

            // 进度条：拖动时只改本地值，松手才发一次 seek，避免拖一次发几十条命令。
            var dragging by remember { mutableStateOf<Float?>(null) }
            val live = if (state.durationSec > 0) {
                (state.positionSec / state.durationSec).toFloat().coerceIn(0f, 1f)
            } else 0f
            val animated by animateFloatAsState(targetValue = live, label = "progress")
            val shown = dragging ?: animated
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Slider(
                    value = shown,
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        val target = dragging
                        dragging = null
                        if (target != null && state.durationSec > 0) {
                            vm.sendCommand("seek", target.toDouble() * state.durationSec)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        fmt(shown.toDouble() * state.durationSec),
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        fmt(state.durationSec),
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // 玻璃控制条
            Row(
                Modifier.glassCapsule(backdrop, alpha = 0.16f).padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconButton(onClick = { vm.sendCommand("previous") }) {
                    Icon(Icons.Filled.SkipPrevious, "上一首", tint = Color.White, modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = { vm.playPause() }) {
                    Icon(
                        if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        "播放/暂停", tint = Color.White, modifier = Modifier.size(40.dp),
                    )
                }
                IconButton(onClick = { vm.sendCommand("next") }) {
                    Icon(Icons.Filled.SkipNext, "下一首", tint = Color.White, modifier = Modifier.size(32.dp))
                }
            }

            // 进入歌词
            Text(
                "查看歌词 ›",
                color = Color.White.copy(alpha = 0.9f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.glassCapsule(backdrop, alpha = 0.12f)
                    .clickable { onOpenLyrics() }
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )

            Text(
                "重新配对",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.clickable { onUnpair() }.padding(4.dp),
            )
        }
    }
}

/** 顶部连接状态：区分「没连上」和「没在播放」，排查时一眼能看出来。 */
@Composable
private fun ConnectionBadge(connection: ConnectionState, backdrop: LayerBackdrop) {
    val (text, color) = when (connection) {
        is ConnectionState.Connected -> "已连接 ${connection.host}:${connection.port}" to Color(0xFF7EE2A8)
        is ConnectionState.Connecting -> "正在连接…" to Color(0xFFFFD180)
        is ConnectionState.Error -> "连接失败：${connection.message}" to Color(0xFFFF8A80)
        ConnectionState.Disconnected -> "未连接" to Color.White.copy(alpha = 0.55f)
    }
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.glassCapsule(backdrop, alpha = 0.10f)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}
