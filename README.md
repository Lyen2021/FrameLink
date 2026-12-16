# FrameLink

一款纯点对点（P2P）运行的低延迟安卓屏幕共享工具，支持 **Android 手机/平板** 与 **纯静态网页接收端（含 iOS Safari / 桌面浏览器）** 实时观看画面与声音（当前版本：`v0.1.0`）。

应用不包含任何自有后端服务器，也不使用任何 TURN 中转服务器：公网模式下仅通过公共 MQTT 信令交换连接信息，音视频媒体流全程在发送端与接收端之间直接端到端加密传输（WebRTC DTLS-SRTP）。

- 网页接收端在线地址：`https://lyen2021.github.io/FrameLink/`（支持 `?room=123456` 一键填入房间号）

---

## 核心功能

- **双连接模式（公网 6 位房间号 + 局域网直连）**：
  - **公网房间号**：随机生成 6 位数字房间号，借助公共 MQTT over TLS（`broker.emqx.io:8883` / `wss://broker.emqx.io:8084/mqtt`）与多节点公共 STUN（IPv6 直连优先 + IPv4 NAT 打洞）建立纯 P2P 连接，无需同一局域网。
  - **局域网直连**：同 Wi-Fi 下自动通过 UDP 广播发现设备（也可手动输入局域网 IP），经本地 WebSocket 信令毫秒级直连，不经外网。
- **高帧率保清晰度推流**：
  - 支持 `1080p / 720p`、`60 fps / 30 fps`、`6 / 8 / 10 / 12 Mbps` 档位配置，视频传输锁定 `MAINTAIN_RESOLUTION` 策略，优先保持清晰度不主动降分辨率糊屏。
- **应用内声音 + 可选麦克风双通道混音与独立调音**：
  - 基于 Android 10+ `AudioPlaybackCapture` 采集本机游戏/应用内声音，可按需叠加麦克风语音混音（`PcmAudioMixer`）。
  - 接收端（安卓端与网页端）均支持通过 `framelink_control` DataChannel 实时独立调节 **内录音量（0%–150%）** 与 **麦克风音量（0%–150%）**，调节结果本地持久化。
- **纯静态网页接收端（零构建、免安装）**：
  - `web/` 目录为纯静态 HTML/CSS/JS 单页应用，内置本地打包的 `mqtt.min.js`（零第三方运行时 CDN 依赖），支持 `?room=` 分享链接直达、iOS Safari「添加到主屏幕」全屏体验、防息屏（Wake Lock）与 3 秒自动隐藏操控抽屉。
- **10 秒内 ICE 自动无缝重连与实时诊断**：
  - 网络短暂抖动或切网时，两端自动在 10 秒窗口内触发 `restartIce` 重协商，不强行退出观看界面；直播画面提供可开关的半透明实时统计胶囊（分辨率、帧率、码率、编码、RTT、丢包率及 P2P 链路类型），丢包超过 4% 时提示但不降画质。
- **交互式静水涟漪背景与低端机自动降级**：
  - 首页、发送端、接收端连接页、设置页、日志页与网页连接页采用深水交互底色，手指划过或拖动产生扩散涟漪、松手自然平复；**观看直播画面全程禁用模糊与水波**。低内存设备、省电模式、关闭系统动画或网页 `prefers-reduced-motion` 时自动降级关闭，亦可在「防断流设置 / 设置与说明」中手动开关。
- **双端本地诊断日志（默认关闭）**：
  - 安卓端与网页端默认完全关闭日志采集（关闭时零文件写入与定时统计开销）；开启后仅保留最近 300 条内存环形记录，安卓端另按单文件 2 MB × 最多 3 个滚动文件（上限 6 MB）落盘，支持应用内查看、清空与导出分享。

---

## 编码与接收端选择说明

FrameLink 面向 **1 对 1 实时屏幕共享**，发送端在开始共享前需先选择本次面向的 **接收端类型**，两端会在信令握手阶段自动核对类型与编码能力：

| 选项 | 适用场景 | 编码与推流策略 | 连接方式 |
| :--- | :--- | :--- | :--- |
| **安卓接收端** | 另一台 Android 手机或平板使用 FrameLink App 观看 | 可自由选择 **H.264**（默认 `8 Mbps`）或 **H.265**（默认 `6 Mbps`）。选择 H.265 时会先检查两端硬件编解码能力，任一端不支持时自动回落至 H.264 并给出提示 | 支持「公网房间号」与「局域网直连」 |
| **网页接收端** | iPhone / iPad Safari 或电脑浏览器打开网页接收端观看 | 自动锁定网页低延迟 **H.264**（Constrained Baseline、禁用 B 帧 `KEY_MAX_B_FRAMES = 0`、低延迟编码优先级、SDP 起始码率 `8000 kbps`），确保浏览器首帧秒开且不卡顿 | 自动锁定「公网房间号」，支持一键复制带 `?room=` 的网页直达链接 |

- **选错接收端类型时的提示**：若发送端选了「安卓接收端」却用网页打开房间，或选了「网页接收端」却用安卓 App 加入房间，信令层（`ReceiverNegotiator`）会拒绝建立错误编码流，并在两端界面给出明确的中文指引，提示切回对应接收端类型后重连。
- 相关源码：`app/src/main/java/com/framelink/app/model/StreamConfig.kt`、`app/src/main/java/com/framelink/app/signaling/ReceiverNegotiator.kt`、`app/src/main/java/org/webrtc/LowLatencyH264EncoderFactory.kt`、`app/src/main/java/com/framelink/app/webrtc/SdpUtils.kt`

---

## 隐私与安全说明

本项目在设计上遵循「**无自有后端、纯 P2P 直连、零遥测、最小化暴露**」原则，所有行为均可在源码中核实：

1. **无自有服务器与无 TURN 中转，媒体流端到端加密**
   - 画面与声音完全不经过任何作者自建服务器或第三方媒体中转节点（代码中硬性禁止任何 `turn:` / `turns:` 配置，并由单元测试守卫），全程通过 WebRTC 标准 DTLS-SRTP 点对点直连传输。
   - 外部连接仅包含两类公共基础设施：
     - 公共 MQTT 信令（仅在公网房间模式下用于交换房间握手、SDP 与 ICE 候选）：`ssl://broker.emqx.io:8883`（安卓端 TLS 加密）与 `wss://broker.emqx.io:8084/mqtt`（网页端 WSS 加密）。房间频道使用加盐 SHA-256 哈希主题（`framelink/v1/<sha256>`），避免纯 6 位房间号在公共 Broker 上被轻易撞库订阅。
     - 公共 STUN 地址发现节点（仅协助获取外网映射端口，不转发音视频流）：`stun.miwifi.com`、`stun.chat.bilibili.com`、`stun.qq.com`、`stun.cloudflare.com`、`stun.l.google.com`。
   - 相关源码：`app/src/main/java/com/framelink/app/signaling/MqttSignalingClient.kt`、`app/src/main/java/com/framelink/app/webrtc/IceServersConfig.kt`、`web/app.js`

2. **本地无遥测、日志默认关闭且自动 IP 脱敏**
   - 应用与网页端均未集成任何广告、埋点统计、第三方分析或自动崩溃上传 SDK（可在 `gradle/libs.versions.toml` 与 `app/build.gradle.kts` 核对全部依赖）。
   - `AndroidManifest.xml` 已设置 `android:allowBackup="false"`，禁止系统云备份或 ADB 备份应用私有数据。注：清单中 `android:usesCleartextTraffic="true"` 仅用于局域网直连模式下连接同 Wi-Fi 发送端的本地 WebSocket（`ws://<局域网IP>:8765`），公网信令强制走 TLS/WSS。
   - 诊断日志默认关闭；用户手动开启后，所有记录与导出内容均自动对公网 IPv4 / IPv6 及 ICE 候选地址做脱敏掩码处理，且只在用户主动点击分享或下载时才离开本机。
   - 相关源码：`app/src/main/java/com/framelink/app/logging/FrameLinkLog.kt`、`app/src/main/java/com/framelink/app/logging/LogSanitizer.kt`、`app/src/main/AndroidManifest.xml`

3. **最小化权限声明**
   - `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE`：建立公网信令与局域网/P2P 音视频传输；
   - `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PROJECTION` / `FOREGROUND_SERVICE_MICROPHONE`：Android 14+ 后台持续录屏与可选麦克风混音所需的前台服务权限；
   - `RECORD_AUDIO`：Android `AudioPlaybackCapture` 系统应用内声音采集及可选麦克风混音所需运行时权限（拒绝后仍可仅共享画面）；
   - `POST_NOTIFICATIONS`：Android 13+ 在通知栏常驻共享状态与控制入口；
   - `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` / `WAKE_LOCK`：防后台断流与屏幕常亮引导（由用户按需主动授权）。
   - 不申请定位、通讯录、相册、短信或全盘存储读写权限。

> 如对安装包来源有顾虑，建议直接审阅上述源码并在本地使用 Android Studio / Gradle 自行编译安装。

---

## 环境要求与构建

### 运行环境
- **Android App**：Android 10（API 29）及以上（`targetSdk = 35`，支持 `arm64-v8a` / `armeabi-v7a`）。
- **网页接收端**：现代支持 WebRTC 的浏览器（桌面 Chrome / Edge / Firefox / Safari，以及 iOS / iPadOS Safari；公网部署需 HTTPS 以启用 WebRTC、防息屏与剪贴板能力）。

### 从源码构建 Android App
- **开发工具**：Android Studio（Ladybug 或更高版本）
- **JDK 版本**：JDK 17（项目内置 Gradle Wrapper `8.11.1`，AGP `8.7.3`，Kotlin `2.1.0`）

```bash
# 运行全部单元测试
./gradlew testDebugUnitTest

# 编译调试安装包（产物位于 app/build/outputs/apk/debug/）
./gradlew assembleDebug
```

Windows PowerShell / CMD 可将 `./gradlew` 替换为 `.\gradlew.bat`。

### 本地预览网页接收端
`web/` 目录无需构建步骤，可直接用任意静态文件服务器托管，或部署到 GitHub Pages / Cloudflare Pages 等静态托管平台。

---

## 使用方法

### 1. Android 发送端 → Android 接收端（公网 / 局域网）
1. 在发送设备打开 FrameLink，进入 **「发送端（共享本机）」**。
2. 接收端类型选择 **「安卓接收端」**，按需选择连接模式（**公网房间号** 或 **局域网直连**）、分辨率、帧率、编码（`H.264` / `H.265`）、码率与音频开关（内录 / 麦克风）。
3. 点击 **「开始共享」** 并授权系统录屏与音频权限。
4. 在另一台安卓设备进入 **「观看端（接收画面）」**：
   - 公网模式：输入发送端显示的 6 位房间号并点击连接；
   - 局域网模式：等待同 Wi-Fi 自动发现卡片出现点击连接，或手动输入局域网 IP。
5. 进入全屏画面后，可点击屏幕唤出悬浮菜单，随时调节画面适配、横竖屏锁定、双通道音量（0%–150%）与诊断 HUD。

### 2. Android 发送端 → 网页接收端（iPhone / 电脑浏览器）
1. 在发送设备进入 **「发送端（共享本机）」**，接收端类型选择 **「网页接收端」**（自动切至公网 6 位房间号与网页低延迟 H.264 编码）。
2. 点击 **「开始共享」**，然后点击 **「一键复制网页分享链接」** 发给接收设备（也可直接告知 6 位房间号）。
3. 在电脑浏览器或 iPhone Safari 中打开分享链接（`?room=` 会自动填入 6 位房间号），点击 **「连接并观看」** 即可解锁音频并进入全屏观看。
   - **iPhone 推荐用法**：在 Safari 中点击底部分享按钮 → **「添加到主屏幕」**，从桌面图标打开即可隐藏地址栏获得完整全屏视野。

---

## 已知限制

- **纯 P2P 无 TURN 在极端 NAT 环境下可能无法直连**：当发送端与接收端同时处于双端对称型 NAT（Symmetric NAT）且均无公网 IPv6、或所在企业/校园 Wi-Fi 拦截 UDP 流量时，纯 P2P 打洞可能失败（应用会自动诊断并提示原因）。建议切换手机 5G 流量或开启家庭宽带 IPv6，或在同 Wi-Fi 下改用局域网直连。
- **公网模式依赖第三方免费公共信令与 STUN 服务**：公网 6 位房间号使用公共 EMQX Broker（`broker.emqx.io`）与公共 STUN 列表，其连通性与可用性受第三方公共服务运行状态及本地网络策略影响；局域网直连模式不受外网影响。
- **部分安卓应用禁止系统内录**：受 Android `AudioPlaybackCapture` 系统策略限制，部分声明了 `allowAudioPlaybackCapture="false"` 的应用或受版权保护内容可能无法采集内录声音，这是系统级限制。
- **iOS Safari 播放策略限制**：iOS 浏览器要求在用户点击手势内解锁音频上下文，因此进入网页接收端时需手动点击一次「连接并观看」按钮才能同时开启声音。
- **单房间 1 对 1 设计**：当前版本聚焦低延迟单人观看体验，同一房间同时只服务一个接收端，不支持多人同时拉流观看。

---

## 更新日志

### v0.1.0（2026-12-17）
- **同城异网纯 P2P 1080p60**：支持 6 位公网房间码，优先 IPv6 直连并辅以多节点公共 STUN 打洞，零 TURN 中转，同时保留同 Wi-Fi 局域网直连。
- **双通道声音与独立音量**：支持应用内声音采集与可选麦克风混音，安卓与网页接收端均可实时独立调节内录音量与麦克风音量（0%–150%）。
- **按接收端类型自动协商编码**：发送端建房前先选「安卓接收端」（支持 H.264 / H.265 自由切换，不支持 H.265 时自动回落）或「网页接收端」（强制网页低延迟 H.264、关 B 帧、8000 kbps 起步）；选错接收端类型时会给出明确提示。
- **公网网页接收端免安装上线**：已部署至 `https://lyen2021.github.io/FrameLink/`，发送端内置默认地址并支持一键复制 `?room=` 直达链接，方便电脑浏览器与 iPhone 添加到主屏幕全屏观看。
- **液态玻璃视觉与触摸水波背景**：全面升级液态玻璃卡片与橙色无限环品牌图标；首页、发送端、网页连接页等静态页面加入触摸水波荡漾效果（直播画面完全关闭，低端机与省电模式自动降级）。
- **断线 10 秒自动恢复与双端诊断日志**：网络短暂波动时自动在 10 秒窗口内重连不退出画面；双端新增本地日志开关（默认关闭零开销，开启后自动 IP 脱敏并支持一键导出）。

---

## 免责声明

- 本项目仅作为个人学习交流与设备间屏幕共享工具发布，不提供任何商业云端推流或中转服务。
- 请仅在获得设备与内容合法使用权的前提下进行屏幕与声音共享，并自觉遵守相关应用及平台的版权与隐私规定。
- 本软件按“现状（AS IS）”提供，不作任何明示或暗示的担保；因第三方公共网络节点波动、NAT 限制或使用本工具产生的任何直接或间接风险与后果，均由使用者自行承担。
