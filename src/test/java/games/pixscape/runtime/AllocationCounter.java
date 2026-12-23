package games.pixscape.runtime;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

/** JVM-only, calibrated on the same thread that runs the measured operation. */
public final class AllocationCounter {
    private static volatile Object witness;
    private final ThreadMXBean bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private final long thread = Thread.currentThread().getId();

    public AllocationCounter() {
        if (bean == null || !bean.isThreadAllocatedMemorySupported()) {
            throw new AssertionError("Thread allocated bytes unsupported");
        }
        bean.setThreadAllocatedMemoryEnabled(true);
        for (int i = 0; i < 10000; i++) {
            bytes();
        }
        long start = bytes();
        if (bytes() != start) {
            throw new AssertionError("Empty window allocated");
        }
        witness = new byte[1024];
        if (bytes() - start < 1024) {
            throw new AssertionError("Positive control failed");
        }
    }

    public long bytes() {
        long value = bean.getThreadAllocatedBytes(thread);
        if (value < 0) {
            throw new AssertionError("Thread allocated bytes unavailable");
        }
        return value;
    }
}
