## 2026-04-15

- **修复**：`src/main/resources/static/broadcaster.html` 获取摄像头时报 `navigator.mediaDevices` 为空导致的 `getUserMedia` 读取异常。  
  **原因**：部分环境（非安全上下文/旧浏览器/内嵌 WebView）不存在 `navigator.mediaDevices`。  
  **方案**：增加 `getUserMedia` 兼容分支与更清晰的错误提示（包含 HTTPS/localhost 要求）。

- **修复**：`src/main/resources/static/broadcaster.html`、`src/main/resources/static/viewer.html` WebSocket 地址硬编码导致跨环境不可用/HTTPS 混合内容问题。  
  **原因**：硬编码 `ws://` 在 HTTPS 场景会被浏览器拦截，且固定 IP/端口不利于部署。  
  **方案**：根据 `location.protocol` 自动选择 `ws/wss`，并使用 `location.host` 组装 `/ws/live`。

- **修复**：`src/main/resources/static/viewer.html` 无法看到直播（仅反复设置 `video.src`）。  
  **原因**：直播端发送的是 WebM 分片，观看端用 `data:` URL 反复替换无法连续拼接播放。  
  **方案**：改为 MediaSource (MSE) + SourceBuffer 追加分片，队列化处理避免 `appendBuffer` 状态冲突。

- **修复/排障增强**：直播端可能在 WebSocket 还未 `OPEN` 时开始推流，导致观看端只 “connected” 但收不到消息。  
  **原因**：`startStreaming()` 中 `initWebSocket()` 是异步连接，推流逻辑未等待连接就绪；同时后端缺少“收到/广播”日志不利于定位。  
  **方案**：直播端增加 `waitForSocketOpen()` 并在发送前检查 `readyState`；后端将会话集合改为线程安全并打印收到消息大小与广播会话数。

- **修复**：观看端仍只连接成功但无画面（大概率因文本 base64 视频分片过大导致断连/丢弃）。  
  **原因**：视频分片经 base64+JSON 文本发送会显著膨胀，容易触发 WebSocket 文本消息大小限制与高开销；服务端可能在进入 handler 前就断开。  
  **方案**：视频流改为 WebSocket 二进制帧（`BinaryMessage`）转发，观看端 `binaryType=arraybuffer` 直接 MSE `appendBuffer`；聊天仍走 JSON 文本。

- **修复/增强**：增加 WebSocket 容器缓冲区并让观看端按主播实际 `mimeType` 建立 MSE。  
  **原因**：即使改为二进制帧，默认 WebSocket 缓冲区仍可能过小导致分片被拒；同时不同浏览器 `MediaRecorder` 实际编码可能与观看端猜测不一致。  
  **方案**：新增 `WebSocketContainerConfig` 将 maxText/maxBinary 提升到 2MB；主播端发送 `meta(mimeType)`，观看端优先用该 `mimeType` 创建 `SourceBuffer` 并打印追加字节数便于排障。

- **修复**：MSE 追加 WebM 分片失败导致 `SourceBuffer has been removed`，观看端始终无画面。  
  **原因**：`MediaRecorder` 产生的 WebM 分片并不保证是 MSE 可连续拼接的 init/cluster 段，浏览器会关闭 `MediaSource` 并移除 `SourceBuffer`。  
  **方案**：改用 WebRTC 传输音视频（WebSocket `/ws/live` 仅作为信令通道转发 offer/answer/ice），观看端直接 `video.srcObject = remoteStream` 实时播放；聊天仍保留广播。

- **修复**：WebRTC 协商卡在 `connecting`（观众端未显示画面）。  
  **原因**：viewer 发送的 `answer/ice` 未携带 `viewerId`，主播端按 `viewerId` 关联 `RTCPeerConnection` 时会忽略该信令，导致 ICE/SDP 交换不完整。  
  **方案**：服务端在 viewer 注册时下发 `viewer-id`，并在 viewer→broadcaster 转发信令时自动补齐 `viewerId=fromSessionId`；前端 viewer 发送 answer/ice 时携带 `viewerId`。

- **修复**：WebRTC 已 `connected` 但观众端仍黑屏。  
  **原因**：Chrome 自动播放策略可能阻止带音频的远端流自动播放，且未在 `ontrack` 触发 `play()` 时难以暴露该问题。  
  **方案**：`viewer.html` 的 `remoteVideo` 增加 `muted/playsinline`，并在 `ontrack` 时主动调用 `video.play()` 打印被拦截原因。

- **优化**：`viewer.html` 聊天框位置与布局。  
  **原因**：原布局聊天区域与画面间距较大且输入/发送控件不够紧凑。  
  **方案**：新增 `pageContainer` 让视频与聊天同宽居中，将聊天框紧贴放在画面下方，并用 flex 布局对齐输入框与发送按钮。

- **优化**：`viewer.html` 聊天区改为“上消息下输入”的直播平台布局。  
  **原因**：需要让输入框固定在底部、消息在其上方滚动显示，交互更接近直播平台。  
  **方案**：`chatContainer` 改为 column flex 固定高度，`chatMessages` 使用 `flex:1` 滚动，移除标题并缩小间距。

- **优化**：`viewer.html` 聊天区平台风（半透明黑底/白字）。  
  **原因**：需要更贴近直播平台的视觉风格与交互反馈。  
  **方案**：聊天容器与消息区使用半透明黑底+圆角+阴影；文字改白色系；输入框与按钮改暗色风格并增加 focus/hover/active 反馈。

- **优化**：`viewer.html` 聊天覆盖在画面内（不与画面分离）。  
  **原因**：期望像直播平台一样：画面下方是输入框，消息显示在输入框上方滚动，整体覆盖在视频画面上。  
  **方案**：新增 `videoStage` 相对定位容器，在视频内部用 `chatOverlay` 绝对定位到底部；消息区与输入条均为半透明并开启滚动/交互。

- **修复**：服务器断开/重启后，刷新 `viewer.html` 可能看不到画面（需要手动重开主播页）。  
  **原因**：服务端重启会丢失内存中的会话/角色与 WebRTC 协商上下文；客户端无自动重连与重协商机制，导致 viewer 只能连上 WS 但无法重新拿到 offer/媒体。  
  **方案**：`broadcaster.html` 与 `viewer.html` 增加 WebSocket 指数退避自动重连；断线后清理旧 `RTCPeerConnection` 并在重连后重新注册角色；服务端在主播重新上线时遍历在线 viewer 重新触发 `viewer-joined` 以重建连接。

- **优化**：`viewer.html` 适配手机/电脑并全屏显示画面。  
  **原因**：原布局为固定宽高，手机与不同屏幕比例下无法铺满；全屏场景下状态栏与输入框易被刘海/安全区遮挡。  
  **方案**：`pageContainer/videoStage` 改为 `100vw/100vh` 全屏，`remoteVideo` 使用 `object-fit: cover`；`status/chatOverlay` 增加 `safe-area-inset` 适配。

- **优化**：`broadcaster.html` 支持切换摄像头来源（内置/外接）。  
  **原因**：部分电脑使用外接摄像头，需要在直播过程中切换视频输入设备。  
  **方案**：增加摄像头下拉框枚举 `videoinput`；切换时重新采集并对所有 `RTCPeerConnection` 使用 `sender.replaceTrack()` 无缝替换视频轨道。

- **优化**：`broadcaster.html` 支持手机摄像头（WeCam/Continuity Camera）动态接入。  
  **原因**：手机摄像头类软件可能在页面打开后才注册为新的 `videoinput` 设备，导致下拉框不更新。  
  **方案**：增加“刷新设备”按钮并监听 `mediaDevices.devicechange`，在设备热插拔时自动重新枚举摄像头列表。

- **修复/优化**：观众端发的聊天主播端看不到，并为未登录用户生成编号。  
  **原因**：后端会广播聊天消息，但主播页未处理 `type=chat` 的消息；同时未登录无法拿到用户名。  
  **方案**：`viewer.html` 生成并持久化 `用户XXXX` 编号，发送聊天时携带 `user` 字段并显示为 `XX用户: ...`；`broadcaster.html` 增加聊天展示区并渲染收到的 `chat` 消息。

- **优化**：`broadcaster.html` 聊天像抖音一样覆盖在画面左下角滚动。  
  **原因**：独立聊天框与直播画面分离，不符合直播平台常见交互。  
  **方案**：新增 `videoStage` 容器并把聊天渲染到 `liveChatOverlay`（左下角、半透明气泡、仅保留最近 20 条）。

- **文档**：新增超详细 `README.md`（适配 Gitee 展示）。  
  **原因**：需要清晰说明功能、架构、快速启动、HTTPS 部署与常见问题，提升项目可读性与推荐概率。  
  **方案**：补齐项目介绍/特性/结构/部署/Nginx 配置/信令协议/FAQ 等。

- **文档**：`README.md` 新增业务流程图与直播数据流程图（Mermaid）。  
  **原因**：提高项目可理解性与可传播性，便于在 Gitee 作为示例项目展示。  
  **方案**：补充“业务流程（用户视角）”与“数据流（媒体 vs 信令/聊天）”两张 Mermaid 图。

- **文档/协议**：补充开源说明并新增 MIT 协议文件。  
  **原因**：开源仓库需要明确授权协议，便于社区使用与传播。  
  **方案**：`README.md` 增加 MIT License 说明，并在根目录新增 `LICENSE`。

- **文档**：`README.md` 增加页面截图（用户端/直播端）。  
  **原因**：Gitee 项目展示需要直观的效果图，提高可读性与推荐概率。  
  **方案**：在 README 中引用仓库根目录的 `用户端.png`、`直播端.png`。

- **文档**：`README.md` 补充开发工具/环境、项目图标、Roadmap、社群、赞助与贡献指南。  
  **原因**：完善开源项目“标准要素”，提升可维护性、参与度与推荐概率。  
  **方案**：增加 `webrtc.png` 项目图标展示；补充开发环境说明；新增功能计划列表；加入 QQ 群链接；加入 `wxpay.png` 赞助位；补充贡献指南章节。

- **文档**：扩展 `README.md` 的 Roadmap（对齐抖音/快手能力）。  
  **原因**：更贴近真实直播平台的能力分层与演进路径，增强项目展示与后续迭代方向。  
  **方案**：将 Roadmap 按阶段拆分（直播间能力/互动玩法/连麦PK/内容安全/工程化运维/平台化商业化）并补充更完整条目。

- **文档**：修复 `README.md` 中 Mermaid“直播数据流程图”语法错误。  
  **原因**：Mermaid 10.9.3 对节点文本换行与特殊字符更严格，原图中使用 `\n` 触发解析失败。  
  **方案**：将节点文本改为引号包裹并用 `<br/>` 换行，同时对边标签加引号提升兼容性。

- **文档**：`README.md` 增加 QQ 群图片占位 `qqqun.jpg`。  
  **原因**：社群入口使用二维码/群截图更直观，方便读者扫码加入。  
  **方案**：在“讨论社群”章节增加 `qqqun.jpg` 引用，并提示将图片放在仓库根目录。

- **文档**：将 `README.md` 的 `10. License` 移到文档末尾。  
  **原因**：开源仓库常见结构为“介绍/使用/贡献”在前，License 放在结尾更符合阅读习惯。  
  **方案**：保持标题不变，将 License 章节移动到 README 最后一节。

- **仓库**：初始化 Git 并推送到 Gitee。  
  **原因**：将当前项目纳入版本管理并发布到远程仓库。  
  **方案**：新增 `.gitignore`（排除构建产物等），初始化仓库、提交并推送到 `https://gitee.com/lanyuan/WebRTC.git`。

- **优化**：`broadcaster.html` 支持“先切换摄像头，再开始直播”。  
  **原因**：原实现将摄像头下拉框绑定到开播状态，导致必须先点播放才能切换来源。  
  **方案**：移除默认禁用逻辑，仅在“没有检测到摄像头设备”时禁用下拉框；停止直播后也继续允许切换与预览。

## 2026-04-16

- **文档**：`README.md` 将“讨论社群”与“打赏赞助”图片显示宽度固定为 200。  
  **原因**：避免图片过大导致阅读节奏被打断，并在不同屏幕下保持视觉一致性。  
  **方案**：把原来的 Markdown 图片语法改为带 `width="200"` 的 `<img>`，并在修改处补充注释说明用途。

