import SwiftUI

/** 队列页：读电脑端推下来的播放队列（最多 500 条），点行就播。 */
struct QueueView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ZStack {
                Theme.background()
                if session.queue.isEmpty {
                    Text(queueHint).font(.footnote).foregroundStyle(.white.opacity(0.5))
                } else {
                    ScrollView {
                        LazyVStack(spacing: 2) {
                            ForEach(session.queue) { item in
                                row(item)
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                }
            }
            .navigationTitle("播放列表")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { dismiss() }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        session.send(.queue)
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
        }
        .preferredColorScheme(.dark)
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
        return Button {
            session.send(.playItem(index: item.i, ref: item.ref))
        } label: {
            HStack {
                Text("\(item.i + 1)")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.white.opacity(0.4))
                    .frame(width: 34, alignment: .leading)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.title.isEmpty ? "（未知曲目）" : item.title)
                        .font(.body.weight(current ? .semibold : .regular))
                        .foregroundStyle(current ? session.accentColor : Color.white)
                        .lineLimit(1)
                    if !item.artist.isEmpty {
                        Text(item.artist).font(.footnote).foregroundStyle(.white.opacity(0.5)).lineLimit(1)
                    }
                }
                Spacer()
                if current {
                    Image(systemName: "speaker.wave.2.fill").foregroundStyle(session.accentColor).font(.caption)
                }
            }
            .padding(.vertical, 8)
            .padding(.horizontal, 10)
            .background(current ? Theme.card : Color.clear, in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
    }
}
