import Foundation
import UIKit
import Combine
import SwiftUI

enum ConnectionState: Equatable {
    case idle
    case connecting
    case connected
    case failed(String)
}

/**
 * 与一台电脑的遥控会话：WebSocket 收状态、发命令，HTTP 做配置读写与取消配对。
 *
 * 协议对齐电脑端模组（mods/Just-Enough-Setting/remote/server.cjs）：
 *   - WS 连 `ws://host:port/?token=<token>`，电脑端新连接会先补发 state + config + queue + window；
 *   - 之后收 `kind = state / position / queue / config / window / revoked`，发 JSON 命令；
 *   - 收到 `revoked` 时不再重连——那是电脑端把这台手机删了，重连也是 401。
 */
@MainActor
final class RemoteSession: ObservableObject {
    @Published var connection: ConnectionState = .idle
    @Published var song: SongInfo?
    @Published var playbackState: String = "stopped"
    @Published var position: Double = 0
    @Published var duration: Double = 0
    @Published var coverUrl: String?
    @Published var phone: PhoneLines?
    @Published var lyrics: [LyricLine] = []
    @Published var queue: [QueueItem] = []
    /// 队列总长（可能大于已加载的条数：手机分批加载，一次 500 首）。
    @Published var queueLength: Int = 0
    @Published var queueCurrentIndex: Int = -1
    @Published var queueKind: String = ""
    @Published var queueVersion: String = ""
    @Published var windowAvailable: Bool = false
    @Published var config: ConfigPayload?
    /** 电脑端强调色（「主题颜色跟随电脑端」）：模组 1.6.6 起随 kind:theme 下发，没推时保持 JES 默认绿。 */
    @Published var accentColor: Color = Color(red: 0.494, green: 0.886, blue: 0.659)
    /** 电脑端撤销了这台设备：界面据此清配对回配对页，而不是停在报错上。 */
    @Published var wasRevoked: Bool = false
    /**
     * 电脑端在面板上点了「断开连接」（模组 1.8.1+）：配对还在，但这次不自动重连——
     * 等用户在「我的电脑」里点「连接」。
     */
    @Published var wasDisconnectedByHost: Bool = false

    /** 当前这首是否被喜欢（模组 1.7.0+）。nil = 电脑端没说（旧模组），界面不显示红心。 */
    @Published var liked: Bool?

    /** 队列左侧封面表（键是队列位置，值是封面地址）：随 queueCovers 分片合并。 */
    @Published var queueCovers: [String: String] = [:]

    /** 在线搜索的最近一次应答（「在线搜索」页）。 */
    @Published var omni: IncomingMessage?

    /** 电脑端歌词样式列表 + 当前值（模组 1.7.0+）。 */
    @Published var lyricStyles: IncomingMessage?

    // MARK: 一起听（模组 1.9.0+）
    /** 电脑端当前是否在一间一起听房间里（`together.room.active`）。 */
    @Published var togetherActive: Bool = false
    @Published var togetherRoom: TogetherRoom?
    @Published var togetherMembers: [TogetherMember] = []
    @Published var togetherQueue: [TogetherQueueItem] = []
    @Published var togetherFavorites: [TogetherFavorite] = []
    /** 最近一次播放锚点（`together.room` / `together.playback.playback`）。 */
    @Published var togetherPlayback: TogetherPlayback?
    /** 最近一次播放 tick（`together.playback.tick`），每秒覆盖锚点进度。 */
    @Published var togetherTick: TogetherTick?
    @Published var togetherCanControl: Bool = false
    @Published var togetherCanEditQueue: Bool = false
    @Published var togetherMessages: [TogetherChatMessage] = []
    @Published var togetherLyricsMeta: TogetherLyricsMeta?
    /** 按 songKey 分片重组后的当前歌曲歌词。 */
    @Published var togetherLyrics: [LyricLine] = []
    @Published var togetherLyricsSongKey: String?
    /** 最近一次一起听搜索应答。 */
    @Published var togetherSearch: TogetherSearchData?
    @Published var togetherPublicRooms: [TogetherPublicRoom]?
    @Published var togetherError: TogetherErrorInfo?
    /** 没打开一起听页时收到的聊天条数（首页/设置入口上的红点）。 */
    @Published var togetherUnread: Int = 0
    /** 一起听页是否在前台：为 false 时收到的聊天才计入未读。 */
    @Published var togetherViewActive: Bool = false

    private(set) var server: ServerEntry?
    private var task: URLSessionWebSocketTask?
    private var ticker: Timer?
    /**
     * 进度平滑插值（对齐 Android 端 PlaybackEngine）：服务器每秒推一帧 position，
     * 逐词歌词需要亚秒精度，1Hz 的帧直接驱动会让高亮一次跨好几个词。本地按 5Hz 用
     * 「最后收到的服务器位置 + 距那帧过去的秒数」补帧，逐词才跟得上。
     */
    private var lastServerPosition: Double = 0
    private var lastServerAt: Date = .distantPast
    private var reconnectItem: DispatchWorkItem?
    private let http = URLSession.shared
    private let decoder = JSONDecoder()

    // 一起听：本地插值基准时间（用收到帧的本机时钟，不要求手机和电脑时钟一致）
    private var togetherPlaybackReceivedAt: Date = .distantPast
    private var togetherTickReceivedAt: Date = .distantPast
    /** 分片歌词缓存：songKey -> (chunkIndex -> lines)。 */
    private var togetherLyricsChunks: [String: [Int: [LyricLine]]] = [:]
    /** 每首歌在收的分片总数：chunkCount 变了说明重新分片，先丢掉旧的半截。 */
    private var togetherLyricsChunkTotals: [String: Int] = [:]
    /** 最近一次请求歌词的 songKey（用于丢弃迟到的旧歌分片）。 */
    private var togetherLyricsRequestedKey: String = ""

    // MARK: 连接

    func connect(to entry: ServerEntry) {
        disconnectTaskOnly()
        server = entry
        wasRevoked = false
        wasDisconnectedByHost = false
        connection = .connecting
        guard var components = URLComponents(string: "ws://\(entry.host):\(entry.port)/") else {
            connection = .failed("地址不合法：\(entry.address)")
            return
        }
        // 平台 / 系统版本 / App 版本：电脑端面板上直接显示（模组 1.8.1+ 才认，旧模组忽略）。
        components.queryItems = [
            URLQueryItem(name: "token", value: entry.token),
            URLQueryItem(name: "pl", value: "ios"),
            URLQueryItem(name: "os", value: UIDevice.current.systemVersion),
            URLQueryItem(name: "pv", value: AppInfo.version),
        ]
        guard let url = components.url else {
            connection = .failed("地址不合法：\(entry.address)")
            return
        }
        let task = http.webSocketTask(with: url)
        self.task = task
        task.resume()
        receiveLoop(on: task)
        startTicker()
        NowPlayingManager.shared.activate(session: self)
    }

    /// 手动「刷新远程连接」：立刻重连一次。
    ///
    /// 电脑端在新连接建立后会补发 state / config / queue，所以这一下等于「重新拉一遍全量」。
    /// 连接看着还在、状态却停住（半死 socket）时，比等 3 秒的自动重连干脆。
    func refresh() {
        guard let entry = server else { return }
        connect(to: entry)
    }

    /// 会话里正在等播放列表的下一批：列表尾巴会被反复渲染，不挡住会在同一位置连发请求。
    private var queuePagePending = false

    /// 手动刷新队列：要一份新队列；1.5 秒没等到新版本，说明连接半死，直接重连。
    func refreshQueue() {
        let before = queueVersion
        send(.queue)
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if queueVersion == before { refresh() }
        }
    }

    /// 播放列表滑到已加载的末尾：再要 500 首（电脑端模组 1.8.2+）。
    /// 已经拿全了、或者上一批还没回来就不发；旧模组不认这个命令，界面因此停在已加载的部分。
    func loadMoreQueue() {
        guard !queuePagePending, !queue.isEmpty, queue.count < queueLength else { return }
        queuePagePending = true
        send(.queuePage(offset: queue.count, limit: 500))
        Task { @MainActor in
            // 4 秒还没回音（旧模组）：放开标记，下次滑到底还能再试。
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            queuePagePending = false
        }
    }

    func disconnect() {
        reconnectItem?.cancel()
        reconnectItem = nil
        disconnectTaskOnly()
        NowPlayingManager.shared.clear()
    }

    private func disconnectTaskOnly() {
        ticker?.invalidate()
        ticker = nil
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        connection = .idle
        // 断开清掉会话级临时状态：重连后电脑端会重新推。
        liked = nil
        queueCovers = [:]
        omni = nil
        lyricStyles = nil
        // 一起听也清掉：重连后电脑端会在新连接上重新推 together.room（不在房间则 active:false）。
        resetTogetherState()
    }

    /** 断线重连：3 秒后回连同一台，直到用户切走或被撤销。 */
    private func scheduleReconnect() {
        guard let entry = server, !wasRevoked, !wasDisconnectedByHost else { return }
        reconnectItem?.cancel()
        let item = DispatchWorkItem { [weak self] in
            if let entry = self?.server { self?.connect(to: entry) }
        }
        reconnectItem = item
        DispatchQueue.main.asyncAfter(deadline: .now() + 3, execute: item)
    }

    private func receiveLoop(on task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            guard let self else { return }
            Task { @MainActor in
                // 连接已被换掉：旧 task 的回调直接丢弃，别污染新会话。
                guard self.task === task else { return }
                switch result {
                case .success(let message):
                    if case .string(let text) = message { self.handle(text) }
                    self.connection = .connected
                    self.receiveLoop(on: task)
                case .failure(let error):
                    if self.connection != .idle {
                        self.connection = .failed(error.localizedDescription)
                        self.scheduleReconnect()
                    }
                }
            }
        }
    }

    private func handle(_ text: String) {
        guard let data = text.data(using: .utf8),
              let message = try? decoder.decode(IncomingMessage.self, from: data) else { return }
        switch message.kind {
        case "state":
            if let song = message.song { self.song = song }
            if let state = message.state { playbackState = state }
            if let duration = message.duration, duration > 0 { self.duration = duration }
            if let position = message.position {
                self.position = position
                self.lastServerPosition = position
                self.lastServerAt = Date()
            }
            if let cover = message.coverUrl { coverUrl = cover }
            if let phone = message.phone { self.phone = phone }
            if let lyrics = message.lyrics { self.lyrics = lyrics }
            // 电脑端没说（旧模组）保持上一帧；说了就跟着走（含「取消喜欢」）。
            if message.liked != nil { liked = message.liked }
            // 控制中心 / 锁屏跟随电脑端播放状态。
            NowPlayingManager.shared.sync(
                song: song,
                state: playbackState,
                position: position,
                duration: duration,
                coverProxy: coverProxyURL(coverUrl),
                coverKey: coverUrl
            )
        case "position":
            // duration <= 0 当「这次没说」：同曲保留旧值（与 Android 端同一约定）。
            if let duration = message.duration, duration > 0 { self.duration = duration }
            if let position = message.position {
                self.position = position
                self.lastServerPosition = position
                self.lastServerAt = Date()
            }
            if let state = message.state { playbackState = state }
            if let phone = message.phone { self.phone = phone }
            NowPlayingManager.shared.sync(
                song: self.song,
                state: playbackState,
                position: self.position,
                duration: self.duration,
                coverProxy: coverProxyURL(coverUrl),
                coverKey: coverUrl
            )
        case "queue":
            queue = message.items ?? []
            queueLength = message.length ?? queue.count
            queuePagePending = false
            queueCurrentIndex = message.currentIndex ?? -1
            queueKind = message.queueKind ?? ""
            queueVersion = message.version ?? ""
            // 队列换了版本：旧封面表整表作废（分片会按新 version 重新合并进来）。
            queueCovers = [:]
        case "queuePage":
            // 下一批（模组 1.8.2+）：版本对得上才拼——队列刚被别处改过时这一页是过期的。
            queuePagePending = false
            if message.version == queueVersion, let items = message.items, !items.isEmpty {
                let seen = Set(queue.map { $0.i })
                let fresh = items.filter { !seen.contains($0.i) }
                queue.append(contentsOf: fresh)
                if let length = message.length, length > queueLength { queueLength = length }
            }
        case "queueCovers":
            // 分片下发：同 version 合并；对不上当前版本（乱序 / 迟到）直接丢。
            if message.version == queueVersion, let covers = message.covers {
                queueCovers.merge(covers) { _, new in new }
            }
        case "omni":
            omni = message
        case "lyricStyles":
            lyricStyles = message
        case "config":
            config = ConfigPayload(layout: message.layout, options: message.options)
        case "window":
            windowAvailable = message.available ?? false
        case "theme":
            // 解析不了的值（oklch() 等）保持上一帧：电脑端「没说」不等于「用默认色」。
            if let accent = Self.parseCSSColor(message.accent) {
                accentColor = accent
            }
        // MARK: 一起听（模组 1.9.0+）
        case "together.room":
            applyTogetherRoom(message)
        case "together.playback":
            applyTogetherPlayback(message)
        case "together.queue":
            togetherQueue = message.queue ?? []
        case "together.favorites":
            togetherFavorites = message.favorites ?? []
        case "together.chat":
            // `message` 是聊天对象；与 together.error 的字符串 message 同名，按帧单独解。
            if let envelope = try? decoder.decode(TogetherChatEnvelope.self, from: data),
               let chat = envelope.message {
                appendTogetherChat(chat)
            }
        case "together.chatHistory":
            let history = message.messages ?? []
            togetherMessages = history.count > 200 ? Array(history.suffix(200)) : history
            if togetherViewActive { togetherUnread = 0 }
        case "together.chatClear":
            togetherMessages = []
        case "together.lyrics":
            applyTogetherLyrics(message)
        case "together.search":
            togetherSearch = TogetherSearchData(
                searchId: message.searchId,
                query: message.query,
                providers: message.providers,
                results: message.results,
                error: message.error
            )
        case "together.publicRooms":
            togetherPublicRooms = message.rooms ?? []
        case "together.error":
            let detail = (try? decoder.decode(TogetherErrorEnvelope.self, from: data))?.message
            let code = message.error ?? "error"
            if code == "lyrics-not-found" {
                // 歌词找不到不弹全局错误：给请求的那首歌记一份空歌词，界面显示「没有同步歌词」。
                let key = togetherLyricsRequestedKey
                if !key.isEmpty {
                    togetherLyricsChunks.removeValue(forKey: key)
                    togetherLyricsChunkTotals.removeValue(forKey: key)
                    togetherLyricsSongKey = key
                    togetherLyrics = []
                }
            } else {
                togetherError = TogetherErrorInfo(
                    code: code,
                    message: detail,
                    requestId: message.requestId
                )
            }
        case "revoked":
            wasRevoked = true
            disconnect()
        case "disconnected":
            // 电脑端只是把本机请下线，配对还在：不自动重连，等用户手动点「连接」。
            wasDisconnectedByHost = true
            disconnect()
        default:
            break
        }
    }

    // MARK: 一起听状态处理

    /** 整份房间快照（`together.room`）：字段全量覆盖，active:false 时清空房间状态。 */
    private func applyTogetherRoom(_ message: IncomingMessage) {
        let active = message.active ?? (message.room != nil)
        guard active else {
            clearTogetherRoomState()
            return
        }
        let now = Date()
        let previousRoomId = togetherRoom?.id
        let changed = message.room != nil && message.room?.id != previousRoomId
        togetherActive = true
        if let room = message.room { togetherRoom = room }
        togetherMembers = message.members ?? []
        togetherQueue = message.queue ?? []
        togetherFavorites = message.favorites ?? []
        // JES 的 together.room 带的是电脑端缓存的上一帧锚点，实时进度在 room.tick 里：
        // 同一锚点（seq / 歌曲 / 状态都没变）时绝不能拿它覆盖，否则每次房间帧进度都会跳回去。
        if let playback = message.playback {
            if changed || shouldAdoptTogetherPlayback(playback) {
                togetherPlayback = playback
                togetherPlaybackReceivedAt = now
                togetherTick = nil
                togetherTickReceivedAt = .distantPast
            }
        } else if changed || togetherPlayback != nil || togetherTick != nil {
            togetherPlayback = nil
            togetherPlaybackReceivedAt = .distantPast
            togetherTick = nil
            togetherTickReceivedAt = .distantPast
        }
        togetherCanControl = message.canControl ?? false
        togetherCanEditQueue = message.canEditQueue ?? false
        let snapshotMessages = message.messages ?? []
        togetherMessages = snapshotMessages.count > 200
            ? Array(snapshotMessages.suffix(200))
            : snapshotMessages
        togetherLyricsMeta = message.lyricsMeta
        if changed {
            // 换房间：上一个房间的歌词/搜索/错误/未读都不能带过来。
            togetherLyrics = []
            togetherLyricsSongKey = nil
            togetherLyricsRequestedKey = ""
            togetherLyricsChunks.removeAll()
            togetherLyricsChunkTotals.removeAll()
            togetherSearch = nil
            togetherError = nil
            togetherUnread = 0
        }
    }

    /**
     * 房间快照里的播放锚点要不要覆盖当前锚点。
     *
     * 同一 seq / 歌曲 / 状态时保留现有锚点与 tick（以及本地插值基准时间）。seq 两边都有时
     * 还要挡掉 seq 更小的乱序旧锚点；缺 seq 时退回比较 songKey 与 state。
     */
    private func shouldAdoptTogetherPlayback(_ incoming: TogetherPlayback) -> Bool {
        guard let current = togetherPlayback else { return true }
        if let incomingSeq = incoming.seq, let currentSeq = current.seq {
            if incomingSeq < currentSeq { return false }
            if incomingSeq > currentSeq { return true }
        }
        let incomingKey = incoming.song?.songKey ?? ""
        let currentKey = current.song?.songKey ?? ""
        if incomingKey != currentKey { return true }
        let incomingState = incoming.state ?? "stopped"
        let currentState = current.state ?? "stopped"
        return incomingState != currentState
    }

    /** `together.playback`：要么带新锚点（可带 tick），要么只带每秒 tick。 */
    private func applyTogetherPlayback(_ message: IncomingMessage) {
        let now = Date()
        if let playback = message.playback {
            togetherPlayback = playback
            togetherPlaybackReceivedAt = now
            togetherTick = message.tick
            togetherTickReceivedAt = message.tick != nil ? now : .distantPast
            return
        }
        guard let tick = message.tick else { return }
        // 乱序帧：比当前锚点旧的 tick 直接丢（seq 为 0 视为未填）。
        if let anchorSeq = togetherPlayback?.seq, let tickSeq = tick.seq, tickSeq > 0, tickSeq < anchorSeq {
            return
        }
        togetherTick = tick
        togetherTickReceivedAt = now
    }

    private func appendTogetherChat(_ chat: TogetherChatMessage) {
        if !chat.id.isEmpty && togetherMessages.contains(where: { $0.id == chat.id }) { return }
        togetherMessages.append(chat)
        if togetherMessages.count > 200 {
            togetherMessages.removeFirst(togetherMessages.count - 200)
        }
        if !chat.isSystem && !togetherViewActive {
            togetherUnread += 1
        }
    }

    /**
     * `together.lyrics` 分片重组：按 songKey 收齐 chunkIndex 0..<chunkCount 后拼成整份歌词。
     * 缺少 chunkIndex/chunkCount 的帧（或 chunkCount <= 1）按整份直接应用。
     */
    private func applyTogetherLyrics(_ message: IncomingMessage) {
        let key = message.songKey ?? ""
        let lines = message.lines ?? []
        // 没有 songKey 的分块无法归到某首歌：Android 端同样忽略。
        guard !key.isEmpty else { return }
        let total = max(message.chunkCount ?? 1, 1)
        let index = message.chunkIndex ?? 0
        let wanted = togetherLyricsRequestedKey == key
            || togetherLyricsRequestedKey.isEmpty
            || togetherCurrentSongKey == key
        if total <= 1 {
            togetherLyricsChunks.removeValue(forKey: key)
            togetherLyricsChunkTotals.removeValue(forKey: key)
            guard wanted else { return }
            togetherLyricsSongKey = key
            togetherLyrics = lines
            return
        }
        guard index >= 0, index < total else { return }
        // 同一首歌的分片总数变了（歌词更新或重新分片）：丢掉旧的半截，避免两套分片混拼。
        if let storedTotal = togetherLyricsChunkTotals[key], storedTotal != total {
            togetherLyricsChunks.removeValue(forKey: key)
        }
        togetherLyricsChunkTotals[key] = total
        var chunks = togetherLyricsChunks[key] ?? [:]
        chunks[index] = lines
        togetherLyricsChunks[key] = chunks
        guard chunks.count >= total else { return }
        togetherLyricsChunks.removeValue(forKey: key)
        togetherLyricsChunkTotals.removeValue(forKey: key)
        guard wanted else { return }
        var combined: [LyricLine] = []
        for chunkIndex in 0..<total {
            combined.append(contentsOf: chunks[chunkIndex] ?? [])
        }
        togetherLyricsSongKey = key
        togetherLyrics = combined
    }

    /** 清掉房间内状态（离开 / 电脑端不在房间）。保留公开房间列表与错误提示。 */
    private func clearTogetherRoomState() {
        togetherActive = false
        togetherRoom = nil
        togetherMembers = []
        togetherQueue = []
        togetherFavorites = []
        togetherPlayback = nil
        togetherTick = nil
        togetherPlaybackReceivedAt = .distantPast
        togetherTickReceivedAt = .distantPast
        togetherCanControl = false
        togetherCanEditQueue = false
        togetherMessages = []
        togetherLyricsMeta = nil
        togetherLyrics = []
        togetherLyricsSongKey = nil
        togetherLyricsRequestedKey = ""
        togetherLyricsChunks.removeAll()
        togetherLyricsChunkTotals.removeAll()
        togetherSearch = nil
        togetherUnread = 0
    }

    /** 断开 / 重连 / 撤销时清掉全部一起听状态（含公开房间与错误）。 */
    private func resetTogetherState() {
        clearTogetherRoomState()
        togetherPublicRooms = nil
        togetherError = nil
    }

    // MARK: 一起听状态查询（界面用）

    var togetherCurrentSong: TogetherSong? { togetherPlayback?.song }
    var togetherCurrentSongKey: String { togetherPlayback?.song?.songKey ?? "" }

    /** 不旧于当前锚点的 tick；锚点更新后旧 tick 自动失效（seq 为 0 视为未填）。 */
    private var activeTogetherTick: TogetherTick? {
        guard let tick = togetherTick else { return nil }
        if let anchorSeq = togetherPlayback?.seq, let tickSeq = tick.seq, tickSeq > 0, tickSeq < anchorSeq {
            return nil
        }
        return tick
    }

    var togetherState: String {
        if let tick = activeTogetherTick, let state = tick.state { return state }
        return togetherPlayback?.state ?? "stopped"
    }

    var togetherDuration: Double {
        if let tick = activeTogetherTick, let duration = tick.duration, duration > 0 { return duration }
        if let duration = togetherPlayback?.duration, duration > 0 { return duration }
        return 0
    }

    var togetherLoopMode: String {
        if let tick = activeTogetherTick, let mode = tick.loopMode { return mode }
        return togetherPlayback?.loopMode ?? "off"
    }

    /**
     * 一起听当前播放位置（秒）：以最近一帧锚点 / tick 为基准，播放中用本机时钟补帧。
     * 用「收到帧的时刻」而不是帧里的 serverTime 作基准：手机和电脑时钟可能不一致。
     */
    func togetherCurrentPosition(now: Date = Date()) -> Double {
        let state = togetherState
        let duration = togetherDuration
        var base: Double
        var elapsed: TimeInterval
        if let tick = activeTogetherTick {
            base = tick.position ?? togetherPlayback?.position ?? 0
            elapsed = now.timeIntervalSince(togetherTickReceivedAt)
        } else if let playback = togetherPlayback {
            base = playback.position ?? 0
            elapsed = now.timeIntervalSince(togetherPlaybackReceivedAt)
        } else {
            return 0
        }
        if state == "playing" {
            base += max(0, elapsed)
        }
        base = max(0, base)
        if duration > 0 && base > duration { base = duration }
        return base
    }

    func togetherIsFavorite(_ songKey: String) -> Bool {
        !songKey.isEmpty && togetherFavorites.contains {
            $0.songKey == songKey || $0.song?.songKey == songKey
        }
    }

    // MARK: 进度本地推算

    /** 解析电脑端给的 CSS 颜色串：只认 #RRGGBB / RRGGBB / #AARRGGBB / AARRGGBB。 */
    static func parseCSSColor(_ value: String?) -> Color? {
        var text = (value ?? "").trimmingCharacters(in: .whitespaces)
        if text.hasPrefix("#") { text.removeFirst() }
        let argb: UInt64?
        switch text.count {
        case 6: argb = UInt64(text, radix: 16).map { 0xFF000000 | $0 }
        case 8: argb = UInt64(text, radix: 16)
        default: argb = nil
        }
        guard let argb else { return nil }
        return Color(
            red: Double((argb >> 16) & 0xFF) / 255,
            green: Double((argb >> 8) & 0xFF) / 255,
            blue: Double(argb & 0xFF) / 255,
            opacity: Double((argb >> 24) & 0xFF) / 255
        )
    }

    /**
     * 5Hz 本地插值（对齐 Android 端 PlaybackEngine.startTicker）：电脑端每秒才推一帧 position，
     * 逐词歌词按词时间戳高亮，1Hz 一跳会一次跨掉好几个词（一句 3 秒的歌词只采样 3 次）。
     * 这里以最后一帧服务器位置为基准、用本地时钟补足帧间时间，把高亮精度提到 0.2 秒。
     */
    private func startTicker() {
        ticker?.invalidate()
        let timer = Timer(timeInterval: 0.2, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.playbackState == "playing", self.duration > 0 else { return }
                let elapsed = Date().timeIntervalSince(self.lastServerAt)
                // 服务器帧迟到/时钟回拨时 elapsed 可能为负，夹到 0，避免进度倒退。
                var next = self.lastServerPosition + max(0, elapsed)
                if next >= self.duration { next = self.duration }
                self.position = next
            }
        }
        RunLoop.main.add(timer, forMode: .common)
        ticker = timer
    }

    // MARK: 命令

    func send(_ command: RemoteCommand) {
        guard let task = task else { return }
        guard JSONSerialization.isValidJSONObject(command.payload),
              let data = try? JSONSerialization.data(withJSONObject: command.payload) else { return }
        task.send(.string(String(data: data, encoding: .utf8) ?? "")) { _ in }
    }

    // MARK: 一起听命令

    func joinTogether(code: String, password: String?, message: String?) {
        let trimmedCode = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedCode.isEmpty else { return }
        let trimmedPassword = password?.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedMessage = message?.trimmingCharacters(in: .whitespacesAndNewlines)
        togetherError = nil
        send(.togetherJoin(
            code: trimmedCode,
            password: (trimmedPassword?.isEmpty == false) ? trimmedPassword : nil,
            message: (trimmedMessage?.isEmpty == false) ? trimmedMessage : nil
        ))
    }

    func createTogether(title: String, isPublic: Bool, maxMembers: Int) {
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedTitle.isEmpty else { return }
        togetherError = nil
        send(.togetherCreate(title: trimmedTitle, isPublic: isPublic, maxMembers: maxMembers))
    }

    func leaveTogether() {
        togetherError = nil
        send(.togetherLeave)
    }

    func sendTogetherChat(text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        togetherError = nil
        send(.togetherChat(text: trimmed))
    }

    func searchTogether(query: String, providerId: String?) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        togetherError = nil
        send(.togetherSearch(query: trimmed, providerId: providerId))
    }

    func togetherAddToQueue(searchId: String, index: Int, position: String) {
        guard !searchId.isEmpty else { return }
        togetherError = nil
        send(.togetherQueueAdd(searchId: searchId, index: index, position: position))
    }

    func togetherRemoveQueueItem(itemId: String) {
        guard !itemId.isEmpty else { return }
        togetherError = nil
        send(.togetherQueueRemove(itemId: itemId))
    }

    func togetherMoveQueueItem(itemId: String, toIndex: Int) {
        guard !itemId.isEmpty, toIndex >= 0 else { return }
        togetherError = nil
        send(.togetherQueueMove(itemId: itemId, toIndex: toIndex))
    }

    func togetherPlayQueueItem(itemId: String) {
        guard !itemId.isEmpty else { return }
        togetherError = nil
        send(.togetherQueuePlay(itemId: itemId))
    }

    func favoriteTogether(song: TogetherSong) {
        guard !song.songKey.isEmpty else { return }
        togetherError = nil
        send(.togetherFavorite(song: song))
    }

    func unfavoriteTogether(songKey: String) {
        guard !songKey.isEmpty else { return }
        togetherError = nil
        send(.togetherUnfavorite(songKey: songKey))
    }

    /// 切换当前播放歌曲的收藏状态（服务端 `together.like` 语义）。
    func likeTogetherCurrent() {
        togetherError = nil
        send(.togetherLike)
    }

    func controlTogetherPlayback(action: String, position: Double?, mode: String?) {
        togetherError = nil
        send(.togetherPlayback(action: action, position: position, mode: mode))
    }

    func seekTogether(to seconds: Double) {
        let clamped = max(0, seconds)
        togetherError = nil
        send(.togetherPlayback(action: "seek", position: clamped, mode: nil))
    }

    /// 向电脑端要当前歌曲的同步歌词；先清掉旧歌的分片缓存。
    func requestTogetherLyrics(songKey: String) {
        let key = songKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { return }
        if togetherError?.code == "lyrics-not-found" { togetherError = nil }
        togetherLyricsRequestedKey = key
        if togetherLyricsSongKey != key || togetherLyrics.isEmpty {
            togetherLyrics = []
            togetherLyricsSongKey = nil
        }
        togetherLyricsChunks.removeAll()
        togetherLyricsChunkTotals.removeAll()
        send(.togetherLyricsGet(songKey: key))
    }

    /// 拉公开房间列表（应答是 `together.publicRooms`）。
    func requestTogetherRooms() {
        send(.togetherRooms)
    }

    func clearTogetherError() {
        togetherError = nil
    }

    func markTogetherChatRead() {
        togetherUnread = 0
    }

    // MARK: HTTP

    private func apiURL(_ path: String, entry: ServerEntry, query: [URLQueryItem] = []) -> URL? {
        var components = URLComponents(string: "http://\(entry.host):\(entry.port)\(path)")
        components?.queryItems = [URLQueryItem(name: "token", value: entry.token)] + query
        return components?.url
    }

    /** 封面代理：走电脑端转发（带 token），手机不用直连音源。 */
    func coverProxyURL(_ coverUrl: String?) -> URL? {
        guard let entry = server, let coverUrl, !coverUrl.isEmpty else { return nil }
        return apiURL("/api/cover", entry: entry, query: [URLQueryItem(name: "url", value: coverUrl)])
    }

    func loadConfig() async -> ConfigPayload? {
        guard let entry = server, let url = apiURL("/api/settings", entry: entry) else { return nil }
        do {
            let (data, response) = try await http.data(from: url)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200 else { return nil }
            return try decoder.decode(ConfigResponse.self, from: data).payload
        } catch {
            return nil
        }
    }

    /** 提交 SMTC 配置补丁；电脑端校验落盘后会把归一化的真值经 kind:config 广播回来。 */
    func applyConfig(_ payload: ConfigPayload) async -> Bool {
        guard let entry = server, let url = apiURL("/api/settings", entry: entry) else { return false }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try? JSONEncoder().encode(payload)
        do {
            let (_, response) = try await http.data(for: request)
            return (response as? HTTPURLResponse)?.statusCode == 200
        } catch {
            return false
        }
    }

    func unpair(host: String, port: Int, token: String) async {
        var components = URLComponents(string: "http://\(host):\(port)/api/unpair")
        components?.queryItems = [URLQueryItem(name: "token", value: token)]
        guard let url = components?.url else { return }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        _ = try? await http.data(for: request)
    }
}

private struct ConfigResponse: Codable {
    var ok: Bool?
    var layout: LayoutConfig?
    var options: OptionsConfig?

    var payload: ConfigPayload? {
        // 没配过任何东西时电脑端会回空对象：此时不该拿空配置盖掉已有 UI 状态。
        (layout != nil || options != nil) ? ConfigPayload(layout: layout, options: options) : nil
    }
}
