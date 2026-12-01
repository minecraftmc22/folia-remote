package com.minecraftmc22.foliaremote.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minecraftmc22.foliaremote.data.protocol.QueueItemDto
import com.minecraftmc22.foliaremote.vm.RemoteViewModel

/**
 * 播放列表：电脑端队列的只读镜像，点一行就让电脑播那一首。
 *
 * 队列由电脑端读（folium.playback.getQueue 只在渲染侧），这里不缓存也不自己排序——
 * 电脑上随机播放重排、加歌删歌，推下来的就是真的。
 */
@Composable
fun QueueScreen(vm: RemoteViewModel, onBack: () -> Unit) {
    val queue by vm.queue.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()

    // 进页面就要一份最新的；之后队列变化电脑端会自己推。
    LaunchedEffect(Unit) { vm.requestQueue() }

    val listState = rememberLazyListState()
    LaunchedEffect(queue?.currentIndex, queue?.items?.size) {
        val index = queue?.currentIndex ?: -1
        if (index >= 0 && index < (queue?.items?.size ?: 0)) {
            runCatching { listState.scrollToItem(index) }
        }
    }

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF0B1220), Color(0xFF0E1526))),
        ),
    ) {
        // 横屏是沉浸式（系统栏隐藏），这里再按安全区让一圈，刘海那侧不会压到返回箭头。
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text("播放列表", color = Color.White, style = MaterialTheme.typography.titleLarge)
                    Text(
                        queueSubtitle(queue?.length ?: 0, queue?.currentIndex ?: -1, queue?.items?.size ?: 0),
                        color = Color.White.copy(alpha = 0.55f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                IconButton(onClick = { vm.requestQueue() }) {
                    Icon(Icons.Filled.Refresh, "刷新", tint = Color.White.copy(alpha = 0.8f))
                }
            }

            // 变量别叫 items：会和 lazy 的 items(...) 撞名，编译器会先把它当成一个不可调用的属性。
            val rows = queue?.items.orEmpty()
            when {
                queue == null -> Hint("正在读取队列…")
                rows.isEmpty() -> Hint(
                    when (queue?.queueKind) {
                        "stage" -> "电脑端在用外部播放器，队列读不到"
                        "unavailable" -> "电脑端模组版本较旧（需要 1.6.1+），读不到播放列表"
                        else -> "队列是空的"
                    },
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(rows, key = { it.index }) { item ->
                        QueueRow(
                            item = item,
                            current = item.index == queue?.currentIndex,
                            playing = ui.playing,
                            onClick = { vm.playQueueItem(item) },
                        )
                    }
                }
            }
        }
    }
}

private fun queueSubtitle(length: Int, currentIndex: Int, shown: Int): String {
    if (length <= 0) return "队列是空的"
    val position = if (currentIndex >= 0) "正在播放第 ${currentIndex + 1} 首" else "当前这首不在队列里"
    return if (shown in 1 until length) {
        "共 $length 首 · $position · 手机上显示前 $shown 首"
    } else {
        "共 $length 首 · $position"
    }
}

@Composable
private fun Hint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun QueueRow(
    item: QueueItemDto,
    current: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val accent = Color(0xFF8FB4FF)
    Row(
        Modifier.fillMaxWidth()
            .background(
                if (current) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.05f),
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 序号用等宽感：一首歌 4 位以内，宽度固定住，标题左边缘就不会忽左忽右。
        Text(
            "${item.index + 1}",
            color = if (current) accent else Color.White.copy(alpha = 0.4f),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.width(28.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                item.title.ifBlank { "未知曲目" },
                color = if (current) accent else Color.White,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.artist.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    item.artist,
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (current) {
            Spacer(Modifier.width(8.dp))
            Text(
                if (playing) "正在播放" else "已暂停",
                color = accent.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}
