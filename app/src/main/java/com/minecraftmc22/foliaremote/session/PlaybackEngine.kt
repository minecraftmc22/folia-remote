package com.minecraftmc22.foliaremote.session

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import com.minecraftmc22.foliaremote.data.local.ServerEntry
import com.minecraftmc22.foliaremote.data.protocol.CommandMessage
import com.minecraftmc22.foliaremote.data.protocol.DEFAULT_ACCENT
import com.minecraftmc22.foliaremote.data.protocol.LineDto
import com.minecraftmc22.foliaremote.data.protocol.PhoneLinesDto
import com.minecraftmc22.foliaremote.data.protocol.ServerEvent
import com.minecraftmc22.foliaremote.data.protocol.SongDto
import com.minecraftmc22.foliaremote.data.protocol.ThemeMessage
import com.minecraftmc22.foliaremote.data.protocol.parseHexColor
import com.minecraftmc22.foliaremote.data.protocol.parseStateMessage
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.data.remote.RemoteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 播放连接的进程级单例。
 *
 * 为什么不放在 ViewModel 里：连接、后台看门狗、通知刷新原先全挂在 Activity 的
 * viewModelScope 上。App 一放后台，国产 ROM 经常直接回收 Activity——onCleared 会
 * 断开连接、取消看门狗、清掉媒体按钮回调，而前台服务和常驻通知还在，通知就永远
 * 冻结在旧歌上，直到用户回前台重建 ViewModel 才刷新。挪进单例后这整条链路不再
 * 随任何 Activity / ViewModel 生死，通知在后台照常换歌。
 *
 * 这里只管「播放快照」（歌 / 进度 / 封面 / 歌词 / 连接状态 / 通知）；设置、队列、
 * 配置等 UI 状态仍归 ViewModel。快照经 [snapshot] 给 UI 合成用。
 */
object PlaybackEngine {

    /** 播放页 UI 里与电脑端播放直接相关的字段。 */
    data class Snapshot(
        val song: SongDto? = null,
        val playing: Boolean = false,
        val positionSec: Double = 0.0,
        val durationSec: Double = 0.0,
        /** 电脑端给的原始封面地址（诊断用）。 */
        val coverUrl: String? = null,
        /** 经电脑端 /api/cover 代理后的地址。 */
        val coverProxyUrl: String? = null,
        val lyrics: List<LineDto> = emptyList(),
        val connection: ConnectionState = ConnectionState.Disconnected,
        val coverBitmap: Bitmap? = null,
        /** 电脑端编排好的手机端三行；null 表示退回歌曲原本的三行。 */
        val phone: PhoneLinesDto? = null,
        /** 手机通知/锁屏是否显示封面（来自电脑端的手机端设置）。 */
        val phoneArtwork: Boolean = true,
        /** 电脑端强调色（ARGB）：模组 1.6.6 起随 kind:theme 下发。 */
        val accentColor: Long = DEFAULT_ACCENT,
        /** 当前这首是否被喜欢（模组 1.7.0 起随 state 下发）。 */
        val liked: Boolean = false,
        /** 电脑端支持「喜欢」吗：旧模组不下发 liked 字段，这时不显示红心按钮。 */
        val likeSupported: Boolean = false,
    )

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    private lateinit var app: Application
    private var initialized = false

    lateinit var repository: RemoteRepository
        private set

    /** 进程级作用域：不挂在任何 Activity / ViewModel 上，后台被回收也照常跑。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 最近一次服务器推送的 position 与本地时间，用于平滑插值。 */
    private var lastServerPosition = 0.0
    private var lastServerAtMs = 0L
    private var lastPlaying = false
    private var ticker: Job? = null
    private var coverJob: Job? = null
    /** 后台断线自愈的 HTTP 探活：避免同一时刻堆起一串请求。 */
    private var probeJob: Job? = null
    private var currentCoverUrl: String? = null
    /** 正在为哪个封面地址加载（避免 1Hz 状态重复触发同一张图的请求）。 */
    private var coverJobUrl: String? = null
    /** 已经成功加载过的封面地址。 */
    private var loadedCoverKey: String? = null
    private var lastSessionTickMs = 0L

    /** 上次后台自愈重连的时间，防止看门狗每 200ms 都去撞一次连接。 */
    private var lastHealAtMs = 0L

    /** ViewModel 附加的事件观察者：引擎只消费播放相关事件，其余原样转发给它。 */
    @Volatile
    private var eventSink: ((ServerEvent) -> Unit)? = null

    /** 初始化（幂等）。要最先调：之后 repository / 命令桥才可用。 */
    fun ensure(context: Context) {
        if (initialized) return
        app = context.applicationContext as Application
        repository = RemoteRepository(
            scope = scope,
            onEvent = ::onEvent,
            onConnection = { state -> _snapshot.value = _snapshot.value.copy(connection = state) },
        )
        // 媒体按钮（通知/锁屏）命令直接进引擎：ViewModel 回收后通知按钮依然能用。
        RemoteMediaSessionService.commandHandler = { type, value -> sendCommand(type, value) }
        startTicker()
        initialized = true
    }

    /** ViewModel 挂上来：接收引擎不消费的转发事件（队列 / 配置 / 撤销配对等）。 */
    fun attach(sink: (ServerEvent) -> Unit) {
        eventSink = sink
    }

    /** ViewModel 清掉时摘除自己；连接与通知刷新照常运行。 */
    fun detach(sink: (ServerEvent) -> Unit) {
        if (eventSink === sink) eventSink = null
    }

    // ------------------------------------------------------------------ 连接

    /** 连一台电脑：重置播放快照 → 配置并连 → 起前台服务。 */
    fun connectTo(server: ServerEntry) {
        _snapshot.value = Snapshot(connection = ConnectionState.Connecting)
        currentCoverUrl = null
        loadedCoverKey = null
        coverJob?.cancel()
        repository.configure(server.host, server.port, server.token, server.deviceName)
        repository.connect()
        RemoteMediaSessionService.start(app)
    }

    /** 用户主动断开（取消全部配对）：这才允许把连接与通知一起收掉。 */
    fun disconnect() {
        repository.disconnect()
        _snapshot.value = Snapshot()
        RemoteMediaSessionService.stop(app)
    }

    /** 只重置快照（撤销配对且没有备用电脑时用），连接由调用方自己安排。 */
    fun reset() {
        _snapshot.value = Snapshot()
    }

    /**
     * 回到前台：把状态对齐到电脑端现状。连接/看门狗已经常驻单例，正常情况下后台
     * 早就换好歌了；这里兜底「单例刚被极端省电冻过」的场景。
     */
    fun onAppForeground() {
        when (_snapshot.value.connection) {
            is ConnectionState.Connected -> {
                val stale = System.currentTimeMillis() - repository.lastMessageAtMs > STALE_THRESHOLD_MS
                if (stale) repository.connect() else repository.fetchSnapshot()
            }
            is ConnectionState.Connecting -> Unit
            else -> {
                // 断着 / 上次失败：立即重连，别等退避计时器。
                repository.connect()
            }
        }
    }

    // ------------------------------------------------------------------ 命令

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

    /** 透传（带 indexes / version 等额外字段的命令由 ViewModel 组装好发进来）。 */
    fun send(command: CommandMessage) = repository.sendCommand(command)

    /** 封面代理 URL：让 Coil 通过本机服务器拿封面（避免跨域/本地图）。 */
    fun coverProxyUrl(url: String?): String? = repository.coverUrl(url?.ifBlank { null })

    // ------------------------------------------------------------------ 事件

    private fun onEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.Playback -> onState(event.message)
            is ServerEvent.Theme -> onTheme(event.theme)
            is ServerEvent.Config -> {
                // 手机端的三行是否显示封面由电脑端的设置决定：配置一到就套上，不用等下次换歌。
                _snapshot.value = _snapshot.value.copy(phoneArtwork = event.config.options.phoneArtwork)
                updateMediaSession()
                eventSink?.invoke(event)
            }
            else -> eventSink?.invoke(event)
        }
    }

    /**
     * 电脑端主题（模组 1.6.6+）：强调色跟着宿主换歌 / 切明暗变色。
     * 解析不了的值（oklch() 等）保持上一帧——「没说」不等于「用默认色」。
     */
    private fun onTheme(theme: ThemeMessage) {
        val accent = parseHexColor(theme.accent) ?: return
        _snapshot.value = _snapshot.value.copy(accentColor = accent)
    }

    private fun onState(message: com.minecraftmc22.foliaremote.data.protocol.StateMessage) {
        // StateFlow 本身线程安全，直接在 OkHttp 回调线程写即可；不再依赖任何主线程调度。
        if (message.kind == "position") applyPosition(message) else applyState(message)
    }

    /** 进度小包：只推进进度与播放状态，其余字段（歌曲/封面/歌词）保持不动。 */
    private fun applyPosition(message: com.minecraftmc22.foliaremote.data.protocol.StateMessage) {
        lastServerPosition = message.position
        lastServerAtMs = System.currentTimeMillis()
        lastPlaying = message.state == "playing"
        _snapshot.value = _snapshot.value.copy(
            playing = lastPlaying,
            positionSec = message.position,
            // 时长也顺手接一下：切歌那一下的 state 里时长可能还是 0，进度包能把它补回来。
            // 0 当作「这次没说」，不要把已经拿到的时长覆盖成 0。
            durationSec = if (message.duration > 0) message.duration else _snapshot.value.durationSec,
            // 手机端三行可能含歌词 / 进度条片段，电脑端每秒会带一份新的；没带就保持原样。
            phone = message.phone ?: _snapshot.value.phone,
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
        val sameSong = song?.id != null && song.id == _snapshot.value.song?.id
        val duration = when {
            message.duration > 0 -> message.duration
            sameSong -> _snapshot.value.durationSec
            else -> 0.0
        }
        _snapshot.value = _snapshot.value.copy(
            song = song,
            playing = lastPlaying,
            positionSec = if (hasSong) position else 0.0,
            durationSec = if (hasSong) duration else 0.0,
            // 喜欢状态：电脑端说了才算（null = 旧模组没这字段，保持现状并记住「不支持」）。
            liked = message.liked ?: _snapshot.value.liked,
            likeSupported = _snapshot.value.likeSupported || message.liked != null,
            coverUrl = message.coverUrl,
            coverProxyUrl = message.coverUrl?.let { repository.coverUrl(it) },
            lyrics = if (hasSong) message.lyrics else emptyList(),
            coverBitmap = if (hasSong && _snapshot.value.coverUrl == message.coverUrl) _snapshot.value.coverBitmap else null,
            phone = message.phone,
        )

        // 封面异步加载（走电脑端代理），加载完更新 UI 与媒体通知。
        loadCover(if (hasSong) message.coverUrl else null)
        updateMediaSession()
    }

    private fun loadCover(url: String?) {
        if (url.isNullOrBlank()) {
            coverJob?.cancel()
            coverJobUrl = null
            loadedCoverKey = null
            if (_snapshot.value.coverBitmap != null) _snapshot.value = _snapshot.value.copy(coverBitmap = null)
            return
        }
        if (loadedCoverKey == url) return
        if (coverJob?.isActive == true && coverJobUrl == url) return
        val proxyUrl = repository.coverUrl(url) ?: return
        coverJob?.cancel()
        coverJobUrl = url
        coverJob = scope.launch(Dispatchers.IO) {
            try {
                val request = ImageRequest.Builder(app).data(proxyUrl).build()
                val drawable = app.imageLoader.execute(request).drawable
                val bitmap = when (drawable) {
                    is BitmapDrawable -> drawable.bitmap
                    else -> drawable?.toBitmap()
                }
                // 加载期间可能已经换歌了：只有当前歌曲的封面才写回。
                if (currentCoverUrl == url && bitmap != null) {
                    loadedCoverKey = url
                    _snapshot.value = _snapshot.value.copy(coverBitmap = bitmap, coverProxyUrl = proxyUrl)
                    updateMediaSession()
                }
            } catch (e: Exception) {
                Log.w(TAG, "cover load failed", e)
            }
        }
    }

    private fun updateMediaSession(positionOverride: Double? = null) {
        val state = _snapshot.value
        // 手机通知/锁屏的三行：电脑端编排好的优先，没有就退回歌曲原本的字段。
        val phone = state.phone
        RemoteMediaSessionService.update(
            context = app,
            title = phone?.title?.ifBlank { null } ?: state.song?.title ?: "",
            artist = phone?.artist ?: state.song?.artist ?: "",
            album = phone?.album ?: state.song?.album ?: "",
            cover = if (state.phoneArtwork) state.coverBitmap else null,
            playing = state.playing,
            positionSec = positionOverride ?: state.positionSec,
            durationSec = state.durationSec,
        )
    }

    /** 5Hz tick：playing 时本地插值推进 position + 后台看门狗。常驻单例，后台照跑。 */
    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(200)
                val now = System.currentTimeMillis()
                val state = _snapshot.value
                if (state.playing && state.durationSec > 0) {
                    val elapsed = (now - lastServerAtMs) / 1000.0
                    var next = lastServerPosition + elapsed
                    if (next >= state.durationSec) next = state.durationSec
                    _snapshot.value = state.copy(positionSec = next)
                    if (now - lastSessionTickMs >= 1000) {
                        lastSessionTickMs = now
                        updateMediaSession(positionOverride = next)
                    }
                }
                // 后台看门狗：两种情况都要在后台自己恢复，不能等用户打开 App。
                // ① 连着但半死（Doze 掐成收不到帧）→ 静默重连，通知继续跟着换歌；
                // ② 已经断线（OkHttp 心跳超时 / 系统掐网）→ HTTP 探活，网络一通就无条件重连。
                //    原先断线只靠 scheduleReconnect 的指数退避协程，后台省电把它挂住就永远连不回来，
                //    电脑端面板也一直显示「设备已离线」。
                if (repository.hasTarget() && !repository.isManuallyStopped() &&
                    now - lastHealAtMs >= HEAL_INTERVAL_MS
                ) {
                    when (_snapshot.value.connection) {
                        is ConnectionState.Connected -> {
                            // 连着但收不到帧：静默重连，通知继续跟着换歌。
                            if (now - repository.lastMessageAtMs >= STALE_THRESHOLD_MS) {
                                lastHealAtMs = now
                                repository.connect()
                            }
                        }
                        // Connecting 要留给建连一点时间，别在启动那一下就把它打断重来。
                        is ConnectionState.Connecting -> Unit
                        else -> {
                            // Error / Disconnected：HTTP 探活，网络一通就无条件重连。
                            lastHealAtMs = now
                            healProbe()
                        }
                    }
                }
            }
        }
    }

    /**
     * 断线自愈：先走一次 HTTP 探活。WS 被掐不代表网络不通（系统省电常只掐长连接），
     * HTTP 通了就把快照喂给状态机刷新通知，再无条件重连 WS，不必等指数退避。
     */
    private fun healProbe() {
        if (probeJob?.isActive == true) return
        probeJob = scope.launch {
            if (repository.isManuallyStopped()) return@launch
            val text = repository.fetchSnapshotText() ?: return@launch
            parseStateMessage(text)?.let { onEvent(ServerEvent.Playback(it)) }
            if (_snapshot.value.connection !is ConnectionState.Connected) {
                repository.forceReconnect()
            }
        }
    }

    /** 屏幕点亮 / 解锁 / 网络变化：立刻做一次自愈检查，不必等下一个 tick。 */
    fun onWake() {
        if (!initialized || !repository.hasTarget() || repository.isManuallyStopped()) return
        if (_snapshot.value.connection is ConnectionState.Connected) {
            if (System.currentTimeMillis() - repository.lastMessageAtMs >= STALE_THRESHOLD_MS) {
                repository.connect()
            }
        } else {
            healProbe()
        }
    }

    // ------------------------------------------------------------------ 常量

    /** 「连接健康」的判定：超过这么久没收到任何帧就当半死，立即重连。 */
    private const val STALE_THRESHOLD_MS = 15_000L

    /** 看门狗重连的最小间隔：网络真断了也得给重连留够失败的余地。 */
    private const val HEAL_INTERVAL_MS = 10_000L

    private const val TAG = "PlaybackEngine"
}
