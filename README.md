# Folia 遥控（Android / iOS）

用安卓或 iOS 手机遥控电脑上的 [Folia](https://github.com/zaixiaxingzhang/folia-major) 音乐播放器。需要配合 [`Just-Enough-Setting`](https://github.com/minecraftmc22/Just-Enough-Setting) 模组 **v1.6.4+**（电脑端面板里的整页叫「JES」）。

- **Android**（本仓库 `app/`）：Kotlin + Compose，tag `v*` 触发 CI 出 APK
- **iOS**（`ios/`）：SwiftUI，tag `ios-v*` 触发 CI 出未签名 IPA（Sideloadly / AltStore / Xcode 侧载），说明见 [ios/README.md](ios/README.md)；两端协议完全一致

## 功能

- 配对电脑端有三种办法：**扫码**（`fmp://host:port/code`）、**局域网自动发现**（同一 Wi-Fi 下自动列出开着遥控的 Folia，点一台再输 6 位配对码）、**手动输入** `IP:端口 + 配对码`
- 手机端控制 播放/暂停/下一首/上一首/跳转进度
- 显示 封面 + 歌曲名 + 歌手 + 专辑 + 播放时长 + 逐词高亮歌词
- 竖屏一列、**横屏左信息右歌词**：封面/歌曲信息/进度/控制收在左栏，右栏整块是滚动歌词（点一行跳到那一句）
- 横屏默认**沉浸式全屏**（隐藏状态栏与导航栏，从边缘划出可临时唤出）
- 封面那一块**左右滑动切上下首、单击播放/暂停**
- 控制条最右边的**「穿透」**：一点就让电脑上那台 Folia 主窗口鼠标穿透（还看得见、点不到，鼠标事件落到下面的窗口上）；穿透打开后旁边会多出**「置顶」**，把它钉在其他窗口之上。**模组 v1.6.5 起这两个按钮不再出现**：那套开关用的是 Folia 自己的私有窗口桥，模组市场审查不接受，模组已移除该调用，手机端收到 `available:false` 就隐藏按钮
- **多台电脑**：配对过的电脑都留在列表里，随时切换；取消配对是双向的（电脑端的设备表里也会消失）
- **局域网自动发现**：配对页的「局域网」标签会广播探测（UDP 47823），把同一网段里开着遥控服务的电脑列出来（显示主机名、地址、模组版本），不用再去电脑上看 IP
- **手机端改电脑的 SMTC 配置**：三个开关、歌词延迟、五个目标的片段顺序与增删、连接符/自定义文本/进度模板
- **手机端 SMTC**：手机自己的通知栏/锁屏那三行也能用同一套片段编排（歌名、歌手、专辑、歌词、逐词、播放时长、连接符…），开关在手机上、编排存在电脑上
- 设置页 + 关于页（版本与 GitHub 地址）
- **控制中心 / 锁屏播放控制**（iOS 1.6.0 起）：电脑端在播的歌会挂到系统「正在播放」，控制中心、锁屏、耳机线控都能直接 播放/暂停/上下曲/拖进度；断开连接自动清掉
- **主题颜色跟随电脑端**：电脑端模组 v1.6.6+ 会把宿主主题的强调色推过来（随歌 / 随明暗切换而变），播放页、设置、队列、歌词的强调控件跟着一起变；旧模组没推时保持 JES 默认绿
- 设置 → 播放 → **「屏幕常亮」**：停在播放页时不让屏幕熄灭（默认开，只对播放页生效，去别的页面恢复正常息屏）
- 系统媒体通知（下拉栏 / 锁屏）也能控制播放，用 `MediaSessionCompat`
- App 内 Liquid Glass 风格界面（[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)）；Android 13+ 完整折射，老设备自动降级为半透明

## 构建

GitHub Action 会自动构建：push 到 `main` 或打 `v*` tag 或手动触发（workflow_dispatch）。产物 APK 在 Actions 的 artifacts 里；tag 触发时附到 GitHub Release。

签名：默认用仓库里固定的 `keystore/folia-remote.p12`（PKCS12，别名与口令都是 `folia-remote`）签 release 包。
**必须是固定密钥**——debug 签名由每台机器随机生成，签名一变，手机上就既不能覆盖安装，App 内的「下载并安装」也会被系统拒装。
配置以下 Repository Secrets 可切到自己的密钥（优先于仓库里那份）：`KEYSTORE_BASE64`（keystore 文件 base64）、
`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；keystore 格式会自动识别 JKS / PKCS12。

本地构建需要 JDK 17 + Android SDK（compileSdk 37）：

```bash
gradle assembleRelease   # 或 ./gradlew assembleRelease（需先生成 wrapper）
```

## 常见问题

- **扫码没反应 / 扫出来配不上**：模组必须是 **v1.4.1+**（想要手机改配置要 v1.5.0+）。旧版的二维码生成器把格式信息（format info）的位序写反了，矩阵结构看着正常，但所有解码器都判它无效——手机自然扫不出来。配对码只有 90 秒，过期后电脑端会自动换一张新码。
- **一直显示「未在播放」**：App **v1.0.1+** 已修复。旧版把电脑端每秒推送的进度包（`kind=position`，只带进度和播放状态）当成全量状态，于是每秒都会把歌曲、封面、歌词清空一次。现在进度包只更新进度，歌曲信息由 `kind=state` 维护。
- **「局域网」标签搜不到电脑**：先确认电脑端开关是开的；发现走 UDP 广播（47823），Windows 防火墙拦了就用「手动输入」填地址——地址在电脑端「JES」整页里。部分路由器会隔离无线客户端（AP 隔离），这时两台设备互相都看不见。
- **连不上电脑**：电脑上可能有多张网卡，主地址不一定是真实局域网。电脑端面板会列出「其他网卡地址」，用手动输入换一个即可（Hyper-V / VMware / Tailscale 这类虚拟网卡手机连不上）。
- **歌词是空的**：确认电脑端 Folia 里这首歌本身有歌词；逐词高亮需要歌词带词时间戳。

## 通信协议

见 `Just-Enough-Setting` 模组的 `remote/` 目录。简要：

- 配对：`POST /api/pair {code, deviceName}` → `{token}`
- 状态：WebSocket `/ws?token=` 推两种包——`kind=state` 是全量（歌曲/时长/封面/歌词），`kind=position` 只有 `position` + `state`；`GET /api/snapshot` 拉全量快照
- 歌词：`state` 里带 `lyrics[]`，每行有 `fullText`（整行原文）、`words[]`（逐词时间戳）与 `translation`（译文，没有时为空串）
- 控制：`{type: toggle|play|pause|next|previous|seek|setVolume}` 经 WS（或 `POST /api/command`）
- 电脑端窗口：`{type:"window", clickThrough?, alwaysOnTop?}` 改电脑上 Folia 主窗口的穿透 / 置顶；电脑端回一条 `kind=window {available, clickThrough, alwaysOnTop}`（`available:false` 表示这版模组碰不到窗口，手机就不显示那两个按钮）。**模组 v1.6.5 起恒为 `available:false`**——Folia 没有公开的窗口接口，模组不再调用它的私有桥；协议保留，等宿主提供公开接口后可以直接接上
- 播放列表：`{type:"queue"}` 要队列 → 电脑端回一条 `kind=queue`（`items[{i,t,a,r}]` + `length/currentIndex/queueKind`，最多 500 条）；`{type:"playItem", index, ref}` 点歌
- 队列操作（模组 1.7.1+）：`{type:"shuffle"}` 随机打乱；`{type:"removeQueue", indexes, version}` 批量删除
  （电脑端读队列 → 过滤 → `replaceQueue` 原子替换，版本不符整体拒绝）
- 队列封面（模组 1.7.1+）：`kind=queueCovers {version, covers:{"0": "https://..."}}` 按队列位置给缩略图，
  分片发送、换版本重收；手机只拿地址，走电脑端代理加载
- 喜欢（模组 1.7.1+）：`state` 带 `liked`；`{type:"like"}` 切换（电脑端 `toggleLike`，与宿主播放页一致）
- 在线搜索（模组 1.7.1+，宿主 Omni）：`{type:"searchOnline", query, providerId?}` → 电脑端回 `kind=omni`
  （providers / results / searchId，结果带 `c` 封面地址）；`{type:"playSearch", searchId, index, enqueue?}` 播放或加队列
  （歌曲句柄留在电脑端，手机只拿展示字段）
- 歌词样式（模组 1.7.1+）：`{type:"lyricStyles"}` 要列表 → `kind=lyricStyles`（styles / current / available）；
  `{type:"setLyricStyle", id}` 切换宿主可视化模式
- 局域网发现：手机往 UDP **47823** 广播 `{"folia":"remote.discover","v":1}`，电脑端只回给发信人一条
  `{"folia":"remote.announce","name","host","port","version","devices","needsCode":true}`；
  announce 里没有任何 token 或配对码——发现只解决「在哪儿」，配对仍然要码
- 封面：`GET /api/cover?token=&url=` 由电脑端代理（1.7.1 起只代理电脑端明确给过的地址：当前歌曲、
  当前队列封面表和最近一次在线搜索结果）
- 手机端三行：`state`/`position` 消息里的 `phone: {title, artist, album}`，由电脑端用片段引擎渲染；为 `null` 时手机用歌曲原本的三行
- 配置：`GET /api/settings` 读当前 SMTC 编排与选项，`POST /api/settings {layout?, options?}` 提交补丁（由电脑端校验落盘后回推 `kind=config`）
- 撤销：电脑端撤销设备时先发 `{kind:"revoked",reason:"revoked-by-host"}` 再断开；手机据此清本地配对。手机主动删电脑走 `POST /api/unpair`

仅在同一局域网内工作，服务默认关闭、配对码一次有效、token 鉴权。

## 版本

> Android 用 `v*` tag，iOS 用 `ios-v*` tag，两条线各自独立发版；应用内更新只查 Android。

- **1.6.1**（Android）：修**在线搜索点搜索没反应**（电脑端补 `remote.omni` 转发入口）、
  修**歌词样式一直「正在读取」**（补 `remote.lyricStyles` 入口，5 秒无应答给提示）、
  修**切歌后封面缺失**（封面代理核对当前 `coverUrl`）；播放列表与在线搜索结果左侧新增**封面缩略图**
  （`queueCovers` 分片下发，封面仍走电脑端带 token 的代理）。
  新功能需要电脑端模组 **v1.7.1+**，旧模组其它功能不受影响。

- **1.6.0**（Android）：**修「回前台不刷新」**（后台连接被 Doze 掐成半死 / 退避重连没轮到时，界面停在旧歌——
  回前台检查连接新鲜度，过期立即重连并拉快照）+ 设置**「忽略电池优化」** + 播放列表
  **随机打乱 / 站内搜索 / 长按多选批量删除 / 在线搜索添加** + 播放页**喜欢红心**与**电脑端歌词样式选择**。
  新功能需要电脑端模组 **v1.7.0+**，旧模组下相关按钮自动隐藏。

- **1.5.3**（Android）：修**应用内更新误检 iOS 版本**——仓库同时发 Android（`v*`）和 iOS（`ios-v*`）两端，旧版用 `/releases/latest` 会把更晚发布的 iOS Release 当最新（`ios-v1.6.1` 去不掉前缀还被抠出版本号 1.6.1）。现在只认 tag 为 `v数字.数字.数字` 且带 APK 的 Release，iOS 直接跳过。

- **1.6.1**（iOS）：修 **iOS 控制中心/锁屏显示「未在播放」**——iOS 的硬性行为是手机本地不真正出声就不认「正在播放」，现在连接期间循环播放静音音频占位（Spotify Connect 等远控 App 的同款做法，`mixWithOthers` 不打断本地音乐），并声明后台音频模式：App 退到后台不再被挂起，WebSocket 顺带保活（对齐 Android 端前台服务行为）。

- **1.6.0**（iOS）：iOS 端补齐**控制中心 / 锁屏播放控制**——电脑端在播的歌挂到系统「正在播放」（歌名/歌手/专辑/封面/进度），控制中心、锁屏、耳机线控可以直接 播放/暂停/上下曲/拖进度，操作转发回电脑端；断开连接自动清掉。同时 iOS 端版本号改为跟随安卓端（1.5.2 起）。

- **1.5.2**（Android）：**主题颜色跟随电脑端**——电脑端模组 v1.6.6+ 把宿主主题强调色随 WS（`kind:"theme"`）下发，App 全部强调控件（播放/置顶按钮、连接状态、设置勾选、队列高亮、更新按钮等）跟着电脑端换色（随歌 / 随明暗切换而变）；旧模组没推时保持默认绿。配套模组 **v1.6.6+**。

- **1.5.1**：设置新增「播放 → 屏幕常亮」开关（默认开）——停在播放页时用 `FLAG_KEEP_SCREEN_ON` 保持屏幕不熄灭，看歌词不用一直碰屏幕；离开播放页（设置 / 队列 / 歌词页）自动恢复正常息屏。纯手机端行为，对模组版本没有要求（v1.6.4+ 照旧）。

- **1.5.0**：配对页新增**「局域网」标签**——自动搜索同一 Wi-Fi 下开着手机遥控的 Folia（显示主机名 / 地址 / 模组版本），点一台再输 6 位配对码即可；搜不到时自动退回「手动输入」。配合模组 **v1.6.4+**（电脑端的开关现在会记进配置，重启 Folia 不用重新打开；改端口当场生效，不用关了再开）。

- **1.4.0**：播放控制条右边新增「穿透」按钮——一键让电脑端 Folia 主窗口鼠标穿透（看得见、点不到）；穿透打开后旁边出现「置顶」，把窗口钉在其他窗口之上。两个开关都由电脑端维护，手机只显示它回的真值（壁纸模式下穿透会被拒绝、Wayland 下置顶会被静默忽略，按钮会自己弹回去）。需要模组 **v1.6.3+**；**模组 v1.6.5 起该功能移除**（宿主私有接口，市场审查不接受），按钮会自动隐藏。
- **1.3.0**：应用内更新——设置页新增「检查更新」与「自动检测更新」开关；启动时自动查 GitHub 最新 Release，有新版本就弹窗（版本号 + 更新日志 + 下载并安装 / 不再提醒），下载完成后直接拉起系统安装器；装之前会校验包签名，签名不一致会明说原因而不是让系统丢一句「应用未安装」。
- **1.2.1**：修横屏播放控制被屏幕下边缘切掉（左栏改成按剩余高度算封面，不再写死 42%）；背景封面加真实模糊（原来整屏就是一张未模糊的封面，封面自带的歌手名放大会变成压在标题和歌词上的巨大噪点）；歌词列表上下淡出、当前行不再半张卡露头；新增「播放列表」页（读电脑端队列、点一行就播）与「显示翻译」开关（设置 → 歌词）；修桥里 `unsubs.push(...).filter` 的写法——每次启动都会白记一条「订阅失败」。
- **1.2.0**：横屏改为「左信息 + 右歌词」并默认沉浸式全屏；封面区左右滑动切歌、单击播放/暂停；歌词点一行跳转；新增「手机端 SMTC」页（手机通知/锁屏三行 + 是否显示封面）；配对页加返回箭头并重排；主题换成深色 scheme（之前是 M3 亮色默认值，深底上会出现深灰字与紫色按钮）。
- **1.1.0**：横屏布局、多电脑配对与切换、设置页、手机端 SMTC 编排、关于页；修掉连接层「旧 socket 收尾回调打翻新连接」。
- **1.0.1**：修扫码配不上（二维码格式信息位序）与「状态每秒被清空」（进度包当全量状态解析）。
- **1.0.0**：首个可用版本。

## 许可证

参照上游：界面效果库 Apache-2.0。
