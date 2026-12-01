package erlyberly;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ProcInfoTest {

    @Test
    public void usesSafeDefaultsWithoutProperties() {
        ProcInfo info = new ProcInfo();
        assertEquals("", info.getPid());
        assertEquals("", info.getProcessName());
        assertEquals(0L, info.getReductions());
        assertEquals(0L, info.getMsgQueueLen());
        assertEquals(0L, info.getHeapSize());
        assertEquals(0L, info.getStackSize());
        assertEquals(0L, info.getTotalHeapSize());
    }

    @Test
    public void settersUpdatePlainFields() {
        ProcInfo info = new ProcInfo();
        info.setPid("<0.1.0>");
        info.setProcessName("worker");
        info.setReductions(12);

        assertEquals("<0.1.0>", info.getPid());
        assertEquals("worker", info.getProcessName());
        assertEquals(12L, info.getReductions());
    }
}
