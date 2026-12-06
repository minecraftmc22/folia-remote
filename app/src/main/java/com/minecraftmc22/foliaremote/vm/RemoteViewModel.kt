package com.minecraftmc22.foliaremote.vm

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.imageLoader
import coil.request.ImageRequest
import com.minecraftmc22.foliaremote.data.discovery.DiscoveredComputer
import com.minecraftmc22.foliaremote.data.discovery.LanDiscovery
import com.minecraftmc22.foliaremote.data.local.AppSettings
import com.minecraftmc22.foliaremote.data.local.ServerEntry
import com.minecraftmc22.foliaremote.data.local.SettingsStore
import com.minecraftmc22.foliaremote.data.protocol.CommandMessage
import com.minecraftmc22.foliaremote.data.protocol.ConfigMessage
import com.minecraftmc22.foliaremote.data.protocol.ConfigPatch
import com.minecraftmc22.foliaremote.data.protocol.LyricStylesMessage
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.data.protocol.OmniMessage
import com.minecraftmc22.foliaremote.data.protocol.PhoneLinesDto
import com.minecraftmc22.foliaremote.data.protocol.ThemeMessage
import com.minecraftmc22.foliaremote.data.protocol.DEFAULT_ACCENT
import com.minecraftmc22.foliaremote.data.protocol.parseHexColor
import com.minecraftmc22.foliaremote.data.protocol.QueueCoversMessage
import com.minecraftmc22.foliaremote.data.protocol.QueueItemDto
import com.minecraftmc22.foliaremote.data.protocol.QueueMessage
import com.minecraftmc22.foliaremote.data.protocol.ServerEvent
import com.minecraftmc22.foliaremote.data.protocol.SongDto
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.data.remote.RemoteRepository
import com.minecraftmc22.foliaremote.data.update.UpdateChecker
import com.minecraftmc22.foliaremote.data.update.UpdateInfo
import com.minecraftmc22.foliaremote.session.RemoteMediaSessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** 播放页 UI 状态。 */
data class PlayerUiState(
    val song: SongDto? = null,
    val playing: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    /** 电脑端给的原始封面地址（诊断用）。 */
    val coverUrl: String? = null,
    /** 经电脑端 /api/cover 代理后的地址；手机直接用这个加载，避免跨域与本地图。 */
    val coverProxyUrl: String? = null,
    val lyrics: List<LineDto> = emptyList(),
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
    private val repository: RemoteRepository

    private val _ui = MutableStateFlow(PlayerUiState())
    val ui: StateFlow<PlayerUiState> = _ui.asStateFlow()

    /** 配对过的电脑列表 + 当前用的那台。 */
    private val _app = MutableStateFlow(AppSettings())
    val app: StateFlow<AppSettings> = _app.asStateFlow()

    /** 电脑端当前的 SMTC 配置（手机改之前先读它）。 */
    private val _config = MutableStateFlow<ConfigMessage?>(null)
    val config: StateFlow<ConfigMessage?> = _config.asStateFlow()

    /** 电脑端的播放队列（手机「播放列表」页）。null 表示还没拿到。 */
    private val _queue = MutableStateFlow<QueueMessage?>(null)
    val queue: StateFlow<QueueMessage?> = _queue.asStateFlow()

    /** 队列左侧封面缩略图：键是队列位置，值是电脑端给的原始封面地址。 */
    private val _queueCovers = MutableStateFlow<Map<String, String>>(emptyMap())
    val queueCovers: StateFlow<Map<String, String>> = _queueCovers.asStateFlow()

    /** 在线搜索的最近一次结果（「在线搜索」对话框）。 */
    private val _omni = MutableStateFlow<OmniMessage?>(null)
    val omni: StateFlow<OmniMessage?> = _omni.asStateFlow()

    /** 电脑端歌词样式列表 + 当前值（播放页「歌词样式」选择）。 */
    private val _lyricStyles = MutableStateFlow<LyricStylesMessage?>(null)
    val lyricStyles: StateFlow<LyricStylesMessage?> = _lyricStyles.asStateFlow()

    /** 应用内更新（查版本、下载、安装）。 */
    private val _update = MutableStateFlow(UpdateState())
    val update: StateFlow<UpdateState> = _update.asStateFlow()

    private val _notice = MutableStateFlow<AppNotice?>(null)
    val notice: StateFlow<AppNotice?> = _notice.asStateFlow()

    /** 更新检查正在进行的协程：避免连点「检查更新」发一堆请求。 */
    private var updateJob: Job? = null
    /** 已经下好的更新包。权限没开时用户会点「重试」，没必要把 38MB 再下一遍。 */
    private var downloadedApk: File? = null

    val isPaired: Boolean get() = _app.value.servers.isNotEmpty()

    /** 最近一次服务器推送的 position 与本地时间，用于平滑插值。 */
    private var lastServerPosition = 0.0
    private var lastServerAtMs = 0L
    private var lastPlaying = false
    private var ticker: Job? = null
    private var coverJob: Job? = null
    private var currentCoverUrl: String? = null
    /** 正在为哪个封面地址加载（避免 1Hz 状态重复触发同一张图的请求）。 */
    private var coverJobUrl: String? = null
    /** 已经成功加载过的封面地址。 */
    private var loadedCoverKey: String? = null
    private var lastSessionTickMs = 0L

    init {
        repository = RemoteRepository(
            scope = viewModelScope,
            onEvent = ::onEvent,
            onConnection = { state ->
                _ui.value = _ui.value.copy(connection = state)
            },
        )
        // 媒体按钮（通知/锁屏）命令 → 发给电脑。
        RemoteMediaSessionService.commandHandler = { type, value -> sendCommand(type, value) }

        viewModelScope.launch {
            val stored = settings.settings.first()
            _app.value = stored
            stored.active?.let { server ->
                if (server.token.isNotBlank()) {
                    repository.configure(server.host, server.port, server.token, server.deviceName)
                    repository.connect()
                    RemoteMediaSessionService.start(getApplication())
                }
            }
            // 设置读出来之后再查更新：放在这里才不会因为「默认值是开、用户其实关了」而误查。
            if (stored.autoCheckUpdate) checkForUpdate(manual = false)
        }
        startTicker()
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
        val result = repository.pair(host, port, code, deviceName)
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
            repository.unpair(target) // 尽力通知电脑端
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
        _ui.value = PlayerUiState(connection = ConnectionState.Connecting)
        _config.value = null
        _queue.value = null
        _queueCovers.value = emptyMap()
        currentCoverUrl = null
        loadedCoverKey = null
        coverJob?.cancel()
        repository.configure(server.host, server.port, server.token, server.deviceName)
        repository.connect()
        RemoteMediaSessionService.start(getApplication())
    }

    fun disconnect() {
        repository.disconnect()
        _ui.value = PlayerUiState()
        _config.value = null
        _queue.value = null
        _queueCovers.value = emptyMap()
        RemoteMediaSessionService.stop(getApplication())
    }

    fun clearNotice() {
        _notice.value = null
    }

    // ------------------------------------------------------------------ 消息分流

    private fun onEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.Playback -> onState(event.message)
            is ServerEvent.Config -> {
                _config.value = event.config
                // 手机端的三行是否显示封面由电脑端的设置决定：配置一到就套上，不用等下次换歌。
                _ui.value = _ui.value.copy(phoneArtwork = event.config.options.phoneArtwork)
                updateMediaSession()
            }
            is ServerEvent.Queue -> {
                if (event.queue.version != _queue.value?.version) _queueCovers.value = emptyMap()
                _queue.value = event.queue
            }
            is ServerEvent.QueueCovers -> {
                if (event.covers.version == _queue.value?.version) {
                    _queueCovers.value = _queueCovers.value + event.covers.covers
                }
            }
            // 电脑端主窗口的穿透 / 置顶：以电脑端回的真值为准（它可能拒绝，Wayland 下置顶也会被忽略）。
            is ServerEvent.Window -> _ui.value = _ui.value.copy(
                windowControl = event.window.available,
                clickThrough = event.window.clickThrough,
                alwaysOnTop = event.window.alwaysOnTop,
            )
            is ServerEvent.Revoked -> onRevoked(event.reason)
            is ServerEvent.Theme -> onTheme(event.theme)
            is ServerEvent.Omni -> _omni.value = event.omni
            is ServerEvent.LyricStyles -> _lyricStyles.value = event.styles
            ServerEvent.Unknown -> Unit
        }
    }

    /**
     * 电脑端主题（模组 1.6.6+）：强调色跟着宿主换歌 / 切明暗变色。
     * 解析不了的值（oklch() 等）保持上一帧——「没说」不等于「用默认色」。
     */
    private fun onTheme(theme: ThemeMessage) {
        val accent = parseHexColor(theme.accent) ?: return
        _ui.value = _ui.value.copy(accentColor = accent)
    }

    /** 电脑端把本机从设备表里删掉了：清掉这台电脑的配对，回配对页。 */
    private fun onRevoked(reason: String) {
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
            repository.disconnect()
            val fallback = rest.firstOrNull()
            if (fallback != null) connectTo(fallback) else _ui.value = PlayerUiState()
        }
    }

    private fun onState(message: com.minecraftmc22.foliaremote.data.protocol.StateMessage) {
        // WebSocket/HTTP 回调在 OkHttp 线程，切主线程再写 UI 状态与 MediaSession。
        viewModelScope.launch(Dispatchers.Main) {
            // 电脑端每秒还会推一个 kind=position 的进度小包。它只带 position 与 state，
            // 拿它当全量状态会把歌曲、封面、歌词一起清空——界面就会在「正在播放」和
            // 「未在播放」之间反复跳，歌词也留不住。所以两种消息必须分开处理。
            if (message.kind == "position") applyPosition(message) else applyState(message)
        }
    }

    /** 进度小包：只推进进度与播放状态，其余字段（歌曲/封面/歌词）保持不动。 */
    private fun applyPosition(message: com.minecraftmc22.foliaremote.data.protocol.StateMessage) {
        lastServerPosition = message.position
        lastServerAtMs = System.currentTimeMillis()
        lastPlaying = message.state == "playing"
        _ui.value = _ui.value.copy(
            playing = lastPlaying,
            positionSec = message.position,
            // 时长也顺手接一下：切歌那一下的 state 里时长可能还是 0，进度包能把它补回来。
            // 0 当作「这次没说」，不要把已经拿到的时长覆盖成 0。
            durationSec = if (message.duration > 0) message.duration else _ui.value.durationSec,
            // 手机端三行可能含歌词 / 进度条片段，电脑端每秒会带一份新的；没带就保持原样。
            phone = message.phone ?: _ui.value.phone,
        )
        // 媒体会话的进度按秒更新就够了，没必要跟着 5Hz 的 UI ticker 反复重建。
        val now = System.currentTimeMillis()
        if (now - lastSessionTickMs >= 1000) {
            lastSessionTickMs = now
            updateMediaSession(positionOverride = message.position)
        }
    }

    /** 全量状态：歌曲、播放状态、时长、封面、歌词一起更新。 */
    private fun applyState(message: com.minecraftmc22.foliaremote.data.protocol.StateMessage) {
        val position = message.position
        lastServerPosition = position
        lastServerAtMs = System.currentTimeMillis()
        lastPlaying = message.state == "playing"
        currentCoverUrl = message.coverUrl

        val song = message.song
        val hasSong = song != null
        // 换歌的那一瞬间宿主还没解析出新歌的时长，state 里会是 0。同一首歌的时长不会突然变 0，
        // 所以这时候保留旧值（换歌了就清零，等进度包把新时长带回来）。
        val sameSong = song?.id != null && song.id == _ui.value.song?.id
        val duration = when {
            message.duration > 0 -> message.duration
            sameSong -> _ui.value.durationSec
            else -> 0.0
        }
        _ui.value = _ui.value.copy(
            song = song,
            playing = lastPlaying,
            positionSec = if (hasSong) position else 0.0,
            durationSec = if (hasSong) duration else 0.0,
            // 喜欢状态：电脑端说了才算（null = 旧模组没这字段，保持现状并记住「不支持」）。
            liked = message.liked ?: _ui.value.liked,
            likeSupported = _ui.value.likeSupported || message.liked != null,
            coverUrl = message.coverUrl,
            coverProxyUrl = message.coverUrl?.let { repository.coverUrl(it) },
            lyrics = if (hasSong) message.lyrics else emptyList(),
            coverBitmap = if (hasSong && _ui.value.coverUrl == message.coverUrl) _ui.value.coverBitmap else null,
            phone = message.phone,
        )

        // 封面异步加载（走电脑端代理），加载完更新 UI 与媒体通知。
        loadCover(if (hasSong) message.coverUrl else null)
        updateMediaSession()
    }

    // ------------------------------------------------------------------ SMTC 配置

    /** 打开设置页时拉一次；电脑端改了配置也会经 WS 主动推过来。 */
    fun reloadConfig() {
        viewModelScope.launch {
            val fetched = repository.fetchConfig()
            if (fetched != null && fetched.ok) {
                _config.value = ConfigMessage(layout = fetched.layout, options = fetched.options)
            }
        }
    }

    /** 提交改动。返回是否被接受；电脑端会回推一份归一化后的配置。 */
    suspend fun applyConfig(patch: ConfigPatch): Result<Unit> {
        val result = repository.postConfig(patch)
        if (result.isSuccess) {
            delay(150) // 等电脑端把归一化后的配置推回来
            reloadConfig()
        }
        return result
    }

    // ------------------------------------------------------------------ 播放

    /** 1Hz tick：playing 时本地插值推进 position，让进度条/歌词平滑。 */
    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(200)
                val state = _ui.value
                if (state.playing && state.durationSec > 0) {
                    val elapsed = (System.currentTimeMillis() - lastServerAtMs) / 1000.0
                    var next = lastServerPosition + elapsed
                    if (next >= state.durationSec) next = state.durationSec
                    _ui.value = state.copy(positionSec = next)
                    val now = System.currentTimeMillis()
                    if (now - lastSessionTickMs >= 1000) {
                        lastSessionTickMs = now
                        updateMediaSession(positionOverride = next)
                    }
                }
                // 后台看门狗：通知/锁屏全靠状态帧刷新，App 在后台时 Doze / 厂商省电会把
                // WebSocket 掐成「看着连着、实际收不到帧」的半死连接，通知就冻结在旧状态。
                // 这里在后台也持续巡检：超过 15 秒没收到任何帧就静默重连（不必等用户回前台）。
                if (_ui.value.connection is ConnectionState.Connected && lastServerAtMs > 0) {
                    val now = System.currentTimeMillis()
                    if (now - repository.lastMessageAtMs > STALE_THRESHOLD_MS &&
                        now - lastHealAtMs > HEAL_INTERVAL_MS
                    ) {
                        lastHealAtMs = now
                        _app.value.active?.let { active ->
                            repository.configure(active.host, active.port, active.token, active.deviceName)
                            repository.connect()
                        }
                    }
                }
            }
        }
    }

    /** 上次后台自愈重连的时间，防止看门狗每 200ms 都去撞一次连接。 */
    private var lastHealAtMs = 0L

    private fun loadCover(url: String?) {
        if (url.isNullOrBlank()) {
            coverJob?.cancel()
            coverJobUrl = null
            loadedCoverKey = null
            if (_ui.value.coverBitmap != null) _ui.value = _ui.value.copy(coverBitmap = null)
            return
        }
        if (loadedCoverKey == url) return
        if (coverJob?.isActive == true && coverJobUrl == url) return
        val proxyUrl = repository.coverUrl(url) ?: return
        coverJob?.cancel()
        coverJobUrl = url
        coverJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val request = ImageRequest.Builder(getApplication()).data(proxyUrl).build()
                val drawable = getApplication<Application>().imageLoader.execute(request).drawable
                val bitmap = when (drawable) {
                    is BitmapDrawable -> drawable.bitmap
                    else -> drawable?.toBitmap()
                }
                withContext(Dispatchers.Main) {
                    // 加载期间可能已经换歌了：只有当前歌曲的封面才写回 UI。
                    if (currentCoverUrl == url && bitmap != null) {
                        loadedCoverKey = url
                        _ui.value = _ui.value.copy(coverBitmap = bitmap, coverProxyUrl = proxyUrl)
                        updateMediaSession()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "cover load failed", e)
            }
        }
    }

    private fun updateMediaSession(positionOverride: Double? = null) {
        val state = _ui.value
        // 手机通知/锁屏的三行：电脑端编排好的优先，没有就退回歌曲原本的字段。
        // 这样「关掉手机端编排」与「模组还是旧版」落到同一个行为上，不需要两套判断。
        val phone = state.phone
        RemoteMediaSessionService.update(
            context = getApplication(),
            title = phone?.title?.ifBlank { null } ?: state.song?.title ?: "",
            artist = phone?.artist ?: state.song?.artist ?: "",
            album = phone?.album ?: state.song?.album ?: "",
            cover = if (state.phoneArtwork) state.coverBitmap else null,
            playing = state.playing,
            positionSec = positionOverride ?: state.positionSec,
            durationSec = state.durationSec,
        )
    }

    /** 发送控制命令（UI 按钮与媒体按钮共用）。 */
    fun sendCommand(type: String, value: Double? = null) {
        repository.sendCommand(
            CommandMessage(
                type = type,
                seconds = if (type == "seek") value else null,
                volume = if (type == "setVolume") value else null,
            )
        )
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
        _ui.value = _ui.value.copy(
            clickThrough = enabled,
            // 退出穿透时顺手取消置顶：置顶按钮只在穿透期间出现，留着它就是「关不掉的置顶」。
            alwaysOnTop = if (enabled) _ui.value.alwaysOnTop else false,
        )
        repository.sendCommand(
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
        _ui.value = _ui.value.copy(alwaysOnTop = enabled)
        repository.sendCommand(CommandMessage(type = "window", alwaysOnTop = enabled))
    }

    /**
     * 向电脑端要一份播放队列。打开「播放列表」页时调一次；
     * 之后队列变化（加歌/删歌/换歌）电脑端会自己推新的，不用反复轮询。
     */
    fun requestQueue() {
        repository.sendCommand(CommandMessage(type = "queue"))
    }

    /** 把电脑端给的封面地址拼成带 token 的代理 URL（列表缩略图用）。 */
    fun coverProxyUrl(url: String?): String? = repository.coverUrl(url?.ifBlank { null })

    /**
     * 点队列里的某一行 → 让电脑端播它。
     *
     * 带上 ref：电脑端会先核对那个位置上还是不是这首歌（队列可能刚被别处改过），
     * 不是就什么都不做，免得点 A 播成 B。
     */
    fun playQueueItem(item: QueueItemDto) {
        repository.sendCommand(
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
        repository.sendCommand(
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
        repository.sendCommand(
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
        repository.sendCommand(
            CommandMessage(type = "searchOnline", query = text, providerId = providerId?.ifBlank { null }),
        )
    }

    /** 播放 / 加入队列搜索结果里的一首（歌曲句柄留在电脑端，这里只回传 searchId + 序号）。 */
    fun playSearchResult(searchId: String, index: Int, enqueue: Boolean) {
        if (searchId.isBlank()) return
        repository.sendCommand(
            CommandMessage(type = "playSearch", searchId = searchId, index = index, enqueue = enqueue),
        )
    }

    /** 要一份电脑端歌词样式列表（打开「歌词样式」选择时调）。 */
    fun requestLyricStyles() {
        repository.sendCommand(CommandMessage(type = "lyricStyles"))
    }

    /** 切换电脑端歌词样式（宿主可视化模式）。 */
    fun setLyricStyle(id: String) {
        if (id.isBlank()) return
        repository.sendCommand(CommandMessage(type = "setLyricStyle", id = id))
    }

    /**
     * 回到前台：把状态对齐到电脑端现状。
     *
     * 后台期间（Doze 掐网、电脑端单方面断开）可能错过换歌；更糟的是「看着连着、实际早收不到帧」
     * 的半死连接——OkHttp 的 ping 要十几秒才判死，退避重连最长要等 30 秒，界面就一直停在旧歌上。
     * 所以回前台时：连接不健康就立即重连，健康也拉一次全量快照兜底。
     */
    fun onAppForeground() {
        val active = _app.value.active ?: return
        if (active.token.isBlank()) return
        when (_ui.value.connection) {
            is ConnectionState.Connected -> {
                val stale = System.currentTimeMillis() - repository.lastMessageAtMs > STALE_THRESHOLD_MS
                if (stale) {
                    repository.configure(active.host, active.port, active.token, active.deviceName)
                    repository.connect()
                } else {
                    repository.fetchSnapshot()
                }
            }
            is ConnectionState.Connecting -> Unit
            else -> {
                // 断着 / 上次失败：立即重连，别等退避计时器。
                repository.configure(active.host, active.port, active.token, active.deviceName)
                repository.connect()
                RemoteMediaSessionService.start(getApplication())
            }
        }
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
        updateJob?.cancel()
        ticker?.cancel()
        coverJob?.cancel()
        repository.disconnect()
        RemoteMediaSessionService.commandHandler = null
        super.onCleared()
    }

    companion object {
        private const val TAG = "RemoteViewModel"
        /** 「连接健康」的判定：超过这么久没收到任何帧就当半死，回前台时强制重连。 */
        private const val STALE_THRESHOLD_MS = 15_000L

        /** 看门狗重连的最小间隔：网络真断了也得给重连留够失败的余地。 */
        private const val HEAL_INTERVAL_MS = 10_000L
    }
}
