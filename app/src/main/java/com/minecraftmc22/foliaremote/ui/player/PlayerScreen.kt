package com.minecraftmc22.foliaremote.ui.player

import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.StayCurrentPortrait
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.ui.lyrics.LyricsPane
import com.minecraftmc22.foliaremote.ui.theme.glassCapsule
import com.minecraftmc22.foliaremote.ui.theme.glassSurface
import com.minecraftmc22.foliaremote.vm.PlayerUiState
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import kotlinx.coroutines.delay
import kotlin.math.abs

/** 秒 -> mm:ss。 */
private fun fmt(sec: Double): String {
    if (sec < 0 || !sec.isFinite()) return "0:00"
    val total = sec.toInt()
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/**
 * Compose 树里拿到的 context 不一定是 Activity（外面包着 ContextThemeWrapper），
 * 沿着 baseContext 一层层剥到 Activity 为止——FLAG_KEEP_SCREEN_ON 要加在它的 window 上。
 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 竖屏/横屏按钮：强制锁到指定方向（requestedOrientation）。
 * 一旦用按钮锁过方向，系统自动旋转会被它接管——想转回去就按对面那个按钮，
 * 行为可预期，不会出现「按了竖屏但手机横着握着所以没反应」。
 */
private fun setOrientation(activity: Activity, landscape: Boolean) {
    activity.requestedOrientation = if (landscape) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
}

/**
 * 播放页：整页背景是一层封面（模糊），所有玻璃控件浮在同一个 backdrop 上。
 * 背景内容必须先画，再画玻璃控件——drawBackdrop 会把背景录进去。
 *
 * 竖屏一列；横屏左信息右歌词——横屏可用高度只有 300dp 上下，一列排下来控件会被挤出屏幕，
 * 所以封面/进度/控制收到左栏，右栏整块留给歌词（横屏时最想看的其实就是下一句唱什么）。
 */
@Composable
fun PlayerScreen(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    showTranslation: Boolean,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // 封面优先用 ViewModel 经电脑端代理下载好的位图（失败时退回代理 URL，再退回原始 URL）。
    val coverModel: Any? = state.coverBitmap ?: state.coverProxyUrl ?: state.coverUrl
    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    // 电脑端歌词样式选择（模组 1.7.0+）：竖屏在底部胶囊行、横屏在歌词栏标题上，共用这一张表。
    var showLyricStyles by remember { mutableStateOf(false) }

    // 屏幕常亮：FLAG_KEEP_SCREEN_ON 挂在播放页的组合生命周期上——离开播放页（设置 / 队列 / 歌词页）
    // onDispose 会把标志摘掉，其他页面不受影响。设置里关掉时这里也立刻收效，不用重启页面。
    val app = vm.app.collectAsStateWithLifecycle().value
    val keepScreenOn = app.keepScreenOn
    val activity = LocalView.current.context.findActivity()
    val window = activity?.window
    DisposableEffect(window, keepScreenOn) {
        if (keepScreenOn) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // 竖屏右上角「横屏」/ 横屏右上角「竖屏」。
    val toggleOrientation: (Boolean) -> Unit = { landscape ->
        activity?.let { setOrientation(it, landscape) }
    }

    Box(Modifier.fillMaxSize()) {
        BackdropLayer(coverModel, backdrop)

        if (landscape) {
            LandscapeContent(
                vm = vm,
                backdrop = backdrop,
                state = state,
                coverModel = coverModel,
                showTranslation = showTranslation,
                lyricsLeft = app.isLandscapeLyricsLeft,
                onOpenLyrics = onOpenLyrics,
                onOpenQueue = onOpenQueue,
                onOpenSettings = onOpenSettings,
                onOpenLyricStyles = { showLyricStyles = true },
                // 横屏页的按钮显示「竖屏」：要切去竖屏。
                onToggleOrientation = { toggleOrientation(false) },
            )
        } else {
            PortraitContent(
                vm = vm,
                backdrop = backdrop,
                state = state,
                coverModel = coverModel,
                onOpenLyrics = onOpenLyrics,
                onOpenQueue = onOpenQueue,
                onOpenSettings = onOpenSettings,
                onOpenLyricStyles = { showLyricStyles = true },
                // 竖屏页的按钮显示「横屏」：要切去横屏。
                onToggleOrientation = { toggleOrientation(true) },
            )
        }

        if (showLyricStyles) {
            LyricStylesSheet(vm = vm, onDismiss = { showLyricStyles = false })
        }
    }
}

/**
 * 背景层：封面铺满 + 重模糊 + 渐变遮罩（被 layerBackdrop 记录进 glass 效果）。
 *
 * 一定要模糊：投屏/流媒体给的封面常常自带大号歌手名或封面字样（比如这张封面上印着
 * "LUCAS & STEVE / BEST OF ME"），原图放大到整屏后那行字会变成屏幕中央一坨巨大的噪点，
 * 直接压在标题和歌词上，看上去像布局坏了。模糊后只剩一层氛围色。
 *
 * minSdk 26 的机器没有 RenderEffect（API 31 起才有），blur 会被忽略，那边靠更重的遮罩压住。
 */
@Composable
private fun BackdropLayer(coverModel: Any?, backdrop: LayerBackdrop) {
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Box(Modifier.fillMaxSize().background(Color(0xFF0B1220)).layerBackdrop(backdrop)) {
        if (coverModel != null) {
            AsyncImage(
                model = coverModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // 稍微放大，模糊后边缘不会露出底色。
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.15f
                        scaleY = 1.15f
                    }
                    .blur(radius = 56.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded),
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    if (canBlur) {
                        listOf(Color(0x9E0B1220), Color(0xE80B1220))
                    } else {
                        listOf(Color(0xD60B1220), Color(0xF50B1220))
                    },
                ),
            ),
        )
    }
}

@Composable
private fun PortraitContent(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    coverModel: Any?,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLyricStyles: () -> Unit,
    onToggleOrientation: () -> Unit,
) {
    // 竖屏一般放得下，但小屏 + 大字体缩放时也会超，加个滚动兜底，不裁控件。
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TopBar(
            state.connection, backdrop, compact = false,
            onOpenSettings = onOpenSettings,
            onToggleOrientation = onToggleOrientation,
            onRefresh = { vm.refreshConnection() },
        )
        SwipeableTrack(
            vm = vm,
            backdrop = backdrop,
            state = state,
            coverModel = coverModel,
            coverSize = 240.dp,
        )
        ProgressBlock(vm, state)
        Controls(vm, backdrop, state, onOpenQueue = onOpenQueue)
        BottomLinks(backdrop, onOpenLyrics, onOpenQueue, onOpenSettings, onOpenLyricStyles)
    }
}

/**
 * 横屏：两栏（封面信息控制 / 歌词）按「设置 - 外观」决定左右顺序，默认左控制栏右歌词。
 *
 * 控制栏不用百分比拍脑袋定封面大小，而是把「进度 + 控制」按固定高度先扣掉，剩下的高度全部给
 * 封面块（weight(1f) + BoxWithConstraints 算边长）。之前写死 42% 高度，在 315dp 高的横屏上
 * 累计超出 70dp，播放控制整条被屏幕下边缘切掉了。
 */
@Composable
private fun LandscapeContent(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    coverModel: Any?,
    showTranslation: Boolean,
    lyricsLeft: Boolean,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLyricStyles: () -> Unit,
    onToggleOrientation: () -> Unit,
) {
    val infoColumn: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            TopBar(
                state.connection, backdrop, compact = true, onOpenSettings = null,
                onRefresh = { vm.refreshConnection() },
            )
            Spacer(Modifier.height(6.dp))
            // 中间剩余高度：封面边长 = min(栏宽, 剩余高度 - 标题/歌手占位)，矮屏也不会溢出。
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                BoxWithConstraints {
                    val side = minOf(maxWidth, maxHeight - 58.dp).coerceAtLeast(48.dp)
                    SwipeableTrack(
                        vm = vm,
                        backdrop = backdrop,
                        state = state,
                        coverModel = coverModel,
                        coverSize = side,
                        compact = true,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            ProgressBlock(vm, state, compact = true)
            Spacer(Modifier.height(4.dp))
            Controls(
                vm = vm,
                backdrop = backdrop,
                state = state,
                compact = true,
                onOpenQueue = onOpenQueue,
            )
        }
    }
    // 歌词栏：点一行跳到那一句；工具栏按钮放标题行右侧，随歌词栏一起交换。
    val lyricsColumn: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 2.dp),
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
                        color = Color.White.copy(alpha = 0.32f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        "样式",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.clickable { onOpenLyricStyles() }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        "全屏",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.clickable { onOpenLyrics() }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    // 设置 / 竖屏入口放在歌词栏标题行右侧，随歌词栏一起交换位置。
                    IconButton(onClick = onToggleOrientation, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Filled.StayCurrentPortrait,
                            contentDescription = "竖屏",
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = "设置",
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            LyricsPane(
                state = state,
                backdrop = backdrop,
                showTranslation = showTranslation,
                onSeek = { vm.seekTo(it) },
                // 必须带 weight：Column 里的非权重子项能拿到整列高度，直接 fillMaxSize 会把
                // 列表撑到「顶栏 + 整屏高」，底部一截跑到屏幕外面去。
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }

    Row(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (lyricsLeft) {
            lyricsColumn(Modifier.weight(1.1f).fillMaxHeight())
            infoColumn(Modifier.weight(1f).fillMaxHeight())
        } else {
            infoColumn(Modifier.weight(1f).fillMaxHeight())
            lyricsColumn(Modifier.weight(1.1f).fillMaxHeight())
        }
    }
}

/** 顶部：连接状态（横屏时设置入口在歌词栏右上角，这里就不重复放了）。 */
@Composable
private fun TopBar(
    connection: ConnectionState,
    backdrop: LayerBackdrop,
    compact: Boolean,
    onOpenSettings: (() -> Unit)?,
    onToggleOrientation: (() -> Unit)? = null,
    onRefresh: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConnectionBadge(connection, backdrop, compact)
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 「刷新远程连接」：状态看着不动（半死 socket）时点一下，立刻拉快照 + 重建 WS，
            // 不用等后台看门狗那 15 秒。
            IconButton(
                onClick = onRefresh,
                modifier = if (compact) Modifier.size(34.dp) else Modifier,
            ) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = "刷新远程连接",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(if (compact) 20.dp else 22.dp),
                )
            }
            // 竖屏右上角的「横屏」按钮：手机横过来还不转的话（锁了竖转），点一下直接进横屏布局。
            if (onToggleOrientation != null) {
                IconButton(
                    onClick = onToggleOrientation,
                    modifier = if (compact) Modifier.size(34.dp) else Modifier,
                ) {
                    Icon(
                        Icons.Filled.StayCurrentLandscape,
                        contentDescription = "横屏",
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(if (compact) 20.dp else 22.dp),
                    )
                }
            }
            if (onOpenSettings != null) {
                IconButton(onClick = onOpenSettings, modifier = if (compact) Modifier.size(34.dp) else Modifier) {
                    Icon(
                        Icons.Filled.Settings,
                        contentDescription = "设置",
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(if (compact) 20.dp else 22.dp),
                    )
                }
            }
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
    compact: Boolean = false,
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
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        CoverCard(coverModel, backdrop, size = coverSize)
        TrackInfo(state, compact = compact)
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

/** 曲目信息。横屏高度紧，标题只给一行，保证封面块高度可预测（不会因为长标题再溢出）。 */
@Composable
private fun TrackInfo(state: PlayerUiState, compact: Boolean = false) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            state.song?.title?.ifBlank { null } ?: "未在播放",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = if (compact) 1 else 2,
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

/**
 * 进度条：拖动时只改本地值，松手才发一次 seek，避免拖一次发几十条命令。
 * 横屏把时间放到滑杆两端，省掉一行高度。
 */
@Composable
private fun ProgressBlock(vm: RemoteViewModel, state: PlayerUiState, compact: Boolean = false) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val live = if (state.durationSec > 0) {
        (state.positionSec / state.durationSec).toFloat().coerceIn(0f, 1f)
    } else 0f
    val animated by animateFloatAsState(targetValue = live, label = "progress")
    val shown = dragging ?: animated

    val onSeek: (Float) -> Unit = { dragging = it }
    val onDone: () -> Unit = {
        val target = dragging
        dragging = null
        if (target != null && state.durationSec > 0) {
            vm.sendCommand("seek", target.toDouble() * state.durationSec)
        }
    }
    val timeStyle = MaterialTheme.typography.bodySmall
    val dim = Color.White.copy(alpha = 0.75f)
    val accent = LocalAccent.current
    val sliderColors = SliderDefaults.colors(
        thumbColor = accent,
        activeTrackColor = accent,
        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
    )

    if (compact) {
        // 时间固定宽度：不然 0:09 -> 0:10 时滑杆会跟着左右跳一下。
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                fmt(shown.toDouble() * state.durationSec),
                color = dim,
                style = timeStyle,
                textAlign = TextAlign.End,
                modifier = Modifier.width(38.dp),
            )
            Slider(
                value = shown,
                onValueChange = onSeek,
                onValueChangeFinished = onDone,
                colors = sliderColors,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp).heightIn(min = 24.dp),
            )
            Text(
                fmt(state.durationSec),
                color = dim,
                style = timeStyle,
                textAlign = TextAlign.Start,
                modifier = Modifier.width(38.dp),
            )
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Slider(
                value = shown,
                onValueChange = onSeek,
                onValueChangeFinished = onDone,
                colors = sliderColors,
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmt(shown.toDouble() * state.durationSec), color = dim, style = timeStyle)
                Text(fmt(state.durationSec), color = dim, style = timeStyle)
            }
        }
    }
}

@Composable
private fun Controls(
    vm: RemoteViewModel,
    backdrop: LayerBackdrop,
    state: PlayerUiState,
    compact: Boolean = false,
    onOpenQueue: (() -> Unit)? = null,
) {
    Row(
        Modifier.glassCapsule(backdrop, alpha = 0.16f)
            .padding(horizontal = if (compact) 10.dp else 16.dp, vertical = if (compact) 2.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        // 窗口开关一出现，这条会宽出两颗按钮：把间距收紧，窄屏竖屏（360dp 这类）才不会顶出胶囊。
        horizontalArrangement = Arrangement.spacedBy(
            when {
                state.windowControl -> 4.dp
                compact -> 6.dp
                else -> 10.dp
            },
        ),
    ) {
        // 播放列表入口：放在最左边，和「上一首」隔开一点，免得想切歌点成了列表。
        if (onOpenQueue != null) {
            IconButton(
                onClick = onOpenQueue,
                modifier = if (compact) Modifier.size(34.dp) else Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Filled.QueueMusic,
                    "播放列表",
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.size(if (compact) 20.dp else 24.dp),
                )
            }
            Spacer(Modifier.width(if (compact) 2.dp else 6.dp))
        }
        // 「喜欢」当前这首（电脑端模组 1.7.0+ 才有；旧模组收不到 liked 字段，按钮不显示）。
        if (state.likeSupported) {
            IconButton(onClick = { vm.toggleLike() }, modifier = if (compact) Modifier.size(34.dp) else Modifier.size(40.dp)) {
                Icon(
                    if (state.liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    if (state.liked) "取消喜欢" else "喜欢",
                    tint = if (state.liked) LocalAccent.current else Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.size(if (compact) 20.dp else 24.dp),
                )
            }
        }
        IconButton(onClick = { vm.sendCommand("previous") }, modifier = if (compact) Modifier.size(38.dp) else Modifier) {
            Icon(
                Icons.Filled.SkipPrevious,
                "上一首",
                tint = Color.White,
                modifier = Modifier.size(if (compact) 26.dp else 32.dp),
            )
        }
        IconButton(onClick = { vm.playPause() }, modifier = if (compact) Modifier.size(44.dp) else Modifier) {
            Icon(
                if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                "播放/暂停", tint = Color.White,
                modifier = Modifier.size(if (compact) 34.dp else 40.dp),
            )
        }
        IconButton(onClick = { vm.sendCommand("next") }, modifier = if (compact) Modifier.size(38.dp) else Modifier) {
            Icon(
                Icons.Filled.SkipNext,
                "下一首",
                tint = Color.White,
                modifier = Modifier.size(if (compact) 26.dp else 32.dp),
            )
        }
        // 电脑端窗口的两个开关，放在控制条最右边：与「切歌」隔开，免得手滑把窗口点没了。
        // 老模组 / 浏览器里跑的 Folia 碰不到宿主窗口，这时一个都不显示。
        if (state.windowControl) {
            WindowToggle(
                icon = Icons.Filled.Mouse,
                label = if (state.clickThrough) "关闭穿透" else "穿透",
                active = state.clickThrough,
                compact = compact,
                onClick = { vm.setClickThrough(!state.clickThrough) },
            )
            // 「置顶」只在穿透打开时出现：穿透后窗口点不到，它的用处就是把窗口钉在最上面看。
            AnimatedVisibility(
                visible = state.clickThrough,
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally(),
            ) {
                WindowToggle(
                    icon = Icons.Filled.PushPin,
                    label = if (state.alwaysOnTop) "取消置顶" else "置顶",
                    active = state.alwaysOnTop,
                    compact = compact,
                    onClick = { vm.setAlwaysOnTop(!state.alwaysOnTop) },
                )
            }
        }
    }
}

/**
 * 控制条右侧的窗口开关（穿透 / 置顶）。打开时染成主题里的「在线」绿，和播放控制的白区分开：
 * 这两个按钮改的是电脑上的窗口，不是当前这首歌。
 */
@Composable
private fun WindowToggle(
    icon: ImageVector,
    label: String,
    active: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        // 比播放控制那几颗小一号：竖屏 360dp 上「穿透 + 置顶」两颗并排才放得下。
        modifier = Modifier.size(if (compact) 34.dp else 36.dp),
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (active) LocalAccent.current else Color.White.copy(alpha = 0.55f),
            modifier = Modifier.size(if (compact) 19.dp else 20.dp),
        )
    }
}

/** 「播放列表 / 歌词 / 歌词样式」三个胶囊 + 设置文字。竖屏用（横屏这两个入口在左栏胶囊与歌词栏标题上）。 */
@Composable
private fun BottomLinks(
    backdrop: LayerBackdrop,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLyricStyles: () -> Unit,
) {
    val pill: @Composable (ImageVector, String, () -> Unit) -> Unit = { icon, text, onClick ->
        Row(
            Modifier.glassCapsule(backdrop, alpha = 0.12f).clickable { onClick() }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(16.dp))
            Text(text, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodyMedium)
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            pill(Icons.Filled.QueueMusic, "播放列表", onOpenQueue)
            pill(Icons.Outlined.Subject, "歌词", onOpenLyrics)
            pill(Icons.Filled.Palette, "歌词样式", onOpenLyricStyles)
        }
        Text(
            "设置",
            color = Color.White.copy(alpha = 0.55f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.clickable { onOpenSettings() }.padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

/**
 * 电脑端歌词样式选择（宿主的可视化/歌词动画模式，模组 1.7.1+）。
 * 打开时向电脑端要一次列表；电脑端在别处切了样式也会推过来，这里的高亮跟着真值走。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricStylesSheet(vm: RemoteViewModel, onDismiss: () -> Unit) {
    val styles by vm.lyricStyles.collectAsStateWithLifecycle()
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.requestLyricStyles()
        delay(5_000)
        waited = true
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF10192B)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("电脑端歌词样式", color = Color.White, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            val data = styles
            when {
                data == null -> Text(
                    if (waited) "电脑端没有回应，请重新打开样式" else "正在读取…",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
                !data.available -> Text(
                    "电脑端不支持切换歌词样式（模组需要 1.7.0+）",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(data.styles, key = { it.id }) { style ->
                        val isCurrent = style.id == data.current
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    if (isCurrent) LocalAccent.current.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.05f),
                                    RoundedCornerShape(12.dp),
                                )
                                .clickable { vm.setLyricStyle(style.id) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                style.label.ifBlank { style.id },
                                color = if (isCurrent) LocalAccent.current else Color.White,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isCurrent) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isCurrent) {
                                Icon(Icons.Filled.Check, "当前样式", tint = LocalAccent.current, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 顶部连接状态：区分「没连上」和「没在播放」，排查时一眼能看出来。 */
@Composable
private fun ConnectionBadge(connection: ConnectionState, backdrop: LayerBackdrop, compact: Boolean = false) {
    val (text, color) = when (connection) {
        is ConnectionState.Connected -> "已连接 ${connection.host}:${connection.port}" to LocalAccent.current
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
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 3.dp else 4.dp),
    )
}
