package erlyberly.node;

import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpMbox;
import com.ericsson.otp.erlang.OtpSelfNode;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import erlyberly.TraceLog;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NodeApiGenerationTest {

    @Test
    public void queuedOldCrashModuleAndTraceAreDroppedAfterDisconnect() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        LinkedBlockingQueue<OtpErlangObject> crashes = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<OtpErlangTuple> modules = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<TraceLog> traces = new LinkedBlockingQueue<>();
        nodeAPI.setCrashReportListener(crashes::add);
        nodeAPI.setModuleLoadedCallback(modules::add);
        nodeAPI.setTraceLogCallback(traces::add);
        Gate gate = blockDispatcher(nodeAPI);

        try {
            invokeTraceNotification(nodeAPI, trace("call", "old", 100));
            invokeCrashNotification(nodeAPI, new OtpErlangAtom("old_crash"));
            invokeModuleNotification(nodeAPI, moduleTuple("old_module"));
            nodeAPI.disconnect();
            gate.open();

            assertNull("stale crash was delivered", crashes.poll(2, TimeUnit.SECONDS));
            assertNull("stale module event was delivered", modules.poll(2, TimeUnit.SECONDS));
            assertNull("stale trace was delivered", traces.poll(2, TimeUnit.SECONDS));
            assertTrue("stale crash entered the snapshot", nodeAPI.getCrashReports().isEmpty());
            assertTrue("stale call remained in the trace stack", unfinishedCalls(nodeAPI).isEmpty());
        } finally {
            gate.open();
            nodeAPI.close();
        }
    }

    @Test
    public void reconnectWithSamePidDoesNotPairNewReturnWithOldCall() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        LinkedBlockingQueue<TraceLog> calls = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<TraceLog> completions = new LinkedBlockingQueue<>();
        nodeAPI.setTraceLogCallback(calls::add);
        nodeAPI.setTraceCompletionListener(completions::add);
        Gate gate = blockDispatcher(nodeAPI);

        try {
            invokeTraceNotification(nodeAPI, trace("call", "old", 100));
            nodeAPI.disconnect();
            gate.open();
            assertNull("old call crossed the connection boundary", calls.poll(2, TimeUnit.SECONDS));

            invokeTraceNotification(nodeAPI, trace("call", "new", 200));
            TraceLog newCall = calls.poll(2, TimeUnit.SECONDS);
            assertTrue("new call was not delivered", newCall != null);
            invokeTraceNotification(nodeAPI, trace("return_from", "new_result", 350));

            TraceLog completed = completions.poll(2, TimeUnit.SECONDS);
            assertTrue("new return did not complete the new call", completed != null);
            assertEquals("new_result", completed.getResult());
            assertEquals(150L, completed.getDuration());
            assertTrue(unfinishedCalls(nodeAPI).isEmpty());
        } finally {
            gate.open();
            nodeAPI.close();
        }
    }

    @Test
    public void queuedOldCompletionIsDroppedAfterDisconnect() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        LinkedBlockingQueue<TraceLog> completions = new LinkedBlockingQueue<>();
        nodeAPI.setTraceCompletionListener(completions::add);

        try {
            invokeTraceNotification(nodeAPI, trace("call", "old", 100));
            Gate gate = blockDispatcher(nodeAPI);
            try {
                invokeTraceNotification(nodeAPI, trace("return_from", "old_result", 250));
                nodeAPI.disconnect();
            } finally {
                gate.open();
            }

            assertNull("old completion crossed the connection boundary", completions.poll(2, TimeUnit.SECONDS));
            assertTrue(unfinishedCalls(nodeAPI).isEmpty());
        } finally {
            nodeAPI.close();
        }
    }

    @Test
    public void closedDispatcherDropsCrashModuleAndTraceWithoutThrowing() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        LinkedBlockingQueue<TraceLog> traces = new LinkedBlockingQueue<>();
        nodeAPI.setTraceLogCallback(traces::add);
        nodeAPI.close();

        invokeTraceNotification(nodeAPI, trace("call", "closed", 100));
        invokeCrashNotification(nodeAPI, new OtpErlangAtom("closed_crash"));
        invokeModuleNotification(nodeAPI, moduleTuple("closed_module"));

        assertNull(traces.poll(100, TimeUnit.MILLISECONDS));
        assertTrue(nodeAPI.getCrashReports().isEmpty());
        assertTrue(unfinishedCalls(nodeAPI).isEmpty());
    }

    private static OtpErlangTuple moduleTuple(String module) {
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom(module), new OtpErlangList(), new OtpErlangList()
        });
    }

    private static OtpErlangTuple trace(String type, String result, long timestamp) {
        Map<Object, Object> props = new java.util.HashMap<>();
        props.put(TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        props.put(TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        props.put(new OtpErlangAtom(type.equals("call") ? "timetamp_call_us" : "timetamp_return_us"),
                new OtpErlangLong(timestamp));
        if (type.equals("call")) {
            props.put(new OtpErlangAtom("fn"), new OtpErlangTuple(new OtpErlangObject[]{
                    new OtpErlangAtom("sample"), new OtpErlangAtom("run"),
                    new OtpErlangList(new OtpErlangObject[]{new OtpErlangLong(1)})
            }));
        } else {
            props.put(TraceLog.RESULT_ATOM, new OtpErlangAtom(result));
        }
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom(type), propsToList(props)
        });
    }

    private static OtpErlangList propsToList(Map<Object, Object> props) {
        java.util.ArrayList<OtpErlangObject> entries = new java.util.ArrayList<>();
        props.forEach((key, value) -> entries.add(new OtpErlangTuple(new OtpErlangObject[]{
                (OtpErlangObject) key, (OtpErlangObject) value
        })));
        return new OtpErlangList(entries.toArray(new OtpErlangObject[0]));
    }

    private static void invokeTraceNotification(NodeAPI nodeAPI, OtpErlangTuple trace) throws Exception {
        Method method = NodeAPI.class.getDeclaredMethod("traceLogNotification", OtpErlangTuple.class, long.class);
        method.setAccessible(true);
        method.invoke(nodeAPI, new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("erlyberly_trace_log"), trace
        }), nodeAPI.connectionGeneration());
    }

    private static void invokeCrashNotification(NodeAPI nodeAPI, OtpErlangObject report) throws Exception {
        receiveLocalNotification(nodeAPI, new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("erlyberly_error_report"), report
        }));
    }

    private static void invokeModuleNotification(NodeAPI nodeAPI, OtpErlangTuple module) throws Exception {
        receiveLocalNotification(nodeAPI, new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("erlyberly_module_loaded"), new OtpErlangAtom("collector"), module
        }));
    }

    private static void receiveLocalNotification(NodeAPI nodeAPI, OtpErlangTuple notification) throws Exception {
        OtpSelfNode local = new OtpSelfNode("round1_" + System.nanoTime());
        OtpMbox mbox = local.createMbox();
        try {
            setField(nodeAPI, "self", local);
            setField(nodeAPI, "mbox", mbox);
            mbox.registerName("round1_mailbox");
            mbox.send("round1_mailbox", notification);
            Method method = NodeAPI.class.getDeclaredMethod("receiveRPC", int.class);
            method.setAccessible(true);
            method.invoke(nodeAPI, 0);
        } finally {
            local.close();
        }
    }

    private static void setField(NodeAPI nodeAPI, String name, Object value) throws Exception {
        Field field = NodeAPI.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(nodeAPI, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> unfinishedCalls(NodeAPI nodeAPI) throws Exception {
        Field managerField = NodeAPI.class.getDeclaredField("traceManager");
        managerField.setAccessible(true);
        TraceManager manager = (TraceManager) managerField.get(nodeAPI);
        Field callsField = TraceManager.class.getDeclaredField("unfinishedCalls");
        callsField.setAccessible(true);
        return (Map<String, ?>) callsField.get(manager);
    }

    private static Gate blockDispatcher(NodeAPI nodeAPI) throws Exception {
        Field field = NodeAPI.class.getDeclaredField("eventDispatcher");
        field.setAccessible(true);
        NodeEventDispatcher dispatcher = (NodeEventDispatcher) field.get(nodeAPI);
        Gate gate = new Gate();
        dispatcher.dispatch(() -> {
            try {
                gate.awaitOpen();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        return gate;
    }

    private static final class Gate {
        private final CountDownLatch opened = new CountDownLatch(1);

        void awaitOpen() throws InterruptedException {
            opened.await();
        }

        void open() {
            opened.countDown();
        }
    }
}
