import SwiftUI

/** 歌词页：滚动高亮 + 点行跳转；译文开关是本机显示偏好，译文随歌词行一起下发。 */
struct LyricsView: View {
    @ObservedObject var session: RemoteSession
    let showTranslation: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationView {
            ZStack {
                Theme.background()
                if session.lyrics.isEmpty {
                    Text(session.song?.title == nil ? "没有在播" : "这首歌没有歌词")
                        .font(.footnote)
                        .foregroundStyle(.white.opacity(0.5))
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
                            .padding(.top, 16)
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
