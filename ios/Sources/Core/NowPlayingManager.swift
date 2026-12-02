import AVFoundation
import MediaPlayer
import UIKit

/**
 * 控制中心 / 锁屏「正在播放」：把电脑端正在播的歌挂到系统 Now Playing，
 * 控制中心、锁屏、耳机 / AirPods 线控的播放/暂停/上下曲/拖进度都转发回电脑端。
 *
 * 手机本身不出声，但远控类 App 想出现在控制中心，必须持有一个激活的 AVAudioSession
 * （category .playback、不产音频）——否则系统不会把本 App 当作「正在播放的应用」，
 * nowPlayingInfo 写了也不显示。
 */
@MainActor
final class NowPlayingManager {
    static let shared = NowPlayingManager()

    private weak var session: RemoteSession?
    private var installed = false
    /** 只在封面变了才重新拉图：position 帧每秒都来，不能每帧发请求。 */
    private var artworkKey: String = ""
    private var artwork: MPMediaItemArtwork?
    private var artworkTask: Task<Void, Never>?

    private init() {}

    // MARK: 挂载 / 卸载

    /** 连上电脑时调用：装控制命令转发 + 激活音频会话，让控制中心认这个 App。 */
    func activate(session: RemoteSession) {
        self.session = session
        installCommandHandlers()
        let audio = AVAudioSession.sharedInstance()
        try? audio.setCategory(.playback, mode: .default, options: [])
        try? audio.setActive(true)
    }

    /** 断开时清干净：控制中心回到「未在播放」，也把音频会话让给真正的播放器。 */
    func clear() {
        session = nil
        artwork = nil
        artworkKey = ""
        artworkTask?.cancel()
        artworkTask = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
    }

    // MARK: 状态同步（RemoteSession 收到 state / position 帧时调用）

    func sync(song: SongInfo?, state: String, position: Double, duration: Double,
              coverProxy: URL?, coverKey: String?) {
        guard session != nil else { return }
        if state == "stopped", song == nil {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        // 在已有信息上合并：position 帧只有进度，不带歌名，直接重建会把标题清掉。
        var info = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
        if let title = song?.title, !title.isEmpty { info[MPMediaItemPropertyTitle] = title }
        if let artist = song?.artist, !artist.isEmpty { info[MPMediaItemPropertyArtist] = artist }
        if let album = song?.album, !album.isEmpty { info[MPMediaItemPropertyAlbumTitle] = album }
        if duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = duration }
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = max(0, position)
        // 暂停时 rate=0，控制中心的进度条才会真的停住。
        info[MPNowPlayingInfoPropertyPlaybackRate] = state == "playing" ? 1.0 : 0.0
        if let artwork {
            info[MPMediaItemPropertyArtwork] = artwork
        } else {
            info.removeValue(forKey: MPMediaItemPropertyArtwork)
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info

        loadArtworkIfChanged(proxy: coverProxy, key: coverKey ?? "")
    }

    /** 封面走电脑端代理（带 token），拉到后单独重挂一次。 */
    private func loadArtworkIfChanged(proxy: URL?, key: String) {
        guard key != artworkKey else { return }
        artworkKey = key
        artwork = nil
        artworkTask?.cancel()
        guard let proxy else { return }
        let url = proxy
        artworkTask = Task { [weak self] in
            guard let (data, response) = try? await URLSession.shared.data(from: url),
                  (response as? HTTPURLResponse)?.statusCode == 200,
                  let image = UIImage(data: data) else { return }
            guard let self else { return }
            self.artwork = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            guard var info = MPNowPlayingInfoCenter.default().nowPlayingInfo else { return }
            info[MPMediaItemPropertyArtwork] = self.artwork
            MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        }
    }

    // MARK: 控制命令转发

    private func installCommandHandlers() {
        guard !installed else { return }
        installed = true
        let center = MPRemoteCommandCenter.shared()
        // 回调不在主线程也不在主 actor 上：转发包一层 main.async。
        func forward(_ command: MPRemoteCommand, _ make: @escaping () -> RemoteCommand) {
            command.addTarget { [weak self] _ in
                let payload = make()
                DispatchQueue.main.async { self?.session?.send(payload) }
                return .success
            }
        }
        forward(center.playCommand, { .play })
        forward(center.pauseCommand, { .pause })
        forward(center.togglePlayPauseCommand, { .toggle })
        forward(center.nextTrackCommand, { .next })
        forward(center.previousTrackCommand, { .previous })
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let position = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime else {
                return .commandFailed
            }
            DispatchQueue.main.async { self?.session?.send(.seek(seconds: position)) }
            return .success
        }
    }
}
