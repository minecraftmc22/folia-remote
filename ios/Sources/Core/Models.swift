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
        }
    }
}
