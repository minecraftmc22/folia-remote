package com.minecraftmc22.foliaremote.ui.together

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.data.protocol.OmniProviderDto
import com.minecraftmc22.foliaremote.data.protocol.OmniSongDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherChatMessageDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherFavoriteDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherMemberDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherPlaybackDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherPublicRoomDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherQueueItemDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherRoomDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherSearchMessage
import com.minecraftmc22.foliaremote.data.protocol.TogetherSongDto
import com.minecraftmc22.foliaremote.data.protocol.parseHexColor
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import com.minecraftmc22.foliaremote.vm.TogetherDataState
import com.minecraftmc22.foliaremote.vm.TogetherLyricsState
import com.minecraftmc22.foliaremote.vm.TogetherRoomState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 一起听搜索的页面级状态：切换标签页不丢输入，并用 lastQuery 过滤别人的 / 过期的应答。 */
private data class SearchUiState(
    val query: String = "",
    val providerId: String? = null,
    val lastQuery: String = "",
    val searching: Boolean = false,
    val timedOut: Boolean = false,
    val attempt: Long = 0L,
)

/**
 * 一起听：手机通过配对的电脑（JES 1.9.0+）加入 / 创建房间。
 *
 * 未加入时提供房间号加入、创建房间与公开房间列表；加入后按标签页展示房间信息、队列、搜索点歌、
 * 聊天、收藏与歌词。房间状态全部由电脑端推送，手机只发 `together.*` 命令；没有控制权限或
 * 未连接电脑时对应控件禁用，队列只读时隐藏移除/排序按钮。
 */
@Composable
fun TogetherScreen(vm: RemoteViewModel, onBack: () -> Unit) {
    val roomState by vm.togetherRoom.collectAsStateWithLifecycle()
    val data by vm.togetherData.collectAsStateWithLifecycle()
    val search by vm.togetherSearch.collectAsStateWithLifecycle()
    val lyrics by vm.togetherLyrics.collectAsStateWithLifecycle()
    val publicRooms by vm.togetherPublicRooms.collectAsStateWithLifecycle()
    val error by vm.togetherError.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val canAct = connection is ConnectionState.Connected

    val state = roomState
    val room = state?.room
    val active = state?.active == true && room != null
    val roomId = room?.id.orEmpty()
    val livePosition = rememberLivePosition(state?.playback, state?.playbackAtMs ?: 0L)

    var tab by remember { mutableStateOf(0) }
    var showLeaveConfirm by remember { mutableStateOf(false) }
    var joinCode by remember { mutableStateOf("") }
    var joinPassword by remember { mutableStateOf("") }
    var joinMessage by remember { mutableStateOf("") }
    var createTitle by remember { mutableStateOf("") }
    var createPublic by remember { mutableStateOf(true) }
    var createMax by remember { mutableStateOf("8") }

    // 加入/创建后的等待提示：JES 对需要审批的房间返回 pending:true 且不会再发手机帧，
    // 所以不能把「还没进房」直接说成「电脑端没有回应」；旧模组则 8 秒后给出提示。
    var joinPending by remember { mutableStateOf(false) }
    var joinTimedOut by remember { mutableStateOf(false) }
    var joinAttempt by remember { mutableStateOf(0L) }

    // 公开房间列表加载提示 + 公开房间加入弹窗（不复用上方手动加入表单里的密码/留言）。
    var roomsWaited by remember { mutableStateOf(false) }
    var roomsAttempt by remember { mutableStateOf(0L) }
    var pwdRoom by remember { mutableStateOf<TogetherPublicRoomDto?>(null) }
    var pwdInput by remember { mutableStateOf("") }
    var pwdMessage by remember { mutableStateOf("") }

    // 搜索状态提升到页面级：切换标签页不丢输入；只保留与自己最后一次搜索词匹配的应答。
    var searchUi by remember { mutableStateOf(SearchUiState()) }
    var acceptedSearch by remember { mutableStateOf<TogetherSearchMessage?>(null) }
    var searchProviders by remember { mutableStateOf<List<OmniProviderDto>>(emptyList()) }

    val requestRooms: () -> Unit = {
        if (canAct) {
            roomsWaited = false
            roomsAttempt += 1
            vm.requestTogetherRooms()
        }
    }

    val startSearch: (String, String?) -> Unit = { rawText, providerId ->
        val text = rawText.trim()
        if (text.isNotEmpty() && canAct) {
            searchUi = searchUi.copy(
                providerId = providerId,
                query = text,
                lastQuery = text,
                searching = true,
                timedOut = false,
                attempt = searchUi.attempt + 1,
            )
            acceptedSearch = null
            vm.searchTogether(text, providerId)
        }
    }

    val onProviderClick: (String) -> Unit = { id ->
        val next = if (searchUi.providerId == id) null else id
        searchUi = searchUi.copy(providerId = next)
        if (searchUi.lastQuery.isNotEmpty()) startSearch(searchUi.lastQuery, next)
    }

    val submitJoin: () -> Unit = {
        val code = joinCode.trim()
        if (canAct && code.isNotEmpty()) {
            joinPending = true
            joinTimedOut = false
            joinAttempt += 1
            vm.joinTogetherRoom(code, joinPassword.ifBlank { null }, joinMessage.ifBlank { null })
        }
    }

    val submitCreate: () -> Unit = {
        val title = createTitle.trim()
        if (canAct && title.isNotEmpty()) {
            joinPending = true
            joinTimedOut = false
            joinAttempt += 1
            vm.createTogetherRoom(title, createPublic, createMax.toIntOrNull())
        }
    }

    val onPublicRoomJoin: (TogetherPublicRoomDto) -> Unit = { publicRoom ->
        if (canAct && publicRoom.code.isNotBlank()) {
            if (publicRoom.hasPassword || publicRoom.requireApproval) {
                pwdRoom = publicRoom
                pwdInput = ""
                pwdMessage = ""
            } else {
                joinPending = true
                joinTimedOut = false
                joinAttempt += 1
                vm.joinTogetherRoom(publicRoom.code, null, null)
            }
        }
    }

    // 未加入房间时清掉旧标签页；连上电脑（或重新连上）时刷新公开房间列表。
    LaunchedEffect(active, canAct) {
        if (!active) {
            tab = 0
            if (canAct) requestRooms()
        }
    }
    // 进程被后台服务拉起时电脑端可能已经在房间里，而 together.room 只在（重）连接与变化时推送：
    // 打开页面还没收到任何房间帧就重建一次 WS，让电脑端补发初始快照（旧模组只是多一次重连）。
    LaunchedEffect(Unit) {
        if (vm.togetherRoom.value == null && vm.ui.value.connection is ConnectionState.Connected) {
            vm.refreshConnection()
        }
    }
    // 进房 / 换房 / 离房：清掉本页的搜索状态、加入提示与密码弹窗。
    LaunchedEffect(active, roomId) {
        if (active) {
            joinPassword = ""
            joinMessage = ""
        }
        joinPending = false
        joinTimedOut = false
        joinAttempt = 0L
        pwdRoom = null
        pwdInput = ""
        pwdMessage = ""
        searchUi = SearchUiState()
        acceptedSearch = null
        searchProviders = emptyList()
    }
    // 加入 / 创建后的等待提示：每次尝试有自己的 attempt，第二次加入不会被第一次的计时提前判超时。
    LaunchedEffect(joinAttempt, active, canAct) {
        if (joinAttempt == 0L || active || !canAct) return@LaunchedEffect
        val attempt = joinAttempt
        delay(8_000)
        if (joinAttempt == attempt && joinPending && !active) {
            joinPending = false
            joinTimedOut = true
        }
    }
    // 公开房间列表 6 秒没回应：提示旧模组不支持（再次请求会重置计时）。
    LaunchedEffect(roomsAttempt, active, canAct) {
        if (roomsAttempt == 0L || active || !canAct) return@LaunchedEffect
        val attempt = roomsAttempt
        delay(6_000)
        if (roomsAttempt == attempt && vm.togetherPublicRooms.value == null && !active) {
            roomsWaited = true
        }
    }
    // 搜索超时：只有仍在等这次搜索时才置超时，成功后 10 秒不会再被标成超时。
    LaunchedEffect(searchUi.attempt) {
        val attempt = searchUi.attempt
        if (attempt == 0L) return@LaunchedEffect
        delay(10_000)
        if (searchUi.attempt == attempt && searchUi.searching) {
            searchUi = searchUi.copy(searching = false, timedOut = true)
        }
    }
    // 只认与本地最后一次搜索词一致的应答（避免另一台手机或过期搜索覆盖当前结果）。
    LaunchedEffect(search) {
        val response = search ?: return@LaunchedEffect
        val lastQuery = searchUi.lastQuery
        if (lastQuery.isNotEmpty() && response.query == lastQuery) {
            acceptedSearch = response
            if (response.providers.isNotEmpty()) searchProviders = response.providers
            if (searchUi.searching) searchUi = searchUi.copy(searching = false, timedOut = false)
        }
    }
    // 错误帧到达：结束等待/搜索状态（错误本身由提示条显示）。
    LaunchedEffect(error) {
        if (error != null) {
            joinPending = false
            joinTimedOut = false
            if (searchUi.searching) searchUi = searchUi.copy(searching = false)
        }
    }
    // 切到「歌词」页时如果当前歌曲还没歌词，补拉一次（已有则不会重复请求）。
    LaunchedEffect(active, tab, canAct) {
        if (active && tab == 5 && canAct) vm.openTogetherLyrics()
    }

    val subtitle = if (active && room != null) {
        val count = maxOf(state?.members?.size ?: 0, room.memberCount)
        "房间 ${room.code} · $count/${room.maxMembers} 人"
    } else {
        "通过电脑端加入或创建一起听房间"
    }
    val connectionHint = connectionHintText(connection)

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF0B1220), Color(0xFF0E1526))),
        ),
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text("一起听", color = Color.White, style = MaterialTheme.typography.titleLarge)
                    Text(subtitle, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodySmall)
                }
                if (active) {
                    TextButton(onClick = { showLeaveConfirm = true }) {
                        Text("离开房间", color = Color(0xFFFF8A80))
                    }
                } else {
                    IconButton(onClick = requestRooms, enabled = canAct) {
                        Icon(
                            Icons.Filled.Refresh,
                            "刷新公开房间",
                            tint = Color.White.copy(alpha = if (canAct) 0.8f else 0.3f),
                        )
                    }
                }
            }

            val currentError = error
            if (currentError != null) {
                ErrorBanner(currentError, onDismiss = { vm.clearTogetherError() })
            }
            if (connectionHint != null) {
                NoticeBanner(connectionHint)
            }

            if (active && room != null && state != null) {
                TogetherTabs(selected = tab, onSelect = { tab = it })
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    ActiveContent(
                        vm = vm,
                        room = room,
                        roomState = state,
                        data = data,
                        lyrics = lyrics,
                        search = acceptedSearch,
                        providers = searchProviders,
                        tab = tab,
                        livePosition = livePosition,
                        canAct = canAct,
                        searchUi = searchUi,
                        onSearchQueryChange = { value -> searchUi = searchUi.copy(query = value) },
                        onProviderClick = onProviderClick,
                        onSearchClick = { startSearch(searchUi.query, searchUi.providerId) },
                    )
                }
            } else {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    InactiveContent(
                        roomState = state,
                        publicRooms = publicRooms,
                        canAct = canAct,
                        joinPending = joinPending,
                        joinTimedOut = joinTimedOut,
                        roomsWaited = roomsWaited,
                        joinCode = joinCode,
                        onJoinCodeChange = { joinCode = it },
                        joinPassword = joinPassword,
                        onJoinPasswordChange = { joinPassword = it },
                        joinMessage = joinMessage,
                        onJoinMessageChange = { joinMessage = it },
                        createTitle = createTitle,
                        onCreateTitleChange = { createTitle = it },
                        createPublic = createPublic,
                        onCreatePublicChange = { createPublic = it },
                        createMax = createMax,
                        onCreateMaxChange = { createMax = it },
                        onJoin = submitJoin,
                        onCreate = submitCreate,
                        onRequestRooms = requestRooms,
                        onPublicRoomJoin = onPublicRoomJoin,
                    )
                }
            }
        }
    }

    if (showLeaveConfirm) {
        val roomTitle = room?.title?.takeIf { it.isNotBlank() } ?: "当前房间"
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            title = { Text("离开房间") },
            text = {
                Text(
                    "确定要离开「$roomTitle」吗？如果你是房主，房主会转给其他成员（没有其他成员时房间关闭）。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showLeaveConfirm = false
                    vm.leaveTogetherRoom()
                }) { Text("离开", color = Color(0xFFFF8A80)) }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) { Text("取消") }
            },
        )
    }

    pwdRoom?.let { target ->
        val needsPassword = target.hasPassword
        val needsApproval = target.requireApproval
        AlertDialog(
            onDismissRequest = {
                pwdRoom = null
                pwdInput = ""
                pwdMessage = ""
            },
            title = {
                Text(
                    when {
                        needsPassword && needsApproval -> "输入密码并申请加入"
                        needsPassword -> "输入房间密码"
                        else -> "申请加入房间"
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "加入「${target.title.ifBlank { "未命名房间" }}」（房间号 ${target.code}）",
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (needsPassword) {
                        OutlinedTextField(
                            value = pwdInput,
                            onValueChange = { pwdInput = it.take(64) },
                            label = { Text("房间密码") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors(),
                        )
                    }
                    if (needsApproval) {
                        OutlinedTextField(
                            value = pwdMessage,
                            onValueChange = { pwdMessage = it.take(120) },
                            label = { Text("给房主的话（可选）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val password = if (needsPassword) pwdInput.ifBlank { null } else null
                        val message = if (needsApproval) pwdMessage.ifBlank { null } else null
                        pwdRoom = null
                        pwdInput = ""
                        pwdMessage = ""
                        if (canAct) {
                            joinPending = true
                            joinTimedOut = false
                            joinAttempt += 1
                            vm.joinTogetherRoom(target.code, password, message)
                        }
                    },
                    enabled = canAct && target.code.isNotBlank(),
                ) { Text(if (needsApproval) "申请加入" else "加入") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pwdRoom = null
                    pwdInput = ""
                    pwdMessage = ""
                }) { Text("取消") }
            },
        )
    }
}

private val TOGETHER_TABS = listOf("房间", "队列", "搜索", "聊天", "收藏", "歌词")

@Composable
private fun TogetherTabs(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TOGETHER_TABS.forEachIndexed { index, label ->
            FilterChip(
                selected = selected == index,
                onClick = { onSelect(index) },
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun ActiveContent(
    vm: RemoteViewModel,
    room: TogetherRoomDto,
    roomState: TogetherRoomState,
    data: TogetherDataState,
    lyrics: TogetherLyricsState?,
    search: TogetherSearchMessage?,
    providers: List<OmniProviderDto>,
    tab: Int,
    livePosition: Double,
    canAct: Boolean,
    searchUi: SearchUiState,
    onSearchQueryChange: (String) -> Unit,
    onProviderClick: (String) -> Unit,
    onSearchClick: () -> Unit,
) {
    when (tab) {
        0 -> RoomTab(vm, room, roomState, data, livePosition, canAct)
        1 -> QueueTab(vm, data, canAct, roomState.canEditQueue, roomState.canControl)
        2 -> SearchTab(
            vm = vm,
            search = search,
            providers = providers,
            canEditQueue = roomState.canEditQueue,
            canAct = canAct,
            searchUi = searchUi,
            onQueryChange = onSearchQueryChange,
            onProviderClick = onProviderClick,
            onSearch = onSearchClick,
        )
        3 -> ChatTab(vm, data.messages, canAct)
        4 -> FavoritesTab(vm, data.favorites, roomState.playback?.song, canAct)
        5 -> LyricsTab(
            vm = vm,
            lyrics = lyrics,
            playback = roomState.playback,
            position = livePosition,
            canControl = canAct && roomState.canControl,
            canAct = canAct,
        )
        else -> RoomTab(vm, room, roomState, data, livePosition, canAct)
    }
}

@Composable
private fun NoticeBanner(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .background(Color(0x33FFD180), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Color(0xFFFFE0B2), style = MaterialTheme.typography.bodySmall)
    }
}

private fun connectionHintText(connection: ConnectionState): String? = when (connection) {
    is ConnectionState.Connected -> null
    is ConnectionState.Connecting -> "正在连接电脑…"
    is ConnectionState.Error -> "连接电脑失败：${connection.message}。先在设置页检查配对。"
    ConnectionState.Disconnected -> "当前没有连上电脑：操作已暂停，请先在设置页连接电脑。"
}

@Composable
private fun ErrorBanner(text: String, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .background(Color(0x33FF8A80), RoundedCornerShape(10.dp))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            color = Color(0xFFFFB4AB),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) { Text("知道了") }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        content()
    }
}

@Composable
private fun Badge(text: String, accent: Boolean = false, tint: Color = LocalAccent.current) {
    val base = if (accent) tint else Color.White
    Text(
        text,
        color = if (accent) tint else Color.White.copy(alpha = 0.75f),
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .background(base.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    cursorColor = LocalAccent.current,
    focusedBorderColor = LocalAccent.current.copy(alpha = 0.5f),
    unfocusedBorderColor = Color.White.copy(alpha = 0.15f),
)

@Composable
private fun HintBox(text: String, modifier: Modifier = Modifier.fillMaxSize()) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Text(text, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodyMedium)
    }
}

// ------------------------------------------------------------------ 未加入房间

@Composable
private fun InactiveContent(
    roomState: TogetherRoomState?,
    publicRooms: List<TogetherPublicRoomDto>?,
    canAct: Boolean,
    joinPending: Boolean,
    joinTimedOut: Boolean,
    roomsWaited: Boolean,
    joinCode: String,
    onJoinCodeChange: (String) -> Unit,
    joinPassword: String,
    onJoinPasswordChange: (String) -> Unit,
    joinMessage: String,
    onJoinMessageChange: (String) -> Unit,
    createTitle: String,
    onCreateTitleChange: (String) -> Unit,
    createPublic: Boolean,
    onCreatePublicChange: (Boolean) -> Unit,
    createMax: String,
    onCreateMaxChange: (String) -> Unit,
    onJoin: () -> Unit,
    onCreate: () -> Unit,
    onRequestRooms: () -> Unit,
    onPublicRoomJoin: (TogetherPublicRoomDto) -> Unit,
) {
    val fieldShape = RoundedCornerShape(12.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "status") {
            SectionCard("一起听") {
                Text(
                    "通过配对的电脑加入或创建一起听房间；加入后可以在手机上控制播放、点歌、聊天和收藏。需要电脑端 JES 1.9.0+。",
                    color = Color.White.copy(alpha = 0.65f),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (joinPending) {
                    Text(
                        "已发送请求，等待房主审批（无需审批的房间会自动进入）…",
                        color = LocalAccent.current,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else if (joinTimedOut) {
                    Text(
                        "还没有进入房间：如果房间需要审批，申请已提交，等待房主同意即可；如果无需审批，请确认电脑端已开启一起听（模组 1.9.0+）。",
                        color = Color(0xFFFFD180),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (roomState != null && !roomState.active && !joinPending && !joinTimedOut) {
                    Text("电脑端当前没有在一起听房间里。", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item(key = "join") {
            SectionCard("输入房间号加入") {
                OutlinedTextField(
                    value = joinCode,
                    onValueChange = { value -> onJoinCodeChange(value.filter { it.isDigit() }.take(6)) },
                    label = { Text("6 位房间号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    shape = fieldShape,
                    colors = fieldColors(),
                )
                OutlinedTextField(
                    value = joinPassword,
                    onValueChange = { value -> onJoinPasswordChange(value.take(64)) },
                    label = { Text("密码（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = fieldShape,
                    colors = fieldColors(),
                )
                OutlinedTextField(
                    value = joinMessage,
                    onValueChange = { value -> onJoinMessageChange(value.take(120)) },
                    label = { Text("留言（可选，需审核的房间）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = fieldShape,
                    colors = fieldColors(),
                )
                Button(
                    onClick = onJoin,
                    enabled = canAct && joinCode.length == 6,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("加入房间") }
            }
        }
        item(key = "create") {
            SectionCard("创建房间") {
                OutlinedTextField(
                    value = createTitle,
                    onValueChange = { value -> onCreateTitleChange(value.take(60)) },
                    label = { Text("房间标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = fieldShape,
                    colors = fieldColors(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("公开房间", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "出现在公开房间列表里，别人可以按房间号加入",
                            color = Color.White.copy(alpha = 0.55f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = createPublic, onCheckedChange = onCreatePublicChange)
                }
                OutlinedTextField(
                    value = createMax,
                    onValueChange = { value -> onCreateMaxChange(value.filter { it.isDigit() }.take(2)) },
                    label = { Text("人数上限（2–50，默认 8）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    shape = fieldShape,
                    colors = fieldColors(),
                )
                Button(
                    onClick = onCreate,
                    enabled = canAct && createTitle.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("创建房间") }
            }
        }
        item(key = "public-header") {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "公开房间",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRequestRooms, enabled = canAct) { Text("刷新") }
            }
        }
        when {
            publicRooms == null -> item(key = "public-wait") {
                Text(
                    when {
                        !canAct -> "连上电脑后会自动获取公开房间列表"
                        roomsWaited -> "电脑端没有回应公开房间列表（需要模组 1.9.0+ 并开启一起听）"
                        else -> "正在获取公开房间…"
                    },
                    color = Color.White.copy(alpha = if (roomsWaited && canAct) 0.55f else 0.65f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            publicRooms.isEmpty() -> item(key = "public-empty") {
                Text(
                    "暂时没有公开房间，可以用房间号加入或自己创建一间",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            else -> itemsIndexed(
                publicRooms,
                key = { index, room -> "public-${room.id.ifBlank { room.code }}-$index" },
            ) { _, room ->
                PublicRoomRow(
                    room = room,
                    canJoin = canAct,
                    onJoin = { onPublicRoomJoin(room) },
                )
            }
        }
    }
}

@Composable
private fun PublicRoomRow(room: TogetherPublicRoomDto, canJoin: Boolean, onJoin: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                room.title.ifBlank { "未命名房间" },
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val tags = listOfNotNull(
                serverHostLabel(room),
                "${room.memberCount}/${room.maxMembers} 人",
                if (room.hasPassword) "有密码" else null,
                if (room.friendsOnly) "仅好友" else null,
                if (room.requireApproval) "需审批" else null,
            )
            Text(
                tags.joinToString(" · "),
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val songTitle = room.song?.title.orEmpty()
            if (songTitle.isNotBlank()) {
                Text(
                    "正在播放：$songTitle",
                    color = Color.White.copy(alpha = 0.45f),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "房间号 ${room.code}",
                color = Color.White.copy(alpha = 0.45f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        TextButton(onClick = onJoin, enabled = canJoin && room.code.isNotBlank()) {
            Text(if (room.requireApproval) "申请" else "加入")
        }
    }
}

// ------------------------------------------------------------------ 房间标签页

@Composable
private fun RoomTab(
    vm: RemoteViewModel,
    room: TogetherRoomDto,
    roomState: TogetherRoomState,
    data: TogetherDataState,
    livePosition: Double,
    canAct: Boolean,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "room-header") { RoomHeaderCard(room, roomState) }
        item(key = "now-playing") { NowPlayingCard(vm, roomState, data, livePosition, canAct) }
        item(key = "members") { MembersCard(roomState.members) }
    }
}

@Composable
private fun RoomHeaderCard(room: TogetherRoomDto, roomState: TogetherRoomState) {
    val accent = parseHexColor(room.themeColor)?.let { Color(it) } ?: LocalAccent.current
    val members = roomState.members
    val hostName = members.firstOrNull { it.isHost }
        ?.let { it.nickname.ifBlank { it.username } }
        ?.takeIf { it.isNotBlank() }
        ?: room.hostId.takeIf { it.isNotBlank() }
        ?: "—"
    Column(
        Modifier.fillMaxWidth()
            .background(accent.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                room.title.ifBlank { "一起听房间" },
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Badge(if (room.isPublic) "公开" else "私密", accent = true, tint = accent)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge("房间号 ${room.code}")
            Badge("${maxOf(members.size, room.memberCount)}/${room.maxMembers} 人")
            if (room.hasPassword) Badge("有密码")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge(if (roomState.isHost) "房主" else "成员", accent = roomState.isHost, tint = accent)
            Badge(if (roomState.canControl) "可控制播放" else "仅查看播放", accent = roomState.canControl, tint = accent)
            Badge(if (roomState.canEditQueue) "可编辑队列" else "队列只读", accent = roomState.canEditQueue, tint = accent)
        }
        Text("房主：$hostName", color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.bodySmall)
        if (room.description.isNotBlank()) {
            Text(room.description, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
        }
        if (room.announcement.isNotBlank()) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Text("公告", color = accent, style = MaterialTheme.typography.labelSmall)
                Text(room.announcement, color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun NowPlayingCard(
    vm: RemoteViewModel,
    roomState: TogetherRoomState,
    data: TogetherDataState,
    livePosition: Double,
    canAct: Boolean,
) {
    val playback = roomState.playback
    val song = playback?.song
    val canControl = canAct && roomState.canControl
    val canFavorite = canAct
    val accent = LocalAccent.current
    SectionCard("正在播放") {
        if (playback == null || song == null) {
            Text(
                "房间里还没有播放歌曲",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            val duration = playback.duration.takeIf { it > 0 } ?: (song.durationMs?.div(1000.0) ?: 0.0)
            val safeDuration = duration.coerceAtLeast(0.0)
            val favorited = data.favorites.any { it.songKey == song.songKey || it.song.songKey == song.songKey }
            Text(
                song.title.ifBlank { "未知曲目" },
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" — ")
            if (sub.isNotBlank()) {
                Text(
                    sub,
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                when (playback.state) {
                    "playing" -> "正在播放"
                    "paused" -> "已暂停"
                    else -> "已停止"
                },
                color = if (playback.state == "playing") accent else Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.labelSmall,
            )

            // 进度：本地按收帧时间插值，拖动时先跟随手指、松手再发 seek。
            var dragFraction by remember(playback.seq, song.songKey, playback.state) { mutableStateOf<Float?>(null) }
            val progress = if (safeDuration > 0.0) (livePosition / safeDuration).coerceIn(0.0, 1.0).toFloat() else 0f
            Slider(
                value = dragFraction ?: progress,
                onValueChange = { value -> if (canControl && safeDuration > 0.0) dragFraction = value },
                onValueChangeFinished = {
                    if (canControl && safeDuration > 0.0) {
                        dragFraction?.let { fraction ->
                            vm.playTogetherControl("seek", position = fraction.toDouble() * safeDuration)
                        }
                        dragFraction = null
                    }
                },
                enabled = canControl && safeDuration > 0.0,
                colors = SliderDefaults.colors(
                    thumbColor = accent,
                    activeTrackColor = accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
            )
            val shownPosition = dragFraction?.let { it.toDouble() * safeDuration } ?: livePosition
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmtTime(shownPosition), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                Text(fmtTime(safeDuration), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { vm.playTogetherControl("previous") }, enabled = canControl) {
                    Icon(
                        Icons.Filled.SkipPrevious,
                        "上一首",
                        tint = if (canControl) Color.White else Color.White.copy(alpha = 0.3f),
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(
                    onClick = { vm.playTogetherControl(if (playback.state == "playing") "pause" else "play") },
                    enabled = canControl,
                ) {
                    Icon(
                        if (playback.state == "playing") Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        "播放/暂停",
                        tint = if (canControl) Color.White else Color.White.copy(alpha = 0.3f),
                        modifier = Modifier.size(34.dp),
                    )
                }
                IconButton(onClick = { vm.playTogetherControl("next") }, enabled = canControl) {
                    Icon(
                        Icons.Filled.SkipNext,
                        "下一首",
                        tint = if (canControl) Color.White else Color.White.copy(alpha = 0.3f),
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.toggleTogetherFavorite(song) }, enabled = canFavorite) {
                    Icon(
                        if (favorited) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (favorited) "取消收藏" else "收藏",
                        tint = when {
                            !canFavorite -> Color.White.copy(alpha = 0.3f)
                            favorited -> accent
                            else -> Color.White.copy(alpha = 0.8f)
                        },
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { vm.playTogetherControl("loop", mode = nextLoopMode(playback.loopMode)) },
                    enabled = canControl,
                ) {
                    Text(
                        "循环：${loopModeLabel(playback.loopMode)}",
                        color = if (canControl) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.35f),
                    )
                }
                TextButton(onClick = { vm.playTogetherControl("shuffle") }, enabled = canControl) {
                    Text(
                        "随机播放",
                        color = if (canControl) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.35f),
                    )
                }
            }
            if (!roomState.canControl) {
                Text(
                    "当前没有播放控制权限：需要是房主或房主开启「成员可控制播放」",
                    color = Color.White.copy(alpha = 0.45f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun MembersCard(members: List<TogetherMemberDto>) {
    SectionCard("成员（${members.size}）") {
        if (members.isEmpty()) {
            Text(
                "暂无成员信息",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            members.forEach { member ->
                val name = member.nickname.ifBlank { member.username.ifBlank { "未知成员" } }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                name,
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (member.isHost) {
                                Spacer(Modifier.width(6.dp))
                                Badge("房主", accent = true)
                            }
                            if (member.muted) {
                                Spacer(Modifier.width(6.dp))
                                Badge("已禁言", accent = true, tint = Color(0xFFFF8A80))
                            }
                        }
                        if (member.username.isNotBlank() && member.username != name) {
                            Text(
                                member.username,
                                color = Color.White.copy(alpha = 0.45f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Text(
                        if (member.online) "在线" else "离线",
                        color = if (member.online) LocalAccent.current else Color.White.copy(alpha = 0.4f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueTab(
    vm: RemoteViewModel,
    data: TogetherDataState,
    canAct: Boolean,
    canEditQueue: Boolean,
    canPlay: Boolean,
) {
    val canEdit = canAct && canEditQueue
    val canPlayNow = canAct && canPlay
    val queue = data.queue
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "房间队列（${queue.size}）",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                when {
                    !canAct -> "未连接"
                    canEditQueue -> "可编辑"
                    else -> "只读"
                },
                color = if (canEdit) LocalAccent.current else Color.White.copy(alpha = 0.5f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (queue.isEmpty()) {
            HintBox("队列是空的，去「搜索」里找歌加入", Modifier.fillMaxWidth().weight(1f))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(queue, key = { index, item -> queueItemKey(item, index) }) { index, item ->
                    QueueItemRow(
                        item = item,
                        index = index,
                        total = queue.size,
                        canEdit = canEdit,
                        canPlay = canPlayNow,
                        onPlay = { vm.playTogetherQueueItem(item.id) },
                        onRemove = { vm.removeTogetherQueueItem(item.id) },
                        onMoveUp = { vm.moveTogetherQueueItem(item.id, index - 1) },
                        onMoveDown = { vm.moveTogetherQueueItem(item.id, index + 1) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueItemRow(
    item: TogetherQueueItemDto,
    index: Int,
    total: Int,
    canEdit: Boolean,
    canPlay: Boolean,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val song = item.song
    val hasId = item.id.isNotBlank()
    Row(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                song.title.ifBlank { "未知曲目" },
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val by = item.addedBy?.nickname?.takeIf { it.isNotBlank() }
            val meta = listOfNotNull(
                song.artist.takeIf { it.isNotBlank() },
                by?.let { "由 $it 添加" },
            ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onPlay,
            enabled = canPlay && hasId,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                Icons.Filled.PlayArrow,
                "播放",
                tint = if (canPlay && hasId) Color.White else Color.White.copy(alpha = 0.3f),
                modifier = Modifier.size(22.dp),
            )
        }
        if (canEdit) {
            IconButton(
                onClick = onMoveUp,
                enabled = index > 0 && hasId,
                modifier = Modifier.size(32.dp),
            ) {
                Text(
                    "↑",
                    color = if (index > 0 && hasId) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.25f),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(
                onClick = onMoveDown,
                enabled = index < total - 1 && hasId,
                modifier = Modifier.size(32.dp),
            ) {
                Text(
                    "↓",
                    color = if (index < total - 1 && hasId) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.25f),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(
                onClick = onRemove,
                enabled = hasId,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    Icons.Filled.Delete,
                    "移除",
                    tint = if (hasId) Color(0xFFFF8A80).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.25f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchTab(
    vm: RemoteViewModel,
    search: TogetherSearchMessage?,
    providers: List<OmniProviderDto>,
    canEditQueue: Boolean,
    canAct: Boolean,
    searchUi: SearchUiState,
    onQueryChange: (String) -> Unit,
    onProviderClick: (String) -> Unit,
    onSearch: () -> Unit,
) {
    // 没有手动选过音源时，高亮电脑端当前选中的那个（providers 里 selected=true）。
    val selectedProviderId = searchUi.providerId ?: providers.firstOrNull { it.selected }?.id
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        OutlinedTextField(
            value = searchUi.query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("歌名 / 歌手", color = Color.White.copy(alpha = 0.4f)) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            trailingIcon = {
                TextButton(
                    onClick = onSearch,
                    enabled = canAct && !searchUi.searching && searchUi.query.isNotBlank(),
                ) { Text(if (searchUi.searching) "搜索中…" else "搜索") }
            },
            colors = fieldColors(),
        )
        if (providers.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                providers.forEach { provider ->
                    FilterChip(
                        selected = selectedProviderId == provider.id,
                        onClick = { onProviderClick(provider.id) },
                        enabled = canAct,
                        label = {
                            Text(
                                provider.label.ifBlank { provider.id },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
        if (!canEditQueue) {
            Text(
                "当前没有修改房间队列的权限（房主或开启「成员可点歌」后才能加歌）",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                searchUi.searching -> HintBox("正在搜索…")
                searchUi.timedOut -> HintBox("电脑端没有回应搜索，请重试")
                search == null -> HintBox("输入歌名 / 歌手搜索房间歌曲")
                search.error.isNotEmpty() -> HintBox(searchErrorText(search.error))
                search.results.isEmpty() -> HintBox("没有找到相关歌曲")
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(
                        search.results,
                        key = { index, song -> "${search.searchId}-${song.index}-$index" },
                    ) { _, song ->
                        SearchResultRow(
                            song = song,
                            canAdd = canAct && canEditQueue && search.searchId.isNotBlank(),
                            onEnqueue = { vm.addTogetherSearchResult(search.searchId, song.index, "end") },
                            onPlayNext = { vm.addTogetherSearchResult(search.searchId, song.index, "next") },
                        )
                    }
                }
            }
        }
    }
}

private fun searchErrorText(code: String): String = when (code) {
    "omni-unavailable" -> "电脑端不支持一起听搜索（需要模组 1.9.0+ / Folia 1.7+）"
    "disabled" -> "电脑端没有开启一起听"
    "queue-not-allowed" -> "没有点歌权限"
    "invalid-song" -> "这首歌不能加入队列"
    "rate-limited" -> "搜索太频繁，请稍后再试"
    else -> "搜索失败：$code"
}

@Composable
private fun SearchResultRow(
    song: OmniSongDto,
    canAdd: Boolean,
    onEnqueue: () -> Unit,
    onPlayNext: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                song.title.ifBlank { "未知曲目" },
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" — ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TextButton(onClick = onPlayNext, enabled = canAdd) { Text("下一首") }
        TextButton(onClick = onEnqueue, enabled = canAdd) { Text("加队列") }
    }
}

@Composable
private fun ChatTab(vm: RemoteViewModel, messages: List<TogetherChatMessageDto>, canAct: Boolean) {
    var text by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, messages.lastOrNull()?.id, messages.lastOrNull()?.createdAt) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (messages.isEmpty()) {
            HintBox("还没有消息", Modifier.fillMaxWidth().weight(1f))
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(messages, key = { index, message -> messageKey(message, index) }) { _, message ->
                    ChatRow(message)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { value -> text = value.take(500) },
                modifier = Modifier.weight(1f),
                placeholder = { Text("说点什么…", color = Color.White.copy(alpha = 0.4f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors(),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    if (canAct) {
                        vm.sendTogetherChat(text)
                        text = ""
                    }
                },
                enabled = canAct && text.isNotBlank(),
            ) { Text("发送") }
        }
    }
}

@Composable
private fun ChatRow(message: TogetherChatMessageDto) {
    val system = message.kind == "system"
    val label = if (system) "系统" else message.nickname.ifBlank { "成员" }
    Column(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = if (system) 0.03f else 0.06f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            color = if (system) Color.White.copy(alpha = 0.45f) else LocalAccent.current,
            style = MaterialTheme.typography.labelSmall,
        )
        Text(
            message.text,
            color = if (system) Color.White.copy(alpha = 0.6f) else Color.White,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun FavoritesTab(
    vm: RemoteViewModel,
    favorites: List<TogetherFavoriteDto>,
    currentSong: TogetherSongDto?,
    canAct: Boolean,
) {
    Column(Modifier.fillMaxSize()) {
        val song = currentSong
        if (song != null && song.songKey.isNotBlank()) {
            val favorited = favorites.any { it.songKey == song.songKey || it.song.songKey == song.songKey }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                    .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("当前播放", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.labelSmall)
                    Text(
                        song.title.ifBlank { "未知曲目" },
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (song.artist.isNotBlank()) {
                        Text(
                            song.artist,
                            color = Color.White.copy(alpha = 0.55f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = { vm.toggleTogetherFavorite(song) }, enabled = canAct) {
                    Icon(
                        if (favorited) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (favorited) "取消收藏" else "收藏",
                        tint = when {
                            !canAct -> Color.White.copy(alpha = 0.3f)
                            favorited -> LocalAccent.current
                            else -> Color.White.copy(alpha = 0.8f)
                        },
                    )
                }
            }
        }
        if (favorites.isEmpty()) {
            HintBox("还没有收藏歌曲", Modifier.fillMaxWidth().weight(1f))
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    favorites,
                    key = { index, favorite -> "fav-${favorite.songKey}-${favorite.song.songKey}-$index" },
                ) { _, favorite ->
                    FavoriteRow(
                        favorite = favorite,
                        canRemove = canAct,
                        onRemove = {
                            val key = favorite.songKey.ifBlank { favorite.song.songKey }
                            if (key.isNotBlank()) vm.unfavoriteTogether(key)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteRow(favorite: TogetherFavoriteDto, canRemove: Boolean, onRemove: () -> Unit) {
    val song = favorite.song
    Row(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                song.title.ifBlank { "未知曲目" },
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val by = favorite.addedBy?.nickname?.takeIf { it.isNotBlank() }
            val meta = listOfNotNull(
                song.artist.takeIf { it.isNotBlank() },
                by?.let { "由 $it 收藏" },
            ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TextButton(onClick = onRemove, enabled = canRemove) {
            Text(
                "取消收藏",
                color = if (canRemove) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.3f),
            )
        }
    }
}

@Composable
private fun LyricsTab(
    vm: RemoteViewModel,
    lyrics: TogetherLyricsState?,
    playback: TogetherPlaybackDto?,
    position: Double,
    canControl: Boolean,
    canAct: Boolean,
) {
    val song = playback?.song
    val songKey = song?.songKey.orEmpty()
    val lines = if (lyrics != null && (songKey.isBlank() || lyrics.songKey == songKey)) lyrics.lines else emptyList()
    val currentIndex = currentLyricIndex(lines, position)
    val listState = rememberLazyListState()
    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0 && lines.isNotEmpty()) {
            runCatching { listState.animateScrollToItem((currentIndex - 2).coerceAtLeast(0)) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (song == null) "当前没有播放歌曲" else "歌词 · ${song.title.ifBlank { "未知曲目" }}",
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.requestTogetherLyrics() }, enabled = canAct && songKey.isNotBlank()) {
                Text("获取歌词")
            }
        }
        when {
            song == null -> HintBox("房间当前没有播放歌曲", Modifier.fillMaxWidth().weight(1f))
            lines.isEmpty() -> HintBox("暂无歌词，可点「获取歌词」重试", Modifier.fillMaxWidth().weight(1f))
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(lines, key = { index, line -> "lyric-$index-${line.startTime}" }) { index, line ->
                    LyricLineItem(
                        line = line,
                        active = index == currentIndex,
                        onClick = {
                            if (canControl) vm.playTogetherControl("seek", position = line.startTime)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricLineItem(line: LineDto, active: Boolean, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Column(
        Modifier.fillMaxWidth()
            .background(
                if (active) accent.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.04f),
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            line.fullText.ifBlank { line.words.joinToString("") { it.text } },
            color = if (active) accent else Color.White.copy(alpha = 0.85f),
            fontSize = if (active) 17.sp else 14.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
        val translation = line.translation.trim()
        if (translation.isNotEmpty()) {
            Text(
                translation,
                color = if (active) accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.5f),
                fontSize = if (active) 13.sp else 12.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

// ------------------------------------------------------------------ 工具

/**
 * 一起听进度插值：以收到播放帧时的本机时间为基准，按 250ms 推进。
 * 电脑端每秒会推 tick 校正位置；暂停/停止时直接显示锚点位置。
 */
@Composable
private fun rememberLivePosition(playback: TogetherPlaybackDto?, playbackAtMs: Long): Double {
    val playing = playback?.state == "playing"
    val basePosition = playback?.position ?: 0.0
    val duration = playback?.duration ?: 0.0
    var position by remember(playback?.seq, playback?.position, playback?.state, playbackAtMs) {
        mutableStateOf(basePosition)
    }
    LaunchedEffect(playback?.seq, playback?.position, playback?.state, playbackAtMs) {
        val receivedAt = if (playbackAtMs > 0L) playbackAtMs else System.currentTimeMillis()
        fun compute(): Double {
            if (!playing) return basePosition
            val elapsed = ((System.currentTimeMillis() - receivedAt).coerceAtLeast(0L)) / 1000.0
            val next = basePosition + elapsed
            return if (duration > 0.0) next.coerceIn(0.0, duration) else next.coerceAtLeast(0.0)
        }
        position = compute()
        while (isActive && playing) {
            delay(250)
            position = compute()
        }
    }
    return position
}

private fun currentLyricIndex(lines: List<LineDto>, position: Double): Int {
    var index = -1
    for (i in lines.indices) {
        if (position >= lines[i].startTime) index = i else break
    }
    return index
}

private fun fmtTime(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
    val total = seconds.toLong().coerceAtLeast(0L)
    val minutes = total / 60
    val secs = total % 60
    return "$minutes:${secs.toString().padStart(2, '0')}"
}

private fun loopModeLabel(mode: String): String = when (mode) {
    "all" -> "列表"
    "one" -> "单曲"
    else -> "关闭"
}

private fun nextLoopMode(mode: String): String = when (mode) {
    "off" -> "all"
    "all" -> "one"
    else -> "off"
}

private fun serverHostLabel(room: TogetherPublicRoomDto): String {
    val host = room.host
    return host?.nickname?.takeIf { it.isNotBlank() }
        ?: host?.id?.takeIf { it.isNotBlank() }
        ?: room.hostId.takeIf { it.isNotBlank() }
        ?: "未知房主"
}

private fun messageKey(message: TogetherChatMessageDto, index: Int): String =
    if (message.id.isNotBlank()) message.id else "${message.createdAt}-$index-${message.text.hashCode()}"

private fun queueItemKey(item: TogetherQueueItemDto, index: Int): String =
    "${item.id.ifBlank { item.song.songKey }}-$index"
