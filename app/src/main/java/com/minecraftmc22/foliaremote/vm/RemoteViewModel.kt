package com.minecraftmc22.foliaremote.vm

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.minecraftmc22.foliaremote.data.discovery.DiscoveredComputer
import com.minecraftmc22.foliaremote.data.discovery.LanDiscovery
import com.minecraftmc22.foliaremote.data.local.AppSettings
import com.minecraftmc22.foliaremote.data.local.AppStorage
import com.minecraftmc22.foliaremote.data.local.StorageUsage
import com.minecraftmc22.foliaremote.data.local.ServerEntry
import com.minecraftmc22.foliaremote.data.local.SettingsStore
import com.minecraftmc22.foliaremote.data.protocol.CommandMessage
import com.minecraftmc22.foliaremote.data.protocol.ConfigMessage
import com.minecraftmc22.foliaremote.data.protocol.ConfigPatch
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.data.protocol.LyricStylesMessage
import com.minecraftmc22.foliaremote.data.protocol.OmniMessage
import com.minecraftmc22.foliaremote.data.protocol.PhoneLinesDto
import com.minecraftmc22.foliaremote.data.protocol.QueueCoversMessage
import com.minecraftmc22.foliaremote.data.protocol.QueueItemDto
import com.minecraftmc22.foliaremote.data.protocol.QueueMessage
import com.minecraftmc22.foliaremote.data.protocol.ServerEvent
import com.minecraftmc22.foliaremote.data.protocol.SongDto
import com.minecraftmc22.foliaremote.data.protocol.DEFAULT_ACCENT
import com.minecraftmc22.foliaremote.data.protocol.TogetherChatMessageDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherFavoriteDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherLyricsMessage
import com.minecraftmc22.foliaremote.data.protocol.TogetherLyricsMetaDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherMemberDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherPlaybackDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherPlaybackMessage
import com.minecraftmc22.foliaremote.data.protocol.TogetherPublicRoomDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherQueueItemDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherRoomDto
import com.minecraftmc22.foliaremote.data.protocol.TogetherRoomMessage
import com.minecraftmc22.foliaremote.data.protocol.TogetherSearchMessage
import com.minecraftmc22.foliaremote.data.protocol.TogetherSongDto
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.data.update.UpdateChecker
import com.minecraftmc22.foliaremote.data.update.UpdateInfo
import com.minecraftmc22.foliaremote.session.PlaybackEngine
import com.minecraftmc22.foliaremote.session.RemoteMediaSessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

/** 播放页 UI 状态：播放快照来自 PlaybackEngine 单例，「穿透/置顶」这类窗口字段留在本机。 */
data class PlayerUiState(
    val song: SongDto? = null,
    val playing: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    /** 电脑端给的原始封面地址（诊断用）。 */
    val coverUrl: String? = null,
    /** 经电脑端 /api/cover 代理后的地址；手机直接用这个加载，避免跨域与本地图。 */
    val coverProxyUrl: String? = null,
    val lyrics: List<com.minecraftmc22.foliaremote.data.protocol.LineDto> = emptyList(),
    val connection: ConnectionState = ConnectionState.Disconnected,
    val coverBitmap: Bitmap? = null,
    /** 电脑端编排好的手机端三行；null 表示退回歌曲原本的三行。 */
    val phone: PhoneLinesDto? = null,
    /** 手机通知/锁屏是否显示封面（来自电脑端的手机端设置）。 */
    val phoneArtwork: Boolean = true,
    /** 电脑端主窗口现在是不是鼠标穿透（手机上的「穿透」按钮）。 */
    val clickThrough: Boolean = false,
    /** 电脑端主窗口现在是不是置顶（穿透打开后才会出现的「置顶」按钮）。 */
    val alwaysOnTop: Boolean = false,
    /** 电脑端能不能改这两个开关：老模组、浏览器里跑的 Folia、宿主没暴露窗口桥时是 false。 */
    val windowControl: Boolean = false,
    /**
     * 电脑端强调色（ARGB）：「主题颜色跟随电脑端」——模组 1.6.6 起随 kind:theme 下发，
     * 旧模组没推时保持 JES 默认绿。
     */
    val accentColor: Long = DEFAULT_ACCENT,
    /** 当前这首是否被喜欢（模组 1.7.0 起随 state 下发）。 */
    val liked: Boolean = false,
    /** 电脑端支持「喜欢」吗：旧模组不下发 liked 字段，这时不显示红心按钮。 */
    val likeSupported: Boolean = false,
)

/** 设置页/关于页要用的一次性提示（配对失败、被电脑端撤销等）。 */
data class AppNotice(val text: String, val at: Long = System.currentTimeMillis())

/**
 * 一起听房间状态：电脑端推送的房间快照（`together.room`）里与成员、播放、权限有关的部分。
 *
 * `playbackAtMs` 是收到播放帧时的本机时间——房间里的 `serverTime` 是服务器时钟，
 * 与手机时钟可能有偏差，进度插值用本机收帧时间更稳。
 */
data class TogetherRoomState(
    val active: Boolean = false,
    val room: TogetherRoomDto? = null,
    val members: List<TogetherMemberDto> = emptyList(),
    val playback: TogetherPlaybackDto? = null,
    val playbackAtMs: Long = 0L,
    val canControl: Boolean = false,
    val canEditQueue: Boolean = false,
    /** 电脑端账号是不是房主（JES 的 together.room 附带 isHost / role）。 */
    val isHost: Boolean = false,
    val role: String = "",
)

/** 一起听房间的队列 / 收藏 / 聊天 / 歌词元信息（分别由各帧更新）。 */
data class TogetherDataState(
    val queue: List<TogetherQueueItemDto> = emptyList(),
    val favorites: List<TogetherFavoriteDto> = emptyList(),
    val messages: List<TogetherChatMessageDto> = emptyList(),
    val lyricsMeta: TogetherLyricsMetaDto? = null,
)

/** 一起听歌词：按 songKey 把分块拼成完整行。 */
data class TogetherLyricsState(
    val songKey: String = "",
    val lines: List<LineDto> = emptyList(),
)

/**
 * 应用内更新的状态。
 *
 * `info` 只在「确实有比本机新的版本」时才非空——UI 不用自己再比一次版本号，
 * 也不会出现「检查完提示已是最新，但对话框还弹着」这种事。
 */
data class UpdateState(
    val checking: Boolean = false,
    /** 有可用更新时非空。 */
    val info: UpdateInfo? = null,
    /** 上次检查完的时间（0 表示还没查过）。 */
    val checkedAt: Long = 0L,
    /** 手动检查的结果文案（已是最新 / 失败原因）；自动检查时不打扰用户，留空。 */
    val message: String? = null,
    val downloading: Boolean = false,
    /** 下载进度 0..1。 */
    val progress: Float = 0f,
    /** 下载或安装失败的说明。 */
    val error: String? = null,
    /** 是否要弹「发现新版本」对话框。 */
    val showDialog: Boolean = false,
) {
    val currentVersion: String get() = UpdateChecker.currentVersion
}

class RemoteViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = SettingsStore(app)

    private val _ui: StateFlow<PlayerUiState>
    val ui: StateFlow<PlayerUiState> get() = _ui

    /**
     * 只保留连接状态（已去重）：一起听页按它禁用操作，不会跟着播放页 5Hz 的进度更新反复重组。
     */
    val connection: StateFlow<ConnectionState>

    /** 配对过的电脑列表 + 当前用的那台。 */
    private val _app = MutableStateFlow(AppSettings())
    val app: StateFlow<AppSettings> = _app.asStateFlow()

    /** 电脑端当前的 SMTC 配置（手机改之前先读它）。 */
    private val _config = MutableStateFlow<ConfigMessage?>(null)
    val config: StateFlow<ConfigMessage?> = _config.asStateFlow()

    /** 电脑端当前的 SMTC 配置（手机改之前先读它）。 */
    private val _queue = MutableStateFlow<QueueMessage?>(null)
    val queue: StateFlow<QueueMessage?> = _queue.asStateFlow()

    /** 队列左侧封面缩略图：键是队列位置，值是电脑端给的原始封面地址。 */
    private val _queueCovers = MutableStateFlow<Map<String, String>>(emptyMap())
    val queueCovers: StateFlow<Map<String, String>> = _queueCovers.asStateFlow()

    /**
     * 正在等播放列表的下一批（模组 1.8.2+）。
     *
     * 列表滑到底会把加载尾巴反复组合几次，没有这个标记就会在同一位置连发好几个请求；
     * 等太久（电脑端模组太旧、不会回这一帧）就自己复位，让用户下次滑到底还能再试。
     */
    private var queuePagePending = false
    private var queuePageSentAt = 0L

    /** 在线搜索的最近一次结果（「在线搜索」对话框）。 */
    private val _omni = MutableStateFlow<OmniMessage?>(null)
    val omni: StateFlow<OmniMessage?> = _omni.asStateFlow()

    /** 电脑端歌词样式列表 + 当前值（播放页「歌词样式」选择）。 */
    private val _lyricStyles = MutableStateFlow<LyricStylesMessage?>(null)
    val lyricStyles: StateFlow<LyricStylesMessage?> = _lyricStyles.asStateFlow()

    // ------------------------------------------------------------------ 一起听（1.11.0）

    /** 一起听：当前房间 + 成员 + 播放锚点 + 权限；null 表示还没收到过房间帧。 */
    private val _togetherRoom = MutableStateFlow<TogetherRoomState?>(null)
    val togetherRoom: StateFlow<TogetherRoomState?> = _togetherRoom.asStateFlow()

    /** 一起听：房间队列 / 收藏 / 聊天 / 歌词元信息。 */
    private val _togetherData = MutableStateFlow(TogetherDataState())
    val togetherData: StateFlow<TogetherDataState> = _togetherData.asStateFlow()

    /** 一起听：最近一次搜索应答。 */
    private val _togetherSearch = MutableStateFlow<TogetherSearchMessage?>(null)
    val togetherSearch: StateFlow<TogetherSearchMessage?> = _togetherSearch.asStateFlow()

    /** 一起听：当前歌曲的歌词（分块拼好后的完整行）。 */
    private val _togetherLyrics = MutableStateFlow<TogetherLyricsState?>(null)
    val togetherLyrics: StateFlow<TogetherLyricsState?> = _togetherLyrics.asStateFlow()

    /** 一起听：公开房间列表；null 表示还没向电脑端要过。 */
    private val _togetherPublicRooms = MutableStateFlow<List<TogetherPublicRoomDto>?>(null)
    val togetherPublicRooms: StateFlow<List<TogetherPublicRoomDto>?> = _togetherPublicRooms.asStateFlow()

    /** 一起听：电脑端回的错误（已映射成中文提示）；null 表示没有。 */
    private val _togetherError = MutableStateFlow<String?>(null)
    val togetherError: StateFlow<String?> = _togetherError.asStateFlow()

    /** 一起听歌词分块缓存：songKey -> (chunkIndex -> lines)。 */
    private val lyricsChunks = mutableMapOf<String, MutableMap<Int, List<LineDto>>>()
    private val lyricsChunkCounts = mutableMapOf<String, Int>()
    /** 最近一次请求歌词的 songKey，用于分块拼好后判断该不该显示以及切换歌曲时去重。 */
    private var lyricsRequestedKey = ""

    /** 应用内更新（查版本、下载、安装）。 */
    private val _update = MutableStateFlow(UpdateState())
    val update: StateFlow<UpdateState> = _update.asStateFlow()

    private val _notice = MutableStateFlow<AppNotice?>(null)
    val notice: StateFlow<AppNotice?> = _notice.asStateFlow()

    /** 设置 → 存储：最近一次统计的三类可清理占用；null 表示还没统计过。 */
    private val _storage = MutableStateFlow<StorageUsage?>(null)
    val storage: StateFlow<StorageUsage?> = _storage.asStateFlow()

    /** 窗口穿透/置顶：本机 UI 状态，真值以电脑端回推为准。 */
    private data class WindowExtras(
        val windowControl: Boolean = false,
        val clickThrough: Boolean = false,
        val alwaysOnTop: Boolean = false,
    )

    private val _window = MutableStateFlow(WindowExtras())

    /** 更新检查正在进行的协程：避免连点「检查更新」发一堆请求。 */
    private var updateJob: Job? = null
    /** 已经下好的更新包。权限没开时用户会点「重试」，没必要把 38MB 再下一遍。 */
    private var downloadedApk: File? = null

    val isPaired: Boolean get() = _app.value.servers.isNotEmpty()

    init {
        // 连接、后台看门狗、通知刷新都在进程级单例里：Activity 在后台被回收后依然照常收帧换歌。
        PlaybackEngine.ensure(getApplication())
        PlaybackEngine.attach(::onEngineEvent)
        connection = PlaybackEngine.snapshot
            .map { it.connection }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PlaybackEngine.snapshot.value.connection)
        _ui = combine(PlaybackEngine.snapshot, _window) { s, w ->
            PlayerUiState(
                song = s.song,
                playing = s.playing,
                positionSec = s.positionSec,
                durationSec = s.durationSec,
                coverUrl = s.coverUrl,
                coverProxyUrl = s.coverProxyUrl,
                lyrics = s.lyrics,
                connection = s.connection,
                coverBitmap = s.coverBitmap,
                phone = s.phone,
                phoneArtwork = s.phoneArtwork,
                accentColor = s.accentColor,
                liked = s.liked,
                likeSupported = s.likeSupported,
                windowControl = w.windowControl,
                clickThrough = w.clickThrough,
                alwaysOnTop = w.alwaysOnTop,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PlayerUiState())

        viewModelScope.launch {
            val stored = settings.settings.first()
            _app.value = stored
            stored.active?.let { server ->
                // 幂等：Application / 前台服务可能已经在进程启动时把这台连回来了，
                // 别在 Activity 重建时又断开重连一次。
                if (server.token.isNotBlank()) PlaybackEngine.restore(server)
            }
            // 设置读出来之后再查更新：放在这里才不会因为「默认值是开、用户其实关了」而误查。
            if (stored.autoCheckUpdate) checkForUpdate(manual = false)
        }
    }

    // ------------------------------------------------------------------ 电脑管理

    /**
     * 局域网自动发现：给配对页的「局域网」标签用。
     *
     * 这里不缓存结果——每次进这一页都重新搜一遍：电脑可能刚换了端口、或者刚关掉服务，
     * 拿旧列表去点只会得到一次连接失败。
     */
    suspend fun discoverLan(timeoutMs: Long = 2500): List<DiscoveredComputer> =
        withContext(Dispatchers.IO) { LanDiscovery.scan(timeoutMs) }

    /**
     * 配对一台新电脑：校验 code → 拿 token → 存进列表 → 切过去并连接。
     * 同一台电脑重复配对会替换旧条目，不会在列表里堆两条。
     */
    suspend fun pair(host: String, port: Int, code: String, deviceName: String): Result<Unit> = withContext(Dispatchers.IO) {
        val result = PlaybackEngine.repository.pair(host, port, code, deviceName)
        if (!result.ok || result.token == null) {
            return@withContext Result.failure(Exception(result.error ?: "配对失败"))
        }
        val token = result.token
        val current = _app.value
        val existing = current.servers.firstOrNull { it.host == host && it.port == port }
        val entry = ServerEntry(
            id = existing?.id ?: UUID.randomUUID().toString(),
            host = host,
            port = port,
            token = token,
            deviceName = deviceName,
            name = existing?.name.orEmpty(),
            tokenHash = result.tokenHash.orEmpty(),
        )
        // 用 copy() 而不是新造一个：新造会把 showTranslation 这类本机偏好重置成默认值。
        val next = current.copy(
            servers = current.servers.filterNot { it.id == entry.id } + entry,
            activeId = entry.id,
        )
        settings.save(next)
        withContext(Dispatchers.Main) {
            _app.value = next
            connectTo(entry)
        }
        Result.success(Unit)
    }

    /** 切到另一台电脑：断开旧的、连新的。 */
    fun useServer(id: String) {
        val current = _app.value
        val server = current.servers.firstOrNull { it.id == id } ?: return
        if (current.activeId == id && _ui.value.connection is ConnectionState.Connected) return
        val next = current.copy(activeId = id)
        _app.value = next
        viewModelScope.launch {
            settings.save(next)
            connectTo(server)
        }
    }

    /**
     * 取消配对。先通知电脑端把自己从设备表里删掉（尽力而为，电脑关着也不影响本地删除），
     * 再清本地记录。删的是当前这台时自动切到列表里的下一台。
     */
    fun removeServer(id: String) {
        val current = _app.value
        val target = current.servers.firstOrNull { it.id == id } ?: return
        val rest = current.servers.filterNot { it.id == id }
        val nextActive = if (current.activeId == id) {
            rest.firstOrNull()?.id.orEmpty()
        } else {
            current.activeId
        }
        val next = current.copy(servers = rest, activeId = nextActive)
        viewModelScope.launch {
            PlaybackEngine.repository.unpair(target) // 尽力通知电脑端
            settings.save(next)
            _app.value = next
            val fallback = next.servers.firstOrNull { it.id == nextActive }
            if (fallback != null) {
                connectTo(fallback)
            } else {
                disconnect()
            }
        }
    }

    fun renameServer(id: String, name: String) {
        val current = _app.value
        val next = current.copy(servers = current.servers.map { if (it.id == id) it.copy(name = name.trim()) else it })
        _app.value = next
        viewModelScope.launch { settings.save(next) }
    }

    private fun connectTo(server: ServerEntry) {
        _config.value = null
        _queue.value = null
        _queueCovers.value = emptyMap()
        _window.value = WindowExtras()
        resetTogether()
        PlaybackEngine.connectTo(server)
    }

    fun disconnect() {
        PlaybackEngine.disconnect()
        _config.value = null
        _queue.value = null
        _queueCovers.value = emptyMap()
        _window.value = WindowExtras()
        resetTogether()
    }

    /**
     * 断开「当前这台」，但保留配对与备注（设置页点「断开」）。
     *
     * 与 [removeServer] 的区别：那个会删本地记录并通知电脑端删设备，得重新扫码；
     * 这个只是停连接、收通知，设置页那台电脑会变成「连接」，点一下就回来。
     */
    fun disconnectActive() {
        PlaybackEngine.disconnect()
        _config.value = null
        _queue.value = null
        _queueCovers.value = emptyMap()
        _window.value = WindowExtras()
        resetTogether()
        _notice.value = AppNotice("已断开连接，点「连接」可重新连上")
    }

    fun clearNotice() {
        _notice.value = null
    }

    // ------------------------------------------------------------------ 存储清理

    /** 统计设置 → 存储页显示的三类占用（封面缓存 / 更新安装包 / 连接诊断日志）。 */
    fun refreshStorageUsage() {
        viewModelScope.launch {
            _storage.value = AppStorage.usage(getApplication())
        }
    }

    /**
     * 清掉全部缓存类占用（配对与设置不动）。正在下载更新包时跳过 updates 目录，
     * 免得把正在写的 .part 删掉；已下好的成品包会被一并清掉，引用也置空。
     * `onResult(freedBytes, skippedUpdates)` 在清理完成后回到主线程回调，
     * 跳过安装包时 freedBytes 不把 updates 目录算进去，别虚报释放量。
     */
    fun clearStorageCaches(onResult: (freed: Long, skippedUpdates: Boolean) -> Unit) {
        val downloading = _update.value.downloading
        viewModelScope.launch {
            val before = AppStorage.clearAllCaches(getApplication(), skipUpdates = downloading)
            if (!downloading) downloadedApk = null
            _storage.value = AppStorage.usage(getApplication())
            onResult(if (downloading) before.total - before.updates else before.total, downloading)
        }
    }

    // ------------------------------------------------------------------ 消息分流

    /** 引擎不消费的事件（队列 / 配置 / 撤销配对 / 在线搜索 / 样式 / 窗口）转到这里。 */
    private fun onEngineEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.Config -> _config.value = event.config
            is ServerEvent.Queue -> {
                if (event.queue.version != _queue.value?.version) _queueCovers.value = emptyMap()
                // 来了一份新队列（含翻页后的重推）：之前那个「等下一页」的请求已经没意义了。
                queuePagePending = false
                _queue.value = event.queue
            }
            is ServerEvent.QueuePage -> {
                queuePagePending = false
                val current = _queue.value
                // version 对不上 = 这一页是上一个队列的，拼进去会让列表错位：丢掉，等下一次全量。
                if (current != null
                    && event.page.version == current.version
                    && event.page.items.isNotEmpty()
                ) {
                    val seen = current.items.mapTo(HashSet(current.items.size)) { it.index }
                    val merged = current.items + event.page.items.filter { it.index !in seen }
                    _queue.value = current.copy(
                        items = merged,
                        length = maxOf(current.length, event.page.length),
                    )
                }
            }
            is ServerEvent.QueueCovers -> {
                if (event.covers.version == _queue.value?.version) {
                    _queueCovers.value = _queueCovers.value + event.covers.covers
                }
            }
            // 电脑端主窗口的穿透 / 置顶：以电脑端回的真值为准（它可能拒绝，Wayland 下置顶也会被忽略）。
            is ServerEvent.Window -> _window.value = WindowExtras(
                windowControl = event.window.available,
                clickThrough = event.window.clickThrough,
                alwaysOnTop = event.window.alwaysOnTop,
            )
            is ServerEvent.Revoked -> onRevoked(event.reason)
            is ServerEvent.Disconnected -> onHostDisconnected()
            is ServerEvent.Omni -> _omni.value = event.omni
            is ServerEvent.LyricStyles -> _lyricStyles.value = event.styles
            // 一起听（模组 1.9.0+）
            is ServerEvent.TogetherRoom -> onTogetherRoom(event.room)
            is ServerEvent.TogetherPlayback -> onTogetherPlayback(event.playback)
            is ServerEvent.TogetherQueue -> _togetherData.value = _togetherData.value.copy(queue = event.queue.queue)
            is ServerEvent.TogetherFavorites -> _togetherData.value = _togetherData.value.copy(favorites = event.favorites.favorites)
            is ServerEvent.TogetherChat -> event.chat.message?.let { message ->
                val current = _togetherData.value.messages
                val exists = message.id.isNotBlank() && current.any { it.id == message.id }
                if (!exists) {
                    _togetherData.value = _togetherData.value.copy(
                        messages = (current + message).takeLast(TOGETHER_CHAT_KEEP),
                    )
                }
            }
            is ServerEvent.TogetherChatHistory -> _togetherData.value = _togetherData.value.copy(messages = event.history.messages)
            is ServerEvent.TogetherChatClear -> _togetherData.value = _togetherData.value.copy(messages = emptyList())
            is ServerEvent.TogetherLyrics -> onTogetherLyricsChunk(event.lyrics)
            is ServerEvent.TogetherSearch -> _togetherSearch.value = event.search
            is ServerEvent.TogetherPublicRooms -> _togetherPublicRooms.value = event.rooms.rooms
            is ServerEvent.TogetherError -> onTogetherError(event.error.error, event.error.message)
            ServerEvent.Unknown -> Unit
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ 一起听事件处理

    /** 把房间快照拆成房间状态（成员/播放/权限）与数据状态（队列/收藏/聊天/歌词元信息）。 */
    private fun onTogetherRoom(message: TogetherRoomMessage) {
        val incomingRoom = message.room
        // active 但缺 room 对象按不在房间处理：不能让界面停在「正在读取房间」。
        if (!message.active || incomingRoom == null) {
            _togetherRoom.value = TogetherRoomState(active = false)
            _togetherData.value = TogetherDataState()
            clearTogetherRoomScopedState()
            return
        }
        val previous = _togetherRoom.value
        val now = System.currentTimeMillis()
        val roomChanged = previous?.room?.id != incomingRoom.id
        if (roomChanged) {
            // 换房间：上一间的歌词/搜索/错误都不能带过来。
            clearTogetherRoomScopedState()
        }
        // 成功拿到当前房间的快照：清掉上一轮操作留下的错误提示。
        _togetherError.value = null

        // JES 的 together.room 带的是电脑端缓存的上一帧锚点，实时进度在 room.tick 里：
        // 同一锚点（seq / 歌曲 / 状态都没变）时绝不能拿它覆盖，否则每次房间帧进度都会跳回去。
        val currentPlayback = previous?.playback
        val currentPlaybackAtMs = previous?.playbackAtMs ?: 0L
        val incomingPlayback = message.playback
        val nextPlayback: TogetherPlaybackDto?
        val nextPlaybackAtMs: Long
        when {
            incomingPlayback != null -> {
                if (roomChanged || shouldAdoptTogetherPlayback(incomingPlayback, currentPlayback)) {
                    nextPlayback = incomingPlayback
                    nextPlaybackAtMs = now
                } else {
                    // 保留当前锚点（可能已经合并了更新的 tick）与本地插值基准。
                    nextPlayback = currentPlayback
                    nextPlaybackAtMs = currentPlaybackAtMs
                }
            }
            roomChanged || currentPlayback != null -> {
                nextPlayback = null
                nextPlaybackAtMs = 0L
            }
            else -> {
                nextPlayback = currentPlayback
                nextPlaybackAtMs = currentPlaybackAtMs
            }
        }
        _togetherRoom.value = TogetherRoomState(
            active = true,
            room = incomingRoom,
            members = message.members,
            playback = nextPlayback,
            playbackAtMs = nextPlaybackAtMs,
            canControl = message.canControl,
            canEditQueue = message.canEditQueue,
            isHost = message.isHost || message.role == "host",
            role = message.role,
        )
        _togetherData.value = TogetherDataState(
            queue = message.queue,
            favorites = message.favorites,
            messages = message.messages,
            lyricsMeta = message.lyricsMeta,
        )
        val songKey = nextPlayback?.song?.songKey.orEmpty()
        if (songKey.isNotBlank() && songKey != lyricsRequestedKey) {
            requestTogetherLyricsInternal(songKey)
        }
    }

    /**
     * 房间快照里的播放锚点要不要覆盖当前播放状态。
     *
     * 同一 seq / 歌曲 / 状态时保留当前锚点/合并后的 tick 与本地插值基准；seq 两边都有时
     * 还要挡掉 seq 更小的乱序旧锚点；缺 seq 时退回比较 songKey 与 state。
     */
    private fun shouldAdoptTogetherPlayback(
        incoming: TogetherPlaybackDto,
        current: TogetherPlaybackDto?,
    ): Boolean {
        if (current == null) return true
        if (incoming.seq > 0 && current.seq > 0) {
            if (incoming.seq < current.seq) return false
            if (incoming.seq > current.seq) return true
        }
        val incomingKey = incoming.song?.songKey.orEmpty()
        val currentKey = current.song?.songKey.orEmpty()
        if (incomingKey != currentKey) return true
        return incoming.state != current.state
    }

    /**
     * 播放锚点或 1Hz tick：tick 只更新状态/位置/时长/循环模式，保留已有歌曲。
     *
     * 电脑端的 tick 帧同时带旧的 `playback` 锚点和新 `tick`，所以有 tick 时以 tick 为准；
     * 没有房间对象时不处理播放帧，避免凭空造出一个 active 但 room 为空的房间状态。
     */
    private fun onTogetherPlayback(message: TogetherPlaybackMessage) {
        val current = _togetherRoom.value
        if (current == null || !current.active || current.room == null) return
        val tick = message.tick
        val anchor = message.playback
        // 乱序旧帧：tick 与锚点都旧于当前锚点时直接丢（seq 为 0 视为未填）。
        if (tick != null) {
            val currentSeq = current.playback?.seq ?: 0
            val frameSeq = maxOf(tick.seq, anchor?.seq ?: 0)
            if (frameSeq > 0 && currentSeq > 0 && frameSeq < currentSeq) return
        }
        val now = System.currentTimeMillis()
        val previousSongKey = current.playback?.song?.songKey.orEmpty()
        val nextPlayback: TogetherPlaybackDto = when {
            tick != null -> {
                val base = when {
                    anchor != null && shouldAdoptTogetherPlayback(anchor, current.playback) -> anchor
                    else -> current.playback ?: anchor
                }
                if (base == null) {
                    TogetherPlaybackDto(
                        song = null,
                        state = tick.state,
                        position = tick.position,
                        duration = tick.duration,
                        loopMode = tick.loopMode,
                        seq = tick.seq,
                        at = tick.serverTime,
                        serverTime = tick.serverTime,
                    )
                } else {
                    base.copy(
                        state = tick.state,
                        position = tick.position,
                        duration = tick.duration,
                        loopMode = tick.loopMode,
                        seq = if (tick.seq != 0) tick.seq else base.seq,
                        at = tick.serverTime,
                        serverTime = tick.serverTime,
                    )
                }
            }
            anchor != null -> {
                if (!shouldAdoptTogetherPlayback(anchor, current.playback)) return
                anchor
            }
            else -> return
        }
        _togetherRoom.value = current.copy(playback = nextPlayback, playbackAtMs = now)
        // 换了歌自动拉一次歌词（同一首歌只拉一次）。
        val songKey = nextPlayback.song?.songKey.orEmpty()
        if (songKey.isNotBlank() && songKey != previousSongKey && songKey != lyricsRequestedKey) {
            requestTogetherLyricsInternal(songKey)
        }
    }

    /**
     * 歌词分块：按 songKey + chunkIndex 累积，收齐 0..<chunkCount 后拼成完整行。
     * 分片总数变化时丢掉旧的半截；拼完后清掉缓存，避免旧分片和新歌词混在一起。
     */
    private fun onTogetherLyricsChunk(message: TogetherLyricsMessage) {
        val songKey = message.songKey
        if (songKey.isBlank()) return
        val currentKey = _togetherRoom.value?.playback?.song?.songKey.orEmpty()
        // 已经换歌/重新请求的旧分片直接丢掉，避免把上一首的歌词拼进来。
        if (songKey != currentKey && songKey != lyricsRequestedKey) return
        val total = message.chunkCount.coerceAtLeast(1)
        val index = message.chunkIndex
        if (index < 0 || index >= total) return
        if (total <= 1) {
            // 没有分片字段或只有一片：按整份歌词直接应用。
            synchronized(lyricsChunks) {
                lyricsChunks.remove(songKey)
                lyricsChunkCounts.remove(songKey)
            }
            _togetherLyrics.value = TogetherLyricsState(songKey = songKey, lines = message.lines)
            return
        }
        var complete: List<LineDto>? = null
        synchronized(lyricsChunks) {
            val storedTotal = lyricsChunkCounts[songKey]
            if (storedTotal != null && storedTotal != total) {
                // 同一首歌的分片总数变了（歌词更新/重新分片）：丢掉旧的半截，避免两套分片混拼。
                lyricsChunks.remove(songKey)
            }
            lyricsChunkCounts[songKey] = total
            val chunks = lyricsChunks.getOrPut(songKey) { mutableMapOf() }
            chunks[index] = message.lines
            if ((0 until total).all { chunks.containsKey(it) }) {
                val all = ArrayList<LineDto>()
                for (i in 0 until total) all.addAll(chunks[i].orEmpty())
                complete = all
                lyricsChunks.remove(songKey)
                lyricsChunkCounts.remove(songKey)
            }
        }
        val lines = complete ?: return
        _togetherLyrics.value = TogetherLyricsState(songKey = songKey, lines = lines)
    }

    /** 错误帧：歌词找不到不弹全局错误（歌词页自己会显示空结果），其余映射成中文提示。 */
    private fun onTogetherError(code: String, detail: String) {
        if (code == "lyrics-not-found") {
            val key = lyricsRequestedKey
            if (key.isNotBlank()) {
                synchronized(lyricsChunks) {
                    lyricsChunks.remove(key)
                    lyricsChunkCounts.remove(key)
                }
                _togetherLyrics.value = TogetherLyricsState(songKey = key, lines = emptyList())
            }
            return
        }
        _togetherError.value = togetherErrorText(code, detail)
    }

    private fun togetherErrorText(code: String, detail: String): String {
        val label = when (code) {
            "room-not-found" -> "房间不存在或已关闭"
            "room-closed" -> "房间已关闭"
            "room-full" -> "房间人数已满"
            "room-banned" -> "你已被这个房间封禁"
            "password-required" -> "这个房间需要密码"
            "wrong-password" -> "房间密码不对"
            "friends-only" -> "这是仅好友可加入的房间"
            "approval-required" -> "已提交加入申请，等待房主同意"
            "already-member" -> "你已经在这个房间里了"
            "muted" -> "你已被禁言"
            "slow-mode" -> "慢速模式下还不能发言"
            "sensitive-word" -> "消息包含敏感词"
            "blocked" -> "消息被拦截（可能包含敏感词）"
            "queue-full" -> "队列已满"
            "queue-empty" -> "房间队列是空的"
            "invalid-song" -> "这首歌不能加入队列"
            "playback-not-allowed" -> "没有播放控制权限"
            "queue-not-allowed" -> "没有修改队列的权限"
            "lyrics-not-found" -> "这首歌暂时没有歌词"
            "invalid-max-members" -> "人数上限需要在 2 到 50 之间"
            "invalid-arguments" -> "参数不正确"
            "not-member" -> "你不在这个房间里"
            "not-host" -> "只有房主可以这样做"
            "forbidden" -> "没有权限"
            "unauthorized" -> "电脑端一起听账号未登录"
            "not-found" -> "找不到对应内容"
            "unavailable" -> "电脑端一起听服务不可用（请检查 JES 一起听登录）"
            "disabled" -> "电脑端没有开启一起听（需要模组 1.9.0+）"
            "rate-limited" -> "操作太频繁，请稍后再试"
            "omni-unavailable" -> "电脑端不支持在线搜索（需要模组 1.9.0+）"
            "disconnected" -> "电脑端一起听连接已断开"
            "rpc-unavailable" -> "电脑端模组版本过旧（需要 JES 1.9.0+）"
            "timeout" -> "电脑端响应超时"
            "not-in-room" -> "你不在房间里"
            else -> code.ifBlank { "操作失败" }
        }
        return if (detail.isBlank()) label else "$label（$detail）"
    }

    /** 清掉与当前房间绑定的歌词/搜索/分片状态（换房/离房/断开时用），保留公开房间列表与错误提示。 */
    private fun clearTogetherRoomScopedState() {
        _togetherLyrics.value = null
        _togetherSearch.value = null
        synchronized(lyricsChunks) {
            lyricsChunks.clear()
            lyricsChunkCounts.clear()
        }
        lyricsRequestedKey = ""
    }

    /** 断开 / 切换电脑时清空所有一起听状态，避免把上一台的房间带过去。 */
    private fun resetTogether() {
        _togetherRoom.value = null
        _togetherData.value = TogetherDataState()
        clearTogetherRoomScopedState()
        _togetherPublicRooms.value = null
        _togetherError.value = null
    }

    /** 电脑端把本机从设备表里删掉了：清掉这台电脑的配对，回配对页。 */    private fun onRevoked(reason: String) {
        resetTogether()
        val active = _app.value.active ?: return
        viewModelScope.launch(Dispatchers.Main) {
            val current = _app.value
            val rest = current.servers.filterNot { it.id == active.id }
            val next = current.copy(servers = rest, activeId = rest.firstOrNull()?.id.orEmpty())
            settings.save(next)
            _app.value = next
            RemoteMediaSessionService.stop(getApplication())
            _notice.value = AppNotice(
                if (reason == "revoked-by-host") "电脑端已取消这台手机的配对" else "配对已失效，请重新扫码",
            )
            PlaybackEngine.repository.disconnect()
            PlaybackEngine.reset()
            val fallback = rest.firstOrNull()
            if (fallback != null) connectTo(fallback)
        }
    }

    /**
     * 电脑端在面板上点了「断开连接」（模组 1.8.1+）：配对还在，只是把本机请下线。
     *
     * 这里要停得干净——不然仓库层的退避重连、保活闹钟、看门狗会在几秒内又把它连回来，
     * 用户在电脑端点多少次都一样。断开后设置页那台电脑显示「连接」，点一下就回来。
     */
    private fun onHostDisconnected() {
        viewModelScope.launch(Dispatchers.Main) {
            PlaybackEngine.disconnect()
            _config.value = null
            _queue.value = null
            _queueCovers.value = emptyMap()
            _window.value = WindowExtras()
            resetTogether()
            _notice.value = AppNotice("电脑端断开了这台设备，可在设置 → 我的电脑里重新连接")
        }
    }

    // ------------------------------------------------------------------ SMTC 配置

    /** 打开设置页时拉一次；电脑端改了配置也会经 WS 主动推过来。 */
    fun reloadConfig() {
        viewModelScope.launch {
            val fetched = PlaybackEngine.repository.fetchConfig()
            if (fetched != null && fetched.ok) {
                _config.value = ConfigMessage(layout = fetched.layout, options = fetched.options)
            }
        }
    }

    /** 提交改动。返回是否被接受；电脑端会回推一份归一化后的配置。 */
    suspend fun applyConfig(patch: ConfigPatch): Result<Unit> {
        val result = PlaybackEngine.repository.postConfig(patch)
        if (result.isSuccess) {
            delay(150) // 等电脑端把归一化后的配置推回来
            reloadConfig()
        }
        return result
    }

    // ------------------------------------------------------------------ 播放

    /** 发送控制命令（UI 按钮与媒体按钮共用）。 */
    fun sendCommand(type: String, value: Double? = null) {
        PlaybackEngine.sendCommand(type, value)
    }

    fun playPause() = sendCommand(if (_ui.value.playing) "pause" else "toggle")

    /**
     * 「穿透」：让电脑端主窗口鼠标穿透——桌面上还看得见，但点不到，鼠标事件落到下面的窗口上。
     *
     * 先本地翻一下让按钮立刻亮；电脑端执行完会推回真值（壁纸模式下宿主会拒绝穿透，
     * 那时按钮会自己弹回去，不会出现「手机上亮着、电脑上其实没穿」）。
     */
    fun setClickThrough(enabled: Boolean) {
        if (!_ui.value.windowControl) return
        _window.value = _window.value.copy(
            clickThrough = enabled,
            // 退出穿透时顺手取消置顶：置顶按钮只在穿透期间出现，留着它就是「关不掉的置顶」。
            alwaysOnTop = if (enabled) _window.value.alwaysOnTop else false,
        )
        PlaybackEngine.send(
            CommandMessage(
                type = "window",
                clickThrough = enabled,
                alwaysOnTop = if (enabled) null else false,
            )
        )
    }

    /** 「置顶」：电脑端主窗口保持在其他窗口之上（穿透期间才用得上）。 */
    fun setAlwaysOnTop(enabled: Boolean) {
        if (!_ui.value.windowControl) return
        _window.value = _window.value.copy(alwaysOnTop = enabled)
        PlaybackEngine.send(CommandMessage(type = "window", alwaysOnTop = enabled))
    }

    /**
     * 向电脑端要一份播放队列。打开「播放列表」页时调一次；
     * 之后队列变化（加歌/删歌/换歌）电脑端会自己推新的，不用反复轮询。
     */
    fun requestQueue() {
        PlaybackEngine.send(CommandMessage(type = "queue"))
    }

    /**
     * 「刷新」：立刻重建一次远程连接并补一份快照。
     *
     * 用在「状态看着不动了」的时候：WS 半死时看门狗要等 15 秒，用户点一下就不用等。
     */
    fun refreshConnection() = PlaybackEngine.refreshConnection()

    /** 播放列表的「刷新列表」：要一份新队列，1.5 秒没回音就把连接重建一遍。 */
    fun refreshQueue() = PlaybackEngine.refreshQueue()

    /**
     * 播放列表滑到已加载的末尾：再要 500 首（模组 1.8.2+）。
     *
     * 已经拿全了、或者上一批还没回来就不发——列表尾巴会被反复组合，不挡住就是一片请求。
     * 电脑端是旧模组（不会回 queuePage）时 4 秒后自动复位，下次滑到底还能再试。
     */
    fun loadMoreQueue() {
        val current = _queue.value ?: return
        if (queuePagePending) return
        val shown = current.items.size
        if (shown <= 0 || shown >= current.length) return
        queuePagePending = true
        queuePageSentAt = System.currentTimeMillis()
        PlaybackEngine.send(CommandMessage(type = "queuePage", offset = shown, limit = QUEUE_PAGE_SIZE))
        val sentAt = queuePageSentAt
        viewModelScope.launch {
            delay(QUEUE_PAGE_TIMEOUT_MS)
            // 还是同一个请求（期间没收到新页、也没发新的）：说明电脑端没回，放开重试。
            if (queuePagePending && queuePageSentAt == sentAt) queuePagePending = false
        }
    }

    /** 把电脑端给的封面地址拼成带 token 的代理 URL（列表缩略图用）。 */
    fun coverProxyUrl(url: String?): String? = PlaybackEngine.coverProxyUrl(url)

    /**
     * 点队列里的某一行 → 让电脑端播它。
     *
     * 带上 ref：电脑端会先核对那个位置上还是不是这首歌（队列可能刚被别处改过），
     * 不是就什么都不做，免得点 A 播成 B。
     */
    fun playQueueItem(item: QueueItemDto) {
        PlaybackEngine.send(
            CommandMessage(
                type = "playItem",
                index = item.index,
                ref = item.ref.ifBlank { null },
            ),
        )
    }

    // ------------------------------------------------------------------ 播放列表 / 在线 / 样式（1.6.0）

    /** 「随机播放」：让电脑端把整个队列打乱（当前这首保持在第一位）。 */
    fun shuffleQueue() = sendCommand("shuffle")

    /** 「喜欢」：切换当前这首的喜欢状态，电脑端执行完会回推新的 liked。 */
    fun toggleLike() = sendCommand("like")

    /**
     * 从队列里删掉若干首。带上手机看到的队列版本：队列刚在别处被改过时
     * 电脑端会整体拒绝（不会删错行），并回推一份真队列让界面回到现状。
     */
    fun removeQueueItems(indexes: List<Int>) {
        if (indexes.isEmpty()) return
        PlaybackEngine.send(
            CommandMessage(
                type = "removeQueue",
                indexes = indexes,
                version = _queue.value?.version.orEmpty(),
            ),
        )
    }

    /**
     * 拖动排序：把队列里 from 位置那首移到 to 位置。带上手机看到的队列版本，
     * 队列刚在别处被改过时电脑端整体拒绝并回推真队列。
     */
    fun moveQueueItem(from: Int, to: Int) {
        if (from < 0 || to < 0 || from == to) return
        PlaybackEngine.send(
            CommandMessage(
                type = "moveQueue",
                from = from,
                to = to,
                version = _queue.value?.version.orEmpty(),
            ),
        )
    }

    /** 在线搜索（宿主 Omni 源，需要电脑端模组 1.7.0+ / Folia 1.7+）。 */
    fun searchOnline(query: String, providerId: String? = null) {
        val text = query.trim()
        if (text.isEmpty()) return
        PlaybackEngine.send(
            CommandMessage(type = "searchOnline", query = text, providerId = providerId?.ifBlank { null }),
        )
    }

    /** 播放 / 加入队列搜索结果里的一首（歌曲句柄留在电脑端，这里只回传 searchId + 序号）。 */
    fun playSearchResult(searchId: String, index: Int, enqueue: Boolean) {
        if (searchId.isBlank()) return
        PlaybackEngine.send(
            CommandMessage(type = "playSearch", searchId = searchId, index = index, enqueue = enqueue),
        )
    }

    /** 要一份电脑端歌词样式列表（打开「歌词样式」选择时调）。 */
    fun requestLyricStyles() {
        PlaybackEngine.send(CommandMessage(type = "lyricStyles"))
    }

    /** 切换电脑端歌词样式（宿主可视化模式）。 */
    fun setLyricStyle(id: String) {
        if (id.isBlank()) return
        PlaybackEngine.send(CommandMessage(type = "setLyricStyle", id = id))
    }

    // ------------------------------------------------------------------ 一起听（1.11.0）

    /** 加入房间：code 为 6 位房间号；password / message 可选（带密码或需要审核的房间）。 */
    fun joinTogetherRoom(code: String, password: String? = null, message: String? = null) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return
        _togetherError.value = null
        PlaybackEngine.send(
            CommandMessage(
                type = "together.join",
                code = trimmed,
                password = password?.trim()?.ifBlank { null },
                message = message?.trim()?.ifBlank { null },
            ),
        )
    }

    /** 创建房间：maxMembers 超出 2..50 时交给电脑端用默认值。 */
    fun createTogetherRoom(title: String, isPublic: Boolean = true, maxMembers: Int? = null) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        _togetherError.value = null
        PlaybackEngine.send(
            CommandMessage(
                type = "together.create",
                title = trimmed,
                isPublic = isPublic,
                maxMembers = maxMembers?.takeIf { it in 2..50 },
            ),
        )
    }

    fun leaveTogetherRoom() {
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.leave"))
    }

    fun sendTogetherChat(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.chat", text = trimmed))
    }

    fun searchTogether(query: String, providerId: String? = null) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        _togetherError.value = null
        PlaybackEngine.send(
            CommandMessage(
                type = "together.search",
                query = trimmed,
                providerId = providerId?.ifBlank { null },
            ),
        )
    }

    /** 把搜索结果里的一首加到房间队列：position = "end"（队尾）或 "next"（下一首）。 */
    fun addTogetherSearchResult(searchId: String, index: Int, position: String = "end") {
        if (searchId.isBlank()) return
        _togetherError.value = null
        PlaybackEngine.send(
            CommandMessage(
                type = "together.queueAdd",
                searchId = searchId,
                index = index,
                position = JsonPrimitive(position),
            ),
        )
    }

    fun removeTogetherQueueItem(itemId: String) {
        if (itemId.isBlank()) return
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.queueRemove", itemId = itemId))
    }

    fun moveTogetherQueueItem(itemId: String, toIndex: Int) {
        if (itemId.isBlank() || toIndex < 0) return
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.queueMove", itemId = itemId, toIndex = toIndex))
    }

    fun playTogetherQueueItem(itemId: String) {
        if (itemId.isBlank()) return
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.queuePlay", itemId = itemId))
    }

    /** 切换某首歌的收藏状态：已在收藏里发 together.unfavorite，否则发 together.favorite。 */
    fun toggleTogetherFavorite(song: TogetherSongDto) {
        val key = song.songKey
        if (key.isBlank()) return
        _togetherError.value = null
        val favorited = _togetherData.value.favorites.any { it.songKey == key || it.song.songKey == key }
        if (favorited) {
            PlaybackEngine.send(CommandMessage(type = "together.unfavorite", songKey = key))
        } else {
            PlaybackEngine.send(CommandMessage(type = "together.favorite", song = song))
        }
    }

    /** 按 songKey 取消收藏（收藏列表里删一行用）。 */
    fun unfavoriteTogether(songKey: String) {
        if (songKey.isBlank()) return
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.unfavorite", songKey = songKey))
    }

    /** 喜欢 / 取消喜欢房间当前这首（由电脑端按当前播放切换）。 */
    fun likeTogetherCurrent() {
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.like"))
    }

    /**
     * 一起听播放控制：action 取 play/pause/seek/next/previous/loop/shuffle；
     * seek 带 position（秒），loop 带 mode（off/all/one）。
     */
    fun playTogetherControl(action: String, position: Double? = null, mode: String? = null) {
        if (action.isBlank()) return
        _togetherError.value = null
        PlaybackEngine.send(
            CommandMessage(
                type = "together.playback",
                action = action,
                position = position?.takeIf { it.isFinite() }?.let { JsonPrimitive(it.coerceAtLeast(0.0)) },
                mode = mode?.ifBlank { null },
            ),
        )
    }

    /** 要当前这首（或指定歌）的歌词；电脑端分块回 together.lyrics，拼好后进 togetherLyrics。 */
    fun requestTogetherLyrics(songKey: String? = null) {
        val key = songKey?.trim()?.ifBlank { null }
            ?: _togetherRoom.value?.playback?.song?.songKey?.ifBlank { null }
            ?: return
        requestTogetherLyricsInternal(key)
    }

    /** 「打开歌词」时的动作：当前歌曲还没有歌词时补拉一次（已在请求同一首就不打断分片）。 */
    fun openTogetherLyrics() {
        val key = _togetherRoom.value?.playback?.song?.songKey.orEmpty()
        if (key.isBlank()) return
        val current = _togetherLyrics.value
        if (current != null && current.songKey == key && current.lines.isNotEmpty()) return
        if (lyricsRequestedKey == key) return
        requestTogetherLyrics(key)
    }

    /** 请求公开房间列表，电脑端回 together.publicRooms。 */
    fun requestTogetherRooms() {
        _togetherError.value = null
        PlaybackEngine.send(CommandMessage(type = "together.rooms"))
    }

    fun clearTogetherError() {
        _togetherError.value = null
    }

    private fun requestTogetherLyricsInternal(songKey: String) {
        if (songKey.isBlank()) return
        lyricsRequestedKey = songKey
        synchronized(lyricsChunks) {
            // 只显示当前歌曲的歌词：换歌/重拉时清掉旧分片，避免把上一首的残片拼进来。
            lyricsChunks.clear()
            lyricsChunkCounts.clear()
        }
        if (_togetherLyrics.value?.songKey == songKey) _togetherLyrics.value = null
        PlaybackEngine.send(CommandMessage(type = "together.lyricsGet", songKey = songKey))
    }

    /**
     * 回到前台：把状态对齐到电脑端现状。
     *
     * 连接与看门狗已经常驻进程单例，正常情况下后台期间早就自己跟上换歌了；
     * 这里兜底极端省电把整个进程冻住的场景——回前台时立刻检查连接新鲜度。
     */
    fun onAppForeground() {
        if (_app.value.active?.token.isNullOrBlank()) return
        PlaybackEngine.onAppForeground()
    }

    /** 歌词翻译开关（本机设置，不影响电脑端）。 */
    fun setShowTranslation(value: Boolean) {
        val next = _app.value.copy(showTranslation = value)
        _app.value = next
        viewModelScope.launch { settings.save(next) }
    }

    /** 播放页屏幕常亮开关（本机设置）。 */
    fun setKeepScreenOn(value: Boolean) {
        val next = _app.value.copy(keepScreenOn = value)
        _app.value = next
        viewModelScope.launch { settings.save(next) }
    }

    /** 横屏播放页两栏顺序（本机设置）：true 左歌词右控制栏，false 左控制栏右歌词。 */
    fun setLandscapeLyricsLeft(value: Boolean) {
        val next = _app.value.copy(isLandscapeLyricsLeft = value)
        _app.value = next
        viewModelScope.launch { settings.save(next) }
    }

    // ------------------------------------------------------------------ 应用更新

    /** 「启动时自动检查更新」开关。 */
    fun setAutoCheckUpdate(value: Boolean) {
        val next = _app.value.copy(autoCheckUpdate = value)
        _app.value = next
        viewModelScope.launch { settings.save(next) }
    }

    /**
     * 查一次新版本。
     *
     * `manual = false` 是启动时的自动检查：只在发现新版本、且用户没对这个版本点过
     * 「不再提醒」时才弹框；查不到/已是最新都静默，不打扰。
     * `manual = true` 是设置页点按钮：无论结果如何都给一句反馈。
     */
    fun checkForUpdate(manual: Boolean) {
        if (_update.value.checking) return
        updateJob?.cancel()
        _update.value = _update.value.copy(checking = true, message = null, error = null)
        updateJob = viewModelScope.launch {
            val result = runCatching { UpdateChecker.latest() }
            val info = result.getOrNull()
            if (info == null) {
                val reason = result.exceptionOrNull()?.message ?: "未知原因"
                _update.value = _update.value.copy(
                    checking = false,
                    checkedAt = System.currentTimeMillis(),
                    message = if (manual) "检查失败：$reason" else null,
                )
                return@launch
            }
            val newer = UpdateChecker.compareVersions(info.version, UpdateChecker.currentVersion) > 0
            val ignored = _app.value.ignoredUpdateVersion
            _update.value = _update.value.copy(
                checking = false,
                info = if (newer) info else null,
                checkedAt = System.currentTimeMillis(),
                message = if (!newer) "已是最新版本（${UpdateChecker.currentVersion}）" else null,
                // 自动检查要尊重「不再提醒」；手动点进来的一定要看结果，所以照弹。
                showDialog = newer && (manual || ignored != info.version),
            )
        }
    }

    /**
     * 关掉更新对话框。
     *
     * `ignore = true` 记下这个版本，下次启动不再为它弹窗；换到更新的一版仍会提醒。
     */
    fun dismissUpdateDialog(ignore: Boolean) {
        _update.value = _update.value.copy(showDialog = false, error = null)
        if (!ignore) return
        val version = _update.value.info?.version ?: return
        val next = _app.value.copy(ignoredUpdateVersion = version)
        _app.value = next
        viewModelScope.launch { settings.save(next) }
    }

    /** 下载 APK 并交给系统安装器。 */
    fun downloadAndInstallUpdate() {
        val info = _update.value.info ?: return
        if (_update.value.downloading) return
        _update.value = _update.value.copy(downloading = true, progress = 0f, error = null)
        viewModelScope.launch {
            val context = getApplication<Application>()
            // 上一轮已经下完了（比如只是「安装未知应用」没开）：直接用，别再走一遍网络。
            val apk: File = downloadedApk?.takeIf { it.exists() && it.length() > 0 } ?: run {
                val download = runCatching {
                    UpdateChecker.download(context, info) { percent ->
                        _update.value = _update.value.copy(progress = percent)
                    }
                }
                val file = download.getOrNull()
                if (file == null) {
                    _update.value = _update.value.copy(
                        downloading = false,
                        error = "下载失败：${download.exceptionOrNull()?.message ?: "未知原因"}",
                    )
                    return@launch
                }
                downloadedApk = file
                file
            }
            _update.value = _update.value.copy(downloading = false, progress = 1f)
            val install = UpdateChecker.install(context, apk)
            if (install.isFailure) {
                val reason = install.exceptionOrNull()?.message ?: "无法启动安装"
                _update.value = _update.value.copy(error = reason)
                _notice.value = AppNotice(reason)
            } else {
                // 交给系统安装器了，对话框收起来；用户装完再打开就是新版本。
                _update.value = _update.value.copy(showDialog = false, error = null)
            }
        }
    }

    /**
     * 点歌词跳到这一行的开始时间。
     *
     * 与拖动进度条走同一条 seek 命令：电脑端那边只有一个「跳到第几秒」，没必要为歌词再造一个。
     */
    fun seekTo(seconds: Double) {
        if (!seconds.isFinite() || seconds < 0) return
        sendCommand("seek", seconds)
    }

    override fun onCleared() {
        // 注意：这里不碰连接、看门狗与通知——它们归 PlaybackEngine（进程级单例）管。
        // Activity 在后台被回收后，通知/锁屏要继续跟着电脑端换歌（1.10.2 修的核心问题）。
        updateJob?.cancel()
        PlaybackEngine.detach(::onEngineEvent)
        super.onCleared()
    }

    companion object {
        private const val TAG = "RemoteViewModel"
        /** 播放列表一次加载多少首：与电脑端（宿主 getQueue 单次上限）一致，翻页也是这个数。 */
        private const val QUEUE_PAGE_SIZE = 500
        /** 等一批队列的超时：旧模组不会回 queuePage，到点放开让用户再滑一次。 */
        private const val QUEUE_PAGE_TIMEOUT_MS = 4_000L
        /** 一起听只保留最近这么多条聊天（与协议 MESSAGES_KEEP 一致）。 */
        private const val TOGETHER_CHAT_KEEP = 200
    }
}
