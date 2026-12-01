package erlyberly.node;

import org.junit.Test;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class NodeApiInitialStateTest {

    @Test
    public void startsDisconnectedWithoutJavaFx() {
        NodeAPI nodeAPI = new NodeAPI();
        try {
            NodeState state = nodeAPI.state();
            assertFalse(state.connected());
            assertEquals("erlyberly not connected", state.summary());
            assertFalse(state.xrefStarted());
            assertFalse(state.suspended());
            assertNotNull(state.appProcs());
            assertTrue(nodeAPI.getCrashReports().isEmpty());
        } finally {
            nodeAPI.close();
        }
    }

    @Test
    public void stateListenersReceiveSharedSnapshotAndRemovalTakesEffect() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        BlockingQueue<NodeState> firstStates = new LinkedBlockingQueue<>();
        BlockingQueue<NodeState> secondStates = new LinkedBlockingQueue<>();
        Consumer<NodeState> secondListener = secondStates::add;

        try {
            nodeAPI.addStateListener(firstStates::add);
            nodeAPI.addStateListener(secondListener);

            nodeAPI.disconnect();

            NodeState firstSnapshot = awaitState(firstStates);
            NodeState secondSnapshot = awaitState(secondStates);
            assertSame(firstSnapshot, secondSnapshot);

            nodeAPI.removeStateListener(secondListener);
            nodeAPI.disconnect();

            assertFalse(awaitState(firstStates).connected());
            assertTrue("removed listener received another snapshot", secondStates.isEmpty());
        } finally {
            nodeAPI.close();
        }
    }

    @Test
    public void staleXrefNotificationCannotSetFlagAfterDisconnect() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        BlockingQueue<NodeState> states = new LinkedBlockingQueue<>();

        try {
            nodeAPI.addStateListener(states::add);
            long generation = nodeAPI.connectionGeneration();

            nodeAPI.xrefStartedNotification(generation);
            assertTrue(awaitState(states).xrefStarted());

            nodeAPI.disconnect();
            assertFalse(awaitState(states).xrefStarted());

            nodeAPI.xrefStartedNotification(generation);
            nodeAPI.disconnect();

            assertFalse("stale xref notification was applied", awaitState(states).xrefStarted());
            assertTrue(states.isEmpty());
        } finally {
            nodeAPI.close();
        }
    }

    @Test
    public void staleTraceOverloadNotificationCannotSetFlagAfterDisconnect() throws Exception {
        NodeAPI nodeAPI = new NodeAPI();
        BlockingQueue<NodeState> states = new LinkedBlockingQueue<>();

        try {
            nodeAPI.addStateListener(states::add);
            long generation = nodeAPI.connectionGeneration();

            nodeAPI.traceOverloadNotification(generation);
            assertTrue(awaitState(states).suspended());

            nodeAPI.disconnect();
            assertFalse(awaitState(states).suspended());

            nodeAPI.traceOverloadNotification(generation);
            nodeAPI.disconnect();

            assertFalse("stale trace overload notification was applied", awaitState(states).suspended());
            assertTrue(states.isEmpty());
        } finally {
            nodeAPI.close();
        }
    }

    private static NodeState awaitState(BlockingQueue<NodeState> states) throws InterruptedException {
        NodeState state = states.poll(2, TimeUnit.SECONDS);
        assertNotNull("timed out waiting for a node state notification", state);
        return state;
    }
}
