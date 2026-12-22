# WaveLocal

开源（MIT）、无广告的原生 Android 音乐播放器，基于 **Kotlin**、**Jetpack Compose** 与 **Material 3** 构建 —— 面向本地无损音频（`FLAC`、`WAV`、`ALAC`、`MP3`、`M4A`、`OGG`、`OPUS`）以及自建 **Navidrome / OpenSubsonic** 和 **WebDAV** 音乐库，打造轻量、高保真的 Symfonium / Poweramp 开源替代方案。

[English README](README.md) | [技术规格文档 (docs/SPEC.md)](docs/SPEC.md)

## 核心特性

- **纯 Kotlin 二进制音频标签解析器（`:core-audio`）**：
  - 直接从二进制流/文件解析 **FLAC** 的 `STREAMINFO`（采样率、位深、声道数、总采样数与精确时长）和 `VORBIS_COMMENT` 元数据块，无需重型 C/FFmpeg 原生依赖。
  - 完整解析 **ID3v2.3** 与 **ID3v2.4** 标签头及帧（`TIT2`、`TPE1`、`TPE2`、`TALB`、`TRCK`、`TPOS`、`TDRC`/`TYER`、`TCON` 与 `TXXX` ReplayGain 标签），支持 ISO-8859-1、UTF-16 BOM、UTF-16BE 及 UTF-8 编码。
- **OpenSubsonic / Navidrome 与 WebDAV 客户端**：
  - 采用 Subsonic 盐值 + MD5 令牌认证（`t = md5(password + salt)`），绝不在 URL 中传递明文密码，也绝不在日志中输出密码。
  - 内置签名 URL 构建与零外部依赖 JSON 解析，支持 `ping`、`getAlbumList2`、`getAlbum`、`search3`、`getCoverArt` 和 `stream` 接口。
  - 支持 WebDAV `PROPFIND` XML 音频文件发现与 Basic 鉴权头构建。
- **10 段参数均衡器与 ReplayGain 响度均衡**：
  - 10 个标准频段（`31 Hz` – `16 kHz`），内置 6 套预设（`Flat`、`Studio`、`Bass Boost`、`Vocal`、`Acoustic`、`Late Night`），支持自定义预设、自动前级余量补偿（Auto Headroom），以及面向 Android 硬件 `Equalizer` 的对数频率插值映射。
  - 支持 `Off` / `Track` / `Album` / `Auto` 四种 ReplayGain 模式，带 dB-线性增益限幅与防削波峰值限制器（Anti-Clipping Peak Limiter）。
- **无损播放队列引擎与 M3U8 歌单**：
  - 支持确定性随机播放（开启随机时固定当前曲目在队列首位，关闭后恢复原始顺序并保持当前曲目）、单曲/列表/关闭循环、队列拖拽排序以及倒计时/曲末睡眠定时器。
  - 完整支持 `#EXTM3U` / `#PLAYLIST` / `#EXTINF` M3U8 歌单解析与无损往返导出。
- **Jetpack Compose + Material 3 界面（`:app`）**：
  - 媒体库（专辑 / 艺术家 / 曲目分组、搜索、仅看无损筛选、Hi-Res 位深与采样率徽章）。
  - 正在播放页（进度拖动条、FLAC 规格与 ReplayGain 实时徽章、睡眠定时器、可交互播放队列弹窗）。
  - 10 段 EQ 工作室、M3U8 歌单导入导出、Navidrome/WebDAV 服务器配置与测试、迷你播放栏及前台媒体通知助手。

## 构建与测试

环境要求：**OpenJDK 17** 与 Android SDK（`compileSdk = 36`，`minSdk = 26`）。

```bash
# 运行 :core-audio JVM 单元测试与 :app Debug 单元测试
make test

# 构建 Debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# 同时执行测试与 APK 构建
make check

# 清理构建产物
make clean
```

## 开源协议

本项目基于 MIT 协议开源，详见 [LICENSE](LICENSE)。
