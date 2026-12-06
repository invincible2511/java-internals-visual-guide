import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Part 1: a virtual thread's toString() names the carrier it is mounted on. After a blocking
 * call (sleep) it is unmounted, and it may resume on a different carrier.
 * Part 2: 10,000 tasks that each sleep for one second finish in about one second, because
 * sleeping virtual threads do not hold a platform thread.
 *
 *   java MountUnmount.java
 */
public class MountUnmount {

    public static void main(String[] args) throws Exception {
        System.out.println("Part 1: carriers before and after blocking");
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            threads.add(Thread.ofVirtual().name("v" + i).start(() -> {
                String before = Thread.currentThread().toString();
                sleep(Duration.ofMillis(50));
                String after = Thread.currentThread().toString();
                System.out.println("  before: " + before + "\n  after:  " + after);
            }));
        }
        for (Thread t : threads) {
            t.join();
        }

        System.out.println();
        System.out.println("Part 2: 10,000 sleeping tasks");
        AtomicInteger done = new AtomicInteger();
        long start = System.nanoTime();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10_000; i++) {
                executor.submit(() -> {
                    sleep(Duration.ofSeconds(1));
                    done.incrementAndGet();
                });
            }
        } // close() waits for all submitted tasks
        long millis = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("  %,d tasks finished in %,d ms on %d available processors%n",
                done.get(), millis, Runtime.getRuntime().availableProcessors());
    }

    static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
