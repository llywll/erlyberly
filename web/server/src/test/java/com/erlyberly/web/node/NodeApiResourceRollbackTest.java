package com.erlyberly.web.node;

import com.ericsson.otp.erlang.OtpConn;
import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import com.ericsson.otp.erlang.OtpMbox;
import com.ericsson.otp.erlang.OtpPeer;
import com.ericsson.otp.erlang.OtpErlangPid;
import com.ericsson.otp.erlang.OtpSelfNode;
import erlyberly.TraceLog;
import erlyberly.node.NodeAPI;
import erlyberly.node.NodeState;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NodeApiResourceRollbackTest {

    @Test
    void connectionFailureClosesCreatedSelf() throws Exception {
        assertRollback(Failure.CONNECTION);
    }

    @Test
    void mailboxFailureClosesCreatedConnectionAndSelf() throws Exception {
        assertRollback(Failure.MAILBOX);
    }

    @Test
    void failureAfterMailboxCreationClosesAllOtpResources() throws Exception {
        assertRollback(Failure.AFTER_MAILBOX);
    }

    @Test
    void synchronousCollectionCannotPublishAcrossDisconnect() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        OtpConn connection = mock(OtpConn.class);
        OtpMbox mbox = mock(OtpMbox.class);
        when(mbox.self()).thenReturn(mock(OtpErlangPid.class));
        CountDownLatch receiving = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(mbox.receive(5000)).thenAnswer(invocation -> {
            receiving.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return response(new OtpErlangList(new OtpErlangObject[]{trace("call", 100)}));
        });
        setField(nodeAPI, "connection", connection);
        setField(nodeAPI, "mbox", mbox);
        setField(nodeAPI, "connected", true);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            Future<java.util.List<TraceLog>> collection = executor.submit(nodeAPI::collectTraceLogs);
            try {
                collection.get(200, TimeUnit.MILLISECONDS);
                throw new AssertionError("collection did not wait for the mailbox");
            } catch (TimeoutException expected) {
            }
            assertTrue(receiving.await(2, TimeUnit.SECONDS));
            nodeAPI.disconnect();
            release.countDown();

            assertTrue(collection.get(2, TimeUnit.SECONDS).isEmpty());
            verify(mbox).close();
            verify(connection).close();
        } finally {
            release.countDown();
            executor.shutdownNow();
            nodeAPI.close();
        }
    }

    private static void assertRollback(Failure failure) throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        nodeAPI.connectionInfo("round1_rollback", "invalid@@peer", "cookie");
        LinkedBlockingQueue<NodeState> states = new LinkedBlockingQueue<>();
        nodeAPI.addStateListener(states::add);
        OtpConn connection = mock(OtpConn.class);
        OtpMbox mbox = mock(OtpMbox.class);
        when(mbox.self()).thenReturn(mock(OtpErlangPid.class));

        try (MockedConstruction<OtpSelfNode> construction = mockConstruction(OtpSelfNode.class, (self, context) -> {
            when(self.connect(any(OtpPeer.class))).thenAnswer(invocation -> {
                if (failure == Failure.CONNECTION) {
                    throw new java.io.IOException("expected connection failure");
                }
                return connection;
            });
            when(self.createMbox()).thenAnswer(invocation -> {
                if (failure == Failure.MAILBOX) {
                    throw new java.io.IOException("expected mailbox failure");
                }
                return mbox;
            });
        })) {
            assertThrows(Exception.class, nodeAPI::connect);

            assertEquals(1, construction.constructed().size());
            OtpSelfNode self = construction.constructed().get(0);
            verify(self).close();
            if (failure == Failure.CONNECTION) {
                verify(connection, never()).close();
                verify(mbox, never()).close();
            } else {
                verify(connection).close();
                if (failure == Failure.MAILBOX) {
                    verify(mbox, never()).close();
                } else {
                    verify(mbox).close();
                }
            }
            assertNull(field(nodeAPI, "self"));
            assertNull(field(nodeAPI, "connection"));
            assertNull(field(nodeAPI, "mbox"));
            assertNull(field(nodeAPI, "checkAliveThread"));
            NodeState state = states.poll(2, TimeUnit.SECONDS);
            assertNotNull(state);
            assertFalse(state.connected());
        } finally {
            nodeAPI.close();
        }
    }

    private static OtpErlangTuple response(OtpErlangObject result) {
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("rex"),
                new OtpErlangTuple(new OtpErlangObject[]{new OtpErlangAtom("ok"), result})
        });
    }

    private static OtpErlangTuple trace(String type, long timestamp) {
        Map<Object, Object> props = new HashMap<>();
        props.put(TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        props.put(TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        props.put(new OtpErlangAtom("timetamp_call_us"), new OtpErlangLong(timestamp));
        props.put(new OtpErlangAtom("fn"), new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("sample"), new OtpErlangAtom("run"), new OtpErlangList()
        }));
        java.util.ArrayList<OtpErlangObject> entries = new java.util.ArrayList<>();
        props.forEach((key, value) -> entries.add(new OtpErlangTuple(new OtpErlangObject[]{
                (OtpErlangObject) key, (OtpErlangObject) value
        })));
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom(type), new OtpErlangList(entries.toArray(new OtpErlangObject[0]))
        });
    }

    private static Object field(NodeAPI nodeAPI, String name) throws Exception {
        Field field = NodeAPI.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(nodeAPI);
    }

    private static void setField(NodeAPI nodeAPI, String name, Object value) throws Exception {
        Field field = NodeAPI.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(nodeAPI, value);
    }

    private enum Failure {
        CONNECTION,
        MAILBOX,
        AFTER_MAILBOX
    }
}
