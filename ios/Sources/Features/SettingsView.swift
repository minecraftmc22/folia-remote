import SwiftUI

/** 设置页：电脑列表（切换 / 取消配对）、本机偏好（常亮 / 译文）、SMTC 编排入口、关于。 */
struct SettingsView: View {
    @ObservedObject var store: PairingStore
    @ObservedObject var session: RemoteSession
    @ObservedObject var nowPlaying = NowPlayingManager.shared
    @Environment(\.dismiss) private var dismiss

    @State private var pendingRemove: ServerEntry?
    // isPresented 不能从 pendingRemove 派生：iOS 15/16 点确认按钮时 SwiftUI 先置 false
    // 再执行按钮动作，pendingRemove 会被提前清空，导致「取消配对」永远删不掉。
    @State private var showRemoveAlert = false
    @State private var showAddPair = false
    @State private var showEditor = false

    var body: some View {
        NavigationView {
            ScreenScaffold(title: "设置", subtitle: "配对的电脑、显示偏好与 SMTC 编排") {
                SectionLabel("我的电脑（\(store.settings.servers.count)）")
                if store.settings.servers.isEmpty {
                    Card { Text("还没有配对过电脑").foregroundStyle(.white) }
                } else {
                    ForEach(store.settings.servers) { entry in
                        serverRow(entry)
                    }
                }
                Card {
                    Button {
                        showAddPair = true
                    } label: {
                        Label("添加新电脑", systemImage: "plus.circle.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }

                SectionLabel("播放")
                Card {
                    toggleRow(
                        title: "屏幕常亮",
                        detail: "停在播放页时不让屏幕熄灭（离开播放页恢复正常息屏）",
                        isOn: Binding(
                            get: { store.settings.keepScreenOn },
                            set: { store.settings.keepScreenOn = $0 }
                        )
                    )
                }

                SectionLabel("歌词")
                Card {
                    toggleRow(
                        title: "显示翻译",
                        detail: "歌词行下面再加一行译文（电脑端那首歌有译文时才显示）",
                        isOn: Binding(
                            get: { store.settings.showTranslation },
                            set: { store.settings.showTranslation = $0 }
                        )
                    )
                }

                SectionLabel("SMTC")
                Card {
                    Button {
                        showEditor = true
                    } label: {
                        Row(title: "SMTC 编排", detail: "改电脑上系统媒体与手机端三行的片段编排", trailing: {
                            AnyView(Text("›").foregroundStyle(.white.opacity(0.5)).font(.title3))
                        })
                    }
                    .buttonStyle(.plain)
                }

                SectionLabel("诊断")
                Card {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("控制中心占位音频").font(.body).foregroundStyle(.white)
                        Text(nowPlaying.placeholderStatus)
                            .font(.footnote)
                            .foregroundStyle(
                                nowPlaying.placeholderStatus == "播放中"
                                    ? session.accentColor
                                    : Color.white.opacity(0.55)
                            )
                        Text("连接电脑且在播放时，控制中心应显示这首歌。这里若不是「播放中」，说明占位没起来——控制中心一定不会显示。")
                            .font(.caption2).foregroundStyle(.white.opacity(0.4))
                    }
                }

                SectionLabel("关于")
                Card {
                    Text("Folia 遥控 iOS \(AppInfo.version)")
                        .font(.body).foregroundStyle(.white)
                    Text("配合电脑端模组 Just-Enough-Setting（v1.6.4+）使用")
                        .font(.footnote).foregroundStyle(.white.opacity(0.55))
                }
            }
            .sheet(isPresented: $showEditor) {
                SmtcEditorView(session: session)
            }
            .sheet(isPresented: $showAddPair) {
                PairView(store: store, session: session)
            }
            // 添加或删掉电脑后回主界面（新电脑立即连接、删除后不再停在空列表上）。
            .onChange(of: store.settings.servers.count) { _ in dismiss() }
            .alert("取消配对", isPresented: $showRemoveAlert) {
                Button("取消配对", role: .destructive) {
                    if let entry = pendingRemove {
                        store.remove(entry, session: session)
                    }
                    pendingRemove = nil
                }
                Button("留着", role: .cancel) { pendingRemove = nil }
            } message: {
                Text("确定要和「\(pendingRemove?.displayName ?? "")」解除配对吗？电脑端的设备列表里也会删掉本机。")
            }
        }
        .preferredColorScheme(.dark)
    }

    private func serverRow(_ entry: ServerEntry) -> some View {
        let active = entry.id == store.settings.activeId
        return Card {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(entry.displayName).font(.body.weight(active ? .semibold : .regular))
                            .foregroundStyle(.white)
                        if active { Image(systemName: "checkmark.circle.fill").foregroundStyle(session.accentColor).font(.caption) }
                    }
                    Text(entry.address).font(.footnote).foregroundStyle(.white.opacity(0.5))
                }
                Spacer()
                if !active {
                    Button("切换") { store.use(entry.id) }.buttonStyle(.bordered)
                }
                Button {
                    pendingRemove = entry
                    showRemoveAlert = true
                } label: {
                    Image(systemName: "trash").foregroundStyle(Theme.danger)
                }
                .buttonStyle(.borderless)
            }
        }
    }

    private func toggleRow(title: String, detail: String, isOn: Binding<Bool>) -> some View {
        Row(title: title, detail: detail, trailing: {
            AnyView(SwitchCompat(isOn: isOn))
        })
    }
}

/** Toggle 包一层：Row 的 trailing 用 AnyView 装它。 */
struct SwitchCompat: View {
    @Binding var isOn: Bool

    var body: some View {
        Toggle("", isOn: $isOn).labelsHidden()
    }
}

enum AppInfo {
    static var version: String {
        let raw = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String
        return raw?.isEmpty == false ? raw! : "1.0.0"
    }
}
