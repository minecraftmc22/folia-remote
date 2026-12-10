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
import com.minecraftmc22.foliaremote.data.local.SettingsStore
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
import kotlinx.coroutines.flow.first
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
    /** 当前连接目标：进程自恢复时用来判断「已经连着同一台」就不重复建连。 */
    private var activeServer: ServerEntry? = null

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

    /** 进入 Connecting 的时刻：系统掐网时 onOpen / onFailure 都可能不来，得自己超时重来。 */
    private var connectingSinceMs = 0L

    /** 上一帧到达的时间：用来记录「收帧空档」，区分「进程被冻结」和「网络断了」。 */
    private var lastFrameAtMs = 0L
    /** ViewModel 附加的事件观察者：引擎只消费播放相关事件，其余原样转发给它。 */
    @Volatile
    private var eventSink: ((ServerEvent) -> Unit)? = null

    /** 初始化（幂等）。要最先调：之后 repository / 命令桥才可用。 */
    fun ensure(context: Context) {
        if (initialized) return
        ConnectionLog.init(context)
        app = context.applicationContext as Application
        repository = RemoteRepository(
            scope = scope,
            onEvent = ::onEvent,
            onConnection = { state ->
                _snapshot.value = _snapshot.value.copy(connection = state)
                connectingSinceMs = if (state is ConnectionState.Connecting) System.currentTimeMillis() else 0L
                val label = when (state) {
                    is ConnectionState.Connected -> "已连接 ${state.host}:${state.port}"
                    is ConnectionState.Connecting -> "连接中"
                    is ConnectionState.Error -> "失败：${state.message}"
                    ConnectionState.Disconnected -> "已断开"
                }
                ConnectionLog.log("连接状态", label)
            },
        )
        // 媒体按钮（通知/锁屏）命令直接进引擎：ViewModel 回收后通知按钮依然能用。
        RemoteMediaSessionService.commandHandler = { type, value -> sendCommand(type, value) }
        ConnectionLog.log("引擎初始化", "")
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
        activeServer = server
        ConnectionLog.log("连接目标", server.displayName)
        _snapshot.value = Snapshot(connection = ConnectionState.Connecting)
        currentCoverUrl = null
        loadedCoverKey = null
        coverJob?.cancel()
        repository.configure(server.host, server.port, server.token, server.deviceName)
        repository.connect()
        KeepAliveScheduler.schedule(app)
        RemoteMediaSessionService.start(app)
    }

    /**
     * 进程被系统杀掉又拉起后，从本机设置读回上次用的电脑并接上。
     *
     * 这是 1.10.2 重构漏掉的一环：单例虽然不再随 Activity 生死，但它的初始化入口
     * 还挂在 ViewModel 上。前台服务靠 START_STICKY 重启时单例是全新的空壳，token 没读回来，
     * 连接只能等用户重新打开 App 才恢复。现在由 Application / Service 在进程启动时调这里。
     */
    fun restoreFromStorage() {
        if (!initialized) return
        scope.launch(Dispatchers.IO) {
            val server = SettingsStore(app).settings.first().active
            if (server != null && server.token.isNotBlank()) {
                ConnectionLog.log("进程自恢复", "读回 ${server.displayName}")
                restore(server)
            } else {
                ConnectionLog.log("进程自恢复", "本机没有已配对的电脑，停止保活")
                KeepAliveScheduler.cancel(app)
            }
        }
    }

    /** 幂等恢复：已经连着同一台（或正在连）就别再重建，避免 Application 和 ViewModel 打架。 */
    @Synchronized
    fun restore(server: ServerEntry) {
        if (!initialized) return
        val current = activeServer
        if (current?.id == server.id && current.token == server.token) {
            when (_snapshot.value.connection) {
                is ConnectionState.Connected, is ConnectionState.Connecting -> return
                else -> Unit
            }
        }
        connectTo(server)
    }

    /** 用户主动断开（取消全部配对）：这才允许把连接与通知一起收掉。 */
    fun disconnect() {
        activeServer = null
        ConnectionLog.log("用户断开", "停止保活闹钟")
        repository.disconnect()
        _snapshot.value = Snapshot()
        KeepAliveScheduler.cancel(app)
        RemoteMediaSessionService.stop(app)
    }

    /** 只重置快照（撤销配对且没有备用电脑时用），连接由调用方自己安排。 */
    fun reset() {
        activeServer = null
        _snapshot.value = Snapshot()
        KeepAliveScheduler.cancel(app)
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
        noteFrameGap()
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
     * 记录帧间隔。电脑端播放中会以 1Hz 发进度包，正常情况下不会有长空档；
     * 突然出现几十秒空档，要么进程被系统冻结（闹钟能救回来），要么网络真的断了（要重连）。
     * 只写诊断日志，不参与任何判定。
     */
    private fun noteFrameGap() {
        val now = System.currentTimeMillis()
        val prev = lastFrameAtMs
        lastFrameAtMs = now
        if (prev > 0 && now - prev >= FRAME_GAP_LOG_MS) {
            ConnectionLog.log("收帧空档", "距上一帧 ${(now - prev) / 1000} 秒")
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
            liked = state.liked,
            likeSupported = state.likeSupported,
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
                        // 建连要留一点时间，但系统掐网时 onOpen / onFailure 可能都不来，
                        // 卡在 Connecting 就再也不会自愈了：超时的强制重来。
                        is ConnectionState.Connecting -> {
                            if (connectingSinceMs > 0 && now - connectingSinceMs >= CONNECTING_TIMEOUT_MS) {
                                lastHealAtMs = now
                                connectingSinceMs = 0L
                                ConnectionLog.log("看门狗", "建连卡住，强制重连")
                                repository.forceReconnect()
                            }
                        }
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
            val text = repository.fetchSnapshotText()
            if (text == null) {
                ConnectionLog.log("看门狗探活", "HTTP 失败")
                return@launch
            }
            ConnectionLog.log("看门狗探活", "HTTP 成功")
            parseStateMessage(text)?.let { onEvent(ServerEvent.Playback(it)) }
            if (_snapshot.value.connection !is ConnectionState.Connected) {
                repository.forceReconnect()
            }
        }
    }

    /**
     * 保活闹钟响铃：唯一不依赖「本进程还在跑」的自愈入口。
     *
     * 先无条件拉一次 HTTP 快照把通知 / 锁屏刷到最新——即使 WS 被系统掐死且一时连不回来，
     * 状态也不会冻结；再按连接状态决定是重建半死连接还是无条件重连。
     */
    fun onKeepAlive(done: (() -> Unit)? = null) {
        if (!initialized) {
            done?.invoke()
            return
        }
        if (!repository.hasTarget() || repository.isManuallyStopped()) {
            ConnectionLog.log("保活闹钟", "未配对或已手动断开，取消闹钟")
            KeepAliveScheduler.cancel(app)
            done?.invoke()
            return
        }
        val state = _snapshot.value.connection
        val staleSec = (System.currentTimeMillis() - repository.lastMessageAtMs) / 1000
        ConnectionLog.log("保活闹钟", "conn=${state.javaClass.simpleName} 距上次收帧=${staleSec}s")
        scope.launch {
            try {
                val text = repository.fetchSnapshotText()
                if (text != null) {
                    parseStateMessage(text)?.let { onEvent(ServerEvent.Playback(it)) }
                    ConnectionLog.log("快照探活", "成功 ${text.length}B")
                } else {
                    ConnectionLog.log("快照探活", "失败（网络不可达 / 服务端未响应）")
                }
                when (_snapshot.value.connection) {
                    is ConnectionState.Connected -> {
                        // 连着但收不到帧：静默重建，别让通知停在旧歌上。
                        if (System.currentTimeMillis() - repository.lastMessageAtMs >= STALE_THRESHOLD_MS) {
                            ConnectionLog.log("保活自愈", "连着但半死，重建 WS")
                            repository.connect()
                        }
                    }
                    is ConnectionState.Connecting -> {
                        if (connectingSinceMs > 0 &&
                            System.currentTimeMillis() - connectingSinceMs >= CONNECTING_TIMEOUT_MS
                        ) {
                            ConnectionLog.log("保活自愈", "建连卡住，强制重连")
                            repository.forceReconnect()
                        }
                    }
                    else -> {
                        ConnectionLog.log("保活自愈", "断线，无条件重连")
                        repository.forceReconnect()
                    }
                }
            } catch (e: Exception) {
                ConnectionLog.log("保活异常", e.message.orEmpty())
            } finally {
                done?.invoke()
            }
        }
    }

    /**
     * 手动「刷新远程连接」：先用 HTTP 拉一份快照把界面救活，再强制重建 WebSocket。
     *
     * 和看门狗的分工：WS 半死（看着连着、收不到帧）时看门狗要等 15 秒才动手；
     * 用户主动点刷新，就把这一套立刻做一遍，不用干等。
     */
    fun refreshConnection() {
        if (!initialized || !repository.hasTarget() || repository.isManuallyStopped()) return
        ConnectionLog.log("手动刷新", "刷新远程连接")
        scope.launch {
            val text = repository.fetchSnapshotText()
            if (text != null) parseStateMessage(text)?.let { onEvent(ServerEvent.Playback(it)) }
            repository.forceReconnect()
        }
    }

    /**
     * 手动刷新播放队列：先要一份新队列；1.5 秒内一帧都没收到，说明连接半死，
     * 直接重建 WebSocket（重连后电脑端会自己补发 queue）。
     */
    fun refreshQueue() {
        if (!initialized || !repository.hasTarget() || repository.isManuallyStopped()) return
        ConnectionLog.log("手动刷新", "刷新播放队列")
        val before = repository.lastMessageAtMs
        sendCommand("queue")
        scope.launch {
            delay(QUEUE_REFRESH_WAIT_MS)
            if (repository.lastMessageAtMs == before) {
                ConnectionLog.log("手动刷新", "队列没回音，重建 WS")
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

    /** Connecting 卡住多久就强制重来：系统掐网时 WS 可能既不 open 也不失败。 */
    private const val CONNECTING_TIMEOUT_MS = 20_000L

    /** 帧间隔超过这个值就写一条诊断：正常是 1Hz 进度包，20 秒空档只可能是冻结或断网。 */
    private const val FRAME_GAP_LOG_MS = 20_000L

    /** 手动刷新队列等多久没回音就判定连接半死、重建 WS。 */
    private const val QUEUE_REFRESH_WAIT_MS = 1_500L

    private const val TAG = "PlaybackEngine"
}
