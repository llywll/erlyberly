package erlyberly;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;

public class PrefBindTest {

    private String originalHome;

    @Before
    public void setUp() throws Exception {
        originalHome = System.getProperty("user.home");
        System.setProperty("user.home", Files.createTempDirectory("erlyberly-pref").toString());
        PrefBind.setup();
    }

    @After
    public void tearDown() {
        System.setProperty("user.home", originalHome);
    }

    @Test
    public void readsDefaultsAndStoresValues() {
        assertEquals(1000, PrefBind.getMaxTraceQueueLengthConfig());
        PrefBind.set("maxTraceQueueLength", 42);
        assertEquals(42, PrefBind.getMaxTraceQueueLengthConfig());
    }
}
