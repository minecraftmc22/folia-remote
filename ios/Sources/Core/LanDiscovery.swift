import Foundation

/**
 * 局域网自动发现：往 255.255.255.255:47823（以及各网卡的子网广播地址）发
 * `{"folia":"remote.discover","v":1}`，电脑端只回给发信人一条 announce。
 *
 * 用 BSD socket 而不是 Network.framework：NWConnection 一个连接只对应一个 endpoint，
 * 逐 IP 建连接太重；一个 UDP socket + sendto/recvfrom 一次搞定广播与收应答。
 *
 * 注意 iOS 14 起，广播/组播在部分系统版本上还要求 `com.apple.developer.networking.multicast`
 * 授权（侧载包通常没有），这时 sendto 会返回 EACCES —— 这里会把 errno 带回界面，
 * 让用户改用「手动输入」，而不是对着一个永远空的列表。
 *
 * 这里所有指针都走 `withUnsafeMutableBytes` / `sockaddr_storage`：早先版本把 `[UInt8]`
 * 和一个 16 字节的 `sockaddr` 直接交给 `recvfrom`，收包时内核按 2048 字节往里写，
 * 会踩到数组/栈之外的内存——「搜索」一点就闪退多半就是它。失败原因现在也会带回去
 * （拿不到 socket / 广播发不出去 / 本地网络权限被拒），而不是悄悄返回空列表。
 */
struct LanScanResult {
    var servers: [DiscoveredServer]
    /// 扫描本身出了问题时的原因；正常扫完（哪怕一台都没搜到）是 nil。
    var error: String?
}

final class LanDiscovery {
    static let port: UInt16 = 47823

    /// 一次扫描：最多等 `timeout` 秒，期间每 0.4 秒补发一轮广播（无线丢包很常见）。
    func scan(timeout: TimeInterval = 2.5) async -> LanScanResult {
        await withCheckedContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                continuation.resume(returning: Self.runScan(timeout: timeout))
            }
        }
    }

    // MARK: - 真正的扫描（后台线程）

    private static func runScan(timeout: TimeInterval) -> LanScanResult {
        let fd = socket(AF_INET, SOCK_DGRAM, 0)
        guard fd >= 0 else {
            return LanScanResult(servers: [], error: "打不开 UDP 套接字（errno \(errno)）")
        }
        defer { close(fd) }

        var on: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &on, socklen_t(MemoryLayout<Int32>.size))
        // 单次 recv 最多等 300ms：外层靠 deadline 控制总时长，还能中途补发探测包。
        var tv = timeval(tv_sec: 0, tv_usec: 300_000)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        let targets = broadcastTargets()
        guard !targets.isEmpty else {
            return LanScanResult(servers: [], error: "没找到可用的网卡地址")
        }

        let payload = [UInt8](#"{"folia":"remote.discover","v":1}"#.utf8)
        var found: [String: DiscoveredServer] = [:]
        let deadline = Date().addingTimeInterval(max(0.5, timeout))
        var lastSend = Date.distantPast
        var buffer = [UInt8](repeating: 0, count: 2048)
        /// 广播发不出去时最后一次的 errno：一次都没发成功才把它报给界面。
        var sendErrno: Int32 = 0
        var sentAny = false

        while Date() < deadline {
            if Date().timeIntervalSince(lastSend) >= 0.4 {
                for target in targets {
                    var addr = sockaddr_in()
                    addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
                    addr.sin_family = sa_family_t(AF_INET)
                    addr.sin_port = Self.port.bigEndian
                    guard inet_pton(AF_INET, target, &addr.sin_addr) == 1 else { continue }
                    let sent = withUnsafePointer(to: &addr) { pointer -> Int in
                        pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                            sendto(fd, payload, payload.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                        }
                    }
                    if sent >= 0 {
                        sentAny = true
                    } else {
                        sendErrno = errno
                    }
                }
                lastSend = Date()
            }

            // 收包：缓冲区走 withUnsafeMutableBytes（指针指向真正的元素存储），对端地址放进
            // sockaddr_storage（128 字节、已对齐）——内核再怎么写都不会越界。
            var storage = sockaddr_storage()
            var fromLength = socklen_t(MemoryLayout<sockaddr_storage>.size)
            let received = buffer.withUnsafeMutableBytes { raw -> Int in
                guard let base = raw.baseAddress else { return -1 }
                return withUnsafeMutablePointer(to: &storage) { storagePointer in
                    storagePointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        recvfrom(fd, base, raw.count, 0, sa, &fromLength)
                    }
                }
            }
            guard received > 0, received <= buffer.count else { continue }
            let data = Data(buffer[0..<received])
            if let server = parseAnnounce(data) {
                found[server.id] = server
            }
        }

        if !sentAny && sendErrno != 0 {
            // 常见是 EPERM / EACCES：iOS 的「本地网络」权限被拒。给界面一句能做点什么的话。
            return LanScanResult(
                servers: [],
                error: "广播发不出去（errno \(sendErrno)）：请在 设置 → 隐私与安全性 → 本地网络 里允许本 App，或改用「手动输入」"
            )
        }
        return LanScanResult(servers: found.values.sorted { $0.name < $1.name }, error: nil)
    }

    /** 本机所有网卡的子网广播地址 + 全局广播地址。 */
    private static func broadcastTargets() -> [String] {
        var targets: Set<String> = ["255.255.255.255"]
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return targets.sorted() }
        defer { freeifaddrs(ifaddr) }

        var pointer: UnsafeMutablePointer<ifaddrs>? = first
        while let current = pointer {
            defer { pointer = current.pointee.ifa_next }
            guard let sa = current.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) else { continue }
            // 只拿本机的 IPv4；广播地址 = 网段前三段 + .255（/24 场景足够，跨网段的广播本来也不通）。
            var host = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            var sinAddr = sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
            guard inet_ntop(AF_INET, &sinAddr, &host, socklen_t(INET_ADDRSTRLEN)) != nil else { continue }
            let ip = String(cString: host)
            let parts = ip.split(separator: ".")
            guard parts.count == 4 else { continue }
            targets.insert("\(parts[0]).\(parts[1]).\(parts[2]).255")
        }
        return targets.sorted()
    }

    private static func parseAnnounce(_ data: Data) -> DiscoveredServer? {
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
