import SwiftUI

/**
 * SMTC 编排编辑器（手机改电脑端配置）。
 *
 * 片段引擎在电脑端（compose.mjs）只有一份实现：这边只编辑「目标 → 片段序列」与选项，
 * 提交补丁后由宿主校验落盘，再经 kind:config 广播回真值——手机上看到的永远是电脑端确认过的。
 *
 * 注：目标与片段行全部用具名 struct 子视图（不用 @ViewBuilder 函数 + 泛型推断组合），编译器不用猜。
 */
struct SmtcEditorView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss

    @State private var draft: ConfigPayload?
    @State private var loading = false
    @State private var message: String?

    var body: some View {
        NavigationStack {
            ScreenScaffold(title: "SMTC 编排", subtitle: "改电脑端的系统媒体与手机端三行") {
                editorContent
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

    // MARK: 内容

    @ViewBuilder
    private var editorContent: some View {
        if loading && draft == nil {
            Text("正在读取电脑端配置…").font(.footnote).foregroundStyle(.white.opacity(0.6))
        } else if let draft {
            OptionsCard(draft: draft, setOption: { setOption($0) })
            ForEach(0..<TargetSpec.all.count, id: \.self) { index in
                TargetCard(index: index, draft: draft, setFragments: { keyPath, mutate in setFragments(keyPath, mutate) })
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

    // MARK: 写回

    /** 改一个选项并写回 @State（ConfigPayload 是值类型，直接改函数参数不会留下）。 */
    private func setOption(_ mutate: (inout OptionsConfig) -> Void) {
        guard var options = draft?.options else { return }
        mutate(&options)
        draft?.options = options
    }

    /** 改某一目标的片段序列并写回 @State（keyPath 对应 LayoutConfig 里的字段）。 */
    private func setFragments(_ keyPath: WritableKeyPath<LayoutConfig, [Fragment]?>, _ mutate: (inout [Fragment]) -> Void) {
        guard var layout = draft?.layout else { return }
        var fragments = layout[keyPath: keyPath] ?? []
        mutate(&fragments)
        layout[keyPath: keyPath] = fragments
        draft?.layout = layout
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

// MARK: - 目标定义

/** 一个编排目标：显示名 + LayoutConfig 里对应的字段。 */
private struct TargetSpec {
    let label: String
    let keyPath: WritableKeyPath<LayoutConfig, [Fragment]?>
}

private extension TargetSpec {
    /** 电脑端五个 + 手机端三个，与电脑端面板一致。 */
    static let all: [TargetSpec] = [
        TargetSpec(label: "系统媒体 · 标题", keyPath: \.smtcTitle),
        TargetSpec(label: "系统媒体 · 歌手", keyPath: \.smtcArtist),
        TargetSpec(label: "系统媒体 · 专辑", keyPath: \.smtcAlbum),
        TargetSpec(label: "标签页标题", keyPath: \.pageTitle),
        TargetSpec(label: "Steam「正在玩」", keyPath: \.steamText),
        TargetSpec(label: "手机端 · 标题", keyPath: \.phoneTitle),
        TargetSpec(label: "手机端 · 第二行", keyPath: \.phoneArtist),
        TargetSpec(label: "手机端 · 第三行", keyPath: \.phoneAlbum),
    ]
}

/** 可加的片段种类（与 compose.mjs 的分发一致）。 */
private struct FragmentKindSpec {
    let kind: String
    let label: String
    let hasText: Bool

    static let all: [FragmentKindSpec] = [
        FragmentKindSpec(kind: "song", label: "歌名", hasText: false),
        FragmentKindSpec(kind: "artist", label: "歌手", hasText: false),
        FragmentKindSpec(kind: "album", label: "专辑", hasText: false),
        FragmentKindSpec(kind: "lyric", label: "当前歌词行", hasText: false),
        FragmentKindSpec(kind: "translation", label: "歌词译文", hasText: false),
        FragmentKindSpec(kind: "word", label: "逐词歌词", hasText: false),
        FragmentKindSpec(kind: "progress", label: "播放时长", hasText: false),
        FragmentKindSpec(kind: "connector", label: "连接符", hasText: true),
        FragmentKindSpec(kind: "custom", label: "自定义文本", hasText: true),
    ]
}

// MARK: - 选项卡片

private struct OptionsCard: View {
    let draft: ConfigPayload
    let setOption: (inout OptionsConfig) -> Void

    var body: some View {
        let options = draft.options ?? OptionsConfig()
        VStack(alignment: .leading, spacing: 8) {
            SectionLabel("选项")
            Card {
                VStack(alignment: .leading, spacing: 10) {
                    OptionRow(title: "总开关（关闭时系统媒体用歌曲原始三行）", value: options.enabled ?? true) { on in
                        setOption { $0.enabled = on }
                    }
                    OptionRow(title: "手机端三行按编排渲染（关掉用歌曲原始三行）", value: options.phoneEnabled ?? true) { on in
                        setOption { $0.phoneEnabled = on }
                    }
                    OptionRow(title: "手机端通知显示封面", value: options.phoneArtwork ?? true) { on in
                        setOption { $0.phoneArtwork = on }
                    }
                    OptionRow(title: "系统媒体显示封面", value: options.sendArtwork ?? true) { on in
                        setOption { $0.sendArtwork = on }
                    }
                    OptionRow(title: "接管标签页标题", value: options.pageTitleEnabled ?? true) { on in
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
                            StepperRow(title: "手动延迟（秒）",
                                       value: Binding(
                                           get: { draft.options?.manualOffsetSeconds ?? 0 },
                                           set: { seconds in setOption { $0.manualOffsetSeconds = seconds } }
                                       ), range: -3...3)
                        } else {
                            StepperRow(title: "自动基准微调（秒）",
                                       value: Binding(
                                           get: { draft.options?.autoBaselineSeconds ?? 0 },
                                           set: { seconds in setOption { $0.autoBaselineSeconds = seconds } }
                                       ), range: -1...1)
                        }
                    }
                }
            }
        }
    }
}

/** 一行「标题 + 开关」。 */
private struct OptionRow: View {
    let title: String
    let value: Bool
    let onChange: (Bool) -> Void

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body).foregroundStyle(.white)
            }
            Spacer()
            Toggle("", isOn: Binding(get: { value }, set: onChange)).labelsHidden()
        }
    }
}

/** 一行「标题 + ±微调」。 */
private struct StepperRow: View {
    let title: String
    let value: Binding<Double>
    let range: ClosedRange<Double>

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body).foregroundStyle(.white)
                Text(String(format: "%+.2f", value.wrappedValue))
                    .font(.footnote).foregroundStyle(.white.opacity(0.55))
            }
            Spacer()
            HStack(spacing: 10) {
                Button("-") { value.wrappedValue = min(max(value.wrappedValue - 0.05, range.lowerBound), range.upperBound) }
                Button("+") { value.wrappedValue = min(max(value.wrappedValue + 0.05, range.lowerBound), range.upperBound) }
            }
            .buttonStyle(.bordered)
        }
    }
}

// MARK: - 目标卡片

private struct TargetCard: View {
    let index: Int
    let draft: ConfigPayload
    let setFragments: (WritableKeyPath<LayoutConfig, [Fragment]?>, (inout [Fragment]) -> Void) -> Void

    var body: some View {
        let spec = TargetSpec.all[index]
        VStack(alignment: .leading, spacing: 8) {
            SectionLabel(spec.label)
            Card {
                TargetEditor(draft: draft, keyPath: spec.keyPath, setFragments: setFragments)
            }
        }
    }
}

/** 单个目标的片段序列编辑器。 */
private struct TargetEditor: View {
    let draft: ConfigPayload
    let keyPath: WritableKeyPath<LayoutConfig, [Fragment]?>
    let setFragments: (WritableKeyPath<LayoutConfig, [Fragment]?>, (inout [Fragment]) -> Void) -> Void

    var body: some View {
        let fragments = draft.layout?[keyPath: keyPath] ?? []
        VStack(alignment: .leading, spacing: 6) {
            if fragments.isEmpty {
                Text("（空：这一行不输出内容）").font(.footnote).foregroundStyle(.white.opacity(0.4))
            }
            ForEach(fragments.indices, id: \.self) { index in
                fragmentRow(fragments, index: index)
            }
            Menu("添加片段") {
                ForEach(FragmentKindSpec.all, id: \.kind) { item in
                    Button(item.label) {
                        setFragments(keyPath) { $0.append(Fragment(kind: item.kind, text: item.hasText ? "" : nil)) }
                    }
                }
            }
            .font(.footnote)
        }
    }

    private func fragmentRow(_ fragments: [Fragment], index: Int) -> some View {
        let fragment = fragments[index]
        return HStack(spacing: 8) {
            Text(kindLabel(fragment.kind))
                .font(.caption.weight(.semibold))
                .foregroundStyle(Theme.link)
                .frame(width: 72, alignment: .leading)
            if hasText(fragment.kind) {
                TextField("文本", text: Binding(
                    get: { draft.layout?[keyPath: keyPath].map { $0.count > index ? $0[index].text ?? "" : "" } ?? "" },
                    set: { newValue in
                        setFragments(keyPath) {
                            if $0.indices.contains(index) { $0[index].text = newValue }
                        }
                    }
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

    private func kindLabel(_ kind: String) -> String {
        FragmentKindSpec.all.first { $0.kind == kind }?.label ?? kind
    }

    private func hasText(_ kind: String) -> Bool {
        FragmentKindSpec.all.first { $0.kind == kind }?.hasText == true
    }
}