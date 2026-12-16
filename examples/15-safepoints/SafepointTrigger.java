import java.lang.management.ManagementFactory;

/** Causes a global safepoint (System.gc) and a per-thread handshake (getStackTrace), for -Xlog:safepoint. */
public class SafepointTrigger {

    public static void main(String[] args) throws Exception {
        Thread parked = new Thread(() -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                // expected: main interrupts this thread at the end
            }
        }, "parked");
        parked.setDaemon(true);
        parked.start();
        while (parked.getState() != Thread.State.TIMED_WAITING) {
            Thread.onSpinWait();
        }

        System.out.println("-- global safepoint: System.gc() stops all Java threads, then runs a full GC");
        System.gc();

        System.out.println("-- handshake: getStackTrace() of another thread, no global stop");
        StackTraceElement[] frames = parked.getStackTrace();
        System.out.println("parked thread top frame: " + frames[0].getClassName() + "." + frames[0].getMethodName());

        System.out.println("-- handshake: thread dump of all threads");
        int count = ManagementFactory.getThreadMXBean().dumpAllThreads(false, false).length;
        System.out.println("threads dumped (at least 2): " + (count >= 2));
        parked.interrupt();
    }
}
