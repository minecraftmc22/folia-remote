import SwiftUI
import UIKit

/** 一个可用的 iOS 新版本。 */
struct IOSUpdateInfo: Identifiable, Equatable {
    let id = UUID()
    /** 去掉 `ios-v` 前缀的版本号，例如 `1.9.1`。 */
    let version: String
    /** Release 的原始 tag，例如 `ios-v1.9.1`。 */
    let tag: String
    /** 更新日志（Release 说明原文）。 */
    let notes: String
    /** IPA 资产直链（GitHub browser_download_url）。 */
    let ipaUrl: String
    let ipaSize: Int64
    let publishedAt: String

    var ipaSizeMb: Double { Double(ipaSize) / 1048576.0 }
}

/**
 * iOS 应用内更新：查 GitHub 最新 **iOS** Release → TrollStore 一键安装（兜底 Safari 下载）。
 *
 * 和 Android 端 UpdateChecker 同一套思路：这个仓库同时发 Android（`v*`）和 iOS（`ios-v*`）
 * 两端，不能用 `/releases/latest`，拉列表只认 `ios-vX.Y.Z` tag 且带 IPA 资产的那条。
 *
 * 安装走 TrollStore 的系统放大镜链接（`apple-magnifier://install?url=<IPA直链>`）：
 * TrollStore 1.3+ 接管了这个 scheme，点一下就自动下载安装并覆盖旧版、保留数据。
 * 前提是用户在 TrollStore 里开了「URL Scheme Enabled」；没装 TrollStore 时兜底用 Safari
 * 下载 IPA（Sideloadly / AltStore 用户走这条路）。
 */
@MainActor
final class UpdateManager: ObservableObject {
    static let shared = UpdateManager()

    enum State: Equatable {
        case idle
        case checking
        case upToDate          // 已是最新
        case available(IOSUpdateInfo)
        case failed(String)
    }

    @Published var state: State = .idle
    @Published var showSheet = false

    /** 本次启动已经自动查过一次了，别每次回前台都打 GitHub API。 */
    private var autoCheckedThisLaunch = false

    private static let api = "https://api.github.com/repos/minecraftmc22/folia-remote/releases?per_page=50"

    /** 当前安装的版本号（CFBundleShortVersionString）。 */
    var currentVersion: String { AppInfo.version }

    /// 进设置页或首次进主页时调用：拉一次最新版本。
    ///
    /// 只改 `state`，**不**自己打开弹窗——弹窗由发起查询的那个界面自己呈现：
    /// 主页有横幅（点横幅才弹），设置页有「检查更新」行。以前这里统一置
    /// `showSheet = true`，而主页和设置页各挂了一个绑同一个 `showSheet` 的 sheet，
    /// 在设置页点检查更新时两处同时弹，设置页本身又正是主页弹出的 sheet，
    /// UIKit 报「already presenting」直接崩。
    func check(manual: Bool) {
        if !manual && autoCheckedThisLaunch { return }
        autoCheckedThisLaunch = true
        state = .checking
        Task { await refreshState() }
    }

    /// 设置页「检查更新」用：等这次查询结束，返回是否查到了新版本（由它决定弹不弹）。
    @discardableResult
    func checkAndWait() async -> Bool {
        autoCheckedThisLaunch = true
        state = .checking
        await refreshState()
        if case .available = state { return true }
        return false
    }

    private func refreshState() async {
        do {
            let info = try await Self.fetchLatest()
            if Self.isNewer(info.version, than: currentVersion) {
                state = .available(info)
            } else {
                state = .upToDate
            }
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    // ---------------------------------------------------------------- 查

    /// 拉最新的 iOS Release：列表按发布时间倒序，跳过 Android 的 `v*` tag 和没挂 IPA 的条目。
    static func fetchLatest() async throws -> IOSUpdateInfo {
        var request = URLRequest(url: URL(string: api)!)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.setValue("FoliaRemote-iOS/\(AppInfo.version)", forHTTPHeaderField: "User-Agent")
        request.timeoutInterval = 15

        let (data, response) = try await URLSession.shared.data(for: request)
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else {
            throw UpdateError.server(code)
        }
        let releases = try JSONDecoder().decode([GitHubRelease].self, from: data)
        // 不能取「列表里第一个 ios-v」：GitHub 的列表按创建时间倒序，不是按版本号——
        // 老版本重建过 Release 就会排到真正的最新版前面（ios-v1.9.1 重发时就排到了
        // ios-v1.10.1 之前，导致 1.10.0 误判「已是最新」）。要在所有候选里取版本号最大的。
        var best: IOSUpdateInfo?
        for release in releases {
            // 关键：只认 ios-vX.Y.Z，Android 的 vX.Y.Z 在这里被挡掉。
            guard let tag = release.tagName?.trimmingCharacters(in: .whitespaces),
                  let version = normalizeVersion(tag) else { continue }
            guard let asset = release.assets?.first(where: { ($0.name ?? "").hasSuffix(".ipa") }) else { continue }
            let info = IOSUpdateInfo(
                version: version,
                tag: tag,
                notes: String((release.body ?? "").prefix(8000)),
                ipaUrl: asset.downloadUrl ?? "",
                ipaSize: Int64(asset.size ?? 0),
                publishedAt: release.publishedAt ?? ""
            )
            if best == nil || compareVersions(version, best!.version) > 0 {
                best = info
            }
        }
        guard let latest = best else { throw UpdateError.noRelease }
        return latest
    }

    enum UpdateError: LocalizedError {
        case server(Int)
        case noRelease

        var errorDescription: String? {
            switch self {
            case .server(let code): return "服务器返回 \(code)"
            case .noRelease: return "仓库还没有发布过 iOS 版本"
            }
        }
    }

    private struct GitHubRelease: Decodable {
        var tagName: String?
        var body: String?
        var publishedAt: String?
        var assets: [Asset]?

        enum CodingKeys: String, CodingKey {
            case tagName = "tag_name"
            case body
            case publishedAt = "published_at"
            case assets
        }

        struct Asset: Decodable {
            var name: String?
            var size: Int?
            var downloadUrl: String?

            enum CodingKeys: String, CodingKey {
                case name, size
                case downloadUrl = "browser_download_url"
            }
        }
    }

    // ---------------------------------------------------------------- 比

    /// `ios-v1.9.1` → `1.9.1`；不是 iOS tag 格式返回 nil。
    static func normalizeVersion(_ raw: String) -> String? {
        guard raw.hasPrefix("ios-v") else { return nil }
        let version = String(raw.dropFirst("ios-v".count)).trimmingCharacters(in: .whitespaces)
        return version.isEmpty ? nil : version
    }

    /// 逐段比数字：`1.10.0` > `1.9.9`（字符串比较会得出反的结论）。
    static func compareVersions(_ a: String, _ b: String) -> Int {
        let pa = segments(a), pb = segments(b)
        for i in 0..<max(pa.count, pb.count) {
            let x = i < pa.count ? pa[i] : 0
            let y = i < pb.count ? pb[i] : 0
            if x != y { return x < y ? -1 : 1 }
        }
        return 0
    }

    private static func segments(_ version: String) -> [Int] {
        version.split(whereSeparator: { ".-_+ ".contains($0) })
            .compactMap { Int($0.prefix(while: \.isNumber)) }
    }

    /// 远端版本是否比本机新。
    static func isNewer(_ remote: String, than current: String) -> Bool {
        compareVersions(remote, current) > 0
    }

    // ---------------------------------------------------------------- 装

    /// TrollStore 一键安装：打开 `apple-magnifier://install?url=<IPA直链>`。
    /// 返回 false 表示没打开成功（大概率没装 TrollStore 或没开 URL Scheme）。
    @discardableResult
    func installViaTrollStore(_ info: IOSUpdateInfo) async -> Bool {
        // query 参数里的 URL 要整体百分号编码，不然 & 会截断参数。
        let encoded = info.ipaUrl.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? info.ipaUrl
        guard let url = URL(string: "apple-magnifier://install?url=\(encoded)") else { return false }
        let opened = await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            UIApplication.shared.open(url, options: [:]) { ok in
                continuation.resume(returning: ok)
            }
        }
        return opened
    }

    /// 兜底：用 Safari 打开 IPA 直链下载（Sideloadly / AltStore 用户）。
    func openDownloadInSafari(_ info: IOSUpdateInfo) {
        guard let url = URL(string: info.ipaUrl) else { return }
        UIApplication.shared.open(url, options: [:])
    }
}
