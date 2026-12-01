package com.minecraftmc22.foliaremote.ui.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.ui.theme.glassSurface
import com.minecraftmc22.foliaremote.vm.PlayerUiState
import kotlinx.coroutines.launch

/**
 * 歌词页：按行渲染，逐词时间戳驱动的当前词高亮。
 * 用平滑后的 positionSec（ViewModel 本地插值）驱动，滚动到当前行。
 */
@Composable
fun LyricsScreen(state: PlayerUiState, backdrop: Backdrop, onBack: () -> Unit) {
    val lines = state.lyrics
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // 找到当前行（startTime <= position < endTime，否则取最后一个 startTime <= position）。
    var currentIndex = -1
    for (i in lines.indices) {
        if (state.positionSec >= lines[i].startTime) currentIndex = i else break
    }
    if (currentIndex >= 0 && lines[currentIndex].endTime > 0 && state.positionSec > lines[currentIndex].endTime) {
        // 行间空隙：保留上一行高亮直到下一行开始。
    }

    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0) {
            scope.launch {
                listState.animateScrollToItem(
                    index = currentIndex,
                    scrollOffset = -200,
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 28.dp),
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
            if (lines.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("这首歌暂时没有歌词", color = Color.White.copy(alpha = 0.6f))
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(lines) { index, line ->
                        LyricLine(
                            line = line,
                            active = index == currentIndex,
                            position = state.positionSec,
                            modifier = Modifier.glassSurface(
                                backdrop,
                                androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                                alpha = if (index == currentIndex) 0.12f else 0.04f,
                            ).padding(horizontal = 14.dp, vertical = 10.dp).fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricLine(line: LineDto, active: Boolean, position: Double, modifier: Modifier) {
    val text = buildLyricText(line, active, position)
    Text(
        text = text,
        fontSize = if (active) 19.sp else 16.sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        color = Color.White,
        modifier = modifier,
    )
}

/** 逐词高亮：当前时间落在词的 [startTime, endTime] 内则该词高亮。 */
private fun buildLyricText(line: LineDto, active: Boolean, position: Double): AnnotatedString = buildAnnotatedString {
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
                    current -> Color(0xFF8FB4FF)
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
