package com.minecraftmc22.foliaremote.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Subject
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.ui.lyrics.LyricsPane
import com.minecraftmc22.foliaremote.ui.theme.glassCapsule
import com.minecraftmc22.foliaremote.ui.theme.glassSurface
import com.minecraftmc22.foliaremote.vm.PlayerUiState
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import kotlin.math.abs

/** 秒 -> mm:ss。 */
private fun fmt(sec: Double): String {
    if (sec < 0 || !sec.isFinite()) return "0:00"
    val total = sec.toInt()
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/**
 * 播放页：整页背景是一层封面（模糊），所有玻璃控件浮在同一个 backdrop 上。
 * 背景内容必须先画，再画玻璃控件——drawBackdrop 会把背景录进去。
 *
 * 竖屏一列；横屏左信息右歌词——横屏可用高度只有 300~400dp，一列排下来控件会被挤出屏幕，
 * 所以封面/进度/控制收到左栏，右栏整块留给歌词（横屏时最想看的其实就是下一句唱什么）。
 */
@Composable
fun PlayerScreen(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    onOpenLyrics: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // 封面优先用 ViewModel 经电脑端代理下载好的位图（失败时退回代理 URL，再退回原始 URL）。
    val coverModel: Any? = state.coverBitmap ?: state.coverProxyUrl ?: state.coverUrl
    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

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

        // 横屏是沉浸式全屏（系统栏隐藏），这里按安全区再让一圈：刘海/挖孔那侧不会压到封面。
        if (landscape) {
            LandscapeContent(
                vm = vm,
                backdrop = backdrop,
                state = state,
                coverModel = coverModel,
                onOpenLyrics = onOpenLyrics,
                onOpenSettings = onOpenSettings,
            )
        } else {
            PortraitContent(
                vm = vm,
                backdrop = backdrop,
                state = state,
                coverModel = coverModel,
                onOpenLyrics = onOpenLyrics,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
private fun PortraitContent(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    coverModel: Any?,
    onOpenLyrics: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TopBar(state.connection, backdrop, onOpenSettings)
        SwipeableTrack(
            vm = vm,
            backdrop = backdrop,
            state = state,
            coverModel = coverModel,
            coverSize = 240.dp,
        )
        ProgressBlock(vm, state)
        Controls(vm, backdrop, state)
        BottomLinks(backdrop, onOpenLyrics, onOpenSettings, vertical = true)
    }
}

@Composable
private fun LandscapeContent(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    coverModel: Any?,
    onOpenLyrics: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左：封面 + 信息 + 进度 + 控制。封面边长跟着可用高度算，矮屏也不会被裁掉。
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val coverSide = minOf(maxWidth, maxHeight * 0.42f)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TopBar(state.connection, backdrop, onOpenSettings)
                Spacer(Modifier.height(8.dp))
                SwipeableTrack(
                    vm = vm,
                    backdrop = backdrop,
                    state = state,
                    coverModel = coverModel,
                    coverSize = coverSide,
                )
                Spacer(Modifier.height(8.dp))
                ProgressBlock(vm, state)
                Spacer(Modifier.height(2.dp))
                Controls(vm, backdrop, state)
                Spacer(Modifier.height(4.dp))
                Text(
                    "左右滑动切歌 · 单击播放/暂停",
                    color = Color.White.copy(alpha = 0.35f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        // 右：歌词。点一行跳到那一句。
        Column(Modifier.weight(1.15f).fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "歌词",
                    color = Color.White.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "点一行跳转",
                        color = Color.White.copy(alpha = 0.35f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "全屏",
                        color = Color.White.copy(alpha = 0.55f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.clickable { onOpenLyrics() }.padding(2.dp),
                    )
                }
            }
            LyricsPane(
                state = state,
                backdrop = backdrop,
                onSeek = { vm.seekTo(it) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 顶部：连接状态 + 设置入口。 */
@Composable
private fun TopBar(connection: ConnectionState, backdrop: LayerBackdrop, onOpenSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConnectionBadge(connection, backdrop)
        IconButton(onClick = onOpenSettings) {
            Icon(
                Icons.Filled.Settings,
                contentDescription = "设置",
                tint = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * 封面 + 曲目信息，整块可滑动：
 *   - 左右划一下：上一首 / 下一首（超过阈值才算，竖着划不动它）；
 *   - 单击：播放 / 暂停。
 *
 * 用自己的一段手势循环而不是 `clickable + detectHorizontalDragGestures`：两套手势检测叠在同一个节点上，
 * 「拖完抬手」会被点击检测当成一次点击，于是拖一下切歌又顺手切了播放状态。
 */
@Composable
private fun SwipeableTrack(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    coverModel: Any?,
    coverSize: Dp,
) {
    Column(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            val slop = viewConfiguration.touchSlop
            val threshold = 64.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var dx = 0f
                var dy = 0f
                var moved = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val delta = change.positionChange()
                    dx += delta.x
                    dy += delta.y
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) change.consume()
                    if (!change.pressed) break
                }
                when {
                    !moved -> vm.playPause()
                    abs(dx) >= threshold && abs(dx) > abs(dy) * 1.5f ->
                        if (dx < 0) vm.sendCommand("next") else vm.sendCommand("previous")
                }
            }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CoverCard(coverModel, backdrop, size = coverSize)
        TrackInfo(state)
    }
}

/**
 * 封面卡片。`size` 为具体边长时按它画（横屏按可用高度算出来的那个值）。
 */
@Composable
private fun CoverCard(coverModel: Any?, backdrop: LayerBackdrop, size: Dp) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        Modifier.size(size).glassSurface(backdrop, shape, alpha = 0.06f).padding(10.dp),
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
                modifier = Modifier.size(64.dp),
                tint = Color.White.copy(alpha = 0.5f),
            )
        }
    }
}

@Composable
private fun TrackInfo(state: PlayerUiState) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            state.song?.title?.ifBlank { null } ?: "未在播放",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOf(state.song?.artist, state.song?.album).filter { !it.isNullOrBlank() }.joinToString(" — "),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 进度条：拖动时只改本地值，松手才发一次 seek，避免拖一次发几十条命令。 */
@Composable
private fun ProgressBlock(vm: RemoteViewModel, state: PlayerUiState) {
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
            modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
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
}

@Composable
private fun Controls(vm: RemoteViewModel, backdrop: LayerBackdrop, state: PlayerUiState) {
    Row(
        Modifier.glassCapsule(backdrop, alpha = 0.16f).padding(horizontal = 18.dp, vertical = 6.dp),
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
}

/** 「查看歌词 / 设置」两个入口。竖屏竖排、横屏横排，免得占掉本就不多的高度。 */
@Composable
private fun BottomLinks(
    backdrop: LayerBackdrop,
    onOpenLyrics: () -> Unit,
    onOpenSettings: () -> Unit,
    vertical: Boolean,
) {
    val lyrics: @Composable () -> Unit = {
        Row(
            Modifier.glassCapsule(backdrop, alpha = 0.12f).clickable { onOpenLyrics() }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Outlined.Subject, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(16.dp))
            Text("歌词", color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val settings: @Composable () -> Unit = {
        Text(
            "设置",
            color = Color.White.copy(alpha = 0.55f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.clickable { onOpenSettings() }.padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
    if (vertical) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            lyrics()
            settings()
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            lyrics()
            settings()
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
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.glassCapsule(backdrop, alpha = 0.10f)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}
