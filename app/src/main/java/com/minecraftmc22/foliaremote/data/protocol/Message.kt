package com.minecraftmc22.foliaremote.data.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 全局 JSON 解析器：忽略未知字段，容忍宿主以后加字段。 */
val RemoteJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

/** 歌曲 DTO（与电脑端 remote-bridge 推送的字段一致）。 */
@Serializable
data class SongDto(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
)

/** 逐词歌词。 */
@Serializable
data class WordDto(
    val text: String = "",
    @SerialName("startTime") val startTime: Double = 0.0,
    @SerialName("endTime") val endTime: Double = 0.0,
)

/** 一行歌词。`fullText` 是整行原文（可能带空格），`words` 用于逐词高亮。 */
@Serializable
data class LineDto(
    @SerialName("startTime") val startTime: Double = 0.0,
    @SerialName("endTime") val endTime: Double = 0.0,
    @SerialName("fullText") val fullText: String = "",
    val words: List<WordDto> = emptyList(),
)

/**
 * 服务器 -> 手机的消息。电脑端所有广播都是这一种形状（kind 区分）。
 * 字段全部可选 + 默认，容忍不同 kind 缺字段。
 */
@Serializable
data class StateMessage(
    val kind: String = "state",
    val song: SongDto? = null,
    val state: String = "stopped", // playing / paused / stopped
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val coverUrl: String? = null,
    val songId: String? = null,
    val lyrics: List<LineDto> = emptyList(),
    val seq: Int = 0,
    val at: Long = 0L,
)

/** 手机 -> 服务器的控制命令。 */
@Serializable
data class CommandMessage(
    val type: String,
    val seconds: Double? = null,
    val volume: Double? = null,
)

/** 配对响应。 */
@Serializable
data class PairResponse(
    val ok: Boolean = false,
    val token: String? = null,
    val tokenHash: String? = null,
    val error: String? = null,
)

/** 健康检查结果。 */
@Serializable
data class HealthResponse(val ok: Boolean = false, val service: String = "", val online: Int = 0)

/** 把一条 WS 文本解析成 StateMessage；失败返回 null。 */
fun parseStateMessage(text: String): StateMessage? = try {
    RemoteJson.decodeFromString<StateMessage>(text)
} catch (_: Exception) {
    null
}

/** 把命令序列化成 WS 文本。 */
fun encodeCommand(command: CommandMessage): String = RemoteJson.encodeToString(command)
