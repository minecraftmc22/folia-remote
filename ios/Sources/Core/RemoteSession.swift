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
