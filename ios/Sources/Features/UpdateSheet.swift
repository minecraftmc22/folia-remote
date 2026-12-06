import SwiftUI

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
                    SectionLabel("更新日志")
                    Card {
                        ScrollView {
                            Text(cleanNotes(info.notes))
                                .font(.footnote)
                                .foregroundStyle(.white.opacity(0.75))
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .frame(maxHeight: 260)
                    }
                }
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { dismiss() }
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
}
