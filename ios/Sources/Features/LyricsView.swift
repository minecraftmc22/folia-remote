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
            VStack(alignment: .leading, spacing: 3) {
                Text(line.text.isEmpty ? "♪" : line.text)
                    .font(.body.weight(current ? .semibold : .regular))
                    .foregroundStyle(current ? session.accentColor : Color.white.opacity(0.55))
                    .fixedSize(horizontal: false, vertical: true)
                if showTranslation, let translation = line.translation, !translation.isEmpty {
                    Text(translation)
                        .font(.footnote)
                        .foregroundStyle(current ? session.accentColor.opacity(0.9) : Color.white.opacity(0.4))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .buttonStyle(.plain)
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
