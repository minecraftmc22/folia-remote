import Foundation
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
    @State private var showTogether = false
    /** 正在改备注的那台电脑；非 nil 时弹备注编辑页。 */
    @State private var noteTarget: ServerEntry?
    @State private var noteText = ""
    /// 设置页自己的更新弹窗：只有这一处呈现它（主页那个只给横幅用），避免同一个
    /// showSheet 被两处绑定、两个 sheet 同时弹导致 UIKit 崩。
    @State private var showUpdateSheet = false
    @ObservedObject private var updater = UpdateManager.shared
    /// 设置 → 存储的缓存占用（URLCache 磁盘用量，字节）；onAppear 和清理后各刷一次。
    @State private var cacheBytes = 0

    var body: some View {
        NavigationView {
            // 横屏 sheet 不支持下拉关闭，必须给一个显式关闭入口。
            // 走 ScreenScaffold 的 onBack（左上角返回箭头）：dismiss 掉整个 sheet。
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

                SectionLabel("外观")
                Card {
                    Text("横屏播放页布局").font(.body).foregroundStyle(.white)
                    Text("选控制栏和歌词各自在左边还是右边，竖屏不受影响。")
                        .font(.caption).foregroundStyle(.white.opacity(0.5))
                    Picker("横屏布局", selection: Binding(
                        get: { store.settings.landscapeLayout },
                        set: { store.settings.landscapeLayout = $0 }
                    )) {
                        Text("从左到右（左控制栏·右歌词）").tag(LandscapeLayout.controlsLeftLyricsRight)
                        Text("从右到左（左歌词·右控制栏）").tag(LandscapeLayout.lyricsLeftControlsRight)
                    }
                    .pickerStyle(.segmented)
                    .tint(session.accentColor)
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

                SectionLabel("一起听")
                Card {
                    Button {
                        showTogether = true
                    } label: {
                        Row(title: "一起听", detail: "通过这台电脑加入房间、同步播放、点歌与聊天", trailing: {
                            AnyView(
                                HStack(spacing: 6) {
                                    if session.togetherUnread > 0 {
                                        Text("\(min(session.togetherUnread, 99))")
                                            .font(.caption2.weight(.bold))
                                            .foregroundColor(.white)
                                            .padding(.horizontal, 5)
                                            .padding(.vertical, 1)
                                            .background(Theme.danger, in: Capsule())
                                    }
                                    Text("›").foregroundStyle(.white.opacity(0.5)).font(.title3)
                                }
                            )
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

                SectionLabel("存储")
                Card {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("缓存占用 \(Self.formatBytes(cacheBytes))").font(.body).foregroundStyle(.white)
                        Text("封面等网络缓存；清理不影响配对的电脑与本机设置。")
                            .font(.caption).foregroundStyle(.white.opacity(0.5))
                        Button {
                            URLCache.shared.removeAllCachedResponses()
                            cacheBytes = URLCache.shared.currentDiskUsage
                        } label: {
                            Text("清理存储").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(session.accentColor)
                    }
                }

                SectionLabel("关于")
                Card {
                    Text("Folia 遥控 iOS \(AppInfo.version)")
                        .font(.body).foregroundStyle(.white)
                    Text("配合电脑端模组 Just-Enough-Setting（v1.6.4+）使用")
                        .font(.footnote).foregroundStyle(.white.opacity(0.55))
                }
                Card {
                    Button {
                        Task {
                            // 查完再自己弹：查不到新版本就什么都不做，状态文案会变。
                            if await updater.checkAndWait() { showUpdateSheet = true }
                        }
                    } label: {
                        Row(
                            title: updateRowTitle,
                            detail: updateRowDetail,
                            trailing: {
                                AnyView(
                                    Group {
                                        if updater.state == .checking {
                                            ProgressView().tint(.white)
                                        } else {
                                            Text("›").foregroundStyle(.white.opacity(0.5)).font(.title3)
                                        }
                                    }
                                )
                            }
                        )
                    }
                    .buttonStyle(.plain)
                    .disabled(updater.state == .checking)
                }
            } onBack: {
                dismiss()
            }
            .sheet(isPresented: $showEditor) {
                SmtcEditorView(session: session)
            }
            .sheet(isPresented: $showTogether) {
                TogetherView(session: session)
            }
            // 更新弹窗（设置页自己这一份，见 showUpdateSheet 的注释）。
            .sheet(isPresented: $showUpdateSheet) {
                if case .available(let info) = updater.state {
                    UpdateSheet(info: info, accent: session.accentColor)
                } else {
                    UpdateUnavailableView()
                }
            }
            .sheet(isPresented: $showAddPair) {
                PairView(store: store, session: session)
            }
            .sheet(item: $noteTarget) { entry in
                noteEditor(entry)
            }
            // 添加或删掉电脑后回主界面（新电脑立即连接、删除后不再停在空列表上）。
            .onChange(of: store.settings.servers.count) { _ in dismiss() }
            .onAppear { cacheBytes = URLCache.shared.currentDiskUsage }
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
        // 标题栏由 ScreenScaffold 自己画，系统导航栏是空的；横屏下它会顶出一大块空白，
        // 让「设置」离顶部很远。隐藏掉，保留 ScreenScaffold 的 onBack 关闭按钮即可。
        .navigationBarHidden(true)
        .preferredColorScheme(.dark)
    }

    /** 更新检查按钮的标题 / 副文案（随检查状态变）。 */
    private var updateRowTitle: String {
        if case .available(let info) = updater.state { return "发现新版本 \(info.version)" }
        return "检查更新"
    }

    /** 字节数转人话：0 显示「0 B」，之后 KB / MB / GB，一位小数（GB 两位）。 */
    private static func formatBytes(_ bytes: Int) -> String {
        switch bytes {
        case ..<0: return "0 B"
        case 0..<1024: return "\(bytes) B"
        case 1024..<(1024 * 1024): return String(format: "%.1f KB", Double(bytes) / 1024)
        case (1024 * 1024)..<(1024 * 1024 * 1024): return String(format: "%.1f MB", Double(bytes) / (1024 * 1024))
        default: return String(format: "%.2f GB", Double(bytes) / (1024 * 1024 * 1024))
        }
    }

    private var updateRowDetail: String {
        switch updater.state {
        case .idle: return "查询 GitHub 最新 iOS 版本，TrollStore 一键安装"
        case .checking: return "正在查询 GitHub 最新版本…"
        case .upToDate: return "已是最新版本（\(AppInfo.version)）"
        case .failed(let msg): return "检查失败：\(msg)（点按重试）"
        case .available: return "当前 \(AppInfo.version)，点按查看更新内容并安装"
        }
    }

    /// sheet(item:) 用：点「检查更新」发现新版本后立即弹窗（manual 检查直接弹）。
    private func serverRow(_ entry: ServerEntry) -> some View {
        let active = entry.id == store.settings.activeId
        let connected = active && session.connection == .connected
        let connecting = active && session.connection == .connecting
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
                // 当前这台按连接状态换按钮：连着给「断开」，正在连给不可点的提示，其余都是「连接」。
                if connected {
                    Button("断开") {
                        session.disconnect()
                    }
                    .buttonStyle(.bordered)
                } else if connecting {
                    Button("连接中…") {}
                        .buttonStyle(.bordered)
                        .disabled(true)
                } else {
                    Button("连接") {
                        store.use(entry.id)
                        // store.use 只有在 activeId 变了才会触发 RootView 重连；
                        // 同一台断开后再连，得自己叫一次。
                        session.connect(to: entry)
                    }
                    .buttonStyle(.bordered)
                }
                Button {
                    noteText = entry.name
                    noteTarget = entry
                } label: {
                    Image(systemName: "square.and.pencil").foregroundStyle(.white.opacity(0.65))
                }
                .buttonStyle(.borderless)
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

    /** 备注编辑：只改本机的显示名，电脑端设备表里的名字不动。 */
    private func noteEditor(_ entry: ServerEntry) -> some View {
        NavigationView {
            ScreenScaffold(title: "备注", subtitle: entry.address) {
                Card {
                    Text("只改这台手机上的显示名；电脑端设备列表里仍是它自己的名字。")
                        .font(.caption).foregroundStyle(.white.opacity(0.5))
                    TextField("比如「客厅平板」", text: $noteText)
                        .textFieldStyle(.roundedBorder)
                        .autocapitalization(.none)
                        .disableAutocorrection(true)
                }
                Card {
                    Button {
                        store.rename(entry.id, name: noteText)
                        noteTarget = nil
                    } label: {
                        Text("保存").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(session.accentColor)
                    Button {
                        noteTarget = nil
                    } label: {
                        Text("取消").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                }
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { noteTarget = nil }
                }
            }
        }
        .preferredColorScheme(.dark)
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
