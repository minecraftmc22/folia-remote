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
    val coverUrl: String? = null,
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
            val position = message.position
            lastServerPosition = position
            lastServerAtMs = System.currentTimeMillis()
            lastPlaying = message.state == "playing"
            currentCoverUrl = message.coverUrl

            val song = message.song
            _ui.value = _ui.value.copy(
                song = song,
                playing = lastPlaying,
                positionSec = position,
                durationSec = message.duration,
                coverUrl = message.coverUrl,
                lyrics = message.lyrics,
            )

            // 封面异步加载（走电脑端代理），加载完更新 UI 与媒体通知。
            loadCover(message.coverUrl)
            updateMediaSession()
        }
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
                    updateMediaSession(positionOverride = next)
                }
            }
        }
    }

    private fun loadCover(url: String?) {
        if (url == null) {
            _ui.value = _ui.value.copy(coverBitmap = null)
            return
        }
        if (coverJob?.isActive == true && currentCoverUrl == url) return
        coverJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val proxyUrl = repository.coverUrl(url) ?: return@launch
                val request = ImageRequest.Builder(getApplication()).data(proxyUrl).build()
                val drawable = getApplication<Application>().imageLoader.execute(request).drawable
                val bitmap = when (drawable) {
                    is BitmapDrawable -> drawable.bitmap
                    else -> drawable?.toBitmap()
                }
                withContext(Dispatchers.Main) {
                    _ui.value = _ui.value.copy(coverBitmap = bitmap)
                    updateMediaSession()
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
