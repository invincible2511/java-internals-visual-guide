import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.CountDownLatch;

/**
 * Builds a two-thread deadlock that cannot be avoided by timing, finds it with ThreadMXBean
 * and prints the same facts a thread dump shows: state, the monitor waited for, its owner,
 * and the monitors each thread holds.
 *
 *   java DeadlockDiagnosis.java
 */
public class DeadlockDiagnosis {

    static final Object LEFT = new Object();
    static final Object RIGHT = new Object();

    public static void main(String[] args) throws InterruptedException {
        CountDownLatch bothHoldOne = new CountDownLatch(2);
        Thread a = start("worker-a", LEFT, RIGHT, bothHoldOne);
        Thread b = start("worker-b", RIGHT, LEFT, bothHoldOne);

        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        long[] ids = null;
        for (int i = 0; i < 100 && ids == null; i++) {
            Thread.sleep(50);
            ids = mx.findDeadlockedThreads();
        }
        if (ids == null) {
            throw new IllegalStateException("no deadlock found");
        }

        ThreadInfo[] infos = mx.getThreadInfo(ids, true, true);
        Arrays.sort(infos, Comparator.comparing(ThreadInfo::getThreadName));
        System.out.println("deadlocked threads: " + infos.length);
        for (ThreadInfo info : infos) {
            System.out.printf("%s state=%s%n", info.getThreadName(), info.getThreadState());
            System.out.printf("  waiting to lock %s%n", plain(info.getLockName()));
            System.out.printf("  owned by %s%n", info.getLockOwnerName());
            for (var m : info.getLockedMonitors()) {
                System.out.printf("  holds %s (frame depth %d)%n",
                        plain(m.getClassName() + "@" + Integer.toHexString(m.getIdentityHashCode())),
                        m.getLockedStackDepth());
            }
        }
        System.out.println("cycle: " + infos[0].getThreadName() + " -> " + infos[0].getLockOwnerName()
                + " -> " + infos[1].getLockOwnerName());
        System.out.println("states match dump: " + (a.getState() == Thread.State.BLOCKED
                && b.getState() == Thread.State.BLOCKED));
        System.out.println("main thread state: " + Thread.currentThread().getState());
    }

    static Thread start(String name, Object first, Object second, CountDownLatch bothHoldOne) {
        Thread t = new Thread(() -> {
            synchronized (first) {
                bothHoldOne.countDown();
                try {
                    bothHoldOne.await();
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (second) {
                    System.out.println("unreachable");
                }
            }
        }, name);
        t.setDaemon(true);   // deadlocked threads never end; let the JVM exit
        t.start();
        return t;
    }

    // Identity hash codes differ per run; show only the class name.
    static String plain(String lock) {
        int at = lock.indexOf('@');
        return at < 0 ? lock : lock.substring(0, at);
    }
}
