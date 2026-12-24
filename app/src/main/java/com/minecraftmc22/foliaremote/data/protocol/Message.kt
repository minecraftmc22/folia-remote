package com.minecraftmc22.foliaremote.data.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 全局 JSON 解析器：忽略未知字段，容忍宿主以后加字段。 */
val RemoteJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

/**
 * 命令编码器：在 [RemoteJson] 基础上省略值为 null 的可选字段。
 *
 * 电脑端把「字段存在」当成「这次带了该参数」来判断（例如 together.create 的 maxMembers、
 * together.playback 的 position）：如果发成 `null`，会被 Number(null)=0 当成有效值。
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private val CommandJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
    explicitNulls = false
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
    /** 译文（电脑端从宿主的翻译轨/替代文本里取）。没有译文时是空串。 */
    val translation: String = "",
)

/** 播放队列里的一首。字段名压到一个字母，队列几百条时不至于顶到 rpc 上限。 */
@Serializable
data class QueueItemDto(
    @SerialName("i") val index: Int = 0,
    @SerialName("t") val title: String = "",
    @SerialName("a") val artist: String = "",
    /** 电脑端给的歌曲句柄：点歌时带回去，宿主会先核对那个位置上还是不是这首歌。 */
    @SerialName("r") val ref: String = "",
)

/**
 * 手机端的三行。电脑端用模组的片段引擎算好后随状态下发（state 与 position 都带），
 * 手机只负责显示——拼装规则只有一份，两边不会不一致。
 *
 * 字段是 `null`（旧版模组 / 关掉了「手机端按编排显示三行」）时，手机退回歌曲原本的三行。
 */
@Serializable
data class PhoneLinesDto(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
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
    /** 当前这首是否被喜欢（模组 1.7.0 起）。null 表示电脑端没说（旧模组），手机就不显示红心。 */
    val liked: Boolean? = null,
    val coverUrl: String? = null,
    val songId: String? = null,
    val lyrics: List<LineDto> = emptyList(),
    /** 手机通知/锁屏要显示的三行（电脑端编排好的）。 */
    val phone: PhoneLinesDto? = null,
    val seq: Int = 0,
    val at: Long = 0L,
)

/** 手机 -> 服务器的控制命令。 */
@Serializable
data class CommandMessage(
    val type: String,
    val seconds: Double? = null,
    val volume: Double? = null,
    /** `playItem` 用：队列里的第几条。 */
    val index: Int? = null,
    /** `playItem` 用：那一行当时的歌曲句柄（电脑端据此判断队列有没有变）。 */
    val ref: String? = null,
    /** `window` 用：电脑端主窗口是否鼠标穿透。 */
    val clickThrough: Boolean? = null,
    /** `window` 用：电脑端主窗口是否置顶。 */
    val alwaysOnTop: Boolean? = null,
    /** `removeQueue` 用：要删掉的那些队列位置。 */
    val indexes: List<Int>? = null,
    /** `moveQueue` 用：被拖动的那一首在队列里的位置。 */
    val from: Int? = null,
    /** `moveQueue` 用：拖动到的目标位置。 */
    val to: Int? = null,
    /** `removeQueue` / `moveQueue` 用：手机看到的队列版本（电脑端核对，变了就整体拒绝）。 */
    val version: String? = null,
    /** `queuePage` 用：从队列的第几条开始要（= 手机上已经加载的条数）。 */
    val offset: Int? = null,
    /** `queuePage` 用：这一批最多要几条（不传按电脑端的一次 500 条）。 */
    val limit: Int? = null,
    /** `searchOnline` 用：搜索词。 */
    val query: String? = null,
    /** `searchOnline` 用：指定在线音源（留空用电脑端当前选中的）。 */
    val providerId: String? = null,
    /** `playSearch` 用：对应那次搜索结果的句柄。 */
    val searchId: String? = null,
    /** `playSearch` 用：结果里的第几首；`enqueue=true` 时是加入队列而不是直接播。 */
    val enqueue: Boolean? = null,
    /** `setLyricStyle` 用：电脑端歌词样式（宿主可视化模式）的 id。 */
    val id: String? = null,
    /** 一起听：房间号 / 邀请留言 / 房间密码。 */
    val code: String? = null,
    val message: String? = null,
    val password: String? = null,
    /** 一起听：创建房间的标题、是否公开、人数上限。 */
    val title: String? = null,
    val isPublic: Boolean? = null,
    val maxMembers: Int? = null,
    /** 一起听：聊天正文。 */
    val text: String? = null,
    /** 一起听播放控制：动作（play/pause/seek/next/previous/loop/shuffle）与循环模式。 */
    val action: String? = null,
    val mode: String? = null,
    /** 一起听队列项 id / 移动目标位置 / 取消收藏的 songKey / 收藏的规范歌曲。 */
    val itemId: String? = null,
    val toIndex: Int? = null,
    val songKey: String? = null,
    val song: TogetherSongDto? = null,
    /**
     * 一起听命令的 `position`：`together.queueAdd` 是 "end"/"next"，`together.playback` 的 seek 是秒数。
     * 同一个 JSON 键承载两种类型，所以用 JsonElement，避免拆成两个同名字段。
     */
    val position: JsonElement? = null,
)

/**
 * 电脑端主窗口的两个开关（`kind` 固定是 "window"）。
 *
 * `available` 是电脑端模组能否碰到宿主窗口：老版本模组、浏览器里跑的 Folia、或者宿主没暴露
 * 窗口桥时是 false，手机端据此把两个按钮藏起来，而不是给了按钮点下去没反应。
 */
@Serializable
data class WindowMessage(
    val kind: String = "window",
    val available: Boolean = false,
    val clickThrough: Boolean = false,
    val alwaysOnTop: Boolean = false,
    val at: Long = 0L,
)

/**
 * 电脑端主题（`kind` 固定是 "theme"，模组 1.6.6 起）。手机端「主题跟随」：
 * 值来自宿主契约注入的 --folium-accent / --folium-primary / --folium-bg，随歌换主题。
 * 字段是 CSS 颜色串（通常是 #RRGGBB），解析不了的保持手机默认配色。
 */
@Serializable
data class ThemeMessage(
    val kind: String = "theme",
    val accent: String = "",
    val primary: String = "",
    val bg: String = "",
    val at: Long = 0L,
)

/** 电脑端推来的播放队列（`kind` 固定是 "queue"）。 */
@Serializable
data class QueueMessage(
    val kind: String = "queue",
    val items: List<QueueItemDto> = emptyList(),
    /** 队列总长（可能大于 items：手机上最多显示前 500 条）。 */
    val length: Int = 0,
    /** 当前播放的那首在队列里的位置；-1 表示不在队列里。 */
    val currentIndex: Int = -1,
    /** 队列来源：queue / fm / stage。 */
    val queueKind: String = "queue",
    val version: String = "",
    val at: Long = 0L,
)

/** 队列左侧的封面表（`kind` 固定是 "queueCovers"），键是队列里的位置。 */
@Serializable
data class QueueCoversMessage(
    val kind: String = "queueCovers",
    val version: String = "",
    val covers: Map<String, String> = emptyMap(),
    val at: Long = 0L,
)

/**
 * 播放列表的下一批（`kind` 固定是 "queuePage"，模组 1.8.2+ 起）。
 *
 * 队列一次给 500 首，滑到末尾再要下一批 500 首。`offset` 是这批的起始位置，
 * `items` 里的 `i` 仍然是队列里的绝对位置，所以可以直接接在已有的列表后面。
 * `version` 必须和手上的队列版本一致——队列刚被别处改过时这一页是过期的，不能拼进去。
 */
@Serializable
data class QueuePageMessage(
    val kind: String = "queuePage",
    val version: String = "",
    @SerialName("offset") val offset: Int = 0,
    val items: List<QueueItemDto> = emptyList(),
    val length: Int = 0,
    val at: Long = 0L,
)

/** 电脑端的一个在线音源（宿主 Omni，模组 1.7.0 起）。 */
@Serializable
data class OmniProviderDto(
    @SerialName("id") val id: String = "",
    @SerialName("label") val label: String = "",
    val selected: Boolean = false,
)

/** 在线搜索结果里的一首。字段压成一个字母（与队列同一套约定）。 */
@Serializable
data class OmniSongDto(
    @SerialName("i") val index: Int = 0,
    @SerialName("t") val title: String = "",
    @SerialName("a") val artist: String = "",
    @SerialName("r") val album: String = "",
    /** 封面地址；电脑端从宿主 Omni 描述里取，手机只用它拼代理地址。 */
    @SerialName("c") val cover: String = "",
)

/**
 * 在线搜索的应答（`kind` 固定是 "omni"，模组 1.7.0 起）。
 * 播放/加队列要拿 `searchId + index` 发 `playSearch`——歌曲句柄留在电脑端，手机只拿到展示字段。
 * 旧模组 / 宿主没有 Omni（Folium 1.7 之前）时 `error = "omni-unavailable"`。
 */
@Serializable
data class OmniMessage(
    val kind: String = "omni",
    val searchId: String = "",
    val query: String = "",
    val providers: List<OmniProviderDto> = emptyList(),
    val results: List<OmniSongDto> = emptyList(),
    val hasMore: Boolean = false,
    val error: String = "",
    val at: Long = 0L,
)

/** 电脑端的一个歌词样式（宿主可视化/歌词动画模式）。 */
@Serializable
data class LyricStyleDto(
    val id: String = "",
    val label: String = "",
    val kind: String = "",
)

/** 电脑端歌词样式列表 + 当前值（`kind` 固定是 "lyricStyles"，模组 1.7.0 起）。 */
@Serializable
data class LyricStylesMessage(
    val kind: String = "lyricStyles",
    /** 电脑端不支持（旧宿主）时是 false，手机端收起入口。 */
    val available: Boolean = false,
    val current: String = "",
    val styles: List<LyricStyleDto> = emptyList(),
    val at: Long = 0L,
)

// ------------------------------------------------------------------ SMTC 配置
//
// 形状与模组 lib/config.mjs 的配置模型一一对应：
//   layout  —— 五个目标各自一串片段，片段只有 kind 与（自定义文本类才有的）text 两个字段；
//   options —— 开关与歌词延迟。
// 手机只负责改这两样，写回去时由电脑端的宿主做校验与落盘，所以这里不做严格枚举校验。

/** 一个片段。`kind` 取值见 ModFragmentKinds。 */
@Serializable
data class FragmentDto(
    val kind: String = "",
    val text: String = "",
)

/** 开关与延迟。字段全给默认值：电脑端没推某些键时按默认理解，写回去时只提交用户真改过的。 */
@Serializable
data class SettingsOptionsDto(
    val enabled: Boolean = true,
    val sendArtwork: Boolean = true,
    val pageTitleEnabled: Boolean = true,
    val lyricSyncMode: String = "auto",
    val manualOffsetSeconds: Double = 0.0,
    val autoBaselineSeconds: Double = 0.0,
    /** 手机端是否按 phone* 三行显示（关掉时手机用歌曲原本的三行）。 */
    val phoneEnabled: Boolean = true,
    /** 手机的媒体通知/锁屏是否显示封面。 */
    val phoneArtwork: Boolean = true,
)

/** 电脑端推来的当前配置。`kind` 固定是 "config"。 */
@Serializable
data class ConfigMessage(
    val kind: String = "config",
    val layout: Map<String, List<FragmentDto>> = emptyMap(),
    val options: SettingsOptionsDto = SettingsOptionsDto(),
)

/** 手机提交给电脑端的补丁：只带要改的部分。 */
@Serializable
data class ConfigPatch(
    val layout: Map<String, List<FragmentDto>>? = null,
    val options: SettingsOptionsDto? = null,
)

/** 配置读写接口的响应。 */
@Serializable
data class ConfigResponse(
    val ok: Boolean = false,
    val layout: Map<String, List<FragmentDto>> = emptyMap(),
    val options: SettingsOptionsDto = SettingsOptionsDto(),
    val error: String? = null,
)

/** 五个编排目标 + 九个片段类型，与模组 lib/config.mjs 的常量保持一致。 */
object ModTargets {
    const val TITLE = "smtcTitle"
    const val ARTIST = "smtcArtist"
    const val ALBUM = "smtcAlbum"
    const val PAGE_TITLE = "pageTitle"
    const val STEAM = "steamText"
    /** 手机端三行：电脑端用同一套片段引擎渲染好随状态下发，这里只负责让用户改编排。 */
    const val PHONE_TITLE = "phoneTitle"
    const val PHONE_ARTIST = "phoneArtist"
    const val PHONE_ALBUM = "phoneAlbum"

    /** 电脑端的五个目标。 */
    val ALL = listOf(TITLE, ARTIST, ALBUM, PAGE_TITLE, STEAM)

    /** 手机端「手机端 SMTC」页只改这三个。 */
    val PHONE_ALL = listOf(PHONE_TITLE, PHONE_ARTIST, PHONE_ALBUM)

    fun label(target: String): String = when (target) {
        TITLE -> "系统媒体 · 标题栏"
        ARTIST -> "系统媒体 · 歌手栏"
        ALBUM -> "系统媒体 · 专辑栏"
        PAGE_TITLE -> "标签页标题"
        STEAM -> "Steam 正在玩"
        PHONE_TITLE -> "手机通知 · 标题行"
        PHONE_ARTIST -> "手机通知 · 第二行"
        PHONE_ALBUM -> "手机通知 · 第三行"
        else -> target
    }
}

object ModFragmentKinds {
    val ALL = listOf("song", "artist", "album", "lyric", "translation", "word", "progress", "site", "connector")

    /** 带自定义文本的片段（site / connector 的文本就是输出，progress 的文本是模板）。 */
    val CUSTOM_TEXT = listOf("site", "connector", "progress")

    fun label(kind: String): String = when (kind) {
        "song" -> "歌名"
        "artist" -> "歌手"
        "album" -> "专辑"
        "lyric" -> "歌词"
        "translation" -> "翻译"
        "word" -> "逐词歌词"
        "progress" -> "播放时长"
        "site" -> "自定义文本"
        "connector" -> "连接符"
        else -> kind
    }

    fun hint(kind: String): String = when (kind) {
        "progress" -> "留空用默认模板：{elapsed} {bar} {total}"
        "connector" -> "例如「 - 」或「 · 」"
        "site" -> "例如「 Folia 」"
        else -> ""
    }
}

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

// ------------------------------------------------------------------ 一起听（模组 1.9.0+ / 手机 1.11.0）
//
// 字段与 Canopy-Server protocol.md 的「JES LAN remote protocol extensions (phone App)」一致；
// 所有 DTO 都给默认值 + ignoreUnknownKeys，兼容电脑端以后加字段。

/** 一起听房间里的规范歌曲（source + id 即 songKey；durationMs / coverUrl 可为空）。 */
@Serializable
data class TogetherSongDto(
    val source: String = "",
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Double? = null,
    val coverUrl: String? = null,
) {
    /** 与协议 songKey(song) 一致：`${source}:${id}`；字段不全时为空串。 */
    val songKey: String get() = if (source.isNotBlank() && id.isNotBlank()) "$source:$id" else ""
}

/** 一起听房间成员。 */
@Serializable
data class TogetherMemberDto(
    val id: String = "",
    val username: String = "",
    val nickname: String = "",
    val avatar: String? = null,
    val online: Boolean = false,
    val isHost: Boolean = false,
    val muted: Boolean = false,
)

/** 队列项 / 收藏项的添加者。 */
@Serializable
data class TogetherActorDto(
    val id: String = "",
    val nickname: String = "",
)

/** 一起听房间队列里的一首。 */
@Serializable
data class TogetherQueueItemDto(
    val id: String = "",
    val song: TogetherSongDto = TogetherSongDto(),
    val addedBy: TogetherActorDto? = null,
    val addedAt: Long = 0L,
)

/** 一起听房间收藏的一首。 */
@Serializable
data class TogetherFavoriteDto(
    val songKey: String = "",
    val song: TogetherSongDto = TogetherSongDto(),
    val addedBy: TogetherActorDto? = null,
    val addedAt: Long = 0L,
)

/** 一起听聊天消息（kind = "user" 或 "system"）。 */
@Serializable
data class TogetherChatMessageDto(
    val id: String = "",
    val roomId: String = "",
    val userId: String = "",
    val nickname: String = "",
    val kind: String = "user",
    val text: String = "",
    val createdAt: Long = 0L,
    val deletedAt: Long? = null,
)

/** 公开房间信息（`room` 的子集，永远不含密码）。 */
@Serializable
data class TogetherRoomDto(
    val id: String = "",
    val code: String = "",
    val title: String = "",
    val isPublic: Boolean = false,
    val hostId: String = "",
    val memberCount: Int = 0,
    val maxMembers: Int = 0,
    val allowMemberPlayback: Boolean = false,
    val allowMemberQueue: Boolean = false,
    val friendsOnly: Boolean = false,
    val requireApproval: Boolean = false,
    val hasPassword: Boolean = false,
    val announcement: String = "",
    val description: String = "",
    val cover: String? = null,
    val themeColor: String = "",
    val slowModeSec: Int = 0,
    val createdAt: Long = 0L,
)

/** 一起听播放锚点（`room.playback` 的形态）。 */
@Serializable
data class TogetherPlaybackDto(
    val song: TogetherSongDto? = null,
    val state: String = "stopped",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val loopMode: String = "off",
    val seq: Int = 0,
    val at: Long = 0L,
    val serverTime: Long = 0L,
)

/** 一起听播放进度小包（`room.tick` 的形态）。 */
@Serializable
data class TogetherTickDto(
    val seq: Int = 0,
    val state: String = "stopped",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val loopMode: String = "off",
    val serverTime: Long = 0L,
)

/** 房间当前歌曲的歌词元信息（`room.snapshot.lyricsMeta`）。 */
@Serializable
data class TogetherLyricsMetaDto(
    val songKey: String = "",
    val chunks: Int = 0,
    val bytes: Int = 0,
)

/** 公开房间列表里正在播放的歌（只带展示字段）。 */
@Serializable
data class TogetherSongRefDto(
    val title: String = "",
    val artist: String = "",
)

/**
 * 公开房间列表的一项。同时兼容 `/api/rooms/public` 的列表形态（host 对象 + song）
 * 与完整 room 形态（hostId 等字段），缺的字段走默认值。
 */
@Serializable
data class TogetherPublicRoomDto(
    val id: String = "",
    val code: String = "",
    val title: String = "",
    val host: TogetherActorDto? = null,
    val hostId: String = "",
    val memberCount: Int = 0,
    val maxMembers: Int = 0,
    val isPlaying: Boolean = false,
    val song: TogetherSongRefDto? = null,
    val hasPassword: Boolean = false,
    val friendsOnly: Boolean = false,
    val requireApproval: Boolean = false,
    val isPublic: Boolean = true,
    val themeColor: String = "",
    val cover: String? = null,
    val createdAt: Long = 0L,
)

/** `together.room`：房间全量快照（PC 进房 / 状态变化 / 新手机连接时下发）。 */
@Serializable
data class TogetherRoomMessage(
    val kind: String = "together.room",
    val active: Boolean = false,
    val room: TogetherRoomDto? = null,
    val members: List<TogetherMemberDto> = emptyList(),
    val queue: List<TogetherQueueItemDto> = emptyList(),
    val favorites: List<TogetherFavoriteDto> = emptyList(),
    val playback: TogetherPlaybackDto? = null,
    val canControl: Boolean = false,
    val canEditQueue: Boolean = false,
    /** 这台手机背后的电脑账号是不是房主（JES 1.9.0 帧里附带；旧帧缺省按成员处理）。 */
    val isHost: Boolean = false,
    val role: String = "",
    val messages: List<TogetherChatMessageDto> = emptyList(),
    val lyricsMeta: TogetherLyricsMetaDto? = null,
)

/** `together.playback`：播放锚点或 1Hz 进度 tick。 */
@Serializable
data class TogetherPlaybackMessage(
    val kind: String = "together.playback",
    val playback: TogetherPlaybackDto? = null,
    val tick: TogetherTickDto? = null,
)

/** `together.queue`：房间队列全量。 */
@Serializable
data class TogetherQueueMessage(
    val kind: String = "together.queue",
    val queue: List<TogetherQueueItemDto> = emptyList(),
)

/** `together.favorites`：房间收藏全量。 */
@Serializable
data class TogetherFavoritesMessage(
    val kind: String = "together.favorites",
    val favorites: List<TogetherFavoriteDto> = emptyList(),
)

/** `together.chat`：一条新聊天消息。 */
@Serializable
data class TogetherChatMessage(
    val kind: String = "together.chat",
    val message: TogetherChatMessageDto? = null,
)

/** `together.chatHistory`：聊天记录全量。 */
@Serializable
data class TogetherChatHistoryMessage(
    val kind: String = "together.chatHistory",
    val messages: List<TogetherChatMessageDto> = emptyList(),
)

/** `together.chatClear`：聊天记录被清空。 */
@Serializable
data class TogetherChatClearMessage(
    val kind: String = "together.chatClear",
)

/** `together.lyrics`：歌词分块（phone 按 songKey + chunkIndex 重组）。 */
@Serializable
data class TogetherLyricsMessage(
    val kind: String = "together.lyrics",
    val songKey: String = "",
    val chunkIndex: Int = 0,
    val chunkCount: Int = 1,
    val lines: List<LineDto> = emptyList(),
)

/** `together.search`：一起听里的在线搜索应答（结果字段与 omni 一致）。 */
@Serializable
data class TogetherSearchMessage(
    val kind: String = "together.search",
    val searchId: String = "",
    val query: String = "",
    val providers: List<OmniProviderDto> = emptyList(),
    val results: List<OmniSongDto> = emptyList(),
    val error: String = "",
)

/** `together.publicRooms`：公开房间列表。 */
@Serializable
data class TogetherPublicRoomsMessage(
    val kind: String = "together.publicRooms",
    val rooms: List<TogetherPublicRoomDto> = emptyList(),
)

/** `together.error`：一起听命令的错误。 */
@Serializable
data class TogetherErrorMessage(
    val kind: String = "together.error",
    val error: String = "",
    val message: String = "",
    val requestId: String? = null,
)

/**
 * 电脑端推来的一条消息。必须按 kind 分流：`position` 只带进度，`config` 只带配置，
 * `revoked` 只带原因——拿它们当全量 state 解析会把界面清空。
 */
sealed interface ServerEvent {
    data class Playback(val message: StateMessage) : ServerEvent
    data class Config(val config: ConfigMessage) : ServerEvent
    data class Queue(val queue: QueueMessage) : ServerEvent
    data class QueueCovers(val covers: QueueCoversMessage) : ServerEvent
    /** 播放列表的下一批（模组 1.8.2+）；旧模组不会发这种帧。 */
    data class QueuePage(val page: QueuePageMessage) : ServerEvent
    data class Window(val window: WindowMessage) : ServerEvent
    data class Theme(val theme: ThemeMessage) : ServerEvent
    data class Omni(val omni: OmniMessage) : ServerEvent
    data class LyricStyles(val styles: LyricStylesMessage) : ServerEvent
    data class Revoked(val reason: String) : ServerEvent
    /**
     * 电脑端把本机「请下线」了（模组 1.8.1+ 面板上的「断开连接」）：
     * 配对还在，但这次不该自动重连——等用户在设置里点「连接」。
     */
    data class Disconnected(val reason: String) : ServerEvent
    /** 一起听（模组 1.9.0+）：房间快照 / 播放 / 队列 / 收藏 / 聊天 / 歌词 / 搜索 / 公开房间 / 错误。 */
    data class TogetherRoom(val room: TogetherRoomMessage) : ServerEvent
    data class TogetherPlayback(val playback: TogetherPlaybackMessage) : ServerEvent
    data class TogetherQueue(val queue: TogetherQueueMessage) : ServerEvent
    data class TogetherFavorites(val favorites: TogetherFavoritesMessage) : ServerEvent
    data class TogetherChat(val chat: TogetherChatMessage) : ServerEvent
    data class TogetherChatHistory(val history: TogetherChatHistoryMessage) : ServerEvent
    data class TogetherChatClear(val clear: TogetherChatClearMessage) : ServerEvent
    data class TogetherLyrics(val lyrics: TogetherLyricsMessage) : ServerEvent
    data class TogetherSearch(val search: TogetherSearchMessage) : ServerEvent
    data class TogetherPublicRooms(val rooms: TogetherPublicRoomsMessage) : ServerEvent
    data class TogetherError(val error: TogetherErrorMessage) : ServerEvent
    data object Unknown : ServerEvent
}

/** 强调色的兜底值：电脑端没推主题（旧模组 / 解析失败）时用 JES 一直以来的绿。 */
const val DEFAULT_ACCENT: Long = 0xFF7EE2A8

/**
 * 解析电脑端给的 CSS 颜色串。只认 #RRGGBB / RRGGBB / #AARRGGBB / AARRGGBB——
 * 主题里的 oklch()、rgb() 等函数形式解析不了就返回 null，手机保持上一帧的配色。
 */
fun parseHexColor(value: String?): Long? {
    val text = value?.trim()?.removePrefix("#") ?: return null
    return when (text.length) {
        6 -> text.toLongOrNull(16)?.let { 0xFF000000L or it }
        8 -> text.toLongOrNull(16)
        else -> null
    }
}

fun parseServerEvent(text: String): ServerEvent = try {
    val root = RemoteJson.parseToJsonElement(text).jsonObject
    val kind = root["kind"]?.jsonPrimitive?.contentOrNull ?: "state"
    when (kind) {
        "config" -> ServerEvent.Config(RemoteJson.decodeFromString<ConfigMessage>(text))
        // 队列必须单独分流：拿它当全量 state 解析会把正在播放的歌清掉。
        "queue" -> ServerEvent.Queue(RemoteJson.decodeFromString<QueueMessage>(text))
        "queueCovers" -> ServerEvent.QueueCovers(RemoteJson.decodeFromString<QueueCoversMessage>(text))
        // 队列翻页（模组 1.8.2+）：一批里只有 items，当 state 解析同样会把歌曲清空。
        "queuePage" -> ServerEvent.QueuePage(RemoteJson.decodeFromString<QueuePageMessage>(text))
        // 电脑端窗口的两个开关：只带两个布尔值，也不能当 state 解析（会把歌曲清空）。
        "window" -> ServerEvent.Window(RemoteJson.decodeFromString<WindowMessage>(text))
        // 主题跟随（模组 1.6.6+）：只带三个颜色串，同样不能当 state 解析。
        "theme" -> ServerEvent.Theme(RemoteJson.decodeFromString<ThemeMessage>(text))
        // 在线搜索的应答（模组 1.7.0+）：展示字段 + searchId，不能当 state 解析。
        "omni" -> ServerEvent.Omni(RemoteJson.decodeFromString<OmniMessage>(text))
        // 电脑端歌词样式（模组 1.7.0+）。
        "lyricStyles" -> ServerEvent.LyricStyles(RemoteJson.decodeFromString<LyricStylesMessage>(text))
        "revoked" -> ServerEvent.Revoked((root["reason"] as? JsonPrimitive)?.contentOrNull ?: "revoked")
        // 电脑端主动断开（保留配对）：手机停在未连接，等用户手动点「连接」。
        "disconnected" -> ServerEvent.Disconnected((root["reason"] as? JsonPrimitive)?.contentOrNull ?: "by-host")
        // 一起听（模组 1.9.0+）：每类帧单独分流，都不能当 state 解析（会把正在播放的歌清空）。
        "together.room" -> ServerEvent.TogetherRoom(RemoteJson.decodeFromString<TogetherRoomMessage>(text))
        "together.playback" -> ServerEvent.TogetherPlayback(RemoteJson.decodeFromString<TogetherPlaybackMessage>(text))
        "together.queue" -> ServerEvent.TogetherQueue(RemoteJson.decodeFromString<TogetherQueueMessage>(text))
        "together.favorites" -> ServerEvent.TogetherFavorites(RemoteJson.decodeFromString<TogetherFavoritesMessage>(text))
        "together.chat" -> ServerEvent.TogetherChat(RemoteJson.decodeFromString<TogetherChatMessage>(text))
        "together.chatHistory" -> ServerEvent.TogetherChatHistory(RemoteJson.decodeFromString<TogetherChatHistoryMessage>(text))
        "together.chatClear" -> ServerEvent.TogetherChatClear(RemoteJson.decodeFromString<TogetherChatClearMessage>(text))
        "together.lyrics" -> ServerEvent.TogetherLyrics(RemoteJson.decodeFromString<TogetherLyricsMessage>(text))
        "together.search" -> ServerEvent.TogetherSearch(RemoteJson.decodeFromString<TogetherSearchMessage>(text))
        "together.publicRooms" -> ServerEvent.TogetherPublicRooms(RemoteJson.decodeFromString<TogetherPublicRoomsMessage>(text))
        "together.error" -> ServerEvent.TogetherError(RemoteJson.decodeFromString<TogetherErrorMessage>(text))
        // 以后新增的 together.* 帧不能退回 state 解析（会把正在播放的歌清空）。
        else -> if (kind.startsWith("together.")) {
            ServerEvent.Unknown
        } else {
            val message = parseStateMessage(text)
            if (message == null) ServerEvent.Unknown else ServerEvent.Playback(message)
        }
    }
} catch (_: Exception) {
    ServerEvent.Unknown
}

/** 把配置补丁序列化成 WS/HTTP 文本。 */
fun encodeConfigPatch(patch: ConfigPatch): String = RemoteJson.encodeToString(patch)

/** 把命令序列化成 WS 文本。 */
fun encodeCommand(command: CommandMessage): String = CommandJson.encodeToString(command)
