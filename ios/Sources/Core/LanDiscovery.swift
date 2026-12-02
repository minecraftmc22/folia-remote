import Foundation

/**
 * 局域网自动发现：往 255.255.255.255:47823（以及各网卡的子网广播地址）发
 * `{"folia":"remote.discover","v":1}`，电脑端只回给发信人一条 announce。
 *
 * 用 BSD socket 而不是 Network.framework：NWConnection 一个连接只对应一个 endpoint，
 * 逐 IP 建连接太重；一个 UDP socket + sendto/recvfrom 一次搞定广播与收应答，
 * 且单播/广播发送都不需要额外 entitlement。
 */
final class LanDiscovery {
    struct Found: Identifiable, Equatable {
        let server: DiscoveredServer
        var id: String { server.id }
    }

    static let port: UInt16 = 47823

    func scan(timeout: TimeInterval = 2.5) async -> [DiscoveredServer] {
        await withCheckedContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                continuation.resume(returning: self.runScan(timeout: timeout))
            }
        }
    }

    private func runScan(timeout: TimeInterval) -> [DiscoveredServer] {
        let sock = socket(AF_INET, SOCK_DGRAM, 0)
        guard sock >= 0 else { return [] }
        defer { close(sock) }

        var broadcast: Int32 = 1
        setsockopt(sock, SOL_SOCKET, SO_BROADCAST, &broadcast, socklen_t(MemoryLayout<Int32>.size))
        // 单次 recv 最长等 400ms：外层循环靠 deadline 控制总时长，还能中途补发探测包。
        var tv = timeval(tv_sec: 0, tv_usec: 400_000)
        setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        let targets = broadcastTargets()
        guard !targets.isEmpty else { return [] }
        let payload = Data(#"{"folia":"remote.discover","v":1}"#.utf8)
        let deadline = Date().addingTimeInterval(timeout)
        var lastSend = Date.distantPast
        var found: [String: DiscoveredServer] = [:]

        let bufferLength = 2048
        var buffer = [UInt8](repeating: 0, count: bufferLength)

        while Date() < deadline {
            // 每 400ms 补发一轮：无线网络丢包不稀奇，Android 端也是这么做的。
            if Date().timeIntervalSince(lastSend) >= 0.4 {
                for target in targets {
                    var addr = sockaddr_in()
                    addr.sin_family = sa_family_t(AF_INET)
                    addr.sin_port = Self.port.bigEndian
                    guard inet_pton(AF_INET, target, &addr.sin_addr) == 1 else { continue }
                    payload.withUnsafeBytes { raw in
                        _ = withUnsafePointer(to: &addr) { pointer in
                            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                                sendto(sock, raw.baseAddress, payload.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                            }
                        }
                    }
                }
                lastSend = Date()
            }

            var from = sockaddr()
            var fromLen = socklen_t(MemoryLayout<sockaddr>.size)
            let received = recvfrom(sock, &buffer, bufferLength, 0, &from, &fromLen)
            guard received > 0 else { continue }
            let data = Data(buffer[0..<received])
            if let server = parseAnnounce(data) {
                found[server.id] = server
            }
        }
        return found.values.sorted { $0.name < $1.name }
    }

    /** 本机所有网卡的子网广播地址 + 全局广播地址。 */
    private func broadcastTargets() -> [String] {
        var targets: Set<String> = ["255.255.255.255"]
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return targets.sorted() }
        defer { freeifaddrs(ifaddr) }

        var pointer = first
        while let current = Optional(pointer) {
            defer { pointer = current.pointee.ifa_next }
            guard let sa = current.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) else { continue }
            let addr = sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee }
            // 只拿本机的 IPv4；广播地址 = 网段前三段 + .255（/24 场景足够，跨网段的广播本来也不通）。
            var host = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            var local = addr
            inet_ntop(AF_INET, &local.sin_addr, &host, socklen_t(INET_ADDRSTRLEN))
            let ip = String(cString: host)
            let parts = ip.split(separator: ".")
            guard parts.count == 4 else { continue }
            targets.insert("\(parts[0]).\(parts[1]).\(parts[2]).255")
        }
        return targets.sorted()
    }

    private func parseAnnounce(_ data: Data) -> DiscoveredServer? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              json["folia"] as? String == "remote.announce" else { return nil }
        let host = json["host"] as? String ?? ""
        let port = (json["port"] as? NSNumber)?.intValue ?? 0
        guard !host.isEmpty, port > 0 else { return nil }
        return DiscoveredServer(
            name: json["name"] as? String ?? "Folia",
            app: json["app"] as? String ?? "",
            version: json["version"] as? String ?? "",
            host: host,
            port: port,
            devices: (json["devices"] as? NSNumber)?.intValue ?? 0
        )
    }
}
