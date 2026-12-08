import SwiftUI
import UIKit

/** 播放主页：封面 / 歌曲信息 / 进度 / 控制条 + 歌词、队列、设置入口。 */
struct HomeView: View {
    @ObservedObject var store: PairingStore
    @ObservedObject var session: RemoteSession
    let server: ServerEntry

    @State private var showLyrics = false
    @State private var showQueue = false
    @State private var showSettings = false
    @State private var showLyricStyles = false
    @ObservedObject private var updater = UpdateManager.shared

    private var playing: Bool { session.playbackState == "playing" }

    var body: some View {
        GeometryReader { geo in
            let landscape = geo.size.width > geo.size.height
            ZStack {
                Theme.background()
                if landscape {
                    landscapeBody(width: geo.size.width, height: geo.size.height)
                } else {
                    VStack(spacing: 18) {
                        statusLine
                        updateBanner
                        cover
                        trackInfo
                        progressBlock
                        controls
                        links
                        if let phone = session.phone {
                            phoneLinesPreview(phone)
                        }
                    }
                    .padding(24)
                }
            }
            .animation(.easeInOut(duration: 0.2), value: landscape)
        }
        // 屏幕常亮：只挂在播放页（设置里关掉立即收效，离开播放页自动恢复息屏）。
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = store.settings.keepScreenOn
            // 每次启动静默查一次更新（每次冷启动只查一次），有新版时主页顶部出横幅。
            updater.check(manual: false)
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: store.settings.keepScreenOn) { value in
            UIApplication.shared.isIdleTimerDisabled = value
        }
        .sheet(item: updateSheetInfo) { info in
            UpdateSheet(info: info, accent: session.accentColor)
        }
        .sheet(isPresented: $showLyrics) {
            LyricsView(session: session, showTranslation: store.settings.showTranslation)
        }
        .sheet(isPresented: $showLyricStyles) {
            LyricStylesSheet(session: session)
        }
        .sheet(isPresented: $showQueue) {
            QueueView(session: session)
        }
        .sheet(isPresented: $showSettings) {
            SettingsView(store: store, session: session)
        }
    }

    /** 横屏双栏（对齐 Android 端横屏）：左歌词，右封面 + 信息 + 进度 + 控制。 */
    private func landscapeBody(width: CGFloat, height: CGFloat) -> some View {
        HStack(alignment: .top, spacing: 16) {
            VStack(alignment: .leading, spacing: 8) {
                // 连接徽章放左栏顶部（对齐 Android 横屏）。
                HStack {
                    ConnectionBadge(session: session, server: server, store: store)
                    Spacer()
                }
                Text("歌词").font(.headline).foregroundStyle(.white)
                LyricsPane(session: session, showTranslation: store.settings.showTranslation)
            }
            .frame(maxWidth: .infinity)
            .padding(.leading, 20)
            .padding(.top, 12)

            VStack(spacing: 14) {
                HStack {
                    Spacer()
                    refreshButton
                    orientationButton(target: .portrait)
                }
                cover
                    .frame(maxHeight: min(height * 0.34, 220))
                    .clipped()
                trackInfo
                progressBlock
                controls
                links
            }
            .padding(.trailing, 20)
            .padding(.top, 12)
            .frame(width: min(width * 0.42, height * 1.05))
        }
    }

    /** 右上角的方向切换按钮（竖屏显示「横屏」，横屏显示「竖屏」），胶囊文字最直观。 */
    private func orientationButton(target: UIInterfaceOrientationMask) -> some View {
        Button {
            OrientationLock.rotate(to: target)
        } label: {
            HStack(spacing: 4) {
                // 图标只选 SF Symbols 1/2 就有的（iOS 15 全可用），避开新版本符号在 CI 上编译失败。
                Image(systemName: target == .landscape ? "arrow.left.and.right" : "arrow.up.and.down")
                Text(target == .landscape ? "横屏" : "竖屏")
            }
            .font(.caption.weight(.medium))
            .foregroundStyle(.white.opacity(0.75))
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Color.white.opacity(0.08), in: Capsule())
        }
        .buttonStyle(.plain)
    }

    /** 发现新版本时主页顶部的小横幅，点开更新弹窗（TrollStore 安装）。 */
    @ViewBuilder
    private var updateBanner: some View {
        if case .available(let info) = updater.state {
            Button {
                updater.showSheet = true
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "arrow.down.circle.fill")
                        .foregroundStyle(session.accentColor)
                    Text("发现新版本 \(info.version)，点按更新")
                        .font(.footnote.weight(.medium))
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.caption2)
                }
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(Theme.card, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12)
                    .strokeBorder(session.accentColor.opacity(0.4), lineWidth: 1))
            }
            .buttonStyle(.plain)
        }
    }

    /// sheet(item:) 用：updater.showSheet 为 true 且有新版本信息时才弹（点横幅打开）。
    private var updateSheetInfo: Binding<IOSUpdateInfo?> {
        Binding(
            get: {
                guard updater.showSheet else { return nil }
                if case .available(let info) = updater.state { return info }
                return nil
            },
            set: { newValue in if newValue == nil { updater.showSheet = false } }
        )
    }

    private var statusLine: some View {
        HStack(spacing: 8) {
            ConnectionBadge(session: session, server: server, store: store)
            Spacer()
            refreshButton
            orientationButton(target: .landscape)
        }
    }

    /// 右上角「刷新远程连接」：状态停住时点一下，立刻重连并让电脑端补发全部状态。
    private var refreshButton: some View {
        Button {
            session.refresh()
        } label: {
            Image(systemName: "arrow.clockwise")
                .font(.footnote.weight(.medium))
                .foregroundStyle(.white.opacity(0.75))
                .padding(6)
                .background(Color.white.opacity(0.08), in: Circle())
        }
        .buttonStyle(.plain)
    }

    private var cover: some View {
        AsyncImage(url: session.coverProxyURL(session.coverUrl)) { phase in
            if let image = phase.image {
                image.resizable().scaledToFill()
            } else {
                ZStack {
                    Rectangle().fill(Color.white.opacity(0.08))
                    Image(systemName: "music.note")
                        .font(.system(size: 44))
                        .foregroundStyle(.white.opacity(0.4))
                }
            }
        }
        .aspectRatio(1, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 18))
        .frame(maxWidth: 320)
        // 点封面 = 播放/暂停，左右滑 = 上/下一首（对齐 Android）。
        .contentShape(RoundedRectangle(cornerRadius: 18))
        .onTapGesture { session.send(.toggle) }
        .gesture(swipeGesture)
    }

    /** 横向轻扫：左滑下一首、右滑上一首（竖直或短距滑动不触发，不干扰 Slider）。 */
    private var swipeGesture: some Gesture {
        DragGesture(minimumDistance: 40).onEnded { value in
            guard abs(value.translation.width) > abs(value.translation.height) else { return }
            session.send(value.translation.width < 0 ? .next : .previous)
        }
    }

    private var trackInfo: some View {
        VStack(spacing: 4) {
            Text(session.song?.title ?? (session.connection == .connected ? "没有在播" : "未连接"))
                .font(.title2.bold())
                .foregroundStyle(.white)
                .lineLimit(1)
            Text([session.song?.artist, session.song?.album].compactMap { $0 }.filter { !$0.isEmpty }
                    .joined(separator: " · "))
                .font(.footnote)
                .foregroundStyle(.white.opacity(0.6))
                .lineLimit(1)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
        .onTapGesture { session.send(.toggle) }
        .gesture(swipeGesture)
    }

    private var progressBlock: some View {
        VStack(spacing: 4) {
            Slider(
                value: Binding(
                    get: { min(session.position, max(session.duration, 0.001)) },
                    set: { session.send(.seek(seconds: $0)) }
                ),
                in: 0...max(session.duration, 0.001)
            )
            .tint(session.accentColor)
            HStack {
                Text(fmt(session.position)).font(.caption.monospacedDigit()).foregroundStyle(.white.opacity(0.5))
                Spacer()
                Text(fmt(session.duration)).font(.caption.monospacedDigit()).foregroundStyle(.white.opacity(0.5))
            }
        }
    }

    private var controls: some View {
        // 控制条胶囊底座（对齐 Android 端）：半透明玻璃卡片包住播放控制按钮。
        HStack(spacing: 32) {
            Button { session.send(.previous) } label: {
                Image(systemName: "backward.fill").font(.title3)
            }
            Button { session.send(.toggle) } label: {
                Image(systemName: playing ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 54))
            }
            Button { session.send(.next) } label: {
                Image(systemName: "forward.fill").font(.title3)
            }
            // 「喜欢」当前这首（电脑端模组 1.7.0+ 才有；旧模组 liked 为 nil 不显示红心）。
            if session.liked != nil {
                Button { session.send(.like) } label: {
                    Image(systemName: session.liked == true ? "heart.fill" : "heart")
                        .font(.title3)
                        .foregroundStyle(session.liked == true ? session.accentColor : Color.white)
                }
            }
        }
        .foregroundStyle(.white)
        .buttonStyle(.plain)
        .padding(.horizontal, 26)
        .padding(.vertical, 10)
        .background(Theme.card, in: Capsule())
        .overlay(Capsule().strokeBorder(Color.white.opacity(0.08), lineWidth: 1))
    }

    private var links: some View {
        HStack(spacing: 10) {
            linkButton("text.quote", "歌词") { showLyrics = true }
            linkButton("list.bullet", "队列") {
                showQueue = true
                session.send(.queue)
            }
            linkButton("paintpalette", "样式") {
                showLyricStyles = true
                session.send(.lyricStyles)
            }
            linkButton("gearshape", "设置") { showSettings = true }
        }
    }

    private func linkButton(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.title3)
                Text(label).font(.caption2)
            }
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
    }

    private func phoneLinesPreview(_ phone: PhoneLines) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("手机端三行（电脑端编排）").font(.caption2).foregroundStyle(.white.opacity(0.4))
            Text([phone.title, phone.artist, phone.album].compactMap { $0 }.filter { !$0.isEmpty }
                    .joined(separator: " / "))
                .font(.footnote).foregroundStyle(.white.opacity(0.6)).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 10))
    }

    private func fmt(_ sec: Double) -> String {
        guard sec.isFinite, sec >= 0 else { return "0:00" }
        return String(format: "%d:%02d", Int(sec) / 60, Int(sec) % 60)
    }
}

struct ConnectionBadge: View {
    @ObservedObject var session: RemoteSession
    let server: ServerEntry
    @ObservedObject var store: PairingStore

    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(session.connection == .connected ? session.accentColor : (session.connection == .connecting ? Color.yellow : Theme.danger))
                .frame(width: 8, height: 8)
            Text(label)
                .font(.caption)
                .foregroundStyle(.white.opacity(0.7))
            // 被电脑端撤销：清掉本机配对，回配对页。
            if session.wasRevoked {
                Text("已被电脑端取消配对").font(.caption).foregroundStyle(Theme.danger)
                Button("知道了") {
                    if let entry = store.active { store.remove(entry, session: session) }
                }
                .font(.caption)
            }
        }
    }

    private var label: String {
        switch session.connection {
        case .connected: return "已连接 \(server.displayName)"
        case .connecting: return "正在连接…"
        case .failed(let message): return "连接失败：\(message)"
        case .idle: return "未连接"
        }
    }
}
