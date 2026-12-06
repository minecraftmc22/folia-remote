import SwiftUI

/** 歌词面板：滚动高亮 + 点行跳转，歌词页 sheet 和横屏左栏共用。 */
struct LyricsPane: View {
    @ObservedObject var session: RemoteSession
    let showTranslation: Bool

    var body: some View {
        if session.lyrics.isEmpty {
            VStack(spacing: 6) {
                Text(session.song?.title == nil ? "没有在播" : "这首歌没有歌词")
                    .font(.footnote)
                    .foregroundStyle(.white.opacity(0.5))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 14) {
                        ForEach(session.lyrics) { line in
                            lyricRow(line)
                                .id(line.id)
                        }
                        Color.clear.frame(height: 120)
                    }
                    .padding(.horizontal, 24)
                    .padding(.vertical, 16)
                }
                .onChange(of: currentLineIndex) { index in
                    guard index >= 0, index < session.lyrics.count else { return }
                    withAnimation(.easeInOut(duration: 0.3)) {
                        proxy.scrollTo(session.lyrics[index].id, anchor: .center)
                    }
                }
            }
        }
    }

    private var currentLineIndex: Int {
        let position = session.position
        var index = -1
        for (offset, line) in session.lyrics.enumerated() where line.start <= position {
            index = offset
        }
        return index
    }

    private func lyricRow(_ line: LyricLine) -> some View {
        let current = currentLineIndex == session.lyrics.firstIndex(where: { $0.id == line.id })
        return Button {
            session.send(.seek(seconds: line.start))
        } label: {
            // 卡片式歌词（对齐 Android 端）：当前行强调色底 + 亮字，其他行半透明玻璃卡片。
            VStack(alignment: .leading, spacing: 3) {
                lyricText(line, active: current)
                    .font(.body.weight(current ? .semibold : .regular))
                    .fixedSize(horizontal: false, vertical: true)
                if showTranslation, let translation = line.translation, !translation.isEmpty {
                    Text(translation)
                        .font(.footnote)
                        .foregroundStyle(current ? Color.white.opacity(0.75) : Color.white.opacity(0.4))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(
                RoundedRectangle(cornerRadius: 14)
                    .fill(current ? session.accentColor.opacity(0.18) : Color.white.opacity(0.06))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14)
                    .strokeBorder(current ? session.accentColor.opacity(0.45) : Color.white.opacity(0.08), lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
    }

    /**
     * 逐词高亮（对齐 Android 端 buildLyricText）：当前时间落在词的 [startTime, endTime)
     * 内则该词加粗亮起，唱过的词变暗、没唱的次亮。
     * 只在「这一行是当前行」且词序列能拼回整行原文时逐词（西文歌词词不带空格，
     * 只有 fullText 里有，对不上时整行渲染避免错位）。
     */
    private func lyricText(_ line: LyricLine, active: Bool) -> Text {
        let words = line.words ?? []
        let joined = words.map { $0.text ?? "" }.joined()
        let full = line.text.isEmpty ? joined : line.text
        guard active, words.count > 1, joined == full, !full.isEmpty else {
            // 注意这里返回的是 Text：Text.foregroundStyle 要 iOS 17，必须用 foregroundColor（iOS 13+）。
            return Text(full.isEmpty ? "♪" : full).foregroundColor(.white)
        }
        var result = Text("")
        for word in words {
            let end = word.endTime ?? 0
            let start = word.startTime ?? 0
            let done = session.position >= end
            let currentWord = session.position >= start && session.position < end
            var piece = Text(word.text ?? "")
                .foregroundColor(currentWord ? .white : Color.white.opacity(done ? 0.55 : 0.85))
            if currentWord { piece = piece.bold() }
            result = result + piece
        }
        return result
    }
}

/** 歌词页：横屏/竖屏都可用，包一层导航壳。 */
struct LyricsView: View {
    @ObservedObject var session: RemoteSession
    let showTranslation: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationView {
            ZStack {
                Theme.background()
                LyricsPane(session: session, showTranslation: showTranslation)
            }
            .navigationTitle(session.song?.title ?? "歌词")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { dismiss() }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button { session.send(.queue) } label: {
                        Image(systemName: "list.bullet")
                    }
                }
            }
        }
        .preferredColorScheme(.dark)
    }
}
