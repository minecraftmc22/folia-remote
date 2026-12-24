import SwiftUI
import UIKit
import Combine

/**
 * 一起听页（模组 1.9.0+）：通过已配对的电脑加入房间，显示房间 / 成员 / 当前播放 / 歌词，
 * 并按权限提供点歌、队列、收藏、聊天与播放控制。协议与 Android 端一致，只经过局域网遥控通道。
 */
struct TogetherView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss

    @State private var now = Date()
    @State private var joinCode = ""
    @State private var joinPassword = ""
    @State private var joinMessage = ""
    @State private var createTitle = ""
    @State private var createPublic = true
    @State private var createMaxMembers = 8
    @State private var showLeaveAlert = false
    @State private var roomsWaited = false
    @State private var joinPending = false
    @State private var joinTimedOut = false
    @State private var joinStamp = ""
    @State private var pwdRoom: TogetherPublicRoom?
    @State private var pwdInput = ""

    @State private var searchQuery = ""
    @State private var searchProviderId: String?
    @State private var lastSearchQuery = ""
    @State private var searching = false
    @State private var searchTimedOut = false
    @State private var searchStamp = ""
    @State private var chatText = ""

    @State private var scrubbing = false
    @State private var scrubValue: Double = 0
    @State private var requestedLyricsKey = ""

    // 0.5 秒刷新一次本地推算的进度与歌词高亮（不是高频动画，开销很小）。
    private let timer = Timer.publish(every: 0.5, on: .main, in: .common).autoconnect()

    var body: some View {
        NavigationView {
            ZStack(alignment: .bottom) {
                ScreenScaffold(
                    title: "一起听",
                    subtitle: "通过已配对的电脑加入房间、同步播放与点歌"
                ) {
                    pageContent
                } onBack: {
                    dismiss()
                }
                if let error = visibleError {
                    errorToast(error)
                } else if let notice = joinNoticeText {
                    joinNoticeToast(notice)
                }
            }
            .navigationBarHidden(true)
            .onReceive(timer) { date in
                now = date
            }
            .onAppear(perform: handleAppear)
            .onDisappear(perform: handleDisappear)
            .onChange(of: lyricsTrigger) { _ in handleLyricsTrigger() }
            .onChange(of: session.togetherActive) { active in handleActiveChange(active) }
            .onChange(of: session.togetherRoom?.id) { _ in handleRoomChange() }
            .onChange(of: session.connection) { state in handleConnectionChange(state) }
            .onChange(of: session.togetherMessages.count) { _ in session.markTogetherChatRead() }
            .onChange(of: session.togetherSearch) { data in handleSearchChange(data) }
            .onChange(of: session.togetherError) { error in handleErrorChange(error) }
        }
        .preferredColorScheme(.dark)
    }

    @ViewBuilder
    private var pageContent: some View {
        if session.togetherActive, let room = session.togetherRoom {
            roomContent(room)
        } else {
            joinContent
        }
    }

    // MARK: 生命周期与本地联动

    private func handleAppear() {
        session.togetherViewActive = true
        session.markTogetherChatRead()
        if session.togetherActive {
            requestLyrics(for: currentSongKey, force: false)
        } else {
            loadPublicRooms()
        }
    }

    private func handleDisappear() {
        session.togetherViewActive = false
    }

    private func handleActiveChange(_ active: Bool) {
        if active {
            joinPending = false
            joinTimedOut = false
            joinStamp = ""
            joinPassword = ""
            joinMessage = ""
            searchQuery = ""
            lastSearchQuery = ""
            searchProviderId = nil
            searching = false
            searchTimedOut = false
            chatText = ""
            requestedLyricsKey = ""
            session.markTogetherChatRead()
        } else {
            requestedLyricsKey = ""
            joinPending = false
            joinTimedOut = false
            joinStamp = ""
            lastSearchQuery = ""
            searching = false
            searchTimedOut = false
            showLeaveAlert = false
            pwdRoom = nil
            pwdInput = ""
            loadPublicRooms()
        }
    }

    private func handleConnectionChange(_ state: ConnectionState) {
        guard state == .connected, !session.togetherActive else { return }
        loadPublicRooms()
    }

    /** 换了房间（或离房）：清掉上一间的本地搜索状态。 */
    private func handleRoomChange() {
        lastSearchQuery = ""
        searching = false
        searchTimedOut = false
    }

    /** 当前歌曲或房间变了：为当前歌曲重新拉同步歌词（同一个 key 不重复发）。 */
    private func handleLyricsTrigger() {
        requestedLyricsKey = ""
        guard session.togetherActive, !currentSongKey.isEmpty else { return }
        requestLyrics(for: currentSongKey, force: false)
    }

    private func handleSearchChange(_ data: TogetherSearchData?) {
        guard let data else { return }
        if let query = data.query, !query.isEmpty, query != lastSearchQuery { return }
        searching = false
        searchTimedOut = false
    }

    private func handleErrorChange(_ error: TogetherErrorInfo?) {
        guard error != nil else { return }
        if searching { searching = false }
        joinPending = false
        joinTimedOut = false
        joinStamp = ""
    }

    private func loadPublicRooms() {
        roomsWaited = false
        session.requestTogetherRooms()
        DispatchQueue.main.asyncAfter(deadline: .now() + 6) {
            if session.togetherPublicRooms == nil && !session.togetherActive {
                roomsWaited = true
            }
        }
    }

    private func requestLyrics(for key: String, force: Bool) {
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            requestedLyricsKey = ""
            return
        }
        if !force, requestedLyricsKey == trimmed { return }
        requestedLyricsKey = trimmed
        session.requestTogetherLyrics(songKey: trimmed)
    }

    private func moveQueueItem(_ item: TogetherQueueItem, delta: Int) {
        guard let index = session.togetherQueue.firstIndex(where: { $0.id == item.id }) else { return }
        let target = min(max(index + delta, 0), max(session.togetherQueue.count - 1, 0))
        guard target != index else { return }
        session.togetherMoveQueueItem(itemId: item.id, toIndex: target)
    }

    private func runSearch(_ overrideText: String? = nil) {
        let raw = overrideText ?? searchQuery
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        searchQuery = text
        lastSearchQuery = text
        searching = true
        searchTimedOut = false
        let stamp = UUID().uuidString
        searchStamp = stamp
        session.searchTogether(query: text, providerId: searchProviderId)
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) {
            if searchStamp == stamp && searching {
                searching = false
                searchTimedOut = true
            }
        }
    }

    private func sendChat() {
        let text = chatText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, canAct else { return }
        chatText = ""
        session.sendTogetherChat(text: text)
    }

    /** 加入 / 创建发出后等电脑端回应；旧模组不认命令时 8 秒后给出提示。 */
    private func markJoinPending() {
        joinPending = true
        joinTimedOut = false
        let stamp = UUID().uuidString
        joinStamp = stamp
        DispatchQueue.main.asyncAfter(deadline: .now() + 8) {
            // 每次尝试有自己的 stamp：第二次加入不会被第一次留下的计时提前判超时。
            if joinStamp == stamp && joinPending && !session.togetherActive {
                joinPending = false
                joinTimedOut = true
            }
        }
    }

    /**
     * 加入 / 创建后的等待提示。
     *
     * JES 对需要审批的房间返回 `{ ok: true, pending: true }` 且不会再发手机帧，所以不能把
     * 「还没进房」直接说成「电脑端没有回应」：可能只是申请已提交、正在等房主同意。
     */
    private var joinNoticeText: String? {
        if joinPending {
            return "已发送加入请求：无需审批会自动进入，需要审批请等待房主同意…"
        }
        if joinTimedOut {
            return "还没有进入房间：如果房间需要审批，申请已提交，等待房主同意即可；如果无需审批，请确认电脑端已开启一起听（模组 1.9.0+）。"
        }
        return nil
    }

    // MARK: 通用状态

    private var canAct: Bool { session.connection == .connected }

    private var currentSongKey: String { session.togetherCurrentSongKey }

    private var lyricsTrigger: String {
        "\(session.togetherRoom?.id ?? "")|\(currentSongKey)"
    }

    private var currentPosition: Double { session.togetherCurrentPosition(now: now) }

    private var displayedPosition: Double { scrubbing ? scrubValue : currentPosition }

    private var trimmedJoinCode: String {
        joinCode.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var trimmedCreateTitle: String {
        createTitle.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var trimmedSearchQuery: String {
        searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var trimmedChatText: String {
        chatText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var canSendChat: Bool { !trimmedChatText.isEmpty && canAct }

    private var visibleError: TogetherErrorInfo? {
        guard let error = session.togetherError else { return nil }
        // 歌词未找到在歌词卡片里就地显示，不弹全局提示条。
        return error.code == "lyrics-not-found" ? nil : error
    }

    private var currentSearchData: TogetherSearchData? {
        guard let data = session.togetherSearch, !lastSearchQuery.isEmpty else { return nil }
        if let query = data.query, !query.isEmpty, query != lastSearchQuery { return nil }
        return data
    }

    // MARK: 未在房间：加入 / 创建 / 公开房间

    @ViewBuilder
    private var joinContent: some View {
        if session.connection != .connected {
            Card {
                Text(connectionHint)
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.6))
            }
        }
        joinCard
        createCard
        publicRoomsCard
    }

    private var connectionHint: String {
        switch session.connection {
        case .connecting:
            return "正在连接电脑…"
        case .failed(let message):
            return "连接电脑失败：\(message)。先在设置页检查配对。"
        default:
            return "还没有连上电脑。先在设置页连接电脑，再回来加入一起听。"
        }
    }

    private var joinCard: some View {
        Card {
            Text("加入房间").font(.headline).foregroundColor(.white)
            TextField("6 位房间码", text: $joinCode)
                .keyboardType(.numberPad)
                .textFieldStyle(.roundedBorder)
            SecureField("房间密码（没有就留空）", text: $joinPassword)
                .textFieldStyle(.roundedBorder)
            TextField("对房主说的话（可选）", text: $joinMessage)
                .textFieldStyle(.roundedBorder)
            Button {
                let password: String? = joinPassword.isEmpty ? nil : joinPassword
                let message = joinMessage.trimmingCharacters(in: .whitespacesAndNewlines)
                markJoinPending()
                session.joinTogether(
                    code: trimmedJoinCode,
                    password: password,
                    message: message.isEmpty ? nil : message
                )
            } label: {
                Text("加入").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .tint(session.accentColor)
            .disabled(!canAct || trimmedJoinCode.count != 6)
        }
    }

    private var createCard: some View {
        Card {
            Text("创建房间").font(.headline).foregroundColor(.white)
            TextField("房间标题", text: $createTitle)
                .textFieldStyle(.roundedBorder)
            Toggle("公开房间（出现在公开列表里）", isOn: $createPublic)
                .tint(session.accentColor)
            Stepper(value: $createMaxMembers, in: 2...50) {
                Text("人数上限：\(createMaxMembers) 人")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.75))
            }
            Button {
                markJoinPending()
                session.createTogether(
                    title: trimmedCreateTitle,
                    isPublic: createPublic,
                    maxMembers: createMaxMembers
                )
            } label: {
                Text("创建并加入").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .tint(session.accentColor)
            .disabled(!canAct || trimmedCreateTitle.isEmpty)
        }
    }

    private var publicRoomsCard: some View {
        Card {
            HStack {
                Text("公开房间").font(.headline).foregroundColor(.white)
                Spacer()
                Button {
                    loadPublicRooms()
                } label: {
                    Image(systemName: "arrow.clockwise")
                        .font(.footnote.weight(.medium))
                        .foregroundColor(.white.opacity(0.7))
                }
                .buttonStyle(.plain)
            }
            if let rooms = session.togetherPublicRooms {
                if rooms.isEmpty {
                    Text("暂时没有公开房间，可以用房间码加入或自己创建一间")
                        .font(.footnote)
                        .foregroundColor(.white.opacity(0.5))
                } else {
                    LazyVStack(alignment: .leading, spacing: 8) {
                        ForEach(rooms) { room in
                            VStack(alignment: .leading, spacing: 6) {
                                publicRoomRow(room)
                                if pwdRoom?.id == room.id {
                                    passwordJoinRow(room)
                                }
                            }
                        }
                    }
                }
            } else if roomsWaited {
                Text("电脑端没有回应公开房间列表（需要模组 1.9.0+ 并开启一起听）")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.5))
            } else {
                HStack(spacing: 8) {
                    ProgressView().tint(.white)
                    Text("正在获取公开房间…")
                        .font(.footnote)
                        .foregroundColor(.white.opacity(0.55))
                }
            }
        }
    }

    private func publicRoomRow(_ room: TogetherPublicRoom) -> some View {
        let color = RemoteSession.parseCSSColor(room.themeColor) ?? session.accentColor
        let needsPassword = room.hasPassword == true
        let expanded = pwdRoom?.id == room.id
        let playing = nowPlayingText(room.song)
        return HStack(spacing: 10) {
            ZStack {
                Circle().fill(color.opacity(0.22))
                Image(systemName: "music.note")
                    .font(.caption)
                    .foregroundColor(color)
            }
            .frame(width: 36, height: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(room.displayTitle)
                    .font(.body)
                    .foregroundColor(.white)
                    .lineLimit(1)
                Text(publicRoomDetail(room))
                    .font(.caption)
                    .foregroundColor(.white.opacity(0.5))
                    .lineLimit(1)
                if let playing {
                    Text(playing)
                        .font(.caption2)
                        .foregroundColor(.white.opacity(0.4))
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button(needsPassword && expanded ? "取消" : "加入") {
                if needsPassword {
                    pwdRoom = expanded ? nil : room
                    pwdInput = ""
                } else if let code = room.code, !code.isEmpty {
                    markJoinPending()
                    session.joinTogether(code: code, password: nil, message: nil)
                }
            }
            .buttonStyle(.bordered)
            .tint(session.accentColor)
            .disabled(!canAct || (room.code ?? "").isEmpty)
        }
        .padding(.vertical, 2)
    }

    private func passwordJoinRow(_ room: TogetherPublicRoom) -> some View {
        HStack(spacing: 8) {
            SecureField("房间密码", text: $pwdInput)
                .textFieldStyle(.roundedBorder)
                .autocapitalization(.none)
                .disableAutocorrection(true)
            Button("加入") {
                guard let code = room.code, !code.isEmpty else { return }
                let password: String? = pwdInput.isEmpty ? nil : pwdInput
                markJoinPending()
                session.joinTogether(code: code, password: password, message: nil)
                pwdRoom = nil
                pwdInput = ""
            }
            .buttonStyle(.borderedProminent)
            .tint(session.accentColor)
            .disabled(!canAct)
        }
        .padding(.leading, 46)
    }

    private func publicRoomDetail(_ room: TogetherPublicRoom) -> String {
        var parts: [String] = []
        if let host = room.host?.displayName, !host.isEmpty, host != "成员" {
            parts.append("房主 \(host)")
        }
        let count = room.memberCount ?? 0
        let maxCount = room.maxMembers ?? 0
        parts.append("\(count)/\(maxCount) 人")
        if room.hasPassword == true { parts.append("有密码") }
        if room.friendsOnly == true { parts.append("仅好友") }
        if room.requireApproval == true { parts.append("需审批") }
        return parts.joined(separator: " · ")
    }

    private func nowPlayingText(_ song: TogetherSongBrief?) -> String? {
        guard let song, let title = song.title, !title.isEmpty else { return nil }
        let artist = song.artist ?? ""
        return artist.isEmpty ? "正在播放：\(title)" : "正在播放：\(title) - \(artist)"
    }

    // MARK: 房间内

    @ViewBuilder
    private func roomContent(_ room: TogetherRoom) -> some View {
        roomHeaderCard(room)
        playbackCard
        lyricsCard
        queueCard
        searchCard
        chatCard
        favoritesCard
        membersCard
    }

    private func roomHeaderCard(_ room: TogetherRoom) -> some View {
        Card {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(room.displayTitle)
                        .font(.title3.bold())
                        .foregroundColor(.white)
                    Text(roomMeta(room))
                        .font(.caption)
                        .foregroundColor(.white.opacity(0.55))
                }
                Spacer(minLength: 8)
                Button(role: .destructive) {
                    showLeaveAlert = true
                } label: {
                    Text("离开房间").font(.footnote)
                }
                .buttonStyle(.bordered)
            }
            if let code = room.code, !code.isEmpty {
                HStack(spacing: 8) {
                    Text("房间码 \(code)")
                        .font(.footnote.monospacedDigit())
                        .foregroundColor(session.accentColor)
                    Button {
                        UIPasteboard.general.string = code
                    } label: {
                        Image(systemName: "doc.on.doc")
                            .font(.caption)
                            .foregroundColor(.white.opacity(0.6))
                    }
                    .buttonStyle(.plain)
                }
            }
            if let announcement = room.announcement, !announcement.isEmpty {
                Text("公告：\(announcement)")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.75))
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let description = room.description, !description.isEmpty {
                Text(description)
                    .font(.caption)
                    .foregroundColor(.white.opacity(0.5))
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .alert("离开房间", isPresented: $showLeaveAlert) {
            Button("离开", role: .destructive) {
                session.leaveTogether()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("确定要离开「\(room.displayTitle)」吗？")
        }
    }

    private func roomMeta(_ room: TogetherRoom) -> String {
        var parts: [String] = []
        let count = session.togetherMembers.isEmpty ? (room.memberCount ?? 0) : session.togetherMembers.count
        let maxCount = room.maxMembers ?? count
        parts.append("成员 \(count)/\(maxCount)")
        parts.append(room.isPublic == true ? "公开" : "私有")
        if room.allowMemberPlayback == true { parts.append("成员可控制播放") }
        if room.allowMemberQueue == true { parts.append("成员可点歌") }
        if let slow = room.slowModeSec, slow > 0 { parts.append("慢速 \(slow) 秒") }
        return parts.joined(separator: " · ")
    }

    // MARK: 当前播放

    private var playbackCard: some View {
        Card {
            HStack(alignment: .top, spacing: 12) {
                coverView(coverUrl: session.togetherCurrentSong?.coverUrl, size: 56, placeholder: "♪")
                VStack(alignment: .leading, spacing: 3) {
                    Text(currentSongTitle)
                        .font(.headline)
                        .foregroundColor(.white)
                        .lineLimit(2)
                    if !currentSongSubtitle.isEmpty {
                        Text(currentSongSubtitle)
                            .font(.footnote)
                            .foregroundColor(.white.opacity(0.55))
                            .lineLimit(1)
                    }
                    Text("\(playbackStateText) · \(loopModeText)")
                        .font(.caption)
                        .foregroundColor(.white.opacity(0.45))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if let song = session.togetherCurrentSong, !song.songKey.isEmpty {
                    favoriteButton(song)
                }
            }
            progressSlider
            playbackControls
        }
    }

    private var currentSongTitle: String {
        if let song = session.togetherCurrentSong {
            return song.displayTitle
        }
        return session.togetherState == "stopped" ? "没有在播" : "等待房主播放"
    }

    private var currentSongSubtitle: String {
        guard let song = session.togetherCurrentSong else { return "" }
        return [song.artist, song.album]
            .compactMap { $0 }
            .filter { !$0.isEmpty }
            .joined(separator: " · ")
    }

    private var playbackStateText: String {
        switch session.togetherState {
        case "playing": return "播放中"
        case "paused": return "已暂停"
        case "stopped": return "已停止"
        default: return session.togetherState
        }
    }

    private var loopModeText: String {
        switch session.togetherLoopMode {
        case "all": return "列表循环"
        case "one": return "单曲循环"
        case "off": return "不循环"
        default: return session.togetherLoopMode
        }
    }

    private var nextLoopMode: String {
        switch session.togetherLoopMode {
        case "off": return "all"
        case "all": return "one"
        default: return "off"
        }
    }

    private func favoriteButton(_ song: TogetherSong) -> some View {
        let isFavorite = session.togetherIsFavorite(song.songKey)
        return Button {
            // 当前歌曲的喜欢 / 取消走服务端 together.like（电脑端按当前播放切换）。
            session.likeTogetherCurrent()
        } label: {
            Image(systemName: isFavorite ? "heart.fill" : "heart")
                .font(.title3)
                .foregroundColor(isFavorite ? session.accentColor : .white.opacity(0.75))
        }
        .buttonStyle(.plain)
    }

    private var progressSlider: some View {
        let total = max(session.togetherDuration, 0.001)
        let canSeek = session.togetherCanControl && session.togetherDuration > 0
        return VStack(spacing: 4) {
            Slider(
                value: Binding(
                    get: {
                        if scrubbing { return min(max(scrubValue, 0), total) }
                        return min(max(currentPosition, 0), total)
                    },
                    set: { value in
                        scrubValue = value
                        if !scrubbing { scrubbing = true }
                    }
                ),
                in: 0...total,
                onEditingChanged: { editing in
                    if editing {
                        scrubValue = min(max(currentPosition, 0), total)
                        scrubbing = true
                    } else {
                        let target = scrubValue
                        scrubbing = false
                        if canSeek { session.seekTogether(to: target) }
                    }
                }
            )
            .tint(session.accentColor)
            .disabled(!canSeek)
            HStack {
                Text(formatTime(displayedPosition))
                    .font(.caption.monospacedDigit())
                    .foregroundColor(.white.opacity(0.5))
                Spacer()
                Text(formatTime(session.togetherDuration))
                    .font(.caption.monospacedDigit())
                    .foregroundColor(.white.opacity(0.5))
            }
        }
    }

    private var playbackControls: some View {
        let enabled = session.togetherCanControl
        let isPlaying = session.togetherState == "playing"
        return HStack(spacing: 20) {
            Button {
                session.controlTogetherPlayback(action: "previous", position: nil, mode: nil)
            } label: {
                Image(systemName: "backward.fill").font(.title3)
            }
            .disabled(!enabled)
            Button {
                session.controlTogetherPlayback(action: isPlaying ? "pause" : "play", position: nil, mode: nil)
            } label: {
                Image(systemName: isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 42))
            }
            .disabled(!enabled)
            Button {
                session.controlTogetherPlayback(action: "next", position: nil, mode: nil)
            } label: {
                Image(systemName: "forward.fill").font(.title3)
            }
            .disabled(!enabled)
            Button {
                session.controlTogetherPlayback(action: "loop", position: nil, mode: nextLoopMode)
            } label: {
                Image(systemName: session.togetherLoopMode == "one" ? "repeat.1" : "repeat")
                    .font(.title3)
                    .foregroundColor(session.togetherLoopMode == "off" ? Color.white.opacity(0.45) : session.accentColor)
            }
            .disabled(!enabled)
            Button {
                session.controlTogetherPlayback(action: "shuffle", position: nil, mode: nil)
            } label: {
                Image(systemName: "shuffle").font(.title3)
            }
            .disabled(!enabled)
        }
        .foregroundColor(.white)
        .buttonStyle(.plain)
        .opacity(enabled ? 1 : 0.4)
        .frame(maxWidth: .infinity)
        .padding(.top, 4)
    }

    // MARK: 同步歌词

    private var lyricsCard: some View {
        Card {
            Text("同步歌词").font(.headline).foregroundColor(.white)
            lyricsBody
        }
    }

    @ViewBuilder
    private var lyricsBody: some View {
        if currentSongKey.isEmpty {
            Text("当前没有在播放的歌曲")
                .font(.footnote)
                .foregroundColor(.white.opacity(0.5))
        } else if session.togetherLyricsSongKey == currentSongKey {
            if session.togetherLyrics.isEmpty {
                HStack {
                    Text("这首歌没有同步歌词")
                        .font(.footnote)
                        .foregroundColor(.white.opacity(0.5))
                    Spacer()
                    Button("重新获取") {
                        requestLyrics(for: currentSongKey, force: true)
                    }
                    .font(.footnote)
                    .foregroundColor(session.accentColor)
                    .buttonStyle(.plain)
                }
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(lyricsWindowIndices, id: \.self) { index in
                        lyricLineRow(index)
                    }
                }
            }
        } else {
            HStack(spacing: 8) {
                ProgressView().tint(.white)
                Text("正在加载同步歌词…")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.55))
                Spacer()
                Button("重试") {
                    requestLyrics(for: currentSongKey, force: true)
                }
                .font(.caption)
                .foregroundColor(.white.opacity(0.55))
                .buttonStyle(.plain)
            }
        }
    }

    private var currentLyricIndex: Int {
        guard session.togetherLyricsSongKey == currentSongKey, !session.togetherLyrics.isEmpty else {
            return -1
        }
        let position = currentPosition
        var index = -1
        for (offset, line) in session.togetherLyrics.enumerated() where line.start <= position {
            index = offset
        }
        return index
    }

    private var lyricsWindowIndices: [Int] {
        let count = session.togetherLyrics.count
        guard count > 0 else { return [] }
        let current = currentLyricIndex
        let center = current < 0 ? 0 : current
        let lower = max(0, center - 2)
        let upper = min(count - 1, center + 2)
        return Array(lower...upper)
    }

    private func lyricLineRow(_ index: Int) -> some View {
        let line = session.togetherLyrics[index]
        let active = index == currentLyricIndex
        let text = line.text.isEmpty ? "♪" : line.text
        return VStack(alignment: .leading, spacing: 2) {
            Text(text)
                .font(.system(size: active ? 17 : 14, weight: active ? .semibold : .regular))
                .foregroundColor(active ? session.accentColor : Color.white.opacity(0.7))
                .fixedSize(horizontal: false, vertical: true)
            if let translation = line.translation, !translation.isEmpty {
                Text(translation)
                    .font(.system(size: active ? 13 : 11))
                    .foregroundColor(active ? session.accentColor.opacity(0.8) : Color.white.opacity(0.45))
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .onTapGesture {
            if session.togetherCanControl && line.start >= 0 {
                session.seekTogether(to: line.start)
            }
        }
    }

    // MARK: 共享队列

    private var queueCard: some View {
        Card {
            HStack {
                Text("共享队列（\(session.togetherQueue.count)）")
                    .font(.headline)
                    .foregroundColor(.white)
                Spacer()
                if !session.togetherCanEditQueue {
                    Text("只读")
                        .font(.caption2)
                        .foregroundColor(.white.opacity(0.4))
                }
            }
            if session.togetherQueue.isEmpty {
                Text("队列是空的，可以在下面搜索点歌")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.5))
            } else {
                LazyVStack(alignment: .leading, spacing: 6) {
                    ForEach(session.togetherQueue.indices, id: \.self) { index in
                        queueRow(index)
                    }
                }
            }
        }
    }

    private func queueRow(_ index: Int) -> some View {
        let item = session.togetherQueue[index]
        let isCurrent = !currentSongKey.isEmpty && item.song?.songKey == currentSongKey
        let canPlay = session.togetherCanControl
        let canEdit = session.togetherCanEditQueue
        let upDisabled = index <= 0
        let downDisabled = index >= session.togetherQueue.count - 1
        let subtitle = queueSubtitle(item)
        return HStack(spacing: 8) {
            coverView(coverUrl: item.song?.coverUrl, size: 36, placeholder: "\(index + 1)")
            VStack(alignment: .leading, spacing: 2) {
                Text(item.song?.displayTitle ?? "（未知曲目）")
                    .font(.footnote.weight(isCurrent ? .semibold : .regular))
                    .foregroundColor(isCurrent ? session.accentColor : .white)
                    .lineLimit(1)
                if !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.caption2)
                        .foregroundColor(.white.opacity(0.5))
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if isCurrent {
                Image(systemName: "speaker.wave.2.fill")
                    .font(.caption2)
                    .foregroundColor(session.accentColor)
            }
            smallIconButton("play.fill", color: canPlay ? session.accentColor : Color.white.opacity(0.3)) {
                session.togetherPlayQueueItem(itemId: item.id)
            }
            .disabled(!canPlay)
            if canEdit {
                smallIconButton("chevron.up", color: upDisabled ? Color.white.opacity(0.25) : Color.white.opacity(0.75)) {
                    moveQueueItem(item, delta: -1)
                }
                .disabled(upDisabled)
                smallIconButton("chevron.down", color: downDisabled ? Color.white.opacity(0.25) : Color.white.opacity(0.75)) {
                    moveQueueItem(item, delta: 1)
                }
                .disabled(downDisabled)
                smallIconButton("trash", color: Theme.danger.opacity(0.85)) {
                    session.togetherRemoveQueueItem(itemId: item.id)
                }
            }
        }
        .padding(8)
        .background(
            isCurrent ? session.accentColor.opacity(0.12) : Color.white.opacity(0.03),
            in: RoundedRectangle(cornerRadius: 10)
        )
    }

    private func queueSubtitle(_ item: TogetherQueueItem) -> String {
        var parts: [String] = []
        if let artist = item.song?.artist, !artist.isEmpty { parts.append(artist) }
        if let addedBy = item.addedBy?.displayName, !addedBy.isEmpty { parts.append("\(addedBy) 点") }
        return parts.joined(separator: " · ")
    }

    private func smallIconButton(_ systemName: String, color: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(color)
                .frame(width: 26, height: 26)
                .background(Color.white.opacity(0.07), in: Circle())
        }
        .buttonStyle(.plain)
    }

    // MARK: 搜索点歌

    private var searchCard: some View {
        Card {
            Text("点歌").font(.headline).foregroundColor(.white)
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .font(.caption)
                    .foregroundColor(.white.opacity(0.4))
                TextField("歌名 / 歌手", text: $searchQuery)
                    .foregroundColor(.white)
                    .disableAutocorrection(true)
                    .onSubmit { runSearch() }
                Button(searching ? "搜索中…" : "搜索") {
                    runSearch()
                }
                .font(.footnote)
                .foregroundColor(session.accentColor)
                .disabled(searching || trimmedSearchQuery.isEmpty || !canAct)
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 10))

            if let providers = session.togetherSearch?.providers, providers.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(providers) { provider in
                            providerChip(provider)
                        }
                    }
                }
            }

            if !session.togetherCanEditQueue {
                Text("当前房间没有开放成员点歌权限")
                    .font(.caption2)
                    .foregroundColor(.white.opacity(0.4))
            }
            searchResultBody
        }
    }

    private func providerChip(_ provider: OmniProvider) -> some View {
        let id = provider.id ?? ""
        let isSelected = searchProviderId == nil ? (provider.selected == true) : (searchProviderId == id)
        let label = provider.name.isEmpty ? id : provider.name
        return Button {
            searchProviderId = (searchProviderId == id) ? nil : id
            if !lastSearchQuery.isEmpty { runSearch(lastSearchQuery) }
        } label: {
            Text(label)
                .font(.caption)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(
                    isSelected ? session.accentColor.opacity(0.3) : Color.white.opacity(0.07),
                    in: Capsule()
                )
                .foregroundColor(isSelected ? session.accentColor : .white.opacity(0.8))
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder
    private var searchResultBody: some View {
        if searching {
            HStack(spacing: 8) {
                ProgressView().tint(.white)
                Text("正在搜索…")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.55))
            }
        } else if searchTimedOut {
            Text("电脑端没有回应搜索，请重试")
                .font(.footnote)
                .foregroundColor(.white.opacity(0.5))
        } else if let data = currentSearchData {
            if let error = data.error, !error.isEmpty {
                Text(searchErrorText(error))
                    .font(.footnote)
                    .foregroundColor(Theme.danger)
            } else if let results = data.results, !results.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(results) { song in
                        searchResultRow(song, searchId: data.searchId ?? "")
                    }
                }
            } else {
                Text("没有找到相关歌曲")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.5))
            }
        } else {
            Text("搜索在线歌曲，加入队列或下一首播放")
                .font(.caption2)
                .foregroundColor(.white.opacity(0.4))
        }
    }

    private func searchResultRow(_ song: OmniSong, searchId: String) -> some View {
        let title = song.title.isEmpty ? "（未知曲目）" : song.title
        let subtitle = [song.artist, song.album].filter { !$0.isEmpty }.joined(separator: " · ")
        let canAdd = session.togetherCanEditQueue && !searchId.isEmpty
        return HStack(spacing: 8) {
            coverView(coverUrl: song.cover, size: 36, placeholder: "♪")
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.footnote)
                    .foregroundColor(.white)
                    .lineLimit(1)
                if !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.caption2)
                        .foregroundColor(.white.opacity(0.5))
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button("下一首") {
                session.togetherAddToQueue(searchId: searchId, index: song.i ?? 0, position: "next")
            }
            .font(.caption)
            .foregroundColor(canAdd ? session.accentColor : Color.white.opacity(0.3))
            .disabled(!canAdd)
            .buttonStyle(.plain)
            Button("加入") {
                session.togetherAddToQueue(searchId: searchId, index: song.i ?? 0, position: "end")
            }
            .font(.caption)
            .foregroundColor(canAdd ? session.accentColor : Color.white.opacity(0.3))
            .disabled(!canAdd)
            .buttonStyle(.plain)
        }
        .padding(6)
        .background(Color.white.opacity(0.03), in: RoundedRectangle(cornerRadius: 10))
    }

    private func searchErrorText(_ code: String) -> String {
        switch code {
        case "omni-unavailable": return "电脑端不支持在线搜索（需要模组 1.9.0+ 且宿主 Omni 可用）"
        case "disabled": return "电脑端没有开启一起听"
        case "queue-not-allowed": return "没有点歌权限"
        case "invalid-song": return "这首歌不能加入队列"
        case "rate-limited": return "搜索太频繁，请稍后再试"
        default: return "搜索失败：\(code)"
        }
    }

    // MARK: 聊天

    private var chatCard: some View {
        Card {
            Text("房间聊天").font(.headline).foregroundColor(.white)
            if session.togetherMessages.isEmpty {
                Text("还没有消息，说点什么吧")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.5))
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(session.togetherMessages) { message in
                        chatRow(message)
                    }
                }
            }
            HStack(spacing: 8) {
                TextField("说点什么…", text: $chatText)
                    .foregroundColor(.white)
                    .disableAutocorrection(true)
                    .onSubmit { sendChat() }
                Button("发送") {
                    sendChat()
                }
                .font(.footnote.weight(.medium))
                .foregroundColor(canSendChat ? session.accentColor : Color.white.opacity(0.3))
                .disabled(!canSendChat)
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(Color.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 10))
            if let error = session.togetherError, chatErrorCodes.contains(error.code) {
                Text(error.displayText)
                    .font(.caption2)
                    .foregroundColor(Theme.danger)
            }
        }
    }

    private var chatErrorCodes: Set<String> {
        ["muted", "slow-mode", "blocked", "sensitive-word"]
    }

    @ViewBuilder
    private func chatRow(_ message: TogetherChatMessage) -> some View {
        if message.isSystem {
            Text(message.text ?? "")
                .font(.caption2)
                .foregroundColor(.white.opacity(0.4))
                .frame(maxWidth: .infinity, alignment: .center)
        } else {
            VStack(alignment: .leading, spacing: 2) {
                Text(message.senderName)
                    .font(.caption2)
                    .foregroundColor(session.accentColor)
                Text(message.text ?? "")
                    .font(.footnote)
                    .foregroundColor(.white)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    // MARK: 房间收藏 / 成员

    private var favoritesCard: some View {
        Card {
            Text("房间收藏（\(session.togetherFavorites.count)）")
                .font(.headline)
                .foregroundColor(.white)
            if session.togetherFavorites.isEmpty {
                Text("还没有收藏，点播放卡片上的红心收藏当前歌曲")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.5))
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(session.togetherFavorites) { favorite in
                        favoriteRow(favorite)
                    }
                }
            }
        }
    }

    private func favoriteRow(_ favorite: TogetherFavorite) -> some View {
        let song = favorite.song
        let subtitle = favoriteSubtitle(song: song, addedBy: favorite.addedBy?.displayName ?? "")
        return HStack(spacing: 8) {
            coverView(coverUrl: song?.coverUrl, size: 36, placeholder: "♪")
            VStack(alignment: .leading, spacing: 2) {
                Text(song?.displayTitle ?? "（未知曲目）")
                    .font(.footnote)
                    .foregroundColor(.white)
                    .lineLimit(1)
                if !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.caption2)
                        .foregroundColor(.white.opacity(0.5))
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button {
                session.unfavoriteTogether(songKey: favorite.songKey)
            } label: {
                Image(systemName: "heart.fill")
                    .font(.footnote)
                    .foregroundColor(session.accentColor)
            }
            .buttonStyle(.plain)
        }
        .padding(8)
        .background(Color.white.opacity(0.03), in: RoundedRectangle(cornerRadius: 10))
    }

    private func favoriteSubtitle(song: TogetherSong?, addedBy: String) -> String {
        var parts: [String] = []
        if let artist = song?.artist, !artist.isEmpty { parts.append(artist) }
        if !addedBy.isEmpty { parts.append("\(addedBy) 收藏") }
        return parts.joined(separator: " · ")
    }

    private var membersCard: some View {
        Card {
            Text("成员（\(session.togetherMembers.count)）")
                .font(.headline)
                .foregroundColor(.white)
            if session.togetherMembers.isEmpty {
                Text("暂无成员信息")
                    .font(.footnote)
                    .foregroundColor(.white.opacity(0.5))
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(session.togetherMembers) { member in
                        memberRow(member)
                    }
                }
            }
        }
    }

    private func memberRow(_ member: TogetherMember) -> some View {
        let name = member.displayName
        let initial = String(name.prefix(1))
        let online = member.online ?? true
        return HStack(spacing: 8) {
            ZStack {
                Circle().fill(session.accentColor.opacity(member.isHost == true ? 0.3 : 0.15))
                Text(initial.isEmpty ? "?" : initial)
                    .font(.caption.weight(.semibold))
                    .foregroundColor(session.accentColor)
            }
            .frame(width: 28, height: 28)
            VStack(alignment: .leading, spacing: 1) {
                Text(name)
                    .font(.footnote)
                    .foregroundColor(.white)
                    .lineLimit(1)
                if let username = member.username, !username.isEmpty {
                    Text("@\(username)")
                        .font(.caption2)
                        .foregroundColor(.white.opacity(0.4))
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if member.isHost == true { badge("房主", color: session.accentColor) }
            if member.muted == true { badge("禁言", color: Theme.danger) }
            badge(online ? "在线" : "离线", color: online ? Color.green.opacity(0.85) : Color.white.opacity(0.35))
        }
        .padding(.vertical, 2)
    }

    private func badge(_ text: String, color: Color) -> some View {
        Text(text)
            .font(.system(size: 10, weight: .medium))
            .foregroundColor(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.14), in: Capsule())
    }

    // MARK: 通用小组件

    private func coverView(coverUrl: String?, size: CGFloat, placeholder: String) -> some View {
        ZStack {
            RoundedRectangle(cornerRadius: 8).fill(Color.white.opacity(0.06))
            if let url = session.coverProxyURL(coverUrl) {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    } else {
                        coverPlaceholder(placeholder, size: size)
                    }
                }
            } else {
                coverPlaceholder(placeholder, size: size)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: 8))
    }

    private func coverPlaceholder(_ text: String, size: CGFloat) -> some View {
        Text(text)
            .font(.system(size: size >= 50 ? 18 : 10, weight: .medium))
            .foregroundColor(.white.opacity(0.4))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }

    private func errorToast(_ error: TogetherErrorInfo) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.caption)
                .foregroundColor(Theme.danger)
            Text(error.displayText)
                .font(.footnote)
                .foregroundColor(.white)
                .lineLimit(3)
            Spacer(minLength: 0)
            Button {
                session.clearTogetherError()
            } label: {
                Image(systemName: "xmark")
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.white.opacity(0.7))
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Color(red: 0.16, green: 0.09, blue: 0.1), in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Theme.danger.opacity(0.4), lineWidth: 1))
        .padding(.horizontal, 16)
        .padding(.bottom, 14)
    }

    /** 加入 / 创建请求的等待与审批提示（不挡住输入区，固定在底部）。 */
    private func joinNoticeToast(_ text: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: joinPending ? "clock" : "info.circle.fill")
                .font(.caption)
                .foregroundColor(session.accentColor)
            Text(text)
                .font(.footnote)
                .foregroundColor(.white)
                .lineLimit(4)
            Spacer(minLength: 0)
            Button {
                joinPending = false
                joinTimedOut = false
                joinStamp = ""
            } label: {
                Image(systemName: "xmark")
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.white.opacity(0.7))
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Color(red: 0.07, green: 0.1, blue: 0.16), in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(session.accentColor.opacity(0.35), lineWidth: 1))
        .padding(.horizontal, 16)
        .padding(.bottom, 14)
    }

    private func formatTime(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0 else { return "0:00" }
        let total = Int(seconds)
        return String(format: "%d:%02d", total / 60, total % 60)
    }
}
