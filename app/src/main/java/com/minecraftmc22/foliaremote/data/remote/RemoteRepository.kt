package com.minecraftmc22.foliaremote.data.remote

import android.util.Log
import com.minecraftmc22.foliaremote.data.local.ServerEntry
import com.minecraftmc22.foliaremote.data.protocol.CommandMessage
import com.minecraftmc22.foliaremote.data.protocol.ConfigPatch
import com.minecraftmc22.foliaremote.data.protocol.ConfigResponse
import com.minecraftmc22.foliaremote.data.protocol.PairResponse
import com.minecraftmc22.foliaremote.data.protocol.RemoteJson
import com.minecraftmc22.foliaremote.data.protocol.ServerEvent
import com.minecraftmc22.foliaremote.data.protocol.StateMessage
import com.minecraftmc22.foliaremote.data.protocol.encodeCommand
import com.minecraftmc22.foliaremote.data.protocol.encodeConfigPatch
import com.minecraftmc22.foliaremote.data.protocol.parseServerEvent
import com.minecraftmc22.foliaremote.data.protocol.parseStateMessage
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** 连接状态。 */
sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val host: String, val port: Int) : ConnectionState
    data class Error(val message: String) : ConnectionState
}

/**
 * 手机侧遥控仓库：负责配对请求、WebSocket 长连接、命令发送与断线重连。
 * 收到的状态经 onState 回调交给 ViewModel；不在这里保存 UI 状态。
 */
class RemoteRepository(
    private val scope: CoroutineScope,
    private val onEvent: (ServerEvent) -> Unit,
    private val onConnection: (ConnectionState) -> Unit,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var host = ""
    private var port = 0
    private var token = ""
    private var deviceName = "Folia 遥控"
    private var manualStop = false
    private var backoffMs = 1000L
    /**
     * 连接代号。每次 connect/disconnect/openOnce 都自增；回调里比对代号，
     * 就能把旧 socket 迟到的 onFailure / onClosed 全部丢掉——否则 connect() 取消旧连接时
     * 那句 "Socket closed" 会把新连接的状态覆盖成「连接失败」，还会多排一次重连。
     */
    private var connectionGeneration = 0

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    /**
     * 最近一次收到服务器任何消息（WS 帧 / 连接成功）的时间。回前台时用它判断连接是不是
     * 「看着连着、实际早收不到帧」的半死状态（Doze 掐网、电脑端单方面断开都可能造成）。
     */
    var lastMessageAtMs: Long = 0L
        private set

    fun configure(host: String, port: Int, token: String, deviceName: String) {
        this.host = host
        this.port = port
        this.token = token
        this.deviceName = deviceName
    }

    /** 带 token 的 URL，WebSocket 走 /ws?token=。 */
    private val baseUrl: String get() = "http://$host:$port"

    private fun wsUrl(): String = "$baseUrl/ws?token=$token"

    /** 第一步配对：POST /api/pair {code, deviceName} → token。 */
    suspend fun pair(host: String, port: Int, code: String, deviceName: String): PairResponse = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("code", code)
            put("deviceName", deviceName)
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("http://$host:$port/api/pair")
            .post(body)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = RemoteJson.decodeFromString<PairResponse>(text)
                if (json.ok && json.token != null) {
                    this@RemoteRepository.host = host
                    this@RemoteRepository.port = port
                    this@RemoteRepository.token = json.token!!
                    this@RemoteRepository.deviceName = deviceName
                    json
                } else {
                    json.copy(error = json.error ?: "pair-failed")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "pair failed", e)
            PairResponse(ok = false, error = e.message ?: "network-error")
        }
    }

    /** 检查服务是否在线（不需要 token）。 */
    suspend fun health(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("http://$host:$port/api/health").build()
        try {
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    /** 建立 WebSocket 连接；断开后由回调触发指数退避重连，直到 disconnect。 */
    fun connect() {
        manualStop = false
        reconnectJob?.cancel()
        reconnectJob = null
        // 先让旧连接的所有回调失效，再取消它，避免它的收尾回调干扰新连接。
        connectionGeneration += 1
        webSocket?.cancel()
        webSocket = null
        if (token.isBlank() || host.isBlank()) {
            onConnection(ConnectionState.Error("未配对"))
            return
        }
        backoffMs = 1000L
        onConnection(ConnectionState.Connecting)
        openOnce()
    }

    /** 断线后安排一次重连。 */
    private fun scheduleReconnect() {
        if (manualStop) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val delayMs = backoffMs + Random.nextLong(-backoffMs / 5, backoffMs / 5 + 1)
            delay(delayMs.coerceAtLeast(200))
            backoffMs = (backoffMs * 2).coerceAtMost(30_000)
            if (!manualStop) {
                onConnection(ConnectionState.Connecting)
                openOnce()
            }
        }
    }

    /** 同步建连；断开/失败由回调安排重连。 */
    private fun openOnce() {
        val generation = ++connectionGeneration
        val request = Request.Builder().url(wsUrl()).build()
        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (generation != connectionGeneration) return
                backoffMs = 1000L
                _lastError.value = null
                lastMessageAtMs = System.currentTimeMillis()
                onConnection(ConnectionState.Connected(host, port))
                fetchSnapshot()
            }
            override fun onMessage(ws: WebSocket, text: String) {
                if (generation != connectionGeneration) return
                lastMessageAtMs = System.currentTimeMillis()
                onEvent(parseServerEvent(text))
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (generation != connectionGeneration) return
                Log.w(TAG, "ws failure", t)
                if (webSocket === ws) webSocket = null
                if (!manualStop) {
                    _lastError.value = t.message ?: "连接失败"
                    onConnection(ConnectionState.Error(t.message ?: "连接失败"))
                    scheduleReconnect()
                }
            }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (generation != connectionGeneration) return
                if (webSocket === ws) webSocket = null
                if (!manualStop) {
                    onConnection(ConnectionState.Disconnected)
                    scheduleReconnect()
                }
            }
        }
        webSocket = client.newWebSocket(request, listener)
    }

    /** 主动拉一次全量快照（HTTP，用 token）。 */
    fun fetchSnapshot() {
        scope.launch(Dispatchers.IO) {
            val request = Request.Builder().url("$baseUrl/api/snapshot?token=$token").build()
            try {
                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    parseStateMessage(text)?.let { onEvent(ServerEvent.Playback(it)) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "snapshot fetch failed", e)
            }
        }
    }

    /** 读电脑端的 SMTC 配置（手机设置页打开时调）。 */
    suspend fun fetchConfig(): ConfigResponse? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$baseUrl/api/settings?token=$token").build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val parsed = RemoteJson.decodeFromString<ConfigResponse>(text)
                if (parsed.ok) parsed else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "config fetch failed", e)
            null
        }
    }

    /** 把改动提交给电脑端；返回是否被接受（校验由宿主的设置层做）。 */
    suspend fun postConfig(patch: ConfigPatch): Result<Unit> = withContext(Dispatchers.IO) {
        val body = encodeConfigPatch(patch).toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("$baseUrl/api/settings?token=$token")
            .post(body)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val parsed = runCatching { RemoteJson.decodeFromString<ConfigResponse>(text) }.getOrNull()
                if (parsed?.ok == true) Result.success(Unit)
                else Result.failure(Exception(parsed?.error ?: "HTTP ${response.code}"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "config push failed", e)
            Result.failure(e)
        }
    }

    /** 发送控制命令。 */
    fun sendCommand(command: CommandMessage) {
        scope.launch(Dispatchers.IO) {
            val text = encodeCommand(command)
            // WS 存在不代表还能写：已经关闭/正在关闭时 send 会返回 false，这时退回 HTTP。
            val sent = webSocket?.send(text) ?: false
            if (sent) return@launch
            val body = RemoteJson.encodeToString(command).toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url("$baseUrl/api/command?token=$token")
                .post(body)
                .build()
            try {
                client.newCall(request).execute().use { }
            } catch (e: Exception) {
                Log.w(TAG, "command http failed", e)
            }
        }
    }

    /**
     * 取消配对时通知电脑端把本机从设备表里删掉（尽力而为：电脑关着/不在同一网络就跳过，
     * 本地记录该删还是要删）。
     */
    suspend fun unpair(server: ServerEntry) = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("http://${server.host}:${server.port}/api/unpair?token=${server.token}")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        try {
            client.newCall(request).execute().use { }
        } catch (e: Exception) {
            Log.w(TAG, "unpair notify failed", e)
        }
    }

    /** 封面代理 URL：让 Coil 通过本机服务器拿封面（避免跨域/本地图）。 */    fun coverUrl(remoteUrl: String?): String? = remoteUrl?.let {
        "$baseUrl/api/cover?token=$token&url=${java.net.URLEncoder.encode(it, "UTF-8")}"
    }

    fun disconnect() {
        manualStop = true
        reconnectJob?.cancel()
        reconnectJob = null
        connectionGeneration += 1
        webSocket?.close(1000, "bye")
        webSocket = null
        onConnection(ConnectionState.Disconnected)
    }

    companion object {
        private const val TAG = "RemoteRepository"
    }
}
