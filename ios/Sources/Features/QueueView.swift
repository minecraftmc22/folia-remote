import SwiftUI
import UIKit

/**
 * 队列页（功能对齐 Android 1.6.0+）：点行就播；「排序」进编辑模式拖动改顺序；
 * 「多选」批量删除；「随机」让电脑端打乱队列；搜索框只过滤本机显示；
 * 「在线搜索」用电脑端的在线音源搜歌（模组 1.7.0+）。行左侧有封面缩略图。
 */
struct QueueView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss
    @State private var editMode: EditMode = .inactive
    @State private var query = ""
    @State private var selecting = false
    @State private var selected: Set<Int> = []
    @State private var showOnlineSearch = false
    /// 「刷新列表」按下后的短暂状态：图标染强调色，同时挡住连点。
    @State private var refreshingQueue = false

    init(session: RemoteSession) {
        self.session = session
        // iOS 15 没有 scrollContentBackground：全局把 List 的底色与单元格底色清空，
        // 让下面的 Theme.background() 透出来，保持和其它页一致的深色玻璃感。
        UITableView.appearance().backgroundColor = .clear
    }

    /** 多选 / 编辑模式下 index 映射会乱，拖动与点击行为只在普通模式下生效。 */
    private var canReorder: Bool { query.isEmpty && !selecting }

    /// 「刷新列表」：要一份新队列；1.5 秒没回音由 session 自己重连并补发。
    private func refreshQueueList() {
        guard !refreshingQueue else { return }
        refreshingQueue = true
        session.refreshQueue()
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            refreshingQueue = false
        }
    }

    private var displayQueue: [QueueItem] {
        if query.isEmpty { return session.queue }
        return session.queue.filter {
            $0.title.localizedCaseInsensitiveContains(query)
                || $0.artist.localizedCaseInsensitiveContains(query)
        }
    }

    var body: some View {
        NavigationView {
            ZStack {
                Theme.background()
                VStack(spacing: 8) {
                    if !session.queue.isEmpty && !selecting {
                        searchField
                    }
                    if selecting {
                        selectionBar
                    }
                    if session.queue.isEmpty {
                        Spacer()
                        Text(queueHint).font(.footnote).foregroundStyle(.white.opacity(0.5))
                        Button(refreshingQueue ? "正在刷新…" : "刷新列表") {
                            refreshQueueList()
                        }
                        .font(.footnote)
                        .padding(.top, 6)
                        Spacer()
                    } else if displayQueue.isEmpty {
                        Spacer()
                        Text("没有匹配「\(query)」的歌").font(.footnote).foregroundStyle(.white.opacity(0.5))
                        Spacer()
                    } else {
                        list
                    }
                }
            }
            .navigationTitle(selecting ? "已选 \(selected.count) 首" : "播放列表")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button(selecting ? "完成" : "关闭") {
                        if selecting {
                            selecting = false
                            selected = []
                        } else {
                            dismiss()
                        }
                    }
                }
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    // 多选批量删除（删除经电脑端 removeQueue 原子替换，核对版本不删错行）。
                    Button {
                        selecting.toggle()
                        selected = []
                        if selecting { editMode = .inactive }
                    } label: {
                        Image(systemName: "checklist")
                            .foregroundStyle(selecting ? session.accentColor : Color.white.opacity(0.8))
                    }
                    // 随机打乱：发给电脑端 shuffle（当前这首保持在第一位），推回来的就是新顺序。
                    Button {
                        session.send(.shuffle)
                    } label: {
                        Image(systemName: "shuffle").foregroundStyle(Color.white.opacity(0.8))
                    }
                    // 在线搜索添加（电脑端模组 1.7.0+ / Folia 1.7+）。
                    Button {
                        showOnlineSearch = true
                    } label: {
                        Image(systemName: "plus").foregroundStyle(Color.white.opacity(0.8))
                    }
                    // 拖动排序：进入系统编辑模式（长按或拖把手都能拖）。
                    Button {
                        if canReorder {
                            withAnimation { editMode = editMode == .active ? .inactive : .active }
                        }
                    } label: {
                        Image(systemName: editMode == .active ? "checkmark.circle.fill" : "arrow.up.arrow.down")
                            .foregroundStyle(canReorder ? session.accentColor : Color.white.opacity(0.3))
                    }
                    Button {
                        refreshQueueList()
                    } label: {
                        Image(systemName: "arrow.clockwise")
                            .foregroundStyle(refreshingQueue ? session.accentColor : Color.white.opacity(0.8))
                    }
                }
            }
            .sheet(isPresented: $showOnlineSearch) {
                OnlineSearchView(session: session)
            }
        }
        .preferredColorScheme(.dark)
    }

    private var searchField: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(.white.opacity(0.4))
            TextField("搜索队列里的歌名 / 歌手", text: $query)
                .foregroundStyle(.white)
                .autocorrectionDisabled()
            if !query.isEmpty {
                Button {
                    query = ""
                } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(.white.opacity(0.5))
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(Theme.card, in: RoundedRectangle(cornerRadius: 12))
        .padding(.horizontal, 14)
    }

    private var selectionBar: some View {
        HStack {
            Button("全不选") { selected = [] }.font(.footnote)
            Spacer()
            Button(role: .destructive) {
                session.send(.removeQueue(indexes: selected.sorted(), version: session.queueVersion))
                selected = []
                selecting = false
            } label: {
                Label("删除所选", systemImage: "trash")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(selected.isEmpty ? Color.white.opacity(0.3) : Theme.danger)
            }
            .disabled(selected.isEmpty)
        }
        .padding(.horizontal, 16)
    }

    private var list: some View {
        List {
            ForEach(displayQueue) { item in
                row(item)
            }
            .onDelete(perform: swipeDelete)
            .onMove(perform: canReorder ? move : { _, _ in })
            .deleteDisabled(selecting)

            // 队列分批加载（一次 500 首）：这一行滚进视口就等于用户滑到了已加载的末尾，
            // 再向电脑端要下一批。拿全了或正在搜索时就不显示。
            if query.isEmpty && session.queue.count < session.queueLength {
                HStack {
                    Spacer()
                    Text("正在加载后面的歌…")
                        .font(.footnote)
                        .foregroundStyle(.white.opacity(0.45))
                    Spacer()
                }
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                .onAppear { session.loadMoreQueue() }
            }
        }
        .listStyle(.plain)
        .environment(\.editMode, $editMode)
    }

    /** 左滑删除单条（多选批量删之外的小补充）：映射回真队列的绝对位置。 */
    private func swipeDelete(at offsets: IndexSet) {
        guard !selecting else { return }
        let indexes = offsets.compactMap { displayQueue[safe: $0]?.i }
        guard !indexes.isEmpty else { return }
        session.send(.removeQueue(indexes: indexes.sorted(), version: session.queueVersion))
    }

    /**
     * 拖动排序：onMove 给的是显示数组里的偏移，电脑端要的是真队列的绝对 index。
     * 用两边的 item.i 映射，带手机看到的版本号，电脑端核对后原子重排。
     * 本地不提前改数组——电脑端推回的新队列就是即时反馈，避免两处状态打架。
     */
    private func move(from source: IndexSet, to destination: Int) {
        guard let from = source.first, from < session.queue.count else { return }
        let fromIndex = session.queue[from].i
        let toIndex: Int
        if destination < session.queue.count, destination != from {
            toIndex = session.queue[destination].i
        } else if let last = session.queue.last, destination > from {
            toIndex = last.i
        } else {
            return
        }
        session.send(.moveQueue(from: fromIndex, to: toIndex, version: session.queueVersion))
    }

    private var queueHint: String {
        switch session.queueKind {
        case "unavailable": return "电脑端模组版本较旧，读不到队列（需要 v1.6.1+）"
        case "": return "点右上角刷新一下队列"
        default: return "队列为空"
        }
    }

    private func row(_ item: QueueItem) -> some View {
        let current = item.i == session.queueCurrentIndex
        let isSelected = selected.contains(item.i)
        return HStack(spacing: 10) {
            if editMode == .active {
                Image(systemName: "line.3.horizontal")
                    .foregroundStyle(.white.opacity(0.4))
                    .font(.caption)
            }
            if selecting {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isSelected ? session.accentColor : Color.white.opacity(0.35))
                    .font(.body)
            }
            // 封面缩略图（电脑端 queueCovers 分片下发，走电脑端代理；没拿到时显示序号）。
            ZStack {
                RoundedRectangle(cornerRadius: 6).fill(Color.white.opacity(0.06))
                if let cover = session.queueCovers[String(item.i)],
                   let url = session.coverProxyURL(cover) {
                    AsyncImage(url: url) { phase in
                        if let image = phase.image {
                            image.resizable().scaledToFill()
                        } else {
                            indexText(item, current: current)
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                } else {
                    indexText(item, current: current)
                }
            }
            .frame(width: 40, height: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title.isEmpty ? "（未知曲目）" : item.title)
                    .font(.body.weight(current ? .semibold : .regular))
                    .foregroundStyle(isSelected || current ? session.accentColor : Color.white)
                    .lineLimit(1)
                if !item.artist.isEmpty {
                    Text(item.artist).font(.footnote).foregroundStyle(.white.opacity(0.5)).lineLimit(1)
                }
            }
            Spacer()
            if current && !selecting {
                Image(systemName: "speaker.wave.2.fill").foregroundStyle(session.accentColor).font(.caption)
            }
        }
        .padding(.vertical, 6)
        .padding(.horizontal, 10)
        .background(
            isSelected ? session.accentColor.opacity(0.2) : (current ? Theme.card : Color.clear),
            in: RoundedRectangle(cornerRadius: 10),
        )
        .contentShape(Rectangle())
        .onTapGesture {
            if selecting {
                if isSelected { selected.remove(item.i) } else { selected.insert(item.i) }
            } else if editMode == .inactive {
                session.send(.playItem(index: item.i, ref: item.ref))
            }
        }
    }

    private func indexText(_ item: QueueItem, current: Bool) -> some View {
        Text("\(item.i + 1)")
            .font(.caption.monospacedDigit())
            .foregroundStyle(current ? session.accentColor : Color.white.opacity(0.4))
    }
}

/**
 * 在线搜索（宿主 Omni 源）：输入关键词 → 电脑端代搜 → 结果里「播放 / 加入」。
 * 歌曲句柄留在电脑端，这里只回传 searchId + 序号，手机不接触任何凭据。
 * 电脑端模组 < 1.7.1 或宿主没有 Omni 时会收到 omni-unavailable，给出明确提示。
 */
struct OnlineSearchView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var providerId: String?
    @State private var sentAt: Date?
    @State private var timedOut = false

    /// 自己发起的那次搜索（时间戳 + 关键词都对得上才认，避免别人的结果串台）。
    /// 电脑端时钟可能比手机慢一点：Android 端同款 60 秒容忍。
    private var mine: IncomingMessage? {
        guard let omni = session.omni, let at = omni.at, let sent = sentAt else { return nil }
        guard omni.query == query, at / 1000 + 60 >= sent.timeIntervalSince1970 else { return nil }
        return omni
    }

    var body: some View {
        NavigationView {
            ZStack {
                Theme.background()
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        TextField("歌名 / 歌手", text: $query)
                            .foregroundStyle(.white)
                            .autocorrectionDisabled()
                            .onSubmit { search() }
                        Button("搜索") { search() }
                            .disabled(query.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(Theme.card, in: RoundedRectangle(cornerRadius: 12))

                    // 音源切换：多于一个可搜源时才出现；不选 = 电脑端当前选中的源。
                    if let providers = mine?.providers, providers.count > 1 {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(providers) { provider in
                                    Button {
                                        let id = provider.id ?? ""
                                        providerId = providerId == id ? nil : id
                                        search()
                                    } label: {
                                        Text(provider.name)
                                            .font(.caption)
                                            .padding(.horizontal, 12)
                                            .padding(.vertical, 6)
                                            .background(
                                                providerId == provider.id ? session.accentColor.opacity(0.3) : Theme.card,
                                                in: Capsule(),
                                            )
                                            .foregroundStyle(providerId == provider.id ? session.accentColor : .white)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }

                    content
                    Spacer()
                }
                .padding(16)
            }
            .navigationTitle("在线搜索")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { dismiss() }
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    @ViewBuilder
    private var content: some View {
        if let omni = mine {
            if let error = omni.error, !error.isEmpty {
                hint(
                    error == "omni-unavailable"
                        ? "电脑端不支持在线搜索（模组需要 1.7.1+，Folia 需要 1.7+）"
                        : "搜索失败：\(error)",
                )
            } else if let results = omni.results {
                if results.isEmpty {
                    hint("没有找到相关歌曲")
                } else {
                    List(results) { song in
                        resultRow(omni, song)
                    }
                    .listStyle(.plain)
                }
            } else {
                hint("正在搜索…")
            }
        } else if timedOut {
            hint("电脑端没有回应，请重新搜索")
        } else if sentAt != nil {
            hint("正在搜索…")
        } else {
            hint("输入关键词开始搜索")
        }
    }

    private func hint(_ text: String) -> some View {
        HStack {
            Spacer()
            Text(text).font(.footnote).foregroundStyle(.white.opacity(0.55))
            Spacer()
        }
    }

    private func resultRow(_ omni: IncomingMessage, _ song: OmniSong) -> some View {
        HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 6).fill(Color.white.opacity(0.06))
                if !song.cover.isEmpty, let url = session.coverProxyURL(song.cover) {
                    AsyncImage(url: url) { phase in
                        if let image = phase.image {
                            image.resizable().scaledToFill()
                        } else {
                            Image(systemName: "magnifyingglass").foregroundStyle(.white.opacity(0.35))
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                } else {
                    Image(systemName: "magnifyingglass").foregroundStyle(.white.opacity(0.35))
                }
            }
            .frame(width: 40, height: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(song.title.isEmpty ? "（未知曲目）" : song.title)
                    .font(.body).foregroundStyle(.white).lineLimit(1)
                Text([song.artist, song.album].filter { !$0.isEmpty }.joined(separator: " — "))
                    .font(.footnote).foregroundStyle(.white.opacity(0.5)).lineLimit(1)
            }
            Spacer()
            Button {
                session.send(.playSearch(searchId: omni.searchId ?? "", index: song.i ?? 0, enqueue: false))
            } label: {
                Text("播放").font(.footnote).foregroundStyle(session.accentColor)
            }
            Button {
                session.send(.playSearch(searchId: omni.searchId ?? "", index: song.i ?? 0, enqueue: true))
            } label: {
                Text("加入").font(.footnote).foregroundStyle(session.accentColor)
            }
        }
        .padding(.vertical, 4)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    private func search() {
        let text = query.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { return }
        query = text
        sentAt = Date()
        timedOut = false
        session.send(.searchOnline(query: text, providerId: providerId))
        // 电脑端没回应（旧模组 / Omni 不可用）时 10 秒后给出明确提示。
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) {
            if mine == nil { timedOut = true }
        }
    }
}
