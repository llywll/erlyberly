package com.erlyberly.web.node;

import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import erlyberly.node.NodeAPI;
import erlyberly.node.NodeState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class NodeSessionConcurrencyTest {

    @Test
    void moduleLoadedCallbackPublishesExistingEventNameAndDtoShape() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        List<PublishedEvent> events = new CopyOnWriteArrayList<>();
        NodeSession session = new NodeSession("module", (type, data) -> events.add(new PublishedEvent(type, data)), nodeAPI);

        try {
            ArgumentCaptor<NodeAPI.RpcCallback<OtpErlangTuple>> callback =
                    ArgumentCaptor.forClass(NodeAPI.RpcCallback.class);
            verify(nodeAPI).setModuleLoadedCallback(callback.capture());
            callback.getValue().callback(moduleTuple("sample"));

            PublishedEvent event = awaitEvent(events, "module_loaded");
            Map<?, ?> dto = (Map<?, ?>) event.data();
            assertEquals("sample", dto.get("module"));
            assertEquals(List.of(
                    Map.of("name", "run", "arity", 1, "exported", true)
            ), dto.get("funcs"));
        } finally {
            session.shutdown();
        }
    }

    @Test
    void shutdownStopsSchedulerShellAndNodeApiAndRejectsLaterConnect() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        when(nodeAPI.state()).thenReturn(new NodeState(false, "offline", false, false, false, null, null));
        NodeSession session = spy(new NodeSession("shutdown", (type, data) -> { }, nodeAPI));

        session.shutdown();

        verify(nodeAPI).manuallyDisconnect(org.mockito.ArgumentMatchers.anyBoolean());
        verify(nodeAPI).close();
        assertTrue(scheduler(session).isShutdown());
        assertTrue(outbound(session).isShutdown());
        assertThrows(Exception.class, session::shellStart);

        assertThrows(Exception.class, () -> session.connect("local", "remote", "cookie"));
        verify(nodeAPI, never()).connectionInfo("local", "remote", "cookie");
        verify(nodeAPI, never()).manualConnect();
    }

    @Test
    void blockedSessionDoesNotBlockAnotherSessionsOutboundSender() throws Exception {
        NodeAPI blockedAPI = mock(NodeAPI.class);
        NodeAPI otherAPI = mock(NodeAPI.class);
        when(blockedAPI.state()).thenReturn(new NodeState(false, "offline", false, false, false, null, null));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch otherSent = new CountDownLatch(1);
        NodeSession blocked = new NodeSession("blocked", (type, data) -> {
            entered.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }, blockedAPI);
        NodeSession other = new NodeSession("other", (type, data) -> {
            if ("module_loaded".equals(type)) {
                otherSent.countDown();
            }
        }, otherAPI);

        try {
            ArgumentCaptor<Consumer<NodeState>> blockedState = ArgumentCaptor.forClass(Consumer.class);
            ArgumentCaptor<NodeAPI.RpcCallback<OtpErlangTuple>> otherModule =
                    ArgumentCaptor.forClass(NodeAPI.RpcCallback.class);
            verify(blockedAPI).addStateListener(blockedState.capture());
            verify(otherAPI).setModuleLoadedCallback(otherModule.capture());
            blockedState.getValue().accept(blockedAPI.state());
            assertTrue(entered.await(2, TimeUnit.SECONDS));

            otherModule.getValue().callback(moduleTuple("independent"));

            assertTrue(otherSent.await(2, TimeUnit.SECONDS), "one session blocked another session's sender");
        } finally {
            release.countDown();
            blocked.shutdown();
            other.shutdown();
        }
    }

    @Test
    void shutdownSerializesWithInFlightConnectBeforeClosingNodeApi() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        when(nodeAPI.state()).thenReturn(new NodeState(true, "connected", false, false, false, "remote@host", null));
        CountDownLatch connecting = new CountDownLatch(1);
        CountDownLatch allowConnect = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            connecting.countDown();
            assertTrue(allowConnect.await(5, TimeUnit.SECONDS));
            return null;
        }).when(nodeAPI).manualConnect();

        NodeSession session = spy(new NodeSession("race", (type, data) -> { }, nodeAPI));
        org.mockito.Mockito.doReturn(Map.of("ok", true)).when(session).shellStart();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> connect = executor.submit(() -> {
                try {
                    session.connect("local", "remote", "cookie");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertTrue(connecting.await(2, TimeUnit.SECONDS));

            Future<?> shutdown = executor.submit(session::shutdown);
            assertThrows(TimeoutException.class, () -> shutdown.get(100, TimeUnit.MILLISECONDS));
            allowConnect.countDown();
            connect.get(5, TimeUnit.SECONDS);
            shutdown.get(5, TimeUnit.SECONDS);

            InOrder order = inOrder(nodeAPI, session);
            order.verify(nodeAPI).connectionInfo("local", "remote", "cookie");
            order.verify(nodeAPI).manualConnect();
            order.verify(session).shellStart();
            order.verify(session).shellStop();
            order.verify(nodeAPI).manuallyDisconnect(org.mockito.ArgumentMatchers.anyBoolean());
            order.verify(nodeAPI).close();
        } finally {
            allowConnect.countDown();
            executor.shutdownNow();
            session.shutdown();
        }
    }

    @Test
    void blockedWebSocketDoesNotBlockNodeApiTraceCollationOrCompletion() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch releaseSend = new CountDownLatch(1);
        BiConsumer<String, Object> broadcaster = (type, data) -> {
            if ("status".equals(type)) {
                sendEntered.countDown();
                try {
                    assertTrue(releaseSend.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }
        };
        NodeSession session = new NodeSession("blocked-node", broadcaster, nodeAPI);

        try {
            nodeAPI.disconnect();
            assertTrue(sendEntered.await(2, TimeUnit.SECONDS), "WebSocket send did not start");
            invokeTraceNotification(nodeAPI, trace("call", "unused", 100));
            invokeTraceNotification(nodeAPI, trace("return_from", "ok", 250));

            Map<String, Object> completed = awaitCompleteTrace(session);
            assertEquals(true, completed.get("complete"));
            assertEquals("ok", completed.get("result"));
            assertEquals(150L, completed.get("duration"));
        } finally {
            releaseSend.countDown();
            session.shutdown();
        }
    }

    @Test
    void stateListenerReturnsWithoutWaitingForWebSocketSend() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        when(nodeAPI.state()).thenReturn(new NodeState(false, "offline", false, false, false, null, null));
        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch releaseSend = new CountDownLatch(1);
        NodeSession session = new NodeSession("nonblocking", (type, data) -> {
            sendEntered.countDown();
            try {
                assertTrue(releaseSend.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }, nodeAPI);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            ArgumentCaptor<Consumer<NodeState>> listener = ArgumentCaptor.forClass(Consumer.class);
            verify(nodeAPI).addStateListener(listener.capture());
            Future<?> dispatched = executor.submit(() -> listener.getValue().accept(nodeAPI.state()));
            assertTrue(sendEntered.await(2, TimeUnit.SECONDS));
            dispatched.get(500, TimeUnit.MILLISECONDS);
        } finally {
            releaseSend.countDown();
            executor.shutdownNow();
            session.shutdown();
        }
    }

    @Test
    @Timeout(15)
    void outboundQueueIsBoundedDropsNewestAndPreservesAcceptedOrder() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        when(nodeAPI.state()).thenReturn(new NodeState(false, "offline", false, false, false, null, null));
        CountDownLatch firstSendEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstSend = new CountDownLatch(1);
        CountDownLatch lastAcceptedSent = new CountDownLatch(1);
        CountDownLatch sentinelSent = new CountDownLatch(1);
        List<String> modules = new CopyOnWriteArrayList<>();
        BiConsumer<String, Object> broadcaster = (type, data) -> {
            if (!"module_loaded".equals(type)) {
                if ("status".equals(type)) {
                    firstSendEntered.countDown();
                    try {
                        assertTrue(releaseFirstSend.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                }
                return;
            }
            String module = String.valueOf(((Map<?, ?>) data).get("module"));
            modules.add(module);
            if ("m999".equals(module)) {
                lastAcceptedSent.countDown();
            }
            if ("sentinel".equals(module)) {
                sentinelSent.countDown();
            }
        };
        NodeSession session = new NodeSession("bounded", broadcaster, nodeAPI);

        try {
            ArgumentCaptor<Consumer<NodeState>> stateListener = ArgumentCaptor.forClass(Consumer.class);
            ArgumentCaptor<NodeAPI.RpcCallback<OtpErlangTuple>> moduleCallback =
                    ArgumentCaptor.forClass(NodeAPI.RpcCallback.class);
            verify(nodeAPI).addStateListener(stateListener.capture());
            verify(nodeAPI).setModuleLoadedCallback(moduleCallback.capture());
            stateListener.getValue().accept(nodeAPI.state());
            assertTrue(firstSendEntered.await(2, TimeUnit.SECONDS));

            for (int i = 0; i < 5000; i++) {
                moduleCallback.getValue().callback(moduleTuple("m" + i));
            }
            releaseFirstSend.countDown();
            assertTrue(lastAcceptedSent.await(5, TimeUnit.SECONDS), "bounded queue did not retain its capacity");
            moduleCallback.getValue().callback(moduleTuple("sentinel"));
            assertTrue(sentinelSent.await(5, TimeUnit.SECONDS), "sender did not recover after queue overflow");

            assertEquals(1001, modules.size());
            assertEquals("m0", modules.get(0));
            assertEquals("m999", modules.get(999));
            assertFalse(modules.contains("m1000"));
            assertEquals("sentinel", modules.get(1000));
        } finally {
            releaseFirstSend.countDown();
            session.shutdown();
        }
    }

    @Test
    void broadcasterExceptionDoesNotKillOutboundSender() throws Exception {
        NodeAPI nodeAPI = mock(NodeAPI.class);
        CountDownLatch secondSent = new CountDownLatch(1);
        NodeSession session = new NodeSession("sender-failure", (type, data) -> {
            if ("module_loaded".equals(type)) {
                String module = String.valueOf(((Map<?, ?>) data).get("module"));
                if ("first".equals(module)) {
                    throw new IllegalStateException("expected send failure");
                }
                if ("second".equals(module)) {
                    secondSent.countDown();
                }
            }
        }, nodeAPI);

        try {
            ArgumentCaptor<NodeAPI.RpcCallback<OtpErlangTuple>> callback =
                    ArgumentCaptor.forClass(NodeAPI.RpcCallback.class);
            verify(nodeAPI).setModuleLoadedCallback(callback.capture());
            callback.getValue().callback(moduleTuple("first"));
            callback.getValue().callback(moduleTuple("second"));
            assertTrue(secondSent.await(2, TimeUnit.SECONDS));
        } finally {
            session.shutdown();
        }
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

    private static Map<String, Object> awaitCompleteTrace(NodeSession session) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            for (Map<String, Object> trace : session.traceBuffer()) {
                if (Boolean.TRUE.equals(trace.get("complete"))) {
                    return trace;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("trace completion was blocked behind WebSocket send");
    }

    private static ExecutorService outbound(NodeSession session) throws Exception {
        Field field = NodeSession.class.getDeclaredField("outbound");
        field.setAccessible(true);
        return (ExecutorService) field.get(session);
    }

    private static ScheduledExecutorService scheduler(NodeSession session) throws Exception {
        Field field = NodeSession.class.getDeclaredField("scheduler");
        field.setAccessible(true);
        return (ScheduledExecutorService) field.get(session);
    }

    private static OtpErlangTuple moduleTuple(String module) {
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom(module),
                new OtpErlangList(new OtpErlangObject[]{
                        new OtpErlangTuple(new OtpErlangObject[]{new OtpErlangAtom("run"), new OtpErlangLong(1)})
                }),
                new OtpErlangList(new OtpErlangObject[]{
                        new OtpErlangTuple(new OtpErlangObject[]{new OtpErlangAtom("hidden"), new OtpErlangLong(0)})
                })
        });
    }

    private static OtpErlangTuple trace(String type, String result, long timestamp) {
        Map<Object, Object> props = new java.util.HashMap<>();
        props.put(erlyberly.TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        props.put(erlyberly.TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        props.put(new OtpErlangAtom(type.equals("call") ? "timetamp_call_us" : "timetamp_return_us"),
                new OtpErlangLong(timestamp));
        if (type.equals("call")) {
            props.put(new OtpErlangAtom("fn"), new OtpErlangTuple(new OtpErlangObject[]{
                    new OtpErlangAtom("sample"), new OtpErlangAtom("run"), new OtpErlangList()
            }));
        } else {
            props.put(erlyberly.TraceLog.RESULT_ATOM, new OtpErlangAtom(result));
        }
        java.util.ArrayList<OtpErlangObject> entries = new java.util.ArrayList<>();
        props.forEach((key, value) -> entries.add(new OtpErlangTuple(new OtpErlangObject[]{
                (OtpErlangObject) key, (OtpErlangObject) value
        })));
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom(type), new OtpErlangList(entries.toArray(new OtpErlangObject[0]))
        });
    }

    private static void invokeTraceNotification(NodeAPI nodeAPI, OtpErlangTuple trace) throws Exception {
        java.lang.reflect.Method method = NodeAPI.class.getDeclaredMethod(
                "traceLogNotification", OtpErlangTuple.class, long.class);
        method.setAccessible(true);
        java.lang.reflect.Method generation = NodeAPI.class.getDeclaredMethod("connectionGeneration");
        generation.setAccessible(true);
        method.invoke(nodeAPI, new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("erlyberly_trace_log"), trace
        }), generation.invoke(nodeAPI));
    }

    private record PublishedEvent(String type, Object data) {
    }
}
