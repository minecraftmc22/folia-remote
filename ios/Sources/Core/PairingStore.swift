import Foundation
import UIKit

/** 一台已配对的电脑。token 明文只存本机（电脑端落盘的是 sha256 哈希）。 */
struct ServerEntry: Codable, Identifiable, Equatable {
    var id: String = UUID().uuidString
    var host: String = ""
    var port: Int = 0
    var token: String = ""
    var tokenHash: String = ""
    var name: String = ""

    var displayName: String { name.isEmpty ? "\(host):\(port)" : name }
    var address: String { "\(host):\(port)" }
}

/** 播放页横屏双栏顺序（「设置 - 外观」里选）。 */
enum LandscapeLayout: Int, Codable {
    /** 左控制栏、右歌词（默认）。 */
    case controlsLeftLyricsRight = 0
    /** 左歌词、右控制栏。 */
    case lyricsLeftControlsRight = 1
}

/** 全部本机设置：配对列表 + 本机显示偏好（与 Android 端的 AppSettings 对应）。 */
struct IOSSettings: Codable, Equatable {
    var servers: [ServerEntry] = []
    var activeId: String = ""
    var showTranslation: Bool = false
    /** 播放页屏幕常亮（UIApplication.isIdleTimerDisabled，只挂在播放页）。 */
    var keepScreenOn: Bool = true
    /** 横屏播放页两栏顺序，默认左控制栏右歌词。 */
    var landscapeLayout: LandscapeLayout = .controlsLeftLyricsRight

    private enum CodingKeys: String, CodingKey {
        case servers, activeId, showTranslation, keepScreenOn, landscapeLayout
    }

    init() {}

    // 自定义解码：老用户存下来的 JSON 没有新字段，decodeIfPresent 兜默认值，
    // 否则任一新增字段缺 key 会让整份设置解码失败、配对列表被清空。
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        servers = try c.decodeIfPresent([ServerEntry].self, forKey: .servers) ?? []
        activeId = try c.decodeIfPresent(String.self, forKey: .activeId) ?? ""
        showTranslation = try c.decodeIfPresent(Bool.self, forKey: .showTranslation) ?? false
        keepScreenOn = try c.decodeIfPresent(Bool.self, forKey: .keepScreenOn) ?? true
        landscapeLayout = try c.decodeIfPresent(LandscapeLayout.self, forKey: .landscapeLayout) ?? .controlsLeftLyricsRight
    }
}

/** 配对的失败原因：界面直接把 `errorDescription` 显示出来。 */
enum PairingFailure: LocalizedError {
    case badAddress
    case refused(status: Int, error: String?)

    var errorDescription: String? {
        switch self {
        case .badAddress:
            return "地址不合法"
        case .refused(let status, let error):
            // 电脑端对错误码有语义：expired（码过期）/ invalid-or-expired-code（码不对）。
            return "配对失败（\(status)）：\(error ?? "请重试")"
        }
    }
}

/** 本机配对与偏好存 UserDefaults（JSON）。iOS 端不落 Keychain：token 与电脑端设备表对等，泄露面一致。 */
final class PairingStore: ObservableObject {
    @Published var settings: IOSSettings {
        didSet { persist() }
    }

    private let key = "folia.remote.ios.settings.v1"
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if let raw = defaults.string(forKey: key),
           let data = raw.data(using: .utf8),
           let decoded = try? JSONDecoder().decode(IOSSettings.self, from: data) {
            settings = decoded
        } else {
            settings = IOSSettings()
        }
        // activeId 指向已删掉的电脑时退回第一台。
        if !settings.servers.isEmpty, !settings.servers.contains(where: { $0.id == settings.activeId }) {
            settings.activeId = settings.servers[0].id
        }
    }

    var active: ServerEntry? {
        settings.servers.first { $0.id == settings.activeId }
    }

    func add(_ entry: ServerEntry) {
        // 同 host:port 已配过就覆盖 token，不重复建行。
        if let index = settings.servers.firstIndex(where: { $0.host == entry.host && $0.port == entry.port }) {
            settings.servers[index] = entry
            settings.activeId = entry.id
        } else {
            settings.servers.append(entry)
            settings.activeId = entry.id
        }
    }

    func use(_ id: String) {
        settings.activeId = id
    }

    /**
     * 配对一台电脑：`POST /api/pair` 换 token → 存进列表并切到它。
     *
     * 扫码、局域网、手动输入和外部深链（`fmp://host:port/code`）都走这一条，
     * 配完 `active` 就指向这台，RootView 的 onChange 会自动把会话接上去。
     */
    @discardableResult
    @MainActor
    func pair(host: String, port: Int, code: String) async throws -> ServerEntry {
        guard var components = URLComponents(string: "http://\(host):\(port)/api/pair") else {
            throw PairingFailure.badAddress
        }
        components.queryItems = []
        guard let url = components.url else { throw PairingFailure.badAddress }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let deviceName = UIDevice.current.name.isEmpty ? "iPhone" : UIDevice.current.name
        // 顺带报平台与版本：电脑端设备表里配对完就能显示「iOS 17 · App 1.10.10」。
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "code": code,
            "deviceName": deviceName,
            "platform": "ios",
            "osVersion": UIDevice.current.systemVersion,
            "appVersion": AppInfo.version,
        ])
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        let decoded = try? JSONDecoder().decode(PairResponse.self, from: data)
        guard status == 200, let token = decoded?.token, !token.isEmpty else {
            throw PairingFailure.refused(status: status, error: decoded?.error)
        }
        let entry = ServerEntry(
            host: host,
            port: port,
            token: token,
            tokenHash: decoded?.tokenHash ?? "",
            name: host
        )
        add(entry)
        return entry
    }

    /** 备注：只改本机的显示名，电脑端设备表里的名字不受影响。 */
    func rename(_ id: String, name: String) {
        guard let index = settings.servers.firstIndex(where: { $0.id == id }) else { return }
        var list = settings.servers
        list[index].name = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(40))
        settings.servers = list
    }

    /** 手机主动删电脑：先调 /api/unpair（电脑设备表同步删），成功与否都从本机列表里去掉。 */
    func remove(_ entry: ServerEntry, session: RemoteSession?) {
        if entry.id == settings.activeId {
            settings.activeId = settings.servers.first { $0.id != entry.id }?.id ?? ""
        }
        settings.servers.removeAll { $0.id == entry.id }
        Task { await session?.unpair(host: entry.host, port: entry.port, token: entry.token) }
    }

    private func persist() {
        if let data = try? JSONEncoder().encode(settings), let raw = String(data: data, encoding: .utf8) {
            defaults.set(raw, forKey: key)
        }
    }
}
