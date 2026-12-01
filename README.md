# Folia 遥控（Android）

用安卓手机遥控电脑上的 [Folia](https://github.com/zaixiaxingzhang/folia-major) 音乐播放器。需要配合 `Just-Enough-Setting` 模组 v1.4+ 使用。

## 功能

- 扫码（`fmp://host:port/code`）或手动输入 `IP:端口 + 配对码` 配对电脑端
- 手机端控制 播放/暂停/下一首/上一首/跳转进度
- 显示 封面 + 歌曲名 + 歌手 + 专辑 + 播放时长 + 逐词高亮歌词
- 系统媒体通知（下拉栏 / 锁屏）也能控制播放，用 `MediaSessionCompat`
- App 内 Liquid Glass 风格界面（[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)）；Android 13+ 完整折射，老设备自动降级为半透明

## 构建

GitHub Action 会自动构建：push 到 `main` 或打 `v*` tag 或手动触发（workflow_dispatch）。产物 APK 在 Actions 的 artifacts 里；tag 触发时附到 GitHub Release。

签名：默认用 debug keystore 签 release 包（可直接安装）。配置以下 Repository Secrets 可切到正式签名：`KEYSTORE_BASE64`（keystore 文件 base64）、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。

本地构建需要 JDK 17 + Android SDK（compileSdk 35）：

```bash
gradle assembleRelease   # 或 ./gradlew assembleRelease（需先生成 wrapper）
```

## 通信协议

见 `Just-Enough-Setting` 模组的 `remote/` 目录。简要：

- 配对：`POST /api/pair {code, deviceName}` → `{token}`
- 状态：WebSocket `/ws?token=` 推 `state`/`position`/`lyrics`；`GET /api/snapshot` 拉全量
- 控制：`{type: toggle|play|pause|next|previous|seek|setVolume}` 经 WS（或 `POST /api/command`）
- 封面：`GET /api/cover?token=&url=` 由电脑端代理

仅在同一局域网内工作，服务默认关闭、配对码一次有效、token 鉴权。

## 许可证

参照上游：界面效果库 Apache-2.0。
