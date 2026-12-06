import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.CountDownLatch;

/**
 * Two threads take the same two monitors in opposite order and deadlock. The JVM tracks
 * which thread owns each monitor and which monitor each blocked thread wants, so it can
 * find the cycle. jstack and JFR use the same information.
 *
 *   java DeadlockDetection.java
 *
 * While it runs, `jstack <pid>` from another terminal prints "Found one Java-level deadlock".
 */
public class DeadlockDetection {

    static final Object LEFT = new Object();
    static final Object RIGHT = new Object();

    public static void main(String[] args) throws InterruptedException {
        CountDownLatch bothHoldOne = new CountDownLatch(2);

        Thread a = new Thread(() -> lockBoth(LEFT, RIGHT, bothHoldOne), "worker-a");
        Thread b = new Thread(() -> lockBoth(RIGHT, LEFT, bothHoldOne), "worker-b");
        a.setDaemon(true);    // deadlocked threads never finish; let the JVM exit anyway
        b.setDaemon(true);
        a.start();
        b.start();

        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long[] ids = null;
        for (int attempt = 0; attempt < 50 && ids == null; attempt++) {
            Thread.sleep(100);
            ids = threads.findDeadlockedThreads();
        }
        if (ids == null) {
            System.out.println("no deadlock found (unexpected)");
            return;
        }
        for (ThreadInfo info : threads.getThreadInfo(ids, true, true)) {
            System.out.printf("%s is %s, waiting for %s held by %s%n",
                    info.getThreadName(), info.getThreadState(), info.getLockName(), info.getLockOwnerName());
        }
    }

    static void lockBoth(Object first, Object second, CountDownLatch bothHoldOne) {
        synchronized (first) {
            bothHoldOne.countDown();
            try {
                bothHoldOne.await();          // make sure the other thread holds its first lock
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            synchronized (second) {
                System.out.println("never printed");
            }
        }
    }
}
