package erlyberly.node;

import com.ericsson.otp.erlang.OtpAuthException;
import com.ericsson.otp.erlang.OtpErlangException;
import com.ericsson.otp.erlang.OtpMbox;
import com.ericsson.otp.erlang.OtpSelfNode;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class NodeApiLifecycleTest {

    @Test
    public void closeInterruptsAndJoinsManuallyDisconnectedCheckAliveThread() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        Thread checkAlive = startCheckAlive(nodeAPI, true);

        nodeAPI.close();
        nodeAPI.close();

        checkAlive.join(2000);
        assertFalse("check-alive thread survived NodeAPI.close()", checkAlive.isAlive());
        assertNull(field(nodeAPI, "checkAliveThread"));
        assertEquals("erlyberly not connected", nodeAPI.state().summary());
    }

    @Test(timeout = 5000)
    public void closeInterruptsCheckAliveWaitingBetweenChecks() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        OtpSelfNode local = new OtpSelfNode("round1_wait_" + System.nanoTime());
        OtpMbox mbox = local.createMbox();
        setField(nodeAPI, "self", local);
        setField(nodeAPI, "mbox", mbox);
        setField(nodeAPI, "manuallyDisconnected", false);
        Thread checkAlive = nodeAPI.new CheckAliveThread();
        setField(nodeAPI, "checkAliveThread", checkAlive);
        checkAlive.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (checkAlive.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            Thread.yield();
        }
        assertEquals(Thread.State.TIMED_WAITING, checkAlive.getState());

        nodeAPI.close();

        checkAlive.join(1000);
        assertFalse("check-alive ignored interruption between checks", checkAlive.isAlive());
        local.close();
    }

    @Test
    public void failedAutomaticReconnectKeepsCheckAliveLoopForRetry() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        NodeAPI nodeAPI = new NodeAPI() {
            @Override
            public synchronized void connect() throws IOException, OtpErlangException, OtpAuthException {
                if (attempts.incrementAndGet() == 1) {
                    super.connect();
                }
            }
        };
        nodeAPI.connectionInfo("round1_retry", "invalid@@peer", "cookie");
        OtpSelfNode local = new OtpSelfNode("round1_retry_" + System.nanoTime());
        OtpMbox mbox = local.createMbox();
        setField(nodeAPI, "self", local);
        setField(nodeAPI, "mbox", mbox);
        setField(nodeAPI, "manuallyDisconnected", false);
        Thread checkAlive = nodeAPI.new CheckAliveThread();
        setField(nodeAPI, "checkAliveThread", checkAlive);
        checkAlive.start();

        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (attempts.get() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue("failed reconnect permanently stopped the check-alive loop", attempts.get() >= 2);
        } finally {
            nodeAPI.close();
            local.close();
        }
    }

    @Test
    public void disconnectInterruptsAndJoinsCheckAliveThread() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        Thread checkAlive = startCheckAlive(nodeAPI, true);

        nodeAPI.disconnect();
        nodeAPI.disconnect();

        checkAlive.join(2000);
        assertFalse("check-alive thread survived disconnect()", checkAlive.isAlive());
        assertNull(field(nodeAPI, "checkAliveThread"));
    }

    @Test
    public void closedLifecycleRejectsConnectAndMakesDispatchSafeNoOp() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        NodeEventDispatcher dispatcher = (NodeEventDispatcher) field(nodeAPI, "eventDispatcher");
        nodeAPI.close();

        assertThrows(IllegalStateException.class, nodeAPI::connect);
        nodeAPI.disconnect();
        nodeAPI.xrefStartedNotification(0);
        nodeAPI.traceOverloadNotification(0);
        dispatcher.dispatch(() -> { });
        assertFalse(nodeAPI.isConnected());
        assertNull(field(nodeAPI, "self"));
        assertNull(field(nodeAPI, "connection"));
        assertNull(field(nodeAPI, "mbox"));
    }

    @Test
    public void failingStateListenerDoesNotSkipLaterListenersOrKillEventThread() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        LinkedBlockingQueue<NodeState> snapshots = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<NodeState> firstSnapshots = new LinkedBlockingQueue<>();
        CountDownLatch secondDispatch = new CountDownLatch(1);

        try {
            nodeAPI.addStateListener(state -> {
                firstSnapshots.add(state);
                throw new IllegalStateException("expected listener failure");
            });
            nodeAPI.addStateListener(state -> {
                snapshots.add(state);
                secondDispatch.countDown();
            });

            nodeAPI.disconnect();

            assertTrue("later state listener was skipped", secondDispatch.await(2, TimeUnit.SECONDS));
            assertSame(firstSnapshots.poll(2, TimeUnit.SECONDS), snapshots.poll(2, TimeUnit.SECONDS));

            nodeAPI.disconnect();
            assertTrue("event dispatcher died with the listener", secondDispatch.await(2, TimeUnit.SECONDS));
            assertSame(firstSnapshots.poll(2, TimeUnit.SECONDS), snapshots.poll(2, TimeUnit.SECONDS));
        } finally {
            nodeAPI.close();
        }
    }

    @Test
    public void failedConnectRollsBackCreatedSelfAndPublishesDisconnected() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        LinkedBlockingQueue<NodeState> states = new LinkedBlockingQueue<>();
        nodeAPI.connectionInfo("round1", "invalid@@peer", "cookie");
        nodeAPI.addStateListener(states::add);

        try {
            assertThrows(Exception.class, nodeAPI::connect);

            assertNull("failed connect leaked self", field(nodeAPI, "self"));
            assertNull("failed connect leaked connection", field(nodeAPI, "connection"));
            assertNull("failed connect leaked mbox", field(nodeAPI, "mbox"));
            assertNull("failed connect leaked check-alive thread", field(nodeAPI, "checkAliveThread"));
            NodeState state = states.poll(2, TimeUnit.SECONDS);
            assertNotNull("failed connect did not publish disconnected", state);
            assertFalse(state.connected());
        } finally {
            nodeAPI.close();
        }
    }

    private static Thread startCheckAlive(NodeAPI nodeAPI, boolean manuallyDisconnected) throws Exception {
        setField(nodeAPI, "manuallyDisconnected", manuallyDisconnected);
        Thread checkAlive = nodeAPI.new CheckAliveThread();
        setField(nodeAPI, "checkAliveThread", checkAlive);
        checkAlive.start();
        return checkAlive;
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
}
