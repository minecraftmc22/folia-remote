import SwiftUI
import UIKit

@main
struct FoliaRemoteApp: App {
    @StateObject private var store = PairingStore()
    @StateObject private var session = RemoteSession()

    var body: some Scene {
        WindowGroup {
            RootView(store: store, session: session)
                .preferredColorScheme(.dark)
        }
    }
}

struct RootView: View {
    @ObservedObject var store: PairingStore
    @ObservedObject var session: RemoteSession
    /// 外部深链配对失败时的提示（成功不需要提示：界面自己就切到播放页了）。
    @State private var deepLinkError: String?

    var body: some View {
        Group {
            if let active = store.active {
                HomeView(store: store, session: session, server: active)
            } else {
                PairView(store: store, session: session)
            }
        }
        // 会话跟着「当前电脑」走：启动、切电脑、配对成功、删除后都对齐一次。
        // 此前没有任何地方调 connect，配对完永远停在「未连接」。
        .onAppear(perform: syncConnection)
        .onChange(of: store.settings.activeId) { _ in syncConnection() }
        .onChange(of: store.settings.servers) { _ in syncConnection() }
        // 扫码落地页把 App 拉起来（fmp://host:port/code）：直接配对待连的那台电脑。
        .onOpenURL(perform: handleOpenURL)
        .alert("配对失败", isPresented: Binding(
            get: { deepLinkError != nil },
            set: { if !$0 { deepLinkError = nil } }
        )) {
            Button("好", role: .cancel) { deepLinkError = nil }
        } message: {
            Text(deepLinkError ?? "")
        }
    }

    private func syncConnection() {
        guard let active = store.active else {
            session.disconnect()
            return
        }
        if session.server?.id != active.id {
            session.connect(to: active)
        }
    }

    /**
     * 外部深链配对。
     *
     * 手机上装了 App 时，扫码落地页会立刻用 `fmp://host:port/code` 把 App 拉起来——这里
     * 直接拿链接里的码配对，用户不用再点一次「扫码」。配对成功后 `settings.servers` 变化，
     * 上面的 onChange 会把会话接到这台电脑上。
     */
    private func handleOpenURL(_ url: URL) {
        guard let link = PairLink.parse(url.absoluteString) else { return }
        Task { @MainActor in
            do {
                _ = try await store.pair(host: link.host, port: link.port, code: link.code)
            } catch {
                deepLinkError = (error as? LocalizedError)?.errorDescription ?? "配对失败"
            }
        }
    }
}

/** 竖屏/横屏切换（对齐 Android 端播放页右上角的方向按钮）。Info.plist 已允许全部方向。 */
enum OrientationLock {
    /** 把窗口转到目标方向；用户之后手动转手机仍可自由旋转（按钮只负责「跳一下」）。 */
    static func rotate(to target: UIInterfaceOrientationMask) {
        if #available(iOS 16.0, *) {
            for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
                scene.requestGeometryUpdate(.iOS(interfaceOrientations: target))
                scene.keyWindow?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
        } else {
            // iOS 15 没有 requestGeometryUpdate，用 KVC 骗 UIDevice 再全局重试旋转。
            let value: Int
            if target == .landscape {
                value = UIInterfaceOrientation.landscapeRight.rawValue
            } else {
                value = UIInterfaceOrientation.portrait.rawValue
            }
            UIDevice.current.setValue(value, forKey: "orientation")
            UIViewController.attemptRotationToDeviceOrientation()
        }
    }
}

/** 全局深色主题色。 */
enum Theme {    static let backgroundTop = Color(red: 0.043, green: 0.071, blue: 0.125)
    static let backgroundBottom = Color(red: 0.055, green: 0.082, blue: 0.149)
    static let card = Color.white.opacity(0.06)
    static let accent = Color(red: 0.494, green: 0.886, blue: 0.659)   // #7EE2A8
    static let link = Color(red: 0.612, green: 0.769, blue: 1.0)       // #9CC4FF
    static let danger = Color(red: 1.0, green: 0.541, blue: 0.502)

    static func background() -> some View {
        LinearGradient(colors: [backgroundTop, backgroundBottom], startPoint: .top, endPoint: .bottom)
            .ignoresSafeArea()
    }
}

/** 设置页共用骨架：标题栏 + 滚动内容。 */
struct ScreenScaffold<Content: View>: View {
    let title: String
    var subtitle: String?
    @ViewBuilder var content: () -> Content
    var onBack: (() -> Void)? = nil

    // 注意参数顺序：Swift 的尾闭包按前向扫描匹配「第一个能接函数的参数」，
    // content 必须排在 onBack 之前，`ScreenScaffold(title:, subtitle:) { … }` 才会落到 content 上。

    var body: some View {
        ZStack {
            Theme.background()
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    if let onBack {
                        Button(action: onBack) {
                            Image(systemName: "chevron.backward")
                                .font(.title3.weight(.semibold))
                                .foregroundStyle(.white)
                        }
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title).font(.title2.bold()).foregroundStyle(.white)
                        if let subtitle {
                            Text(subtitle).font(.footnote).foregroundStyle(.white.opacity(0.55))
                        }
                    }
                    Spacer()
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) { content() }
                        .padding(.bottom, 24)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
        }
    }
}

struct SectionLabel: View {
    let text: String

    /** 无标签初始化，写 `SectionLabel("播放")` 而不是 `SectionLabel(text: "播放")`。 */
    init(_ text: String) {
        self.text = text
    }

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .foregroundStyle(.white.opacity(0.5))
            .padding(.top, 8)
    }
}

struct Card<Content: View>: View {
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content() }
            .padding(14)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 14))
    }
}

struct Row: View {
    var title: String
    var detail: String?
    var trailing: (() -> AnyView)? = nil

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body).foregroundStyle(.white)
                if let detail {
                    Text(detail).font(.footnote).foregroundStyle(.white.opacity(0.55))
                }
            }
            Spacer()
            trailing?()
        }
    }
}
