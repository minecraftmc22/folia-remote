import SwiftUI

/**
 * 电脑端歌词样式选择（宿主的可视化 / 歌词动画模式，模组 1.7.0+）。
 * 打开时向电脑端要一次列表；电脑端在别处切了样式也会推过来，这里的高亮跟着真值走。
 */
struct LyricStylesSheet: View {
    @ObservedObject var session: RemoteSession
    @Environment(\.dismiss) private var dismiss
    @State private var waited = false

    var body: some View {
        NavigationView {
            ZStack {
                Theme.background()
                Group {
                    if let message = session.lyricStyles {
                        if message.available == false {
                            hint("电脑端不支持切换歌词样式（模组需要 1.7.0+）")
                        } else {
                            List(message.styles ?? []) { style in
                                styleRow(style, current: message.current ?? "")
                            }
                            .listStyle(.plain)
                        }
                    } else if waited {
                        hint("电脑端没有回应，请重新打开")
                    } else {
                        hint("正在读取…")
                    }
                }
            }
            .navigationTitle("电脑端歌词样式")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { dismiss() }
                }
            }
        }
        .preferredColorScheme(.dark)
        .onAppear {
            session.send(.lyricStyles)
            // 电脑端没回应（旧模组）5 秒后给出明确提示，别让人对着「正在读取」发呆。
            DispatchQueue.main.asyncAfter(deadline: .now() + 5) {
                if session.lyricStyles == nil { waited = true }
            }
        }
    }

    private func styleRow(_ style: LyricStyle, current: String) -> some View {
        let isCurrent = style.id == current
        return HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(style.name.isEmpty ? (style.id ?? "") : style.name)
                    .font(.body.weight(isCurrent ? .semibold : .regular))
                    .foregroundStyle(isCurrent ? session.accentColor : Color.white)
                    .lineLimit(1)
            }
            Spacer()
            if isCurrent {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(session.accentColor)
            }
        }
        .padding(.vertical, 8)
        .contentShape(Rectangle())
        .onTapGesture {
            if let id = style.id { session.send(.setLyricStyle(id: id)) }
        }
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    private func hint(_ text: String) -> some View {
        HStack {
            Spacer()
            Text(text).font(.footnote).foregroundStyle(.white.opacity(0.55))
            Spacer()
        }
    }
}
