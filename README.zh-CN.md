# WaveLocal

开源、无广告的原生 Android 音乐播放器，面向本地无损音频与自建 Navidrome / OpenSubsonic 和 WebDAV 音乐库，采用零第三方依赖的纯 Kotlin DSP 核心与 Jetpack Compose 构建。

[English](README.md) | 简体中文

![Android](https://img.shields.io/badge/Android-API%2026--36-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin + Compose](https://img.shields.io/badge/Kotlin%202.1-Jetpack%20Compose%20%2B%20M3-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

---

## 为什么选择 WaveLocal？

市面上大多数 Android 音乐播放器要么捆绑会员订阅、广告与闭源统计 SDK，要么难以将本地 Hi-Res FLAC 目录与自建 Navidrome / WebDAV 音乐库统一管理。WaveLocal 提供了一套轻量、透明、面向发烧友的开源方案：

- **零原生 C/FFmpeg 依赖的标签与协议引擎**：纯 Kotlin/JVM 模块 `:core-audio` 直接解析二进制 FLAC `STREAMINFO`/`VORBIS_COMMENT`/`PICTURE`、ID3v2.3/2.4 标签、M3U8 歌单、RFC 8259 JSON 与 WebDAV `PROPFIND` XML，不引入任何第三方运行时依赖。
- **真 10 段均衡器与防削波 ReplayGain**：通过频率对数插值将 10 段（`31 Hz`–`16 kHz`）曲线精准映射到任意 Android 硬件 `Equalizer` 频段，配合自动前级余量补偿（Auto Headroom）与峰值防削波 ReplayGain（`Track` / `Album` / `Auto`）。
- **本地与自建媒体库统一体验**：在一个离线优先界面内同时扫描设备 `MediaStore` 本地音频，以及接入 **Navidrome / OpenSubsonic**（加盐 MD5 令牌鉴权）和 **WebDAV**（基于 `Socket`/`SSLSocket` 的 RFC 4918 `PROPFIND` 目录同步）。
- **硬件级凭据隔离**：服务器密码绝不写入明文 JSON；`WaveCredentialVault` 通过 **Android Keystore AES-256-GCM** 加密保存密码，并配置 `allowBackup="false"` 防止凭据随云备份外泄。
- **完整的 Android 媒体生命周期**：独立的 `mediaPlayback` 前台服务（`WavePlaybackService`）、`MediaSession` 锁屏与蓝牙 AVRCP 控制、`AudioFocus` 闪避/自动恢复状态机，以及耳机拔出即暂停（`ACTION_AUDIO_BECOMING_NOISY`）。

---

## 系统架构

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/wavelocal-architecture.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/wavelocal-architecture.light.png">
  <img alt="WaveLocal 系统架构图" src="docs/architecture/wavelocal-architecture.light.png" width="100%">
</picture>

> 交互式查看：[交互式 HTML](docs/architecture/wavelocal-architecture.html) · [浅色 SVG](docs/architecture/wavelocal-architecture.light.svg) · [深色 SVG](docs/architecture/wavelocal-architecture.dark.svg)

**一眼看懂**

- **双模块职责隔离（`:core-audio` 与 `:app`）**：所有二进制标签解析、DSP 运算、播放队列、M3U8 编解码和远程协议客户端均位于纯 Kotlin/JVM 的 `:core-audio` 中，无需 Android 模拟器即可在毫秒级完成 JVM 单元测试。
- **前台播放桥接层**：`WaveLocalViewModel` 通过 `WavePlaybackHost` / `PlayerBridge` 驱动 `WavePlaybackService`，将 `android.media.MediaPlayer` 与 `android.media.audiofx.Equalizer` 无缝绑定至 `MediaSession` 和 `Notification.MediaStyle`。
- **加密状态边界**：`WaveLocalPersistence` 将曲库、歌单、EQ 与队列序列化为私有 `SharedPreferences` JSON（强制剔除密码字段），全部服务器密码统一交由 `WaveCredentialVault`（`AndroidKeyStore` AES-256-GCM）独立加密存储。

---

## 核心工作流

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/wavelocal-workflow.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/wavelocal-workflow.light.png">
  <img alt="WaveLocal 核心工作流图" src="docs/architecture/wavelocal-workflow.light.png" width="100%">
</picture>

> 交互式查看：[交互式 HTML](docs/architecture/wavelocal-workflow.html) · [浅色 SVG](docs/architecture/wavelocal-workflow.light.svg) · [深色 SVG](docs/architecture/wavelocal-workflow.dark.svg)

1. **音频发现与凭据解封**：从设备 `MediaStore` 选择本地音频，或触发远程服务器同步；访问远程音源时在内存中通过 `WaveCredentialVault` 解密密码，按需生成 Subsonic 加盐 MD5 签名 URL 或 WebDAV Basic 鉴权头。
2. **二进制标签增强**：`AudioTagParser` 直接读取音频流中的 FLAC `STREAMINFO`/`VORBIS_COMMENT` 或 ID3v2.3/2.4 帧，提取位深、采样率、Hi-Res 徽章、内嵌封面与 ReplayGain 响度标签。
3. **队列编排与 DSP 计算**：`PlaybackQueue` 构建当前播放序列（确定性 Fisher-Yates 随机播放固定当前曲目于首位、循环模式、睡眠定时器），随后由 `EqualizerEngine` 与 `ReplayGainCalculator` 计算硬件 EQ 毫贝值与防削波线性增益。
4. **前台服务与硬件输出**：`WavePlaybackService` 启动 `foregroundServiceType="mediaPlayback"` 前台服务，初始化 `MediaPlayer`，将硬件 `Equalizer` 绑定至对应 `audioSessionId`，并向 `MediaSession` 同步元数据与封面（锁屏及蓝牙 AVRCP）。
5. **音频焦点与异常保护**：`AudioFocusStateMachine` 在收到可闪避提示音时将音量平滑降至 `25%`，来电中断后按状态自动暂停/恢复，耳机断开（`ACTION_AUDIO_BECOMING_NOISY`）立即暂停；文件丢失或流不可达时显式展示错误提示而非静默失败。

---

## 核心能力

### 音频格式与二进制标签引擎（`:core-audio`）

| 格式 | 类型 | 元数据与规格提取能力 |
| :--- | :--- | :--- |
| `FLAC` | 无损 / Hi-Res | 直接解析二进制 `STREAMINFO`（采样率、位深、声道数、精确时长）、`VORBIS_COMMENT`、`PICTURE` 封面及前置 ID3v2 的混合 FLAC |
| `WAV` / `ALAC` | 无损 | 扩展名与容器识别、MediaStore 与远程规格合并、Hi-Res 徽章（`>= 24-bit` 或 `> 48 kHz`） |
| `MP3` | 有损 | 完整解析 **ID3v2.3** 与 **ID3v2.4**（`TIT2`、`TPE1`、`TPE2`、`TALB`、`TRCK`、`TPOS`、`TDRC`/`TYER`、`TCON`、`TXXX` ReplayGain 与 `APIC` 封面），兼容 ISO-8859-1 / UTF-16 BOM / UTF-16BE / UTF-8 |
| `M4A` / `OGG` / `OPUS` | 有损 | 本地 `MediaStore` 与 OpenSubsonic / WebDAV 自动发现与播放 |

### 自建媒体库协议支持

| 协议 | 认证机制 | 支持能力 |
| :--- | :--- | :--- |
| **Navidrome / OpenSubsonic**（`1.16.1`） | 加盐 MD5 令牌（`t = md5(password + salt)`），绝不发送明文 `p=` 参数 | `ping`、`getAlbumList2`、`getAlbum`、`search3`、`getCoverArt`、`stream`；内置零依赖 RFC 8259 `SimpleJson` 解析 OpenSubsonic `samplingRate`、`bitDepth`、`channelCount` 与 `replayGain` |
| **WebDAV**（RFC 4918） | RFC 7617 `Authorization: Basic` 请求头，自研 `Socket`/`SSLSocket` 传输层（支持 SNI 与主机名校验） | `OPTIONS` 连通性测试、递归 `PROPFIND` 音频目录同步（最多 2 层深度 / 24 个目录）、自动识别目录封面（`cover.jpg`、`folder.jpg`、`front.jpg`、`album.jpg`）及鉴权流播放 |

### 10 段均衡器、ReplayGain 与播放队列工作室

- **10 段参数均衡器（`EqualizerEngine`）**：覆盖 `31, 62, 125, 250, 500, 1K, 2K, 4K, 8K, 16K Hz`，增益限幅 `[-12.0, +12.0] dB`；内置 6 套预设（`Flat`、`Studio`、`Bass Boost`、`Vocal`、`Acoustic`、`Late Night`），支持自定义预设保存/删除、自动前级余量补偿以及面向 Android 硬件 EQ 的对数频率毫贝映射。
- **ReplayGain 响度均衡（`ReplayGainCalculator`）**：支持 `Off` / `Track` / `Album` / `Auto`（顺序播放优先专辑增益，随机播放切换曲目增益），提供独立前级增益、`[-18, +12] dB` 限幅及防削波峰值限制器（`appliedLinear <= ceilingLinear / peak`）。
- **播放队列、睡眠定时器与 M3U8（`PlaybackQueue`、`M3u8Codec`）**：支持种子确定性 Fisher-Yates 随机、单曲/列表/关闭循环、队列拖拽排序与下一首插播、倒计时与曲末暂停定时器，以及 `#EXTM3U` / `#PLAYLIST` / `#EXTINF` 无损往返导入导出。
- **Jetpack Compose + Material 3 界面（`:app`）**：五大主页面（**Library**、**Playing**、**EQ Studio**、**Playlists**、**Servers**），支持关键词搜索、仅看无损筛选、64 条上限的 `CoverArtLoader` LRU 封面缓存、底部常驻迷你播放栏以及可交互队列弹窗。

---

## 快速开始

### 环境要求

- **OpenJDK 17+**
- **Android SDK**（`compileSdk = 36`，`minSdk = 26`，`targetSdk = 36`）
- 已配置 `ANDROID_HOME`（未设置时 `Makefile` 默认指向 `$(HOME)/Library/Android/sdk`）

### 构建与测试命令

```bash
# 运行全部 :core-audio JVM 单元测试与 :app Debug 单元测试
make test

# 构建 Debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# 一键执行全部测试并构建 Debug APK
make check

# 清理所有 Gradle 构建产物
make clean
```

对应的原生 Gradle 命令：

```bash
./gradlew :core-audio:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

### Android 权限说明

WaveLocal 仅申请本地音频播放与用户自配服务器所需的最小权限集合 —— 零广告 SDK、零埋点上报、不申请定位/通讯录，也无需 Root 或 Shizuku：

| 权限 | 用途 |
| :--- | :--- |
| `READ_MEDIA_AUDIO`（API 33+）/ `READ_EXTERNAL_STORAGE`（`maxSdkVersion="32"`） | 通过 `MediaStore` 扫描本机音频并读取二进制 FLAC/ID3v2 标签 |
| `FOREGROUND_SERVICE` 与 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | 通过 `WavePlaybackService` 保持后台无损播放不被系统回收 |
| `POST_NOTIFICATIONS`（API 33+） | 展示常驻 `Notification.MediaStyle` 媒体播控通知 |
| `INTERNET` | 仅用于连接用户主动配置的 Navidrome/OpenSubsonic 或 WebDAV 服务器 |

---

## 项目结构

```text
openWavelocal/
├── core-audio/                          # 纯 Kotlin/JVM 核心库（零第三方运行时依赖）
│   └── src/
│       ├── main/kotlin/io/wavelocal/core/
│       │   ├── AudioFocusPolicy.kt      # AudioFocus 状态机（闪避、暂停、自动恢复）
│       │   ├── AudioModels.kt           # Track、Album、Artist、Playlist、ServerConfig 模型
│       │   ├── AudioTagParser.kt        # 二进制 FLAC STREAMINFO/Vorbis 与 ID3v2.3/2.4 解析器
│       │   ├── EqualizerEngine.kt       # 10 段均衡器、预设、自动余量与对数频段映射
│       │   ├── M3u8Codec.kt             # 扩展 M3U8 歌单解析与无损导出
│       │   ├── PlaybackQueue.kt         # 确定性随机、循环模式与睡眠定时器
│       │   ├── ReplayGainCalculator.kt  # Track/Album/Auto ReplayGain 与防削波计算
│       │   ├── SubsonicClient.kt        # 加盐 MD5 令牌客户端与 RFC 8259 SimpleJson
│       │   ├── WavePersistenceCodec.kt  # 自动剔除密码的 JSON 快照编解码器
│       │   └── WebDavClient.kt          # Socket/SSLSocket RFC 4918 PROPFIND 与 XML 解析
│       └── test/kotlin/io/wavelocal/core/
├── app/                                 # 原生 Android Jetpack Compose + Material 3 应用
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   └── java/io/wavelocal/app/
│       │       ├── MainActivity.kt
│       │       ├── data/                # WaveLocalCatalog、WaveLocalPersistence、WaveCredentialVault、CoverArtLoader
│       │       ├── player/              # WavePlaybackService、WavePlayerController、WaveMediaNotificationHelper、WaveMediaActionReceiver
│       │       ├── ui/                  # components/CoverArtBox、screens/（5 个页面）、theme/Theme
│       │       └── viewmodel/           # WaveLocalViewModel
│       └── test/java/io/wavelocal/app/
├── docs/
│   ├── SPEC.md                          # 完整技术规格与验证矩阵
│   └── architecture/                    # Archify 交互式 HTML 与浅/深色 PNG、SVG 架构图
├── .github/                             # Issue 与 Pull Request 模板
├── CONTRIBUTING.md                      # 贡献指南与工程规范
├── SECURITY.md                          # 安全威胁模型、凭据边界与漏洞披露流程
├── Makefile                             # 标准 test / build / check / clean 构建目标
└── LICENSE                              # MIT 开源协议
```

---

## 文档、贡献与安全

- **[技术规格文档（`docs/SPEC.md`）](docs/SPEC.md)** — 二进制解析规范、DSP 算法、协议契约与测试矩阵。
- **[贡献指南（`CONTRIBUTING.md`）](CONTRIBUTING.md)** — 双模块架构边界、纯 JVM 测试规范、提交约定与 PR 清单。
- **[安全策略（`SECURITY.md`）](SECURITY.md)** — 本地优先威胁模型、Android Keystore 加密机制、TLS/WebDAV 注意事项与私密漏洞报告渠道。
- **[开源协议（`LICENSE`）](LICENSE)** — 基于 MIT License 发布。
