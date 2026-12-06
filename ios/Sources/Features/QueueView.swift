import SwiftUI
import UIKit

/** 队列页：读电脑端推下来的播放队列（最多 500 条），点行就播；进编辑模式可拖动改顺序。 */
struct QueueView: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss
    @State private var editMode: EditMode = .inactive

    init(session: RemoteSession) {
        self.session = session
        // iOS 15 没有 scrollContentBackground：全局把 List 的底色与单元格底色清空，
        // 让下面的 Theme.background() 透出来，保持和其它页一致的深色玻璃感。
        UITableView.appearance().backgroundColor = .clear
    }

    var body: some View {
        NavigationView {
            ZStack {
                Theme.background()
                if session.queue.isEmpty {
                    Text(queueHint).font(.footnote).foregroundStyle(.white.opacity(0.5))
                } else {
                    List {
                        ForEach(session.queue) { item in
                            row(item)
                        }
                        .onMove(perform: move)
                        .deleteDisabled(true)
                    }
                    .listStyle(.plain)
                    .environment(\.editMode, $editMode)
                }
            }
            .navigationTitle("播放列表")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { dismiss() }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    HStack(spacing: 16) {
                        Button {
                            withAnimation { editMode = editMode == .active ? .inactive : .active }
                        } label: {
                            Image(systemName: editMode == .active ? "checkmark.circle.fill" : "arrow.up.arrow.down")
                                .foregroundStyle(session.accentColor)
                        }
                        Button {
                            session.send(.queue)
                        } label: {
                            Image(systemName: "arrow.clockwise")
                        }
                    }
                }
            }
        }
        .preferredColorScheme(.dark)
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
        return HStack {
            if editMode == .active {
                Image(systemName: "line.3.horizontal")
                    .foregroundStyle(.white.opacity(0.4))
                    .font(.caption)
            }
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
        .contentShape(Rectangle())
        .onTapGesture {
            if editMode == .inactive {
                session.send(.playItem(index: item.i, ref: item.ref))
            }
        }
    }
}
