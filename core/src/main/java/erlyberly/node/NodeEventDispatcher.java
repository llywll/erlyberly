package erlyberly.node;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

final class NodeEventDispatcher implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(NodeEventDispatcher.class.getName());

    private final ExecutorService executor;

    private final AtomicBoolean closed = new AtomicBoolean();

    NodeEventDispatcher(String name) {
        executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "erlyberly-" + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    void dispatch(Runnable event) {
        if (closed.get()) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    event.run();
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "node event listener failed", e);
                }
            });
        } catch (RejectedExecutionException e) {
            if (!closed.get()) {
                throw e;
            }
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            executor.shutdownNow();
        }
    }
}
