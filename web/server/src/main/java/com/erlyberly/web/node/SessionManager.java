package com.erlyberly.web.node;

import com.erlyberly.web.ws.WsBroker;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 连接会话管理：每个 sessionId 对应一个独立的 NodeSession（独立 NodeAPI 连接），
 * 支持多开——不同浏览器窗口各自连接不同节点互不干扰。
 * <p>
 * 会话生命周期：页面开着就有活跃 WebSocket；最后一个 WS 断开（窗口关闭/崩溃）后
 * 延迟 {@link #IDLE_REMOVE_MINUTES} 分钟回收 NodeSession（释放节点连接与 remsh 子进程），
 * 期间同窗口刷新会重连 WS 并取消回收。这样"继承旧 sid 的新窗口"只能领养到
 * 最近关闭的会话，隔了几分钟打开则拿到全新会话。
 */
@Service
public class SessionManager {

    public static final String DEFAULT_SESSION = "default";

    /** 最后一个 WS 断开后，会话保留多久才回收 */
    private static final long IDLE_REMOVE_MINUTES = 2;

    private final WsBroker wsBroker;
    private final Map<String, NodeSession> sessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService cleaner =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "erlyberly-session-cleaner");
                t.setDaemon(true);
                return t;
            });
    private final Map<String, ScheduledFuture<?>> pendingRemoval = new ConcurrentHashMap<>();

    public SessionManager(WsBroker wsBroker) {
        this.wsBroker = wsBroker;
        this.wsBroker.setShellInputRouter((sid, data) -> {
            try {
                NodeSession s = sessions.get(sid);
                if (s != null) {
                    s.shellWrite(data);
                }
            } catch (Exception ignored) {
            }
        });
        this.wsBroker.setConnectionListener(new WsBroker.ConnectionListener() {
            @Override
            public void onConnect(String sid) {
                cancelPendingRemoval(sid);
            }

            @Override
            public void onDisconnect(String sid) {
                scheduleIdleRemoval(sid);
            }
        });
    }

    public NodeSession get(String sessionId) {
        return sessions.get(sessionId);
    }

    public synchronized NodeSession getOrCreate(String sessionId) {
        NodeSession created = sessions.computeIfAbsent(sessionId, id ->
                new NodeSession(id, (type, data) -> wsBroker.send(id, type, data)));
        // erlyberly helper 模块加载在目标节点上、全局共享：仅当没有其他会话连接同一
        // 目标节点时，才允许本会话断开时卸载它（否则对方 RPC 会 undef → 元组形状异常）
        created.setHelperUnloadGate(() -> !hasOtherSessionOnSameNode(created));
        return created;
    }

    /** 是否存在其他打开且当前连接着同一目标节点的会话 */
    private boolean hasOtherSessionOnSameNode(NodeSession self) {
        String remote = self.remoteNodeName();
        if (remote == null) {
            return false;
        }
        for (NodeSession s : sessions.values()) {
            if (s == self || s.isClosed() || !s.isConnected()) {
                continue;
            }
            if (remote.equals(s.remoteNodeName())) {
                return true;
            }
        }
        return false;
    }

    /** 关闭并移除会话 */
    public synchronized void remove(String sessionId) {
        cancelPendingRemoval(sessionId);
        NodeSession s = sessions.remove(sessionId);
        if (s != null) {
            s.shutdown();
        }
    }

    /** 最后一个 WS 断开后延迟回收；期间该会话有新 WS 连接则取消 */
    private void scheduleIdleRemoval(String sid) {
        ScheduledFuture<?> future = cleaner.schedule(() -> {
            try {
                if (wsBroker.hasLiveConnection(sid)) {
                    return; // 刷新后重连了，不回收
                }
                synchronized (SessionManager.this) {
                    NodeSession s = sessions.remove(sid);
                    if (s != null) {
                        s.shutdown();
                    }
                }
            } catch (Exception ignored) {
            } finally {
                pendingRemoval.remove(sid);
            }
        }, IDLE_REMOVE_MINUTES, TimeUnit.MINUTES);
        ScheduledFuture<?> prev = pendingRemoval.put(sid, future);
        if (prev != null) {
            prev.cancel(false);
        }
    }

    private void cancelPendingRemoval(String sid) {
        ScheduledFuture<?> f = pendingRemoval.remove(sid);
        if (f != null) {
            f.cancel(false);
        }
    }

    /** JVM 优雅退出时停掉所有会话（否则 remsh 子进程会变孤儿，残挂在目标节点上） */
    @jakarta.annotation.PreDestroy
    public synchronized void shutdownAll() {
        cleaner.shutdownNow();
        sessions.values().forEach(NodeSession::shutdown);
        sessions.clear();
    }
}
