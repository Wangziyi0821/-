# 星河岛 Vyrbe 歌词适配 1.0.4

把 Vyrbe（`com.vyrbe.music`）播放器的歌词同步到星河岛（AstraFlow）的 LSPosed 模块。

## 功能

- Hook Vyrbe 的歌词解析方法，拿到逐行歌词与翻译，生成 LRC 文本
- Hook `MediaSession.setMetadata` 获取当前曲目的标题、歌手
- 监听 `com.astraflow.lyrics.ACTION_REQUEST_PLAYER_LYRICS`，按星河岛请求回复
- 通过 `com.astraflow.tool.action.PLAYER_LYRICS` 把歌词 JSON 发送给 `com.android.systemui`

## 安装

1. 安装 APK（Releases 或 `build/signed.apk`）
2. 在 LSPosed 中启用「星河岛 Vyrbe 歌词适配」，作用域勾选 Vyrbe（`com.vyrbe.music`）
3. 重启 Vyrbe（如必要重启手机）后播放带歌词的歌曲

## 适配版本

- Vyrbe 1.7.5（versionCode 12）
- 适配锚点：`oa3.l(String,String,String,String):la3`（歌词文本解析；新版静态确认）、`media.session.MediaSession.setMetadata`（曲目信息）
- Vyrbe 更新后类名或方法结构变化时可能需要重新适配。曲目信息仍通过 `MediaSession.setMetadata` 读取，需在设备实际播放时验证；歌词解析锚点已按新版 APK 更新。

## 说明

模块仅在 Vyrbe 进程内运行；不修改 Vyrbe 的文件或数据。
