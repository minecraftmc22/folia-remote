import SwiftUI
import UIKit

/**
 * 配对页：三个入口——扫码（电脑端整页的二维码 `fmp://host:port/code`）、
 * 局域网（UDP 广播找开着遥控的 Folia）、手动输入。
 * 配对本身都是同一件事：POST /api/pair {code, deviceName} 换 token。
 */
struct PairView: View {
    @ObservedObject var store: PairingStore
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss

    enum Mode: String, CaseIterable {
        case scan = "扫码"
        case lan = "局域网"
        case manual = "手动输入"
    }

    @State private var mode: Mode = .scan
    @State private var showScanner = false
    @State private var qrHint = ""
    @State private var discovering = false
    @State private var discovered: [DiscoveredServer] = []
    @State private var lanHint = ""
    @State private var selected: DiscoveredServer?
    @State private var code = ""
    @State private var manualHost = ""
    @State private var manualPort = ""
    @State private var pairing = false
    @State private var message: String?

    var body: some View {
        NavigationView {
            ScreenScaffold(title: "Folia 遥控", subtitle: "先配对一台开着手机遥控的电脑") {
                Picker("方式", selection: $mode.animation()) {
                    ForEach(Mode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented)

                switch mode {
                case .scan: scanCard
                case .lan: lanCard
                case .manual: manualCard
                }

                if pairing { Text("正在配对…").font(.footnote).foregroundStyle(.white.opacity(0.6)) }
                if let message {
                    Text(message).font(.footnote).foregroundStyle(Theme.danger)
                }
            }
            .sheet(isPresented: $showScanner) {
                QrScannerView { text in
                    showScanner = false
                    handleQr(text)
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    // MARK: 扫码

    private var scanCard: some View {
        Card {
            Text("电脑端 Folia 的「JES」整页打开手机遥控，会出现一张二维码；对准它扫一下即可。")
                .font(.footnote).foregroundStyle(.white.opacity(0.6))
            Button {
                qrHint = ""
                showScanner = true
            } label: {
                Label("打开相机扫码", systemImage: "qrcode.viewfinder")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            if !qrHint.isEmpty {
                Text(qrHint).font(.footnote).foregroundStyle(Theme.danger)
            }
        }
    }

    /** 二维码内容是 `fmp://<ip>:<port>/<6位码>`，也顺手兼容 http(s) 链接形态。 */
    private func handleQr(_ text: String) {
        let pattern = "^fmp://([^/:]+):(\\d+)/(.+)$"
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              match.numberOfRanges >= 4,
              let host = Range(match.range(at: 1), in: text).map({ String(text[$0]) }),
              let portText = Range(match.range(at: 2), in: text).map({ String(text[$0]) }),
              let port = Int(portText),
              let codeText = Range(match.range(at: 3), in: text).map({ String(text[$0]) }) else {
            qrHint = "这不是 JES 的配对码（\(text.prefix(40))…）"
            return
        }
        Task { await pair(host: host, port: port, code: codeText) }
    }

    struct QrScannerView: View {
        var onFound: (String) -> Void
        @Environment(\.dismiss) private var dismiss

        var body: some View {
            ZStack(alignment: .bottom) {
                QrScanner { text in onFound(text) }
                    .ignoresSafeArea()
                Button("取消") { dismiss() }
                    .padding(.bottom, 30)
                    .buttonStyle(.borderedProminent)
            }
        }
    }

    // MARK: 局域网

    private var lanCard: some View {
        Card {
            Row(title: "同一 Wi-Fi 下自动搜索", detail: "只列出开着手机遥控的 Folia；配对仍需电脑上的 6 位码", trailing: {
                AnyView(
                    Button(discovering ? "搜索中…" : "搜索") {
                        Task { await discover() }
                    }
                    .disabled(discovering)
                )
            })
            if !lanHint.isEmpty {
                Text(lanHint).font(.footnote).foregroundStyle(.white.opacity(0.55))
            }
            ForEach(discovered) { item in
                Button {
                    selected = item
                    code = ""
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.name).font(.body).foregroundStyle(.white)
                            Text("\(item.host):\(item.port) · 模组 \(item.version) · 已配 \(item.devices) 台")
                                .font(.footnote).foregroundStyle(.white.opacity(0.5))
                        }
                        Spacer()
                        Image(systemName: selected?.id == item.id ? "checkmark.circle.fill" : "chevron.right")
                            .foregroundStyle(selected?.id == item.id ? session.accentColor : Color.white.opacity(0.4))
                    }
                }
            }
            if let selected {
                Divider()
                TextField("电脑上的 6 位配对码", text: $code)
                    .keyboardType(.numberPad)
                    .textFieldStyle(.roundedBorder)
                Button("配对「\(selected.name)」") {
                    Task { await pair(host: selected.host, port: selected.port, code: code) }
                }
                .buttonStyle(.borderedProminent)
                .frame(maxWidth: .infinity)
                .disabled(code.isEmpty || pairing)
            }
        }
    }

    // 注意：这两个函数会写 @State，必须留在主线程——按钮里的 Task 默认不继承主线程，
    // 不标 @MainActor 会在后台线程写 State 直接崩溃（点「搜索」闪退就是它）。
    @MainActor
    private func discover() async {
        discovering = true
        lanHint = ""
        discovered = []
        let result = await LanDiscovery().scan()
        discovered = result
        if result.isEmpty {
            lanHint = "没搜到：确认电脑端开关已打开（服务在监听）；仍搜不到多半是路由器隔离或防火墙，可以用「手动输入」。"
        }
        discovering = false
    }

    // MARK: 手动

    private var manualCard: some View {
        Card {
            TextField("电脑地址（IP）", text: $manualHost)
                .keyboardType(.decimalPad)
                .textFieldStyle(.roundedBorder)
            TextField("端口", text: $manualPort)
                .keyboardType(.numberPad)
                .textFieldStyle(.roundedBorder)
            TextField("6 位配对码", text: $code)
                .keyboardType(.numberPad)
                .textFieldStyle(.roundedBorder)
            Text("地址与端口在电脑端 JES 整页的手机遥控卡片上。")
                .font(.footnote).foregroundStyle(.white.opacity(0.5))
            Button("配对") {
                guard let port = Int(manualPort), port > 0, !manualHost.isEmpty else {
                    message = "地址或端口不对"
                    return
                }
                Task { await pair(host: manualHost.trimmingCharacters(in: .whitespaces), port: port, code: code) }
            }
            .buttonStyle(.borderedProminent)
            .frame(maxWidth: .infinity)
            .disabled(code.isEmpty || pairing)
        }
    }

    // MARK: 配对

    @MainActor
    private func pair(host: String, port: Int, code: String) async {
        pairing = true
        message = nil
        defer { pairing = false }
        var components = URLComponents(string: "http://\(host):\(port)/api/pair")
        components?.queryItems = []
        guard let url = components?.url else {
            message = "地址不合法"
            return
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let deviceName = UIDevice.current.name.isEmpty ? "iPhone" : UIDevice.current.name
        // 顺带报平台与版本：电脑端设备表里配对完就能显示「iOS 17 · App 1.10.9」。
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "code": code,
            "deviceName": deviceName,
            "platform": "ios",
            "osVersion": UIDevice.current.systemVersion,
            "appVersion": AppInfo.version,
        ])
        do {
            let (data, response) = try await URLSession.shared.data(for: request)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            let decoded = try? JSONDecoder().decode(PairResponse.self, from: data)
            guard status == 200, let token = decoded?.token, !token.isEmpty else {
                // 电脑端对错误码有语义：expired（码过期）/ used（码已被用）/ bad-code（码不对）。
                message = "配对失败（\(status)）：\(decoded?.error ?? "请重试")"
                return
            }
            store.add(ServerEntry(
                host: host,
                port: port,
                token: token,
                tokenHash: decoded?.tokenHash ?? "",
                name: host
            ))
            // 从设置页的「添加新电脑」进来时收掉自己；作为根视图时 dismiss 是无害的空操作。
            dismiss()
        } catch {
            message = "连不上电脑：\(error.localizedDescription)"
        }
    }
}
