# iOS 端（SwiftUI）

配合电脑端模组 [Just-Enough-Setting](https://github.com/minecraftmc22/Just-Enough-Setting) v1.6.4+ 使用，
协议（WS 消息、HTTP 接口、UDP 发现）与 Android 端完全一致，代码在 `Sources/` 下：

- `Core/Models.swift` — 协议数据结构（state/position/queue/config/window/revoked、片段与选项）
- `Core/RemoteSession.swift` — WebSocket 会话（断线重连、进度本地推算）+ HTTP（配置读写 / 取消配对 / 封面代理）
- `Core/NowPlayingManager.swift` — 控制中心 / 锁屏「正在播放」：状态挂载、封面代理拉图、控制命令转发回电脑
- `Core/PairingStore.swift` — 本机配对与偏好（UserDefaults）
- `Core/LanDiscovery.swift` — 局域网自动发现（BSD UDP socket，广播 47823，不需要额外 entitlement）
- `Core/QrScanner.swift` — AVFoundation 扫码
- `Features/` — 配对页（扫码 / 局域网 / 手动）、播放主页、歌词、队列、设置、SMTC 编排编辑器

## 构建

不需要在仓库里存 `.xcodeproj`——CI 用 [XcodeGen](https://github.com/yonaskolb/XcodeGen) 从
`project.yml` 生成后再编译，本机自建也一样：

```bash
brew install xcodegen
cd ios && xcodegen generate
open FoliaRemote.xcodeproj
```

GitHub Actions（`.github/workflows/ios.yml`）在 macos-15 上构建**未签名 IPA**：

- push 到 `main`（改动 `ios/**`）→ Actions artifacts 里有 IPA
- 打 `ios-v*` tag → 自动建 Release 并附 `folia-remote-ios-<版本>.ipa`

## 安装到 iPhone

没有付费开发者账号时，用未签名 IPA 侧载：

- **Sideloadly**（Windows/macOS）：连上手机，拖入 IPA，用 Apple ID 签名安装（免费证书 7 天有效期）
- **AltStore / SideStore**：同上，可自动续签
- **Xcode**：`xcodebuild` 或直接把 `ios/Sources` 当源码工程跑（有 Apple ID 就能真机调试）
- 有付费开发者账号：在 `project.yml` 里配好自己的 Team ID 与 bundle id 前缀（`com.minecraftmc22.*`）
  后改回签名构建，或在本地用 Xcode 导出签名 IPA

## 当前范围（1.6.1，版本号跟随安卓端）

- 配对三种方式、播放控制（播放/暂停/上下首/拖进度）、封面与歌曲信息
- 歌词滚动高亮 + 点行跳转 + 译文开关；播放队列 + 点行播放
- 控制中心 / 锁屏「正在播放」：歌名 / 歌手 / 专辑 / 封面 / 进度，控制中心与耳机线控可直接控制播放；
  连接期间循环静音音频占位（iOS 要求本地真正出声才认「正在播放」），后台音频模式保活 WS
- 本机设置：屏幕常亮（只挂播放页）、显示翻译
- 手机改电脑端 SMTC 编排：八个目标的片段增删/排序/文本、选项开关、歌词同步模式与延迟

与 Android 端的差异（后续版本补）：横屏专属布局、应用内更新。
穿透 / 置顶：电脑端模组 1.6.5 起恒回 `available:false`，iOS 端不渲染这两个入口（协议保留）。
