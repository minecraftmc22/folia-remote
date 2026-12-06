package com.minecraftmc22.foliaremote.ui.queue

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.minecraftmc22.foliaremote.data.protocol.OmniMessage
import com.minecraftmc22.foliaremote.data.protocol.QueueItemDto
import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import kotlinx.coroutines.delay

/**
 * 播放列表：电脑端队列的镜像。点一行让电脑播那一首；长按进入多选，可批量删除；
 * 工具条有 随机打乱 / 在线搜索添加 / 刷新。
 *
 * 队列本身由电脑端读（folium.playback.getQueue 只在渲染侧），这里不缓存也不自己排序——
 * 电脑上随机播放重排、加歌删歌，推下来的就是真的。删除走 removeQueue 命令，
 * 电脑端核对版本后原子替换，不会删错行。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(vm: RemoteViewModel, onBack: () -> Unit) {
    val queue by vm.queue.collectAsStateWithLifecycle()
    val queueCovers by vm.queueCovers.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()

    // 进页面就要一份最新的；之后队列变化电脑端会自己推。
    LaunchedEffect(Unit) { vm.requestQueue() }

    var query by remember { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var showSearchSheet by remember { mutableStateOf(false) }

    val rows = queue?.items.orEmpty()
    val filtered = if (query.isBlank()) rows else rows.filter { item ->
        item.title.contains(query, ignoreCase = true) || item.artist.contains(query, ignoreCase = true)
    }

    val listState = rememberLazyListState()
    LaunchedEffect(queue?.currentIndex, queue?.items?.size) {
        if (selecting) return@LaunchedEffect // 多选模式别抢滚动
        val index = queue?.currentIndex ?: -1
        if (index >= 0 && index < (queue?.items?.size ?: 0)) {
            runCatching { listState.scrollToItem(index) }
        }
    }
    // 队列更新后把选择里已经不存在的位置清掉，避免「删不存在的歌」。
    LaunchedEffect(queue?.version) {
        val alive = queue?.items?.map { it.index }?.toSet() ?: emptySet()
        selected = selected.intersect(alive)
        if (selecting && selected.isEmpty()) selecting = false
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
                // 随机打乱：发给电脑端 shuffleQueue（当前这首保持在第一位），推回来的就是新顺序。
                IconButton(onClick = { vm.shuffleQueue() }) {
                    Icon(Icons.Filled.Shuffle, "随机播放", tint = Color.White.copy(alpha = 0.8f))
                }
                // 在线搜索添加（电脑端模组 1.7.0+）。
                IconButton(onClick = { showSearchSheet = true }) {
                    Icon(Icons.Filled.Add, "添加歌曲", tint = Color.White.copy(alpha = 0.8f))
                }
                IconButton(onClick = { vm.requestQueue() }) {
                    Icon(Icons.Filled.Refresh, "刷新", tint = Color.White.copy(alpha = 0.8f))
                }
            }

            // 搜索框：只过滤手机上的显示，不发任何命令——队列还是电脑端那份真队列。
            if (rows.isNotEmpty() && !selecting) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    placeholder = { Text("搜索队列里的歌名 / 歌手", color = Color.White.copy(alpha = 0.4f)) },
                    leadingIcon = { Icon(Icons.Filled.Search, null, tint = Color.White.copy(alpha = 0.5f)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Close, "清空", tint = Color.White.copy(alpha = 0.6f))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Color(0xFF8FB4FF),
                        focusedBorderColor = Color(0xFF8FB4FF).copy(alpha = 0.5f),
                        unfocusedBorderColor = Color.White.copy(alpha = 0.15f),
                    ),
                )
            }

            // 多选模式的操作条：删除所选 / 全不选 / 退出。
            if (selecting) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "已选 ${selected.size} 首",
                        color = LocalAccent.current,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { selected = emptySet(); selecting = false }) { Text("取消") }
                    TextButton(
                        enabled = selected.isNotEmpty(),
                        onClick = {
                            vm.removeQueueItems(selected.toList().sorted())
                            selected = emptySet()
                            selecting = false
                        },
                    ) {
                        Text("删除", color = if (selected.isEmpty()) Color.White.copy(alpha = 0.4f) else Color(0xFFFF8A80))
                    }
                }
            }

            when {
                queue == null -> Hint("正在读取队列…")
                rows.isEmpty() -> Hint(
                    when (queue?.queueKind) {
                        "stage" -> "电脑端在用外部播放器，队列读不到"
                        "unavailable" -> "电脑端模组版本较旧（需要 1.6.1+），读不到播放列表"
                        else -> "队列是空的"
                    },
                )
                filtered.isEmpty() -> Hint("没有匹配「$query」的歌")
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filtered, key = { it.index }) { item ->
                        val isSelected = item.index in selected
                        QueueRow(
                            item = item,
                            coverUrl = vm.coverProxyUrl(queueCovers[item.index.toString()]),
                            current = item.index == queue?.currentIndex,
                            playing = ui.playing,
                            selecting = selecting,
                            selected = isSelected,
                            onClick = {
                                if (selecting) {
                                    selected = if (isSelected) selected - item.index else selected + item.index
                                } else {
                                    vm.playQueueItem(item)
                                }
                            },
                            onLongClick = {
                                if (!selecting) {
                                    selecting = true
                                    selected = setOf(item.index)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showSearchSheet) {
        OnlineSearchSheet(vm = vm, onDismiss = { showSearchSheet = false })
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(
    item: QueueItemDto,
    coverUrl: String?,
    current: Boolean,
    playing: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val accent = LocalAccent.current
    Row(
        Modifier.fillMaxWidth()
            .background(
                when {
                    selected -> accent.copy(alpha = 0.22f)
                    current -> accent.copy(alpha = 0.14f)
                    else -> Color.White.copy(alpha = 0.05f)
                },
                RoundedCornerShape(12.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            // 多选模式的勾选圈：选中的实心 √。
            Box(
                Modifier.size(20.dp)
                    .background(
                        if (selected) accent else Color.Transparent,
                        RoundedCornerShape(6.dp),
                    )
                    .border(
                        1.5.dp,
                        if (selected) accent else Color.White.copy(alpha = 0.4f),
                        RoundedCornerShape(6.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(Icons.Filled.Check, null, tint = Color(0xFF0B1220), modifier = Modifier.size(14.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
        } else {
            Box(
                Modifier.size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                if (coverUrl != null) {
                    AsyncImage(
                        model = coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        "${item.index + 1}",
                        color = if (current) accent else Color.White.copy(alpha = 0.4f),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }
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
        if (!selecting && current) {
            Spacer(Modifier.width(8.dp))
            Text(
                if (playing) "正在播放" else "已暂停",
                color = accent.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/**
 * 在线搜索（宿主 Omni 源）：输入关键词 → 电脑端代搜 → 结果里点「播放 / 加入」。
 * 歌曲句柄留在电脑端，这里只回传 searchId + 序号，手机不接触任何凭据。
 * 电脑端模组 < 1.7.1 或宿主没有 Omni 时会收到 omni-unavailable，这里给出明确提示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnlineSearchSheet(vm: RemoteViewModel, onDismiss: () -> Unit) {
    val omni by vm.omni.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var providerId by remember { mutableStateOf<String?>(null) }
    // 记下这次会话里最近一次「是我发起的」应答，避免别人手机搜的结果串台。
    var mySearch by remember { mutableStateOf(0L) }
    var myQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchTimedOut by remember { mutableStateOf(false) }

    LaunchedEffect(mySearch) {
        if (mySearch == 0L) return@LaunchedEffect
        val token = mySearch
        searching = true
        searchTimedOut = false
        delay(10_000)
        if (mySearch == token) {
            searching = false
            searchTimedOut = true
        }
    }

    val isMine = omni != null && omni!!.query == myQuery && omni!!.at + 60_000L >= mySearch
    LaunchedEffect(omni?.query, omni?.at, myQuery, mySearch) {
        if (omni?.query == myQuery && (omni?.at ?: 0L) + 60_000L >= mySearch) searching = false
    }

    fun doSearch(text: String = query) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        mySearch = System.currentTimeMillis()
        myQuery = trimmed
        vm.searchOnline(trimmed, providerId)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF10192B)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("在线搜索", color = Color.White, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("歌名 / 歌手", color = Color.White.copy(alpha = 0.4f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                trailingIcon = {
                    TextButton(onClick = { doSearch() }, enabled = query.isNotBlank()) { Text("搜索") }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = LocalAccent.current,
                    focusedBorderColor = LocalAccent.current.copy(alpha = 0.5f),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.15f),
                ),
            )
            // 音源切换：多于一个可搜源时才出现；留空 = 电脑端当前选中的源。
            val providers = omni?.providers.orEmpty()
            if (providers.size > 1) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    providers.take(4).forEach { provider ->
                        FilterChip(
                            selected = providerId == provider.id,
                            onClick = {
                                providerId = if (providerId == provider.id) null else provider.id
                                if (myQuery.isNotEmpty()) doSearch(myQuery)
                            },
                            label = { Text(provider.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            when {
                isMine && omni!!.error.isNotEmpty() -> Hint(
                    if (omni!!.error == "omni-unavailable") {
                        "电脑端不支持在线搜索（模组需要 1.7.1+，Folia 需要 1.7+）"
                    } else {
                        "搜索失败：${omni!!.error}"
                    },
                    compact = true,
                )
                isMine -> {
                    if (omni!!.results.isEmpty()) {
                        Hint("没有找到相关歌曲", compact = true)
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().height(360.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(omni!!.results, key = { "${omni!!.searchId}-${it.index}" }) { song ->
                                val searchId = omni!!.searchId
                                OmniRow(
                                    coverUrl = vm.coverProxyUrl(song.cover),
                                    title = song.title,
                                    artist = song.artist,
                                    album = song.album,
                                    onPlay = { vm.playSearchResult(searchId, song.index, enqueue = false) },
                                    onEnqueue = { vm.playSearchResult(searchId, song.index, enqueue = true) },
                                )
                            }
                        }
                    }
                }
                searching -> Hint("正在搜索…", compact = true)
                searchTimedOut -> Hint("电脑端没有回应，请重新搜索", compact = true)
                else -> Hint("输入关键词开始搜索", compact = true)
            }
        }
    }
}

@Composable
private fun OmniRow(
    coverUrl: String?,
    title: String,
    artist: String,
    album: String,
    onPlay: () -> Unit,
    onEnqueue: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            if (coverUrl != null) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Icons.Filled.Search, null, tint = Color.White.copy(alpha = 0.35f), modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title.ifBlank { "未知曲目" },
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(artist, album).filter { it.isNotBlank() }.joinToString(" — "),
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onPlay) { Text("播放") }
        TextButton(onClick = onEnqueue) { Text("加入") }
    }
}

@Composable
private fun Hint(text: String, compact: Boolean = false) {
    Box(
        Modifier.fillMaxWidth().then(if (compact) Modifier.height(120.dp) else Modifier.fillMaxSize()),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodyMedium)
    }
}
