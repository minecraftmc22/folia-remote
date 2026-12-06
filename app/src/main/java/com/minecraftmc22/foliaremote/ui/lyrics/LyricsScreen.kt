package com.minecraftmc22.foliaremote.ui.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import com.minecraftmc22.foliaremote.ui.theme.glassSurface
import com.minecraftmc22.foliaremote.vm.PlayerUiState

/**
 * 歌词页（竖屏点「歌词」进来的整页）：按行渲染，逐词时间戳驱动的当前词高亮，点一行跳过去。
 * 用平滑后的 positionSec（ViewModel 本地插值）驱动，滚动到当前行。
 */
@Composable
fun LyricsScreen(
    state: PlayerUiState,
    backdrop: Backdrop,
    showTranslation: Boolean,
    onBack: () -> Unit,
    onSeek: (Double) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "‹ 返回播放",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clickable { onBack() },
            )
            Text(
                state.song?.title ?: "歌词",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
            )
            LyricsPane(
                state = state,
                backdrop = backdrop,
                showTranslation = showTranslation,
                onSeek = onSeek,
                // weight 而不是 fillMaxSize：Column 的非权重子项会拿到整列高度，列表就顶出屏幕了。
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(top = 20.dp, bottom = 80.dp),
            )
        }
    }
}

/**
 * 歌词列表本体。横屏播放页右侧、竖屏歌词页共用同一份：只有一处高亮与滚动逻辑，
 * 也就不会出现「横屏的歌词和点进去的歌词页对不上」这种事。
 *
 * 点某一行 = 跳到那一行的开始时间（与拖进度条走同一条 seek）。
 */
@Composable
fun LyricsPane(
    state: PlayerUiState,
    backdrop: Backdrop,
    onSeek: (Double) -> Unit,
    modifier: Modifier = Modifier,
    showTranslation: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(vertical = 20.dp),
) {
    val lines = state.lyrics
    if (lines.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                "这首歌暂时没有歌词",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }

    // 当前行：最后一个开始时间 ≤ 当前位置的行。
    var currentIndex = -1
    for (i in lines.indices) {
        if (state.positionSec >= lines[i].startTime) currentIndex = i else break
    }

    val listState = rememberLazyListState()
    AutoScrollToCurrent(listState, currentIndex)

    LazyColumn(
        state = listState,
        modifier = modifier.fadeTopBottom(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(lines) { index, line ->
            LyricLine(
                line = line,
                active = index == currentIndex,
                position = state.positionSec,
                showTranslation = showTranslation,
                onClick = { onSeek(line.startTime) },
                modifier = Modifier.glassSurface(
                    backdrop,
                    RoundedCornerShape(14.dp),
                    alpha = if (index == currentIndex) 0.12f else 0.04f,
                ).padding(horizontal = 14.dp, vertical = 10.dp).fillMaxWidth(),
            )
        }
    }
}

/** 换行时把当前行滚到偏上一点的位置（留出下文的上下文）。 */
@Composable
private fun AutoScrollToCurrent(listState: LazyListState, currentIndex: Int) {
    val lookBehind = with(LocalDensity.current) { 40.dp.roundToPx() }
    LaunchedEffect(currentIndex) {
        if (currentIndex < 0) return@LaunchedEffect
        // 用户刚拖动列表时别抢：等它自己停下再跟。
        if (listState.isScrollInProgress) return@LaunchedEffect
        runCatching { listState.animateScrollToItem(currentIndex, scrollOffset = -lookBehind) }
    }
}

/**
 * 列表上下边缘淡出（DstIn 遮罩）。歌词是「滚到一半」的状态，硬切一刀会看到半张卡片，
 * 淡出后是自然的渐隐。配合 contentPadding 的上下留白，滚到顶/底时正文不会落在淡出区里。
 */
private fun Modifier.fadeTopBottom(edge: Dp = 20.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (size.height <= 0f) return@drawWithContent
        val fade = edge.toPx().coerceAtMost(size.height / 3f)
        val top = (fade / size.height).coerceIn(0f, 0.49f)
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                top to Color.Black,
                1f - top to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

@Composable
private fun LyricLine(
    line: LineDto,
    active: Boolean,
    position: Double,
    showTranslation: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val accent = LocalAccent.current
    val text = buildLyricText(line, active, position, accent)
    val translation = line.translation.trim()
    Column(modifier.clickable { onClick() }) {
        Text(
            text = text,
            fontSize = if (active) 19.sp else 15.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) accent else Color.White,
        )
        // 译文比原文小一号、淡一点：同一行里是补充信息，不该和原文抢注意力。
        if (showTranslation && translation.isNotEmpty()) {
            Text(
                text = translation,
                fontSize = if (active) 14.sp else 12.sp,
                color = if (active) accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.5f),
                lineHeight = if (active) 19.sp else 16.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** 逐词高亮：当前时间落在词的 [startTime, endTime] 内则该词高亮。 */
internal fun buildLyricText(
    line: LineDto,
    active: Boolean,
    position: Double,
    accent: Color,
): AnnotatedString = buildAnnotatedString {
    val joined = line.words.joinToString("") { it.text }
    // 整行原文优先：西文歌词的词不带空格，只有 fullText 里有；词与整行对不上时也退回整行。
    val full = line.fullText.ifBlank { joined }
    val highlightable = active && line.words.size > 1 && joined == full
    if (!highlightable) {
        append(full)
        return@buildAnnotatedString
    }
    line.words.forEach { word ->
        val done = position >= word.endTime
        val current = position >= word.startTime && position < word.endTime
        withStyle(
            SpanStyle(
                color = when {
                    current -> accent
                    done -> Color.White.copy(alpha = 0.55f)
                    else -> Color.White.copy(alpha = 0.85f)
                },
                fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
            ),
        ) {
            append(word.text)
        }
    }
}
