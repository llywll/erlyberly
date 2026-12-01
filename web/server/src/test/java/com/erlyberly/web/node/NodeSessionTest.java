package com.erlyberly.web.node;

import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import erlyberly.TraceLog;
import erlyberly.node.AppProcs;
import erlyberly.node.NodeAPI;
import erlyberly.node.NodeState;
import erlyberly.node.TraceManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class NodeSessionTest {

    private static final LocalDateTime UPDATE_TIME = LocalDateTime.of(2026, 11, 28, 12, 34, 56);

    @Test
    void mapsAllEightStatusKeysFromOneDistinctiveStateSnapshot() {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        NodeState state = new NodeState(
                true, "connected to alpha@host", true, true, true, "alpha@host",
                new AppProcs(37, UPDATE_TIME)
        );
        when(nodeAPI.state()).thenReturn(state);
        NodeSession session = new NodeSession("status", (type, data) -> { }, nodeAPI);

        Map<String, Object> status;
        try {
            status = session.status();
            assertEquals(Map.of(
                    "connected", true,
                    "summary", "connected to alpha@host",
                    "suspended", true,
                    "xrefStarted", true,
                    "manuallyDisconnected", true,
                    "remoteNode", "alpha@host",
                    "processCount", 37,
                    "procUpdateTime", "2026-11-28T12:34:56"
            ), status);
            assertEquals(8, status.size());
            verify(nodeAPI, times(1)).state();
        } finally {
            session.shutdown();
        }
        verify(nodeAPI).close();
    }

    @Test
    void mapsMissingAppProcsToZeroCountAndNullUpdateTime() {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        when(nodeAPI.state()).thenReturn(new NodeState(
                false, "offline", false, false, false, null, null
        ));
        NodeSession session = new NodeSession("offline", (type, data) -> { }, nodeAPI);

        try {
            Map<String, Object> status = session.status();
            assertEquals(Set.of(
                    "connected", "summary", "suspended", "xrefStarted", "manuallyDisconnected",
                    "remoteNode", "processCount", "procUpdateTime"
            ), status.keySet());
            assertEquals(false, status.get("connected"));
            assertEquals("offline", status.get("summary"));
            assertEquals(false, status.get("suspended"));
            assertEquals(false, status.get("xrefStarted"));
            assertEquals(false, status.get("manuallyDisconnected"));
            assertNull(status.get("remoteNode"));
            assertEquals(0, status.get("processCount"));
            assertNull(status.get("procUpdateTime"));
            verify(nodeAPI, times(1)).state();
        } finally {
            session.shutdown();
        }
    }

    @Test
    void stateListenerPublishesCurrentStatusSnapshot() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        NodeState state = new NodeState(
                true, "listener snapshot", false, false, false, "beta@host",
                new AppProcs(9, UPDATE_TIME)
        );
        when(nodeAPI.state()).thenReturn(state);
        List<PublishedEvent> events = new CopyOnWriteArrayList<>();
        NodeSession session = new NodeSession("state-listener",
                (type, data) -> events.add(new PublishedEvent(type, data)), nodeAPI);

        try {
            ArgumentCaptor<Consumer<NodeState>> listener = ArgumentCaptor.forClass(Consumer.class);
            verify(nodeAPI).addStateListener(listener.capture());

            listener.getValue().accept(state);

            PublishedEvent event = awaitEvent(events, "status");
            Map<String, Object> expected = Map.of(
                    "connected", true,
                    "summary", "listener snapshot",
                    "suspended", false,
                    "xrefStarted", false,
                    "manuallyDisconnected", false,
                    "remoteNode", "beta@host",
                    "processCount", 9,
                    "procUpdateTime", "2026-11-28T12:34:56"
            );
            assertEquals(List.of(event), events);
            verify(nodeAPI, times(1)).state();
        } finally {
            session.shutdown();
        }
    }

    @Test
    void crashListenerPublishesCrashReportPayload() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        List<PublishedEvent> events = new CopyOnWriteArrayList<>();
        NodeSession session = new NodeSession("crash-listener",
                (type, data) -> events.add(new PublishedEvent(type, data)), nodeAPI);

        try {
            ArgumentCaptor<Consumer<OtpErlangObject>> listener = ArgumentCaptor.forClass(Consumer.class);
            verify(nodeAPI).setCrashReportListener(listener.capture());

            listener.getValue().accept(crashReport());

            PublishedEvent event = awaitEvent(events, "crash_report");
            assertEquals("crash_report", event.type());
            Map<?, ?> dto = (Map<?, ?>) event.data();
            assertEquals(Set.of(
                    "pid", "registeredName", "errorClass", "errorReason", "dateTime", "props", "initialCall"
            ), dto.keySet());
            assertNull(dto.get("pid"));
            assertEquals("", dto.get("registeredName"));
            assertEquals("error", dto.get("errorClass"));
            assertEquals(Map.of("t", "atom", "v", "boom"), dto.get("errorReason"));
            assertNotNull(dto.get("dateTime"));
            assertNotNull(dto.get("props"));
            Map<?, ?> initialCall = (Map<?, ?>) dto.get("initialCall");
            assertEquals("list", initialCall.get("t"));
            assertEquals(List.of(), initialCall.get("c"));
        } finally {
            session.shutdown();
        }
    }

    @Test
    void traceCallbacksAreQueuedAndCompletionReplacesBufferedSnapshot() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        CountDownLatch firstFlush = new CountDownLatch(1);
        CountDownLatch completionFlush = new CountDownLatch(1);
        AtomicReference<Map<String, Object>> firstItem = new AtomicReference<>();
        AtomicReference<Map<String, Object>> completedItem = new AtomicReference<>();
        BiConsumer<String, Object> broadcaster = (type, data) -> {
            if (!"trace_logs".equals(type)) {
                return;
            }
            List<?> batch = (List<?>) data;
            assertEquals(1, batch.size());
            Map<String, Object> item = (Map<String, Object>) batch.get(0);
            if (Boolean.FALSE.equals(item.get("complete"))) {
                firstItem.set(item);
                firstFlush.countDown();
            } else {
                completedItem.set(item);
                completionFlush.countDown();
            }
        };
        NodeSession session = new NodeSession("trace-queue", broadcaster, nodeAPI);

        try {
            ArgumentCaptor<NodeAPI.RpcCallback<TraceLog>> traceCallback =
                    ArgumentCaptor.forClass(NodeAPI.RpcCallback.class);
            ArgumentCaptor<TraceManager.TraceCompletionListener> completionListener =
                    ArgumentCaptor.forClass(TraceManager.TraceCompletionListener.class);
            verify(nodeAPI).setTraceLogCallback(traceCallback.capture());
            verify(nodeAPI).setTraceCompletionListener(completionListener.capture());

            TraceLog log = traceLog();
            traceCallback.getValue().callback(log);
            assertTrue(firstFlush.await(5, TimeUnit.SECONDS), "initial trace was not flushed");
            Map<String, Object> initialDto = firstItem.get();
            assertEquals(log.getInstanceNum(), initialDto.get("instanceNum"));
            assertEquals(false, initialDto.get("complete"));
            assertEquals("", initialDto.get("result"));

            Map<Object, Object> result = new HashMap<>();
            result.put(new OtpErlangAtom("timetamp_return_us"), new OtpErlangLong(250));
            result.put(TraceLog.RESULT_ATOM, new OtpErlangAtom("ok"));
            log.complete(result);
            completionListener.getValue().completed(log);

            assertTrue(completionFlush.await(5, TimeUnit.SECONDS), "completed trace was not flushed");
            Map<String, Object> completedDto = completedItem.get();
            assertEquals(log.getInstanceNum(), completedDto.get("instanceNum"));
            assertEquals(true, completedDto.get("complete"));
            assertEquals(150L, completedDto.get("duration"));
            assertEquals("ok", completedDto.get("result"));
            assertEquals(Map.of("module", "sample", "function", "run", "arity", 1), completedDto.get("modFunc"));
            assertEquals(List.of(completedDto), session.traceBuffer());
        } finally {
            session.shutdown();
        }
    }

    @Test
    void clearCrashReportsDelegatesToNodeApi() {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        NodeSession session = new NodeSession("clear-crashes", (type, data) -> { }, nodeAPI);
        try {
            session.clearCrashReports();
            verify(nodeAPI).clearCrashReports();
        } finally {
            session.shutdown();
        }
    }

    @Test
    void toggleSuspendedDelegatesAndReturnsCurrentSuspensionState() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        when(nodeAPI.isSuspended()).thenReturn(true);
        NodeSession session = new NodeSession("suspend", (type, data) -> { }, nodeAPI);
        try {
            assertTrue(session.toggleSuspended());
            verify(nodeAPI).toggleSuspended();
            verify(nodeAPI).isSuspended();
        } finally {
            session.shutdown();
        }
    }

    private static OtpErlangList crashReport() {
        return new OtpErlangList(new OtpErlangObject[]{
                prop("registered_name", new OtpErlangList()),
                prop("error_info", new OtpErlangTuple(new OtpErlangObject[]{
                        new OtpErlangAtom("error"), new OtpErlangAtom("boom"), new OtpErlangList()
                })),
                prop("initial_call", new OtpErlangList())
        });
    }

    private static OtpErlangTuple prop(String name, OtpErlangObject value) {
        return new OtpErlangTuple(new OtpErlangObject[]{new OtpErlangAtom(name), value});
    }

    private static TraceLog traceLog() {
        Map<Object, Object> call = new HashMap<>();
        call.put(TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        call.put(TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        call.put(new OtpErlangAtom("timetamp_call_us"), new OtpErlangLong(100));
        call.put(new OtpErlangAtom("fn"), new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("sample"),
                new OtpErlangAtom("run"),
                new OtpErlangList(new OtpErlangObject[]{new OtpErlangLong(1)})
        }));
        return new TraceLog(call);
    }

    private static PublishedEvent awaitEvent(List<PublishedEvent> events, String type) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            for (PublishedEvent event : events) {
                if (type.equals(event.type())) {
                    return event;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("timed out waiting for " + type);
    }

    private record PublishedEvent(String type, Object data) {
    }
}
