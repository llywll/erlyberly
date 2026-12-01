package erlyberly.node;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NodeEventDispatcherTest {

    @Test
    public void dispatchesInOrderAndSurvivesListenerFailure() throws Exception {
        NodeEventDispatcher dispatcher = new NodeEventDispatcher("test");
        CountDownLatch done = new CountDownLatch(1);
        List<String> events = Collections.synchronizedList(new ArrayList<>());

        try {
            dispatcher.dispatch(() -> {
                events.add("first");
                throw new IllegalStateException("listener failed");
            });
            dispatcher.dispatch(() -> {
                events.add("second");
                done.countDown();
            });

            assertTrue(done.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("first", "second"), events);
        } finally {
            dispatcher.close();
        }
    }
}
