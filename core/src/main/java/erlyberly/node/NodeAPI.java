/**
 * erlyberly, erlang trace debugger
 * Copyright (C) 2016 Andy Till
 * <p>
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * <p>
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 * <p>
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package erlyberly.node;

import static erlyberly.node.OtpUtil.OK_ATOM;
import static erlyberly.node.OtpUtil.atom;
import static erlyberly.node.OtpUtil.isTupleTagged;
import static erlyberly.node.OtpUtil.list;
import static erlyberly.node.OtpUtil.tuple;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.ericsson.otp.erlang.OtpAuthException;
import com.ericsson.otp.erlang.OtpConn;
import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangBinary;
import com.ericsson.otp.erlang.OtpErlangDecodeException;
import com.ericsson.otp.erlang.OtpErlangException;
import com.ericsson.otp.erlang.OtpErlangExit;
import com.ericsson.otp.erlang.OtpErlangFun;
import com.ericsson.otp.erlang.OtpErlangInt;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangPid;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import com.ericsson.otp.erlang.OtpMbox;
import com.ericsson.otp.erlang.OtpPeer;
import com.ericsson.otp.erlang.OtpSelfNode;

import erlyberly.ModFunc;
import erlyberly.PrefBind;
import erlyberly.ProcInfo;
import erlyberly.SeqTraceLog;
import erlyberly.TraceLog;

public class NodeAPI {

    private static final Logger LOG = Logger.getLogger(NodeAPI.class.getName());

    private static final OtpErlangAtom ERLYBERLY_TRACE_OVERLOAD_ATOM = atom("erlyberly_trace_overload");

    private static final String ERLYBERLY = "erlyberly";

    private static final OtpErlangAtom ERLYBERLY_TRACE_LOG = atom("erlyberly_trace_log");

    private static final OtpErlangAtom ERLYBERLY_XREF_STARTED_ATOM = atom("erlyberly_xref_started");

    private static final OtpErlangAtom ERLYBERLY_ERROR_REPORT_ATOM = atom("erlyberly_error_report");

    private static final OtpErlangAtom ERLYBERLY_MODULE_RELOADED_ATOM = atom("erlyberly_module_loaded");

    private static final OtpErlangAtom ERLYBERLY_ATOM = new OtpErlangAtom(ERLYBERLY);

    private static final OtpErlangAtom BET_SERVICES_MSG_ATOM = new OtpErlangAtom("add_locator");

    private static final OtpErlangAtom REX_ATOM = atom("rex");
    /** RPC 失败标记：{badrpc, Reason} */
    private static final OtpErlangAtom BADRPC_ATOM = new OtpErlangAtom("badrpc");

    public static final OtpErlangAtom OK_ATOM = atom("ok");

    public interface RpcCallback<T> {
        void callback(T result);
    }

    private static final OtpErlangAtom MODULE_ATOM = new OtpErlangAtom("module");

    private static final OtpErlangAtom ERROR_ATOM = new OtpErlangAtom("error");

    private static final OtpErlangAtom ERROR_ALREADY_STARTED_ATOM = new OtpErlangAtom("already_started");

    private static final String ERLYBERLY_BEAM_PATH = "/erlyberly/beam/erlyberly.beam";

    private static final int BEAM_SIZE_LIMIT = 1024 * 50;

    private static final AtomicLong CHECK_ALIVE_THREAD_COUNTER = new AtomicLong();

    private static final AtomicLong NODE_INSTANCE_COUNTER = new AtomicLong();

    private final TraceManager traceManager;

    private final NodeEventDispatcher eventDispatcher = new NodeEventDispatcher("node-" + NODE_INSTANCE_COUNTER.incrementAndGet());

    private final CopyOnWriteArrayList<Consumer<NodeState>> stateListeners = new CopyOnWriteArrayList<>();

    private final List<OtpErlangObject> crashReports = new CopyOnWriteArrayList<>();

    private final Object stateLock = new Object();

    private volatile Consumer<OtpErlangObject> crashReportListener;

    private volatile boolean closed;

    // Connection resources, lifecycle flags and generation change under stateLock.
    private OtpConn connection;

    private OtpSelfNode self;

    private volatile String remoteNodeName;

    private String localNodeName;

    private String cookie;

    private volatile Thread checkAliveThread;

    private volatile AppProcs appProcs = new AppProcs(0, LocalDateTime.now());

    private OtpMbox mbox;

    private volatile boolean connected = false;

    private volatile boolean xrefStarted = false;

    private volatile boolean suspended = false;

    private volatile String summary = "erlyberly not connected";

    private volatile boolean manuallyDisconnected = false;

    /** Guarded by stateLock; identifies the connection that produced queued notifications. */
    private long connectionGeneration;

    private volatile RpcCallback<OtpErlangTuple> moduleLoadedCallback;

    /**
     * Called when a trace log is received.
     */
    private volatile RpcCallback<TraceLog> traceLogCallback;

    public NodeAPI() {
        traceManager = new TraceManager();
    }

    public NodeAPI connectionInfo(String localNodeName, String remoteNodeName, String cookie) {
        this.localNodeName = localNodeName;
        this.remoteNodeName = remoteNodeName;
        this.cookie = cookie;

        return this;
    }

    public List<OtpErlangObject> getCrashReports() {
        return List.copyOf(crashReports);
    }

    public void clearCrashReports() {
        crashReports.clear();
    }

    public void setCrashReportListener(Consumer<OtpErlangObject> listener) {
        crashReportListener = listener;
    }

    public AppProcs getAppProcs() {
        return appProcs;
    }

    public NodeState state() {
        synchronized (stateLock) {
            return new NodeState(
                    connected,
                    summary,
                    xrefStarted,
                    suspended,
                    manuallyDisconnected,
                    remoteNodeName,
                    appProcs
            );
        }
    }

    public void addStateListener(Consumer<NodeState> listener) {
        stateListeners.add(listener);
    }

    public void removeStateListener(Consumer<NodeState> listener) {
        stateListeners.remove(listener);
    }

    private void publishState() {
        NodeState snapshot = state();
        for (Consumer<NodeState> listener : stateListeners) {
            eventDispatcher.dispatch(() -> {
                try {
                    listener.accept(snapshot);
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "node state listener failed", e);
                }
            });
        }
    }

    /** 当前连接代数：每次建立/重连连接都会自增，用于外部检测自动重连。 */
    public long connectionGeneration() {
        synchronized (stateLock) {
            return connectionGeneration;
        }
    }

    void xrefStartedNotification(long generation) {
        eventDispatcher.dispatch(() -> {
            synchronized (stateLock) {
                if (closed || generation != connectionGeneration) {
                    return;
                }
                xrefStarted = true;
            }
            publishState();
        });
    }

    void traceOverloadNotification(long generation) {
        eventDispatcher.dispatch(() -> {
            synchronized (stateLock) {
                if (closed || generation != connectionGeneration) {
                    return;
                }
                suspended = true;
            }
            publishState();
        });
    }

    private void resetConnectionState(String disconnectedSummary) {
        synchronized (stateLock) {
            resetConnectionStateLocked(disconnectedSummary);
        }
    }

    private void resetConnectionStateLocked(String disconnectedSummary) {
        connectionGeneration++;
        traceManager.reset();
        connected = false;
        suspended = false;
        xrefStarted = false;
        summary = disconnectedSummary;
        appProcs = new AppProcs(0, LocalDateTime.now());
    }

    private record Resources(OtpConn connection, OtpSelfNode self, OtpMbox mbox) {
    }

    private Resources detachConnectionLocked() {
        Resources resources = new Resources(connection, self, mbox);
        connection = null;
        self = null;
        mbox = null;
        return resources;
    }

    private void stopCheckAlive(Thread thread) {
        if (thread == null) {
            return;
        }
        thread.interrupt();
        if (thread != Thread.currentThread()) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeResources(Resources resources) {
        if (resources == null) {
            return;
        }
        try {
            if (resources.mbox() != null) {
                resources.mbox().close();
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "failed to close mailbox", e);
        }
        try {
            if (resources.connection() != null) {
                resources.connection().close();
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "failed to close connection", e);
        }
        try {
            if (resources.self() != null) {
                resources.self().close();
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "failed to close self node", e);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("NodeAPI is closed");
        }
    }

    public synchronized void manualConnect() throws IOException, OtpErlangException, OtpAuthException {
        synchronized (stateLock) {
            ensureOpen();
            manuallyDisconnected = false;
        }
        connect();
    }

    public synchronized void connect() throws IOException, OtpErlangException, OtpAuthException {
        Resources previous;
        Thread previousCheckAlive;
        synchronized (stateLock) {
            ensureOpen();
            if (Thread.currentThread() instanceof CheckAliveThread && checkAliveThread != Thread.currentThread()) {
                return;
            }
            previous = detachConnectionLocked();
            previousCheckAlive = checkAliveThread;
            checkAliveThread = null;
            resetConnectionStateLocked(ERLYBERLY + " not connected");
        }
        if (previousCheckAlive != null && previousCheckAlive != Thread.currentThread()) {
            previousCheckAlive.interrupt();
        }
        closeResources(previous);

        OtpSelfNode createdSelf = null;
        OtpConn createdConnection = null;
        OtpMbox createdMbox = null;
        boolean success = false;
        try {
            String localIp = getLocalIPv4Address();
            if (localIp != null) {
                createdSelf = new OtpSelfNode(localNodeName + System.currentTimeMillis() + "@" + localIp);
            } else {
                createdSelf = new OtpSelfNode(localNodeName + System.currentTimeMillis());
            }
            synchronized (stateLock) {
                ensureOpen();
                self = createdSelf;
            }
            if (cookie != null && !cookie.isEmpty()) {
                createdSelf.setCookie(cookie);
            }

            String targetNodeName = remoteNodeName;
            if (!targetNodeName.contains("@")) {
                String[] split = createdSelf.toString().split("\\@");
                targetNodeName += "@" + split[1];
                synchronized (stateLock) {
                    ensureOpen();
                    remoteNodeName = targetNodeName;
                }
            }

            createdConnection = createdSelf.connect(new OtpPeer(targetNodeName));
            synchronized (stateLock) {
                ensureOpen();
                if (self != createdSelf) {
                    throw new IllegalStateException("connection changed while connecting");
                }
                connection = createdConnection;
            }

            createdMbox = createdSelf.createMbox();
            synchronized (stateLock) {
                ensureOpen();
                if (connection != createdConnection) {
                    throw new IllegalStateException("connection changed while connecting");
                }
                mbox = createdMbox;
            }

            loadRemoteErlyberly();

            try {
                OtpErlangObject tp = rpc("erlang", "whereis", list(atom("erlyberly_tcollector")));
                if (tp instanceof OtpErlangPid) {
                    rpc("erlang", "exit", list(tp, atom("kill")));
                }
            } catch (Exception ignored) {
            }

            addErrorLoggerHandler();
            ensureDbgStarted();
            loadModulesOnPath(PrefBind.getOrDefault("loadModulesRegex", "").toString());

            synchronized (stateLock) {
                ensureOpen();
                if (self != createdSelf || connection != createdConnection || mbox != createdMbox
                        || manuallyDisconnected) {
                    throw new IllegalStateException("connection changed while connecting");
                }
                connected = true;
                summary = createdSelf.node() + " connected to " + targetNodeName;
                CheckAliveThread checkAlive = Thread.currentThread() instanceof CheckAliveThread
                        ? (CheckAliveThread) Thread.currentThread() : new CheckAliveThread();
                checkAliveThread = checkAlive;
                if (!checkAlive.isAlive()) {
                    checkAlive.start();
                }
                success = true;
            }
        } finally {
            if (!success) {
                synchronized (stateLock) {
                    if (self == createdSelf) {
                        self = null;
                    }
                    if (connection == createdConnection) {
                        connection = null;
                    }
                    if (mbox == createdMbox) {
                        mbox = null;
                    }
                    if (!closed) {
                        resetConnectionStateLocked(ERLYBERLY + " not connected");
                    }
                    if (Thread.currentThread() instanceof CheckAliveThread && !closed && !manuallyDisconnected) {
                        checkAliveThread = Thread.currentThread();
                    } else {
                        Thread failedCheckAlive = checkAliveThread;
                        checkAliveThread = null;
                        if (failedCheckAlive != null && failedCheckAlive != Thread.currentThread()) {
                            failedCheckAlive.interrupt();
                        }
                    }
                }
                closeResources(new Resources(createdConnection, createdSelf, createdMbox));
                publishState();
            }
        }
    }

    public void manuallyDisconnect() throws IOException, OtpErlangException {
        manuallyDisconnect(true);
    }

    /**
     * 手动断开。unloadRemoteHelper 为 false 时不卸载目标节点上的 erlyberly helper 模块——
     * 该模块在目标节点是全局共享的，只要还有其他客户端（如本应用的另一个会话）连接着
     * 同一目标节点，就不能随本会话断开而卸载，否则对方的 RPC 会因 undef 而失败。
     */
    public void manuallyDisconnect(boolean unloadRemoteHelper) throws IOException, OtpErlangException {
        Thread checkAlive;
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            manuallyDisconnected = true;
            checkAlive = checkAliveThread;
            checkAliveThread = null;
        }
        stopCheckAlive(checkAlive);
        try {
            stopAllTraces();
            removeErrorLoggerHandler();
            if (unloadRemoteHelper) {
                unloadRemoteErlyberly();
            }
        } finally {
            disconnect();
        }
    }

    public void disconnect() {
        Resources resources;
        Thread checkAlive;
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            manuallyDisconnected = true;
            resources = detachConnectionLocked();
            checkAlive = checkAliveThread;
            checkAliveThread = null;
            resetConnectionStateLocked(ERLYBERLY + " not connected");
        }
        stopCheckAlive(checkAlive);
        closeResources(resources);
        publishState();
    }

    private synchronized void ensureDbgStarted() throws IOException, OtpErlangException {
        sendRPC(
                ERLYBERLY, "ensure_dbg_started",
                list(tuple(atom(self.node()), mbox.self()), PrefBind.getMaxTraceQueueLengthConfig())
        );
        // the return should be {ok, TracerPid} or {error, already_started}
        // we don't need to store the pid because it is registered
        OtpErlangObject returnedObject = receiveRPC();
        if (OtpUtil.isTupleTagged(OK_ATOM, returnedObject) || isBareOk(returnedObject)) {
            // dbg 启动成功，正常返回（erlyberly.erl 定制版在 tcollector 已注册时返回裸 ok 原子）
            return;
        } else if (isTupleTagged(ERROR_ATOM, returnedObject)) {
            // dbg 已经启动，这也是可以接受的
            OtpErlangTuple errorTuple = (OtpErlangTuple) returnedObject;
            if (errorTuple.arity() >= 2 && ERROR_ALREADY_STARTED_ATOM.equals(errorTuple.elementAt(1))) {
                // already_started 是预期情况，忽略
                return;
            }
        }
        // 目标节点缺少 runtime_tools（dbg:start 为 undef）时，尝试自动救援后重试一次
        if (String.valueOf(returnedObject).contains("undef")) {
            rescueRuntimeTools();
            sendRPC(
                    ERLYBERLY, "ensure_dbg_started",
                    list(tuple(atom(self.node()), mbox.self()), PrefBind.getMaxTraceQueueLengthConfig())
            );
            OtpErlangObject retried = receiveRPC();
            if (OtpUtil.isTupleTagged(OK_ATOM, retried) || isBareOk(retried)) {
                return;
            } else if (isTupleTagged(ERROR_ATOM, retried)) {
                OtpErlangTuple errorTuple = (OtpErlangTuple) retried;
                if (errorTuple.arity() >= 2 && ERROR_ALREADY_STARTED_ATOM.equals(errorTuple.elementAt(1))) {
                    return;
                }
            }
            throw new RuntimeException("Failed to ensure dbg started (after runtime_tools rescue): " + retried);
        }
        // 其他错误情况才抛出异常
        throw new RuntimeException("Failed to ensure dbg started: " + returnedObject);
    }

    /**
     * 目标节点 code path 中没有 dbg/runtime_tools 时的自动救援：
     * 1. 优先把目标节点自己 OTP 根目录下的 runtime_tools ebin 目录加回 code path；
     * 2. 目标机器盘上也没有时，从本机 Erlang 安装读取 dbg.beam 用 code:load_binary 注入。
     */
    private void rescueRuntimeTools() throws IOException, OtpErlangException {
        // 目标节点上 dbg 是否真的缺失（code:which 缺失时返回 undefined 或 non_existing）
        sendRPC("code", "which", list(atom("dbg")));
        OtpErlangObject which = receiveRPC();
        boolean missing = which instanceof OtpErlangAtom a
                && ("undefined".equals(a.atomValue()) || "non_existing".equals(a.atomValue()));
        if (!missing) {
            // dbg 模块在目标节点存在，undef 来自别处，不做处理
            return;
        }

        // 1) 目标节点自己的 OTP 根目录里找 runtime_tools
        sendRPC("code", "root_dir", list());
        OtpErlangObject rootObj = receiveRPC();
        System.out.println("rescue: target OTP root_dir = " + rootObj);
        if (rootObj instanceof OtpErlangString rootDir) {
            String pattern = rootDir.stringValue() + "/lib/runtime_tools-*/ebin";
            sendRPC("filelib", "wildcard", list(new OtpErlangString(pattern)));
            OtpErlangObject dirsObj = receiveRPC();
            System.out.println("rescue: wildcard dirs = " + dirsObj);
            if (dirsObj instanceof OtpErlangList dirs) {
                for (OtpErlangObject dir : dirs.elements()) {
                    sendRPC("code", "add_patha", list(dir));
                    receiveRPC();
                }
            }
            sendRPC("code", "which", list(atom("dbg")));
            OtpErlangObject recheck = receiveRPC();
            System.out.println("rescue: recheck code:which(dbg) = " + recheck);
            if (!(recheck instanceof OtpErlangAtom ra
                    && ("undefined".equals(ra.atomValue()) || "non_existing".equals(ra.atomValue())))) {
                System.out.println("rescued runtime_tools from target OTP root: " + recheck);
                return;
            }
        }

        // 2) 从本机 Erlang 安装里找 dbg.beam 注入
        byte[] dbgBeam = findLocalDbgBeam();
        if (dbgBeam != null) {
            sendRPC("code", "load_binary",
                    list(atom("dbg"), new OtpErlangString(""), new OtpErlangBinary(dbgBeam)));
            receiveRPC();
            sendRPC("code", "which", list(atom("dbg")));
            OtpErlangObject recheck2 = receiveRPC();
            System.out.println("injected dbg.beam from local installation, code:which -> " + recheck2);
        } else {
            System.err.println("runtime_tools rescue failed: dbg.beam not found on target or local machine");
        }
    }

    /** 在本机常见 Erlang 安装位置搜索 dbg.beam */
    private static byte[] findLocalDbgBeam() {
        String home = System.getProperty("user.home");
        String[][] candidates = {
                // {glob 模式（绝对路径）, 搜索起始目录}
                {home + "/.vfox/cache/erlang/**/runtime_tools-*/ebin/dbg.beam", home + "/.vfox/cache/erlang"},
                {"/usr/local/lib/erlang/**/runtime_tools-*/ebin/dbg.beam", "/usr/local/lib/erlang"},
                {"/opt/homebrew/lib/erlang/**/runtime_tools-*/ebin/dbg.beam", "/opt/homebrew/lib/erlang"},
                {"/opt/local/lib/erlang/**/runtime_tools-*/ebin/dbg.beam", "/opt/local/lib/erlang"},
                {"/usr/lib/erlang/**/runtime_tools-*/ebin/dbg.beam", "/usr/lib/erlang"}
        };
        for (String[] c : candidates) {
            String glob = c[0];
            java.nio.file.Path base = java.nio.file.Paths.get(c[1]);
            if (!java.nio.file.Files.exists(base)) {
                continue;
            }
            try {
                java.nio.file.PathMatcher matcher =
                        java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + glob);
                try (java.util.stream.Stream<java.nio.file.Path> stream = java.nio.file.Files.walk(base, 12)) {
                    java.nio.file.Path found = stream
                            .filter(Files::isRegularFile)
                            .filter(matcher::matches)
                            .findFirst()
                            .orElse(null);
                    if (found != null) {
                        System.out.println("local dbg.beam found: " + found);
                        return java.nio.file.Files.readAllBytes(found);
                    }
                }
            } catch (Exception e) {
                System.out.println("search failed for " + glob + ": " + e);
            }
        }
        return null;
    }

    private void loadModulesOnPath(String regex) throws IOException, OtpErlangException {
        if (regex == null || "".equals(regex))
            return;
        sendRPC(
                ERLYBERLY, "load_modules_on_path",
                list(new OtpErlangString(regex))
        );
        // flush the return value
        receiveRPC();
    }

    private synchronized void addErrorLoggerHandler() throws IOException, OtpErlangException {
        OtpErlangList args = OtpUtil.list(mbox.self());
        sendRPC(
                "error_logger", "add_report_handler",
                OtpUtil.list(ERLYBERLY_ATOM, args)
        );

        // flush the return value
        receiveRPC();
    }

    private synchronized void removeErrorLoggerHandler() throws IOException, OtpErlangException {
        OtpErlangList args = OtpUtil.list(mbox.self());
        sendRPC(
                "error_logger", "delete_report_handler",
                OtpUtil.list(ERLYBERLY_ATOM, args)
        );

        // flush the return value
        receiveRPC();
    }

    class CheckAliveThread extends Thread {

        public CheckAliveThread() {
            setDaemon(true);
            setName("Erlyberly Check Alive " + CHECK_ALIVE_THREAD_COUNTER.incrementAndGet());
        }

        @Override
        public void run() {
            while (!Thread.currentThread().isInterrupted()) {
                synchronized (stateLock) {
                    if (closed || manuallyDisconnected || checkAliveThread != Thread.currentThread()) {
                        return;
                    }
                }
                if (!manuallyDisconnected) {
                    ensureAlive();
                }
                if (!mySleep(150)) {
                    return;
                }
            }
        }

        private boolean ensureAlive() {
            OtpConn currentConnection;
            OtpMbox currentMbox;
            long generation;
            synchronized (stateLock) {
                if (closed || manuallyDisconnected || checkAliveThread != Thread.currentThread()) {
                    return false;
                }
                currentConnection = connection;
                currentMbox = mbox;
                generation = connectionGeneration;
            }
            if (currentMbox == null) {
                return false;
            }
            try {
                receiveRPC(0, generation, currentMbox);
                synchronized (stateLock) {
                    if (closed || manuallyDisconnected || checkAliveThread != Thread.currentThread()
                            || generation != connectionGeneration) {
                        return false;
                    }
                    if (currentConnection != null && currentConnection.isAlive()) {
                        return true;
                    }
                }
            } catch (OtpErlangExit oee) {
                // an exit is what we're checking for so no need to log it
            } catch (OtpErlangException | IOException e1) {
                e1.printStackTrace();
            } catch (RuntimeException e) {
                if (closed || Thread.currentThread().isInterrupted()) {
                    return false;
                }
                throw e;
            }

            synchronized (stateLock) {
                if (closed || manuallyDisconnected || checkAliveThread != Thread.currentThread()) {
                    return false;
                }
                resetConnectionStateLocked("erlyberly, connection lost.  reconnecting...");
            }
            publishState();

            while (!Thread.currentThread().isInterrupted()) {
                synchronized (stateLock) {
                    if (closed || manuallyDisconnected || checkAliveThread != Thread.currentThread()) {
                        return false;
                    }
                }
                try {
                    connect();
                    return true;
                } catch (Exception e) {
                    if (closed || !mySleep(50)) {
                        return false;
                    }
                }
            }
            return false;
        }
    }

    private void loadRemoteErlyberly() throws IOException, OtpErlangException {

        OtpErlangBinary otpErlangBinary = new OtpErlangBinary(loadBeamFile());

        // 第二个参数是文件名，仅用于错误报告，传递空字符串避免文件验证问题
        sendRPC("code", "load_binary",
                list(
                        atom(ERLYBERLY),
                        new OtpErlangString(""),
                        otpErlangBinary));

        OtpErlangObject result = receiveRPC();

        if (result instanceof OtpErlangTuple) {
            OtpErlangObject e0 = ((OtpErlangTuple) result).elementAt(0);

            if (!MODULE_ATOM.equals(e0)) {
                throw new RuntimeException("error loading the erlyberly module, result was " + result);
            }
        } else {
            throw new RuntimeException("error loading the erlyberly module, result was " + result);
        }
    }

    private void unloadRemoteErlyberly() throws IOException, OtpErlangException {
        sendRPC("code", "purge", list(atom(ERLYBERLY)));
        receiveRPC();
        sendRPC("code", "delete", list(atom(ERLYBERLY)));
        receiveRPC();
        sendRPC("code", "soft_purge", list(atom(ERLYBERLY)));
        receiveRPC();
    }

    private OtpErlangObject receiveRPC() throws IOException, OtpErlangException {
        int timeout = 5000;
        return receiveRPC(timeout);
    }

    private OtpErlangObject receiveRPC(int timeout) throws OtpErlangExit,
            OtpErlangDecodeException, IOException, OtpErlangException {
        long generation;
        OtpMbox currentMbox;
        synchronized (stateLock) {
            if (closed || mbox == null) {
                return null;
            }
            generation = connectionGeneration;
            currentMbox = mbox;
        }
        return receiveRPC(timeout, generation, currentMbox);
    }

    private boolean isCurrentGeneration(long generation) {
        synchronized (stateLock) {
            return !closed && generation == connectionGeneration;
        }
    }

    private OtpErlangObject receiveRPC(int timeout, long generation, OtpMbox currentMbox) throws OtpErlangExit,
            OtpErlangDecodeException, IOException, OtpErlangException {
        OtpErlangTuple receive = OtpUtil.receiveRPC(currentMbox, timeout);

        if (receive == null || !isCurrentGeneration(generation)) {
            return null;
        } else if (isTupleTagged(ERLYBERLY_TRACE_LOG, receive)) {
            traceLogNotification(receive, generation);
            return receiveRPC(timeout, generation, currentMbox);
        } else if (isTupleTagged(ERLYBERLY_ERROR_REPORT_ATOM, receive)) {
            crashReportNotification(receive.elementAt(1), generation);
            return receiveRPC(timeout, generation, currentMbox);
        } else if (isTupleTagged(ERLYBERLY_MODULE_RELOADED_ATOM, receive)) {
            moduleLoadedNotification((OtpErlangTuple) receive.elementAt(2), generation);
            return receiveRPC(timeout, generation, currentMbox);
        } else if (isTupleTagged(ERLYBERLY_TRACE_OVERLOAD_ATOM, receive)) {
            traceOverloadNotification(generation);
        } else if (!isTupleTagged(REX_ATOM, receive)) {
            throw new RuntimeException("Expected tuple tagged with atom rex but got " + receive);
        }
        OtpErlangObject result = receive.elementAt(1);

        // hack to support certain projects, don't ask...
        if (isTupleTagged(BET_SERVICES_MSG_ATOM, result)) {
            result = receiveRPC(timeout, generation, currentMbox);
        } else if (isTupleTagged(ERLYBERLY_XREF_STARTED_ATOM, result)) {
            xrefStartedNotification(generation);
            return receiveRPC(timeout, generation, currentMbox);
        }

        return result;
    }

    private void crashReportNotification(OtpErlangObject report, long generation) {
        eventDispatcher.dispatch(() -> {
            synchronized (stateLock) {
                if (closed || generation != connectionGeneration) {
                    return;
                }
                crashReports.add(report);
                Consumer<OtpErlangObject> listener = crashReportListener;
                if (listener != null) {
                    listener.accept(report);
                }
            }
        });
    }

    private void moduleLoadedNotification(OtpErlangTuple module, long generation) {
        eventDispatcher.dispatch(() -> {
            synchronized (stateLock) {
                if (closed || generation != connectionGeneration) {
                    return;
                }
                RpcCallback<OtpErlangTuple> callback = moduleLoadedCallback;
                if (callback != null) {
                    callback.callback(module);
                }
            }
        });
    }

    private void traceLogNotification(OtpErlangTuple receive, long generation) {
        eventDispatcher.dispatch(() -> {
            synchronized (stateLock) {
                if (closed || generation != connectionGeneration) {
                    return;
                }
                OtpErlangTuple traceLog = (OtpErlangTuple) receive.elementAt(1);
                List<TraceLog> collatedTraces = traceManager.collateTraceSingle(traceLog);
                RpcCallback<TraceLog> callback = traceLogCallback;
                if (callback != null) {
                    for (TraceLog log : collatedTraces) {
                        callback.callback(log);
                    }
                }
            }
        });
    }

    private static byte[] loadBeamFile() throws IOException {
        InputStream resourceAsStream = OtpUtil.class.getResourceAsStream(ERLYBERLY_BEAM_PATH);

        byte[] b = new byte[BEAM_SIZE_LIMIT];
        int total = 0;
        int read = 0;

        do {
            total += read;
            read = resourceAsStream.read(b, total, BEAM_SIZE_LIMIT - total);
        } while (read != -1);

        if (total >= BEAM_SIZE_LIMIT) {
            throw new RuntimeException("erlyberly.beam file is too big");
        }

        return Arrays.copyOf(b, total);
    }

    public synchronized void retrieveProcessInfo(List<ProcInfo> processes) throws Exception {
        if (connection == null || !connected)
            return;

        long generation;
        synchronized (stateLock) {
            generation = connectionGeneration;
        }
        OtpErlangObject receiveRPC = null;

        try {
            sendRPC(ERLYBERLY, "process_info", new OtpErlangList());
            receiveRPC = receiveRPC();
            OtpErlangList received = (OtpErlangList) receiveRPC;

            for (OtpErlangObject recv : received) {
                if (recv instanceof OtpErlangList) {
                    OtpErlangList pinfo = (OtpErlangList) recv;
                    Map<Object, Object> propsToMap = OtpUtil.propsToMap(pinfo);
                    processes.add(ProcInfo.toProcessInfo(propsToMap));
                }
            }
            synchronized (stateLock) {
                if (closed || generation != connectionGeneration) {
                    return;
                }
                appProcs = new AppProcs(processes.size(), LocalDateTime.now());
            }
            publishState();
        } catch (ClassCastException e) {
            throw new RuntimeException("unexpected result: " + receiveRPC, e);
        }
    }

    private boolean mySleep(int millis) {
        try {
            Thread.sleep(millis);
            return !Thread.currentThread().isInterrupted();
        } catch (InterruptedException e1) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 获取所有可用模块的函数列表。
     * 默认只返回已加载的模块（速度更快）。
     * 如果需要加载所有模块，请使用 requestFunctionsAll()。
     */
    public synchronized OtpErlangList requestFunctions() throws Exception {
        // 默认只返回已加载的模块，避免长时间等待
        sendRPC(ERLYBERLY, "module_functions", list(atom("loaded")));
        return requireFunctionList(receiveRPC());
    }

    /**
     * 获取所有可用模块的函数列表（包括未加载的模块，会先扫描代码路径并加载）。
     * 由于需要扫描和加载所有模块，可能耗时较长（最多30秒）。
     */
    public synchronized OtpErlangList requestFunctionsAll() throws Exception {
        sendRPC(ERLYBERLY, "module_functions", list(atom("all")));
        return requireFunctionList(receiveRPC(30000));
    }

    /**
     * 仅获取已加载模块的函数列表（不扫描代码路径，速度更快但不全）。
     */
    public synchronized OtpErlangList requestFunctionsLoadedOnly() throws Exception {
        sendRPC(ERLYBERLY, "module_functions", list(atom("loaded")));
        return requireFunctionList(receiveRPC());
    }

    /**
     * 校验 module_functions 的 RPC 返回必须是函数列表。
     * 远端 erlyberly helper 模块未加载（如被其他会话断开时卸载）时，
     * RPC 会返回 {badrpc,{'EXIT',{undef,...}}} 元组——抛出可读异常而不是 ClassCastException。
     */
    private OtpErlangList requireFunctionList(OtpErlangObject obj) throws OtpErlangException {
        if (obj instanceof OtpErlangList l) {
            return l;
        }
        if (obj instanceof OtpErlangTuple t && t.arity() >= 2
                && (BADRPC_ATOM.equals(t.elementAt(0)) || ERROR_ATOM.equals(t.elementAt(0)))) {
            throw new OtpErlangException("远端 erlyberly helper 调用失败: " + obj);
        }
        throw new OtpErlangException("module_functions 返回了意外形状: " + obj);
    }

    public synchronized void startTrace(ModFunc mf, int maxQueueLen) throws Exception {
        assert mf.getFuncName() != null : "function name cannot be null";
        // if tracing is suspended, we can't apply a new trace because that will
        // leave us in a state where some traces are active and others are not
        if (isSuspended()) {
            throw new Exception("Tracing is suspended. Please resume tracing first.");
        }
        sendRPC(ERLYBERLY, "start_trace", toStartTraceFnArgs(mf, maxQueueLen));

        OtpErlangObject result = receiveRPC();
        if (!isTupleTagged(OK_ATOM, result)) {
            // 追踪设置失败，抛出异常通知用户
            String errorMsg = "Failed to start trace on " + mf.getModuleName() + ":" + mf.getFuncName() + "/" + mf.getArity() + ". Result: " + result;
            System.err.println(errorMsg);
            throw new Exception(errorMsg);
        }
    }

    public synchronized void stopTrace(ModFunc mf) throws Exception {
        assert mf.getFuncName() != null : "function name cannot be null";
        // if tracing is suspended, do not attempt to remove a trace, it should already
        // be removed
        if (isSuspended())
            return;
        sendRPC(ERLYBERLY, "stop_trace",
                list(
                        OtpUtil.atom(mf.getModuleName()),
                        OtpUtil.atom(mf.getFuncName()),
                        new OtpErlangInt(mf.getArity()),
                        new OtpErlangAtom(mf.isExported())
                ));
        receiveRPC();
    }

    public synchronized void stopAllTraces() throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "stop_traces", list());
        receiveRPC();
    }

    private OtpErlangList toStartTraceFnArgs(ModFunc mf, int maxQueueLen) {
        String node = self.node();
        OtpErlangPid self2 = mbox.self();
        return list(
                tuple(OtpUtil.atom(node), self2),
                atom(mf.getModuleName()),
                atom(mf.getFuncName()),
                mf.getArity(),
                maxQueueLen
        );
    }

    public boolean isXrefStarted() {
        return xrefStarted;
    }

    public String getSummary() {
        return summary;
    }

    private void sendRPC(String module, String function, OtpErlangList args) throws IOException {
        OtpConn currentConnection;
        OtpMbox currentMbox;
        synchronized (stateLock) {
            ensureOpen();
            currentConnection = connection;
            currentMbox = mbox;
            if (currentConnection == null || currentMbox == null) {
                throw new IllegalStateException("NodeAPI is not connected");
            }
        }
        OtpUtil.sendRPC(currentConnection, currentMbox, atom(module), atom(function), args);
    }

    public synchronized List<TraceLog> collectTraceLogs() throws Exception {
        long generation;
        synchronized (stateLock) {
            ensureOpen();
            generation = connectionGeneration;
        }
        sendRPC(ERLYBERLY, "collect_trace_logs", new OtpErlangList());
        OtpErlangObject prcResult = receiveRPC();
        if (!isTupleTagged(OK_ATOM, prcResult)) {
            if (prcResult != null) {
                System.out.println(prcResult);
            }
            return new ArrayList<TraceLog>();
        }
        OtpErlangList traceLogs = (OtpErlangList) ((OtpErlangTuple) prcResult).elementAt(1);
        synchronized (stateLock) {
            if (closed || generation != connectionGeneration) {
                return new ArrayList<TraceLog>();
            }
            return traceManager.collateTraces(traceLogs);
        }
    }

    public synchronized List<SeqTraceLog> collectSeqTraceLogs() throws Exception {
        sendRPC(ERLYBERLY, "collect_seq_trace_logs", new OtpErlangList());

        OtpErlangObject prcResult = receiveRPC();

        if (!isTupleTagged(OK_ATOM, prcResult)) {
            return new ArrayList<SeqTraceLog>();
        }

        ArrayList<SeqTraceLog> seqLogs = new ArrayList<SeqTraceLog>();

        try {
            OtpErlangList traceLogs = (OtpErlangList) ((OtpErlangTuple) prcResult)
                    .elementAt(1);
            for (OtpErlangObject otpErlangObject : traceLogs) {
                seqLogs.add(SeqTraceLog.build(OtpUtil
                        .propsToMap((OtpErlangList) otpErlangObject)));
            }
        } catch (ClassCastException e) {
            System.out.println("did not understand result from collect_seq_trace_logs " + prcResult);
            e.printStackTrace();
        }
        return seqLogs;
    }

    public synchronized void seqTrace(ModFunc mf) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "seq_trace",
                list(
                        tuple(OtpUtil.atom(self.node()), mbox.self()),
                        atom(mf.getModuleName()),
                        atom(mf.getFuncName()),
                        mf.getArity(),
                        new OtpErlangAtom(mf.isExported())
                ));

        OtpErlangObject result = receiveRPC();

        System.out.println(result);
    }

    public synchronized OtpErlangObject getProcessState(String pidString) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_process_state", list(pidString));

        OtpErlangObject result = receiveRPC();

        if (isTupleTagged(OK_ATOM, result)) {
            return ((OtpErlangTuple) result).elementAt(1);
        }
        return null;
    }

    /**
     * 获取进程字典
     */
    public synchronized OtpErlangObject getProcessDictionary(String pidString) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_process_dictionary", list(pidString));

        OtpErlangObject result = receiveRPC();

        if (isTupleTagged(OK_ATOM, result)) {
            return ((OtpErlangTuple) result).elementAt(1);
        }
        return null;
    }

    /**
     * 获取进程信箱信息（消息队列长度、状态等）
     */
    public synchronized OtpErlangObject getProcessMessages(String pidString) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_process_messages", list(pidString));

        OtpErlangObject result = receiveRPC();

        if (isTupleTagged(OK_ATOM, result)) {
            return ((OtpErlangTuple) result).elementAt(1);
        }
        return null;
    }

    /**
     * 给进程发送消息（call/cast/info）
     * @param pidString 进程PID字符串，如 "<0.1.0>"
     * @param msgType 消息类型："call"、"cast" 或 "info"
     * @param msgString 消息内容的Erlang术语字符串
     * @return 返回Erlang端的响应结果
     */
    public synchronized OtpErlangObject sendMessage(String pidString, String msgType, String msgString) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "send_message", list(pidString, atom(msgType), msgString));
        // call 类型需要更长超时，因为 gen_server:call 默认 5000ms
        OtpErlangObject result = receiveRPC("call".equals(msgType) ? 10000 : 5000);
        return result;
    }

    /**
     * 获取所有 ETS 表列表
     */
    public synchronized OtpErlangObject getEtsTables() throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_ets_tables", list());

        OtpErlangObject result = receiveRPC();

        if (isTupleTagged(OK_ATOM, result)) {
            return ((OtpErlangTuple) result).elementAt(1);
        }
        return null;
    }

    /**
     * 获取 ETS 表的详细信息
     */
    public synchronized OtpErlangObject getEtsTableInfo(String tableName) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_ets_table_info", list(atom(tableName)));

        OtpErlangObject result = receiveRPC();

        if (isTupleTagged(OK_ATOM, result)) {
            return ((OtpErlangTuple) result).elementAt(1);
        }
        return null;
    }

    public synchronized Map<Object, Object> erlangMemory() throws IOException, OtpErlangException {
        sendRPC("erlang", "memory", list());

        OtpErlangList result = (OtpErlangList) receiveRPC();

        return OtpUtil.propsToMap(result);
    }

    public boolean isConnected() {
        return connected;
    }

    /** 当前配置的目标节点名（连接前也有值），供 UI/接口展示 */
    public String getRemoteNodeName() {
        return remoteNodeName;
    }

    /** 判断结果是否为裸 ok 原子（定制版 erlyberly.erl 的 ensure_dbg_started 返回值） */
    private static boolean isBareOk(OtpErlangObject o) {
        return o instanceof OtpErlangAtom a && "ok".equals(a.atomValue());
    }

    /** 按注册名向已连接的节点发送消息（与 rex 路径一致，可靠） */
    public void sendToRegistered(String destRegName, OtpErlangObject msg) throws IOException {
        OtpConn currentConnection;
        OtpMbox currentMbox;
        synchronized (stateLock) {
            ensureOpen();
            currentConnection = connection;
            currentMbox = mbox;
            if (currentConnection == null || currentMbox == null) {
                throw new IllegalStateException("NodeAPI is not connected");
            }
        }
        currentConnection.send(currentMbox.self(), destRegName, msg);
    }

    /** 按注册名发送（重载：接受任意消息对象） */
    public void sendToRegistered(String destRegName, OtpErlangObject[] msgParts) throws IOException {
        sendToRegistered(destRegName, new OtpErlangTuple(msgParts));
    }

    /** 通用 RPC：供会话层扩展使用（如控制台的 erl_scan/erl_parse/erl_eval 求值链） */
    public OtpErlangObject rpc(String module, String function, OtpErlangList args)
            throws IOException, OtpErlangException {
        sendRPC(module, function, args);
        return receiveRPC();
    }

    /** 创建控制台专用邮箱（作为远程 shell 的 group leader） */
    public OtpMbox createShellMbox() {
        synchronized (stateLock) {
            ensureOpen();
            if (self == null) {
                throw new IllegalStateException("NodeAPI is not connected");
            }
            return self.createMbox();
        }
    }

    /** 连接时设置的 cookie（供 pty 控制台启动 erl -remsh 使用） */
    public String getCookie() {
        return cookie;
    }

    public boolean manuallyDisconnected() {
        return manuallyDisconnected;
    }

    public synchronized OtpErlangObject callGraph(OtpErlangList skippedModuleAtoms, OtpErlangAtom module, OtpErlangAtom function, OtpErlangLong arity) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "xref_analysis", list(skippedModuleAtoms, module, function, arity));

        OtpErlangObject result = receiveRPC();

        return result;
    }

    /**
     * Start xref but
     */
    public synchronized void asyncEnsureXRefStarted() throws IOException {
        sendRPC(ERLYBERLY, "ensure_xref_started", list());
    }

    public synchronized String moduleFunctionSourceCode(String module, String function, Integer arity) throws IOException, OtpErlangException {
        OtpErlangInt otpArity = new OtpErlangInt(arity);
        sendRPC(ERLYBERLY, "get_source_code", list(tuple(atom(module), atom(function), otpArity)));
        OtpErlangObject result = receiveRPC();
        return returnCode(result, "Failed to get source code for " + module + ":" + function + "/" + arity.toString() + ".");
    }

    public synchronized String moduleFunctionSourceCode(String module) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_source_code", list(atom(module)));
        OtpErlangObject result = receiveRPC();
        return returnCode(result, "Failed to get source code for " + module + ".");
    }

    public synchronized String moduleFunctionAbstCode(String module) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "get_abstract_code", list(atom(module)));
        OtpErlangObject result = receiveRPC();
        return returnCode(result, "Failed to get abstract code for " + module + ".");
    }

    public synchronized String moduleFunctionAbstCode(String module, String function, Integer arity) throws IOException, OtpErlangException {
        OtpErlangInt otpArity = new OtpErlangInt(arity);
        sendRPC(ERLYBERLY, "get_abstract_code", list(tuple(atom(module), atom(function), otpArity)));
        OtpErlangObject result = receiveRPC();
        return returnCode(result, "Failed to get abstract code for " + module + ".");
    }

    public String returnCode(OtpErlangObject result, String errorResponse) {
        if (isTupleTagged(OK_ATOM, result)) {
            OtpErlangBinary bin = (OtpErlangBinary) ((OtpErlangTuple) result).elementAt(1);
            String ss = new String(bin.binaryValue());
            return ss;
        } else {
            OtpErlangBinary bin = (OtpErlangBinary) ((OtpErlangTuple) result).elementAt(1);
            String err = new String(bin.binaryValue());
            System.out.println(err);
            return errorResponse;
        }
    }

    public synchronized OtpErlangList dictToPropslist(OtpErlangObject dict) throws IOException, OtpErlangException {
        sendRPC("dict", "to_list", list(dict));
        return (OtpErlangList) receiveRPC(5000);
    }

    /**
     * Set the callback that is invoked when erlyberly receives a message that a
     * module has been loaded, or reloaded by the VM. The callback argument is in
     * the format {module(), ExportedFuncs, UnexportedFuncs}. A function is the
     * format {atom(), integer()}.
     */
    public void setModuleLoadedCallback(RpcCallback<OtpErlangTuple> aModuleLoadedCallback) {
        moduleLoadedCallback = aModuleLoadedCallback;
    }

    public synchronized String decompileFun(OtpErlangFun fun) throws IOException, OtpErlangException {
        sendRPC(ERLYBERLY, "saleyn_fun_src", list(fun));
        OtpErlangObject received = receiveRPC(5000);
        if (received instanceof OtpErlangString) {
            OtpErlangString otpString = (OtpErlangString) received;
            return otpString.stringValue();
        } else {
            throw new OtpErlangException(Objects.toString(received));
        }
    }

    public RpcCallback<TraceLog> getTraceLogCallback() {
        return traceLogCallback;
    }

    public void setTraceLogCallback(RpcCallback<TraceLog> traceLogCallback) {
        this.traceLogCallback = traceLogCallback;
    }

    /** 转发跟踪完成事件钩子到内部 TraceManager（实例级，支持多会话） */
    public void setTraceCompletionListener(TraceManager.TraceCompletionListener listener) {
        if (listener == null) {
            traceManager.setTraceCompletionListener(null);
            return;
        }
        traceManager.setTraceCompletionListener(log -> {
            long generation;
            synchronized (stateLock) {
                if (closed) {
                    return;
                }
                generation = connectionGeneration;
            }
            eventDispatcher.dispatch(() -> {
                synchronized (stateLock) {
                    if (!closed && generation == connectionGeneration) {
                        listener.completed(log);
                    }
                }
            });
        });
    }

    public void toggleSuspended() throws OtpErlangException, IOException {
        if (!suspended) {
            stopAllTraces();
        }
        synchronized (stateLock) {
            suspended = !suspended;
        }
        publishState();
    }

    public boolean isSuspended() {
        return suspended;
    }

    public void close() {
        Resources resources;
        Thread checkAlive;
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            closed = true;
            manuallyDisconnected = true;
            resources = detachConnectionLocked();
            checkAlive = checkAliveThread;
            checkAliveThread = null;
            resetConnectionStateLocked(ERLYBERLY + " not connected");
        }
        stopCheckAlive(checkAlive);
        closeResources(resources);
        eventDispatcher.close();
    }

    /**
     * 获取本机第一个非回环的 IPv4 地址
     *
     * @return 本机 IPv4 地址字符串，如果未找到则返回 null
     */
    public static String getLocalIPv4Address() {
        try {
            Enumeration<NetworkInterface> networkInterfaces = NetworkInterface.getNetworkInterfaces();
            while (networkInterfaces.hasMoreElements()) {
                NetworkInterface networkInterface = networkInterfaces.nextElement();

                // 跳过回环接口、未激活的接口和虚拟接口
                if (networkInterface.isLoopback() ||
                        !networkInterface.isUp() ||
                        networkInterface.isVirtual()) {
                    continue;
                }

                Enumeration<InetAddress> inetAddresses = networkInterface.getInetAddresses();
                while (inetAddresses.hasMoreElements()) {
                    InetAddress inetAddress = inetAddresses.nextElement();

                    // 只返回 IPv4 地址，且不是回环地址
                    if (!inetAddress.isLoopbackAddress() &&
                            inetAddress instanceof java.net.Inet4Address) {
                        return inetAddress.getHostAddress();
                    }
                }
            }
        } catch (SocketException e) {
            e.fillInStackTrace();
        }

        // 如果没找到合适的 IPv4 地址，尝试使用 InetAddress 获取
        try {
            InetAddress localHost = InetAddress.getLocalHost();
            if (!localHost.isLoopbackAddress() && localHost instanceof java.net.Inet4Address) {
                return localHost.getHostAddress();
            }
        } catch (Exception e) {
            e.fillInStackTrace();
        }

        return null;
    }

    /**
     * 获取本机所有 IPv4 地址
     *
     * @return IPv4 地址列表
     */
    public static List<String> getAllIPv4Addresses() {
        List<String> ipv4Addresses = new ArrayList<>();

        try {
            Enumeration<NetworkInterface> networkInterfaces = NetworkInterface.getNetworkInterfaces();
            while (networkInterfaces.hasMoreElements()) {
                NetworkInterface networkInterface = networkInterfaces.nextElement();

                // 跳过回环接口、未激活的接口
                if (networkInterface.isLoopback() || !networkInterface.isUp()) {
                    continue;
                }

                Enumeration<InetAddress> inetAddresses = networkInterface.getInetAddresses();
                while (inetAddresses.hasMoreElements()) {
                    InetAddress inetAddress = inetAddresses.nextElement();

                    // 只添加 IPv4 地址，且不是回环地址
                    if (!inetAddress.isLoopbackAddress() &&
                            inetAddress instanceof java.net.Inet4Address) {
                        ipv4Addresses.add(inetAddress.getHostAddress());
                    }
                }
            }
        } catch (SocketException e) {
            e.fillInStackTrace();
        }

        return ipv4Addresses;
    }
}
