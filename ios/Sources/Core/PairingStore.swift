import Foundation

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

/** 全部本机设置：配对列表 + 本机显示偏好（与 Android 端的 AppSettings 对应）。 */
struct IOSSettings: Codable, Equatable {
    var servers: [ServerEntry] = []
    var activeId: String = ""
    var showTranslation: Bool = false
    /** 播放页屏幕常亮（UIApplication.isIdleTimerDisabled，只挂在播放页）。 */
    var keepScreenOn: Bool = true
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
