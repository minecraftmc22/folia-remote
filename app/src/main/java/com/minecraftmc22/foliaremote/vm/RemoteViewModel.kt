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
import com.minecraftmc22.foliaremote.data.local.RemoteSettings
import com.minecraftmc22.foliaremote.data.local.SettingsStore
import com.minecraftmc22.foliaremote.data.protocol.CommandMessage
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.data.protocol.SongDto
import com.minecraftmc22.foliaremote.data.protocol.StateMessage
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.data.remote.RemoteRepository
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
)

class RemoteViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = SettingsStore(app)
    private val repository: RemoteRepository

    private val _ui = MutableStateFlow(PlayerUiState())
    val ui: StateFlow<PlayerUiState> = _ui.asStateFlow()

    /** 是否已经配对过（有保存的 token）——决定启动进播放页还是配对页。 */
    private val _isPaired = MutableStateFlow(false)
    val isPaired: StateFlow<Boolean> = _isPaired.asStateFlow()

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
            onState = ::onState,
            onConnection = { state ->
                _ui.value = _ui.value.copy(connection = state)
            },
        )
        // 媒体按钮（通知/锁屏）命令 → 发给电脑。
        RemoteMediaSessionService.commandHandler = { type, value -> sendCommand(type, value) }

        viewModelScope.launch {
            val saved = settings.settings.first()
            _isPaired.value = saved.token.isNotBlank()
            if (saved.token.isNotBlank()) {
                repository.configure(saved.host, saved.port, saved.token, saved.deviceName)
                repository.connect()
                RemoteMediaSessionService.start(getApplication())
            }
        }
        startTicker()
    }

    /** 配对：校验 code → 拿 token → 保存 → 连接。返回是否成功。 */
    suspend fun pair(host: String, port: Int, code: String, deviceName: String): Result<Unit> = withContext(Dispatchers.IO) {
        val result = repository.pair(host, port, code, deviceName)
        if (result.ok && result.token != null) {
            settings.save(RemoteSettings(host, port, result.token!!, deviceName))
            withContext(Dispatchers.Main) {
                _isPaired.value = true
                repository.connect()
                RemoteMediaSessionService.start(getApplication())
            }
            Result.success(Unit)
        } else {
            Result.failure(Exception(result.error ?: "配对失败"))
        }
    }

    /** 用已保存的设置重新连接（App 重启后）。 */
    fun reconnect() {
        viewModelScope.launch {
            val saved = settings.settings.first()
            if (saved.token.isNotBlank()) {
                repository.configure(saved.host, saved.port, saved.token, saved.deviceName)
                repository.connect()
                RemoteMediaSessionService.start(getApplication())
            }
        }
    }

    private fun onState(message: StateMessage) {
        // WebSocket/HTTP 回调在 OkHttp 线程，切主线程再写 UI 状态与 MediaSession。
        viewModelScope.launch(Dispatchers.Main) {
            // 电脑端每秒还会推一个 kind=position 的进度小包。它只带 position 与 state，
            // 拿它当全量状态会把歌曲、封面、歌词一起清空——界面就会在「正在播放」和
            // 「未在播放」之间反复跳，歌词也留不住。所以两种消息必须分开处理。
            if (message.kind == "position") applyPosition(message) else applyState(message)
        }
    }

    /** 进度小包：只推进进度与播放状态，其余字段（歌曲/封面/歌词）保持不动。 */
    private fun applyPosition(message: StateMessage) {
        lastServerPosition = message.position
        lastServerAtMs = System.currentTimeMillis()
        lastPlaying = message.state == "playing"
        _ui.value = _ui.value.copy(
            playing = lastPlaying,
            positionSec = message.position,
        )
        // 媒体会话的进度按秒更新就够了，没必要跟着 5Hz 的 UI ticker 反复重建。
        val now = System.currentTimeMillis()
        if (now - lastSessionTickMs >= 1000) {
            lastSessionTickMs = now
            updateMediaSession(positionOverride = message.position)
        }
    }

    /** 全量状态：歌曲、播放状态、时长、封面、歌词一起更新。 */
    private fun applyState(message: StateMessage) {
        val position = message.position
        lastServerPosition = position
        lastServerAtMs = System.currentTimeMillis()
        lastPlaying = message.state == "playing"
        currentCoverUrl = message.coverUrl

        val song = message.song
        val hasSong = song != null
        _ui.value = _ui.value.copy(
            song = song,
            playing = lastPlaying,
            positionSec = if (hasSong) position else 0.0,
            durationSec = if (hasSong) message.duration else 0.0,
            coverUrl = message.coverUrl,
            coverProxyUrl = message.coverUrl?.let { repository.coverUrl(it) },
            lyrics = if (hasSong) message.lyrics else emptyList(),
            coverBitmap = if (hasSong && _ui.value.coverUrl == message.coverUrl) _ui.value.coverBitmap else null,
        )

        // 封面异步加载（走电脑端代理），加载完更新 UI 与媒体通知。
        loadCover(if (hasSong) message.coverUrl else null)
        updateMediaSession()
    }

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
            }
        }
    }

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
        RemoteMediaSessionService.update(
            context = getApplication(),
            title = state.song?.title ?: "",
            artist = state.song?.artist ?: "",
            album = state.song?.album ?: "",
            cover = state.coverBitmap,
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

    fun disconnect() {
        repository.disconnect()
        _isPaired.value = false
        _ui.value = PlayerUiState()
    }

    override fun onCleared() {
        ticker?.cancel()
        coverJob?.cancel()
        repository.disconnect()
        RemoteMediaSessionService.commandHandler = null
        super.onCleared()
    }

    companion object {
        private const val TAG = "RemoteViewModel"
    }
}
