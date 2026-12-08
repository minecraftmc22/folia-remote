import SwiftUI

/**
 * 兜底页：`showSheet` 被打开时状态已经不是「有新版本」（比如期间又被查了一次）。
 * 只给一个能关掉的页面，别让主页那张弹窗变成一片空白。
 */
struct UpdateUnavailableView: View {
    @ObservedObject private var updater = UpdateManager.shared

    var body: some View {
        VStack(spacing: 14) {
            Text("没有可用的更新").foregroundStyle(.white)
            Button("关闭") { updater.showSheet = false }
                .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background())
        .preferredColorScheme(.dark)
    }
}

/** 发现新版本时的弹窗：版本号、体积、更新日志 + TrollStore 安装 / Safari 下载。 */
struct UpdateSheet: View {
    @ObservedObject var updater = UpdateManager.shared
    let info: IOSUpdateInfo
    let accent: Color
    @Environment(\.dismiss) private var dismiss
    @State private var trollFailed = false

    var body: some View {
        NavigationView {
            ScreenScaffold(title: "发现新版本", subtitle: "\(updater.currentVersion) → \(info.version)") {
                Card {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Folia 遥控 iOS \(info.version)")
                                .font(.headline).foregroundStyle(.white)
                            Spacer()
                            if info.ipaSize > 0 {
                                Text(String(format: "%.1f MB", info.ipaSizeMb))
                                    .font(.footnote).foregroundStyle(.white.opacity(0.5))
                            }
                        }
                        Text("TrollStore 安装会自动下载并覆盖旧版，配对的电脑等数据全部保留。")
                            .font(.caption).foregroundStyle(.white.opacity(0.45))
                    }
                }

                // 两个安装方式
                Card {
                    Button {
                        Task {
                            let ok = await updater.installViaTrollStore(info)
                            if !ok { trollFailed = true }
                        }
                    } label: {
                        Label("用 TrollStore 安装", systemImage: "square.and.arrow.down.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(accent)

                    Button {
                        updater.openDownloadInSafari(info)
                    } label: {
                        Label("Safari 下载 IPA（Sideloadly / AltStore 用）", systemImage: "safari")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)

                    Text("用 TrollStore 前请在 TrollStore 设置里开启「URL Scheme Enabled」。")
                        .font(.caption2).foregroundStyle(.white.opacity(0.4))
                }

                if !info.notes.isEmpty {
                    SectionLabel(noteSectionLabel)
                    Card {
                        ScrollView {
                            VStack(alignment: .leading, spacing: 10) {
                                if noteSections.isEmpty {
                                    // 解析不出小节（说明格式变了）就原样铺出来，别给空白。
                                    Text(cleanNotes(info.notes))
                                        .font(.footnote)
                                        .foregroundStyle(.white.opacity(0.75))
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                } else {
                                    ForEach(noteSections, id: \.version) { section in
                                        VStack(alignment: .leading, spacing: 4) {
                                            Text("v\(section.version)")
                                                .font(.caption)
                                                .fontWeight(.semibold)
                                                .foregroundColor(accent)
                                            Text(cleanNotes(section.body))
                                                .font(.footnote)
                                                .foregroundStyle(.white.opacity(0.75))
                                                .frame(maxWidth: .infinity, alignment: .leading)
                                        }
                                    }
                                }
                            }
                        }
                        .frame(maxHeight: 260)
                    }
                }
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    // 同时把 showSheet 归零：这个弹窗现在由 RootView 用 isPresented 呈现，
                    // 只 dismiss() 在某些系统版本上不会回写绑定，会立刻又弹一次。
                    Button("关闭") {
                        updater.showSheet = false
                        dismiss()
                    }
                }
            }
            .alert("打不开 TrollStore", isPresented: $trollFailed) {
                Button("好", role: .cancel) {}
            } message: {
                Text("设备上可能没装 TrollStore，或它设置里的「URL Scheme Enabled」没开。可以先用 Safari 下载 IPA，再从文件 App 里用 TrollStore 打开。")
            }
        }
        .preferredColorScheme(.dark)
    }

    /// 日志里的 Markdown 标记（#、*、`）在纯文本里就是噪音，粗清一下再显示。
    private func cleanNotes(_ raw: String) -> String {
        raw.replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: "`", with: "")
            .replacingOccurrences(of: #"^\s*#+\s*"#, with: "", options: .regularExpression)
    }

    // MARK: - 只显示「当前版本 → 新版本」之间的日志

    /// Release 说明里的一节：标题带的版本号 + 正文。
    private struct NotesSection {
        let version: String
        let body: String
    }

    private static let headingPattern = #"^\s{0,3}#{1,6}\s+"#
    private static let versionPattern = #"\d+\.\d+\.\d+"#

    /// 比本机新、且不高于目标版本的那几节，按版本从旧到新排。
    ///
    /// Release 说明是逐版累加的（最新一条里还留着旧版本段落），全铺出来等于让用户
    /// 从几个月前读起。这里按标题切节、抓标题里的版本号再筛。
    private var noteSections: [NotesSection] {
        let current = updater.currentVersion
        var unique: [NotesSection] = []
        for section in Self.splitNotes(info.notes) {
            guard UpdateManager.compareVersions(section.version, current) > 0,
                  !unique.contains(where: { $0.version == section.version }) else { continue }
            unique.append(section)
        }
        return unique.sorted {
            UpdateManager.compareVersions($0.version, $1.version) < 0
        }
    }

    private var noteSectionLabel: String {
        let sections = noteSections
        guard sections.count > 1, let first = sections.first, let last = sections.last else {
            return "更新日志"
        }
        return "更新日志 · \(first.version) → \(last.version)"
    }

    /// 按 Markdown 标题切节；标题里没有 x.y.z 的段落（安装说明、页脚）丢掉。
    private static func splitNotes(_ raw: String) -> [NotesSection] {
        var result: [NotesSection] = []
        var heading: String?
        var lines: [String] = []

        func flush() {
            guard let title = heading else { return }
            if let range = title.range(of: versionPattern, options: .regularExpression) {
                let body = lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
                result.append(NotesSection(version: String(title[range]), body: body))
            }
            lines.removeAll()
        }

        for line in raw.components(separatedBy: .newlines) {
            if line.range(of: headingPattern, options: .regularExpression) != nil {
                flush()
                heading = line.replacingOccurrences(
                    of: headingPattern,
                    with: "",
                    options: .regularExpression,
                )
            } else if heading != nil {
                lines.append(line)
            }
        }
        flush()
        return result
    }
}
