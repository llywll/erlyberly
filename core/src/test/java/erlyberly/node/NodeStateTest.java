package erlyberly.node;

import org.junit.Test;

import java.time.LocalDateTime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class NodeStateTest {

    @Test
    public void exposesAllStateFields() {
        AppProcs procs = new AppProcs(3, LocalDateTime.now());
        NodeState state = new NodeState(true, "connected", true, false, false, "remote@host", procs);

        assertTrue(state.connected());
        assertEquals("connected", state.summary());
        assertTrue(state.xrefStarted());
        assertFalse(state.suspended());
        assertFalse(state.manuallyDisconnected());
        assertEquals("remote@host", state.remoteNodeName());
        assertSame(procs, state.appProcs());
    }
}
