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

    // queue
    var items: [QueueItem]?
    var length: Int?
    var currentIndex: Int?
    var queueKind: String?
    var version: String?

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

    // revoked
    var reason: String?

    // position 里没有 kind 之外的标记字段也没关系，电脑端每条都带 kind。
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

// MARK: - 命令构造

enum RemoteCommand {
    case toggle, play, pause, next, previous, queue
    case seek(seconds: Double)
    case playItem(index: Int, ref: String)
    case moveQueue(from: Int, to: Int, version: String)

    var payload: [String: Any] {
        switch self {
        case .toggle: return ["type": "toggle"]
        case .play: return ["type": "play"]
        case .pause: return ["type": "pause"]
        case .next: return ["type": "next"]
        case .previous: return ["type": "previous"]
        case .queue: return ["type": "queue"]
        case .seek(let s): return ["type": "seek", "seconds": s]
        case .playItem(let index, let ref):
            return ["type": "playItem", "index": index, "ref": ref]
        case .moveQueue(let from, let to, let version):
            return ["type": "moveQueue", "from": from, "to": to, "version": version]
        }
    }
}
