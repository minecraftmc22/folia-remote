import SwiftUI

/**
 * SMTC 编排编辑器（手机改电脑端配置）。
 *
 * 片段引擎在电脑端（compose.mjs）只有一份实现：这边只编辑「目标 → 片段序列」与选项，
 * 提交补丁后由宿主校验落盘，再经 kind:config 广播回真值——手机上看到的永远是电脑端确认过的。
 *
 * 注：子卡片一律「传新值」提交（不用 inout 闭包），目标是具名 struct，编译器不用猜。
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
            OptionsCard(draft: draft, commitOption: { commitOption($0) })
            ForEach(0..<TargetSpec.all.count, id: \.self) { index in
                TargetCard(index: index, draft: draft, commitFragments: { keyPath, newFragments in
                    commitFragments(keyPath, newFragments)
                })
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

    /** 用新值替换整个选项块（@State 是值类型，必须整体写回才会留得住）。 */
    private func commitOption(_ newOptions: OptionsConfig) {
        draft?.options = newOptions
    }

    /** 用新序列替换某一目标的片段列表。 */
    private func commitFragments(_ keyPath: WritableKeyPath<LayoutConfig, [Fragment]?>, _ newFragments: [Fragment]) {
        guard var layout = draft?.layout else { return }
        layout[keyPath: keyPath] = newFragments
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
    let commitOption: (OptionsConfig) -> Void

    var body: some View {
        let options = draft.options ?? OptionsConfig()
        VStack(alignment: .leading, spacing: 8) {
            SectionLabel("选项")
            Card {
                VStack(alignment: .leading, spacing: 10) {
                    OptionRow(title: "总开关（关闭时系统媒体用歌曲原始三行）", value: options.enabled ?? true) { on in
                        var updated = options
                        updated.enabled = on
                        commitOption(updated)
                    }
                    OptionRow(title: "手机端三行按编排渲染（关掉用歌曲原始三行）", value: options.phoneEnabled ?? true) { on in
                        var updated = options
                        updated.phoneEnabled = on
                        commitOption(updated)
                    }
                    OptionRow(title: "手机端通知显示封面", value: options.phoneArtwork ?? true) { on in
                        var updated = options
                        updated.phoneArtwork = on
                        commitOption(updated)
                    }
                    OptionRow(title: "系统媒体显示封面", value: options.sendArtwork ?? true) { on in
                        var updated = options
                        updated.sendArtwork = on
                        commitOption(updated)
                    }
                    OptionRow(title: "接管标签页标题", value: options.pageTitleEnabled ?? true) { on in
                        var updated = options
                        updated.pageTitleEnabled = on
                        commitOption(updated)
                    }
                    if let mode = options.lyricSyncMode {
                        Picker("歌词同步", selection: Binding(
                            get: { mode },
                            set: { newMode in
                                var updated = options
                                updated.lyricSyncMode = newMode
                                commitOption(updated)
                            }
                        )) {
                            Text("自动").tag("auto")
                            Text("手动").tag("manual")
                        }
                        .pickerStyle(.segmented)
                        if mode == "manual" {
                            StepperRow(title: "手动延迟（秒）",
                                       value: Binding(
                                           get: { draft.options?.manualOffsetSeconds ?? 0 },
                                           set: { seconds in
                                               var updated = draft.options ?? OptionsConfig()
                                               updated.manualOffsetSeconds = seconds
                                               commitOption(updated)
                                           }
                                       ), range: -3...3)
                        } else {
                            StepperRow(title: "自动基准微调（秒）",
                                       value: Binding(
                                           get: { draft.options?.autoBaselineSeconds ?? 0 },
                                           set: { seconds in
                                               var updated = draft.options ?? OptionsConfig()
                                               updated.autoBaselineSeconds = seconds
                                               commitOption(updated)
                                           }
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
            Text(title).font(.body).foregroundStyle(.white)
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
    let commitFragments: (WritableKeyPath<LayoutConfig, [Fragment]?>, [Fragment]) -> Void

    var body: some View {
        let spec = TargetSpec.all[index]
        VStack(alignment: .leading, spacing: 8) {
            SectionLabel(spec.label)
            Card {
                TargetEditor(
                    fragments: draft.layout?[keyPath: spec.keyPath] ?? [],
                    commit: { newFragments in commitFragments(spec.keyPath, newFragments) }
                )
            }
        }
    }
}

/** 单个目标的片段序列编辑器：只看传入的 fragments，改动整体提交。 */
private struct TargetEditor: View {
    let fragments: [Fragment]
    let commit: ([Fragment]) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if fragments.isEmpty {
                Text("（空：这一行不输出内容）").font(.footnote).foregroundStyle(.white.opacity(0.4))
            }
            ForEach(fragments.indices, id: \.self) { index in
                fragmentRow(index)
            }
            Menu("添加片段") {
                ForEach(FragmentKindSpec.all, id: \.kind) { item in
                    Button(item.label) {
                        var next = fragments
                        next.append(Fragment(kind: item.kind, text: item.hasText ? "" : nil))
                        commit(next)
                    }
                }
            }
            .font(.footnote)
        }
    }

    private func fragmentRow(_ index: Int) -> some View {
        let fragment = fragments[index]
        return HStack(spacing: 8) {
            Text(kindLabel(fragment.kind))
                .font(.caption.weight(.semibold))
                .foregroundStyle(Theme.link)
                .frame(width: 72, alignment: .leading)
            if hasText(fragment.kind) {
                TextField("文本", text: Binding(
                    get: { fragment.text ?? "" },
                    set: { newValue in
                        var next = fragments
                        if next.indices.contains(index) { next[index].text = newValue }
                        commit(next)
                    }
                ))
                .font(.footnote)
                .textFieldStyle(.roundedBorder)
            }
            Spacer()
            HStack(spacing: 2) {
                Button { if index > 0 { var next = fragments; next.swapAt(index, index - 1); commit(next) } } label: {
                    Image(systemName: "chevron.up")
                }
                Button { if index < fragments.count - 1 { var next = fragments; next.swapAt(index, index + 1); commit(next) } } label: {
                    Image(systemName: "chevron.down")
                }
                Button { var next = fragments; if next.indices.contains(index) { next.remove(at: index) }; commit(next) } label: {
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