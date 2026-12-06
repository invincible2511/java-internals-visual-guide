import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * In JDK 21 a virtual thread that blocks while inside a synchronized block or method is
 * pinned: it cannot unmount, so its carrier thread is blocked too. ReentrantLock does not pin.
 *
 * To make the effect obvious this program runs the scheduler with a single carrier and gives
 * every task its own lock, so the only thing tasks share is the carrier.
 *
 *   java -Djdk.virtualThreadScheduler.parallelism=1 Pinning.java
 *   java -Djdk.virtualThreadScheduler.parallelism=1 -Djdk.tracePinnedThreads=short Pinning.java
 *
 * jdk.tracePinnedThreads prints a stack trace when a virtual thread blocks while pinned.
 * It exists in JDK 21; JDK 24 removed it after JEP 491 stopped synchronized from pinning.
 */
public class Pinning {

    static final int TASKS = 4;
    static final Duration WORK = Duration.ofMillis(200);

    public static void main(String[] args) throws InterruptedException {
        System.out.println("carriers (parallelism): "
                + System.getProperty("jdk.virtualThreadScheduler.parallelism", "default = available processors"));
        time("synchronized + sleep ", Pinning::sleepInsideSynchronized);
        time("ReentrantLock + sleep", Pinning::sleepInsideReentrantLock);
    }

    static void sleepInsideSynchronized() {
        Object monitor = new Object();     // one lock per task: no lock contention
        synchronized (monitor) {
            sleep(WORK);                   // pinned: the carrier sleeps with us
        }
    }

    static void sleepInsideReentrantLock() {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        try {
            sleep(WORK);                   // unmounts: the carrier runs other virtual threads
        } finally {
            lock.unlock();
        }
    }

    static void time(String label, Runnable task) throws InterruptedException {
        long start = System.nanoTime();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < TASKS; i++) {
            threads.add(Thread.ofVirtual().start(task));
        }
        for (Thread t : threads) {
            t.join();
        }
        System.out.printf("%s %d tasks x %d ms took %4d ms%n",
                label, TASKS, WORK.toMillis(), (System.nanoTime() - start) / 1_000_000);
    }

    static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
