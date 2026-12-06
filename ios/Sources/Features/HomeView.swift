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

    private var playing: Bool { session.playbackState == "playing" }

    var body: some View {
        ZStack {
            Theme.background()
            VStack(spacing: 18) {
                statusLine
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
        // 屏幕常亮：只挂在播放页（设置里关掉立即收效，离开播放页自动恢复息屏）。
        .onAppear { UIApplication.shared.isIdleTimerDisabled = store.settings.keepScreenOn }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: store.settings.keepScreenOn) { value in
            UIApplication.shared.isIdleTimerDisabled = value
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

    private var statusLine: some View {
        HStack {
            ConnectionBadge(session: session, server: server, store: store)
            Spacer()
        }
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
        HStack(spacing: 28) {
            Button { session.send(.previous) } label: {
                Image(systemName: "backward.fill").font(.title2)
            }
            Button { session.send(.toggle) } label: {
                Image(systemName: playing ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 62))
            }
            Button { session.send(.next) } label: {
                Image(systemName: "forward.fill").font(.title2)
            }
            // 「喜欢」当前这首（电脑端模组 1.7.0+ 才有；旧模组 liked 为 nil 不显示红心）。
            if session.liked != nil {
                Button { session.send(.like) } label: {
                    Image(systemName: session.liked == true ? "heart.fill" : "heart")
                        .font(.title2)
                        .foregroundStyle(session.liked == true ? session.accentColor : Color.white)
                }
            }
        }
        .foregroundStyle(.white)
        .buttonStyle(.plain)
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
