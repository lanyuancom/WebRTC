package com.example.livestreaming.handler;

import com.fasterxml.jackson.databind.JsonNode; // 变更原因：需要解析信令 JSON；用途：识别 role/signal 并路由
import com.fasterxml.jackson.databind.ObjectMapper; // 变更原因：Jackson 解析入口；用途：把文本消息转为树模型
import com.fasterxml.jackson.databind.node.ObjectNode; // 变更原因：需要构造 JSON 回包；用途：通知 viewer-joined 等事件
import org.springframework.web.socket.BinaryMessage; // 变更原因：保留二进制消息处理；用途：兼容旧实现/后续扩展
import org.springframework.web.socket.TextMessage; // 变更原因：信令与聊天走文本；用途：WebRTC signaling + chat
import org.springframework.web.socket.WebSocketSession; // 变更原因：WebSocket 会话对象；用途：识别并转发消息
import org.springframework.web.socket.handler.AbstractWebSocketHandler; // 变更原因：需要同时处理 Text/Binary；用途：统一 handler 基类

import java.util.Map; // 变更原因：需要保存会话与角色映射；用途：路由信令
import java.util.Set; // 变更原因：需要保存观众集合；用途：广播/转发
import java.util.concurrent.ConcurrentHashMap; // 变更原因：WebSocket 并发访问；用途：线程安全 map
import java.util.concurrent.CopyOnWriteArraySet; // 变更原因：并发遍历/修改；用途：线程安全 set

public class LiveStreamHandler extends AbstractWebSocketHandler { // 变更原因：需要同时处理 Text 与 Binary 消息；用途：支持二进制视频分片转发
    private static final ObjectMapper MAPPER = new ObjectMapper(); // 变更原因：重复创建 ObjectMapper 代价高；用途：复用单例
    private static final Set<WebSocketSession> sessions = new CopyOnWriteArraySet<>(); // 变更原因：HashSet 非线程安全且遍历时可能并发修改；用途：避免广播时抛 ConcurrentModificationException
    private static final Set<WebSocketSession> viewers = new CopyOnWriteArraySet<>(); // 变更原因：WebRTC 需要区分 viewer；用途：向观众转发 broadcaster 信令
    private static final Map<String, WebSocketSession> sessionById = new ConcurrentHashMap<>(); // 变更原因：需要按 id 精准路由；用途：broadcaster ↔ viewer 一对一信令
    private static volatile WebSocketSession broadcaster; // 变更原因：默认只有一个主播；用途：把 viewer 信令转发给主播

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        sessions.add(session);
        sessionById.put(session.getId(), session); // 变更原因：后续路由需要按 id 找会话；用途：signal.target 精准转发
        System.out.println("New client connected: " + session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        String payload = message.getPayload(); // 变更原因：原代码未使用该变量；用途：用于打印收到的消息长度便于排障
        System.out.println("Text received from " + session.getId() + ", size=" + (payload == null ? 0 : payload.length())); // 变更原因：区分文本/二进制；用途：排障信令与聊天

        JsonNode root; // 变更原因：需要解析 JSON；用途：判断消息类型并路由
        try { root = MAPPER.readTree(payload); } catch (Exception e) { root = null; } // 变更原因：聊天/旧消息可能不是 JSON；用途：解析失败则走旧广播逻辑

        if (root != null && root.hasNonNull("type")) { // 变更原因：信令协议要求 type；用途：只对协议消息特殊处理
            String type = root.get("type").asText(); // 变更原因：读取类型；用途：分支处理 role/signal/chat

            if ("role".equals(type)) { // 变更原因：需要登记角色；用途：决定后续信令路由方向
                String role = root.hasNonNull("role") ? root.get("role").asText() : ""; // 变更原因：避免 NPE；用途：容错读取
                if ("broadcaster".equals(role)) { // 变更原因：主播注册；用途：保存唯一 broadcaster 会话
                    broadcaster = session; // 变更原因：记录主播；用途：viewer 信令转发目标
                    viewers.remove(session); // 变更原因：防止角色切换遗留；用途：保持集合一致
                    System.out.println("Role set: broadcaster=" + session.getId()); // 变更原因：排障；用途：确认主播注册成功
                    for (WebSocketSession v : viewers) { notifyBroadcasterViewerJoined(v.getId()); } // 新增原因：服务器重启后主播重新上线但观众已在；用途：让主播重新对所有在线观众发 offer
                } else if ("viewer".equals(role)) { // 变更原因：观众注册；用途：加入 viewers 并通知主播
                    viewers.add(session); // 变更原因：记录观众集合；用途：转发主播 offer/ice
                    System.out.println("Role set: viewer=" + session.getId()); // 变更原因：排障；用途：确认观众注册成功
                    notifyViewerId(session); // 变更原因：viewer 端需要知道自身 id；用途：回传 answer/ice 时携带 viewerId
                    notifyBroadcasterViewerJoined(session.getId()); // 变更原因：主播需要知道有新观众；用途：触发 offer 流程
                    if (broadcaster == null || !broadcaster.isOpen()) { notifyViewerNoBroadcaster(session); } // 新增原因：服务器重启时可能先有观众后有主播；用途：给观众明确提示并等待重连
                } // 变更原因：结束角色分支；用途：不影响其他消息
                return; // 变更原因：role 消息不应再广播；用途：避免干扰
            } // 变更原因：结束 role 处理；用途：继续处理 signal/chat

            if ("signal".equals(type)) { // 变更原因：WebRTC 信令；用途：在 broadcaster 与 viewer 间转发
                String target = root.hasNonNull("target") ? root.get("target").asText() : null; // 变更原因：需要知道发给谁；用途：点对点路由
                forwardSignal(session, payload, target); // 变更原因：统一路由入口；用途：处理 viewer→broadcaster 与 broadcaster→viewer
                return; // 变更原因：信令不应广播给所有；用途：避免泄露/乱序
            } // 变更原因：结束 signal 处理；用途：继续 chat/其他
        } // 变更原因：结束协议消息判断；用途：未知格式走旧逻辑

        // Broadcast message to all clients（保留：用于聊天等非信令文本） // 变更原因：兼容原聊天室/旧协议；用途：最小破坏
        for (WebSocketSession s : sessions) { // 变更原因：沿用原广播模型；用途：让 chat 继续工作
            if (s.isOpen()) { s.sendMessage(message); } // 变更原因：只发给在线会话；用途：避免异常
        } // 变更原因：结束广播；用途：完成一次文本转发
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) throws Exception { // 变更原因：文本 base64 体积太大易断连；用途：用二进制帧传输视频分片
        int size = message.getPayloadLength(); // 变更原因：需要打印分片大小；用途：确认是否持续收到视频流
        System.out.println("Binary received from " + session.getId() + ", bytes=" + size); // 变更原因：链路排障；用途：确认主播端确实在推送二进制分片
        for (WebSocketSession s : sessions) { // 变更原因：保持原有广播模型；用途：把视频分片转发给所有连接的客户端
            if (s.isOpen()) { s.sendMessage(message); } // 变更原因：直接转发二进制消息；用途：观众端可直接 appendBuffer
        } // 变更原因：结束广播循环；用途：完成一次分片转发
    } // 变更原因：结束 handleBinaryMessage；用途：支持二进制直播流

    @Override
    public void afterConnectionClosed(WebSocketSession session, org.springframework.web.socket.CloseStatus status) throws Exception {
        sessions.remove(session);
        viewers.remove(session); // 变更原因：观众断开需移除；用途：避免给无效会话转发
        sessionById.remove(session.getId()); // 变更原因：会话失效；用途：避免路由到已关闭 session
        if (broadcaster != null && broadcaster.getId().equals(session.getId())) { broadcaster = null; } // 变更原因：主播断开；用途：让后续 viewer 正确等待新主播
        System.out.println("Client disconnected: " + session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        sessions.remove(session);
        viewers.remove(session); // 变更原因：传输错误视为失效；用途：清理集合
        sessionById.remove(session.getId()); // 变更原因：避免残留；用途：防止路由失败
        if (broadcaster != null && broadcaster.getId().equals(session.getId())) { broadcaster = null; } // 变更原因：主播异常断开；用途：避免指向坏引用
        System.out.println("Transport error: " + exception.getMessage());
    }

    private void notifyBroadcasterViewerJoined(String viewerId) { // 新增原因：主播需要知道观众加入；用途：由主播发 offer 建立 WebRTC
        try { // 新增原因：网络发送可能失败；用途：不影响主流程
            WebSocketSession b = broadcaster; // 新增原因：避免并发下 broadcaster 变化；用途：取快照
            if (b == null || !b.isOpen()) { return; } // 新增原因：无主播无法通知；用途：避免 NPE
            ObjectNode msg = MAPPER.createObjectNode(); // 新增原因：构造 JSON；用途：发送 viewer-joined 事件
            msg.put("type", "viewer-joined"); // 新增原因：前端分支需要 type；用途：识别事件
            msg.put("viewerId", viewerId); // 新增原因：主播需针对该 viewer 建立 PC；用途：点对点
            b.sendMessage(new TextMessage(msg.toString())); // 新增原因：通过 WS 文本发送；用途：信令通道
        } catch (Exception e) { System.out.println("notify broadcaster failed: " + e.getMessage()); } // 新增原因：输出失败原因；用途：排障
    } // 新增原因：结束方法；用途：结构清晰

    private void notifyViewerId(WebSocketSession viewerSession) { // 新增原因：viewer 端无服务端 sessionId；用途：让其在信令中携带 viewerId
        try { // 新增原因：发送可能失败；用途：不影响主流程
            if (viewerSession == null || !viewerSession.isOpen()) { return; } // 新增原因：会话不可用；用途：避免异常
            ObjectNode msg = MAPPER.createObjectNode(); // 新增原因：构造 JSON；用途：发送 viewer-id
            msg.put("type", "viewer-id"); // 新增原因：前端需区分消息类型；用途：让 viewer 保存自身 id
            msg.put("viewerId", viewerSession.getId()); // 新增原因：下发真实 id；用途：后续回传信令使用
            viewerSession.sendMessage(new TextMessage(msg.toString())); // 新增原因：通过 WS 文本发送；用途：无需额外通道
        } catch (Exception e) { System.out.println("notify viewer-id failed: " + e.getMessage()); } // 新增原因：排障；用途：输出失败原因
    } // 新增原因：结束方法；用途：结构清晰

    private void notifyViewerNoBroadcaster(WebSocketSession viewerSession) { // 新增原因：观众先上线但暂无主播；用途：提示等待主播上线
        try { // 新增原因：发送可能失败；用途：不影响主流程
            if (viewerSession == null || !viewerSession.isOpen()) { return; } // 新增原因：会话不可用；用途：避免异常
            ObjectNode msg = MAPPER.createObjectNode(); // 新增原因：构造 JSON；用途：发送系统提示
            msg.put("type", "system"); // 新增原因：前端需要可识别类型；用途：作为系统提示处理
            msg.put("message", "当前暂无主播，请稍候..."); // 新增原因：给出明确提示；用途：提升体验
            viewerSession.sendMessage(new TextMessage(msg.toString())); // 新增原因：通过 WS 文本发送；用途：无需额外通道
        } catch (Exception e) { System.out.println("notify viewer no broadcaster failed: " + e.getMessage()); } // 新增原因：排障；用途：输出失败原因
    } // 新增原因：结束方法；用途：结构清晰

    private void forwardSignal(WebSocketSession from, String payload, String target) { // 新增原因：集中处理信令路由；用途：减少重复代码
        try { // 新增原因：转发可能失败；用途：避免抛出导致连接关闭
            if (target == null || target.isBlank()) { return; } // 新增原因：缺少目标无法路由；用途：直接丢弃

            if ("broadcaster".equals(target)) { // 新增原因：viewer → broadcaster；用途：把 answer/ice 转发给主播
                WebSocketSession b = broadcaster; // 新增原因：获取当前主播；用途：路由目标
                if (b != null && b.isOpen()) { // 新增原因：仅在主播可用时转发；用途：避免异常
                    JsonNode root = MAPPER.readTree(payload); // 新增原因：需要补齐 viewerId；用途：让主播端能识别来自哪个 viewer
                    if (root instanceof ObjectNode obj) { // 新增原因：确保可修改；用途：写入 viewerId
                        if (!obj.hasNonNull("viewerId")) { obj.put("viewerId", from.getId()); } // 新增原因：viewer 端可能不知道自己的 id；用途：服务端自动补齐
                        b.sendMessage(new TextMessage(obj.toString())); // 新增原因：转发补齐后的信令；用途：主播端可处理 answer/ice
                    } else { // 新增原因：非对象无法补齐；用途：兜底原样转发
                        b.sendMessage(new TextMessage(payload)); // 新增原因：保持兼容；用途：不因格式问题阻塞
                    } // 新增原因：结束对象判断；用途：结构清晰
                } // 新增原因：结束 open 判断；用途：避免异常
                return; // 新增原因：结束该分支；用途：避免继续执行
            } // 新增原因：结束 broadcaster 目标；用途：继续处理 viewer 目标

            WebSocketSession to = sessionById.get(target); // 新增原因：broadcaster → viewer；用途：按 viewerId 精准路由
            if (to != null && to.isOpen()) { to.sendMessage(new TextMessage(payload)); } // 新增原因：只发给目标 viewer；用途：一对一信令
        } catch (Exception e) { System.out.println("forward signal failed: " + e.getMessage()); } // 新增原因：打印失败原因；用途：排障
    } // 新增原因：结束方法；用途：结构清晰
}