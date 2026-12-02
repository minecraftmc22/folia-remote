import SwiftUI

/**
 * SMTC 编排编辑器（手机改电脑端配置）。
 *
 * 片段引擎在电脑端（compose.mjs）只有一份实现：这边只编辑「目标 → 片段序列」与选项，
 * 提交补丁后由宿主校验落盘，再经 kind:config 广播回真值——手机上看到的永远是电脑端确认过的。
 */
struct SmtcEditorView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss

    @State private var draft: ConfigPayload?
    @State private var loading = false
    @State private var message: String?

    /// 编辑的目标分组。电脑端五个 + 手机端三个，与电脑端面板一致。
    private let targets: [(label: String, key: WritableKeyPath<LayoutConfig, [Fragment]?>)] = [
        ("系统媒体 · 标题", \.smtcTitle),
        ("系统媒体 · 歌手", \.smtcArtist),
        ("系统媒体 · 专辑", \.smtcAlbum),
        ("标签页标题", \.pageTitle),
        ("Steam「正在玩」", \.steamText),
        ("手机端 · 标题", \.phoneTitle),
        ("手机端 · 第二行", \.phoneArtist),
        ("手机端 · 第三行", \.phoneAlbum),
    ]

    /** 可加的片段种类（与 compose.mjs 的分发一致）。 */
    private let fragmentKinds: [(kind: String, label: String, hasText: Bool)] = [
        ("song", "歌名", false),
        ("artist", "歌手", false),
        ("album", "专辑", false),
        ("lyric", "当前歌词行", false),
        ("translation", "歌词译文", false),
        ("word", "逐词歌词", false),
        ("progress", "播放时长", false),
        ("connector", "连接符", true),
        ("custom", "自定义文本", true),
    ]

    var body: some View {
        NavigationStack {
            ScreenScaffold(title: "SMTC 编排", subtitle: "改电脑端的系统媒体与手机端三行") {
                if loading && draft == nil {
                    Text("正在读取电脑端配置…").font(.footnote).foregroundStyle(.white.opacity(0.6))
                } else if let draft {
                    optionsSection(draft)
                    ForEach(targets.indices, id: \.self) { index in
                        let target = targets[index]
                        SectionLabel(target.label)
                        Card {
                            targetEditor(draft, keyPath: target.keyPath)
                        }
                    }
                    if let message {
                        Text(message).font(.footnote).foregroundStyle(Theme.danger)
                    }
                } else {
                    Card {
                        Text(session.connection == .connected
                             ? "读不到配置，试着下拉重进一次"
                             : "没有连接到电脑")
                            .font(.footnote).foregroundStyle(.white.opacity(0.6))
                    }
                }
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) { Button("关闭") { dismiss() } }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("应用") { Task { await apply() } }
                        .disabled(draft == nil || loading)
                }
            }
            .task {
                loading = true
                // WS 连上时电脑端会补发 kind:config；没收到或想强制刷新就走 HTTP。
                if let fromWS = session.config {
                    draft = fromWS
                } else {
                    draft = await session.loadConfig()
                }
                loading = false
            }
        }
        .preferredColorScheme(.dark)
    }

    // MARK: 选项

    /** 改一个选项并写回 @State（ConfigPayload 是值类型，直接改函数参数不会留下）。 */
    private func setOption(_ mutate: (inout OptionsConfig) -> Void) {
        guard var options = draft?.options else { return }
        mutate(&options)
        draft?.options = options
    }

    private func optionsSection(_ draft: ConfigPayload) -> some View {
        let options = draft.options ?? OptionsConfig()
        return VStack(alignment: .leading, spacing: 8) {
            SectionLabel("选项")
            Card {
            VStack(alignment: .leading, spacing: 10) {
                optionToggle("总开关（关闭时系统媒体用歌曲原始三行）", value: options.enabled ?? true) { on in
                    setOption { $0.enabled = on }
                }
                optionToggle("手机端三行按编排渲染（关掉用歌曲原始三行）", value: options.phoneEnabled ?? true) { on in
                    setOption { $0.phoneEnabled = on }
                }
                optionToggle("手机端通知显示封面", value: options.phoneArtwork ?? true) { on in
                    setOption { $0.phoneArtwork = on }
                }
                optionToggle("系统媒体显示封面", value: options.sendArtwork ?? true) { on in
                    setOption { $0.sendArtwork = on }
                }
                optionToggle("接管标签页标题", value: options.pageTitleEnabled ?? true) { on in
                    setOption { $0.pageTitleEnabled = on }
                }
                if let mode = options.lyricSyncMode {
                    Picker("歌词同步", selection: Binding(
                        get: { mode },
                        set: { newMode in setOption { $0.lyricSyncMode = newMode } }
                    )) {
                        Text("自动").tag("auto")
                        Text("手动").tag("manual")
                    }
                    .pickerStyle(.segmented)
                    if mode == "manual" {
                        stepperRow("手动延迟（秒）",
                                   value: Binding(
                                       get: { self.draft?.options?.manualOffsetSeconds ?? 0 },
                                       set: { seconds in setOption { $0.manualOffsetSeconds = seconds } }
                                   ), range: -3...3)
                    } else {
                        stepperRow("自动基准微调（秒）",
                                   value: Binding(
                                       get: { self.draft?.options?.autoBaselineSeconds ?? 0 },
                                       set: { seconds in setOption { $0.autoBaselineSeconds = seconds } }
                                   ), range: -1...1)
                    }
                }
            }
            }
        }
    }

    private func optionToggle(_ title: String, value: Bool, onChange: @escaping (Bool) -> Void) -> some View {
        Row(title: title, detail: nil, trailing: {
            AnyView(Toggle("", isOn: Binding(get: { value }, set: onChange)).labelsHidden())
        })
    }

    private func stepperRow(_ title: String, value: Binding<Double>, range: ClosedRange<Double>) -> some View {
        Row(title: title, detail: String(format: "%+.2f", value.wrappedValue), trailing: {
            AnyView(
                HStack(spacing: 10) {
                    Button("-") { value.wrappedValue = min(max(value.wrappedValue - 0.05, range.lowerBound), range.upperBound) }
                    Button("+") { value.wrappedValue = min(max(value.wrappedValue + 0.05, range.lowerBound), range.upperBound) }
                }
                .buttonStyle(.bordered)
            )
        })
    }

    // MARK: 目标编辑

    /** 改某一目标的片段序列并写回 @State（keyPath 对应 LayoutConfig 里的字段）。 */
    private func setFragments(_ keyPath: WritableKeyPath<LayoutConfig, [Fragment]?>, _ mutate: (inout [Fragment]) -> Void) {
        guard var layout = draft?.layout else { return }
        var fragments = layout[keyPath: keyPath] ?? []
        mutate(&fragments)
        layout[keyPath: keyPath] = fragments
        draft?.layout = layout
    }

    @ViewBuilder
    private func targetEditor(_ draft: ConfigPayload, keyPath: WritableKeyPath<LayoutConfig, [Fragment]?>) -> some View {
        let fragments = draft.layout?[keyPath: keyPath] ?? []
        VStack(alignment: .leading, spacing: 6) {
            if fragments.isEmpty {
                Text("（空：这一行不输出内容）").font(.footnote).foregroundStyle(.white.opacity(0.4))
            }
            ForEach(fragments.indices, id: \.self) { index in
                HStack(spacing: 8) {
                    Text(kindLabel(fragments[index].kind))
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Theme.link)
                        .frame(width: 72, alignment: .leading)
                    if hasText(fragments[index].kind) {
                        TextField("文本", text: Binding(
                            get: { self.draft?.layout?[keyPath: keyPath]?[safe: index]?.text ?? "" },
                            set: { newValue in setFragments(keyPath) { if $0.indices.contains(index) { $0[index].text = newValue } } }
                        ))
                        .font(.footnote)
                        .textFieldStyle(.roundedBorder)
                    }
                    Spacer()
                    HStack(spacing: 2) {
                        Button { if index > 0 { setFragments(keyPath) { $0.swapAt(index, index - 1) } } } label: {
                            Image(systemName: "chevron.up")
                        }
                        Button { if index < fragments.count - 1 { setFragments(keyPath) { $0.swapAt(index, index + 1) } } } label: {
                            Image(systemName: "chevron.down")
                        }
                        Button { setFragments(keyPath) { if $0.indices.contains(index) { $0.remove(at: index) } } } label: {
                            Image(systemName: "xmark")
                        }
                        .foregroundStyle(Theme.danger)
                    }
                    .font(.caption)
                    .buttonStyle(.borderless)
                }
            }
            Menu("添加片段") {
                ForEach(fragmentKinds, id: \.kind) { item in
                    Button(item.label) {
                        setFragments(keyPath) { $0.append(Fragment(kind: item.kind, text: item.hasText ? "" : nil)) }
                    }
                }
            }
            .font(.footnote)
        }
    }

    private func kindLabel(_ kind: String) -> String {
        fragmentKinds.first { $0.kind == kind }?.label ?? kind
    }

    private func hasText(_ kind: String) -> Bool {
        fragmentKinds.first { $0.kind == kind }?.hasText == true
    }

    // MARK: 提交

    private func apply() async {
        guard let draft else { return }
        loading = true
        message = nil
        let ok = await session.applyConfig(draft)
        loading = false
        if ok {
            message = "已提交，等电脑端把真值广播回来（几秒内）。"
        } else {
            message = "提交失败：检查连接后再试。"
        }
    }
}
