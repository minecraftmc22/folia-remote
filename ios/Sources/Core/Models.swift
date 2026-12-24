import Foundation

/** 越界返回 nil 的安全下标：编辑片段列表时避免手写 indices.contains。 */
extension Array {
    subscript(safe index: Int) -> Element? {
        indices.contains(index) ? self[index] : nil
    }
}

// MARK: - 电脑端下发的数据结构
//
// 字段以电脑端模组为准（mods/Just-Enough-Setting/lib/remote-bridge.mjs）。
// 所有字段都做成可选：电脑端在换歌瞬间可能只给半截数据，缺了就保持上一帧的值。

struct SongInfo: Codable, Equatable {
    var id: String?
    var title: String?
    var artist: String?
    var album: String?
}

struct LyricWord: Codable, Equatable {
    var text: String?
    var startTime: Double?
    var endTime: Double?
}

struct LyricLine: Codable, Equatable, Identifiable {
    var startTime: Double?
    var endTime: Double?
    var fullText: String?
    var translation: String?
    var words: [LyricWord]?

    var id: Int { Int(startTime ?? 0) * 1000 + Int(endTime ?? 0) }
    var text: String { fullText ?? "" }
    var start: Double { startTime ?? 0 }
}

/** 手机端三行（电脑端编排引擎算好随 state/position 下发，iOS 只负责显示）。 */
struct PhoneLines: Codable, Equatable {
    var title: String?
    var artist: String?
    var album: String?
}

struct QueueItem: Codable, Equatable, Identifiable {
    /** 单字母键名：电脑端为了避开 rpc 64KB 上限刻意压过的（i/t/a/r）。 */
    var i: Int
    var t: String?
    var a: String?
    var r: String?

    var id: Int { i }
    var title: String { t ?? "" }
    var artist: String { a ?? "" }
    var ref: String { r ?? "" }
}

// MARK: - SMTC 配置（手机改电脑端配置用）

/** 一个片段：kind 决定取什么内容，connector/custom 还带一段用户文本。 */
struct Fragment: Codable, Equatable {
    var kind: String
    var text: String?
}

/** 编排：目标（如 phoneTitle）→ 片段序列。 */
struct LayoutConfig: Codable, Equatable {
    var smtcTitle: [Fragment]?
    var smtcArtist: [Fragment]?
    var smtcAlbum: [Fragment]?
    var pageTitle: [Fragment]?
    var steamText: [Fragment]?
    var phoneTitle: [Fragment]?
    var phoneArtist: [Fragment]?
    var phoneAlbum: [Fragment]?
}

struct OptionsConfig: Codable, Equatable {
    var enabled: Bool?
    var sendArtwork: Bool?
    var pageTitleEnabled: Bool?
    var lyricSyncMode: String?
    var autoBaselineSeconds: Double?
    var manualOffsetSeconds: Double?
    var phoneEnabled: Bool?
    var phoneArtwork: Bool?
}

struct ConfigPayload: Codable, Equatable {
    var layout: LayoutConfig?
    var options: OptionsConfig?
}

// MARK: - WS 入站消息（一个信封装全部字段，按 kind 分发）

struct IncomingMessage: Codable {
    var kind: String?

    // state / position
    var song: SongInfo?
    var state: String?
    var position: Double?
    var duration: Double?
    var coverUrl: String?
    var phone: PhoneLines?
    var lyrics: [LyricLine]?
    var songId: String?
    /** 当前这首是否被喜欢（模组 1.7.0+）。nil = 电脑端没说（旧模组），界面不显示红心。 */
    var liked: Bool?

    // queue
    var items: [QueueItem]?
    var length: Int?
    var currentIndex: Int?
    var queueKind: String?
    var version: String?
    /** queueCovers：键是队列位置，值是封面地址（分片下发，同 version 合并）。 */
    var covers: [String: String]?

    // window（1.6.5 起恒 available:false，iOS 直接不渲染这两个按钮）
    var available: Bool?
    var clickThrough: Bool?
    var alwaysOnTop: Bool?

    // theme（模组 1.6.6+，手机端「主题颜色跟随电脑端」）：宿主主题的强调色等，随歌 / 随明暗切换变
    var accent: String?
    var primary: String?
    var bg: String?

    // config
    var layout: LayoutConfig?
    var options: OptionsConfig?

    // omni（模组 1.7.0+，在线搜索应答）
    var searchId: String?
    var query: String?
    var providers: [OmniProvider]?
    var results: [OmniSong]?
    var hasMore: Bool?
    var error: String?
    var at: Double?

    // lyricStyles（模组 1.7.0+，电脑端歌词样式）
    var current: String?
    var styles: [LyricStyle]?

    // together（一起听，模组 1.9.0+）：电脑端经局域网转发房间状态与操作应答
    var active: Bool?
    var room: TogetherRoom?
    var members: [TogetherMember]?
    var queue: [TogetherQueueItem]?
    var favorites: [TogetherFavorite]?
    var playback: TogetherPlayback?
    var tick: TogetherTick?
    var canControl: Bool?
    var canEditQueue: Bool?
    var messages: [TogetherChatMessage]?
    var lyricsMeta: TogetherLyricsMeta?
    var lines: [LyricLine]?
    var songKey: String?
    var chunkIndex: Int?
    var chunkCount: Int?
    var rooms: [TogetherPublicRoom]?
    var requestId: String?
    // 注：`together.chat` 的 `message`（对象）与 `together.error` 的 `message`（字符串）同名但类型不同，
    // 这里不放 `message` 字段，由 RemoteSession 按 kind 用 TogetherChatEnvelope / TogetherErrorEnvelope 单独解。

    // revoked
    var reason: String?
}

/** 电脑端的一个在线音源（宿主 Omni）。 */
struct OmniProvider: Codable, Equatable, Identifiable {
    var id: String?
    var label: String?
    var selected: Bool?

    var name: String { label ?? id ?? "" }
}

/** 在线搜索结果里的一首。字段压成一个字母（与队列同一套约定）。 */
struct OmniSong: Codable, Equatable, Identifiable {
    /** 单字母键名：i 序号 / t 歌名 / a 歌手 / r 专辑 / c 封面地址。 */
    var i: Int?
    var t: String?
    var a: String?
    var r: String?
    var c: String?

    var id: Int { i ?? 0 }
    var title: String { t ?? "" }
    var artist: String { a ?? "" }
    var album: String { r ?? "" }
    var cover: String { c ?? "" }
}

/** 电脑端的一个歌词样式（宿主可视化/歌词动画模式）。 */
struct LyricStyle: Codable, Equatable, Identifiable {
    var id: String?
    var label: String?
    var kind: String?

    var name: String { label ?? id ?? "" }
}

// MARK: - 一起听（模组 1.9.0+）
//
// 字段对齐 Canopy-Server 协议（docs/protocol.md）与 JES LAN remote 扩展：
// 电脑端把房间快照 / 播放锚点 / 队列 / 收藏 / 聊天 / 歌词 / 搜索应答经现有 WS 推给手机，
// 手机发 `together.*` 命令，由电脑端转成 Canopy 帧。所有 ID 在协议里都是必给的，
// 其余字段放宽成可选：旧模组或半截帧不至于让整帧解码失败。

/** 一起听里的用户引用（addedBy / 公开房间的 host）。 */
struct TogetherUserRef: Codable, Equatable {
    var id: String?
    var nickname: String?

    var displayName: String {
        let name = nickname ?? ""
        if !name.isEmpty { return name }
        let fallback = id ?? ""
        return fallback.isEmpty ? "成员" : fallback
    }
}

/** 规范歌曲（Canopy 协议 canonical song）。 */
struct TogetherSong: Codable, Equatable {
    var source: String?
    var id: String?
    var title: String?
    var artist: String?
    var album: String?
    var durationMs: Double?
    var coverUrl: String?

    /** `source:id`；缺少 source 或 id 的本地/暂存歌曲返回空串（不能加入房间）。 */
    var songKey: String {
        let source = self.source ?? ""
        let id = self.id ?? ""
        return source.isEmpty || id.isEmpty ? "" : "\(source):\(id)"
    }

    var displayTitle: String {
        let value = title ?? ""
        return value.isEmpty ? "（未知曲目）" : value
    }

    /** 发 `together.favorite` 时带上的 canonical song JSON。 */
    var payload: [String: Any] {
        var dict: [String: Any] = [
            "source": source ?? "",
            "id": id ?? "",
            "title": title ?? "",
            "artist": artist ?? "",
            "album": album ?? "",
        ]
        if let durationMs { dict["durationMs"] = durationMs }
        if let coverUrl, !coverUrl.isEmpty { dict["coverUrl"] = coverUrl }
        return dict
    }
}

/** 公开房间列表里的歌曲摘要（协议里只有 title/artist，不是完整 canonical song）。 */
struct TogetherSongBrief: Codable, Equatable {
    var title: String?
    var artist: String?
}

/** 房间信息（协议里的公开 room 形状，不含密码/哈希）。 */
struct TogetherRoom: Codable, Equatable, Identifiable {
    var id: String
    var code: String?
    var title: String?
    var isPublic: Bool?
    var hostId: String?
    var memberCount: Int?
    var maxMembers: Int?
    var allowMemberPlayback: Bool?
    var allowMemberQueue: Bool?
    var friendsOnly: Bool?
    var requireApproval: Bool?
    var hasPassword: Bool?
    var announcement: String?
    var description: String?
    var cover: String?
    var themeColor: String?
    var slowModeSec: Int?
    var createdAt: Double?

    var displayTitle: String {
        let value = title ?? ""
        return value.isEmpty ? "未命名房间" : value
    }
}

struct TogetherMember: Codable, Equatable, Identifiable {
    var id: String
    var username: String?
    var nickname: String?
    var avatar: String?
    var online: Bool?
    var isHost: Bool?
    var muted: Bool?

    var displayName: String {
        let name = nickname ?? ""
        if !name.isEmpty { return name }
        let fallback = username ?? ""
        return fallback.isEmpty ? "成员" : fallback
    }
}

struct TogetherQueueItem: Codable, Equatable, Identifiable {
    var id: String
    var song: TogetherSong?
    var addedBy: TogetherUserRef?
    var addedAt: Double?
}

struct TogetherFavorite: Codable, Equatable, Identifiable {
    var songKey: String
    var song: TogetherSong?
    var addedBy: TogetherUserRef?
    var addedAt: Double?

    var id: String { songKey }
}

/** 一起听播放锚点（`room.playback` / `together.playback` 的 `playback` 字段）。 */
struct TogetherPlayback: Codable, Equatable {
    var song: TogetherSong?
    var state: String?
    var position: Double?
    var duration: Double?
    var loopMode: String?
    var seq: Int?
    /** 服务器赋值的时间（毫秒）。本地按收到帧的时钟插值，不依赖两端时钟一致。 */
    var at: Double?
    var serverTime: Double?
}

/** 一起听播放中的每秒 tick（`room.tick` / `together.playback` 的 `tick` 字段）。 */
struct TogetherTick: Codable, Equatable {
    var seq: Int?
    var state: String?
    var position: Double?
    var duration: Double?
    var loopMode: String?
    var serverTime: Double?
}

struct TogetherLyricsMeta: Codable, Equatable {
    var songKey: String?
    var chunks: Int?
    var bytes: Int?
}

/** 房间聊天消息：kind 为 "user" 或 "system"。 */
struct TogetherChatMessage: Codable, Equatable, Identifiable {
    var id: String
    var roomId: String?
    var userId: String?
    var nickname: String?
    var kind: String?
    var text: String?
    var createdAt: Double?
    var deletedAt: Double?

    var isSystem: Bool { kind == "system" }

    var senderName: String {
        let name = nickname ?? ""
        return name.isEmpty ? "成员" : name
    }
}

/** 公开房间列表项（`together.publicRooms` 的 `rooms` 字段）。 */
struct TogetherPublicRoom: Codable, Equatable, Identifiable {
    var id: String
    var code: String?
    var title: String?
    var host: TogetherUserRef?
    var memberCount: Int?
    var maxMembers: Int?
    var isPlaying: Bool?
    var song: TogetherSongBrief?
    var hasPassword: Bool?
    var friendsOnly: Bool?
    var requireApproval: Bool?
    var themeColor: String?
    var cover: String?
    var createdAt: Double?

    var displayTitle: String {
        let value = title ?? ""
        return value.isEmpty ? "未命名房间" : value
    }
}

/**
 * 一起听搜索的应答（`together.search`）。
 * 复用在线搜索的 `OmniProvider` / `OmniSong`（字段同为 id/label/selected 与 i/t/a/r/c）。
 */
struct TogetherSearchData: Equatable {
    var searchId: String?
    var query: String?
    var providers: [OmniProvider]?
    var results: [OmniSong]?
    var error: String?
}

/** `together.error` 帧（`error` 为错误码，`message` 为可选说明）。 */
struct TogetherErrorInfo: Equatable {
    var code: String
    var message: String?
    var requestId: String?

    var displayText: String {
        switch code {
        case "room-not-found": return "房间不存在或已关闭"
        case "room-closed": return "房间已关闭"
        case "room-full": return "房间人数已满"
        case "room-banned": return "你已被这个房间拉黑"
        case "password-required": return "这个房间需要密码"
        case "wrong-password": return "房间密码不正确"
        case "friends-only": return "这个房间仅房主的好友可以加入"
        case "approval-required": return "已提交加入申请，等待房主同意"
        case "already-member": return "你已经在这个房间里了"
        case "muted": return "你已被房主禁言"
        case "slow-mode": return "发言太快了，稍等几秒再发"
        case "blocked", "sensitive-word": return "消息被拦截（可能包含敏感词）"
        case "queue-full": return "房间队列已经满了"
        case "invalid-song": return "这首歌不能加入房间队列（仅支持在线歌曲）"
        case "queue-empty": return "房间队列是空的"
        case "playback-not-allowed": return "房主没有开放成员播放控制权限"
        case "queue-not-allowed": return "你没有修改房间队列的权限"
        case "lyrics-not-found": return "这首歌没有同步歌词"
        case "not-member": return "你已经不在房间里了"
        case "not-host": return "只有房主可以执行这个操作"
        case "forbidden": return "没有权限执行这个操作"
        case "invalid-arguments": return "参数不正确"
        case "invalid-max-members": return "人数上限需要在 2 到 50 之间"
        case "unauthorized": return "电脑端一起听账号未登录"
        case "not-found": return "找不到对应内容"
        case "rate-limited": return "操作太频繁，请稍后再试"
        case "disabled": return "电脑端没有开启一起听（需要模组 1.9.0+）"
        case "omni-unavailable": return "电脑端不支持在线搜索"
        default:
            if let message, !message.isEmpty { return message }
            return code.isEmpty ? "操作失败" : "操作失败（\(code)）"
        }
    }
}

/** `together.chat` 信封：`message` 是聊天对象。 */
struct TogetherChatEnvelope: Codable {
    var message: TogetherChatMessage?
}

/** `together.error` 信封：`message` 是字符串说明（与聊天帧同名字段，按 kind 分开解）。 */
struct TogetherErrorEnvelope: Codable {
    var message: String?
}

// MARK: - 配对 / 发现

struct PairResponse: Codable {
    var ok: Bool?
    var token: String?
    var tokenHash: String?
    var error: String?
}

struct DiscoveredServer: Identifiable, Equatable {
    var name: String
    var app: String
    var version: String
    var host: String
    var port: Int
    var devices: Int
    var id: String { "\(host):\(port)" }
}

/**
 * 配对链接的解析：三种形态都认。
 *
 *   - `http://<ip>:<port>/pair#<6 位码>`：模组 1.8.2 起的二维码（系统相机 / 微信扫出来是它）；
 *   - `fmp://<ip>:<port>/<6 位码>`：旧版二维码，也是本 App 的深链（落地页会尝试拉起它）；
 *   - 直接扫到的 `<ip>:<port>/<6 位码>` 纯文本。
 */
enum PairLink {
    static func parse(_ raw: String) -> (host: String, port: Int, code: String)? {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if let scheme = text.range(of: "://") {
            text = String(text[scheme.upperBound...])
        }
        guard let slash = text.firstIndex(of: "/") else { return nil }
        let hostPort = String(text[text.startIndex..<slash])
        let tail = String(text[text.index(after: slash)...])
        guard let colon = hostPort.lastIndex(of: ":") else { return nil }
        let host = String(hostPort[hostPort.startIndex..<colon])
        let portText = String(hostPort[hostPort.index(after: colon)...])
        guard !host.isEmpty, let port = Int(portText), port > 0, port <= 65535 else { return nil }

        // 码可能落在 #片段（落地页）或 ?c=（手抄的地址），也可能就是路径第一段。
        var code = ""
        if let hash = tail.firstIndex(of: "#") {
            code = String(tail[tail.index(after: hash)...].prefix(while: { $0.isNumber }))
        }
        if code.count != 6, let query = tail.range(of: "c=") {
            code = String(tail[query.upperBound...].prefix(while: { $0.isNumber }))
        }
        if code.count != 6 {
            code = String(tail.prefix(while: { $0.isNumber }))
        }
        guard code.count == 6 else { return nil }
        return (host, port, code)
    }
}

// MARK: - 命令构造
enum RemoteCommand {
    case toggle, play, pause, next, previous, queue
    case queuePage(offset: Int, limit: Int)
    case seek(seconds: Double)
    case playItem(index: Int, ref: String)
    case moveQueue(from: Int, to: Int, version: String)
    case shuffle
    case like
    case removeQueue(indexes: [Int], version: String)
    case searchOnline(query: String, providerId: String?)
    case playSearch(searchId: String, index: Int, enqueue: Bool)
    case lyricStyles
    case setLyricStyle(id: String)

    // 一起听（模组 1.9.0+）
    case togetherJoin(code: String, password: String?, message: String?)
    case togetherCreate(title: String, isPublic: Bool, maxMembers: Int)
    case togetherLeave
    case togetherChat(text: String)
    case togetherSearch(query: String, providerId: String?)
    case togetherQueueAdd(searchId: String, index: Int, position: String)
    case togetherQueueRemove(itemId: String)
    case togetherQueueMove(itemId: String, toIndex: Int)
    case togetherQueuePlay(itemId: String)
    case togetherFavorite(song: TogetherSong)
    case togetherUnfavorite(songKey: String)
    case togetherLike
    case togetherPlayback(action: String, position: Double?, mode: String?)
    case togetherLyricsGet(songKey: String)
    case togetherRooms

    var payload: [String: Any] {
        switch self {
        case .toggle: return ["type": "toggle"]
        case .play: return ["type": "play"]
        case .pause: return ["type": "pause"]
        case .next: return ["type": "next"]
        case .previous: return ["type": "previous"]
        case .queue: return ["type": "queue"]
        case .queuePage(let offset, let limit):
            return ["type": "queuePage", "offset": offset, "limit": limit]
        case .seek(let s): return ["type": "seek", "seconds": s]
        case .playItem(let index, let ref):
            return ["type": "playItem", "index": index, "ref": ref]
        case .moveQueue(let from, let to, let version):
            return ["type": "moveQueue", "from": from, "to": to, "version": version]
        case .shuffle: return ["type": "shuffle"]
        case .like: return ["type": "like"]
        case .removeQueue(let indexes, let version):
            return ["type": "removeQueue", "indexes": indexes, "version": version]
        case .searchOnline(let query, let providerId):
            var p: [String: Any] = ["type": "searchOnline", "query": query]
            if let providerId, !providerId.isEmpty { p["providerId"] = providerId }
            return p
        case .playSearch(let searchId, let index, let enqueue):
            return ["type": "playSearch", "searchId": searchId, "index": index, "enqueue": enqueue]
        case .lyricStyles: return ["type": "lyricStyles"]
        case .setLyricStyle(let id):
            return ["type": "setLyricStyle", "id": id]

        // 一起听命令：字段名对齐 docs/protocol.md 的「JES LAN remote protocol extensions」。
        case .togetherJoin(let code, let password, let message):
            var p: [String: Any] = ["type": "together.join", "code": code]
            if let password, !password.isEmpty { p["password"] = password }
            if let message, !message.isEmpty { p["message"] = message }
            return p
        case .togetherCreate(let title, let isPublic, let maxMembers):
            return [
                "type": "together.create",
                "title": title,
                "isPublic": isPublic,
                "maxMembers": maxMembers,
            ]
        case .togetherLeave:
            return ["type": "together.leave"]
        case .togetherChat(let text):
            return ["type": "together.chat", "text": text]
        case .togetherSearch(let query, let providerId):
            var p: [String: Any] = ["type": "together.search", "query": query]
            if let providerId, !providerId.isEmpty { p["providerId"] = providerId }
            return p
        case .togetherQueueAdd(let searchId, let index, let position):
            return [
                "type": "together.queueAdd",
                "searchId": searchId,
                "index": index,
                "position": position,
            ]
        case .togetherQueueRemove(let itemId):
            return ["type": "together.queueRemove", "itemId": itemId]
        case .togetherQueueMove(let itemId, let toIndex):
            return ["type": "together.queueMove", "itemId": itemId, "toIndex": toIndex]
        case .togetherQueuePlay(let itemId):
            return ["type": "together.queuePlay", "itemId": itemId]
        case .togetherFavorite(let song):
            return ["type": "together.favorite", "song": song.payload]
        case .togetherUnfavorite(let songKey):
            return ["type": "together.unfavorite", "songKey": songKey]
        case .togetherLike:
            return ["type": "together.like"]
        case .togetherPlayback(let action, let position, let mode):
            var p: [String: Any] = ["type": "together.playback", "action": action]
            if let position { p["position"] = position }
            if let mode, !mode.isEmpty { p["mode"] = mode }
            return p
        case .togetherLyricsGet(let songKey):
            return ["type": "together.lyricsGet", "songKey": songKey]
        case .togetherRooms:
            return ["type": "together.rooms"]
        }
    }
}
